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

/**
 * Class: V66MigrationTest
 *
 * V66: Nexora as a second meeting provider (event.meeting_provider and event.meeting_ref checks, unique ref, the
 * event.meeting_reconciled_at stamp), tenant_quota.meetings_provider and the tenant-isolated event_meeting_session table, whose rows
 * outlive their event.
 */
class V66MigrationTest extends AbstractIntegrationTest {
    @Autowired JdbcTemplate jdbc;   // runtime role (aulas_app), no tenant in the session
    @Autowired TestFixtures fixtures;
    @Autowired Environment env;

    /** Owner connection (superuser in tests, skips RLS) with app.tenant_id set, so every query filters by tenant_id. */
    private <T> T owner(UUID tenant, Function<JdbcTemplate, T> body) {
        try (var ds = new SingleConnectionDataSource(env.getRequiredProperty("spring.flyway.url"),
                env.getRequiredProperty("spring.flyway.user"), env.getRequiredProperty("spring.flyway.password"), true)) {
            var j = new JdbcTemplate(ds);
            j.queryForObject("SELECT set_config('app.tenant_id', ?, false)", String.class, tenant.toString());
            return body.apply(j);
        }
    }

    /** Unique Nexora-style meeting ref: the test database outlives a single run. */
    private static String newRef() { return "mtg_" + UUID.randomUUID().toString().replace("-", ""); }

    private UUID event(JdbcTemplate j, UUID tenant, UUID user, String provider, String ref) {
        UUID id = UUID.randomUUID();
        j.update("INSERT INTO event(id, tenant_id, title, starts_at, duration_minutes, timezone, location_kind, location_url, created_by, meeting_provider, meeting_ref) "
                + "VALUES (?, ?, 'Live class', now(), 60, 'America/Guayaquil', 'ONLINE', 'https://x.test/meet/' || ?::text, ?, ?, ?)",
                id, tenant, id, user, provider, ref);
        return id;
    }

    @Test
    void meetingProviderAcceptsNexora() {
        var t = fixtures.provision("v66a");
        owner(t.tenantId(), j -> {
            event(j, t.tenantId(), t.adminUserId(), "NEXORA", null);
            event(j, t.tenantId(), t.adminUserId(), "REALTIMEKIT", null);
            assertThatThrownBy(() -> event(j, t.tenantId(), t.adminUserId(), "FOO", null))
                    .isInstanceOf(DataIntegrityViolationException.class);
            return null;
        });
    }

    @Test
    void meetingRefOnlyWithNexora() {
        var t = fixtures.provision("v66b");
        String ref = newRef();
        owner(t.tenantId(), j -> {
            event(j, t.tenantId(), t.adminUserId(), "NEXORA", ref);
            assertThatThrownBy(() -> event(j, t.tenantId(), t.adminUserId(), "REALTIMEKIT", ref))
                    .isInstanceOf(DataIntegrityViolationException.class);
            return null;
        });
    }

    @Test
    void meetingRefRejectedWithNullProvider() {
        var t = fixtures.provision("v66g");
        String ref = newRef();
        owner(t.tenantId(), j -> {
            assertThatThrownBy(() -> event(j, t.tenantId(), t.adminUserId(), null, ref))
                    .isInstanceOf(DataIntegrityViolationException.class);
            return null;
        });
    }

    @Test
    void meetingRefIsUnique() {
        var t = fixtures.provision("v66c");
        String ref = newRef();
        owner(t.tenantId(), j -> {
            event(j, t.tenantId(), t.adminUserId(), "NEXORA", ref);
            assertThatThrownBy(() -> event(j, t.tenantId(), t.adminUserId(), "NEXORA", ref))
                    .isInstanceOf(DataIntegrityViolationException.class);
            // several events without a ref are fine
            event(j, t.tenantId(), t.adminUserId(), "NEXORA", null);
            event(j, t.tenantId(), t.adminUserId(), "NEXORA", null);
            return null;
        });
    }

