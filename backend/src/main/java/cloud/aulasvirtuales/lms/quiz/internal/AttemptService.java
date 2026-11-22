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
 * El intento (spec §7): empezar o retomar, guardar respuestas por secuencia, marcar, enviar y revisar, y la vista previa del personal.
 *
 * Orden de bloqueos, el mismo en todas las escrituras: {@code course_item FOR KEY SHARE} (el borrado del ítem toma
 * {@code FOR UPDATE}) → al empezar, {@code quiz_activity FOR SHARE} (la estructura y la configuración la toman {@code FOR UPDATE}) y un
 * bloqueo asesor por persona → la fila del intento {@code FOR UPDATE}. Toda escritura del estudiante pasa por
 * {@code requireWritable} (409 {@code COURSE_READ_ONLY}); leer un intento vencido lo envía igual, como la tarea periódica.
 *
 * Un intento vencido ({@code now > deadline_at}) no admite respuestas (409 {@code QUIZ_ATTEMPT_CLOSED}) y se envía con lo guardado,
 * con la hora límite como hora de envío; ese envío se confirma aunque la respuesta se rechace.
 */
@Service
public class AttemptService {

    /** El intento empezado ({@code created}) o retomado. */
    public record Started(UUID attemptId, boolean created) { }

    /** Un intento en la vista del estudiante; {@code grade} solo si la revisión deja ver la nota y está calificado. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record MyAttempt(UUID id, int number, String state, Instant startedAt, Instant submittedAt, BigDecimal grade) { }

    /**
     * El cuestionario para el estudiante, con su excepción aplicada. {@code attemptsAllowed} nulo = ilimitados; {@code attemptsUsed}
     * cuenta también el que está en curso. {@code bestGrade}, según el método, solo si la revisión deja ver la nota.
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

    // ------------------------------------------------------------------ el estudiante

    /**
     * Function: me
     *
     * Antes de contestar envía el intento en curso si ya venció: nunca sale como {@code inProgressAttemptId} y cuenta en la nota.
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
     * Empieza o retoma el intento del estudiante. Comprueba en el orden de spec §7: estudiante (403), ítem visible (404), curso
     * escribible (409), ventana (409 {@code QUIZ_NOT_OPEN}), intentos (409 {@code QUIZ_NO_ATTEMPTS_LEFT}) y clave (403
     * {@code QUIZ_PASSWORD}; tras 10 fallos en un minuto, 429 {@code RATE_LIMITED}: {@link QuizPasswordThrottle}); retomar el que está en curso no vuelve a mirar ventana, intentos ni clave.
     */
    public Started start(UUID courseId, UUID itemId, String password) {
        Ctx ctx = access.requireAttempter(courseId);
        requireVisible(courseId, itemId);
        ctx.course().requireWritable();
        settleOverdue(itemId, ctx.userId());
        return tx.execute(s -> begin(ctx, itemId, password, false));
    }

    /** La vista previa del personal ({@code course:update} o {@code assignment:grade}; el resto, 404): sin ventana, intentos ni clave. */
    public Started preview(UUID courseId, UUID itemId) {
        QuizAccess.Staff staff = access.requireStaff(courseId);
        materials.activityItem(courseId, itemId, ItemKind.QUIZ).orElseThrow(QuizInput::notFound);
        staff.course().requireWritable();
        settleOverdue(itemId, staff.userId());
        return tx.execute(s -> begin(new Ctx(staff.course(), staff.userId()), itemId, null, true));
    }

    /** El intento propio: en curso, sin nada de la clave; enviado, la revisión. Si venció, primero lo envía. */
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
     * Guarda la respuesta de una pregunta si {@code seq} es mayor que la guardada; si no, 409 {@code QUIZ_STALE_ANSWER} con la actual.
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

    /** Marca o desmarca una pregunta para revisar. */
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
     * Envía el intento con lo guardado y lo corrige; idempotente: uno ya enviado devuelve su revisión, también en un curso de solo
     * lectura (reintentar no escribe nada).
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

    // ------------------------------------------------------------------ empezar

