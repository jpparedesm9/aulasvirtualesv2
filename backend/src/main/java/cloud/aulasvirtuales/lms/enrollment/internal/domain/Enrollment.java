package cloud.aulasvirtuales.lms.enrollment.internal.domain;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.TenantId;

/**
 * Matrícula de un usuario en un curso a través de un método (≈ {@code user_enrolments}). {@code effective} indica que sus
 * roles de curso están concedidos ({@code role_assignment} con origen {@code enrol}/<id>): lo mantiene el servicio.
 */
@Entity
@Table(name = "enrollment")
public class Enrollment {
    public enum Status { ACTIVE, SUSPENDED }

    @Id private UUID id;
    @TenantId @Column(name = "tenant_id", nullable = false) private UUID tenantId;
    @Column(name = "method_id", nullable = false) private UUID methodId;
    @Column(name = "course_id", nullable = false) private UUID courseId;
    @Column(name = "user_id", nullable = false) private UUID userId;
    @Column(name = "role_code", nullable = false) private String roleCode;
    @Enumerated(EnumType.STRING) @Column(nullable = false) private Status status = Status.ACTIVE;
    @Column(name = "starts_at") private Instant startsAt;
    @Column(name = "ends_at") private Instant endsAt;
    @Column(nullable = false) private boolean effective;
    @Column(name = "created_by") private UUID createdBy;
    @Column(name = "created_at", nullable = false, updatable = false) private Instant createdAt = Instant.now();
    @Column(name = "updated_at", nullable = false) private Instant updatedAt = Instant.now();

    protected Enrollment() { }

    public Enrollment(UUID methodId, UUID courseId, UUID userId, String roleCode, UUID createdBy) {
        this.id = UUID.randomUUID();
        this.methodId = methodId;
        this.courseId = courseId;
        this.userId = userId;
        this.roleCode = roleCode;
        this.createdBy = createdBy;
    }

    public UUID getId() { return id; }
    public UUID getMethodId() { return methodId; }
    public UUID getCourseId() { return courseId; }
    public UUID getUserId() { return userId; }
    public String getRoleCode() { return roleCode; }
    public Status getStatus() { return status; }
    public Instant getStartsAt() { return startsAt; }
    public Instant getEndsAt() { return endsAt; }
    public boolean isEffective() { return effective; }
    public Instant getCreatedAt() { return createdAt; }

    public void setRoleCode(String roleCode) { this.roleCode = roleCode; touch(); }
    public void setStatus(Status status) { this.status = status; touch(); }
    public void setWindow(Instant startsAt, Instant endsAt) { this.startsAt = startsAt; this.endsAt = endsAt; touch(); }
    public void setEffective(boolean effective) { this.effective = effective; }
    private void touch() { this.updatedAt = Instant.now(); }
}
