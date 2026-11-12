package cloud.aulasvirtuales.lms.catalog.internal.domain;

import jakarta.persistence.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.TenantId;

@Entity
@Table(name = "course")
public class Course {
    @Id private UUID id;
    @TenantId @Column(name = "tenant_id", nullable = false) private UUID tenantId;
    @Column(name = "category_id") private UUID categoryId;
    @Column(name = "node_id", nullable = false) private long nodeId;
    @Column(name = "short_name", nullable = false) private String shortName;
    @Column(name = "full_name", nullable = false) private String fullName;
    @Column(name = "id_number") private String idNumber;
    @Column(nullable = false) private String summary = "";
    @Column(nullable = false) private boolean visible = true;
    @Column(name = "start_at") private Instant startAt;
    @Column(name = "end_at") private Instant endAt;
    @Column(name = "period_id") private UUID periodId;
    @Column(name = "group_mode", nullable = false) private String groupMode = "NONE";
    @Column(precision = 6, scale = 1) private BigDecimal hours;
    @Column(name = "created_at", nullable = false, updatable = false) private Instant createdAt = Instant.now();
    @Column(name = "updated_at", nullable = false) private Instant updatedAt = Instant.now();

    protected Course() { }

    public Course(UUID id, UUID categoryId, long nodeId, String shortName, String fullName) {
        this.id = id;
        this.categoryId = categoryId;
        this.nodeId = nodeId;
        this.shortName = shortName;
        this.fullName = fullName;
    }

    public UUID getId() { return id; }
    public UUID getCategoryId() { return categoryId; }
    public long getNodeId() { return nodeId; }
    public String getShortName() { return shortName; }
    public String getFullName() { return fullName; }
    public String getIdNumber() { return idNumber; }
    public String getSummary() { return summary; }
    public boolean isVisible() { return visible; }
    public Instant getStartAt() { return startAt; }
    public Instant getEndAt() { return endAt; }
    public UUID getPeriodId() { return periodId; }
    public String getGroupMode() { return groupMode; }
    public BigDecimal getHours() { return hours; }

    public void setCategoryId(UUID categoryId) { this.categoryId = categoryId; touch(); }
    public void setPeriodId(UUID periodId) { this.periodId = periodId; touch(); }
    public void setShortName(String shortName) { this.shortName = shortName; touch(); }
    public void setFullName(String fullName) { this.fullName = fullName; touch(); }
    public void setIdNumber(String idNumber) { this.idNumber = idNumber; touch(); }
    public void setSummary(String summary) { this.summary = summary; touch(); }
    public void setVisible(boolean visible) { this.visible = visible; touch(); }
    public void setDates(Instant startAt, Instant endAt) { this.startAt = startAt; this.endAt = endAt; touch(); }
    public void setGroupMode(String groupMode) { this.groupMode = groupMode; touch(); }
    public void setHours(BigDecimal hours) { this.hours = hours; touch(); }
    private void touch() { this.updatedAt = Instant.now(); }
}
