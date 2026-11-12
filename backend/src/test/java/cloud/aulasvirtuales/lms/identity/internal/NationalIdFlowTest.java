package cloud.aulasvirtuales.lms.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

/** La cédula o documento de una persona: quien tiene {@code users:manage} la fija y la borra; los demás no. */
class NationalIdFlowTest extends AbstractIntegrationTest {

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;

    TestFixtures.ProvisionedTenant t;
    TenantApi api;
    String admin;
    String userId;

    @BeforeEach
    void seed() {
        t = fixtures.provision("cedu");
        api = new TenantApi(mvc, t.host());
        admin = api.login(t.adminEmail(), t.adminPassword());
        userId = api.createUser(admin, "persona");
    }

    private String uri() { return "/api/tenant/users/" + userId; }

    @Test
    void managerSetsAndClearsNationalId() {
        assertThat(api.get(admin, uri())).hasStatusOk().bodyJson().extractingPath("$.user.nationalId").isNull();

        assertThat(api.patch(admin, uri(), "{\"nationalId\":\"1712345678\"}")).hasStatusOk()
                .bodyJson().extractingPath("$.nationalId").isEqualTo("1712345678");
        // se recorta; un PATCH sin el campo no lo toca
        assertThat(api.patch(admin, uri(), "{\"nationalId\":\"  0912345678 \"}")).hasStatusOk()
                .bodyJson().extractingPath("$.nationalId").isEqualTo("0912345678");
        assertThat(api.patch(admin, uri(), "{\"displayName\":\"Otra\"}")).hasStatusOk()
                .bodyJson().extractingPath("$.nationalId").isEqualTo("0912345678");
        assertThat(api.get(admin, uri())).hasStatusOk().bodyJson().extractingPath("$.user.nationalId").isEqualTo("0912345678");

        assertThat(api.patch(admin, uri(), "{\"nationalId\":\"\"}")).hasStatusOk().bodyJson().extractingPath("$.nationalId").isNull();
        assertThat(api.get(admin, uri())).hasStatusOk().bodyJson().extractingPath("$.user.nationalId").isNull();

        assertThat(api.patch(admin, uri(), "{\"nationalId\":\"%s\"}".formatted("1".repeat(30)))).hasStatusOk();
        assertThat(api.patch(admin, uri(), "{\"nationalId\":\"%s\"}".formatted("1".repeat(31)))).hasStatus(422);
    }

    @Test
    void userWithoutUsersManageCannotSetIt() {
        String other = api.createUser(admin, "otra");
        String token = api.login("persona", "ClaveUser123");
        assertThat(api.patch(token, "/api/tenant/users/" + other, "{\"nationalId\":\"1712345678\"}")).hasStatus(403);
        assertThat(api.patch(token, uri(), "{\"nationalId\":\"1712345678\"}")).hasStatus(403);
    }
}
