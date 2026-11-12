package cloud.aulasvirtuales.lms.auth.internal.sso.web;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.auth.internal.sso.TenantSignInConfig;
import cloud.aulasvirtuales.lms.auth.internal.sso.TenantSignInStore;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.support.BunnyTestSettings;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

class TenantSignInControllerTest extends AbstractIntegrationTest {

    static final String BASE = "/api/tenant/sign-in";

    @Autowired MockMvcTester mvc;
    @Autowired PlatformSettings settings;
    @Autowired DataSource dataSource;
    @Autowired TestFixtures fixtures;
    @Autowired TenantSignInStore store;

    TestFixtures.ProvisionedTenant tenant;
    TenantApi api;
    String admin;
    UUID rootId;

    @BeforeEach
    void setUp() {
        tenant = fixtures.provision("sso-cfg");
        api = new TenantApi(mvc, tenant.host());
        admin = api.login(tenant.adminEmail(), tenant.adminPassword());
        rootId = BunnyTestSettings.rootId(dataSource);
    }

    @AfterEach
    void clear() {
        for (String k : SettingKeys.AUTH_SSO) settings.clear(rootId, k);
    }

    void configure(String provider) {
        settings.update(rootId, Map.of("auth." + provider + ".client_id", provider.equals("google") ? "1234567890-abc.apps.googleusercontent.com"
                : "6731de76-14a6-49ae-97bc-6eba6914391e", "auth." + provider + ".client_secret", "secret-value-" + provider + "-0001"));
    }

    java.util.Optional<TenantSignInConfig> rowOf(String provider) {
        return TenantContext.runAs(tenant.tenantId(), () -> store.find(provider));
    }

    String methods() {
        return TenantApi.body(mvc.get().uri("/api/public/auth-methods").header("Host", tenant.host()).exchange());
    }

    @Test
    void listsBothProvidersDisabledByDefault() {
        var r = api.get(admin, BASE);
        assertThat(r).hasStatusOk().bodyJson().extractingPath("$.providers[0].provider").isEqualTo("google");
        assertThat(r).bodyJson().extractingPath("$.providers[0].available").isEqualTo(false);
        assertThat(r).bodyJson().extractingPath("$.providers[0].enabled").isEqualTo(false);
        assertThat(r).bodyJson().extractingPath("$.providers[0].signup").isEqualTo("ANYONE");
        assertThat(r).bodyJson().extractingPath("$.providers[1].provider").isEqualTo("microsoft");
    }

    @Test
    void enablingAProviderThePlatformHasNotConfiguredIsRejected() {
        var r = api.put(admin, BASE + "/google", "{\"enabled\":true}");
        assertThat(r).hasStatus(422).bodyJson().extractingPath("$.code").isEqualTo("VALIDATION");
        assertThat(api.get(admin, BASE)).bodyJson().extractingPath("$.providers[0].enabled").isEqualTo(false);
        assertThat(api.put(admin, BASE + "/google", "{\"enabled\":false}")).hasStatusOk();   // apagar siempre se puede
    }

    @Test
    void enablingWithoutSignupSavesAnyone() {
        configure("google");
        var r = api.put(admin, BASE + "/google", "{\"enabled\":true}");
        assertThat(r).hasStatusOk().bodyJson().extractingPath("$.signup").isEqualTo("ANYONE");
        assertThat(r).bodyJson().extractingPath("$.enabled").isEqualTo(true);
        assertThat(r).bodyJson().extractingPath("$.available").isEqualTo(true);
        assertThat(api.get(admin, BASE)).bodyJson().extractingPath("$.providers[0].signup").isEqualTo("ANYONE");
    }

    @Test
    void savesNormalizedDomainsAndRejectsPublicMail() {
        configure("microsoft");
        var ok = api.put(admin, BASE + "/microsoft", "{\"enabled\":true,\"signup\":\"DOMAINS\",\"domains\":[\" Colegio.EDU.ec \",\"colegio.edu.ec\"]}");
        assertThat(ok).hasStatusOk().bodyJson().extractingPath("$.domains").asList().containsExactly("colegio.edu.ec");
        assertThat(api.put(admin, BASE + "/microsoft", "{\"enabled\":true,\"signup\":\"DOMAINS\",\"domains\":[\"gmail.com\"]}")).hasStatus(422);
        assertThat(api.put(admin, BASE + "/microsoft", "{\"enabled\":true,\"signup\":\"DOMAINS\",\"domains\":[]}")).hasStatus(422);
        assertThat(api.get(admin, BASE)).bodyJson().extractingPath("$.providers[1].domains").asList().containsExactly("colegio.edu.ec");
    }

