package cloud.aulasvirtuales.lms.identity.internal.web;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.support.HashProbe;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

class TenantUserAdminTest extends AbstractIntegrationTest {

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;
    @Autowired org.springframework.context.ApplicationContext context;

    TestFixtures.ProvisionedTenant t;
    String admin;

    @BeforeEach
    void seed() throws Exception {
        t = fixtures.provision("usr");
        admin = login(t.adminEmail(), t.adminPassword());
    }

    private String login(String login, String password) throws Exception {
        return JsonPath.read(mvc.post().uri("/api/auth/login").header("Host", t.host()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"login\":\"%s\",\"password\":\"%s\"}".formatted(login, password)).exchange()
                .getResponse().getContentAsString(), "$.accessToken");
    }

    private String createUser(String username) throws Exception {
        var r = mvc.post().uri("/api/tenant/users").header("Host", t.host()).header("Authorization", "Bearer " + admin)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"username\":\"%s\",\"email\":\"%s@%s.test\",\"displayName\":\"U\",\"password\":\"ClaveUser123\",\"locale\":\"en\"}"
                        .formatted(username, username, t.slug())).exchange();
        assertThat(r).hasStatus(201);
        return JsonPath.read(r.getResponse().getContentAsString(), "$.user.id");
    }

    @Test
    void adminCreatesListsPatchesAndPromotesUser() throws Exception {
        String id = createUser("docente");
        assertThat(mvc.get().uri("/api/tenant/users").header("Host", t.host()).header("Authorization", "Bearer " + admin))
                .hasStatusOk().bodyJson().extractingPath("$.totalElements").isEqualTo(2);
        assertThat(mvc.patch().uri("/api/tenant/users/" + id).header("Host", t.host()).header("Authorization", "Bearer " + admin)
                .contentType(MediaType.APPLICATION_JSON).content("{\"displayName\":\"Docente Uno\"}"))
                .hasStatusOk().bodyJson().extractingPath("$.displayName").isEqualTo("Docente Uno");

        String docente = login("docente", "ClaveUser123");
        assertThat(mvc.get().uri("/api/tenant/users").header("Host", t.host()).header("Authorization", "Bearer " + docente)).hasStatus(403);

        assertThat(mvc.put().uri("/api/tenant/users/" + id + "/roles").header("Host", t.host()).header("Authorization", "Bearer " + admin)
                .contentType(MediaType.APPLICATION_JSON).content("{\"roles\":[\"admin\"]}")).hasStatusOk();
        assertThat(mvc.get().uri("/api/tenant/users").header("Host", t.host()).header("Authorization", "Bearer " + docente)).hasStatusOk();
        assertThat(mvc.get().uri("/api/tenant/roles").header("Host", t.host()).header("Authorization", "Bearer " + docente))
                .hasStatusOk().bodyJson().extractingPath("$[*].code").asArray().contains("admin", "user");
    }

    @Test
    void listCanBeFilteredByNameUsernameOrEmail() throws Exception {
        createUser("buscable");
        createUser("otro-usuario");
        assertThat(mvc.get().uri("/api/tenant/users?query=BUSCA").header("Host", t.host()).header("Authorization", "Bearer " + admin))
                .hasStatusOk().bodyJson().extractingPath("$.content[*].username").asArray().containsExactly("buscable");
        assertThat(mvc.get().uri("/api/tenant/users?query=%25").header("Host", t.host()).header("Authorization", "Bearer " + admin))
                .hasStatusOk().bodyJson().extractingPath("$.totalElements").isEqualTo(0);      // el comodín % se escapa
    }

    @Test
    void suspendedUserCannotLogin() throws Exception {
        String id = createUser("baja");
        assertThat(mvc.patch().uri("/api/tenant/users/" + id).header("Host", t.host()).header("Authorization", "Bearer " + admin)
                .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"SUSPENDED\"}")).hasStatusOk();
        assertThat(mvc.post().uri("/api/auth/login").header("Host", t.host()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"login\":\"baja\",\"password\":\"ClaveUser123\"}")).hasStatus(403)
                .bodyJson().extractingPath("$.code").isEqualTo("ACCOUNT_SUSPENDED");
    }

    @Test
    void settingsChangeLockoutThreshold() throws Exception {
        assertThat(mvc.put().uri("/api/tenant/settings").header("Host", t.host()).header("Authorization", "Bearer " + admin)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"settings\":{\"lockout\":{\"threshold\":2,\"windowMinutes\":30,\"durationMinutes\":30}}}"))
                .hasStatusOk().bodyJson().extractingPath("$.settings.lockout.threshold").isEqualTo(2);
        createUser("victima");
        for (int i = 0; i < 2; i++) {
            mvc.post().uri("/api/auth/login").header("Host", t.host()).contentType(MediaType.APPLICATION_JSON)
                    .content("{\"login\":\"victima\",\"password\":\"mal\"}").exchange();
        }
        assertThat(mvc.post().uri("/api/auth/login").header("Host", t.host()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"login\":\"victima\",\"password\":\"ClaveUser123\"}")).hasStatus(423);
        assertThat(mvc.put().uri("/api/tenant/settings").header("Host", t.host()).header("Authorization", "Bearer " + admin)
                .contentType(MediaType.APPLICATION_JSON).content("{\"settings\":{\"hack\":1}}")).hasStatus(422);
    }

    private org.springframework.test.web.servlet.assertj.MvcTestResult put(String uri, String token, String body) {
        return mvc.put().uri(uri).header("Host", t.host()).header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(body).exchange();
    }

    @Test
    void usersOfAnotherTenantAreNotFound() throws Exception {
        TestFixtures.ProvisionedTenant other = fixtures.provision("usr-o");
        String otherId = other.adminUserId().toString();
        assertThat(mvc.get().uri("/api/tenant/users/" + otherId).header("Host", t.host()).header("Authorization", "Bearer " + admin))
                .hasStatus(404);
        assertThat(mvc.patch().uri("/api/tenant/users/" + otherId).header("Host", t.host()).header("Authorization", "Bearer " + admin)
                .contentType(MediaType.APPLICATION_JSON).content("{\"displayName\":\"x\"}")).hasStatus(404);
        assertThat(put("/api/tenant/users/" + otherId + "/roles", admin, "{\"roles\":[\"admin\"]}")).hasStatus(404);
    }

    @Test
    void duplicateUserIsConflict() throws Exception {
        createUser("repetido");
        assertThat(mvc.post().uri("/api/tenant/users").header("Host", t.host()).header("Authorization", "Bearer " + admin)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"username\":\"repetido\",\"email\":\"otro@%s.test\",\"displayName\":\"U\",\"password\":\"ClaveUser123\"}".formatted(t.slug())))
                .hasStatus(409);
    }

    @Test
    void adminCannotChangeOwnStatus() {
        assertThat(mvc.patch().uri("/api/tenant/users/" + t.adminUserId()).header("Host", t.host()).header("Authorization", "Bearer " + admin)
                .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"SUSPENDED\"}")).hasStatus(409);
        // el resto de campos propios sí se pueden editar
        assertThat(mvc.patch().uri("/api/tenant/users/" + t.adminUserId()).header("Host", t.host()).header("Authorization", "Bearer " + admin)
                .contentType(MediaType.APPLICATION_JSON).content("{\"displayName\":\"Yo\"}")).hasStatusOk();
    }

    @Test
    void lastAdminCannotLoseAdminRoleOrBeSuspended() throws Exception {
        assertThat(put("/api/tenant/users/" + t.adminUserId() + "/roles", admin, "{\"roles\":[]}")).hasStatus(409);

        // con un segundo administrador activo ya se puede suspender al primero
        String second = createUser("segundo");
        assertThat(put("/api/tenant/users/" + second + "/roles", admin, "{\"roles\":[\"admin\"]}")).hasStatusOk();
        String secondToken = login("segundo", "ClaveUser123");
        // el segundo admin suspende al primero: permitido, porque el segundo sigue activo
        assertThat(mvc.patch().uri("/api/tenant/users/" + t.adminUserId()).header("Host", t.host()).header("Authorization", "Bearer " + secondToken)
                .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"SUSPENDED\"}")).hasStatusOk();
        // ahora el segundo es el último admin activo: no puede perder el rol
        assertThat(put("/api/tenant/users/" + second + "/roles", secondToken, "{\"roles\":[]}")).hasStatus(409);
    }

    @Test
    void settingsLocalesMustStayConsistent() {
        String url = "/api/tenant/settings";
        assertThat(put(url, admin, "{\"supportedLocales\":[\"en\"]}")).hasStatus(422);          // default es queda fuera
        assertThat(put(url, admin, "{\"supportedLocales\":[null]}")).hasStatus(422);
        assertThat(put(url, admin, "{\"supportedLocales\":[\"\"]}")).hasStatus(422);
        assertThat(put(url, admin, "{\"supportedLocales\":[\"fr\"]}")).hasStatus(422);
        assertThat(put(url, admin, "{\"defaultLocale\":\"fr\"}")).hasStatus(422);
        assertThat(put(url, admin, "{\"defaultLocale\":\"en\",\"supportedLocales\":[\"en\",\"en\"]}")).hasStatusOk()
                .bodyJson().extractingPath("$.supportedLocales").asArray().containsExactly("en");
        assertThat(mvc.get().uri(url).header("Host", t.host()).header("Authorization", "Bearer " + admin))
                .hasStatusOk().bodyJson().extractingPath("$.defaultLocale").isEqualTo("en");
        // el estado inválido no se persistió: un default existente (en) no puede dejarse fuera
        assertThat(put(url, admin, "{\"supportedLocales\":[\"es\"]}")).hasStatus(422);
    }

    @Test
    void settingsSectionsMustHaveFlatNumericOrBooleanValues() {
        String url = "/api/tenant/settings";
        assertThat(put(url, admin, "{\"settings\":{\"lockout\":\"x\"}}")).hasStatus(422);
        assertThat(put(url, admin, "{\"settings\":{\"lockout\":{\"threshold\":\"3\"}}}")).hasStatus(422);
        assertThat(put(url, admin, "{\"settings\":{\"password\":{\"nested\":{\"a\":1}}}}")).hasStatus(422);
        assertThat(put(url, admin, "{\"settings\":{\"password\":{\"minLength\":10,\"requireDigit\":false}}}")).hasStatusOk();
    }

    /** El Argon2 de la contraseña inicial se calcula antes de abrir la transacción del alta: no retiene una conexión del pool. */
    @Test
    void theInitialPasswordIsHashedWithNoConnectionHeld() throws Exception {
        try (HashProbe probe = HashProbe.install(context)) {
            createUser("sinconexion");
            assertThat(probe.withConnection()).containsExactly(false);
        }
        assertThat(login("sinconexion", "ClaveUser123")).isNotBlank();
    }
}
