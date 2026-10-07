package cloud.aulasvirtuales.lms.storage.internal;

import java.util.List;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.CORSConfiguration;
import software.amazon.awssdk.services.s3.model.CORSRule;
import software.amazon.awssdk.services.s3.model.PutBucketCorsRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;

/** CORS para que los navegadores puedan hacer PUT prefirmado y GET de assets desde el dominio de la plataforma y sus subdominios. */
@Component
public class BucketCorsPreparer {

    /** @return "specific" si se aplicaron los orígenes de la plataforma; "wildcard" si el servicio rechazó los patrones (HTTP 400) y se usó "*". */
    public String prepare(S3Client s3, String bucket, String baseDomain) {
        try {
            put(s3, bucket, List.of("https://" + baseDomain, "https://*." + baseDomain));
            return "specific";
        } catch (S3Exception e) {
            if (e.statusCode() != 400) throw e;
            put(s3, bucket, List.of("*"));
            return "wildcard";
        }
    }

    private static void put(S3Client s3, String bucket, List<String> origins) {
        CORSRule rule = CORSRule.builder().allowedOrigins(origins).allowedMethods("PUT", "GET", "HEAD").allowedHeaders("*")
                .exposeHeaders("ETag").maxAgeSeconds(3600).build();
        s3.putBucketCors(PutBucketCorsRequest.builder().bucket(bucket).corsConfiguration(CORSConfiguration.builder().corsRules(rule).build()).build());
    }
}
