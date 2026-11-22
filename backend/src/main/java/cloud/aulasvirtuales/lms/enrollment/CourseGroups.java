package cloud.aulasvirtuales.lms.enrollment;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Interface: CourseGroups
 *
 * Parallel groups of a course and the rule of who sees which students. It is the only source of that rule: no other module reimplements it,
 * and the student listings for teachers query it here. Implements {@code CourseGroupQueries}.
 *
 * About:
 *
 *    - *Restricted*: the viewer has their view limited to their own parallel groups in the course ({@link #isRestricted}). Without restriction they see everyone.
 *    - The «fixed number of queries» methods resolve the restriction once, to render lists without one query per row.
 */
public interface CourseGroups {
    /** Parallel groups of the course, by order and name. */
    List<GroupRef> of(UUID courseId);
    /** Parallel groups of the person in the course. */
    List<GroupRef> groupsOf(UUID userId, UUID courseId);
    /** Parallel groups per person, to render a list without one query per row. */
    Map<UUID, List<GroupRef>> groupsByUser(UUID courseId, Collection<UUID> userIds);
    /**
     * Function: isRestricted
     *
     * Tells whether the person has their view limited to their own parallel groups in this course.
     *
     * Parameters:
     *
     *    viewerId - The viewer.
     *    courseId - Course.
     */
    boolean isRestricted(UUID viewerId, UUID courseId);
    /**
     * Function: visibleStudentIds
     *
     * Students with a current enrolment that the viewer can see.
     *
     * Parameters:
     *
     *    viewerId - The viewer.
     *    courseId - Course.
     *    group    - Filter: null = all the visible ones, {@link #NO_GROUP} = those without a parallel group, any other value = that parallel group.
     */
    List<UUID> visibleStudentIds(UUID viewerId, UUID courseId, UUID group);
    /** Can the viewer see this student? */
    boolean canSeeStudent(UUID viewerId, UUID courseId, UUID studentId);
    /**
     * Function: canSeePerson
     *
     * Tells whether the viewer can see this person in the course, whatever the state of their enrolment (also suspended or already withdrawn).
     * Without restriction, always; with it, only if the person shares some parallel group with the viewer.
     */
    boolean canSeePerson(UUID viewerId, UUID courseId, UUID userId);
    /**
     * Function: visiblePeople
     *
     * Of these people, those whom the viewer sees in the course lists, as in the participants list: without restriction, all of them; with
     * it, those who share some parallel group with the viewer ({@link #canSeePerson}) and the course staff (any enrolment with a role
     * that is not a student role). Resolves the restriction once and answers with a fixed number of queries, not one per person.
     */
    Set<UUID> visiblePeople(UUID viewerId, UUID courseId, Collection<UUID> userIds);
    /**
     * Function: visibleStudents
     *
     * Students only: of these people, those who are students of the course (STUDENT archetype role, in any enrolment state)
     * and whom the viewer sees. Without restriction, all the requested ones that are students of the course; with restriction, those who share some
     * parallel group with the viewer.
     *
     * Unlike {@link #visiblePeople}, without the staff exception (Ruling 14): a student of another parallel group who also holds
     * a teacher enrolment is not seen. A fixed number of queries, not one per person.
     */
    Set<UUID> visibleStudents(UUID viewerId, UUID courseId, Collection<UUID> userIds);
    /**
     * Function: seesGroup
     *
     * Tells whether the viewer sees this parallel group: they are a member, an unrestricted teacher, or restricted and have it assigned.
     */
    boolean seesGroup(UUID viewerId, UUID courseId, UUID groupId);
    /**
     * Function: enrolledWhoSeeGroup
     *
     * The people with a current enrolment in the course for whom {@link #seesGroup} is true: the members of the parallel group and the teaching
     * staff (enrolment with an EDITING_TEACHER or TEACHER archetype role) who see it. Meant for notifying an audience with a bounded
     * number of queries (members, teacher enrolments and each teacher's permission, never one question per enrolled person).
     *
     * Returns:
     *
     *    User ids; empty if the parallel group does not belong to this course.
     */
    List<UUID> enrolledWhoSeeGroup(UUID courseId, UUID groupId);

    /**
     * Constant: NO_GROUP
     *
     * Value of {@code group} that asks for the students without a parallel group (the nil UUID, all zeros).
     */
    UUID NO_GROUP = new UUID(0L, 0L);

    /**
     * Function: parseGroup
     *
     * Reads the {@code group} parameter of a request.
     *
     * Parameters:
     *
     *    group - Raw value: absent or blank = all, {@code none} = no parallel group, or the id of a parallel group.
     *
     * Returns:
     *
     *    {@code null} (all), {@link #NO_GROUP} or the id of the parallel group.
     *
     * Throws:
     *
     *    DomainException with {@code VALIDATION} (422) if the value is neither {@code none} nor a UUID.
     */
    static UUID parseGroup(String group) {
        if (group == null || group.isBlank()) return null;
        if ("none".equals(group)) return NO_GROUP;
        try {
            return UUID.fromString(group);
        } catch (IllegalArgumentException e) {
            throw new DomainException(ErrorCode.VALIDATION);
        }
    }
}
