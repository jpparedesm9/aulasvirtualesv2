package cloud.aulasvirtuales.lms.material.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.media.internal.MediaJobs;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.BunnyTestSettings;
import cloud.aulasvirtuales.lms.support.FakeBunny;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

@Import(MaterialFlowSupport.MemoryStorage.class)
class MediaJobsTest extends VideoFlowSupport {

    @Autowired MediaJobs jobs;

    /** La cola es global y la llenan otras clases: sin vaciarla, claim(20) podría no llegar al GUID del test. */
    @BeforeEach
    void emptyQueue() { new JdbcTemplate(dataSource).update("DELETE FROM media_remote_deletion"); }

    int poll() { return TenantContext.runAs(t.tenantId(), () -> jobs.pollPending()); }

    void quietFor(String guid, String interval) {
        tenantSql(jdbc -> jdbc.update("UPDATE media_video SET updated_at = now() - ?::interval WHERE external_id = ?", interval, guid));
    }

    Integer attempts(String guid) {
        return new JdbcTemplate(dataSource).queryForObject("SELECT attempts FROM media_remote_deletion WHERE external_id = ?", Integer.class, guid);
    }

    @Test
    void pollingOnlyRereadsVideosThatWentQuietForThreeMinutes() {
        String item = videoItem(section("Vídeos"), "clase.mp4", 10);
        String guid = guidOf(item);
        bunny.setStatus(guid, 4, 60, 500);
        assertThat(poll()).isZero();                             // recién creado: aún no
        quietFor(guid, "4 minutes");
        assertThat(poll()).isEqualTo(1);
        assertThat(videoStatusOf(item)).isEqualTo("READY");
        assertThat(poll()).isZero();                             // ya no está pendiente
    }

    @Test
    void aClaimedVideoIsNotPolledAgainRightAway() {
        String item = videoItem(section("Vídeos"), "clase.mp4", 10);
        String guid = guidOf(item);
        bunny.setStatus(guid, 2, 0, 0);                          // sigue en proceso
        quietFor(guid, "10 minutes");
        assertThat(poll()).isEqualTo(1);
        assertThat(poll()).isZero();                             // el reclamo renovó updated_at
        assertThat(videoStatusOf(item)).isEqualTo("PROCESSING");
    }

    @Test
    void deletingTheItemNeverWaitsForBunnyAndTheQueueRetriesUntilItAccepts() {
        String item = videoItem(section("Vídeos"), "clase.mp4", 10);
        String guid = guidOf(item);
        bunny.failWith("DELETE", "/videos", 500);
        assertThat(api.delete(teacher, "/api/tenant/items/" + item)).hasStatus(204);
        assertThat(jobs.processDeletions()).isZero();
        assertThat(attempts(guid)).isEqualTo(1);
        assertThat(jobs.processDeletions()).isZero();            // aún no toca: espera exponencial
        assertThat(attempts(guid)).isEqualTo(1);

        bunny.clearFailures();
        new JdbcTemplate(dataSource).update("UPDATE media_remote_deletion SET next_attempt_at = now() WHERE external_id = ?", guid);
        assertThat(jobs.processDeletions()).isGreaterThanOrEqualTo(1);
        assertThat(deletionQueued(guid)).isFalse();
        assertThat(bunny.video(guid)).isEmpty();
    }

    @Test
    void withoutBunnyTheJobsDoNothing() {
        BunnyTestSettings.clear(settings, rootId);
        assertThat(poll()).isZero();
        assertThat(jobs.processDeletions()).isZero();
    }

    @Test
    void anotherReplicaPollingTheSameInstitutionMakesThisPassSkipIt() throws Exception {
        String item = videoItem(section("Vídeos"), "clase.mp4", 10);
        String guid = guidOf(item);
        bunny.setStatus(guid, 4, 60, 500);
        quietFor(guid, "4 minutes");
        try (Connection other = dataSource.getConnection()) {
            other.setAutoCommit(false);                          // la otra réplica tiene el bloqueo de su transacción
            try (PreparedStatement ps = other.prepareStatement("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))")) {
                ps.setString(1, "media-poll:" + t.tenantId());
                ps.execute();
            }
            assertThat(poll()).isZero();
            other.rollback();
        }
        assertThat(poll()).isEqualTo(1);
    }

