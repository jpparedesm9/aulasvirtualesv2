package cloud.aulasvirtuales.lms.gradebook.internal;

import static cloud.aulasvirtuales.lms.gradebook.internal.ValidationErrors.invalid;

import cloud.aulasvirtuales.lms.access.Capabilities;
import cloud.aulasvirtuales.lms.access.Permissions;
import cloud.aulasvirtuales.lms.catalog.CourseView;
import cloud.aulasvirtuales.lms.catalog.Courses;
import cloud.aulasvirtuales.lms.catalog.PeriodRef;
import cloud.aulasvirtuales.lms.catalog.Periods;
import cloud.aulasvirtuales.lms.enrollment.Enrollments;
import cloud.aulasvirtuales.lms.gradebook.internal.ClosingStore.HistoryRow;
import cloud.aulasvirtuales.lms.gradebook.internal.ClosingStore.SnapshotRow;
import cloud.aulasvirtuales.lms.gradebook.internal.CourseBook.BookCell;
import cloud.aulasvirtuales.lms.gradebook.internal.CourseBook.CellOut;
import cloud.aulasvirtuales.lms.gradebook.internal.CourseBook.Column;
import cloud.aulasvirtuales.lms.gradebook.internal.CourseBook.Person;
import cloud.aulasvirtuales.lms.gradebook.internal.CourseBook.Res;
import cloud.aulasvirtuales.lms.gradebook.internal.CourseBook.SnapCell;
import cloud.aulasvirtuales.lms.gradebook.internal.CourseBook.Snapshot;
import cloud.aulasvirtuales.lms.gradebook.internal.StructureService.Model;
import cloud.aulasvirtuales.lms.gradebook.internal.StructureStore.Cat;
import cloud.aulasvirtuales.lms.gradebook.internal.StructureStore.Itm;
import cloud.aulasvirtuales.lms.grading.ActivityGradeSource.ActivityCell;
import cloud.aulasvirtuales.lms.grading.ActivityGradeSource.ActivityColumn;
import cloud.aulasvirtuales.lms.grading.ActivityGrades;
import cloud.aulasvirtuales.lms.identity.UserAccount;
import cloud.aulasvirtuales.lms.identity.UserAccounts;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import java.math.BigDecimal;
import java.text.Normalizer;
import java.time.Instant;
import java.util.ArrayList;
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
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

/**
 * Class: ClosingService
 *
 * Cerrar y reabrir (spec frente E §6): un bloque, las notas del curso (la raíz) y un bloque en todos los cursos de un periodo académico.
 *
 * Cerrar guarda una foto por estudiante del curso en cualquier estado de matrícula (Ruling 17) con el valor de cada celda del bloque y
 * los totales del bloque y de cada categoría bajo él, oficial y vista previa, en el formato de {@link GradebookReadStore}; desde entonces la
 * foto manda en la lectura. En la foto las celdas vivas pendientes de un ítem que cuenta (tarea sin entrega, con o sin fecha; manual vacía,
 * también una fila vaciada) valen 0 ({@code MISSED}); nada se escribe en la tarea. Las exoneradas siguen exoneradas, una cualitativa vacía
 * sigue pendiente (no entra en totales) y la foto guarda todas las columnas, publicadas o no y tareas visibles o no: los totales oficiales
 * dejan fuera lo no publicado y lo que los estudiantes aún no ven, como la lectura (Ruling 16), y la vista previa lo incluye. Cerrar fija las
 * tareas del bloque (les crea su fila en él) para que un cambio de fecha no las saque; una tarea sin fila que después cae por su fecha en un
 * bloque cerrado queda marcada y fuera de la foto hasta reabrir y volver a cerrar (Ruling 24). No se cierra con entregas sin calificar ni
 * con un padre {@code PERCENT} del bloque cuyos porcentajes no suman 100 (409 con las dos listas); un padre {@code PERCENT} con tareas en
 * 0 % y ningún hijo con porcentaje solo avisa ({@code unweighted}, Ruling 28) y se cierra «sin nota». Tampoco se cierra con una actividad
 * del bloque todavía abierta para alguien ({@code openUntil} futuro, p. ej. un cuestionario; las tareas nunca lo están): 409 con la lista
 * {@code open}. Cada celda de la foto deja una fila
 * {@code CLOSE} en su historial; reabrir (con motivo de 1 a 500 caracteres) deja una {@code REOPEN} por celda de la foto, borra las fotos y
 * abre el bloque. Al cerrar o reabrir el curso, las celdas que siguen congeladas por un bloque interior cerrado no dejan historial (no
 * cambian), y una columna que llegó a ese bloque después de su cierre no entra en la foto del curso (Minor 1). Cerrar el curso cierra la raíz: todo lo de debajo queda cerrado por ella (los bloques ya cerrados guardan su foto y su estado, y
 * reabrir el curso los deja como estaban) y la nota queda definitiva aunque no haya bloques.
 *
 * Bloqueos: la raíz del libro {@code FOR UPDATE} (como los cambios de estructura; los escritores de celdas la toman compartida, así que
 * esperan), luego las filas de los ítems del bloque por id. Las acciones del personal sobre todo el curso no emiten la revisión de
 * certificados ({@code GradebookPersonChanged}, ADR-0113).
 */
