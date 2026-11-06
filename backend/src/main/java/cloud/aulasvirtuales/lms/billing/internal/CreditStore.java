package cloud.aulasvirtuales.lms.billing.internal;

import cloud.aulasvirtuales.lms.billing.CreditKind;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Paquetes comprados o regalados ({@code tenant_credit}); el saldo es la suma menos lo cargado en {@code tenant_usage_month}. */
@Component
public class CreditStore {

    public record Credit(UUID id, UUID tenantId, CreditKind kind, int units, String source, String reference, String note, UUID createdBy, Instant createdAt) { }

    private static final String COLS = "id, tenant_id, kind, units, source, reference, note, created_by, created_at";
    private final JdbcClient jdbc;
    private final UsageStore usage;

    CreditStore(JdbcTemplate template, UsageStore usage) {
        this.jdbc = JdbcClient.create(template);
        this.usage = usage;
    }

    private static Credit map(ResultSet rs, int n) throws SQLException {
        return new Credit(rs.getObject("id", UUID.class), rs.getObject("tenant_id", UUID.class), CreditKind.valueOf(rs.getString("kind")), rs.getInt("units"),
                rs.getString("source"), rs.getString("reference"), rs.getString("note"), rs.getObject("created_by", UUID.class), SubscriptionStore.ts(rs, "created_at"));
    }

    @Transactional
    public void insert(Credit c) {
        jdbc.sql("INSERT INTO tenant_credit (id, tenant_id, kind, units, source, reference, note, created_by) VALUES (:id, :t, :k, :u, :s, :r, :n, :by)")
                .param("id", c.id()).param("t", c.tenantId()).param("k", c.kind().name()).param("u", c.units()).param("s", c.source()).param("r", c.reference())
                .param("n", c.note()).param("by", c.createdBy()).update();
    }

    @Transactional(readOnly = true)
    public List<Credit> of(UUID tenantId) {
        return jdbc.sql("SELECT " + COLS + " FROM tenant_credit WHERE tenant_id = :t ORDER BY created_at DESC").param("t", tenantId).query(CreditStore::map).list();
    }

    @Transactional(readOnly = true)
    public long granted(UUID tenantId, CreditKind kind) {
        return jdbc.sql("SELECT coalesce(sum(units), 0) FROM tenant_credit WHERE tenant_id = :t AND kind = :k").param("t", tenantId).param("k", kind.name())
                .query(Long.class).single();
    }

    /** Saldo que queda: concedido menos lo cargado a paquetes en todos los meses. */
    @Transactional(readOnly = true)
    public long balance(UUID tenantId, CreditKind kind) {
        return Math.max(0, granted(tenantId, kind) - usage.consumedFromCredits(tenantId, creditsColumn(kind)));
    }

    static String usageColumn(CreditKind kind) {
        return switch (kind) { case AI -> "ai_calls"; case MEETING -> "meeting_minutes"; case RECORDING -> "recording_minutes"; };
    }

    static String creditsColumn(CreditKind kind) {
        return switch (kind) { case AI -> "ai_from_credits"; case MEETING -> "meeting_from_credits"; case RECORDING -> "recording_from_credits"; };
    }
}
