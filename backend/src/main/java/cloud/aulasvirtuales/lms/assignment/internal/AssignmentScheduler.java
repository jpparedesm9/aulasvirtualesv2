package cloud.aulasvirtuales.lms.assignment.internal;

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
 * Lanza el recordatorio de plazo ({@code app.assignment.tick}) y el barrido de subidas abandonadas
 * ({@code app.assignment.cleanup-delay}) institución por institución (apagado con app.scheduling.enabled=false). Varias réplicas
 * pueden coincidir: la marca atómica de {@link AssignmentJobs} evita avisos duplicados.
 */
@Component
@ConditionalOnProperty(name = "app.scheduling.enabled", havingValue = "true", matchIfMissing = true)
class AssignmentScheduler {
    private static final Logger log = LoggerFactory.getLogger(AssignmentScheduler.class);

    private final TenantLookup tenants;
    private final AssignmentJobs jobs;
    private final AssignmentClock clock;

    AssignmentScheduler(TenantLookup tenants, AssignmentJobs jobs, AssignmentClock clock) {
        this.tenants = tenants;
        this.jobs = jobs;
        this.clock = clock;
    }

    @Scheduled(fixedDelayString = "${app.assignment.tick:PT15M}", initialDelayString = "${app.assignment.initial-delay:PT1M}")
    void tick() {
        Instant now = clock.now();
        for (UUID tenantId : tenants.activeTenantIds()) {
            try {
                TenantContext.runAs(tenantId, () -> jobs.tick(now));
            } catch (RuntimeException e) {
                log.warn("Recordatorios de tareas fallidos para el tenant {}: {}", tenantId, e.getClass().getName());
            }
        }
    }

    @Scheduled(fixedDelayString = "${app.assignment.cleanup-delay:PT24H}",
            initialDelayString = "${app.assignment.cleanup-initial-delay:PT10M}")
    void cleanup() {
        Instant now = clock.now();
        for (UUID tenantId : tenants.activeTenantIds()) {
            try {
                TenantContext.runAs(tenantId, () -> jobs.cleanupOrphans(now));
            } catch (RuntimeException e) {
                log.warn("Limpieza de entregas fallida para el tenant {}: {}", tenantId, e.getClass().getName());
            }
        }
    }
}
