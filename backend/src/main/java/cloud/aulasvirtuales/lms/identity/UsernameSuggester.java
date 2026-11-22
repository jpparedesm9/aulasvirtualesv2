package cloud.aulasvirtuales.lms.identity;

import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.Locale;

/**
 * Class: UsernameSuggester
 *
 * Nombre de usuario generado a partir de un correo, para las cuentas que nacen sin que la persona lo elija.
 */
public final class UsernameSuggester {

    private static final SecureRandom RANDOM = new SecureRandom();

    private UsernameSuggester() { }

    /**
     * Function: fromEmail
     *
     * Usuario derivado del correo ({@code [a-z0-9._-]}, 3–40) más un sufijo aleatorio: nunca choca en la práctica y no revela nada.
     *
     * Parameters:
     *
     *    email - Correo del que se toma la parte local; si queda de menos de 3 caracteres se usa {@code socio}.
     *
     * Returns:
     *
     *    El usuario, con la forma {@code local-xxxxxx} (sufijo de 6 dígitos hexadecimales).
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
