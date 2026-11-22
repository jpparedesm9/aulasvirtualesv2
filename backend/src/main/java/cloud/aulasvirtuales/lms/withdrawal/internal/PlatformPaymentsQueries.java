package cloud.aulasvirtuales.lms.withdrawal.internal;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Class: PlatformPaymentsQueries
 *
 * Lecturas del portal entre instituciones sobre tablas globales sin RLS (spec C §5 «Pagos»): un movimiento por cobro de plan o de
 * membresía, por reembolso (manual de A, de un cobro tardío de cualquier tipo, que nunca entra en el libro mayor, o REFUND/REVERSAL del
 * libro mayor de B) y por retiro pagado. El importe lleva el signo de la
 * caja de la plataforma: cobros +, reembolsos −, retiros −neto (la comisión, aparte). Solo lectura; no toca datos de destino.
 *
 * Límite conocido (C7): los reembolsos parciales adicionales de B que se registran a mano como ADJUSTMENT no aparecen como REFUND
 * aquí, así que los totales de reembolsos los subestiman; el libro mayor de la institución sí los muestra.
 */
@Component
public class PlatformPaymentsQueries {

    /**
     * Un movimiento. {@code reference}: la venta de PayPal o, sin ella, la referencia del proveedor ({@code external_ref}: la transacción
     * de PagoPlux). {@code provider}: {@code PAYPAL} o {@code PAGOPLUX}, el del pago (un REFUND del libro mayor lleva el de su pago); nulo
     * en los retiros, que no son cobros de ningún procesador (y en un REFUND huérfano sin pago).
     */
    public record PaymentRow(String type, UUID id, UUID tenantId, String tenantSlug, Instant at, long amountCents, Long commissionCents,
                             String reference, String status, String provider) { }

    public record Totals(long platformPlanCents, long addonPackCents, long membershipCents, long refundCents, long withdrawalCents, long commissionCents,
                         long cashFlowCents) { }

    public record LedgerRow(UUID id, String kind, long amountCents, Instant availableAt, Instant createdAt, UUID paymentId, UUID withdrawalId,
                            String note) { }

    /**
     * Una baja pedida que aún no se confirmó en PayPal ({@code MEMBERSHIP} o {@code PLAN}) o un cobro tardío sin reembolsar ({@code LATE_CHARGE},
     * con {@code origin} nulo). {@code ageHours} son las horas enteras desde que se pidió o se cobró.
     */
    public record PendingCancellation(String kind, UUID tenantId, String tenantName, UUID subscriptionId, Instant requestedAt, String origin, long ageHours) { }

    /** Tope de filas de la lista de bajas pendientes: es una cola de trabajo, no un historial. */
    private static final int PENDING_CANCELLATIONS_CAP = 500;

    /** Nota: {@code COMMISSION_REFUND} no genera fila REFUND (solo resta del total de comisión), así que el filtro REFUND no la incluye, a propósito. */
    private static final String MOVEMENTS = """
            SELECT b.id, b.tenant_id, b.kind AS type, b.paid_at AS moved_at, b.amount_cents::bigint AS amount_cents, NULL::bigint AS commission_cents,
                   COALESCE(b.paypal_sale_id, b.external_ref) AS reference, b.status, b.provider
              FROM billing_payment b
            UNION ALL
            SELECT b.id, b.tenant_id, 'REFUND', b.refunded_at, -b.amount_cents::bigint, NULL::bigint, COALESCE(b.paypal_sale_id, b.external_ref), 'REFUNDED',
                   b.provider
              FROM billing_payment b WHERE (b.kind IN ('PLATFORM_PLAN','ADDON_PACK') OR b.late_charge) AND b.refunded_at IS NOT NULL
            UNION ALL
            SELECT l.id, l.tenant_id, 'REFUND', l.created_at, l.amount_cents, NULL::bigint, COALESCE(p.paypal_sale_id, p.external_ref), l.kind, p.provider
              FROM ledger_entry l LEFT JOIN billing_payment p ON p.id = l.payment_id WHERE l.kind IN ('REFUND','REVERSAL')
            UNION ALL
            SELECT w.id, w.tenant_id, 'WITHDRAWAL', w.paid_at, -w.net_cents, w.commission_cents, w.paid_reference, w.status, NULL::text
              FROM withdrawal w WHERE w.status = 'PAID'""";

