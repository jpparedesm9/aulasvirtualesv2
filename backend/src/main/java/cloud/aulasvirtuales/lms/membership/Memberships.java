package cloud.aulasvirtuales.lms.membership;

import java.util.List;
import java.util.UUID;

/**
 * Interface: Memberships
 *
 * Who is a current member of an institution (spec B §4). Validity with a hard date cap even if the sweep is delayed.
 */
public interface Memberships {
    /**
     * Function: isActiveMember
     *
     * Whether the user has a current membership in the institution.
     *
     * Parameters:
     *
     *    tenantId - Institution.
     *    userId   - User queried.
     */
    boolean isActiveMember(UUID tenantId, UUID userId);
    /**
     * Function: activeMemberIds
     *
     * Current members of the institution (no duplicates).
     */
    List<UUID> activeMemberIds(UUID tenantId);
}
