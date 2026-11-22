package cloud.aulasvirtuales.lms.auth;

import java.util.Optional;

/**
 * Interface: AuthMethod
 *
 * Pluggable authentication method (local password, etc.). {@code AuthMethodRegistry} tries them in order and keeps the first one
 * that recognizes the account, so a new method is added by registering another bean.
 */
public interface AuthMethod {

    /**
     * Function: code
     *
     * Returns:
     *
     *    Stable code of the method (the local password one is {@code local}).
     */
    String code();

    /**
     * Function: authenticate
     *
     * Empty if this method does not apply to the user (e.g. an OIDC account). Throws DomainException if it applies and fails.
     *
     * Parameters:
     *
     *    request - Credentials presented.
     *
     * Returns:
     *
     *    The authentication result, or empty if the method does not correspond to the account.
     *
     * Throws:
     *
     *    DomainException if the method applies to the account but authentication fails.
     */
    Optional<AuthOutcome> authenticate(AuthRequest request);
}
