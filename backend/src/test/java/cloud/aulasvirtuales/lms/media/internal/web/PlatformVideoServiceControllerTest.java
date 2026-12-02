package cloud.aulasvirtuales.lms.media.internal.web;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.support.BunnyTestSettings;
import cloud.aulasvirtuales.lms.support.FakeVideoService;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TenantDomainTestData;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import cloud.aulasvirtuales.lms.support.VideoServiceTestSettings;
import com.jayway.jsonpath.JsonPath;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.transaction.support.TransactionTemplate;

class PlatformVideoServiceControllerTest extends AbstractIntegrationTest {

    static final String BASE = "/api/platform/settings/video-service";
    static final String HOST = "aulasvirtuales.cloud";
    static final String WILDCARD = "https://*.aulasvirtuales.cloud";
    static final String OTHER_PROJECT = "prj_01J9ZX4Y7Q8R2K5M3N6P0T1V2X";

    @Autowired MockMvcTester mvc;
    @Autowired PlatformSettings settings;
    @Autowired DataSource dataSource;
    @Autowired TestFixtures fixtures;

    static int ipSeq;

    String root;
    String ip;
    TestFixtures.ProvisionedTenant withVideo;
    UUID rootId;
    FakeVideoService fake = FakeVideoService.get();

    @BeforeEach
    void login() throws Exception {
        fake.reset();
        // un contador de límite de ritmo por test: los tests comparten JVM y minuto
        ip = "198.51.100." + (++ipSeq % 250 + 1);
        root = JsonPath.read(mvc.post().uri("/api/auth/login").header("Host", HOST).contentType(MediaType.APPLICATION_JSON)
                .content("{\"login\":\"root@aulasvirtuales.cloud\",\"password\":\"RootPassw0rd!\"}").exchange().getResponse().getContentAsString(),
                "$.accessToken");
        rootId = BunnyTestSettings.rootId(dataSource);
    }

    @AfterEach
    void clear() {
        VideoServiceTestSettings.clear(settings, rootId);
        if (withVideo != null) {
            JdbcTemplate jdbc = new JdbcTemplate(dataSource);
            new TransactionTemplate(new JdbcTransactionManager(dataSource)).executeWithoutResult(s -> {
                jdbc.queryForObject("SELECT set_config('app.tenant_id', ?, true)", String.class, withVideo.tenantId().toString());
                jdbc.update("DELETE FROM media_video WHERE tenant_id = ? AND provider = 'VIDEO_SERVICE'", withVideo.tenantId());
            });
            withVideo = null;
        }
    }

    MvcTestResult get() { return mvc.get().uri(BASE).header("Host", HOST).header("Authorization", "Bearer " + root).exchange(); }

    MvcTestResult send(String method, String uri, String json) { return send(method, uri, json, ip); }

    MvcTestResult send(String method, String uri, String json, String forwardedFor) {
        var req = method.equals("PUT") ? mvc.put().uri(uri) : mvc.post().uri(uri);
        req = req.header("Host", HOST).header("Authorization", "Bearer " + root);
        req = req.header("X-Forwarded-For", forwardedFor);
        return req.contentType(MediaType.APPLICATION_JSON).content(json).exchange();
    }

    String all() { return all(FakeVideoService.PROJECT_ID, FakeVideoService.API_KEY); }

    String all(String project, String apiKey) {
        return ("{\"apiBaseUrl\":\"%s\",\"deliveryBaseUrl\":\"%s/delivery\",\"projectId\":\"%s\",\"apiKey\":\"%s\","
                + "\"playbackSecret\":\"%s\",\"webhookSecret\":\"%s\"}")
                .formatted(fake.baseUrl(), fake.baseUrl(), project, apiKey, FakeVideoService.PLAYBACK_SECRET, FakeVideoService.WEBHOOK_SECRET);
    }

    void insertVideoServiceVideo(TestFixtures.ProvisionedTenant t) {
        withVideo = t;
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        new TransactionTemplate(new JdbcTransactionManager(dataSource)).executeWithoutResult(s -> {
            jdbc.queryForObject("SELECT set_config('app.tenant_id', ?, true)", String.class, t.tenantId().toString());
            jdbc.update("INSERT INTO media_video(id, tenant_id, provider, external_id, title, status, declared_size_bytes) "
                    + "VALUES (?, ?, 'VIDEO_SERVICE', 'vid_00000000000000000000000000', 'V', 'CREATED', 10)", UUID.randomUUID(), t.tenantId());
        });
    }

