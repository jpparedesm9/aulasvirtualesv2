package cloud.aulasvirtuales.lms.storage.internal;

import cloud.aulasvirtuales.lms.storage.ObjectStorage;
import java.time.Duration;
import java.util.Optional;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectResponse;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import software.amazon.awssdk.services.s3.presigner.model.GetObjectPresignRequest;
import software.amazon.awssdk.services.s3.presigner.model.PutObjectPresignRequest;

@Component
public class S3ObjectStorage implements ObjectStorage {

    private final S3Client s3;
    private final S3Presigner presigner;
    private final StorageProperties props;

    public S3ObjectStorage(S3Client s3, S3Presigner presigner, StorageProperties props) {
        this.s3 = s3;
        this.presigner = presigner;
        this.props = props;
    }

    @Override
    public String presignPut(String key, String contentType, long sizeBytes, Duration ttl) {
        var put = PutObjectRequest.builder().bucket(props.bucket()).key(key).contentType(contentType).contentLength(sizeBytes);
        if (props.conditionalPut()) put.ifNoneMatch("*");
        return presigner.presignPutObject(PutObjectPresignRequest.builder().signatureDuration(ttl).putObjectRequest(put.build()).build())
                .url().toString();
    }

    @Override
    public String presignGet(String key, Duration ttl) {
        GetObjectRequest get = GetObjectRequest.builder().bucket(props.bucket()).key(key).build();
        return presigner.presignGetObject(GetObjectPresignRequest.builder().signatureDuration(ttl).getObjectRequest(get).build())
                .url().toString();
    }

    @Override
    public Optional<ObjectMeta> head(String key) {
        try {
            HeadObjectResponse h = s3.headObject(HeadObjectRequest.builder().bucket(props.bucket()).key(key).build());
            return Optional.of(new ObjectMeta(h.contentLength(), h.contentType(), h.eTag()));
        } catch (S3Exception e) {
            if (e.statusCode() == 404 || e.statusCode() == 403) return Optional.empty();
            throw e;
        }
    }

    @Override
    public void delete(String key) {
        s3.deleteObject(DeleteObjectRequest.builder().bucket(props.bucket()).key(key).build());
    }

    @Override
    public String publicUrl(String key) {
        String base = props.publicBaseUrl();
        if (base == null || base.isBlank()) {
            base = props.endpoint() == null || props.endpoint().isBlank()
                    ? "https://" + props.bucket() + ".s3." + props.region() + ".amazonaws.com"
                    : props.endpoint() + "/" + props.bucket();
        }
        return base.endsWith("/") ? base + key : base + "/" + key;
    }
}
