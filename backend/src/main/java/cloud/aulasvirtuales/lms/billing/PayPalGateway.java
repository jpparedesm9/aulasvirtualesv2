package cloud.aulasvirtuales.lms.billing;

import java.time.Instant;

/**
 * PayPal (Subscriptions v1) para otros módulos (membresías, cobros B): delega en el cliente y la configuración de billing. Toda
 * llamada es HTTP y nunca debe hacerse dentro de una transacción de base de datos. Sin credenciales lanza
 * {@code DomainException(PAYPAL_NOT_CONFIGURED)}; si PayPal falla, {@code DomainException(PAYPAL_ERROR)} con la propiedad
 * {@code status} (HTTP de PayPal; 404 = PayPal no conoce la suscripción).
 */
public interface PayPalGateway {

    record RemoteSubscription(String id, String status, String approveUrl, Instant startTime, Instant nextBillingTime, String planId) { }

    boolean configured();

    /** Plan mensual en el producto común de la plataforma (lo crea si falta). Precio en centavos USD (> 0); nombre ≤ 127 caracteres. */
    String createMonthlyPlan(String name, int priceCents);

    /** Reembolso de una venta: id del reembolso en PayPal e importe devuelto en centavos USD. */
    record RefundResult(String refundId, int amountCents) { }

    RemoteSubscription createSubscription(String planId, String customId, String returnUrl, String cancelUrl);

    /** Como {@link #createSubscription(String, String, String, String)} pero el primer cobro es en {@code startTime} (futuro; {@code null} = ya). */
    RemoteSubscription createSubscription(String planId, String customId, Instant startTime, String returnUrl, String cancelUrl);

    /**
     * Reembolso total de una venta de suscripción (id v1 de {@code PAYMENT.SALE.COMPLETED}). La misma {@code idempotencyKey} devuelve el
     * mismo reembolso. Un fallo lanza {@code DomainException(PAYPAL_ERROR)} con la propiedad {@code status}; también si PayPal devuelve
     * el reembolso en un estado que no es {@code completed} ni {@code pending} (sin {@code status}: el HTTP fue correcto). Ver
     * <a href="https://developer.paypal.com/api/deprecated/payments/v1/sale-refund">Refund sale</a>.
     */
    RefundResult refundSale(String saleId, String idempotencyKey);

    RemoteSubscription getSubscription(String id);

    /** PayPal solo admite cancelar ACTIVE o SUSPENDED: con cualquier otro estado responde 422 y aquí se lanza PAYPAL_ERROR. */
    void cancelSubscription(String id, String reason);
}
