package cloud.aulasvirtuales.lms.media.internal.web;

import cloud.aulasvirtuales.lms.media.internal.BunnyConfig;
import cloud.aulasvirtuales.lms.media.internal.BunnyConfigProvider;
import cloud.aulasvirtuales.lms.media.internal.BunnyConnectionTester;
import cloud.aulasvirtuales.lms.media.internal.BunnyConnectionTester.TestResult;
import cloud.aulasvirtuales.lms.media.internal.BunnyProperties;
import cloud.aulasvirtuales.lms.media.internal.MediaService;
import cloud.aulasvirtuales.lms.media.internal.web.BunnySettingsDtos.BunnyUpdate;
import cloud.aulasvirtuales.lms.media.internal.web.BunnySettingsDtos.BunnyView;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import jakarta.validation.Valid;
import java.util.Map;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Pantalla «Vídeo (Bunny Stream)» del portal superadmin (spec §6), con el mismo patrón que /settings/storage.
 * Ojo con el en blanco: en PUT un campo no secreto en blanco lo borra; en POST /test significa «usar el vigente»
 * (lo propuesto no vacío se superpone a lo guardado y nada se persiste). Un secreto en blanco siempre conserva el vigente.
 */
@RestController
@RequestMapping("/api/platform/settings/bunny")
@PreAuthorize("hasAuthority('PLATFORM_ADMIN')")
@ConditionalOnProperty(name = "app.platform.admin-api-enabled", havingValue = "true", matchIfMissing = true)
public class PlatformBunnyController {

    private final PlatformSettings settings;
    private final BunnyConfigProvider config;
    private final BunnyConnectionTester tester;
    private final BunnyProperties props;
    private final MediaService media;

    public PlatformBunnyController(PlatformSettings settings, BunnyConfigProvider config, BunnyConnectionTester tester, BunnyProperties props,
                                   MediaService media) {
        this.settings = settings;
        this.config = config;
        this.tester = tester;
        this.props = props;
        this.media = media;
    }

    @GetMapping
    public BunnyView get() {
        BunnyConfig c = config.current();
        return new BunnyView(settings.view(SettingKeys.BUNNY), c.isConfigured(), props.webhookUrl(), c.cdnOrigin(),
                c.canSignPlayback(), c.canVerifyWebhooks());
    }

    /**
     * M-3: con vídeos de Bunny ya creados no se puede apuntar a otra biblioteca (dejarían de reproducirse y de borrarse); 422 con
     * mensaje propio. Dejarla en blanco (desactivar Bunny) sí se permite, y volver después a la misma también.
     */
    @PutMapping
    public BunnyView update(@Valid @RequestBody BunnyUpdate body) {
        Map<String, String> values = body.toValues();
        values.forEach(settings::validate);
        String library = body.libraryId() == null ? "" : body.libraryId().trim();
        if (!library.isEmpty() && !library.equals(config.current().libraryId()) && media.hasVideosOutsideLibrary(library)) {
            throw new DomainException(ErrorCode.VALIDATION).withMessageKey("error.media.library-in-use");
        }
        settings.update(actor(), values);
        return get();
    }

    @PostMapping("/test")
    public TestResult test(@Valid @RequestBody(required = false) BunnyUpdate body) {
        if (body != null) body.toValues().forEach(settings::validate);
        BunnyConfig proposed = body == null ? config.current() : body.applyTo(config.current());
        TestResult r = tester.test(proposed);
        settings.recordAudit(actor(), "bunny.test", null, "ok=" + r.ok() + " step=" + r.step() + " ms=" + r.elapsedMs());
        return r;
    }

    private static UUID actor() { return AuthenticatedPrincipal.current().userId(); }
}
