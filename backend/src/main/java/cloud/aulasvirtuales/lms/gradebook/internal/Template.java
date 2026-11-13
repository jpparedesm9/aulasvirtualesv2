package cloud.aulasvirtuales.lms.gradebook.internal;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * Plantilla de estructura de la institución (spec frente E §7): los hijos de la raíz (bloques o categorías) y, dentro de cada uno, categorías.
 * El {@code id} de cada nodo es estable: lo usa el cierre por periodo y se conserva al renombrar o reordenar.
 */
public record Template(boolean editable, List<Node> nodes) {

    public static final Template EMPTY = new Template(true, List.of());

    public record Node(UUID id, String kind, String name, String method, BigDecimal weight, LocalDate startsOn, LocalDate endsOn,
                       List<Node> children) { }
}
