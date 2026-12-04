package cloud.aulasvirtuales.lms.media.internal.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.media.internal.videoservice.VideoServiceConnector;
import com.kiwikoders.video.VideoServiceException;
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
        // one rate limit counter per test: the tests share JVM and minute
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

    String all() { return all(FakeVideoService.API_KEY); }

    String all(String apiKey) {
        return "{\"apiBaseUrl\":\"%s\",\"apiKey\":\"%s\"}".formatted(fake.baseUrl(), apiKey);
    }

    MvcTestResult disconnect() {
        return mvc.delete().uri(BASE + "/connection").header("Host", HOST).header("Authorization", "Bearer " + root).exchange();
    }

    String stored(String key) { return settings.fresh().values().get("media.videoservice." + key); }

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
        assertThat(r).bodyJson().extractingPath("$.fields.length()").isEqualTo(11);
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
        assertThat(send("PUT", BASE, "{\"apiBaseUrl\":\"http://evil.example\"}")).hasStatus(422);
        assertThat(send("PUT", BASE, "{\"analysis\":\"maybe\"}")).hasStatus(422);
    }

    @Test
    void savingOnlyTheKeyStoresEverythingTheServiceGives() {
        var r = send("PUT", BASE, all());
        assertThat(r).hasStatusOk().bodyJson().extractingPath("$.projectId").isEqualTo(FakeVideoService.PROJECT_ID);
        assertThat(r).bodyJson().extractingPath("$.deliveryBaseUrl").isEqualTo(fake.baseUrl() + "/delivery");
        assertThat(r).bodyJson().extractingPath("$.webhookRegistered").isEqualTo(true);
        assertThat(stored("playback_secret")).isEqualTo(FakeVideoService.PLAYBACK_SECRET);
        assertThat(stored("webhook_secret")).isEqualTo(FakeVideoService.WEBHOOK_SECRET);
        assertThat(stored("secrets_version")).isEqualTo("a".repeat(64));
        assertThat(fake.webhookUrl()).isEqualTo("https://api.aulasvirtuales.cloud/api/webhooks/video-service");
    }

    @Test
    void aFailingConnectionSavesNothing() {
        fake.failWith("POST", "/v1/integration/connect", 500, "INTERNAL");
        assertThat(send("PUT", BASE, all())).hasStatus(422).bodyJson().extractingPath("$.detail").asString().contains("HTTP 500");
        assertThat(get()).bodyJson().extractingPath("$.configured").isEqualTo(false);
        assertThat(stored("api_key")).isNull();
    }

    @Test
    void aGatewayWithoutTheRouteSavesNothing() {
        fake.failWith("GET", "/v1/integration", 404, "NOT_FOUND");
        assertThat(send("PUT", BASE, all())).hasStatus(422);
        assertThat(stored("api_key")).isNull();
    }

    @Test
    void aRejectedWebhookUrlStillConnects() {
        fake.rejectWebhookUrl();
        var r = send("PUT", BASE, all());
        assertThat(r).hasStatusOk().bodyJson().extractingPath("$.configured").isEqualTo(true);
        assertThat(r).bodyJson().extractingPath("$.webhookRegistered").isEqualTo(false);
    }

    @Test
    void advancedOptionsAreSavedWithTheGatewayDown() {
        assertThat(send("PUT", BASE, all())).hasStatusOk();
        fake.failWith("GET", "/v1/integration", 503, "UNAVAILABLE");
        assertThat(send("PUT", BASE, "{\"analysis\":\"off\",\"apiKey\":\"\"}")).hasStatusOk();
        assertThat(stored("analysis")).isEqualTo("off");
        assertThat(stored("api_key")).isEqualTo(FakeVideoService.API_KEY);
    }

    @Test
    void aTypedProjectIdChangesNothing() {
        assertThat(send("PUT", BASE, all())).hasStatusOk();
        send("PUT", BASE, "{\"projectId\":\"" + OTHER_PROJECT + "\"}");
        assertThat(stored("project_id")).isEqualTo(FakeVideoService.PROJECT_ID);
    }

    @Test
    void aKeyOfAnotherProjectIsRejectedWhileVideosExist() {
        assertThat(send("PUT", BASE, all())).hasStatusOk();
        insertVideoServiceVideo(fixtures.provision("vsprj"));
        // another form of the same URL forces a reconnect without changing the key
        String reconnect = "{\"apiBaseUrl\":\"" + fake.baseUrl() + "/\"}";
        assertThat(send("PUT", BASE, reconnect)).hasStatusOk();   // same project: allowed
        fake.setProjectId(OTHER_PROJECT);
        long connects = fake.count("POST", "/v1/integration/connect");
        var other = send("PUT", BASE, "{\"apiBaseUrl\":\"" + fake.baseUrl() + "\"}");
        assertThat(other).hasStatus(422).bodyJson().extractingPath("$.detail").asString().contains("proyecto").contains("vídeos");
        assertThat(fake.count("POST", "/v1/integration/connect")).isEqualTo(connects);
        assertThat(stored("project_id")).isEqualTo(FakeVideoService.PROJECT_ID);
        assertThat(disconnect()).hasStatus(422);
        assertThat(stored("api_key")).isEqualTo(FakeVideoService.API_KEY);
    }

    @Test
    void disconnectingWithoutVideosLeavesTheServiceUnconfigured() {
        assertThat(send("PUT", BASE, all())).hasStatusOk();
        assertThat(disconnect()).hasStatusOk().bodyJson().extractingPath("$.configured").isEqualTo(false);
        assertThat(stored("api_key")).isNull();
        assertThat(stored("playback_secret")).isNull();
    }

    @Autowired VideoServiceConnector connector;

    @Test
    void refreshPicksUpARotatedSecretWithoutTouchingTheWebhookUrl() {
        assertThat(send("PUT", BASE, all())).hasStatusOk();
        long connects = fake.count("POST", "/v1/integration/connect");
        connector.refresh();
        assertThat(fake.count("POST", "/v1/integration/connect")).isEqualTo(connects);
        String rotated = "f".repeat(64);
        fake.rotatePlayback(rotated);
        connector.refresh();
        assertThat(stored("playback_secret")).isEqualTo(rotated);
        assertThat(stored("secrets_version")).isEqualTo("b".repeat(64));
        assertThat(fake.requests().getLast().body()).isEqualTo("{}");
    }

    @Test
    void savingTheSameKeyAgainRegistersTheWebhook() {
        fake.rejectWebhookUrl();
        assertThat(send("PUT", BASE, all())).hasStatusOk().bodyJson().extractingPath("$.webhookRegistered").isEqualTo(false);
        long connects = fake.count("POST", "/v1/integration/connect");
        send("PUT", BASE, all());
        assertThat(fake.count("POST", "/v1/integration/connect")).isGreaterThan(connects);
    }

    @Test
    void refreshReportsAWebhookTakenByAnotherInstallation() {
        assertThat(send("PUT", BASE, all())).hasStatusOk().bodyJson().extractingPath("$.webhookRegistered").isEqualTo(true);
        fake.setWebhookUrl("https://staging.example.com/api/webhooks/video-service");
        long connects = fake.count("POST", "/v1/integration/connect");
        connector.refresh();
        assertThat(get()).bodyJson().extractingPath("$.webhookRegistered").isEqualTo(false);
        fake.setWebhookUrl("https://api.aulasvirtuales.cloud/api/webhooks/video-service");
        connector.refresh();
        assertThat(get()).bodyJson().extractingPath("$.webhookRegistered").isEqualTo(true);
        assertThat(fake.count("POST", "/v1/integration/connect")).isEqualTo(connects);
    }

    @Test
    void connectingWithoutAKeyIsRejected() {
        var r = send("PUT", BASE, "{\"apiBaseUrl\":\"" + fake.baseUrl() + "\"}");
        assertThat(r).hasStatus(422).bodyJson().extractingPath("$.detail").asString().contains("clave");
    }

    @Test
    void refreshStoresTheVersionOfAnExistingInstallation() {
        VideoServiceTestSettings.configure(settings, rootId, fake.baseUrl());
        connector.refresh();
        assertThat(stored("secrets_version")).isEqualTo("a".repeat(64));
        assertThat(stored("playback_secret")).isEqualTo(FakeVideoService.PLAYBACK_SECRET);
    }

    @Test
    void refreshNeverChangesTheProjectAndSurvivesAnOutage() {
        assertThat(send("PUT", BASE, all())).hasStatusOk();
        fake.rotatePlayback("f".repeat(64));
        fake.setProjectId(OTHER_PROJECT);
        connector.refresh();
        assertThat(stored("playback_secret")).isEqualTo(FakeVideoService.PLAYBACK_SECRET);
        fake.setProjectId(FakeVideoService.PROJECT_ID);
        fake.failWith("GET", "/v1/integration", 503, "UNAVAILABLE");
        assertThatThrownBy(connector::refresh).isInstanceOf(VideoServiceException.class);
        assertThat(stored("playback_secret")).isEqualTo(FakeVideoService.PLAYBACK_SECRET);
    }

    @Test
    void testConnectionWalksAuthAndDeliveryAndIsAudited() {
        var ok = send("POST", BASE + "/test", all());
        assertThat(ok).hasStatusOk().bodyJson().extractingPath("$.ok").isEqualTo(true);
        assertThat(ok).bodyJson().extractingPath("$.step").isEqualTo("delivery");
        assertThat(fake.count("GET", "/v1/integration")).isEqualTo(1);
        assertThat(fake.count("HEAD", "/delivery/assets/player.js")).isEqualTo(1);
        assertThat(fake.count("GET", "/v1/storage-profiles")).isZero();   // without a configured profile it is not queried
        assertThat(settings.recentAudit(10)).anyMatch(e -> "videoservice.test".equals(e.action()) && e.detail().contains("ok=true"));
    }

    @Test
    void testConnectionReportsTheFailingStepWithoutLeakingSecrets() throws Exception {
        fake.failWith("GET", "/v1/integration", 401, "UNAUTHORIZED");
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
        assertThat(send("POST", BASE + "/test", "{\"analysis\":\"maybe\"}")).hasStatus(422);
    }

    @Test
    void syncOriginsReturnsTheServiceOriginsAndIsRateLimited() {
        VideoServiceTestSettings.configure(settings, rootId, fake.baseUrl());
        // other classes may leave verified custom domains in the shared database: compare with the desired list, not with a fixed one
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
        // disconnecting does not sync
        assertThat(disconnect()).hasStatusOk();
        assertThat(fake.count("GET", "/v1/allowed-origins")).isEqualTo(1);
    }

    @Test
    void getShowsOverflowFromTheDatabaseWithoutAnySync() {
        TenantDomainTestData domains = new TenantDomainTestData(dataSource);
        try {
            UUID t = fixtures.provision("vsovg").tenantId();
            for (int i = 0; i < 51; i++) domains.insert(t, TenantDomainTestData.randomHost("g" + i), "CUSTOM", "VERIFIED");
            var r = get();   // without configuring the service or syncing: the overflow comes from the database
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

    /** The body's error.message (or the IOException's) may carry internal hosts: the log carries only status and code. */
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

    @Test
    void documentsKeyInVideoFieldIsRejectedBeforeConnect() {
        String documentsKey = "vp_test_key_docs_BBBBBBBBBBBBBBBBBBBBBBBB";
        fake.keyScope(documentsKey, FakeVideoService.PROJECT_ID, List.of("documents"));

        var r = send("PUT", BASE, all(documentsKey));

        assertThat(r).hasStatus(422).bodyJson().extractingPath("$.detail").asString().contains("no es del servicio de vídeo");
        assertThat(fake.count("POST", "/v1/integration/connect")).isZero();
        assertThat(stored("api_key")).isNull();
    }

    @Test
    void videoRefreshSkipsNullPlayback() {
        assertThat(send("PUT", BASE, all())).hasStatusOk();
        String secret = stored("playback_secret");
        fake.keyScope(FakeVideoService.API_KEY, FakeVideoService.PROJECT_ID, List.of("documents"));
        fake.rotateWebhookSecret("whsec_rotated_BBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBB");

        connector.refresh();

        assertThat(stored("playback_secret")).isEqualTo(secret);
        assertThat(stored("webhook_secret")).isEqualTo(FakeVideoService.WEBHOOK_SECRET);
    }
}
