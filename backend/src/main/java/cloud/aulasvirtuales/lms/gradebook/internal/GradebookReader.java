package cloud.aulasvirtuales.lms.gradebook.internal;

import cloud.aulasvirtuales.lms.access.Capabilities;
import cloud.aulasvirtuales.lms.access.Permissions;
import cloud.aulasvirtuales.lms.catalog.CourseView;
import cloud.aulasvirtuales.lms.catalog.Courses;
import cloud.aulasvirtuales.lms.enrollment.CourseGroups;
import cloud.aulasvirtuales.lms.enrollment.Enrollments;
import cloud.aulasvirtuales.lms.enrollment.GroupRef;
import cloud.aulasvirtuales.lms.gradebook.CourseGradebook;
import cloud.aulasvirtuales.lms.gradebook.GradingScheme;
import cloud.aulasvirtuales.lms.gradebook.internal.CourseBook.BookCell;
import cloud.aulasvirtuales.lms.gradebook.internal.CourseBook.CellOut;
import cloud.aulasvirtuales.lms.gradebook.internal.CourseBook.Column;
import cloud.aulasvirtuales.lms.gradebook.internal.CourseBook.Computed;
import cloud.aulasvirtuales.lms.gradebook.internal.CourseBook.Person;
import cloud.aulasvirtuales.lms.gradebook.internal.CourseBook.Res;
import cloud.aulasvirtuales.lms.gradebook.internal.CourseBook.Snapshot;
import cloud.aulasvirtuales.lms.gradebook.internal.StructureStore.Cat;
import cloud.aulasvirtuales.lms.grading.ActivityGradeSource.ActivityCell;
import cloud.aulasvirtuales.lms.grading.ActivityGrades;
import cloud.aulasvirtuales.lms.identity.UserAccount;
import cloud.aulasvirtuales.lms.identity.UserAccounts;
import cloud.aulasvirtuales.lms.material.ItemKind;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.text.Normalizer;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Class: GradebookReader
 *
 * Lectura del libro (spec frente E §5, §6, §8, §9): la cuadrícula del docente, «Mis notas» del estudiante (un curso y la lista de sus
 * cursos) y la nota oficial para otros módulos. Una lectura = estructura + una consulta de la fuente de tareas + celdas del libro +
 * fotos de cierre, y el cálculo en memoria con {@link CourseBook}. Los valores se muestran en la escala de la institución, redondeados a 2
 * decimales (mitad hacia arriba) con su equivalencia; la comparación con la nota mínima usa el valor exacto.
 */
@Service
public class GradebookReader implements CourseGradebook {

    static final int PAGE_SIZE = 50;

    /**
     * Una nota para mostrar. {@code ratio}: 0..1 exacto, nulo = sin nota (nunca 0); {@code value}: en la escala, a 2 decimales;
     * {@code label}: equivalencia cualitativa; {@code passed}: alcanza la nota mínima (nulo sin nota).
     */
    public record Grade(BigDecimal ratio, BigDecimal value, String label, Boolean passed, boolean definitive, int pending) { }

    public record Totals(Grade official, Grade preview) { }

    /** {@code weightsSum}: suma de los porcentajes de sus hijos (solo {@code PERCENT}). */
    public record GridCategory(UUID id, UUID parentId, int depth, String kind, String name, String method, BigDecimal weight, BigDecimal weightsSum,
                               String status) { }

    /**
     * {@code ref}: la tarea o la fila del ítem; es la clave de las celdas de cada fila. {@code addedAfterClose}: tarea que llegó por su
     * fecha a un bloque ya cerrado; la foto manda y no cuenta en él hasta reabrirlo y volver a cerrarlo (Ruling 24). {@code kind}: el tipo
     * de la actividad (nulo en ítems del libro); {@code marksVisible}: {@code false} si los estudiantes aún no ven sus notas (la columna queda
     * fuera de la vista oficial).
     */
    public record GridColumn(UUID ref, UUID itemId, UUID activityItemId, String source, String name, UUID categoryId, BigDecimal maxPoints,
                             List<String> labels, BigDecimal weight, boolean published, Boolean live, boolean virtual, boolean addedAfterClose,
                             ItemKind kind, boolean marksVisible) { }

