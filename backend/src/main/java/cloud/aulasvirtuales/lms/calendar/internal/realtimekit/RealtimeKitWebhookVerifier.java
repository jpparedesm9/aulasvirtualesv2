package cloud.aulasvirtuales.lms.calendar.internal.realtimekit;

import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

/**
 * Verifica {@code rtk-signature} (spec 2026-11-03 §2.5): RSA-SHA256 en Base64 sobre los bytes crudos del cuerpo. La clave pública
 * (PEM en {@code data.publicKey} de {@code webhook-keys-url}) se cachea una hora; si una verificación falla se refresca UNA vez y se
 * reverifica (rotación). Si la clave acaba de descargarse para esta misma verificación no se vuelve a pedir. Sin estado compartido
 * salvo la caché atómica: seguro entre hilos. No registra cuerpo, firma ni clave.
 */
@Component
public class RealtimeKitWebhookVerifier {

    private static final Duration TTL = Duration.ofHours(1);
    private static final int MAX_KEY_RESPONSE = 16 * 1024;

    private record Cached(PublicKey key, Instant fetchedAt) { }

    private record Keys(int status, byte[] body) { }

    private final RealtimeKitProperties props;
    private final ObjectMapper mapper;
    private final HttpClient http;
    private final AtomicReference<Cached> cache = new AtomicReference<>();
    private final ExecutorService reader = Executors.newVirtualThreadPerTaskExecutor();

    public RealtimeKitWebhookVerifier(RealtimeKitProperties props, ObjectMapper mapper) {
        this.props = props;
        this.mapper = mapper;
        this.http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).connectTimeout(props.connectTimeout()).build();
    }

    public boolean verify(byte[] body, String signatureB64) {
        if (body == null || signatureB64 == null || signatureB64.isBlank()) return false;
        byte[] signature = decode(signatureB64.trim());
        if (signature == null) return false;
        Cached c = cache.get();
        boolean justFetched = false;
        if (c == null || c.fetchedAt().plus(TTL).isBefore(Instant.now())) {
            c = fetch();
            justFetched = true;
        }
        if (c == null) return false;
        if (check(c.key(), body, signature)) return true;
        if (justFetched) return false;
        c = fetch();
        return c != null && check(c.key(), body, signature);
    }

    private static byte[] decode(String s) {
        try {
            return Base64.getDecoder().decode(s);
        } catch (IllegalArgumentException e) {
            try {
                return Base64.getUrlDecoder().decode(s);
            } catch (IllegalArgumentException e2) {
                return null;
            }
        }
    }

    private static boolean check(PublicKey key, byte[] body, byte[] signature) {
        try {
            Signature s = Signature.getInstance("SHA256withRSA");
            s.initVerify(key);
            s.update(body);
            return s.verify(signature);
        } catch (java.security.GeneralSecurityException e) {
            return false;
        }
    }

    /** Descarga y guarda la clave vigente; {@code null} si el servicio no responde o la respuesta no sirve (la caché anterior se conserva). */
    private Cached fetch() {
        CompletableFuture<Keys> pending = null;
        try {
            HttpRequest req = HttpRequest.newBuilder(URI.create(props.webhookKeysUrl())).timeout(props.requestTimeout())
                    .header("Accept", "application/json").GET().build();
            pending = http.sendAsync(req, HttpResponse.BodyHandlers.ofInputStream())
                    .thenApplyAsync(r -> {
                        try (InputStream in = r.body()) {
                            return new Keys(r.statusCode(), in.readNBytes(MAX_KEY_RESPONSE + 1));
                        } catch (IOException e) {
                            throw new UncheckedIOException(e);
                        }
                    }, reader);
            Keys r = pending.get(props.requestTimeout().toMillis(), TimeUnit.MILLISECONDS);   // plazo total, cuerpo incluido
            if (r.status() != 200 || r.body().length > MAX_KEY_RESPONSE) return null;
            String pem = mapper.readTree(r.body()).path("data").path("publicKey").asString("");
            String der = pem.replaceAll("-----(BEGIN|END) PUBLIC KEY-----", "").replaceAll("\\s", "");
            if (der.isEmpty()) return null;
            PublicKey key = KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(Base64.getDecoder().decode(der)));
            Cached c = new Cached(key, Instant.now());
            cache.set(c);
            return c;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        } catch (ExecutionException | TimeoutException | JacksonException | java.security.GeneralSecurityException | IllegalArgumentException e) {
            return null;
        } finally {
            if (pending != null) pending.cancel(true);
        }
    }

    @PreDestroy
    void close() {
        reader.shutdownNow();
        http.close();
    }
}
