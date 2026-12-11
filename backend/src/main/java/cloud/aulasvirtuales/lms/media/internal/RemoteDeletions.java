package cloud.aulasvirtuales.lms.media.internal;

import java.time.Duration;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Class: RemoteDeletions
 *
 * Global queue of remote deletions (table media_remote_deletion, without RLS: only provider, project and id). MediaJobs processes it.
 * The {@code library_id} column holds the project_id of the video service (prj_…).
 */
@Component
public class RemoteDeletions {

    private final JdbcTemplate jdbc;

    public RemoteDeletions(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** Idempotent; it joins the current transaction (if that rolls back, nothing stays enqueued). */
    public void enqueue(String provider, String libraryId, String externalId) {
        if (provider == null || provider.isBlank() || libraryId == null || libraryId.isBlank() || externalId == null || externalId.isBlank()) return;
        jdbc.update("INSERT INTO media_remote_deletion(id, provider, library_id, external_id) VALUES (?, ?, ?, ?) ON CONFLICT (library_id, external_id) DO NOTHING",
                UUID.randomUUID(), provider, libraryId, externalId);
    }

    /**
     * {@code last_error} mark of a deletion the video service already answered with 200 and that waits for its courtesy retry (spec
     * VIDEO_SERVICE §3.6: a late PUT with an already issued URL could leave an orphan). It is kept as a prefix if that retry fails.
     */
    static final String COURTESY = "cortesía";

    /** {@code courtesy}: the service already deleted it once; the next 200/404 counts it as done. */
    public record Due(UUID id, String provider, String libraryId, String externalId, int attempts, boolean courtesy) { }

    /**
     * Claims up to {@code limit} due deletions of {@code providers} (FOR UPDATE SKIP LOCKED: several replicas share them out) and
     * schedules the next attempt right away: min(6 h, 1 min · 2^attempts). Only the providers the caller can process (the configured
     * ones) are claimed: the rest spend neither attempts nor waits. If the process dies halfway, the deletion falls due again by itself.
     * The exponent is capped at 10 (2^9 min is already over 6 h): least() evaluates both sides and with ~37 attempts
     * {@code interval * double} overflows ("interval out of range"), which would fail the UPDATE of the whole batch and block the queue of
     * every institution.
     */
    @Transactional
    public List<Due> claim(int limit, Collection<String> providers) {
        if (providers.isEmpty()) return List.of();
        return jdbc.query("""
                UPDATE media_remote_deletion d
                   SET attempts = d.attempts + 1,
                       next_attempt_at = now() + least(interval '6 hours', interval '1 minute' * power(2, least(d.attempts, 10)))
                 WHERE d.id IN (SELECT id FROM media_remote_deletion WHERE next_attempt_at <= now() AND provider = ANY (?)
                                ORDER BY next_attempt_at LIMIT ? FOR UPDATE SKIP LOCKED)
                RETURNING d.id, d.provider, d.library_id, d.external_id, d.attempts, coalesce(d.last_error LIKE ? || '%', false)""",
                (rs, i) -> new Due(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4), rs.getInt(5), rs.getBoolean(6)),
                providers.toArray(String[]::new), limit, COURTESY);
    }

    public void done(UUID id) { jdbc.update("DELETE FROM media_remote_deletion WHERE id = ?", id); }

    /** The service answered 200: a single courtesy retry within {@code delay} (replaces the wait that {@link #claim} scheduled). */
    public void courtesyRetry(UUID id, Duration delay) {
        jdbc.update("UPDATE media_remote_deletion SET next_attempt_at = now() + make_interval(secs => ?), last_error = ? WHERE id = ?",
                (double) delay.toSeconds(), COURTESY, id);
    }

    /**
     * Only records the error (clipped to 200 characters): {@link #claim} already scheduled the next attempt. A deletion that was waiting
     * for its courtesy retry keeps the mark before the error.
     */
    public void failed(UUID id, String error) {
        String e = error == null ? "" : error;
        jdbc.update("""
                UPDATE media_remote_deletion
                   SET last_error = CASE WHEN last_error LIKE ? || '%' THEN ? ELSE ? END
                 WHERE id = ?""", COURTESY, clip(COURTESY + ": " + e), clip(e), id);
    }

    /** Clips to 200 characters without splitting a surrogate pair. */
    private static String clip(String e) {
        if (e.length() <= 200) return e;
        return e.substring(0, Character.isHighSurrogate(e.charAt(199)) ? 199 : 200);
    }
}
