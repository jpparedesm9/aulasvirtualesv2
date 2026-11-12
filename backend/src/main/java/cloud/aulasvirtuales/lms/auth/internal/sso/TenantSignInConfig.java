package cloud.aulasvirtuales.lms.auth.internal.sso;

import java.util.List;

/**
 * Configuración de un proveedor de ingreso en una institución (fila de {@code tenant_auth_method}; sin fila = deshabilitado).
 *
 * @param provider {@code google} o {@code microsoft}
 * @param signup   quién puede crear su cuenta al entrar por primera vez
 * @param domains  dominios declarados (solo se usan con {@link Signup#DOMAINS})
 */
public record TenantSignInConfig(String provider, boolean enabled, int position, Signup signup, List<String> domains) {

    public enum Signup { ANYONE, DOMAINS, NONE }

    public TenantSignInConfig {
        signup = signup == null ? Signup.ANYONE : signup;
        domains = domains == null ? List.of() : List.copyOf(domains);
    }
}
