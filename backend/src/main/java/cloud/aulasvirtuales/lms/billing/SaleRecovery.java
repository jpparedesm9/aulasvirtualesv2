package cloud.aulasvirtuales.lms.billing;

/**
 * Interface: SaleRecovery
 *
 * Relleno de ventas perdidas (ADR-0121): PayPal reintenta {@code PAYMENT.SALE.COMPLETED} unos días y luego lo da por perdido. Sin la
 * venta, una renovación cobrada antes de la baja o una sucesora ya empezada vencen aunque se pagaron, y una membresía no asienta su
 * cobro en el libro mayor. El repaso pregunta a PayPal por las ventas recientes de cada suscripción abierta y las que aquí no constan
 * entran por el mismo camino que el webhook (plan de plataforma o el manejador de su módulo): idempotente por id de venta, con las
 * mismas reglas de cobro tardío y de cobro legítimo previo a la baja.
 *
 * Llamada HTTP a PayPal: nunca dentro de una transacción de base de datos. Si PayPal falla lanza
 * {@code DomainException(PAYPAL_ERROR)} (o {@code PAYPAL_NOT_CONFIGURED}).
 */
public interface SaleRecovery {

    /**
     * Function: recover
     *
     * Ventas {@code COMPLETED} de la suscripción de PayPal en los últimos días que aquí no constan, procesadas como si hubiera llegado
     * su webhook. Devuelve cuántas se procesaron (0 si no faltaba ninguna).
     *
     * Parameters:
     *
     *    paypalSubscriptionId - Id de la suscripción en PayPal.
     *
     * Returns:
     *
     *    Cuántas ventas se procesaron.
     *
     * Throws:
     *
     *    DomainException - {@code PAYPAL_ERROR} (o {@code PAYPAL_NOT_CONFIGURED}) si PayPal falla.
     */
    int recover(String paypalSubscriptionId);
}
