package cloud.aulasvirtuales.lms.grading;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/**
 * La nota entre intentos, pura y compartida (cuestionarios y SCORM). La de un intento = puntos / puntaje máximo × {@code maxPoints};
 * la de la actividad aplica el método sobre los intentos con nota. Se calcula al pedirla: cambiar {@code maxPoints} reescala sola.
 * Cálculo con {@code BigDecimal} a {@value #SCALE} decimales; se redondea solo al mostrar.
 */
public final class AttemptGrades {

    public static final int SCALE = 7;

    private AttemptGrades() { }

    /** Método con varios intentos (p. ej. la columna {@code quiz_activity.grade_method}). */
    public enum Method { HIGHEST, AVERAGE, FIRST, LAST }

    /** Un intento con nota: su número y sus puntos sobre su máximo. */
    public record Attempt(int number, BigDecimal rawPoints, BigDecimal rawMax) { }

    /** La nota de un intento sobre {@code maxPoints}; un intento sin máximo vale 0. */
    public static BigDecimal attemptGrade(BigDecimal rawPoints, BigDecimal rawMax, BigDecimal maxPoints) {
        if (rawMax == null || rawMax.signum() == 0 || rawPoints == null) return BigDecimal.ZERO.setScale(SCALE);
        return rawPoints.multiply(maxPoints).divide(rawMax, SCALE, RoundingMode.HALF_UP);
    }

    /** La nota de la actividad con el método; vacía si no hay intentos con nota. */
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
