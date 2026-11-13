package cloud.aulasvirtuales.lms.quiz.internal.importing;

import static cloud.aulasvirtuales.lms.quiz.internal.grading.QuestionType.DESCRIPTION;
import static cloud.aulasvirtuales.lms.quiz.internal.grading.QuestionType.ESSAY;
import static cloud.aulasvirtuales.lms.quiz.internal.grading.QuestionType.MATCHING;
import static cloud.aulasvirtuales.lms.quiz.internal.grading.QuestionType.MULTI_CHOICE;
import static cloud.aulasvirtuales.lms.quiz.internal.grading.QuestionType.NUMERICAL;
import static cloud.aulasvirtuales.lms.quiz.internal.grading.QuestionType.SHORT_ANSWER;
import static cloud.aulasvirtuales.lms.quiz.internal.grading.QuestionType.SINGLE_CHOICE;
import static cloud.aulasvirtuales.lms.quiz.internal.grading.QuestionType.TRUE_FALSE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import cloud.aulasvirtuales.lms.quiz.internal.grading.QuestionData;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** GIFT de Moodle: cada tipo, título, comentarios, categorías, escapes, retroalimentación, fracciones y BOM. */
class GiftParserTest {

    static byte[] fixture(String name) {
        try (InputStream in = GiftParserTest.class.getResourceAsStream("/quiz/import/" + name)) {
            assertThat(in).as(name).isNotNull();
            return in.readAllBytes();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static List<ImportedQuestion> parse(String gift) {
        return GiftParser.parse(gift.getBytes(StandardCharsets.UTF_8));
    }

    private static ImportedQuestion one(String gift) {
        List<ImportedQuestion> qs = parse(gift);
        assertThat(qs).hasSize(1);
        return qs.getFirst();
    }

    static void fileInvalid(Runnable r, String reason) {
        assertThatThrownBy(r::run).isInstanceOfSatisfying(DomainException.class, e -> {
            assertThat(e.code()).isEqualTo(ErrorCode.IMPORT_FILE_INVALID);
            assertThat(e.properties()).containsEntry("reason", reason);
        });
    }

    private static BigDecimal bd(String s) { return new BigDecimal(s); }

    @Test
    void everySupportedTypeOfTheFixture() {
        List<ImportedQuestion> qs = GiftParser.parse(fixture("todos-los-tipos.gift"));
        assertThat(qs).extracting(ImportedQuestion::type)
                .containsExactly(SINGLE_CHOICE, MULTI_CHOICE, TRUE_FALSE, SHORT_ANSWER, NUMERICAL, MATCHING, ESSAY, DESCRIPTION, MULTI_CHOICE);
        assertThat(qs).allSatisfy(q -> assertThat(q.skipReason()).as(q.name()).isNull());
        assertThat(qs).noneMatch(ImportedQuestion::simplified);
        assertThat(qs).extracting(ImportedQuestion::index).containsExactly(1, 2, 3, 4, 5, 6, 7, 8, 9);
        assertThat(qs).extracting(ImportedQuestion::name).containsExactly("Mitad de ocho", "Primos", "Capital", "Capital escrita", "Pi",
                "Emparejar", "Ensayo", "Aviso", "Tercios");
        assertThat(qs).extracting(ImportedQuestion::category).containsExactly("Unidad 1 / Fracciones", "Unidad 1 / Fracciones",
                "Unidad 1 / Fracciones", "Unidad 1 / Fracciones", "Unidad 1 / Fracciones", "Unidad 1 / Fracciones", "Unidad 1 / Fracciones",
                "Unidad 1 / Fracciones", "Unidad 2");

        ImportedQuestion single = qs.get(0);
        assertThat(single.textMd()).isEqualTo("¿Cuánto es la mitad de 8?");
        assertThat(single.defaultPoints()).isEqualByComparingTo("1");
        var options = ((QuestionData.Choice) single.data()).options();
        assertThat(options).extracting(QuestionData.Choice.Option::text).containsExactly("4", "16", "2");
        assertThat(options).extracting(QuestionData.Choice.Option::fraction).usingElementComparator(BigDecimal::compareTo)
                .containsExactly(bd("1"), bd("0"), bd("0"));
        assertThat(options).extracting(QuestionData.Choice.Option::feedbackMd).containsExactly("¡Bien!", "No: eso es el doble.", null);
        Set<String> ids = new HashSet<>();
        options.forEach(o -> assertThat(ids.add(o.id())).as("id único y no vacío").isTrue());
        assertThat(ids).allMatch(id -> !id.isBlank());

        var primes = ((QuestionData.Choice) qs.get(1).data()).options();
        assertThat(primes).extracting(QuestionData.Choice.Option::fraction).usingElementComparator(BigDecimal::compareTo)
                .containsExactly(bd("0.5"), bd("0.5"), bd("-1"));

        var tf = (QuestionData.TrueFalse) qs.get(2).data();
        assertThat(tf.correct()).isTrue();
        assertThat(tf.feedbackTrueMd()).isEqualTo("Correcto");
        assertThat(tf.feedbackFalseMd()).isEqualTo("Revisa el mapa");

        var sa = (QuestionData.ShortAnswer) qs.get(3).data();
        assertThat(sa.caseSensitive()).isFalse();
        assertThat(sa.answers()).extracting(QuestionData.ShortAnswer.Accepted::text).containsExactly("Quito", "San Francisco de Quito");
        assertThat(sa.answers()).extracting(QuestionData.ShortAnswer.Accepted::fraction).usingElementComparator(BigDecimal::compareTo)
                .containsExactly(bd("1"), bd("0.5"));

        var num = ((QuestionData.Numerical) qs.get(4).data()).answers();
        assertThat(num).hasSize(1);
        assertThat(num.getFirst().value()).isEqualByComparingTo("3.14");
        assertThat(num.getFirst().tolerance()).isEqualByComparingTo("0.01");
        assertThat(num.getFirst().fraction()).isEqualByComparingTo("1");

        var matching = (QuestionData.Matching) qs.get(5).data();
        assertThat(matching.pairs()).extracting(QuestionData.Matching.Pair::prompt).containsExactly("Ecuador", "Perú", "Chile");
        assertThat(matching.pairs()).extracting(QuestionData.Matching.Pair::answer).containsExactly("Quito", "Lima", "Santiago");
        assertThat(matching.distractors()).isEmpty();

        assertThat(qs.get(6).data()).isEqualTo(new QuestionData.Essay(null, null, null));
        assertThat(qs.get(7).data()).isEqualTo(new QuestionData.Description());
        assertThat(qs.get(7).textMd()).isEqualTo("Lee con atención las preguntas siguientes.");
        assertThat(qs.get(7).defaultPoints()).isEqualByComparingTo("0");

        ImportedQuestion thirds = qs.get(8);
        var third = ((QuestionData.Choice) thirds.data()).options();
        assertThat(third).extracting(QuestionData.Choice.Option::fraction).usingElementComparator(BigDecimal::compareTo)
                .containsExactly(bd("0.3333333"), bd("0.3333333"), bd("0.3333333"), bd("-1"));
        assertThat(third.get(3).feedbackMd()).isEqualTo("Diez no es múltiplo de tres.");
        assertThat(thirds.generalFeedbackMd()).isEqualTo("Los múltiplos de 3 se dividen exactamente para 3.");
    }

    @Test
    void theReportOfTheFixture() {
        ImportReport report = ImportReport.of("GIFT", GiftParser.parse(fixture("todos-los-tipos.gift")));
        assertThat(report.total()).isEqualTo(9);
        assertThat(report.byType()).containsEntry(MULTI_CHOICE, 2).containsEntry(SINGLE_CHOICE, 1).containsEntry(DESCRIPTION, 1)
                .hasSize(8);
        assertThat(report.categories()).containsExactly("Unidad 1 / Fracciones", "Unidad 2");
        assertThat(report.skipped()).isEmpty();
        assertThat(report.simplified()).isEmpty();
    }

    @Test
    void escapesCommentsAndBom() {
        byte[] raw = fixture("escapes.gift");
        assertThat(raw[0]).isEqualTo((byte) 0xEF);   // el archivo de prueba sí lleva BOM
        List<ImportedQuestion> qs = GiftParser.parse(raw);
        assertThat(qs).hasSize(3);

        ImportedQuestion first = qs.getFirst();
        assertThat(first.name()).isEqualTo("Escapes: uno");
        assertThat(first.textMd()).isEqualTo("¿Es 2 = 2? Usa {llaves}, ~ y # sin miedo.");
        var options = ((QuestionData.Choice) first.data()).options();
        assertThat(first.type()).isEqualTo(SINGLE_CHOICE);
        assertThat(options).extracting(QuestionData.Choice.Option::text).containsExactly("sí = cierto", "no ~ falso");
        assertThat(options.getFirst().feedbackMd()).isEqualTo("Correcto: así es.");

        ImportedQuestion link = qs.get(1);
        assertThat(link.textMd()).isEqualTo("Visita http://ejemplo.com/ruta // esto no es un comentario");
        assertThat(link.type()).isEqualTo(TRUE_FALSE);

        ImportedQuestion third = qs.get(2);
        assertThat(third.name()).isEqualTo("Año y niño");
        assertThat(third.textMd()).isEqualTo("¿Cuántas eñes hay en «niño»?");
        assertThat(((QuestionData.Numerical) third.data()).answers().getFirst().value()).isEqualByComparingTo("1");
    }

    @Test
    void numericalRangesAndSeveralAnswers() {
        var range = ((QuestionData.Numerical) one("::R::Un número del 1 al 5 {#1..5}").data()).answers().getFirst();
        assertThat(range.value()).isEqualByComparingTo("3");
        assertThat(range.tolerance()).isEqualByComparingTo("2");
        var several = ((QuestionData.Numerical) one("::P::π {#=3.14:0.01 #bien =%50%3.1:0.1 #casi}").data()).answers();
        assertThat(several).hasSize(2);
        assertThat(several.get(1).fraction()).isEqualByComparingTo("0.5");
        assertThat(several.get(1).tolerance()).isEqualByComparingTo("0.1");
        assertThat(several.getFirst().feedbackMd()).isEqualTo("bien");
    }

    @Test
    void textAfterTheAnswersIsAMissingWord() {
        ImportedQuestion q = one("El sol sale por el {=este ~oeste} cada día.");
        assertThat(q.type()).isEqualTo(SINGLE_CHOICE);
        assertThat(q.textMd()).isEqualTo("El sol sale por el _____ cada día.");
        assertThat(q.name()).isEqualTo("El sol sale por el _____ cada día.");
    }

    @Test
    void matchingWithDistractorAndShortAnswerAndFormats() {
        var m = (QuestionData.Matching) one("Empareja {=a -> 1 =b -> 2 = -> 3}").data();
        assertThat(m.pairs()).hasSize(2);
        assertThat(m.distractors()).containsExactly("3");

        ImportedQuestion html = one("::H::[html]<p>Hola <b>mundo</b> &aacute;</p>{T}");
        assertThat(html.textMd()).isEqualTo("Hola **mundo** á");
        ImportedQuestion md = one("::M::[markdown]Hola **mundo**{F}");
        assertThat(md.textMd()).isEqualTo("Hola **mundo**");
        assertThat(((QuestionData.TrueFalse) md.data()).correct()).isFalse();
        ImportedQuestion lines = one("::L::Línea uno\\nLínea dos {TRUE}");
        assertThat(lines.textMd()).isEqualTo("Línea uno\nLínea dos");
    }

    @Test
    void invalidAndEmptyQuestionsAreSkippedWithTheirReason() {
        List<ImportedQuestion> qs = parse("""
                ::Sin correcta::Elige {~uno ~dos}

                ::Vacía::{T}

                ::Buena::Bien {T}
                """);
        assertThat(qs).extracting(ImportedQuestion::skipReason).containsExactly("invalid:data.options", "empty", null);
        ImportReport report = ImportReport.of("GIFT", qs);
        assertThat(report.total()).isEqualTo(3);
        assertThat(report.skipped()).containsExactly(new ImportReport.Skipped(1, "Sin correcta", "invalid:data.options"),
                new ImportReport.Skipped(2, "Vacía", "empty"));
        assertThat(report.byType()).containsExactly(java.util.Map.entry(TRUE_FALSE, 1));
    }

    @Test
    void anUnterminatedBraceIsSkippedNotAnError() {
        List<ImportedQuestion> qs = parse("::Rota::Elige {=a ~b\n\n::Buena::Bien {T}");
        assertThat(qs).extracting(ImportedQuestion::skipReason).containsExactly("invalid:data", null);
        assertThat(qs.getFirst().name()).isEqualTo("Rota");
    }

    @Test
    void aBackslashIsEscapedToo() {
        ImportedQuestion q = one("::Ruta\\\\::C:\\\\temp\\\\\\= raíz {=sí}");
        assertThat(q.name()).isEqualTo("Ruta\\");
        assertThat(q.textMd()).isEqualTo("C:\\temp\\= raíz");
    }

    @Test
    void sixthsFromMoodleImport() {
        ImportedQuestion q = one("::Sextos::Marca los seis. {~%16.66667%a ~%16.66667%b ~%16.66667%c ~%16.66667%d ~%16.66667%e "
                + "~%16.66667%f ~%-100%g}");
        assertThat(q.skipReason()).isNull();
        assertThat(q.type()).isEqualTo(MULTI_CHOICE);
    }

    @Test
    void thousandsOfAnswersStayBounded() {
        String gift = "::Muchas::Elige {=a" + " ~b".repeat(2_000_000) + "}";
        ImportedQuestion q = assertTimeoutPreemptively(Duration.ofSeconds(5), () -> one(gift));
        assertThat(q.skipReason()).isEqualTo("invalid:data.options");
        assertThat(((QuestionData.Choice) q.data()).options()).hasSize(GiftParser.MAX_ITEMS);
    }

    @Test
    void fileLimitsAndEncoding() {
        StringBuilder many = new StringBuilder();
        for (int i = 0; i <= 2000; i++) many.append("Texto ").append(i).append("\n\n");
        fileInvalid(() -> parse(many.toString()), "too-many-questions");
        fileInvalid(() -> GiftParser.parse(new byte[]{'H', 'o', 'l', (byte) 0xE1, ' ', '{', 'T', '}'}), "quiz-not-utf8");
        fileInvalid(() -> parse("// solo un comentario\n\n"), "no-questions");
    }
}
