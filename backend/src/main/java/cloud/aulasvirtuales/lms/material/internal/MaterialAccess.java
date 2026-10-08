package cloud.aulasvirtuales.lms.material.internal;

import cloud.aulasvirtuales.lms.access.Capabilities;
import cloud.aulasvirtuales.lms.access.Permissions;
import cloud.aulasvirtuales.lms.catalog.CourseView;
import cloud.aulasvirtuales.lms.catalog.Courses;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Autorización por curso (spec §8): editar = {@code course:update} en el nodo del curso; ver = editar, o {@code course:view}
 * en el nodo con el curso no oculto para el usuario. Un curso oculto responde 404 a quien no puede verlo, como el catálogo.
 */
@Component
public class MaterialAccess {

    private final Courses courses;
    private final Permissions permissions;

    public MaterialAccess(Courses courses, Permissions permissions) {
        this.courses = courses;
        this.permissions = permissions;
    }

    public CourseView requireEdit(UUID courseId) {
        CourseView c = courses.require(courseId);
        if (!canEdit(c)) throw new DomainException(ErrorCode.FORBIDDEN);
        return c;
    }

    public CourseView requireView(UUID courseId) {
        CourseView c = courses.require(courseId);
        if (canEdit(c)) return c;
        UUID me = userId();
        if (courses.isHiddenFor(courseId, me)) throw new DomainException(ErrorCode.NOT_FOUND);
        if (!permissions.has(me, Capabilities.COURSE_VIEW, c.nodeId())) throw new DomainException(ErrorCode.FORBIDDEN);
        return c;
    }

    public boolean canEdit(CourseView c) {
        return permissions.has(userId(), Capabilities.COURSE_UPDATE, c.nodeId());
    }

    public boolean canEdit(UUID courseId) {
        return courses.find(courseId).map(this::canEdit).orElse(false);
    }

    /** Sin excepciones: así un curso inexistente no marca como solo-rollback la transacción del llamador. */
    public boolean canView(UUID courseId) {
        CourseView c = courses.find(courseId).orElse(null);
        if (c == null) return false;
        if (canEdit(c)) return true;
        UUID me = userId();
        return !courses.isHiddenFor(courseId, me) && permissions.has(me, Capabilities.COURSE_VIEW, c.nodeId());
    }

    private static UUID userId() { return AuthenticatedPrincipal.current().userId(); }
}
