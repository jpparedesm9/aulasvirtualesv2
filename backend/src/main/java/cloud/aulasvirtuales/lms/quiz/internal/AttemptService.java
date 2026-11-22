package cloud.aulasvirtuales.lms.quiz.internal;

import cloud.aulasvirtuales.lms.material.ActivityItemView;
import cloud.aulasvirtuales.lms.material.ItemKind;
import cloud.aulasvirtuales.lms.material.Materials;
import cloud.aulasvirtuales.lms.material.ProgressRecorder;
import cloud.aulasvirtuales.lms.quiz.QuizAttemptSubmitted;
import cloud.aulasvirtuales.lms.quiz.QuizGradeChanged;
import cloud.aulasvirtuales.lms.quiz.internal.AttemptStore.Attempt;
import cloud.aulasvirtuales.lms.quiz.internal.AttemptStore.BankQuestion;
import cloud.aulasvirtuales.lms.quiz.internal.AttemptStore.NewQuestion;
import cloud.aulasvirtuales.lms.quiz.internal.AttemptStore.QuestionRow;
import cloud.aulasvirtuales.lms.quiz.internal.AttemptViews.AttemptView;
import cloud.aulasvirtuales.lms.quiz.internal.QuizAccess.Ctx;
import cloud.aulasvirtuales.lms.grading.AttemptGrades;
import cloud.aulasvirtuales.lms.quiz.internal.QuizRules.Window;
import cloud.aulasvirtuales.lms.quiz.internal.QuizStore.Config;
import cloud.aulasvirtuales.lms.quiz.internal.QuizStore.Slot;
import cloud.aulasvirtuales.lms.quiz.internal.ReviewPolicy.Shown;
import cloud.aulasvirtuales.lms.quiz.internal.grading.Graders;
import cloud.aulasvirtuales.lms.quiz.internal.grading.QuestionData;
import cloud.aulasvirtuales.lms.quiz.internal.grading.QuestionType;
import cloud.aulasvirtuales.lms.quiz.internal.grading.Response;
import cloud.aulasvirtuales.lms.quiz.internal.grading.ResponseShape;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Class: AttemptService
 *
 * The attempt (spec §7): start or resume, save answers by sequence, flag, submit and review, and the staff preview.
 *
 * Lock order, the same in every write: {@code course_item FOR KEY SHARE} (deleting the item takes
 * {@code FOR UPDATE}) → on start, {@code quiz_activity FOR SHARE} (structure and configuration take it {@code FOR UPDATE}) and an
 * advisory lock per person → the attempt row {@code FOR UPDATE}. Every student write goes through
 * {@code requireWritable} (409 {@code COURSE_READ_ONLY}); reading an expired attempt submits it just the same, like the periodic task.
 *
 * An expired attempt ({@code now > deadline_at}) accepts no answers (409 {@code QUIZ_ATTEMPT_CLOSED}) and is submitted with what was
 * saved, with the deadline as the submission time; that submission is committed even if the answer is rejected.
 */
@Service
public class AttemptService {

    /** The attempt started ({@code created}) or resumed. */
    public record Started(UUID attemptId, boolean created) { }

