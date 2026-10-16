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

/** V33: event_series con RLS forzada, CHECK de la regla y del fin, día de inicio obligatorio y huecos únicos por serie y día. */
class V33MigrationTest extends AbstractIntegrationTest {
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

    private UUID series(JdbcTemplate j, UUID tenant, String freq, Integer weekdays, String until, Integer count) {
        UUID id = UUID.randomUUID();
        j.update("INSERT INTO event_series(id, tenant_id, freq, interval_n, weekdays, until_date, occurrence_count, timezone, start_date, created_by) "
                + "VALUES (?, ?, ?, 1, ?, ?::date, ?, 'America/Guayaquil', '2027-01-04', ?)", id, tenant, freq, weekdays, until, count, UUID.randomUUID());
        return id;
    }

    private void event(JdbcTemplate j, UUID tenant, UUID series, String day) {
        j.update("INSERT INTO event(tenant_id, title, starts_at, duration_minutes, timezone, location_kind, location_url, created_by, series_id, series_date) "
                + "VALUES (?, 'Clase', now(), 60, 'America/Guayaquil', 'ONLINE', 'https://zoom.us/j/1', ?, ?, ?::date)", tenant, UUID.randomUUID(), series, day);
    }

    @Test
    void seriesTableHasForcedRls() {
        assertThat(jdbc.queryForObject("SELECT relforcerowsecurity FROM pg_class WHERE relname = 'event_series'", Boolean.class)).isTrue();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM pg_policies WHERE tablename = 'event_series' AND policyname = 'tenant_isolation'", Integer.class)).isEqualTo(1);
    }

    @Test
    void theRuleKeepsItsAnchorDay() {
        assertThat(jdbc.queryForObject("SELECT data_type || ' ' || is_nullable FROM information_schema.columns "
                + "WHERE table_name = 'event_series' AND column_name = 'start_date'", String.class)).isEqualTo("date NO");
        var t = fixtures.provision("v33c");
        owner(t.tenantId(), j -> {
            assertThatThrownBy(() -> j.update("INSERT INTO event_series(tenant_id, freq, interval_n, occurrence_count, timezone, created_by) "
                    + "VALUES (?, 'DAILY', 1, 3, 'UTC', ?)", t.tenantId(), UUID.randomUUID())).isInstanceOf(DataIntegrityViolationException.class);
            return null;
        });
    }

    @Test
    void ruleAndEndChecks() {
        var t = fixtures.provision("v33a");
        owner(t.tenantId(), j -> {
            series(j, t.tenantId(), "WEEKLY", 0b0000101, null, 10);
            series(j, t.tenantId(), "DAILY", null, "2027-01-31", null);
            assertThatThrownBy(() -> series(j, t.tenantId(), "WEEKLY", null, null, 10)).isInstanceOf(DataIntegrityViolationException.class);       // semanal sin días
            assertThatThrownBy(() -> series(j, t.tenantId(), "DAILY", 3, null, 10)).isInstanceOf(DataIntegrityViolationException.class);           // días fuera de semanal
            assertThatThrownBy(() -> series(j, t.tenantId(), "DAILY", null, "2027-01-31", 5)).isInstanceOf(DataIntegrityViolationException.class); // ambos fines
            assertThatThrownBy(() -> series(j, t.tenantId(), "DAILY", null, null, null)).isInstanceOf(DataIntegrityViolationException.class);     // ningún fin
            assertThatThrownBy(() -> series(j, t.tenantId(), "DAILY", null, null, 101)).isInstanceOf(DataIntegrityViolationException.class);      // más de 100
            assertThatThrownBy(() -> series(j, t.tenantId(), "YEARLY", null, null, 2)).isInstanceOf(DataIntegrityViolationException.class);
            return null;
        });
    }

    @Test
    void oneOccurrencePerSeriesAndDayAndCascade() {
        var t = fixtures.provision("v33b");
        owner(t.tenantId(), j -> {
            UUID s = series(j, t.tenantId(), "DAILY", null, null, 5);
            event(j, t.tenantId(), s, "2027-01-04");
            assertThat(j.queryForObject("SELECT detached FROM event WHERE tenant_id = ? AND series_id = ?", Boolean.class, t.tenantId(), s)).isFalse();
            assertThatThrownBy(() -> event(j, t.tenantId(), s, "2027-01-04")).isInstanceOf(DataIntegrityViolationException.class);
            // series_id y series_date van juntos
            assertThatThrownBy(() -> j.update("INSERT INTO event(tenant_id, title, starts_at, duration_minutes, timezone, location_kind, location_url, created_by, series_id) "
                    + "VALUES (?, 'X', now(), 60, 'UTC', 'ONLINE', 'https://a.b', ?, ?)", t.tenantId(), UUID.randomUUID(), s)).isInstanceOf(DataIntegrityViolationException.class);
            j.update("DELETE FROM event_series WHERE id = ?", s);
            assertThat(j.queryForObject("SELECT count(*) FROM event WHERE tenant_id = ? AND series_id = ?", Integer.class, t.tenantId(), s)).isZero();
            return null;
        });
    }
}