@Service
public class ClosingService {

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(ClosingService.class);
    private static final BigDecimal ZERO = new BigDecimal("0.00");

    public record CloseInput(Long version) { }

    public record ReopenInput(String reason, Long version) { }

    /** Celda que contará 0 al cerrar (pendiente de un ítem que pesa en el total del bloque). {@code ref}: la tarea o la fila del ítem. */
    public record ZeroCell(UUID userId, String name, UUID ref, String item) { }

    /** Entrega sin calificar que impide cerrar. */
    public record Ungraded(UUID userId, String name, UUID activityItemId, String title) { }

    /** Actividad todavía abierta para alguien hasta {@code until}, que impide cerrar. */
    public record OpenActivity(UUID activityItemId, String title, Instant until) { }

    /** Padre {@code PERCENT} cuyos porcentajes no suman 100.00 (Ruling 20: las tareas con 0 % no cuentan como hijos con porcentaje). */
    public record WeightProblem(UUID categoryId, String name, BigDecimal sum) { }

    /**
     * {@code students}: cuántas fotos se guardarían; {@code weights}, {@code ungraded} y {@code open} impiden cerrar; {@code unweighted}:
     * padres {@code PERCENT} con tareas en 0 % y ningún hijo con porcentaje, que se cierran «sin nota» (aviso que no bloquea, Ruling 28).
     */
    public record ClosePreview(UUID categoryId, int students, List<ZeroCell> zeroCells, List<Ungraded> ungraded, List<WeightProblem> weights,
                               List<WeightProblem> unweighted, List<OpenActivity> open) { }

    /** {@code missedCells}: celdas pendientes que la foto guardó como 0; {@code pinnedTasks}: tareas fijadas al bloque. */
    public record CloseResult(UUID categoryId, String status, long version, int snapshots, int missedCells, int pinnedTasks) { }

    public record PeriodCloseInput(UUID templateBlockId) { }

    /**
     * {@code code}: por qué no se cerró ({@code GRADEBOOK_WEIGHTS_INCOMPLETE}, {@code GRADEBOOK_OPEN_ACTIVITIES}, {@code
     * GRADEBOOK_UNGRADED_SUBMISSIONS}, otro error del dominio o {@code INTERNAL_ERROR} si falló algo inesperado; ese curso volvió atrás y el
     * resto siguió).
     */
    public record BlockedCourse(UUID courseId, String code, List<Ungraded> ungraded, List<WeightProblem> weights, List<OpenActivity> open) { }

    /** Un curso del informe del cierre por periodo, para nombrarlo. */
    public record CourseRef(UUID id, String shortName, String fullName) { }

