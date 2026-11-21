package cloud.aulasvirtuales.lms.membership.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.billing.SubscriptionStatus;
import cloud.aulasvirtuales.lms.identity.UserAccount;
import cloud.aulasvirtuales.lms.membership.MemberSource;
import cloud.aulasvirtuales.lms.membership.internal.MemberSubscriptionStore.MemberSub;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.FakePayPal;
import cloud.aulasvirtuales.lms.support.PagoPluxTestSettings;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/**
 * Alta, renovación y resúmenes de membresía con PagoPlux (spec 2026-11-18 §4.6 MEMBERSHIP y §7, Task 10c): el alta pública y la de una
 * persona con sesión crean la fila PENDING {@code PAGOPLUX} sin llamar a PayPal y devuelven el enlace relativo a {@code /pagar}; «Renovar»
 * devuelve la ACTIVE prepago o crea una PENDING; el retorno no lee PayPal; una prepago vencida sin barrer no se presenta como vigente; la
 * PENDING de PagoPlux solo se retoma 23 h y nunca se cierra antes del repaso (48 h). PayPal no cambia: sus pruebas siguen intactas.
 */
class MembershipPagoPluxJoinTest extends MembershipTestSupport {

    private static final int PRICE = 1500;

    @BeforeEach
    void enablePagoPlux() { PagoPluxTestSettings.configure(settings, rootId); }

    @AfterEach
    void disablePagoPlux() { PagoPluxTestSettings.clear(settings, rootId); }

    // ------------------------------------------------------------------ utilidades

    private void paidOffer() {
        community();
        offers.upsert(t.tenantId(), true, PRICE, "Club PagoPlux", null);
    }

    private void freeOffer() {
        community();
        offers.upsert(t.tenantId(), true, 0, "Club abierto", null);
    }

    private MvcTestResult publicPost(String uri, String json) {
        return mvc.post().uri(uri).header("Host", t.host()).contentType(MediaType.APPLICATION_JSON).content(json).exchange();
    }

    private MvcTestResult join(String email, String password, String provider) {
        String p = provider == null ? "" : ",\"provider\":\"" + provider + "\"";
        return publicPost("/api/public/membership/join",
                "{\"displayName\":\"Socia\",\"email\":\"%s\",\"password\":\"%s\",\"locale\":\"es\"%s}".formatted(email, password, p));
    }

    private MvcTestResult afterReturn(String subscriptionId) {
        return publicPost("/api/public/membership/return", "{\"subscriptionId\":\"" + subscriptionId + "\"}");
    }

    private static String payUrl(String subscriptionId, String back) {
        return "/pagar?purpose=MEMBERSHIP&ref=" + subscriptionId + "&return=" + URLEncoder.encode(back, StandardCharsets.UTF_8);
    }

    /** Peticiones que ha recibido FakePayPal desde que empezó la prueba. */
    private static long paypalRequests() {
        FakePayPal paypal = FakePayPal.get();
        return Stream.of("GET", "POST", "PATCH", "PUT", "DELETE").mapToLong(method -> paypal.count(method, "")).sum();
    }

    private Optional<UserAccount> account(String email) { return TenantContext.runAs(t.tenantId(), () -> userAccounts.findByLogin(email)); }

    private MemberSub sub(String id) { return memberSubs.byId(UUID.fromString(id)).orElseThrow(); }

    private long subsOfTenant() { return superuserCount("SELECT count(*) FROM member_subscription WHERE tenant_id = '" + t.tenantId() + "'"); }

    private UUID pay(UUID subId) { return lifecycle.activatePrepaid(t.tenantId(), subId, "TX-J-" + UUID.randomUUID(), PRICE, Instant.now()); }

    private String signedIn(String username) {
        api.createUser(admin, username);
        return api.login(username, "ClaveUser123");
    }

    // ------------------------------------------------------------------ alta pública

