package cloud.aulasvirtuales.lms.auth.internal;

import cloud.aulasvirtuales.lms.auth.AuthMethod;
import cloud.aulasvirtuales.lms.auth.AuthOutcome;
import cloud.aulasvirtuales.lms.auth.AuthRequest;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Component;

@Component
public class AuthMethodRegistry {

    private final List<AuthMethod> methods;

    public AuthMethodRegistry(List<AuthMethod> methods) {
        this.methods = methods;
    }

    public List<String> codes() {
        return methods.stream().map(AuthMethod::code).toList();
    }

    public AuthOutcome authenticate(AuthRequest req) {
        for (AuthMethod m : methods) {
            Optional<AuthOutcome> outcome = m.authenticate(req);
            if (outcome.isPresent()) return outcome.get();
        }
        throw new DomainException(ErrorCode.INVALID_CREDENTIALS);   // mismo código que contraseña errónea: no revela existencia
    }
}
