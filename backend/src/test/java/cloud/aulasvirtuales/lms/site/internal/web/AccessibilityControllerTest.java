package cloud.aulasvirtuales.lms.site.internal.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.support.BunnyTestSettings;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import com.jayway.jsonpath.JsonPath;
import java.util.Map;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/** Contacto de la declaración de accesibilidad: lo configura la plataforma y lo lee cualquier institución sin sesión. */
class AccessibilityControllerTest extends AbstractIntegrationTest {

    static final String HOST = "aulasvirtuales.cloud";
    static final String PUBLIC = "/api/public/accessibility";
    static final String PLATFORM = "/api/platform/settings/accessibility";

    @Autowired MockMvcTester mvc;
    @Autowired PlatformSettings settings;
    @Autowired DataSource dataSource;
    @Autowired TestFixtures fixtures;

    String root;

    @BeforeEach
    void login() throws Exception {
        root = JsonPath.read(mvc.post().uri("/api/auth/login").header("Host", HOST).contentType(MediaType.APPLICATION_JSON)
                .content("{\"login\":\"root@aulasvirtuales.cloud\",\"password\":\"RootPassw0rd!\"}").exchange().getResponse().getContentAsString(),
                "$.accessToken");
        settings.clear(BunnyTestSettings.rootId(dataSource), SettingKeys.ACCESSIBILITY_CONTACT_EMAIL);
    }

    @AfterEach
    void clear() {
        settings.clear(BunnyTestSettings.rootId(dataSource), SettingKeys.ACCESSIBILITY_CONTACT_EMAIL);
    }

    MvcTestResult publicGet() { return mvc.get().uri(PUBLIC).header("Host", HOST).exchange(); }

    MvcTestResult put(String json) {
        return mvc.put().uri(PLATFORM).header("Host", HOST).header("Authorization", "Bearer " + root)
                .contentType(MediaType.APPLICATION_JSON).content(json).exchange();
    }

    @Test
    void publicEndpointReturnsNullWhenUnset() {
        MvcTestResult r = publicGet();
        assertThat(r).hasStatusOk().bodyJson().extractingPath("$.contactEmail").isNull();
        assertThat(r).headers().hasValue("Cache-Control", "no-store");
    }

    @Test
    void platformAdminSetsAndClearsTheContact() {
        assertThat(put("{\"contactEmail\":\"accesibilidad@ejemplo.test\"}")).hasStatusOk()
                .bodyJson().extractingPath("$.contactEmail").isEqualTo("accesibilidad@ejemplo.test");
        assertThat(publicGet()).hasStatusOk().bodyJson().extractingPath("$.contactEmail").isEqualTo("accesibilidad@ejemplo.test");
        assertThat(mvc.get().uri(PLATFORM).header("Host", HOST).header("Authorization", "Bearer " + root).exchange())
                .hasStatusOk().bodyJson().extractingPath("$.contactEmail").isEqualTo("accesibilidad@ejemplo.test");

        assertThat(put("{\"contactEmail\":\"\"}")).hasStatusOk();
        assertThat(publicGet()).hasStatusOk().bodyJson().extractingPath("$.contactEmail").isNull();
    }

    @Test
    void rejectsSomethingThatIsNotAnEmail() {
        assertThat(put("{\"contactEmail\":\"no-es-correo\"}")).hasStatus(422);
        assertThat(publicGet()).bodyJson().extractingPath("$.contactEmail").isNull();
    }

    @Test
    void publicReadUsesTheCachedSnapshotAndNeverReloadsEverySetting() {
        PlatformSettings mocked = mock(PlatformSettings.class);
        when(mocked.snapshot()).thenReturn(new PlatformSettings.Snapshot(1, Map.of(SettingKeys.ACCESSIBILITY_CONTACT_EMAIL, "a@b.test")));
        assertThat(new AccessibilityController(mocked).publicContact().getBody().contactEmail()).isEqualTo("a@b.test");
        verify(mocked, never()).fresh();
    }

    @Test
    void tenantUserCannotChangeIt() {
        TestFixtures.ProvisionedTenant t = fixtures.provision("a11y");
        TenantApi api = new TenantApi(mvc, t.host());
        String admin = api.login(t.adminEmail(), t.adminPassword());
        assertThat(mvc.put().uri(PLATFORM).header("Host", t.host()).header("Authorization", "Bearer " + admin)
                .contentType(MediaType.APPLICATION_JSON).content("{\"contactEmail\":\"a@b.test\"}").exchange()).hasStatus(403);
        assertThat(mvc.put().uri(PLATFORM).header("Host", HOST).contentType(MediaType.APPLICATION_JSON)
                .content("{\"contactEmail\":\"a@b.test\"}").exchange()).hasStatus(401);
    }
}
