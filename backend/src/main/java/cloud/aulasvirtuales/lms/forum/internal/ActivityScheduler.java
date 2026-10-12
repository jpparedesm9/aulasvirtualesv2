package cloud.aulasvirtuales.lms.forum.internal;

import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.tenancy.TenantLookup;
import java.time.Instant;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Lanza los avisos de plazo y cierre de las actividades institución por institución, cada {@code app.forum.activity-tick}
 * (apagado con app.scheduling.enabled=false). La hora es la del {@link ForumClock}. Varias réplicas pueden coincidir: la marca
 * atómica de {@link ActivityJobs} evita avisos duplicados.
 */
@Component
@ConditionalOnProperty(name = "app.scheduling.enabled", havingValue = "true", matchIfMissing = true)
class ActivityScheduler {
    private static final Logger log = LoggerFactory.getLogger(ActivityScheduler.class);

    private final TenantLookup tenants;
    private final ActivityJobs jobs;
    private final ForumClock clock;

    ActivityScheduler(TenantLookup tenants, ActivityJobs jobs, ForumClock clock) {
        this.tenants = tenants;
        this.jobs = jobs;
        this.clock = clock;
    }

    @Scheduled(fixedDelayString = "${app.forum.activity-tick:PT15M}", initialDelayString = "${app.forum.activity-initial-delay:PT1M}")
    void tick() {
        Instant now = clock.now();
        for (UUID tenantId : tenants.activeTenantIds()) {
            try {
                TenantContext.runAs(tenantId, () -> jobs.tick(now));
            } catch (RuntimeException e) {
                log.warn("Avisos de actividades fallidos para el tenant {}: {}", tenantId, e.getClass().getName());
            }
        }
    }
}
