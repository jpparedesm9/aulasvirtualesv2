package cloud.aulasvirtuales.lms.quiz.internal.grading;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * ¿Encaja una respuesta guardada con su pregunta? Pura: el registro de {@link Response} que corresponde al tipo, solo ids de la propia
 * pregunta y textos acotados. Así lo guardado siempre es algo que la pantalla pudo mandar (la corrección tolera lo demás igual).
 */
public final class ResponseShape {

    /** Texto de una respuesta corta o numérica. */
    public static final int MAX_SHORT_TEXT = 1000;
    /** Texto de un ensayo (el límite de palabras va hasta 10 000). */
    public static final int MAX_ESSAY_TEXT = 100_000;

    private ResponseShape() { }

    /** El motivo si no encaja ({@code invalid} o {@code length}); vacío si encaja. Una respuesta nula (borrada) siempre encaja. */
    public static Optional<String> problem(QuestionType type, QuestionData data, Response response) {
        if (response == null) return Optional.empty();
        boolean ok = switch (type) {
            case SINGLE_CHOICE, MULTI_CHOICE -> response instanceof Response.Chosen c && data instanceof QuestionData.Choice q
                    && c.optionIds() != null && (type == QuestionType.MULTI_CHOICE || c.optionIds().size() <= 1)
                    && ids(q.options().stream().map(QuestionData.Choice.Option::id).toList()).containsAll(c.optionIds());
            case TRUE_FALSE -> response instanceof Response.Bool b && b.value() != null;
            case SHORT_ANSWER, NUMERICAL, ESSAY -> response instanceof Response.Text t && t.value() != null;
            case MATCHING -> response instanceof Response.Matched m && data instanceof QuestionData.Matching q && matched(m, q);
            case ORDERING -> response instanceof Response.Ordered o && data instanceof QuestionData.Ordering q && o.itemIds() != null
                    && new HashSet<>(o.itemIds()).size() == o.itemIds().size()
                    && ids(q.items().stream().map(QuestionData.Ordering.OrderItem::id).toList()).containsAll(o.itemIds());
            case DESCRIPTION -> false;
        };
        if (!ok) return Optional.of("invalid");
        if (response instanceof Response.Text t && t.value().length() > (type == QuestionType.ESSAY ? MAX_ESSAY_TEXT : MAX_SHORT_TEXT)) {
            return Optional.of("length");
        }
        return Optional.empty();
    }

    /** Cada enunciado de la pregunta con una de sus respuestas posibles (las de los pares o un distractor). */
    private static boolean matched(Response.Matched m, QuestionData.Matching q) {
        Map<String, String> given = m.pairIdToAnswer();
        if (given == null) return false;
        Set<String> prompts = ids(q.pairs().stream().map(QuestionData.Matching.Pair::id).toList());
        Set<String> answers = new HashSet<>();
        q.pairs().forEach(p -> answers.add(p.answer()));
        if (q.distractors() != null) answers.addAll(q.distractors());
        return given.entrySet().stream().allMatch(e -> e.getKey() != null && prompts.contains(e.getKey())
                && e.getValue() != null && answers.contains(e.getValue()));
    }

    private static Set<String> ids(List<String> ids) {
        Set<String> out = new HashSet<>();
        ids.stream().filter(Objects::nonNull).forEach(out::add);
        return out;
    }
}
