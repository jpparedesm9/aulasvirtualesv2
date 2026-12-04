package cloud.aulasvirtuales.lms.media.internal.videoservice;

import cloud.aulasvirtuales.lms.media.internal.documents.DocumentsConfig;
import cloud.aulasvirtuales.lms.media.internal.documents.DocumentsConfigProvider;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import com.kiwikoders.video.VideoServiceException;
import com.kiwikoders.video.model.Integration;
import com.kiwikoders.video.model.IntegrationConnection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Class: VideoServiceConnector
 *
 * Connection with the video service using only the API key (design 2026-12-03): the service hands over the project, the delivery
 * and the secrets, and they are stored in the usual settings. Nothing here rotates secrets. No message nor log carries keys or secrets.
 */
@Component
public class VideoServiceConnector {

    public static final String DEFAULT_API_BASE_URL = "https://video-api.kiwikoders.com";

    private static final Logger log = LoggerFactory.getLogger(VideoServiceConnector.class);

    private final PlatformSettings settings;
    private final VideoServiceConfigProvider config;
    private final VideoServiceClients clients;
    private final VideoServiceProperties props;
    private final DocumentsConfigProvider documents;

    public VideoServiceConnector(PlatformSettings settings, VideoServiceConfigProvider config, VideoServiceClients clients,
                                 VideoServiceProperties props, DocumentsConfigProvider documents) {
        this.settings = settings;
        this.config = config;
        this.clients = clients;
        this.props = props;
        this.documents = documents;
    }

    /**
     * Function: save
     *
     * Stores {@code values} (URL, key, profile and analysis). If a key was typed (even the same one: that registers the webhook
     * again), the URL changed or there is no connection, it connects first; a failure stores nothing. A key that is not for video,
     * or of a project other than the documents one, is rejected before connecting.
     *
     * Parameters:
     *
     *    actor     - Platform administrator.
     *    values    - Settings to store.
     *    proposed  - What was typed on top of the current settings.
     *    hasVideos - Whether there are videos of the service (blocks changing project).
     *
     * Throws:
     *
     *    DomainException with {@code VALIDATION}.
     */
    public void save(UUID actor, Map<String, String> values, VideoServiceConfig proposed, BooleanSupplier hasVideos) {
        VideoServiceConfig current = config.current();
        if (proposed.apiKey().isEmpty()) {
            throw new DomainException(ErrorCode.VALIDATION).withMessageKey("error.media.video-service-key-required");
        }
        String typed = values.get(SettingKeys.VIDEO_SERVICE_API_KEY);
        boolean changed = (typed != null && !typed.isBlank()) || !proposed.apiBaseUrl().equals(current.apiBaseUrl());
        if (!changed && current.isConfigured()) {
            settings.update(actor, values);
            return;
        }
        VideoServiceConfig c = withBaseUrl(proposed);
        Integration view = call(() -> clients.call(c, client -> client.getIntegration()));
        // an old gateway sends no services: accepted as before
        if (!view.services().isEmpty() && !view.services().contains("video")) {
            throw new DomainException(ErrorCode.VALIDATION).withMessageKey("error.media.video-service-key-not-video");
        }
        if (!current.projectId().isEmpty() && !current.projectId().equals(view.projectId()) && hasVideos.getAsBoolean()) {
            throw projectInUse();
        }
        DocumentsConfig docs = documents.current();
        if (docs.isConfigured() && !docs.projectId().equals(view.projectId())) {
            throw new DomainException(ErrorCode.VALIDATION).withMessageKey("error.media.documents-project-mismatch");
        }
        IntegrationConnection connection = call(() -> connect(c));
        Map<String, String> all = new LinkedHashMap<>(values);
        all.put(SettingKeys.VIDEO_SERVICE_API_BASE_URL, c.apiBaseUrl());
        all.put(SettingKeys.VIDEO_SERVICE_API_KEY, c.apiKey());
        all.put(SettingKeys.VIDEO_SERVICE_PROJECT_ID, connection.projectId());
        all.putAll(obtained(connection));
        settings.update(actor, all);
    }

