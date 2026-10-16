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

/** V34: event_attendance con RLS forzada, una respuesta por usuario y evento, estado acotado y cascada desde event, app_user y tenant. */
class V34MigrationTest extends AbstractIntegrationTest {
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

    private UUID event(JdbcTemplate j, UUID tenant) {
        return j.queryForObject("INSERT INTO event(tenant_id, title, starts_at, duration_minutes, timezone, location_kind, location_url, created_by) "
                + "VALUES (?, 'Clase', now(), 60, 'UTC', 'ONLINE', 'https://zoom.us/j/1', ?) RETURNING id", UUID.class, tenant, UUID.randomUUID());
    }

    private void answer(JdbcTemplate j, UUID tenant, UUID event, UUID user, String status) {
        j.update("INSERT INTO event_attendance(tenant_id, event_id, user_id, status) VALUES (?, ?, ?, ?)", tenant, event, user, status);
    }

    @Test
    void attendanceTableHasForcedRls() {
        assertThat(jdbc.queryForObject("SELECT relforcerowsecurity FROM pg_class WHERE relname = 'event_attendance'", Boolean.class)).isTrue();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM pg_policies WHERE tablename = 'event_attendance' AND policyname = 'tenant_isolation'", Integer.class)).isEqualTo(1);
    }

    @Test
    void everyForeignKeyCascades() {
        assertThat(jdbc.queryForList("SELECT confrelid::regclass::text || ':' || confdeltype::text FROM pg_constraint "
                + "WHERE conrelid = 'event_attendance'::regclass AND contype = 'f' ORDER BY 1", String.class))
                .containsExactly("app_user:c", "event:c", "tenant:c");
    }

    @Test
    void oneAnswerPerUserAndEventWithAKnownStatusAndCascadeFromTheEvent() {
        var t = fixtures.provision("v34a");
        owner(t.tenantId(), j -> {
            UUID e = event(j, t.tenantId());
            answer(j, t.tenantId(), e, t.adminUserId(), "GOING");
            assertThat(j.queryForObject("SELECT responded_at IS NOT NULL FROM event_attendance WHERE tenant_id = ? AND event_id = ?", Boolean.class, t.tenantId(), e)).isTrue();
            assertThatThrownBy(() -> answer(j, t.tenantId(), e, t.adminUserId(), "NOT_GOING")).isInstanceOf(DataIntegrityViolationException.class); // PK
            UUID other = event(j, t.tenantId());
            assertThatThrownBy(() -> answer(j, t.tenantId(), other, t.adminUserId(), "MAYBE")).isInstanceOf(DataIntegrityViolationException.class);  // CHECK
            j.update("DELETE FROM event WHERE id = ?", e);
            assertThat(j.queryForObject("SELECT count(*) FROM event_attendance WHERE tenant_id = ? AND event_id = ?", Integer.class, t.tenantId(), e)).isZero();
            return null;
        });
    }
}
