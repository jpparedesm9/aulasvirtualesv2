package cloud.aulasvirtuales.lms.gradebook.internal;

import cloud.aulasvirtuales.lms.gradebook.internal.StructureService.Model;
import cloud.aulasvirtuales.lms.gradebook.internal.StructureStore.Cat;
import cloud.aulasvirtuales.lms.gradebook.internal.StructureStore.Itm;
import cloud.aulasvirtuales.lms.gradebook.internal.calc.CellValue;
import cloud.aulasvirtuales.lms.gradebook.internal.calc.GradeCalculator;
import cloud.aulasvirtuales.lms.gradebook.internal.calc.Node;
import cloud.aulasvirtuales.lms.gradebook.internal.calc.Result;
import cloud.aulasvirtuales.lms.material.ItemKind;
import cloud.aulasvirtuales.lms.grading.ActivityGradeSource.ActivityCell;
import cloud.aulasvirtuales.lms.grading.ActivityGradeSource.ActivityColumn;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Class: CourseBook
 *
 * A course's book laid out for calculation (spec front E §5, §6): the structure tree with its columns (tasks with a row or
 * placed by date, manual and qualitative items) and, per person, the displayed cells and the totals in both views:
 * {@code OFFICIAL} (only what the student sees: published items and visible activities with visible marks; a visible activity with
 * marks still hidden does not count but leaves the grade non-definitive) and {@code PREVIEW} (everything). In a closed block with a
 * snapshot of the person, the snapshot rules: its cells and totals come from it and the block enters its parent with the frozen total.
 * No I/O.
 */
final class CourseBook {

    private static final BigDecimal HUNDRED = new BigDecimal("100.00");
    private static final BigDecimal ZERO = new BigDecimal("0.00");

    enum View { OFFICIAL, PREVIEW }

    /** Cell stored in the book (manual, qualitative or an exemption of a task). */
    record BookCell(BigDecimal points, String label, boolean exempt, String exemptReason, long version) { }

    /** Cell of a closing snapshot. {@code forStudents}: the column was visible to students at close (null in snapshots without the datum). */
    record SnapCell(String state, BigDecimal points, BigDecimal max, String label, String exemptReason, Boolean forStudents) { }

    record SnapTotal(Res official, Res preview) { }

    /** Snapshot of a closed block for a person: cells by {@code ref} and totals by category. */
    record Snapshot(Map<UUID, SnapCell> cells, Map<UUID, SnapTotal> totals) { }

    /** Result of a node (full precision; {@code effectiveWeight} null inside a snapshot, where it is not recalculated). */
    record Res(BigDecimal ratio, boolean definitive, int pending, BigDecimal effectiveWeight) { }

    /**
     * A column. {@code ref}: id of the task or of the item's row; {@code weight}: percentage under a {@code PERCENT} parent (null if
     * not applicable or if qualitative); {@code forStudents}: enters the official view (published manual/qualitative, or a visible
     * activity with visible marks: {@code live && marksVisible}); {@code addedAfterClose}: task without a row placed by its date in a closed
     * block (or under one): on closing, all of the block's tasks are fixed, so this one arrived after the close; it is not in the snapshot
     * nor does it count until reopened and closed again (Ruling 24). {@code kind}: the activity type (null in book items);
     * {@code marksVisible}: students can already see their marks (always so in book items and tasks).
     */
    record Column(UUID ref, UUID rowId, UUID activityItemId, String source, String name, UUID categoryId, BigDecimal maxPoints,
                  List<String> labels, BigDecimal weight, boolean published, Boolean live, boolean virtual, boolean forStudents,
                  boolean addedAfterClose, ItemKind kind, boolean marksVisible) {
        boolean isActivity() { return "ACTIVITY".equals(source); }
        boolean counts() { return !"QUALITATIVE".equals(source); }
        /** Task with 0 % under a {@code PERCENT} parent (no row, or fixed on close): "no percentage", not a child with a percentage. */
        boolean unweightedTask() { return isActivity() && weight != null && weight.signum() == 0; }
    }

    /** A {@code PERCENT} parent whose percentages do not add up to 100.00 (e.g. after a task with a percentage was deleted). */
    record Warning(UUID categoryId, String reason, BigDecimal sum) { }

