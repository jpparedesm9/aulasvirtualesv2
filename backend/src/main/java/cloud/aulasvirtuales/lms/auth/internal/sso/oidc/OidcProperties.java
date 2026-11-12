package cloud.aulasvirtuales.lms.auth.internal.sso.oidc;

import java.time.Duration;
import java.util.Locale;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * callbackBaseUrl: origen del que cuelga el {@code redirect_uri} ({@code <base>/sso/callback/{provider}}).
 * googleIssuer: emisor de Google. microsoftAuthority: autoridad de Microsoft sin la ruta {@code /common/v2.0}.
 * timeout: tope de cada llamada al proveedor. flowTtl: vida del flujo en curso. passTtl: vida del pase de un solo uso.
 * returnScheme y returnPort: cómo se arma la vuelta del regreso central al host de la institución
 * ({@code <returnScheme>://<host>[:<returnPort>]/…}); por defecto {@code https} y sin puerto; en dev y e2e {@code http} y {@code 3000}.
 */
@ConfigurationProperties("app.sso")
public record OidcProperties(String callbackBaseUrl, String googleIssuer, String microsoftAuthority,
                             Duration timeout, Duration flowTtl, Duration passTtl, String returnScheme, String returnPort) {

    public OidcProperties {
        if (callbackBaseUrl == null || callbackBaseUrl.isBlank()) callbackBaseUrl = "https://aulasvirtuales.cloud";
        if (googleIssuer == null || googleIssuer.isBlank()) googleIssuer = "https://accounts.google.com";
        if (microsoftAuthority == null || microsoftAuthority.isBlank()) microsoftAuthority = "https://login.microsoftonline.com";
        if (timeout == null) timeout = Duration.ofSeconds(10);
        if (flowTtl == null) flowTtl = Duration.ofMinutes(10);
        if (passTtl == null) passTtl = Duration.ofSeconds(60);
        returnScheme = returnScheme == null || returnScheme.isBlank() ? "https" : returnScheme.trim().toLowerCase(Locale.ROOT);
        if (!returnScheme.equals("https") && !returnScheme.equals("http")) throw new IllegalArgumentException("app.sso.return-scheme: http or https");
        returnPort = returnPort == null || returnPort.isBlank() ? "" : returnPort.trim();
        if (!returnPort.isEmpty() && (!returnPort.matches("[1-9][0-9]{0,4}") || Integer.parseInt(returnPort) > 65535)) {
            throw new IllegalArgumentException("app.sso.return-port: 1-65535 or empty");
        }
    }

    /** {@code <returnScheme>://<host>[:<returnPort>]}: origen de la vuelta a la institución (sin barra final). */
    public String returnOrigin(String host) {
        return returnScheme + "://" + host + (returnPort.isEmpty() ? "" : ":" + returnPort);
    }

    /** {@code <callbackBaseUrl sin barras finales>/sso/callback/{provider}}: el {@code redirect_uri} registrado en el proveedor. */
    public String redirectUri(String provider) {
        return callbackBaseUrl.replaceAll("/+$", "") + "/sso/callback/" + provider;
    }
}
