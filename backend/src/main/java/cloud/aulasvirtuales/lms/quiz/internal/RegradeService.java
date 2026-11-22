package cloud.aulasvirtuales.lms.quiz.internal;

import cloud.aulasvirtuales.lms.quiz.internal.AttemptStore.Attempt;
import cloud.aulasvirtuales.lms.quiz.internal.AttemptStore.QuestionRow;
import cloud.aulasvirtuales.lms.quiz.internal.ManualGradingService.GradeState;
import cloud.aulasvirtuales.lms.quiz.internal.QuizAccess.Ctx;
import cloud.aulasvirtuales.lms.quiz.internal.QuizStore.Config;
import cloud.aulasvirtuales.lms.quiz.internal.grading.Graders;
import cloud.aulasvirtuales.lms.quiz.internal.grading.QuestionData;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Class: RegradeService
 *
 * Regrading a question from the bank in a quiz (spec §8; {@code course:update}): it re-marks with {@link Graders} the stored answers (in
 * the bank's shape) of the real attempts already submitted, using the question's current version.
 *
 *   - Only if it is compatible with each attempt's snapshot: the same type ({@code typeChanged}) and the same set of option, pair or
 *       element {@code id}s and, in matching, the same answer texts ({@code optionsChanged}; {@link #shape}); otherwise
 *       409 {@code QUIZ_REGRADE_INCOMPATIBLE} with {@code reason}. If the type changed in some snapshots and the options in others,
 *       {@code typeChanged} wins, whatever the order of the attempts.
 *   - An answer graded by hand ({@code manual}) does not change, nor does its snapshot: the preview counts it separately.
 *   - On apply, it replaces {@code data} in the snapshot of the others (with {@code question_version}, the version it comes from), stores
 *       the new marking, writes the {@code REGRADE} history of each question whose marking changes (fraction or points) and, for
 *       each person whose quiz grade changes, publishes {@code QuizGradeChanged} and notifies {@code quiz.graded}
 *       ({@link QuizGradeUpdates}).
 *
 * The preview writes nothing. Locks like the attempt: {@code course_item FOR KEY SHARE} and then the attempts {@code FOR UPDATE}
 * in id order.
 */
@Service
public class RegradeService {

    /** The effect, counted by attempts: they change ({@code up} go up, {@code down} go down) and they do not change because they are graded by hand. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Summary(int changed, int up, int down, int unchangedManual, Incompatible incompatible) { }

    /** {@code reason}: {@code typeChanged} or {@code optionsChanged}. */
    public record Incompatible(String reason) { }

    /** The new marking of a non-manual question of an attempt (fraction and points null: the type is not marked automatically). */
    private record Regraded(QuestionRow row, BigDecimal fraction, BigDecimal points) {

        /** The marking changes: the fraction or the points (a new fraction with the same points at 4 decimals also counts). */
        boolean changed() { return differ(row.fraction(), fraction) || differ(row.points(), points); }

        private static boolean differ(BigDecimal a, BigDecimal b) { return a == null ? b != null : b == null || a.compareTo(b) != 0; }
    }

    /** What would happen: the markings per attempt, the summary and, if it cannot be done, why. */
    private record Plan(Map<Attempt, List<Regraded>> byAttempt, Summary summary, String incompatible) { }

    private final QuizAccess access;
    private final QuizReportService report;
    private final AttemptStore store;
    private final BankStore bank;
    private final QuizGradeUpdates grades;
    private final ObjectMapper json;

    RegradeService(QuizAccess access, QuizReportService report, AttemptStore store, BankStore bank, QuizGradeUpdates grades,
                   ObjectMapper json) {
        this.access = access;
        this.report = report;
        this.store = store;
        this.bank = bank;
        this.grades = grades;
        this.json = json;
    }

    /**
     * Function: preview
     *
     * {@code {questionId}}: what would change, without writing anything; if it is incompatible, the summary at zero with {@code incompatible}.
     */
    @Transactional(readOnly = true)
    public Summary preview(UUID courseId, UUID itemId, JsonNode body) {
        access.requireEdit(courseId);
        report.config(courseId, itemId);
        BankStore.Question q = target(courseId, body);
        List<UUID> ids = store.submittedWithQuestion(itemId, q.id());
        return plan(q, store.attempts(ids, false), store.questionsOf(ids, q.id())).summary();
    }

    /**
     * Function: apply
     *
     * {@code {questionId}}: regrades and returns the summary of what changed.
     */
    @Transactional
    public Summary apply(UUID courseId, UUID itemId, JsonNode body) {
        Ctx ctx = access.requireEdit(courseId);
        Config c = report.config(courseId, itemId);
        BankStore.Question q = target(courseId, body);
        ctx.course().requireWritable();
        if (!store.lockItemKeyShare(itemId)) throw QuizInput.notFound();
        List<Attempt> locked = store.attempts(store.submittedWithQuestion(itemId, q.id()), true);
        List<UUID> ids = locked.stream().map(Attempt::id).toList();
        Plan plan = plan(q, locked, store.questionsOf(ids, q.id()));
        if (plan.incompatible() != null) {
            throw new DomainException(ErrorCode.QUIZ_REGRADE_INCOMPATIBLE).withProperty("reason", plan.incompatible());
        }

        Set<UUID> touchedUsers = plan.byAttempt().entrySet().stream().filter(e -> e.getValue().stream().anyMatch(Regraded::changed))
                .map(e -> e.getKey().userId()).collect(Collectors.toCollection(LinkedHashSet::new));
        Map<UUID, Optional<BigDecimal>> before = new LinkedHashMap<>();
        for (UUID u : touchedUsers) before.put(u, grades.current(c, u));

        Instant now = QuizReportService.now();
        String data = json.writerFor(QuestionData.class).writeValueAsString(q.data());
        plan.byAttempt().forEach((a, regraded) -> {
            boolean any = false;
            for (Regraded r : regraded) {
                boolean changed = r.changed();
                store.regrade(r.row().id(), data, q.version(), r.fraction(), r.points(), changed ? now : null);
                if (!changed) continue;
                any = true;
                store.history(r.row().id(), a.id(), json.writeValueAsString(GradeState.of(r.row())),
                        json.writeValueAsString(new GradeState(r.fraction(), r.points(), r.row().comment(), false)), "REGRADE",
                        ctx.userId(), now);
            }
            if (any) store.updateResult(a.id(), a.state(), QuizGrades.rawPoints(store.questions(a.id())));
        });

        for (UUID u : touchedUsers) grades.publishIfChanged(c, u, before.get(u), ctx.userId(), now);
        return plan.summary();
    }

    // ------------------------------------------------------------------ helpers

    /** The bank question of the course (archived or not) from the {@code {questionId}} body; 422 if missing or not an id, 404 if not the course's. */
    private BankStore.Question target(UUID courseId, JsonNode body) {
        QuizInput in = new QuizInput(body);
        if (in.requireObject("body") && !in.present("questionId")) in.error("questionId", "required");
        UUID id = in.uuid("questionId");
        in.throwIfInvalid();
        return bank.question(id).filter(q -> q.courseId().equals(courseId)).orElseThrow(QuizInput::notFound);
    }

    private Plan plan(BankStore.Question q, List<Attempt> attempts, Map<UUID, List<QuestionRow>> rows) {
        Object shape = shape(q.data());
        String incompatible = null;
        Map<Attempt, List<Regraded>> byAttempt = new LinkedHashMap<>();
        int changed = 0;
        int up = 0;
        int down = 0;
        int manual = 0;
        for (Attempt a : attempts) {
            List<QuestionRow> mine = rows.getOrDefault(a.id(), List.of());
            for (QuestionRow r : mine) {
                if (r.snapshot().type() != q.type()) incompatible = "typeChanged";
                else if (incompatible == null && !shape(r.snapshot().data()).equals(shape)) incompatible = "optionsChanged";
            }
            if (incompatible != null) continue;
            List<Regraded> regraded = new ArrayList<>();
            BigDecimal delta = BigDecimal.ZERO;
            boolean manualHere = false;
            for (QuestionRow r : mine) {
                if (r.manual()) {
                    manualHere = true;
                    continue;
                }
                Regraded g = regrade(q, r);
                regraded.add(g);
                if (g.changed()) delta = delta.add(nz(g.points())).subtract(nz(r.points()));
            }
            byAttempt.put(a, regraded);
            if (regraded.stream().anyMatch(Regraded::changed)) {
                changed++;
                if (delta.signum() > 0) up++;
                else if (delta.signum() < 0) down++;
            } else if (manualHere) {
                manual++;
            }
        }
        if (incompatible != null) return new Plan(Map.of(), new Summary(0, 0, 0, 0, new Incompatible(incompatible)), incompatible);
        return new Plan(byAttempt, new Summary(changed, up, down, manual, null), null);
    }

    /** The marking with the new data; an essay or an informational text keeps its own (the snapshot is updated all the same). */
    private Regraded regrade(BankStore.Question q, QuestionRow r) {
        Optional<BigDecimal> fraction = Graders.fraction(q.type(), q.data(), report.response(r));
        if (fraction.isEmpty()) return new Regraded(r, r.fraction(), r.points());
        return new Regraded(r, fraction.get(), fraction.get().multiply(r.pointsMax()).setScale(4, RoundingMode.HALF_UP));
    }

    /**
     * Function: shape
     *
     * What must be preserved so that the stored answers keep meaning the same: the option, pair or element {@code id}s; in matching, also
     * the answer texts (of the pairs and the distractors, without edge whitespace, with their repetitions), because the stored answer is
     * "pair id → chosen text" and correcting a text would make it incorrect. Empty for the types without options.
     */
    static Object shape(QuestionData data) {
        return switch (data) {
            case QuestionData.Choice c -> c.options().stream().map(QuestionData.Choice.Option::id).collect(Collectors.toSet());
            case QuestionData.Matching m -> {
                List<String> answers = new ArrayList<>();
                m.pairs().forEach(p -> answers.add(p.answer() == null ? "" : p.answer().strip()));
                if (m.distractors() != null) m.distractors().forEach(d -> answers.add(d == null ? "" : d.strip()));
                answers.sort(null);
                yield List.of(m.pairs().stream().map(QuestionData.Matching.Pair::id).collect(Collectors.toSet()), answers);
            }
            case QuestionData.Ordering o -> o.items().stream().map(QuestionData.Ordering.OrderItem::id).collect(Collectors.toSet());
            case null, default -> Set.of();
        };
    }

    private static BigDecimal nz(BigDecimal v) { return v == null ? BigDecimal.ZERO : v; }
}
