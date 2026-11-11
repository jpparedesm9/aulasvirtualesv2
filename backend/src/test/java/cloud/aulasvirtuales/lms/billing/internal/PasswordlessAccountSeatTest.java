package cloud.aulasvirtuales.lms.billing.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.billing.SubscriptionChanged;
import cloud.aulasvirtuales.lms.billing.SubscriptionStatus;
import cloud.aulasvirtuales.lms.identity.NewUserWithoutPassword;
import cloud.aulasvirtuales.lms.identity.UserAccounts;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;

/** Con la imposición del plan activa, el alta sin contraseña también pasa por el tope de usuarios (ADR-0062). */
class PasswordlessAccountSeatTest extends BillingTestSupport {

    @Autowired ApplicationEventPublisher events;
    @Autowired UserAccounts accounts;

    @BeforeEach
    void fivePlaces() {
        superuser("INSERT INTO billing_plan (id, code, name, kind, max_users, monthly_price_cents, active, sort_order) VALUES ('00000000-0000-0000-0000-00000000b0a6', 'TINY5B', 'Cinco', 'TIERED', 5, 500, false, 91) ON CONFLICT (code) DO NOTHING");
        Instant now = Instant.now();
        subs.insert(EntitlementServiceTest.sub(plans, t.tenantId(), "TINY5B", SubscriptionStatus.ACTIVE, now.minusSeconds(1), now.plus(Duration.ofDays(30)), false));
        events.publishEvent(new SubscriptionChanged(t.tenantId()));
    }

    @AfterEach
    void dropTiny() {
        superuser("DELETE FROM tenant_subscription WHERE plan_id = '00000000-0000-0000-0000-00000000b0a6'", "DELETE FROM billing_plan WHERE code = 'TINY5B'");
    }

    private void create(int n) {
        TenantContext.runAs(t.tenantId(), () -> accounts.createWithoutPassword(
                new NewUserWithoutPassword("cupo" + n, "cupo" + n + "@seat.test", "Cupo " + n, "es")));
    }

    @Test
    void theSeatGuardStillApplies() {
        for (int i = 1; i <= 4; i++) create(i);   // el admin + 4 = 5 de 5
        DomainException e = org.junit.jupiter.api.Assertions.assertThrows(DomainException.class, () -> create(5));
        assertThat(e.code()).isEqualTo(ErrorCode.PLAN_LIMIT_REACHED);
    }
}
