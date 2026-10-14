package cloud.aulasvirtuales.lms.billing.internal.paypal;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** Extremos y cadencias de cobros. Las credenciales NO están aquí: son ajustes de plataforma cifrados (PayPalConfigProvider). */
@ConfigurationProperties("app.billing")
public record BillingProperties(@DefaultValue("https://api.aulasvirtuales.cloud") String publicApiBaseUrl,
                                @DefaultValue PayPal paypal,
                                @DefaultValue("PT6H") Duration reconcileDelay,
                                @DefaultValue("PT5M") Duration reconcileInitialDelay) {
    public record PayPal(@DefaultValue("") String apiBaseUrl, @DefaultValue("15s") Duration timeout) { }

    public String webhookUrl() { return publicApiBaseUrl.replaceAll("/+$", "") + "/api/webhooks/paypal"; }
}
