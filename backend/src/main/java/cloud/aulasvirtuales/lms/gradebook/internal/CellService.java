package cloud.aulasvirtuales.lms.gradebook.internal;

import static cloud.aulasvirtuales.lms.gradebook.internal.ValidationErrors.invalid;

import cloud.aulasvirtuales.lms.access.Capabilities;
import cloud.aulasvirtuales.lms.access.Permissions;
import cloud.aulasvirtuales.lms.catalog.CourseView;
import cloud.aulasvirtuales.lms.catalog.Courses;
import cloud.aulasvirtuales.lms.enrollment.CourseGroups;
import cloud.aulasvirtuales.lms.enrollment.Enrollments;
import cloud.aulasvirtuales.lms.gradebook.GradebookPersonChanged;
import cloud.aulasvirtuales.lms.gradebook.internal.CellStore.HistoryRow;
import cloud.aulasvirtuales.lms.gradebook.internal.CellStore.Key;
import cloud.aulasvirtuales.lms.gradebook.internal.CellStore.Row;
import cloud.aulasvirtuales.lms.gradebook.internal.CellStore.Value;
import cloud.aulasvirtuales.lms.gradebook.internal.StructureService.Model;
import cloud.aulasvirtuales.lms.gradebook.internal.StructureStore.Cat;
import cloud.aulasvirtuales.lms.gradebook.internal.StructureStore.Itm;
import cloud.aulasvirtuales.lms.grading.ActivityGradeSource.ActivityColumn;
import cloud.aulasvirtuales.lms.identity.UserAccount;
import cloud.aulasvirtuales.lms.identity.UserAccounts;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;

/**
 * Class: CellService
 *
 * Celdas del libro (spec frente E §4-§6, §9, §10): calificar ítems manuales y cualitativos, exonerar cualquier ítem (también una tarea,
 * con o sin fila) y el historial de cada celda. La nota de una tarea vive en su módulo: aquí solo se exonera.
 *
 * Escribir exige {@code assignment:grade} en el curso (403; {@code grades:viewall} nunca escribe), un curso editable (409
 * {@code COURSE_READ_ONLY}) y que la persona sea estudiante del curso en cualquier estado de matrícula y la vea quien califica (404, como
 * al calificar una tarea). Los bloqueos van siempre en el mismo orden: raíz del libro compartida (un cambio de estructura la toma
 * exclusiva), fila del ítem compartida (máximo y etiquetas vigentes al validar) y la celda. Un bloque cerrado, o un antecesor cerrado del
 * lugar del ítem (también el de una tarea colocada por su fecha), responde 409 {@code GRADEBOOK_BLOCK_CLOSED} a quien tiene foto de él;
 * quien no la tiene (se matriculó después del cierre) sí se califica allí (Ruling 44). La versión es optimista:
 * una celda que no existe tiene la 0; otra versión responde 409 {@code GRADEBOOK_CONFLICT} con el valor actual en {@code current}. Cada
 * cambio deja una fila de historial y publica {@link GradebookPersonChanged} en la misma transacción; una escritura que no cambia nada no
 * deja rastro ni sube la versión.
 */
@Service
public class CellService {

    static final int MAX_REASON = 500;

    /** Exactamente uno de {@code itemId} (la fila del ítem, o la tarea) y {@code activityItemId}; {@code points} o {@code label} nulos vacían. */
    public record CellInput(UUID itemId, UUID activityItemId, UUID userId, BigDecimal points, String label, Long version) { }

    /** {@code reason}: obligatorio (1..500) al exonerar; al quitar la exoneración se ignora. */
    public record ExemptInput(UUID itemId, UUID activityItemId, UUID userId, Boolean exempt, String reason, Long version) { }

    /** El valor de una celda; {@code ref}: el ítem manual o cualitativo, o la tarea. {@code version} 0 = no existe. */
    public record CellView(UUID ref, UUID userId, BigDecimal points, String label, boolean exempt, String reason, long version) { }

    /** Un cambio: {@code before}/{@code after} son {@code {points, label, exempt, reason}}. */
    public record HistoryEntry(UUID id, Instant at, String source, String reason, UUID actorId, String actorName, JsonNode before, JsonNode after) { }

    /** A qué ítem va la escritura: la fila (manual o cualitativo, o la de una tarea si la tiene) y el lugar donde está. */
    private record Target(Key key, Itm row, Cat placement, boolean activity) { }

