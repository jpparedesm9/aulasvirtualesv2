package cloud.aulasvirtuales.lms.calendar.internal.realtimekit;

import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;

/** Ajustes de RealtimeKit guardados en el portal (secretos cifrados). Recarga en caliente: la caché de ajustes dura app.settings.cache-ttl. */
@Component
public class RealtimeKitConfigProvider {

    private static final Logger log = LoggerFactory.getLogger(RealtimeKitConfigProvider.class);

    private final PlatformSettings settings;

    public RealtimeKitConfigProvider(PlatformSettings settings) {
        this.settings = settings;
    }

    public RealtimeKitConfig current() {
        Map<String, String> v;
        try {
            v = settings.snapshot().values();
        } catch (DataAccessException e) {
            // BD de ajustes no disponible: «sin configurar», nunca un 500. Solo la clase: el mensaje podría llevar datos de conexión
            log.warn("No se pudieron leer los ajustes de RealtimeKit ({}); se trata como sin configurar", e.getClass().getSimpleName());
            v = Map.of();
        }
        return new RealtimeKitConfig(v.get(SettingKeys.REALTIMEKIT_ACCOUNT_ID), v.get(SettingKeys.REALTIMEKIT_APP_ID),
                v.get(SettingKeys.REALTIMEKIT_API_TOKEN), v.get(SettingKeys.REALTIMEKIT_INBOX_BUCKET),
                v.get(SettingKeys.REALTIMEKIT_INBOX_ACCESS_KEY), v.get(SettingKeys.REALTIMEKIT_INBOX_SECRET_KEY),
                v.get(SettingKeys.REALTIMEKIT_PRESET_HOST), v.get(SettingKeys.REALTIMEKIT_PRESET_PARTICIPANT));
    }

    public RealtimeKitConfig require() {
        RealtimeKitConfig c = current();
        if (!c.isConfigured()) throw new DomainException(ErrorCode.MEETINGS_NOT_CONFIGURED);
        return c;
    }
}
