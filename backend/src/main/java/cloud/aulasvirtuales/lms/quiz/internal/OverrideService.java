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
 * Excepciones por estudiante (spec §8): apertura, cierre, tiempo e intentos propios; cada campo nulo se hereda del cuestionario
 * ({@link QuizRules}). Todo pide {@code course:update} (403) y solo alcanza a los estudiantes del curso que quien llama ve
 * ({@code CourseGroups}): una persona que no ve, o que no es estudiante, responde 404 igual que una que no existe. Crear o cambiar exige
 * además matrícula vigente; leer y quitar alcanzan también la excepción de quien ya no la tiene. Las escrituras exigen un curso que
 * admita escrituras (409).
 */
@Service
public class OverrideService {

    /** Excepción de una persona; {@code displayName} nulo si la cuenta ya no existe. */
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

    /** Las excepciones del cuestionario de las personas que quien llama ve, por nombre. */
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
     * Crea o reemplaza entera la excepción ({@code {openAt?, closeAt?, timeLimitMinutes?, maxAttempts?}}; lo que no viene se hereda).
     * Toda vacía ⇒ 422 {@code override=empty}. La apertura efectiva debe quedar antes del cierre efectivo ({@code closeAt=beforeOpen}).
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

    /** Estudiante del curso (en cualquier estado de matrícula) que quien llama ve; si no, 404. */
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
