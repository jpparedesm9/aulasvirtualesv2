package cloud.aulasvirtuales.lms.calendar;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Lo implementan los módulos con fechas límite (tareas, actividades del foro) aplicando su visibilidad al usuario actual. */
public interface DeadlineSource {
    List<Deadline> upcoming(UUID courseId, Instant from, Instant to);
}
