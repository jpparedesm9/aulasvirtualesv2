package cloud.aulasvirtuales.lms.pagoplux;

import java.util.Optional;

/**
 * Class: EcuadorId
 *
 * Cédula y RUC ecuatorianos (spec docs/superpowers/specs/2026-11-21-checkout-unico-y-perfiles-de-facturacion-diseno.md §5.4). Solo valida
 * la forma y el dígito verificador: no consulta ningún registro civil ni el SRI.
 *
 * - Cédula: 10 dígitos, provincia 01–24 o 30, tercer dígito menor que 6 y módulo 10 con los coeficientes 2,1,2,1,2,1,2,1,2 (un producto
 *   mayor que 9 resta 9).
 * - RUC de persona natural: la cédula más un establecimiento distinto de {@code 000} (13 dígitos).
 * - RUC de sociedad privada: 13 dígitos, provincia válida, tercer dígito 9, módulo 11 con los coeficientes 4,3,2,7,6,5,4,3,2 sobre los
 *   nueve primeros y el verificador en el décimo dígito; establecimiento distinto de {@code 000}.
 * - RUC de entidad pública: 13 dígitos, provincia válida, tercer dígito 6, módulo 11 con los coeficientes 3,2,7,6,5,4,3,2 sobre los ocho
 *   primeros y el verificador en el noveno dígito; los cuatro últimos distintos de {@code 0000}.
 */
public final class EcuadorId {

    /**
     * Enum: Kind
     *
     * El tipo de identificación reconocido.
     */
    public enum Kind { CEDULA, RUC_NATURAL, RUC_COMPANY, RUC_PUBLIC }

    private static final int[] CARD_COEFFICIENTS = {2, 1, 2, 1, 2, 1, 2, 1, 2};
    private static final int[] COMPANY_COEFFICIENTS = {4, 3, 2, 7, 6, 5, 4, 3, 2};
    private static final int[] PUBLIC_COEFFICIENTS = {3, 2, 7, 6, 5, 4, 3, 2};

    private EcuadorId() { }

    /**
     * Function: normalize
     *
     * Quita espacios y guiones: la forma en la que se compara y se aplica el HMAC. {@code null} es la cadena vacía.
     *
     * Parameters:
     *
     *    raw - Identificación tal como la escribió el usuario.
     *
     * Returns:
     *
     *    La identificación sin espacios ni guiones.
     */
    public static String normalize(String raw) {
        return raw == null ? "" : raw.replaceAll("[\\s-]", "");
    }

    /**
     * Function: kind
     *
     * El tipo de la identificación (normalizada primero); vacío si no es una identificación válida.
     *
     * Parameters:
     *
     *    raw - Identificación sin normalizar.
     *
     * Returns:
     *
     *    El tipo reconocido, o vacío.
     */
    public static Optional<Kind> kind(String raw) {
        String id = normalize(raw);
        if (!id.matches("\\d+")) return Optional.empty();
        return switch (id.length()) {
            case 10 -> validIdentityCard(id) ? Optional.of(Kind.CEDULA) : Optional.empty();
            case 13 -> rucKind(id);
            default -> Optional.empty();
        };
    }

    /**
     * Function: isValid
     *
     * Si la identificación es una cédula o un RUC válidos (ver {@link #kind}).
     *
     * Parameters:
     *
     *    raw - Identificación sin normalizar.
     *
     * Returns:
     *
     *    Verdadero si {@link #kind} devuelve un tipo.
     */
    public static boolean isValid(String raw) { return kind(raw).isPresent(); }

    /**
     * Function: matches
     *
     * Si la identificación es válida y del tipo elegido: {@code CEDULA} exige una cédula; {@code RUC}, cualquiera de los tres RUC. Un tipo
     * desconocido o nulo no coincide con nada.
     *
     * Parameters:
     *
     *    idType - {@code CEDULA} o {@code RUC}.
     *    raw    - Identificación sin normalizar.
     *
     * Returns:
     *
     *    Verdadero si la identificación es válida y corresponde al tipo.
     */
    public static boolean matches(String idType, String raw) {
        Optional<Kind> kind = kind(raw);
        if (kind.isEmpty() || idType == null) return false;
        return switch (idType) {
            case "CEDULA" -> kind.get() == Kind.CEDULA;
            case "RUC" -> kind.get() != Kind.CEDULA;
            default -> false;
        };
    }

    private static Optional<Kind> rucKind(String id) {
        if (!validProvince(id)) return Optional.empty();
        return switch (id.charAt(2)) {
            case '9' -> validCompanyRuc(id) ? Optional.of(Kind.RUC_COMPANY) : Optional.empty();
            case '6' -> validPublicRuc(id) ? Optional.of(Kind.RUC_PUBLIC) : Optional.empty();
            default -> !id.endsWith("000") && validIdentityCard(id.substring(0, 10)) ? Optional.of(Kind.RUC_NATURAL) : Optional.empty();
        };
    }

    private static boolean validCompanyRuc(String id) {
        return !id.endsWith("000") && modulo11(id, COMPANY_COEFFICIENTS) == id.charAt(9) - '0';
    }

    private static boolean validPublicRuc(String id) {
        return !id.endsWith("0000") && modulo11(id, PUBLIC_COEFFICIENTS) == id.charAt(8) - '0';
    }

    /** El verificador de módulo 11 de los primeros dígitos; 10 (que no cabe en un dígito) no coincide con ninguno. */
    private static int modulo11(String id, int[] coefficients) {
        int sum = 0;
        for (int i = 0; i < coefficients.length; i++) sum += (id.charAt(i) - '0') * coefficients[i];
        int rest = sum % 11;
        return rest == 0 ? 0 : 11 - rest;
    }

    private static boolean validProvince(String id) {
        int province = Integer.parseInt(id.substring(0, 2));
        return (province >= 1 && province <= 24) || province == 30;
    }

    private static boolean validIdentityCard(String card) {
        if (!validProvince(card)) return false;
        if (card.charAt(2) - '0' >= 6) return false;
        int sum = 0;
        for (int i = 0; i < CARD_COEFFICIENTS.length; i++) {
            int product = (card.charAt(i) - '0') * CARD_COEFFICIENTS[i];
            sum += product > 9 ? product - 9 : product;
        }
        return (10 - sum % 10) % 10 == card.charAt(9) - '0';
    }
}
