package cloud.aulasvirtuales.lms.userimport.internal;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.context.support.DefaultMessageSourceResolvable;

/**
 * Lector del CSV de la carga masiva de usuarios. UTF-8 (con o sin BOM), como mucho {@link #MAX_BYTES} bytes y {@link #MAX_ROWS} filas
 * de datos, cabecera obligatoria con al menos la columna de correo. Las cabeceras se reconocen en español o en inglés, sin distinguir
 * mayúsculas ni tildes, en cualquier orden; una columna desconocida se ignora. El separador lo decide la línea de cabecera: «;» si
 * tiene, fuera de comillas, más «;» que «,» (así un nombre «Pérez, Ana» en un archivo con «;» no parte la celda). Celdas entre comillas
 * con el escape {@code ""}. Un salto de línea dentro de comillas es un error de esa fila ({@code parse-error}, en su primera línea):
 * si las comillas se cierran en una línea posterior, todo el registro hasta ahí es esa única fila con error (el resto no se lee como
 * otra fila); si no se cierran nunca, el error es solo de su línea y la lectura sigue en la siguiente. Nunca es un error del archivo
 * entero. Las líneas en blanco (o sin ningún dato) no son filas pero cuentan para el número de línea; el límite de filas cuenta registros.
 * Una celda de una columna conocida con más de {@link #MAX_CELL_CHARS} caracteres hace de su fila un error ({@code cell-too-long}).
 * <p>
 * Un archivo que no se puede leer es {@code IMPORT_FILE_INVALID} con su motivo en la propiedad {@code reason} ({@code too-large},
 * {@code too-many-rows}, {@code not-utf8}, {@code no-header}, {@code no-email-column}; texto en {@code import.file.<motivo>}).
 */
public final class UserCsv {
    private UserCsv() { }

    /** 2 MB = 2 × 1024 × 1024 bytes. */
    public static final int MAX_BYTES = 2 * 1024 * 1024;
    /** Filas de datos (sin contar la cabecera ni las líneas en blanco). */
    public static final int MAX_ROWS = 5000;
    public static final String PARSE_ERROR = "parse-error";
    /** Una celda de una columna conocida con más de {@link #MAX_CELL_CHARS} caracteres: la fila es un error y no se guardan sus celdas. */
    public static final String CELL_TOO_LONG = "cell-too-long";
    /** Tope por celda (sin los espacios de los lados): acota lo que se valida, lo que se guarda en la fila del trabajo y los nombres. */
    public static final int MAX_CELL_CHARS = 1000;
    /** Tope de un registro entrecomillado que sigue en las líneas siguientes: líneas (contando la primera) y caracteres tras ella. */
    static final int MAX_QUOTED_LINES = 50;
    static final int MAX_QUOTED_CHARS = 64 * 1024;

    /**
     * Una fila de datos. {@code line} es su línea en el archivo (la cabecera es la 1). Las celdas vacías o ausentes son {@code null};
     * las demás van sin espacios a los lados. {@code parseProblem} es {@link #PARSE_ERROR} si la fila no se pudo leer.
     */
    public record ParsedRow(int line, String email, String name, String username, String role, String cohort, String course,
                            String courseRole, String group, String locale, String nationalId, String parseProblem) { }

    public record ParsedFile(List<ParsedRow> rows) { }

    private enum Column { EMAIL, NAME, USERNAME, ROLE, COHORT, COURSE, COURSE_ROLE, GROUP, LOCALE, NATIONAL_ID }

    private static final Map<String, Column> HEADERS = Map.ofEntries(
            Map.entry("correo", Column.EMAIL), Map.entry("email", Column.EMAIL),
            Map.entry("nombre", Column.NAME), Map.entry("name", Column.NAME),
            Map.entry("usuario", Column.USERNAME), Map.entry("username", Column.USERNAME),
            Map.entry("rol", Column.ROLE), Map.entry("role", Column.ROLE),
            Map.entry("cohorte", Column.COHORT), Map.entry("cohort", Column.COHORT),
            Map.entry("curso", Column.COURSE), Map.entry("course", Column.COURSE),
            Map.entry("rol_curso", Column.COURSE_ROLE), Map.entry("course_role", Column.COURSE_ROLE),
            Map.entry("paralelo", Column.GROUP), Map.entry("group", Column.GROUP),
            Map.entry("idioma", Column.LOCALE), Map.entry("locale", Column.LOCALE),
            Map.entry("cedula", Column.NATIONAL_ID), Map.entry("documento", Column.NATIONAL_ID),
            Map.entry("document", Column.NATIONAL_ID), Map.entry("national_id", Column.NATIONAL_ID));

