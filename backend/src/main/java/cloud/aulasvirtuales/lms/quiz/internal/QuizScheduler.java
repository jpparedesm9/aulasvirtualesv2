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
 * Launches the quiz jobs institution by institution (switched off with app.scheduling.enabled=false): every
 * {@code app.quiz.tick} the automatic submission, the reminder and the short cleanups, and every {@code app.quiz.cleanup-delay} the sweep
 * of orphaned images. Several replicas may coincide: the submission locks each attempt and the reminder claims its mark.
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
