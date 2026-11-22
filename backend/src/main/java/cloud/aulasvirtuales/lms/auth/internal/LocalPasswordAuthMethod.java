package cloud.aulasvirtuales.lms.auth.internal;

import cloud.aulasvirtuales.lms.auth.AuthMethod;
import cloud.aulasvirtuales.lms.auth.AuthOutcome;
import cloud.aulasvirtuales.lms.auth.AuthRequest;
import cloud.aulasvirtuales.lms.identity.UserAccount;
import cloud.aulasvirtuales.lms.identity.UserAccounts;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * Class: LocalPasswordAuthMethod
 *
 * Autenticación con usuario/correo y contraseña para cuentas de método {@code LOCAL}. Ignora (vacío) las cuentas de otro método. Orden de
 * rechazos: cuenta no activa (también PENDING) {@code ACCOUNT_SUSPENDED}; bloqueada por intentos {@code ACCOUNT_LOCKED}; sin contraseña
 * (carga masiva aún sin elegirla) o contraseña errónea {@code INVALID_CREDENTIALS}. Solo la contraseña errónea cuenta para el bloqueo.
 * Si el login no existe devuelve vacío y el registro responde igual que ante una contraseña errónea.
 */
@Component
public class LocalPasswordAuthMethod implements AuthMethod {

    public static final String CODE = "local";
    private final UserAccounts accounts;

    public LocalPasswordAuthMethod(UserAccounts accounts) {
        this.accounts = accounts;
    }

    @Override
    public String code() { return CODE; }

    @Override
    public Optional<AuthOutcome> authenticate(AuthRequest req) {
        Optional<UserAccount> found = accounts.findByLogin(req.login());
        if (found.isEmpty()) return Optional.empty();
        UserAccount u = found.get();
        if (!"LOCAL".equals(u.authMethod())) return Optional.empty();
        // PENDING tampoco puede iniciar sesión (el refresh ya lo rechaza): se trata como cuenta no habilitada
        if (u.status() != UserAccount.UserStatusView.ACTIVE) throw new DomainException(ErrorCode.ACCOUNT_SUSPENDED);
        if (u.locked()) throw new DomainException(ErrorCode.ACCOUNT_LOCKED);
        // sin contraseña (carga masiva): entra tras elegirla con el enlace de bienvenida; probar a entrar antes no cuenta para el bloqueo
        if (!u.hasPassword()) throw new DomainException(ErrorCode.INVALID_CREDENTIALS);
        if (!accounts.verifyPassword(u.id(), req.password())) {
            accounts.recordFailure(u.id());
            throw new DomainException(ErrorCode.INVALID_CREDENTIALS);
        }
        accounts.recordSuccess(u.id());
        return Optional.of(new AuthOutcome(u.id(), u.locale()));
    }
}
