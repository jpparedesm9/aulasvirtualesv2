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
 * Sondeo de respaldo del estado de los vídeos, cola de borrados remotos (Bunny y servicio de vídeo), sincronización de los orígenes permitidos
 * del servicio de vídeo e ingesta del conocimiento de sus análisis (apagado con app.scheduling.enabled=false, es decir, en platform-app).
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

    /** Sin candado entre réplicas: para las pruebas que lo construyen a mano. */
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

    @Scheduled(fixedDelayString = "${app.media.bunny.poll-delay:PT2M}", initialDelayString = "${app.media.bunny.poll-initial-delay:PT1M}")
    void poll() {
        List<UUID> active;
        try {
            // sin Bunny ni servicio de vídeo no hay nada que sondear en ninguna institución
            if (!jobs.bunnyConfigured() && !jobs.videoServiceConfigured()) return;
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

    @Scheduled(fixedDelayString = "${app.media.bunny.deletion-delay:PT1M}", initialDelayString = "${app.media.bunny.deletion-initial-delay:PT1M}")
    void deletions() {
        try {
            jobs.processDeletions();
        } catch (RuntimeException e) {
            log.warn("Cola de borrados remotos fallida: {}", VideoServiceClients.safeDescription(e));
        }
    }

    /** Un dominio propio recién verificado puede reproducir como mucho un ciclo después (spec §3.8). Dos instancias a la vez: el PUT idéntico es no-op. */
    @Scheduled(fixedDelayString = "${app.media.videoservice.origins-sync-delay:PT10M}", initialDelayString = "PT2M")
    void syncOrigins() {
        try {
            if (!jobs.videoServiceConfigured()) return;
            origins.sync();
        } catch (RuntimeException e) {
            log.warn("Sincronización de orígenes del servicio de vídeo fallida: {}", VideoServiceClients.safeDescription(e));
        }
    }

    /** Spec VIDEO_SERVICE §3.9: conocimiento (resumen, capítulos, transcripción, chunks) de los análisis listos, institución por institución. */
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
     * Spec VIDEO_SERVICE §3.9: embeddings de los chunks del conocimiento, institución por institución y en serie (apagado con
     * app.media.videoservice.index.enabled=false). Se omiten las instituciones cuyo plan no incluye IA (spec cobros A §8). Sin depender de la configuración del servicio: los chunks ya ingeridos se indexan igual.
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
                if (!entitlements.current(tenantId).aiEnabled()) continue;   // sin plan de pago no se gasta IA (spec cobros A §8)
                // una sola réplica por institución: sin el candado, las dos mandaban los mismos fragmentos al proveedor de embeddings
                locks.runWithTryLock("media-chunk-index:" + tenantId, () -> TenantContext.runAs(tenantId, () -> index.tick()));
            } catch (RuntimeException e) {
                log.warn("Embeddings de los vídeos fallidos para el tenant {}: {}", tenantId, e.getClass().getName());
            }
        }
    }
}
