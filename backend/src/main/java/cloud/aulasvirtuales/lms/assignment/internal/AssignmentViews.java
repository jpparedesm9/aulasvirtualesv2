package cloud.aulasvirtuales.lms.assignment.internal;

import cloud.aulasvirtuales.lms.assignment.internal.AssignmentRules.Window;
import cloud.aulasvirtuales.lms.enrollment.CourseGroups;
import cloud.aulasvirtuales.lms.storage.AssetView;
import cloud.aulasvirtuales.lms.storage.Assets;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** Vistas de salida de la tarea y de la entrega, con la ventana evaluada con el reloj de las tareas ({@link AssignmentClock}). */
@Component
public class AssignmentViews {

    /** Archivo de una entrega. */
    public record FileView(UUID assetId, String filename, String contentType, long sizeBytes) { }

    /** Entrega de un estudiante con su calificación (nula mientras no se califica). */
    public record SubmissionView(UUID id, UUID userId, String text, String linkUrl, List<FileView> files, Instant submittedAt,
                                 Instant updatedAt, boolean late, BigDecimal points, String feedback, Instant gradedAt) { }

    /**
     * La tarea tal como la ve quien pregunta. {@code window}: NOT_OPEN, OPEN, LATE o CLOSED. {@code submission}: la entrega de quien
     * pregunta (nula si no entregó o si puede calificar). {@code canEdit}: configura la tarea; {@code canGrade}: califica. {@code readOnly}: el periodo del curso está cerrado (no se entrega, califica ni configura; no rebaja
     * {@code canEdit} ni {@code canGrade}). {@code pendingToGrade}: solo para quien califica; cuenta únicamente a los
     * estudiantes matriculados que quien califica puede ver, igual que el listado «Por calificar».
     */
    public record AssignmentView(UUID itemId, UUID sectionId, String title, String instructions, boolean acceptFiles,
                                 boolean acceptText, boolean acceptLink, int maxFiles, long maxFileBytes, Integer maxWords,
                                 Instant openAt, Instant dueAt, Instant cutoffAt, BigDecimal maxPoints, String window,
                                 boolean canEdit, boolean canGrade, SubmissionView submission, Integer pendingToGrade,
                                 boolean readOnly) { }

    /** Fila del panel de entregas. {@code status}: NOT_SUBMITTED, SUBMITTED, LATE o GRADED. */
    public record SubmissionRow(UUID userId, String displayName, String status, Instant submittedAt, BigDecimal points) { }

    /** Página del panel de entregas; {@code nextCursor} nulo en la última. */
    public record SubmissionPage(List<SubmissionRow> items, String nextCursor) { }

    /** Archivo de una entrega con su URL de descarga prefirmada (de corta vigencia). */
    public record FileDownload(UUID assetId, String filename, long sizeBytes, String url) { }

    /** Entrega vista por quien califica: la entrega, el nombre de la persona y sus archivos descargables. */
    public record SubmissionDetail(SubmissionView submission, String displayName, List<FileDownload> files) { }

    private final AssignmentClock clock;
    private final SubmissionStore submissions;
    private final Assets assets;
    private final CourseGroups groups;

    AssignmentViews(AssignmentClock clock, SubmissionStore submissions, Assets assets, CourseGroups groups) {
        this.groups = groups;
        this.clock = clock;
        this.submissions = submissions;
        this.assets = assets;
    }

    AssignmentView of(AssignmentAccess.Ctx ctx, AssignmentStore.Config c) {
        Window window = AssignmentRules.window(clock.now(), c.openAt(), c.dueAt(), c.cutoffAt());
        SubmissionView mine = null;
        Integer pending = null;
        if (ctx.canGrade()) {
            pending = submissions.countPending(c.itemId(), groups.visibleStudentIds(ctx.userId(), c.courseId(), null));
        } else {
            mine = submissions.find(c.itemId(), ctx.userId()).map(this::of).orElse(null);
        }
        return new AssignmentView(c.itemId(), ctx.item().sectionId(), ctx.item().title(), c.instructions(), c.acceptFiles(),
                c.acceptText(), c.acceptLink(), c.maxFiles(), c.maxFileBytes(), c.maxWords(), c.openAt(), c.dueAt(), c.cutoffAt(),
                c.maxPoints(), window.name(), ctx.canEdit(), ctx.canGrade(), mine, pending, ctx.course().readOnly());
    }

    SubmissionView of(SubmissionStore.Row r) {
        List<UUID> ids = submissions.fileIds(r.id());
        Map<UUID, AssetView> found = assets.findAll(ids);
        List<FileView> files = ids.stream().map(found::get).filter(a -> a != null)
                .map(a -> new FileView(a.id(), a.originalFilename(), a.contentType(), a.sizeBytes())).toList();
        return new SubmissionView(r.id(), r.userId(), r.text(), r.linkUrl(), files, r.submittedAt(), r.updatedAt(), r.late(), r.points(),
                r.feedback(), r.gradedAt());
    }
}
