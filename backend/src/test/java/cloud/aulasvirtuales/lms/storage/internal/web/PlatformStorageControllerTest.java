package cloud.aulasvirtuales.lms.storage.internal.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.i18n.Messages;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import cloud.aulasvirtuales.lms.storage.ExtraCorsOrigins;
import cloud.aulasvirtuales.lms.storage.Storage;
import cloud.aulasvirtuales.lms.storage.internal.BucketCorsPreparer;
import cloud.aulasvirtuales.lms.storage.internal.S3Clients;
import cloud.aulasvirtuales.lms.storage.internal.StorageConfigProvider;
import cloud.aulasvirtuales.lms.storage.internal.StorageProbe;
import cloud.aulasvirtuales.lms.storage.internal.StorageProbe.Outcome;
import cloud.aulasvirtuales.lms.storage.internal.StorageProbe.ProbeResult;
import cloud.aulasvirtuales.lms.storage.internal.StorageProbe.StepResult;
import cloud.aulasvirtuales.lms.storage.internal.StorageProperties;
import cloud.aulasvirtuales.lms.storage.internal.StorageService;
import cloud.aulasvirtuales.lms.storage.internal.web.StorageSettingsDtos.StorageUpdate;
import cloud.aulasvirtuales.lms.support.MinioSupport;
import cloud.aulasvirtuales.lms.support.TenantDomainTestData;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import com.jayway.jsonpath.JsonPath;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Request;
import software.amazon.awssdk.services.s3.model.PutBucketCorsRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

/**
 * Class: PlatformStorageControllerTest
 *
 * The platform storage screen's API. The capability probe is a mock here (its own behaviour is pinned by
 * {@code StorageProbeMinioTest}), except in the test that saves against MinIO with the real probe.
 */
class PlatformStorageControllerTest extends AbstractIntegrationTest {

    static final String BASE = "/api/platform/settings/storage";
    static final String HOST = "aulasvirtuales.cloud";
    static final String CONFIGURED = "{\"endpoint\":\"https://acct.storage.invalid\",\"bucket\":\"aulas-test\","
            + "\"accessKey\":\"AKIA1234567890\",\"secretKey\":\"topsecret-abc-123\"}";

    @Autowired MockMvcTester mvc;
    @Autowired PlatformSettings settings;
    @Autowired StorageConfigProvider config;
    @Autowired DataSource dataSource;
    @Autowired TestFixtures fixtures;
    @Autowired ExtraCorsOrigins extraOrigins;
    @Autowired Storage storage;
    @Autowired Messages messages;
    @MockitoBean StorageProbe probe;

    String root;
    UUID rootId;

    @BeforeEach
    void login() throws Exception {
        root = token(HOST, "root@aulasvirtuales.cloud", "RootPassw0rd!");
        rootId = JdbcClient.create(dataSource).sql("select id from platform_user where lower(email) = 'root@aulasvirtuales.cloud'").query(UUID.class).single();
        when(probe.probe(any())).thenReturn(passing(true));
    }

    @AfterEach
    void restoreEnvironmentConfiguration() {
        for (String k : SettingKeys.STORAGE) settings.clear(rootId, k);
    }

    private String token(String host, String login, String password) throws Exception {
        return JsonPath.read(mvc.post().uri("/api/auth/login").header("Host", host).contentType(MediaType.APPLICATION_JSON)
                .content("{\"login\":\"%s\",\"password\":\"%s\"}".formatted(login, password)).exchange().getResponse().getContentAsString(), "$.accessToken");
    }

    private static ProbeResult passing(boolean conditionalPut) {
        List<StepResult> steps = List.of(
                new StepResult("roundtrip", true, Outcome.OK, null, 3), new StepResult("range", true, Outcome.OK, null, 1),
                new StepResult("list-delete", true, Outcome.OK, null, 2), new StepResult("multipart", true, Outcome.OK, null, 9),
                new StepResult("presigned", true, Outcome.OK, null, 4),
                new StepResult("conditional-put", false, conditionalPut ? Outcome.OK : Outcome.UNSUPPORTED, conditionalPut ? null : "HTTP 501 NotImplemented", 2),
                new StepResult("copy", false, Outcome.OK, null, 1), new StepResult("cors", false, Outcome.OK, null, 1));
        return new ProbeResult(true, conditionalPut, steps, 23);
    }

