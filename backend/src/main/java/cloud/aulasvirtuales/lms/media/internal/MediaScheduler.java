package cloud.aulasvirtuales.lms.media.internal;

import cloud.aulasvirtuales.lms.billing.Entitlements;
import cloud.aulasvirtuales.lms.media.internal.videoservice.OriginsSync;
import cloud.aulasvirtuales.lms.media.internal.videoservice.VideoChunkIndexJobs;
import cloud.aulasvirtuales.lms.media.internal.videoservice.VideoKnowledgeJobs;
import cloud.aulasvirtuales.lms.media.internal.videoservice.VideoServiceClients;
import cloud.aulasvirtuales.lms.shared.db.SessionTryLock;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.tenancy.TenantLookup;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Class: MediaScheduler
 *
 * Backup polling of video states, remote deletion queue, sync of the video service's allowed origins and ingestion of the knowledge of
 * its analyses (off with app.scheduling.enabled=false, i.e. in platform-app).
 */
@Component
@ConditionalOnProperty(name = "app.scheduling.enabled", havingValue = "true", matchIfMissing = true)
class MediaScheduler {
    private static final Logger log = LoggerFactory.getLogger(MediaScheduler.class);

    private final TenantLookup tenants;
    private final MediaJobs jobs;
    private final OriginsSync origins;
    private final VideoKnowledgeJobs knowledge;
    private final VideoChunkIndexJobs index;
    private final Entitlements entitlements;
    private final SessionTryLock locks;

    /** Without a lock between replicas: for the tests that build it by hand. */
    MediaScheduler(TenantLookup tenants, MediaJobs jobs, OriginsSync origins, VideoKnowledgeJobs knowledge, VideoChunkIndexJobs index,
                   Entitlements entitlements) {
        this(tenants, jobs, origins, knowledge, index, entitlements, SessionTryLock.UNLOCKED);
    }

    @Autowired
    MediaScheduler(TenantLookup tenants, MediaJobs jobs, OriginsSync origins, VideoKnowledgeJobs knowledge, VideoChunkIndexJobs index,
                   Entitlements entitlements, SessionTryLock locks) {
        this.locks = locks;
        this.tenants = tenants;
        this.jobs = jobs;
        this.origins = origins;
        this.knowledge = knowledge;
        this.index = index;
        this.entitlements = entitlements;
    }

    @Scheduled(fixedDelayString = "${app.media.poll-delay:PT2M}", initialDelayString = "${app.media.poll-initial-delay:PT1M}")
    void poll() {
        List<UUID> active;
        try {
            // without the video service there is nothing to poll in any institution
            if (!jobs.videoServiceConfigured()) return;
            active = tenants.activeTenantIds();
        } catch (RuntimeException e) {
            log.warn("Sondeo de vídeos fallido al listar las instituciones: {}", VideoServiceClients.safeDescription(e));
            return;
        }
        for (UUID tenantId : active) {
            try {
                TenantContext.runAs(tenantId, () -> jobs.pollPending());
            } catch (RuntimeException e) {
                log.warn("Sondeo de vídeos fallido para el tenant {}: {}", tenantId, VideoServiceClients.safeDescription(e));
            }
        }
    }

    @Scheduled(fixedDelayString = "${app.media.deletion-delay:PT1M}", initialDelayString = "${app.media.deletion-initial-delay:PT1M}")
    void deletions() {
        try {
            jobs.processDeletions();
        } catch (RuntimeException e) {
            log.warn("Cola de borrados remotos fallida: {}", VideoServiceClients.safeDescription(e));
        }
    }

    /** A freshly verified custom domain can play at most one cycle later (spec §3.8). Two instances at once: the identical PUT is a no-op. */
    @Scheduled(fixedDelayString = "${app.media.videoservice.origins-sync-delay:PT10M}", initialDelayString = "PT2M")
    void syncOrigins() {
        try {
            if (!jobs.videoServiceConfigured()) return;
            origins.sync();
        } catch (RuntimeException e) {
            log.warn("Sincronización de orígenes del servicio de vídeo fallida: {}", VideoServiceClients.safeDescription(e));
        }
    }

    /** Spec VIDEO_SERVICE §3.9: knowledge (summary, chapters, transcript, chunks) of the ready analyses, institution by institution. */
    @Scheduled(fixedDelayString = "${app.media.videoservice.knowledge-delay:PT1M}", initialDelayString = "${app.media.videoservice.knowledge-initial-delay:PT1M}")
    void ingestKnowledge() {
        List<UUID> active;
        try {
            if (!jobs.videoServiceConfigured()) return;
            active = tenants.activeTenantIds();
        } catch (RuntimeException e) {
            log.warn("Ingesta del conocimiento de vídeos fallida al listar las instituciones: {}", VideoServiceClients.safeDescription(e));
            return;
        }
        for (UUID tenantId : active) {
            try {
                TenantContext.runAs(tenantId, () -> knowledge.tick());
            } catch (RuntimeException e) {
                log.warn("Ingesta del conocimiento de vídeos fallida para el tenant {}: {}", tenantId, e.getClass().getName());
            }
        }
    }

    /**
     * Spec VIDEO_SERVICE §3.9: embeddings of the knowledge chunks, institution by institution and in series (off with
     * app.media.videoservice.index.enabled=false). Institutions whose plan does not include AI are skipped (billing spec A §8). It does not
     * depend on the service's configuration: chunks already ingested are indexed anyway.
     */
    @Scheduled(fixedDelayString = "${app.media.videoservice.index-delay:PT2M}", initialDelayString = "${app.media.videoservice.index-initial-delay:PT2M}")
    void indexChunks() {
        List<UUID> active;
        try {
            if (!index.enabled()) return;
            active = tenants.activeTenantIds();
        } catch (RuntimeException e) {
            log.warn("Embeddings de los vídeos fallidos al listar las instituciones: {}", e.getClass().getName());
            return;
        }
        for (UUID tenantId : active) {
            try {
                if (!entitlements.current(tenantId).aiEnabled()) continue;   // without a paid plan no AI is spent (billing spec A §8)
                // a single replica per institution: without the lock both sent the same chunks to the embeddings provider
                locks.runWithTryLock("media-chunk-index:" + tenantId, () -> TenantContext.runAs(tenantId, () -> index.tick()));
            } catch (RuntimeException e) {
                log.warn("Embeddings de los vídeos fallidos para el tenant {}: {}", tenantId, e.getClass().getName());
            }
        }
    }
}
