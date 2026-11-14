package cloud.aulasvirtuales.lms.quiz.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** El freno de la clave de acceso: 10 fallos por persona y cuestionario en un minuto; la ventana se desliza con el reloj. */
class QuizPasswordThrottleTest {

    private Instant now = Instant.parse("2026-11-14T10:00:00Z");
    private final QuizPasswordThrottle throttle = new QuizPasswordThrottle(new InstantSource() {
        @Override public Instant instant() { return now; }
    });
    private final UUID tenant = UUID.randomUUID();
    private final UUID ana = UUID.randomUUID();
    private final UUID beto = UUID.randomUUID();
    private final UUID quiz = UUID.randomUUID();
    private final UUID other = UUID.randomUUID();

    private void fail(int times, UUID user, UUID item) {
        for (int i = 0; i < times; i++) {
            throttle.check(tenant, user, item);
            throttle.failed(tenant, user, item);
            now = now.plusSeconds(1);
        }
    }

    private DomainException limited(UUID user, UUID item) {
        return catchThrowableOfType(DomainException.class, () -> throttle.check(tenant, user, item));
    }

    @Test
    void tenFailuresInAMinuteBlockUntilTheOldestLeavesTheWindow() {
        fail(10, ana, quiz);                                   // fallos a las 10:00:00 … 10:00:09; ahora 10:00:10
        DomainException e = limited(ana, quiz);
        assertThat(e).isNotNull();
        assertThat(e.code()).isEqualTo(ErrorCode.RATE_LIMITED);
        assertThat(e.properties()).containsEntry("retryAfterSeconds", 50L);   // el primero sale a las 10:01:00

        now = Instant.parse("2026-11-14T10:00:59Z");
        assertThat(limited(ana, quiz)).isNotNull();
        now = Instant.parse("2026-11-14T10:01:00Z");
        assertThatCode(() -> throttle.check(tenant, ana, quiz)).doesNotThrowAnyException();   // queda espacio para uno más
        throttle.failed(tenant, ana, quiz);
        assertThat(limited(ana, quiz).properties()).containsEntry("retryAfterSeconds", 1L);
    }

    @Test
    void nineFailuresDoNotBlockAndTheBudgetIsPerPersonAndQuiz() {
        fail(9, ana, quiz);
        assertThatCode(() -> throttle.check(tenant, ana, quiz)).doesNotThrowAnyException();
        fail(1, ana, quiz);
        assertThat(limited(ana, quiz)).isNotNull();
        assertThatCode(() -> throttle.check(tenant, beto, quiz)).doesNotThrowAnyException();
        assertThatCode(() -> throttle.check(tenant, ana, other)).doesNotThrowAnyException();
        assertThatCode(() -> throttle.check(UUID.randomUUID(), ana, quiz)).doesNotThrowAnyException();
    }

    @Test
    void oldFailuresDoNotCount() {
        fail(9, ana, quiz);
        now = now.plus(Duration.ofMinutes(2));
        fail(9, ana, quiz);
        assertThatCode(() -> throttle.check(tenant, ana, quiz)).doesNotThrowAnyException();
    }
}
