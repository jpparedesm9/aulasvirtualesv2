package cloud.aulasvirtuales.lms.enrollment.internal;

import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Importación masiva de matrículas por CSV: columnas {@code login,role,start,end,paralelo} (con o sin cabecera; separador «,» o «;»).
 * {@code login} es el usuario o el correo; {@code role} es opcional (el del método manual); las fechas admiten
 * {@code 2026-03-01} (00:00 UTC) o fecha-hora ISO con zona. {@code paralelo} (también {@code group}, {@code grupo}, {@code seccion}, {@code section};
 * sin cabecera, la quinta columna) es opcional y vacío significa «no cambiar el paralelo».
 */
public final class EnrolmentCsv {
    private EnrolmentCsv() { }

    public record Row(int line, String login, String role, Instant start, Instant end, String group, String parseError) { }

    static final int MAX_ROWS = 5000;

    public static List<Row> parse(String text) {
        List<Row> rows = new ArrayList<>();
        String[] lines = text.replace("\r\n", "\n").replace('\r', '\n').split("\n");
        char sep = text.contains(";") && !text.contains(",") ? ';' : ',';
        int[] cols = {0, 1, 2, 3, 4};
        boolean headerChecked = false;
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            if (line.isBlank()) continue;
            List<String> cells = split(line, sep);
            if (!headerChecked) {
                headerChecked = true;
                if (cells.stream().anyMatch(c -> c.trim().equalsIgnoreCase("login") || c.trim().equalsIgnoreCase("username")
                        || c.trim().equalsIgnoreCase("email"))) {
                    cols = new int[]{-1, -1, -1, -1, -1};
                    for (int c = 0; c < cells.size(); c++) {
                        switch (cells.get(c).trim().toLowerCase(Locale.ROOT)) {
                            case "login", "username", "email", "usuario", "correo" -> { if (cols[0] < 0) cols[0] = c; }
                            case "role", "rol" -> cols[1] = c;
                            case "start", "inicio" -> cols[2] = c;
                            case "end", "fin" -> cols[3] = c;
                            case "paralelo", "group", "grupo", "seccion", "section" -> cols[4] = c;
                            default -> { }
                        }
                    }
                    continue;
                }
            }
            if (rows.size() >= MAX_ROWS) {
                rows.add(new Row(i + 1, "", null, null, null, null, "too many rows (max " + MAX_ROWS + ")"));
                break;
            }
            String login = cell(cells, cols[0]);
            String role = cell(cells, cols[1]);
            String group = cell(cells, cols[4]);
            try {
                rows.add(new Row(i + 1, login, role.isEmpty() ? null : role, date(cell(cells, cols[2])), date(cell(cells, cols[3])),
                        group.isEmpty() ? null : group,
                        login.isEmpty() ? "login is required" : null));
            } catch (DateTimeParseException e) {
                rows.add(new Row(i + 1, login, role.isEmpty() ? null : role, null, null, group.isEmpty() ? null : group, "invalid date"));
            }
        }
        return rows;
    }

    private static String cell(List<String> cells, int idx) {
        return idx < 0 || idx >= cells.size() ? "" : cells.get(idx).trim();
    }

    static Instant date(String v) {
        if (v.isEmpty()) return null;
        if (v.length() == 10) return LocalDate.parse(v).atStartOfDay().toInstant(ZoneOffset.UTC);
        return OffsetDateTime.parse(v).toInstant();
    }

    private static List<String> split(String line, char sep) {
        List<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < line.length(); i++) {
            char ch = line.charAt(i);
            if (quoted) {
                if (ch == '"' && i + 1 < line.length() && line.charAt(i + 1) == '"') { cur.append('"'); i++; }
                else if (ch == '"') quoted = false;
                else cur.append(ch);
            } else if (ch == '"') quoted = true;
            else if (ch == sep) { out.add(cur.toString()); cur.setLength(0); }
            else cur.append(ch);
        }
        out.add(cur.toString());
        return out;
    }
}
