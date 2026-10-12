package cloud.aulasvirtuales.lms.gamification.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

/** Cola acotada de otorgamientos (revisión I1): nunca lanza, descarta con aviso y se apaga sin colgarse. */
@ExtendWith(OutputCaptureExtension.class)
class BadgeDispatcherTest {

    @Test
    void shutdownDrainsOrDropsQuietly(CapturedOutput output) throws Exception {
        BadgeDispatcher d = new BadgeDispatcher(1, 2, Duration.ofMillis(300));
        AtomicInteger ran = new AtomicInteger();
        d.submit("prueba", UUID.randomUUID(), ran::incrementAndGet);
        assertThat(d.awaitIdle(Duration.ofSeconds(5))).isTrue();
        assertThat(ran).hasValue(1);

        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch never = new CountDownLatch(1);
        d.submit("prueba", UUID.randomUUID(), () -> {
            started.countDown();
            try {
                never.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
        d.submit("prueba", UUID.randomUUID(), ran::incrementAndGet);   // en cola tras el bloqueado

        long t0 = System.nanoTime();
        assertThatCode(d::close).doesNotThrowAnyException();
        assertThat(Duration.ofNanos(System.nanoTime() - t0)).isLessThan(Duration.ofSeconds(5));
        assertThat(ran).hasValue(1);   // el encolado se descartó, el bloqueado se interrumpió
        assertThat(output.getOut()).contains("Apagado de las insignias: 1 otorgamiento(s) en cola descartado(s)");

        UUID late = UUID.randomUUID();
        assertThatCode(() -> d.submit("AnswerAccepted", late, ran::incrementAndGet)).doesNotThrowAnyException();
        assertThat(ran).hasValue(1);
        assertThat(output.getOut()).contains("Insignia descartada (AnswerAccepted del mensaje " + late + "): el despachador se está apagando");
    }

    @Test
    void aFailingTaskIsLoggedByClassAndNeverStopsTheWorker(CapturedOutput output) throws Exception {
        BadgeDispatcher d = new BadgeDispatcher(1, 10, Duration.ofSeconds(1));
        AtomicInteger ran = new AtomicInteger();
        d.submit("prueba", UUID.randomUUID(), () -> { throw new IllegalStateException("dato sensible"); });
        d.submit("prueba", UUID.randomUUID(), ran::incrementAndGet);
        assertThat(d.awaitIdle(Duration.ofSeconds(5))).isTrue();
        assertThat(ran).hasValue(1);
        assertThat(output.getOut()).contains("IllegalStateException").doesNotContain("dato sensible");
        d.close();
    }
}
