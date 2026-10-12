package cloud.aulasvirtuales.lms.forum.internal;

import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * Escritor CSV mínimo del informe de participación: RFC 4180 (campos separados por coma, líneas CRLF, comillas dobles duplicadas
 * dentro de un campo entrecomillado) y defensa contra la inyección de fórmulas: toda celda cuyo primer carácter sea {@code =},
 * {@code +}, {@code -}, {@code @}, tabulación o retorno de carro se prefija con {@code '} para que la hoja de cálculo la trate
 * como texto (spec §5/§9). La defensa se aplica a TODA celda (también a las que no son texto libre) en un único sitio.
 */
final class CsvWriter {

    /** Marca de orden de bytes UTF-8: Excel la necesita para abrir el archivo como UTF-8. */
    static final byte[] BOM = {(byte) 0xEF, (byte) 0xBB, (byte) 0xBF};

    private static final String EOL = "\r\n";

    private final StringBuilder out = new StringBuilder();

    /** Una celda ya protegida y, si hace falta, entrecomillada. Nulo = vacía. */
    static String cell(String value) {
        if (value == null || value.isEmpty()) return "";
        String safe = needsFormulaGuard(value.charAt(0)) ? "'" + value : value;
        boolean quote = safe.indexOf(',') >= 0 || safe.indexOf('"') >= 0 || safe.indexOf('\n') >= 0 || safe.indexOf('\r') >= 0;
        return quote ? '"' + safe.replace("\"", "\"\"") + '"' : safe;
    }

    private static boolean needsFormulaGuard(char first) {
        return first == '=' || first == '+' || first == '-' || first == '@' || first == '\t' || first == '\r';
    }

    CsvWriter row(List<String> cells) {
        for (int i = 0; i < cells.size(); i++) {
            if (i > 0) out.append(',');
            out.append(cell(cells.get(i)));
        }
        out.append(EOL);
        return this;
    }

    /** El documento en UTF-8 precedido por la BOM. */
    byte[] toBytes() {
        byte[] body = out.toString().getBytes(StandardCharsets.UTF_8);
        byte[] all = new byte[BOM.length + body.length];
        System.arraycopy(BOM, 0, all, 0, BOM.length);
        System.arraycopy(body, 0, all, BOM.length, body.length);
        return all;
    }
}
