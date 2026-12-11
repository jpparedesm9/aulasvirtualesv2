package cloud.aulasvirtuales.lms.ai.internal.web;

import cloud.aulasvirtuales.lms.ai.AiProvider;
import cloud.aulasvirtuales.lms.ai.internal.config.AiConfig;
import cloud.aulasvirtuales.lms.ai.internal.config.AiConfigProvider;
import cloud.aulasvirtuales.lms.ai.internal.web.AiDtos.AiSettingsUpdate;
import cloud.aulasvirtuales.lms.ai.internal.web.AiDtos.AiSettingsView;
import cloud.aulasvirtuales.lms.ai.internal.web.AiDtos.TestResult;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import jakarta.validation.Valid;
import java.net.URI;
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

/** Portal screen "Artificial intelligence → Providers" (spec §8), same contract as the other settings screens. */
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
        return new AiSettingsView(settings.view(SettingKeys.AI), c.isConfigured(AiProvider.BEDROCK), c.isConfigured(AiProvider.DEEPINFRA),
                c.isConfigured(AiProvider.ANTHROPIC));
    }

    /**
     * Misma regla que la prueba: guardar otra URL base de DeepInfra exige la clave en la misma petición, o la clave guardada
     * (solo escritura) viajaría en la siguiente llamada a un host elegido por quien edita. El cambio de URL queda auditado con el host.
     */
    @PutMapping
    public AiSettingsView update(@Valid @RequestBody AiSettingsUpdate body) {
        var values = body.toValues();
        values.forEach(settings::validate);
        AiConfig current = config.current();
        boolean urlChanged = urlChanged(body.deepInfraBaseUrl(), current.deepInfraBaseUrl());
        if (urlChanged && !hasKey(body.deepInfraApiKey())) {
            throw new DomainException(ErrorCode.VALIDATION, "deepInfraBaseUrl: para cambiar la URL base indica también la clave API");
        }
        boolean anthropicUrlChanged = urlChanged(body.anthropicBaseUrl(), current.anthropicBaseUrl());
        if (anthropicUrlChanged && !hasKey(body.anthropicApiKey())) {
            throw new DomainException(ErrorCode.VALIDATION, "anthropicBaseUrl: para cambiar la URL base indica también la clave API");
        }
        settings.update(actor(), values);
        if (urlChanged) settings.recordAudit(actor(), "ai.settings.update", null, "host=" + hostOf(body.deepInfraBaseUrl()));
        if (anthropicUrlChanged) settings.recordAudit(actor(), "ai.settings.update", null, "host=" + hostOf(body.anthropicBaseUrl()));
        return get();
    }

    @PostMapping("/test/{provider}")
    public TestResult test(@PathVariable AiProvider provider, @Valid @RequestBody(required = false) AiSettingsUpdate body) {
        if (body != null) body.toValues().forEach(settings::validate);
        AiConfig current = config.current();
        AiConfig proposed = body == null ? current : body.applyTo(current);
        TestResult r = needsKeyForOtherUrl(provider, body, current)
                ? new TestResult(false, "config", "Para probar otra URL indica también la clave API", 0)
                : probe.test(provider, proposed);
        String target = switch (provider) {
            case BEDROCK -> " region=" + proposed.bedrockRegion();
            case DEEPINFRA -> " host=" + hostOf(proposed.deepInfraBaseUrl());
            case ANTHROPIC -> " host=" + hostOf(proposed.anthropicBaseUrl());
        };
        settings.recordAudit(actor(), "ai.test", null, "provider=" + provider + " ok=" + r.ok() + " step=" + r.step() + " ms=" + r.elapsedMs() + target);
        return r;
    }

    /** Evita que la clave guardada (solo escritura) viaje a un host propuesto: otra URL exige proponer también la clave. */
    private static boolean needsKeyForOtherUrl(AiProvider provider, AiSettingsUpdate body, AiConfig current) {
        if (body == null) return false;
        return switch (provider) {
            case DEEPINFRA -> urlChanged(body.deepInfraBaseUrl(), current.deepInfraBaseUrl()) && !hasKey(body.deepInfraApiKey());
            case ANTHROPIC -> urlChanged(body.anthropicBaseUrl(), current.anthropicBaseUrl()) && !hasKey(body.anthropicApiKey());
            case BEDROCK -> false;
        };
    }

    /** URL base propuesta no vacía y distinta de la vigente (sin espacios ni barras finales). */
    private static boolean urlChanged(String proposed, String current) {
        if (proposed == null || proposed.isBlank()) return false;
        return !normalize(proposed).equals(normalize(current));
    }

    private static boolean hasKey(String key) { return key != null && !key.isBlank(); }

    private static String normalize(String url) {
        String u = url == null ? "" : url.trim();
        while (u.endsWith("/")) u = u.substring(0, u.length() - 1);
        return u;
    }

    private static String hostOf(String url) {
        try {
            String h = url == null ? null : URI.create(url.trim()).getHost();
            return h == null ? "?" : h;
        } catch (IllegalArgumentException e) {
            return "?";
        }
    }

    private static UUID actor() { return AuthenticatedPrincipal.current().userId(); }
}
