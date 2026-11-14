package cloud.aulasvirtuales.lms.scorm.internal.track;

import cloud.aulasvirtuales.lms.grading.AttemptGrades;
import cloud.aulasvirtuales.lms.scorm.internal.ScoreMethod;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Nota de un intento (según el método de la actividad) y entre intentos (con {@link AttemptGrades}). Puro, sin Spring. */
public final class ScormScoring {

    private static final int SCALE = AttemptGrades.SCALE;

    private ScormScoring() { }

    /** Un módulo del paquete del intento; sin registro = {@code (false, null)}. {@code score} de 0 a 1. */
    public record ScoResult(boolean done, BigDecimal score) { }

    /**
     * Los módulos de un intento, con su número; la nota solo mira {@code number} y {@code scos}. El resto describe el intento para las
     * vistas ({@code /me}, informe, calificador): su id, inicio, última actividad y si está terminado ({@code finished_at}).
     */
    public record AttemptTracks(int number, List<ScoResult> scos, UUID id, Instant startedAt, Instant lastActivityAt, boolean finished) {

        /** Solo lo que pesa en la nota (pruebas puras). */
        public AttemptTracks(int number, List<ScoResult> scos) { this(number, scos, null, null, null, ScormScoring.finished(scos)); }
    }

    /** Todos hechos; un paquete sin módulos con seguimiento (solo recursos) está terminado. */
    public static boolean finished(List<ScoResult> scos) { return scos.stream().allMatch(ScoResult::done); }

    /** La nota de la actividad (sobre {@code maxPoints}) entre los intentos que tienen nota; vacía si ninguno la tiene. */
    public static Optional<BigDecimal> grade(ScoreMethod sm, AttemptGrades.Method am, BigDecimal maxPoints, List<AttemptTracks> attempts) {
        List<AttemptGrades.Attempt> graded = new ArrayList<>();
        for (AttemptTracks a : attempts) {
            attemptFraction(sm, a.scos()).ifPresent(f -> graded.add(new AttemptGrades.Attempt(a.number(), f, BigDecimal.ONE)));
        }
        return AttemptGrades.grade(am, graded, maxPoints);
    }

    /** La nota de un intento, de 0 a 1; vacía si no tiene nota. */
    public static Optional<BigDecimal> attemptFraction(ScoreMethod m, List<ScoResult> scos) {
        List<BigDecimal> scored = scos.stream().map(ScoResult::score).filter(s -> s != null).toList();
        int n = scos.size();
        if (m == ScoreMethod.COMPLETED_SCOS) {
            if (n == 0) return Optional.of(one());
            long done = scos.stream().filter(ScoResult::done).count();
            return Optional.of(divide(BigDecimal.valueOf(done), n));
        }
        if (scored.isEmpty()) return finished(scos) ? Optional.of(one()) : Optional.empty();
        BigDecimal sum = scored.stream().reduce(BigDecimal.ZERO, BigDecimal::add);
        return Optional.of(switch (m) {
            case AVERAGE -> divide(sum, scored.size());
            case HIGHEST -> scored.stream().max(java.util.Comparator.naturalOrder()).orElseThrow().setScale(SCALE, RoundingMode.HALF_UP);
            case SUM -> divide(sum, n);
            case COMPLETED_SCOS -> throw new IllegalStateException();
        });
    }

    private static BigDecimal one() { return BigDecimal.ONE.setScale(SCALE); }

    private static BigDecimal divide(BigDecimal a, int by) { return a.divide(BigDecimal.valueOf(by), SCALE, RoundingMode.HALF_UP); }
}
