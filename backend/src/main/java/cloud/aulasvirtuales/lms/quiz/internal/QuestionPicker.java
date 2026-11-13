package cloud.aulasvirtuales.lms.quiz.internal;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;

/**
 * El azar de las casillas (spec §7), puro: una pregunta por casilla, sin repetir dentro del intento, y entre las candidatas que la
 * persona vio menos veces elige al azar (el {@link Random} lo da quien llama: {@code SecureRandom} en el servicio).
 */
final class QuestionPicker {

    private final Random random;

    QuestionPicker(Random random) { this.random = random; }

    /**
     * @param slotCategories la categoría de cada casilla al azar, en su orden
     * @param candidates     las candidatas de cada categoría (no archivadas: {@link QuizStore#RANDOM_CANDIDATE})
     * @param alreadyChosen  las preguntas que ya están en el intento (las fijas)
     * @param seen           cuántas veces vio cada pregunta esta persona en intentos anteriores (ausente = 0)
     * @return la pregunta de cada casilla, en el mismo orden; 409 {@code QUIZ_NOT_ENOUGH_QUESTIONS} si a alguna no le queda candidata
     */
    List<UUID> pick(List<UUID> slotCategories, Map<UUID, List<UUID>> candidates, Set<UUID> alreadyChosen, Map<UUID, Integer> seen) {
        Set<UUID> chosen = new HashSet<>(alreadyChosen);
        List<UUID> out = new ArrayList<>(slotCategories.size());
        for (UUID category : slotCategories) {
            List<UUID> least = new ArrayList<>();
            int min = Integer.MAX_VALUE;
            for (UUID q : candidates.getOrDefault(category, List.of())) {
                if (chosen.contains(q)) continue;
                int times = seen.getOrDefault(q, 0);
                if (times < min) {
                    min = times;
                    least.clear();
                }
                if (times == min) least.add(q);
            }
            if (least.isEmpty()) throw new DomainException(ErrorCode.QUIZ_NOT_ENOUGH_QUESTIONS);
            UUID pick = least.get(random.nextInt(least.size()));
            chosen.add(pick);
            out.add(pick);
        }
        return out;
    }
}
