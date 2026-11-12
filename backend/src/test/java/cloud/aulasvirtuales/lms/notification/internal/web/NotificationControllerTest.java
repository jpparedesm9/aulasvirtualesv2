package cloud.aulasvirtuales.lms.notification.internal.web;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.identity.UserAccounts;
import cloud.aulasvirtuales.lms.notification.NotificationRequest;
import cloud.aulasvirtuales.lms.notification.Notifications;
import cloud.aulasvirtuales.lms.notification.internal.NotificationStore;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import cloud.aulasvirtuales.lms.support.TestNotificationTypes;
import com.jayway.jsonpath.JsonPath;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

class NotificationControllerTest extends AbstractIntegrationTest {

    static final String BASE = "/api/tenant/notifications";
    static final String BELL = TestNotificationTypes.BELL;

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;
    @Autowired Notifications notifications;
    @Autowired NotificationStore store;
    @Autowired UserAccounts accounts;

    TestFixtures.ProvisionedTenant t;
    TenantApi api;
    String anaToken;
    UUID ana;
    UUID beto;
    String betoToken;

    @BeforeEach
    void seed() {
        t = fixtures.provision("nct");
        api = new TenantApi(mvc, t.host());
        String admin = api.login(t.adminEmail(), t.adminPassword());
        ana = UUID.fromString(api.createUser(admin, "ana"));
        beto = UUID.fromString(api.createUser(admin, "beto"));
        anaToken = api.login("ana", "ClaveUser123");
        betoToken = api.login("beto", "ClaveUser123");
    }

    void publish(String type, UUID to, List<String> params, String link) {
        TenantContext.runAs(t.tenantId(), () ->
                notifications.publish(new NotificationRequest(type, List.of(to), t.adminUserId(), null, params, link)));
    }

    void publish(UUID to, int times) {
        for (int i = 0; i < times; i++) publish(BELL, to, List.of(), null);
    }

    MvcTestResult get(String token, String uri) { return api.get(token, uri); }

    MvcTestResult read(String token, String uri) { return api.post(token, uri, ""); }

    String firstIdOf(String token) { return TenantApi.json(get(token, BASE + "?limit=1"), "$.items[0].id"); }

    @Test
    void requiresAuthentication() {
        assertThat(mvc.get().uri(BASE).header("Host", t.host())).hasStatus(401);
        assertThat(mvc.get().uri(BASE + "/unread-count").header("Host", t.host())).hasStatus(401);
        assertThat(mvc.post().uri(BASE + "/read-all").header("Host", t.host())).hasStatus(401);
    }

    @Test
    void listsOwnNotificationsNewestFirstAndPagesWithoutOverlap() {
        publish(UUID.fromString(api.createUser(api.login(t.adminEmail(), t.adminPassword()), "otro")), 1);
        publish(ana, 5);
        publish(beto, 2);

        MvcTestResult first = get(anaToken, BASE + "?limit=2");
        assertThat(first).hasStatusOk();
        List<String> ids = JsonPath.read(TenantApi.body(first), "$.items[*].id");
        String cursor = TenantApi.json(first, "$.nextCursor");
        assertThat(ids).hasSize(2);
        assertThat(cursor).isNotBlank();

        MvcTestResult second = get(anaToken, BASE + "?limit=2&cursor=" + cursor);
        List<String> ids2 = JsonPath.read(TenantApi.body(second), "$.items[*].id");
        MvcTestResult third = get(anaToken, BASE + "?limit=2&cursor=" + TenantApi.json(second, "$.nextCursor"));
        List<String> ids3 = JsonPath.read(TenantApi.body(third), "$.items[*].id");

        assertThat(ids2).hasSize(2);
        assertThat(ids3).hasSize(1);
        assertThat(JsonPath.<Object>read(TenantApi.body(third), "$.nextCursor")).isNull();
        assertThat(java.util.stream.Stream.of(ids, ids2, ids3).flatMap(List::stream)).doesNotHaveDuplicates().hasSize(5);
        List<String> created = JsonPath.read(TenantApi.body(get(anaToken, BASE)), "$.items[*].createdAt");
        assertThat(created).isSortedAccordingTo(java.util.Comparator.<String>reverseOrder());
    }

