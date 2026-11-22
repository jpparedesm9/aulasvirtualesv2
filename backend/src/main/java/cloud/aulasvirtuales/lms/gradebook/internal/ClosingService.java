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
 * Close and reopen (spec front E §6): a block, the course grades (the root) and a block in all the courses of an academic period.
 *
 * Closing stores one snapshot per course student in any enrolment state (Ruling 17) with the value of each cell of the block and
 * the totals of the block and of each category under it, official and preview, in the format of {@link GradebookReadStore}; from then on the
 * snapshot rules on reads. In the snapshot, live pending cells of an item that counts (task with no submission, with or without a date; empty
 * manual, also an emptied row) are worth 0 ({@code MISSED}); nothing is written to the task. Exempted cells stay exempted, an empty
 * qualitative one stays pending (it does not enter totals) and the snapshot stores all columns, published or not and tasks visible or not: the
 * official totals leave out what is unpublished and what students cannot yet see, like the read path (Ruling 16), and the preview includes it.
 * Closing pins the block's tasks (creates their row in it) so that a date change does not take them out; a task without a row that later falls
 * by its date into a closed block is flagged and left out of the snapshot until reopened and closed again (Ruling 24). It cannot be closed
 * with ungraded submissions or with a {@code PERCENT} parent of the block whose percentages do not add up to 100 (409 with both lists); a
 * {@code PERCENT} parent with 0 % tasks and no child with a percentage only warns ({@code unweighted}, Ruling 28) and is closed "ungraded".
 * Nor can it be closed with an activity of the block still open for someone (future {@code openUntil}, e.g. a quiz; tasks never are): 409
 * with the {@code open} list. Each cell of the snapshot leaves a {@code CLOSE} row in its history; reopening (with a reason of 1 to 500
 * characters) leaves a {@code REOPEN} per snapshot cell, deletes the snapshots and opens the block. When closing or reopening the course,
 * cells still frozen by a closed inner block leave no history (they do not change), and a column that reached that block after its close
 * does not enter the course snapshot (Minor 1). Closing the course closes the root: everything below is closed by it (already closed blocks
 * keep their snapshot and state, and reopening the course leaves them as they were) and the grade is definitive even with no blocks.
 *
 * Locks: the book root {@code FOR UPDATE} (like structure changes; cell writers take it shared, so they wait), then the rows of the
 * block's items by id. Staff actions on the whole course do not emit the certificate review ({@code GradebookPersonChanged}, ADR-0113).
 */
@Service
public class ClosingService {

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(ClosingService.class);
    private static final BigDecimal ZERO = new BigDecimal("0.00");

    public record CloseInput(Long version) { }

    public record ReopenInput(String reason, Long version) { }

    /** Cell that will count 0 on closing (pending on an item that weighs in the block total). {@code ref}: the task or the item's row. */
    public record ZeroCell(UUID userId, String name, UUID ref, String item) { }

    /** Ungraded submission that prevents closing. */
    public record Ungraded(UUID userId, String name, UUID activityItemId, String title) { }

    /** Activity still open for someone until {@code until}, which prevents closing. */
    public record OpenActivity(UUID activityItemId, String title, Instant until) { }

    /** {@code PERCENT} parent whose percentages do not add up to 100.00 (Ruling 20: tasks with 0 % do not count as children with a percentage). */
    public record WeightProblem(UUID categoryId, String name, BigDecimal sum) { }

    /**
     * {@code students}: how many snapshots would be stored; {@code weights}, {@code ungraded} and {@code open} prevent closing;
     * {@code unweighted}: {@code PERCENT} parents with 0 % tasks and no child with a percentage, which are closed "ungraded" (a warning that
     * does not block, Ruling 28).
     */
    public record ClosePreview(UUID categoryId, int students, List<ZeroCell> zeroCells, List<Ungraded> ungraded, List<WeightProblem> weights,
                               List<WeightProblem> unweighted, List<OpenActivity> open) { }

    /** {@code missedCells}: pending cells the snapshot stored as 0; {@code pinnedTasks}: tasks pinned to the block. */
    public record CloseResult(UUID categoryId, String status, long version, int snapshots, int missedCells, int pinnedTasks) { }

    public record PeriodCloseInput(UUID templateBlockId) { }