    public record GridWarning(UUID categoryId, String reason, BigDecimal sum) { }

    /** {@code closed}: el valor es el de la foto del bloque cerrado; {@code maxAtClose}: el máximo que tenía al cerrarse. */
    public record CellView(String state, BigDecimal points, String label, String exemptReason, boolean closed, BigDecimal maxAtClose,
                           boolean changedAfterClose, Long version) { }

    /**
     * {@code enrolment}: ACTIVE, SUSPENDED o EXPIRED (se listan todos los estados, Ruling 17); {@code categories}: totales de cada
     * categoría salvo la raíz (que son {@code official} y {@code preview}).
     */
    public record GridRow(UUID userId, String name, String enrolment, Map<UUID, CellView> cells, Map<UUID, Totals> categories, Grade official, Grade preview,
                          int ungradedSubmissions) { }

    public record GridView(int scale, BigDecimal passing, List<GridCategory> categories, List<GridColumn> columns, List<GridWarning> warnings,
                           List<GridRow> rows, int page, int size, int totalRows) { }

    /** {@code kind}: el tipo de la actividad (nulo en ítems del libro). */
    public record MyItem(UUID ref, String source, String name, BigDecimal maxPoints, List<String> labels, BigDecimal weight, BigDecimal effectiveWeight,
                         String state, BigDecimal points, String label, String exemptReason, String feedback, boolean closed, ItemKind kind) { }

    /** {@code effectiveWeight}: lo que vale de verdad en su padre tras repartir lo que aún no cuenta («Trimestre 1 vale 33,33 %»). */
    public record MyCategory(UUID id, String kind, String name, String method, BigDecimal weight, BigDecimal effectiveWeight, boolean closed,
                             Grade total, List<MyCategory> categories, List<MyItem> items) { }

    public record MyGrades(UUID courseId, String shortName, String fullName, int scale, BigDecimal passing, Grade official, int ungradedSubmissions,
                           MyCategory root) { }

    public record MyCourseGrade(UUID courseId, String shortName, String fullName, int scale, BigDecimal passing, Grade official,
                                int ungradedSubmissions) { }

    private record Student(UUID id, String name, String key, UserAccount account) { }

    /** Todas las filas que ve quien exporta, con el libro y el esquema con que se calcularon (para {@link GradebookCsv}). */
    record Sheet(CourseView course, CourseBook book, GradingScheme scheme, List<SheetRow> rows) { }

    record SheetRow(UserAccount account, String name, Person person) { }

    /** Datos de un grupo de personas para un libro: celdas de las tareas, del libro y fotos. */
    private record Loaded(Map<UUID, Map<UUID, ActivityCell>> activity, Map<UUID, Map<UUID, BookCell>> book, Map<UUID, Map<UUID, Snapshot>> snapshots) {
        Person person(CourseBook b, UUID userId) {
            return b.compute(activity.getOrDefault(userId, Map.of()), book.getOrDefault(userId, Map.of()), snapshots.getOrDefault(userId, Map.of()));
        }
    }

    private final Courses courses;
    private final Permissions permissions;
    private final CourseGroups groups;
    private final Enrollments enrollments;
    private final UserAccounts accounts;
    private final StructureService structure;
    private final ActivityGrades activities;
    private final GradebookReadStore store;
    private final SettingsService settings;

    public GradebookReader(Courses courses, Permissions permissions, CourseGroups groups, Enrollments enrollments, UserAccounts accounts,
                           StructureService structure, ActivityGrades activities, GradebookReadStore store, SettingsService settings) {
        this.courses = courses;
        this.permissions = permissions;
        this.groups = groups;
        this.enrollments = enrollments;
        this.accounts = accounts;
        this.structure = structure;
        this.activities = activities;
        this.store = store;
        this.settings = settings;
    }

    // ---- cuadrícula del docente

