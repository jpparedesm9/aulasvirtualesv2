package cloud.aulasvirtuales.lms.access.internal.domain;

import jakarta.persistence.*;
import java.util.UUID;
import org.hibernate.annotations.ColumnTransformer;
import org.hibernate.annotations.TenantId;

@Entity
@Table(name = "scope_node")
public class ScopeNode {

    public static final short LEVEL_SYSTEM = 10;

    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) private Long id;
    @TenantId @Column(name = "tenant_id", nullable = false) private UUID tenantId;
    @Column(nullable = false) private short level;
    @Column(name = "ref_id") private UUID refId;
    @ColumnTransformer(write = "?::ltree") @Column(nullable = false, columnDefinition = "ltree") private String path = "0";
    @Column(nullable = false) private long version;

    @Transient private String parentPath;

    protected ScopeNode() { }

    public static ScopeNode system(UUID tenantId) {
        ScopeNode n = new ScopeNode();
        n.level = LEVEL_SYSTEM;
        n.refId = tenantId;
        return n;
    }

    public static ScopeNode childOf(ScopeNode parent, short level, UUID refId) {
        if (parent.getId() == null || "0".equals(parent.getPath())) {
            throw new IllegalArgumentException("el nodo padre debe estar persistido (id y path calculados)");
        }
        ScopeNode n = new ScopeNode();
        n.level = level;
        n.refId = refId;
        n.parentPath = parent.getPath();
        return n;
    }

    /** Llamar tras el primer flush (cuando ya hay id). */
    @PostPersist
    void computePath() {
        this.path = parentPath == null ? String.valueOf(id) : parentPath + "." + id;
    }

    public Long getId() { return id; }
    public UUID getTenantId() { return tenantId; }
    public short getLevel() { return level; }
    public UUID getRefId() { return refId; }
    public String getPath() { return path; }
}
