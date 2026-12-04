package cloud.aulasvirtuales.lms.media.internal.web;

import cloud.aulasvirtuales.lms.media.internal.documents.DocumentsConfig;
import cloud.aulasvirtuales.lms.media.internal.documents.DocumentsConfigProvider;
import cloud.aulasvirtuales.lms.media.internal.documents.DocumentsConnector;
import cloud.aulasvirtuales.lms.media.internal.videoservice.VideoServiceProperties;
import cloud.aulasvirtuales.lms.media.internal.web.DocumentsDtos.DocumentsUpdate;
import cloud.aulasvirtuales.lms.media.internal.web.DocumentsDtos.DocumentsView;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Class: PlatformDocumentsSettingsController
 *
 * "Documents" section of the video service screen in the platform console.
 */
@RestController
@RequestMapping("/api/platform/settings/video-service/documents")
@PreAuthorize("hasAuthority('PLATFORM_ADMIN')")
@ConditionalOnProperty(name = "app.platform.admin-api-enabled", havingValue = "true", matchIfMissing = true)
public class PlatformDocumentsSettingsController {

    private final PlatformSettings settings;
    private final DocumentsConfigProvider config;
    private final DocumentsConnector connector;
    private final VideoServiceProperties props;

    public PlatformDocumentsSettingsController(PlatformSettings settings, DocumentsConfigProvider config, DocumentsConnector connector,
                                               VideoServiceProperties props) {
        this.settings = settings;
        this.config = config;
        this.connector = connector;
        this.props = props;
    }

    @GetMapping
    public DocumentsView get() {
        DocumentsConfig c = config.current();
        boolean registered = props.webhookUrl().equals(settings.snapshot().values().get(SettingKeys.DOCUMENTS_REGISTERED_WEBHOOK_URL));
        return new DocumentsView(c.isConfigured(), !c.apiKey().isEmpty(), c.projectId(), c.canVerifyWebhooks(), registered,
                props.webhookUrl(), c.ocrRequested());
    }

    @PutMapping
    public DocumentsView update(@Valid @RequestBody DocumentsUpdate body) {
        connector.save(actor(), body.apiKey(), body.ocr());
        return get();
    }

    @DeleteMapping("/connection")
    public DocumentsView disconnect() {
        connector.disconnect(actor());
        return get();
    }

    private static UUID actor() { return AuthenticatedPrincipal.current().userId(); }
}