    @Test
    void publicJoinWithPagoPluxCreatesPendingAccountAndSubscription() {
        paidOffer();
        MvcTestResult r = join("ppj1@x.test", "ClaveSocia123", "PAGOPLUX");
        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        String id = TenantApi.json(r, "$.subscriptionId");
        assertThat(TenantApi.<String>json(r, "$.payUrl"))
                .isEqualTo(payUrl(id, "/unirse/retorno?sub=" + id))
                .isEqualTo("/pagar?purpose=MEMBERSHIP&ref=" + id + "&return=%2Funirse%2Fretorno%3Fsub%3D" + id);
        assertThat(TenantApi.<Object>json(r, "$.approvalUrl")).isNull();
        assertThat(TenantApi.<Boolean>json(r, "$.confirmationSent")).isFalse();

        MemberSub s = sub(id);
        assertThat(s.status()).isEqualTo(SubscriptionStatus.PENDING);
        assertThat(s.source()).isEqualTo(MemberSource.PAGOPLUX);
        assertThat(s.priceCents()).isEqualTo(PRICE);
        assertThat(s.paypalSubscriptionId()).isNull();
        assertThat(s.paypalPlanId()).isNull();
        assertThat(account("ppj1@x.test")).map(UserAccount::status).contains(UserAccount.UserStatusView.PENDING);
        assertThat(s.userId()).isEqualTo(account("ppj1@x.test").orElseThrow().id());
        // la creó el alta (su cierre puede borrarla) y guarda la huella de IP del tope por hora
        assertThat(superuserCount("SELECT count(*) FROM member_subscription WHERE id = '" + id + "' AND created_account AND client_ip_hash IS NOT NULL")).isEqualTo(1);
        assertThat(paypalRequests()).isZero();   // ni plan ni suscripción en PayPal
        assertThat(mails.sent()).isEmpty();      // sin correo de confirmación: la activa el pago
    }

    @Test
    void joinRejectedWhenPagoPluxDisabled() {
        paidOffer();
        PagoPluxTestSettings.clear(settings, rootId);
        MvcTestResult r = join("ppj2@x.test", "ClaveSocia123", "PAGOPLUX");
        assertThat(r.getResponse().getStatus()).isEqualTo(503);
        assertThat(TenantApi.<String>json(r, "$.code")).isEqualTo("PAGOPLUX_NOT_CONFIGURED");
        assertThat(account("ppj2@x.test")).isEmpty();
        assertThat(subsOfTenant()).isZero();
        assertThat(paypalRequests()).isZero();
    }

    @Test
    void unknownProviderIs422() {
        paidOffer();
        assertThat(join("ppj3@x.test", "ClaveSocia123", "STRIPE").getResponse().getStatus()).isEqualTo(422);
        assertThat(join("ppj3@x.test", "ClaveSocia123", "pagoplux").getResponse().getStatus()).isEqualTo(422);
        String token = signedIn("ppj3user");
        assertThat(api.post(token, "/api/tenant/membership/join", "{\"provider\":\"STRIPE\"}").getResponse().getStatus()).isEqualTo(422);
        assertThat(account("ppj3@x.test")).isEmpty();
        assertThat(subsOfTenant()).isZero();
        assertThat(paypalRequests()).isZero();
    }

    @Test
    void aFreeOfferIgnoresTheProvider() {
        freeOffer();
        PagoPluxTestSettings.clear(settings, rootId);   // ni siquiera hace falta PagoPlux
        MvcTestResult r = join("ppj4@x.test", "ClaveSocia123", "PAGOPLUX");
        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        assertThat(TenantApi.<Boolean>json(r, "$.confirmationSent")).isTrue();
        assertThat(TenantApi.<Object>json(r, "$.payUrl")).isNull();
        assertThat(sub(TenantApi.json(r, "$.subscriptionId")).source()).isEqualTo(MemberSource.FREE);
    }

    @Test
    void paypalJoinUnchanged() {
        paidOffer();
        MvcTestResult implicit = join("ppj5@x.test", "ClaveSocia123", null);
        MvcTestResult explicit = join("ppj6@x.test", "ClaveSocia123", "PAYPAL");
        for (MvcTestResult r : new MvcTestResult[] {implicit, explicit}) {
            assertThat(r.getResponse().getStatus()).isEqualTo(200);
            assertThat(TenantApi.<String>json(r, "$.approvalUrl")).startsWith(FakePayPal.get().baseUrl() + "/approve/");
            assertThat(TenantApi.<Object>json(r, "$.payUrl")).isNull();
            MemberSub s = sub(TenantApi.json(r, "$.subscriptionId"));
            assertThat(s.source()).isEqualTo(MemberSource.PAYPAL);
            assertThat(s.paypalSubscriptionId()).isNotNull();
        }
    }

    // ------------------------------------------------------------------ retomar la PENDING de PagoPlux (Ruling 3)

