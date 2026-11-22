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
 * Cross-institution portal reads over global tables without RLS (spec C §5 «Payments»): one movement per plan or membership charge, per
 * refund (manual from A, of a late charge of any type, which never enters the ledger, or REFUND/REVERSAL from B's ledger) and per paid
 * withdrawal. The amount carries the sign of the platform's cash: charges +, refunds −, withdrawals −net (the commission, separate).
 * Read-only; it does not touch destination data.
 *
 * Known limit (C7): the additional partial refunds of B that are recorded by hand as ADJUSTMENT do not appear as REFUND here, so the refund
 * totals underestimate them; the institution's ledger does show them.
 */
@Component
public class PlatformPaymentsQueries {

    /**
     * A movement. {@code reference}: the PayPal sale or, without one, the provider's reference ({@code external_ref}: the PagoPlux
     * transaction). {@code provider}: {@code PAYPAL} or {@code PAGOPLUX}, that of the payment (a ledger REFUND carries that of its
     * payment); null on withdrawals, which are not charges of any processor (and on an orphan REFUND without a payment).
     */
    public record PaymentRow(String type, UUID id, UUID tenantId, String tenantSlug, Instant at, long amountCents, Long commissionCents,
                             String reference, String status, String provider) { }

    public record Totals(long platformPlanCents, long addonPackCents, long membershipCents, long refundCents, long withdrawalCents, long commissionCents,
                         long cashFlowCents) { }

    public record LedgerRow(UUID id, String kind, long amountCents, Instant availableAt, Instant createdAt, UUID paymentId, UUID withdrawalId,
                            String note) { }

    /**
     * A requested cancellation not yet confirmed in PayPal ({@code MEMBERSHIP} or {@code PLAN}) or a late charge not yet refunded
     * ({@code LATE_CHARGE}, with a null {@code origin}). {@code ageHours} is the whole hours since it was requested or charged.
     */
    public record PendingCancellation(String kind, UUID tenantId, String tenantName, UUID subscriptionId, Instant requestedAt, String origin, long ageHours) { }

    /** Cap on the rows of the pending-cancellations list: it is a work queue, not a history. */
    private static final int PENDING_CANCELLATIONS_CAP = 500;

    /** Note: {@code COMMISSION_REFUND} generates no REFUND row (it only subtracts from the commission total), so the REFUND filter does not include it, on purpose. */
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

    /** With an explicit leading space: the text block trims the common indentation and would glue the WHERE to the previous alias. */
    private static final String FILTER = " " + """
            WHERE (:type::text IS NULL OR m.type = :type) AND (:t::uuid IS NULL OR m.tenant_id = :t)
              AND (:from::timestamptz IS NULL OR m.moved_at >= :from) AND (:to::timestamptz IS NULL OR m.moved_at < :to)
              AND (:provider::text IS NULL OR m.provider = :provider)""";

    private final JdbcClient jdbc;

    PlatformPaymentsQueries(JdbcTemplate template) { this.jdbc = JdbcClient.create(template); }

    @Transactional(readOnly = true)
    /** {@code provider} null = all; with a provider, only its movements (withdrawals, which have no provider, are left out). */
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
     * Sales commission of the range as a positive number: {@code Σ SALE_COMMISSION − Σ COMMISSION_REFUND}. Each sale's commission is
     * assigned to the instant of the charge (like the sale's row) and the returned one to that of the refund (like its REFUND row). It only
     * counts without a type filter or with the memberships one, which is where it comes from. Old withdrawals that charged commission on
     * withdrawal still add up through their withdrawal row. With {@code provider}, only that of the payments of that provider.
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
     * Requested, unconfirmed cancellations and late charges not yet refunded, oldest first. The predicates replicate those of
     * {@code MemberSubscriptionStore.pendingCancels}, {@code SubscriptionStore.pendingCancels} and
     * {@code PaymentStore.lateChargesToRefund}.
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
