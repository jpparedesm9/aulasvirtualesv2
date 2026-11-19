package cloud.aulasvirtuales.lms.pagoplux.internal;

import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;

/** Ajustes de PagoPlux guardados en el portal (secreto cifrado). Mismo patrón que {@code PayPalConfigProvider}. */
@Component
public class PagoPluxConfigProvider {
    private static final Logger log = LoggerFactory.getLogger(PagoPluxConfigProvider.class);
    private final PlatformSettings settings;

    public PagoPluxConfigProvider(PlatformSettings settings) { this.settings = settings; }

    public PagoPluxConfig current() { return read(false); }

    /** Sin caché: para decidir una escritura o probar con lo recién guardado. */
    public PagoPluxConfig fresh() { return read(true); }

    private PagoPluxConfig read(boolean fresh) {
        Map<String, String> v;
        try {
            v = (fresh ? settings.fresh() : settings.snapshot()).values();
        } catch (DataAccessException e) {
            // solo la clase: el mensaje podría llevar datos de conexión
            log.warn("No se pudieron leer los ajustes de PagoPlux ({}); cobros sin configurar", e.getClass().getSimpleName());
            v = Map.of();
        }
        return new PagoPluxConfig("true".equals(v.get(SettingKeys.PAGOPLUX_ENABLED)), v.getOrDefault(SettingKeys.PAGOPLUX_MODE, "sandbox"),
                v.get(SettingKeys.PAGOPLUX_ESTABLISHMENT_EMAIL), v.get(SettingKeys.PAGOPLUX_ESTABLISHMENT_NAME),
                v.get(SettingKeys.PAGOPLUX_WEBHOOK_CLIENT_ID), v.get(SettingKeys.PAGOPLUX_WEBHOOK_CLIENT_SECRET),
                intOrNull(v.get(SettingKeys.BILLING_PAGOPLUX_FEE_BP)), intOrNull(v.get(SettingKeys.BILLING_PAGOPLUX_FEE_FIXED_CENTS)),
                v.getOrDefault(SettingKeys.BILLING_PAGOPLUX_TAX_MODE, "BASE0"));
    }

    /** Las tarifas se validan al guardar; un valor ilegible cuenta como ausente (sin listo) en vez de romper la lectura. */
    private static Integer intOrNull(String s) {
        if (s == null || s.isBlank()) return null;
        try {
            return Integer.valueOf(s.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
