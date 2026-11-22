package cloud.aulasvirtuales.lms.gradebook.internal.calc;

import java.math.BigDecimal;
import java.util.List;

/**
 * Class: Node
 *
 * Node of the calculation tree: a category (with a method and children) or a gradable item (with its cell). {@code weight} is the
 * percentage (0.00–100.00) when the parent is {@code PERCENT}; it is {@code null} under {@code SUM} and at the root. Qualitative
 * items do not enter the tree.
 */
public record Node(String id, Method method, BigDecimal weight, List<Node> children, CellValue cell) {
    public enum Method { SUM, PERCENT }

    public Node {
        if (id == null || id.isBlank()) throw new IllegalArgumentException("id is required");
        boolean category = method != null;
        if (category == (cell != null)) throw new IllegalArgumentException("a node is a category (method + children) or an item (cell)");
        if (category) {
            children = children == null ? List.of() : List.copyOf(children);
        } else if (children != null && !children.isEmpty()) {
            throw new IllegalArgumentException("an item has no children");
        } else {
            children = List.of();
        }
        if (weight != null && (weight.signum() < 0 || weight.compareTo(BigDecimal.valueOf(100)) > 0)) {
            throw new IllegalArgumentException("weight must be between 0 and 100");
        }
    }

    public static Node category(String id, Method method, BigDecimal weight, Node... children) {
        return new Node(id, method, weight, List.of(children), null);
    }

    public static Node item(String id, BigDecimal weight, CellValue cell) {
        return new Node(id, null, weight, null, cell);
    }

    boolean isItem() { return cell != null; }
}
