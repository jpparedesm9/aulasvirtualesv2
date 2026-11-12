package cloud.aulasvirtuales.lms.userimport.internal;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.time.Duration;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.userimport.internal.UserCsv.ParsedFile;
import cloud.aulasvirtuales.lms.userimport.internal.UserCsv.ParsedRow;
import java.io.ByteArrayOutputStream;
import java.nio.charset.Charset;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;

/** Lector del CSV de la carga masiva: cabeceras en dos idiomas, separador decidido por la cabecera, comillas, BOM y límites. */
class UserCsvTest {

    private static ParsedFile parse(String text) {
        return UserCsv.parse(text.getBytes(UTF_8));
    }

    /** El motivo ({@code reason}) de un {@code IMPORT_FILE_INVALID}. */
    private static void fileError(String reason, ThrowingCallable call) {
        assertThatThrownBy(call).isInstanceOfSatisfying(DomainException.class, e -> {
            assertThat(e.code()).isEqualTo(ErrorCode.IMPORT_FILE_INVALID);
            assertThat(e.properties()).containsEntry("reason", reason);
        });
    }

    @Test
    void readsTheNationalIdColumn() {
        assertThat(parse("correo;cedula\nana@x.org;0912345678\n").rows().get(0).nationalId()).isEqualTo("0912345678");
        assertThat(parse("email,document\nana@x.org,0912345678\n").rows().get(0).nationalId()).isEqualTo("0912345678");
        assertThat(parse("email,national_id\nana@x.org,0912345678\n").rows().get(0).nationalId()).isEqualTo("0912345678");
        assertThat(parse("email,Documento\nana@x.org, 0912345678 \n").rows().get(0).nationalId()).isEqualTo("0912345678");
        assertThat(parse("email,name\nana@x.org,Ana\n").rows().get(0).nationalId()).isNull();
    }

    @Test
    void headersInSpanishOrEnglishAnyCaseAndOrder() {
        ParsedFile es = parse("Idioma,CORREO,Nombre,usuario,ROL,Cohorte,curso,Rol_Curso,paralelo,otra\n"
                + "en,ana@x.org,Ana Pérez,ana.p,admin,8A,MAT101,teacher,A,se ignora\n");
        assertThat(es.rows()).containsExactly(
                new ParsedRow(2, "ana@x.org", "Ana Pérez", "ana.p", "admin", "8A", "MAT101", "teacher", "A", "en", null, null));

        // en inglés, en otro orden, con tildes en la cabecera y columnas opcionales vacías o ausentes
        ParsedFile en = parse("Course_Role,NAME,Group,Email,Course,Locale,Usuarió,Cohórt\n"
                + "student,Beto,,beto@x.org,LEN101,,,\n");
        assertThat(en.rows()).containsExactly(
                new ParsedRow(2, "beto@x.org", "Beto", null, null, null, "LEN101", "student", null, null, null, null));

        // solo la columna de correo es obligatoria
        assertThat(parse("email\ncarla@x.org\n").rows()).containsExactly(
                new ParsedRow(2, "carla@x.org", null, null, null, null, null, null, null, null, null, null));
    }

    @Test
    void theSeparatorIsDecidedByTheHeaderLine() {
        // cabecera con «;»: la coma de un nombre no parte la celda (la importación de matrículas lo leería con «,»)
        ParsedFile semicolon = parse("correo;nombre;curso\nana@x.org;Pérez, Ana;MAT101\n");
        assertThat(semicolon.rows()).singleElement().satisfies(r -> {
            assertThat(r.name()).isEqualTo("Pérez, Ana");
            assertThat(r.course()).isEqualTo("MAT101");
        });

        // cabecera con «,»: un «;» dentro de una celda es texto
        ParsedFile comma = parse("correo,nombre,curso\nana@x.org,Ana; la de 8.º,MAT101\n");
        assertThat(comma.rows()).singleElement().satisfies(r -> {
            assertThat(r.name()).isEqualTo("Ana; la de 8.º");
            assertThat(r.course()).isEqualTo("MAT101");
        });

        // solo cuentan los separadores fuera de comillas: dos «;» fuera y dos «,» dentro de una cabecera entrecomillada → «;»
        ParsedFile quotedHeader = parse("\"correo\";\"nombre\";\"notas, varias, comas\"\nana@x.org;Pérez, Ana;x\n");
        assertThat(quotedHeader.rows()).singleElement().satisfies(r -> {
            assertThat(r.email()).isEqualTo("ana@x.org");
            assertThat(r.name()).isEqualTo("Pérez, Ana");
        });
    }

