package cloud.aulasvirtuales.lms.pagoplux;

import java.util.Optional;

/**
 * Class: EcuadorId
 *
 * Ecuadorian cédula and RUC (spec docs/superpowers/specs/2026-11-21-checkout-unico-y-perfiles-de-facturacion-diseno.md §5.4). It only
 * validates the form and the check digit: it consults no civil registry or the SRI.
 *
 * - Cédula: 10 digits, province 01–24 or 30, third digit less than 6 and modulus 10 with the coefficients 2,1,2,1,2,1,2,1,2 (a product
 *   greater than 9 subtracts 9).
 * - Natural-person RUC: the cédula plus an establishment other than {@code 000} (13 digits).
 * - Private-company RUC: 13 digits, valid province, third digit 9, modulus 11 with the coefficients 4,3,2,7,6,5,4,3,2 over the first nine
 *   and the check digit in the tenth digit; establishment other than {@code 000}.
 * - Public-entity RUC: 13 digits, valid province, third digit 6, modulus 11 with the coefficients 3,2,7,6,5,4,3,2 over the first eight and
 *   the check digit in the ninth digit; the last four other than {@code 0000}.
 */
public final class EcuadorId {

    /**
     * Enum: Kind
     *
     * The recognized identification type.
     */
    public enum Kind { CEDULA, RUC_NATURAL, RUC_COMPANY, RUC_PUBLIC }

    private static final int[] CARD_COEFFICIENTS = {2, 1, 2, 1, 2, 1, 2, 1, 2};
    private static final int[] COMPANY_COEFFICIENTS = {4, 3, 2, 7, 6, 5, 4, 3, 2};
    private static final int[] PUBLIC_COEFFICIENTS = {3, 2, 7, 6, 5, 4, 3, 2};

    private EcuadorId() { }

    /**
     * Function: normalize
     *
     * Removes spaces and hyphens: the form in which it is compared and the HMAC is applied. {@code null} is the empty string.
     *
     * Parameters:
     *
     *    raw - Identification as the user typed it.
     *
     * Returns:
     *
     *    The identification without spaces or hyphens.
     */
    public static String normalize(String raw) {
        return raw == null ? "" : raw.replaceAll("[\\s-]", "");
    }

    /**
     * Function: kind
     *
     * The identification's type (normalized first); empty if it is not a valid identification.
     *
     * Parameters:
     *
     *    raw - Unnormalized identification.
     *
     * Returns:
     *
     *    The recognized type, or empty.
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
     * Whether the identification is a valid cédula or RUC (see {@link #kind}).
     *
     * Parameters:
     *
     *    raw - Unnormalized identification.
     *
     * Returns:
     *
     *    True if {@link #kind} returns a type.
     */
    public static boolean isValid(String raw) { return kind(raw).isPresent(); }

    /**
     * Function: matches
     *
     * Whether the identification is valid and of the chosen type: {@code CEDULA} requires a cédula; {@code RUC}, any of the three RUCs. An
     * unknown or null type matches nothing.
     *
     * Parameters:
     *
     *    idType - {@code CEDULA} or {@code RUC}.
     *    raw    - Unnormalized identification.
     *
     * Returns:
     *
     *    True if the identification is valid and matches the type.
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

    /** The modulus 11 check digit of the first digits; 10 (which does not fit in one digit) matches none. */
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
