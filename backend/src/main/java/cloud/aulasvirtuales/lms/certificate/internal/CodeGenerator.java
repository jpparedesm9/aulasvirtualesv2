package cloud.aulasvirtuales.lms.certificate.internal;

import java.security.SecureRandom;
import java.util.Locale;
import org.springframework.stereotype.Component;

/**
 * Class: CodeGenerator
 *
 * Código de un certificado (spec frente C §6.5): 12 caracteres al azar del alfabeto de Crockford sin I, L, O ni U (60 bits, no
 * adivinable y fácil de dictar), en tres grupos: {@code K7P3-9QX2-M4TD}. Único en toda la instalación: lo garantiza el índice
 * {@code certificate_code_uq} y quien inserta reintenta con otro ante un choque.
 */
@Component
class CodeGenerator {

    static final String ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ";

    private static final int GROUPS = 3;
    private static final int GROUP_LENGTH = 4;

    private final SecureRandom random = new SecureRandom();

    /** Un código nuevo, {@code XXXX-XXXX-XXXX}. */
    String next() {
        StringBuilder code = new StringBuilder(GROUPS * (GROUP_LENGTH + 1));
        for (int g = 0; g < GROUPS; g++) {
            if (g > 0) code.append('-');
            for (int i = 0; i < GROUP_LENGTH; i++) code.append(ALPHABET.charAt(random.nextInt(ALPHABET.length())));
        }
        return code.toString();
    }

    /**
     * Lo que alguien escribió, listo para comparar: en mayúsculas, sin espacios ni guiones, con las letras que se confunden ya
     * cambiadas ({@code O}→{@code 0}, {@code I} y {@code L}→{@code 1}). Nulo ⇒ vacío.
     */
    static String normalize(String typed) {
        if (typed == null) return "";
        StringBuilder out = new StringBuilder(typed.length());
        for (char c : typed.toUpperCase(Locale.ROOT).toCharArray()) {
            if (Character.isWhitespace(c) || c == '-') continue;
            out.append(switch (c) {
                case 'O' -> '0';
                case 'I', 'L' -> '1';
                default -> c;
            });
        }
        return out.toString();
    }
}
