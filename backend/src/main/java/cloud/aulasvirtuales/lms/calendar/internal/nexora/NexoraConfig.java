package cloud.aulasvirtuales.lms.calendar.internal.nexora;

import java.net.URI;

/**
 * Class: NexoraConfig
 * Current Nexora settings (decrypted). toString() never includes the secrets: this object can end up in a log.
 *
 * Parameters:
 * apiKey - Bearer key of the tenant ("nx_...").
 * baseUrl - Base URL of Nexora, with the setting's fallback already applied. https, or http only for localhost or 127.0.0.1.
 * webhookSecret - HMAC secret of the webhooks; empty until "connect" has been run. It is not needed to create meetings.
 */
public record NexoraConfig(String apiKey, String baseUrl, String webhookSecret) {

    public NexoraConfig {
        apiKey = blankToEmpty(apiKey);
        baseUrl = blankToEmpty(baseUrl);
        webhookSecret = blankToEmpty(webhookSecret);
    }

    /**
     * Function: isConfigured
     * Whether there is enough to call Nexora: a key and a base URL that is https (or http to a local server).
     *
     * Returns:
     * True when meetings can be created.
     */
    public boolean isConfigured() {
        return !apiKey.isEmpty() && isSecureOrLocal(baseUrl);
    }

    /**
     * Function: isSecureOrLocal
     * Checks a base URL: https with a host, or http only to localhost or 127.0.0.1. Credentials in the URL are rejected.
     *
     * Parameters:
     * url - The URL to check.
     *
     * Returns:
     * True when the URL is acceptable.
     */
    static boolean isSecureOrLocal(String url) {
        URI uri;
        try {
            uri = URI.create(url);
        } catch (RuntimeException e) {
            return false;
        }
        if (uri.getHost() == null || uri.getUserInfo() != null) return false;
        if ("https".equals(uri.getScheme())) return true;
        return "http".equals(uri.getScheme()) && ("localhost".equals(uri.getHost()) || "127.0.0.1".equals(uri.getHost()));
    }

    @Override
    public String toString() {
        return "NexoraConfig[apiKey=" + mask(apiKey) + ", baseUrl=" + baseUrl + ", webhookSecret=" + mask(webhookSecret) + "]";
    }

    private static String mask(String secret) { return secret.isEmpty() ? "-" : "****"; }

    private static String blankToEmpty(String s) { return s == null ? "" : s.trim(); }
}
