package cloud.aulasvirtuales.lms.media.internal.web;

import cloud.aulasvirtuales.lms.media.internal.MediaService;
import cloud.aulasvirtuales.lms.media.internal.videoservice.HubBlocks;
import cloud.aulasvirtuales.lms.media.internal.videoservice.OriginsSync;
import cloud.aulasvirtuales.lms.media.internal.videoservice.SyncResult;
import cloud.aulasvirtuales.lms.media.internal.videoservice.VideoServiceClients;
import cloud.aulasvirtuales.lms.media.internal.videoservice.VideoServiceConfig;
import cloud.aulasvirtuales.lms.media.internal.videoservice.VideoServiceConfigProvider;
import cloud.aulasvirtuales.lms.media.internal.videoservice.VideoServiceConnector;
import cloud.aulasvirtuales.lms.media.internal.videoservice.VideoServiceConnectionTester;
import cloud.aulasvirtuales.lms.media.internal.videoservice.VideoServiceConnectionTester.TestResult;
import cloud.aulasvirtuales.lms.media.internal.videoservice.VideoServiceProperties;
import cloud.aulasvirtuales.lms.media.internal.web.VideoServiceSettingsDtos.OriginsStatus;
import cloud.aulasvirtuales.lms.media.internal.web.VideoServiceSettingsDtos.VideoServiceUpdate;
import cloud.aulasvirtuales.lms.media.internal.web.VideoServiceSettingsDtos.VideoServiceView;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import com.kiwikoders.video.VideoServiceException;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import jakarta.validation.Valid;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Class: PlatformVideoServiceController
 *
 * "Video (in-house service)" screen of the superadmin portal (spec §3.1). Careful with blanks: in PUT a blank non-secret field deletes it;
 * in POST /test it means "use the current one" (the non-empty proposed values are laid over the stored ones and nothing is persisted). A
 * blank secret always keeps the current one.
 */
@RestController
@RequestMapping("/api/platform/settings/video-service")
@PreAuthorize("hasAuthority('PLATFORM_ADMIN')")
@ConditionalOnProperty(name = "app.platform.admin-api-enabled", havingValue = "true", matchIfMissing = true)
public class PlatformVideoServiceController {

    private static final Logger log = LoggerFactory.getLogger(PlatformVideoServiceController.class);

    private final PlatformSettings settings;
    private final VideoServiceConfigProvider config;
    private final VideoServiceConnectionTester tester;
    private final VideoServiceProperties props;
    private final MediaService media;
    private final OriginsSync originsSync;
    private final VideoServiceConnector connector;

    public PlatformVideoServiceController(PlatformSettings settings, VideoServiceConfigProvider config, VideoServiceConnectionTester tester,
                                          VideoServiceProperties props, MediaService media, OriginsSync originsSync,
                                          VideoServiceConnector connector) {
        this.settings = settings;
        this.config = config;
        this.tester = tester;
        this.props = props;
        this.media = media;
        this.originsSync = originsSync;
        this.connector = connector;
    }

    @GetMapping
    public VideoServiceView get() {
        VideoServiceConfig c = config.current();
        OriginsStatus status = OriginsStatus.of(originsSync.lastSync());
        OriginsSync.Preview preview = originsSync.preview();
        int total = preview.desiredTotal();
        return new VideoServiceView(settings.view(SettingKeys.VIDEO_SERVICE), c.isConfigured(),
                !c.playbackSecret().isEmpty() && !c.deliveryBaseUrl().isEmpty(), c.canVerifyWebhooks(), props.webhookUrl(), c.deliveryOrigin(),
                preview.desired(), total, total > status.max(), status, preview.corsRuleJson(), c.projectId(), c.deliveryBaseUrl(),
                props.webhookUrl().equals(settings.snapshot().values().get(SettingKeys.VIDEO_SERVICE_REGISTERED_WEBHOOK_URL)));
    }

    /**
     * Guarda la clave y las opciones avanzadas. Si cambian la clave o la URL, conecta antes con el servicio (ver
     * {@link VideoServiceConnector#save}). Una clave de otro proyecto con vídeos VIDEO_SERVICE ya creados se rechaza (422): los tokens
     * de reproducción llevan el id del proyecto.
     */
    @PutMapping
    public VideoServiceView update(@Valid @RequestBody VideoServiceUpdate body) {
        Map<String, String> values = body.toValues();
        values.forEach(settings::validate);
        connector.save(actor(), values, body.applyTo(config.current()), media::hasVideoServiceVideos);
        syncAfterSave();
        return get();
    }

    @DeleteMapping("/connection")
    public VideoServiceView disconnect() {
        connector.disconnect(actor(), media::hasVideoServiceVideos);
        return get();
    }

    /** Spec §3.8 (c): un fallo solo se refleja en {@code origins.failed} de la respuesta; nunca deshace ni bloquea el guardado. */
    private void syncAfterSave() {
        if (!config.current().isConfigured()) return;
        try {
            originsSync.sync();
        } catch (RuntimeException e) {
            log.warn("Ajustes guardados, pero no se pudieron sincronizar los orígenes del servicio de vídeo: {}", VideoServiceClients.safeDescription(e));
        }
    }

    @PostMapping("/test")
    public TestResult test(@Valid @RequestBody(required = false) VideoServiceUpdate body) {
        if (body != null) body.toValues().forEach(settings::validate);
        VideoServiceConfig proposed = body == null ? config.current() : body.applyTo(config.current());
        TestResult r = tester.test(proposed);
        settings.recordAudit(actor(), "videoservice.test", null, "ok=" + r.ok() + " step=" + r.step() + " ms=" + r.elapsedMs());
        return r;
    }

    /** "Sync origins now" (spec §3.8). A service failure comes back as 502 (HTTP status only, never the body); a ComputeHub block by its own code. */
    @PostMapping("/sync-origins")
    public SyncResult syncOrigins() {
        try {
            return originsSync.sync();
        } catch (VideoServiceException e) {
            log.warn("No se pudieron sincronizar los orígenes del servicio de vídeo: {} {}", e.status(), e.code());
            // a ComputeHub block (video service turned off) is named for the platform admin instead of a generic provider failure
            throw HubBlocks.errorFor(e).map(code -> new DomainException(code))
                    .orElseGet(() -> new DomainException(ErrorCode.MEDIA_PROVIDER_ERROR, e.status()));
        }
    }

    private static UUID actor() { return AuthenticatedPrincipal.current().userId(); }
}
