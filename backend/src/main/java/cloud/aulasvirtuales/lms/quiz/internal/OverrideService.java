package cloud.aulasvirtuales.lms.quiz.internal;

import cloud.aulasvirtuales.lms.identity.UserAccount;
import cloud.aulasvirtuales.lms.identity.UserAccounts;
import cloud.aulasvirtuales.lms.quiz.internal.QuizStore.Config;
import cloud.aulasvirtuales.lms.quiz.internal.QuizStore.OverrideRow;
import java.time.Instant;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;

/**
 * Class: OverrideService
 *
 * Per-student exceptions (spec §8): own opening, closing, time and attempts; each null field is inherited from the quiz
 * ({@link QuizRules}). Everything requires {@code course:update} (403) and only reaches the course's students that the caller sees
 * ({@code CourseGroups}): a person the caller does not see, or who is not a student, answers 404 just like one who does not exist. Creating or changing also
 * requires a current enrollment; reading and removing also reach the exception of someone who no longer has one. Writes require a course that
 * accepts writes (409).
 */
@Service
public class OverrideService {

    /** A person's exception; {@code displayName} null if the account no longer exists. */
    public record OverrideView(UUID userId, String displayName, Instant openAt, Instant closeAt, Integer timeLimitMinutes,
                               Integer maxAttempts) { }

    private final QuizAccess access;
    private final QuizService quizzes;
    private final QuizStore store;
    private final UserAccounts accounts;

    OverrideService(QuizAccess access, QuizService quizzes, QuizStore store, UserAccounts accounts) {
        this.access = access;
        this.quizzes = quizzes;
        this.store = store;
        this.accounts = accounts;
    }

    /** The quiz's exceptions for the people the caller sees, by name. */
    @Transactional(readOnly = true)
    public List<OverrideView> list(UUID courseId, UUID itemId) {
        QuizAccess.Ctx ctx = access.requireEdit(courseId);
        quizzes.config(courseId, itemId);
        List<OverrideRow> rows = store.overrides(itemId);
        Set<UUID> visible = access.visibleStudents(ctx.userId(), courseId, rows.stream().map(OverrideRow::userId).toList());
        List<OverrideRow> mine = rows.stream().filter(r -> visible.contains(r.userId())).toList();
        Map<UUID, String> names = new HashMap<>();
        for (UserAccount a : accounts.findAllById(mine.stream().map(OverrideRow::userId).toList())) names.put(a.id(), a.displayName());
        return mine.stream().map(r -> view(r, names.get(r.userId())))
                .sorted(Comparator.comparing((OverrideView v) -> v.displayName() == null ? "" : v.displayName().toLowerCase(Locale.ROOT))
                        .thenComparing(v -> v.userId().toString()))
                .toList();
    }

    @Transactional(readOnly = true)
    public OverrideView get(UUID courseId, UUID itemId, UUID userId) {
        QuizAccess.Ctx ctx = access.requireEdit(courseId);
        quizzes.config(courseId, itemId);
        requireVisible(ctx, courseId, userId);
        return store.override(itemId, userId).map(this::view).orElseThrow(QuizInput::notFound);
    }

    /**
     * Function: put
     *
     * Creates or replaces the whole exception ({@code {openAt?, closeAt?, timeLimitMinutes?, maxAttempts?}}; what is absent is inherited).
     * All empty ⇒ 422 {@code override=empty}. The effective opening must end up before the effective closing ({@code closeAt=beforeOpen}).
     */
    @Transactional
    public OverrideView put(UUID courseId, UUID itemId, UUID userId, JsonNode body) {
        QuizAccess.Ctx ctx = access.requireEdit(courseId);
        ctx.course().requireWritable();
        Config quiz = quizzes.config(courseId, itemId);
        if (!access.canSeeStudent(ctx.userId(), courseId, userId)) throw QuizInput.notFound();
        QuizInput in = new QuizInput(body);
        if (!in.requireObject("body")) in.throwIfInvalid();
        OverrideRow row = new OverrideRow(userId, in.instant("openAt"), in.instant("closeAt"),
                in.integer("timeLimitMinutes", 1, QuizService.MAX_TIME_LIMIT), in.integer("maxAttempts", 1, QuizService.MAX_ATTEMPTS));
        in.throwIfInvalid();
        if (row.openAt() == null && row.closeAt() == null && row.timeLimitMinutes() == null && row.maxAttempts() == null) {
            throw QuizInput.invalid("override", "empty");
        }
        QuizRules.Override rule = row.toRule();
        QuizService.requireDates(QuizRules.effectiveOpen(quiz.settings(), rule), QuizRules.effectiveClose(quiz.settings(), rule), in);
        in.throwIfInvalid();
        store.upsertOverride(itemId, row);
        return get(courseId, itemId, userId);
    }

    @Transactional
    public void delete(UUID courseId, UUID itemId, UUID userId) {
        QuizAccess.Ctx ctx = access.requireEdit(courseId);
        ctx.course().requireWritable();
        quizzes.config(courseId, itemId);
        requireVisible(ctx, courseId, userId);
        if (!store.deleteOverride(itemId, userId)) throw QuizInput.notFound();
    }

    /** Student of the course (in any enrollment status) that the caller sees; otherwise 404. */
    private void requireVisible(QuizAccess.Ctx ctx, UUID courseId, UUID userId) {
        if (!access.visibleStudents(ctx.userId(), courseId, List.of(userId)).contains(userId)) throw QuizInput.notFound();
    }

    private OverrideView view(OverrideRow r) {
        return view(r, accounts.findById(r.userId()).map(UserAccount::displayName).orElse(null));
    }

    private static OverrideView view(OverrideRow r, String name) {
        return new OverrideView(r.userId(), name, r.openAt(), r.closeAt(), r.timeLimitMinutes(), r.maxAttempts());
    }
}
