package cloud.aulasvirtuales.lms.billing.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.billing.SubscriptionPeriod;
import cloud.aulasvirtuales.lms.billing.internal.paypal.PayPalConfigProvider;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.support.FakePayPal;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

class PlanCatalogTest extends BillingTestSupport {

    @Autowired PlanCatalogService catalog;
    @Autowired PayPalConfigProvider config;

    /** `billing_plan` y los ajustes son globales: cada prueba deja el catálogo sembrado como estaba. */
    @AfterEach
    void restoreCatalog() {
        superuser("DELETE FROM billing_plan WHERE code = 'ENTERPRISE'",
                "UPDATE billing_plan SET monthly_price_cents = 2000, paypal_plan_monthly_id = NULL, paypal_plan_annual_id = NULL WHERE code = 'BASIC'");
        settings.clear(rootId, SettingKeys.BILLING_ANNUAL_DISCOUNT_PCT);
    }

    @Test
    void publicPlansExposeMonthlyAndAnnualPricesWithDefaultDiscount() {
        MvcTestResult r = mvc.get().uri("/api/public/plans").header("Host", PLATFORM_HOST).exchange();
        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        String body = TenantApi.body(r);
        assertThat(body).contains("\"annualDiscountPct\":15").contains("\"code\":\"BASIC\"").contains("\"annualPriceCents\":20400")   // 2000*12*0.85
                .doesNotContain("\"code\":\"COMMUNITY\"");
        assertThat(r.getResponse().getHeader("Cache-Control")).contains("max-age=300").contains("public");
        assertThat(mvc.get().uri("/api/public/plans").header("Host", t.host()).exchange().getResponse().getStatus()).isEqualTo(200);
    }

    @Test
    void changingTheDiscountOrThePriceInvalidatesPayPalPlans() {
        var basic = plans.byCode("BASIC").orElseThrow();
        String monthly = catalog.paypalPlanId(config.fresh(), basic, SubscriptionPeriod.MONTHLY);
        String annual = catalog.paypalPlanId(config.fresh(), basic, SubscriptionPeriod.ANNUAL);
        assertThat(catalog.paypalPlanId(config.fresh(), basic, SubscriptionPeriod.MONTHLY)).isEqualTo(monthly);   // reutiliza
        assertThat(FakePayPal.get().planCount()).isEqualTo(2);
        assertThat(settings.fresh().values()).containsKey(SettingKeys.PAYPAL_PRODUCT_ID);

        assertThat(platformPut("/api/platform/billing/settings", "{\"annualDiscountPct\":20}").getResponse().getStatus()).isEqualTo(200);
        assertThat(catalog.paypalPlanId(config.fresh(), plans.byCode("BASIC").orElseThrow(), SubscriptionPeriod.ANNUAL)).isNotEqualTo(annual);
        assertThat(catalog.paypalPlanId(config.fresh(), plans.byCode("BASIC").orElseThrow(), SubscriptionPeriod.MONTHLY)).isEqualTo(monthly);

        assertThat(platformPatch("/api/platform/billing/plans/" + basic.id(), "{\"monthlyPriceCents\":2500}").getResponse().getStatus()).isEqualTo(200);
        assertThat(catalog.paypalPlanId(config.fresh(), plans.byCode("BASIC").orElseThrow(), SubscriptionPeriod.MONTHLY)).isNotEqualTo(monthly);
        settings.update(rootId, Map.of(SettingKeys.BILLING_ANNUAL_DISCOUNT_PCT, "15"));
    }

    @Test
    void portalCreatesAndEditsPlansButNeverDeactivatesFree() {
        MvcTestResult c = platformPost("/api/platform/billing/plans", "{\"code\":\"ENTERPRISE\",\"name\":\"Enterprise 500\",\"kind\":\"TIERED\",\"maxUsers\":500,\"monthlyPriceCents\":40000,\"annualAllowed\":true,\"active\":false,\"sortOrder\":45}");
        assertThat(c.getResponse().getStatus()).isEqualTo(201);
        assertThat(TenantApi.body(platformGet("/api/platform/billing/plans"))).contains("ENTERPRISE");
        assertThat(TenantApi.body(mvc.get().uri("/api/public/plans").header("Host", PLATFORM_HOST).exchange())).doesNotContain("ENTERPRISE");
        var free = plans.free();
        assertThat(platformPatch("/api/platform/billing/plans/" + free.id(), "{\"active\":false}").getResponse().getStatus()).isEqualTo(422);
        assertThat(platformPost("/api/platform/billing/plans", "{\"code\":\"bad code\",\"name\":\"x\",\"kind\":\"TIERED\",\"maxUsers\":1,\"monthlyPriceCents\":1}").getResponse().getStatus()).isEqualTo(422);
        assertThat(platformPost("/api/platform/billing/plans", "{\"code\":\"ENTERPRISE\",\"name\":\"x\",\"kind\":\"TIERED\",\"maxUsers\":1,\"monthlyPriceCents\":1}").getResponse().getStatus()).isEqualTo(409);
        assertThat(TenantApi.body(platformGet("/api/platform/audit?limit=5"))).contains("billing.plan.create");
    }
}
