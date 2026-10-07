package cloud.aulasvirtuales.lms.platform.internal;

import cloud.aulasvirtuales.lms.platform.PlatformAccount;
import cloud.aulasvirtuales.lms.platform.PlatformAccounts;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.security.PasswordHasher;
import cloud.aulasvirtuales.lms.shared.security.PasswordPolicy;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional
public class PlatformAccountService implements PlatformAccounts {

    private final PlatformUserRepository users;
    private final PasswordHasher hasher;
    private final PasswordPolicy passwordPolicy;

    public PlatformAccountService(PlatformUserRepository users, PasswordHasher hasher, PasswordPolicy passwordPolicy) {
        this.users = users;
        this.hasher = hasher;
        this.passwordPolicy = passwordPolicy;
    }

    @Override
    public Optional<PlatformAccount> authenticate(String email, String raw) {
        if (email == null || raw == null) return Optional.empty();
        return users.findByEmailIgnoreCase(email.trim())
                .filter(PlatformUser::isActive)
                .filter(u -> hasher.matches(raw, u.getPasswordHash()))
                .map(u -> {
                    if (hasher.needsRehash(u.getPasswordHash())) u.setPasswordHash(hasher.hash(raw));
                    return new PlatformAccount(u.getId(), u.getEmail());
                });
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<PlatformAccount> findById(UUID id) {
        return users.findById(id).filter(PlatformUser::isActive).map(u -> new PlatformAccount(u.getId(), u.getEmail()));
    }

    @Override
    public void changePassword(UUID id, String currentRaw, String newRaw) {
        PlatformUser u = users.findById(id).filter(PlatformUser::isActive)
                .orElseThrow(() -> new DomainException(ErrorCode.INVALID_CREDENTIALS));
        if (currentRaw == null || !hasher.matches(currentRaw, u.getPasswordHash())) {
            throw new DomainException(ErrorCode.INVALID_CREDENTIALS);
        }
        passwordPolicy.validate(newRaw, PasswordPolicy.PolicyRules.DEFAULT);
        u.setPasswordHash(hasher.hash(newRaw));
    }

    public void ensureBootstrapAdmin(String email, String rawPassword) {
        if (email == null || email.isBlank() || rawPassword == null || rawPassword.isBlank()) return;
        if (users.count() > 0) return;
        try {
            passwordPolicy.validate(rawPassword, PasswordPolicy.PolicyRules.DEFAULT);
        } catch (DomainException e) {
            throw new IllegalStateException("app.platform.bootstrap-admin-password does not meet the password policy: "
                    + (e.args().length > 0 ? e.args()[0] : e.getMessage()), e);
        }
        users.save(new PlatformUser(email.trim(), hasher.hash(rawPassword)));
    }
}
