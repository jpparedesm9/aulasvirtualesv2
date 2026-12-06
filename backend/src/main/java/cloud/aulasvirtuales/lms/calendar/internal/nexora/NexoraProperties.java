package cloud.aulasvirtuales.lms.calendar.internal.nexora;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Class: NexoraProperties
 * Defaults and timeouts of the Nexora client. The API key and the webhook secret are NOT here: they are encrypted platform
 * settings (see {@link NexoraConfigProvider}). The base URL is a platform setting too; this one is only the fallback for an empty setting.
 *
 * Parameters:
 * defaultBaseUrl - Fallback base URL of Nexora when the "meetings.nexora.base_url" setting is empty. Empty by default.
 * connectTimeout - Time allowed to open the connection.
 * requestTimeout - Total time allowed per call (headers and body).
 */
@ConfigurationProperties("app.calendar.nexora")
public record NexoraProperties(@DefaultValue("") String defaultBaseUrl,
                               @DefaultValue("PT5S") Duration connectTimeout,
                               @DefaultValue("PT15S") Duration requestTimeout) {

    /** The API key travels on every call: https is mandatory except for a local server (tests and development). */
    public NexoraProperties {
        defaultBaseUrl = defaultBaseUrl == null ? "" : defaultBaseUrl.trim();
        if (!defaultBaseUrl.isEmpty() && !NexoraConfig.isSecureOrLocal(defaultBaseUrl)) {
            throw new IllegalArgumentException("app.calendar.nexora.default-base-url must be https (http only for localhost or 127.0.0.1)");
        }
        if (connectTimeout.isNegative() || connectTimeout.isZero()) throw new IllegalArgumentException("app.calendar.nexora.connect-timeout must be positive");
        if (requestTimeout.isNegative() || requestTimeout.isZero()) throw new IllegalArgumentException("app.calendar.nexora.request-timeout must be positive");
    }
}
