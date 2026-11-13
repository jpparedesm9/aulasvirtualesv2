package cloud.aulasvirtuales.lms.certificate.internal;

import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.tenancy.TenantLookup;
import java.util.UUID;
import java.util.function.IntSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Cada {@code app.certificate.process-delay}, institución por institución: barre los cierres de actividades, re-evalúa la cola y
 * avanza las órdenes en bloque ({@link CertificateJobs}). Apagado con {@code app.scheduling.enabled=false}.
 */
@Component
@ConditionalOnProperty(name = "app.scheduling.enabled", havingValue = "true", matchIfMissing = true)
class CertificateScheduler {

    private static final Logger log = LoggerFactory.getLogger(CertificateScheduler.class);

    private final TenantLookup tenants;
    private final CertificateJobs jobs;
    private final CertificateClock clock;
    private final int checksPerTick;
    private final int orderItemsPerTick;

    CertificateScheduler(TenantLookup tenants, CertificateJobs jobs, CertificateClock clock,
                         @Value("${app.certificate.checks-per-tick:100}") int checksPerTick,
                         @Value("${app.certificate.order-items-per-tick:50}") int orderItemsPerTick) {
        this.tenants = tenants;
        this.jobs = jobs;
        this.clock = clock;
        this.checksPerTick = checksPerTick;
        this.orderItemsPerTick = orderItemsPerTick;
    }

    @Scheduled(fixedDelayString = "${app.certificate.process-delay:PT30S}", initialDelayString = "${app.certificate.initial-delay:PT45S}")
    void run() {
        for (UUID tenantId : tenants.activeTenantIds()) {
            step(tenantId, "barrido de cierres", () -> jobs.sweepClosedAssignments(clock.now()));
            step(tenantId, "cola de emisión", () -> jobs.processChecks(checksPerTick));
            step(tenantId, "órdenes en bloque", () -> jobs.processOrders(orderItemsPerTick));
        }
    }

    /** Un paso que falla no impide los demás ni las otras instituciones. */
    private static void step(UUID tenantId, String what, IntSupplier work) {
        try {
            TenantContext.runAs(tenantId, () -> { work.getAsInt(); });
        } catch (RuntimeException e) {
            log.warn("Certificados: {} fallido para el tenant {}: {}", what, tenantId, e.toString());
        }
    }
}
