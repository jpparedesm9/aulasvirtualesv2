package cloud.aulasvirtuales.lms.storage.internal;

import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;

/** Round trip PUT/GET/DELETE contra una configuración dada (sin guardarla). Los mensajes nunca incluyen las credenciales. */
@Component
public class StorageConnectionTester {

    public record TestResult(boolean ok, String step, String message, long elapsedMs) { }

    public TestResult test(StorageProperties p) {
        long t0 = System.nanoTime();
        if (!p.isConfigured()) return new TestResult(false, "connect", "Falta el endpoint o las credenciales", 0);
        String step = "put";
        boolean written = false;
        boolean deleted = false;
        String key = "_platform_healthcheck/" + UUID.randomUUID();
        try (S3Clients.Holder h = S3Clients.build(p)) {
            h.s3().putObject(PutObjectRequest.builder().bucket(p.bucket()).key(key).contentType("text/plain").build(), RequestBody.fromString("ok"));
            written = true;
            step = "get";
            String body = h.s3().getObjectAsBytes(GetObjectRequest.builder().bucket(p.bucket()).key(key).build()).asUtf8String();
            if (!"ok".equals(body)) return new TestResult(false, step, "El objeto leído no coincide con el escrito", ms(t0));
            step = "delete";
            h.s3().deleteObject(DeleteObjectRequest.builder().bucket(p.bucket()).key(key).build());
            deleted = true;
            return new TestResult(true, "done", "Conexión correcta", ms(t0));
        } catch (Exception e) {
            return new TestResult(false, step, describe(e, p), ms(t0));
        } finally {
            if (written && !deleted) cleanup(p, key);
        }
    }

    /** Borrado de mejor esfuerzo del objeto de prueba; nunca lanza. */
    private static void cleanup(StorageProperties p, String key) {
        try (S3Clients.Holder h = S3Clients.build(p)) {
            h.s3().deleteObject(DeleteObjectRequest.builder().bucket(p.bucket()).key(key).build());
        } catch (Exception ignored) {
            // best effort
        }
    }

    private static long ms(long t0) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0);
    }

    private static String describe(Exception e, StorageProperties p) {
        String text;
        if (e instanceof S3Exception s3) {
            String code = s3.awsErrorDetails() == null ? "" : " " + s3.awsErrorDetails().errorCode();
            text = "HTTP " + s3.statusCode() + code;
        } else {
            String m = e.getMessage() == null ? "" : e.getMessage();
            text = e.getClass().getSimpleName() + (m.isEmpty() ? "" : ": " + m);
        }
        String clean = redact(redact(text, p.secretKey()), p.accessKey());
        return clean.length() > 200 ? clean.substring(0, 200) : clean;
    }

    private static String redact(String text, String secret) {
        return secret == null || secret.isBlank() ? text : text.replace(secret, "****");
    }
}
