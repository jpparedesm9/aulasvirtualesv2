package cloud.aulasvirtuales.lms.membership;

import java.util.UUID;

/**
 * Class: MembershipChanged
 *
 * The membership of {@code userId} in {@code tenantId} started or ended. It is ALWAYS published after the commit (listeners read what is
 * already committed in a new transaction) and outside any institution context.
 */
public record MembershipChanged(UUID tenantId, UUID userId) { }
