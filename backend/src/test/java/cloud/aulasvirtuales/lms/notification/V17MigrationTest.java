package cloud.aulasvirtuales.lms.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import java.util.List;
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

/** V17: avisos y preferencias con RLS forzada, CHECK de forma, únicos parciales y cascadas. */
class V17MigrationTest extends AbstractIntegrationTest {

    @Autowired Environment env;

    SingleConnectionDataSource ds;
    JdbcTemplate j;
    UUID tenant;
    UUID user;
    UUID course;

    @BeforeEach
    void seed() {
        // una sola conexión con app.tenant_id fijado: la RLS forzada se cumple también para el dueño
        ds = new SingleConnectionDataSource(env.getRequiredProperty("spring.flyway.url"),
                env.getRequiredProperty("spring.flyway.user"), env.getRequiredProperty("spring.flyway.password"), true);
        j = new JdbcTemplate(ds);
        tenant = UUID.randomUUID();
        j.update("INSERT INTO tenant(id, slug, name, status) VALUES (?, ?, 'V17', 'ACTIVE')", tenant, "v17" + tenant.toString().substring(0, 8));
        j.queryForObject("SELECT set_config('app.tenant_id', ?, false)", String.class, tenant.toString());
        user = newUser("ana");
        course = UUID.randomUUID();
        Long node = j.queryForObject("INSERT INTO scope_node(tenant_id, level, path) VALUES (?, 10, 'c'::ltree) RETURNING id", Long.class, tenant);
        j.update("INSERT INTO course(id, tenant_id, node_id, short_name, full_name) VALUES (?, ?, ?, 'C1', 'Curso 1')", course, tenant, node);
    }

    @AfterEach
    void cleanUp() {
        j.update("DELETE FROM tenant WHERE id = ?", tenant);  // arrastra todo por ON DELETE CASCADE
        ds.destroy();
    }

    private UUID newUser(String name) {
        UUID id = UUID.randomUUID();
        j.update("INSERT INTO app_user(id, tenant_id, username, email, status, display_name) VALUES (?, ?, ?, ?, 'ACTIVE', ?)",
                id, tenant, name, name + "@v17.test", name);
        return id;
    }

    private void notification(String link, String params) {
        j.update("INSERT INTO notification(id, tenant_id, user_id, type, link, params) VALUES (?, ?, ?, 'T', ?, ?::jsonb)",
                UUID.randomUUID(), tenant, user, link, params);
    }

    private void preference(String type, UUID courseId, String mode, UUID userId) {
        j.update("INSERT INTO notification_preference(id, tenant_id, user_id, type, course_id, mode) VALUES (?, ?, ?, ?, ?, ?)",
                UUID.randomUUID(), tenant, userId, type, courseId, mode);
    }

    @Test
    void bothTablesHaveForcedRls() {
        for (String table : List.of("notification", "notification_preference")) {
            Map<String, Object> rel = j.queryForMap(
                    "SELECT relrowsecurity, relforcerowsecurity FROM pg_class WHERE oid = ('public.' || ?)::regclass", table);
            assertThat(rel.get("relrowsecurity")).as(table).isEqualTo(true);
            assertThat(rel.get("relforcerowsecurity")).as(table).isEqualTo(true);
        }
    }

    @Test
    void notificationHasItsFourIndexes() {
        assertThat(j.queryForList("SELECT indexdef FROM pg_indexes WHERE tablename = 'notification' AND indexname <> 'notification_pkey'", String.class))
                .hasSize(4)
                .anyMatch(d -> d.contains("(user_id, created_at DESC, id DESC)"))
                .anyMatch(d -> d.contains("(user_id, created_at DESC)") && d.contains("WHERE (read_at IS NULL)"))
                .anyMatch(d -> d.contains("(created_at)"))
                .anyMatch(d -> d.contains("(course_id)") && d.contains("WHERE (course_id IS NOT NULL)"));
    }

    @Test
    void linkMustBeAnInternalPathUpTo512Chars() {
        notification(null, "[]");
        notification("/courses/1", "[]");
        notification("/" + "a".repeat(511), "[]");
        for (String bad : List.of("//evil.test", "http://x", "x".repeat(10), "/" + "a".repeat(512))) {
            assertThatThrownBy(() -> notification(bad, "[]")).as(bad).isInstanceOf(DataIntegrityViolationException.class);
        }
    }

    @Test
    void paramsMustBeAnArrayOfAtMostFiveElements() {
        notification(null, "[1,2,3,4,5]");
        assertThatThrownBy(() -> notification(null, "{}")).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> notification(null, "\"x\"")).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> notification(null, "[1,2,3,4,5,6]")).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void preferenceHasExactlyOneScopeAndAValidMode() {
        preference("T", null, "NONE", user);
        preference(null, course, "IN_APP", user);
        assertThatThrownBy(() -> preference("T2", course, "ALL", user)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> preference(null, null, "ALL", user)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> preference("T3", null, "MAYBE", user)).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void preferencesAreUniquePerUserAndScope() {
        preference("T", null, "ALL", user);
        preference(null, course, "ALL", user);
        assertThatThrownBy(() -> preference("T", null, "NONE", user)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> preference(null, course, "NONE", user)).isInstanceOf(DataIntegrityViolationException.class);
        UUID other = newUser("bruno");
        preference("T", null, "NONE", other);  // otro usuario sí puede
    }

    @Test
    void deletingTheUserDeletesItsNotificationsAndPreferences() {
        notification(null, "[]");
        preference("T", null, "ALL", user);
        j.update("DELETE FROM app_user WHERE id = ?", user);
        assertThat(j.queryForObject("SELECT count(*) FROM notification WHERE tenant_id = ?", Integer.class, tenant)).isZero();
        assertThat(j.queryForObject("SELECT count(*) FROM notification_preference WHERE tenant_id = ?", Integer.class, tenant)).isZero();
    }

    @Test
    void deletingTheCourseDeletesItsNotificationsAndCoursePreferencesOnly() {
        j.update("INSERT INTO notification(id, tenant_id, user_id, type, course_id) VALUES (?, ?, ?, 'T', ?)", UUID.randomUUID(), tenant, user, course);
        notification(null, "[]");  // sin curso: sobrevive
        preference(null, course, "NONE", user);
        preference("T", null, "NONE", user);  // por tipo: sobrevive
        j.update("DELETE FROM course WHERE id = ?", course);
        assertThat(j.queryForObject("SELECT count(*) FROM notification WHERE tenant_id = ?", Integer.class, tenant)).isEqualTo(1);
        assertThat(j.queryForObject("SELECT count(*) FROM notification_preference WHERE tenant_id = ?", Integer.class, tenant)).isEqualTo(1);
    }

    @Test
    void deletingTheActorNullsActorId() {
        UUID actor = newUser("actor");
        j.update("INSERT INTO notification(id, tenant_id, user_id, type, actor_id) VALUES (?, ?, ?, 'T', ?)", UUID.randomUUID(), tenant, user, actor);
        j.update("DELETE FROM app_user WHERE id = ?", actor);
        assertThat(j.queryForObject("SELECT count(*) FROM notification WHERE tenant_id = ? AND actor_id IS NULL", Integer.class, tenant)).isEqualTo(1);
    }
}
