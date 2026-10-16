package cloud.aulasvirtuales.lms.calendar.internal;

import cloud.aulasvirtuales.lms.catalog.Courses;
import cloud.aulasvirtuales.lms.enrollment.Cohorts;
import cloud.aulasvirtuales.lms.enrollment.Enrollments;
import cloud.aulasvirtuales.lms.identity.UserAccounts;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * El ÚNICO sitio que decide la audiencia de un evento: quién lo ve como destinatario ({@link #includes}) y a quién se avisa
 * ({@link #recipients}). La cohorte va primero: con cohorte, solo sus miembros. Después, de curso: los matriculados vigentes para quienes
 * el curso no está oculto (si se oculta, solo siguen quienes tienen {@code course:viewhidden}, p. ej. el profesor); de institución: todas
 * las cuentas activas. Se calcula al consultar (entrar o salir de la cohorte cuenta al momento). Quien edita sin ser de la audiencia ve el
 * evento ({@link EventAccess#canSee}) pero no es su audiencia (R4).
 */
@Component
class EventAudience {
    /** Quien consulta, con sus cohortes leídas UNA vez por petición (R7). */
    record Viewer(UUID userId, Set<UUID> cohorts) { }

    private final Enrollments enrollments; private final Courses courses; private final UserAccounts users; private final Cohorts cohorts;
    EventAudience(Enrollments enrollments, Courses courses, UserAccounts users, Cohorts cohorts) {
        this.enrollments = enrollments; this.courses = courses; this.users = users; this.cohorts = cohorts;
    }

    Viewer viewer(UUID userId) { return new Viewer(userId, cohorts.cohortIdsOf(userId)); }

    /**
     * ¿Es {@code v} de la audiencia de {@code e}? Con cohorte que no es suya, no (aunque esté matriculado). De institución, sí. De curso:
     * curso no oculto para él y matrícula vigente.
     */
    boolean includes(EventStore.Row e, Viewer v) {
        if (e.cohortId() != null && !v.cohorts().contains(e.cohortId())) return false;
        if (e.courseId() == null) return true;
        return !courses.isHiddenFor(e.courseId(), v.userId()) && enrollments.isEnrolled(v.userId(), e.courseId());
    }

    /**
     * Destinatarios del evento sin {@code exceptActor} (puede ser {@code null}: no se excluye a nadie). Con cohorte, solo sus miembros (la
     * intersección se hace antes de mirar el curso oculto). En un curso visible no hay comprobación por usuario (una consulta para el curso);
     * solo si está oculto se filtra con {@code isHiddenFor} cada matriculado. No depende del usuario en sesión (el recordatorio corre sin
     * principal) ni de que la fila siga en la tabla.
     */
    List<UUID> recipients(EventStore.Row e, UUID exceptActor) {
        List<UUID> base = e.courseId() == null ? users.activeUserIds() : enrollments.enrolledUserIds(e.courseId());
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
