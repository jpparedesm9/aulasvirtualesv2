package cloud.aulasvirtuales.lms.assignment;

import java.time.Instant;
import java.util.UUID;

/**
 * Class: AssignmentSubmitted
 *
 * El estudiante entregó (o reemplazó su entrega de) una tarea. Se publica en la transacción de la entrega; {@code late} es si la
 * entrega quedó marcada como tardía y {@code at} el instante de la entrega.
 */
public record AssignmentSubmitted(UUID courseId, UUID itemId, UUID userId, boolean late, Instant at) { }
