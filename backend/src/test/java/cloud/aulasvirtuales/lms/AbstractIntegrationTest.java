package cloud.aulasvirtuales.lms;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.MinIOContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * Contenedores singleton: se arrancan una vez por JVM y nunca se paran (Ryuk los limpia).
 * Así el contexto Spring cacheado entre clases de test sigue teniendo BD y S3 vivos.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
public abstract class AbstractIntegrationTest {

    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");

    // minio/minio ya no se publica en Docker Hub ni Quay; se usa la imagen mantenida por Chainguard.
    static final MinIOContainer MINIO = new MinIOContainer(
            DockerImageName.parse("chainguard/minio:latest").asCompatibleSubstituteFor("minio/minio"))
            .withUserName("minio").withPassword("minio12345");

    static {
        POSTGRES.start();
        MINIO.start();
    }

    @DynamicPropertySource
    static void storageProps(DynamicPropertyRegistry r) {
        r.add("app.storage.endpoint", MINIO::getS3URL);
        r.add("app.storage.access-key", MINIO::getUserName);
        r.add("app.storage.secret-key", MINIO::getPassword);
        r.add("app.storage.bucket", () -> "aulas-test");
        r.add("app.storage.public-base-url", () -> MINIO.getS3URL() + "/aulas-test");
    }
}
