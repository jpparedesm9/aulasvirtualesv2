package cloud.aulasvirtuales.lms.gamification;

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

/** V20: insignias (badge_award) y marcas de actividad (activity_mark) de la gamificación. */
class V20MigrationTest extends AbstractIntegrationTest {

    @Autowired Environment env;

    SingleConnectionDataSource ds;
    JdbcTemplate j;
    UUID tenant;
    UUID user;
    UUID tenant2;

    @BeforeEach
    void seed() {
        ds = new SingleConnectionDataSource(env.getRequiredProperty("spring.flyway.url"),
                env.getRequiredProperty("spring.flyway.user"), env.getRequiredProperty("spring.flyway.password"), true);
        j = new JdbcTemplate(ds);
        tenant = UUID.randomUUID();
        j.update("INSERT INTO tenant(id, slug, name, status) VALUES (?, ?, 'V20', 'ACTIVE')", tenant, "v20" + tenant.toString().substring(0, 8));
        setTenant(tenant);
        user = UUID.randomUUID();
        j.update("INSERT INTO app_user(id, tenant_id, username, email, status, display_name) VALUES (?, ?, 'ana', 'ana@v20.test', 'ACTIVE', 'ana')",
                user, tenant);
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

    private void badge(UUID t, UUID u, String code) {
        j.update("INSERT INTO badge_award(tenant_id, user_id, badge_code) VALUES (?, ?, ?)", t, u, code);
    }

    private void mark(UUID t, UUID u, UUID space, boolean onTime) {
        j.update("INSERT INTO activity_mark(tenant_id, user_id, space_id, on_time, first_post_at) VALUES (?, ?, ?, ?, now())", t, u, space, onTime);
    }

    @Test
    void badgeAwardRejectsUnknownCode() {
        for (String ok : new String[] {"FIRST_PARTICIPATION", "ON_TIME_5", "ACCEPTED_ANSWER"}) {
            badge(tenant, user, ok);
        }
        assertThatThrownBy(() -> badge(tenant, user, "OTHER")).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void badgeAwardIsUniquePerUserAndCode() {
        badge(tenant, user, "ON_TIME_5");
        assertThatThrownBy(() -> badge(tenant, user, "ON_TIME_5")).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void activityMarkIsUniquePerUserAndSpace() {
        UUID space = UUID.randomUUID();
        mark(tenant, user, space, true);
        mark(tenant, user, UUID.randomUUID(), false);
        assertThatThrownBy(() -> mark(tenant, user, space, false)).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void deletingTheUserDeletesBadgesAndMarks() {
        badge(tenant, user, "FIRST_PARTICIPATION");
        mark(tenant, user, UUID.randomUUID(), true);
        j.update("DELETE FROM app_user WHERE id = ?", user);
        assertThat(j.queryForObject("SELECT count(*) FROM badge_award WHERE user_id = ?", Integer.class, user)).isZero();
        assertThat(j.queryForObject("SELECT count(*) FROM activity_mark WHERE user_id = ?", Integer.class, user)).isZero();
    }

    @Test
    void deletingTheActivitySpaceKeepsBadgesAndMarks() {
        // sin FK al foro: space_id/course_id son referencias blandas y la insignia permanece si la actividad se borra
        UUID course = UUID.randomUUID();
        UUID space = UUID.randomUUID();
        j.update("INSERT INTO badge_award(tenant_id, user_id, badge_code, course_id, space_id) VALUES (?, ?, 'ON_TIME_5', ?, ?)",
                tenant, user, course, space);
        mark(tenant, user, space, true);
        Integer fks = j.queryForObject("""
                SELECT count(*) FROM pg_constraint WHERE contype = 'f'
                  AND conrelid IN ('public.badge_award'::regclass, 'public.activity_mark'::regclass)
                  AND confrelid::regclass::text NOT IN ('tenant', 'app_user')""", Integer.class);
        assertThat(fks).isZero();
        assertThat(j.queryForObject("SELECT count(*) FROM badge_award WHERE space_id = ?", Integer.class, space)).isEqualTo(1);
        assertThat(j.queryForObject("SELECT count(*) FROM activity_mark WHERE space_id = ?", Integer.class, space)).isEqualTo(1);
    }

    @Test
    void onTimeIndexIsPartial() {
        assertThat(j.queryForList("SELECT indexdef FROM pg_indexes WHERE indexname = 'activity_mark_on_time_idx'", String.class))
                .singleElement().satisfies(d -> assertThat(d).contains("(user_id)").contains("WHERE on_time"));
    }

    @Test
    void rlsHidesOtherTenantsRows() {
        tenant2 = UUID.randomUUID();
        j.update("INSERT INTO tenant(id, slug, name, status) VALUES (?, ?, 'V20b', 'ACTIVE')", tenant2, "v20b" + tenant2.toString().substring(0, 8));
        setTenant(tenant2);
        UUID user2 = UUID.randomUUID();
        j.update("INSERT INTO app_user(id, tenant_id, username, email, status, display_name) VALUES (?, ?, 'eva', 'eva@v20.test', 'ACTIVE', 'eva')",
                user2, tenant2);
        badge(tenant2, user2, "ON_TIME_5");
        mark(tenant2, user2, UUID.randomUUID(), true);
        setTenant(tenant);
        badge(tenant, user, "ON_TIME_5");
        mark(tenant, user, UUID.randomUUID(), true);

        // el dueño es SUPERUSER y se salta la RLS: la comprobación funcional se hace con el rol de la aplicación
        SingleConnectionDataSource appDs = new SingleConnectionDataSource(env.getRequiredProperty("spring.datasource.url"),
                env.getRequiredProperty("spring.datasource.username"), env.getRequiredProperty("spring.datasource.password"), true);
        try {
            JdbcTemplate app = new JdbcTemplate(appDs);
            app.queryForObject("SELECT set_config('app.tenant_id', ?, false)", String.class, tenant.toString());
            assertThat(app.queryForObject("SELECT count(*) FROM badge_award", Integer.class)).isEqualTo(1);
            assertThat(app.queryForObject("SELECT count(*) FROM activity_mark", Integer.class)).isEqualTo(1);
            assertThat(app.queryForObject("SELECT user_id FROM badge_award", UUID.class)).isEqualTo(user);
            assertThatThrownBy(() -> app.update("INSERT INTO badge_award(tenant_id, user_id, badge_code) VALUES (?, ?, 'FIRST_PARTICIPATION')",
                    tenant2, user2)).isInstanceOf(org.springframework.dao.DataAccessException.class);
            app.queryForObject("SELECT set_config('app.tenant_id', ?, false)", String.class, tenant2.toString());
            assertThat(app.queryForObject("SELECT user_id FROM badge_award", UUID.class)).isEqualTo(user2);
            assertThat(app.queryForObject("SELECT count(*) FROM activity_mark", Integer.class)).isEqualTo(1);
        } finally {
            appDs.destroy();
        }
    }
}
