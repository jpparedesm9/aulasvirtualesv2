package cloud.aulasvirtuales.lms.pagoplux.internal;

/**
 * Saneador común de los datos libres que viajan al Paybox como parámetro (descripción y datos del pagador: nombre, dirección, teléfono y
 * correo). Quita lo que rompería la lista de parámetros ({@code &}, {@code =}) o se interpretaría como plantilla o etiqueta
 * ({@code {}}, {@code <>}), quita sin dejar hueco los caracteres de formato de Unicode (ancho cero, marcas direccionales, BOM: no se ven, pero
 * hacen distinto un valor igual a la vista o lo invierten al mostrarlo), toma los caracteres de control y los espacios como un único espacio,
 * descarta las mitades sueltas de un par suplente y corta a {@code maxLength} sin dejar a medias un par suplente (emoji). Es solo una barrera
 * de datos: no valida nada, y un valor que queda vacío se devuelve vacío.
 *
 * <p>Los caracteres de formato incluyen el unidor de ancho cero (ZWJ) que une los emoji de una secuencia (una familia, una profesión): al
 * quitarlo cada emoji queda suelto. Es un precio aceptado: un nombre o una dirección no lo necesitan. Lo mismo vale para el unidor y el
 * no-unidor de ancho cero (ZWJ y ZWNJ) que también se usan en escrituras como la persa o las índicas: quitarlos las altera, pero es
 * inocuo para el público de Ecuador.
 */
public final class ParamSanitizer {

    private ParamSanitizer() { }

    /**
     * El texto sin los caracteres que se descartan, sin espacios al principio ni al final (los espacios y los caracteres de control
     * intermedios se colapsan en uno solo) y de {@code maxLength} caracteres como máximo; {@code ""} si {@code raw} es nulo.
     *
     * @throws IllegalArgumentException si {@code maxLength} no es positivo
     */
    public static String clean(String raw, int maxLength) {
        if (maxLength < 1) throw new IllegalArgumentException("El tope debe ser positivo: " + maxLength);
        if (raw == null) return "";
        StringBuilder out = new StringBuilder(Math.min(raw.length(), maxLength) + 2);
        boolean gap = false;   // hubo un espacio (o un control) tras lo último escrito: se escribe uno solo, y solo si sigue algo
        for (int i = 0; i < raw.length() && out.length() <= maxLength; ) {
            int cp = raw.codePointAt(i);
            i += Character.charCount(cp);
            if (dropped(cp)) continue;
            if (separator(cp)) {
                gap = out.length() > 0;
                continue;
            }
            if (gap) out.append(' ');
            gap = false;
            out.appendCodePoint(cp);
        }
        int end = out.length();
        if (end > maxLength) {
            end = maxLength;
            // no deja a medias un par suplente (emoji): el corte caería entre sus dos mitades
            if (Character.isHighSurrogate(out.charAt(end - 1))) end--;
        }
        return out.substring(0, end).stripTrailing();
    }

    /**
     * Lo que se quita sin dejar hueco: separadores de parámetros, de plantilla y de etiqueta, una mitad suelta de un par suplente y los
     * caracteres de formato de Unicode ({@link Character#FORMAT}: ancho cero, direccionales, BOM, guion blando). Sin hueco a propósito: un
     * espacio de ancho cero entre dos palabras no las separaba a la vista, así que tampoco ha de separarlas aquí.
     */
    private static boolean dropped(int cp) {
        if (cp == '&' || cp == '=' || cp == '{' || cp == '}' || cp == '<' || cp == '>') return true;
        int type = Character.getType(cp);
        return type == Character.SURROGATE || type == Character.FORMAT;
    }

    /** Lo que separa palabras: espacios (también los de otros alfabetos), saltos de línea y caracteres de control. */
    private static boolean separator(int cp) {
        return Character.getType(cp) == Character.CONTROL || Character.isWhitespace(cp) || Character.isSpaceChar(cp);
    }
}
