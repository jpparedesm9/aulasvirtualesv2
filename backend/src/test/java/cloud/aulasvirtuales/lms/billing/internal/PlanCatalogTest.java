package cloud.aulasvirtuales.lms.billing.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.billing.SubscriptionPeriod;
import cloud.aulasvirtuales.lms.billing.internal.paypal.PayPalConfigProvider;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.support.FakePayPal;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.billing.PlanKind;
import cloud.aulasvirtuales.lms.billing.internal.paypal.PayPalConfig;
import cloud.aulasvirtuales.lms.billing.internal.web.BillingDtos.PlanUpdate;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

class PlanCatalogTest extends BillingTestSupport {

    @Autowired PlanCatalogService catalog;
    @Autowired PayPalConfigProvider config;
    @Autowired BillingSettings billingSettings;
    @Autowired PlatformTransactionManager txManager;

    /** `billing_plan` y los ajustes son globales: cada prueba deja el catálogo sembrado como estaba. */
    /** V42 siembra COMMUNITY y STANDARD ocultos; otra clase (SubscriptionFlowTest) los activa durante sus pruebas y una base externa puede conservarlo. */
    @org.junit.jupiter.api.BeforeEach
    void hideLegacyPlans() { superuser("UPDATE billing_plan SET active = false WHERE code IN ('COMMUNITY','STANDARD')"); }

    @AfterEach
    void restoreCatalog() {
        superuser("DELETE FROM billing_plan WHERE code = 'ENTERPRISE'",
                "UPDATE billing_plan SET paypal_plan_monthly_id = NULL, paypal_plan_annual_id = NULL",
                "UPDATE billing_plan SET monthly_price_cents = 2500 WHERE code = 'BASIC'");
        settings.clear(rootId, SettingKeys.BILLING_ANNUAL_DISCOUNT_PCT);
        settings.clear(rootId, SettingKeys.BILLING_ANNUAL_FREE_MONTHS);
    }

    @Test
    void publicPlansExposeMonthlyAndAnnualPricesWithDefaultDiscount() {
        MvcTestResult r = mvc.get().uri("/api/public/plans").header("Host", PLATFORM_HOST).exchange();
        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        String body = TenantApi.body(r);
        // Dos meses gratis por defecto (ADR-0101): 2500 × 10; el descuento equivalente es informativo (17 %). COMMUNITY ya no se ofrece.
        assertThat(body).contains("\"annualDiscountPct\":17").contains("\"annualFreeMonths\":2").contains("\"code\":\"BASIC\"").contains("\"annualPriceCents\":25000")
                .contains("\"code\":\"CAMPUS\"").contains("\"aiCallsMonth\":1000").contains("\"commissionPct\":8").doesNotContain("\"code\":\"COMMUNITY\"")
                .contains("\"packs\":[").contains("\"code\":\"AI_1000\"");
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

        assertThat(platformPut("/api/platform/billing/settings", "{\"annualFreeMonths\":3}").getResponse().getStatus()).isEqualTo(200);
        assertThat(catalog.paypalPlanId(config.fresh(), plans.byCode("BASIC").orElseThrow(), SubscriptionPeriod.ANNUAL)).isNotEqualTo(annual);
        assertThat(catalog.paypalPlanId(config.fresh(), plans.byCode("BASIC").orElseThrow(), SubscriptionPeriod.MONTHLY)).isEqualTo(monthly);

        assertThat(platformPatch("/api/platform/billing/plans/" + basic.id(), "{\"monthlyPriceCents\":2600}").getResponse().getStatus()).isEqualTo(200);
        assertThat(catalog.paypalPlanId(config.fresh(), plans.byCode("BASIC").orElseThrow(), SubscriptionPeriod.MONTHLY)).isNotEqualTo(monthly);
        settings.update(rootId, Map.of(SettingKeys.BILLING_ANNUAL_FREE_MONTHS, "2"));
    }

