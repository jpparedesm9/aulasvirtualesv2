package cloud.aulasvirtuales.lms.assignment.internal;

import cloud.aulasvirtuales.lms.access.Capabilities;
import cloud.aulasvirtuales.lms.access.Permissions;
import cloud.aulasvirtuales.lms.catalog.CourseView;
import cloud.aulasvirtuales.lms.catalog.Courses;
import cloud.aulasvirtuales.lms.enrollment.Enrollments;
import cloud.aulasvirtuales.lms.material.ActivityItemView;
import cloud.aulasvirtuales.lms.material.ItemKind;
import cloud.aulasvirtuales.lms.material.Materials;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Class: AssignmentAccess
 *
 * Authorization of assignments per course and item; the single source of the rule. View = being able to see the course and the
 * {@code ASSIGNMENT} item (and its section) being visible to whoever asks; otherwise 404 without revealing that it exists. Editing
 * (configuring the assignment) adds {@code course:update} and grading adds {@code assignment:grade} (403 in both cases); submitting
 * requires being enrolled without being able to edit or grade (403).
 */
@Component
class AssignmentAccess {

    /** Who is asking, the course and the assignment item; {@code canEdit}: edits the course material (configures);
     *  {@code canGrade}: grades the submissions. */
    record Ctx(CourseView course, UUID userId, ActivityItemView item, boolean canEdit, boolean canGrade) { }

    private final Courses courses;
    private final Materials materials;
    private final Enrollments enrollments;
    private final Permissions permissions;

    AssignmentAccess(Courses courses, Materials materials, Enrollments enrollments, Permissions permissions) {
        this.courses = courses;
        this.materials = materials;
        this.enrollments = enrollments;
        this.permissions = permissions;
    }

    /** 404 if the course does not exist or is not visible, or if the item is not an assignment of THIS course visible to whoever asks. */
    Ctx requireView(UUID courseId, UUID itemId) {
        CourseView course = courses.find(courseId).orElseThrow(AssignmentAccess::notFound);
        if (!materials.canView(courseId)) throw notFound();
        ActivityItemView item = materials.activityItem(courseId, itemId, ItemKind.ASSIGNMENT)
                .filter(ActivityItemView::visibleToCurrentUser).orElseThrow(AssignmentAccess::notFound);
        UUID userId = AuthenticatedPrincipal.current().userId();
        boolean canGrade = permissions.has(userId, Capabilities.ASSIGNMENT_GRADE, course.nodeId());
        return new Ctx(course, userId, item, materials.canEdit(courseId), canGrade);
    }

    Ctx requireEdit(UUID courseId, UUID itemId) {
        Ctx ctx = requireView(courseId, itemId);
        if (!ctx.canEdit()) throw new DomainException(ErrorCode.FORBIDDEN);
        return ctx;
    }

    Ctx requireGrade(UUID courseId, UUID itemId) {
        Ctx ctx = requireView(courseId, itemId);
        if (!ctx.canGrade()) throw new DomainException(ErrorCode.FORBIDDEN);
        return ctx;
    }

    /** Whoever submits: enrolled and without permission to edit the course or to grade (teachers and administration ⇒ 403). */
    Ctx requireSubmitter(UUID courseId, UUID itemId) {
        Ctx ctx = requireView(courseId, itemId);
        if (ctx.canEdit() || ctx.canGrade() || !enrollments.isEnrolled(ctx.userId(), courseId)) throw new DomainException(ErrorCode.FORBIDDEN);
        return ctx;
    }

    private static DomainException notFound() { return new DomainException(ErrorCode.NOT_FOUND); }
}
