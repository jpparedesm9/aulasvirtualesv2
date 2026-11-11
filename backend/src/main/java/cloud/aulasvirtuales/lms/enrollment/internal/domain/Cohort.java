package cloud.aulasvirtuales.lms.enrollment.internal.domain;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.TenantId;

/** Grupo de usuarios de toda la institución (curso académico, programa...), fuente de matrículas sincronizadas. */
@Entity
@Table(name = "cohort")
public class Cohort {
    @Id private UUID id;
    @TenantId @Column(name = "tenant_id", nullable = false) private UUID tenantId;
    @Column(nullable = false) private String name;
    @Column(name = "id_number") private String idNumber;
    @Column(nullable = false) private String description = "";
    @Column(name = "period_id") private UUID periodId;
    @Column(name = "created_at", nullable = false, updatable = false) private Instant createdAt = Instant.now();

    protected Cohort() { }

    public Cohort(String name, String idNumber, String description) {
        this.id = UUID.randomUUID();
        this.name = name;
        this.idNumber = idNumber;
        this.description = description == null ? "" : description;
    }

    public UUID getId() { return id; }
    public String getName() { return name; }
    public String getIdNumber() { return idNumber; }
    public String getDescription() { return description; }
    public UUID getPeriodId() { return periodId; }
    public void setPeriodId(UUID periodId) { this.periodId = periodId; }
    public void setName(String name) { this.name = name; }
    public void setIdNumber(String idNumber) { this.idNumber = idNumber; }
    public void setDescription(String description) { this.description = description; }
}
