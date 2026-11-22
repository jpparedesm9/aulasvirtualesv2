package cloud.aulasvirtuales.lms.quiz.internal;

import cloud.aulasvirtuales.lms.quiz.internal.BankStore.Category;
import cloud.aulasvirtuales.lms.quiz.internal.BankStore.Question;
import cloud.aulasvirtuales.lms.quiz.internal.grading.FieldError;
import cloud.aulasvirtuales.lms.quiz.internal.grading.QuestionData;
import cloud.aulasvirtuales.lms.quiz.internal.grading.QuestionDataValidator;
import cloud.aulasvirtuales.lms.quiz.internal.grading.QuestionType;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.storage.UploadTicket;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Class: BankService
 *
 * Question bank of the course (spec §4 and §10): single-level categories, questions of the nine types with versioning, archiving
 * instead of deletion if a quiz uses the question, images and copying from another course. Everything requires {@code course:update}
 * ({@link QuizAccess}: 403; nonexistent course, 404) and writes additionally require that the course is not read-only
 * (409 {@code COURSE_READ_ONLY}). Validation responds 422 {@code VALIDATION} with {@code errors:[{field, reason}]} and writes nothing.
 */
@Service
public class BankService {

    static final int MAX_NAME = 255;
    static final int MAX_TEXT = 20_000;
    static final int MAX_FEEDBACK = 5000;
    static final int MAX_CATEGORY_NAME = 100;
    static final int MAX_SEARCH = 255;
    static final int PAGE_SIZE = 50;
    /** Cap on the questions of a copy: the same as an import. */
    static final int MAX_COPY = 2000;
    static final BigDecimal MAX_POINTS = new BigDecimal("100");

    // ------------------------------------------------------------------ inputs and views

    /** New or edited category; when editing, nulls do not change. */
    public record CategorySpec(String name, Integer position) { }

    /**
     * New or edited question (replaced as a whole). Null {@code categoryId}: when creating, the course's default category; when editing,
     * the current one. Null {@code defaultPoints}: 1 (0 for DESCRIPTION). {@code images}: ids of {@code QUIZ_IMAGE} assets, in order.
     */
    public record QuestionSpec(String type, UUID categoryId, String name, String textMd, List<UUID> images, BigDecimal defaultPoints,
                               String generalFeedbackMd, JsonNode data) { }

    /** Copy from another course: individual questions and/or whole categories, into a category of this course (null: the default one). */
    public record CopySpec(UUID fromCourseId, List<UUID> questionIds, List<UUID> categoryIds, UUID targetCategoryId) { }

    public record CategoryView(UUID id, String name, int position, int questionCount) { }

    public record QuestionSummary(UUID id, UUID categoryId, QuestionType type, String name, BigDecimal defaultPoints, int version,
                                  String origin, Instant updatedAt) { }

    public record QuestionPage(List<QuestionSummary> items, String nextCursor) { }

    public record Image(UUID assetId, String url) { }

    /** A quiz with attempts that uses the question (editor warning, spec §4). */
    public record QuizUse(UUID itemId, String title) { }

    public record QuestionView(UUID id, UUID categoryId, QuestionType type, String name, String textMd, List<Image> images,
                               BigDecimal defaultPoints, String generalFeedbackMd, QuestionData data, int version, String origin,
                               Instant archivedAt, Instant createdAt, Instant updatedAt, List<QuizUse> usedInQuizzesWithAttempts) { }

    /** Result of deleting: {@code archived} if a quiz was using it and it was archived instead of deleted. */
    public record Deleted(boolean archived) { }

    public record Copied(int copied) { }

    public record CourseOption(UUID id, String shortName, String fullName) { }

    private final QuizAccess access;
    private final BankStore store;
    private final QuestionImages images;
    private final ObjectMapper json;
    private final TransactionTemplate tx;

    BankService(QuizAccess access, BankStore store, QuestionImages images, ObjectMapper json, PlatformTransactionManager txManager) {
        this.access = access;
        this.store = store;
        this.images = images;
        this.json = json;
        this.tx = new TransactionTemplate(txManager);
    }

    // ------------------------------------------------------------------ categories

    /** The categories with their number of active questions. The first time it creates «General» (if the course accepts writes). */
    @Transactional
    public List<CategoryView> categories(UUID courseId) {
        QuizAccess.Ctx ctx = access.requireEdit(courseId);
        if (!ctx.course().readOnly()) store.ensureGeneral(courseId);
        return store.categories(courseId).stream().map(BankService::view).toList();
    }