    @Test
    void onlyPlatformAdmins() {
        assertThat(mvc.get().uri(BASE).header("Host", HOST)).hasStatus(401);
        TestFixtures.ProvisionedTenant t = fixtures.provision("vsc");
        TenantApi api = new TenantApi(mvc, t.host());
        String admin = api.login(t.adminEmail(), t.adminPassword());
        assertThat(api.get(admin, BASE)).hasStatus(403);
    }

    @Test
    void startsUnconfiguredWithTheWebhookUrl() {
        var r = get();
        assertThat(r).hasStatusOk().bodyJson().extractingPath("$.configured").isEqualTo(false);
        assertThat(r).bodyJson().extractingPath("$.webhookUrl").isEqualTo("https://api.aulasvirtuales.cloud/api/webhooks/video-service");
        assertThat(r).bodyJson().extractingPath("$.fields.length()").isEqualTo(9);
    }

    @Test
    void getMasksSecretsAndShowsOnlyTheirLastFourCharacters() throws Exception {
        var r = send("PUT", BASE, all());
        assertThat(r).hasStatusOk().bodyJson().extractingPath("$.configured").isEqualTo(true);
        assertThat(r).bodyJson().extractingPath("$.playbackReady").isEqualTo(true);
        assertThat(r).bodyJson().extractingPath("$.webhookReady").isEqualTo(true);
        assertThat(r).bodyJson().extractingPath("$.deliveryOrigin").isEqualTo(fake.baseUrl());
        var g = get();
        assertThat(g).bodyJson().extractingPath("$.fields[?(@.key=='media.videoservice.api_key')].value").isEqualTo(java.util.Arrays.asList((Object) null));
        assertThat(g).bodyJson().extractingPath("$.fields[?(@.key=='media.videoservice.api_key')].last4").isEqualTo(List.of("AAAA"));
        String body = g.getResponse().getContentAsString();
        assertThat(body).doesNotContain(FakeVideoService.API_KEY).doesNotContain(FakeVideoService.PLAYBACK_SECRET)
                .doesNotContain(FakeVideoService.WEBHOOK_SECRET);
        assertThat(send("PUT", BASE, "{\"projectId\":\"abc\"}")).hasStatus(422);
        assertThat(send("PUT", BASE, "{\"apiBaseUrl\":\"http://evil.example\"}")).hasStatus(422);
        assertThat(send("PUT", BASE, "{\"analysis\":\"maybe\"}")).hasStatus(422);
    }

    @Test
    void partialUpdatesKeepSecretsAndBlankNonSecretsAreCleared() {
        send("PUT", BASE, all());
        var kept = send("PUT", BASE, "{\"apiKey\":\"\"}");
        assertThat(kept).hasStatusOk().bodyJson().extractingPath("$.fields[?(@.key=='media.videoservice.api_key')].last4").isEqualTo(List.of("AAAA"));
        assertThat(send("PUT", BASE, "{\"projectId\":\"\"}")).hasStatusOk().bodyJson().extractingPath("$.configured").isEqualTo(false);
    }

    @Test
    void changingTheProjectWhileVideoServiceVideosExistIsRejected() {
        assertThat(send("PUT", BASE, all())).hasStatusOk();
        insertVideoServiceVideo(fixtures.provision("vsprj"));
        var other = send("PUT", BASE, "{\"projectId\":\"" + OTHER_PROJECT + "\"}");
        assertThat(other).hasStatus(422).bodyJson().extractingPath("$.code").isEqualTo("VALIDATION");
        assertThat(other).bodyJson().extractingPath("$.detail").asString().contains("proyecto").contains("vídeos");
        assertThat(get()).bodyJson().extractingPath("$.fields[?(@.key=='media.videoservice.project_id')].value")
                .isEqualTo(List.of(FakeVideoService.PROJECT_ID));
        // dejarlo en blanco tampoco: el proyecto original no se podría restaurar
        assertThat(send("PUT", BASE, "{\"projectId\":\"\"}")).hasStatus(422).bodyJson().extractingPath("$.code").isEqualTo("VALIDATION");
        assertThat(get()).bodyJson().extractingPath("$.fields[?(@.key=='media.videoservice.project_id')].value")
                .isEqualTo(List.of(FakeVideoService.PROJECT_ID));
        // la misma sí; y cambiar la clave API no bloquea
        assertThat(send("PUT", BASE, "{\"projectId\":\"" + FakeVideoService.PROJECT_ID + "\"}")).hasStatusOk();
        assertThat(send("PUT", BASE, "{\"apiKey\":\"vp_otra_clave_distinta_BBBBBBBBBBBB\"}")).hasStatusOk();
    }

