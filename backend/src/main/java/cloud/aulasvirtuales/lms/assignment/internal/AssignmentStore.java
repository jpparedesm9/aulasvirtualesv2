package cloud.aulasvirtuales.lms.assignment.internal;

import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Configuración de las tareas (assignment_activity, 1:1 con su ítem {@code ASSIGNMENT}; RLS forzada). Como el resto de stores,
 * cada método corre en la transacción en curso (la que lleva app.tenant_id a la conexión).
 */
@Component
class AssignmentStore {

    /** La tarea con el curso de su ítem. */
    record Config(UUID itemId, UUID courseId, String instructions, boolean acceptFiles, boolean acceptText, boolean acceptLink,
                  int maxFiles, long maxFileBytes, Integer maxWords, Instant openAt, Instant dueAt, Instant cutoffAt,
                  BigDecimal maxPoints) { }

    private static final String SELECT = """
            SELECT a.item_id, i.course_id, a.instructions, a.accept_files, a.accept_text, a.accept_link, a.max_files,
                   a.max_file_bytes, a.max_words, a.open_at, a.due_at, a.cutoff_at, a.max_points
              FROM assignment_activity a JOIN course_item i ON i.id = a.item_id""";

    private final JdbcClient jdbc;

    AssignmentStore(JdbcTemplate template) { this.jdbc = JdbcClient.create(template); }

    @Transactional
    void insert(Config c) {
        jdbc.sql("""
                INSERT INTO assignment_activity (item_id, tenant_id, instructions, accept_files, accept_text, accept_link, max_files,
                                                 max_file_bytes, max_words, open_at, due_at, cutoff_at, max_points)
                VALUES (:item, :tenant, :instructions, :files, :text, :link, :maxFiles, :maxBytes, :maxWords, :open, :due, :cutoff,
                        :points)""")
                .param("item", c.itemId()).param("tenant", TenantContext.require()).param("instructions", c.instructions())
                .param("files", c.acceptFiles()).param("text", c.acceptText()).param("link", c.acceptLink())
                .param("maxFiles", c.maxFiles()).param("maxBytes", c.maxFileBytes()).param("maxWords", c.maxWords())
                .param("open", odt(c.openAt())).param("due", odt(c.dueAt())).param("cutoff", odt(c.cutoffAt()))
                .param("points", c.maxPoints()).update();
    }

    /** La tarea de un ítem ASSIGNMENT (de cualquier curso de la institución: quien llama compara el curso). */
    @Transactional(readOnly = true)
    Optional<Config> findByItem(UUID itemId) {
        return jdbc.sql(SELECT + " WHERE a.item_id = :item").param("item", itemId).query(AssignmentStore::map).optional();
    }

    /** Como {@link #findByItem} y bloquea la fila de la tarea hasta el final de la transacción (ediciones concurrentes). */
    @Transactional
    Optional<Config> findByItemForUpdate(UUID itemId) {
        return jdbc.sql(SELECT + " WHERE a.item_id = :item FOR UPDATE OF a").param("item", itemId).query(AssignmentStore::map).optional();
    }

    /**
     * {@code FOR KEY SHARE} sobre el ítem del material hasta el fin de la transacción. Va ANTES de leer/bloquear la tarea: el
     * borrado del ítem bloquea {@code course_item} y después la fila de la tarea (cascada), y el progreso (FK a {@code course_item})
     * toma este mismo bloqueo; con el orden ítem → tarea una entrega y un borrado simultáneos no se interbloquean. Devuelve si el
     * ítem existe. Una edición ({@code NO KEY UPDATE}) no choca con este bloqueo.
     */
    @Transactional
    boolean lockItemKeyShare(UUID itemId) {
        return !jdbc.sql("SELECT 1 FROM course_item WHERE id = :item FOR KEY SHARE").param("item", itemId).query(Integer.class).list().isEmpty();
    }

    /**
     * Bloqueo exclusivo ({@code FOR UPDATE}) del ítem antes de borrarlo: espera a las entregas en curso (que sostienen
     * {@code FOR KEY SHARE}) y evita que una entrega nueva añada archivos entre la lectura de los assets y el borrado.
     */
    @Transactional
    void lockItemForDelete(UUID itemId) {
        jdbc.sql("SELECT 1 FROM course_item WHERE id = :item FOR UPDATE").param("item", itemId).query(Integer.class).list();
    }

