package cloud.aulasvirtuales.lms.shared.web;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Class: ProxyProperties
 *
 * Configuración {@code app.proxy.*} de {@link TrustedProxyResolver}. Un número de saltos negativo se rechaza al arrancar; el token se recorta.
 *
 * Parameters:
 *
 *    trustedHops - Proxies de confianza delante de la aplicación (cada uno añade una entrada a X-Forwarded-For);
 *                   0 = la IP del cliente es la del socket.
 *    token       - Secreto compartido con el BFF; si la petición trae X-Proxy-Token igual, X-Forwarded-For (una IP) y
 *                  X-Forwarded-Host se aceptan tal cual.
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
