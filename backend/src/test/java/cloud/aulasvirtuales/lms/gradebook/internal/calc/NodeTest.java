package cloud.aulasvirtuales.lms.gradebook.internal.calc;

import static cloud.aulasvirtuales.lms.gradebook.internal.calc.Node.Method.PERCENT;
import static cloud.aulasvirtuales.lms.gradebook.internal.calc.Node.Method.SUM;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Las reglas de forma de un {@link Node}: categoría (método e hijos) o ítem (celda), nunca las dos; peso de 0 a 100. */
class NodeTest {
    private static final CellValue CELL = CellValue.graded(BigDecimal.ONE, BigDecimal.TEN);

    @Test
    void theIdIsRequired() {
        assertThatThrownBy(() -> Node.item(null, null, CELL)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Node.item(" ", null, CELL)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aNodeIsEitherACategoryOrAnItem() {
        assertThatThrownBy(() -> new Node("x", SUM, null, List.of(), CELL)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Node("x", null, null, null, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Node("x", null, null, List.of(Node.item("y", null, CELL)), CELL)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void theWeightIsBetweenZeroAndHundred() {
        assertThatThrownBy(() -> Node.item("x", new BigDecimal("-0.01"), CELL)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Node.category("x", PERCENT, new BigDecimal("100.01"))).isInstanceOf(IllegalArgumentException.class);
        assertThat(Node.item("x", BigDecimal.ZERO, CELL).weight()).isEqualByComparingTo("0");
        assertThat(Node.category("x", PERCENT, new BigDecimal("100")).weight()).isEqualByComparingTo("100");
    }

    @Test
    void childrenAreCopiedAndAnItemHasNone() {
        List<Node> kids = new ArrayList<>(List.of(Node.item("a", null, CELL)));
        Node c = new Node("c", SUM, null, kids, null);
        kids.add(Node.item("b", null, CELL));
        assertThat(c.children()).extracting(Node::id).containsExactly("a");
        assertThatThrownBy(() -> c.children().add(Node.item("z", null, CELL))).isInstanceOf(UnsupportedOperationException.class);
        assertThat(new Node("c", SUM, null, null, null).children()).isEmpty();
        assertThat(Node.item("i", null, CELL).children()).isEmpty();
        assertThat(Node.item("i", null, CELL).isItem()).isTrue();
        assertThat(c.isItem()).isFalse();
    }
}
