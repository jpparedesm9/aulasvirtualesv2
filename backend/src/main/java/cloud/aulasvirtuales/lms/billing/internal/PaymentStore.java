package cloud.aulasvirtuales.lms.billing.internal;

import cloud.aulasvirtuales.lms.billing.MembershipPayments;
import cloud.aulasvirtuales.lms.billing.SaleCharges;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Class: PaymentStore
 *
 * Payments received ({@code billing_payment}, global table).
 */
@Component
public class PaymentStore {

    /**
     * Class: Payment
     *
     * A {@code billing_payment} row: {@code kind} is {@code PLATFORM_PLAN}, {@code ADDON_PACK} or {@code MEMBERSHIP}; {@code status} is
     * {@code COMPLETED} or {@code REFUNDED}; {@code lateCharge} marks the charge executed after the cancellation was requested (spec
     * §4.1.3).
     */
    public record Payment(UUID id, UUID tenantId, UUID subscriptionId, String kind, int amountCents, String paypalSaleId, String status, Instant paidAt, Instant refundedAt,
                          boolean lateCharge) {
        /**
         * Function: Payment
         *
         * Normal (non-late) charge.
         */
        public Payment(UUID id, UUID tenantId, UUID subscriptionId, String kind, int amountCents, String paypalSaleId, String status, Instant paidAt, Instant refundedAt) {
            this(id, tenantId, subscriptionId, kind, amountCents, paypalSaleId, status, paidAt, refundedAt, false);
        }
    }

    /**
     * Class: LateCharge
     *
     * Late charge not yet refunded (spec §4.1.3).
     */
    public record LateCharge(UUID paymentId, String paypalSaleId) { }

    /**
     * Constant: PROVIDER_PAGOPLUX
     *
     * Value of {@code billing_payment.provider} for PagoPlux payments (spec 2026-11-18 §4.8).
     */
    public static final String PROVIDER_PAGOPLUX = "PAGOPLUX";

    private static final String COLS ="id, tenant_id, subscription_id, kind, amount_cents, paypal_sale_id, status, paid_at, refunded_at, late_charge";
    private final JdbcClient jdbc;

    PaymentStore(JdbcTemplate template) { this.jdbc = JdbcClient.create(template); }

    static Payment map(ResultSet rs, int n) throws SQLException {
        return new Payment(rs.getObject("id", UUID.class), rs.getObject("tenant_id", UUID.class), rs.getObject("subscription_id", UUID.class), rs.getString("kind"),
                rs.getInt("amount_cents"), rs.getString("paypal_sale_id"), rs.getString("status"), SubscriptionStore.ts(rs, "paid_at"), SubscriptionStore.ts(rs, "refunded_at"), rs.getBoolean("late_charge"));
    }

    /**
     * Function: insertIfAbsent
     *
     * {@code true} if it was inserted now; the same paypal_sale_id never enters twice (Review Focus 2).
     */
    @Transactional
    public boolean insertIfAbsent(Payment p) {
        return jdbc.sql("""
                INSERT INTO billing_payment (id, tenant_id, subscription_id, kind, amount_cents, paypal_sale_id, status, paid_at, late_charge)
                VALUES (:id, :tenant, :sub, :kind, :amount, :sale, :status, :paid, :late) ON CONFLICT (paypal_sale_id) DO NOTHING""")
                .param("id", p.id()).param("tenant", p.tenantId()).param("sub", p.subscriptionId()).param("kind", p.kind()).param("amount", p.amountCents())
                .param("sale", p.paypalSaleId()).param("status", p.status()).param("paid", SubscriptionStore.odt(p.paidAt())).param("late", p.lateCharge()).update() == 1;
    }

    /**
     * Function: insertExternalIfAbsent
     *
     * Payment from a provider without {@code paypal_sale_id} (PagoPlux): {@code provider} and {@code externalRef} (its transaction id); the
     * {@code paypalSaleId} of {@code p} is ignored and left null, so the PayPal sweeps (they filter {@code paypal_sale_id IS NOT NULL})
     * skip it. {@code true} if it was inserted now: the partial unique index {@code (provider, external_ref)} decides, also between two
     * overlapping calls (the second waits for the first to finish and does not insert). It joins the caller's transaction.
     */
    @Transactional
    public boolean insertExternalIfAbsent(Payment p, String provider, String externalRef) {
        if (externalRef == null || externalRef.isBlank()) throw new IllegalArgumentException("externalRef");
        return jdbc.sql("""
                INSERT INTO billing_payment (id, tenant_id, subscription_id, kind, amount_cents, status, paid_at, late_charge, provider, external_ref)
                VALUES (:id, :tenant, :sub, :kind, :amount, :status, :paid, :late, :provider, :ref)
                ON CONFLICT (provider, external_ref) WHERE external_ref IS NOT NULL DO NOTHING""")
                .param("id", p.id()).param("tenant", p.tenantId()).param("sub", p.subscriptionId()).param("kind", p.kind()).param("amount", p.amountCents())
                .param("status", p.status()).param("paid", SubscriptionStore.odt(p.paidAt())).param("late", p.lateCharge())
                .param("provider", provider).param("ref", externalRef).update() == 1;
    }

