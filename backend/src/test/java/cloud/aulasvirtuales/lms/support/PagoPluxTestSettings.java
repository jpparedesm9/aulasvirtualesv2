package cloud.aulasvirtuales.lms.support;

import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Configura PagoPlux como lo haría el superadministrador (modo sandbox, tarifas de prueba), y lo borra después del test. */
public final class PagoPluxTestSettings {
    public static final String ESTABLISHMENT_EMAIL = "cobros@aulas-prueba.test";
    public static final String ESTABLISHMENT_NAME = "Aulas de prueba";
    public static final String WEBHOOK_CLIENT_ID = "pagoplux-webhook-test";
    public static final String WEBHOOK_CLIENT_SECRET = "pagoplux-secret-test-0123456789";
    /** Tarifa de prueba: 4 % más 30 centavos por cobro, sin IVA (base 0). */
    public static final int FEE_BP = 400;
    public static final int FEE_FIXED_CENTS = 30;
    public static final String TAX_MODE = "BASE0";

    /** Las claves de PagoPlux: las propias del módulo y las tres del grupo de cobros (tarifa e impuesto). */
    private static final List<String> KEYS;

    static {
        List<String> keys = new ArrayList<>(SettingKeys.PAGOPLUX);
        keys.add(SettingKeys.BILLING_PAGOPLUX_FEE_BP);
        keys.add(SettingKeys.BILLING_PAGOPLUX_FEE_FIXED_CENTS);
        keys.add(SettingKeys.BILLING_PAGOPLUX_TAX_MODE);
        KEYS = List.copyOf(keys);
    }

    private PagoPluxTestSettings() { }

    public static void configure(PlatformSettings settings, UUID actor) {
        settings.update(actor, Map.of(
                SettingKeys.PAGOPLUX_ENABLED, "true",
                SettingKeys.PAGOPLUX_MODE, "sandbox",
                SettingKeys.PAGOPLUX_ESTABLISHMENT_EMAIL, ESTABLISHMENT_EMAIL,
                SettingKeys.PAGOPLUX_ESTABLISHMENT_NAME, ESTABLISHMENT_NAME,
                SettingKeys.PAGOPLUX_WEBHOOK_CLIENT_ID, WEBHOOK_CLIENT_ID,
                SettingKeys.PAGOPLUX_WEBHOOK_CLIENT_SECRET, WEBHOOK_CLIENT_SECRET,
                SettingKeys.BILLING_PAGOPLUX_FEE_BP, String.valueOf(FEE_BP),
                SettingKeys.BILLING_PAGOPLUX_FEE_FIXED_CENTS, String.valueOf(FEE_FIXED_CENTS),
                SettingKeys.BILLING_PAGOPLUX_TAX_MODE, TAX_MODE));
    }

    /** Borra todos los ajustes de PagoPlux; un fallo en una clave no impide borrar las demás (no deben quedar para otras clases de prueba). */
    public static void clear(PlatformSettings settings, UUID actor) {
        RuntimeException first = null;
        for (String k : KEYS) {
            try {
                settings.clear(actor, k);
            } catch (RuntimeException e) {
                if (first == null) first = e;
            }
        }
        if (first != null) throw first;
    }
}
