package cloud.aulasvirtuales.lms.gradebook.internal;

import static cloud.aulasvirtuales.lms.gradebook.internal.ValidationErrors.invalid;

import cloud.aulasvirtuales.lms.access.Capabilities;
import cloud.aulasvirtuales.lms.access.Permissions;
import cloud.aulasvirtuales.lms.catalog.CourseView;
import cloud.aulasvirtuales.lms.catalog.Courses;
import cloud.aulasvirtuales.lms.gradebook.internal.StructureStore.Cat;
import cloud.aulasvirtuales.lms.gradebook.internal.StructureStore.Itm;
import cloud.aulasvirtuales.lms.gradebook.internal.Template.Node;
import cloud.aulasvirtuales.lms.grading.ActivityGradeSource.ActivityColumn;
import cloud.aulasvirtuales.lms.grading.ActivityGrades;
import cloud.aulasvirtuales.lms.material.ItemKind;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Class: StructureService
 *
 * Gradebook structure of a course (spec front E §4-§7): the tree root → blocks/categories → categories → items. The course's assignments
 * show up on their own (virtual placement by due date) and only get a row when the teacher moves them or gives them a percentage. A course
 * without a gradebook has the default structure (spec §5: root «Suma de puntos» with no children over all its assignments, with a
 * deterministic id): the first time it is touched that root is created, without a template. The institution's template is only applied
 * automatically to courses created after it is saved ({@link #seedNewCourse}, when the course is created; Ruling 8 revised); to a course
 * that already existed, only on request ({@link #applyTemplate}). Every write requires {@code course:update} (403), an editable course (409)
 * and serialises the course's changes by locking its root.
 */
@Service
public class StructureService {

    private static final BigDecimal HUNDRED = new BigDecimal("100.00");
    private static final BigDecimal ZERO = new BigDecimal("0.00");
    private static final int MAX_NAME = 120;
    private static final int MAX_LABEL = 40;

    // ---- view

    public record StructureView(CategoryView root) { }

    /** {@code weight}: percentage under a {@code PERCENT} parent (null otherwise); {@code unweighted}: percentage 0 still to be assigned;
     * {@code weightsSum}: sum of its children's percentages ({@code PERCENT} only); {@code locked}: branch of a fixed template. */
    public record CategoryView(UUID id, String kind, String name, String method, BigDecimal weight, boolean unweighted, BigDecimal weightsSum,
                               int position, LocalDate startsOn, LocalDate endsOn, UUID templateBlockId, boolean locked, String status,
                               long version, List<CategoryView> categories, List<ItemView> items) { }

    /**
     * {@code virtual}: the assignment has no row yet (its place comes from its due date); {@code live}: assignments only, visible to
     * students; {@code kind}: the activity type (assignment, quiz or SCORM package; null on gradebook items).
     */
    public record ItemView(UUID id, String source, UUID activityItemId, String name, BigDecimal maxPoints, List<String> labels,
                           BigDecimal weight, boolean unweighted, boolean published, boolean virtual, Boolean live, Integer position,
                           ItemKind kind) { }

    // ---- inputs

    public record CategoryInput(UUID parentId, String kind, String name, String method, LocalDate startsOn, LocalDate endsOn) { }

    public record CategoryUpdate(String name, String method, LocalDate startsOn, LocalDate endsOn, List<WeightInput> weights, Long version) { }

    /** {@code sourceWeights}: the new distribution of the source parent when a child with a percentage is taken away. */
    public record CategoryMove(UUID parentId, Integer position, Long version, List<WeightInput> sourceWeights) { }

    /** Optional body of deletions: the category's {@code version} and the parent's new distribution if the deletion leaves it not summing 100. */
    public record Leave(Long version, List<WeightInput> weights) { }

    public record ItemInput(UUID categoryId, String source, String name, BigDecimal maxPoints, List<String> labels) { }

    public record ItemUpdate(String name, BigDecimal maxPoints, List<String> labels) { }

    public record ItemMove(UUID categoryId, Integer position, List<WeightInput> sourceWeights) { }

    public record WeightInput(UUID id, BigDecimal weight) { }

    public record WeightsInput(UUID parentId, List<WeightInput> weights) { }

    private final Courses courses;
    private final Permissions permissions;
    private final ActivityGrades activities;
    private final StructureStore store;
    private final TemplateStore templates;
    private final ZoneId zone;

    public StructureService(Courses courses, Permissions permissions, ActivityGrades activities, StructureStore store,
                            TemplateStore templates, GradebookProperties properties) {
        this.zone = properties.zoneId();
        this.courses = courses;
        this.permissions = permissions;
        this.activities = activities;
        this.store = store;
        this.templates = templates;
    }

    // ---- reading

    /**
     * Function: structure
     *
     * Whoever edits the course, grades (assignments) or views all grades can see the structure; 403 for everyone else. The first time a
     * course's gradebook is touched its default root is created («Suma de puntos», no template), so reading may also write.
     */
    @Transactional
    public StructureView structure(UUID courseId) {
        CourseView course = courses.require(courseId);
        UUID me = currentUser();
        long node = course.nodeId();
        if (!permissions.has(me, Capabilities.COURSE_UPDATE, node) && !permissions.has(me, Capabilities.GRADES_VIEWALL, node)
                && !permissions.has(me, Capabilities.ASSIGNMENT_GRADE, node)) {
            throw new DomainException(ErrorCode.FORBIDDEN);
        }
        return view(load(course, false));
    }

    // ---- categories

    @Transactional
    public StructureView createCategory(UUID courseId, CategoryInput in) {
        Model m = begin(courseId);
        Cat parent = in.parentId() == null ? m.root : m.cat(in.parentId());
        String kind = in.kind() == null ? "CATEGORY" : in.kind();
        if (!kind.equals("BLOCK") && !kind.equals("CATEGORY")) throw invalid("kind", "invalid");
        if (kind.equals("BLOCK") && !parent.isRoot()) throw invalid("kind", "block_only_under_root");
        requireCanHoldCategories(m, parent);
        if (m.inClosed(parent)) throw new DomainException(ErrorCode.GRADEBOOK_BLOCK_CLOSED);
        if (m.lockedForAdd(parent)) throw new DomainException(ErrorCode.GRADEBOOK_TEMPLATE_LOCKED);
        String name = name(in.name());
        String method = method(in.method(), "SUM");
        checkDates(in.startsOn(), in.endsOn());
        if (kind.equals("BLOCK")) checkNoOverlap(m, null, in.startsOn(), in.endsOn());
        store.insertCategory(m.course.id(), new Cat(UUID.randomUUID(), parent.id(), kind, name, method, parent.isPercent() ? ZERO : null,
                m.childCategories(parent).size(), in.startsOn(), in.endsOn(), null, "OPEN", 0));
        return view(reload(m));
    }

    @Transactional
    public StructureView updateCategory(UUID courseId, UUID id, CategoryUpdate in) {
        Model m = begin(courseId);
        Cat c = m.cat(id);
        checkVersion(c, in.version());
        String name = name(in.name());
        String method = method(in.method(), null);
        if (c.isRoot() && (in.startsOn() != null || in.endsOn() != null)) throw invalid("startsOn", "not_allowed");
        checkDates(in.startsOn(), in.endsOn());
        if (m.inClosed(c)) throw new DomainException(ErrorCode.GRADEBOOK_BLOCK_CLOSED);
        boolean renamed = !name.equals(c.name());
        boolean methodChanged = !method.equals(c.method());
        boolean datesChanged = !Objects.equals(in.startsOn(), c.startsOn()) || !Objects.equals(in.endsOn(), c.endsOn());
        if (m.locked(c) && (renamed || methodChanged || datesChanged)) throw new DomainException(ErrorCode.GRADEBOOK_TEMPLATE_LOCKED);
        if (c.kind().equals("BLOCK")) checkNoOverlap(m, c, in.startsOn(), in.endsOn());
        if (methodChanged && method.equals("SUM")) {
            if (!m.childCategories(c).isEmpty()) throw invalid("method", "sum_has_categories");
            for (Itm i : m.itemsOf(c)) store.setItemWeight(i.id(), null);
        }
        store.updateCategory(c.id(), name, method, in.startsOn(), in.endsOn());
        if (methodChanged && method.equals("PERCENT")) {
            for (Itm i : m.itemsOf(c)) store.setItemWeight(i.id(), i.isQualitative() ? null : ZERO);
            for (Cat k : m.childCategories(c)) store.setCategoryWeight(k.id(), ZERO);
            // assignments (with no row, or with the row a close left them) stay at 0 % unassigned; anything else needs its distribution in the
            // same request
            boolean realChildren = !m.childCategories(c).isEmpty() || m.itemsOf(c).stream().anyMatch(i -> !i.isQualitative() && !i.isActivity());
            if (realChildren && in.weights() == null) throw invalid("weights", "weights_must_sum_100", Map.of("sum", ZERO));
        }
        if (method.equals("PERCENT") && in.weights() != null) applyWeights(m, c, m.percentChildren(c), in.weights());
        return view(reload(m));
    }

    @Transactional
    public StructureView moveCategory(UUID courseId, UUID id, CategoryMove mv) {
        Model m = begin(courseId);
        Cat c = m.cat(id);
        if (c.isRoot()) throw invalid("id", "root_not_movable");
        checkVersion(c, mv.version());
        Cat target = mv.parentId() == null ? m.root : m.cat(mv.parentId());
        if (target.id().equals(c.id()) || m.subtree(c).contains(target.id())) throw invalid("parentId", "cycle");
        if (c.kind().equals("BLOCK") && !target.isRoot()) throw invalid("parentId", "block_only_under_root");
        boolean sameParent = target.id().equals(c.parentId());
        if (!sameParent) {
            requireCanHoldCategories(m, target);
            if (m.depth(target) + 1 + m.height(c) > 2) throw invalid("parentId", "too_deep");
        }
        if (m.inClosed(c) || m.inClosed(target)) throw new DomainException(ErrorCode.GRADEBOOK_BLOCK_CLOSED);
        if (!sameParent && (m.locked(c) || m.lockedForAdd(target))) throw new DomainException(ErrorCode.GRADEBOOK_TEMPLATE_LOCKED);
        if (!sameParent) release(m, m.cat(c.parentId()), c, mv.sourceWeights());
        List<Cat> siblings = new ArrayList<>(m.childCategories(target));
        siblings.removeIf(s -> s.id().equals(c.id()));
        int at = clamp(mv.position(), siblings.size());
        siblings.add(at, c);
        for (int i = 0; i < siblings.size(); i++) {
            Cat s = siblings.get(i);
            if (s.id().equals(c.id())) store.placeCategory(c.id(), target.id(), sameParent ? c.weight() : (target.isPercent() ? ZERO : null), i);
            else store.setCategoryPosition(s.id(), i);
        }
        return view(reload(m));
    }

    @Transactional
    public StructureView deleteCategory(UUID courseId, UUID id, Leave leave) {
        Model m = begin(courseId);
        Cat c = m.cat(id);
        if (c.isRoot()) throw invalid("id", "root_not_deletable");
        checkVersion(c, leave == null ? null : leave.version());
        if (m.locked(c)) throw new DomainException(ErrorCode.GRADEBOOK_TEMPLATE_LOCKED);
        Set<UUID> subtree = m.subtree(c);
        if (m.cats.stream().anyMatch(k -> subtree.contains(k.id()) && k.isClosed())) throw new DomainException(ErrorCode.GRADEBOOK_CATEGORY_IN_USE);
        if (m.closedAbove(c)) throw new DomainException(ErrorCode.GRADEBOOK_BLOCK_CLOSED);
        // assignment cells (exemptions) hang from the course item and survive: only those of manual and qualitative items count
        Set<UUID> itemIds = new HashSet<>();
        for (Itm i : m.items) if (subtree.contains(i.categoryId()) && !i.isActivity()) itemIds.add(i.id());
        store.lockItems(itemIds);
        if (store.hasCells(itemIds, Set.of()) || store.hasSnapshots(subtree)) throw new DomainException(ErrorCode.GRADEBOOK_CATEGORY_IN_USE);
        release(m, m.cat(c.parentId()), c, leave == null ? null : leave.weights());
        store.deleteCategories(List.of(c.id()));        // the cascade takes the subtree and its items; assignments go back to their virtual place
        return view(reload(m));
    }

    /** Percentages of the children of a {@code PERCENT} parent (categories, graded items and assignments), which must sum 100.00. */
    @Transactional
    public StructureView setWeights(UUID courseId, WeightsInput in) {
        Model m = begin(courseId);
        Cat parent = in.parentId() == null ? m.root : m.cat(in.parentId());
        if (!parent.isPercent()) throw invalid("parentId", "not_percent");
        if (m.inClosed(parent)) throw new DomainException(ErrorCode.GRADEBOOK_BLOCK_CLOSED);
        applyWeights(m, parent, m.percentChildren(parent), in.weights() == null ? List.of() : in.weights());
        return view(reload(m));
    }

    // ---- items

    @Transactional
    public StructureView createItem(UUID courseId, ItemInput in) {
        Model m = begin(courseId);
        Cat parent = in.categoryId() == null ? m.root : m.cat(in.categoryId());
        String source = in.source() == null ? "" : in.source();
        if (!source.equals("MANUAL") && !source.equals("QUALITATIVE")) throw invalid("source", "invalid");
        String name = name(in.name());
        BigDecimal max = null;
        List<String> labels = null;
        if (source.equals("MANUAL")) max = maxPoints(in.maxPoints());
        else labels = labels(in.labels());
        if (m.inClosed(parent)) throw new DomainException(ErrorCode.GRADEBOOK_BLOCK_CLOSED);
        store.insertItem(m.course.id(), new Itm(UUID.randomUUID(), parent.id(), source, null, name, max, labels,
                parent.isPercent() && source.equals("MANUAL") ? ZERO : null, false, m.itemsOf(parent).size()));
        return view(reload(m));
    }

    @Transactional
    public StructureView updateItem(UUID courseId, UUID id, ItemUpdate in) {
        Model m = begin(courseId);
        Itm i = m.row(id).orElseThrow(() -> m.virtual(id).isPresent() ? invalid("source", "activity_read_only") : new DomainException(ErrorCode.NOT_FOUND));
        if (i.isActivity()) throw invalid("source", "activity_read_only");
        String name = name(in.name());
        Cat parent = m.cat(i.categoryId());
        if (m.inClosed(parent)) throw new DomainException(ErrorCode.GRADEBOOK_BLOCK_CLOSED);
        BigDecimal max = i.maxPoints();
        List<String> labels = i.labels();
        store.lockItems(List.of(i.id()));       // a cell write that already validated against the old value waits for this change
        if (i.isQualitative()) {
            labels = labels(in.labels());
            Set<String> kept = new HashSet<>(labels);
            if (!kept.containsAll(store.labelsGiven(i.id()))) throw invalid("labels", "label_in_use");
        } else {
            max = maxPoints(in.maxPoints());
            BigDecimal given = store.maxPointsGiven(i.id());
            if (given != null && given.compareTo(max) > 0) throw invalid("maxPoints", "below_existing_grades");
        }
        store.updateItem(i.id(), name, max, labels);
        return view(reload(m));
    }

    /** {@code id}: the item's row or, for an assignment with no row, the assignment itself (moving it creates the row). */
    @Transactional
    public StructureView moveItem(UUID courseId, UUID id, ItemMove mv) {
        Model m = begin(courseId);
        Optional<Itm> row = m.row(id);
        Optional<ActivityColumn> virtual = row.isPresent() ? Optional.empty() : m.virtual(id);
        if (row.isEmpty() && virtual.isEmpty()) throw new DomainException(ErrorCode.NOT_FOUND);
        Cat target = mv.categoryId() == null ? m.root : m.cat(mv.categoryId());
        if (m.inClosed(target)) throw new DomainException(ErrorCode.GRADEBOOK_BLOCK_CLOSED);
        Cat from = row.isPresent() ? m.cat(row.get().categoryId()) : m.placementOf(virtual.get());
        if (m.inClosed(from)) throw new DomainException(ErrorCode.GRADEBOOK_BLOCK_CLOSED);
        if (row.isPresent() && !from.id().equals(target.id())) release(m, from, row.get(), mv.sourceWeights());
        UUID itemId = row.map(Itm::id).orElseGet(UUID::randomUUID);
        List<Itm> siblings = new ArrayList<>(m.itemsOf(target));
        siblings.removeIf(s -> s.id().equals(itemId));
        int at = clamp(mv.position(), siblings.size());
        boolean counts = row.map(r -> !r.isQualitative()).orElse(true);
        boolean sameCategory = row.isPresent() && row.get().categoryId().equals(target.id());
        BigDecimal weight = !target.isPercent() || !counts ? null : (sameCategory && row.get().weight() != null ? row.get().weight() : ZERO);
        List<UUID> order = new ArrayList<>(siblings.stream().map(Itm::id).toList());
        order.add(at, itemId);
        for (int k = 0; k < order.size(); k++) {
            UUID sid = order.get(k);
            if (!sid.equals(itemId)) {
                store.setItemPosition(sid, k);
            } else if (row.isPresent()) {
                store.placeItem(itemId, target.id(), weight, k);
            } else {
                ActivityColumn col = virtual.get();
                store.insertItem(m.course.id(), new Itm(itemId, target.id(), "ACTIVITY", col.itemId(), cut(col.title()), null, null, weight, true, k));
            }
        }
        return view(reload(m));
    }

    /** Deletes a manual or qualitative item with its cells; the history remembers what each one held. Assignments are not deleted here. */
    @Transactional
    public StructureView deleteItem(UUID courseId, UUID id, Leave leave) {
        Model m = begin(courseId);
        Itm i = m.row(id).orElse(null);
        if (i == null) {
            if (m.virtual(id).isPresent()) throw invalid("source", "activity_read_only");
            throw new DomainException(ErrorCode.NOT_FOUND);
        }
        if (i.isActivity()) throw invalid("source", "activity_read_only");
        Cat parent = m.cat(i.categoryId());
        if (m.inClosed(parent)) throw new DomainException(ErrorCode.GRADEBOOK_BLOCK_CLOSED);
        store.lockItems(List.of(i.id()));
        release(m, parent, i, leave == null ? null : leave.weights());
        store.deleteItem(m.course.id(), i, currentUser());
        return view(reload(m));
    }

    /**
     * Function: setPublished
     *
     * Only {@code MANUAL} and {@code QUALITATIVE} items: activity items are always published. A closed block does not change.
     */
    @Transactional
    public StructureView setPublished(UUID courseId, UUID id, Boolean published) {
        Model m = begin(courseId);
        if (published == null) throw invalid("published", "required");
        Itm i = m.row(id).orElse(null);
        if (i == null) {
            if (m.virtual(id).isPresent()) throw invalid("source", "activity_always_published");
            throw new DomainException(ErrorCode.NOT_FOUND);
        }
        if (i.isActivity()) throw invalid("source", "activity_always_published");
        if (m.inClosed(m.cat(i.categoryId()))) throw new DomainException(ErrorCode.GRADEBOOK_BLOCK_CLOSED);
        store.setPublished(i.id(), published);
        return view(reload(m));
    }

    // ---- template

    /**
     * Function: applyTemplate
     *
     * Replaces the course's categories with those of the institution's template; only if there are no manual items, cells or closed blocks.
     */
    @Transactional
    public StructureView applyTemplate(UUID courseId) {
        Model m = begin(courseId);
        Template tpl = templates.current();
        if (tpl.nodes().isEmpty()) throw invalid("template", "empty");
        Set<UUID> all = new HashSet<>();
        m.cats.forEach(k -> all.add(k.id()));
        if (m.items.stream().anyMatch(i -> !i.isActivity()) || store.courseHasCells(courseId) || m.cats.stream().anyMatch(Cat::isClosed)
                || store.hasSnapshots(all)) {
            throw new DomainException(ErrorCode.GRADEBOOK_TEMPLATE_NOT_APPLICABLE);
        }
        store.deleteChildrenOfRoot(m.root.id());
        store.setRootMethod(m.root.id(), "PERCENT");
        insertNodes(courseId, m.root.id(), tpl.nodes());
        return view(reload(m));
    }

    /**
     * Function: seedNewCourse
     *
     * A newly created course receives the institution's template, if there is one (spec §7: «applies to new courses»): its root becomes
     * {@code PERCENT} with the template's nodes. It is called by {@link GradebookCourseSetup} when {@code CourseCreated} is published,
     * inside the transaction that creates the course. Without a template it writes nothing: the course keeps the default structure, which
     * is created when it is touched.
     */
    @Transactional
    void seedNewCourse(UUID courseId) {
        Template tpl = templates.current();
        if (tpl.nodes().isEmpty()) return;
        CourseView course = courses.require(courseId);
        UUID rootId = rootIdOf(course);
        if (!store.lockRoot(course.id(), rootId, cut(course.fullName()))) return;     // it already had a gradebook: not touched
        store.setRootMethod(rootId, "PERCENT");
        insertNodes(course.id(), rootId, tpl.nodes());
    }

    private void insertNodes(UUID courseId, UUID parentId, List<Node> nodes) {
        for (int i = 0; i < nodes.size(); i++) {
            Node n = nodes.get(i);
            UUID id = UUID.randomUUID();
            store.insertCategory(courseId, new Cat(id, parentId, n.kind(), n.name(), n.method(), n.weight(), i, n.startsOn(), n.endsOn(), n.id(), "OPEN", 0));
            insertNodes(courseId, id, n.children());
        }
    }

    // ---- shared rules

    /**
     * Function: release
     *
     * A child with a percentage leaving a {@code PERCENT} parent (because it moves to another parent or is deleted) would leave the others
     * summing less than 100.00: it is rejected (422 with the resulting sum) unless the request carries the source parent's new
     * distribution. A child with 0.00 leaves freely.
     */
    private void release(Model m, Cat source, Object leaving, List<WeightInput> newWeights) {
        if (!source.isPercent()) return;
        UUID leavingId = leaving instanceof Cat k ? k.id() : ((Itm) leaving).id();
        BigDecimal w = leaving instanceof Cat k ? k.weight() : ((Itm) leaving).weight();
        if (w == null || w.signum() == 0) return;
        List<Object> remaining = new ArrayList<>(m.percentChildren(source));
        remaining.removeIf(o -> (o instanceof Cat k && k.id().equals(leavingId)) || (o instanceof Itm i && i.id().equals(leavingId)));
        boolean onlyTasks = remaining.stream().allMatch(StructureService::unweightedTask);
        if (newWeights != null && !(onlyTasks && newWeights.isEmpty())) {
            applyWeights(m, source, remaining, newWeights);
            return;
        }
        BigDecimal sum = BigDecimal.ZERO;
        for (Object o : remaining) sum = sum.add(o instanceof Cat k && k.weight() != null ? k.weight() : o instanceof Itm i && i.weight() != null ? i.weight() : BigDecimal.ZERO);
        // with no children, or only assignments at 0 % unassigned (with no row or pinned on close, as when switching to PERCENT), the parent
        // is left with nothing to sum
        if (remaining.stream().anyMatch(o -> !unweightedTask(o))) throw invalid("weights", "weights_must_sum_100", Map.of("sum", sum.setScale(2)));
    }

    private void applyWeights(Model m, Cat parent, List<Object> childList, List<WeightInput> entries) {
        Map<UUID, Object> children = new LinkedHashMap<>();       // id → Cat | Itm | ActivityColumn
        for (Object o : childList) {
            children.put(o instanceof Cat k ? k.id() : o instanceof Itm i ? i.id() : ((ActivityColumn) o).itemId(), o);
        }
        Map<UUID, BigDecimal> given = new LinkedHashMap<>();
        for (int n = 0; n < entries.size(); n++) {
            WeightInput w = entries.get(n);
            String at = "weights[" + n + "]";
            if (w == null || w.id() == null) throw invalid(at + ".id", "required");
            if (w.weight() == null || w.weight().signum() < 0 || w.weight().compareTo(HUNDRED) > 0 || w.weight().stripTrailingZeros().scale() > 2) {
                throw invalid(at + ".weight", "invalid");
            }
            if (!children.containsKey(w.id())) throw invalid(at + ".id", "not_a_child");
            if (given.put(w.id(), w.weight().setScale(2)) != null) throw invalid(at + ".id", "duplicate");
        }
        for (Map.Entry<UUID, Object> e : children.entrySet()) {
            if (!given.containsKey(e.getKey()) && !unweightedTask(e.getValue())) throw invalid("weights", "missing_child");
        }
        if (!children.isEmpty()) {
            BigDecimal sum = given.values().stream().reduce(BigDecimal.ZERO, BigDecimal::add).setScale(2);
            if (sum.compareTo(HUNDRED) != 0) throw invalid("weights", "weights_must_sum_100", Map.of("sum", sum));
        }
        for (Map.Entry<UUID, Object> e : children.entrySet()) {
            if (e.getValue() instanceof Cat k && m.locked(k) && k.weight() != null && k.weight().compareTo(given.get(e.getKey())) != 0) {
                throw new DomainException(ErrorCode.GRADEBOOK_TEMPLATE_LOCKED);
            }
        }
        int next = m.itemsOf(parent).size();
        for (Map.Entry<UUID, Object> e : children.entrySet()) {
            BigDecimal w = given.getOrDefault(e.getKey(), ZERO);
            if (e.getValue() instanceof Cat k) {
                store.setCategoryWeight(k.id(), w);
            } else if (e.getValue() instanceof Itm i) {
                store.setItemWeight(i.id(), w);
            } else if (given.containsKey(e.getKey())) {
                ActivityColumn col = (ActivityColumn) e.getValue();
                store.insertItem(m.course.id(), new Itm(UUID.randomUUID(), parent.id(), "ACTIVITY", col.itemId(), cut(col.title()), null, null, w, true, next++));
            }
        }
    }

    /**
     * Assignment at 0 % «unweighted»: with no row, or with the row a close (or a move) left it and still without a percentage. As in
     * reading (Ruling 20), it is not a child with a percentage: it may be missing from a distribution (it stays at 0 %) and a parent with
     * only those does not sum.
     */
    private static boolean unweightedTask(Object child) {
        return child instanceof ActivityColumn || (child instanceof Itm i && i.isActivity() && (i.weight() == null || i.weight().signum() == 0));
    }

    private static void checkVersion(Cat c, Long version) {
        if (version != null && version != c.version()) throw new DomainException(ErrorCode.GRADEBOOK_CONFLICT);
    }

    /** Two sibling blocks cannot have overlapping dates (each assignment falls in a single block). Only those that have both count. */
    private static void checkNoOverlap(Model m, Cat self, LocalDate startsOn, LocalDate endsOn) {
        if (startsOn == null || endsOn == null) return;
        for (Cat o : m.childCategories(m.root)) {
            if (!o.kind().equals("BLOCK") || (self != null && o.id().equals(self.id())) || o.startsOn() == null || o.endsOn() == null) continue;
            if (!startsOn.isAfter(o.endsOn()) && !o.startsOn().isAfter(endsOn)) throw invalid("startsOn", "overlaps_block");
        }
    }

    private void requireCanHoldCategories(Model m, Cat parent) {
        if (m.depth(parent) >= 2) throw invalid("parentId", "too_deep");
        if (!parent.isPercent()) throw invalid("parentId", "sum_has_categories");
    }

    private static String name(String raw) {
        String n = raw == null ? "" : raw.strip();
        if (n.isEmpty() || n.length() > MAX_NAME) throw invalid("name", "invalid");
        return n;
    }

    private static String method(String raw, String fallback) {
        String v = raw == null ? fallback : raw;
        if (!"SUM".equals(v) && !"PERCENT".equals(v)) throw invalid("method", "invalid");
        return v;
    }

    private static void checkDates(LocalDate startsOn, LocalDate endsOn) {
        if (startsOn != null && endsOn != null && endsOn.isBefore(startsOn)) throw invalid("endsOn", "before_start");
    }

    private static BigDecimal maxPoints(BigDecimal raw) {
        if (raw == null) throw invalid("maxPoints", "required");
        if (raw.signum() <= 0 || raw.compareTo(new BigDecimal("1000")) > 0 || raw.stripTrailingZeros().scale() > 2) throw invalid("maxPoints", "invalid");
        return raw.setScale(2);
    }

    private static List<String> labels(List<String> raw) {
        if (raw == null || raw.size() < 2 || raw.size() > 10) throw invalid("labels", "invalid_count");
        List<String> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (int n = 0; n < raw.size(); n++) {
            String l = raw.get(n) == null ? "" : raw.get(n).strip();
            if (l.isEmpty() || l.length() > MAX_LABEL) throw invalid("labels[" + n + "]", "invalid");
            if (!seen.add(l.toLowerCase(Locale.ROOT))) throw invalid("labels[" + n + "]", "duplicate");
            out.add(l);
        }
        return out;
    }

    private static int clamp(Integer position, int size) { return position == null ? size : Math.max(0, Math.min(position, size)); }

    static String cut(String s) { return s.length() <= MAX_NAME ? s : s.substring(0, MAX_NAME); }

    private static UUID currentUser() { return AuthenticatedPrincipal.current().userId(); }

    // ---- loading

    /** Permission (403), closed period (409) and tree loaded with the root created and locked. */
    Model begin(UUID courseId) {
        CourseView course = courses.require(courseId);
        if (!permissions.has(currentUser(), Capabilities.COURSE_UPDATE, course.nodeId())) throw new DomainException(ErrorCode.FORBIDDEN);
        course.requireWritable();
        return load(course, true);
    }

    /**
     * Like {@link #begin} without checking permissions (the caller already did: closing by period asks for another capability): editable
     * course (409), root created (the default one, the first time) and locked {@code FOR UPDATE}, and the gradebook with the assignments
     * seen at time {@code now}.
     */
    Model lockForWrite(CourseView course, Instant now) {
        course.requireWritable();
        return load(course, true, activities.columns(course.id(), now));
    }

    private Model reload(Model m) { return load(m.course, false); }

    /**
     * A course's gradebook for reading grades ({@link GradebookReader}), without checking permissions, with the assignments seen at time
     * {@code now}. With {@code materialize} it behaves like reading the structure (the first time it creates the default root); without it
     * it never writes: if the course has no gradebook yet, it builds it in memory exactly as the first read would create it (usable inside
     * a read-only transaction).
     */
    Model readModel(CourseView course, Instant now, boolean materialize) {
        if (materialize) return load(course, false, activities.columns(course.id(), now));
        return readModels(List.of(course), now).get(course.id());
    }

    /**
     * The gradebooks of several courses for reading, without writing and with a fixed number of queries (categories, items, assignments and
     * template of all of them at once). A course without a gradebook is built in memory as its first read would create it: the default
     * root («Suma de puntos» over all its assignments, spec §5), never the template, which only reaches new courses on its own (Ruling 8
     * revised). That way saving a template does not change the grade of any course that already existed.
     */
    Map<UUID, Model> readModels(Collection<CourseView> list, Instant now) {
        Map<UUID, Model> out = new LinkedHashMap<>();
        if (list.isEmpty()) return out;
        List<UUID> ids = list.stream().map(CourseView::id).toList();
        Map<UUID, List<Cat>> cats = store.categories(ids);
        Map<UUID, List<Itm>> items = store.items(ids);
        Map<UUID, List<ActivityColumn>> columns = activities.columns(ids, now);
        Template tpl = templates.current();
        for (CourseView course : list) {
            List<ActivityColumn> cols = columns.getOrDefault(course.id(), List.of());
            List<Cat> own = cats.getOrDefault(course.id(), List.of());
            Optional<Cat> root = own.stream().filter(Cat::isRoot).findFirst();
            if (root.isPresent()) {
                out.put(course.id(), new Model(course, root.get(), new ArrayList<>(own), items.getOrDefault(course.id(), List.of()), cols, tpl.editable(), zone));
                continue;
            }
            List<Cat> mem = new ArrayList<>();
            mem.add(new Cat(rootIdOf(course), null, "ROOT", cut(course.fullName()), "SUM", null, 0, null, null, null, "OPEN", 0));
            out.put(course.id(), new Model(course, mem.get(0), mem, List.of(), cols, tpl.editable(), zone));
        }
        return out;
    }

    private static UUID rootIdOf(CourseView course) {
        return UUID.nameUUIDFromBytes(("gradebook-root:" + course.id()).getBytes(StandardCharsets.UTF_8));
    }

    /**
     * Loads the course's gradebook. Writes lock the root before reading; a read only touches it the first time (when it does not exist
     * yet). The root created that way is the default one («Suma de puntos», no children): a course that existed before the template does not
     * receive it when opened (Ruling 8 revised; that is what «Aplicar la plantilla» is for).
     */
    private Model load(CourseView course, boolean forWrite) {
        return load(course, forWrite, null);
    }

    /** {@code columns}: the activities already read at a given time, or {@code null} to read them now. */
    private Model load(CourseView course, boolean forWrite, List<ActivityColumn> columns) {
        if (forWrite || !store.rootExists(course.id())) store.lockRoot(course.id(), rootIdOf(course), cut(course.fullName()));
        List<Cat> cats = new ArrayList<>(store.categories(course.id()));
        Cat root = cats.stream().filter(Cat::isRoot).findFirst().orElseThrow();
        return new Model(course, root, cats, store.items(course.id()), columns != null ? columns : activities.columns(course.id(), Instant.now()),
                templates.current().editable(), zone);
    }

    // ---- tree view

    private StructureView view(Model m) { return new StructureView(categoryView(m, m.root, null)); }

    private CategoryView categoryView(Model m, Cat c, Cat parent) {
        boolean underPercent = parent != null && parent.isPercent();
        BigDecimal weight = underPercent ? (c.weight() == null ? ZERO : c.weight()) : null;
        List<CategoryView> kids = m.childCategories(c).stream().map(k -> categoryView(m, k, c)).toList();
        List<ItemView> items = new ArrayList<>();
        for (Itm i : m.itemsOf(c)) {
            ActivityColumn col = i.isActivity() ? m.columns.get(i.activityItemId()) : null;
            if (i.isActivity() && col == null) continue;
            items.add(itemView(c, i, col));
        }
        for (ActivityColumn col : m.virtualIn(c)) {
            items.add(new ItemView(null, "ACTIVITY", col.itemId(), col.title(), col.maxPoints(), null, c.isPercent() ? ZERO : null, c.isPercent(), true, true,
                    col.live(), null, col.kind()));
        }
        BigDecimal sum = null;
        if (c.isPercent()) {
            sum = BigDecimal.ZERO;
            for (Object o : m.percentChildren(c)) {
                BigDecimal w = o instanceof Cat k ? k.weight() : o instanceof Itm i ? i.weight() : null;
                if (w != null) sum = sum.add(w);
            }
            sum = sum.setScale(2);
        }
        return new CategoryView(c.id(), c.kind(), c.name(), c.method(), weight, underPercent && weight.signum() == 0, sum, c.position(), c.startsOn(),
                c.endsOn(), c.templateBlockId(), m.locked(c), c.status(), c.version(), kids, items);
    }

    private ItemView itemView(Cat parent, Itm i, ActivityColumn col) {
        boolean counts = !i.isQualitative();
        BigDecimal weight = parent.isPercent() && counts ? (i.weight() == null ? ZERO : i.weight()) : null;
        boolean unweighted = weight != null && weight.signum() == 0;
        if (col != null) {
            return new ItemView(i.id(), "ACTIVITY", i.activityItemId(), col.title(), col.maxPoints(), null, weight, unweighted, true, false, col.live(), i.position(),
                    col.kind());
        }
        return new ItemView(i.id(), i.source(), null, i.name(), i.maxPoints(), i.labels(), weight, unweighted, i.published(), false, null, i.position(),
                null);
    }

    /** The loaded gradebook: the course's categories, items and assignments, with the shape queries the rules use (and grade reading). */
    static final class Model {
        final CourseView course;
        final Cat root;
        final List<Cat> cats;
        final List<Itm> items;
        final Map<UUID, ActivityColumn> columns = new LinkedHashMap<>();
        final boolean templateEditable;
        private final ZoneId zone;
        private final Map<UUID, Cat> byId = new HashMap<>();
        private final Map<UUID, List<ActivityColumn>> virtualByCategory = new HashMap<>();

        Model(CourseView course, Cat root, List<Cat> cats, List<Itm> items, List<ActivityColumn> cols, boolean templateEditable, ZoneId zone) {
            this.zone = zone;
            this.course = course;
            this.root = root;
            this.cats = cats;
            this.items = items;
            this.templateEditable = templateEditable;
            cats.forEach(c -> byId.put(c.id(), c));
            cols.forEach(c -> columns.put(c.itemId(), c));
            Set<UUID> placed = new HashSet<>();
            items.stream().filter(Itm::isActivity).forEach(i -> placed.add(i.activityItemId()));
            for (ActivityColumn col : cols) {
                if (!placed.contains(col.itemId())) virtualByCategory.computeIfAbsent(placementOf(col).id(), k -> new ArrayList<>()).add(col);
            }
        }

        /** The root block whose dates (both set, endpoints included) contain the assignment's due date; otherwise the root. */
        Cat placementOf(ActivityColumn col) {
            if (col.dueAt() == null) return root;
            LocalDate due = col.dueAt().atZone(zone).toLocalDate();
            return childCategories(root).stream()
                    .filter(b -> b.kind().equals("BLOCK") && b.startsOn() != null && b.endsOn() != null && !due.isBefore(b.startsOn()) && !due.isAfter(b.endsOn()))
                    .findFirst().orElse(root);
        }

        Cat cat(UUID id) {
            Cat c = byId.get(id);
            if (c == null) throw new DomainException(ErrorCode.NOT_FOUND);
            return c;
        }

        Optional<Itm> row(UUID id) {
            return items.stream().filter(i -> i.id().equals(id)).findFirst()
                    .or(() -> items.stream().filter(i -> id.equals(i.activityItemId())).findFirst());
        }

        Optional<ActivityColumn> virtual(UUID id) {
            return Optional.ofNullable(columns.get(id));
        }

        List<Cat> childCategories(Cat parent) {
            return cats.stream().filter(c -> parent.id().equals(c.parentId())).sorted(Comparator.comparingInt(Cat::position)).toList();
        }

        List<Itm> itemsOf(Cat category) {
            return items.stream().filter(i -> i.categoryId().equals(category.id())).sorted(Comparator.comparingInt(Itm::position)).toList();
        }

        List<ActivityColumn> virtualIn(Cat category) { return virtualByCategory.getOrDefault(category.id(), List.of()); }

        /** Those that share the 100 % of a parent: categories, graded items (non-qualitative) and assignments with no row. */
        List<Object> percentChildren(Cat parent) {
            List<Object> out = new ArrayList<>(childCategories(parent));
            itemsOf(parent).stream().filter(i -> !i.isQualitative()).forEach(out::add);
            out.addAll(virtualIn(parent));
            return out;
        }

        int depth(Cat c) {
            int d = 0;
            for (Cat k = c; k.parentId() != null; k = byId.get(k.parentId())) d++;
            return d;
        }

        /** Levels of categories below {@code c} (0 if it has none). */
        int height(Cat c) {
            int h = 0;
            for (Cat k : childCategories(c)) h = Math.max(h, 1 + height(k));
            return h;
        }

        Set<UUID> subtree(Cat c) {
            Set<UUID> out = new LinkedHashSet<>();
            out.add(c.id());
            for (Cat k : childCategories(c)) out.addAll(subtree(k));
            return out;
        }

        boolean inClosed(Cat c) { return c.isClosed() || closedAbove(c); }

        /** The closed categories between {@code c} (included) and the root: those that may hold the snapshot that takes precedence over it. */
        Set<UUID> closedOnPath(Cat c) {
            Set<UUID> out = new LinkedHashSet<>();
            for (Cat k = c; k != null; k = k.parentId() == null ? null : byId.get(k.parentId())) if (k.isClosed()) out.add(k.id());
            return out;
        }

        /** Is any ancestor of {@code c} closed (not counting {@code c})? */
        boolean closedAbove(Cat c) {
            for (Cat k = c.parentId() == null ? null : byId.get(c.parentId()); k != null; k = k.parentId() == null ? null : byId.get(k.parentId())) {
                if (k.isClosed()) return true;
            }
            return false;
        }

        /** Branch of a fixed template: renaming, changing method, weights, moving or deleting its categories is forbidden. */
        boolean locked(Cat c) { return !templateEditable && c.templateBlockId() != null; }

        /** Adding a category under {@code parent} changes the structure of the fixed template. */
        boolean lockedForAdd(Cat parent) {
            if (templateEditable) return false;
            return parent.templateBlockId() != null || (parent.isRoot() && childCategories(parent).stream().anyMatch(k -> k.templateBlockId() != null));
        }
    }
}
