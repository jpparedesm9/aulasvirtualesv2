package cloud.aulasvirtuales.lms.calendar;

import java.time.Instant;
import java.util.UUID;

/**
 * Class: Deadline
 *
 * Fecha límite de otra actividad del curso que el calendario muestra como entrada de solo lectura.
 */
public record Deadline(String kind, UUID courseId, UUID itemId, String title, Instant at, String href) { }