    /**
     * Function: grid
     *
     * Cuadrícula de 50 en 50 ({@code page} desde 0), ordenada por nombre: los estudiantes del curso en cualquier estado de matrícula
     * (vigente, suspendida o vencida; Ruling 17). {@code assignment:grade} ve los que le dejan sus paralelos (regla de {@code
     * canSeePerson}); {@code grades:viewall} ve a todos sin calificar; el resto, 403. {@code group}: ausente, {@code none} o un paralelo (otra
     * cosa ⇒ 422); {@code q}: busca en nombre, usuario o correo sin distinguir mayúsculas ni acentos. Como la estructura, la primera lectura
     * puede crear la raíz por defecto del libro (Ruling 8 revisado).
     */
    @Transactional
    public GridView grid(UUID courseId, String group, String q, Integer page) {
        CourseView course = courses.require(courseId);
        UUID me = currentUser();
        boolean viewAll = permissions.has(me, Capabilities.GRADES_VIEWALL, course.nodeId());
        if (!viewAll && !permissions.has(me, Capabilities.ASSIGNMENT_GRADE, course.nodeId())) throw new DomainException(ErrorCode.FORBIDDEN);
        UUID wanted = CourseGroups.parseGroup(group);
        Instant now = Instant.now();
        Map<UUID, String> enrolment = enrollments.studentEnrolmentStates(courseId, now);
        List<Student> roster = roster(inGroup(courseId, visibleRows(me, viewAll, courseId, enrolment.keySet()), wanted), q);
        int p = page == null ? 0 : Math.max(0, page);
        List<Student> slice = roster.subList(Math.min(roster.size(), p * PAGE_SIZE), Math.min(roster.size(), (p + 1) * PAGE_SIZE));
        List<UUID> sliceIds = slice.stream().map(Student::id).toList();

        CourseBook book = new CourseBook(structure.readModel(course, now, true));
        Loaded data = load(book, courseId, sliceIds, now);
        GradingScheme scheme = settings.effectiveScheme(courseId);

        List<GridRow> rows = new ArrayList<>();
        for (Student s : slice) {
            Person person = data.person(book, s.id());
            Map<UUID, CellView> cells = new LinkedHashMap<>();
            person.cells().forEach((ref, c) -> cells.put(ref, new CellView(c.state(), c.points(), c.label(), c.exemptReason(), c.closed(), c.maxAtClose(),
                    c.changedAfterClose(), c.version())));
            Map<UUID, Totals> totals = new LinkedHashMap<>();
            for (Cat c : book.categories()) {
                if (c.isRoot()) continue;
                totals.put(c.id(), new Totals(grade(person.official().categories().get(c.id()), scheme), grade(person.preview().categories().get(c.id()), scheme)));
            }
            rows.add(new GridRow(s.id(), s.name(), enrolment.get(s.id()), cells, totals, grade(person.official().root(), scheme), grade(person.preview().root(), scheme),
                    person.preview().ungradedSubmissions()));
        }
        return new GridView(scheme.scale(), scheme.passing(), gridCategories(book), gridColumns(book),
                book.warnings().stream().map(w -> new GridWarning(w.categoryId(), w.reason(), w.sum())).toList(), rows, p, PAGE_SIZE, roster.size());
    }

    /**
     * Todas las filas de la cuadrícula (la misma regla: cualquier estado de matrícula, paralelos de quien mira, {@code group}), por
     * nombre, sin búsqueda ni páginas, para exportar. Los mismos permisos que {@link #grid}; como ella, puede crear la raíz por defecto
     * (Ruling 8 revisado).
     */
    @Transactional
    public Sheet sheet(UUID courseId, String group) {
        CourseView course = courses.require(courseId);
        UUID me = currentUser();
        boolean viewAll = permissions.has(me, Capabilities.GRADES_VIEWALL, course.nodeId());
        if (!viewAll && !permissions.has(me, Capabilities.ASSIGNMENT_GRADE, course.nodeId())) throw new DomainException(ErrorCode.FORBIDDEN);
        UUID wanted = CourseGroups.parseGroup(group);
        Instant now = Instant.now();
        Set<UUID> students = enrollments.studentEnrolmentStates(courseId, now).keySet();
        List<Student> roster = roster(inGroup(courseId, visibleRows(me, viewAll, courseId, students), wanted), null);
        CourseBook book = new CourseBook(structure.readModel(course, now, true));
        Loaded data = load(book, courseId, roster.stream().map(Student::id).toList(), now);
        List<SheetRow> rows = roster.stream().map(s -> new SheetRow(s.account(), s.name(), data.person(book, s.id()))).toList();
        return new Sheet(course, book, settings.effectiveScheme(courseId), rows);
    }

