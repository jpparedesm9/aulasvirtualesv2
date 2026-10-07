package cloud.aulasvirtuales.lms.settings.internal;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** {@code masterKey}: 32 bytes en base64 (vacío = sin clave: solo valen los ajustes no secretos y el entorno). {@code cacheTtl}: vigencia de la caché. */
@ConfigurationProperties("app.settings")
public record SettingsProperties(String masterKey, Duration cacheTtl) {
    public SettingsProperties {
        if (cacheTtl == null) cacheTtl = Duration.ofSeconds(30);
    }
}
