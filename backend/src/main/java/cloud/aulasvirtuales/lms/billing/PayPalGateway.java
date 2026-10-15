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

    RemoteSubscription createSubscription(String planId, String customId, String returnUrl, String cancelUrl);

    RemoteSubscription getSubscription(String id);

    /** PayPal solo admite cancelar ACTIVE o SUSPENDED: con cualquier otro estado responde 422 y aquí se lanza PAYPAL_ERROR. */
    void cancelSubscription(String id, String reason);
}
