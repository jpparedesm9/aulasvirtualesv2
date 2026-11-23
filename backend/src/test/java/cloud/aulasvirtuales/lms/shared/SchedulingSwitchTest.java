package cloud.aulasvirtuales.lms.shared;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.scheduling.config.ScheduledTaskHolder;

/**
 * Class: SchedulingSwitchTest
 *
 * {@code app.scheduling.enabled=false} (the test profile and the {@code platform} profile) must leave no periodic task of the application
 * registered. A library on the classpath can switch Spring's scheduling on by itself (spring-modulith-moments brings its own
 * {@code @EnableScheduling}), so a {@code @Scheduled} method on a bean that always exists runs in the background of every cached test
 * context, against the shared database and the shared PayPal fake, and races with the tests that call the same job directly.
 */
class SchedulingSwitchTest extends AbstractIntegrationTest {

    @Autowired ApplicationContext context;

    @Test
    void noPeriodicTaskOfTheApplicationIsRegisteredWhenSchedulingIsSwitchedOff() {
        List<String> ours = context.getBeansOfType(ScheduledTaskHolder.class).values().stream()
                .flatMap(holder -> holder.getScheduledTasks().stream())
                .map(task -> task.getTask().toString())
                .filter(task -> task.contains("cloud.aulasvirtuales"))
                .sorted().toList();
        assertThat(ours).as("periodic tasks registered although app.scheduling.enabled=false").isEmpty();
    }
}
