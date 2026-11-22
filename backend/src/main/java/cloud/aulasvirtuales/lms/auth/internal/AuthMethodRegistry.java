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
 * Gathers all the registered {@link cloud.aulasvirtuales.lms.auth.AuthMethod} and authenticates with the first one that recognizes the account.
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
     *    The codes of the registered authentication methods.
     */
    public List<String> codes() {
        return methods.stream().map(AuthMethod::code).toList();
    }

    /**
     * Function: authenticate
     *
     * Parameters:
     *
     *    req - Credentials presented.
     *
     * Returns:
     *
     *    The result of the first method that recognizes the account.
     *
     * Throws:
     *
     *    DomainException with {@code INVALID_CREDENTIALS} if no method recognizes the account (same code as a wrong password,
     *    so as not to reveal whether the user exists), or the one thrown by the method that recognizes it.
     */
    public AuthOutcome authenticate(AuthRequest req) {
        for (AuthMethod m : methods) {
            Optional<AuthOutcome> outcome = m.authenticate(req);
            if (outcome.isPresent()) return outcome.get();
        }
        throw new DomainException(ErrorCode.INVALID_CREDENTIALS);   // same code as a wrong password: does not reveal existence
    }
}