    public static ParsedFile parse(byte[] content) {
        if (content != null && content.length > MAX_BYTES) throw fileInvalid("too-large");
        String text = decode(content == null ? new byte[0] : content);
        String[] lines = text.split("\r\n|\r|\n", -1);

        int headerIndex = 0;
        while (headerIndex < lines.length && lines[headerIndex].isBlank()) headerIndex++;
        if (headerIndex == lines.length) throw fileInvalid("no-header");
        String header = lines[headerIndex];
        char separator = countOutsideQuotes(header, ';') > countOutsideQuotes(header, ',') ? ';' : ',';
        Scan headerScan = scan(new String[]{header}, 0, separator);
        int[] columns = columns(headerScan.complete() ? headerScan.cells() : null);

        List<ParsedRow> rows = new ArrayList<>();
        for (int i = headerIndex + 1; i < lines.length; ) {
            if (lines[i].isBlank()) {
                i++;
                continue;
            }
            int line = i + 1;
            Scan record = scan(lines, i, separator);
            // un registro de una línea se lee; el que sigue entre comillas en las líneas siguientes es UNA fila con error y se
            // salta entero; una comilla que no se cierra nunca deja como error solo su línea
            List<String> cells = record.complete() && record.next() == i + 1 ? record.cells() : null;
            i = record.complete() ? record.next() : i + 1;
            if (cells == null) {
                rows.add(new ParsedRow(line, null, null, null, null, null, null, null, null, null, null, PARSE_ERROR));
            } else if (cells.stream().allMatch(String::isBlank)) {
                continue;
            } else if (hasLongCell(cells, columns)) {
                // sin sus celdas: lo que se guarda y lo que se valida (la expresión del correo) queda acotado
                rows.add(new ParsedRow(line, null, null, null, null, null, null, null, null, null, null, CELL_TOO_LONG));
            } else {
                rows.add(new ParsedRow(line, cell(cells, columns, Column.EMAIL), cell(cells, columns, Column.NAME),
                        cell(cells, columns, Column.USERNAME), cell(cells, columns, Column.ROLE), cell(cells, columns, Column.COHORT),
                        cell(cells, columns, Column.COURSE), cell(cells, columns, Column.COURSE_ROLE), cell(cells, columns, Column.GROUP),
                        cell(cells, columns, Column.LOCALE), cell(cells, columns, Column.NATIONAL_ID), null));
            }
            if (rows.size() > MAX_ROWS) throw fileInvalid("too-many-rows");
        }
        return new ParsedFile(List.copyOf(rows));
    }