    @Test
    void tenantQuotaProviderDefaultsNullAndRejectsUnknown() {
        var t = fixtures.provision("v66d");
        owner(t.tenantId(), j -> {
            j.update("INSERT INTO tenant_quota(tenant_id) VALUES (?) ON CONFLICT (tenant_id) DO NOTHING", t.tenantId());
            assertThat(j.queryForObject("SELECT meetings_provider FROM tenant_quota WHERE tenant_id = ?", String.class, t.tenantId())).isNull();
            j.update("UPDATE tenant_quota SET meetings_provider = 'NEXORA' WHERE tenant_id = ?", t.tenantId());
            j.update("UPDATE tenant_quota SET meetings_provider = 'REALTIMEKIT' WHERE tenant_id = ?", t.tenantId());
            assertThatThrownBy(() -> j.update("UPDATE tenant_quota SET meetings_provider = 'FOO' WHERE tenant_id = ?", t.tenantId()))
                    .isInstanceOf(DataIntegrityViolationException.class);
            return null;
        });
    }

    @Test
    void eventMeetingSessionIsTenantIsolated() {
        var a = fixtures.provision("v66e");
        var b = fixtures.provision("v66f");
        UUID eventA = owner(a.tenantId(), j -> event(j, a.tenantId(), a.adminUserId(), "NEXORA", null));
        owner(a.tenantId(), j -> j.update("INSERT INTO event_meeting_session(tenant_id, session_id, event_id, minutes) VALUES (?, 'ses_v66', ?, 42)",
                a.tenantId(), eventA));
        assertThat(jdbc.queryForObject("SELECT relforcerowsecurity FROM pg_class WHERE relname = 'event_meeting_session'", Boolean.class)).isTrue();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM pg_policies WHERE tablename = 'event_meeting_session' AND policyname = 'tenant_isolation'", Integer.class)).isEqualTo(1);
        // runtime role: no tenant in the session sees nothing; another tenant sees nothing; the owning tenant sees its row
        assertThat(jdbc.queryForObject("SELECT count(*) FROM event_meeting_session", Integer.class)).isZero();
        assertThat(countAsTenant(b.tenantId())).isZero();
        assertThat(countAsTenant(a.tenantId())).isEqualTo(1);
    }

    @Test
    void sessionRowsOutliveTheirEvent() {
        var t = fixtures.provision("v66h");
        String session = "rms_" + UUID.randomUUID().toString().replace("-", "");
        owner(t.tenantId(), j -> {
            UUID ev = event(j, t.tenantId(), t.adminUserId(), "NEXORA", null);
            j.update("INSERT INTO event_meeting_session(tenant_id, session_id, event_id, minutes) VALUES (?, ?, ?, 7)", t.tenantId(), session, ev);
            j.update("DELETE FROM event WHERE id = ?", ev);
            // the billing record stays, without its event (ON DELETE SET NULL)
            assertThat(j.queryForList("SELECT event_id, minutes FROM event_meeting_session WHERE session_id = ?", session))
                    .singleElement().satisfies(r -> {
                        assertThat(r.get("event_id")).isNull();
                        assertThat(r.get("minutes")).isEqualTo(7);
                    });
            // and a session known only by its tenant can be stored directly
            j.update("INSERT INTO event_meeting_session(tenant_id, session_id, event_id, minutes) VALUES (?, ?, NULL, 1)", t.tenantId(), session + "b");
            return null;
        });
    }

    @Test
    void eventHasANullableReconciledStamp() {
        var t = fixtures.provision("v66i");
        owner(t.tenantId(), j -> {
            UUID ev = event(j, t.tenantId(), t.adminUserId(), "NEXORA", newRef());
            assertThat(j.queryForObject("SELECT meeting_reconciled_at FROM event WHERE id = ?", java.sql.Timestamp.class, ev)).isNull();
            j.update("UPDATE event SET meeting_reconciled_at = now() WHERE id = ?", ev);
            assertThat(j.queryForObject("SELECT meeting_reconciled_at FROM event WHERE id = ?", java.sql.Timestamp.class, ev)).isNotNull();
            return null;
        });
    }

    /** Counts event_meeting_session rows with the runtime role as the given tenant; the pooled connection is reset afterwards. */
    private int countAsTenant(UUID tenant) {
        return jdbc.execute((java.sql.Connection c) -> {
            try (var st = c.createStatement()) {
                st.execute("SELECT set_config('app.tenant_id', '" + tenant + "', false)");
                try (var rs = st.executeQuery("SELECT count(*) FROM event_meeting_session")) {
                    rs.next();
                    return rs.getInt(1);
                } finally {
                    st.execute("SELECT set_config('app.tenant_id', '', false)");
                }
            } catch (java.sql.SQLException e) {
                throw new IllegalStateException(e);
            }
        });
    }
}
