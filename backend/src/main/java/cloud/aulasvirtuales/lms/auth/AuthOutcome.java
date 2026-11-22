package cloud.aulasvirtuales.lms.auth;

import java.util.UUID;

/**
 * Class: AuthOutcome
 *
 * Result of a successful authentication.
 *
 * Parameters:
 *
 *    userId - Authenticated user.
 *    locale - Preferred language of the account.
 */
public record AuthOutcome(UUID userId, String locale) { }
