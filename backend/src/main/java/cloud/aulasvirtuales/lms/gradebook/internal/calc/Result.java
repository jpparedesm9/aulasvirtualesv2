package cloud.aulasvirtuales.lms.gradebook.internal.calc;

import java.math.BigDecimal;
import java.util.Map;

/**
 * Resultado del cálculo por nodo. Los valores conservan toda la precisión: el redondeo a 2 decimales solo se hace al mostrar.
 *
 * @param nodes resultado de cada nodo por su {@code id}
 * @param rootId {@code id} de la raíz
 */
public record Result(Map<String, NodeResult> nodes, String rootId) {
    public Result {
        nodes = Map.copyOf(nodes);
    }

    public NodeResult root() { return nodes.get(rootId); }

    public NodeResult of(String id) { return nodes.get(id); }

    /**
     * @param ratio nota en 0..1 (puede pasar de 1 si hay puntos por encima del máximo); {@code null} si nada cuenta
     * @param definitive no queda nada pendiente en el subárbol que pueda cambiar la nota
     * @param pending celdas pendientes en el subárbol que todavía pueden cambiar la nota
     * @param effectiveWeight peso real, en porcentaje, que tiene el nodo en su padre tras repartir lo que no cuenta; 0 si no cuenta.
     *     Bajo {@code PERCENT} es el porcentaje reajustado; bajo {@code SUM}, la parte de los puntos máximos que cuentan; la raíz
     *     vale 100 si tiene nota y 0 si no
     */
    public record NodeResult(BigDecimal ratio, boolean definitive, int pending, BigDecimal effectiveWeight) {
        NodeResult withEffectiveWeight(BigDecimal w) { return new NodeResult(ratio, definitive, pending, w); }
    }
}
