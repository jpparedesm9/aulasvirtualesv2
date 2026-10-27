package cloud.aulasvirtuales.lms.media.internal;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import cloud.aulasvirtuales.lms.billing.Entitlement;
import cloud.aulasvirtuales.lms.billing.Entitlements;
import cloud.aulasvirtuales.lms.billing.PlanKind;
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
    final Entitlements entitlements = mock(Entitlements.class);
    final MediaScheduler scheduler = new MediaScheduler(tenants, jobs, origins, knowledge, index, entitlements);

    static final Entitlement WITH_AI = new Entitlement("BASIC", PlanKind.COMMUNITY, 50, 1, true, false, null, null, false);
    static final Entitlement WITHOUT_AI = new Entitlement("FREE", PlanKind.FREE, 5, 1, false, false, null, null, false);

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
        when(entitlements.current(org.mockito.ArgumentMatchers.any())).thenReturn(WITH_AI);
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

    @Test
    void institutionsWithoutAiInTheirPlanAreNotIndexed() {
        UUID free = UUID.randomUUID();
        UUID paid = UUID.randomUUID();
        java.util.List<UUID> ran = new java.util.ArrayList<>();
        when(index.enabled()).thenReturn(true);
        when(tenants.activeTenantIds()).thenReturn(List.of(free, paid));
        when(entitlements.current(free)).thenReturn(WITHOUT_AI);
        when(entitlements.current(paid)).thenReturn(WITH_AI);
        org.mockito.Mockito.doAnswer(inv -> {
            ran.add(cloud.aulasvirtuales.lms.shared.tenant.TenantContext.require());
            return null;
        }).when(index).tick();

        scheduler.indexChunks();

        org.assertj.core.api.Assertions.assertThat(ran).as("sin IA en el plan no se gasta embedding").containsExactly(paid);
    }
}
