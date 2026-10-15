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
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/** Autoservicio de idioma y zona horaria: cualquier usuario cambia los suyos, sin {@code users:manage}. */
class MyPreferencesTest extends AbstractIntegrationTest {

    private static final String URI = "/api/tenant/me/preferences";

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;

    TestFixtures.ProvisionedTenant t;
    String student;

    @BeforeEach
    void seed() throws Exception {
        t = fixtures.provision("prefs");
        String admin = login(t.adminEmail(), t.adminPassword());
        assertThat(mvc.post().uri("/api/tenant/users").header("Host", t.host()).header("Authorization", "Bearer " + admin)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"username\":\"alumno\",\"email\":\"alumno@%s.test\",\"displayName\":\"Alumno\",\"password\":\"ClaveUser123\",\"locale\":\"es\"}"
                        .formatted(t.slug()))).hasStatus(201);
        student = login("alumno", "ClaveUser123");
    }

    private String login(String login, String password) throws Exception {
        return JsonPath.read(mvc.post().uri("/api/auth/login").header("Host", t.host()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"login\":\"%s\",\"password\":\"%s\"}".formatted(login, password)).exchange()
                .getResponse().getContentAsString(), "$.accessToken");
    }

    private MvcTestResult patch(String token, String body) {
        var req = mvc.patch().uri(URI).header("Host", t.host()).contentType(MediaType.APPLICATION_JSON).content(body);
        return (token == null ? req : req.header("Authorization", "Bearer " + token)).exchange();
    }

    private MvcTestResult me() {
        return mvc.get().uri("/api/auth/me").header("Host", t.host()).header("Authorization", "Bearer " + student).exchange();
    }

    @Test
    void userWithoutUsersManageChangesOwnLocaleAndZone() throws Exception {
        String id = JsonPath.read(me().getResponse().getContentAsString(), "$.id");
        // sin users:manage no puede usar la ruta de administración…
        assertThat(mvc.patch().uri("/api/tenant/users/" + id).header("Host", t.host()).header("Authorization", "Bearer " + student)
                .contentType(MediaType.APPLICATION_JSON).content("{\"timezone\":\"America/Guayaquil\"}")).hasStatus(403);
        // …pero sí la suya
        var saved = patch(student, "{\"locale\":\"en\",\"timezone\":\"America/Guayaquil\"}");
        assertThat(saved).hasStatusOk().bodyJson().extractingPath("$.locale").isEqualTo("en");
        assertThat(saved).bodyJson().extractingPath("$.timezone").isEqualTo("America/Guayaquil");
        assertThat(me()).hasStatusOk().bodyJson().extractingPath("$.locale").isEqualTo("en");
        assertThat(me()).bodyJson().extractingPath("$.timezone").isEqualTo("America/Guayaquil");
    }

    @Test
    void omittedFieldsKeepTheirValueAndBlankZoneMeansUtc() {
        assertThat(patch(student, "{\"timezone\":\"Europe/Madrid\"}")).hasStatusOk()
                .bodyJson().extractingPath("$.locale").isEqualTo("es");
        assertThat(patch(student, "{\"locale\":\"en\"}")).hasStatusOk()
                .bodyJson().extractingPath("$.timezone").isEqualTo("Europe/Madrid");
        assertThat(patch(student, "{\"timezone\":\"  \"}")).hasStatusOk()
                .bodyJson().extractingPath("$.timezone").isEqualTo("UTC");
    }

    @Test
    void invalidZoneOrLocaleIsRejected() {
        assertThat(patch(student, "{\"timezone\":\"GMT+5\"}")).hasStatus(422).bodyJson().extractingPath("$.code").isEqualTo("VALIDATION");
        assertThat(patch(student, "{\"timezone\":\"Marte/Olympus\"}")).hasStatus(422).bodyJson().extractingPath("$.code").isEqualTo("VALIDATION");
        assertThat(patch(student, "{\"locale\":\"fr\"}")).hasStatus(422).bodyJson().extractingPath("$.code").isEqualTo("VALIDATION");
        assertThat(me()).bodyJson().extractingPath("$.timezone").isEqualTo("UTC");
        assertThat(me()).bodyJson().extractingPath("$.locale").isEqualTo("es");
    }

    @Test
    void otherProfileFieldsCannotBeChangedThroughPreferences() {
        assertThat(patch(student, "{\"displayName\":\"Otro\",\"status\":\"SUSPENDED\",\"timezone\":\"Europe/Madrid\"}")).hasStatusOk();
        assertThat(me()).hasStatusOk().bodyJson().extractingPath("$.displayName").isEqualTo("Alumno");
    }

    @Test
    void requiresAuthentication() {
        assertThat(patch(null, "{\"timezone\":\"Europe/Madrid\"}")).hasStatus(401);
    }
}
