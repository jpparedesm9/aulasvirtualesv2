package cloud.aulasvirtuales.lms.certificate.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

/** V51: tablas de criterios con RLS forzada, capacidades concedidas por arquetipo y los ítems nacen obligatorios. */
class CertificateSchemaTest extends AbstractIntegrationTest {

    @Autowired Environment env;
    @Autowired TestFixtures fixtures;
    @Autowired MockMvcTester mvc;

    private JdbcTemplate ownerJdbc() {
        return new JdbcTemplate(new DriverManagerDataSource(env.getRequiredProperty("spring.flyway.url"),
                env.getRequiredProperty("spring.flyway.user"), env.getRequiredProperty("spring.flyway.password")));
    }

    @Test
    void theNewTablesHaveForcedRls() {
        List<String> forced = ownerJdbc().queryForList("""
                SELECT relname FROM pg_class WHERE relname IN ('course_certificate', 'certificate_endorsement')
                  AND relkind = 'r' AND relrowsecurity AND relforcerowsecurity ORDER BY 1""", String.class);
        assertThat(forced).containsExactly("certificate_endorsement", "course_certificate");
    }

    @Test
    void existingTenantsGetTheCapabilitiesByArchetype() {
        var t = fixtures.provision("cert");
        JdbcTemplate j = ownerJdbc();
        List<String> granted = j.queryForList("""
                SELECT r.code || ' ' || rc.capability_code FROM role_capability rc JOIN role r ON r.id = rc.role_id
                WHERE rc.tenant_id = ? AND rc.capability_code LIKE 'certificate:%' ORDER BY 1""", String.class, t.tenantId());
        assertThat(granted).containsExactly("admin certificate:issue", "admin certificate:manage",
                "assistant certificate:issue", "teacher certificate:issue");
        j.update("DELETE FROM tenant WHERE id = ?", t.tenantId());
    }

    @Test
    void itemsAreRequiredByDefault() {
        var t = fixtures.provision("certitem");
        var api = new TenantApi(mvc, t.host());
        String admin = api.login(t.adminEmail(), t.adminPassword());
        String courseId = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"CE1\",\"fullName\":\"Cert 1\"}"), "$.id");
        String section = TenantApi.json(api.post(admin, "/api/tenant/courses/" + courseId + "/sections", "{\"title\":\"S\"}"), "$.id");
        String item = TenantApi.json(api.post(admin, "/api/tenant/sections/" + section + "/items",
                "{\"kind\":\"LINK\",\"title\":\"L\",\"url\":\"https://example.com\"}"), "$.id");
        JdbcTemplate j = ownerJdbc();
        assertThat(j.queryForObject("SELECT required_for_certificate FROM course_item WHERE id = ?", Boolean.class, UUID.fromString(item))).isTrue();
        j.update("DELETE FROM tenant WHERE id = ?", t.tenantId());
    }
}
