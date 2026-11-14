package cloud.aulasvirtuales.lms.quiz.internal;

import cloud.aulasvirtuales.lms.quiz.internal.grading.QuestionType;
import java.math.BigDecimal;
import java.util.List;

/**
 * Los puntos de un intento de cuestionario. La nota de un intento y la del cuestionario salen de
 * {@link cloud.aulasvirtuales.lms.grading.AttemptGrades}, compartida con SCORM.
 */
final class QuizGrades {

    private QuizGrades() { }

    /**
     * Los puntos de un intento enviado: la suma de los puntos de sus preguntas que puntúan (un ensayo aún sin calificar no suma), como
     * al enviarlo; tras calificar a mano o recalificar se vuelven a sumar así.
     */
    static BigDecimal rawPoints(List<AttemptStore.QuestionRow> rows) {
        return rows.stream().filter(r -> r.snapshot().type() != QuestionType.DESCRIPTION && r.points() != null)
                .map(AttemptStore.QuestionRow::points).reduce(BigDecimal.ZERO, BigDecimal::add);
    }
}
