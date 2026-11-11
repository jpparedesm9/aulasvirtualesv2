package cloud.aulasvirtuales.lms.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

/** V49: period:manage se concede al arquetipo MANAGER de las instituciones que ya existían, y el esquema rechaza fechas invertidas. */
class AcademicPeriodMigrationTest extends AbstractIntegrationTest {

    @Autowired Environment env;
    @Autowired TestFixtures fixtures;

    SingleConnectionDataSource ds;
    JdbcTemplate j;
    UUID tenant;
    long systemNode;

    @BeforeEach
    void seed() {
        ds = new SingleConnectionDataSource(env.getRequiredProperty("spring.flyway.url"),
                env.getRequiredProperty("spring.flyway.user"), env.getRequiredProperty("spring.flyway.password"), true);
        j = new JdbcTemplate(ds);
        // Institución "anterior" a la migración: roles sin el permiso nuevo.
        tenant = UUID.randomUUID();
        j.update("INSERT INTO tenant(id, slug, name, status) VALUES (?, ?, 'V49', 'ACTIVE')", tenant, "v49" + tenant.toString().substring(0, 8));
        systemNode = j.queryForObject("INSERT INTO scope_node(tenant_id, level, path) VALUES (?, 10, 'v49'::ltree) RETURNING id", Long.class, tenant);
        int i = 0;
        for (String archetype : List.of("MANAGER", "EDITING_TEACHER", "TEACHER", "STUDENT", "AUTHENTICATED")) {
            j.update("INSERT INTO role(id, tenant_id, code, name, archetype, sort_order) VALUES (?, ?, ?, ?, ?, ?)",
                    UUID.randomUUID(), tenant, archetype.toLowerCase(), archetype, archetype, i++);
        }
    }

    @AfterEach
    void cleanUp() {
        j.update("DELETE FROM tenant WHERE id = ?", tenant);
        ds.destroy();
    }

    private void runBackfill() throws Exception {
        String block;
        try (var in = AcademicPeriodMigrationTest.class.getResourceAsStream("/db/migration/V49__academic_period.sql")) {
            String all = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            int start = all.indexOf("DO $$");
            block = all.substring(start, all.indexOf("$$;", start + 5) + 3);
        }
        j.execute(block);
    }

    @Test
    void existingTenantsGetPeriodManageOnTheManagerArchetypeOnly() throws Exception {
        runBackfill();
        runBackfill();   // repetible
        List<String> granted = j.queryForList("""
                SELECT r.archetype || ' ' || rc.capability_code || ' ' || rc.permission || ' ' || (rc.node_id = ?)
                FROM role_capability rc JOIN role r ON r.id = rc.role_id WHERE rc.tenant_id = ? ORDER BY 1""", String.class, systemNode, tenant);
        assertThat(granted).containsExactly("MANAGER period:manage 1 true");
    }

    @Test
    void aNewTenantAdminHasPeriodManage() {
        var created = fixtures.provision("per");
        List<String> roles = j.queryForList("""
                SELECT r.code FROM role_capability rc JOIN role r ON r.id = rc.role_id
                WHERE rc.tenant_id = ? AND rc.capability_code = 'period:manage' ORDER BY 1""", String.class, created.tenantId());
        assertThat(roles).containsExactly("admin");
        j.update("DELETE FROM tenant WHERE id = ?", created.tenantId());
    }

    @Test
    void endsBeforeStartsIsRejectedByTheSchema() {
        assertThatThrownBy(() -> j.update("""
                INSERT INTO academic_period(id, tenant_id, name, starts_on, ends_on) VALUES (?, ?, 'Invertido', '2027-06-01', '2027-01-01')""",
                UUID.randomUUID(), tenant)).isInstanceOf(DataIntegrityViolationException.class);
        // fechas abiertas o ordenadas sí se admiten
        j.update("INSERT INTO academic_period(id, tenant_id, name, starts_on) VALUES (?, ?, 'Abierto', '2027-06-01')", UUID.randomUUID(), tenant);
        j.update("INSERT INTO academic_period(id, tenant_id, name, starts_on, ends_on) VALUES (?, ?, 'Ordenado', '2027-01-01', '2027-06-01')",
                UUID.randomUUID(), tenant);
    }
}