    private static ProbeResult failingAt(String step, String message) {
        return new ProbeResult(false, false, List.of(new StepResult("roundtrip", true, Outcome.OK, null, 3),
                new StepResult(step, true, Outcome.FAILED, message, 7)), 10);
    }

    private long auditCount(String action) {
        return settings.recentAudit(200).stream().filter(a -> action.equals(a.action())).count();
    }

    private void asRoot() {
        SecurityContextHolder.getContext().setAuthentication(new TestingAuthenticationToken(
                new AuthenticatedPrincipal(rootId, null, AuthenticatedPrincipal.Kind.PLATFORM, "es"), null));
    }

    @Test
    void rejectsAnonymousAndTenantAdmins() throws Exception {
        assertThat(mvc.get().uri(BASE).header("Host", HOST)).hasStatus(401);
        TestFixtures.ProvisionedTenant t = fixtures.provision("stor");
        String tenantAdmin = token(t.host(), t.adminEmail(), t.adminPassword());
        assertThat(mvc.get().uri(BASE).header("Host", t.host()).header("Authorization", "Bearer " + tenantAdmin)).hasStatus(403);
    }

    @Test
    void secretsNeverLeaveTheApi() {
        assertThat(mvc.put().uri(BASE).header("Host", HOST).header("Authorization", "Bearer " + root).contentType(MediaType.APPLICATION_JSON)
                .content(CONFIGURED))
                .hasStatusOk().bodyText().doesNotContain("topsecret-abc-123").doesNotContain("AKIA1234567890");

        assertThat(mvc.get().uri(BASE).header("Host", HOST).header("Authorization", "Bearer " + root)).hasStatusOk().bodyJson()
                .extractingPath("$.fields[?(@.key=='storage.r2.secret_key')].last4").asArray().containsExactly("-123");
    }

    @Test
    void updateChangesTheEffectiveConfiguration() {
        assertThat(mvc.put().uri(BASE).header("Host", HOST).header("Authorization", "Bearer " + root).contentType(MediaType.APPLICATION_JSON)
                .content("{\"bucket\":\"other-bucket\"}")).hasStatusOk();
        assertThat(config.current().bucket()).isEqualTo("other-bucket");
    }

    @Test
    void invalidValuesAreRejectedBeforeProbing() {
        for (String body : new String[] {"{\"endpoint\":\"ftp://nope\",\"accessKey\":\"AKIA1234567890\"}", "{\"pathStyle\":\"yes\"}",
                "{\"endpoint\":\"http://169.254.169.254\",\"accessKey\":\"AKIA1234567890\"}"}) {
            assertThat(mvc.put().uri(BASE).header("Host", HOST).header("Authorization", "Bearer " + root).contentType(MediaType.APPLICATION_JSON)
                    .content(body)).hasStatus(422);
        }
        verify(probe, never()).probe(any());
    }

    @Test
    void saveRunsTheProbeAndStoresTheDetectedConditionalPut() {
        when(probe.probe(any())).thenReturn(passing(false));
        assertThat(mvc.put().uri(BASE).header("Host", HOST).header("Authorization", "Bearer " + root).contentType(MediaType.APPLICATION_JSON)
                .content(CONFIGURED)).hasStatusOk();
        verify(probe).probe(any());
        assertThat(settings.fresh().values()).containsEntry(SettingKeys.STORAGE_CONDITIONAL_PUT, "off");
        assertThat(config.current().conditionalPut()).isFalse();

        when(probe.probe(any())).thenReturn(passing(true));
        assertThat(mvc.put().uri(BASE).header("Host", HOST).header("Authorization", "Bearer " + root).contentType(MediaType.APPLICATION_JSON)
                .content(CONFIGURED)).hasStatusOk();
        assertThat(settings.fresh().values()).containsEntry(SettingKeys.STORAGE_CONDITIONAL_PUT, "on");
        assertThat(config.current().conditionalPut()).isTrue();
    }

