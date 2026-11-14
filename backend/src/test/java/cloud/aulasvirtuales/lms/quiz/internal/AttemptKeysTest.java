package cloud.aulasvirtuales.lms.quiz.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.quiz.internal.AttemptStore.OptionOrder;
import cloud.aulasvirtuales.lms.quiz.internal.grading.QuestionData;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

/** El orden que se muestra en «Ordenar»: con 3 o más elementos nunca el correcto; con 2, al azar (no siempre el inverso). */
class AttemptKeysTest {

    private static QuestionData.Ordering ordering(String... ids) {
        return new QuestionData.Ordering(IntStream.range(0, ids.length).mapToObj(i -> new QuestionData.Ordering.OrderItem(ids[i], "t" + i)).toList());
    }

    private static List<String> shown(QuestionData data, Random random) {
        OptionOrder order = AttemptKeys.build(data, false, random);
        return order.order().stream().map(OptionOrder.Key::ref).toList();
    }

    @Test
    void twoItemsAreShownInEitherOrder() {
        Random random = new Random(42);
        Set<List<String>> seen = new HashSet<>();
        int correct = 0;
        for (int i = 0; i < 400; i++) {
            List<String> order = shown(ordering("a", "b"), random);
            seen.add(order);
            if (order.equals(List.of("a", "b"))) correct++;
        }
        assertThat(seen).containsExactlyInAnyOrder(List.of("a", "b"), List.of("b", "a"));
        assertThat(correct).isBetween(140, 260);       // cara o cruz: el orden mostrado no delata la respuesta
    }

    @Test
    void threeOrMoreItemsAreNeverShownInTheCorrectOrder() {
        Random random = new Random(7);
        for (int i = 0; i < 400; i++) {
            assertThat(shown(ordering("a", "b", "c"), random)).containsExactlyInAnyOrder("a", "b", "c").isNotEqualTo(List.of("a", "b", "c"));
        }
    }
}
