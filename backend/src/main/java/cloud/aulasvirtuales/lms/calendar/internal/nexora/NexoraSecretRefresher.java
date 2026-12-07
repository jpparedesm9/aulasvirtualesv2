package cloud.aulasvirtuales.lms.calendar.internal.nexora;

import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Class: NexoraSecretRefresher
 * Picks up a webhook secret that was rotated at Nexora (from the ComputeHub console): "connect" is idempotent and always returns the
 * current secret, so calling it again is enough to learn the new one. It only acts on an already-connected installation (a secret is
 * stored): without one, "connect" with no URL registers nothing at Nexora, so storing its secret would show "connected" while no webhook
 * is ever delivered. It never registers a URL (that is the administrator's "Conectar"), which is also the only way to the first secret.
 * The caller decides how often it runs. A failure only leaves a warning with the exception class: neither the key, the secret nor any
 * response body can reach the log.
 */
@Component
public class NexoraSecretRefresher {

    private static final Logger log = LoggerFactory.getLogger(NexoraSecretRefresher.class);

    private final NexoraConfigProvider config;
    private final NexoraClient client;
    private final PlatformSettings settings;

    public NexoraSecretRefresher(NexoraConfigProvider config, NexoraClient client, PlatformSettings settings) {
        this.config = config;
        this.client = client;
        this.settings = settings;
    }

    /**
     * Function: refresh
     * Asks Nexora for the current webhook secret and stores it if it differs from the saved one. Does nothing without a key (or with an
     * unacceptable base URL) or without a stored secret (not connected yet). Never throws.
     */
    public void refresh() {
        try {
            NexoraConfig c = config.current();
            if (!c.isConfigured() || c.webhookSecret().isEmpty()) return;
            String secret = client.connect(c, null).secret();
            if (secret.equals(c.webhookSecret())) return;
            settings.updateBySystem(Map.of(SettingKeys.NEXORA_WEBHOOK_SECRET, secret));
            log.info("Secreto de webhooks de Nexora actualizado");
        } catch (RuntimeException e) {
            // only the class: a message could carry what Nexora answered
            log.warn("No se pudo revisar el secreto de webhooks de Nexora: {}", e.getClass().getName());
        }
    }
}
