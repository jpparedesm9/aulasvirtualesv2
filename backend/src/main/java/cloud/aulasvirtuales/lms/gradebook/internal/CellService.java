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
 * Gradebook cells (spec front E §4-§6, §9, §10): grade manual and qualitative items, exempt any item (an assignment too,
 * with or without a row) and the history of each cell. An assignment's grade lives in its module: here it is only exempted.
 *
 * Writing requires {@code assignment:grade} on the course (403; {@code grades:viewall} never writes), an editable course (409
 * {@code COURSE_READ_ONLY}) and that the person be a student of the course in any enrollment status and be seen by the grader (404, as
 * when grading an assignment). Locks always go in the same order: shared gradebook root (a structure change takes it
 * exclusively), shared item row (current maximum and labels when validating) and the cell. A closed block, or a closed ancestor of the
 * item's place (also that of an assignment placed by its date), answers 409 {@code GRADEBOOK_BLOCK_CLOSED} to whoever has a snapshot of it;
 * whoever does not have one (enrolled after the close) is graded there (Ruling 44). The version is optimistic:
 * a cell that does not exist has version 0; another version answers 409 {@code GRADEBOOK_CONFLICT} with the current value in {@code current}. Each
 * change leaves a history row and publishes {@link GradebookPersonChanged} in the same transaction; a write that changes nothing leaves no
 * trace and does not bump the version.
 */
@Service
public class CellService {

    static final int MAX_REASON = 500;

    /** Exactly one of {@code itemId} (the item's row, or the assignment) and {@code activityItemId}; null {@code points} or {@code label} clear the cell. */
    public record CellInput(UUID itemId, UUID activityItemId, UUID userId, BigDecimal points, String label, Long version) { }

    /** {@code reason}: required (1..500) when exempting; ignored when removing the exemption. */
    public record ExemptInput(UUID itemId, UUID activityItemId, UUID userId, Boolean exempt, String reason, Long version) { }

    /** A cell's value; {@code ref}: the manual or qualitative item, or the assignment. {@code version} 0 = does not exist. */
    public record CellView(UUID ref, UUID userId, BigDecimal points, String label, boolean exempt, String reason, long version) { }

    /** A change: {@code before}/{@code after} are {@code {points, label, exempt, reason}}. */
    public record HistoryEntry(UUID id, Instant at, String source, String reason, UUID actorId, String actorName, JsonNode before, JsonNode after) { }

    /** Which item the write goes to: the row (manual or qualitative, or an assignment's if it has one) and the place it sits in. */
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

    // ---- grade

    /**
     * Function: grade
     *
     * Points on a {@code MANUAL} item ([0, maximum], 2 decimals) or one of its labels on a {@code QUALITATIVE}; null clears the cell.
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
            throw invalid(idField, "not_gradable");     // a new source will have its own rule; it is never validated as another
        }
        Optional<Row> current = store.lock(target.key(), userId);
        Value before = check(target.key(), userId, current, in.version());
        Value after = new Value(points, label, before.exempt(), before.reason());
        return write(course, target.key(), userId, current, before, after, null, "GRID");
    }

    // ---- import

    /**
     * Function: importCell
     *
     * One cell from the CSV import (Ruling 32): {@code points} (manual item) or {@code label} (qualitative), already validated against the
     * item. The caller already checked the permission, the editable course, that the person is a visible student and the open block, and holds the root
     * and the item row shared (in that order, items by id). No version: the last write wins; the exemption is kept.
     * It goes through the same write as the grid: if the value does not change it writes nothing; if it changes, one history row with source
     * {@code IMPORT} and {@link GradebookPersonChanged}. {@code true} if it wrote.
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

    // ---- exempt

    /**
     * Function: exempt
     *
     * Exempts (with a reason) or removes the exemption of any item: manual, qualitative or assignment (by its id or by its row's id).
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

    // ---- history

    /**
     * Function: history
     *
     * History of a cell ({@code ref}: the item, the assignment or the assignment's row, as when writing), most recent first. With {@code assignment:grade} (the people it sees)
     * or {@code grades:viewall} (all); 403 for the rest, 404 if the person is not a student of the course or it does not see them.
     */
    @Transactional(readOnly = true)
    public List<HistoryEntry> history(UUID courseId, UUID ref, UUID userId) {
        CourseView course = courses.require(courseId);
        UUID me = currentUser();
        boolean viewAll = permissions.has(me, Capabilities.GRADES_VIEWALL, course.nodeId());
        if (!viewAll && !permissions.has(me, Capabilities.ASSIGNMENT_GRADE, course.nodeId())) throw new DomainException(ErrorCode.FORBIDDEN);
        if (ref == null) throw invalid("ref", "required");
        requirePerson(course, userId, !viewAll);
        // as when writing: an assignment's row leads to the assignment; anything not from this course, 404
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

    // ---- common steps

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

    /** Student of the course (any enrollment status) and, if {@code byGroups}, visible to the viewer according to their parallel groups; otherwise 404. */
    private UUID requirePerson(CourseView course, UUID userId, boolean byGroups) {
        if (userId == null) throw invalid("userId", "required");
        if (!enrollments.isStudentAnyState(userId, course.id())) throw new DomainException(ErrorCode.NOT_FOUND);
        if (byGroups && !groups.canSeePerson(currentUser(), course.id(), userId)) throw new DomainException(ErrorCode.NOT_FOUND);
        return userId;
    }

    /**
     * Shared root and the gradebook read afterwards: the structure does not change until the end of the transaction. If the course has no gradebook yet,
     * reading it creates it (the default root) as the first read of the structure, and the root stays taken.
     */
    private Model lockBook(CourseView course) {
        structureStore.shareRoot(course.id());
        return structure.readModel(course, Instant.now(), true);
    }

    /**
     * {@code itemId}: the row of an item (manual, qualitative or assignment with a row) or an assignment without a row; {@code activityItemId}: an assignment of the
     * course. An assignment's cell always hangs from the assignment, with or without a row. 404 if it is not from this course.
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
     * A closed block (or one under it) is not written for whoever has a snapshot of it: the snapshot rules (409). Whoever has no snapshot between the
     * item's place and the root enrolled after the close: that block is computed live for them (Ruling 16) and their cells are written, or their
     * grade would never become final (Ruling 44). On closing again (or closing the course) it enters the snapshot and becomes locked.
     */
    private void requireOpen(Model m, Target target, UUID userId) {
        if (!m.inClosed(target.placement())) return;
        if (!readStore.snapshots(m.closedOnPath(target.placement()), List.of(userId)).isEmpty()) {
            throw new DomainException(ErrorCode.GRADEBOOK_BLOCK_CLOSED);
        }
    }

    /** The current value (empty if it does not exist, version 0) if the version the client brings is the current one; otherwise 409 with the current value. */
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
     * Saves the change with its history and its event; with no change it writes nothing. A cell that ends up empty stays as a row (with nothing) and
     * its version goes up: it never goes back, so a client with an old version does not overwrite what was written after emptying it.
     */
    private CellView write(CourseView course, Key key, UUID userId, Optional<Row> current, Value before, Value after, String reason, String source) {
        if (after.sameAs(before)) return view(key, userId, current);
        UUID me = currentUser();
        Optional<Row> saved;
        if (current.isEmpty()) {
            if (!store.insert(course.id(), key, userId, after, me)) throw conflict(key, userId, store.lock(key, userId));    // another created it first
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

    // ---- values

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
