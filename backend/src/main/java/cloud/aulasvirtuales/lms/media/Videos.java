package cloud.aulasvirtuales.lms.media;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Interface: Videos
 *
 * API of the media module: YouTube and the in-house video service (direct upload to a bucket, video quota and remote deletion). S3 videos are registered by this module but their URL is signed by {@link cloud.aulasvirtuales.lms.storage.Assets}.
 *
 * The methods that call an external provider (create, complete, refresh) run without a transaction: no connection is held
 * while waiting for the remote API.
 */
public interface Videos {

    /**
     * Function: parseYouTube
     *
     * Validates the link (hosts youtube.com, www., m., youtu.be; 11-character id).
     *
     * Parameters:
     *
     *    url - Link pasted by the teacher.
     *
     * Throws:
     *
     *    422 LINK_INVALID if it is not a valid YouTube link.
     */
    YouTubeLink parseYouTube(String url);

    /**
     * Function: youTubeTitle
     *
     * Title via oEmbed (without a transaction, 3 s at most) or {@code "Vídeo de YouTube"} if it cannot be obtained.
     */
    String youTubeTitle(YouTubeLink link);

    /**
     * Function: createYouTube
     *
     * Registers a YouTube video (READY, no quota). Blank title = default title.
     */
    VideoView createYouTube(YouTubeLink link, String title, UUID createdBy);

    /**
     * Function: find
     *
     * View of a video of the current institution; empty if it does not exist.
     */
    Optional<VideoView> find(UUID videoId);

    /**
     * Function: findByAsset
     *
     * The S3 video that uses that asset (at most one: unique index {@code media_video_asset_uq}); empty if none.
     */
    Optional<VideoView> findByAsset(UUID assetId);

    /**
     * Function: findAll
     *
     * Views of several videos by id, in a map.
     */
    Map<UUID, VideoView> findAll(Collection<UUID> videoIds);

    /**
     * Function: delete
     *
     * Deletes the record; if it is a video service one, it enqueues the remote deletion in the same transaction (it does not wait for the
     * provider).
     */
    void delete(UUID videoId);

    /**
     * Function: videoServiceConfigured
     *
     * Is the video service configured (URL, project, key and secrets)? Without it, VIDEO_SERVICE is not a possible destination.
     */
    boolean videoServiceConfigured();

    /**
     * Function: createRemoteUpload
     *
     * Creates the video in the video service with direct upload ({@code POST /v1/videos}, spec VIDEO_SERVICE 2.2). Without a transaction.
     *
     * {@code externalId} = {@code videoId} (it will be {@code media_video.id}) and {@code collection} = institution. It requests analysis if it is
     * enabled and, if the service rejects it (403/501), repeats once without it. {@code contentType} already arrives in lowercase.
     *
     * Throws:
     *
     *    409 MEDIA_NOT_CONFIGURED; 502 MEDIA_PROVIDER_ERROR.
     */
    RemoteUpload createRemoteUpload(UUID videoId, UUID tenantId, UUID itemId, String title, String filename, long sizeBytes, String contentType,
                                    Integer durationSeconds);

    /**
     * Function: registerVideoService
     *
     * Registers (CREATED) a video already created in the service, with the id it was given on creation, reserving {@code declaredBytes} of
     * quota.
     */
    VideoView registerVideoService(UUID videoId, RemoteUpload remote, String title, long declaredBytes, UUID createdBy);

    /**
     * Function: discardRemoteUpload
     *
     * Deletes in the service (with its files) a video that never got registered. Without a transaction; best effort: it never throws.
     */
    void discardRemoteUpload(RemoteUpload remote);

    /**
     * Function: completeVideoServiceUpload
     *
     * Closes the upload in the service (no transaction during the call) and applies the result under a row lock: 202/200 move
     * to PROCESSING/READY; final failures (size, expiry, no reservation, 404) move to FAILED with the service's code. It notifies
     * with {@link VideoStatusChanged} if the state changes.
     *
     * Throws:
     *
     *    404 if it is not a VIDEO_SERVICE video of the institution; 409 VIDEO_UPLOAD_NOT_VISIBLE if the object is not yet in the bucket
     *    (no changes); 502 MEDIA_PROVIDER_ERROR if the service's configuration or capacity check fails (no changes).
     */
    VideoView completeVideoServiceUpload(UUID videoId, Integer durationSeconds);

    /**
     * Function: renewVideoServiceUpload
     *
     * New upload URL for the same object (the reservation does not change).
     *
     * Throws:
     *
     *    404 if it is not a VIDEO_SERVICE video of the institution; 409 VIDEO_UPLOAD_NOT_PENDING if it no longer awaits upload; 410
     *    VIDEO_UPLOAD_EXPIRED (and it ends up FAILED) if the reservation expired.
     */
    UploadGrant renewVideoServiceUpload(UUID videoId);

