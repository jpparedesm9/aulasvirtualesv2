package cloud.aulasvirtuales.lms.quiz.internal;

import cloud.aulasvirtuales.lms.quiz.internal.grading.QuestionType;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/**
 * La nota del cuestionario, pura (spec §6 y global «Puntos y fracciones»). La de un intento = puntos / puntaje de sus casillas que
 * puntúan × {@code max_points}; la del cuestionario aplica el método sobre los intentos calificados que no son de vista previa. Se
 * calcula al pedirla: cambiar {@code max_points} reescala sola. Cálculo con {@code BigDecimal} a {@value #SCALE} decimales; se
 * redondea solo al mostrar. La usan la vista del estudiante (Tarea 8) y el calificador (Tarea 9).
 */
final class QuizGrades {

    static final int SCALE = 7;

    private QuizGrades() { }

    /** Método con varios intentos (columna {@code quiz_activity.grade_method}). */
    enum GradeMethod { HIGHEST, AVERAGE, FIRST, LAST }

    /** Un intento calificado: su número y sus puntos sobre el puntaje de sus casillas. */
    record AttemptGrade(int number, BigDecimal rawPoints, BigDecimal rawMax) { }

    /** La nota de un intento sobre {@code maxPoints}; un intento sin casillas que puntúen vale 0. */
    static BigDecimal attemptGrade(BigDecimal rawPoints, BigDecimal rawMax, BigDecimal maxPoints) {
        if (rawMax == null || rawMax.signum() == 0 || rawPoints == null) return BigDecimal.ZERO.setScale(SCALE);
        return rawPoints.multiply(maxPoints).divide(rawMax, SCALE, RoundingMode.HALF_UP);
    }

    /** La nota del cuestionario con el método; vacía si no hay intentos calificados. */
    static Optional<BigDecimal> grade(GradeMethod m, List<AttemptGrade> graded, BigDecimal maxPoints) {
        if (graded.isEmpty()) return Optional.empty();
        Comparator<AttemptGrade> byNumber = Comparator.comparingInt(AttemptGrade::number);
        return Optional.of(switch (m) {
            case HIGHEST -> graded.stream().map(a -> of(a, maxPoints)).max(Comparator.naturalOrder()).orElseThrow();
            case AVERAGE -> graded.stream().map(a -> of(a, maxPoints)).reduce(BigDecimal.ZERO, BigDecimal::add)
                    .divide(BigDecimal.valueOf(graded.size()), SCALE, RoundingMode.HALF_UP);
            case FIRST -> of(graded.stream().min(byNumber).orElseThrow(), maxPoints);
            case LAST -> of(graded.stream().max(byNumber).orElseThrow(), maxPoints);
        });
    }

    /**
     * Los puntos de un intento enviado: la suma de los puntos de sus preguntas que puntúan (un ensayo aún sin calificar no suma), como
     * al enviarlo; tras calificar a mano o recalificar se vuelven a sumar así.
     */
    static BigDecimal rawPoints(List<AttemptStore.QuestionRow> rows) {
        return rows.stream().filter(r -> r.snapshot().type() != QuestionType.DESCRIPTION && r.points() != null)
                .map(AttemptStore.QuestionRow::points).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private static BigDecimal of(AttemptGrade a, BigDecimal maxPoints) { return attemptGrade(a.rawPoints(), a.rawMax(), maxPoints); }
}