    /** Los estudiantes que son filas para quien mira: todos con {@code grades:viewall} o sin restricción de paralelos; si no, los suyos. */
    private Collection<UUID> visibleRows(UUID me, boolean viewAll, UUID courseId, Set<UUID> students) {
        return !viewAll && groups.isRestricted(me, courseId) ? groups.visibleStudents(me, courseId, students) : students;
    }

    /** De estos estudiantes, los del paralelo pedido ({@code null} = todos, {@code NO_GROUP} = sin paralelo). */
    private List<UUID> inGroup(UUID courseId, Collection<UUID> students, UUID group) {
        List<UUID> all = List.copyOf(students);
        if (group == null || all.isEmpty()) return all;
        Map<UUID, List<GroupRef>> of = groups.groupsByUser(courseId, all);
        return all.stream().filter(u -> {
            List<GroupRef> mine = of.getOrDefault(u, List.of());
            return CourseGroups.NO_GROUP.equals(group) ? mine.isEmpty() : mine.stream().anyMatch(g -> g.id().equals(group));
        }).toList();
    }

    private List<Student> roster(List<UUID> ids, String q) {
        String needle = q == null || q.isBlank() ? null : fold(q.strip());
        List<Student> out = new ArrayList<>();
        for (UserAccount a : accounts.findAllById(new LinkedHashSet<>(ids))) {
            String name = a.displayName() == null || a.displayName().isBlank() ? a.username() : a.displayName();
            if (needle != null && !fold(name).contains(needle) && !fold(a.username()).contains(needle) && !fold(a.email()).contains(needle)) continue;
            out.add(new Student(a.id(), name, fold(name), a));
        }
        out.sort(Comparator.comparing(Student::key).thenComparing(Student::id));
        return out;
    }

    private static List<GridCategory> gridCategories(CourseBook book) {
        List<GridCategory> out = new ArrayList<>();
        Map<UUID, Cat> byId = new HashMap<>();
        book.categories().forEach(c -> byId.put(c.id(), c));
        for (Cat c : book.categories()) {
            Cat parent = c.parentId() == null ? null : byId.get(c.parentId());
            BigDecimal weight = parent != null && parent.isPercent() ? nz(c.weight()) : null;
            out.add(new GridCategory(c.id(), c.parentId(), book.depth(c), c.kind(), c.name(), c.method(), weight, book.weightsSum(c), c.status()));
        }
        return out;
    }

    private static List<GridColumn> gridColumns(CourseBook book) {
        return book.columns().stream().map(c -> new GridColumn(c.ref(), c.rowId(), c.activityItemId(), c.source(), c.name(), c.categoryId(), c.maxPoints(),
                c.labels(), c.weight(), c.published(), c.live(), c.virtual(), c.addedAfterClose(), c.kind(), c.marksVisible())).toList();
    }

    // ---- «Mis notas»

    /**
     * Function: mine
     *
     * Notas del estudiante en el curso (cualquier estado de matrícula; 403 si no es estudiante): solo lo publicado, con cómo se compone.
     */
    @Transactional(readOnly = true)
    public MyGrades mine(UUID courseId) {
        CourseView course = courses.require(courseId);
        UUID me = currentUser();
        if (courses.isHiddenFor(courseId, me)) throw new DomainException(ErrorCode.NOT_FOUND);
        if (!enrollments.isStudentAnyState(me, courseId)) throw new DomainException(ErrorCode.FORBIDDEN);
        Instant now = Instant.now();
        CourseBook book = new CourseBook(structure.readModel(course, now, false));
        Person person = load(book, courseId, List.of(me), now).person(book, me);
        GradingScheme scheme = settings.effectiveScheme(courseId);
        Computed official = person.official();
        return new MyGrades(course.id(), course.shortName(), course.fullName(), scheme.scale(), scheme.passing(), grade(official.root(), scheme),
                official.ungradedSubmissions(), myCategory(book, book.root(), null, person, scheme));
    }