    @Test
    void resumeWindowForPagoPluxPendingRows() {
        paidOffer();
        String id = TenantApi.json(join("ppj7@x.test", "ClaveSocia123", "PAGOPLUX"), "$.subscriptionId");
        UUID user = account("ppj7@x.test").orElseThrow().id();

        superuser("UPDATE member_subscription SET created_at = now() - interval '22 hours' WHERE id = '" + id + "'");
        MvcTestResult resumed = join("ppj7@x.test", "ClaveSocia123", "PAGOPLUX");
        assertThat(resumed.getResponse().getStatus()).isEqualTo(200);
        assertThat(TenantApi.<String>json(resumed, "$.subscriptionId")).isEqualTo(id);
        assertThat(TenantApi.<String>json(resumed, "$.payUrl")).isEqualTo(payUrl(id, "/unirse/retorno?sub=" + id));
        assertThat(join("ppj7@x.test", "OtraClave1234", "PAGOPLUX").getResponse().getStatus()).isEqualTo(409);   // otra contraseña

        // pasada la ventana de 23 h: ni se retoma ni se cierra (lo cierra el repaso a las 48 h); la cuenta sigue
        superuser("UPDATE member_subscription SET created_at = now() - interval '30 hours' WHERE id = '" + id + "'");
        MvcTestResult late = join("ppj7@x.test", "ClaveSocia123", "PAGOPLUX");
        assertThat(late.getResponse().getStatus()).isEqualTo(409);
        assertThat(TenantApi.<String>json(late, "$.code")).isEqualTo("MEMBERSHIP_EXISTS");
        // tampoco por la vía de PayPal: el alta de PayPal no la retira antes del repaso
        MvcTestResult latePayPal = join("ppj7@x.test", "ClaveSocia123", null);
        assertThat(latePayPal.getResponse().getStatus()).isEqualTo(409);
        assertThat(TenantApi.<String>json(latePayPal, "$.code")).isEqualTo("MEMBERSHIP_EXISTS");
        assertThat(sub(id).status()).isEqualTo(SubscriptionStatus.PENDING);
        assertThat(account("ppj7@x.test")).map(UserAccount::id).contains(user);
        assertThat(subsOfTenant()).isEqualTo(1);
        assertThat(paypalRequests()).isZero();
        // y un pago que llegue ahora aún la activa
        pay(UUID.fromString(id));
        assertThat(sub(id).status()).isEqualTo(SubscriptionStatus.ACTIVE);
    }

    private void ageRow(String id, String interval) {
        superuser("UPDATE member_subscription SET created_at = now() - interval '" + interval + "' WHERE id = '" + id + "'");
    }

    /** Ruling 14: una PENDING de PayPal de menos de 15 min no se cambia por PagoPlux (la pestaña de aprobación puede seguir abierta). */
    @Test
    void switchFromAYoungPayPalPendingRowIsRefused() {
        assertThat(MembershipJoinService.PAYPAL_SWITCH_MIN_AGE).isEqualTo(java.time.Duration.ofMinutes(15));
        paidOffer();
        String paypalId = TenantApi.json(join("ppj8a@x.test", "ClaveSocia123", null), "$.subscriptionId");
        ageRow(paypalId, "14 minutes");
        MvcTestResult r = join("ppj8a@x.test", "ClaveSocia123", "PAGOPLUX");
        assertThat(r.getResponse().getStatus()).isEqualTo(409);
        assertThat(TenantApi.<String>json(r, "$.code")).isEqualTo("MEMBERSHIP_EXISTS");
        assertThat(sub(paypalId).status()).isEqualTo(SubscriptionStatus.PENDING);
        assertThat(account("ppj8a@x.test")).isPresent();
        assertThat(subsOfTenant()).isEqualTo(1);
        // con sesión: el conflicto de esa vía
        String token = signedIn("ppj8auser");
        String signedPayPal = TenantApi.json(api.post(token, "/api/tenant/membership/join", "{\"provider\":\"PAYPAL\"}"), "$.subscriptionId");
        MvcTestResult signed = api.post(token, "/api/tenant/membership/join", "{\"provider\":\"PAGOPLUX\"}");
        assertThat(signed.getResponse().getStatus()).isEqualTo(409);
        assertThat(TenantApi.<String>json(signed, "$.code")).isEqualTo("BILLING_STATE");
        assertThat(sub(signedPayPal).status()).isEqualTo(SubscriptionStatus.PENDING);
    }