    /**
     * What is displayed for a cell. {@code state}: PENDING, SUBMITTED (submitted but ungraded), GRADED, MISSED or EXEMPT; {@code
     * closed}: it is in a closed block with a snapshot (the values are the snapshot's); {@code changedAfterClose}: the live grade is no
     * longer the snapshot's; {@code version}: that of the book row, if one exists; {@code forStudentsAtClose}: the column was visible to
     * students at close (from the snapshot; null if the cell does not come from a snapshot or the snapshot does not say); {@code outsidePhoto}:
     * the cell is in a closed block with a snapshot of the person but the column is not in it (it arrived after the close: it does not
     * count and shows the live value).
     */
    record CellOut(String state, BigDecimal points, String label, String exemptReason, String feedback, boolean closed, BigDecimal maxAtClose,
                   boolean changedAfterClose, Long version, Boolean forStudentsAtClose, boolean outsidePhoto) {
        CellOut(String state, BigDecimal points, String label, String exemptReason, String feedback, boolean closed, BigDecimal maxAtClose,
                boolean changedAfterClose, Long version) {
            this(state, points, label, exemptReason, feedback, closed, maxAtClose, changedAfterClose, version, null, false);
        }
    }

    /** Totals of a view: root, each category and each item that enters, and the ungraded submissions that weigh on the grade. */
    record Computed(Res root, Map<UUID, Res> categories, Map<UUID, Res> items, int ungradedSubmissions) { }

    record Person(Map<UUID, CellOut> cells, Computed official, Computed preview) { }

    private final Cat root;
    private final Map<UUID, Cat> byId = new HashMap<>();
    private final Map<UUID, List<Cat>> children = new HashMap<>();
    private final Map<UUID, List<Column>> columnsOf = new HashMap<>();
    private final List<Cat> categories = new ArrayList<>();
    private final List<Column> columns = new ArrayList<>();
    private final List<Warning> warnings = new ArrayList<>();

    CourseBook(Model m) {
        this.root = m.root;
        m.cats.forEach(c -> byId.put(c.id(), c));
        lay(m, m.root);
    }

    /** Walks in order (subcategories, then own columns) and records the {@code PERCENT} parents that do not add up to 100. */
    private void lay(Model m, Cat c) {
        categories.add(c);
        List<Cat> kids = m.childCategories(c);
        children.put(c.id(), kids);
        for (Cat k : kids) lay(m, k);
        List<Column> own = new ArrayList<>();
        for (Itm i : m.itemsOf(c)) {
            ActivityColumn col = i.isActivity() ? m.columns.get(i.activityItemId()) : null;
            if (i.isActivity() && col == null) continue;      // the task no longer exists: its row has no column
            BigDecimal w = c.isPercent() && !i.isQualitative() ? (i.weight() == null ? ZERO : i.weight()) : null;
            own.add(col != null
                    ? new Column(col.itemId(), i.id(), col.itemId(), "ACTIVITY", col.title(), c.id(), col.maxPoints(), null, w, true, col.live(), false,
                            forStudents(col), false, col.kind(), col.marksVisible())
                    : new Column(i.id(), i.id(), null, i.source(), i.name(), c.id(), i.maxPoints(), i.labels(), w, i.published(), null, false, i.published(),
                            false, null, true));
        }
        boolean closed = inClosed(c);
        for (ActivityColumn col : m.virtualIn(c)) {
            own.add(new Column(col.itemId(), null, col.itemId(), "ACTIVITY", col.title(), c.id(), col.maxPoints(), null, c.isPercent() ? ZERO : null, true,
                    col.live(), true, forStudents(col), closed, col.kind(), col.marksVisible()));
        }
        columnsOf.put(c.id(), own);
        columns.addAll(own);
        // Ruling 20/25: tasks with 0 % (no row, or fixed when a block is closed) do not count as children with a percentage; a parent with
        // only them does not add up (so a block of only tasks can be reopened and closed again). Ruling 28: if any has a row (fixed or
        // moved), a warning is raised without blocking ("unweighted": it ends up ungraded; it may have lost its task with a percentage);
        // tasks without a row only: silence.
        if (c.isPercent()) {
            if (!kids.isEmpty() || own.stream().anyMatch(col -> col.counts() && !col.unweightedTask())) {
                BigDecimal sum = weightsSum(c);
                if (sum.compareTo(HUNDRED) != 0) warnings.add(new Warning(c.id(), "weights_must_sum_100", sum));
            } else if (own.stream().anyMatch(col -> col.unweightedTask() && !col.virtual())) {
                warnings.add(new Warning(c.id(), "unweighted", weightsSum(c)));
            }
        }
    }

