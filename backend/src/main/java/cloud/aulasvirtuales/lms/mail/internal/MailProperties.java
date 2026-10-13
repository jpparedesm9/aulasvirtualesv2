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
public record MailProperties(@DefaultValue("true") boolean logBody, @DefaultValue Brevo brevo, @DefaultValue Cloudflare cloudflare,
                             @DefaultValue Send send) {

    public record Brevo(@DefaultValue("https://api.brevo.com/v3") String apiBaseUrl,
                        @DefaultValue("5s") Duration connectTimeout,
                        @DefaultValue("10s") Duration requestTimeout) {

        /** La clave API viaja en cada petición: https obligatorio salvo para un servidor local (tests y desarrollo). */
        public Brevo {
            checkHttp("app.mail.brevo", apiBaseUrl, connectTimeout, requestTimeout);
        }
    }

    /** API REST de Cloudflare Email Sending ({@code POST /accounts/{id}/email/sending/send}). */
    public record Cloudflare(@DefaultValue("https://api.cloudflare.com/client/v4") String apiBaseUrl,
                             @DefaultValue("5s") Duration connectTimeout,
                             @DefaultValue("15s") Duration requestTimeout) {

        /** El token viaja en cada petición: https obligatorio salvo para un servidor local (tests y desarrollo). */
        public Cloudflare {
            checkHttp("app.mail.cloudflare", apiBaseUrl, connectTimeout, requestTimeout);
        }
    }

    /**
     * Despachador de envíos: trabajadores fijos y dos carriles acotados (transaccional y masivo), cada uno de
     * {@code queueCapacity} correos. Un envío que el proveedor rechaza por tasa (429) o por un fallo
     * suyo (5xx) se reintenta hasta {@code maxAttempts} intentos en total, esperando {@code retryBackoff} y el doble cada vez
     * (con un 20 % de variación aleatoria y sin pasar de {@code maxRetryBackoff}), o lo que pida el proveedor en {@code Retry-After}.
     */
    public record Send(@DefaultValue("8") int workers,
                       @DefaultValue("2000") int queueCapacity,
                       @DefaultValue("10s") Duration shutdownWait,
                       @DefaultValue("3") int maxAttempts,
                       @DefaultValue("2s") Duration retryBackoff,
                       @DefaultValue("30s") Duration maxRetryBackoff) {

        public Send {
            if (workers < 1) throw new IllegalArgumentException("app.mail.send.workers debe ser al menos 1");
            if (queueCapacity < 1) throw new IllegalArgumentException("app.mail.send.queue-capacity debe ser al menos 1");
            if (shutdownWait.isNegative()) throw new IllegalArgumentException("app.mail.send.shutdown-wait no puede ser negativo");
            if (maxAttempts < 1) throw new IllegalArgumentException("app.mail.send.max-attempts debe ser al menos 1");
            if (retryBackoff.isNegative()) throw new IllegalArgumentException("app.mail.send.retry-backoff no puede ser negativo");
            if (maxRetryBackoff.compareTo(retryBackoff) < 0) {
                throw new IllegalArgumentException("app.mail.send.max-retry-backoff no puede ser menor que retry-backoff");
            }
        }
    }

    private static void checkHttp(String prefix, String apiBaseUrl, Duration connectTimeout, Duration requestTimeout) {
        if (connectTimeout.compareTo(Duration.ZERO) <= 0) throw new IllegalArgumentException(prefix + ".connect-timeout debe ser mayor que cero");
        if (requestTimeout.compareTo(Duration.ZERO) <= 0) throw new IllegalArgumentException(prefix + ".request-timeout debe ser mayor que cero");
        URI uri;
        try {
            uri = URI.create(apiBaseUrl);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException(prefix + ".api-base-url no es una URL válida");
        }
        boolean local = "http".equals(uri.getScheme()) && ("localhost".equals(uri.getHost()) || "127.0.0.1".equals(uri.getHost()));
        if (!"https".equals(uri.getScheme()) && !local) {
            throw new IllegalArgumentException(prefix + ".api-base-url debe ser https (http solo para localhost o 127.0.0.1)");
        }
    }
}
