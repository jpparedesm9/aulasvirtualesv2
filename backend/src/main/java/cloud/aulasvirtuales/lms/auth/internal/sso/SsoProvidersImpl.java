package cloud.aulasvirtuales.lms.auth.internal.sso;

import cloud.aulasvirtuales.lms.auth.SsoProviders;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Service;

/** Lee las credenciales de Google y Microsoft de los ajustes de plataforma (secretos descifrados, con la caché de `settings`). */
@Service
class SsoProvidersImpl implements SsoProviders {

    private final PlatformSettings settings;

    SsoProvidersImpl(PlatformSettings settings) { this.settings = settings; }

    @Override
    public boolean configured(String provider) { return credentials(provider).isPresent(); }

    @Override
    public Optional<Credentials> credentials(String provider) {
        String idKey, secretKey;
        if ("google".equals(provider)) {
            idKey = SettingKeys.AUTH_GOOGLE_CLIENT_ID;
            secretKey = SettingKeys.AUTH_GOOGLE_CLIENT_SECRET;
        } else if ("microsoft".equals(provider)) {
            idKey = SettingKeys.AUTH_MICROSOFT_CLIENT_ID;
            secretKey = SettingKeys.AUTH_MICROSOFT_CLIENT_SECRET;
        } else {
            return Optional.empty();
        }
        Map<String, String> values = settings.snapshot().values();
        String id = values.get(idKey), secret = values.get(secretKey);
        if (id == null || id.isBlank() || secret == null || secret.isBlank()) return Optional.empty();
        return Optional.of(new Credentials(id, secret));
    }
}
