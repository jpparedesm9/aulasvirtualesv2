package cloud.aulasvirtuales.lms.calendar.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Class: EventStoreNexoraTest
 *
 * EventStore methods for Nexora meetings: the meeting reference, clearing it with the meeting, and idempotent session metering.
 */
class EventStoreNexoraTest extends AbstractIntegrationTest {
    @Autowired EventStore store;
    @Autowired TestFixtures fixtures;
    @Autowired JdbcTemplate jdbc;
    @Autowired TransactionTemplate tx;

    private static EventStore.Row nexoraRow(UUID by) {
        return new EventStore.Row(null, null, "Live class", "", Instant.parse("2026-12-07T15:00:00Z"), 60, "America/Guayaquil", "ONLINE",
                "https://zoom.us/j/1", null, null, by, null, null, 0, null, null, null, false, null, null, "NEXORA", null, null);
    }

    /** Unique ids: the test database outlives a single run. */
    private static String newRef() { return "mtg_" + UUID.randomUUID().toString().replace("-", ""); }

    @Test
    void setMeetingRefStoresAndReads() {
        var t = fixtures.provision("nxs1");
        TenantContext.runAs(t.tenantId(), () -> {
            UUID id = store.insert(nexoraRow(t.adminUserId()));
            String ref = newRef();
            assertThat(store.meetingRef(id)).isEmpty();
            assertThat(store.setMeetingRef(id, ref)).isTrue();
            assertThat(store.meetingRef(id)).contains(ref);
            // unknown event: nothing stored
            assertThat(store.setMeetingRef(UUID.randomUUID(), newRef())).isFalse();
            assertThat(store.meetingRef(UUID.randomUUID())).isEmpty();
        });
    }

    @Test
    void clearMeetingAlsoClearsRef() {
        var t = fixtures.provision("nxs2");
        TenantContext.runAs(t.tenantId(), () -> {
            UUID id = store.insert(nexoraRow(t.adminUserId()));
            assertThat(store.setMeeting(id, id)).isTrue();
            assertThat(store.setMeetingRef(id, newRef())).isTrue();
            assertThat(store.clearMeeting(id)).isTrue();
            assertThat(store.meetingRef(id)).isEmpty();
            assertThat(store.find(id).orElseThrow().meetingId()).isNull();
        });
    }

    @Test
    void recordSessionIsIdempotent() {
        var t = fixtures.provision("nxs3");
        TenantContext.runAs(t.tenantId(), () -> {
            UUID id = store.insert(nexoraRow(t.adminUserId()));
            String session = "ses_" + UUID.randomUUID().toString().replace("-", "");
            assertThat(store.recordSession(t.tenantId(), session, id, 30)).isTrue();
            // the same notice again (or a retry) must not insert nor bill twice
            assertThat(store.recordSession(t.tenantId(), session, id, 45)).isFalse();
            // read through a tenant-bound transaction: the table is under forced RLS
            Integer stored = tx.execute(st -> jdbc.queryForObject("SELECT minutes FROM event_meeting_session WHERE session_id = ?", Integer.class, session));
            assertThat(stored).isEqualTo(30);
        });
    }
}
