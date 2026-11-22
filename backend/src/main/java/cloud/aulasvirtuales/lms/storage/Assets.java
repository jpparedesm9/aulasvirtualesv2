package cloud.aulasvirtuales.lms.storage;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Interface: Assets
 *
 * API of the storage module for files of the current institution: direct upload cycle from the browser to S3/R2 (request,
 * complete), access URLs, quotas per purpose and the three ways of registering an object that does not go through the browser
 * ({@code importFromBucket}, {@code importFromUrl} and {@code store}). Each asset has an {@link AssetPurpose} that decides accepted
 * types, cap and quota.
 *
 * Objects are written outside a transaction; the asset's row is inserted in its own transaction at the end.
 */
public interface Assets {
    UploadTicket requestUpload(UploadRequest request, UUID ownerUserId);
    AssetView complete(UUID assetId);
    Optional<AssetView> find(UUID assetId);
    /**
     * Function: findAll
     *
     * Assets of the current institution by id (those that do not exist are omitted).
     */
    Map<UUID, AssetView> findAll(Collection<UUID> assetIds);
    /**
     * Function: accessUrl
     *
     * Public URL (PUBLIC asset) or 10 min presigned GET (PRIVATE).
     *
     * Throws:
     *
     *    409 if the asset is not READY.
     */
    String accessUrl(UUID assetId);
    /**
     * Function: downloadUrl
     *
     * 10 min presigned GET with Content-Disposition: {@code inline} only if requested and the type is safe; otherwise, {@code attachment}.
     *
     * Throws:
     *
     *    409 if the asset is not READY.
     */
    String downloadUrl(UUID assetId, boolean inline);
    /**
     * Function: downloadUrl
     *
     * Like {@link #downloadUrl(UUID, boolean)} but with the given validity (S3 video: 1 h, so as not to cut a class off at 10 min).
     */
    String downloadUrl(UUID assetId, boolean inline, java.time.Duration ttl);
    Optional<String> publicUrl(UUID assetId);
    /**
     * Class: StreamUrl
     *
     * Playback URL and its expiry: the same {@code expiresAt} the token carries (a single clock).
     */
    record StreamUrl(String url, java.time.Instant expiresAt) { }
    /**
     * Function: streamUrl
     *
     * Playback URL of an S3 video: the edge delivery Worker's (HMAC token) if configured, or the usual {@code inline} presigned
     * GET. Validity {@code app.storage.edge.ttl} (1 h by default) in both cases.
     *
     * Throws:
     *
     *    404 if the asset is not {@code COURSE_VIDEO}; 409 if it is not READY.
     */
    StreamUrl streamUrl(UUID assetId);
    /**
     * Function: edgeDeliveryActive
     *
     * Is edge delivery configured (base and key)? Label of the playback metrics.
     */
    boolean edgeDeliveryActive();
    /**
     * Function: readyBytes
     *
     * Bytes of the READY assets of the given purpose in the current institution (quotas).
     */
    long readyBytes(AssetPurpose purpose);
    /**
     * Function: pendingBytes
     *
     * DECLARED bytes of the PENDING assets of the given purpose, created since {@code since} (the older ones are considered
     * abandoned).
     */
    long pendingBytes(AssetPurpose purpose, java.time.Instant since);
    /**
     * Function: delete
     *
     * Deletes the row in the current transaction and the S3 object after the commit; an S3 failure is only logged.
     */
    void delete(UUID assetId);
    /**
     * Function: deleteStalePending
     *
     * Deletes the PENDING assets created before {@code before} (abandoned uploads), except COURSE_VIDEO: the row right away, the object after
     * the commit.
     */
    int deleteStalePending(Instant before);
    /**
     * Function: readyIdsCompletedBefore
     *
     * Ids of the READY assets of that purpose completed before {@code before} (to look for orphans).
     */
    List<UUID> readyIdsCompletedBefore(AssetPurpose purpose, Instant before);
    /**
     * Function: maxUploadBytes
     *
     * Technical cap of a PUT for the given purpose (a file's effective maximum never exceeds it).
     */
    long maxUploadBytes(AssetPurpose purpose);
    /**
     * Function: importFromBucket
     *
     * Turns an object from ANOTHER bucket of the same account (RealtimeKit's tray) into a {@code READY} asset of the main
     * bucket, with the canonical key {@code t/<tenant>/<pub|prv>/<year>/<assetId>}: server-to-server copy (or by streaming if the
     * storage does not copy between buckets), checks the destination and only then inserts the row; finally it deletes the source (a
     * failure there is only logged). It applies no quotas or size cap: that is up to whoever publishes the asset.
     *
     * Throws:
     *
     *    404 if the source does not exist, without creating anything.
     */
    default AssetView importFromBucket(String sourceBucket, String sourceKey, ImportRequest request) {
        return importFromBucket(sourceBucket, sourceKey, null, null, request);
    }
    /**
     * Function: importFromBucket
     *
     * Like {@link #importFromBucket(String, String, ImportRequest)} but reading the source with the given credentials (the tray's R2 key, which may
     * not have access to the main bucket). Without credentials (null or blank) it uses the backend's. With
     * its own credentials there is no server-to-server copy: it goes through streaming.
     */
    AssetView importFromBucket(String sourceBucket, String sourceKey, String accessKey, String secretKey, ImportRequest request);
    /**
     * Function: importFromUrl
     *
     * Downloads {@code url} by streaming (without loading it into memory) to the main bucket and creates the {@code READY} asset. https only (http
     * only towards the machine itself in development), no redirects, 200 response, 5 GiB and 30 min maximum; no allowlist of
     * servers: the caller only passes URLs that its provider authenticated. A failure leaves neither object nor row.
     */
    AssetView importFromUrl(java.net.URI url, ImportRequest request);
    /**
     * Function: store
     *
     * Stores bytes generated by the server itself (a certificate's PDF) as a {@code READY} asset with the canonical key
     * {@code t/<tenant>/<pub|prv>/<year>/<assetId>}. Same rules as an import (type accepted by the purpose, private except
     * branding/covers) and also the purpose's cap and that the content is of the declared type (a PDF starts with {@code %PDF-}).
     *
     * Like imports, the object is written outside a transaction and the row is inserted in its own transaction at the end: if
     * the caller rolls theirs back, the asset stays (they delete it or the orphan search of its purpose does).
     *
     * Throws:
     *
     *    422 if the type or content are not valid, without creating anything.
     */
    AssetView store(byte[] content, ImportRequest request);
    /**
     * Function: open
     *
     * Bytes of a {@code READY} asset of the current institution (the caller closes the stream).
     *
     * Throws:
     *
     *    404 if it does not exist or is not {@code READY}.
     */
    java.io.InputStream open(UUID assetId);
    /**
     * Function: bucketReachable
     *
     * Does the bucket exist and is it accessible? False on any error (connection tester).
     */
    default boolean bucketReachable(String bucket) { return bucketReachable(bucket, null, null); }
    /**
     * Function: bucketReachable
     *
     * Like {@link #bucketReachable(String)} with the given credentials (blank = the backend's).
     */
    boolean bucketReachable(String bucket, String accessKey, String secretKey);
    /**
     * Function: endpoints
     *
     * Storage origins that the frontend needs for its CSP.
     */
    StorageEndpoints endpoints();
}
