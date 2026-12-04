package cloud.aulasvirtuales.lms.media.internal.documents;

import cloud.aulasvirtuales.lms.media.internal.videoservice.VideoServiceClients;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Class: DocumentsSecretsRefresher
 *
 * Every few minutes picks up the documents webhook secret if it was rotated. Separate from the video refresher so a failure of
 * one never holds back the other.
 */
@Component
@ConditionalOnProperty(name = "app.scheduling.enabled", havingValue = "true", matchIfMissing = true)
class DocumentsSecretsRefresher {

    private static final Logger log = LoggerFactory.getLogger(DocumentsSecretsRefresher.class);

    private final DocumentsConnector connector;

    DocumentsSecretsRefresher(DocumentsConnector connector) {
        this.connector = connector;
    }

    @Scheduled(fixedDelayString = "${app.media.videoservice.origins-sync-delay:PT10M}", initialDelayString = "PT2M")
    void refresh() {
        try {
            connector.refresh();
        } catch (RuntimeException e) {
            log.warn("No se pudieron revisar los secretos del servicio de documentos: {}", VideoServiceClients.safeDescription(e));
        }
    }
}
