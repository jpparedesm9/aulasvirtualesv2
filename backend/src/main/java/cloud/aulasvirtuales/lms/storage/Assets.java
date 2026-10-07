package cloud.aulasvirtuales.lms.storage;

import java.util.Optional;
import java.util.UUID;

public interface Assets {
    UploadTicket requestUpload(UploadRequest request, UUID ownerUserId);
    AssetView complete(UUID assetId);
    Optional<AssetView> find(UUID assetId);
    /** URL pública (asset PUBLIC) o GET prefirmado 10 min (PRIVATE). 409 si el asset no está READY. */
    String accessUrl(UUID assetId);
    Optional<String> publicUrl(UUID assetId);
    /** Orígenes de storage que el frontend necesita para su CSP. */
    StorageEndpoints endpoints();
}
