package cloud.aulasvirtuales.lms.media.internal.videoservice;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Cada pocos minutos recoge los secretos del servicio de vídeo si se rotaron. Un fallo solo deja un aviso. */
@Component
@ConditionalOnProperty(name = "app.scheduling.enabled", havingValue = "true", matchIfMissing = true)
class VideoServiceSecretsRefresher {

    private static final Logger log = LoggerFactory.getLogger(VideoServiceSecretsRefresher.class);

    private final VideoServiceConnector connector;

    VideoServiceSecretsRefresher(VideoServiceConnector connector) {
        this.connector = connector;
    }

    @Scheduled(fixedDelayString = "${app.media.videoservice.origins-sync-delay:PT10M}", initialDelayString = "PT2M")
    void refresh() {
        try {
            connector.refresh();
        } catch (RuntimeException e) {
            log.warn("No se pudieron revisar los secretos del servicio de vídeo: {}", VideoServiceClients.safeDescription(e));
        }
    }
}
