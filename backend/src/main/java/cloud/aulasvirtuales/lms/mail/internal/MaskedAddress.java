package cloud.aulasvirtuales.lms.mail.internal;

/**
 * Destinatario enmascarado para los logs ({@code ana@example.test} → {@code a***@example.test}). De paquete: solo lo usan el
 * despachador y el enrutado del correo. Quita antes los caracteres de control y separadores de línea, para que un destinatario
 * como {@code "a\r\nINFO fake@x.co"} no pueda fabricar líneas de log.
 */
final class MaskedAddress {

    private static final String STARS = "***";

    private MaskedAddress() { }

    /** Primera letra y dominio; nulo, vacío, sin {@code @} o sin parte local → {@code ***}. */
    static String of(String address) {
        if (address == null) return STARS;
        String clean = stripControl(address);
        int at = clean.lastIndexOf('@');
        if (at <= 0) return STARS;
        return clean.substring(0, clean.offsetByCodePoints(0, 1)) + STARS + clean.substring(at);
    }

    private static String stripControl(String s) {
        StringBuilder out = new StringBuilder(s.length());
        s.codePoints().filter(cp -> !isControl(cp)).forEach(out::appendCodePoint);
        return out.toString();
    }

    private static boolean isControl(int cp) {
        return switch (Character.getType(cp)) {
            case Character.CONTROL, Character.FORMAT, Character.LINE_SEPARATOR, Character.PARAGRAPH_SEPARATOR -> true;
            default -> false;
        };
    }
}
