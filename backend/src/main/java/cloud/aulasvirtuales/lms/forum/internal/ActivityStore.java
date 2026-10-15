package cloud.aulasvirtuales.lms.forum.internal;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Configuración de las actividades del foro (forum_activity, 1:1 con su espacio {@code ACTIVITY}; RLS forzada) y las consultas
 * del espacio que necesita {@link ActivityService}. Como el resto de stores, cada método corre en la transacción en curso (la
 * que lleva app.tenant_id a la conexión).
 */
@Component
class ActivityStore {

    /** Políticas de participación (spec §6). {@link #seeded()}: la actividad tiene un tema semilla con la consigna. */
    enum Policy {
        OPEN, SINGLE_DEBATE, ONE_PER_STUDENT, RESPOND_FIRST;

        boolean seeded() { return this == SINGLE_DEBATE || this == RESPOND_FIRST; }

        /** Valor exacto de la API; nulo o desconocido ⇒ 422. */
        static Policy parse(String raw) {
            if (raw != null) {
                for (Policy p : values()) if (p.name().equals(raw)) return p;
            }
            throw new DomainException(ErrorCode.VALIDATION);
        }
    }

    /** Una actividad con el curso de su espacio. */
    record Row(UUID spaceId, UUID itemId, UUID courseId, String prompt, Policy policy, boolean acceptAnswers, Instant dueAt,
               Instant closeAt) { }

    /** El tema semilla de un espacio y su mensaje raíz. */
    record Seed(UUID topicId, UUID rootPostId) { }

    /** Participación viva (no eliminada) de un usuario en el espacio: temas propios no semilla y respuestas. */
    record Participation(int topics, int replies) { }

    private static final String SELECT = """
            SELECT a.space_id, a.item_id, s.course_id, a.prompt, a.policy, a.accept_answers, a.due_at, a.close_at
              FROM forum_activity a JOIN forum_space s ON s.id = a.space_id""";

    /**
     * Predicado SQL: el espacio {@code spaceIdExpr} es una actividad con la opción de respuesta aceptada encendida. Las vistas
     * (mensaje {@code accepted}, tema {@code resolved}, informe {@code acceptedAnswers}) muestran una marca solo si se cumple:
     * apagar la opción oculta las marcas sin borrarlas y volver a encenderla las muestra de nuevo.
     */
    static String acceptAnswersOn(String spaceIdExpr) {
        return "EXISTS (SELECT 1 FROM forum_activity aa WHERE aa.space_id = " + spaceIdExpr + " AND aa.accept_answers)";
    }

    private final JdbcClient jdbc;

    ActivityStore(JdbcTemplate template) { this.jdbc = JdbcClient.create(template); }

    /**
     * Inserta la actividad. Una fecha ya alcanzada en {@code now} nace con su marca puesta ({@code reminder_sent_at} si
     * {@code due_at <= now}, {@code closed_notified_at} si {@code close_at <= now}): no queda ningún aviso pendiente de ella, así
     * que publicarla antes de la siguiente pasada no avisa «Actividad cerrada» de un cierre que nadie vio abierto.
     */
    @Transactional
    void insert(UUID spaceId, UUID itemId, String prompt, Policy policy, boolean acceptAnswers, Instant dueAt, Instant closeAt,
                Instant now) {
        jdbc.sql("""
                INSERT INTO forum_activity (space_id, tenant_id, item_id, prompt, policy, accept_answers, due_at, close_at,
                                            reminder_sent_at, closed_notified_at)
                VALUES (:space, :tenant, :item, :prompt, :policy, :accept, :due, :close,
                        CASE WHEN CAST(:due AS timestamptz) <= :now THEN CAST(:now AS timestamptz) END,
                        CASE WHEN CAST(:close AS timestamptz) <= :now THEN CAST(:now AS timestamptz) END)""")
                .param("space", spaceId).param("tenant", TenantContext.require()).param("item", itemId).param("prompt", prompt)
                .param("policy", policy.name()).param("accept", acceptAnswers).param("due", odt(dueAt)).param("close", odt(closeAt))
                .param("now", odt(now)).update();
    }

    @Transactional(readOnly = true)
    Optional<Row> findBySpace(UUID spaceId) {
        return jdbc.sql(SELECT + " WHERE a.space_id = :space").param("space", spaceId).query(ActivityStore::map).optional();
    }

    /** Como {@link #findBySpace} y bloquea la fila de la actividad hasta el final de la transacción (ediciones concurrentes). */
    @Transactional
    Optional<Row> findBySpaceForUpdate(UUID spaceId) {
        return jdbc.sql(SELECT + " WHERE a.space_id = :space FOR UPDATE OF a").param("space", spaceId).query(ActivityStore::map).optional();
    }

    /** La actividad de un ítem FORUM (de cualquier curso de la institución: quien llama compara el curso). */
    @Transactional(readOnly = true)
    Optional<Row> findByItem(UUID itemId) {
        return jdbc.sql(SELECT + " WHERE a.item_id = :item").param("item", itemId).query(ActivityStore::map).optional();
    }