    private MyCategory myCategory(CourseBook book, Cat c, Cat parent, Person person, GradingScheme scheme) {
        Res r = person.official().categories().get(c.id());
        List<MyCategory> kids = book.children(c).stream().map(k -> myCategory(book, k, c, person, scheme)).toList();
        List<MyItem> items = new ArrayList<>();
        for (Column col : book.columnsOf(c)) {
            CellOut cell = person.cells().get(col.ref());
            // dentro de un bloque cerrado, las columnas que veían los estudiantes al cerrar (Ruling 29); si no, las que ven ahora
            boolean visible = cell.forStudentsAtClose() != null ? cell.forStudentsAtClose() : col.forStudents();
            if (!visible) continue;
            Res ir = person.official().items().get(col.ref());
            items.add(new MyItem(col.ref(), col.source(), col.name(), col.maxPoints(), col.labels(), col.weight(), ir == null ? null : ir.effectiveWeight(),
                    cell.state(), cell.points(), cell.label(), cell.exemptReason(), cell.feedback(), cell.closed(), col.kind()));
        }
        BigDecimal weight = parent != null && parent.isPercent() ? nz(c.weight()) : null;
        return new MyCategory(c.id(), c.kind(), c.name(), c.method(), weight, r == null ? null : r.effectiveWeight(), c.isClosed(), grade(r, scheme), kids,
                items);
    }

    /**
     * Function: myCourses
     *
     * Los cursos en los que es estudiante (cualquier estado de matrícula, no ocultos para él), por nombre, con su nota oficial en la escala
     * de cada curso. Un número fijo de consultas sea cuál sea el número de cursos: cursos, ocultos, estructuras, tareas, celdas, fotos y
     * esquemas se leen para todos a la vez y cada libro se calcula en memoria.
     */
    @Transactional(readOnly = true)
    public List<MyCourseGrade> myCourses() {
        UUID me = currentUser();
        Instant now = Instant.now();
        List<UUID> ids = enrollments.studentCourseIdsAnyState(me);
        if (ids.isEmpty()) return List.of();
        Set<UUID> hidden = courses.hiddenForAmong(ids, me);
        List<CourseView> list = new ArrayList<>(courses.findAll(ids).stream().filter(c -> !hidden.contains(c.id())).toList());
        list.sort(Comparator.comparing((CourseView c) -> fold(c.fullName())).thenComparing(CourseView::id));
        List<UUID> shown = list.stream().map(CourseView::id).toList();
        Map<UUID, StructureService.Model> models = structure.readModels(list, now);
        Map<UUID, CourseBook> books = new HashMap<>();
        Set<UUID> closed = new HashSet<>();
        for (CourseView c : list) {
            CourseBook b = new CourseBook(models.get(c.id()));
            books.put(c.id(), b);
            closed.addAll(b.closedCategoryIds());
        }
        Map<UUID, Map<UUID, ActivityCell>> activity = activities.cellsOf(me, shown, now);
        Map<UUID, Map<UUID, BookCell>> book = store.cellsOfUser(me, shown);
        Map<UUID, Snapshot> photos = store.snapshots(closed, List.of(me)).getOrDefault(me, Map.of());
        Map<UUID, GradingScheme> schemes = settings.effectiveSchemes(shown);
        List<MyCourseGrade> out = new ArrayList<>();
        for (CourseView c : list) {
            Computed official = books.get(c.id()).compute(activity.getOrDefault(c.id(), Map.of()), book.getOrDefault(c.id(), Map.of()), photos).official();
            GradingScheme scheme = schemes.get(c.id());
            out.add(new MyCourseGrade(c.id(), c.shortName(), c.fullName(), scheme.scale(), scheme.passing(), grade(official.root(), scheme),
                    official.ungradedSubmissions()));
        }
        return out;
    }

    // ---- puerto para otros módulos

    @Override
    @Transactional(readOnly = true)
    public Map<UUID, OfficialGrade> official(UUID courseId, Collection<UUID> userIds, Instant now) {
        CourseView course = courses.require(courseId);
        List<UUID> users = List.copyOf(new LinkedHashSet<>(userIds));
        Map<UUID, OfficialGrade> out = new LinkedHashMap<>();
        if (users.isEmpty()) return out;
        CourseBook book = new CourseBook(structure.readModel(course, now, false));
        Loaded data = load(book, courseId, users, now);
        for (UUID u : users) {
            Computed c = data.person(book, u).official();
            out.put(u, new OfficialGrade(c.root().ratio(), c.root().definitive(), c.root().pending(), c.ungradedSubmissions()));
        }
        return out;
    }

