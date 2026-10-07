package cloud.aulasvirtuales.lms.backup.internal;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Política de respaldos automáticos de la institución (≈ «copias de seguridad automatizadas» de Moodle). */
@Service
public class BackupPolicyService {

    public record Policy(boolean enabled, int intervalHours, int keepLast, boolean includeFiles, Instant nextRunAt) {
        static Policy defaults() { return new Policy(false, 24, 7, false, null); }
    }
    public record Due(int keepLast, boolean includeFiles) { }

    private final JdbcTemplate jdbc;

    public BackupPolicyService(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    @Transactional(readOnly = true)
    public Policy get() {
        List<Policy> rows = jdbc.query("SELECT enabled, interval_hours, keep_last, include_files, next_run_at FROM backup_policy",
                (rs, i) -> new Policy(rs.getBoolean(1), rs.getInt(2), rs.getInt(3), rs.getBoolean(4),
                        rs.getTimestamp(5) == null ? null : rs.getTimestamp(5).toInstant()));
        return rows.isEmpty() ? Policy.defaults() : rows.get(0);
    }

    @Transactional
    public Policy put(boolean enabled, int intervalHours, int keepLast, boolean includeFiles) {
        if (intervalHours < 1 || intervalHours > 720 || keepLast < 1 || keepLast > 100) throw new DomainException(ErrorCode.VALIDATION);
        // Al activarla (o cambiar el intervalo) la primera ejecución es inmediata; al desactivarla se limpia la fecha.
        jdbc.update("""
                INSERT INTO backup_policy(tenant_id, enabled, interval_hours, keep_last, include_files, next_run_at)
                VALUES (?, ?, ?, ?, ?, CASE WHEN ? THEN now() END)
                ON CONFLICT (tenant_id) DO UPDATE SET enabled = EXCLUDED.enabled, interval_hours = EXCLUDED.interval_hours,
                  keep_last = EXCLUDED.keep_last, include_files = EXCLUDED.include_files, updated_at = now(),
                  next_run_at = CASE WHEN NOT EXCLUDED.enabled THEN NULL
                                     WHEN backup_policy.enabled THEN backup_policy.next_run_at ELSE now() END""",
                TenantContext.require(), enabled, intervalHours, keepLast, includeFiles, enabled);
        return get();
    }

    /** Reclama atómicamente la ejecución pendiente (si la hay) y reprograma la siguiente: seguro con varias instancias. */
    @Transactional
    public Optional<Due> claimDue() {
        List<Map<String, Object>> rows = jdbc.queryForList("""
                UPDATE backup_policy SET next_run_at = now() + make_interval(hours => interval_hours)
                WHERE enabled AND (next_run_at IS NULL OR next_run_at <= now())
                RETURNING keep_last, include_files""");
        if (rows.isEmpty()) return Optional.empty();
        return Optional.of(new Due((Integer) rows.get(0).get("keep_last"), (Boolean) rows.get(0).get("include_files")));
    }
}
