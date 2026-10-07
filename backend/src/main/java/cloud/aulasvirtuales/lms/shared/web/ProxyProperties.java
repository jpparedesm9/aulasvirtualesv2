package cloud.aulasvirtuales.lms.shared.web;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Número de proxies de confianza delante de la aplicación (cada uno añade una entrada a X-Forwarded-For).
 * 0 = sin proxy: la IP del cliente es la del socket. Ver docs/deploy.md §0.4.
 */
@ConfigurationProperties("app.proxy")
public record ProxyProperties(int trustedHops) {
    public ProxyProperties {
        if (trustedHops < 0) throw new IllegalArgumentException("app.proxy.trusted-hops no puede ser negativo");
    }
}
