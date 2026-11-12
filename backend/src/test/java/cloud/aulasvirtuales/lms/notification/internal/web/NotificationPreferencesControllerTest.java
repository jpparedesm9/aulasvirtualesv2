package cloud.aulasvirtuales.lms.notification.internal.web;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.identity.UserAccounts;
import cloud.aulasvirtuales.lms.notification.NotificationMode;
import cloud.aulasvirtuales.lms.notification.internal.PreferenceStore;
import cloud.aulasvirtuales.lms.shared.mail.EmailMessage;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.RecordingEmailSender;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import cloud.aulasvirtuales.lms.support.TestNotificationTypes;
import com.jayway.jsonpath.JsonPath;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

class NotificationPreferencesControllerTest extends AbstractIntegrationTest {

    static final String BASE = "/api/tenant/notifications";
    static final String PREFS = BASE + "/preferences";
    static final String BELL = TestNotificationTypes.BELL;

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;
    @Autowired UserAccounts accounts;
    @Autowired RecordingEmailSender mail;
    @Autowired PreferenceStore prefs;
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager txm;

    TestFixtures.ProvisionedTenant t;
    TenantApi api;
    String admin;
    String anaToken;
    UUID ana;
    UUID course;

    @BeforeEach
    void seed() {
        t = fixtures.provision("npc");
        api = new TenantApi(mvc, t.host());
        admin = api.login(t.adminEmail(), t.adminPassword());
        ana = UUID.fromString(api.createUser(admin, "ana"));
        anaToken = api.login("ana", "ClaveUser123");
        course = UUID.fromString(TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"C1\",\"fullName\":\"Curso C\"}"), "$.id"));
        mail.clear();
    }

    @AfterEach
    void clearMail() { mail.clear(); }

    MvcTestResult putType(String token, String code, String mode) {
        return api.put(token, PREFS + "/types/" + code, "{\"mode\":" + mode + "}");
    }

    MvcTestResult putCourse(String token, UUID courseId, String mode) {
        return api.put(token, PREFS + "/courses/" + courseId, "{\"mode\":" + mode + "}");
    }

    String modeOf(String token, String code) {
        List<String> modes = JsonPath.read(TenantApi.body(api.get(token, PREFS)), "$.types[?(@.code=='" + code + "')].mode");
        return modes.getFirst();
    }

    String platformToken() {
        return TenantApi.json(mvc.post().uri("/api/auth/login").header("Host", "aulasvirtuales.cloud").contentType(MediaType.APPLICATION_JSON)
                .content("{\"login\":\"root@aulasvirtuales.cloud\",\"password\":\"RootPassw0rd!\"}").exchange(), "$.accessToken");
    }

    @Test
    void requiresAuthentication() {
        assertThat(mvc.get().uri(PREFS).header("Host", t.host())).hasStatus(401);
        assertThat(mvc.put().uri(PREFS + "/types/" + BELL).header("Host", t.host()).contentType(MediaType.APPLICATION_JSON).content("{}")).hasStatus(401);
        assertThat(mvc.post().uri(BASE + "/test").header("Host", t.host())).hasStatus(401);
    }

    @Test
    void putThenGetReflectsTheChangeAndNullRestoresTheDefault() {
        MvcTestResult first = api.get(anaToken, PREFS);
        assertThat(first).hasStatusOk();
        List<String> codes = JsonPath.read(TenantApi.body(first), "$.types[*].code");
        assertThat(codes).contains(BELL).noneMatch(c -> c.startsWith("system."));
        assertThat(modeOf(anaToken, BELL)).isEqualTo("IN_APP");

        assertThat(putType(anaToken, BELL, "\"NONE\"")).hasStatus(204);
        assertThat(modeOf(anaToken, BELL)).isEqualTo("NONE");

        assertThat(putType(anaToken, BELL, "null")).hasStatus(204);
        assertThat(modeOf(anaToken, BELL)).isEqualTo("IN_APP");
    }

    @Test
    void courseExceptionsAreListedAndNullDeletesThem() {
        assertThat(putCourse(anaToken, course, "\"NONE\"")).hasStatus(204);
        MvcTestResult r = api.get(anaToken, PREFS);
        assertThat(r).bodyJson().extractingPath("$.courses[0].courseId").isEqualTo(course.toString());
        assertThat(r).bodyJson().extractingPath("$.courses[0].mode").isEqualTo("NONE");

        assertThat(putCourse(anaToken, course, "null")).hasStatus(204);
        assertThat(api.get(anaToken, PREFS)).bodyJson().extractingPath("$.courses.length()").isEqualTo(0);
    }

    @Test
    void invalidTargetsAreRejected() {
        assertThat(putType(anaToken, "system.test", "\"NONE\"")).hasStatus(404);
        assertThat(putType(anaToken, "no.existe", "\"NONE\"")).hasStatus(404);
        assertThat(putType(anaToken, TestNotificationTypes.MUST, "\"NONE\"")).hasStatus(422);
        assertThat(putCourse(anaToken, UUID.randomUUID(), "\"NONE\"")).hasStatus(404);
    }

    @Test
    void preferencesAreOnlyTheCallers() {
        putType(anaToken, BELL, "\"NONE\"");
        UUID beto = UUID.fromString(api.createUser(admin, "beto"));
        assertThat(beto).isNotNull();
        assertThat(modeOf(api.login("beto", "ClaveUser123"), BELL)).isEqualTo("IN_APP");
    }

    @Test
    void simultaneousDuplicatePutsNeverFailWithA5xx() throws Exception {
        int threads = 8;
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Future<Integer>> results = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                String mode = i % 2 == 0 ? "\"NONE\"" : "\"ALL\"";
                results.add(pool.submit(() -> {
                    start.await();
                    return putType(anaToken, BELL, mode).getResponse().getStatus();
                }));
            }
            start.countDown();
            for (Future<Integer> status : results) assertThat(status.get()).isEqualTo(204);
        } finally {
            pool.shutdownNow();
        }
        assertThat(modeOf(anaToken, BELL)).isIn("NONE", "ALL");
        Integer rows = TenantContext.runAs(t.tenantId(), () -> new TransactionTemplate(txm).execute(s ->
                jdbc.queryForObject("SELECT count(*) FROM notification_preference WHERE user_id = ? AND type = ?", Integer.class, ana, BELL)));
        assertThat(rows).isEqualTo(1);
    }

    @Test
    void platformAccountsAreForbiddenOnPreferencesAndTest() {
        String root = platformToken();
        String host = "aulasvirtuales.cloud";
        assertThat(mvc.get().uri(PREFS).header("Host", host).header("Authorization", "Bearer " + root).exchange()).hasStatus(403);
        assertThat(mvc.put().uri(PREFS + "/types/" + BELL).header("Host", host).header("Authorization", "Bearer " + root)
                .contentType(MediaType.APPLICATION_JSON).content("{\"mode\":\"NONE\"}").exchange()).hasStatus(403);
        assertThat(mvc.put().uri(PREFS + "/courses/" + course).header("Host", host).header("Authorization", "Bearer " + root)
                .contentType(MediaType.APPLICATION_JSON).content("{\"mode\":\"NONE\"}").exchange()).hasStatus(403);
        assertThat(mvc.post().uri(BASE + "/test").header("Host", host).header("Authorization", "Bearer " + root).exchange()).hasStatus(403);
    }

    @Test
    void testNoticeNeedsTheSettingsCapability() {
        assertThat(api.post(anaToken, BASE + "/test", "")).hasStatus(403);
    }

    @Test
    void testNoticeReachesTheAdminInTheirLanguageEvenIfMutedAndWithoutActor() {
        TenantContext.runAs(t.tenantId(), () -> accounts.update(t.adminUserId(), "Admin Prueba", "en", null, null, null));
        String enAdmin = api.login(t.adminEmail(), t.adminPassword());
        putCourse(enAdmin, course, "\"NONE\"");
        // aunque alguien silenciara el tipo por otra vía (la API lo rechaza), por ser obligatorio el aviso llega
        TenantContext.runAs(t.tenantId(), () -> prefs.setType(t.adminUserId(), "system.test", NotificationMode.NONE));

        assertThat(api.post(enAdmin, BASE + "/test", "")).hasStatus(204);

        MvcTestResult list = api.get(enAdmin, BASE);
        assertThat(list).bodyJson().extractingPath("$.items[0].type").isEqualTo("system.test");
        assertThat(list).bodyJson().extractingPath("$.items[0].link").isEqualTo("/profile/notifications");
        assertThat(list).bodyJson().extractingPath("$.items[0].body").isEqualTo("Hello Admin Prueba, this is a test notification from the platform.");
        assertThat(mail.sent()).hasSize(1);
        EmailMessage sent = mail.sent().getFirst();
        assertThat(sent.to()).isEqualTo(t.adminEmail());
        assertThat(sent.subject()).isEqualTo("Test notification");
        assertThat(sent.body()).startsWith("Hello Admin Prueba");
    }

    @Test
    void testNoticeInSpanishForASpanishAdmin() {
        assertThat(api.post(admin, BASE + "/test", "")).hasStatus(204);
        assertThat(mail.sent()).hasSize(1);
        assertThat(mail.sent().getFirst().subject()).isEqualTo("Aviso de prueba");
        assertThat(api.get(admin, BASE)).bodyJson().extractingPath("$.items[0].title").isEqualTo("Aviso de prueba");
    }

    @Test
    void testNoticeWithAVeryLongDisplayNameClampsTheNameInsteadOfFailing() {
        String longName = "N".repeat(300);
        TenantContext.runAs(t.tenantId(), () -> accounts.update(t.adminUserId(), longName, null, null, null, null));

        assertThat(api.post(admin, BASE + "/test", "")).hasStatus(204);

        assertThat(api.get(admin, BASE)).bodyJson().extractingPath("$.items[0].type").isEqualTo("system.test");
        assertThat(mail.sent()).hasSize(1);
        String body = mail.sent().getFirst().body();
        assertThat(body).contains("N".repeat(200)).doesNotContain("N".repeat(201));
    }
}
