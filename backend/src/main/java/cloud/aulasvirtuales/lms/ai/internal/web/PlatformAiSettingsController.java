package cloud.aulasvirtuales.lms.ai.internal.web;

import cloud.aulasvirtuales.lms.ai.AiProvider;
import cloud.aulasvirtuales.lms.ai.internal.config.AiConfig;
import cloud.aulasvirtuales.lms.ai.internal.config.AiConfigProvider;
import cloud.aulasvirtuales.lms.ai.internal.web.AiDtos.AiSettingsUpdate;
import cloud.aulasvirtuales.lms.ai.internal.web.AiDtos.AiSettingsView;
import cloud.aulasvirtuales.lms.ai.internal.web.AiDtos.TestResult;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Pantalla «Inteligencia artificial → Proveedores» del portal (spec §8), mismo contrato que /settings/bunny. */
@RestController
@RequestMapping("/api/platform/settings/ai")
@PreAuthorize("hasAuthority('PLATFORM_ADMIN')")
@ConditionalOnProperty(name = "app.platform.admin-api-enabled", havingValue = "true", matchIfMissing = true)
public class PlatformAiSettingsController {

    private final PlatformSettings settings;
    private final AiConfigProvider config;
    private final AiProviderProbe probe;

    public PlatformAiSettingsController(PlatformSettings settings, AiConfigProvider config, AiProviderProbe probe) {
        this.settings = settings;
        this.config = config;
        this.probe = probe;
    }

    @GetMapping
    public AiSettingsView get() {
        AiConfig c = config.current();
        return new AiSettingsView(settings.view(SettingKeys.AI), c.isConfigured(AiProvider.BEDROCK), c.isConfigured(AiProvider.DEEPINFRA));
    }

    @PutMapping
    public AiSettingsView update(@Valid @RequestBody AiSettingsUpdate body) {
        var values = body.toValues();
        values.forEach(settings::validate);
        settings.update(actor(), values);
        return get();
    }

    @PostMapping("/test/{provider}")
    public TestResult test(@PathVariable AiProvider provider, @Valid @RequestBody(required = false) AiSettingsUpdate body) {
        if (body != null) body.toValues().forEach(settings::validate);
        AiConfig proposed = body == null ? config.current() : body.applyTo(config.current());
        TestResult r = probe.test(provider, proposed);
        settings.recordAudit(actor(), "ai.test", null, "provider=" + provider + " ok=" + r.ok() + " step=" + r.step() + " ms=" + r.elapsedMs());
        return r;
    }

    private static UUID actor() { return AuthenticatedPrincipal.current().userId(); }
}
