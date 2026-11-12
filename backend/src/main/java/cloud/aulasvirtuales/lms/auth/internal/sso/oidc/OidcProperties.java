package cloud.aulasvirtuales.lms.auth.internal.sso.oidc;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * callbackBaseUrl: origen del que cuelga el {@code redirect_uri} ({@code <base>/sso/callback/{provider}}).
 * googleIssuer: emisor de Google. microsoftAuthority: autoridad de Microsoft sin la ruta {@code /common/v2.0}.
 * timeout: tope de cada llamada al proveedor. flowTtl: vida del flujo en curso. passTtl: vida del pase de un solo uso.
 */
@ConfigurationProperties("app.sso")
public record OidcProperties(String callbackBaseUrl, String googleIssuer, String microsoftAuthority,
                             Duration timeout, Duration flowTtl, Duration passTtl) {

    public OidcProperties {
        if (callbackBaseUrl == null || callbackBaseUrl.isBlank()) callbackBaseUrl = "https://aulasvirtuales.cloud";
        if (googleIssuer == null || googleIssuer.isBlank()) googleIssuer = "https://accounts.google.com";
        if (microsoftAuthority == null || microsoftAuthority.isBlank()) microsoftAuthority = "https://login.microsoftonline.com";
        if (timeout == null) timeout = Duration.ofSeconds(10);
        if (flowTtl == null) flowTtl = Duration.ofMinutes(10);
        if (passTtl == null) passTtl = Duration.ofSeconds(60);
    }

    /** {@code <callbackBaseUrl sin barras finales>/sso/callback/{provider}}: el {@code redirect_uri} registrado en el proveedor. */
    public String redirectUri(String provider) {
        return callbackBaseUrl.replaceAll("/+$", "") + "/sso/callback/" + provider;
    }
}
