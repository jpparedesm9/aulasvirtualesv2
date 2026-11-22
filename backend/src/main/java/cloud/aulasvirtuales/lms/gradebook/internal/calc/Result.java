package cloud.aulasvirtuales.lms.gradebook.internal.calc;

import java.math.BigDecimal;
import java.util.Map;

/**
 * Class: Result
 *
 * Per-node calculation result. Values keep full precision: rounding to 2 decimals is only done when displaying.
 *
 * Parameters:
 *
 *    nodes  - Result of each node by its {@code id}.
 *    rootId - {@code id} of the root.
 */
public record Result(Map<String, NodeResult> nodes, String rootId) {
    public Result {
        nodes = Map.copyOf(nodes);
    }

    public NodeResult root() { return nodes.get(rootId); }

    public NodeResult of(String id) { return nodes.get(id); }

    /**
     * Class: NodeResult
     *
     * Result of a node of the tree.
     *
     * Parameters:
     *
     *    ratio           - Grade in 0..1 (may exceed 1 if there are points above the maximum); {@code null} if nothing counts.
     *    definitive      - Nothing is left pending in the subtree that could change the grade.
     *    pending         - Pending cells in the subtree that can still change the grade.
     *    effectiveWeight - Actual weight, as a percentage, that the node has in its parent after redistributing what does not count; 0 if
     *                      it does not count. Under {@code PERCENT} it is the readjusted percentage; under {@code SUM}, the share of the maximum
     *                      points that count; the root is 100 if it has a grade and 0 if not.
     */
    public record NodeResult(BigDecimal ratio, boolean definitive, int pending, BigDecimal effectiveWeight) {
        NodeResult withEffectiveWeight(BigDecimal w) { return new NodeResult(ratio, definitive, pending, w); }
    }
}
