package cloud.aulasvirtuales.lms.auth.internal.sso.oidc;

import java.time.Duration;
import java.util.Locale;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Class: OidcProperties
 *
 * Settings of Google and Microsoft sign-in ({@code app.sso}).
 *
 * Parameters:
 *
 *    callbackBaseUrl    - Origin the {@code redirect_uri} hangs from ({@code <base>/sso/callback/{provider}}).
 *    googleIssuer       - Google's issuer.
 *    microsoftAuthority - Microsoft's authority without the {@code /common/v2.0} path.
 *    timeout            - Cap of each call to the provider.
 *    flowTtl            - Lifetime of the in-progress flow.
 *    passTtl            - Lifetime of the one-time pass.
 *    returnScheme       - Scheme of the way back from the central return to the institution's host
 *                         ({@code <returnScheme>://<host>[:<returnPort>]/…}); {@code https} by default, {@code http} in dev and e2e.
 *    returnPort         - Port of that way back; none by default, {@code 3000} in dev and e2e.
 *    appReturnScheme    - Custom URL scheme of the mobile app, where the flows it started return to; {@code aulasvirtuales} by default.
 *                         Web schemes are rejected, so an app return can never become a web redirect.
 */
@ConfigurationProperties("app.sso")
public record OidcProperties(String callbackBaseUrl, String googleIssuer, String microsoftAuthority,
                             Duration timeout, Duration flowTtl, Duration passTtl, String returnScheme, String returnPort,
                             String appReturnScheme) {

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
        appReturnScheme = appReturnScheme == null || appReturnScheme.isBlank() ? "aulasvirtuales" : appReturnScheme.trim();
        if (!appReturnScheme.matches("[a-z][a-z0-9+.-]*") || appReturnScheme.equals("http") || appReturnScheme.equals("https")) {
            throw new IllegalArgumentException("app.sso.app-return-scheme: a custom lowercase URL scheme, not http or https");
        }
    }

    /**
     * Function: returnOrigin
     *
     * Parameters:
     *
     *    host - Institution's host.
     *
     * Returns:
     *
     *    {@code <returnScheme>://<host>[:<returnPort>]}: origin of the way back to the institution (no trailing slash).
     */
    public String returnOrigin(String host) {
        return returnScheme + "://" + host + (returnPort.isEmpty() ? "" : ":" + returnPort);
    }

    /**
     * Function: appReturn
     *
     * Parameters:
     *
     *    query - Query string of the return, already safe to place in a URL.
     *
     * Returns:
     *
     *    {@code <appReturnScheme>://sso?<query>}: the way back to the mobile app.
     */
    public String appReturn(String query) {
        return appReturnScheme + "://sso?" + query;
    }

    /**
     * Function: redirectUri
     *
     * Parameters:
     *
     *    provider - Provider ({@code google} or {@code microsoft}).
     *
     * Returns:
     *
     *    {@code <callbackBaseUrl without trailing slashes>/sso/callback/{provider}}: the {@code redirect_uri} registered at the provider.
     */
    public String redirectUri(String provider) {
        return callbackBaseUrl.replaceAll("/+$", "") + "/sso/callback/" + provider;
    }
}
