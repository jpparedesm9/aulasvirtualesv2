package cloud.aulasvirtuales.lms.certificate.internal.render;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.pdmodel.font.PDType0Font;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Encoger y partir textos largos para que no se salgan del papel (spec frente C §5.3). */
class FitTextTest {

    static final String NAME_120 = "María José Ñúñez de la Concepción Fernández-Villavicencio "
            + "Altamirano Peñaherrera y Echeverría Zúñiga de los Ríos Ordóñez";

    PDDocument doc;
    PDFont font;

    @BeforeEach
    void load() throws IOException {
        doc = new PDDocument();
        try (InputStream in = FitTextTest.class.getResourceAsStream("/fonts/NotoSerif-Italic.ttf")) {
            font = PDType0Font.load(doc, in);
        }
    }

    @AfterEach
    void close() throws IOException {
        doc.close();
    }

    @Test
    void longNameShrinksThenWraps() {
        assertThat(NAME_120).hasSize(120);
        // encoger: en una línea no cabe ni al mínimo, así que se queda en el mínimo
        assertThat(FitText.size(font, NAME_120, 640, 42, 24)).isEqualTo(24f);
        // partir: como mucho dos líneas y cada una cabe en el ancho
        List<String> atMin = FitText.lines(font, NAME_120, 640, 24, 2);
        assertThat(atMin).hasSizeBetween(1, 2);
        assertThat(atMin).allSatisfy(l -> assertThat(FitText.width(font, l, 24)).isLessThanOrEqualTo(640f));

        // los dos pasos juntos (como el nombre del certificado): parte en dos líneas y encoge lo justo para que entre entero
        FitText.Fitted fitted = FitText.fit(font, NAME_120, 640, 42, 24, 16, 2);
        assertThat(fitted.size()).isBetween(16f, 24f);
        assertThat(fitted.lines()).hasSize(2);
        assertThat(fitted.lines()).allSatisfy(l -> assertThat(FitText.width(font, l, fitted.size())).isLessThanOrEqualTo(640f));
        assertThat(String.join(" ", fitted.lines())).isEqualTo(NAME_120);
    }

    @Test
    void fitKeepsOneLineWhenItFits() {
        FitText.Fitted fitted = FitText.fit(font, "María José Fernández", 640, 42, 24, 16, 2);
        assertThat(fitted.size()).isEqualTo(42f);
        assertThat(fitted.lines()).containsExactly("María José Fernández");
    }

    @Test
    void shortTextKeepsTheMaximumSize() {
        assertThat(FitText.size(font, "Ana Pérez", 640, 42, 22)).isEqualTo(42f);
        assertThat(FitText.lines(font, "Ana Pérez", 640, 42, 2)).containsExactly("Ana Pérez");
    }

    @Test
    void mediumTextShrinksToFitOneLine() {
        String text = "María José Fernández-Villavicencio Altamirano";
        float size = FitText.size(font, text, 400, 42, 10);
        assertThat(size).isLessThan(42f).isGreaterThan(10f);
        assertThat(FitText.width(font, text, size)).isLessThanOrEqualTo(400f);
    }

    @Test
    void textBeyondTheLastLineIsCutWithAnEllipsis() {
        String text = (NAME_120 + " ").repeat(4).trim();
        List<String> lines = FitText.lines(font, text, 300, 12, 2);
        assertThat(lines).hasSize(2);
        assertThat(lines.get(1)).endsWith("…");
        assertThat(lines).allSatisfy(l -> assertThat(FitText.width(font, l, 12)).isLessThanOrEqualTo(300f));
    }

    @Test
    void aWordWiderThanTheLineIsBroken() {
        String word = "Supercalifragilisticoespialidoso".repeat(3);
        List<String> lines = FitText.lines(font, word, 120, 12, 5);
        assertThat(lines.size()).isGreaterThan(1);
        assertThat(String.join("", lines)).isEqualTo(word);
        assertThat(lines).allSatisfy(l -> assertThat(FitText.width(font, l, 12)).isLessThanOrEqualTo(120f));
    }

    @Test
    void printableReplacesWhatTheFontCannotDrawAndCollapsesSpaces() {
        assertThat(FitText.printable(font, "  Ana\n\tPérez  ")).isEqualTo("Ana Pérez");   // NFC y espacios
        assertThat(FitText.printable(font, "李 Ana")).isEqualTo("? Ana");
    }
}
