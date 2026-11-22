package cloud.aulasvirtuales.lms.shared.web;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Class: ProxyProperties
 *
 * {@code app.proxy.*} configuration of {@link TrustedProxyResolver}. A negative number of hops is rejected at startup; the token is trimmed.
 *
 * Parameters:
 *
 *    trustedHops - Trusted proxies in front of the application (each one adds an entry to X-Forwarded-For);
 *                   0 = the client IP is the socket's.
 *    token       - Secret shared with the BFF; if the request carries an equal X-Proxy-Token, X-Forwarded-For (one IP) and
 *                  X-Forwarded-Host are accepted as they are.
 *
 * See Also:
 *
 *    docs/deploy.md §0.4
 */
@ConfigurationProperties("app.proxy")
public record ProxyProperties(int trustedHops, String token) {
    public ProxyProperties {
        if (trustedHops < 0) throw new IllegalArgumentException("app.proxy.trusted-hops no puede ser negativo");
        token = token == null ? "" : token.trim();
    }
    public boolean hasToken() { return !token.isEmpty(); }
}
