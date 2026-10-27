package cloud.aulasvirtuales.lms.media.internal.videoservice;

import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;

/** Ajustes del servicio de vídeo guardados en el portal (secretos cifrados). Recarga en caliente: la caché de ajustes dura app.settings.cache-ttl. */
@Component
public class VideoServiceConfigProvider {

    private static final Logger log = LoggerFactory.getLogger(VideoServiceConfigProvider.class);

    private final PlatformSettings settings;

    public VideoServiceConfigProvider(PlatformSettings settings) {
        this.settings = settings;
    }

    public VideoServiceConfig current() {
        Map<String, String> v;
        try {
            v = settings.snapshot().values();
        } catch (DataAccessException e) {
            // BD de ajustes no disponible: «sin configurar», nunca un 500. Solo la clase: el mensaje podría llevar datos de conexión
            log.warn("No se pudieron leer los ajustes del servicio de vídeo ({}); se trata como sin configurar", e.getClass().getSimpleName());
            v = Map.of();
        }
        return new VideoServiceConfig(v.get(SettingKeys.VIDEO_SERVICE_API_BASE_URL), v.get(SettingKeys.VIDEO_SERVICE_DELIVERY_BASE_URL),
                v.get(SettingKeys.VIDEO_SERVICE_PROJECT_ID), v.get(SettingKeys.VIDEO_SERVICE_API_KEY), v.get(SettingKeys.VIDEO_SERVICE_PLAYBACK_SECRET),
                v.get(SettingKeys.VIDEO_SERVICE_WEBHOOK_SECRET), v.get(SettingKeys.VIDEO_SERVICE_PROFILE), v.get(SettingKeys.VIDEO_SERVICE_ANALYSIS),
                v.get(SettingKeys.VIDEO_SERVICE_ANALYSIS_LANGUAGE));
    }

    public VideoServiceConfig require() {
        VideoServiceConfig c = current();
        if (!c.isConfigured()) throw new DomainException(ErrorCode.MEDIA_NOT_CONFIGURED);
        return c;
    }
}
