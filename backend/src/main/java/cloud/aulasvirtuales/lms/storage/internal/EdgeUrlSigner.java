package cloud.aulasvirtuales.lms.storage.internal;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Instant;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Token del Worker de entrega: {@code sig = HMAC-SHA256(secret, "v1\n" + key + "\n" + exp)} en hex minúsculas, {@code exp} en
 * segundos epoch. El Worker ({@code media-worker/src/token.ts}) verifica con la misma fórmula; el vector compartido vive en las pruebas
 * de ambos. La clave nunca sale de aquí ni se registra.
 */
public final class EdgeUrlSigner {
    private static final HexFormat HEX = HexFormat.of();

    private EdgeUrlSigner() { }

    public static String sign(String secret, String key, long exp) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HEX.formatHex(mac.doFinal(("v1\n" + key + "\n" + exp).getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HmacSHA256 no disponible", e);
        }
    }

    /** {@code <base>/v/<key>?exp=<epoch>&sig=<hex>}; la base pierde cualquier barra final. */
    public static String url(String baseUrl, String secret, String key, Instant expiresAt) {
        long exp = expiresAt.getEpochSecond();
        return baseUrl.replaceAll("/+$", "") + "/v/" + key + "?exp=" + exp + "&sig=" + sign(secret, key, exp);
    }
}
