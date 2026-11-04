package cloud.aulasvirtuales.lms.calendar;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

/** V39: reunión por evento (columnas en event), event_recording con RLS forzada y cascada desde asset, búsqueda de tenant por reunión y meetings_enabled. */
class V39MigrationTest extends AbstractIntegrationTest {
    @Autowired JdbcTemplate jdbc;   // rol de runtime (aulas_app), sin tenant en sesión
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

    private UUID event(JdbcTemplate j, UUID tenant, UUID user, UUID meetingId) {
        UUID id = UUID.randomUUID();
        j.update("INSERT INTO event(id, tenant_id, title, starts_at, duration_minutes, timezone, location_kind, location_url, created_by, meeting_id) "
                + "VALUES (?, ?, 'Clase en vivo', now(), 60, 'America/Guayaquil', 'ONLINE', 'https://x.test/meet/' || ?::text, ?, ?)",
                id, tenant, id, user, meetingId);
        return id;
    }

    private UUID asset(JdbcTemplate j, UUID tenant) {
        UUID id = UUID.randomUUID();
        j.update("INSERT INTO asset(id, tenant_id, storage_key, content_type, size_bytes, original_filename, visibility, status, purpose) "
                + "VALUES (?, ?, ?, 'video/mp4', 10, 'grabacion.mp4', 'PRIVATE', 'READY', 'COURSE_VIDEO')", id, tenant, "v39/" + id);
        return id;
    }

    private UUID recording(JdbcTemplate j, UUID tenant, UUID event, UUID rtkMeeting, String status, UUID assetId) {
        UUID id = UUID.randomUUID();
        j.update("INSERT INTO event_recording(id, tenant_id, event_id, rtk_recording_id, rtk_meeting_id, status, asset_id) VALUES (?, ?, ?, ?, ?, ?, ?)",
                id, tenant, event, UUID.randomUUID(), rtkMeeting, status, assetId);
        return id;
    }

    @Test
    void recordingTableHasForcedRls() {
        assertThat(jdbc.queryForObject("SELECT relforcerowsecurity FROM pg_class WHERE relname = 'event_recording'", Boolean.class)).isTrue();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM pg_policies WHERE tablename = 'event_recording' AND policyname = 'tenant_isolation'", Integer.class)).isEqualTo(1);
    }

    @Test
    void deletingTheAssetDeletesTheRecordingRow() {
        var t = fixtures.provision("v39a");
        owner(t.tenantId(), j -> {
            UUID ev = event(j, t.tenantId(), t.adminUserId(), null);
            UUID asset = asset(j, t.tenantId());
            UUID rec = recording(j, t.tenantId(), ev, UUID.randomUUID(), "READY", asset);
            assertThat(j.queryForObject("SELECT count(*) FROM event_recording WHERE id = ?", Integer.class, rec)).isEqualTo(1);
            j.update("DELETE FROM asset WHERE id = ?", asset);
            assertThat(j.queryForObject("SELECT count(*) FROM event_recording WHERE id = ?", Integer.class, rec)).isZero();
            return null;
        });
    }

    @Test
    void readyRequiresAsset() {
        var t = fixtures.provision("v39b");
        owner(t.tenantId(), j -> {
            UUID ev = event(j, t.tenantId(), t.adminUserId(), null);
            assertThatThrownBy(() -> recording(j, t.tenantId(), ev, UUID.randomUUID(), "READY", null))
                    .isInstanceOf(DataIntegrityViolationException.class);
            // en cualquier otro estado el asset puede faltar
            recording(j, t.tenantId(), ev, UUID.randomUUID(), "RECORDING", null);
            return null;
        });
    }

    @Test
    void tenantByMeetingFindsCurrentAndFormerMeetings() {
        var t = fixtures.provision("v39c");
        UUID current = UUID.randomUUID(), former = UUID.randomUUID(), unknown = UUID.randomUUID();
        owner(t.tenantId(), j -> {
            event(j, t.tenantId(), t.adminUserId(), current);                          // reunión vigente del evento
            UUID ev = event(j, t.tenantId(), t.adminUserId(), null);                   // meeting_id anulado al editar la hora (§4.2)
            recording(j, t.tenantId(), ev, former, "UPLOADING", null);
            return null;
        });
        // con el rol de runtime y sin tenant en sesión, como el webhook
        assertThat(jdbc.queryForObject("SELECT app_current_tenant()", UUID.class)).isNull();
        assertThat(jdbc.queryForObject("SELECT event_tenant_by_meeting(?)", UUID.class, current)).isEqualTo(t.tenantId());
        assertThat(jdbc.queryForObject("SELECT event_tenant_by_meeting(?)", UUID.class, former)).isEqualTo(t.tenantId());
        assertThat(jdbc.queryForObject("SELECT event_tenant_by_meeting(?)", UUID.class, unknown)).isNull();
        // con dueño no superusuario (producción) la función solo ve filas gracias a definer_lookup en ambas tablas
        assertThat(jdbc.queryForList("SELECT tablename FROM pg_policies WHERE policyname = 'definer_lookup' AND tablename IN ('event', 'event_recording') ORDER BY 1", String.class))
                .isEqualTo(List.of("event", "event_recording"));
    }

    @Test
    void meetingsEnabledDefaultsToFalse() {
        var t = fixtures.provision("v39d");
        owner(t.tenantId(), j -> {
            j.update("INSERT INTO tenant_quota(tenant_id) VALUES (?) ON CONFLICT (tenant_id) DO NOTHING", t.tenantId());
            assertThat(j.queryForObject("SELECT meetings_enabled FROM tenant_quota WHERE tenant_id = ?", Boolean.class, t.tenantId())).isFalse();
            return null;
        });
    }
}
