package cloud.aulasvirtuales.lms.auth.internal.security;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Class: RateLimitProperties
 *
 * {@code publicSitePerMinute}: GET reads of {@code /api/public/site/*} per IP and minute (generous budget: they are cheap queries).
 * {@code checkoutPerMinute}: POST {@code /api/tenant/billing/checkout} per IP and minute (each one creates a PayPal subscription).
 * {@code membershipJoinPerMinute}: POST {@code /api/public/membership/join} per IP and minute (creates an account and a PayPal subscription).
 * {@code membershipPublicPerMinute}: POST {@code /api/public/membership/return} and {@code /confirm} per IP and minute.
 * {@code withdrawalRequestPerMinute}: POST {@code /api/tenant/withdrawals} (withdrawal request) per IP and minute, in addition to the daily per-institution limit.
 * {@code calendarFeedPerMinute}: GET (and HEAD) {@code /api/public/calendar/feed/*} (calendar subscription feed) per IP and minute.
 * {@code certificateVerifyPerMinute}: GET (and HEAD) {@code /api/public/certificates/*} (public certificate verification and its PDF) per IP
 * and minute.
 * {@code publicFilesPerMinute}: GET (and HEAD) {@code /api/public/files/*} (public files served by the backend without a Worker) per IP and
 * minute.
 * {@code ssoStartPerMinute}, {@code ssoCallbackPerMinute}, {@code ssoExchangePerMinute}: POST {@code /api/auth/sso/start},
 * {@code /api/public/sso/callback} and {@code /api/auth/sso/exchange} (sign-in with Google and Microsoft) per IP and minute.
 * {@code quizAttemptStartPerMinute}: POST {@code /api/tenant/courses/*}{@code /quizzes/*}{@code /attempts} (start an attempt) per IP and
 * minute, across all quizzes: a flood ceiling (2000), not a brake on schools, which share an IP; wrong keys
 * are throttled per person and quiz in the {@code quiz} module.
 */
@ConfigurationProperties("app.rate-limit")
public record RateLimitProperties(int loginPerMinute, int refreshPerMinute, int registrationsPerMinute, int passwordResetPerMinute,
                                int videoUploadsPerMinute, @DefaultValue("300") int publicSitePerMinute, @DefaultValue("10") int checkoutPerMinute,
                                @DefaultValue("5") int membershipJoinPerMinute, @DefaultValue("30") int membershipPublicPerMinute,
                                @DefaultValue("10") int withdrawalRequestPerMinute, @DefaultValue("60") int calendarFeedPerMinute,
                                @DefaultValue("30") int certificateVerifyPerMinute, @DefaultValue("60") int ssoStartPerMinute,
                                @DefaultValue("60") int ssoCallbackPerMinute, @DefaultValue("60") int ssoExchangePerMinute,
                                @DefaultValue("2000") int quizAttemptStartPerMinute, @DefaultValue("600") int publicFilesPerMinute) { }
