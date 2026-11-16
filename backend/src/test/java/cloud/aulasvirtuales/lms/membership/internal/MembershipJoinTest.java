package cloud.aulasvirtuales.lms.membership.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.auth.AccountConfirmations;
import cloud.aulasvirtuales.lms.auth.internal.PasswordResetService;
import cloud.aulasvirtuales.lms.billing.SubscriptionStatus;
import cloud.aulasvirtuales.lms.identity.UserAccount;
import cloud.aulasvirtuales.lms.membership.Memberships;
import cloud.aulasvirtuales.lms.membership.internal.MemberSubscriptionStore.MemberSub;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.FakePayPal;
import cloud.aulasvirtuales.lms.support.HashProbe;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

class MembershipJoinTest extends MembershipTestSupport {

    @Autowired Memberships memberships;
    @Autowired AccountConfirmations confirmations;
    @Autowired PasswordResetService resets;
    @Autowired org.springframework.context.ApplicationContext context;

    private MvcTestResult publicGet(String host, String uri) { return mvc.get().uri(uri).header("Host", host).exchange(); }

    private MvcTestResult publicPost(String host, String uri, String json) {
        return mvc.post().uri(uri).header("Host", host).contentType(MediaType.APPLICATION_JSON).content(json).exchange();
    }

    private MvcTestResult join(String name, String email, String password) {
        return publicPost(t.host(), "/api/public/membership/join",
                "{\"displayName\":\"%s\",\"email\":\"%s\",\"password\":\"%s\",\"locale\":\"es\"}".formatted(name, email, password));
    }

    private MvcTestResult afterReturn(String subscriptionId) {
        return publicPost(t.host(), "/api/public/membership/return", "{\"subscriptionId\":\"" + subscriptionId + "\"}");
    }

    private int login(String login, String password) {
        return publicPost(t.host(), "/api/auth/login", "{\"login\":\"%s\",\"password\":\"%s\"}".formatted(login, password)).getResponse().getStatus();
    }

    private String confirmationToken() { return tokenIn("/unirse/confirmar"); }

    /** Último token enviado por correo con un enlace a {@code path} de la institución de prueba. */
    private String tokenIn(String path) {
        Pattern p = Pattern.compile("https://" + Pattern.quote(t.host()) + Pattern.quote(path) + "\\?token=([A-Za-z0-9_-]+)");
        String found = null;
        for (var mail : mails.sent()) {
            Matcher m = p.matcher(mail.body());
            if (m.find()) found = m.group(1);
        }
        if (found == null) throw new AssertionError("sin correo con enlace a " + path);
        return found;
    }

    private MvcTestResult confirm(String token) { return publicPost(t.host(), "/api/public/membership/confirm", "{\"token\":\"" + token + "\"}"); }

    private UUID userIdOf(String email) { return TenantContext.runAs(t.tenantId(), () -> userAccounts.findByLogin(email)).orElseThrow().id(); }

    private UserAccount.UserStatusView statusOf(UUID userId) {
        return TenantContext.runAs(t.tenantId(), () -> userAccounts.findById(userId)).orElseThrow().status();
    }

    private void paidOffer() {
        community();
        offers.upsert(t.tenantId(), true, 1500, "Comunidad", "Todos los cursos");
    }

    private void freeOffer() {
        community();
        offers.upsert(t.tenantId(), true, 0, "Comunidad abierta", null);
    }

    @Test
    void thePublicOfferListsVisibleCoursesOnlyWhileTheSaleIsOpen() {
        course("JOIN-A", true);
        course("JOIN-B", false);
        MvcTestResult closed = publicGet(t.host(), "/api/public/membership");
        assertThat(TenantApi.<Boolean>json(closed, "$.enabled")).isFalse();
        assertThat(TenantApi.<List<?>>json(closed, "$.courses")).isEmpty();
        paidOffer();
        MvcTestResult open = publicGet(t.host(), "/api/public/membership");
        assertThat(TenantApi.<Boolean>json(open, "$.enabled")).isTrue();
        assertThat(TenantApi.<Integer>json(open, "$.priceCents")).isEqualTo(1500);
        assertThat(TenantApi.<List<String>>json(open, "$.courses[*].fullName")).containsExactly("Curso JOIN-A");
        assertThat(publicGet(PLATFORM_HOST, "/api/public/membership").getResponse().getStatus()).isEqualTo(404);
    }

