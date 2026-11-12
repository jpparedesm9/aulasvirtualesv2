package cloud.aulasvirtuales.lms.auth.internal.web;

import cloud.aulasvirtuales.lms.auth.SsoProviders;
import cloud.aulasvirtuales.lms.auth.internal.AuthMethodRegistry;
import cloud.aulasvirtuales.lms.auth.internal.sso.TenantSignInConfig;
import cloud.aulasvirtuales.lms.auth.internal.sso.TenantSignInStore;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class PublicAuthMethodsController {
    private final AuthMethodRegistry registry;
    private final TenantSignInStore signIn;
    private final SsoProviders providers;

    public PublicAuthMethodsController(AuthMethodRegistry registry, TenantSignInStore signIn, SsoProviders providers) {
        this.registry = registry;
        this.signIn = signIn;
        this.providers = providers;
    }

    /** Los botones de la pantalla de ingreso: el local y, en orden de {@code position}, los proveedores activados y configurados por la plataforma. */
    @GetMapping("/api/public/auth-methods")
    public Map<String, List<String>> methods() {
        List<String> methods = new ArrayList<>(registry.codes());
        if (!TenantContext.isPlatform()) {
            signIn.list().stream().filter(TenantSignInConfig::enabled).filter(c -> providers.configured(c.provider()))
                    .forEach(c -> methods.add(c.provider()));
        }
        return Map.of("methods", methods);
    }
}
