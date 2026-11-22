package cloud.aulasvirtuales.lms.billing.internal;

import cloud.aulasvirtuales.lms.billing.PayPalGateway;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Class: LateChargeRefunds
 *
 * Reembolso de los cobros tardíos (spec §4.1.3), de planes y de membresías: reembolso total en PayPal con la clave de idempotencia
 * {@code "late-" + venta} (un reintento devuelve el mismo reembolso) y, si PayPal lo acepta, el pago pasa a REFUNDED. Nunca dentro de
 * una transacción. No toca el libro mayor ni comprueba saldos: la tarifa que PayPal no devuelve la absorbe la plataforma.
 */
@Component
class LateChargeRefunds {

    private static final Logger log = LoggerFactory.getLogger(LateChargeRefunds.class);
    /**
     * Constant: MAX_PER_TICK
     *
     * Cobros tardíos que se reintentan por pasada del tic rápido.
     */
    static final int MAX_PER_TICK = 500;
    /**
     * Constant: MAX_CONSECUTIVE_FAILURES
     *
     * Caídas seguidas de PayPal (no rechazos de una venta) tras las que la pasada se detiene: una caída no sostiene el candado compartido durante horas.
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
     * Resultado de un intento: hecho, rechazado por PayPal para esa venta (4xx o reembolso fallido) o caída de PayPal.
     */
    enum Outcome { DONE, REFUSED, OUTAGE }

    /**
     * Function: refund
     *
     * Reembolsa el cobro tardío entero. {@link Outcome#DONE} si PayPal lo aceptó y el pago quedó REFUNDED; si no (registrado), queda
     * COMPLETED y el tic rápido lo reintenta con la misma clave. Nunca lanza.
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
     * Reintenta los cobros tardíos sin reembolsar, los más antiguos primero. Un rechazo propio de una venta se salta sin contar (no
     * bloquea a las más nuevas); tras {@link #MAX_CONSECUTIVE_FAILURES} caídas seguidas de PayPal la pasada se detiene.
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
