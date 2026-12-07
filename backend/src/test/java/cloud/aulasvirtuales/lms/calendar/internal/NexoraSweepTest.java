package cloud.aulasvirtuales.lms.calendar.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.doThrow;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.billing.UsageMeter;
import cloud.aulasvirtuales.lms.calendar.internal.nexora.NexoraClient;
import cloud.aulasvirtuales.lms.calendar.internal.nexora.NexoraClient.SessionInfo;
import cloud.aulasvirtuales.lms.calendar.internal.nexora.NexoraConfigProvider;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.BunnyTestSettings;
import cloud.aulasvirtuales.lms.support.FakeNexora;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

/**
 * Class: NexoraSweepTest
 * Reconciliation with Nexora's sessions (spec 2026-12-06 §4.5), independent of the webhooks: every NEXORA meeting whose window closed
 * is asked about once (then stamped {@code meeting_reconciled_at}), and a NEXORA event still "live" past its duration plus 2 h too.
 * Each closed session is metered once, and the RealtimeKit estimate (duration x joins) never applies to a NEXORA event.
 * Reconciliation needs only the key: it works even when "Conectar" was never pressed.
 */
class NexoraSweepTest extends AbstractIntegrationTest {
    @Autowired RecordingService service;
    @Autowired EventStore events;
    @Autowired NexoraClient client;
    @Autowired NexoraConfigProvider config;
    @Autowired TestFixtures fixtures;
    @Autowired PlatformSettings settings;
    @Autowired DataSource dataSource;
    @Autowired Environment env;
    @MockitoSpyBean UsageMeter usage;
    final FakeNexora nexora = FakeNexora.get();

    TestFixtures.ProvisionedTenant t;
    UUID rootId, eventId;
    String ref;
    Instant now;

    @BeforeEach
    void seed() {
        nexora.reset();
        rootId = BunnyTestSettings.rootId(dataSource);
        // only the key: the webhook was never connected, and reconciliation must not depend on it
        settings.update(rootId, nexora.keyOnlySettings());
        t = fixtures.provision("nxsweep");
        now = Instant.now();
        // a 60 minute class that went live 4 h ago: past its duration plus the 2 h margin
        eventId = as(() -> events.insert(new EventStore.Row(null, null, "Clase Nexora", "", now.minus(Duration.ofHours(4)), 60, "UTC", "ONLINE",
                "https://zoom.us/j/1", null, null, t.adminUserId(), null, null, 0, null, null, null, false, null, null, "NEXORA", null, null)));
        ref = client.createMeeting(config.current(), new NexoraClient.CreateMeeting("Clase Nexora", t.tenantId() + "/" + eventId));
        superuser(j -> j.update("UPDATE event SET meeting_id = id, meeting_ref = ?, meeting_live_since = ? WHERE id = ?", ref,
                java.sql.Timestamp.from(now.minus(Duration.ofHours(4))), eventId));
    }

    @AfterEach
    void cleanUp() {
        for (String k : SettingKeys.NEXORA) settings.clear(rootId, k);
        if (t != null) superuser(j -> j.update("DELETE FROM tenant WHERE id = ?", t.tenantId()));
    }

    <T> T as(Supplier<T> action) { return TenantContext.runAs(t.tenantId(), action); }

    private void sweep() { as(() -> { service.sweep(now); return null; }); }

    private void superuser(Consumer<JdbcTemplate> work) {
        var ds = new SingleConnectionDataSource(env.getRequiredProperty("spring.flyway.url"), env.getRequiredProperty("spring.flyway.user"),
                env.getRequiredProperty("spring.flyway.password"), true);
        try {
            work.accept(new JdbcTemplate(ds));
        } finally {
            ds.destroy();
        }
    }

    private int meteredMinutes() {
        int[] out = new int[1];
        superuser(j -> out[0] = j.queryForObject("SELECT COALESCE(SUM(meeting_minutes), 0) FROM tenant_usage_month WHERE tenant_id = ?",
                Integer.class, t.tenantId()));
        return out[0];
    }

    private List<String> recordedSessions() {
        List<String> out = new java.util.ArrayList<>();
        superuser(j -> out.addAll(j.queryForList("SELECT session_id FROM event_meeting_session WHERE event_id = ? ORDER BY session_id", String.class, eventId)));
        return out;
    }

    private Instant liveSince() { return as(() -> events.find(eventId).orElseThrow().meetingLiveSince()); }

    private Instant reconciledAt() {
        Instant[] out = new Instant[1];
        superuser(j -> {
            java.sql.Timestamp ts = j.queryForObject("SELECT meeting_reconciled_at FROM event WHERE id = ?", java.sql.Timestamp.class, eventId);
            out[0] = ts == null ? null : ts.toInstant();
        });
        return out[0];
    }

    /** The event never went "live": no meeting.started webhook arrived (Nexora not connected, or the notice was lost). */
    private void neverLive() { superuser(j -> j.update("UPDATE event SET meeting_live_since = NULL WHERE id = ?", eventId)); }