    @Test
    void aLineBreakInsideQuotesIsOneErrorRow() {
        // el correo no es la primera columna: el resto del registro tras el salto no puede quedar como otra fila válida
        ParsedFile f = parse("nombre,correo,curso\n"
                + "\"Pérez\nAna\",ana@x.org,MAT101\n"
                + "Beto,beto@x.org,MAT101\n"
                + "\"Carla\n"                                // se cierra dos líneas después, con una línea en blanco por medio
                + "\n"
                + "Ruiz\",carla@x.org,LEN101\n"
                + "Dani,dani@x.org,LEN101\n");

        assertThat(f.rows()).extracting(ParsedRow::line, ParsedRow::email, ParsedRow::parseProblem).containsExactly(
                tuple(2, null, "parse-error"),
                tuple(4, "beto@x.org", null),
                tuple(5, null, "parse-error"),
                tuple(8, "dani@x.org", null));

        // el límite de 5000 filas cuenta registros, no líneas: 4999 normales y uno de dos líneas caben
        StringBuilder rows = new StringBuilder("correo,nombre\n");
        for (int i = 0; i < 4999; i++) rows.append("p").append(i).append("@x.org,Persona ").append(i).append('\n');
        rows.append("q@x.org,\"Dos\nlíneas\"\n");
        assertThat(parse(rows.toString()).rows()).hasSize(5000);
    }

    @Test
    void aQuotedRecordIsCappedSoAHostileFileStaysLinear() {
        // «x"y,"» deja la comilla abierta al final de la línea, la lea de cero o dentro de comillas: sin tope, cada línea buscaría el
        // cierre hasta el final del archivo (cuadrático). Con el tope (50 líneas o 64 KB) cada una es un error de su línea.
        String filler = "a".repeat(1024 * 1024);                     // ~1 MB sin comillas al final
        StringBuilder hostile = new StringBuilder("correo,nombre\n");
        for (int i = 0; i < 4999; i++) hostile.append("x\"y,\"\n");
        hostile.append(filler).append('\n');

        ParsedFile f = assertTimeoutPreemptively(Duration.ofSeconds(2), () -> parse(hostile.toString()));

        assertThat(f.rows()).hasSize(5000);
        assertThat(f.rows().subList(0, 4999)).allSatisfy(r -> assertThat(r.parseProblem()).isEqualTo("parse-error"));
        assertThat(f.rows().subList(0, 4999)).extracting(ParsedRow::line).containsExactlyElementsOf(
                java.util.stream.IntStream.rangeClosed(2, 5000).boxed().toList());
        assertThat(f.rows().get(4999)).satisfies(r -> {
            assertThat(r.line()).isEqualTo(5001);
            // la línea de relleno se lee entera, pero su celda pasa del tope por celda
            assertThat(r.parseProblem()).isEqualTo("cell-too-long");
        });

        // con 5001 líneas así, el límite de filas salta igual de rápido
        hostile.insert("correo,nombre\n".length(), "x\"y,\"\nx\"y,\"\n");
        assertTimeoutPreemptively(Duration.ofSeconds(2), () -> fileError("too-many-rows", () -> parse(hostile.toString())));

        // dentro del tope, un registro de 50 líneas se lee como una sola fila con error; con 51 ya no se busca el cierre
        String fifty = "correo,nombre\nana@x.org,\"Ana" + "\n".repeat(49) + "Pérez\"\nbeto@x.org,Beto\n";
        assertThat(parse(fifty).rows()).extracting(ParsedRow::line, ParsedRow::parseProblem)
                .containsExactly(tuple(2, "parse-error"), tuple(52, null));
        String fiftyOne = "correo,nombre\nana@x.org,\"Ana" + "\nrelleno".repeat(50) + "\nPérez\"\n";
        assertThat(parse(fiftyOne).rows().get(0)).extracting(ParsedRow::line, ParsedRow::parseProblem).containsExactly(2, "parse-error");
        assertThat(parse(fiftyOne).rows().get(1)).extracting(ParsedRow::line, ParsedRow::email).containsExactly(3, "relleno");
    }

    @Test
    void aCellLongerThanAThousandCharactersIsAProblemOfItsRow() {
        String atLimit = "b".repeat(1000);
        ParsedFile f = parse("correo,nombre,notas\n"
                + "ana@x.org," + "a".repeat(1001) + ",\n"             // un carácter de más: error de la fila, sin guardar sus celdas
                + "beto@x.org," + atLimit + ",\n"                     // justo en el tope: se lee
                + "carla@x.org,Carla," + "n".repeat(5000) + "\n");    // una columna desconocida se ignora, larga o no

        assertThat(f.rows()).hasSize(3);
        assertThat(f.rows().get(0)).isEqualTo(new ParsedRow(2, null, null, null, null, null, null, null, null, null, null, "cell-too-long"));
        assertThat(f.rows().get(1)).satisfies(r -> {
            assertThat(r.name()).isEqualTo(atLimit);
            assertThat(r.parseProblem()).isNull();
        });
        assertThat(f.rows().get(2)).satisfies(r -> {
            assertThat(r.email()).isEqualTo("carla@x.org");
            assertThat(r.parseProblem()).isNull();
        });
        // el tope cuenta la celda sin los espacios de los lados (los que luego se quitan)
        assertThat(parse("correo,nombre\ndani@x.org," + " ".repeat(600) + "Dani" + " ".repeat(600) + "\n").rows())
                .singleElement().satisfies(r -> assertThat(r.name()).isEqualTo("Dani"));
    }

