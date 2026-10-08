package cloud.aulasvirtuales.lms.material.internal;

import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.tenancy.TenantLookup;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Publica lo programado cuya fecha llegó y limpia lo abandonado, institución por institución (apagado con
 * app.scheduling.enabled=false).
 */
@Component
@ConditionalOnProperty(name = "app.scheduling.enabled", havingValue = "true", matchIfMissing = true)
class MaterialScheduler {
    private static final Logger log = LoggerFactory.getLogger(MaterialScheduler.class);

    private final TenantLookup tenants;
    private final MaterialJobs jobs;

    MaterialScheduler(TenantLookup tenants, MaterialJobs jobs) {
        this.tenants = tenants;
        this.jobs = jobs;
    }

    @Scheduled(fixedDelayString = "${app.material.publish-delay:PT1M}", initialDelayString = "${app.material.publish-initial-delay:PT1M}")
    void run() {
        for (UUID tenantId : tenants.activeTenantIds()) {
            try {
                TenantContext.runAs(tenantId, () -> jobs.publishDue());
            } catch (RuntimeException e) {
                log.warn("Publicación programada fallida para el tenant {}: {}", tenantId, e.toString());
            }
        }
    }

    @Scheduled(fixedDelayString = "${app.material.cleanup-delay:PT1H}", initialDelayString = "${app.material.cleanup-initial-delay:PT5M}")
    void cleanup() {
        for (UUID tenantId : tenants.activeTenantIds()) {
            try {
                TenantContext.runAs(tenantId, () -> jobs.cleanup());
            } catch (RuntimeException e) {
                log.warn("Limpieza de material fallida para el tenant {}: {}", tenantId, e.toString());
            }
        }
    }
}
