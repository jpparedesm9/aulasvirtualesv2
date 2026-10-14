package cloud.aulasvirtuales.lms.billing.internal.web;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.billing.internal.BillingTestSupport;
import cloud.aulasvirtuales.lms.billing.internal.PaymentStore;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

class PlatformBillingControllerTest extends BillingTestSupport {

    @Autowired PaymentStore payments;

    @Test
    void listsTenantsWithTheirPlanAndFiltersByQueryAndStatus() {
        MvcTestResult r = platformGet("/api/platform/billing/subscriptions?query=" + t.slug());
        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        assertThat(TenantApi.body(r)).contains("\"slug\":\"" + t.slug() + "\"").contains("\"planCode\":\"FREE\"").contains("\"usedUsers\":1");
        assertThat(TenantApi.body(platformGet("/api/platform/billing/subscriptions?status=ACTIVE&query=" + t.slug()))).doesNotContain(t.slug());
        assertThat(TenantApi.body(platformGet("/api/platform/billing/subscriptions?status=FREE&query=" + t.slug()))).contains(t.slug());
        // blanco = sin filtro; size fuera de rango se acota en vez de fallar
        assertThat(platformGet("/api/platform/billing/subscriptions?status=&query=&page=-3&size=100000").getResponse().getStatus()).isEqualTo(200);
    }

    @Test
    void manualSubscriptionGrantsAPlanAndRevokeExpiresIt() {
        String end = Instant.now().plusSeconds(86_400L * 90).toString();
        MvcTestResult r = platformPost("/api/platform/billing/tenants/" + t.tenantId() + "/subscription",
                "{\"planCode\":\"PRO\",\"period\":\"ANNUAL\",\"periodEnd\":\"" + end + "\",\"note\":\"factura 2026-017\"}");
        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        assertThat(TenantApi.<String>json(api.get(admin, "/api/tenant/billing"), "$.entitlement.planCode")).isEqualTo("PRO");
        MvcTestResult detail = platformGet("/api/platform/billing/tenants/" + t.tenantId());
        assertThat(TenantApi.<String>json(detail, "$.current.source")).isEqualTo("MANUAL");
        assertThat(TenantApi.body(detail)).contains("factura 2026-017").contains("\"planCode\":\"PRO\"");
        assertThat(platformDelete("/api/platform/billing/tenants/" + t.tenantId() + "/subscription").getResponse().getStatus()).isEqualTo(200);
        assertThat(TenantApi.<String>json(api.get(admin, "/api/tenant/billing"), "$.entitlement.planCode")).isEqualTo("FREE");
        assertThat(platformDelete("/api/platform/billing/tenants/" + t.tenantId() + "/subscription").getResponse().getStatus()).isEqualTo(409);
        assertThat(TenantApi.body(platformGet("/api/platform/audit?limit=5"))).contains("billing.subscription.manual").contains("billing.subscription.revoke");
        assertThat(platformPost("/api/platform/billing/tenants/" + UUID.randomUUID() + "/subscription", "{\"planCode\":\"PRO\",\"period\":\"MONTHLY\",\"periodEnd\":\"" + end + "\"}").getResponse().getStatus()).isEqualTo(404);
    }