    /** Pasados 15 min, quien empezó con PayPal y vuelve eligiendo PagoPlux retira la PENDING de PayPal (vía del repaso) y empieza de nuevo. */
    @Test
    void switchFromAnOlderPayPalPendingRowStillWorks() {
        paidOffer();
        String paypalId = TenantApi.json(join("ppj8@x.test", "ClaveSocia123", null), "$.subscriptionId");
        ageRow(paypalId, "16 minutes");
        MvcTestResult r = join("ppj8@x.test", "ClaveSocia123", "PAGOPLUX");
        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        String id = TenantApi.json(r, "$.subscriptionId");
        assertThat(id).isNotEqualTo(paypalId);
        assertThat(sub(paypalId).status()).isEqualTo(SubscriptionStatus.CANCELLED);
        assertThat(sub(id).source()).isEqualTo(MemberSource.PAGOPLUX);
        assertThat(sub(id).userId()).isEqualTo(account("ppj8@x.test").orElseThrow().id());
        // la de PayPal seguía sin aprobar: se cerró sin baja allí
        assertThat(FakePayPal.get().count("POST", "/v1/billing/subscriptions/" + sub(paypalId).paypalSubscriptionId() + "/cancel")).isZero();
        // con sesión, igual: la PENDING de PayPal se retira y queda la de PagoPlux
        String token = signedIn("ppj8user");
        String signedPayPal = TenantApi.json(api.post(token, "/api/tenant/membership/join", "{\"provider\":\"PAYPAL\"}"), "$.subscriptionId");
        ageRow(signedPayPal, "16 minutes");
        MvcTestResult signed = api.post(token, "/api/tenant/membership/join", "{\"provider\":\"PAGOPLUX\"}");
        assertThat(signed.getResponse().getStatus()).isEqualTo(200);
        assertThat(sub(signedPayPal).status()).isEqualTo(SubscriptionStatus.CANCELLED);
        assertThat(sub(TenantApi.json(signed, "$.subscriptionId")).source()).isEqualTo(MemberSource.PAGOPLUX);
        assertThat(account("ppj8user")).isPresent();   // la cuenta ya existía: nunca se borra
    }

    // ------------------------------------------------------------------ medio por omisión (Ruling 13)

    private void payPalNotConfigured() { settings.clear(rootId, SettingKeys.PAYPAL_CLIENT_SECRET); }

    @Test
    void absentProviderDefaultsToPagoPluxOnAPagoPluxOnlyPlatform() {
        paidOffer();
        payPalNotConfigured();
        MvcTestResult r = join("ppj16@x.test", "ClaveSocia123", null);
        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        String id = TenantApi.json(r, "$.subscriptionId");
        assertThat(TenantApi.<String>json(r, "$.payUrl")).isEqualTo(payUrl(id, "/unirse/retorno?sub=" + id));
        assertThat(sub(id).source()).isEqualTo(MemberSource.PAGOPLUX);
        String token = signedIn("ppj16user");
        for (String body : new String[] {"{}", ""}) {
            MvcTestResult signed = body.isEmpty() ? mvc.post().uri("/api/tenant/membership/join").header("Host", t.host())
                    .header("Authorization", "Bearer " + token).exchange() : api.post(token, "/api/tenant/membership/join", body);
            assertThat(signed.getResponse().getStatus()).isEqualTo(200);
            String signedId = TenantApi.json(signed, "$.subscriptionId");
            assertThat(TenantApi.<String>json(signed, "$.payUrl")).isEqualTo(payUrl(signedId, "/profile/membership"));
            assertThat(sub(signedId).source()).isEqualTo(MemberSource.PAGOPLUX);
        }
        assertThat(paypalRequests()).isZero();
    }

    @Test
    void absentProviderStillDefaultsToPayPalWhenPayPalIsConfigured() {
        paidOffer();   // PayPal y PagoPlux configurados
        MvcTestResult r = join("ppj17@x.test", "ClaveSocia123", null);
        assertThat(TenantApi.<String>json(r, "$.approvalUrl")).startsWith(FakePayPal.get().baseUrl() + "/approve/");
        assertThat(sub(TenantApi.json(r, "$.subscriptionId")).source()).isEqualTo(MemberSource.PAYPAL);
        String token = signedIn("ppj17user");
        MvcTestResult signed = api.post(token, "/api/tenant/membership/join", "{}");
        assertThat(TenantApi.<String>json(signed, "$.approvalUrl")).startsWith(FakePayPal.get().baseUrl() + "/approve/");
        assertThat(TenantApi.<Object>json(signed, "$.payUrl")).isNull();
    }

