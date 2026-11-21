package cloud.aulasvirtuales.lms.billing.internal.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import cloud.aulasvirtuales.lms.billing.internal.BillingPlanStore.Plan;
import cloud.aulasvirtuales.lms.billing.internal.BillingTestSupport;
import cloud.aulasvirtuales.lms.billing.internal.PlanCatalogService;
import cloud.aulasvirtuales.lms.billing.SubscriptionPeriod;
import cloud.aulasvirtuales.lms.billing.internal.SubscriptionStore.Sub;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.support.FakePayPal;
import cloud.aulasvirtuales.lms.support.PagoPluxTestSettings;
import cloud.aulasvirtuales.lms.support.PayPalTestSettings;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/**
 * Opciones del checkout único (spec docs/superpowers/specs/2026-11-21-checkout-unico-y-perfiles-de-facturacion-diseno.md §5.2): qué se
 * compra, a qué precio del catálogo y qué medios están disponibles, con las mismas reglas que rechazan al pagar ({@code prepaidBlock} para
 * PagoPlux; el cambio programado y {@code checkPayPalAllowed} para PayPal). Solo lectura: ni pedidos de PagoPlux ni llamadas a PayPal.
 */
class CheckoutOptionsApiTest extends BillingTestSupport {

    private static final String URI = "/api/tenant/billing/checkout/options";

    @Autowired PlanCatalogService catalog;

    @BeforeEach
    void enablePagoPlux() { PagoPluxTestSettings.configure(settings, rootId); }

    @AfterEach
    void disablePagoPlux() { PagoPluxTestSettings.clear(settings, rootId); }

    // ------------------------------------------------------------------ utilidades

    private MvcTestResult options(String purpose, String ref) { return api.get(admin, URI + "?purpose=" + purpose + "&ref=" + ref); }

    private static int status(MvcTestResult r) { return r.getResponse().getStatus(); }

    private static Object json(MvcTestResult r, String path) { return TenantApi.json(r, path); }

    /** El medio {@code provider} de la respuesta como mapa ({@code provider}, {@code available}, {@code reason}, {@code periodEnd}). */
    private static Map<String, Object> method(MvcTestResult r, String provider) {
        List<Map<String, Object>> found = TenantApi.json(r, "$.methods[?(@.provider == '" + provider + "')]");
        assertThat(found).as(TenantApi.body(r)).hasSize(1);
        return found.get(0);
    }

    private static void assertAvailable(MvcTestResult r, String provider) {
        assertThat(method(r, provider)).containsEntry("available", true).containsEntry("reason", null).containsEntry("periodEnd", null);
    }

    private static void assertBlocked(MvcTestResult r, String provider, String reason) {
        assertThat(method(r, provider)).containsEntry("available", false).containsEntry("reason", reason);
    }

    private static List<String> providers(MvcTestResult r) { return TenantApi.json(r, "$.methods[*].provider"); }

    private long rows(String table) { return superuserCount("SELECT count(*) FROM " + table + " WHERE tenant_id = '" + t.tenantId() + "'"); }

    private static long paypalRequests() {
        FakePayPal paypal = FakePayPal.get();
        return Stream.of("GET", "POST", "PATCH", "PUT", "DELETE").mapToLong(method -> paypal.count(method, "")).sum();
    }

    private Instant inDays(int days) { return Instant.now().plus(Duration.ofDays(days)); }

    // ------------------------------------------------------------------ paquetes

    @Test
    void packOffersBothMethods() {
        MvcTestResult r = options("PACK", "ai_1000");

        assertThat(status(r)).as(TenantApi.body(r)).isEqualTo(200);
        assertThat(json(r, "$.purpose")).isEqualTo("PACK");
        assertThat(json(r, "$.ref")).isEqualTo("AI_1000");   // canónica, como la guarda el pedido de PagoPlux
        assertThat(json(r, "$.title")).isEqualTo("Paquete de IA");
        assertThat(json(r, "$.amountCents")).isEqualTo(700);
        assertThat(json(r, "$.currency")).isEqualTo("USD");
        assertThat(json(r, "$.taxIncluded")).isEqualTo(false);
        assertThat(json(r, "$.pack.code")).isEqualTo("AI_1000");
        assertThat(json(r, "$.pack.units")).isEqualTo(1000);
        assertThat(json(r, "$.plan")).isNull();
        assertThat(json(r, "$.period")).isNull();
        assertThat(providers(r)).containsExactly("PAGOPLUX", "PAYPAL");
        assertAvailable(r, "PAGOPLUX");
        assertAvailable(r, "PAYPAL");
    }

    @Test
    void packIgnoresPlanRules() {
        activePayPal("BASIC", Instant.now().minus(Duration.ofDays(1)), inDays(29));
        activePayPal("PRO", inDays(29), inDays(59));

        MvcTestResult r = options("PACK", "MEET_1000");

        assertThat(status(r)).isEqualTo(200);
        assertAvailable(r, "PAGOPLUX");
        assertAvailable(r, "PAYPAL");
    }

