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
 * HMAC-SHA256 en hexadecimal de la identificación del pagador, con la pimienta {@code app.pagoplux.hash-pepper} (spec §4.2): de la
 * identificación solo se guarda este resumen, nunca el número. Recibe la identificación ya normalizada ({@link cloud.aulasvirtuales.lms.pagoplux.EcuadorId#normalize}).
 */
@Component
public class IdentificationHasher {

    private static final String ALGORITHM = "HmacSHA256";
    private final PagoPluxProperties props;

    public IdentificationHasher(PagoPluxProperties props) { this.props = props; }

    /**
     * Function: hash
     *
     * Calcula el resumen de la identificación.
     *
     * Parameters:
     *
     *    normalizedId - Identificación ya normalizada.
     *
     * Returns:
     *
     *    El HMAC-SHA256 en hexadecimal.
     *
     * Throws:
     *
     *    IllegalStateException - Si no hay pimienta configurada o el algoritmo no está disponible.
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
