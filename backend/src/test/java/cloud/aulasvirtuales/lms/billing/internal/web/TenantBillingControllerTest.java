package cloud.aulasvirtuales.lms.billing.internal.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import cloud.aulasvirtuales.lms.billing.SubscriptionStatus;
import cloud.aulasvirtuales.lms.billing.internal.BillingTestSupport;
import cloud.aulasvirtuales.lms.billing.internal.SubscriptionStore;
import cloud.aulasvirtuales.lms.support.FakePayPal;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/** «Plan y uso»: cancelar el plan con motivo opcional (cuerpo opcional) y «Mantener mi plan». */
class TenantBillingControllerTest extends BillingTestSupport {

    @AfterEach
    void restoreCatalog() { superuser("UPDATE billing_plan SET paypal_plan_monthly_id = NULL, paypal_plan_annual_id = NULL"); }

    private SubscriptionStore.Sub sub(String id) { return subs.byId(UUID.fromString(id)).orElseThrow(); }

    private String activeBasic() {
        String id = TenantApi.json(api.post(admin, "/api/tenant/billing/checkout", "{\"planCode\":\"BASIC\",\"period\":\"MONTHLY\"}"), "$.subscriptionId");
        FakePayPal.get().activate(sub(id).paypalSubscriptionId());
        assertThat(api.post(admin, "/api/tenant/billing/return", "{\"subscriptionId\":\"" + id + "\"}").getResponse().getStatus()).isEqualTo(200);
        return id;
    }

    /** POST sin cuerpo, como lo envía hoy la interfaz. */
    private MvcTestResult postWithoutBody(String uri) {
        return mvc.post().uri(uri).header("Host", t.host()).header("Authorization", "Bearer " + admin).exchange();
    }

    @Test
    void cancelWithAReasonIsShownInTheOverviewAndOffersToKeepThePlan() {
        String id = activeBasic();
        MvcTestResult r = api.post(admin, "/api/tenant/billing/cancel", "{\"reasonCode\":\"SWITCHING\",\"reasonText\":\"Nos vamos a otra plataforma\"}");
        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        assertThat(TenantApi.<String>json(r, "$.current.id")).isEqualTo(id);
        assertThat(TenantApi.<String>json(r, "$.current.cancelReasonCode")).isEqualTo("SWITCHING");
        assertThat(TenantApi.<String>json(r, "$.current.cancelReasonText")).isEqualTo("Nos vamos a otra plataforma");
        assertThat(TenantApi.<String>json(r, "$.current.cancelOrigin")).isEqualTo("SELF");
        assertThat(Instant.parse(TenantApi.json(r, "$.current.cancelRequestedAt"))).isCloseTo(Instant.now(), within(1, ChronoUnit.MINUTES));
        assertThat(TenantApi.<Boolean>json(r, "$.current.cancelAtPeriodEnd")).isTrue();
        assertThat(TenantApi.<Boolean>json(r, "$.keepAvailable")).isTrue();
        assertThat(TenantApi.<String>json(r, "$.entitlement.planCode")).isEqualTo("BASIC");
    }

    @Test
    void cancelWithoutABodyStillWorksAndAnUnknownReasonIsAValidationError() {
        String id = activeBasic();
        assertThat(api.post(admin, "/api/tenant/billing/cancel", "{\"reasonCode\":\"BOGUS\"}").getResponse().getStatus()).isEqualTo(422);
        assertThat(api.post(admin, "/api/tenant/billing/cancel", "{\"reasonText\":\"" + "x".repeat(501) + "\"}").getResponse().getStatus()).isEqualTo(422);
        assertThat(sub(id).cancelAtPeriodEnd()).isFalse();   // nada registrado
        MvcTestResult r = postWithoutBody("/api/tenant/billing/cancel");
        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        assertThat(TenantApi.<Object>json(r, "$.current.cancelReasonCode")).isNull();
        assertThat(sub(id).cancellation()).isNotNull();
        assertThat(postWithoutBody("/api/tenant/billing/cancel").getResponse().getStatus()).isEqualTo(409);   // ya cancelado
    }

    @Test
    void keepStartsANewCheckoutAtThePeriodEndAndIsRejectedWithoutACancelledPlan() {
        assertThat(postWithoutBody("/api/tenant/billing/keep").getResponse().getStatus()).isEqualTo(409);   // sin plan de pago
        String id = activeBasic();
        assertThat(postWithoutBody("/api/tenant/billing/keep").getResponse().getStatus()).isEqualTo(409);   // vigente sin cancelar
        assertThat(TenantApi.<Boolean>json(api.get(admin, "/api/tenant/billing"), "$.keepAvailable")).isFalse();
        postWithoutBody("/api/tenant/billing/cancel");
        Instant end = sub(id).currentPeriodEnd();
        MvcTestResult r = postWithoutBody("/api/tenant/billing/keep");
        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        assertThat(TenantApi.<String>json(r, "$.approveUrl")).startsWith(FakePayPal.get().baseUrl() + "/approve/");
        SubscriptionStore.Sub successor = sub(TenantApi.json(r, "$.subscriptionId"));
        assertThat(successor.status()).isEqualTo(SubscriptionStatus.PENDING);
        assertThat(successor.effectiveFrom()).isCloseTo(end, within(1, ChronoUnit.SECONDS));
        // un alumno no puede
        api.createUser(admin, "alumna");
        MvcTestResult student = mvc.post().uri("/api/tenant/billing/keep").header("Host", t.host())
                .header("Authorization", "Bearer " + api.login("alumna", "ClaveUser123")).exchange();
        assertThat(student.getResponse().getStatus()).isEqualTo(403);
    }
}
