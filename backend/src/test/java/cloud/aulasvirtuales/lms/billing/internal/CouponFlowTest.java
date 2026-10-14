package cloud.aulasvirtuales.lms.billing.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import cloud.aulasvirtuales.lms.billing.SubscriptionStatus;
import cloud.aulasvirtuales.lms.support.FakePayPal;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

class CouponFlowTest extends BillingTestSupport {

    private MvcTestResult create(String json) {
        MvcTestResult r = platformPost("/api/platform/billing/coupons", json);
        if (r.getResponse().getStatus() == 201) trackCoupon(UUID.fromString(TenantApi.json(r, "$.id")));
        return r;
    }

    private String createCoupon(String json) {
        MvcTestResult r = create(json);
        assertThat(r.getResponse().getStatus()).isEqualTo(201);
        return TenantApi.json(r, "$.code");
    }

    private MvcTestResult redeem(String code) { return api.post(admin, "/api/tenant/billing/coupon", "{\"code\":\"" + code + "\"}"); }

    @Test
    void generatedCouponActivatesAnAnnualPlanWithoutPayPalAndCannotBeRedeemedTwice() {
        String code = createCoupon("{\"planCode\":\"STANDARD\",\"period\":\"ANNUAL\",\"maxRedemptions\":2,\"note\":\"feria\"}");
        assertThat(code).matches("^[A-Z0-9]{12}$").doesNotContainPattern("[0O1I]");
        assertThat(redeem(code).getResponse().getStatus()).isEqualTo(200);
        MvcTestResult o = api.get(admin, "/api/tenant/billing");
        assertThat(TenantApi.<String>json(o, "$.entitlement.planCode")).isEqualTo("STANDARD");
        assertThat(TenantApi.<String>json(o, "$.current.source")).isEqualTo("COUPON");
        assertThat(TenantApi.<String>json(o, "$.current.period")).isEqualTo("ANNUAL");
        assertThat(FakePayPal.get().count("POST", "/v1/billing/subscriptions")).isZero();
        assertThat(redeem(code).getResponse().getStatus()).isEqualTo(422);   // misma institución, segunda vez: COUPON_INVALID
        assertThat(TenantApi.body(platformGet("/api/platform/billing/coupons"))).contains("\"redeemedCount\":1");
    }

    @Test
    void invalidExpiredExhaustedAndInactiveAllGiveTheSameError() {
        assertThat(TenantApi.body(redeem("NOPE12345678"))).contains("COUPON_INVALID");
        String expired = createCoupon("{\"code\":\"EXPIRED00001\",\"planCode\":\"BASIC\",\"period\":\"MONTHLY\",\"maxRedemptions\":1,\"expiresAt\":\"2020-01-01T00:00:00Z\"}");
        assertThat(TenantApi.body(redeem(expired))).contains("COUPON_INVALID");
        String one = createCoupon("{\"code\":\"ONLYONE00001\",\"planCode\":\"BASIC\",\"period\":\"MONTHLY\",\"maxRedemptions\":1}");
        var other = provision("cpn2");
        TenantApi otherApi = new TenantApi(mvc, other.host());
        String otherAdmin = otherApi.login(other.adminEmail(), other.adminPassword());
        assertThat(otherApi.post(otherAdmin, "/api/tenant/billing/coupon", "{\"code\":\"ONLYONE00001\"}").getResponse().getStatus()).isEqualTo(200);
        assertThat(TenantApi.body(redeem(one))).contains("COUPON_INVALID");   // agotado
        MvcTestResult created = create("{\"code\":\"INACTIVE0001\",\"planCode\":\"BASIC\",\"period\":\"MONTHLY\",\"maxRedemptions\":5}");
        String id = TenantApi.json(created, "$.id");
        assertThat(platformPatch("/api/platform/billing/coupons/" + id, "{\"active\":false}").getResponse().getStatus()).isEqualTo(200);
        assertThat(TenantApi.body(redeem("INACTIVE0001"))).contains("COUPON_INVALID");
        assertThat(create("{\"code\":\"bad\",\"planCode\":\"BASIC\",\"period\":\"MONTHLY\",\"maxRedemptions\":1}").getResponse().getStatus()).isEqualTo(422);
        assertThat(create("{\"planCode\":\"COMMUNITY\",\"period\":\"ANNUAL\",\"maxRedemptions\":1}").getResponse().getStatus()).isEqualTo(422);   // Comunidad solo mensual
        assertThat(create("{\"planCode\":\"FREE\",\"period\":\"MONTHLY\",\"maxRedemptions\":1}").getResponse().getStatus()).isEqualTo(422);   // el gratuito no se regala
    }

