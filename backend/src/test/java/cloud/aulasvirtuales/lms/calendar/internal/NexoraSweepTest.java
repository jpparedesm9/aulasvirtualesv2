package cloud.aulasvirtuales.lms.calendar.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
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

/**
 * Class: NexoraSweepTest
 * Reconciliation of lost {@code meeting.ended} notices (spec 2026-12-06 §4.5): a NEXORA event still "live" past its duration plus 2 h
 * is metered from Nexora's sessions (once per session), and the RealtimeKit estimate (duration x joins) never applies to it.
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
    final FakeNexora nexora = FakeNexora.get();

    TestFixtures.ProvisionedTenant t;
    UUID rootId, eventId;
    String ref;
    Instant now;

    @BeforeEach
    void seed() {
        nexora.reset();
        rootId = BunnyTestSettings.rootId(dataSource);
        settings.update(rootId, Map.of(SettingKeys.NEXORA_API_KEY, "nx_TestKeySecret9876abcd", SettingKeys.NEXORA_BASE_URL, nexora.baseUrl()));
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
    void unconfiguredNexoraLeavesLiveState() {
        for (String k : SettingKeys.NEXORA) settings.clear(rootId, k);
        int before = nexora.requests().size();
        sweep();
        assertThat(meteredMinutes()).isZero();
        assertThat(liveSince()).isNotNull();
        assertThat(nexora.requests()).hasSize(before);
    }
}
