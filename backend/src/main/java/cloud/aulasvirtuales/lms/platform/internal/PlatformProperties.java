package cloud.aulasvirtuales.lms.platform.internal;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("app.platform")
public record PlatformProperties(String bootstrapAdminEmail, String bootstrapAdminPassword) { }
