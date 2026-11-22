package cloud.aulasvirtuales.lms.certificate.internal;

import java.security.SecureRandom;
import java.util.Locale;
import org.springframework.stereotype.Component;

/**
 * Class: CodeGenerator
 *
 * A certificate's code (spec front C §6.5): 12 random characters from the Crockford alphabet without I, L, O or U (60 bits, not
 * guessable and easy to dictate), in three groups: {@code K7P3-9QX2-M4TD}. Unique across the whole installation: guaranteed by the index
 * {@code certificate_code_uq} and whoever inserts retries with another on a collision.
 */
@Component
class CodeGenerator {

    static final String ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ";

    private static final int GROUPS = 3;
    private static final int GROUP_LENGTH = 4;

    private final SecureRandom random = new SecureRandom();

    /** A new code, {@code XXXX-XXXX-XXXX}. */
    String next() {
        StringBuilder code = new StringBuilder(GROUPS * (GROUP_LENGTH + 1));
        for (int g = 0; g < GROUPS; g++) {
            if (g > 0) code.append('-');
            for (int i = 0; i < GROUP_LENGTH; i++) code.append(ALPHABET.charAt(random.nextInt(ALPHABET.length())));
        }
        return code.toString();
    }

    /**
     * What someone typed, ready to compare: uppercase, without spaces or hyphens, with the confusable letters already
     * swapped ({@code O}→{@code 0}, {@code I} and {@code L}→{@code 1}). Null ⇒ empty.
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
