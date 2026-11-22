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
 * El libro de un curso dispuesto para calcular (spec frente E §5, §6): el árbol de la estructura con sus columnas (tareas con fila o
 * colocadas por fecha, ítems manuales y cualitativos) y, por persona, las celdas que se muestran y los totales en las dos vistas:
 * {@code OFFICIAL} (solo lo que ve el estudiante: ítems publicados y actividades visibles con notas visibles; una actividad visible con
 * notas aún ocultas no cuenta pero deja la nota sin ser definitiva) y {@code PREVIEW} (todo). En un bloque cerrado con
 * foto de la persona manda la foto: sus celdas y totales salen de ella y el bloque entra en su padre con el total congelado. Sin E/S.
 */
final class CourseBook {

    private static final BigDecimal HUNDRED = new BigDecimal("100.00");
    private static final BigDecimal ZERO = new BigDecimal("0.00");

    enum View { OFFICIAL, PREVIEW }

    /** Celda guardada en el libro (manual, cualitativa o exoneración de una tarea). */
    record BookCell(BigDecimal points, String label, boolean exempt, String exemptReason, long version) { }

    /** Celda de una foto de cierre. {@code forStudents}: la columna era visible para los estudiantes al cerrar (nulo en fotos sin el dato). */
    record SnapCell(String state, BigDecimal points, BigDecimal max, String label, String exemptReason, Boolean forStudents) { }

    record SnapTotal(Res official, Res preview) { }

    /** Foto de un bloque cerrado para una persona: celdas por {@code ref} y totales por categoría. */
    record Snapshot(Map<UUID, SnapCell> cells, Map<UUID, SnapTotal> totals) { }

    /** Resultado de un nodo (precisión completa; {@code effectiveWeight} nulo dentro de una foto, donde no se recalcula). */
    record Res(BigDecimal ratio, boolean definitive, int pending, BigDecimal effectiveWeight) { }

    /**
     * Una columna. {@code ref}: id de la tarea o de la fila del ítem; {@code weight}: porcentaje bajo un padre {@code PERCENT} (nulo si
     * no o si es cualitativo); {@code forStudents}: entra en la vista oficial (manual/cualitativo publicado, o actividad visible con sus
     * notas visibles: {@code live && marksVisible}); {@code addedAfterClose}: tarea sin fila colocada por su fecha en un bloque cerrado (o
     * bajo uno): al cerrar se fijan todas las tareas del bloque, así que llegó después del cierre; no está en la foto ni cuenta hasta reabrir
     * y volver a cerrar (Ruling 24). {@code kind}: el tipo de la actividad (nulo en ítems del libro); {@code marksVisible}: los estudiantes ya
     * pueden ver sus notas (siempre en ítems del libro y tareas).
     */
    record Column(UUID ref, UUID rowId, UUID activityItemId, String source, String name, UUID categoryId, BigDecimal maxPoints,
                  List<String> labels, BigDecimal weight, boolean published, Boolean live, boolean virtual, boolean forStudents,
                  boolean addedAfterClose, ItemKind kind, boolean marksVisible) {
        boolean isActivity() { return "ACTIVITY".equals(source); }
        boolean counts() { return !"QUALITATIVE".equals(source); }
        /** Tarea con 0 % bajo un padre {@code PERCENT} (sin fila, o fijada al cerrar): «sin porcentaje», no un hijo con porcentaje. */
        boolean unweightedTask() { return isActivity() && weight != null && weight.signum() == 0; }
    }

    /** Un padre {@code PERCENT} cuyos porcentajes no suman 100.00 (p. ej. tras borrarse una tarea con porcentaje). */
    record Warning(UUID categoryId, String reason, BigDecimal sum) { }