    @Transactional
    public CategoryView createCategory(UUID courseId, CategorySpec spec) {
        access.requireEdit(courseId).course().requireWritable();
        String name = categoryName(spec == null ? null : spec.name());
        store.ensureGeneral(courseId);       // every bank starts with «General», also if the first thing is creating another category
        if (store.categoryNameTaken(courseId, name, null)) throw invalid("name", "taken");
        UUID id = UUID.randomUUID();
        try {
            store.insertCategory(id, courseId, name);
        } catch (DuplicateKeyException e) {
            throw invalid("name", "taken");
        }
        return store.category(id).map(BankService::view).orElseThrow();
    }

    @Transactional
    public CategoryView updateCategory(UUID courseId, UUID categoryId, CategorySpec spec) {
        access.requireEdit(courseId).course().requireWritable();
        Category current = categoryOf(courseId, categoryId);
        if (spec == null) throw invalid("name", "required");
        String name = spec.name() == null ? current.name() : categoryName(spec.name());
        int position = spec.position() == null ? current.position() : spec.position();
        if (position < 0) throw invalid("position", "range");
        if (store.categoryNameTaken(courseId, name, categoryId)) throw invalid("name", "taken");
        try {
            store.updateCategory(categoryId, name, position);
        } catch (DuplicateKeyException e) {
            throw invalid("name", "taken");
        }
        return store.category(categoryId).map(BankService::view).orElseThrow();
    }

    /**
     * Only an empty category: with active questions, or archived ones still used by a quiz, 422 {@code reason=notEmpty}; if a random
     * slot uses it, 422 {@code reason=inUse}. Its unused archived questions are deleted along with it.
     */
    @Transactional
    public void deleteCategory(UUID courseId, UUID categoryId) {
        access.requireEdit(courseId).course().requireWritable();
        categoryOf(courseId, categoryId);
        store.lockCategory(categoryId);
        if (store.blockingQuestions(categoryId) > 0) throw invalid("category", "notEmpty");
        if (store.categoryInRandomSlots(categoryId)) throw invalid("category", "inUse");
        images.deleteUnreferenced(store.deleteCategory(categoryId));
    }

    // ------------------------------------------------------------------ questions

    /** Active questions of the course 50 at a time, by name; optional filters by category, type and text. Invalid cursor ⇒ 422. */
    @Transactional(readOnly = true)
    public QuestionPage list(UUID courseId, UUID categoryId, String type, String text, String cursor) {
        access.requireEdit(courseId);
        QuestionType t = null;
        if (type != null && !type.isBlank()) t = parseType(type).orElseThrow(() -> invalid("type", "invalid"));
        String q = text == null || text.isBlank() ? null : text.strip();
        if (q != null && q.length() > MAX_SEARCH) throw invalid("q", "length");
        Cursor after = cursor == null || cursor.isBlank() ? null : Cursor.decode(cursor);
        List<BankStore.Listed> rows = store.page(courseId, categoryId, t, q, after == null ? null : after.key(),
                after == null ? null : after.id(), PAGE_SIZE + 1);
        boolean more = rows.size() > PAGE_SIZE;
        List<BankStore.Listed> page = more ? rows.subList(0, PAGE_SIZE) : rows;
        String next = more ? new Cursor(page.getLast().sortKey(), page.getLast().question().id()).encode() : null;
        return new QuestionPage(page.stream().map(l -> summary(l.question())).toList(), next);
    }

    /** The course's question, also if archived (the quizzes that use it keep showing it); 404 if it is not from this course. */
    @Transactional(readOnly = true)
    public QuestionView get(UUID courseId, UUID questionId) {
        access.requireEdit(courseId);
        return view(store.question(questionId).filter(q -> q.courseId().equals(courseId)).orElseThrow(BankService::notFound));
    }

    @Transactional
    public QuestionView create(UUID courseId, QuestionSpec spec) {
        QuizAccess.Ctx ctx = access.requireEdit(courseId);
        ctx.course().requireWritable();
        Question q = validated(courseId, UUID.randomUUID(), spec, null, ctx.userId(), "MANUAL");
        store.insertQuestion(q, ctx.userId());
        return get(courseId, q.id());
    }

