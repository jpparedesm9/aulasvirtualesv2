package cloud.aulasvirtuales.lms.identity;

import java.util.UUID;

/**
 * Class: UserStatusChanged
 *
 * Event: The status of the account {@code userId} changed from {@code from} to {@code to} (never published if it does not change). It is published by
 * {@link UserAccounts#update} ALWAYS after the commit, whoever the caller is, and without an institution context: listeners set
 * the one of {@code tenantId} and must not join the caller's already finished transaction.
 */
public record UserStatusChanged(UUID tenantId, UUID userId, UserAccount.UserStatusView from, UserAccount.UserStatusView to) { }
