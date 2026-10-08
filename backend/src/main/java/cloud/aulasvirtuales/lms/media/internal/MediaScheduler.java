package cloud.aulasvirtuales.lms.media.internal;

import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.tenancy.TenantLookup;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Sondeo de respaldo del estado de los vídeos y cola de borrados en Bunny (apagado con app.scheduling.enabled=false). */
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
        for (UUID tenantId : tenants.activeTenantIds()) {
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
            log.warn("Cola de borrados de Bunny fallida: {}", e.toString());
        }
    }
}
