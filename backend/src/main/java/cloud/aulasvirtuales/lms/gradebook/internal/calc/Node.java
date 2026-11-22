package cloud.aulasvirtuales.lms.gradebook.internal.calc;

import java.math.BigDecimal;
import java.util.List;

/**
 * Class: Node
 *
 * Nodo del árbol de cálculo: una categoría (con método y hijos) o un ítem puntuable (con su celda). {@code weight} es el porcentaje
 * (0.00–100.00) cuando el padre es {@code PERCENT}; es {@code null} bajo {@code SUM} y en la raíz. Los ítems cualitativos no entran
 * en el árbol.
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
