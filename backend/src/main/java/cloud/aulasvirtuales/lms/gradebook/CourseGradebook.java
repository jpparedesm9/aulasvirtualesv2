package cloud.aulasvirtuales.lms.gradebook;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Collection;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Interface: CourseGradebook
 *
 * The course's official grade for other modules (certificates): the one the student sees in «Mis notas», computed only from what is
 * published (published manual items and assignments visible to students) and with the snapshots of closed blocks taking precedence
 * (spec front E §5, §6). Implements {@code GradebookReader}.
 *
 * It does not require an authenticated user but it does require the {@code TenantContext}; it never writes (usable inside a read-only transaction).
 */
public interface CourseGradebook {

    /**
     * Class: OfficialGrade
     *
     * A person's official grade in a course.
     *
     * Parameters:
     *
     *    ratio               - Grade in 0..1 (may exceed 1 with points above the maximum), with full precision; {@code null} = "no
     *                          grade" (nothing counts yet), never a 0.
     *    definitive          - Nothing is left pending that could change it.
     *    pending             - Pending cells that can still change it.
     *    ungradedSubmissions - Ungraded assignment submissions that count toward the grade (outside closed blocks with a snapshot).
     */
    record OfficialGrade(BigDecimal ratio, boolean definitive, int pending, int ungradedSubmissions) { }

    /**
     * Function: official
     *
     * Official grade of each requested person.
     *
     * Parameters:
     *
     *    courseId - Course.
     *    userIds  - People; all of them appear in the map.
     *    now      - Instant used to decide which activities are live.
     *
     * Throws:
     *
     *    DomainException with {@code NOT_FOUND} (404) if the course does not exist in the current institution.
     */
    Map<UUID, OfficialGrade> official(UUID courseId, Collection<UUID> userIds, Instant now);

    /**
     * Function: hasGradedItems
     *
     * Tells whether the course's gradebook has any item that counts toward the grade (a gradable activity or a manual item with points; not
     * qualitative ones). Published or not: the teacher may enable approval before publishing it. With none, nobody would have a grade.
     */
    boolean hasGradedItems(UUID courseId, Instant now);

    /**
     * Function: exemptActivityItems
     *
     * Gradable activities (course item ids: assignments and quizzes) in which the person is exempted in the gradebook.
     */
    Set<UUID> exemptActivityItems(UUID courseId, UUID userId);

    /**
     * Function: exemptActivityItems
     *
     * Like {@link #exemptActivityItems(UUID, UUID)} for several people in one query: {@code userId -> activities}; whoever has no
     * exemption does not appear.
     */
    Map<UUID, Set<UUID>> exemptActivityItems(UUID courseId, Collection<UUID> userIds);

    /**
     * Function: missedAtCourseClose
     *
     * Gradable activities (course item ids) that the course closure left "closed without submission" for each person: the {@code MISSED}
     * cells of the root's snapshot, only while the course (the gradebook root) is closed (Ruling 43: the course closure is final, the
     * snapshot takes precedence). A block's snapshot alone does not count (Ruling 34) and with the course reopened the map is empty.
     * Whoever has none does not appear.
     */
    Map<UUID, Set<UUID>> missedAtCourseClose(UUID courseId, Collection<UUID> userIds);

    /**
     * Function: passingPercent
     *
     * The course's minimum grade as a percentage of its scale (the one in force: the institution's or the course's if it changed it),
     * exact: {@code 7.00} out of 10 gives {@code 70}. It does not exceed 100: a custom minimum grade above the current scale does not apply.
     */
    BigDecimal passingPercent(UUID courseId);
}
