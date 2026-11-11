package cloud.aulasvirtuales.lms.catalog.internal.domain;

import jakarta.persistence.*;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;
import org.hibernate.annotations.TenantId;

@Entity
@Table(name = "academic_period")
public class AcademicPeriod {
    public enum Status { PLANNED, ACTIVE, CLOSED }

    @Id private UUID id;
    @TenantId @Column(name = "tenant_id", nullable = false) private UUID tenantId;
    @Column(nullable = false) private String name;
    private String code;
    @Column(name = "starts_on") private LocalDate startsOn;
    @Column(name = "ends_on") private LocalDate endsOn;
    @Enumerated(EnumType.STRING) @Column(nullable = false) private Status status = Status.PLANNED;
    @Column(name = "created_at", nullable = false, updatable = false) private Instant createdAt = Instant.now();

    protected AcademicPeriod() { }

    public AcademicPeriod(UUID id, String name) {
        this.id = id;
        this.name = name;
    }

    public UUID getId() { return id; }
    public String getName() { return name; }
    public String getCode() { return code; }
    public LocalDate getStartsOn() { return startsOn; }
    public LocalDate getEndsOn() { return endsOn; }
    public Status getStatus() { return status; }

    public void setName(String name) { this.name = name; }
    public void setCode(String code) { this.code = code; }
    public void setDates(LocalDate startsOn, LocalDate endsOn) { this.startsOn = startsOn; this.endsOn = endsOn; }
    public void setStatus(Status status) { this.status = status; }
}
