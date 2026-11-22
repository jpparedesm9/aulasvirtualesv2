package cloud.aulasvirtuales.lms.assignment.internal;

import cloud.aulasvirtuales.lms.assignment.internal.AssignmentStore.Config;
import cloud.aulasvirtuales.lms.assignment.internal.AssignmentViews.AssignmentView;
import cloud.aulasvirtuales.lms.catalog.CourseView;
import cloud.aulasvirtuales.lms.catalog.Courses;
import cloud.aulasvirtuales.lms.material.ItemBlock;
import cloud.aulasvirtuales.lms.material.ItemKind;
import cloud.aulasvirtuales.lms.material.Materials;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.i18n.Messages;
import cloud.aulasvirtuales.lms.storage.AssetPurpose;
import cloud.aulasvirtuales.lms.storage.Assets;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Class: AssignmentService
 *
 * Assignment configuration: create, read and edit. Creating is ONE transaction (a draft {@code ASSIGNMENT} item of the material and
 * its configuration row); any failure leaves nothing behind. Reading and editing go through {@link AssignmentAccess} (if the item is not
 * visible, 404 without revealing the brief); creating and editing require {@code course:update} (403).
 */
@Service
public class AssignmentService {

    /** Default values and caps of the configuration (the same CHECKs as {@code assignment_activity}). */
    static final int DEFAULT_MAX_FILES = 3;
    static final int MAX_FILES = 10;
    static final int MAX_WORDS = 100_000;
    static final int MAX_INSTRUCTIONS = 10_000;
    static final BigDecimal MAX_POINTS = new BigDecimal("1000");

    /**
     * Fields for creation or edition. On edition, nulls in scalar fields do not change anything; {@code maxWords} {@code 0} removes
     * the word limit; dates are always replaced (null = no date).
     */
    public record Spec(String title, String instructions, Boolean acceptFiles, Boolean acceptText, Boolean acceptLink,
                       Integer maxFiles, Long maxFileBytes, Integer maxWords, Instant openAt, Instant dueAt, Instant cutoffAt,
                       BigDecimal maxPoints) { }

    private final AssignmentAccess access;
    private final Courses courses;
    private final Materials materials;
    private final AssignmentStore store;
    private final AssignmentViews views;
    private final Assets assets;
    private final Messages messages;

    AssignmentService(AssignmentAccess access, Courses courses, Materials materials, AssignmentStore store, AssignmentViews views,
                      Assets assets, Messages messages) {
        this.messages = messages;
        this.access = access;
        this.courses = courses;
        this.materials = materials;
        this.store = store;
        this.views = views;
        this.assets = assets;
    }

    /** Caps the server imposes when configuring an assignment. {@code maxFileBytes}: the effective maximum per submission file. */
    public record Limits(long maxFileBytes) { }

    /** The effective cap per file (the same one {@code requireMaxBytes} validates); only whoever edits the course (403 otherwise). */
    @Transactional(readOnly = true)
    public Limits limits(UUID courseId) {
        courses.require(courseId);
        if (!materials.canEdit(courseId)) throw new DomainException(ErrorCode.FORBIDDEN);
        return new Limits(assets.maxUploadBytes(AssetPurpose.ASSIGNMENT_SUBMISSION));
    }

    /**
     * Function: create
     *
     * Creates the assignment. Nonexistent course ⇒ 404; without {@code course:update} ⇒ 403; section not in the course ⇒ 404; invalid
     * configuration ⇒ 422. Everything is validated before writing. The item goes to the unit's {@code block} section (null ⇒ ACTIVITIES).
     */
    @Transactional
    public AssignmentView create(UUID courseId, UUID sectionId, Spec spec, ItemBlock block) {
        CourseView course = courses.require(courseId);
        if (!materials.canEdit(courseId)) throw new DomainException(ErrorCode.FORBIDDEN);
        course.requireWritable();
        if (sectionId == null || spec == null) throw new DomainException(ErrorCode.VALIDATION);
        String instructions = requireInstructions(spec.instructions());
        boolean files = Boolean.TRUE.equals(spec.acceptFiles());
        boolean text = Boolean.TRUE.equals(spec.acceptText());
        boolean link = Boolean.TRUE.equals(spec.acceptLink());
        if (!files && !text && !link) throw new DomainException(ErrorCode.VALIDATION);
        int maxFiles = spec.maxFiles() == null ? DEFAULT_MAX_FILES : requireMaxFiles(spec.maxFiles());
        long maxBytes = spec.maxFileBytes() == null ? assets.maxUploadBytes(AssetPurpose.ASSIGNMENT_SUBMISSION)
                : requireMaxBytes(spec.maxFileBytes());
        Integer maxWords = spec.maxWords() == null || spec.maxWords() == 0 ? null : requireMaxWords(spec.maxWords());
        Instant open = micros(spec.openAt()), due = micros(spec.dueAt()), cutoff = micros(spec.cutoffAt());
        AssignmentRules.requireDates(open, due, cutoff);
        BigDecimal points = requirePoints(spec.maxPoints());

        UUID itemId = materials.createActivityItem(courseId, sectionId, spec.title(), ItemKind.ASSIGNMENT, block);
        store.insert(new Config(itemId, courseId, instructions, files, text, link, maxFiles, maxBytes, maxWords, open, due, cutoff, points));
        return view(courseId, itemId);
    }

