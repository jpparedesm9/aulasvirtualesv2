package cloud.aulasvirtuales.lms.calendar.internal.nexora;

import java.time.Duration;
import java.util.Set;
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
 * mediaProfile - Nexora media profile every meeting is created with ("legacy", "eco", "standard", "premium" or "classroom"): how much
 *   video each person receives, which is what Nexora's provider bills. Empty sends none and Nexora applies its own default
 *   ("legacy", the most expensive). "classroom" by default.
 */
@ConfigurationProperties("app.calendar.nexora")
public record NexoraProperties(@DefaultValue("") String defaultBaseUrl,
                               @DefaultValue("PT5S") Duration connectTimeout,
                               @DefaultValue("PT15S") Duration requestTimeout,
                               @DefaultValue("classroom") String mediaProfile) {

    /** The profile names of Nexora's API (Nexora/docs/api.md, "mediaProfile"). */
    private static final Set<String> MEDIA_PROFILES = Set.of("legacy", "eco", "standard", "premium", "classroom");

    /** The API key travels on every call: https is mandatory except for a local server (tests and development). */
    public NexoraProperties {
        defaultBaseUrl = defaultBaseUrl == null ? "" : defaultBaseUrl.trim();
        if (!defaultBaseUrl.isEmpty() && !NexoraConfig.isSecureOrLocal(defaultBaseUrl)) {
            throw new IllegalArgumentException("app.calendar.nexora.default-base-url must be https (http only for localhost or 127.0.0.1)");
        }
        if (connectTimeout.isNegative() || connectTimeout.isZero()) throw new IllegalArgumentException("app.calendar.nexora.connect-timeout must be positive");
        if (requestTimeout.isNegative() || requestTimeout.isZero()) throw new IllegalArgumentException("app.calendar.nexora.request-timeout must be positive");
        mediaProfile = mediaProfile == null ? "" : mediaProfile.trim();
        if (!mediaProfile.isEmpty() && !MEDIA_PROFILES.contains(mediaProfile)) {
            throw new IllegalArgumentException("app.calendar.nexora.media-profile must be empty or one of legacy, eco, standard, premium, classroom");
        }
    }
}
