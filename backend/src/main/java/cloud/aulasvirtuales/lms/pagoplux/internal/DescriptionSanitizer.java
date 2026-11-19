package cloud.aulasvirtuales.lms.pagoplux.internal;

/**
 * Descripción que viaja al Paybox como parámetro: pasa por el saneador común ({@link ParamSanitizer}: sin {@code & = { } < >} ni
 * caracteres de control) y mide 120 caracteres como máximo, las mismas reglas del CHECK de {@code payment_intent.description}.
 */
public final class DescriptionSanitizer {

    static final int MAX_LENGTH = 120;

    private DescriptionSanitizer() { }

    public static String clean(String raw) { return ParamSanitizer.clean(raw, MAX_LENGTH); }
}