    @Test
    void explicitProviderIsHonored() {
        paidOffer();
        // con los dos configurados, PAGOPLUX explícito es PagoPlux
        MvcTestResult pp = join("ppj18@x.test", "ClaveSocia123", "PAGOPLUX");
        assertThat(sub(TenantApi.json(pp, "$.subscriptionId")).source()).isEqualTo(MemberSource.PAGOPLUX);
        // sin PayPal, PAYPAL explícito no cae en PagoPlux: el error de PayPal de siempre y sin cuenta
        payPalNotConfigured();
        MvcTestResult paypal = join("ppj19@x.test", "ClaveSocia123", "PAYPAL");
        assertThat(paypal.getResponse().getStatus()).isEqualTo(503);
        assertThat(TenantApi.<String>json(paypal, "$.code")).isEqualTo("PAYPAL_NOT_CONFIGURED");
        assertThat(account("ppj19@x.test")).isEmpty();
        String token = signedIn("ppj19user");
        MvcTestResult signed = api.post(token, "/api/tenant/membership/join", "{\"provider\":\"PAYPAL\"}");
        assertThat(signed.getResponse().getStatus()).isEqualTo(503);
        assertThat(TenantApi.<String>json(signed, "$.code")).isEqualTo("PAYPAL_NOT_CONFIGURED");
    }

    // ------------------------------------------------------------------ alta con sesión

    @Test
    void signedInJoinCreatesPendingRow() {
        paidOffer();
        String token = signedIn("ppj9user");
        MvcTestResult r = api.post(token, "/api/tenant/membership/join", "{\"provider\":\"PAGOPLUX\"}");
        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        String id = TenantApi.json(r, "$.subscriptionId");
        assertThat(TenantApi.<String>json(r, "$.payUrl")).isEqualTo(payUrl(id, "/profile/membership"));
        assertThat(TenantApi.<Object>json(r, "$.approvalUrl")).isNull();
        MemberSub s = sub(id);
        assertThat(s.status()).isEqualTo(SubscriptionStatus.PENDING);
        assertThat(s.source()).isEqualTo(MemberSource.PAGOPLUX);
        assertThat(superuserCount("SELECT count(*) FROM member_subscription WHERE id = '" + id + "' AND NOT created_account")).isEqualTo(1);
        // otra vez: la misma PENDING (sin duplicar)
        MvcTestResult again = api.post(token, "/api/tenant/membership/join", "{\"provider\":\"PAGOPLUX\"}");
        assertThat(TenantApi.<String>json(again, "$.subscriptionId")).isEqualTo(id);
        assertThat(subsOfTenant()).isEqualTo(1);
        assertThat(paypalRequests()).isZero();
        // sin PagoPlux activo: 503
        PagoPluxTestSettings.clear(settings, rootId);
        String other = signedIn("ppj9other");
        MvcTestResult disabled = api.post(other, "/api/tenant/membership/join", "{\"provider\":\"PAGOPLUX\"}");
        assertThat(disabled.getResponse().getStatus()).isEqualTo(503);
        assertThat(TenantApi.<String>json(disabled, "$.code")).isEqualTo("PAGOPLUX_NOT_CONFIGURED");
    }

    // ------------------------------------------------------------------ renovar

