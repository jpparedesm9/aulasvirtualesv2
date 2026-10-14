package cloud.aulasvirtuales.lms.billing.internal;

import cloud.aulasvirtuales.lms.billing.internal.SubscriptionStore.Sub;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/** Avisos de cobros a los administradores de la institución (spec §10). Vacío hasta la Tarea 7, que lo rellena. */
@Component
public class BillingNotifier {

    private static final Logger log = LoggerFactory.getLogger(BillingNotifier.class);

    public void activated(Sub s) { log.debug("billing.subscription-activated {}", s.id()); }
    public void paymentFailed(Sub s) { log.debug("billing.payment-failed {}", s.id()); }
    public void expired(Sub s) { log.debug("billing.subscription-expired {}", s.id()); }
    public void cancelled(Sub s) { log.debug("billing.subscription-cancelled {}", s.id()); }
    public void paymentReceived(Sub s, int amountCents) { log.debug("billing.payment-received {}", s.id()); }
    public void expiring(Sub s) { log.debug("billing.subscription-expiring {}", s.id()); }
}
