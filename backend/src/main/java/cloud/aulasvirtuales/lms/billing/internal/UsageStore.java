package cloud.aulasvirtuales.lms.billing.internal;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Uso por institución y mes calendario UTC ({@code tenant_usage_month}, tabla global sin RLS). */
@Component
public class UsageStore {

    public record Usage(long aiCalls, long aiFromCredits, long meetingMinutes, long meetingFromCredits, long recordingMinutes, long recordingFromCredits,
                        long transcriptionSeconds) {
        public static final Usage ZERO = new Usage(0, 0, 0, 0, 0, 0, 0);
    }

    private final JdbcClient jdbc;

    UsageStore(JdbcTemplate template) { this.jdbc = JdbcClient.create(template); }

    public static LocalDate currentMonth() { return LocalDate.now(ZoneOffset.UTC).withDayOfMonth(1); }

    private static Usage map(ResultSet rs, int n) throws SQLException {
        return new Usage(rs.getLong("ai_calls"), rs.getLong("ai_from_credits"), rs.getLong("meeting_minutes"), rs.getLong("meeting_from_credits"),
                rs.getLong("recording_minutes"), rs.getLong("recording_from_credits"), rs.getLong("transcription_seconds"));
    }

    private static final String COLS = "ai_calls, ai_from_credits, meeting_minutes, meeting_from_credits, recording_minutes, recording_from_credits, transcription_seconds";

    @Transactional(readOnly = true)
    public Usage of(UUID tenantId, LocalDate month) {
        return jdbc.sql("SELECT " + COLS + " FROM tenant_usage_month WHERE tenant_id = :t AND month = :m").param("t", tenantId).param("m", month)
                .query(UsageStore::map).optional().orElse(Usage.ZERO);
    }

    /** Crea la fila del mes si falta y la bloquea hasta el fin de la transacción (exige transacción). */
    @Transactional(propagation = Propagation.MANDATORY)
    public Usage lockForUpdate(UUID tenantId, LocalDate month) {
        jdbc.sql("INSERT INTO tenant_usage_month (tenant_id, month) VALUES (:t, :m) ON CONFLICT (tenant_id, month) DO NOTHING").param("t", tenantId).param("m", month).update();
        return jdbc.sql("SELECT " + COLS + " FROM tenant_usage_month WHERE tenant_id = :t AND month = :m FOR UPDATE").param("t", tenantId).param("m", month)
                .query(UsageStore::map).single();
    }

    /** {@code column} ∈ ai_calls | meeting_minutes | recording_minutes (con su *_from_credits) | transcription_seconds (sin créditos). */
    @Transactional(propagation = Propagation.MANDATORY)
    public void add(UUID tenantId, LocalDate month, String column, long units, long fromCredits) {
        String credits = switch (column) {
            case "ai_calls" -> "ai_from_credits";
            case "meeting_minutes" -> "meeting_from_credits";
            case "recording_minutes" -> "recording_from_credits";
            case "transcription_seconds" -> null;
            default -> throw new IllegalArgumentException(column);
        };
        String sql = "UPDATE tenant_usage_month SET " + column + " = " + column + " + :u"
                + (credits == null ? "" : ", " + credits + " = " + credits + " + :fc") + ", updated_at = now() WHERE tenant_id = :t AND month = :m";
        var spec = jdbc.sql(sql).param("u", units).param("t", tenantId).param("m", month);
        if (credits != null) spec = spec.param("fc", fromCredits);
        spec.update();
    }

    /** Total cargado a paquetes de un tipo en todos los meses (para el saldo de créditos). */
    @Transactional(readOnly = true)
    public long consumedFromCredits(UUID tenantId, String creditsColumn) {
        return Optional.ofNullable(jdbc.sql("SELECT coalesce(sum(" + creditsColumn + "), 0) FROM tenant_usage_month WHERE tenant_id = :t").param("t", tenantId)
                .query(Long.class).single()).orElse(0L);
    }
}
