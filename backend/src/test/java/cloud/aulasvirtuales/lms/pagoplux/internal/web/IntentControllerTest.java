package cloud.aulasvirtuales.lms.pagoplux.internal.web;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.billing.internal.BillingTestSupport;
import cloud.aulasvirtuales.lms.pagoplux.internal.PaymentIntentStore;
import cloud.aulasvirtuales.lms.support.PagoPluxTestSettings;
import cloud.aulasvirtuales.lms.support.RecordingPurposeHandler;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/**
 * Endpoints de pedido (spec docs/superpowers/specs/2026-11-18-pagoplux-diseno.md §4.4 y §5): crear con sesión (y {@code billing:manage} para
 * {@code PLAN}/{@code PACK}), crear en público (solo {@code MEMBERSHIP}) y consultar el estado por el id aleatorio del pedido, solo dentro
 * de la institución del host. Los pedidos caen con las instituciones de la prueba ({@code ON DELETE CASCADE}).
 */
class IntentControllerTest extends BillingTestSupport {

    private static final String TENANT_URI = "/api/tenant/pagoplux/intents";
    private static final String PUBLIC_URI = "/api/public/pagoplux/intents";
    private static final String CLAIM_URI = "/api/public/pagoplux/claim";
    private static final String USER_PASSWORD = "ClaveUser123";

    @Autowired RecordingPurposeHandler handler;
    @Autowired PaymentIntentStore intents;

    @BeforeEach
    void setUpPagoPlux() {
        PagoPluxTestSettings.configure(settings, rootId);
        handler.reset();
        handler.arm("PLAN", 2500);
        handler.arm("PACK", 1500);
        handler.arm("MEMBERSHIP", 1000);
    }

    @AfterEach
    void tearDownPagoPlux() {
        handler.reset();
        PagoPluxTestSettings.clear(settings, rootId);
    }

    private static String body(String purpose, String ref, String identification) {
        return """
                {"purpose":"%s","ref":"%s","payer":{"identification":"%s","name":"Maria Zambrano","phone":"0991234567","address":"Av. Siempre Viva 742","email":"maria@pagador.test"}}"""
                .formatted(purpose, ref, identification);
    }

    private static String body(String purpose, String ref) { return body(purpose, ref, "1710034065"); }

    private MvcTestResult publicPost(String host, String json) {
        return mvc.post().uri(PUBLIC_URI).header("Host", host).contentType(MediaType.APPLICATION_JSON).content(json).exchange();
    }

    private MvcTestResult publicGet(String host, UUID id) { return mvc.get().uri(PUBLIC_URI + "/" + id).header("Host", host).exchange(); }

    private static int status(MvcTestResult r) { return r.getResponse().getStatus(); }

    /** {@code count} pedidos del propósito creados hace un momento en la institución de la prueba. */
    private void seed(String purpose, int count) {
        superuser("""
                INSERT INTO payment_intent (id, tenant_id, purpose, purpose_ref, amount_cents, base0_cents, base12_cents, description, payer_id_hash, status, expires_at)
                SELECT gen_random_uuid(), '%s', '%s', 'REF', 1000, 1000, 0, 'Semilla', 'hash-semilla', 'PENDING', now() + interval '2 hours'
                  FROM generate_series(1, %d)""".formatted(t.tenantId(), purpose, count));
    }

    private String loginPlainUser() {
        api.createUser(admin, "plain");
        return api.login("plain", USER_PASSWORD);
    }

    @Test
    void tenantCreateRequiresSession() {
        MvcTestResult r = mvc.post().uri(TENANT_URI).header("Host", t.host()).contentType(MediaType.APPLICATION_JSON).content(body("PLAN", "BASIC:MONTHLY")).exchange();

        assertThat(status(r)).isEqualTo(401);
        assertThat(handler.quotes()).isEmpty();
    }

    @Test
    void tenantAdminCreatesAnIntentForAPlan() {
        MvcTestResult r = api.post(admin, TENANT_URI, body("PLAN", "BASIC:MONTHLY"));

        assertThat(status(r)).isEqualTo(200);
        String id = TenantApi.json(r, "$.intentId");
        assertThat((String) TenantApi.json(r, "$.data.PayboxBase0")).isEqualTo("25.00");
        assertThat((String) TenantApi.json(r, "$.data.PayboxDescription")).isEqualTo("Compra de prueba test1");
        assertThat((String) TenantApi.json(r, "$.scripts.paybox")).isEqualTo("https://sandbox-paybox.pagoplux.com/paybox/index_angular.js");
        assertThat((String) TenantApi.json(r, "$.environment")).isEqualTo("sandbox");
        var i = intents.byId(UUID.fromString(id)).orElseThrow();
        assertThat(i.tenantId()).isEqualTo(t.tenantId());
        assertThat(i.payerUserId()).isEqualTo(t.adminUserId());
        assertThat(i.status()).isEqualTo("PENDING");
    }