    /** An attempt in the student's view; {@code grade} only if the review lets the grade be seen and it is graded. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record MyAttempt(UUID id, int number, String state, Instant startedAt, Instant submittedAt, BigDecimal grade) { }

    /**
     * The quiz for the student, with their exception applied. Null {@code attemptsAllowed} = unlimited; {@code attemptsUsed}
     * also counts the one in progress. {@code bestGrade}, according to the method, only if the review lets the grade be seen.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record MeView(Window window, Instant opensAt, Instant closesAt, Integer timeLimitMinutes, Integer attemptsAllowed,
                         int attemptsUsed, String gradeMethod, BigDecimal maxPoints, boolean passwordRequired, BigDecimal bestGrade,
                         UUID inProgressAttemptId, List<MyAttempt> attempts) { }

    private final QuizAccess access;
    private final Materials materials;
    private final QuizStore quizzes;
    private final AttemptStore store;
    private final AttemptViews views;
    private final ProgressRecorder progress;
    private final ApplicationEventPublisher events;
    private final ObjectMapper json;
    private final TransactionTemplate tx;
    private final QuizPasswordThrottle passwords;
    private final SecureRandom random = new SecureRandom();
    private final QuestionPicker picker = new QuestionPicker(random);

    AttemptService(QuizAccess access, Materials materials, QuizStore quizzes, AttemptStore store, AttemptViews views,
                   ProgressRecorder progress, ApplicationEventPublisher events, ObjectMapper json, PlatformTransactionManager txManager,
                   QuizPasswordThrottle passwords) {
        this.access = access;
        this.passwords = passwords;
        this.materials = materials;
        this.quizzes = quizzes;
        this.store = store;
        this.views = views;
        this.progress = progress;
        this.events = events;
        this.json = json;
        this.tx = new TransactionTemplate(txManager);
    }

    // ------------------------------------------------------------------ the student

    /**
     * Function: me
     *
     * Before answering, submits the attempt in progress if it has already expired: it never comes out as {@code inProgressAttemptId} and it counts toward the grade.
     */
    public MeView me(UUID courseId, UUID itemId) {
        Ctx ctx = access.requireAttempter(courseId);
        requireVisible(courseId, itemId);
        settleOverdue(itemId, ctx.userId());
        return tx.execute(s -> {
            Config c = config(courseId, itemId);
            QuizRules.Override o = override(itemId, ctx.userId());
            Instant now = now();
            Shown shown = ReviewPolicy.shown(c.review(), closed(c, o, now));
            List<Attempt> mine = store.attemptsOf(itemId, ctx.userId(), false);
            List<MyAttempt> list = mine.stream().map(a -> new MyAttempt(a.id(), a.number(), a.state(), a.startedAt(), a.submittedAt(),
                    shown.marks() && Attempt.GRADED.equals(a.state()) ? AttemptGrades.attemptGrade(a.rawPoints(), a.rawMax(), c.maxPoints())
                            : null)).toList();
            BigDecimal best = shown.marks() ? AttemptGrades.grade(AttemptGrades.Method.valueOf(c.gradeMethod()), mine.stream()
                    .filter(a -> Attempt.GRADED.equals(a.state())).map(a -> new AttemptGrades.Attempt(a.number(), a.rawPoints(), a.rawMax()))
                    .toList(), c.maxPoints()).orElse(null) : null;
            UUID open = mine.stream().filter(Attempt::inProgress).map(Attempt::id).findFirst().orElse(null);
            return new MeView(QuizRules.window(c.settings(), o, now), QuizRules.effectiveOpen(c.settings(), o),
                    QuizRules.effectiveClose(c.settings(), o), QuizRules.effectiveTimeLimit(c.settings(), o),
                    QuizRules.effectiveAttempts(c.settings(), o), mine.size(), c.gradeMethod(), c.maxPoints(), c.password() != null, best,
                    open, list);
        });
    }

    /**
     * Function: start
     *
     * Starts or resumes the student's attempt. Checks in the order of spec §7: student (403), visible item (404), writable course
     * (409), window (409 {@code QUIZ_NOT_OPEN}), attempts (409 {@code QUIZ_NO_ATTEMPTS_LEFT}) and password (403
     * {@code QUIZ_PASSWORD}; after 10 failures in a minute, 429 {@code RATE_LIMITED}: {@link QuizPasswordThrottle}); resuming the one in progress does not look at window, attempts or password again.
     */
    public Started start(UUID courseId, UUID itemId, String password) {
        Ctx ctx = access.requireAttempter(courseId);
        requireVisible(courseId, itemId);
        ctx.course().requireWritable();
        settleOverdue(itemId, ctx.userId());
        return tx.execute(s -> begin(ctx, itemId, password, false));
    }

    /** The staff preview ({@code course:update} or {@code assignment:grade}; everyone else, 404): no window, attempts or password. */
    public Started preview(UUID courseId, UUID itemId) {
        QuizAccess.Staff staff = access.requireStaff(courseId);
        materials.activityItem(courseId, itemId, ItemKind.QUIZ).orElseThrow(QuizInput::notFound);
        staff.course().requireWritable();
        settleOverdue(itemId, staff.userId());
        return tx.execute(s -> begin(new Ctx(staff.course(), staff.userId()), itemId, null, true));
    }

