package cloud.aulasvirtuales.lms.access.internal.domain;

import jakarta.persistence.*;
import java.util.UUID;
import org.hibernate.annotations.TenantId;

@Entity
@Table(name = "role_capability")
public class RoleCapability {
    @Id private UUID id;
    @TenantId @Column(name = "tenant_id", nullable = false) private UUID tenantId;
    @ManyToOne(fetch = FetchType.LAZY, optional = false) @JoinColumn(name = "role_id") private Role role;
    @Column(name = "capability_code", nullable = false) private String capabilityCode;
    @ManyToOne(fetch = FetchType.LAZY, optional = false) @JoinColumn(name = "node_id") private ScopeNode node;
    @Column(nullable = false) private short permission;

    protected RoleCapability() { }

    public RoleCapability(Role role, String capabilityCode, ScopeNode node, Permission permission) {
        this.id = UUID.randomUUID();
        this.role = role;
        this.capabilityCode = capabilityCode;
        this.node = node;
        this.permission = permission.value;
    }

    public Role getRole() { return role; }
    public String getCapabilityCode() { return capabilityCode; }
    public ScopeNode getNode() { return node; }
    public Permission getPermission() { return Permission.of(permission); }
}