    /**
     * Function: videoBytesInUse
     *
     * Video bytes of the current institution (S3 + video service): actual for the READY ones + declared for the pending ones (S3: only
     * the last 24 h).
     */
    long videoBytesInUse();

    /**
     * Function: registerS3
     *
     * Registers a video that the browser uploads straight to S3/R2 (CREATED), reserving {@code declaredBytes} of quota for 24 h.
     */
    VideoView registerS3(UUID assetId, String title, long declaredBytes, UUID createdBy);

    /**
     * Function: markS3Ready
     *
     * The object is already in S3 with its size verified: it moves to READY immediately. It notifies with {@link VideoStatusChanged} if the
     * state changes.
     *
     * Parameters:
     *
     *    durationSeconds - Optional; duration read in the browser when preparing the video.
     *
     * Throws:
     *
     *    404 if it is not an S3 video of the institution.
     */
    VideoView markS3Ready(UUID videoId, long sizeBytes, Integer durationSeconds);

    /**
     * Function: staleS3Uploads
     *
     * S3 videos still CREATED that were created before {@code before} (uploads never completed).
     */
    List<UUID> staleS3Uploads(Instant before);

    /**
     * Function: staleUploads
     *
     * Abandoned uploads of the video service created before {@code before}: CREATED or FAILED due to an expired reservation. Empty if
     * the service is not configured.
     */
    List<UUID> staleUploads(Instant before);

    /**
     * Function: confirmAbandoned
     *
     * Before cleaning up abandoned uploads: rereads each candidate in the video service ({@link #refreshFromProvider}, without a
     * transaction) and returns those that the service reports as failed or deleted by the upload (or does not know). If the API does not
     * respond, the candidate is skipped.
     */
    Set<UUID> confirmAbandoned(Collection<UUID> candidates);

    /**
     * Function: lockAbandoned
     *
     * With the course already locked: locks the row if it is still abandoned (FAILED because its upload never finished).
     *
     * Returns:
     *
     *    {@code false} if it is kept.
     */
    boolean lockAbandoned(UUID videoId);

    /**
     * Function: deleteAbandoned
     *
     * Conditional DELETE of an abandoned video (after removing its items) and remote deletion enqueued.
     *
     * Returns:
     *
     *    {@code false} if it was no longer abandoned.
     */
    boolean deleteAbandoned(UUID videoId);

    /**
     * Function: retiredVideos
     *
     * Videos of the current institution that a restored backup brought from a provider this version no longer supports. They are kept
     * as unplayable placeholders only until {@code material} removes them with their items, in the same restore transaction.
     */
    List<UUID> retiredVideos();

    /**
     * Function: refreshFromProvider
     *
     * Rereads the state in the video service's API (without a transaction during the call), and publishes {@link VideoStatusChanged} if
     * it changed. Only the API's state counts; 404 moves to FAILED ({@code remote-not-found}). A READY video is never downgraded.
     *
     * Returns:
     *
     *    Empty if the service is not configured, the video is not one of its videos or the API did not respond.
     */
    Optional<VideoView> refreshFromProvider(UUID videoId);

    /**
     * Function: requestAnalysis
     *
     * Requests (or repeats, with {@code reanalyze}) the video's analysis in the video service. It stores the arev and the state returned; the
     * polling and the webhook continue from there.
     *
     * Throws:
     *
     *    VIDEO_NOT_READY if the video is not VIDEO_SERVICE or is not READY.
     */
    AnalysisRequested requestAnalysis(UUID videoId, boolean reanalyze);

    /**
     * Function: playbackUrl
     *
     * Playback URL according to the provider: YouTube without cookies, or the video service (PROCESSING or READY, local token, no HTTP
     * call; 409 VIDEO_NOT_READY / MEDIA_NOT_CONFIGURED). An S3 video gives 404: its URL is signed by {@code material} with
     * {@code Assets}.
     */
    PlaybackUrl playbackUrl(UUID videoId);

    /**
     * Function: posterUrls
     *
     * Signed URL of the {@code poster.jpg} of each video of the service that is READY (the rest are omitted: other providers, other states, unknown
     * ids). Local signature, no network call and a single read of the configuration; an unconfigured service returns
     * empty. The URL is stable within an hour (it expires the following hour plus {@code poster-validity}).
     *
     * The token authorizes all the video's resources: whoever calls decides who it is handed to and must not log it.
     */
    Map<UUID, String> posterUrls(Collection<UUID> videoIds);
}
