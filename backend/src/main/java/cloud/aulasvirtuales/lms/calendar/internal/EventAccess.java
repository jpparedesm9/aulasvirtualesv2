package cloud.aulasvirtuales.lms.calendar.internal;

import cloud.aulasvirtuales.lms.access.Capabilities;
import cloud.aulasvirtuales.lms.access.Permissions;
import cloud.aulasvirtuales.lms.catalog.Courses;
import cloud.aulasvirtuales.lms.enrollment.Enrollments;
import cloud.aulasvirtuales.lms.material.Materials;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** Quién ve y quién edita. Evento de curso: miembros con matrícula y editores; de institución: cualquier usuario del tenant. */
@Component
class EventAccess {
    private final Courses courses; private final Materials materials; private final Enrollments enrollments; private final Permissions perms;
    EventAccess(Courses courses, Materials materials, Enrollments enrollments, Permissions perms) { this.courses = courses; this.materials = materials; this.enrollments = enrollments; this.perms = perms; }

    /**
     * ¿Puede el usuario ACTUAL ver el evento? Solo para el principal autenticado ({@code materials.canEdit} lo evalúa a él):
     * no sirve para decidir la audiencia de terceros (avisos del planificador).
     */
    boolean canSee(EventStore.Row e) {
        if (e.courseId() == null) return true;
        if (courses.find(e.courseId()).isEmpty()) return false;
        if (materials.canEdit(e.courseId())) return true;
        UUID me = currentUser();
        if (courses.isHiddenFor(e.courseId(), me)) return false;
        return enrollments.isEnrolled(me, e.courseId());
    }
    boolean canEdit(EventStore.Row e) { return e.courseId() == null ? canManageInstitution() : materials.canEdit(e.courseId()); }
    /**
     * ¿Es el usuario ACTUAL de la audiencia del evento (puede responder a la asistencia)? De institución: cualquiera de la institución.
     * De curso: matrícula vigente y curso no oculto para él (un editor sin matrícula lo ve pero no es de la audiencia).
     */
    boolean isAudience(EventStore.Row e) {
        if (e.courseId() == null) return true;
        UUID me = currentUser();
        return !courses.isHiddenFor(e.courseId(), me) && enrollments.isEnrolled(me, e.courseId());
    }
    void requireCreateInCourse(UUID courseId) {
        if (courses.find(courseId).isEmpty() || !materials.canView(courseId)) throw new DomainException(ErrorCode.NOT_FOUND);
        if (!materials.canEdit(courseId)) throw new DomainException(ErrorCode.FORBIDDEN);
    }
    void requireCreateInInstitution() { if (!canManageInstitution()) throw new DomainException(ErrorCode.FORBIDDEN); }
    UUID currentUser() { return AuthenticatedPrincipal.current().userId(); }

    private boolean canManageInstitution() { return perms.has(currentUser(), Capabilities.EVENT_MANAGE); }
}
