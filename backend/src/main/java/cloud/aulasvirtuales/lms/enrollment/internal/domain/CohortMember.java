package cloud.aulasvirtuales.lms.enrollment.internal.domain;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.TenantId;

@Entity
@Table(name = "cohort_member")
public class CohortMember {
    @Id private UUID id;
    @TenantId @Column(name = "tenant_id", nullable = false) private UUID tenantId;
    @Column(name = "cohort_id", nullable = false) private UUID cohortId;
    @Column(name = "user_id", nullable = false) private UUID userId;
    @Column(name = "added_at", nullable = false, updatable = false) private Instant addedAt = Instant.now();

    protected CohortMember() { }

    public CohortMember(UUID cohortId, UUID userId) {
        this.id = UUID.randomUUID();
        this.cohortId = cohortId;
        this.userId = userId;
    }

    public UUID getCohortId() { return cohortId; }
    public UUID getUserId() { return userId; }
    public Instant getAddedAt() { return addedAt; }
}
