package cloud.aulasvirtuales.lms.forum;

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

/** V19: espacios ACTIVITY, tabla forum_activity, respuesta aceptada, tema semilla y ítems FORUM. */
class V19MigrationTest extends AbstractIntegrationTest {

    @Autowired Environment env;

    SingleConnectionDataSource ds;
    JdbcTemplate j;
    UUID tenant;
    UUID user;
    UUID course;
    UUID section;
    UUID wall;
    UUID wallTopic;
    UUID wallPost;

    @BeforeEach
    void seed() {
        ds = new SingleConnectionDataSource(env.getRequiredProperty("spring.flyway.url"),
                env.getRequiredProperty("spring.flyway.user"), env.getRequiredProperty("spring.flyway.password"), true);
        j = new JdbcTemplate(ds);
        tenant = UUID.randomUUID();
        j.update("INSERT INTO tenant(id, slug, name, status) VALUES (?, ?, 'V19', 'ACTIVE')", tenant, "v19" + tenant.toString().substring(0, 8));
        setTenant(tenant);
        user = UUID.randomUUID();
        j.update("INSERT INTO app_user(id, tenant_id, username, email, status, display_name) VALUES (?, ?, 'ana', 'ana@v19.test', 'ACTIVE', 'ana')",
                user, tenant);
        course = UUID.randomUUID();
        Long node = j.queryForObject("INSERT INTO scope_node(tenant_id, level, path) VALUES (?, 10, 'c'::ltree) RETURNING id", Long.class, tenant);
        j.update("INSERT INTO course(id, tenant_id, node_id, short_name, full_name) VALUES (?, ?, ?, 'C1', 'Curso 1')", course, tenant, node);
        section = UUID.randomUUID();
        j.update("INSERT INTO course_section(id, tenant_id, course_id, title, position) VALUES (?, ?, ?, 'S1', 0)", section, tenant, course);
        wall = space("WALL");
        wallTopic = topic(wall, false);
        wallPost = post(wallTopic, 0, null);
    }

    @AfterEach
    void cleanUp() {
        setTenant(tenant);
        j.update("DELETE FROM tenant WHERE id = ?", tenant);
        ds.destroy();
    }

    private void setTenant(UUID t) {
        j.queryForObject("SELECT set_config('app.tenant_id', ?, false)", String.class, t.toString());
    }

    private UUID space(String kind) {
        UUID id = UUID.randomUUID();
        j.update("INSERT INTO forum_space(id, tenant_id, course_id, kind) VALUES (?, ?, ?, ?)", id, tenant, course, kind);
        return id;
    }

    private UUID topic(UUID space, boolean seed) {
        UUID id = UUID.randomUUID();
        j.update("INSERT INTO forum_topic(id, tenant_id, space_id, category, author_id, title, seed) VALUES (?, ?, ?, 'GENERAL', ?, 'T', ?)",
                id, tenant, space, user, seed);
        return id;
    }

    private UUID post(UUID topic, int depth, UUID parent) {
        UUID id = UUID.randomUUID();
        j.update("INSERT INTO forum_post(id, tenant_id, topic_id, parent_id, depth, author_id, body) VALUES (?, ?, ?, ?, ?, ?, 'x')",
                id, tenant, topic, parent, depth, user);
        return id;
    }

    private int nextPosition = 0;

    private UUID item(String kind, String linkUrl) {
        UUID id = UUID.randomUUID();
        j.update("INSERT INTO course_item(id, tenant_id, course_id, section_id, kind, title, position, link_url) VALUES (?, ?, ?, ?, ?, 'Foro', ?, ?)",
                id, tenant, course, section, kind, nextPosition++, linkUrl);
        return id;
    }

    private void activity(UUID space, UUID item, String policy, String dueAt, String closeAt) {
        j.update("INSERT INTO forum_activity(space_id, tenant_id, item_id, prompt, policy, due_at, close_at) VALUES (?, ?, ?, 'Consigna', ?, ?::timestamptz, ?::timestamptz)",
                space, tenant, item, policy, dueAt, closeAt);
    }

