package cloud.aulasvirtuales.lms.media.internal.domain;

import cloud.aulasvirtuales.lms.media.MediaProvider;
import cloud.aulasvirtuales.lms.media.VideoStatus;
import cloud.aulasvirtuales.lms.media.YouTubeLink;
import jakarta.persistence.*;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import org.hibernate.annotations.TenantId;

@Entity
@Table(name = "media_video")
public class MediaVideo {
    /** Error de un vídeo cuyo tamaño real en Bunny supera con mucho lo permitido (I-1). */
    public static final String OVER_QUOTA = "over-quota";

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
    @Column(name = "asset_id") private UUID assetId;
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

    /** Vídeo que el navegador sube directo a S3/R2: el objeto es el asset COURSE_VIDEO; external_id = id del asset. */
    public static MediaVideo s3(UUID id, UUID assetId, String title, long declaredBytes, UUID createdBy) {
        MediaVideo v = new MediaVideo();
        v.id = id;
        v.provider = MediaProvider.S3;
        v.externalId = assetId.toString();
        v.assetId = assetId;
        v.title = title;
        v.status = VideoStatus.CREATED;
        v.encodeProgress = 0;
        v.declaredSizeBytes = declaredBytes;
        v.createdBy = createdBy;
        return v;
    }

    /** S3: el objeto ya está subido y comprobado (HEAD). READY al instante, sin codificación. True si cambió. La duración (opcional) viene del navegador. */
    public boolean markUploaded(long realSize, Integer duration) {
        if (status == VideoStatus.READY) return false;
        updatedAt = Instant.now();
        status = VideoStatus.READY;
        encodeProgress = 100;
        sizeBytes = Math.max(0L, realSize);
        if (duration != null && duration > 0) durationSeconds = duration;
        error = null;
        return true;
    }

    /**
     * Aplica el estado leído en Bunny y devuelve true si algo cambió (así se deduplican webhooks y sondeos repetidos).
     * READY es terminal: un estado posterior distinto (re-codificación, aviso tardío) no lo degrada, no libera su cuota y no toca
     * la fila. En otro caso siempre renueva updated_at: el sondeo no lo vuelve a pedir antes de poll-min-age.
     */
    public boolean applyRemote(VideoStatus next, int progress, int length, long storageSize, String thumbnail) {
        if (status == VideoStatus.READY && next != VideoStatus.READY) return false;
        updatedAt = Instant.now();
        int p = Math.max(0, Math.min(100, progress));
        Integer duration = next == VideoStatus.READY ? Integer.valueOf(Math.max(0, length)) : durationSeconds;
        Long size = next == VideoStatus.READY ? Long.valueOf(Math.max(0L, storageSize)) : sizeBytes;
        String thumb = next == VideoStatus.READY ? thumbnail : thumbnailUrl;
        String err = next == VideoStatus.FAILED ? "bunny-status" : null;
        boolean changed = next != status || p != encodeProgress || !Objects.equals(duration, durationSeconds)
                || !Objects.equals(size, sizeBytes) || !Objects.equals(thumb, thumbnailUrl) || !Objects.equals(err, error);
        status = next;
        encodeProgress = p;
        durationSeconds = duration;
        sizeBytes = size;
        thumbnailUrl = thumb;
        error = err;
        return changed;
    }

    /** Fallo detectado aquí (p. ej. Bunny ya no lo conoce). Un vídeo READY no se degrada. Devuelve true si algo cambió. */
    public boolean markFailed(String reason) {
        if (status == VideoStatus.READY) return false;
        updatedAt = Instant.now();
        boolean changed = status != VideoStatus.FAILED || !Objects.equals(error, reason);
        status = VideoStatus.FAILED;
        error = reason;
        return changed;
    }

    /**
     * Bunny informa un tamaño muy por encima de lo declarado (I-1): FAILED con {@code over-quota}, también desde READY (una
     * re-subida con la firma TUS aún vigente podría inflar un vídeo ya listo). FAILED no cuenta en la cuota. True si algo cambió.
     */
    public boolean markOverQuota() {
        if (status == VideoStatus.FAILED && OVER_QUOTA.equals(error)) return false;
        updatedAt = Instant.now();
        status = VideoStatus.FAILED;
        error = OVER_QUOTA;
        return true;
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
    public UUID getAssetId() { return assetId; }
    public String getError() { return error; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
}
