package cloud.aulasvirtuales.lms.storage.internal.domain;

import cloud.aulasvirtuales.lms.storage.AssetPurpose;
import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.TenantId;

@Entity
@Table(name = "asset")
public class Asset {
    public enum Status { PENDING, READY, REJECTED }
    public enum Visibility { PUBLIC, PRIVATE }

    @Id private UUID id;
    @TenantId @Column(name = "tenant_id", nullable = false) private UUID tenantId;
    @Column(name = "storage_key", nullable = false, unique = true) private String storageKey;
    @Column(name = "content_type", nullable = false) private String contentType;
    @Column(name = "size_bytes", nullable = false) private long sizeBytes;
    private String etag;
    @Column(name = "original_filename", nullable = false) private String originalFilename;
    @Enumerated(EnumType.STRING) @Column(nullable = false) private Visibility visibility;
    @Enumerated(EnumType.STRING) @Column(nullable = false) private Status status = Status.PENDING;
    @Column(name = "owner_user_id") private UUID ownerUserId;
    @Enumerated(EnumType.STRING) @Column(nullable = false) private AssetPurpose purpose = AssetPurpose.BRANDING;
    @Column(name = "created_at", nullable = false, updatable = false) private Instant createdAt = Instant.now();
    @Column(name = "completed_at") private Instant completedAt;

    protected Asset() { }

    public Asset(UUID id, String storageKey, String contentType, long sizeBytes, String originalFilename, Visibility visibility, UUID ownerUserId) {
        this(id, storageKey, contentType, sizeBytes, originalFilename, visibility, ownerUserId, AssetPurpose.BRANDING);
    }

    public Asset(UUID id, String storageKey, String contentType, long sizeBytes, String originalFilename, Visibility visibility, UUID ownerUserId,
                 AssetPurpose purpose) {
        this.id = id;
        this.storageKey = storageKey;
        this.contentType = contentType;
        this.sizeBytes = sizeBytes;
        this.originalFilename = originalFilename;
        this.visibility = visibility;
        this.ownerUserId = ownerUserId;
        this.purpose = purpose;
    }

    public UUID getId() { return id; }
    public String getStorageKey() { return storageKey; }
    public String getContentType() { return contentType; }
    public long getSizeBytes() { return sizeBytes; }
    public String getOriginalFilename() { return originalFilename; }
    public Visibility getVisibility() { return visibility; }
    public Status getStatus() { return status; }
    public AssetPurpose getPurpose() { return purpose; }
    public UUID getOwnerUserId() { return ownerUserId; }

    public void markReady(long realSize, String etag) {
        this.sizeBytes = realSize; this.etag = etag; this.status = Status.READY; this.completedAt = Instant.now();
    }
}
