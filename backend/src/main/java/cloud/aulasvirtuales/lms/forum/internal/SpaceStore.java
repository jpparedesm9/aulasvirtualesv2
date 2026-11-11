package cloud.aulasvirtuales.lms.forum.internal;

import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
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
         * Regla del curso: {@code !courseReadOnly && (courseEndAt == null || now < courseEndAt || reopened_at != null)}. Un curso de
         * solo lectura (su periodo está cerrado) no se escribe aunque el espacio esté reabierto: el cierre manda sobre la reapertura.
         * Un espacio {@code ACTIVITY} además exige {@code closeAt == null || now < closeAt} (justo en {@code closeAt} ya es solo
         * lectura). {@code reopened_at} solo reabre el fin del curso: NO anula {@code closeAt}. El muro no se ve afectado.
         * {@code due_at} nunca interviene.
         */
        SpaceView view(Instant courseEndAt, boolean courseReadOnly, Instant now) {
            boolean reopened = reopenedAt != null;
            boolean courseWritable = !courseReadOnly && (courseEndAt == null || now.isBefore(courseEndAt) || reopened);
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
    public SpaceView ensureWall(UUID courseId, Instant courseEndAt, boolean courseReadOnly, Instant now) {
        Row row = findWall(courseId).orElseGet(() -> requiresNew.execute(s -> {
            jdbc.sql("""
                    INSERT INTO forum_space (id, tenant_id, course_id, kind) VALUES (:id, :tenant, :course, 'WALL')
                    ON CONFLICT (course_id) WHERE kind = 'WALL' DO NOTHING""")
                    .param("id", UUID.randomUUID()).param("tenant", TenantContext.require()).param("course", courseId).update();
            return findWall(courseId).orElseThrow();
        }));
        return row.view(courseEndAt, courseReadOnly, now);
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

    /** El ítem de material (VIDEO) al que pertenece un espacio de vídeo; vacío si no es de vídeo (o su ítem ya no existe). */
    @Transactional(readOnly = true)
    public Optional<UUID> videoItemId(UUID spaceId) {
        return jdbc.sql("SELECT item_id FROM forum_video WHERE space_id = :id").param("id", spaceId).query(UUID.class).optional();
    }

    /** Destino de un aviso de un comentario de vídeo: el ítem del espacio y el segundo del tema. */
    record VideoAnchor(UUID itemId, int second) { }

    /**
     * El ítem (forum_video) del espacio y el segundo del tema dado de ese espacio; vacío si el espacio no es de vídeo, el tema no es
     * suyo o no tiene segundo.
     */
    @Transactional(readOnly = true)
    Optional<VideoAnchor> videoAnchor(UUID spaceId, UUID topicId) {
        return jdbc.sql("""
                SELECT v.item_id, t.video_second FROM forum_video v JOIN forum_topic t ON t.space_id = v.space_id
                 WHERE v.space_id = :space AND t.id = :topic AND t.video_second IS NOT NULL""")
                .param("space", spaceId).param("topic", topicId)
                .query((rs, n) -> new VideoAnchor(rs.getObject("item_id", UUID.class), rs.getInt("video_second"))).optional();
    }

    /**
     * El espacio de comentarios del ítem de vídeo, creándolo si no existe (espacio {@code VIDEO} y fila forum_video, 1:1 con el
     * ítem). Como {@link #ensureWall}: lectura primero y, si falta, creación en su propia transacción (REQUIRES_NEW) con
     * {@code ON CONFLICT DO NOTHING}; si otro acceso ganó la carrera, se descarta el espacio propio y se devuelve el suyo. QUIEN
     * LLAMA debe haber comprobado ya que el ítem admite comentarios (S3, READY, visible): este método no decide nada. Si el ítem
     * se borra mientras tanto (la FK falla, o el espacio ganador ya cayó en cascada con él), vacío.
     */
    @Transactional(readOnly = true)
    public Optional<UUID> ensureVideo(UUID courseId, UUID itemId) {
        Optional<UUID> existing = findVideoSpace(itemId);
        if (existing.isPresent()) return existing;
        try {
            return requiresNew.execute(s -> {
                UUID id = UUID.randomUUID();
                UUID tenant = TenantContext.require();
                jdbc.sql("INSERT INTO forum_space (id, tenant_id, course_id, kind) VALUES (:id, :tenant, :course, 'VIDEO')")
                        .param("id", id).param("tenant", tenant).param("course", courseId).update();
                int linked = jdbc.sql("INSERT INTO forum_video (space_id, tenant_id, item_id) VALUES (:id, :tenant, :item) "
                        + "ON CONFLICT (item_id) DO NOTHING").param("id", id).param("tenant", tenant).param("item", itemId).update();
                if (linked == 0) {   // otro acceso creó el espacio de este ítem: se descarta el propio (nadie lo referencia aún)
                    jdbc.sql("DELETE FROM forum_space WHERE id = :id").param("id", id).update();
                    return findVideoSpace(itemId);   // vacío si el ítem (y con él el espacio ganador) se borró entretanto
                }
                return Optional.of(id);
            });
        } catch (DataIntegrityViolationException e) {
            if (isForeignKeyViolation(e)) return Optional.empty();   // el ítem desapareció entre la comprobación y el INSERT
            throw e;
        }
    }

    /** SQLSTATE 23503 (foreign_key_violation) en la causa: el único fallo de integridad esperable al enlazar el ítem. */
    private static boolean isForeignKeyViolation(DataIntegrityViolationException e) {
        for (Throwable c = e; c != null; c = c.getCause()) {
            if (c instanceof SQLException sql && "23503".equals(sql.getSQLState())) return true;
        }
        return false;
    }

    private Optional<UUID> findVideoSpace(UUID itemId) {
        return jdbc.sql("SELECT space_id FROM forum_video WHERE item_id = :item").param("item", itemId).query(UUID.class).optional();
    }

    /**
     * Borra los espacios de vídeo de un ítem borrado (la cascada de forum_video ya pudo quitar su fila, así que se incluyen también
     * los espacios VIDEO del curso sin fila forum_video). No hay adjuntos: un espacio de vídeo no los admite.
     */
    @Transactional
    public int deleteVideoSpacesOfItem(UUID courseId, UUID itemId) {
        return jdbc.sql("""
                DELETE FROM forum_space s
                 WHERE s.course_id = :course AND s.kind = 'VIDEO'
                   AND (NOT EXISTS (SELECT 1 FROM forum_video v WHERE v.space_id = s.id)
                        OR EXISTS (SELECT 1 FROM forum_video v WHERE v.space_id = s.id AND v.item_id = :item))""")
                .param("course", courseId).param("item", itemId).update();
    }

    /** Crea un espacio de actividad ({@code ACTIVITY}) del curso en la transacción en curso y devuelve su id. */
    @Transactional
    public UUID createActivity(UUID courseId) {
        UUID id = UUID.randomUUID();
        jdbc.sql("INSERT INTO forum_space (id, tenant_id, course_id, kind) VALUES (:id, :tenant, :course, 'ACTIVITY')")
                .param("id", id).param("tenant", TenantContext.require()).param("course", courseId).update();
        return id;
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
