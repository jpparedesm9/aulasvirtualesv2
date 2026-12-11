package cloud.aulasvirtuales.lms.designer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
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

/**
 * Class: V69MigrationTest
 *
 * Schema rules of migration V69: the class designer draft (unit_design), its text sources (unit_design_source) and the
 * per-institution switch (designer_access). Runs against the owner connection (Flyway credentials) so the shape rules
 * are checked without the row-level security getting in the way; the RLS itself is checked with the application role.
 */
class V69MigrationTest extends AbstractIntegrationTest {

    @Autowired Environment env;

    SingleConnectionDataSource ds;
    JdbcTemplate j;
    UUID tenant;
    UUID course;
    UUID section;

    @BeforeEach
    void seed() {
        ds = new SingleConnectionDataSource(env.getRequiredProperty("spring.flyway.url"),
                env.getRequiredProperty("spring.flyway.user"), env.getRequiredProperty("spring.flyway.password"), true);
        j = new JdbcTemplate(ds);
        tenant = UUID.randomUUID();
        j.update("INSERT INTO tenant(id, slug, name, status) VALUES (?, ?, 'V69', 'ACTIVE')", tenant, "v69" + tenant.toString().substring(0, 8));
        j.queryForObject("SELECT set_config('app.tenant_id', ?, false)", String.class, tenant.toString());
        course = UUID.randomUUID();
        section = UUID.randomUUID();
        seedCourse(tenant, course, section, "C1");
    }

    @AfterEach
    void cleanUp() {
        j.queryForObject("SELECT set_config('app.tenant_id', ?, false)", String.class, tenant.toString());
        j.update("DELETE FROM tenant WHERE id = ?", tenant);
        ds.destroy();
    }

    /** Seeds a course with one unit under the given institution; the node path must be unique per institution. */
    private void seedCourse(UUID tenantId, UUID courseId, UUID sectionId, String shortName) {
        Long node = j.queryForObject("INSERT INTO scope_node(tenant_id, level, path) VALUES (?, 10, ?::ltree) RETURNING id", Long.class,
                tenantId, shortName.toLowerCase());
        j.update("INSERT INTO course(id, tenant_id, node_id, short_name, full_name) VALUES (?, ?, ?, ?, ?)", courseId, tenantId, node, shortName,
                "Course " + shortName);
        j.update("INSERT INTO course_section(id, tenant_id, course_id, title, position) VALUES (?, ?, ?, 'S1', 0)", sectionId, tenantId, courseId);
    }

    private static final String[] FULL_BLOCKS = {"RESOURCES", "ACTIVITIES", "ASSESSMENT", "PROJECT", "LIVE"};

    /** Inserts a design row for the section with valid defaults except for the one column the test changes. */
    private int design(UUID sectionId, String objective, int weeks, String language, String tone, String[] blocks) {
        return j.update("""
                INSERT INTO unit_design(section_id, tenant_id, course_id, objective, duration_weeks, level, language, tone, blocks)
                VALUES (?, ?, ?, ?, ?, '10th grade', ?, ?, ?)""",
                ps -> {
                    ps.setObject(1, sectionId);
                    ps.setObject(2, tenant);
                    ps.setObject(3, course);
                    ps.setString(4, objective);
                    ps.setInt(5, weeks);
                    ps.setString(6, language);
                    ps.setString(7, tone);
                    ps.setArray(8, ps.getConnection().createArrayOf("text", blocks));
                });
    }

    private int validDesign(UUID sectionId) {
        return design(sectionId, "Understand fractions", 2, "es", "WARM", FULL_BLOCKS);
    }

    private int source(UUID sectionId, String kind, String title, String body) {
        return j.update("INSERT INTO unit_design_source(id, tenant_id, section_id, kind, title, body) VALUES (?, ?, ?, ?, ?, ?)",
                UUID.randomUUID(), tenant, sectionId, kind, title, body);
    }

