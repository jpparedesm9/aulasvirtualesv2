package cloud.aulasvirtuales.lms.access.internal.domain;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.TenantId;

@Entity
@Table(name = "role_assignment")
public class RoleAssignment {
    @Id private UUID id;
    @TenantId @Column(name = "tenant_id", nullable = false) private UUID tenantId;
    @Column(name = "user_id", nullable = false) private UUID userId;
    @ManyToOne(fetch = FetchType.LAZY, optional = false) @JoinColumn(name = "role_id") private Role role;
    @ManyToOne(fetch = FetchType.LAZY, optional = false) @JoinColumn(name = "node_id") private ScopeNode node;
    @Column(name = "source_type", nullable = false) private String sourceType;
    @Column(name = "source_id", nullable = false) private String sourceId;
    @Column(name = "created_at", nullable = false, updatable = false) private Instant createdAt = Instant.now();

    protected RoleAssignment() { }

    public RoleAssignment(UUID userId, Role role, ScopeNode node, String sourceType, String sourceId) {
        this.id = UUID.randomUUID();
        this.userId = userId;
        this.role = role;
        this.node = node;
        this.sourceType = sourceType;
        this.sourceId = sourceId;
    }

    public UUID getUserId() { return userId; }
    public Role getRole() { return role; }
    public ScopeNode getNode() { return node; }
    public String getSourceType() { return sourceType; }
    public String getSourceId() { return sourceId; }
}