    /**
     * Replaces the active question and bumps its version; the type does not change (422 {@code type=immutable}). With {@code asNew},
     * the original is left untouched and a new question (version 1) is created with what was sent. Images it stops using are deleted.
     */
    @Transactional
    public QuestionView update(UUID courseId, UUID questionId, QuestionSpec spec, boolean asNew) {
        QuizAccess.Ctx ctx = access.requireEdit(courseId);
        ctx.course().requireWritable();
        Question current = store.questionForUpdate(questionId)
                .filter(q -> q.courseId().equals(courseId) && q.archivedAt() == null).orElseThrow(BankService::notFound);
        if (asNew) {
            Question q = validated(courseId, UUID.randomUUID(), spec, current, ctx.userId(), "MANUAL");
            store.insertQuestion(q, ctx.userId());
            return get(courseId, q.id());
        }
        Question q = validated(courseId, questionId, spec, current, ctx.userId(), current.origin());
        store.updateQuestion(q);
        Set<UUID> dropped = new LinkedHashSet<>(current.images());
        q.images().forEach(dropped::remove);
        images.deleteUnreferenced(dropped);
        return get(courseId, questionId);
    }

    /** If any slot or attempt uses it, it is archived (leaves the bank, stays in the quizzes); otherwise it is deleted with its images. */
    @Transactional
    public Deleted delete(UUID courseId, UUID questionId) {
        access.requireEdit(courseId).course().requireWritable();
        Question q = store.questionForUpdate(questionId)
                .filter(x -> x.courseId().equals(courseId) && x.archivedAt() == null).orElseThrow(BankService::notFound);
        if (store.inUse(questionId)) {
            store.archive(questionId);
            return new Deleted(true);
        }
        store.deleteQuestion(questionId);
        images.deleteUnreferenced(q.images());
        return new Deleted(false);
    }

    // ------------------------------------------------------------------ images

    /** Upload ticket for a question image ({@code QUIZ_IMAGE}, private, counted in the file quota). */
    public UploadTicket requestImageUpload(UUID courseId, String filename, String contentType, long sizeBytes) {
        QuizAccess.Ctx ctx = access.requireEdit(courseId);
        ctx.course().requireWritable();
        return images.requestUpload(ctx.userId(), filename, contentType, sizeBytes);
    }

    /** Completes the upload; only whoever requested it (otherwise 404). No transaction of its own: storage does the HEAD outside it. */
    public Image completeImage(UUID courseId, UUID assetId) {
        QuizAccess.Ctx ctx = access.requireEdit(courseId);
        ctx.course().requireWritable();
        QuestionImages.ImageView done = images.complete(ctx.userId(), assetId);
        return new Image(done.assetId(), done.url());
    }

    // ------------------------------------------------------------------ copy

    /** The other courses of the institution where the caller has {@code course:update}, by name. */
    @Transactional(readOnly = true)
    public List<CourseOption> copySources(UUID courseId) {
        QuizAccess.Ctx ctx = access.requireEdit(courseId);
        return store.otherCourses(courseId).stream().filter(c -> access.canEdit(ctx.userId(), c.nodeId()))
                .map(c -> new CourseOption(c.id(), c.shortName(), c.fullName())).toList();
    }

    private record CopyPlan(UUID me, UUID target, List<Question> questions) { }

    /**
     * Copies active questions from another course (where the caller also needs {@code course:update}: 403; nonexistent course, 404)
     * into a category of this one, with {@code origin=COPY}, version 1 and its own copy of each image. In three steps: validate (one
     * transaction), copy the images in S3 (outside a transaction) and write the questions (another); if the write fails, the copied
     * images are discarded.
     */
    public Copied copy(UUID courseId, CopySpec spec) {
        CopyPlan plan = tx.execute(s -> plan(courseId, spec));
        Set<UUID> sourceImages = new LinkedHashSet<>();
        plan.questions().forEach(q -> sourceImages.addAll(q.images()));
        Map<UUID, UUID> copies = images.duplicate(sourceImages, plan.me());
        try {
            tx.executeWithoutResult(s -> {
                access.requireEdit(courseId).course().requireWritable();
                categoryOf(courseId, plan.target());
                for (Question q : plan.questions()) {
                    store.insertQuestion(new Question(UUID.randomUUID(), courseId, plan.target(), q.type(), q.name(), q.textMd(),
                            q.images().stream().map(copies::get).toList(), q.defaultPoints(), q.generalFeedbackMd(), q.data(), 1, null,
                            "COPY", null, null), plan.me());
                }
            });
        } catch (RuntimeException e) {
            images.discard(copies.values());
            throw e;
        }
        return new Copied(plan.questions().size());
    }

