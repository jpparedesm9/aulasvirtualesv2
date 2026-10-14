package cloud.aulasvirtuales.lms.billing.internal.web;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.billing.internal.BillingTestSupport;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.support.FakePayPal;
import cloud.aulasvirtuales.lms.support.TenantApi;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

class PlatformPayPalControllerTest extends BillingTestSupport {

    @Test
    void viewMasksTheSecretAndShowsTheWebhookUrl() {
        MvcTestResult r = platformGet("/api/platform/settings/paypal");
        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        String body = TenantApi.body(r);
        assertThat(body).contains("\"configured\":true").contains("\"webhookUrl\":\"https://api.aulasvirtuales.cloud/api/webhooks/paypal\"")
                .doesNotContain(FakePayPal.CLIENT_SECRET).contains("\"last4\":\"0000\"");
    }

    @Test
    void putKeepsTheSecretWhenBlankAndTestObtainsAToken() {
        assertThat(platformPut("/api/platform/settings/paypal", "{\"mode\":\"sandbox\",\"clientId\":\"" + FakePayPal.CLIENT_ID
                + "\",\"clientSecret\":\"\",\"webhookId\":\"" + FakePayPal.WEBHOOK_ID + "\"}").getResponse().getStatus()).isEqualTo(200);
        assertThat(settings.fresh().values()).containsEntry(SettingKeys.PAYPAL_CLIENT_SECRET, FakePayPal.CLIENT_SECRET);
        MvcTestResult test = platformPost("/api/platform/settings/paypal/test", "{}");
        assertThat(TenantApi.body(test)).contains("\"ok\":true");
        assertThat(platformPut("/api/platform/settings/paypal", "{\"mode\":\"test\"}").getResponse().getStatus()).isEqualTo(422);
    }

    @Test
    void testWithWrongProposedCredentialsFailsWithoutPersistingThem() {
        MvcTestResult r = platformPost("/api/platform/settings/paypal/test",
                "{\"settings\":{\"clientId\":\"wrong-client-id-00000000000\",\"clientSecret\":\"wrong-secret-000000000000000\"}}");
        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        assertThat(TenantApi.body(r)).contains("\"ok\":false");
        assertThat(settings.fresh().values()).containsEntry(SettingKeys.PAYPAL_CLIENT_ID, FakePayPal.CLIENT_ID);
    }

    @Test
    void testWithANonJsonPayPalAnswerReportsNotOkInsteadOfFailing() {
        FakePayPal.get().respondWith("<html>502 Bad Gateway</html>");
        // credenciales propuestas distintas de las guardadas: no hay token cacheado y la petición llega al fake
        MvcTestResult r = platformPost("/api/platform/settings/paypal/test",
                "{\"settings\":{\"clientId\":\"other-client-id-0000000000000\",\"clientSecret\":\"other-secret-00000000000000\"}}");
        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        assertThat(TenantApi.body(r)).contains("\"ok\":false");
    }

    @Test
    void registerWebhookStoresTheIdAndIsIdempotent() {
        settings.clear(rootId, SettingKeys.PAYPAL_WEBHOOK_ID);
        assertThat(TenantApi.body(platformPost("/api/platform/settings/paypal/webhook", "{}"))).contains(FakePayPal.WEBHOOK_ID);
        assertThat(settings.fresh().values()).containsEntry(SettingKeys.PAYPAL_WEBHOOK_ID, FakePayPal.WEBHOOK_ID);
        platformPost("/api/platform/settings/paypal/webhook", "{}");
        assertThat(FakePayPal.get().count("POST", "/v1/notifications/webhooks")).isEqualTo(1);   // la segunda vez reutiliza el existente
        assertThat(TenantApi.body(platformGet("/api/platform/audit?limit=5"))).contains("paypal.webhook.register");
    }

    @Test
    void platformEndpointsNeedAPlatformToken() {
        assertThat(api.get(admin, "/api/platform/settings/paypal").getResponse().getStatus()).isIn(401, 403);
    }
}
