package cloud.aulasvirtuales.lms.calendar.internal.web;

import cloud.aulasvirtuales.lms.calendar.internal.realtimekit.RealtimeKitClient;
import cloud.aulasvirtuales.lms.calendar.internal.realtimekit.RealtimeKitConfig;
import cloud.aulasvirtuales.lms.calendar.internal.realtimekit.RealtimeKitConfigProvider;
import cloud.aulasvirtuales.lms.calendar.internal.web.PlatformRealtimeKitDtos.RealtimeKitUpdate;
import cloud.aulasvirtuales.lms.calendar.internal.web.PlatformRealtimeKitDtos.RealtimeKitView;
import cloud.aulasvirtuales.lms.calendar.internal.web.PlatformRealtimeKitDtos.TestResult;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.settings.SettingView;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import cloud.aulasvirtuales.lms.storage.Assets;
import jakarta.validation.Valid;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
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
 * Class: PlatformRealtimeKitController
 * "Reuniones (RealtimeKit)" screen of the superadmin portal (spec 2026-11-03 section 6), with the same pattern as /settings/video-service.
 * On PUT a blank non-secret field clears it and a blank secret keeps the current one; on POST /test blank means "use the current value"
 * (non-blank proposed values are overlaid on the saved ones and nothing is persisted). The inbox settings are optional: with a blank
 * inbox bucket RealtimeKit keeps the recordings itself.
 */
@RestController
@RequestMapping("/api/platform/settings/realtimekit")
@PreAuthorize("hasAuthority('PLATFORM_ADMIN')")
@ConditionalOnProperty(name = "app.platform.admin-api-enabled", havingValue = "true", matchIfMissing = true)
public class PlatformRealtimeKitController {

    static final String NOT_CONFIGURED = "not-configured";
    static final String API_UNREACHABLE = "api-unreachable";
    static final String INBOX_UNREACHABLE = "inbox-unreachable";

    private final PlatformSettings settings;
    private final RealtimeKitConfigProvider config;
    private final RealtimeKitClient client;
    private final Assets assets;
    private final String webhookUrl;

    public PlatformRealtimeKitController(PlatformSettings settings, RealtimeKitConfigProvider config, RealtimeKitClient client, Assets assets,
                                         @Value("${app.calendar.realtimekit.webhook-base-url:https://api.aulasvirtuales.cloud}") String webhookBaseUrl) {
        this.settings = settings;
        this.config = config;
        this.client = client;
        this.assets = assets;
        this.webhookUrl = webhookBaseUrl.replaceAll("/+$", "") + "/api/webhooks/realtimekit";
    }

    @GetMapping
    public RealtimeKitView get() {
        return new RealtimeKitView(settings.view(SettingKeys.REALTIMEKIT), config.current().isConfigured(), webhookUrl);
    }

    @PutMapping
    public RealtimeKitView update(@Valid @RequestBody RealtimeKitUpdate body) {
        Map<String, String> values = body.toValues();
        values.forEach(this::validate);
        settings.update(actor(), values);
        // only the names of the fields actually touched (a blank secret changes nothing); never the values
        String touched = String.join(",", changedKeys(values));
        if (!touched.isEmpty()) settings.recordAudit(actor(), "calendar.realtimekit.update", null, "keys=" + touched);
        return get();
    }

    /**
     * Function: test
     * "Probar conexión": {@code apiOk} = the account, app and token exist and are authorized; {@code inboxOk} = the BACKEND reaches the inbox
     * bucket, or {@code null} when no inbox is configured (nothing is probed). Note: {@link Assets#bucketReachable} uses the inbox
     * credentials from the settings (the R2 key limited to that bucket), the same ones the backend will import with: it checks that the bucket
     * exists and that key can read it, not that RealtimeKit can write to it. {@code error} is a fixed code, never an exception message.
     *
     * Parameters:
     * body - proposed values overlaid on the saved ones, or null to test the saved settings.
     *
     * Returns:
     * the test result.
     */
    @PostMapping("/test")
    public TestResult test(@Valid @RequestBody(required = false) RealtimeKitUpdate body) {
        if (body != null) body.toValues().forEach(this::validate);
        RealtimeKitConfig proposed = body == null ? config.current() : body.applyTo(config.current());
        TestResult r = run(proposed);
        settings.recordAudit(actor(), "calendar.realtimekit.test", null,
                "apiOk=" + r.apiOk() + " inboxOk=" + r.inboxOk() + " error=" + r.error());
        return r;
    }

    private TestResult run(RealtimeKitConfig c) {
        Boolean unprobed = c.hasInbox() ? Boolean.FALSE : null;   // without an inbox there is nothing to probe: null, not false
        if (!c.isConfigured()) return new TestResult(false, unprobed, NOT_CONFIGURED);
        boolean apiOk = client.probe(c);
        Boolean inboxOk = c.hasInbox() ? assets.bucketReachable(c.inboxBucket(), c.inboxAccessKey(), c.inboxSecretKey()) : null;
        String error = !apiOk ? API_UNREACHABLE : Boolean.FALSE.equals(inboxOk) ? INBOX_UNREACHABLE : null;
        return new TestResult(apiOk, inboxOk, error);
    }

    /** Same 422 VALIDATION as the video service, plus the {@code field} property (the setting key) so the console can mark the field. */
    private void validate(String key, String value) {
        try {
            settings.validate(key, value);
        } catch (DomainException e) {
            throw new DomainException(e.code()).withProperty("field", key);
        }
    }

    /** With a new value, or blank on a non-secret field (clears it); a blank secret is kept and does not count. */
    private List<String> changedKeys(Map<String, String> values) {
        Set<String> secrets = settings.view(SettingKeys.REALTIMEKIT).stream().filter(SettingView::secret).map(SettingView::key)
                .collect(Collectors.toSet());
        return values.entrySet().stream().filter(e -> e.getValue() != null && (!e.getValue().isBlank() || !secrets.contains(e.getKey())))
                .map(Map.Entry::getKey).toList();
    }

    private static UUID actor() { return AuthenticatedPrincipal.current().userId(); }
}