    @Test
    void saveIsRejectedWhenARequiredStepFails() {
        when(probe.probe(any())).thenReturn(failingAt("multipart", "HTTP 501 NotImplemented"));
        long updates = auditCount("setting.update");

        assertThat(mvc.put().uri(BASE).header("Host", HOST).header("Authorization", "Bearer " + root).contentType(MediaType.APPLICATION_JSON)
                .content(CONFIGURED)).hasStatus(422).bodyJson()
                .satisfies(json -> {
                    assertThat(json).extractingPath("$.code").isEqualTo("VALIDATION");
                    assertThat(json).extractingPath("$.step").isEqualTo("multipart");
                    assertThat(json).extractingPath("$").asMap().doesNotContainKey("reason");
                });
        assertThat(mvc.put().uri(BASE).header("Host", HOST).header("Authorization", "Bearer " + root).contentType(MediaType.APPLICATION_JSON)
                .content(CONFIGURED)).bodyText().doesNotContain("topsecret-abc-123").doesNotContain("AKIA1234567890");

        assertThat(settings.fresh().values().keySet()).doesNotContainAnyElementsOf(SettingKeys.STORAGE);
        assertThat(config.current().isConfigured()).isFalse();
        assertThat(auditCount("setting.update")).isEqualTo(updates);
    }

    @Test
    void saveProbesTheProposedConfigurationNotTheStoredOne() {
        settings.update(rootId, Map.of(SettingKeys.STORAGE_ENDPOINT, "https://stored.storage.invalid",
                SettingKeys.STORAGE_ACCESS_KEY, "AKIASTORED0001", SettingKeys.STORAGE_SECRET_KEY, "stored-secret-123",
                SettingKeys.STORAGE_PATH_STYLE, "on"));

        assertThat(mvc.put().uri(BASE).header("Host", HOST).header("Authorization", "Bearer " + root).contentType(MediaType.APPLICATION_JSON)
                .content("{\"endpoint\":\"https://proposed.storage.invalid\",\"pathStyle\":\"off\",\"secretKey\":\"\"}")).hasStatusOk();

        ArgumentCaptor<StorageProperties> c = ArgumentCaptor.forClass(StorageProperties.class);
        verify(probe).probe(c.capture());
        assertThat(c.getValue().endpoint()).isEqualTo("https://proposed.storage.invalid");
        assertThat(c.getValue().pathStyle()).isFalse();
        assertThat(c.getValue().accessKey()).isEqualTo("AKIASTORED0001");
        assertThat(c.getValue().secretKey()).isEqualTo("stored-secret-123");   // blank secret = keep the stored one
        assertThat(config.current().pathStyle()).isFalse();
        assertThat(config.current().endpoint()).isEqualTo("https://proposed.storage.invalid");
    }

    @Test
    void blankingTheStoredEndpointSavesWithoutProbingWhenNothingElsePointsAnywhere() {
        settings.update(rootId, Map.of(SettingKeys.STORAGE_ENDPOINT, "https://stored.storage.invalid",
                SettingKeys.STORAGE_BUCKET, "stored-bucket"));
        assertThat(config.current().isConfigured()).isTrue();   // env has no endpoint and no access key

        assertThat(mvc.put().uri(BASE).header("Host", HOST).header("Authorization", "Bearer " + root).contentType(MediaType.APPLICATION_JSON)
                .content("{\"endpoint\":\"\"}")).hasStatusOk();
        verify(probe, never()).probe(any());
        assertThat(config.current().isConfigured()).isFalse();
        assertThat(settings.fresh().values()).doesNotContainKey(SettingKeys.STORAGE_ENDPOINT);
    }

    @Test
    void blankingTheEndpointOfAStoredConnectionWithKeysSavesWithoutProbing() {
        settings.update(rootId, Map.of(SettingKeys.STORAGE_ENDPOINT, "https://stored.storage.invalid",
                SettingKeys.STORAGE_ACCESS_KEY, "AKIASTORED0001", SettingKeys.STORAGE_SECRET_KEY, "stored-secret-123",
                SettingKeys.STORAGE_CONDITIONAL_PUT, "off"));
        long updates = auditCount("setting.update");

        assertThat(mvc.put().uri(BASE).header("Host", HOST).header("Authorization", "Bearer " + root).contentType(MediaType.APPLICATION_JSON)
                .content("{\"endpoint\":\"\"}")).hasStatusOk();

        verify(probe, never()).probe(any());
        assertThat(auditCount("setting.update")).isEqualTo(updates + 1);
        assertThat(settings.recentAudit(10)).filteredOn(a -> "setting.update".equals(a.action())).first()
                .satisfies(a -> assertThat(a.detail()).contains(SettingKeys.STORAGE_ENDPOINT).contains(SettingKeys.STORAGE_CONDITIONAL_PUT));
        assertThat(settings.fresh().values()).doesNotContainKeys(SettingKeys.STORAGE_ENDPOINT, SettingKeys.STORAGE_CONDITIONAL_PUT)
                .containsKeys(SettingKeys.STORAGE_ACCESS_KEY, SettingKeys.STORAGE_SECRET_KEY);   // secrets cannot be blanked by a save
        assertThat(config.current().endpoint()).isEmpty();
        assertThat(config.current().conditionalPut()).isTrue();   // environment default again
        assertThat(config.current().isConfigured()).isFalse();   // stored keys alone point nowhere
        assertThat(mvc.get().uri(BASE).header("Host", HOST).header("Authorization", "Bearer " + root)).hasStatusOk().bodyJson()
                .extractingPath("$.configured").isEqualTo(false);
    }