    /** The person's own attempt: in progress, with nothing from the answer key; submitted, the review. If it expired, it is submitted first. */
    public AttemptView get(UUID courseId, UUID itemId, UUID attemptId) {
        return tx.execute(s -> {
            Ctx ctx = access.requireCourse(courseId);
            Attempt a = owned(ctx, itemId, attemptId);
            Instant now = now();
            if (a.inProgress() && a.overdue(now)) a = lockAndFinish(a, now);
            return view(a, now);
        });
    }

    /**
     * Function: answer
     *
     * Saves a question's answer if {@code seq} is greater than the saved one; otherwise, 409 {@code QUIZ_STALE_ANSWER} with the current one.
     */
    public void answer(UUID courseId, UUID itemId, UUID attemptId, int position, JsonNode body) {
        QuizInput in = new QuizInput(body);
        Response response = null;
        if (in.requireObject("body")) {
            if (!in.has("response")) in.error("response", "required");
            else if (in.present("response")) response = parseResponse(in.node("response"), in);
            if (!in.present("seq")) in.error("seq", "required");
        }
        Integer seq = in.integer("seq", 1, Integer.MAX_VALUE);
        in.throwIfInvalid();
        Response given = response;
        QuestionRow stale = write(courseId, itemId, attemptId, (a, now) -> {
            QuestionRow q = store.question(a.id(), position).orElseThrow(QuizInput::notFound);
            Response bank;
            try {
                bank = AttemptKeys.toBank(q.optionOrder(), given);
            } catch (IllegalArgumentException e) {
                throw QuizInput.invalid("response", "invalid");
            }
            ResponseShape.problem(q.snapshot().type(), q.snapshot().data(), bank)
                    .ifPresent(reason -> { throw QuizInput.invalid("response", reason); });
            String raw = bank == null ? null : json.writerFor(Response.class).writeValueAsString(bank);
            if (store.saveAnswer(a.id(), position, raw, seq, now)) return null;
            return store.question(a.id(), position).orElseThrow();
        });
        if (stale != null) {
            Response current = stale.response() == null ? null
                    : AttemptKeys.toShown(stale.optionOrder(), json.readValue(stale.response(), Response.class));
            throw new DomainException(ErrorCode.QUIZ_STALE_ANSWER).withProperty("seq", stale.seq())
                    .withProperty("response", current == null ? null : json.readTree(json.writerFor(Response.class).writeValueAsString(current)));
        }
    }

    /** Flags or unflags a question for review. */
    public void flag(UUID courseId, UUID itemId, UUID attemptId, int position, JsonNode body) {
        QuizInput in = new QuizInput(body);
        if (in.requireObject("body") && !in.present("flagged")) in.error("flagged", "required");
        Boolean flagged = in.bool("flagged");
        in.throwIfInvalid();
        write(courseId, itemId, attemptId, (a, now) -> {
            if (!store.setFlag(a.id(), position, flagged)) throw QuizInput.notFound();
            return null;
        });
    }

    /**
     * Function: submit
     *
     * Submits the attempt with what was saved and grades it; idempotent: one already submitted returns its review, also in a read-only
     * course (retrying writes nothing).
     */
    public AttemptView submit(UUID courseId, UUID itemId, UUID attemptId) {
        return tx.execute(s -> {
            Ctx ctx = access.requireCourse(courseId);
            Attempt a = owned(ctx, itemId, attemptId);
            Instant now = now();
            if (!a.inProgress()) return view(a, now);
            ctx.course().requireWritable();
            return view(lockAndFinish(a, now), now);
        });
    }

    // ------------------------------------------------------------------ start

