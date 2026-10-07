package cloud.aulasvirtuales.lms.settings.internal.web;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import com.jayway.jsonpath.JsonPath;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

class PlatformAuditControllerTest extends AbstractIntegrationTest {

    @Autowired MockMvcTester mvc;
    @Autowired PlatformSettings settings;
    @Autowired DataSource dataSource;

    String root;
    UUID rootId;

    @BeforeEach
    void login() throws Exception {
        root = JsonPath.read(mvc.post().uri("/api/auth/login").header("Host", "aulasvirtuales.cloud").contentType(MediaType.APPLICATION_JSON)
                .content("{\"login\":\"root@aulasvirtuales.cloud\",\"password\":\"RootPassw0rd!\"}").exchange().getResponse().getContentAsString(), "$.accessToken");
        rootId = JdbcClient.create(dataSource).sql("select id from platform_user where lower(email) = 'root@aulasvirtuales.cloud'").query(UUID.class).single();
    }

    @Test
    void listsRecentEntriesNewestFirst() {
        settings.recordAudit(rootId, "storage.test", null, "ok=true step=done ms=5");

        assertThat(mvc.get().uri("/api/platform/audit?limit=5").header("Host", "aulasvirtuales.cloud").header("Authorization", "Bearer " + root))
                .hasStatusOk().bodyJson().extractingPath("$[0].action").isEqualTo("storage.test");
    }

    @Test
    void requiresAPlatformAdmin() {
        assertThat(mvc.get().uri("/api/platform/audit").header("Host", "aulasvirtuales.cloud")).hasStatus(401);
    }
}
