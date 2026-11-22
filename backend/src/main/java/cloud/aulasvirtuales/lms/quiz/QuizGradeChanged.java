package cloud.aulasvirtuales.lms.quiz;

import java.time.Instant;
import java.util.UUID;

/**
 * Class: QuizGradeChanged
 *
 * La nota de una persona en un cuestionario pudo cambiar: un intento real quedó calificado (al enviarlo sin ensayos, al calificar a
 * mano o al recalificar). Se publica en la transacción del cambio, como {@code AssignmentGraded}; quien escucha relee la nota.
 */
public record QuizGradeChanged(UUID courseId, UUID itemId, UUID userId, Instant at) { }