    @Test
    void planRequiresBillingManage() {
        String plain = loginPlainUser();

        assertThat(status(api.post(plain, TENANT_URI, body("PLAN", "BASIC:MONTHLY")))).isEqualTo(403);
        assertThat(status(api.post(plain, TENANT_URI, body("PACK", "AI_100")))).isEqualTo(403);
        assertThat(handler.quotes()).isEmpty();
        // la membresía solo pide un usuario con sesión
        MvcTestResult r = api.post(plain, TENANT_URI, body("MEMBERSHIP", UUID.randomUUID().toString()));
        assertThat(status(r)).isEqualTo(200);
        assertThat(handler.quotes()).hasSize(1);
        assertThat(handler.quotes().get(0).userId()).isNotNull().isNotEqualTo(t.adminUserId());
    }

    @Test
    void unknownPurposeIsRejectedWithoutQuoting() {
        assertThat(status(api.post(admin, TENANT_URI, body("OTRO", "x")))).isEqualTo(422);
        assertThat(handler.quotes()).isEmpty();
    }

    @Test
    void invalidIdentificationIs422() {
        MvcTestResult r = api.post(admin, TENANT_URI, body("PLAN", "BASIC:MONTHLY", "1710034066"));

        assertThat(status(r)).isEqualTo(422);
        assertThat((String) TenantApi.json(r, "$.code")).isEqualTo("VALIDATION");
        assertThat((String) TenantApi.json(r, "$.field")).isEqualTo("payer.identification");
    }

    @Test
    void aPayerFieldEmptiedBySanitizingIs422WithTheFieldName() throws Exception {
        // la página marca el campo (M4): el 422 nombra el campo del pagador, nunca su valor
        String nameOnlySymbols = body("PLAN", "BASIC:MONTHLY").replace("Maria Zambrano", "&=");
        MvcTestResult r = api.post(admin, TENANT_URI, nameOnlySymbols);

        assertThat(status(r)).isEqualTo(422);
        assertThat((String) TenantApi.json(r, "$.code")).isEqualTo("VALIDATION");
        assertThat((String) TenantApi.json(r, "$.field")).isEqualTo("payer.name");
        assertThat(r.getResponse().getContentAsString()).doesNotContain("&=");
        assertThat((String) TenantApi.json(api.post(admin, TENANT_URI, body("PLAN", "BASIC:MONTHLY").replace("0991234567", "&&")), "$.field")).isEqualTo("payer.phone");
        assertThat(handler.quotes()).isEmpty();
    }

    @Test
    void incompleteBodyIs422() {
        assertThat(status(api.post(admin, TENANT_URI, "{\"purpose\":\"PLAN\",\"ref\":\"BASIC:MONTHLY\"}"))).isEqualTo(422);
        assertThat(status(api.post(admin, TENANT_URI, "{\"purpose\":\"PLAN\",\"ref\":\"BASIC:MONTHLY\",\"payer\":{\"identification\":\"1710034065\"}}"))).isEqualTo(422);
    }

    @Test
    void notConfiguredAnswers503() {
        PagoPluxTestSettings.clear(settings, rootId);

        MvcTestResult r = api.post(admin, TENANT_URI, body("PLAN", "BASIC:MONTHLY"));

        assertThat(status(r)).isEqualTo(503);
        assertThat((String) TenantApi.json(r, "$.code")).isEqualTo("PAGOPLUX_NOT_CONFIGURED");
    }

    @Test
    void tooManyIntentsInAnHourAnswer429WithRetryAfter() {
        // tope por institución y hora (10 de PLAN/PACK, 200 de MEMBERSHIP): ya hay 10 de PLAN y 200 de MEMBERSHIP en la última hora
        seed("PLAN", 10);
        seed("MEMBERSHIP", 200);

        MvcTestResult planned = api.post(admin, TENANT_URI, body("PLAN", "BASIC:MONTHLY"));
        MvcTestResult joined = publicPost(t.host(), body("MEMBERSHIP", UUID.randomUUID().toString()));

        for (MvcTestResult r : new MvcTestResult[] {planned, joined}) {
            assertThat(status(r)).isEqualTo(429);
            assertThat((String) TenantApi.json(r, "$.code")).isEqualTo("RATE_LIMITED");
            assertThat(r.getResponse().getHeader("Retry-After")).isNotNull();
        }
        assertThat(handler.quotes()).isEmpty();
    }

