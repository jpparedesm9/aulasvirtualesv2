package cloud.aulasvirtuales.lms.forum.internal;

import cloud.aulasvirtuales.lms.access.Capabilities;
import cloud.aulasvirtuales.lms.access.Permissions;
import cloud.aulasvirtuales.lms.catalog.CourseView;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Filtro de lectura ÚNICO de la política {@code RESPOND_FIRST} (spec §6, ADR 0043). En un espacio de actividad con esa política,
 * quien no modera y no tiene ningún mensaje propio NO eliminado en el tema semilla está <b>restringido</b>: solo ve la raíz del
 * tema semilla (la consigna) y sus propios mensajes vivos de los temas que puede ver (el semilla y los que abrió él). Todo lo demás
 * —mensajes de otros, sus temas, recuentos, última actividad, no leídos, reacciones ajenas, adjuntos, búsqueda, cursores y avisos—
 * se calcula como si no existiera.
 *
 * <p>El criterio es {@link Scope}: lo construye {@link #visibleTo} una vez por petición y TODAS las consultas de lectura del
 * espacio lo reciben (temas, mensajes, reacciones, búsqueda); el predicado SQL ({@link #POST_VISIBLE}) es uno solo y se aplica en
 * la consulta, nunca recortando en memoria una página ya leída. Sin restricción (muro, otras políticas, moderadores, quien ya
 * participó) cada fragmento es la expresión original y las consultas devuelven exactamente lo de siempre.
 */
@Component
class RespondFirstFilter {

    /**
     * Predicado de visibilidad de un mensaje {@code {x}} para un viewer restringido ({@code :rfViewer}): es la raíz del tema
     * semilla, o es suyo, no eliminado y de un tema visible (el semilla o uno cuya raíz es suya). Un tema es visible si y solo si
     * su raíz lo es.
     */
    private static final String POST_VISIBLE = """
            EXISTS (SELECT 1 FROM forum_topic rf_t JOIN forum_post rf_r ON rf_r.topic_id = rf_t.id AND rf_r.depth = 0
                     WHERE rf_t.id = {x}.topic_id
                       AND ((rf_t.seed AND {x}.depth = 0)
                            OR ({x}.author_id = :rfViewer AND {x}.deleted_at IS NULL
                                AND (rf_t.seed OR rf_r.author_id = :rfViewer))))""";

    /**
     * Lo que se lee de un tema para un viewer restringido: respuestas, última actividad y su autor calculados SOLO con los
     * mensajes visibles (alias {@code rf}).
     */
    private static final String TOPIC_VISIBLE_STATS = """
             CROSS JOIN LATERAL (
                SELECT (count(*) FILTER (WHERE rf_x.depth > 0))::int AS replies, max(rf_x.created_at) AS last_at,
                       (array_agg(rf_x.author_id ORDER BY rf_x.created_at DESC, rf_x.id DESC))[1] AS last_by
                  FROM forum_post rf_x WHERE rf_x.topic_id = t.id AND %s) rf""".formatted(POST_VISIBLE.replace("{x}", "rf_x"));

    /**
     * El criterio de lectura de un viewer en un espacio. {@code restricted} falso = sin filtro (cada fragmento es la expresión
     * original). Los fragmentos usan el parámetro {@code :rfViewer}: toda consulta que los use pasa por {@link #bind}.
     */
    record Scope(UUID viewerId, boolean restricted) {

        Scope { Objects.requireNonNull(viewerId, "viewerId"); }

        /** Sin filtro (el muro, otras políticas, quien modera o ya participó). */
        static Scope unrestricted(UUID viewerId) { return new Scope(viewerId, false); }

        /** {@code " AND <el mensaje x es visible>"}, o vacío sin restricción. */
        String andPostVisible(String alias) { return restricted ? " AND " + postVisible(alias) : ""; }

        /** Solo cuentan las reacciones propias (las ajenas son actividad de otros); vacío sin restricción. */
        String andReactionVisible(String alias) { return restricted ? " AND " + alias + ".user_id = :rfViewer" : ""; }

        /** {@code parent_id} del mensaje, nulo si su padre no es visible (no revela el id de un mensaje oculto). */
        String parentId(String alias) {
            return restricted
                    ? "CASE WHEN EXISTS (SELECT 1 FROM forum_post rf_p WHERE rf_p.id = " + alias + ".parent_id AND "
                      + postVisible("rf_p") + ") THEN " + alias + ".parent_id END"
                    : alias + ".parent_id";
        }

        /** Unión lateral con las cifras visibles del tema {@code t}; vacío sin restricción. */
        String topicJoin() { return restricted ? "\n" + TOPIC_VISIBLE_STATS : ""; }

        String topicLastActivity() { return restricted ? "rf.last_at" : "t.last_activity_at"; }

        String topicLastActivityBy() { return restricted ? "rf.last_by" : "t.last_activity_by"; }

        String topicReplyCount() { return restricted ? "rf.replies" : "t.reply_count"; }

        JdbcClient.StatementSpec bind(JdbcClient.StatementSpec spec) {
            return restricted ? spec.param("rfViewer", viewerId) : spec;
        }

        private static String postVisible(String alias) { return POST_VISIBLE.replace("{x}", alias); }
    }

    private final ActivityStore activities;
    private final Permissions permissions;
    private final JdbcClient jdbc;

    RespondFirstFilter(ActivityStore activities, Permissions permissions, JdbcTemplate template) {
        this.activities = activities;
        this.permissions = permissions;
        this.jdbc = JdbcClient.create(template);
    }

    /** El criterio de lectura de quien pregunta en su espacio (una consulta de la actividad y otra de participación como mucho). */
    @Transactional(readOnly = true)
    Scope visibleTo(ForumAccess.Ctx ctx) {
        if (ctx.canModerate() || !respondFirst(ctx.space())) return Scope.unrestricted(ctx.userId());
        return new Scope(ctx.userId(), !participants(ctx.space().id(), List.of(ctx.userId())).contains(ctx.userId()));
    }

    /**
     * De {@code userIds}, quienes pueden ver los mensajes de otros en el espacio (la misma regla que {@link #visibleTo}, para
     * quien no está en la petición: los destinatarios de un aviso). Sin {@code RESPOND_FIRST}, todos.
     */
    @Transactional(readOnly = true)
    List<UUID> seeingOthers(CourseView course, SpaceView space, List<UUID> userIds) {
        if (userIds.isEmpty() || !respondFirst(space)) return userIds;
        Set<UUID> participants = participants(space.id(), userIds);
        return userIds.stream().filter(id -> participants.contains(id)
                || permissions.has(id, Capabilities.FORUM_MODERATE, course.nodeId())).toList();
    }

    private boolean respondFirst(SpaceView space) {
        return space != null && space.kind() == SpaceView.Kind.ACTIVITY
                && activities.findBySpace(space.id()).map(a -> a.policy() == ActivityStore.Policy.RESPOND_FIRST).orElse(false);
    }

    /** De {@code userIds}, quienes tienen algún mensaje propio no eliminado en el tema semilla del espacio. */
    private Set<UUID> participants(UUID spaceId, Collection<UUID> userIds) {
        return new HashSet<>(jdbc.sql("""
                SELECT DISTINCT p.author_id FROM forum_post p JOIN forum_topic t ON t.id = p.topic_id
                 WHERE t.space_id = :space AND t.seed AND p.deleted_at IS NULL AND p.author_id IN (:users)""")
                .param("space", spaceId).param("users", userIds).query(UUID.class).list());
    }
}
