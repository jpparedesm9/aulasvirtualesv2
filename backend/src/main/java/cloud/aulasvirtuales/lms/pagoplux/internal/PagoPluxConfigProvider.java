package cloud.aulasvirtuales.lms.pagoplux.internal;

import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import java.util.HashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;

/**
 * Class: PagoPluxConfigProvider
 *
 * Ajustes de PagoPlux guardados en el portal (secreto cifrado). Mismo patrón que {@code PayPalConfigProvider}.
 */
@Component
public class PagoPluxConfigProvider {
    private static final Logger log = LoggerFactory.getLogger(PagoPluxConfigProvider.class);
    private final PlatformSettings settings;

    public PagoPluxConfigProvider(PlatformSettings settings) { this.settings = settings; }

    /**
     * Function: current
     *
     * Los ajustes vigentes, leídos con la caché de {@code PlatformSettings}. Si la base falla devuelve una configuración vacía (cobros sin
     * configurar), nunca lanza.
     */
    public PagoPluxConfig current() { return read(false); }

    /**
     * Function: fresh
     *
     * Sin caché: para decidir una escritura o probar con lo recién guardado.
     */
    public PagoPluxConfig fresh() { return read(true); }

    /**
     * Function: freshOrThrow
     *
     * Como {@link #fresh()}, pero un fallo al leer los ajustes se propaga en vez de verse como «sin configurar». Para quien debe distinguir
     * ambos casos: el webhook responde 401 a una credencial no configurada (nadie debe poder entrar) pero 500 si la base no responde (un
     * fallo recuperable: PagoPlux reintenta y el aviso de un pago no se pierde).
     */
    public PagoPluxConfig freshOrThrow() { return from(settings.fresh().values()); }

    /**
     * Function: afterApplying
     *
     * Lo que quedaría configurado al aplicar {@code changes} sobre lo guardado, sin escribir nada: para rechazar una escritura que
     * dejaría PagoPlux activado e incompleto. Sigue las reglas de {@code PlatformSettings.update}: un valor nulo no cambia nada, uno en
     * blanco borra el ajuste (y el secreto en blanco se conserva) y los demás se guardan sin espacios sobrantes.
     */
    public PagoPluxConfig afterApplying(Map<String, String> changes) {
        Map<String, String> v = new HashMap<>(stored(true));
        changes.forEach((key, value) -> {
            if (value == null) return;
            String trimmed = value.trim();
            if (trimmed.isEmpty()) {
                if (!SettingKeys.PAGOPLUX_WEBHOOK_CLIENT_SECRET.equals(key)) v.remove(key);
            } else v.put(key, trimmed);
        });
        return from(v);
    }

    private PagoPluxConfig read(boolean fresh) { return from(stored(fresh)); }

    private Map<String, String> stored(boolean fresh) {
        try {
            return (fresh ? settings.fresh() : settings.snapshot()).values();
        } catch (DataAccessException e) {
            // solo la clase: el mensaje podría llevar datos de conexión
            log.warn("No se pudieron leer los ajustes de PagoPlux ({}); cobros sin configurar", e.getClass().getSimpleName());
            return Map.of();
        }
    }

    private static PagoPluxConfig from(Map<String, String> v) {
        return new PagoPluxConfig("true".equals(v.get(SettingKeys.PAGOPLUX_ENABLED)), v.getOrDefault(SettingKeys.PAGOPLUX_MODE, "sandbox"),
                v.get(SettingKeys.PAGOPLUX_ESTABLISHMENT_EMAIL), v.get(SettingKeys.PAGOPLUX_ESTABLISHMENT_NAME),
                v.get(SettingKeys.PAGOPLUX_WEBHOOK_CLIENT_ID), v.get(SettingKeys.PAGOPLUX_WEBHOOK_CLIENT_SECRET),
                intOrNull(v.get(SettingKeys.BILLING_PAGOPLUX_FEE_BP)), intOrNull(v.get(SettingKeys.BILLING_PAGOPLUX_FEE_FIXED_CENTS)),
                v.getOrDefault(SettingKeys.BILLING_PAGOPLUX_TAX_MODE, "BASE0"));
    }

    /**
     * Function: intOrNull
     *
     * Las tarifas se validan al guardar; un valor ilegible cuenta como ausente (sin listo) en vez de romper la lectura.
     */
    private static Integer intOrNull(String s) {
        if (s == null || s.isBlank()) return null;
        try {
            return Integer.valueOf(s.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
