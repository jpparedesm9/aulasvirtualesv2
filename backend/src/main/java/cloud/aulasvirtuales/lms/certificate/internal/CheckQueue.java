package cloud.aulasvirtuales.lms.certificate.internal;

import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.TreeSet;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Class: CheckQueue
 *
 * Queue of people to re-evaluate ({@code certificate_check}) and how far the closing sweep got ({@code certificate_sweep}), with
 * forced RLS. Only an act on the person enqueues (spec front C §4.6): {@link CertificateTriggers} and the sweep of
 * {@link CertificateJobs}; no staff route does.
 */
@Component
class CheckQueue {

    /** A person pending re-evaluation in a course. */
    record Check(UUID courseId, UUID userId) { }

    /** The locked row: failed attempts and when it was enqueued (the person's latest act). */
    record Pending(int attempts, Instant enqueuedAt) { }

    private final JdbcClient jdbc;

    CheckQueue(JdbcTemplate template) { this.jdbc = JdbcClient.create(template); }

    /**
     * Enqueues these people of the course only if the course has some active certificate type; returns how many rows it wrote. Runs
     * in the caller's transaction, which must exist (deliberately no annotation: that way a failure does not mark the act's
     * transaction for rollback, see {@link CertificateTriggers}). If the person was already in the queue it renews their row
     * ({@code enqueued_at}, attempts back to zero) instead of doing nothing: that write waits for the job to release the row if it is
     * processing it, so an act that arrives while the person is being evaluated is never lost (the job deletes the row and this insert
     * recreates it). The renewal also clears the wait of a retry ({@code retry_at}): the new act is reviewed on the next round.
     */
    int enqueue(UUID courseId, Collection<UUID> userIds) {
        if (userIds.isEmpty()) return 0;
        // no duplicates (ON CONFLICT DO UPDATE does not accept the same row twice) and in a fixed order, so two inserts do not cross paths
        UUID[] users = new TreeSet<>(userIds).toArray(UUID[]::new);
        return jdbc.sql("""
                INSERT INTO certificate_check (tenant_id, course_id, user_id)
                SELECT :tenant, :course, u FROM unnest(CAST(:users AS uuid[])) WITH ORDINALITY AS t(u, n)
                 WHERE EXISTS (SELECT 1 FROM course_certificate c
                                WHERE c.course_id = :course AND (c.participation_enabled OR c.approval_enabled))
                 ORDER BY n
                ON CONFLICT (course_id, user_id) DO UPDATE SET enqueued_at = now(), attempts = 0, retry_at = NULL""")
                .param("tenant", TenantContext.require()).param("course", courseId).param("users", users).update();
    }

    /**
     * The {@code max} oldest rows that are due at {@code now} (no pending retry or with its wait elapsed), without locking them
     * (each one is locked when processed, see {@link #lock}).
     */
    @Transactional(readOnly = true)
    List<Check> due(Instant now, int max) {
        return jdbc.sql("""
                SELECT course_id, user_id FROM certificate_check WHERE retry_at IS NULL OR retry_at <= :now
                 ORDER BY enqueued_at, course_id, user_id LIMIT :max""")
                .param("now", Timestamp.from(now)).param("max", max)
                .query((rs, n) -> new Check(rs.getObject("course_id", UUID.class), rs.getObject("user_id", UUID.class)))
                .list();
    }

    /**
     * Locks the row until the end of the transaction and returns its failed attempts and when it was enqueued; empty if it no longer
     * exists or another transaction holds it (another job, or an act that is renewing it: it will be seen on the next round).
     */
    @Transactional
    Optional<Pending> lock(UUID courseId, UUID userId) {
        return jdbc.sql("""
                SELECT attempts, enqueued_at FROM certificate_check WHERE course_id = :course AND user_id = :user FOR UPDATE SKIP LOCKED""")
                .param("course", courseId).param("user", userId)
                .query((rs, n) -> new Pending(rs.getInt("attempts"), rs.getTimestamp("enqueued_at").toInstant()))
                .optional();
    }

    @Transactional
    void delete(UUID courseId, UUID userId) {
        jdbc.sql("DELETE FROM certificate_check WHERE course_id = :course AND user_id = :user")
                .param("course", courseId).param("user", userId).update();
    }

    /** One more failed attempt; the row stays in the queue, but it is not tried again before {@code retryAt}. */
    @Transactional
    void failed(UUID courseId, UUID userId, Instant retryAt) {
        jdbc.sql("UPDATE certificate_check SET attempts = attempts + 1, retry_at = :retry WHERE course_id = :course AND user_id = :user")
                .param("retry", Timestamp.from(retryAt)).param("course", courseId).param("user", userId).update();
    }

    /** How far the activity closes were swept, locking the row; empty if it was never swept. */
    @Transactional
    Optional<Instant> closedUntil() {
        return jdbc.sql("SELECT closed_until FROM certificate_sweep FOR UPDATE").query(Timestamp.class).optional().map(Timestamp::toInstant);
    }

    @Transactional
    void closeUntil(Instant until) {
        jdbc.sql("""
                INSERT INTO certificate_sweep (tenant_id, closed_until) VALUES (:tenant, :until)
                ON CONFLICT (tenant_id) DO UPDATE SET closed_until = EXCLUDED.closed_until""")
                .param("tenant", TenantContext.require()).param("until", Timestamp.from(until)).update();
    }
}