    private Started begin(Ctx ctx, UUID itemId, String password, boolean preview) {
        UUID courseId = ctx.course().id();
        UUID me = ctx.userId();
        if (!store.lockItemKeyShare(itemId)) throw QuizInput.notFound();
        Config c = quizzes.findForShare(itemId).filter(x -> x.courseId().equals(courseId)).orElseThrow(QuizInput::notFound);
        store.lockPerson(itemId, me);
        Instant now = now();
        Optional<Attempt> open = store.inProgressForUpdate(itemId, me);
        if (open.isPresent() && open.get().preview() == preview) return new Started(open.get().id(), false);
        // A preview never becomes a real attempt or the other way round (they share «one in progress per person»): a forgotten preview
        // (from when the person was staff) is submitted and does not count; a real attempt in progress is not touched from the preview. The 409 carries
        // its id so the screen can offer to open it (the person submits it themselves): without that nobody could close it from the interface.
        if (open.isPresent() && !open.get().preview()) {
            throw new DomainException(ErrorCode.CONFLICT).withProperty("attemptId", open.get().id());
        }
        if (open.isPresent()) finish(open.get(), now);

        QuizRules.Override o = preview ? null : override(itemId, me);
        if (!preview) {
            if (QuizRules.window(c.settings(), o, now) != Window.OPEN) throw new DomainException(ErrorCode.QUIZ_NOT_OPEN);
            Integer allowed = QuizRules.effectiveAttempts(c.settings(), o);
            if (allowed != null && store.attemptsOf(itemId, me, false).size() >= allowed) {
                throw new DomainException(ErrorCode.QUIZ_NO_ATTEMPTS_LEFT);
            }
            if (c.password() != null) {
                // Ten wrong passwords in a minute (that person, that quiz): 429 until it is released, even with the right one.
                UUID tenant = TenantContext.require();
                passwords.check(tenant, me, itemId);
                if (!QuizRules.passwordMatches(c.password(), password)) {
                    passwords.failed(tenant, me, itemId);
                    throw new DomainException(ErrorCode.QUIZ_PASSWORD);
                }
            }
        }
        List<NewQuestion> questions = layout(c, pickQuestions(itemId, me));
        if (questions.isEmpty()) throw new DomainException(ErrorCode.QUIZ_NOT_ENOUGH_QUESTIONS);
        Instant deadline = preview
                ? QuizRules.deadline(now, new QuizRules.Settings(null, null, c.timeLimitMinutes(), null), null)
                : QuizRules.deadline(now, c.settings(), o);
        UUID id = UUID.randomUUID();
        store.insert(new Attempt(id, itemId, courseId, me, store.nextNumber(itemId, me, preview), Attempt.IN_PROGRESS, preview, now,
                deadline, null, null, null), questions);
        return new Started(id, true);
    }

    /** A slot with its chosen question. */
    private record Placed(Slot slot, BankQuestion question) { }

    /** The question of each slot: fixed ones as they are and random ones with {@link QuestionPicker}; in structure order. */
    private List<Placed> pickQuestions(UUID itemId, UUID me) {
        List<Slot> slots = quizzes.slots(itemId).stream().map(QuizStore.SlotRow::slot).toList();
        Set<UUID> fixed = new LinkedHashSet<>();
        List<UUID> randomCategories = new ArrayList<>();
        for (Slot s : slots) {
            if (s.questionId() != null) fixed.add(s.questionId());
            else randomCategories.add(s.randomCategoryId());
        }
        List<UUID> drawn = picker.pick(randomCategories, store.randomCandidates(itemId, new HashSet<>(randomCategories)), fixed,
                randomCategories.isEmpty() ? Map.of() : store.seenCounts(itemId, me));
        Set<UUID> all = new HashSet<>(fixed);
        all.addAll(drawn);
        Map<UUID, BankQuestion> bank = store.bankQuestions(all);
        List<Placed> out = new ArrayList<>();
        int next = 0;
        for (Slot s : slots) {
            UUID q = s.questionId() != null ? s.questionId() : drawn.get(next++);
            out.add(new Placed(s, Optional.ofNullable(bank.get(q)).orElseThrow(() -> new IllegalStateException("Pregunta " + q))));
        }
        return out;
    }

