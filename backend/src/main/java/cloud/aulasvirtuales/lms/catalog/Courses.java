package cloud.aulasvirtuales.lms.catalog;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Interface: Courses
 *
 * Public catalog API over courses, for the rest of the modules. Implements {@code CatalogService}. Everything is scoped to the
 * context's institution and, unless stated otherwise, does not check permissions: the caller already validated them.
 *
 * About:
 *
 *    - *Structurally hidden*: the course is not visible or is under a hidden category (or one with a hidden ancestor).
 *    - *Hidden for a user*: the above and additionally the user does not have {@code course:viewhidden} on the course.
 *    - *Read-only*: the course has a closed academic period; no write to the course is accepted until it is reopened.
 */
public interface Courses {
    /**
     * Function: find
     *
     * The course with that id, or empty if it does not exist in the current institution.
     */
    Optional<CourseView> find(UUID courseId);
    /**
     * Function: require
     *
     * Like {@link #find} but fails.
     *
     * Throws:
     *
     *    DomainException with {@code NOT_FOUND} (404) if it does not exist in the current institution.
     */
    CourseView require(UUID courseId);
    /**
     * Function: findByRef
     *
     * The course by its reference in a file: exact {@code id_number} and, if none has it, case-insensitive short name
     * (unique per institution). Empty if the reference is blank or there is no course. It does not check permissions.
     */
    Optional<CourseView> findByRef(String ref);
    /**
     * Function: isHiddenFor
     *
     * Tells whether the course is hidden for the user (hidden course or category and no {@code course:viewhidden}).
     *
     * Throws:
     *
     *    DomainException with {@code NOT_FOUND} if the course does not exist.
     */
    boolean isHiddenFor(UUID courseId, UUID userId);
    /**
     * Function: hiddenForAmong
     *
     * Of these courses, those hidden for the user (same rule as {@link #isHiddenFor}), with a fixed number of queries.
     */
    Set<UUID> hiddenForAmong(Collection<UUID> courseIds, UUID userId);
    /**
     * Function: isHidden
     *
     * Tells whether the course is structurally hidden (not visible or under a hidden category). It does not look at permissions; {@code false} if it does not exist.
     */
    boolean isHidden(UUID courseId);
    /**
     * Function: findAll
     *
     * The courses with those ids that exist in the current institution (the others do not appear).
     */
    List<CourseView> findAll(Collection<UUID> courseIds);
    /**
     * Function: idsOfPeriod
     *
     * Ids of the academic period's courses (none if it does not exist), by name. It does not check permissions.
     */
    List<UUID> idsOfPeriod(UUID periodId);
    /**
     * Function: visibleCourses
     *
     * Courses a visitor sees: visible and with no hidden ancestor category, by name. It does not check permissions (context institution).
     */
    List<CourseView> visibleCourses();
    /**
     * Function: isReadOnly
     *
     * Tells whether the course is read-only (its period is closed). {@code false} if it does not exist or has no period.
     */
    boolean isReadOnly(UUID courseId);
    /**
     * Function: readOnlyAmong
     *
     * The read-only courses among {@code courseIds} (those that do not exist do not appear). If the institution has no closed period
     * it answers empty after a single query, without loading the courses.
     */
    Set<UUID> readOnlyAmong(Collection<UUID> courseIds);
    /**
     * Function: setGroupMode
     *
     * Changes how the course treats its parallel groups. It checks neither permissions nor read-only: the caller does so
     * ({@code CourseGroupService.setMode}).
     *
     * Parameters:
     *
     *    courseId  - Course to change.
     *    groupMode - NONE, VISIBLE or SEPARATE.
     *
     * Throws:
     *
     *    DomainException with {@code VALIDATION} if the value is any other.
     */
    void setGroupMode(UUID courseId, String groupMode);
}