    @Test
    void manualSubscriptionRejectsFreePlanUnknownPlanPastEndAndAnnualOnMonthlyOnlyPlan() {
        String uri = "/api/platform/billing/tenants/" + t.tenantId() + "/subscription";
        String end = Instant.now().plusSeconds(86_400L * 30).toString();
        assertThat(platformPost(uri, "{\"planCode\":\"FREE\",\"period\":\"MONTHLY\",\"periodEnd\":\"" + end + "\"}").getResponse().getStatus()).isEqualTo(422);
        assertThat(platformPost(uri, "{\"planCode\":\"NOPE\",\"period\":\"MONTHLY\",\"periodEnd\":\"" + end + "\"}").getResponse().getStatus()).isEqualTo(422);
        assertThat(platformPost(uri, "{\"planCode\":\"PRO\",\"period\":\"MONTHLY\",\"periodEnd\":\"2020-01-01T00:00:00Z\"}").getResponse().getStatus()).isEqualTo(422);
        assertThat(platformPost(uri, "{\"planCode\":\"PRO\",\"period\":\"MONTHLY\"}").getResponse().getStatus()).isEqualTo(422);
        String code = "MON" + UUID.randomUUID().toString().replace("-", "").substring(0, 6).toUpperCase();
        MvcTestResult created = platformPost("/api/platform/billing/plans", "{\"code\":\"" + code + "\",\"name\":\"Solo mensual\",\"kind\":\"TIERED\",\"maxUsers\":5,"
                + "\"monthlyPriceCents\":1000,\"annualAllowed\":false,\"active\":true}");
        assertThat(created.getResponse().getStatus()).isEqualTo(201);
        try {
            assertThat(platformPost(uri, "{\"planCode\":\"" + code + "\",\"period\":\"ANNUAL\",\"periodEnd\":\"" + end + "\"}").getResponse().getStatus()).isEqualTo(422);
            assertThat(platformPost(uri, "{\"planCode\":\"" + code + "\",\"period\":\"MONTHLY\",\"periodEnd\":\"" + end + "\"}").getResponse().getStatus()).isEqualTo(200);
            platformPatch("/api/platform/billing/plans/" + TenantApi.<String>json(created, "$.id"), "{\"active\":false}");
            assertThat(platformPost(uri, "{\"planCode\":\"" + code + "\",\"period\":\"MONTHLY\",\"periodEnd\":\"" + end + "\"}").getResponse().getStatus()).isEqualTo(422);
        } finally {
            superuser("DELETE FROM tenant_subscription WHERE plan_id IN (SELECT id FROM billing_plan WHERE code = '" + code + "')",
                    "DELETE FROM billing_plan WHERE code = '" + code + "'");
        }
    }

    @Test
    void paymentsHistoryFiltersAndRefundIsManualAndIdempotent() {
        UUID pay = UUID.randomUUID();
        payments.insertIfAbsent(new PaymentStore.Payment(pay, t.tenantId(), null, "PLATFORM_PLAN", 5000, "SALE-X1-" + pay, "COMPLETED", Instant.now(), null));
        MvcTestResult r = platformGet("/api/platform/billing/payments?tenantId=" + t.tenantId());
        assertThat(TenantApi.body(r)).contains("\"amountCents\":5000").contains(t.slug());
        assertThat(TenantApi.body(platformGet("/api/platform/billing/payments?tenantId=" + t.tenantId() + "&from=2030-01-01T00:00:00Z"))).doesNotContain("\"amountCents\":5000");
        assertThat(platformPost("/api/platform/billing/payments/" + pay + "/refunded", "{}").getResponse().getStatus()).isEqualTo(200);
        assertThat(platformPost("/api/platform/billing/payments/" + pay + "/refunded", "{}").getResponse().getStatus()).isEqualTo(409);
        assertThat(TenantApi.body(platformGet("/api/platform/billing/payments?tenantId=" + t.tenantId()))).contains("\"status\":\"REFUNDED\"");
        assertThat(TenantApi.body(platformGet("/api/platform/audit?limit=5"))).contains("billing.payment.refunded");
        assertThat(platformPost("/api/platform/billing/payments/" + UUID.randomUUID() + "/refunded", "{}").getResponse().getStatus()).isEqualTo(404);
    }

    @Test
    void tenantAdminCannotReachThePortalBillingEndpoints() {
        String id = t.tenantId().toString();
        for (String uri : new String[] {"/api/platform/billing/subscriptions", "/api/platform/billing/tenants/" + id, "/api/platform/billing/payments"}) {
            assertThat(api.get(admin, uri).getResponse().getStatus()).as(uri).isIn(401, 403);
        }
        assertThat(api.post(admin, "/api/platform/billing/tenants/" + id + "/subscription",
                "{\"planCode\":\"PRO\",\"period\":\"MONTHLY\",\"periodEnd\":\"" + Instant.now().plusSeconds(86_400) + "\"}").getResponse().getStatus()).isIn(401, 403);
        assertThat(api.delete(admin, "/api/platform/billing/tenants/" + id + "/subscription").getResponse().getStatus()).isIn(401, 403);
        assertThat(api.post(admin, "/api/platform/billing/payments/" + UUID.randomUUID() + "/refunded", "{}").getResponse().getStatus()).isIn(401, 403);
    }
}
