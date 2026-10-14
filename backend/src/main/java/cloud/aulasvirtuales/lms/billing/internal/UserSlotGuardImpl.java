package cloud.aulasvirtuales.lms.billing.internal;

import cloud.aulasvirtuales.lms.billing.Entitlement;
import cloud.aulasvirtuales.lms.identity.UserSlotGuard;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Tope de usuarios del plan: bloqueo asesor por institución + conteo fresco. El derecho se calcula sin pasar por la caché: esta
 * llamada ocurre dentro de la transacción del alta, antes de insertar la cuenta, y cachear ese {@code usedUsers} dejaría un conteo
 * obsoleto (p. ej. 0 en una institución recién aprovisionada) durante el TTL de la caché.
 */
@Component
class UserSlotGuardImpl implements UserSlotGuard {

    private final EntitlementService entitlements;
    private final SubscriptionStore subs;

    UserSlotGuardImpl(EntitlementService entitlements, SubscriptionStore subs) {
        this.entitlements = entitlements;
        this.subs = subs;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void requireSlot() {
        UUID tenantId = TenantContext.require();
        Entitlement e = entitlements.compute(tenantId);
        if (e.unlimited()) return;
        subs.lockUsers(tenantId);
        int used = subs.countActiveUsers(tenantId);
        if (used >= e.maxUsers()) {
            throw new DomainException(ErrorCode.PLAN_LIMIT_REACHED, e.maxUsers(), used)
                    .withProperty("maxUsers", e.maxUsers()).withProperty("used", used).withProperty("planCode", e.planCode());
        }
    }
}
