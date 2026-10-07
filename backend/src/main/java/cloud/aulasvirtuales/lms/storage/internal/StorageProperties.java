package cloud.aulasvirtuales.lms.storage.internal;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("app.storage")
public record StorageProperties(String endpoint, String region, String bucket, String accessKey, String secretKey,
                                boolean pathStyle, String publicBaseUrl, long maxUploadBytes) { }