    /**
     * La oferta pública no anuncia cursos de un periodo cerrado: la sincronización de membresía no matricula en ellos a un miembro nuevo.
     * Un periodo activo no cambia nada y, al reabrir, el curso vuelve a la lista.
     */
    @Test
    void thePublicOfferLeavesOutCoursesOfAClosedPeriod() {
        String open = course("JOIN-A", true);
        String old = course("JOIN-V", true);
        paidOffer();
        String period = TenantApi.json(api.post(admin, "/api/tenant/periods", "{\"name\":\"2025\"}"), "$.id");
        assertThat(api.patch(admin, "/api/tenant/courses/" + old, "{\"periodId\":\"%s\"}".formatted(period))).hasStatusOk();
        assertThat(api.put(admin, "/api/tenant/periods/" + period + "/status", "{\"status\":\"ACTIVE\"}")).hasStatusOk();
        assertThat(TenantApi.<List<String>>json(publicGet(t.host(), "/api/public/membership"), "$.courses[*].id")).containsExactlyInAnyOrder(open, old);

        assertThat(api.put(admin, "/api/tenant/periods/" + period + "/status", "{\"status\":\"CLOSED\"}")).hasStatusOk();
        assertThat(TenantApi.<List<String>>json(publicGet(t.host(), "/api/public/membership"), "$.courses[*].id")).containsExactly(open);

        assertThat(api.put(admin, "/api/tenant/periods/" + period + "/status", "{\"status\":\"ACTIVE\"}")).hasStatusOk();
        assertThat(TenantApi.<List<String>>json(publicGet(t.host(), "/api/public/membership"), "$.courses[*].id")).containsExactlyInAnyOrder(open, old);
    }

    @Test
    void aPaidJoinCreatesAPendingAccountAndAPayPalSubscriptionThatActivatesOnReturn() {
        paidOffer();
        MvcTestResult r = join("Ana Pérez", "ana@x.test", "ClaveSocia123");
        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        assertThat(TenantApi.<String>json(r, "$.approvalUrl")).startsWith(FakePayPal.get().baseUrl() + "/approve/");
        String id = TenantApi.json(r, "$.subscriptionId");
        MemberSub s = memberSubs.byId(UUID.fromString(id)).orElseThrow();
        assertThat(s.status()).isEqualTo(SubscriptionStatus.PENDING);
        assertThat(s.priceCents()).isEqualTo(1500);
        assertThat(FakePayPal.get().subscription(s.paypalSubscriptionId()).orElseThrow().customId()).isEqualTo(id);
        assertThat(FakePayPal.get().planPrice(s.paypalPlanId())).contains("15.00");
        assertThat(login("ana@x.test", "ClaveSocia123")).isEqualTo(403);
        assertThat(TenantApi.<String>json(afterReturn(id), "$.status")).isEqualTo("PENDING");
        FakePayPal.get().activate(s.paypalSubscriptionId());
        MvcTestResult back = afterReturn(id);
        assertThat(TenantApi.<String>json(back, "$.status")).isEqualTo("ACTIVE");
        assertThat(TenantApi.<Boolean>json(back, "$.accountReady")).isTrue();
        String token = api.login("ana@x.test", "ClaveSocia123");
        assertThat(TenantApi.<String>json(api.get(token, "/api/tenant/membership/me"), "$.subscription.status")).isEqualTo("ACTIVE");
    }

