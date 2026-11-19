package cloud.aulasvirtuales.lms.membership.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.support.FakePayPal;
import cloud.aulasvirtuales.lms.support.PagoPluxTestSettings;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

class MembershipOfferTest extends MembershipTestSupport {

    @Autowired MembershipOfferService offerService;

    private MvcTestResult put(String json) { return api.put(admin, "/api/tenant/membership/offer", json); }

    private static String offer(boolean enabled, int price) {
        return "{\"enabled\":%s,\"priceCents\":%d,\"title\":\"Comunidad\",\"benefits\":\"Todos los cursos\\nForo\"}".formatted(enabled, price);
    }

    @Test
    void enablingWorksOnAnyPlanSinceV2AndSavingADisabledOfferToo() {
        // v2 (ADR-0101): vender está en todos los planes, también en el gratuito; ya no hace falta el plan Comunidad.
        assertThat(put(offer(false, 1500)).getResponse().getStatus()).isEqualTo(200);
        MvcTestResult ok = put(offer(true, 1500));
        assertThat(ok.getResponse().getStatus()).isEqualTo(200);
        MvcTestResult read = api.get(admin, "/api/tenant/membership/offer");
        assertThat(TenantApi.<Boolean>json(read, "$.enabled")).isTrue();
        assertThat(TenantApi.<Boolean>json(read, "$.sellingEnabled")).isTrue();
        assertThat(TenantApi.<Integer>json(read, "$.priceCents")).isEqualTo(1500);
        assertThat(TenantApi.<String>json(read, "$.benefits")).isEqualTo("Todos los cursos\nForo");
        assertThat(offerService.open(t.tenantId())).isTrue();
    }

    /** Precio 1000 con el plan al 8 %: tarifa estimada 84 y comisión 80, la misma cuenta de una venta real (836). */
    @Test
    void offerShowsWhatTheInstitutionReceives() {
        community();
        revokePlans(t.tenantId());
        grantPlan(t.tenantId(), "BASIC");   // comisión del 8 %
        put(offer(true, 1000));
        MvcTestResult read = api.get(admin, "/api/tenant/membership/offer");
        assertThat(TenantApi.<Integer>json(read, "$.estimatedNetCents")).isEqualTo(836);
        assertThat(TenantApi.<Integer>json(put(offer(true, 0)), "$.estimatedNetCents")).isZero();
        // 2000: tarifa estimada 138 (5,4 % + 30) y comisión 160 (8 %)
        assertThat(TenantApi.<Integer>json(put(offer(false, 2000)), "$.estimatedNetCents")).isEqualTo(1702);
    }

    @Test
    void priceAndTextsAreValidated() {
        community();
        assertThat(put(offer(true, 100_001)).getResponse().getStatus()).isEqualTo(422);
        assertThat(put(offer(true, -1)).getResponse().getStatus()).isEqualTo(422);
        assertThat(put("{\"enabled\":true,\"priceCents\":1500,\"title\":\"" + "x".repeat(81) + "\"}").getResponse().getStatus()).isEqualTo(422);
        assertThat(put("{\"enabled\":true,\"priceCents\":1500,\"benefits\":\"" + "x".repeat(601) + "\"}").getResponse().getStatus()).isEqualTo(422);
        assertThat(put("{\"priceCents\":1500}").getResponse().getStatus()).isEqualTo(422);
        assertThat(put(offer(true, 100_000)).getResponse().getStatus()).isEqualTo(200);
    }

    @Test
    void aPaidOfferNeedsPayPalButAFreeOneDoesNot() {
        community();
        settings.clear(rootId, SettingKeys.PAYPAL_CLIENT_SECRET);
        assertThat(put(offer(true, 1500)).getResponse().getStatus()).isEqualTo(503);
        assertThat(put(offer(true, 0)).getResponse().getStatus()).isEqualTo(200);
    }

    /** Ruling 13: con solo PagoPlux activo se puede abrir una oferta de pago (sin crear nada en PayPal). */
    @Test
    void aPaidOfferCanBeOpenedWithOnlyPagoPluxEnabled() {
        community();
        settings.clear(rootId, SettingKeys.PAYPAL_CLIENT_SECRET);
        PagoPluxTestSettings.configure(settings, rootId);
        try {
            assertThat(put(offer(true, 1500)).getResponse().getStatus()).isEqualTo(200);
            MvcTestResult read = api.get(admin, "/api/tenant/membership/offer");
            assertThat(TenantApi.<Boolean>json(read, "$.enabled")).isTrue();
            assertThat(TenantApi.<Boolean>json(read, "$.sellingEnabled")).isTrue();
            assertThat(TenantApi.<Boolean>json(read, "$.paypalConfigured")).isFalse();
            assertThat(TenantApi.<Boolean>json(read, "$.pagoPluxEnabled")).isTrue();
            assertThat(offerService.open(t.tenantId())).isTrue();
            assertThat(FakePayPal.get().planCount()).isZero();
        } finally {
            PagoPluxTestSettings.clear(settings, rootId);
        }
    }

