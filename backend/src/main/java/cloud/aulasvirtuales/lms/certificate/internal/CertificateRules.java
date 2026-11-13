package cloud.aulasvirtuales.lms.certificate.internal;

import cloud.aulasvirtuales.lms.calendar.LiveAttendance.Attendance;
import cloud.aulasvirtuales.lms.gradebook.CourseGradebook.OfficialGrade;
import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * Decisión pura por participante (spec frente C §4.1–§4.3, frente E §10), sin base de datos. Los dos tipos son independientes: quien
 * aprueba cumple también la participación. Criterios comunes: todos los ítems obligatorios completados (una tarea exonerada en el libro
 * cuenta como completada) y la asistencia mínima (sin mínimo o sin sesiones celebradas, se cumple). La aprobación lee la nota oficial del
 * calificador (la de «Mis notas», sobre todas las tareas del curso y lo publicado, ADR-0115): las tareas obligatorias que la persona no
 * completó no la frenan por sí mismas, las resuelve la nota cuando es definitiva (una tarea cerrada sin entrega vale 0 y queda resuelta,
 * ADR-0112; para la participación sigue pendiente: quien no entregó no la completó).
 */
final class CertificateRules {

    /**
     * La nota oficial del curso para el certificado. {@code ratio}: 0..1 exacto (puede pasar de 1 con puntos extra), nulo = «sin nota»
     * (nada cuenta), nunca un 0; {@code definitive}: no queda nada pendiente; {@code pending}: celdas pendientes (incluye las entregas sin
     * calificar); {@code ungraded}: entregas sin calificar que cuentan.
     */
    record Grade(BigDecimal ratio, boolean definitive, int pending, int ungraded) {

        static Grade of(OfficialGrade g) { return new Grade(g.ratio(), g.definitive(), g.pending(), g.ungradedSubmissions()); }

        /** Pendientes que no son entregas por calificar (tareas sin entregar, celdas manuales vacías). */
        int awaitingSubmission() { return Math.max(0, pending - ungraded); }

        /** Porcentaje entero truncado, solo para mostrar; nulo sin nota. */
        Integer percent() {
            return ratio == null ? null : ratio.multiply(BigDecimal.valueOf(100)).setScale(0, RoundingMode.DOWN).intValueExact();
        }

        /** {@code ratio * 100 >= minPercent}, sin redondeo; false sin nota. */
        boolean reaches(int minPercent) {
            return ratio != null && ratio.multiply(BigDecimal.valueOf(100)).compareTo(BigDecimal.valueOf(minPercent)) >= 0;
        }
    }

    /**
     * Lo que se sabe del participante. {@code requiredDone}: obligatorios completados (o exonerados); {@code undoneTasks}: de los que no
     * completó, cuántos son tareas (para la aprobación las resuelve la nota); {@code grade}: la nota oficial, nula si el curso no tiene la
     * aprobación activa.
     */
    record Inputs(int requiredDone, int requiredTotal, int undoneTasks, Attendance attendance, Grade grade, boolean endorsed) { }

    private CertificateRules() { }

    static Outcome participation(CertificateConfig c, Inputs in) {
        if (!c.participation()) return Outcome.NOT_ENABLED;
        if (!common(c, in, in.requiredDone())) return Outcome.IN_PROGRESS;
        return endorsement(c, in);
    }

    /**
     * Calificando si hay entregas sin calificar; en curso mientras la nota no es definitiva o si, definitiva, no hay nota («sin nota»:
     * nada cuenta, p. ej. todo exonerado; nunca se toma como un 0 % ni como «no alcanza»).
     */
    static Outcome approval(CertificateConfig c, Inputs in) {
        if (!c.approval()) return Outcome.NOT_ENABLED;
        if (!common(c, in, in.requiredDone() + in.undoneTasks())) return Outcome.IN_PROGRESS;
        Grade g = in.grade();
        if (g == null) return Outcome.IN_PROGRESS;
        if (g.ungraded() > 0) return Outcome.AWAITING_GRADING;
        if (!g.definitive() || g.ratio() == null) return Outcome.IN_PROGRESS;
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
