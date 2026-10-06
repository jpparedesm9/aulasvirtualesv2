package cloud.aulasvirtuales.lms.access.internal.domain;

import jakarta.persistence.*;
import java.util.UUID;
import org.hibernate.annotations.TenantId;

@Entity
@Table(name = "role")
public class Role {
    public static final String ARCHETYPE_MANAGER = "MANAGER";
    public static final String ARCHETYPE_AUTHENTICATED = "AUTHENTICATED";

    @Id private UUID id;
    @TenantId @Column(name = "tenant_id", nullable = false) private UUID tenantId;
    @Column(nullable = false) private String code;
    @Column(nullable = false) private String name;
    private String archetype;
    @Column(name = "sort_order", nullable = false) private int sortOrder;

    protected Role() { }

    public Role(String code, String name, String archetype, int sortOrder) {
        this.id = UUID.randomUUID();
        this.code = code;
        this.name = name;
        this.archetype = archetype;
        this.sortOrder = sortOrder;
    }

    public UUID getId() { return id; }
    public String getCode() { return code; }
    public String getName() { return name; }
    public String getArchetype() { return archetype; }
    public int getSortOrder() { return sortOrder; }
}
