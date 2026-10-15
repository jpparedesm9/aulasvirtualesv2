package cloud.aulasvirtuales.lms.storage.internal;

import java.net.URI;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Entrega de vídeo S3 por el borde (Worker {@code aulasvirtuales-media}, spec 2026-10-14): con {@code baseUrl} y {@code signingKey}
 * la reproducción firma URL del Worker; sin ellas, el GET prefirmado de R2 de siempre. {@code ttl} es la vigencia de la URL de
 * reproducción en ambos casos (1 h por omisión). La clave vive también en el Worker ({@code MEDIA_SIGNING_KEY}): por eso es entorno y no
 * un ajuste del portal.
 */
@ConfigurationProperties("app.storage.edge")
public record EdgeDeliveryProperties(String baseUrl, String signingKey, Duration ttl) {

    public EdgeDeliveryProperties {
        baseUrl = baseUrl == null ? "" : baseUrl.strip();
        signingKey = signingKey == null ? "" : signingKey;
        ttl = ttl == null ? Duration.ofHours(1) : ttl;
        if (!baseUrl.isEmpty()) validate(baseUrl);
    }

    /** {@code https://host[:puerto]} sin ruta, query ni credenciales; {@code http} solo para localhost o 127.0.0.1. */
    private static void validate(String baseUrl) {
        URI uri;
        try {
            uri = URI.create(baseUrl);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("app.storage.edge.base-url no es una URL válida");
        }
        boolean local = "http".equals(uri.getScheme()) && ("localhost".equals(uri.getHost()) || "127.0.0.1".equals(uri.getHost()));
        if (uri.getHost() == null || (!"https".equals(uri.getScheme()) && !local)) {
            throw new IllegalArgumentException("app.storage.edge.base-url debe ser https://host (http solo para localhost o 127.0.0.1)");
        }
        boolean emptyPath = uri.getRawPath() == null || uri.getRawPath().isEmpty() || "/".equals(uri.getRawPath());
        if (!emptyPath || uri.getRawQuery() != null || uri.getRawFragment() != null || uri.getRawUserInfo() != null) {
            throw new IllegalArgumentException("app.storage.edge.base-url no admite ruta, query ni credenciales");
        }
    }

    public boolean enabled() {
        return !baseUrl.isEmpty() && !signingKey.isBlank();
    }

    @Override
    public String toString() {
        return "EdgeDeliveryProperties[baseUrl=" + baseUrl + ", signingKey=" + (signingKey.isBlank() ? "" : "****") + ", ttl=" + ttl + "]";
    }
}
