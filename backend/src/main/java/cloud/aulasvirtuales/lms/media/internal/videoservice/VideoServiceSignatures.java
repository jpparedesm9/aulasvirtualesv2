package cloud.aulasvirtuales.lms.media.internal.videoservice;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.regex.Pattern;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Firmas del servicio de vídeo. {@link #verifyWebhook} es la copia del verificador de referencia del contrato
 * (docs/integration/video-service/VerifyWebhook.java): X-Video-Signature = "sha256=" + hex(HMAC-SHA256(secreto, ts + "." + cuerpo crudo)).
 * Los secretos nunca salen de aquí ni se registran.
 */
public final class VideoServiceSignatures {

    /** Ventana anti-replay por defecto, en segundos y en ambos sentidos. */
    public static final long DEFAULT_TOLERANCE_SEC = 300;

    private static final String HMAC = "HmacSHA256";
    // Con matches() la expresión debe cubrir TODO el texto (un "\n" final no pasa).
    private static final Pattern SIGNATURE = Pattern.compile("sha256=([0-9a-f]{64})");
    // Entero decimal canónico (sin signo, espacios, ceros a la izquierda ni fracción): el gateway envía String(segundos).
    private static final Pattern TIMESTAMP = Pattern.compile("0|[1-9][0-9]{0,14}");

    private VideoServiceSignatures() { }

    /** Token de reproducción v1: hex(HMAC-SHA256(secreto en UTF-8, "v1\n" + videoId + "\n" + exp)). El secreto NO se decodifica de hex. */
    public static String playbackToken(String secret, String videoId, long exp) {
        try {
            Mac mac = Mac.getInstance(HMAC);
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), HMAC));
            return HexFormat.of().formatHex(mac.doFinal(("v1\n" + videoId + "\n" + exp).getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HmacSHA256 no disponible", e);
        }
    }

    /**
     * @param secret          secreto de webhook del proyecto
     * @param timestampHeader valor de {@code X-Video-Timestamp} (segundos Unix, como texto)
     * @param rawBody         cuerpo crudo de la petición, byte a byte
     * @param signatureHeader valor de {@code X-Video-Signature} ({@code sha256=<64 hex en minúsculas>})
     * @param nowSec          hora actual en segundos Unix
     * @param toleranceSec    ventana anti-replay en ambos sentidos
     * @return {@code true} solo si la firma es válida y el timestamp está dentro de la ventana; nunca lanza por entradas mal formadas
     */
    public static boolean verifyWebhook(
            String secret, String timestampHeader, byte[] rawBody, String signatureHeader, long nowSec, long toleranceSec) {
        if (secret == null || secret.isEmpty() || timestampHeader == null || rawBody == null || signatureHeader == null) {
            return false; // sin secreto configurado no se acepta nada
        }
        if (toleranceSec < 0 || !TIMESTAMP.matcher(timestampHeader).matches()) {
            return false;
        }
        var signature = SIGNATURE.matcher(signatureHeader);
        if (!signature.matches()) {
            return false;
        }
        long diff = nowSec - Long.parseLong(timestampHeader);
        if (diff > toleranceSec || diff < -toleranceSec) {
            return false;
        }
        try {
            Mac mac = Mac.getInstance(HMAC);
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), HMAC));
            mac.update((timestampHeader + ".").getBytes(StandardCharsets.UTF_8));
            mac.update(rawBody);
            byte[] expected = mac.doFinal();
            byte[] provided = HexFormat.of().parseHex(signature.group(1));
            // Ambos miden 32 bytes: la comparación es en tiempo constante.
            return MessageDigest.isEqual(expected, provided);
        } catch (GeneralSecurityException e) {
            return false;
        }
    }
}