    @Test
    void renewReturnsActiveRowOrCreatesPending() {
        paidOffer();
        String token = signedIn("ppj10user");
        UUID userId = account("ppj10user").orElseThrow().id();
        // sin nada abierto: crea una PENDING de PagoPlux
        MvcTestResult first = api.post(token, "/api/tenant/membership/me/renew", "{}");
        assertThat(first.getResponse().getStatus()).isEqualTo(200);
        String pendingId = TenantApi.json(first, "$.subscriptionId");
        assertThat(TenantApi.<String>json(first, "$.payUrl")).isEqualTo(payUrl(pendingId, "/profile/membership"));
        assertThat(sub(pendingId).status()).isEqualTo(SubscriptionStatus.PENDING);
        assertThat(sub(pendingId).source()).isEqualTo(MemberSource.PAGOPLUX);
        assertThat(sub(pendingId).userId()).isEqualTo(userId);
        // repetir no duplica
        assertThat(TenantApi.<String>json(api.post(token, "/api/tenant/membership/me/renew", "{}"), "$.subscriptionId")).isEqualTo(pendingId);

        // pagada: renovar devuelve la misma fila ACTIVE (el pago la alarga)
        pay(UUID.fromString(pendingId));
        assertThat(sub(pendingId).status()).isEqualTo(SubscriptionStatus.ACTIVE);
        Instant end = sub(pendingId).currentPeriodEnd();
        MvcTestResult active = api.post(token, "/api/tenant/membership/me/renew", "{}");
        assertThat(TenantApi.<String>json(active, "$.subscriptionId")).isEqualTo(pendingId);
        pay(UUID.fromString(pendingId));
        assertThat(sub(pendingId).currentPeriodEnd()).isAfter(end);

        // vencida: renovar crea una PENDING nueva (la vencida salió del índice único)
        superuser("UPDATE member_subscription SET current_period_end = now() - interval '1 minute' WHERE id = '" + pendingId + "'");
        lifecycle.sweep();
        assertThat(sub(pendingId).status()).isEqualTo(SubscriptionStatus.EXPIRED);
        String renewed = TenantApi.json(api.post(token, "/api/tenant/membership/me/renew", "{}"), "$.subscriptionId");
        assertThat(renewed).isNotEqualTo(pendingId);
        assertThat(sub(renewed).status()).isEqualTo(SubscriptionStatus.PENDING);
        assertThat(sub(renewed).source()).isEqualTo(MemberSource.PAGOPLUX);
        assertThat(paypalRequests()).isZero();
    }

    @Test
    void renewRejectedWhenAnotherSourceHoldsAnOpenRow() {
        paidOffer();
        String token = signedIn("ppj11user");
        UUID userId = account("ppj11user").orElseThrow().id();
        memberRow(userId, SubscriptionStatus.ACTIVE, MemberSource.PAYPAL, PRICE);
        MvcTestResult r = api.post(token, "/api/tenant/membership/me/renew", "{}");
        assertThat(r.getResponse().getStatus()).isEqualTo(409);
        assertThat(TenantApi.<String>json(r, "$.code")).isEqualTo("MEMBERSHIP_EXISTS");
        assertThat(memberSubs.openAllOf(t.tenantId(), userId)).hasSize(1);
    }

    @Test
    void renewNeedsPagoPluxAndAnOpenPaidSale() {
        paidOffer();
        String token = signedIn("ppj12user");
        PagoPluxTestSettings.clear(settings, rootId);
        MvcTestResult disabled = api.post(token, "/api/tenant/membership/me/renew", "{}");
        assertThat(disabled.getResponse().getStatus()).isEqualTo(503);
        assertThat(TenantApi.<String>json(disabled, "$.code")).isEqualTo("PAGOPLUX_NOT_CONFIGURED");
        PagoPluxTestSettings.configure(settings, rootId);
        offers.upsert(t.tenantId(), false, PRICE, "Club PagoPlux", null);
        MvcTestResult closed = api.post(token, "/api/tenant/membership/me/renew", "{}");
        assertThat(closed.getResponse().getStatus()).isEqualTo(409);
        assertThat(TenantApi.<String>json(closed, "$.code")).isEqualTo("MEMBERSHIP_CLOSED");
        freeOffer();
        assertThat(TenantApi.<String>json(api.post(token, "/api/tenant/membership/me/renew", "{}"), "$.code")).isEqualTo("MEMBERSHIP_CLOSED");
        assertThat(subsOfTenant()).isZero();
    }

    // ------------------------------------------------------------------ retorno, «Mi membresía» y repaso

    @Test
    void afterReturnOnPagoPluxRowDoesNotCallPayPal() {
        paidOffer();
        String id = TenantApi.json(join("ppj13@x.test", "ClaveSocia123", "PAGOPLUX"), "$.subscriptionId");
        MvcTestResult pending = afterReturn(id);
        assertThat(TenantApi.<String>json(pending, "$.status")).isEqualTo("PENDING");
        assertThat(TenantApi.<Boolean>json(pending, "$.accountReady")).isFalse();
        pay(UUID.fromString(id));   // el webhook la activa por su cuenta
        MvcTestResult active = afterReturn(id);
        assertThat(TenantApi.<String>json(active, "$.status")).isEqualTo("ACTIVE");
        assertThat(TenantApi.<Boolean>json(active, "$.accountReady")).isTrue();
        assertThat(paypalRequests()).isZero();
    }