    @Test
    void testEndpointWithABlankedEndpointProbesAnEndpointlessProposal() {
        settings.update(rootId, Map.of(SettingKeys.STORAGE_ENDPOINT, "https://stored.storage.invalid",
                SettingKeys.STORAGE_ACCESS_KEY, "AKIASTORED0001", SettingKeys.STORAGE_SECRET_KEY, "stored-secret-123"));
        when(probe.probe(any())).thenReturn(new ProbeResult(false, false,
                List.of(new StepResult("roundtrip", true, Outcome.FAILED, "Falta el endpoint, el bucket o las credenciales", 0)), 0));

        assertThat(mvc.post().uri(BASE + "/test").header("Host", HOST).header("Authorization", "Bearer " + root).contentType(MediaType.APPLICATION_JSON)
                .content("{\"endpoint\":\"\"}")).hasStatusOk().bodyJson().satisfies(json -> {
                    assertThat(json).extractingPath("$.ok").isEqualTo(false);
                    assertThat(json).extractingPath("$.steps[0].step").isEqualTo("roundtrip");
                    assertThat(json).extractingPath("$.steps[0].outcome").isEqualTo("FAILED");
                });
        ArgumentCaptor<StorageProperties> c = ArgumentCaptor.forClass(StorageProperties.class);
        verify(probe).probe(c.capture());
        assertThat(c.getValue().endpoint()).isEmpty();   // the real probe refuses it without a network call (StorageProbeMinioTest)
        assertThat(c.getValue().accessKey()).isEqualTo("AKIASTORED0001");
    }

    @Test
    void blankingTheBucketProbesTheEnvironmentBucketNotTheStoredOne() {
        String envBucket = config.current().bucket();
        settings.update(rootId, Map.of(SettingKeys.STORAGE_ENDPOINT, "https://stored.storage.invalid",
                SettingKeys.STORAGE_BUCKET, "stored-bucket", SettingKeys.STORAGE_ACCESS_KEY, "AKIASTORED0001",
                SettingKeys.STORAGE_SECRET_KEY, "stored-secret-123"));

        assertThat(mvc.put().uri(BASE).header("Host", HOST).header("Authorization", "Bearer " + root).contentType(MediaType.APPLICATION_JSON)
                .content("{\"bucket\":\"\"}")).hasStatusOk();
        ArgumentCaptor<StorageProperties> c = ArgumentCaptor.forClass(StorageProperties.class);
        verify(probe).probe(c.capture());
        assertThat(c.getValue().bucket()).isEqualTo(envBucket).isNotEqualTo("stored-bucket");
        assertThat(config.current().bucket()).isEqualTo(envBucket);
    }

    @Test
    void aBlankSecretInTheBodyProbesTheStoredSecret() {
        settings.update(rootId, Map.of(SettingKeys.STORAGE_ENDPOINT, "https://stored.storage.invalid",
                SettingKeys.STORAGE_ACCESS_KEY, "AKIASTORED0001", SettingKeys.STORAGE_SECRET_KEY, "stored-secret-123"));

        assertThat(mvc.put().uri(BASE).header("Host", HOST).header("Authorization", "Bearer " + root).contentType(MediaType.APPLICATION_JSON)
                .content("{\"secretKey\":\"\",\"region\":\"auto\"}")).hasStatusOk();
        ArgumentCaptor<StorageProperties> c = ArgumentCaptor.forClass(StorageProperties.class);
        verify(probe).probe(c.capture());
        assertThat(c.getValue().secretKey()).isEqualTo("stored-secret-123");
        assertThat(c.getValue().region()).isEqualTo("auto");
    }

