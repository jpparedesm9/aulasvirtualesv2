package cloud.aulasvirtuales.lms.site;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import java.util.List;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/**
 * V14 sobre una base con varias instituciones de V13, migrando con el rol dueño (superusuario en producción: la RLS no
 * aplica). Cada rol MANAGER recibe las capacidades nuevas en el nodo raíz de SU institución y nada cruza instituciones.
 */
class V14MigrationTest extends AbstractIntegrationTest {

    static final List<String> NEW_CAPS = List.of("tenant:site:manage", "tenant:maintenance:manage", "tenant:maintenance:bypass");

    @Autowired Environment env;

    DriverManagerDataSource admin;
    DriverManagerDataSource db;
    String database;

    @BeforeEach
    void databaseAtV13() {
        String url = env.getRequiredProperty("spring.flyway.url");
        String user = env.getRequiredProperty("spring.flyway.user");
        String password = env.getRequiredProperty("spring.flyway.password");
        admin = new DriverManagerDataSource(url, user, password);
        database = "v14_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        new JdbcTemplate(admin).execute("CREATE DATABASE " + database);
        db = new DriverManagerDataSource(url.replaceFirst("(jdbc:postgresql://[^/]+/)[^?]*", "$1" + database), user, password);
        Flyway.configure().dataSource(db).locations("classpath:db/migration").target("13").load().migrate();
    }

    @AfterEach
    void dropDatabase() {
        new JdbcTemplate(admin).execute("DROP DATABASE IF EXISTS " + database + " WITH (FORCE)");
    }

    @Test
    void backfillGivesEachTenantsManagerTheNewCapabilitiesOnItsOwnRoot() {
        JdbcTemplate j = new JdbcTemplate(db);
        List<UUID> tenants = List.of(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());
        int i = 0;
        for (UUID t : tenants) {
            i++;
            j.update("INSERT INTO tenant(id, slug, name, status) VALUES (?, ?, ?, 'ACTIVE')", t, "v14-" + i, "V14 " + i);
            j.update("INSERT INTO scope_node(tenant_id, level, path) VALUES (?, 10, ?::ltree)", t, "s" + i);
            // Otro rol MANAGER con sort_order mayor: el backfill usa el primero.
            j.update("INSERT INTO role(id, tenant_id, code, name, archetype, sort_order) VALUES (?, ?, 'admin', 'Admin', 'MANAGER', 0)",
                    UUID.randomUUID(), t);
            j.update("INSERT INTO role(id, tenant_id, code, name, archetype, sort_order) VALUES (?, ?, 'manager2', 'M2', 'MANAGER', 5)",
                    UUID.randomUUID(), t);
        }

        Flyway.configure().dataSource(db).locations("classpath:db/migration").target("14").load().migrate();

        for (UUID t : tenants) {
            UUID adminRole = j.queryForObject("SELECT id FROM role WHERE tenant_id = ? AND code = 'admin'", UUID.class, t);
            Long root = j.queryForObject("SELECT id FROM scope_node WHERE tenant_id = ? AND level = 10", Long.class, t);
            assertThat(j.queryForList("""
                    SELECT capability_code FROM role_capability
                    WHERE tenant_id = ? AND role_id = ? AND node_id = ? AND permission = 1""", String.class, t, adminRole, root))
                    .as("capacidades nuevas de la institución %s", t)
                    .containsExactlyInAnyOrderElementsOf(NEW_CAPS);
        }
        assertThat(j.queryForObject("SELECT count(*) FROM role_capability", Integer.class)).isEqualTo(NEW_CAPS.size() * tenants.size());
        assertThat(j.queryForObject("""
                SELECT count(*) FROM role_capability rc JOIN role r ON r.id = rc.role_id WHERE r.tenant_id <> rc.tenant_id""",
                Integer.class)).isZero();
        assertThat(j.queryForObject("""
                SELECT count(*) FROM role_capability rc JOIN scope_node n ON n.id = rc.node_id WHERE n.tenant_id <> rc.tenant_id""",
                Integer.class)).isZero();
    }

    @Test
    void backfillIsIdempotentAndSkipsTenantsWithoutRootOrManager() {
        JdbcTemplate j = new JdbcTemplate(db);
        UUID full = UUID.randomUUID();
        UUID noRoot = UUID.randomUUID();
        UUID noManager = UUID.randomUUID();
        j.update("INSERT INTO tenant(id, slug, name, status) VALUES (?, 'full', 'Full', 'ACTIVE')", full);
        j.update("INSERT INTO tenant(id, slug, name, status) VALUES (?, 'noroot', 'NoRoot', 'ACTIVE')", noRoot);
        j.update("INSERT INTO tenant(id, slug, name, status) VALUES (?, 'noman', 'NoMan', 'ACTIVE')", noManager);
        j.update("INSERT INTO scope_node(tenant_id, level, path) VALUES (?, 10, 'a'::ltree)", full);
        j.update("INSERT INTO scope_node(tenant_id, level, path) VALUES (?, 10, 'b'::ltree)", noManager);
        j.update("INSERT INTO role(id, tenant_id, code, name, archetype) VALUES (?, ?, 'admin', 'Admin', 'MANAGER')", UUID.randomUUID(), full);
        j.update("INSERT INTO role(id, tenant_id, code, name, archetype) VALUES (?, ?, 'admin', 'Admin', 'MANAGER')", UUID.randomUUID(), noRoot);
        j.update("INSERT INTO role(id, tenant_id, code, name, archetype) VALUES (?, ?, 'user', 'User', 'AUTHENTICATED')", UUID.randomUUID(), noManager);

        Flyway.configure().dataSource(db).locations("classpath:db/migration").target("14").load().migrate();
        assertThat(j.queryForObject("SELECT count(*) FROM role_capability WHERE tenant_id = ?", Integer.class, full)).isEqualTo(3);
        assertThat(j.queryForObject("SELECT count(*) FROM role_capability WHERE tenant_id <> ?", Integer.class, full)).isZero();

        // Repetir el bloque de backfill (como haría un reintento) no duplica nada.
        String sql = backfillBlock();
        j.execute(sql);
        j.execute(sql);
        assertThat(j.queryForObject("SELECT count(*) FROM role_capability", Integer.class)).isEqualTo(3);
    }

    /** El bloque DO del backfill tal como está en V14, para comprobar que es repetible. */
    private static String backfillBlock() {
        try (var in = V14MigrationTest.class.getResourceAsStream("/db/migration/V14__site_home_maintenance.sql")) {
            String all = new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            int start = all.indexOf("DO $$");
            int end = all.indexOf("$$;", start + 5);
            return all.substring(start, end + 3);
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
