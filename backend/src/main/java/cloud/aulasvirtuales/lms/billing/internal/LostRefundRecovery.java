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
 * Reembolsos perdidos de membresías (ADR-0122). Si no llega el {@code PAYMENT.SALE.REFUNDED} de un cobro de membresía, el saldo de la
 * institución no baja y, pasados {@code billing.hold_days}, podría retirar dinero ya devuelto al socio. Una vez al día se pregunta a
 * PayPal el estado de cada cobro de membresía aún COMPLETED pagado en los últimos {@code hold_days} + {@link #MARGIN} días
 * ({@code GET /v1/payments/sale/{id}}):
 *
 * - {@code refunded}: se aplica el reembolso entero por el mismo camino que el webhook (débito en el libro mayor, nunca más que el
 *   pago; el pago pasa a REFUNDED). Si el webhook llega después no debita más.
 * - {@code partially_refunded}: PayPal no dice cuánto; no se adivina, se registra para revisarlo a mano.
 * - Cualquier otro distinto de {@code completed}: se registra para revisarlo.
 *
 * Los planes de la plataforma no se repasan: su reembolso no mueve saldo. Nunca dentro de una transacción; en una sola réplica
 * ({@link SessionTryLock}); tras {@link #MAX_CONSECUTIVE_OUTAGES} caídas seguidas de PayPal la pasada se detiene.
 *
 * Supuesto por comprobar en sandbox: una venta de suscripción reembolsada responde {@code state = refunded} con el mismo id de venta.
 */
@Component
public class LostRefundRecovery {
    private static final Logger log = LoggerFactory.getLogger(LostRefundRecovery.class);
    /**
     * Constant: MARGIN
     *
     * Días de más sobre {@code hold_days}: cubre un retraso del repaso y un cambio del ajuste.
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
     * Pasada diaria programada ({@code app.billing.lost-refunds-delay}, 24 h por omisión) bajo el candado de sesión
     * {@code billing:lost-refunds}: una sola réplica a la vez. Un fallo se registra y no se propaga.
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
     * Una pasada sin candado (las pruebas la llaman directamente). Devuelve cuántos reembolsos se recuperaron. Nunca lanza por PayPal.
     *
     * Returns:
     *
     *    Cuántos reembolsos totales se recuperaron.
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
