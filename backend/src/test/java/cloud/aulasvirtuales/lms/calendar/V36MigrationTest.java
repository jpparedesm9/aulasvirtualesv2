package cloud.aulasvirtuales.lms.calendar;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.util.UUID;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

/** V36: calendar_feed con RLS forzada, un enlace por usuario, hash único de 64 caracteres y cascada desde app_user y tenant. */
class V36MigrationTest extends AbstractIntegrationTest {
    /** El hash es único en toda la base y las pruebas comparten base sin limpiar: uno nuevo (64 hex) en cada uso. */
    private static String hash() { return UUID.randomUUID().toString().replace("-", "") + UUID.randomUUID().toString().replace("-", ""); }

    @Autowired JdbcTemplate jdbc;
    @Autowired TestFixtures fixtures;
    @Autowired Environment env;

    /** Conexión del dueño (superusuario en pruebas: se salta la RLS) con app.tenant_id fijado: todo filtra por tenant_id. */
    private <T> T owner(UUID tenant, Function<JdbcTemplate, T> body) {
        try (var ds = new SingleConnectionDataSource(env.getRequiredProperty("spring.flyway.url"),
                env.getRequiredProperty("spring.flyway.user"), env.getRequiredProperty("spring.flyway.password"), true)) {
            var j = new JdbcTemplate(ds);
            j.queryForObject("SELECT set_config('app.tenant_id', ?, false)", String.class, tenant.toString());
            return body.apply(j);
        }
    }

    private void feed(JdbcTemplate j, UUID tenant, UUID user, String hash) {
        j.update("INSERT INTO calendar_feed(tenant_id, user_id, token_hash) VALUES (?, ?, ?)", tenant, user, hash);
    }

    private UUID newUser(JdbcTemplate j, UUID tenant, String name) {
        UUID id = UUID.randomUUID();
        j.update("INSERT INTO app_user(id, tenant_id, username, email, status, display_name) VALUES (?, ?, ?, ?, 'ACTIVE', ?)",
                id, tenant, name, name + "@v36.test", name);
        return id;
    }

    @Test
    void feedTableHasForcedRls() {
        assertThat(jdbc.queryForObject("SELECT relforcerowsecurity FROM pg_class WHERE relname = 'calendar_feed'", Boolean.class)).isTrue();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM pg_policies WHERE tablename = 'calendar_feed' AND policyname = 'tenant_isolation'", Integer.class)).isEqualTo(1);
    }

    @Test
    void everyForeignKeyCascades() {
        assertThat(jdbc.queryForList("SELECT confrelid::regclass::text || ':' || confdeltype::text FROM pg_constraint "
                + "WHERE conrelid = 'calendar_feed'::regclass AND contype = 'f' ORDER BY 1", String.class))
                .containsExactly("app_user:c", "tenant:c");
    }

    @Test
    void oneFeedPerUserWithAUniqueHashOfExactlyTheRightLength() {
        var t = fixtures.provision("v36a");
        owner(t.tenantId(), j -> {
            UUID other = newUser(j, t.tenantId(), "otra");
            String used = hash();
            feed(j, t.tenantId(), t.adminUserId(), used);
            assertThat(j.queryForObject("SELECT created_at IS NOT NULL AND last_used_at IS NULL FROM calendar_feed WHERE tenant_id = ? AND user_id = ?",
                    Boolean.class, t.tenantId(), t.adminUserId())).isTrue();
            assertThatThrownBy(() -> feed(j, t.tenantId(), t.adminUserId(), hash())).isInstanceOf(DataIntegrityViolationException.class); // user_id único
            assertThatThrownBy(() -> feed(j, t.tenantId(), other, used)).isInstanceOf(DataIntegrityViolationException.class);              // token_hash único
            assertThatThrownBy(() -> feed(j, t.tenantId(), other, "corto0123x")).isInstanceOf(DataIntegrityViolationException.class);     // CHECK de 64
            return null;
        });
    }

    @Test
    void deletingTheUserDeletesItsFeed() {
        var t = fixtures.provision("v36b");
        owner(t.tenantId(), j -> {
            UUID other = newUser(j, t.tenantId(), "borrable");
            feed(j, t.tenantId(), other, hash());
            j.update("DELETE FROM app_user WHERE id = ?", other);
            assertThat(j.queryForObject("SELECT count(*) FROM calendar_feed WHERE tenant_id = ? AND user_id = ?", Integer.class, t.tenantId(), other)).isZero();
            return null;
        });
    }
}
