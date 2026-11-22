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
 * Username/email and password authentication for accounts using the {@code LOCAL} method. Ignores (empty) accounts of another method.
 * Order of rejections: inactive account (PENDING too) {@code ACCOUNT_SUSPENDED}; locked by attempts {@code ACCOUNT_LOCKED}; no password
 * (bulk upload that has not chosen one yet) or wrong password {@code INVALID_CREDENTIALS}. Only the wrong password counts toward the lockout.
 * If the login does not exist it returns empty and the registry answers the same as for a wrong password.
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
        // PENDING cannot sign in either (refresh already rejects it): it is treated as a non-enabled account
        if (u.status() != UserAccount.UserStatusView.ACTIVE) throw new DomainException(ErrorCode.ACCOUNT_SUSPENDED);
        if (u.locked()) throw new DomainException(ErrorCode.ACCOUNT_LOCKED);
        // no password (bulk upload): it gets in after choosing one with the welcome link; trying to sign in earlier does not count toward the lockout
        if (!u.hasPassword()) throw new DomainException(ErrorCode.INVALID_CREDENTIALS);
        if (!accounts.verifyPassword(u.id(), req.password())) {
            accounts.recordFailure(u.id());
            throw new DomainException(ErrorCode.INVALID_CREDENTIALS);
        }
        accounts.recordSuccess(u.id());
        return Optional.of(new AuthOutcome(u.id(), u.locale()));
    }
}
