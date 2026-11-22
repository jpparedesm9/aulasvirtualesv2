package cloud.aulasvirtuales.lms.enrollment.internal;

import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.tenancy.TenantLookup;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Class: EnrollmentScheduler
 *
 * Equivalente al cron de matrículas de Moodle (expiraciones y sincronización de cohortes), recorriendo cada institución activa. Cada
 * tick reconcilia las ventanas de fechas y, uno de cada {@code COHORT_SYNC_EVERY_N_TICKS}, también sincroniza las cohortes. El fallo de
 * una institución se registra y no frena a las demás.
 */
@Component
@ConditionalOnProperty(name = "app.scheduling.enabled", havingValue = "true", matchIfMissing = true)
class EnrollmentScheduler {
    private static final Logger log = LoggerFactory.getLogger(EnrollmentScheduler.class);
    private static final int COHORT_SYNC_EVERY_N_TICKS = 10;

    private final TenantLookup tenants;
    private final EnrollmentJobs jobs;
    private final AtomicLong ticks = new AtomicLong();

    EnrollmentScheduler(TenantLookup tenants, EnrollmentJobs jobs) {
        this.tenants = tenants;
        this.jobs = jobs;
    }

    @Scheduled(fixedDelayString = "${app.enrollment.reconcile-delay:PT1M}", initialDelayString = "${app.enrollment.reconcile-initial-delay:PT1M}")
    void run() {
        boolean cohorts = ticks.incrementAndGet() % COHORT_SYNC_EVERY_N_TICKS == 0;
        for (UUID tenantId : tenants.activeTenantIds()) {
            try {
                TenantContext.runAs(tenantId, () -> jobs.reconcile(cohorts));
            } catch (RuntimeException e) {
                log.warn("Reconciliación de matrículas fallida para el tenant {}: {}", tenantId, e.toString());
            }
        }
    }
}
