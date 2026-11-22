package cloud.aulasvirtuales.lms.quiz.internal.grading;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Class: Graders
 *
 * Corrección por tipo, spec §5: funciones puras con {@code BigDecimal}. El resultado está en [0, 1] con 7 decimales.
 */
public final class Graders {

    static final int SCALE = 7;

    private Graders() {}

    /**
     * Function: fraction
     *
     * Corrige una respuesta con la regla de su tipo (spec §5).
     *
     * About:
     *
     *    - SINGLE_CHOICE: la fracción de la opción elegida (una selección múltiple no vale).
     *    - MULTI_CHOICE: suma de las fracciones elegidas.
     *    - SHORT_ANSWER: la primera respuesta aceptada que coincide, aunque una posterior valga más.
     *    - NUMERICAL: la primera respuesta cuyo margen absoluto (inclusivo) contiene el valor.
     *    - MATCHING: aciertos sobre enunciados; los distractores no cuentan.
     *    - ORDERING: elementos en su posición correcta sobre el total.
     *
     * Parameters:
     *
     *    type     - Tipo de la pregunta.
     *    data     - Datos de la pregunta; deben ser del tipo (si no, {@code IllegalArgumentException}).
     *    response - Respuesta de la persona.
     *
     * Returns:
     *
     *    La fracción en [0, 1] con 7 decimales, o vacío si el tipo no se corrige solo ({@code ESSAY}, {@code DESCRIPTION}).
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

    /** La fracción de la opción elegida, nunca menos de 0. Una selección múltiple en una de respuesta única no vale. */
    private static BigDecimal single(QuestionData.Choice data, Response response) {
        Set<String> ids = chosen(response);
        if (ids.size() != 1) return BigDecimal.ZERO;
        String id = ids.iterator().next();
        return data.options().stream().filter(o -> o.id().equals(id)).findFirst().map(o -> nz(o.fraction())).orElse(BigDecimal.ZERO);
    }

    /** Suma de las fracciones elegidas, acotada a [0, 1]. Un id que ya no existe no suma. */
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

    /** La primera respuesta aceptada que coincide, aunque una posterior valga más. */
    private static BigDecimal shortAnswer(QuestionData.ShortAnswer data, Response response) {
        String value = text(response);
        if (value.isBlank()) return BigDecimal.ZERO;
        for (QuestionData.ShortAnswer.Accepted a : data.answers()) {
            if (TextMatch.matches(a.text(), value, data.caseSensitive(), data.ignoreAccents())) return nz(a.fraction());
        }
        return BigDecimal.ZERO;
    }

    /** La primera respuesta cuyo margen absoluto (inclusivo) contiene el valor. */
    private static BigDecimal numerical(QuestionData.Numerical data, Response response) {
        Optional<BigDecimal> parsed = NumberParse.parse(text(response));
        if (parsed.isEmpty()) return BigDecimal.ZERO;
        for (QuestionData.Numerical.NumAnswer a : data.answers()) {
            if (parsed.get().subtract(a.value()).abs().compareTo(nz(a.tolerance()).abs()) <= 0) return nz(a.fraction());
        }
        return BigDecimal.ZERO;
    }

    /** Aciertos sobre enunciados; los distractores no cuentan. */
    private static BigDecimal matching(QuestionData.Matching data, Response response) {
        if (!(response instanceof Response.Matched m) || m.pairIdToAnswer() == null) return BigDecimal.ZERO;
        int correct = 0;
        for (QuestionData.Matching.Pair p : data.pairs()) {
            String given = m.pairIdToAnswer().get(p.id());
            if (given != null && given.strip().equals(p.answer().strip())) correct++;
        }
        return ratio(correct, data.pairs().size());
    }

    /** Elementos en su posición correcta sobre el total. */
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
