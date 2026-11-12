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
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
@Transactional
public class AssetService implements Assets {

    private static final Logger log = LoggerFactory.getLogger(AssetService.class);

    private static final Duration UPLOAD_TTL = Duration.ofMinutes(10);
    private static final Duration DOWNLOAD_TTL = Duration.ofMinutes(10);

    private final AssetRepository assets;
    private final ObjectStorage storage;
    private final StorageConfigProvider config;
    private final MaterialUploadProperties material;
    private final ForumUploadProperties forum;
    private final AssignmentUploadProperties assignment;
    private final EdgeDeliveryProperties edge;
    private final TransactionTemplate tx;
    private final AssetImporter importer;

    public AssetService(AssetRepository assets, ObjectStorage storage, StorageConfigProvider config, MaterialUploadProperties material,
                        ForumUploadProperties forum, AssignmentUploadProperties assignment, EdgeDeliveryProperties edge,
                        PlatformTransactionManager txManager) {
        this.assets = assets;
        this.storage = storage;
        this.config = config;
        this.material = material;
        this.forum = forum;
        this.assignment = assignment;
        this.edge = edge;
        this.tx = new TransactionTemplate(txManager);
        this.importer = new AssetImporter(assets, storage, tx);
    }

    @Override
    public UploadTicket requestUpload(UploadRequest r, UUID ownerUserId) {
        StorageProperties props = config.current();
        AssetPurpose purpose = r.purposeOrDefault();
        if (purpose == AssetPurpose.CERTIFICATE) throw new DomainException(ErrorCode.ASSET_INVALID, "purpose");   // solo lo genera el servidor (store)
        if (!AssetTypePolicy.allows(purpose, r.contentType())) throw new DomainException(ErrorCode.ASSET_INVALID, r.contentType());
        long max = maxBytes(purpose, props);
        if (r.sizeBytes() > max) throw new DomainException(ErrorCode.ASSET_INVALID, "size > " + max);
        if (purpose != AssetPurpose.BRANDING && purpose != AssetPurpose.SITE_IMAGE && purpose != AssetPurpose.EVENT_COVER && r.visibility() != UploadRequest.Visibility.PRIVATE) {
            throw new DomainException(ErrorCode.ASSET_INVALID, "visibility");
        }
        UUID id = UUID.randomUUID();
        String scope = r.visibility() == UploadRequest.Visibility.PUBLIC ? "pub" : "prv";
        String key = "t/" + TenantContext.require() + "/" + scope + "/" + Year.now() + "/" + id;
        String safeName = r.filename().replaceAll("[^A-Za-z0-9._-]", "_");
        assets.save(new Asset(id, key, r.contentType(), r.sizeBytes(), safeName,
                Asset.Visibility.valueOf(r.visibility().name()), ownerUserId, purpose));
        String url = storage.presignPut(key, r.contentType(), r.sizeBytes(), UPLOAD_TTL);
        return new UploadTicket(id, url, uploadHeaders(r.contentType(), props.conditionalPut()), Instant.now().plus(UPLOAD_TTL));
    }