    private final Courses courses;
    private final Permissions permissions;
    private final CourseGroups groups;
    private final Enrollments enrollments;
    private final UserAccounts accounts;
    private final StructureService structure;
    private final StructureStore structureStore;
    private final CellStore store;
    private final GradebookReadStore readStore;
    private final ApplicationEventPublisher events;

    public CellService(Courses courses, Permissions permissions, CourseGroups groups, Enrollments enrollments, UserAccounts accounts,
                       StructureService structure, StructureStore structureStore, CellStore store, GradebookReadStore readStore,
                       ApplicationEventPublisher events) {
        this.courses = courses;
        this.permissions = permissions;
        this.groups = groups;
        this.enrollments = enrollments;
        this.accounts = accounts;
        this.structure = structure;
        this.structureStore = structureStore;
        this.store = store;
        this.readStore = readStore;
        this.events = events;
    }

    // ---- calificar

    /**
     * Function: grade
     *
     * Puntos en un ítem {@code MANUAL} ([0, máximo], 2 decimales) o una etiqueta suya en un {@code QUALITATIVE}; nulo vacía la celda.
     */
    @Transactional
    public CellView grade(UUID courseId, CellInput in) {
        CourseView course = beginWrite(courseId);
        String idField = requireOneItem(in.itemId(), in.activityItemId());
        UUID userId = requirePerson(course, in.userId(), true);
        Model m = lockBook(course);
        Target target = resolve(m, in.itemId(), in.activityItemId());
        if (target.activity()) throw invalid(idField, "activity_read_only");
        requireOpen(m, target, userId);
        Itm item = structureStore.itemForShare(target.row().id()).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        BigDecimal points = null;
        String label = null;
        if ("MANUAL".equals(item.source())) {
            if (clean(in.label()) != null) throw invalid("label", "not_allowed");
            points = points(in.points(), item.maxPoints());
        } else if ("QUALITATIVE".equals(item.source())) {
            if (in.points() != null) throw invalid("points", "not_allowed");
            label = label(in.label(), item.labels());
        } else {
            throw invalid(idField, "not_gradable");     // una fuente nueva tendrá su propia regla; nunca se valida como otra
        }
        Optional<Row> current = store.lock(target.key(), userId);
        Value before = check(target.key(), userId, current, in.version());
        Value after = new Value(points, label, before.exempt(), before.reason());
        return write(course, target.key(), userId, current, before, after, null, "GRID");
    }

    // ---- importar

    /**
     * Function: importCell
     *
     * Una celda de la importación CSV (Ruling 32): {@code points} (ítem manual) o {@code label} (cualitativo), ya validados contra el
     * ítem. Quien llama ya comprobó el permiso, el curso editable, que la persona es estudiante visible y el bloque abierto, y tiene la raíz
     * y la fila del ítem compartidas (en ese orden, los ítems por id). Sin versión: gana la última escritura; la exoneración se conserva.
     * Pasa por la misma escritura que la cuadrícula: si el valor no cambia no escribe nada; si cambia, una fila de historial con origen
     * {@code IMPORT} y {@link GradebookPersonChanged}. {@code true} si escribió.
     */
    public boolean importCell(CourseView course, UUID itemId, UUID userId, BigDecimal points, String label) {
        Key key = new Key(itemId, null);
        Optional<Row> current = store.lock(key, userId);
        Value before = current.map(Row::value).orElse(Value.EMPTY);
        Value after = new Value(points, label, before.exempt(), before.reason());
        if (after.sameAs(before)) return false;
        write(course, key, userId, current, before, after, null, "IMPORT");
        return true;
    }

    // ---- exonerar

    /**
     * Function: exempt
     *
     * Exonera (con motivo) o quita la exoneración de cualquier ítem: manual, cualitativo o tarea (por su id o por el de su fila).
     */
    @Transactional
    public CellView exempt(UUID courseId, ExemptInput in) {
        CourseView course = beginWrite(courseId);
        requireOneItem(in.itemId(), in.activityItemId());
        if (in.exempt() == null) throw invalid("exempt", "required");
        String reason = null;
        if (in.exempt()) {
            reason = clean(in.reason());
            if (reason == null) throw invalid("reason", "required");
            if (reason.codePointCount(0, reason.length()) > MAX_REASON) throw invalid("reason", "too_long");
        }
        UUID userId = requirePerson(course, in.userId(), true);
        Model m = lockBook(course);
        Target target = resolve(m, in.itemId(), in.activityItemId());
        requireOpen(m, target, userId);
        if (target.row() != null && structureStore.itemForShare(target.row().id()).isEmpty()) throw new DomainException(ErrorCode.NOT_FOUND);
        Optional<Row> current = store.lock(target.key(), userId);
        Value before = check(target.key(), userId, current, in.version());
        Value after = new Value(before.points(), before.label(), in.exempt(), reason);
        return write(course, target.key(), userId, current, before, after, reason, "EXEMPT");
    }

