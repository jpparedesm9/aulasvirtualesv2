package cloud.aulasvirtuales.lms.storage.internal;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.awscore.AwsRequestOverrideConfiguration;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.AbortMultipartUploadRequest;
import software.amazon.awssdk.services.s3.model.CompleteMultipartUploadRequest;
import software.amazon.awssdk.services.s3.model.CompletedMultipartUpload;
import software.amazon.awssdk.services.s3.model.CompletedPart;
import software.amazon.awssdk.services.s3.model.CopyObjectRequest;
import software.amazon.awssdk.services.s3.model.CreateMultipartUploadRequest;
import software.amazon.awssdk.services.s3.model.Delete;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.DeleteObjectsRequest;
import software.amazon.awssdk.services.s3.model.DeleteObjectsResponse;
import software.amazon.awssdk.services.s3.model.GetBucketCorsRequest;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Request;
import software.amazon.awssdk.services.s3.model.MetadataDirective;
import software.amazon.awssdk.services.s3.model.ObjectIdentifier;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;
import software.amazon.awssdk.services.s3.model.S3Object;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import software.amazon.awssdk.services.s3.presigner.model.GetObjectPresignRequest;
import software.amazon.awssdk.services.s3.presigner.model.PutObjectPresignRequest;

/**
 * Class: StorageProbe
 *
 * Capability probe of an S3-compatible store for a given configuration (without saving it): it exercises everything the platform
 * needs from the store, in this order. Required steps: {@code roundtrip} (PUT, GET, DELETE), {@code range} (ranged GET),
 * {@code list-delete} (ListObjectsV2 and DeleteObjects), {@code multipart} (two parts, the first of 5 MiB) and {@code presigned}
 * (presigned PUT and GET run over HTTP, the GET with {@code response-content-disposition}). Optional steps: {@code conditional-put}
 * (presigned PUT with {@code If-None-Match: *}), {@code copy} (CopyObject inside the bucket) and {@code cors} (read-only
 * GetBucketCors).
 *
 * Rules:
 *
 *    - A configuration without endpoint, bucket, access key or secret key fails at {@code roundtrip} without building a client
 *      (the SDK would otherwise fall back to AWS's default endpoint or credential chain).
 *    - A failed required step stops the probe (later steps are not reported); an optional step never stops it.
 *    - Test objects live under {@link #PREFIX}{@code <uuid>/} and are deleted at the end, best effort.
 *    - Step messages are only {@code "HTTP <status> <code>"}, the exception's simple class name or a fixed text, with both
 *      credentials redacted and at most 200 characters: never a presigned URL, a query string or a credential.
 *    - It never writes bucket configuration (CORS, policy, lifecycle, versioning).
 *    - Total time is bounded (60 s by default): every SDK call and every HTTP request has its own timeout, clipped to what is
 *      left of the budget, and a slice of the budget is kept for the cleanup.
 */
@Component
public class StorageProbe {

    /**
     * Enum: Outcome
     *
     * OK - The store does what the platform needs.
     * FAILED - It answered with an error or with something unexpected.
     * UNSUPPORTED - An optional capability the store does not offer.
     */
    public enum Outcome { OK, FAILED, UNSUPPORTED }

    /**
     * Class: StepResult
     *
     * Parameters:
     *
     *    step      - Step name (e.g. {@code roundtrip}).
     *    required  - Whether the step must pass for the configuration to be usable.
     *    outcome   - Result of the step.
     *    message   - Sanitised reason when it did not pass, or null.
     *    elapsedMs - Time the step took.
     */
    public record StepResult(String step, boolean required, Outcome outcome, String message, long elapsedMs) { }

    /**
     * Class: ProbeResult
     *
     * Parameters:
     *
     *    ok             - Every required step passed.
     *    conditionalPut - The {@code conditional-put} step passed: the store honours {@code If-None-Match: *} on PUT.
     *    steps          - Reported steps, in order (stops at the first failed required step).
     *    elapsedMs      - Total time of the probe, cleanup included.
     */
    public record ProbeResult(boolean ok, boolean conditionalPut, List<StepResult> steps, long elapsedMs) { }

