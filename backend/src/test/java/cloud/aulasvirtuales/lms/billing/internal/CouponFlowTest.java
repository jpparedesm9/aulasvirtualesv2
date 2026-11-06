package cloud.aulasvirtuales.lms.billing.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import cloud.aulasvirtuales.lms.billing.SubscriptionStatus;
import cloud.aulasvirtuales.lms.support.FakePayPal;
import cloud.aulasvirtuales.lms.support.RecordingEmailSender;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

class CouponFlowTest extends BillingTestSupport {

    @Autowired RecordingEmailSender mails;

    @BeforeEach void resetMails() { mails.clear(); }

    /** Lote de invitación (ADR-0102) con los cupones creados registrados para el borrado. */
    private MvcTestResult sendBatch(String json) {
        MvcTestResult r = platformPost("/api/platform/billing/coupons/send", json);
        if (r.getResponse().getStatus() == 200) {
            List<String> ids = TenantApi.json(r, "$.coupons[*].id");
            ids.forEach(id -> trackCoupon(UUID.fromString(id)));
        }
        return r;
    }

    private MvcTestResult registerWithCoupon(String slug, String code) {
        String body = """
            {"institutionName":"Colegio %s","slug":"%s","customDomain":null,"adminEmail":"rector@%s.test","adminPassword":"RectorClave123!",
             "adminDisplayName":"Rector","locale":"es","couponCode":%s}
            """.formatted(slug, slug, slug, code == null ? "null" : "\"" + code + "\"");
        MvcTestResult r = mvc.post().uri("/api/public/registrations").header("Host", PLATFORM_HOST).contentType(MediaType.APPLICATION_JSON).content(body).exchange();
        if (r.getResponse().getStatus() == 201) trackTenant(UUID.fromString(TenantApi.json(r, "$.tenantId")));
        return r;
    }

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

    // ---- cupones por correo (ADR-0102)

    @Test
    void sendingToAListCreatesOneSingleUseCouponPerEmailAndMailsEachCode() {
        MvcTestResult r = sendBatch("""
            {"emails":["ana@demo.test"," Ana@Demo.test ","luis@demo.test","no-es-correo",""],"planCode":"BASIC","period":"MONTHLY","grantDays":15,
             "note":"feria 2026","message":"Hola, prueba la plataforma con nosotros."}
            """);
        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        assertThat(TenantApi.<Integer>json(r, "$.created")).isEqualTo(2);   // duplicados fuera, en minúsculas
        assertThat(TenantApi.<Integer>json(r, "$.sent")).isEqualTo(2);
        assertThat(TenantApi.<List<String>>json(r, "$.failed")).isEmpty();
        assertThat(TenantApi.<List<String>>json(r, "$.invalid")).containsExactly("no-es-correo");
        List<String> codes = TenantApi.json(r, "$.coupons[*].code");
        List<String> to = TenantApi.json(r, "$.coupons[*].recipientEmail");
        assertThat(to).containsExactly("ana@demo.test", "luis@demo.test");
        assertThat(TenantApi.<List<Integer>>json(r, "$.coupons[*].maxRedemptions")).containsOnly(1);
        assertThat(TenantApi.<List<Integer>>json(r, "$.coupons[*].grantDays")).containsOnly(15);
        assertThat(TenantApi.<List<Object>>json(r, "$.coupons[*].sentAt")).doesNotContainNull();
        assertThat(mails.sent()).hasSize(2);
        var first = mails.sent().get(0);
        assertThat(first.to()).isEqualTo("ana@demo.test");
        assertThat(first.subject()).contains("invitación");
        assertThat(first.body()).contains(codes.get(0)).contains("https://aulasvirtuales.cloud/register?cupon=" + codes.get(0))
                .contains("15 días").contains("Hola, prueba la plataforma con nosotros.");
        assertThat(first.html()).contains(codes.get(0));

        // El cupón dura 15 días (no un mes) y es de un solo uso.
        assertThat(redeem(codes.get(0)).getResponse().getStatus()).isEqualTo(200);
        MvcTestResult o = api.get(admin, "/api/tenant/billing");
        assertThat(TenantApi.<String>json(o, "$.entitlement.planCode")).isEqualTo("BASIC");
        Instant end = Instant.parse(TenantApi.json(o, "$.current.currentPeriodEnd"));
        assertThat(end).isCloseTo(Instant.now().plus(15, ChronoUnit.DAYS), within(5, ChronoUnit.MINUTES));
        var other = provision("cpn3");
        TenantApi otherApi = new TenantApi(mvc, other.host());
        String otherAdmin = otherApi.login(other.adminEmail(), other.adminPassword());
        assertThat(otherApi.post(otherAdmin, "/api/tenant/billing/coupon", "{\"code\":\"" + codes.get(0) + "\"}").getResponse().getStatus()).isEqualTo(422);
        assertThat(TenantApi.body(platformGet("/api/platform/billing/coupons"))).contains("\"recipientEmail\":\"luis@demo.test\"");
    }

