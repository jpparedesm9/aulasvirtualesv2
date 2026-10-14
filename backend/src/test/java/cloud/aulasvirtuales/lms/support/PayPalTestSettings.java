package cloud.aulasvirtuales.lms.support;

import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import java.util.Map;
import java.util.UUID;

/** Configura PayPal (apuntando a FakePayPal) como lo haría el superadministrador, y lo borra después del test. */
public final class PayPalTestSettings {
    private PayPalTestSettings() { }

    public static void configure(PlatformSettings settings, UUID actor) {
        settings.update(actor, Map.of(
                SettingKeys.PAYPAL_MODE, "sandbox",
                SettingKeys.PAYPAL_CLIENT_ID, FakePayPal.CLIENT_ID,
                SettingKeys.PAYPAL_CLIENT_SECRET, FakePayPal.CLIENT_SECRET,
                SettingKeys.PAYPAL_WEBHOOK_ID, FakePayPal.WEBHOOK_ID));
    }

    /** Borra todos los ajustes de PayPal; un fallo en una clave no impide borrar las demás (no deben quedar para otras clases de prueba). */
    public static void clear(PlatformSettings settings, UUID actor) {
        RuntimeException first = null;
        for (String k : SettingKeys.PAYPAL) {
            try {
                settings.clear(actor, k);
            } catch (RuntimeException e) {
                if (first == null) first = e;
            }
        }
        if (first != null) throw first;
    }
}
