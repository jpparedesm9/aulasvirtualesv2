package cloud.aulasvirtuales.lms.enrollment.internal.domain;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.TenantId;

/** Método de matrícula de un curso (≈ {@code enrol} de Moodle): manual, autoservicio con clave opcional, sincronizado con una cohorte o con la membresía de la institución. */
@Entity
@Table(name = "enrol_method")
public class EnrolMethod {
    public enum Type { MANUAL, SELF, COHORT, MEMBERSHIP }
    public enum Status { ENABLED, DISABLED }
    public enum Action { SUSPEND, UNENROL }

    @Id private UUID id;
    @TenantId @Column(name = "tenant_id", nullable = false) private UUID tenantId;
    @Column(name = "course_id", nullable = false) private UUID courseId;
    @Enumerated(EnumType.STRING) @Column(nullable = false) private Type type;
    @Column(nullable = false) private String name = "";
    @Enumerated(EnumType.STRING) @Column(nullable = false) private Status status = Status.ENABLED;
    @Column(name = "role_code", nullable = false) private String roleCode;
    @Column(name = "period_seconds") private Long periodSeconds;
    @Column(name = "available_from") private Instant availableFrom;
    @Column(name = "available_to") private Instant availableTo;
    @Column(name = "key_hash") private String keyHash;
    @Column(name = "max_enrolled") private Integer maxEnrolled;
    @Column(name = "cohort_id") private UUID cohortId;
    @Enumerated(EnumType.STRING) @Column(name = "expiry_action", nullable = false) private Action expiryAction = Action.SUSPEND;
    @Enumerated(EnumType.STRING) @Column(name = "removed_action", nullable = false) private Action removedAction = Action.UNENROL;
    /** Paralelo de destino (solo SELF y COHORT): quienes entran por este método quedan en él. Si el paralelo se borra, queda nulo. */
    @Column(name = "group_id") private UUID groupId;
    @Column(name = "sort_order", nullable = false) private int sortOrder;
    @Column(name = "created_at", nullable = false, updatable = false) private Instant createdAt = Instant.now();
    @Column(name = "updated_at", nullable = false) private Instant updatedAt = Instant.now();

    protected EnrolMethod() { }

    public EnrolMethod(UUID courseId, Type type, String roleCode) {
        this.id = UUID.randomUUID();
        this.courseId = courseId;
        this.type = type;
        this.roleCode = roleCode;
    }

    public UUID getId() { return id; }
    public UUID getCourseId() { return courseId; }
    public Type getType() { return type; }
    public String getName() { return name; }
    public Status getStatus() { return status; }
    public String getRoleCode() { return roleCode; }
    public Long getPeriodSeconds() { return periodSeconds; }
    public Instant getAvailableFrom() { return availableFrom; }
    public Instant getAvailableTo() { return availableTo; }
    public String getKeyHash() { return keyHash; }
    public Integer getMaxEnrolled() { return maxEnrolled; }
    public UUID getCohortId() { return cohortId; }
    public Action getExpiryAction() { return expiryAction; }
    public Action getRemovedAction() { return removedAction; }
    public UUID getGroupId() { return groupId; }
    public int getSortOrder() { return sortOrder; }
    public boolean isEnabled() { return status == Status.ENABLED; }

    public void setName(String name) { this.name = name; touch(); }
    public void setStatus(Status status) { this.status = status; touch(); }
    public void setRoleCode(String roleCode) { this.roleCode = roleCode; touch(); }
    public void setPeriodSeconds(Long periodSeconds) { this.periodSeconds = periodSeconds; touch(); }
    public void setWindow(Instant from, Instant to) { this.availableFrom = from; this.availableTo = to; touch(); }
    public void setKeyHash(String keyHash) { this.keyHash = keyHash; touch(); }
    public void setMaxEnrolled(Integer maxEnrolled) { this.maxEnrolled = maxEnrolled; touch(); }
    public void setCohortId(UUID cohortId) { this.cohortId = cohortId; touch(); }
    public void setExpiryAction(Action a) { this.expiryAction = a; touch(); }
    public void setRemovedAction(Action a) { this.removedAction = a; touch(); }
    public void setGroupId(UUID groupId) { this.groupId = groupId; touch(); }
    public void setSortOrder(int sortOrder) { this.sortOrder = sortOrder; touch(); }
    private void touch() { this.updatedAt = Instant.now(); }
}
