package cloud.aulasvirtuales.lms;

import cloud.aulasvirtuales.lms.support.FakeBedrock;
import cloud.aulasvirtuales.lms.support.FakeBrevo;
import cloud.aulasvirtuales.lms.support.FakeCloudflare;
import cloud.aulasvirtuales.lms.support.FakeBunny;
import cloud.aulasvirtuales.lms.support.FakeNexora;
import cloud.aulasvirtuales.lms.support.FakeOidc;
import cloud.aulasvirtuales.lms.support.FakePayPal;
import cloud.aulasvirtuales.lms.support.FakeRealtimeKit;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * Contenedor singleton: se arranca una vez por JVM y nunca se para (Ryuk lo limpia).
 * El almacenamiento es externo (R2/S3): los tests no levantan ningún S3; usan {@code InMemoryObjectStorage} cuando lo necesitan.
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
            .withInitScript("db-test-app-role.sql")
            // los contextos de Spring en caché (cada uno con su pool Hikari) agotan las 100 conexiones por defecto y los roles
            // que no son superusuario (p. ej. el dueño NOSUPERUSER de MediaVideoTenantLookupRlsTest) se quedan sin plaza.
            // 2026-10-15: con ~30 contextos (10 conexiones cada uno) 300 ya no bastaba (SiteIsolationTest, la última clase en cargar,
            // fallaba con «remaining connection slots are reserved for roles with the SUPERUSER attribute»): 500.
            .withCommand("postgres", "-c", "max_connections=500");

    /**
     * Modo sin Docker: con {@code -Dtest.external-db=jdbc:postgresql://host:puerto/bd} (Postgres propietario con el rol
     * {@code aulas_app} creado por {@code db-test-app-role.sql}) no se arrancan contenedores y S3 queda sin configurar.
     */
    static final String EXTERNAL_DB = System.getProperty("test.external-db");

    static {
        if (EXTERNAL_DB == null) {
            POSTGRES.start();
        }
    }

    @DynamicPropertySource
    static void containerProps(DynamicPropertyRegistry r) {
        r.add("app.media.bunny.api-base-url", () -> FakeBunny.get().baseUrl());   // nunca la API real de Bunny
        r.add("app.mail.brevo.api-base-url", () -> FakeBrevo.get().baseUrl());   // nunca la API real de Brevo
        r.add("app.mail.cloudflare.api-base-url", () -> FakeCloudflare.get().baseUrl());   // nunca la API real de Cloudflare
        r.add("app.calendar.realtimekit.api-base-url", () -> FakeRealtimeKit.get().baseUrl());   // nunca la API real de RealtimeKit
        r.add("app.calendar.realtimekit.webhook-keys-url", () -> FakeRealtimeKit.get().webhookKeysUrl());
        r.add("app.calendar.nexora.default-base-url", () -> FakeNexora.get().baseUrl());   // nunca el Nexora real
        r.add("app.billing.paypal.api-base-url", () -> FakePayPal.get().baseUrl());   // nunca PayPal real
        r.add("app.sso.google-issuer", () -> FakeOidc.get().baseUrl());   // nunca Google real
        r.add("app.sso.microsoft-authority", () -> FakeOidc.get().baseUrl());   // nunca Microsoft real
        r.add("app.ai.bedrock-endpoint", () -> FakeBedrock.get().baseUrl());     // nunca AWS real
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
    }
}