    /**
     * Actualiza la actividad. Una fecha que CAMBIA a un instante ya alcanzado en {@code now} pone su marca si no la tenía (no se
     * avisa de un plazo o un cierre que se fija en el pasado); una fecha sin cambios deja la marca como estaba (el diálogo reenvía
     * siempre las fechas: guardar después de un cierre natural, antes de la pasada, no se come el aviso); una fecha futura tampoco
     * la toca: reabrir una actividad ya avisada no repite el aviso (como mucho uno de cada tipo por actividad).
     */
    @Transactional
    void update(UUID spaceId, String prompt, Policy policy, boolean acceptAnswers, Instant dueAt, Instant closeAt, Instant now) {
        jdbc.sql("""
                UPDATE forum_activity SET prompt = :prompt, policy = :policy, accept_answers = :accept, due_at = :due, close_at = :close,
                       reminder_sent_at = CASE WHEN CAST(:due AS timestamptz) <= :now
                                                    AND due_at IS DISTINCT FROM CAST(:due AS timestamptz)
                                               THEN coalesce(reminder_sent_at, CAST(:now AS timestamptz)) ELSE reminder_sent_at END,
                       closed_notified_at = CASE WHEN CAST(:close AS timestamptz) <= :now
                                                      AND close_at IS DISTINCT FROM CAST(:close AS timestamptz)
                                                 THEN coalesce(closed_notified_at, CAST(:now AS timestamptz)) ELSE closed_notified_at END
                 WHERE space_id = :space""")
                .param("prompt", prompt).param("policy", policy.name()).param("accept", acceptAnswers).param("due", odt(dueAt))
                .param("close", odt(closeAt)).param("now", odt(now)).param("space", spaceId).update();
    }

    /**
     * Bloquea la fila del espacio hasta el final de la transacción. Crear un tema en el espacio toma un bloqueo {@code KEY SHARE}
     * sobre esa fila (clave foránea), así que, con este bloqueo, ningún tema nuevo aparece mientras se cambia la política.
     */
    @Transactional
    void lockSpace(UUID spaceId) {
        jdbc.sql("SELECT id FROM forum_space WHERE id = :space FOR UPDATE").param("space", spaceId).query(UUID.class).optional();
    }

    /** El tema semilla del espacio (bloqueado: frena las respuestas concurrentes a él), si lo hay. */
    @Transactional
    Optional<Seed> seedForUpdate(UUID spaceId) {
        return jdbc.sql("""
                SELECT t.id AS topic_id, p.id AS root_id
                  FROM forum_topic t JOIN forum_post p ON p.topic_id = t.id AND p.depth = 0
                 WHERE t.space_id = :space AND t.seed
                 FOR UPDATE OF t""").param("space", spaceId)
                .query((rs, n) -> new Seed(rs.getObject("topic_id", UUID.class), rs.getObject("root_id", UUID.class))).optional();
    }

    /** ¿Hay algún mensaje en el espacio aparte del raíz del tema semilla (que es la consigna)? */
    @Transactional(readOnly = true)
    boolean hasPosts(UUID spaceId) {
        return Boolean.TRUE.equals(jdbc.sql("""
                SELECT EXISTS (SELECT 1 FROM forum_post p JOIN forum_topic t ON t.id = p.topic_id
                                WHERE t.space_id = :space AND NOT (t.seed AND p.depth = 0))""")
                .param("space", spaceId).query(Boolean.class).single());
    }

    @Transactional(readOnly = true)
    Participation participation(UUID spaceId, UUID userId) {
        return jdbc.sql("""
                SELECT (SELECT count(*) FROM forum_topic t JOIN forum_post p ON p.topic_id = t.id AND p.depth = 0
                         WHERE t.space_id = :space AND NOT t.seed AND t.author_id = :user AND p.deleted_at IS NULL) AS topics,
                       (SELECT count(*) FROM forum_post p JOIN forum_topic t ON t.id = p.topic_id
                         WHERE t.space_id = :space AND p.depth > 0 AND p.author_id = :user AND p.deleted_at IS NULL) AS replies""")
                .param("space", spaceId).param("user", userId)
                .query((rs, n) -> new Participation(rs.getInt("topics"), rs.getInt("replies"))).single();
    }

    /** Actividades del curso cuya entrega (o, sin entrega, el cierre) cae en {@code [from, to)}, por esa fecha (calendario). */
    @Transactional(readOnly = true)
    List<Row> dueBetween(UUID courseId, Instant from, Instant to) {
        return jdbc.sql(SELECT + " " + """
                 WHERE s.course_id = :course AND COALESCE(a.due_at, a.close_at) >= :from AND COALESCE(a.due_at, a.close_at) < :to
                 ORDER BY COALESCE(a.due_at, a.close_at)""")
                .param("course", courseId).param("from", odt(from)).param("to", odt(to)).query(ActivityStore::map).list();
    }