    /**
     * {@code code}: why it was not closed ({@code GRADEBOOK_WEIGHTS_INCOMPLETE}, {@code GRADEBOOK_OPEN_ACTIVITIES}, {@code
     * GRADEBOOK_UNGRADED_SUBMISSIONS}, another domain error or {@code INTERNAL_ERROR} if something unexpected failed; that course rolled back
     * and the rest continued).
     */
    public record BlockedCourse(UUID courseId, String code, List<Ungraded> ungraded, List<WeightProblem> weights, List<OpenActivity> open) { }

    /** A course in the per-period close report, to name it. */
    public record CourseRef(UUID id, String shortName, String fullName) { }

    /**
     * Per-period close report: courses closed now, those that already had it closed (the block or the whole course), those that have no
     * block derived from that template block and those that could not be closed; {@code courses} names all the courses of the period.
     */
    public record PeriodCloseResult(List<UUID> closed, List<UUID> alreadyClosed, List<UUID> missingBlock, List<BlockedCourse> blocked,
                                    List<CourseRef> courses) { }

    /** What is needed to close {@code target}: the book, the people with their data and live calculation, and what prevents closing. */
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

    // ---- a block or the course

    /**
     * Function: preview
     *
     * What would happen on closing {@code categoryId} (a block; {@code null} = the course): cells that will count 0, ungraded submissions and
     * percentages that do not add up to 100. Requires {@code course:update}; it writes nothing except, like the first read of the book, its root (Ruling 8).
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
     * Closes a block ({@code categoryId}) or the course ({@code null}). 403 without {@code course:update}; 409 {@code COURSE_READ_ONLY}, {@code
     * GRADEBOOK_CONFLICT} (version), {@code GRADEBOOK_BLOCK_CLOSED} (already closed or under something closed), {@code GRADEBOOK_WEIGHTS_INCOMPLETE},
     * {@code GRADEBOOK_OPEN_ACTIVITIES} or {@code GRADEBOOK_UNGRADED_SUBMISSIONS} (the first one that fails; the 409 carries all three lists, {@code
     * weights}, {@code open} and {@code ungraded}); 422 if it is not a block.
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
     * Reopens a block ({@code categoryId}) or the course ({@code null}) with a reason of 1 to 500 characters (422): deletes its snapshots and leaves in
     * the history of each snapshot cell its value and the one it shows again. 409 {@code GRADEBOOK_BLOCK_OPEN} if it is not closed and
     * {@code GRADEBOOK_BLOCK_CLOSED} if it is under the closed course (the course is reopened first).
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
            if (photo == null) continue;            // unreadable: the read path already ignored it
            Person after = book.compute(activity.getOrDefault(u, Map.of()), cells.getOrDefault(u, Map.of()), others);
            for (Map.Entry<UUID, SnapCell> e : photo.cells().entrySet()) {
                CellOut shown = after.cells().get(e.getKey());
                if (shown != null && shown.closed()) continue;      // still frozen by a closed inner block: it does not change
                history.add(new HistoryRow(u, e.getKey(), toJson(value(e.getValue())), shown == null ? null : toJson(value(shown))));
            }
        }
        UUID me = currentUser();
        store.addHistory(cid, history, reason, me, "REOPEN");
        store.deleteSnapshots(target.id());
        store.markOpen(target.id());
        return new CloseResult(target.id(), "OPEN", target.version() + 1, 0, 0, 0);
    }

    // ---- a block in all the courses of a period

    /**
     * Function: closeBlockInPeriod
     *
     * Closes, in each course of the period, the block derived from the template's {@code templateBlockId} block, each course in its own
     * transaction (a blocked one does not undo the others). Requires {@code period:manage} (403), it does not look at {@code course:update}. A closed
     * period answers 409 {@code COURSE_READ_ONLY}: all its courses are read-only and there would be nothing to close. Only courses created after the
     * template and those that applied it by hand have the block (Ruling 8 revised); the others are reported in
     * {@code missingBlock}. A block already closed (or in a closed course) is not photographed again: it is reported in {@code alreadyClosed}.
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
            } catch (DomainException e) {             // that course's transaction already rolled back
                o = new CourseOutcome(Outcome.BLOCKED, new BlockedCourse(courseId, e.code().name(), List.of(), List.of(), List.of()));
            } catch (RuntimeException e) {            // something unexpected: that course rolls back, it is reported and the others continue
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

    // ---- the calculation

    /** What prevents closing, the first that fails: percentages, open activities and ungraded submissions; {@code null} if nothing. */
    private static ErrorCode refusal(Plan p) {
        if (!p.weights().isEmpty()) return ErrorCode.GRADEBOOK_WEIGHTS_INCOMPLETE;
        if (!p.open().isEmpty()) return ErrorCode.GRADEBOOK_OPEN_ACTIVITIES;
        if (!p.ungraded().isEmpty()) return ErrorCode.GRADEBOOK_UNGRADED_SUBMISSIONS;
        return null;
    }

