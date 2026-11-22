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
 * The student's submission (one attempt per person, replaceable until it is graded). {@link #submit} is ONE transaction:
 * it validates the window and the content, saves text, link and files, completes the item in progress and publishes
 * {@link AssignmentSubmitted}. A failure at any point leaves nothing (replaced files are only deleted in this same
 * transaction, and their S3 object after the commit).
 */
@Service
public class SubmissionService {

    /** Character cap of the submission text (the {@code assignment_submission.body_text} CHECK). */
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
     * Creates or replaces the caller's submission. 404 if the assignment is not visible; 403 if they edit the course or are not enrolled; 409
     * {@code ASSIGNMENT_CLOSED} outside the window; 409 {@code ASSIGNMENT_LOCKED} if already graded; 422 for invalid content.
     */
    @Transactional
    public SubmissionView submit(UUID courseId, UUID itemId, String text, String linkUrl, List<UUID> assetIds) {
        AssignmentAccess.Ctx ctx = access.requireSubmitter(courseId, itemId);
        ctx.course().requireWritable();
        UUID userId = ctx.userId();
        // Lock order (the same as item deletion): item (KEY SHARE) → assignment (SHARE) → (assignment, student) → assets.
        // SHARE on the assignment: a concurrent edit waits for this submission, but submissions are not serialized across people.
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
        for (UUID assetId : removed) assets.delete(assetId);     // the rows no longer reference it; the S3 object goes after the commit
        progress.activityParticipated(userId, courseId, itemId);
        events.publishEvent(new AssignmentSubmitted(courseId, itemId, userId, late, now));
        return views.of(submissions.find(itemId, userId).orElseThrow());
    }

    /**
     * Text without edge spaces or {@code null} if it has no words; with text not enabled, more characters or more words
     * than allowed ⇒ 422.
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
     * Each file: unique, READY, with purpose {@code ASSIGNMENT_SUBMISSION}, owned by the submitter, within the assignment's cap and not
     * used by another submission. The per-asset lock serializes two submissions trying to claim the same file.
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
