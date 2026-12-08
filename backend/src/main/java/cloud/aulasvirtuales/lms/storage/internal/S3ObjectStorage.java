package cloud.aulasvirtuales.lms.storage.internal;

import cloud.aulasvirtuales.lms.storage.ObjectStorage;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.core.sync.ResponseTransformer;
import software.amazon.awssdk.services.s3.model.AbortMultipartUploadRequest;
import software.amazon.awssdk.services.s3.model.CompleteMultipartUploadRequest;
import software.amazon.awssdk.services.s3.model.CompletedMultipartUpload;
import software.amazon.awssdk.services.s3.model.CompletedPart;
import software.amazon.awssdk.services.s3.model.CopyObjectRequest;
import software.amazon.awssdk.services.s3.model.CreateMultipartUploadRequest;
import software.amazon.awssdk.services.s3.model.Delete;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.DeleteObjectsRequest;
import software.amazon.awssdk.services.s3.model.DeleteObjectsResponse;
import software.amazon.awssdk.services.s3.model.HeadBucketRequest;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Request;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Response;
import software.amazon.awssdk.services.s3.model.MetadataDirective;
import software.amazon.awssdk.services.s3.model.ObjectIdentifier;
import software.amazon.awssdk.services.s3.model.S3Error;
import software.amazon.awssdk.services.s3.model.UploadPartRequest;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectResponse;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;
import software.amazon.awssdk.services.s3.presigner.model.GetObjectPresignRequest;
import software.amazon.awssdk.services.s3.presigner.model.PutObjectPresignRequest;

@Component
public class S3ObjectStorage implements ObjectStorage {

    /** Up to this size a single PUT; above it (or with an unknown length) multipart with parts of {@link #PART_BYTES}. */
    static final long SINGLE_PUT_MAX_BYTES = 64L * 1024 * 1024;
    static final int PART_BYTES = 16 * 1024 * 1024;

    private final S3Clients clients;
    private final StorageConfigProvider config;
    private final String publicFilesBaseUrl;

    /**
     * Function: S3ObjectStorage
     *
     * Parameters:
     *    clients - the S3 clients, built from the effective configuration.
     *    config - the effective storage configuration (portal over environment).
     *    publicFilesBaseUrl - the backend's public files route ({@code app.storage.public-files-base-url}), used by {@link #publicUrl}
     *                         when the portal has no public URL.
     */
    public S3ObjectStorage(S3Clients clients, StorageConfigProvider config,
                           @Value("${app.storage.public-files-base-url}") String publicFilesBaseUrl) {
        this.clients = clients;
        this.config = config;
        this.publicFilesBaseUrl = publicFilesBaseUrl;
    }

    @Override
    public String presignPut(String key, String contentType, long sizeBytes, Duration ttl) {
        S3Clients.Holder h = clients.requireConfigured();
        var put = PutObjectRequest.builder().bucket(h.props().bucket()).key(key).contentType(contentType).contentLength(sizeBytes);
        if (h.props().conditionalPut()) put.ifNoneMatch("*");
        return h.presigner().presignPutObject(PutObjectPresignRequest.builder().signatureDuration(ttl).putObjectRequest(put.build()).build())
                .url().toString();
    }

    @Override
    public java.util.Map<String, String> putHeaders(String contentType) {
        return config.current().conditionalPut() ? java.util.Map.of("Content-Type", contentType, "If-None-Match", "*")
                : java.util.Map.of("Content-Type", contentType);
    }

    @Override
    public String presignGet(String key, Duration ttl) {
        S3Clients.Holder h = clients.requireConfigured();
        GetObjectRequest get = GetObjectRequest.builder().bucket(h.props().bucket()).key(key).build();
        return h.presigner().presignGetObject(GetObjectPresignRequest.builder().signatureDuration(ttl).getObjectRequest(get).build())
                .url().toString();
    }

    @Override
    public String presignGet(String key, Duration ttl, String contentDisposition) {
        S3Clients.Holder h = clients.requireConfigured();
        GetObjectRequest get = GetObjectRequest.builder().bucket(h.props().bucket()).key(key)
                .responseContentDisposition(contentDisposition).build();
        return h.presigner().presignGetObject(GetObjectPresignRequest.builder().signatureDuration(ttl).getObjectRequest(get).build())
                .url().toString();
    }

    @Override
    public Optional<ObjectMeta> head(String key) {
        S3Clients.Holder h = clients.requireConfigured();
        try {
            HeadObjectResponse r = h.s3().headObject(HeadObjectRequest.builder().bucket(h.props().bucket()).key(key).build());
            return Optional.of(new ObjectMeta(r.contentLength(), r.contentType(), r.eTag()));
        } catch (S3Exception e) {
            if (e.statusCode() == 404 || e.statusCode() == 403) return Optional.empty();
            throw e;
        }
    }

    @Override
    public void delete(String key) {
        S3Clients.Holder h = clients.requireConfigured();
        h.s3().deleteObject(DeleteObjectRequest.builder().bucket(h.props().bucket()).key(key).build());
    }