    /**
     * Function: idByExternal
     *
     * Id of that provider's payment with that external reference, if it exists.
     */
    @Transactional(readOnly = true)
    public Optional<UUID> idByExternal(String provider, String externalRef) {
        return jdbc.sql("SELECT id FROM billing_payment WHERE provider = :p AND external_ref = :r").param("p", provider).param("r", externalRef)
                .query(UUID.class).optional();
    }

    /**
     * Function: linkSubscription
     *
     * Associates the payment with the plan subscription it paid (after creating or extending it in the same transaction).
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void linkSubscription(UUID paymentId, UUID subscriptionId) {
        jdbc.sql("UPDATE billing_payment SET subscription_id = :s WHERE id = :id").param("s", subscriptionId).param("id", paymentId).update();
    }

    @Transactional(readOnly = true)
    public List<Payment> ofTenant(UUID tenantId, int limit) {
        return jdbc.sql("SELECT " + COLS + " FROM billing_payment WHERE tenant_id = :t AND kind IN ('PLATFORM_PLAN','ADDON_PACK') ORDER BY paid_at DESC LIMIT :l").param("t", tenantId).param("l", limit).query(PaymentStore::map).list();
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

    /**
     * Function: latestOfSubscription
     *
     * The latest charge (by payment date) of the given plan subscription, if any. A late charge does not count: it pays no period.
     */
    @Transactional(readOnly = true)
    public Optional<Payment> latestOfSubscription(UUID subscriptionId) {
        return jdbc.sql("SELECT " + COLS + " FROM billing_payment WHERE subscription_id = :s AND NOT late_charge ORDER BY paid_at DESC, id LIMIT 1")
                .param("s", subscriptionId).query(PaymentStore::map).optional();
    }

    /**
     * Function: markRefunded
     *
     * Moves the payment from COMPLETED to REFUNDED with the current time. Returns {@code false} if it was not COMPLETED (already refunded
     * or nonexistent).
     */
    @Transactional
    public boolean markRefunded(UUID id) {
        return jdbc.sql("UPDATE billing_payment SET status = 'REFUNDED', refunded_at = now() WHERE id = :id AND status = 'COMPLETED'").param("id", id).update() == 1;
    }

    /**
     * Function: insertMembershipIfAbsent
     *
     * Membership charge (B charges) with its fees fixed at sale time. {@code true} if it was inserted now; the same paypal_sale_id never
     * enters twice. It joins the caller's transaction.
     */
    @Transactional
    public boolean insertMembershipIfAbsent(UUID id, UUID tenantId, UUID memberSubscriptionId, int amountCents, String saleId, Instant paidAt, SaleCharges charges) {
        return jdbc.sql("""
                INSERT INTO billing_payment (id, tenant_id, member_subscription_id, kind, amount_cents, paypal_sale_id, status, paid_at,
                                             fee_cents, fee_estimated, commission_pct, commission_cents)
                VALUES (:id, :tenant, :msub, 'MEMBERSHIP', :amount, :sale, 'COMPLETED', :paid, :fee, :estimated, :pct, :commission)
                ON CONFLICT (paypal_sale_id) DO NOTHING""")
                .param("id", id).param("tenant", tenantId).param("msub", memberSubscriptionId).param("amount", amountCents).param("sale", saleId)
                .param("paid", SubscriptionStore.odt(paidAt)).param("fee", charges.feeCents()).param("estimated", charges.feeEstimated())
                .param("pct", charges.commissionPct()).param("commission", charges.commissionCents()).update() == 1;
    }

