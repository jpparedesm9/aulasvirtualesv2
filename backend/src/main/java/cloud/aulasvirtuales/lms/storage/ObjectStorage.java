package cloud.aulasvirtuales.lms.storage;

import java.io.InputStream;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Interface: ObjectStorage
 *
 * Almacén de objetos S3 compatible (S3 o R2) con la configuración vigente. Opera sobre el bucket principal de la plataforma salvo
 * los métodos que reciben un {@code bucket} explícito (la bandeja de RealtimeKit y otros orígenes de la misma cuenta).
 *
 * Quien necesite subir archivos de usuario no usa esta interfaz sino {@link Assets}, que además gestiona filas, cuotas y propósito.
 */
public interface ObjectStorage {
    record ObjectMeta(long sizeBytes, String contentType, String etag) { }

    /**
     * Constant: DELETE_BATCH
     *
     * Máximo de claves por llamada a {@code DeleteObjects} (límite de S3 y R2).
     */
    int DELETE_BATCH = 1000;

    /**
     * Function: presignPut
     *
     * PUT prefirmado con Content-Type y Content-Length firmados (y, si está activado, escritura condicional If-None-Match: *).
     */
    String presignPut(String key, String contentType, long sizeBytes, Duration ttl);

    /**
     * Function: putHeaders
     *
     * Cabeceras que el cliente debe enviar con el PUT prefirmado (Content-Type y, si está activa, la escritura condicional).
     */
    Map<String, String> putHeaders(String contentType);

    String presignGet(String key, Duration ttl);

    /**
     * Function: presignGet
     *
     * GET prefirmado que fuerza {@code Content-Disposition} en la respuesta (p. ej. {@code attachment; filename="x.svg"}).
     */
    String presignGet(String key, Duration ttl, String contentDisposition);

    Optional<ObjectMeta> head(String key);

    void delete(String key);

    /**
     * Function: listKeys
     *
     * Todas las claves del bucket principal que empiezan por {@code prefix}, en el orden del almacén (sigue las páginas de
     * {@code ListObjectsV2}).
     *
     * Parameters:
     *
     *    prefix - Carpeta: no vacía y terminada en {@code /}.
     *
     * Throws:
     *
     *    IllegalArgumentException si el prefijo no cumple esa forma.
     */
    List<String> listKeys(String prefix);

    /**
     * Function: deleteAll
     *
     * Borra las claves del bucket principal en lotes de {@link #DELETE_BATCH} ({@code DeleteObjects}); una clave que no existe no es
     * error. Cualquier fallo, también el de una sola clave dentro de un lote que respondió 200, se propaga; los lotes anteriores
     * quedan borrados.
     */
    void deleteAll(Collection<String> keys);

    /**
     * Function: upload
     *
     * Sube el fichero local (temporal de trabajo, nunca almacenamiento definitivo) al objeto {@code key}.
     */
    void upload(String key, String contentType, Path file);

    /**
     * Function: download
     *
     * Descarga el objeto a {@code target}; el fichero no debe existir.
     */
    void download(String key, Path target);

    /**
     * Function: read
     *
     * Flujo de lectura de un objeto del bucket principal (el llamante lo cierra).
     *
     * Throws:
     *
     *    MissingObjectException si el objeto no existe; cualquier otro fallo del almacén se propaga tal cual.
     */
    InputStream read(String key);

    String publicUrl(String key);

    /**
     * Class: CopyUnsupportedException
     *
     * El almacenamiento no sabe copiar entre estos buckets en el servidor (p. ej. {@code NotImplemented}): hay que pasar los bytes.
     */
    class CopyUnsupportedException extends RuntimeException {
        public CopyUnsupportedException(Throwable cause) { super("copy between buckets not supported", cause); }
    }

    /**
     * Class: MissingObjectException
     *
     * El objeto no está en el bucket (p. ej. un respaldo restaurado sin archivos); distinto de un almacén caído o sin permiso.
     */
    class MissingObjectException extends RuntimeException {
        public MissingObjectException(String key, Throwable cause) { super("object not found: " + key, cause); }
    }

    /**
     * Function: headObject
     *
     * HEAD de un objeto de CUALQUIER bucket de la cuenta (p. ej. la bandeja de RealtimeKit); vacío si no existe.
     */
    Optional<ObjectMeta> headObject(String bucket, String key);

    /**
     * Function: copyObject
     *
     * Copia servidor-a-servidor {@code srcBucket/srcKey} al bucket principal con la clave {@code dstKey} y el tipo dado.
     *
     * Throws:
     *
     *    CopyUnsupportedException si el almacenamiento no admite la copia entre buckets.
     */
    void copyObject(String srcBucket, String srcKey, String dstKey, String contentType);

    /**
     * Function: getObject
     *
     * Flujo de lectura de un objeto de cualquier bucket (el llamante lo cierra).
     */
    InputStream getObject(String bucket, String key);

    /**
     * Function: putStream
     *
     * Escribe el flujo en el bucket principal sin cargarlo en memoria. Si el flujo falla a medias no queda objeto parcial.
     *
     * Parameters:
     *
     *    sizeBytes - Longitud del flujo; negativo significa desconocida (subida multiparte).
     */
    void putStream(String key, String contentType, InputStream in, long sizeBytes);

    void deleteObject(String bucket, String key);

    /**
     * Function: headBucket
     *
     * ¿Existe el bucket y hay acceso a él? Lanza ante cualquier fallo; el llamante decide.
     */
    boolean headBucket(String bucket);

    /**
     * Interface: Source
     *
     * Acceso a un bucket de origen (la bandeja de RealtimeKit). Con {@code accessKey}/{@code secretKey} usa ESAS credenciales (la
     * bandeja suele tener una clave R2 limitada solo a ese bucket, distinta de la del bucket principal); sin ellas, las del backend.
     */
    interface Source extends AutoCloseable {
        /**
         * Function: reachable
         *
         * ¿Existe el bucket y estas credenciales llegan a él? Nunca lanza.
         */
        boolean reachable();
        Optional<ObjectMeta> head(String key);
        InputStream get(String key);
        void delete(String key);
        /**
         * Function: canServerSideCopy
         *
         * Solo es posible la copia servidor-a-servidor si el origen se lee con las mismas credenciales que el destino.
         */
        boolean canServerSideCopy();
        String bucket();
        @Override void close();
    }

    default Source openSource(String bucket, String accessKey, String secretKey) {
        ObjectStorage self = this;
        return new Source() {
            @Override public boolean reachable() {
                try { return self.headBucket(bucket); } catch (RuntimeException e) { return false; }
            }
            @Override public Optional<ObjectMeta> head(String key) { return self.headObject(bucket, key); }
            @Override public InputStream get(String key) { return self.getObject(bucket, key); }
            @Override public void delete(String key) { self.deleteObject(bucket, key); }
            @Override public boolean canServerSideCopy() { return true; }
            @Override public String bucket() { return bucket; }
            @Override public void close() { }
        };
    }
}
