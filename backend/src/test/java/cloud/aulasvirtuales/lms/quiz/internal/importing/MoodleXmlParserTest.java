package cloud.aulasvirtuales.lms.quiz.internal.importing;

import static cloud.aulasvirtuales.lms.quiz.internal.grading.QuestionType.DESCRIPTION;
import static cloud.aulasvirtuales.lms.quiz.internal.grading.QuestionType.ESSAY;
import static cloud.aulasvirtuales.lms.quiz.internal.grading.QuestionType.MATCHING;
import static cloud.aulasvirtuales.lms.quiz.internal.grading.QuestionType.MULTI_CHOICE;
import static cloud.aulasvirtuales.lms.quiz.internal.grading.QuestionType.NUMERICAL;
import static cloud.aulasvirtuales.lms.quiz.internal.grading.QuestionType.ORDERING;
import static cloud.aulasvirtuales.lms.quiz.internal.grading.QuestionType.SHORT_ANSWER;
import static cloud.aulasvirtuales.lms.quiz.internal.grading.QuestionType.SINGLE_CHOICE;
import static cloud.aulasvirtuales.lms.quiz.internal.grading.QuestionType.TRUE_FALSE;
import static cloud.aulasvirtuales.lms.quiz.internal.importing.GiftParserTest.fileInvalid;
import static cloud.aulasvirtuales.lms.quiz.internal.importing.GiftParserTest.fixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import cloud.aulasvirtuales.lms.quiz.internal.grading.QuestionData;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Moodle XML: cada tipo soportado, los no soportados con su informe exacto, entidades, imágenes en base64, categorías y XXE. */
class MoodleXmlParserTest {

    private static final String PNG_B64 = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNkYPhfDwAChwGA60e6kgAAAABJRU5ErkJggg==";

    private static List<ImportedQuestion> parse(String xml) {
        return MoodleXmlParser.parse(xml.getBytes(StandardCharsets.UTF_8));
    }

    private static String quiz(String questions) {
        return "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<quiz>\n" + questions + "\n</quiz>\n";
    }

    private static String trueFalse(String name, String grade, String textAndFiles) {
        return """
                <question type="truefalse">
                  <name><text>%s</text></name>
                  <questiontext format="html">%s</questiontext>
                  <defaultgrade>%s</defaultgrade>
                  <answer fraction="100"><text>true</text><feedback><text></text></feedback></answer>
                  <answer fraction="0"><text>false</text><feedback><text></text></feedback></answer>
                </question>""".formatted(name, textAndFiles, grade);
    }

    private static BigDecimal bd(String s) { return new BigDecimal(s); }