    /**
     * Lo que se muestra de una celda. {@code state}: PENDING, SUBMITTED (entregada sin calificar), GRADED, MISSED o EXEMPT; {@code
     * closed}: está en un bloque cerrado con foto (los valores son los de la foto); {@code changedAfterClose}: la nota viva ya no es la de
     * la foto; {@code version}: la de la fila del libro, si existe; {@code forStudentsAtClose}: la columna era visible para los estudiantes al
     * cerrar (de la foto; nulo si la celda no viene de una foto o la foto no lo dice); {@code outsidePhoto}: la celda está en un bloque
     * cerrado con foto de la persona pero la columna no está en ella (llegó después del cierre: no cuenta y muestra el valor vivo).
     */
    record CellOut(String state, BigDecimal points, String label, String exemptReason, String feedback, boolean closed, BigDecimal maxAtClose,
                   boolean changedAfterClose, Long version, Boolean forStudentsAtClose, boolean outsidePhoto) {
        CellOut(String state, BigDecimal points, String label, String exemptReason, String feedback, boolean closed, BigDecimal maxAtClose,
                boolean changedAfterClose, Long version) {
            this(state, points, label, exemptReason, feedback, closed, maxAtClose, changedAfterClose, version, null, false);
        }
    }

    /** Totales de una vista: raíz, cada categoría y cada ítem que entra, y las entregas sin calificar que pesan en la nota. */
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

