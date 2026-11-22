package cloud.aulasvirtuales.lms.identity;

import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.Locale;

/**
 * Class: UsernameSuggester
 *
 * Username generated from an email, for accounts that are born without the person choosing one.
 */
public final class UsernameSuggester {

    private static final SecureRandom RANDOM = new SecureRandom();

    private UsernameSuggester() { }

    /**
     * Function: fromEmail
     *
     * Username derived from the email ({@code [a-z0-9._-]}, 3–40) plus a random suffix: it never collides in practice and reveals nothing.
     *
     * Parameters:
     *
     *    email - Email from which the local part is taken; if it ends up with fewer than 3 characters {@code socio} is used.
     *
     * Returns:
     *
     *    The username, shaped like {@code local-xxxxxx} (6-digit hexadecimal suffix).
     */
    public static String fromEmail(String email) {
        int at = email.indexOf('@');
        String local = (at > 0 ? email.substring(0, at) : email).toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9._-]", "");
        if (local.length() < 3) local = "socio";
        if (local.length() > 40) local = local.substring(0, 40);
        byte[] b = new byte[3];
        RANDOM.nextBytes(b);
        return local + "-" + HexFormat.of().formatHex(b);
    }
}
