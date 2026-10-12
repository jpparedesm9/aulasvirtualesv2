package cloud.aulasvirtuales.lms.forum.internal;

import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Espacios del foro (tabla forum_space, RLS forzada): el muro de cada curso ({@code WALL}, uno, creado al primer acceso) y los de
 * sus actividades ({@code ACTIVITY}, varios). Como el resto de stores, cada método corre en una transacción JPA (es la que lleva
 * app.tenant_id a la conexión), con el tenant de {@link TenantContext}.
 */
@Component
public class SpaceStore {

    /**
     * Fila de un espacio; {@link #view} es el ÚNICO sitio que decide si es escribible (spec §4 y §6). {@code closeAt}: fecha de
     * cierre de la actividad ({@code forum_activity.close_at}); nula en el muro y en actividades sin cierre.
     */
    record Row(UUID id, UUID courseId, SpaceView.Kind kind, Timestamp reopenedAt, Instant closeAt) {

        /**
         * Regla del curso: {@code courseEndAt == null || now < courseEndAt || reopened_at != null}. Un espacio {@code ACTIVITY}
         * además exige {@code closeAt == null || now < closeAt} (justo en {@code closeAt} ya es solo lectura). {@code reopened_at}
         * solo reabre el fin del curso: NO anula {@code closeAt}. El muro no se ve afectado. {@code due_at} nunca interviene.
         */
        SpaceView view(Instant courseEndAt, Instant now) {
            boolean reopened = reopenedAt != null;
            boolean courseWritable = courseEndAt == null || now.isBefore(courseEndAt) || reopened;
            boolean open = kind != SpaceView.Kind.ACTIVITY || closeAt == null || now.isBefore(closeAt);
            return new SpaceView(id, courseId, kind, courseWritable && open, reopened);
        }
    }

    private static final String SELECT = """
            SELECT s.id, s.course_id, s.kind, s.reopened_at, a.close_at
              FROM forum_space s LEFT JOIN forum_activity a ON a.space_id = s.id
            """;

    private final JdbcClient jdbc;
    private final TransactionTemplate requiresNew;

    public SpaceStore(JdbcTemplate template, PlatformTransactionManager txManager) {
        this.jdbc = JdbcClient.create(template);
        this.requiresNew = new TransactionTemplate(txManager);
        this.requiresNew.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /**
     * Devuelve el muro del curso, creándolo si no existe. La lectura va primero y sirve dentro de transacciones de solo lectura;
     * la creación ({@code INSERT … ON CONFLICT DO NOTHING} y relectura) va en su propia transacción (REQUIRES_NEW), así dos
     * accesos simultáneos acaban en la misma fila. No llamar desde una transacción que creó o bloquea la fila del curso.
     */
    @Transactional(readOnly = true)
    public SpaceView ensureWall(UUID courseId, Instant courseEndAt, Instant now) {
        Row row = findWall(courseId).orElseGet(() -> requiresNew.execute(s -> {
            jdbc.sql("""
                    INSERT INTO forum_space (id, tenant_id, course_id, kind) VALUES (:id, :tenant, :course, 'WALL')
                    ON CONFLICT (course_id) WHERE kind = 'WALL' DO NOTHING""")
                    .param("id", UUID.randomUUID()).param("tenant", TenantContext.require()).param("course", courseId).update();
            return findWall(courseId).orElseThrow();
        }));
        return row.view(courseEndAt, now);
    }

    /** Alias de {@link #ensureWall} (nombre anterior). */
    @Transactional(readOnly = true)
    public SpaceView ensure(UUID courseId, Instant courseEndAt, Instant now) {
        return ensureWall(courseId, courseEndAt, now);
    }

    /**
     * Un espacio por id, de cualquier tipo y curso de la institución actual (la RLS oculta los de otras); vacío si no existe. Quien
     * llama comprueba que es del curso de la ruta ({@link ForumAccess}).
     */
    @Transactional(readOnly = true)
    Optional<Row> find(UUID spaceId) {
        return jdbc.sql(SELECT + "WHERE s.id = :id").param("id", spaceId).query(SpaceStore::row).optional();
    }

    /** El ítem de material (FORUM) al que pertenece un espacio de actividad; vacío si no es de actividad. */
    @Transactional(readOnly = true)
    public Optional<UUID> activityItemId(UUID spaceId) {
        return jdbc.sql("SELECT item_id FROM forum_activity WHERE space_id = :id").param("id", spaceId).query(UUID.class).optional();
    }

    /** Crea un espacio de actividad ({@code ACTIVITY}) del curso en la transacción en curso y devuelve su id. */
    @Transactional
    public UUID createActivity(UUID courseId) {
        UUID id = UUID.randomUUID();
        jdbc.sql("INSERT INTO forum_space (id, tenant_id, course_id, kind) VALUES (:id, :tenant, :course, 'ACTIVITY')")
                .param("id", id).param("tenant", TenantContext.require()).param("course", courseId).update();
        return id;
    }

    /** Reabre (o vuelve a cerrar) el muro de un curso terminado; reabrir de nuevo conserva la fecha original. */
    @Transactional
    public void setReopened(UUID courseId, boolean reopened) {
        jdbc.sql("UPDATE forum_space SET reopened_at = CASE WHEN :reopened THEN coalesce(reopened_at, now()) END WHERE course_id = :course AND kind = 'WALL'")
                .param("reopened", reopened).param("course", courseId).update();
    }

    /** Reabre (o vuelve a cerrar) un espacio concreto; reabrir de nuevo conserva la fecha original. */
    @Transactional
    public void setSpaceReopened(UUID spaceId, boolean reopened) {
        jdbc.sql("UPDATE forum_space SET reopened_at = CASE WHEN :reopened THEN coalesce(reopened_at, now()) END WHERE id = :id")
                .param("reopened", reopened).param("id", spaceId).update();
    }

    private Optional<Row> findWall(UUID courseId) {
        return jdbc.sql(SELECT + "WHERE s.course_id = :course AND s.kind = 'WALL'").param("course", courseId)
                .query(SpaceStore::row).optional();
    }

    private static Row row(ResultSet rs, int n) throws SQLException {
        Timestamp closeAt = rs.getTimestamp("close_at");
        return new Row(rs.getObject("id", UUID.class), rs.getObject("course_id", UUID.class),
                SpaceView.Kind.valueOf(rs.getString("kind")), rs.getTimestamp("reopened_at"),
                closeAt == null ? null : closeAt.toInstant());
    }
}
