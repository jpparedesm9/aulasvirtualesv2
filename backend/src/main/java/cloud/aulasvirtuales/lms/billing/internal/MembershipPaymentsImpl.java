package cloud.aulasvirtuales.lms.billing.internal;

import cloud.aulasvirtuales.lms.billing.MembershipPayments;
import cloud.aulasvirtuales.lms.billing.SaleCharges;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;

@Component
class MembershipPaymentsImpl implements MembershipPayments {

    private final PaymentStore payments;

    MembershipPaymentsImpl(PaymentStore payments) { this.payments = payments; }

    @Override
    public Optional<UUID> recordSale(UUID tenantId, UUID memberSubscriptionId, int amountCents, String paypalSaleId, Instant paidAt, SaleCharges charges) {
        UUID id = UUID.randomUUID();
        return payments.insertMembershipIfAbsent(id, tenantId, memberSubscriptionId, amountCents, paypalSaleId, paidAt, charges) ? Optional.of(id) : Optional.empty();
    }

    @Override
    public Optional<PaymentCharges> charges(UUID paymentId) { return payments.charges(paymentId); }

    @Override
    public List<MembershipPayment> page(UUID tenantId, int page, int size) { return payments.membershipPage(tenantId, page, size); }

    @Override
    public long count(UUID tenantId) { return payments.membershipCount(tenantId); }
}
