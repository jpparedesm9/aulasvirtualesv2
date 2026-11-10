package cloud.aulasvirtuales.lms.withdrawal.internal;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Lecturas del portal entre instituciones sobre tablas globales sin RLS (spec C §5 «Pagos»): un movimiento por cobro de plan o de
 * membresía, por reembolso (manual de A o REFUND/REVERSAL del libro mayor de B) y por retiro pagado. El importe lleva el signo de la
 * caja de la plataforma: cobros +, reembolsos −, retiros −neto (la comisión, aparte). Solo lectura; no toca datos de destino.
 *
 * <p>Límite conocido (C7): los reembolsos parciales adicionales de B que se registran a mano como ADJUSTMENT no aparecen como REFUND
 * aquí, así que los totales de reembolsos los subestiman; el libro mayor de la institución sí los muestra.
 */
@Component
public class PlatformPaymentsQueries {

    public record PaymentRow(String type, UUID id, UUID tenantId, String tenantSlug, Instant at, long amountCents, Long commissionCents,
                             String reference, String status) { }

    public record Totals(long platformPlanCents, long addonPackCents, long membershipCents, long refundCents, long withdrawalCents, long commissionCents,
                         long cashFlowCents) { }

    public record LedgerRow(UUID id, String kind, long amountCents, Instant availableAt, Instant createdAt, UUID paymentId, UUID withdrawalId,
                            String note) { }

    /** Nota: {@code COMMISSION_REFUND} no genera fila REFUND (solo resta del total de comisión), así que el filtro REFUND no la incluye, a propósito. */
    private static final String MOVEMENTS = """
            SELECT b.id, b.tenant_id, b.kind AS type, b.paid_at AS moved_at, b.amount_cents::bigint AS amount_cents, NULL::bigint AS commission_cents,
                   b.paypal_sale_id AS reference, b.status
              FROM billing_payment b
            UNION ALL
            SELECT b.id, b.tenant_id, 'REFUND', b.refunded_at, -b.amount_cents::bigint, NULL::bigint, b.paypal_sale_id, 'REFUNDED'
              FROM billing_payment b WHERE b.kind IN ('PLATFORM_PLAN','ADDON_PACK') AND b.refunded_at IS NOT NULL
            UNION ALL
            SELECT l.id, l.tenant_id, 'REFUND', l.created_at, l.amount_cents, NULL::bigint, p.paypal_sale_id, l.kind
              FROM ledger_entry l LEFT JOIN billing_payment p ON p.id = l.payment_id WHERE l.kind IN ('REFUND','REVERSAL')
            UNION ALL
            SELECT w.id, w.tenant_id, 'WITHDRAWAL', w.paid_at, -w.net_cents, w.commission_cents, w.paid_reference, w.status
              FROM withdrawal w WHERE w.status = 'PAID'""";

    /** Con espacio inicial explícito: el bloque de texto recorta la sangría común y pegaría el WHERE al alias anterior. */
    private static final String FILTER = " " + """
            WHERE (:type::text IS NULL OR m.type = :type) AND (:t::uuid IS NULL OR m.tenant_id = :t)
              AND (:from::timestamptz IS NULL OR m.moved_at >= :from) AND (:to::timestamptz IS NULL OR m.moved_at < :to)""";

    private final JdbcClient jdbc;

    PlatformPaymentsQueries(JdbcTemplate template) { this.jdbc = JdbcClient.create(template); }

    @Transactional(readOnly = true)
    public List<PaymentRow> page(String type, UUID tenantId, Instant from, Instant to, int page, int size) {
        return jdbc.sql("SELECT m.*, tn.slug FROM (" + MOVEMENTS + ") m JOIN tenant tn ON tn.id = m.tenant_id" + FILTER
                        + " ORDER BY m.moved_at DESC, m.id OFFSET :off LIMIT :size")
                .param("type", type).param("t", tenantId).param("from", WithdrawalStore.odt(from)).param("to", WithdrawalStore.odt(to))
                .param("off", (long) page * size).param("size", size)
                .query((rs, n) -> new PaymentRow(rs.getString("type"), rs.getObject("id", UUID.class), rs.getObject("tenant_id", UUID.class),
                        rs.getString("slug"), WithdrawalStore.ts(rs, "moved_at"), rs.getLong("amount_cents"), rs.getObject("commission_cents", Long.class),
                        rs.getString("reference"), rs.getString("status"))).list();
    }

