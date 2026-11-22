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
 * Gradebook reading (spec front E §5, §6, §8, §9): the teacher's grid, the student's «Mis notas» (one course and the list of their
 * courses) and the official grade for other modules. One read = structure + one query of the assignment source + gradebook cells +
 * closing snapshots, and the in-memory calculation with {@link CourseBook}. Values are shown on the institution's scale, rounded to 2
 * decimals (half up) with their equivalence; the comparison against the passing grade uses the exact value.
 */
@Service
public class GradebookReader implements CourseGradebook {

    static final int PAGE_SIZE = 50;

    /**
     * A grade to display. {@code ratio}: exact 0..1, null = no grade (never 0); {@code value}: on the scale, to 2 decimals;
     * {@code label}: qualitative equivalence; {@code passed}: reaches the passing grade (null without a grade).
     */
    public record Grade(BigDecimal ratio, BigDecimal value, String label, Boolean passed, boolean definitive, int pending) { }

    public record Totals(Grade official, Grade preview) { }

    /** {@code weightsSum}: sum of the percentages of its children ({@code PERCENT} only). */
    public record GridCategory(UUID id, UUID parentId, int depth, String kind, String name, String method, BigDecimal weight, BigDecimal weightsSum,
                               String status) { }

    /**
     * {@code ref}: the assignment or the item's row; it is the key of the cells of each row. {@code addedAfterClose}: an assignment that arrived by its
     * date into an already closed block; the snapshot rules and it does not count in it until it is reopened and closed again (Ruling 24). {@code kind}: the type
     * of the activity (null for gradebook items); {@code marksVisible}: {@code false} if the students do not yet see their marks (the column stays
     * out of the official view).
     */
    public record GridColumn(UUID ref, UUID itemId, UUID activityItemId, String source, String name, UUID categoryId, BigDecimal maxPoints,
                             List<String> labels, BigDecimal weight, boolean published, Boolean live, boolean virtual, boolean addedAfterClose,
                             ItemKind kind, boolean marksVisible) { }

    public record GridWarning(UUID categoryId, String reason, BigDecimal sum) { }

    /** {@code closed}: the value is the one from the closed block's snapshot; {@code maxAtClose}: the maximum it had when it was closed. */
    public record CellView(String state, BigDecimal points, String label, String exemptReason, boolean closed, BigDecimal maxAtClose,
                           boolean changedAfterClose, Long version) { }

    /**
     * {@code enrolment}: ACTIVE, SUSPENDED or EXPIRED (all states are listed, Ruling 17); {@code categories}: totals of each
     * category except the root (which are {@code official} and {@code preview}).
     */
    public record GridRow(UUID userId, String name, String enrolment, Map<UUID, CellView> cells, Map<UUID, Totals> categories, Grade official, Grade preview,
                          int ungradedSubmissions) { }

    public record GridView(int scale, BigDecimal passing, List<GridCategory> categories, List<GridColumn> columns, List<GridWarning> warnings,
                           List<GridRow> rows, int page, int size, int totalRows) { }

    /** {@code kind}: the type of the activity (null for gradebook items). */
    public record MyItem(UUID ref, String source, String name, BigDecimal maxPoints, List<String> labels, BigDecimal weight, BigDecimal effectiveWeight,
                         String state, BigDecimal points, String label, String exemptReason, String feedback, boolean closed, ItemKind kind) { }

    /** {@code effectiveWeight}: what it is really worth in its parent after distributing what does not count yet («Trimestre 1 is worth 33.33 %»). */
    public record MyCategory(UUID id, String kind, String name, String method, BigDecimal weight, BigDecimal effectiveWeight, boolean closed,
                             Grade total, List<MyCategory> categories, List<MyItem> items) { }

    public record MyGrades(UUID courseId, String shortName, String fullName, int scale, BigDecimal passing, Grade official, int ungradedSubmissions,
                           MyCategory root) { }

    public record MyCourseGrade(UUID courseId, String shortName, String fullName, int scale, BigDecimal passing, Grade official,
                                int ungradedSubmissions) { }

    private record Student(UUID id, String name, String key, UserAccount account) { }

    /** All the rows the exporter sees, with the book and the scheme they were calculated with (for {@link GradebookCsv}). */
    record Sheet(CourseView course, CourseBook book, GradingScheme scheme, List<SheetRow> rows) { }

    record SheetRow(UserAccount account, String name, Person person) { }

    /** Data of a group of people for a book: assignment cells, book cells and snapshots. */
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

    // ---- teacher's grid

    /**
     * Function: grid
     *
     * Grid of 50 at a time ({@code page} from 0), ordered by name: the course's students in any enrolment state
     * (current, suspended or expired; Ruling 17). {@code assignment:grade} sees those their parallel groups allow (rule of {@code
     * canSeePerson}); {@code grades:viewall} sees everyone ungraded; anyone else, 403. {@code group}: absent, {@code none} or a parallel group (anything
     * else ⇒ 422); {@code q}: searches name, username or email, case- and accent-insensitive. Like the structure, the first read
     * may create the book's default root (Ruling 8 revised).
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
     * All the grid's rows (the same rule: any enrolment state, the viewer's parallel groups, {@code group}), by
     * name, without search or pages, for export. The same permissions as {@link #grid}; like it, it may create the default root
     * (Ruling 8 revised).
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

    /** The students that are rows for the viewer: all with {@code grades:viewall} or without parallel-group restriction; otherwise, their own. */
    private Collection<UUID> visibleRows(UUID me, boolean viewAll, UUID courseId, Set<UUID> students) {
        return !viewAll && groups.isRestricted(me, courseId) ? groups.visibleStudents(me, courseId, students) : students;
    }

    /** Of these students, those in the requested parallel group ({@code null} = all, {@code NO_GROUP} = without a parallel group). */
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
     * The student's grades in the course (any enrolment state; 403 if not a student): only what is published, with how it is composed.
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
            // inside a closed block, the columns the students saw when it was closed (Ruling 29); otherwise, the ones they see now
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
     * The courses where they are a student (any enrolment state, not hidden for them), by name, with their official grade on each course's
     * scale. A fixed number of queries whatever the number of courses: courses, hidden ones, structures, assignments, cells, snapshots and
     * schemes are read for all of them at once and each book is calculated in memory.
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

    // ---- port for other modules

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
        // bounded: with a scale of 10 or 100 the division is exact, but a future non-exact scale must not throw ArithmeticException
        return scheme.passing().multiply(BigDecimal.valueOf(100)).divide(BigDecimal.valueOf(scheme.scale()), MathContext.DECIMAL64);
    }

    // ---- common

    private Loaded load(CourseBook book, UUID courseId, List<UUID> users, Instant now) {
        if (users.isEmpty()) return new Loaded(Map.of(), Map.of(), Map.of());
        return new Loaded(book.hasActivities() ? activities.cells(courseId, users, now) : Map.of(), store.cells(courseId, users),
                store.snapshots(book.closedCategoryIds(), users));
    }

    /**
     * Function: grade
     *
     * The grade on the scale: to 2 decimals (half up) for display; the passing grade and the equivalence are decided with the exact
     * value, so that the label never contradicts {@code passed} near a limit.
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
     * The last band whose {@code from} does not exceed the exact value (capped at the scale: extra points fall into the highest one). The bands
     * cover the scale without gaps (Ruling 6), so a value between the {@code to} of one and the {@code from} of the next belongs to the first.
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