    @Test
    void aPaymentInProgressIs409WithTheExistingIntentIdAsAProperty() {
        String sub = UUID.randomUUID().toString();
        UUID existing = UUID.randomUUID();
        superuser("""
                INSERT INTO payment_intent (id, tenant_id, purpose, purpose_ref, amount_cents, base0_cents, base12_cents, description, payer_id_hash, status,
                                            transaction_id, expires_at, claimed_at)
                VALUES ('%s', '%s', 'MEMBERSHIP', '%s', 1000, 1000, 0, 'Semilla', 'hash-semilla', 'CLAIMED', 'tx-%s', now() + interval '2 hours', now())"""
                .formatted(existing, t.tenantId(), sub, existing));

        for (MvcTestResult r : new MvcTestResult[] {publicPost(t.host(), body("MEMBERSHIP", sub)), api.post(admin, TENANT_URI, body("MEMBERSHIP", sub))}) {
            assertThat(status(r)).isEqualTo(409);
            assertThat((String) TenantApi.json(r, "$.code")).isEqualTo("PAYMENT_IN_PROGRESS");
            assertThat((String) TenantApi.json(r, "$.intentId")).isEqualTo(existing.toString());
        }
        assertThat(handler.quotes()).isEmpty();
    }

    @Test
    void publicOnlyAllowsMembership() {
        // sin sesión: los propósitos de la institución no se pueden pedir en público
        assertThat(status(publicPost(t.host(), body("PLAN", "BASIC:MONTHLY")))).isEqualTo(403);
        assertThat(status(publicPost(t.host(), body("PACK", "AI_100")))).isEqualTo(403);
        assertThat(handler.quotes()).isEmpty();

        MvcTestResult r = publicPost(t.host(), body("MEMBERSHIP", UUID.randomUUID().toString()));

        assertThat(status(r)).isEqualTo(200);
        var i = intents.byId(UUID.fromString(TenantApi.json(r, "$.intentId"))).orElseThrow();
        assertThat(i.tenantId()).isEqualTo(t.tenantId());
        assertThat(i.purpose()).isEqualTo("MEMBERSHIP");
        // el alta pública no tiene usuario: el consumidor cotiza sin él y el pedido tampoco lo guarda
        assertThat(i.payerUserId()).isNull();
        assertThat(handler.quotes().get(0).userId()).isNull();
        assertThat(handler.quotes().get(0).tenantId()).isEqualTo(t.tenantId());
    }

    private MvcTestResult claim(String host, String json) {
        // /api/public/** lo permite SecurityConfig, igual que a la membresía pública: ni un token vencido lo rechaza con 401/403
        return mvc.post().uri(CLAIM_URI).header("Host", host).header("Authorization", "Bearer token-vencido-o-basura")
                .contentType(MediaType.APPLICATION_JSON).content(json).exchange();
    }

    private static String claimBody(UUID intentId, String transactionId) {
        return "{\"intentId\":\"%s\",\"transactionId\":\"%s\"}".formatted(intentId, transactionId);
    }

    private UUID publicIntent() {
        return UUID.fromString(TenantApi.json(publicPost(t.host(), body("MEMBERSHIP", UUID.randomUUID().toString())), "$.intentId"));
    }

    @Test
    void theClaimRouteIsReachableWithoutASession() {
        UUID id = publicIntent();
        String tx = "claim-" + UUID.randomUUID();

        MvcTestResult r = claim(t.host(), claimBody(id, tx));

        assertThat(status(r)).isEqualTo(200);
        assertThat((String) TenantApi.json(r, "$.id")).isEqualTo(id.toString());
        assertThat((String) TenantApi.json(r, "$.status")).isEqualTo("CLAIMED");
        assertThat((String) TenantApi.json(r, "$.purpose")).isEqualTo("MEMBERSHIP");
        assertThat(intents.byId(id).orElseThrow().transactionId()).isEqualTo(tx);
        // el navegador nunca concede acceso: sin aviso no hay liquidación
        assertThat(handler.fulfilled()).isEmpty();
        // repetirlo es inocuo
        assertThat(status(claim(t.host(), claimBody(id, tx)))).isEqualTo(200);
    }

