package cloud.aulasvirtuales.lms.scorm.internal;

import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.tenancy.TenantLookup;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Lanza los trabajos de los paquetes SCORM institución por institución (apagado con app.scheduling.enabled=false): cada
 * {@code app.scorm.process-delay} el proceso de los paquetes pendientes (un paquete a la vez por réplica: la tarea no se solapa consigo
 * misma) y cada {@code app.scorm.sweep-delay} el barrido. Varias réplicas pueden coincidir: cada paquete se reclama con
 * {@code FOR UPDATE SKIP LOCKED} y el barrido solo borra filas que siguen sin uso.
 */
@Component
@ConditionalOnProperty(name = "app.scheduling.enabled", havingValue = "true", matchIfMissing = true)
class ScormScheduler {
    private static final Logger log = LoggerFactory.getLogger(ScormScheduler.class);

    private final TenantLookup tenants;
    private final ScormJobs jobs;

    ScormScheduler(TenantLookup tenants, ScormJobs jobs) {
        this.tenants = tenants;
        this.jobs = jobs;
    }

    @Scheduled(fixedDelayString = "${app.scorm.process-delay:PT5S}", initialDelayString = "${app.scorm.initial-delay:PT30S}")
    void process() {
        for (UUID tenantId : tenants.activeTenantIds()) {
            try {
                TenantContext.runAs(tenantId, () -> jobs.processPending(Instant.now().truncatedTo(ChronoUnit.MICROS)));
            } catch (RuntimeException e) {
                log.warn("Proceso de paquetes SCORM fallido para el tenant {}: {}", tenantId, e.getClass().getName());
            }
        }
    }

    @Scheduled(fixedDelayString = "${app.scorm.sweep-delay:PT6H}", initialDelayString = "${app.scorm.sweep-initial-delay:PT15M}")
    void sweep() {
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        for (UUID tenantId : tenants.activeTenantIds()) {
            try {
                TenantContext.runAs(tenantId, () -> jobs.sweep(now));
            } catch (RuntimeException e) {
                log.warn("Barrido de paquetes SCORM fallido para el tenant {}: {}", tenantId, e.getClass().getName());
            }
        }
    }
}
