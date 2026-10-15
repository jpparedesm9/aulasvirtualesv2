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

    boolean canSee(EventStore.Row e, UUID userId) {
        if (e.courseId() == null) return true;
        if (courses.find(e.courseId()).isEmpty()) return false;
        if (materials.canEdit(e.courseId())) return true;
        if (courses.isHiddenFor(e.courseId(), userId)) return false;
        return enrollments.isEnrolled(userId, e.courseId());
    }
    boolean canEdit(EventStore.Row e) { return e.courseId() == null ? canManageInstitution() : materials.canEdit(e.courseId()); }
    void requireCreateInCourse(UUID courseId) {
        if (courses.find(courseId).isEmpty() || !materials.canView(courseId)) throw new DomainException(ErrorCode.NOT_FOUND);
        if (!materials.canEdit(courseId)) throw new DomainException(ErrorCode.FORBIDDEN);
    }
    void requireCreateInInstitution() { if (!canManageInstitution()) throw new DomainException(ErrorCode.FORBIDDEN); }
    UUID currentUser() { return AuthenticatedPrincipal.current().userId(); }

    private boolean canManageInstitution() { return perms.has(currentUser(), Capabilities.EVENT_MANAGE); }
}
