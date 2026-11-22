package cloud.aulasvirtuales.lms.quiz.internal;

import cloud.aulasvirtuales.lms.material.ActivityItemView;
import cloud.aulasvirtuales.lms.material.ItemBlock;
import cloud.aulasvirtuales.lms.material.ItemKind;
import cloud.aulasvirtuales.lms.material.Materials;
import cloud.aulasvirtuales.lms.material.PublicationStatus;
import cloud.aulasvirtuales.lms.quiz.internal.QuizRules.Moment;
import cloud.aulasvirtuales.lms.quiz.internal.QuizRules.Review;
import cloud.aulasvirtuales.lms.quiz.internal.QuizStore.Config;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;

/**
 * Class: QuizService
 *
 * Create, read and configure the quiz (spec §6). Creating is ONE transaction: the draft {@code QUIZ} item in the material and its
 * configuration row with the default values, like {@code AssignmentService.create}. Reading is for staff only
 * ({@code course:update} or {@code assignment:grade}; everyone else gets 404: the student has their own view). Creating and editing require
 * {@code course:update} (403) and a course that accepts writes (409 {@code COURSE_READ_ONLY}). Validation gathers all errors into
 * a 422 {@code VALIDATION} with {@code errors:[{field, reason}]} and writes nothing.
 */
@Service
public class QuizService {

    static final int MAX_TITLE = 255;
    static final int MAX_PASSWORD = 50;
    static final int MAX_TIME_LIMIT = 600;
    static final int MAX_ATTEMPTS = 10;
    static final BigDecimal MAX_POINTS = new BigDecimal("1000");
    static final List<String> GRADE_METHODS = List.of("HIGHEST", "AVERAGE", "FIRST", "LAST");
    static final List<String> PAGING = List.of("ALL", "EACH", "MANUAL");
    private static final List<String> BLOCKS = Arrays.stream(ItemBlock.values()).map(Enum::name).toList();
    private static final Set<String> MOMENT_FIELDS = Set.of("marks", "correctness", "rightAnswer", "feedback");

    /** New quiz: title and, optionally, the unit block (null: «Evaluación», {@code ASSESSMENT}). */
    public record CreateSpec(String title, String block) { }

    /**
     * The configuration as staff sees it. {@code password} in clear (the teacher dictates it). {@code attemptsCount}: real
     * attempts (not previews); with any, {@code structureLocked}. {@code readOnly}: the course's period is closed.
     */
    public record QuizView(UUID itemId, UUID sectionId, String title, PublicationStatus status, Instant openAt, Instant closeAt,
                           Integer timeLimitMinutes, Integer maxAttempts, String gradeMethod, BigDecimal maxPoints, String password,
                           boolean shuffleQuestions, boolean shuffleOptions, String paging, Review review, boolean structureLocked,
                           int attemptsCount, boolean canEdit, boolean canGrade, boolean readOnly) { }

    private final QuizAccess access;
    private final Materials materials;
    private final QuizStore store;

    QuizService(QuizAccess access, Materials materials, QuizStore store) {
        this.access = access;
        this.materials = materials;
        this.store = store;
    }

    /**
     * Function: create
     *
     * Creates the quiz in the section (404 if it does not belong to the course), as a draft and with the configuration's default values.
     */
    @Transactional
    public QuizView create(UUID courseId, UUID sectionId, CreateSpec spec) {
        access.requireEdit(courseId).course().requireWritable();
        QuizInput in = new QuizInput(null);
        String title = title(spec == null ? null : spec.title(), in);
        String block = spec == null || spec.block() == null ? null : spec.block();
        if (block != null && !BLOCKS.contains(block)) in.error("block", "invalid");
        in.throwIfInvalid();
        UUID itemId = materials.createActivityItem(courseId, sectionId, title, ItemKind.QUIZ, block == null ? null : ItemBlock.valueOf(block));
        store.insertDefaults(itemId);
        return get(courseId, itemId);
    }

    @Transactional(readOnly = true)
    public QuizView get(UUID courseId, UUID itemId) {
        QuizAccess.Staff staff = access.requireStaff(courseId);
        Config c = config(courseId, itemId);
        ActivityItemView item = materials.activityItem(courseId, itemId, ItemKind.QUIZ).orElseThrow(QuizInput::notFound);
        int attempts = store.realAttempts(itemId);
        return new QuizView(itemId, item.sectionId(), item.title(), item.status(), c.openAt(), c.closeAt(), c.timeLimitMinutes(),
                c.maxAttempts(), c.gradeMethod(), c.maxPoints(), c.password(), c.shuffleQuestions(), c.shuffleOptions(), c.paging(),
                c.review(), attempts > 0, attempts, staff.canEdit(), staff.canGrade(), staff.course().readOnly());
    }