    private CopyPlan plan(UUID courseId, CopySpec spec) {
        QuizAccess.Ctx ctx = access.requireEdit(courseId);
        ctx.course().requireWritable();
        if (spec == null || spec.fromCourseId() == null) throw invalid("fromCourseId", "required");
        if (spec.fromCourseId().equals(courseId)) throw invalid("fromCourseId", "sameCourse");
        UUID from = access.requireEdit(spec.fromCourseId()).course().id();
        Set<UUID> questionIds = spec.questionIds() == null ? Set.of() : new HashSet<>(spec.questionIds());
        Set<UUID> categoryIds = spec.categoryIds() == null ? Set.of() : new HashSet<>(spec.categoryIds());
        if (questionIds.isEmpty() && categoryIds.isEmpty()) throw invalid("questionIds", "required");
        for (UUID c : categoryIds) {
            if (c == null || store.category(c).filter(x -> x.courseId().equals(from)).isEmpty()) throw invalid("categoryIds", "invalid");
        }
        List<Question> questions = store.activeQuestions(from, questionIds, categoryIds);
        Set<UUID> found = new HashSet<>();
        questions.forEach(q -> found.add(q.id()));
        if (!found.containsAll(questionIds)) throw invalid("questionIds", "invalid");
        if (questions.size() > MAX_COPY) throw invalid("questionIds", "tooMany");
        UUID target = spec.targetCategoryId() == null ? defaultCategory(courseId) : targetCategory(courseId, spec.targetCategoryId());
        return new CopyPlan(ctx.userId(), target, questions);
    }

    private UUID targetCategory(UUID courseId, UUID categoryId) {
        return store.category(categoryId).filter(c -> c.courseId().equals(courseId)).map(Category::id)
                .orElseThrow(() -> invalid("targetCategoryId", "invalid"));
    }

    // ------------------------------------------------------------------ validation

    /**
     * The question ready to save, or 422 with all the invalid fields. {@code current}: the question being edited (null when creating);
     * it fixes the type (except when saving as new, which passes {@code origin=MANUAL} with another id), the default category and the
     * images it already had.
     */
    private Question validated(UUID courseId, UUID id, QuestionSpec spec, Question current, UUID me, String origin) {
        if (spec == null) throw invalid("type", "required");
        List<FieldError> errors = new ArrayList<>();
        boolean editing = current != null && current.id().equals(id);

        QuestionType type = null;
        if (spec.type() == null) errors.add(new FieldError("type", "required"));
        else type = parseType(spec.type()).orElse(null);
        if (spec.type() != null && type == null) errors.add(new FieldError("type", "invalid"));
        if (editing && type != null && type != current.type()) errors.add(new FieldError("type", "immutable"));

        String name = spec.name() == null ? "" : spec.name().strip();
        String text = spec.textMd() == null ? "" : spec.textMd().strip();
        String feedback = spec.generalFeedbackMd() == null || spec.generalFeedbackMd().isBlank() ? null : spec.generalFeedbackMd().strip();

        QuestionData data = null;
        if (spec.data() == null || spec.data().isNull()) {
            errors.add(new FieldError("data", "required"));
        } else {
            try {
                data = json.treeToValue(spec.data(), QuestionData.class);
            } catch (JacksonException | IllegalArgumentException e) {
                errors.add(new FieldError("data", "invalid"));
            }
        }
        errors.addAll(contentErrors(type, name, text, feedback, spec.defaultPoints(), data));
        BigDecimal points = spec.defaultPoints() == null ? defaultPoints(type) : spec.defaultPoints();

        List<UUID> imageIds = spec.images() == null ? List.of() : spec.images();
        images.validate(imageIds, current == null ? List.of() : current.images(), me, errors);

        UUID category = null;
        if (spec.categoryId() != null) {
            category = store.category(spec.categoryId()).filter(c -> c.courseId().equals(courseId)).map(Category::id).orElse(null);
            if (category == null) errors.add(new FieldError("categoryId", "invalid"));
        } else if (current != null) {
            category = current.categoryId();
        }
        if (!errors.isEmpty()) throw invalid(errors);
        if (category == null) category = defaultCategory(courseId);
        int version = editing ? current.version() : 1;
        return new Question(id, courseId, category, type, name, text, List.copyOf(imageIds), points, feedback, data, version, null, origin,
                null, null);
    }

