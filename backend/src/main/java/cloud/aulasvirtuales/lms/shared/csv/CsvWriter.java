package cloud.aulasvirtuales.lms.shared.csv;

import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * Escritor CSV mínimo (informe de participación del foro, libro de calificaciones): RFC 4180 (líneas CRLF, comillas dobles duplicadas
 * dentro de un campo entrecomillado) con el separador que elija quien escribe ({@code ,} por defecto, {@code ;} para el libro) y defensa
 * contra la inyección de fórmulas: toda celda cuyo primer carácter sea {@code =}, {@code +}, {@code -}, {@code @}, tabulación o retorno
 * de carro se prefija con {@code '} para que la hoja de cálculo la trate como texto (spec foro §5/§9). La defensa se aplica a TODA celda
 * (también a las que no son texto libre) en un único sitio. Una celda con {@code ,} o {@code ;} va entre comillas sea cual sea el
 * separador: así quien lea el archivo y deduzca el separador por la cabecera no se confunde con un nombre como «Pérez, Ana».
 */
public final class CsvWriter {

    /** Marca de orden de bytes UTF-8: Excel la necesita para abrir el archivo como UTF-8. */
    public static final byte[] BOM = {(byte) 0xEF, (byte) 0xBB, (byte) 0xBF};

    private static final String EOL = "\r\n";

    private final StringBuilder out = new StringBuilder();
    private final char separator;

    /** Separado por comas. */
    public CsvWriter() { this(','); }

    public CsvWriter(char separator) { this.separator = separator; }

    /** Una celda ya protegida y, si hace falta, entrecomillada. Nulo = vacía. */
    public static String cell(String value) {
        if (value == null || value.isEmpty()) return "";
        String safe = needsFormulaGuard(value.charAt(0)) ? "'" + value : value;
        boolean quote = safe.indexOf(',') >= 0 || safe.indexOf(';') >= 0 || safe.indexOf('"') >= 0 || safe.indexOf('\n') >= 0
                || safe.indexOf('\r') >= 0;
        return quote ? '"' + safe.replace("\"", "\"\"") + '"' : safe;
    }

    private static boolean needsFormulaGuard(char first) {
        return first == '=' || first == '+' || first == '-' || first == '@' || first == '\t' || first == '\r';
    }

    public CsvWriter row(List<String> cells) {
        for (int i = 0; i < cells.size(); i++) {
            if (i > 0) out.append(separator);
            out.append(cell(cells.get(i)));
        }
        out.append(EOL);
        return this;
    }

    /** El documento en UTF-8 precedido por la BOM. */
    public byte[] toBytes() {
        byte[] body = out.toString().getBytes(StandardCharsets.UTF_8);
        byte[] all = new byte[BOM.length + body.length];
        System.arraycopy(BOM, 0, all, 0, BOM.length);
        System.arraycopy(body, 0, all, BOM.length, body.length);
        return all;
    }
}
