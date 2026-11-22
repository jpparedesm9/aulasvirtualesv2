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
 * Autorización de las tareas por curso e ítem; única fuente de la regla. Ver = poder ver el curso y que el ítem {@code ASSIGNMENT}
 * (y su sección) sea visible para quien pregunta; si no, 404 sin revelar que existe. Editar (configurar la tarea) añade {@code course:update} y
 * calificar añade {@code assignment:grade} (403 en ambos casos); entregar exige estar matriculado sin poder editar ni calificar (403).
 */
@Component
class AssignmentAccess {

    /** Quién pregunta, el curso y el ítem de la tarea; {@code canEdit}: edita el material del curso (configura);
     *  {@code canGrade}: califica las entregas. */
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

    /** 404 si el curso no existe o no se ve, o si el ítem no es una tarea de ESTE curso visible para quien pregunta. */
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

    /** Quien entrega: matriculado y sin permiso de editar el curso ni de calificar (docentes y administración ⇒ 403). */
    Ctx requireSubmitter(UUID courseId, UUID itemId) {
        Ctx ctx = requireView(courseId, itemId);
        if (ctx.canEdit() || ctx.canGrade() || !enrollments.isEnrolled(ctx.userId(), courseId)) throw new DomainException(ErrorCode.FORBIDDEN);
        return ctx;
    }

    private static DomainException notFound() { return new DomainException(ErrorCode.NOT_FOUND); }
}
