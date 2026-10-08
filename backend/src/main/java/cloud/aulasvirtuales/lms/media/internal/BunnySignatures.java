package cloud.aulasvirtuales.lms.media.internal;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** Firmas de Bunny Stream (spec §5). Todas en hex minúsculas; las claves nunca salen de aquí ni se registran. */
public final class BunnySignatures {
    private static final HexFormat HEX = HexFormat.of();

    private BunnySignatures() { }

    /** Firma de la subida TUS: SHA256_HEX(libraryId + apiKey + expire + videoId). */
    public static String tusSignature(String libraryId, String apiKey, long expire, String videoId) {
        return sha256Hex(libraryId + apiKey + expire + videoId);
    }

    /** Token del reproductor con autenticación por token: SHA256_HEX(tokenKey + videoId + expires). */
    public static String playbackToken(String tokenKey, String videoId, long expires) {
        return sha256Hex(tokenKey + videoId + expires);
    }

    /** HMAC-SHA256 del cuerpo EXACTO del webhook con la clave de solo lectura. */
    public static String hmacSha256Hex(String key, byte[] body) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HEX.formatHex(mac.doFinal(body));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HmacSHA256 no disponible", e);
        }
    }

    static String sha256Hex(String value) {
        try {
            return HEX.formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("SHA-256 no disponible", e);
        }
    }
}
