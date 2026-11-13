package cloud.aulasvirtuales.lms.quiz.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.security.SecureRandom;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

/** El azar de las casillas: una pregunta por casilla, sin repetir, prefiriendo las que la persona vio menos. */
class QuestionPickerTest {

    private final QuestionPicker picker = new QuestionPicker(new SecureRandom());

    private static List<UUID> ids(int n) { return IntStream.range(0, n).mapToObj(i -> UUID.randomUUID()).toList(); }

    @Test
    void neverRepeatsWithinTheAttempt() {
        UUID unit = UUID.randomUUID();
        List<UUID> pool = ids(4);
        for (int i = 0; i < 100; i++) {
            List<UUID> picked = picker.pick(List.of(unit, unit, unit, unit), Map.of(unit, pool), Set.of(), Map.of());
            assertThat(picked).hasSize(4).doesNotHaveDuplicates().containsExactlyInAnyOrderElementsOf(pool);
        }
    }

    @Test
    void skipsTheQuestionsAlreadyInTheAttempt() {
        UUID unit = UUID.randomUUID();
        List<UUID> pool = ids(3);
        for (int i = 0; i < 50; i++) {
            List<UUID> picked = picker.pick(List.of(unit, unit), Map.of(unit, pool), Set.of(pool.get(0)), Map.of());
            assertThat(picked).containsExactlyInAnyOrder(pool.get(1), pool.get(2));
        }
    }

    @Test
    void prefersTheLeastSeen() {
        UUID unit = UUID.randomUUID();
        List<UUID> pool = ids(4);
        Map<UUID, Integer> seen = Map.of(pool.get(0), 2, pool.get(1), 2, pool.get(3), 1);   // pool[2] nunca la vio
        for (int i = 0; i < 50; i++) {
            assertThat(picker.pick(List.of(unit), Map.of(unit, pool), Set.of(), seen)).containsExactly(pool.get(2));
            assertThat(picker.pick(List.of(unit, unit), Map.of(unit, pool), Set.of(), seen)).containsExactly(pool.get(2), pool.get(3));
        }
        // entre las igual de vistas, cualquiera puede salir
        Set<UUID> seenFirst = new HashSet<>();
        Random seeded = new Random(7);
        QuestionPicker repeatable = new QuestionPicker(seeded);
        for (int i = 0; i < 200; i++) {
            seenFirst.add(repeatable.pick(List.of(unit, unit, unit), Map.of(unit, pool), Set.of(), seen).get(2));
        }
        assertThat(seenFirst).containsExactlyInAnyOrder(pool.get(0), pool.get(1));
    }

    @Test
    void eachSlotDrawsFromItsOwnCategory() {
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        List<UUID> poolA = ids(2);
        List<UUID> poolB = ids(1);
        List<UUID> picked = picker.pick(List.of(a, b, a), Map.of(a, poolA, b, poolB), Set.of(), Map.of());
        assertThat(picked.get(1)).isEqualTo(poolB.getFirst());
        assertThat(List.of(picked.get(0), picked.get(2))).containsExactlyInAnyOrderElementsOf(poolA);
    }

    @Test
    void tooFewCandidatesIsRefused() {
        UUID unit = UUID.randomUUID();
        UUID empty = UUID.randomUUID();
        assertThatThrownBy(() -> picker.pick(List.of(unit, unit, unit), Map.of(unit, ids(2)), Set.of(), Map.of()))
                .isInstanceOfSatisfying(DomainException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.QUIZ_NOT_ENOUGH_QUESTIONS));
        assertThatThrownBy(() -> picker.pick(List.of(empty), Map.of(), Set.of(), Map.of()))
                .isInstanceOfSatisfying(DomainException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.QUIZ_NOT_ENOUGH_QUESTIONS));
        List<UUID> pool = ids(2);
        assertThatThrownBy(() -> picker.pick(List.of(unit, unit), Map.of(unit, pool), Set.of(pool.get(1)), Map.of()))
                .isInstanceOfSatisfying(DomainException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.QUIZ_NOT_ENOUGH_QUESTIONS));
    }

    @Test
    void noRandomSlotsPicksNothing() {
        assertThat(picker.pick(List.of(), Map.of(), Set.of(), Map.of())).isEmpty();
    }
}
