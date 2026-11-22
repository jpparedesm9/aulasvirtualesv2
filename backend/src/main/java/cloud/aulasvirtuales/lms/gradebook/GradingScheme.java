package cloud.aulasvirtuales.lms.gradebook;

import java.math.BigDecimal;
import java.util.List;

/**
 * Class: GradingScheme
 *
 * Esquema de calificación de la institución (spec frente E §4): escala de presentación (10 o 100), nota mínima para aprobar, si cada
 * curso puede cambiarlos y las equivalencias cualitativas. Las bandas son rangos cerrados de dos decimales, sin huecos ni solapes, que
 * cubren la escala completa cuando hay alguna (la siguiente empieza una centésima después de que acaba la anterior).
 */
public record GradingScheme(int scale, BigDecimal passing, boolean courseMayOverride, List<Band> bands) {

    public record Band(BigDecimal from, BigDecimal to, String label) { }

    public static final GradingScheme DEFAULT = new GradingScheme(10, defaultPassing(10), true, List.of());

    /**
     * Function: defaultPassing
     *
     * Nota mínima por defecto de una escala: {@code 7.00} sobre 10, {@code 70.00} sobre 100.
     */
    public static BigDecimal defaultPassing(int scale) {
        return new BigDecimal(scale == 100 ? "70.00" : "7.00");
    }
}
