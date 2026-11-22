package cloud.aulasvirtuales.lms.enrollment;

import java.util.UUID;

/**
 * Interface: Roster
 *
 * Additions to cohorts, courses and groups for other modules (the bulk user upload). Each write goes through the same gates as its
 * manual action, with the permissions of the current user ({@code AuthenticatedPrincipal.current()}): the caller sets the
 * institution and the user. Implements {@code RosterService}, which delegates to the cohort, enrolment and group services.
 *
 * Failures are the usual {@code DomainException}s ({@code FORBIDDEN}, {@code NOT_FOUND}, {@code COURSE_READ_ONLY},
 * {@code GROUP_MEMBERSHIP_PROTECTED}...) and mark the current transaction as rollback-only: the caller decides in which transaction
 * it receives them.
 */
public interface Roster {

    /**
     * Function: resolveCohort
     *
     * Looks up a cohort by its reference. It does not check permissions: it only resolves the reference.
     *
     * Parameters:
     *
     *    ref - Value from the file; blank or null counts as not found.
     *
     * Returns:
     *
     *    The cohort by its {@code id_number} and, failing that, by its exact name; several with that name is {@link CohortLookup#AMBIGUOUS}.
     */
    CohortLookup resolveCohort(String ref);

    /**
     * Function: resolveGroup
     *
     * Looks up a course group by its reference. It does not check permissions: it only resolves the reference.
     *
     * Parameters:
     *
     *    courseId - Course the group belongs to.
     *    ref      - Value from the file; blank or null counts as not found.
     *
     * Returns:
     *
     *    The group by its {@code id_number} and, failing that, by its name ignoring case (like the enrolment import).
     */
    GroupLookup resolveGroup(UUID courseId, String ref);

    /**
     * Function: addToCohort
     *
     * Adds the person to the cohort (requires {@code cohort:manage}); if already a member it does nothing. It triggers the cohort
     * enrolment in the courses connected to it.
     *
     * Parameters:
     *
     *    cohortId - Target cohort.
     *    userId   - Person to add.
     */
    void addToCohort(UUID cohortId, UUID userId);

    /**
     * Function: enrol
     *
     * Manual enrolment of the person in the course, with the gates of enrolling by hand: {@code enrol:manage} without group
     * restriction, {@code group:manage} if it carries a group and, after the permission, the 409 {@code COURSE_READ_ONLY} of a closed period.
     *
     * If the person already has the manual enrolment, it neither creates another nor changes it (role, dates and state stay as they were).
     * With a group, it places the person in it under the usual rules: a student moves from their own group and a membership set by a
     * method prevents it ({@code GROUP_MEMBERSHIP_PROTECTED}).
     *
     * Parameters:
     *
     *    courseId        - Target course.
     *    userId          - Person to enrol.
     *    courseRoleCode  - Course role; null uses the role of the manual method.
     *    groupIdOrNull   - Group to place the person in; null leaves groups untouched.
     */
    void enrol(UUID courseId, UUID userId, String courseRoleCode, UUID groupIdOrNull);
}
