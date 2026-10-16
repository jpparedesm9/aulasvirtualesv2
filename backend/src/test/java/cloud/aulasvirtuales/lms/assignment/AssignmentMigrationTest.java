package cloud.aulasvirtuales.lms.assignment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

/** V24: ítems ASSIGNMENT, propósito ASSIGNMENT_SUBMISSION y tablas assignment_activity / assignment_submission(_file). */
class AssignmentMigrationTest extends AbstractIntegrationTest {

    @Autowired Environment env;

    SingleConnectionDataSource ds;
    JdbcTemplate j;
    UUID tenant;
    UUID user;
    UUID course;
    UUID section;
    int nextPosition = 0;

    @BeforeEach
    void seed() {
        ds = new SingleConnectionDataSource(env.getRequiredProperty("spring.flyway.url"),
                env.getRequiredProperty("spring.flyway.user"), env.getRequiredProperty("spring.flyway.password"), true);
        j = new JdbcTemplate(ds);
        tenant = UUID.randomUUID();
        j.update("INSERT INTO tenant(id, slug, name, status) VALUES (?, ?, 'V24', 'ACTIVE')", tenant, "v24" + tenant.toString().substring(0, 8));
        setTenant(tenant);
        user = UUID.randomUUID();
        j.update("INSERT INTO app_user(id, tenant_id, username, email, status, display_name) VALUES (?, ?, 'ana', 'ana@v24.test', 'ACTIVE', 'ana')",
                user, tenant);
        course = UUID.randomUUID();
        Long node = j.queryForObject("INSERT INTO scope_node(tenant_id, level, path) VALUES (?, 10, 'c'::ltree) RETURNING id", Long.class, tenant);
        j.update("INSERT INTO course(id, tenant_id, node_id, short_name, full_name) VALUES (?, ?, ?, 'C1', 'Curso 1')", course, tenant, node);
        section = UUID.randomUUID();
        j.update("INSERT INTO course_section(id, tenant_id, course_id, title, position) VALUES (?, ?, ?, 'S1', 0)", section, tenant, course);
    }

    @AfterEach
    void cleanUp() {
        setTenant(tenant);
        j.update("DELETE FROM asset WHERE tenant_id = ?", tenant);
        j.update("DELETE FROM tenant WHERE id = ?", tenant);
        ds.destroy();
    }

    private void setTenant(UUID t) {
        j.queryForObject("SELECT set_config('app.tenant_id', ?, false)", String.class, t.toString());
    }

    private UUID item(String kind) {
        UUID id = UUID.randomUUID();
        j.update("INSERT INTO course_item(id, tenant_id, course_id, section_id, kind, title, position) VALUES (?, ?, ?, ?, ?, 'Tarea', ?)",
                id, tenant, course, section, kind, nextPosition++);
        return id;
    }

    private void activity(UUID item, String openAt, String dueAt, String cutoffAt, String maxPoints, boolean files, boolean text, boolean link, int maxFiles) {
        j.update("INSERT INTO assignment_activity(item_id, tenant_id, instructions, accept_files, accept_text, accept_link, max_files, open_at, due_at, cutoff_at, max_points) "
                + "VALUES (?, ?, 'Consigna', ?, ?, ?, ?, ?::timestamptz, ?::timestamptz, ?::timestamptz, ?::numeric)",
                item, tenant, files, text, link, maxFiles, openAt, dueAt, cutoffAt, maxPoints);
    }

    private void activity(UUID item) {
        activity(item, null, null, null, "100", true, true, true, 3);
    }

    private void submission(UUID item, UUID owner, String points) {
        j.update("INSERT INTO assignment_submission(id, tenant_id, item_id, user_id, submitted_at, updated_at, points, graded_at) "
                + "VALUES (?, ?, ?, ?, now(), now(), ?::numeric, CASE WHEN ?::numeric IS NULL THEN NULL ELSE now() END)",
                UUID.randomUUID(), tenant, item, owner, points, points);
    }