    /** Recorre en orden (subcategorías y luego columnas propias) y anota los padres {@code PERCENT} que no suman 100. */
    private void lay(Model m, Cat c) {
        categories.add(c);
        List<Cat> kids = m.childCategories(c);
        children.put(c.id(), kids);
        for (Cat k : kids) lay(m, k);
        List<Column> own = new ArrayList<>();
        for (Itm i : m.itemsOf(c)) {
            ActivityColumn col = i.isActivity() ? m.columns.get(i.activityItemId()) : null;
            if (i.isActivity() && col == null) continue;      // la tarea ya no existe: su fila no tiene columna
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
        // Ruling 20/25: las tareas con 0 % (sin fila, o fijadas al cerrar un bloque) no cuentan como hijos con porcentaje; un padre solo con
        // ellas no suma (así un bloque de solo tareas se puede reabrir y volver a cerrar). Ruling 28: si alguna tiene fila (fijada o movida),
        // se avisa sin bloquear («unweighted»: queda sin nota; puede que perdiera su tarea con porcentaje); solo tareas sin fila, silencio.
        if (c.isPercent()) {
            if (!kids.isEmpty() || own.stream().anyMatch(col -> col.counts() && !col.unweightedTask())) {
                BigDecimal sum = weightsSum(c);
                if (sum.compareTo(HUNDRED) != 0) warnings.add(new Warning(c.id(), "weights_must_sum_100", sum));
            } else if (own.stream().anyMatch(col -> col.unweightedTask() && !col.virtual())) {
                warnings.add(new Warning(c.id(), "unweighted", weightsSum(c)));
            }
        }
    }

    /** Una actividad entra en la vista oficial si los estudiantes la ven y ya pueden ver sus notas. */
    private static boolean forStudents(ActivityColumn col) { return col.live() && col.marksVisible(); }

    /**
     * Actividad que los estudiantes ven pero cuyas notas aún no (un cuestionario con «nota después del cierre», antes del cierre general):
     * fuera de la nota oficial, pero la deja sin ser definitiva, como una celda pendiente de cada persona salvo la exonerada (Ruling de
     * la Tarea 2 de E2: el certificado no aprueba con una nota que cambiará al mostrarse). Las tareas nunca: sus notas siempre son visibles.
     */
    private static boolean marksHidden(Column col) { return col.isActivity() && Boolean.TRUE.equals(col.live()) && !col.marksVisible(); }

    /** Suma de los porcentajes de los hijos de un padre {@code PERCENT} (categorías e ítems que cuentan), a 2 decimales; nula si no lo es. */
    BigDecimal weightsSum(Cat c) {
        if (!c.isPercent()) return null;
        BigDecimal sum = BigDecimal.ZERO;
        for (Cat k : children(c)) sum = sum.add(k.weight() == null ? BigDecimal.ZERO : k.weight());
        for (Column col : columnsOf(c)) if (col.weight() != null) sum = sum.add(col.weight());
        return sum.setScale(2);
    }

    // ---- forma

    Cat root() { return root; }

    /** Categorías en orden de recorrido, la raíz primero. */
    List<Cat> categories() { return categories; }

    List<Cat> children(Cat c) { return children.getOrDefault(c.id(), List.of()); }

    /** Columnas en orden de recorrido. */
    List<Column> columns() { return columns; }

    List<Column> columnsOf(Cat c) { return columnsOf.getOrDefault(c.id(), List.of()); }

    List<Warning> warnings() { return warnings; }

    boolean hasActivities() { return columns.stream().anyMatch(Column::isActivity); }

    Set<UUID> closedCategoryIds() { return categories.stream().filter(Cat::isClosed).map(Cat::id).collect(Collectors.toSet()); }

    /** ¿Está cerrada {@code c} o alguna de sus antecesoras? */
    boolean inClosed(Cat c) {
        for (Cat k = c; k != null; k = k.parentId() == null ? null : byId.get(k.parentId())) {
            if (k.isClosed()) return true;
        }
        return false;
    }

    /**
     * ¿Pesa la columna en el total de {@code top}? La misma regla que el cálculo: cuenta (no es cualitativa), tiene máximo > 0, y ni ella
     * ni ninguna categoría entre ella y {@code top} tiene 0 % bajo un padre {@code PERCENT} (Ruling 3).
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

    // ---- cálculo por persona

    /**
     * Function: compute
     *
     * Calcula el libro de una persona sin categorías excluidas.
     *
     * Parameters:
     *
     *    activity  - Celdas de las tareas de la persona por id de tarea.
     *    book      - Celdas del libro de la persona por {@code ref}.
     *    snapshots - Fotos de la persona por categoría cerrada.
     */
    Person compute(Map<UUID, ActivityCell> activity, Map<UUID, BookCell> book, Map<UUID, Snapshot> snapshots) {
        return compute(activity, book, snapshots, Set.of());
    }

    /**
     * Como {@link #compute(Map, Map, Map)}, como quedaría al cerrar las categorías {@code closing}: en ellas cada celda viva pendiente de un
     * ítem que cuenta (tarea sin entrega, también sin fecha, o manual vacía) vale 0 ({@code MISSED}). Solo cambia el cálculo: nada se
     * escribe en la tarea. Las celdas que ya vienen de una foto, las exoneradas y las cualitativas no cambian.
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

    /** La categoría cerrada más alta, entre la de la columna y sus antecesoras, que tiene foto de la persona; su foto, o nulo. */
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

    /** La celda según la foto, marcada si la nota viva cambió después del cierre (otra nota, otro máximo, exonerada o devuelta). */
    private static CellOut frozen(Column col, SnapCell s, CellOut live) {
        if (s == null) {                // la columna llegó al bloque después del cierre: no está en la foto ni cuenta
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
            if (view == View.OFFICIAL && !col.forStudents()) continue;  // una columna de notas ocultas solo está para «pendiente»
            Result.NodeResult n = r.of(col.ref().toString());
            if (n != null) items.put(col.ref(), res(n));          // las de una foto no están en el árbol
        }
        return new Computed(cats.get(root.id()), cats, items, ungraded[0]);
    }

    /**
     * Nodo de cálculo de {@code c}. Un hijo cerrado con foto entra como un ítem con su total congelado (o sin nota); {@code matters}:
     * su nota pesa en el total del curso (ningún porcentaje 0 en el camino), para contar las entregas sin calificar que importan.
     */
    private Node build(Cat c, BigDecimal weight, View view, Map<UUID, CellOut> cells, Map<UUID, Snapshot> snapshots, Map<UUID, Res> cats,
                       List<UUID> frozenTops, boolean matters, int[] ungraded) {
        boolean percent = c.isPercent();
        List<Node> kids = new ArrayList<>();
        for (Cat k : children(c)) {
            if (!percent) continue;         // la estructura no deja categorías bajo una suma; si las hubiera, no se calculan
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
                // exonerada, la nota oculta ya no llegará: no deja la nota sin ser definitiva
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

    /** Copia los totales de la foto para {@code k} y sus subcategorías; devuelve el de {@code k} (sin nota si la foto no lo trae). */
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
