package cloud.aulasvirtuales.lms.billing;

import java.time.Instant;
import java.util.UUID;

/**
 * Interface: PayPalSubscriptionHandler
 *
 * SPI para las suscripciones de PayPal que no son planes de plataforma (membresías, cobros B, R1). La implementa otro módulo;
 * billing la consulta sin depender de él. Todo corre en la hebra del webhook o del repaso, sin transacción abierta salvo
 * {@link #onPaymentReversed}; una excepción hace que el webhook responda 500 y PayPal reintente.
 */
public interface PayPalSubscriptionHandler {

    /**
     * Class: Sale
     *
     * Venta ya validada: id, importe en centavos (cabe en int) e instante del cobro. {@code feeCents} es la tarifa de PayPal
     * ({@code transaction_fee.value}); nula si el evento no la trae válida. {@code paidAtKnown = false}: el evento no traía una fecha
     * legible y {@code paidAt} es la hora de llegada; esa venta nunca se clasifica como cobro tardío (spec §4.1: se compara la hora del
     * cobro, nunca la de llegada).
     */
    record Sale(String saleId, int amountCents, Instant paidAt, Integer feeCents, boolean paidAtKnown) {
        /**
         * Function: Sale
         *
         * Venta con la fecha de cobro de PayPal.
         */
        public Sale(String saleId, int amountCents, Instant paidAt, Integer feeCents) { this(saleId, amountCents, paidAt, feeCents, true); }
    }

    /**
     * Class: Event
     *
     * Evento de una suscripción que billing no conoce. {@code subscriptionId} es el id de PayPal verificado ({@code resource.id} o
     * {@code billing_agreement_id}), nunca {@code custom_id}. {@code sale} solo en PAYMENT.SALE.COMPLETED y nula si la venta no
     * traía id o un importe válido.
     */
    record Event(String type, String subscriptionId, Sale sale) { }

    /**
     * Class: Reversal
     *
     * Reembolso ({@code REFUND}) o reversión ({@code REVERSAL}) de un pago de membresía; importe positivo en centavos. {@code externalRef}
     * identifica el reembolso en PayPal (id del reembolso, o id del evento en una reversión): un reenvío con la misma referencia no se
     * asienta dos veces.
     */
    record Reversal(UUID paymentId, UUID tenantId, String kind, long amountCents, String externalRef) { }

    /**
     * Class: Result
     *
     * {@code handled=false}: la suscripción no es de este manejador. {@code note} se guarda junto al evento (null = sin nota).
     */
    record Result(boolean handled, String note) {
        public static final Result NOT_MINE = new Result(false, null);
        public static Result handled(String note) { return new Result(true, note); }
    }

    /**
     * Function: onEvent
     *
     * Atiende un evento de PayPal de una suscripción que billing no conoce.
     *
     * Parameters:
     *
     *    event - El evento verificado.
     *
     * Returns:
     *
     *    {@link Result#NOT_MINE} si la suscripción no es de este manejador, o el desenlace con su nota.
     */
    Result onEvent(Event event);

    /**
     * Function: onPaymentReversed
     *
     * Se llama dentro de la transacción de billing, con la fila del pago bloqueada; después billing marca el pago REFUNDED si lo
     * reembolsado alcanza el bruto. Debe ser idempotente por {@code externalRef} (PayPal reenvía). Devuelve la nota que se guarda junto
     * al evento si el manejador no lo asienta ({@code null} = sin nota). Nunca se llama para un cobro tardío ({@code late_charge}, spec
     * §4.1.3): no entró en el libro mayor, así que billing lo marca REFUNDED sin asentar nada (lo absorbe la plataforma).
     *
     * Parameters:
     *
     *    reversal - El reembolso o la reversión a asentar.
     *
     * Returns:
     *
     *    La nota que se guarda junto al evento si no se asienta, o {@code null}.
     */
    String onPaymentReversed(Reversal reversal);

    /**
     * Function: sweep
     *
     * Barrido del repaso programado de billing, bajo su candado de sesión y sin transacción exterior.
     */
    void sweep();

    /**
     * Function: retryPendingCancels
     *
     * Tic rápido de billing (cada 10 minutos por defecto), bajo el mismo candado de sesión que el repaso y sin transacción exterior:
     * reintenta en PayPal las bajas pedidas que aún no están confirmadas. El fallo de una suscripción no debe abortar el resto, pero
     * tras 5 caídas seguidas de PayPal ({@link PayPalGateway#outage}) la pasada debe detenerse (el resto espera al siguiente tic): el
     * candado es compartido. Un rechazo propio de una fila (4xx) se salta sin contar, para que no bloquee a las más nuevas. Los
     * reembolsos de los cobros tardíos no pasan por aquí: los reintenta billing en el mismo tic (son pagos suyos).
     */
    void retryPendingCancels();
}
