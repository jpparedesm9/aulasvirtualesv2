package cloud.aulasvirtuales.lms.billing;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.util.Set;

/**
 * Class: CancelReason
 *
 * Motivo opcional de una baja: un código de una lista corta y un texto libre. Vive en la raíz de {@code billing} porque lo usan
 * las membresías y el plan de la institución, cada uno con su propia lista de códigos.
 *
 * Parameters:
 *
 *    code - Código de la lista; nulo si no se eligió.
 *    text - Texto libre ya recortado, de {@value #MAX_TEXT} caracteres como máximo; nulo si no se escribió.
 */
public record CancelReason(String code, String text) {

    /**
     * Constant: NONE
     *
     * Sin motivo.
     */
    public static final CancelReason NONE = new CancelReason(null, null);
    public static final int MAX_TEXT = 500;
    /**
     * Constant: MEMBER_CODES
     *
     * Códigos que puede elegir el miembro (spec §4.2): precio, no la uso, el contenido, problemas técnicos, otro.
     */
    public static final Set<String> MEMBER_CODES = Set.of("PRICE", "NOT_USING", "CONTENT", "TECHNICAL", "OTHER");

    /**
     * Constant: PLAN_CODES
     *
     * Códigos que puede elegir la institución al cancelar su plan (spec §4.6): precio, no lo usamos, nos falta una función, cambiamos de plataforma, otro.
     */
    public static final Set<String> PLAN_CODES = Set.of("PRICE", "NOT_USING", "MISSING_FEATURE", "SWITCHING", "OTHER");

    /**
     * Function: member
     *
     * Motivo de un miembro: valida contra {@link #MEMBER_CODES}.
     *
     * Parameters:
     *
     *    code - Código elegido, o nulo.
     *    text - Texto libre, o nulo.
     *
     * Throws:
     *
     *    DomainException - {@code VALIDATION}, como en {@link #of}.
     */
    public static CancelReason member(String code, String text) { return of(code, text, MEMBER_CODES); }

    /**
     * Function: plan
     *
     * Motivo de la baja del plan de la institución: valida contra {@link #PLAN_CODES}.
     *
     * Parameters:
     *
     *    code - Código elegido, o nulo.
     *    text - Texto libre, o nulo.
     *
     * Throws:
     *
     *    DomainException - {@code VALIDATION}, como en {@link #of}.
     */
    public static CancelReason plan(String code, String text) { return of(code, text, PLAN_CODES); }

    /**
     * Function: of
     *
     * Normaliza y valida: el código vacío y el texto en blanco cuentan como ausentes y el texto se recorta. Un código fuera de
     * {@code allowed} o un texto de más de {@value #MAX_TEXT} caracteres: {@code VALIDATION}.
     *
     * Parameters:
     *
     *    code    - Código elegido, o nulo.
     *    text    - Texto libre, o nulo.
     *    allowed - Códigos admitidos.
     *
     * Returns:
     *
     *    El motivo normalizado.
     *
     * Throws:
     *
     *    DomainException - {@code VALIDATION} con {@code reasonCode} o {@code reasonText} como argumento.
     */
    public static CancelReason of(String code, String text, Set<String> allowed) {
        String c = code == null || code.isBlank() ? null : code;
        String x = text == null || text.isBlank() ? null : text.strip();
        if (c != null && !allowed.contains(c)) throw new DomainException(ErrorCode.VALIDATION, "reasonCode");
        if (x != null && x.length() > MAX_TEXT) throw new DomainException(ErrorCode.VALIDATION, "reasonText");
        return new CancelReason(c, x);
    }
}
