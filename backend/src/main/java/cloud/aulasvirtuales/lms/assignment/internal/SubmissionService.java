package cloud.aulasvirtuales.lms.assignment.internal;

import cloud.aulasvirtuales.lms.assignment.AssignmentSubmitted;
import cloud.aulasvirtuales.lms.assignment.internal.AssignmentRules.Window;
import cloud.aulasvirtuales.lms.assignment.internal.AssignmentStore.Config;
import cloud.aulasvirtuales.lms.assignment.internal.AssignmentViews.SubmissionView;
import cloud.aulasvirtuales.lms.material.ProgressRecorder;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.storage.AssetPurpose;
import cloud.aulasvirtuales.lms.storage.AssetView;
import cloud.aulasvirtuales.lms.storage.Assets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Class: SubmissionService
 *
 * Entrega del estudiante (un intento por persona, reemplazable hasta que se califica). {@link #submit} es UNA transacción:
 * valida la ventana y el contenido, guarda texto, enlace y archivos, completa el ítem en el progreso y publica
 * {@link AssignmentSubmitted}. Un fallo en cualquier punto no deja nada (los archivos reemplazados solo se borran en esta misma
 * transacción, y su objeto de S3 después del commit).
 */
@Service
public class SubmissionService {

    /** Tope de caracteres del texto de la entrega (el CHECK de {@code assignment_submission.body_text}). */
    static final int MAX_TEXT_LENGTH = 200_000;

    private final AssignmentAccess access;
    private final AssignmentStore configs;
    private final SubmissionStore submissions;
    private final AssignmentViews views;
    private final Assets assets;
    private final ProgressRecorder progress;
    private final ApplicationEventPublisher events;
    private final AssignmentClock clock;

    SubmissionService(AssignmentAccess access, AssignmentStore configs, SubmissionStore submissions, AssignmentViews views,
                      Assets assets, ProgressRecorder progress, ApplicationEventPublisher events, AssignmentClock clock) {
        this.access = access;
        this.configs = configs;
        this.submissions = submissions;
        this.views = views;
        this.assets = assets;
        this.progress = progress;
        this.events = events;
        this.clock = clock;
    }

    /**
     * Function: submit
     *
     * Crea o reemplaza la entrega de quien llama. 404 si la tarea no es visible; 403 si edita el curso o no está matriculado; 409
     * {@code ASSIGNMENT_CLOSED} fuera de ventana; 409 {@code ASSIGNMENT_LOCKED} si ya está calificada; 422 por contenido inválido.
     */
    @Transactional
    public SubmissionView submit(UUID courseId, UUID itemId, String text, String linkUrl, List<UUID> assetIds) {
        AssignmentAccess.Ctx ctx = access.requireSubmitter(courseId, itemId);
        ctx.course().requireWritable();
        UUID userId = ctx.userId();
        // Orden de bloqueos (el mismo que el borrado del ítem): ítem (KEY SHARE) → tarea (SHARE) → (tarea, estudiante) → assets.
        // SHARE en la tarea: una edición simultánea espera a esta entrega, pero las entregas no se serializan entre personas.
        if (!configs.lockItemKeyShare(itemId)) throw notFound();
        Config c = configs.findByItemForShare(itemId).filter(x -> x.courseId().equals(courseId)).orElseThrow(SubmissionService::notFound);
        Instant now = clock.now().truncatedTo(ChronoUnit.MICROS);
        Window window = AssignmentRules.window(now, c.openAt(), c.dueAt(), c.cutoffAt());
        if (window == Window.NOT_OPEN || window == Window.CLOSED) throw new DomainException(ErrorCode.ASSIGNMENT_CLOSED);

        submissions.lockSubmitter(itemId, userId);
        Optional<SubmissionStore.Row> current = submissions.findForUpdate(itemId, userId);
        if (current.isPresent() && current.get().gradedAt() != null) throw new DomainException(ErrorCode.ASSIGNMENT_LOCKED);

        String cleanText = cleanText(c, text);
        String cleanLink = cleanLink(c, linkUrl);
        List<UUID> files = assetIds == null ? List.of() : assetIds;
        validateFiles(c, files, userId, current.map(SubmissionStore.Row::id).orElse(null));
        if (cleanText == null && cleanLink == null && files.isEmpty()) throw new DomainException(ErrorCode.VALIDATION);

        boolean late = current.map(SubmissionStore.Row::late).orElse(false) || window == Window.LATE;
        UUID id = submissions.upsert(itemId, userId, cleanText, cleanLink, now, late);
        List<UUID> removed = submissions.replaceFiles(id, files);
        for (UUID assetId : removed) assets.delete(assetId);     // las filas ya no lo referencian; el objeto de S3 sale tras el commit
        progress.activityParticipated(userId, courseId, itemId);
        events.publishEvent(new AssignmentSubmitted(courseId, itemId, userId, late, now));
        return views.of(submissions.find(itemId, userId).orElseThrow());
    }

    /**
     * Texto sin espacios de los bordes o {@code null} si no tiene palabras; con texto no habilitado, más caracteres o más palabras
     * de las permitidas ⇒ 422.
     */
    private static String cleanText(Config c, String text) {
        if (text == null) return null;
        String stripped = text.strip();
        int words = AssignmentRules.wordCount(stripped);
        if (words == 0) return null;
        if (!c.acceptText() || stripped.length() > MAX_TEXT_LENGTH) throw new DomainException(ErrorCode.VALIDATION);
        if (c.maxWords() != null && words > c.maxWords()) throw new DomainException(ErrorCode.VALIDATION);
        return stripped;
    }

    private static String cleanLink(Config c, String linkUrl) {
        if (linkUrl == null || linkUrl.isBlank()) return null;
        if (!c.acceptLink()) throw new DomainException(ErrorCode.VALIDATION);
        return AssignmentRules.requireLink(linkUrl);
    }

    /**
     * Cada archivo: único, READY, de propósito {@code ASSIGNMENT_SUBMISSION}, de quien entrega, dentro del tope de la tarea y no
     * usado por otra entrega. El bloqueo por asset serializa dos entregas que intentan quedarse con el mismo archivo.
     */
    private void validateFiles(Config c, List<UUID> ids, UUID userId, UUID submissionId) {
        if (ids.isEmpty()) return;
        if (!c.acceptFiles() || ids.size() > c.maxFiles()) throw new DomainException(ErrorCode.VALIDATION);
        if (ids.stream().anyMatch(Objects::isNull)) throw new DomainException(ErrorCode.VALIDATION);
        if (new HashSet<>(ids).size() != ids.size()) throw invalid("duplicated");
        submissions.lockAssets(ids);
        Map<UUID, AssetView> found = assets.findAll(ids);
        for (UUID id : ids) {
            AssetView a = found.get(id);
            boolean usable = a != null && "READY".equals(a.status()) && AssetPurpose.ASSIGNMENT_SUBMISSION.name().equals(a.purpose())
                    && userId.equals(a.ownerUserId()) && a.sizeBytes() <= c.maxFileBytes();
            if (!usable) throw invalid(id.toString());
        }
        if (!submissions.attachedElsewhere(ids, submissionId).isEmpty()) throw invalid("already attached");
    }

    private static DomainException invalid(String detail) { return new DomainException(ErrorCode.ASSET_INVALID, detail); }

    private static DomainException notFound() { return new DomainException(ErrorCode.NOT_FOUND); }
}
