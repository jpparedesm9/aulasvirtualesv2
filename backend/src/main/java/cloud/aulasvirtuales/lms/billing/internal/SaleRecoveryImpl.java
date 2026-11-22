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
 * {@link SaleRecovery} con {@code GET /v1/billing/subscriptions/{id}/transactions}. Solo se recuperan las transacciones
 * {@code COMPLETED} en USD con importe y hora legibles; el resto que aquí no consta se registra para revisarlo a mano. Sin la hora del
 * cobro no se recupera nada: el webhook trata una venta sin fecha como legítima, pero en un relleno eso podría conservar (y no
 * reembolsar) un cobro tardío. Una venta ya registrada (por el webhook o por un repaso anterior) se salta sin llamar a nada más.
 *
 * Corte por caídas: tras {@link #OUTAGE_LIMIT} caídas seguidas de PayPal ({@link PayPalGateway#outage}) las llamadas fallan al momento
 * durante {@link #OUTAGE_PAUSE}, sin ir a PayPal: el repaso salta esas filas (no las vence) y no sostiene el candado de sesión esperando
 * plazos. Un éxito lo reinicia.
 *
 * Supuestos por comprobar en sandbox: el {@code id} de la transacción es el id de la venta v1 que trae el webhook (si no, la venta
 * recuperada y su webhook tardío se registrarían dos veces) y PayPal admite una ventana de {@link #WINDOW}.
 */
@Component
class SaleRecoveryImpl implements SaleRecovery {
    private static final Logger log = LoggerFactory.getLogger(SaleRecoveryImpl.class);
    /**
     * Constant: WINDOW
     *
     * Ventana de búsqueda: más que un mes (PayPal reintenta el webhook unos días; el repaso pasa cada 6 h).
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
     * Consulta las transacciones de la suscripción en los últimos 35 días ({@link #WINDOW}) y reproduce, por el camino del webhook, las
     * {@code COMPLETED} en USD que aquí no constan. Con el corte por caídas abierto lanza {@code PAYPAL_ERROR} sin ir a PayPal. Una
     * suscripción nula o en blanco devuelve 0.
     *
     * Parameters:
     *
     *    paypalSubscriptionId - Id de la suscripción en PayPal.
     *
     * Returns:
     *
     *    Cuántas ventas se reprodujeron.
     *
     * Throws:
     *
     *    DomainException - Si PayPal falla o el corte por caídas está abierto.
     */
    @Override
    public int recover(String paypalSubscriptionId) {
        if (paypalSubscriptionId == null || paypalSubscriptionId.isBlank()) return 0;
        Instant now = Instant.now();
        if (now.isBefore(pausedUntil)) throw new DomainException(ErrorCode.PAYPAL_ERROR);   // corte abierto: sin ir a PayPal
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
     * Solo para pruebas: cierra el corte por caídas.
     */
    void resetOutages() {
        outages.set(0);
        pausedUntil = Instant.MIN;
    }
}