    @Test
    void aHostileLineOfQuotesIsReadInLinearTime() {
        // Ruling 10: en una celda sin comillas, cada «"» comprobaba si la celda estaba en blanco copiando todo lo leído (cuadrático)
        String hostile = "a\"".repeat(1_000_000);                      // ~2 MB en una sola línea
        ParsedFile f = assertTimeoutPreemptively(Duration.ofSeconds(2), () -> parse("correo\n" + hostile + "\n"));
        assertThat(f.rows()).singleElement().satisfies(r -> {
            assertThat(r.line()).isEqualTo(2);
            assertThat(r.parseProblem()).isEqualTo("cell-too-long");
        });

        // la cabecera pasa por la misma lectura: una columna desconocida así de larga tampoco la hace lenta
        ParsedFile header = assertTimeoutPreemptively(Duration.ofSeconds(2), () -> parse("correo," + hostile + "\nana@x.org,x\n"));
        assertThat(header.rows()).singleElement().satisfies(r -> assertThat(r.email()).isEqualTo("ana@x.org"));
    }

    @Test
    void bomQuotesAndEscapedQuotes() {
        byte[] bom = {(byte) 0xEF, (byte) 0xBB, (byte) 0xBF};
        String body = "correo,nombre,curso\r\n"
                + "\"ana@x.org\",\"Ana \"\"la Grande\"\" Pérez\",\"MAT, 101\"\r\n"
                + "\r\n"                                     // las líneas en blanco no son filas, pero cuentan para el número de línea
                + ",,\r\n"                                   // una fila sin ningún dato (Excel las deja al final) tampoco
                + "beto@x.org,\"Beto\r\n"                    // una comilla que nunca se cierra: error solo de esa línea
                + "carla@x.org,Carla,LEN101\n";
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes(bom);
        out.writeBytes(body.getBytes(UTF_8));

        ParsedFile f = UserCsv.parse(out.toByteArray());

        assertThat(f.rows()).hasSize(3);
        assertThat(f.rows().get(0)).isEqualTo(
                new ParsedRow(2, "ana@x.org", "Ana \"la Grande\" Pérez", null, null, null, "MAT, 101", null, null, null, null, null));
        assertThat(f.rows().get(1)).satisfies(r -> {
            assertThat(r.line()).isEqualTo(5);
            assertThat(r.parseProblem()).isEqualTo("parse-error");
        });
        assertThat(f.rows().get(2)).isEqualTo(
                new ParsedRow(6, "carla@x.org", "Carla", null, null, null, "LEN101", null, null, null, null, null));
    }

    @Test
    void limitsAndMissingHeaderAreFileErrors() {
        // 5000 filas de datos caben; 5001 no
        StringBuilder rows = new StringBuilder("correo,nombre\n");
        for (int i = 0; i < 5000; i++) rows.append("p").append(i).append("@x.org,Persona ").append(i).append('\n');
        assertThat(parse(rows.toString()).rows()).hasSize(5000);
        fileError("too-many-rows", () -> parse(rows + "otra@x.org,Otra\n"));

        // 2 MB exactos (2 × 1024 × 1024 bytes) se leen; un byte más, no
        assertThat(UserCsv.MAX_BYTES).isEqualTo(2 * 1024 * 1024);
        String head = "correo,nombre\nana@x.org,";
        byte[] exact = (head + "a".repeat(UserCsv.MAX_BYTES - head.length())).getBytes(UTF_8);
        assertThat(exact).hasSize(UserCsv.MAX_BYTES);
        // (se lee: no es un error del archivo; la celda de casi 2 MB es un problema de su fila)
        assertThat(UserCsv.parse(exact).rows()).singleElement().satisfies(r -> assertThat(r.parseProblem()).isEqualTo("cell-too-long"));
        byte[] tooBig = (head + "a".repeat(UserCsv.MAX_BYTES - head.length() + 1)).getBytes(UTF_8);
        fileError("too-large", () -> UserCsv.parse(tooBig));

        // sin columna de correo, sin cabecera o vacío
        fileError("no-email-column", () -> parse("nombre,curso\nAna,MAT101\n"));
        fileError("no-header", () -> parse("ana@x.org,Ana\nbeto@x.org,Beto\n"));
        fileError("no-header", () -> parse("\n\n  \n"));
        fileError("no-header", () -> UserCsv.parse(new byte[0]));

        // no es UTF-8 (un «é» en Windows-1252)
        fileError("not-utf8", () -> UserCsv.parse("correo,nombre\nana@x.org,Pérez\n".getBytes(Charset.forName("windows-1252"))));
    }
}