    /**
     * Function: insertMembershipExternalIfAbsent
     *
     * Membership charge from a provider without a PayPal sale (PagoPlux): the columns of {@link #insertMembershipIfAbsent} plus
     * {@code provider} and {@code external_ref}, with a null {@code paypal_sale_id} (the PayPal sweeps skip it). {@code true} if it was
     * inserted now: the partial unique index {@code (provider, external_ref)} decides, also between two overlapping calls. It joins the
     * caller's transaction.
     */
    @Transactional
    public boolean insertMembershipExternalIfAbsent(UUID id, UUID tenantId, UUID memberSubscriptionId, int amountCents, String provider, String externalRef,
                                                    Instant paidAt, SaleCharges charges) {
        if (provider == null || provider.isBlank()) throw new IllegalArgumentException("provider");
        if (externalRef == null || externalRef.isBlank()) throw new IllegalArgumentException("externalRef");
        return jdbc.sql("""
                INSERT INTO billing_payment (id, tenant_id, member_subscription_id, kind, amount_cents, status, paid_at,
                                             fee_cents, fee_estimated, commission_pct, commission_cents, provider, external_ref)
                VALUES (:id, :tenant, :msub, 'MEMBERSHIP', :amount, 'COMPLETED', :paid, :fee, :estimated, :pct, :commission, :provider, :ref)
                ON CONFLICT (provider, external_ref) WHERE external_ref IS NOT NULL DO NOTHING""")
                .param("id", id).param("tenant", tenantId).param("msub", memberSubscriptionId).param("amount", amountCents)
                .param("paid", SubscriptionStore.odt(paidAt)).param("fee", charges.feeCents()).param("estimated", charges.feeEstimated())
                .param("pct", charges.commissionPct()).param("commission", charges.commissionCents())
                .param("provider", provider).param("ref", externalRef).update() == 1;
    }

    /**
     * Function: insertLateMembershipIfAbsent
     *
     * Late membership charge (spec §4.1.3): without fees (null fee and commission) because it does not enter the ledger. {@code true} if it
     * was inserted now; the same paypal_sale_id never enters twice. It joins the caller's transaction.
     */
    @Transactional
    public boolean insertLateMembershipIfAbsent(UUID id, UUID tenantId, UUID memberSubscriptionId, int amountCents, String saleId, Instant paidAt) {
        return jdbc.sql("""
                INSERT INTO billing_payment (id, tenant_id, member_subscription_id, kind, amount_cents, paypal_sale_id, status, paid_at, late_charge)
                VALUES (:id, :tenant, :msub, 'MEMBERSHIP', :amount, :sale, 'COMPLETED', :paid, true)
                ON CONFLICT (paypal_sale_id) DO NOTHING""")
                .param("id", id).param("tenant", tenantId).param("msub", memberSubscriptionId).param("amount", amountCents).param("sale", saleId)
                .param("paid", SubscriptionStore.odt(paidAt)).update() == 1;
    }

    /**
     * Function: membershipSalesToVerify
     *
     * Membership charges (non-late) still COMPLETED paid since {@code since}, oldest first: those that become withdrawable first
     * (ADR-0122).
     */
    @Transactional(readOnly = true)
    public List<Payment> membershipSalesToVerify(Instant since, int limit) {
        return jdbc.sql("SELECT " + COLS + " " + """
                FROM billing_payment WHERE kind = 'MEMBERSHIP' AND status = 'COMPLETED' AND NOT late_charge AND paypal_sale_id IS NOT NULL
                   AND paid_at >= :since ORDER BY paid_at, id LIMIT :l""")
                .param("since", SubscriptionStore.odt(since)).param("l", limit).query(PaymentStore::map).list();
    }

    /**
     * Function: lateChargesToRefund
     *
     * Late charges (of any type) not yet refunded, oldest first.
     */
    @Transactional(readOnly = true)
    public List<LateCharge> lateChargesToRefund(int limit) {
        return jdbc.sql("""
                SELECT id, paypal_sale_id FROM billing_payment WHERE late_charge AND status = 'COMPLETED' AND paypal_sale_id IS NOT NULL
                 ORDER BY paid_at, id LIMIT :l""")
                .param("l", limit).query((rs, n) -> new LateCharge(rs.getObject("id", UUID.class), rs.getString("paypal_sale_id"))).list();
    }

    /**
     * Function: lastMembershipSale
     *
     * The most recent membership charge of the member subscription (excluding late ones), if any.
     */
    @Transactional(readOnly = true)
    public Optional<MembershipPayments.LastSale> lastMembershipSale(UUID memberSubscriptionId) {
        return jdbc.sql("""
                SELECT id, paypal_sale_id, amount_cents, coalesce(commission_cents, 0) AS commission_cents, status, paid_at, late_charge,
                       admin_refund_requested_at FROM billing_payment
                 WHERE member_subscription_id = :s AND kind = 'MEMBERSHIP' AND NOT late_charge ORDER BY paid_at DESC, id DESC LIMIT 1""")
                .param("s", memberSubscriptionId)
                .query((rs, n) -> new MembershipPayments.LastSale(rs.getObject("id", UUID.class), rs.getString("paypal_sale_id"), rs.getInt("amount_cents"),
                        rs.getInt("commission_cents"), rs.getString("status"), SubscriptionStore.ts(rs, "paid_at"), rs.getBoolean("late_charge"),
                        SubscriptionStore.ts(rs, "admin_refund_requested_at")))
                .optional();
    }

