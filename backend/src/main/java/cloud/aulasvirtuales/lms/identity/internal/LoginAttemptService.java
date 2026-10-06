package cloud.aulasvirtuales.lms.identity.internal;

import cloud.aulasvirtuales.lms.identity.internal.repo.AppUserRepository;
import java.time.Instant;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class LoginAttemptService {

    private final AppUserRepository users;
    private final SecurityPolicies policies;

    public LoginAttemptService(AppUserRepository users, SecurityPolicies policies) {
        this.users = users;
        this.policies = policies;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void failure(UUID userId) {
        SecurityPolicies.LockoutRules r = policies.lockoutRules();
        users.findForUpdate(userId).ifPresent(u -> u.recordFailedLogin(Instant.now(), r.threshold(), r.window(), r.duration()));
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void success(UUID userId) {
        users.findForUpdate(userId).ifPresent(u -> u.recordSuccessfulLogin(Instant.now()));
    }
}
