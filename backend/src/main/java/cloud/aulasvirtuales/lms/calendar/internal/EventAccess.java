package cloud.aulasvirtuales.lms.calendar.internal;

import cloud.aulasvirtuales.lms.access.Capabilities;
import cloud.aulasvirtuales.lms.access.Permissions;
import cloud.aulasvirtuales.lms.catalog.Courses;
import cloud.aulasvirtuales.lms.material.Materials;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;
import org.springframework.stereotype.Component;

/**
 * Quién ve y quién edita. Ve quien es de la audiencia ({@link EventAudience#includes}, el único sitio que la decide) y quien puede editar
 * el evento (aunque no sea de su cohorte, R4). Las comprobaciones de una lista reciben el mismo {@link EventAudience.Viewer}, calculado una
 * vez por petición con {@link #viewer()}.
 */
@Component
class EventAccess {
    private final Courses courses; private final Materials materials; private final Permissions perms; private final EventAudience audience;
    EventAccess(Courses courses, Materials materials, Permissions perms, EventAudience audience) {
        this.courses = courses; this.materials = materials; this.perms = perms; this.audience = audience;
    }

    /** El usuario ACTUAL con sus cohortes (una consulta): se calcula una vez por petición y se pasa a cada comprobación. */
    EventAudience.Viewer viewer() { return audience.viewer(currentUser()); }

    /**
     * ¿Puede el usuario ACTUAL ({@code v}) ver el evento? Si es de curso, el curso debe existir; y o es de la audiencia o puede editarlo.
     * Solo para el principal autenticado ({@code materials.canEdit} lo evalúa a él): la audiencia de terceros (avisos) es
     * {@link EventAudience#recipients}.
     */
    boolean canSee(EventStore.Row e, EventAudience.Viewer v) {
        if (e.courseId() != null && courses.find(e.courseId()).isEmpty()) return false;
        return audience.includes(e, v) || canEdit(e, v);
    }
    /**
     * Para un mismo viewer, la audiencia de un evento solo depende de su curso, su cohorte y su paralelo (curso {@code null} es la
     * institución).
     */
    record AudienceKey(UUID courseId, UUID cohortId, UUID groupId) { }

    /**
     * {@link #canSee} memorizado por {@link AudienceKey} para filtrar una lista dentro de una petición: las consultas de curso, ocultación,
     * matrícula y permiso se hacen una vez por (curso, cohorte) y no una por evento. No es seguro entre hilos ni entre peticiones.
     */
    Predicate<EventStore.Row> visibleTo(EventAudience.Viewer v) {
        Map<AudienceKey, Boolean> memo = new HashMap<>();
        return e -> memo.computeIfAbsent(new AudienceKey(e.courseId(), e.cohortId(), e.groupId()), k -> canSee(e, v));
    }
    boolean canEdit(EventStore.Row e) { return canEdit(e, null); }
    /**
     * ¿Puede el usuario ACTUAL editar el evento? Si lo dirige a un paralelo, además debe verlo ({@code seesGroup}): un docente restringido
     * que edita el curso pero no ve ese paralelo no lo ve ni lo cambia (a diferencia de una cohorte, R4: allí el editor sí lo ve). Con
     * {@code v} (el de la petición) la respuesta sobre el paralelo se recuerda; sin él se pregunta al momento.
     */
    boolean canEdit(EventStore.Row e, EventAudience.Viewer v) {
        if (e.courseId() == null) return canManageInstitution();
        if (!materials.canEdit(e.courseId())) return false;
        return v != null ? audience.seesGroup(e, v) : audience.seesGroup(e, currentUser(), new HashMap<>());
    }
    /** ¿Es el usuario ACTUAL de la audiencia del evento (puede responder a la asistencia)? Un editor fuera de ella lo ve pero no lo es. */
    boolean isAudience(EventStore.Row e, EventAudience.Viewer v) { return audience.includes(e, v); }
    void requireCreateInCourse(UUID courseId) {
        if (courses.find(courseId).isEmpty() || !materials.canView(courseId)) throw new DomainException(ErrorCode.NOT_FOUND);
        if (!materials.canEdit(courseId)) throw new DomainException(ErrorCode.FORBIDDEN);
    }
    /** Tras el permiso: un curso de un periodo cerrado no admite crear, editar ni borrar sus eventos (409). Sin curso, no hace nada. */
    void requireCourseWritable(UUID courseId) {
        if (courseId != null && courses.isReadOnly(courseId)) throw new DomainException(ErrorCode.COURSE_READ_ONLY);
    }
    void requireCreateInInstitution() { if (!canManageInstitution()) throw new DomainException(ErrorCode.FORBIDDEN); }
    UUID currentUser() { return AuthenticatedPrincipal.current().userId(); }

    private boolean canManageInstitution() { return perms.has(currentUser(), Capabilities.EVENT_MANAGE); }
}
