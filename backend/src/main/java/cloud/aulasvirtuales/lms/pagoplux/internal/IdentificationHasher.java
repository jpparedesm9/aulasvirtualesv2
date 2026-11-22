package cloud.aulasvirtuales.lms.pagoplux.internal;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.stereotype.Component;

/**
 * Class: IdentificationHasher
 *
 * Hexadecimal HMAC-SHA256 of the payer's identification, with the pepper {@code app.pagoplux.hash-pepper} (spec §4.2): only this digest of
 * the identification is stored, never the number. It receives the already normalized identification
 * ({@link cloud.aulasvirtuales.lms.pagoplux.EcuadorId#normalize}).
 */
@Component
public class IdentificationHasher {

    private static final String ALGORITHM = "HmacSHA256";
    private final PagoPluxProperties props;

    public IdentificationHasher(PagoPluxProperties props) { this.props = props; }

    /**
     * Function: hash
     *
     * Computes the identification's digest.
     *
     * Parameters:
     *
     *    normalizedId - Already normalized identification.
     *
     * Returns:
     *
     *    The hexadecimal HMAC-SHA256.
     *
     * Throws:
     *
     *    IllegalStateException - If no pepper is configured or the algorithm is not available.
     */
    public String hash(String normalizedId) {
        if (!props.hasPepper()) throw new IllegalStateException("PagoPlux sin pimienta: falta app.pagoplux.hash-pepper");
        try {
            Mac mac = Mac.getInstance(ALGORITHM);
            mac.init(new SecretKeySpec(props.hashPepper().getBytes(StandardCharsets.UTF_8), ALGORITHM));
            return HexFormat.of().formatHex(mac.doFinal(normalizedId.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HMAC-SHA256 no disponible", e);
        }
    }
}
