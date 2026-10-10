package cloud.aulasvirtuales.lms.ai.internal.resilience;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class AiCircuitBreakerTest {

    final AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-10-10T00:00:00Z"));
    final Clock clock = new Clock() {
        @Override public java.time.ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(java.time.ZoneId zone) { return this; }
        @Override public Instant instant() { return now.get(); }
    };
    final AiCircuitBreaker breaker = new AiCircuitBreaker(clock);

    @Test
    void opensAtFiftyPercentFailuresWithinWindowAndHalfOpensAfterThirtySeconds() {
        for (int i = 0; i < 10; i++) breaker.record("m", true);
        for (int i = 0; i < 9; i++) breaker.record("m", false);
        assertThat(breaker.allows("m")).isTrue();            // 9/19 < 50 %
        breaker.record("m", false);                           // 10/20 = 50 %
        assertThat(breaker.isOpen("m")).isTrue();
        assertThat(breaker.allows("m")).isFalse();
        now.set(now.get().plus(Duration.ofSeconds(31)));
        assertThat(breaker.allows("m")).isTrue();             // media apertura: una llamada de prueba
        assertThat(breaker.allows("m")).isFalse();            // la segunda espera el resultado
        breaker.record("m", true);
        assertThat(breaker.allows("m")).isTrue();             // cerrado y ventana limpia
        assertThat(breaker.isOpen("m")).isFalse();
    }

    @Test
    void failedProbeReopens() {
        for (int i = 0; i < 20; i++) breaker.record("x", false);
        now.set(now.get().plus(Duration.ofSeconds(31)));
        assertThat(breaker.allows("x")).isTrue();
        breaker.record("x", false);
        assertThat(breaker.allows("x")).isFalse();
    }

    @Test
    void fewCallsNeverOpen() {
        for (int i = 0; i < 4; i++) breaker.record("y", false);
        assertThat(breaker.allows("y")).isTrue();             // menos de 5 muestras: sin juicio
    }

    @Test
    void unrecordedProbeExpiresAndGrantsAFreshProbe() {
        for (int i = 0; i < 20; i++) breaker.record("z", false);
        now.set(now.get().plus(Duration.ofSeconds(31)));
        assertThat(breaker.allows("z")).isTrue();             // la prueba se concede...
        assertThat(breaker.allows("z")).isFalse();            // ...y la segunda espera
        now.set(now.get().plus(Duration.ofSeconds(31)));      // la prueba nunca se registró
        assertThat(breaker.allows("z")).isTrue();             // se concede una prueba nueva
        assertThat(breaker.allows("z")).isFalse();
    }
}
