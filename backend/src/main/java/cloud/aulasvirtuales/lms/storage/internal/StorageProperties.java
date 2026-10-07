package cloud.aulasvirtuales.lms.storage.internal;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * {@code conditionalPut}: firma {@code If-None-Match: *} en el PUT prefirmado para que un objeto ya subido no pueda
 * sobrescribirse con la misma URL. Desactivar solo con almacenes S3 que no soporten escritura condicional.
 */
@ConfigurationProperties("app.storage")
public record StorageProperties(String endpoint, String region, String bucket, String accessKey, String secretKey,
                                boolean pathStyle, String publicBaseUrl, long maxUploadBytes, boolean conditionalPut) { }