    /** Locks the rows of the scope's items (by id, after the root) and builds the plan. */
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
                if (c.closed()) continue;                   // it already comes from the snapshot of a closed block
                if (col.isActivity() && "SUBMITTED".equals(c.state())) ungraded.add(new Ungraded(u, names.get(u), col.activityItemId(), col.name()));
                else if ("PENDING".equals(c.state()) && book.weighsIn(col, target)) zero.add(new ZeroCell(u, names.get(u), col.ref(), col.name()));
            }
        }
        return new Plan(m, book, target, scope, columns, users, activity, cells, snapshots, live, zero, ungraded,
                warnings(m, book, scope, "weights_must_sum_100"), warnings(m, book, scope, "unweighted"), open(m, columns, now));
    }

    /**
     * The scope's activities still open for someone after {@code now}; those of an already closed inner block (its snapshot rules) and those
     * not visible to students ({@code live} false: a draft with a future close cannot be submitted, so it does not hold up the close) do
     * not count.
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

    /** {@code reason} warnings of the scope's categories that are not already closed. */
    private static List<WeightProblem> warnings(Model m, CourseBook book, Set<UUID> scope, String reason) {
        return book.warnings().stream()
                .filter(w -> reason.equals(w.reason()) && scope.contains(w.categoryId()) && !m.inClosed(m.cat(w.categoryId())))
                .map(w -> new WeightProblem(w.categoryId(), m.cat(w.categoryId()).name(), w.sum())).toList();
    }

    /** Stores the snapshots and their history, pins the tasks and closes. */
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
                // it reached an already closed inner block after its close: it does not enter this snapshot either (it counts in none)
                if (a.outsidePhoto()) continue;
                cells.put(col.ref().toString(), snapCell(a, col));
                if (b.closed()) continue;           // frozen by a closed inner block: its value and history do not change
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
     * Pins in place the scope's tasks that have no row ({@code ACTIVITY} row in the category where their date puts them, with 0 % under a {@code PERCENT}
     * parent), so that a later date change does not take them out of the closed block. Those under an already closed block
     * arrived after its close and stay outside its snapshot: they are not pinned (Ruling 24).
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

    // ---- format

    /**
     * Snapshot cell: {@code {state, points, max, label, exemptReason, forStudents}} with numbers as text; {@code forStudents}: the
     * column was visible to students at close (the inner snapshot's if the cell already came from one).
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

    /** Snapshot total: {@code {ratio, definitive, pending, effectiveWeight}}; {@code ratio} null = ungraded. */
    private static Map<String, Object> total(Res r) {
        if (r == null) return null;
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ratio", r.ratio() == null ? null : r.ratio().toPlainString());
        out.put("definitive", r.definitive());
        out.put("pending", r.pending());
        out.put("effectiveWeight", r.effectiveWeight() == null ? null : r.effectiveWeight().toPlainString());
        return out;
    }

    /** Value of a cell in the history: the cells' keys ({@code points, label, exempt, reason}) plus its {@code state}. */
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

    // ---- common

    private CourseView requireEditor(UUID courseId) {
        CourseView course = courses.require(courseId);
        if (!permissions.has(currentUser(), Capabilities.COURSE_UPDATE, course.nodeId())) throw new DomainException(ErrorCode.FORBIDDEN);
        return course;
    }

    /** {@code null} = the root; otherwise a block of the course (404 if it is not in the course, 422 if it is another category). */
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

    /** Display name of each person, ordered by name (ignoring case and accents) and then by id. */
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
