package cloud.aulasvirtuales.lms.ai.internal;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Cada 10 min (apagado con app.scheduling.enabled=false: el perfil platform no barre). */
@Component
@ConditionalOnProperty(name = "app.scheduling.enabled", havingValue = "true", matchIfMissing = true)
class AiScheduler {
    private static final Logger log = LoggerFactory.getLogger(AiScheduler.class);
    private final AiJobs jobs;

    AiScheduler(AiJobs jobs) { this.jobs = jobs; }

    @Scheduled(fixedDelayString = "${app.ai.sweep-delay:PT10M}", initialDelayString = "${app.ai.sweep-initial-delay:PT2M}")
    void sweep() {
        try {
            jobs.sweep();
        } catch (RuntimeException e) {
            log.warn("Barrido de IA fallido: {}", e.toString());
        }
    }
}