    @Test
    void theRetryWaitDoublesAndNeverExceedsSixHours() {
        String item = videoItem(section("Vídeos"), "clase.mp4", 10);
        String guid = guidOf(item);
        bunny.failWith("DELETE", "/videos", 500);
        assertThat(api.delete(teacher, "/api/tenant/items/" + item)).hasStatus(204);
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        jdbc.update("UPDATE media_remote_deletion SET attempts = 3 WHERE external_id = ?", guid);
        assertThat(jobs.processDeletions()).isZero();
        assertThat(waitMinutes(jdbc, guid)).isBetween(7.9, 8.1);           // 1 min · 2^3
        assertThat(jdbc.queryForObject("SELECT last_error FROM media_remote_deletion WHERE external_id = ?", String.class, guid)).isNotBlank();

        jdbc.update("UPDATE media_remote_deletion SET attempts = 20, next_attempt_at = now() WHERE external_id = ?", guid);
        assertThat(jobs.processDeletions()).isZero();
        assertThat(waitMinutes(jdbc, guid)).isBetween(359.9, 360.1);       // tope de 6 h
        assertThat(attempts(guid)).isEqualTo(21);
    }

    private static double waitMinutes(JdbcTemplate jdbc, String guid) {
        return jdbc.queryForObject("SELECT extract(epoch FROM next_attempt_at - now()) / 60 FROM media_remote_deletion WHERE external_id = ?",
                Double.class, guid);
    }

    /** Encola directamente un borrado vencido (GUID que FakeBunny no conoce: el 404 cuenta como hecho). */
    private String queued(String libraryId, int attempts) {
        String guid = UUID.randomUUID().toString();
        new JdbcTemplate(dataSource).update("INSERT INTO media_remote_deletion(id, library_id, external_id, attempts) VALUES (?, ?, ?, ?)",
                UUID.randomUUID(), libraryId, guid, attempts);
        return guid;
    }

    @Test
    void aRowThatKeepsFailingForeverNeitherOverflowsTheWaitNorBlocksTheQueue() {
        String stuck = queued("99999", 1000);                    // otra biblioteca: se reintenta siempre (Ruling)
        String other = queued(FakeBunny.LIBRARY_ID, 0);
        assertThat(jobs.processDeletions()).isEqualTo(1);
        assertThat(deletionQueued(other)).isFalse();
        assertThat(attempts(stuck)).isEqualTo(1001);
        assertThat(waitMinutes(new JdbcTemplate(dataSource), stuck)).isBetween(359.9, 360.1);
    }

    @Test
    void aDeletionLockedByAnotherReplicaIsSkippedAndTheRestAreClaimed() throws Exception {
        String busy = queued(FakeBunny.LIBRARY_ID, 0);
        String free = queued(FakeBunny.LIBRARY_ID, 0);
        try (Connection other = dataSource.getConnection()) {
            other.setAutoCommit(false);                          // la otra réplica tiene reclamada (bloqueada) una fila
            try (PreparedStatement ps = other.prepareStatement("SELECT id FROM media_remote_deletion WHERE external_id = ? FOR UPDATE")) {
                ps.setString(1, busy);
                ps.execute();
            }
            try {
                // en otro hilo: sin SKIP LOCKED se quedaría esperando el bloqueo en vez de saltarlo
                assertThat(CompletableFuture.supplyAsync(jobs::processDeletions).get(10, TimeUnit.SECONDS)).isEqualTo(1);
            } finally {
                other.rollback();
            }
        }
        assertThat(deletionQueued(free)).isFalse();
        assertThat(attempts(busy)).isZero();
        assertThat(jobs.processDeletions()).isEqualTo(1);
        assertThat(deletionQueued(busy)).isFalse();
    }
}