    /**
     * Function: markAdminRefundRequested
     *
     * Marks the refund requested by the institution (only the first time); the update itself locks the row. {@code true} if it was marked
     * now.
     */
    @Transactional
    public boolean markAdminRefundRequested(UUID paymentId) {
        return jdbc.sql("UPDATE billing_payment SET admin_refund_requested_at = now() WHERE id = :id AND admin_refund_requested_at IS NULL")
                .param("id", paymentId).update() == 1;
    }

    /**
     * Function: charges
     *
     * Gross amount and commission of the payment (0 if the column is null: payments that predate the net sale).
     */
    @Transactional(readOnly = true)
    public Optional<MembershipPayments.PaymentCharges> charges(UUID paymentId) {
        return jdbc.sql("SELECT amount_cents, coalesce(commission_cents, 0) AS commission_cents FROM billing_payment WHERE id = :id").param("id", paymentId)
                .query((rs, n) -> new MembershipPayments.PaymentCharges(rs.getInt("amount_cents"), rs.getInt("commission_cents"))).optional();
    }

    /**
     * Function: source
     *
     * Institution, type, provider and whether it is a late charge.
     */
    @Transactional(readOnly = true)
    public Optional<MembershipPayments.PaymentSource> source(UUID paymentId) {
        return jdbc.sql("SELECT tenant_id, kind, provider, late_charge FROM billing_payment WHERE id = :id").param("id", paymentId)
                .query((rs, n) -> new MembershipPayments.PaymentSource(rs.getObject("tenant_id", UUID.class), rs.getString("kind"), rs.getString("provider"),
                        rs.getBoolean("late_charge"))).optional();
    }

    /**
     * Function: membershipPage
     *
     * Membership payments of the institution, excluding late charges: they never entered its balance and are refunded in full.
     */
    @Transactional(readOnly = true)
    public List<MembershipPayments.MembershipPayment> membershipPage(UUID tenantId, int page, int size) {
        return jdbc.sql("""
                SELECT id, member_subscription_id, amount_cents, status, paid_at, refunded_at, coalesce(fee_cents, 0) AS fee_cents,
                       coalesce(commission_cents, 0) AS commission_cents FROM billing_payment
                 WHERE tenant_id = :t AND kind = 'MEMBERSHIP' AND NOT late_charge ORDER BY paid_at DESC, id OFFSET :off LIMIT :size""")
                .param("t", tenantId).param("off", (long) Math.max(0, page) * size).param("size", size)
                .query((rs, n) -> new MembershipPayments.MembershipPayment(rs.getObject("id", UUID.class), rs.getObject("member_subscription_id", UUID.class),
                        rs.getInt("amount_cents"), rs.getString("status"), SubscriptionStore.ts(rs, "paid_at"), SubscriptionStore.ts(rs, "refunded_at"),
                        rs.getInt("fee_cents"), rs.getInt("commission_cents"))).list();
    }

    @Transactional(readOnly = true)
    public long membershipCount(UUID tenantId) {
        return jdbc.sql("SELECT count(*) FROM billing_payment WHERE tenant_id = :t AND kind = 'MEMBERSHIP' AND NOT late_charge").param("t", tenantId).query(Long.class).single();
    }

    /**
     * Function: lockForUpdate
     *
     * Locks the payment row until the end of the transaction: serializes the refunds and reversals of the same payment so that the
     * computation of what remains to be refunded and the ledger entry do not cross (P3).
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void lockForUpdate(UUID id) {
        jdbc.sql("SELECT id FROM billing_payment WHERE id = :id FOR UPDATE").param("id", id).query(UUID.class).optional();
    }

    /**
     * Function: refundedCents
     *
     * Cents already refunded of the payment (positive): sum of its {@code REFUND} and {@code REVERSAL} entries, with or without a reference
     * (those that predate the external reference also count). Read-only access to the table; billing does not depend on the module that
     * writes it.
     */
    @Transactional(readOnly = true)
    public long refundedCents(UUID paymentId) {
        return jdbc.sql("SELECT coalesce(-sum(amount_cents), 0) FROM ledger_entry WHERE payment_id = :p AND kind IN ('REFUND','REVERSAL')")
                .param("p", paymentId).query(Long.class).single();
    }
}