    private long sessionCalls() {
        return nexora.requests().stream().filter(r -> r.path().equals("/v1/meetings/" + ref + "/sessions")).count();
    }

    private SessionInfo closed(String id, int seconds) {
        Instant start = now.minus(Duration.ofHours(4));
        return new SessionInfo(id, start, start.plusSeconds(seconds), seconds);
    }

    @Test
    void lostEndedNoticeIsMeteredFromSessions() {
        nexora.sessions(ref, List.of(closed("rms_01JAF3Q7M8N9P0R1S2T3V4W5X8", 121), closed("rms_01JAF3Q7M8N9P0R1S2T3V4W5X9", 3600)));
        sweep();
        assertThat(meteredMinutes()).isEqualTo(3 + 60);
        assertThat(recordedSessions()).containsExactly("rms_01JAF3Q7M8N9P0R1S2T3V4W5X8", "rms_01JAF3Q7M8N9P0R1S2T3V4W5X9");
        assertThat(liveSince()).isNull();
        assertThat(nexora.requests()).anySatisfy(r -> assertThat(r.path()).isEqualTo("/v1/meetings/" + ref + "/sessions"));
    }

    @Test
    void alreadyMeteredSessionNotCountedAgain() {
        as(() -> events.recordSession(t.tenantId(), "rms_01JAF3Q7M8N9P0R1S2T3V4W5X8", eventId, 3));   // its meeting.ended did arrive
        nexora.sessions(ref, List.of(closed("rms_01JAF3Q7M8N9P0R1S2T3V4W5X8", 121), closed("rms_01JAF3Q7M8N9P0R1S2T3V4W5X9", 600)));
        sweep();
        assertThat(meteredMinutes()).isEqualTo(10);
        assertThat(liveSince()).isNull();
        // the next pass finds nothing live and meters nothing
        sweep();
        assertThat(meteredMinutes()).isEqualTo(10);
    }

    @Test
    void openSessionKeepsLiveUntilItCloses() {
        Instant start = now.minus(Duration.ofHours(3));
        nexora.sessions(ref, List.of(closed("rms_01JAF3Q7M8N9P0R1S2T3V4W5X8", 120), new SessionInfo("rms_01JAF3Q7M8N9P0R1S2T3V4W5X9", start, null, 900)));
        sweep();
        assertThat(meteredMinutes()).isEqualTo(2);
        assertThat(recordedSessions()).containsExactly("rms_01JAF3Q7M8N9P0R1S2T3V4W5X8");
        assertThat(liveSince()).as("a session is still open").isNotNull();
    }

    @Test
    void nexoraDownLeavesLiveStateForNextSweep() {
        nexora.sessions(ref, List.of(closed("rms_01JAF3Q7M8N9P0R1S2T3V4W5X8", 121)));
        nexora.failNextWith(503, "UNAVAILABLE");
        sweep();
        assertThat(meteredMinutes()).isZero();
        assertThat(liveSince()).isNotNull();
        sweep();
        assertThat(meteredMinutes()).isEqualTo(3);
        assertThat(liveSince()).isNull();
    }

    @Test
    void nexoraStaleLiveIsNotMeteredByRealtimeKitSweep() {
        // someone joined (meeting key = event id): the RealtimeKit estimate would bill the 60 planned minutes for that person
        as(() -> { events.recordJoin(t.tenantId(), eventId, eventId, t.adminUserId()); return null; });
        assertThat(as(() -> events.staleLive(now))).extracting(EventStore.LiveMeeting::eventId).doesNotContain(eventId);
        nexora.sessions(ref, List.of(closed("rms_01JAF3Q7M8N9P0R1S2T3V4W5X8", 600)));
        sweep();
        assertThat(meteredMinutes()).as("only Nexora's real minutes").isEqualTo(10);
        assertThat(liveSince()).isNull();
    }

    @Test
    void closedWindowIsReconciledOnceWithoutAnyWebhook() {
        neverLive();
        nexora.sessions(ref, List.of(closed("rms_01JAF3Q7M8N9P0R1S2T3V4W5X8", 121), closed("rms_01JAF3Q7M8N9P0R1S2T3V4W5X9", 3600)));
        sweep();
        assertThat(meteredMinutes()).isEqualTo(3 + 60);
        assertThat(recordedSessions()).containsExactly("rms_01JAF3Q7M8N9P0R1S2T3V4W5X8", "rms_01JAF3Q7M8N9P0R1S2T3V4W5X9");
        assertThat(reconciledAt()).isNotNull();
        assertThat(sessionCalls()).isEqualTo(1);
        // stamped: the next pass does not ask Nexora again and meters nothing more
        sweep();
        assertThat(sessionCalls()).isEqualTo(1);
        assertThat(meteredMinutes()).isEqualTo(63);
    }

