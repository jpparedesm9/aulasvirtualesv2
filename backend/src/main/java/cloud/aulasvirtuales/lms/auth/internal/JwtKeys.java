package cloud.aulasvirtuales.lms.auth.internal;

import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.proc.SecurityContext;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateCrtKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.RSAPublicKeySpec;
import java.util.Base64;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.stereotype.Component;

/**
 * Class: JwtKeys
 *
 * Clave RSA con la que se firman y verifican los JWT de acceso (RS256). Sale del PEM PKCS#8 configurado
 * ({@code AUTH_JWT_PRIVATE_KEY_PEM}); es obligatorio fuera de los perfiles {@code dev} y {@code test}, donde sin él se genera una clave
 * efímera (los tokens mueren al reiniciar). El decodificador exige firma, caducidad y el emisor configurado.
 */
@Component
public class JwtKeys {

    private static final Logger log = LoggerFactory.getLogger(JwtKeys.class);
    private final RSAKey rsaKey;
    private final JwtEncoder encoder;
    private final JwtDecoder decoder;

    public JwtKeys(AuthProperties props, Environment env) throws Exception {
        boolean blank = props.privateKeyPem() == null || props.privateKeyPem().isBlank();
        if (blank && !env.acceptsProfiles(Profiles.of("dev", "test"))) {
            throw new IllegalStateException("AUTH_JWT_PRIVATE_KEY_PEM es obligatoria fuera de dev/test");
        }
        KeyPair pair = blank ? generate() : parse(props.privateKeyPem());
        this.rsaKey = new RSAKey.Builder((RSAPublicKey) pair.getPublic()).privateKey(pair.getPrivate()).keyID(props.keyId()).build();
        JWKSource<SecurityContext> source = new ImmutableJWKSet<>(new JWKSet(rsaKey));
        this.encoder = new NimbusJwtEncoder(source);
        NimbusJwtDecoder nimbus = NimbusJwtDecoder.withPublicKey((RSAPublicKey) pair.getPublic()).build();
        nimbus.setJwtValidator(JwtValidators.createDefaultWithIssuer(props.issuer()));
        this.decoder = nimbus;
    }

    private static KeyPair generate() throws Exception {
        log.warn("AUTH_JWT_PRIVATE_KEY_PEM no configurada: clave RSA efímera (solo desarrollo/pruebas; los tokens mueren al reiniciar)");
        KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
        g.initialize(2048);
        return g.generateKeyPair();
    }

    private static KeyPair parse(String pem) throws Exception {
        String body = pem.replace("-----BEGIN PRIVATE KEY-----", "").replace("-----END PRIVATE KEY-----", "")
                .replace("\\n", "").replaceAll("\\s", "");
        KeyFactory kf = KeyFactory.getInstance("RSA");
        RSAPrivateCrtKey priv = (RSAPrivateCrtKey) kf.generatePrivate(new PKCS8EncodedKeySpec(Base64.getDecoder().decode(body)));
        RSAPublicKey pub = (RSAPublicKey) kf.generatePublic(new RSAPublicKeySpec(priv.getModulus(), priv.getPublicExponent()));
        return new KeyPair(pub, priv);
    }

    /**
     * Function: encoder
     *
     * Returns:
     *
     *    El codificador que firma con la clave privada.
     */
    public JwtEncoder encoder() { return encoder; }
    /**
     * Function: decoder
     *
     * Returns:
     *
     *    El decodificador que verifica firma, caducidad y emisor.
     */
    public JwtDecoder decoder() { return decoder; }
    public String keyId() { return rsaKey.getKeyID(); }
    /**
     * Function: jwks
     *
     * Returns:
     *
     *    El conjunto JWKS con solo la clave pública, para publicarlo.
     */
    public Map<String, Object> jwks() { return new JWKSet(rsaKey.toPublicJWK()).toJSONObject(); }
}
