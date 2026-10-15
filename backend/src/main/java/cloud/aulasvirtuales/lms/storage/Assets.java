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
    /** Orígenes de storage que el frontend necesita para su CSP. */
    StorageEndpoints endpoints();
}
