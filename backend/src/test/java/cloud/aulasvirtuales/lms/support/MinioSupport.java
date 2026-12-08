package cloud.aulasvirtuales.lms.support;

import cloud.aulasvirtuales.lms.storage.internal.S3Clients;
import cloud.aulasvirtuales.lms.storage.internal.StorageProperties;
import org.testcontainers.containers.MinIOContainer;
import org.testcontainers.utility.DockerImageName;
import software.amazon.awssdk.services.s3.model.CreateBucketRequest;

/**
 * Class: MinioSupport
 *
 * One throwaway MinIO container per JVM, started on first use and never stopped explicitly (Ryuk reaps it). Gives the
 * storage tests a real S3 endpoint with the bucket already created.
 */
public final class MinioSupport {

    /**
     * Constant: IMAGE
     *
     * MinIO RELEASE.2026-09-22T19-25-18Z from Chainguard, pinned by digest ({@code minio/minio} is gone from Docker Hub).
     * The CI workflow pins the same digest.
     */
    static final String IMAGE = "cgr.dev/chainguard/minio@sha256:e7ca559d9f7c0b5f24f5f669bb92f40f3ca88d56273b808bf3a7c116c17d2ffa";

    static final String USER = "minio";
    static final String PASSWORD = "minio12345";
    static final String REGION = "us-east-1";
    static final String BUCKET = "contract";

    private static StorageProperties started;

    private MinioSupport() { }

    /**
     * Function: start
     *
     * Starts the container the first time and creates the bucket; later calls return the same configuration.
     *
     * Returns:
     *
     *    Properties pointing at the container: path-style addressing, conditional PUT on, no public base URL.
     */
    public static synchronized StorageProperties start() {
        if (started == null) {
            MinIOContainer minio = new MinIOContainer(DockerImageName.parse(IMAGE).asCompatibleSubstituteFor("minio/minio"))
                    .withUserName(USER).withPassword(PASSWORD);
            minio.start();
            StorageProperties props = new StorageProperties(minio.getS3URL(), REGION, BUCKET, USER, PASSWORD, true, "", 1024L * 1024 * 1024, true);
            try (S3Clients.Holder h = S3Clients.build(props)) {
                h.s3().createBucket(CreateBucketRequest.builder().bucket(BUCKET).build());
            }
            started = props;
        }
        return started;
    }
}
