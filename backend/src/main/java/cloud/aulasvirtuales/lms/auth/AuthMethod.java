package cloud.aulasvirtuales.lms.auth;

import java.util.Optional;

public interface AuthMethod {
    String code();
    /** Vacío si este método no aplica al usuario (p.ej. cuenta OIDC). Lanza DomainException si aplica y falla. */
    Optional<AuthOutcome> authenticate(AuthRequest request);
}