    /** UTF-8 estricto (una secuencia inválida es error, no un «�»), sin el BOM inicial. */
    private static String decode(byte[] content) {
        int offset = content.length >= 3 && content[0] == (byte) 0xEF && content[1] == (byte) 0xBB && content[2] == (byte) 0xBF ? 3 : 0;
        try {
            return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(content, offset, content.length - offset)).toString();
        } catch (CharacterCodingException e) {
            throw fileInvalid("not-utf8");
        }
    }

    /** Posición de cada columna conocida (la primera si se repite), o -1; sin ninguna conocida no hay cabecera. */
    private static int[] columns(List<String> headerCells) {
        if (headerCells == null) throw fileInvalid("no-header");
        int[] columns = new int[Column.values().length];
        Arrays.fill(columns, -1);
        boolean any = false;
        for (int c = 0; c < headerCells.size(); c++) {
            Column column = HEADERS.get(normalizeHeader(headerCells.get(c)));
            if (column == null) continue;
            any = true;
            if (columns[column.ordinal()] < 0) columns[column.ordinal()] = c;
        }
        if (!any) throw fileInvalid("no-header");
        if (columns[Column.EMAIL.ordinal()] < 0) throw fileInvalid("no-email-column");
        return columns;
    }

    /** Sin tildes, en minúsculas, y los espacios o guiones como «_» («Rol curso», «course-role»). */
    private static String normalizeHeader(String h) {
        String plain = Normalizer.normalize(h.trim(), Normalizer.Form.NFD).replaceAll("\\p{M}", "");
        return plain.toLowerCase(Locale.ROOT).replaceAll("[\\s-]+", "_");
    }

    /** Alguna celda de una columna conocida pasa de {@link #MAX_CELL_CHARS} sin sus espacios laterales (las desconocidas se ignoran). */
    private static boolean hasLongCell(List<String> cells, int[] columns) {
        for (int idx : columns) {
            if (idx >= 0 && idx < cells.size() && cells.get(idx).length() > MAX_CELL_CHARS && cells.get(idx).trim().length() > MAX_CELL_CHARS) {
                return true;
            }
        }
        return false;
    }

    private static String cell(List<String> cells, int[] columns, Column column) {
        int idx = columns[column.ordinal()];
        if (idx < 0 || idx >= cells.size()) return null;
        String v = cells.get(idx).trim();
        return v.isEmpty() ? null : v;
    }

    /**
     * Un registro que empieza en {@code lines[start]}: si una celda entre comillas sigue abierta al final de la línea, continúa en las
     * siguientes. {@code complete} dice si las comillas se cerraron; entonces {@code next} es la línea siguiente al registro.
     */
    private record Scan(List<String> cells, boolean complete, int next) { }

    /**
     * Celdas con comillas y escape {@code ""}; una comilla en mitad de una celda sin comillas es texto.
     * <p>
     * Un registro que sigue entre comillas en las líneas siguientes se busca como mucho hasta {@link #MAX_QUOTED_LINES} líneas o
     * {@link #MAX_QUOTED_CHARS} caracteres desde su comienzo (Ruling 8); pasado el tope se trata como «nunca se cierra». Sin tope, un
     * archivo hostil (miles de líneas que dejan la comilla abierta, p. ej. {@code x"y,"}, seguidas de relleno) haría que cada línea
     * recorriera el archivo hasta el final: coste cuadrático. Con él, cada comienzo de registro lee a lo sumo su primera línea y 64 KB.
     * <p>
     * Consecuencia aceptada (decisión 6): una comilla suelta que encuentra otra comilla de cierre dentro del tope se traga las líneas
     * intermedias en UNA fila con {@code parse-error}, aunque esas líneas fueran filas válidas por sí solas.
     */
    private static Scan scan(String[] lines, int start, char separator) {
        List<String> cells = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        // «cur» solo tiene espacios (o nada): se lleva al día en vez de copiar el búfer en cada comilla (Ruling 10: una línea de 2 MB
        // como «a"a"a"…» copiaba todo lo leído en cada «"», coste cuadrático)
        boolean curBlank = true;
        boolean quoted = false;
        boolean cellWasQuoted = false;
        int continuedChars = 0;
        for (int k = start; k < lines.length; k++) {
            String line = lines[k];
            if (k > start) {
                if (k - start + 1 > MAX_QUOTED_LINES) break;
                cur.append('\n');
            }
            for (int i = 0; i < line.length(); i++) {
                if (k > start && ++continuedChars > MAX_QUOTED_CHARS) return new Scan(null, false, lines.length);
                char ch = line.charAt(i);
                if (quoted) {
                    if (ch != '"') {
                        cur.append(ch);
                        if (!Character.isWhitespace(ch)) curBlank = false;
                    } else if (i + 1 < line.length() && line.charAt(i + 1) == '"') {
                        cur.append('"');
                        curBlank = false;
                        i++;
                    } else {
                        quoted = false;
                    }
                } else if (ch == separator) {
                    cells.add(cur.toString());
                    cur.setLength(0);
                    curBlank = true;
                    cellWasQuoted = false;
                } else if (ch == '"' && !cellWasQuoted && curBlank) {
                    cur.setLength(0);       // los espacios antes de la comilla de apertura no cuentan
                    curBlank = true;
                    quoted = true;
                    cellWasQuoted = true;
                } else {
                    cur.append(ch);
                    if (!Character.isWhitespace(ch)) curBlank = false;
                }
            }
            if (!quoted) {
                cells.add(cur.toString());
                return new Scan(cells, true, k + 1);
            }
        }
        return new Scan(null, false, lines.length);
    }

    /** Las apariciones de {@code c} fuera de comillas (un {@code ""} escapado abre y cierra, así que no cambia nada). */
    private static long countOutsideQuotes(String s, char c) {
        long n = 0;
        boolean quoted = false;
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch == '"') quoted = !quoted;
            else if (ch == c && !quoted) n++;
        }
        return n;
    }

    private static DomainException fileInvalid(String reason) {
        return new DomainException(ErrorCode.IMPORT_FILE_INVALID, new DefaultMessageSourceResolvable(new String[]{"import.file." + reason}, reason))
                .withProperty("reason", reason);
    }
}
