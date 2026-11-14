package cloud.aulasvirtuales.lms.scorm.internal;

import cloud.aulasvirtuales.lms.scorm.internal.track.Normalized;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * El seguimiento por intento y módulo ({@code scorm_track}); RLS forzada. Cada método corre en la transacción en curso; quien escribe ya
 * tiene el intento bloqueado ({@code FOR UPDATE}), que serializa los guardados de un mismo intento. El {@code cmi} es un {@code jsonb}
 * plano elemento → texto; los tiempos se suman con saturación y los números que no caben en sus columnas ({@code numeric(12,4)} el
 * puntaje bruto, mínimo y máximo; {@code numeric(8,7)} el escalado) quedan sin columna (siguen en el {@code cmi}): nunca un 500.
 */
@Component
@Transactional
public class TrackStore {

    /** Un registro. {@code completion}/{@code success}: el estado normalizado al guardar (umbrales del manifiesto incluidos). */
    public record TrackRow(UUID id, UUID attemptId, UUID scoId, String completion, String success, BigDecimal score, long totalSeconds,
                           long sessionSeconds, Map<String, String> cmi, int seq, Instant updatedAt) {

        /** Hecho: completado o aprobado (como {@code Normalized#done}). */
        public boolean done() { return "COMPLETED".equals(completion) || "PASSED".equals(success); }
    }

    private static final BigDecimal NUMERIC_12_4 = new BigDecimal("100000000");   // 10^(12-4): |x| < 10^8
    private static final BigDecimal NUMERIC_8_7 = BigDecimal.TEN;                 // 10^(8-7): |x| < 10

    private static final String SELECT = """
            SELECT id, attempt_id, sco_id, completion, success, score, total_seconds, session_seconds, cmi, seq, updated_at FROM scorm_track""";

    private final JdbcClient jdbc;
    private final ObjectMapper json;

    TrackStore(JdbcTemplate template, ObjectMapper json) {
        this.jdbc = JdbcClient.create(template);
        this.json = json;
    }

    /** Los registros del intento por módulo. */
    @Transactional(readOnly = true)
    public Map<UUID, TrackRow> ofAttempt(UUID attemptId) {
        Map<UUID, TrackRow> out = new LinkedHashMap<>();
        jdbc.sql(SELECT + " WHERE attempt_id = :a").param("a", attemptId).query(this::map).list().forEach(t -> out.put(t.scoId(), t));
        return out;
    }

    @Transactional(readOnly = true)
    public Optional<TrackRow> find(UUID attemptId, UUID scoId) {
        return jdbc.sql(SELECT + " WHERE attempt_id = :a AND sco_id = :s").param("a", attemptId).param("s", scoId).query(this::map).optional();
    }

    /**
     * Escribe el registro (lo crea si no existe) con el {@code cmi} ya fusionado, su estado normalizado, los tiempos y el {@code seq}.
     * {@code cmiJson}: el {@code cmi} en JSON compacto (ya medido por quien llama).
     */
    public void save(UUID attemptId, UUID scoId, Normalized n, long totalSeconds, long sessionSeconds, String cmiJson, int seq, Instant now) {
        jdbc.sql("""
                INSERT INTO scorm_track(id, tenant_id, attempt_id, sco_id, completion, success, score_raw, score_min, score_max, score_scaled,
                                        score, total_seconds, session_seconds, cmi, seq, started_at, updated_at)
                VALUES (:id, :tenant, :attempt, :sco, :completion, :success, :raw, :min, :max, :scaled, :score, :total, :session,
                        CAST(:cmi AS jsonb), :seq, :now, :now)
                ON CONFLICT (attempt_id, sco_id) DO UPDATE SET completion = EXCLUDED.completion, success = EXCLUDED.success,
                       score_raw = EXCLUDED.score_raw, score_min = EXCLUDED.score_min, score_max = EXCLUDED.score_max,
                       score_scaled = EXCLUDED.score_scaled, score = EXCLUDED.score, total_seconds = EXCLUDED.total_seconds,
                       session_seconds = EXCLUDED.session_seconds, cmi = EXCLUDED.cmi, seq = EXCLUDED.seq, updated_at = EXCLUDED.updated_at""")
                .param("id", UUID.randomUUID()).param("tenant", TenantContext.require()).param("attempt", attemptId).param("sco", scoId)
                .param("completion", n.completion().name()).param("success", n.success().name())
                .param("raw", fit(n.raw(), 4, NUMERIC_12_4)).param("min", fit(n.min(), 4, NUMERIC_12_4)).param("max", fit(n.max(), 4, NUMERIC_12_4))
                .param("scaled", fit(n.scaled(), 7, NUMERIC_8_7)).param("score", n.score())
                .param("total", totalSeconds).param("session", sessionSeconds).param("cmi", cmiJson).param("seq", seq)
                .param("now", now.atOffset(ZoneOffset.UTC)).update();
    }

