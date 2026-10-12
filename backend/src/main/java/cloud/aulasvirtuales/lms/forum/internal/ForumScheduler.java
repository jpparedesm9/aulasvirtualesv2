package cloud.aulasvirtuales.lms.forum.internal;

import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.tenancy.TenantLookup;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Aplica la limpieza del foro institución por institución (apagado con app.scheduling.enabled=false). */
@Component
@ConditionalOnProperty(name = "app.scheduling.enabled", havingValue = "true", matchIfMissing = true)
class ForumScheduler {
    private static final Logger log = LoggerFactory.getLogger(ForumScheduler.class);

    private final TenantLookup tenants;
    private final ForumJobs jobs;

    ForumScheduler(TenantLookup tenants, ForumJobs jobs) {
        this.tenants = tenants;
        this.jobs = jobs;
    }

    @Scheduled(fixedDelayString = "${app.forum.cleanup-delay:PT24H}", initialDelayString = "${app.forum.cleanup-initial-delay:PT10M}")
    void cleanup() {
        for (UUID tenantId : tenants.activeTenantIds()) {
            try {
                TenantContext.runAs(tenantId, () -> jobs.cleanup());
            } catch (RuntimeException e) {
                log.warn("Limpieza del foro fallida para el tenant {}: {}", tenantId, e.getClass().getName());
            }
        }
    }
}
