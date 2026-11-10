package cloud.aulasvirtuales.lms.billing.internal;

import cloud.aulasvirtuales.lms.billing.PayPalGateway;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Reembolso de los cobros tardíos (spec §4.1.3), de planes y de membresías: reembolso total en PayPal con la clave de idempotencia
 * {@code "late-" + venta} (un reintento devuelve el mismo reembolso) y, si PayPal lo acepta, el pago pasa a REFUNDED. Nunca dentro de
 * una transacción. No toca el libro mayor ni comprueba saldos: la tarifa que PayPal no devuelve la absorbe la plataforma.
 */
@Component
class LateChargeRefunds {

    private static final Logger log = LoggerFactory.getLogger(LateChargeRefunds.class);
    /** Cobros tardíos que se reintentan por pasada del tic rápido. */
    static final int MAX_PER_TICK = 500;
    /** Fallos seguidos de PayPal tras los que la pasada se detiene: una caída no sostiene el candado compartido durante horas. */
    static final int MAX_CONSECUTIVE_FAILURES = 5;

    private final PayPalGateway paypal;
    private final PaymentStore payments;

    LateChargeRefunds(PayPalGateway paypal, PaymentStore payments) {
        this.paypal = paypal;
        this.payments = payments;
    }

    static String idempotencyKey(String saleId) { return "late-" + saleId; }

    /**
     * Reembolsa el cobro tardío entero. {@code true} si PayPal lo aceptó y el pago quedó REFUNDED; {@code false} (registrado) si falló:
     * queda COMPLETED y el tic rápido lo reintenta con la misma clave.
     */
    boolean refund(UUID paymentId, String saleId) {
        try {
            PayPalGateway.RefundResult r = paypal.refundSale(saleId, idempotencyKey(saleId));
            payments.markRefunded(paymentId);
            log.info("Cobro tardío {} reembolsado en PayPal ({}); lo absorbe la plataforma", paymentId, r.refundId());
            return true;
        } catch (RuntimeException e) {
            log.warn("Cobro tardío {}: reembolso en PayPal no hecho ({}); lo reintenta el tic", paymentId, e.getClass().getSimpleName());
            return false;
        }
    }

    /** Reintenta los cobros tardíos sin reembolsar, los más antiguos primero; se detiene tras {@link #MAX_CONSECUTIVE_FAILURES} fallos seguidos. */
    void retryPending() {
        int failures = 0;
        for (PaymentStore.LateCharge c : payments.lateChargesToRefund(MAX_PER_TICK)) {
            if (refund(c.paymentId(), c.paypalSaleId())) {
                failures = 0;
            } else if (++failures >= MAX_CONSECUTIVE_FAILURES) {
                log.warn("Reembolso de cobros tardíos: {} fallos seguidos de PayPal; el resto espera al siguiente tic", failures);
                return;
            }
        }
    }
}
