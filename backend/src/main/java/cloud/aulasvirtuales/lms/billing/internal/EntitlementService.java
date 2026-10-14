package cloud.aulasvirtuales.lms.billing.internal;

import cloud.aulasvirtuales.lms.billing.Entitlement;
import cloud.aulasvirtuales.lms.billing.Entitlements;
import cloud.aulasvirtuales.lms.billing.PlanKind;
import cloud.aulasvirtuales.lms.billing.SubscriptionChanged;
import cloud.aulasvirtuales.lms.billing.SubscriptionStatus;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;

/**
 * Derecho derivado de la suscripción vigente (spec §3). PAST_DUE conserva el derecho durante la gracia; vencida, cancelada o sin
 * fila ⇒ plan FREE. El conteo de usuarios corre bajo la institución ({@code runAs}) porque {@code app_user} tiene RLS.
 * Con {@code app.billing.enforce-plan=false} el plan, el estado y el periodo siguen siendo los reales, pero no limita: sin tope
 * de usuarios y con IA y venta habilitadas (solo para entornos de prueba o de transición).
 */
@Service
class EntitlementService implements Entitlements {

    private final SubscriptionStore subs;
    private final BillingPlanStore plans;
    private final BillingSettings settings;
    private final boolean enforce;
    private final Cache<UUID, Entitlement> cache = Caffeine.newBuilder().expireAfterWrite(Duration.ofSeconds(30)).maximumSize(10_000).build();

    EntitlementService(SubscriptionStore subs, BillingPlanStore plans, BillingSettings settings,
                       @Value("${app.billing.enforce-plan:true}") boolean enforce) {
        this.subs = subs;
        this.plans = plans;
        this.settings = settings;
        this.enforce = enforce;
    }

    @Override
    public Entitlement current(UUID tenantId) { return cache.get(tenantId, this::compute); }

    @Override
    public Entitlement current() { return current(TenantContext.require()); }

    @Override
    public void requireAi() {
        if (!current().aiEnabled()) throw new DomainException(ErrorCode.AI_NOT_IN_PLAN);
    }

    @EventListener
    void onChanged(SubscriptionChanged e) { cache.invalidate(e.tenantId()); }

    void invalidate(UUID tenantId) { cache.invalidate(tenantId); }

    Entitlement compute(UUID tenantId) {
        Instant now = Instant.now();
        // Cada llamada al store abre su propia transacción JPA al ser invocada, ya bajo runAs: así la conexión lleva app.tenant_id.
        int used = TenantContext.runAs(tenantId, () -> subs.countActiveUsers(tenantId));
        Optional<SubscriptionStore.Sub> current = subs.currentOf(tenantId, now).filter(s -> inForce(s, now));
        if (current.isEmpty()) {
            BillingPlanStore.Plan free = plans.free();
            return new Entitlement(free.code(), PlanKind.FREE, enforce ? free.maxUsers() : null, used, !enforce, !enforce, null, null, false);
        }
        SubscriptionStore.Sub s = current.get();
        BillingPlanStore.Plan p = plans.byId(s.planId()).orElseThrow();
        return new Entitlement(p.code(), p.kind(), enforce ? p.maxUsers() : null, used, true,
                !enforce || p.kind() == PlanKind.COMMUNITY, s.status(), s.currentPeriodEnd(), s.cancelAtPeriodEnd());
    }

    /**
     * ACTIVE: hasta el fin del periodo, salvo que PayPal la renueve (sin cancelar) y el aviso venga con retraso: entonces sigue
     * valiendo y el repaso la concilia. PAST_DUE: hasta el fin del periodo más la gracia.
     */
    private boolean inForce(SubscriptionStore.Sub s, Instant now) {
        if (s.currentPeriodEnd() == null) return s.status() == SubscriptionStatus.ACTIVE;
        if (s.status() == SubscriptionStatus.PAST_DUE) return !now.isAfter(s.currentPeriodEnd().plus(Duration.ofDays(settings.graceDays())));
        return !now.isAfter(s.currentPeriodEnd()) || !s.cancelAtPeriodEnd();
    }
}