    @Test
    void assignmentItemHasNoOtherReferences() {
        assertThat(item("ASSIGNMENT")).isNotNull();
        assertThatThrownBy(() -> j.update(
                "INSERT INTO course_item(id, tenant_id, course_id, section_id, kind, title, position, page_html, page_doc) VALUES (?, ?, ?, ?, 'ASSIGNMENT', 'T', ?, '<p>x</p>', '{}'::jsonb)",
                UUID.randomUUID(), tenant, course, section, nextPosition++)).isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("course_item_kind_ck");
        assertThat(item("FORUM")).isNotNull();   // FORUM sigue igual
        assertThatThrownBy(() -> item("OTHER")).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void assetPurposeAcceptsAssignmentSubmissionOnly() {
        for (String purpose : new String[] {"ASSIGNMENT_SUBMISSION", "COURSE_MATERIAL"}) {
            j.update("INSERT INTO asset(id, tenant_id, storage_key, content_type, size_bytes, original_filename, visibility, status, owner_user_id, purpose) "
                    + "VALUES (?, ?, ?, 'text/plain', 1, 'a.txt', 'PRIVATE', 'READY', ?, ?)", UUID.randomUUID(), tenant, "k/" + UUID.randomUUID(), user, purpose);
        }
        assertThatThrownBy(() -> j.update("INSERT INTO asset(id, tenant_id, storage_key, content_type, size_bytes, original_filename, visibility, status, owner_user_id, purpose) "
                + "VALUES (?, ?, ?, 'text/plain', 1, 'a.txt', 'PRIVATE', 'READY', ?, 'OTRO')", UUID.randomUUID(), tenant, "k/" + UUID.randomUUID(), user))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void activityConstraints() {
        activity(item("ASSIGNMENT"));
        activity(item("ASSIGNMENT"), "2030-01-01T00:00:00Z", "2030-01-02T00:00:00Z", "2030-01-03T00:00:00Z", "10.5", false, true, false, 1);
        activity(item("ASSIGNMENT"), null, null, null, "1000", true, false, false, 10);
        assertThatThrownBy(() -> activity(item("ASSIGNMENT"), "2030-01-02T00:00:00Z", "2030-01-01T00:00:00Z", null, "10", true, true, true, 3))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> activity(item("ASSIGNMENT"), null, "2030-01-02T00:00:00Z", "2030-01-01T00:00:00Z", "10", true, true, true, 3))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> activity(item("ASSIGNMENT"), null, null, null, "0", true, true, true, 3))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> activity(item("ASSIGNMENT"), null, null, null, "10", false, false, false, 3))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> activity(item("ASSIGNMENT"), null, null, null, "10", true, true, true, 0))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> activity(item("ASSIGNMENT"), null, null, null, "10", true, true, true, 11))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void submissionConstraints() {
        UUID item = item("ASSIGNMENT");
        activity(item);
        submission(item, user, null);
        assertThatThrownBy(() -> submission(item, user, null)).isInstanceOf(DataIntegrityViolationException.class);
        UUID other = UUID.randomUUID();
        j.update("INSERT INTO app_user(id, tenant_id, username, email, status, display_name) VALUES (?, ?, 'bruno', 'b@v24.test', 'ACTIVE', 'bruno')",
                other, tenant);
        assertThatThrownBy(() -> submission(item, other, "-1")).isInstanceOf(DataIntegrityViolationException.class);
        submission(item, other, "0");
    }

    @Test
    void deletingTheItemCascadesEverything() {
        UUID item = item("ASSIGNMENT");
        activity(item);
        submission(item, user, null);
        j.update("DELETE FROM course_item WHERE id = ?", item);
        assertThat(j.queryForObject("SELECT count(*) FROM assignment_activity WHERE tenant_id = ?", Integer.class, tenant)).isZero();
        assertThat(j.queryForObject("SELECT count(*) FROM assignment_submission WHERE tenant_id = ?", Integer.class, tenant)).isZero();
    }

    @Test
    void tablesHaveForcedRlsAndOtherTenantSeesNothing() {
        for (String table : new String[] {"assignment_activity", "assignment_submission", "assignment_submission_file"}) {
            Map<String, Object> rel = j.queryForMap("SELECT relrowsecurity, relforcerowsecurity FROM pg_class WHERE oid = ?::regclass", "public." + table);
            assertThat(rel.get("relrowsecurity")).as(table).isEqualTo(true);
            assertThat(rel.get("relforcerowsecurity")).as(table).isEqualTo(true);
        }
        UUID item = item("ASSIGNMENT");
        activity(item);
        submission(item, user, null);
        // el dueño es SUPERUSER y se salta la RLS: la comprobación funcional se hace con el rol de la aplicación
        SingleConnectionDataSource appDs = new SingleConnectionDataSource(env.getRequiredProperty("spring.datasource.url"),
                env.getRequiredProperty("spring.datasource.username"), env.getRequiredProperty("spring.datasource.password"), true);
        try {
            JdbcTemplate app = new JdbcTemplate(appDs);
            app.queryForObject("SELECT set_config('app.tenant_id', ?, false)", String.class, tenant.toString());
            assertThat(app.queryForObject("SELECT count(*) FROM assignment_activity", Integer.class)).isEqualTo(1);
            assertThat(app.queryForObject("SELECT count(*) FROM assignment_submission", Integer.class)).isEqualTo(1);
            app.queryForObject("SELECT set_config('app.tenant_id', ?, false)", String.class, UUID.randomUUID().toString());
            assertThat(app.queryForObject("SELECT count(*) FROM assignment_activity", Integer.class)).isZero();
            assertThat(app.queryForObject("SELECT count(*) FROM assignment_submission", Integer.class)).isZero();
        } finally {
            appDs.destroy();
        }
    }
}
