package cloud.aulasvirtuales.lms.auth.internal.sso.oidc;

import java.util.Set;

/**
 * Un ingreso con Google o Microsoft que no sigue. {@link #code()} es el aviso {@code sso_error} que ve la persona (uno de
 * {@link #CODES}); el mensaje es solo para el registro y nunca lleva tokens, {@code code}, secretos ni correos completos.
 */
public class SsoFailure extends RuntimeException {

    public static final Set<String> CODES = Set.of("not_registered", "suspended", "pending", "no_seats", "linked_elsewhere",
            "domain_not_allowed", "cancelled", "not_enabled", "failed");

    private final String code;

    public SsoFailure(String code) { this(code, code); }

    public SsoFailure(String code, String detail) {
        super(detail);
        if (!CODES.contains(code)) throw new IllegalArgumentException("unknown sso_error code");
        this.code = code;
    }

    /** Fallo genérico ({@code failed}) con el motivo para el registro. */
    public static SsoFailure failed(String detail) { return new SsoFailure("failed", detail); }

    public String code() { return code; }
}
