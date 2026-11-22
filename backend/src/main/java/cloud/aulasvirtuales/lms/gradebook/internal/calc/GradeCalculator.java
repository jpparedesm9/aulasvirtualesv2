package cloud.aulasvirtuales.lms.gradebook.internal.calc;

import cloud.aulasvirtuales.lms.gradebook.internal.calc.Node.Method;
import cloud.aulasvirtuales.lms.gradebook.internal.calc.Result.NodeResult;
import java.math.BigDecimal;
import java.math.MathContext;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Class: GradeCalculator
 *
 * Función pura de cálculo del libro de notas (spec frente E §5), sin Spring ni base de datos.
 *
 * About:
 *
 *    - Cuentan las celdas calificadas y las cerradas sin entrega (valen 0); no cuentan las pendientes ni las exoneradas.
 *    - {@code SUM}: suma de puntos / suma de máximos de las celdas que cuentan (solo ítems).
 *    - {@code PERCENT}: media ponderada de los hijos con nota; los porcentajes de los que no tienen nada que cuente se reparten entre
 *      los demás. Un hijo con peso 0 no cuenta y tampoco bloquea que la nota sea definitiva.
 *    - Definitiva = sin celdas pendientes en lo que cuenta.
 *
 * Sin redondeo intermedio: las divisiones usan {@link MathContext#DECIMAL128}.
 */
public final class GradeCalculator {
    private static final MathContext MC = MathContext.DECIMAL128;
    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

    private GradeCalculator() {}

    /**
     * Function: compute
     *
     * Calcula el árbol completo.
     *
     * Parameters:
     *
     *    root - Raíz del libro; debe ser una categoría (un ítem suelto no es un libro).
     *
     * Returns:
     *
     *    El resultado de cada nodo, incluido su peso efectivo.
     *
     * Throws:
     *
     *    IllegalArgumentException si la raíz es un ítem, hay ids repetidos, un hijo de {@code SUM} no es ítem o lleva peso, o un hijo de
     *    {@code PERCENT} no lleva peso.
     */
    public static Result compute(Node root) {
        if (root.isItem()) throw new IllegalArgumentException("the root must be a category: " + root.id());
        Map<String, NodeResult> out = new LinkedHashMap<>();
        NodeResult r = eval(root, out);
        out.put(root.id(), r.withEffectiveWeight(r.ratio() == null ? BigDecimal.ZERO : HUNDRED));
        return new Result(out, root.id());
    }

    private static NodeResult eval(Node n, Map<String, NodeResult> out) {
        NodeResult r = n.isItem() ? evalItem(n) : n.method() == Method.SUM ? evalSum(n, out) : evalPercent(n, out);
        if (out.put(n.id(), r) != null) throw new IllegalArgumentException("duplicate node id: " + n.id());
        return r;
    }

    private static NodeResult evalItem(Node n) {
        CellValue c = n.cell();
        BigDecimal ratio = c.counts() ? c.countedPoints().divide(c.max(), MC) : null;
        int pending = c.state() == CellValue.State.PENDING ? 1 : 0;
        return new NodeResult(ratio, pending == 0, pending, BigDecimal.ZERO);
    }

    private static NodeResult evalSum(Node n, Map<String, NodeResult> out) {
        BigDecimal points = BigDecimal.ZERO;
        BigDecimal max = BigDecimal.ZERO;
        int pending = 0;
        for (Node child : n.children()) {
            if (!child.isItem()) throw new IllegalArgumentException("a SUM category only contains items: " + child.id());
            // el peso de un ítem bajo una suma es su máximo: un porcentaje aquí sería un error de quien arma el árbol, no algo que ignorar
            if (child.weight() != null) throw new IllegalArgumentException("a child of a SUM category has no weight: " + child.id());
            NodeResult cr = eval(child, out);
            pending += cr.pending();
            if (child.cell().counts()) {
                points = points.add(child.cell().countedPoints());
                max = max.add(child.cell().max());
            }
        }
        for (Node child : n.children()) {
            BigDecimal w = child.cell().counts() ? child.cell().max().multiply(HUNDRED).divide(max, MC) : BigDecimal.ZERO;
            out.put(child.id(), out.get(child.id()).withEffectiveWeight(w));
        }
        BigDecimal ratio = max.signum() == 0 ? null : points.divide(max, MC);
        return new NodeResult(ratio, pending == 0, pending, BigDecimal.ZERO);
    }

    private static NodeResult evalPercent(Node n, Map<String, NodeResult> out) {
        BigDecimal weighted = BigDecimal.ZERO;
        BigDecimal weights = BigDecimal.ZERO;
        int pending = 0;
        for (Node child : n.children()) {
            if (child.weight() == null) throw new IllegalArgumentException("a child of a PERCENT category needs a weight: " + child.id());
            NodeResult cr = eval(child, out);
            if (child.weight().signum() == 0) continue; // sin porcentaje: no cuenta ni bloquea
            pending += cr.pending();
            if (cr.ratio() != null) {
                weighted = weighted.add(cr.ratio().multiply(child.weight()));
                weights = weights.add(child.weight());
            }
        }
        for (Node child : n.children()) {
            NodeResult cr = out.get(child.id());
            boolean counted = cr.ratio() != null && child.weight().signum() > 0;
            BigDecimal w = counted ? child.weight().multiply(HUNDRED).divide(weights, MC) : BigDecimal.ZERO;
            out.put(child.id(), cr.withEffectiveWeight(w));
        }
        BigDecimal ratio = weights.signum() == 0 ? null : weighted.divide(weights, MC);
        return new NodeResult(ratio, pending == 0, pending, BigDecimal.ZERO);
    }
}
