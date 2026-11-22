package cloud.aulasvirtuales.lms.gradebook.internal.calc;

import java.math.BigDecimal;

/**
 * Class: CellValue
 *
 * Nota de una persona en un ítem puntuable (spec frente E §4 y §5). Cuentan {@code GRADED} y {@code MISSED} (esta vale 0);
 * {@code PENDING} y {@code EXEMPT} no cuentan. {@code max} es el máximo del ítem (> 0); {@code points} solo se lee en {@code GRADED} y nunca
 * es negativo (puede pasar del máximo: puntos extra).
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

    /** Si la celda entra en el numerador y el denominador. */
    boolean counts() { return state == State.GRADED || state == State.MISSED; }

    /** Puntos que aporta cuando cuenta: lo calificado, o 0 si se cerró sin entrega. */
    BigDecimal countedPoints() { return state == State.GRADED ? points : BigDecimal.ZERO; }
}
