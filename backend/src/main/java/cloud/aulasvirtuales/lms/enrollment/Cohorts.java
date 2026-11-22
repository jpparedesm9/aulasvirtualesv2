package cloud.aulasvirtuales.lms.enrollment;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Interface: Cohorts
 *
 * Cohort queries (the institution's teams) for other modules. RLS scopes to the current tenant and permissions are not checked.
 */
public interface Cohorts {
    /**
     * Function: find
     *
     * The cohort, if it exists in the current institution (one from another institution is not visible).
     */
    Optional<CohortRef> find(UUID cohortId);
    /** All the institution's cohorts, by name. */
    List<CohortRef> all();
    /** Cohorts with at least one of those users as a member, by name. With no users it returns empty without querying. */
    List<CohortRef> withAnyMember(Collection<UUID> userIds);
    /** Ids of the cohorts the user is a member of. */
    Set<UUID> cohortIdsOf(UUID userId);
    /**
     * Function: cohortIdsByUser
     *
     * Cohorts of each of those users, in ONE query (a user in none does not appear). With no users it returns empty without querying.
     *
     * Returns:
     *
     *    Map {@code userId -> cohort ids}.
     */
    Map<UUID, Set<UUID>> cohortIdsByUser(Collection<UUID> userIds);
    /** Ids of the cohort's members. */
    List<UUID> memberIds(UUID cohortId);
    /**
     * Function: names
     *
     * Name of each requested cohort, in ONE query. With no ids it returns empty without querying.
     */
    Map<UUID, String> names(Collection<UUID> cohortIds);
}