    @Test
    void everySupportedType() {
        List<ImportedQuestion> qs = MoodleXmlParser.parse(fixture("todos-los-tipos.xml"));
        assertThat(qs).extracting(ImportedQuestion::type).containsExactly(SINGLE_CHOICE, MULTI_CHOICE, TRUE_FALSE, SHORT_ANSWER, NUMERICAL,
                NUMERICAL, MATCHING, ORDERING, ESSAY, DESCRIPTION);
        assertThat(qs).allSatisfy(q -> assertThat(q.skipReason()).as(q.name()).isNull());
        assertThat(qs).extracting(ImportedQuestion::category).containsExactly("Unidad 1 / Fracciones", "Unidad 1 / Fracciones",
                "Unidad 1 / Fracciones", "Unidad 1 / Fracciones", "Unidad 1 / Fracciones", "Unidad 1 / Fracciones", "Unidad 1 / Fracciones",
                "Unidad 1 / Fracciones", "Unidad 1 / Fracciones", "Unidad 2");

        ImportedQuestion half = qs.get(0);
        assertThat(half.name()).isEqualTo("Mitad de ocho");
        assertThat(half.textMd()).isEqualTo("¿Cuánto es **la mitad** de 8?");
        assertThat(half.generalFeedbackMd()).isEqualTo("La mitad es dividir para *dos*.");
        assertThat(half.defaultPoints()).isEqualByComparingTo("2.5");
        assertThat(half.simplified()).isFalse();
        assertThat(half.images()).hasSize(1);
        assertThat(half.images().getFirst().filename()).isEqualTo("figura uno.png");
        assertThat(half.images().getFirst().contentType()).isEqualTo("image/png");
        assertThat(half.images().getFirst().bytes()).isEqualTo(Base64.getDecoder().decode(PNG_B64));
        var choice = (QuestionData.Choice) half.data();
        assertThat(choice.shuffle()).isTrue();
        assertThat(choice.options()).extracting(QuestionData.Choice.Option::text).containsExactly("4", "16");
        assertThat(choice.options()).extracting(QuestionData.Choice.Option::fraction).usingElementComparator(BigDecimal::compareTo)
                .containsExactly(bd("1"), bd("0"));
        assertThat(choice.options()).extracting(QuestionData.Choice.Option::feedbackMd).containsExactly("¡Bien!", null);

        var multiples = (QuestionData.Choice) qs.get(1).data();
        assertThat(multiples.shuffle()).isFalse();
        assertThat(multiples.options()).extracting(QuestionData.Choice.Option::fraction).usingElementComparator(BigDecimal::compareTo)
                .containsExactly(bd("0.3333333"), bd("0.3333333"), bd("0.3333333"), bd("-1"));

        var tf = (QuestionData.TrueFalse) qs.get(2).data();
        assertThat(tf).isEqualTo(new QuestionData.TrueFalse(true, "Correcto", "Revisa el mapa"));

        var sa = (QuestionData.ShortAnswer) qs.get(3).data();
        assertThat(sa.caseSensitive()).isTrue();
        assertThat(sa.ignoreAccents()).isFalse();
        assertThat(sa.answers()).extracting(QuestionData.ShortAnswer.Accepted::text).containsExactly("Quito", "San Francisco de Quito");
        assertThat(sa.answers()).extracting(QuestionData.ShortAnswer.Accepted::fraction).usingElementComparator(BigDecimal::compareTo)
                .containsExactly(bd("1"), bd("0.5"));

        var pi = ((QuestionData.Numerical) qs.get(4).data()).answers().getFirst();
        assertThat(pi.value()).isEqualByComparingTo("3.14");
        assertThat(pi.tolerance()).isEqualByComparingTo("0.01");
        assertThat(pi.feedbackMd()).isEqualTo("Bien");
        assertThat(qs.get(4).simplified()).isFalse();
        assertThat(qs.get(5).simplified()).as("numérica con unidades").isTrue();
        assertThat(((QuestionData.Numerical) qs.get(5).data()).answers().getFirst().value()).isEqualByComparingTo("1000");

        var matching = (QuestionData.Matching) qs.get(6).data();
        assertThat(matching.pairs()).extracting(QuestionData.Matching.Pair::prompt).containsExactly("Ecuador", "Perú");
        assertThat(matching.pairs()).extracting(QuestionData.Matching.Pair::answer).containsExactly("Quito", "Lima");
        assertThat(matching.distractors()).containsExactly("Bogotá");
        assertThat(qs.get(6).defaultPoints()).isEqualByComparingTo("3");

        var ordering = (QuestionData.Ordering) qs.get(7).data();
        assertThat(ordering.items()).extracting(QuestionData.Ordering.OrderItem::text).containsExactly("uno", "dos", "tres");

        assertThat(qs.get(8).data()).isEqualTo(new QuestionData.Essay(10, 500, "Menciona la **luz**."));
        assertThat(qs.get(8).simplified()).as("ensayo con adjuntos").isTrue();
        assertThat(qs.get(8).defaultPoints()).isEqualByComparingTo("10");

        assertThat(qs.get(9).textMd()).isEqualTo("Lee con atención:\n\n- uno\n- dos");
        assertThat(qs.get(9).defaultPoints()).isEqualByComparingTo("0");
    }