    /**
     * Function: layout
     *
     * The order and pages of the attempt. Pages: {@code ALL} one; {@code EACH} one per question; {@code MANUAL} those of the structure
     * (renumbered from 1). Shuffling questions mixes within each page (with {@code EACH}, all of them), so manual breaks still
     * make sense. Each question stores its snapshot and the order of its options.
     */
    private List<NewQuestion> layout(Config c, List<Placed> placed) {
        List<List<Placed>> groups = new ArrayList<>();
        if ("MANUAL".equals(c.paging())) {
            TreeMap<Integer, List<Placed>> byPage = new TreeMap<>();
            placed.forEach(p -> byPage.computeIfAbsent(p.slot().page(), k -> new ArrayList<>()).add(p));
            groups.addAll(byPage.values());
        } else {
            groups.add(new ArrayList<>(placed));
        }
        List<NewQuestion> out = new ArrayList<>();
        for (int g = 0; g < groups.size(); g++) {
            List<Placed> group = groups.get(g);
            if (c.shuffleQuestions()) Collections.shuffle(group, random);
            for (Placed p : group) {
                int position = out.size();
                int page = switch (c.paging()) {
                    case "EACH" -> position + 1;
                    case "MANUAL" -> g + 1;
                    default -> 1;
                };
                BankQuestion q = p.question();
                out.add(new NewQuestion(position, page, p.slot().id(), q.id(), q.version(), q.snapshot(),
                        AttemptKeys.build(q.snapshot().data(), c.shuffleOptions(), random), p.slot().points()));
            }
        }
        return out;
    }

    // ------------------------------------------------------------------ submit

    /** In its own transaction: submits, with what was saved, the person's attempt in progress if it has already expired (before starting or resuming). */
    private void settleOverdue(UUID itemId, UUID userId) {
        tx.executeWithoutResult(s -> {
            if (!store.lockItemKeyShare(itemId)) return;
            Instant now = now();
            store.inProgressForUpdate(itemId, userId).filter(a -> a.overdue(now)).ifPresent(a -> finish(a, now));
        });
    }

    /**
     * Function: submitBySystem
     *
     * The automatic submission by the periodic task ({@link QuizJobs}), in its own transaction: locks item and attempt and, if it is
     * still in progress, submits it with what was saved as {@link #finish} (the deadline as the submission time if it expired; a preview with no events).
     * No permissions or {@code requireWritable}: this way the attempts of a read-only course are also submitted (spec §7). Returns whether
     * it submitted it (false if it no longer exists or was already submitted: idempotent).
     */
    boolean submitBySystem(UUID attemptId, Instant now) {
        return Boolean.TRUE.equals(tx.execute(s -> {
            Optional<Attempt> found = store.find(attemptId);
            if (found.isEmpty() || !store.lockItemKeyShare(found.get().itemId())) return false;
            Optional<Attempt> locked = store.findForUpdate(attemptId).filter(Attempt::inProgress);
            locked.ifPresent(a -> finish(a, now));
            return locked.isPresent();
        }));
    }

    /** Locks (item, then attempt) and, if it is still in progress, submits it; returns the attempt as it ends up. */
    private Attempt lockAndFinish(Attempt a, Instant now) {
        if (!store.lockItemKeyShare(a.itemId())) throw QuizInput.notFound();
        Attempt locked = store.findForUpdate(a.id()).orElseThrow(QuizInput::notFound);
        if (!locked.inProgress()) return locked;
        finish(locked, now);
        return store.find(a.id()).orElseThrow();
    }

    /**
     * Function: finish
     *
     * Grades with {@link Graders} and leaves the attempt {@code GRADED}, or {@code NEEDS_GRADING} if it has essays. Each question's points
     * are its fraction times its score. If it is not a preview: completes the item in progress tracking and publishes {@link QuizAttemptSubmitted}
     * (and {@link QuizGradeChanged} if it ends up graded). The caller already has the attempt locked and in progress.
     */
    private void finish(Attempt a, Instant now) {
        Instant at = a.overdue(now) ? a.deadlineAt() : now;
        BigDecimal raw = BigDecimal.ZERO;
        BigDecimal max = BigDecimal.ZERO;
        boolean manual = false;
        for (QuestionRow r : store.questions(a.id())) {
            QuestionType type = r.snapshot().type();
            if (type == QuestionType.DESCRIPTION) continue;
            max = max.add(r.pointsMax());
            Optional<BigDecimal> fraction = Graders.fraction(type, r.snapshot().data(), readResponse(r.response()));
            if (fraction.isEmpty()) {
                manual = true;
                continue;
            }
            BigDecimal points = fraction.get().multiply(r.pointsMax()).setScale(4, RoundingMode.HALF_UP);
            store.grade(r.id(), fraction.get(), points);
            raw = raw.add(points);
        }
        String state = manual ? Attempt.NEEDS_GRADING : Attempt.GRADED;
        store.finish(a.id(), state, at, raw, max);
        if (a.preview()) return;
        progress.activityParticipated(a.userId(), a.courseId(), a.itemId());
        events.publishEvent(new QuizAttemptSubmitted(a.courseId(), a.itemId(), a.userId(), a.id(), at));
        if (!manual) events.publishEvent(new QuizGradeChanged(a.courseId(), a.itemId(), a.userId(), at));
    }