    /** Con espacio inicial explícito: el bloque de texto recorta la sangría común y pegaría el WHERE al alias anterior. */
    private static final String FILTER = " " + """
            WHERE (:type::text IS NULL OR m.type = :type) AND (:t::uuid IS NULL OR m.tenant_id = :t)
              AND (:from::timestamptz IS NULL OR m.moved_at >= :from) AND (:to::timestamptz IS NULL OR m.moved_at < :to)
              AND (:provider::text IS NULL OR m.provider = :provider)""";

    private final JdbcClient jdbc;

    PlatformPaymentsQueries(JdbcTemplate template) { this.jdbc = JdbcClient.create(template); }

    @Transactional(readOnly = true)
    /** {@code provider} nulo = todos; con proveedor, solo sus movimientos (los retiros, sin proveedor, quedan fuera). */
    public List<PaymentRow> page(String type, UUID tenantId, Instant from, Instant to, String provider, int page, int size) {
        return jdbc.sql("SELECT m.*, tn.slug FROM (" + MOVEMENTS + ") m JOIN tenant tn ON tn.id = m.tenant_id" + FILTER
                        + " ORDER BY m.moved_at DESC, m.id OFFSET :off LIMIT :size")
                .param("type", type).param("t", tenantId).param("from", WithdrawalStore.odt(from)).param("to", WithdrawalStore.odt(to))
                .param("provider", provider).param("off", (long) page * size).param("size", size)
                .query((rs, n) -> new PaymentRow(rs.getString("type"), rs.getObject("id", UUID.class), rs.getObject("tenant_id", UUID.class),
                        rs.getString("slug"), WithdrawalStore.ts(rs, "moved_at"), rs.getLong("amount_cents"), rs.getObject("commission_cents", Long.class),
                        rs.getString("reference"), rs.getString("status"), rs.getString("provider"))).list();
    }

    @Transactional(readOnly = true)
    public Totals totals(String type, UUID tenantId, Instant from, Instant to, String provider) {
        return jdbc.sql("""
                SELECT coalesce(sum(m.amount_cents) FILTER (WHERE m.type = 'PLATFORM_PLAN'), 0)::bigint AS plans,
                       coalesce(sum(m.amount_cents) FILTER (WHERE m.type = 'ADDON_PACK'), 0)::bigint AS packs,
                       coalesce(sum(m.amount_cents) FILTER (WHERE m.type = 'MEMBERSHIP'), 0)::bigint AS memberships,
                       coalesce(sum(m.amount_cents) FILTER (WHERE m.type = 'REFUND'), 0)::bigint AS refunds,
                       coalesce(sum(m.amount_cents) FILTER (WHERE m.type = 'WITHDRAWAL'), 0)::bigint AS withdrawals,
                       coalesce(sum(m.commission_cents), 0)::bigint AS commissions,
                       coalesce(sum(m.amount_cents), 0)::bigint AS cash
                  FROM (%s) m%s""".formatted(MOVEMENTS, FILTER))
                .param("type", type).param("t", tenantId).param("from", WithdrawalStore.odt(from)).param("to", WithdrawalStore.odt(to)).param("provider", provider)
                .query((rs, n) -> new Totals(rs.getLong("plans"), rs.getLong("packs"), rs.getLong("memberships"), rs.getLong("refunds"),
                        rs.getLong("withdrawals"), rs.getLong("commissions") + saleCommission(type, tenantId, from, to, provider), rs.getLong("cash"))).single();
    }

