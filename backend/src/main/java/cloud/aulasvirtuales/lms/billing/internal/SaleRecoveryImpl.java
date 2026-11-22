package cloud.aulasvirtuales.lms.billing.internal;

import cloud.aulasvirtuales.lms.billing.PayPalGateway;
import cloud.aulasvirtuales.lms.billing.PayPalSubscriptionHandler;
import cloud.aulasvirtuales.lms.billing.SaleRecovery;
import cloud.aulasvirtuales.lms.billing.internal.paypal.PayPalClient;
import cloud.aulasvirtuales.lms.billing.internal.paypal.PayPalConfigProvider;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Class: SaleRecoveryImpl
 *
 * {@link SaleRecovery} with {@code GET /v1/billing/subscriptions/{id}/transactions}. Only {@code COMPLETED} transactions in USD with a
 * readable amount and time are recovered; the rest that is not recorded here is logged for manual review. Without the charge time nothing
 * is recovered: the webhook treats a sale without a date as legitimate, but in a backfill that could keep (and not refund) a late charge. A
 * sale already recorded (by the webhook or by an earlier sweep) is skipped without calling anything else.
 *
 * Outage cut-off: after {@link #OUTAGE_LIMIT} consecutive PayPal outages ({@link PayPalGateway#outage}) calls fail immediately for
 * {@link #OUTAGE_PAUSE}, without going to PayPal: the sweep skips those rows (it does not expire them) and does not hold the session lock
 * waiting for timeouts. A success resets it.
 *
 * Assumptions to verify in the sandbox: the transaction {@code id} is the v1 sale id that the webhook carries (otherwise the recovered sale
 * and its late webhook would be recorded twice) and PayPal admits a window of {@link #WINDOW}.
 */
@Component
class SaleRecoveryImpl implements SaleRecovery {
    private static final Logger log = LoggerFactory.getLogger(SaleRecoveryImpl.class);
    /**
     * Constant: WINDOW
     *
     * Search window: more than a month (PayPal retries the webhook for a few days; the sweep runs every 6 h).
     */
    static final Duration WINDOW = Duration.ofDays(35);
    static final int OUTAGE_LIMIT = 5;
    static final Duration OUTAGE_PAUSE = Duration.ofMinutes(10);

    private final PayPalClient paypal;
    private final PayPalConfigProvider config;
    private final PaymentStore payments;
    private final PayPalWebhookService webhook;
    private final AtomicInteger outages = new AtomicInteger();
    private volatile Instant pausedUntil = Instant.MIN;

    SaleRecoveryImpl(PayPalClient paypal, PayPalConfigProvider config, PaymentStore payments, PayPalWebhookService webhook) {
        this.paypal = paypal; this.config = config; this.payments = payments; this.webhook = webhook;
    }

    /**
     * Function: recover
     *
     * Queries the subscription's transactions in the last 35 days ({@link #WINDOW}) and replays, through the webhook path, the
     * {@code COMPLETED} ones in USD that are not recorded here. With the outage cut-off open it throws {@code PAYPAL_ERROR} without going
     * to PayPal. A null or blank subscription returns 0.
     *
     * Parameters:
     *
     *    paypalSubscriptionId - Subscription id in PayPal.
     *
     * Returns:
     *
     *    How many sales were replayed.
     *
     * Throws:
     *
     *    DomainException - If PayPal fails or the outage cut-off is open.
     */
    @Override
    public int recover(String paypalSubscriptionId) {
        if (paypalSubscriptionId == null || paypalSubscriptionId.isBlank()) return 0;
        Instant now = Instant.now();
        if (now.isBefore(pausedUntil)) throw new DomainException(ErrorCode.PAYPAL_ERROR);   // cut-off open: without going to PayPal
        List<PayPalClient.Transaction> found;
        try {
            found = paypal.listTransactions(config.current(), paypalSubscriptionId, now.minus(WINDOW), now);
            outages.set(0);
        } catch (RuntimeException e) {
            if (PayPalGateway.outage(e) && outages.incrementAndGet() >= OUTAGE_LIMIT) {
                pausedUntil = Instant.now().plus(OUTAGE_PAUSE);
                outages.set(0);
                log.warn("Relleno de ventas: {} caídas seguidas de PayPal, se pausa {}", OUTAGE_LIMIT, OUTAGE_PAUSE);
            }
            throw e;
        }
        int replayed = 0;
        for (PayPalClient.Transaction t : found) {
            if (t.id().isBlank() || payments.bySaleId(t.id()).isPresent()) continue;
            String problem = !"COMPLETED".equals(t.status()) ? "estado " + t.status()
                    : !"USD".equals(t.currency()) ? "moneda «" + t.currency() + "»"
                    : t.grossCents() == null ? "sin importe legible"
                    : t.time() == null ? "sin hora de cobro legible"
                    : null;
            if (problem != null) {
                log.warn("Transacción {} de la suscripción PayPal {} sin registrar aquí ({}): no se recupera, revisar", t.id(), paypalSubscriptionId, problem);
                continue;
            }
            var sale = new PayPalSubscriptionHandler.Sale(t.id(), t.grossCents(), t.time(), t.feeCents(), true);
            String note = webhook.replaySale(paypalSubscriptionId, sale);
            log.warn("Venta {} de la suscripción PayPal {} recuperada por el repaso (no llegó su webhook){}", t.id(), paypalSubscriptionId,
                    note == null ? "" : ": " + note);
            replayed++;
        }
        return replayed;
    }

    /**
     * Function: resetOutages
     *
     * For tests only: closes the outage cut-off.
     */
    void resetOutages() {
        outages.set(0);
        pausedUntil = Instant.MIN;
    }
}