    @Test
    void unknownPackIs404() {
        MvcTestResult r = options("PACK", "NOPE_1");
        assertThat(status(r)).isEqualTo(404);
        assertThat(json(r, "$.code")).isEqualTo("PACK_NOT_FOUND");
        superuser("UPDATE billing_addon_pack SET active = false WHERE code = 'AI_1000'");
        try {
            assertThat(status(options("PACK", "AI_1000"))).isEqualTo(404);
        } finally {
            superuser("UPDATE billing_addon_pack SET active = true WHERE code = 'AI_1000'");
        }
    }

    // ------------------------------------------------------------------ planes

    @Test
    void planReturnsCatalogPriceAndBothMethods() {
        Plan basic = plans.byCode("BASIC").orElseThrow();

        MvcTestResult r = options("PLAN", "BASIC:ANNUAL");

        assertThat(status(r)).as(TenantApi.body(r)).isEqualTo(200);
        assertThat(json(r, "$.purpose")).isEqualTo("PLAN");
        assertThat(json(r, "$.ref")).isEqualTo("BASIC:ANNUAL");
        assertThat(json(r, "$.title")).isEqualTo(basic.name());
        assertThat(json(r, "$.amountCents")).isEqualTo(catalog.priceCents(basic, SubscriptionPeriod.ANNUAL));
        assertThat(json(r, "$.period")).isEqualTo("ANNUAL");
        assertThat(json(r, "$.plan.code")).isEqualTo("BASIC");
        assertThat(json(r, "$.plan.monthlyPriceCents")).isEqualTo(basic.monthlyPriceCents());
        assertThat(json(r, "$.pack")).isNull();
        assertThat(providers(r)).containsExactly("PAGOPLUX", "PAYPAL");
        assertAvailable(r, "PAGOPLUX");
        assertAvailable(r, "PAYPAL");
    }

    @Test
    void planThatIsNotForSaleFailsLikeThePurchase() {
        assertThat(status(options("PLAN", "FREE:MONTHLY"))).isEqualTo(422);        // gratuito
        assertThat(status(options("PLAN", "COMMUNITY:MONTHLY"))).isEqualTo(422);   // inactivo
        assertThat(status(options("PLAN", "NOPE:MONTHLY"))).isEqualTo(422);
        superuser("UPDATE billing_plan SET annual_allowed = false WHERE code = 'BASIC'");
        try {
            assertThat(status(options("PLAN", "BASIC:ANNUAL"))).isEqualTo(422);
            assertThat(status(options("PLAN", "BASIC:MONTHLY"))).isEqualTo(200);
        } finally {
            superuser("UPDATE billing_plan SET annual_allowed = true WHERE code = 'BASIC'");
        }
    }

    @Test
    void malformedPurposeOrRefIs422() {
        assertThat(status(options("COURSE", "AI_1000"))).isEqualTo(422);
        assertThat(status(options("pack", "AI_1000"))).isEqualTo(422);
        assertThat(status(options("PLAN", "BASIC"))).isEqualTo(422);
        assertThat(status(options("PLAN", "BASIC:WEEKLY"))).isEqualTo(422);
        assertThat(status(options("PACK", ""))).isEqualTo(422);
        assertThat(status(options("PACK", "X".repeat(65)))).isEqualTo(422);
        assertThat(status(api.get(admin, URI + "?purpose=PACK"))).isEqualTo(422);
        assertThat(status(api.get(admin, URI + "?ref=AI_1000"))).isEqualTo(422);
    }

    @Test
    void planWithActivePayPalDisablesPagoPlux() {
        activePayPal("BASIC", Instant.now().minus(Duration.ofDays(1)), inDays(29));

        MvcTestResult r = options("PLAN", "PRO:MONTHLY");

        assertThat(status(r)).isEqualTo(200);
        assertBlocked(r, "PAGOPLUX", "PAYPAL_ACTIVE");
        assertThat(method(r, "PAGOPLUX")).containsEntry("periodEnd", null);
        assertAvailable(r, "PAYPAL");   // un cambio de plan de PayPal a PayPal sigue permitido
    }

    @Test
    void prepaidOtherPlanDisablesBoth() {
        Sub prepaid = activePrepaid("BASIC", inDays(20));

        MvcTestResult r = options("PLAN", "PRO:MONTHLY");

        assertThat(status(r)).isEqualTo(200);
        assertBlocked(r, "PAGOPLUX", "PAGOPLUX_OTHER_PLAN");
        assertBlocked(r, "PAYPAL", "PAGOPLUX_PREPAID");
        assertThat(Instant.parse((String) method(r, "PAYPAL").get("periodEnd"))).isCloseTo(prepaid.currentPeriodEnd(), within(1, ChronoUnit.MILLIS));
    }

