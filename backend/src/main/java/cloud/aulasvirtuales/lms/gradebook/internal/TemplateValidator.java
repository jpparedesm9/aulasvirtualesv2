package cloud.aulasvirtuales.lms.gradebook.internal;

import static cloud.aulasvirtuales.lms.gradebook.internal.ValidationErrors.invalid;

import cloud.aulasvirtuales.lms.gradebook.internal.Template.Node;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Reglas de la plantilla: métodos {@code SUM} (sin categorías hijas) y {@code PERCENT} (con al menos una categoría hija, y los hijos suman
 * exactamente 100.00), como mucho dos niveles bajo la raíz, bloques solo en el primer nivel. Un {@code PERCENT} sin hijos se rechaza
 * ({@code percent_without_children}): cada tarea que cayera en él quedaría al 0 % sin aviso (Ruling 20) y el bloque entero «sin nota».
 * Los nodos sin id (o con uno que no es de la plantilla guardada) reciben uno nuevo.
 */
final class TemplateValidator {
    private static final BigDecimal HUNDRED = new BigDecimal("100.00");
    private static final int MAX_CHILDREN = 20;
    private static final int MAX_NAME = 100;

    private TemplateValidator() { }

    /** Devuelve la plantilla normalizada (ids asignados, nombres recortados, pesos a 2 decimales) o lanza {@code VALIDATION}. */
    static Template validate(boolean editable, List<Node> nodes, Set<UUID> knownIds) {
        List<Node> top = nodes == null ? List.of() : nodes;
        Set<UUID> used = new HashSet<>();
        List<Node> out = level(top, "nodes", 1, knownIds, used);
        checkSum(out, "nodes");
        checkNoOverlap(out);
        return new Template(editable, out);
    }

    private static List<Node> level(List<Node> nodes, String path, int depth, Set<UUID> known, Set<UUID> used) {
        if (nodes.size() > MAX_CHILDREN) throw invalid(path, "too_many");
        List<Node> out = new ArrayList<>();
        for (int i = 0; i < nodes.size(); i++) {
            Node n = nodes.get(i);
            String at = path + "[" + i + "]";
            if (n == null) throw invalid(at, "required");
            String kind = n.kind() == null ? "" : n.kind();
            if (!kind.equals("CATEGORY") && !(depth == 1 && kind.equals("BLOCK"))) throw invalid(at + ".kind", "invalid");
            String name = n.name() == null ? "" : n.name().strip();
            if (name.isEmpty() || name.length() > MAX_NAME) throw invalid(at + ".name", "invalid");
            String method = n.method() == null ? "" : n.method();
            if (!method.equals("SUM") && !method.equals("PERCENT")) throw invalid(at + ".method", "invalid");
            if (n.weight() == null) throw invalid(at + ".weight", "required");
            if (n.weight().signum() < 0 || n.weight().compareTo(HUNDRED) > 0 || n.weight().stripTrailingZeros().scale() > 2) {
                throw invalid(at + ".weight", "invalid");
            }
            if (n.startsOn() != null && n.endsOn() != null && n.endsOn().isBefore(n.startsOn())) throw invalid(at + ".endsOn", "before_start");
            List<Node> kids = n.children() == null ? List.of() : n.children();
            if (!kids.isEmpty()) {
                if (depth >= 2) throw invalid(at + ".children", "too_deep");
                if (method.equals("SUM")) throw invalid(at + ".children", "sum_has_categories");
            } else if (method.equals("PERCENT")) {
                throw invalid(at + ".children", "percent_without_children");
            }
            List<Node> normalizedKids = level(kids, at + ".children", depth + 1, known, used);
            if (!normalizedKids.isEmpty()) checkSum(normalizedKids, at + ".children");
            out.add(new Node(idFor(n.id(), known, used), kind, name, method, n.weight().setScale(2), n.startsOn(), n.endsOn(), normalizedKids));
        }
        return out;
    }

    /** Los bloques hermanos no se solapan en fechas (cada tarea cae en un solo bloque); solo cuentan los que tienen ambas fechas. */
    private static void checkNoOverlap(List<Node> top) {
        for (int i = 0; i < top.size(); i++) {
            Node a = top.get(i);
            if (!"BLOCK".equals(a.kind()) || a.startsOn() == null || a.endsOn() == null) continue;
            for (int j = i + 1; j < top.size(); j++) {
                Node b = top.get(j);
                if (!"BLOCK".equals(b.kind()) || b.startsOn() == null || b.endsOn() == null) continue;
                if (!a.startsOn().isAfter(b.endsOn()) && !b.startsOn().isAfter(a.endsOn())) throw invalid("nodes[" + j + "].startsOn", "overlaps_block");
            }
        }
    }

    private static void checkSum(List<Node> siblings, String path) {
        if (siblings.isEmpty()) return;
        BigDecimal sum = siblings.stream().map(Node::weight).reduce(BigDecimal.ZERO, BigDecimal::add);
        if (sum.compareTo(HUNDRED) != 0) throw invalid(path, "weights_must_sum_100", Map.of("sum", sum));
    }

    private static UUID idFor(UUID given, Set<UUID> known, Set<UUID> used) {
        UUID id = given != null && known.contains(given) && !used.contains(given) ? given : UUID.randomUUID();
        used.add(id);
        return id;
    }
}