    @Test
    void exactlyOnePageHasNoNextCursor() {
        publish(ana, 2);
        MvcTestResult r = get(anaToken, BASE + "?limit=2");
        assertThat(JsonPath.<List<?>>read(TenantApi.body(r), "$.items")).hasSize(2);
        assertThat(JsonPath.<Object>read(TenantApi.body(r), "$.nextCursor")).isNull();
    }

    @Test
    void itemCarriesTheDeclaredFields() {
        publish("system.test", ana, List.of("Ana"), "/cursos/abc");
        MvcTestResult r = get(anaToken, BASE);
        assertThat(r).bodyJson().extractingPath("$.items[0].type").isEqualTo("system.test");
        assertThat(r).bodyJson().extractingPath("$.items[0].link").isEqualTo("/cursos/abc");
        assertThat(r).bodyJson().extractingPath("$.items[0].read").isEqualTo(false);
        assertThat(r).bodyJson().extractingPath("$.items[0].body").isEqualTo("Hola Ana, este es un aviso de prueba de la plataforma.");
    }

    @Test
    void unreadFilterHidesReadOnes() {
        publish(ana, 3);
        assertThat(read(anaToken, BASE + "/" + firstIdOf(anaToken) + "/read")).hasStatus(204);
        assertThat(get(anaToken, BASE + "?unread=true")).bodyJson().extractingPath("$.items.length()").isEqualTo(2);
        assertThat(get(anaToken, BASE)).bodyJson().extractingPath("$.items.length()").isEqualTo(3);
    }

    @Test
    void textsFollowTheLanguageOfTheRequestNotTheOneAtReceptionTime() {
        publish("system.test", ana, List.of("Ana"), null);

        MvcTestResult es = api.get(anaToken, BASE);
        assertThat(es).bodyJson().extractingPath("$.items[0].title").isEqualTo("Aviso de prueba");

        TenantContext.runAs(t.tenantId(), () -> accounts.update(ana, null, "en", null, null, null));
        // el idioma de la petición sale del claim del token (se emite al iniciar sesión) y, si no, de Accept-Language
        String enToken = api.login("ana", "ClaveUser123");
        MvcTestResult en = mvc.get().uri(BASE).header("Host", t.host()).header("Authorization", "Bearer " + enToken)
                .header("Accept-Language", "en").exchange();
        assertThat(en).bodyJson().extractingPath("$.items[0].title").isEqualTo("Test notification");
        assertThat(en).bodyJson().extractingPath("$.items[0].body").isEqualTo("Hello Ana, this is a test notification from the platform.");
    }

    @Test
    void aGarbageCursorIs422() {
        publish(ana, 1);
        assertThat(get(anaToken, BASE + "?cursor=zzz")).hasStatus(422).bodyJson().extractingPath("$.code").isEqualTo("VALIDATION");
    }

    @Test
    void theLimitIsClamped() {
        publish(ana, 3);
        assertThat(get(anaToken, BASE + "?limit=0")).hasStatusOk().bodyJson().extractingPath("$.items.length()").isEqualTo(1);
        assertThat(get(anaToken, BASE + "?limit=-5")).hasStatusOk().bodyJson().extractingPath("$.items.length()").isEqualTo(1);
        assertThat(get(anaToken, BASE + "?limit=100000")).hasStatusOk().bodyJson().extractingPath("$.items.length()").isEqualTo(3);

        publish(ana, 52);
        assertThat(get(anaToken, BASE + "?limit=100000")).hasStatusOk().bodyJson().extractingPath("$.items.length()").isEqualTo(50);
        assertThat(get(anaToken, BASE)).bodyJson().extractingPath("$.items.length()").isEqualTo(20);
    }

    @Test
    void unreadCountIsCappedAt100() {
        assertThat(get(anaToken, BASE + "/unread-count")).bodyJson().extractingPath("$.count").isEqualTo(0);
        publish(ana, 120);
        assertThat(get(anaToken, BASE + "/unread-count")).hasStatusOk().bodyJson().extractingPath("$.count").isEqualTo(100);
        assertThat(get(betoToken, BASE + "/unread-count")).bodyJson().extractingPath("$.count").isEqualTo(0);
    }

