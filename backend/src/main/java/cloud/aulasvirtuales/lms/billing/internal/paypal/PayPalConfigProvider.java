package cloud.aulasvirtuales.lms.billing.internal.paypal;

import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;

/** Ajustes de PayPal guardados en el portal (secreto cifrado). Mismo patrón que {@code MailConfigProvider}. */
@Component
public class PayPalConfigProvider {
    private static final Logger log = LoggerFactory.getLogger(PayPalConfigProvider.class);
    private final PlatformSettings settings;
    private final BillingProperties props;

    public PayPalConfigProvider(PlatformSettings settings, BillingProperties props) {
        this.settings = settings;
        this.props = props;
    }

    public PayPalConfig current() { return read(false); }

    /** Sin caché: para decidir una escritura o probar con lo recién guardado. */
    public PayPalConfig fresh() { return read(true); }

    public String apiBaseUrl(PayPalConfig c) {
        if (!props.paypal().apiBaseUrl().isBlank()) return props.paypal().apiBaseUrl().replaceAll("/+$", "");
        return c.live() ? "https://api-m.paypal.com" : "https://api-m.sandbox.paypal.com";
    }

    private PayPalConfig read(boolean fresh) {
        Map<String, String> v;
        try {
            v = (fresh ? settings.fresh() : settings.snapshot()).values();
        } catch (DataAccessException e) {
            // solo la clase: el mensaje podría llevar datos de conexión
            log.warn("No se pudieron leer los ajustes de PayPal ({}); cobros sin configurar", e.getClass().getSimpleName());
            v = Map.of();
        }
        return new PayPalConfig(v.getOrDefault(SettingKeys.PAYPAL_MODE, "sandbox"), v.get(SettingKeys.PAYPAL_CLIENT_ID),
                v.get(SettingKeys.PAYPAL_CLIENT_SECRET), v.get(SettingKeys.PAYPAL_WEBHOOK_ID), v.get(SettingKeys.PAYPAL_PRODUCT_ID));
    }
}