    @Test
    void anyOtherProviderIsNotFoundAndNothingIsSaved() {
        configure("google");
        for (String p : new String[] {"github", "Google", "local", "x"}) {
            assertThat(api.put(admin, BASE + "/" + p, "{\"enabled\":true}")).as(p).hasStatus(404);
        }
        assertThat(rowOf("github")).isEmpty();
        assertThat(rowOf("local")).isEmpty();
        assertThat(api.put(admin, BASE + "/google", "{\"enabled\":true}")).hasStatusOk();
        assertThat(rowOf("google")).isPresent();   // control positivo: la comprobación sí ve filas de la institución
    }

    @Test
    void requiresTheSettingsCapability() {
        api.createUser(admin, "alumnosso");
        String student = api.login("alumnosso", "ClaveUser123");
        assertThat(api.get(student, BASE)).hasStatus(403);
        assertThat(api.put(student, BASE + "/google", "{\"enabled\":false}")).hasStatus(403);
        assertThat(mvc.get().uri(BASE).header("Host", tenant.host())).hasStatus(401);
    }

    @Test
    void publicMethodsListOnlyEnabledAndConfiguredProvidersByPosition() {
        assertThat(methods()).contains("[\"local\"]");
        api.put(admin, BASE + "/google", "{\"enabled\":false}");
        configure("google");
        api.put(admin, BASE + "/google", "{\"enabled\":true}");
        assertThat(methods()).contains("[\"local\",\"google\"]");

        for (String k : SettingKeys.AUTH_SSO) settings.clear(rootId, k);   // activado pero sin credenciales: no se ofrece
        assertThat(methods()).contains("[\"local\"]");

        configure("google");
        configure("microsoft");
        api.put(admin, BASE + "/microsoft", "{\"enabled\":true}");
        assertThat(methods()).contains("[\"local\",\"google\",\"microsoft\"]");

        api.put(admin, BASE + "/google", "{\"enabled\":false}");
        assertThat(methods()).contains("[\"local\",\"microsoft\"]");
    }

    @Test
    void aToggleNeverReopensAClosedInstitution() {
        configure("google");
        api.put(admin, BASE + "/google", "{\"enabled\":true,\"signup\":\"DOMAINS\",\"domains\":[\"colegio.edu.ec\"]}");
        api.put(admin, BASE + "/google", "{\"enabled\":false}");
        var back = api.put(admin, BASE + "/google", "{\"enabled\":true}");
        assertThat(back).hasStatusOk().bodyJson().extractingPath("$.signup").isEqualTo("DOMAINS");
        assertThat(back).bodyJson().extractingPath("$.domains").asList().containsExactly("colegio.edu.ec");

        api.put(admin, BASE + "/google", "{\"enabled\":true,\"signup\":\"NONE\"}");
        api.put(admin, BASE + "/google", "{\"enabled\":false}");
        assertThat(api.put(admin, BASE + "/google", "{\"enabled\":true}")).bodyJson().extractingPath("$.signup").isEqualTo("NONE");
        assertThat(rowOf("google").orElseThrow().domains()).isEmpty();   // fuera de DOMAINS no se guardan dominios
    }

    @Test
    void validationErrorsCarryTheField() {
        configure("google");
        var noEnabled = api.put(admin, BASE + "/google", "{\"signup\":\"NONE\"}");
        assertThat(noEnabled).hasStatus(422).bodyJson().extractingPath("$.errors[0].field").isEqualTo("enabled");
        var badSignup = api.put(admin, BASE + "/google", "{\"enabled\":true,\"signup\":\"X\"}");
        assertThat(badSignup).hasStatus(422).bodyJson().extractingPath("$.errors[0].field").isEqualTo("signup");
        var badDomain = api.put(admin, BASE + "/google", "{\"enabled\":true,\"signup\":\"DOMAINS\",\"domains\":[\"gmail.com\"]}");
        assertThat(badDomain).hasStatus(422).bodyJson().extractingPath("$.errors[0].field").isEqualTo("domains");
        // una lista vieja inválida no impide apagar
        assertThat(api.put(admin, BASE + "/google", "{\"enabled\":false,\"signup\":\"ANYONE\",\"domains\":[\"gmail.com\"]}")).hasStatusOk();
    }
}
