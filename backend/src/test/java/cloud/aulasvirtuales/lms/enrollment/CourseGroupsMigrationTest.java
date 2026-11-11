package cloud.aulasvirtuales.lms.enrollment;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

/** V47: group:manage y group:access_all se conceden por arquetipo a las instituciones que ya existían, y el bloque es repetible. */
class CourseGroupsMigrationTest extends AbstractIntegrationTest {

    @Autowired Environment env;

    SingleConnectionDataSource ds;
    JdbcTemplate j;
    UUID tenant;
    long systemNode;

    @BeforeEach
    void seed() {
        ds = new SingleConnectionDataSource(env.getRequiredProperty("spring.flyway.url"),
                env.getRequiredProperty("spring.flyway.user"), env.getRequiredProperty("spring.flyway.password"), true);
        j = new JdbcTemplate(ds);
        // Institución "anterior" a la migración: roles sin los permisos nuevos.
        tenant = UUID.randomUUID();
        j.update("INSERT INTO tenant(id, slug, name, status) VALUES (?, ?, 'V47', 'ACTIVE')", tenant, "v47" + tenant.toString().substring(0, 8));
        systemNode = j.queryForObject("INSERT INTO scope_node(tenant_id, level, path) VALUES (?, 10, 'v47'::ltree) RETURNING id", Long.class, tenant);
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
        try (var in = CourseGroupsMigrationTest.class.getResourceAsStream("/db/migration/V47__course_groups.sql")) {
            String all = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            int start = all.indexOf("DO $$");
            block = all.substring(start, all.indexOf("$$;", start + 5) + 3);
        }
        j.execute(block);
    }

    @Test
    void existingTenantsGetTheGroupPermissionsByArchetype() throws Exception {
        runBackfill();
        runBackfill();   // repetible
        List<String> granted = j.queryForList("""
                SELECT r.archetype || ' ' || rc.capability_code || ' ' || rc.permission || ' ' || (rc.node_id = ?)
                FROM role_capability rc JOIN role r ON r.id = rc.role_id WHERE rc.tenant_id = ? ORDER BY 1""", String.class, systemNode, tenant);
        assertThat(granted).containsExactly("EDITING_TEACHER group:manage 1 true", "MANAGER group:access_all 1 true", "MANAGER group:manage 1 true");
    }
}
