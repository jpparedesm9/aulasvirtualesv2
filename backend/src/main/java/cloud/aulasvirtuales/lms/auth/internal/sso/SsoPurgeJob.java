package cloud.aulasvirtuales.lms.auth.internal.sso;

import cloud.aulasvirtuales.lms.auth.internal.sso.repo.SsoFlowRepository;
import cloud.aulasvirtuales.lms.auth.internal.sso.repo.SsoPassRepository;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Borra cada 5 minutos los flujos (10 min) y pases (60 s) de inicio de sesión con Google y Microsoft ya caducados, usados o no.
 * Tablas globales sin institución: una sola pasada. Apagado con {@code app.scheduling.enabled=false}, como el resto de tareas.
 */
@Component
@ConditionalOnProperty(name = "app.scheduling.enabled", havingValue = "true", matchIfMissing = true)
class SsoPurgeJob {

    private static final Logger log = LoggerFactory.getLogger(SsoPurgeJob.class);

    private final SsoFlowRepository flows;
    private final SsoPassRepository passes;

    SsoPurgeJob(SsoFlowRepository flows, SsoPassRepository passes) {
        this.flows = flows;
        this.passes = passes;
    }

    @Scheduled(fixedDelayString = "PT5M", initialDelayString = "PT5M")
    void purge() {
        Instant now = Instant.now();
        try {
            int f = flows.deleteExpired(now), p = passes.deleteExpired(now);
            if (f + p > 0) log.debug("sso purge: {} flows, {} passes", f, p);
        } catch (RuntimeException e) {
            log.warn("sso purge failed: {}", e.getClass().getName());
        }
    }
}
