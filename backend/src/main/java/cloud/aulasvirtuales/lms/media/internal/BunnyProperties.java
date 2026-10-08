package cloud.aulasvirtuales.lms.media.internal;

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

    /** URL que el superadministrador pega en Bunny (paso manual 2). */
    public String webhookUrl() {
        return webhookBaseUrl.replaceAll("/+$", "") + "/api/webhooks/bunny-stream";
    }
}
