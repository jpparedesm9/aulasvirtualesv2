package cloud.aulasvirtuales.lms.storage;

import java.io.InputStream;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Interface: ObjectStorage
 *
 * S3-compatible object store (S3 or R2) with the current configuration. It operates on the platform's main bucket except for
 * the methods that receive an explicit {@code bucket} (RealtimeKit's tray and other origins of the same account).
 *
 * Whoever needs to upload user files does not use this interface but {@link Assets}, which also manages rows, quotas and purpose.
 */
public interface ObjectStorage {
    record ObjectMeta(long sizeBytes, String contentType, String etag) { }

    /**
     * Constant: DELETE_BATCH
     *
     * Maximum keys per {@code DeleteObjects} call (S3 and R2 limit).
     */
    int DELETE_BATCH = 1000;

    /**
     * Function: presignPut
     *
     * Presigned PUT with signed Content-Type and Content-Length (and, if enabled, conditional write If-None-Match: *).
     */
    String presignPut(String key, String contentType, long sizeBytes, Duration ttl);

    /**
     * Function: putHeaders
     *
     * Headers the client must send with the presigned PUT (Content-Type and, if active, the conditional write).
     */
    Map<String, String> putHeaders(String contentType);

    String presignGet(String key, Duration ttl);

    /**
     * Function: presignGet
     *
     * Presigned GET that forces {@code Content-Disposition} in the response (e.g. {@code attachment; filename="x.svg"}).
     */
    String presignGet(String key, Duration ttl, String contentDisposition);

    Optional<ObjectMeta> head(String key);

    void delete(String key);

    /**
     * Function: listKeys
     *
     * All the keys of the main bucket that start with {@code prefix}, in the store's order (it follows the pages of
     * {@code ListObjectsV2}).
     *
     * Parameters:
     *
     *    prefix - Folder: non-empty and ending in {@code /}.
     *
     * Throws:
     *
     *    IllegalArgumentException if the prefix does not have that form.
     */
    List<String> listKeys(String prefix);

    /**
     * Function: deleteAll
     *
     * Deletes the main bucket's keys in batches of {@link #DELETE_BATCH} ({@code DeleteObjects}); a key that does not exist is not an
     * error. Any failure, also that of a single key inside a batch that answered 200, is propagated; the previous batches
     * stay deleted.
     */
    void deleteAll(Collection<String> keys);

    /**
     * Function: upload
     *
     * Uploads the local file (working temporary, never final storage) to the object {@code key}.
     */
    void upload(String key, String contentType, Path file);

    /**
     * Function: download
     *
     * Downloads the object to {@code target}; the file must not exist.
     */
    void download(String key, Path target);

    /**
     * Function: read
     *
     * Read stream of an object in the main bucket (the caller closes it).
     *
     * Throws:
     *
     *    MissingObjectException if the object does not exist; any other store failure is propagated as is.
     */
    InputStream read(String key);

    String publicUrl(String key);

    /**
     * Class: CopyUnsupportedException
     *
     * The storage cannot copy between these buckets on the server (e.g. {@code NotImplemented}): the bytes have to be passed through.
     */
    class CopyUnsupportedException extends RuntimeException {
        public CopyUnsupportedException(Throwable cause) { super("copy between buckets not supported", cause); }
    }

    /**
     * Class: MissingObjectException
     *
     * The object is not in the bucket (e.g. a backup restored without files); different from a store that is down or lacks permission.
     */
    class MissingObjectException extends RuntimeException {
        public MissingObjectException(String key, Throwable cause) { super("object not found: " + key, cause); }
    }

    /**
     * Function: headObject
     *
     * HEAD of an object in ANY bucket of the account (e.g. RealtimeKit's tray); empty if it does not exist.
     */
    Optional<ObjectMeta> headObject(String bucket, String key);

    /**
     * Function: copyObject
     *
     * Server-to-server copy of {@code srcBucket/srcKey} to the main bucket with the key {@code dstKey} and the given type.
     *
     * Throws:
     *
     *    CopyUnsupportedException if the storage does not support copying between buckets.
     */
    void copyObject(String srcBucket, String srcKey, String dstKey, String contentType);

    /**
     * Function: getObject
     *
     * Read stream of an object in any bucket (the caller closes it).
     */
    InputStream getObject(String bucket, String key);

    /**
     * Function: putStream
     *
     * Writes the stream to the main bucket without loading it into memory. If the stream fails midway no partial object is left.
     *
     * Parameters:
     *
     *    sizeBytes - Length of the stream; negative means unknown (multipart upload).
     */
    void putStream(String key, String contentType, InputStream in, long sizeBytes);

    void deleteObject(String bucket, String key);

    /**
     * Function: headBucket
     *
     * Does the bucket exist and is it accessible? Throws on any failure; the caller decides.
     */
    boolean headBucket(String bucket);

    /**
     * Interface: Source
     *
     * Access to a source bucket (RealtimeKit's tray). With {@code accessKey}/{@code secretKey} it uses THOSE credentials (the
     * tray usually has an R2 key limited to just that bucket, different from the main bucket's); without them, the backend's.
     */
    interface Source extends AutoCloseable {
        /**
         * Function: reachable
         *
         * Does the bucket exist and do these credentials reach it? It never throws.
         */
        boolean reachable();
        Optional<ObjectMeta> head(String key);
        InputStream get(String key);
        void delete(String key);
        /**
         * Function: canServerSideCopy
         *
         * Server-to-server copy is only possible if the source is read with the same credentials as the destination.
         */
        boolean canServerSideCopy();
        String bucket();
        @Override void close();
    }

    default Source openSource(String bucket, String accessKey, String secretKey) {
        ObjectStorage self = this;
        return new Source() {
            @Override public boolean reachable() {
                try { return self.headBucket(bucket); } catch (RuntimeException e) { return false; }
            }
            @Override public Optional<ObjectMeta> head(String key) { return self.headObject(bucket, key); }
            @Override public InputStream get(String key) { return self.getObject(bucket, key); }
            @Override public void delete(String key) { self.deleteObject(bucket, key); }
            @Override public boolean canServerSideCopy() { return true; }
            @Override public String bucket() { return bucket; }
            @Override public void close() { }
        };
    }
}
