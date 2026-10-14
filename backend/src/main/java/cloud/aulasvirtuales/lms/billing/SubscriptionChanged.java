package cloud.aulasvirtuales.lms.billing;

import java.util.UUID;

/** La suscripción de la institución cambió (alta, activación, vencimiento, cancelación, cupón): invalida el derecho cacheado. */
public record SubscriptionChanged(UUID tenantId) { }
