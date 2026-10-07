package cloud.aulasvirtuales.lms.auth.internal;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * refreshReuseGrace: ventana tras una rotación en la que volver a presentar el token ya rotado se responde
 * TOKEN_INVALID sin revocar la familia (carreras legítimas entre pestañas, prefetch y temporizadores).
 */
@ConfigurationProperties("app.auth")
public record AuthProperties(String issuer, Duration accessTokenTtl, Duration refreshTokenTtl,
                             String privateKeyPem, String keyId, String resetPath, Duration platformTokenTtl,
                             Duration refreshReuseGrace) {

    public AuthProperties {
        if (refreshReuseGrace == null) refreshReuseGrace = Duration.ofSeconds(30);
    }
}
