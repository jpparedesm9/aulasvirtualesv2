package cloud.aulasvirtuales.lms.storage.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.groups.Tuple.tuple;

import cloud.aulasvirtuales.lms.storage.internal.StorageProbe.Outcome;
import cloud.aulasvirtuales.lms.storage.internal.StorageProbe.ProbeResult;
import cloud.aulasvirtuales.lms.storage.internal.StorageProbe.StepResult;
import cloud.aulasvirtuales.lms.support.MinioSupport;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import software.amazon.awssdk.services.s3.model.CORSConfiguration;
import software.amazon.awssdk.services.s3.model.CORSRule;
import software.amazon.awssdk.services.s3.model.DeleteBucketCorsRequest;
import software.amazon.awssdk.services.s3.model.GetBucketCorsRequest;
import software.amazon.awssdk.services.s3.model.ListMultipartUploadsRequest;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Request;
import software.amazon.awssdk.services.s3.model.PutBucketCorsRequest;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;
import software.amazon.awssdk.services.s3.presigner.model.PutObjectPresignRequest;

/**
 * Class: StorageProbeMinioTest
 *
 * The capability probe against a real S3 endpoint (MinIO from {@link MinioSupport}): every required step passes, wrong
 * credentials or a missing bucket stop it at the first step without leaking anything, it leaves no objects behind and it never
 * rewrites bucket configuration.
 */
class StorageProbeMinioTest {

    private final StorageProbe probe = new StorageProbe();

    private static StorageProperties with(StorageProperties p, String bucket, String secretKey) {
        return new StorageProperties(p.endpoint(), p.region(), bucket, p.accessKey(), secretKey, p.pathStyle(), p.publicBaseUrl(),
                p.maxUploadBytes(), p.conditionalPut());
    }

    @Test
    void everyRequiredStepPassesOnMinio() {
        ProbeResult r = probe.probe(MinioSupport.start());
        r.steps().forEach(s -> System.out.printf("probe minio: %-16s %-11s %5d ms %s%n", s.step(), s.outcome(), s.elapsedMs(),
                s.message() == null ? "" : s.message()));
        assertThat(r.ok()).isTrue();
        assertThat(r.steps()).extracting(StepResult::step)
                .containsExactly("roundtrip", "range", "list-delete", "multipart", "presigned", "conditional-put", "copy", "cors");
        assertThat(r.steps()).filteredOn(StepResult::required).allMatch(s -> s.outcome() == Outcome.OK);
        assertThat(r.steps()).filteredOn(StepResult::required).extracting(StepResult::step)
                .containsExactly("roundtrip", "range", "list-delete", "multipart", "presigned");
        assertThat(r.conditionalPut()).isTrue();
    }

    @Test
    void wrongSecretFailsAtRoundtripAndStops() {
        StorageProperties p = with(MinioSupport.start(), MinioSupport.start().bucket(), "wrong-secret-0000");
        ProbeResult r = probe.probe(p);
        assertThat(r.ok()).isFalse();
        assertThat(r.conditionalPut()).isFalse();
        assertThat(r.steps()).hasSize(1);
        assertThat(r.steps().get(0)).extracting(StepResult::step, StepResult::outcome).containsExactly("roundtrip", Outcome.FAILED);
        assertThat(r.steps().get(0).message()).startsWith("HTTP 403").doesNotContain("wrong-secret-0000").doesNotContain(p.accessKey());
    }

    @Test
    void missingBucketFailsAtRoundtrip() {
        ProbeResult r = probe.probe(with(MinioSupport.start(), "no-such-bucket-probe", MinioSupport.start().secretKey()));
        assertThat(r.ok()).isFalse();
        assertThat(r.steps()).hasSize(1);
        assertThat(r.steps().get(0)).extracting(StepResult::step, StepResult::outcome).containsExactly("roundtrip", Outcome.FAILED);
        assertThat(r.steps().get(0).message()).isEqualTo("HTTP 404 NoSuchBucket");
    }

    @Test
    void unconfiguredPropertiesFailWithoutNetwork() {
        ProbeResult r = probe.probe(new StorageProperties("", "us-east-1", "aulas", "", "", true, "", 1, true));
        assertThat(r.ok()).isFalse();
        assertThat(r.steps()).hasSize(1);
        assertThat(r.steps().get(0)).extracting(StepResult::step, StepResult::required, StepResult::outcome)
                .containsExactly("roundtrip", true, Outcome.FAILED);
        assertThat(r.elapsedMs()).isLessThan(1_000);
    }

    @ParameterizedTest
    @ValueSource(strings = {"endpoint", "bucket", "accessKey", "secretKey"})
    void aBlankRequiredFieldFailsAtRoundtripWithoutNetwork(String blank) throws Exception {
        StorageProperties m = MinioSupport.start();
        int closedPort;
        try (ServerSocket s = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            closedPort = s.getLocalPort();   // closed again before the probe: any connection attempt would fail, not succeed
        }
        String endpoint = "http://127.0.0.1:" + closedPort;
        StorageProperties p = new StorageProperties(blank.equals("endpoint") ? "" : endpoint, m.region(), blank.equals("bucket") ? "" : m.bucket(),
                blank.equals("accessKey") ? "" : m.accessKey(), blank.equals("secretKey") ? "" : m.secretKey(), true, "", 1, true);

        long t0 = System.nanoTime();
        ProbeResult r = probe.probe(p);
        long wallMs = Duration.ofNanos(System.nanoTime() - t0).toMillis();

        assertThat(r.ok()).isFalse();
        assertThat(r.conditionalPut()).isFalse();
        assertThat(r.steps()).extracting(StepResult::step, StepResult::required, StepResult::outcome)
                .containsExactly(tuple("roundtrip", true, Outcome.FAILED));
        assertThat(r.steps().get(0).message()).doesNotStartWith("HTTP").doesNotContain("Exception");   // the guard, not a network error
        assertThat(r.elapsedMs()).isZero();
        assertThat(wallMs).isLessThan(500);
    }

