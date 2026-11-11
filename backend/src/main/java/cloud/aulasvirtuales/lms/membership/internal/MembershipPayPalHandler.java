package cloud.aulasvirtuales.lms.membership.internal;

import cloud.aulasvirtuales.lms.billing.PayPalSubscriptionHandler;
import cloud.aulasvirtuales.lms.membership.internal.MemberSubscriptionStore.MemberSub;
import java.util.Optional;
import org.springframework.stereotype.Component;

/** Recibe de billing (R1) los eventos de las suscripciones de miembros, siempre por su id de PayPal, el barrido del repaso (R4) y el reintento de bajas. */
@Component
class MembershipPayPalHandler implements PayPalSubscriptionHandler {

    private final MemberSubscriptionStore subs;
    private final MemberSubscriptionService service;

    MembershipPayPalHandler(MemberSubscriptionStore subs, MemberSubscriptionService service) {
        this.subs = subs;
        this.service = service;
    }

    @Override
    public Result onEvent(Event event) {
        Optional<MemberSub> s = event.subscriptionId() == null ? Optional.empty() : subs.byPayPalId(event.subscriptionId());
        if (s.isEmpty()) return Result.NOT_MINE;
        return switch (event.type()) {
            case "PAYMENT.SALE.COMPLETED" -> Result.handled(service.recordSale(s.get(), event.sale()));
            case "BILLING.SUBSCRIPTION.PAYMENT.FAILED", "BILLING.SUBSCRIPTION.SUSPENDED" -> {
                service.markPastDue(s.get());
                yield Result.handled(null);
            }
            default -> {   // ACTIVATED, UPDATED, RE-ACTIVATED, CANCELLED, EXPIRED
                service.reconcile(s.get());
                yield Result.handled(null);
            }
        };
    }

    @Override
    public String onPaymentReversed(Reversal reversal) { return service.recordReversal(reversal); }

    @Override
    public void sweep() { service.sweep(); }

    @Override
    public void retryPendingCancels() { service.retryPendingCancels(); }
}
