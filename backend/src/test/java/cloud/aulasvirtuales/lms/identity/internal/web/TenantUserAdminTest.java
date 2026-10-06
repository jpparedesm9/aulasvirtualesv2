package cloud.aulasvirtuales.lms.identity.internal.web;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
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
}
