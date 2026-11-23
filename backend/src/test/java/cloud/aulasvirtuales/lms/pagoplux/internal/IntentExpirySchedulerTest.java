package cloud.aulasvirtuales.lms.pagoplux.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.config.ScheduledTaskHolder;

/**
 * Class: IntentExpirySchedulerTest
 *
 * The periodic trigger of the PagoPlux job exists only with {@code app.scheduling.enabled}, even when Spring's scheduling is switched on
 * by something else (here {@link Scheduling}; in the application, a library), and it runs the job.
 */
class IntentExpirySchedulerTest {

    /** Scheduling switched on from outside {@code SchedulingConfig}, as spring-modulith-moments does in the real context. */
    @Configuration
    @EnableScheduling
    static class Scheduling { }

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withBean(IntentExpiryJob.class, () -> mock(IntentExpiryJob.class))
            .withUserConfiguration(Scheduling.class, IntentExpiryScheduler.class);

    private static List<String> tasks(ApplicationContext ctx) {
        return ctx.getBeansOfType(ScheduledTaskHolder.class).values().stream()
                .flatMap(holder -> holder.getScheduledTasks().stream()).map(task -> task.getTask().toString()).sorted().toList();
    }

    @Test
    void noTaskIsRegisteredWhenSchedulingIsSwitchedOff() {
        runner.withPropertyValues("app.scheduling.enabled=false").run(ctx -> {
            assertThat(ctx).doesNotHaveBean(IntentExpiryScheduler.class);
            assertThat(tasks(ctx)).isEmpty();
        });
    }

    @Test
    void theTaskIsRegisteredByDefault() {
        runner.run(ctx -> assertThat(tasks(ctx)).containsExactly(IntentExpiryScheduler.class.getName() + ".run"));
    }

    @Test
    void theTriggerRunsTheJob() {
        IntentExpiryJob job = mock(IntentExpiryJob.class);

        new IntentExpiryScheduler(job).run();

        verify(job).run();
        verifyNoMoreInteractions(job);
    }
}
