package cloud.aulasvirtuales.lms.storage.internal;

import java.net.URI;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.checksums.RequestChecksumCalculation;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3Configuration;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

@Configuration
public class S3Config {

    private static AwsCredentialsProvider credentials(StorageProperties p) {
        if (p.accessKey() == null || p.accessKey().isBlank()) return DefaultCredentialsProvider.create();   // IAM / Workload Identity
        return StaticCredentialsProvider.create(AwsBasicCredentials.create(p.accessKey(), p.secretKey()));
    }

    private static S3Configuration s3Configuration(StorageProperties p) {
        return S3Configuration.builder().pathStyleAccessEnabled(p.pathStyle()).build();
    }

    private static URI endpoint(StorageProperties p) {
        return p.endpoint() == null || p.endpoint().isBlank() ? null : URI.create(p.endpoint());
    }

    @Bean
    S3Client s3Client(StorageProperties p) {
        var b = S3Client.builder().region(Region.of(p.region())).credentialsProvider(credentials(p))
                .serviceConfiguration(s3Configuration(p))
                .requestChecksumCalculation(RequestChecksumCalculation.WHEN_REQUIRED);   // interoperabilidad MinIO/R2/GCS
        if (endpoint(p) != null) b.endpointOverride(endpoint(p));
        return b.build();
    }

    @Bean
    S3Presigner s3Presigner(StorageProperties p) {
        var b = S3Presigner.builder().region(Region.of(p.region())).credentialsProvider(credentials(p))
                .serviceConfiguration(s3Configuration(p));
        if (endpoint(p) != null) b.endpointOverride(endpoint(p));
        return b.build();
    }
}