    @Test
    void claimValidatesItsBody() {
        UUID id = publicIntent();

        assertThat(status(claim(t.host(), "{}"))).isEqualTo(422);
        assertThat(status(claim(t.host(), "{\"intentId\":\"" + id + "\"}"))).isEqualTo(422);
        assertThat(status(claim(t.host(), claimBody(id, "  ")))).isEqualTo(422);
        assertThat(status(claim(t.host(), claimBody(id, "x".repeat(200))))).isEqualTo(422);
        assertThat(status(claim(t.host(), "{\"transactionId\":\"tx-1\"}"))).isEqualTo(422);
        assertThat(intents.byId(id).orElseThrow().status()).isEqualTo("PENDING");
    }

    @Test
    void claimOnlyInTheIntentsOwnTenant() {
        UUID id = publicIntent();
        var other = provision("otro");
        String tx = "claim-" + UUID.randomUUID();

        // otra institución, un pedido inexistente o un host de plataforma: el mismo 404
        assertThat(status(claim(other.host(), claimBody(id, tx)))).isEqualTo(404);
        assertThat(status(claim(t.host(), claimBody(UUID.randomUUID(), tx)))).isEqualTo(404);
        assertThat(status(claim(PLATFORM_HOST, claimBody(id, tx)))).isEqualTo(404);
        assertThat(intents.byId(id).orElseThrow().transactionId()).isNull();
    }

    @Test
    void claimingAnotherIntentsTransactionIs409AndLeavesItInReview() {
        UUID first = publicIntent();
        UUID second = publicIntent();
        String tx = "claim-" + UUID.randomUUID();
        assertThat(status(claim(t.host(), claimBody(first, tx)))).isEqualTo(200);

        MvcTestResult r = claim(t.host(), claimBody(second, tx));

        assertThat(status(r)).isEqualTo(409);
        assertThat(intents.byId(second).orElseThrow().status()).isEqualTo("REVIEW");
        assertThat(intents.byId(first).orElseThrow().status()).isEqualTo("CLAIMED");
        // la vista pública no lleva la nota interna de la revisión
        MvcTestResult view = publicGet(t.host(), second);
        assertThat((String) TenantApi.json(view, "$.status")).isEqualTo("REVIEW");
        assertThat(TenantApi.body(view)).doesNotContain("note");
    }

    @Test
    void publicCreateOnAPlatformHostIsNotFound() {
        assertThat(status(publicPost(PLATFORM_HOST, body("MEMBERSHIP", UUID.randomUUID().toString())))).isEqualTo(404);
        assertThat(handler.quotes()).isEmpty();
    }

    @Test
    void statusIsReadableByIntentIdOnlyInOwnTenant() {
        UUID id = UUID.fromString(TenantApi.json(publicPost(t.host(), body("MEMBERSHIP", UUID.randomUUID().toString())), "$.intentId"));
        var other = provision("otro");

        MvcTestResult own = publicGet(t.host(), id);

        assertThat(status(own)).isEqualTo(200);
        assertThat((String) TenantApi.json(own, "$.id")).isEqualTo(id.toString());
        assertThat((String) TenantApi.json(own, "$.status")).isEqualTo("PENDING");
        assertThat((String) TenantApi.json(own, "$.purpose")).isEqualTo("MEMBERSHIP");
        // el id de otra institución no se distingue de uno que no existe
        assertThat(status(publicGet(other.host(), id))).isEqualTo(404);
        assertThat(status(publicGet(t.host(), UUID.randomUUID()))).isEqualTo(404);
        assertThat(status(publicGet(PLATFORM_HOST, id))).isEqualTo(404);
    }

    @Test
    void publicStatusNeverExposesTheInternalNote() {
        UUID id = UUID.fromString(TenantApi.json(publicPost(t.host(), body("MEMBERSHIP", UUID.randomUUID().toString())), "$.intentId"));
        intents.markReview(id, "motivo interno: la identificación no coincide");

        MvcTestResult r = publicGet(t.host(), id);

        assertThat(status(r)).isEqualTo(200);
        assertThat((String) TenantApi.json(r, "$.status")).isEqualTo("REVIEW");
        assertThat(TenantApi.body(r)).doesNotContain("motivo interno").doesNotContain("note");
    }
}
