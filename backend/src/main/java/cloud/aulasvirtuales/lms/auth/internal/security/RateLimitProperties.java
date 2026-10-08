package cloud.aulasvirtuales.lms.auth.internal.security;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("app.rate-limit")
public record RateLimitProperties(int loginPerMinute, int refreshPerMinute, int registrationsPerMinute, int passwordResetPerMinute,
                                int videoUploadsPerMinute) { }
