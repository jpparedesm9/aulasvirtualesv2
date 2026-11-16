package cloud.aulasvirtuales.lms.calendar.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class EventStoreTest extends AbstractIntegrationTest {
    @Autowired EventStore store;
    @Autowired TestFixtures fixtures;

    private static EventStore.Row row(Instant startsAt, UUID by) {
        return new EventStore.Row(null, null, "Clase en vivo", "", startsAt, 60, "America/Guayaquil", "ONLINE",
                "https://zoom.us/j/1", null, null, by, null, null, 0, null, null, null, false, null, null, null, null, null);
    }

    @Test
    void insertFindUpdateDeleteWithinTenant() {
        var t = fixtures.provision("cal");
        Instant start = Instant.parse("2026-11-03T15:00:00Z");
        TenantContext.runAs(t.tenantId(), () -> {
            UUID id = store.insert(row(start, t.adminUserId()));
            EventStore.Row saved = store.find(id).orElseThrow();
            assertThat(saved.title()).isEqualTo("Clase en vivo");
            assertThat(saved.sequence()).isZero();
            assertThat(saved.endsAt()).isEqualTo(start.plus(Duration.ofHours(1)));
            assertThat(store.update(saved.withTitle("Clase movida").withStartsAt(start.plus(Duration.ofHours(1))).withSequence(1))).isTrue();
            assertThat(store.find(id).orElseThrow().sequence()).isEqualTo(1);
            assertThat(store.delete(id)).isTrue();
            assertThat(store.find(id)).isEmpty();
        });
    }

    @Test
    void aLiveMeetingIsClaimedOnceForMetering() {
        var t = fixtures.provision("callive");
        Instant since = Instant.parse("2026-11-03T15:00:00.123456Z");
        TenantContext.runAs(t.tenantId(), () -> {
            UUID id = store.insert(row(since, t.adminUserId()));
            UUID meeting = UUID.randomUUID();
            store.setMeeting(id, meeting);
            store.setLive(meeting, since);
            EventStore.LiveMeeting live = store.liveByMeeting(meeting).orElseThrow();
            // la otra réplica (o un aviso de fin repetido) leyó lo mismo: solo una reclama la fila y mide
            assertThat(store.claimLive(live.eventId(), live.liveSince())).isTrue();
            assertThat(store.claimLive(live.eventId(), live.liveSince())).isFalse();
            assertThat(store.liveByMeeting(meeting)).isEmpty();
            // una reunión que volvió a empezar no la reclama quien leyó el inicio anterior
            store.setLive(meeting, since.plus(Duration.ofHours(1)));
            assertThat(store.claimLive(live.eventId(), live.liveSince())).isFalse();
            assertThat(store.liveByMeeting(meeting)).isPresent();
        });
    }

    @Test
    void anotherTenantDoesNotSeeTheEvent() {
        var a = fixtures.provision("cala");
        var b = fixtures.provision("calb");
        UUID id = TenantContext.runAs(a.tenantId(), () -> store.insert(row(Instant.parse("2026-11-03T15:00:00Z"), a.adminUserId())));
        TenantContext.runAs(b.tenantId(), () -> assertThat(store.find(id)).isEmpty());
    }

    @Test
    void reminderCandidatesAreWithinLeadAndMarkedOnce() {
        var t = fixtures.provision("calr");
        Instant now = Instant.parse("2026-11-02T15:00:00Z");
        TenantContext.runAs(t.tenantId(), () -> {
            UUID soon = store.insert(row(now.plus(Duration.ofHours(23)), t.adminUserId()));
            store.insert(row(now.plus(Duration.ofHours(30)), t.adminUserId()));
            store.insert(row(now.minus(Duration.ofHours(1)), t.adminUserId()));
            List<EventStore.Row> due = store.reminderCandidates(now, Duration.ofHours(24));
            assertThat(due).extracting(EventStore.Row::id).containsExactly(soon);
            assertThat(store.markReminded(soon, now)).isTrue();
            assertThat(store.markReminded(soon, now)).isFalse();
            assertThat(store.reminderCandidates(now, Duration.ofHours(24))).isEmpty();
            assertThat(store.clearReminder(soon)).isTrue();
            assertThat(store.reminderCandidates(now, Duration.ofHours(24))).hasSize(1);
        });
    }

    @Test
    void betweenReturnsInstitutionEventsOnlyWhenAsked() {
        var t = fixtures.provision("calb2");
        TenantContext.runAs(t.tenantId(), () -> {
            UUID inst = store.insert(row(Instant.parse("2026-11-03T15:00:00Z"), t.adminUserId()));
            Instant from = Instant.parse("2026-11-01T00:00:00Z"), to = Instant.parse("2026-11-30T00:00:00Z");
            assertThat(store.between(from, to, List.of(UUID.randomUUID()), true)).extracting(EventStore.Row::id).containsExactly(inst);
            assertThat(store.between(from, to, List.of(), true)).extracting(EventStore.Row::id).containsExactly(inst);
            assertThat(store.between(from, to, List.of(), false)).isEmpty();
            // un evento que empieza antes del rango pero termina dentro también cuenta
            store.insert(new EventStore.Row(null, null, "Larga", "", Instant.parse("2026-10-31T23:30:00Z"), 60, "UTC", "IN_PERSON", null, "Aula 1", null, t.adminUserId(), null, null, 0, null, null, null, false, null, null, null, null, null));
            assertThat(store.between(from, to, List.of(), true)).hasSize(2);
        });
    }

    /** La cota inferior sargable (starts_at > from − 1440 min) no pierde los eventos de un día que siguen en curso al empezar el rango. */
    @Test
    void betweenKeepsAFullDayEventStillRunningAtFromAndDropsOneThatAlreadyEnded() {
        var t = fixtures.provision("calb3");
        Instant from = Instant.parse("2026-11-10T00:00:00Z"), to = Instant.parse("2026-11-11T00:00:00Z");
        TenantContext.runAs(t.tenantId(), () -> {
            UUID running = store.insert(day(from.minus(Duration.ofMinutes(1439)), t.adminUserId())); // termina a las 00:01 del día 10
            store.insert(day(from.minus(Duration.ofMinutes(1440)), t.adminUserId()));                  // termina justo en from: no solapa
            store.insert(day(from.minus(Duration.ofDays(3)), t.adminUserId()));
            assertThat(store.between(from, to, List.of(), true)).extracting(EventStore.Row::id).containsExactly(running);
        });
    }

    private static EventStore.Row day(Instant startsAt, UUID by) {
        return new EventStore.Row(null, null, "Jornada", "", startsAt, 1440, "UTC", "IN_PERSON", null, "Aula 1", null, by, null, null, 0, null, null, null, false, null, null, null, null, null);
    }
}
