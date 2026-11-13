package cloud.aulasvirtuales.lms.gradebook.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

/** V55: tablas del calificador con RLS forzada, grades:viewall solo para el arquetipo MANAGER y las reglas de forma del esquema. */
class GradebookSchemaTest extends AbstractIntegrationTest {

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
                SELECT relname FROM pg_class WHERE relname IN ('gradebook_category', 'gradebook_item', 'gradebook_cell',
                  'gradebook_cell_history', 'gradebook_snapshot', 'gradebook_template')
                  AND relkind = 'r' AND relrowsecurity AND relforcerowsecurity ORDER BY 1""", String.class);
        assertThat(forced).containsExactly("gradebook_category", "gradebook_cell", "gradebook_cell_history", "gradebook_item",
                "gradebook_snapshot", "gradebook_template");
    }

    @Test
    void existingTenantsGetGradesViewallForManagersOnly() {
        var t = fixtures.provision("gradev");
        JdbcTemplate j = ownerJdbc();
        List<String> granted = j.queryForList("""
                SELECT r.code || ' ' || rc.capability_code FROM role_capability rc JOIN role r ON r.id = rc.role_id
                WHERE rc.tenant_id = ? AND rc.capability_code = 'grades:viewall' ORDER BY 1""", String.class, t.tenantId());
        assertThat(granted).containsExactly("admin grades:viewall");
        j.update("DELETE FROM tenant WHERE id = ?", t.tenantId());
    }

    @Test
    void oneRootPerCourse() {
        var t = fixtures.provision("gradeb1");
        JdbcTemplate j = ownerJdbc();
        UUID course = course(t);
        insertRoot(j, t, course);
        assertThatThrownBy(() -> insertRoot(j, t, course)).isInstanceOf(DataIntegrityViolationException.class);
        j.update("DELETE FROM tenant WHERE id = ?", t.tenantId());
    }

    @Test
    void cellRefersToExactlyOneItem() {
        var t = fixtures.provision("gradeb2");
        JdbcTemplate j = ownerJdbc();
        UUID course = course(t);
        UUID root = insertRoot(j, t, course);
        UUID item = UUID.randomUUID();
        j.update("INSERT INTO gradebook_item(id, tenant_id, course_id, category_id, source, name, max_points) VALUES (?, ?, ?, ?, 'MANUAL', 'Lección', 10)",
                item, t.tenantId(), course, root);
        UUID user = j.queryForObject("SELECT id FROM app_user WHERE tenant_id = ? LIMIT 1", UUID.class, t.tenantId());
        String sql = "INSERT INTO gradebook_cell(id, tenant_id, item_id, activity_item_id, course_id, user_id, points) VALUES (?, ?, ?, ?, ?, ?, 5)";
        assertThatThrownBy(() -> j.update(sql, UUID.randomUUID(), t.tenantId(), null, null, course, user))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(j.update(sql, UUID.randomUUID(), t.tenantId(), item, null, course, user)).isEqualTo(1);
        j.update("DELETE FROM tenant WHERE id = ?", t.tenantId());
    }

    private UUID course(TestFixtures.ProvisionedTenant t) {
        var api = new TenantApi(mvc, t.host());
        String admin = api.login(t.adminEmail(), t.adminPassword());
        return UUID.fromString(TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"GB1\",\"fullName\":\"Notas 1\"}"), "$.id"));
    }

    private UUID insertRoot(JdbcTemplate j, TestFixtures.ProvisionedTenant t, UUID course) {
        UUID id = UUID.randomUUID();
        j.update("INSERT INTO gradebook_category(id, tenant_id, course_id, kind, name) VALUES (?, ?, ?, 'ROOT', 'Curso')", id, t.tenantId(), course);
        return id;
    }
}
