package cloud.aulasvirtuales.lms.shared.db;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class SessionTryLockTest extends AbstractIntegrationTest {
    @Autowired DataSource dataSource;
    @Autowired SessionTryLock locks;

    @Test
    void whileOneReplicaHoldsTheLockTheOtherRunsNothing() {
        SessionTryLock other = new SessionTryLock(dataSource);   // la otra réplica: su propia conexión
        AtomicInteger runs = new AtomicInteger();
        String key = "test-job:" + java.util.UUID.randomUUID();
        Boolean outer = locks.withTryLock(key, () -> {
            runs.incrementAndGet();
            assertThat(other.runWithTryLock(key, runs::incrementAndGet)).isFalse();   // ocupado: no se ejecuta
            return Boolean.TRUE;
        });
        assertThat(outer).isTrue();
        assertThat(runs).hasValue(1);
        assertThat(other.runWithTryLock(key, runs::incrementAndGet)).isTrue();         // soltado al terminar
        assertThat(runs).hasValue(2);
    }

    @Test
    void differentKeysDoNotBlockEachOther() {
        SessionTryLock other = new SessionTryLock(dataSource);
        assertThat(locks.withTryLock("test-job:a", () -> other.runWithTryLock("test-job:b", () -> { }))).isTrue();
    }

    @Test
    void aFailingJobStillReleasesTheLock() {
        String key = "test-job:" + java.util.UUID.randomUUID();
        try {
            locks.runWithTryLock(key, () -> { throw new IllegalStateException("falla"); });
        } catch (IllegalStateException expected) {
            // el trabajo falló dentro del candado
        }
        assertThat(new SessionTryLock(dataSource).runWithTryLock(key, () -> { })).isTrue();
    }

    @Test
    void unlockedAlwaysRuns() {
        assertThat(SessionTryLock.UNLOCKED.runWithTryLock("x", () -> { })).isTrue();
    }
}
