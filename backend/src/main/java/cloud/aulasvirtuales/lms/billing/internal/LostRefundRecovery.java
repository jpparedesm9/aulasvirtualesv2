package cloud.aulasvirtuales.lms.billing.internal;

import cloud.aulasvirtuales.lms.billing.PayPalGateway;
import cloud.aulasvirtuales.lms.billing.internal.paypal.PayPalClient;
import cloud.aulasvirtuales.lms.billing.internal.paypal.PayPalConfigProvider;
import cloud.aulasvirtuales.lms.shared.db.SessionTryLock;
import java.time.Duration;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Class: LostRefundRecovery
 *
 * Lost membership refunds (ADR-0122). If the {@code PAYMENT.SALE.REFUNDED} for a membership charge does not arrive, the institution's
 * balance does not go down and, after {@code billing.hold_days}, it could withdraw money already returned to the member. Once a day PayPal
 * is asked for the status of each membership charge still COMPLETED paid in the last {@code hold_days} + {@link #MARGIN} days
 * ({@code GET /v1/payments/sale/{id}}):
 *
 * - {@code refunded}: the full refund is applied through the same path as the webhook (debit in the ledger, never more than the payment;
 *   the payment becomes REFUNDED). If the webhook arrives later it does not debit again.
 * - {@code partially_refunded}: PayPal does not say how much; it is not guessed, it is logged for manual review.
 * - Anything else other than {@code completed}: it is logged for review.
 *
 * Platform plans are not swept: their refund does not move any balance. Never inside a transaction; on a single replica
 * ({@link SessionTryLock}); after {@link #MAX_CONSECUTIVE_OUTAGES} consecutive PayPal outages the pass stops.
 *
 * Assumption to verify in the sandbox: a refunded subscription sale answers {@code state = refunded} with the same sale id.
 */
@Component
public class LostRefundRecovery {
    private static final Logger log = LoggerFactory.getLogger(LostRefundRecovery.class);
    /**
     * Constant: MARGIN
     *
     * Extra days over {@code hold_days}: covers a sweep delay and a change of the setting.
     */
    static final int MARGIN = 7;
    static final int MAX_PER_PASS = 2000;
    static final int MAX_CONSECUTIVE_OUTAGES = 5;
    private static final String LOCK = "billing:lost-refunds";

    private final PayPalClient paypal;
    private final PayPalConfigProvider config;
    private final PaymentStore payments;
    private final PayPalWebhookService webhook;
    private final BillingSettings settings;
    private final SessionTryLock locks;

    LostRefundRecovery(PayPalClient paypal, PayPalConfigProvider config, PaymentStore payments, PayPalWebhookService webhook, BillingSettings settings,
                       SessionTryLock locks) {
        this.paypal = paypal; this.config = config; this.payments = payments; this.webhook = webhook; this.settings = settings; this.locks = locks;
    }

    /**
     * Function: tick
     *
     * Scheduled daily pass ({@code app.billing.lost-refunds-delay}, 24 h by default) under the session lock {@code billing:lost-refunds}:
     * one replica at a time. A failure is logged and not propagated.
     */
    @Scheduled(fixedDelayString = "${app.billing.lost-refunds-delay:PT24H}", initialDelayString = "${app.billing.lost-refunds-initial-delay:PT30M}")
    void tick() {
        try {
            locks.runWithTryLock(LOCK, this::sweep);
        } catch (RuntimeException e) {
            log.warn("Reembolsos perdidos: pasada fallida ({})", e.getClass().getSimpleName());
        }
    }

    /**
     * Function: sweep
     *
     * A pass without the lock (tests call it directly). Returns how many refunds were recovered. Never throws because of PayPal.
     *
     * Returns:
     *
     *    How many full refunds were recovered.
     */
    public int sweep() {
        Instant since = Instant.now().minus(Duration.ofDays(settings.holdDays() + (long) MARGIN));
        int recovered = 0;
        int outages = 0;
        for (PaymentStore.Payment p : payments.membershipSalesToVerify(since, MAX_PER_PASS)) {
            String state;
            try {
                state = paypal.saleState(config.current(), p.paypalSaleId());
                outages = 0;
            } catch (RuntimeException e) {
                if (!PayPalGateway.outage(e)) {
                    log.warn("Reembolsos perdidos: PayPal rechazó la consulta de la venta {} ({}); se salta", p.paypalSaleId(), e.getClass().getSimpleName());
                    continue;
                }
                if (++outages >= MAX_CONSECUTIVE_OUTAGES) {
                    log.warn("Reembolsos perdidos: {} caídas seguidas de PayPal; el resto espera a la siguiente pasada", outages);
                    break;
                }
                continue;
            }
            switch (state) {
                case "completed" -> { }
                case "refunded" -> {
                    String note = webhook.replayRefund(p.paypalSaleId());
                    log.warn("Reembolso de la venta {} (pago {}) recuperado por el repaso (no llegó su webhook){}", p.paypalSaleId(), p.id(),
                            note == null ? "" : ": " + note);
                    recovered++;
                }
                case "partially_refunded" -> log.warn("Venta {} (pago {}) reembolsada en parte en PayPal sin su webhook: el importe no se conoce, revisar a mano",
                        p.paypalSaleId(), p.id());
                default -> log.warn("Venta {} (pago {}) en estado «{}» en PayPal: revisar a mano", p.paypalSaleId(), p.id(), state);
            }
        }
        return recovered;
    }
}
