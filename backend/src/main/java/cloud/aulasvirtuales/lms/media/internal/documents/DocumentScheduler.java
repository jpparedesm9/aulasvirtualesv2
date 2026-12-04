package cloud.aulasvirtuales.lms.media.internal.documents;

import cloud.aulasvirtuales.lms.media.internal.videoservice.VideoServiceClients;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Class: DocumentScheduler
 *
 * Runs the collection of document conversions and the hourly cleanup of old tests (off in {@code platform-app}).
 */
@Component
@ConditionalOnProperty(name = "app.scheduling.enabled", havingValue = "true", matchIfMissing = true)
class DocumentScheduler {

    private static final Logger log = LoggerFactory.getLogger(DocumentScheduler.class);

    private final DocumentCollector collector;

    DocumentScheduler(DocumentCollector collector) {
        this.collector = collector;
    }

    @Scheduled(fixedDelayString = "${app.media.documents.poll-delay:PT15S}", initialDelayString = "PT30S")
    void tick() {
        try {
            collector.tick();
        } catch (RuntimeException e) {
            log.warn("Recogida de documentos fallida: {}", VideoServiceClients.safeDescription(e));
        }
    }

    @Scheduled(fixedDelayString = "PT1H", initialDelayString = "PT5M")
    void cleanup() {
        try {
            collector.cleanup();
        } catch (RuntimeException e) {
            log.warn("Limpieza de pruebas de documentos fallida: {}", VideoServiceClients.safeDescription(e));
        }
    }
}
