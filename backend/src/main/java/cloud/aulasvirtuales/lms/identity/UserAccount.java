package cloud.aulasvirtuales.lms.identity;

import java.time.Instant;
import java.util.UUID;

/**
 * Class: UserAccount
 *
 * Immutable view of a user account (never exposes the password hash).
 *
 * Parameters:
 *
 *    lastLoginAt - Last sign-in; {@code null} = has never signed in.
 *    nationalId  - National ID or identity document; {@code null} = not recorded.
 *    hasPassword - {@code false} for accounts created without a password (bulk upload) until the person chooses theirs.
 *    locked      - true if it is currently locked due to too many failed attempts.
 *    authMethod  - Method the account authenticates with; {@code LOCAL} uses a password.
 */
public record UserAccount(UUID id, UUID tenantId, String username, String email, String displayName,
                          UserStatusView status, String locale, String timezone, String authMethod, boolean locked,
                          Instant lastLoginAt, boolean hasPassword, String nationalId) {
    /**
     * Enum: UserStatusView
     *
     * - PENDING: unconfirmed public sign-up; cannot sign in.
     * - ACTIVE: can sign in.
     * - SUSPENDED: disabled.
     */
    public enum UserStatusView { PENDING, ACTIVE, SUSPENDED }
}
