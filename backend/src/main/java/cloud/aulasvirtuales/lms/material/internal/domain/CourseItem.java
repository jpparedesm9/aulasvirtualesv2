package cloud.aulasvirtuales.lms.material.internal.domain;

import cloud.aulasvirtuales.lms.material.ItemBlock;
import cloud.aulasvirtuales.lms.material.ItemKind;
import cloud.aulasvirtuales.lms.material.PublicationStatus;
import cloud.aulasvirtuales.lms.material.internal.Publication;
import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.annotations.DynamicUpdate;
import org.hibernate.annotations.TenantId;
import org.hibernate.type.SqlTypes;

/** Ítem de sección con columnas tipadas por caso (CHECK course_item_kind_ck) y su apartado dentro de la unidad ({@link ItemBlock}). Las columnas de PAGE se rellenan desde la fase 3. */
@Entity
@DynamicUpdate
@Table(name = "course_item")
public class CourseItem {
    @Id private UUID id;
    @TenantId @Column(name = "tenant_id", nullable = false) private UUID tenantId;
    @Column(name = "course_id", nullable = false) private UUID courseId;
    @Column(name = "section_id", nullable = false) private UUID sectionId;
    @Enumerated(EnumType.STRING) @Column(nullable = false) private ItemKind kind;
    @Enumerated(EnumType.STRING) @Column(nullable = false) private ItemBlock block = ItemBlock.RESOURCES;
    @Column(nullable = false) private String title;
    @Column(nullable = false) private int position;
    @Enumerated(EnumType.STRING) @Column(nullable = false) private PublicationStatus status = PublicationStatus.DRAFT;
    @Column(name = "publish_at") private Instant publishAt;
    @Column(name = "publish_when_ready", nullable = false) private boolean publishWhenReady;
    @Column(name = "required_for_certificate", nullable = false) private boolean requiredForCertificate = true;
    @Column(name = "page_html") private String pageHtml;
    @JdbcTypeCode(SqlTypes.JSON) @Column(name = "page_doc", columnDefinition = "jsonb") private String pageDoc;
    @Column(name = "asset_id") private UUID assetId;
    @Column(name = "link_url") private String linkUrl;
    @Column(name = "video_id") private UUID videoId;
    @Column(name = "created_by") private UUID createdBy;
    @Column(name = "created_at", nullable = false, updatable = false) private Instant createdAt = Instant.now();
    @Column(name = "updated_at", nullable = false) private Instant updatedAt = Instant.now();

    protected CourseItem() { }

    /** {@code block} nulo ⇒ {@link ItemBlock#defaultFor(ItemKind)}. */
    private CourseItem(UUID id, UUID courseId, UUID sectionId, ItemKind kind, String title, int position, UUID createdBy, ItemBlock block) {
        this.id = id;
        this.courseId = courseId;
        this.sectionId = sectionId;
        this.kind = kind;
        this.block = block == null ? ItemBlock.defaultFor(kind) : block;
        this.title = title;
        this.position = position;
        this.createdBy = createdBy;
    }

    public static CourseItem file(UUID id, UUID courseId, UUID sectionId, String title, int position, UUID assetId, UUID createdBy,
                                  ItemBlock block) {
        CourseItem i = new CourseItem(id, courseId, sectionId, ItemKind.FILE, title, position, createdBy, block);
        i.assetId = assetId;
        return i;
    }

    public static CourseItem link(UUID id, UUID courseId, UUID sectionId, String title, int position, String url, UUID createdBy,
                                  ItemBlock block) {
        CourseItem i = new CourseItem(id, courseId, sectionId, ItemKind.LINK, title, position, createdBy, block);
        i.linkUrl = url;
        return i;
    }

    public static CourseItem video(UUID id, UUID courseId, UUID sectionId, String title, int position, UUID videoId, UUID createdBy,
                                   ItemBlock block) {
        CourseItem i = new CourseItem(id, courseId, sectionId, ItemKind.VIDEO, title, position, createdBy, block);
        i.videoId = videoId;
        return i;
    }

    /** Actividad (FORUM, ASSIGNMENT, QUIZ, SCORM): sin página, archivo, enlace ni vídeo; su contenido vive en otro módulo. */
    public static CourseItem activity(UUID id, UUID courseId, UUID sectionId, ItemKind kind, String title, int position, UUID createdBy,
                                      ItemBlock block) {
        if (!kind.isActivity()) throw new IllegalArgumentException("not an activity kind: " + kind);
        return new CourseItem(id, courseId, sectionId, kind, title, position, createdBy, block);
    }

    public UUID getId() { return id; }
    public UUID getCourseId() { return courseId; }
    public UUID getSectionId() { return sectionId; }
    public ItemKind getKind() { return kind; }
    public ItemBlock getBlock() { return block; }
    public String getTitle() { return title; }
    public int getPosition() { return position; }
    public PublicationStatus getStatus() { return status; }
    public Instant getPublishAt() { return publishAt; }
    public boolean isPublishWhenReady() { return publishWhenReady; }
    public boolean isRequiredForCertificate() { return requiredForCertificate; }
    public String getPageHtml() { return pageHtml; }
    public String getPageDoc() { return pageDoc; }
    public UUID getAssetId() { return assetId; }
    public String getLinkUrl() { return linkUrl; }
    public UUID getVideoId() { return videoId; }

    public void setTitle(String title) { this.title = title; touch(); }
    public void setLinkUrl(String url) { this.linkUrl = url; touch(); }
    public void setPosition(int position) { this.position = position; }
    public void setBlock(ItemBlock block) { this.block = block; touch(); }
    public void setPublishWhenReady(boolean value) { this.publishWhenReady = value; touch(); }
    public void setRequiredForCertificate(boolean value) { this.requiredForCertificate = value; touch(); }
    public void moveTo(UUID sectionId) { this.sectionId = sectionId; touch(); }
    public void publish(Instant at) { status = PublicationStatus.PUBLISHED; publishAt = at; touch(); }
    public void schedule(Instant at) { status = PublicationStatus.SCHEDULED; publishAt = at; touch(); }
    public void unpublish() { status = PublicationStatus.DRAFT; publishAt = null; touch(); }
    public boolean liveAt(Instant now) { return Publication.live(status, publishAt, now); }
    private void touch() { updatedAt = Instant.now(); }
}