    @Test
    void blankingTheProjectWithoutVideosIsAllowed() {
        assertThat(send("PUT", BASE, all())).hasStatusOk();
        assertThat(send("PUT", BASE, "{\"projectId\":\"\"}")).hasStatusOk().bodyJson().extractingPath("$.configured").isEqualTo(false);
    }

    @Test
    void changingTheProjectWithoutVideosIsAllowed() {
        assertThat(send("PUT", BASE, all())).hasStatusOk();
        assertThat(send("PUT", BASE, "{\"projectId\":\"" + OTHER_PROJECT + "\"}")).hasStatusOk();
    }

    @Test
    void testConnectionWalksAuthAndDeliveryAndIsAudited() {
        var ok = send("POST", BASE + "/test", all());
        assertThat(ok).hasStatusOk().bodyJson().extractingPath("$.ok").isEqualTo(true);
        assertThat(ok).bodyJson().extractingPath("$.step").isEqualTo("delivery");
        assertThat(fake.count("GET", "/v1/allowed-origins")).isEqualTo(1);
        assertThat(fake.count("HEAD", "/delivery/assets/player.js")).isEqualTo(1);
        assertThat(fake.count("GET", "/v1/storage-profiles")).isZero();   // sin perfil configurado no se consulta
        assertThat(settings.recentAudit(10)).anyMatch(e -> "videoservice.test".equals(e.action()) && e.detail().contains("ok=true"));
    }

    @Test
    void testConnectionReportsTheFailingStepWithoutLeakingSecrets() throws Exception {
        fake.failWith("GET", "/v1/allowed-origins", 401, "UNAUTHORIZED");
        var bad = send("POST", BASE + "/test", all());
        assertThat(bad).hasStatusOk().bodyJson().extractingPath("$.ok").isEqualTo(false);
        assertThat(bad).bodyJson().extractingPath("$.step").isEqualTo("auth");
        assertThat(bad.getResponse().getContentAsString()).doesNotContain(FakeVideoService.API_KEY).doesNotContain(fake.baseUrl());
        assertThat(settings.recentAudit(10)).anyMatch(e -> "videoservice.test".equals(e.action()) && e.detail().contains("step=auth"));
        assertThat(settings.recentAudit(10)).noneMatch(e -> e.detail() != null && e.detail().contains(FakeVideoService.API_KEY));
    }

    @Test
    void testConnectionChecksTheProfileOnlyWhenOneIsGiven() {
        String withProfile = all().replace("}", ",\"profile\":\"r2-test\"}");
        assertThat(send("POST", BASE + "/test", withProfile)).hasStatusOk().bodyJson().extractingPath("$.ok").isEqualTo(true);
        assertThat(fake.count("GET", "/v1/storage-profiles")).isEqualTo(1);
        var missing = send("POST", BASE + "/test", all().replace("}", ",\"profile\":\"no-existe\"}"));
        assertThat(missing).hasStatusOk().bodyJson().extractingPath("$.step").isEqualTo("profile");
        assertThat(missing).bodyJson().extractingPath("$.ok").isEqualTo(false);
    }

    @Test
    void testConnectionFailsAtDeliveryWhenThePlayerAssetIsMissing() {
        fake.failWith("HEAD", "/delivery/assets/player.js", 404, "NOT_FOUND");
        var r = send("POST", BASE + "/test", all());
        assertThat(r).hasStatusOk().bodyJson().extractingPath("$.step").isEqualTo("delivery");
        assertThat(r).bodyJson().extractingPath("$.ok").isEqualTo(false);
    }

    @Test
    void testConnectionWithoutConfigurationStopsAtConfig() {
        assertThat(send("POST", BASE + "/test", "{}")).hasStatusOk().bodyJson().extractingPath("$.step").isEqualTo("config");
    }

