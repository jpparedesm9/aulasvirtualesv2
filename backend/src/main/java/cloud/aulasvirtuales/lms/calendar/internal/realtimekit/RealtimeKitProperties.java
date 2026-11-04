package cloud.aulasvirtuales.lms.calendar.internal.realtimekit;

import java.net.URI;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** Extremos y tiempos de Cloudflare RealtimeKit. Las credenciales NO están aquí: son ajustes de plataforma cifrados (RealtimeKitConfigProvider). */
@ConfigurationProperties("app.calendar.realtimekit")
public record RealtimeKitProperties(@DefaultValue("https://api.cloudflare.com/client/v4") String apiBaseUrl,
                                    @DefaultValue("https://api.realtime.cloudflare.com/.well-known/webhooks.json") String webhookKeysUrl,
                                    @DefaultValue("PT5S") Duration connectTimeout,
                                    @DefaultValue("PT15S") Duration requestTimeout) {

    /** El token API viaja en cada petición: https obligatorio salvo para un servidor local (tests y desarrollo). */
    public RealtimeKitProperties {
        requireSecureOrLocal(apiBaseUrl, "app.calendar.realtimekit.api-base-url");
        requireSecureOrLocal(webhookKeysUrl, "app.calendar.realtimekit.webhook-keys-url");
        if (connectTimeout.isNegative() || connectTimeout.isZero()) throw new IllegalArgumentException("app.calendar.realtimekit.connect-timeout debe ser positivo");
        if (requestTimeout.isNegative() || requestTimeout.isZero()) throw new IllegalArgumentException("app.calendar.realtimekit.request-timeout debe ser positivo");
    }

    private static void requireSecureOrLocal(String url, String name) {
        URI uri;
        try {
            uri = URI.create(url);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException(name + " no es una URL válida");
        }
        boolean local = "http".equals(uri.getScheme()) && ("localhost".equals(uri.getHost()) || "127.0.0.1".equals(uri.getHost()));
        if (!"https".equals(uri.getScheme()) && !local) {
            throw new IllegalArgumentException(name + " debe ser https (http solo para localhost o 127.0.0.1)");
        }
    }
}
