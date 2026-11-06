package cloud.aulasvirtuales.lms.billing.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.support.FakePayPal;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/** Paquetes (ADR-0101 §3): compra con PayPal Orders, acreditación idempotente entre retorno y webhook, y uso de los créditos. */
class PackFlowTest extends BillingTestSupport {

    @Autowired PackOrderStore orders;
    @Autowired PaymentStore payments;
    @Autowired PayPalEventStore eventStore;
    /** Ids de evento únicos por ejecución: la tabla de eventos de PayPal es global y una base externa conserva los de ejecuciones anteriores. */
    private final String run = UUID.randomUUID().toString().substring(0, 8);

    private MvcTestResult webhook(String body) {
        return mvc.post().uri("/api/webhooks/paypal").contentType(MediaType.APPLICATION_JSON).content(body)
                .header("PAYPAL-TRANSMISSION-ID", "tx-" + UUID.randomUUID()).header("PAYPAL-TRANSMISSION-TIME", "2026-11-06T10:00:00Z")
                .header("PAYPAL-TRANSMISSION-SIG", "ok").header("PAYPAL-CERT-URL", "https://api.sandbox.paypal.com/cert").header("PAYPAL-AUTH-ALGO", "SHA256withRSA")
                .exchange();
    }

    @Test
    void buyingAPackCreatesAnOrderAndTheReturnCapturesAndCreditsOnce() {
        MvcTestResult c = api.post(admin, "/api/tenant/billing/packs/MEET_1000/checkout", "{}");
        assertThat(c.getResponse().getStatus()).isEqualTo(200);
        String approve = TenantApi.json(c, "$.approveUrl");
        assertThat(approve).contains("checkoutnow?token=O-");
        UUID orderId = UUID.fromString(TenantApi.json(c, "$.orderId"));
        String paypalId = orders.byId(orderId).orElseThrow().paypalOrderId();
        assertThat(FakePayPal.get().order(paypalId).orElseThrow().amount()).isEqualTo("6.00");

        // sin aprobar aún: 409 y nada acreditado
        assertThat(api.post(admin, "/api/tenant/billing/packs/return", "{\"orderId\":\"" + orderId + "\"}").getResponse().getStatus()).isEqualTo(409);
        FakePayPal.get().approveOrder(paypalId);
        MvcTestResult back = api.post(admin, "/api/tenant/billing/packs/return", "{\"orderId\":\"" + orderId + "\"}");
        assertThat(back.getResponse().getStatus()).isEqualTo(200);
        assertThat(TenantApi.<Integer>json(back, "$.entitlement.quotas.meetingMinutes.credits")).isEqualTo(1000);
        assertThat(TenantApi.<Integer>json(back, "$.entitlement.quotas.recordingMinutes.credits")).isEqualTo(100);   // bonificación
        assertThat(TenantApi.<Integer>json(back, "$.credits.length()")).isEqualTo(2);
        assertThat(TenantApi.body(back)).contains("\"amountCents\":600");
        assertThat(orders.byId(orderId).orElseThrow().status()).isEqualTo(PackOrderStore.COMPLETED);
        // repetir el retorno no duplica
        assertThat(TenantApi.<Integer>json(api.post(admin, "/api/tenant/billing/packs/return", "{\"orderId\":\"" + orderId + "\"}"), "$.credits.length()")).isEqualTo(2);
        assertThat(payments.ofTenant(t.tenantId(), 10)).hasSize(1);
        assertThat(payments.ofTenant(t.tenantId(), 10).get(0).kind()).isEqualTo("ADDON_PACK");

        // el webhook de la captura llega después: idempotente
        String capture = FakePayPal.get().webhookEvent("WH-P1-" + run, "PAYMENT.CAPTURE.COMPLETED",
                "{\"id\":\"CAP-" + paypalId + "\",\"status\":\"COMPLETED\",\"custom_id\":\"pack:" + orderId + "\",\"amount\":{\"currency_code\":\"USD\",\"value\":\"6.00\"}}");
        assertThat(webhook(capture).getResponse().getStatus()).isEqualTo(200);
        assertThat(TenantApi.<Integer>json(api.get(admin, "/api/tenant/billing"), "$.credits.length()")).isEqualTo(2);
        assertThat(payments.ofTenant(t.tenantId(), 10)).hasSize(1);
    }

    @Test
    void theWebhookAloneCreditsAPackWhenTheReturnNeverHappens() {
        MvcTestResult c = api.post(admin, "/api/tenant/billing/packs/AI_1000/checkout", "{}");
        UUID orderId = UUID.fromString(TenantApi.json(c, "$.orderId"));
        String paypalId = orders.byId(orderId).orElseThrow().paypalOrderId();
        String capture = FakePayPal.get().webhookEvent("WH-P2-" + run, "PAYMENT.CAPTURE.COMPLETED",
                "{\"id\":\"CAP-X\",\"status\":\"COMPLETED\",\"custom_id\":\"pack:" + orderId + "\",\"amount\":{\"currency_code\":\"USD\",\"value\":\"7.00\"}}");
        assertThat(webhook(capture).getResponse().getStatus()).isEqualTo(200);
        assertThat(eventStore.errorOf("WH-P2-" + run).orElse(null)).as("nota del evento").isNull();
        MvcTestResult o = api.get(admin, "/api/tenant/billing");
        assertThat(TenantApi.<Integer>json(o, "$.entitlement.quotas.aiCalls.credits")).isEqualTo(1000);
        assertThat(TenantApi.<Integer>json(o, "$.entitlement.quotas.aiCalls.limit")).isEqualTo(100);   // 100 del plan gratuito + 1000 de créditos
        assertThat(orders.byPayPalId(paypalId).orElseThrow().status()).isEqualTo(PackOrderStore.COMPLETED);
        // una captura ajena no es nuestra y queda anotada sin acción
        String foreign = FakePayPal.get().webhookEvent("WH-P3-" + run, "PAYMENT.CAPTURE.COMPLETED", "{\"id\":\"CAP-Y\",\"status\":\"COMPLETED\",\"custom_id\":\"otro\",\"amount\":{\"value\":\"1.00\"}}");
        assertThat(webhook(foreign).getResponse().getStatus()).isEqualTo(200);
    }

    @Test
    void unknownOrInactivePackIs404AndWithoutPayPalIs503() {
        assertThat(api.post(admin, "/api/tenant/billing/packs/NOPE/checkout", "{}").getResponse().getStatus()).isEqualTo(404);
        PayPalTestSettingsHolder.clear(this);
        assertThat(api.post(admin, "/api/tenant/billing/packs/AI_1000/checkout", "{}").getResponse().getStatus()).isEqualTo(503);
    }

    /** Pequeño puente para limpiar PayPal desde dentro de la prueba (la base lo restaura al terminar). */
    static final class PayPalTestSettingsHolder {
        static void clear(PackFlowTest t) { cloud.aulasvirtuales.lms.support.PayPalTestSettings.clear(t.settings, t.rootId); }
    }
}
