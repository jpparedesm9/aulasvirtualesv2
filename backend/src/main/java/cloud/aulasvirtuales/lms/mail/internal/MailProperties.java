package cloud.aulasvirtuales.lms.mail.internal;

import java.net.URI;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Propiedades de arranque del correo saliente. El proveedor y sus credenciales NO están aquí: son ajustes de plataforma
 * (MailConfigProvider).
 *
 * @param logBody si el proveedor {@code log} escribe también el cuerpo (puede llevar enlaces de restablecimiento; false en prod)
 */
@ConfigurationProperties("app.mail")
public record MailProperties(@DefaultValue("true") boolean logBody, @DefaultValue Brevo brevo, @DefaultValue Send send) {

    public record Brevo(@DefaultValue("https://api.brevo.com/v3") String apiBaseUrl,
                        @DefaultValue("5s") Duration connectTimeout,
                        @DefaultValue("10s") Duration requestTimeout) {

        /** La clave API viaja en cada petición: https obligatorio salvo para un servidor local (tests y desarrollo). */
        public Brevo {
            if (connectTimeout.compareTo(Duration.ZERO) <= 0) throw new IllegalArgumentException("app.mail.brevo.connect-timeout debe ser mayor que cero");
            if (requestTimeout.compareTo(Duration.ZERO) <= 0) throw new IllegalArgumentException("app.mail.brevo.request-timeout debe ser mayor que cero");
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

    /** Despachador de envíos: trabajadores fijos y cola acotada. */
    public record Send(@DefaultValue("8") int workers,
                       @DefaultValue("2000") int queueCapacity,
                       @DefaultValue("10s") Duration shutdownWait) {

        public Send {
            if (workers < 1) throw new IllegalArgumentException("app.mail.send.workers debe ser al menos 1");
            if (queueCapacity < 1) throw new IllegalArgumentException("app.mail.send.queue-capacity debe ser al menos 1");
            if (shutdownWait.isNegative()) throw new IllegalArgumentException("app.mail.send.shutdown-wait no puede ser negativo");
        }
    }
}