    @Test
    void unitDesignRejectsOutOfRangeValues() {
        UUID s = section;
        assertThatThrownBy(() -> design(s, "ok", 0, "es", "WARM", FULL_BLOCKS)).as("duration 0").isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> design(s, "ok", 9, "es", "WARM", FULL_BLOCKS)).as("duration 9").isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> design(s, "ok", 2, "fr", "WARM", FULL_BLOCKS)).as("language fr").isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> design(s, "ok", 2, "es", "LOUD", FULL_BLOCKS)).as("tone LOUD").isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> design(s, "ok", 2, "es", "WARM", new String[0])).as("empty blocks").isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> design(s, "ok", 2, "es", "WARM", new String[] {"RESOURCES", "POETRY"})).as("unknown block")
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> design(s, "x".repeat(2001), 2, "es", "WARM", FULL_BLOCKS)).as("objective 2001")
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> j.update("""
                INSERT INTO unit_design(section_id, tenant_id, course_id, objective, duration_weeks, level, language, tone, blocks)
                VALUES (?, ?, ?, 'ok', 2, ?, 'es', 'WARM', '{RESOURCES}')""", s, tenant, course, "l".repeat(61))).as("level 61")
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(j.queryForObject("SELECT count(*) FROM unit_design WHERE tenant_id = ?", Integer.class, tenant)).isZero();

        // the boundaries pass
        assertThat(design(s, "x".repeat(2000), 8, "en", "MOTIVATING", new String[] {"LIVE"})).isEqualTo(1);
        assertThat(j.queryForObject("SELECT duration_weeks || language || tone || cardinality(blocks) || (brief_saved_at IS NULL) FROM unit_design WHERE section_id = ?",
                String.class, s)).isEqualTo("8enMOTIVATING1true");
    }

    @Test
    void sourceLimitsAreChecked() {
        validDesign(section);
        assertThat(source(section, "TEXT", "t", "b")).isEqualTo(1);
        assertThat(source(section, "TEXT", "t".repeat(120), "b".repeat(20_000))).isEqualTo(1);
        assertThatThrownBy(() -> source(section, "TEXT", "", "body")).as("empty title").isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> source(section, "TEXT", "t".repeat(121), "body")).as("title 121").isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> source(section, "TEXT", "title", "")).as("empty text").isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> source(section, "TEXT", "title", "b".repeat(20_001))).as("text 20001").isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> source(section, "FILE", "title", "body")).as("kind FILE").isInstanceOf(DataIntegrityViolationException.class);
        assertThat(j.queryForObject("SELECT count(*) FROM unit_design_source WHERE section_id = ?", Integer.class, section)).isEqualTo(2);
    }

    @Test
    void sourceNeedsItsDesignRow() {
        assertThatThrownBy(() -> source(section, "TEXT", "title", "body")).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void designRowCannotPointToAnotherCourse() {
        UUID otherCourse = UUID.randomUUID();
        seedCourse(tenant, otherCourse, UUID.randomUUID(), "C2");
        // the unit belongs to course C1: declaring it under C2 breaks the composite FK (section_id, course_id)
        assertThatThrownBy(() -> j.update("""
                INSERT INTO unit_design(section_id, tenant_id, course_id, objective, duration_weeks, level, language, tone, blocks)
                VALUES (?, ?, ?, 'ok', 2, 'l', 'es', 'WARM', '{RESOURCES}')""", section, tenant, otherCourse))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(validDesign(section)).isEqualTo(1);
    }

    @Test
    void deletingTheSectionDeletesDraftAndSources() {
        validDesign(section);
        source(section, "TEXT", "one", "body");
        source(section, "TEXT", "two", "body");
        j.update("DELETE FROM course_section WHERE id = ?", section);
        assertThat(j.queryForObject("SELECT count(*) FROM unit_design WHERE tenant_id = ?", Integer.class, tenant)).isZero();
        assertThat(j.queryForObject("SELECT count(*) FROM unit_design_source WHERE tenant_id = ?", Integer.class, tenant)).isZero();
    }

    @Test
    void deletingTheDraftDeletesItsSources() {
        validDesign(section);
        source(section, "TEXT", "one", "body");
        j.update("DELETE FROM unit_design WHERE section_id = ?", section);
        assertThat(j.queryForObject("SELECT count(*) FROM unit_design_source WHERE tenant_id = ?", Integer.class, tenant)).isZero();
    }

    @Test
    void designerAccessIsOffByDefaultAndCascadesWithTheTenant() {
        UUID other = UUID.randomUUID();
        j.update("INSERT INTO tenant(id, slug, name, status) VALUES (?, ?, 'V69b', 'ACTIVE')", other, "v69b" + other.toString().substring(0, 8));
        j.update("INSERT INTO designer_access(tenant_id) VALUES (?)", other);
        assertThat(j.queryForObject("SELECT enabled FROM designer_access WHERE tenant_id = ?", Boolean.class, other)).isFalse();
        assertThatThrownBy(() -> j.update("INSERT INTO designer_access(tenant_id) VALUES (?)", other)).as("one row per institution")
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> j.update("INSERT INTO designer_access(tenant_id) VALUES (?)", UUID.randomUUID())).as("tenant must exist")
                .isInstanceOf(DataIntegrityViolationException.class);
        j.update("UPDATE designer_access SET enabled = true WHERE tenant_id = ?", other);
        assertThat(j.queryForObject("SELECT enabled FROM designer_access WHERE tenant_id = ?", Boolean.class, other)).isTrue();
        j.update("DELETE FROM tenant WHERE id = ?", other);
        assertThat(j.queryForObject("SELECT count(*) FROM designer_access WHERE tenant_id = ?", Integer.class, other)).isZero();
    }

    @Test
    void newTablesAreProtectedByForcedRls() {
        List<String> forced = j.queryForList("""
                SELECT relname FROM pg_class WHERE relname IN ('unit_design', 'unit_design_source', 'designer_access')
                  AND relkind = 'r' AND relrowsecurity AND relforcerowsecurity ORDER BY 1""", String.class);
        assertThat(forced).containsExactly("designer_access", "unit_design", "unit_design_source");
        List<String> policies = j.queryForList("""
                SELECT tablename FROM pg_policies WHERE policyname = 'tenant_isolation'
                  AND tablename IN ('unit_design', 'unit_design_source', 'designer_access') ORDER BY 1""", String.class);
        assertThat(policies).containsExactly("designer_access", "unit_design", "unit_design_source");

        validDesign(section);
        source(section, "TEXT", "one", "body");
        j.update("INSERT INTO designer_access(tenant_id, enabled) VALUES (?, true)", tenant);

        // the owner is a superuser and skips the RLS: the functional check runs with the application role
        SingleConnectionDataSource appDs = new SingleConnectionDataSource(env.getRequiredProperty("spring.datasource.url"),
                env.getRequiredProperty("spring.datasource.username"), env.getRequiredProperty("spring.datasource.password"), true);
        try {
            JdbcTemplate app = new JdbcTemplate(appDs);
            app.queryForObject("SELECT set_config('app.tenant_id', ?, false)", String.class, tenant.toString());
            for (String table : List.of("unit_design", "unit_design_source", "designer_access")) {
                assertThat(app.queryForObject("SELECT count(*) FROM " + table, Integer.class)).as("own rows in %s", table).isEqualTo(1);
            }
            app.queryForObject("SELECT set_config('app.tenant_id', ?, false)", String.class, UUID.randomUUID().toString());
            for (String table : List.of("unit_design", "unit_design_source", "designer_access")) {
                assertThat(app.queryForObject("SELECT count(*) FROM " + table, Integer.class)).as("other institution in %s", table).isZero();
            }
        } finally {
            appDs.destroy();
        }
    }
}
