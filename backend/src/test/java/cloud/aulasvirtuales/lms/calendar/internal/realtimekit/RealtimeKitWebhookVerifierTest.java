package cloud.aulasvirtuales.lms.calendar.internal.realtimekit;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.support.FakeRealtimeKit;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** Verificación de {@code rtk-signature} (RSA-SHA256 en Base64 sobre los bytes crudos) contra la clave pública servida por {@link FakeRealtimeKit}. */
class RealtimeKitWebhookVerifierTest {

    /** Reloj que solo avanza cuando la prueba lo manda. */
    static final class TestClock extends Clock {
        private volatile Instant now = Instant.parse("2026-11-03T15:00:00Z");
        void advance(Duration d) { now = now.plus(d); }
        @Override public ZoneOffset getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(java.time.ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
    }

    private final FakeRealtimeKit fake = FakeRealtimeKit.get();
    private final TestClock clock = new TestClock();
    private final byte[] body = bytes("{\"event\":\"meeting.started\"}");

    @BeforeEach
    void setUp() { fake.reset(); }

    private RealtimeKitProperties props() {
        return new RealtimeKitProperties(fake.baseUrl(), fake.webhookKeysUrl(), Duration.ofSeconds(5), Duration.ofSeconds(15));
    }

    /** Intervalo mínimo entre refrescos por fallo y caché negativa elegidos por la prueba. */
    private RealtimeKitWebhookVerifier verifier(Duration minRefresh, Duration failureBackoff) {
        return new RealtimeKitWebhookVerifier(props(), JsonMapper.builder().build(), minRefresh, failureBackoff, clock);
    }

    private RealtimeKitWebhookVerifier verifier() { return verifier(Duration.ZERO, Duration.ofSeconds(5)); }

    private static byte[] bytes(String s) { return s.getBytes(StandardCharsets.UTF_8); }

    @Test
    void validSignaturePasses() {
        var verifier = verifier();
        assertThat(verifier.verify(body, fake.sign(body))).isTrue();
        assertThat(verifier.verify(body, fake.sign(body))).isTrue();
        assertThat(fake.keyFetches()).as("la clave se cachea").isEqualTo(1);
    }

    @Test
    void tamperedBodyFails() {
        var verifier = verifier();
        String signature = fake.sign(body);
        assertThat(verifier.verify(bytes("{\"event\":\"meeting.ended\"}"), signature)).isFalse();
        assertThat(verifier.verify(body, signature)).as("el original sigue valiendo").isTrue();
    }

    @Test
    void rotatedKeyIsRefetchedOnce() {
        var verifier = verifier();
        assertThat(verifier.verify(body, fake.sign(body))).isTrue();
        assertThat(fake.keyFetches()).isEqualTo(1);
        fake.rotateKeys();
        assertThat(verifier.verify(body, fake.sign(body))).isTrue();
        assertThat(fake.keyFetches()).isEqualTo(2);
        assertThat(verifier.verify(body, fake.sign(body))).isTrue();
        assertThat(fake.keyFetches()).as("la nueva clave también se cachea").isEqualTo(2);
    }

    @Test
    void badSignatureDoesNotRefetchTwice() {
        var verifier = verifier();
        assertThat(verifier.verify(body, fake.sign(body))).isTrue();
        assertThat(fake.keyFetches()).isEqualTo(1);
        assertThat(verifier.verify(body, "AAAA")).isFalse();
        assertThat(fake.keyFetches()).as("un único refresco por verificación fallida").isEqualTo(2);
    }

    @Test
    void invalidSignatureWithinTheMinimumIntervalDoesNotRefetch() {
        var verifier = verifier(Duration.ofSeconds(30), Duration.ofSeconds(5));
        assertThat(verifier.verify(body, fake.sign(body))).isTrue();
        assertThat(fake.keyFetches()).isEqualTo(1);
        for (int i = 0; i < 5; i++) assertThat(verifier.verify(body, "AAAA")).isFalse();
        assertThat(fake.keyFetches()).as("dentro de los 30 s, ninguna descarga por firma inválida").isEqualTo(1);
        clock.advance(Duration.ofSeconds(31));
        assertThat(verifier.verify(body, "AAAA")).isFalse();
        assertThat(fake.keyFetches()).as("pasado el intervalo vuelve a permitirse un refresco").isEqualTo(2);
        assertThat(verifier.verify(body, "AAAA")).isFalse();
        assertThat(fake.keyFetches()).isEqualTo(2);
    }

