package cloud.aulasvirtuales.lms.auth.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.support.RecordingEmailSender;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import com.jayway.jsonpath.JsonPath;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

class PasswordResetFlowTest extends AbstractIntegrationTest {

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;
    @Autowired RecordingEmailSender mails;

    TestFixtures.ProvisionedTenant t;

    @BeforeEach
    void seed() { t = fixtures.provision("pwd"); mails.clear(); }

    private int login(String password) {
        return mvc.post().uri("/api/auth/login").header("Host", t.host()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"login\":\"%s\",\"password\":\"%s\"}".formatted(t.adminEmail(), password)).exchange()
                .getResponse().getStatus();
    }

    private String accessToken(String password) throws Exception {
        String body = mvc.post().uri("/api/auth/login").header("Host", t.host()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"login\":\"%s\",\"password\":\"%s\"}".formatted(t.adminEmail(), password)).exchange()
                .getResponse().getContentAsString();
        return JsonPath.read(body, "$.accessToken");
    }

    @Test
    void requestSendsLocalizedMailAndConfirmChangesPassword() {
        assertThat(mvc.post().uri("/api/auth/password-reset/request").header("Host", t.host())
                .header("Accept-Language", "en").contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"" + t.adminEmail() + "\"}")).hasStatus(202);
        assertThat(mails.sent()).hasSize(1);
        var mail = mails.sent().get(0);
        assertThat(mail.subject()).startsWith("Reset your password");
        Matcher m = Pattern.compile("https://" + Pattern.quote(t.host()) + "/reset-password\\?token=([A-Za-z0-9_-]+)").matcher(mail.body());
        assertThat(m.find()).isTrue();
        String token = m.group(1);

        assertThat(mvc.post().uri("/api/auth/password-reset/confirm").header("Host", t.host())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"token\":\"" + token + "\",\"newPassword\":\"NuevaClave456\"}")).hasStatus(204);
        assertThat(login("NuevaClave456")).isEqualTo(200);
        assertThat(login(t.adminPassword())).isEqualTo(401);
        // un solo uso
        assertThat(mvc.post().uri("/api/auth/password-reset/confirm").header("Host", t.host())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"token\":\"" + token + "\",\"newPassword\":\"OtraClave789\"}")).hasStatus(401);
    }

    @Test
    void unknownEmailIsSilently202WithoutMail() {
        assertThat(mvc.post().uri("/api/auth/password-reset/request").header("Host", t.host())
                .contentType(MediaType.APPLICATION_JSON).content("{\"email\":\"nadie@" + t.slug() + ".test\"}")).hasStatus(202);
        assertThat(mails.sent()).isEmpty();
    }

    @Test
    void changePasswordRequiresCurrentPasswordAndPolicy() throws Exception {
        String access = accessToken(t.adminPassword());
        assertThat(mvc.post().uri("/api/auth/password/change").header("Host", t.host()).header("Authorization", "Bearer " + access)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"currentPassword\":\"mal\",\"newPassword\":\"NuevaClave456\"}")).hasStatus(401);
        assertThat(mvc.post().uri("/api/auth/password/change").header("Host", t.host()).header("Authorization", "Bearer " + access)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"currentPassword\":\"%s\",\"newPassword\":\"corta\"}".formatted(t.adminPassword()))).hasStatus(422);
        assertThat(mvc.post().uri("/api/auth/password/change").header("Host", t.host()).header("Authorization", "Bearer " + access)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"currentPassword\":\"%s\",\"newPassword\":\"NuevaClave456\"}".formatted(t.adminPassword()))).hasStatus(204);
        assertThat(login("NuevaClave456")).isEqualTo(200);
    }
}
