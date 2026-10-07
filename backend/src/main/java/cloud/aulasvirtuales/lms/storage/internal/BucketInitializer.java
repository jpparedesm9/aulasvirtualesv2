package cloud.aulasvirtuales.lms.storage.internal;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.CreateBucketRequest;
import software.amazon.awssdk.services.s3.model.HeadBucketRequest;
import software.amazon.awssdk.services.s3.model.NoSuchBucketException;
import software.amazon.awssdk.services.s3.model.PutBucketPolicyRequest;

@Component
public class BucketInitializer implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(BucketInitializer.class);
    private final S3Client s3;
    private final StorageProperties props;

    public BucketInitializer(S3Client s3, StorageProperties props) {
        this.s3 = s3;
        this.props = props;
    }

    @Override
    public void run(ApplicationArguments args) {
        try {
            s3.headBucket(HeadBucketRequest.builder().bucket(props.bucket()).build());
        } catch (NoSuchBucketException e) {
            log.warn("Bucket {} no existe: creándolo (entorno de desarrollo/pruebas)", props.bucket());
            s3.createBucket(CreateBucketRequest.builder().bucket(props.bucket()).build());
            String policy = """
                {"Version":"2012-10-17","Statement":[{"Effect":"Allow","Principal":{"AWS":["*"]},
                 "Action":["s3:GetObject"],"Resource":["arn:aws:s3:::%s/t/*"]}]}
                """.formatted(props.bucket());
            s3.putBucketPolicy(PutBucketPolicyRequest.builder().bucket(props.bucket()).policy(policy).build());
        } catch (Exception e) {
            log.error("No se pudo comprobar el bucket {}: {}", props.bucket(), e.toString());
        }
    }
}
