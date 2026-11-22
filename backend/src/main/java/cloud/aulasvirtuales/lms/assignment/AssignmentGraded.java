package cloud.aulasvirtuales.lms.assignment;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * Class: AssignmentGraded
 *
 * Una entrega fue calificada (o recalificada). Se publica en la transacción de la calificación; devolver la entrega (quitar la
 * nota) no publica nada. {@code points} es la nota guardada y {@code graderId} quien califica.
 */
public record AssignmentGraded(UUID courseId, UUID itemId, UUID userId, BigDecimal points, UUID graderId, Instant at) { }
