package cloud.aulasvirtuales.lms.billing.internal;

import cloud.aulasvirtuales.lms.billing.PayPalGateway;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Class: LateChargeRefunds
 *
 * Refund of late charges (spec §4.1.3), of plans and of memberships: full refund in PayPal with the idempotency key {@code "late-" + sale}
 * (a retry returns the same refund) and, if PayPal accepts, the payment becomes REFUNDED. Never inside a transaction. It does not touch the
 * ledger or check balances: the fee that PayPal does not return is absorbed by the platform.
 */
@Component
class LateChargeRefunds {

    private static final Logger log = LoggerFactory.getLogger(LateChargeRefunds.class);
    /**
     * Constant: MAX_PER_TICK
     *
     * Late charges retried per pass of the fast tick.
     */
    static final int MAX_PER_TICK = 500;
    /**
     * Constant: MAX_CONSECUTIVE_FAILURES
     *
     * Consecutive PayPal outages (not rejections of one sale) after which the pass stops: an outage does not hold the shared lock for
     * hours.
     */
    static final int MAX_CONSECUTIVE_FAILURES = 5;

    private final PayPalGateway paypal;
    private final PaymentStore payments;

    LateChargeRefunds(PayPalGateway paypal, PaymentStore payments) {
        this.paypal = paypal;
        this.payments = payments;
    }

    static String idempotencyKey(String saleId) { return "late-" + saleId; }

    /**
     * Enum: Outcome
     *
     * Result of an attempt: done, rejected by PayPal for that sale (4xx or failed refund) or PayPal outage.
     */
    enum Outcome { DONE, REFUSED, OUTAGE }

    /**
     * Function: refund
     *
     * Fully refunds the late charge. {@link Outcome#DONE} if PayPal accepted it and the payment ended up REFUNDED; otherwise (logged), it
     * stays COMPLETED and the fast tick retries it with the same key. Never throws.
     */
    Outcome refund(UUID paymentId, String saleId) {
        try {
            PayPalGateway.RefundResult r = paypal.refundSale(saleId, idempotencyKey(saleId));
            payments.markRefunded(paymentId);
            log.info("Cobro tardío {} reembolsado en PayPal ({}); lo absorbe la plataforma", paymentId, r.refundId());
            return Outcome.DONE;
        } catch (RuntimeException e) {
            boolean outage = PayPalGateway.outage(e);
            log.warn("Cobro tardío {}: reembolso en PayPal no hecho ({}, {}); lo reintenta el tic", paymentId, e.getClass().getSimpleName(),
                    outage ? "PayPal no disponible" : "rechazado para esta venta");
            return outage ? Outcome.OUTAGE : Outcome.REFUSED;
        }
    }

    /**
     * Function: retryPending
     *
     * Retries the late charges not yet refunded, oldest first. A rejection specific to one sale is skipped without counting (it does not
     * block the newer ones); after {@link #MAX_CONSECUTIVE_FAILURES} consecutive PayPal outages the pass stops.
     */
    void retryPending() {
        int outages = 0;
        for (PaymentStore.LateCharge c : payments.lateChargesToRefund(MAX_PER_TICK)) {
            switch (refund(c.paymentId(), c.paypalSaleId())) {
                case DONE -> outages = 0;
                case REFUSED -> { }
                case OUTAGE -> {
                    if (++outages >= MAX_CONSECUTIVE_FAILURES) {
                        log.warn("Reembolso de cobros tardíos: {} caídas seguidas de PayPal; el resto espera al siguiente tic", outages);
                        return;
                    }
                }
            }
        }
    }
}
