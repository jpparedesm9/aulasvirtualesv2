package cloud.aulasvirtuales.lms.billing.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.billing.SubscriptionChanged;
import cloud.aulasvirtuales.lms.billing.SubscriptionStatus;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/** Con {@code enforce-plan=true} (lo fuerza {@link BillingTestSupport}): el tope de usuarios del plan FREE (5) se ejerce de verdad. */
class UserSlotGuardTest extends BillingTestSupport {

    @Autowired ApplicationEventPublisher events;

    /** v2 subió el plan FREE a 30 usuarios activos: la institución recibe un plan de prueba de 5 plazas (el admin recién creado cuenta como activo). */
    @org.junit.jupiter.api.BeforeEach
    void fivePlaces() {
        superuser("INSERT INTO billing_plan (id, code, name, kind, max_users, monthly_price_cents, active, sort_order) VALUES ('00000000-0000-0000-0000-00000000b0a5', 'TINY5', 'Cinco', 'TIERED', 5, 500, false, 90) ON CONFLICT (code) DO NOTHING");
        Instant now = Instant.now();
        subs.insert(EntitlementServiceTest.sub(plans, t.tenantId(), "TINY5", SubscriptionStatus.ACTIVE, now.minusSeconds(1), now.plus(Duration.ofDays(30)), false));
        events.publishEvent(new SubscriptionChanged(t.tenantId()));
    }

    @org.junit.jupiter.api.AfterEach
    void dropTiny() {
        superuser("DELETE FROM tenant_subscription WHERE plan_id = '00000000-0000-0000-0000-00000000b0a5'", "DELETE FROM billing_plan WHERE code = 'TINY5'");
    }

    private MvcTestResult create(String name) {
        return api.post(admin, "/api/tenant/users", "{\"username\":\"%s\",\"email\":\"%s@slot.test\",\"displayName\":\"%s\",\"password\":\"ClaveUser123\"}"
                .formatted(name, name, name));
    }

    @Test
    void sixthUserOnFreePlanIsRejectedWithDetails() {
        for (int i = 1; i <= 4; i++) assertThat(create("user" + i).getResponse().getStatus()).isEqualTo(201);   // admin + 4 = 5
        MvcTestResult r = create("user5");
        assertThat(r.getResponse().getStatus()).isEqualTo(409);
        assertThat(TenantApi.body(r)).contains("PLAN_LIMIT_REACHED").contains("\"maxUsers\":5").contains("\"used\":5");
    }

    @Test
    void reactivatingASuspendedUserAlsoNeedsASlot() {
        String id = null;
        for (int i = 1; i <= 4; i++) {
            String created = TenantApi.json(create("user" + i), "$.user.id");
            if (i == 4) id = created;
        }
        assertThat(api.patch(admin, "/api/tenant/users/" + id, "{\"status\":\"SUSPENDED\"}").getResponse().getStatus()).isEqualTo(200);
        assertThat(create("user5").getResponse().getStatus()).isEqualTo(201);
        MvcTestResult r = api.patch(admin, "/api/tenant/users/" + id, "{\"status\":\"ACTIVE\"}");
        assertThat(r.getResponse().getStatus()).isEqualTo(409);
        assertThat(TenantApi.body(r)).contains("PLAN_LIMIT_REACHED");
    }

    @Test
    void leavingSuspendedViaPendingAlsoNeedsASlot() {
        String id = null;
        for (int i = 1; i <= 4; i++) {
            String created = TenantApi.json(create("user" + i), "$.user.id");
            if (i == 4) id = created;
        }
        assertThat(api.patch(admin, "/api/tenant/users/" + id, "{\"status\":\"SUSPENDED\"}").getResponse().getStatus()).isEqualTo(200);
        assertThat(create("user5").getResponse().getStatus()).isEqualTo(201);   // ocupa la plaza liberada: 5 de 5
        MvcTestResult r = api.patch(admin, "/api/tenant/users/" + id, "{\"status\":\"PENDING\"}");
        assertThat(r.getResponse().getStatus()).isEqualTo(409);
        assertThat(TenantApi.body(r)).contains("PLAN_LIMIT_REACHED");
    }

    @Test
    void pendingToActiveAtTheCapIsNotGated() {
        String id = null;
        for (int i = 1; i <= 4; i++) {
            String created = TenantApi.json(create("user" + i), "$.user.id");
            if (i == 4) id = created;
        }
        // 5 de 5; ACTIVE -> PENDING no cambia el conteo (PENDING cuenta) y PENDING -> ACTIVE tampoco
        assertThat(api.patch(admin, "/api/tenant/users/" + id, "{\"status\":\"PENDING\"}").getResponse().getStatus()).isEqualTo(200);
        assertThat(api.patch(admin, "/api/tenant/users/" + id, "{\"status\":\"ACTIVE\"}").getResponse().getStatus()).isEqualTo(200);
    }

    @Test
    void communityPlanHasNoLimit() {
        superuser("UPDATE tenant_subscription SET status = 'EXPIRED' WHERE tenant_id = '" + t.tenantId() + "'");
        Instant now = Instant.now();
        subs.insert(EntitlementServiceTest.sub(plans, t.tenantId(), "COMMUNITY", SubscriptionStatus.ACTIVE, now.minusSeconds(1), now.plus(Duration.ofDays(30)), false));
        events.publishEvent(new SubscriptionChanged(t.tenantId()));
        for (int i = 1; i <= 7; i++) assertThat(create("comm" + i).getResponse().getStatus()).isEqualTo(201);
    }

    @Test
    void concurrentCreatesNeverExceedTheLimit() throws Exception {
        for (int i = 1; i <= 3; i++) assertThat(create("user" + i).getResponse().getStatus()).isEqualTo(201);   // 4 de 5: queda un hueco
        CountDownLatch go = new CountDownLatch(1);
        AtomicInteger created = new AtomicInteger();
        AtomicInteger rejected = new AtomicInteger();
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            List<Future<?>> fs = new ArrayList<>();
            for (int i = 0; i < 4; i++) {
                String name = "race" + i;
                fs.add(pool.submit(() -> {
                    go.await();
                    int status = create(name).getResponse().getStatus();
                    if (status == 201) created.incrementAndGet();
                    else if (status == 409) rejected.incrementAndGet();
                    return null;
                }));
            }
            go.countDown();
            for (Future<?> f : fs) f.get(60, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }
        assertThat(created.get()).isEqualTo(1);
        assertThat(rejected.get()).isEqualTo(3);
    }
}