    @Test
    void aFreeJoinSendsAConfirmationAndTheLinkActivatesTheAccountOnce() {
        freeOffer();
        MvcTestResult r = join("Luis Gómez", "luis@x.test", "ClaveSocio123");
        assertThat(TenantApi.<Boolean>json(r, "$.confirmationSent")).isTrue();
        assertThat(TenantApi.<Object>json(r, "$.approvalUrl")).isNull();
        assertThat(FakePayPal.get().count("POST", "/v1/billing/subscriptions")).isZero();
        assertThat(login("luis@x.test", "ClaveSocio123")).isEqualTo(403);
        String token = confirmationToken();
        MvcTestResult ok = publicPost(t.host(), "/api/public/membership/confirm", "{\"token\":\"" + token + "\"}");
        assertThat(TenantApi.<String>json(ok, "$.status")).isEqualTo("ACTIVE");
        assertThat(login("luis@x.test", "ClaveSocio123")).isEqualTo(200);
        assertThat(publicPost(t.host(), "/api/public/membership/confirm", "{\"token\":\"" + token + "\"}").getResponse().getStatus()).isEqualTo(401);
    }

    @Test
    void anExistingEmailIs409ButAPendingJoinWithTheSamePasswordResumes() {
        paidOffer();
        MvcTestResult first = join("Ana", "ana2@x.test", "ClaveSocia123");
        MvcTestResult again = join("Ana", "ana2@x.test", "ClaveSocia123");
        assertThat(TenantApi.<String>json(again, "$.subscriptionId")).isEqualTo(TenantApi.<String>json(first, "$.subscriptionId"));
        assertThat(TenantApi.<String>json(again, "$.approvalUrl")).isEqualTo(TenantApi.<String>json(first, "$.approvalUrl"));
        MvcTestResult otherPassword = join("Ana", "ana2@x.test", "OtraClave1234");
        assertThat(otherPassword.getResponse().getStatus()).isEqualTo(409);
        assertThat(TenantApi.<String>json(otherPassword, "$.code")).isEqualTo("MEMBERSHIP_EXISTS");
        assertThat(TenantApi.<String>json(join("Admin", t.adminEmail(), t.adminPassword()), "$.code")).isEqualTo("MEMBERSHIP_EXISTS");
        assertThat(superuserCount("SELECT count(*) FROM member_subscription WHERE tenant_id = '" + t.tenantId() + "'")).isEqualTo(1);
    }

    /**
     * F3: retomar una PENDING a punto de cerrarse (a las 24 h el repaso la cierra y borra la cuenta) cobraría a alguien sin cuenta. Pasadas
     * 20 h se cierra por la vía del repaso y empieza un alta nueva; antes, se retoma la misma.
     */
    @Test
    void aResumeNearTheDeadlineClosesTheOldPendingAndStartsAFreshJoin() {
        paidOffer();
        MvcTestResult first = join("Ana", "ana5@x.test", "ClaveSocia123");
        String oldId = TenantApi.json(first, "$.subscriptionId");
        UUID oldUser = userIdOf("ana5@x.test");
        superuser("UPDATE member_subscription SET created_at = now() - interval '1 hour' WHERE id = '" + oldId + "'");
        MvcTestResult recent = join("Ana", "ana5@x.test", "ClaveSocia123");
        assertThat(TenantApi.<String>json(recent, "$.subscriptionId")).isEqualTo(oldId);
        assertThat(TenantApi.<String>json(recent, "$.approvalUrl")).isEqualTo(TenantApi.<String>json(first, "$.approvalUrl"));

        superuser("UPDATE member_subscription SET created_at = now() - interval '21 hours' WHERE id = '" + oldId + "'");
        MvcTestResult fresh = join("Ana", "ana5@x.test", "ClaveSocia123");
        assertThat(fresh.getResponse().getStatus()).isEqualTo(200);
        String newId = TenantApi.json(fresh, "$.subscriptionId");
        assertThat(newId).isNotEqualTo(oldId);
        assertThat(TenantApi.<String>json(fresh, "$.approvalUrl")).isNotEqualTo(TenantApi.<String>json(first, "$.approvalUrl"));
        assertThat(memberSubs.byId(UUID.fromString(oldId)).orElseThrow().status()).isEqualTo(SubscriptionStatus.CANCELLED);
        assertThat(memberSubs.byId(UUID.fromString(newId)).orElseThrow().status()).isEqualTo(SubscriptionStatus.PENDING);
        assertThat(superuserCount("SELECT count(*) FROM app_user WHERE id = '" + oldUser + "'")).isZero();   // cerrada como en el repaso
        assertThat(userIdOf("ana5@x.test")).isEqualTo(memberSubs.byId(UUID.fromString(newId)).orElseThrow().userId());
        assertThat(FakePayPal.get().count("POST", "/v1/billing/subscriptions/" + memberSubs.byId(UUID.fromString(oldId)).orElseThrow().paypalSubscriptionId() + "/cancel")).isZero();
    }

