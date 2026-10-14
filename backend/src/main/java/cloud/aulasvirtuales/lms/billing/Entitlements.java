package cloud.aulasvirtuales.lms.billing;

import java.util.UUID;

/** Puerta única del derecho de una institución. Caché de 30 s por institución, invalidada por {@link SubscriptionChanged}. */
public interface Entitlements {
    Entitlement current(UUID tenantId);
    /** La institución del contexto ({@code TenantContext.require()}). */
    Entitlement current();
    /** 403 {@code AI_NOT_IN_PLAN} si el plan vigente no incluye IA. */
    void requireAi();
}
