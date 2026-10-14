package cloud.aulasvirtuales.lms.billing.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.billing.internal.paypal.PayPalClient;
import cloud.aulasvirtuales.lms.billing.internal.paypal.PayPalConfig;
import cloud.aulasvirtuales.lms.billing.internal.paypal.PayPalConfigProvider;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.support.FakePayPal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class PayPalClientTest extends BillingTestSupport {

    @Autowired PayPalClient client;
    @Autowired PayPalConfigProvider config;

    @Test
    void createsProductPlanAndSubscriptionAndReadsItBack() {
        PayPalConfig c = config.fresh();
        assertThat(c.configured()).isTrue();
        String product = client.createProduct(c, "Aulas Virtuales");
        String plan = client.createPlan(c, product, "Básico mensual", 2000, "MONTH");
        PayPalClient.Subscription s = client.createSubscription(c, plan, t.tenantId().toString(), null, "https://x.test/r", "https://x.test/c");
        assertThat(s.status()).isEqualTo("APPROVAL_PENDING");
        assertThat(s.approveUrl()).startsWith(FakePayPal.get().baseUrl() + "/approve/");
        FakePayPal.get().activate(s.id());
        PayPalClient.Subscription again = client.getSubscription(c, s.id());
        assertThat(again.status()).isEqualTo("ACTIVE");
        assertThat(again.nextBillingTime()).isAfter(Instant.now());
        client.cancelSubscription(c, s.id(), "test");
        assertThat(client.getSubscription(c, s.id()).status()).isEqualTo("CANCELLED");
        // token cacheado: seis llamadas autenticadas y, como mucho, una petición de token (puede venir ya cacheado de otra prueba)
        assertThat(FakePayPal.get().count("POST", "/v1/oauth2/token")).isLessThanOrEqualTo(1);
    }

    @Test
    void verifiesWebhookSignaturesThroughPayPal() {
        PayPalConfig c = config.fresh();
        Map<String, String> headers = Map.of("PAYPAL-TRANSMISSION-ID", "t1", "PAYPAL-TRANSMISSION-TIME", "2026-10-14T00:00:00Z",
                "PAYPAL-TRANSMISSION-SIG", "ok", "PAYPAL-CERT-URL", "https://api.paypal.com/cert", "PAYPAL-AUTH-ALGO", "SHA256withRSA");
        byte[] body = "{\"id\":\"WH-1\",\"event_type\":\"X\"}".getBytes(StandardCharsets.UTF_8);
        assertThat(client.verifyWebhookSignature(c, headers, body)).isTrue();
        Map<String, String> bad = new java.util.HashMap<>(headers);
        bad.put("PAYPAL-TRANSMISSION-SIG", "invalid");
        assertThat(client.verifyWebhookSignature(c, bad, body)).isFalse();
    }

    @Test
    void wrongCredentialsBecomePayPalError() {
        PayPalConfig c = new PayPalConfig("sandbox", "wrong-client-id-00000000000", "wrong-secret-000000000000000", null, null);
        assertThatThrownBy(() -> client.token(c)).isInstanceOf(DomainException.class)
                .extracting(e -> ((DomainException) e).code()).isEqualTo(ErrorCode.PAYPAL_ERROR);
    }

    @Test
    void unconfiguredCredentialsAreReportedAsNotConfigured() {
        PayPalConfig c = new PayPalConfig("sandbox", null, null, null, null);
        assertThatThrownBy(() -> client.token(c)).isInstanceOf(DomainException.class)
                .extracting(e -> ((DomainException) e).code()).isEqualTo(ErrorCode.PAYPAL_NOT_CONFIGURED);
    }

    @Test
    void registersAndListsWebhooks() {
        PayPalConfig c = config.fresh();
        String id = client.createWebhook(c, "https://api.aulasvirtuales.cloud/api/webhooks/paypal", List.of("PAYMENT.SALE.COMPLETED"));
        assertThat(id).isEqualTo(FakePayPal.WEBHOOK_ID);
        assertThat(client.listWebhooks(c)).extracting(PayPalClient.Webhook::url).containsExactly("https://api.aulasvirtuales.cloud/api/webhooks/paypal");
    }
}
