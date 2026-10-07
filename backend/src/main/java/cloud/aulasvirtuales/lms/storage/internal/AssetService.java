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
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Service
@Transactional
public class AssetService implements Assets {

    static final Set<String> ALLOWED_TYPES = Set.of("image/png", "image/jpeg", "image/svg+xml", "image/webp", "image/x-icon",
            "image/vnd.microsoft.icon", "application/pdf");
    private static final Duration UPLOAD_TTL = Duration.ofMinutes(10);
    private static final Duration DOWNLOAD_TTL = Duration.ofMinutes(10);

    private final AssetRepository assets;
    private final ObjectStorage storage;
    private final StorageConfigProvider config;
    private final TransactionTemplate tx;

    public AssetService(AssetRepository assets, ObjectStorage storage, StorageConfigProvider config, PlatformTransactionManager txManager) {
        this.assets = assets;
        this.storage = storage;
        this.config = config;
        this.tx = new TransactionTemplate(txManager);
    }

    @Override
    public UploadTicket requestUpload(UploadRequest r, UUID ownerUserId) {
        StorageProperties props = config.current();
        if (!ALLOWED_TYPES.contains(r.contentType())) throw new DomainException(ErrorCode.ASSET_INVALID, r.contentType());
        if (r.sizeBytes() > props.maxUploadBytes()) throw new DomainException(ErrorCode.ASSET_INVALID, "size > " + props.maxUploadBytes());
        UUID id = UUID.randomUUID();
        String scope = r.visibility() == UploadRequest.Visibility.PUBLIC ? "pub" : "prv";
        String key = "t/" + TenantContext.require() + "/" + scope + "/" + Year.now() + "/" + id;
        String safeName = r.filename().replaceAll("[^A-Za-z0-9._-]", "_");
        assets.save(new Asset(id, key, r.contentType(), r.sizeBytes(), safeName,
                Asset.Visibility.valueOf(r.visibility().name()), ownerUserId));
        String url = storage.presignPut(key, r.contentType(), r.sizeBytes(), UPLOAD_TTL);
        return new UploadTicket(id, url, uploadHeaders(r.contentType(), props.conditionalPut()), Instant.now().plus(UPLOAD_TTL));
    }

    private static Map<String, String> uploadHeaders(String contentType, boolean conditionalPut) {
        return conditionalPut ? Map.of("Content-Type", contentType, "If-None-Match", "*") : Map.of("Content-Type", contentType);
    }

    /** Las llamadas a S3 (head/delete) van fuera de transacción; solo marcar READY abre una transacción corta. */
    @Override
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public AssetView complete(UUID assetId) {
        StorageProperties props = config.current();
        Asset a = assets.findById(assetId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        if (a.getStatus() == Asset.Status.READY) return view(a);
        ObjectStorage.ObjectMeta meta = storage.head(a.getStorageKey())
                .orElseThrow(() -> new DomainException(ErrorCode.ASSET_INVALID, "object not uploaded"));
        boolean typeOk = meta.contentType() == null || meta.contentType().equalsIgnoreCase(a.getContentType());
        if (meta.sizeBytes() != a.getSizeBytes() || meta.sizeBytes() > props.maxUploadBytes() || !typeOk) {
            storage.delete(a.getStorageKey());
            throw new DomainException(ErrorCode.ASSET_INVALID, "size/type mismatch");
        }
        return tx.execute(status -> {
            Asset fresh = assets.findById(assetId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
            if (fresh.getStatus() != Asset.Status.READY) fresh.markReady(meta.sizeBytes(), meta.etag());
            return view(fresh);
        });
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

    @Override
    public StorageEndpoints endpoints() {
        StorageProperties props = config.current();
        String origin = "";
        if (props.endpoint() != null && !props.endpoint().isBlank()) {
            java.net.URI u = java.net.URI.create(props.endpoint());
            origin = u.getScheme() + "://" + u.getHost() + (u.getPort() == -1 ? "" : ":" + u.getPort());
        }
        return new StorageEndpoints(props.publicBaseUrl() == null ? "" : props.publicBaseUrl(), origin);
    }

    private AssetView view(Asset a) {
        String url = a.getStatus() == Asset.Status.READY && a.getVisibility() == Asset.Visibility.PUBLIC
                ? storage.publicUrl(a.getStorageKey()) : null;
        return new AssetView(a.getId(), a.getContentType(), a.getSizeBytes(), a.getOriginalFilename(),
                a.getVisibility().name(), a.getStatus().name(), url);
    }
}
