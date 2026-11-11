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

    private static final String VERIFY = "/v1/notifications/verify-webhook-signature";

    private static Map<String, String> signedHeaders() {
        return Map.of("PAYPAL-TRANSMISSION-ID", "t1", "PAYPAL-TRANSMISSION-TIME", "2026-10-14T00:00:00Z",
                "PAYPAL-TRANSMISSION-SIG", "ok", "PAYPAL-CERT-URL", "https://api.paypal.com/cert", "PAYPAL-AUTH-ALGO", "SHA256withRSA");
    }

    private boolean verify(PayPalConfig c, String body) {
        return client.verifyWebhookSignature(c, signedHeaders(), body.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void injectedWebhookBodyCannotOverrideTheWebhookIdAndNeverReachesPayPal() {
        PayPalConfig c = config.fresh();
        // un evento legítimo seguido de un webhook_id ajeno: concatenado como texto sustituiría el nuestro en el sobre
        assertThat(verify(c, "{\"id\":\"WH-1\",\"event_type\":\"X\"},\"webhook_id\":\"WHATTACKER001\"")).isFalse();
        assertThat(verify(c, "{\"id\":\"WH-1\"},\"webhook_id\":\"" + FakePayPal.WEBHOOK_ID + "\"")).isFalse();
        assertThat(FakePayPal.get().count("POST", VERIFY)).isZero();   // rechazado antes de llamar a PayPal
    }

    @Test
    void nonObjectOrMalformedWebhookBodiesAreRejected() {
        PayPalConfig c = config.fresh();
        for (String body : List.of("[{\"id\":\"WH-1\"}]", "\"WH-1\"", "42", "null", "", "   ", "not json", "{\"id\":\"WH-1\"} garbage",
                "{\"id\":\"WH-1\"}{\"id\":\"WH-2\"}", "{\"id\":\"WH-1\",\"id\":\"WH-2\"}", "{\"id\":")) {
            assertThat(verify(c, body)).as("cuerpo: %s", body).isFalse();
        }
        assertThat(client.verifyWebhookSignature(c, signedHeaders(), null)).isFalse();
        assertThat(FakePayPal.get().count("POST", VERIFY)).isZero();
    }

    @Test
    void theOriginalBodyBytesReachPayPalUntouched() {
        PayPalConfig c = config.fresh();
        // la verificación de PayPal es un CRC sobre el cuerpo original: 1.10 no puede pasar a 1.1 ni 1E2 a 100.0, ni los acentos cambiar
        String body = " {\"id\":\"WH-1\",\"event_type\":\"PAYMENT.SALE.COMPLETED\",\"resource\":{\"amount\":{\"total\":1.10,\"big\":1E2},"
                + "\"note\":\"Educación \\u00e9 ñandú 😀\",\"esc\":\"a\\\"b\"}}\n";
        assertThat(verify(c, body)).isTrue();
        assertThat(FakePayPal.get().lastWebhookEventText()).isEqualTo(body.strip());
    }

    @Test
    void missingHeaderOrUnconfiguredPayPalMeansFalse() {
        PayPalConfig c = config.fresh();
        String body = "{\"id\":\"WH-1\"}";
        Map<String, String> noSig = new java.util.HashMap<>(signedHeaders());
        noSig.remove("PAYPAL-TRANSMISSION-SIG");
        assertThat(client.verifyWebhookSignature(c, noSig, body.getBytes(StandardCharsets.UTF_8))).isFalse();
        Map<String, String> blank = new java.util.HashMap<>(signedHeaders());
        blank.put("PAYPAL-CERT-URL", " ");
        assertThat(client.verifyWebhookSignature(c, blank, body.getBytes(StandardCharsets.UTF_8))).isFalse();
        assertThat(verify(new PayPalConfig("sandbox", null, null, FakePayPal.WEBHOOK_ID, null), body)).isFalse();
        assertThat(verify(new PayPalConfig("sandbox", FakePayPal.CLIENT_ID, FakePayPal.CLIENT_SECRET, null, null), body)).isFalse();
        assertThat(FakePayPal.get().count("POST", VERIFY)).isZero();
    }

    @Test
    void payPalAnsweringNonJsonOnVerificationMeansFalseNotAnException() {
        PayPalConfig c = config.fresh();
        client.token(c);   // token ya cacheado: la respuesta rara llega en la verificación
        FakePayPal.get().respondWith("<html>502 Bad Gateway</html>");
        assertThat(verify(c, "{\"id\":\"WH-1\"}")).isFalse();
    }

    @Test
    void non2xxJsonOrBlankTokenResponsesBecomePayPalError() {
        PayPalConfig c = config.fresh();
        FakePayPal.get().respondWith("<html>proxy</html>");
        assertThatThrownBy(() -> client.getSubscription(c, "I-1")).isInstanceOf(DomainException.class)
                .extracting(e -> ((DomainException) e).code()).isEqualTo(ErrorCode.PAYPAL_ERROR);
        FakePayPal.get().respondWith("{\"access_token\":\"\"}");
        PayPalConfig fresh = new PayPalConfig("sandbox", "other-client-id-0000000000000", "other-secret-00000000000000", null, null);   // sin token cacheado
        assertThatThrownBy(() -> client.token(fresh)).isInstanceOf(DomainException.class)
                .extracting(e -> ((DomainException) e).code()).isEqualTo(ErrorCode.PAYPAL_ERROR);
        FakePayPal.get().respondWith("{}");
        assertThatThrownBy(() -> client.token(fresh)).isInstanceOf(DomainException.class)
                .extracting(e -> ((DomainException) e).code()).isEqualTo(ErrorCode.PAYPAL_ERROR);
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

    @Test
    void refundsASaleSendingTheIdempotencyHeaderAndParsesIdAndAmount() {
        PayPalConfig c = config.fresh();
        FakePayPal.get().registerSale("SALE-1", "20.00");
        PayPalClient.Refund r = client.refundSale(c, "SALE-1", "req-abc");
        assertThat(r.id()).startsWith("REF-");
        assertThat(r.state()).isEqualTo("completed");
        assertThat(r.amountCents()).isEqualTo(2000);
        assertThat(FakePayPal.get().refundRequestIds("SALE-1")).containsExactly("req-abc");
        assertThat(FakePayPal.get().refundBody("SALE-1")).isEqualTo("{}");
        assertThat(client.refundSale(c, "SALE-1", "req-abc").id()).isEqualTo(r.id());
    }

    @Test
    void refundFailureBecomesPayPalErrorWithStatus() {
        PayPalConfig c = config.fresh();
        FakePayPal.get().failRefund(true);
        assertThatThrownBy(() -> client.refundSale(c, "SALE-2", "req-x")).isInstanceOfSatisfying(DomainException.class, e -> {
            assertThat(e.code()).isEqualTo(ErrorCode.PAYPAL_ERROR);
            assertThat(e.properties()).containsEntry("status", 422);
        });
    }

    @Test
    void createSubscriptionWithFutureStartSendsStartTime() {
        PayPalConfig c = config.fresh();
        String plan = client.createPlan(c, client.createProduct(c, "Aulas Virtuales"), "Básico mensual", 2000, "MONTH");
        Instant start = Instant.now().plusSeconds(10 * 86400).truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
        PayPalClient.Subscription s = client.createSubscription(c, plan, t.tenantId().toString(), start, "https://x.test/r", "https://x.test/c");
        assertThat(FakePayPal.get().subscription(s.id()).orElseThrow().startTime()).isEqualTo(start);
    }
}
