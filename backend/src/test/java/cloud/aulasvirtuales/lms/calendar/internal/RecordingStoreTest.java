package cloud.aulasvirtuales.lms.calendar.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.calendar.internal.RecordingStore.Row;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.transaction.support.TransactionTemplate;

class RecordingStoreTest extends AbstractIntegrationTest {
    @Autowired RecordingStore store;
    @Autowired EventStore events;
    @Autowired TestFixtures fixtures;
    @Autowired Environment env;
    @Autowired TransactionTemplate tx;

    private UUID event(TestFixtures.ProvisionedTenant t) {
        return events.insert(new EventStore.Row(null, null, "Clase", "", Instant.parse("2026-11-03T15:00:00Z"), 60, "America/Guayaquil", "ONLINE",
                "https://zoom.us/j/1", null, null, t.adminUserId(), null, null, 0, null, null, null, false, null, null, null, null, null));
    }

    private static Row row(UUID event, UUID rtk, UUID meeting, String status) {
        return new Row(null, event, rtk, meeting, null, status, null, null, null, null, null, null, null, null, null, null);
    }

    private static Row patch(String inbox, Long size, Integer duration, Instant stopped) {
        return new Row(null, null, null, null, null, null, null, null, inbox, size, duration, null, stopped, null, null, null);
    }

    private UUID readyAsset(UUID tenant) {
        UUID id = UUID.randomUUID();
        try (var ds = new SingleConnectionDataSource(env.getRequiredProperty("spring.flyway.url"), env.getRequiredProperty("spring.flyway.user"),
                env.getRequiredProperty("spring.flyway.password"), true)) {
            new JdbcTemplate(ds).update("INSERT INTO asset(id, tenant_id, storage_key, content_type, size_bytes, original_filename, visibility, status, purpose) "
                    + "VALUES (?, ?, ?, 'video/mp4', 10, 'g.mp4', 'PRIVATE', 'READY', 'COURSE_VIDEO')", id, tenant, "store/" + id);
        }
        return id;
    }

    @Test
    void insertFindAndByEvent() {
        var t = fixtures.provision("recst");
        TenantContext.runAs(t.tenantId(), () -> {
            UUID e = event(t), rtk = UUID.randomUUID(), meeting = UUID.randomUUID();
            UUID id = store.insert(row(e, rtk, meeting, "RECORDING"));
            Row saved = store.find(id).orElseThrow();
            assertThat(saved.eventId()).isEqualTo(e);
            assertThat(saved.rtkMeetingId()).isEqualTo(meeting);
            assertThat(saved.status()).isEqualTo("RECORDING");
            assertThat(saved.sizeBytes()).isNull();
            assertThat(saved.durationSeconds()).isNull();
            assertThat(store.findByRtkId(rtk)).map(Row::id).contains(id);
            assertThat(store.insert(row(e, rtk, meeting, "RECORDING"))).as("misma grabación de RealtimeKit: devuelve la existente").isEqualTo(id);
            UUID other = store.insert(row(e, UUID.randomUUID(), meeting, "RECORDING"));
            assertThat(store.byEvent(e)).extracting(Row::id).containsExactly(id, other);
            assertThat(store.eventOfMeeting(meeting)).contains(e);
            assertThat(store.eventOfMeeting(UUID.randomUUID())).isEmpty();
            assertThat(store.delete(id)).isTrue();
            assertThat(store.find(id)).isEmpty();
        });
    }

    @Test
    void advanceOnlyMovesForwardAndAppliesThePatch() {
        var t = fixtures.provision("recadv");
        TenantContext.runAs(t.tenantId(), () -> {
            UUID id = store.insert(row(event(t), UUID.randomUUID(), UUID.randomUUID(), "RECORDING"));
            Instant stop = Instant.parse("2026-11-03T16:00:00Z");
            assertThat(store.advance(id, "UPLOADING", patch(null, null, null, null))).isTrue();
            assertThat(store.advance(id, "UPLOADING", patch(null, null, null, null))).as("mismo estado: nada que avanzar").isFalse();
            assertThat(store.advance(id, "RECORDING", patch(null, null, null, null))).isFalse();
            assertThat(store.advance(id, "IMPORTING", patch("t/e/f.mp4", 10L, 30, stop))).isTrue();
            Row r = store.find(id).orElseThrow();
            assertThat(r.status()).isEqualTo("IMPORTING");
            assertThat(r.inboxKey()).isEqualTo("t/e/f.mp4");
            assertThat(r.sizeBytes()).isEqualTo(10L);
            assertThat(r.durationSeconds()).isEqualTo(30);
            assertThat(r.stoppedAt()).isEqualTo(stop);
            assertThat(store.advance(id, "UPLOADING", patch("otra", 99L, 99, null))).isFalse();
            assertThat(store.find(id).orElseThrow().inboxKey()).isEqualTo("t/e/f.mp4");
        });
    }

