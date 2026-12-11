package cloud.aulasvirtuales.lms.material.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.media.internal.MediaJobs;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.FakeVideoService;
import cloud.aulasvirtuales.lms.support.VideoServiceTestSettings;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

@Import(MaterialFlowSupport.MemoryStorage.class)
class MediaJobsTest extends VideoServiceFlowSupport {

    @Autowired MediaJobs jobs;

    /** The queue is global and other classes fill it: without emptying it, claim(20) might not reach this test's row. */
    @BeforeEach
    void emptyQueue() { new JdbcTemplate(dataSource).update("DELETE FROM media_remote_deletion"); }

    int poll() { return TenantContext.runAs(t.tenantId(), () -> jobs.pollPending()); }

    void quietFor(String guid, String interval) {
        tenantSql(jdbc -> jdbc.update("UPDATE media_video SET updated_at = now() - ?::interval WHERE external_id = ?", interval, guid));
    }

    void due(String vid) {
        new JdbcTemplate(dataSource).update("UPDATE media_remote_deletion SET next_attempt_at = now() WHERE external_id = ?", vid);
    }

    Integer attempts(String guid) {
        return new JdbcTemplate(dataSource).queryForObject("SELECT attempts FROM media_remote_deletion WHERE external_id = ?", Integer.class, guid);
    }

    /** A pending item whose deletion the service rejects with a 500. */
    String deletedWhileTheServiceFails() {
        String item = serviceVideoItem(section("Vídeos"), "clase.mp4", 10);
        String vid = serviceIdOf(item);
        service.failWith("DELETE", "/v1/videos/*", 500, "INTERNAL");
        assertThat(api.delete(teacher, "/api/tenant/items/" + item)).hasStatus(204);
        return vid;
    }

    @Test
    void deletingTheItemNeverWaitsForTheServiceAndTheQueueRetriesUntilItAccepts() {
        String vid = deletedWhileTheServiceFails();
        assertThat(jobs.processDeletions()).isZero();
        assertThat(attempts(vid)).isEqualTo(1);
        assertThat(jobs.processDeletions()).isZero();            // not due yet: exponential wait
        assertThat(attempts(vid)).isEqualTo(1);

        service.clearFailures();
        due(vid);
        assertThat(jobs.processDeletions()).isZero();            // first 200: a courtesy retry is left
        assertThat(service.video(vid)).isEmpty();
        due(vid);
        assertThat(jobs.processDeletions()).isEqualTo(1);
        assertThat(deletionQueued(vid)).isFalse();
    }

    @Test
    void withoutTheVideoServiceTheJobsDoNothing() {
        String vid = serviceIdOf(serviceVideoItem(section("Vídeos"), "clase.mp4", 10));
        quietFor(vid, "4 minutes");
        String waiting = queued(FakeVideoService.PROJECT_ID, 0);
        VideoServiceTestSettings.clear(settings, rootId);
        assertThat(poll()).isZero();
        assertThat(jobs.processDeletions()).isZero();
        assertThat(attempts(waiting)).isZero();
    }

    @Test
    void anotherReplicaPollingTheSameInstitutionMakesThisPassSkipIt() throws Exception {
        String vid = serviceIdOf(serviceVideoItem(section("Vídeos"), "clase.mp4", 10));
        service.setStatus(vid, "ready", 60.0, 500L);
        quietFor(vid, "4 minutes");
        try (Connection other = dataSource.getConnection()) {
            other.setAutoCommit(false);                          // the other replica holds its transaction lock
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
        String vid = deletedWhileTheServiceFails();
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        jdbc.update("UPDATE media_remote_deletion SET attempts = 3 WHERE external_id = ?", vid);
        assertThat(jobs.processDeletions()).isZero();
        assertThat(waitMinutes(jdbc, vid)).isBetween(7.9, 8.1);            // 1 min · 2^3
        assertThat(jdbc.queryForObject("SELECT last_error FROM media_remote_deletion WHERE external_id = ?", String.class, vid)).isNotBlank();

        jdbc.update("UPDATE media_remote_deletion SET attempts = 20, next_attempt_at = now() WHERE external_id = ?", vid);
        assertThat(jobs.processDeletions()).isZero();
        assertThat(waitMinutes(jdbc, vid)).isBetween(359.9, 360.1);        // 6 h cap
        assertThat(attempts(vid)).isEqualTo(21);
    }

    private static double waitMinutes(JdbcTemplate jdbc, String guid) {
        return jdbc.queryForObject("SELECT extract(epoch FROM next_attempt_at - now()) / 60 FROM media_remote_deletion WHERE external_id = ?",
                Double.class, guid);
    }

    /** Enqueues a due deletion of a video the fake service does not know (the 404 counts as done). */
    private String queued(String projectId, int attempts) {
        String vid = "vid_" + UUID.randomUUID().toString().replace("-", "").substring(0, 26).toUpperCase(Locale.ROOT);
        new JdbcTemplate(dataSource).update(
                "INSERT INTO media_remote_deletion(id, provider, library_id, external_id, attempts) VALUES (?, 'VIDEO_SERVICE', ?, ?, ?)",
                UUID.randomUUID(), projectId, vid, attempts);
        return vid;
    }

    @Test
    void aRowThatKeepsFailingForeverNeitherOverflowsTheWaitNorBlocksTheQueue() {
        String stuck = queued("prj_01J9ZX4Y7Q8R2K5M3N6P0T1V2X", 1000);       // another project: retried forever
        String other = queued(FakeVideoService.PROJECT_ID, 0);
        assertThat(jobs.processDeletions()).isEqualTo(1);
        assertThat(deletionQueued(other)).isFalse();
        assertThat(attempts(stuck)).isEqualTo(1001);
        assertThat(waitMinutes(new JdbcTemplate(dataSource), stuck)).isBetween(359.9, 360.1);
    }

    @Test
    void aDeletionLockedByAnotherReplicaIsSkippedAndTheRestAreClaimed() throws Exception {
        String busy = queued(FakeVideoService.PROJECT_ID, 0);
        String free = queued(FakeVideoService.PROJECT_ID, 0);
        try (Connection other = dataSource.getConnection()) {
            other.setAutoCommit(false);                          // the other replica has claimed (locked) a row
            try (PreparedStatement ps = other.prepareStatement("SELECT id FROM media_remote_deletion WHERE external_id = ? FOR UPDATE")) {
                ps.setString(1, busy);
                ps.execute();
            }
            try {
                // in another thread: without SKIP LOCKED it would wait for the lock instead of skipping it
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
