package cloud.aulasvirtuales.lms.billing.internal;

import cloud.aulasvirtuales.lms.billing.MembershipPayments;
import cloud.aulasvirtuales.lms.billing.SaleCharges;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Class: MembershipPaymentsImpl
 *
 * Implementación de {@link MembershipPayments} sobre {@link PaymentStore}: delega las inserciones idempotentes (por {@code paypal_sale_id}
 * o por {@code (provider, external_ref)}), el reembolso de cobros tardíos ({@link LateChargeRefunds}) y las lecturas. Las inserciones se
 * unen a la transacción del llamador; {@code refundLateCharge} nunca lanza.
 */
@Component
class MembershipPaymentsImpl implements MembershipPayments {

    private static final Logger log = LoggerFactory.getLogger(MembershipPaymentsImpl.class);

    private final PaymentStore payments;
    private final LateChargeRefunds lateCharges;

    MembershipPaymentsImpl(PaymentStore payments, LateChargeRefunds lateCharges) {
        this.payments = payments;
        this.lateCharges = lateCharges;
    }

    @Override
    public Optional<UUID> recordSale(UUID tenantId, UUID memberSubscriptionId, int amountCents, String paypalSaleId, Instant paidAt, SaleCharges charges) {
        UUID id = UUID.randomUUID();
        return payments.insertMembershipIfAbsent(id, tenantId, memberSubscriptionId, amountCents, paypalSaleId, paidAt, charges) ? Optional.of(id) : Optional.empty();
    }

    @Override
    public Optional<UUID> recordExternalSale(String provider, UUID tenantId, UUID memberSubscriptionId, int amountCents, String externalRef, Instant paidAt,
                                             SaleCharges charges) {
        UUID id = UUID.randomUUID();
        return payments.insertMembershipExternalIfAbsent(id, tenantId, memberSubscriptionId, amountCents, provider, externalRef, paidAt, charges)
                ? Optional.of(id) : Optional.empty();
    }

    @Override
    public Optional<UUID> externalPaymentId(String provider, String externalRef) { return payments.idByExternal(provider, externalRef); }

    @Override
    public Optional<UUID> recordLateCharge(UUID tenantId, UUID memberSubscriptionId, int amountCents, String paypalSaleId, Instant paidAt) {
        UUID id = UUID.randomUUID();
        return payments.insertLateMembershipIfAbsent(id, tenantId, memberSubscriptionId, amountCents, paypalSaleId, paidAt) ? Optional.of(id) : Optional.empty();
    }

    @Override
    public boolean refundLateCharge(UUID paymentId) {
        try {
            return payments.byId(paymentId).filter(p -> p.lateCharge() && "COMPLETED".equals(p.status()) && "MEMBERSHIP".equals(p.kind()) && p.paypalSaleId() != null)
                    .map(p -> lateCharges.refund(p.id(), p.paypalSaleId()) == LateChargeRefunds.Outcome.DONE).orElse(false);
        } catch (RuntimeException e) {   // sin base de datos: el tic lo reintenta
            log.warn("Cobro tardío {}: no se pudo leer para reembolsarlo ({})", paymentId, e.getClass().getSimpleName());
            return false;
        }
    }

    @Override
    public Optional<LastSale> lastSale(UUID memberSubscriptionId) { return payments.lastMembershipSale(memberSubscriptionId); }

    @Override
    public boolean markAdminRefundRequested(UUID paymentId) { return payments.markAdminRefundRequested(paymentId); }

    @Override
    public void lockPayment(UUID paymentId) { payments.lockForUpdate(paymentId); }

    @Override
    public boolean markRefundedIfSettled(UUID paymentId) {
        return payments.byId(paymentId).filter(p -> payments.refundedCents(p.id()) >= p.amountCents()).map(p -> payments.markRefunded(p.id())).orElse(false);
    }

    @Override
    public Optional<PaymentSource> source(UUID paymentId) { return payments.source(paymentId); }

    @Override
    public Optional<PaymentCharges> charges(UUID paymentId) { return payments.charges(paymentId); }

    @Override
    public List<MembershipPayment> page(UUID tenantId, int page, int size) { return payments.membershipPage(tenantId, page, size); }

    @Override
    public long count(UUID tenantId) { return payments.membershipCount(tenantId); }
}
