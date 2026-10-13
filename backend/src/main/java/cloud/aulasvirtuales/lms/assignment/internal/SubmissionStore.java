package cloud.aulasvirtuales.lms.assignment.internal;

import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Entregas (assignment_submission) y sus archivos (assignment_submission_file); RLS forzada. Cada método corre en la transacción
 * en curso. {@code asset_id} de los archivos es {@code ON DELETE RESTRICT}: quien quita filas de archivos borra después los
 * assets que quedaron sin referencia, nunca antes.
 */
@Component
class SubmissionStore {

    record Row(UUID id, UUID itemId, UUID userId, String text, String linkUrl, Instant submittedAt, Instant updatedAt, boolean late,
               BigDecimal points, String feedback, Instant gradedAt) { }

    /** Lo mínimo de una entrega para el listado del docente (sin texto ni archivos). */
    record Summary(UUID userId, Instant submittedAt, boolean late, BigDecimal points, Instant gradedAt) { }

    private static final String SELECT = """
            SELECT id, item_id, user_id, body_text, link_url, submitted_at, updated_at, late, points, feedback, graded_at
              FROM assignment_submission""";

    private final JdbcTemplate template;
    private final JdbcClient jdbc;

    SubmissionStore(JdbcTemplate template) {
        this.template = template;
        this.jdbc = JdbcClient.create(template);
    }

    @Transactional(readOnly = true)
    Optional<Row> find(UUID itemId, UUID userId) {
        return jdbc.sql(SELECT + " WHERE item_id = :item AND user_id = :user").param("item", itemId).param("user", userId)
                .query(SubmissionStore::map).optional();
    }

    /** Como {@link #find} y bloquea la fila hasta el final de la transacción (entrega y calificación no se pisan). */
    @Transactional
    Optional<Row> findForUpdate(UUID itemId, UUID userId) {
        return jdbc.sql(SELECT + " WHERE item_id = :item AND user_id = :user FOR UPDATE").param("item", itemId).param("user", userId)
                .query(SubmissionStore::map).optional();
    }

    /** Bloqueo asesor de (tarea, estudiante) hasta el fin de la transacción: dos entregas simultáneas de la misma persona se serializan. */
    void lockSubmitter(UUID itemId, UUID userId) {
        template.query("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))", (ResultSetExtractor<Void>) rs -> null,
                "assignment-submit:" + itemId + ":" + userId);
    }

    /** Un bloqueo asesor por asset (en orden ascendente, sin interbloqueos): dos entregas no pueden quedarse con el mismo archivo. */
    void lockAssets(Collection<UUID> assetIds) {
        assetIds.stream().sorted().forEach(id -> template.query("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))",
                (ResultSetExtractor<Void>) rs -> null, "assignment-file:" + id));
    }

    /**
     * Crea la entrega o, si ya existía, actualiza texto, enlace, {@code updated_at} y {@code late} CONSERVANDO {@code submitted_at}.
     * Devuelve su id.
     */
    @Transactional
    UUID upsert(UUID itemId, UUID userId, String text, String linkUrl, Instant now, boolean late) {
        return jdbc.sql("""
                INSERT INTO assignment_submission (id, tenant_id, item_id, user_id, body_text, link_url, submitted_at, updated_at, late)
                VALUES (:id, :tenant, :item, :user, :text, :link, :now, :now, :late)
                ON CONFLICT (item_id, user_id) DO UPDATE
                   SET body_text = EXCLUDED.body_text, link_url = EXCLUDED.link_url, updated_at = EXCLUDED.updated_at,
                       late = EXCLUDED.late
                RETURNING id""")
                .param("id", UUID.randomUUID()).param("tenant", TenantContext.require()).param("item", itemId).param("user", userId)
                .param("text", text).param("link", linkUrl).param("now", odt(now)).param("late", late)
                .query(UUID.class).single();
    }

    /**
     * Deja como archivos de la entrega exactamente {@code assetIds} (en ese orden) y devuelve los assets que tenía y ya no tiene.
     * Las filas se quitan antes de que quien llama borre esos assets (FK {@code RESTRICT}).
     */
    @Transactional
    List<UUID> replaceFiles(UUID submissionId, List<UUID> assetIds) {
        List<UUID> before = fileIds(submissionId);
        jdbc.sql("DELETE FROM assignment_submission_file WHERE submission_id = :s").param("s", submissionId).update();
        UUID tenant = TenantContext.require();
        if (!assetIds.isEmpty()) {
            List<Object[]> rows = new ArrayList<>();
            for (int i = 0; i < assetIds.size(); i++) rows.add(new Object[] {submissionId, tenant, assetIds.get(i), i});
            template.batchUpdate("INSERT INTO assignment_submission_file (submission_id, tenant_id, asset_id, position) VALUES (?, ?, ?, ?)", rows);
        }
        Set<UUID> kept = Set.copyOf(assetIds);
        return before.stream().filter(id -> !kept.contains(id)).toList();
    }

