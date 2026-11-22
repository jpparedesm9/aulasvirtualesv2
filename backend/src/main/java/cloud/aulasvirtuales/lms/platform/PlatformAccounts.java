package cloud.aulasvirtuales.lms.platform;

import java.util.Optional;
import java.util.UUID;

/**
 * Interface: PlatformAccounts
 *
 * API of the platform module for the platform's superadmin accounts (distinct from the institutions' users).
 */
public interface PlatformAccounts {

    /**
     * Function: authenticate
     *
     * Validates the credentials of a platform account.
     *
     * Parameters:
     *
     *    email         - Account email.
     *    rawPassword   - Plaintext password.
     *    clientAddress - Client IP according to {@code TrustedProxyResolver}.
     *
     * Returns:
     *
     *    Empty if the credentials are not valid.
     *
     * Throws:
     *
     *    RATE_LIMITED if the account (whether it exists or not) has its attempt window closed and {@code clientAddress} is not a
     *    recognized address.
     */
    Optional<PlatformAccount> authenticate(String email, String rawPassword, String clientAddress);
    Optional<PlatformAccount> findById(UUID id);

    /**
     * Function: changePassword
     *
     * Verifies the current password (INVALID_CREDENTIALS if it does not match), validates the policy and saves the new one.
     */
    void changePassword(UUID id, String currentRaw, String newRaw);
}