    @Test
    void lostEndedOfOneSessionIsFoundAfterANormalOne() {
        // session A's meeting.ended was lost; session B's arrived normally and cleared the live mark
        neverLive();
        as(() -> events.recordSession(t.tenantId(), "rms_01JAF3Q7M8N9P0R1S2T3V4W5X9", eventId, 5));
        nexora.sessions(ref, List.of(closed("rms_01JAF3Q7M8N9P0R1S2T3V4W5X8", 600), closed("rms_01JAF3Q7M8N9P0R1S2T3V4W5X9", 300)));
        sweep();
        assertThat(meteredMinutes()).as("only A").isEqualTo(10);
        assertThat(recordedSessions()).containsExactly("rms_01JAF3Q7M8N9P0R1S2T3V4W5X8", "rms_01JAF3Q7M8N9P0R1S2T3V4W5X9");
        assertThat(reconciledAt()).isNotNull();
    }

    @Test
    void windowStillOpenIsNotReconciledYet() {
        neverLive();
        superuser(j -> j.update("UPDATE event SET starts_at = ? WHERE id = ?", java.sql.Timestamp.from(now.minus(Duration.ofHours(2))), eventId));
        nexora.sessions(ref, List.of(closed("rms_01JAF3Q7M8N9P0R1S2T3V4W5X8", 121)));
        sweep();
        assertThat(sessionCalls()).isZero();
        assertThat(meteredMinutes()).isZero();
        assertThat(reconciledAt()).isNull();
    }

    @Test
    void nexoraDownIsNotStampedAndIsRetried() {
        neverLive();
        nexora.sessions(ref, List.of(closed("rms_01JAF3Q7M8N9P0R1S2T3V4W5X8", 121)));
        nexora.failNextWith(503, "UNAVAILABLE");
        sweep();
        assertThat(reconciledAt()).isNull();
        assertThat(meteredMinutes()).isZero();
        sweep();
        assertThat(meteredMinutes()).isEqualTo(3);
        assertThat(reconciledAt()).isNotNull();
    }

    @Test
    void openSessionIsNotStamped() {
        neverLive();
        nexora.sessions(ref, List.of(closed("rms_01JAF3Q7M8N9P0R1S2T3V4W5X8", 120),
                new SessionInfo("rms_01JAF3Q7M8N9P0R1S2T3V4W5X9", now.minus(Duration.ofHours(1)), null, 900)));
        sweep();
        assertThat(meteredMinutes()).isEqualTo(2);
        assertThat(reconciledAt()).as("a session is still open").isNull();
        nexora.sessions(ref, List.of(closed("rms_01JAF3Q7M8N9P0R1S2T3V4W5X8", 120), closed("rms_01JAF3Q7M8N9P0R1S2T3V4W5X9", 900)));
        sweep();
        assertThat(meteredMinutes()).isEqualTo(2 + 15);
        assertThat(reconciledAt()).isNotNull();
    }

    @Test
    void staleLiveEventIsReconciledEvenIfAlreadyStamped() {
        superuser(j -> j.update("UPDATE event SET meeting_reconciled_at = now() WHERE id = ?", eventId));
        nexora.sessions(ref, List.of(closed("rms_01JAF3Q7M8N9P0R1S2T3V4W5X8", 121)));
        sweep();
        assertThat(meteredMinutes()).isEqualTo(3);
        assertThat(liveSince()).isNull();
    }

    @Test
    void clearMeetingResetsTheStamp() {
        neverLive();
        sweep();
        assertThat(reconciledAt()).isNotNull();
        assertThat(as(() -> events.clearMeeting(eventId))).isTrue();
        assertThat(reconciledAt()).isNull();
    }

    @Test
    void meteringFailureInTheSweepRecordsNothingAndIsRetried() {
        neverLive();
        doThrow(new IllegalStateException("metering down")).doCallRealMethod().when(usage).addMeetingMinutesInTransaction(any(), anyInt());
        nexora.sessions(ref, List.of(closed("rms_01JAF3Q7M8N9P0R1S2T3V4W5X8", 121)));
        sweep();
        assertThat(recordedSessions()).as("rolled back with the metering").isEmpty();
        assertThat(meteredMinutes()).isZero();
        assertThat(reconciledAt()).isNull();
        sweep();
        assertThat(recordedSessions()).containsExactly("rms_01JAF3Q7M8N9P0R1S2T3V4W5X8");
        assertThat(meteredMinutes()).isEqualTo(3);
        assertThat(reconciledAt()).isNotNull();
    }

    @Test
    void unconfiguredNexoraLeavesLiveState() {
        for (String k : SettingKeys.NEXORA) settings.clear(rootId, k);
        int before = nexora.requests().size();
        sweep();
        assertThat(meteredMinutes()).isZero();
        assertThat(liveSince()).isNotNull();
        assertThat(nexora.requests()).hasSize(before);
    }
}