    /**
     * Constant: PREFIX
     *
     * Folder of the probe's test objects.
     */
    static final String PREFIX = "_platform_healthcheck/";

    static final int MULTIPART_FIRST_PART_BYTES = 5 * 1024 * 1024;
    private static final String CONTENT = "aulasvirtuales storage probe 0123456789";
    private static final String TEXT = "text/plain";
    private static final String DISPOSITION = "attachment; filename=\"probe.txt\"";
    private static final Duration PRESIGN_TTL = Duration.ofMinutes(5);
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(10);
    private static final int MAX_MESSAGE = 200;
    /** S3 error codes are short identifiers: anything else in an error body or an error code is ignored. */
    private static final Pattern SAFE_CODE = Pattern.compile("[A-Za-z0-9.\\-]{1,200}");
    private static final Pattern ERROR_CODE = Pattern.compile("<Code>(" + SAFE_CODE.pattern() + ")</Code>");

    private final Duration total;
    private final Duration perCall;

    public StorageProbe() {
        this(Duration.ofSeconds(60), Duration.ofSeconds(15));
    }

    /**
     * Function: StorageProbe
     *
     * Parameters:
     *
     *    total   - Bound of the whole probe, cleanup included.
     *    perCall - Bound of a single SDK call or HTTP request.
     */
    StorageProbe(Duration total, Duration perCall) {
        this.total = total;
        this.perCall = perCall;
    }

    /**
     * Function: probe
     *
     * Runs the probe against a configuration. Never throws for a store failure: every failure is a step result.
     *
     * Parameters:
     *
     *    p - Configuration to probe (the proposed one, not necessarily the saved one).
     *
     * Returns:
     *
     *    The result, step by step.
     */
    public ProbeResult probe(StorageProperties p) {
        long t0 = System.nanoTime();
        if (blank(p.endpoint()) || blank(p.bucket()) || blank(p.accessKey()) || blank(p.secretKey())) {
            // never fall back to the SDK's default (AWS) endpoint or credential chain: no client, no network
            return new ProbeResult(false, false,
                    List.of(new StepResult("roundtrip", true, Outcome.FAILED, "Falta el endpoint, el bucket o las credenciales", 0)), 0);
        }
        Run run;
        try {
            run = new Run(p, t0);
        } catch (RuntimeException e) {
            return new ProbeResult(false, false, List.of(new StepResult("roundtrip", true, Outcome.FAILED, describe(e, p), ms(t0))), ms(t0));
        }
        List<StepResult> steps = new ArrayList<>();
        boolean ok;
        boolean conditionalPut = false;
        try (run) {
            ok = run.step(steps, "roundtrip", true, run::roundtrip)
                    && run.step(steps, "range", true, run::range)
                    && run.step(steps, "list-delete", true, run::listDelete)
                    && run.step(steps, "multipart", true, run::multipart)
                    && run.step(steps, "presigned", true, run::presigned);
            if (ok) {
                conditionalPut = run.step(steps, "conditional-put", false, run::conditionalPut);
                run.step(steps, "copy", false, run::copy);
                run.step(steps, "cors", false, run::cors);
            }
        }
        return new ProbeResult(ok, conditionalPut, List.copyOf(steps), ms(t0));
    }

    /**
     * Function: describe
     *
     * Parameters:
     *
     *    e - Failure of a step.
     *    p - Probed configuration (its credentials are redacted from the text).
     *
     * Returns:
     *
     *    {@code "HTTP <status> <code>"} for an S3 error, the fixed text of a probe check, or the exception's simple class name.
     */
    static String describe(Throwable e, StorageProperties p) {
        String text;
        if (e instanceof S3Exception s3) {
            String code = s3.awsErrorDetails() == null ? null : s3.awsErrorDetails().errorCode();
            text = "HTTP " + s3.statusCode() + (code != null && SAFE_CODE.matcher(code).matches() ? " " + code : "");
        } else if (e instanceof CheckFailed f) {
            text = f.getMessage();
        } else {
            text = e.getClass().getSimpleName();
        }
        return clean(text, p);
    }