    @Test
    void failIsRefusedOnReadyAndAFailedRowDoesNotAdvance() {
        var t = fixtures.provision("recfail");
        UUID asset = readyAsset(t.tenantId());
        TenantContext.runAs(t.tenantId(), () -> {
            UUID e = event(t);
            UUID failing = store.insert(row(e, UUID.randomUUID(), UUID.randomUUID(), "UPLOADING"));
            assertThat(store.fail(failing, "rtk-errored")).isTrue();
            Row f = store.find(failing).orElseThrow();
            assertThat(f.status()).isEqualTo("FAILED");
            assertThat(f.error()).isEqualTo("rtk-errored");
            assertThat(store.advance(failing, "IMPORTING", patch("x", null, null, null))).isFalse();

            UUID done = store.insert(row(e, UUID.randomUUID(), UUID.randomUUID(), "IMPORTING"));
            UUID early = store.insert(row(e, UUID.randomUUID(), UUID.randomUUID(), "UPLOADING"));
            assertThat(store.ready(early, asset)).as("READY solo desde IMPORTING o FAILED").isFalse();
            assertThat(store.ready(failing, asset)).as("un FAILED puede recuperarse").isTrue();
            assertThat(store.ready(done, asset)).isTrue();
            assertThat(store.ready(done, asset)).isFalse();
            assertThat(store.fail(done, "late")).isFalse();
            assertThat(store.advance(done, "READY", patch(null, null, null, null))).isFalse();
            Row r = store.find(done).orElseThrow();
            assertThat(r.status()).isEqualTo("READY");
            assertThat(r.assetId()).isEqualTo(asset);
            assertThat(r.error()).isNull();
        });
    }

    @Test
    void staleLockImportingAndPublished() {
        var t = fixtures.provision("recstale");
        TenantContext.runAs(t.tenantId(), () -> {
            UUID e = event(t);
            UUID importing = store.insert(row(e, UUID.randomUUID(), UUID.randomUUID(), "IMPORTING"));
            UUID uploading = store.insert(row(e, UUID.randomUUID(), UUID.randomUUID(), "UPLOADING"));
            UUID recording = store.insert(row(e, UUID.randomUUID(), UUID.randomUUID(), "RECORDING"));
            Instant later = Instant.now().plusSeconds(60);
            assertThat(store.stale(Set.of("IMPORTING", "UPLOADING"), later, 10)).extracting(Row::id).containsExactlyInAnyOrder(importing, uploading);
            assertThat(store.stale(Set.of("IMPORTING"), later, 10)).extracting(Row::id).containsExactly(importing);
            assertThat(store.stale(Set.of("IMPORTING"), later, 0)).isEmpty();
            assertThat(store.stale(Set.of("RECORDING"), Instant.now().minusSeconds(3600), 10)).isEmpty();
            assertThat(store.stale(Set.of(), later, 10)).isEqualTo(List.of());
            assertThat(store.lockImporting(importing)).isPresent();
            assertThat(store.lockImporting(uploading)).isEmpty();
            assertThat(store.lockImporting(recording)).isEmpty();
        });
    }

    @Test
    void setPublishedIgnoresNonReadyRows() {
        var t = fixtures.provision("recpub");
        UUID asset = readyAsset(t.tenantId());
        TenantContext.runAs(t.tenantId(), () -> {
            UUID e = event(t);
            UUID importing = store.insert(row(e, UUID.randomUUID(), UUID.randomUUID(), "IMPORTING"));
            UUID failed = store.insert(row(e, UUID.randomUUID(), UUID.randomUUID(), "FAILED"));
            UUID ready = store.insert(row(e, UUID.randomUUID(), UUID.randomUUID(), "IMPORTING"));
            assertThat(store.attachAsset(ready, asset)).isTrue();
            assertThat(store.ready(ready, asset)).isTrue();
            Instant untouched = store.find(importing).orElseThrow().updatedAt();
            assertThat(store.setPublished(importing, null)).as("solo una READY se marca publicada").isFalse();
            assertThat(store.setPublished(failed, null)).isFalse();
            assertThat(store.find(importing).orElseThrow().updatedAt()).isEqualTo(untouched);
            assertThat(store.setPublished(ready, null)).isTrue();
            assertThat(store.setPublished(UUID.randomUUID(), null)).isFalse();
        });
    }

