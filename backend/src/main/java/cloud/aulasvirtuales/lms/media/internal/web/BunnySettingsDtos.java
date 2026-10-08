package cloud.aulasvirtuales.lms.media.internal.web;

import cloud.aulasvirtuales.lms.media.internal.BunnyConfig;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.settings.SettingView;
import jakarta.validation.constraints.Size;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class BunnySettingsDtos {
    private BunnySettingsDtos() { }

    /** playbackReady = hay clave de token; webhookReady = hay clave de solo lectura (los dos pasos manuales dependen de ellas). */
    public record BunnyView(List<SettingView> fields, boolean configured, String webhookUrl, String cdnOrigin,
                            boolean playbackReady, boolean webhookReady) { }

    /** Ausente = sin cambio; en blanco = borrar (no secretos) o conservar (secretos), como el almacenamiento. */
    public record BunnyUpdate(@Size(max = 12) String libraryId, @Size(max = 256) String apiKey, @Size(max = 256) String tokenKey,
                              @Size(max = 256) String readonlyKey, @Size(max = 253) String cdnHost) {

        public Map<String, String> toValues() {
            Map<String, String> m = new LinkedHashMap<>();
            if (libraryId != null) m.put(SettingKeys.BUNNY_LIBRARY_ID, libraryId);
            if (apiKey != null) m.put(SettingKeys.BUNNY_API_KEY, apiKey);
            if (tokenKey != null) m.put(SettingKeys.BUNNY_TOKEN_KEY, tokenKey);
            if (readonlyKey != null) m.put(SettingKeys.BUNNY_READONLY_KEY, readonlyKey);
            if (cdnHost != null) m.put(SettingKeys.BUNNY_CDN_HOST, cdnHost);
            return m;
        }

        public BunnyConfig applyTo(BunnyConfig current) {
            return current.withProposed(libraryId, apiKey, tokenKey, readonlyKey, cdnHost);
        }
    }
}
