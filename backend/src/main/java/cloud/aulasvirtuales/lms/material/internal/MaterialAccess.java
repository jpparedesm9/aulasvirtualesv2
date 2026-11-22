package cloud.aulasvirtuales.lms.material.internal;

import cloud.aulasvirtuales.lms.access.Capabilities;
import cloud.aulasvirtuales.lms.access.Permissions;
import cloud.aulasvirtuales.lms.catalog.CourseView;
import cloud.aulasvirtuales.lms.catalog.Courses;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import java.util.Collection;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Class: MaterialAccess
 *
 * Autorización por curso (spec §8): editar = {@code course:update} en el nodo del curso; ver = editar, o {@code course:view} en el nodo
 * con el curso no oculto para el usuario. Un curso oculto responde 404 a quien no puede verlo, como el catálogo. La regla de lectura
 * vive en un solo veredicto ({@code verdictOf}) que traducen {@link #requireView} y {@link #canView}.
 */
@Component
public class MaterialAccess {

    private final Courses courses;
    private final Permissions permissions;

    public MaterialAccess(Courses courses, Permissions permissions) {
        this.courses = courses;
        this.permissions = permissions;
    }

    /**
     * Function: requireEdit
     *
     * Exige poder editar el curso: 404 si no existe y 403 si no puede. No mira el periodo.
     */
    public CourseView requireEdit(UUID courseId) {
        CourseView c = courses.require(courseId);
        if (!canEdit(c)) throw new DomainException(ErrorCode.FORBIDDEN);
        return c;
    }

    /**
     * Function: requireWrite
     *
     * Puerta de escritura del material: {@link #requireEdit} (404/403 como siempre) y después 409 {@code COURSE_READ_ONLY} si el periodo
     * del curso está cerrado. {@code requireEdit} y {@code canEdit} no miran el periodo porque también deciden lecturas (borradores).
     */
    public CourseView requireWrite(UUID courseId) {
        CourseView c = requireEdit(courseId);
        c.requireWritable();
        return c;
    }

    /**
     * Function: requireWritable
     *
     * Puerta de escritura sin usuario (publicaciones del sistema): 404 si no existe, 409 si es de solo lectura.
     */
    public void requireWritable(UUID courseId) {
        courses.require(courseId).requireWritable();
    }

    /** Los cursos de solo lectura entre {@code courseIds}: las tareas automáticas los saltan. */
    public Set<UUID> readOnlyAmong(Collection<UUID> courseIds) {
        return courses.readOnlyAmong(courseIds);
    }

    /**
     * Function: requireView
     *
     * Exige poder ver el curso: 404 si no existe o está oculto para el usuario, 403 si no tiene {@code course:view}. Quien edita siempre ve.
     */
    public CourseView requireView(UUID courseId) {
        CourseView c = courses.require(courseId);
        return switch (verdictOf(c)) {
            case EDIT, VIEW -> c;
            case HIDDEN -> throw new DomainException(ErrorCode.NOT_FOUND);
            case DENIED -> throw new DomainException(ErrorCode.FORBIDDEN);
        };
    }

    public boolean canEdit(CourseView c) {
        return permissions.has(userId(), Capabilities.COURSE_UPDATE, c.nodeId());
    }

    public boolean canEdit(UUID courseId) {
        return courses.find(courseId).map(this::canEdit).orElse(false);
    }

    /**
     * Function: canView
     *
     * Indica si el usuario puede ver el curso. Sin excepciones: así un curso inexistente no marca como solo-rollback la transacción de
     * quien llama.
     */
    public boolean canView(UUID courseId) {
        return courses.find(courseId).map(c -> switch (verdictOf(c)) {
            case EDIT, VIEW -> true;
            case HIDDEN, DENIED -> false;
        }).orElse(false);
    }

    /** Veredicto de lectura de un curso existente; única fuente de la regla que traducen {@link #requireView} y {@link #canView}. */
    private enum Verdict { EDIT, VIEW, HIDDEN, DENIED }

    private Verdict verdictOf(CourseView c) {
        if (canEdit(c)) return Verdict.EDIT;
        UUID me = userId();
        if (courses.isHiddenFor(c.id(), me)) return Verdict.HIDDEN;
        return permissions.has(me, Capabilities.COURSE_VIEW, c.nodeId()) ? Verdict.VIEW : Verdict.DENIED;
    }

    private static UUID userId() { return AuthenticatedPrincipal.current().userId(); }
}
