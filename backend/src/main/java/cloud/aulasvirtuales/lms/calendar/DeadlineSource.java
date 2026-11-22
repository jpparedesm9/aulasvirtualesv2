package cloud.aulasvirtuales.lms.calendar;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Interface: DeadlineSource
 *
 * Lo implementan los módulos con fechas límite (tareas, actividades del foro) aplicando su visibilidad al usuario actual.
 */
public interface DeadlineSource {

    /**
     * Function: upcoming
     *
     * Fechas límite del curso entre {@code from} y {@code to} que el usuario actual puede ver.
     */
    List<Deadline> upcoming(UUID courseId, Instant from, Instant to);
}
