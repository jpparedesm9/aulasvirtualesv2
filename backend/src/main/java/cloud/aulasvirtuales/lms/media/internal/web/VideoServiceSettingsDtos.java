package cloud.aulasvirtuales.lms.media.internal.web;

import cloud.aulasvirtuales.lms.media.internal.videoservice.VideoServiceConfig;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.settings.SettingView;
import jakarta.validation.constraints.Size;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class VideoServiceSettingsDtos {
    private VideoServiceSettingsDtos() { }

    /** Resultado de la última sincronización de orígenes (spec §3.8); {@code known=false} hasta que haya una. */
    public record OriginsStatus(boolean known, int count, int max, boolean overflow) { }

    /**
     * playbackReady = hay secreto de reproducción y URL de entrega; webhookReady = hay secreto de webhooks. {@code desiredOrigins} y
     * {@code corsRuleJson} son la lista calculada de §3.8 y la regla CORS del bucket (§10.1).
     */
    public record VideoServiceView(List<SettingView> fields, boolean configured, boolean playbackReady, boolean webhookReady, String webhookUrl,
                                   String deliveryOrigin, List<String> desiredOrigins, OriginsStatus origins, String corsRuleJson) { }

    /** Ausente = sin cambio; en blanco = borrar (no secretos) o conservar (secretos), como el almacenamiento. */
    public record VideoServiceUpdate(@Size(max = 512) String apiBaseUrl, @Size(max = 512) String deliveryBaseUrl, @Size(max = 64) String projectId,
                                     @Size(max = 300) String apiKey, @Size(max = 128) String playbackSecret, @Size(max = 300) String webhookSecret,
                                     @Size(max = 100) String profile, @Size(max = 8) String analysis, @Size(max = 16) String analysisLanguage) {

        public Map<String, String> toValues() {
            Map<String, String> m = new LinkedHashMap<>();
            if (apiBaseUrl != null) m.put(SettingKeys.VIDEO_SERVICE_API_BASE_URL, apiBaseUrl);
            if (deliveryBaseUrl != null) m.put(SettingKeys.VIDEO_SERVICE_DELIVERY_BASE_URL, deliveryBaseUrl);
            if (projectId != null) m.put(SettingKeys.VIDEO_SERVICE_PROJECT_ID, projectId);
            if (apiKey != null) m.put(SettingKeys.VIDEO_SERVICE_API_KEY, apiKey);
            if (playbackSecret != null) m.put(SettingKeys.VIDEO_SERVICE_PLAYBACK_SECRET, playbackSecret);
            if (webhookSecret != null) m.put(SettingKeys.VIDEO_SERVICE_WEBHOOK_SECRET, webhookSecret);
            if (profile != null) m.put(SettingKeys.VIDEO_SERVICE_PROFILE, profile);
            if (analysis != null) m.put(SettingKeys.VIDEO_SERVICE_ANALYSIS, analysis);
            if (analysisLanguage != null) m.put(SettingKeys.VIDEO_SERVICE_ANALYSIS_LANGUAGE, analysisLanguage);
            return m;
        }

        /** Lo propuesto no vacío sobre lo vigente (para «Probar conexión» antes de guardar). */
        public VideoServiceConfig applyTo(VideoServiceConfig current) {
            return current.withProposed(new VideoServiceConfig(apiBaseUrl, deliveryBaseUrl, projectId, apiKey, playbackSecret, webhookSecret,
                    profile, analysis, analysisLanguage));
        }
    }
}
