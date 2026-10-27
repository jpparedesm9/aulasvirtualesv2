// Verificador de webhooks de VideoProcessor para Java 21+. Solo java.base: sin dependencias.
// Sin `package` para poder compilarlo suelto; al copiarlo a tu proyecto añade tu paquete (p. ej. `package com.example.video;`).
//
// Interopera EXACTAMENTE con `signWebhook` del gateway (gateway/src/crypto.ts):
//   X-Video-Signature = "sha256=" + hex(HMAC-SHA256(secreto, X-Video-Timestamp + "." + cuerpo))
// El cuerpo es el CRUDO, byte a byte, tal como llegó: nunca un JSON parseado y vuelto a serializar.

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.regex.Pattern;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

public final class VerifyWebhook {

    /** Ventana anti-replay por defecto, en segundos y en ambos sentidos. */
    public static final long DEFAULT_TOLERANCE_SEC = 300;

    private static final String HMAC = "HmacSHA256";
    // Con matches() la expresión debe cubrir TODO el texto (un "\n" final no pasa).
    private static final Pattern SIGNATURE = Pattern.compile("sha256=([0-9a-f]{64})");
    // Entero decimal canónico (sin signo, espacios, ceros a la izquierda ni fracción): el gateway envía String(segundos).
    private static final Pattern TIMESTAMP = Pattern.compile("0|[1-9][0-9]{0,14}");

    private VerifyWebhook() {}

    /**
     * @param secret          secreto de webhook del proyecto (se muestra una sola vez al crearlo o rotarlo)
     * @param timestampHeader valor del header {@code X-Video-Timestamp} (segundos Unix, como texto)
     * @param rawBody         cuerpo crudo de la petición, decodificado como UTF-8 (mejor aún: usa la sobrecarga con {@code byte[]})
     * @param signatureHeader valor del header {@code X-Video-Signature} ({@code sha256=<64 hex en minúsculas>})
     * @param nowSec          hora actual del receptor en segundos Unix ({@code System.currentTimeMillis() / 1000})
     * @param toleranceSec    ventana anti-replay en ambos sentidos (usa {@link #DEFAULT_TOLERANCE_SEC})
     * @return {@code true} solo si la firma es válida y el timestamp está dentro de la ventana; nunca lanza por entradas mal formadas
     */
    public static boolean verify(
            String secret, String timestampHeader, String rawBody, String signatureHeader, long nowSec, long toleranceSec) {
        if (rawBody == null) {
            return false;
        }
        return verify(secret, timestampHeader, rawBody.getBytes(StandardCharsets.UTF_8), signatureHeader, nowSec, toleranceSec);
    }

    /** Igual que la anterior, con los bytes del cuerpo tal como llegaron (recomendado: no depende de ninguna decodificación). */
    public static boolean verify(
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
