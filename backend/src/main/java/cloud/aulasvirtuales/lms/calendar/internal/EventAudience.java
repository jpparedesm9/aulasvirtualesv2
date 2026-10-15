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

    /** Destinatarios del evento sin {@code exceptActor} (puede ser {@code null}: no se excluye a nadie). */
    List<UUID> recipients(EventStore.Row e, UUID exceptActor) {
        List<UUID> base = e.courseId() == null ? users.activeUserIds()
                : enrollments.enrolledUserIds(e.courseId()).stream().filter(u -> !courses.isHiddenFor(e.courseId(), u)).toList();
        return base.stream().filter(u -> !u.equals(exceptActor)).distinct().toList();
    }
}
