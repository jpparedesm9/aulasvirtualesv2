package cloud.aulasvirtuales.lms.auth.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

/** /api/auth/me expone la zona horaria del perfil, con UTC si no la fijó. */
class MeTimezoneTest extends AbstractIntegrationTest {
    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;

    @Test
    void meExposesTimezoneAndDefaultsToUtc() {
        TestFixtures.ProvisionedTenant t = fixtures.provision("metz");
        TenantApi api = new TenantApi(mvc, t.host());
        String admin = api.login(t.adminEmail(), t.adminPassword());
        assertThat(TenantApi.<String>json(api.get(admin, "/api/auth/me"), "$.timezone")).isEqualTo("UTC");
        assertThat(api.patch(admin, "/api/tenant/users/" + t.adminUserId(), "{\"timezone\":\"America/Guayaquil\"}")).hasStatusOk();
        assertThat(TenantApi.<String>json(api.get(admin, "/api/auth/me"), "$.timezone")).isEqualTo("America/Guayaquil");
    }
}
