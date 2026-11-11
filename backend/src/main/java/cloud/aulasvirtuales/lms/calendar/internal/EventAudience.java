package cloud.aulasvirtuales.lms.calendar.internal;

import cloud.aulasvirtuales.lms.catalog.Courses;
import cloud.aulasvirtuales.lms.enrollment.Cohorts;
import cloud.aulasvirtuales.lms.enrollment.CourseGroups;
import cloud.aulasvirtuales.lms.enrollment.Enrollments;
import cloud.aulasvirtuales.lms.identity.UserAccounts;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * El ÚNICO sitio que decide la audiencia de un evento: quién lo ve como destinatario ({@link #includes}) y a quién se avisa
 * ({@link #recipients}). La audiencia limitada va primero: con cohorte, solo sus miembros; con paralelo, solo quien lo ve
 * ({@link CourseGroups#seesGroup}: sus miembros y los docentes que lo ven; un evento tiene a lo sumo una de las dos). Después, de curso: los matriculados vigentes para quienes
 * el curso no está oculto (si se oculta, solo siguen quienes tienen {@code course:viewhidden}, p. ej. el profesor); de institución: todas
 * las cuentas activas. Se calcula al consultar (entrar o salir de la cohorte cuenta al momento). Quien edita sin ser de la audiencia ve el
 * evento ({@link EventAccess#canSee}) pero no es su audiencia (R4).
 */
@Component
class EventAudience {
    /**
     * Quien consulta, con sus cohortes leídas UNA vez por petición (R7) y, por paralelo, si lo ve (se pregunta la primera vez y se recuerda:
     * una consulta por paralelo distinto, no por evento). El mapa es de la petición: no es seguro entre hilos ni se comparte entre peticiones.
     */
    record Viewer(UUID userId, Set<UUID> cohorts, Map<UUID, Boolean> groupSight) {
        Viewer(UUID userId, Set<UUID> cohorts) { this(userId, cohorts, new HashMap<>()); }
    }

    private final Enrollments enrollments; private final Courses courses; private final UserAccounts users; private final Cohorts cohorts;
    private final CourseGroups courseGroups;
    EventAudience(Enrollments enrollments, Courses courses, UserAccounts users, Cohorts cohorts, CourseGroups courseGroups) {
        this.enrollments = enrollments; this.courses = courses; this.users = users; this.cohorts = cohorts; this.courseGroups = courseGroups;
    }

    Viewer viewer(UUID userId) { return new Viewer(userId, cohorts.cohortIdsOf(userId)); }

    /** ¿Ve {@code v} el paralelo del evento? Sin paralelo, sí. Se recuerda en el {@code viewer} (ver {@link Viewer}). */
    boolean seesGroup(EventStore.Row e, Viewer v) { return seesGroup(e, v.userId(), v.groupSight()); }

    /** Como {@link #seesGroup(EventStore.Row, Viewer)} con la memoria dada, para quien aún no tiene un {@code Viewer}. */
    boolean seesGroup(EventStore.Row e, UUID userId, Map<UUID, Boolean> sight) {
        if (e.groupId() == null) return true;
        if (e.courseId() == null) return false;      // un paralelo es de un curso: un evento de institución no puede llevarlo
        return sight.computeIfAbsent(e.groupId(), g -> courseGroups.seesGroup(userId, e.courseId(), g));
    }

    /**
     * ¿Es {@code v} de la audiencia de {@code e}? Con cohorte que no es suya, o con un paralelo que no ve, no (aunque esté matriculado). De institución, sí. De curso:
     * curso no oculto para él y matrícula vigente.
     */
    boolean includes(EventStore.Row e, Viewer v) {
        if (e.cohortId() != null && !v.cohorts().contains(e.cohortId())) return false;
        if (!seesGroup(e, v)) return false;
        if (e.courseId() == null) return true;
        return !courses.isHiddenFor(e.courseId(), v.userId()) && enrollments.isEnrolled(v.userId(), e.courseId());
    }

    /**
     * Destinatarios del evento sin {@code exceptActor} (puede ser {@code null}: no se excluye a nadie). Con paralelo, los matriculados que lo
     * ven (una consulta en bloque, {@link CourseGroups#enrolledWhoSeeGroup}). Con cohorte, solo sus miembros (la
     * intersección se hace antes de mirar el curso oculto). En un curso visible no hay comprobación por usuario (una consulta para el curso);
     * solo si está oculto se filtra con {@code isHiddenFor} cada matriculado. No depende del usuario en sesión (el recordatorio corre sin
     * principal) ni de que la fila siga en la tabla.
     */
    List<UUID> recipients(EventStore.Row e, UUID exceptActor) {
        List<UUID> base = e.courseId() == null ? users.activeUserIds()
                : e.groupId() != null ? courseGroups.enrolledWhoSeeGroup(e.courseId(), e.groupId()) : enrollments.enrolledUserIds(e.courseId());
        if (e.cohortId() != null) {
            Set<UUID> members = new HashSet<>(cohorts.memberIds(e.cohortId()));
            base = base.stream().filter(members::contains).toList();
        }
        // Solo un curso oculto obliga a mirar el permiso de cada usuario; si no, el resultado es el mismo para todos.
        if (e.courseId() != null && !base.isEmpty() && courses.isHidden(e.courseId())) {
            base = base.stream().filter(u -> !courses.isHiddenFor(e.courseId(), u)).toList();
        }
        return base.stream().filter(u -> !u.equals(exceptActor)).distinct().toList();
    }
}
