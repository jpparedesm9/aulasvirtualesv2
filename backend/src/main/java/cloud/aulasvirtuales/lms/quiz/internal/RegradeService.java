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
 * Recalificar una pregunta del banco en un cuestionario (spec §8; {@code course:update}): vuelve a corregir con {@link Graders} las
 * respuestas guardadas (en la forma del banco) de los intentos reales ya enviados, con la versión actual de la pregunta.
 *
 *   - Solo si es compatible con la foto de cada intento: el mismo tipo ({@code typeChanged}) y el mismo conjunto de {@code id} de
 *       opciones, pares o elementos y, en emparejar, los mismos textos de respuesta ({@code optionsChanged}; {@link #shape}); si no,
 *       409 {@code QUIZ_REGRADE_INCOMPATIBLE} con {@code reason}. Si en unas fotos cambió el tipo y en otras las opciones, gana
 *       {@code typeChanged}, sea cual sea el orden de los intentos.
 *   - Una respuesta calificada a mano ({@code manual}) no cambia, ni su foto: la vista previa la cuenta aparte.
 *   - Al aplicar, reemplaza {@code data} en la foto de las demás (con {@code question_version}, la versión de la que sale), guarda
 *       la corrección nueva, escribe el historial {@code REGRADE} de cada pregunta cuya corrección cambia (fracción o puntos) y, por
 *       cada persona cuya nota del cuestionario cambia, publica {@code QuizGradeChanged} y avisa {@code quiz.graded}
 *       ({@link QuizGradeUpdates}).
 *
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

        /** Cambia la corrección: la fracción o los puntos (una fracción nueva con los mismos puntos a 4 decimales también cuenta). */
        boolean changed() { return differ(row.fraction(), fraction) || differ(row.points(), points); }

        private static boolean differ(BigDecimal a, BigDecimal b) { return a == null ? b != null : b == null || a.compareTo(b) != 0; }
    }

    /** Qué pasaría: las correcciones por intento, el resumen y, si no se puede, por qué. */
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
     * {@code {questionId}}: lo que cambiaría, sin escribir nada; si es incompatible, el resumen en cero con {@code incompatible}.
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
     * {@code {questionId}}: recalifica y devuelve el resumen de lo que cambió.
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

    /** La corrección con los datos nuevos; un ensayo o un texto informativo conservan la suya (la foto igual se actualiza). */
    private Regraded regrade(BankStore.Question q, QuestionRow r) {
        Optional<BigDecimal> fraction = Graders.fraction(q.type(), q.data(), report.response(r));
        if (fraction.isEmpty()) return new Regraded(r, r.fraction(), r.points());
        return new Regraded(r, fraction.get(), fraction.get().multiply(r.pointsMax()).setScale(4, RoundingMode.HALF_UP));
    }

    /**
     * Function: shape
     *
     * Lo que debe conservarse para que las respuestas guardadas sigan significando lo mismo: los {@code id} de opciones, pares o
     * elementos; en emparejar, además, los textos de las respuestas (de los pares y los distractores, sin espacios de los bordes, con sus
     * repeticiones), porque la respuesta guardada es «id del par → texto elegido» y corregir un texto la volvería incorrecta. Vacío en
     * los tipos sin opciones.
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
