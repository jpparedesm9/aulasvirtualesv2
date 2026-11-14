package cloud.aulasvirtuales.lms.quiz.internal;

import cloud.aulasvirtuales.lms.material.ActivityItemView;
import cloud.aulasvirtuales.lms.material.ItemKind;
import cloud.aulasvirtuales.lms.material.Materials;
import cloud.aulasvirtuales.lms.quiz.QuizGradeChanged;
import cloud.aulasvirtuales.lms.quiz.internal.AttemptStore.Attempt;
import cloud.aulasvirtuales.lms.quiz.internal.AttemptStore.QuestionRow;
import cloud.aulasvirtuales.lms.quiz.internal.ManualGradingService.GradeState;
import cloud.aulasvirtuales.lms.quiz.internal.QuizAccess.Ctx;
import cloud.aulasvirtuales.lms.quiz.internal.QuizGrades.AttemptGrade;
import cloud.aulasvirtuales.lms.quiz.internal.QuizGrades.GradeMethod;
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
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Recalificar una pregunta del banco en un cuestionario (spec §8; {@code course:update}): vuelve a corregir con {@link Graders} las
 * respuestas guardadas (en la forma del banco) de los intentos reales ya enviados, con la versión actual de la pregunta.
 *
 * <ul>
 *   <li>Solo si es compatible con la foto de cada intento: el mismo tipo ({@code typeChanged}) y el mismo conjunto de {@code id} de
 *       opciones, pares o elementos ({@code optionsChanged}); si no, 409 {@code QUIZ_REGRADE_INCOMPATIBLE} con {@code reason}.</li>
 *   <li>Una respuesta calificada a mano ({@code manual}) no cambia, ni su foto: la vista previa la cuenta aparte.</li>
 *   <li>Al aplicar, reemplaza {@code data} en la foto de las demás, guarda la corrección nueva, escribe el historial {@code REGRADE} de
 *       cada pregunta cuyos puntos cambian y, por cada persona cuya nota del cuestionario cambia, publica {@link QuizGradeChanged} y
 *       avisa {@code quiz.graded} (si ya ve su nota).</li>
 * </ul>
 * La vista previa no escribe nada. Bloqueos como el intento: {@code course_item FOR KEY SHARE} y luego los intentos {@code FOR UPDATE}
 * en orden de id.
 */
@Service
public class RegradeService {

    /** El efecto, contado por intentos: cambian ({@code up} suben, {@code down} bajan) y no cambian por estar calificados a mano. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Summary(int changed, int up, int down, int unchangedManual, Incompatible incompatible) { }

    /** {@code reason}: {@code typeChanged} u {@code optionsChanged}. */
    public record Incompatible(String reason) { }

    /** La corrección nueva de una pregunta no manual de un intento (fracción y puntos nulos: el tipo no se corrige solo). */
    private record Regraded(QuestionRow row, BigDecimal fraction, BigDecimal points) {

        boolean pointsChanged() {
            return row.points() == null ? points != null : points == null || row.points().compareTo(points) != 0;
        }
    }

    /** Qué pasaría: las correcciones por intento, el resumen y, si no se puede, por qué. */
    private record Plan(Map<Attempt, List<Regraded>> byAttempt, Summary summary, String incompatible) { }

    private final QuizAccess access;
    private final QuizReportService report;
    private final AttemptStore store;
    private final BankStore bank;
    private final Materials materials;
    private final QuizNotifier notifier;
    private final ApplicationEventPublisher events;
    private final ObjectMapper json;

    RegradeService(QuizAccess access, QuizReportService report, AttemptStore store, BankStore bank, Materials materials,
                   QuizNotifier notifier, ApplicationEventPublisher events, ObjectMapper json) {
        this.access = access;
        this.report = report;
        this.store = store;
        this.bank = bank;
        this.materials = materials;
        this.notifier = notifier;
        this.events = events;
        this.json = json;
    }

    /** {@code {questionId}}: lo que cambiaría, sin escribir nada; si es incompatible, el resumen en cero con {@code incompatible}. */
    @Transactional(readOnly = true)
    public Summary preview(UUID courseId, UUID itemId, JsonNode body) {
        access.requireEdit(courseId);
        report.config(courseId, itemId);
        BankStore.Question q = target(courseId, body);
        List<UUID> ids = store.submittedWithQuestion(itemId, q.id());
        return plan(q, store.attempts(ids, false), store.questionsOf(ids, q.id())).summary();
    }

    /** {@code {questionId}}: recalifica y devuelve el resumen de lo que cambió. */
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

        Set<UUID> touchedUsers = plan.byAttempt().entrySet().stream().filter(e -> e.getValue().stream().anyMatch(Regraded::pointsChanged))
                .map(e -> e.getKey().userId()).collect(Collectors.toCollection(LinkedHashSet::new));
        GradeMethod method = GradeMethod.valueOf(c.gradeMethod());
        Map<UUID, Optional<BigDecimal>> before = new LinkedHashMap<>();
        for (UUID u : touchedUsers) before.put(u, grade(itemId, u, method, c.maxPoints()));

