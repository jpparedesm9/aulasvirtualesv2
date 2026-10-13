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

/** V22: vectores de mensajes (forum_post_embedding) y producto escalar forum_dot. */
class V22MigrationTest extends AbstractIntegrationTest {

    @Autowired Environment env;

    SingleConnectionDataSource ds;
    JdbcTemplate j;
    UUID tenant;
    UUID tenant2;
    UUID user;
    UUID course;

    @BeforeEach
    void seed() {
        ds = new SingleConnectionDataSource(env.getRequiredProperty("spring.flyway.url"),
                env.getRequiredProperty("spring.flyway.user"), env.getRequiredProperty("spring.flyway.password"), true);
        j = new JdbcTemplate(ds);
        tenant = UUID.randomUUID();
        j.update("INSERT INTO tenant(id, slug, name, status) VALUES (?, ?, 'V22', 'ACTIVE')", tenant, "v22" + tenant.toString().substring(0, 8));
        setTenant(tenant);
        user = UUID.randomUUID();
        j.update("INSERT INTO app_user(id, tenant_id, username, email, status, display_name) VALUES (?, ?, 'ana', 'ana@v22.test', 'ACTIVE', 'ana')",
                user, tenant);
        course = UUID.randomUUID();
        Long node = j.queryForObject("INSERT INTO scope_node(tenant_id, level, path) VALUES (?, 10, 'c'::ltree) RETURNING id", Long.class, tenant);
        j.update("INSERT INTO course(id, tenant_id, node_id, short_name, full_name) VALUES (?, ?, ?, 'C1', 'Curso 1')", course, tenant, node);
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

    private UUID space() {
        UUID id = UUID.randomUUID();
        j.update("INSERT INTO forum_space(id, tenant_id, course_id, kind) VALUES (?, ?, ?, 'WALL')", id, tenant, course);
        return id;
    }

    private UUID post(UUID space) {
        UUID topic = UUID.randomUUID();
        j.update("INSERT INTO forum_topic(id, tenant_id, space_id, category, author_id, title) VALUES (?, ?, ?, 'GENERAL', ?, 'T')",
                topic, tenant, space, user);
        UUID id = UUID.randomUUID();
        j.update("INSERT INTO forum_post(id, tenant_id, topic_id, parent_id, depth, author_id, body) VALUES (?, ?, ?, NULL, 0, ?, 'x')",
                id, tenant, topic, user);
        return id;
    }

    private void embed(UUID post, UUID space, int dimensions, String vector, double norm) {
        j.update("INSERT INTO forum_post_embedding(post_id, tenant_id, space_id, model_id, dimensions, vector, norm, text_hash) "
                + "VALUES (?, ?, ?, 'm', ?, ?::real[], ?, '\\x00'::bytea)", post, tenant, space, dimensions, vector, norm);
    }

    private int count(String sql, Object... args) {
        return j.queryForObject(sql, Integer.class, args);
    }

    private Double dot(String a, String b) {
        return j.queryForObject("SELECT forum_dot(" + a + "::real[], " + b + "::real[])", Double.class);
    }

    @Test
    void forumDotComputesTheDotProduct() {
        assertThat(dot("'{1,2,3}'", "'{4,5,6}'")).isEqualTo(32.0);
        assertThat(dot("'{1,0}'", "'{0,1}'")).isZero();
    }

    @Test
    void forumDotOfDifferentLengthsIsNull() {
        assertThat(dot("'{1,2,3}'", "'{1,2}'")).isNull();
    }

    @Test
    void forumDotIsNullForNullInput() {
        assertThat(dot("NULL", "'{1,2}'")).isNull();
        assertThat(dot("'{1,2}'", "NULL")).isNull();
    }

    @Test
    void dimensionsMustMatchTheVectorLength() {
        UUID sp = space();
        UUID p = post(sp);
        assertThatThrownBy(() -> embed(p, sp, 3, "{1,2}", 1.0)).isInstanceOf(DataIntegrityViolationException.class);
        embed(p, sp, 2, "{1,2}", 1.0);
        assertThat(count("SELECT count(*) FROM forum_post_embedding WHERE post_id = ?", p)).isEqualTo(1);
    }

    @Test
    void normMustBePositive() {
        UUID sp = space();
        UUID p = post(sp);
        assertThatThrownBy(() -> embed(p, sp, 2, "{1,2}", 0)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> embed(p, sp, 2, "{1,2}", -1)).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void deletingThePostDeletesItsEmbedding() {
        UUID sp = space();
        UUID p = post(sp);
        embed(p, sp, 2, "{1,2}", 1.0);
        j.update("DELETE FROM forum_post WHERE id = ?", p);
        assertThat(count("SELECT count(*) FROM forum_post_embedding WHERE post_id = ?", p)).isZero();
    }

    @Test
    void deletingTheSpaceDeletesItsEmbeddings() {
        UUID sp = space();
        UUID p1 = post(sp);
        UUID p2 = post(sp);
        embed(p1, sp, 2, "{1,2}", 1.0);
        embed(p2, sp, 2, "{3,4}", 1.0);
        assertThat(count("SELECT count(*) FROM forum_post_embedding WHERE space_id = ?", sp)).isEqualTo(2);
        j.update("DELETE FROM forum_space WHERE id = ?", sp);
        assertThat(count("SELECT count(*) FROM forum_post_embedding WHERE space_id = ?", sp)).isZero();
    }

    @Test
    void rlsHidesOtherTenantsRows() {
        UUID sp = space();
        UUID p = post(sp);
        embed(p, sp, 2, "{1,2}", 1.0);

        tenant2 = UUID.randomUUID();
        j.update("INSERT INTO tenant(id, slug, name, status) VALUES (?, ?, 'V22b', 'ACTIVE')", tenant2, "v22b" + tenant2.toString().substring(0, 8));
        setTenant(tenant2);
        UUID user2 = UUID.randomUUID();
        j.update("INSERT INTO app_user(id, tenant_id, username, email, status, display_name) VALUES (?, ?, 'eva', 'eva@v22.test', 'ACTIVE', 'eva')",
                user2, tenant2);
        UUID course2 = UUID.randomUUID();
        Long node2 = j.queryForObject("INSERT INTO scope_node(tenant_id, level, path) VALUES (?, 10, 'c2'::ltree) RETURNING id", Long.class, tenant2);
        j.update("INSERT INTO course(id, tenant_id, node_id, short_name, full_name) VALUES (?, ?, ?, 'C2', 'Curso 2')", course2, tenant2, node2);
        UUID sp2 = UUID.randomUUID();
        j.update("INSERT INTO forum_space(id, tenant_id, course_id, kind) VALUES (?, ?, ?, 'WALL')", sp2, tenant2, course2);
        UUID topic2 = UUID.randomUUID();
        j.update("INSERT INTO forum_topic(id, tenant_id, space_id, category, author_id, title) VALUES (?, ?, ?, 'GENERAL', ?, 'T')",
                topic2, tenant2, sp2, user2);
        UUID p2 = UUID.randomUUID();
        j.update("INSERT INTO forum_post(id, tenant_id, topic_id, parent_id, depth, author_id, body) VALUES (?, ?, ?, NULL, 0, ?, 'x')",
                p2, tenant2, topic2, user2);
        j.update("INSERT INTO forum_post_embedding(post_id, tenant_id, space_id, model_id, dimensions, vector, norm, text_hash) "
                + "VALUES (?, ?, ?, 'm', 2, '{1,2}', 1, '\\x00'::bytea)", p2, tenant2, sp2);

        // el dueño es SUPERUSER y se salta la RLS: la comprobación funcional se hace con el rol de la aplicación
        SingleConnectionDataSource appDs = new SingleConnectionDataSource(env.getRequiredProperty("spring.datasource.url"),
                env.getRequiredProperty("spring.datasource.username"), env.getRequiredProperty("spring.datasource.password"), true);
        try {
            JdbcTemplate app = new JdbcTemplate(appDs);
            app.queryForObject("SELECT set_config('app.tenant_id', ?, false)", String.class, tenant.toString());
            assertThat(app.queryForObject("SELECT count(*) FROM forum_post_embedding WHERE post_id = ?", Integer.class, p)).isEqualTo(1);
            assertThat(app.queryForObject("SELECT count(*) FROM forum_post_embedding WHERE post_id = ?", Integer.class, p2)).isZero();
            assertThatThrownBy(() -> app.update("INSERT INTO forum_post_embedding(post_id, tenant_id, space_id, model_id, dimensions, vector, norm, text_hash) "
                    + "VALUES (?, ?, ?, 'm', 2, '{1,2}', 1, '\\x00'::bytea)", UUID.randomUUID(), tenant2, UUID.randomUUID()))
                    .isInstanceOf(org.springframework.dao.DataAccessException.class)
                    .rootCause().hasMessageContaining("row-level security");
            app.queryForObject("SELECT set_config('app.tenant_id', ?, false)", String.class, tenant2.toString());
            assertThat(app.queryForObject("SELECT count(*) FROM forum_post_embedding WHERE post_id = ?", Integer.class, p2)).isEqualTo(1);
            assertThat(app.queryForObject("SELECT count(*) FROM forum_post_embedding WHERE post_id = ?", Integer.class, p)).isZero();
        } finally {
            appDs.destroy();
        }
    }

    @Test
    void spaceModelIndexExists() {
        assertThat(j.queryForList("SELECT indexdef FROM pg_indexes WHERE indexname = 'forum_post_embedding_space_idx'", String.class))
                .singleElement().satisfies(d -> assertThat(d).contains("(space_id, model_id)"));
    }
}