    @Override
    public List<String> listKeys(String prefix) {
        // an empty prefix would list the whole bucket (and whoever deletes what is listed would delete it): only a folder «…/»
        if (prefix == null || prefix.isBlank() || prefix.equals("/") || !prefix.endsWith("/")) {
            throw new IllegalArgumentException("listKeys needs a non-empty folder prefix ending in /");
        }
        S3Clients.Holder h = clients.requireConfigured();
        List<String> keys = new ArrayList<>();
        String token = null;
        do {
            ListObjectsV2Response page = h.s3().listObjectsV2(ListObjectsV2Request.builder().bucket(h.props().bucket()).prefix(prefix)
                    .continuationToken(token).build());
            page.contents().forEach(o -> keys.add(o.key()));
            token = Boolean.TRUE.equals(page.isTruncated()) ? page.nextContinuationToken() : null;
        } while (token != null);
        return keys;
    }

    @Override
    public void deleteAll(Collection<String> keys) {
        if (keys.isEmpty()) return;
        S3Clients.Holder h = clients.requireConfigured();
        List<String> all = List.copyOf(keys);
        for (int from = 0; from < all.size(); from += DELETE_BATCH) {
            List<ObjectIdentifier> batch = all.subList(from, Math.min(from + DELETE_BATCH, all.size())).stream()
                    .map(k -> ObjectIdentifier.builder().key(k).build()).toList();
            DeleteObjectsResponse r = h.s3().deleteObjects(DeleteObjectsRequest.builder().bucket(h.props().bucket())
                    .delete(Delete.builder().objects(batch).quiet(true).build()).build());
            if (r.hasErrors() && !r.errors().isEmpty()) {
                S3Error first = r.errors().get(0);
                throw new IllegalStateException("DeleteObjects failed for " + r.errors().size() + " key(s); first: " + first.key() + " (" + first.code()
                        + ": " + first.message() + ")");
            }
        }
    }

    @Override
    public void upload(String key, String contentType, Path file) {
        S3Clients.Holder h = clients.requireConfigured();
        h.s3().putObject(PutObjectRequest.builder().bucket(h.props().bucket()).key(key).contentType(contentType).build(),
                RequestBody.fromFile(file));
    }

    @Override
    public void download(String key, Path target) {
        S3Clients.Holder h = clients.requireConfigured();
        h.s3().getObject(GetObjectRequest.builder().bucket(h.props().bucket()).key(key).build(), ResponseTransformer.toFile(target));
    }

    @Override
    public InputStream read(String key) {
        S3Clients.Holder h = clients.requireConfigured();
        try {
            return getObject(h.props().bucket(), key);
        } catch (S3Exception e) {
            // only "does not exist" is absence; a 403 or any other error (credentials, store down) must show as such
            if (e.statusCode() == 404 || isCode(e, "NoSuchKey") || isCode(e, "NotFound")) throw new MissingObjectException(key, e);
            throw e;
        }
    }

    @Override
    public Optional<ObjectMeta> headObject(String bucket, String key) {
        S3Clients.Holder h = clients.requireConfigured();
        try {
            HeadObjectResponse r = h.s3().headObject(HeadObjectRequest.builder().bucket(bucket).key(key).build());
            return Optional.of(new ObjectMeta(r.contentLength(), r.contentType(), r.eTag()));
        } catch (S3Exception e) {
            // Only "does not exist" is absence; a 403 or any other error (credentials, wrong bucket) must show, not pass for "missing source".
            if (e.statusCode() == 404 || isCode(e, "NoSuchKey") || isCode(e, "NotFound")) return Optional.empty();
            throw e;
        }
    }

    private static boolean isCode(S3Exception e, String code) {
        return e.awsErrorDetails() != null && code.equals(e.awsErrorDetails().errorCode());
    }

    @Override
    public void copyObject(String srcBucket, String srcKey, String dstKey, String contentType) {
        S3Clients.Holder h = clients.requireConfigured();
        try {
            h.s3().copyObject(CopyObjectRequest.builder().sourceBucket(srcBucket).sourceKey(srcKey)
                    .destinationBucket(h.props().bucket()).destinationKey(dstKey)
                    .metadataDirective(MetadataDirective.REPLACE).contentType(contentType).build());
        } catch (S3Exception e) {
            if (copyUnsupported(e)) throw new CopyUnsupportedException(e);
            throw e;
        }
    }

    /** S3-compatible stores that do not copy between buckets answer NotImplemented/InvalidRequest (501); any other error, a different 400 included, propagates. */
    static boolean copyUnsupported(S3Exception e) {
        return e.statusCode() == 501 || isCode(e, "NotImplemented") || isCode(e, "InvalidRequest");
    }

    @Override
    public InputStream getObject(String bucket, String key) {
        S3Clients.Holder h = clients.requireConfigured();
        return h.s3().getObject(GetObjectRequest.builder().bucket(bucket).key(key).build());
    }

