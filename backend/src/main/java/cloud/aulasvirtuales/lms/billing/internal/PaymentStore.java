package cloud.aulasvirtuales.lms.billing.internal;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Pagos recibidos ({@code billing_payment}, tabla global). */
@Component
public class PaymentStore {

    public record Payment(UUID id, UUID tenantId, UUID subscriptionId, String kind, int amountCents, String paypalSaleId, String status, Instant paidAt, Instant refundedAt) { }

    private static final String COLS = "id, tenant_id, subscription_id, kind, amount_cents, paypal_sale_id, status, paid_at, refunded_at";
    private final JdbcClient jdbc;

    PaymentStore(JdbcTemplate template) { this.jdbc = JdbcClient.create(template); }

    static Payment map(ResultSet rs, int n) throws SQLException {
        return new Payment(rs.getObject("id", UUID.class), rs.getObject("tenant_id", UUID.class), rs.getObject("subscription_id", UUID.class), rs.getString("kind"),
                rs.getInt("amount_cents"), rs.getString("paypal_sale_id"), rs.getString("status"), SubscriptionStore.ts(rs, "paid_at"), SubscriptionStore.ts(rs, "refunded_at"));
    }

    /** {@code true} si se insertó ahora; un mismo paypal_sale_id nunca entra dos veces (Review Focus 2). */
    @Transactional
    public boolean insertIfAbsent(Payment p) {
        return jdbc.sql("""
                INSERT INTO billing_payment (id, tenant_id, subscription_id, kind, amount_cents, paypal_sale_id, status, paid_at)
                VALUES (:id, :tenant, :sub, :kind, :amount, :sale, :status, :paid) ON CONFLICT (paypal_sale_id) DO NOTHING""")
                .param("id", p.id()).param("tenant", p.tenantId()).param("sub", p.subscriptionId()).param("kind", p.kind()).param("amount", p.amountCents())
                .param("sale", p.paypalSaleId()).param("status", p.status()).param("paid", SubscriptionStore.odt(p.paidAt())).update() == 1;
    }

    @Transactional(readOnly = true)
    public List<Payment> ofTenant(UUID tenantId, int limit) {
        return jdbc.sql("SELECT " + COLS + " FROM billing_payment WHERE tenant_id = :t ORDER BY paid_at DESC LIMIT :l").param("t", tenantId).param("l", limit).query(PaymentStore::map).list();
    }

    @Transactional(readOnly = true)
    public List<Payment> page(Instant from, Instant to, UUID tenantId, int page, int size) {
        return jdbc.sql("""
                SELECT %s FROM billing_payment WHERE (:from::timestamptz IS NULL OR paid_at >= :from) AND (:to::timestamptz IS NULL OR paid_at < :to)
                   AND (:t::uuid IS NULL OR tenant_id = :t) ORDER BY paid_at DESC OFFSET :off LIMIT :size""".formatted(COLS))
                .param("from", SubscriptionStore.odt(from)).param("to", SubscriptionStore.odt(to)).param("t", tenantId).param("off", page * size).param("size", size)
                .query(PaymentStore::map).list();
    }

    @Transactional(readOnly = true)
    public Optional<Payment> byId(UUID id) {
        return jdbc.sql("SELECT " + COLS + " FROM billing_payment WHERE id = :id").param("id", id).query(PaymentStore::map).optional();
    }

    @Transactional(readOnly = true)
    public Optional<Payment> bySaleId(String saleId) {
        return jdbc.sql("SELECT " + COLS + " FROM billing_payment WHERE paypal_sale_id = :s").param("s", saleId).query(PaymentStore::map).optional();
    }

    @Transactional
    public boolean markRefunded(UUID id) {
        return jdbc.sql("UPDATE billing_payment SET status = 'REFUNDED', refunded_at = now() WHERE id = :id AND status = 'COMPLETED'").param("id", id).update() == 1;
    }
}