    @Test
    void testEndpointProbesTheSameConfigurationTheSaveWouldLeave() {
        String envBucket = config.current().bucket();
        settings.update(rootId, Map.of(SettingKeys.STORAGE_ENDPOINT, "https://stored.storage.invalid",
                SettingKeys.STORAGE_BUCKET, "stored-bucket", SettingKeys.STORAGE_ACCESS_KEY, "AKIASTORED0001",
                SettingKeys.STORAGE_SECRET_KEY, "stored-secret-123"));

        mvc.post().uri(BASE + "/test").header("Host", HOST).header("Authorization", "Bearer " + root).contentType(MediaType.APPLICATION_JSON)
                .content("{\"bucket\":\"\",\"secretKey\":\"\",\"pathStyle\":\"off\"}").exchange();
        ArgumentCaptor<StorageProperties> c = ArgumentCaptor.forClass(StorageProperties.class);
        verify(probe).probe(c.capture());
        assertThat(c.getValue().bucket()).isEqualTo(envBucket);
        assertThat(c.getValue().secretKey()).isEqualTo("stored-secret-123");
        assertThat(c.getValue().endpoint()).isEqualTo("https://stored.storage.invalid");
        assertThat(c.getValue().pathStyle()).isFalse();
        assertThat(config.current().bucket()).isEqualTo("stored-bucket");   // nothing saved
    }

    @Test
    void blankingTheConfigurationSkipsTheProbe() {
        assertThat(mvc.put().uri(BASE).header("Host", HOST).header("Authorization", "Bearer " + root).contentType(MediaType.APPLICATION_JSON)
                .content("{\"endpoint\":\"\",\"accessKey\":\"\",\"secretKey\":\"\",\"bucket\":\"aulas-blank\",\"pathStyle\":\"\"}")).hasStatusOk();
        verify(probe, never()).probe(any());
        assertThat(config.current().isConfigured()).isFalse();
        assertThat(config.current().bucket()).isEqualTo("aulas-blank");
        assertThat(settings.fresh().values()).doesNotContainKey(SettingKeys.STORAGE_CONDITIONAL_PUT);
    }

    @Test
    void testEndpointReturnsTheProbeResultAndAuditsOkAndElapsedOnly() {
        when(probe.probe(any())).thenReturn(new ProbeResult(false, false,
                List.of(new StepResult("roundtrip", true, Outcome.FAILED, "HTTP 403 SignatureDoesNotMatch", 12)), 1234));

        assertThat(mvc.post().uri(BASE + "/test").header("Host", HOST).header("Authorization", "Bearer " + root).contentType(MediaType.APPLICATION_JSON)
                .content("{\"secretKey\":\"wrong-secret-value\"}")).hasStatusOk().bodyJson().satisfies(json -> {
                    assertThat(json).extractingPath("$").asMap().containsOnlyKeys("ok", "conditionalPut", "steps", "elapsedMs");
                    assertThat(json).extractingPath("$.ok").isEqualTo(false);
                    assertThat(json).extractingPath("$.conditionalPut").isEqualTo(false);
                    assertThat(json).extractingPath("$.elapsedMs").isEqualTo(1234);
                    assertThat(json).extractingPath("$.steps[0]").asMap()
                            .containsOnlyKeys("step", "required", "outcome", "message", "elapsedMs")
                            .containsEntry("step", "roundtrip").containsEntry("required", true).containsEntry("outcome", "FAILED")
                            .containsEntry("message", "HTTP 403 SignatureDoesNotMatch").containsEntry("elapsedMs", 12);
                });

        assertThat(settings.recentAudit(10)).filteredOn(a -> "storage.test".equals(a.action())).first().satisfies(a ->
                assertThat(a.detail()).isEqualTo("ok=false step=roundtrip ms=1234"));

        when(probe.probe(any())).thenReturn(passing(true));
        mvc.post().uri(BASE + "/test").header("Host", HOST).header("Authorization", "Bearer " + root).exchange();
        assertThat(settings.recentAudit(10)).filteredOn(a -> "storage.test".equals(a.action())).first().satisfies(a ->
                assertThat(a.detail()).isEqualTo("ok=true ms=23"));
    }

