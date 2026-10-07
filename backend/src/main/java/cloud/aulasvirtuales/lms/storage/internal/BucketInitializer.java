package cloud.aulasvirtuales.lms.storage.internal;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.BucketAlreadyExistsException;
import software.amazon.awssdk.services.s3.model.BucketAlreadyOwnedByYouException;
import software.amazon.awssdk.services.s3.model.CreateBucketRequest;
import software.amazon.awssdk.services.s3.model.GetBucketPolicyRequest;
import software.amazon.awssdk.services.s3.model.HeadBucketRequest;
import software.amazon.awssdk.services.s3.model.NoSuchBucketException;
import software.amazon.awssdk.services.s3.model.PutBucketPolicyRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;

/**
 * Crea el bucket si no existe y se asegura de que exista la política de lectura anónima SOLO de los objetos públicos
 * ({@code t/<tenant>/pub/...}); los privados ({@code prv}) solo se sirven con URL prefirmada. Nunca hace fallar el arranque.
 */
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
            ensureBucket();
            ensurePublicReadPolicy();
        } catch (Exception e) {
            log.error("No se pudo preparar el bucket {}: {}", props.bucket(), e.toString());
        }
    }

    private void ensureBucket() {
        try {
            s3.headBucket(HeadBucketRequest.builder().bucket(props.bucket()).build());
        } catch (NoSuchBucketException e) {
            log.warn("Bucket {} no existe: creándolo (entorno de desarrollo/pruebas)", props.bucket());
            try {
                s3.createBucket(CreateBucketRequest.builder().bucket(props.bucket()).build());
            } catch (BucketAlreadyOwnedByYouException | BucketAlreadyExistsException ignored) {
                log.info("Bucket {} ya existe (creado en paralelo)", props.bucket());
            } catch (Exception ex) {
                log.error("No se pudo crear el bucket {}: {}", props.bucket(), ex.toString());
            }
        } catch (Exception e) {
            log.error("No se pudo comprobar el bucket {}: {}", props.bucket(), e.toString());
        }
    }

    private void ensurePublicReadPolicy() {
        try {
            s3.getBucketPolicy(GetBucketPolicyRequest.builder().bucket(props.bucket()).build());
            return;   // ya hay una política: no se pisa
        } catch (S3Exception e) {
            if (e.statusCode() != 404) {
                log.warn("No se pudo leer la política del bucket {}: {}", props.bucket(), e.toString());
                return;
            }
        } catch (Exception e) {
            log.warn("No se pudo leer la política del bucket {}: {}", props.bucket(), e.toString());
            return;
        }
        String policy = """
            {"Version":"2012-10-17","Statement":[{"Effect":"Allow","Principal":{"AWS":["*"]},
             "Action":["s3:GetObject"],"Resource":["arn:aws:s3:::%s/t/*/pub/*"]}]}
            """.formatted(props.bucket());
        try {
            s3.putBucketPolicy(PutBucketPolicyRequest.builder().bucket(props.bucket()).policy(policy).build());
        } catch (Exception e) {
            log.warn("No se pudo aplicar la política de lectura pública a {} ({}). Los assets PUBLIC no serán accesibles hasta que se "
                    + "configure manualmente la lectura anónima de t/*/pub/* (o se sirvan por CDN/proxy).", props.bucket(), e.toString());
        }
    }
}
