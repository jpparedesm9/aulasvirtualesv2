package cloud.aulasvirtuales.lms.storage.internal.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import cloud.aulasvirtuales.lms.storage.ExtraCorsOrigins;
import cloud.aulasvirtuales.lms.storage.internal.BucketCorsPreparer;
import cloud.aulasvirtuales.lms.storage.internal.S3Clients;
import cloud.aulasvirtuales.lms.storage.internal.StorageConfigProvider;
import cloud.aulasvirtuales.lms.storage.internal.StorageConnectionTester;
import cloud.aulasvirtuales.lms.storage.internal.StorageProperties;
import cloud.aulasvirtuales.lms.storage.internal.StorageService;
import cloud.aulasvirtuales.lms.support.TenantDomainTestData;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import com.jayway.jsonpath.JsonPath;
import java.net.URI;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.mockito.ArgumentCaptor;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.PutBucketCorsRequest;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

class PlatformStorageControllerTest extends AbstractIntegrationTest {

    static final String BASE = "/api/platform/settings/storage";
    static final String HOST = "aulasvirtuales.cloud";

    @Autowired MockMvcTester mvc;
    @Autowired PlatformSettings settings;
    @Autowired StorageConfigProvider config;
    @Autowired DataSource dataSource;
    @Autowired TestFixtures fixtures;
    @Autowired StorageConnectionTester tester;
    @Autowired ExtraCorsOrigins extraOrigins;

    String root;
    UUID rootId;

    @BeforeEach
    void login() throws Exception {
        root = token(HOST, "root@aulasvirtuales.cloud", "RootPassw0rd!");
        rootId = JdbcClient.create(dataSource).sql("select id from platform_user where lower(email) = 'root@aulasvirtuales.cloud'").query(UUID.class).single();
    }

    @AfterEach
    void restoreEnvironmentConfiguration() {
        for (String k : SettingKeys.STORAGE) settings.clear(rootId, k);
    }

    private String token(String host, String login, String password) throws Exception {
        return JsonPath.read(mvc.post().uri("/api/auth/login").header("Host", host).contentType(MediaType.APPLICATION_JSON)
                .content("{\"login\":\"%s\",\"password\":\"%s\"}".formatted(login, password)).exchange().getResponse().getContentAsString(), "$.accessToken");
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
                .content("{\"bucket\":\"aulas-test\",\"accessKey\":\"AKIA1234567890\",\"secretKey\":\"topsecret-abc-123\"}"))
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
    void invalidValuesAreRejected() {
        assertThat(mvc.put().uri(BASE).header("Host", HOST).header("Authorization", "Bearer " + root).contentType(MediaType.APPLICATION_JSON)
                .content("{\"endpoint\":\"ftp://nope\"}")).hasStatus(422);
    }


    @Test
    void testEndpointFailsForAWrongSecretWithoutLeakingIt() {
        assertThat(mvc.post().uri(BASE + "/test").header("Host", HOST).header("Authorization", "Bearer " + root).contentType(MediaType.APPLICATION_JSON)
                .content("{\"secretKey\":\"wrong-secret-value\"}")).hasStatusOk()
                .bodyJson().extractingPath("$.ok").isEqualTo(false);
        assertThat(mvc.post().uri(BASE + "/test").header("Host", HOST).header("Authorization", "Bearer " + root).contentType(MediaType.APPLICATION_JSON)
                .content("{\"secretKey\":\"wrong-secret-value\"}")).bodyText().doesNotContain("wrong-secret-value");
    }

    @Test
    void testIsAuditedWithoutValues() {
        mvc.post().uri(BASE + "/test").header("Host", HOST).header("Authorization", "Bearer " + root).contentType(MediaType.APPLICATION_JSON)
                .content("{\"secretKey\":\"wrong-secret-value\"}").exchange();
        assertThat(settings.recentAudit(10)).anySatisfy(a -> {
            assertThat(a.action()).isEqualTo("storage.test");
            assertThat(a.detail()).contains("ok=false").doesNotContain("wrong-secret-value");
        });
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
        long before = settings.recentAudit(200).stream().filter(a -> "storage.test".equals(a.action())).count();
        for (String body : new String[] {"{\"endpoint\":\"http://postgres:5432\"}", "{\"endpoint\":\"http://169.254.169.254\"}",
                "{\"endpoint\":\"https://user:pw@example.com\"}"}) {
            assertThat(mvc.post().uri(BASE + "/test").header("Host", HOST).header("Authorization", "Bearer " + root)
                    .contentType(MediaType.APPLICATION_JSON).content(body)).hasStatus(422);
        }
        assertThat(settings.recentAudit(200).stream().filter(a -> "storage.test".equals(a.action())).count()).isEqualTo(before);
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
        PlatformStorageController controller = new PlatformStorageController(settings, cfg, tester,
                new StorageService(cfg, clients, new BucketCorsPreparer(), HOST), extraOrigins);
        SecurityContextHolder.getContext().setAuthentication(new TestingAuthenticationToken(
                new AuthenticatedPrincipal(rootId, null, AuthenticatedPrincipal.Kind.PLATFORM, "es"), null));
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
