package cloud.aulasvirtuales.lms.calendar;

import java.util.Collection;
import java.util.Map;
import java.util.UUID;

/**
 * Interface: LiveAttendance
 *
 * Asistencia a las sesiones en vivo de un curso, para el criterio del certificado (spec frente C §4.2): «entró al menos una vez» a las
 * reuniones de la plataforma que llegaron a iniciarse. No exige usuario autenticado (la llaman otros módulos y un job) pero sí el
 * {@code TenantContext}.
 */
public interface LiveAttendance {

    /**
     * Class: Attendance
     *
     * {@code held}: sesiones celebradas de su audiencia; {@code attended}: de esas, en cuántas entró.
     */
    record Attendance(int held, int attended) {

        /**
         * Function: percent
         *
         * Porcentaje entero truncado de asistencia.
         *
         * Returns:
         *
         *    {@code null} si {@code held} es 0.
         */
        public Integer percent() {
            return held == 0 ? null : attended * 100 / held;
        }

        /**
         * Function: reaches
         *
         * ¿Cumple el mínimo de asistencia del certificado? Sin mínimo o sin sesiones celebradas devuelve {@code true}; si no,
         * {@code attended * 100 >= minPercent * held}.
         */
        public boolean reaches(Integer minPercent) {
            if (minPercent == null || held == 0) return true;
            return attended * 100L >= (long) minPercent * held;
        }
    }

    /**
     * Function: attendance
     *
     * Para cada usuario: sesiones del curso celebradas (meeting_held_at no nulo) cuya audiencia lo incluye, y de esas, en cuántas entró.
     * Sin sesión: bajo el TenantContext. Todo usuario pedido aparece en el mapa. La audiencia aquí es por pertenencia, sin mirar el estado
     * de la matrícula ni si el curso está oculto: dirigida a una cohorte, sus miembros; a un paralelo, sus miembros; de todo el curso,
     * todos los pedidos (quien llama pasa solo a los elegibles, también con la matrícula terminada o suspendida).
     *
     * Parameters:
     *
     *    courseId - Curso cuyas sesiones se cuentan.
     *    userIds  - Usuarios a consultar; todos aparecen en el mapa devuelto.
     */
    Map<UUID, Attendance> attendance(UUID courseId, Collection<UUID> userIds);
}
