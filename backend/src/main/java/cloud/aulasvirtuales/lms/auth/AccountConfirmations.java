package cloud.aulasvirtuales.lms.auth;

import java.time.Duration;
import java.util.UUID;

/**
 * Interface: AccountConfirmations
 *
 * Single-use link to confirm the email of a PENDING account from public sign-up (free memberships, payments spec B §2).
 * It shares the token table with password recovery, but each link only works for its own purpose.
 */
public interface AccountConfirmations {
    /**
     * Function: sendConfirmation
     *
     * Sends after the commit, to the PENDING account {@code userId} of the context's institution, the «confirm your email» message with
     * a link to {@code /unirse/confirmar?token=…} valid for {@code ttl}. Invalidates previous links. No other account receives anything.
     *
     * Parameters:
     *
     *    userId - PENDING account to confirm.
     *    ttl    - Link validity.
     */
    void sendConfirmation(UUID userId, Duration ttl);
    /**
     * Function: consumeConfirmation
     *
     * Consumes the link inside the caller's transaction and returns the account. 401 {@code TOKEN_INVALID} if it does not exist, has
     * expired, was already used or the account is no longer PENDING (a password-recovery link never confirms); the error rolls the
     * consumption back.
     *
     * Parameters:
     *
     *    rawToken - Token in the clear as it arrived in the link.
     *
     * Returns:
     *
     *    The identifier of the confirmed account.
     *
     * Throws:
     *
     *    DomainException with {@code TOKEN_INVALID} (401) in the cases described above.
     */
    UUID consumeConfirmation(String rawToken);
}
