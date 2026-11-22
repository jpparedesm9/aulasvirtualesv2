package cloud.aulasvirtuales.lms.quiz.internal;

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
 * Class: QuizScheduler
 *
 * Lanza los trabajos de los cuestionarios institución por institución (apagado con app.scheduling.enabled=false): cada
 * {@code app.quiz.tick} el envío automático, el recordatorio y las limpiezas cortas, y cada {@code app.quiz.cleanup-delay} el barrido
 * de imágenes huérfanas. Varias réplicas pueden coincidir: el envío bloquea cada intento y el recordatorio reclama su marca.
 */
@Component
@ConditionalOnProperty(name = "app.scheduling.enabled", havingValue = "true", matchIfMissing = true)
class QuizScheduler {
    private static final Logger log = LoggerFactory.getLogger(QuizScheduler.class);

    private final TenantLookup tenants;
    private final QuizJobs jobs;

    QuizScheduler(TenantLookup tenants, QuizJobs jobs) {
        this.tenants = tenants;
        this.jobs = jobs;
    }

    @Scheduled(fixedDelayString = "${app.quiz.tick:PT1M}", initialDelayString = "${app.quiz.initial-delay:PT1M}")
    void tick() {
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        for (UUID tenantId : tenants.activeTenantIds()) {
            try {
                TenantContext.runAs(tenantId, () -> jobs.tick(now));
            } catch (RuntimeException e) {
                log.warn("Trabajos de cuestionarios fallidos para el tenant {}: {}", tenantId, e.getClass().getName());
            }
        }
    }

    @Scheduled(fixedDelayString = "${app.quiz.cleanup-delay:PT24H}", initialDelayString = "${app.quiz.cleanup-initial-delay:PT10M}")
    void cleanup() {
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        for (UUID tenantId : tenants.activeTenantIds()) {
            try {
                TenantContext.runAs(tenantId, () -> jobs.cleanupImages(now));
            } catch (RuntimeException e) {
                log.warn("Limpieza de imágenes de preguntas fallida para el tenant {}: {}", tenantId, e.getClass().getName());
            }
        }
    }
}