    @Test
    void nothingIsLeftUnderTheHealthcheckPrefix() {
        StorageProperties p = MinioSupport.start();
        assertThat(probe.probe(p).ok()).isTrue();
        assertThat(probe.probe(with(p, p.bucket(), "wrong-secret-0000")).ok()).isFalse();

        try (S3Clients.Holder h = S3Clients.build(p)) {
            assertThat(h.s3().listObjectsV2(ListObjectsV2Request.builder().bucket(p.bucket()).prefix(StorageProbe.PREFIX).build()).contents())
                    .isEmpty();
            assertThat(h.s3().listMultipartUploads(ListMultipartUploadsRequest.builder().bucket(p.bucket()).prefix(StorageProbe.PREFIX).build())
                    .uploads()).isEmpty();
        }
    }

    @Test
    void theLiveCorsRuleIsNotRewritten() {
        StorageProperties p = MinioSupport.start();
        CORSRule rule = CORSRule.builder().allowedOrigins("https://probe.example").allowedMethods("GET").maxAgeSeconds(60).build();
        try (S3Clients.Holder h = S3Clients.build(p)) {
            try {
                h.s3().putBucketCors(PutBucketCorsRequest.builder().bucket(p.bucket())
                        .corsConfiguration(CORSConfiguration.builder().corsRules(rule).build()).build());
            } catch (S3Exception e) {
                Assumptions.abort("this store has no bucket CORS API (HTTP " + e.statusCode() + ")");
            }
            try {
                List<CORSRule> before = h.s3().getBucketCors(GetBucketCorsRequest.builder().bucket(p.bucket()).build()).corsRules();
                ProbeResult r = probe.probe(p);
                assertThat(r.steps()).filteredOn(s -> s.step().equals("cors")).extracting(StepResult::outcome).containsExactly(Outcome.OK);
                assertThat(h.s3().getBucketCors(GetBucketCorsRequest.builder().bucket(p.bucket()).build()).corsRules()).isEqualTo(before);
            } finally {
                h.s3().deleteBucketCors(DeleteBucketCorsRequest.builder().bucket(p.bucket()).build());
            }
        }
    }

    @Test
    void aStalledStoreIsBoundedByTheTotalBudget() throws Exception {
        List<Socket> held = new CopyOnWriteArrayList<>();
        try (ServerSocket silent = new ServerSocket(0, 50, InetAddress.getLoopbackAddress())) {
            Thread acceptor = Thread.ofVirtual().start(() -> {
                try {
                    while (true) held.add(silent.accept());   // accepts and never answers
                } catch (Exception ignored) {
                    // socket closed at the end of the test
                }
            });
            StorageProperties stalled = new StorageProperties("http://127.0.0.1:" + silent.getLocalPort(), "us-east-1", "aulas",
                    "stalled-access", "stalled-secret", true, "", 1, true);
            long t0 = System.nanoTime();
            ProbeResult r = new StorageProbe(Duration.ofSeconds(4), Duration.ofSeconds(1)).probe(stalled);
            long wallMs = Duration.ofNanos(System.nanoTime() - t0).toMillis();

            assertThat(r.ok()).isFalse();
            assertThat(r.steps()).extracting(StepResult::step, StepResult::outcome).containsExactly(tuple("roundtrip", Outcome.FAILED));
            assertThat(wallMs).isLessThan(6_000);
            acceptor.interrupt();
        } finally {
            for (Socket s : held) s.close();
        }
    }

    @Test
    void aPresignedFailureDoesNotLeakTheSignature() throws Exception {
        StorageProperties p = MinioSupport.start();
        String url;
        try (S3Clients.Holder h = S3Clients.build(p)) {
            url = h.presigner().presignPutObject(PutObjectPresignRequest.builder().signatureDuration(Duration.ofMinutes(1))
                    .putObjectRequest(PutObjectRequest.builder().bucket(p.bucket()).key(StorageProbe.PREFIX + "tampered").build()).build())
                    .url().toString();
        }
        String tampered = url.replaceAll("X-Amz-Signature=[0-9a-f]+", "X-Amz-Signature=" + "0".repeat(64));
        try (HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build()) {
            HttpResponse<String> res = http.send(HttpRequest.newBuilder(URI.create(tampered)).PUT(HttpRequest.BodyPublishers.ofString("x")).build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            String echoed = res.body() + " " + tampered;   // a store may echo the request (URL included) in its error body
            String message = StorageProbe.describeHttp(res.statusCode(), echoed, p);

            assertThat(message).isEqualTo("HTTP 403 SignatureDoesNotMatch");
            assertThat(message).doesNotContain("X-Amz-Signature").doesNotContain("X-Amz-Credential").doesNotContain("?")
                    .doesNotContain(p.accessKey()).doesNotContain(p.secretKey());
        }
    }

    @Test
    void messagesAreRedactedAndBounded() {
        StorageProperties p = new StorageProperties("https://e", "auto", "b", "AKIAREDACTME00", "secret-redact-me-123", true, "", 1, true);
        String body = "<Error><Code>AKIAREDACTME00secret-redact-me-123" + "x".repeat(300) + "</Code></Error>";
        String message = StorageProbe.describeHttp(500, body, p);
        assertThat(message).doesNotContain("AKIAREDACTME00").doesNotContain("secret-redact-me-123");
        assertThat(message.length()).isLessThanOrEqualTo(200);
    }
}
