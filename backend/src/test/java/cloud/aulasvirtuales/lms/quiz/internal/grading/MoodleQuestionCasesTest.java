package cloud.aulasvirtuales.lms.quiz.internal.grading;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Casos de referencia de Moodle (ids de {@code memory/knowledge/moodle/moodle-profundo-tipos-pregunta-comportamientos.md}, validados
 * en instancia real).
 *
 * <p>Descartados:
 * <ul>
 *   <li>MCS-02 conserva la fracción negativa de la opción elegida (-0,3333); aquí el tipo de una respuesta se acota a [0, 1] (spec §5).
 *   <li>N-08, N-10: la interpretación de «1,234.5» o «3,14» depende del idioma del usuario (separador de miles); la plataforma acepta
 *       coma o punto como decimal y rechaza todo separador de miles.
 *   <li>N-11..N-13: notación científica («1.5e2», «1.5x10^2»); no está en el alcance de la entrega.
 *   <li>N-T1..T3, C-*: tolerancia relativa/geométrica y preguntas calculadas; solo hay margen absoluto y no hay datasets.
 *   <li>NU-*: unidades y penalización por unidad; no existen unidades.
 *   <li>SA-16: normalización NFC del texto; se normaliza en NFD solo para ignorar tildes.
 *   <li>OR-03, OR-04..OR-10, OR-13..OR-15: modos de calificación de ordenar distintos de la posición absoluta; spec §5 fija uno.
 *   <li>OR-12: sin respuesta Moodle califica la baraja inicial; aquí la respuesta ausente vale 0.
 *   <li>TF-01..03 y SA-12: estado {@code gaveup} con fracción nula; aquí «sin responder» es fracción 0.
 *   <li>V-*, ICB-*, CBM, comportamientos y estadísticas: no son corrección de una respuesta.
 * </ul>
 */
class MoodleQuestionCasesTest {

    private static BigDecimal grade(QuestionType type, QuestionData data, Response response) {
        return Graders.fraction(type, data, response).orElseThrow();
    }

    private static QuestionData.ShortAnswer sa(boolean useCase, String... texts) {
        return new QuestionData.ShortAnswer(
                java.util.Arrays.stream(texts)
                        .map(t -> new QuestionData.ShortAnswer.Accepted(t, BigDecimal.ONE, null))
                        .toList(),
                useCase,
                false);
    }

    private static BigDecimal sa(QuestionData.ShortAnswer data, String response) {
        return grade(QuestionType.SHORT_ANSWER, data, new Response.Text(response));
    }

    @Test
    void sa02_caseIgnoredWhenUsecaseIsOff() {
        assertThat(sa(sa(false, "frog"), "FROG")).isEqualByComparingTo("1");
    }

    @Test
    void sa05_outerSpacesTrimmed() {
        assertThat(sa(sa(false, "frog"), "  frog  ")).isEqualByComparingTo("1");
    }

    @Test
    void sa06_sa07_caseSensitiveWhenUsecaseIsOn() {
        assertThat(sa(sa(true, "Frog"), "Frog")).isEqualByComparingTo("1");
        assertThat(sa(sa(true, "Frog"), "frog")).isEqualByComparingTo("0");
    }

    @Test
    void sa08_sa10_wildcardInTheMiddle() {
        var data = sa(false, "col*r");
        assertThat(sa(data, "color")).isEqualByComparingTo("1");
        assertThat(sa(data, "colour")).isEqualByComparingTo("1");
        assertThat(sa(data, "colours")).isEqualByComparingTo("0");
    }

    @Test
    void sa11_firstMatchWinsEvenIfALaterOneScoresHigher() {
        var data = new QuestionData.ShortAnswer(
                List.of(
                        new QuestionData.ShortAnswer.Accepted("fr*", new BigDecimal("0.5"), null),
                        new QuestionData.ShortAnswer.Accepted("frog", BigDecimal.ONE, null)),
                false,
                false);
        assertThat(sa(data, "frog")).isEqualByComparingTo("0.5");
    }

    @Test
    void sa13_zeroIsAGradableAnswer() {
        assertThat(sa(sa(false, "0"), "0")).isEqualByComparingTo("1");
    }

    @Test
    void sa14_sa15_escapedAsteriskIsLiteral() {
        var data = sa(false, "a\\*b");
        assertThat(sa(data, "a*b")).isEqualByComparingTo("1");
        assertThat(sa(data, "axb")).isEqualByComparingTo("0");
    }

    @Test
    void sa17_doubleAsteriskIsAWildcard() {
        assertThat(sa(sa(false, "a**b"), "axxb")).isEqualByComparingTo("1");
    }

    @Test
    void sa18_questionMarkIsNotAWildcard() {
        assertThat(sa(sa(false, "fr?g"), "frog")).isEqualByComparingTo("0");
    }

