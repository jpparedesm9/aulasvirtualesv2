package cloud.aulasvirtuales.lms.storage;

import java.io.InputStream;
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

    /** El almacenamiento no sabe copiar entre estos buckets en el servidor (p. ej. {@code NotImplemented}): hay que pasar los bytes. */
    class CopyUnsupportedException extends RuntimeException {
        public CopyUnsupportedException(Throwable cause) { super("copy between buckets not supported", cause); }
    }

    /** HEAD de un objeto de CUALQUIER bucket de la cuenta (p. ej. la bandeja de RealtimeKit); vacío si no existe. */
    Optional<ObjectMeta> headObject(String bucket, String key);
    /**
     * Copia servidor-a-servidor {@code srcBucket/srcKey} al bucket principal con la clave {@code dstKey} y el tipo dado.
     * @throws CopyUnsupportedException si el almacenamiento no admite la copia entre buckets
     */
    void copyObject(String srcBucket, String srcKey, String dstKey, String contentType);
    /** Flujo de lectura de un objeto de cualquier bucket (el llamante lo cierra). */
    InputStream getObject(String bucket, String key);
    /**
     * Escribe el flujo en el bucket principal sin cargarlo en memoria. {@code sizeBytes} negativo = longitud desconocida
     * (subida multiparte). Si el flujo falla a medias no queda objeto parcial.
     */
    void putStream(String key, String contentType, InputStream in, long sizeBytes);
    void deleteObject(String bucket, String key);
    /** ¿Existe el bucket y hay acceso a él? Lanza ante cualquier fallo; el llamante decide. */
    boolean headBucket(String bucket);
}
