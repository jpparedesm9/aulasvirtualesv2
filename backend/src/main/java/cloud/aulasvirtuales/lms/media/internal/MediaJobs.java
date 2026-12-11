package cloud.aulasvirtuales.lms.media.internal;

import cloud.aulasvirtuales.lms.media.MediaProvider;
import cloud.aulasvirtuales.lms.media.internal.videoservice.VideoServiceClients;
import cloud.aulasvirtuales.lms.media.internal.videoservice.VideoServiceConfig;
import cloud.aulasvirtuales.lms.media.internal.videoservice.VideoServiceConfigProvider;
import com.kiwikoders.video.VideoServiceException;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Class: MediaJobs
 *
 * Body of the periodic video tasks (in-house video service). Polling is per institution (advisory lock + atomic claim renewing
 * updated_at); calls to the service always go outside a transaction. The deletion queue is global and shared out with SKIP LOCKED;
 * nothing is claimed while the service is not configured.
 */
@Component
public class MediaJobs {
    private static final Logger log = LoggerFactory.getLogger(MediaJobs.class);
    private static final int POLL_BATCH = 50;
    /** VIDEO_SERVICE videos already READY whose analysis is still running: a separate, shorter batch (spec VIDEO_SERVICE §3.4). */
    private static final int ANALYSIS_POLL_BATCH = 20;
    private static final int DELETE_BATCH = 20;
    /** Spec VIDEO_SERVICE §3.6: after the first 200 the deletion is repeated once, an hour later. */
    static final Duration COURTESY_RETRY = Duration.ofHours(1);

    private final MediaService media;
    private final RemoteDeletions deletions;
    private final VideoServiceClients videoService;
    private final VideoServiceConfigProvider videoServiceConfig;
    private final MediaProperties props;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;

    MediaJobs(MediaService media, RemoteDeletions deletions, VideoServiceClients videoService,
              VideoServiceConfigProvider videoServiceConfig, MediaProperties props, JdbcTemplate jdbc, PlatformTransactionManager txManager) {
        this.media = media;
        this.deletions = deletions;
        this.videoService = videoService;
        this.videoServiceConfig = videoServiceConfig;
        this.props = props;
        this.jdbc = jdbc;
        this.tx = new TransactionTemplate(txManager);
    }

    /** The scheduler checks it once per pass before walking the institutions. */
    public boolean videoServiceConfigured() { return videoServiceConfig.current().isConfigured(); }

    /**
     * Rereads the current institution's pending videos (CREATED/UPLOADING/PROCESSING) that have had no news for poll-min-age, in case the
     * webhook did not arrive, and also the READY ones whose analysis is running (queued/running), in a second claim capped at
     * {@value #ANALYSIS_POLL_BATCH}. A short transaction claims the batch (updated_at = now(): neither another replica nor the next pass
     * asks for it again before poll-min-age) and the read in the service comes afterwards, without holding a connection. Explicit
     * tenant_id: the RLS predicate of media_video has an OR (definer_lookup) and without it the per-institution index would not be used.
     */
    public int pollPending() {
        if (!videoServiceConfigured()) return 0;
        UUID tenant = TenantContext.require();
        Timestamp before = Timestamp.from(Instant.now().minus(props.pollMinAge()));
        List<UUID> claimed = tx.execute(s -> {
            Boolean locked = jdbc.queryForObject("SELECT pg_try_advisory_xact_lock(hashtextextended(?, 0))", Boolean.class, "media-poll:" + tenant);
            if (!Boolean.TRUE.equals(locked)) return List.<UUID>of();
            List<UUID> ids = new ArrayList<>(jdbc.queryForList("""
                    UPDATE media_video SET updated_at = now()
                     WHERE tenant_id = ? AND id IN (
                           SELECT id FROM media_video
                            WHERE tenant_id = ? AND provider = 'VIDEO_SERVICE' AND status IN ('CREATED','UPLOADING','PROCESSING') AND updated_at < ?
                            ORDER BY updated_at LIMIT ? FOR UPDATE SKIP LOCKED)
                    RETURNING id""", UUID.class, tenant, tenant, before, POLL_BATCH));
            ids.addAll(jdbc.queryForList("""
                    UPDATE media_video SET updated_at = now()
                     WHERE tenant_id = ? AND id IN (
                           SELECT id FROM media_video
                            WHERE tenant_id = ? AND provider = 'VIDEO_SERVICE' AND status = 'READY'
                              AND analysis_status IN ('queued','running') AND updated_at < ?
                            ORDER BY updated_at LIMIT ? FOR UPDATE SKIP LOCKED)
                    RETURNING id""", UUID.class, tenant, tenant, before, ANALYSIS_POLL_BATCH));
            return ids;
        });
        for (UUID id : claimed) media.refreshFromProvider(id);
        return claimed.size();
    }

    /**
     * Deletes in the video service what was enqueued (removed items, discarded uploads); while the service is not configured everything
     * stays in the queue without spending attempts. A failure only reschedules the attempt; a 404 counts as done. The first 200 does not
     * count as done either: it schedules a single courtesy retry at +1 h (spec §3.6), and the next 200/404 does.
     */
    public int processDeletions() {
        if (!videoServiceConfigured()) return 0;
        VideoServiceConfig vs = videoServiceConfig.current();
        int done = 0;
        for (RemoteDeletions.Due d : deletions.claim(DELETE_BATCH, List.of(MediaProvider.VIDEO_SERVICE.name()))) {
            if (deleteFromVideoService(vs, d)) done++;
        }
        return done;
    }

    private boolean deleteFromVideoService(VideoServiceConfig c, RemoteDeletions.Due d) {
        if (!d.libraryId().equals(c.projectId())) {
            deletions.failed(d.id(), "pertenece a otro proyecto (" + d.libraryId() + ")");
            return false;
        }
        try {
            boolean deletedNow = deleteRemote(c, d.externalId());
            if (deletedNow && !d.courtesy()) {
                deletions.courtesyRetry(d.id(), COURTESY_RETRY);
                return false;
            }
            deletions.done(d.id());
            return true;
        } catch (VideoServiceException e) {
            deletions.failed(d.id(), e.status() + " " + e.code());      // never the SDK message (it may carry the host)
            if (d.attempts() >= 10) log.warn("El vídeo {} sigue sin poder borrarse en el servicio de vídeo tras {} intentos", d.externalId(), d.attempts());
            return false;
        }
    }

    /**
     * Deleting something that no longer exists counts as done (the queue retries without fear): true if the service deleted it now, false
     * if it no longer knew it ({@code 404}: empty in the SDK).
     */
    private boolean deleteRemote(VideoServiceConfig c, String externalId) {
        return videoService.call(c, client -> client.deleteVideoIfPresent(externalId, true)).isPresent();
    }
}
