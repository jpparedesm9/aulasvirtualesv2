package cloud.aulasvirtuales.lms.gradebook.internal.calc;

import static cloud.aulasvirtuales.lms.gradebook.internal.calc.Node.Method.PERCENT;
import static cloud.aulasvirtuales.lms.gradebook.internal.calc.Node.Method.SUM;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import cloud.aulasvirtuales.lms.gradebook.internal.calc.Result.NodeResult;
import java.math.BigDecimal;
import org.junit.jupiter.api.Test;

/**
 * Casos de referencia de Moodle 5.0.11 (verificados en instancia real) que caen dentro de nuestras reglas: «Natural» con «solo
 * calificadas» (suma de puntos; vacío = no cuenta) y «Media ponderada» (porcentajes). Fuentes:
 * memory/knowledge/moodle/moodle-profundo-calificaciones-casos-dorados.md y moodle-validacion-calificaciones-casos-dorados.md.
 * Un resultado que es un decimal finito (66,25 %, 78 %, los pesos 12,5/25/62,5) se compara exacto: el cálculo no redondea y
 * {@code DECIMAL128} lo da tal cual. Solo los periódicos (38/60 = 0,6333…) usan la tolerancia 1e-5 de Moodle
 * ({@code grade_floats_different}): Moodle los guarda en coma flotante y su caso dorado solo trae 6 decimales. Un «vacío» de Moodle es
 * una celda PENDING; el «vacío cuenta 0» (onlyGraded=0) es una celda MISSED.
 *
 * <p>Adoptados: GC-03, GC-06, GC-08, GC-18, GC-19a, GC-19b (adaptado), GC-26b.
 *
 * <p>Descartados, con su motivo:
 * <ul>
 *   <li>GC-01, GC-02a, GC-02b, GC-26a: método «Media» simple; no existe (los porcentajes se declaran y suman 100; un tercio por hijo
 *       no suma 100.00 exacto).</li>
 *   <li>GC-04, GC-24: escalas (valor de escala o escala sumando como puntos); no hay escalas en el cálculo.</li>
 *   <li>GC-05: mínimo y máximo propios de la categoría (rango de la categoría); la raíz y las categorías devuelven una razón 0..1.</li>
 *   <li>GC-07: todos los coeficientes en 0 se debe a que Moodle no valida que sumen algo; para nosotros los porcentajes suman
 *       exactamente 100.00 y el caso no se puede guardar (la defensa con pesos 0 se cubre en GradeCalculatorTest).</li>
 *   <li>GC-09a, GC-09b, GC-10a, GC-10b, GC-11, GC-23a, GC-23b: crédito extra; no existe.</li>
 *   <li>GC-12a-d, GC-13a-c: mediana, mínima, máxima y moda; no existen.</li>
 *   <li>GC-14a-c, GC-15a-b, GC-16a-b, GC-17, GC-17b, GC-20a-b: descartar la nota más baja o conservar las más altas; no existe.</li>
 *   <li>GC-21a, GC-21b: pesos manuales dentro de «Natural» (overrides y normalización silenciosa); en «Suma de puntos» el peso es
 *       siempre el máximo del ítem, y los porcentajes no se normalizan, se validan.</li>
 *   <li>GC-22, GC-25: categoría anidada dentro de «Natural»; una categoría con «Suma de puntos» contiene solo ítems.</li>
 *   <li>GC-27: media ponderada con coeficientes 2 y 1 sobre una categoría «Media»; 2/3 y 1/3 no son porcentajes exactos y la
 *       categoría interior es una media simple (no existe).</li>
 *   <li>V-01a-d, V-02a-b, V-03 a V-07: modos de ítems ocultos (showtotalsifcontainhidden); la nota del estudiante se calcula con
 *       los ítems publicados como entrada, el filtrado no es parte de la función.</li>
 *   <li>R-01 a R-08 (raw a final), F-01 a F-10 (fórmulas), D-01 a D-09 (presentación), U-01 a U-14 (API de publicación), G-01 a G-09
 *       (recálculo): no son agregación.</li>
 * </ul>
 */
class MoodleReferenceCasesTest {
    private static final BigDecimal TOLERANCE = new BigDecimal("0.00001");

    private static BigDecimal n(String v) { return new BigDecimal(v); }

    private static Node graded(String id, String points, String max) { return Node.item(id, null, CellValue.graded(n(points), n(max))); }
    private static Node graded(String id, String weight, String points, String max) { return Node.item(id, n(weight), CellValue.graded(n(points), n(max))); }
    private static Node pending(String id, String max) { return Node.item(id, null, CellValue.pending(n(max))); }
    private static Node missed(String id, String max) { return Node.item(id, null, CellValue.missed(n(max))); }
    private static Node exempt(String id, String max) { return Node.item(id, null, CellValue.exempt(n(max))); }

