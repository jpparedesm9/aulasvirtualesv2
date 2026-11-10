package cloud.aulasvirtuales.lms.enrollment.internal.domain;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.TenantId;

/** Paralelo de un curso: un grupo de sus estudiantes (y docentes) que el curso puede mostrar o mantener separado. */
@Entity
@Table(name = "course_group")
public class CourseGroup {
    @Id private UUID id;
    @TenantId @Column(name = "tenant_id", nullable = false) private UUID tenantId;
    @Column(name = "course_id", nullable = false, updatable = false) private UUID courseId;
    @Column(nullable = false) private String name;
    @Column(name = "id_number") private String idNumber;
    @Column(nullable = false) private String description = "";
    @Column(name = "sort_order", nullable = false) private int sortOrder;
    @Column(name = "created_at", nullable = false, updatable = false) private Instant createdAt = Instant.now();

    protected CourseGroup() { }

    public CourseGroup(UUID courseId, String name, String idNumber, String description) {
        this.id = UUID.randomUUID();
        this.courseId = courseId;
        this.name = name;
        this.idNumber = idNumber;
        this.description = description == null ? "" : description;
    }

    public UUID getId() { return id; }
    public UUID getCourseId() { return courseId; }
    public String getName() { return name; }
    public String getIdNumber() { return idNumber; }
    public String getDescription() { return description; }
    public int getSortOrder() { return sortOrder; }
    public void setName(String name) { this.name = name; }
    public void setIdNumber(String idNumber) { this.idNumber = idNumber; }
    public void setDescription(String description) { this.description = description; }
}
