package cloud.aulasvirtuales.lms.quiz.internal.grading;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Class: Graders
 *
 * Grading by type, spec §5: pure functions using {@code BigDecimal}. The result is in [0, 1] with 7 decimals.
 */
public final class Graders {

    static final int SCALE = 7;

    private Graders() {}

    /**
     * Function: fraction
     *
     * Grades a response with the rule of its type (spec §5).
     *
     * About:
     *
     *    - SINGLE_CHOICE: the fraction of the chosen option (a multiple selection is not valid).
     *    - MULTI_CHOICE: sum of the chosen fractions.
     *    - SHORT_ANSWER: the first accepted answer that matches, even if a later one is worth more.
     *    - NUMERICAL: the first answer whose absolute margin (inclusive) contains the value.
     *    - MATCHING: hits over statements; distractors do not count.
     *    - ORDERING: items in their correct position over the total.
     *
     * Parameters:
     *
     *    type     - Type of the question.
     *    data     - Question data; they must match the type (otherwise {@code IllegalArgumentException}).
     *    response - The person's response.
     *
     * Returns:
     *
     *    The fraction in [0, 1] with 7 decimals, or empty if the type is not graded automatically ({@code ESSAY}, {@code DESCRIPTION}).
     */
    public static Optional<BigDecimal> fraction(QuestionType type, QuestionData data, Response response) {
        return switch (type) {
            case ESSAY, DESCRIPTION -> Optional.empty();
            case SINGLE_CHOICE -> Optional.of(scaled(single(expect(QuestionData.Choice.class, type, data), response)));
            case MULTI_CHOICE -> Optional.of(scaled(multi(expect(QuestionData.Choice.class, type, data), response)));
            case TRUE_FALSE -> Optional.of(scaled(trueFalse(expect(QuestionData.TrueFalse.class, type, data), response)));
            case SHORT_ANSWER -> Optional.of(scaled(shortAnswer(expect(QuestionData.ShortAnswer.class, type, data), response)));
            case NUMERICAL -> Optional.of(scaled(numerical(expect(QuestionData.Numerical.class, type, data), response)));
            case MATCHING -> Optional.of(scaled(matching(expect(QuestionData.Matching.class, type, data), response)));
            case ORDERING -> Optional.of(scaled(ordering(expect(QuestionData.Ordering.class, type, data), response)));
        };
    }

    private static <D extends QuestionData> D expect(Class<D> expected, QuestionType type, QuestionData data) {
        if (!expected.isInstance(data)) {
            throw new IllegalArgumentException("Los datos " + (data == null ? "nulos" : data.getClass().getSimpleName()) + " no son de una pregunta " + type);
        }
        return expected.cast(data);
    }

    private static BigDecimal scaled(BigDecimal value) {
        return clamp(value).setScale(SCALE, RoundingMode.HALF_UP);
    }

    private static BigDecimal clamp(BigDecimal value) {
        if (value.signum() < 0) return BigDecimal.ZERO;
        return value.compareTo(BigDecimal.ONE) > 0 ? BigDecimal.ONE : value;
    }

    private static BigDecimal ratio(int part, int total) {
        if (total <= 0) return BigDecimal.ZERO;
        return BigDecimal.valueOf(part).divide(BigDecimal.valueOf(total), SCALE, RoundingMode.HALF_UP);
    }

    private static BigDecimal nz(BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value;
    }

    private static Set<String> chosen(Response response) {
        return response instanceof Response.Chosen c && c.optionIds() != null ? c.optionIds() : Set.of();
    }

    /** The fraction of the chosen option, never less than 0. A multiple selection on a single-answer question is not valid. */
    private static BigDecimal single(QuestionData.Choice data, Response response) {
        Set<String> ids = chosen(response);
        if (ids.size() != 1) return BigDecimal.ZERO;
        String id = ids.iterator().next();
        return data.options().stream().filter(o -> o.id().equals(id)).findFirst().map(o -> nz(o.fraction())).orElse(BigDecimal.ZERO);
    }

    /** Sum of the chosen fractions, clamped to [0, 1]. An id that no longer exists adds nothing. */
    private static BigDecimal multi(QuestionData.Choice data, Response response) {
        Set<String> ids = chosen(response);
        return data.options().stream().filter(o -> ids.contains(o.id())).map(o -> nz(o.fraction())).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private static BigDecimal trueFalse(QuestionData.TrueFalse data, Response response) {
        if (response instanceof Response.Bool b && b.value() != null && b.value().equals(data.correct())) return BigDecimal.ONE;
        return BigDecimal.ZERO;
    }

    private static String text(Response response) {
        return response instanceof Response.Text t && t.value() != null ? t.value() : "";
    }

    /** The first accepted answer that matches, even if a later one is worth more. */
    private static BigDecimal shortAnswer(QuestionData.ShortAnswer data, Response response) {
        String value = text(response);
        if (value.isBlank()) return BigDecimal.ZERO;
        for (QuestionData.ShortAnswer.Accepted a : data.answers()) {
            if (TextMatch.matches(a.text(), value, data.caseSensitive(), data.ignoreAccents())) return nz(a.fraction());
        }
        return BigDecimal.ZERO;
    }

    /** The first answer whose absolute margin (inclusive) contains the value. */
    private static BigDecimal numerical(QuestionData.Numerical data, Response response) {
        Optional<BigDecimal> parsed = NumberParse.parse(text(response));
        if (parsed.isEmpty()) return BigDecimal.ZERO;
        for (QuestionData.Numerical.NumAnswer a : data.answers()) {
            if (parsed.get().subtract(a.value()).abs().compareTo(nz(a.tolerance()).abs()) <= 0) return nz(a.fraction());
        }
        return BigDecimal.ZERO;
    }

    /** Hits over statements; distractors do not count. */
    private static BigDecimal matching(QuestionData.Matching data, Response response) {
        if (!(response instanceof Response.Matched m) || m.pairIdToAnswer() == null) return BigDecimal.ZERO;
        int correct = 0;
        for (QuestionData.Matching.Pair p : data.pairs()) {
            String given = m.pairIdToAnswer().get(p.id());
            if (given != null && given.strip().equals(p.answer().strip())) correct++;
        }
        return ratio(correct, data.pairs().size());
    }

    /** Items in their correct position over the total. */
    private static BigDecimal ordering(QuestionData.Ordering data, Response response) {
        if (!(response instanceof Response.Ordered o) || o.itemIds() == null) return BigDecimal.ZERO;
        List<String> ids = o.itemIds();
        int correct = 0;
        for (int i = 0; i < data.items().size() && i < ids.size(); i++) {
            if (data.items().get(i).id().equals(ids.get(i))) correct++;
        }
        return ratio(correct, data.items().size());
    }
}
