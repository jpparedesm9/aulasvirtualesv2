package cloud.aulasvirtuales.lms.forum.internal;

import static cloud.aulasvirtuales.lms.forum.internal.TopicStore.instant;

import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Agregado de participación por autor de un espacio de actividad (forum_post / forum_topic / forum_activity; RLS forzada), en UNA
 * consulta agrupada. Cuenta solo mensajes vivos: los eliminados (tombstones) no cuentan, y la raíz del tema semilla (la consigna,
 * del docente) no es participación. No aplica {@link RespondFirstFilter}: el informe es del docente y ve todo (R4).
 */
@Component
class ParticipationStore {

    /**
     * Participación de un autor. {@code late}: mensajes con {@code created_at > due_at} (estricto; ver
     * {@link ActivityDeadlines#isLate}, que fija el límite exacto como NO tardío). {@code acceptedAnswers}: respuestas aceptadas
     * ni ocultas ni eliminadas; cero si la actividad tiene la opción apagada (como las vistas, {@link ActivityStore#acceptAnswersOn}).
     */
    record Stats(int topics, int replies, Instant firstAt, Instant lastAt, int late, int acceptedAnswers) {
        static final Stats NONE = new Stats(0, 0, null, null, 0, 0);
    }

    private final JdbcClient jdbc;

    ParticipationStore(JdbcTemplate template) { this.jdbc = JdbcClient.create(template); }

    /** Participación por autor; {@code authorIds} nulo = todos los autores del espacio. Los autores sin mensajes no aparecen. */
    @Transactional(readOnly = true)
    Map<UUID, Stats> byAuthor(UUID spaceId, Collection<UUID> authorIds) {
        Map<UUID, Stats> out = new HashMap<>();
        if (authorIds != null && authorIds.isEmpty()) return out;
        String filter = authorIds == null ? "" : " AND p.author_id IN (:authors)";
        var statement = jdbc.sql("""
                SELECT p.author_id,
                       count(*) FILTER (WHERE p.depth = 0)::int AS topics,
                       count(*) FILTER (WHERE p.depth > 0)::int AS replies,
                       min(p.created_at) AS first_at,
                       max(p.created_at) AS last_at,
                       count(*) FILTER (WHERE a.due_at IS NOT NULL AND p.created_at > a.due_at)::int AS late,
                       count(*) FILTER (WHERE p.accepted_at IS NOT NULL AND p.hidden_at IS NULL AND a.accept_answers)::int AS accepted
                  FROM forum_post p
                  JOIN forum_topic t ON t.id = p.topic_id
                  LEFT JOIN forum_activity a ON a.space_id = t.space_id
                 WHERE t.space_id = :space
                   AND p.deleted_at IS NULL
                   AND p.author_id IS NOT NULL
                   AND NOT (t.seed AND p.depth = 0)""" + filter + """

                 GROUP BY p.author_id""").param("space", spaceId);
        if (authorIds != null) statement = statement.param("authors", authorIds);
        statement.query((rs, n) -> Map.entry(rs.getObject("author_id", UUID.class),
                new Stats(rs.getInt("topics"), rs.getInt("replies"), instant(rs, "first_at"), instant(rs, "last_at"), rs.getInt("late"),
                        rs.getInt("accepted")))).list().forEach(e -> out.put(e.getKey(), e.getValue()));
        return out;
    }
}