    @Test
    void aPaidOfferStillNeedsAProviderWhenNeitherIsConfigured() {
        community();
        settings.clear(rootId, SettingKeys.PAYPAL_CLIENT_SECRET);
        MvcTestResult r = put(offer(true, 1500));
        assertThat(r.getResponse().getStatus()).isEqualTo(503);
        assertThat(TenantApi.<String>json(r, "$.code")).isEqualTo("PAYPAL_NOT_CONFIGURED");
        assertThat(put(offer(true, 0)).getResponse().getStatus()).isEqualTo(200);
        assertThat(put(offer(false, 1500)).getResponse().getStatus()).isEqualTo(200);   // guardar cerrada sigue valiendo
    }

    @Test
    void payPalOnlyOfferBehaviorIsUnchanged() {
        community();   // PayPal configurado, PagoPlux no
        assertThat(put(offer(true, 1500)).getResponse().getStatus()).isEqualTo(200);
        MvcTestResult read = api.get(admin, "/api/tenant/membership/offer");
        assertThat(TenantApi.<Boolean>json(read, "$.paypalConfigured")).isTrue();
        assertThat(TenantApi.<Boolean>json(read, "$.pagoPluxEnabled")).isFalse();
        assertThat(FakePayPal.get().planCount()).isZero();   // el plan sigue siendo perezoso
    }

    @Test
    void thePayPalPlanIsCreatedLazilyOncePerPriceAndAPriceChangeCreatesANewOne() {
        community();
        put(offer(true, 1500));
        assertThat(FakePayPal.get().planCount()).isZero();   // perezoso: nada en PayPal hasta la primera alta
        MembershipOfferService.PayPalPlan first = offerService.ensurePayPalPlan(t.tenantId());
        assertThat(offerService.ensurePayPalPlan(t.tenantId())).isEqualTo(first);
        assertThat(first.priceCents()).isEqualTo(1500);
        assertThat(FakePayPal.get().planPrice(first.id())).contains("15.00");
        assertThat(FakePayPal.get().planCount()).isEqualTo(1);
        put(offer(true, 2500));
        assertThat(offers.get(t.tenantId()).paypalPlanId()).isNull();
        MembershipOfferService.PayPalPlan second = offerService.ensurePayPalPlan(t.tenantId());
        assertThat(second.id()).isNotEqualTo(first.id());
        assertThat(FakePayPal.get().planPrice(second.id())).contains("25.00");
    }

    @Test
    void concurrentJoinsCreateASinglePayPalPlan() throws Exception {
        community();
        put(offer(true, 1500));
        ExecutorService pool = Executors.newFixedThreadPool(4);
        CountDownLatch go = new CountDownLatch(1);
        try {
            List<Future<MembershipOfferService.PayPalPlan>> results = new ArrayList<>();
            for (int i = 0; i < 4; i++) results.add(pool.submit(() -> { go.await(); return offerService.ensurePayPalPlan(t.tenantId()); }));
            go.countDown();
            String id = results.get(0).get(30, TimeUnit.SECONDS).id();
            for (Future<MembershipOfferService.PayPalPlan> f : results) assertThat(f.get(30, TimeUnit.SECONDS).id()).isEqualTo(id);
        } finally {
            pool.shutdownNow();
        }
        assertThat(FakePayPal.get().planCount()).isEqualTo(1);
    }

    @Test
    void aFailedPlanCreationLeavesNoPlanAndTheNextCallCreatesExactlyOne() {
        community();
        put(offer(true, 1500));
        FakePayPal.get().failPlanCreation(true);
        try {
            assertThatThrownBy(() -> offerService.ensurePayPalPlan(t.tenantId())).isInstanceOf(DomainException.class);
        } finally {
            FakePayPal.get().failPlanCreation(false);
        }
        assertThat(offers.get(t.tenantId()).paypalPlanId()).isNull();
        assertThat(FakePayPal.get().planCount()).isZero();
        MembershipOfferService.PayPalPlan plan = offerService.ensurePayPalPlan(t.tenantId());
        assertThat(plan.priceCents()).isEqualTo(1500);
        assertThat(FakePayPal.get().planCount()).isEqualTo(1);
        assertThat(offers.get(t.tenantId()).paypalPlanId()).isEqualTo(plan.id());
    }

    @Test
    void manyConcurrentJoinsAcrossTheLockCreateASinglePlan() throws Exception {
        community();
        put(offer(true, 1500));
        int n = 6;
        ExecutorService pool = Executors.newFixedThreadPool(n);
        CountDownLatch go = new CountDownLatch(1);
        try {
            List<Future<MembershipOfferService.PayPalPlan>> results = new ArrayList<>();
            for (int i = 0; i < n; i++) results.add(pool.submit(() -> { go.await(); return offerService.ensurePayPalPlan(t.tenantId()); }));
            go.countDown();
            String id = results.get(0).get(30, TimeUnit.SECONDS).id();
            for (Future<MembershipOfferService.PayPalPlan> f : results) assertThat(f.get(30, TimeUnit.SECONDS).id()).isEqualTo(id);
        } finally {
            pool.shutdownNow();
        }
        assertThat(FakePayPal.get().planCount()).isEqualTo(1);
    }

    @Test
    void onlyMembershipManagersReachTheOffer() {
        community();
        api.createUser(admin, "alumno1");
        String student = api.login("alumno1", "ClaveUser123");
        assertThat(api.get(student, "/api/tenant/membership/offer").getResponse().getStatus()).isEqualTo(403);
        assertThat(api.put(student, "/api/tenant/membership/offer", offer(false, 0)).getResponse().getStatus()).isEqualTo(403);
    }
}
