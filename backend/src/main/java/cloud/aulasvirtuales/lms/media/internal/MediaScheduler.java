package cloud.aulasvirtuales.lms.media.internal;

import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.tenancy.TenantLookup;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Sondeo de respaldo del estado de los vídeos y cola de borrados remotos, Bunny y servicio de vídeo (apagado con app.scheduling.enabled=false). */
@Component
@ConditionalOnProperty(name = "app.scheduling.enabled", havingValue = "true", matchIfMissing = true)
class MediaScheduler {
    private static final Logger log = LoggerFactory.getLogger(MediaScheduler.class);

    private final TenantLookup tenants;
    private final MediaJobs jobs;

    MediaScheduler(TenantLookup tenants, MediaJobs jobs) {
        this.tenants = tenants;
        this.jobs = jobs;
    }

    @Scheduled(fixedDelayString = "${app.media.bunny.poll-delay:PT2M}", initialDelayString = "${app.media.bunny.poll-initial-delay:PT1M}")
    void poll() {
        List<UUID> active;
        try {
            // sin Bunny ni servicio de vídeo no hay nada que sondear en ninguna institución
            if (!jobs.bunnyConfigured() && !jobs.videoServiceConfigured()) return;
            active = tenants.activeTenantIds();
        } catch (RuntimeException e) {
            log.warn("Sondeo de vídeos fallido al listar las instituciones: {}", e.toString());
            return;
        }
        for (UUID tenantId : active) {
            try {
                TenantContext.runAs(tenantId, () -> jobs.pollPending());
            } catch (RuntimeException e) {
                log.warn("Sondeo de vídeos fallido para el tenant {}: {}", tenantId, e.toString());
            }
        }
    }

    @Scheduled(fixedDelayString = "${app.media.bunny.deletion-delay:PT1M}", initialDelayString = "${app.media.bunny.deletion-initial-delay:PT1M}")
    void deletions() {
        try {
            jobs.processDeletions();
        } catch (RuntimeException e) {
            log.warn("Cola de borrados remotos fallida: {}", e.toString());
        }
    }
}
