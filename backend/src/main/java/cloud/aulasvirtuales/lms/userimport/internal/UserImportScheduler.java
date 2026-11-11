package cloud.aulasvirtuales.lms.userimport.internal;

import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.tenancy.TenantLookup;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Planificador de la carga masiva, recorriendo cada institución activa: trabajo de carga, entrega de bienvenidas y limpieza diaria. */
@Component
@ConditionalOnProperty(name = "app.scheduling.enabled", havingValue = "true", matchIfMissing = true)
class UserImportScheduler {
    private static final Logger log = LoggerFactory.getLogger(UserImportScheduler.class);

    private final TenantLookup tenants;
    private final WelcomeJobs welcomes;
    private final UserImportJobs jobs;

    UserImportScheduler(TenantLookup tenants, WelcomeJobs welcomes, UserImportJobs jobs) {
        this.tenants = tenants;
        this.welcomes = welcomes;
        this.jobs = jobs;
    }

    @Scheduled(fixedDelayString = "${app.user-import.process-delay:PT10S}", initialDelayString = "PT30S")
    void processImports() {
        for (UUID tenantId : tenants.activeTenantIds()) {
            try {
                TenantContext.runAs(tenantId, jobs::process);
            } catch (RuntimeException e) {
                log.warn("Pasada de la carga masiva fallida para el tenant {}: {}", tenantId, e.toString());
            }
        }
    }

    @Scheduled(fixedDelayString = "${app.user-import.welcome-delay:PT1M}", initialDelayString = "PT1M")
    void deliverWelcomes() {
        for (UUID tenantId : tenants.activeTenantIds()) {
            try {
                TenantContext.runAs(tenantId, welcomes::deliver);
            } catch (RuntimeException e) {
                log.warn("Entrega de bienvenidas fallida para el tenant {}: {}", tenantId, e.toString());
            }
        }
    }

    @Scheduled(fixedDelayString = "PT24H", initialDelayString = "PT10M")
    void cleanup() {
        for (UUID tenantId : tenants.activeTenantIds()) {
            try {
                TenantContext.runAs(tenantId, () -> {
                    jobs.cleanup();
                    welcomes.cleanup();
                });
            } catch (RuntimeException e) {
                log.warn("Limpieza de la carga masiva fallida para el tenant {}: {}", tenantId, e.toString());
            }
        }
    }
}