    @Override
    @Transactional(readOnly = true)
    public boolean hasGradedItems(UUID courseId, Instant now) {
        CourseBook book = new CourseBook(structure.readModel(courses.require(courseId), now, false));
        return book.columns().stream().anyMatch(c -> c.counts() && c.maxPoints() != null && c.maxPoints().signum() > 0);
    }

    @Override
    @Transactional(readOnly = true)
    public Set<UUID> exemptActivityItems(UUID courseId, UUID userId) {
        return store.exemptActivities(courseId, userId);
    }

    @Override
    @Transactional(readOnly = true)
    public Map<UUID, Set<UUID>> exemptActivityItems(UUID courseId, Collection<UUID> userIds) {
        return store.exemptActivities(courseId, userIds);
    }

    @Override
    @Transactional(readOnly = true)
    public Map<UUID, Set<UUID>> missedAtCourseClose(UUID courseId, Collection<UUID> userIds) {
        courses.require(courseId);
        return store.missedInClosedRoot(courseId, List.copyOf(new LinkedHashSet<>(userIds)));
    }

    @Override
    @Transactional(readOnly = true)
    public BigDecimal passingPercent(UUID courseId) {
        GradingScheme scheme = settings.effectiveScheme(courseId);
        // acotada: con escala 10 o 100 la división es exacta, pero una escala futura no exacta no puede lanzar ArithmeticException
        return scheme.passing().multiply(BigDecimal.valueOf(100)).divide(BigDecimal.valueOf(scheme.scale()), MathContext.DECIMAL64);
    }

    // ---- comunes

    private Loaded load(CourseBook book, UUID courseId, List<UUID> users, Instant now) {
        if (users.isEmpty()) return new Loaded(Map.of(), Map.of(), Map.of());
        return new Loaded(book.hasActivities() ? activities.cells(courseId, users, now) : Map.of(), store.cells(courseId, users),
                store.snapshots(book.closedCategoryIds(), users));
    }

    /**
     * Function: grade
     *
     * La nota en la escala: a 2 decimales (mitad hacia arriba) para mostrar; la nota mínima y la equivalencia se deciden con el valor
     * exacto, para que la etiqueta nunca contradiga a {@code passed} cerca de un límite.
     */
    static Grade grade(Res r, GradingScheme scheme) {
        if (r == null) return null;
        if (r.ratio() == null) return new Grade(null, null, null, null, r.definitive(), r.pending());
        BigDecimal exact = r.ratio().multiply(BigDecimal.valueOf(scheme.scale()));
        BigDecimal value = exact.setScale(2, RoundingMode.HALF_UP);
        return new Grade(r.ratio(), value, band(scheme, exact), exact.compareTo(scheme.passing()) >= 0, r.definitive(), r.pending());
    }

    /**
     * Function: band
     *
     * La última banda cuyo {@code from} no pasa del valor exacto (topado a la escala: los puntos extra caen en la más alta). Las bandas
     * cubren la escala sin huecos (Ruling 6), así que un valor entre el {@code to} de una y el {@code from} de la siguiente es de la primera.
     */
    private static String band(GradingScheme scheme, BigDecimal exact) {
        BigDecimal v = exact.min(BigDecimal.valueOf(scheme.scale()));
        String found = null;
        for (GradingScheme.Band b : scheme.bands().stream().sorted(Comparator.comparing(GradingScheme.Band::from)).toList()) {
            if (b.from().compareTo(v) <= 0) found = b.label();
        }
        return found;
    }

    private static BigDecimal nz(BigDecimal w) { return w == null ? new BigDecimal("0.00") : w; }

    private static String fold(String s) {
        if (s == null) return "";
        return Normalizer.normalize(s, Normalizer.Form.NFD).replaceAll("\\p{M}", "").toLowerCase(Locale.ROOT);
    }

    private static UUID currentUser() { return AuthenticatedPrincipal.current().userId(); }
}
