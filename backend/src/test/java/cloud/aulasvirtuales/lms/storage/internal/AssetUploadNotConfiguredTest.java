package cloud.aulasvirtuales.lms.storage.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

class AssetUploadNotConfiguredTest extends AbstractIntegrationTest {

    /** @TestPropertySource no sirve aquí: el @DynamicPropertySource de AbstractIntegrationTest tiene prioridad. Se sustituye el proveedor por uno «sin configurar». */
    @TestConfiguration
    static class Unconfigured {
        @Bean
        @Primary
        StorageConfigProvider unconfiguredStorage(StorageProperties env, PlatformSettings settings) {
            return new StorageConfigProvider(env, settings) {
                @Override
                public StorageProperties current() {
                    return new StorageProperties("", "us-east-1", "aulas", "", "", true, "", 10_485_760L, true);
                }
            };
        }
    }

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;
    @Autowired cloud.aulasvirtuales.lms.storage.internal.repo.AssetRepository assetRepo;

    @Test
    void uploadRequestReturns503WithAClearCodeWhenStorageIsNotConfigured() throws Exception {
        TestFixtures.ProvisionedTenant t = fixtures.provision("nos3");
        String admin = JsonPath.read(mvc.post().uri("/api/auth/login").header("Host", t.host()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"login\":\"%s\",\"password\":\"%s\"}".formatted(t.adminEmail(), t.adminPassword())).exchange()
                .getResponse().getContentAsString(), "$.accessToken");

        long before = cloud.aulasvirtuales.lms.shared.tenant.TenantContext.runAs(t.tenantId(), () -> assetRepo.count());

        assertThat(mvc.post().uri("/api/tenant/assets/uploads").header("Host", t.host()).header("Authorization", "Bearer " + admin)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"filename\":\"a.png\",\"contentType\":\"image/png\",\"sizeBytes\":10,\"visibility\":\"PUBLIC\"}"))
                .hasStatus(503).bodyJson().extractingPath("$.code").isEqualTo("STORAGE_NOT_CONFIGURED");

        assertThat(cloud.aulasvirtuales.lms.shared.tenant.TenantContext.runAs(t.tenantId(), () -> assetRepo.count())).isEqualTo(before);
    }
}
