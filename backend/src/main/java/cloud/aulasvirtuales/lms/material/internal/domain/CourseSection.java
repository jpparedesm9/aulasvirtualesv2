package cloud.aulasvirtuales.lms.material.internal.domain;

import cloud.aulasvirtuales.lms.material.PublicationStatus;
import cloud.aulasvirtuales.lms.material.internal.Publication;
import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.DynamicUpdate;
import org.hibernate.annotations.TenantId;

@Entity
@DynamicUpdate
@Table(name = "course_section")
public class CourseSection {
    @Id private UUID id;
    @TenantId @Column(name = "tenant_id", nullable = false) private UUID tenantId;
    @Column(name = "course_id", nullable = false) private UUID courseId;
    @Column(nullable = false) private String title;
    @Column(nullable = false) private String summary = "";
    @Column(nullable = false) private int position;
    @Enumerated(EnumType.STRING) @Column(nullable = false) private PublicationStatus status = PublicationStatus.DRAFT;
    @Column(name = "publish_at") private Instant publishAt;
    @Column(name = "created_at", nullable = false, updatable = false) private Instant createdAt = Instant.now();
    @Column(name = "updated_at", nullable = false) private Instant updatedAt = Instant.now();

    protected CourseSection() { }

    public CourseSection(UUID id, UUID courseId, String title, String summary, int position) {
        this.id = id;
        this.courseId = courseId;
        this.title = title;
        this.summary = summary == null ? "" : summary;
        this.position = position;
    }

    public UUID getId() { return id; }
    public UUID getCourseId() { return courseId; }
    public String getTitle() { return title; }
    public String getSummary() { return summary; }
    public int getPosition() { return position; }
    public PublicationStatus getStatus() { return status; }
    public Instant getPublishAt() { return publishAt; }

    public void setTitle(String title) { this.title = title; touch(); }
    public void setSummary(String summary) { this.summary = summary; touch(); }
    public void setPosition(int position) { this.position = position; }
    public void publish(Instant at) { status = PublicationStatus.PUBLISHED; publishAt = at; touch(); }
    public void schedule(Instant at) { status = PublicationStatus.SCHEDULED; publishAt = at; touch(); }
    public void unpublish() { status = PublicationStatus.DRAFT; publishAt = null; touch(); }
    public boolean liveAt(Instant now) { return Publication.live(status, publishAt, now); }
    private void touch() { updatedAt = Instant.now(); }
}