    /** The item's assignment in this course; 404 if it does not exist, belongs to another course or the asker cannot see it. */
    @Transactional(readOnly = true)
    public AssignmentView get(UUID courseId, UUID itemId) {
        return view(courseId, itemId);
    }

    /**
     * Function: update
     *
     * Edits the assignment (see {@link Spec}). Lowering {@code maxPoints} below an already stored grade ⇒ 409. The title is
     * applied to the material's item.
     */
    @Transactional
    public AssignmentView update(UUID courseId, UUID itemId, Spec spec) {
        access.requireEdit(courseId, itemId).course().requireWritable();
        if (spec == null) throw new DomainException(ErrorCode.VALIDATION);
        String instructions = spec.instructions() == null ? null : requireInstructions(spec.instructions());
        Integer maxFiles = spec.maxFiles() == null ? null : requireMaxFiles(spec.maxFiles());
        Long maxBytes = spec.maxFileBytes() == null ? null : requireMaxBytes(spec.maxFileBytes());
        Integer maxWords = spec.maxWords() == null ? null : (spec.maxWords() == 0 ? 0 : requireMaxWords(spec.maxWords()));
        BigDecimal points = spec.maxPoints() == null ? null : requirePoints(spec.maxPoints());
        Instant open = micros(spec.openAt()), due = micros(spec.dueAt()), cutoff = micros(spec.cutoffAt());

        // Lock order = that of the item's deletion (material → configuration): renaming takes the material lock BEFORE locking the
        // assignment row, so a simultaneous edit and deletion do not deadlock.
        if (spec.title() != null) materials.renameActivityItem(courseId, itemId, spec.title(), ItemKind.ASSIGNMENT);
        Config current = store.findByItemForUpdate(itemId).filter(c -> c.courseId().equals(courseId)).orElseThrow(AssignmentService::notFound);
        boolean files = spec.acceptFiles() == null ? current.acceptFiles() : spec.acceptFiles();
        boolean text = spec.acceptText() == null ? current.acceptText() : spec.acceptText();
        boolean link = spec.acceptLink() == null ? current.acceptLink() : spec.acceptLink();
        if (!files && !text && !link) throw new DomainException(ErrorCode.VALIDATION);
        AssignmentRules.requireDates(open, due, cutoff);
        BigDecimal newPoints = points == null ? current.maxPoints() : points;
        BigDecimal graded = store.maxGrade(itemId);
        if (graded != null && newPoints.compareTo(graded) < 0) throw new DomainException(ErrorCode.CONFLICT);

        Integer newWords = maxWords == null ? current.maxWords() : (maxWords == 0 ? null : maxWords);
        store.update(new Config(itemId, courseId, instructions == null ? current.instructions() : instructions, files, text, link,
                maxFiles == null ? current.maxFiles() : maxFiles, maxBytes == null ? current.maxFileBytes() : maxBytes, newWords,
                open, due, cutoff, newPoints));
        return view(courseId, itemId);
    }

    private AssignmentView view(UUID courseId, UUID itemId) {
        AssignmentAccess.Ctx ctx = access.requireView(courseId, itemId);
        Config c = store.findByItem(itemId).filter(x -> x.courseId().equals(courseId)).orElseThrow(AssignmentService::notFound);
        return views.of(ctx, c);
    }

    // ---- validation

    private static String requireInstructions(String raw) {
        String s = raw == null ? "" : raw.strip();
        if (s.isEmpty() || s.length() > MAX_INSTRUCTIONS) throw new DomainException(ErrorCode.VALIDATION);
        return s;
    }

    private static int requireMaxFiles(int v) {
        if (v < 1 || v > MAX_FILES) throw new DomainException(ErrorCode.VALIDATION);
        return v;
    }

    /**
     * Function: requireMaxBytes
     *
     * Positive and no greater than the purpose's effective cap (the same one the upload ticket imposes). The 422 carries the field
     * ({@code errors[].field = maxFileBytes}, like body validation) so the form can flag it.
     */
    private long requireMaxBytes(long v) {
        long cap = assets.maxUploadBytes(AssetPurpose.ASSIGNMENT_SUBMISSION);
        if (v < 1 || v > cap) {
            long mb = Math.max(1, cap / (1024 * 1024));
            throw new DomainException(ErrorCode.VALIDATION, mb).withMessageKey("error.assignment.max-file-bytes")
                    .withProperty("errors", List.of(Map.of("field", "maxFileBytes", "message", messages.get("error.assignment.max-file-bytes", mb))));
        }
        return v;
    }

    private static int requireMaxWords(int v) {
        if (v < 1 || v > MAX_WORDS) throw new DomainException(ErrorCode.VALIDATION);
        return v;
    }

    /** (0, 1000] with at most two decimals (the column is numeric(6,2): it is not silently rounded). */
    private static BigDecimal requirePoints(BigDecimal v) {
        if (v == null || v.signum() <= 0 || v.compareTo(MAX_POINTS) > 0 || v.stripTrailingZeros().scale() > 2) {
            throw new DomainException(ErrorCode.VALIDATION);
        }
        return v;
    }

    /** Postgres stores microseconds: it is truncated here so that what is returned and compared is what was stored. */
    static Instant micros(Instant i) { return i == null ? null : i.truncatedTo(ChronoUnit.MICROS); }

    private static DomainException notFound() { return new DomainException(ErrorCode.NOT_FOUND); }
}
