package cloud.aulasvirtuales.lms.billing.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.billing.SubscriptionChanged;
import cloud.aulasvirtuales.lms.billing.SubscriptionStatus;
import cloud.aulasvirtuales.lms.identity.NewUserWithoutPassword;
import cloud.aulasvirtuales.lms.identity.UserAccounts;
import cloud.aulasvirtuales.lms.identity.UserSlotGuard;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.time.Duration;
import java.time.Instant;
import java.util.OptionalInt;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;

/** Cupos libres al momento para la carga masiva: mismo recuento sin caché que {@code requireSlot} (ADR-0062, ADR-0101). */
class FreeSeatsTest extends BillingTestSupport {

    @Autowired ApplicationEventPublisher events;
    @Autowired UserAccounts accounts;
    @Autowired UserSlotGuard guard;

    @BeforeEach
    void fivePlaces() {
        superuser("INSERT INTO billing_plan (id, code, name, kind, max_users, monthly_price_cents, active, sort_order) VALUES ('00000000-0000-0000-0000-00000000b0a7', 'TINY5C', 'Cinco', 'TIERED', 5, 500, false, 92) ON CONFLICT (code) DO NOTHING");
        Instant now = Instant.now();
        subs.insert(EntitlementServiceTest.sub(plans, t.tenantId(), "TINY5C", SubscriptionStatus.ACTIVE, now.minusSeconds(1), now.plus(Duration.ofDays(30)), false));
        events.publishEvent(new SubscriptionChanged(t.tenantId()));
    }

    @AfterEach
    void dropTiny() {
        superuser("DELETE FROM tenant_subscription WHERE plan_id = '00000000-0000-0000-0000-00000000b0a7'", "DELETE FROM billing_plan WHERE code = 'TINY5C'");
    }

    private OptionalInt free() { return TenantContext.runAs(t.tenantId(), guard::freeSeats); }

    private void create(int n) {
        TenantContext.runAs(t.tenantId(), () -> accounts.createWithoutPassword(
                new NewUserWithoutPassword("libre" + n, "libre" + n + "@free.test", "Libre " + n, "es")));
    }

    @Test
    void freeSeatsAreTheCapMinusTheMonthlyActiveUsers() {
        assertThat(free()).hasValue(4);   // el admin recién creado ocupa 1 de 5
        create(1);
        create(2);
        assertThat(free()).hasValue(2);
    }

    @Test
    void anUnlimitedPlanHasNoFreeSeatCount() {
        superuser("UPDATE billing_plan SET max_users = NULL WHERE code = 'TINY5C'");
        assertThat(free()).isEmpty();
    }

    @Test
    void theCountIsFreshNotCached() {
        assertThat(free()).hasValue(4);
        create(1);
        assertThat(free()).hasValue(3);
        create(2);
        assertThat(free()).hasValue(2);
    }

    @Test
    void neverNegative() {
        for (int i = 1; i <= 4; i++) create(i);   // 5 de 5
        assertThat(free()).hasValue(0);
        superuser("UPDATE billing_plan SET max_users = 2 WHERE code = 'TINY5C'");   // el tope baja por debajo de lo usado
        assertThat(free()).hasValue(0);
    }
}
