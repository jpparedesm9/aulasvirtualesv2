package cloud.aulasvirtuales.lms.billing.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.billing.SubscriptionStatus;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/** Puerta de IA con el plan aplicado de verdad. v2 (ADR-0101): el plan gratuito incluye IA con cupo; un plan con cupo 0 responde NOT_IN_PLAN. */
class AiGateTest extends BillingTestSupport {

    @AfterEach
    void dropNoAiPlan() {
        superuser("DELETE FROM tenant_subscription WHERE plan_id IN (SELECT id FROM billing_plan WHERE code = 'NOAI')", "DELETE FROM billing_plan WHERE code = 'NOAI'");
    }

    @Test
    void semanticSearchReportsNotInPlanOnlyWithoutAiQuotaAndMeExposesTheEntitlement() {
        String courseId = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"AI1\",\"fullName\":\"IA 1\"}"), "$.id");
        MvcTestResult r = api.get(admin, "/api/tenant/courses/" + courseId + "/forum/search/semantic?q=hola");
        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        assertThat(TenantApi.<String>json(r, "$.status")).isNotEqualTo("NOT_IN_PLAN");   // FREE incluye IA (sin proveedor configurado: UNAVAILABLE)
        MvcTestResult me = api.get(admin, "/api/auth/me");
        assertThat(TenantApi.<String>json(me, "$.entitlement.planCode")).isEqualTo("FREE");
        assertThat(TenantApi.<Boolean>json(me, "$.entitlement.aiEnabled")).isTrue();
        assertThat(TenantApi.<Integer>json(me, "$.entitlement.maxUsers")).isEqualTo(30);
        assertThat(TenantApi.<Integer>json(me, "$.entitlement.quotas.aiCalls.limit")).isEqualTo(100);
        assertThat(TenantApi.<Boolean>json(me, "$.entitlement.exempt")).isFalse();

        assertThat(platformPost("/api/platform/billing/plans", "{\"code\":\"NOAI\",\"name\":\"Sin IA\",\"kind\":\"TIERED\",\"maxUsers\":50,\"monthlyPriceCents\":1000,\"aiCallsMonth\":0}")
                .getResponse().getStatus()).isEqualTo(201);
        Instant now = Instant.now();
        subs.insert(EntitlementServiceTest.sub(plans, t.tenantId(), "NOAI", SubscriptionStatus.ACTIVE, now.minusSeconds(1), now.plus(Duration.ofDays(30)), false));
        entitlementService.invalidate(t.tenantId());
        assertThat(TenantApi.<String>json(api.get(admin, "/api/tenant/courses/" + courseId + "/forum/search/semantic?q=hola"), "$.status")).isEqualTo("NOT_IN_PLAN");
        assertThat(TenantApi.<Boolean>json(api.get(admin, "/api/auth/me"), "$.entitlement.aiEnabled")).isFalse();
        assertThat(TenantApi.body(platform.get(root, "/api/auth/me"))).contains("\"entitlement\":null");
    }
}
