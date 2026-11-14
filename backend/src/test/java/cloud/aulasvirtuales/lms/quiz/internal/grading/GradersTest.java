package cloud.aulasvirtuales.lms.quiz.internal.grading;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

class GradersTest {

    private static BigDecimal d(String v) {
        return new BigDecimal(v);
    }

    private static QuestionData.Choice.Option opt(String id, String fraction) {
        return new QuestionData.Choice.Option(id, "texto " + id, d(fraction), null);
    }

    private static QuestionData.Choice choice(QuestionData.Choice.Option... options) {
        return new QuestionData.Choice(List.of(options), false);
    }

    private static QuestionData.ShortAnswer shortAnswer(boolean caseSensitive, boolean ignoreAccents, String... texts) {
        return new QuestionData.ShortAnswer(
                java.util.Arrays.stream(texts)
                        .map(t -> new QuestionData.ShortAnswer.Accepted(t, BigDecimal.ONE, null))
                        .toList(),
                caseSensitive,
                ignoreAccents);
    }

    private static BigDecimal grade(QuestionType type, QuestionData data, Response response) {
        Optional<BigDecimal> r = Graders.fraction(type, data, response);
        assertThat(r).isPresent();
        return r.get();
    }

    @Test
    void singleChoiceNegativeFractionFloorsAtZero() {
        var data = choice(opt("a", "1"), opt("b", "-0.5"), opt("c", "0"));
        assertThat(grade(QuestionType.SINGLE_CHOICE, data, new Response.Chosen(Set.of("b")))).isEqualByComparingTo("0");
        assertThat(grade(QuestionType.SINGLE_CHOICE, data, new Response.Chosen(Set.of("a")))).isEqualByComparingTo("1");
    }

    @Test
    void multiChoiceSumsAndClampsToOne() {
        var data = choice(opt("a", "0.5"), opt("b", "0.5"), opt("c", "0.5"), opt("d", "-1"));
        assertThat(grade(QuestionType.MULTI_CHOICE, data, new Response.Chosen(Set.of("a")))).isEqualByComparingTo("0.5");
        assertThat(grade(QuestionType.MULTI_CHOICE, data, new Response.Chosen(Set.of("a", "b", "c")))).isEqualByComparingTo("1");
    }

    @Test
    void multiChoiceWrongPickSubtracts() {
        var data = choice(opt("a", "0.5"), opt("b", "0.5"), opt("w", "-0.3333333"));
        assertThat(grade(QuestionType.MULTI_CHOICE, data, new Response.Chosen(Set.of("a", "b", "w"))))
                .isEqualByComparingTo("0.6666667");
        assertThat(grade(QuestionType.MULTI_CHOICE, data, new Response.Chosen(Set.of("a", "w"))))
                .isEqualByComparingTo("0.1666667");
        assertThat(grade(QuestionType.MULTI_CHOICE, data, new Response.Chosen(Set.of("w")))).isEqualByComparingTo("0");
    }

    @Test
    void trueFalseIsOneOrZero() {
        var data = new QuestionData.TrueFalse(true, null, null);
        assertThat(grade(QuestionType.TRUE_FALSE, data, new Response.Bool(true))).isEqualByComparingTo("1");
        assertThat(grade(QuestionType.TRUE_FALSE, data, new Response.Bool(false))).isEqualByComparingTo("0");
    }

    @Test
    void shortAnswerFirstMatchWins() {
        var data = new QuestionData.ShortAnswer(
                List.of(
                        new QuestionData.ShortAnswer.Accepted("fr*", d("0.5"), null),
                        new QuestionData.ShortAnswer.Accepted("frog", BigDecimal.ONE, null)),
                false,
                false);
        assertThat(grade(QuestionType.SHORT_ANSWER, data, new Response.Text("frog"))).isEqualByComparingTo("0.5");
    }

    @Test
    void shortAnswerWildcard() {
        var data = shortAnswer(false, false, "col*r", "a\\*b");
        assertThat(grade(QuestionType.SHORT_ANSWER, data, new Response.Text("color"))).isEqualByComparingTo("1");
        assertThat(grade(QuestionType.SHORT_ANSWER, data, new Response.Text("colour"))).isEqualByComparingTo("1");
        assertThat(grade(QuestionType.SHORT_ANSWER, data, new Response.Text("colo"))).isEqualByComparingTo("0");
        assertThat(grade(QuestionType.SHORT_ANSWER, data, new Response.Text("a*b"))).isEqualByComparingTo("1");
        assertThat(grade(QuestionType.SHORT_ANSWER, data, new Response.Text("axb"))).isEqualByComparingTo("0");
    }

