package cloud.aulasvirtuales.lms.enrollment;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Interface: Enrollments
 *
 * Enrolment queries for other modules (activities, grades, certificates...). Implements {@code EnrollmentService}.
 * All queries are scoped to the institution in the context and do not check permissions: the caller has already validated them.
 *
 * About:
 *
 *    - *Current* (effective): an active enrolment, with its method enabled and inside its date window. Currency is kept in the
 *      {@code effective} column and reconciled by the periodic job.
 *    - *Any state*: current, expired or suspended; it only leaves out whoever no longer has any enrolment (it was deleted).
 *    - *Student*: course role of archetype STUDENT; teaching staff do not count.
 */
public interface Enrollments {
    /**
     * Function: isEnrolled
     *
     * Tells whether the user has a current enrolment (active and inside its window) in the course.
     *
     * Parameters:
     *
     *    userId   - User to query.
     *    courseId - Course to query.
     *
     * Returns:
     *
     *    {@code true} if the user has at least one current enrolment, with any role.
     */
    boolean isEnrolled(UUID userId, UUID courseId);
    /**
     * Function: isEnrolledStudent
     *
     * Tells whether the user has a current enrolment in the course with a student-archetype role (e.g. who may take a quiz).
     *
     * Parameters:
     *
     *    userId   - User to query.
     *    courseId - Course to query.
     *
     * Returns:
     *
     *    {@code true} if any of the user's current enrolments has a student role.
     */
    boolean isEnrolledStudent(UUID userId, UUID courseId);
    /**
     * Function: courseIdsOf
     *
     * Courses in which the user has a current enrolment.
     *
     * Parameters:
     *
     *    userId - User to query.
     *
     * Returns:
     *
     *    Course ids without duplicates.
     */
    List<UUID> courseIdsOf(UUID userId);
    /**
     * Function: enrolledUserIds
     *
     * Users with a current enrolment in the course, with any role.
     *
     * Parameters:
     *
     *    courseId - Course to query.
     *
     * Returns:
     *
     *    User ids without duplicates.
     */
    List<UUID> enrolledUserIds(UUID courseId);
    /**
     * Function: enrolledStudentIds
     *
     * Users with a current enrolment in the course with a student-archetype role.
     *
     * Parameters:
     *
     *    courseId - Course to query.
     *
     * Returns:
     *
     *    User ids without duplicates.
     */
    List<UUID> enrolledStudentIds(UUID courseId);
    /**
     * Function: studentIdsAnyState
     *
     * Students (STUDENT-archetype roles) with any enrolment in the course: current, expired or suspended.
     *
     * Parameters:
     *
     *    courseId - Course to query.
     *
     * Returns:
     *
     *    User ids.
     */
    List<UUID> studentIdsAnyState(UUID courseId);
    /**
     * Function: studentCourseIdsAnyState
     *
     * Courses in which the user is a student (STUDENT-archetype role) with any enrolment: current, expired or suspended.
     *
     * Parameters:
     *
     *    userId - User to query.
     *
     * Returns:
     *
     *    Course ids.
     */
    List<UUID> studentCourseIdsAnyState(UUID userId);
    /**
     * Function: isStudentAnyState
     *
     * Tells whether the user is in {@link #studentIdsAnyState} of the course. It is a single query, without loading the other students.
     *
     * Parameters:
     *
     *    userId   - User to query.
     *    courseId - Course to query.
     */
    boolean isStudentAnyState(UUID userId, UUID courseId);
    /**
     * Function: studentEnrolmentStates
     *
     * Enrolment state at time {@code now} of each student in {@link #studentIdsAnyState}. It takes two queries, whatever the number of
     * students.
     *
     * If the student has several enrolments, the first one in this list wins:
     *
     *    - {@code "ACTIVE"} - some enrolment is current (active, method enabled and inside its window).
     *    - {@code "SUSPENDED"} - none current and some suspended.
     *    - {@code "EXPIRED"} - the rest: outside its window or with the method disabled.
     *
     * Parameters:
     *
     *    courseId - Course to query.
     *    now      - Instant used to evaluate the date window.
     *
     * Returns:
     *
     *    Map {@code userId -> state}; empty if the institution has no student-archetype roles.
     */
    Map<UUID, String> studentEnrolmentStates(UUID courseId, Instant now);
}
