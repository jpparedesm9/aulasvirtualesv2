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
 * Pagos recibidos ({@code billing_payment}, tabla global).
 */
@Component
public class PaymentStore {

    /**
     * Class: Payment
     *
     * Una fila de {@code billing_payment}: {@code kind} es {@code PLATFORM_PLAN}, {@code ADDON_PACK} o {@code MEMBERSHIP}; {@code status} es
     * {@code COMPLETED} o {@code REFUNDED}; {@code lateCharge} marca el cobro ejecutado después de pedida la baja (spec §4.1.3).
     */
    public record Payment(UUID id, UUID tenantId, UUID subscriptionId, String kind, int amountCents, String paypalSaleId, String status, Instant paidAt, Instant refundedAt,
                          boolean lateCharge) {
        /**
         * Function: Payment
         *
         * Cobro normal (no tardío).
         */
        public Payment(UUID id, UUID tenantId, UUID subscriptionId, String kind, int amountCents, String paypalSaleId, String status, Instant paidAt, Instant refundedAt) {
            this(id, tenantId, subscriptionId, kind, amountCents, paypalSaleId, status, paidAt, refundedAt, false);
        }
    }

    /**
     * Class: LateCharge
     *
     * Cobro tardío aún sin reembolsar (spec §4.1.3).
     */
    public record LateCharge(UUID paymentId, String paypalSaleId) { }

    /**
     * Constant: PROVIDER_PAGOPLUX
     *
     * Valor de {@code billing_payment.provider} de los pagos de PagoPlux (spec 2026-11-18 §4.8).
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
     * {@code true} si se insertó ahora; un mismo paypal_sale_id nunca entra dos veces (Review Focus 2).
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
     * Pago de un proveedor sin {@code paypal_sale_id} (PagoPlux): {@code provider} y {@code externalRef} (su id de transacción); el
     * {@code paypalSaleId} de {@code p} se ignora y queda nulo, así los repasos de PayPal (filtran {@code paypal_sale_id IS NOT NULL}) lo
     * saltan. {@code true} si se insertó ahora: el índice único parcial {@code (provider, external_ref)} decide, también entre dos
     * llamadas solapadas (la segunda espera a que la primera termine y no inserta). Se une a la transacción del llamador.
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
     * Id del pago de ese proveedor con esa referencia externa, si existe.
     */
    @Transactional(readOnly = true)
    public Optional<UUID> idByExternal(String provider, String externalRef) {
        return jdbc.sql("SELECT id FROM billing_payment WHERE provider = :p AND external_ref = :r").param("p", provider).param("r", externalRef)
                .query(UUID.class).optional();
    }

    /**
     * Function: linkSubscription
     *
     * Asocia el pago a la suscripción de plan que pagó (tras crearla o extenderla en la misma transacción).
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
     * El último cobro (por fecha de pago) de la suscripción de plan indicada, si lo hay. Un cobro tardío no cuenta: no paga ningún periodo.
     */
    @Transactional(readOnly = true)
    public Optional<Payment> latestOfSubscription(UUID subscriptionId) {
        return jdbc.sql("SELECT " + COLS + " FROM billing_payment WHERE subscription_id = :s AND NOT late_charge ORDER BY paid_at DESC, id LIMIT 1")
                .param("s", subscriptionId).query(PaymentStore::map).optional();
    }

    /**
     * Function: markRefunded
     *
     * Pasa el pago de COMPLETED a REFUNDED con la hora actual. Devuelve {@code false} si no estaba COMPLETED (ya reembolsado o inexistente).
     */
    @Transactional
    public boolean markRefunded(UUID id) {
        return jdbc.sql("UPDATE billing_payment SET status = 'REFUNDED', refunded_at = now() WHERE id = :id AND status = 'COMPLETED'").param("id", id).update() == 1;
    }

    /**
     * Function: insertMembershipIfAbsent
     *
     * Cobro de membresía (cobros B) con sus cargos fijados al vender. {@code true} si se insertó ahora; un mismo paypal_sale_id nunca
     * entra dos veces. Se une a la transacción del llamador.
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
     * Cobro de membresía de un proveedor sin venta de PayPal (PagoPlux): las columnas de {@link #insertMembershipIfAbsent} más
     * {@code provider} y {@code external_ref}, con {@code paypal_sale_id} nulo (los repasos de PayPal lo saltan). {@code true} si se insertó
     * ahora: decide el índice único parcial {@code (provider, external_ref)}, también entre dos llamadas solapadas. Se une a la transacción
     * del llamador.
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
     * Cobro tardío de membresía (spec §4.1.3): sin cargos (tarifa y comisión nulas) porque no entra en el libro mayor. {@code true} si
     * se insertó ahora; un mismo paypal_sale_id nunca entra dos veces. Se une a la transacción del llamador.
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
     * Cobros de membresía (no tardíos) aún COMPLETED pagados desde {@code since}, los más antiguos primero: los que antes se vuelven
     * retirables (ADR-0122).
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
     * Cobros tardíos (de cualquier tipo) aún sin reembolsar, los más antiguos primero.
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
     * El cobro de membresía más reciente de la suscripción de miembro (sin los tardíos), si lo hay.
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
     * Marca el reembolso pedido por la institución (solo la primera vez); la propia actualización bloquea la fila. {@code true} si la marcó ahora.
     */
    @Transactional
    public boolean markAdminRefundRequested(UUID paymentId) {
        return jdbc.sql("UPDATE billing_payment SET admin_refund_requested_at = now() WHERE id = :id AND admin_refund_requested_at IS NULL")
                .param("id", paymentId).update() == 1;
    }

    /**
     * Function: charges
     *
     * Bruto y comisión del pago (0 si la columna es nula: pagos anteriores a la venta neta).
     */
    @Transactional(readOnly = true)
    public Optional<MembershipPayments.PaymentCharges> charges(UUID paymentId) {
        return jdbc.sql("SELECT amount_cents, coalesce(commission_cents, 0) AS commission_cents FROM billing_payment WHERE id = :id").param("id", paymentId)
                .query((rs, n) -> new MembershipPayments.PaymentCharges(rs.getInt("amount_cents"), rs.getInt("commission_cents"))).optional();
    }

    /**
     * Function: source
     *
     * Institución, tipo, proveedor y si es un cobro tardío.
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
     * Pagos de membresía de la institución, sin los cobros tardíos: nunca entraron en su saldo y se reembolsan enteros.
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
     * Bloquea la fila del pago hasta el fin de la transacción: serializa los reembolsos y reversiones del mismo pago para que el
     * cálculo de lo que queda por reembolsar y el asiento no se crucen (P3).
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void lockForUpdate(UUID id) {
        jdbc.sql("SELECT id FROM billing_payment WHERE id = :id FOR UPDATE").param("id", id).query(UUID.class).optional();
    }

    /**
     * Function: refundedCents
     *
     * Centavos ya reembolsados del pago (en positivo): suma de sus asientos {@code REFUND} y {@code REVERSAL}, con referencia o sin ella
     * (los anteriores a la referencia externa también cuentan). Solo lectura de la tabla; billing no depende del módulo que la escribe.
     */
    @Transactional(readOnly = true)
    public long refundedCents(UUID paymentId) {
        return jdbc.sql("SELECT coalesce(-sum(amount_cents), 0) FROM ledger_entry WHERE payment_id = :p AND kind IN ('REFUND','REVERSAL')")
                .param("p", paymentId).query(Long.class).single();
    }
}