    @Test
    void batchWithoutAnyValidEmailOrWithAFreePlanIsRejected() {
        assertThat(sendBatch("{\"emails\":[\"nada\"],\"planCode\":\"BASIC\",\"period\":\"MONTHLY\",\"grantDays\":30}").getResponse().getStatus()).isEqualTo(422);
        assertThat(sendBatch("{\"emails\":[\"a@b.test\"],\"planCode\":\"FREE\",\"period\":\"MONTHLY\",\"grantDays\":30}").getResponse().getStatus()).isEqualTo(422);
        assertThat(sendBatch("{\"emails\":[\"a@b.test\"],\"planCode\":\"BASIC\",\"period\":\"MONTHLY\",\"grantDays\":0}").getResponse().getStatus()).isEqualTo(422);
        assertThat(mails.sent()).isEmpty();
    }

    @Test
    void aMailFailureLeavesTheCouponUnsentAndResendDeliversItLater() {
        mails.failing(true);
        MvcTestResult r = sendBatch("{\"emails\":[\"eva@demo.test\"],\"planCode\":\"BASIC\",\"period\":\"MONTHLY\",\"grantDays\":30}");
        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        assertThat(TenantApi.<Integer>json(r, "$.sent")).isZero();
        assertThat(TenantApi.<List<String>>json(r, "$.failed")).containsExactly("eva@demo.test");
        String id = TenantApi.json(r, "$.coupons[0].id");
        assertThat(TenantApi.<Object>json(r, "$.coupons[0].sentAt")).isNull();
        assertThat(platformPost("/api/platform/billing/coupons/" + id + "/send", "{}").getResponse().getStatus()).isEqualTo(503);
        mails.failing(false);
        MvcTestResult again = platformPost("/api/platform/billing/coupons/" + id + "/send", "{\"locale\":\"en\"}");
        assertThat(again.getResponse().getStatus()).isEqualTo(200);
        assertThat(TenantApi.<Object>json(again, "$.sentAt")).isNotNull();
        assertThat(mails.sent()).singleElement().satisfies(m -> {
            assertThat(m.to()).isEqualTo("eva@demo.test");
            assertThat(m.subject()).contains("invitation");
            assertThat(m.body()).contains("30 days");
        });
        // Un cupón manual (sin destinatario) no se puede reenviar.
        MvcTestResult manual = create("{\"planCode\":\"BASIC\",\"period\":\"MONTHLY\",\"maxRedemptions\":1}");
        assertThat(platformPost("/api/platform/billing/coupons/" + TenantApi.json(manual, "$.id") + "/send", "{}").getResponse().getStatus()).isEqualTo(409);
    }

    @Test
    void registeringWithAnInvitationCodeActivatesThePlanAndABadCodeStillRegisters() {
        MvcTestResult r = sendBatch("{\"emails\":[\"rector@nuevo.test\"],\"planCode\":\"STANDARD\",\"period\":\"MONTHLY\",\"grantDays\":45}");
        String code = TenantApi.json(r, "$.coupons[0].code");
        String slug = "cpn-reg-" + System.nanoTime() % 1_000_000;
        MvcTestResult reg = registerWithCoupon(slug, code.toLowerCase());   // el canje normaliza mayúsculas
        assertThat(reg.getResponse().getStatus()).isEqualTo(201);
        assertThat(TenantApi.<String>json(reg, "$.coupon.planCode")).isEqualTo("STANDARD");
        assertThat(TenantApi.<String>json(reg, "$.coupon.planName")).isNotBlank();
        assertThat(Instant.parse(TenantApi.json(reg, "$.coupon.until"))).isCloseTo(Instant.now().plus(45, ChronoUnit.DAYS), within(5, ChronoUnit.MINUTES));
        TenantApi fresh = new TenantApi(mvc, slug + ".aulasvirtuales.cloud");
        String token = fresh.login("rector@" + slug + ".test", "RectorClave123!");
        MvcTestResult o = fresh.get(token, "/api/tenant/billing");
        assertThat(TenantApi.<String>json(o, "$.entitlement.planCode")).isEqualTo("STANDARD");
        assertThat(TenantApi.<String>json(o, "$.current.source")).isEqualTo("COUPON");
        assertThat(TenantApi.body(platformGet("/api/platform/billing/coupons"))).contains("\"code\":\"" + code + "\",").contains("\"redeemedCount\":1");

        String slug2 = "cpn-bad-" + System.nanoTime() % 1_000_000;
        MvcTestResult bad = registerWithCoupon(slug2, "NOPE12345678");
        assertThat(bad.getResponse().getStatus()).isEqualTo(201);   // un código inválido nunca impide el registro
        assertThat(TenantApi.<Object>json(bad, "$.coupon")).isNull();
        // Y un cupón ya usado tampoco: la institución nace en FREE.
        String slug3 = "cpn-used-" + System.nanoTime() % 1_000_000;
        MvcTestResult used = registerWithCoupon(slug3, code);
        assertThat(used.getResponse().getStatus()).isEqualTo(201);
        assertThat(TenantApi.<Object>json(used, "$.coupon")).isNull();
    }

    @Test
    void manualCouponWithGrantDaysLastsThatManyDays() {
        String code = createCoupon("{\"planCode\":\"BASIC\",\"period\":\"ANNUAL\",\"maxRedemptions\":1,\"grantDays\":7}");
        assertThat(redeem(code).getResponse().getStatus()).isEqualTo(200);
        MvcTestResult o = api.get(admin, "/api/tenant/billing");
        assertThat(Instant.parse(TenantApi.json(o, "$.current.currentPeriodEnd"))).isCloseTo(Instant.now().plus(7, ChronoUnit.DAYS), within(5, ChronoUnit.MINUTES));
    }
}
