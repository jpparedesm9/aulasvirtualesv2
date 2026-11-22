package cloud.aulasvirtuales.lms.quiz.internal;

import cloud.aulasvirtuales.lms.grading.AttemptGrades;
import cloud.aulasvirtuales.lms.enrollment.CourseGroups;
import cloud.aulasvirtuales.lms.identity.UserAccount;
import cloud.aulasvirtuales.lms.identity.UserAccounts;
import cloud.aulasvirtuales.lms.quiz.internal.AttemptStore.Attempt;
import cloud.aulasvirtuales.lms.quiz.internal.AttemptStore.QuestionRow;
import cloud.aulasvirtuales.lms.quiz.internal.AttemptViews.AttemptView;
import cloud.aulasvirtuales.lms.quiz.internal.QuizAccess.Ctx;
import cloud.aulasvirtuales.lms.quiz.internal.QuizRules.Window;
import cloud.aulasvirtuales.lms.quiz.internal.QuizStore.Config;
import cloud.aulasvirtuales.lms.quiz.internal.ReviewPolicy.Shown;
import cloud.aulasvirtuales.lms.quiz.internal.grading.QuestionData;
import cloud.aulasvirtuales.lms.quiz.internal.grading.QuestionType;
import cloud.aulasvirtuales.lms.quiz.internal.grading.Response;
import cloud.aulasvirtuales.lms.shared.i18n.Messages;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

/**
 * Class: QuizReportService
 *
 * The staff report (spec §8; {@code assignment:grade}, per parallel): the attempts table, the full view of an attempt, what is still
 * to be graded and the percentage of correct answers per question. Only real attempts (never preview ones) of students the viewer
 * sees ({@link QuizAccess#visibleStudents}): the attempt of a person in another parallel answers 404, as if it did not exist.
 * Grades go unrounded ({@link AttemptGrades}); they are rounded when displayed.
 */
@Service
public class QuizReportService {

    static final int DEFAULT_LIMIT = 50;
    static final int MAX_LIMIT = 100;
    private static final int ACCOUNT_BATCH = 500;
    private static final List<String> STATES = List.of(Attempt.IN_PROGRESS, Attempt.NEEDS_GRADING, Attempt.GRADED);

    /** A table row. {@code durationSeconds} and {@code grade}: only when submitted and graded, respectively. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record AttemptRow(UUID attemptId, UUID userId, String name, int number, String state, Instant startedAt, Long durationSeconds,
                             BigDecimal grade) { }

    /** A page of the table; null {@code nextCursor}: there are no more. */
    public record AttemptPage(List<AttemptRow> items, String nextCursor) { }

    /**
     * An answer to grade by hand, with what the grader needs to display it: the statement, the essay guide
     * ({@code graderInfoMd}) and the saved answer in the bank's form ({@code response}), which is read with {@code options} (from the attempt's
     * snapshot): multiple choice, {@code chosen.optionIds} are ids of {@code options}; ordering, {@code ordered.itemIds} are ids of
     * {@code options} (the elements) in the order the person gave; matching, {@code matched.pairIdToAnswer} goes from the id of a
     * statement in {@code options} to the text of the chosen answer; true/false, short answer, numeric and essay do not need
     * {@code options}.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record ToGrade(UUID attemptId, UUID userId, String name, int number, int position, UUID questionId, String questionName,
                          QuestionType type, String textMd, String graderInfoMd, List<OptionText> options, BigDecimal pointsMax,
                          Response response, BigDecimal points, String comment, boolean manual) { }

    /** An option, an ordering element or a matching statement from the snapshot, with its bank id. */
    public record OptionText(String id, String text) { }

    /** How many times an option was chosen (by its bank id) in the submitted answers. */
    public record OptionStat(String optionId, String text, int chosen) { }

    /**
     * A bank question used in the quiz. {@code position}: its slot (the first, if it came up in several; with no slot, the
     * attempt's position), not each student's shuffled position; {@code answered}: the
     * non-empty answers; {@code meanFraction}: the mean fraction of those that have a fraction (null if none); {@code options}: in
     * multiple choice.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record QuestionStat(int position, UUID questionId, String name, QuestionType type, int answered, BigDecimal meanFraction,
                               List<OptionStat> options) { }

    /** A visible student with their name, email and the name sort key. */
    record Person(UUID id, String name, String email, String key) { }

    /** The real attempts the asker sees, by (name, person, number), with their people. */
    record Visible(Ctx ctx, Config config, List<Attempt> attempts, Map<UUID, Person> people) {

        List<UUID> ids() { return attempts.stream().map(Attempt::id).toList(); }
    }

    private final QuizAccess access;
    private final QuizStore quizzes;
    private final AttemptStore store;
    private final AttemptViews views;
    private final UserAccounts accounts;
    private final Messages messages;
    private final ObjectMapper json;

