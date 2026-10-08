package cloud.aulasvirtuales.lms.media.internal;

import java.net.URI;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** Extremos y tiempos de Bunny Stream. Las credenciales NO están aquí: son ajustes de plataforma cifrados (BunnyConfigProvider). */
@ConfigurationProperties("app.media.bunny")
public record BunnyProperties(@DefaultValue("https://video.bunnycdn.com") String apiBaseUrl,
                              @DefaultValue("https://video.bunnycdn.com/tusupload") String tusEndpoint,
                              @DefaultValue("https://player.mediadelivery.net/embed") String playerBaseUrl,
                              @DefaultValue("https://api.aulasvirtuales.cloud") String webhookBaseUrl,
                              @DefaultValue("5s") Duration connectTimeout,
                              @DefaultValue("10s") Duration requestTimeout,
                              @DefaultValue("24h") Duration uploadSignatureTtl,
                              @DefaultValue("15m") Duration playbackTtl,
                              @DefaultValue("3m") Duration pollMinAge) {

    /** La clave API viaja en cada petición: https obligatorio salvo para un servidor local (tests y desarrollo). */
    public BunnyProperties {
        URI uri;
        try {
            uri = URI.create(apiBaseUrl);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("app.media.bunny.api-base-url no es una URL válida");
        }
        boolean local = "http".equals(uri.getScheme()) && ("localhost".equals(uri.getHost()) || "127.0.0.1".equals(uri.getHost()));
        if (!"https".equals(uri.getScheme()) && !local) {
            throw new IllegalArgumentException("app.media.bunny.api-base-url debe ser https (http solo para localhost o 127.0.0.1)");
        }
    }

    /** URL que el superadministrador pega en Bunny (paso manual 2). */
    public String webhookUrl() {
        return webhookBaseUrl.replaceAll("/+$", "") + "/api/webhooks/bunny-stream";
    }
}