    @Override
    public void putStream(String key, String contentType, InputStream in, long sizeBytes) {
        S3Clients.Holder h = clients.requireConfigured();
        var s3 = h.s3();
        String bucket = h.props().bucket();
        try {
            if (sizeBytes >= 0 && sizeBytes <= SINGLE_PUT_MAX_BYTES) {
                s3.putObject(PutObjectRequest.builder().bucket(bucket).key(key).contentType(contentType).contentLength(sizeBytes).build(),
                        RequestBody.fromInputStream(in, sizeBytes));
                return;
            }
            byte[] first = in.readNBytes(PART_BYTES);
            if (first.length < PART_BYTES) {   // unknown length, but it fits in one part
                s3.putObject(PutObjectRequest.builder().bucket(bucket).key(key).contentType(contentType).build(), RequestBody.fromBytes(first));
                return;
            }
            multipart(s3, bucket, key, contentType, in, first);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static void multipart(software.amazon.awssdk.services.s3.S3Client s3, String bucket, String key, String contentType,
                                  InputStream in, byte[] first) throws IOException {
        String uploadId = s3.createMultipartUpload(CreateMultipartUploadRequest.builder().bucket(bucket).key(key).contentType(contentType).build())
                .uploadId();
        try {
            java.util.List<CompletedPart> parts = new java.util.ArrayList<>();
            byte[] buf = first;
            for (int n = 1; buf.length > 0; n++) {
                String etag = s3.uploadPart(UploadPartRequest.builder().bucket(bucket).key(key).uploadId(uploadId).partNumber(n)
                        .contentLength((long) buf.length).build(), RequestBody.fromBytes(buf)).eTag();
                parts.add(CompletedPart.builder().partNumber(n).eTag(etag).build());
                buf = buf.length < PART_BYTES ? new byte[0] : in.readNBytes(PART_BYTES);
            }
            s3.completeMultipartUpload(CompleteMultipartUploadRequest.builder().bucket(bucket).key(key).uploadId(uploadId)
                    .multipartUpload(CompletedMultipartUpload.builder().parts(parts).build()).build());
        } catch (IOException | RuntimeException e) {
            try {
                s3.abortMultipartUpload(AbortMultipartUploadRequest.builder().bucket(bucket).key(key).uploadId(uploadId).build());
            } catch (RuntimeException abortFailure) {
                e.addSuppressed(abortFailure);
            }
            throw e;
        }
    }

    @Override
    public void deleteObject(String bucket, String key) {
        S3Clients.Holder h = clients.requireConfigured();
        h.s3().deleteObject(DeleteObjectRequest.builder().bucket(bucket).key(key).build());
    }

    @Override
    public boolean headBucket(String bucket) {
        S3Clients.Holder h = clients.requireConfigured();
        h.s3().headBucket(HeadBucketRequest.builder().bucket(bucket).build());
        return true;
    }

    @Override
    public String publicUrl(String key) {
        StorageProperties props = config.current();
        String base = props.publicBaseUrl();
        // Without a public URL (no public Worker) the backend serves the file; the bucket's own address never works, it is private.
        if (base == null || base.isBlank()) base = publicFilesBaseUrl;
        return base.endsWith("/") ? base + key : base + "/" + key;
    }

    @Override
    public Source openSource(String bucket, String accessKey, String secretKey) {
        if (accessKey == null || accessKey.isBlank() || secretKey == null || secretKey.isBlank()) return ObjectStorage.super.openSource(bucket, accessKey, secretKey);
        StorageProperties p = clients.requireConfigured().props();
        S3Clients.Holder own = S3Clients.build(new StorageProperties(p.endpoint(), p.region(), p.bucket(), accessKey, secretKey, p.pathStyle(),
                p.publicBaseUrl(), p.maxUploadBytes(), p.conditionalPut()));
        var s3 = own.s3();
        return new Source() {
            @Override public boolean reachable() {
                try {
                    s3.headBucket(HeadBucketRequest.builder().bucket(bucket).build());
                    return true;
                } catch (RuntimeException e) {
                    // a key limited to objects may not be allowed HeadBucket but may list/read: try a listing of 1
                    try {
                        s3.listObjectsV2(software.amazon.awssdk.services.s3.model.ListObjectsV2Request.builder().bucket(bucket).maxKeys(1).build());
                        return true;
                    } catch (RuntimeException e2) {
                        return false;
                    }
                }
            }
            @Override public Optional<ObjectMeta> head(String key) {
                try {
                    HeadObjectResponse r = s3.headObject(HeadObjectRequest.builder().bucket(bucket).key(key).build());
                    return Optional.of(new ObjectMeta(r.contentLength(), r.contentType(), r.eTag()));
                } catch (S3Exception e) {
                    if (e.statusCode() == 404 || isCode(e, "NoSuchKey") || isCode(e, "NotFound")) return Optional.empty();
                    throw e;
                }
            }
            @Override public InputStream get(String key) { return s3.getObject(GetObjectRequest.builder().bucket(bucket).key(key).build()); }
            @Override public void delete(String key) { s3.deleteObject(DeleteObjectRequest.builder().bucket(bucket).key(key).build()); }
            @Override public boolean canServerSideCopy() { return false; }
            @Override public String bucket() { return bucket; }
            @Override public void close() { own.close(); }
        };
    }
}
