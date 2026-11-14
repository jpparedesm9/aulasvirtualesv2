package cloud.aulasvirtuales.lms.scorm.internal;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * El token del contenido SCORM, que va <b>en la ruta</b> del Worker ({@code /p/<token>/<ruta>} y {@code /player/<token>}). Formato de
 * Global Constraints (el Worker lo lee igual; la prueba {@code sharedVectorWithTheWorker} fija una cadena común):
 *
 * <pre>
 * token = "v1." + tenantId + "." + packageId + "." + userId + "." + base64url(origen, sin relleno) + "." + exp + "." + hex(sig)
 * sig   = HMAC-SHA256(clave, "v1\n" + tenantId + "/" + packageId + "\n" + userId + "\n" + origen + "\n" + exp)
 * </pre>
 *
 * La clave va en UTF-8; los UUID en su forma canónica (minúsculas); {@code exp} en segundos epoch, en decimal sin ceros a la izquierda, y el token vale mientras
 * {@code ahora < exp}; la firma en hexadecimal en minúsculas. Puro, sin Spring.
 */
public final class ContentTokens {

    /** Lo que firma el token: institución, paquete, persona, origen del aula y caducidad (segundos epoch). */
    public record Claims(UUID tenantId, UUID packageId, UUID userId, String origin, long exp) { }

    private static final String VERSION = "v1";
    private static final Pattern EXP = Pattern.compile("0|[1-9][0-9]{0,17}");
    private static final Pattern SIG = Pattern.compile("[0-9a-f]{64}");
    private static final Pattern B64URL = Pattern.compile("[A-Za-z0-9_-]+");

    private ContentTokens() { }

    public static String sign(String secret, UUID tenantId, UUID packageId, UUID userId, String origin, long exp) {
        String encodedOrigin = Base64.getUrlEncoder().withoutPadding().encodeToString(origin.getBytes(StandardCharsets.UTF_8));
        return VERSION + "." + tenantId + "." + packageId + "." + userId + "." + encodedOrigin + "." + exp + "."
                + HexFormat.of().formatHex(mac(secret, message(tenantId, packageId, userId, origin, exp)));
    }

    /**
     * Las afirmaciones del token si la firma cuadra (comparación en tiempo constante) y no caducó ({@code nowSeconds < exp}); vacío si
     * no, si la clave está vacía o si algún campo no tiene su forma exacta (UUID no canónico, relleno en el origen, firma en mayúsculas…).
     */
    public static Optional<Claims> verify(String secret, String token, long nowSeconds) {
        if (secret == null || secret.isEmpty() || token == null) return Optional.empty();
        String[] p = token.split("\\.", -1);
        if (p.length != 7 || !VERSION.equals(p[0]) || !EXP.matcher(p[5]).matches() || !SIG.matcher(p[6]).matches()
                || !B64URL.matcher(p[4]).matches()) {
            return Optional.empty();
        }
        UUID tenant = uuid(p[1]);
        UUID pkg = uuid(p[2]);
        UUID user = uuid(p[3]);
        if (tenant == null || pkg == null || user == null) return Optional.empty();
        String origin;
        try {
            origin = new String(Base64.getUrlDecoder().decode(p[4]), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
        long exp = Long.parseLong(p[5]);
        byte[] expected = HexFormat.of().formatHex(mac(secret, message(tenant, pkg, user, origin, exp))).getBytes(StandardCharsets.US_ASCII);
        if (!MessageDigest.isEqual(expected, p[6].getBytes(StandardCharsets.US_ASCII))) return Optional.empty();
        // La firma cubre el origen ya leído: el segmento tiene que ser además su base64url canónico (UTF-8 válido, bits de cola a cero),
        // así un mismo token no tiene dos escrituras válidas.
        if (!Base64.getUrlEncoder().withoutPadding().encodeToString(origin.getBytes(StandardCharsets.UTF_8)).equals(p[4])) return Optional.empty();
        if (nowSeconds >= exp) return Optional.empty();
        return Optional.of(new Claims(tenant, pkg, user, origin, exp));
    }

    private static String message(UUID tenantId, UUID packageId, UUID userId, String origin, long exp) {
        return VERSION + "\n" + tenantId + "/" + packageId + "\n" + userId + "\n" + origin + "\n" + exp;
    }

    private static byte[] mac(String secret, String message) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return mac.doFinal(message.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HmacSHA256 no disponible", e);
        }
    }

    /** El UUID si el texto es exactamente su forma canónica; si no, {@code null}. */
    private static UUID uuid(String s) {
        try {
            UUID u = UUID.fromString(s);
            return u.toString().equals(s) ? u : null;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