    @Test
    void aCommunityThatLosesItsPlanKeepsJoinsOpenAndMembersSinceV2() {
        MvcTestResult closed = join("Eva", "eva@x.test", "ClaveSocia123");
        assertThat(closed.getResponse().getStatus()).isEqualTo(409);
        assertThat(TenantApi.<String>json(closed, "$.code")).isEqualTo("MEMBERSHIP_CLOSED");
        freeOffer();
        join("Eva", "eva@x.test", "ClaveSocia123");
        publicPost(t.host(), "/api/public/membership/confirm", "{\"token\":\"" + confirmationToken() + "\"}");
        UUID eva = memberSubs.page(t.tenantId(), SubscriptionStatus.ACTIVE, 0, 10).get(0).userId();
        revokePlans(t.tenantId());
        // v2 (ADR-0101): vender está en todos los planes, también en el gratuito: perder el plan ya no cierra las inscripciones.
        assertThat(join("Raúl", "raul@x.test", "ClaveSocio123").getResponse().getStatus()).isNotEqualTo(409);
        assertThat(TenantApi.<Boolean>json(publicGet(t.host(), "/api/public/membership"), "$.enabled")).isTrue();
        assertThat(memberships.isActiveMember(t.tenantId(), eva)).isTrue();
    }

    /** Altas basura recientes de la institución (sin cuenta), con la huella de IP indicada (o sin ella). */
    private void junkJoins(int n, String ipHash) {
        superuser(("INSERT INTO member_subscription (id, tenant_id, user_id, price_cents, status, source, client_ip_hash)"
                + " SELECT gen_random_uuid(), '%s', gen_random_uuid(), 0, 'CANCELLED', 'FREE', %s FROM generate_series(1, %d)")
                .formatted(t.tenantId(), ipHash == null ? "NULL" : "'" + ipHash + "'", n));
    }