    @Test
    void wallIsStillUniquePerCourse() {
        assertThatThrownBy(() -> space("WALL")).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void severalActivitySpacesPerCourseAllowed() {
        space("ACTIVITY");
        space("ACTIVITY");
        assertThat(j.queryForObject("SELECT count(*) FROM forum_space WHERE course_id = ?", Integer.class, course)).isEqualTo(3);
    }

    @Test
    void activityKindRejectsUnknown() {
        assertThatThrownBy(() -> space("X")).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void policyRejectsUnknown() {
        for (String ok : new String[] {"OPEN", "SINGLE_DEBATE", "ONE_PER_STUDENT", "RESPOND_FIRST"}) {
            activity(space("ACTIVITY"), item("FORUM", null), ok, null, null);
        }
        assertThatThrownBy(() -> activity(space("ACTIVITY"), item("FORUM", null), "FREE", null, null))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> j.update("INSERT INTO forum_activity(space_id, tenant_id, item_id, prompt, policy) VALUES (?, ?, ?, '', 'OPEN')",
                space("ACTIVITY"), tenant, item("FORUM", null))).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void closeAtMustNotPrecedeDueAt() {
        activity(space("ACTIVITY"), item("FORUM", null), "OPEN", "2030-01-02T00:00:00Z", "2030-01-02T00:00:00Z");
        activity(space("ACTIVITY"), item("FORUM", null), "OPEN", null, "2030-01-01T00:00:00Z");
        assertThatThrownBy(() -> activity(space("ACTIVITY"), item("FORUM", null), "OPEN", "2030-01-02T00:00:00Z", "2030-01-01T00:00:00Z"))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void activityIsUniquePerItem() {
        UUID item = item("FORUM", null);
        activity(space("ACTIVITY"), item, "OPEN", null, null);
        assertThatThrownBy(() -> activity(space("ACTIVITY"), item, "OPEN", null, null)).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void deletingItemCascadesToActivityAndSpace() {
        UUID sp = space("ACTIVITY");
        UUID item = item("FORUM", null);
        activity(sp, item, "OPEN", null, null);
        UUID t = topic(sp, true);
        post(t, 0, null);
        j.update("DELETE FROM course_item WHERE id = ?", item);
        assertThat(j.queryForObject("SELECT count(*) FROM forum_activity WHERE tenant_id = ?", Integer.class, tenant)).isZero();
        // el ítem solo arrastra la actividad; el espacio lo borra el módulo forum al oír ItemDeleted
        assertThat(j.queryForObject("SELECT count(*) FROM forum_space WHERE id = ?", Integer.class, sp)).isEqualTo(1);
        j.update("DELETE FROM forum_space WHERE id = ?", sp);
        assertThat(j.queryForObject("SELECT count(*) FROM forum_topic WHERE space_id = ?", Integer.class, sp)).isZero();
    }

    @Test
    void deletingSpaceCascadesToActivity() {
        UUID sp = space("ACTIVITY");
        activity(sp, item("FORUM", null), "OPEN", null, null);
        j.update("DELETE FROM forum_space WHERE id = ?", sp);
        assertThat(j.queryForObject("SELECT count(*) FROM forum_activity WHERE tenant_id = ?", Integer.class, tenant)).isZero();
    }

    @Test
    void onlyOneAcceptedPostPerTopic() {
        UUID r1 = post(wallTopic, 1, wallPost);
        UUID r2 = post(wallTopic, 1, wallPost);
        j.update("UPDATE forum_post SET accepted_at = now(), accepted_by = ? WHERE id = ?", user, r1);
        assertThatThrownBy(() -> j.update("UPDATE forum_post SET accepted_at = now() WHERE id = ?", r2))
                .isInstanceOf(DataIntegrityViolationException.class);
        j.update("UPDATE forum_post SET accepted_at = NULL, accepted_by = NULL WHERE id = ?", r1);
        j.update("UPDATE forum_post SET accepted_at = now() WHERE id = ?", r2);
    }

    @Test
    void acceptedByIsClearedWhenUserIsDeleted() {
        UUID other = UUID.randomUUID();
        j.update("INSERT INTO app_user(id, tenant_id, username, email, status, display_name) VALUES (?, ?, 'bruno', 'b@v19.test', 'ACTIVE', 'bruno')",
                other, tenant);
        UUID r1 = post(wallTopic, 1, wallPost);
        j.update("UPDATE forum_post SET accepted_at = now(), accepted_by = ? WHERE id = ?", other, r1);
        j.update("DELETE FROM app_user WHERE id = ?", other);
        assertThat(j.queryForObject("SELECT count(*) FROM forum_post WHERE id = ? AND accepted_at IS NOT NULL AND accepted_by IS NULL",
                Integer.class, r1)).isEqualTo(1);
    }

    @Test
    void forumItemRejectsOtherReferences() {
        assertThatThrownBy(() -> item("FORUM", "https://x.test")).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> j.update(
                "INSERT INTO course_item(id, tenant_id, course_id, section_id, kind, title, position, page_html, page_doc) VALUES (?, ?, ?, ?, 'FORUM', 'F', ?, '<p>x</p>', '{}'::jsonb)",
                UUID.randomUUID(), tenant, course, section, nextPosition++)).isInstanceOf(DataIntegrityViolationException.class);
        assertThat(item("FORUM", null)).isNotNull();
        assertThatThrownBy(() -> item("OTHER", null)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> item("LINK", null)).isInstanceOf(DataIntegrityViolationException.class);
        item("LINK", "https://ok.test");
    }

    @Test
    void whenReadyStaysVideoOnly() {
        assertThatThrownBy(() -> j.update(
                "INSERT INTO course_item(id, tenant_id, course_id, section_id, kind, title, position, publish_when_ready) VALUES (?, ?, ?, ?, 'FORUM', 'F', ?, true)",
                UUID.randomUUID(), tenant, course, section, nextPosition++)).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void seedDefaultsToFalse() {
        assertThat(j.queryForObject("SELECT seed FROM forum_topic WHERE id = ?", Boolean.class, wallTopic)).isFalse();
        assertThat(j.queryForObject("SELECT seed FROM forum_topic WHERE id = ?", Boolean.class, topic(space("ACTIVITY"), true))).isTrue();
    }

    @Test
    void schedulerIndexesExist() {
        assertThat(j.queryForList("SELECT indexdef FROM pg_indexes WHERE tablename = 'forum_activity'", String.class))
                .anyMatch(d -> d.contains("(due_at)") && d.contains("reminder_sent_at IS NULL"))
                .anyMatch(d -> d.contains("(close_at)") && d.contains("closed_notified_at IS NULL"));
        assertThat(j.queryForList("SELECT indexdef FROM pg_indexes WHERE tablename = 'forum_topic'", String.class))
                .anyMatch(d -> d.contains("(space_id, author_id)") && d.contains("NOT seed"));
    }

    @Test
    void activityHasForcedRls() {
        Map<String, Object> rel = j.queryForMap("SELECT relrowsecurity, relforcerowsecurity FROM pg_class WHERE oid = 'public.forum_activity'::regclass");
        assertThat(rel.get("relrowsecurity")).isEqualTo(true);
        assertThat(rel.get("relforcerowsecurity")).isEqualTo(true);
        assertThat(j.queryForObject("SELECT count(*) FROM pg_policies WHERE tablename = 'forum_activity' AND policyname = 'tenant_isolation'", Integer.class))
                .isEqualTo(1);
    }

    @Test
    void rlsHidesActivityOfOtherTenant() {
        activity(space("ACTIVITY"), item("FORUM", null), "OPEN", null, null);
        // el dueño es SUPERUSER y se salta la RLS: la comprobación funcional se hace con el rol de la aplicación
        SingleConnectionDataSource appDs = new SingleConnectionDataSource(env.getRequiredProperty("spring.datasource.url"),
                env.getRequiredProperty("spring.datasource.username"), env.getRequiredProperty("spring.datasource.password"), true);
        try {
            JdbcTemplate app = new JdbcTemplate(appDs);
            app.queryForObject("SELECT set_config('app.tenant_id', ?, false)", String.class, tenant.toString());
            assertThat(app.queryForObject("SELECT count(*) FROM forum_activity", Integer.class)).isEqualTo(1);
            app.queryForObject("SELECT set_config('app.tenant_id', ?, false)", String.class, UUID.randomUUID().toString());
            assertThat(app.queryForObject("SELECT count(*) FROM forum_activity", Integer.class)).isZero();
        } finally {
            appDs.destroy();
        }
    }

    @Test
    void postsOfExistingWallSurviveMigration() {
        assertThat(j.queryForObject("SELECT count(*) FROM forum_space WHERE id = ? AND kind = 'WALL'", Integer.class, wall)).isEqualTo(1);
        assertThat(j.queryForObject("SELECT count(*) FROM forum_post WHERE id = ? AND accepted_at IS NULL", Integer.class, wallPost)).isEqualTo(1);
        assertThat(j.queryForObject("SELECT count(*) FROM forum_topic WHERE id = ? AND NOT seed", Integer.class, wallTopic)).isEqualTo(1);
    }
}
