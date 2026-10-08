package cloud.aulasvirtuales.lms.media.internal.domain;

import cloud.aulasvirtuales.lms.media.MediaProvider;
import cloud.aulasvirtuales.lms.media.VideoStatus;
import cloud.aulasvirtuales.lms.media.YouTubeLink;
import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.TenantId;

@Entity
@Table(name = "media_video")
public class MediaVideo {
    @Id private UUID id;
    @TenantId @Column(name = "tenant_id", nullable = false) private UUID tenantId;
    @Enumerated(EnumType.STRING) @Column(nullable = false) private MediaProvider provider;
    @Column(name = "external_id", nullable = false) private String externalId;
    @Column(nullable = false) private String title;
    @Enumerated(EnumType.STRING) @Column(nullable = false) private VideoStatus status;
    @Column(name = "encode_progress", nullable = false) private int encodeProgress;
    @Column(name = "duration_seconds") private Integer durationSeconds;
    @Column(name = "size_bytes") private Long sizeBytes;
    @Column(name = "thumbnail_url") private String thumbnailUrl;
    @Column(name = "declared_size_bytes") private Long declaredSizeBytes;
    private String error;
    @Column(name = "created_by") private UUID createdBy;
    @Column(name = "created_at", nullable = false, updatable = false) private Instant createdAt = Instant.now();
    @Column(name = "updated_at", nullable = false) private Instant updatedAt = Instant.now();

    protected MediaVideo() { }

    public static MediaVideo youTube(UUID id, YouTubeLink link, String title, UUID createdBy) {
        MediaVideo v = new MediaVideo();
        v.id = id;
        v.provider = MediaProvider.YOUTUBE;
        v.externalId = link.videoId();
        v.title = title;
        v.status = VideoStatus.READY;
        v.encodeProgress = 100;
        v.thumbnailUrl = link.thumbnailUrl();
        v.createdBy = createdBy;
        return v;
    }

    public static MediaVideo bunny(UUID id, String guid, String title, long declaredBytes, UUID createdBy) {
        MediaVideo v = new MediaVideo();
        v.id = id;
        v.provider = MediaProvider.BUNNY;
        v.externalId = guid;
        v.title = title;
        v.status = VideoStatus.CREATED;
        v.encodeProgress = 0;
        v.declaredSizeBytes = declaredBytes;
        v.createdBy = createdBy;
        return v;
    }

    public UUID getId() { return id; }
    public MediaProvider getProvider() { return provider; }
    public String getExternalId() { return externalId; }
    public String getTitle() { return title; }
    public VideoStatus getStatus() { return status; }
    public int getEncodeProgress() { return encodeProgress; }
    public Integer getDurationSeconds() { return durationSeconds; }
    public Long getSizeBytes() { return sizeBytes; }
    public String getThumbnailUrl() { return thumbnailUrl; }
    public Long getDeclaredSizeBytes() { return declaredSizeBytes; }
    public String getError() { return error; }
    public Instant getCreatedAt() { return createdAt; }
}