    QuizReportService(QuizAccess access, QuizStore quizzes, AttemptStore store, AttemptViews views, UserAccounts accounts, Messages messages,
                      ObjectMapper json) {
        this.access = access;
        this.quizzes = quizzes;
        this.store = store;
        this.views = views;
        this.accounts = accounts;
        this.messages = messages;
        this.json = json;
    }

    // ------------------------------------------------------------------ reads

    /**
     * The attempts table. {@code group}: absent, {@code none} or a parallel; {@code state}: IN_PROGRESS, NEEDS_GRADING or GRADED;
     * {@code cursor}: the {@code nextCursor} of the previous page. An invalid state or cursor ⇒ 422.
     */
    @Transactional(readOnly = true)
    public AttemptPage attempts(UUID courseId, UUID itemId, String group, String state, String cursor, Integer limit) {
        Ctx ctx = access.requireGrade(courseId);
        UUID wanted = CourseGroups.parseGroup(group);
        if (state != null && !state.isBlank() && !STATES.contains(state)) throw QuizInput.invalid("state", "invalid");
        Cursor after = cursor == null || cursor.isBlank() ? null : Cursor.decode(cursor);
        int size = limit == null ? DEFAULT_LIMIT : Math.clamp(limit, 1, MAX_LIMIT);
        Visible v = visible(ctx, itemId, wanted);
        List<AttemptRow> rows = new ArrayList<>();
        Cursor last = null;
        boolean more = false;
        for (Attempt a : v.attempts()) {
            if (state != null && !state.isBlank() && !state.equals(a.state())) continue;
            Person p = v.people().get(a.userId());
            Cursor here = new Cursor(p.key(), a.userId(), a.number());
            if (after != null && here.compareTo(after) <= 0) continue;
            if (rows.size() == size) {
                more = true;
                break;
            }
            rows.add(row(a, p, v.config()));
            last = here;
        }
        return new AttemptPage(List.copyOf(rows), more ? last.encode() : null);
    }

    /** The full view of an attempt for staff: everything in the review ({@link Shown#ALL}). */
    @Transactional(readOnly = true)
    public AttemptView attempt(UUID courseId, UUID itemId, UUID attemptId) {
        Ctx ctx = access.requireGrade(courseId);
        Config c = config(courseId, itemId);
        return staffView(visibleAttempt(ctx, itemId, attemptId), c);
    }

    /**
     * What remains to be graded: with no filter, the pending essays of the attempts to be graded; with {@code position}, all the
     * answers at that position in the submitted attempts; with {@code questionId}, all the answers to that bank question in the
     * submitted attempts, at the position it fell to each one (with random slots, the same question comes up in different positions).
     * The last two serve to review or hand-correct an automatic question; together ⇒ 422 {@code questionId=invalid}.
     */
    @Transactional(readOnly = true)
    public List<ToGrade> toGrade(UUID courseId, UUID itemId, Integer position, UUID questionId) {
        Ctx ctx = access.requireGrade(courseId);
        if (position != null && questionId != null) throw QuizInput.invalid("questionId", "invalid");
        Visible v = visible(ctx, itemId, null);
        boolean pending = position == null && questionId == null;
        List<Attempt> attempts = v.attempts().stream()
                .filter(a -> pending ? Attempt.NEEDS_GRADING.equals(a.state()) : !a.inProgress()).toList();
        List<UUID> ids = attempts.stream().map(Attempt::id).toList();
        Map<UUID, List<QuestionRow>> rows = pending ? store.pendingEssays(ids)
                : questionId != null ? store.questionsOf(ids, questionId) : store.questionsAt(ids, position);
        List<ToGrade> out = new ArrayList<>();
        for (Attempt a : attempts) {
            Person p = v.people().get(a.userId());
            for (QuestionRow r : rows.getOrDefault(a.id(), List.of())) {
                if (r.snapshot().type() == QuestionType.DESCRIPTION) continue;
                String graderInfo = r.snapshot().data() instanceof QuestionData.Essay e ? e.graderInfoMd() : null;
                out.add(new ToGrade(a.id(), a.userId(), p.name(), a.number(), r.position(), r.questionId(), r.snapshot().name(),
                        r.snapshot().type(), r.snapshot().textMd(), graderInfo, optionTexts(r.snapshot().data()), r.pointsMax(), response(r),
                        r.points(), r.comment(), r.manual()));
            }
        }
        return out;
    }

