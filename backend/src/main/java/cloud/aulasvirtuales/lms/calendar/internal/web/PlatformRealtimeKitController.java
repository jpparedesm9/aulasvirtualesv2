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
 * Pantalla «Reuniones (RealtimeKit)» del portal superadmin (spec 2026-11-03 §6), con el mismo patrón que /settings/video-service. En PUT un
 * campo no secreto en blanco lo borra y un secreto en blanco conserva el vigente; en POST /test el blanco significa «usar el vigente»
 * (lo propuesto no vacío se superpone a lo guardado y nada se persiste).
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
        // solo los nombres de los campos que de verdad se tocaron (un secreto en blanco no cambia nada); nunca los valores
        String touched = String.join(",", changedKeys(values));
        if (!touched.isEmpty()) settings.recordAudit(actor(), "calendar.realtimekit.update", null, "keys=" + touched);
        return get();
    }

    /**
     * «Probar conexión»: {@code apiOk} = la cuenta, la app y el token existen y están autorizados; {@code inboxOk} = el BACKEND alcanza el
     * bucket de la bandeja. Ojo: {@link Assets#bucketReachable} usa las credenciales de la bandeja de los ajustes (la clave R2 limitada a ese
     * bucket), las mismas con las que el backend importará de él: comprueba que el bucket existe y que esa clave lo lee, no que RealtimeKit
     * pueda subir a él. {@code error} es un código fijo, nunca el mensaje de una excepción.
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
        if (!c.isConfigured()) return new TestResult(false, false, NOT_CONFIGURED);
        boolean apiOk = client.probe(c);
        boolean inboxOk = assets.bucketReachable(c.inboxBucket(), c.inboxAccessKey(), c.inboxSecretKey());
        String error = !apiOk ? API_UNREACHABLE : !inboxOk ? INBOX_UNREACHABLE : null;
        return new TestResult(apiOk, inboxOk, error);
    }

    /** Mismo 422 VALIDATION que el servicio de vídeo, más la propiedad {@code field} (la clave del ajuste) para que la consola marque el campo. */
    private void validate(String key, String value) {
        try {
            settings.validate(key, value);
        } catch (DomainException e) {
            throw new DomainException(e.code()).withProperty("field", key);
        }
    }

    /** Con valor nuevo, o en blanco en un campo no secreto (lo borra); un secreto en blanco se conserva y no cuenta. */
    private List<String> changedKeys(Map<String, String> values) {
        Set<String> secrets = settings.view(SettingKeys.REALTIMEKIT).stream().filter(SettingView::secret).map(SettingView::key)
                .collect(Collectors.toSet());
        return values.entrySet().stream().filter(e -> e.getValue() != null && (!e.getValue().isBlank() || !secrets.contains(e.getKey())))
                .map(Map.Entry::getKey).toList();
    }

    private static UUID actor() { return AuthenticatedPrincipal.current().userId(); }
}