    @Test
    void portalCreatesAndEditsPlansButNeverDeactivatesFree() {
        MvcTestResult c = platformPost("/api/platform/billing/plans", "{\"code\":\"ENTERPRISE\",\"name\":\"Enterprise 500\",\"kind\":\"TIERED\",\"maxUsers\":500,\"monthlyPriceCents\":40000,\"annualAllowed\":true,\"active\":false,\"sortOrder\":45}");
        assertThat(c.getResponse().getStatus()).isEqualTo(201);
        assertThat(TenantApi.body(platformGet("/api/platform/billing/plans"))).contains("ENTERPRISE");
        assertThat(TenantApi.body(mvc.get().uri("/api/public/plans").header("Host", PLATFORM_HOST).exchange())).doesNotContain("ENTERPRISE");
        var free = plans.free();
        assertThat(platformPatch("/api/platform/billing/plans/" + free.id(), "{\"active\":false}").getResponse().getStatus()).isEqualTo(422);
        assertThat(platformPatch("/api/platform/billing/plans/" + free.id(), "{\"name\":\"   \"}").getResponse().getStatus()).isEqualTo(422);   // nombre en blanco: 422, no 500
        assertThat(plans.free().name()).isEqualTo(free.name());
        assertThat(platformPost("/api/platform/billing/plans", "{\"code\":\"bad code\",\"name\":\"x\",\"kind\":\"TIERED\",\"maxUsers\":1,\"monthlyPriceCents\":1}").getResponse().getStatus()).isEqualTo(422);
        assertThat(platformPost("/api/platform/billing/plans", "{\"code\":\"ENTERPRISE\",\"name\":\"x\",\"kind\":\"TIERED\",\"maxUsers\":1,\"monthlyPriceCents\":1}").getResponse().getStatus()).isEqualTo(409);
        assertThat(TenantApi.body(platformGet("/api/platform/audit?limit=5"))).contains("billing.plan.create");
    }

    @Test
    void annualPriceDoesNotOverflowForTheMaximumMonthlyPrice() {
        assertThat(billingSettings.annualPriceCents(2000)).isEqualTo(20_000);   // 10 meses (dos gratis)
        assertThat(billingSettings.annualPriceCents(100_000_000)).isEqualTo(1_000_000_000);
        settings.update(rootId, Map.of(SettingKeys.BILLING_ANNUAL_FREE_MONTHS, "0"));
        assertThat(billingSettings.annualPriceCents(100_000_000)).isEqualTo(1_200_000_000);

        settings.clear(rootId, SettingKeys.BILLING_ANNUAL_FREE_MONTHS);
        var basic = plans.byCode("BASIC").orElseThrow();
        assertThat(platformPatch("/api/platform/billing/plans/" + basic.id(), "{\"monthlyPriceCents\":100000000}").getResponse().getStatus()).isEqualTo(200);
        assertThat(TenantApi.body(mvc.get().uri("/api/public/plans").header("Host", PLATFORM_HOST).exchange())).contains("\"annualPriceCents\":1000000000");
    }

    @Test
    void aPriceChangeResetsBothPayPalPlanIds() {
        var basic = plans.byCode("BASIC").orElseThrow();
        catalog.paypalPlanId(config.fresh(), basic, SubscriptionPeriod.MONTHLY);
        catalog.paypalPlanId(config.fresh(), basic, SubscriptionPeriod.ANNUAL);
        var withIds = plans.byCode("BASIC").orElseThrow();
        assertThat(withIds.paypalPlanMonthlyId()).isNotNull();
        assertThat(withIds.paypalPlanAnnualId()).isNotNull();

        assertThat(platformPatch("/api/platform/billing/plans/" + basic.id(), "{\"name\":\"Básico\"}").getResponse().getStatus()).isEqualTo(200);
        var renamed = plans.byCode("BASIC").orElseThrow();
        assertThat(renamed.paypalPlanMonthlyId()).isEqualTo(withIds.paypalPlanMonthlyId());   // sin cambio de precio, se conservan
        assertThat(renamed.paypalPlanAnnualId()).isEqualTo(withIds.paypalPlanAnnualId());

        assertThat(platformPatch("/api/platform/billing/plans/" + basic.id(), "{\"monthlyPriceCents\":2600}").getResponse().getStatus()).isEqualTo(200);
        var repriced = plans.byCode("BASIC").orElseThrow();
        assertThat(repriced.paypalPlanMonthlyId()).isNull();
        assertThat(repriced.paypalPlanAnnualId()).isNull();
    }