    @Test
    void testConnectionDoesNotPersistAndUsesProposedOverSaved() throws Exception {
        assertThat(send("POST", BASE + "/test", all())).hasStatusOk().bodyJson().extractingPath("$.ok").isEqualTo(true);
        assertThat(get()).bodyJson().extractingPath("$.configured").isEqualTo(false);
        VideoServiceTestSettings.configure(settings, rootId, fake.baseUrl());
        assertThat(send("POST", BASE + "/test", "{}")).hasStatusOk().bodyJson().extractingPath("$.ok").isEqualTo(true);
        var bad = send("POST", BASE + "/test", "{\"apiKey\":\"vp_clave_equivocada_CCCCCCCCCCCCCC\"}");
        assertThat(bad).bodyJson().extractingPath("$.ok").isEqualTo(false);
        assertThat(bad.getResponse().getContentAsString()).doesNotContain("vp_clave_equivocada");
        assertThat(send("POST", BASE + "/test", "{\"apiKey\":\"\"}")).bodyJson().extractingPath("$.ok").isEqualTo(true);
    }

    @Test
    void testConnectionRejectsInvalidValues() {
        assertThat(send("POST", BASE + "/test", "{\"projectId\":\"abc\"}")).hasStatus(422);
    }

    @Test
    void syncOriginsReturnsTheServiceOriginsAndIsRateLimited() {
        VideoServiceTestSettings.configure(settings, rootId, fake.baseUrl());
        // otras clases pueden dejar dominios propios verificados en la BD compartida: se compara con la lista deseada, no con una fija
        var r = send("POST", BASE + "/sync-origins", "", "203.0.113.20");
        assertThat(r).hasStatusOk().bodyJson().extractingPath("$.origins[0]").isEqualTo(WILDCARD);
        assertThat(r).bodyJson().extractingPath("$.origins").isEqualTo(fake.origins());
        assertThat(r).bodyJson().extractingPath("$.changed").isEqualTo(true);
        assertThat(r).bodyJson().extractingPath("$.max").isEqualTo(50);
        assertThat(r).bodyJson().extractingPath("$.overflow").isEqualTo(false);
        var again = send("POST", BASE + "/sync-origins", "", "203.0.113.20");
        assertThat(again).hasStatusOk().bodyJson().extractingPath("$.changed").isEqualTo(false);
        assertThat(fake.count("PUT", "/v1/allowed-origins")).isEqualTo(1);
        assertThat(settings.recentAudit(10)).anyMatch(e -> "videoservice.origins.sync".equals(e.action()) && e.detail().contains("changed=false"));
    }

    /** The video service turned off in ComputeHub is named for the platform admin, not reported as a generic provider failure. */
    @Test
    void syncOriginsNamesAServiceTurnedOffInComputeHub() {
        VideoServiceTestSettings.configure(settings, rootId, fake.baseUrl());
        fake.failWith("GET", "/v1/allowed-origins", 403, "SERVICE_DISABLED");
        assertThat(send("POST", BASE + "/sync-origins", "", "203.0.113.22")).hasStatus(503)
                .bodyJson().extractingPath("$.code").isEqualTo("VIDEO_SERVICE_DISABLED");
    }

    @Test
    void syncOriginsWithoutConfigurationIsRejected() {
        assertThat(send("POST", BASE + "/sync-origins", "", "203.0.113.21")).hasStatus(409);
        assertThat(fake.count("GET", "/v1/allowed-origins")).isZero();
    }

    @Test
    void putAfterSettingsUpdate() {
        var r = send("PUT", BASE, all());
        assertThat(r).hasStatusOk();
        assertThat(fake.count("PUT", "/v1/allowed-origins")).isEqualTo(1);
        assertThat(r).bodyJson().extractingPath("$.desiredOrigins[0]").isEqualTo(WILDCARD);
        assertThat(r).bodyJson().extractingPath("$.desiredOrigins").isEqualTo(fake.origins());
        assertThat(r).bodyJson().extractingPath("$.origins.known").isEqualTo(true);
        assertThat(r).bodyJson().extractingPath("$.origins.failed").isEqualTo(false);
        assertThat(r).bodyJson().extractingPath("$.origins.count").isEqualTo(fake.origins().size());
        assertThat(r).bodyJson().extractingPath("$.origins.max").isEqualTo(50);
        assertThat(r).bodyJson().extractingPath("$.origins.overflow").isEqualTo(false);
        assertThat(r).bodyJson().extractingPath("$.origins.syncedAt").isNotNull();
        assertThat(r).bodyJson().extractingPath("$.corsRuleJson").asString().contains("\"https://aulasvirtuales.cloud\"")
                .contains("\"" + WILDCARD + "\"").contains("\"AllowedMethods\":[\"PUT\",\"GET\",\"HEAD\"]");
        // un PUT que deja el servicio sin configurar no sincroniza
        assertThat(send("PUT", BASE, "{\"projectId\":\"\"}")).hasStatusOk();
        assertThat(fake.count("GET", "/v1/allowed-origins")).isEqualTo(1);
    }