    /** Huella esperada de la IP: SHA-256 (hex) de {@code tenantId + ':' + ip}; nunca la IP en claro. */
    private String ipHash(String ip) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest((t.tenantId() + ":" + ip).getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private MvcTestResult joinFrom(String ip, String name, String email) {
        return mvc.post().uri("/api/public/membership/join").header("Host", t.host()).header("X-Forwarded-For", ip).contentType(MediaType.APPLICATION_JSON)
                .content("{\"displayName\":\"%s\",\"email\":\"%s\",\"password\":\"ClaveSocia123\",\"locale\":\"es\"}".formatted(name, email)).exchange();
    }

    @Test
    void theInstitutionLimitIsCountedInTheDatabaseAndAllowsALaunchDay() {
        assertThat(MembershipJoinService.JOINS_PER_TENANT_PER_HOUR).isEqualTo(200);
        freeOffer();
        junkJoins(MembershipJoinService.JOINS_PER_TENANT_PER_HOUR - 1, null);
        assertThat(joinFrom("192.0.2.10", "Yago", "yago@x.test").getResponse().getStatus()).isEqualTo(200);   // la 200.ª entra
        MvcTestResult r = joinFrom("192.0.2.11", "Zoe", "zoe@x.test");
        assertThat(r.getResponse().getStatus()).isEqualTo(429);
        assertThat(superuserCount("SELECT count(*) FROM app_user WHERE email = 'zoe@x.test'")).isZero();
    }

    /** F1: una IP con su tope agotado (altas basura) no puede seguir, y otra IP de la misma institución sí; la IP se guarda solo como huella. */
    @Test
    void oneIpCannotExhaustTheInstitutionQuota() {
        freeOffer();
        String attacker = "203.0.113.7";
        junkJoins(MembershipJoinService.JOINS_PER_IP_PER_HOUR, ipHash(attacker));
        MvcTestResult blocked = joinFrom(attacker, "Bot", "bot@x.test");
        assertThat(blocked.getResponse().getStatus()).isEqualTo(429);
        assertThat(superuserCount("SELECT count(*) FROM app_user WHERE email = 'bot@x.test'")).isZero();
        MvcTestResult ok = joinFrom("198.51.100.9", "Vera", "vera@x.test");
        assertThat(ok.getResponse().getStatus()).isEqualTo(200);
        String id = TenantApi.json(ok, "$.subscriptionId");
        assertThat(superuserCount("SELECT count(*) FROM member_subscription WHERE id = '" + id + "' AND client_ip_hash = '" + ipHash("198.51.100.9") + "'")).isEqualTo(1);
        assertThat(superuserCount("SELECT count(*) FROM member_subscription WHERE tenant_id = '" + t.tenantId() + "' AND client_ip_hash LIKE '%198.51%'")).isZero();
    }

    @Test
    void anInvalidPasswordOrNameCreatesNothing() {
        paidOffer();
        assertThat(join("Pía", "pia@x.test", "corta").getResponse().getStatus()).isEqualTo(422);
        assertThat(join("", "pia@x.test", "ClaveSocia123").getResponse().getStatus()).isEqualTo(422);
        assertThat(superuserCount("SELECT count(*) FROM app_user WHERE email = 'pia@x.test'")).isZero();
        assertThat(superuserCount("SELECT count(*) FROM member_subscription WHERE tenant_id = '" + t.tenantId() + "'")).isZero();
        assertThat(FakePayPal.get().count("POST", "/v1/billing/subscriptions")).isZero();
    }

    @Test
    void aSignedInUserJoinsReturnsAndCancelsAtThePeriodEnd() {
        paidOffer();
        api.createUser(admin, "alumno1");
        String token = api.login("alumno1", "ClaveUser123");
        MvcTestResult r = api.post(token, "/api/tenant/membership/join", "{}");
        String id = TenantApi.json(r, "$.subscriptionId");
        assertThat(TenantApi.<String>json(api.post(token, "/api/tenant/membership/join", "{}"), "$.approvalUrl")).isEqualTo(TenantApi.<String>json(r, "$.approvalUrl"));
        FakePayPal.get().activate(memberSubs.byId(UUID.fromString(id)).orElseThrow().paypalSubscriptionId());
        assertThat(TenantApi.<String>json(afterReturn(id), "$.status")).isEqualTo("ACTIVE");
        MvcTestResult cancelled = api.post(token, "/api/tenant/membership/me/cancel", "{}");
        assertThat(TenantApi.<Boolean>json(cancelled, "$.subscription.cancelAtPeriodEnd")).isTrue();
        assertThat(api.post(token, "/api/tenant/membership/join", "{}").getResponse().getStatus()).isEqualTo(409);
    }

    @Test
    void aSignedInUserJoiningAFreeMembershipIsActiveAtOnce() {
        freeOffer();
        api.createUser(admin, "alumno2");
        String token = api.login("alumno2", "ClaveUser123");
        MvcTestResult r = api.post(token, "/api/tenant/membership/join", "{}");
        assertThat(TenantApi.<Object>json(r, "$.approvalUrl")).isNull();
        MvcTestResult me = api.get(token, "/api/tenant/membership/me");
        assertThat(TenantApi.<String>json(me, "$.subscription.status")).isEqualTo("ACTIVE");
        assertThat(TenantApi.<String>json(me, "$.subscription.source")).isEqualTo("FREE");
    }

    @Test
    void aReturnForAnotherInstitutionsSubscriptionIs404() {
        paidOffer();
        String id = TenantApi.json(join("Ana", "ana3@x.test", "ClaveSocia123"), "$.subscriptionId");
        TestFixtures.ProvisionedTenant other = provision("otra");
        assertThat(publicPost(other.host(), "/api/public/membership/return", "{\"subscriptionId\":\"" + id + "\"}").getResponse().getStatus()).isEqualTo(404);
    }

    // ------------------------------------------------------------------ P6: el enlace de confirmación comparte tabla con la recuperación

    @Test
    void aPasswordResetLinkNeverConfirmsAMembershipAndStaysUsableForTheReset() {
        freeOffer();
        String id = TenantApi.json(join("Rita", "rita@x.test", "ClaveSocia123"), "$.subscriptionId");
        UUID rita = userIdOf("rita@x.test");
        // un admin activa la cuenta a mano: ahora recibe enlaces de recuperación, pero su alta gratuita sigue PENDING
        TenantContext.runAs(t.tenantId(), () -> userAccounts.update(rita, null, null, null, UserAccount.UserStatusView.ACTIVE, null));
        TenantContext.runAs(t.tenantId(), () -> resets.request("rita@x.test"));
        String reset = tokenIn("/reset-password");
        assertThat(confirm(reset).getResponse().getStatus()).isEqualTo(401);
        assertThat(memberSubs.byId(UUID.fromString(id)).orElseThrow().status()).isEqualTo(SubscriptionStatus.PENDING);
        // el 401 deshizo el consumo: el enlace sigue sirviendo para lo suyo
        assertThat(publicPost(t.host(), "/api/auth/password-reset/confirm", "{\"token\":\"" + reset + "\",\"newPassword\":\"NuevaClave1234\"}")
                .getResponse().getStatus()).isEqualTo(204);
    }

    @Test
    void aConfirmationLinkCannotSetThePasswordOfAPendingAccountAndStillConfirms() {
        freeOffer();
        join("Saúl", "saul@x.test", "ClaveSocio123");
        String token = confirmationToken();
        assertThat(publicPost(t.host(), "/api/auth/password-reset/confirm", "{\"token\":\"" + token + "\",\"newPassword\":\"NuevaClave1234\"}")
                .getResponse().getStatus()).isEqualTo(401);
        assertThat(statusOf(userIdOf("saul@x.test"))).isEqualTo(UserAccount.UserStatusView.PENDING);
        assertThat(TenantApi.<String>json(confirm(token), "$.status")).isEqualTo("ACTIVE");
        assertThat(login("saul@x.test", "ClaveSocio123")).isEqualTo(200);
        assertThat(login("saul@x.test", "NuevaClave1234")).isEqualTo(401);
    }

    @Test
    void aConfirmationLinkNeverActivatesAPaidJoin() {
        paidOffer();
        String id = TenantApi.json(join("Tere", "tere@x.test", "ClaveSocia123"), "$.subscriptionId");
        UUID tere = userIdOf("tere@x.test");
        TenantContext.runAs(t.tenantId(), () -> confirmations.sendConfirmation(tere, MembershipJoinService.CONFIRM_TTL));
        assertThat(confirm(confirmationToken()).getResponse().getStatus()).isEqualTo(401);
        assertThat(memberSubs.byId(UUID.fromString(id)).orElseThrow().status()).isEqualTo(SubscriptionStatus.PENDING);
        assertThat(statusOf(tere)).isEqualTo(UserAccount.UserStatusView.PENDING);
        assertThat(login("tere@x.test", "ClaveSocia123")).isEqualTo(403);
    }

    // ------------------------------------------------------------------ confirmFree: activación, reenvío y estados que no son una alta gratuita

    @Test
    void confirmFreeActivatesTheAccountAndThePendingFreeMembershipOnce() {
        freeOffer();
        String id = TenantApi.json(join("Nora", "nora@x.test", "ClaveSocia123"), "$.subscriptionId");
        UUID nora = userIdOf("nora@x.test");
        MemberSub active = lifecycle.confirmFree(t.tenantId(), () -> nora);
        assertThat(active.id()).isEqualTo(UUID.fromString(id));
        assertThat(active.status()).isEqualTo(SubscriptionStatus.ACTIVE);
        assertThat(statusOf(nora)).isEqualTo(UserAccount.UserStatusView.ACTIVE);
        assertThat(memberships.isActiveMember(t.tenantId(), nora)).isTrue();
        assertThat(notices("membership.welcome")).isEqualTo(1);
        // reenvío: ya no hay PENDING FREE abierta → 401 y nada cambia (ni otro aviso)
        assertThatThrownBy(() -> lifecycle.confirmFree(t.tenantId(), () -> nora))
                .isInstanceOfSatisfying(DomainException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.TOKEN_INVALID));
        assertThat(memberSubs.byId(active.id()).orElseThrow().status()).isEqualTo(SubscriptionStatus.ACTIVE);
        assertThat(notices("membership.welcome")).isEqualTo(1);
    }

