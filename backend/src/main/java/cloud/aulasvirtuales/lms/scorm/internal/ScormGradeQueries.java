package cloud.aulasvirtuales.lms.scorm.internal;

import cloud.aulasvirtuales.lms.grading.ActivityGradeSource;
import cloud.aulasvirtuales.lms.material.ItemKind;
import cloud.aulasvirtuales.lms.material.LiveSql;
import cloud.aulasvirtuales.lms.scorm.internal.track.ScormScoring;
import cloud.aulasvirtuales.lms.scorm.internal.track.ScormScoring.AttemptTracks;
import cloud.aulasvirtuales.lms.grading.AttemptGrades;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Los módulos SCORM como fuente de notas de actividades ({@link ActivityGradeSource}, tipo {@code SCORM}; spec §5). Cada lote es una sola
 * consulta (actividades × personas × intentos × registros de módulo, con la misma lectura que {@code /me} y el informe,
 * {@link ScormAttemptStore#TRACK_COLUMNS}); el estado y la nota se deciden en Java:
 * <ul>
 *   <li>{@code GRADED}: algún intento tiene nota; sale de {@link ScormScoring#grade} con los métodos y el {@code max_points} actuales
 *       (cambiarlos reescala), y {@code gradedAt} es la mayor última actividad entre los intentos con nota;</li>
 *   <li>{@code MISSED}: sin nota y ya cerrada; sin cierre nunca es {@code MISSED};</li>
 *   <li>{@code PENDING}: el resto. No existe {@code SUBMITTED}.</li>
 * </ul>
 * La columna vence ({@code dueAt}/{@code cutoffAt}) en {@code close_at}; sus notas se ven siempre ({@code marksVisible}) y sigue abierta
 * ({@code openUntil}) hasta el cierre, si es futuro.
 */
@Component
class ScormGradeQueries implements ActivityGradeSource {

    /** La configuración de una actividad, de la primera fila de su lote. */
    private record Setup(UUID courseId, Instant closeAt, BigDecimal maxPoints, ScoreMethod scoreMethod, AttemptGrades.Method attemptMethod) { }

    private static final String CELL_COLUMNS = """
            SELECT i.course_id, act.item_id, u.user_id, act.close_at, act.max_points, act.score_method, act.attempt_method, """
            + ScormAttemptStore.TRACK_COLUMNS;

    private static final String CELL_JOINS = """

              LEFT JOIN scorm_attempt a ON a.item_id = act.item_id AND a.user_id = u.user_id
              """ + ScormAttemptStore.TRACK_JOINS;

    private final JdbcClient jdbc;

    ScormGradeQueries(JdbcTemplate template) { this.jdbc = JdbcClient.create(template); }

    @Override
    public ItemKind kind() { return ItemKind.SCORM; }

    @Override
    @Transactional(readOnly = true)
    public List<ActivityColumn> columns(UUID courseId, Instant now) {
        return columns(List.of(courseId), now).getOrDefault(courseId, List.of());
    }

    @Override
    @Transactional(readOnly = true)
    public Map<UUID, List<ActivityColumn>> columns(Collection<UUID> courseIds, Instant now) {
        Map<UUID, List<ActivityColumn>> out = new LinkedHashMap<>();
        if (courseIds.isEmpty()) return out;
        jdbc.sql("""
                SELECT i.course_id, i.id, i.title, act.max_points, act.close_at, %s AS live, s.position AS section_position, i.position
                  FROM course_item i
                  JOIN course_section s ON s.id = i.section_id
                  JOIN scorm_activity act ON act.item_id = i.id
                 WHERE i.course_id = ANY(CAST(:courses AS uuid[]))
                 ORDER BY i.course_id, s.position, i.position, i.id""".formatted(LiveSql.LIVE))
                .param("courses", courseIds.toArray(UUID[]::new)).param("now", Timestamp.from(now))
                .query((ResultSet rs) -> {
                    Instant close = ScormAttemptStore.instant(rs, "close_at");
                    out.computeIfAbsent(rs.getObject("course_id", UUID.class), k -> new ArrayList<>())
                            .add(new ActivityColumn(rs.getObject("id", UUID.class), ItemKind.SCORM, rs.getString("title"),
                                    rs.getBigDecimal("max_points"), close, close, rs.getBoolean("live"), true,
                                    close != null && close.isAfter(now) ? close : null,
                                    rs.getInt("section_position"), rs.getInt("position")));
                });
        return out;
    }

    @Override
    @Transactional(readOnly = true)
    public Map<UUID, Map<UUID, ActivityCell>> cells(UUID courseId, Collection<UUID> userIds, Instant now) {
        Map<UUID, Map<UUID, ActivityCell>> out = new LinkedHashMap<>();
        for (UUID u : userIds) out.put(u, new HashMap<>());
        if (userIds.isEmpty()) return out;
        Read read = new Read();
        jdbc.sql(CELL_COLUMNS + """

                  FROM scorm_activity act
                  JOIN course_item i ON i.id = act.item_id
                 CROSS JOIN unnest(CAST(:users AS uuid[])) AS u(user_id)""" + CELL_JOINS + """

                 WHERE i.course_id = :course
                 ORDER BY act.item_id, u.user_id, """ + ScormAttemptStore.TRACK_ORDER)
                .param("users", userIds.toArray(UUID[]::new)).param("course", courseId)
                .query((ResultSet rs) -> read.accept(rs));
        Map<UUID, Map<UUID, List<AttemptTracks>>> tracks = read.tracks.result();
        for (UUID user : userIds) {
            read.setups.forEach((item, setup) -> out.get(user).put(item, cell(setup, tracksOf(tracks, item, user), now)));
        }
        return out;
    }

    @Override
    @Transactional(readOnly = true)
    public Map<UUID, Map<UUID, ActivityCell>> cellsOf(UUID userId, Collection<UUID> courseIds, Instant now) {
        Map<UUID, Map<UUID, ActivityCell>> out = new LinkedHashMap<>();
        if (courseIds.isEmpty()) return out;
        Read read = new Read();
        jdbc.sql(CELL_COLUMNS + """

                  FROM scorm_activity act
                  JOIN course_item i ON i.id = act.item_id
                 CROSS JOIN (SELECT CAST(:user AS uuid) AS user_id) u""" + CELL_JOINS + """

                 WHERE i.course_id = ANY(CAST(:courses AS uuid[]))
                 ORDER BY act.item_id, """ + ScormAttemptStore.TRACK_ORDER)
                .param("user", userId).param("courses", courseIds.toArray(UUID[]::new))
                .query((ResultSet rs) -> read.accept(rs));
        Map<UUID, Map<UUID, List<AttemptTracks>>> tracks = read.tracks.result();
        read.setups.forEach((item, setup) -> out.computeIfAbsent(setup.courseId(), k -> new HashMap<>())
                .put(item, cell(setup, tracksOf(tracks, item, userId), now)));
        return out;
    }

    /** El cierre de cada actividad con cierre en el tramo, para todas las personas. */
    @Override
    @Transactional(readOnly = true)
    public List<Closed> closedBetween(Instant after, Instant upTo) {
        return jdbc.sql("""
                SELECT i.course_id, act.item_id, act.close_at
                  FROM scorm_activity act JOIN course_item i ON i.id = act.item_id
                 WHERE act.close_at > :after AND act.close_at <= :upTo
                 ORDER BY i.course_id, act.item_id""")
                .param("after", Timestamp.from(after)).param("upTo", Timestamp.from(upTo))
                .query((rs, n) -> new Closed(rs.getObject("course_id", UUID.class), rs.getObject("item_id", UUID.class), null, true,
                        ScormAttemptStore.instant(rs, "close_at")))
                .list();
    }

    // ------------------------------------------------------------------ reglas

    /** Las filas de un lote: la configuración de cada actividad (de su primera fila) y los intentos con sus módulos. */
    private static final class Read {

        final Map<UUID, Setup> setups = new LinkedHashMap<>();
        final ScormAttemptStore.Collector tracks = new ScormAttemptStore.Collector();

        void accept(ResultSet rs) throws SQLException {
            UUID item = rs.getObject("item_id", UUID.class);
            if (!setups.containsKey(item)) {
                setups.put(item, new Setup(rs.getObject("course_id", UUID.class), ScormAttemptStore.instant(rs, "close_at"),
                        rs.getBigDecimal("max_points"), ScoreMethod.valueOf(rs.getString("score_method")),
                        AttemptGrades.Method.valueOf(rs.getString("attempt_method"))));
            }
            tracks.accept(rs);
        }
    }

    private static List<AttemptTracks> tracksOf(Map<UUID, Map<UUID, List<AttemptTracks>>> tracks, UUID item, UUID user) {
        return tracks.getOrDefault(item, Map.of()).getOrDefault(user, List.of());
    }

    /** La celda de una persona en una actividad a partir de sus intentos (ninguno, si no jugó). */
    private static ActivityCell cell(Setup c, List<AttemptTracks> attempts, Instant now) {
        Optional<BigDecimal> grade = ScormScoring.grade(c.scoreMethod(), c.attemptMethod(), c.maxPoints(), attempts);
        if (grade.isPresent()) {
            Instant gradedAt = attempts.stream().filter(a -> ScormScoring.attemptFraction(c.scoreMethod(), a.scos()).isPresent())
                    .map(AttemptTracks::lastActivityAt).filter(t -> t != null).max(Instant::compareTo).orElse(null);
            return new ActivityCell(State.GRADED, grade.get(), null, gradedAt);
        }
        boolean closed = c.closeAt() != null && !now.isBefore(c.closeAt());
        return new ActivityCell(closed ? State.MISSED : State.PENDING, null, null, null);
    }
}
