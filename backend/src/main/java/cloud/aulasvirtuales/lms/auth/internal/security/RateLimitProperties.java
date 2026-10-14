package cloud.aulasvirtuales.lms.auth.internal.security;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code publicSitePerMinute}: lecturas GET de {@code /api/public/site/*} por IP y minuto (cupo generoso: son consultas baratas).
 * {@code checkoutPerMinute}: POST {@code /api/tenant/billing/checkout} por IP y minuto (cada uno crea una suscripción en PayPal).
 */
@ConfigurationProperties("app.rate-limit")
public record RateLimitProperties(int loginPerMinute, int refreshPerMinute, int registrationsPerMinute, int passwordResetPerMinute,
                                int videoUploadsPerMinute, @DefaultValue("300") int publicSitePerMinute, @DefaultValue("10") int checkoutPerMinute) { }
