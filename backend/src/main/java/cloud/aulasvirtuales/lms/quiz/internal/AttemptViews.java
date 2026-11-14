package cloud.aulasvirtuales.lms.quiz.internal;

import cloud.aulasvirtuales.lms.grading.AttemptGrades;
import cloud.aulasvirtuales.lms.quiz.internal.AttemptStore.Attempt;
import cloud.aulasvirtuales.lms.quiz.internal.AttemptStore.OptionOrder.Key;
import cloud.aulasvirtuales.lms.quiz.internal.AttemptStore.QuestionRow;
import cloud.aulasvirtuales.lms.quiz.internal.QuestionImages.ImageView;
import cloud.aulasvirtuales.lms.quiz.internal.ReviewPolicy.Shown;
import cloud.aulasvirtuales.lms.quiz.internal.grading.QuestionData;
import cloud.aulasvirtuales.lms.quiz.internal.grading.QuestionType;
import cloud.aulasvirtuales.lms.quiz.internal.grading.Response;
import cloud.aulasvirtuales.lms.quiz.internal.grading.Solutions;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/**
 * Arma la vista de un intento a partir de su foto. Es la única puerta de salida de la clave: mientras el intento está en curso solo
 * lleva el enunciado, las imágenes, las opciones en el orden del intento (emparejar: los enunciados y las respuestas sueltas, nunca el
 * par; ordenar: barajados) y lo que la persona guardó; ninguna fracción, respuesta correcta, retroalimentación ni guía de quien
 * califica. Enviado, añade lo que deja ver la revisión ({@link Shown}). Los campos ausentes no viajan.
 */
@Component
public class AttemptViews {

    /** Opción, elemento, enunciado o respuesta de emparejar, con su clave opaca del intento ({@link AttemptKeys}), nunca el id del banco. */
    public record Option(String id, String text) { }

    /**
     * Una pregunta del intento. {@code options}: opción múltiple (opciones), ordenar (elementos) y emparejar (enunciados);
     * {@code answers}: las respuestas de emparejar; {@code minWords}/{@code maxWords}: el ensayo. Lo demás, solo en la revisión:
     * {@code points} (nota), {@code outcome} («correct», «partial», «incorrect» o «needsGrading»), {@code rightAnswer},
     * {@code feedbackMd}, {@code generalFeedbackMd} y {@code comment} (de quien calificó).
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record QuestionView(int position, int page, QuestionType type, String textMd, List<ImageView> images, BigDecimal pointsMax,
                        List<Option> options, List<Option> answers, Integer minWords, Integer maxWords, Response response, int seq,
                        boolean flagged, BigDecimal points, String outcome, Response rightAnswer, String feedbackMd,
                        String generalFeedbackMd, String comment) { }

    /**
     * El intento. {@code pages}: las posiciones de cada página. {@code serverNow}: la hora del servidor, para que el contador no dependa
     * del reloj del dispositivo. {@code review}: qué deja ver la revisión (ausente en curso); {@code grade} (sobre {@code maxPoints}),
     * {@code rawPoints} y {@code rawMax}, solo si se ve la nota y el intento ya está calificado.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record AttemptView(UUID id, int number, String state, Boolean preview, Instant startedAt, Instant deadlineAt, Instant submittedAt,
                       Instant serverNow, List<List<Integer>> pages, List<QuestionView> questions, Shown review, BigDecimal grade,
                       BigDecimal rawPoints, BigDecimal rawMax, BigDecimal maxPoints) { }

    private final QuestionImages images;
    private final ObjectMapper json;

    AttemptViews(QuestionImages images, ObjectMapper json) {
        this.images = images;
        this.json = json;
    }

    /** {@code shown}: nulo mientras está en curso; si no, lo que deja ver la revisión. */
    AttemptView of(Attempt a, List<QuestionRow> rows, Shown shown, BigDecimal maxPoints, Instant now) {
        Shown review = a.inProgress() ? null : shown;
        Map<UUID, ImageView> urls = images.views(rows.stream().flatMap(r -> r.snapshot().images().stream()).distinct().toList())
                .stream().collect(Collectors.toMap(ImageView::assetId, Function.identity()));
        Map<Integer, List<Integer>> pages = new LinkedHashMap<>();
        List<QuestionView> questions = new ArrayList<>();
        for (QuestionRow r : rows) {
            pages.computeIfAbsent(r.page(), k -> new ArrayList<>()).add(r.position());
            questions.add(question(r, review, urls));
        }
        boolean marks = review != null && review.marks() && AttemptStore.Attempt.GRADED.equals(a.state());
        return new AttemptView(a.id(), a.number(), a.state(), a.preview(), a.startedAt(), a.deadlineAt(), a.submittedAt(), now,
                List.copyOf(pages.values()), questions, review,
                marks ? AttemptGrades.attemptGrade(a.rawPoints(), a.rawMax(), maxPoints) : null,
                marks ? a.rawPoints() : null, marks ? a.rawMax() : null, marks ? maxPoints : null);
    }