        Instant now = QuizReportService.now();
        String data = json.writerFor(QuestionData.class).writeValueAsString(q.data());
        plan.byAttempt().forEach((a, regraded) -> {
            boolean any = false;
            for (Regraded r : regraded) {
                boolean changed = r.pointsChanged();
                store.regrade(r.row().id(), data, r.fraction(), r.points(), changed ? now : null);
                if (!changed) continue;
                any = true;
                store.history(r.row().id(), a.id(), json.writeValueAsString(GradeState.of(r.row())),
                        json.writeValueAsString(new GradeState(r.fraction(), r.points(), r.row().comment(), false)), "REGRADE",
                        ctx.userId(), now);
            }
            if (any) store.updateResult(a.id(), a.state(), QuizGrades.rawPoints(store.questions(a.id())));
        });

        String title = null;
        for (UUID u : touchedUsers) {
            Optional<BigDecimal> after = grade(itemId, u, method, c.maxPoints());
            if (same(before.get(u), after)) continue;
            events.publishEvent(new QuizGradeChanged(courseId, itemId, u, now));
            if (after.isPresent() && report.marksShown(c, u, now)) {
                if (title == null) title = materials.activityItem(courseId, itemId, ItemKind.QUIZ).map(ActivityItemView::title).orElse("");
                notifier.graded(courseId, itemId, title, u, ctx.userId(), after.get(), c.maxPoints());
            }
        }
        return plan.summary();
    }

    // ------------------------------------------------------------------ ayudas

    /** La pregunta del banco del curso (archivada o no) del cuerpo {@code {questionId}}; 422 si falta o no es un id, 404 si no es del curso. */
    private BankStore.Question target(UUID courseId, JsonNode body) {
        QuizInput in = new QuizInput(body);
        if (in.requireObject("body") && !in.present("questionId")) in.error("questionId", "required");
        UUID id = in.uuid("questionId");
        in.throwIfInvalid();
        return bank.question(id).filter(q -> q.courseId().equals(courseId)).orElseThrow(QuizInput::notFound);
    }

    private Plan plan(BankStore.Question q, List<Attempt> attempts, Map<UUID, List<QuestionRow>> rows) {
        Set<String> ids = ids(q.data());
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
                else if (incompatible == null && !ids(r.snapshot().data()).equals(ids)) incompatible = "optionsChanged";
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
                if (g.pointsChanged()) delta = delta.add(nz(g.points())).subtract(nz(r.points()));
            }
            byAttempt.put(a, regraded);
            if (regraded.stream().anyMatch(Regraded::pointsChanged)) {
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

    /** La corrección con los datos nuevos; un ensayo o un texto informativo conservan la suya (la foto igual se actualiza). */
    private Regraded regrade(BankStore.Question q, QuestionRow r) {
        Optional<BigDecimal> fraction = Graders.fraction(q.type(), q.data(), report.response(r));
        if (fraction.isEmpty()) return new Regraded(r, r.fraction(), r.points());
        return new Regraded(r, fraction.get(), fraction.get().multiply(r.pointsMax()).setScale(4, RoundingMode.HALF_UP));
    }

    /** Los {@code id} de opciones, pares o elementos; vacío en los tipos que no tienen. */
    static Set<String> ids(QuestionData data) {
        return switch (data) {
            case QuestionData.Choice c -> c.options().stream().map(QuestionData.Choice.Option::id).collect(Collectors.toSet());
            case QuestionData.Matching m -> m.pairs().stream().map(QuestionData.Matching.Pair::id).collect(Collectors.toSet());
            case QuestionData.Ordering o -> o.items().stream().map(QuestionData.Ordering.OrderItem::id).collect(Collectors.toSet());
            case null, default -> Set.of();
        };
    }

    /** La nota del cuestionario de la persona con el método (sobre sus intentos reales calificados). */
    private Optional<BigDecimal> grade(UUID itemId, UUID userId, GradeMethod method, BigDecimal maxPoints) {
        return QuizGrades.grade(method, store.attemptsOf(itemId, userId, false).stream().filter(a -> Attempt.GRADED.equals(a.state()))
                .map(a -> new AttemptGrade(a.number(), a.rawPoints(), a.rawMax())).toList(), maxPoints);
    }

    private static boolean same(Optional<BigDecimal> a, Optional<BigDecimal> b) {
        return a.isPresent() == b.isPresent() && (a.isEmpty() || a.get().compareTo(b.get()) == 0);
    }

    private static BigDecimal nz(BigDecimal v) { return v == null ? BigDecimal.ZERO : v; }
}