    /** Material y vídeo de curso comparten el tope técnico de un PUT (S3_MATERIAL_MAX_UPLOAD_BYTES); la marca tiene el suyo; el certificado, 5 MB. */
    private long maxBytes(AssetPurpose purpose, StorageProperties props) {
        return switch (purpose) {
            case BRANDING -> props.maxUploadBytes();
            case SITE_IMAGE, EVENT_COVER -> Math.min(AssetTypePolicy.SITE_IMAGE_MAX_BYTES, material.maxUploadBytes());
            case FORUM_ATTACHMENT -> Math.min(forum.maxAttachmentBytes(), material.maxUploadBytes());
            case ASSIGNMENT_SUBMISSION -> Math.min(assignment.maxUploadBytes(), material.maxUploadBytes());
            case CERTIFICATE -> AssetTypePolicy.CERTIFICATE_MAX_BYTES;
            default -> material.maxUploadBytes();
        };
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
        // Un vídeo sin Content-Type no se puede servir en línea con su tipo: se rechaza (R2/S3 guardan el tipo firmado en el PUT).
        boolean typeOk = meta.contentType() == null ? a.getPurpose() != AssetPurpose.COURSE_VIDEO
                : meta.contentType().equalsIgnoreCase(a.getContentType());
        if (meta.sizeBytes() != a.getSizeBytes() || meta.sizeBytes() > maxBytes(a.getPurpose(), props) || !typeOk) {
            storage.delete(a.getStorageKey());
            throw new DomainException(ErrorCode.ASSET_INVALID, "size/type mismatch");
        }
        return tx.execute(status -> {
            Asset fresh = assets.findById(assetId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
            if (fresh.getStatus() != Asset.Status.READY) fresh.markReady(meta.sizeBytes(), meta.etag());
            return view(fresh);
        });
    }

    /** Todo el trabajo con el almacenamiento va fuera de transacción; el insert final abre la suya (ver {@link AssetImporter}). */
    @Override
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public AssetView importFromBucket(String sourceBucket, String sourceKey, String accessKey, String secretKey, ImportRequest request) {
        return view(importer.fromBucket(sourceBucket, sourceKey, accessKey, secretKey, request));
    }

    @Override
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public AssetView importFromUrl(java.net.URI url, ImportRequest request) {
        return view(importer.fromUrl(url, request));
    }

    @Override
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public AssetView store(byte[] content, ImportRequest request) {
        long max = request == null || request.purpose() == null ? 0 : maxBytes(request.purpose(), config.current());
        return view(importer.fromBytes(content, request, max));
    }

    /**
     * La fila se lee en una transacción corta; el GET al almacenamiento va fuera de ella. Una fila cuyo objeto ya no está (un respaldo
     * restaurado sin archivos) es el mismo 404 que una que no existe.
     */
    @Override
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public java.io.InputStream open(UUID assetId) {
        String key = tx.execute(status -> assets.findById(assetId).filter(a -> a.getStatus() == Asset.Status.READY)
                .map(Asset::getStorageKey).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND)));
        try {
            return storage.read(key);
        } catch (ObjectStorage.MissingObjectException e) {
            log.warn("Asset {} READY sin objeto en el almacén", assetId);
            throw new DomainException(ErrorCode.NOT_FOUND);
        }
    }

    @Override
    public boolean bucketReachable(String bucket, String accessKey, String secretKey) {
        try (ObjectStorage.Source source = storage.openSource(bucket, accessKey, secretKey)) {
            return source.reachable();
        } catch (RuntimeException e) {
            return false;
        }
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
    @Transactional(readOnly = true)
    public Map<UUID, AssetView> findAll(Collection<UUID> assetIds) {
        if (assetIds.isEmpty()) return Map.of();
        return assets.findAllById(assetIds).stream().map(this::view).collect(Collectors.toMap(AssetView::id, Function.identity()));
    }

    @Override
    @Transactional(readOnly = true)
    public String downloadUrl(UUID assetId, boolean inline) {
        return downloadUrl(assetId, inline, DOWNLOAD_TTL);
    }

    @Override
    @Transactional(readOnly = true)
    public String downloadUrl(UUID assetId, boolean inline, Duration ttl) {
        Asset a = assets.findById(assetId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        if (a.getStatus() != Asset.Status.READY) throw new DomainException(ErrorCode.CONFLICT);
        boolean asInline = inline && AssetTypePolicy.isInlineSafe(a.getContentType());
        return storage.presignGet(a.getStorageKey(), ttl, AssetTypePolicy.contentDisposition(asInline, a.getOriginalFilename()));
    }

    @Override
    @Transactional(readOnly = true)
    public StreamUrl streamUrl(UUID assetId) {
        Asset a = assets.findById(assetId).filter(x -> x.getPurpose() == AssetPurpose.COURSE_VIDEO)
                .orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        if (a.getStatus() != Asset.Status.READY) throw new DomainException(ErrorCode.CONFLICT);
        Duration ttl = edge.ttl();
        Instant expiresAt = Instant.now().plus(ttl).truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
        if (!edge.enabled()) {
            boolean asInline = AssetTypePolicy.isInlineSafe(a.getContentType());
            return new StreamUrl(storage.presignGet(a.getStorageKey(), ttl, AssetTypePolicy.contentDisposition(asInline, a.getOriginalFilename())), expiresAt);
        }
        return new StreamUrl(EdgeUrlSigner.url(edge.baseUrl(), edge.signingKey(), a.getStorageKey(), expiresAt), expiresAt);
    }

    @Override
    public boolean edgeDeliveryActive() { return edge.enabled(); }

    @Override
    @Transactional(readOnly = true)
    public long readyBytes(AssetPurpose purpose) {
        return assets.sumSizeBytes(purpose, Asset.Status.READY);
    }

    @Override
    @Transactional(readOnly = true)
    public long pendingBytes(AssetPurpose purpose, Instant since) {
        return assets.sumSizeBytesSince(purpose, Asset.Status.PENDING, since);
    }

    @Override
    public void delete(UUID assetId) {
        assets.findById(assetId).ifPresent(a -> {
            String key = a.getStorageKey();
            assets.delete(a);
            afterCommit(() -> deleteObjectQuietly(key));
        });
    }

    /** COURSE_VIDEO queda fuera: su vídeo (FK NO ACTION) lo borra antes la limpieza de vídeos S3 abandonados del módulo material. */
    @Override
    public int deleteStalePending(Instant before) {
        List<UUID> ids = assets.idsByStatusCreatedBeforeExcept(Asset.Status.PENDING, before, AssetPurpose.COURSE_VIDEO);
        ids.forEach(this::delete);
        return ids.size();
    }

    @Override
    @Transactional(readOnly = true)
    public List<UUID> readyIdsCompletedBefore(AssetPurpose purpose, Instant before) {
        return assets.idsByPurposeStatusCompletedBefore(purpose, Asset.Status.READY, before);
    }

    private static void afterCommit(Runnable action) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            action.run();
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCommit() { action.run(); }
        });
    }

    private void deleteObjectQuietly(String key) {
        try {
            storage.delete(key);
        } catch (RuntimeException e) {
            log.warn("No se pudo borrar el objeto {} del almacenamiento: {}", key, e.toString());
        }
    }

    @Override
    public long maxUploadBytes(AssetPurpose purpose) {
        return maxBytes(purpose, config.current());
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
                a.getVisibility().name(), a.getStatus().name(), url, a.getPurpose().name(), a.getOwnerUserId());
    }
}
