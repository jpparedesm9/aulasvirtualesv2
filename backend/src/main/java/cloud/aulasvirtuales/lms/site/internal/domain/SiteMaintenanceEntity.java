package cloud.aulasvirtuales.lms.site.internal.domain;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.annotations.TenantId;
import org.hibernate.type.SqlTypes;

/** Estado de mantenimiento de la institución (el id es el tenant_id). */
@Entity
@Table(name = "site_maintenance")
public class SiteMaintenanceEntity {
    @Id @Column(name = "tenant_id") private UUID id;
    @TenantId @Column(name = "tenant_id", nullable = false, insertable = false, updatable = false) private UUID tenantId;
    @Column(nullable = false) private boolean enabled;
    @JdbcTypeCode(SqlTypes.JSON) @Column(columnDefinition = "jsonb") private String title;
    @JdbcTypeCode(SqlTypes.JSON) @Column(columnDefinition = "jsonb") private String message;
    @Column(name = "starts_at") private Instant startsAt;
    @Column(name = "ends_at") private Instant endsAt;
    @Column(name = "show_ends_at", nullable = false) private boolean showEndsAt;
    @Column(name = "platform_hold", nullable = false) private boolean platformHold;
    @Column(name = "platform_hold_message") private String platformHoldMessage;
    @Column(name = "updated_at", nullable = false) private Instant updatedAt = Instant.now();
    @Column(name = "updated_by") private UUID updatedBy;

    protected SiteMaintenanceEntity() { }

    public SiteMaintenanceEntity(UUID tenantId) { this.id = tenantId; }

    public UUID getId() { return id; }
    public boolean isEnabled() { return enabled; }
    public String getTitle() { return title; }
    public String getMessage() { return message; }
    public Instant getStartsAt() { return startsAt; }
    public Instant getEndsAt() { return endsAt; }
    public boolean isShowEndsAt() { return showEndsAt; }
    public boolean isPlatformHold() { return platformHold; }
    public String getPlatformHoldMessage() { return platformHoldMessage; }
    public Instant getUpdatedAt() { return updatedAt; }
    public UUID getUpdatedBy() { return updatedBy; }

    public void update(boolean enabled, String title, String message, Instant startsAt, Instant endsAt, boolean showEndsAt, UUID by) {
        this.enabled = enabled;
        this.title = title;
        this.message = message;
        this.startsAt = startsAt;
        this.endsAt = endsAt;
        this.showEndsAt = showEndsAt;
        this.updatedAt = Instant.now();
        this.updatedBy = by;
    }

    public void setPlatformHold(boolean hold, String holdMessage, UUID by) {
        this.platformHold = hold;
        this.platformHoldMessage = hold ? holdMessage : null;
        this.updatedAt = Instant.now();
        this.updatedBy = by;
    }
}
