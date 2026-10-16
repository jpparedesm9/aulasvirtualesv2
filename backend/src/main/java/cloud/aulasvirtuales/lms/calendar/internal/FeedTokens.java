package cloud.aulasvirtuales.lms.calendar.internal;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;

/** El token secreto del enlace de suscripción: 32 bytes aleatorios en base64url (43 caracteres); en la base solo se guarda su SHA-256. */
public final class FeedTokens {
    public static final int LENGTH = 43;
    private static final SecureRandom RANDOM = new SecureRandom();

    private FeedTokens() { }

    public static String newToken() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    /** SHA-256 en hexadecimal (64 caracteres). */
    public static String hash(String token) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** ¿Tiene la forma de un token (43 caracteres {@code [A-Za-z0-9_-]})? Se comprueba antes de tocar la base. */
    public static boolean wellFormed(String token) {
        if (token == null || token.length() != LENGTH) return false;
        for (int i = 0; i < token.length(); i++) {
            char c = token.charAt(i);
            boolean ok = (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_' || c == '-';
            if (!ok) return false;
        }
        return true;
    }
}
