package cloud.aulasvirtuales.lms.mail.internal;

import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;

/** Ajustes de correo guardados en el portal (clave cifrada). Recarga en caliente: la caché de ajustes dura app.settings.cache-ttl. */
@Component
public class MailConfigProvider {

    private static final Logger log = LoggerFactory.getLogger(MailConfigProvider.class);

    private final PlatformSettings settings;

    public MailConfigProvider(PlatformSettings settings) {
        this.settings = settings;
    }

    public MailConfig current() { return read(false); }

    /** Como {@link #current()} pero sin la caché: para decidir una escritura (el PUT) con los valores vigentes en la BD. */
    public MailConfig fresh() { return read(true); }

    private MailConfig read(boolean fresh) {
        Map<String, String> v;
        try {
            v = (fresh ? settings.fresh() : settings.snapshot()).values();
        } catch (DataAccessException e) {
            // BD de ajustes no disponible: «sin configurar» (proveedor log), nunca un 500. Solo la clase: el mensaje podría llevar datos de conexión
            log.warn("No se pudieron leer los ajustes de correo ({}); se usa el proveedor log", e.getClass().getSimpleName());
            v = Map.of();
        }
        return new MailConfig(v.get(SettingKeys.MAIL_PROVIDER), v.get(SettingKeys.MAIL_FROM_ADDRESS), v.get(SettingKeys.MAIL_FROM_NAME),
                v.get(SettingKeys.MAIL_REPLY_TO), v.get(SettingKeys.MAIL_BREVO_API_KEY), v.get(SettingKeys.MAIL_CLOUDFLARE_ACCOUNT_ID),
                v.get(SettingKeys.MAIL_CLOUDFLARE_API_TOKEN));
    }
}
