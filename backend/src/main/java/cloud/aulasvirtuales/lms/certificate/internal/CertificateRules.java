package cloud.aulasvirtuales.lms.certificate.internal;

import cloud.aulasvirtuales.lms.assignment.CourseGrades.Grade;
import cloud.aulasvirtuales.lms.calendar.LiveAttendance.Attendance;

/**
 * Decisión pura por participante (spec frente C §4.1–§4.3), sin base de datos. Los dos tipos son independientes: quien aprueba cumple
 * también la participación. Criterios comunes: todos los ítems obligatorios completados y la asistencia mínima (sin mínimo o sin
 * sesiones celebradas, se cumple). Para la aprobación, una tarea obligatoria sin entrega con la fecha de cierre vencida cuenta como
 * resuelta (vale 0 en la nota, §4.3); para la participación sigue pendiente: quien no entregó no la completó.
 */
final class CertificateRules {

    /**
     * Lo que se sabe del participante. {@code missedClosed}: de los obligatorios que no completó, cuántos son tareas sin entrega con
     * la fecha de cierre vencida; {@code grade}: su nota sobre las tareas obligatorias; nula si el curso no tiene la aprobación activa.
     */
    record Inputs(int requiredDone, int requiredTotal, int missedClosed, Attendance attendance, Grade grade, boolean endorsed) { }

    private CertificateRules() { }

    static Outcome participation(CertificateConfig c, Inputs in) {
        if (!c.participation()) return Outcome.NOT_ENABLED;
        if (!common(c, in, in.requiredDone())) return Outcome.IN_PROGRESS;
        return endorsement(c, in);
    }

    static Outcome approval(CertificateConfig c, Inputs in) {
        if (!c.approval()) return Outcome.NOT_ENABLED;
        if (!common(c, in, in.requiredDone() + in.missedClosed())) return Outcome.IN_PROGRESS;
        Grade g = in.grade();
        if (g == null) return Outcome.IN_PROGRESS;
        if (g.ungraded() > 0) return Outcome.AWAITING_GRADING;
        if (g.awaitingSubmission() > 0 || g.possible().signum() == 0) return Outcome.IN_PROGRESS;
        if (!g.reaches(c.minGradePercent())) return Outcome.NOT_REACHED;
        return endorsement(c, in);
    }

    /** {@code done}: obligatorios que cuentan como hechos para este tipo. */
    private static boolean common(CertificateConfig c, Inputs in, int done) {
        return done == in.requiredTotal() && in.attendance().reaches(c.minAttendancePercent());
    }

    private static Outcome endorsement(CertificateConfig c, Inputs in) {
        return c.requireEndorsement() && !in.endorsed() ? Outcome.AWAITING_ENDORSEMENT : Outcome.QUALIFIED;
    }
}
