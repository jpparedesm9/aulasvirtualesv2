package cloud.aulasvirtuales.lms.gradebook.internal;

import cloud.aulasvirtuales.lms.gradebook.internal.CourseBook.BookCell;
import cloud.aulasvirtuales.lms.gradebook.internal.CourseBook.Res;
import cloud.aulasvirtuales.lms.gradebook.internal.CourseBook.SnapCell;
import cloud.aulasvirtuales.lms.gradebook.internal.CourseBook.SnapTotal;
import cloud.aulasvirtuales.lms.gradebook.internal.CourseBook.Snapshot;
import java.math.BigDecimal;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Lecturas en lote de la cuadrícula: las celdas guardadas en el libro ({@code gradebook_cell}) y las fotos de cierre
 * ({@code gradebook_snapshot}) de un grupo de personas, una consulta cada una.
 *
 * <p>Formato de una foto (lo escribe el cierre, {@link ClosingService}), por bloque cerrado (o la raíz, al cerrar el curso) y persona:
 * <pre>
 * cells:  { "&lt;ref&gt;": { "state": "GRADED|MISSED|EXEMPT|PENDING", "points": "8.50", "max": "10.00", "label": null, "exemptReason": null,
 *                       "forStudents": true } }
 * totals: { "&lt;categoryId&gt;": { "official": { "ratio": "0.85", "definitive": true, "pending": 0, "effectiveWeight": "50.00" },
 *                              "preview": { … } } }
 * </pre>
 * {@code ref} es el id de la tarea (ítem del curso) para las de actividad y el id de la fila para las manuales y cualitativas; {@code
 * forStudents}: la columna era visible para los estudiantes al cerrar (publicada o tarea visible; Ruling 29: «Mis notas» lista dentro del
 * bloque cerrado las columnas visibles al cerrar), ausente en fotos antiguas = se mira la visibilidad actual. {@code totals} trae el bloque
 * cerrado y cada categoría bajo él; {@code ratio} nulo = sin nota; {@code effectiveWeight}: lo que valía en su padre al cerrar (porcentaje,
 * opcional). Una columna que llegó a un bloque interior ya cerrado después de su cierre no está en la foto de ese bloque y tampoco se
 * escribe en la del curso (no cuenta en ninguna). Los números pueden ir como texto o como número. Si hay varias fotos de un bloque para una
 * persona manda la más reciente.
 */
