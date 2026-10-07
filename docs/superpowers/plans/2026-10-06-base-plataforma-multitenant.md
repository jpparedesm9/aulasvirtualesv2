# Base de la plataforma multi-tenant (backend) — Plan de implementación

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Construir el backend base, stateless y multi-tenant, de Aulas Virtuales v2: registro de instituciones con subdominio o dominio propio, identidad y login tradicional extensible, autorización por capabilities, temas elegibles y personalizables, almacenamiento S3 e i18n, desplegable con Docker en un servidor y en Cloud Run.

**Architecture:** Monolito modular Spring Boot (Spring Modulith) con módulos `shared`, `tenancy`, `identity`, `access`, `auth`, `theming`, `storage`, `platform`. Un solo esquema PostgreSQL compartido por todas las instituciones; aislamiento por columna `tenant_id` con `@TenantId` de Hibernate **y** Row Level Security forzada. El tenant se resuelve por `Host` en cada petición; no hay sesión en servidor (JWT RS256 + refresh rotatorio en BD); los archivos van a S3 por URL prefirmada.

**Tech Stack:** Java 21, Spring Boot 4.x (Spring Framework 7, Spring Security 7, Hibernate 7), Spring Modulith 2.x, PostgreSQL 17 (`ltree`, `pgcrypto`), Flyway, Testcontainers, AWS SDK v2 (S3), springdoc-openapi 3.x, Caffeine, Docker + Caddy.

**Spec:** `docs/superpowers/specs/2026-10-06-base-plataforma-multitenant-diseno.md`

## Global Constraints

- Java **21** (Temurin). `spring.threads.virtual.enabled=true`.
- Spring Boot **4.x**, la última GA que ofrezca `https://start.spring.io` en el momento de ejecutar la Tarea 1 (se espera 4.1.x). Todas las versiones de starters salen del BOM de Boot; dependencias fuera del BOM (AWS SDK, springdoc, bouncycastle) se fijan a la **última versión estable publicada en Maven Central** el día de la ejecución y se anotan en `backend/pom.xml` con un comentario `<!-- fijado YYYY-MM-DD -->`.
- Maven con wrapper (`./mvnw`). Build debe pasar con `./mvnw -q verify` desde `backend/`.
- PostgreSQL **17**. Esquema solo por Flyway (`spring.jpa.hibernate.ddl-auto=none` → en Boot 4 la propiedad sigue existiendo y se deja en `none`). `spring.jpa.open-in-view=false`.
- Paquete raíz `cloud.aulasvirtuales.lms`. Módulos Modulith = paquetes de primer nivel: `shared` (OPEN), `tenancy`, `identity`, `access`, `auth`, `theming`, `storage`, `platform`. API pública en el paquete raíz del módulo; implementación en `internal`.
- Todo acceso a tablas con `tenant_id` pasa por JPA/`EntityManager`. `JdbcClient` solo para tablas globales (`tenant`, `tenant_domain`, `platform_user`, `theme`, `capability`).
- Tablas por tenant: `tenant_id uuid NOT NULL REFERENCES tenant(id)`, `ENABLE ROW LEVEL SECURITY`, `FORCE ROW LEVEL SECURITY`, política `tenant_isolation` con `app_current_tenant()`.
- Errores HTTP como `application/problem+json` (RFC 9457) con `type = https://aulasvirtuales.cloud/problems/<code>`, `code`, `detail` localizado.
- Idiomas: `es` por defecto, `en` segundo. Cada clave nueva se añade a **ambos** `messages.properties` y `messages_en.properties`.
- Dominio base `aulasvirtuales.cloud`; hosts de plataforma `aulasvirtuales.cloud`, `www.aulasvirtuales.cloud`; en `dev` y `test` también `localhost`.
- Nada se escribe en disco local en runtime (ni logs a fichero, ni uploads). Logs a stdout.
- Caches en memoria solo con TTL ≤ 60 s (la aplicación corre en N instancias).
- Commits pequeños por tarea con prefijo convencional (`feat:`, `test:`, `chore:`, `docs:`), terminados con `Co-Authored-By: Claude Fable 5.1 <noreply@anthropic.com>`.

## Review Focus

Entradas que el spec implica pero que ninguna prueba de tarea cubría al escribir el plan; cada una tiene ya su test añadido a la tarea dueña:

1. **Host con puerto o mayúsculas** (`Demo.AulasVirtuales.cloud:8443`) debe resolver el mismo tenant que `demo.aulasvirtuales.cloud` → test en Tarea 4 (`HostNormalizerTest`).
2. **JWT de un tenant usado contra otro host** (token emitido en `a.aulasvirtuales.cloud`, petición a `b.aulasvirtuales.cloud`) debe dar 401, nunca datos cruzados → test en Tarea 8 (`tenantMismatchTokenIsRejected`).
3. **Refresh token reutilizado tras rotación** (robo) debe revocar toda la familia y el token nuevo también deja de valer → test en Tarea 8 (`reusedRefreshTokenRevokesFamily`).
4. **Dominio propio que ya pertenece a otro tenant** (`colegio.edu` registrado dos veces) debe dar 409 y no robar el host → test en Tarea 10 (`customDomainAlreadyTakenIs409`).
5. **Subida S3 cuyo tamaño real difiere del declarado** (declara 1 KB, sube 5 MB) debe dejar el asset fuera de `READY` y borrar el objeto → test en Tarea 11 (`completeRejectsSizeMismatchAndRemovesObject`).

---

### Task 1: Monorepo, esqueleto Spring Boot, Testcontainers y compose de desarrollo

**Files:**
- Create: `README.md`, `.gitignore`, `.editorconfig`
- Create: `backend/pom.xml` (generado por Initializr y editado), `backend/mvnw`, `backend/.mvn/`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/BackendApplication.java`
- Create: `backend/src/main/resources/application.yml`, `application-dev.yml`
- Create: `backend/src/test/resources/application-test.yml`
- Create: `backend/src/test/java/cloud/aulasvirtuales/lms/AbstractIntegrationTest.java`
- Create: `backend/src/test/java/cloud/aulasvirtuales/lms/ModularityTest.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/shared/package-info.java`
- Create: `infra/docker-compose.dev.yml`, `infra/.env.example`

**Interfaces:**
- Produces: clase base de test `AbstractIntegrationTest` (Postgres y MinIO por Testcontainers, perfil `test`) que **todas** las pruebas de integración posteriores extienden; `BackendApplication` como raíz Modulith.

- [ ] **Step 1: Crear raíz del monorepo**

```bash
cd /Users/juanpabloparedesmunoz/Documents/LocalDevelopment/aulasvirtualesv2
cat > .gitignore <<'EOG'
# Java / Maven
backend/target/
*.class
*.log
# IDE
.idea/
*.iml
.vscode/
.DS_Store
# env
infra/.env
.env
# node (frontend futuro)
frontend/node_modules/
frontend/.next/
EOG
cat > .editorconfig <<'EOG'
root = true
[*]
charset = utf-8
end_of_line = lf
insert_final_newline = true
indent_style = space
indent_size = 4
[*.{yml,yaml,json,md}]
indent_size = 2
EOG
cat > README.md <<'EOG'
# Aulas Virtuales v2

Plataforma de educación virtual multi-tenant. Monorepo:

- `backend/` — Spring Boot (Java 21), PostgreSQL, S3. Ver `backend/README.md`.
- `frontend/` — Next.js (pendiente).
- `infra/` — Docker Compose (dev y servidor único), Caddy.
- `docs/` — especificaciones y planes.
- `memory/` — memoria del proyecto (Obsidian).

## Arranque rápido (backend)

```bash
docker compose -f infra/docker-compose.dev.yml up -d
cd backend && ./mvnw spring-boot:run -Dspring-boot.run.profiles=dev
```

Hosts de desarrollo: plataforma `http://localhost:8080`, tenant `http://<slug>.localhost:8080`.
EOG
```

- [ ] **Step 2: Generar el proyecto con Spring Initializr**

Averigua la versión de Boot (`curl -s https://start.spring.io/metadata/client | jq -r '.bootVersion.default'`) y genera:

```bash
cd /Users/juanpabloparedesmunoz/Documents/LocalDevelopment/aulasvirtualesv2
BOOT=$(curl -s https://start.spring.io/metadata/client | jq -r '.bootVersion.default')
echo "Spring Boot $BOOT"
curl -s https://start.spring.io/starter.zip \
  -d type=maven-project -d language=java -d javaVersion=21 \
  -d bootVersion=$BOOT \
  -d groupId=cloud.aulasvirtuales -d artifactId=backend -d name=backend \
  -d packageName=cloud.aulasvirtuales.lms -d packaging=jar \
  -d dependencies=web,data-jpa,security,oauth2-resource-server,validation,actuator,flyway,postgresql,cache,modulith,testcontainers,configuration-processor \
  -o backend.zip
unzip -q backend.zip -d backend && rm backend.zip
ls backend
```

Si `start.spring.io` nombra la clase `BackendApplication` ya está bien; si no, renómbrala a `BackendApplication` en `cloud.aulasvirtuales.lms`.

- [ ] **Step 3: Añadir dependencias fuera del Initializr**

Edita `backend/pom.xml` dentro de `<dependencies>` (busca la última versión de cada una en Maven Central con `curl -s "https://search.maven.org/solrsearch/select?q=g:software.amazon.awssdk+AND+a:bom&rows=1&wt=json" | jq -r '.response.docs[0].latestVersion'` y análogos):

```xml
<!-- Caffeine (versión del BOM de Boot) -->
<dependency>
    <groupId>com.github.ben-manes.caffeine</groupId>
    <artifactId>caffeine</artifactId>
</dependency>
<!-- Argon2 -->
<dependency>
    <groupId>org.bouncycastle</groupId>
    <artifactId>bcprov-jdk18on</artifactId>
    <version>1.81</version> <!-- fijado 2026-10-06: comprobar última -->
</dependency>
<!-- S3 -->
<dependency>
    <groupId>software.amazon.awssdk</groupId>
    <artifactId>s3</artifactId>
</dependency>
<dependency>
    <groupId>software.amazon.awssdk</groupId>
    <artifactId>url-connection-client</artifactId>
</dependency>
<!-- OpenAPI -->
<dependency>
    <groupId>org.springdoc</groupId>
    <artifactId>springdoc-openapi-starter-webmvc-ui</artifactId>
    <version>3.0.0</version> <!-- fijado 2026-10-06: usar la última 3.x compatible con Boot 4 -->
</dependency>
<!-- Testcontainers MinIO -->
<dependency>
    <groupId>org.testcontainers</groupId>
    <artifactId>minio</artifactId>
    <scope>test</scope>
</dependency>
<!-- Logs JSON -->
<dependency>
    <groupId>net.logstash.logback</groupId>
    <artifactId>logstash-logback-encoder</artifactId>
    <version>8.1</version> <!-- fijado 2026-10-06: comprobar última -->
</dependency>
```

Y en `<dependencyManagement>` el BOM de AWS:

```xml
<dependencyManagement>
    <dependencies>
        <dependency>
            <groupId>software.amazon.awssdk</groupId>
            <artifactId>bom</artifactId>
            <version>2.33.0</version> <!-- fijado 2026-10-06: comprobar última 2.x -->
            <type>pom</type>
            <scope>import</scope>
        </dependency>
    </dependencies>
</dependencyManagement>
```

Comprueba que compila: `cd backend && ./mvnw -q -DskipTests package`.

- [ ] **Step 4: Configuración base**

`backend/src/main/resources/application.yml`:

```yaml
spring:
  application:
    name: aulasvirtuales-backend
  threads:
    virtual:
      enabled: true
  jpa:
    open-in-view: false
    hibernate:
      ddl-auto: none
    properties:
      hibernate:
        jdbc.time_zone: UTC
  flyway:
    locations: classpath:db/migration
  mvc:
    problemdetails:
      enabled: true
  web:
    locale: es
  cache:
    type: caffeine
  datasource:
    url: ${DB_URL:jdbc:postgresql://localhost:5432/aulas}
    username: ${DB_USER:aulas}
    password: ${DB_PASSWORD:aulas}
    hikari:
      maximum-pool-size: ${DB_POOL_SIZE:10}

server:
  port: ${PORT:8080}
  forward-headers-strategy: framework
  shutdown: graceful

management:
  endpoints:
    web:
      exposure:
        include: health,info,prometheus
  endpoint:
    health:
      probes:
        enabled: true

app:
  tenancy:
    base-domain: ${APP_BASE_DOMAIN:aulasvirtuales.cloud}
    platform-hosts: ${APP_PLATFORM_HOSTS:aulasvirtuales.cloud,www.aulasvirtuales.cloud}
    reserved-slugs: www,api,app,admin,mail,static,cdn,assets,status,docs,auth,login,platform,internal
  auth:
    issuer: ${AUTH_ISSUER:https://aulasvirtuales.cloud}
    access-token-ttl: 15m
    refresh-token-ttl: 30d
    private-key-pem: ${AUTH_JWT_PRIVATE_KEY_PEM:}
    key-id: ${AUTH_JWT_KEY_ID:k1}
  platform:
    bootstrap-admin-email: ${PLATFORM_ADMIN_EMAIL:}
    bootstrap-admin-password: ${PLATFORM_ADMIN_PASSWORD:}
  storage:
    endpoint: ${S3_ENDPOINT:}
    region: ${S3_REGION:us-east-1}
    bucket: ${S3_BUCKET:aulas}
    access-key: ${S3_ACCESS_KEY:}
    secret-key: ${S3_SECRET_KEY:}
    path-style: ${S3_PATH_STYLE:true}
    public-base-url: ${S3_PUBLIC_BASE_URL:}
    max-upload-bytes: 10485760
```

`backend/src/main/resources/application-dev.yml`:

```yaml
app:
  tenancy:
    base-domain: localhost
    platform-hosts: localhost,127.0.0.1
  auth:
    issuer: http://localhost:8080
  storage:
    endpoint: http://localhost:9000
    access-key: minio
    secret-key: minio12345
    public-base-url: http://localhost:9000/aulas
logging:
  level:
    cloud.aulasvirtuales: DEBUG
```

`backend/src/test/resources/application-test.yml`:

```yaml
app:
  tenancy:
    base-domain: aulasvirtuales.cloud
    platform-hosts: aulasvirtuales.cloud,www.aulasvirtuales.cloud,localhost
  auth:
    issuer: https://aulasvirtuales.cloud
  platform:
    bootstrap-admin-email: root@aulasvirtuales.cloud
    bootstrap-admin-password: RootPassw0rd!
logging:
  level:
    org.hibernate.SQL: WARN
```

- [ ] **Step 5: Módulo `shared` abierto y clase de aplicación**

`backend/src/main/java/cloud/aulasvirtuales/lms/shared/package-info.java`:

```java
@org.springframework.modulith.ApplicationModule(type = org.springframework.modulith.ApplicationModule.Type.OPEN)
package cloud.aulasvirtuales.lms.shared;
```

`backend/src/main/java/cloud/aulasvirtuales/lms/BackendApplication.java`:

```java
package cloud.aulasvirtuales.lms;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.modulith.Modulith;

@Modulith(sharedModules = "shared")
@SpringBootApplication
@ConfigurationPropertiesScan
public class BackendApplication {
    public static void main(String[] args) {
        SpringApplication.run(BackendApplication.class, args);
    }
}
```

- [ ] **Step 6: Base de pruebas de integración y test de modularidad (fallan antes de implementar)**

`backend/src/test/java/cloud/aulasvirtuales/lms/AbstractIntegrationTest.java`:

```java
package cloud.aulasvirtuales.lms;

import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.MinIOContainer;
import org.testcontainers.containers.PostgreSQLContainer;

/**
 * Contenedores singleton: se arrancan una vez por JVM y nunca se paran (Ryuk los limpia).
 * Así el contexto Spring cacheado entre clases de test sigue teniendo BD y S3 vivos.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
public abstract class AbstractIntegrationTest {

    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine");

    static final MinIOContainer MINIO = new MinIOContainer("minio/minio:latest")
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
```

Nota: en Boot 4 `@AutoConfigureMockMvc` vive en el starter de test de Web MVC que Initializr añade al elegir `web`; si el import `org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc` no resuelve, usa el paquete que indique `./mvnw dependency:tree | grep webmvc-test` (Boot 4: `org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc`).

`backend/src/test/java/cloud/aulasvirtuales/lms/ModularityTest.java`:

```java
package cloud.aulasvirtuales.lms;

import org.junit.jupiter.api.Test;
import org.springframework.modulith.core.ApplicationModules;

class ModularityTest {
    @Test
    void modulesRespectBoundaries() {
        ApplicationModules.of(BackendApplication.class).verify();
    }
}
```

`backend/src/test/java/cloud/aulasvirtuales/lms/ContextLoadsTest.java`:

```java
package cloud.aulasvirtuales.lms;

import org.junit.jupiter.api.Test;

class ContextLoadsTest extends AbstractIntegrationTest {
    @Test
    void contextLoads() { }
}
```

Borra el `BackendApplicationTests.java` generado por Initializr (usa H2/none y fallaría).

- [ ] **Step 7: Ejecutar tests (deben pasar: el contexto arranca con Flyway sin migraciones)**

Run: `cd backend && ./mvnw -q test`
Expected: `ModularityTest` PASS, `ContextLoadsTest` PASS (Flyway sin scripts solo crea su tabla de historial). Si Flyway falla por "no migrations found", añade `spring.flyway.fail-on-missing-locations=false` **solo** hasta la Tarea 3.

- [ ] **Step 8: Compose de desarrollo**

`infra/docker-compose.dev.yml`:

```yaml
services:
  postgres:
    image: postgres:17
    environment:
      POSTGRES_DB: aulas
      POSTGRES_USER: aulas
      POSTGRES_PASSWORD: aulas
    ports: ["5432:5432"]
    volumes: ["pgdata:/var/lib/postgresql/data"]
    healthcheck:
      test: ["CMD-SHELL", "pg_isready -U aulas -d aulas"]
      interval: 5s
      retries: 10
  minio:
    image: minio/minio:latest
    command: server /data --console-address ":9001"
    environment:
      MINIO_ROOT_USER: minio
      MINIO_ROOT_PASSWORD: minio12345
    ports: ["9000:9000", "9001:9001"]
    volumes: ["miniodata:/data"]
  minio-init:
    image: minio/mc:latest
    depends_on: [minio]
    entrypoint: >
      /bin/sh -c "
      until mc alias set local http://minio:9000 minio minio12345; do sleep 1; done;
      mc mb -p local/aulas || true;
      mc anonymous set download local/aulas;
      exit 0"
volumes:
  pgdata:
  miniodata:
```

`infra/.env.example`:

```env
# Base de datos
DB_URL=jdbc:postgresql://postgres:5432/aulas
DB_USER=aulas
DB_PASSWORD=change-me
# Dominio
APP_BASE_DOMAIN=aulasvirtuales.cloud
APP_PLATFORM_HOSTS=aulasvirtuales.cloud,www.aulasvirtuales.cloud
AUTH_ISSUER=https://aulasvirtuales.cloud
# JWT: clave privada RSA PKCS#8 en una línea con \n (openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048)
AUTH_JWT_PRIVATE_KEY_PEM=
AUTH_JWT_KEY_ID=k1
# Admin de plataforma inicial
PLATFORM_ADMIN_EMAIL=admin@aulasvirtuales.cloud
PLATFORM_ADMIN_PASSWORD=change-me-now
# S3
S3_ENDPOINT=http://minio:9000
S3_REGION=us-east-1
S3_BUCKET=aulas
S3_ACCESS_KEY=minio
S3_SECRET_KEY=change-me
S3_PATH_STYLE=true
S3_PUBLIC_BASE_URL=https://cdn.aulasvirtuales.cloud/aulas
# Caddy (wildcard por DNS challenge)
CLOUDFLARE_API_TOKEN=
```

- [ ] **Step 9: Commit**

```bash
cd /Users/juanpabloparedesmunoz/Documents/LocalDevelopment/aulasvirtualesv2
git add .gitignore .editorconfig README.md backend infra
git commit -m "chore: esqueleto backend Spring Boot, Testcontainers y compose de desarrollo

Co-Authored-By: Claude Fable 5.1 <noreply@anthropic.com>"
```

---

### Task 2: Núcleo compartido — `TenantContext`, errores RFC 9457 e i18n

**Files:**
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/shared/tenant/TenantContext.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/shared/error/DomainException.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/shared/error/ErrorCode.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/shared/error/ProblemAdvice.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/shared/i18n/Messages.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/shared/i18n/I18nConfig.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/shared/security/AuthenticatedPrincipal.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/shared/web/PageResponse.java`
- Create: `backend/src/main/resources/messages.properties`, `messages_en.properties`
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/support/ProbeController.java`
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/shared/tenant/TenantContextTest.java`
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/shared/error/ProblemAdviceTest.java`

**Interfaces:**
- Produces:
  - `TenantContext.PLATFORM : UUID`, `TenantContext.current() : Optional<UUID>`, `currentOrPlatform() : UUID`, `require() : UUID` (lanza `DomainException(TENANT_REQUIRED)`), `set(UUID)`, `clear()`, `runAs(UUID, Supplier<T>) : T`.
  - `DomainException(ErrorCode code, Object... args)` con `code.status()` y `code.messageKey()`.
  - `ErrorCode` enum: `TENANT_NOT_FOUND(404,"error.tenant.not-found")`, `TENANT_REQUIRED(400,"error.tenant.required")`, `VALIDATION(422,"error.validation")`, `CONFLICT(409,"error.conflict")`, `NOT_FOUND(404,"error.not-found")`, `UNAUTHORIZED(401,"error.unauthorized")`, `FORBIDDEN(403,"error.forbidden")`, `INVALID_CREDENTIALS(401,"error.auth.invalid-credentials")`, `ACCOUNT_LOCKED(423,"error.auth.locked")`, `ACCOUNT_SUSPENDED(403,"error.auth.suspended")`, `PASSWORD_POLICY(422,"error.password.policy")`, `TOKEN_INVALID(401,"error.token.invalid")`, `RATE_LIMITED(429,"error.rate-limited")`, `SLUG_TAKEN(409,"error.slug.taken")`, `SLUG_INVALID(422,"error.slug.invalid")`, `DOMAIN_TAKEN(409,"error.domain.taken")`, `DOMAIN_NOT_VERIFIED(409,"error.domain.not-verified")`, `DOMAIN_VERIFICATION_FAILED(422,"error.domain.verification-failed")`, `THEME_INVALID(422,"error.theme.invalid")`, `ASSET_INVALID(422,"error.asset.invalid")`.
  - `Messages.get(String key, Object... args) : String` (locale actual).
  - `ProblemAdvice.problem(ErrorCode, Object...) : ProblemDetail` y `ProblemAdvice.write(HttpServletResponse, ProblemDetail)` (serializa a `application/problem+json` sin depender del conversor Jackson; lo usan los filtros y los handlers de seguridad).
  - `PageResponse<T>(List<T> content, long totalElements, int page, int size)` con `static <T> PageResponse<T> of(Page<T>)` (respuesta paginada estable, en vez de serializar `Page` directamente).
  - Test support: `ProbeController` (`@RestController` en `src/test`, escaneado por `@SpringBootApplication`): `GET /api/public/probe/conflict` lanza `SLUG_TAKEN("demo")`, `POST /api/public/probe/validate` valida `{name}`, `GET /api/public/probe/whoami` devuelve `TenantContext.currentOrPlatform()`.
  - `AuthenticatedPrincipal(UUID userId, UUID tenantId, Kind kind, String locale)` con `enum Kind { USER, PLATFORM }` y `static AuthenticatedPrincipal current()` (lee `SecurityContextHolder`).

- [ ] **Step 1: Test de `TenantContext`**

```java
package cloud.aulasvirtuales.lms.shared.tenant;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class TenantContextTest {

    @AfterEach
    void clear() { TenantContext.clear(); }

    @Test
    void emptyByDefaultAndPlatformFallback() {
        assertThat(TenantContext.current()).isEmpty();
        assertThat(TenantContext.currentOrPlatform()).isEqualTo(TenantContext.PLATFORM);
    }

    @Test
    void runAsRestoresPreviousValue() {
        UUID outer = UUID.randomUUID();
        UUID inner = UUID.randomUUID();
        TenantContext.set(outer);
        UUID seen = TenantContext.runAs(inner, TenantContext::require);
        assertThat(seen).isEqualTo(inner);
        assertThat(TenantContext.require()).isEqualTo(outer);
    }

    @Test
    void runAsRestoresEvenOnException() {
        UUID outer = UUID.randomUUID();
        TenantContext.set(outer);
        try {
            TenantContext.runAs(UUID.randomUUID(), () -> { throw new IllegalStateException("boom"); });
        } catch (IllegalStateException expected) { }
        assertThat(TenantContext.require()).isEqualTo(outer);
    }
}
```

- [ ] **Step 2: Ejecutar y ver fallo**

Run: `cd backend && ./mvnw -q test -Dtest=TenantContextTest`
Expected: FAIL de compilación (`TenantContext` no existe).

- [ ] **Step 3: Implementar `TenantContext`**

```java
package cloud.aulasvirtuales.lms.shared.tenant;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

public final class TenantContext {

    public static final UUID PLATFORM = new UUID(0L, 0L);
    private static final ThreadLocal<UUID> CURRENT = new ThreadLocal<>();

    private TenantContext() { }

    public static Optional<UUID> current() {
        return Optional.ofNullable(CURRENT.get());
    }

    public static UUID currentOrPlatform() {
        return current().orElse(PLATFORM);
    }

    public static UUID require() {
        return current().orElseThrow(() -> new DomainException(ErrorCode.TENANT_REQUIRED));
    }

    public static boolean isPlatform() {
        return current().isEmpty() || PLATFORM.equals(CURRENT.get());
    }

    public static void set(UUID tenantId) {
        if (tenantId == null) CURRENT.remove(); else CURRENT.set(tenantId);
    }

    public static void clear() {
        CURRENT.remove();
    }

    public static <T> T runAs(UUID tenantId, Supplier<T> action) {
        UUID previous = CURRENT.get();
        set(tenantId);
        try {
            return action.get();
        } finally {
            set(previous);
        }
    }

    public static void runAs(UUID tenantId, Runnable action) {
        runAs(tenantId, () -> { action.run(); return null; });
    }
}
```

- [ ] **Step 4: `ErrorCode`, `DomainException`, `Messages`, `I18nConfig`**

`ErrorCode.java`:

```java
package cloud.aulasvirtuales.lms.shared.error;

import org.springframework.http.HttpStatus;

public enum ErrorCode {
    TENANT_NOT_FOUND(HttpStatus.NOT_FOUND, "error.tenant.not-found"),
    TENANT_REQUIRED(HttpStatus.BAD_REQUEST, "error.tenant.required"),
    VALIDATION(HttpStatus.UNPROCESSABLE_CONTENT, "error.validation"),
    CONFLICT(HttpStatus.CONFLICT, "error.conflict"),
    NOT_FOUND(HttpStatus.NOT_FOUND, "error.not-found"),
    UNAUTHORIZED(HttpStatus.UNAUTHORIZED, "error.unauthorized"),
    FORBIDDEN(HttpStatus.FORBIDDEN, "error.forbidden"),
    INVALID_CREDENTIALS(HttpStatus.UNAUTHORIZED, "error.auth.invalid-credentials"),
    ACCOUNT_LOCKED(HttpStatus.LOCKED, "error.auth.locked"),
    ACCOUNT_SUSPENDED(HttpStatus.FORBIDDEN, "error.auth.suspended"),
    PASSWORD_POLICY(HttpStatus.UNPROCESSABLE_CONTENT, "error.password.policy"),
    TOKEN_INVALID(HttpStatus.UNAUTHORIZED, "error.token.invalid"),
    RATE_LIMITED(HttpStatus.TOO_MANY_REQUESTS, "error.rate-limited"),
    SLUG_TAKEN(HttpStatus.CONFLICT, "error.slug.taken"),
    SLUG_INVALID(HttpStatus.UNPROCESSABLE_CONTENT, "error.slug.invalid"),
    DOMAIN_TAKEN(HttpStatus.CONFLICT, "error.domain.taken"),
    DOMAIN_NOT_VERIFIED(HttpStatus.CONFLICT, "error.domain.not-verified"),
    DOMAIN_VERIFICATION_FAILED(HttpStatus.UNPROCESSABLE_CONTENT, "error.domain.verification-failed"),
    THEME_INVALID(HttpStatus.UNPROCESSABLE_CONTENT, "error.theme.invalid"),
    ASSET_INVALID(HttpStatus.UNPROCESSABLE_CONTENT, "error.asset.invalid");

    private final HttpStatus status;
    private final String messageKey;

    ErrorCode(HttpStatus status, String messageKey) {
        this.status = status;
        this.messageKey = messageKey;
    }

    public HttpStatus status() { return status; }
    public String messageKey() { return messageKey; }
    public String slug() { return name().toLowerCase().replace('_', '-'); }
}
```

Si `HttpStatus.UNPROCESSABLE_CONTENT` no existe en la versión de Spring, usa `HttpStatus.UNPROCESSABLE_ENTITY` (mismo 422).

`DomainException.java`:

```java
package cloud.aulasvirtuales.lms.shared.error;

public class DomainException extends RuntimeException {
    private final ErrorCode code;
    private final transient Object[] args;

    public DomainException(ErrorCode code, Object... args) {
        super(code.name());
        this.code = code;
        this.args = args;
    }

    public ErrorCode code() { return code; }
    public Object[] args() { return args; }
}
```

`Messages.java`:

```java
package cloud.aulasvirtuales.lms.shared.i18n;

import java.util.Locale;
import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.stereotype.Component;

@Component
public class Messages {
    private final MessageSource messageSource;

    public Messages(MessageSource messageSource) {
        this.messageSource = messageSource;
    }

    public String get(String key, Object... args) {
        return get(LocaleContextHolder.getLocale(), key, args);
    }

    public String get(Locale locale, String key, Object... args) {
        return messageSource.getMessage(key, args, key, locale);
    }
}
```

`I18nConfig.java` (el `LocaleResolver` definitivo que mira tenant y JWT llega en la Tarea 4; hasta entonces vale el `AcceptHeaderLocaleResolver` por defecto de Boot con `spring.web.locale=es`):

```java
package cloud.aulasvirtuales.lms.shared.i18n;

import java.util.List;
import java.util.Locale;
import org.springframework.context.MessageSource;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.support.ResourceBundleMessageSource;
import org.springframework.validation.beanvalidation.LocalValidatorFactoryBean;

@Configuration
public class I18nConfig {

    public static final List<Locale> SUPPORTED = List.of(Locale.forLanguageTag("es"), Locale.forLanguageTag("en"));

    @Bean
    public MessageSource messageSource() {
        ResourceBundleMessageSource ms = new ResourceBundleMessageSource();
        ms.setBasename("messages");
        ms.setDefaultEncoding("UTF-8");
        ms.setDefaultLocale(Locale.forLanguageTag("es"));
        ms.setFallbackToSystemLocale(false);
        return ms;
    }

    @Bean
    public LocalValidatorFactoryBean validator(MessageSource messageSource) {
        LocalValidatorFactoryBean bean = new LocalValidatorFactoryBean();
        bean.setValidationMessageSource(messageSource);
        return bean;
    }
}
```

`messages.properties` (es, por defecto):

```properties
error.tenant.not-found=No existe ninguna institución para el dominio {0}.
error.tenant.required=Esta operación requiere el contexto de una institución.
error.validation=La solicitud contiene datos inválidos.
error.conflict=La operación entra en conflicto con el estado actual.
error.not-found=El recurso solicitado no existe.
error.unauthorized=Se requiere autenticación.
error.forbidden=No tiene permiso para realizar esta acción.
error.auth.invalid-credentials=Usuario o contraseña incorrectos.
error.auth.locked=La cuenta está bloqueada temporalmente por intentos fallidos. Inténtelo de nuevo más tarde.
error.auth.suspended=La cuenta está suspendida.
error.password.policy=La contraseña no cumple la política: {0}
error.token.invalid=El token no es válido o ha expirado.
error.rate-limited=Demasiadas solicitudes. Inténtelo de nuevo en unos minutos.
error.slug.taken=El subdominio {0} ya está en uso.
error.slug.invalid=El subdominio {0} no es válido: use 3 a 63 caracteres (letras minúsculas, números y guiones).
error.domain.taken=El dominio {0} ya está registrado por otra institución.
error.domain.not-verified=El dominio {0} aún no está verificado.
error.domain.verification-failed=No se encontró el registro TXT esperado en {0}.
error.theme.invalid=La personalización del tema no es válida: {0}
error.asset.invalid=El archivo no es válido: {0}
password.min-length=al menos {0} caracteres
password.require-digit=al menos un dígito
password.require-upper=al menos una mayúscula
password.require-symbol=al menos un símbolo
mail.password-reset.subject=Restablecer su contraseña en {0}
mail.password-reset.body=Hola {0},\n\nPara restablecer su contraseña abra este enlace (válido 1 hora):\n{1}\n\nSi no lo solicitó, ignore este mensaje.
mail.welcome-admin.subject=Su institución {0} está lista
mail.welcome-admin.body=Hola {0},\n\nSu institución ya está creada. Acceda en {1}.\n\nAulas Virtuales
validation.required=Este campo es obligatorio.
validation.email=Debe ser un correo válido.
```

`messages_en.properties`:

```properties
error.tenant.not-found=There is no institution for host {0}.
error.tenant.required=This operation requires an institution context.
error.validation=The request contains invalid data.
error.conflict=The operation conflicts with the current state.
error.not-found=The requested resource does not exist.
error.unauthorized=Authentication is required.
error.forbidden=You are not allowed to perform this action.
error.auth.invalid-credentials=Invalid username or password.
error.auth.locked=The account is temporarily locked after failed attempts. Try again later.
error.auth.suspended=The account is suspended.
error.password.policy=The password does not meet the policy: {0}
error.token.invalid=The token is invalid or has expired.
error.rate-limited=Too many requests. Try again in a few minutes.
error.slug.taken=The subdomain {0} is already in use.
error.slug.invalid=The subdomain {0} is not valid: use 3 to 63 lowercase letters, digits and hyphens.
error.domain.taken=The domain {0} is already registered by another institution.
error.domain.not-verified=The domain {0} is not verified yet.
error.domain.verification-failed=The expected TXT record was not found at {0}.
error.theme.invalid=The theme customization is invalid: {0}
error.asset.invalid=The file is invalid: {0}
password.min-length=at least {0} characters
password.require-digit=at least one digit
password.require-upper=at least one uppercase letter
password.require-symbol=at least one symbol
mail.password-reset.subject=Reset your password at {0}
mail.password-reset.body=Hello {0},\n\nTo reset your password open this link (valid for 1 hour):\n{1}\n\nIf you did not request it, ignore this message.
mail.welcome-admin.subject=Your institution {0} is ready
mail.welcome-admin.body=Hello {0},\n\nYour institution has been created. Sign in at {1}.\n\nAulas Virtuales
validation.required=This field is required.
validation.email=Must be a valid email address.
```

- [ ] **Step 5: `AuthenticatedPrincipal` (contrato para auth/access)**

```java
package cloud.aulasvirtuales.lms.shared.security;

import java.util.Optional;
import java.util.UUID;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

public record AuthenticatedPrincipal(UUID userId, UUID tenantId, Kind kind, String locale) {

    public enum Kind { USER, PLATFORM }

    public static Optional<AuthenticatedPrincipal> find() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !(auth.getPrincipal() instanceof AuthenticatedPrincipal p)) return Optional.empty();
        return Optional.of(p);
    }

    public static AuthenticatedPrincipal current() {
        return find().orElseThrow(() ->
                new cloud.aulasvirtuales.lms.shared.error.DomainException(
                        cloud.aulasvirtuales.lms.shared.error.ErrorCode.UNAUTHORIZED));
    }
}
```

- [ ] **Step 6: Test del `ProblemAdvice` con un controlador de prueba**

`backend/src/test/java/cloud/aulasvirtuales/lms/support/ProbeController.java` (controlador solo de pruebas; al vivir bajo `cloud.aulasvirtuales.lms` en `src/test`, el escaneo de componentes lo registra en el único contexto compartido):

```java
package cloud.aulasvirtuales.lms.support;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class ProbeController {
    public record Body(@NotBlank(message = "{validation.required}") String name) { }

    @GetMapping("/api/public/probe/conflict")
    public String conflict() { throw new DomainException(ErrorCode.SLUG_TAKEN, "demo"); }

    @PostMapping("/api/public/probe/validate")
    public String validate(@Valid @RequestBody Body body) { return "ok"; }

    @GetMapping("/api/public/probe/whoami")
    public String whoami() { return TenantContext.currentOrPlatform().toString(); }
}
```

`backend/src/test/java/cloud/aulasvirtuales/lms/shared/error/ProblemAdviceTest.java`:

```java
package cloud.aulasvirtuales.lms.shared.error;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

class ProblemAdviceTest extends AbstractIntegrationTest {

    @Autowired MockMvcTester mvc;

    @Test
    void domainExceptionBecomesLocalizedProblem() {
        assertThat(mvc.get().uri("/api/public/probe/conflict")
                .header("Host", "aulasvirtuales.cloud")
                .header("Accept-Language", "en"))
                .hasStatus(409)
                .hasContentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON)
                .bodyJson()
                .extractingPath("$.code").isEqualTo("SLUG_TAKEN");
        assertThat(mvc.get().uri("/api/public/probe/conflict")
                .header("Host", "aulasvirtuales.cloud")
                .header("Accept-Language", "en"))
                .bodyJson().extractingPath("$.detail").isEqualTo("The subdomain demo is already in use.");
        assertThat(mvc.get().uri("/api/public/probe/conflict")
                .header("Host", "aulasvirtuales.cloud")
                .header("Accept-Language", "es"))
                .bodyJson().extractingPath("$.detail").isEqualTo("El subdominio demo ya está en uso.");
    }

    @Test
    void beanValidationBecomes422WithFieldErrors() {
        assertThat(mvc.post().uri("/api/public/probe/validate")
                .header("Host", "aulasvirtuales.cloud")
                .header("Accept-Language", "es")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"\"}"))
                .hasStatus(422)
                .bodyJson()
                .extractingPath("$.errors[0].field").isEqualTo("name");
    }
}
```

Hasta la Tarea 8 no hay Spring Security configurado por nosotros; el starter de seguridad protege todo por defecto. Para que este test pase ya, crea una configuración **provisional** `backend/src/main/java/cloud/aulasvirtuales/lms/auth/internal/SecurityConfig.java` que permita todo (la Tarea 8 la sustituye por la definitiva):

```java
package cloud.aulasvirtuales.lms.auth.internal;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;

@Configuration
public class SecurityConfig {
    @Bean
    SecurityFilterChain api(HttpSecurity http) throws Exception {
        return http
                .csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(a -> a.anyRequest().permitAll())
                .build();
    }
}
```

- [ ] **Step 7: Ejecutar y ver fallo**

Run: `cd backend && ./mvnw -q test -Dtest=ProblemAdviceTest`
Expected: FAIL (sin `ProblemAdvice` el `DomainException` sale como 500 y la validación como 400 sin `errors`).

- [ ] **Step 8: Implementar `ProblemAdvice`**

```java
package cloud.aulasvirtuales.lms.shared.error;

import cloud.aulasvirtuales.lms.shared.i18n.Messages;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.URI;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

@RestControllerAdvice
public class ProblemAdvice extends ResponseEntityExceptionHandler {

    private static final String TYPE_BASE = "https://aulasvirtuales.cloud/problems/";
    private final Messages messages;

    public ProblemAdvice(Messages messages) {
        this.messages = messages;
    }

    @ExceptionHandler(DomainException.class)
    public ProblemDetail handleDomain(DomainException ex) {
        return problem(ex.code(), ex.args());
    }

    @Override
    protected ResponseEntity<Object> handleMethodArgumentNotValid(
            MethodArgumentNotValidException ex, HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        ProblemDetail pd = problem(ErrorCode.VALIDATION);
        List<Map<String, String>> errors = ex.getBindingResult().getFieldErrors().stream()
                .map(fe -> Map.of("field", fe.getField(), "message", String.valueOf(fe.getDefaultMessage())))
                .toList();
        pd.setProperty("errors", errors);
        return ResponseEntity.status(pd.getStatus()).headers(headers).body(pd);
    }

    public ProblemDetail problem(ErrorCode code, Object... args) {
        ProblemDetail pd = ProblemDetail.forStatus(code.status());
        pd.setType(URI.create(TYPE_BASE + code.slug()));
        pd.setTitle(code.status().getReasonPhrase());
        pd.setDetail(messages.get(code.messageKey(), args));
        pd.setProperty("code", code.name());
        return pd;
    }

    /** Escribe el problema directamente en la respuesta (filtros y handlers de seguridad, fuera de Spring MVC). */
    public void write(HttpServletResponse response, ProblemDetail pd) throws IOException {
        response.setStatus(pd.getStatus());
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        response.setCharacterEncoding("UTF-8");
        StringBuilder sb = new StringBuilder("{");
        field(sb, "type", String.valueOf(pd.getType())).append(',');
        field(sb, "title", pd.getTitle()).append(',');
        sb.append("\"status\":").append(pd.getStatus()).append(',');
        field(sb, "detail", pd.getDetail());
        if (pd.getProperties() != null) {
            for (Map.Entry<String, Object> e : pd.getProperties().entrySet()) {
                sb.append(',');
                field(sb, e.getKey(), String.valueOf(e.getValue()));
            }
        }
        response.getWriter().write(sb.append('}').toString());
    }

    private static StringBuilder field(StringBuilder sb, String key, String value) {
        sb.append('"').append(key).append("\":");
        if (value == null) return sb.append("null");
        sb.append('"');
        for (char c : value.toCharArray()) {
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> { if (c < 0x20) sb.append(String.format("\\u%04x", (int) c)); else sb.append(c); }
            }
        }
        return sb.append('"');
    }
}
```

`shared/web/PageResponse.java`:

```java
package cloud.aulasvirtuales.lms.shared.web;

import java.util.List;
import org.springframework.data.domain.Page;

public record PageResponse<T>(List<T> content, long totalElements, int page, int size) {
    public static <T> PageResponse<T> of(Page<T> p) {
        return new PageResponse<>(p.getContent(), p.getTotalElements(), p.getNumber(), p.getSize());
    }
}
```

- [ ] **Step 9: Ejecutar tests**

Run: `cd backend && ./mvnw -q test -Dtest='TenantContextTest,ProblemAdviceTest,ModularityTest'`
Expected: PASS. Si `ModularityTest` falla porque `shared` referencia a `auth` (no debe) revisa imports; `SecurityConfig` provisional vive en `auth.internal` y no es referenciado por `shared`.

- [ ] **Step 10: Commit**

```bash
git add backend
git commit -m "feat(shared): TenantContext, errores RFC 9457 localizados y mensajes es/en

Co-Authored-By: Claude Fable 5.1 <noreply@anthropic.com>"
```

---

### Task 3: Esquema global de tenancy (Flyway V1), entidades `Tenant`/`TenantDomain`/`PlatformUser` y validación de slug

**Files:**
- Create: `backend/src/main/resources/db/migration/V1__tenancy_global.sql`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/tenancy/TenancyProperties.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/tenancy/TenantStatus.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/tenancy/internal/domain/Tenant.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/tenancy/internal/domain/TenantDomain.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/tenancy/internal/domain/DomainKind.java`, `DomainVerificationStatus.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/tenancy/internal/repo/TenantRepository.java`, `TenantDomainRepository.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/tenancy/internal/SlugPolicy.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/platform/internal/PlatformUser.java`, `PlatformUserRepository.java`
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/tenancy/internal/SlugPolicyTest.java`
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/tenancy/internal/TenantRepositoryTest.java`

**Interfaces:**
- Consumes: `DomainException`, `ErrorCode` (Tarea 2).
- Produces:
  - `TenancyProperties(String baseDomain, List<String> platformHosts, List<String> reservedSlugs)` (`@ConfigurationProperties("app.tenancy")`).
  - `Tenant` entidad: `UUID id`, `String slug`, `String name`, `TenantStatus status`, `String defaultLocale`, `List<String> supportedLocales`, `Map<String,Object> settings`, `Instant createdAt/updatedAt`; constructor `Tenant(String slug, String name, String defaultLocale)`.
  - `TenantDomain` entidad: `UUID id`, `Tenant tenant`, `String hostname`, `DomainKind kind`, `boolean primary`, `DomainVerificationStatus verificationStatus`, `String verificationToken`, `Instant verifiedAt`; fábricas `TenantDomain.subdomain(Tenant, hostname)` (VERIFIED, primary) y `TenantDomain.custom(Tenant, hostname, token)` (PENDING).
  - `TenantRepository`: `Optional<Tenant> findBySlug(String)`, `boolean existsBySlug(String)`.
  - `TenantDomainRepository`: `Optional<TenantDomain> findByHostname(String)`, `boolean existsByHostname(String)`, `List<TenantDomain> findByTenantIdOrderByCreatedAt(UUID)`.
  - `SlugPolicy.validate(String slug)` lanza `DomainException(SLUG_INVALID)`; `SlugPolicy.hostnameFor(String slug)` = `slug + "." + baseDomain`.
  - `PlatformUser`: `UUID id`, `String email`, `String passwordHash`, `boolean active`; `PlatformUserRepository.findByEmailIgnoreCase`, `count()`.

- [ ] **Step 1: Migración V1**

`backend/src/main/resources/db/migration/V1__tenancy_global.sql`:

```sql
CREATE EXTENSION IF NOT EXISTS ltree;
CREATE EXTENSION IF NOT EXISTS pgcrypto;

-- Tenant actual fijado por la aplicación en la conexión: SELECT set_config('app.tenant_id', '<uuid>', false)
CREATE OR REPLACE FUNCTION app_current_tenant() RETURNS uuid
LANGUAGE sql STABLE AS $$
  SELECT NULLIF(current_setting('app.tenant_id', true), '')::uuid
$$;

CREATE TABLE tenant (
  id                uuid PRIMARY KEY,
  slug              text NOT NULL UNIQUE,
  name              text NOT NULL,
  status            text NOT NULL CHECK (status IN ('PENDING','ACTIVE','SUSPENDED')),
  default_locale    text NOT NULL DEFAULT 'es',
  supported_locales text[] NOT NULL DEFAULT ARRAY['es','en'],
  settings          jsonb NOT NULL DEFAULT '{}'::jsonb,
  created_at        timestamptz NOT NULL DEFAULT now(),
  updated_at        timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT tenant_slug_format CHECK (slug ~ '^[a-z0-9](?:[a-z0-9-]{1,61}[a-z0-9])?$')
);

CREATE TABLE tenant_domain (
  id                  uuid PRIMARY KEY,
  tenant_id           uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  hostname            text NOT NULL UNIQUE,
  kind                text NOT NULL CHECK (kind IN ('SUBDOMAIN','CUSTOM')),
  is_primary          boolean NOT NULL DEFAULT false,
  verification_status text NOT NULL CHECK (verification_status IN ('PENDING','VERIFIED','FAILED')),
  verification_token  text,
  verified_at         timestamptz,
  created_at          timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT tenant_domain_lowercase CHECK (hostname = lower(hostname))
);
CREATE UNIQUE INDEX tenant_domain_one_primary ON tenant_domain(tenant_id) WHERE is_primary;
CREATE INDEX tenant_domain_tenant_idx ON tenant_domain(tenant_id);

CREATE TABLE platform_user (
  id            uuid PRIMARY KEY,
  email         text NOT NULL,
  password_hash text NOT NULL,
  active        boolean NOT NULL DEFAULT true,
  created_at    timestamptz NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX platform_user_email_idx ON platform_user(lower(email));
```

- [ ] **Step 2: Test de `SlugPolicy`**

```java
package cloud.aulasvirtuales.lms.tenancy.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.tenancy.TenancyProperties;
import java.util.List;
import org.junit.jupiter.api.Test;

class SlugPolicyTest {

    private final SlugPolicy policy = new SlugPolicy(new TenancyProperties(
            "aulasvirtuales.cloud", List.of("aulasvirtuales.cloud"), List.of("www", "api", "admin")));

    @Test
    void acceptsValidSlugAndBuildsHostname() {
        policy.validate("colegio-san-jose");
        assertThat(policy.hostnameFor("colegio-san-jose")).isEqualTo("colegio-san-jose.aulasvirtuales.cloud");
    }

    @Test
    void rejectsShortUppercaseReservedAndEdgeHyphens() {
        for (String bad : List.of("ab", "Colegio", "-abc", "abc-", "a_b", "www", "api", "a".repeat(64))) {
            assertThatThrownBy(() -> policy.validate(bad))
                    .as(bad)
                    .isInstanceOf(DomainException.class);
        }
    }
}
```

- [ ] **Step 3: Ejecutar y ver fallo**

Run: `cd backend && ./mvnw -q test -Dtest=SlugPolicyTest`
Expected: FAIL de compilación.

- [ ] **Step 4: Implementar `TenancyProperties`, `TenantStatus`, `SlugPolicy`**

`TenancyProperties.java` (paquete `cloud.aulasvirtuales.lms.tenancy`):

```java
package cloud.aulasvirtuales.lms.tenancy;

import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("app.tenancy")
public record TenancyProperties(String baseDomain, List<String> platformHosts, List<String> reservedSlugs) {
    public boolean isPlatformHost(String host) {
        return platformHosts.contains(host);
    }
}
```

`TenantStatus.java`:

```java
package cloud.aulasvirtuales.lms.tenancy;

public enum TenantStatus { PENDING, ACTIVE, SUSPENDED }
```

`SlugPolicy.java`:

```java
package cloud.aulasvirtuales.lms.tenancy.internal;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.tenancy.TenancyProperties;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

@Component
public class SlugPolicy {
    private static final Pattern SLUG = Pattern.compile("^[a-z0-9](?:[a-z0-9-]{1,61}[a-z0-9])?$");
    private final TenancyProperties props;

    public SlugPolicy(TenancyProperties props) {
        this.props = props;
    }

    public void validate(String slug) {
        if (slug == null || slug.length() < 3 || !SLUG.matcher(slug).matches() || props.reservedSlugs().contains(slug)) {
            throw new DomainException(ErrorCode.SLUG_INVALID, String.valueOf(slug));
        }
    }

    public String hostnameFor(String slug) {
        return slug + "." + props.baseDomain();
    }
}
```

- [ ] **Step 5: Entidades y repositorios**

`Tenant.java`:

```java
package cloud.aulasvirtuales.lms.tenancy.internal.domain;

import cloud.aulasvirtuales.lms.tenancy.TenantStatus;
import jakarta.persistence.*;
import java.time.Instant;
import java.util.*;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "tenant")
public class Tenant {

    @Id
    private UUID id;

    @Column(nullable = false, unique = true)
    private String slug;

    @Column(nullable = false)
    private String name;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private TenantStatus status;

    @Column(name = "default_locale", nullable = false)
    private String defaultLocale;

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "supported_locales", nullable = false, columnDefinition = "text[]")
    private List<String> supportedLocales = new ArrayList<>(List.of("es", "en"));

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(nullable = false, columnDefinition = "jsonb")
    private Map<String, Object> settings = new HashMap<>();

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt = Instant.now();

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt = Instant.now();

    protected Tenant() { }

    public Tenant(String slug, String name, String defaultLocale) {
        this.id = UUID.randomUUID();
        this.slug = slug;
        this.name = name;
        this.defaultLocale = defaultLocale;
        this.status = TenantStatus.ACTIVE;
        if (!supportedLocales.contains(defaultLocale)) supportedLocales.add(0, defaultLocale);
    }

    @PreUpdate
    void touch() { updatedAt = Instant.now(); }

    public UUID getId() { return id; }
    public String getSlug() { return slug; }
    public String getName() { return name; }
    public TenantStatus getStatus() { return status; }
    public String getDefaultLocale() { return defaultLocale; }
    public List<String> getSupportedLocales() { return supportedLocales; }
    public Map<String, Object> getSettings() { return settings; }
    public Instant getCreatedAt() { return createdAt; }

    public void rename(String name) { this.name = name; }
    public void setStatus(TenantStatus status) { this.status = status; }
    public void setDefaultLocale(String locale) { this.defaultLocale = locale; }
    public void setSupportedLocales(List<String> locales) { this.supportedLocales = new ArrayList<>(locales); }
    public void setSettings(Map<String, Object> settings) { this.settings = new HashMap<>(settings); }
}
```

`DomainKind.java` y `DomainVerificationStatus.java`:

```java
package cloud.aulasvirtuales.lms.tenancy.internal.domain;
public enum DomainKind { SUBDOMAIN, CUSTOM }
```

```java
package cloud.aulasvirtuales.lms.tenancy.internal.domain;
public enum DomainVerificationStatus { PENDING, VERIFIED, FAILED }
```

`TenantDomain.java`:

```java
package cloud.aulasvirtuales.lms.tenancy.internal.domain;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "tenant_domain")
public class TenantDomain {

    @Id
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "tenant_id")
    private Tenant tenant;

    @Column(nullable = false, unique = true)
    private String hostname;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private DomainKind kind;

    @Column(name = "is_primary", nullable = false)
    private boolean primary;

    @Enumerated(EnumType.STRING)
    @Column(name = "verification_status", nullable = false)
    private DomainVerificationStatus verificationStatus;

    @Column(name = "verification_token")
    private String verificationToken;

    @Column(name = "verified_at")
    private Instant verifiedAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt = Instant.now();

    protected TenantDomain() { }

    private TenantDomain(Tenant tenant, String hostname, DomainKind kind) {
        this.id = UUID.randomUUID();
        this.tenant = tenant;
        this.hostname = hostname.toLowerCase();
        this.kind = kind;
    }

    public static TenantDomain subdomain(Tenant tenant, String hostname) {
        TenantDomain d = new TenantDomain(tenant, hostname, DomainKind.SUBDOMAIN);
        d.verificationStatus = DomainVerificationStatus.VERIFIED;
        d.verifiedAt = Instant.now();
        d.primary = true;
        return d;
    }

    public static TenantDomain custom(Tenant tenant, String hostname, String token) {
        TenantDomain d = new TenantDomain(tenant, hostname, DomainKind.CUSTOM);
        d.verificationStatus = DomainVerificationStatus.PENDING;
        d.verificationToken = token;
        return d;
    }

    public void markVerified() {
        this.verificationStatus = DomainVerificationStatus.VERIFIED;
        this.verifiedAt = Instant.now();
    }

    public void markFailed() { this.verificationStatus = DomainVerificationStatus.FAILED; }
    public void setPrimary(boolean primary) { this.primary = primary; }

    public UUID getId() { return id; }
    public Tenant getTenant() { return tenant; }
    public String getHostname() { return hostname; }
    public DomainKind getKind() { return kind; }
    public boolean isPrimary() { return primary; }
    public DomainVerificationStatus getVerificationStatus() { return verificationStatus; }
    public String getVerificationToken() { return verificationToken; }
    public Instant getVerifiedAt() { return verifiedAt; }
    public boolean isVerified() { return verificationStatus == DomainVerificationStatus.VERIFIED; }
}
```

`TenantRepository.java` y `TenantDomainRepository.java`:

```java
package cloud.aulasvirtuales.lms.tenancy.internal.repo;

import cloud.aulasvirtuales.lms.tenancy.internal.domain.Tenant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface TenantRepository extends JpaRepository<Tenant, UUID> {
    Optional<Tenant> findBySlug(String slug);
    boolean existsBySlug(String slug);
}
```

```java
package cloud.aulasvirtuales.lms.tenancy.internal.repo;

import cloud.aulasvirtuales.lms.tenancy.internal.domain.TenantDomain;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface TenantDomainRepository extends JpaRepository<TenantDomain, UUID> {
    Optional<TenantDomain> findByHostname(String hostname);
    boolean existsByHostname(String hostname);
    List<TenantDomain> findByTenantIdOrderByCreatedAt(UUID tenantId);
}
```

`PlatformUser.java` y `PlatformUserRepository.java` (módulo `platform`):

```java
package cloud.aulasvirtuales.lms.platform.internal;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "platform_user")
public class PlatformUser {
    @Id private UUID id;
    @Column(nullable = false) private String email;
    @Column(name = "password_hash", nullable = false) private String passwordHash;
    @Column(nullable = false) private boolean active = true;
    @Column(name = "created_at", nullable = false, updatable = false) private Instant createdAt = Instant.now();

    protected PlatformUser() { }

    public PlatformUser(String email, String passwordHash) {
        this.id = UUID.randomUUID();
        this.email = email;
        this.passwordHash = passwordHash;
    }

    public UUID getId() { return id; }
    public String getEmail() { return email; }
    public String getPasswordHash() { return passwordHash; }
    public boolean isActive() { return active; }
    public void setPasswordHash(String hash) { this.passwordHash = hash; }
}
```

```java
package cloud.aulasvirtuales.lms.platform.internal;

import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface PlatformUserRepository extends JpaRepository<PlatformUser, UUID> {
    Optional<PlatformUser> findByEmailIgnoreCase(String email);
}
```

- [ ] **Step 6: Test de repositorio (migración + mapeo)**

`backend/src/test/java/cloud/aulasvirtuales/lms/tenancy/internal/TenantRepositoryTest.java`:

```java
package cloud.aulasvirtuales.lms.tenancy.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.tenancy.internal.domain.Tenant;
import cloud.aulasvirtuales.lms.tenancy.internal.domain.TenantDomain;
import cloud.aulasvirtuales.lms.tenancy.internal.repo.TenantDomainRepository;
import cloud.aulasvirtuales.lms.tenancy.internal.repo.TenantRepository;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.support.TransactionTemplate;

class TenantRepositoryTest extends AbstractIntegrationTest {

    @Autowired TenantRepository tenants;
    @Autowired TenantDomainRepository domains;
    @Autowired TransactionTemplate tx;

    @Test
    void persistsTenantWithJsonSettingsAndDomains() {
        String slug = "repo-" + System.nanoTime() % 100000;
        Tenant t = tx.execute(s -> {
            Tenant tenant = new Tenant(slug, "Colegio Demo", "es");
            tenant.setSettings(Map.of("lockout", Map.of("threshold", 3)));
            tenants.save(tenant);
            domains.save(TenantDomain.subdomain(tenant, slug + ".aulasvirtuales.cloud"));
            domains.save(TenantDomain.custom(tenant, slug + ".example.edu", "tok123"));
            return tenant;
        });
        Tenant loaded = tenants.findBySlug(slug).orElseThrow();
        assertThat(loaded.getSettings()).containsKey("lockout");
        assertThat(loaded.getSupportedLocales()).containsExactly("es", "en");
        assertThat(domains.findByTenantIdOrderByCreatedAt(t.getId())).hasSize(2);
        assertThat(domains.findByHostname(slug + ".example.edu").orElseThrow().isVerified()).isFalse();
    }

    @Test
    void secondPrimaryDomainForSameTenantIsRejectedByDb() {
        String slug = "prim-" + System.nanoTime() % 100000;
        assertThatThrownBy(() -> tx.executeWithoutResult(s -> {
            Tenant tenant = tenants.save(new Tenant(slug, "Dos primarios", "es"));
            domains.save(TenantDomain.subdomain(tenant, slug + ".aulasvirtuales.cloud"));
            domains.save(TenantDomain.subdomain(tenant, slug + "-b.aulasvirtuales.cloud"));
            domains.flush();
        })).isInstanceOf(DataIntegrityViolationException.class);
    }
}
```

- [ ] **Step 7: Ejecutar tests**

Run: `cd backend && ./mvnw -q test -Dtest='SlugPolicyTest,TenantRepositoryTest,ModularityTest'`
Expected: PASS. Si `supported_locales` falla al mapear `text[]`, cambia a `@Array` de Hibernate 7 (`org.hibernate.annotations.Array`) o a `String[]`; el test exige que `containsExactly("es","en")` siga pasando.

- [ ] **Step 8: Commit**

```bash
git add backend
git commit -m "feat(tenancy): esquema global V1, entidades Tenant/TenantDomain/PlatformUser y política de slug

Co-Authored-By: Claude Fable 5.1 <noreply@anthropic.com>"
```

---

### Task 4: Resolución de tenant por host, multi-tenancy Hibernate + RLS, tabla `app_user` y locale por tenant

**Files:**
- Create: `backend/src/main/resources/db/migration/V2__identity.sql`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/tenancy/TenantInfo.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/tenancy/TenantLookup.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/tenancy/internal/resolve/HostNormalizer.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/tenancy/internal/resolve/TenantResolver.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/tenancy/internal/resolve/TenantContextFilter.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/tenancy/internal/resolve/TenantLocaleResolver.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/tenancy/internal/hibernate/HibernateTenantResolver.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/tenancy/internal/hibernate/TenantConnectionProvider.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/identity/internal/domain/AppUser.java`, `UserStatus.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/identity/internal/repo/AppUserRepository.java`
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/tenancy/internal/resolve/HostNormalizerTest.java`
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/tenancy/internal/resolve/TenantResolutionTest.java`
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/tenancy/internal/hibernate/RowLevelSecurityTest.java`

**Interfaces:**
- Consumes: `TenantContext`, `TenantRepository`, `TenantDomainRepository`, `TenancyProperties`, `DomainException`.
- Produces:
  - `TenantInfo(UUID id, String slug, String name, TenantStatus status, String defaultLocale, List<String> supportedLocales, Map<String,Object> settings, String primaryHostname)`.
  - `TenantLookup` (API pública de `tenancy`): `Optional<TenantInfo> current()`, `TenantInfo require()`, `Optional<TenantInfo> byId(UUID)`, `Optional<UUID> resolveHost(String host)`.
  - `HostNormalizer.normalize(String rawHost) : String`.
  - `TenantContextFilter`: `OncePerRequestFilter` registrado con `@Order(Ordered.HIGHEST_PRECEDENCE + 10)`; fija `TenantContext` y `MDC("tenant")`, responde 404 problem si el host es desconocido.
  - `AppUser` entidad (`@TenantId`): `UUID id`, `String username`, `String email`, `String passwordHash`, `String authMethod`, `UserStatus status`, `String displayName`, `String locale`, `String timezone`, `int failedLoginCount`, `Instant lastFailedLoginAt`, `Instant lockedUntil`, `Instant lastLoginAt`; constructor `AppUser(String username, String email, String displayName, String locale)`.
  - `AppUserRepository`: `Optional<AppUser> findByEmailIgnoreCase(String)`, `Optional<AppUser> findByUsername(String)`, `Page<AppUser> findAll(Pageable)`, `boolean existsByEmailIgnoreCase(String)`, `boolean existsByUsername(String)`.

- [ ] **Step 1: Migración V2 (identidad) con RLS**

`backend/src/main/resources/db/migration/V2__identity.sql`:

```sql
CREATE TABLE app_user (
  id                   uuid PRIMARY KEY,
  tenant_id            uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  username             text NOT NULL,
  email                text NOT NULL,
  password_hash        text,
  auth_method          text NOT NULL DEFAULT 'LOCAL',
  status               text NOT NULL CHECK (status IN ('PENDING','ACTIVE','SUSPENDED')),
  display_name         text NOT NULL,
  locale               text NOT NULL DEFAULT 'es',
  timezone             text NOT NULL DEFAULT 'UTC',
  failed_login_count   int  NOT NULL DEFAULT 0,
  last_failed_login_at timestamptz,
  locked_until         timestamptz,
  last_login_at        timestamptz,
  created_at           timestamptz NOT NULL DEFAULT now(),
  updated_at           timestamptz NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX app_user_tenant_email_idx ON app_user(tenant_id, lower(email));
CREATE UNIQUE INDEX app_user_tenant_username_idx ON app_user(tenant_id, username);
ALTER TABLE app_user ENABLE ROW LEVEL SECURITY;
ALTER TABLE app_user FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON app_user
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

CREATE TABLE refresh_token (
  id          uuid PRIMARY KEY,
  tenant_id   uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  user_id     uuid NOT NULL REFERENCES app_user(id) ON DELETE CASCADE,
  token_hash  text NOT NULL UNIQUE,
  family_id   uuid NOT NULL,
  expires_at  timestamptz NOT NULL,
  revoked_at  timestamptz,
  replaced_by uuid,
  user_agent  text,
  ip          text,
  created_at  timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX refresh_token_user_idx ON refresh_token(user_id);
CREATE INDEX refresh_token_family_idx ON refresh_token(family_id);
ALTER TABLE refresh_token ENABLE ROW LEVEL SECURITY;
ALTER TABLE refresh_token FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON refresh_token
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

CREATE TABLE password_reset_token (
  id         uuid PRIMARY KEY,
  tenant_id  uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  user_id    uuid NOT NULL REFERENCES app_user(id) ON DELETE CASCADE,
  token_hash text NOT NULL UNIQUE,
  expires_at timestamptz NOT NULL,
  used_at    timestamptz,
  created_at timestamptz NOT NULL DEFAULT now()
);
ALTER TABLE password_reset_token ENABLE ROW LEVEL SECURITY;
ALTER TABLE password_reset_token FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON password_reset_token
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

CREATE TABLE tenant_auth_method (
  id          uuid PRIMARY KEY,
  tenant_id   uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  method_code text NOT NULL,
  enabled     boolean NOT NULL DEFAULT true,
  position    int NOT NULL DEFAULT 0,
  config      jsonb NOT NULL DEFAULT '{}'::jsonb,
  UNIQUE (tenant_id, method_code)
);
ALTER TABLE tenant_auth_method ENABLE ROW LEVEL SECURITY;
ALTER TABLE tenant_auth_method FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON tenant_auth_method
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());
```

- [ ] **Step 2: Test de `HostNormalizer` (incluye Review Focus 1)**

```java
package cloud.aulasvirtuales.lms.tenancy.internal.resolve;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class HostNormalizerTest {
    @Test
    void lowercasesStripsPortAndTrailingDot() {
        assertThat(HostNormalizer.normalize("Demo.AulasVirtuales.cloud:8443")).isEqualTo("demo.aulasvirtuales.cloud");
        assertThat(HostNormalizer.normalize("demo.aulasvirtuales.cloud.")).isEqualTo("demo.aulasvirtuales.cloud");
        assertThat(HostNormalizer.normalize(" localhost:8080 ")).isEqualTo("localhost");
        assertThat(HostNormalizer.normalize("[::1]:8080")).isEqualTo("::1");
    }

    @Test
    void nullOrBlankBecomesEmpty() {
        assertThat(HostNormalizer.normalize(null)).isEmpty();
        assertThat(HostNormalizer.normalize("  ")).isEmpty();
    }
}
```

- [ ] **Step 3: Ejecutar y ver fallo**

Run: `cd backend && ./mvnw -q test -Dtest=HostNormalizerTest`
Expected: FAIL de compilación.

- [ ] **Step 4: Implementar `HostNormalizer`**

```java
package cloud.aulasvirtuales.lms.tenancy.internal.resolve;

public final class HostNormalizer {
    private HostNormalizer() { }

    public static String normalize(String rawHost) {
        if (rawHost == null) return "";
        String h = rawHost.trim().toLowerCase();
        if (h.startsWith("[")) {                       // IPv6 literal
            int end = h.indexOf(']');
            return end > 0 ? h.substring(1, end) : "";
        }
        int colon = h.indexOf(':');
        if (colon >= 0) h = h.substring(0, colon);
        while (h.endsWith(".")) h = h.substring(0, h.length() - 1);
        return h;
    }
}
```

- [ ] **Step 5: `TenantInfo`, `TenantLookup`, `TenantResolver`, filtro y `LocaleResolver`**

`TenantInfo.java` (paquete `tenancy`):

```java
package cloud.aulasvirtuales.lms.tenancy;

import java.util.List;
import java.util.Map;
import java.util.UUID;

public record TenantInfo(UUID id, String slug, String name, TenantStatus status, String defaultLocale,
                         List<String> supportedLocales, Map<String, Object> settings, String primaryHostname) {
}
```

`TenantLookup.java` (paquete `tenancy`, interfaz pública):

```java
package cloud.aulasvirtuales.lms.tenancy;

import java.util.Optional;
import java.util.UUID;

public interface TenantLookup {
    Optional<TenantInfo> current();
    TenantInfo require();
    Optional<TenantInfo> byId(UUID tenantId);
    /** Devuelve el tenant cuyo dominio VERIFIED coincide con el host normalizado; vacío si es host de plataforma o desconocido. */
    Optional<UUID> resolveHost(String normalizedHost);
    boolean isPlatformHost(String normalizedHost);
}
```

`TenantResolver.java` (implementa `TenantLookup`; caché Caffeine 60 s positiva y negativa):

```java
package cloud.aulasvirtuales.lms.tenancy.internal.resolve;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.tenancy.TenancyProperties;
import cloud.aulasvirtuales.lms.tenancy.TenantInfo;
import cloud.aulasvirtuales.lms.tenancy.TenantLookup;
import cloud.aulasvirtuales.lms.tenancy.TenantStatus;
import cloud.aulasvirtuales.lms.tenancy.internal.domain.Tenant;
import cloud.aulasvirtuales.lms.tenancy.internal.domain.TenantDomain;
import cloud.aulasvirtuales.lms.tenancy.internal.repo.TenantDomainRepository;
import cloud.aulasvirtuales.lms.tenancy.internal.repo.TenantRepository;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
public class TenantResolver implements TenantLookup {

    private final TenantRepository tenants;
    private final TenantDomainRepository domains;
    private final TenancyProperties props;
    /** host → tenantId; se guarda TenantContext.PLATFORM como "no existe" para cachear negativos. */
    private final Cache<String, UUID> hostCache = Caffeine.newBuilder()
            .expireAfterWrite(Duration.ofSeconds(60)).maximumSize(50_000).build();
    private final Cache<UUID, TenantInfo> infoCache = Caffeine.newBuilder()
            .expireAfterWrite(Duration.ofSeconds(60)).maximumSize(10_000).build();

    public TenantResolver(TenantRepository tenants, TenantDomainRepository domains, TenancyProperties props) {
        this.tenants = tenants;
        this.domains = domains;
        this.props = props;
    }

    @Override
    public boolean isPlatformHost(String host) {
        return props.isPlatformHost(host);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<UUID> resolveHost(String host) {
        if (host.isEmpty() || isPlatformHost(host)) return Optional.empty();
        UUID id = hostCache.get(host, h -> domains.findByHostname(h)
                .filter(TenantDomain::isVerified)
                .filter(d -> d.getTenant().getStatus() != TenantStatus.SUSPENDED)
                .map(d -> d.getTenant().getId())
                .orElse(TenantContext.PLATFORM));
        return TenantContext.PLATFORM.equals(id) ? Optional.empty() : Optional.of(id);
    }

    @Override
    public Optional<TenantInfo> current() {
        return TenantContext.current().filter(id -> !TenantContext.PLATFORM.equals(id)).flatMap(this::byId);
    }

    @Override
    public TenantInfo require() {
        return current().orElseThrow(() -> new DomainException(ErrorCode.TENANT_REQUIRED));
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<TenantInfo> byId(UUID tenantId) {
        TenantInfo cached = infoCache.getIfPresent(tenantId);
        if (cached != null) return Optional.of(cached);
        Optional<TenantInfo> loaded = tenants.findById(tenantId).map(this::toInfo);
        loaded.ifPresent(i -> infoCache.put(tenantId, i));
        return loaded;
    }

    public void evict(UUID tenantId) {
        infoCache.invalidate(tenantId);
        hostCache.invalidateAll();
    }

    private TenantInfo toInfo(Tenant t) {
        String primary = domains.findByTenantIdOrderByCreatedAt(t.getId()).stream()
                .filter(TenantDomain::isPrimary).map(TenantDomain::getHostname).findFirst()
                .orElse(t.getSlug() + "." + props.baseDomain());
        return new TenantInfo(t.getId(), t.getSlug(), t.getName(), t.getStatus(), t.getDefaultLocale(),
                List.copyOf(t.getSupportedLocales()), Map.copyOf(t.getSettings()), primary);
    }
}
```

`TenantContextFilter.java`:

```java
package cloud.aulasvirtuales.lms.tenancy.internal.resolve;

import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.error.ProblemAdvice;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.tenancy.TenantLookup;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class TenantContextFilter extends OncePerRequestFilter {

    private final TenantLookup lookup;
    private final ProblemAdvice problems;

    public TenantContextFilter(TenantLookup lookup, ProblemAdvice problems) {
        this.lookup = lookup;
        this.problems = problems;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String p = request.getRequestURI();
        return p.startsWith("/actuator") || p.startsWith("/internal/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String host = HostNormalizer.normalize(request.getServerName());
        try {
            if (lookup.isPlatformHost(host)) {
                TenantContext.set(TenantContext.PLATFORM);
                MDC.put("tenant", "platform");
            } else {
                Optional<UUID> tenantId = lookup.resolveHost(host);
                if (tenantId.isEmpty()) {
                    problems.write(response, problems.problem(ErrorCode.TENANT_NOT_FOUND, host));
                    return;
                }
                TenantContext.set(tenantId.get());
                MDC.put("tenant", tenantId.get().toString());
            }
            chain.doFilter(request, response);
        } finally {
            TenantContext.clear();
            MDC.remove("tenant");
        }
    }
}
```

`TenantLocaleResolver.java` (sustituye al `AcceptHeaderLocaleResolver` de la Tarea 2; el claim del JWT se añade en la Tarea 8 vía `AuthenticatedPrincipal.find()`):

```java
package cloud.aulasvirtuales.lms.tenancy.internal.resolve;

import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import cloud.aulasvirtuales.lms.tenancy.TenantLookup;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.List;
import java.util.Locale;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.LocaleResolver;

@Component("localeResolver")
public class TenantLocaleResolver implements LocaleResolver {

    private static final List<String> PLATFORM_LOCALES = List.of("es", "en");
    private final TenantLookup lookup;

    public TenantLocaleResolver(TenantLookup lookup) {
        this.lookup = lookup;
    }

    @Override
    public Locale resolveLocale(HttpServletRequest request) {
        List<String> supported = lookup.current().map(t -> t.supportedLocales()).orElse(PLATFORM_LOCALES);
        String fallback = lookup.current().map(t -> t.defaultLocale()).orElse("es");

        String fromPrincipal = AuthenticatedPrincipal.find().map(AuthenticatedPrincipal::locale).orElse(null);
        if (fromPrincipal != null && supported.contains(fromPrincipal)) return Locale.forLanguageTag(fromPrincipal);

        if (request.getHeader("Accept-Language") != null) {
            for (Locale.LanguageRange range : Locale.LanguageRange.parse(request.getHeader("Accept-Language"))) {
                String lang = Locale.forLanguageTag(range.getRange()).getLanguage();
                if (supported.contains(lang)) return Locale.forLanguageTag(lang);
            }
        }
        return Locale.forLanguageTag(fallback);
    }

    @Override
    public void setLocale(HttpServletRequest request, HttpServletResponse response, Locale locale) {
        throw new UnsupportedOperationException("Locale is derived from user, header and tenant");
    }
}
```

Boot solo registra su `AcceptHeaderLocaleResolver` si no existe un bean llamado `localeResolver`; el nuestro lo sustituye.

- [ ] **Step 6: Multi-tenancy Hibernate**

`HibernateTenantResolver.java`:

```java
package cloud.aulasvirtuales.lms.tenancy.internal.hibernate;

import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.util.UUID;
import org.hibernate.context.spi.CurrentTenantIdentifierResolver;
import org.springframework.stereotype.Component;

@Component
public class HibernateTenantResolver implements CurrentTenantIdentifierResolver<UUID> {

    @Override
    public UUID resolveCurrentTenantIdentifier() {
        return TenantContext.currentOrPlatform();
    }

    @Override
    public boolean validateExistingCurrentSessions() {
        return false;
    }

    @Override
    public boolean isRoot(UUID tenantId) {
        return false;   // nadie salta el filtro @TenantId; el acceso cruzado se hace con TenantContext.runAs
    }
}
```

`TenantConnectionProvider.java`:

```java
package cloud.aulasvirtuales.lms.tenancy.internal.hibernate;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.UUID;
import javax.sql.DataSource;
import org.hibernate.engine.jdbc.connections.spi.MultiTenantConnectionProvider;
import org.springframework.stereotype.Component;

@Component
public class TenantConnectionProvider implements MultiTenantConnectionProvider<UUID> {

    private static final String SET = "SELECT set_config('app.tenant_id', ?, false)";
    private final DataSource dataSource;

    public TenantConnectionProvider(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    @Override
    public Connection getAnyConnection() throws SQLException {
        return dataSource.getConnection();
    }

    @Override
    public void releaseAnyConnection(Connection connection) throws SQLException {
        connection.close();
    }

    @Override
    public Connection getConnection(UUID tenantId) throws SQLException {
        Connection c = dataSource.getConnection();
        try (PreparedStatement ps = c.prepareStatement(SET)) {
            ps.setString(1, tenantId.toString());
            ps.execute();
        } catch (SQLException e) {
            c.close();
            throw e;
        }
        return c;
    }

    @Override
    public void releaseConnection(UUID tenantId, Connection connection) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(SET)) {
            ps.setString(1, "");
            ps.execute();
        } finally {
            connection.close();
        }
    }

    @Override
    public boolean supportsAggressiveRelease() {
        return false;
    }

    @Override
    public boolean isUnwrappableAs(Class<?> unwrapType) {
        return false;
    }

    @Override
    public <T> T unwrap(Class<T> unwrapType) {
        throw new UnsupportedOperationException();
    }
}
```

Spring Boot detecta ambos beans y configura `hibernate.multi_tenant_connection_provider` y `hibernate.tenant_identifier_resolver`. Verifica en el log de arranque que no aparece `ddl-auto` activo (con multi-tenancy Hibernate no puede generar esquema; Flyway lo hace).

- [ ] **Step 7: Entidad `AppUser` y repositorio**

`UserStatus.java`:

```java
package cloud.aulasvirtuales.lms.identity.internal.domain;
public enum UserStatus { PENDING, ACTIVE, SUSPENDED }
```

`AppUser.java`:

```java
package cloud.aulasvirtuales.lms.identity.internal.domain;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.TenantId;

@Entity
@Table(name = "app_user")
public class AppUser {

    @Id private UUID id;
    @TenantId @Column(name = "tenant_id", nullable = false) private UUID tenantId;
    @Column(nullable = false) private String username;
    @Column(nullable = false) private String email;
    @Column(name = "password_hash") private String passwordHash;
    @Column(name = "auth_method", nullable = false) private String authMethod = "LOCAL";
    @Enumerated(EnumType.STRING) @Column(nullable = false) private UserStatus status = UserStatus.ACTIVE;
    @Column(name = "display_name", nullable = false) private String displayName;
    @Column(nullable = false) private String locale = "es";
    @Column(nullable = false) private String timezone = "UTC";
    @Column(name = "failed_login_count", nullable = false) private int failedLoginCount;
    @Column(name = "last_failed_login_at") private Instant lastFailedLoginAt;
    @Column(name = "locked_until") private Instant lockedUntil;
    @Column(name = "last_login_at") private Instant lastLoginAt;
    @Column(name = "created_at", nullable = false, updatable = false) private Instant createdAt = Instant.now();
    @Column(name = "updated_at", nullable = false) private Instant updatedAt = Instant.now();

    protected AppUser() { }

    public AppUser(String username, String email, String displayName, String locale) {
        this.id = UUID.randomUUID();
        this.username = username;
        this.email = email;
        this.displayName = displayName;
        if (locale != null) this.locale = locale;
    }

    @PreUpdate void touch() { updatedAt = Instant.now(); }

    public UUID getId() { return id; }
    public UUID getTenantId() { return tenantId; }
    public String getUsername() { return username; }
    public String getEmail() { return email; }
    public String getPasswordHash() { return passwordHash; }
    public String getAuthMethod() { return authMethod; }
    public UserStatus getStatus() { return status; }
    public String getDisplayName() { return displayName; }
    public String getLocale() { return locale; }
    public String getTimezone() { return timezone; }
    public int getFailedLoginCount() { return failedLoginCount; }
    public Instant getLastFailedLoginAt() { return lastFailedLoginAt; }
    public Instant getLockedUntil() { return lockedUntil; }
    public Instant getLastLoginAt() { return lastLoginAt; }
    public Instant getCreatedAt() { return createdAt; }

    public void setPasswordHash(String hash) { this.passwordHash = hash; }
    public void setStatus(UserStatus status) { this.status = status; }
    public void setDisplayName(String displayName) { this.displayName = displayName; }
    public void setLocale(String locale) { this.locale = locale; }
    public void setTimezone(String timezone) { this.timezone = timezone; }
    public void setEmail(String email) { this.email = email; }

    public boolean isLocked(Instant now) { return lockedUntil != null && lockedUntil.isAfter(now); }

    public void recordFailedLogin(Instant now, int threshold, java.time.Duration window, java.time.Duration lockDuration) {
        if (lastFailedLoginAt == null || lastFailedLoginAt.plus(window).isBefore(now)) failedLoginCount = 0;
        failedLoginCount++;
        lastFailedLoginAt = now;
        if (threshold > 0 && failedLoginCount >= threshold) lockedUntil = now.plus(lockDuration);
    }

    public void recordSuccessfulLogin(Instant now) {
        failedLoginCount = 0;
        lastFailedLoginAt = null;
        lockedUntil = null;
        lastLoginAt = now;
    }
}
```

`AppUserRepository.java`:

```java
package cloud.aulasvirtuales.lms.identity.internal.repo;

import cloud.aulasvirtuales.lms.identity.internal.domain.AppUser;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface AppUserRepository extends JpaRepository<AppUser, UUID> {
    Optional<AppUser> findByEmailIgnoreCase(String email);
    Optional<AppUser> findByUsername(String username);
    boolean existsByEmailIgnoreCase(String email);
    boolean existsByUsername(String username);
}
```

- [ ] **Step 8: Test de aislamiento RLS + `@TenantId`**

`backend/src/test/java/cloud/aulasvirtuales/lms/tenancy/internal/hibernate/RowLevelSecurityTest.java`:

```java
package cloud.aulasvirtuales.lms.tenancy.internal.hibernate;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.identity.internal.domain.AppUser;
import cloud.aulasvirtuales.lms.identity.internal.repo.AppUserRepository;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.tenancy.internal.domain.Tenant;
import cloud.aulasvirtuales.lms.tenancy.internal.repo.TenantRepository;
import jakarta.persistence.EntityManager;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

class RowLevelSecurityTest extends AbstractIntegrationTest {

    @Autowired TenantRepository tenants;
    @Autowired AppUserRepository users;
    @Autowired TransactionTemplate tx;
    @Autowired JdbcClient jdbc;
    @Autowired EntityManager em;

    UUID tenantA;
    UUID tenantB;

    @BeforeEach
    void setUp() {
        String n = String.valueOf(System.nanoTime() % 1_000_000);
        tenantA = tx.execute(s -> tenants.save(new Tenant("rls-a-" + n, "A", "es")).getId());
        tenantB = tx.execute(s -> tenants.save(new Tenant("rls-b-" + n, "B", "es")).getId());
        TenantContext.runAs(tenantA, () -> tx.executeWithoutResult(s ->
                users.save(new AppUser("ana", "ana@a.test", "Ana", "es"))));
        TenantContext.runAs(tenantB, () -> tx.executeWithoutResult(s ->
                users.save(new AppUser("bruno", "bruno@b.test", "Bruno", "es"))));
    }

    @AfterEach
    void clear() { TenantContext.clear(); }

    @Test
    void hibernateFillsTenantIdAndFiltersByTenant() {
        var inA = TenantContext.runAs(tenantA, () -> tx.execute(s -> users.findAll()));
        assertThat(inA).extracting(AppUser::getUsername).containsExactly("ana");
        assertThat(inA.get(0).getTenantId()).isEqualTo(tenantA);

        var inB = TenantContext.runAs(tenantB, () -> tx.execute(s -> users.findAll()));
        assertThat(inB).extracting(AppUser::getUsername).containsExactly("bruno");
    }

    @Test
    void platformContextSeesNoTenantRows() {
        var none = tx.execute(s -> users.findAll());
        assertThat(none).isEmpty();
    }

    @Test
    void rlsBlocksNativeQueryThatBypassesHibernateFilter() {
        // Native query por el EntityManager: Hibernate ha fijado app.tenant_id = A → RLS deja ver sólo A aunque no haya WHERE.
        Long countViaEm = TenantContext.runAs(tenantA, () -> tx.execute(s ->
                ((Number) em.createNativeQuery("SELECT count(*) FROM app_user").getSingleResult()).longValue()));
        assertThat(countViaEm).isEqualTo(1L);
        // JdbcClient usa otra conexión sin app.tenant_id → RLS no deja ver nada (regla: tablas de tenant sólo por JPA).
        Long countViaJdbc = jdbc.sql("SELECT count(*) FROM app_user").query(Long.class).single();
        assertThat(countViaJdbc).isZero();
    }

    @Test
    void writingRowOfAnotherTenantIsRejectedByRls() {
        int updated = TenantContext.runAs(tenantA, () -> tx.execute(s ->
                em.createNativeQuery("UPDATE app_user SET display_name = 'hack' WHERE username = 'bruno'").executeUpdate()));
        assertThat(updated).isZero();
    }
}
```

- [ ] **Step 9: Test de resolución por host (filtro + 404)**

`backend/src/test/java/cloud/aulasvirtuales/lms/tenancy/internal/resolve/TenantResolutionTest.java`:

```java
package cloud.aulasvirtuales.lms.tenancy.internal.resolve;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.tenancy.internal.domain.Tenant;
import cloud.aulasvirtuales.lms.tenancy.internal.domain.TenantDomain;
import cloud.aulasvirtuales.lms.tenancy.internal.repo.TenantDomainRepository;
import cloud.aulasvirtuales.lms.tenancy.internal.repo.TenantRepository;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.transaction.support.TransactionTemplate;

class TenantResolutionTest extends AbstractIntegrationTest {

    @Autowired MockMvcTester mvc;
    @Autowired TenantRepository tenants;
    @Autowired TenantDomainRepository domains;
    @Autowired TransactionTemplate tx;

    UUID tenantId;
    String slug;

    @BeforeEach
    void seed() {
        slug = "res-" + System.nanoTime() % 1_000_000;
        tenantId = tx.execute(s -> {
            Tenant t = tenants.save(new Tenant(slug, "Res", "es"));
            domains.save(TenantDomain.subdomain(t, slug + ".aulasvirtuales.cloud"));
            domains.save(TenantDomain.custom(t, slug + ".pending.edu", "tok"));
            return t.getId();
        });
    }

    @Test
    void subdomainResolvesTenantEvenWithPortAndUppercase() {
        assertThat(mvc.get().uri("/api/public/probe/whoami").header("Host", slug.toUpperCase() + ".AulasVirtuales.cloud:8443"))
                .hasStatusOk().hasBodyTextEqualTo(tenantId.toString());
    }

    @Test
    void platformHostIsPlatformContext() {
        assertThat(mvc.get().uri("/api/public/probe/whoami").header("Host", "aulasvirtuales.cloud"))
                .hasStatusOk().hasBodyTextEqualTo(TenantContext.PLATFORM.toString());
    }

    @Test
    void unknownAndUnverifiedHostsAre404Problem() {
        assertThat(mvc.get().uri("/api/public/probe/whoami").header("Host", "nadie.aulasvirtuales.cloud"))
                .hasStatus(404).bodyJson().extractingPath("$.code").isEqualTo("TENANT_NOT_FOUND");
        assertThat(mvc.get().uri("/api/public/probe/whoami").header("Host", slug + ".pending.edu"))
                .hasStatus(404);
    }

    @Test
    void actuatorIsReachableWithoutTenant() {
        assertThat(mvc.get().uri("/actuator/health/liveness").header("Host", "10.0.0.5")).hasStatusOk();
    }
}
```

- [ ] **Step 10: Ejecutar tests**

Run: `cd backend && ./mvnw -q test -Dtest='HostNormalizerTest,RowLevelSecurityTest,TenantResolutionTest,ProblemAdviceTest,ModularityTest'`
Expected: PASS. Si `platformContextSeesNoTenantRows` falla con error de cast `uuid`, revisa que `app_current_tenant()` use `NULLIF(...,'')` y que `releaseConnection` fije `''`. Si `ModularityTest` falla por `identity → tenancy.internal`, confirma que `AppUser` no importa nada de `tenancy`.

- [ ] **Step 11: Commit**

```bash
git add backend
git commit -m "feat(tenancy): resolución por host, multi-tenancy Hibernate con RLS forzada y tabla app_user

Co-Authored-By: Claude Fable 5.1 <noreply@anthropic.com>"
```

---

### Task 5: Identidad — hash Argon2, política de contraseñas por tenant, bloqueo y `UserAccounts`

**Files:**
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/identity/UserAccount.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/identity/UserAccounts.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/identity/NewUser.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/shared/security/PasswordHasher.java` (en `shared`: lo usan `identity` y `platform`)
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/identity/internal/PasswordPolicy.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/identity/internal/SecurityPolicies.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/identity/internal/LoginAttemptService.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/identity/internal/UserAccountService.java`
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/identity/internal/PasswordPolicyTest.java`
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/identity/internal/UserAccountServiceTest.java`

**Interfaces:**
- Consumes: `AppUser`, `AppUserRepository` (Tarea 4), `TenantLookup.require().settings()` (Tarea 4), `Messages`.
- Produces (API pública de `identity`):
  - `UserAccount(UUID id, UUID tenantId, String username, String email, String displayName, UserStatusView status, String locale, String authMethod, boolean locked)` con `enum UserStatusView { PENDING, ACTIVE, SUSPENDED }`.
  - `NewUser(String username, String email, String displayName, String rawPassword, String locale)`.
  - `UserAccounts`: `UserAccount create(NewUser)`, `Optional<UserAccount> findByLogin(String emailOrUsername)`, `Optional<UserAccount> findById(UUID)`, `boolean verifyPassword(UUID userId, String raw)` (verifica y re-hashea si no es argon2), `void recordFailure(UUID userId)` (REQUIRES_NEW), `void recordSuccess(UUID userId)`, `void changePassword(UUID userId, String raw)` (valida política), `Page<UserAccount> list(Pageable)`, `UserAccount update(UUID id, String displayName, String locale, String timezone, UserStatusView status)`.
  - `PasswordHasher` (`shared.security`): `String hash(String raw)`, `boolean matches(String raw, String hash)`, `boolean needsRehash(String hash)`.
  - `PasswordPolicy.validate(String raw, PolicyRules rules)` lanza `DomainException(PASSWORD_POLICY, "<lista localizada>")`; `PolicyRules(int minLength, boolean requireDigit, boolean requireUpper, boolean requireSymbol)`.
  - `SecurityPolicies.passwordRules()` y `SecurityPolicies.lockoutRules()` leen `tenant.settings` con defaults; `LockoutRules(int threshold, Duration window, Duration duration)`.

- [ ] **Step 1: Test de `PasswordPolicy`**

```java
package cloud.aulasvirtuales.lms.identity.internal;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.i18n.Messages;
import java.util.Locale;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.context.support.ResourceBundleMessageSource;

class PasswordPolicyTest {

    @BeforeEach void spanish() { LocaleContextHolder.setLocale(Locale.forLanguageTag("es")); }
    @AfterEach void reset() { LocaleContextHolder.resetLocaleContext(); }

    private PasswordPolicy policy() {
        ResourceBundleMessageSource ms = new ResourceBundleMessageSource();
        ms.setBasename("messages");
        ms.setDefaultEncoding("UTF-8");
        ms.setDefaultLocale(Locale.forLanguageTag("es"));
        return new PasswordPolicy(new Messages(ms));
    }

    @Test
    void acceptsCompliantPassword() {
        assertThatCode(() -> policy().validate("Segura123", new PasswordPolicy.PolicyRules(8, true, true, false)))
                .doesNotThrowAnyException();
    }

    @Test
    void rejectsAndListsEveryBrokenRule() {
        assertThatThrownBy(() -> policy().validate("corta", new PasswordPolicy.PolicyRules(8, true, true, true)))
                .isInstanceOf(DomainException.class)
                .satisfies(ex -> {
                    Object[] args = ((DomainException) ex).args();
                    org.assertj.core.api.Assertions.assertThat(String.valueOf(args[0]))
                            .contains("8").contains("dígito").contains("mayúscula").contains("símbolo");
                });
    }
}
```

- [ ] **Step 2: Ejecutar y ver fallo**

Run: `cd backend && ./mvnw -q test -Dtest=PasswordPolicyTest`
Expected: FAIL de compilación.

- [ ] **Step 3: Implementar `PasswordPolicy`, `SecurityPolicies`, `PasswordHasher`**

`PasswordPolicy.java`:

```java
package cloud.aulasvirtuales.lms.identity.internal;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.i18n.Messages;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Component;

@Component
public class PasswordPolicy {

    public record PolicyRules(int minLength, boolean requireDigit, boolean requireUpper, boolean requireSymbol) {
        public static final PolicyRules DEFAULT = new PolicyRules(8, true, false, false);
    }

    private final Messages messages;

    public PasswordPolicy(Messages messages) {
        this.messages = messages;
    }

    public void validate(String raw, PolicyRules rules) {
        List<String> broken = new ArrayList<>();
        String pwd = raw == null ? "" : raw;
        if (pwd.length() < rules.minLength()) broken.add(messages.get("password.min-length", rules.minLength()));
        if (rules.requireDigit() && pwd.chars().noneMatch(Character::isDigit)) broken.add(messages.get("password.require-digit"));
        if (rules.requireUpper() && pwd.chars().noneMatch(Character::isUpperCase)) broken.add(messages.get("password.require-upper"));
        if (rules.requireSymbol() && pwd.chars().allMatch(Character::isLetterOrDigit)) broken.add(messages.get("password.require-symbol"));
        if (pwd.length() > 128) broken.add("≤ 128");
        if (!broken.isEmpty()) throw new DomainException(ErrorCode.PASSWORD_POLICY, String.join(", ", broken));
    }
}
```

`SecurityPolicies.java`:

```java
package cloud.aulasvirtuales.lms.identity.internal;

import cloud.aulasvirtuales.lms.tenancy.TenantLookup;
import java.time.Duration;
import java.util.Map;
import org.springframework.stereotype.Component;

@Component
public class SecurityPolicies {

    public record LockoutRules(int threshold, Duration window, Duration duration) {
        public static final LockoutRules DEFAULT = new LockoutRules(5, Duration.ofMinutes(30), Duration.ofMinutes(30));
    }

    private final TenantLookup tenants;

    public SecurityPolicies(TenantLookup tenants) {
        this.tenants = tenants;
    }

    public PasswordPolicy.PolicyRules passwordRules() {
        Map<String, Object> p = section("password");
        PasswordPolicy.PolicyRules d = PasswordPolicy.PolicyRules.DEFAULT;
        return new PasswordPolicy.PolicyRules(
                intOf(p, "minLength", d.minLength()),
                boolOf(p, "requireDigit", d.requireDigit()),
                boolOf(p, "requireUpper", d.requireUpper()),
                boolOf(p, "requireSymbol", d.requireSymbol()));
    }

    public LockoutRules lockoutRules() {
        Map<String, Object> l = section("lockout");
        LockoutRules d = LockoutRules.DEFAULT;
        return new LockoutRules(
                intOf(l, "threshold", d.threshold()),
                Duration.ofMinutes(intOf(l, "windowMinutes", (int) d.window().toMinutes())),
                Duration.ofMinutes(intOf(l, "durationMinutes", (int) d.duration().toMinutes())));
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> section(String name) {
        return tenants.current()
                .map(t -> t.settings().get(name))
                .filter(Map.class::isInstance)
                .map(o -> (Map<String, Object>) o)
                .orElse(Map.of());
    }

    private static int intOf(Map<String, Object> m, String k, int def) {
        return m.get(k) instanceof Number n ? n.intValue() : def;
    }

    private static boolean boolOf(Map<String, Object> m, String k, boolean def) {
        return m.get(k) instanceof Boolean b ? b : def;
    }
}
```

`PasswordHasher.java` (paquete `shared.security`):

```java
package cloud.aulasvirtuales.lms.shared.security;

import java.util.Map;
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.DelegatingPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

@Component
public class PasswordHasher {

    private final PasswordEncoder encoder;

    public PasswordHasher() {
        Argon2PasswordEncoder argon2 = Argon2PasswordEncoder.defaultsForSpringSecurity_v5_8();
        DelegatingPasswordEncoder delegating = new DelegatingPasswordEncoder("argon2",
                Map.of("argon2", argon2, "bcrypt", new BCryptPasswordEncoder()));
        delegating.setDefaultPasswordEncoderForMatches(argon2);
        this.encoder = delegating;
    }

    public String hash(String raw) { return encoder.encode(raw); }

    public boolean matches(String raw, String hash) { return hash != null && encoder.matches(raw, hash); }

    /** true si el hash no usa el algoritmo por defecto y conviene re-hashear tras un login correcto. */
    public boolean needsRehash(String hash) { return hash == null || !hash.startsWith("{argon2}"); }
}
```

- [ ] **Step 4: API pública `UserAccount`, `NewUser`, `UserAccounts`**

```java
package cloud.aulasvirtuales.lms.identity;

import java.util.UUID;

public record UserAccount(UUID id, UUID tenantId, String username, String email, String displayName,
                          UserStatusView status, String locale, String timezone, String authMethod, boolean locked) {
    public enum UserStatusView { PENDING, ACTIVE, SUSPENDED }
}
```

```java
package cloud.aulasvirtuales.lms.identity;

public record NewUser(String username, String email, String displayName, String rawPassword, String locale) { }
```

```java
package cloud.aulasvirtuales.lms.identity;

import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

public interface UserAccounts {
    UserAccount create(NewUser newUser);
    Optional<UserAccount> findByLogin(String emailOrUsername);
    Optional<UserAccount> findById(UUID id);
    Page<UserAccount> list(Pageable pageable);
    UserAccount update(UUID id, String displayName, String locale, String timezone, UserAccount.UserStatusView status);
    boolean verifyPassword(UUID userId, String rawPassword);
    void changePassword(UUID userId, String rawPassword);
    void recordFailure(UUID userId);
    void recordSuccess(UUID userId);
}
```

- [ ] **Step 5: Test de `UserAccountService` (bloqueo, política, re-hash)**

```java
package cloud.aulasvirtuales.lms.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.identity.NewUser;
import cloud.aulasvirtuales.lms.identity.UserAccount;
import cloud.aulasvirtuales.lms.identity.UserAccounts;
import cloud.aulasvirtuales.lms.identity.internal.repo.AppUserRepository;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.tenancy.internal.domain.Tenant;
import cloud.aulasvirtuales.lms.tenancy.internal.repo.TenantRepository;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.transaction.support.TransactionTemplate;

class UserAccountServiceTest extends AbstractIntegrationTest {

    @Autowired UserAccounts accounts;
    @Autowired AppUserRepository repo;
    @Autowired TenantRepository tenants;
    @Autowired TransactionTemplate tx;

    UUID tenantId;

    @BeforeEach
    void seedTenant() {
        tenantId = tx.execute(s -> {
            Tenant t = new Tenant("idn-" + System.nanoTime() % 1_000_000, "Idn", "es");
            t.setSettings(Map.of("lockout", Map.of("threshold", 3, "windowMinutes", 30, "durationMinutes", 15),
                                 "password", Map.of("minLength", 10, "requireUpper", true)));
            return tenants.save(t).getId();
        });
        TenantContext.set(tenantId);
    }

    @AfterEach
    void clear() { TenantContext.clear(); }

    @Test
    void createsUserWithArgon2HashAndVerifies() {
        UserAccount u = accounts.create(new NewUser("laura", "Laura@Idn.test", "Laura", "ClaveLarga123", "es"));
        assertThat(accounts.verifyPassword(u.id(), "ClaveLarga123")).isTrue();
        assertThat(accounts.verifyPassword(u.id(), "otra")).isFalse();
        assertThat(repo.findById(u.id()).orElseThrow().getPasswordHash()).startsWith("{argon2}");
        assertThat(accounts.findByLogin("laura@idn.test")).isPresent();
        assertThat(accounts.findByLogin("laura")).isPresent();
    }

    @Test
    void enforcesTenantPasswordPolicy() {
        assertThatThrownBy(() -> accounts.create(new NewUser("pepe", "pepe@idn.test", "Pepe", "corta1", "es")))
                .isInstanceOf(DomainException.class)
                .extracting(e -> ((DomainException) e).code()).isEqualTo(ErrorCode.PASSWORD_POLICY);
    }

    @Test
    void locksAfterThresholdAndResetsOnSuccess() {
        UserAccount u = accounts.create(new NewUser("mario", "mario@idn.test", "Mario", "ClaveLarga123", "es"));
        accounts.recordFailure(u.id());
        accounts.recordFailure(u.id());
        assertThat(accounts.findById(u.id()).orElseThrow().locked()).isFalse();
        accounts.recordFailure(u.id());
        assertThat(accounts.findById(u.id()).orElseThrow().locked()).isTrue();
        accounts.recordSuccess(u.id());
        assertThat(accounts.findById(u.id()).orElseThrow().locked()).isFalse();
    }

    @Test
    void legacyBcryptHashIsAcceptedAndUpgraded() {
        UserAccount u = accounts.create(new NewUser("vera", "vera@idn.test", "Vera", "ClaveLarga123", "es"));
        tx.executeWithoutResult(s -> repo.findById(u.id()).orElseThrow()
                .setPasswordHash("{bcrypt}" + new BCryptPasswordEncoder().encode("ViejaClave123")));
        assertThat(accounts.verifyPassword(u.id(), "ViejaClave123")).isTrue();
        assertThat(repo.findById(u.id()).orElseThrow().getPasswordHash()).startsWith("{argon2}");
    }
}
```

- [ ] **Step 6: Ejecutar y ver fallo**

Run: `cd backend && ./mvnw -q test -Dtest=UserAccountServiceTest`
Expected: FAIL (no hay bean `UserAccounts`).

- [ ] **Step 7: Implementar `LoginAttemptService` y `UserAccountService`**

`LoginAttemptService.java` (transacciones nuevas para que el contador sobreviva al fallo de login):

```java
package cloud.aulasvirtuales.lms.identity.internal;

import cloud.aulasvirtuales.lms.identity.internal.repo.AppUserRepository;
import java.time.Instant;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class LoginAttemptService {

    private final AppUserRepository users;
    private final SecurityPolicies policies;

    public LoginAttemptService(AppUserRepository users, SecurityPolicies policies) {
        this.users = users;
        this.policies = policies;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void failure(UUID userId) {
        SecurityPolicies.LockoutRules r = policies.lockoutRules();
        users.findById(userId).ifPresent(u -> u.recordFailedLogin(Instant.now(), r.threshold(), r.window(), r.duration()));
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void success(UUID userId) {
        users.findById(userId).ifPresent(u -> u.recordSuccessfulLogin(Instant.now()));
    }
}
```

`UserAccountService.java`:

```java
package cloud.aulasvirtuales.lms.identity.internal;

import cloud.aulasvirtuales.lms.identity.NewUser;
import cloud.aulasvirtuales.lms.identity.UserAccount;
import cloud.aulasvirtuales.lms.identity.UserAccounts;
import cloud.aulasvirtuales.lms.identity.internal.domain.AppUser;
import cloud.aulasvirtuales.lms.identity.internal.domain.UserStatus;
import cloud.aulasvirtuales.lms.identity.internal.repo.AppUserRepository;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.security.PasswordHasher;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional
public class UserAccountService implements UserAccounts {

    private final AppUserRepository users;
    private final PasswordHasher hasher;
    private final PasswordPolicy policy;
    private final SecurityPolicies policies;
    private final LoginAttemptService attempts;

    public UserAccountService(AppUserRepository users, PasswordHasher hasher, PasswordPolicy policy,
                              SecurityPolicies policies, LoginAttemptService attempts) {
        this.users = users;
        this.hasher = hasher;
        this.policy = policy;
        this.policies = policies;
        this.attempts = attempts;
    }

    @Override
    public UserAccount create(NewUser n) {
        String username = n.username().trim().toLowerCase();
        String email = n.email().trim();
        if (users.existsByEmailIgnoreCase(email) || users.existsByUsername(username)) {
            throw new DomainException(ErrorCode.CONFLICT);
        }
        policy.validate(n.rawPassword(), policies.passwordRules());
        AppUser u = new AppUser(username, email, n.displayName().trim(), n.locale());
        u.setPasswordHash(hasher.hash(n.rawPassword()));
        return toView(users.save(u));
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<UserAccount> findByLogin(String emailOrUsername) {
        String v = emailOrUsername.trim();
        Optional<AppUser> byEmail = v.contains("@") ? users.findByEmailIgnoreCase(v) : Optional.empty();
        return byEmail.or(() -> users.findByUsername(v.toLowerCase())).map(this::toView);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<UserAccount> findById(UUID id) {
        return users.findById(id).map(this::toView);
    }

    @Override
    @Transactional(readOnly = true)
    public Page<UserAccount> list(Pageable pageable) {
        return users.findAll(pageable).map(this::toView);
    }

    @Override
    public UserAccount update(UUID id, String displayName, String locale, String timezone, UserAccount.UserStatusView status) {
        AppUser u = users.findById(id).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        if (displayName != null) u.setDisplayName(displayName.trim());
        if (locale != null) u.setLocale(locale);
        if (timezone != null) u.setTimezone(timezone);
        if (status != null) u.setStatus(UserStatus.valueOf(status.name()));
        return toView(u);
    }

    @Override
    public boolean verifyPassword(UUID userId, String raw) {
        AppUser u = users.findById(userId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        if (!hasher.matches(raw, u.getPasswordHash())) return false;
        if (hasher.needsRehash(u.getPasswordHash())) u.setPasswordHash(hasher.hash(raw));
        return true;
    }

    @Override
    public void changePassword(UUID userId, String raw) {
        AppUser u = users.findById(userId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        policy.validate(raw, policies.passwordRules());
        u.setPasswordHash(hasher.hash(raw));
    }

    @Override
    public void recordFailure(UUID userId) { attempts.failure(userId); }

    @Override
    public void recordSuccess(UUID userId) { attempts.success(userId); }

    private UserAccount toView(AppUser u) {
        return new UserAccount(u.getId(), u.getTenantId(), u.getUsername(), u.getEmail(), u.getDisplayName(),
                UserAccount.UserStatusView.valueOf(u.getStatus().name()), u.getLocale(), u.getTimezone(),
                u.getAuthMethod(), u.isLocked(Instant.now()));
    }
}
```

- [ ] **Step 8: Ejecutar tests**

Run: `cd backend && ./mvnw -q test -Dtest='PasswordPolicyTest,UserAccountServiceTest,ModularityTest'`
Expected: PASS. `legacyBcryptHashIsAcceptedAndUpgraded` exige que `verifyPassword` corra en transacción (clase anotada `@Transactional`) para que el re-hash se persista.

- [ ] **Step 9: Commit**

```bash
git add backend
git commit -m "feat(identity): cuentas de usuario con Argon2, política de contraseñas y bloqueo por tenant

Co-Authored-By: Claude Fable 5.1 <noreply@anthropic.com>"
```

---

### Task 6: Acceso — nodos de alcance, roles, capabilities y `PermissionService`

**Files:**
- Create: `backend/src/main/resources/db/migration/V3__access.sql`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/access/Capabilities.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/access/Permissions.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/access/RoleView.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/access/internal/domain/ScopeNode.java`, `Role.java`, `RoleCapability.java`, `RoleAssignment.java`, `Permission.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/access/internal/repo/ScopeNodeRepository.java`, `RoleRepository.java`, `RoleCapabilityRepository.java`, `RoleAssignmentRepository.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/access/internal/PermissionService.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/access/internal/PermissionGuard.java`
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/access/internal/PermissionServiceTest.java`

**Interfaces:**
- Consumes: `TenantContext`, `AuthenticatedPrincipal`.
- Produces (API pública de `access`):
  - `Capabilities` constantes: `TENANT_SETTINGS_MANAGE="tenant:settings:manage"`, `TENANT_DOMAINS_MANAGE="tenant:domains:manage"`, `TENANT_THEME_MANAGE="tenant:theme:manage"`, `USERS_VIEW="users:view"`, `USERS_MANAGE="users:manage"`, `ROLES_MANAGE="roles:manage"`, `ASSETS_UPLOAD="assets:upload"`; `List<String> ALL`.
  - `Permissions`: `boolean has(UUID userId, String capability)` (en el nodo SYSTEM del tenant actual), `boolean has(UUID userId, String capability, long nodeId)`, `long systemNodeId()`, `void initializeTenant(UUID tenantId, UUID adminUserId)` (crea SYSTEM, roles `admin`/`user`, asigna admin), `List<RoleView> roles()`, `void assignRoles(UUID userId, List<String> roleCodes)` (reemplaza asignaciones `source_type='manual'` en SYSTEM), `List<String> rolesOf(UUID userId)`.
  - `RoleView(UUID id, String code, String name, String archetype)`.
  - `PermissionGuard` bean `perm`: `boolean has(String capability)` para `@PreAuthorize("@perm.has('...')")`.

- [ ] **Step 1: Migración V3**

```sql
CREATE TABLE capability (
  code      text PRIMARY KEY,
  component text NOT NULL,
  risk      smallint NOT NULL DEFAULT 0
);
INSERT INTO capability(code, component, risk) VALUES
  ('tenant:settings:manage','tenancy',2),
  ('tenant:domains:manage','tenancy',2),
  ('tenant:theme:manage','theming',1),
  ('users:view','identity',1),
  ('users:manage','identity',2),
  ('roles:manage','access',3),
  ('assets:upload','storage',1);

CREATE TABLE scope_node (
  id        bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  tenant_id uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  level     smallint NOT NULL,                 -- 10 SYSTEM, 40 CATEGORY, 50 COURSE, 70 MODULE (futuro)
  ref_id    uuid,
  path      ltree NOT NULL,
  version   bigint NOT NULL DEFAULT 0,
  UNIQUE (tenant_id, level, ref_id)
);
CREATE INDEX scope_node_path_gist ON scope_node USING gist(path);
ALTER TABLE scope_node ENABLE ROW LEVEL SECURITY;
ALTER TABLE scope_node FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON scope_node
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

CREATE TABLE role (
  id        uuid PRIMARY KEY,
  tenant_id uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  code      text NOT NULL,
  name      text NOT NULL,
  archetype text,                               -- 'MANAGER' | 'AUTHENTICATED' | NULL
  sort_order int NOT NULL DEFAULT 0,
  UNIQUE (tenant_id, code)
);
ALTER TABLE role ENABLE ROW LEVEL SECURITY;
ALTER TABLE role FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON role
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

CREATE TABLE role_capability (
  id              uuid PRIMARY KEY,
  tenant_id       uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  role_id         uuid NOT NULL REFERENCES role(id) ON DELETE CASCADE,
  capability_code text NOT NULL REFERENCES capability(code),
  node_id         bigint NOT NULL REFERENCES scope_node(id) ON DELETE CASCADE,
  permission      smallint NOT NULL CHECK (permission IN (1, -1, -1000)),
  UNIQUE (role_id, capability_code, node_id)
);
ALTER TABLE role_capability ENABLE ROW LEVEL SECURITY;
ALTER TABLE role_capability FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON role_capability
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

CREATE TABLE role_assignment (
  id          uuid PRIMARY KEY,
  tenant_id   uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  user_id     uuid NOT NULL REFERENCES app_user(id) ON DELETE CASCADE,
  role_id     uuid NOT NULL REFERENCES role(id) ON DELETE CASCADE,
  node_id     bigint NOT NULL REFERENCES scope_node(id) ON DELETE CASCADE,
  source_type text NOT NULL DEFAULT 'manual',
  source_id   text NOT NULL DEFAULT '',
  created_at  timestamptz NOT NULL DEFAULT now(),
  UNIQUE (user_id, role_id, node_id, source_type, source_id)
);
CREATE INDEX role_assignment_user_idx ON role_assignment(user_id);
ALTER TABLE role_assignment ENABLE ROW LEVEL SECURITY;
ALTER TABLE role_assignment FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON role_assignment
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());
```

- [ ] **Step 2: Test de `PermissionService` (más cercano gana, PROHIBIT, rol implícito)**

```java
package cloud.aulasvirtuales.lms.access.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.access.Capabilities;
import cloud.aulasvirtuales.lms.access.Permissions;
import cloud.aulasvirtuales.lms.access.internal.domain.Permission;
import cloud.aulasvirtuales.lms.access.internal.domain.Role;
import cloud.aulasvirtuales.lms.access.internal.domain.RoleCapability;
import cloud.aulasvirtuales.lms.access.internal.domain.ScopeNode;
import cloud.aulasvirtuales.lms.access.internal.repo.RoleCapabilityRepository;
import cloud.aulasvirtuales.lms.access.internal.repo.RoleRepository;
import cloud.aulasvirtuales.lms.access.internal.repo.ScopeNodeRepository;
import cloud.aulasvirtuales.lms.identity.internal.domain.AppUser;
import cloud.aulasvirtuales.lms.identity.internal.repo.AppUserRepository;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.tenancy.internal.domain.Tenant;
import cloud.aulasvirtuales.lms.tenancy.internal.repo.TenantRepository;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;

class PermissionServiceTest extends AbstractIntegrationTest {

    @Autowired Permissions permissions;
    @Autowired PermissionService service;
    @Autowired TenantRepository tenants;
    @Autowired AppUserRepository users;
    @Autowired RoleRepository roles;
    @Autowired RoleCapabilityRepository roleCaps;
    @Autowired ScopeNodeRepository nodes;
    @Autowired TransactionTemplate tx;

    UUID tenantId; UUID adminId; UUID plainId;

    @BeforeEach
    void seed() {
        tenantId = tx.execute(s -> tenants.save(new Tenant("acc-" + System.nanoTime() % 1_000_000, "Acc", "es")).getId());
        TenantContext.set(tenantId);
        adminId = tx.execute(s -> users.save(new AppUser("admin", "admin@acc.test", "Admin", "es")).getId());
        plainId = tx.execute(s -> users.save(new AppUser("plain", "plain@acc.test", "Plain", "es")).getId());
        permissions.initializeTenant(tenantId, adminId);
    }

    @AfterEach
    void clear() { TenantContext.clear(); service.evictAll(); }

    @Test
    void adminHasManagementCapabilitiesAndPlainUserDoesNot() {
        assertThat(permissions.has(adminId, Capabilities.USERS_MANAGE)).isTrue();
        assertThat(permissions.has(plainId, Capabilities.USERS_MANAGE)).isFalse();
        assertThat(permissions.rolesOf(adminId)).containsExactly("admin");
    }

    @Test
    void nearestDefinitionWinsAlongThePath() {
        long system = permissions.systemNodeId();
        long child = tx.execute(s -> nodes.save(ScopeNode.childOf(nodes.findById(system).orElseThrow(), (short) 50, UUID.randomUUID())).getId());
        Role admin = tx.execute(s -> roles.findByCode("admin").orElseThrow());
        tx.executeWithoutResult(s -> roleCaps.save(new RoleCapability(admin, Capabilities.USERS_MANAGE,
                nodes.findById(child).orElseThrow(), Permission.PREVENT)));
        service.evictAll();
        assertThat(permissions.has(adminId, Capabilities.USERS_MANAGE, system)).isTrue();
        assertThat(permissions.has(adminId, Capabilities.USERS_MANAGE, child)).isFalse();
    }

    @Test
    void prohibitAnywhereInChainBeatsAllow() {
        long system = permissions.systemNodeId();
        long child = tx.execute(s -> nodes.save(ScopeNode.childOf(nodes.findById(system).orElseThrow(), (short) 50, UUID.randomUUID())).getId());
        tx.executeWithoutResult(s -> {
            Role user = roles.findByCode("user").orElseThrow();
            roleCaps.save(new RoleCapability(user, Capabilities.USERS_MANAGE, nodes.findById(system).orElseThrow(), Permission.PROHIBIT));
            Role admin = roles.findByCode("admin").orElseThrow();
            roleCaps.save(new RoleCapability(admin, Capabilities.USERS_MANAGE, nodes.findById(child).orElseThrow(), Permission.ALLOW));
        });
        service.evictAll();
        // admin también es AUTHENTICATED (rol implícito) → el PROHIBIT del rol user le alcanza
        assertThat(permissions.has(adminId, Capabilities.USERS_MANAGE, child)).isFalse();
        assertThat(permissions.has(adminId, Capabilities.USERS_MANAGE, system)).isFalse();
    }

    @Test
    void assignRolesReplacesManualAssignments() {
        permissions.assignRoles(plainId, List.of("admin"));
        assertThat(permissions.has(plainId, Capabilities.ROLES_MANAGE)).isTrue();
        permissions.assignRoles(plainId, List.of());
        assertThat(permissions.has(plainId, Capabilities.ROLES_MANAGE)).isFalse();
    }
}
```

- [ ] **Step 3: Ejecutar y ver fallo**

Run: `cd backend && ./mvnw -q test -Dtest=PermissionServiceTest`
Expected: FAIL de compilación.

- [ ] **Step 4: Entidades y repositorios**

`Permission.java`:

```java
package cloud.aulasvirtuales.lms.access.internal.domain;

public enum Permission {
    ALLOW((short) 1), PREVENT((short) -1), PROHIBIT((short) -1000);
    public final short value;
    Permission(short value) { this.value = value; }
    public static Permission of(short v) {
        for (Permission p : values()) if (p.value == v) return p;
        throw new IllegalArgumentException("permission " + v);
    }
}
```

`ScopeNode.java` (el `path` se calcula tras obtener el id: para el nodo raíz `path = id`, para hijos `path = parent.path || '.' || id`; se hace en dos pasos con `flush`):

```java
package cloud.aulasvirtuales.lms.access.internal.domain;

import jakarta.persistence.*;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.annotations.TenantId;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "scope_node")
public class ScopeNode {

    public static final short LEVEL_SYSTEM = 10;

    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) private Long id;
    @TenantId @Column(name = "tenant_id", nullable = false) private UUID tenantId;
    @Column(nullable = false) private short level;
    @Column(name = "ref_id") private UUID refId;
    @JdbcTypeCode(SqlTypes.OTHER) @Column(nullable = false, columnDefinition = "ltree") private String path = "0";
    @Column(nullable = false) private long version;

    @Transient private String parentPath;

    protected ScopeNode() { }

    public static ScopeNode system(UUID tenantId) {
        ScopeNode n = new ScopeNode();
        n.level = LEVEL_SYSTEM;
        n.refId = tenantId;
        return n;
    }

    public static ScopeNode childOf(ScopeNode parent, short level, UUID refId) {
        ScopeNode n = new ScopeNode();
        n.level = level;
        n.refId = refId;
        n.parentPath = parent.path;
        return n;
    }

    /** Llamar tras el primer flush (cuando ya hay id). */
    @PostPersist
    void computePath() {
        this.path = parentPath == null ? String.valueOf(id) : parentPath + "." + id;
    }

    public Long getId() { return id; }
    public UUID getTenantId() { return tenantId; }
    public short getLevel() { return level; }
    public UUID getRefId() { return refId; }
    public String getPath() { return path; }
    public long getVersion() { return version; }
    public void bumpVersion() { version++; }
}
```

El `@PostPersist` deja la entidad sucia; Hibernate emite el `UPDATE` del `path` en el mismo flush de la transacción. El test `nearestDefinitionWinsAlongThePath` lo verifica indirectamente (la cadena del hijo debe incluir al sistema).

`Role.java`:

```java
package cloud.aulasvirtuales.lms.access.internal.domain;

import jakarta.persistence.*;
import java.util.UUID;
import org.hibernate.annotations.TenantId;

@Entity
@Table(name = "role")
public class Role {
    public static final String ARCHETYPE_MANAGER = "MANAGER";
    public static final String ARCHETYPE_AUTHENTICATED = "AUTHENTICATED";

    @Id private UUID id;
    @TenantId @Column(name = "tenant_id", nullable = false) private UUID tenantId;
    @Column(nullable = false) private String code;
    @Column(nullable = false) private String name;
    private String archetype;
    @Column(name = "sort_order", nullable = false) private int sortOrder;

    protected Role() { }

    public Role(String code, String name, String archetype, int sortOrder) {
        this.id = UUID.randomUUID();
        this.code = code;
        this.name = name;
        this.archetype = archetype;
        this.sortOrder = sortOrder;
    }

    public UUID getId() { return id; }
    public String getCode() { return code; }
    public String getName() { return name; }
    public String getArchetype() { return archetype; }
    public int getSortOrder() { return sortOrder; }
}
```

`RoleCapability.java`:

```java
package cloud.aulasvirtuales.lms.access.internal.domain;

import jakarta.persistence.*;
import java.util.UUID;
import org.hibernate.annotations.TenantId;

@Entity
@Table(name = "role_capability")
public class RoleCapability {
    @Id private UUID id;
    @TenantId @Column(name = "tenant_id", nullable = false) private UUID tenantId;
    @ManyToOne(fetch = FetchType.LAZY, optional = false) @JoinColumn(name = "role_id") private Role role;
    @Column(name = "capability_code", nullable = false) private String capabilityCode;
    @ManyToOne(fetch = FetchType.LAZY, optional = false) @JoinColumn(name = "node_id") private ScopeNode node;
    @Column(nullable = false) private short permission;

    protected RoleCapability() { }

    public RoleCapability(Role role, String capabilityCode, ScopeNode node, Permission permission) {
        this.id = UUID.randomUUID();
        this.role = role;
        this.capabilityCode = capabilityCode;
        this.node = node;
        this.permission = permission.value;
    }

    public Role getRole() { return role; }
    public String getCapabilityCode() { return capabilityCode; }
    public ScopeNode getNode() { return node; }
    public Permission getPermission() { return Permission.of(permission); }
}
```

`RoleAssignment.java`:

```java
package cloud.aulasvirtuales.lms.access.internal.domain;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.TenantId;

@Entity
@Table(name = "role_assignment")
public class RoleAssignment {
    @Id private UUID id;
    @TenantId @Column(name = "tenant_id", nullable = false) private UUID tenantId;
    @Column(name = "user_id", nullable = false) private UUID userId;
    @ManyToOne(fetch = FetchType.LAZY, optional = false) @JoinColumn(name = "role_id") private Role role;
    @ManyToOne(fetch = FetchType.LAZY, optional = false) @JoinColumn(name = "node_id") private ScopeNode node;
    @Column(name = "source_type", nullable = false) private String sourceType;
    @Column(name = "source_id", nullable = false) private String sourceId;
    @Column(name = "created_at", nullable = false, updatable = false) private Instant createdAt = Instant.now();

    protected RoleAssignment() { }

    public RoleAssignment(UUID userId, Role role, ScopeNode node, String sourceType, String sourceId) {
        this.id = UUID.randomUUID();
        this.userId = userId;
        this.role = role;
        this.node = node;
        this.sourceType = sourceType;
        this.sourceId = sourceId;
    }

    public UUID getUserId() { return userId; }
    public Role getRole() { return role; }
    public ScopeNode getNode() { return node; }
    public String getSourceType() { return sourceType; }
}
```

Repositorios:

```java
package cloud.aulasvirtuales.lms.access.internal.repo;

import cloud.aulasvirtuales.lms.access.internal.domain.ScopeNode;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ScopeNodeRepository extends JpaRepository<ScopeNode, Long> {
    Optional<ScopeNode> findByLevel(short level);

    /** El nodo y todos sus ancestros (path del ancestro contiene al del nodo), del más profundo al raíz. */
    @Query(value = "SELECT n.* FROM scope_node n, scope_node t WHERE t.id = :nodeId AND n.path @> t.path ORDER BY nlevel(n.path) DESC",
           nativeQuery = true)
    List<ScopeNode> chainOf(@Param("nodeId") long nodeId);
}
```

```java
package cloud.aulasvirtuales.lms.access.internal.repo;

import cloud.aulasvirtuales.lms.access.internal.domain.Role;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface RoleRepository extends JpaRepository<Role, UUID> {
    Optional<Role> findByCode(String code);
    Optional<Role> findByArchetype(String archetype);
    List<Role> findAllByOrderBySortOrder();
}
```

```java
package cloud.aulasvirtuales.lms.access.internal.repo;

import cloud.aulasvirtuales.lms.access.internal.domain.RoleCapability;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface RoleCapabilityRepository extends JpaRepository<RoleCapability, UUID> {
    @Query("select rc from RoleCapability rc join fetch rc.node where rc.role.id in :roleIds and rc.capabilityCode = :cap and rc.node.id in :nodeIds")
    List<RoleCapability> findFor(@Param("roleIds") Collection<UUID> roleIds, @Param("cap") String cap, @Param("nodeIds") Collection<Long> nodeIds);
}
```

```java
package cloud.aulasvirtuales.lms.access.internal.repo;

import cloud.aulasvirtuales.lms.access.internal.domain.RoleAssignment;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface RoleAssignmentRepository extends JpaRepository<RoleAssignment, UUID> {
    @Query("select ra from RoleAssignment ra join fetch ra.role where ra.userId = :userId and ra.node.id in :nodeIds")
    List<RoleAssignment> findByUserInNodes(@Param("userId") UUID userId, @Param("nodeIds") Collection<Long> nodeIds);

    @Query("select ra from RoleAssignment ra join fetch ra.role where ra.userId = :userId")
    List<RoleAssignment> findByUser(@Param("userId") UUID userId);

    List<RoleAssignment> findByUserIdAndNodeIdAndSourceType(UUID userId, Long nodeId, String sourceType);
}
```

- [ ] **Step 5: API pública y `PermissionService`**

`Capabilities.java`:

```java
package cloud.aulasvirtuales.lms.access;

import java.util.List;

public final class Capabilities {
    private Capabilities() { }
    public static final String TENANT_SETTINGS_MANAGE = "tenant:settings:manage";
    public static final String TENANT_DOMAINS_MANAGE = "tenant:domains:manage";
    public static final String TENANT_THEME_MANAGE = "tenant:theme:manage";
    public static final String USERS_VIEW = "users:view";
    public static final String USERS_MANAGE = "users:manage";
    public static final String ROLES_MANAGE = "roles:manage";
    public static final String ASSETS_UPLOAD = "assets:upload";
    public static final List<String> ALL = List.of(TENANT_SETTINGS_MANAGE, TENANT_DOMAINS_MANAGE, TENANT_THEME_MANAGE,
            USERS_VIEW, USERS_MANAGE, ROLES_MANAGE, ASSETS_UPLOAD);
}
```

`RoleView.java` y `Permissions.java`:

```java
package cloud.aulasvirtuales.lms.access;

import java.util.UUID;

public record RoleView(UUID id, String code, String name, String archetype) { }
```

```java
package cloud.aulasvirtuales.lms.access;

import java.util.List;
import java.util.UUID;

public interface Permissions {
    boolean has(UUID userId, String capability);
    boolean has(UUID userId, String capability, long nodeId);
    long systemNodeId();
    void initializeTenant(UUID tenantId, UUID adminUserId);
    List<RoleView> roles();
    List<String> rolesOf(UUID userId);
    void assignRoles(UUID userId, List<String> roleCodes);
}
```

`PermissionService.java`:

```java
package cloud.aulasvirtuales.lms.access.internal;

import cloud.aulasvirtuales.lms.access.Capabilities;
import cloud.aulasvirtuales.lms.access.Permissions;
import cloud.aulasvirtuales.lms.access.RoleView;
import cloud.aulasvirtuales.lms.access.internal.domain.*;
import cloud.aulasvirtuales.lms.access.internal.repo.*;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.time.Duration;
import java.util.*;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class PermissionService implements Permissions {

    private record Key(UUID tenantId, UUID userId, String capability, long nodeId) { }

    private final ScopeNodeRepository nodes;
    private final RoleRepository roles;
    private final RoleCapabilityRepository roleCaps;
    private final RoleAssignmentRepository assignments;
    private final Cache<Key, Boolean> cache = Caffeine.newBuilder()
            .expireAfterWrite(Duration.ofSeconds(60)).maximumSize(100_000).build();

    public PermissionService(ScopeNodeRepository nodes, RoleRepository roles,
                             RoleCapabilityRepository roleCaps, RoleAssignmentRepository assignments) {
        this.nodes = nodes;
        this.roles = roles;
        this.roleCaps = roleCaps;
        this.assignments = assignments;
    }

    @Override
    @Transactional(readOnly = true)
    public boolean has(UUID userId, String capability) {
        return has(userId, capability, systemNodeId());
    }

    @Override
    @Transactional(readOnly = true)
    public boolean has(UUID userId, String capability, long nodeId) {
        Key key = new Key(TenantContext.require(), userId, capability, nodeId);
        return cache.get(key, k -> evaluate(userId, capability, nodeId));
    }

    private boolean evaluate(UUID userId, String capability, long nodeId) {
        List<ScopeNode> chain = nodes.chainOf(nodeId);                  // del más profundo al raíz
        if (chain.isEmpty()) return false;
        List<Long> chainIds = chain.stream().map(ScopeNode::getId).toList();
        Map<Long, Integer> depthOf = new HashMap<>();
        for (int i = 0; i < chain.size(); i++) depthOf.put(chain.get(i).getId(), chain.size() - i); // raíz = 1

        Set<UUID> roleIds = assignments.findByUserInNodes(userId, chainIds).stream()
                .map(a -> a.getRole().getId()).collect(Collectors.toCollection(HashSet::new));
        roles.findByArchetype(Role.ARCHETYPE_AUTHENTICATED).ifPresent(r -> roleIds.add(r.getId()));
        if (roleIds.isEmpty()) return false;

        boolean anyAllow = false;
        Map<UUID, RoleCapability> nearestByRole = new HashMap<>();
        for (RoleCapability rc : roleCaps.findFor(roleIds, capability, chainIds)) {
            if (rc.getPermission() == Permission.PROHIBIT) return false;    // PROHIBIT absoluto en la cadena
            RoleCapability current = nearestByRole.get(rc.getRole().getId());
            if (current == null || depthOf.get(rc.getNode().getId()) > depthOf.get(current.getNode().getId())) {
                nearestByRole.put(rc.getRole().getId(), rc);
            }
        }
        for (RoleCapability rc : nearestByRole.values()) {
            if (rc.getPermission() == Permission.ALLOW) anyAllow = true;
        }
        return anyAllow;
    }

    @Override
    @Transactional(readOnly = true)
    public long systemNodeId() {
        return nodes.findByLevel(ScopeNode.LEVEL_SYSTEM)
                .orElseThrow(() -> new DomainException(ErrorCode.TENANT_REQUIRED)).getId();
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void initializeTenant(UUID tenantId, UUID adminUserId) {
        TenantContext.runAs(tenantId, () -> {
            ScopeNode system = nodes.saveAndFlush(ScopeNode.system(tenantId));
            Role admin = roles.save(new Role("admin", "Administrador", Role.ARCHETYPE_MANAGER, 0));
            Role user = roles.save(new Role("user", "Usuario", Role.ARCHETYPE_AUTHENTICATED, 10));
            for (String cap : Capabilities.ALL) {
                roleCaps.save(new RoleCapability(admin, cap, system, Permission.ALLOW));
            }
            assignments.save(new RoleAssignment(adminUserId, admin, system, "provisioning", tenantId.toString()));
            nodes.flush();
        });
        cache.invalidateAll();
    }

    @Override
    @Transactional(readOnly = true)
    public List<RoleView> roles() {
        return roles.findAllByOrderBySortOrder().stream()
                .map(r -> new RoleView(r.getId(), r.getCode(), r.getName(), r.getArchetype())).toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<String> rolesOf(UUID userId) {
        return assignments.findByUser(userId).stream().map(a -> a.getRole().getCode()).distinct().sorted().toList();
    }

    @Override
    @Transactional
    public void assignRoles(UUID userId, List<String> roleCodes) {
        long systemId = systemNodeId();
        ScopeNode system = nodes.findById(systemId).orElseThrow();
        assignments.deleteAll(assignments.findByUserIdAndNodeIdAndSourceType(userId, systemId, "manual"));
        for (String code : roleCodes) {
            Role role = roles.findByCode(code).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
            assignments.save(new RoleAssignment(userId, role, system, "manual", ""));
        }
        cache.invalidateAll();
    }

    public void evictAll() { cache.invalidateAll(); }
}
```

`PermissionGuard.java`:

```java
package cloud.aulasvirtuales.lms.access.internal;

import cloud.aulasvirtuales.lms.access.Permissions;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import org.springframework.stereotype.Component;

@Component("perm")
public class PermissionGuard {
    private final Permissions permissions;

    public PermissionGuard(Permissions permissions) {
        this.permissions = permissions;
    }

    public boolean has(String capability) {
        return AuthenticatedPrincipal.find()
                .filter(p -> p.kind() == AuthenticatedPrincipal.Kind.USER)
                .map(p -> permissions.has(p.userId(), capability))
                .orElse(false);
    }
}
```

- [ ] **Step 6: Ejecutar tests**

Run: `cd backend && ./mvnw -q test -Dtest='PermissionServiceTest,RowLevelSecurityTest,ModularityTest'`
Expected: PASS. Si `chainOf` falla con `operator does not exist: ltree @> ltree` revisa que `CREATE EXTENSION ltree` esté en V1; si falla el mapeo `ltree` ↔ `String`, cambia `@JdbcTypeCode(SqlTypes.OTHER)` por `@Column(columnDefinition = "ltree") @Type(LtreeType)`... no: añade `@ColumnTransformer(write = "?::ltree")` sobre `path` y deja el tipo Java `String`.

- [ ] **Step 7: Commit**

```bash
git add backend
git commit -m "feat(access): nodos de alcance, roles, capabilities y evaluación de permisos con PROHIBIT

Co-Authored-By: Claude Fable 5.1 <noreply@anthropic.com>"
```

---

### Task 7: Aprovisionamiento de instituciones, registro público, `EmailSender` y administrador de plataforma

**Files:**
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/shared/mail/EmailSender.java`, `EmailMessage.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/platform/internal/LoggingEmailSender.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/platform/PlatformAccount.java`, `PlatformAccounts.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/platform/internal/PlatformAccountService.java`, `PlatformBootstrap.java`, `PlatformProperties.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/tenancy/TenantInitializer.java`, `TenantProvisioningContext.java`, `TenantRegistration.java`, `TenantRegistrationResult.java`, `TenantProvisioning.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/tenancy/internal/provisioning/TenantProvisioningService.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/tenancy/internal/web/RegistrationController.java`, `PublicTenantController.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/identity/internal/IdentityTenantInitializer.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/access/internal/AccessTenantInitializer.java`
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/support/TestFixtures.java`, `RecordingEmailSender.java`
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/tenancy/internal/provisioning/RegistrationFlowTest.java`

**Interfaces:**
- Consumes: `UserAccounts.create(NewUser)` (Tarea 5), `Permissions.initializeTenant(tenantId, adminUserId)` (Tarea 6), `SlugPolicy`, `TenantRepository`, `TenantDomainRepository`, `TenantResolver.evict`, `PasswordHasher`, `Messages`.
- Produces:
  - `EmailMessage(String to, String subject, String body)`; `EmailSender.send(EmailMessage)`.
  - `TenantInitializer extends Ordered { void initialize(TenantProvisioningContext ctx); }` con órdenes: identity 10, access 20, theming 30 (Tarea 11).
  - `TenantProvisioningContext` (clase mutable): `UUID tenantId`, `String slug`, `String name`, `String defaultLocale`, `String adminEmail`, `String adminPassword`, `String adminDisplayName`, `UUID adminUserId` (lo fija identity), `String primaryHostname`.
  - `TenantRegistration(String institutionName, String slug, String customDomain, String adminEmail, String adminPassword, String adminDisplayName, String locale)` (`@Valid`).
  - `TenantRegistrationResult(UUID tenantId, String slug, String loginUrl, CustomDomainInstructions customDomain)`; `CustomDomainInstructions(String hostname, String status, String txtRecordName, String txtRecordValue)` (nulo si no se pidió dominio propio).
  - `TenantProvisioning`: `TenantRegistrationResult register(TenantRegistration r)`, `boolean isSlugAvailable(String slug)`.
  - `PlatformAccount(UUID id, String email)`; `PlatformAccounts`: `Optional<PlatformAccount> authenticate(String email, String rawPassword)`, `Optional<PlatformAccount> findById(UUID)`.
  - `PlatformProperties(String bootstrapAdminEmail, String bootstrapAdminPassword)` (`@ConfigurationProperties("app.platform")`).
  - Test support: `TestFixtures.provision(String slugPrefix)` → `ProvisionedTenant(UUID tenantId, String slug, String host, UUID adminUserId, String adminEmail, String adminPassword)`; `RecordingEmailSender` (`@Primary`, solo en `src/test`) con `List<EmailMessage> sent()` y `clear()`.

- [ ] **Step 1: Port de correo y adaptador de log**

`shared/mail/EmailMessage.java` y `EmailSender.java`:

```java
package cloud.aulasvirtuales.lms.shared.mail;

public record EmailMessage(String to, String subject, String body) { }
```

```java
package cloud.aulasvirtuales.lms.shared.mail;

public interface EmailSender {
    void send(EmailMessage message);
}
```

`platform/internal/LoggingEmailSender.java` (en producción se sustituye por un adaptador SMTP/API registrado como `@Primary`):

```java
package cloud.aulasvirtuales.lms.platform.internal;

import cloud.aulasvirtuales.lms.shared.mail.EmailMessage;
import cloud.aulasvirtuales.lms.shared.mail.EmailSender;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

@Component
public class LoggingEmailSender implements EmailSender {
    private static final Logger log = LoggerFactory.getLogger(LoggingEmailSender.class);

    @Override
    public void send(EmailMessage m) {
        log.info("EMAIL to={} subject={}\n{}", m.to(), m.subject(), m.body());
    }
}
```

- [ ] **Step 2: Cuentas de plataforma y bootstrap**

`platform/PlatformAccount.java`, `PlatformAccounts.java`:

```java
package cloud.aulasvirtuales.lms.platform;

import java.util.UUID;

public record PlatformAccount(UUID id, String email) { }
```

```java
package cloud.aulasvirtuales.lms.platform;

import java.util.Optional;
import java.util.UUID;

public interface PlatformAccounts {
    Optional<PlatformAccount> authenticate(String email, String rawPassword);
    Optional<PlatformAccount> findById(UUID id);
}
```

`platform/internal/PlatformProperties.java`:

```java
package cloud.aulasvirtuales.lms.platform.internal;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("app.platform")
public record PlatformProperties(String bootstrapAdminEmail, String bootstrapAdminPassword) { }
```

`platform/internal/PlatformAccountService.java`:

```java
package cloud.aulasvirtuales.lms.platform.internal;

import cloud.aulasvirtuales.lms.platform.PlatformAccount;
import cloud.aulasvirtuales.lms.platform.PlatformAccounts;
import cloud.aulasvirtuales.lms.shared.security.PasswordHasher;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional
public class PlatformAccountService implements PlatformAccounts {

    private final PlatformUserRepository users;
    private final PasswordHasher hasher;

    public PlatformAccountService(PlatformUserRepository users, PasswordHasher hasher) {
        this.users = users;
        this.hasher = hasher;
    }

    @Override
    public Optional<PlatformAccount> authenticate(String email, String raw) {
        return users.findByEmailIgnoreCase(email.trim())
                .filter(PlatformUser::isActive)
                .filter(u -> hasher.matches(raw, u.getPasswordHash()))
                .map(u -> {
                    if (hasher.needsRehash(u.getPasswordHash())) u.setPasswordHash(hasher.hash(raw));
                    return new PlatformAccount(u.getId(), u.getEmail());
                });
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<PlatformAccount> findById(UUID id) {
        return users.findById(id).filter(PlatformUser::isActive).map(u -> new PlatformAccount(u.getId(), u.getEmail()));
    }

    public void ensureBootstrapAdmin(String email, String rawPassword) {
        if (email == null || email.isBlank() || rawPassword == null || rawPassword.isBlank()) return;
        if (users.count() > 0) return;
        users.save(new PlatformUser(email.trim(), hasher.hash(rawPassword)));
    }
}
```

`platform/internal/PlatformBootstrap.java`:

```java
package cloud.aulasvirtuales.lms.platform.internal;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

@Component
public class PlatformBootstrap implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(PlatformBootstrap.class);
    private final PlatformAccountService accounts;
    private final PlatformProperties props;

    public PlatformBootstrap(PlatformAccountService accounts, PlatformProperties props) {
        this.accounts = accounts;
        this.props = props;
    }

    @Override
    public void run(ApplicationArguments args) {
        accounts.ensureBootstrapAdmin(props.bootstrapAdminEmail(), props.bootstrapAdminPassword());
        boolean configured = props.bootstrapAdminEmail() != null && !props.bootstrapAdminEmail().isBlank();
        log.info("Platform bootstrap checked (admin email configured: {})", configured);
    }
}
```

- [ ] **Step 3: SPI de aprovisionamiento y DTOs (paquete `tenancy`)**

```java
package cloud.aulasvirtuales.lms.tenancy;

import org.springframework.core.Ordered;

public interface TenantInitializer extends Ordered {
    void initialize(TenantProvisioningContext ctx);
}
```

```java
package cloud.aulasvirtuales.lms.tenancy;

import java.util.UUID;

public class TenantProvisioningContext {
    private final UUID tenantId;
    private final String slug;
    private final String name;
    private final String defaultLocale;
    private final String adminEmail;
    private final String adminPassword;
    private final String adminDisplayName;
    private final String primaryHostname;
    private UUID adminUserId;

    public TenantProvisioningContext(UUID tenantId, String slug, String name, String defaultLocale, String adminEmail,
                                     String adminPassword, String adminDisplayName, String primaryHostname) {
        this.tenantId = tenantId; this.slug = slug; this.name = name; this.defaultLocale = defaultLocale;
        this.adminEmail = adminEmail; this.adminPassword = adminPassword; this.adminDisplayName = adminDisplayName;
        this.primaryHostname = primaryHostname;
    }

    public UUID tenantId() { return tenantId; }
    public String slug() { return slug; }
    public String name() { return name; }
    public String defaultLocale() { return defaultLocale; }
    public String adminEmail() { return adminEmail; }
    public String adminPassword() { return adminPassword; }
    public String adminDisplayName() { return adminDisplayName; }
    public String primaryHostname() { return primaryHostname; }
    public UUID adminUserId() { return adminUserId; }
    public void adminUserId(UUID id) { this.adminUserId = id; }
}
```

```java
package cloud.aulasvirtuales.lms.tenancy;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record TenantRegistration(
        @NotBlank(message = "{validation.required}") @Size(max = 200) String institutionName,
        @NotBlank(message = "{validation.required}") String slug,
        @Size(max = 253) String customDomain,
        @NotBlank(message = "{validation.required}") @Email(message = "{validation.email}") String adminEmail,
        @NotBlank(message = "{validation.required}") String adminPassword,
        @NotBlank(message = "{validation.required}") @Size(max = 200) String adminDisplayName,
        @Pattern(regexp = "es|en") String locale) {
    public String localeOrDefault() { return locale == null ? "es" : locale; }
}
```

```java
package cloud.aulasvirtuales.lms.tenancy;

import java.util.UUID;

public record TenantRegistrationResult(UUID tenantId, String slug, String loginUrl, CustomDomainInstructions customDomain) {
    public record CustomDomainInstructions(String hostname, String status, String txtRecordName, String txtRecordValue) { }
}
```

```java
package cloud.aulasvirtuales.lms.tenancy;

public interface TenantProvisioning {
    TenantRegistrationResult register(TenantRegistration registration);
    boolean isSlugAvailable(String slug);
}
```

- [ ] **Step 4: Soporte de test y test de registro (falla primero)**

`support/RecordingEmailSender.java`:

```java
package cloud.aulasvirtuales.lms.support;

import cloud.aulasvirtuales.lms.shared.mail.EmailMessage;
import cloud.aulasvirtuales.lms.shared.mail.EmailSender;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;

@Component
@Primary
public class RecordingEmailSender implements EmailSender {
    private final List<EmailMessage> sent = new CopyOnWriteArrayList<>();
    @Override public void send(EmailMessage message) { sent.add(message); }
    public List<EmailMessage> sent() { return sent; }
    public void clear() { sent.clear(); }
}
```

`support/TestFixtures.java`:

```java
package cloud.aulasvirtuales.lms.support;

import cloud.aulasvirtuales.lms.identity.UserAccounts;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.tenancy.TenantProvisioning;
import cloud.aulasvirtuales.lms.tenancy.TenantRegistration;
import cloud.aulasvirtuales.lms.tenancy.TenantRegistrationResult;
import java.util.UUID;
import org.springframework.stereotype.Component;

@Component
public class TestFixtures {

    public record ProvisionedTenant(UUID tenantId, String slug, String host, UUID adminUserId, String adminEmail, String adminPassword) { }

    private final TenantProvisioning provisioning;
    private final UserAccounts accounts;

    public TestFixtures(TenantProvisioning provisioning, UserAccounts accounts) {
        this.provisioning = provisioning;
        this.accounts = accounts;
    }

    public ProvisionedTenant provision(String prefix) {
        String slug = prefix + "-" + (System.nanoTime() % 1_000_000);
        String email = "admin@" + slug + ".test";
        String password = "AdminClave123";
        TenantRegistrationResult r = TenantContext.runAs(TenantContext.PLATFORM, () -> provisioning.register(
                new TenantRegistration("Instituto " + slug, slug, null, email, password, "Admin " + slug, "es")));
        UUID adminId = TenantContext.runAs(r.tenantId(), () -> accounts.findByLogin(email).orElseThrow().id());
        return new ProvisionedTenant(r.tenantId(), slug, slug + ".aulasvirtuales.cloud", adminId, email, password);
    }
}
```

`RegistrationFlowTest.java`:

```java
package cloud.aulasvirtuales.lms.tenancy.internal.provisioning;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.access.Capabilities;
import cloud.aulasvirtuales.lms.access.Permissions;
import cloud.aulasvirtuales.lms.identity.UserAccounts;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.RecordingEmailSender;
import cloud.aulasvirtuales.lms.tenancy.internal.repo.TenantRepository;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

class RegistrationFlowTest extends AbstractIntegrationTest {

    @Autowired MockMvcTester mvc;
    @Autowired TenantRepository tenants;
    @Autowired UserAccounts accounts;
    @Autowired Permissions permissions;
    @Autowired RecordingEmailSender mails;

    @BeforeEach void reset() { mails.clear(); }

    private String body(String slug, String customDomain) {
        return """
            {"institutionName":"Colegio %s","slug":"%s","customDomain":%s,
             "adminEmail":"rector@%s.test","adminPassword":"RectorClave123","adminDisplayName":"Rector","locale":"es"}
            """.formatted(slug, slug, customDomain == null ? "null" : "\"" + customDomain + "\"", slug);
    }

    @Test
    void registersInstitutionWithSubdomainAdminRolesAndWelcomeMail() {
        String slug = "reg-" + System.nanoTime() % 1_000_000;
        var result = mvc.post().uri("/api/public/registrations").header("Host", "aulasvirtuales.cloud")
                .contentType(MediaType.APPLICATION_JSON).content(body(slug, null)).exchange();
        assertThat(result).hasStatus(201).bodyJson()
                .extractingPath("$.loginUrl").isEqualTo("https://" + slug + ".aulasvirtuales.cloud");
        assertThat(result).bodyJson().extractingPath("$.customDomain").isNull();

        UUID tenantId = tenants.findBySlug(slug).orElseThrow().getId();
        TenantContext.runAs(tenantId, () -> {
            var admin = accounts.findByLogin("rector@" + slug + ".test").orElseThrow();
            assertThat(permissions.has(admin.id(), Capabilities.USERS_MANAGE)).isTrue();
        });
        assertThat(mails.sent()).singleElement().satisfies(m -> {
            assertThat(m.to()).isEqualTo("rector@" + slug + ".test");
            assertThat(m.body()).contains("https://" + slug + ".aulasvirtuales.cloud");
        });
        assertThat(mvc.get().uri("/api/public/tenant").header("Host", slug + ".aulasvirtuales.cloud"))
                .hasStatusOk().bodyJson().extractingPath("$.slug").isEqualTo(slug);
    }

    @Test
    void customDomainReturnsDnsInstructionsAndStaysPending() {
        String slug = "dom-" + System.nanoTime() % 1_000_000;
        var result = mvc.post().uri("/api/public/registrations").header("Host", "aulasvirtuales.cloud")
                .contentType(MediaType.APPLICATION_JSON).content(body(slug, "Aulas." + slug + ".edu")).exchange();
        assertThat(result).hasStatus(201).bodyJson()
                .extractingPath("$.customDomain.hostname").isEqualTo("aulas." + slug + ".edu");
        assertThat(result).bodyJson().extractingPath("$.customDomain.status").isEqualTo("PENDING");
        assertThat(result).bodyJson().extractingPath("$.customDomain.txtRecordName").isEqualTo("_aulasvirtuales-verify.aulas." + slug + ".edu");
        assertThat(result).bodyJson().extractingPath("$.customDomain.txtRecordValue").asString().startsWith("av-verify=");
        assertThat(mvc.get().uri("/api/public/tenant").header("Host", "aulas." + slug + ".edu")).hasStatus(404);
    }

    @Test
    void duplicateSlugIs409AndInvalidSlugIs422() {
        String slug = "dup-" + System.nanoTime() % 1_000_000;
        mvc.post().uri("/api/public/registrations").header("Host", "aulasvirtuales.cloud")
                .contentType(MediaType.APPLICATION_JSON).content(body(slug, null)).exchange();
        assertThat(mvc.post().uri("/api/public/registrations").header("Host", "aulasvirtuales.cloud")
                .contentType(MediaType.APPLICATION_JSON).content(body(slug, null)))
                .hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("SLUG_TAKEN");
        assertThat(mvc.post().uri("/api/public/registrations").header("Host", "aulasvirtuales.cloud")
                .contentType(MediaType.APPLICATION_JSON).content(body("www", null)))
                .hasStatus(422).bodyJson().extractingPath("$.code").isEqualTo("SLUG_INVALID");
        assertThat(mvc.get().uri("/api/public/slugs/" + slug + "/availability").header("Host", "aulasvirtuales.cloud"))
                .hasStatusOk().bodyJson().extractingPath("$.available").isEqualTo(false);
    }

    @Test
    void registrationIsOnlyAvailableOnPlatformHost() {
        String slug = "host-" + System.nanoTime() % 1_000_000;
        mvc.post().uri("/api/public/registrations").header("Host", "aulasvirtuales.cloud")
                .contentType(MediaType.APPLICATION_JSON).content(body(slug, null)).exchange();
        assertThat(mvc.post().uri("/api/public/registrations").header("Host", slug + ".aulasvirtuales.cloud")
                .contentType(MediaType.APPLICATION_JSON).content(body("otro-" + slug, null)))
                .hasStatus(404);
    }

    @Test
    void failedInitializerRollsBackTenant() {
        // contraseña sin dígito → incumple la política por defecto → identity falla → el tenant no debe quedar creado
        String slug = "rb-" + System.nanoTime() % 1_000_000;
        String bad = body(slug, null).replace("RectorClave123", "sinnumeros");
        assertThat(mvc.post().uri("/api/public/registrations").header("Host", "aulasvirtuales.cloud")
                .contentType(MediaType.APPLICATION_JSON).content(bad)).hasStatus(422);
        assertThat(tenants.findBySlug(slug)).isEmpty();
    }
}
```

- [ ] **Step 5: Ejecutar y ver fallo**

Run: `cd backend && ./mvnw -q test -Dtest=RegistrationFlowTest`
Expected: FAIL (no existe `TenantProvisioning` ni los controladores).

- [ ] **Step 6: Inicializadores de identity y access**

`identity/internal/IdentityTenantInitializer.java`:

```java
package cloud.aulasvirtuales.lms.identity.internal;

import cloud.aulasvirtuales.lms.identity.NewUser;
import cloud.aulasvirtuales.lms.identity.UserAccounts;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.tenancy.TenantInitializer;
import cloud.aulasvirtuales.lms.tenancy.TenantProvisioningContext;
import org.springframework.stereotype.Component;

@Component
public class IdentityTenantInitializer implements TenantInitializer {

    private final UserAccounts accounts;

    public IdentityTenantInitializer(UserAccounts accounts) {
        this.accounts = accounts;
    }

    @Override
    public int getOrder() { return 10; }

    @Override
    public void initialize(TenantProvisioningContext ctx) {
        String local = ctx.adminEmail().substring(0, ctx.adminEmail().indexOf('@')).toLowerCase().replaceAll("[^a-z0-9._-]", "");
        String username = local.isBlank() ? "admin" : local;
        var admin = TenantContext.runAs(ctx.tenantId(), () -> accounts.create(
                new NewUser(username, ctx.adminEmail(), ctx.adminDisplayName(), ctx.adminPassword(), ctx.defaultLocale())));
        ctx.adminUserId(admin.id());
    }
}
```

`access/internal/AccessTenantInitializer.java`:

```java
package cloud.aulasvirtuales.lms.access.internal;

import cloud.aulasvirtuales.lms.access.Permissions;
import cloud.aulasvirtuales.lms.tenancy.TenantInitializer;
import cloud.aulasvirtuales.lms.tenancy.TenantProvisioningContext;
import org.springframework.stereotype.Component;

@Component
public class AccessTenantInitializer implements TenantInitializer {
    private final Permissions permissions;

    public AccessTenantInitializer(Permissions permissions) {
        this.permissions = permissions;
    }

    @Override public int getOrder() { return 20; }

    @Override
    public void initialize(TenantProvisioningContext ctx) {
        permissions.initializeTenant(ctx.tenantId(), ctx.adminUserId());
    }
}
```

- [ ] **Step 7: `TenantProvisioningService`**

```java
package cloud.aulasvirtuales.lms.tenancy.internal.provisioning;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.i18n.Messages;
import cloud.aulasvirtuales.lms.shared.mail.EmailMessage;
import cloud.aulasvirtuales.lms.shared.mail.EmailSender;
import cloud.aulasvirtuales.lms.tenancy.*;
import cloud.aulasvirtuales.lms.tenancy.internal.SlugPolicy;
import cloud.aulasvirtuales.lms.tenancy.internal.domain.Tenant;
import cloud.aulasvirtuales.lms.tenancy.internal.domain.TenantDomain;
import cloud.aulasvirtuales.lms.tenancy.internal.repo.TenantDomainRepository;
import cloud.aulasvirtuales.lms.tenancy.internal.repo.TenantRepository;
import cloud.aulasvirtuales.lms.tenancy.internal.resolve.HostNormalizer;
import cloud.aulasvirtuales.lms.tenancy.internal.resolve.TenantResolver;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class TenantProvisioningService implements TenantProvisioning {

    private static final Logger log = LoggerFactory.getLogger(TenantProvisioningService.class);
    public static final String TXT_PREFIX = "_aulasvirtuales-verify.";
    public static final String TXT_VALUE_PREFIX = "av-verify=";

    private record Created(UUID tenantId, String subdomainHost, String token) { }

    private final TenantRepository tenants;
    private final TenantDomainRepository domains;
    private final SlugPolicy slugs;
    private final TenancyProperties props;
    private final List<TenantInitializer> initializers;
    private final TenantResolver resolver;
    private final EmailSender email;
    private final Messages messages;
    private final TransactionTemplate tx;
    private final SecureRandom random = new SecureRandom();

    public TenantProvisioningService(TenantRepository tenants, TenantDomainRepository domains, SlugPolicy slugs,
                                     TenancyProperties props, List<TenantInitializer> initializers, TenantResolver resolver,
                                     EmailSender email, Messages messages, PlatformTransactionManager txManager) {
        this.tenants = tenants;
        this.domains = domains;
        this.slugs = slugs;
        this.props = props;
        this.initializers = initializers.stream().sorted(Comparator.comparingInt(TenantInitializer::getOrder)).toList();
        this.resolver = resolver;
        this.email = email;
        this.messages = messages;
        this.tx = new TransactionTemplate(txManager);
    }

    @Override
    public boolean isSlugAvailable(String slug) {
        try {
            slugs.validate(slug);
        } catch (DomainException e) {
            return false;
        }
        return !tenants.existsBySlug(slug) && !domains.existsByHostname(slugs.hostnameFor(slug));
    }

    public String generateVerificationToken() {
        byte[] b = new byte[24];
        random.nextBytes(b);
        return TXT_VALUE_PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }

    @Override
    public TenantRegistrationResult register(TenantRegistration r) {
        String slug = r.slug().trim().toLowerCase(Locale.ROOT);
        slugs.validate(slug);
        String custom = r.customDomain() == null || r.customDomain().isBlank() ? null : HostNormalizer.normalize(r.customDomain());
        String base = props.baseDomain();
        if (custom != null && (custom.equals(base) || custom.endsWith("." + base) || !custom.contains("."))) {
            throw new DomainException(ErrorCode.SLUG_INVALID, custom);   // un dominio propio no puede colgar del dominio base
        }

        // 1) Registro global en su propia transacción
        Created created = tx.execute(s -> {
            if (tenants.existsBySlug(slug)) throw new DomainException(ErrorCode.SLUG_TAKEN, slug);
            String host = slugs.hostnameFor(slug);
            if (domains.existsByHostname(host)) throw new DomainException(ErrorCode.SLUG_TAKEN, slug);
            if (custom != null && domains.existsByHostname(custom)) throw new DomainException(ErrorCode.DOMAIN_TAKEN, custom);
            Tenant tenant = tenants.save(new Tenant(slug, r.institutionName().trim(), r.localeOrDefault()));
            domains.save(TenantDomain.subdomain(tenant, host));
            String token = null;
            if (custom != null) {
                token = generateVerificationToken();
                domains.save(TenantDomain.custom(tenant, custom, token));
            }
            return new Created(tenant.getId(), host, token);
        });

        // 2) Inicializadores de módulos (cada uno abre su transacción dentro del contexto del tenant)
        TenantProvisioningContext ctx = new TenantProvisioningContext(created.tenantId(), slug, r.institutionName().trim(),
                r.localeOrDefault(), r.adminEmail().trim(), r.adminPassword(), r.adminDisplayName().trim(), created.subdomainHost());
        try {
            for (TenantInitializer init : initializers) init.initialize(ctx);
        } catch (RuntimeException e) {
            log.warn("Provisioning of tenant {} failed, rolling back: {}", slug, e.toString());
            tx.executeWithoutResult(s -> tenants.deleteById(created.tenantId()));   // ON DELETE CASCADE limpia el resto
            resolver.evict(created.tenantId());
            throw e;
        }
        resolver.evict(created.tenantId());

        String loginUrl = "https://" + created.subdomainHost();
        Locale locale = Locale.forLanguageTag(r.localeOrDefault());
        email.send(new EmailMessage(ctx.adminEmail(),
                messages.get(locale, "mail.welcome-admin.subject", ctx.name()),
                messages.get(locale, "mail.welcome-admin.body", ctx.adminDisplayName(), loginUrl)));

        TenantRegistrationResult.CustomDomainInstructions instructions = custom == null ? null
                : new TenantRegistrationResult.CustomDomainInstructions(custom, "PENDING", TXT_PREFIX + custom, created.token());
        return new TenantRegistrationResult(created.tenantId(), slug, loginUrl, instructions);
    }
}
```

- [ ] **Step 8: Controladores públicos**

`tenancy/internal/web/RegistrationController.java`:

```java
package cloud.aulasvirtuales.lms.tenancy.internal.web;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.tenancy.TenantProvisioning;
import cloud.aulasvirtuales.lms.tenancy.TenantRegistration;
import cloud.aulasvirtuales.lms.tenancy.TenantRegistrationResult;
import cloud.aulasvirtuales.lms.tenancy.internal.SlugPolicy;
import jakarta.validation.Valid;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/public")
public class RegistrationController {

    private final TenantProvisioning provisioning;
    private final SlugPolicy slugs;

    public RegistrationController(TenantProvisioning provisioning, SlugPolicy slugs) {
        this.provisioning = provisioning;
        this.slugs = slugs;
    }

    private static void requirePlatformHost() {
        if (!TenantContext.isPlatform()) throw new DomainException(ErrorCode.NOT_FOUND);
    }

    @PostMapping("/registrations")
    @ResponseStatus(HttpStatus.CREATED)
    public TenantRegistrationResult register(@Valid @RequestBody TenantRegistration body) {
        requirePlatformHost();
        return provisioning.register(body);
    }

    @GetMapping("/slugs/{slug}/availability")
    public Map<String, Object> availability(@PathVariable String slug) {
        requirePlatformHost();
        String s = slug.trim().toLowerCase();
        boolean available = provisioning.isSlugAvailable(s);
        return Map.of("slug", s, "available", available, "hostname", available ? slugs.hostnameFor(s) : "");
    }
}
```

`tenancy/internal/web/PublicTenantController.java`:

```java
package cloud.aulasvirtuales.lms.tenancy.internal.web;

import cloud.aulasvirtuales.lms.tenancy.TenantInfo;
import cloud.aulasvirtuales.lms.tenancy.TenantLookup;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/public")
public class PublicTenantController {

    private final TenantLookup tenants;

    public PublicTenantController(TenantLookup tenants) {
        this.tenants = tenants;
    }

    @GetMapping("/tenant")
    public Map<String, Object> tenant() {
        TenantInfo t = tenants.require();
        return Map.of("id", t.id(), "slug", t.slug(), "name", t.name(), "status", t.status().name(),
                "defaultLocale", t.defaultLocale(), "supportedLocales", t.supportedLocales(),
                "primaryHostname", t.primaryHostname());
    }
}
```

Los métodos de autenticación disponibles se publican en `GET /api/public/auth-methods` (Tarea 8), porque `tenancy` no puede depender de `auth`.

- [ ] **Step 9: Ejecutar tests**

Run: `cd backend && ./mvnw -q test -Dtest='RegistrationFlowTest,ModularityTest'`
Expected: PASS. Si `ModularityTest` acusa ciclo `tenancy ↔ identity`, confirma que `tenancy` solo conoce la interfaz `TenantInitializer`. Si `failedInitializerRollsBackTenant` deja el tenant, revisa que el borrado corra en transacción nueva (el `TransactionTemplate` lo garantiza) y que `app_user.tenant_id` tenga `ON DELETE CASCADE`.

- [ ] **Step 10: Commit**

```bash
git add backend
git commit -m "feat(tenancy): registro de instituciones con subdominio o dominio propio, inicializadores por módulo y admin de plataforma

Co-Authored-By: Claude Fable 5.1 <noreply@anthropic.com>"
```

---

### Task 8: Autenticación — JWT RS256, refresh rotatorio, SPI `AuthMethod`, Spring Security definitivo y límite por IP

**Files:**
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/auth/AuthMethod.java`, `AuthRequest.java`, `AuthOutcome.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/auth/internal/AuthProperties.java`, `JwtKeys.java`, `TokenService.java`, `AuthMethodRegistry.java`, `LocalPasswordAuthMethod.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/auth/internal/domain/RefreshToken.java`, `repo/RefreshTokenRepository.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/auth/internal/web/AuthController.java`, `JwksController.java`, `PublicAuthMethodsController.java`, `AuthDtos.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/auth/internal/security/PrincipalJwtConverter.java`, `ProblemAuthHandlers.java`, `RateLimitFilter.java`, `RateLimitProperties.java`
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/auth/internal/SecurityConfig.java` (sustituir la provisional de la Tarea 2)
- Modify: `backend/src/main/resources/application.yml`, `backend/src/test/resources/application-test.yml` (`app.rate-limit.*`)
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/auth/internal/AuthFlowTest.java`

**Interfaces:**
- Consumes: `UserAccounts` (Tarea 5), `Permissions.rolesOf` (Tarea 6), `PlatformAccounts` (Tarea 7), `TenantContext`, `AuthenticatedPrincipal`, `ProblemAdvice`, `TestFixtures`.
- Produces:
  - `AuthRequest(String login, String password)`; `AuthOutcome(UUID userId, String locale)`; `AuthMethod { String code(); Optional<AuthOutcome> authenticate(AuthRequest req); }` — vacío si el método no aplica al usuario; `DomainException` si aplica y falla.
  - `AuthMethodRegistry.codes() : List<String>`; `authenticate(AuthRequest) : AuthOutcome` (recorre métodos en orden, como `authenticate_user_login` de Moodle).
  - `TokenService`: `TokenPair issueUserTokens(UUID userId, String locale, String userAgent, String ip)`, `String issuePlatformToken(UUID platformUserId)`, `TokenPair refresh(String rawRefresh, String userAgent, String ip)`, `void revoke(String rawRefresh)`, `static String hash(String raw)` (SHA-256 hex); `record TokenPair(String accessToken, String refreshToken, long expiresInSeconds)`.
  - `JwtKeys`: `JwtEncoder encoder()`, `JwtDecoder decoder()`, `String keyId()`, `Map<String,Object> jwks()`.
  - Claims: `sub`=userId, `tid`=tenantId (uuid cero en plataforma), `kind`=`user|platform`, `locale`, `jti`.
  - Autoridades: usuarios `ROLE_USER`; plataforma `PLATFORM_ADMIN`.
  - `RateLimitFilter.clientIp(HttpServletRequest)`.

- [ ] **Step 1: Test del flujo (incluye Review Focus 2 y 3)**

```java
package cloud.aulasvirtuales.lms.auth.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

class AuthFlowTest extends AbstractIntegrationTest {

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;

    TestFixtures.ProvisionedTenant a;
    TestFixtures.ProvisionedTenant b;

    @BeforeEach
    void seed() {
        a = fixtures.provision("auth-a");
        b = fixtures.provision("auth-b");
    }

    private MvcTestResult login(String host, String login, String password) {
        return mvc.post().uri("/api/auth/login").header("Host", host)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"login\":\"%s\",\"password\":\"%s\"}".formatted(login, password)).exchange();
    }

    private static String json(MvcTestResult r, String path) {
        try {
            return JsonPath.read(r.getResponse().getContentAsString(), path).toString();
        } catch (java.io.UnsupportedEncodingException e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    void loginReturnsTokensAndMeWorksOnlyOnSameTenantHost() {
        MvcTestResult r = login(a.host(), a.adminEmail(), a.adminPassword());
        assertThat(r).hasStatusOk();
        String access = json(r, "$.accessToken");
        assertThat(mvc.get().uri("/api/auth/me").header("Host", a.host()).header("Authorization", "Bearer " + access))
                .hasStatusOk().bodyJson().extractingPath("$.email").isEqualTo(a.adminEmail());
        // Review Focus 2: token del tenant A contra host del tenant B → 401
        assertThat(mvc.get().uri("/api/auth/me").header("Host", b.host()).header("Authorization", "Bearer " + access))
                .hasStatus(401);
    }

    @Test
    void wrongPasswordIs401AndLocksAfterFiveAttempts() {
        for (int i = 0; i < 5; i++) {
            assertThat(login(a.host(), a.adminEmail(), "mala")).hasStatus(401);
        }
        assertThat(login(a.host(), a.adminEmail(), a.adminPassword())).hasStatus(423)
                .bodyJson().extractingPath("$.code").isEqualTo("ACCOUNT_LOCKED");
    }

    @Test
    void unknownUserIs401WithSameCodeAsWrongPassword() {
        MvcTestResult unknown = login(a.host(), "nadie@" + a.slug() + ".test", "x");
        MvcTestResult wrong = login(a.host(), a.adminEmail(), "x");
        assertThat(unknown).hasStatus(401);
        assertThat(json(unknown, "$.code")).isEqualTo(json(wrong, "$.code"));
    }

    @Test
    void refreshRotatesAndReuseRevokesFamily() {
        MvcTestResult r = login(a.host(), a.adminEmail(), a.adminPassword());
        String refresh1 = json(r, "$.refreshToken");

        MvcTestResult r2 = mvc.post().uri("/api/auth/refresh").header("Host", a.host())
                .contentType(MediaType.APPLICATION_JSON).content("{\"refreshToken\":\"" + refresh1 + "\"}").exchange();
        assertThat(r2).hasStatusOk();
        String refresh2 = json(r2, "$.refreshToken");
        assertThat(refresh2).isNotEqualTo(refresh1);

        // Review Focus 3: reutilizar el token ya rotado revoca toda la familia
        assertThat(mvc.post().uri("/api/auth/refresh").header("Host", a.host())
                .contentType(MediaType.APPLICATION_JSON).content("{\"refreshToken\":\"" + refresh1 + "\"}"))
                .hasStatus(401);
        assertThat(mvc.post().uri("/api/auth/refresh").header("Host", a.host())
                .contentType(MediaType.APPLICATION_JSON).content("{\"refreshToken\":\"" + refresh2 + "\"}"))
                .hasStatus(401);
    }

    @Test
    void logoutRevokesRefreshToken() {
        MvcTestResult r = login(a.host(), a.adminEmail(), a.adminPassword());
        String access = json(r, "$.accessToken");
        String refresh = json(r, "$.refreshToken");
        assertThat(mvc.post().uri("/api/auth/logout").header("Host", a.host()).header("Authorization", "Bearer " + access)
                .contentType(MediaType.APPLICATION_JSON).content("{\"refreshToken\":\"" + refresh + "\"}")).hasStatus(204);
        assertThat(mvc.post().uri("/api/auth/refresh").header("Host", a.host())
                .contentType(MediaType.APPLICATION_JSON).content("{\"refreshToken\":\"" + refresh + "\"}")).hasStatus(401);
    }

    @Test
    void platformAdminLogsInOnPlatformHostAndUserTokenCannotUsePlatformApi() {
        MvcTestResult p = login("aulasvirtuales.cloud", "root@aulasvirtuales.cloud", "RootPassw0rd!");
        assertThat(p).hasStatusOk();
        String platformToken = json(p, "$.accessToken");
        assertThat(mvc.get().uri("/api/auth/me").header("Host", "aulasvirtuales.cloud").header("Authorization", "Bearer " + platformToken))
                .hasStatusOk().bodyJson().extractingPath("$.kind").isEqualTo("PLATFORM");

        String userToken = json(login(a.host(), a.adminEmail(), a.adminPassword()), "$.accessToken");
        assertThat(mvc.get().uri("/api/auth/me").header("Host", "aulasvirtuales.cloud").header("Authorization", "Bearer " + userToken))
                .hasStatus(401);   // tid ≠ plataforma
    }

    @Test
    void jwksAndAuthMethodsArePublic() {
        assertThat(mvc.get().uri("/.well-known/jwks.json").header("Host", a.host()))
                .hasStatusOk().bodyJson().extractingPath("$.keys[0].kty").isEqualTo("RSA");
        assertThat(mvc.get().uri("/api/public/auth-methods").header("Host", a.host()))
                .hasStatusOk().bodyJson().extractingPath("$.methods[0]").isEqualTo("local");
    }

    @Test
    void protectedEndpointWithoutTokenIs401Problem() {
        assertThat(mvc.get().uri("/api/auth/me").header("Host", a.host()))
                .hasStatus(401).bodyJson().extractingPath("$.code").isEqualTo("UNAUTHORIZED");
    }

    @Test
    void passwordResetRequestIsRateLimitedPerIp() {
        // límite 5/min en perfil test; IP propia para no interferir con otros tests
        int tooMany = 0;
        for (int i = 0; i < 8; i++) {
            MvcTestResult r = mvc.post().uri("/api/auth/password-reset/request").header("Host", a.host())
                    .header("X-Forwarded-For", "203.0.113.9")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"email\":\"nadie@" + a.slug() + ".test\"}").exchange();
            if (r.getResponse().getStatus() == 429) tooMany++;
        }
        assertThat(tooMany).isEqualTo(3);
    }
}
```

- [ ] **Step 2: Ejecutar y ver fallo**

Run: `cd backend && ./mvnw -q test -Dtest=AuthFlowTest`
Expected: FAIL (404 en `/api/auth/login`).

- [ ] **Step 3: SPI `AuthMethod`, método local y registro**

```java
package cloud.aulasvirtuales.lms.auth;

public record AuthRequest(String login, String password) { }
```

```java
package cloud.aulasvirtuales.lms.auth;

import java.util.UUID;

public record AuthOutcome(UUID userId, String locale) { }
```

```java
package cloud.aulasvirtuales.lms.auth;

import java.util.Optional;

public interface AuthMethod {
    String code();
    /** Vacío si este método no aplica al usuario (p.ej. cuenta OIDC). Lanza DomainException si aplica y falla. */
    Optional<AuthOutcome> authenticate(AuthRequest request);
}
```

`auth/internal/LocalPasswordAuthMethod.java` (orden de `authenticate_user_login`: usuario → suspendido → bloqueado → contraseña → contadores):

```java
package cloud.aulasvirtuales.lms.auth.internal;

import cloud.aulasvirtuales.lms.auth.AuthMethod;
import cloud.aulasvirtuales.lms.auth.AuthOutcome;
import cloud.aulasvirtuales.lms.auth.AuthRequest;
import cloud.aulasvirtuales.lms.identity.UserAccount;
import cloud.aulasvirtuales.lms.identity.UserAccounts;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.util.Optional;
import org.springframework.stereotype.Component;

@Component
public class LocalPasswordAuthMethod implements AuthMethod {

    public static final String CODE = "local";
    private final UserAccounts accounts;

    public LocalPasswordAuthMethod(UserAccounts accounts) {
        this.accounts = accounts;
    }

    @Override
    public String code() { return CODE; }

    @Override
    public Optional<AuthOutcome> authenticate(AuthRequest req) {
        Optional<UserAccount> found = accounts.findByLogin(req.login());
        if (found.isEmpty()) return Optional.empty();
        UserAccount u = found.get();
        if (!"LOCAL".equals(u.authMethod())) return Optional.empty();
        if (u.status() == UserAccount.UserStatusView.SUSPENDED) throw new DomainException(ErrorCode.ACCOUNT_SUSPENDED);
        if (u.locked()) throw new DomainException(ErrorCode.ACCOUNT_LOCKED);
        if (!accounts.verifyPassword(u.id(), req.password())) {
            accounts.recordFailure(u.id());
            throw new DomainException(ErrorCode.INVALID_CREDENTIALS);
        }
        accounts.recordSuccess(u.id());
        return Optional.of(new AuthOutcome(u.id(), u.locale()));
    }
}
```

`auth/internal/AuthMethodRegistry.java`:

```java
package cloud.aulasvirtuales.lms.auth.internal;

import cloud.aulasvirtuales.lms.auth.AuthMethod;
import cloud.aulasvirtuales.lms.auth.AuthOutcome;
import cloud.aulasvirtuales.lms.auth.AuthRequest;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Component;

@Component
public class AuthMethodRegistry {

    private final List<AuthMethod> methods;

    public AuthMethodRegistry(List<AuthMethod> methods) {
        this.methods = methods;
    }

    public List<String> codes() {
        return methods.stream().map(AuthMethod::code).toList();
    }

    public AuthOutcome authenticate(AuthRequest req) {
        for (AuthMethod m : methods) {
            Optional<AuthOutcome> outcome = m.authenticate(req);
            if (outcome.isPresent()) return outcome.get();
        }
        throw new DomainException(ErrorCode.INVALID_CREDENTIALS);   // mismo código que contraseña errónea: no revela existencia
    }
}
```

- [ ] **Step 4: Propiedades y claves**

`AuthProperties.java`:

```java
package cloud.aulasvirtuales.lms.auth.internal;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("app.auth")
public record AuthProperties(String issuer, Duration accessTokenTtl, Duration refreshTokenTtl,
                             String privateKeyPem, String keyId, String resetPath) { }
```

Añade a `application.yml` bajo `app.auth`: `reset-path: /reset-password` (lo usa la Tarea 9).

`JwtKeys.java`:

```java
package cloud.aulasvirtuales.lms.auth.internal;

import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.proc.SecurityContext;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateCrtKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.RSAPublicKeySpec;
import java.util.Base64;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.stereotype.Component;

@Component
public class JwtKeys {

    private static final Logger log = LoggerFactory.getLogger(JwtKeys.class);
    private final RSAKey rsaKey;
    private final JwtEncoder encoder;
    private final JwtDecoder decoder;

    public JwtKeys(AuthProperties props) throws Exception {
        KeyPair pair = props.privateKeyPem() == null || props.privateKeyPem().isBlank() ? generate() : parse(props.privateKeyPem());
        this.rsaKey = new RSAKey.Builder((RSAPublicKey) pair.getPublic()).privateKey(pair.getPrivate()).keyID(props.keyId()).build();
        JWKSource<SecurityContext> source = new ImmutableJWKSet<>(new JWKSet(rsaKey));
        this.encoder = new NimbusJwtEncoder(source);
        this.decoder = NimbusJwtDecoder.withPublicKey((RSAPublicKey) pair.getPublic()).build();
    }

    private static KeyPair generate() throws Exception {
        log.warn("AUTH_JWT_PRIVATE_KEY_PEM no configurada: clave RSA efímera (solo desarrollo/pruebas; los tokens mueren al reiniciar)");
        KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
        g.initialize(2048);
        return g.generateKeyPair();
    }

    private static KeyPair parse(String pem) throws Exception {
        String body = pem.replace("-----BEGIN PRIVATE KEY-----", "").replace("-----END PRIVATE KEY-----", "")
                .replace("\\n", "").replaceAll("\\s", "");
        KeyFactory kf = KeyFactory.getInstance("RSA");
        RSAPrivateCrtKey priv = (RSAPrivateCrtKey) kf.generatePrivate(new PKCS8EncodedKeySpec(Base64.getDecoder().decode(body)));
        RSAPublicKey pub = (RSAPublicKey) kf.generatePublic(new RSAPublicKeySpec(priv.getModulus(), priv.getPublicExponent()));
        return new KeyPair(pub, priv);
    }

    public JwtEncoder encoder() { return encoder; }
    public JwtDecoder decoder() { return decoder; }
    public String keyId() { return rsaKey.getKeyID(); }
    public Map<String, Object> jwks() { return new JWKSet(rsaKey.toPublicJWK()).toJSONObject(); }
}
```

- [ ] **Step 5: `RefreshToken` y `TokenService`**

`auth/internal/domain/RefreshToken.java`:

```java
package cloud.aulasvirtuales.lms.auth.internal.domain;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.TenantId;

@Entity
@Table(name = "refresh_token")
public class RefreshToken {
    @Id private UUID id;
    @TenantId @Column(name = "tenant_id", nullable = false) private UUID tenantId;
    @Column(name = "user_id", nullable = false) private UUID userId;
    @Column(name = "token_hash", nullable = false, unique = true) private String tokenHash;
    @Column(name = "family_id", nullable = false) private UUID familyId;
    @Column(name = "expires_at", nullable = false) private Instant expiresAt;
    @Column(name = "revoked_at") private Instant revokedAt;
    @Column(name = "replaced_by") private UUID replacedBy;
    @Column(name = "user_agent") private String userAgent;
    private String ip;
    @Column(name = "created_at", nullable = false, updatable = false) private Instant createdAt = Instant.now();

    protected RefreshToken() { }

    public RefreshToken(UUID userId, String tokenHash, UUID familyId, Instant expiresAt, String userAgent, String ip) {
        this.id = UUID.randomUUID();
        this.userId = userId;
        this.tokenHash = tokenHash;
        this.familyId = familyId;
        this.expiresAt = expiresAt;
        this.userAgent = userAgent;
        this.ip = ip;
    }

    public UUID getId() { return id; }
    public UUID getUserId() { return userId; }
    public UUID getFamilyId() { return familyId; }
    public boolean isRevoked() { return revokedAt != null; }
    public boolean isExpired(Instant now) { return expiresAt.isBefore(now); }
    public void revoke(UUID replacedBy) { this.revokedAt = Instant.now(); this.replacedBy = replacedBy; }
}
```

`auth/internal/repo/RefreshTokenRepository.java`:

```java
package cloud.aulasvirtuales.lms.auth.internal.repo;

import cloud.aulasvirtuales.lms.auth.internal.domain.RefreshToken;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface RefreshTokenRepository extends JpaRepository<RefreshToken, UUID> {
    Optional<RefreshToken> findByTokenHash(String tokenHash);

    @Modifying
    @Query("update RefreshToken t set t.revokedAt = :now where t.familyId = :family and t.revokedAt is null")
    int revokeFamily(@Param("family") UUID family, @Param("now") Instant now);
}
```

`auth/internal/TokenService.java`:

```java
package cloud.aulasvirtuales.lms.auth.internal;

import cloud.aulasvirtuales.lms.auth.internal.domain.RefreshToken;
import cloud.aulasvirtuales.lms.auth.internal.repo.RefreshTokenRepository;
import cloud.aulasvirtuales.lms.identity.UserAccount;
import cloud.aulasvirtuales.lms.identity.UserAccounts;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.UUID;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class TokenService {

    public record TokenPair(String accessToken, String refreshToken, long expiresInSeconds) { }

    private final JwtKeys keys;
    private final AuthProperties props;
    private final RefreshTokenRepository refreshTokens;
    private final UserAccounts accounts;
    private final SecureRandom random = new SecureRandom();

    public TokenService(JwtKeys keys, AuthProperties props, RefreshTokenRepository refreshTokens, UserAccounts accounts) {
        this.keys = keys;
        this.props = props;
        this.refreshTokens = refreshTokens;
        this.accounts = accounts;
    }

    @Transactional
    public TokenPair issueUserTokens(UUID userId, String locale, String userAgent, String ip) {
        return issue(userId, locale, UUID.randomUUID(), userAgent, ip);
    }

    public String issuePlatformToken(UUID platformUserId) {
        return accessToken(platformUserId, TenantContext.PLATFORM, "platform", "es", Duration.ofHours(1));
    }

    @Transactional
    public TokenPair refresh(String rawRefresh, String userAgent, String ip) {
        RefreshToken current = refreshTokens.findByTokenHash(hash(rawRefresh))
                .orElseThrow(() -> new DomainException(ErrorCode.TOKEN_INVALID));
        Instant now = Instant.now();
        if (current.isRevoked()) {                       // reutilización → robo probable → revocar toda la familia
            refreshTokens.revokeFamily(current.getFamilyId(), now);
            throw new DomainException(ErrorCode.TOKEN_INVALID);
        }
        if (current.isExpired(now)) throw new DomainException(ErrorCode.TOKEN_INVALID);
        UserAccount user = accounts.findById(current.getUserId()).orElseThrow(() -> new DomainException(ErrorCode.TOKEN_INVALID));
        if (user.status() != UserAccount.UserStatusView.ACTIVE) throw new DomainException(ErrorCode.TOKEN_INVALID);
        TokenPair pair = issue(user.id(), user.locale(), current.getFamilyId(), userAgent, ip);
        UUID replacement = refreshTokens.findByTokenHash(hash(pair.refreshToken())).orElseThrow().getId();
        current.revoke(replacement);
        return pair;
    }

    @Transactional
    public void revoke(String rawRefresh) {
        refreshTokens.findByTokenHash(hash(rawRefresh)).ifPresent(t -> t.revoke(null));
    }

    private TokenPair issue(UUID userId, String locale, UUID family, String userAgent, String ip) {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        String raw = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        refreshTokens.save(new RefreshToken(userId, hash(raw), family, Instant.now().plus(props.refreshTokenTtl()),
                truncate(userAgent, 300), truncate(ip, 64)));
        String access = accessToken(userId, TenantContext.require(), "user", locale, props.accessTokenTtl());
        return new TokenPair(access, raw, props.accessTokenTtl().toSeconds());
    }

    private String accessToken(UUID subject, UUID tenantId, String kind, String locale, Duration ttl) {
        Instant now = Instant.now();
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer(props.issuer())
                .subject(subject.toString())
                .issuedAt(now)
                .expiresAt(now.plus(ttl))
                .id(UUID.randomUUID().toString())
                .claim("tid", tenantId.toString())
                .claim("kind", kind)
                .claim("locale", locale == null ? "es" : locale)
                .build();
        JwsHeader header = JwsHeader.with(SignatureAlgorithm.RS256).keyId(keys.keyId()).build();
        return keys.encoder().encode(JwtEncoderParameters.from(header, claims)).getTokenValue();
    }

    public static String hash(String raw) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(raw.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(d);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String truncate(String s, int max) {
        return s == null ? null : s.length() <= max ? s : s.substring(0, max);
    }
}
```

- [ ] **Step 6: Seguridad definitiva**

`auth/internal/security/PrincipalJwtConverter.java`:

```java
package cloud.aulasvirtuales.lms.auth.internal.security;

import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.util.List;
import java.util.UUID;
import org.springframework.core.convert.converter.Converter;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.InvalidBearerTokenException;
import org.springframework.stereotype.Component;

@Component
public class PrincipalJwtConverter implements Converter<Jwt, AbstractAuthenticationToken> {

    @Override
    public AbstractAuthenticationToken convert(Jwt jwt) {
        UUID tid = UUID.fromString(jwt.getClaimAsString("tid"));
        if (!tid.equals(TenantContext.currentOrPlatform())) {
            throw new InvalidBearerTokenException("token issued for another tenant");
        }
        String kind = jwt.getClaimAsString("kind");
        AuthenticatedPrincipal.Kind k = "platform".equals(kind) ? AuthenticatedPrincipal.Kind.PLATFORM : AuthenticatedPrincipal.Kind.USER;
        AuthenticatedPrincipal principal = new AuthenticatedPrincipal(UUID.fromString(jwt.getSubject()), tid, k, jwt.getClaimAsString("locale"));
        List<SimpleGrantedAuthority> authorities = k == AuthenticatedPrincipal.Kind.PLATFORM
                ? List.of(new SimpleGrantedAuthority("PLATFORM_ADMIN"))
                : List.of(new SimpleGrantedAuthority("ROLE_USER"));
        return new UsernamePasswordAuthenticationToken(principal, jwt, authorities);
    }
}
```

`auth/internal/security/ProblemAuthHandlers.java` (misma técnica de escritura JSON que `TenantContextFilter`):

```java
package cloud.aulasvirtuales.lms.auth.internal.security;

import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.error.ProblemAdvice;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.stereotype.Component;

@Component
public class ProblemAuthHandlers implements AuthenticationEntryPoint, AccessDeniedHandler {

    private final ProblemAdvice problems;

    public ProblemAuthHandlers(ProblemAdvice problems) {
        this.problems = problems;
    }

    @Override
    public void commence(HttpServletRequest req, HttpServletResponse res, AuthenticationException e) throws IOException {
        problems.write(res, problems.problem(ErrorCode.UNAUTHORIZED));
    }

    @Override
    public void handle(HttpServletRequest req, HttpServletResponse res, AccessDeniedException e) throws IOException {
        problems.write(res, problems.problem(ErrorCode.FORBIDDEN));
    }
}
```

`auth/internal/security/RateLimitProperties.java` y `RateLimitFilter.java` (límites por minuto y por IP, configurables; en `test` se suben a 1000 salvo el de recuperación de contraseña para poder probar el 429 sin que la suite se bloquee a sí misma):

```java
package cloud.aulasvirtuales.lms.auth.internal.security;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("app.rate-limit")
public record RateLimitProperties(int loginPerMinute, int refreshPerMinute, int registrationsPerMinute, int passwordResetPerMinute) { }
```

Añade a `application.yml` bajo `app`:

```yaml
  rate-limit:
    login-per-minute: 20
    refresh-per-minute: 60
    registrations-per-minute: 5
    password-reset-per-minute: 5
```

y a `application-test.yml` bajo `app`:

```yaml
  rate-limit:
    login-per-minute: 1000
    refresh-per-minute: 1000
    registrations-per-minute: 1000
    password-reset-per-minute: 5
```

```java
package cloud.aulasvirtuales.lms.auth.internal.security;

import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.error.ProblemAdvice;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.ProblemDetail;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 20)
public class RateLimitFilter extends OncePerRequestFilter {

    /** path exacto → peticiones por minuto y por IP (por instancia; con clúster pasar a Redis). */
    private final Map<String, Integer> limits;
    private final Cache<String, AtomicInteger> counters = Caffeine.newBuilder()
            .expireAfterWrite(Duration.ofMinutes(1)).maximumSize(200_000).build();
    private final ProblemAdvice problems;

    public RateLimitFilter(ProblemAdvice problems, RateLimitProperties props) {
        this.problems = problems;
        this.limits = Map.of(
                "/api/auth/login", props.loginPerMinute(),
                "/api/auth/refresh", props.refreshPerMinute(),
                "/api/public/registrations", props.registrationsPerMinute(),
                "/api/auth/password-reset/request", props.passwordResetPerMinute());
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !"POST".equals(request.getMethod()) || !limits.containsKey(request.getRequestURI());
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws ServletException, IOException {
        String key = req.getRequestURI() + "|" + clientIp(req);
        int count = counters.get(key, k -> new AtomicInteger()).incrementAndGet();
        if (count > limits.get(req.getRequestURI())) {
            ProblemDetail pd = problems.problem(ErrorCode.RATE_LIMITED);
            res.setHeader("Retry-After", "60");
            problems.write(res, pd);
            return;
        }
        chain.doFilter(req, res);
    }

    public static String clientIp(HttpServletRequest req) {
        String xff = req.getHeader("X-Forwarded-For");
        return xff == null || xff.isBlank() ? req.getRemoteAddr() : xff.split(",")[0].trim();
    }
}
```

`auth/internal/SecurityConfig.java` (sustituye la provisional):

```java
package cloud.aulasvirtuales.lms.auth.internal;

import cloud.aulasvirtuales.lms.auth.internal.security.PrincipalJwtConverter;
import cloud.aulasvirtuales.lms.auth.internal.security.ProblemAuthHandlers;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;

@Configuration
@EnableMethodSecurity
public class SecurityConfig {

    @Bean
    SecurityFilterChain api(HttpSecurity http, JwtKeys keys, PrincipalJwtConverter converter, ProblemAuthHandlers handlers) throws Exception {
        return http
                .csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(a -> a
                        .requestMatchers("/api/public/**", "/.well-known/**", "/internal/**",
                                "/actuator/health/**", "/actuator/info", "/v3/api-docs/**", "/swagger-ui/**", "/swagger-ui.html").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/auth/login", "/api/auth/refresh",
                                "/api/auth/password-reset/request", "/api/auth/password-reset/confirm").permitAll()
                        .requestMatchers("/api/platform/**").hasAuthority("PLATFORM_ADMIN")
                        .anyRequest().authenticated())
                .oauth2ResourceServer(o -> o
                        .jwt(j -> j.decoder(keys.decoder()).jwtAuthenticationConverter(converter))
                        .authenticationEntryPoint(handlers)
                        .accessDeniedHandler(handlers))
                .exceptionHandling(e -> e.authenticationEntryPoint(handlers).accessDeniedHandler(handlers))
                .build();
    }
}
```

- [ ] **Step 7: Controladores**

`auth/internal/web/AuthDtos.java`:

```java
package cloud.aulasvirtuales.lms.auth.internal.web;

import jakarta.validation.constraints.NotBlank;
import java.util.List;

public final class AuthDtos {
    private AuthDtos() { }
    public record LoginRequest(@NotBlank(message = "{validation.required}") String login,
                               @NotBlank(message = "{validation.required}") String password) { }
    public record RefreshRequest(@NotBlank(message = "{validation.required}") String refreshToken) { }
    public record TokenResponse(String accessToken, String refreshToken, String tokenType, long expiresIn) { }
    public record MeResponse(String id, String kind, String email, String displayName, String locale, List<String> roles) { }
}
```

`auth/internal/web/AuthController.java`:

```java
package cloud.aulasvirtuales.lms.auth.internal.web;

import cloud.aulasvirtuales.lms.access.Permissions;
import cloud.aulasvirtuales.lms.auth.AuthOutcome;
import cloud.aulasvirtuales.lms.auth.AuthRequest;
import cloud.aulasvirtuales.lms.auth.internal.AuthMethodRegistry;
import cloud.aulasvirtuales.lms.auth.internal.TokenService;
import cloud.aulasvirtuales.lms.auth.internal.security.RateLimitFilter;
import cloud.aulasvirtuales.lms.identity.UserAccount;
import cloud.aulasvirtuales.lms.identity.UserAccounts;
import cloud.aulasvirtuales.lms.platform.PlatformAccount;
import cloud.aulasvirtuales.lms.platform.PlatformAccounts;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/auth")
public class AuthController {

    private final AuthMethodRegistry methods;
    private final TokenService tokens;
    private final UserAccounts accounts;
    private final PlatformAccounts platformAccounts;
    private final Permissions permissions;

    public AuthController(AuthMethodRegistry methods, TokenService tokens, UserAccounts accounts,
                          PlatformAccounts platformAccounts, Permissions permissions) {
        this.methods = methods;
        this.tokens = tokens;
        this.accounts = accounts;
        this.platformAccounts = platformAccounts;
        this.permissions = permissions;
    }

    @PostMapping("/login")
    public AuthDtos.TokenResponse login(@Valid @RequestBody AuthDtos.LoginRequest body, HttpServletRequest req) {
        if (TenantContext.isPlatform()) {
            PlatformAccount p = platformAccounts.authenticate(body.login(), body.password())
                    .orElseThrow(() -> new DomainException(ErrorCode.INVALID_CREDENTIALS));
            return new AuthDtos.TokenResponse(tokens.issuePlatformToken(p.id()), null, "Bearer", 3600);
        }
        AuthOutcome outcome = methods.authenticate(new AuthRequest(body.login(), body.password()));
        TokenService.TokenPair pair = tokens.issueUserTokens(outcome.userId(), outcome.locale(),
                req.getHeader("User-Agent"), RateLimitFilter.clientIp(req));
        return new AuthDtos.TokenResponse(pair.accessToken(), pair.refreshToken(), "Bearer", pair.expiresInSeconds());
    }

    @PostMapping("/refresh")
    public AuthDtos.TokenResponse refresh(@Valid @RequestBody AuthDtos.RefreshRequest body, HttpServletRequest req) {
        if (TenantContext.isPlatform()) throw new DomainException(ErrorCode.TOKEN_INVALID);
        TokenService.TokenPair pair = tokens.refresh(body.refreshToken(), req.getHeader("User-Agent"), RateLimitFilter.clientIp(req));
        return new AuthDtos.TokenResponse(pair.accessToken(), pair.refreshToken(), "Bearer", pair.expiresInSeconds());
    }

    @PostMapping("/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void logout(@RequestBody(required = false) AuthDtos.RefreshRequest body) {
        if (body != null && body.refreshToken() != null && !TenantContext.isPlatform()) tokens.revoke(body.refreshToken());
    }

    @GetMapping("/me")
    public AuthDtos.MeResponse me() {
        AuthenticatedPrincipal p = AuthenticatedPrincipal.current();
        if (p.kind() == AuthenticatedPrincipal.Kind.PLATFORM) {
            PlatformAccount acc = platformAccounts.findById(p.userId()).orElseThrow(() -> new DomainException(ErrorCode.UNAUTHORIZED));
            return new AuthDtos.MeResponse(acc.id().toString(), "PLATFORM", acc.email(), acc.email(), "es", List.of("PLATFORM_ADMIN"));
        }
        UserAccount u = accounts.findById(p.userId()).orElseThrow(() -> new DomainException(ErrorCode.UNAUTHORIZED));
        return new AuthDtos.MeResponse(u.id().toString(), "USER", u.email(), u.displayName(), u.locale(), permissions.rolesOf(u.id()));
    }
}
```

`auth/internal/web/JwksController.java` y `PublicAuthMethodsController.java`:

```java
package cloud.aulasvirtuales.lms.auth.internal.web;

import cloud.aulasvirtuales.lms.auth.internal.JwtKeys;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class JwksController {
    private final JwtKeys keys;
    public JwksController(JwtKeys keys) { this.keys = keys; }

    @GetMapping("/.well-known/jwks.json")
    public Map<String, Object> jwks() { return keys.jwks(); }
}
```

```java
package cloud.aulasvirtuales.lms.auth.internal.web;

import cloud.aulasvirtuales.lms.auth.internal.AuthMethodRegistry;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class PublicAuthMethodsController {
    private final AuthMethodRegistry registry;
    public PublicAuthMethodsController(AuthMethodRegistry registry) { this.registry = registry; }

    @GetMapping("/api/public/auth-methods")
    public Map<String, List<String>> methods() { return Map.of("methods", registry.codes()); }
}
```

- [ ] **Step 8: Ejecutar tests**

Run: `cd backend && ./mvnw -q test -Dtest='AuthFlowTest,ProblemAdviceTest,RegistrationFlowTest,TenantResolutionTest,ModularityTest'`
Expected: PASS salvo `passwordResetRequestIsRateLimitedPerIp`, que devuelve 404 hasta la Tarea 9 (el filtro cuenta igual, pero el endpoint aún no existe): márcalo con `@Disabled("hasta Tarea 9")` y quita la anotación en la Tarea 9. Fallos probables: (a) si `wrongPasswordIs401AndLocksAfterFiveAttempts` no bloquea, confirma que `recordFailure` corre en `REQUIRES_NEW` **antes** de lanzar la excepción; (b) si `TenantResolutionTest` y `ProblemAdviceTest` dan 401, sus controladores de prueba cuelgan de `/api/public/**`; (c) `ModularityTest`: `auth` depende de `identity`, `platform`, `access`, `tenancy`, `shared`; ninguno debe importar `auth`.

- [ ] **Step 9: Commit**

```bash
git add backend
git commit -m "feat(auth): login local con JWT RS256, refresh rotatorio, SPI AuthMethod y seguridad stateless

Co-Authored-By: Claude Fable 5.1 <noreply@anthropic.com>"
```

---

### Task 9: Recuperación y cambio de contraseña con correo localizado

**Files:**
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/auth/internal/domain/PasswordResetToken.java`, `repo/PasswordResetTokenRepository.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/auth/internal/PasswordResetService.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/auth/internal/web/PasswordController.java`
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/auth/internal/PasswordResetFlowTest.java`

**Interfaces:**
- Consumes: `UserAccounts.findByLogin/changePassword/verifyPassword`, `TenantLookup.require()`, `EmailSender`, `Messages`, `AuthProperties.resetPath()`, `TokenService.hash`, `RecordingEmailSender`.
- Produces: `PasswordResetService.request(String email)` (siempre silencioso), `confirm(String rawToken, String newPassword)`; endpoints `POST /api/auth/password-reset/request {email}` → 202, `POST /api/auth/password-reset/confirm {token,newPassword}` → 204, `POST /api/auth/password/change {currentPassword,newPassword}` → 204 (autenticado).

- [ ] **Step 1: Test**

```java
package cloud.aulasvirtuales.lms.auth.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.support.RecordingEmailSender;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import com.jayway.jsonpath.JsonPath;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

class PasswordResetFlowTest extends AbstractIntegrationTest {

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;
    @Autowired RecordingEmailSender mails;

    TestFixtures.ProvisionedTenant t;

    @BeforeEach
    void seed() { t = fixtures.provision("pwd"); mails.clear(); }

    private int login(String password) {
        return mvc.post().uri("/api/auth/login").header("Host", t.host()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"login\":\"%s\",\"password\":\"%s\"}".formatted(t.adminEmail(), password)).exchange()
                .getResponse().getStatus();
    }

    private String accessToken(String password) throws Exception {
        String body = mvc.post().uri("/api/auth/login").header("Host", t.host()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"login\":\"%s\",\"password\":\"%s\"}".formatted(t.adminEmail(), password)).exchange()
                .getResponse().getContentAsString();
        return JsonPath.read(body, "$.accessToken");
    }

    @Test
    void requestSendsLocalizedMailAndConfirmChangesPassword() {
        assertThat(mvc.post().uri("/api/auth/password-reset/request").header("Host", t.host())
                .header("Accept-Language", "en").contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"" + t.adminEmail() + "\"}")).hasStatus(202);
        assertThat(mails.sent()).hasSize(1);
        var mail = mails.sent().get(0);
        assertThat(mail.subject()).startsWith("Reset your password");
        Matcher m = Pattern.compile("https://" + Pattern.quote(t.host()) + "/reset-password\\?token=([A-Za-z0-9_-]+)").matcher(mail.body());
        assertThat(m.find()).isTrue();
        String token = m.group(1);

        assertThat(mvc.post().uri("/api/auth/password-reset/confirm").header("Host", t.host())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"token\":\"" + token + "\",\"newPassword\":\"NuevaClave456\"}")).hasStatus(204);
        assertThat(login("NuevaClave456")).isEqualTo(200);
        assertThat(login(t.adminPassword())).isEqualTo(401);
        // un solo uso
        assertThat(mvc.post().uri("/api/auth/password-reset/confirm").header("Host", t.host())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"token\":\"" + token + "\",\"newPassword\":\"OtraClave789\"}")).hasStatus(401);
    }

    @Test
    void unknownEmailIsSilently202WithoutMail() {
        assertThat(mvc.post().uri("/api/auth/password-reset/request").header("Host", t.host())
                .contentType(MediaType.APPLICATION_JSON).content("{\"email\":\"nadie@" + t.slug() + ".test\"}")).hasStatus(202);
        assertThat(mails.sent()).isEmpty();
    }

    @Test
    void changePasswordRequiresCurrentPasswordAndPolicy() throws Exception {
        String access = accessToken(t.adminPassword());
        assertThat(mvc.post().uri("/api/auth/password/change").header("Host", t.host()).header("Authorization", "Bearer " + access)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"currentPassword\":\"mal\",\"newPassword\":\"NuevaClave456\"}")).hasStatus(401);
        assertThat(mvc.post().uri("/api/auth/password/change").header("Host", t.host()).header("Authorization", "Bearer " + access)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"currentPassword\":\"%s\",\"newPassword\":\"corta\"}".formatted(t.adminPassword()))).hasStatus(422);
        assertThat(mvc.post().uri("/api/auth/password/change").header("Host", t.host()).header("Authorization", "Bearer " + access)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"currentPassword\":\"%s\",\"newPassword\":\"NuevaClave456\"}".formatted(t.adminPassword()))).hasStatus(204);
        assertThat(login("NuevaClave456")).isEqualTo(200);
    }
}
```

- [ ] **Step 2: Ejecutar y ver fallo**

Run: `cd backend && ./mvnw -q test -Dtest=PasswordResetFlowTest`
Expected: FAIL (404).

- [ ] **Step 3: Entidad, repositorio, servicio y controlador**

`PasswordResetToken.java`:

```java
package cloud.aulasvirtuales.lms.auth.internal.domain;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.TenantId;

@Entity
@Table(name = "password_reset_token")
public class PasswordResetToken {
    @Id private UUID id;
    @TenantId @Column(name = "tenant_id", nullable = false) private UUID tenantId;
    @Column(name = "user_id", nullable = false) private UUID userId;
    @Column(name = "token_hash", nullable = false, unique = true) private String tokenHash;
    @Column(name = "expires_at", nullable = false) private Instant expiresAt;
    @Column(name = "used_at") private Instant usedAt;
    @Column(name = "created_at", nullable = false, updatable = false) private Instant createdAt = Instant.now();

    protected PasswordResetToken() { }

    public PasswordResetToken(UUID userId, String tokenHash, Instant expiresAt) {
        this.id = UUID.randomUUID();
        this.userId = userId;
        this.tokenHash = tokenHash;
        this.expiresAt = expiresAt;
    }

    public UUID getUserId() { return userId; }
    public boolean isUsable(Instant now) { return usedAt == null && expiresAt.isAfter(now); }
    public void markUsed() { this.usedAt = Instant.now(); }
}
```

```java
package cloud.aulasvirtuales.lms.auth.internal.repo;

import cloud.aulasvirtuales.lms.auth.internal.domain.PasswordResetToken;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface PasswordResetTokenRepository extends JpaRepository<PasswordResetToken, UUID> {
    Optional<PasswordResetToken> findByTokenHash(String tokenHash);
}
```

`PasswordResetService.java`:

```java
package cloud.aulasvirtuales.lms.auth.internal;

import cloud.aulasvirtuales.lms.auth.internal.domain.PasswordResetToken;
import cloud.aulasvirtuales.lms.auth.internal.repo.PasswordResetTokenRepository;
import cloud.aulasvirtuales.lms.identity.UserAccount;
import cloud.aulasvirtuales.lms.identity.UserAccounts;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.i18n.Messages;
import cloud.aulasvirtuales.lms.shared.mail.EmailMessage;
import cloud.aulasvirtuales.lms.shared.mail.EmailSender;
import cloud.aulasvirtuales.lms.tenancy.TenantInfo;
import cloud.aulasvirtuales.lms.tenancy.TenantLookup;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Locale;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class PasswordResetService {

    private final PasswordResetTokenRepository tokens;
    private final UserAccounts accounts;
    private final TenantLookup tenants;
    private final EmailSender email;
    private final Messages messages;
    private final AuthProperties props;
    private final SecureRandom random = new SecureRandom();

    public PasswordResetService(PasswordResetTokenRepository tokens, UserAccounts accounts, TenantLookup tenants,
                                EmailSender email, Messages messages, AuthProperties props) {
        this.tokens = tokens;
        this.accounts = accounts;
        this.tenants = tenants;
        this.email = email;
        this.messages = messages;
        this.props = props;
    }

    @Transactional
    public void request(String emailAddress) {
        accounts.findByLogin(emailAddress).filter(u -> u.status() == UserAccount.UserStatusView.ACTIVE).ifPresent(user -> {
            byte[] b = new byte[32];
            random.nextBytes(b);
            String raw = Base64.getUrlEncoder().withoutPadding().encodeToString(b);
            tokens.save(new PasswordResetToken(user.id(), TokenService.hash(raw), Instant.now().plus(Duration.ofHours(1))));
            TenantInfo t = tenants.require();
            String link = "https://" + t.primaryHostname() + props.resetPath() + "?token=" + raw;
            Locale locale = LocaleContextHolder.getLocale();
            email.send(new EmailMessage(user.email(),
                    messages.get(locale, "mail.password-reset.subject", t.name()),
                    messages.get(locale, "mail.password-reset.body", user.displayName(), link)));
        });
    }

    @Transactional
    public void confirm(String rawToken, String newPassword) {
        PasswordResetToken token = tokens.findByTokenHash(TokenService.hash(rawToken))
                .filter(t -> t.isUsable(Instant.now()))
                .orElseThrow(() -> new DomainException(ErrorCode.TOKEN_INVALID));
        accounts.changePassword(token.getUserId(), newPassword);
        token.markUsed();
    }
}
```

`PasswordController.java`:

```java
package cloud.aulasvirtuales.lms.auth.internal.web;

import cloud.aulasvirtuales.lms.auth.internal.PasswordResetService;
import cloud.aulasvirtuales.lms.identity.UserAccounts;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/auth")
public class PasswordController {

    public record ResetRequest(@NotBlank(message = "{validation.required}") @Email(message = "{validation.email}") String email) { }
    public record ResetConfirm(@NotBlank(message = "{validation.required}") String token,
                               @NotBlank(message = "{validation.required}") String newPassword) { }
    public record ChangeRequest(@NotBlank(message = "{validation.required}") String currentPassword,
                                @NotBlank(message = "{validation.required}") String newPassword) { }

    private final PasswordResetService resets;
    private final UserAccounts accounts;

    public PasswordController(PasswordResetService resets, UserAccounts accounts) {
        this.resets = resets;
        this.accounts = accounts;
    }

    @PostMapping("/password-reset/request")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public void request(@Valid @RequestBody ResetRequest body) { resets.request(body.email()); }

    @PostMapping("/password-reset/confirm")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void confirm(@Valid @RequestBody ResetConfirm body) { resets.confirm(body.token(), body.newPassword()); }

    @PostMapping("/password/change")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void change(@Valid @RequestBody ChangeRequest body) {
        AuthenticatedPrincipal p = AuthenticatedPrincipal.current();
        if (p.kind() != AuthenticatedPrincipal.Kind.USER) throw new DomainException(ErrorCode.FORBIDDEN);
        if (!accounts.verifyPassword(p.userId(), body.currentPassword())) throw new DomainException(ErrorCode.INVALID_CREDENTIALS);
        accounts.changePassword(p.userId(), body.newPassword());
    }
}
```

- [ ] **Step 4: Ejecutar tests**

Quita el `@Disabled` de `AuthFlowTest.passwordResetRequestIsRateLimitedPerIp` (Tarea 8).

Run: `cd backend && ./mvnw -q test -Dtest='PasswordResetFlowTest,AuthFlowTest'`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add backend
git commit -m "feat(auth): recuperación y cambio de contraseña con tokens de un solo uso y correo localizado

Co-Authored-By: Claude Fable 5.1 <noreply@anthropic.com>"
```

---

### Task 10: Administración del tenant y de la plataforma — dominios propios con verificación DNS, TLS bajo demanda, usuarios, roles, ajustes y gestión de tenants

**Files:**
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/tenancy/DnsVerifier.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/tenancy/internal/domains/JndiDnsVerifier.java`, `DomainService.java`, `DomainView.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/tenancy/internal/web/TenantDomainController.java`, `TlsAllowController.java`, `TenantSettingsController.java`, `PlatformTenantController.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/tenancy/internal/TenantAdminService.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/identity/internal/web/TenantUserController.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/access/internal/web/TenantRoleController.java`
- Modify: `backend/src/main/resources/application.yml` (`app.internal-token: ${INTERNAL_TOKEN:}`)
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/support/StubDnsVerifier.java`
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/tenancy/internal/domains/DomainAdminFlowTest.java`
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/identity/internal/web/TenantUserAdminTest.java`
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/tenancy/internal/web/PlatformTenantAdminTest.java`

**Interfaces:**
- Consumes: `TenantDomainRepository`, `TenantRepository`, `TenantResolver.evict`, `TenantProvisioningService.generateVerificationToken/TXT_PREFIX`, `UserAccounts`, `Permissions`, `PermissionGuard` (`@perm`), `TestFixtures`.
- Produces:
  - `DnsVerifier { List<String> txtRecords(String fqdn); }` (API pública de `tenancy`).
  - `DomainView(UUID id, String hostname, String kind, boolean primary, String verificationStatus, String txtRecordName, String txtRecordValue, Instant verifiedAt)`.
  - `DomainService`: `List<DomainView> list()`, `DomainView addCustom(String hostname)`, `DomainView verify(UUID id)`, `DomainView setPrimary(UUID id)`, `void remove(UUID id)`, `boolean isTlsAllowed(String hostname)`.
  - `TenantAdminService`: `TenantInfo updateSettings(String name, String defaultLocale, List<String> supportedLocales, Map<String,Object> settings)`, `Page<TenantInfo> listAll(Pageable)`, `TenantInfo setStatus(UUID tenantId, TenantStatus status)`.
  - Endpoints: ver spec §10. Guardas: dominios `@perm.has('tenant:domains:manage')`, ajustes `@perm.has('tenant:settings:manage')`, usuarios `users:view`/`users:manage`, roles `roles:manage`; plataforma `hasAuthority('PLATFORM_ADMIN')` (ya en `SecurityConfig`).
  - Test support: `StubDnsVerifier` (`@Primary`) con `Map<String, List<String>> records` mutable.

- [ ] **Step 1: Soporte de test — `StubDnsVerifier`**

```java
package cloud.aulasvirtuales.lms.support;

import cloud.aulasvirtuales.lms.tenancy.DnsVerifier;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;

@Component
@Primary
public class StubDnsVerifier implements DnsVerifier {
    public final Map<String, List<String>> records = new ConcurrentHashMap<>();

    @Override
    public List<String> txtRecords(String fqdn) {
        return records.getOrDefault(fqdn.toLowerCase(), List.of());
    }
}
```

- [ ] **Step 2: Test de dominios (incluye Review Focus 4)**

```java
package cloud.aulasvirtuales.lms.tenancy.internal.domains;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.support.StubDnsVerifier;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import com.jayway.jsonpath.JsonPath;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

class DomainAdminFlowTest extends AbstractIntegrationTest {

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;
    @Autowired StubDnsVerifier dns;

    TestFixtures.ProvisionedTenant a;
    TestFixtures.ProvisionedTenant b;
    String tokenA;
    String tokenB;

    @BeforeEach
    void seed() throws Exception {
        a = fixtures.provision("dom-a");
        b = fixtures.provision("dom-b");
        tokenA = token(a);
        tokenB = token(b);
    }

    private String token(TestFixtures.ProvisionedTenant t) throws Exception {
        String body = mvc.post().uri("/api/auth/login").header("Host", t.host()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"login\":\"%s\",\"password\":\"%s\"}".formatted(t.adminEmail(), t.adminPassword())).exchange()
                .getResponse().getContentAsString();
        return JsonPath.read(body, "$.accessToken");
    }

    private MvcTestResult addDomain(TestFixtures.ProvisionedTenant t, String token, String hostname) {
        return mvc.post().uri("/api/tenant/domains").header("Host", t.host()).header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content("{\"hostname\":\"" + hostname + "\"}").exchange();
    }

    @Test
    void customDomainLifecycle() throws Exception {
        String custom = "campus-" + a.slug() + ".edu";
        MvcTestResult created = addDomain(a, tokenA, custom.toUpperCase());
        assertThat(created).hasStatus(201).bodyJson().extractingPath("$.verificationStatus").isEqualTo("PENDING");
        String id = JsonPath.read(created.getResponse().getContentAsString(), "$.id");
        String txtName = JsonPath.read(created.getResponse().getContentAsString(), "$.txtRecordName");
        String txtValue = JsonPath.read(created.getResponse().getContentAsString(), "$.txtRecordValue");
        assertThat(txtName).isEqualTo("_aulasvirtuales-verify." + custom);

        // sin registro TXT → 422 y sigue PENDING; TLS no permitido
        assertThat(mvc.post().uri("/api/tenant/domains/" + id + "/verify").header("Host", a.host()).header("Authorization", "Bearer " + tokenA))
                .hasStatus(422).bodyJson().extractingPath("$.code").isEqualTo("DOMAIN_VERIFICATION_FAILED");
        assertThat(mvc.get().uri("/internal/tls/allow?domain=" + custom).header("Host", "10.0.0.1")).hasStatus(403);

        // con TXT correcto → VERIFIED, TLS permitido y el host resuelve
        dns.records.put(txtName, List.of("v=spf1 -all", txtValue));
        assertThat(mvc.post().uri("/api/tenant/domains/" + id + "/verify").header("Host", a.host()).header("Authorization", "Bearer " + tokenA))
                .hasStatusOk().bodyJson().extractingPath("$.verificationStatus").isEqualTo("VERIFIED");
        assertThat(mvc.get().uri("/internal/tls/allow?domain=" + custom).header("Host", "10.0.0.1")).hasStatusOk();
        assertThat(mvc.get().uri("/api/public/tenant").header("Host", custom)).hasStatusOk()
                .bodyJson().extractingPath("$.slug").isEqualTo(a.slug());

        // primario → primaryHostname cambia
        assertThat(mvc.post().uri("/api/tenant/domains/" + id + "/primary").header("Host", a.host()).header("Authorization", "Bearer " + tokenA))
                .hasStatusOk().bodyJson().extractingPath("$.primary").isEqualTo(true);
        assertThat(mvc.get().uri("/api/public/tenant").header("Host", a.host())).bodyJson()
                .extractingPath("$.primaryHostname").isEqualTo(custom);

        // Review Focus 4: otro tenant no puede registrar el mismo dominio
        assertThat(addDomain(b, tokenB, custom)).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("DOMAIN_TAKEN");

        // no se puede quitar el dominio primario
        assertThat(mvc.delete().uri("/api/tenant/domains/" + id).header("Host", a.host()).header("Authorization", "Bearer " + tokenA))
                .hasStatus(409);
    }

    @Test
    void wildcardSubdomainsAreAlwaysTlsAllowedAndUnknownAreNot() {
        assertThat(mvc.get().uri("/internal/tls/allow?domain=cualquiera.aulasvirtuales.cloud").header("Host", "10.0.0.1")).hasStatusOk();
        assertThat(mvc.get().uri("/internal/tls/allow?domain=aulasvirtuales.cloud").header("Host", "10.0.0.1")).hasStatusOk();
        assertThat(mvc.get().uri("/internal/tls/allow?domain=evil.example.com").header("Host", "10.0.0.1")).hasStatus(403);
    }

    @Test
    void baseDomainCannotBeRegisteredAsCustom() {
        assertThat(addDomain(a, tokenA, "otro.aulasvirtuales.cloud")).hasStatus(422);
    }

    @Test
    void domainEndpointsRequireCapability() throws Exception {
        mvc.post().uri("/api/tenant/users").header("Host", a.host()).header("Authorization", "Bearer " + tokenA)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"username\":\"plain\",\"email\":\"plain@" + a.slug() + ".test\",\"displayName\":\"Plain\",\"password\":\"ClavePlain123\",\"locale\":\"es\"}").exchange();
        String plainToken = JsonPath.read(mvc.post().uri("/api/auth/login").header("Host", a.host()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"login\":\"plain\",\"password\":\"ClavePlain123\"}").exchange().getResponse().getContentAsString(), "$.accessToken");
        assertThat(mvc.get().uri("/api/tenant/domains").header("Host", a.host()).header("Authorization", "Bearer " + plainToken))
                .hasStatus(403).bodyJson().extractingPath("$.code").isEqualTo("FORBIDDEN");
    }
}
```

- [ ] **Step 3: Ejecutar y ver fallo**

Run: `cd backend && ./mvnw -q test -Dtest=DomainAdminFlowTest`
Expected: FAIL (404 en `/api/tenant/domains`).

- [ ] **Step 4: `DnsVerifier`, `DomainService`, controladores de dominios y TLS**

`tenancy/DnsVerifier.java`:

```java
package cloud.aulasvirtuales.lms.tenancy;

import java.util.List;

public interface DnsVerifier {
    /** Registros TXT del nombre completo (sin punto final). Lista vacía si no existe. */
    List<String> txtRecords(String fqdn);
}
```

`tenancy/internal/domains/JndiDnsVerifier.java`:

```java
package cloud.aulasvirtuales.lms.tenancy.internal.domains;

import cloud.aulasvirtuales.lms.tenancy.DnsVerifier;
import java.util.ArrayList;
import java.util.Hashtable;
import java.util.List;
import javax.naming.Context;
import javax.naming.NamingEnumeration;
import javax.naming.NamingException;
import javax.naming.directory.Attribute;
import javax.naming.directory.Attributes;
import javax.naming.directory.DirContext;
import javax.naming.directory.InitialDirContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

@Component
public class JndiDnsVerifier implements DnsVerifier {
    private static final Logger log = LoggerFactory.getLogger(JndiDnsVerifier.class);

    @Override
    public List<String> txtRecords(String fqdn) {
        Hashtable<String, String> env = new Hashtable<>();
        env.put(Context.INITIAL_CONTEXT_FACTORY, "com.sun.jndi.dns.DnsContextFactory");
        env.put("com.sun.jndi.dns.timeout.initial", "2000");
        env.put("com.sun.jndi.dns.timeout.retries", "2");
        List<String> out = new ArrayList<>();
        try {
            DirContext ctx = new InitialDirContext(env);
            try {
                Attributes attrs = ctx.getAttributes(fqdn, new String[] {"TXT"});
                Attribute txt = attrs.get("TXT");
                if (txt != null) {
                    NamingEnumeration<?> values = txt.getAll();
                    while (values.hasMore()) {
                        String v = String.valueOf(values.next());
                        if (v.startsWith("\"") && v.endsWith("\"")) v = v.substring(1, v.length() - 1);
                        out.add(v.replace("\" \"", ""));
                    }
                }
            } finally {
                ctx.close();
            }
        } catch (NamingException e) {
            log.debug("DNS TXT lookup for {} failed: {}", fqdn, e.toString());
        }
        return out;
    }
}
```

`tenancy/internal/domains/DomainView.java`:

```java
package cloud.aulasvirtuales.lms.tenancy.internal.domains;

import cloud.aulasvirtuales.lms.tenancy.internal.domain.DomainKind;
import cloud.aulasvirtuales.lms.tenancy.internal.domain.TenantDomain;
import cloud.aulasvirtuales.lms.tenancy.internal.provisioning.TenantProvisioningService;
import java.time.Instant;
import java.util.UUID;

public record DomainView(UUID id, String hostname, String kind, boolean primary, String verificationStatus,
                         String txtRecordName, String txtRecordValue, Instant verifiedAt) {
    static DomainView of(TenantDomain d) {
        boolean pendingCustom = d.getKind() == DomainKind.CUSTOM && !d.isVerified();
        return new DomainView(d.getId(), d.getHostname(), d.getKind().name(), d.isPrimary(), d.getVerificationStatus().name(),
                pendingCustom ? TenantProvisioningService.TXT_PREFIX + d.getHostname() : null,
                pendingCustom ? d.getVerificationToken() : null, d.getVerifiedAt());
    }
}
```

`tenancy/internal/domains/DomainService.java`:

```java
package cloud.aulasvirtuales.lms.tenancy.internal.domains;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.tenancy.DnsVerifier;
import cloud.aulasvirtuales.lms.tenancy.TenancyProperties;
import cloud.aulasvirtuales.lms.tenancy.internal.domain.Tenant;
import cloud.aulasvirtuales.lms.tenancy.internal.domain.TenantDomain;
import cloud.aulasvirtuales.lms.tenancy.internal.provisioning.TenantProvisioningService;
import cloud.aulasvirtuales.lms.tenancy.internal.repo.TenantDomainRepository;
import cloud.aulasvirtuales.lms.tenancy.internal.repo.TenantRepository;
import cloud.aulasvirtuales.lms.tenancy.internal.resolve.HostNormalizer;
import cloud.aulasvirtuales.lms.tenancy.internal.resolve.TenantResolver;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional
public class DomainService {

    private final TenantDomainRepository domains;
    private final TenantRepository tenants;
    private final TenancyProperties props;
    private final DnsVerifier dns;
    private final TenantProvisioningService provisioning;
    private final TenantResolver resolver;

    public DomainService(TenantDomainRepository domains, TenantRepository tenants, TenancyProperties props,
                         DnsVerifier dns, TenantProvisioningService provisioning, TenantResolver resolver) {
        this.domains = domains;
        this.tenants = tenants;
        this.props = props;
        this.dns = dns;
        this.provisioning = provisioning;
        this.resolver = resolver;
    }

    @Transactional(readOnly = true)
    public List<DomainView> list() {
        return domains.findByTenantIdOrderByCreatedAt(TenantContext.require()).stream().map(DomainView::of).toList();
    }

    public DomainView addCustom(String rawHostname) {
        String hostname = HostNormalizer.normalize(rawHostname);
        String base = props.baseDomain();
        if (hostname.isEmpty() || !hostname.contains(".") || hostname.equals(base) || hostname.endsWith("." + base)
                || !hostname.matches("^[a-z0-9.-]{1,253}$")) {
            throw new DomainException(ErrorCode.SLUG_INVALID, hostname);
        }
        if (domains.existsByHostname(hostname)) throw new DomainException(ErrorCode.DOMAIN_TAKEN, hostname);
        Tenant tenant = tenants.findById(TenantContext.require()).orElseThrow(() -> new DomainException(ErrorCode.TENANT_REQUIRED));
        TenantDomain d = domains.save(TenantDomain.custom(tenant, hostname, provisioning.generateVerificationToken()));
        return DomainView.of(d);
    }

    public DomainView verify(UUID id) {
        TenantDomain d = owned(id);
        if (d.isVerified()) return DomainView.of(d);
        String name = TenantProvisioningService.TXT_PREFIX + d.getHostname();
        boolean ok = dns.txtRecords(name).stream().anyMatch(v -> v.trim().equals(d.getVerificationToken()));
        if (!ok) throw new DomainException(ErrorCode.DOMAIN_VERIFICATION_FAILED, name);   // sigue PENDING
        d.markVerified();
        resolver.evict(TenantContext.require());
        return DomainView.of(d);
    }

    public DomainView setPrimary(UUID id) {
        TenantDomain target = owned(id);
        if (!target.isVerified()) throw new DomainException(ErrorCode.DOMAIN_NOT_VERIFIED, target.getHostname());
        for (TenantDomain d : domains.findByTenantIdOrderByCreatedAt(TenantContext.require())) {
            if (d.isPrimary() && !d.getId().equals(target.getId())) d.setPrimary(false);
        }
        domains.flush();                      // libera el índice único parcial antes de marcar el nuevo primario
        target.setPrimary(true);
        resolver.evict(TenantContext.require());
        return DomainView.of(target);
    }

    public void remove(UUID id) {
        TenantDomain d = owned(id);
        if (d.isPrimary()) throw new DomainException(ErrorCode.CONFLICT);
        domains.delete(d);
        resolver.evict(TenantContext.require());
    }

    @Transactional(readOnly = true)
    public boolean isTlsAllowed(String rawHostname) {
        String h = HostNormalizer.normalize(rawHostname);
        if (h.isEmpty()) return false;
        if (h.equals(props.baseDomain()) || h.endsWith("." + props.baseDomain())) return true;
        return domains.findByHostname(h).map(TenantDomain::isVerified).orElse(false);
    }

    private TenantDomain owned(UUID id) {
        return domains.findById(id)
                .filter(d -> d.getTenant().getId().equals(TenantContext.require()))
                .orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
    }
}
```

`tenancy/internal/web/TenantDomainController.java`:

```java
package cloud.aulasvirtuales.lms.tenancy.internal.web;

import cloud.aulasvirtuales.lms.tenancy.internal.domains.DomainService;
import cloud.aulasvirtuales.lms.tenancy.internal.domains.DomainView;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/tenant/domains")
@PreAuthorize("@perm.has('tenant:domains:manage')")
public class TenantDomainController {

    public record AddDomain(@NotBlank(message = "{validation.required}") String hostname) { }

    private final DomainService domains;

    public TenantDomainController(DomainService domains) {
        this.domains = domains;
    }

    @GetMapping
    public List<DomainView> list() { return domains.list(); }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public DomainView add(@Valid @RequestBody AddDomain body) { return domains.addCustom(body.hostname()); }

    @PostMapping("/{id}/verify")
    public DomainView verify(@PathVariable UUID id) { return domains.verify(id); }

    @PostMapping("/{id}/primary")
    public DomainView primary(@PathVariable UUID id) { return domains.setPrimary(id); }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void remove(@PathVariable UUID id) { domains.remove(id); }
}
```

`tenancy/internal/web/TlsAllowController.java`:

```java
package cloud.aulasvirtuales.lms.tenancy.internal.web;

import cloud.aulasvirtuales.lms.tenancy.internal.domains.DomainService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Endpoint "ask" para Caddy on_demand_tls (o Cloudflare for SaaS): 200 = emitir certificado, 403 = no. */
@RestController
public class TlsAllowController {

    private final DomainService domains;
    private final String internalToken;

    public TlsAllowController(DomainService domains, @Value("${app.internal-token:}") String internalToken) {
        this.domains = domains;
        this.internalToken = internalToken;
    }

    @GetMapping("/internal/tls/allow")
    public ResponseEntity<Void> allow(@RequestParam String domain,
                                      @RequestHeader(value = "X-Internal-Token", required = false) String token) {
        if (!internalToken.isBlank() && !internalToken.equals(token)) return ResponseEntity.status(403).build();
        return domains.isTlsAllowed(domain) ? ResponseEntity.ok().build() : ResponseEntity.status(403).build();
    }
}
```

Añade a `application.yml` bajo `app`: `internal-token: ${INTERNAL_TOKEN:}`.

- [ ] **Step 5: Ajustes del tenant y gestión desde plataforma**

`tenancy/internal/TenantAdminService.java`:

```java
package cloud.aulasvirtuales.lms.tenancy.internal;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.tenancy.TenantInfo;
import cloud.aulasvirtuales.lms.tenancy.TenantStatus;
import cloud.aulasvirtuales.lms.tenancy.internal.domain.Tenant;
import cloud.aulasvirtuales.lms.tenancy.internal.repo.TenantRepository;
import cloud.aulasvirtuales.lms.tenancy.internal.resolve.TenantResolver;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional
public class TenantAdminService {

    private static final Set<String> ALLOWED_SETTINGS = Set.of("password", "lockout");
    private static final Set<String> LOCALES = Set.of("es", "en");

    private final TenantRepository tenants;
    private final TenantResolver resolver;

    public TenantAdminService(TenantRepository tenants, TenantResolver resolver) {
        this.tenants = tenants;
        this.resolver = resolver;
    }

    public TenantInfo updateSettings(String name, String defaultLocale, List<String> supportedLocales, Map<String, Object> settings) {
        Tenant t = tenants.findById(TenantContext.require()).orElseThrow(() -> new DomainException(ErrorCode.TENANT_REQUIRED));
        if (name != null && !name.isBlank()) t.rename(name.trim());
        if (supportedLocales != null) {
            if (supportedLocales.isEmpty() || !LOCALES.containsAll(supportedLocales)) throw new DomainException(ErrorCode.VALIDATION);
            t.setSupportedLocales(supportedLocales);
        }
        if (defaultLocale != null) {
            if (!t.getSupportedLocales().contains(defaultLocale)) throw new DomainException(ErrorCode.VALIDATION);
            t.setDefaultLocale(defaultLocale);
        }
        if (settings != null) {
            if (!ALLOWED_SETTINGS.containsAll(settings.keySet())) throw new DomainException(ErrorCode.VALIDATION);
            t.setSettings(settings);
        }
        tenants.flush();
        resolver.evict(t.getId());
        return resolver.byId(t.getId()).orElseThrow();
    }

    @Transactional(readOnly = true)
    public Page<TenantInfo> listAll(Pageable pageable) {
        return tenants.findAll(pageable).map(t -> resolver.byId(t.getId()).orElseThrow());
    }

    public TenantInfo setStatus(UUID tenantId, TenantStatus status) {
        Tenant t = tenants.findById(tenantId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        t.setStatus(status);
        tenants.flush();
        resolver.evict(tenantId);
        return resolver.byId(tenantId).orElseThrow();
    }
}
```

`tenancy/internal/web/TenantSettingsController.java`:

```java
package cloud.aulasvirtuales.lms.tenancy.internal.web;

import cloud.aulasvirtuales.lms.tenancy.TenantInfo;
import cloud.aulasvirtuales.lms.tenancy.TenantLookup;
import cloud.aulasvirtuales.lms.tenancy.internal.TenantAdminService;
import java.util.List;
import java.util.Map;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/tenant/settings")
@PreAuthorize("@perm.has('tenant:settings:manage')")
public class TenantSettingsController {

    public record UpdateSettings(String name, String defaultLocale, List<String> supportedLocales, Map<String, Object> settings) { }

    private final TenantLookup lookup;
    private final TenantAdminService admin;

    public TenantSettingsController(TenantLookup lookup, TenantAdminService admin) {
        this.lookup = lookup;
        this.admin = admin;
    }

    @GetMapping
    public TenantInfo get() { return lookup.require(); }

    @PutMapping
    public TenantInfo update(@RequestBody UpdateSettings body) {
        return admin.updateSettings(body.name(), body.defaultLocale(), body.supportedLocales(), body.settings());
    }
}
```

`tenancy/internal/web/PlatformTenantController.java`:

```java
package cloud.aulasvirtuales.lms.tenancy.internal.web;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.web.PageResponse;
import cloud.aulasvirtuales.lms.tenancy.*;
import cloud.aulasvirtuales.lms.tenancy.internal.TenantAdminService;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/platform/tenants")
public class PlatformTenantController {

    private final TenantAdminService admin;
    private final TenantLookup lookup;
    private final TenantProvisioning provisioning;

    public PlatformTenantController(TenantAdminService admin, TenantLookup lookup, TenantProvisioning provisioning) {
        this.admin = admin;
        this.lookup = lookup;
        this.provisioning = provisioning;
    }

    @GetMapping
    public PageResponse<TenantInfo> list(@RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "50") int size) {
        return PageResponse.of(admin.listAll(PageRequest.of(page, Math.min(size, 200), Sort.by("createdAt").descending())));
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public TenantRegistrationResult create(@Valid @RequestBody TenantRegistration body) {
        return provisioning.register(body);
    }

    @GetMapping("/{id}")
    public TenantInfo get(@PathVariable UUID id) {
        return lookup.byId(id).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
    }

    @PostMapping("/{id}/suspend")
    public TenantInfo suspend(@PathVariable UUID id) { return admin.setStatus(id, TenantStatus.SUSPENDED); }

    @PostMapping("/{id}/activate")
    public TenantInfo activate(@PathVariable UUID id) { return admin.setStatus(id, TenantStatus.ACTIVE); }
}
```

- [ ] **Step 6: Usuarios y roles del tenant**

`identity/internal/web/TenantUserController.java`:

```java
package cloud.aulasvirtuales.lms.identity.internal.web;

import cloud.aulasvirtuales.lms.access.Permissions;
import cloud.aulasvirtuales.lms.identity.NewUser;
import cloud.aulasvirtuales.lms.identity.UserAccount;
import cloud.aulasvirtuales.lms.identity.UserAccounts;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.web.PageResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/tenant/users")
public class TenantUserController {

    public record CreateUser(@NotBlank(message = "{validation.required}") @Pattern(regexp = "^[a-z0-9._-]{3,64}$") String username,
                             @NotBlank(message = "{validation.required}") @Email(message = "{validation.email}") String email,
                             @NotBlank(message = "{validation.required}") String displayName,
                             @NotBlank(message = "{validation.required}") String password,
                             @Pattern(regexp = "es|en") String locale) { }
    public record PatchUser(String displayName, @Pattern(regexp = "es|en") String locale, String timezone,
                            UserAccount.UserStatusView status) { }
    public record SetRoles(List<String> roles) { }
    public record UserWithRoles(UserAccount user, List<String> roles) { }

    private final UserAccounts accounts;
    private final Permissions permissions;

    public TenantUserController(UserAccounts accounts, Permissions permissions) {
        this.accounts = accounts;
        this.permissions = permissions;
    }

    @GetMapping
    @PreAuthorize("@perm.has('users:view')")
    public PageResponse<UserAccount> list(@RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "50") int size) {
        return PageResponse.of(accounts.list(PageRequest.of(page, Math.min(size, 200), Sort.by("createdAt").descending())));
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("@perm.has('users:manage')")
    public UserWithRoles create(@Valid @RequestBody CreateUser body) {
        UserAccount u = accounts.create(new NewUser(body.username(), body.email(), body.displayName(), body.password(),
                body.locale() == null ? "es" : body.locale()));
        return new UserWithRoles(u, permissions.rolesOf(u.id()));
    }

    @GetMapping("/{id}")
    @PreAuthorize("@perm.has('users:view')")
    public UserWithRoles get(@PathVariable UUID id) {
        UserAccount u = accounts.findById(id).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        return new UserWithRoles(u, permissions.rolesOf(id));
    }

    @PatchMapping("/{id}")
    @PreAuthorize("@perm.has('users:manage')")
    public UserAccount patch(@PathVariable UUID id, @Valid @RequestBody PatchUser body) {
        return accounts.update(id, body.displayName(), body.locale(), body.timezone(), body.status());
    }

    @PutMapping("/{id}/roles")
    @PreAuthorize("@perm.has('roles:manage')")
    public Map<String, List<String>> setRoles(@PathVariable UUID id, @RequestBody SetRoles body) {
        accounts.findById(id).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        permissions.assignRoles(id, body.roles() == null ? List.of() : body.roles());
        return Map.of("roles", permissions.rolesOf(id));
    }
}
```

El rol `user` es implícito (`archetype = AUTHENTICATED`): no se asigna; todo usuario autenticado lo tiene. `rolesOf` solo lista asignaciones explícitas.

`access/internal/web/TenantRoleController.java`:

```java
package cloud.aulasvirtuales.lms.access.internal.web;

import cloud.aulasvirtuales.lms.access.Permissions;
import cloud.aulasvirtuales.lms.access.RoleView;
import java.util.List;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/tenant/roles")
public class TenantRoleController {
    private final Permissions permissions;
    public TenantRoleController(Permissions permissions) { this.permissions = permissions; }

    @GetMapping
    @PreAuthorize("@perm.has('users:view')")
    public List<RoleView> roles() { return permissions.roles(); }
}
```

- [ ] **Step 7: Tests de usuarios/ajustes y de plataforma**

`TenantUserAdminTest.java`:

```java
package cloud.aulasvirtuales.lms.identity.internal.web;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

class TenantUserAdminTest extends AbstractIntegrationTest {

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;

    TestFixtures.ProvisionedTenant t;
    String admin;

    @BeforeEach
    void seed() throws Exception {
        t = fixtures.provision("usr");
        admin = login(t.adminEmail(), t.adminPassword());
    }

    private String login(String login, String password) throws Exception {
        return JsonPath.read(mvc.post().uri("/api/auth/login").header("Host", t.host()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"login\":\"%s\",\"password\":\"%s\"}".formatted(login, password)).exchange()
                .getResponse().getContentAsString(), "$.accessToken");
    }

    private String createUser(String username) throws Exception {
        var r = mvc.post().uri("/api/tenant/users").header("Host", t.host()).header("Authorization", "Bearer " + admin)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"username\":\"%s\",\"email\":\"%s@%s.test\",\"displayName\":\"U\",\"password\":\"ClaveUser123\",\"locale\":\"en\"}"
                        .formatted(username, username, t.slug())).exchange();
        assertThat(r).hasStatus(201);
        return JsonPath.read(r.getResponse().getContentAsString(), "$.user.id");
    }

    @Test
    void adminCreatesListsPatchesAndPromotesUser() throws Exception {
        String id = createUser("docente");
        assertThat(mvc.get().uri("/api/tenant/users").header("Host", t.host()).header("Authorization", "Bearer " + admin))
                .hasStatusOk().bodyJson().extractingPath("$.totalElements").isEqualTo(2);
        assertThat(mvc.patch().uri("/api/tenant/users/" + id).header("Host", t.host()).header("Authorization", "Bearer " + admin)
                .contentType(MediaType.APPLICATION_JSON).content("{\"displayName\":\"Docente Uno\"}"))
                .hasStatusOk().bodyJson().extractingPath("$.displayName").isEqualTo("Docente Uno");

        String docente = login("docente", "ClaveUser123");
        assertThat(mvc.get().uri("/api/tenant/users").header("Host", t.host()).header("Authorization", "Bearer " + docente)).hasStatus(403);

        assertThat(mvc.put().uri("/api/tenant/users/" + id + "/roles").header("Host", t.host()).header("Authorization", "Bearer " + admin)
                .contentType(MediaType.APPLICATION_JSON).content("{\"roles\":[\"admin\"]}")).hasStatusOk();
        assertThat(mvc.get().uri("/api/tenant/users").header("Host", t.host()).header("Authorization", "Bearer " + docente)).hasStatusOk();
        assertThat(mvc.get().uri("/api/tenant/roles").header("Host", t.host()).header("Authorization", "Bearer " + docente))
                .hasStatusOk().bodyJson().extractingPath("$[*].code").asArray().contains("admin", "user");
    }

    @Test
    void suspendedUserCannotLogin() throws Exception {
        String id = createUser("baja");
        assertThat(mvc.patch().uri("/api/tenant/users/" + id).header("Host", t.host()).header("Authorization", "Bearer " + admin)
                .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"SUSPENDED\"}")).hasStatusOk();
        assertThat(mvc.post().uri("/api/auth/login").header("Host", t.host()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"login\":\"baja\",\"password\":\"ClaveUser123\"}")).hasStatus(403)
                .bodyJson().extractingPath("$.code").isEqualTo("ACCOUNT_SUSPENDED");
    }

    @Test
    void settingsChangeLockoutThreshold() throws Exception {
        assertThat(mvc.put().uri("/api/tenant/settings").header("Host", t.host()).header("Authorization", "Bearer " + admin)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"settings\":{\"lockout\":{\"threshold\":2,\"windowMinutes\":30,\"durationMinutes\":30}}}"))
                .hasStatusOk().bodyJson().extractingPath("$.settings.lockout.threshold").isEqualTo(2);
        createUser("victima");
        for (int i = 0; i < 2; i++) {
            mvc.post().uri("/api/auth/login").header("Host", t.host()).contentType(MediaType.APPLICATION_JSON)
                    .content("{\"login\":\"victima\",\"password\":\"mal\"}").exchange();
        }
        assertThat(mvc.post().uri("/api/auth/login").header("Host", t.host()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"login\":\"victima\",\"password\":\"ClaveUser123\"}")).hasStatus(423);
        assertThat(mvc.put().uri("/api/tenant/settings").header("Host", t.host()).header("Authorization", "Bearer " + admin)
                .contentType(MediaType.APPLICATION_JSON).content("{\"settings\":{\"hack\":1}}")).hasStatus(422);
    }
}
```

`PlatformTenantAdminTest.java`:

```java
package cloud.aulasvirtuales.lms.tenancy.internal.web;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

class PlatformTenantAdminTest extends AbstractIntegrationTest {

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;

    String root;

    @BeforeEach
    void loginRoot() throws Exception {
        root = JsonPath.read(mvc.post().uri("/api/auth/login").header("Host", "aulasvirtuales.cloud").contentType(MediaType.APPLICATION_JSON)
                .content("{\"login\":\"root@aulasvirtuales.cloud\",\"password\":\"RootPassw0rd!\"}").exchange()
                .getResponse().getContentAsString(), "$.accessToken");
    }

    @Test
    void platformListsSuspendsAndReactivatesTenants() {
        TestFixtures.ProvisionedTenant t = fixtures.provision("plat");
        assertThat(mvc.get().uri("/api/platform/tenants").header("Host", "aulasvirtuales.cloud").header("Authorization", "Bearer " + root))
                .hasStatusOk().bodyJson().extractingPath("$.content[*].slug").asArray().contains(t.slug());

        assertThat(mvc.post().uri("/api/platform/tenants/" + t.tenantId() + "/suspend").header("Host", "aulasvirtuales.cloud")
                .header("Authorization", "Bearer " + root)).hasStatusOk().bodyJson().extractingPath("$.status").isEqualTo("SUSPENDED");
        assertThat(mvc.get().uri("/api/public/tenant").header("Host", t.host())).hasStatus(404);

        assertThat(mvc.post().uri("/api/platform/tenants/" + t.tenantId() + "/activate").header("Host", "aulasvirtuales.cloud")
                .header("Authorization", "Bearer " + root)).hasStatusOk();
        assertThat(mvc.get().uri("/api/public/tenant").header("Host", t.host())).hasStatusOk();
    }

    @Test
    void platformCanCreateTenantDirectly() {
        String slug = "pc-" + System.nanoTime() % 1_000_000;
        assertThat(mvc.post().uri("/api/platform/tenants").header("Host", "aulasvirtuales.cloud").header("Authorization", "Bearer " + root)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"institutionName\":\"Directo\",\"slug\":\"%s\",\"adminEmail\":\"a@%s.test\",\"adminPassword\":\"ClaveAdmin123\",\"adminDisplayName\":\"A\"}"
                        .formatted(slug, slug))).hasStatus(201);
    }

    @Test
    void platformEndpointsRejectAnonymous() {
        assertThat(mvc.get().uri("/api/platform/tenants").header("Host", "aulasvirtuales.cloud")).hasStatus(401);
    }
}
```

- [ ] **Step 8: Ejecutar tests**

Run: `cd backend && ./mvnw -q test -Dtest='DomainAdminFlowTest,TenantUserAdminTest,PlatformTenantAdminTest,ModularityTest'`
Expected: PASS. Si la suspensión no se refleja de inmediato en el host, confirma que `TenantAdminService.setStatus` llama a `resolver.evict` (vacía `hostCache`). Si `@PreAuthorize` sobre la clase no aplica, confirma `@EnableMethodSecurity` en `SecurityConfig`.

- [ ] **Step 9: Commit**

```bash
git add backend
git commit -m "feat(tenancy): dominios propios verificados por DNS, TLS bajo demanda, ajustes, usuarios/roles y gestión de tenants

Co-Authored-By: Claude Fable 5.1 <noreply@anthropic.com>"
```

---

### Task 11: Almacenamiento S3 — port `ObjectStorage`, assets por tenant y subida por URL prefirmada

**Files:**
- Create: `backend/src/main/resources/db/migration/V4__storage.sql`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/storage/ObjectStorage.java`, `Assets.java`, `AssetView.java`, `UploadRequest.java`, `UploadTicket.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/storage/internal/StorageProperties.java`, `S3Config.java`, `S3ObjectStorage.java`, `BucketInitializer.java`, `AssetService.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/storage/internal/domain/Asset.java`, `repo/AssetRepository.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/storage/internal/web/AssetController.java`
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/storage/internal/AssetUploadFlowTest.java`

**Interfaces:**
- Consumes: `TenantContext`, `AuthenticatedPrincipal`, `PermissionGuard`, MinIO de `AbstractIntegrationTest`.
- Produces (API pública de `storage`):
  - `ObjectStorage`: `String presignPut(String key, String contentType, long sizeBytes, Duration ttl)` (firma tamaño y `If-None-Match: *`; claves `t/<tenant>/<pub|prv>/<yyyy>/<id>`, política anónima solo `t/*/pub/*`; ver ajustes del fix round 1 en el task-11-report), `String presignGet(String key, Duration ttl)`, `Optional<ObjectMeta> head(String key)`, `void delete(String key)`, `String publicUrl(String key)`; `record ObjectMeta(long sizeBytes, String contentType, String etag)`.
  - `UploadRequest(String filename, String contentType, long sizeBytes, Visibility visibility)` con `enum Visibility { PUBLIC, PRIVATE }`.
  - `UploadTicket(UUID assetId, String uploadUrl, Map<String,String> headers, Instant expiresAt)`.
  - `AssetView(UUID id, String contentType, long sizeBytes, String originalFilename, String visibility, String status, String url)`.
  - `Assets`: `UploadTicket requestUpload(UploadRequest r, UUID ownerUserId)`, `AssetView complete(UUID assetId)`, `Optional<AssetView> find(UUID assetId)`, `String accessUrl(UUID assetId)`, `Optional<String> publicUrl(UUID assetId)` (solo `PUBLIC` + `READY`).
  - `StorageProperties(String endpoint, String region, String bucket, String accessKey, String secretKey, boolean pathStyle, String publicBaseUrl, long maxUploadBytes)`.

- [ ] **Step 1: Migración V4**

```sql
CREATE TABLE asset (
  id                uuid PRIMARY KEY,
  tenant_id         uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  storage_key       text NOT NULL UNIQUE,
  content_type      text NOT NULL,
  size_bytes        bigint NOT NULL CHECK (size_bytes >= 0),
  etag              text,
  original_filename text NOT NULL,
  visibility        text NOT NULL CHECK (visibility IN ('PUBLIC','PRIVATE')),
  status            text NOT NULL CHECK (status IN ('PENDING','READY','REJECTED')),
  owner_user_id     uuid REFERENCES app_user(id) ON DELETE SET NULL,
  created_at        timestamptz NOT NULL DEFAULT now(),
  completed_at      timestamptz
);
CREATE INDEX asset_tenant_idx ON asset(tenant_id);
ALTER TABLE asset ENABLE ROW LEVEL SECURITY;
ALTER TABLE asset FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON asset
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());
```

- [ ] **Step 2: Test del flujo real contra MinIO (incluye Review Focus 5)**

```java
package cloud.aulasvirtuales.lms.storage.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.storage.ObjectStorage;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import com.jayway.jsonpath.JsonPath;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

class AssetUploadFlowTest extends AbstractIntegrationTest {

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;
    @Autowired ObjectStorage storage;

    TestFixtures.ProvisionedTenant t;
    String admin;
    final HttpClient http = HttpClient.newHttpClient();

    @BeforeEach
    void seed() throws Exception {
        t = fixtures.provision("ast");
        admin = JsonPath.read(mvc.post().uri("/api/auth/login").header("Host", t.host()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"login\":\"%s\",\"password\":\"%s\"}".formatted(t.adminEmail(), t.adminPassword())).exchange()
                .getResponse().getContentAsString(), "$.accessToken");
    }

    private MvcTestResult requestUpload(String contentType, long size, String visibility) {
        return mvc.post().uri("/api/tenant/assets/uploads").header("Host", t.host()).header("Authorization", "Bearer " + admin)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"filename\":\"logo.png\",\"contentType\":\"%s\",\"sizeBytes\":%d,\"visibility\":\"%s\"}"
                        .formatted(contentType, size, visibility)).exchange();
    }

    private int put(String url, String contentType, byte[] body) throws Exception {
        HttpRequest req = HttpRequest.newBuilder(URI.create(url)).header("Content-Type", contentType)
                .PUT(HttpRequest.BodyPublishers.ofByteArray(body)).build();
        return http.send(req, HttpResponse.BodyHandlers.discarding()).statusCode();
    }

    @Test
    void presignedUploadCompleteAndDownload() throws Exception {
        byte[] bytes = "fake-png-bytes".getBytes();
        MvcTestResult ticket = requestUpload("image/png", bytes.length, "PUBLIC");
        assertThat(ticket).hasStatus(201);
        String id = JsonPath.read(ticket.getResponse().getContentAsString(), "$.assetId");
        String uploadUrl = JsonPath.read(ticket.getResponse().getContentAsString(), "$.uploadUrl");

        assertThat(put(uploadUrl, "image/png", bytes)).isEqualTo(200);

        MvcTestResult done = mvc.post().uri("/api/tenant/assets/" + id + "/complete").header("Host", t.host())
                .header("Authorization", "Bearer " + admin).exchange();
        assertThat(done).hasStatusOk().bodyJson().extractingPath("$.status").isEqualTo("READY");
        String url = JsonPath.read(done.getResponse().getContentAsString(), "$.url");
        assertThat(url).contains("/aulas-test/t/" + t.tenantId() + "/");

        assertThat(mvc.get().uri("/api/tenant/assets/" + id + "/url").header("Host", t.host()).header("Authorization", "Bearer " + admin))
                .hasStatusOk();
    }

    @Test
    void privateAssetGetsPresignedGetUrlThatServesBytes() throws Exception {
        byte[] bytes = "private-doc".getBytes();
        MvcTestResult ticket = requestUpload("image/png", bytes.length, "PRIVATE");
        String id = JsonPath.read(ticket.getResponse().getContentAsString(), "$.assetId");
        put(JsonPath.read(ticket.getResponse().getContentAsString(), "$.uploadUrl"), "image/png", bytes);
        mvc.post().uri("/api/tenant/assets/" + id + "/complete").header("Host", t.host()).header("Authorization", "Bearer " + admin).exchange();

        String url = JsonPath.read(mvc.get().uri("/api/tenant/assets/" + id + "/url").header("Host", t.host())
                .header("Authorization", "Bearer " + admin).exchange().getResponse().getContentAsString(), "$.url");
        assertThat(url).contains("X-Amz-Signature");
        HttpResponse<byte[]> got = http.send(HttpRequest.newBuilder(URI.create(url)).GET().build(), HttpResponse.BodyHandlers.ofByteArray());
        assertThat(got.statusCode()).isEqualTo(200);
        assertThat(got.body()).isEqualTo(bytes);
    }

    @Test
    void completeRejectsSizeMismatchAndRemovesObject() throws Exception {
        // Review Focus 5: declara 10 bytes, sube 5000
        MvcTestResult ticket = requestUpload("image/png", 10, "PUBLIC");
        String id = JsonPath.read(ticket.getResponse().getContentAsString(), "$.assetId");
        String uploadUrl = JsonPath.read(ticket.getResponse().getContentAsString(), "$.uploadUrl");
        put(uploadUrl, "image/png", new byte[5000]);

        assertThat(mvc.post().uri("/api/tenant/assets/" + id + "/complete").header("Host", t.host()).header("Authorization", "Bearer " + admin))
                .hasStatus(422).bodyJson().extractingPath("$.code").isEqualTo("ASSET_INVALID");
        assertThat(storage.head("t/" + t.tenantId() + "/" + java.time.Year.now() + "/" + id)).isEmpty();
        assertThat(mvc.get().uri("/api/tenant/assets/" + id + "/url").header("Host", t.host()).header("Authorization", "Bearer " + admin))
                .hasStatus(409);
    }

    @Test
    void rejectsDisallowedTypeAndOversize() {
        assertThat(requestUpload("application/x-msdownload", 10, "PUBLIC")).hasStatus(422);
        assertThat(requestUpload("image/png", 50L * 1024 * 1024, "PUBLIC")).hasStatus(422);
    }
}
```

- [ ] **Step 3: Ejecutar y ver fallo**

Run: `cd backend && ./mvnw -q test -Dtest=AssetUploadFlowTest`
Expected: FAIL (404).

- [ ] **Step 4: API pública, propiedades y adaptador S3**

`storage/ObjectStorage.java`:

```java
package cloud.aulasvirtuales.lms.storage;

import java.time.Duration;
import java.util.Optional;

public interface ObjectStorage {
    record ObjectMeta(long sizeBytes, String contentType, String etag) { }

    String presignPut(String key, String contentType, Duration ttl);
    String presignGet(String key, Duration ttl);
    Optional<ObjectMeta> head(String key);
    void delete(String key);
    String publicUrl(String key);
}
```

`storage/UploadRequest.java`, `UploadTicket.java`, `AssetView.java`, `Assets.java`:

```java
package cloud.aulasvirtuales.lms.storage;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

public record UploadRequest(@NotBlank(message = "{validation.required}") String filename,
                            @NotBlank(message = "{validation.required}") String contentType,
                            @Min(1) @Max(1_073_741_824L) long sizeBytes,
                            @NotNull Visibility visibility) {
    public enum Visibility { PUBLIC, PRIVATE }
}
```

```java
package cloud.aulasvirtuales.lms.storage;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

public record UploadTicket(UUID assetId, String uploadUrl, Map<String, String> headers, Instant expiresAt) { }
```

```java
package cloud.aulasvirtuales.lms.storage;

import java.util.UUID;

public record AssetView(UUID id, String contentType, long sizeBytes, String originalFilename, String visibility, String status, String url) { }
```

```java
package cloud.aulasvirtuales.lms.storage;

import java.util.Optional;
import java.util.UUID;

public interface Assets {
    UploadTicket requestUpload(UploadRequest request, UUID ownerUserId);
    AssetView complete(UUID assetId);
    Optional<AssetView> find(UUID assetId);
    /** URL pública (asset PUBLIC) o GET prefirmado 10 min (PRIVATE). 409 si el asset no está READY. */
    String accessUrl(UUID assetId);
    Optional<String> publicUrl(UUID assetId);
}
```

`storage/internal/StorageProperties.java`:

```java
package cloud.aulasvirtuales.lms.storage.internal;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("app.storage")
public record StorageProperties(String endpoint, String region, String bucket, String accessKey, String secretKey,
                                boolean pathStyle, String publicBaseUrl, long maxUploadBytes) { }
```

`storage/internal/S3Config.java`:

```java
package cloud.aulasvirtuales.lms.storage.internal;

import java.net.URI;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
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

    @Bean
    S3Client s3Client(StorageProperties p) {
        var b = S3Client.builder().region(Region.of(p.region())).credentialsProvider(credentials(p))
                .serviceConfiguration(S3Configuration.builder().pathStyleAccessEnabled(p.pathStyle()).build());
        if (p.endpoint() != null && !p.endpoint().isBlank()) b.endpointOverride(URI.create(p.endpoint()));
        return b.build();
    }

    @Bean
    S3Presigner s3Presigner(StorageProperties p) {
        var b = S3Presigner.builder().region(Region.of(p.region())).credentialsProvider(credentials(p))
                .serviceConfiguration(S3Configuration.builder().pathStyleAccessEnabled(p.pathStyle()).build());
        if (p.endpoint() != null && !p.endpoint().isBlank()) b.endpointOverride(URI.create(p.endpoint()));
        return b.build();
    }
}
```

`storage/internal/S3ObjectStorage.java`:

```java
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
    public String presignPut(String key, String contentType, Duration ttl) {
        PutObjectRequest put = PutObjectRequest.builder().bucket(props.bucket()).key(key).contentType(contentType).build();
        return presigner.presignPutObject(PutObjectPresignRequest.builder().signatureDuration(ttl).putObjectRequest(put).build())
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
            if (e.statusCode() == 404) return Optional.empty();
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
        if (base == null || base.isBlank()) base = props.endpoint() + "/" + props.bucket();
        return base.endsWith("/") ? base + key : base + "/" + key;
    }
}
```

`storage/internal/BucketInitializer.java` (crea el bucket si no existe y permite lectura anónima del prefijo `t/`; con bucket preexistente solo comprueba):

```java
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
```

- [ ] **Step 5: Entidad, repositorio, servicio y controlador**

`storage/internal/domain/Asset.java`:

```java
package cloud.aulasvirtuales.lms.storage.internal.domain;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.TenantId;

@Entity
@Table(name = "asset")
public class Asset {
    public enum Status { PENDING, READY, REJECTED }
    public enum Visibility { PUBLIC, PRIVATE }

    @Id private UUID id;
    @TenantId @Column(name = "tenant_id", nullable = false) private UUID tenantId;
    @Column(name = "storage_key", nullable = false, unique = true) private String storageKey;
    @Column(name = "content_type", nullable = false) private String contentType;
    @Column(name = "size_bytes", nullable = false) private long sizeBytes;
    private String etag;
    @Column(name = "original_filename", nullable = false) private String originalFilename;
    @Enumerated(EnumType.STRING) @Column(nullable = false) private Visibility visibility;
    @Enumerated(EnumType.STRING) @Column(nullable = false) private Status status = Status.PENDING;
    @Column(name = "owner_user_id") private UUID ownerUserId;
    @Column(name = "created_at", nullable = false, updatable = false) private Instant createdAt = Instant.now();
    @Column(name = "completed_at") private Instant completedAt;

    protected Asset() { }

    public Asset(UUID id, String storageKey, String contentType, long sizeBytes, String originalFilename, Visibility visibility, UUID ownerUserId) {
        this.id = id;
        this.storageKey = storageKey;
        this.contentType = contentType;
        this.sizeBytes = sizeBytes;
        this.originalFilename = originalFilename;
        this.visibility = visibility;
        this.ownerUserId = ownerUserId;
    }

    public UUID getId() { return id; }
    public String getStorageKey() { return storageKey; }
    public String getContentType() { return contentType; }
    public long getSizeBytes() { return sizeBytes; }
    public String getOriginalFilename() { return originalFilename; }
    public Visibility getVisibility() { return visibility; }
    public Status getStatus() { return status; }

    public void markReady(long realSize, String etag) {
        this.sizeBytes = realSize; this.etag = etag; this.status = Status.READY; this.completedAt = Instant.now();
    }
}
```

`storage/internal/repo/AssetRepository.java`:

```java
package cloud.aulasvirtuales.lms.storage.internal.repo;

import cloud.aulasvirtuales.lms.storage.internal.domain.Asset;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface AssetRepository extends JpaRepository<Asset, UUID> { }
```

`storage/internal/AssetService.java` (si `complete` falla, el objeto se borra del bucket y el asset queda `PENDING`; el estado `REJECTED` del esquema queda para una limpieza programada futura):

```java
package cloud.aulasvirtuales.lms.storage.internal;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.storage.*;
import cloud.aulasvirtuales.lms.storage.internal.domain.Asset;
import cloud.aulasvirtuales.lms.storage.internal.repo.AssetRepository;
import java.time.Duration;
import java.time.Instant;
import java.time.Year;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional
public class AssetService implements Assets {

    static final Set<String> ALLOWED_TYPES = Set.of("image/png", "image/jpeg", "image/svg+xml", "image/webp", "image/x-icon",
            "image/vnd.microsoft.icon", "application/pdf");
    private static final Duration UPLOAD_TTL = Duration.ofMinutes(10);
    private static final Duration DOWNLOAD_TTL = Duration.ofMinutes(10);

    private final AssetRepository assets;
    private final ObjectStorage storage;
    private final StorageProperties props;

    public AssetService(AssetRepository assets, ObjectStorage storage, StorageProperties props) {
        this.assets = assets;
        this.storage = storage;
        this.props = props;
    }

    @Override
    public UploadTicket requestUpload(UploadRequest r, UUID ownerUserId) {
        if (!ALLOWED_TYPES.contains(r.contentType())) throw new DomainException(ErrorCode.ASSET_INVALID, r.contentType());
        if (r.sizeBytes() > props.maxUploadBytes()) throw new DomainException(ErrorCode.ASSET_INVALID, "size > " + props.maxUploadBytes());
        UUID id = UUID.randomUUID();
        String key = "t/" + TenantContext.require() + "/" + Year.now() + "/" + id;
        String safeName = r.filename().replaceAll("[^A-Za-z0-9._-]", "_");
        assets.save(new Asset(id, key, r.contentType(), r.sizeBytes(), safeName,
                Asset.Visibility.valueOf(r.visibility().name()), ownerUserId));
        String url = storage.presignPut(key, r.contentType(), UPLOAD_TTL);
        return new UploadTicket(id, url, Map.of("Content-Type", r.contentType()), Instant.now().plus(UPLOAD_TTL));
    }

    @Override
    public AssetView complete(UUID assetId) {
        Asset a = assets.findById(assetId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        if (a.getStatus() == Asset.Status.READY) return view(a);
        ObjectStorage.ObjectMeta meta = storage.head(a.getStorageKey())
                .orElseThrow(() -> new DomainException(ErrorCode.ASSET_INVALID, "object not uploaded"));
        boolean typeOk = meta.contentType() == null || meta.contentType().equalsIgnoreCase(a.getContentType());
        if (meta.sizeBytes() != a.getSizeBytes() || meta.sizeBytes() > props.maxUploadBytes() || !typeOk) {
            storage.delete(a.getStorageKey());
            throw new DomainException(ErrorCode.ASSET_INVALID, "size/type mismatch");
        }
        a.markReady(meta.sizeBytes(), meta.etag());
        return view(a);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<AssetView> find(UUID assetId) {
        return assets.findById(assetId).map(this::view);
    }

    @Override
    @Transactional(readOnly = true)
    public String accessUrl(UUID assetId) {
        Asset a = assets.findById(assetId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        if (a.getStatus() != Asset.Status.READY) throw new DomainException(ErrorCode.CONFLICT);
        return a.getVisibility() == Asset.Visibility.PUBLIC ? storage.publicUrl(a.getStorageKey())
                : storage.presignGet(a.getStorageKey(), DOWNLOAD_TTL);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<String> publicUrl(UUID assetId) {
        return assets.findById(assetId)
                .filter(a -> a.getStatus() == Asset.Status.READY && a.getVisibility() == Asset.Visibility.PUBLIC)
                .map(a -> storage.publicUrl(a.getStorageKey()));
    }

    private AssetView view(Asset a) {
        String url = a.getStatus() == Asset.Status.READY && a.getVisibility() == Asset.Visibility.PUBLIC
                ? storage.publicUrl(a.getStorageKey()) : null;
        return new AssetView(a.getId(), a.getContentType(), a.getSizeBytes(), a.getOriginalFilename(),
                a.getVisibility().name(), a.getStatus().name(), url);
    }
}
```

`storage/internal/web/AssetController.java`:

```java
package cloud.aulasvirtuales.lms.storage.internal.web;

import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import cloud.aulasvirtuales.lms.storage.Assets;
import cloud.aulasvirtuales.lms.storage.AssetView;
import cloud.aulasvirtuales.lms.storage.UploadRequest;
import cloud.aulasvirtuales.lms.storage.UploadTicket;
import jakarta.validation.Valid;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/tenant/assets")
@PreAuthorize("@perm.has('assets:upload')")
public class AssetController {

    private final Assets assets;

    public AssetController(Assets assets) {
        this.assets = assets;
    }

    @PostMapping("/uploads")
    @ResponseStatus(HttpStatus.CREATED)
    public UploadTicket requestUpload(@Valid @RequestBody UploadRequest body) {
        return assets.requestUpload(body, AuthenticatedPrincipal.current().userId());
    }

    @PostMapping("/{id}/complete")
    public AssetView complete(@PathVariable UUID id) { return assets.complete(id); }

    @GetMapping("/{id}/url")
    public Map<String, String> url(@PathVariable UUID id) { return Map.of("url", assets.accessUrl(id)); }
}
```

- [ ] **Step 6: Ejecutar tests**

Run: `cd backend && ./mvnw -q test -Dtest='AssetUploadFlowTest,ModularityTest'`
Expected: PASS. Si el `PUT` prefirmado devuelve 403 por firma, confirma que `S3Presigner` usa el mismo `endpointOverride`, región y `pathStyle=true` que el cliente, y que el test envía el mismo `Content-Type` que se firmó.

- [ ] **Step 7: Commit**

```bash
git add backend
git commit -m "feat(storage): assets por tenant en S3 con subida por URL prefirmada y verificación al completar

Co-Authored-By: Claude Fable 5.1 <noreply@anthropic.com>"
```

---

### Task 12: Temas — catálogo de tokens de diseño, personalización por tenant y endpoint público cacheable

**Files:**
- Create: `backend/src/main/resources/db/migration/V5__theming.sql`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/theming/ResolvedTheme.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/theming/internal/domain/Theme.java`, `TenantTheme.java`, `repo/ThemeRepository.java`, `repo/TenantThemeRepository.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/theming/internal/JsonMerge.java`, `ThemeOverridesValidator.java`, `ThemeService.java`, `ThemingTenantInitializer.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/theming/internal/web/PublicThemeController.java`, `TenantThemeController.java`, `PlatformThemeController.java`
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/theming/internal/ThemeOverridesValidatorTest.java`
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/theming/internal/ThemeFlowTest.java`

**Interfaces:**
- Consumes: `TenantInitializer` (Tarea 7), `Assets.publicUrl(UUID)` / `requestUpload` / `complete` (Tarea 11), `TenantContext`, `PermissionGuard`, `TestFixtures`.
- Produces:
  - `ResolvedTheme(String themeCode, Map<String,Object> tokens, String logoUrl, String faviconUrl, String customCss, long version)`.
  - `ThemeService`: `ResolvedTheme resolve()`, `List<ThemeSummary> catalog(boolean onlyEnabled)`, `TenantThemeView current()`, `TenantThemeView update(ThemeUpdate u)`, `void initializeTenant(UUID tenantId)`, `void setEnabled(String code, boolean enabled)`; `record ThemeSummary(String code, String name, String description, Map<String,Object> tokens, boolean enabled)`; `record TenantThemeView(String themeCode, Map<String,Object> overrides, UUID logoAssetId, UUID faviconAssetId, String customCss, long version)`; `record ThemeUpdate(String themeCode, Map<String,Object> overrides, UUID logoAssetId, UUID faviconAssetId, String customCss)`.
  - `ThemeOverridesValidator.validate(Map<String,Object> overrides)` lanza `DomainException(THEME_INVALID, "<ruta>: <motivo>")`.
  - `JsonMerge.deepMerge(Map base, Map overrides) : Map` (nuevo mapa; `overrides` manda; mapas anidados se fusionan; `null` elimina la clave).
  - Endpoints: `GET /api/public/theme` (ETag + `Cache-Control: public, max-age=60`), `GET /api/tenant/themes`, `GET/PUT /api/tenant/theme` (`@perm.has('tenant:theme:manage')`), `GET /api/platform/themes`, `PATCH /api/platform/themes/{code} {enabled}`.

- [ ] **Step 1: Migración V5 con catálogo sembrado**

```sql
CREATE TABLE theme (
  code        text PRIMARY KEY,
  name        text NOT NULL,
  description text NOT NULL DEFAULT '',
  tokens      jsonb NOT NULL,
  version     int NOT NULL DEFAULT 1,
  enabled     boolean NOT NULL DEFAULT true,
  sort_order  int NOT NULL DEFAULT 0
);

INSERT INTO theme(code, name, description, tokens, sort_order) VALUES
('aurora', 'Aurora', 'Azul institucional, limpio y luminoso.', '{
  "colors": {"primary":"#2563eb","onPrimary":"#ffffff","background":"#ffffff","surface":"#f8fafc","text":"#0f172a","muted":"#64748b","accent":"#f59e0b","danger":"#dc2626","success":"#16a34a"},
  "typography": {"fontFamily":"Inter, system-ui, sans-serif","headingFontFamily":"Inter, system-ui, sans-serif","baseSizePx":16},
  "shape": {"radiusPx":8},
  "layout": {"navStyle":"sidebar","density":"comfortable"},
  "darkMode": "auto"}'::jsonb, 10),
('campus', 'Campus', 'Verde académico con acentos cálidos.', '{
  "colors": {"primary":"#15803d","onPrimary":"#ffffff","background":"#ffffff","surface":"#f0fdf4","text":"#052e16","muted":"#4b5563","accent":"#ea580c","danger":"#b91c1c","success":"#15803d"},
  "typography": {"fontFamily":"Source Sans 3, system-ui, sans-serif","headingFontFamily":"Merriweather, Georgia, serif","baseSizePx":16},
  "shape": {"radiusPx":6},
  "layout": {"navStyle":"topbar","density":"comfortable"},
  "darkMode": "light"}'::jsonb, 20),
('slate', 'Slate', 'Neutro oscuro, alto contraste, pensado para pantallas largas.', '{
  "colors": {"primary":"#38bdf8","onPrimary":"#0b1220","background":"#0f172a","surface":"#1e293b","text":"#e2e8f0","muted":"#94a3b8","accent":"#a78bfa","danger":"#f87171","success":"#4ade80"},
  "typography": {"fontFamily":"IBM Plex Sans, system-ui, sans-serif","headingFontFamily":"IBM Plex Sans, system-ui, sans-serif","baseSizePx":16},
  "shape": {"radiusPx":10},
  "layout": {"navStyle":"sidebar","density":"compact"},
  "darkMode": "dark"}'::jsonb, 30),
('sunset', 'Sunset', 'Cálido y cercano, para educación básica.', '{
  "colors": {"primary":"#db2777","onPrimary":"#ffffff","background":"#fffbf5","surface":"#fff1e6","text":"#3b0a2a","muted":"#7c5b6a","accent":"#f59e0b","danger":"#b91c1c","success":"#059669"},
  "typography": {"fontFamily":"Nunito, system-ui, sans-serif","headingFontFamily":"Nunito, system-ui, sans-serif","baseSizePx":17},
  "shape": {"radiusPx":14},
  "layout": {"navStyle":"topbar","density":"comfortable"},
  "darkMode": "light"}'::jsonb, 40);

CREATE TABLE tenant_theme (
  id               uuid PRIMARY KEY,
  tenant_id        uuid NOT NULL UNIQUE REFERENCES tenant(id) ON DELETE CASCADE,
  theme_code       text NOT NULL REFERENCES theme(code),
  overrides        jsonb NOT NULL DEFAULT '{}'::jsonb,
  logo_asset_id    uuid REFERENCES asset(id) ON DELETE SET NULL,
  favicon_asset_id uuid REFERENCES asset(id) ON DELETE SET NULL,
  custom_css       text NOT NULL DEFAULT '' CHECK (length(custom_css) <= 20000),
  version          bigint NOT NULL DEFAULT 1,
  updated_at       timestamptz NOT NULL DEFAULT now()
);
ALTER TABLE tenant_theme ENABLE ROW LEVEL SECURITY;
ALTER TABLE tenant_theme FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON tenant_theme
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());
```

- [ ] **Step 2: Test unitario del validador y de la fusión**

```java
package cloud.aulasvirtuales.lms.theming.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ThemeOverridesValidatorTest {

    private final ThemeOverridesValidator validator = new ThemeOverridesValidator();

    @Test
    void acceptsKnownKeysWithValidValues() {
        assertThatCode(() -> validator.validate(Map.of(
                "colors", Map.of("primary", "#112233", "accent", "#ABCDEF"),
                "typography", Map.of("baseSizePx", 15, "fontFamily", "Lato, sans-serif"),
                "shape", Map.of("radiusPx", 0),
                "layout", Map.of("navStyle", "topbar", "density", "compact"),
                "darkMode", "dark"))).doesNotThrowAnyException();
    }

    @Test
    void rejectsUnknownKeysBadColorsAndOutOfRange() {
        assertThatThrownBy(() -> validator.validate(Map.of("colors", Map.of("primary", "red")))).isInstanceOf(DomainException.class);
        assertThatThrownBy(() -> validator.validate(Map.of("colors", Map.of("brandX", "#112233")))).isInstanceOf(DomainException.class);
        assertThatThrownBy(() -> validator.validate(Map.of("shape", Map.of("radiusPx", 99)))).isInstanceOf(DomainException.class);
        assertThatThrownBy(() -> validator.validate(Map.of("typography", Map.of("baseSizePx", 8)))).isInstanceOf(DomainException.class);
        assertThatThrownBy(() -> validator.validate(Map.of("layout", Map.of("navStyle", "floating")))).isInstanceOf(DomainException.class);
        assertThatThrownBy(() -> validator.validate(Map.of("scripts", "alert(1)"))).isInstanceOf(DomainException.class);
        assertThatThrownBy(() -> validator.validate(Map.of("typography", Map.of("fontFamily", "x".repeat(300))))).isInstanceOf(DomainException.class);
    }

    @Test
    void deepMergeOverridesLeavesAndKeepsSiblings() {
        Map<String, Object> base = Map.of("colors", Map.of("primary", "#000000", "text", "#111111"), "darkMode", "auto");
        Map<String, Object> over = new HashMap<>();
        over.put("colors", Map.of("primary", "#ff0000"));
        Map<String, Object> merged = JsonMerge.deepMerge(base, over);
        @SuppressWarnings("unchecked") Map<String, Object> colors = (Map<String, Object>) merged.get("colors");
        assertThat(colors).containsEntry("primary", "#ff0000").containsEntry("text", "#111111");
        assertThat(merged).containsEntry("darkMode", "auto");
    }
}
```

- [ ] **Step 3: Ejecutar y ver fallo**

Run: `cd backend && ./mvnw -q test -Dtest=ThemeOverridesValidatorTest`
Expected: FAIL de compilación.

- [ ] **Step 4: `JsonMerge` y `ThemeOverridesValidator`**

```java
package cloud.aulasvirtuales.lms.theming.internal;

import java.util.LinkedHashMap;
import java.util.Map;

public final class JsonMerge {
    private JsonMerge() { }

    @SuppressWarnings("unchecked")
    public static Map<String, Object> deepMerge(Map<String, Object> base, Map<String, Object> overrides) {
        Map<String, Object> out = new LinkedHashMap<>(base == null ? Map.of() : base);
        if (overrides == null) return out;
        for (Map.Entry<String, Object> e : overrides.entrySet()) {
            Object current = out.get(e.getKey());
            Object incoming = e.getValue();
            if (incoming == null) {
                out.remove(e.getKey());
            } else if (current instanceof Map<?, ?> cm && incoming instanceof Map<?, ?> im) {
                out.put(e.getKey(), deepMerge((Map<String, Object>) cm, (Map<String, Object>) im));
            } else {
                out.put(e.getKey(), incoming);
            }
        }
        return out;
    }
}
```

```java
package cloud.aulasvirtuales.lms.theming.internal;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

@Component
public class ThemeOverridesValidator {

    private static final Pattern HEX = Pattern.compile("^#[0-9a-fA-F]{6}$");
    private static final Set<String> COLOR_KEYS = Set.of("primary", "onPrimary", "background", "surface", "text", "muted", "accent", "danger", "success");
    private static final Set<String> NAV = Set.of("sidebar", "topbar");
    private static final Set<String> DENSITY = Set.of("comfortable", "compact");
    private static final Set<String> DARK = Set.of("auto", "light", "dark");

    public void validate(Map<String, Object> o) {
        if (o == null) return;
        for (Map.Entry<String, Object> e : o.entrySet()) {
            switch (e.getKey()) {
                case "colors" -> section(e.getValue(), "colors").forEach((k, v) -> {
                    if (!COLOR_KEYS.contains(k)) fail("colors." + k, "clave desconocida");
                    if (!(v instanceof String s) || !HEX.matcher(s).matches()) fail("colors." + k, "color hex #RRGGBB");
                });
                case "typography" -> section(e.getValue(), "typography").forEach((k, v) -> {
                    switch (k) {
                        case "fontFamily", "headingFontFamily" -> {
                            if (!(v instanceof String s) || s.isBlank() || s.length() > 200 || s.contains(";") || s.contains("{"))
                                fail("typography." + k, "familia tipográfica inválida");
                        }
                        case "baseSizePx" -> range(v, 12, 20, "typography.baseSizePx");
                        default -> fail("typography." + k, "clave desconocida");
                    }
                });
                case "shape" -> section(e.getValue(), "shape").forEach((k, v) -> {
                    if (!k.equals("radiusPx")) fail("shape." + k, "clave desconocida");
                    range(v, 0, 32, "shape.radiusPx");
                });
                case "layout" -> section(e.getValue(), "layout").forEach((k, v) -> {
                    switch (k) {
                        case "navStyle" -> enumValue(v, NAV, "layout.navStyle");
                        case "density" -> enumValue(v, DENSITY, "layout.density");
                        default -> fail("layout." + k, "clave desconocida");
                    }
                });
                case "darkMode" -> enumValue(e.getValue(), DARK, "darkMode");
                default -> fail(e.getKey(), "clave desconocida");
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> section(Object v, String path) {
        if (!(v instanceof Map<?, ?>)) fail(path, "debe ser un objeto");
        return (Map<String, Object>) v;
    }

    private static void range(Object v, int min, int max, String path) {
        if (!(v instanceof Number n) || n.intValue() < min || n.intValue() > max) fail(path, "entre " + min + " y " + max);
    }

    private static void enumValue(Object v, Set<String> allowed, String path) {
        if (!(v instanceof String s) || !allowed.contains(s)) fail(path, "uno de " + allowed);
    }

    private static void fail(String path, String why) {
        throw new DomainException(ErrorCode.THEME_INVALID, path + ": " + why);
    }
}
```

- [ ] **Step 5: Test de integración del flujo de temas**

```java
package cloud.aulasvirtuales.lms.theming.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.storage.Assets;
import cloud.aulasvirtuales.lms.storage.UploadRequest;
import cloud.aulasvirtuales.lms.storage.UploadTicket;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import com.jayway.jsonpath.JsonPath;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

class ThemeFlowTest extends AbstractIntegrationTest {

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;
    @Autowired Assets assets;

    TestFixtures.ProvisionedTenant t;
    String admin;
    String root;

    @BeforeEach
    void seed() throws Exception {
        t = fixtures.provision("thm");
        admin = login(t.host(), t.adminEmail(), t.adminPassword());
        root = login("aulasvirtuales.cloud", "root@aulasvirtuales.cloud", "RootPassw0rd!");
    }

    private String login(String host, String login, String password) throws Exception {
        return JsonPath.read(mvc.post().uri("/api/auth/login").header("Host", host).contentType(MediaType.APPLICATION_JSON)
                .content("{\"login\":\"%s\",\"password\":\"%s\"}".formatted(login, password)).exchange()
                .getResponse().getContentAsString(), "$.accessToken");
    }

    private MvcTestResult putTheme(String json) {
        return mvc.put().uri("/api/tenant/theme").header("Host", t.host()).header("Authorization", "Bearer " + admin)
                .contentType(MediaType.APPLICATION_JSON).content(json).exchange();
    }

    @Test
    void newTenantGetsDefaultThemeAndPublicEndpointIsCacheable() {
        MvcTestResult r = mvc.get().uri("/api/public/theme").header("Host", t.host()).exchange();
        assertThat(r).hasStatusOk().bodyJson().extractingPath("$.themeCode").isEqualTo("aurora");
        assertThat(r).bodyJson().extractingPath("$.tokens.colors.primary").isEqualTo("#2563eb");
        String etag = r.getResponse().getHeader("ETag");
        assertThat(etag).isNotBlank();
        assertThat(r.getResponse().getHeader("Cache-Control")).contains("max-age=60");
        assertThat(mvc.get().uri("/api/public/theme").header("Host", t.host()).header("If-None-Match", etag)).hasStatus(304);
    }

    @Test
    void tenantPicksThemeAndOverridesTokens() {
        assertThat(mvc.get().uri("/api/tenant/themes").header("Host", t.host()).header("Authorization", "Bearer " + admin))
                .hasStatusOk().bodyJson().extractingPath("$[*].code").asArray().contains("aurora", "campus", "slate", "sunset");

        assertThat(putTheme("{\"themeCode\":\"slate\",\"overrides\":{\"colors\":{\"primary\":\"#ff0066\"},\"shape\":{\"radiusPx\":4}},\"customCss\":\".brand{letter-spacing:.02em}\"}"))
                .hasStatusOk().bodyJson().extractingPath("$.themeCode").isEqualTo("slate");

        MvcTestResult pub = mvc.get().uri("/api/public/theme").header("Host", t.host()).exchange();
        assertThat(pub).bodyJson().extractingPath("$.tokens.colors.primary").isEqualTo("#ff0066");
        assertThat(pub).bodyJson().extractingPath("$.tokens.colors.text").isEqualTo("#e2e8f0");   // heredado de slate
        assertThat(pub).bodyJson().extractingPath("$.tokens.shape.radiusPx").isEqualTo(4);
        assertThat(pub).bodyJson().extractingPath("$.customCss").isEqualTo(".brand{letter-spacing:.02em}");
    }

    @Test
    void invalidOverridesUnknownThemeAndHugeCssAreRejected() {
        assertThat(putTheme("{\"themeCode\":\"aurora\",\"overrides\":{\"colors\":{\"primary\":\"rojo\"}}}"))
                .hasStatus(422).bodyJson().extractingPath("$.code").isEqualTo("THEME_INVALID");
        assertThat(putTheme("{\"themeCode\":\"noexiste\",\"overrides\":{}}")).hasStatus(422);
        assertThat(putTheme("{\"themeCode\":\"aurora\",\"overrides\":{},\"customCss\":\"" + "a".repeat(20001) + "\"}")).hasStatus(422);
    }

    @Test
    void logoAssetAppearsAsPublicUrl() throws Exception {
        byte[] png = "png".getBytes();
        UploadTicket ticket = TenantContext.runAs(t.tenantId(), () ->
                assets.requestUpload(new UploadRequest("logo.png", "image/png", png.length, UploadRequest.Visibility.PUBLIC), t.adminUserId()));
        HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create(ticket.uploadUrl())).header("Content-Type", "image/png")
                .PUT(HttpRequest.BodyPublishers.ofByteArray(png)).build(), HttpResponse.BodyHandlers.discarding());
        TenantContext.runAs(t.tenantId(), () -> assets.complete(ticket.assetId()));

        assertThat(putTheme("{\"themeCode\":\"aurora\",\"overrides\":{},\"logoAssetId\":\"" + ticket.assetId() + "\"}")).hasStatusOk();
        assertThat(mvc.get().uri("/api/public/theme").header("Host", t.host())).bodyJson()
                .extractingPath("$.logoUrl").asString().contains("/t/" + t.tenantId() + "/");

        // un asset inexistente (o de otro tenant: invisible por RLS) no puede usarse como logo
        assertThat(putTheme("{\"themeCode\":\"aurora\",\"overrides\":{},\"logoAssetId\":\"" + UUID.randomUUID() + "\"}")).hasStatus(422);
    }

    @Test
    void platformCanDisableThemeAndTenantsCannotPickIt() {
        assertThat(mvc.patch().uri("/api/platform/themes/sunset").header("Host", "aulasvirtuales.cloud").header("Authorization", "Bearer " + root)
                .contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":false}")).hasStatusOk();
        assertThat(putTheme("{\"themeCode\":\"sunset\",\"overrides\":{}}")).hasStatus(422);
        assertThat(mvc.get().uri("/api/tenant/themes").header("Host", t.host()).header("Authorization", "Bearer " + admin))
                .bodyJson().extractingPath("$[*].code").asArray().doesNotContain("sunset");
        mvc.patch().uri("/api/platform/themes/sunset").header("Host", "aulasvirtuales.cloud").header("Authorization", "Bearer " + root)
                .contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":true}").exchange();
    }
}
```

- [ ] **Step 6: Ejecutar y ver fallo**

Run: `cd backend && ./mvnw -q test -Dtest=ThemeFlowTest`
Expected: FAIL (404).

- [ ] **Step 7: Entidades, repositorios, servicio e inicializador**

`theming/ResolvedTheme.java`:

```java
package cloud.aulasvirtuales.lms.theming;

import java.util.Map;

public record ResolvedTheme(String themeCode, Map<String, Object> tokens, String logoUrl, String faviconUrl, String customCss, long version) { }
```

`theming/internal/domain/Theme.java`:

```java
package cloud.aulasvirtuales.lms.theming.internal.domain;

import jakarta.persistence.*;
import java.util.Map;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "theme")
public class Theme {
    @Id private String code;
    @Column(nullable = false) private String name;
    @Column(nullable = false) private String description = "";
    @JdbcTypeCode(SqlTypes.JSON) @Column(nullable = false, columnDefinition = "jsonb") private Map<String, Object> tokens;
    @Column(nullable = false) private int version = 1;
    @Column(nullable = false) private boolean enabled = true;
    @Column(name = "sort_order", nullable = false) private int sortOrder;

    protected Theme() { }

    public String getCode() { return code; }
    public String getName() { return name; }
    public String getDescription() { return description; }
    public Map<String, Object> getTokens() { return tokens; }
    public int getVersion() { return version; }
    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }
}
```

`theming/internal/domain/TenantTheme.java`:

```java
package cloud.aulasvirtuales.lms.theming.internal.domain;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.annotations.TenantId;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "tenant_theme")
public class TenantTheme {
    @Id private UUID id;
    @TenantId @Column(name = "tenant_id", nullable = false) private UUID tenantId;
    @Column(name = "theme_code", nullable = false) private String themeCode;
    @JdbcTypeCode(SqlTypes.JSON) @Column(nullable = false, columnDefinition = "jsonb") private Map<String, Object> overrides = new HashMap<>();
    @Column(name = "logo_asset_id") private UUID logoAssetId;
    @Column(name = "favicon_asset_id") private UUID faviconAssetId;
    @Column(name = "custom_css", nullable = false) private String customCss = "";
    @Column(nullable = false) private long version = 1;
    @Column(name = "updated_at", nullable = false) private Instant updatedAt = Instant.now();

    protected TenantTheme() { }

    public TenantTheme(String themeCode) {
        this.id = UUID.randomUUID();
        this.themeCode = themeCode;
    }

    public String getThemeCode() { return themeCode; }
    public Map<String, Object> getOverrides() { return overrides; }
    public UUID getLogoAssetId() { return logoAssetId; }
    public UUID getFaviconAssetId() { return faviconAssetId; }
    public String getCustomCss() { return customCss; }
    public long getVersion() { return version; }

    public void update(String themeCode, Map<String, Object> overrides, UUID logoAssetId, UUID faviconAssetId, String customCss) {
        this.themeCode = themeCode;
        this.overrides = overrides == null ? new HashMap<>() : new HashMap<>(overrides);
        this.logoAssetId = logoAssetId;
        this.faviconAssetId = faviconAssetId;
        this.customCss = customCss == null ? "" : customCss;
        this.version++;
        this.updatedAt = Instant.now();
    }
}
```

Repositorios:

```java
package cloud.aulasvirtuales.lms.theming.internal.repo;

import cloud.aulasvirtuales.lms.theming.internal.domain.Theme;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ThemeRepository extends JpaRepository<Theme, String> {
    List<Theme> findAllByOrderBySortOrder();
    List<Theme> findByEnabledTrueOrderBySortOrder();
}
```

```java
package cloud.aulasvirtuales.lms.theming.internal.repo;

import cloud.aulasvirtuales.lms.theming.internal.domain.TenantTheme;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface TenantThemeRepository extends JpaRepository<TenantTheme, UUID> {
    Optional<TenantTheme> findFirstByOrderByUpdatedAtDesc();   // con RLS + @TenantId solo hay una fila visible
}
```

`theming/internal/ThemeService.java`:

```java
package cloud.aulasvirtuales.lms.theming.internal;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.storage.Assets;
import cloud.aulasvirtuales.lms.theming.ResolvedTheme;
import cloud.aulasvirtuales.lms.theming.internal.domain.TenantTheme;
import cloud.aulasvirtuales.lms.theming.internal.domain.Theme;
import cloud.aulasvirtuales.lms.theming.internal.repo.TenantThemeRepository;
import cloud.aulasvirtuales.lms.theming.internal.repo.ThemeRepository;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional
public class ThemeService {

    public static final String DEFAULT_THEME = "aurora";

    public record ThemeSummary(String code, String name, String description, Map<String, Object> tokens, boolean enabled) { }
    public record TenantThemeView(String themeCode, Map<String, Object> overrides, UUID logoAssetId, UUID faviconAssetId, String customCss, long version) { }
    public record ThemeUpdate(String themeCode, Map<String, Object> overrides, UUID logoAssetId, UUID faviconAssetId, String customCss) { }

    private final ThemeRepository themes;
    private final TenantThemeRepository tenantThemes;
    private final ThemeOverridesValidator validator;
    private final Assets assets;

    public ThemeService(ThemeRepository themes, TenantThemeRepository tenantThemes, ThemeOverridesValidator validator, Assets assets) {
        this.themes = themes;
        this.tenantThemes = tenantThemes;
        this.validator = validator;
        this.assets = assets;
    }

    @Transactional(readOnly = true)
    public ResolvedTheme resolve() {
        TenantTheme tt = tenantThemes.findFirstByOrderByUpdatedAtDesc().orElse(null);
        String code = tt == null ? DEFAULT_THEME : tt.getThemeCode();
        Theme theme = themes.findById(code).orElseGet(() -> themes.findById(DEFAULT_THEME).orElseThrow());
        Map<String, Object> tokens = JsonMerge.deepMerge(theme.getTokens(), tt == null ? Map.of() : tt.getOverrides());
        String logo = tt == null || tt.getLogoAssetId() == null ? null : assets.publicUrl(tt.getLogoAssetId()).orElse(null);
        String favicon = tt == null || tt.getFaviconAssetId() == null ? null : assets.publicUrl(tt.getFaviconAssetId()).orElse(null);
        long version = (tt == null ? 0 : tt.getVersion()) * 1000L + theme.getVersion();
        return new ResolvedTheme(theme.getCode(), tokens, logo, favicon, tt == null ? "" : tt.getCustomCss(), version);
    }

    @Transactional(readOnly = true)
    public List<ThemeSummary> catalog(boolean onlyEnabled) {
        return (onlyEnabled ? themes.findByEnabledTrueOrderBySortOrder() : themes.findAllByOrderBySortOrder()).stream()
                .map(t -> new ThemeSummary(t.getCode(), t.getName(), t.getDescription(), t.getTokens(), t.isEnabled())).toList();
    }

    @Transactional(readOnly = true)
    public TenantThemeView current() {
        return tenantThemes.findFirstByOrderByUpdatedAtDesc().map(this::view)
                .orElse(new TenantThemeView(DEFAULT_THEME, Map.of(), null, null, "", 0));
    }

    public TenantThemeView update(ThemeUpdate u) {
        Theme theme = themes.findById(u.themeCode() == null ? "" : u.themeCode())
                .filter(Theme::isEnabled)
                .orElseThrow(() -> new DomainException(ErrorCode.THEME_INVALID, "themeCode"));
        validator.validate(u.overrides());
        if (u.customCss() != null && u.customCss().length() > 20_000) throw new DomainException(ErrorCode.THEME_INVALID, "customCss > 20000");
        requirePublicAsset(u.logoAssetId(), "logoAssetId");
        requirePublicAsset(u.faviconAssetId(), "faviconAssetId");
        TenantTheme tt = tenantThemes.findFirstByOrderByUpdatedAtDesc().orElseGet(() -> tenantThemes.save(new TenantTheme(theme.getCode())));
        tt.update(theme.getCode(), u.overrides(), u.logoAssetId(), u.faviconAssetId(), u.customCss());
        return view(tt);
    }

    private void requirePublicAsset(UUID assetId, String field) {
        if (assetId != null && assets.publicUrl(assetId).isEmpty()) throw new DomainException(ErrorCode.THEME_INVALID, field);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void initializeTenant(UUID tenantId) {
        TenantContext.runAs(tenantId, () -> tenantThemes.save(new TenantTheme(DEFAULT_THEME)));
    }

    public void setEnabled(String code, boolean enabled) {
        Theme t = themes.findById(code).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        t.setEnabled(enabled);
    }

    private TenantThemeView view(TenantTheme tt) {
        return new TenantThemeView(tt.getThemeCode(), tt.getOverrides(), tt.getLogoAssetId(), tt.getFaviconAssetId(), tt.getCustomCss(), tt.getVersion());
    }
}
```

`theming/internal/ThemingTenantInitializer.java`:

```java
package cloud.aulasvirtuales.lms.theming.internal;

import cloud.aulasvirtuales.lms.tenancy.TenantInitializer;
import cloud.aulasvirtuales.lms.tenancy.TenantProvisioningContext;
import org.springframework.stereotype.Component;

@Component
public class ThemingTenantInitializer implements TenantInitializer {
    private final ThemeService themes;
    public ThemingTenantInitializer(ThemeService themes) { this.themes = themes; }

    @Override public int getOrder() { return 30; }

    @Override
    public void initialize(TenantProvisioningContext ctx) { themes.initializeTenant(ctx.tenantId()); }
}
```

- [ ] **Step 8: Controladores**

`theming/internal/web/PublicThemeController.java`:

```java
package cloud.aulasvirtuales.lms.theming.internal.web;

import cloud.aulasvirtuales.lms.theming.ResolvedTheme;
import cloud.aulasvirtuales.lms.theming.internal.ThemeService;
import java.util.concurrent.TimeUnit;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class PublicThemeController {

    private final ThemeService themes;

    public PublicThemeController(ThemeService themes) {
        this.themes = themes;
    }

    @GetMapping("/api/public/theme")
    public ResponseEntity<ResolvedTheme> theme(@RequestHeader(value = "If-None-Match", required = false) String ifNoneMatch) {
        ResolvedTheme resolved = themes.resolve();
        String etag = "\"" + resolved.themeCode() + "-" + resolved.version() + "-" + Integer.toHexString(resolved.hashCode()) + "\"";
        CacheControl cache = CacheControl.maxAge(60, TimeUnit.SECONDS).cachePublic();
        if (etag.equals(ifNoneMatch)) return ResponseEntity.status(304).eTag(etag).cacheControl(cache).build();
        return ResponseEntity.ok().eTag(etag).cacheControl(cache).body(resolved);
    }
}
```

`theming/internal/web/TenantThemeController.java`:

```java
package cloud.aulasvirtuales.lms.theming.internal.web;

import cloud.aulasvirtuales.lms.theming.internal.ThemeService;
import java.util.List;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/tenant")
@PreAuthorize("@perm.has('tenant:theme:manage')")
public class TenantThemeController {

    private final ThemeService themes;

    public TenantThemeController(ThemeService themes) {
        this.themes = themes;
    }

    @GetMapping("/themes")
    public List<ThemeService.ThemeSummary> catalog() { return themes.catalog(true); }

    @GetMapping("/theme")
    public ThemeService.TenantThemeView current() { return themes.current(); }

    @PutMapping("/theme")
    public ThemeService.TenantThemeView update(@RequestBody ThemeService.ThemeUpdate body) { return themes.update(body); }
}
```

`theming/internal/web/PlatformThemeController.java`:

```java
package cloud.aulasvirtuales.lms.theming.internal.web;

import cloud.aulasvirtuales.lms.theming.internal.ThemeService;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/platform/themes")
public class PlatformThemeController {

    public record Toggle(boolean enabled) { }

    private final ThemeService themes;

    public PlatformThemeController(ThemeService themes) {
        this.themes = themes;
    }

    @GetMapping
    public List<ThemeService.ThemeSummary> all() { return themes.catalog(false); }

    @PatchMapping("/{code}")
    public Map<String, Object> toggle(@PathVariable String code, @RequestBody Toggle body) {
        themes.setEnabled(code, body.enabled());
        return Map.of("code", code, "enabled", body.enabled());
    }
}
```

- [ ] **Step 9: Ejecutar tests**

Run: `cd backend && ./mvnw -q test -Dtest='ThemeOverridesValidatorTest,ThemeFlowTest,RegistrationFlowTest,ModularityTest'`
Expected: PASS. `theming` depende de `tenancy`, `storage`, `shared`; `storage` no debe importar `theming`. Si el ETag cambia entre dos llamadas idénticas, confirma que `ResolvedTheme` es un `record` (su `hashCode` es estable para el mismo contenido).

- [ ] **Step 10: Commit**

```bash
git add backend
git commit -m "feat(theming): catálogo de temas por tokens, personalización por tenant y endpoint público cacheable

Co-Authored-By: Claude Fable 5.1 <noreply@anthropic.com>"
```

---

### Task 13: Operación — Dockerfile, compose de servidor único con Caddy, logs JSON, OpenAPI, probes y guía de despliegue

**Files:**
- Create: `backend/Dockerfile`, `backend/.dockerignore`
- Create: `backend/src/main/resources/logback-spring.xml`, `application-prod.yml`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/platform/internal/OpenApiConfig.java`, `DevCorsConfig.java`
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/auth/internal/SecurityConfig.java` (añadir `.cors(c -> { })`)
- Create: `infra/docker-compose.prod.yml`, `infra/caddy/Dockerfile`, `infra/caddy/Caddyfile`, `infra/smoke.sh`
- Create: `docs/deploy.md`, `backend/README.md`
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/platform/internal/OpsEndpointsTest.java`

**Interfaces:**
- Consumes: todo lo anterior.
- Produces: imagen `aulasvirtuales/backend`, compose productivo (`caddy`, `app`, `postgres`, `minio`), OpenAPI en `/v3/api-docs` con esquema `bearerAuth`.

- [ ] **Step 1: Test de endpoints operativos**

```java
package cloud.aulasvirtuales.lms.platform.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

class OpsEndpointsTest extends AbstractIntegrationTest {

    @Autowired MockMvcTester mvc;

    @Test
    void probesAndApiDocsAreReachableWithoutTenantOrToken() {
        assertThat(mvc.get().uri("/actuator/health/liveness").header("Host", "10.0.0.1")).hasStatusOk();
        assertThat(mvc.get().uri("/actuator/health/readiness").header("Host", "10.0.0.1")).hasStatusOk();
        assertThat(mvc.get().uri("/v3/api-docs").header("Host", "aulasvirtuales.cloud")).hasStatusOk()
                .bodyJson().extractingPath("$.components.securitySchemes.bearerAuth.scheme").isEqualTo("bearer");
    }

    @Test
    void sensitiveActuatorEndpointsAreNotExposed() {
        assertThat(mvc.get().uri("/actuator/env").header("Host", "10.0.0.1").exchange().getResponse().getStatus()).isIn(401, 404);
        assertThat(mvc.get().uri("/actuator/beans").header("Host", "10.0.0.1").exchange().getResponse().getStatus()).isIn(401, 404);
    }
}
```

- [ ] **Step 2: Ejecutar y ver fallo**

Run: `cd backend && ./mvnw -q test -Dtest=OpsEndpointsTest`
Expected: FAIL en `securitySchemes.bearerAuth` (no existe `OpenApiConfig`).

- [ ] **Step 3: OpenAPI, CORS de desarrollo, logs y perfil prod**

`platform/internal/OpenApiConfig.java`:

```java
package cloud.aulasvirtuales.lms.platform.internal;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class OpenApiConfig {
    @Bean
    OpenAPI openApi() {
        return new OpenAPI()
                .info(new Info().title("Aulas Virtuales API").version("v1")
                        .description("API multi-tenant. El tenant se resuelve por el Host de la petición."))
                .components(new Components().addSecuritySchemes("bearerAuth",
                        new SecurityScheme().type(SecurityScheme.Type.HTTP).scheme("bearer").bearerFormat("JWT")))
                .addSecurityItem(new SecurityRequirement().addList("bearerAuth"));
    }
}
```

`platform/internal/DevCorsConfig.java` (solo perfil `dev`; en producción Caddy sirve frontend y API en el mismo origen):

```java
package cloud.aulasvirtuales.lms.platform.internal;

import java.util.List;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

@Configuration
@Profile("dev")
public class DevCorsConfig {
    @Bean
    CorsConfigurationSource corsConfigurationSource() {
        CorsConfiguration c = new CorsConfiguration();
        c.setAllowedOriginPatterns(List.of("http://localhost:3000", "http://*.localhost:3000"));
        c.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
        c.setAllowedHeaders(List.of("*"));
        c.setExposedHeaders(List.of("ETag"));
        c.setAllowCredentials(true);
        UrlBasedCorsConfigurationSource s = new UrlBasedCorsConfigurationSource();
        s.registerCorsConfiguration("/**", c);
        return s;
    }
}
```

En `SecurityConfig` (Tarea 8) añade `.cors(c -> { })` justo después de `.csrf(AbstractHttpConfigurer::disable)`; Spring Security usará el bean `CorsConfigurationSource` cuando exista y no hará nada en los demás perfiles.

`backend/src/main/resources/logback-spring.xml`:

```xml
<?xml version="1.0" encoding="UTF-8"?>
<configuration>
  <springProfile name="prod">
    <appender name="JSON" class="ch.qos.logback.core.ConsoleAppender">
      <encoder class="net.logstash.logback.encoder.LogstashEncoder">
        <includeMdcKeyName>tenant</includeMdcKeyName>
        <customFields>{"app":"aulasvirtuales-backend"}</customFields>
      </encoder>
    </appender>
    <root level="INFO"><appender-ref ref="JSON"/></root>
  </springProfile>
  <springProfile name="!prod">
    <include resource="org/springframework/boot/logging/logback/defaults.xml"/>
    <include resource="org/springframework/boot/logging/logback/console-appender.xml"/>
    <root level="INFO"><appender-ref ref="CONSOLE"/></root>
  </springProfile>
</configuration>
```

`backend/src/main/resources/application-prod.yml`:

```yaml
management:
  endpoint:
    health:
      show-details: never
spring:
  datasource:
    hikari:
      maximum-pool-size: ${DB_POOL_SIZE:8}
logging:
  level:
    root: INFO
    org.hibernate.SQL: WARN
```

- [ ] **Step 4: Dockerfile y `.dockerignore`**

`backend/Dockerfile`:

```dockerfile
# syntax=docker/dockerfile:1
FROM eclipse-temurin:21-jdk AS build
WORKDIR /src
COPY .mvn .mvn
COPY mvnw pom.xml ./
RUN --mount=type=cache,target=/root/.m2 ./mvnw -q -B dependency:go-offline
COPY src src
RUN --mount=type=cache,target=/root/.m2 ./mvnw -q -B -DskipTests package && \
    mv target/*.jar /app.jar

FROM eclipse-temurin:21-jre
RUN apt-get update && apt-get install -y --no-install-recommends curl && rm -rf /var/lib/apt/lists/* && \
    useradd -r -u 10001 app
WORKDIR /app
COPY --from=build /app.jar /app/app.jar
USER app
ENV PORT=8080 SPRING_PROFILES_ACTIVE=prod JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75 -XX:+UseG1GC"
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
```

`backend/.dockerignore`:

```
target/
.idea/
*.iml
.git
```

Verifica: `cd backend && docker build -t aulasvirtuales/backend:dev .` y, con el compose de dev levantado, `docker run --rm -e SPRING_PROFILES_ACTIVE=dev -e DB_URL=jdbc:postgresql://host.docker.internal:5432/aulas -e S3_ENDPOINT=http://host.docker.internal:9000 -p 8080:8080 aulasvirtuales/backend:dev` → `curl -s localhost:8080/actuator/health/readiness` responde `{"status":"UP"}`.

- [ ] **Step 5: Compose de servidor único y Caddy**

`infra/caddy/Dockerfile` (Caddy con plugin DNS de Cloudflare para el certificado wildcard):

```dockerfile
FROM caddy:2-builder AS builder
RUN xcaddy build --with github.com/caddy-dns/cloudflare

FROM caddy:2
COPY --from=builder /usr/bin/caddy /usr/bin/caddy
```

`infra/caddy/Caddyfile`:

```caddyfile
{
    email {$ACME_EMAIL}
    on_demand_tls {
        ask http://app:8080/internal/tls/allow
    }
}

(routes) {
    encode zstd gzip
    @api path /api/* /.well-known/* /actuator/health/*
    handle @api {
        reverse_proxy app:8080 {
            header_up X-Forwarded-Host {host}
            header_up X-Forwarded-Proto {scheme}
        }
    }
    handle {
        # Frontend Next.js (fase siguiente). Mientras tanto responde 503.
        respond "Frontend pendiente" 503
    }
}

# Plataforma y subdominios: certificado wildcard por DNS-01 (Cloudflare)
{$APP_BASE_DOMAIN}, *.{$APP_BASE_DOMAIN} {
    tls {
        dns cloudflare {$CLOUDFLARE_API_TOKEN}
    }
    import routes
}

# Dominios propios de las instituciones: certificado bajo demanda, autorizado por el backend
https:// {
    tls {
        on_demand
    }
    import routes
}
```

`infra/docker-compose.prod.yml`:

```yaml
services:
  caddy:
    build: ./caddy
    restart: unless-stopped
    ports: ["80:80", "443:443", "443:443/udp"]
    environment:
      ACME_EMAIL: ${ACME_EMAIL}
      APP_BASE_DOMAIN: ${APP_BASE_DOMAIN}
      CLOUDFLARE_API_TOKEN: ${CLOUDFLARE_API_TOKEN}
    volumes:
      - ./caddy/Caddyfile:/etc/caddy/Caddyfile:ro
      - caddy_data:/data
      - caddy_config:/config
    depends_on: [app]

  app:
    image: aulasvirtuales/backend:${APP_VERSION:-latest}
    build: ../backend
    restart: unless-stopped
    env_file: .env
    environment:
      SPRING_PROFILES_ACTIVE: prod
      PORT: 8080
    deploy:
      replicas: ${APP_REPLICAS:-2}
    depends_on:
      postgres:
        condition: service_healthy
    healthcheck:
      test: ["CMD-SHELL", "curl -fs http://localhost:8080/actuator/health/readiness || exit 1"]
      interval: 15s
      timeout: 5s
      retries: 10

  postgres:
    image: postgres:17
    restart: unless-stopped
    environment:
      POSTGRES_DB: aulas
      POSTGRES_USER: ${DB_USER:-aulas}
      POSTGRES_PASSWORD: ${DB_PASSWORD}
    volumes: ["pgdata:/var/lib/postgresql/data"]
    healthcheck:
      test: ["CMD-SHELL", "pg_isready -U ${DB_USER:-aulas} -d aulas"]
      interval: 5s
      retries: 20

  minio:
    image: minio/minio:latest
    restart: unless-stopped
    command: server /data --console-address ":9001"
    environment:
      MINIO_ROOT_USER: ${S3_ACCESS_KEY}
      MINIO_ROOT_PASSWORD: ${S3_SECRET_KEY}
    volumes: ["miniodata:/data"]

volumes:
  pgdata:
  miniodata:
  caddy_data:
  caddy_config:
```

`infra/smoke.sh`:

```bash
#!/usr/bin/env bash
# Uso: ./infra/smoke.sh https://aulasvirtuales.cloud   |   ./infra/smoke.sh http://localhost:8080 localhost
set -euo pipefail
BASE="${1:-http://localhost:8080}"
HOST_HEADER="${2:-}"
H=(); [[ -n "$HOST_HEADER" ]] && H=(-H "Host: $HOST_HEADER")
echo "readiness:"; curl -fsS "${H[@]}" "$BASE/actuator/health/readiness"; echo
echo "jwks:"; curl -fsS "${H[@]}" "$BASE/.well-known/jwks.json" | head -c 120; echo
SLUG="smoke-$(date +%s)"
echo "registro $SLUG:"
curl -fsS "${H[@]}" -H 'Content-Type: application/json' "$BASE/api/public/registrations" -d "{
  \"institutionName\":\"Smoke $SLUG\",\"slug\":\"$SLUG\",\"adminEmail\":\"admin@$SLUG.test\",
  \"adminPassword\":\"SmokeClave123\",\"adminDisplayName\":\"Smoke\",\"locale\":\"es\"}"; echo
echo "OK"
```

Hazlo ejecutable: `chmod +x infra/smoke.sh`.

- [ ] **Step 6: Documentación de despliegue y README del backend**

`docs/deploy.md`:

```markdown
# Despliegue

## 1. Servidor único (Docker Compose)

1. DNS: `A aulasvirtuales.cloud → IP`, `A *.aulasvirtuales.cloud → IP`. Token de API de Cloudflare con permiso `Zone:DNS:Edit` para el wildcard.
2. `cp infra/.env.example infra/.env` y rellena `DB_PASSWORD`, `AUTH_JWT_PRIVATE_KEY_PEM`, `PLATFORM_ADMIN_*`, `S3_*`, `ACME_EMAIL`, `CLOUDFLARE_API_TOKEN`, `INTERNAL_TOKEN` (opcional).
   Clave JWT en una línea: `openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 | awk 'NF {sub(/\r/, ""); printf "%s\\n",$0;}'`.
3. `docker compose -f infra/docker-compose.prod.yml --env-file infra/.env up -d --build`.
4. `./infra/smoke.sh https://aulasvirtuales.cloud`.
5. Escalar: `APP_REPLICAS=4 docker compose -f infra/docker-compose.prod.yml --env-file infra/.env up -d --scale app=4`. Caddy balancea por el DNS interno del servicio `app`.

Dominios propios: la institución apunta `CNAME <dominio> → <slug>.aulasvirtuales.cloud` (o `A → IP`) y publica el `TXT _aulasvirtuales-verify.<dominio>` que le entrega la API; tras `POST /api/tenant/domains/{id}/verify`, Caddy emite el certificado en la primera visita (`on_demand_tls` consulta `/internal/tls/allow`).

## 2. Google Cloud Run

- Imagen: `gcloud builds submit backend --tag REGION-docker.pkg.dev/PROJECT/aulas/backend:TAG`.
- Base de datos: Cloud SQL PostgreSQL 17 por IP privada + Serverless VPC Access (`DB_URL=jdbc:postgresql://10.x.x.x:5432/aulas`). El conector de Cloud SQL (`com.google.cloud.sql:postgres-socket-factory`) se añade al `pom.xml` cuando se adopte.
- Almacenamiento: bucket GCS con **interoperabilidad S3** (claves HMAC): `S3_ENDPOINT=https://storage.googleapis.com`, `S3_PATH_STYLE=true`, `S3_PUBLIC_BASE_URL=https://storage.googleapis.com/<bucket>`; o Cloudflare R2 (`S3_ENDPOINT=https://<account>.r2.cloudflarestorage.com`).
- Despliegue: `gcloud run deploy aulas-backend --image ... --region REGION --min-instances 1 --max-instances 20 --concurrency 80 --cpu 2 --memory 1Gi --set-env-vars SPRING_PROFILES_ACTIVE=prod,APP_BASE_DOMAIN=aulasvirtuales.cloud,APP_PLATFORM_HOSTS=aulasvirtuales.cloud,www.aulasvirtuales.cloud --set-secrets AUTH_JWT_PRIVATE_KEY_PEM=jwt-key:latest,DB_PASSWORD=db-pass:latest,S3_SECRET_KEY=s3-secret:latest`.
- Probes: startup/liveness `GET /actuator/health/liveness`, readiness `GET /actuator/health/readiness`.
- Dominios: wildcard `*.aulasvirtuales.cloud` con **Global External HTTPS Load Balancer + Certificate Manager** (autorización DNS) delante del servicio, o Cloudflare (proxy) con origen Cloud Run. Dominios propios: Cloudflare for SaaS (custom hostnames) o Certificate Manager por dominio; ambos pueden consultar `/internal/tls/allow` antes de emitir.
- Estado: nada en disco; caches locales con TTL 60 s. Con más de ~5 instancias, mover `RateLimitFilter` y las caches de host/permisos a Redis (Memorystore).

## 3. Variables de entorno

Ver `infra/.env.example`. Obligatorias en producción: `DB_URL`, `DB_USER`, `DB_PASSWORD`, `APP_BASE_DOMAIN`, `APP_PLATFORM_HOSTS`, `AUTH_ISSUER`, `AUTH_JWT_PRIVATE_KEY_PEM`, `S3_ENDPOINT`, `S3_BUCKET`, `S3_ACCESS_KEY`, `S3_SECRET_KEY`, `S3_PUBLIC_BASE_URL`, `PLATFORM_ADMIN_EMAIL`, `PLATFORM_ADMIN_PASSWORD` (solo primer arranque).
```

`backend/README.md`:

```markdown
# Backend — Aulas Virtuales v2

Spring Boot 4 · Java 21 · PostgreSQL 17 · S3. Multi-tenant por fila con Row Level Security.

    docker compose -f ../infra/docker-compose.dev.yml up -d
    ./mvnw spring-boot:run -Dspring-boot.run.profiles=dev
    ./mvnw verify                     # tests (Testcontainers: necesita Docker)

- Plataforma: `http://localhost:8080` · Tenant: `http://<slug>.localhost:8080`
- OpenAPI: `http://localhost:8080/swagger-ui.html`
- Diseño: `../docs/superpowers/specs/2026-10-06-base-plataforma-multitenant-diseno.md`
- Módulos (Spring Modulith): `shared`, `tenancy`, `identity`, `access`, `auth`, `theming`, `storage`, `platform`.

Reglas: esquema solo por Flyway; tablas con `tenant_id` solo vía JPA; mensajes en `messages*.properties` (es/en).
```

- [ ] **Step 7: Ejecutar toda la suite y construir la imagen**

Run: `cd backend && ./mvnw -q verify && docker build -q -t aulasvirtuales/backend:dev .`
Expected: `BUILD SUCCESS`, imagen construida.

- [ ] **Step 8: Commit**

```bash
git add backend infra docs/deploy.md
git commit -m "chore(ops): Dockerfile, compose de servidor único con Caddy, logs JSON, OpenAPI y guía de despliegue

Co-Authored-By: Claude Fable 5.1 <noreply@anthropic.com>"
```

---

### Task 14: Memoria del proyecto (Obsidian) — ADR aceptados, estado actual, aprendizajes y backlog

**Files:**
- Modify: `memory/decisions/0013-multitenancy-rls.md`, `0014-resolucion-host-dominios.md`, `0015-auth-jwt-stateless.md`, `0016-temas-tokens.md`, `0017-almacenamiento-s3.md` (`estado: propuesta` → `estado: aceptada`)
- Modify: `memory/context/estado-actual.md`, `memory/knowledge/aprendizajes.md`, `memory/tasks/backlog.md`, `memory/00-index.md`

Los cinco ADR ya existen como `propuesta` (creados al redactar este plan). Esta tarea los acepta y registra lo aprendido al implementar. Usa la skill `obsidian-markdown` para mantener wikilinks y properties.

- [ ] **Step 1: Aceptar ADR 0013–0017**

```bash
cd /Users/juanpabloparedesmunoz/Documents/LocalDevelopment/aulasvirtualesv2
for f in memory/decisions/001[3-7]-*.md; do sed -i '' 's/^estado: propuesta/estado: aceptada/' "$f"; done
grep -l "estado: aceptada" memory/decisions/001[3-7]-*.md | wc -l    # debe imprimir 5
```

- [ ] **Step 2: Actualizar `estado-actual.md`**

Cambia `estado: idea` por `estado: en-construccion`, `actualizado:` a la fecha de hoy, y añade bajo `## Hecho` (antes de `## En curso`):

```markdown
- **Base backend implementada** (plan `docs/superpowers/plans/2026-10-06-base-plataforma-multitenant.md`): monolito modular Spring Boot 4 (módulos `shared`, `tenancy`, `identity`, `access`, `auth`, `theming`, `storage`, `platform`), multi-tenant por fila con RLS forzada ([[0013-multitenancy-rls]]), registro de instituciones con subdominio o dominio propio verificado por TXT y TLS bajo demanda ([[0014-resolucion-host-dominios]]), login local con JWT RS256 + refresh rotatorio y SPI `AuthMethod` ([[0015-auth-jwt-stateless]]), permisos rol×capability×nodo ([[0003-permisos-roles-contextos]]), temas por tokens con overrides ([[0016-temas-tokens]]), assets en S3 por URL prefirmada ([[0017-almacenamiento-s3]]), i18n es/en, Docker + Caddy + guía Cloud Run (`docs/deploy.md`).
```

Sustituye el contenido de `## En curso` por:

```markdown
- Frontend Next.js (consume `GET /api/public/tenant`, `GET /api/public/theme`, `GET /api/public/auth-methods`, `POST /api/auth/*`).
- Siguiente fase de dominio: categorías/cursos/secciones y matrícula ([[moodle-sintesis-nueva-plataforma]] §4 MVP), sobre `scope_node` niveles 40/50.
```

- [ ] **Step 3: Registrar aprendizajes**

Añade al final de `memory/knowledge/aprendizajes.md`:

```markdown
## 2026-10 — Base backend multi-tenant
- **RLS + Hibernate**: `MultiTenantConnectionProvider` fija `app.tenant_id` con `set_config(..., false)` y lo limpia al devolver la conexión; `FORCE ROW LEVEL SECURITY` filtra incluso al dueño de la tabla. `JdbcClient` no pasa por ahí → ve cero filas: regla "tablas con `tenant_id` solo vía JPA".
- **`runAs` y transacciones**: cambiar de tenant dentro de una transacción abierta no cambia la conexión. Todo `TenantContext.runAs` va con `REQUIRES_NEW` (inicializadores de aprovisionamiento, `PermissionService.initializeTenant`, `ThemeService.initializeTenant`).
- **Lanzar + persistir no conviven**: marcar un estado y lanzar `DomainException` en el mismo método transaccional se revierte. O se usa un bean auxiliar con `REQUIRES_NEW` (contador de bloqueo de login) o se acepta no persistir (verificación de dominio, assets rechazados).
- **Spring Boot 4**: generar con Initializr para obtener los starters correctos (`-webmvc`, `-test` separados); `@AutoConfigureMockMvc` cambió de paquete; `MockMvcTester` + AssertJ es la forma cómoda de probar.
- **Modulith**: las interfaces de extensión (`TenantInitializer`, `AuthMethod`, `DnsVerifier`, `EmailSender`) viven en el paquete raíz del módulo dueño o en `shared`; `ApplicationModules.verify()` atrapa ciclos pronto.
- **Lecciones Moodle aplicadas**: orden de `authenticate_user_login` (usuario → suspendido → bloqueado → contraseña), ventana deslizante de bloqueo, re-hash transparente, `PROHIBIT` absoluto en la cadena de nodos, rol implícito AUTHENTICATED ([[moodle-autenticacion-sesiones]], [[moodle-profundo-diseno-equivalente-spring-postgresql]]).
```

- [ ] **Step 4: Backlog e índice**

En `memory/tasks/backlog.md`, bajo `## Ideas iniciales`, antepón `✅ ` a "Crear estructura monorepo" y a "Diseñar DDL de identity/access/catalog/enrollment" (añade "(identity y access hechos; catalog y enrollment pendientes)"), y añade:

```markdown
## Siguiente fase (tras la base backend)
- Frontend Next.js: shell multi-tenant por host, login, selector de tema con tokens de `GET /api/public/theme`, i18n con next-intl.
- Dominio: `catalog` (categorías, cursos, secciones) y `enrollment` sobre `scope_node` niveles 40/50 ([[0003-permisos-roles-contextos]]).
- Auth: segundo `AuthMethod` (OIDC) y MFA; usar la tabla `tenant_auth_method`.
- Operación: Redis para `RateLimitFilter` y caches cuando haya >5 instancias; adaptador SMTP real para `EmailSender`; tarea programada que limpie `refresh_token` expirados y assets `PENDING` > 24 h.
```

En `memory/00-index.md`, añade bajo `## Mapa`:

```markdown
- Diseño y plan de la base backend: `docs/superpowers/specs/2026-10-06-base-plataforma-multitenant-diseno.md` · `docs/superpowers/plans/2026-10-06-base-plataforma-multitenant.md` · ADR [[0013-multitenancy-rls]] … [[0017-almacenamiento-s3]]
```

- [ ] **Step 5: Commit**

```bash
git add memory
git commit -m "docs(memoria): ADR 0013-0017 aceptados, estado actual, aprendizajes y backlog tras la base backend

Co-Authored-By: Claude Fable 5.1 <noreply@anthropic.com>"
```
