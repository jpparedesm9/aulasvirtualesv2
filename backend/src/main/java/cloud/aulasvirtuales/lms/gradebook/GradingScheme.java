package cloud.aulasvirtuales.lms.gradebook;

import java.math.BigDecimal;
import java.util.List;

/**
 * Class: GradingScheme
 *
 * Grading scheme of the institution (spec front E §4): presentation scale (10 or 100), minimum passing grade, whether each course
 * may change them, and the qualitative equivalences. The bands are closed two-decimal ranges, with no gaps or overlaps, that cover
 * the whole scale when there are any (each one starts one hundredth after the previous one ends).
 */
public record GradingScheme(int scale, BigDecimal passing, boolean courseMayOverride, List<Band> bands) {

    public record Band(BigDecimal from, BigDecimal to, String label) { }

    public static final GradingScheme DEFAULT = new GradingScheme(10, defaultPassing(10), true, List.of());

    /**
     * Function: defaultPassing
     *
     * Default minimum passing grade of a scale: {@code 7.00} out of 10, {@code 70.00} out of 100.
     */
    public static BigDecimal defaultPassing(int scale) {
        return new BigDecimal(scale == 100 ? "70.00" : "7.00");
    }
}
