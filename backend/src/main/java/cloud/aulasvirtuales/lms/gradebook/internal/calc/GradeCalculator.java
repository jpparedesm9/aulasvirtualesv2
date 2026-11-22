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
 * Pure calculation function of the gradebook (spec front E §5), with no Spring or database.
 *
 * About:
 *
 *    - Graded cells and cells closed without submission (worth 0) count; pending and exempted ones do not.
 *    - {@code SUM}: sum of points / sum of maximums of the cells that count (items only).
 *    - {@code PERCENT}: weighted average of the children with a grade; the percentages of those with nothing that counts are shared among
 *      the others. A child with weight 0 does not count and does not block the grade from being definitive either.
 *    - Definitive = no pending cells among what counts.
 *
 * No intermediate rounding: divisions use {@link MathContext#DECIMAL128}.
 */
public final class GradeCalculator {
    private static final MathContext MC = MathContext.DECIMAL128;
    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

    private GradeCalculator() {}

    /**
     * Function: compute
     *
     * Computes the whole tree.
     *
     * Parameters:
     *
     *    root - Root of the gradebook; it must be a category (a lone item is not a gradebook).
     *
     * Returns:
     *
     *    The result of each node, including its effective weight.
     *
     * Throws:
     *
     *    IllegalArgumentException if the root is an item, there are repeated ids, a child of {@code SUM} is not an item or carries a weight,
     *    or a child of {@code PERCENT} carries no weight.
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
            // an item's weight under a sum is its maximum: a percentage here would be an error by whoever builds the tree, not something to ignore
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
            if (child.weight().signum() == 0) continue; // no percentage: it neither counts nor blocks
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
