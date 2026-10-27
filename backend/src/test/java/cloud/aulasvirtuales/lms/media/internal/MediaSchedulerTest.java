package cloud.aulasvirtuales.lms.media.internal;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import cloud.aulasvirtuales.lms.tenancy.TenantLookup;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class MediaSchedulerTest {

    final TenantLookup tenants = mock(TenantLookup.class);
    final MediaJobs jobs = mock(MediaJobs.class);
    final MediaScheduler scheduler = new MediaScheduler(tenants, jobs);

    @Test
    void withoutBunnyThePollDoesNotEvenListTheInstitutions() {
        when(jobs.bunnyConfigured()).thenReturn(false);
        scheduler.poll();
        verify(tenants, never()).activeTenantIds();
        verify(jobs, never()).pollPending();
    }

    @Test
    void withOnlyTheVideoServiceThePollStillRuns() {
        when(jobs.bunnyConfigured()).thenReturn(false);
        when(jobs.videoServiceConfigured()).thenReturn(true);
        when(tenants.activeTenantIds()).thenReturn(List.of(UUID.randomUUID()));
        scheduler.poll();
        verify(jobs, times(1)).pollPending();
    }

    @Test
    void aFailureListingTheInstitutionsNeverReachesTheScheduler() {
        when(jobs.bunnyConfigured()).thenReturn(true);
        when(tenants.activeTenantIds()).thenThrow(new IllegalStateException("base de datos caída"));
        assertThatCode(scheduler::poll).doesNotThrowAnyException();
    }

    @Test
    void oneInstitutionFailingDoesNotStopTheOthers() {
        when(jobs.bunnyConfigured()).thenReturn(true);
        when(tenants.activeTenantIds()).thenReturn(List.of(UUID.randomUUID(), UUID.randomUUID()));
        when(jobs.pollPending()).thenThrow(new IllegalStateException("fallo")).thenReturn(0);
        assertThatCode(scheduler::poll).doesNotThrowAnyException();
        verify(jobs, times(2)).pollPending();
    }
}