    @Test
    void insertWithAnRtkRecordingIdOwnedByAnotherTenantNeitherWritesNorMovesIt() {
        var a = fixtures.provision("recxa");
        var b = fixtures.provision("recxb");
        UUID rtk = UUID.randomUUID(), meeting = UUID.randomUUID();
        UUID eventA = TenantContext.runAs(a.tenantId(), () -> event(a));
        UUID id = TenantContext.runAs(a.tenantId(), () -> store.insert(row(eventA, rtk, meeting, "UPLOADING")));
        UUID eventB = TenantContext.runAs(b.tenantId(), () -> event(b));
        UUID stolen = TenantContext.runAs(b.tenantId(), () -> store.insert(row(eventB, rtk, UUID.randomUUID(), "RECORDING")));
        assertThat(stolen).isNull();
        TenantContext.runAs(b.tenantId(), () -> assertThat(store.byEvent(eventB)).isEmpty());
        TenantContext.runAs(a.tenantId(), () -> {
            Row r = store.find(id).orElseThrow();
            assertThat(r.eventId()).isEqualTo(eventA);
            assertThat(r.rtkMeetingId()).isEqualTo(meeting);
            assertThat(r.status()).isEqualTo("UPLOADING");
        });
    }

    @Test
    void anotherTenantDoesNotSeeTheRows() {
        var a = fixtures.provision("recta");
        var b = fixtures.provision("rectb");
        UUID rtk = UUID.randomUUID();
        UUID id = TenantContext.runAs(a.tenantId(), () -> store.insert(row(event(a), rtk, UUID.randomUUID(), "RECORDING")));
        TenantContext.runAs(b.tenantId(), () -> {
            assertThat(store.find(id)).isEmpty();
            assertThat(store.findByRtkId(rtk)).isEmpty();
            assertThat(store.fail(id, "x")).isFalse();
        });
    }
    @Test
    void leaseAttachRecordAttemptAndImportable() {
        var t = fixtures.provision("reclease");
        TenantContext.runAs(t.tenantId(), () -> {
            UUID id = store.insert(row(event(t), UUID.randomUUID(), UUID.randomUUID(), "IMPORTING"));
            assertThat(store.lease(id, java.time.Duration.ofMinutes(45))).as("recién creada: libre").isTrue();
            assertThat(store.lease(id, java.time.Duration.ofMinutes(45))).as("arrendada: ocupada").isFalse();
            assertThat(store.find(id).orElseThrow().updatedAt()).isAfter(Instant.now().plusSeconds(40 * 60));
            assertThat(store.importable(java.time.Duration.ZERO, 10)).as("arrendada: no se retoma").isEmpty();

            UUID asset = readyAsset(t.tenantId());
            Instant leasedUntil = store.find(id).orElseThrow().updatedAt();
            assertThat(store.attachAsset(id, asset)).isTrue();
            Row attached = store.find(id).orElseThrow();
            assertThat(attached.assetId()).isEqualTo(asset);
            assertThat(attached.status()).isEqualTo("IMPORTING");
            assertThat(attached.updatedAt()).as("attachAsset no toca el arrendamiento").isEqualTo(leasedUntil);

            assertThat(store.recordAttempt(id, "inbox-error#1")).isTrue();
            Row released = store.find(id).orElseThrow();
            assertThat(released.error()).isEqualTo("inbox-error#1");
            assertThat(released.updatedAt()).as("liberada").isBeforeOrEqualTo(Instant.now().plusSeconds(1));
            assertThat(store.importable(java.time.Duration.ofMinutes(5), 10)).as("recién liberada: espera").isEmpty();
            assertThat(store.importable(java.time.Duration.ZERO, 10)).extracting(Row::id).containsExactly(id);
            assertThat(store.lease(id, java.time.Duration.ofMinutes(45))).as("liberada: otro puede tomarla").isTrue();
            assertThat(store.ready(id, asset)).isTrue();
            assertThat(store.recordAttempt(id, "x#2")).as("solo en IMPORTING").isFalse();
        });
    }
    @Test
    void touchNeverReleasesALeasedImportingRow() {
        var t = fixtures.provision("rectouch");
        TenantContext.runAs(t.tenantId(), () -> {
            UUID e = event(t);
            UUID leased = store.insert(row(e, UUID.randomUUID(), UUID.randomUUID(), "IMPORTING"));
            assertThat(store.lease(leased, java.time.Duration.ofMinutes(45))).isTrue();
            Instant until = store.find(leased).orElseThrow().updatedAt();
            assertThat(store.touch(leased)).as("una fila IMPORTING no se toca").isFalse();
            assertThat(store.find(leased).orElseThrow().updatedAt()).isEqualTo(until);

            UUID uploading = store.insert(row(e, UUID.randomUUID(), UUID.randomUUID(), "UPLOADING"));
            Instant before = store.find(uploading).orElseThrow().updatedAt();
            assertThat(store.touch(uploading)).isTrue();
            assertThat(store.find(uploading).orElseThrow().updatedAt()).isAfter(before);
        });
    }
}
