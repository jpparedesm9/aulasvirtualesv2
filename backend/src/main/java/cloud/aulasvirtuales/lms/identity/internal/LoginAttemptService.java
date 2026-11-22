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
 * Counter of failed password attempts and temporary lockout. Each operation runs in a new transaction (REQUIRES_NEW) with
 * a row lock: so the failure stays stored even if the request that caused it ends in error and two simultaneous attempts do not overwrite each other.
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
     * Records a failure with the institution's current lockout rules.
     *
     * Parameters:
     *
     *    userId - Account that failed.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void failure(UUID userId) {
        SecurityPolicies.LockoutRules r = policies.lockoutRules();
        users.findForUpdate(userId).ifPresent(u -> u.recordFailedLogin(Instant.now(), r.threshold(), r.window(), r.duration()));
    }

    /**
     * Function: success
     *
     * Records a successful password sign-in.
     *
     * Parameters:
     *
     *    userId - Account that signed in.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void success(UUID userId) {
        users.findForUpdate(userId).ifPresent(u -> u.recordSuccessfulLogin(Instant.now()));
    }
}
