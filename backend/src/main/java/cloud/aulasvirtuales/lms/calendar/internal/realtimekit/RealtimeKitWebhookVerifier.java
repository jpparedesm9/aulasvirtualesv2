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
import java.time.Clock;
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
import java.util.concurrent.locks.ReentrantLock;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

/**
 * Verifica {@code rtk-signature} (spec 2026-11-03 §2.5): RSA-SHA256 en Base64 sobre los bytes crudos del cuerpo. La clave pública
 * (PEM en {@code data.publicKey} de {@code webhook-keys-url}) se cachea una hora. Reglas de refresco:
 * <ul>
 *   <li>Si la verificación falla se refresca UNA vez y se reverifica (rotación), salvo que la clave acabara de descargarse para esa misma
 *       verificación, o que el último intento de descarga sea de hace menos de {@code minRefreshInterval} (30 s): una firma inválida no
 *       puede provocar una descarga por petición.</li>
 *   <li>Una sola descarga a la vez (single-flight): quien llega con otra en curso usa la clave vigente; solo con la caché vacía espera.</li>
 *   <li>Una descarga fallida se recuerda {@code failureBackoff} (5 s): no se martilla el servicio. Si falla al caducar la hora, se SIGUE
 *       usando la clave caducada (un fallo pasajero de Cloudflare no puede rechazar los avisos legítimos, que con 4xx no se reintentan).</li>
 * </ul>
 * No registra cuerpo, firma ni clave.
 */
@Component
public class RealtimeKitWebhookVerifier {

    static final Duration DEFAULT_MIN_REFRESH_INTERVAL = Duration.ofSeconds(30);
    static final Duration DEFAULT_FAILURE_BACKOFF = Duration.ofSeconds(5);
    private static final Duration TTL = Duration.ofHours(1);
    private static final int MAX_KEY_RESPONSE = 16 * 1024;

    private record Cached(PublicKey key, Instant fetchedAt) { }

    private record Keys(int status, byte[] body) { }

    private final RealtimeKitProperties props;
    private final ObjectMapper mapper;
    private final Duration minRefreshInterval;
    private final Duration failureBackoff;
    private final Clock clock;
    private final HttpClient http;
    private final AtomicReference<Cached> cache = new AtomicReference<>();
    private final ReentrantLock refreshLock = new ReentrantLock();
    private final ExecutorService reader = Executors.newVirtualThreadPerTaskExecutor();
    // solo se tocan con refreshLock tomado
    private Instant lastAttempt, lastFailure;

    @Autowired
    public RealtimeKitWebhookVerifier(RealtimeKitProperties props, ObjectMapper mapper) {
        this(props, mapper, DEFAULT_MIN_REFRESH_INTERVAL, DEFAULT_FAILURE_BACKOFF, Clock.systemUTC());
    }

    /** Para pruebas: intervalos y reloj inyectables. */
    RealtimeKitWebhookVerifier(RealtimeKitProperties props, ObjectMapper mapper, Duration minRefreshInterval, Duration failureBackoff, Clock clock) {
        this.props = props;
        this.mapper = mapper;
        this.minRefreshInterval = minRefreshInterval;
        this.failureBackoff = failureBackoff;
        this.clock = clock;
        this.http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).connectTimeout(props.connectTimeout()).build();
    }

    public boolean verify(byte[] body, String signatureB64) {
        if (body == null || signatureB64 == null || signatureB64.isBlank()) return false;
        byte[] signature = decode(signatureB64.trim());
        if (signature == null) return false;
        Cached c = cache.get();
        if (c == null || c.fetchedAt().plus(TTL).isBefore(clock.instant())) {
            Cached refreshed = refresh(c, false);        // si falla, devuelve la caché vigente (caducada) o null
            boolean fetchedNow = refreshed != null && refreshed != c;
            c = refreshed;
            if (c == null) return false;
            if (check(c.key(), body, signature)) return true;
            if (fetchedNow) return false;                // la clave acaba de bajarse: no hay nada más que probar
        } else if (check(c.key(), body, signature)) {
            return true;
        }
        Cached rotated = refresh(c, true);
        return rotated != null && rotated != c && check(rotated.key(), body, signature);
    }

    /**
     * Devuelve la clave a usar tras intentar refrescar {@code seen}: la nueva, la que otro hilo acaba de poner, o la vigente si no se
     * pudo o no se debía refrescar. {@code onFailure}: el refresco lo pide una verificación fallida (sujeto al intervalo mínimo).
     */
    private Cached refresh(Cached seen, boolean onFailure) {
        if (seen == null) refreshLock.lock();           // sin clave no hay nada que usar: esperar a quien ya la descarga
        else if (!refreshLock.tryLock()) return cache.get();
        try {
            Cached now = cache.get();
            if (now != seen) return now;                // otro hilo ya la refrescó
            Instant t = clock.instant();
            if (lastFailure != null && t.isBefore(lastFailure.plus(failureBackoff))) return now;
            if (onFailure && lastAttempt != null && t.isBefore(lastAttempt.plus(minRefreshInterval))) return now;
            lastAttempt = t;
            Cached fetched = fetch();
            if (fetched == null) {
                lastFailure = clock.instant();
                return cache.get();
            }
            lastFailure = null;
            return fetched;
        } finally {
            refreshLock.unlock();
        }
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
            Cached c = new Cached(key, clock.instant());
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
