package cloud.aulasvirtuales.lms.forum;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

/** V21: espacios VIDEO (forum_video) y el segundo del vídeo en los temas (forum_topic.video_second). */
class V21MigrationTest extends AbstractIntegrationTest {

    @Autowired Environment env;

    SingleConnectionDataSource ds;
    JdbcTemplate j;
    UUID tenant;
    UUID tenant2;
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
        j.update("INSERT INTO tenant(id, slug, name, status) VALUES (?, ?, 'V21', 'ACTIVE')", tenant, "v21" + tenant.toString().substring(0, 8));
        setTenant(tenant);
        user = UUID.randomUUID();
        j.update("INSERT INTO app_user(id, tenant_id, username, email, status, display_name) VALUES (?, ?, 'ana', 'ana@v21.test', 'ACTIVE', 'ana')",
                user, tenant);
        course = UUID.randomUUID();
        Long node = j.queryForObject("INSERT INTO scope_node(tenant_id, level, path) VALUES (?, 10, 'c'::ltree) RETURNING id", Long.class, tenant);
        j.update("INSERT INTO course(id, tenant_id, node_id, short_name, full_name) VALUES (?, ?, ?, 'C1', 'Curso 1')", course, tenant, node);
        section = UUID.randomUUID();
        j.update("INSERT INTO course_section(id, tenant_id, course_id, title, position) VALUES (?, ?, ?, 'S1', 0)", section, tenant, course);
    }

    @AfterEach
    void cleanUp() {
        for (UUID t : new UUID[] {tenant, tenant2}) {
            if (t != null) {
                setTenant(t);
                j.update("DELETE FROM tenant WHERE id = ?", t);
            }
        }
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

    private UUID item() {
        UUID id = UUID.randomUUID();
        j.update("INSERT INTO course_item(id, tenant_id, course_id, section_id, kind, title, position) VALUES (?, ?, ?, ?, 'FORUM', 'Vídeo', ?)",
                id, tenant, course, section, nextPosition++);
        return id;
    }

    private void video(UUID space, UUID item) {
        j.update("INSERT INTO forum_video(space_id, tenant_id, item_id) VALUES (?, ?, ?)", space, tenant, item);
    }

    private UUID topic(UUID space, Integer videoSecond) {
        UUID id = UUID.randomUUID();
        j.update("INSERT INTO forum_topic(id, tenant_id, space_id, category, author_id, title, video_second) VALUES (?, ?, ?, 'GENERAL', ?, 'T', ?)",
                id, tenant, space, user, videoSecond);
        return id;
    }

    private int count(String sql, Object... args) {
        return j.queryForObject(sql, Integer.class, args);
    }

    @Test
    void kindAcceptsVideoAndStillRejectsOthers() {
        space("VIDEO");
        space("ACTIVITY");
        space("WALL");
        assertThatThrownBy(() -> space("X")).isInstanceOf(DataIntegrityViolationException.class);
        assertThat(count("SELECT count(*) FROM forum_space WHERE course_id = ? AND kind = 'VIDEO'", course)).isEqualTo(1);
    }

    @Test
    void forumVideoIsUniquePerItem() {
        UUID item = item();
        video(space("VIDEO"), item);
        assertThatThrownBy(() -> video(space("VIDEO"), item)).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void deletingTheItemDeletesTheVideoSpaceAndItsTopics() {
        UUID sp = space("VIDEO");
        UUID item = item();
        video(sp, item);
        topic(sp, 12);
        // el ítem arrastra la fila forum_video; el espacio (y sus temas) lo borra el módulo forum al oír ItemDeleted
        j.update("DELETE FROM course_item WHERE id = ?", item);
        assertThat(count("SELECT count(*) FROM forum_video WHERE item_id = ?", item)).isZero();
        assertThat(count("SELECT count(*) FROM forum_space WHERE id = ?", sp)).isEqualTo(1);
        j.update("DELETE FROM forum_space WHERE id = ?", sp);
        assertThat(count("SELECT count(*) FROM forum_topic WHERE space_id = ?", sp)).isZero();
    }

    @Test
    void deletingTheCourseDeletesEverything() {
        UUID sp = space("VIDEO");
        UUID item = item();
        video(sp, item);
        topic(sp, 5);
        j.update("DELETE FROM course WHERE id = ?", course);
        assertThat(count("SELECT count(*) FROM forum_video WHERE space_id = ?", sp)).isZero();
        assertThat(count("SELECT count(*) FROM forum_space WHERE id = ?", sp)).isZero();
        assertThat(count("SELECT count(*) FROM forum_topic WHERE space_id = ?", sp)).isZero();
        assertThat(count("SELECT count(*) FROM course_item WHERE id = ?", item)).isZero();
    }

    @Test
    void videoSecondRejectsOutOfRangeValues() {
        UUID sp = space("VIDEO");
        assertThatThrownBy(() -> topic(sp, -1)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> topic(sp, 86400)).isInstanceOf(DataIntegrityViolationException.class);
        topic(sp, 0);
        topic(sp, 86399);
        assertThat(count("SELECT count(*) FROM forum_topic WHERE space_id = ?", sp)).isEqualTo(2);
    }

    @Test
    void videoSecondMayBeNullForExistingTopics() {
        UUID wall = space("WALL");
        UUID t = topic(wall, null);
        assertThat(count("SELECT count(*) FROM forum_topic WHERE id = ? AND video_second IS NULL", t)).isEqualTo(1);
    }

    @Test
    void rlsHidesOtherTenantsRows() {
        UUID sp = space("VIDEO");
        video(sp, item());

        tenant2 = UUID.randomUUID();
        j.update("INSERT INTO tenant(id, slug, name, status) VALUES (?, ?, 'V21b', 'ACTIVE')", tenant2, "v21b" + tenant2.toString().substring(0, 8));
        setTenant(tenant2);
        UUID user2 = UUID.randomUUID();
        j.update("INSERT INTO app_user(id, tenant_id, username, email, status, display_name) VALUES (?, ?, 'eva', 'eva@v21.test', 'ACTIVE', 'eva')",
                user2, tenant2);
        UUID course2 = UUID.randomUUID();
        Long node2 = j.queryForObject("INSERT INTO scope_node(tenant_id, level, path) VALUES (?, 10, 'c2'::ltree) RETURNING id", Long.class, tenant2);
        j.update("INSERT INTO course(id, tenant_id, node_id, short_name, full_name) VALUES (?, ?, ?, 'C2', 'Curso 2')", course2, tenant2, node2);
        UUID section2 = UUID.randomUUID();
        j.update("INSERT INTO course_section(id, tenant_id, course_id, title, position) VALUES (?, ?, ?, 'S2', 0)", section2, tenant2, course2);
        UUID item2 = UUID.randomUUID();
        j.update("INSERT INTO course_item(id, tenant_id, course_id, section_id, kind, title, position) VALUES (?, ?, ?, ?, 'FORUM', 'V', 0)",
                item2, tenant2, course2, section2);
        UUID sp2 = UUID.randomUUID();
        j.update("INSERT INTO forum_space(id, tenant_id, course_id, kind) VALUES (?, ?, ?, 'VIDEO')", sp2, tenant2, course2);
        j.update("INSERT INTO forum_video(space_id, tenant_id, item_id) VALUES (?, ?, ?)", sp2, tenant2, item2);

        // el dueño es SUPERUSER y se salta la RLS: la comprobación funcional se hace con el rol de la aplicación
        SingleConnectionDataSource appDs = new SingleConnectionDataSource(env.getRequiredProperty("spring.datasource.url"),
                env.getRequiredProperty("spring.datasource.username"), env.getRequiredProperty("spring.datasource.password"), true);
        try {
            JdbcTemplate app = new JdbcTemplate(appDs);
            app.queryForObject("SELECT set_config('app.tenant_id', ?, false)", String.class, tenant.toString());
            assertThat(app.queryForObject("SELECT count(*) FROM forum_video WHERE space_id = ?", Integer.class, sp)).isEqualTo(1);
            assertThat(app.queryForObject("SELECT count(*) FROM forum_video WHERE space_id = ?", Integer.class, sp2)).isZero();
            // inserción cruzada: fila del tenant 2 con la sesión del tenant 1
            assertThatThrownBy(() -> app.update("INSERT INTO forum_video(space_id, tenant_id, item_id) VALUES (?, ?, ?)",
                    UUID.randomUUID(), tenant2, UUID.randomUUID()))
                    .isInstanceOf(org.springframework.dao.DataAccessException.class)
                    .rootCause().hasMessageContaining("row-level security");
            app.queryForObject("SELECT set_config('app.tenant_id', ?, false)", String.class, tenant2.toString());
            assertThat(app.queryForObject("SELECT count(*) FROM forum_video WHERE space_id = ?", Integer.class, sp2)).isEqualTo(1);
            assertThat(app.queryForObject("SELECT count(*) FROM forum_video WHERE space_id = ?", Integer.class, sp)).isZero();
        } finally {
            appDs.destroy();
        }
    }

    @Test
    void topicVideoIndexIsPartial() {
        assertThat(j.queryForList("SELECT indexdef FROM pg_indexes WHERE indexname = 'forum_topic_video_idx'", String.class))
                .singleElement().satisfies(d -> assertThat(d).contains("(space_id, video_second, created_at, id)")
                        .contains("WHERE (video_second IS NOT NULL)"));
    }
}
