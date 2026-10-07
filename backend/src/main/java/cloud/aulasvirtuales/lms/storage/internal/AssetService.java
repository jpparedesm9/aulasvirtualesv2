package cloud.aulasvirtuales.lms.storage.internal;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.storage.*;
import cloud.aulasvirtuales.lms.storage.internal.domain.Asset;
import cloud.aulasvirtuales.lms.storage.internal.repo.AssetRepository;
import java.time.Duration;
import java.time.Instant;
import java.time.Year;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional
public class AssetService implements Assets {

    static final Set<String> ALLOWED_TYPES = Set.of("image/png", "image/jpeg", "image/svg+xml", "image/webp", "image/x-icon",
            "image/vnd.microsoft.icon", "application/pdf");
    private static final Duration UPLOAD_TTL = Duration.ofMinutes(10);
    private static final Duration DOWNLOAD_TTL = Duration.ofMinutes(10);

    private final AssetRepository assets;
    private final ObjectStorage storage;
    private final StorageProperties props;

    public AssetService(AssetRepository assets, ObjectStorage storage, StorageProperties props) {
        this.assets = assets;
        this.storage = storage;
        this.props = props;
    }

    @Override
    public UploadTicket requestUpload(UploadRequest r, UUID ownerUserId) {
        if (!ALLOWED_TYPES.contains(r.contentType())) throw new DomainException(ErrorCode.ASSET_INVALID, r.contentType());
        if (r.sizeBytes() > props.maxUploadBytes()) throw new DomainException(ErrorCode.ASSET_INVALID, "size > " + props.maxUploadBytes());
        UUID id = UUID.randomUUID();
        String key = "t/" + TenantContext.require() + "/" + Year.now() + "/" + id;
        String safeName = r.filename().replaceAll("[^A-Za-z0-9._-]", "_");
        assets.save(new Asset(id, key, r.contentType(), r.sizeBytes(), safeName,
                Asset.Visibility.valueOf(r.visibility().name()), ownerUserId));
        String url = storage.presignPut(key, r.contentType(), UPLOAD_TTL);
        return new UploadTicket(id, url, Map.of("Content-Type", r.contentType()), Instant.now().plus(UPLOAD_TTL));
    }

    @Override
    public AssetView complete(UUID assetId) {
        Asset a = assets.findById(assetId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        if (a.getStatus() == Asset.Status.READY) return view(a);
        ObjectStorage.ObjectMeta meta = storage.head(a.getStorageKey())
                .orElseThrow(() -> new DomainException(ErrorCode.ASSET_INVALID, "object not uploaded"));
        boolean typeOk = meta.contentType() == null || meta.contentType().equalsIgnoreCase(a.getContentType());
        if (meta.sizeBytes() != a.getSizeBytes() || meta.sizeBytes() > props.maxUploadBytes() || !typeOk) {
            storage.delete(a.getStorageKey());
            throw new DomainException(ErrorCode.ASSET_INVALID, "size/type mismatch");
        }
        a.markReady(meta.sizeBytes(), meta.etag());
        return view(a);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<AssetView> find(UUID assetId) {
        return assets.findById(assetId).map(this::view);
    }

    @Override
    @Transactional(readOnly = true)
    public String accessUrl(UUID assetId) {
        Asset a = assets.findById(assetId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        if (a.getStatus() != Asset.Status.READY) throw new DomainException(ErrorCode.CONFLICT);
        return a.getVisibility() == Asset.Visibility.PUBLIC ? storage.publicUrl(a.getStorageKey())
                : storage.presignGet(a.getStorageKey(), DOWNLOAD_TTL);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<String> publicUrl(UUID assetId) {
        return assets.findById(assetId)
                .filter(a -> a.getStatus() == Asset.Status.READY && a.getVisibility() == Asset.Visibility.PUBLIC)
                .map(a -> storage.publicUrl(a.getStorageKey()));
    }

    private AssetView view(Asset a) {
        String url = a.getStatus() == Asset.Status.READY && a.getVisibility() == Asset.Visibility.PUBLIC
                ? storage.publicUrl(a.getStorageKey()) : null;
        return new AssetView(a.getId(), a.getContentType(), a.getSizeBytes(), a.getOriginalFilename(),
                a.getVisibility().name(), a.getStatus().name(), url);
    }
}
