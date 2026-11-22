package cloud.aulasvirtuales.lms.auth.internal;

import cloud.aulasvirtuales.lms.auth.AuthMethod;
import cloud.aulasvirtuales.lms.auth.AuthOutcome;
import cloud.aulasvirtuales.lms.auth.AuthRequest;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * Class: AuthMethodRegistry
 *
 * Reúne todos los {@link cloud.aulasvirtuales.lms.auth.AuthMethod} registrados y autentica con el primero que reconozca la cuenta.
 */
@Component
public class AuthMethodRegistry {

    private final List<AuthMethod> methods;

    public AuthMethodRegistry(List<AuthMethod> methods) {
        this.methods = methods;
    }

    /**
     * Function: codes
     *
     * Returns:
     *
     *    Los códigos de los métodos de autenticación registrados.
     */
    public List<String> codes() {
        return methods.stream().map(AuthMethod::code).toList();
    }

    /**
     * Function: authenticate
     *
     * Parameters:
     *
     *    req - Credenciales presentadas.
     *
     * Returns:
     *
     *    El resultado del primer método que reconoce la cuenta.
     *
     * Throws:
     *
     *    DomainException con {@code INVALID_CREDENTIALS} si ningún método reconoce la cuenta (mismo código que una contraseña errónea,
     *    para no revelar si el usuario existe), o la que lance el método que la reconoce.
     */
    public AuthOutcome authenticate(AuthRequest req) {
        for (AuthMethod m : methods) {
            Optional<AuthOutcome> outcome = m.authenticate(req);
            if (outcome.isPresent()) return outcome.get();
        }
        throw new DomainException(ErrorCode.INVALID_CREDENTIALS);   // mismo código que contraseña errónea: no revela existencia
    }
}