    /**
     * Informe del cierre por periodo: cursos cerrados ahora, los que ya lo tenían cerrado (el bloque o el curso entero), los que no tienen un
     * bloque salido de ese bloque de la plantilla y los que no se pudieron cerrar; {@code courses} nombra a todos los cursos del periodo.
     */
    public record PeriodCloseResult(List<UUID> closed, List<UUID> alreadyClosed, List<UUID> missingBlock, List<BlockedCourse> blocked,
                                    List<CourseRef> courses) { }

    /** Lo necesario para cerrar {@code target}: el libro, las personas con sus datos y su cálculo en vivo, y lo que impide cerrar. */
    private record Plan(Model model, CourseBook book, Cat target, Set<UUID> scope, List<Column> columns, List<UUID> users,
                        Map<UUID, Map<UUID, ActivityCell>> activity, Map<UUID, Map<UUID, BookCell>> cells,
                        Map<UUID, Map<UUID, Snapshot>> snapshots, Map<UUID, Person> live, List<ZeroCell> zeroCells, List<Ungraded> ungraded,
                        List<WeightProblem> weights, List<WeightProblem> unweighted, List<OpenActivity> open) {
        Person person(UUID u, Set<UUID> closing) {
            return book.compute(activity.getOrDefault(u, Map.of()), cells.getOrDefault(u, Map.of()), snapshots.getOrDefault(u, Map.of()), closing);
        }
    }

    private enum Outcome { CLOSED, ALREADY_CLOSED, MISSING, BLOCKED }

    private record CourseOutcome(Outcome outcome, BlockedCourse blocked) { }

    private final Courses courses;
    private final Periods periods;
    private final Permissions permissions;
    private final Enrollments enrollments;
    private final UserAccounts accounts;
    private final StructureService structure;
    private final StructureStore structureStore;
    private final ActivityGrades activities;
    private final GradebookReadStore readStore;
    private final ClosingStore store;
    private final ObjectMapper json;
    private final TransactionTemplate perCourse;

