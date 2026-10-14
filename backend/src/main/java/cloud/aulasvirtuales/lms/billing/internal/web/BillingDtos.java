package cloud.aulasvirtuales.lms.billing.internal.web;

import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.settings.SettingView;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Size;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public final class BillingDtos {
    private BillingDtos() { }

    public record PayPalView(List<SettingView> fields, String mode, boolean configured, boolean webhookConfigured, String webhookUrl) { }

    /** PUT parcial: no secreto en blanco = borrar; secreto en blanco u omitido = conservar; null = sin cambio. */
    public record PayPalUpdate(@Size(max = 16) String mode, @Size(max = 128) String clientId, @Size(max = 128) String clientSecret,
                               @Size(max = 32) String webhookId, @Size(max = 64) String productId) {
        public Map<String, String> toValues() {
            Map<String, String> m = new HashMap<>();
            if (mode != null) m.put(SettingKeys.PAYPAL_MODE, mode.trim());
            if (clientId != null) m.put(SettingKeys.PAYPAL_CLIENT_ID, clientId.trim());
            if (clientSecret != null && !clientSecret.isBlank()) m.put(SettingKeys.PAYPAL_CLIENT_SECRET, clientSecret.trim());
            if (webhookId != null) m.put(SettingKeys.PAYPAL_WEBHOOK_ID, webhookId.trim());
            if (productId != null) m.put(SettingKeys.PAYPAL_PRODUCT_ID, productId.trim());
            return m;
        }
    }

    public record PayPalTestRequest(@Valid PayPalUpdate settings) { }
    public record PayPalTestResult(boolean ok, String message, long elapsedMs) { }
    public record WebhookRegistration(String webhookId, String url, boolean created) { }
}
