package cloud.aulasvirtuales.lms.catalog.internal.domain;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.TenantId;

@Entity
@Table(name = "course_category")
public class CourseCategory {
    @Id private UUID id;
    @TenantId @Column(name = "tenant_id", nullable = false) private UUID tenantId;
    @Column(name = "parent_id") private UUID parentId;
    @Column(name = "node_id", nullable = false) private long nodeId;
    @Column(nullable = false) private String name;
    @Column(name = "id_number") private String idNumber;
    @Column(nullable = false) private String description = "";
    @Column(nullable = false) private boolean visible = true;
    @Column(name = "sort_order", nullable = false) private int sortOrder;
    @Column(name = "created_at", nullable = false, updatable = false) private Instant createdAt = Instant.now();
    @Column(name = "updated_at", nullable = false) private Instant updatedAt = Instant.now();

    protected CourseCategory() { }

    public CourseCategory(UUID id, UUID parentId, long nodeId, String name) {
        this.id = id;
        this.parentId = parentId;
        this.nodeId = nodeId;
        this.name = name;
    }

    public UUID getId() { return id; }
    public UUID getParentId() { return parentId; }
    public long getNodeId() { return nodeId; }
    public String getName() { return name; }
    public String getIdNumber() { return idNumber; }
    public String getDescription() { return description; }
    public boolean isVisible() { return visible; }
    public int getSortOrder() { return sortOrder; }

    public void setParentId(UUID parentId) { this.parentId = parentId; touch(); }
    public void setName(String name) { this.name = name; touch(); }
    public void setIdNumber(String idNumber) { this.idNumber = idNumber; touch(); }
    public void setDescription(String description) { this.description = description; touch(); }
    public void setVisible(boolean visible) { this.visible = visible; touch(); }
    public void setSortOrder(int sortOrder) { this.sortOrder = sortOrder; touch(); }
    private void touch() { this.updatedAt = Instant.now(); }
}