    @Test
    void testEndpointDoesNotPersistTheProposedConfiguration() {
        String bucket = config.current().bucket();
        String secret = config.current().secretKey();
        mvc.post().uri(BASE + "/test").header("Host", HOST).header("Authorization", "Bearer " + root).contentType(MediaType.APPLICATION_JSON)
                .content("{\"bucket\":\"other-bucket-x\",\"secretKey\":\"proposed-secret-123\"}").exchange();
        assertThat(config.current().bucket()).isEqualTo(bucket);
        assertThat(config.current().secretKey()).isEqualTo(secret);
    }

    @Test
    void testEndpointRejectsUnsafeProposedValuesWithoutTouchingS3() {
        long before = auditCount("storage.test");
        for (String body : new String[] {"{\"endpoint\":\"http://postgres:5432\"}", "{\"endpoint\":\"http://169.254.169.254\"}",
                "{\"endpoint\":\"https://user:pw@example.com\"}"}) {
            assertThat(mvc.post().uri(BASE + "/test").header("Host", HOST).header("Authorization", "Bearer " + root)
                    .contentType(MediaType.APPLICATION_JSON).content(body)).hasStatus(422);
        }
        assertThat(auditCount("storage.test")).isEqualTo(before);
        verify(probe, never()).probe(any());
    }

    @Test
    void savingAgainstAStoreThatFailsTheRealProbeStoresNothing() {
        StorageProperties minio = MinioSupport.start();
        StorageConfigProvider cfg = mock(StorageConfigProvider.class);
        when(cfg.current()).thenReturn(minio);   // the configuration in force, which must survive the rejected saves
        PlatformStorageController controller = new PlatformStorageController(settings, cfg, new StorageProbe(), storage, extraOrigins);
        long updates = auditCount("setting.update");
        asRoot();
        try {
            Map<StorageUpdate, StorageProperties> cases = Map.of(
                    new StorageUpdate(null, null, null, null, "wrong-secret-0000", null, null),
                    new StorageProperties(minio.endpoint(), minio.region(), minio.bucket(), minio.accessKey(), "wrong-secret-0000", true, "", 1, true),
                    new StorageUpdate(null, null, "no-such-bucket-ctl", null, null, null, null),
                    new StorageProperties(minio.endpoint(), minio.region(), "no-such-bucket-ctl", minio.accessKey(), minio.secretKey(), true, "", 1, true));
            for (Map.Entry<StorageUpdate, StorageProperties> c : cases.entrySet()) {
                StorageUpdate body = c.getKey();
                when(cfg.preview(body.toValues())).thenReturn(c.getValue());   // what the save would leave in force
                DomainException e = catchThrowableOfType(DomainException.class, () -> controller.update(body));
                assertThat(e.code()).isEqualTo(ErrorCode.VALIDATION);
                assertThat(e.properties()).containsEntry("step", "roundtrip");
                assertThat(e.properties()).containsOnlyKeys("step");
                assertThat(e.properties().values() + " " + List.of(e.args())).doesNotContain("wrong-secret-0000")
                        .doesNotContain(minio.secretKey()).doesNotContain(minio.accessKey()).doesNotContain("X-Amz-");
            }
        } finally {
            SecurityContextHolder.clearContext();
        }
        assertThat(settings.fresh().values().keySet()).doesNotContainAnyElementsOf(SettingKeys.STORAGE);
        assertThat(auditCount("setting.update")).isEqualTo(updates);
        try (S3Clients.Holder h = S3Clients.build(minio)) {
            assertThat(h.s3().listObjectsV2(ListObjectsV2Request.builder().bucket(minio.bucket()).prefix("_platform_healthcheck/").build()).contents())
                    .isEmpty();
        }
    }