    /** An activity enters the official view if students see it and can already see its marks. */
    private static boolean forStudents(ActivityColumn col) { return col.live() && col.marksVisible(); }

    /**
     * An activity that students see but whose marks they cannot yet (a quiz with "grade after close", before the general close):
     * outside the official grade, but it leaves it non-definitive, like a pending cell for each person except the exempted one (Ruling of
     * Task 2 of E2: the certificate does not pass with a grade that will change when shown). Never tasks: their marks are always visible.
     */
    private static boolean marksHidden(Column col) { return col.isActivity() && Boolean.TRUE.equals(col.live()) && !col.marksVisible(); }

    /** Sum of the percentages of the children of a {@code PERCENT} parent (categories and items that count), to 2 decimals; null if it is not one. */
    BigDecimal weightsSum(Cat c) {
        if (!c.isPercent()) return null;
        BigDecimal sum = BigDecimal.ZERO;
        for (Cat k : children(c)) sum = sum.add(k.weight() == null ? BigDecimal.ZERO : k.weight());
        for (Column col : columnsOf(c)) if (col.weight() != null) sum = sum.add(col.weight());
        return sum.setScale(2);
    }

    // ---- shape

    Cat root() { return root; }

    /** Categories in walk order, root first. */
    List<Cat> categories() { return categories; }

    List<Cat> children(Cat c) { return children.getOrDefault(c.id(), List.of()); }

    /** Columns in walk order. */
    List<Column> columns() { return columns; }

    List<Column> columnsOf(Cat c) { return columnsOf.getOrDefault(c.id(), List.of()); }

    List<Warning> warnings() { return warnings; }

    boolean hasActivities() { return columns.stream().anyMatch(Column::isActivity); }

    Set<UUID> closedCategoryIds() { return categories.stream().filter(Cat::isClosed).map(Cat::id).collect(Collectors.toSet()); }

    /** Is {@code c} or any of its ancestors closed? */
    boolean inClosed(Cat c) {
        for (Cat k = c; k != null; k = k.parentId() == null ? null : byId.get(k.parentId())) {
            if (k.isClosed()) return true;
        }
        return false;
    }

    /**
     * Does the column weigh in the total of {@code top}? The same rule as the calculation: it counts (is not qualitative), has a maximum > 0, and neither it
     * nor any category between it and {@code top} has 0 % under a {@code PERCENT} parent (Ruling 3).
     */
    boolean weighsIn(Column col, Cat top) {
        if (!col.counts() || col.maxPoints() == null || col.maxPoints().signum() <= 0) return false;
        if (col.weight() != null && col.weight().signum() == 0) return false;
        for (Cat k = byId.get(col.categoryId()); k != null && !k.id().equals(top.id()); ) {
            Cat parent = k.parentId() == null ? null : byId.get(k.parentId());
            if (parent != null && parent.isPercent() && (k.weight() == null || k.weight().signum() == 0)) return false;
            k = parent;
        }
        return true;
    }

    int depth(Cat c) {
        int d = 0;
        for (Cat k = c; k.parentId() != null; k = byId.get(k.parentId())) d++;
        return d;
    }

    // ---- per-person calculation

    /**
     * Function: compute
     *
     * Computes a person's book with no excluded categories.
     *
     * Parameters:
     *
     *    activity  - The person's task cells by task id.
     *    book      - The person's book cells by {@code ref}.
     *    snapshots - The person's snapshots by closed category.
     */
    Person compute(Map<UUID, ActivityCell> activity, Map<UUID, BookCell> book, Map<UUID, Snapshot> snapshots) {
        return compute(activity, book, snapshots, Set.of());
    }

    /**
     * Like {@link #compute(Map, Map, Map)}, as it would be on closing the {@code closing} categories: in them every live pending cell of an
     * item that counts (task with no submission, also with no date, or an empty manual one) is worth 0 ({@code MISSED}). Only the calculation changes:
     * nothing is written to the task. Cells that already come from a snapshot, exempted ones and qualitative ones do not change.
     */
    Person compute(Map<UUID, ActivityCell> activity, Map<UUID, BookCell> book, Map<UUID, Snapshot> snapshots, Set<UUID> closing) {
        Map<UUID, CellOut> cells = new LinkedHashMap<>();
        for (Column col : columns) {
            CellOut live = live(col, col.isActivity() ? activity.get(col.activityItemId()) : null, book.get(col.ref()));
            Snapshot s = frozenBy(col.categoryId(), snapshots);
            if (s == null && closing.contains(col.categoryId()) && col.counts() && "PENDING".equals(live.state())) {
                live = new CellOut("MISSED", null, null, null, live.feedback(), false, null, false, live.version());
            }
            cells.put(col.ref(), s == null ? live : frozen(col, s.cells().get(col.ref()), live));
        }
        return new Person(cells, evaluate(View.OFFICIAL, cells, snapshots), evaluate(View.PREVIEW, cells, snapshots));
    }