    public ClosingService(Courses courses, Periods periods, Permissions permissions, Enrollments enrollments, UserAccounts accounts,
                          StructureService structure, StructureStore structureStore, ActivityGrades activities, GradebookReadStore readStore,
                          ClosingStore store, ObjectMapper json, PlatformTransactionManager txm) {
        this.courses = courses;
        this.periods = periods;
        this.permissions = permissions;
        this.enrollments = enrollments;
        this.accounts = accounts;
        this.structure = structure;
        this.structureStore = structureStore;
        this.activities = activities;
        this.readStore = readStore;
        this.store = store;
        this.json = json;
        this.perCourse = new TransactionTemplate(txm);
        this.perCourse.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    // ---- un bloque o el curso

    /**
     * Function: preview
     *
     * Lo que pasaría al cerrar {@code categoryId} (un bloque; {@code null} = el curso): celdas que contarán 0, entregas sin calificar y
     * porcentajes que no suman 100. Exige {@code course:update}; no escribe nada salvo, como la primera lectura del libro, su raíz (Ruling 8).
     */
    @Transactional
    public ClosePreview preview(UUID courseId, UUID categoryId) {
        CourseView course = requireEditor(courseId);
        Instant now = Instant.now();
        Model m = structure.readModel(course, now, true);
        Cat target = target(m, categoryId);
        if (m.inClosed(target)) throw new DomainException(ErrorCode.GRADEBOOK_BLOCK_CLOSED);
        Plan p = plan(m, target, now);
        return new ClosePreview(target.id(), p.users().size(), p.zeroCells(), p.ungraded(), p.weights(), p.unweighted(), p.open());
    }

    /**
     * Function: close
     *
     * Cierra un bloque ({@code categoryId}) o el curso ({@code null}). 403 sin {@code course:update}; 409 {@code COURSE_READ_ONLY}, {@code
     * GRADEBOOK_CONFLICT} (versión), {@code GRADEBOOK_BLOCK_CLOSED} (ya cerrado o bajo algo cerrado), {@code GRADEBOOK_WEIGHTS_INCOMPLETE},
     * {@code GRADEBOOK_OPEN_ACTIVITIES} o {@code GRADEBOOK_UNGRADED_SUBMISSIONS} (el primero que falle; el 409 trae las tres listas, {@code
     * weights}, {@code open} y {@code ungraded}); 422 si no es un bloque.
     */
    @Transactional
    public CloseResult close(UUID courseId, UUID categoryId, CloseInput in) {
        CourseView course = requireEditor(courseId);
        Instant now = Instant.now();
        Model m = structure.lockForWrite(course, now);
        Cat target = target(m, categoryId);
        checkVersion(target, in == null ? null : in.version());
        if (m.inClosed(target)) throw new DomainException(ErrorCode.GRADEBOOK_BLOCK_CLOSED);
        Plan p = lockAndPlan(m, target, now);
        ErrorCode refused = refusal(p);
        if (refused != null) {
            throw new DomainException(refused).withProperty("weights", p.weights()).withProperty("ungraded", p.ungraded()).withProperty("open", p.open());
        }
        return write(p, currentUser());
    }

    /**
     * Function: reopen
     *
     * Reabre un bloque ({@code categoryId}) o el curso ({@code null}) con un motivo de 1 a 500 caracteres (422): borra sus fotos y deja en
     * el historial de cada celda de la foto su valor y el que vuelve a mostrar. 409 {@code GRADEBOOK_BLOCK_OPEN} si no está cerrado y
     * {@code GRADEBOOK_BLOCK_CLOSED} si está bajo el curso cerrado (se reabre el curso primero).
     */
    @Transactional
    public CloseResult reopen(UUID courseId, UUID categoryId, ReopenInput in) {
        CourseView course = requireEditor(courseId);
        String reason = reason(in == null ? null : in.reason());
        Instant now = Instant.now();
        Model m = structure.lockForWrite(course, now);
        Cat target = target(m, categoryId);
        checkVersion(target, in.version());
        if (m.closedAbove(target)) throw new DomainException(ErrorCode.GRADEBOOK_BLOCK_CLOSED);
        if (!target.isClosed()) throw new DomainException(ErrorCode.GRADEBOOK_BLOCK_OPEN);
        CourseBook book = new CourseBook(m);
        UUID cid = course.id();
        List<UUID> users = store.snapshotUsers(target.id());
        Map<UUID, Map<UUID, ActivityCell>> activity = users.isEmpty() || !book.hasActivities() ? Map.of() : activities.cells(cid, users, now);
        Map<UUID, Map<UUID, BookCell>> cells = readStore.cells(cid, users);
        Map<UUID, Map<UUID, Snapshot>> snapshots = readStore.snapshots(book.closedCategoryIds(), users);
        List<HistoryRow> history = new ArrayList<>();
        for (UUID u : users) {
            Map<UUID, Snapshot> others = new HashMap<>(snapshots.getOrDefault(u, Map.of()));
            Snapshot photo = others.remove(target.id());
            if (photo == null) continue;            // ilegible: la lectura ya la ignoraba
            Person after = book.compute(activity.getOrDefault(u, Map.of()), cells.getOrDefault(u, Map.of()), others);
            for (Map.Entry<UUID, SnapCell> e : photo.cells().entrySet()) {
                CellOut shown = after.cells().get(e.getKey());
                if (shown != null && shown.closed()) continue;      // sigue congelada por un bloque interior cerrado: no cambia
                history.add(new HistoryRow(u, e.getKey(), toJson(value(e.getValue())), shown == null ? null : toJson(value(shown))));
            }
        }
        UUID me = currentUser();
        store.addHistory(cid, history, reason, me, "REOPEN");
        store.deleteSnapshots(target.id());
        store.markOpen(target.id());
        return new CloseResult(target.id(), "OPEN", target.version() + 1, 0, 0, 0);
    }

    // ---- un bloque en todos los cursos de un periodo

    /**
     * Function: closeBlockInPeriod
     *
     * Cierra en cada curso del periodo el bloque salido del bloque {@code templateBlockId} de la plantilla, cada curso en su propia
     * transacción (uno bloqueado no deshace los demás). Exige {@code period:manage} (403), no mira {@code course:update}. Un periodo
     * cerrado responde 409 {@code COURSE_READ_ONLY}: todos sus cursos son de solo lectura y no habría nada que cerrar. Solo tienen el
     * bloque los cursos creados después de la plantilla y los que la aplicaron a mano (Ruling 8 revisado); los demás se informan en
     * {@code missingBlock}. Un bloque ya cerrado (o en un curso cerrado) no se vuelve a fotografiar: se informa en {@code alreadyClosed}.
     */
    public PeriodCloseResult closeBlockInPeriod(UUID periodId, PeriodCloseInput in) {
        UUID me = currentUser();
        if (!permissions.has(me, Capabilities.PERIOD_MANAGE)) throw new DomainException(ErrorCode.FORBIDDEN);
        UUID templateBlockId = in == null ? null : in.templateBlockId();
        if (templateBlockId == null) throw invalid("templateBlockId", "required");
        PeriodRef period = periods.require(periodId);
        if (period.closed()) throw new DomainException(ErrorCode.COURSE_READ_ONLY);
        List<UUID> closed = new ArrayList<>();
        List<UUID> already = new ArrayList<>();
        List<UUID> missing = new ArrayList<>();
        List<BlockedCourse> blocked = new ArrayList<>();
        List<UUID> ids = courses.idsOfPeriod(periodId);
        for (UUID courseId : ids) {
            CourseOutcome o;
            try {
                o = perCourse.execute(s -> closeInCourse(courseId, templateBlockId, me));
            } catch (DomainException e) {             // la transacción de ese curso ya volvió atrás
                o = new CourseOutcome(Outcome.BLOCKED, new BlockedCourse(courseId, e.code().name(), List.of(), List.of(), List.of()));
            } catch (RuntimeException e) {            // algo inesperado: ese curso vuelve atrás, se informa y los demás siguen
                log.error("cierre por periodo {}: el curso {} no se pudo cerrar", periodId, courseId, e);
                o = new CourseOutcome(Outcome.BLOCKED, new BlockedCourse(courseId, ErrorCode.INTERNAL_ERROR.name(), List.of(), List.of(), List.of()));
            }
            switch (o.outcome()) {
                case CLOSED -> closed.add(courseId);
                case ALREADY_CLOSED -> already.add(courseId);
                case MISSING -> missing.add(courseId);
                case BLOCKED -> blocked.add(o.blocked());
            }
        }
        List<CourseRef> names = courses.findAll(ids).stream().map(c -> new CourseRef(c.id(), c.shortName(), c.fullName())).toList();
        return new PeriodCloseResult(closed, already, missing, blocked, names);
    }

    private CourseOutcome closeInCourse(UUID courseId, UUID templateBlockId, UUID me) {
        CourseView course = courses.require(courseId);
        Instant now = Instant.now();
        Model m = structure.lockForWrite(course, now);
        Cat block = m.cats.stream().filter(c -> "BLOCK".equals(c.kind()) && templateBlockId.equals(c.templateBlockId())).findFirst().orElse(null);
        if (block == null) return new CourseOutcome(Outcome.MISSING, null);
        if (m.inClosed(block)) return new CourseOutcome(Outcome.ALREADY_CLOSED, null);
        Plan p = lockAndPlan(m, block, now);
        ErrorCode refused = refusal(p);
        if (refused != null) {
            return new CourseOutcome(Outcome.BLOCKED, new BlockedCourse(courseId, refused.name(), p.ungraded(), p.weights(), p.open()));
        }
        write(p, me);
        return new CourseOutcome(Outcome.CLOSED, null);
    }

    // ---- el cálculo

    /** Lo que impide cerrar, el primero que falla: porcentajes, actividades abiertas y entregas sin calificar; {@code null} si nada. */
    private static ErrorCode refusal(Plan p) {
        if (!p.weights().isEmpty()) return ErrorCode.GRADEBOOK_WEIGHTS_INCOMPLETE;
        if (!p.open().isEmpty()) return ErrorCode.GRADEBOOK_OPEN_ACTIVITIES;
        if (!p.ungraded().isEmpty()) return ErrorCode.GRADEBOOK_UNGRADED_SUBMISSIONS;
        return null;
    }

    /** Bloquea las filas de los ítems del alcance (por id, después de la raíz) y arma el plan. */
    private Plan lockAndPlan(Model m, Cat target, Instant now) {
        Set<UUID> scope = scope(m, target);
        structureStore.lockItems(m.items.stream().filter(i -> scope.contains(i.categoryId())).map(Itm::id).toList());
        return plan(m, target, now);
    }

    private Plan plan(Model m, Cat target, Instant now) {
        CourseBook book = new CourseBook(m);
        Set<UUID> scope = scope(m, target);
        UUID cid = m.course.id();
        Map<UUID, String> names = names(enrollments.studentIdsAnyState(cid));
        List<UUID> users = List.copyOf(names.keySet());
        Map<UUID, Map<UUID, ActivityCell>> activity = users.isEmpty() || !book.hasActivities() ? Map.of() : activities.cells(cid, users, now);
        Map<UUID, Map<UUID, BookCell>> cells = readStore.cells(cid, users);
        Map<UUID, Map<UUID, Snapshot>> snapshots = readStore.snapshots(book.closedCategoryIds(), users);
        List<Column> columns = book.columns().stream().filter(c -> scope.contains(c.categoryId())).toList();
        Map<UUID, Person> live = new LinkedHashMap<>();
        List<ZeroCell> zero = new ArrayList<>();
        List<Ungraded> ungraded = new ArrayList<>();
        for (UUID u : users) {
            Person p = book.compute(activity.getOrDefault(u, Map.of()), cells.getOrDefault(u, Map.of()), snapshots.getOrDefault(u, Map.of()));
            live.put(u, p);
            for (Column col : columns) {
                CellOut c = p.cells().get(col.ref());
                if (c.closed()) continue;                   // ya viene de la foto de un bloque cerrado
                if (col.isActivity() && "SUBMITTED".equals(c.state())) ungraded.add(new Ungraded(u, names.get(u), col.activityItemId(), col.name()));
                else if ("PENDING".equals(c.state()) && book.weighsIn(col, target)) zero.add(new ZeroCell(u, names.get(u), col.ref(), col.name()));
            }
        }
        return new Plan(m, book, target, scope, columns, users, activity, cells, snapshots, live, zero, ungraded,
                warnings(m, book, scope, "weights_must_sum_100"), warnings(m, book, scope, "unweighted"), open(m, columns, now));
    }

    /**
     * Las actividades del alcance que siguen abiertas para alguien después de {@code now}; no cuentan las de un bloque interior ya cerrado
     * (su foto manda) ni las que no están visibles para los estudiantes ({@code live} falso: un borrador con un cierre futuro no se puede
     * entregar, así que no frena el cierre).
     */
    private static List<OpenActivity> open(Model m, List<Column> columns, Instant now) {
        List<OpenActivity> out = new ArrayList<>();
        for (Column col : columns) {
            if (!col.isActivity() || m.inClosed(m.cat(col.categoryId()))) continue;
            ActivityColumn a = m.columns.get(col.activityItemId());
            if (a != null && a.live() && a.openUntil() != null && a.openUntil().isAfter(now)) out.add(new OpenActivity(a.itemId(), col.name(), a.openUntil()));
        }
        return out;
    }

    /** Avisos {@code reason} de las categorías del alcance que no están ya cerradas. */
    private static List<WeightProblem> warnings(Model m, CourseBook book, Set<UUID> scope, String reason) {
        return book.warnings().stream()
                .filter(w -> reason.equals(w.reason()) && scope.contains(w.categoryId()) && !m.inClosed(m.cat(w.categoryId())))
                .map(w -> new WeightProblem(w.categoryId(), m.cat(w.categoryId()).name(), w.sum())).toList();
    }

    /** Guarda las fotos y su historial, fija las tareas y cierra. */
    private CloseResult write(Plan p, UUID me) {
        List<Cat> scopeCats = p.book().categories().stream().filter(c -> p.scope().contains(c.id())).toList();
        List<SnapshotRow> photos = new ArrayList<>();
        List<HistoryRow> history = new ArrayList<>();
        int missed = 0;
        for (UUID u : p.users()) {
            Person before = p.live().get(u);
            Person after = p.person(u, p.scope());
            Map<String, Object> cells = new LinkedHashMap<>();
            for (Column col : p.columns()) {
                CellOut b = before.cells().get(col.ref());
                CellOut a = after.cells().get(col.ref());
                // llegó a un bloque interior ya cerrado después de su cierre: tampoco entra en esta foto (no cuenta en ninguna)
                if (a.outsidePhoto()) continue;
                cells.put(col.ref().toString(), snapCell(a, col));
                if (b.closed()) continue;           // congelada por un bloque interior cerrado: su valor y su historial no cambian
                if ("MISSED".equals(a.state()) && "PENDING".equals(b.state()) && p.book().weighsIn(col, p.target())) missed++;
                history.add(new HistoryRow(u, col.ref(), toJson(value(b)), toJson(value(a))));
            }
            Map<String, Object> totals = new LinkedHashMap<>();
            for (Cat c : scopeCats) {
                Map<String, Object> t = new LinkedHashMap<>();
                t.put("official", total(after.official().categories().get(c.id())));
                t.put("preview", total(after.preview().categories().get(c.id())));
                totals.put(c.id().toString(), t);
            }
            photos.add(new SnapshotRow(u, toJson(cells), toJson(totals)));
        }
        UUID target = p.target().id();
        store.deleteSnapshots(target);
        store.insertSnapshots(target, photos);
        store.addHistory(p.model().course.id(), history, null, me, "CLOSE");
        int pinned = pin(p.model(), p.scope());
        store.markClosed(target, me);
        return new CloseResult(target, "CLOSED", p.target().version() + 1, photos.size(), missed, pinned);
    }

    /**
     * Fija en su lugar las tareas sin fila del alcance (fila {@code ACTIVITY} en la categoría donde las pone su fecha, con 0 % bajo un padre
     * {@code PERCENT}), para que un cambio de fecha posterior no las saque del bloque cerrado. Las que están bajo un bloque ya cerrado
     * llegaron después de su cierre y siguen fuera de su foto: no se fijan (Ruling 24).
     */
    private int pin(Model m, Set<UUID> scope) {
        int pinned = 0;
        for (Cat c : m.cats) {
            if (!scope.contains(c.id()) || m.inClosed(c)) continue;
            int next = m.itemsOf(c).size();
            for (ActivityColumn col : m.virtualIn(c)) {
                structureStore.insertItem(m.course.id(), new Itm(UUID.randomUUID(), c.id(), "ACTIVITY", col.itemId(), StructureService.cut(col.title()), null, null,
                        c.isPercent() ? ZERO : null, true, next++));
                pinned++;
            }
        }
        return pinned;
    }

    // ---- formato

    /**
     * Celda de la foto: {@code {state, points, max, label, exemptReason, forStudents}} con los números como texto; {@code forStudents}: la
     * columna era visible para los estudiantes al cerrar (la de la foto interior si la celda ya venía de una).
     */
    private static Map<String, Object> snapCell(CellOut c, Column col) {
        BigDecimal max = c.closed() && c.maxAtClose() != null ? c.maxAtClose() : col.maxPoints();
        boolean visible = c.forStudentsAtClose() != null ? c.forStudentsAtClose() : col.forStudents();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("state", c.state());
        out.put("points", c.points() == null ? null : c.points().toPlainString());
        out.put("max", max == null ? null : max.toPlainString());
        out.put("label", c.label());
        out.put("exemptReason", c.exemptReason());
        out.put("forStudents", visible);
        return out;
    }

    /** Total de la foto: {@code {ratio, definitive, pending, effectiveWeight}}; {@code ratio} nulo = sin nota. */
    private static Map<String, Object> total(Res r) {
        if (r == null) return null;
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ratio", r.ratio() == null ? null : r.ratio().toPlainString());
        out.put("definitive", r.definitive());
        out.put("pending", r.pending());
        out.put("effectiveWeight", r.effectiveWeight() == null ? null : r.effectiveWeight().toPlainString());
        return out;
    }

    /** Valor de una celda en el historial: las claves de las celdas ({@code points, label, exempt, reason}) más su {@code state}. */
    private static Map<String, Object> value(CellOut c) {
        return value(c.state(), c.points(), c.label(), c.exemptReason());
    }

    private static Map<String, Object> value(SnapCell c) {
        return value(c.state() == null ? "PENDING" : c.state(), c.points(), c.label(), c.exemptReason());
    }

    private static Map<String, Object> value(String state, BigDecimal points, String label, String exemptReason) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("state", state);
        out.put("points", points);
        out.put("label", label);
        out.put("exempt", "EXEMPT".equals(state));
        out.put("reason", exemptReason);
        return out;
    }