    @Test
    void shortAnswerIgnoresAccentsOnlyWhenAsked() {
        var strict = shortAnswer(false, false, "canción");
        var lenient = shortAnswer(false, true, "canción");
        assertThat(grade(QuestionType.SHORT_ANSWER, strict, new Response.Text("cancion"))).isEqualByComparingTo("0");
        assertThat(grade(QuestionType.SHORT_ANSWER, strict, new Response.Text("canción"))).isEqualByComparingTo("1");
        assertThat(grade(QuestionType.SHORT_ANSWER, lenient, new Response.Text("cancion"))).isEqualByComparingTo("1");
        assertThat(grade(QuestionType.SHORT_ANSWER, lenient, new Response.Text("CANCIÓN"))).isEqualByComparingTo("1");
    }

    @Test
    void shortAnswerTreatsUnicodeSpacesAsSpaces() {
        // el no separable (U+00A0) que pegan los procesadores de texto, el fino (U+202F) y el ideográfico (U+3000), en la esperada y en la dada
        var data = shortAnswer(false, false, "San\u00A0Francisco de\u202FQuito");
        assertThat(grade(QuestionType.SHORT_ANSWER, data, new Response.Text("San Francisco de Quito"))).isEqualByComparingTo("1");
        assertThat(grade(QuestionType.SHORT_ANSWER, data, new Response.Text("\u00A0San\u00A0\u00A0Francisco\u3000de Quito\u00A0"))).isEqualByComparingTo("1");
        var plain = shortAnswer(false, true, "Guayaquil Ecuador");
        assertThat(grade(QuestionType.SHORT_ANSWER, plain, new Response.Text("Guayaquil\u00A0Ecuador"))).isEqualByComparingTo("1");
        assertThat(grade(QuestionType.SHORT_ANSWER, plain, new Response.Text("\u00A0"))).isEqualByComparingTo("0");
        assertThat(grade(QuestionType.SHORT_ANSWER, plain, new Response.Text("GuayaquilEcuador"))).isEqualByComparingTo("0");
    }

    @Test
    void shortAnswerCaseSensitive() {
        var sensitive = shortAnswer(true, false, "Quito");
        var insensitive = shortAnswer(false, false, "Quito");
        assertThat(grade(QuestionType.SHORT_ANSWER, sensitive, new Response.Text("quito"))).isEqualByComparingTo("0");
        assertThat(grade(QuestionType.SHORT_ANSWER, sensitive, new Response.Text("Quito"))).isEqualByComparingTo("1");
        assertThat(grade(QuestionType.SHORT_ANSWER, insensitive, new Response.Text("QUITO"))).isEqualByComparingTo("1");
    }

    @Test
    void shortAnswerNormalizesWhitespace() {
        var data = shortAnswer(false, false, "san  francisco");
        assertThat(grade(QuestionType.SHORT_ANSWER, data, new Response.Text("  San\t francisco "))).isEqualByComparingTo("1");
    }

    private static QuestionData.Numerical numerical(String value, String tolerance) {
        return new QuestionData.Numerical(List.of(new QuestionData.Numerical.NumAnswer(d(value), d(tolerance), BigDecimal.ONE, null)));
    }

    @Test
    void numericalAcceptsDecimalComma() {
        var data = numerical("3.14", "0.01");
        assertThat(grade(QuestionType.NUMERICAL, data, new Response.Text("3,14"))).isEqualByComparingTo("1");
        assertThat(grade(QuestionType.NUMERICAL, data, new Response.Text("3.15"))).isEqualByComparingTo("1");
        assertThat(grade(QuestionType.NUMERICAL, data, new Response.Text("3.16"))).isEqualByComparingTo("0");
    }

    @Test
    void numericalRejectsThousandsSeparator() {
        var data = numerical("1000.5", "0");
        assertThat(grade(QuestionType.NUMERICAL, data, new Response.Text("1.000,5"))).isEqualByComparingTo("0");
        assertThat(grade(QuestionType.NUMERICAL, data, new Response.Text("1000,5"))).isEqualByComparingTo("1");
        assertThat(grade(QuestionType.NUMERICAL, data, new Response.Text("abc"))).isEqualByComparingTo("0");
    }

    @Test
    void matchingCountsCorrectPairsIgnoringDistractors() {
        var data = new QuestionData.Matching(
                List.of(
                        new QuestionData.Matching.Pair("p1", "Francia", "París"),
                        new QuestionData.Matching.Pair("p2", "Perú", "Lima"),
                        new QuestionData.Matching.Pair("p3", "Chile", "Santiago")),
                List.of("Bogotá", "Quito"));
        var response = new Response.Matched(Map.of("p1", "París", "p2", "Lima", "p3", "Quito"));
        BigDecimal result = grade(QuestionType.MATCHING, data, response);
        assertThat(result).isEqualTo(d("0.6666667"));
        assertThat(result.scale()).isEqualTo(7);
    }

