package cloud.aulasvirtuales.lms.material.internal.domain;

import cloud.aulasvirtuales.lms.media.MediaProvider;
import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;

/** Cuotas propias de una institución; NULL = valor por defecto de plataforma. La RLS de tenant_quota la aísla. */
@Entity
@Table(name = "tenant_quota")
public class TenantQuota {
    @Id @Column(name = "tenant_id") private UUID tenantId;
    @Column(name = "video_bytes_limit") private Long videoBytesLimit;
    @Column(name = "file_bytes_limit") private Long fileBytesLimit;
    @Column(name = "max_video_bytes") private Long maxVideoBytes;
    @Column(name = "max_file_bytes") private Long maxFileBytes;
    @Enumerated(EnumType.STRING) @Column(name = "video_provider") private MediaProvider videoProvider;
    @Column(name = "meetings_enabled", nullable = false) private boolean meetingsEnabled;
    @Column(name = "meetings_provider") private String meetingsProvider;
    @Column(name = "updated_at", nullable = false) private Instant updatedAt = Instant.now();

    protected TenantQuota() { }

    public TenantQuota(UUID tenantId) { this.tenantId = tenantId; }

    public UUID getTenantId() { return tenantId; }
    public Long getVideoBytesLimit() { return videoBytesLimit; }
    public Long getFileBytesLimit() { return fileBytesLimit; }
    public Long getMaxVideoBytes() { return maxVideoBytes; }
    public Long getMaxFileBytes() { return maxFileBytes; }

    /**
     * Destino de los vídeos nuevos elegido para la institución (S3, BUNNY o VIDEO_SERVICE); NULL = el de la plataforma. Solo lo cambia
     * el superadministrador (ADR-0028). YOUTUBE no es un destino válido: lo valida el controlador.
     */
    public MediaProvider getVideoProvider() { return videoProvider; }

    public void setVideoProvider(MediaProvider videoProvider) {
        this.videoProvider = videoProvider;
        this.updatedAt = Instant.now();
    }

    /** Reuniones en vídeo del calendario activadas para la institución; solo las cambia el superadministrador. */
    public boolean isMeetingsEnabled() { return meetingsEnabled; }

    public void setMeetingsEnabled(boolean meetingsEnabled) {
        this.meetingsEnabled = meetingsEnabled;
        this.updatedAt = Instant.now();
    }

    /**
     * Function: getMeetingsProvider
     *
     * Meeting provider assigned to the institution ({@code REALTIMEKIT} or {@code NEXORA}); null = the platform's. Only the superadmin
     * changes it; the controller validates the value (the table also has a CHECK).
     */
    public String getMeetingsProvider() { return meetingsProvider; }

    public void setMeetingsProvider(String meetingsProvider) {
        this.meetingsProvider = meetingsProvider;
        this.updatedAt = Instant.now();
    }

    public void setFileLimits(Long fileBytesLimit, Long maxFileBytes) {
        this.fileBytesLimit = fileBytesLimit;
        this.maxFileBytes = maxFileBytes;
        this.updatedAt = Instant.now();
    }

    public void setVideoLimits(Long videoBytesLimit, Long maxVideoBytes) {
        this.videoBytesLimit = videoBytesLimit;
        this.maxVideoBytes = maxVideoBytes;
        this.updatedAt = Instant.now();
    }
}