    @Test
    void theReportOfEverySupportedType() {
        ImportReport report = ImportReport.of("XML", MoodleXmlParser.parse(fixture("todos-los-tipos.xml")));
        assertThat(report.format()).isEqualTo("XML");
        assertThat(report.total()).isEqualTo(10);
        assertThat(report.byType()).containsEntry(NUMERICAL, 2).containsEntry(ORDERING, 1).hasSize(9);
        assertThat(report.categories()).containsExactly("Unidad 1 / Fracciones", "Unidad 2");
        assertThat(report.skipped()).isEmpty();
        assertThat(report.simplified()).containsExactly(new ImportReport.Simplified(6, "Distancia"), new ImportReport.Simplified(9, "Fotosíntesis"));
    }

    @Test
    void unsupportedTypesAreSkippedExactly() {
        ImportReport report = ImportReport.of("XML", MoodleXmlParser.parse(fixture("no-soportados.xml")));
        assertThat(report.total()).isEqualTo(2);
        assertThat(report.byType()).isEmpty();
        assertThat(report.categories()).isEmpty();
        assertThat(report.simplified()).isEmpty();
        assertThat(report.skipped()).containsExactly(new ImportReport.Skipped(1, "Área calculada", "unsupportedType:calculated"),
                new ImportReport.Skipped(2, "Cloze", "unsupportedType:multianswer"));
    }

    @Test
    void entitiesAndEnieArriveIntact() {
        List<ImportedQuestion> qs = MoodleXmlParser.parse(fixture("entidades.xml"));
        assertThat(qs).hasSize(2);
        ImportedQuestion nandu = qs.getFirst();
        assertThat(nandu.name()).isEqualTo("El Ñandú corre");
        assertThat(nandu.textMd()).isEqualTo("El **Ñandú** es un ave de Sudamérica & corre más rápido que el «emú».");
        assertThat(nandu.data()).isEqualTo(new QuestionData.TrueFalse(false, null, "El ñandú no es el más rápido."));

        ImportedQuestion enie = qs.get(1);
        assertThat(enie.name()).isEqualTo("Letra eñe");
        assertThat(enie.textMd()).isEqualTo("¿Cómo se llama la letra ñ? Año y niño.");
        var sa = (QuestionData.ShortAnswer) enie.data();
        assertThat(sa.caseSensitive()).isFalse();
        assertThat(sa.answers().getFirst().text()).isEqualTo("eñe");
    }

    @Test
    void imagesBeyondFiveOrUnusableAreSimplified() {
        StringBuilder text = new StringBuilder("<text><![CDATA[<p>Seis figuras");
        StringBuilder files = new StringBuilder();
        for (int i = 1; i <= 6; i++) {
            text.append("<img src=\"@@PLUGINFILE@@/f").append(i).append(".png\">");
            files.append("<file name=\"f").append(i).append(".png\" path=\"/\" encoding=\"base64\">").append(PNG_B64).append("</file>");
        }
        text.append("</p>]]></text>");
        ImportedQuestion six = parse(quiz(trueFalse("Seis", "1", text + files.toString()))).getFirst();
        assertThat(six.images()).extracting(ImportedQuestion.Image::filename).containsExactly("f1.png", "f2.png", "f3.png", "f4.png", "f5.png");
        assertThat(six.simplified()).isTrue();
        assertThat(six.skipReason()).isNull();

        String svg = "<text><![CDATA[<p>Vector <img src=\"@@PLUGINFILE@@/v.svg\"> y falta <img src=\"@@PLUGINFILE@@/nada.png\"></p>]]></text>"
                + "<file name=\"v.svg\" path=\"/\" encoding=\"base64\">PHN2Zy8+</file>";
        ImportedQuestion vector = parse(quiz(trueFalse("Vector", "1", svg))).getFirst();
        assertThat(vector.images()).isEmpty();
        assertThat(vector.simplified()).isTrue();
        assertThat(vector.textMd()).isEqualTo("Vector y falta");
    }

