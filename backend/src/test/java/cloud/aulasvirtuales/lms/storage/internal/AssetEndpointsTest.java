package cloud.aulasvirtuales.lms.storage.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

class AssetEndpointsTest extends AbstractIntegrationTest {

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

    @Test
    void publicTenantDoesNotFailWhenStorageIsNotConfigured() {
        TestFixtures.ProvisionedTenant t = fixtures.provision("noS3");
        assertThat(mvc.get().uri("/api/public/tenant").header("Host", t.host())).hasStatusOk()
                .bodyJson().extractingPath("$.storage.uploadOrigin").isEqualTo("");
    }
}