    private String toJson(Object value) { return json.writeValueAsString(value); }

    // ---- comunes

    private CourseView requireEditor(UUID courseId) {
        CourseView course = courses.require(courseId);
        if (!permissions.has(currentUser(), Capabilities.COURSE_UPDATE, course.nodeId())) throw new DomainException(ErrorCode.FORBIDDEN);
        return course;
    }

    /** {@code null} = la raíz; si no, un bloque del curso (404 si no es del curso, 422 si es otra categoría). */
    private static Cat target(Model m, UUID categoryId) {
        if (categoryId == null) return m.root;
        Cat c = m.cat(categoryId);
        if (!"BLOCK".equals(c.kind())) throw invalid("categoryId", "not_a_block");
        return c;
    }

    private static Set<UUID> scope(Model m, Cat target) {
        if (!target.isRoot()) return m.subtree(target);
        Set<UUID> all = new LinkedHashSet<>();
        m.cats.forEach(c -> all.add(c.id()));
        return all;
    }

    private static void checkVersion(Cat c, Long version) {
        if (version != null && version != c.version()) throw new DomainException(ErrorCode.GRADEBOOK_CONFLICT);
    }

    private static String reason(String raw) {
        String r = raw == null ? null : raw.strip();
        if (r == null || r.isEmpty()) throw invalid("reason", "required");
        if (r.codePointCount(0, r.length()) > CellService.MAX_REASON) throw invalid("reason", "too_long");
        return r;
    }

    /** Nombre para mostrar de cada persona, ordenadas por nombre (sin distinguir mayúsculas ni acentos) y luego por id. */
    private Map<UUID, String> names(List<UUID> ids) {
        List<UserAccount> list = new ArrayList<>(accounts.findAllById(new LinkedHashSet<>(ids)));
        list.sort(Comparator.comparing((UserAccount a) -> fold(display(a))).thenComparing(UserAccount::id));
        return list.stream().collect(Collectors.toMap(UserAccount::id, ClosingService::display, (a, b) -> a, LinkedHashMap::new));
    }

    private static String display(UserAccount a) {
        return a.displayName() == null || a.displayName().isBlank() ? a.username() : a.displayName();
    }

    private static String fold(String s) {
        return Normalizer.normalize(s == null ? "" : s, Normalizer.Form.NFD).replaceAll("\\p{M}", "").toLowerCase(Locale.ROOT);
    }

    private static UUID currentUser() { return AuthenticatedPrincipal.current().userId(); }
}