    // ---- historial

    /**
     * Function: history
     *
     * Historial de una celda ({@code ref}: el ítem, la tarea o la fila de la tarea, como al escribir), lo más reciente primero. Con {@code assignment:grade} (las personas que ve)
     * o {@code grades:viewall} (todas); 403 al resto, 404 si la persona no es estudiante del curso o no la ve.
     */
    @Transactional(readOnly = true)
    public List<HistoryEntry> history(UUID courseId, UUID ref, UUID userId) {
        CourseView course = courses.require(courseId);
        UUID me = currentUser();
        boolean viewAll = permissions.has(me, Capabilities.GRADES_VIEWALL, course.nodeId());
        if (!viewAll && !permissions.has(me, Capabilities.ASSIGNMENT_GRADE, course.nodeId())) throw new DomainException(ErrorCode.FORBIDDEN);
        if (ref == null) throw invalid("ref", "required");
        requirePerson(course, userId, !viewAll);
        // como al escribir: la fila de una tarea lleva a la tarea; algo que no es de este curso, 404
        UUID cell = resolve(structure.readModel(course, Instant.now(), false), ref, null).key().ref();
        List<HistoryRow> rows = store.history(courseId, userId, cell);
        Set<UUID> actors = new LinkedHashSet<>();
        rows.forEach(r -> { if (r.actorId() != null) actors.add(r.actorId()); });
        Map<UUID, String> names = new HashMap<>();
        for (UserAccount a : accounts.findAllById(actors)) {
            names.put(a.id(), a.displayName() == null || a.displayName().isBlank() ? a.username() : a.displayName());
        }
        return rows.stream().map(r -> new HistoryEntry(r.id(), r.at(), r.source(), r.reason(), r.actorId(), names.get(r.actorId()), r.before(), r.after()))
                .toList();
    }

    // ---- pasos comunes

    private CourseView beginWrite(UUID courseId) {
        CourseView course = courses.require(courseId);
        if (!permissions.has(currentUser(), Capabilities.ASSIGNMENT_GRADE, course.nodeId())) throw new DomainException(ErrorCode.FORBIDDEN);
        course.requireWritable();
        return course;
    }

    private static String requireOneItem(UUID itemId, UUID activityItemId) {
        if (itemId == null && activityItemId == null) throw invalid("itemId", "required");
        if (itemId != null && activityItemId != null) throw invalid("itemId", "one_of");
        return itemId != null ? "itemId" : "activityItemId";
    }

    /** Estudiante del curso (cualquier estado de matrícula) y, si {@code byGroups}, visible para quien mira según sus paralelos; si no, 404. */
    private UUID requirePerson(CourseView course, UUID userId, boolean byGroups) {
        if (userId == null) throw invalid("userId", "required");
        if (!enrollments.isStudentAnyState(userId, course.id())) throw new DomainException(ErrorCode.NOT_FOUND);
        if (byGroups && !groups.canSeePerson(currentUser(), course.id(), userId)) throw new DomainException(ErrorCode.NOT_FOUND);
        return userId;
    }

    /**
     * Raíz compartida y el libro leído después: la estructura no cambia hasta el final de la transacción. Si el curso aún no tiene libro,
     * leerlo lo crea (la raíz por defecto) como la primera lectura de la estructura, y la raíz queda tomada.
     */
    private Model lockBook(CourseView course) {
        structureStore.shareRoot(course.id());
        return structure.readModel(course, Instant.now(), true);
    }

    /**
     * {@code itemId}: la fila de un ítem (manual, cualitativo o tarea con fila) o una tarea sin fila; {@code activityItemId}: una tarea del
     * curso. La celda de una tarea cuelga siempre de la tarea, tenga fila o no. 404 si no es de este curso.
     */
    private static Target resolve(Model m, UUID itemId, UUID activityItemId) {
        if (itemId != null) {
            Optional<Itm> row = m.row(itemId);
            if (row.isPresent() && !row.get().isActivity()) return new Target(new Key(row.get().id(), null), row.get(), m.cat(row.get().categoryId()), false);
            UUID task = row.map(Itm::activityItemId).orElse(itemId);
            return task(m, task);
        }
        return task(m, activityItemId);
    }