    /**
     * Function: refresh
     *
     * Notes which webhook the service has and picks up the secrets if any was rotated. Never writes the webhook URL on the
     * service nor changes project.
     */
    public void refresh() {
        VideoServiceConfig c = config.current();
        if (!c.isConfigured()) return;
        Integration view = clients.call(c, client -> client.getIntegration());
        if (!c.projectId().equals(view.projectId())) {
            log.warn("La clave API del servicio de vídeo es de otro proyecto: no se actualiza nada");
            return;
        }
        // Another installation with the same key may have taken the webhook: the warning on screen must tell the truth.
        String url = Objects.requireNonNullElse(view.webhook().url(), "");
        if (!url.equals(settings.snapshot().values().getOrDefault(SettingKeys.VIDEO_SERVICE_REGISTERED_WEBHOOK_URL, ""))) {
            settings.updateBySystem(Map.of(SettingKeys.VIDEO_SERVICE_REGISTERED_WEBHOOK_URL, url));
        }
        String stored = settings.snapshot().values().get(SettingKeys.VIDEO_SERVICE_SECRETS_VERSION);
        if (view.secretsVersion().equals(stored)) return;
        IntegrationConnection connection = clients.call(c, client -> client.connectIntegration(null));
        if (!c.projectId().equals(connection.projectId())) return;
        if (connection.playback() == null) {
            log.warn("La clave API del servicio de vídeo no tiene el servicio de vídeo: no se actualiza nada");
            return;
        }
        settings.updateBySystem(obtained(connection));
        log.info("Secretos del servicio de vídeo actualizados");
    }

    /**
     * Function: disconnect
     *
     * Forgets the key and what was obtained with it. Changes nothing on the service and leaves documents connected.
     *
     * Parameters:
     *
     *    actor     - Platform administrator.
     *    hasVideos - Whether there are videos of the service.
     */
    public void disconnect(UUID actor, BooleanSupplier hasVideos) {
        if (hasVideos.getAsBoolean()) throw projectInUse();
        for (String key : List.of(SettingKeys.VIDEO_SERVICE_API_KEY, SettingKeys.VIDEO_SERVICE_PROJECT_ID,
                SettingKeys.VIDEO_SERVICE_DELIVERY_BASE_URL, SettingKeys.VIDEO_SERVICE_PLAYBACK_SECRET,
                SettingKeys.VIDEO_SERVICE_WEBHOOK_SECRET, SettingKeys.VIDEO_SERVICE_SECRETS_VERSION,
                SettingKeys.VIDEO_SERVICE_REGISTERED_WEBHOOK_URL)) {
            settings.clear(actor, key);
        }
    }

    /** The current URL or, if there is none, the public service one. */
    static VideoServiceConfig withBaseUrl(VideoServiceConfig c) {
        if (!c.apiBaseUrl().isEmpty()) return c;
        return new VideoServiceConfig(DEFAULT_API_BASE_URL, c.deliveryBaseUrl(), c.projectId(), c.apiKey(), c.playbackSecret(),
                c.webhookSecret(), c.profile(), c.analysis(), c.analysisLanguage());
    }

    /** A 400 means the webhook URL was rejected (e.g. api.localhost in development): connect without registering it. */
    private IntegrationConnection connect(VideoServiceConfig c) {
        try {
            return clients.call(c, client -> client.connectIntegration(props.webhookUrl()));
        } catch (VideoServiceException e) {
            if (e.status() != 400) throw e;
            log.warn("El servicio de vídeo no admite la URL de webhook de esta instalación: queda sin registrar");
            return clients.call(c, client -> client.connectIntegration(null));
        }
    }

    private static Map<String, String> obtained(IntegrationConnection connection) {
        Map<String, String> m = new LinkedHashMap<>();
        m.put(SettingKeys.VIDEO_SERVICE_DELIVERY_BASE_URL, connection.deliveryBaseUrl());
        if (connection.playback() != null) m.put(SettingKeys.VIDEO_SERVICE_PLAYBACK_SECRET, connection.playback().secret());
        m.put(SettingKeys.VIDEO_SERVICE_WEBHOOK_SECRET, connection.webhook().secret());
        m.put(SettingKeys.VIDEO_SERVICE_SECRETS_VERSION, connection.secretsVersion());
        String url = connection.webhook().url();
        m.put(SettingKeys.VIDEO_SERVICE_REGISTERED_WEBHOOK_URL, url == null ? "" : url);
        return m;
    }

    private interface Call<T> { T run(); }

    private static <T> T call(Call<T> op) {
        try {
            return op.run();
        } catch (VideoServiceException e) {
            log.warn("No se pudo conectar con el servicio de vídeo: {}", VideoServiceClients.safeDescription(e));
            throw new DomainException(ErrorCode.VALIDATION, VideoServiceConnectionTester.describe(e))
                    .withMessageKey("error.media.video-service-connect");
        }
    }

    private static DomainException projectInUse() {
        return new DomainException(ErrorCode.VALIDATION).withMessageKey("error.media.project-in-use");
    }
}