    /**
     * Function: describeHttp
     *
     * Message of a failed HTTP request of the probe: the status and, if the body carries one, the S3 error code. Nothing else of
     * the body (which may echo the request, presigned URL included) gets through.
     *
     * Parameters:
     *
     *    status - HTTP status.
     *    body   - Response body, or null.
     *    p      - Probed configuration (its credentials are redacted from the text).
     *
     * Returns:
     *
     *    {@code "HTTP <status>"} or {@code "HTTP <status> <code>"}.
     */
    static String describeHttp(int status, String body, StorageProperties p) {
        Matcher m = body == null ? null : ERROR_CODE.matcher(body);
        return clean("HTTP " + status + (m != null && m.find() ? " " + m.group(1) : ""), p);
    }

    private static String clean(String text, StorageProperties p) {
        String redacted = redact(redact(text, p.secretKey()), p.accessKey());
        return redacted.length() > MAX_MESSAGE ? redacted.substring(0, MAX_MESSAGE) : redacted;
    }

    private static String redact(String text, String secret) {
        return secret == null || secret.isBlank() ? text : text.replace(secret, "****");
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    private static long ms(long t0) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0);
    }

    /**
     * Class: CheckFailed
     *
     * A step got an answer that is not what the platform needs; its message is a fixed, safe text.
     */
    private static final class CheckFailed extends Exception {
        CheckFailed(String message) {
            super(message, null, false, false);
        }
    }

    /**
     * Class: Verdict
     *
     * Outcome of a step that did not throw.
     */
    private record Verdict(Outcome outcome, String message) {
        static final Verdict OK = new Verdict(Outcome.OK, null);
    }

    @FunctionalInterface
    private interface Check {
        Verdict run() throws Exception;
    }

    /**
     * Class: Run
     *
     * State of one probe: the clients built for it, the deadlines and the keys written, so that {@link #close} can clean up.
     */
    private final class Run implements AutoCloseable {

        private final StorageProperties p;
        private final String base = PREFIX + UUID.randomUUID() + "/";
        private final Set<String> written = new LinkedHashSet<>();
        private final S3Clients.Holder holder;
        private final S3Client s3;
        private final S3Presigner presigner;
        private final HttpClient http;
        private final long finalDeadline;
        private long deadline;
        private String openUploadKey;
        private String openUploadId;

        Run(StorageProperties p, long t0) {
            this.p = p;
            this.finalDeadline = t0 + total.toNanos();
            this.deadline = finalDeadline - total.toNanos() / 6;   // the last sixth is kept for the cleanup
            this.holder = S3Clients.build(p);
            this.s3 = holder.s3();
            this.presigner = holder.presigner();
            this.http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).followRedirects(HttpClient.Redirect.NEVER)
                    .connectTimeout(CONNECT_TIMEOUT.compareTo(perCall) < 0 ? CONNECT_TIMEOUT : perCall).build();
        }

        /**
         * Function: step
         *
         * Runs one step and appends its result.
         *
         * Returns:
         *
         *    Whether the step ended in OK.
         */
        boolean step(List<StepResult> out, String name, boolean required, Check check) {
            long s0 = System.nanoTime();
            Verdict v;
            if (remainingNanos() <= 0) {
                v = new Verdict(Outcome.FAILED, "Tiempo agotado");
            } else {
                try {
                    v = check.run();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    v = new Verdict(Outcome.FAILED, describe(e, p));
                } catch (Exception e) {
                    v = new Verdict(Outcome.FAILED, describe(e, p));
                }
            }
            out.add(new StepResult(name, required, v.outcome(), v.message(), ms(s0)));
            return v.outcome() == Outcome.OK;
        }

        Verdict roundtrip() throws CheckFailed {
            String key = track("roundtrip.txt");
            put(key);
            String got = s3.getObjectAsBytes(GetObjectRequest.builder().bucket(p.bucket()).key(key).overrideConfiguration(timeout()).build())
                    .asUtf8String();
            if (!CONTENT.equals(got)) throw new CheckFailed("El objeto leído no coincide con el escrito");
            s3.deleteObject(DeleteObjectRequest.builder().bucket(p.bucket()).key(key).overrideConfiguration(timeout()).build());
            return Verdict.OK;
        }

        Verdict range() throws CheckFailed {
            String key = track("range.txt");
            put(key);
            String got = s3.getObjectAsBytes(GetObjectRequest.builder().bucket(p.bucket()).key(key).range("bytes=4-9")
                    .overrideConfiguration(timeout()).build()).asUtf8String();
            if (!CONTENT.substring(4, 10).equals(got)) throw new CheckFailed("El almacén no respeta la cabecera Range");
            return Verdict.OK;
        }

        Verdict listDelete() throws CheckFailed {
            String folder = base + "list/";
            List<String> keys = List.of(track("list/a.txt"), track("list/b.txt"));
            for (String k : keys) put(k);
            if (!list(folder).equals(Set.copyOf(keys))) throw new CheckFailed("El listado no devuelve los objetos escritos");
            DeleteObjectsResponse d = s3.deleteObjects(DeleteObjectsRequest.builder().bucket(p.bucket())
                    .delete(Delete.builder().objects(keys.stream().map(k -> ObjectIdentifier.builder().key(k).build()).toList()).quiet(true).build())
                    .overrideConfiguration(timeout()).build());
            if (d.hasErrors() && !d.errors().isEmpty()) throw new CheckFailed("DeleteObjects devolvió errores");
            if (!list(folder).isEmpty()) throw new CheckFailed("Los objetos borrados siguen en el listado");
            return Verdict.OK;
        }

        Verdict multipart() throws CheckFailed {
            String key = track("multipart.bin");
            byte[] first = new byte[MULTIPART_FIRST_PART_BYTES];
            Arrays.fill(first, (byte) 'a');
            byte[] second = CONTENT.getBytes(StandardCharsets.UTF_8);
            openUploadKey = key;
            openUploadId = s3.createMultipartUpload(CreateMultipartUploadRequest.builder().bucket(p.bucket()).key(key)
                    .contentType("application/octet-stream").overrideConfiguration(timeout()).build()).uploadId();
            List<CompletedPart> parts = List.of(part(key, 1, first), part(key, 2, second));
            s3.completeMultipartUpload(CompleteMultipartUploadRequest.builder().bucket(p.bucket()).key(key).uploadId(openUploadId)
                    .multipartUpload(CompletedMultipartUpload.builder().parts(parts).build()).overrideConfiguration(timeout()).build());
            openUploadId = null;
            long size = s3.headObject(HeadObjectRequest.builder().bucket(p.bucket()).key(key).overrideConfiguration(timeout()).build()).contentLength();
            if (size != first.length + second.length) throw new CheckFailed("El objeto multiparte no tiene el tamaño esperado");
            return Verdict.OK;
        }

        Verdict presigned() throws Exception {
            String key = track("presigned.txt");
            byte[] body = CONTENT.getBytes(StandardCharsets.UTF_8);
            String putUrl = presigner.presignPutObject(PutObjectPresignRequest.builder().signatureDuration(PRESIGN_TTL)
                    .putObjectRequest(PutObjectRequest.builder().bucket(p.bucket()).key(key).contentType(TEXT).contentLength((long) body.length).build())
                    .build()).url().toString();
            HttpResponse<byte[]> put = send(HttpRequest.newBuilder(URI.create(putUrl)).header("Content-Type", TEXT)
                    .PUT(HttpRequest.BodyPublishers.ofByteArray(body)));
            if (put.statusCode() / 100 != 2) return failed(put);
            String getUrl = presigner.presignGetObject(GetObjectPresignRequest.builder().signatureDuration(PRESIGN_TTL)
                    .getObjectRequest(GetObjectRequest.builder().bucket(p.bucket()).key(key).responseContentDisposition(DISPOSITION).build())
                    .build()).url().toString();
            HttpResponse<byte[]> get = send(HttpRequest.newBuilder(URI.create(getUrl)).GET());
            if (get.statusCode() / 100 != 2) return failed(get);
            if (!Arrays.equals(body, get.body())) throw new CheckFailed("El GET prefirmado no devuelve el objeto escrito");
            if (!DISPOSITION.equals(get.headers().firstValue("Content-Disposition").orElse(null))) {
                throw new CheckFailed("El GET prefirmado ignora response-content-disposition");
            }
            return Verdict.OK;
        }

        Verdict conditionalPut() throws Exception {
            String key = track("conditional.txt");
            byte[] body = CONTENT.getBytes(StandardCharsets.UTF_8);
            String url = presigner.presignPutObject(PutObjectPresignRequest.builder().signatureDuration(PRESIGN_TTL)
                    .putObjectRequest(PutObjectRequest.builder().bucket(p.bucket()).key(key).contentType(TEXT).contentLength((long) body.length)
                            .ifNoneMatch("*").build())
                    .build()).url().toString();
            HttpResponse<byte[]> first = send(conditional(url, body));
            if (first.statusCode() / 100 != 2) return new Verdict(Outcome.UNSUPPORTED, describeHttp(first.statusCode(), text(first), p));
            HttpResponse<byte[]> second = send(conditional(url, body));
            if (second.statusCode() == 412) return Verdict.OK;
            if (second.statusCode() / 100 == 2) return new Verdict(Outcome.UNSUPPORTED, "El almacén sobrescribe pese a If-None-Match");
            return new Verdict(Outcome.UNSUPPORTED, describeHttp(second.statusCode(), text(second), p));
        }

        Verdict copy() throws CheckFailed {
            String source = track("copy-source.txt");
            String target = track("copy-target.txt");
            put(source);
            try {
                s3.copyObject(CopyObjectRequest.builder().sourceBucket(p.bucket()).sourceKey(source).destinationBucket(p.bucket())
                        .destinationKey(target).metadataDirective(MetadataDirective.REPLACE).contentType(TEXT).overrideConfiguration(timeout()).build());
            } catch (S3Exception e) {
                if (S3ObjectStorage.copyUnsupported(e)) return new Verdict(Outcome.UNSUPPORTED, describe(e, p));
                throw e;
            }
            long size = s3.headObject(HeadObjectRequest.builder().bucket(p.bucket()).key(target).overrideConfiguration(timeout()).build()).contentLength();
            if (size != CONTENT.getBytes(StandardCharsets.UTF_8).length) throw new CheckFailed("La copia no tiene el tamaño esperado");
            return Verdict.OK;
        }

        Verdict cors() {
            try {
                s3.getBucketCors(GetBucketCorsRequest.builder().bucket(p.bucket()).overrideConfiguration(timeout()).build());
                return Verdict.OK;
            } catch (S3Exception e) {
                if (e.statusCode() == 404 && isCode(e, "NoSuchCORSConfiguration")) return Verdict.OK;   // readable, just empty
                if (e.statusCode() == 501 || e.statusCode() == 405 || isCode(e, "NotImplemented")) {
                    return new Verdict(Outcome.UNSUPPORTED, describe(e, p));
                }
                throw e;
            }
        }

        /**
         * Function: close
         *
         * Best-effort cleanup within the total budget: aborts an open multipart upload, deletes every key written and closes the
         * clients built for the probe.
         */
        @Override
        public void close() {
            deadline = finalDeadline;
            try {
                if (openUploadId != null && remainingNanos() > 0) {
                    try {
                        s3.abortMultipartUpload(AbortMultipartUploadRequest.builder().bucket(p.bucket()).key(openUploadKey).uploadId(openUploadId)
                                .overrideConfiguration(timeout()).build());
                    } catch (RuntimeException ignored) {
                        // best effort
                    }
                }
                for (String key : written) {
                    if (remainingNanos() <= 0) break;
                    try {
                        s3.deleteObject(DeleteObjectRequest.builder().bucket(p.bucket()).key(key).overrideConfiguration(timeout()).build());
                    } catch (RuntimeException ignored) {
                        // best effort
                    }
                }
            } finally {
                http.shutdownNow();
                holder.close();
            }
        }

        private String track(String name) {
            String key = base + name;
            written.add(key);
            return key;
        }

        private void put(String key) {
            s3.putObject(PutObjectRequest.builder().bucket(p.bucket()).key(key).contentType(TEXT).overrideConfiguration(timeout()).build(),
                    RequestBody.fromString(CONTENT));
        }

        private Set<String> list(String folder) {
            return Set.copyOf(s3.listObjectsV2(ListObjectsV2Request.builder().bucket(p.bucket()).prefix(folder).overrideConfiguration(timeout()).build())
                    .contents().stream().map(S3Object::key).toList());
        }

        private CompletedPart part(String key, int number, byte[] bytes) {
            String etag = s3.uploadPart(b -> b.bucket(p.bucket()).key(key).uploadId(openUploadId).partNumber(number)
                    .contentLength((long) bytes.length).overrideConfiguration(timeout()), RequestBody.fromBytes(bytes)).eTag();
            return CompletedPart.builder().partNumber(number).eTag(etag).build();
        }

        private HttpRequest.Builder conditional(String url, byte[] body) {
            return HttpRequest.newBuilder(URI.create(url)).header("Content-Type", TEXT).header("If-None-Match", "*")
                    .PUT(HttpRequest.BodyPublishers.ofByteArray(body));
        }

        private Verdict failed(HttpResponse<byte[]> res) {
            return new Verdict(Outcome.FAILED, describeHttp(res.statusCode(), text(res), p));
        }

        private static String text(HttpResponse<byte[]> res) {
            return res.body() == null ? null : new String(res.body(), StandardCharsets.UTF_8);
        }

        /**
         * Function: send
         *
         * One HTTP request bounded by the per-call timeout (clipped to the budget), body included.
         *
         * Throws:
         *
         *    TimeoutException when the bound passes; the cause of a failed exchange (e.g. ConnectException) otherwise.
         */
        private HttpResponse<byte[]> send(HttpRequest.Builder request) throws Exception {
            Duration d = budget();
            CompletableFuture<HttpResponse<byte[]>> f = http.sendAsync(request.timeout(d).build(), HttpResponse.BodyHandlers.ofByteArray());
            try {
                return f.get(d.toMillis(), TimeUnit.MILLISECONDS);
            } catch (TimeoutException e) {
                f.cancel(true);
                throw e;
            } catch (ExecutionException e) {
                throw e.getCause() instanceof Exception cause ? cause : e;
            }
        }

        private AwsRequestOverrideConfiguration timeout() {
            Duration d = budget();
            return AwsRequestOverrideConfiguration.builder().apiCallTimeout(d).apiCallAttemptTimeout(d).build();
        }

        /** The per-call bound, clipped to what is left of the current deadline (at least 1 ms, so that a late call fails fast). */
        private Duration budget() {
            long left = Math.max(TimeUnit.MILLISECONDS.toNanos(1), remainingNanos());
            return left < perCall.toNanos() ? Duration.ofNanos(left) : perCall;
        }

        private long remainingNanos() {
            return deadline - System.nanoTime();
        }

        private static boolean isCode(S3Exception e, String code) {
            return e.awsErrorDetails() != null && code.equals(e.awsErrorDetails().errorCode());
        }
    }
}
