package cloud.aulasvirtuales.lms.billing;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.time.Instant;

/**
 * Interface: PayPalGateway
 *
 * PayPal (Subscriptions v1) para otros módulos (membresías, cobros B): delega en el cliente y la configuración de billing. Toda
 * llamada es HTTP y nunca debe hacerse dentro de una transacción de base de datos. Sin credenciales lanza
 * {@code DomainException(PAYPAL_NOT_CONFIGURED)}; si PayPal falla, {@code DomainException(PAYPAL_ERROR)} con la propiedad
 * {@code status} (HTTP de PayPal; 404 = PayPal no conoce la suscripción).
 */
public interface PayPalGateway {

    /**
     * Class: RemoteSubscription
     *
     * La suscripción tal como la ve PayPal: id, estado, enlace de aprobación, inicio, próximo cobro y plan.
     */
    record RemoteSubscription(String id, String status, String approveUrl, Instant startTime, Instant nextBillingTime, String planId) { }

    /**
     * Function: configured
     *
     * Si hay credenciales de PayPal configuradas.
     */
    boolean configured();

    /**
     * Function: createMonthlyPlan
     *
     * Plan mensual en el producto común de la plataforma (lo crea si falta). Precio en centavos USD (> 0); nombre ≤ 127 caracteres.
     *
     * Parameters:
     *
     *    name       - Nombre del plan en PayPal.
     *    priceCents - Precio mensual en centavos de dólar.
     *
     * Returns:
     *
     *    El id del plan en PayPal.
     */
    String createMonthlyPlan(String name, int priceCents);

    /**
     * Class: RefundResult
     *
     * Reembolso de una venta: id del reembolso en PayPal e importe devuelto en centavos USD.
     */
    record RefundResult(String refundId, int amountCents) { }

    /**
     * Function: createSubscription
     *
     * Crea una suscripción pendiente de aprobación del suscriptor.
     *
     * Parameters:
     *
     *    planId    - Plan de PayPal.
     *    customId  - Referencia propia que PayPal devuelve en sus eventos.
     *    returnUrl - Adónde vuelve el suscriptor tras aprobar.
     *    cancelUrl - Adónde vuelve si cancela.
     *
     * Returns:
     *
     *    La suscripción creada, con su enlace de aprobación.
     */
    RemoteSubscription createSubscription(String planId, String customId, String returnUrl, String cancelUrl);

    /**
     * Function: createSubscription
     *
     * Como {@link #createSubscription(String, String, String, String)} pero el primer cobro es en {@code startTime} (futuro; {@code null} = ya).
     */
    RemoteSubscription createSubscription(String planId, String customId, Instant startTime, String returnUrl, String cancelUrl);

    /**
     * Function: refundSale
     *
     * Reembolso total de una venta de suscripción (id v1 de {@code PAYMENT.SALE.COMPLETED}). La misma {@code idempotencyKey} devuelve el
     * mismo reembolso. Un fallo lanza {@code DomainException(PAYPAL_ERROR)} con la propiedad {@code status}; también si PayPal devuelve
     * el reembolso en un estado que no es {@code completed} ni {@code pending} (sin {@code status}: el HTTP fue correcto). Ver
     * https://developer.paypal.com/api/deprecated/payments/v1/sale-refund (Refund sale).
     *
     * Parameters:
     *
     *    saleId         - Id v1 de la venta ({@code PAYMENT.SALE.COMPLETED}).
     *    idempotencyKey - Misma clave, mismo reembolso.
     *
     * Returns:
     *
     *    El id del reembolso y el importe devuelto.
     *
     * Throws:
     *
     *    DomainException - {@code PAYPAL_ERROR} con la propiedad {@code status}, o {@code PAYPAL_NOT_CONFIGURED} sin credenciales.
     */
    RefundResult refundSale(String saleId, String idempotencyKey);

    /**
     * Function: getSubscription
     *
     * Consulta la suscripción en PayPal. Un 404 de PayPal ({@code PAYPAL_ERROR} con {@code status} 404) significa que no la conoce.
     */
    RemoteSubscription getSubscription(String id);

    /**
     * Function: outage
     *
     * ¿El fallo parece una caída de PayPal (cuenta para el tope de fallos seguidos de los reintentos) o un rechazo propio de esa fila?
     * Rechazo de la fila: {@code PAYPAL_ERROR} con un {@code status} 4xx (salvo 408 y 429), o un reembolso que PayPal devolvió fallido
     * o cancelado (propiedad {@code refundState}). Todo lo demás (tiempo agotado, sin respuesta, sin {@code status}, 5xx, 408, límite de
     * peticiones 429, sin configurar) es caída: con PayPal limitando, la pasada debe detenerse, no recorrer todas las filas.
     *
     * Parameters:
     *
     *    e - El fallo de una llamada a PayPal.
     *
     * Returns:
     *
     *    Verdadero si es caída (cuenta para el tope de fallos seguidos); falso si es un rechazo propio de esa fila.
     */
    static boolean outage(RuntimeException e) {
        if (!(e instanceof DomainException d) || d.code() != ErrorCode.PAYPAL_ERROR) return true;
        if (d.properties().containsKey("refundState")) return false;
        if (!(d.properties().get("status") instanceof Integer status)) return true;
        return status == 408 || status == 429 || status < 400 || status >= 500;
    }

    /**
     * Function: cancelSubscription
     *
     * PayPal solo admite cancelar ACTIVE o SUSPENDED: con cualquier otro estado responde 422 y aquí se lanza PAYPAL_ERROR.
     *
     * Parameters:
     *
     *    id     - Id de la suscripción en PayPal.
     *    reason - Motivo que se envía a PayPal.
     */
    void cancelSubscription(String id, String reason);
}
