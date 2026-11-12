package cloud.aulasvirtuales.lms.storage;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

public interface Assets {
    UploadTicket requestUpload(UploadRequest request, UUID ownerUserId);
    AssetView complete(UUID assetId);
    Optional<AssetView> find(UUID assetId);
    /** Assets de la institución actual por id (los que no existen se omiten). */
    Map<UUID, AssetView> findAll(Collection<UUID> assetIds);
    /** URL pública (asset PUBLIC) o GET prefirmado 10 min (PRIVATE). 409 si el asset no está READY. */
    String accessUrl(UUID assetId);
    /** GET prefirmado 10 min con Content-Disposition: {@code inline} solo si se pide y el tipo es seguro; si no, {@code attachment}. 409 si no está READY. */
    String downloadUrl(UUID assetId, boolean inline);
    /** Como {@link #downloadUrl(UUID, boolean)} pero con la vigencia dada (vídeo S3: 1 h, para no cortar una clase a los 10 min). */
    String downloadUrl(UUID assetId, boolean inline, java.time.Duration ttl);
    Optional<String> publicUrl(UUID assetId);
    /** URL de reproducción y su caducidad: la misma {@code expiresAt} que lleva el token (un solo reloj). */
    record StreamUrl(String url, java.time.Instant expiresAt) { }
    /**
     * URL de reproducción de un vídeo S3 ({@code COURSE_VIDEO}, 404 para cualquier otro propósito; 409 si no está READY): la del Worker
     * de entrega por el borde (token HMAC) si está configurado, o el GET prefirmado {@code inline} de siempre. Vigencia
     * {@code app.storage.edge.ttl} (1 h por omisión) en ambos casos.
     */
    StreamUrl streamUrl(UUID assetId);
    /** ¿La entrega por el borde está configurada (base y clave)? Etiqueta de las métricas de reproducción. */
    boolean edgeDeliveryActive();
    /** Bytes de los assets READY del propósito dado en la institución actual (cuotas). */
    long readyBytes(AssetPurpose purpose);
    /** Bytes DECLARADOS de los assets PENDING del propósito dado, creados desde {@code since} (los más viejos se consideran abandonados). */
    long pendingBytes(AssetPurpose purpose, java.time.Instant since);
    /** Borra la fila en la transacción en curso y el objeto de S3 después del commit; un fallo de S3 solo se registra. */
    void delete(UUID assetId);
    /** Borra los assets PENDING creados antes de {@code before} (subidas abandonadas), salvo COURSE_VIDEO: fila ya, objeto tras el commit. */
    int deleteStalePending(Instant before);
    /** Ids de los assets READY de ese propósito completados antes de {@code before} (para buscar huérfanos). */
    List<UUID> readyIdsCompletedBefore(AssetPurpose purpose, Instant before);
    /** Tope técnico de un PUT para el propósito dado (el máximo efectivo de un archivo nunca lo supera). */
    long maxUploadBytes(AssetPurpose purpose);
    /**
     * Convierte un objeto de OTRO bucket de la misma cuenta (la bandeja de RealtimeKit) en un asset {@code READY} del bucket principal, con la
     * clave canónica {@code t/<tenant>/<pub|prv>/<año>/<assetId>}: copia servidor-a-servidor (o por streaming si el almacenamiento no
     * copia entre buckets), comprueba el destino y solo entonces inserta la fila; por último borra el origen (un fallo allí solo se registra).
     * 404 si el origen no existe, sin crear nada. No aplica cuotas ni tope de tamaño: eso es de quien publica el asset.
     */
    default AssetView importFromBucket(String sourceBucket, String sourceKey, ImportRequest request) {
        return importFromBucket(sourceBucket, sourceKey, null, null, request);
    }
    /**
     * Como {@link #importFromBucket(String, String, ImportRequest)} pero leyendo el origen con las credenciales dadas (la clave R2 de la
     * bandeja, que puede no tener acceso al bucket principal). Sin credenciales (nulas o en blanco) usa las del backend. Con credenciales
     * propias no hay copia servidor-a-servidor: se pasa por streaming.
     */
    AssetView importFromBucket(String sourceBucket, String sourceKey, String accessKey, String secretKey, ImportRequest request);
    /**
     * Descarga {@code url} por streaming (sin cargarla en memoria) al bucket principal y crea el asset {@code READY}. Solo https (http solo
     * hacia el propio equipo en desarrollo), sin redirecciones, respuesta 200, máximo 5 GiB y 30 min; sin lista blanca de servidores: el
     * llamante solo pasa URLs que su proveedor autenticó. Un fallo no deja objeto ni fila.
     */
    AssetView importFromUrl(java.net.URI url, ImportRequest request);
    /**
     * Guarda bytes que genera el propio servidor (el PDF de un certificado) como asset {@code READY} con la clave canónica
     * {@code t/<tenant>/<pub|prv>/<año>/<assetId>}. Mismas reglas que una importación (tipo admitido por el propósito, privado salvo
     * marca/portadas) y además el tope del propósito y que el contenido sea del tipo declarado (un PDF empieza por {@code %PDF-}); si no,
     * 422 sin crear nada. Como las importaciones, el objeto se escribe fuera de transacción y la fila se inserta en una transacción propia
     * al final: si quien llama revierte la suya, el asset queda (lo borra él o la búsqueda de huérfanos de su propósito).
     */
    AssetView store(byte[] content, ImportRequest request);
    /** Bytes de un asset {@code READY} de la institución actual (el llamante cierra el flujo); 404 si no existe o no está {@code READY}. */
    java.io.InputStream open(UUID assetId);
    /** ¿Existe el bucket y hay acceso a él? Falso ante cualquier error (probador de conexión). */
    default boolean bucketReachable(String bucket) { return bucketReachable(bucket, null, null); }
    /** Como {@link #bucketReachable(String)} con las credenciales dadas (en blanco = las del backend). */
    boolean bucketReachable(String bucket, String accessKey, String secretKey);
    /** Orígenes de storage que el frontend necesita para su CSP. */
    StorageEndpoints endpoints();
}
