package cloud.aulasvirtuales.lms.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.identity.internal.domain.AppUser;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class AppUserLockoutTest {

    private static final Duration WINDOW = Duration.ofMinutes(30);
    private static final Duration LOCK = Duration.ofMinutes(15);
    private static final Instant T0 = Instant.parse("2026-01-01T10:00:00Z");

    private AppUser user() { return new AppUser("ana", "ana@x.test", "Ana", "es"); }

    @Test
    void failuresOlderThanWindowResetTheCounter() {
        AppUser u = user();
        u.recordFailedLogin(T0, 3, WINDOW, LOCK);
        u.recordFailedLogin(T0.plusSeconds(60), 3, WINDOW, LOCK);
        assertThat(u.getFailedLoginCount()).isEqualTo(2);

        // Pasada la ventana desde el último fallo, el contador vuelve a empezar.
        u.recordFailedLogin(T0.plusSeconds(60).plus(WINDOW).plusSeconds(1), 3, WINDOW, LOCK);
        assertThat(u.getFailedLoginCount()).isEqualTo(1);
        assertThat(u.getLockedUntil()).isNull();
    }

    @Test
    void reachingThresholdLocksUntilNowPlusDuration() {
        AppUser u = user();
        u.recordFailedLogin(T0, 3, WINDOW, LOCK);
        u.recordFailedLogin(T0.plusSeconds(1), 3, WINDOW, LOCK);
        assertThat(u.getLockedUntil()).isNull();
        Instant third = T0.plusSeconds(2);
        u.recordFailedLogin(third, 3, WINDOW, LOCK);
        assertThat(u.getLockedUntil()).isEqualTo(third.plus(LOCK));
        assertThat(u.isLocked(third)).isTrue();
    }

    @Test
    void isNotLockedOnceLockedUntilHasPassed() {
        AppUser u = user();
        u.recordFailedLogin(T0, 1, WINDOW, LOCK);
        Instant until = T0.plus(LOCK);
        assertThat(u.isLocked(until.minusSeconds(1))).isTrue();
        assertThat(u.isLocked(until)).isFalse();
        assertThat(u.isLocked(until.plusSeconds(1))).isFalse();
    }

    @Test
    void successfulLoginClearsEverything() {
        AppUser u = user();
        u.recordFailedLogin(T0, 1, WINDOW, LOCK);
        u.recordSuccessfulLogin(T0.plusSeconds(5));
        assertThat(u.getFailedLoginCount()).isZero();
        assertThat(u.getLastFailedLoginAt()).isNull();
        assertThat(u.getLockedUntil()).isNull();
        assertThat(u.getLastLoginAt()).isEqualTo(T0.plusSeconds(5));
        assertThat(u.isLocked(T0.plusSeconds(6))).isFalse();
    }

    @Test
    void zeroThresholdNeverLocks() {
        AppUser u = user();
        for (int i = 0; i < 50; i++) u.recordFailedLogin(T0.plusSeconds(i), 0, WINDOW, LOCK);
        assertThat(u.getFailedLoginCount()).isEqualTo(50);
        assertThat(u.getLockedUntil()).isNull();
        assertThat(u.isLocked(T0.plusSeconds(60))).isFalse();
    }
}
