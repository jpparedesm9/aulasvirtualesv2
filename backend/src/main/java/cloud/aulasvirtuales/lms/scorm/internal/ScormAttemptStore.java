package cloud.aulasvirtuales.lms.scorm.internal;

import cloud.aulasvirtuales.lms.scorm.internal.track.ScormScoring.AttemptTracks;
import cloud.aulasvirtuales.lms.scorm.internal.track.ScormScoring.ScoResult;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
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
 * Los intentos SCORM ({@code scorm_attempt}); RLS forzada. Cada método corre en la transacción en curso (la que lleva
 * {@code app.tenant_id} a la conexión). Hay como mucho un intento sin terminar por persona y actividad ({@code scorm_attempt_open_uq});
 * {@link #insert} deja que esa violación suba ({@code DuplicateKeyException}) para que el lanzamiento relea y retome.
 *
 * <p>{@link #attemptsWithTracks} es la única lectura que alimenta la nota (aquí, en el calificador y en el informe): cada intento con
 * un {@link ScoResult} por módulo {@code SCO} de <b>su</b> paquete (sin registro = sin hacer y sin puntaje).
 */
@Component
@Transactional
public class ScormAttemptStore {

    /** Restricciones cuya violación al crear un intento significa «otro lanzamiento lo creó a la vez». */
    static final String OPEN_UNIQUE = "scorm_attempt_open_uq";
    static final String NUMBER_UNIQUE = "scorm_attempt_number_uq";

    /** Un intento. {@code lastLaunchAt}: último lanzamiento normal o en revisión (un guardado posterior a una revisión se rechaza). */
    public record AttemptRow(UUID id, UUID itemId, UUID userId, int number, UUID packageId, Instant startedAt, Instant lastActivityAt,
                             Instant finishedAt, Instant lastLaunchAt) {

        public boolean finished() { return finishedAt != null; }
    }

    private static final String SELECT = """
            SELECT id, item_id, user_id, number, package_id, started_at, last_activity_at, finished_at, last_launch_at FROM scorm_attempt""";

    /**
     * Lo que leen todas las lecturas de la nota: el intento y, por cada módulo {@code SCO} de <b>su</b> paquete, su registro. Va
     * después de {@code FROM scorm_attempt a} (o de cualquier consulta que deje {@code a}); {@link #TRACK_JOINS} lo completa. Las
     * consultas que lo reutilizan (el calificador) añaden {@code item_id} y {@code user_id} y recogen las filas con {@link Collector}.
     */
    static final String TRACK_COLUMNS = """
            a.id AS attempt_id, a.number, a.started_at, a.last_activity_at, a.finished_at, s.id AS sco_id, t.completion, t.success, t.score""";

    static final String TRACK_JOINS = """
            LEFT JOIN scorm_sco s ON s.package_id = a.package_id AND s.kind = 'SCO'
              LEFT JOIN scorm_track t ON t.attempt_id = a.id AND t.sco_id = s.id""";

    /** Orden que exige {@link Collector}: por actividad, persona e intento, y los módulos en preorden. */
    static final String TRACK_ORDER = "a.number, s.position, s.id";

    private static final String WITH_TRACKS = "SELECT a.item_id, a.user_id, " + TRACK_COLUMNS + """

              FROM scorm_attempt a
              """ + TRACK_JOINS + """

             WHERE a.item_id = ANY(CAST(:items AS uuid[])) AND a.user_id = ANY(CAST(:users AS uuid[]))
             ORDER BY a.item_id, a.user_id, """ + TRACK_ORDER;

    private final JdbcClient jdbc;

    ScormAttemptStore(JdbcTemplate template) {
        this.jdbc = JdbcClient.create(template);
    }

    // ------------------------------------------------------------------ lecturas

    @Transactional(readOnly = true)
    public Optional<AttemptRow> find(UUID id) {
        return jdbc.sql(SELECT + " WHERE id = :id").param("id", id).query(ScormAttemptStore::map).optional();
    }

    /** Como {@link #find} y bloquea el intento hasta el fin de la transacción: serializa los guardados y los lanzamientos del intento. */
    public Optional<AttemptRow> findForUpdate(UUID id) {
        return jdbc.sql(SELECT + " WHERE id = :id FOR UPDATE").param("id", id).query(ScormAttemptStore::map).optional();
    }

    /** El intento sin terminar de la persona, bloqueado. */
    public Optional<AttemptRow> unfinishedForUpdate(UUID itemId, UUID userId) {
        return jdbc.sql(SELECT + " WHERE item_id = :item AND user_id = :user AND finished_at IS NULL FOR UPDATE")
                .param("item", itemId).param("user", userId).query(ScormAttemptStore::map).optional();
    }

    /** Los intentos de la persona en la actividad, por número. */
    @Transactional(readOnly = true)
    public List<AttemptRow> attemptsOf(UUID itemId, UUID userId) {
        return jdbc.sql(SELECT + " WHERE item_id = :item AND user_id = :user ORDER BY number").param("item", itemId).param("user", userId)
                .query(ScormAttemptStore::map).list();
    }

    /** Los intentos de la persona con sus módulos, por número. */
    @Transactional(readOnly = true)
    public List<AttemptTracks> attemptsWithTracks(UUID itemId, UUID userId) {
        return attemptsWithTracks(itemId, List.of(userId)).getOrDefault(userId, List.of());
    }

    /**
     * Los intentos de esas personas con sus módulos, en <b>una</b> consulta (informe): por persona, sus intentos por número y, en cada
     * uno, un {@link ScoResult} por módulo {@code SCO} de su paquete en preorden. Las personas sin intentos no aparecen.
     */
    @Transactional(readOnly = true)
    public Map<UUID, List<AttemptTracks>> attemptsWithTracks(UUID itemId, Collection<UUID> userIds) {
        return attemptsWithTracks(List.of(itemId), userIds).getOrDefault(itemId, Map.of());
    }

    /**
     * Como {@link #attemptsWithTracks(UUID, Collection)} para varias actividades a la vez, en <b>una</b> consulta: {@code itemId →
     * userId → intentos}. Las actividades y las personas sin intentos no aparecen.
     */
    @Transactional(readOnly = true)
    public Map<UUID, Map<UUID, List<AttemptTracks>>> attemptsWithTracks(Collection<UUID> itemIds, Collection<UUID> userIds) {
        if (itemIds.isEmpty() || userIds.isEmpty()) return Map.of();
        Collector rows = new Collector();
        jdbc.sql(WITH_TRACKS).param("items", itemIds.toArray(UUID[]::new)).param("users", userIds.toArray(UUID[]::new))
                .query((ResultSet rs) -> rows.accept(rs));
        return rows.result();
    }

    /**
     * El tiempo total de cada persona en la actividad: la suma, en todos sus intentos y módulos, del total más la sesión pendiente (aún
     * no sumada al total: quien mira ve el tiempo de ahora). Saturado en el máximo de {@code long}; sin intentos, la persona no aparece.
     */
    @Transactional(readOnly = true)
    public Map<UUID, Long> secondsByUser(UUID itemId, Collection<UUID> userIds) {
        Map<UUID, Long> out = new LinkedHashMap<>();
        if (userIds.isEmpty()) return out;
        jdbc.sql("""
                SELECT a.user_id, sum(t.total_seconds::numeric + t.session_seconds) AS seconds
                  FROM scorm_attempt a JOIN scorm_track t ON t.attempt_id = a.id
                 WHERE a.item_id = :item AND a.user_id = ANY(CAST(:users AS uuid[]))
                 GROUP BY a.user_id""")
                .param("item", itemId).param("users", userIds.toArray(UUID[]::new))
                .query((ResultSet rs) -> { out.put(rs.getObject("user_id", UUID.class), saturated(rs.getBigDecimal("seconds"))); });
        return out;
    }

    /** Un módulo {@code SCO} de un intento para el informe: sin registro, {@code completion}, {@code success} y {@code score} nulos. */
    public record ScoDetail(UUID attemptId, String title, String completion, String success, BigDecimal score,
                            long totalSeconds) { }

    /**
     * Los módulos {@code SCO} de cada intento de la persona (los de <b>su</b> paquete, en preorden), con su registro si lo hay:
     * {@code attemptId → módulos}. El tiempo es el total más la sesión pendiente. Un intento de un paquete sin módulos con seguimiento
     * aparece con la lista vacía.
     */
    @Transactional(readOnly = true)
    public Map<UUID, List<ScoDetail>> scoDetails(UUID itemId, UUID userId) {
        Map<UUID, List<ScoDetail>> out = new LinkedHashMap<>();
        jdbc.sql("""
                SELECT a.id AS attempt_id, s.title, t.completion, t.success, t.score,
                       t.total_seconds::numeric + t.session_seconds AS seconds
                  FROM scorm_attempt a
                  LEFT JOIN scorm_sco s ON s.package_id = a.package_id AND s.kind = 'SCO'
                  LEFT JOIN scorm_track t ON t.attempt_id = a.id AND t.sco_id = s.id
                 WHERE a.item_id = :item AND a.user_id = :user
                 ORDER BY a.number, s.position, s.id""")
                .param("item", itemId).param("user", userId)
                .query((ResultSet rs) -> {
                    List<ScoDetail> scos = out.computeIfAbsent(rs.getObject("attempt_id", UUID.class), k -> new ArrayList<>());
                    String title = rs.getString("title");
                    if (title == null) return;   // el paquete no tiene módulos con seguimiento
                    scos.add(new ScoDetail(rs.getObject("attempt_id", UUID.class), title, rs.getString("completion"),
                            rs.getString("success"), rs.getBigDecimal("score"), saturated(rs.getBigDecimal("seconds"))));
                });
        return out;
    }

    /** La versión del paquete de cada intento de la persona ({@code attemptId → "1.2" | "2004"}). */
    @Transactional(readOnly = true)
    public Map<UUID, String> versionsOf(UUID itemId, UUID userId) {
        Map<UUID, String> out = new LinkedHashMap<>();
        jdbc.sql("SELECT a.id, p.version FROM scorm_attempt a JOIN scorm_package p ON p.id = a.package_id WHERE a.item_id = :item AND a.user_id = :user")
                .param("item", itemId).param("user", userId)
                .query((ResultSet rs) -> { out.put(rs.getObject(1, UUID.class), rs.getString(2)); });
        return out;
    }

    /**
     * Arma los intentos con sus módulos a partir de filas con {@code item_id}, {@code user_id} y {@link #TRACK_COLUMNS}, ordenadas por
     * actividad, persona y {@link #TRACK_ORDER}; la única lectura de la nota la usan esta tienda y el calificador. Una fila sin
     * {@code attempt_id} (persona sin intentos) se ignora.
     */
    static final class Collector {

        private record Head(UUID id, int number, Instant started, Instant last, boolean finished, List<ScoResult> scos) { }

        private final Map<UUID, Map<UUID, Map<UUID, Head>>> heads = new LinkedHashMap<>();

        void accept(ResultSet rs) throws SQLException {
            UUID attempt = rs.getObject("attempt_id", UUID.class);
            if (attempt == null) return;
            Head head = heads.computeIfAbsent(rs.getObject("item_id", UUID.class), i -> new LinkedHashMap<>())
                    .computeIfAbsent(rs.getObject("user_id", UUID.class), u -> new LinkedHashMap<>())
                    .computeIfAbsent(attempt, id -> {
                        try {
                            return new Head(id, rs.getInt("number"), instant(rs, "started_at"), instant(rs, "last_activity_at"),
                                    rs.getObject("finished_at") != null, new ArrayList<>());
                        } catch (SQLException e) {
                            throw new IllegalStateException(e);
                        }
                    });
            if (rs.getObject("sco_id") == null) return;
            boolean done = "COMPLETED".equals(rs.getString("completion")) || "PASSED".equals(rs.getString("success"));
            head.scos().add(new ScoResult(done, rs.getBigDecimal("score")));
        }

        Map<UUID, Map<UUID, List<AttemptTracks>>> result() {
            Map<UUID, Map<UUID, List<AttemptTracks>>> out = new LinkedHashMap<>();
            heads.forEach((item, byUser) -> byUser.forEach((user, byAttempt) -> out
                    .computeIfAbsent(item, i -> new LinkedHashMap<>()).computeIfAbsent(user, u -> new ArrayList<>())
                    .addAll(byAttempt.values().stream()
                            .map(h -> new AttemptTracks(h.number(), List.copyOf(h.scos()), h.id(), h.started(), h.last(), h.finished()))
                            .toList())));
            return out;
        }
    }

    // ------------------------------------------------------------------ escrituras

    /** Borra todos los intentos de la persona en la actividad (sus registros caen en cascada); devuelve cuántos. */
    public int deleteOfUser(UUID itemId, UUID userId) {
        return jdbc.sql("DELETE FROM scorm_attempt WHERE item_id = :item AND user_id = :user").param("item", itemId).param("user", userId).update();
    }

    /**
     * Intento nuevo de la persona con ese paquete, lanzado ahora ({@code last_launch_at = now}) y, si {@code finished}, ya terminado. Un
     * intento sin terminar a la vez, o el mismo número, viola {@link #OPEN_UNIQUE} / {@link #NUMBER_UNIQUE} ({@code DuplicateKeyException}).
     * El paquete tiene que ser de la misma actividad (la base no lo ata: {@code package_id} solo referencia {@code scorm_package}); si no,
     * {@link IllegalStateException} sin escribir nada.
     */
    public AttemptRow insert(UUID itemId, UUID userId, int number, UUID packageId, boolean finished, Instant now) {
        UUID id = UUID.randomUUID();
        int n = jdbc.sql("""
                INSERT INTO scorm_attempt(id, tenant_id, item_id, user_id, number, package_id, started_at, last_activity_at, finished_at, last_launch_at)
                SELECT :id, :tenant, :item, :user, :number, p.id, :now, :now, :finished, :now
                  FROM scorm_package p WHERE p.id = :pkg AND p.item_id = :item""")
                .param("id", id).param("tenant", TenantContext.require()).param("item", itemId).param("user", userId).param("number", number)
                .param("pkg", packageId).param("now", ts(now)).param("finished", finished ? ts(now) : null).update();
        if (n == 0) throw new IllegalStateException("package " + packageId + " is not of SCORM activity " + itemId);
        return new AttemptRow(id, itemId, userId, number, packageId, now, now, finished ? now : null, now);
    }

    /** Siguiente número de intento de la persona (los borrados liberan números). */
    public int nextNumber(UUID itemId, UUID userId) {
        return jdbc.sql("SELECT coalesce(max(number), 0) + 1 FROM scorm_attempt WHERE item_id = :item AND user_id = :user")
                .param("item", itemId).param("user", userId).query(Integer.class).single();
    }

    /** Un lanzamiento normal o en revisión: {@code last_launch_at = now}. */
    public void launched(UUID id, Instant now) {
        jdbc.sql("UPDATE scorm_attempt SET last_launch_at = :now WHERE id = :id").param("now", ts(now)).param("id", id).update();
    }

    /** Un guardado: {@code last_activity_at = now}. */
    public void touched(UUID id, Instant now) {
        jdbc.sql("UPDATE scorm_attempt SET last_activity_at = :now WHERE id = :id").param("now", ts(now)).param("id", id).update();
    }

    /** El intento quedó terminado ahora (solo si no lo estaba). */
    public boolean finish(UUID id, Instant now) {
        return jdbc.sql("UPDATE scorm_attempt SET finished_at = :now WHERE id = :id AND finished_at IS NULL")
                .param("now", ts(now)).param("id", id).update() > 0;
    }

    /**
     * El intento pasa a otro paquete (★ decisión 9); quien llama traslada antes sus registros. Solo a un paquete de su misma actividad: si
     * no, {@link IllegalStateException} sin tocar nada.
     */
    public void movePackage(UUID id, UUID packageId) {
        int n = jdbc.sql("""
                UPDATE scorm_attempt a SET package_id = :pkg
                 WHERE a.id = :id AND EXISTS (SELECT 1 FROM scorm_package p WHERE p.id = :pkg AND p.item_id = a.item_id)""")
                .param("pkg", packageId).param("id", id).update();
        if (n == 0) throw new IllegalStateException("attempt " + id + " cannot move to package " + packageId);
    }

    // ------------------------------------------------------------------ auxiliares

    private static AttemptRow map(ResultSet rs, int n) throws SQLException {
        return new AttemptRow(rs.getObject("id", UUID.class), rs.getObject("item_id", UUID.class), rs.getObject("user_id", UUID.class),
                rs.getInt("number"), rs.getObject("package_id", UUID.class), instant(rs, "started_at"), instant(rs, "last_activity_at"),
                instant(rs, "finished_at"), instant(rs, "last_launch_at"));
    }

    static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime t = rs.getObject(column, OffsetDateTime.class);
        return t == null ? null : t.toInstant();
    }

    /** La suma en segundos como {@code long}, saturada en {@link Long#MAX_VALUE}; nula = 0. */
    private static long saturated(BigDecimal seconds) {
        if (seconds == null) return 0L;
        return seconds.compareTo(BigDecimal.valueOf(Long.MAX_VALUE)) >= 0 ? Long.MAX_VALUE : seconds.longValue();
    }

    private static OffsetDateTime ts(Instant i) {
        return i.atOffset(ZoneOffset.UTC);
    }
}