    /**
     * Edits the title and the configuration. Only what comes in the body changes; a field that admits "no value" (dates, time limit,
     * attempts, password) is removed with {@code null}. Rules that look at the whole result: opening before closing
     * ({@code closeAt=beforeOpen}); "grade only after closing" ({@code review.afterAttempt.marks=false}) requires a close date
     * ({@code review=needsCloseDate}); and the grade is seen, at the latest, at closing ({@code review=marksAfterClose}). Locked structure
     * does not prevent changing any of this.
     */
    @Transactional
    public QuizView update(UUID courseId, UUID itemId, JsonNode body) {
        access.requireEdit(courseId).course().requireWritable();
        QuizInput in = new QuizInput(body);
        if (!in.requireObject("body")) in.throwIfInvalid();
        String title = in.has("title") ? title(in.text("title"), in) : null;
        Instant open = in.instant("openAt");
        Instant close = in.instant("closeAt");
        Integer limit = in.integer("timeLimitMinutes", 1, MAX_TIME_LIMIT);
        Integer attempts = in.integer("maxAttempts", 1, MAX_ATTEMPTS);
        String method = required(in, "gradeMethod") ? in.oneOf("gradeMethod", GRADE_METHODS) : null;
        BigDecimal points = required(in, "maxPoints") ? maxPoints(in) : null;
        String password = in.has("password") ? password(in) : null;
        Boolean shuffleQuestions = required(in, "shuffleQuestions") ? in.bool("shuffleQuestions") : null;
        Boolean shuffleOptions = required(in, "shuffleOptions") ? in.bool("shuffleOptions") : null;
        String paging = required(in, "paging") ? in.oneOf("paging", PAGING) : null;
        Review review = required(in, "review") ? review(in) : null;
        in.throwIfInvalid();

        // Lock order = that of item deletion (material → configuration), as in assignments.
        if (title != null) materials.renameActivityItem(courseId, itemId, title, ItemKind.QUIZ);
        Config current = store.findForUpdate(itemId).filter(c -> c.courseId().equals(courseId)).orElseThrow(QuizInput::notFound);
        Config next = new Config(itemId, courseId,
                in.has("openAt") ? open : current.openAt(),
                in.has("closeAt") ? close : current.closeAt(),
                in.has("timeLimitMinutes") ? limit : current.timeLimitMinutes(),
                in.has("maxAttempts") ? attempts : current.maxAttempts(),
                method == null ? current.gradeMethod() : method,
                points == null ? current.maxPoints() : points,
                in.has("password") ? password : current.password(),
                shuffleQuestions == null ? current.shuffleQuestions() : shuffleQuestions,
                shuffleOptions == null ? current.shuffleOptions() : shuffleOptions,
                paging == null ? current.paging() : paging,
                review == null ? current.review() : review);
        requireDates(next.openAt(), next.closeAt(), in);
        if (!next.review().afterAttempt().marks() && next.closeAt() == null) in.error("review", "needsCloseDate");
        if (!next.review().afterClose().marks()) in.error("review", "marksAfterClose");
        in.throwIfInvalid();
        store.update(next);
        return get(courseId, itemId);
    }

    /** The configuration of this course's QUIZ item; 404 if it does not exist or belongs to another course. */
    Config config(UUID courseId, UUID itemId) {
        return store.find(itemId).filter(c -> c.courseId().equals(courseId)).orElseThrow(QuizInput::notFound);
    }

    /** Opening strictly before closing (if both are present); otherwise {@code closeAt=beforeOpen}. */
    static void requireDates(Instant open, Instant close, QuizInput in) {
        if (open != null && close != null && !open.isBefore(close)) in.error("closeAt", "beforeOpen");
    }

    // ------------------------------------------------------------------ fields

    private static String title(String raw, QuizInput in) {
        String t = raw == null ? "" : raw.strip();
        if (t.isEmpty() || t.length() > MAX_TITLE) return in.error("title", "length");
        return t;
    }

    /** Did it come with a value? A field that does not admit "no value" sent as {@code null} records {@code required}. */
    private static boolean required(QuizInput in, String field) {
        if (!in.has(field)) return false;
        if (!in.present(field)) {
            in.error(field, "required");
            return false;
        }
        return true;
    }

    /** (0, 1000] with at most two decimals (the column is numeric(6,2): it is not silently rounded). */
    private static BigDecimal maxPoints(QuizInput in) {
        BigDecimal v = in.decimal("maxPoints");
        if (v == null) return null;
        if (v.signum() <= 0 || v.compareTo(MAX_POINTS) > 0 || v.stripTrailingZeros().scale() > 2) return in.error("maxPoints", "range");
        return v;
    }

    /** Up to 50 characters, without leading or trailing spaces; empty or null = no password. */
    private static String password(QuizInput in) {
        String raw = in.text("password");
        if (raw == null) return null;
        String p = raw.strip();
        if (p.length() > MAX_PASSWORD) return in.error("password", "length");
        return p.isEmpty() ? null : p;
    }

    /** The two moments with their four booleans, no more and no fewer; otherwise {@code review=invalid}. */
    private static Review review(QuizInput in) {
        JsonNode n = in.node("review");
        Moment afterAttempt = n.isObject() && n.size() == 2 ? moment(n.get("afterAttempt")) : null;
        Moment afterClose = n.isObject() && n.size() == 2 ? moment(n.get("afterClose")) : null;
        if (afterAttempt == null || afterClose == null) return in.error("review", "invalid");
        return new Review(afterAttempt, afterClose);
    }

    private static Moment moment(JsonNode n) {
        if (n == null || !n.isObject() || n.size() != MOMENT_FIELDS.size()) return null;
        for (String f : MOMENT_FIELDS) {
            if (!n.has(f) || !n.get(f).isBoolean()) return null;
        }
        return new Moment(n.get("marks").booleanValue(), n.get("correctness").booleanValue(), n.get("rightAnswer").booleanValue(),
                n.get("feedback").booleanValue());
    }
}
