package cloud.aulasvirtuales.lms.quiz.internal.grading;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Lo que la revisión puede mostrar de una pregunta, puro: la respuesta correcta (con la forma de una {@link Response}) y la
 * retroalimentación propia de lo que respondió la persona. Solo se calcula cuando las opciones de revisión lo dejan ver.
 */
public final class Solutions {

    private Solutions() { }

    /** La respuesta que vale todo (o la que más vale); nula en ensayo y texto informativo. */
    public static Response rightAnswer(QuestionType type, QuestionData data) {
        return switch (data) {
            case QuestionData.Choice c when type == QuestionType.SINGLE_CHOICE -> c.options().stream()
                    .filter(o -> positive(o.fraction())).max(Comparator.comparing(QuestionData.Choice.Option::fraction))
                    .map(o -> (Response) new Response.Chosen(Set.of(o.id()))).orElse(null);
            case QuestionData.Choice c -> new Response.Chosen(c.options().stream().filter(o -> positive(o.fraction()))
                    .map(QuestionData.Choice.Option::id).collect(LinkedHashSet::new, Set::add, Set::addAll));
            case QuestionData.TrueFalse tf -> new Response.Bool(tf.correct());
            case QuestionData.ShortAnswer s -> s.answers().stream().filter(a -> positive(a.fraction()))
                    .max(Comparator.comparing(QuestionData.ShortAnswer.Accepted::fraction))
                    .map(a -> (Response) new Response.Text(a.text())).orElse(null);
            case QuestionData.Numerical n -> n.answers().stream().filter(a -> positive(a.fraction()))
                    .max(Comparator.comparing(QuestionData.Numerical.NumAnswer::fraction))
                    .map(a -> (Response) new Response.Text(a.value().toPlainString())).orElse(null);
            case QuestionData.Matching m -> {
                Map<String, String> pairs = new LinkedHashMap<>();
                m.pairs().forEach(p -> pairs.put(p.id(), p.answer()));
                yield new Response.Matched(pairs);
            }
            case QuestionData.Ordering o -> new Response.Ordered(o.items().stream().map(QuestionData.Ordering.OrderItem::id).toList());
            case QuestionData.Essay e -> null;
            case QuestionData.Description d -> null;
        };
    }

    /**
     * La retroalimentación de lo que respondió: la de cada opción elegida, la del lado elegido en verdadero o falso, o la de la primera
     * respuesta aceptada que coincide (la misma que corrige). Nula si no hay ninguna.
     */
    public static String feedback(QuestionData data, Response response) {
        List<String> parts = new ArrayList<>();
        switch (data) {
            case QuestionData.Choice c -> {
                Set<String> ids = response instanceof Response.Chosen ch && ch.optionIds() != null ? ch.optionIds() : Set.of();
                c.options().stream().filter(o -> ids.contains(o.id())).forEach(o -> parts.add(o.feedbackMd()));
            }
            case QuestionData.TrueFalse tf -> {
                if (response instanceof Response.Bool b && b.value() != null) parts.add(b.value() ? tf.feedbackTrueMd() : tf.feedbackFalseMd());
            }
            case QuestionData.ShortAnswer s -> {
                String value = text(response);
                if (!value.isBlank()) {
                    s.answers().stream().filter(a -> TextMatch.matches(a.text(), value, s.caseSensitive(), s.ignoreAccents())).findFirst()
                            .ifPresent(a -> parts.add(a.feedbackMd()));
                }
            }
            case QuestionData.Numerical n -> {
                Optional<BigDecimal> parsed = NumberParse.parse(text(response));
                parsed.flatMap(v -> n.answers().stream().filter(a -> v.subtract(a.value()).abs()
                        .compareTo(a.tolerance() == null ? BigDecimal.ZERO : a.tolerance().abs()) <= 0).findFirst())
                        .ifPresent(a -> parts.add(a.feedbackMd()));
            }
            default -> { }
        }
        List<String> present = parts.stream().filter(p -> p != null && !p.isBlank()).toList();
        return present.isEmpty() ? null : String.join("\n\n", present);
    }

    private static String text(Response response) {
        return response instanceof Response.Text t && t.value() != null ? t.value() : "";
    }

    private static boolean positive(BigDecimal fraction) { return fraction != null && fraction.signum() > 0; }
}