    @Test
    void coldCacheWithABadSignatureFetchesExactlyOnce() {
        var verifier = verifier();
        assertThat(verifier.verify(body, "AAAA")).isFalse();
        assertThat(fake.keyFetches()).isEqualTo(1);
    }

    @Test
    void staleKeyStillVerifiesAfterAFailedTtlRefresh() {
        var verifier = verifier();
        assertThat(verifier.verify(body, fake.sign(body))).isTrue();
        clock.advance(Duration.ofMinutes(61));
        fake.failKeyFetch(true);
        assertThat(verifier.verify(body, fake.sign(body))).as("un fallo pasajero del servicio de claves no rechaza avisos legítimos").isTrue();
        assertThat(fake.keyFetches()).isEqualTo(2);
        assertThat(verifier.verify(body, fake.sign(body))).isTrue();
        assertThat(fake.keyFetches()).as("la caché negativa evita insistir").isEqualTo(2);
        assertThat(verifier.verify(body, "AAAA")).isFalse();
        assertThat(fake.keyFetches()).isEqualTo(2);
    }

    @Test
    void ttlExpiryRefetches() {
        var verifier = verifier();
        assertThat(verifier.verify(body, fake.sign(body))).isTrue();
        clock.advance(Duration.ofMinutes(59));
        assertThat(verifier.verify(body, fake.sign(body))).isTrue();
        assertThat(fake.keyFetches()).as("dentro de la hora no se vuelve a pedir").isEqualTo(1);
        clock.advance(Duration.ofMinutes(2));
        fake.rotateKeys();
        assertThat(verifier.verify(body, fake.sign(body))).isTrue();
        assertThat(fake.keyFetches()).as("caducada la hora se descarga la nueva clave de una vez").isEqualTo(2);
    }

    @Test
    void failingKeyEndpointRejectsWithoutExceptionOrRetryStorm() {
        var verifier = verifier();
        fake.failKeyFetch(true);
        for (int i = 0; i < 6; i++) assertThat(verifier.verify(body, fake.sign(body))).isFalse();
        assertThat(fake.keyFetches()).as("la caché negativa frena los reintentos").isEqualTo(1);
        clock.advance(Duration.ofSeconds(6));
        fake.failKeyFetch(false);
        assertThat(verifier.verify(body, fake.sign(body))).isTrue();
        assertThat(fake.keyFetches()).isEqualTo(2);
    }

    @Test
    void concurrentColdVerificationsShareOneDownload() throws Exception {
        var verifier = verifier();
        int callers = 8;
        String signature = fake.sign(body);
        CountDownLatch go = new CountDownLatch(1);
        try (ExecutorService pool = Executors.newFixedThreadPool(callers)) {
            List<Future<Boolean>> results = new ArrayList<>();
            for (int i = 0; i < callers; i++) results.add(pool.submit(() -> {
                go.await();
                return verifier.verify(body, signature);
            }));
            go.countDown();
            for (Future<Boolean> r : results) assertThat(r.get()).isTrue();
        }
        assertThat(fake.keyFetches()).isEqualTo(1);
    }

    @Test
    void malformedSignaturesAreRejectedWithoutFetching() {
        var verifier = verifier();
        assertThat(verifier.verify(body, null)).isFalse();
        assertThat(verifier.verify(body, "")).isFalse();
        assertThat(verifier.verify(body, "no es base64 !!")).isFalse();
        assertThat(verifier.verify(null, "AAAA")).isFalse();
        assertThat(fake.keyFetches()).isZero();
    }
}