    /** The highest closed category, among the column's and its ancestors', that has a snapshot of the person; its snapshot, or null. */
    private Snapshot frozenBy(UUID categoryId, Map<UUID, Snapshot> snapshots) {
        Snapshot found = null;
        for (Cat k = byId.get(categoryId); k != null; k = k.parentId() == null ? null : byId.get(k.parentId())) {
            if (k.isClosed() && snapshots.containsKey(k.id())) found = snapshots.get(k.id());
        }
        return found;
    }

    private static CellOut live(Column col, ActivityCell a, BookCell b) {
        Long version = b == null ? null : b.version();
        String feedback = a == null ? null : a.feedback();
        if (b != null && b.exempt()) return new CellOut("EXEMPT", b.points(), b.label(), b.exemptReason(), feedback, false, null, false, version);
        if (col.isActivity()) {
            if (a == null) return new CellOut("PENDING", null, null, null, null, false, null, false, version);
            return new CellOut(a.state().name(), a.points(), null, null, feedback, false, null, false, version);
        }
        boolean graded = b != null && (b.points() != null || b.label() != null);
        return new CellOut(graded ? "GRADED" : "PENDING", b == null ? null : b.points(), b == null ? null : b.label(), null, null, false, null, false, version);
    }

    /** The cell according to the snapshot, flagged if the live grade changed after the close (another grade, another maximum, exempted or returned). */
    private static CellOut frozen(Column col, SnapCell s, CellOut live) {
        if (s == null) {                // the column reached the block after the close: it is not in the snapshot and does not count
            boolean something = "GRADED".equals(live.state()) || "EXEMPT".equals(live.state());
            return new CellOut(live.state(), live.points(), live.label(), live.exemptReason(), live.feedback(), true, null, something, live.version(),
                    null, true);
        }
        String state = s.state() == null ? "PENDING" : s.state();
        return new CellOut(state, s.points(), s.label(), s.exemptReason(), live.feedback(), true, s.max(), changed(s, state, live, col.maxPoints()), live.version(),
                s.forStudents(), false);
    }

    private static boolean changed(SnapCell s, String snapState, CellOut live, BigDecimal liveMax) {
        if ("EXEMPT".equals(snapState) != "EXEMPT".equals(live.state())) return true;
        if (!Objects.equals(s.label(), live.label())) return true;
        boolean snapGraded = "GRADED".equals(snapState) && s.points() != null;
        boolean liveGraded = "GRADED".equals(live.state()) && live.points() != null;
        if (snapGraded != liveGraded) return true;
        if (!snapGraded) return false;
        return s.points().compareTo(live.points()) != 0 || (s.max() != null && liveMax != null && s.max().compareTo(liveMax) != 0);
    }

    private Computed evaluate(View view, Map<UUID, CellOut> cells, Map<UUID, Snapshot> snapshots) {
        Map<UUID, Res> cats = new HashMap<>();
        Map<UUID, Res> items = new HashMap<>();
        Snapshot rootPhoto = root.isClosed() ? snapshots.get(root.id()) : null;
        if (rootPhoto != null) {
            Res r = fillFrozen(root, rootPhoto, view, cats);
            Res whole = new Res(r.ratio(), r.definitive(), r.pending(), r.ratio() == null ? BigDecimal.ZERO : HUNDRED);
            cats.put(root.id(), whole);
            return new Computed(whole, cats, items, 0);
        }
        List<UUID> frozenTops = new ArrayList<>();
        int[] ungraded = {0};
        Node tree = build(root, null, view, cells, snapshots, cats, frozenTops, true, ungraded);
        Result r = GradeCalculator.compute(tree);
        for (Cat c : categories) {
            if (cats.containsKey(c.id())) continue;
            Result.NodeResult n = r.of(c.id().toString());
            if (n != null) cats.put(c.id(), res(n));
        }
        for (UUID k : frozenTops) {
            Res photo = cats.get(k);
            Result.NodeResult n = r.of(k.toString());
            cats.put(k, new Res(photo.ratio(), photo.definitive(), photo.pending(), n == null ? null : n.effectiveWeight()));
        }
        for (Column col : columns) {
            if (view == View.OFFICIAL && !col.forStudents()) continue;  // a hidden-marks column exists only for "pending"
            Result.NodeResult n = r.of(col.ref().toString());
            if (n != null) items.put(col.ref(), res(n));          // those from a snapshot are not in the tree
        }
        return new Computed(cats.get(root.id()), cats, items, ungraded[0]);
    }

