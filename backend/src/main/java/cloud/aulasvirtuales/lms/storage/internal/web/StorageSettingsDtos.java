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

    /** Todos los campos son opcionales: ausente = sin cambio; en blanco = borrar (no secretos) o sin cambio (secretos). */
    public record StorageUpdate(@Size(max = 300) String endpoint, @Size(max = 32) String region, @Size(max = 63) String bucket,
                                @Size(max = 256) String accessKey, @Size(max = 256) String secretKey, @Size(max = 300) String publicBaseUrl) {

        public Map<String, String> toValues() {
            Map<String, String> m = new LinkedHashMap<>();
            if (endpoint != null) m.put(SettingKeys.STORAGE_ENDPOINT, endpoint);
            if (region != null) m.put(SettingKeys.STORAGE_REGION, region);
            if (bucket != null) m.put(SettingKeys.STORAGE_BUCKET, bucket);
            if (accessKey != null) m.put(SettingKeys.STORAGE_ACCESS_KEY, accessKey);
            if (secretKey != null) m.put(SettingKeys.STORAGE_SECRET_KEY, secretKey);
            if (publicBaseUrl != null) m.put(SettingKeys.STORAGE_PUBLIC_BASE_URL, publicBaseUrl);
            return m;
        }

        /** Configuración propuesta para «Probar conexión»: lo enviado (no vacío) sobre la efectiva actual. */
        public StorageProperties applyTo(StorageProperties base) {
            return new StorageProperties(or(endpoint, base.endpoint()), or(region, base.region()), or(bucket, base.bucket()),
                    or(accessKey, base.accessKey()), or(secretKey, base.secretKey()), base.pathStyle(), or(publicBaseUrl, base.publicBaseUrl()),
                    base.maxUploadBytes(), base.conditionalPut());
        }

        private static String or(String proposed, String fallback) {
            return proposed == null || proposed.isBlank() ? fallback : proposed.trim();
        }
    }
}
