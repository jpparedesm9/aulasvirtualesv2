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
 * Estructura del libro de un curso (spec frente E §4-§7): el árbol raíz → bloques/categorías → categorías → ítems. Las tareas del curso
 * aparecen solas (colocación virtual por fecha de entrega) y solo ganan fila cuando el docente las mueve o les da un porcentaje. Un curso
 * sin libro tiene la estructura por defecto (spec §5: raíz «Suma de puntos» sin hijos sobre todas sus tareas, con un id determinista):
 * la primera vez que se toca se crea esa raíz, sin plantilla. La plantilla de la institución solo se aplica sola a los cursos creados
 * después de guardarla ({@link #seedNewCourse}, al crearse el curso; Ruling 8 revisado); a un curso que ya existía, solo a petición
 * ({@link #applyTemplate}). Toda escritura exige {@code course:update} (403), un curso editable (409) y serializa los cambios del curso
 * bloqueando su raíz.
 */
@Service
public class StructureService {

    private static final BigDecimal HUNDRED = new BigDecimal("100.00");
    private static final BigDecimal ZERO = new BigDecimal("0.00");
    private static final int MAX_NAME = 120;
    private static final int MAX_LABEL = 40;

    // ---- vista

    public record StructureView(CategoryView root) { }

    /** {@code weight}: porcentaje bajo un padre {@code PERCENT} (nulo si no); {@code unweighted}: porcentaje 0 por asignar;
     * {@code weightsSum}: suma de los porcentajes de sus hijos (solo {@code PERCENT}); {@code locked}: rama de una plantilla fija. */
    public record CategoryView(UUID id, String kind, String name, String method, BigDecimal weight, boolean unweighted, BigDecimal weightsSum,
                               int position, LocalDate startsOn, LocalDate endsOn, UUID templateBlockId, boolean locked, String status,
                               long version, List<CategoryView> categories, List<ItemView> items) { }

    /**
     * {@code virtual}: la tarea aún no tiene fila (su lugar sale de su fecha de entrega); {@code live}: solo tareas, visible para
     * estudiantes; {@code kind}: el tipo de la actividad (tarea, cuestionario o paquete SCORM; nulo en los ítems del libro).
     */
    public record ItemView(UUID id, String source, UUID activityItemId, String name, BigDecimal maxPoints, List<String> labels,
                           BigDecimal weight, boolean unweighted, boolean published, boolean virtual, Boolean live, Integer position,
                           ItemKind kind) { }

    // ---- entradas

    public record CategoryInput(UUID parentId, String kind, String name, String method, LocalDate startsOn, LocalDate endsOn) { }

    public record CategoryUpdate(String name, String method, LocalDate startsOn, LocalDate endsOn, List<WeightInput> weights, Long version) { }

    /** {@code sourceWeights}: el reparto nuevo del padre de origen cuando se lleva un hijo con porcentaje. */
    public record CategoryMove(UUID parentId, Integer position, Long version, List<WeightInput> sourceWeights) { }

    /** Cuerpo opcional de los borrados: {@code version} de la categoría y el reparto nuevo del padre si el borrado lo deja sin sumar 100. */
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

    // ---- lectura

    /**
     * Function: structure
     *
     * Quien edita el curso, califica (tareas) o ve todas las notas puede ver la estructura; 403 al resto. La primera vez que se toca el
     * libro de un curso se crea su raíz por defecto («Suma de puntos», sin plantilla), de modo que leer también puede escribir.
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

    // ---- categorías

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
            // las tareas (sin fila, o con la fila que les dejó un cierre) se quedan en 0 % sin asignar; lo demás necesita su reparto en la
            // misma petición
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
        // las celdas de las tareas (exoneraciones) cuelgan del ítem del curso y sobreviven: solo cuentan las de ítems manuales y cualitativos
        Set<UUID> itemIds = new HashSet<>();
        for (Itm i : m.items) if (subtree.contains(i.categoryId()) && !i.isActivity()) itemIds.add(i.id());
        store.lockItems(itemIds);
        if (store.hasCells(itemIds, Set.of()) || store.hasSnapshots(subtree)) throw new DomainException(ErrorCode.GRADEBOOK_CATEGORY_IN_USE);
        release(m, m.cat(c.parentId()), c, leave == null ? null : leave.weights());
        store.deleteCategories(List.of(c.id()));        // la cascada se lleva el subárbol y sus ítems; las tareas vuelven a su sitio virtual
        return view(reload(m));
    }

    /** Porcentajes de los hijos de un padre {@code PERCENT} (categorías, ítems con nota y tareas), que deben sumar 100.00. */
    @Transactional
    public StructureView setWeights(UUID courseId, WeightsInput in) {
        Model m = begin(courseId);
        Cat parent = in.parentId() == null ? m.root : m.cat(in.parentId());
        if (!parent.isPercent()) throw invalid("parentId", "not_percent");
        if (m.inClosed(parent)) throw new DomainException(ErrorCode.GRADEBOOK_BLOCK_CLOSED);
        applyWeights(m, parent, m.percentChildren(parent), in.weights() == null ? List.of() : in.weights());
        return view(reload(m));
    }

    // ---- ítems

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
        store.lockItems(List.of(i.id()));       // una escritura de celdas que ya validó contra el valor viejo espera a este cambio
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

    /** {@code id}: la fila del ítem o, para una tarea sin fila, la propia tarea (mover la crea). */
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

    /** Borra un ítem manual o cualitativo con sus celdas; el historial recuerda lo que tenía cada una. Las tareas no se borran aquí. */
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
     * Solo ítems {@code MANUAL} y {@code QUALITATIVE}: los de actividad están siempre publicados. Un bloque cerrado no cambia.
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

    // ---- plantilla

    /**
     * Function: applyTemplate
     *
     * Reemplaza las categorías del curso por las de la plantilla de la institución; solo si no hay ítems manuales, celdas ni bloques cerrados.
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
     * Un curso recién creado recibe la plantilla de la institución, si hay una (spec §7: «se aplica a los cursos nuevos»): su raíz pasa a
     * {@code PERCENT} con los nodos de la plantilla. Lo llama {@link GradebookCourseSetup} al publicarse {@code CourseCreated}, dentro de
     * la transacción que crea el curso. Sin plantilla no escribe nada: el curso queda con la estructura por defecto, que se crea al
     * tocarlo.
     */
    @Transactional
    void seedNewCourse(UUID courseId) {
        Template tpl = templates.current();
        if (tpl.nodes().isEmpty()) return;
        CourseView course = courses.require(courseId);
        UUID rootId = rootIdOf(course);
        if (!store.lockRoot(course.id(), rootId, cut(course.fullName()))) return;     // ya tenía libro: no se toca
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

    // ---- reglas compartidas

    /**
     * Function: release
     *
     * Un hijo con porcentaje que sale de un padre {@code PERCENT} (porque se mueve a otro padre o se borra) dejaría a los demás sumando
     * menos de 100.00: se rechaza (422 con la suma resultante) salvo que la petición traiga el reparto nuevo del padre de origen. Un
     * hijo con 0.00 sale libremente.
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
        // sin hijos, o solo con tareas con 0 % sin asignar (sin fila o fijadas al cerrar, como al pasar a PERCENT), el padre queda sin
        // nada que sumar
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
     * Tarea con 0 % «sin porcentaje»: sin fila, o con la fila que le dejó un cierre (o un movimiento) y aún sin porcentaje. Como en la
     * lectura (Ruling 20), no es un hijo con porcentaje: puede faltar en un reparto (se queda en 0 %) y un padre solo con ellas no suma.
     */
    private static boolean unweightedTask(Object child) {
        return child instanceof ActivityColumn || (child instanceof Itm i && i.isActivity() && (i.weight() == null || i.weight().signum() == 0));
    }

    private static void checkVersion(Cat c, Long version) {
        if (version != null && version != c.version()) throw new DomainException(ErrorCode.GRADEBOOK_CONFLICT);
    }

    /** Dos bloques hermanos no pueden tener fechas que se solapen (cada tarea cae en un solo bloque). Solo cuentan los que tienen ambas. */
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

    // ---- carga

    /** Permiso (403), periodo cerrado (409) y árbol cargado con la raíz creada y bloqueada. */
    Model begin(UUID courseId) {
        CourseView course = courses.require(courseId);
        if (!permissions.has(currentUser(), Capabilities.COURSE_UPDATE, course.nodeId())) throw new DomainException(ErrorCode.FORBIDDEN);
        course.requireWritable();
        return load(course, true);
    }

    /**
     * Como {@link #begin} sin mirar permisos (quien llama ya lo hizo: el cierre por periodo pide otra capacidad): curso editable (409),
     * raíz creada (la de por defecto, la primera vez) y bloqueada {@code FOR UPDATE}, y el libro con las tareas vistas a la hora
     * {@code now}.
     */
    Model lockForWrite(CourseView course, Instant now) {
        course.requireWritable();
        return load(course, true, activities.columns(course.id(), now));
    }

    private Model reload(Model m) { return load(m.course, false); }

    /**
     * El libro de un curso para leer notas ({@link GradebookReader}), sin mirar permisos, con las tareas vistas a la hora {@code now}.
     * Con {@code materialize} se comporta como la lectura de la estructura (la primera vez crea la raíz por defecto); sin él nunca
     * escribe: si el curso aún no tiene libro, lo arma en memoria igual que lo crearía la primera lectura (sirve dentro de una
     * transacción de solo lectura).
     */
    Model readModel(CourseView course, Instant now, boolean materialize) {
        if (materialize) return load(course, false, activities.columns(course.id(), now));
        return readModels(List.of(course), now).get(course.id());
    }

    /**
     * Los libros de varios cursos para leer, sin escribir y con un número fijo de consultas (categorías, ítems, tareas y plantilla de
     * todos a la vez). Un curso sin libro se arma en memoria como lo crearía su primera lectura: la raíz por defecto («Suma de puntos»
     * sobre todas sus tareas, spec §5), nunca la plantilla, que solo llega sola a los cursos nuevos (Ruling 8 revisado). Así guardar una
     * plantilla no cambia la nota de ningún curso que ya existía.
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
     * Carga el libro del curso. Las escrituras bloquean la raíz antes de leer; una lectura solo la toca la primera vez (cuando no existe
     * todavía). La raíz que se crea así es la de por defecto («Suma de puntos», sin hijos): un curso que existía antes que la plantilla no
     * la recibe al abrirse (Ruling 8 revisado; para eso está «Aplicar la plantilla»).
     */
    private Model load(CourseView course, boolean forWrite) {
        return load(course, forWrite, null);
    }

    /** {@code columns}: las actividades ya leídas a una hora dada, o {@code null} para leerlas ahora. */
    private Model load(CourseView course, boolean forWrite, List<ActivityColumn> columns) {
        if (forWrite || !store.rootExists(course.id())) store.lockRoot(course.id(), rootIdOf(course), cut(course.fullName()));
        List<Cat> cats = new ArrayList<>(store.categories(course.id()));
        Cat root = cats.stream().filter(Cat::isRoot).findFirst().orElseThrow();
        return new Model(course, root, cats, store.items(course.id()), columns != null ? columns : activities.columns(course.id(), Instant.now()),
                templates.current().editable(), zone);
    }

    // ---- vista del árbol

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

    /** El libro cargado: categorías, ítems y tareas del curso, con las consultas de forma que usan las reglas (y la lectura de notas). */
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

        /** El bloque de la raíz cuyas fechas (ambas puestas, extremos incluidos) contienen la entrega de la tarea; si no, la raíz. */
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

        /** Los que reparten el 100 % de un padre: categorías, ítems con nota (no cualitativos) y tareas sin fila. */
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

        /** Niveles de categorías por debajo de {@code c} (0 si no tiene). */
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

        /** Las categorías cerradas entre {@code c} (incluida) y la raíz: las que pueden tener la foto que manda sobre ella. */
        Set<UUID> closedOnPath(Cat c) {
            Set<UUID> out = new LinkedHashSet<>();
            for (Cat k = c; k != null; k = k.parentId() == null ? null : byId.get(k.parentId())) if (k.isClosed()) out.add(k.id());
            return out;
        }

        /** ¿Está cerrado algún ancestro de {@code c} (sin contar a {@code c})? */
        boolean closedAbove(Cat c) {
            for (Cat k = c.parentId() == null ? null : byId.get(c.parentId()); k != null; k = k.parentId() == null ? null : byId.get(k.parentId())) {
                if (k.isClosed()) return true;
            }
            return false;
        }

        /** Rama de una plantilla fija: renombrar, cambiar método, pesos, mover o borrar sus categorías está vetado. */
        boolean locked(Cat c) { return !templateEditable && c.templateBlockId() != null; }

        /** Añadir una categoría bajo {@code parent} cambia la estructura de la plantilla fija. */
        boolean lockedForAdd(Cat parent) {
            if (templateEditable) return false;
            return parent.templateBlockId() != null || (parent.isRoot() && childCategories(parent).stream().anyMatch(k -> k.templateBlockId() != null));
        }
    }
}