    @Test
    void imagesArePairedByFolderAndNameAndTheirNamesMayBeEncoded() {
        String gif = Base64.getEncoder().encodeToString("GIF89a".getBytes(StandardCharsets.UTF_8));
        String text = "<text><![CDATA[<p>Dos con el mismo nombre <img src=\"@@PLUGINFILE@@/b/f.png\"> <img src=\"@@PLUGINFILE@@/f.png\">"
                + " y con espacio <img src=\"@@PLUGINFILE@@/mi%20foto.png\"></p>]]></text>"
                + "<file name=\"f.png\" path=\"/\" encoding=\"base64\">" + PNG_B64 + "</file>"
                + "<file name=\"f.png\" path=\"/b/\" encoding=\"base64\">" + gif + "</file>"
                + "<file name=\"mi foto.png\" path=\"/\" encoding=\"base64\">" + PNG_B64 + "</file>";
        ImportedQuestion q = parse(quiz(trueFalse("Carpetas", "1", text))).getFirst();
        assertThat(q.images()).extracting(ImportedQuestion.Image::filename).containsExactly("f.png", "f.png", "mi foto.png");
        assertThat(new String(q.images().getFirst().bytes(), StandardCharsets.UTF_8)).isEqualTo("GIF89a");   // la de /b/
        assertThat(q.images().get(1).bytes()).isEqualTo(Base64.getDecoder().decode(PNG_B64));                // la de /
        assertThat(q.simplified()).isFalse();
    }

    @Test
    void aMatchingWithMoreSubquestionsThanTheCapIsReportedAsSkipped() {
        StringBuilder subs = new StringBuilder();
        for (int i = 1; i <= 20; i++) {
            subs.append("<subquestion format=\"html\"><text>P").append(i).append("</text><answer><text>R").append(i).append("</text></answer></subquestion>");
        }
        for (int i = 1; i <= 13; i++) {
            subs.append("<subquestion format=\"html\"><text></text><answer><text>D").append(i).append("</text></answer></subquestion>");
        }
        String xml = quiz("""
                <question type="matching">
                  <name><text>Muchas</text></name>
                  <questiontext format="html"><text>Empareja</text></questiontext>
                  %s
                </question>""".formatted(subs));
        ImportedQuestion q = parse(xml).getFirst();
        assertThat(q.importable()).isFalse();
        assertThat(q.skipReason()).startsWith("invalid:data.");
    }

    @Test
    void defaultGradeIsRoundedAndChecked() {
        List<ImportedQuestion> qs = parse(quiz(trueFalse("Redondeo", "1.255", "<text>Uno</text>") + trueFalse("Cero", "0", "<text>Dos</text>")
                + trueFalse("Mucho", "150", "<text>Tres</text>") + trueFalse("Sin nombre", "1", "<text>Cuatro</text>").replace("Sin nombre", "")));
        assertThat(qs.getFirst().defaultPoints()).isEqualByComparingTo("1.26");
        assertThat(qs.getFirst().skipReason()).isNull();
        assertThat(qs.get(1).skipReason()).isEqualTo("invalid:defaultPoints");
        assertThat(qs.get(2).skipReason()).isEqualTo("invalid:defaultPoints");
        assertThat(qs.get(3).name()).as("sin nombre: el comienzo del enunciado").isEqualTo("Cuatro");
    }

    @Test
    void emptyQuestionAndUnknownTypes() {
        List<ImportedQuestion> qs = parse(quiz(trueFalse("Vacía", "1", "<text><![CDATA[<p>&nbsp;</p>]]></text>")
                + "<question type=\"random\"><name><text>Al azar</text></name><questiontext><text>0</text></questiontext></question>"
                + "<question type=\"ddwtos\"><name><text>Arrastrar</text></name><questiontext><text>x</text></questiontext></question>"));
        assertThat(qs).extracting(ImportedQuestion::skipReason).containsExactly("empty", "unsupportedType:random", "unsupportedType:ddwtos");
    }

