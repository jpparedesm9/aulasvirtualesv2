package cloud.aulasvirtuales.lms.site.internal.domain;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/** Portada de la institución: borrador y última versión publicada (el id es el tenant_id). */
@Entity
@Table(name = "site_home")
public class SiteHomeEntity {
    @Id @Column(name = "tenant_id") private UUID id;   // una fila por institución; el aislamiento lo da la RLS (como tenant_quota)
    @JdbcTypeCode(SqlTypes.JSON) @Column(nullable = false, columnDefinition = "jsonb") private String draft;
    @JdbcTypeCode(SqlTypes.JSON) @Column(columnDefinition = "jsonb") private String published;
    @Column(name = "draft_version", nullable = false) private int draftVersion = 1;
    @Column(name = "published_version", nullable = false) private int publishedVersion;
    @Column(name = "show_to_signed_in", nullable = false) private boolean showToSignedIn;
    @Column(name = "published_at") private Instant publishedAt;
    @Column(name = "published_by") private UUID publishedBy;
    @Column(name = "updated_at", nullable = false) private Instant updatedAt = Instant.now();
    @Column(name = "updated_by") private UUID updatedBy;

    protected SiteHomeEntity() { }

    public SiteHomeEntity(UUID tenantId, String draft) {
        this.id = tenantId;
        this.draft = draft;
    }

    public UUID getId() { return id; }
    public String getDraft() { return draft; }
    public String getPublished() { return published; }
    public int getDraftVersion() { return draftVersion; }
    public int getPublishedVersion() { return publishedVersion; }
    public boolean isShowToSignedIn() { return showToSignedIn; }
    public Instant getPublishedAt() { return publishedAt; }
    public UUID getPublishedBy() { return publishedBy; }
    public Instant getUpdatedAt() { return updatedAt; }
    public UUID getUpdatedBy() { return updatedBy; }

    public void saveDraft(String draft, UUID by) {
        this.draft = draft;
        this.draftVersion++;
        this.updatedAt = Instant.now();
        this.updatedBy = by;
    }

    public void setShowToSignedIn(boolean show, UUID by) {
        this.showToSignedIn = show;
        this.updatedAt = Instant.now();
        this.updatedBy = by;
    }

    public void publish(String content, boolean showToSignedIn, UUID by) {
        this.published = content;
        this.publishedVersion = this.draftVersion;
        this.showToSignedIn = showToSignedIn;
        this.publishedAt = Instant.now();
        this.publishedBy = by;
        this.updatedAt = this.publishedAt;
        this.updatedBy = by;
    }
}
