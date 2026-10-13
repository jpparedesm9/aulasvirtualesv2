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
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional
public class PlatformAccountService implements PlatformAccounts {

    private final PlatformUserRepository users;
    private final PasswordHasher hasher;
    private final PasswordPolicy passwordPolicy;
    private final PlatformLoginThrottle throttle;
    /** Hash de una contraseña aleatoria: un correo desconocido o inactivo cuesta el mismo Argon2 que uno existente. */
    private final String dummyHash;

    public PlatformAccountService(PlatformUserRepository users, PasswordHasher hasher, PasswordPolicy passwordPolicy,
                                  PlatformLoginThrottle throttle) {
        this.users = users;
        this.hasher = hasher;
        this.passwordPolicy = passwordPolicy;
        this.throttle = throttle;
        this.dummyHash = hasher.hash(UUID.randomUUID().toString());
    }

    /**
     * Sin transacción propia: la búsqueda y cada sentencia del freno usan una conexión solo el tiempo que duran, así no queda
     * conexión ni bloqueo tomados mientras corre Argon2. El intento se cuenta antes de evaluar la contraseña.
     */
    @Override
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public Optional<PlatformAccount> authenticate(String email, String raw, String clientAddress) {
        if (email == null || raw == null) return Optional.empty();
        String login = email.trim();
        PlatformUser u = users.findByEmailIgnoreCase(login).filter(PlatformUser::isActive).orElse(null);
        // Sujeto por el correo guardado si la cuenta existe (todas las grafías que la encuentran comparten contador).
        String subject = PlatformLoginThrottle.subject(u != null ? u.getEmail() : login);
        String clientKey = PlatformLoginThrottle.clientKey(clientAddress);
        PlatformLoginThrottle.Admission admission = throttle.admit(u != null ? u.getId() : null, subject, clientKey);

        boolean matches = hasher.matches(raw, u != null ? u.getPasswordHash() : dummyHash);
        if (u == null || !matches) {
            throttle.failed(u != null ? u.getId() : null, subject, admission);
            return Optional.empty();
        }
        throttle.succeeded(u.getId(), subject, clientKey, admission);
        if (hasher.needsRehash(u.getPasswordHash())) users.updatePasswordHash(u.getId(), hasher.hash(raw));
        return Optional.of(new PlatformAccount(u.getId(), u.getEmail()));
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