    @Test
    void editingAPlanWaitsForTheSamePerPlanLockAsPayPalPlanCreation() throws Exception {
        var basic = plans.byCode("BASIC").orElseThrow();
        assertThat(blockedWhileLockHeld(basic.id(),
                () -> catalog.update(basic.id(), new PlanUpdate(null, null, 2600, null, null, null, null, null, null, null, null, null, null, null, null)))).isTrue();
        assertThat(plans.byCode("BASIC").orElseThrow().monthlyPriceCents()).isEqualTo(2600);
    }

    @Test
    void changingTheDiscountWaitsForThePlanLocksBeforeResettingAnnualIds() throws Exception {
        var basic = plans.byCode("BASIC").orElseThrow();
        assertThat(blockedWhileLockHeld(basic.id(),
                () -> catalog.updateSettings(rootId, Map.of(SettingKeys.BILLING_ANNUAL_FREE_MONTHS, "3")))).isTrue();
        assertThat(billingSettings.annualFreeMonths()).isEqualTo(3);
        assertThat(billingSettings.annualDiscountPct()).isEqualTo(25);
    }

    /** Retiene el bloqueo del plan en otra transacción, comprueba que {@code action} no termina mientras tanto y que termina al soltarlo. */
    private boolean blockedWhileLockHeld(UUID planId, Runnable action) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try {
            Future<?> holder = pool.submit(() -> new TransactionTemplate(txManager).executeWithoutResult(s -> {
                plans.lock(planId);
                locked.countDown();
                try {
                    release.await(30, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }));
            assertThat(locked.await(10, TimeUnit.SECONDS)).isTrue();
            Future<?> blocked = pool.submit(action);
            boolean stillWaiting;
            try {
                blocked.get(800, TimeUnit.MILLISECONDS);
                stillWaiting = false;
            } catch (TimeoutException e) {
                stillWaiting = true;
            }
            release.countDown();
            holder.get(10, TimeUnit.SECONDS);
            blocked.get(10, TimeUnit.SECONDS);
            return stillWaiting;
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    void concurrentPlanCreationsCreateExactlyOnePayPalProduct() throws Exception {
        PayPalConfig stale = config.fresh();   // sin producto: todos los hilos parten de una lectura vieja
        assertThat(stale.productId()).isNull();
        var tiered = plans.all().stream().filter(p -> p.active() && p.kind() == PlanKind.TIERED).limit(2).toList();
        assertThat(tiered).hasSize(2);
        ExecutorService pool = Executors.newFixedThreadPool(4);
        CountDownLatch go = new CountDownLatch(1);
        try {
            List<Future<String>> results = new ArrayList<>();
            for (var p : tiered) {
                for (SubscriptionPeriod period : SubscriptionPeriod.values()) {
                    results.add(pool.submit(() -> {
                        go.await();
                        return catalog.paypalPlanId(stale, p, period);
                    }));
                }
            }
            go.countDown();
            for (Future<String> f : results) assertThat(f.get(30, TimeUnit.SECONDS)).isNotBlank();
        } finally {
            pool.shutdownNow();
        }
        assertThat(FakePayPal.get().count("POST", "/v1/catalogs/products")).isEqualTo(1);
        assertThat(FakePayPal.get().planCount()).isEqualTo(4);
        assertThat(settings.fresh().values().get(SettingKeys.PAYPAL_PRODUCT_ID)).isNotBlank();
    }

    @Test
    void aFailingPlanCreationDoesNotOrphanTheProduct() {
        var basic = plans.byCode("BASIC").orElseThrow();
        FakePayPal.get().failPlanCreation(true);
        assertThatThrownBy(() -> catalog.paypalPlanId(config.fresh(), basic, SubscriptionPeriod.MONTHLY)).isInstanceOf(DomainException.class);
        assertThat(FakePayPal.get().count("POST", "/v1/catalogs/products")).isEqualTo(1);
        assertThat(settings.fresh().values().get(SettingKeys.PAYPAL_PRODUCT_ID)).isNotBlank();   // sobrevive al fallo del plan

        FakePayPal.get().failPlanCreation(false);
        assertThat(catalog.paypalPlanId(config.fresh(), basic, SubscriptionPeriod.MONTHLY)).isNotBlank();
        assertThat(FakePayPal.get().count("POST", "/v1/catalogs/products")).isEqualTo(1);   // reutiliza el producto
    }
}
