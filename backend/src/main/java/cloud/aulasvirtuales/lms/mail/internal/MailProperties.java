package cloud.aulasvirtuales.lms.mail.internal;

import java.net.URI;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Extremos y tiempos del correo. Las credenciales NO están aquí: son ajustes de plataforma cifrados (MailConfigProvider).
 * {@code logBody}: el proveedor «log» registra siempre to/subject y el cuerpo solo si es true (false en prod: lleva enlaces de
 * restablecimiento).
 */
@ConfigurationProperties("app.mail")
public record MailProperties(@DefaultValue("true") boolean logBody, @DefaultValue Brevo brevo) {

    public record Brevo(@DefaultValue("https://api.brevo.com/v3") String apiBaseUrl,
                        @DefaultValue("5s") Duration connectTimeout,
                        @DefaultValue("10s") Duration requestTimeout) {

        /** La clave API viaja en cada petición: https obligatorio salvo para un servidor local (tests y desarrollo). */
        public Brevo {
            URI uri;
            try {
                uri = URI.create(apiBaseUrl);
            } catch (RuntimeException e) {
                throw new IllegalArgumentException("app.mail.brevo.api-base-url no es una URL válida");
            }
            boolean local = "http".equals(uri.getScheme()) && ("localhost".equals(uri.getHost()) || "127.0.0.1".equals(uri.getHost()));
            if (!"https".equals(uri.getScheme()) && !local) {
                throw new IllegalArgumentException("app.mail.brevo.api-base-url debe ser https (http solo para localhost o 127.0.0.1)");
            }
        }
    }
}
