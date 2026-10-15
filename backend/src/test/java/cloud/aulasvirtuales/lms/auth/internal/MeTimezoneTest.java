package cloud.aulasvirtuales.lms.auth.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.transaction.support.TransactionTemplate;

/** /api/auth/me expone la zona horaria del perfil, con UTC si no la fijó o si la guardada no es una zona IANA. */
class MeTimezoneTest extends AbstractIntegrationTest {
    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;
    @Autowired DataSource dataSource;

    @Test
    void meExposesTimezoneAndDefaultsToUtc() {
        TestFixtures.ProvisionedTenant t = fixtures.provision("metz");
        TenantApi api = new TenantApi(mvc, t.host());
        String admin = api.login(t.adminEmail(), t.adminPassword());
        assertThat(TenantApi.<String>json(api.get(admin, "/api/auth/me"), "$.timezone")).isEqualTo("UTC");
        assertThat(api.patch(admin, "/api/tenant/users/" + t.adminUserId(), "{\"timezone\":\"America/Guayaquil\"}")).hasStatusOk();
        assertThat(TenantApi.<String>json(api.get(admin, "/api/auth/me"), "$.timezone")).isEqualTo("America/Guayaquil");
    }

    @Test
    void blankTimezoneResetsToUtcAndNonIanaIsRejected() {
        TestFixtures.ProvisionedTenant t = fixtures.provision("metz2");
        TenantApi api = new TenantApi(mvc, t.host());
        String admin = api.login(t.adminEmail(), t.adminPassword());
        String user = "/api/tenant/users/" + t.adminUserId();
        assertThat(api.patch(admin, user, "{\"timezone\":\"America/Guayaquil\"}")).hasStatusOk();
        // En blanco (el formulario lo envía así al vaciar el campo) ⇒ vuelve a UTC.
        var blank = api.patch(admin, user, "{\"timezone\":\"  \"}");
        assertThat(blank).hasStatusOk();
        assertThat(TenantApi.<String>json(blank, "$.timezone")).isEqualTo("UTC");
        assertThat(TenantApi.<String>json(api.get(admin, "/api/auth/me"), "$.timezone")).isEqualTo("UTC");
        // Lo que no es una zona IANA (aunque java.time lo acepte) ⇒ 422 y no se guarda.
        for (String bad : new String[] { "Foo/Bar", "GMT+5", "Z" }) {
            var r = api.patch(admin, user, "{\"timezone\":\"" + bad + "\"}");
            assertThat(r).as(bad).hasStatus(422);
            assertThat(TenantApi.<String>json(r, "$.code")).as(bad).isEqualTo("VALIDATION");
        }
        assertThat(TenantApi.<String>json(api.get(admin, "/api/auth/me"), "$.timezone")).isEqualTo("UTC");
    }

    @Test
    void meFallsBackToUtcForAStoredBlankOrUnknownZone() {
        TestFixtures.ProvisionedTenant t = fixtures.provision("metz3");
        TenantApi api = new TenantApi(mvc, t.host());
        String admin = api.login(t.adminEmail(), t.adminPassword());
        for (String stored : new String[] { "", "Foo/Bar", "GMT+5" }) {
            storeTimezone(t, stored); // datos guardados antes de la validación: se escriben directamente en la tabla
            assertThat(TenantApi.<String>json(api.get(admin, "/api/auth/me"), "$.timezone")).as("'" + stored + "'").isEqualTo("UTC");
        }
    }

    /** SQL con el rol de la aplicación y el tenant fijado, como EventFlowTest.setFileQuota. */
    private void storeTimezone(TestFixtures.ProvisionedTenant t, String tz) {
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        new TransactionTemplate(new JdbcTransactionManager(dataSource)).executeWithoutResult(s -> {
            jdbc.queryForObject("SELECT set_config('app.tenant_id', ?, true)", String.class, t.tenantId().toString());
            assertThat(jdbc.update("UPDATE app_user SET timezone = ? WHERE id = ?", tz, t.adminUserId())).isEqualTo(1);
        });
    }
}
