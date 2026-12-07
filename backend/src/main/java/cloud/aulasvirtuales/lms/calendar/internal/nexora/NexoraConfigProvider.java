package cloud.aulasvirtuales.lms.calendar.internal.nexora;

import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;

/**
 * Class: NexoraConfigProvider
 * Nexora settings stored in the portal (secrets encrypted). Hot reload: the settings cache lasts app.settings.cache-ttl.
 */
@Component
public class NexoraConfigProvider {

    private static final Logger log = LoggerFactory.getLogger(NexoraConfigProvider.class);

    private final PlatformSettings settings;
    private final NexoraProperties props;

    public NexoraConfigProvider(PlatformSettings settings, NexoraProperties props) {
        this.settings = settings;
        this.props = props;
    }

    /**
     * Function: current
     * Reads the Nexora settings. An empty base URL takes {@link NexoraProperties#defaultBaseUrl()}.
     *
     * Returns:
     * The current settings; "not configured" (never an error) when the settings database is not available.
     */
    public NexoraConfig current() {
        Map<String, String> v;
        try {
            v = settings.snapshot().values();
        } catch (DataAccessException e) {
            // settings DB unavailable: "not configured", never a 500. Only the class: the message could carry connection data
            log.warn("Could not read the Nexora settings ({}); treated as not configured", e.getClass().getSimpleName());
            v = Map.of();
        }
        String base = v.get(SettingKeys.NEXORA_BASE_URL);
        if (base == null || base.isBlank()) base = props.defaultBaseUrl();
        return new NexoraConfig(v.get(SettingKeys.NEXORA_API_KEY), base, v.get(SettingKeys.NEXORA_WEBHOOK_SECRET));
    }

    /**
     * Function: require
     * Returns the settings or fails when Nexora is not configured.
     *
     * Returns:
     * The configured settings.
     *
     * Throws:
     * DomainException - MEETINGS_NOT_CONFIGURED when there is no key or no acceptable base URL.
     */
    public NexoraConfig require() {
        NexoraConfig c = current();
        if (!c.isConfigured()) throw new DomainException(ErrorCode.MEETINGS_NOT_CONFIGURED);
        return c;
    }

    /**
     * Function: requireConnected
     * Returns the settings or fails when Nexora is not connected (key, base URL and webhook secret; see {@link NexoraConfig#isConnected}).
     *
     * Returns:
     * The connected settings.
     *
     * Throws:
     * DomainException - MEETINGS_NOT_CONFIGURED when there is no key, no acceptable base URL or no webhook secret.
     */
    public NexoraConfig requireConnected() {
        NexoraConfig c = current();
        if (!c.isConnected()) throw new DomainException(ErrorCode.MEETINGS_NOT_CONFIGURED);
        return c;
    }
}
