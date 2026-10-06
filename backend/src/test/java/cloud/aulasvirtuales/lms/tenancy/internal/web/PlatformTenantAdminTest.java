package cloud.aulasvirtuales.lms.tenancy.internal.web;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

class PlatformTenantAdminTest extends AbstractIntegrationTest {

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;

    String root;

    @BeforeEach
    void loginRoot() throws Exception {
        root = JsonPath.read(mvc.post().uri("/api/auth/login").header("Host", "aulasvirtuales.cloud").contentType(MediaType.APPLICATION_JSON)
                .content("{\"login\":\"root@aulasvirtuales.cloud\",\"password\":\"RootPassw0rd!\"}").exchange()
                .getResponse().getContentAsString(), "$.accessToken");
    }

    @Test
    void platformListsSuspendsAndReactivatesTenants() {
        TestFixtures.ProvisionedTenant t = fixtures.provision("plat");
        assertThat(mvc.get().uri("/api/platform/tenants").header("Host", "aulasvirtuales.cloud").header("Authorization", "Bearer " + root))
                .hasStatusOk().bodyJson().extractingPath("$.content[*].slug").asArray().contains(t.slug());

        assertThat(mvc.post().uri("/api/platform/tenants/" + t.tenantId() + "/suspend").header("Host", "aulasvirtuales.cloud")
                .header("Authorization", "Bearer " + root)).hasStatusOk().bodyJson().extractingPath("$.status").isEqualTo("SUSPENDED");
        assertThat(mvc.get().uri("/api/public/tenant").header("Host", t.host())).hasStatus(404);

        assertThat(mvc.post().uri("/api/platform/tenants/" + t.tenantId() + "/activate").header("Host", "aulasvirtuales.cloud")
                .header("Authorization", "Bearer " + root)).hasStatusOk();
        assertThat(mvc.get().uri("/api/public/tenant").header("Host", t.host())).hasStatusOk();
    }

    @Test
    void platformCanCreateTenantDirectly() {
        String slug = "pc-" + System.nanoTime() % 1_000_000;
        assertThat(mvc.post().uri("/api/platform/tenants").header("Host", "aulasvirtuales.cloud").header("Authorization", "Bearer " + root)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"institutionName\":\"Directo\",\"slug\":\"%s\",\"adminEmail\":\"a@%s.test\",\"adminPassword\":\"ClaveAdmin123\",\"adminDisplayName\":\"A\"}"
                        .formatted(slug, slug))).hasStatus(201);
    }

    @Test
    void platformEndpointsRejectAnonymous() {
        assertThat(mvc.get().uri("/api/platform/tenants").header("Host", "aulasvirtuales.cloud")).hasStatus(401);
    }

    @Test
    void tenantAdminCannotUsePlatformEndpoints() throws Exception {
        TestFixtures.ProvisionedTenant t = fixtures.provision("plat-x");
        String tenantAdmin = JsonPath.read(mvc.post().uri("/api/auth/login").header("Host", t.host()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"login\":\"%s\",\"password\":\"%s\"}".formatted(t.adminEmail(), t.adminPassword())).exchange()
                .getResponse().getContentAsString(), "$.accessToken");
        assertThat(mvc.get().uri("/api/platform/tenants").header("Host", t.host()).header("Authorization", "Bearer " + tenantAdmin))
                .hasStatus(403);
        assertThat(mvc.post().uri("/api/platform/tenants/" + t.tenantId() + "/suspend").header("Host", t.host())
                .header("Authorization", "Bearer " + tenantAdmin)).hasStatus(403);
    }

    @Test
    void paginationParametersAreClamped() {
        assertThat(mvc.get().uri("/api/platform/tenants?page=-3&size=0").header("Host", "aulasvirtuales.cloud")
                .header("Authorization", "Bearer " + root)).hasStatusOk().bodyJson().extractingPath("$.page").isEqualTo(0);
    }
}
