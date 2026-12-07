package cloud.aulasvirtuales.lms.calendar.internal;

import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.calendar.internal.nexora.NexoraSecretRefresher;
import cloud.aulasvirtuales.lms.notification.Notifications;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

/** The calendar pass collects the Nexora secret at most every 10 minutes, however many institutions it visits. */
class CalendarJobsNexoraTest extends AbstractIntegrationTest {
    @Autowired CalendarJobs jobs;
    @Autowired TestFixtures fixtures;
    @MockitoBean NexoraSecretRefresher refresher;
    @MockitoBean Notifications notifications;
    @MockitoBean CalendarClock clock;

    @BeforeEach
    void pinClock() { when(clock.now()).thenReturn(Instant.parse("2026-10-15T12:00:00Z")); }

    /** One test on purpose: the window lives in the shared {@code CalendarJobs} singleton, so the passes must follow each other in time. */
    @Test
    void refreshesAtMostOncePerTenMinutesAndAFailureStopsNothing() {
        var t = fixtures.provision("cjnx");
        Instant now = Instant.parse("2026-12-06T10:00:00Z");
        TenantContext.runAs(t.tenantId(), () -> {
            jobs.tick(now);
            jobs.tick(now);                                   // another institution in the same pass
            jobs.tick(now.plus(Duration.ofMinutes(9)));       // still inside the window
            verify(refresher, times(1)).refresh();
            jobs.tick(now.plus(Duration.ofMinutes(10)));      // the window is over
            verify(refresher, times(2)).refresh();

            // a failing refresh is contained, and the failed call still opens a window (Nexora limits "connect")
            doThrow(new IllegalStateException("boom")).when(refresher).refresh();
            jobs.tick(now.plus(Duration.ofMinutes(20)));
            jobs.tick(now.plus(Duration.ofMinutes(21)));
            verify(refresher, times(3)).refresh();
        });
    }
}
