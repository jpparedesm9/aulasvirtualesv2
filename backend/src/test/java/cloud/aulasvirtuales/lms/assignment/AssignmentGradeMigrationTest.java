package cloud.aulasvirtuales.lms.assignment;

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

/** V46: la capability assignment:grade se registra y se concede por arquetipo a las instituciones existentes. */
class AssignmentGradeMigrationTest extends AbstractIntegrationTest {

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
        // Institución "anterior" a la migración: roles sin la capability nueva.
        tenant = UUID.randomUUID();
        j.update("INSERT INTO tenant(id, slug, name, status) VALUES (?, ?, 'V46', 'ACTIVE')", tenant, "v45" + tenant.toString().substring(0, 8));
        systemNode = j.queryForObject("INSERT INTO scope_node(tenant_id, level, path) VALUES (?, 10, 'v45'::ltree) RETURNING id", Long.class, tenant);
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

    private List<Long> nodesOf(String archetype) {
        return j.queryForList("""
                SELECT rc.node_id FROM role_capability rc JOIN role r ON r.id = rc.role_id
                WHERE rc.tenant_id = ? AND r.archetype = ? AND rc.capability_code = 'assignment:grade' AND rc.permission = 1""",
                Long.class, tenant, archetype);
    }

    private void runBackfill() throws Exception {
        String block;
        try (var in = AssignmentGradeMigrationTest.class.getResourceAsStream("/db/migration/V46__assignment_grade.sql")) {
            String all = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            int start = all.indexOf("DO $$");
            block = all.substring(start, all.indexOf("$$;", start + 5) + 3);
        }
        j.execute(block);
    }

    @Test
    void existingTenantsGetTheCapabilityByArchetype() throws Exception {
        runBackfill();
        runBackfill();   // repetible
        for (String archetype : List.of("MANAGER", "EDITING_TEACHER", "TEACHER")) {
            assertThat(nodesOf(archetype)).as(archetype).containsExactly(systemNode);
        }
        assertThat(nodesOf("STUDENT")).isEmpty();
        assertThat(nodesOf("AUTHENTICATED")).isEmpty();
    }

    @Test
    void capabilityIsRegistered() {
        assertThat(j.queryForList("SELECT code FROM capability WHERE code = 'assignment:grade'", String.class))
                .containsExactly("assignment:grade");
    }
}
