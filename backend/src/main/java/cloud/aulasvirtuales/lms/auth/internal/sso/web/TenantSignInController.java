package cloud.aulasvirtuales.lms.auth.internal.sso.web;

import cloud.aulasvirtuales.lms.auth.SsoProviders;
import cloud.aulasvirtuales.lms.auth.internal.sso.SignInDomains;
import cloud.aulasvirtuales.lms.auth.internal.sso.TenantSignInConfig;
import cloud.aulasvirtuales.lms.auth.internal.sso.TenantSignInConfig.Signup;
import cloud.aulasvirtuales.lms.auth.internal.sso.TenantSignInStore;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.util.List;
import java.util.Map;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Pantalla «Inicio de sesión» de la institución: qué proveedores externos ofrece y quién puede crear cuenta al entrar por primera vez. */
@RestController
@RequestMapping("/api/tenant/sign-in")
@PreAuthorize("@perm.has('tenant:settings:manage')")
public class TenantSignInController {

    /** Orden de los proveedores y su posición por defecto (el ingreso local es siempre el primero). */
    public static final List<String> PROVIDERS = List.of("google", "microsoft");

    public record ProviderView(String provider, boolean available, boolean enabled, Signup signup, List<String> domains) { }

    public record SignInView(List<ProviderView> providers) { }

    public record UpdateProvider(Boolean enabled, String signup, List<String> domains) { }

    private final TenantSignInStore store;
    private final SsoProviders providers;

    public TenantSignInController(TenantSignInStore store, SsoProviders providers) {
        this.store = store;
        this.providers = providers;
    }

    @GetMapping
    public SignInView get() {
        return new SignInView(PROVIDERS.stream().map(p -> view(p, store.find(p).orElse(null))).toList());
    }

    @PutMapping("/{provider}")
    public ProviderView update(@PathVariable String provider, @RequestBody UpdateProvider body) {
        int index = PROVIDERS.indexOf(provider);
        if (index < 0) throw new DomainException(ErrorCode.NOT_FOUND);   // el almacén no valida el código: solo google y microsoft llegan a save
        if (body == null || body.enabled() == null) throw invalid("enabled", "required");
        TenantSignInConfig stored = store.find(provider).orElse(null);
        Signup signup = parseSignup(body.signup(), stored);
        List<String> domains = signup != Signup.DOMAINS ? List.of()
                : body.domains() != null ? SignInDomains.normalize(body.domains()) : stored == null ? List.of() : stored.domains();
        if (signup == Signup.DOMAINS) SignInDomains.validate(signup, domains);
        if (body.enabled() && !providers.configured(provider)) throw invalid("provider", "not_available");
        int position = stored != null ? stored.position() : index + 1;
        TenantSignInConfig saved = new TenantSignInConfig(provider, body.enabled(), position, signup, domains);
        store.save(saved);
        return view(provider, saved);
    }

    private static Signup parseSignup(String raw, TenantSignInConfig stored) {
        if (raw == null) return stored == null ? Signup.ANYONE : stored.signup();
        try {
            return Signup.valueOf(raw);
        } catch (IllegalArgumentException e) {
            throw invalid("signup", "invalid");
        }
    }

    private static DomainException invalid(String field, String reason) {
        return new DomainException(ErrorCode.VALIDATION).withProperty("errors", List.of(Map.of("field", field, "reason", reason)));
    }

    private ProviderView view(String provider, TenantSignInConfig c) {
        boolean available = providers.configured(provider);
        return c == null ? new ProviderView(provider, available, false, Signup.ANYONE, List.of())
                : new ProviderView(provider, available, c.enabled(), c.signup(), c.domains());
    }
}