    // ------------------------------------------------------------------ writes on an attempt in progress

    @FunctionalInterface
    private interface Write<T> { T apply(Attempt locked, Instant now); }

    /**
     * Function: write
     *
     * A write by the owner on their attempt in progress: owner (404), writable course (409), locks, and if it is no longer in progress or has expired
     * (in that case it submits it, and the submission is committed), 409 {@code QUIZ_ATTEMPT_CLOSED} after the transaction.
     */
    private <T> T write(UUID courseId, UUID itemId, UUID attemptId, Write<T> work) {
        record Result<T>(boolean closed, T value) { }
        Result<T> r = tx.execute(s -> {
            Ctx ctx = access.requireCourse(courseId);
            owned(ctx, itemId, attemptId);
            ctx.course().requireWritable();
            if (!store.lockItemKeyShare(itemId)) throw QuizInput.notFound();
            Attempt a = store.findForUpdate(attemptId).orElseThrow(QuizInput::notFound);
            if (!a.inProgress()) return new Result<T>(true, null);
            Instant now = now();
            if (a.overdue(now)) {
                finish(a, now);
                return new Result<T>(true, null);
            }
            return new Result<>(false, work.apply(a, now));
        });
        if (r.closed()) throw new DomainException(ErrorCode.QUIZ_ATTEMPT_CLOSED);
        return r.value();
    }

    // ------------------------------------------------------------------ helpers

    private AttemptView view(Attempt a, Instant now) {
        Config c = quizzes.find(a.itemId()).orElseThrow(QuizInput::notFound);
        Shown shown = a.preview() ? Shown.ALL : ReviewPolicy.shown(c.review(), closed(c, override(a.itemId(), a.userId()), now));
        return views.of(a, store.questions(a.id()), shown, c.maxPoints(), now);
    }

    /** The asker's attempt, of this quiz and course; otherwise, 404 (it does not reveal that it exists). */
    private Attempt owned(Ctx ctx, UUID itemId, UUID attemptId) {
        return store.find(attemptId).filter(a -> a.courseId().equals(ctx.course().id()) && a.itemId().equals(itemId)
                && a.userId().equals(ctx.userId())).orElseThrow(QuizInput::notFound);
    }

    private void requireVisible(UUID courseId, UUID itemId) {
        materials.activityItem(courseId, itemId, ItemKind.QUIZ).filter(ActivityItemView::visibleToCurrentUser)
                .orElseThrow(QuizInput::notFound);
    }

    private Config config(UUID courseId, UUID itemId) {
        return quizzes.find(itemId).filter(c -> c.courseId().equals(courseId)).orElseThrow(QuizInput::notFound);
    }

    private QuizRules.Override override(UUID itemId, UUID userId) {
        return quizzes.override(itemId, userId).map(QuizStore.OverrideRow::toRule).orElse(null);
    }

    /** Has the person's effective closing already passed? */
    private static boolean closed(Config c, QuizRules.Override o, Instant now) {
        return QuizRules.window(c.settings(), o, now) == Window.CLOSED;
    }

    private Response parseResponse(JsonNode node, QuizInput in) {
        try {
            return json.treeToValue(node, Response.class);
        } catch (JacksonException | IllegalArgumentException e) {
            return in.error("response", "invalid");
        }
    }

    private Response readResponse(String raw) {
        return raw == null ? null : json.readValue(raw, Response.class);
    }

    private static Instant now() { return Instant.now().truncatedTo(ChronoUnit.MICROS); }
}
