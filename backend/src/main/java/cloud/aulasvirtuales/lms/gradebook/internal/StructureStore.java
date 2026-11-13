package cloud.aulasvirtuales.lms.gradebook.internal;

import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/**
 * Acceso a {@code gradebook_category} y {@code gradebook_item} de un curso (RLS forzada: quien llama ya está en una transacción, que es
 * la que lleva app.tenant_id a la conexión).
 */
@Component
class StructureStore {

    record Cat(UUID id, UUID parentId, String kind, String name, String method, BigDecimal weight, int position, LocalDate startsOn,
               LocalDate endsOn, UUID templateBlockId, String status, long version) {
        boolean isRoot() { return "ROOT".equals(kind); }
        boolean isClosed() { return "CLOSED".equals(status); }
        boolean isPercent() { return "PERCENT".equals(method); }
    }

    record Itm(UUID id, UUID categoryId, String source, UUID activityItemId, String name, BigDecimal maxPoints, List<String> labels,
               BigDecimal weight, boolean published, int position) {
        boolean isActivity() { return "ACTIVITY".equals(source); }
        boolean isQualitative() { return "QUALITATIVE".equals(source); }
    }

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    StructureStore(JdbcTemplate jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    // ---- lectura

    List<Cat> categories(UUID courseId) {
        return jdbc.query("""
                SELECT id, parent_id, kind, name, method, weight, position, starts_on, ends_on, template_block_id, status, version
                  FROM gradebook_category WHERE course_id = ? ORDER BY position, name, id""", this::cat, courseId);
    }

    List<Itm> items(UUID courseId) {
        return jdbc.query("""
                SELECT id, category_id, source, activity_item_id, name, max_points, labels::text, weight, published, position
                  FROM gradebook_item WHERE course_id = ? ORDER BY position, name, id""", this::item, courseId);
    }

    /** ¿Alguna celda de estos ítems (por ítem o por actividad)? */
    boolean hasCells(Collection<UUID> itemIds, Collection<UUID> activityItemIds) {
        if (itemIds.isEmpty() && activityItemIds.isEmpty()) return false;
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM gradebook_cell WHERE item_id = ANY (CAST(? AS uuid[])) OR activity_item_id = ANY (CAST(? AS uuid[])))""", Boolean.class,
                pg(itemIds), pg(activityItemIds)));
    }

    boolean courseHasCells(UUID courseId) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM gradebook_cell WHERE course_id = ?)", Boolean.class, courseId));
    }

    boolean hasSnapshots(Collection<UUID> categoryIds) {
        if (categoryIds.isEmpty()) return false;
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM gradebook_snapshot WHERE category_id = ANY (CAST(? AS uuid[])))", Boolean.class,
                pg(categoryIds)));
    }

    /** Mayor nota guardada en un ítem manual, o {@code null} si ninguna celda tiene puntos. */
    BigDecimal maxPointsGiven(UUID itemId) {
        return jdbc.queryForObject("SELECT max(points) FROM gradebook_cell WHERE item_id = ?", BigDecimal.class, itemId);
    }

    List<String> labelsGiven(UUID itemId) {
        return jdbc.queryForList("SELECT DISTINCT label FROM gradebook_cell WHERE item_id = ? AND label IS NOT NULL", String.class, itemId);
    }

    // ---- escritura

    /** Crea la raíz del curso si no existe (la primera escritura) y la bloquea para serializar los cambios del árbol. */
    void lockRoot(UUID courseId, UUID rootId, String name) {
        jdbc.update("""
                INSERT INTO gradebook_category (id, tenant_id, course_id, parent_id, kind, name, method, position)
                VALUES (?, ?, ?, NULL, 'ROOT', ?, 'SUM', 0) ON CONFLICT DO NOTHING""", rootId, TenantContext.require(), courseId, name);
        jdbc.queryForObject("SELECT id FROM gradebook_category WHERE course_id = ? AND kind = 'ROOT' FOR UPDATE", UUID.class, courseId);
    }

    void insertCategory(UUID courseId, Cat c) {
        jdbc.update("""
                INSERT INTO gradebook_category (id, tenant_id, course_id, parent_id, kind, name, method, weight, position, starts_on, ends_on,
                                                template_block_id)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""", c.id(), TenantContext.require(), courseId, c.parentId(), c.kind(), c.name(),
                c.method(), c.weight(), c.position(), c.startsOn(), c.endsOn(), c.templateBlockId());
    }

    void updateCategory(UUID id, String name, String method, LocalDate startsOn, LocalDate endsOn) {
        jdbc.update("UPDATE gradebook_category SET name = ?, method = ?, starts_on = ?, ends_on = ?, version = version + 1 WHERE id = ?",
                name, method, startsOn, endsOn, id);
    }

    void placeCategory(UUID id, UUID parentId, BigDecimal weight, int position) {
        jdbc.update("UPDATE gradebook_category SET parent_id = ?, weight = ?, position = ?, version = version + 1 WHERE id = ?", parentId, weight, position, id);
    }

    void setCategoryPosition(UUID id, int position) {
        jdbc.update("UPDATE gradebook_category SET position = ? WHERE id = ? AND position <> ?", position, id, position);
    }

    void setCategoryWeight(UUID id, BigDecimal weight) {
        jdbc.update("UPDATE gradebook_category SET weight = ?, version = version + 1 WHERE id = ?", weight, id);
    }

    /** Borra las categorías y, en cascada, sus ítems (los de actividad vuelven a su colocación virtual). */
    void deleteCategories(Collection<UUID> ids) {
        jdbc.update("DELETE FROM gradebook_category WHERE id = ANY (CAST(? AS uuid[]))", pg(ids));
    }

    void deleteChildrenOfRoot(UUID rootId) {
        jdbc.update("DELETE FROM gradebook_category WHERE parent_id = ?", rootId);
        jdbc.update("DELETE FROM gradebook_item WHERE category_id = ?", rootId);
    }

    void setRootMethod(UUID rootId, String method) {
        jdbc.update("UPDATE gradebook_category SET method = ?, version = version + 1 WHERE id = ?", method, rootId);
    }

    void insertItem(UUID courseId, Itm i) {
        jdbc.update("""
                INSERT INTO gradebook_item (id, tenant_id, course_id, category_id, source, activity_item_id, name, max_points, labels, weight,
                                            published, position)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, CAST(? AS jsonb), ?, ?, ?)""", i.id(), TenantContext.require(), courseId, i.categoryId(), i.source(),
                i.activityItemId(), i.name(), i.maxPoints(), i.labels() == null ? null : json.writeValueAsString(i.labels()), i.weight(), i.published(),
                i.position());
    }

    void updateItem(UUID id, String name, BigDecimal maxPoints, List<String> labels) {
        jdbc.update("UPDATE gradebook_item SET name = ?, max_points = ?, labels = CAST(? AS jsonb) WHERE id = ?", name, maxPoints,
                labels == null ? null : json.writeValueAsString(labels), id);
    }

    void placeItem(UUID id, UUID categoryId, BigDecimal weight, int position) {
        jdbc.update("UPDATE gradebook_item SET category_id = ?, weight = ?, position = ? WHERE id = ?", categoryId, weight, position, id);
    }

    void setItemPosition(UUID id, int position) {
        jdbc.update("UPDATE gradebook_item SET position = ? WHERE id = ? AND position <> ?", position, id, position);
    }

    void setItemWeight(UUID id, BigDecimal weight) {
        jdbc.update("UPDATE gradebook_item SET weight = ? WHERE id = ?", weight, id);
    }

    void setPublished(UUID id, boolean published) {
        jdbc.update("UPDATE gradebook_item SET published = ? WHERE id = ?", published, id);
    }

    /** Limpieza al borrar una tarea: su fila, sus celdas y exoneraciones (la cascada de V55 ya las lleva; esto lo hace explícito). */
    void deleteActivity(UUID courseId, UUID activityItemId) {
        jdbc.update("DELETE FROM gradebook_cell WHERE course_id = ? AND activity_item_id = ?", courseId, activityItemId);
        jdbc.update("DELETE FROM gradebook_item WHERE course_id = ? AND activity_item_id = ?", courseId, activityItemId);
    }

    // ---- filas

    private Cat cat(ResultSet rs, int n) throws SQLException {
        return new Cat(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3), rs.getString(4), rs.getString(5), rs.getBigDecimal(6),
                rs.getInt(7), rs.getObject(8, LocalDate.class), rs.getObject(9, LocalDate.class), rs.getObject(10, UUID.class), rs.getString(11), rs.getLong(12));
    }

    private Itm item(ResultSet rs, int n) throws SQLException {
        String labels = rs.getString(7);
        return new Itm(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3), rs.getObject(4, UUID.class), rs.getString(5),
                rs.getBigDecimal(6), labels == null ? null : readLabels(labels), rs.getBigDecimal(8), rs.getBoolean(9), rs.getInt(10));
    }

    private List<String> readLabels(String raw) {
        try {
            return json.readValue(raw, new TypeReference<List<String>>() { });
        } catch (JacksonException e) {
            return List.of();
        }
    }

    /** Literal de arreglo de PostgreSQL ({@code {a,b}}) para {@code CAST(? AS uuid[])}. */
    private static String pg(Collection<UUID> ids) { return ids.stream().map(UUID::toString).collect(java.util.stream.Collectors.joining(",", "{", "}")); }
}