    @Transactional(readOnly = true)
    public Totals totals(String type, UUID tenantId, Instant from, Instant to) {
        return jdbc.sql("""
                SELECT coalesce(sum(m.amount_cents) FILTER (WHERE m.type = 'PLATFORM_PLAN'), 0)::bigint AS plans,
                       coalesce(sum(m.amount_cents) FILTER (WHERE m.type = 'ADDON_PACK'), 0)::bigint AS packs,
                       coalesce(sum(m.amount_cents) FILTER (WHERE m.type = 'MEMBERSHIP'), 0)::bigint AS memberships,
                       coalesce(sum(m.amount_cents) FILTER (WHERE m.type = 'REFUND'), 0)::bigint AS refunds,
                       coalesce(sum(m.amount_cents) FILTER (WHERE m.type = 'WITHDRAWAL'), 0)::bigint AS withdrawals,
                       coalesce(sum(m.commission_cents), 0)::bigint AS commissions,
                       coalesce(sum(m.amount_cents), 0)::bigint AS cash
                  FROM (%s) m%s""".formatted(MOVEMENTS, FILTER))
                .param("type", type).param("t", tenantId).param("from", WithdrawalStore.odt(from)).param("to", WithdrawalStore.odt(to))
                .query((rs, n) -> new Totals(rs.getLong("plans"), rs.getLong("packs"), rs.getLong("memberships"), rs.getLong("refunds"),
                        rs.getLong("withdrawals"), rs.getLong("commissions") + saleCommission(type, tenantId, from, to), rs.getLong("cash"))).single();
    }

    /**
     * Comisión de ventas del rango en positivo: {@code Σ SALE_COMMISSION − Σ COMMISSION_REFUND}. La comisión de cada venta se asigna al
     * instante del cobro (como la fila de la venta) y la devuelta al del reembolso (como su fila REFUND). Solo cuenta sin filtro de tipo o con
     * el de membresías, que es de donde sale. Los retiros antiguos que cobraron comisión al retirar siguen sumando por su fila de retiro.
     */
    private long saleCommission(String type, UUID tenantId, Instant from, Instant to) {
        if (type != null && !"MEMBERSHIP".equals(type)) return 0;
        return jdbc.sql("""
                SELECT coalesce(-sum(l.amount_cents), 0)::bigint
                  FROM ledger_entry l LEFT JOIN billing_payment p ON p.id = l.payment_id
                 WHERE l.kind IN ('SALE_COMMISSION','COMMISSION_REFUND') AND (:t::uuid IS NULL OR l.tenant_id = :t)
                   AND (:from::timestamptz IS NULL OR coalesce(CASE WHEN l.kind = 'SALE_COMMISSION' THEN p.paid_at END, l.created_at) >= :from)
                   AND (:to::timestamptz IS NULL OR coalesce(CASE WHEN l.kind = 'SALE_COMMISSION' THEN p.paid_at END, l.created_at) < :to)""")
                .param("t", tenantId).param("from", WithdrawalStore.odt(from)).param("to", WithdrawalStore.odt(to)).query(Long.class).single();
    }

    @Transactional(readOnly = true)
    public List<LedgerRow> ledger(UUID tenantId, int page, int size) {
        return jdbc.sql("""
                SELECT id, kind, amount_cents, available_at, created_at, payment_id, withdrawal_id, note FROM ledger_entry
                 WHERE tenant_id = :t ORDER BY created_at DESC, id OFFSET :off LIMIT :size""")
                .param("t", tenantId).param("off", (long) page * size).param("size", size)
                .query((rs, n) -> new LedgerRow(rs.getObject("id", UUID.class), rs.getString("kind"), rs.getLong("amount_cents"),
                        WithdrawalStore.ts(rs, "available_at"), WithdrawalStore.ts(rs, "created_at"), rs.getObject("payment_id", UUID.class),
                        rs.getObject("withdrawal_id", UUID.class), rs.getString("note"))).list();
    }
}