    /**
     * Comisión de ventas del rango en positivo: {@code Σ SALE_COMMISSION − Σ COMMISSION_REFUND}. La comisión de cada venta se asigna al
     * instante del cobro (como la fila de la venta) y la devuelta al del reembolso (como su fila REFUND). Solo cuenta sin filtro de tipo o con
     * el de membresías, que es de donde sale. Los retiros antiguos que cobraron comisión al retirar siguen sumando por su fila de retiro.
     * Con {@code provider}, solo la de los pagos de ese proveedor.
     */
    private long saleCommission(String type, UUID tenantId, Instant from, Instant to, String provider) {
        if (type != null && !"MEMBERSHIP".equals(type)) return 0;
        return jdbc.sql("""
                SELECT coalesce(-sum(l.amount_cents), 0)::bigint
                  FROM ledger_entry l LEFT JOIN billing_payment p ON p.id = l.payment_id
                 WHERE l.kind IN ('SALE_COMMISSION','COMMISSION_REFUND') AND (:t::uuid IS NULL OR l.tenant_id = :t)
                   AND (:provider::text IS NULL OR p.provider = :provider)
                   AND (:from::timestamptz IS NULL OR coalesce(CASE WHEN l.kind = 'SALE_COMMISSION' THEN p.paid_at END, l.created_at) >= :from)
                   AND (:to::timestamptz IS NULL OR coalesce(CASE WHEN l.kind = 'SALE_COMMISSION' THEN p.paid_at END, l.created_at) < :to)""")
                .param("t", tenantId).param("from", WithdrawalStore.odt(from)).param("to", WithdrawalStore.odt(to)).param("provider", provider)
                .query(Long.class).single();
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

    /**
     * Bajas pedidas sin confirmar y cobros tardíos aún sin reembolsar, la más antigua primero. Los predicados replican los de
     * {@code MemberSubscriptionStore.pendingCancels}, {@code SubscriptionStore.pendingCancels} y {@code PaymentStore.lateChargesToRefund}.
     */
    @Transactional(readOnly = true)
    public List<PendingCancellation> pendingCancellations() {
        return jdbc.sql("""
                SELECT p.kind, p.tenant_id, tn.name AS tenant_name, p.subscription_id, p.requested_at, p.origin,
                       floor(extract(epoch FROM (now() - p.requested_at)) / 3600)::bigint AS age_hours
                  FROM (
                    SELECT 'MEMBERSHIP' AS kind, s.tenant_id, s.id AS subscription_id, s.cancel_requested_at AS requested_at, s.cancel_origin AS origin
                      FROM member_subscription s
                     WHERE s.status IN ('PENDING','ACTIVE','PAST_DUE','EXPIRED') AND s.source = 'PAYPAL' AND s.paypal_subscription_id IS NOT NULL
                       AND s.cancel_requested_at IS NOT NULL AND s.cancel_confirmed_at IS NULL
                    UNION ALL
                    SELECT 'PLAN', s.tenant_id, s.id, s.cancel_requested_at, s.cancel_origin
                      FROM tenant_subscription s
                     WHERE s.status IN ('PENDING','ACTIVE','PAST_DUE') AND s.source = 'PAYPAL' AND s.paypal_subscription_id IS NOT NULL
                       AND s.cancel_requested_at IS NOT NULL AND s.cancel_confirmed_at IS NULL
                    UNION ALL
                    SELECT 'LATE_CHARGE', b.tenant_id, coalesce(b.member_subscription_id, b.subscription_id), b.paid_at, NULL
                      FROM billing_payment b
                     WHERE b.late_charge AND b.status = 'COMPLETED' AND b.paypal_sale_id IS NOT NULL
                  ) p JOIN tenant tn ON tn.id = p.tenant_id
                 ORDER BY p.requested_at, p.subscription_id LIMIT :cap""")
                .param("cap", PENDING_CANCELLATIONS_CAP)
                .query((rs, n) -> new PendingCancellation(rs.getString("kind"), rs.getObject("tenant_id", UUID.class), rs.getString("tenant_name"),
                        rs.getObject("subscription_id", UUID.class), WithdrawalStore.ts(rs, "requested_at"), rs.getString("origin"),
                        rs.getLong("age_hours"))).list();
    }
}
