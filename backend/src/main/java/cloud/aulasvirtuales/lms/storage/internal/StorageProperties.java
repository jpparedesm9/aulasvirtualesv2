package cloud.aulasvirtuales.lms.storage.internal;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Class: StorageProperties
 *
 * Connection to the S3-compatible object store ({@code app.storage.*}, overridden key by key by the portal settings).
 *
 * {@code conditionalPut} signs {@code If-None-Match: *} into the presigned PUT so that an object already uploaded cannot
 * be overwritten with the same URL. Turn it off only for S3 stores that do not support conditional writes.
 */
@ConfigurationProperties("app.storage")
public record StorageProperties(String endpoint, String region, String bucket, String accessKey, String secretKey,
                                boolean pathStyle, String publicBaseUrl, long maxUploadBytes, boolean conditionalPut) {

    /**
     * Function: isConfigured
     *
     * Whether S3 operations have somewhere to go. Only an explicit endpoint counts: stored keys without an endpoint
     * (for example after the portal cleared the connection) are not a configuration, so no client ever falls back to
     * the SDK's default AWS endpoint. AWS itself is configured with its regional endpoint like any other provider.
     *
     * Returns:
     *
     *    True when the endpoint is not blank.
     */
    public boolean isConfigured() {
        return !blank(endpoint);
    }

    private static boolean blank(String s) { return s == null || s.isBlank(); }

    @Override
    public String toString() {
        return "StorageProperties[endpoint=" + endpoint + ", region=" + region + ", bucket=" + bucket
                + ", accessKey=" + (blank(accessKey) ? "" : "****") + ", secretKey=" + (blank(secretKey) ? "" : "****")
                + ", pathStyle=" + pathStyle + ", publicBaseUrl=" + publicBaseUrl + "]";
    }
}
