package cloud.aulasvirtuales.lms.calendar.internal;

import cloud.aulasvirtuales.lms.catalog.Courses;
import cloud.aulasvirtuales.lms.enrollment.Enrollments;
import cloud.aulasvirtuales.lms.identity.UserAccounts;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * A quién avisa un evento. De curso: los matriculados vigentes para quienes el curso no está oculto (si se oculta, solo siguen
 * quienes tienen {@code course:viewhidden}, p. ej. el profesor). De institución: todas las cuentas activas. No depende del
 * usuario en sesión (el recordatorio corre sin principal) ni de que la fila siga en la tabla.
 */
@Component
class EventAudience {
    private final Enrollments enrollments; private final Courses courses; private final UserAccounts users;
    EventAudience(Enrollments enrollments, Courses courses, UserAccounts users) { this.enrollments = enrollments; this.courses = courses; this.users = users; }

    /**
     * Destinatarios del evento sin {@code exceptActor} (puede ser {@code null}: no se excluye a nadie). En un curso visible no hay
     * comprobación por usuario (una consulta para el curso); solo si está oculto se filtra con {@code isHiddenFor} cada matriculado.
     */
    List<UUID> recipients(EventStore.Row e, UUID exceptActor) {
        List<UUID> base;
        if (e.courseId() == null) base = users.activeUserIds();
        else {
            List<UUID> enrolled = enrollments.enrolledUserIds(e.courseId());
            // Solo un curso oculto obliga a mirar el permiso de cada usuario; si no, el resultado es el mismo para todos.
            base = courses.isHidden(e.courseId()) ? enrolled.stream().filter(u -> !courses.isHiddenFor(e.courseId(), u)).toList() : enrolled;
        }
        return base.stream().filter(u -> !u.equals(exceptActor)).distinct().toList();
    }
}
