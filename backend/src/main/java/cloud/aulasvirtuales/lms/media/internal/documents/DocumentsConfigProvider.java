package cloud.aulasvirtuales.lms.media.internal.documents;

import cloud.aulasvirtuales.lms.media.internal.videoservice.VideoServiceConnector;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;

/**
 * Class: DocumentsConfigProvider
 *
 * Documents settings stored by the platform console (secrets encrypted). Changes apply at runtime after
 * {@code app.settings.cache-ttl}.
 */
@Component
public class DocumentsConfigProvider {

    private static final Logger log = LoggerFactory.getLogger(DocumentsConfigProvider.class);

    private final PlatformSettings settings;

    public DocumentsConfigProvider(PlatformSettings settings) {
        this.settings = settings;
    }

    /**
     * Function: current
     *
     * Returns:
     *
     *    The settings in force; "not configured" if the settings cannot be read.
     */
    public DocumentsConfig current() {
        Map<String, String> v;
        try {
            v = settings.snapshot().values();
        } catch (DataAccessException e) {
            // Only the class: the message could carry connection data
            log.warn("No se pudieron leer los ajustes de documentos ({}); se trata como sin configurar", e.getClass().getSimpleName());
            v = Map.of();
        }
        String base = v.getOrDefault(SettingKeys.VIDEO_SERVICE_API_BASE_URL, "");
        return new DocumentsConfig(base.isBlank() ? VideoServiceConnector.DEFAULT_API_BASE_URL : base, v.get(SettingKeys.DOCUMENTS_PROJECT_ID),
                v.get(SettingKeys.DOCUMENTS_API_KEY), v.get(SettingKeys.DOCUMENTS_WEBHOOK_SECRET), v.get(SettingKeys.DOCUMENTS_OCR));
    }

    /**
     * Function: require
     *
     * Returns:
     *
     *    The settings, which are complete.
     *
     * Throws:
     *
     *    DomainException with {@code DOCUMENTS_NOT_CONFIGURED}.
     */
    public DocumentsConfig require() {
        DocumentsConfig c = current();
        if (!c.isConfigured()) throw new DomainException(ErrorCode.DOCUMENTS_NOT_CONFIGURED);
        return c;
    }
}
