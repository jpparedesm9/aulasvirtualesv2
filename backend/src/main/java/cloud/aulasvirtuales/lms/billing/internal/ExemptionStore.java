package cloud.aulasvirtuales.lms.billing.internal;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Instituciones exentas de cobros ({@code billing_exemption}, ADR-0103): tabla global sin RLS. */
@Component
public class ExemptionStore {

    public record Exemption(UUID tenantId, String note, UUID createdBy, Instant createdAt) { }

    private final JdbcClient jdbc;

    ExemptionStore(JdbcTemplate template) { this.jdbc = JdbcClient.create(template); }

    private static Exemption map(ResultSet rs, int n) throws SQLException {
        return new Exemption(rs.getObject("tenant_id", UUID.class), rs.getString("note"), rs.getObject("created_by", UUID.class), SubscriptionStore.ts(rs, "created_at"));
    }

    @Transactional(readOnly = true)
    public Optional<Exemption> of(UUID tenantId) {
        return jdbc.sql("SELECT tenant_id, note, created_by, created_at FROM billing_exemption WHERE tenant_id = :t").param("t", tenantId).query(ExemptionStore::map).optional();
    }

    @Transactional(readOnly = true)
    public boolean isExempt(UUID tenantId) { return of(tenantId).isPresent(); }

    @Transactional(readOnly = true)
    public Set<UUID> exemptAmong(List<UUID> tenantIds) {
        if (tenantIds.isEmpty()) return Set.of();
        return jdbc.sql("SELECT tenant_id FROM billing_exemption WHERE tenant_id IN (:ids)").param("ids", tenantIds).query(UUID.class).list()
                .stream().collect(Collectors.toSet());
    }

    @Transactional
    public void set(UUID tenantId, String note, UUID actor) {
        jdbc.sql("INSERT INTO billing_exemption (tenant_id, note, created_by) VALUES (:t, :n, :by) ON CONFLICT (tenant_id) DO UPDATE SET note = :n")
                .param("t", tenantId).param("n", note).param("by", actor).update();
    }

    @Transactional
    public boolean clear(UUID tenantId) { return jdbc.sql("DELETE FROM billing_exemption WHERE tenant_id = :t").param("t", tenantId).update() == 1; }
}
