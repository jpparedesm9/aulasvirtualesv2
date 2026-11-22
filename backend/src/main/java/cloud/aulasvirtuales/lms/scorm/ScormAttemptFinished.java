package cloud.aulasvirtuales.lms.scorm;

import java.time.Instant;
import java.util.UUID;

/**
 * Class: ScormAttemptFinished
 *
 * Evento: un intento de una actividad SCORM quedó terminado: todos los módulos con seguimiento están completados o aprobados. Se publica en la
 * transacción del guardado que lo terminó (nunca en la vista previa del personal). {@code at}: la hora de ese guardado.
 */
public record ScormAttemptFinished(UUID courseId, UUID itemId, UUID userId, UUID attemptId, Instant at) { }
