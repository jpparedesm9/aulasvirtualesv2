package cloud.aulasvirtuales.lms.auth.internal;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("app.auth")
public record AuthProperties(String issuer, Duration accessTokenTtl, Duration refreshTokenTtl,
                             String privateKeyPem, String keyId, String resetPath, Duration platformTokenTtl) { }