    @Test
    void mineTreatsALapsedPagoPluxRowAsEnded() {
        paidOffer();
        String token = signedIn("ppj14user");
        UUID userId = account("ppj14user").orElseThrow().id();
        UUID id = UUID.fromString(TenantApi.json(api.post(token, "/api/tenant/membership/me/renew", "{}"), "$.subscriptionId"));
        pay(id);
        MvcTestResult current = api.get(token, "/api/tenant/membership/me");
        assertThat(TenantApi.<String>json(current, "$.subscription.status")).isEqualTo("ACTIVE");
        assertThat(TenantApi.<String>json(current, "$.subscription.source")).isEqualTo("PAGOPLUX");

        // lo pagado terminó y el repaso aún no pasó: no se presenta como vigente
        superuser("UPDATE member_subscription SET current_period_end = now() - interval '1 minute' WHERE id = '" + id + "'");
        MvcTestResult lapsed = api.get(token, "/api/tenant/membership/me");
        assertThat(TenantApi.<String>json(lapsed, "$.subscription.id")).isEqualTo(id.toString());
        assertThat(TenantApi.<String>json(lapsed, "$.subscription.status")).isEqualTo("EXPIRED");
        assertThat(TenantApi.<String>json(lapsed, "$.subscription.source")).isEqualTo("PAGOPLUX");
        assertThat(TenantApi.<Boolean>json(lapsed, "$.offer.pagoPluxEnabled")).isTrue();
        assertThat(lifecycle.isActiveMember(t.tenantId(), userId)).isFalse();
        assertThat(memberSubs.byId(id).orElseThrow().status()).isEqualTo(SubscriptionStatus.ACTIVE);   // solo la vista: la fila la vence el repaso
        // y renovar paga esa misma fila
        assertThat(TenantApi.<String>json(api.post(token, "/api/tenant/membership/me/renew", "{}"), "$.subscriptionId")).isEqualTo(id.toString());
    }

    @Test
    void abandonedPendingPagoPluxRowIsClosedWithoutPayPalByTheSweeper() {
        paidOffer();
        String id = TenantApi.json(join("ppj15@x.test", "ClaveSocia123", "PAGOPLUX"), "$.subscriptionId");
        superuser("UPDATE member_subscription SET created_at = now() - interval '30 hours' WHERE id = '" + id + "'");
        lifecycle.sweep();
        assertThat(sub(id).status()).isEqualTo(SubscriptionStatus.PENDING);   // las 24 h de PayPal no le aplican
        assertThat(account("ppj15@x.test")).isPresent();
        superuser("UPDATE member_subscription SET created_at = now() - interval '49 hours' WHERE id = '" + id + "'");
        lifecycle.sweep();
        assertThat(sub(id).status()).isEqualTo(SubscriptionStatus.CANCELLED);
        assertThat(account("ppj15@x.test")).isEmpty();   // la creó el alta: se borra
        assertThat(paypalRequests()).isZero();
        // el correo queda libre para un alta nueva
        assertThat(join("ppj15@x.test", "ClaveSocia123", "PAGOPLUX").getResponse().getStatus()).isEqualTo(200);
    }

    // ------------------------------------------------------------------ resúmenes

