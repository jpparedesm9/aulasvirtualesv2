package cloud.aulasvirtuales.lms.auth.internal.sso.web;

import cloud.aulasvirtuales.lms.auth.SsoProviders;
import cloud.aulasvirtuales.lms.auth.internal.sso.oidc.OidcDiscovery;
import cloud.aulasvirtuales.lms.auth.internal.sso.oidc.OidcProperties;
import cloud.aulasvirtuales.lms.auth.internal.sso.web.SsoSettingsDtos.GoogleView;
import cloud.aulasvirtuales.lms.auth.internal.sso.web.SsoSettingsDtos.MicrosoftView;
import cloud.aulasvirtuales.lms.auth.internal.sso.web.SsoSettingsDtos.RedirectUris;
import cloud.aulasvirtuales.lms.auth.internal.sso.web.SsoSettingsDtos.SsoTestRequest;
import cloud.aulasvirtuales.lms.auth.internal.sso.web.SsoSettingsDtos.SsoTestResult;
import cloud.aulasvirtuales.lms.auth.internal.sso.web.SsoSettingsDtos.SsoUpdate;
import cloud.aulasvirtuales.lms.auth.internal.sso.web.SsoSettingsDtos.SsoView;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.settings.SettingView;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import jakarta.validation.Valid;
import java.time.Clock;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Pantalla «Inicio de sesión» del portal superadmin: credenciales de las apps de Google y Microsoft. Vive en `auth` (no en
 * `settings`) para que `settings` no dependa de `auth`. Los secretos nunca se devuelven; en PUT un no secreto en blanco se
 * borra y un secreto en blanco conserva el vigente.
 */
@RestController
@RequestMapping("/api/platform/settings/sso")
@PreAuthorize("hasAuthority('PLATFORM_ADMIN')")
@ConditionalOnProperty(name = "app.platform.admin-api-enabled", havingValue = "true", matchIfMissing = true)
public class SsoSettingsController {

    private static final Logger log = LoggerFactory.getLogger(SsoSettingsController.class);

    /** Antelación del aviso de vencimiento del secreto de Microsoft. */
    static final int EXPIRY_WARNING_DAYS = 30;

    private final PlatformSettings settings;
    private final SsoProviders providers;
    private final OidcDiscovery discovery;
    private final OidcProperties props;
    private final Clock clock;

    @Autowired
    public SsoSettingsController(PlatformSettings settings, SsoProviders providers, OidcDiscovery discovery, OidcProperties props) {
        this(settings, providers, discovery, props, Clock.systemUTC());
    }

    SsoSettingsController(PlatformSettings settings, SsoProviders providers, OidcDiscovery discovery, OidcProperties props, Clock clock) {
        this.settings = settings;
        this.providers = providers;
        this.discovery = discovery;
        this.props = props;
        this.clock = clock;
    }

    @GetMapping
    public SsoView get() {
        // view() (no fresh().values()): un secreto guardado pero ilegible con la clave maestra actual sigue figurando como guardado.
        Map<String, SettingView> v = settings.view(SettingKeys.AUTH_SSO).stream().collect(Collectors.toMap(SettingView::key, Function.identity()));
        String expires = v.get(SettingKeys.AUTH_MICROSOFT_SECRET_EXPIRES_AT).value();
        String base = props.callbackBaseUrl().replaceAll("/+$", "");
        return new SsoView(
                new GoogleView(nz(v.get(SettingKeys.AUTH_GOOGLE_CLIENT_ID).value()), v.get(SettingKeys.AUTH_GOOGLE_CLIENT_SECRET).set()),
                new MicrosoftView(nz(v.get(SettingKeys.AUTH_MICROSOFT_CLIENT_ID).value()), v.get(SettingKeys.AUTH_MICROSOFT_CLIENT_SECRET).set(),
                        expires, expiresSoon(expires)),
                new RedirectUris(base + "/sso/callback/google", base + "/sso/callback/microsoft"));
    }

    @PutMapping
    public SsoView update(@Valid @RequestBody SsoUpdate body) {
        Map<String, String> values = body.toValues();
        values.forEach(settings::validate);
        settings.update(actor(), values);
        return get();
    }

    @PostMapping("/test")
    public SsoTestResult test(@Valid @RequestBody SsoTestRequest body) {
        String provider = body.provider();
        if (!"google".equals(provider) && !"microsoft".equals(provider)) {
            throw new DomainException(ErrorCode.VALIDATION, "provider: google o microsoft");
        }
        SsoTestResult r;
        if (!providers.configured(provider)) {
            r = new SsoTestResult(false, "Faltan el id o el secreto del cliente");
        } else {
            try {
                discovery.fetch(provider);
                r = new SsoTestResult(true, "El proveedor responde y las credenciales están completas");
            } catch (OidcDiscovery.DiscoveryException e) {
                log.warn("sso discovery {} failed: {}", provider, e.getMessage());
                r = new SsoTestResult(false, "El proveedor no responde o su documento de descubrimiento es incompleto");
            }
        }
        settings.recordAudit(actor(), "sso.test", null, "provider=" + provider + " ok=" + r.ok());
        return r;
    }

    private boolean expiresSoon(String expires) {
        if (expires == null) return false;
        LocalDate date;
        try {
            date = LocalDate.parse(expires);
        } catch (RuntimeException e) {
            return false;
        }
        return ChronoUnit.DAYS.between(LocalDate.now(clock), date) <= EXPIRY_WARNING_DAYS;
    }

    private static String nz(String s) { return s == null ? "" : s; }

    private static UUID actor() { return AuthenticatedPrincipal.current().userId(); }
}