    @Test
    void markingAsReadIsIdempotentAndOnlyForTheOwner() {
        publish(ana, 1);
        String id = firstIdOf(anaToken);

        assertThat(read(betoToken, BASE + "/" + id + "/read")).hasStatus(404);
        assertThat(get(anaToken, BASE + "/unread-count")).bodyJson().extractingPath("$.count").isEqualTo(1);

        assertThat(read(anaToken, BASE + "/" + id + "/read")).hasStatus(204);
        assertThat(read(anaToken, BASE + "/" + id + "/read")).hasStatus(204);
        assertThat(get(anaToken, BASE + "/unread-count")).bodyJson().extractingPath("$.count").isEqualTo(0);
        assertThat(read(anaToken, BASE + "/" + UUID.randomUUID() + "/read")).hasStatus(404);
    }

    @Test
    void aNotificationOfAnotherInstitutionIs404() {
        TestFixtures.ProvisionedTenant other = fixtures.provision("nco");
        TenantApi otherApi = new TenantApi(mvc, other.host());
        UUID otherUser = UUID.fromString(otherApi.createUser(otherApi.login(other.adminEmail(), other.adminPassword()), "zoe"));
        TenantContext.runAs(other.tenantId(), () ->
                notifications.publish(new NotificationRequest(BELL, List.of(otherUser), other.adminUserId(), null, List.of(), null)));
        String zoe = otherApi.login("zoe", "ClaveUser123");
        String foreignId = TenantApi.json(otherApi.get(zoe, BASE), "$.items[0].id");

        assertThat(read(anaToken, BASE + "/" + foreignId + "/read")).hasStatus(404);
        assertThat(otherApi.get(zoe, BASE + "/unread-count")).bodyJson().extractingPath("$.count").isEqualTo(1);
    }

    @Test
    void readAllClearsMyUnreadAndLeavesOthersAlone() {
        publish(ana, 3);
        publish(beto, 2);

        assertThat(read(anaToken, BASE + "/read-all")).hasStatus(204);
        assertThat(get(anaToken, BASE + "/unread-count")).bodyJson().extractingPath("$.count").isEqualTo(0);
        assertThat(get(betoToken, BASE + "/unread-count")).bodyJson().extractingPath("$.count").isEqualTo(2);
        assertThat(read(anaToken, BASE + "/read-all")).hasStatus(204);
    }

    @Test
    void aRetiredTypeShowsTheGenericText() {
        TenantContext.runAs(t.tenantId(), () -> store.insertAll(List.of(
                new NotificationStore.NewRow(UUID.randomUUID(), ana, "retired.type", null, null, List.of("x"), null, false))));

        MvcTestResult r = get(anaToken, BASE);
        assertThat(r).hasStatusOk();
        assertThat(r).bodyJson().extractingPath("$.items[0].type").isEqualTo("retired.type");
        assertThat(r).bodyJson().extractingPath("$.items[0].title").isEqualTo("Aviso");
        assertThat(r).bodyJson().extractingPath("$.items[0].body").isEqualTo("Este aviso ya no está disponible.");
    }

    /** R1: la cuenta de plataforma no tiene avisos; su token en el host de plataforma no debe terminar en 500. */
    @Test
    void aPlatformAccountTokenIsRejected() {
        String host = "aulasvirtuales.cloud";
        String root = TenantApi.json(mvc.post().uri("/api/auth/login").header("Host", host).contentType(MediaType.APPLICATION_JSON)
                .content("{\"login\":\"root@aulasvirtuales.cloud\",\"password\":\"RootPassw0rd!\"}").exchange(),
                "$.accessToken");
        for (String uri : List.of(BASE, BASE + "/unread-count")) {
            assertThat(mvc.get().uri(uri).header("Host", host).header("Authorization", "Bearer " + root).exchange()).hasStatus(403);
        }
        assertThat(mvc.post().uri(BASE + "/read-all").header("Host", host).header("Authorization", "Bearer " + root).exchange()).hasStatus(403);
        assertThat(mvc.post().uri(BASE + "/" + UUID.randomUUID() + "/read").header("Host", host).header("Authorization", "Bearer " + root).exchange()).hasStatus(403);
        // y el token de plataforma presentado en el host de una institución tampoco entra
        assertThat(mvc.get().uri(BASE).header("Host", t.host()).header("Authorization", "Bearer " + root).exchange()).hasStatus(401);
    }
}