    @Test
    void getShowsOverflowFromTheDatabaseWithoutAnySync() {
        TenantDomainTestData domains = new TenantDomainTestData(dataSource);
        try {
            UUID t = fixtures.provision("vsovg").tenantId();
            for (int i = 0; i < 51; i++) domains.insert(t, TenantDomainTestData.randomHost("g" + i), "CUSTOM", "VERIFIED");
            var r = get();   // sin configurar el servicio ni sincronizar: el desbordamiento sale de la BD
            assertThat(r).hasStatusOk().bodyJson().extractingPath("$.desiredOverflow").isEqualTo(true);
            assertThat(r).bodyJson().extractingPath("$.desiredTotal").asNumber().satisfies(n -> assertThat(n.intValue()).isGreaterThanOrEqualTo(52));
            assertThat(r).bodyJson().extractingPath("$.desiredOrigins.length()").isEqualTo(50);
            assertThat(fake.count("GET", "/v1/allowed-origins")).isZero();
            assertThat(fake.count("PUT", "/v1/allowed-origins")).isZero();
        } finally {
            domains.deleteAll();
        }
        assertThat(get()).bodyJson().extractingPath("$.desiredOverflow").isEqualTo(false);
    }

    @Test
    void aFailingSyncDoesNotFailTheSettingsSave() {
        fake.failWith("PUT", "/v1/allowed-origins", 500, "INTERNAL");
        var r = send("PUT", BASE, all());
        assertThat(r).hasStatusOk().bodyJson().extractingPath("$.configured").isEqualTo(true);
        assertThat(r).bodyJson().extractingPath("$.origins.known").isEqualTo(true);
        assertThat(r).bodyJson().extractingPath("$.origins.failed").isEqualTo(true);
        assertThat(get()).bodyJson().extractingPath("$.fields[?(@.key=='media.videoservice.project_id')].value")
                .isEqualTo(List.of(FakeVideoService.PROJECT_ID));
    }

    /** El error.message del cuerpo (o el de la IOException) puede llevar hosts internos: el log solo lleva estado y código. */
    @Test
    void aFailingSyncAfterSaveLogsOnlyStatusAndCode() {
        fake.respondRaw("GET", "/v1/allowed-origins", 503,
                "{\"error\":{\"code\":\"UNAVAILABLE\",\"message\":\"upstream video-api.interno.example:8443 caído\"}}");
        Logger logger = (Logger) LoggerFactory.getLogger(PlatformVideoServiceController.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            assertThat(send("PUT", BASE, all())).hasStatusOk().bodyJson().extractingPath("$.origins.failed").isEqualTo(true);
        } finally {
            logger.detachAppender(appender);
        }
        assertThat(appender.list).isNotEmpty().allSatisfy(e -> {
            assertThat(e.getFormattedMessage()).contains("503 UNAVAILABLE").doesNotContain("interno").doesNotContain(fake.baseUrl());
            assertThat(e.getThrowableProxy()).isNull();
        });
    }

    @Test
    void testAndSyncAreLimitedToTenPerMinute() {
        for (int i = 0; i < 10; i++) assertThat(send("POST", BASE + "/test", "{}", "203.0.113.10")).hasStatusOk();
        assertThat(send("POST", BASE + "/test", "{}", "203.0.113.10")).hasStatus(429);
        VideoServiceTestSettings.configure(settings, rootId, fake.baseUrl());
        for (int i = 0; i < 10; i++) assertThat(send("POST", BASE + "/sync-origins", "", "203.0.113.11")).hasStatusOk();
        assertThat(send("POST", BASE + "/sync-origins", "", "203.0.113.11")).hasStatus(429);
    }
}
