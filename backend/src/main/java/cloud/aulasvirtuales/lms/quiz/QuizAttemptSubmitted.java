package cloud.aulasvirtuales.lms.quiz;

import java.time.Instant;
import java.util.UUID;

/**
 * Class: QuizAttemptSubmitted
 *
 * Un intento real (no de vista previa) de un cuestionario se envió: por la persona, al leerlo vencido o por el envío automático. Se
 * publica en la transacción del envío. {@code at}: la hora del envío (la hora límite si llegó vencido).
 */
public record QuizAttemptSubmitted(UUID courseId, UUID itemId, UUID userId, UUID attemptId, Instant at) { }
