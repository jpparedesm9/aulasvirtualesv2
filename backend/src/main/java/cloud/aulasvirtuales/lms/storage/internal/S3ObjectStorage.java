package cloud.aulasvirtuales.lms.storage.internal;

import cloud.aulasvirtuales.lms.storage.ObjectStorage;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Optional;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.core.sync.ResponseTransformer;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectResponse;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;
import software.amazon.awssdk.services.s3.presigner.model.GetObjectPresignRequest;
import software.amazon.awssdk.services.s3.presigner.model.PutObjectPresignRequest;

@Component
public class S3ObjectStorage implements ObjectStorage {

    private final S3Clients clients;
    private final StorageConfigProvider config;

    public S3ObjectStorage(S3Clients clients, StorageConfigProvider config) {
        this.clients = clients;
        this.config = config;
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
    public String publicUrl(String key) {
        StorageProperties props = config.current();
        String base = props.publicBaseUrl();
        if (base == null || base.isBlank()) {
            base = props.endpoint() == null || props.endpoint().isBlank()
                    ? "https://" + props.bucket() + ".s3." + props.region() + ".amazonaws.com"
                    : props.endpoint() + "/" + props.bucket();
        }
        return base.endsWith("/") ? base + key : base + "/" + key;
    }
}
