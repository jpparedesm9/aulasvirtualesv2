package cloud.aulasvirtuales.lms.storage.internal.web;

import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.settings.SettingView;
import cloud.aulasvirtuales.lms.storage.internal.StorageProperties;
import jakarta.validation.constraints.Size;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class StorageSettingsDtos {

    private StorageSettingsDtos() { }

    public record StorageView(List<SettingView> fields, boolean configured) { }

    /**
     * Class: StorageUpdate
     *
     * Every field is optional: absent = no change; blank = delete (non-secrets) or no change (secrets). {@code pathStyle} is
     * {@code on} or {@code off}. Conditional PUT is not here: the capability probe detects it when saving.
     */
    public record StorageUpdate(@Size(max = 300) String endpoint, @Size(max = 32) String region, @Size(max = 63) String bucket,
                                @Size(max = 256) String accessKey, @Size(max = 256) String secretKey, @Size(max = 300) String publicBaseUrl,
                                @Size(max = 8) String pathStyle) {

        public Map<String, String> toValues() {
            Map<String, String> m = new LinkedHashMap<>();
            if (endpoint != null) m.put(SettingKeys.STORAGE_ENDPOINT, endpoint);
            if (region != null) m.put(SettingKeys.STORAGE_REGION, region);
            if (bucket != null) m.put(SettingKeys.STORAGE_BUCKET, bucket);
            if (accessKey != null) m.put(SettingKeys.STORAGE_ACCESS_KEY, accessKey);
            if (secretKey != null) m.put(SettingKeys.STORAGE_SECRET_KEY, secretKey);
            if (publicBaseUrl != null) m.put(SettingKeys.STORAGE_PUBLIC_BASE_URL, publicBaseUrl);
            if (pathStyle != null) m.put(SettingKeys.STORAGE_PATH_STYLE, pathStyle);
            return m;
        }

        /**
         * Function: applyTo
         *
         * Proposed configuration for the probe: what was sent (not blank) over the effective current one.
         *
         * Parameters:
         *
         *    base - Effective configuration in force.
         *
         * Returns:
         *
         *    The configuration to probe; it is not saved.
         */
        public StorageProperties applyTo(StorageProperties base) {
            return new StorageProperties(or(endpoint, base.endpoint()), or(region, base.region()), or(bucket, base.bucket()),
                    or(accessKey, base.accessKey()), or(secretKey, base.secretKey()), onOff(pathStyle, base.pathStyle()),
                    or(publicBaseUrl, base.publicBaseUrl()), base.maxUploadBytes(), base.conditionalPut());
        }

        private static String or(String proposed, String fallback) {
            return proposed == null || proposed.isBlank() ? fallback : proposed.trim();
        }

        private static boolean onOff(String proposed, boolean fallback) {
            if (proposed == null) return fallback;
            return switch (proposed.trim()) {
                case "on" -> true;
                case "off" -> false;
                default -> fallback;
            };
        }
    }
}