    private QuestionView question(QuestionRow r, Shown review, Map<UUID, ImageView> urls) {
        QuestionType type = r.snapshot().type();
        QuestionData data = r.snapshot().data();
        Response stored = r.response() == null ? null : json.readValue(r.response(), Response.class);
        Response response = AttemptKeys.toShown(r.optionOrder(), stored);
        List<ImageView> imgs = r.snapshot().images().stream().map(urls::get).filter(java.util.Objects::nonNull).toList();
        List<Option> options = null;
        List<Option> answers = null;
        Integer minWords = null;
        Integer maxWords = null;
        List<Key> order = r.optionOrder() == null ? List.of() : r.optionOrder().order();
        switch (data) {
            case QuestionData.Choice c -> options = ordered(order, c.options().stream()
                    .collect(Collectors.toMap(QuestionData.Choice.Option::id, QuestionData.Choice.Option::text)));
            case QuestionData.Ordering o -> options = ordered(order, o.items().stream()
                    .collect(Collectors.toMap(QuestionData.Ordering.OrderItem::id, QuestionData.Ordering.OrderItem::text)));
            case QuestionData.Matching m -> {
                options = ordered(order, m.pairs().stream()
                        .collect(Collectors.toMap(QuestionData.Matching.Pair::id, QuestionData.Matching.Pair::prompt)));
                answers = r.optionOrder() == null || r.optionOrder().answers() == null ? List.of()
                        : r.optionOrder().answers().stream().map(k -> new Option(k.key(), k.ref())).toList();
            }
            case QuestionData.Essay e -> {
                minWords = e.minWords();
                maxWords = e.maxWords();
            }
            default -> { }
        }
        boolean scored = type != QuestionType.DESCRIPTION;
        boolean marks = review != null && review.marks() && scored;
        boolean correctness = review != null && review.correctness() && scored;
        boolean right = review != null && review.rightAnswer();
        boolean feedback = review != null && review.feedback();
        return new QuestionView(r.position(), r.page(), type, r.snapshot().textMd(), imgs, r.pointsMax(), options, answers, minWords,
                maxWords, response, r.seq(), r.flagged(),
                marks ? r.points() : null,
                correctness ? outcome(type, r.fraction()) : null,
                right ? AttemptKeys.toShown(r.optionOrder(), Solutions.rightAnswer(type, data)) : null,
                feedback ? Solutions.feedback(data, stored) : null,
                feedback ? r.snapshot().generalFeedbackMd() : null,
                feedback ? r.comment() : null);
    }

    /** Las opciones en el orden del intento, con su clave; una que ya no está en la foto se omite. */
    private static List<Option> ordered(List<Key> order, Map<String, String> textById) {
        return order.stream().filter(k -> textById.containsKey(k.ref())).map(k -> new Option(k.key(), textById.get(k.ref()))).toList();
    }

    private static String outcome(QuestionType type, BigDecimal fraction) {
        if (fraction == null) return type == QuestionType.ESSAY ? "needsGrading" : null;
        if (fraction.compareTo(BigDecimal.ONE) >= 0) return "correct";
        return fraction.signum() > 0 ? "partial" : "incorrect";
    }
}