    private static Target task(Model m, UUID activityItemId) {
        ActivityColumn col = m.virtual(activityItemId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        Optional<Itm> row = m.items.stream().filter(i -> i.isActivity() && activityItemId.equals(i.activityItemId())).findFirst();
        Cat placement = row.map(r -> m.cat(r.categoryId())).orElseGet(() -> m.placementOf(col));
        return new Target(new Key(null, activityItemId), row.orElse(null), placement, true);
    }

    /**
     * Un bloque cerrado (o bajo uno) no se escribe para quien tiene foto de él: la foto manda (409). Quien no tiene ninguna foto entre el
     * lugar del ítem y la raíz se matriculó después del cierre: ese bloque se le calcula en vivo (Ruling 16) y sus celdas se escriben, o su
     * nota nunca llegaría a ser definitiva (Ruling 44). Al cerrar otra vez (o cerrar el curso) entra en la foto y queda bloqueada.
     */
    private void requireOpen(Model m, Target target, UUID userId) {
        if (!m.inClosed(target.placement())) return;
        if (!readStore.snapshots(m.closedOnPath(target.placement()), List.of(userId)).isEmpty()) {
            throw new DomainException(ErrorCode.GRADEBOOK_BLOCK_CLOSED);
        }
    }

    /** El valor actual (vacío si no existe, versión 0) si la versión que trae el cliente es la vigente; si no, 409 con el valor actual. */
    private static Value check(Key key, UUID userId, Optional<Row> current, Long version) {
        long have = current.map(Row::version).orElse(0L);
        long sent = version == null ? 0L : version;
        if (sent != have) throw conflict(key, userId, current);
        return current.map(Row::value).orElse(Value.EMPTY);
    }

    private static DomainException conflict(Key key, UUID userId, Optional<Row> current) {
        return new DomainException(ErrorCode.GRADEBOOK_CONFLICT).withProperty("current", view(key, userId, current));
    }

    /**
     * Guarda el cambio con su historial y su evento; sin cambio no escribe nada. Una celda que queda vacía sigue como fila (sin nada) y
     * su versión sube: nunca vuelve atrás, así un cliente con una versión vieja no pisa lo que se escribió después de vaciarla.
     */
    private CellView write(CourseView course, Key key, UUID userId, Optional<Row> current, Value before, Value after, String reason, String source) {
        if (after.sameAs(before)) return view(key, userId, current);
        UUID me = currentUser();
        Optional<Row> saved;
        if (current.isEmpty()) {
            if (!store.insert(course.id(), key, userId, after, me)) throw conflict(key, userId, store.lock(key, userId));    // otra la creó antes
            saved = store.lock(key, userId);
        } else {
            store.update(current.get().id(), after, me);
            saved = store.lock(key, userId);
        }
        store.addHistory(course.id(), userId, key.ref(), before, after, reason, me, source);
        events.publishEvent(new GradebookPersonChanged(course.id(), userId, Instant.now()));
        return view(key, userId, saved);
    }

    private static CellView view(Key key, UUID userId, Optional<Row> row) {
        Value v = row.map(Row::value).orElse(Value.EMPTY);
        return new CellView(key.ref(), userId, v.points(), v.label(), v.exempt(), v.reason(), row.map(Row::version).orElse(0L));
    }

    // ---- valores

    private static BigDecimal points(BigDecimal raw, BigDecimal max) {
        if (raw == null) return null;
        if (raw.signum() < 0) throw invalid("points", "negative");
        if (raw.stripTrailingZeros().scale() > 2) throw invalid("points", "too_many_decimals");
        if (max == null || raw.compareTo(max) > 0) throw invalid("points", "above_max", Map.of("max", max == null ? BigDecimal.ZERO : max));
        return raw.setScale(2);
    }

    private static String label(String raw, List<String> labels) {
        String l = clean(raw);
        if (l == null) return null;
        if (labels == null || !labels.contains(l)) throw invalid("label", "not_a_label");
        return l;
    }

    private static String clean(String raw) {
        if (raw == null) return null;
        String s = raw.strip();
        return s.isEmpty() ? null : s;
    }

    private static UUID currentUser() { return AuthenticatedPrincipal.current().userId(); }
}