    /** Periódico: con la tolerancia de Moodle. */
    private static void assertPoints(NodeResult root, String expectedPoints, String maxOfCounted) {
        assertThat(root.ratio().multiply(n(maxOfCounted))).isCloseTo(n(expectedPoints), within(TOLERANCE));
    }

    /** Decimal finito: exacto. */
    private static void assertExactPoints(NodeResult root, String expectedPoints, String maxOfCounted) {
        assertThat(root.ratio().multiply(n(maxOfCounted))).isEqualByComparingTo(expectedPoints);
    }

    /** GC-03: todo vacío da nota «null», no 0. */
    @Test
    void GC_03_allEmptyGivesNoGrade() {
        assertThat(GradeCalculator.compute(Node.category("c", SUM, null, pending("A", "10"), pending("B", "20"), pending("C", "50"))).root().ratio())
                .isNull();
        assertThat(GradeCalculator.compute(Node.category("c", PERCENT, null, Node.item("A", n("50"), CellValue.pending(n("10"))),
                Node.item("B", n("50"), CellValue.pending(n("10"))))).root().ratio()).isNull();
    }

    /** GC-06: media ponderada A 8/10 coef 3, B 15/20 coef 2, C 6/10 coef 0 -> 78; pesos .6, .4 y 0 (coef 0 no cuenta). */
    @Test
    void GC_06_weightedMeanIgnoresZeroWeight() {
        Result r = GradeCalculator.compute(Node.category("c", PERCENT, null,
                graded("A", "60", "8", "10"), graded("B", "40", "15", "20"), graded("C", "0", "6", "10")));

        assertThat(r.root().ratio()).isEqualByComparingTo("0.78");
        assertThat(r.of("A").effectiveWeight()).isEqualByComparingTo("60");
        assertThat(r.of("B").effectiveWeight()).isEqualByComparingTo("40");
        assertThat(r.of("C").effectiveWeight()).isEqualByComparingTo("0");
    }

    /** GC-08 y GC-18: A 8/10, B 15/20, C 30/50 -> 53/80 = 66.25 %; pesos por máximo 10/80, 20/80, 50/80. */
    @Test
    void GC_18_naturalSumIsPointsOverMaximums() {
        Result r = GradeCalculator.compute(Node.category("c", SUM, null, graded("A", "8", "10"), graded("B", "15", "20"), graded("C", "30", "50")));

        assertThat(r.root().ratio()).isEqualByComparingTo("0.6625");
        assertExactPoints(r.root(), "53", "80");
        assertThat(r.of("A").effectiveWeight()).isEqualByComparingTo("12.5");
        assertThat(r.of("B").effectiveWeight()).isEqualByComparingTo("25");
        assertThat(r.of("C").effectiveWeight()).isEqualByComparingTo("62.5");
        assertThat(r.root().definitive()).isTrue();
    }

    /** GC-19a: B vacío con «solo calificadas»: no cuenta ni su máximo -> 38/60 = 63.333 %. */
    @Test
    void GC_19a_emptyItemDoesNotCountNorItsMaximum() {
        Result r = GradeCalculator.compute(Node.category("c", SUM, null, graded("A", "8", "10"), pending("B", "20"), graded("C", "30", "50")));

        assertThat(r.root().ratio()).isCloseTo(n("0.633333"), within(TOLERANCE));
        assertPoints(r.root(), "38", "60");
        assertThat(r.root().definitive()).isFalse();
    }

    /** GC-19b (adaptado): en Moodle «vacío cuenta 0» (onlyGraded=0); aquí es la celda cerrada sin entrega -> 38/80 = 47.5 %. */
    @Test
    void GC_19b_missedItemCountsZeroOverItsMaximum() {
        Result r = GradeCalculator.compute(Node.category("c", SUM, null, graded("A", "8", "10"), missed("B", "20"), graded("C", "30", "50")));

        assertThat(r.root().ratio()).isEqualByComparingTo("0.475");
        assertExactPoints(r.root(), "38", "80");
        assertThat(r.root().definitive()).isTrue();
    }

    /** GC-26b: B excluida (exonerada) no cuenta ni su máximo -> 38/60. */
    @Test
    void GC_26b_exemptItemLeavesNumeratorAndDenominator() {
        Result r = GradeCalculator.compute(Node.category("c", SUM, null, graded("A", "8", "10"), exempt("B", "20"), graded("C", "30", "50")));

        assertThat(r.root().ratio()).isCloseTo(n("0.633333"), within(TOLERANCE));
        assertPoints(r.root(), "38", "60");
        assertThat(r.root().definitive()).isTrue();
    }
}