    /**
     * The success rate per bank question over the submitted attempts (with random slots, one row per question used), by first position and
     * name. In multiple choice, how many chose each option: by its bank id, with the text from the most recent snapshot.
     */
    @Transactional(readOnly = true)
    public List<QuestionStat> stats(UUID courseId, UUID itemId) {
        Ctx ctx = access.requireGrade(courseId);
        Visible v = visible(ctx, itemId, null);
        List<UUID> submitted = v.attempts().stream().filter(a -> !a.inProgress()).map(Attempt::id).toList();
        Map<UUID, List<QuestionRow>> byQuestion = new LinkedHashMap<>();
        for (List<QuestionRow> rows : store.questionsOf(submitted).values()) {
            for (QuestionRow r : rows) {
                if (r.snapshot().type() != QuestionType.DESCRIPTION) byQuestion.computeIfAbsent(r.questionId(), k -> new ArrayList<>()).add(r);
            }
        }
        Map<UUID, Integer> slotPositions = store.slotPositions(submitted);
        List<QuestionStat> out = new ArrayList<>();
        byQuestion.forEach((questionId, rows) -> out.add(stat(questionId, rows, slotPositions)));
        out.sort(Comparator.comparingInt(QuestionStat::position).thenComparing(QuestionStat::name).thenComparing(s -> s.questionId().toString()));
        return out;
    }

    /** The options, elements or statements from the snapshot with their bank id; null for the types that have none. */
    private static List<OptionText> optionTexts(QuestionData data) {
        return switch (data) {
            case QuestionData.Choice c -> c.options().stream().map(o -> new OptionText(o.id(), o.text())).toList();
            case QuestionData.Ordering o -> o.items().stream().map(i -> new OptionText(i.id(), i.text())).toList();
            case QuestionData.Matching m -> m.pairs().stream().map(pr -> new OptionText(pr.id(), pr.prompt())).toList();
            case null, default -> null;
        };
    }

    /** {@code slotPositions}: the slot of each row (with shuffling, the attempt's position changes from one student to another). */
    private QuestionStat stat(UUID questionId, List<QuestionRow> rows, Map<UUID, Integer> slotPositions) {
        List<QuestionRow> newestFirst = rows.stream().sorted(Comparator.comparingInt(QuestionRow::questionVersion).reversed()).toList();
        QuestionRow latest = newestFirst.getFirst();
        int position = rows.stream().mapToInt(r -> slotPositions.getOrDefault(r.id(), r.position())).min().orElseThrow();
        List<Response> responses = rows.stream().map(this::response).toList();
        int answered = (int) responses.stream().filter(r -> r != null).count();
        List<BigDecimal> fractions = rows.stream().map(QuestionRow::fraction).filter(f -> f != null).toList();
        BigDecimal mean = fractions.isEmpty() ? null : fractions.stream().reduce(BigDecimal.ZERO, BigDecimal::add)
                .divide(BigDecimal.valueOf(fractions.size()), AttemptGrades.SCALE, RoundingMode.HALF_UP);
        List<OptionStat> options = null;
        if (latest.snapshot().data() instanceof QuestionData.Choice) {
            Map<String, String> textById = new LinkedHashMap<>();
            for (QuestionRow r : newestFirst) {
                if (r.snapshot().data() instanceof QuestionData.Choice c) c.options().forEach(o -> textById.putIfAbsent(o.id(), o.text()));
            }
            Map<String, Integer> chosen = new HashMap<>();
            for (Response r : responses) {
                if (r instanceof Response.Chosen c && c.optionIds() != null) c.optionIds().forEach(id -> chosen.merge(id, 1, Integer::sum));
            }
            options = textById.entrySet().stream()
                    .map(e -> new OptionStat(e.getKey(), e.getValue(), chosen.getOrDefault(e.getKey(), 0))).toList();
        }
        return new QuestionStat(position, questionId, latest.snapshot().name(), latest.snapshot().type(), answered, mean, options);
    }

    // ------------------------------------------------------------------ for grading, regrading and the CSV

    /** The course's quiz; otherwise, 404. */
    Config config(UUID courseId, UUID itemId) {
        return quizzes.find(itemId).filter(c -> c.courseId().equals(courseId)).orElseThrow(QuizInput::notFound);
    }

    /** The real attempts of the students the asker sees ({@code group}: as in {@link QuizAccess#inGroup}), ordered. */
    Visible visible(Ctx ctx, UUID itemId, UUID group) {
        UUID courseId = ctx.course().id();
        Config c = config(courseId, itemId);
        List<Attempt> all = store.realAttempts(itemId);
        Set<UUID> users = all.stream().map(Attempt::userId).collect(Collectors.toCollection(LinkedHashSet::new));
        Set<UUID> shown = access.inGroup(courseId, access.visibleStudents(ctx.userId(), courseId, users), group);
        Map<UUID, Person> people = people(shown);
        List<Attempt> attempts = all.stream().filter(a -> shown.contains(a.userId()))
                .sorted(Comparator.comparing((Attempt a) -> people.get(a.userId()).key()).thenComparing(a -> a.userId().toString())
                        .thenComparingInt(Attempt::number))
                .toList();
        return new Visible(ctx, c, attempts, people);
    }

