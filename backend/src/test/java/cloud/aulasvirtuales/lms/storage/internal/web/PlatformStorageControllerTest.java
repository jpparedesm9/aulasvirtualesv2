package cloud.aulasvirtuales.lms.storage.internal.web;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.storage.internal.StorageConfigProvider;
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
import org.springframework.test.web.servlet.assertj.MockMvcTester;

class PlatformStorageControllerTest extends AbstractIntegrationTest {

    static final String BASE = "/api/platform/settings/storage";
    static final String HOST = "aulasvirtuales.cloud";

    @Autowired MockMvcTester mvc;
    @Autowired PlatformSettings settings;
    @Autowired StorageConfigProvider config;
    @Autowired DataSource dataSource;
    @Autowired TestFixtures fixtures;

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
    void testEndpointSucceedsAgainstTheConfiguredStore() {
        assertThat(mvc.post().uri(BASE + "/test").header("Host", HOST).header("Authorization", "Bearer " + root)).hasStatusOk()
                .bodyJson().extractingPath("$.ok").isEqualTo(true);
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
    void originsListTheStorageOrigin() {
        String host = URI.create(config.current().endpoint()).getHost();
        assertThat(mvc.get().uri(BASE + "/origins").header("Host", HOST).header("Authorization", "Bearer " + root)).hasStatusOk()
                .bodyJson().extractingPath("$.storageOrigins").asString().contains(host);
    }

    @Test
    void prepareNeverFailsWithAServerError() {
        int status = mvc.post().uri(BASE + "/prepare").header("Host", HOST).header("Authorization", "Bearer " + root).exchange().getResponse().getStatus();
        assertThat(status).isIn(200, 422);   // MinIO puede no implementar PutBucketCors: debe ser un error de validación claro, no un 500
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
