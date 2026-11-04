package cloud.aulasvirtuales.lms.calendar.internal;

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
 * Lanza el recordatorio de eventos institución por institución cada {@code app.calendar.tick} (apagado con
 * app.scheduling.enabled=false, como ActivityScheduler). La hora es la del {@link CalendarClock}.
 */
@Component
@ConditionalOnProperty(name = "app.scheduling.enabled", havingValue = "true", matchIfMissing = true)
class CalendarScheduler {
    private static final Logger log = LoggerFactory.getLogger(CalendarScheduler.class);
    private final TenantLookup tenants; private final CalendarJobs jobs; private final CalendarClock clock;
    CalendarScheduler(TenantLookup tenants, CalendarJobs jobs, CalendarClock clock) { this.tenants = tenants; this.jobs = jobs; this.clock = clock; }

    @Scheduled(fixedDelayString = "${app.calendar.tick:PT15M}", initialDelayString = "${app.calendar.initial-delay:PT1M}")
    void tick() {
        Instant now = clock.now();
        for (UUID tenantId : tenants.activeTenantIds()) {
            try { TenantContext.runAs(tenantId, () -> jobs.tick(now)); }
            catch (RuntimeException e) { log.warn("Tarea periódica del calendario fallida para el tenant {}: {}", tenantId, e.getClass().getName()); }
        }
    }
}