@Component
class GradebookReadStore {

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(GradebookReadStore.class);

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    GradebookReadStore(JdbcTemplate jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    /**
     * {@code userId → ref → celda} del libro (manuales, cualitativas y exoneraciones de tareas) de estas personas en el curso. Trae también
     * las celdas vaciadas (sin puntos, etiqueta ni exoneración): {@link CourseBook} las trata como pendientes, igual que una que no existe,
     * pero su versión tiene que llegar a la cuadrícula para la siguiente escritura.
     */
    Map<UUID, Map<UUID, BookCell>> cells(UUID courseId, Collection<UUID> userIds) {
        Map<UUID, Map<UUID, BookCell>> out = new HashMap<>();
        if (userIds.isEmpty()) return out;
        jdbc.query("""
                SELECT coalesce(item_id, activity_item_id), user_id, points, label, exempt, exempt_reason, version
                  FROM gradebook_cell WHERE course_id = ? AND user_id = ANY (CAST(? AS uuid[]))""", rs -> {
            out.computeIfAbsent(rs.getObject(2, UUID.class), k -> new HashMap<>()).put(rs.getObject(1, UUID.class),
                    new BookCell(rs.getBigDecimal(3), rs.getString(4), rs.getBoolean(5), rs.getString(6), rs.getLong(7)));
        }, courseId, pg(userIds));
        return out;
    }

    /** {@code courseId → ref → celda} del libro de UNA persona en varios cursos. */
    Map<UUID, Map<UUID, BookCell>> cellsOfUser(UUID userId, Collection<UUID> courseIds) {
        Map<UUID, Map<UUID, BookCell>> out = new HashMap<>();
        if (courseIds.isEmpty()) return out;
        jdbc.query("""
                SELECT coalesce(item_id, activity_item_id), course_id, points, label, exempt, exempt_reason, version
                  FROM gradebook_cell WHERE user_id = ? AND course_id = ANY (CAST(? AS uuid[]))""", rs -> {
            out.computeIfAbsent(rs.getObject(2, UUID.class), k -> new HashMap<>()).put(rs.getObject(1, UUID.class),
                    new BookCell(rs.getBigDecimal(3), rs.getString(4), rs.getBoolean(5), rs.getString(6), rs.getLong(7)));
        }, userId, pg(courseIds));
        return out;
    }

    /** {@code userId → categoryId → foto} de las categorías cerradas pedidas (la más reciente de cada una). */
    Map<UUID, Map<UUID, Snapshot>> snapshots(Collection<UUID> categoryIds, Collection<UUID> userIds) {
        Map<UUID, Map<UUID, Snapshot>> out = new HashMap<>();
        if (categoryIds.isEmpty() || userIds.isEmpty()) return out;
        jdbc.query("""
                SELECT DISTINCT ON (category_id, user_id) category_id, user_id, cells::text, totals::text
                  FROM gradebook_snapshot
                 WHERE category_id = ANY (CAST(? AS uuid[])) AND user_id = ANY (CAST(? AS uuid[]))
                 ORDER BY category_id, user_id, taken_at DESC, id""", rs -> {
            UUID category = rs.getObject(1, UUID.class);
            Snapshot s = parse(category, rs.getString(3), rs.getString(4));
            if (s != null) out.computeIfAbsent(rs.getObject(2, UUID.class), k -> new HashMap<>()).put(category, s);
        }, pg(categoryIds), pg(userIds));
        return out;
    }

    /** Tareas en las que la persona está exonerada en el libro del curso. */
    Set<UUID> exemptActivities(UUID courseId, UUID userId) {
        return exemptActivities(courseId, List.of(userId)).getOrDefault(userId, new HashSet<>());
    }

    /** {@code userId → tareas} en las que cada una de estas personas está exonerada en el libro del curso (solo quienes tienen alguna). */
    Map<UUID, Set<UUID>> exemptActivities(UUID courseId, Collection<UUID> userIds) {
        Map<UUID, Set<UUID>> out = new HashMap<>();
        if (userIds.isEmpty()) return out;
        jdbc.query("""
                SELECT user_id, activity_item_id FROM gradebook_cell
                 WHERE course_id = ? AND user_id = ANY (CAST(? AS uuid[])) AND activity_item_id IS NOT NULL AND exempt""",
                rs -> { out.computeIfAbsent(rs.getObject(1, UUID.class), k -> new HashSet<>()).add(rs.getObject(2, UUID.class)); },
                courseId, pg(userIds));
        return out;
    }

    /**
     * {@code userId → refs} de las celdas {@code MISSED} en la foto (la más reciente) de la raíz del curso, solo si la raíz está cerrada;
     * sin las de ítems manuales y cualitativos (su ref es una fila de {@code gradebook_item}). Quien no tiene ninguna no aparece.
     */
    Map<UUID, Set<UUID>> missedInClosedRoot(UUID courseId, Collection<UUID> userIds) {
        Map<UUID, Set<UUID>> out = new HashMap<>();
        if (userIds.isEmpty()) return out;
        jdbc.query("""
                SELECT s.user_id, c.key
                  FROM (SELECT DISTINCT ON (s.user_id) s.user_id, s.cells
                          FROM gradebook_snapshot s JOIN gradebook_category g ON g.id = s.category_id
                         WHERE g.course_id = ? AND g.kind = 'ROOT' AND g.status = 'CLOSED' AND s.user_id = ANY (CAST(? AS uuid[]))
                         ORDER BY s.user_id, s.taken_at DESC, s.id) s
                 CROSS JOIN LATERAL jsonb_each(s.cells) c
                 WHERE c.value ->> 'state' = 'MISSED'
                   AND NOT EXISTS (SELECT 1 FROM gradebook_item i WHERE i.id = CASE WHEN c.key ~* '^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$' THEN c.key::uuid END)""", rs -> {
            out.computeIfAbsent(rs.getObject(1, UUID.class), k -> new HashSet<>()).add(UUID.fromString(rs.getString(2)));
        }, courseId, pg(userIds));
        return out;
    }

    private Snapshot parse(UUID category, String cellsJson, String totalsJson) {
        try {
            Map<UUID, SnapCell> cells = new LinkedHashMap<>();
            for (Map.Entry<String, JsonNode> e : json.readTree(cellsJson).properties()) {
                JsonNode c = e.getValue();
                JsonNode visible = c.get("forStudents");
                cells.put(UUID.fromString(e.getKey()), new SnapCell(text(c.get("state")), dec(c.get("points")), dec(c.get("max")), text(c.get("label")),
                        text(c.get("exemptReason")), visible == null || visible.isNull() ? null : visible.asBoolean()));
            }
            Map<UUID, SnapTotal> totals = new LinkedHashMap<>();
            for (Map.Entry<String, JsonNode> e : json.readTree(totalsJson).properties()) {
                totals.put(UUID.fromString(e.getKey()), new SnapTotal(res(e.getValue().get("official")), res(e.getValue().get("preview"))));
            }
            return new Snapshot(cells, totals);
        } catch (JacksonException | IllegalArgumentException e) {
            // una foto ilegible no tumba la lectura: esa persona se calcula en vivo y queda en el registro
            log.warn("foto de cierre ilegible (categoría {}): {}", category, e.getMessage());
            return null;
        }
    }

    private static Res res(JsonNode n) {
        if (n == null || n.isNull() || n.isMissingNode()) return null;
        JsonNode d = n.get("definitive");
        JsonNode p = n.get("pending");
        return new Res(dec(n.get("ratio")), d == null || d.isNull() || d.asBoolean(), p == null || p.isNull() ? 0 : p.asInt(), dec(n.get("effectiveWeight")));
    }

    private static BigDecimal dec(JsonNode n) {
        if (n == null || n.isNull() || n.isMissingNode()) return null;
        return n.isNumber() ? n.decimalValue() : new BigDecimal(n.asString());
    }

    private static String text(JsonNode n) {
        return n == null || n.isNull() || n.isMissingNode() ? null : n.asString();
    }

    private static String pg(Collection<UUID> ids) { return ids.stream().map(UUID::toString).collect(Collectors.joining(",", "{", "}")); }
}