    @Test
    void prepaidSamePlanDisablesOnlyPayPal() {
        activePrepaid("BASIC", inDays(20));

        MvcTestResult r = options("PLAN", "BASIC:MONTHLY");

        assertThat(status(r)).isEqualTo(200);
        assertAvailable(r, "PAGOPLUX");   // pagar otra vez el mismo plan prepago lo extiende
        assertBlocked(r, "PAYPAL", "PAGOPLUX_PREPAID");
    }

    @Test
    void lapsedPrepaidDoesNotBlockPayPal() {
        activePrepaid("BASIC", Instant.now().minus(Duration.ofHours(1)));

        MvcTestResult r = options("PLAN", "BASIC:MONTHLY");

        assertAvailable(r, "PAYPAL");
    }

    @Test
    void scheduledChangeDisablesBoth() {
        activePayPal("BASIC", Instant.now().minus(Duration.ofDays(1)), inDays(29));
        activePayPal("PRO", inDays(29), inDays(59));   // cambio ya aprobado en PayPal, empieza al fin del periodo

        MvcTestResult r = options("PLAN", "PRO:ANNUAL");

        assertThat(status(r)).isEqualTo(200);
        assertBlocked(r, "PAGOPLUX", "PAYPAL_ACTIVE");
        assertBlocked(r, "PAYPAL", "SCHEDULED_CHANGE");
        assertThat(method(r, "PAYPAL")).containsEntry("periodEnd", null);
    }

    // ------------------------------------------------------------------ medios configurados, permiso y escritura

    @Test
    void onlyConfiguredMethodsAreListed() {
        PayPalTestSettings.clear(settings, rootId);
        MvcTestResult pagoPluxOnly = options("PACK", "AI_1000");
        assertThat(providers(pagoPluxOnly)).containsExactly("PAGOPLUX");

        PayPalTestSettings.configure(settings, rootId);
        PagoPluxTestSettings.clear(settings, rootId);
        MvcTestResult payPalOnly = options("PLAN", "BASIC:MONTHLY");
        assertThat(providers(payPalOnly)).containsExactly("PAYPAL");

        PayPalTestSettings.clear(settings, rootId);
        MvcTestResult none = options("PACK", "AI_1000");
        assertThat(status(none)).isEqualTo(200);
        assertThat(providers(none)).isEmpty();
    }

    @Test
    void needsBillingManage() {
        api.createUser(admin, "alumna");
        MvcTestResult r = api.get(api.login("alumna", "ClaveUser123"), URI + "?purpose=PACK&ref=AI_1000");
        assertThat(status(r)).isEqualTo(403);
    }

    @Test
    void writesNothing() {
        activePrepaid("BASIC", inDays(20));
        long intents = rows("payment_intent");
        long orders = rows("tenant_pack_order");
        long subscriptions = rows("tenant_subscription");
        String payPalPlanIds = "SELECT count(*) FROM billing_plan WHERE paypal_plan_monthly_id IS NOT NULL OR paypal_plan_annual_id IS NOT NULL";
        long readyPlans = superuserCount(payPalPlanIds);
        FakePayPal.get().reset();

        for (int i = 0; i < 3; i++) {
            assertThat(status(options("PACK", "AI_1000"))).isEqualTo(200);
            assertThat(status(options("PLAN", "PRO:MONTHLY"))).isEqualTo(200);
            assertThat(status(options("PLAN", "BASIC:ANNUAL"))).isEqualTo(200);
        }

        assertThat(rows("payment_intent")).isEqualTo(intents);
        assertThat(rows("tenant_pack_order")).isEqualTo(orders);
        assertThat(rows("tenant_subscription")).isEqualTo(subscriptions);
        assertThat(paypalRequests()).isZero();   // ni plan de PayPal creado ni consultado
        assertThat(superuserCount(payPalPlanIds)).isEqualTo(readyPlans);
    }

    @Test
    void taxIncludedFollowsMode() {
        assertThat(json(options("PACK", "AI_1000"), "$.taxIncluded")).isEqualTo(false);   // BASE0

        settings.update(rootId, Map.of(SettingKeys.BILLING_PAGOPLUX_TAX_MODE, "BASE12"));
        assertThat(json(options("PACK", "AI_1000"), "$.taxIncluded")).isEqualTo(true);
        assertThat(json(options("PLAN", "BASIC:MONTHLY"), "$.taxIncluded")).isEqualTo(true);

        // con PagoPlux desactivado no hay IVA que anunciar aunque el modo siga en BASE12
        settings.update(rootId, Map.of(SettingKeys.PAGOPLUX_ENABLED, "false"));
        assertThat(json(options("PACK", "AI_1000"), "$.taxIncluded")).isEqualTo(false);
    }
}
