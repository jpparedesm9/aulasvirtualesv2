package cloud.aulasvirtuales.lms.pagoplux.internal;

/**
 * Descripción que viaja al Paybox como parámetro: sin {@code &} ni {@code =} (romperían la lista de parámetros) y de 120 caracteres
 * como máximo, las mismas reglas del CHECK de {@code payment_intent.description}.
 */
public final class DescriptionSanitizer {

    static final int MAX_LENGTH = 120;

    private DescriptionSanitizer() { }

    public static String clean(String raw) {
        if (raw == null) return "";
        String s = raw.replaceAll("[&=]", "").replaceAll("\\s+", " ").strip();
        if (s.length() <= MAX_LENGTH) return s;
        int end = MAX_LENGTH;
        // no deja a medias un par suplente (emoji): el corte caería entre sus dos mitades
        if (Character.isHighSurrogate(s.charAt(end - 1))) end--;
        return s.substring(0, end).stripTrailing();
    }
}
