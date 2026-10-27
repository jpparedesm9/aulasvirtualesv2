package cloud.aulasvirtuales.lms.media.internal.videoservice;

import org.springframework.stereotype.Component;

/**
 * Implementación provisional (Task 5): solo lee {@code GET /v1/allowed-origins}, sin {@code PUT}. La sustituye
 * {@code VideoServiceOriginsSync} (Task 10), que calcula la lista deseada y la aplica.
 */
@Component
class ProvisionalOriginsSync implements OriginsSync {

    private static final int MAX_ORIGINS = 50;

    private final VideoServiceConfigProvider config;
    private final VideoServiceHttpClient client;

    ProvisionalOriginsSync(VideoServiceConfigProvider config, VideoServiceHttpClient client) {
        this.config = config;
        this.client = client;
    }

    @Override
    public SyncResult sync() {
        return new SyncResult(client.getAllowedOrigins(config.require()), MAX_ORIGINS, false, false);
    }
}
