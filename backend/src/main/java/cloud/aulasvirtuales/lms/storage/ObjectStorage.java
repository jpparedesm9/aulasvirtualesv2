package cloud.aulasvirtuales.lms.storage;

import java.time.Duration;
import java.util.Optional;

public interface ObjectStorage {
    record ObjectMeta(long sizeBytes, String contentType, String etag) { }

    /** PUT prefirmado con Content-Type y Content-Length firmados (y, si está activado, escritura condicional If-None-Match: *). */
    String presignPut(String key, String contentType, long sizeBytes, Duration ttl);
    String presignGet(String key, Duration ttl);
    Optional<ObjectMeta> head(String key);
    void delete(String key);
    String publicUrl(String key);
}
