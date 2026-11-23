package cloud.aulasvirtuales.lms.billing.internal;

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
 * Class: BillingSchedulerTest
 *
 * The periodic triggers of billing exist only with {@code app.scheduling.enabled}, even when Spring's scheduling is switched on by
 * something else (here {@link Scheduling}; in the application, a library), and each one runs its job.
 */
class BillingSchedulerTest {

    /** Scheduling switched on from outside {@code SchedulingConfig}, as spring-modulith-moments does in the real context. */
    @Configuration
    @EnableScheduling
    static class Scheduling { }

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withBean(BillingReconciler.class, () -> mock(BillingReconciler.class))
            .withBean(LostRefundRecovery.class, () -> mock(LostRefundRecovery.class))
            .withUserConfiguration(Scheduling.class, BillingScheduler.class);

    private static List<String> tasks(ApplicationContext ctx) {
        return ctx.getBeansOfType(ScheduledTaskHolder.class).values().stream()
                .flatMap(holder -> holder.getScheduledTasks().stream()).map(task -> task.getTask().toString()).sorted().toList();
    }

    @Test
    void noBillingTaskIsRegisteredWhenSchedulingIsSwitchedOff() {
        runner.withPropertyValues("app.scheduling.enabled=false").run(ctx -> {
            assertThat(ctx).doesNotHaveBean(BillingScheduler.class);
            assertThat(tasks(ctx)).isEmpty();
        });
    }

    @Test
    void theThreeBillingTasksAreRegisteredByDefault() {
        String scheduler = BillingScheduler.class.getName();
        runner.run(ctx -> assertThat(tasks(ctx))
                .containsExactly(scheduler + ".recoverLostRefunds", scheduler + ".retryCancels", scheduler + ".sweep"));
    }

    @Test
    void eachTriggerRunsItsJob() {
        BillingReconciler reconciler = mock(BillingReconciler.class);
        LostRefundRecovery lostRefunds = mock(LostRefundRecovery.class);
        BillingScheduler scheduler = new BillingScheduler(reconciler, lostRefunds);

        scheduler.sweep();
        verify(reconciler).tick();
        scheduler.retryCancels();
        verify(reconciler).retryCancels();
        scheduler.recoverLostRefunds();
        verify(lostRefunds).tick();
        verifyNoMoreInteractions(reconciler, lostRefunds);
    }
}