    /** Actividades cuyo recordatorio está pendiente en {@code now}: {@code due_at - lead <= now < due_at} y sin enviar. */
    @Transactional(readOnly = true)
    List<Row> reminderCandidates(Instant now, Duration lead) {
        return jdbc.sql(SELECT + " " + """
                 WHERE a.reminder_sent_at IS NULL AND a.due_at IS NOT NULL AND a.due_at > :now AND a.due_at <= :limit""")
                .param("now", odt(now)).param("limit", odt(now.plus(lead))).query(ActivityStore::map).list();
    }

    /** Actividades con cierre alcanzado en {@code now} y aún sin avisar. */
    @Transactional(readOnly = true)
    List<Row> closedCandidates(Instant now) {
        return jdbc.sql(SELECT + " WHERE a.closed_notified_at IS NULL AND a.close_at IS NOT NULL AND a.close_at <= :now")
                .param("now", odt(now)).query(ActivityStore::map).list();
    }

    /**
     * Marca el recordatorio como enviado si sigue pendiente y dentro de la ventana; devuelve si esta llamada lo marcó (la fila
     * queda bloqueada hasta el final de la transacción, así dos pasadas simultáneas no avisan dos veces).
     */
    @Transactional
    boolean claimReminder(UUID spaceId, Instant now, Duration lead) {
        return jdbc.sql("""
                UPDATE forum_activity SET reminder_sent_at = :now
                 WHERE space_id = :space AND reminder_sent_at IS NULL AND due_at IS NOT NULL AND due_at > :now AND due_at <= :limit""")
                .param("now", odt(now)).param("limit", odt(now.plus(lead))).param("space", spaceId).update() == 1;
    }

    /** Como {@link #claimReminder} para el aviso de cierre. */
    @Transactional
    boolean claimClosedNotice(UUID spaceId, Instant now) {
        return jdbc.sql("""
                UPDATE forum_activity SET closed_notified_at = :now
                 WHERE space_id = :space AND closed_notified_at IS NULL AND close_at IS NOT NULL AND close_at <= :now""")
                .param("now", odt(now)).param("space", spaceId).update() == 1;
    }

    /**
     * Autores con algún mensaje vivo (no eliminado) en el espacio; uno oculto sigue siendo participación, como en el informe.
     * La consigna (raíz del tema semilla) no cuenta.
     */
    @Transactional(readOnly = true)
    Set<UUID> participants(UUID spaceId) {
        return new HashSet<>(jdbc.sql("""
                SELECT DISTINCT p.author_id FROM forum_post p JOIN forum_topic t ON t.id = p.topic_id
                 WHERE t.space_id = :space AND p.deleted_at IS NULL AND p.author_id IS NOT NULL AND NOT (t.seed AND p.depth = 0)""")
                .param("space", spaceId).query(UUID.class).list());
    }

    /**
     * Espacios a borrar cuando se borra el ítem FORUM {@code itemId} del curso: el de su actividad si aún existe y cualquier espacio
     * {@code ACTIVITY} del curso que ya no tenga actividad. El material borra la fila del ítem ANTES de publicar
     * {@code ItemDeleted}, y la cascada de V19 ({@code item_id ON DELETE CASCADE}) ya se llevó la fila de forum_activity: el
     * espacio queda huérfano. Un espacio que otra transacción está creando no es visible aquí (su actividad se inserta en la
     * misma transacción), así que no se toca.
     */
    @Transactional(readOnly = true)
    List<UUID> spacesOfDeletedItem(UUID courseId, UUID itemId) {
        return jdbc.sql("""
                SELECT s.id FROM forum_space s
                 WHERE s.course_id = :course AND s.kind = 'ACTIVITY'
                   AND (NOT EXISTS (SELECT 1 FROM forum_activity a WHERE a.space_id = s.id)
                        OR EXISTS (SELECT 1 FROM forum_activity a WHERE a.space_id = s.id AND a.item_id = :item))""")
                .param("course", courseId).param("item", itemId).query(UUID.class).list();
    }

    /** Borra un espacio de actividad: temas, mensajes, adjuntos, reportes, lecturas y actividad caen en cascada. */
    @Transactional
    void deleteSpace(UUID spaceId) {
        jdbc.sql("DELETE FROM forum_space WHERE id = :space AND kind = 'ACTIVITY'").param("space", spaceId).update();
    }

    private static Row map(ResultSet rs, int n) throws SQLException {
        return new Row(rs.getObject("space_id", UUID.class), rs.getObject("item_id", UUID.class), rs.getObject("course_id", UUID.class),
                rs.getString("prompt"), Policy.valueOf(rs.getString("policy")), rs.getBoolean("accept_answers"),
                instant(rs, "due_at"), instant(rs, "close_at"));
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime v = rs.getObject(column, OffsetDateTime.class);
        return v == null ? null : v.toInstant();
    }

    private static OffsetDateTime odt(Instant instant) { return instant == null ? null : instant.atOffset(ZoneOffset.UTC); }
}
