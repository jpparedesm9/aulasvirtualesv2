package cloud.aulasvirtuales.lms.site.internal.domain;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.annotations.TenantId;
import org.hibernate.type.SqlTypes;

/** Revisión publicada de la portada (historial acotado a 20 por institución). */
@Entity
@Table(name = "site_home_revision")
public class SiteHomeRevision {
    @Id private UUID id;
    @TenantId @Column(name = "tenant_id", nullable = false) private UUID tenantId;
    @Column(nullable = false) private int version;
    @JdbcTypeCode(SqlTypes.JSON) @Column(nullable = false, columnDefinition = "jsonb") private String content;
    @Column(name = "note") private String note;
    @Column(name = "created_at", nullable = false) private Instant createdAt = Instant.now();
    @Column(name = "created_by") private UUID createdBy;

    protected SiteHomeRevision() { }

    public SiteHomeRevision(int version, String content, String note, UUID createdBy) {
        this.id = UUID.randomUUID();
        this.version = version;
        this.content = content;
        this.note = note;
        this.createdBy = createdBy;
    }

    public UUID getId() { return id; }
    public int getVersion() { return version; }
    public String getContent() { return content; }
    public String getNote() { return note; }
    public Instant getCreatedAt() { return createdAt; }
    public UUID getCreatedBy() { return createdBy; }
}
