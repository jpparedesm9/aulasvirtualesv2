package cloud.aulasvirtuales.lms.gradebook.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import cloud.aulasvirtuales.lms.gradebook.internal.GradebookCsv.Line;
import cloud.aulasvirtuales.lms.gradebook.internal.GradebookCsv.Parsed;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;

/** El lector del CSV de la importación en aislamiento: coste lineal, campos entre comillas en varias líneas y comillas sin cerrar. */
class GradebookCsvParseTest {

    /** Antes, cada comilla de una celda sin comillas copiaba la celda entera: 2 MiB de comillas tardaban decenas de segundos. */
    @Test
    void aLongRunOfQuotesIsReadInLinearTime() {
        String body = "usuario;Lección\r\nalumna;x" + "\"".repeat(GradebookCsv.MAX_BYTES - 40) + "\r\n";
        assertThat(body.getBytes(StandardCharsets.UTF_8).length).isLessThanOrEqualTo(GradebookCsv.MAX_BYTES);
        Parsed p = assertTimeoutPreemptively(Duration.ofSeconds(3), () -> GradebookCsv.parse(body.getBytes(StandardCharsets.UTF_8)));
        assertThat(p.rows()).hasSize(1);
        assertThat(p.rows().get(0).cells().get(1)).startsWith("x\"\"");

        String header = "x" + "\"".repeat(GradebookCsv.MAX_BYTES - 40) + ";usuario\r\n";             // también en la cabecera
        assertTimeoutPreemptively(Duration.ofSeconds(3), () -> GradebookCsv.parse(header.getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void aQuotedFieldMayContinueOnTheNextLinesAndCannotInjectARow() {
        String csv = "usuario;Nombre;Lección\r\nalumna;\"Ana\r\nalumno2;;5\";8\r\n\r\nalumno2;Beto;6\r\n";
        List<Line> rows = GradebookCsv.parse(csv.getBytes(StandardCharsets.UTF_8)).rows();
        assertThat(rows).extracting(Line::line).containsExactly(2, 5);
        assertThat(rows.get(0).cells()).containsExactly("alumna", "Ana\nalumno2;;5", "8");
        assertThat(rows.get(1).cells()).containsExactly("alumno2", "Beto", "6");
    }

    @Test
    void aQuoteThatNeverClosesIsAnErrorOfItsOwnLineOnly() {
        String csv = "usuario;Lección\r\nalumna;\"8\r\nalumno2;7\r\n";
        List<Line> rows = GradebookCsv.parse(csv.getBytes(StandardCharsets.UTF_8)).rows();
        assertThat(rows).extracting(Line::line).containsExactly(2, 3);
        assertThat(rows.get(0).cells()).isNull();
        assertThat(rows.get(1).cells()).containsExactly("alumno2", "7");
    }
}
