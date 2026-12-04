package cloud.aulasvirtuales.lms.media.internal.documents;

/**
 * Class: DocumentsConfig
 *
 * Current documents service settings, decrypted. {@code toString()} never includes the key nor the secret: this object may end up
 * in a log.
 *
 * Parameters:
 *
 *    apiBaseUrl    - Gateway URL, shared with the video service.
 *    projectId     - Service project of the key.
 *    apiKey        - Documents API key.
 *    webhookSecret - Secret that signs the project's webhooks.
 *    ocr           - {@code on} or {@code off}; empty means on.
 */
public record DocumentsConfig(String apiBaseUrl, String projectId, String apiKey, String webhookSecret, String ocr) {

    public DocumentsConfig {
        apiBaseUrl = blankToEmpty(apiBaseUrl);
        projectId = blankToEmpty(projectId);
        apiKey = blankToEmpty(apiKey);
        webhookSecret = blankToEmpty(webhookSecret);
        ocr = blankToEmpty(ocr);
    }

    /** Key and project: enough to convert and collect documents. */
    public boolean isConfigured() { return !apiKey.isEmpty() && !projectId.isEmpty(); }

    public boolean canVerifyWebhooks() { return !webhookSecret.isEmpty(); }

    /** Absent = on. */
    public boolean ocrRequested() { return !"off".equals(ocr); }

    @Override
    public String toString() {
        return "DocumentsConfig[apiBaseUrl=" + apiBaseUrl + ", projectId=" + projectId + ", apiKey=" + mask(apiKey)
                + ", webhookSecret=" + mask(webhookSecret) + ", ocr=" + ocr + "]";
    }

    private static String mask(String secret) { return secret.isEmpty() ? "-" : "****"; }

    private static String blankToEmpty(String s) { return s == null ? "" : s.trim(); }
}