    @Test
    void orderingPartialByPosition() {
        var data = new QuestionData.Ordering(List.of(
                new QuestionData.Ordering.OrderItem("a", "A"),
                new QuestionData.Ordering.OrderItem("b", "B"),
                new QuestionData.Ordering.OrderItem("c", "C"),
                new QuestionData.Ordering.OrderItem("d", "D")));
        assertThat(grade(QuestionType.ORDERING, data, new Response.Ordered(List.of("a", "b", "c", "d")))).isEqualByComparingTo("1");
        assertThat(grade(QuestionType.ORDERING, data, new Response.Ordered(List.of("a", "b", "d", "c")))).isEqualByComparingTo("0.5");
        assertThat(grade(QuestionType.ORDERING, data, new Response.Ordered(List.of("b", "c", "d", "a")))).isEqualByComparingTo("0");
    }

    @Test
    void essayAndDescriptionAreNotAutoGraded() {
        assertThat(Graders.fraction(QuestionType.ESSAY, new QuestionData.Essay(null, null, null), new Response.Text("mucho texto"))).isEmpty();
        assertThat(Graders.fraction(QuestionType.DESCRIPTION, new QuestionData.Description(), null)).isEmpty();
    }

    @Test
    void blankResponseIsZero() {
        var ch = choice(opt("a", "1"), opt("b", "0"));
        assertThat(grade(QuestionType.SINGLE_CHOICE, ch, null)).isEqualByComparingTo("0");
        assertThat(grade(QuestionType.MULTI_CHOICE, ch, new Response.Chosen(Set.of()))).isEqualByComparingTo("0");
        assertThat(grade(QuestionType.TRUE_FALSE, new QuestionData.TrueFalse(false, null, null), new Response.Bool(null))).isEqualByComparingTo("0");
        assertThat(grade(QuestionType.SHORT_ANSWER, shortAnswer(false, false, "*"), new Response.Text("   "))).isEqualByComparingTo("0");
        assertThat(grade(QuestionType.NUMERICAL, numerical("0", "0"), new Response.Text(""))).isEqualByComparingTo("0");
        assertThat(grade(QuestionType.MATCHING, new QuestionData.Matching(List.of(
                new QuestionData.Matching.Pair("p1", "a", "b"), new QuestionData.Matching.Pair("p2", "c", "d")), List.of()),
                new Response.Matched(Map.of()))).isEqualByComparingTo("0");
        assertThat(grade(QuestionType.ORDERING, new QuestionData.Ordering(List.of(
                new QuestionData.Ordering.OrderItem("a", "A"), new QuestionData.Ordering.OrderItem("b", "B"))), null))
                .isEqualByComparingTo("0");
    }

    @Test
    void wildcardMatchingIsLinearOnPathologicalInput() {
        var data = shortAnswer(false, false, "*a*a*a*a*a*a*b");
        var response = new Response.Text("a".repeat(10_000));
        org.junit.jupiter.api.Assertions.assertTimeout(java.time.Duration.ofSeconds(1), () ->
                assertThat(grade(QuestionType.SHORT_ANSWER, data, response)).isEqualByComparingTo("0"));
        assertThat(grade(QuestionType.SHORT_ANSWER, data, new Response.Text("xaxaxaxaxaxaxb"))).isEqualByComparingTo("1");
        assertThat(grade(QuestionType.SHORT_ANSWER, shortAnswer(false, false, "ab*ba"), new Response.Text("aba"))).isEqualByComparingTo("0");
    }

    @Test
    void numericalInputBeyondBoundsGradesZero() {
        var data = numerical("0", "0");
        assertThat(grade(QuestionType.NUMERICAL, data, new Response.Text("9".repeat(10_000)))).isEqualByComparingTo("0");
        assertThat(grade(QuestionType.NUMERICAL, data, new Response.Text("0." + "0".repeat(25) + "1"))).isEqualByComparingTo("0");
        assertThat(grade(QuestionType.NUMERICAL, data, new Response.Text("1e999999"))).isEqualByComparingTo("0");
    }

    @Test
    void trueFalseWithoutCorrectGradesZero() {
        assertThat(grade(QuestionType.TRUE_FALSE, new QuestionData.TrueFalse(null, null, null), new Response.Bool(false))).isEqualByComparingTo("0");
    }
}
