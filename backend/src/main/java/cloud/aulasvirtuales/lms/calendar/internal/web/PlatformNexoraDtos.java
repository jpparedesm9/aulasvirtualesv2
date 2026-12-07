package cloud.aulasvirtuales.lms.calendar.internal.web;

import cloud.aulasvirtuales.lms.calendar.internal.nexora.NexoraConfig;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import jakarta.validation.constraints.Size;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Class: PlatformNexoraDtos
 * Bodies and answers of the platform page "Reuniones (Nexora)". None of them carries the key or the webhook secret.
 */
public final class PlatformNexoraDtos {
    private PlatformNexoraDtos() { }

    /**
     * Parameters:
     * configured - There is a key and an acceptable base URL: meetings can be created.
     * apiKeySet - A key is stored (its value is never returned).
     * baseUrl - The stored base URL, or empty when the deployment default applies.
     * webhookUrl - The URL that "Conectar" registers at Nexora.
     * connected - The webhook secret was collected (by "Conectar" or by the periodic refresh).
     * provider - Platform provider of the new meetings: REALTIMEKIT (default) or NEXORA.
     */
    public record NexoraView(boolean configured, boolean apiKeySet, String baseUrl, String webhookUrl, boolean connected, String provider) { }

    /**
     * Absent = no change; blank = clear (base URL, provider) or keep (the key), like the other platform pages. The length caps only bound the
     * body: the format of each value is checked by the settings registry.
     */
    public record NexoraUpdate(@Size(max = 300) String apiKey, @Size(max = 300) String baseUrl, @Size(max = 20) String provider) {

        /** Spring MVC may log the body (DEBUG/TRACE): the key never leaves here. */
        @Override
        public String toString() { return "NexoraUpdate[apiKey=****, baseUrl=" + baseUrl + ", provider=" + provider + "]"; }

        /**
         * Function: toValues
         * Returns:
         * The settings this body touches, by key (absent fields are left out).
         */
        public Map<String, String> toValues() {
            Map<String, String> m = new LinkedHashMap<>();
            if (apiKey != null) m.put(SettingKeys.NEXORA_API_KEY, apiKey);
            if (baseUrl != null) m.put(SettingKeys.NEXORA_BASE_URL, baseUrl);
            if (provider != null) m.put(SettingKeys.MEETINGS_PROVIDER, provider);
            return m;
        }

        /**
         * Function: applyTo
         * What was proposed (non-blank) on top of the current settings, to test a key before saving it.
         *
         * Parameters:
         * current - The current settings; a blank proposal keeps their value, and the webhook secret is always theirs.
         *
         * Returns:
         * The settings to test with.
         */
        public NexoraConfig applyTo(NexoraConfig current) {
            return new NexoraConfig(or(apiKey, current.apiKey()), or(baseUrl, current.baseUrl()), current.webhookSecret());
        }

        private static String or(String proposed, String current) { return proposed == null || proposed.isBlank() ? current : proposed.trim(); }
    }

    /** Result of "Probar conexión" and "Conectar". {@code error} is a fixed code (never a message or a body), or null when {@code ok}. */
    public record TestResult(boolean ok, String error) { }
}
