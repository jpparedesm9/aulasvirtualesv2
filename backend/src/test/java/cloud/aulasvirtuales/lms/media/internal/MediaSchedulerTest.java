package cloud.aulasvirtuales.lms.media.internal;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import cloud.aulasvirtuales.lms.media.internal.videoservice.OriginsSync;
import cloud.aulasvirtuales.lms.media.internal.videoservice.VideoChunkIndexJobs;
import cloud.aulasvirtuales.lms.media.internal.videoservice.VideoKnowledgeJobs;
import cloud.aulasvirtuales.lms.tenancy.TenantLookup;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class MediaSchedulerTest {

    final TenantLookup tenants = mock(TenantLookup.class);
    final MediaJobs jobs = mock(MediaJobs.class);
    final OriginsSync origins = mock(OriginsSync.class);
    final VideoKnowledgeJobs knowledge = mock(VideoKnowledgeJobs.class);
    final VideoChunkIndexJobs index = mock(VideoChunkIndexJobs.class);
    final MediaScheduler scheduler = new MediaScheduler(tenants, jobs, origins, knowledge, index);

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

    @Test
    void originsAreSyncedOnlyWhenTheVideoServiceIsConfigured() {
        when(jobs.videoServiceConfigured()).thenReturn(false);
        scheduler.syncOrigins();
        verify(origins, never()).sync();
        when(jobs.videoServiceConfigured()).thenReturn(true);
        scheduler.syncOrigins();
        verify(origins, times(1)).sync();
    }

    @Test
    void aFailingOriginsSyncNeverReachesTheScheduler() {
        when(jobs.videoServiceConfigured()).thenReturn(true);
        when(origins.sync()).thenThrow(new IllegalStateException("servicio caído"));
        assertThatCode(scheduler::syncOrigins).doesNotThrowAnyException();
    }

    @Test
    void knowledgeIsIngestedPerInstitutionOnlyWithTheVideoService() {
        when(jobs.videoServiceConfigured()).thenReturn(false);
        scheduler.ingestKnowledge();
        verify(tenants, never()).activeTenantIds();
        verify(knowledge, never()).tick();

        when(jobs.videoServiceConfigured()).thenReturn(true);
        when(tenants.activeTenantIds()).thenReturn(List.of(UUID.randomUUID(), UUID.randomUUID()));
        when(knowledge.tick()).thenThrow(new IllegalStateException("fallo")).thenReturn(1);
        assertThatCode(scheduler::ingestKnowledge).doesNotThrowAnyException();
        verify(knowledge, times(2)).tick();
    }

    @Test
    void chunksAreIndexedPerInstitutionOnlyWhenTheIndexIsEnabled() {
        when(index.enabled()).thenReturn(false);
        scheduler.indexChunks();
        verify(tenants, never()).activeTenantIds();
        verify(index, never()).tick();

        when(index.enabled()).thenReturn(true);
        when(tenants.activeTenantIds()).thenReturn(List.of(UUID.randomUUID(), UUID.randomUUID()));
        org.mockito.Mockito.doThrow(new IllegalStateException("fallo")).doNothing().when(index).tick();
        assertThatCode(scheduler::indexChunks).doesNotThrowAnyException();
        verify(index, times(2)).tick();
    }

    @Test
    void aFailureListingTheInstitutionsNeverReachesTheIndexScheduler() {
        when(index.enabled()).thenReturn(true);
        when(tenants.activeTenantIds()).thenThrow(new IllegalStateException("base de datos caída"));
        assertThatCode(scheduler::indexChunks).doesNotThrowAnyException();
    }
}
