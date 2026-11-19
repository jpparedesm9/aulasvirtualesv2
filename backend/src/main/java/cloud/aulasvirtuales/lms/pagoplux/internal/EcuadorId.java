package cloud.aulasvirtuales.lms.pagoplux.internal;

/**
 * Cédula ecuatoriana y RUC de persona natural. Solo valida la forma y el dígito verificador: no consulta ningún registro civil.
 * Cédula: 10 dígitos, provincia 01–24 o 30, tercer dígito menor que 6 y módulo 10 con los coeficientes 2,1,2,1,2,1,2,1,2 (un producto
 * mayor que 9 resta 9). RUC de persona natural: la cédula más el establecimiento {@code 001} (13 dígitos).
 */
public final class EcuadorId {

    private static final int[] COEFFICIENTS = {2, 1, 2, 1, 2, 1, 2, 1, 2};

    private EcuadorId() { }

    /** Quita espacios y guiones: la forma en la que se compara y se aplica el HMAC. {@code null} es la cadena vacía. */
    public static String normalize(String raw) {
        return raw == null ? "" : raw.replaceAll("[\\s-]", "");
    }

    public static boolean isValid(String raw) {
        String id = normalize(raw);
        if (!id.matches("\\d+")) return false;
        return switch (id.length()) {
            case 10 -> validIdentityCard(id);
            case 13 -> id.endsWith("001") && validIdentityCard(id.substring(0, 10));
            default -> false;
        };
    }

    private static boolean validIdentityCard(String card) {
        int province = Integer.parseInt(card.substring(0, 2));
        if ((province < 1 || province > 24) && province != 30) return false;
        if (card.charAt(2) - '0' >= 6) return false;
        int sum = 0;
        for (int i = 0; i < COEFFICIENTS.length; i++) {
            int product = (card.charAt(i) - '0') * COEFFICIENTS[i];
            sum += product > 9 ? product - 9 : product;
        }
        return (10 - sum % 10) % 10 == card.charAt(9) - '0';
    }
}