    /**
     * Calculation node of {@code c}. A closed child with a snapshot enters as an item with its frozen total (or ungraded); {@code matters}:
     * its grade weighs in the course total (no 0 percentage on the path), to count the ungraded submissions that matter.
     */
    private Node build(Cat c, BigDecimal weight, View view, Map<UUID, CellOut> cells, Map<UUID, Snapshot> snapshots, Map<UUID, Res> cats,
                       List<UUID> frozenTops, boolean matters, int[] ungraded) {
        boolean percent = c.isPercent();
        List<Node> kids = new ArrayList<>();
        for (Cat k : children(c)) {
            if (!percent) continue;         // the structure does not allow categories under a sum; if there were any, they are not computed
            BigDecimal w = k.weight() == null ? ZERO : k.weight();
            Snapshot photo = k.isClosed() ? snapshots.get(k.id()) : null;
            if (photo != null) {
                Res frozen = fillFrozen(k, photo, view, cats);
                frozenTops.add(k.id());
                kids.add(Node.item(k.id().toString(), w, frozen.ratio() == null ? CellValue.exempt(BigDecimal.ONE) : CellValue.graded(frozen.ratio(), BigDecimal.ONE)));
            } else {
                kids.add(build(k, w, view, cells, snapshots, cats, frozenTops, matters && w.signum() > 0, ungraded));
            }
        }
        for (Column col : columnsOf(c)) {
            if (!col.counts() || col.maxPoints() == null || col.maxPoints().signum() <= 0) continue;
            BigDecimal w = percent ? (col.weight() == null ? ZERO : col.weight()) : null;
            if (view == View.OFFICIAL && !col.forStudents()) {
                // if exempted, the hidden mark will never arrive: it does not leave the grade non-definitive
                if (marksHidden(col)) {
                    CellOut out = cells.get(col.ref());
                    boolean exempt = out != null && "EXEMPT".equals(out.state());
                    kids.add(Node.item(col.ref().toString(), w, exempt ? CellValue.exempt(col.maxPoints()) : CellValue.pending(col.maxPoints())));
                }
                continue;
            }
            CellOut out = cells.get(col.ref());
            kids.add(Node.item(col.ref().toString(), w, value(out, col.maxPoints())));
            if ("SUBMITTED".equals(out.state()) && matters && (w == null || w.signum() > 0)) ungraded[0]++;
        }
        return new Node(c.id().toString(), percent ? Node.Method.PERCENT : Node.Method.SUM, weight, kids, null);
    }

    /** Copies the snapshot's totals for {@code k} and its subcategories; returns {@code k}'s (ungraded if the snapshot lacks it). */
    private Res fillFrozen(Cat k, Snapshot photo, View view, Map<UUID, Res> cats) {
        Res mine = null;
        List<Cat> stack = new ArrayList<>(List.of(k));
        while (!stack.isEmpty()) {
            Cat c = stack.removeLast();
            SnapTotal t = photo.totals().get(c.id());
            Res r = t == null ? null : view == View.OFFICIAL ? t.official() : t.preview();
            if (r == null) r = new Res(null, true, 0, null);
            cats.put(c.id(), r);
            if (c == k) mine = r;
            stack.addAll(children(c));
        }
        return mine;
    }

    private static CellValue value(CellOut out, BigDecimal max) {
        return switch (out.state()) {
            case "GRADED" -> out.points() == null ? CellValue.pending(max) : CellValue.graded(out.points(), max);
            case "MISSED" -> CellValue.missed(max);
            case "EXEMPT" -> CellValue.exempt(max);
            default -> CellValue.pending(max);
        };
    }

    private static Res res(Result.NodeResult n) { return new Res(n.ratio(), n.definitive(), n.pending(), n.effectiveWeight()); }
}