    @Test
    void prepareBucketFromStorageScreenKeepsCustomDomains() {
        String custom = TenantDomainTestData.randomHost("prep");
        String pending = TenantDomainTestData.randomHost("prep-pend");
        TenantDomainTestData domains = new TenantDomainTestData(dataSource);
        UUID t = fixtures.provision("stprep").tenantId();
        domains.insert(t, custom, "CUSTOM", "VERIFIED");
        domains.insert(t, pending, "CUSTOM", "PENDING");
        S3Client s3 = mock(S3Client.class);
        StorageProperties props = new StorageProperties("https://r2.example", "auto", "aulas-test", "AK", "SK", true, "", 1024, true);
        StorageConfigProvider cfg = mock(StorageConfigProvider.class);
        when(cfg.current()).thenReturn(props);
        S3Clients clients = mock(S3Clients.class);
        when(clients.requireConfigured()).thenReturn(new S3Clients.Holder(props, s3, mock(S3Presigner.class)));
        PlatformStorageController controller = new PlatformStorageController(settings, cfg, probe,
                new StorageService(cfg, clients, new BucketCorsPreparer(), HOST), extraOrigins);
        asRoot();
        try {
            assertThat(controller.prepare()).containsEntry("cors", "specific");
        } finally {
            SecurityContextHolder.clearContext();
            domains.deleteAll();
        }

        ArgumentCaptor<PutBucketCorsRequest> c = ArgumentCaptor.forClass(PutBucketCorsRequest.class);
        verify(s3).putBucketCors(c.capture());
        assertThat(c.getValue().corsConfiguration().corsRules().getFirst().allowedOrigins())
                .startsWith("https://aulasvirtuales.cloud", "https://*.aulasvirtuales.cloud").contains("https://" + custom)
                .doesNotContain("https://" + pending);
        assertThat(settings.recentAudit(10)).anyMatch(a -> "storage.prepare_bucket".equals(a.action()) && "cors=specific".equals(a.detail()));
    }

    /**
     * A refusal from the provider reaches the operator with its HTTP status. The generic validation text hid a 403 from a key
     * whose policy did not allow configuring the bucket's CORS (seen against OVH on 2026-12-08).
     */
    @Test
    void prepareFailureTellsTheProviderStatus() {
        S3Client s3 = mock(S3Client.class);
        when(s3.putBucketCors(any(PutBucketCorsRequest.class)))
                .thenThrow(S3Exception.builder().statusCode(403).message("Access Denied.").build());
        StorageProperties props = new StorageProperties("https://s3.example", "bhs", "aulas-test", "AK", "SK", true, "", 1024, true);
        StorageConfigProvider cfg = mock(StorageConfigProvider.class);
        when(cfg.current()).thenReturn(props);
        S3Clients clients = mock(S3Clients.class);
        when(clients.requireConfigured()).thenReturn(new S3Clients.Holder(props, s3, mock(S3Presigner.class)));
        PlatformStorageController controller = new PlatformStorageController(settings, cfg, probe,
                new StorageService(cfg, clients, new BucketCorsPreparer(), HOST), extraOrigins);
        asRoot();
        try {
            DomainException e = catchThrowableOfType(DomainException.class, controller::prepare);
            assertThat(e.code()).isEqualTo(ErrorCode.VALIDATION);
            assertThat(messages.get(e.messageKey(), e.args())).contains("CORS").contains("http=403");
        } finally {
            SecurityContextHolder.clearContext();
        }
        assertThat(settings.recentAudit(10)).anyMatch(a -> "storage.prepare_bucket".equals(a.action()) && "failed http=403".equals(a.detail()));
    }

    @Test
    void prepareWithoutStorageConfiguredIsRejected() {
        assertThat(mvc.post().uri(BASE + "/prepare").header("Host", HOST).header("Authorization", "Bearer " + root)).hasStatus(503);
    }

    @Test
    void undecryptableSecretNeitherBreaksTenantPagesNorThePortal() {
        TestFixtures.ProvisionedTenant t = fixtures.provision("brk");
        byte[] other = new byte[32];
        java.util.Arrays.fill(other, (byte) 'q');
        byte[] foreign = cloud.aulasvirtuales.lms.settings.internal.SettingsCipher.of(other).encrypt(SettingKeys.STORAGE_SECRET_KEY, "old-secret-value");
        JdbcClient jdbc = JdbcClient.create(dataSource);
        jdbc.sql("insert into platform_setting(key, value_cipher) values (:k, :c)").param("k", SettingKeys.STORAGE_SECRET_KEY).param("c", foreign).update();
        jdbc.sql("update platform_setting_version set version = version + 1 where id = 1").update();

        assertThat(mvc.get().uri("/api/public/tenant").header("Host", t.host())).hasStatusOk();
        assertThat(mvc.get().uri(BASE).header("Host", HOST).header("Authorization", "Bearer " + root)).hasStatusOk()
                .bodyJson().extractingPath("$.fields[?(@.key=='storage.r2.secret_key')].set").asArray().containsExactly(true);
    }
}
