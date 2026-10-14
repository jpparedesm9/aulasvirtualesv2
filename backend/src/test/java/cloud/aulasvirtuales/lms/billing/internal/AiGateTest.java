package cloud.aulasvirtuales.lms.billing.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.billing.SubscriptionStatus;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

class AiGateTest extends BillingTestSupport {

    @Test
    void semanticSearchReportsNotInPlanOnFreeAndMeExposesTheEntitlement() {
        String courseId = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"AI1\",\"fullName\":\"IA 1\"}"), "$.id");
        MvcTestResult r = api.get(admin, "/api/tenant/courses/" + courseId + "/forum/search/semantic?q=hola");
        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        assertThat(TenantApi.<String>json(r, "$.status")).isEqualTo("NOT_IN_PLAN");
        MvcTestResult me = api.get(admin, "/api/auth/me");
        assertThat(TenantApi.<String>json(me, "$.entitlement.planCode")).isEqualTo("FREE");
        assertThat(TenantApi.<Boolean>json(me, "$.entitlement.aiEnabled")).isFalse();
        assertThat(TenantApi.<Integer>json(me, "$.entitlement.maxUsers")).isEqualTo(5);

        Instant now = Instant.now();
        subs.insert(EntitlementServiceTest.sub(plans, t.tenantId(), "BASIC", SubscriptionStatus.ACTIVE, now.minusSeconds(1), now.plus(Duration.ofDays(30)), false));
        entitlementService.invalidate(t.tenantId());
        assertThat(TenantApi.<String>json(api.get(admin, "/api/tenant/courses/" + courseId + "/forum/search/semantic?q=hola"), "$.status")).isNotEqualTo("NOT_IN_PLAN");
        assertThat(TenantApi.<Boolean>json(api.get(admin, "/api/auth/me"), "$.entitlement.aiEnabled")).isTrue();
        assertThat(TenantApi.body(platform.get(root, "/api/auth/me"))).contains("\"entitlement\":null");
    }
}
