package cloud.aulasvirtuales.lms.userimport.internal;

import cloud.aulasvirtuales.lms.userimport.internal.domain.UserImportRow;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.springframework.context.MessageSource;
import org.springframework.stereotype.Component;

/**
 * El informe de una carga (decisión 15): CSV con BOM y {@code ;} (lo abre Excel en español), columnas
 * {@code linea;correo;usuario;resultado;motivo} en el idioma de quien la lanzó. Una fila por línea del archivo; el motivo junta los
 * textos de sus problemas y de sus notas ({@code import.problem.*}, {@code import.note.*}). Una fila aún pendiente va sin resultado.
 * Toda celda que empiece por {@code = + - @}, tabulación o retorno se prefija con {@code '} para que la hoja de cálculo no la
 * evalúe como fórmula (el correo viene del archivo tal cual).
 */
@Component
public class ImportReport {

    /** Separador de las claves de problemas y notas guardadas en una fila ({@code reason}, {@code note}). */
    static final String KEY_SEPARATOR = ",";

    private static final byte[] BOM = {(byte) 0xEF, (byte) 0xBB, (byte) 0xBF};
    private static final String EOL = "\r\n";

    private final MessageSource messages;

    ImportReport(MessageSource messages) {
        this.messages = messages;
    }

    /** El documento en UTF-8 precedido por la BOM. */
    public byte[] write(List<UserImportRow> rows, Locale locale) {
        StringBuilder out = new StringBuilder(messages.getMessage("import.report.header", null, locale)).append(EOL);
        for (UserImportRow r : rows) {
            Object email = r.getPayload().get(UserImportService.EMAIL);
            String result = r.getStatus() == UserImportRow.Status.PENDING || r.getOutcome() == null ? null
                    : messages.getMessage("import.report.outcome." + r.getOutcome().name(), null, locale);
            List<String> reasons = new ArrayList<>();
            texts("import.problem.", r.getReason(), locale, reasons);
            texts("import.note.", r.getNote(), locale, reasons);
            out.append(String.join(";", List.of(Integer.toString(r.getLine()), cell(email == null ? null : email.toString()),
                    cell(r.getUsername()), cell(result), cell(String.join(" ", reasons))))).append(EOL);
        }
        byte[] body = out.toString().getBytes(StandardCharsets.UTF_8);
        byte[] all = new byte[BOM.length + body.length];
        System.arraycopy(BOM, 0, all, 0, BOM.length);
        System.arraycopy(body, 0, all, BOM.length, body.length);
        return all;
    }

    /** El nombre del archivo, en el mismo idioma que su contenido ({@code importacion-<fecha>.csv}, {@code import-<fecha>.csv}). */
    public String filename(LocalDate date, Locale locale) {
        return messages.getMessage("import.report.filename", new Object[]{date.toString()}, locale);
    }

    private void texts(String prefix, String keys, Locale locale, List<String> into) {
        if (keys == null || keys.isBlank()) return;
        for (String key : keys.split(KEY_SEPARATOR)) into.add(messages.getMessage(prefix + key, null, key, locale));
    }

    /** Celda protegida contra fórmulas y, si lleva {@code ;}, comillas o saltos, entrecomillada. Nulo = vacía. */
    static String cell(String value) {
        if (value == null || value.isEmpty()) return "";
        char first = value.charAt(0);
        String safe = first == '=' || first == '+' || first == '-' || first == '@' || first == '\t' || first == '\r' ? "'" + value : value;
        boolean quote = safe.indexOf(';') >= 0 || safe.indexOf('"') >= 0 || safe.indexOf('\n') >= 0 || safe.indexOf('\r') >= 0;
        return quote ? '"' + safe.replace("\"", "\"\"") + '"' : safe;
    }
}
