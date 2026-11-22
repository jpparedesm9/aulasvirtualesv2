package cloud.aulasvirtuales.lms.assignment;

import java.time.Instant;
import java.util.UUID;

/**
 * Class: AssignmentReturned
 *
 * Una entrega calificada fue devuelta (se le quitó la nota para que el estudiante pueda reemplazarla). Se publica en la misma
 * transacción que {@code returnSubmission}; devolver una entrega que ya no tenía nota no publica nada.
 */
public record AssignmentReturned(UUID courseId, UUID itemId, UUID userId, Instant at) { }
