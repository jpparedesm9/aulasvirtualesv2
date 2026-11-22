package cloud.aulasvirtuales.lms.grading;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/**
 * Class: AttemptGrades
 *
 * The grade across attempts, pure and shared (quizzes and SCORM). An attempt's grade = points / maximum score x {@code maxPoints}; the
 * activity's grade applies the method over the attempts that have a grade. It is calculated when requested: changing {@code maxPoints} rescales by itself. Calculation
 * with {@code BigDecimal} to {@value #SCALE} decimals; it is rounded only for display.
 */
public final class AttemptGrades {

    public static final int SCALE = 7;

    private AttemptGrades() { }

    /**
     * Enum: Method
     *
     * Method with several attempts (e.g. the {@code quiz_activity.grade_method} column): HIGHEST (the best), AVERAGE (the mean), FIRST (the
     * one with the lowest number) or LAST (the one with the highest number).
     */
    public enum Method { HIGHEST, AVERAGE, FIRST, LAST }

    /**
     * Class: Attempt
     *
     * A graded attempt: its number and its points over its maximum.
     */
    public record Attempt(int number, BigDecimal rawPoints, BigDecimal rawMax) { }

    /**
     * Function: attemptGrade
     *
     * The grade of an attempt over {@code maxPoints}; an attempt without a maximum (null or zero) or without points is worth 0.
     */
    public static BigDecimal attemptGrade(BigDecimal rawPoints, BigDecimal rawMax, BigDecimal maxPoints) {
        if (rawMax == null || rawMax.signum() == 0 || rawPoints == null) return BigDecimal.ZERO.setScale(SCALE);
        return rawPoints.multiply(maxPoints).divide(rawMax, SCALE, RoundingMode.HALF_UP);
    }

    /**
     * Function: grade
     *
     * The activity's grade with the chosen method.
     *
     * Parameters:
     *
     *    m         - Aggregation method.
     *    graded    - Attempts with a grade.
     *    maxPoints - Maximum points of the activity.
     *
     * Returns:
     *
     *    The grade, or empty if there are no attempts with a grade.
     */
    public static Optional<BigDecimal> grade(Method m, List<Attempt> graded, BigDecimal maxPoints) {
        if (graded.isEmpty()) return Optional.empty();
        Comparator<Attempt> byNumber = Comparator.comparingInt(Attempt::number);
        return Optional.of(switch (m) {
            case HIGHEST -> graded.stream().map(a -> of(a, maxPoints)).max(Comparator.naturalOrder()).orElseThrow();
            case AVERAGE -> graded.stream().map(a -> of(a, maxPoints)).reduce(BigDecimal.ZERO, BigDecimal::add)
                    .divide(BigDecimal.valueOf(graded.size()), SCALE, RoundingMode.HALF_UP);
            case FIRST -> of(graded.stream().min(byNumber).orElseThrow(), maxPoints);
            case LAST -> of(graded.stream().max(byNumber).orElseThrow(), maxPoints);
        });
    }

    private static BigDecimal of(Attempt a, BigDecimal maxPoints) { return attemptGrade(a.rawPoints(), a.rawMax(), maxPoints); }
}