    /** A real attempt of this quiz by a student the asker sees; otherwise, 404 (it does not reveal that it exists). */
    Attempt visibleAttempt(Ctx ctx, UUID itemId, UUID attemptId) {
        UUID courseId = ctx.course().id();
        return store.find(attemptId)
                .filter(a -> a.courseId().equals(courseId) && a.itemId().equals(itemId) && !a.preview())
                .filter(a -> access.visibleStudents(ctx.userId(), courseId, Set.of(a.userId())).contains(a.userId()))
                .orElseThrow(QuizInput::notFound);
    }

    AttemptView staffView(Attempt a, Config c) {
        return views.of(a, store.questions(a.id()), Shown.ALL, c.maxPoints(), now());
    }

    /** Does the person already see their grade? (the review of their moment: before or after their effective closing). So as not to announce a hidden grade. */
    boolean marksShown(Config c, UUID userId, Instant now) {
        QuizRules.Override o = quizzes.override(c.itemId(), userId).map(QuizStore.OverrideRow::toRule).orElse(null);
        return ReviewPolicy.shown(c.review(), QuizRules.window(c.settings(), o, now) == Window.CLOSED).marks();
    }

    AttemptRow row(Attempt a, Person p, Config c) {
        Long duration = a.submittedAt() == null ? null : Duration.between(a.startedAt(), a.submittedAt()).toSeconds();
        BigDecimal grade = Attempt.GRADED.equals(a.state()) ? AttemptGrades.attemptGrade(a.rawPoints(), a.rawMax(), c.maxPoints()) : null;
        return new AttemptRow(a.id(), a.userId(), p.name(), a.number(), a.state(), a.startedAt(), duration, grade);
    }

    Response response(QuestionRow r) {
        return r.response() == null ? null : json.readValue(r.response(), Response.class);
    }

    static Instant now() { return Instant.now().truncatedTo(ChronoUnit.MICROS); }

    private Map<UUID, Person> people(Set<UUID> ids) {
        List<UUID> list = List.copyOf(ids);
        Map<UUID, UserAccount> byId = new HashMap<>();
        for (int i = 0; i < list.size(); i += ACCOUNT_BATCH) {
            for (UserAccount a : accounts.findAllById(list.subList(i, Math.min(list.size(), i + ACCOUNT_BATCH)))) byId.put(a.id(), a);
        }
        String deleted = messages.get("quiz.results.deleted-user");
        Map<UUID, Person> out = new HashMap<>();
        for (UUID id : list) {
            UserAccount a = byId.get(id);
            String name = a == null || a.displayName() == null || a.displayName().isBlank() ? deleted : a.displayName();
            out.put(id, new Person(id, name, a == null ? null : a.email(), nameKey(name)));
        }
        return out;
    }

    /** Without accents or capitals, with spaces collapsed and length-capped: the alphabetical order the teacher sees. */
    static String nameKey(String name) {
        String flat = Normalizer.normalize(name, Normalizer.Form.NFD).replaceAll("\\p{M}+", "").toLowerCase(Locale.ROOT)
                .replaceAll("\\s+", " ").strip();
        return flat.length() <= Cursor.MAX_KEY ? flat : flat.substring(0, Cursor.MAX_KEY);
    }

    /** Opaque position (base64url) in the table: {@code name|person|number}; any other input ⇒ 422 {@code cursor=invalid}. */
    record Cursor(String key, UUID userId, int number) implements Comparable<Cursor> {

        static final int MAX_KEY = 1000;

        @Override
        public int compareTo(Cursor o) {
            int cmp = key.compareTo(o.key);
            if (cmp == 0) cmp = userId.toString().compareTo(o.userId.toString());
            return cmp != 0 ? cmp : Integer.compare(number, o.number);
        }

        String encode() {
            String k = Base64.getUrlEncoder().withoutPadding().encodeToString(key.getBytes(StandardCharsets.UTF_8));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(("Q|" + k + "|" + userId + "|" + number).getBytes(StandardCharsets.UTF_8));
        }

        static Cursor decode(String raw) {
            try {
                String[] p = new String(Base64.getUrlDecoder().decode(raw), StandardCharsets.UTF_8).split("\\|", -1);
                if (p.length != 4 || !"Q".equals(p[0])) throw new IllegalArgumentException();
                String k = new String(Base64.getUrlDecoder().decode(p[1]), StandardCharsets.UTF_8);
                if (k.length() > MAX_KEY) throw new IllegalArgumentException();
                return new Cursor(k, UUID.fromString(p[2]), Integer.parseInt(p[3]));
            } catch (RuntimeException e) {
                throw QuizInput.invalid("cursor", "invalid");
            }
        }
    }
}
