package cloud.aulasvirtuales.lms.media.internal.documents;

import cloud.aulasvirtuales.lms.media.internal.videoservice.VideoServiceClients;
import cloud.aulasvirtuales.lms.media.internal.videoservice.VideoServiceConfig;
import cloud.aulasvirtuales.lms.media.internal.videoservice.VideoServiceConfigProvider;
import cloud.aulasvirtuales.lms.media.internal.videoservice.VideoServiceConnectionTester;
import cloud.aulasvirtuales.lms.media.internal.videoservice.VideoServiceProperties;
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
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Class: DocumentsConnector
 *
 * Connects the documents service using only the API key (design 2026-12-04). The gateway has one webhook and one secret per
 * project, so documents registers the same URL as video and must belong to the same project. It never writes any
 * {@code media.videoservice.*} setting, and no message nor log carries keys or secrets.
 */
@Component
public class DocumentsConnector {

    private static final Logger log = LoggerFactory.getLogger(DocumentsConnector.class);
    private static final String SERVICE = "documents";

    private final PlatformSettings settings;
    private final DocumentsConfigProvider config;
    private final VideoServiceConfigProvider video;
    private final VideoServiceClients clients;
    private final VideoServiceProperties props;

    public DocumentsConnector(PlatformSettings settings, DocumentsConfigProvider config, VideoServiceConfigProvider video,
                              VideoServiceClients clients, VideoServiceProperties props) {
        this.settings = settings;
        this.config = config;
        this.video = video;
        this.clients = clients;
        this.props = props;
    }

    /**
     * Function: save
     *
     * With a typed key (even the same one: that registers the webhook again) it checks the key and connects before storing
     * everything in one write. Without a key it only stores the OCR preference, without calling the service.
     *
     * Parameters:
     *
     *    actor       - Platform administrator.
     *    typedApiKey - Key typed in the console, or null/blank.
     *    ocr         - {@code on}, {@code off} or null (unchanged).
     *
     * Throws:
     *
     *    DomainException with {@code VALIDATION}; nothing is stored.
     */
    public void save(UUID actor, String typedApiKey, String ocr) {
        String typed = typedApiKey == null ? "" : typedApiKey.trim();
        Map<String, String> values = new LinkedHashMap<>();
        if (ocr != null) values.put(SettingKeys.DOCUMENTS_OCR, ocr);
        values.forEach(settings::validate);
        DocumentsConfig current = config.current();
        if (typed.isEmpty()) {
            if (ocr == null && !current.isConfigured()) {
                throw new DomainException(ErrorCode.VALIDATION).withMessageKey("error.media.documents-key-required");
            }
            settings.update(actor, values);
            return;
        }
        settings.validate(SettingKeys.DOCUMENTS_API_KEY, typed);
        DocumentsConfig proposed = new DocumentsConfig(current.apiBaseUrl(), "", typed, "", "");
        Integration view = call(() -> clients.callDocuments(proposed, client -> client.getIntegration()));
        if (!view.services().contains(SERVICE)) {
            throw new DomainException(ErrorCode.VALIDATION).withMessageKey("error.media.documents-key-not-documents");
        }
        VideoServiceConfig connectedVideo = video.current();
        if (!connectedVideo.apiKey().isEmpty() && !connectedVideo.projectId().isEmpty()
                && !connectedVideo.projectId().equals(view.projectId())) {
            throw new DomainException(ErrorCode.VALIDATION).withMessageKey("error.media.documents-project-mismatch");
        }
        IntegrationConnection connection = call(() -> connect(proposed));
        values.put(SettingKeys.DOCUMENTS_API_KEY, typed);
        values.put(SettingKeys.DOCUMENTS_PROJECT_ID, connection.projectId());
        values.putAll(obtained(connection));
        settings.update(actor, values);
    }

    /**
     * Function: refresh
     *
     * Notes which webhook the service has and picks up the webhook secret if it was rotated. Never writes the webhook URL on the
     * service nor changes project.
     */
    public void refresh() {
        DocumentsConfig c = config.current();
        if (!c.isConfigured()) return;
        Integration view = clients.callDocuments(c, client -> client.getIntegration());
        if (!c.projectId().equals(view.projectId())) {
            log.warn("La clave API de documentos es de otro proyecto: no se actualiza nada");
            return;
        }
        String url = Objects.requireNonNullElse(view.webhook().url(), "");
        if (!url.equals(settings.snapshot().values().getOrDefault(SettingKeys.DOCUMENTS_REGISTERED_WEBHOOK_URL, ""))) {
            settings.updateBySystem(Map.of(SettingKeys.DOCUMENTS_REGISTERED_WEBHOOK_URL, url));
        }
        if (view.secretsVersion().equals(settings.snapshot().values().get(SettingKeys.DOCUMENTS_SECRETS_VERSION))) return;
        IntegrationConnection connection = clients.callDocuments(c, client -> client.connectIntegration(null));
        if (!c.projectId().equals(connection.projectId())) return;
        settings.updateBySystem(obtained(connection));
        log.info("Secretos del servicio de documentos actualizados");
    }

    /**
     * Function: disconnect
     *
     * Forgets the documents key and what was obtained with it (the OCR preference stays). Changes nothing on the service and
     * leaves video connected.
     *
     * Parameters:
     *
     *    actor - Platform administrator.
     */
    public void disconnect(UUID actor) {
        for (String key : List.of(SettingKeys.DOCUMENTS_API_KEY, SettingKeys.DOCUMENTS_PROJECT_ID, SettingKeys.DOCUMENTS_WEBHOOK_SECRET,
                SettingKeys.DOCUMENTS_SECRETS_VERSION, SettingKeys.DOCUMENTS_REGISTERED_WEBHOOK_URL)) {
            settings.clear(actor, key);
        }
    }

    /** A 400 means the webhook URL was rejected (e.g. api.localhost in development): connect without registering it. */
    private IntegrationConnection connect(DocumentsConfig c) {
        try {
            return clients.callDocuments(c, client -> client.connectIntegration(props.webhookUrl()));
        } catch (VideoServiceException e) {
            if (e.status() != 400) throw e;
            log.warn("El servicio de documentos no admite la URL de webhook de esta instalación: queda sin registrar");
            return clients.callDocuments(c, client -> client.connectIntegration(null));
        }
    }

    private static Map<String, String> obtained(IntegrationConnection connection) {
        Map<String, String> m = new LinkedHashMap<>();
        m.put(SettingKeys.DOCUMENTS_WEBHOOK_SECRET, connection.webhook().secret());
        m.put(SettingKeys.DOCUMENTS_SECRETS_VERSION, connection.secretsVersion());
        m.put(SettingKeys.DOCUMENTS_REGISTERED_WEBHOOK_URL, Objects.requireNonNullElse(connection.webhook().url(), ""));
        return m;
    }

    private static <T> T call(Supplier<T> op) {
        try {
            return op.get();
        } catch (VideoServiceException e) {
            log.warn("No se pudo conectar con el servicio de documentos: {}", VideoServiceClients.safeDescription(e));
            throw new DomainException(ErrorCode.VALIDATION, VideoServiceConnectionTester.describe(e))
                    .withMessageKey("error.media.documents-connect");
        }
    }
}
