package cloud.aulasvirtuales.lms.calendar;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.util.UUID;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

/** V35: cohort_id (nula) en event y event_series, FK a cohort con SET NULL e índices parciales. */
class V35MigrationTest extends AbstractIntegrationTest {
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

    @Test
    void bothTablesGetANullableUuidCohortColumn() {
        for (String table : new String[] {"event", "event_series"}) {
            assertThat(jdbc.queryForList("SELECT data_type || ':' || is_nullable FROM information_schema.columns "
                    + "WHERE table_name = ? AND column_name = 'cohort_id'", String.class, table))
                    .as(table).containsExactly("uuid:YES");
        }
    }

    @Test
    void foreignKeysPointToCohortAndSetNullOnDelete() {
        for (String table : new String[] {"event", "event_series"}) {
            assertThat(jdbc.queryForList("SELECT confrelid::regclass::text || ':' || confdeltype::text FROM pg_constraint "
                    + "WHERE conrelid = ?::regclass AND contype = 'f' AND confrelid = 'cohort'::regclass", String.class, table))
                    .as(table).containsExactly("cohort:n");
        }
    }

    @Test
    void partialIndexesByCohortExist() {
        assertThat(jdbc.queryForList("SELECT indexname FROM pg_indexes WHERE indexname IN ('event_cohort_idx', 'event_series_cohort_idx') ORDER BY 1", String.class))
                .containsExactly("event_cohort_idx", "event_series_cohort_idx");
    }

    @Test
    void deletingTheCohortLeavesTheEventAndTheSeriesWithoutCohort() {
        var t = fixtures.provision("v35a");
        owner(t.tenantId(), j -> {
            UUID cohort = j.queryForObject("INSERT INTO cohort(id, tenant_id, name) VALUES (gen_random_uuid(), ?, 'Equipo A') RETURNING id", UUID.class, t.tenantId());
            UUID series = j.queryForObject("INSERT INTO event_series(tenant_id, freq, interval_n, until_date, timezone, start_date, created_by, cohort_id) "
                    + "VALUES (?, 'DAILY', 1, current_date + 5, 'UTC', current_date, ?, ?) RETURNING id", UUID.class, t.tenantId(), t.adminUserId(), cohort);
            UUID event = j.queryForObject("INSERT INTO event(tenant_id, title, starts_at, duration_minutes, timezone, location_kind, location_url, created_by, cohort_id) "
                    + "VALUES (?, 'Clase', now(), 60, 'UTC', 'ONLINE', 'https://zoom.us/j/1', ?, ?) RETURNING id", UUID.class, t.tenantId(), t.adminUserId(), cohort);
            assertThat(j.queryForObject("SELECT cohort_id FROM event WHERE id = ?", UUID.class, event)).isEqualTo(cohort);
            assertThat(j.queryForObject("SELECT cohort_id FROM event_series WHERE id = ?", UUID.class, series)).isEqualTo(cohort);

            j.update("DELETE FROM cohort WHERE id = ?", cohort);

            assertThat(j.queryForObject("SELECT count(*) FROM event WHERE tenant_id = ? AND id = ? AND cohort_id IS NULL", Integer.class, t.tenantId(), event)).isEqualTo(1);
            assertThat(j.queryForObject("SELECT count(*) FROM event_series WHERE tenant_id = ? AND id = ? AND cohort_id IS NULL", Integer.class, t.tenantId(), series)).isEqualTo(1);
            return null;
        });
    }
}
