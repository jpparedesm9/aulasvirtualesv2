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
 * Class: RealtimeKitWebhookVerifier
 *
 * Verifies {@code rtk-signature} (spec 2026-11-03 §2.5): RSA-SHA256 in Base64 over the raw bytes of the body. The public key
 * (PEM in {@code data.publicKey} of {@code webhook-keys-url}) is cached for one hour. Refresh rules:
 *
 * - If verification fails it refreshes ONCE and reverifies (rotation), unless the key had just been downloaded for that same
 *   verification, or the last download attempt was less than {@code minRefreshInterval} (30 s) ago: an invalid signature cannot
 *   trigger a download per request.
 * - Only one download at a time (single-flight): whoever arrives with another in progress uses the current key; only with an empty cache does it wait.
 * - A failed download is remembered for {@code failureBackoff} (5 s): the service is not hammered. If it fails when the hour expires, the expired
 *   key KEEPS being used (a transient Cloudflare failure cannot reject legitimate notices, which are not retried on 4xx).
 *
 * It does not log the body, signature or key.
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
    // only touched with refreshLock held
    private Instant lastAttempt, lastFailure;

    @Autowired
    public RealtimeKitWebhookVerifier(RealtimeKitProperties props, ObjectMapper mapper) {
        this(props, mapper, DEFAULT_MIN_REFRESH_INTERVAL, DEFAULT_FAILURE_BACKOFF, Clock.systemUTC());
    }

    /**
     * Function: RealtimeKitWebhookVerifier
     *
     * For tests: injectable intervals and clock.
     */
    RealtimeKitWebhookVerifier(RealtimeKitProperties props, ObjectMapper mapper, Duration minRefreshInterval, Duration failureBackoff, Clock clock) {
        this.props = props;
        this.mapper = mapper;
        this.minRefreshInterval = minRefreshInterval;
        this.failureBackoff = failureBackoff;
        this.clock = clock;
        this.http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).connectTimeout(props.connectTimeout()).build();
    }

    /**
     * Function: verify
     *
     * Checks the notice's signature against the current public key (and, if it fails, against the rotated one, per the class rules).
     *
     * Parameters:
     *
     *    body         - Raw bytes of the body as they arrived (not the reserialized JSON).
     *    signatureB64 - Value of the {@code rtk-signature} header, in standard or URL-safe Base64.
     *
     * Returns:
     *
     *    {@code true} only if the signature is valid; {@code false} if something is missing, it does not decode or there is no usable key.
     */
    public boolean verify(byte[] body, String signatureB64) {
        if (body == null || signatureB64 == null || signatureB64.isBlank()) return false;
        byte[] signature = decode(signatureB64.trim());
        if (signature == null) return false;
        Cached c = cache.get();
        if (c == null || c.fetchedAt().plus(TTL).isBefore(clock.instant())) {
            Cached refreshed = refresh(c, false);        // if it fails, it returns the current (expired) cache or null
            boolean fetchedNow = refreshed != null && refreshed != c;
            c = refreshed;
            if (c == null) return false;
            if (check(c.key(), body, signature)) return true;
            if (fetchedNow) return false;                // the key was just downloaded: there is nothing else to try
        } else if (check(c.key(), body, signature)) {
            return true;
        }
        Cached rotated = refresh(c, true);
        return rotated != null && rotated != c && check(rotated.key(), body, signature);
    }

    /**
     * Function: refresh
     *
     * Returns the key to use after trying to refresh {@code seen}: the new one, the one another thread just put, or the current one if it
     * could not or should not be refreshed. {@code onFailure}: the refresh is requested by a failed verification (subject to the minimum interval).
     */
    private Cached refresh(Cached seen, boolean onFailure) {
        if (seen == null) refreshLock.lock();           // with no key there is nothing to use: wait for whoever is already downloading it
        else if (!refreshLock.tryLock()) return cache.get();
        try {
            Cached now = cache.get();
            if (now != seen) return now;                // another thread already refreshed it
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

    /**
     * Function: fetch
     *
     * Downloads and stores the current key; {@code null} if the service does not respond or the response is useless (the previous cache is kept).
     */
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
            Keys r = pending.get(props.requestTimeout().toMillis(), TimeUnit.MILLISECONDS);   // total deadline, body included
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
