package cloud.aulasvirtuales.lms.auth.internal.sso.oidc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.support.FakeOidc;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * Caché del descubrimiento frente a un proveedor lento o caído (final review I1): con hilos virtuales en JDK 21, una descarga
 * bloqueante dentro de un {@code synchronized} fija el hilo portador; varios ingresos a la vez dejaban el backend sin portadores.
 */
class OidcDiscoveryTest {

    final FakeOidc fake = FakeOidc.get();

    @BeforeEach
    void setUp() { fake.reset(); }

    @AfterEach
    void tearDown() { fake.reset(); }

    OidcProperties props(Duration timeout) {
        return new OidcProperties(null, fake.baseUrl(), fake.baseUrl(), timeout, null, null, null, null);
    }

    /** Reloj que el test adelanta a mano. */
    static final class TestClock extends Clock {
        final AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-11-12T07:30:00Z"));

        void advance(Duration d) { now.updateAndGet(i -> i.plus(d)); }

        @Override public ZoneId getZone() { return ZoneOffset.UTC; }

        @Override public Clock withZone(ZoneId zone) { return this; }

        @Override public Instant instant() { return now.get(); }
    }

    @Test
    void concurrentSignInsAgainstAStalledProviderShareOneFetchAndNeverStarveOtherRequests() throws Exception {
        Duration timeout = Duration.ofSeconds(1);
        OidcDiscovery discovery = new OidcDiscovery(props(timeout));
        fake.stallBody(FakeOidc.GOOGLE_DISCOVERY_PATH, Duration.ofSeconds(5));
        // más hilos que portadores: si alguno se fija dentro de un monitor, el planificador de hilos virtuales se queda sin ellos
        int n = Math.max(20, 2 * Runtime.getRuntime().availableProcessors());
        CountDownLatch go = new CountDownLatch(1);
        List<Thread> signIns = new ArrayList<>();
        List<Throwable> outcomes = java.util.Collections.synchronizedList(new ArrayList<>());
        for (int i = 0; i < n; i++) {
            signIns.add(Thread.ofVirtual().start(() -> {
                try {
                    go.await();
                    discovery.metadata("google");
                    outcomes.add(null);
                } catch (Throwable t) {
                    outcomes.add(t);
                }
            }));
        }
        long start = System.nanoTime();
        go.countDown();
        while (fake.hits(FakeOidc.GOOGLE_DISCOVERY_PATH) == 0 && System.nanoTime() - start < timeout.toNanos()) Thread.sleep(5);
        Thread.sleep(100);   // los demás ya están esperando al primero

        // otra petición del mismo backend (un ingreso con contraseña, cualquier API) sigue corriendo mientras tanto
        CountDownLatch other = new CountDownLatch(1);
        long otherStart = System.nanoTime();
        Thread.ofVirtual().start(other::countDown);
        assertThat(other.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(Duration.ofNanos(System.nanoTime() - otherStart)).isLessThan(Duration.ofMillis(500));

        for (Thread t : signIns) t.join(Duration.ofSeconds(60));
        Duration elapsed = Duration.ofNanos(System.nanoTime() - start);
        assertThat(outcomes).hasSize(n).allSatisfy(t -> assertThat(t).isInstanceOf(OidcDiscovery.DiscoveryException.class));
        // todos se rinden en torno a un plazo (no n plazos en cola) y el proveedor recibe una sola petición
        assertThat(elapsed).isLessThan(timeout.multipliedBy(3));
        assertThat(fake.hits(FakeOidc.GOOGLE_DISCOVERY_PATH)).isLessThanOrEqualTo(2);
    }

    @Test
    void theLastGoodDocumentIsServedWhenARefreshFails() {
        TestClock clock = new TestClock();
        OidcDiscovery discovery = new OidcDiscovery(props(Duration.ofMillis(500)), clock);
        JsonNode good = discovery.metadata("google");
        assertThat(fake.hits(FakeOidc.GOOGLE_DISCOVERY_PATH)).isEqualTo(1);

        // vence la hora y el proveedor está caído: sigue el documento anterior
        clock.advance(OidcDiscovery.CACHE_TTL.plusSeconds(1));
        fake.failWith(503);
        assertThat(discovery.metadata("google")).isEqualTo(good);
        assertThat(fake.hits(FakeOidc.GOOGLE_DISCOVERY_PATH)).isEqualTo(2);

        // no se pregunta en cada ingreso: se reintenta pasado un rato
        assertThat(discovery.metadata("google")).isEqualTo(good);
        assertThat(fake.hits(FakeOidc.GOOGLE_DISCOVERY_PATH)).isEqualTo(2);
        clock.advance(OidcDiscovery.RETRY_AFTER_FAILURE.plusSeconds(1));
        assertThat(discovery.metadata("google")).isEqualTo(good);
        assertThat(fake.hits(FakeOidc.GOOGLE_DISCOVERY_PATH)).isEqualTo(3);

        // un cuerpo colgado también cae al documento anterior, dentro del plazo
        fake.reset();
        fake.stallBody(FakeOidc.GOOGLE_DISCOVERY_PATH, Duration.ofSeconds(5));
        clock.advance(OidcDiscovery.RETRY_AFTER_FAILURE.plusSeconds(1));
        long start = System.nanoTime();
        assertThat(discovery.metadata("google")).isEqualTo(good);
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(3));

        // pasado el tope, un documento tan viejo ya no se sirve
        fake.reset();
        fake.failWith(503);
        clock.advance(OidcDiscovery.MAX_AGE_ON_FAILURE);
        assertThatThrownBy(() -> discovery.metadata("google")).isInstanceOf(OidcDiscovery.DiscoveryException.class)
                .hasMessageContaining("discovery status 503");

        // el proveedor vuelve: documento nuevo
        fake.reset();
        assertThat(discovery.metadata("google").path("issuer").asString()).isEqualTo(fake.baseUrl());
    }

    @Test
    void aFailureWithoutAnyCachedDocumentIsNotCached() {
        OidcDiscovery discovery = new OidcDiscovery(props(Duration.ofMillis(500)));
        fake.failWith(503);
        assertThatThrownBy(() -> discovery.metadata("microsoft")).isInstanceOf(OidcDiscovery.DiscoveryException.class);
        fake.reset();
        assertThat(discovery.metadata("microsoft").path("token_endpoint").asString()).endsWith(FakeOidc.MICROSOFT_TOKEN_PATH);
        assertThat(fake.hits(FakeOidc.MICROSOFT_DISCOVERY_PATH)).isEqualTo(1);
    }

    @Test
    void anUnknownProviderIsRefusedWithoutCaching() {
        OidcDiscovery discovery = new OidcDiscovery(props(Duration.ofMillis(500)));
        assertThatThrownBy(() -> discovery.metadata("github")).isInstanceOf(IllegalArgumentException.class);
    }
}
