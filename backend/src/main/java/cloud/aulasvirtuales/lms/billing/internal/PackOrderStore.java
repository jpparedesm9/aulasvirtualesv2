package cloud.aulasvirtuales.lms.billing.internal;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Pedidos de paquetes pagados con PayPal Orders ({@code tenant_pack_order}). */
@Component
public class PackOrderStore {

    public static final String CREATED = "CREATED", COMPLETED = "COMPLETED", CANCELLED = "CANCELLED";

    public record Order(UUID id, UUID tenantId, String packCode, String paypalOrderId, String status, int amountCents, UUID createdBy, Instant createdAt, Instant completedAt) { }

    private static final String COLS = "id, tenant_id, pack_code, paypal_order_id, status, amount_cents, created_by, created_at, completed_at";
    private final JdbcClient jdbc;

    PackOrderStore(JdbcTemplate template) { this.jdbc = JdbcClient.create(template); }

    private static Order map(ResultSet rs, int n) throws SQLException {
        return new Order(rs.getObject("id", UUID.class), rs.getObject("tenant_id", UUID.class), rs.getString("pack_code"), rs.getString("paypal_order_id"),
                rs.getString("status"), rs.getInt("amount_cents"), rs.getObject("created_by", UUID.class), SubscriptionStore.ts(rs, "created_at"),
                SubscriptionStore.ts(rs, "completed_at"));
    }

    @Transactional
    public void insert(Order o) {
        jdbc.sql("INSERT INTO tenant_pack_order (id, tenant_id, pack_code, paypal_order_id, status, amount_cents, created_by) VALUES (:id, :t, :p, :o, :s, :a, :by)")
                .param("id", o.id()).param("t", o.tenantId()).param("p", o.packCode()).param("o", o.paypalOrderId()).param("s", o.status()).param("a", o.amountCents())
                .param("by", o.createdBy()).update();
    }

    @Transactional(readOnly = true)
    public Optional<Order> byPayPalId(String paypalOrderId) {
        return jdbc.sql("SELECT " + COLS + " FROM tenant_pack_order WHERE paypal_order_id = :o").param("o", paypalOrderId).query(PackOrderStore::map).optional();
    }

    @Transactional(readOnly = true)
    public Optional<Order> byId(UUID id) {
        return jdbc.sql("SELECT " + COLS + " FROM tenant_pack_order WHERE id = :id").param("id", id).query(PackOrderStore::map).optional();
    }

    /** Pasa a COMPLETED una sola vez (la fila decide): {@code true} si este llamador fue quien completó. */
    @Transactional
    public boolean complete(UUID id) {
        return jdbc.sql("UPDATE tenant_pack_order SET status = 'COMPLETED', completed_at = now() WHERE id = :id AND status = 'CREATED'").param("id", id).update() == 1;
    }

    @Transactional
    public void cancel(UUID id) { jdbc.sql("UPDATE tenant_pack_order SET status = 'CANCELLED' WHERE id = :id AND status = 'CREATED'").param("id", id).update(); }
}