    private Started begin(Ctx ctx, UUID itemId, String password, boolean preview) {
        UUID courseId = ctx.course().id();
        UUID me = ctx.userId();
        if (!store.lockItemKeyShare(itemId)) throw QuizInput.notFound();
        Config c = quizzes.findForShare(itemId).filter(x -> x.courseId().equals(courseId)).orElseThrow(QuizInput::notFound);
        store.lockPerson(itemId, me);
        Instant now = now();
        Optional<Attempt> open = store.inProgressForUpdate(itemId, me);
        if (open.isPresent() && open.get().preview() == preview) return new Started(open.get().id(), false);
        // Una vista previa nunca se vuelve intento real ni al revés (comparten «uno en curso por persona»): una vista previa olvidada
        // (de cuando la persona era del personal) se envía y no cuenta; un intento real en curso no se toca desde la vista previa. El 409 lleva
        // su id para que la pantalla ofrezca abrirlo (la persona lo envía ella misma): sin eso nadie podía cerrarlo desde la interfaz.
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
                // Diez claves equivocadas en un minuto (esa persona, ese cuestionario): 429 hasta que se libere, también con la buena.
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

    /** Una casilla con su pregunta elegida. */
    private record Placed(Slot slot, BankQuestion question) { }

    /** La pregunta de cada casilla: las fijas tal cual y las de azar con {@link QuestionPicker}; en el orden de la estructura. */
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
     * El orden y las páginas del intento. Páginas: {@code ALL} una; {@code EACH} una por pregunta; {@code MANUAL} las de la estructura
     * (renumeradas desde 1). Barajar preguntas mezcla dentro de cada página (con {@code EACH}, todas), así los saltos manuales siguen
     * teniendo sentido. Cada pregunta guarda su foto y el orden de sus opciones.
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

    // ------------------------------------------------------------------ enviar

    /** En su propia transacción: envía con lo guardado el intento en curso de la persona si ya venció (antes de empezar o retomar). */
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
     * El envío automático de la tarea periódica ({@link QuizJobs}), en su propia transacción: bloquea ítem e intento y, si sigue en
     * curso, lo envía con lo guardado como {@link #finish} (la hora límite como hora de envío si venció; una vista previa sin eventos).
     * Sin permisos ni {@code requireWritable}: así se envían también los intentos de un curso de solo lectura (spec §7). Devuelve si
     * lo envió (falso si ya no existe o ya se envió: idempotente).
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

    /** Bloquea (ítem y luego intento) y, si sigue en curso, lo envía; devuelve el intento como queda. */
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
     * Corrige con {@link Graders} y deja el intento {@code GRADED}, o {@code NEEDS_GRADING} si tiene ensayos. Los puntos de cada pregunta
     * son su fracción por su puntaje. Si no es de vista previa: completa el ítem en el progreso y publica {@link QuizAttemptSubmitted}
     * (y {@link QuizGradeChanged} si queda calificado). Quien llama ya tiene el intento bloqueado y en curso.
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

    // ------------------------------------------------------------------ escrituras sobre un intento en curso

    @FunctionalInterface
    private interface Write<T> { T apply(Attempt locked, Instant now); }

    /**
     * Function: write
     *
     * Una escritura del dueño sobre su intento en curso: dueño (404), curso escribible (409), bloqueos, y si ya no está en curso o venció
     * (en ese caso lo envía, y el envío se confirma), 409 {@code QUIZ_ATTEMPT_CLOSED} después de la transacción.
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

    // ------------------------------------------------------------------ ayudas

    private AttemptView view(Attempt a, Instant now) {
        Config c = quizzes.find(a.itemId()).orElseThrow(QuizInput::notFound);
        Shown shown = a.preview() ? Shown.ALL : ReviewPolicy.shown(c.review(), closed(c, override(a.itemId(), a.userId()), now));
        return views.of(a, store.questions(a.id()), shown, c.maxPoints(), now);
    }

    /** El intento de quien pregunta, de este cuestionario y curso; si no, 404 (no revela que existe). */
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

    /** ¿Pasó ya el cierre efectivo de la persona? */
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
