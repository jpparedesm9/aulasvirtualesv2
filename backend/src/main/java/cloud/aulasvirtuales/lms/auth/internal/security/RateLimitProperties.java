package cloud.aulasvirtuales.lms.auth.internal.security;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code publicSitePerMinute}: lecturas GET de {@code /api/public/site/*} por IP y minuto (cupo generoso: son consultas baratas).
 * {@code checkoutPerMinute}: POST {@code /api/tenant/billing/checkout} por IP y minuto (cada uno crea una suscripción en PayPal).
 * {@code membershipJoinPerMinute}: POST {@code /api/public/membership/join} por IP y minuto (crea una cuenta y una suscripción de PayPal).
 * {@code membershipPublicPerMinute}: POST {@code /api/public/membership/return} y {@code /confirm} por IP y minuto.
 * {@code withdrawalRequestPerMinute}: POST {@code /api/tenant/withdrawals} (solicitud de retiro) por IP y minuto, además del límite diario por institución.
 * {@code calendarFeedPerMinute}: GET (y HEAD) {@code /api/public/calendar/feed/*} (feed de suscripción al calendario) por IP y minuto.
 * {@code certificateVerifyPerMinute}: GET (y HEAD) {@code /api/public/certificates/*} (verificación pública de certificados y su PDF) por IP
 * y minuto.
 * {@code ssoStartPerMinute}, {@code ssoCallbackPerMinute}, {@code ssoExchangePerMinute}: POST {@code /api/auth/sso/start},
 * {@code /api/public/sso/callback} y {@code /api/auth/sso/exchange} (ingreso con Google y Microsoft) por IP y minuto.
 * {@code quizAttemptStartPerMinute}: POST {@code /api/tenant/courses/*}{@code /quizzes/*}{@code /attempts} (empezar un intento) por IP y
 * minuto, en todos los cuestionarios: un techo contra inundaciones (2000), no un freno de colegios, que comparten IP; las claves equivocadas
 * se frenan por persona y cuestionario en el módulo {@code quiz}.
 */
@ConfigurationProperties("app.rate-limit")
public record RateLimitProperties(int loginPerMinute, int refreshPerMinute, int registrationsPerMinute, int passwordResetPerMinute,
                                int videoUploadsPerMinute, @DefaultValue("300") int publicSitePerMinute, @DefaultValue("10") int checkoutPerMinute,
                                @DefaultValue("5") int membershipJoinPerMinute, @DefaultValue("30") int membershipPublicPerMinute,
                                @DefaultValue("10") int withdrawalRequestPerMinute, @DefaultValue("60") int calendarFeedPerMinute,
                                @DefaultValue("30") int certificateVerifyPerMinute, @DefaultValue("60") int ssoStartPerMinute,
                                @DefaultValue("60") int ssoCallbackPerMinute, @DefaultValue("60") int ssoExchangePerMinute,
                                @DefaultValue("2000") int quizAttemptStartPerMinute) { }