    @Test
    void confirmFreeRejectsAPaidPendingAnActiveFreeMembershipAndAUserWithoutOne() {
        paidOffer();
        String paidId = TenantApi.json(join("Olga", "olga@x.test", "ClaveSocia123"), "$.subscriptionId");
        UUID olga = userIdOf("olga@x.test");
        assertThatThrownBy(() -> lifecycle.confirmFree(t.tenantId(), () -> olga))
                .isInstanceOfSatisfying(DomainException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.TOKEN_INVALID));
        assertThat(memberSubs.byId(UUID.fromString(paidId)).orElseThrow().status()).isEqualTo(SubscriptionStatus.PENDING);
        assertThat(statusOf(olga)).isEqualTo(UserAccount.UserStatusView.PENDING);

        freeOffer();
        UUID granted = UUID.fromString(api.createUser(admin, "alumno9"));
        lifecycle.grantFree(t.tenantId(), granted);   // ACTIVE FREE (alta con sesión)
        assertThatThrownBy(() -> lifecycle.confirmFree(t.tenantId(), () -> granted))
                .isInstanceOfSatisfying(DomainException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.TOKEN_INVALID));
        UUID nobody = UUID.fromString(api.createUser(admin, "alumno10"));
        assertThatThrownBy(() -> lifecycle.confirmFree(t.tenantId(), () -> nobody))
                .isInstanceOfSatisfying(DomainException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.TOKEN_INVALID));
        assertThat(memberSubs.openOf(t.tenantId(), nobody)).isEmpty();
    }

    @Test
    void thePublicOfferNeverExposesInternalCourseFields() {
        course("JOIN-C", true);
        paidOffer();
        String body = TenantApi.body(publicGet(t.host(), "/api/public/membership"));
        assertThat(TenantApi.<List<String>>json(publicGet(t.host(), "/api/public/membership"), "$.courses[0].*")).hasSize(3);
        assertThat(body).doesNotContain("idNumber", "nodeId", "shortName", "categoryId");
    }

    /** El alta es pública: el Argon2 de la contraseña se calcula antes de abrir la transacción del alta, sin retener una conexión. */
    @Test
    void thePasswordOfAJoinIsHashedWithNoConnectionHeld() {
        freeOffer();
        try (HashProbe probe = HashProbe.install(context)) {
            assertThat(join("Nora", "nora@x.test", "ClaveSocia123")).hasStatusOk();
            assertThat(probe.withConnection()).containsExactly(false);
        }
        assertThat(statusOf(userIdOf("nora@x.test"))).isEqualTo(UserAccount.UserStatusView.PENDING);
    }
}
