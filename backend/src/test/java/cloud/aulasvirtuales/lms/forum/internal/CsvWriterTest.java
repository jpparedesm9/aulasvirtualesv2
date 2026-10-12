package cloud.aulasvirtuales.lms.forum.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Escapado del CSV en aislamiento: inyección de fórmulas, RFC 4180, BOM y nombres de archivo. */
class CsvWriterTest {

    @Test
    void prefixesCellsThatCouldBeFormulas() {
        assertThat(CsvWriter.cell("=cmd|' /C calc'!A0")).isEqualTo("'=cmd|' /C calc'!A0");
        assertThat(CsvWriter.cell("+1")).isEqualTo("'+1");
        assertThat(CsvWriter.cell("-2")).isEqualTo("'-2");
        assertThat(CsvWriter.cell("@x")).isEqualTo("'@x");
        assertThat(CsvWriter.cell("\t=1")).isEqualTo("'\t=1");
        assertThat(CsvWriter.cell("\r=1")).isEqualTo("\"'\r=1\"");       // el prefijo va antes del entrecomillado
    }

    @Test
    void leavesOrdinaryCellsAlone() {
        assertThat(CsvWriter.cell("Ana")).isEqualTo("Ana");
        assertThat(CsvWriter.cell("a=b")).isEqualTo("a=b");               // solo el primer carácter importa
        assertThat(CsvWriter.cell("2026-10-12T10:00:00Z")).isEqualTo("2026-10-12T10:00:00Z");
        assertThat(CsvWriter.cell(null)).isEmpty();
        assertThat(CsvWriter.cell("")).isEmpty();
    }

    @Test
    void quotesCommasQuotesAndNewlines() {
        assertThat(CsvWriter.cell("Pérez, Ana")).isEqualTo("\"Pérez, Ana\"");
        assertThat(CsvWriter.cell("dijo \"hola\"")).isEqualTo("\"dijo \"\"hola\"\"\"");
        assertThat(CsvWriter.cell("a\nb")).isEqualTo("\"a\nb\"");
        assertThat(CsvWriter.cell("a\r\nb")).isEqualTo("\"a\r\nb\"");
        assertThat(CsvWriter.cell("=\"x\",1")).isEqualTo("\"'=\"\"x\"\",1\"");   // fórmula Y comillas
    }

    @Test
    void rowsEndWithCrlfAndDocumentStartsWithBom() {
        byte[] bytes = new CsvWriter().row(List.of("a", "b,c")).row(List.of("ñ", "")).toBytes();
        assertThat(Arrays.copyOf(bytes, 3)).containsExactly((byte) 0xEF, (byte) 0xBB, (byte) 0xBF);
        assertThat(new String(bytes, 3, bytes.length - 3, StandardCharsets.UTF_8)).isEqualTo("a,\"b,c\"\r\nñ,\r\n");
    }

    @Test
    void slugKeepsOnlySafeCharactersAndIsBounded() {
        assertThat(ParticipationService.slug("Débate: ñandú \"ok\"/../x")).isEqualTo("debate-nandu-ok-x");
        assertThat(ParticipationService.slug("a\r\nSet-Cookie: x=1")).matches("[a-z0-9-]+").isEqualTo("a-set-cookie-x-1");
        assertThat(ParticipationService.slug("¡¡¡")).isEqualTo("actividad");
        assertThat(ParticipationService.slug(null)).isEqualTo("actividad");
        assertThat(ParticipationService.slug("x".repeat(500))).hasSize(40);
        assertThat(ParticipationService.slug("-".repeat(39) + "ab")).matches("[a-z0-9-]+").doesNotStartWith("-").doesNotEndWith("-");
    }

    @Test
    void nameKeyIgnoresAccentsCaseAndSpacing() {
        assertThat(ParticipationService.nameKey("  Ángel   PÉREZ ")).isEqualTo("angel perez");
    }
}