    @Test
    void codeIsTrimmedAndUpperCasedAndPatchEditsTheCoupon() {
        MvcTestResult created = create("{\"code\":\" lowercase0001 \",\"planCode\":\"BASIC\",\"period\":\"MONTHLY\",\"maxRedemptions\":3,\"expiresAt\":\"2099-01-01T00:00:00Z\"}");
        assertThat(created.getResponse().getStatus()).isEqualTo(201);
        assertThat(TenantApi.<String>json(created, "$.code")).isEqualTo("LOWERCASE0001");
        assertThat(create("{\"code\":\"LOWERCASE0001\",\"planCode\":\"BASIC\",\"period\":\"MONTHLY\",\"maxRedemptions\":1}").getResponse().getStatus()).isEqualTo(409);
        String uri = "/api/platform/billing/coupons/" + TenantApi.<String>json(created, "$.id");
        assertThat(redeem(" lowercase0001 ").getResponse().getStatus()).isEqualTo(200);
        // un solo canje hecho: bajar el tope a 1 vale, a 0 no (el DTO lo rechaza); y con dos canjes hechos, bajarlo a 1 es 422
        assertThat(platformPatch(uri, "{\"maxRedemptions\":1}").getResponse().getStatus()).isEqualTo(200);
        MvcTestResult edited = platformPatch(uri, "{\"maxRedemptions\":4,\"note\":\"feria\"}");
        assertThat(TenantApi.<Integer>json(edited, "$.maxRedemptions")).isEqualTo(4);
        assertThat(TenantApi.<String>json(edited, "$.note")).isEqualTo("feria");
        assertThat(TenantApi.<String>json(edited, "$.expiresAt")).isNotNull();
        MvcTestResult cleared = platformPatch(uri, "{\"clearExpiry\":true}");
        assertThat(TenantApi.<Object>json(cleared, "$.expiresAt")).isNull();
        assertThat(TenantApi.<String>json(cleared, "$.note")).isEqualTo("feria");
        var other = provision("cpn3");
        TenantApi otherApi = new TenantApi(mvc, other.host());
        String otherAdmin = otherApi.login(other.adminEmail(), other.adminPassword());
        assertThat(otherApi.post(otherAdmin, "/api/tenant/billing/coupon", "{\"code\":\"LOWERCASE0001\"}").getResponse().getStatus()).isEqualTo(200);
        assertThat(platformPatch(uri, "{\"maxRedemptions\":1}").getResponse().getStatus()).isEqualTo(422);
        assertThat(platformPatch(uri, "{\"maxRedemptions\":2}").getResponse().getStatus()).isEqualTo(200);
    }

    @Test
    void couponIsNotApplicableOverAPaidSubscriptionAndPayingDuringACouponStartsAtItsEnd() {
        String code = createCoupon("{\"planCode\":\"BASIC\",\"period\":\"MONTHLY\",\"maxRedemptions\":1}");
        redeem(code);
        var couponSub = subs.currentOf(t.tenantId(), Instant.now()).orElseThrow();
        String id = TenantApi.json(api.post(admin, "/api/tenant/billing/checkout", "{\"planCode\":\"BASIC\",\"period\":\"MONTHLY\"}"), "$.subscriptionId");
        String pp = subs.byId(UUID.fromString(id)).orElseThrow().paypalSubscriptionId();
        assertThat(FakePayPal.get().subscription(pp).orElseThrow().startTime()).isCloseTo(couponSub.currentPeriodEnd(), within(2, ChronoUnit.SECONDS));
        FakePayPal.get().activate(pp);
        api.post(admin, "/api/tenant/billing/return", "{\"subscriptionId\":\"" + id + "\"}");
        assertThat(subs.byId(couponSub.id()).orElseThrow().status()).isEqualTo(SubscriptionStatus.ACTIVE);   // el regalo no se pierde: sigue vigente
        assertThat(subs.byId(couponSub.id()).orElseThrow().cancelAtPeriodEnd()).isTrue();
        String second = createCoupon("{\"planCode\":\"PRO\",\"period\":\"MONTHLY\",\"maxRedemptions\":1}");
        assertThat(redeem(second).getResponse().getStatus()).isEqualTo(409);   // COUPON_NOT_APPLICABLE: hay pagada programada
        assertThat(TenantApi.body(redeem(second))).contains("COUPON_NOT_APPLICABLE");
    }

    @Test
    void redeemingAnotherCouponReplacesTheOpenCouponSubscription() {
        String first = createCoupon("{\"planCode\":\"BASIC\",\"period\":\"MONTHLY\",\"maxRedemptions\":1}");
        redeem(first);
        var firstSub = subs.currentOf(t.tenantId(), Instant.now()).orElseThrow();
        String second = createCoupon("{\"planCode\":\"PRO\",\"period\":\"ANNUAL\",\"maxRedemptions\":1}");
        assertThat(redeem(second).getResponse().getStatus()).isEqualTo(200);
        assertThat(subs.byId(firstSub.id()).orElseThrow().status()).isEqualTo(SubscriptionStatus.CANCELLED);
        assertThat(subs.openOf(t.tenantId())).hasSize(1);
        assertThat(TenantApi.<String>json(api.get(admin, "/api/tenant/billing"), "$.entitlement.planCode")).isEqualTo("PRO");
    }

    @Test
    void aSingleUseCouponRedeemedByTwoInstitutionsAtOnceIsGrantedToExactlyOne() throws Exception {
        String code = createCoupon("{\"planCode\":\"BASIC\",\"period\":\"MONTHLY\",\"maxRedemptions\":1}");
        var other = provision("cpn4");
        TenantApi otherApi = new TenantApi(mvc, other.host());
        String otherAdmin = otherApi.login(other.adminEmail(), other.adminPassword());
        var pool = java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            var a = pool.submit(() -> redeem(code).getResponse().getStatus());
            var b = pool.submit(() -> otherApi.post(otherAdmin, "/api/tenant/billing/coupon", "{\"code\":\"" + code + "\"}").getResponse().getStatus());
            assertThat(java.util.List.of(a.get(), b.get())).containsExactlyInAnyOrder(200, 422);
        } finally {
            pool.shutdownNow();
        }
        assertThat(TenantApi.body(platformGet("/api/platform/billing/coupons"))).contains("\"redeemedCount\":1");
    }

    @Test
    void redeemAttemptsAreThrottledPerTenant() {
        for (int i = 0; i < 5; i++) assertThat(redeem("NOPE0000000" + i).getResponse().getStatus()).isEqualTo(422);
        MvcTestResult limited = redeem("NOPE00000009");
        assertThat(limited.getResponse().getStatus()).isEqualTo(429);
        assertThat(TenantApi.<Integer>json(limited, "$.retryAfterSeconds")).isBetween(1, 600);
    }
}
