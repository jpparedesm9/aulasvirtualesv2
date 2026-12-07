package cloud.aulasvirtuales.lms.calendar.internal.web;

import cloud.aulasvirtuales.lms.calendar.internal.nexora.NexoraClient;
import cloud.aulasvirtuales.lms.calendar.internal.nexora.NexoraClient.Connected;
import cloud.aulasvirtuales.lms.calendar.internal.nexora.NexoraConfig;
import cloud.aulasvirtuales.lms.calendar.internal.nexora.NexoraConfigProvider;
import cloud.aulasvirtuales.lms.calendar.internal.nexora.NexoraException;
import cloud.aulasvirtuales.lms.calendar.internal.web.PlatformNexoraDtos.NexoraUpdate;
import cloud.aulasvirtuales.lms.calendar.internal.web.PlatformNexoraDtos.NexoraView;
import cloud.aulasvirtuales.lms.calendar.internal.web.PlatformNexoraDtos.TestResult;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.settings.SettingView;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import jakarta.validation.Valid;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Class: PlatformNexoraController
 * Platform page "Reuniones (Nexora)" (spec 2026-12-06 §4.6 and §4.7), with the same guard as the RealtimeKit one. PUT stores the key, the
 * base URL and the provider: a blank key is kept and a blank base URL or provider is cleared. "Probar conexión" never stores anything
 * (what is proposed is laid over what is saved). "Conectar" registers the webhook URL at Nexora and stores the secret it hands back. Neither
 * the key nor the secret appears in any response, audit entry or log; a Nexora failure comes back as its code only, never its message.
 */
@RestController
@RequestMapping("/api/platform/settings/nexora")
@PreAuthorize("hasAuthority('PLATFORM_ADMIN')")
@ConditionalOnProperty(name = "app.platform.admin-api-enabled", havingValue = "true", matchIfMissing = true)
public class PlatformNexoraController {

    static final String NOT_CONFIGURED = "not-configured";
    static final String DEFAULT_PROVIDER = "REALTIMEKIT";

    private final PlatformSettings settings;
    private final NexoraConfigProvider config;
    private final NexoraClient client;
    private final String webhookUrl;

    public PlatformNexoraController(PlatformSettings settings, NexoraConfigProvider config, NexoraClient client,
                                    @Value("${app.calendar.nexora.webhook-base-url:https://api.aulasvirtuales.cloud}") String webhookBaseUrl) {
        this.settings = settings;
        this.config = config;
        this.client = client;
        this.webhookUrl = webhookBaseUrl.replaceAll("/+$", "") + "/api/webhooks/nexora";
    }

    @GetMapping
    public NexoraView get() {
        Map<String, SettingView> v = settings.view(SettingKeys.NEXORA).stream().collect(Collectors.toMap(SettingView::key, Function.identity()));
        String provider = v.get(SettingKeys.MEETINGS_PROVIDER).value();
        String baseUrl = v.get(SettingKeys.NEXORA_BASE_URL).value();
        return new NexoraView(config.current().isConfigured(), v.get(SettingKeys.NEXORA_API_KEY).set(), baseUrl == null ? "" : baseUrl, webhookUrl,
                v.get(SettingKeys.NEXORA_WEBHOOK_SECRET).set(), provider == null ? DEFAULT_PROVIDER : provider);
    }

    /**
     * Function: update
     * Stores what the body carries (validated first, all or nothing). A different key forgets the stored webhook secret: it belonged to the
     * previous key's tenant, so the page must show "not connected" until "Conectar" is run again.
     *
     * Parameters:
     * body - Key, base URL and provider; every field optional.
     *
     * Returns:
     * The view after the change.
     *
     * Throws:
     * DomainException - VALIDATION (422) with the {@code field} that is not valid.
     */
    @PutMapping
    public NexoraView update(@Valid @RequestBody NexoraUpdate body) {
        Map<String, String> values = body.toValues();
        values.forEach(this::validate);
        String typed = values.getOrDefault(SettingKeys.NEXORA_API_KEY, "").trim();
        boolean keyChanged = !typed.isEmpty() && !typed.equals(config.current().apiKey());
        settings.update(actor(), values);
        if (keyChanged && settings.fresh().values().containsKey(SettingKeys.NEXORA_WEBHOOK_SECRET)) {
            settings.clear(actor(), SettingKeys.NEXORA_WEBHOOK_SECRET);
        }
        return get();
    }

    /**
     * Function: test
     * "Probar conexión": the key is valid for meetings and the tenant can do new work ({@code GET /v1/key}).
     *
     * Parameters:
     * body - Optional proposal laid over the saved settings; nothing is stored.
     *
     * Returns:
     * {@code ok}, or the code of the failure: {@code not-configured}, Nexora's own code (INVALID_KEY, TENANT_SUSPENDED, BUDGET_EXCEEDED,
     * KEY_SERVICE_MISMATCH, SERVICE_DISABLED, RATE_LIMITED...) or a fixed reason ({@code timeout}, {@code unreachable}...).
     */
    @PostMapping("/test")
    public TestResult test(@Valid @RequestBody(required = false) NexoraUpdate body) {
        if (body != null) body.toValues().forEach(this::validate);
        NexoraConfig proposed = body == null ? config.current() : body.applyTo(config.current());
        TestResult r = attempt(proposed, client::checkKey);
        settings.recordAudit(actor(), "calendar.nexora.test", null, "ok=" + r.ok() + " error=" + r.error());
        return r;
    }

    /**
     * Function: connect
     * "Conectar": registers {@code https://<API host>/api/webhooks/nexora} at Nexora and stores the webhook secret it returns. Idempotent.
     *
     * Returns:
     * {@code ok}, or the code of the failure (as in {@link #test}); on failure nothing is stored.
     */
    @PostMapping("/connect")
    public TestResult connect() {
        Connected[] connected = new Connected[1];
        TestResult r = attempt(config.current(), c -> connected[0] = client.connect(c, webhookUrl));
        if (r.ok()) settings.update(actor(), Map.of(SettingKeys.NEXORA_WEBHOOK_SECRET, connected[0].secret()));
        settings.recordAudit(actor(), "calendar.nexora.connect", null, "ok=" + r.ok() + " error=" + r.error());
        return r;
    }

    private static TestResult attempt(NexoraConfig c, Consumer<NexoraConfig> call) {
        if (!c.isConfigured()) return new TestResult(false, NOT_CONFIGURED);
        try {
            call.accept(c);
            return new TestResult(true, null);
        } catch (NexoraException e) {
            // the code is Nexora's UPPER_SNAKE one or a fixed reason: never a message, a body or a URL
            return new TestResult(false, e.code());
        }
    }

    /** Same 422 VALIDATION as the other platform pages, plus {@code field} (the setting key) so the console can mark the input. */
    private void validate(String key, String value) {
        try {
            settings.validate(key, value);
        } catch (DomainException e) {
            throw new DomainException(e.code()).withProperty("field", key);
        }
    }

    private static UUID actor() { return AuthenticatedPrincipal.current().userId(); }
}
