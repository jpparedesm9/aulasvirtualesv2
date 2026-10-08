package cloud.aulasvirtuales.lms.storage;

import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;

public interface ObjectStorage {
    record ObjectMeta(long sizeBytes, String contentType, String etag) { }

    /** PUT prefirmado con Content-Type y Content-Length firmados (y, si está activado, escritura condicional If-None-Match: *). */
    String presignPut(String key, String contentType, long sizeBytes, Duration ttl);
    /** Cabeceras que el cliente debe enviar con el PUT prefirmado (Content-Type y, si está activa, la escritura condicional). */
    Map<String, String> putHeaders(String contentType);
    String presignGet(String key, Duration ttl);
    /** GET prefirmado que fuerza {@code Content-Disposition} en la respuesta (p. ej. {@code attachment; filename="x.svg"}). */
    String presignGet(String key, Duration ttl, String contentDisposition);
    Optional<ObjectMeta> head(String key);
    void delete(String key);
    /** Sube el fichero local (temporal de trabajo, nunca almacenamiento definitivo) al objeto {@code key}. */
    void upload(String key, String contentType, Path file);
    /** Descarga el objeto a {@code target}; el fichero no debe existir. */
    void download(String key, Path target);
    String publicUrl(String key);
}
