package cloud.aulasvirtuales.lms.media.internal;

import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.util.Map;
import org.springframework.stereotype.Component;

/** Credenciales de Bunny guardadas en el portal (cifradas). Recarga en caliente: la caché de ajustes dura app.settings.cache-ttl. */
@Component
public class BunnyConfigProvider {

    private final PlatformSettings settings;

    public BunnyConfigProvider(PlatformSettings settings) {
        this.settings = settings;
    }

    public BunnyConfig current() {
        Map<String, String> v;
        try {
            v = settings.snapshot().values();
        } catch (RuntimeException e) {
            v = Map.of();      // BD de ajustes no disponible: «sin configurar», nunca un 500
        }
        return new BunnyConfig(v.get(SettingKeys.BUNNY_LIBRARY_ID), v.get(SettingKeys.BUNNY_API_KEY), v.get(SettingKeys.BUNNY_TOKEN_KEY),
                v.get(SettingKeys.BUNNY_READONLY_KEY), v.get(SettingKeys.BUNNY_CDN_HOST));
    }

    public BunnyConfig require() {
        BunnyConfig c = current();
        if (!c.isConfigured()) throw new DomainException(ErrorCode.MEDIA_NOT_CONFIGURED);
        return c;
    }
}
