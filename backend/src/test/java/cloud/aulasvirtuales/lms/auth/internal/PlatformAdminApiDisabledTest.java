package cloud.aulasvirtuales.lms.auth.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

@TestPropertySource(properties = "app.platform.admin-api-enabled=false")
class PlatformAdminApiDisabledTest extends AbstractIntegrationTest {

    @Autowired MockMvcTester mvc;
    @Autowired TokenService tokens;
    @Autowired TestFixtures fixtures;
    @Autowired ApplicationContext context;

    @Test
    void platformLoginIsNotFound() {
        assertThat(mvc.post().uri("/api/auth/login").header("Host", "aulasvirtuales.cloud").contentType(MediaType.APPLICATION_JSON)
                .content("{\"login\":\"root@aulasvirtuales.cloud\",\"password\":\"RootPassw0rd!\"}")).hasStatus(404);
    }

    @Test
    void platformApiIsDeniedWithoutToken() {
        assertThat(mvc.get().uri("/api/platform/tenants").header("Host", "aulasvirtuales.cloud")).hasStatus(401);
    }

    @Test
    void platformTokensAreRejected() {
        String token = tokens.issuePlatformToken(UUID.randomUUID());
        assertThat(mvc.get().uri("/api/auth/me").header("Host", "aulasvirtuales.cloud").header("Authorization", "Bearer " + token)).hasStatus(401);
        assertThat(mvc.get().uri("/api/platform/tenants").header("Host", "aulasvirtuales.cloud").header("Authorization", "Bearer " + token)).hasStatus(401);
    }

    @Test
    void materialQuotaEndpointsAreClosed() {
        assertThat(context.getBeanNamesForType(cloud.aulasvirtuales.lms.material.internal.web.PlatformQuotaController.class)).isEmpty();
        String token = tokens.issuePlatformToken(UUID.randomUUID());
        assertThat(mvc.get().uri("/api/platform/material/quota-defaults").header("Host", "aulasvirtuales.cloud").header("Authorization", "Bearer " + token)).hasStatus(401);
        assertThat(mvc.get().uri("/api/platform/tenants/" + UUID.randomUUID() + "/quota").header("Host", "aulasvirtuales.cloud").header("Authorization", "Bearer " + token)).hasStatus(401);
    }

    @Test
    void bunnySettingsEndpointsAreClosed() {
        assertThat(context.getBeanNamesForType(cloud.aulasvirtuales.lms.media.internal.web.PlatformBunnyController.class)).isEmpty();
        String token = tokens.issuePlatformToken(UUID.randomUUID());
        assertThat(mvc.get().uri("/api/platform/settings/bunny").header("Host", "aulasvirtuales.cloud").header("Authorization", "Bearer " + token)).hasStatus(401);
    }

    @Test
    void aiEndpointsAreClosed() {
        assertThat(context.getBeanNamesForType(cloud.aulasvirtuales.lms.ai.internal.web.PlatformAiSettingsController.class)).isEmpty();
        String token = tokens.issuePlatformToken(UUID.randomUUID());
        assertThat(mvc.get().uri("/api/platform/settings/ai").header("Host", "aulasvirtuales.cloud").header("Authorization", "Bearer " + token)).hasStatus(401);
        assertThat(mvc.get().uri("/api/platform/ai/models").header("Host", "aulasvirtuales.cloud").header("Authorization", "Bearer " + token)).hasStatus(401);
    }

    @Test
    void tenantFlowsKeepWorking() {
        TestFixtures.ProvisionedTenant t = fixtures.provision("flag");
        assertThat(mvc.get().uri("/api/public/tenant").header("Host", t.host())).hasStatusOk();
    }
}
