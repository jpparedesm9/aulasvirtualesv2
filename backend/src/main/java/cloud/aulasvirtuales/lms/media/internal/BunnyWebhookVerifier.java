package cloud.aulasvirtuales.lms.media.internal;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Locale;

/**
 * Verificación del webhook de Bunny Stream (spec §5): HMAC-SHA256 del cuerpo EXACTO con la clave de solo lectura, versión v1,
 * comparación en tiempo constante. Una clave vacía nunca verifica nada. Ni la clave ni la firma salen de aquí.
 */
public final class BunnyWebhookVerifier {
    public static final String SIGNATURE = "X-BunnyStream-Signature";
    public static final String VERSION = "X-BunnyStream-Signature-Version";
    public static final String ALGORITHM = "X-BunnyStream-Signature-Algorithm";

    private BunnyWebhookVerifier() { }

    public static boolean verify(String readonlyKey, byte[] body, String signature, String version, String algorithm) {
        if (readonlyKey == null || readonlyKey.isBlank() || body == null || signature == null) return false;
        if (!"v1".equals(version) || algorithm == null || !"hmac-sha256".equals(algorithm.toLowerCase(Locale.ROOT))) return false;
        byte[] expected = BunnySignatures.hmacSha256Hex(readonlyKey, body).getBytes(StandardCharsets.US_ASCII);
        byte[] given = signature.trim().toLowerCase(Locale.ROOT).getBytes(StandardCharsets.US_ASCII);
        return MessageDigest.isEqual(expected, given);
    }
}
