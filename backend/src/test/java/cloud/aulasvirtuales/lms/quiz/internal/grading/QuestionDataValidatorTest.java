package cloud.aulasvirtuales.lms.quiz.internal.grading;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class QuestionDataValidatorTest {

    private static BigDecimal d(String v) {
        return new BigDecimal(v);
    }

    private static QuestionData.Choice.Option opt(String id, String text, String fraction) {
        return new QuestionData.Choice.Option(id, text, d(fraction), null);
    }

    private static List<String> fields(QuestionType type, QuestionData data) {
        return QuestionDataValidator.validate(type, data).stream().map(FieldError::field).toList();
    }

    private static QuestionData.Choice validChoice() {
        return new QuestionData.Choice(List.of(opt("a", "A", "1"), opt("b", "B", "0")), false);
    }

    @Test
    void validDataHasNoErrors() {
        assertThat(QuestionDataValidator.validate(QuestionType.SINGLE_CHOICE, validChoice())).isEmpty();
        assertThat(QuestionDataValidator.validate(QuestionType.DESCRIPTION, new QuestionData.Description())).isEmpty();
        assertThat(QuestionDataValidator.validate(QuestionType.ESSAY, new QuestionData.Essay(null, null, null))).isEmpty();
    }

    @Test
    void dataOfAnotherTypeIsRejected() {
        assertThat(fields(QuestionType.TRUE_FALSE, validChoice())).containsExactly("data");
        assertThat(fields(QuestionType.SINGLE_CHOICE, null)).containsExactly("data");
    }

    @Test
    void choiceNeedsBetween2And20Options() {
        assertThat(fields(QuestionType.SINGLE_CHOICE, new QuestionData.Choice(List.of(opt("a", "A", "1")), false))).contains("data.options");
        List<QuestionData.Choice.Option> many = new ArrayList<>();
        for (int i = 0; i < 21; i++) many.add(opt("o" + i, "T" + i, i == 0 ? "1" : "0"));
        assertThat(fields(QuestionType.SINGLE_CHOICE, new QuestionData.Choice(many, false))).contains("data.options");
        assertThat(fields(QuestionType.SINGLE_CHOICE, new QuestionData.Choice(many.subList(0, 20), false))).isEmpty();
    }

    @Test
    void optionTextIsPlainBetween1And1000Characters() {
        var blank = new QuestionData.Choice(List.of(opt("a", " ", "1"), opt("b", "B", "0")), false);
        assertThat(fields(QuestionType.SINGLE_CHOICE, blank)).containsExactly("data.options[0].text");
        var tooLong = new QuestionData.Choice(List.of(opt("a", "x".repeat(1001), "1"), opt("b", "B", "0")), false);
        assertThat(fields(QuestionType.SINGLE_CHOICE, tooLong)).containsExactly("data.options[0].text");
    }

    @Test
    void optionFeedbackIsAtMost5000Characters() {
        var data = new QuestionData.Choice(
                List.of(new QuestionData.Choice.Option("a", "A", BigDecimal.ONE, "x".repeat(5001)), opt("b", "B", "0")), false);
        assertThat(fields(QuestionType.SINGLE_CHOICE, data)).containsExactly("data.options[0].feedbackMd");
    }

    @Test
    void fractionIsBetweenMinusOneAndOneWithAtMost7Decimals() {
        var out = new QuestionData.Choice(List.of(opt("a", "A", "1"), opt("b", "B", "1.5")), false);
        assertThat(fields(QuestionType.SINGLE_CHOICE, out)).containsExactly("data.options[1].fraction");
        var tooPrecise = new QuestionData.Choice(List.of(opt("a", "A", "1"), opt("b", "B", "0.12345678")), false);
        assertThat(fields(QuestionType.SINGLE_CHOICE, tooPrecise)).containsExactly("data.options[1].fraction");
        var ok = new QuestionData.Choice(List.of(opt("a", "A", "1"), opt("b", "B", "-0.3333333"), opt("c", "C", "0.1000000")), false);
        assertThat(fields(QuestionType.SINGLE_CHOICE, ok)).isEmpty();
    }

    @Test
    void optionIdsMustBePresentAndUnique() {
        var dup = new QuestionData.Choice(List.of(opt("a", "A", "1"), opt("a", "B", "0")), false);
        assertThat(fields(QuestionType.SINGLE_CHOICE, dup)).containsExactly("data.options[1].id");
    }

    @Test
    void singleChoiceNeedsAnOptionWithFractionOne() {
        var data = new QuestionData.Choice(List.of(opt("a", "A", "0.5"), opt("b", "B", "0")), false);
        assertThat(fields(QuestionType.SINGLE_CHOICE, data)).containsExactly("data.options");
    }

    @Test
    void multiChoicePositiveFractionsMustSumToOne() {
        var ok = new QuestionData.Choice(List.of(opt("a", "A", "0.3333333"), opt("b", "B", "0.3333333"), opt("c", "C", "0.3333334"), opt("d", "D", "-1")), false);
        assertThat(fields(QuestionType.MULTI_CHOICE, ok)).isEmpty();
        var tolerated = new QuestionData.Choice(List.of(opt("a", "A", "0.3333333"), opt("b", "B", "0.3333333"), opt("c", "C", "0.3333333")), false);
        assertThat(fields(QuestionType.MULTI_CHOICE, tolerated)).isEmpty();
        var bad = new QuestionData.Choice(List.of(opt("a", "A", "0.5"), opt("b", "B", "0.4"), opt("c", "C", "-0.5")), false);
        assertThat(fields(QuestionType.MULTI_CHOICE, bad)).containsExactly("data.options");
    }

    @Test
    void moodleSplitsInSixthsAndSeventhsAreAccepted() {
        assertThat(fields(QuestionType.MULTI_CHOICE, split(6, "0.1666667"))).as("6 × 0.1666667 = 1.0000002").isEmpty();
        assertThat(fields(QuestionType.MULTI_CHOICE, split(7, "0.1428571"))).as("7 × 0.1428571 = 0.9999997").isEmpty();
        assertThat(fields(QuestionType.MULTI_CHOICE, split(2, "0.49"))).as("0.98 sigue siendo un error").containsExactly("data.options");
    }

    private static QuestionData.Choice split(int n, String each) {
        List<QuestionData.Choice.Option> options = new ArrayList<>();
        for (int i = 0; i < n; i++) options.add(opt("o" + i, "T" + i, each));
        options.add(opt("w", "W", "-1"));
        return new QuestionData.Choice(options, false);
    }

    @Test
    void trueFalseFeedbackIsAtMost5000Characters() {
        assertThat(fields(QuestionType.TRUE_FALSE, new QuestionData.TrueFalse(true, "x".repeat(5001), null))).containsExactly("data.feedbackTrueMd");
        assertThat(fields(QuestionType.TRUE_FALSE, new QuestionData.TrueFalse(true, null, "x".repeat(5001)))).containsExactly("data.feedbackFalseMd");
    }

    @Test
    void shortAnswerNeedsAnAnswerWithFractionOne() {
        var none = new QuestionData.ShortAnswer(List.of(new QuestionData.ShortAnswer.Accepted("x", d("0.5"), null)), false, false);
        assertThat(fields(QuestionType.SHORT_ANSWER, none)).containsExactly("data.answers");
        var empty = new QuestionData.ShortAnswer(List.of(), false, false);
        assertThat(fields(QuestionType.SHORT_ANSWER, empty)).containsExactly("data.answers");
        var blank = new QuestionData.ShortAnswer(List.of(new QuestionData.ShortAnswer.Accepted(" ", BigDecimal.ONE, null)), false, false);
        assertThat(fields(QuestionType.SHORT_ANSWER, blank)).containsExactly("data.answers[0].text");
    }

    @Test
    void numericalNeedsAnAnswerWithFractionOneAndNonNegativeTolerance() {
        var none = new QuestionData.Numerical(List.of(new QuestionData.Numerical.NumAnswer(d("1"), d("0"), d("0.5"), null)));
        assertThat(fields(QuestionType.NUMERICAL, none)).containsExactly("data.answers");
        var negative = new QuestionData.Numerical(List.of(new QuestionData.Numerical.NumAnswer(d("1"), d("-0.1"), d("1"), null)));
        assertThat(fields(QuestionType.NUMERICAL, negative)).containsExactly("data.answers[0].tolerance");
        var noValue = new QuestionData.Numerical(List.of(new QuestionData.Numerical.NumAnswer(null, d("0"), d("1"), null)));
        assertThat(fields(QuestionType.NUMERICAL, noValue)).containsExactly("data.answers[0].value");
    }

    private static QuestionData.Matching.Pair pair(String id) {
        return new QuestionData.Matching.Pair(id, "enunciado " + id, "respuesta " + id);
    }

    @Test
    void matchingNeeds2To20PairsAndAtMost10Distractors() {
        assertThat(fields(QuestionType.MATCHING, new QuestionData.Matching(List.of(pair("1")), List.of()))).contains("data.pairs");
        List<QuestionData.Matching.Pair> many = new ArrayList<>();
        for (int i = 0; i < 21; i++) many.add(pair("p" + i));
        assertThat(fields(QuestionType.MATCHING, new QuestionData.Matching(many, List.of()))).contains("data.pairs");
        List<String> tooManyDistractors = new ArrayList<>();
        for (int i = 0; i < 11; i++) tooManyDistractors.add("d" + i);
        assertThat(fields(QuestionType.MATCHING, new QuestionData.Matching(List.of(pair("1"), pair("2")), tooManyDistractors))).contains("data.distractors");
        assertThat(fields(QuestionType.MATCHING, new QuestionData.Matching(List.of(pair("1"), pair("2")), List.of("x")))).isEmpty();
    }

    @Test
    void matchingTextsAreNotBlank() {
        var data = new QuestionData.Matching(List.of(new QuestionData.Matching.Pair("1", " ", "a"), pair("2")), List.of(""));
        assertThat(fields(QuestionType.MATCHING, data)).containsExactlyInAnyOrder("data.pairs[0].prompt", "data.distractors[0]");
    }

    @Test
    void orderingNeeds2To20Items() {
        var one = new QuestionData.Ordering(List.of(new QuestionData.Ordering.OrderItem("a", "A")));
        assertThat(fields(QuestionType.ORDERING, one)).contains("data.items");
        List<QuestionData.Ordering.OrderItem> many = new ArrayList<>();
        for (int i = 0; i < 21; i++) many.add(new QuestionData.Ordering.OrderItem("i" + i, "T" + i));
        assertThat(fields(QuestionType.ORDERING, new QuestionData.Ordering(many))).contains("data.items");
    }

    @Test
    void essayWordLimitsAreBetween1And10000AndMinNotAboveMax() {
        assertThat(fields(QuestionType.ESSAY, new QuestionData.Essay(0, null, null))).containsExactly("data.minWords");
        assertThat(fields(QuestionType.ESSAY, new QuestionData.Essay(null, 10001, null))).containsExactly("data.maxWords");
        assertThat(fields(QuestionType.ESSAY, new QuestionData.Essay(50, 10, null))).containsExactly("data.minWords");
        assertThat(fields(QuestionType.ESSAY, new QuestionData.Essay(10, 50, "x".repeat(5001)))).containsExactly("data.graderInfoMd");
        assertThat(fields(QuestionType.ESSAY, new QuestionData.Essay(10, 10, "guía"))).isEmpty();
    }

    @Test
    void numericalValueAndToleranceMagnitudeAreBounded() {
        var huge = new QuestionData.Numerical(List.of(new QuestionData.Numerical.NumAnswer(new BigDecimal("1E+999999999"), d("0"), d("1"), null)));
        assertThat(fields(QuestionType.NUMERICAL, huge)).containsExactly("data.answers[0].value");
        var hugeTol = new QuestionData.Numerical(List.of(new QuestionData.Numerical.NumAnswer(d("1"), new BigDecimal("1E-999999999"), d("1"), null)));
        assertThat(fields(QuestionType.NUMERICAL, hugeTol)).containsExactly("data.answers[0].tolerance");
        var longDigits = new QuestionData.Numerical(List.of(new QuestionData.Numerical.NumAnswer(new BigDecimal("1".repeat(31)), d("0"), d("1"), null)));
        assertThat(fields(QuestionType.NUMERICAL, longDigits)).containsExactly("data.answers[0].value");
        var ok = new QuestionData.Numerical(List.of(new QuestionData.Numerical.NumAnswer(new BigDecimal("1E+20"), d("0.00001"), d("1"), null)));
        assertThat(fields(QuestionType.NUMERICAL, ok)).isEmpty();
    }

    @Test
    void nullElementsAreFieldErrorsNotExceptions() {
        assertThat(fields(QuestionType.SINGLE_CHOICE, new QuestionData.Choice(java.util.Arrays.asList(opt("a", "A", "1"), null), false)))
                .contains("data.options[1]");
        assertThat(fields(QuestionType.SHORT_ANSWER, new QuestionData.ShortAnswer(java.util.Arrays.asList(null, null), false, false)))
                .contains("data.answers[0]");
        assertThat(fields(QuestionType.NUMERICAL, new QuestionData.Numerical(java.util.Arrays.asList((QuestionData.Numerical.NumAnswer) null))))
                .contains("data.answers[0]");
        assertThat(fields(QuestionType.MATCHING, new QuestionData.Matching(java.util.Arrays.asList(pair("1"), null), List.of())))
                .contains("data.pairs[1]");
        assertThat(fields(QuestionType.ORDERING, new QuestionData.Ordering(java.util.Arrays.asList(new QuestionData.Ordering.OrderItem("a", "A"), null))))
                .contains("data.items[1]");
    }

    @Test
    void trueFalseRequiresCorrect() {
        assertThat(fields(QuestionType.TRUE_FALSE, new QuestionData.TrueFalse(null, null, null))).containsExactly("data.correct");
    }
}