    /**
     * Content rules of a question, without category or images: the same when creating it by hand and when importing it (Task 6).
     * Receives the already trimmed texts (null {@code feedbackMd} if blank); a null {@code type} skips the points and the {@code data};
     * null {@code points} is the default value ({@link #defaultPoints}), which is always valid.
     */
    public static List<FieldError> contentErrors(QuestionType type, String name, String textMd, String feedbackMd, BigDecimal points,
                                                 QuestionData data) {
        List<FieldError> errors = new ArrayList<>();
        if (name == null || name.isEmpty() || name.length() > MAX_NAME) errors.add(new FieldError("name", "length"));
        if (textMd == null || textMd.isEmpty() || textMd.length() > MAX_TEXT) errors.add(new FieldError("textMd", "length"));
        if (feedbackMd != null && feedbackMd.length() > MAX_FEEDBACK) errors.add(new FieldError("generalFeedbackMd", "length"));
        if (type != null && points != null && !pointsValid(type, points)) errors.add(new FieldError("defaultPoints", "range"));
        if (type != null && data != null) errors.addAll(QuestionDataValidator.validate(type, data));
        return errors;
    }

    /** Default points: 0 for DESCRIPTION (not scored), 1 for the rest. */
    public static BigDecimal defaultPoints(QuestionType type) {
        return type == QuestionType.DESCRIPTION ? BigDecimal.ZERO : BigDecimal.ONE;
    }

    /** DESCRIPTION is not scored (0); the rest, in (0, 100] with at most two decimals. */
    private static boolean pointsValid(QuestionType type, BigDecimal raw) {
        if (type == QuestionType.DESCRIPTION) return raw.signum() == 0;
        return raw.signum() > 0 && raw.compareTo(MAX_POINTS) <= 0 && raw.stripTrailingZeros().scale() <= 2;
    }

    private static String categoryName(String raw) {
        String name = raw == null ? "" : raw.strip();
        if (name.isEmpty() || name.length() > MAX_CATEGORY_NAME) throw invalid("name", "length");
        return name;
    }

    /** The course's default category; if there is none, creates «General». */
    private UUID defaultCategory(UUID courseId) {
        store.ensureGeneral(courseId);
        return store.defaultCategory(courseId).orElseThrow();
    }

    private Category categoryOf(UUID courseId, UUID categoryId) {
        return store.category(categoryId).filter(c -> c.courseId().equals(courseId)).orElseThrow(BankService::notFound);
    }

    private static Optional<QuestionType> parseType(String raw) {
        try {
            return Optional.of(QuestionType.valueOf(raw));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    // ------------------------------------------------------------------ views

    private QuestionView view(Question q) {
        List<Image> imgs = images.views(q.images()).stream().map(i -> new Image(i.assetId(), i.url())).toList();
        List<QuizUse> uses = store.quizzesWithAttempts(q.id()).stream().map(r -> new QuizUse(r.itemId(), r.title())).toList();
        return new QuestionView(q.id(), q.categoryId(), q.type(), q.name(), q.textMd(), imgs, q.defaultPoints(), q.generalFeedbackMd(),
                q.data(), q.version(), q.origin(), q.archivedAt(), q.createdAt(), q.updatedAt(), uses);
    }

    private static QuestionSummary summary(Question q) {
        return new QuestionSummary(q.id(), q.categoryId(), q.type(), q.name(), q.defaultPoints(), q.version(), q.origin(), q.updatedAt());
    }

    private static CategoryView view(Category c) {
        return new CategoryView(c.id(), c.name(), c.position(), c.questionCount());
    }

    // ------------------------------------------------------------------ errors

    private static DomainException invalid(String field, String reason) {
        return invalid(List.of(new FieldError(field, reason)));
    }

    private static DomainException invalid(List<FieldError> errors) {
        return new DomainException(ErrorCode.VALIDATION).withProperty("errors",
                errors.stream().map(e -> Map.of("field", e.field(), "reason", e.reason())).toList());
    }

    private static DomainException notFound() { return new DomainException(ErrorCode.NOT_FOUND); }

    /** Opaque cursor (base64url) of the position in the listing: {@code lowercase name|id}; any other input ⇒ 422. */
    record Cursor(String key, UUID id) {

        String encode() {
            String k = Base64.getUrlEncoder().withoutPadding().encodeToString(key.getBytes(StandardCharsets.UTF_8));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(("Q|" + k + "|" + id).getBytes(StandardCharsets.UTF_8));
        }

        static Cursor decode(String raw) {
            try {
                String[] p = new String(Base64.getUrlDecoder().decode(raw), StandardCharsets.UTF_8).split("\\|", -1);
                if (p.length != 3 || !"Q".equals(p[0])) throw new IllegalArgumentException();
                String key = new String(Base64.getUrlDecoder().decode(p[1]), StandardCharsets.UTF_8);
                if (key.length() > MAX_NAME) throw new IllegalArgumentException();
                return new Cursor(key, UUID.fromString(p[2]));
            } catch (RuntimeException e) {
                throw invalid("cursor", "invalid");
            }
        }
    }
}
