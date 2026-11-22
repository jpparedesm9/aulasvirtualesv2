package cloud.aulasvirtuales.lms.quiz.internal;

import cloud.aulasvirtuales.lms.access.Capabilities;
import cloud.aulasvirtuales.lms.access.Permissions;
import cloud.aulasvirtuales.lms.catalog.CourseView;
import cloud.aulasvirtuales.lms.catalog.Courses;
import cloud.aulasvirtuales.lms.enrollment.CourseGroups;
import cloud.aulasvirtuales.lms.enrollment.Enrollments;
import cloud.aulasvirtuales.lms.enrollment.GroupRef;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Class: QuizAccess
 *
 * Authorization of quizzes by course; the single source of the rule in this module, like {@code AssignmentAccess} for assignments. No new
 * capabilities: the bank, configuring and regrading ask for {@code course:update}; the report and grading, {@code assignment:grade}
 * (403 in both cases; nonexistent course or one from another institution, 404). Taking a quiz requires a current enrolment without being
 * able to edit or grade. Writes additionally call {@link CourseView#requireWritable()} (409 {@code COURSE_READ_ONLY}).
 */
@Component
public class QuizAccess {

    /** Who is asking and the course. */
    public record Ctx(CourseView course, UUID userId) { }

    private final Courses courses;
    private final Permissions permissions;
    private final Enrollments enrollments;
    private final CourseGroups groups;

    QuizAccess(Courses courses, Permissions permissions, Enrollments enrollments, CourseGroups groups) {
        this.courses = courses;
        this.permissions = permissions;
        this.enrollments = enrollments;
        this.groups = groups;
    }

    /** {@code course:update} on the course: question bank, configuration, exceptions and regrading. */
    public Ctx requireEdit(UUID courseId) {
        return require(courseId, Capabilities.COURSE_UPDATE);
    }

    /** Course staff who see the configuration: they can edit it ({@code course:update}) and/or grade ({@code assignment:grade}). */
    public record Staff(CourseView course, UUID userId, boolean canEdit, boolean canGrade) { }

    /**
     * The course staff: {@code course:update} or {@code assignment:grade}. Anyone else gets 404, as if the course did not exist
     * (students have their own view of the quiz).
     */
    public Staff requireStaff(UUID courseId) {
        CourseView course = courses.find(courseId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        UUID me = AuthenticatedPrincipal.current().userId();
        boolean edit = permissions.has(me, Capabilities.COURSE_UPDATE, course.nodeId());
        boolean grade = permissions.has(me, Capabilities.ASSIGNMENT_GRADE, course.nodeId());
        if (!edit && !grade) throw new DomainException(ErrorCode.NOT_FOUND);
        return new Staff(course, me, edit, grade);
    }

    /** {@code assignment:grade} on the course: report, manual grading and CSV. */
    Ctx requireGrade(UUID courseId) {
        return require(courseId, Capabilities.ASSIGNMENT_GRADE);
    }

    /**
     * Can they take it? A current student enrolment (role of archetype STUDENT) in the course and without {@code course:update} or
     * {@code assignment:grade} (staff do not take it: they use the preview).
     */
    boolean canAttempt(UUID courseId, UUID userId) {
        Optional<CourseView> course = courses.find(courseId);
        return course.isPresent() && canAttempt(course.get(), userId);
    }

    private boolean canAttempt(CourseView course, UUID userId) {
        long node = course.nodeId();
        return enrollments.isEnrolledStudent(userId, course.id()) && !permissions.has(userId, Capabilities.COURSE_UPDATE, node)
                && !permissions.has(userId, Capabilities.ASSIGNMENT_GRADE, node);
    }

    /** Whoever takes the quiz (spec §7, check 1): the course (404 if it does not exist) and {@link #canAttempt}; otherwise 403. */
    Ctx requireAttempter(UUID courseId) {
        CourseView course = courses.find(courseId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        UUID me = AuthenticatedPrincipal.current().userId();
        if (!canAttempt(course, me)) throw new DomainException(ErrorCode.FORBIDDEN);
        return new Ctx(course, me);
    }

    /** The course (404 if it does not exist) and whoever asks, with no further permissions: for their own attempts, which are checked by owner. */
    Ctx requireCourse(UUID courseId) {
        CourseView course = courses.find(courseId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        return new Ctx(course, AuthenticatedPrincipal.current().userId());
    }

    /** Does {@code userId} have {@code course:update} on a course's node? (e.g. the courses that can be copied from). */
    boolean canEdit(UUID userId, long courseNodeId) {
        return permissions.has(userId, Capabilities.COURSE_UPDATE, courseNodeId);
    }

    /** Of these people, the course's students that {@code viewer} can see ({@link CourseGroups#visibleStudents}). */
    Set<UUID> visibleStudents(UUID viewer, UUID courseId, Collection<UUID> userIds) {
        return groups.visibleStudents(viewer, courseId, userIds);
    }

    /**
     * Of {@code visible} (already filtered by {@link #visibleStudents}), those in the requested section ({@link CourseGroups#parseGroup}): null =
     * all, {@link CourseGroups#NO_GROUP} = those with no section, any other value = those in that section.
     */
    Set<UUID> inGroup(UUID courseId, Set<UUID> visible, UUID group) {
        if (group == null || visible.isEmpty()) return visible;
        Map<UUID, List<GroupRef>> byUser = groups.groupsByUser(courseId, visible);
        Set<UUID> out = new HashSet<>();
        for (UUID u : visible) {
            List<GroupRef> mine = byUser.getOrDefault(u, List.of());
            boolean match = CourseGroups.NO_GROUP.equals(group) ? mine.isEmpty() : mine.stream().anyMatch(g -> g.id().equals(group));
            if (match) out.add(u);
        }
        return out;
    }

    /** Is this a student with a current enrolment in the course that {@code viewer} can see ({@link CourseGroups#canSeeStudent})? */
    boolean canSeeStudent(UUID viewer, UUID courseId, UUID studentId) {
        return groups.canSeeStudent(viewer, courseId, studentId);
    }

    private Ctx require(UUID courseId, String capability) {
        CourseView course = courses.find(courseId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        UUID me = AuthenticatedPrincipal.current().userId();
        if (!permissions.has(me, capability, course.nodeId())) throw new DomainException(ErrorCode.FORBIDDEN);
        return new Ctx(course, me);
    }
}