    @Test
    void externalEntitiesAndDoctypesAreRejected() {
        String xxe = """
                <?xml version="1.0" encoding="UTF-8"?>
                <!DOCTYPE quiz [<!ENTITY xxe SYSTEM "file:///etc/passwd">]>
                <quiz><question type="description"><name><text>&xxe;</text></name>
                <questiontext><text>Hola</text></questiontext></question></quiz>""";
        fileInvalid(() -> parse(xxe), "invalid-xml");
        String bomb = """
                <?xml version="1.0"?>
                <!DOCTYPE quiz [<!ENTITY a "aaaaaaaaaa"><!ENTITY b "&a;&a;&a;&a;&a;&a;&a;&a;&a;&a;">]>
                <quiz><question type="description"><name><text>&b;</text></name><questiontext><text>x</text></questiontext></question></quiz>""";
        fileInvalid(() -> parse(bomb), "invalid-xml");
    }

    @Test
    void sixthsFromMoodleImport() {
        StringBuilder answers = new StringBuilder();
        for (int i = 0; i < 6; i++) answers.append("<answer fraction=\"16.66667\"><text>o").append(i).append("</text></answer>");
        answers.append("<answer fraction=\"-100\"><text>mal</text></answer>");
        ImportedQuestion q = parse(quiz("""
                <question type="multichoice"><name><text>Sextos</text></name>
                <questiontext format="html"><text>Marca los seis</text></questiontext>
                <single>false</single>%s</question>""".formatted(answers))).getFirst();
        assertThat(q.skipReason()).isNull();
        assertThat(q.type()).isEqualTo(MULTI_CHOICE);
    }

    @Test
    void hugeOrDeepTreesAreRejectedQuickly() {
        String broad = quiz("<a/>".repeat(2_500_000));
        assertTimeoutPreemptively(Duration.ofSeconds(10), () -> fileInvalid(() -> parse(broad), "too-complex"));
        String junkInside = quiz("<question type=\"description\"><name><text>J</text></name><questiontext><text>x</text></questiontext>"
                + "<junk>" + "<b/>".repeat(300_000) + "</junk></question>");
        assertTimeoutPreemptively(Duration.ofSeconds(10), () -> fileInvalid(() -> parse(junkInside), "too-complex"));
        String deep = quiz("<a>".repeat(100_000) + "</a>".repeat(100_000));
        assertTimeoutPreemptively(Duration.ofSeconds(10), () -> fileInvalid(() -> parse(deep), "invalid-xml"));
        StringBuilder answers = new StringBuilder();
        for (int i = 0; i < 1000; i++) answers.append("<answer fraction=\"0\"><text>o").append(i).append("</text></answer>");
        ImportedQuestion many = parse(quiz("""
                <question type="multichoice"><name><text>Mil</text></name><questiontext><text>Elige</text></questiontext>
                <answer fraction="100"><text>bien</text></answer>%s</question>""".formatted(answers))).getFirst();
        assertThat(many.skipReason()).isEqualTo("invalid:data.options");
        assertThat(((QuestionData.Choice) many.data()).options()).hasSize(MoodleXmlParser.MAX_ITEMS);
    }

    @Test
    void brokenFilesAndLimits() {
        fileInvalid(() -> parse("<quiz><question type=\"truefalse\">"), "invalid-xml");
        fileInvalid(() -> parse("<html><body>no</body></html>"), "invalid-xml");
        fileInvalid(() -> parse(quiz("")), "no-questions");
        StringBuilder many = new StringBuilder();
        for (int i = 0; i <= 2000; i++) {
            many.append("<question type=\"description\"><name><text>D").append(i).append("</text></name><questiontext><text>x</text></questiontext></question>");
        }
        fileInvalid(() -> parse(quiz(many.toString())), "too-many-questions");
        byte[] bom = ("\uFEFF" + quiz(trueFalse("Con BOM", "1", "<text>Sí</text>"))).getBytes(StandardCharsets.UTF_8);
        assertThat(MoodleXmlParser.parse(bom)).extracting(ImportedQuestion::name).containsExactly("Con BOM");
    }
}
