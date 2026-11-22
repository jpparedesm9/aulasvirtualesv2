package cloud.aulasvirtuales.lms.identity.internal;

import cloud.aulasvirtuales.lms.identity.internal.repo.AppUserRepository;
import java.time.Instant;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Class: LoginAttemptService
 *
 * Contador de intentos fallidos de contraseña y bloqueo temporal. Cada operación corre en una transacción nueva (REQUIRES_NEW) con
 * bloqueo de fila: así el fallo queda guardado aunque la petición que lo originó termine en error y dos intentos simultáneos no se pisan.
 */
@Service
public class LoginAttemptService {

    private final AppUserRepository users;
    private final SecurityPolicies policies;

    public LoginAttemptService(AppUserRepository users, SecurityPolicies policies) {
        this.users = users;
        this.policies = policies;
    }

    /**
     * Function: failure
     *
     * Registra un fallo con las reglas de bloqueo vigentes de la institución.
     *
     * Parameters:
     *
     *    userId - Cuenta que falló.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void failure(UUID userId) {
        SecurityPolicies.LockoutRules r = policies.lockoutRules();
        users.findForUpdate(userId).ifPresent(u -> u.recordFailedLogin(Instant.now(), r.threshold(), r.window(), r.duration()));
    }

    /**
     * Function: success
     *
     * Registra un ingreso correcto con contraseña.
     *
     * Parameters:
     *
     *    userId - Cuenta que entró.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void success(UUID userId) {
        users.findForUpdate(userId).ifPresent(u -> u.recordSuccessfulLogin(Instant.now()));
    }
}
