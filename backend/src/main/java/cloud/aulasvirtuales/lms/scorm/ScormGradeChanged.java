package cloud.aulasvirtuales.lms.scorm;

import java.time.Instant;
import java.util.UUID;

/**
 * Class: ScormGradeChanged
 *
 * Evento: la nota de una persona en una actividad SCORM cambió: un guardado del seguimiento o un borrado de intentos. Se compara la nota antes y
 * después en la misma transacción y solo se publica si cambió; quien escucha relee la nota, que se calcula al pedirla.
 */
public record ScormGradeChanged(UUID courseId, UUID itemId, UUID userId, Instant at) { }
