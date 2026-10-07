package cloud.aulasvirtuales.lms;

import org.springframework.boot.test.context.SpringBootTest;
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

    /**
     * El usuario del contenedor es SUPERUSER y los superusuarios ignoran la RLS (incluso con FORCE). Por eso la
     * aplicación se conecta con el rol {@code aulas_app} (sin SUPERUSER/BYPASSRLS, creado por el init script) y
     * sólo Flyway usa el superusuario: igual que en producción, donde el rol de runtime no puede saltarse la RLS.
     */
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine")
            .withInitScript("db-test-app-role.sql");

    // minio/minio ya no se publica en Docker Hub ni Quay; se usa la imagen mantenida por Chainguard.
    static final MinIOContainer MINIO = new MinIOContainer(
            DockerImageName.parse("chainguard/minio:latest").asCompatibleSubstituteFor("minio/minio"))
            .withUserName("minio").withPassword("minio12345");

    /**
     * Modo sin Docker: con {@code -Dtest.external-db=jdbc:postgresql://host:puerto/bd} (Postgres propietario con el rol
     * {@code aulas_app} creado por {@code db-test-app-role.sql}) no se arrancan contenedores y S3 queda sin configurar;
     * los tests que necesitan MinIO deben saltarse o usar un {@code ObjectStorage} en memoria.
     */
    static final String EXTERNAL_DB = System.getProperty("test.external-db");

    static {
        if (EXTERNAL_DB == null) {
            POSTGRES.start();
            MINIO.start();
        }
    }

    @DynamicPropertySource
    static void containerProps(DynamicPropertyRegistry r) {
        if (EXTERNAL_DB != null) {
            r.add("spring.datasource.url", () -> EXTERNAL_DB);
            r.add("spring.datasource.username", () -> "aulas_app");
            r.add("spring.datasource.password", () -> "aulas_app");
            r.add("spring.flyway.url", () -> EXTERNAL_DB);
            r.add("spring.flyway.user", () -> "postgres");
            r.add("spring.flyway.password", () -> "");
            return;
        }
        r.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        r.add("spring.datasource.username", () -> "aulas_app");
        r.add("spring.datasource.password", () -> "aulas_app");
        r.add("spring.flyway.url", POSTGRES::getJdbcUrl);
        r.add("spring.flyway.user", POSTGRES::getUsername);
        r.add("spring.flyway.password", POSTGRES::getPassword);
        r.add("app.storage.endpoint", MINIO::getS3URL);
        r.add("app.storage.access-key", MINIO::getUserName);
        r.add("app.storage.secret-key", MINIO::getPassword);
        r.add("app.storage.bucket", () -> "aulas-test");
        r.add("app.storage.public-base-url", () -> MINIO.getS3URL() + "/aulas-test");
    }
}
