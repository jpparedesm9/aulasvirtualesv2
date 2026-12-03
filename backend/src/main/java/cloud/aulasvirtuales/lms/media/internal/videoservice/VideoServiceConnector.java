package cloud.aulasvirtuales.lms.media.internal.videoservice;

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
 * Conexión con el servicio de vídeo usando solo la clave API (diseño 2026-12-03): el servicio entrega el proyecto, la entrega y los
 * secretos, y aquí se guardan en los ajustes de siempre. Nada de esto rota secretos. Ningún mensaje ni log lleva claves o secretos.
 */
@Component
public class VideoServiceConnector {

    public static final String DEFAULT_API_BASE_URL = "https://video-api.kiwikoders.com";

    private static final Logger log = LoggerFactory.getLogger(VideoServiceConnector.class);

    private final PlatformSettings settings;
    private final VideoServiceConfigProvider config;
    private final VideoServiceClients clients;
    private final VideoServiceProperties props;

    public VideoServiceConnector(PlatformSettings settings, VideoServiceConfigProvider config, VideoServiceClients clients,
                                 VideoServiceProperties props) {
        this.settings = settings;
        this.config = config;
        this.clients = clients;
        this.props = props;
    }

    /**
     * Guarda {@code values} (URL, clave, perfil y análisis). Si se escribió una clave (también la misma: así se vuelve a registrar el
     * webhook), cambia la URL o no hay conexión, antes conecta; un fallo no guarda nada. Sin clave escrita ni guardada se rechaza. {@code hasVideos}: ya hay vídeos del servicio (impide cambiar de proyecto).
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
        if (!current.projectId().isEmpty() && !current.projectId().equals(view.projectId()) && hasVideos.getAsBoolean()) {
            throw projectInUse();
        }
        IntegrationConnection connection = call(() -> connect(c));
        Map<String, String> all = new LinkedHashMap<>(values);
        all.put(SettingKeys.VIDEO_SERVICE_API_BASE_URL, c.apiBaseUrl());
        all.put(SettingKeys.VIDEO_SERVICE_API_KEY, c.apiKey());
        all.put(SettingKeys.VIDEO_SERVICE_PROJECT_ID, connection.projectId());
        all.putAll(obtained(connection));
        settings.update(actor, all);
    }

    /** Anota qué webhook tiene el servicio y recoge los secretos si alguno se rotó. Nunca escribe la URL del webhook ni cambia de proyecto. */
    public void refresh() {
        VideoServiceConfig c = config.current();
        if (!c.isConfigured()) return;
        Integration view = clients.call(c, client -> client.getIntegration());
        if (!c.projectId().equals(view.projectId())) {
            log.warn("La clave API del servicio de vídeo es de otro proyecto: no se actualiza nada");
            return;
        }
        // Otra instalación con la misma clave puede haberse llevado el webhook: el aviso de la pantalla debe decir la verdad.
        String url = Objects.requireNonNullElse(view.webhook().url(), "");
        if (!url.equals(settings.snapshot().values().getOrDefault(SettingKeys.VIDEO_SERVICE_REGISTERED_WEBHOOK_URL, ""))) {
            settings.updateBySystem(Map.of(SettingKeys.VIDEO_SERVICE_REGISTERED_WEBHOOK_URL, url));
        }
        String stored = settings.snapshot().values().get(SettingKeys.VIDEO_SERVICE_SECRETS_VERSION);
        if (view.secretsVersion().equals(stored)) return;
        IntegrationConnection connection = clients.call(c, client -> client.connectIntegration(null));
        if (!c.projectId().equals(connection.projectId())) return;
        settings.updateBySystem(obtained(connection));
        log.info("Secretos del servicio de vídeo actualizados");
    }

    /** Olvida la clave y lo obtenido con ella. No cambia nada en el servicio. */
    public void disconnect(UUID actor, BooleanSupplier hasVideos) {
        if (hasVideos.getAsBoolean()) throw projectInUse();
        for (String key : List.of(SettingKeys.VIDEO_SERVICE_API_KEY, SettingKeys.VIDEO_SERVICE_PROJECT_ID,
                SettingKeys.VIDEO_SERVICE_DELIVERY_BASE_URL, SettingKeys.VIDEO_SERVICE_PLAYBACK_SECRET,
                SettingKeys.VIDEO_SERVICE_WEBHOOK_SECRET, SettingKeys.VIDEO_SERVICE_SECRETS_VERSION,
                SettingKeys.VIDEO_SERVICE_REGISTERED_WEBHOOK_URL)) {
            settings.clear(actor, key);
        }
    }

    /** La URL vigente o, si no hay ninguna, la del servicio público. */
    static VideoServiceConfig withBaseUrl(VideoServiceConfig c) {
        if (!c.apiBaseUrl().isEmpty()) return c;
        return new VideoServiceConfig(DEFAULT_API_BASE_URL, c.deliveryBaseUrl(), c.projectId(), c.apiKey(), c.playbackSecret(),
                c.webhookSecret(), c.profile(), c.analysis(), c.analysisLanguage());
    }

    /** Un 400 es la URL del webhook rechazada (p. ej. api.localhost en desarrollo): se conecta sin registrarla. */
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
        m.put(SettingKeys.VIDEO_SERVICE_PLAYBACK_SECRET, connection.playback().secret());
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
