package cloud.aulasvirtuales.lms.material.internal.domain;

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
    @Column(name = "bunny_enabled", nullable = false) private boolean bunnyEnabled;
    @Column(name = "updated_at", nullable = false) private Instant updatedAt = Instant.now();

    protected TenantQuota() { }

    public TenantQuota(UUID tenantId) { this.tenantId = tenantId; }

    public UUID getTenantId() { return tenantId; }
    public Long getVideoBytesLimit() { return videoBytesLimit; }
    public Long getFileBytesLimit() { return fileBytesLimit; }
    public Long getMaxVideoBytes() { return maxVideoBytes; }
    public Long getMaxFileBytes() { return maxFileBytes; }

    /** Permiso de Bunny Stream para los vídeos nuevos (solo lo cambia el superadministrador; ADR-0028). */
    public boolean isBunnyEnabled() { return bunnyEnabled; }

    public void setBunnyEnabled(boolean bunnyEnabled) {
        this.bunnyEnabled = bunnyEnabled;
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