    @Test
    void sa_lonelyAsteriskAcceptsAnythingNonBlank() {
        assertThat(sa(sa(false, "*"), "cualquier cosa")).isEqualByComparingTo("1");
    }

    private static QuestionData.Choice multi() {
        // Tres correctas de 1/3 y una incorrecta de -1/3: forma habitual del multichoice de Moodle (fracción 33,33333 %).
        return new QuestionData.Choice(
                List.of(
                        new QuestionData.Choice.Option("a", "A", new BigDecimal("0.3333333"), null),
                        new QuestionData.Choice.Option("b", "B", new BigDecimal("0.3333333"), null),
                        new QuestionData.Choice.Option("c", "C", new BigDecimal("0.3333334"), null),
                        new QuestionData.Choice.Option("w", "W", new BigDecimal("-0.3333333"), null)),
                false);
    }

    @Test
    void mcm03_mcm04_multiClampsToZeroAndOne() {
        assertThat(grade(QuestionType.MULTI_CHOICE, multi(), new Response.Chosen(Set.of("w")))).isEqualByComparingTo("0");
        assertThat(grade(QuestionType.MULTI_CHOICE, multi(), new Response.Chosen(Set.of("a", "b", "c")))).isEqualByComparingTo("1");
    }

    @Test
    void mcm_multiWrongPickSubtractsFromPartialSum() {
        assertThat(grade(QuestionType.MULTI_CHOICE, multi(), new Response.Chosen(Set.of("a", "b", "w"))))
                .isEqualByComparingTo("0.3333333");
    }

    @Test
    void mcs05_noSelectionIsNotAnAnswer() {
        var single = new QuestionData.Choice(
                List.of(new QuestionData.Choice.Option("a", "A", BigDecimal.ONE, null), new QuestionData.Choice.Option("b", "B", BigDecimal.ZERO, null)),
                false);
        assertThat(grade(QuestionType.SINGLE_CHOICE, single, new Response.Chosen(Set.of()))).isEqualByComparingTo("0");
    }

    @Test
    void n09_decimalCommaIsReadAsDecimal() {
        var data = new QuestionData.Numerical(List.of(new QuestionData.Numerical.NumAnswer(new BigDecimal("3.14"), BigDecimal.ZERO, BigDecimal.ONE, null)));
        assertThat(grade(QuestionType.NUMERICAL, data, new Response.Text("3,14"))).isEqualByComparingTo("1");
    }

    @Test
    void nT_nominalToleranceBoundsAreInclusive() {
        // N-T2: respuesta 100 con margen 0,1 acepta 99,9 y 100,1.
        var data = new QuestionData.Numerical(List.of(new QuestionData.Numerical.NumAnswer(new BigDecimal("100"), new BigDecimal("0.1"), BigDecimal.ONE, null)));
        assertThat(grade(QuestionType.NUMERICAL, data, new Response.Text("99.9"))).isEqualByComparingTo("1");
        assertThat(grade(QuestionType.NUMERICAL, data, new Response.Text("100.1"))).isEqualByComparingTo("1");
        assertThat(grade(QuestionType.NUMERICAL, data, new Response.Text("100.11"))).isEqualByComparingTo("0");
        assertThat(grade(QuestionType.NUMERICAL, data, new Response.Text("99.89"))).isEqualByComparingTo("0");
    }

    @Test
    void m01_m06_matchingPartialCreditIgnoresDistractors() {
        var data = new QuestionData.Matching(
                List.of(
                        new QuestionData.Matching.Pair("1", "perro", "mamífero"),
                        new QuestionData.Matching.Pair("2", "rana", "anfibio"),
                        new QuestionData.Matching.Pair("3", "águila", "ave"),
                        new QuestionData.Matching.Pair("4", "trucha", "pez")),
                List.of("reptil"));
        var half = new Response.Matched(Map.of("1", "mamífero", "2", "reptil", "3", "ave", "4", "anfibio"));
        assertThat(grade(QuestionType.MATCHING, data, half)).isEqualByComparingTo("0.5");
        var all = new Response.Matched(Map.of("1", "mamífero", "2", "anfibio", "3", "ave", "4", "pez"));
        assertThat(grade(QuestionType.MATCHING, data, all)).isEqualByComparingTo("1");
    }

    @Test
    void or02_or11_orderingByAbsolutePosition() {
        var data = new QuestionData.Ordering(
                List.of("a", "b", "c", "d", "e", "f").stream()
                        .map(id -> new QuestionData.Ordering.OrderItem(id, id.toUpperCase()))
                        .toList());
        assertThat(grade(QuestionType.ORDERING, data, new Response.Ordered(List.of("a", "b", "d", "c", "e", "f"))))
                .isEqualTo(new BigDecimal("0.6666667")); // OR-02: 4/6
        assertThat(grade(QuestionType.ORDERING, data, new Response.Ordered(List.of("b", "c", "d", "e", "f", "a"))))
                .isEqualByComparingTo("0"); // OR-11
    }
}