    @Test
    void publicViewAndOfferExposeTheFlag() {
        paidOffer();
        // los dos medios
        MvcTestResult both = mvc.get().uri("/api/public/membership").header("Host", t.host()).exchange();
        assertThat(TenantApi.<Boolean>json(both, "$.pagoPluxEnabled")).isTrue();
        assertThat(TenantApi.<Boolean>json(both, "$.paypalConfigured")).isTrue();
        assertThat(TenantApi.<Boolean>json(api.get(admin, "/api/tenant/membership/offer"), "$.pagoPluxEnabled")).isTrue();
        // solo PayPal
        PagoPluxTestSettings.clear(settings, rootId);
        MvcTestResult paypalOnly = mvc.get().uri("/api/public/membership").header("Host", t.host()).exchange();
        assertThat(TenantApi.<Boolean>json(paypalOnly, "$.pagoPluxEnabled")).isFalse();
        assertThat(TenantApi.<Boolean>json(paypalOnly, "$.paypalConfigured")).isTrue();
        assertThat(TenantApi.<Boolean>json(api.get(admin, "/api/tenant/membership/offer"), "$.pagoPluxEnabled")).isFalse();
        // solo PagoPlux: la vista pública dice que PayPal no está (el mismo valor que la oferta)
        PagoPluxTestSettings.configure(settings, rootId);
        payPalNotConfigured();
        MvcTestResult pagoPluxOnly = mvc.get().uri("/api/public/membership").header("Host", t.host()).exchange();
        assertThat(TenantApi.<Boolean>json(pagoPluxOnly, "$.pagoPluxEnabled")).isTrue();
        assertThat(TenantApi.<Boolean>json(pagoPluxOnly, "$.paypalConfigured")).isFalse();
        assertThat(TenantApi.<Boolean>json(api.get(admin, "/api/tenant/membership/offer"), "$.paypalConfigured")).isFalse();
        assertThat(TenantApi.<Boolean>json(api.get(admin, "/api/tenant/membership/offer"), "$.pagoPluxEnabled")).isTrue();
    }

    @Test
    void publicViewTellsWhetherTaxIsIncluded() {
        paidOffer();
        MvcTestResult base0 = mvc.get().uri("/api/public/membership").header("Host", t.host()).exchange();
        assertThat(TenantApi.<Boolean>json(base0, "$.pagoPluxTaxIncluded")).isFalse();

        settings.update(rootId, Map.of(SettingKeys.BILLING_PAGOPLUX_TAX_MODE, "BASE12"));
        MvcTestResult base12 = mvc.get().uri("/api/public/membership").header("Host", t.host()).exchange();
        assertThat(TenantApi.<Boolean>json(base12, "$.pagoPluxTaxIncluded")).isTrue();

        // sin PagoPlux no se anuncia el IVA aunque el modo siga en BASE12
        settings.update(rootId, Map.of(SettingKeys.PAGOPLUX_ENABLED, "false"));
        MvcTestResult disabled = mvc.get().uri("/api/public/membership").header("Host", t.host()).exchange();
        assertThat(TenantApi.<Boolean>json(disabled, "$.pagoPluxTaxIncluded")).isFalse();
    }

    // ------------------------------------------------------------------ fuente en el retorno (Task 10d)

    @Test
    void afterReturnTellsTheSourceOfTheRow() {
        paidOffer();
        String pp = TenantApi.json(join("ppj20@x.test", "ClaveSocia123", "PAGOPLUX"), "$.subscriptionId");
        MvcTestResult prepaid = afterReturn(pp);
        assertThat(TenantApi.<String>json(prepaid, "$.source")).isEqualTo("PAGOPLUX");
        assertThat(TenantApi.<String>json(prepaid, "$.status")).isEqualTo("PENDING");
        String paypal = TenantApi.json(join("ppj21@x.test", "ClaveSocia123", "PAYPAL"), "$.subscriptionId");
        MvcTestResult paypalBack = afterReturn(paypal);
        assertThat(TenantApi.<String>json(paypalBack, "$.source")).isEqualTo("PAYPAL");
        assertThat(TenantApi.<String>json(paypalBack, "$.status")).isEqualTo("PENDING");
        assertThat(TenantApi.<Boolean>json(paypalBack, "$.accountReady")).isFalse();
    }

    @Test
    void afterReturnForAnUnknownOrForeignRowIsUnchanged() {
        paidOffer();
        MvcTestResult unknown = afterReturn(UUID.randomUUID().toString());
        assertThat(unknown.getResponse().getStatus()).isEqualTo(404);
        assertThat(TenantApi.body(unknown)).doesNotContain("\"source\"", "PAGOPLUX", "PAYPAL");
        String pp = TenantApi.json(join("ppj22@x.test", "ClaveSocia123", "PAGOPLUX"), "$.subscriptionId");
        var other = provision("otra");
        MvcTestResult foreign = mvc.post().uri("/api/public/membership/return").header("Host", other.host()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"subscriptionId\":\"" + pp + "\"}").exchange();
        assertThat(foreign.getResponse().getStatus()).isEqualTo(404);
        assertThat(TenantApi.body(foreign)).doesNotContain("\"source\"", "PAGOPLUX");
        assertThat(TenantApi.<String>json(foreign, "$.code")).isEqualTo(TenantApi.<String>json(unknown, "$.code"));   // el mismo 404 que un id inexistente
    }
}
