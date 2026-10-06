package cloud.aulasvirtuales.lms.platform.internal;

import cloud.aulasvirtuales.lms.platform.PlatformAccount;
import cloud.aulasvirtuales.lms.platform.PlatformAccounts;
import cloud.aulasvirtuales.lms.shared.security.PasswordHasher;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional
public class PlatformAccountService implements PlatformAccounts {

    private final PlatformUserRepository users;
    private final PasswordHasher hasher;

    public PlatformAccountService(PlatformUserRepository users, PasswordHasher hasher) {
        this.users = users;
        this.hasher = hasher;
    }

    @Override
    public Optional<PlatformAccount> authenticate(String email, String raw) {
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

    public void ensureBootstrapAdmin(String email, String rawPassword) {
        if (email == null || email.isBlank() || rawPassword == null || rawPassword.isBlank()) return;
        if (users.count() > 0) return;
        users.save(new PlatformUser(email.trim(), hasher.hash(rawPassword)));
    }
}
