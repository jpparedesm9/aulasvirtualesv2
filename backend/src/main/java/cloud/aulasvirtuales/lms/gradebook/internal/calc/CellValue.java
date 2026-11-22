package cloud.aulasvirtuales.lms.gradebook.internal.calc;

import java.math.BigDecimal;

/**
 * Class: CellValue
 *
 * Grade of a person on a gradable item (spec front E §4 and §5). {@code GRADED} and {@code MISSED} count (the latter is worth 0);
 * {@code PENDING} and {@code EXEMPT} do not count. {@code max} is the item's maximum (> 0); {@code points} is only read in {@code GRADED} and
 * is never negative (it may exceed the maximum: extra points).
 */
public record CellValue(State state, BigDecimal points, BigDecimal max) {
    public enum State { PENDING, GRADED, MISSED, EXEMPT }

    public CellValue {
        if (state == null) throw new IllegalArgumentException("state is required");
        if (max == null || max.signum() <= 0) throw new IllegalArgumentException("max must be > 0");
        if (state == State.GRADED && points == null) throw new IllegalArgumentException("a graded cell needs points");
        if (points != null && points.signum() < 0) throw new IllegalArgumentException("points must be >= 0");
    }

    public static CellValue pending(BigDecimal max) { return new CellValue(State.PENDING, null, max); }
    public static CellValue graded(BigDecimal points, BigDecimal max) { return new CellValue(State.GRADED, points, max); }
    public static CellValue missed(BigDecimal max) { return new CellValue(State.MISSED, null, max); }
    public static CellValue exempt(BigDecimal max) { return new CellValue(State.EXEMPT, null, max); }

    /** Whether the cell enters the numerator and the denominator. */
    boolean counts() { return state == State.GRADED || state == State.MISSED; }

    /** Points it contributes when it counts: the graded amount, or 0 if it closed with no submission. */
    BigDecimal countedPoints() { return state == State.GRADED ? points : BigDecimal.ZERO; }
}