    /** Como {@link #findByItem} con bloqueo compartido: frena una edición simultánea de la tarea sin serializar las entregas. */
    @Transactional
    Optional<Config> findByItemForShare(UUID itemId) {
        return jdbc.sql(SELECT + " WHERE a.item_id = :item FOR SHARE OF a").param("item", itemId).query(AssignmentStore::map).optional();
    }

    /**
     * Reemplaza la configuración. Si el plazo ({@code due_at}) CAMBIA, el recordatorio vuelve a armarse ({@code reminder_sent_at}
     * a NULL); con el mismo plazo la marca se conserva (el diálogo reenvía siempre las fechas). La comparación la hace Postgres,
     * así que un instante con nanosegundos de más (Postgres guarda microsegundos) no cuenta como cambio.
     */
    @Transactional
    void update(Config c) {
        jdbc.sql("""
                UPDATE assignment_activity SET instructions = :instructions, accept_files = :files, accept_text = :text,
                       accept_link = :link, max_files = :maxFiles, max_file_bytes = :maxBytes, max_words = :maxWords,
                       reminder_sent_at = CASE WHEN due_at IS DISTINCT FROM CAST(:due AS timestamptz) THEN NULL ELSE reminder_sent_at END,
                       open_at = :open, due_at = :due, cutoff_at = :cutoff, max_points = :points, updated_at = now()
                 WHERE item_id = :item""")
                .param("instructions", c.instructions()).param("files", c.acceptFiles()).param("text", c.acceptText())
                .param("link", c.acceptLink()).param("maxFiles", c.maxFiles()).param("maxBytes", c.maxFileBytes())
                .param("maxWords", c.maxWords()).param("open", odt(c.openAt())).param("due", odt(c.dueAt()))
                .param("cutoff", odt(c.cutoffAt())).param("points", c.maxPoints()).param("item", c.itemId()).update();
    }

    /** La mayor calificación ya guardada en la tarea, o {@code null} si no hay ninguna (para no bajar el máximo por debajo). */
    @Transactional(readOnly = true)
    BigDecimal maxGrade(UUID itemId) {
        return jdbc.sql("SELECT max(points) FROM assignment_submission WHERE item_id = :item").param("item", itemId)
                .query(BigDecimal.class).optional().orElse(null);
    }

    /** Tareas del curso con plazo en {@code [from, to)}, por plazo (calendario). */
    @Transactional(readOnly = true)
    List<Config> dueBetween(UUID courseId, Instant from, Instant to) {
        return jdbc.sql(SELECT + " WHERE i.course_id = :course AND a.due_at >= :from AND a.due_at < :to ORDER BY a.due_at")
                .param("course", courseId).param("from", odt(from)).param("to", odt(to)).query(AssignmentStore::map).list();
    }

    /** Tareas con plazo dentro de {@code lead} y sin recordatorio enviado. */
    @Transactional(readOnly = true)
    List<Config> reminderCandidates(Instant now, Duration lead) {
        return jdbc.sql(SELECT
                + " WHERE a.reminder_sent_at IS NULL AND a.due_at IS NOT NULL AND a.due_at > :now AND a.due_at <= :limit")
                .param("now", odt(now)).param("limit", odt(now.plus(lead))).query(AssignmentStore::map).list();
    }

    /** Marca el recordatorio como enviado; solo el que lo consigue (una fila) debe avisar. */
    @Transactional
    boolean claimReminder(UUID itemId, Instant now, Duration lead) {
        return jdbc.sql("""
                UPDATE assignment_activity SET reminder_sent_at = :now
                 WHERE item_id = :item AND reminder_sent_at IS NULL AND due_at IS NOT NULL AND due_at > :now AND due_at <= :limit""")
                .param("now", odt(now)).param("limit", odt(now.plus(lead))).param("item", itemId).update() == 1;
    }

    private static Config map(ResultSet rs, int n) throws SQLException {
        return new Config(rs.getObject("item_id", UUID.class), rs.getObject("course_id", UUID.class), rs.getString("instructions"),
                rs.getBoolean("accept_files"), rs.getBoolean("accept_text"), rs.getBoolean("accept_link"), rs.getInt("max_files"),
                rs.getLong("max_file_bytes"), rs.getObject("max_words", Integer.class), instant(rs, "open_at"), instant(rs, "due_at"),
                instant(rs, "cutoff_at"), rs.getBigDecimal("max_points"));
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime v = rs.getObject(column, OffsetDateTime.class);
        return v == null ? null : v.toInstant();
    }

    private static OffsetDateTime odt(Instant instant) { return instant == null ? null : instant.atOffset(ZoneOffset.UTC); }
}