    /**
     * Quita las filas de archivo de TODAS las entregas de la tarea y devuelve sus assets (para borrarlos después: FK
     * {@code RESTRICT}, y la cascada del ítem se llevaría las filas sin dejar rastro de los assets).
     */
    @Transactional
    List<UUID> deleteFilesOfItem(UUID itemId) {
        return jdbc.sql("""
                DELETE FROM assignment_submission_file
                 WHERE submission_id IN (SELECT id FROM assignment_submission WHERE item_id = :item)
                RETURNING asset_id""").param("item", itemId).query(UUID.class).list();
    }

    /** Estudiantes con entrega en la tarea (calificada o no). */
    @Transactional(readOnly = true)
    Set<UUID> submitterIds(UUID itemId) {
        return Set.copyOf(jdbc.sql("SELECT user_id FROM assignment_submission WHERE item_id = :item").param("item", itemId)
                .query(UUID.class).list());
    }

    /** Assets de la entrega en su orden. */
    @Transactional(readOnly = true)
    List<UUID> fileIds(UUID submissionId) {
        return jdbc.sql("SELECT asset_id FROM assignment_submission_file WHERE submission_id = :s ORDER BY position")
                .param("s", submissionId).query(UUID.class).list();
    }

    /** De los assets dados, los que ya son archivo de OTRA entrega (distinta de {@code exceptSubmission}, que puede ser nula). */
    @Transactional(readOnly = true)
    Set<UUID> attachedElsewhere(Collection<UUID> assetIds, UUID exceptSubmission) {
        if (assetIds.isEmpty()) return Set.of();
        return Set.copyOf(jdbc.sql("""
                SELECT DISTINCT asset_id FROM assignment_submission_file
                 WHERE asset_id IN (:ids) AND (CAST(:except AS uuid) IS NULL OR submission_id <> CAST(:except AS uuid))""")
                .param("ids", assetIds).param("except", exceptSubmission).query(UUID.class).list());
    }

    /** Entregas sin calificar de la tarea hechas por {@code students} (los matriculados; coincide con «Por calificar» del panel). */
    @Transactional(readOnly = true)
    int countPending(UUID itemId, Collection<UUID> students) {
        if (students.isEmpty()) return 0;
        return jdbc.sql("SELECT count(*) FROM assignment_submission WHERE item_id = :item AND graded_at IS NULL AND user_id = ANY(:users)")
                .param("item", itemId).param("users", students.toArray(UUID[]::new)).query(Integer.class).single();
    }

    /** Resumen de todas las entregas de la tarea (para el listado del docente). */
    @Transactional(readOnly = true)
    List<Summary> summaries(UUID itemId) {
        return jdbc.sql("SELECT user_id, submitted_at, late, points, graded_at FROM assignment_submission WHERE item_id = :item")
                .param("item", itemId).query((rs, n) -> new Summary(rs.getObject("user_id", UUID.class),
                        instant(rs, "submitted_at"), rs.getBoolean("late"), rs.getBigDecimal("points"), instant(rs, "graded_at")))
                .list();
    }

    /** Guarda la calificación de la entrega (las cuatro columnas a la vez: el CHECK exige nota y fecha juntas). */
    @Transactional
    void grade(UUID submissionId, BigDecimal points, String feedback, UUID graderId, Instant at) {
        jdbc.sql("UPDATE assignment_submission SET points = :points, feedback = :feedback, graded_by = :grader, graded_at = :at WHERE id = :id")
                .param("points", points).param("feedback", feedback).param("grader", graderId).param("at", odt(at))
                .param("id", submissionId).update();
    }

    /** Quita la calificación: nota, comentario, calificador y fecha a NULL. */
    @Transactional
    void clearGrade(UUID submissionId) {
        jdbc.sql("UPDATE assignment_submission SET points = NULL, feedback = NULL, graded_by = NULL, graded_at = NULL WHERE id = :id")
                .param("id", submissionId).update();
    }

    private static Row map(ResultSet rs, int n) throws SQLException {
        return new Row(rs.getObject("id", UUID.class), rs.getObject("item_id", UUID.class), rs.getObject("user_id", UUID.class),
                rs.getString("body_text"), rs.getString("link_url"), instant(rs, "submitted_at"), instant(rs, "updated_at"),
                rs.getBoolean("late"), rs.getBigDecimal("points"), rs.getString("feedback"), instant(rs, "graded_at"));
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime v = rs.getObject(column, OffsetDateTime.class);
        return v == null ? null : v.toInstant();
    }

    private static OffsetDateTime odt(Instant instant) { return instant == null ? null : instant.atOffset(ZoneOffset.UTC); }
}