    /**
     * Al lanzar: suma al total la sesión pendiente de cada registro del intento (una sesión que no llegó a {@code Terminate}) y la deja en
     * cero. El total se satura en el máximo de {@code bigint}.
     */
    public void foldPendingSessions(UUID attemptId) {
        jdbc.sql("""
                UPDATE scorm_track SET total_seconds = LEAST(total_seconds::numeric + session_seconds, 9223372036854775807)::bigint,
                       session_seconds = 0
                 WHERE attempt_id = :a AND session_seconds > 0""").param("a", attemptId).update();
    }

    /**
     * ★ Decisión 9: los registros del intento pasan a los módulos {@code SCO} del paquete {@code toPackage} con el mismo
     * {@code identifier}; los que no casan se descartan. Quien llama mueve después el intento de paquete.
     */
    public void moveTo(UUID attemptId, UUID toPackage) {
        jdbc.sql("""
                DELETE FROM scorm_track t
                 WHERE t.attempt_id = :a
                   AND NOT EXISTS (SELECT 1 FROM scorm_sco o JOIN scorm_sco n ON n.identifier = o.identifier
                                    WHERE o.id = t.sco_id AND n.package_id = :pkg AND n.kind = 'SCO')""")
                .param("a", attemptId).param("pkg", toPackage).update();
        jdbc.sql("""
                UPDATE scorm_track t SET sco_id = n.id
                  FROM scorm_sco o, scorm_sco n
                 WHERE t.attempt_id = :a AND o.id = t.sco_id AND n.package_id = :pkg AND n.identifier = o.identifier AND n.kind = 'SCO'""")
                .param("a", attemptId).param("pkg", toPackage).update();
    }

    /** {@code a + b} saturado en {@link Long#MAX_VALUE} (los dos no negativos). */
    static long plus(long a, long b) {
        long s = a + b;
        return s < 0 ? Long.MAX_VALUE : s;
    }

    /** El número redondeado a la escala de su columna si cabe ({@code |x| < limit}); si no, {@code null}. */
    private static BigDecimal fit(BigDecimal v, int scale, BigDecimal limit) {
        if (v == null) return null;
        BigDecimal r = v.setScale(scale, RoundingMode.HALF_UP);
        return r.abs().compareTo(limit) < 0 ? r : null;
    }

    private TrackRow map(ResultSet rs, int n) throws SQLException {
        Map<String, String> cmi = new LinkedHashMap<>();
        JsonNode node = json.readTree(rs.getString("cmi"));
        node.properties().forEach(e -> cmi.put(e.getKey(), e.getValue().isString() ? e.getValue().asString() : e.getValue().toString()));
        OffsetDateTime updated = rs.getObject("updated_at", OffsetDateTime.class);
        return new TrackRow(rs.getObject("id", UUID.class), rs.getObject("attempt_id", UUID.class), rs.getObject("sco_id", UUID.class),
                rs.getString("completion"), rs.getString("success"), rs.getBigDecimal("score"), rs.getLong("total_seconds"),
                rs.getLong("session_seconds"), cmi, rs.getInt("seq"), updated == null ? null : updated.toInstant());
    }
}
