package cloud.aulasvirtuales.lms.enrollment.internal.domain;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.TenantId;

/** Pertenencia de una persona a un paralelo: puesta a mano (MANUAL) o por un método de matrícula (ENROL, que cae con él). */
@Entity
@Table(name = "course_group_member")
public class CourseGroupMember {
    public enum Source { MANUAL, ENROL }

    @Id private UUID id;
    @TenantId @Column(name = "tenant_id", nullable = false) private UUID tenantId;
    @Column(name = "group_id", nullable = false) private UUID groupId;
    @Column(name = "course_id", nullable = false) private UUID courseId;
    @Column(name = "user_id", nullable = false) private UUID userId;
    @Enumerated(EnumType.STRING) @Column(name = "source_type", nullable = false) private Source sourceType;
    @Column(name = "source_id") private UUID sourceId;
    @Column(name = "added_at", nullable = false, updatable = false) private Instant addedAt = Instant.now();

    protected CourseGroupMember() { }

    /** {@code sourceId} es el método de matrícula si {@code sourceType} es ENROL, y nulo si es MANUAL. */
    public CourseGroupMember(UUID groupId, UUID courseId, UUID userId, Source sourceType, UUID sourceId) {
        this.id = UUID.randomUUID();
        this.groupId = groupId;
        this.courseId = courseId;
        this.userId = userId;
        this.sourceType = sourceType;
        this.sourceId = sourceId;
    }

    public UUID getId() { return id; }
    public UUID getGroupId() { return groupId; }
    public UUID getCourseId() { return courseId; }
    public UUID getUserId() { return userId; }
    public Source getSourceType() { return sourceType; }
    public UUID getSourceId() { return sourceId; }
    public Instant getAddedAt() { return addedAt; }
}
