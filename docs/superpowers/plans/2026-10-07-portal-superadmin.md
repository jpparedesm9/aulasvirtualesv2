# Portal superadmin separado — Plan de implementación

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Un portal superadmin con frontend y backend propios (segundo proceso, otro subdominio) desde el que se configura Cloudflare R2 en caliente, y mover a él toda la consola de plataforma.

**Architecture:** Mismo jar con perfil `platform` (segundo contenedor, `admin-api.`), mismo Postgres. Los ajustes viven en `platform_setting` (secretos AES-GCM) y la app pública los lee con caché de 30 s y reconstruye el cliente S3 al cambiar. El frontend es la misma app Next con la variable de runtime `APP_MODE` (`all` | `public` | `admin`): el Worker `aulasvirtuales-admin` es el mismo bundle OpenNext desplegado con `APP_MODE=admin`.

**Tech Stack:** Spring Boot 4 + Modulith + JdbcClient + AWS SDK v2 S3 + Testcontainers (Postgres 17, MinIO); Next 16 + OpenNext/Cloudflare + Vitest + Playwright; Docker Compose + Caddy; Cloudflare Workers/Access.

**Spec:** `docs/superpowers/specs/2026-10-07-portal-superadmin-diseno.md` · ADR `memory/decisions/0022-portal-superadmin-separado.md`

**Desviaciones deliberadas respecto a la spec (más simples, mismo efecto):**
1. `APP_MODE` es una variable de **runtime** (`wrangler vars`), no de build: un solo `pnpm cf:build` y dos despliegues (`wrangler.jsonc` → público, `wrangler.admin.jsonc` → admin). El valor por defecto es `all` (comportamiento actual: dev, E2E y Docker de servidor único).
2. `platform_audit.detail` es `text` (no `jsonb`): Jackson 3 en Boot 4 hace costoso construir JSON a mano y solo se guardan claves y resultados.
3. Los límites de tasa de `test`/`prepare` (10/min por IP) se añaden como constantes en `RateLimitFilter` (sin nueva propiedad).

## Global Constraints

- Paquete raíz backend `cloud.aulasvirtuales.lms`; un paquete de primer nivel por módulo Modulith. Nuevo módulo: `settings` (lo público en su raíz, el resto en `internal`). `storage` puede depender de `settings`; `settings` solo de `shared`.
- Migración siguiente: `V8__platform_settings.sql` (la última existente es `V7__theme_tokens_v2.sql`).
- Secretos nunca en logs, auditoría ni respuestas de API (solo `set` y `last4`).
- Spring Security: `/api/platform/**` exige `hasAuthority("PLATFORM_ADMIN")` cuando `app.platform.admin-api-enabled=true`, y `denyAll()` cuando es `false`. La propiedad tiene por defecto `true` (los 262 tests existentes siguen verdes).
- Cada `@ConditionalOnProperty` usa `name = "app.platform.admin-api-enabled", havingValue = "true", matchIfMissing = true`.
- Textos de interfaz y errores en es/en (`messages*.properties`, `messages/es.json`, `messages/en.json`); `MessageBundlesTest` y `messages.test.ts` exigen las mismas claves en ambos idiomas.
- Frontend: componentes de `@/components/ui`, formularios con `useApiForm` + `zod/mini`; los formularios pesados van en `next/dynamic` (patrón `lazy-*.tsx`); presupuesto 300 KB gzip por ruta (`pnpm build` ejecuta `scripts/check-bundle.mjs`).
- Frontend: las URLs del navegador de la consola son `/console/**` y `/login` (el proxy las reescribe a `/platform/console/**` y `/platform/login`).
- Node 24 para wrangler/OpenNext: `export PATH=~/.nvm/versions/node/v24.14.0/bin:$PATH`. Cloudflare account: `CLOUDFLARE_ACCOUNT_ID=9f2195939eccc3a8be1a44f6f3427f83`.
- Comandos backend desde `backend/` (`./mvnw`); frontend desde `frontend/` (`pnpm`). Los tests de integración necesitan Docker local.
- Commits en español con prefijo (`feat(backend):`, `test:`…) y la línea `Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>`.

## Review Focus

1. Cambio de credenciales R2 con una subida prefirmada en vuelo → el cliente anterior sigue vivo 60 s (test `S3ClientsTest`).
2. `S3_ENDPOINT` vacío (producción hoy): `GET /api/public/tenant` no debe lanzar (`URI.create("")`/`Map.of(null)`) → test `AssetEndpointsTest`.
3. Una subida sin almacenamiento configurado responde `503 STORAGE_NOT_CONFIGURED`, no un 500 con la cadena de credenciales de AWS → test `AssetUploadNotConfiguredTest`.
4. Un secreto cifrado para la clave A no debe poder descifrarse bajo la clave B (AAD) → `SettingsCipherTest`.
5. Con `admin-api-enabled=false` el login de plataforma y los tokens `kind=platform` son rechazados en `app` → `PlatformAdminApiDisabledTest`.

---

## Mapa de archivos

**Backend (`backend/src/main/...`)**
- Crear `java/.../settings/PlatformSettings.java`, `SettingKeys.java`, `SettingView.java`, `AuditEntry.java` (API pública del módulo).
- Crear `java/.../settings/internal/{SettingsCipher,SettingsProperties,SettingsConfig,SettingRegistry,PlatformSettingService}.java`, `internal/web/PlatformAuditController.java`.
- Crear `java/.../storage/internal/{StorageConfigProvider,S3Clients,StorageConnectionTester,BucketCorsPreparer}.java`, `internal/web/{PlatformStorageController,StorageSettingsDtos}.java`.
- Modificar `storage/internal/{StorageProperties,S3ObjectStorage,AssetService,BucketInitializer}.java`, borrar `storage/internal/S3Config.java`.
- Modificar `tenancy/internal/web/PlatformTenantController.java`, `theming/internal/web/PlatformThemeController.java`, `platform/internal/PlatformBootstrap.java`, `auth/internal/SecurityConfig.java`, `auth/internal/web/AuthController.java`, `auth/internal/security/{PrincipalJwtConverter,RateLimitFilter}.java`, `shared/error/ErrorCode.java`.
- Crear `resources/db/migration/V8__platform_settings.sql`, `resources/application-platform.yml`; modificar `application.yml`, `messages.properties`, `messages_en.properties`.

**Frontend (`frontend/`)**
- Modificar `src/lib/env.ts`, `src/proxy.ts`, `src/lib/bff/upstream.ts`, `src/lib/tenant/server.ts`, `src/app/bff/[...path]/route.ts`, `src/app/bff/auth/_shared.ts`, `src/components/app/platform-shell.tsx`, `messages/{es,en}.json`, `wrangler.jsonc`, `package.json`.
- Crear `src/lib/bff/access.ts`, `src/app/platform/console/settings/storage/{page,storage-form,lazy-storage-form}.tsx`, `src/app/platform/console/audit/{page,audit-table}.tsx`, `wrangler.admin.jsonc`, `e2e/platform-storage.spec.ts`.

**Infra/docs**
- Modificar `infra/docker-compose.api.yml`, `infra/caddy/Caddyfile.api`, `infra/.env.example`, `infra/smoke.sh`, `docs/deploy.md`.

---

## Fase A — Backend

### Task 1: Interruptor `admin-api-enabled`

**Files:**
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/platform/internal/PlatformBootstrap.java`
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/tenancy/internal/web/PlatformTenantController.java`
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/theming/internal/web/PlatformThemeController.java`
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/auth/internal/SecurityConfig.java`
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/auth/internal/web/AuthController.java`
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/auth/internal/security/PrincipalJwtConverter.java`
- Modify: `backend/src/main/resources/application.yml`
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/auth/internal/PlatformAdminApiDisabledTest.java`

**Interfaces:**
- Produces: propiedad `app.platform.admin-api-enabled` (boolean, defecto `true`, env `PLATFORM_ADMIN_API_ENABLED`). Las tareas 6 y 7 usan la misma anotación `@ConditionalOnProperty`.

- [ ] **Step 1: Escribir el test que falla**

```java
package cloud.aulasvirtuales.lms.auth.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

@TestPropertySource(properties = "app.platform.admin-api-enabled=false")
class PlatformAdminApiDisabledTest extends AbstractIntegrationTest {

    @Autowired MockMvcTester mvc;
    @Autowired TokenService tokens;
    @Autowired TestFixtures fixtures;

    @Test
    void platformLoginIsNotFound() {
        assertThat(mvc.post().uri("/api/auth/login").header("Host", "aulasvirtuales.cloud").contentType(MediaType.APPLICATION_JSON)
                .content("{\"login\":\"root@aulasvirtuales.cloud\",\"password\":\"RootPassw0rd!\"}")).hasStatus(404);
    }

    @Test
    void platformApiIsDeniedWithoutToken() {
        assertThat(mvc.get().uri("/api/platform/tenants").header("Host", "aulasvirtuales.cloud")).hasStatus(401);
    }

    @Test
    void platformTokensAreRejected() {
        String token = tokens.issuePlatformToken(UUID.randomUUID());
        assertThat(mvc.get().uri("/api/auth/me").header("Host", "aulasvirtuales.cloud").header("Authorization", "Bearer " + token)).hasStatus(401);
        assertThat(mvc.get().uri("/api/platform/tenants").header("Host", "aulasvirtuales.cloud").header("Authorization", "Bearer " + token)).hasStatus(401);
    }

    @Test
    void tenantFlowsKeepWorking() {
        TestFixtures.ProvisionedTenant t = fixtures.provision("flag");
        assertThat(mvc.get().uri("/api/public/tenant").header("Host", t.host())).hasStatusOk();
    }
}
```

- [ ] **Step 2: Ejecutar y comprobar que falla**

Run: `cd backend && ./mvnw -q test -Dtest=PlatformAdminApiDisabledTest`
Expected: FAIL (`platformLoginIsNotFound` devuelve 200; `platformTokensAreRejected` falla).

- [ ] **Step 3: Implementar**

En `application.yml`, dentro de `app.platform` (hoy solo tiene `bootstrap-admin-*`), añadir la propiedad:

```yaml
  platform:
    # false en la app pública: /api/platform/**, el login de plataforma y los tokens kind=platform quedan desactivados (los sirve platform-app).
    admin-api-enabled: ${PLATFORM_ADMIN_API_ENABLED:true}
    bootstrap-admin-email: ${PLATFORM_ADMIN_EMAIL:}
    bootstrap-admin-password: ${PLATFORM_ADMIN_PASSWORD:}
```

`PlatformBootstrap`, `PlatformTenantController` y `PlatformThemeController`: añadir sobre la clase (con su import `org.springframework.boot.autoconfigure.condition.ConditionalOnProperty`):

```java
@ConditionalOnProperty(name = "app.platform.admin-api-enabled", havingValue = "true", matchIfMissing = true)
```

`SecurityConfig.api(...)`: añadir el parámetro `@Value("${app.platform.admin-api-enabled:true}") boolean adminApi` (import `org.springframework.beans.factory.annotation.Value`) y reemplazar el bloque `.authorizeHttpRequests(...)` por:

```java
.authorizeHttpRequests(a -> {
    a.requestMatchers("/api/public/**", "/.well-known/**", "/internal/**",
            "/actuator/health/**", "/actuator/info", "/v3/api-docs/**", "/swagger-ui/**", "/swagger-ui.html").permitAll();
    a.requestMatchers(HttpMethod.POST, "/api/auth/login", "/api/auth/refresh",
            "/api/auth/password-reset/request", "/api/auth/password-reset/confirm").permitAll();
    if (adminApi) a.requestMatchers("/api/platform/**").hasAuthority("PLATFORM_ADMIN");
    else a.requestMatchers("/api/platform/**").denyAll();
    a.anyRequest().authenticated();
})
```

`AuthController`: añadir el campo `private final boolean adminApiEnabled;` y el parámetro de constructor `@Value("${app.platform.admin-api-enabled:true}") boolean adminApiEnabled`, y en `login`:

```java
if (TenantContext.isPlatform()) {
    if (!adminApiEnabled) throw new DomainException(ErrorCode.NOT_FOUND);
    PlatformAccount p = platformAccounts.authenticate(body.login(), body.password())
            .orElseThrow(() -> new DomainException(ErrorCode.INVALID_CREDENTIALS));
    return new AuthDtos.TokenResponse(tokens.issuePlatformToken(p.id()), null, "Bearer", props.platformTokenTtl().toSeconds());
}
```

`PrincipalJwtConverter`: añadir constructor y comprobación:

```java
private final boolean adminApiEnabled;

public PrincipalJwtConverter(@Value("${app.platform.admin-api-enabled:true}") boolean adminApiEnabled) {
    this.adminApiEnabled = adminApiEnabled;
}
// …tras calcular `boolean platform = …;`
if (platform && !adminApiEnabled) throw new InvalidBearerTokenException("platform tokens are not accepted by this instance");
```

- [ ] **Step 4: Buscar usos de `new PrincipalJwtConverter()` y adaptarlos**

Run: `cd backend && grep -rn "new PrincipalJwtConverter" src`
Expected: sin coincidencias (si las hay, pasar `true`).

- [ ] **Step 5: Ejecutar el test nuevo y la suite existente de plataforma**

Run: `cd backend && ./mvnw -q test -Dtest='PlatformAdminApiDisabledTest,PlatformTenantAdminTest,AuthFlowTest,ThemeFlowTest'`
Expected: PASS

- [ ] **Step 6: Commit**

```bash
git add backend/src
git commit -m "feat(backend): interruptor app.platform.admin-api-enabled para la app pública

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 2: Migración V8 y `SettingsCipher`

**Files:**
- Create: `backend/src/main/resources/db/migration/V8__platform_settings.sql`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/settings/internal/SettingsCipher.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/settings/internal/SettingsProperties.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/settings/internal/SettingsConfig.java`
- Modify: `backend/src/test/resources/application-test.yml`
- Modify: `backend/src/main/resources/application.yml`
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/settings/internal/SettingsCipherTest.java`

**Interfaces:**
- Produces: `SettingsCipher.of(byte[])`, `SettingsCipher.fromBase64(String)`, `SettingsCipher.unconfigured()`, `boolean configured()`, `byte[] encrypt(String aad, String plaintext)`, `String decrypt(String aad, byte[] blob)`. Beans `SettingsCipher` y `SettingsProperties(String masterKey, Duration cacheTtl)` (los consume la Task 3).

- [ ] **Step 1: Escribir el test que falla**

```java
package cloud.aulasvirtuales.lms.settings.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import org.junit.jupiter.api.Test;

class SettingsCipherTest {

    private static byte[] key(char c) {
        byte[] k = new byte[32];
        Arrays.fill(k, (byte) c);
        return k;
    }

    @Test
    void roundTripReturnsThePlaintext() {
        SettingsCipher c = SettingsCipher.of(key('a'));
        byte[] blob = c.encrypt("storage.r2.secret_key", "s3cr3t-value");
        assertThat(new String(blob, StandardCharsets.UTF_8)).doesNotContain("s3cr3t-value");
        assertThat(c.decrypt("storage.r2.secret_key", blob)).isEqualTo("s3cr3t-value");
    }

    @Test
    void sameInputProducesDifferentCiphertexts() {
        SettingsCipher c = SettingsCipher.of(key('a'));
        assertThat(c.encrypt("k", "v")).isNotEqualTo(c.encrypt("k", "v"));
    }

    @Test
    void aadMismatchFails() {
        SettingsCipher c = SettingsCipher.of(key('a'));
        byte[] blob = c.encrypt("storage.r2.secret_key", "v");
        assertThatThrownBy(() -> c.decrypt("storage.r2.access_key", blob)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void wrongKeyFails() {
        byte[] blob = SettingsCipher.of(key('a')).encrypt("k", "v");
        assertThatThrownBy(() -> SettingsCipher.of(key('b')).decrypt("k", blob)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void truncatedBlobFails() {
        SettingsCipher c = SettingsCipher.of(key('a'));
        assertThatThrownBy(() -> c.decrypt("k", new byte[5])).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void keyMustBe32Bytes() {
        assertThatThrownBy(() -> SettingsCipher.of(new byte[16])).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> SettingsCipher.fromBase64("dGVzdA==")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void unconfiguredCipherRefusesToWork() {
        SettingsCipher c = SettingsCipher.unconfigured();
        assertThat(c.configured()).isFalse();
        assertThatThrownBy(() -> c.encrypt("k", "v")).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> c.decrypt("k", new byte[40])).isInstanceOf(IllegalStateException.class);
    }
}
```

- [ ] **Step 2: Ejecutar y comprobar que falla**

Run: `cd backend && ./mvnw -q test -Dtest=SettingsCipherTest`
Expected: FAIL (no compila: `SettingsCipher` no existe).

- [ ] **Step 3: Implementar el cifrado**

`SettingsCipher.java`:

```java
package cloud.aulasvirtuales.lms.settings.internal;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * AES-256-GCM para los secretos de {@code platform_setting}. Formato: nonce(12 B) || ciphertext+tag. El AAD (la clave del ajuste)
 * impide mover un secreto cifrado de una clave a otra.
 */
public final class SettingsCipher {
    private static final int NONCE_BYTES = 12;
    private static final int TAG_BITS = 128;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final SecretKeySpec key;

    private SettingsCipher(SecretKeySpec key) {
        this.key = key;
    }

    public static SettingsCipher of(byte[] key32) {
        if (key32 == null || key32.length != 32) throw new IllegalArgumentException("app.settings.master-key must decode to 32 bytes");
        return new SettingsCipher(new SecretKeySpec(key32, "AES"));
    }

    public static SettingsCipher fromBase64(String base64) {
        try {
            return of(Base64.getDecoder().decode(base64.trim()));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("app.settings.master-key must be 32 bytes in base64", e);
        }
    }

    public static SettingsCipher unconfigured() {
        return new SettingsCipher(null);
    }

    public boolean configured() { return key != null; }

    public byte[] encrypt(String aad, String plaintext) {
        requireKey();
        try {
            byte[] nonce = new byte[NONCE_BYTES];
            RANDOM.nextBytes(nonce);
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, nonce));
            c.updateAAD(aad.getBytes(StandardCharsets.UTF_8));
            byte[] ct = c.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
            return ByteBuffer.allocate(nonce.length + ct.length).put(nonce).put(ct).array();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("could not encrypt the setting", e);
        }
    }

    public String decrypt(String aad, byte[] blob) {
        requireKey();
        if (blob == null || blob.length < NONCE_BYTES + TAG_BITS / 8) throw new IllegalStateException("encrypted setting is truncated");
        try {
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, blob, 0, NONCE_BYTES));
            c.updateAAD(aad.getBytes(StandardCharsets.UTF_8));
            return new String(c.doFinal(blob, NONCE_BYTES, blob.length - NONCE_BYTES), StandardCharsets.UTF_8);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("could not decrypt the setting (wrong master key or tampered value)", e);
        }
    }

    private void requireKey() {
        if (key == null) throw new IllegalStateException("SETTINGS_MASTER_KEY is not configured");
    }
}
```

`SettingsProperties.java`:

```java
package cloud.aulasvirtuales.lms.settings.internal;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** {@code masterKey}: 32 bytes en base64 (vacío = sin clave: solo valen los ajustes no secretos y el entorno). {@code cacheTtl}: vigencia de la caché. */
@ConfigurationProperties("app.settings")
public record SettingsProperties(String masterKey, Duration cacheTtl) {
    public SettingsProperties {
        if (cacheTtl == null) cacheTtl = Duration.ofSeconds(30);
    }
}
```

`SettingsConfig.java`:

```java
package cloud.aulasvirtuales.lms.settings.internal;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
class SettingsConfig {
    @Bean
    SettingsCipher settingsCipher(SettingsProperties props) {
        String k = props.masterKey();
        return k == null || k.isBlank() ? SettingsCipher.unconfigured() : SettingsCipher.fromBase64(k);
    }
}
```

`application.yml`: en el bloque `app:` añadir

```yaml
  settings:
    master-key: ${SETTINGS_MASTER_KEY:}
    cache-ttl: 30s
```

`application-test.yml` (bajo `app:`; la clave es la base64 de `test-master-key-0123456789abcdef`, 32 bytes):

```yaml
  settings:
    master-key: dGVzdC1tYXN0ZXIta2V5LTAxMjM0NTY3ODlhYmNkZWY=
    cache-ttl: PT0S
```

- [ ] **Step 4: Migración**

`V8__platform_settings.sql`:

```sql
-- Ajustes de plataforma editables en caliente (tablas globales, sin RLS). Los secretos se guardan cifrados (AES-GCM) en value_cipher.
CREATE TABLE platform_setting (
  key          text PRIMARY KEY,
  value_plain  text,
  value_cipher bytea,
  version      bigint NOT NULL DEFAULT 1,
  updated_by   uuid REFERENCES platform_user(id),
  updated_at   timestamptz NOT NULL DEFAULT now(),
  CHECK (value_plain IS NULL OR value_cipher IS NULL)
);

-- Contador global: la app pública consulta solo esta fila para saber si debe recargar.
CREATE TABLE platform_setting_version (
  id      smallint PRIMARY KEY CHECK (id = 1),
  version bigint NOT NULL
);
INSERT INTO platform_setting_version (id, version) VALUES (1, 0);

-- Auditoría de operaciones de plataforma: quién y qué; nunca valores.
CREATE TABLE platform_audit (
  id     uuid PRIMARY KEY,
  at     timestamptz NOT NULL DEFAULT now(),
  actor  uuid NOT NULL REFERENCES platform_user(id),
  action text NOT NULL,
  key    text,
  detail text
);
CREATE INDEX platform_audit_at_idx ON platform_audit(at DESC);
```

- [ ] **Step 5: Ejecutar tests (cifrado + que Flyway y el contexto siguen cargando)**

Run: `cd backend && ./mvnw -q test -Dtest='SettingsCipherTest,ContextLoadsTest,RlsInvariantTest,ModularityTest'`
Expected: PASS (las tablas nuevas no tienen `tenant_id`, así que `RlsInvariantTest` no cambia).

- [ ] **Step 6: Commit**

```bash
git add backend/src
git commit -m "feat(backend): migración V8 de ajustes de plataforma y cifrado AES-GCM

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 3: `PlatformSettings` (registro, servicio, caché, auditoría)

**Files:**
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/settings/PlatformSettings.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/settings/SettingKeys.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/settings/SettingView.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/settings/AuditEntry.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/settings/internal/SettingRegistry.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/settings/internal/PlatformSettingService.java`
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/settings/internal/SettingRegistryTest.java`
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/settings/internal/PlatformSettingServiceTest.java`

**Interfaces:**
- Consumes (Task 2): `SettingsCipher`, `SettingsProperties`.
- Produces (usado por las Tasks 4, 5 y 6):

```java
public interface PlatformSettings {
    record Snapshot(long version, Map<String, String> values) { }
    Snapshot snapshot();                                    // caché con TTL (app.settings.cache-ttl)
    Snapshot fresh();                                       // fuerza lectura
    List<SettingView> view(Collection<String> keys);        // lectura fresca; secretos enmascarados
    void update(UUID actor, Map<String, String> values);    // parcial; null o secreto en blanco = sin cambio; no secreto en blanco = borrar
    void clear(UUID actor, String key);
    void recordAudit(UUID actor, String action, String key, String detail);
    List<AuditEntry> recentAudit(int limit);                // 1..200
}
public record SettingView(String key, boolean secret, boolean set, String value, String last4) { }
public record AuditEntry(UUID id, Instant at, UUID actor, String actorEmail, String action, String key, String detail) { }
// SettingKeys: STORAGE_ENDPOINT "storage.r2.endpoint", STORAGE_REGION "storage.r2.region", STORAGE_BUCKET "storage.r2.bucket",
//   STORAGE_ACCESS_KEY "storage.r2.access_key", STORAGE_SECRET_KEY "storage.r2.secret_key", STORAGE_PUBLIC_BASE_URL "storage.r2.public_base_url",
//   List<String> STORAGE (los 6 en ese orden)
```

- [ ] **Step 1: API pública**

`PlatformSettings.java`:

```java
package cloud.aulasvirtuales.lms.settings;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Ajustes de plataforma editables en caliente (API del módulo `settings`). */
public interface PlatformSettings {

    /** Valores descifrados vigentes en BD (solo claves con valor) y la versión global con la que se leyeron. */
    record Snapshot(long version, Map<String, String> values) { }

    Snapshot snapshot();

    Snapshot fresh();

    List<SettingView> view(Collection<String> keys);

    void update(UUID actor, Map<String, String> values);

    void clear(UUID actor, String key);

    void recordAudit(UUID actor, String action, String key, String detail);

    List<AuditEntry> recentAudit(int limit);
}
```

`SettingView.java`:

```java
package cloud.aulasvirtuales.lms.settings;

/** Vista de un ajuste para la API: los secretos nunca llevan valor, solo si existen y sus 4 últimos caracteres. */
public record SettingView(String key, boolean secret, boolean set, String value, String last4) { }
```

`AuditEntry.java`:

```java
package cloud.aulasvirtuales.lms.settings;

import java.time.Instant;
import java.util.UUID;

public record AuditEntry(UUID id, Instant at, UUID actor, String actorEmail, String action, String key, String detail) { }
```

`SettingKeys.java`:

```java
package cloud.aulasvirtuales.lms.settings;

import java.util.List;

public final class SettingKeys {
    public static final String STORAGE_ENDPOINT = "storage.r2.endpoint";
    public static final String STORAGE_REGION = "storage.r2.region";
    public static final String STORAGE_BUCKET = "storage.r2.bucket";
    public static final String STORAGE_ACCESS_KEY = "storage.r2.access_key";
    public static final String STORAGE_SECRET_KEY = "storage.r2.secret_key";
    public static final String STORAGE_PUBLIC_BASE_URL = "storage.r2.public_base_url";

    public static final List<String> STORAGE = List.of(STORAGE_ENDPOINT, STORAGE_REGION, STORAGE_BUCKET,
            STORAGE_ACCESS_KEY, STORAGE_SECRET_KEY, STORAGE_PUBLIC_BASE_URL);

    private SettingKeys() { }
}
```

- [ ] **Step 2: Test del registro (falla)**

```java
package cloud.aulasvirtuales.lms.settings.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import org.junit.jupiter.api.Test;

class SettingRegistryTest {

    private static String err(String key, String value) {
        return SettingRegistry.require(key).validator().apply(value);
    }

    @Test
    void secretsAreMarkedAsSuch() {
        assertThat(SettingRegistry.require(SettingKeys.STORAGE_ACCESS_KEY).secret()).isTrue();
        assertThat(SettingRegistry.require(SettingKeys.STORAGE_SECRET_KEY).secret()).isTrue();
        assertThat(SettingRegistry.require(SettingKeys.STORAGE_BUCKET).secret()).isFalse();
    }

    @Test
    void endpointMustBeHttpsOrLoopbackHttp() {
        assertThat(err(SettingKeys.STORAGE_ENDPOINT, "https://abc123.r2.cloudflarestorage.com")).isNull();
        assertThat(err(SettingKeys.STORAGE_ENDPOINT, "http://localhost:9000")).isNull();
        assertThat(err(SettingKeys.STORAGE_ENDPOINT, "http://evil.example")).isNotNull();
        assertThat(err(SettingKeys.STORAGE_ENDPOINT, "https://x.example/path")).isNotNull();
        assertThat(err(SettingKeys.STORAGE_ENDPOINT, "not a url")).isNotNull();
    }

    @Test
    void bucketAndRegionFollowS3Rules() {
        assertThat(err(SettingKeys.STORAGE_BUCKET, "aulas-prod")).isNull();
        assertThat(err(SettingKeys.STORAGE_BUCKET, "Aulas_Prod")).isNotNull();
        assertThat(err(SettingKeys.STORAGE_BUCKET, "ab")).isNotNull();
        assertThat(err(SettingKeys.STORAGE_REGION, "auto")).isNull();
        assertThat(err(SettingKeys.STORAGE_REGION, "US East")).isNotNull();
    }

    @Test
    void credentialsRejectWhitespaceAndShortValues() {
        assertThat(err(SettingKeys.STORAGE_ACCESS_KEY, "AKIA1234567890")).isNull();
        assertThat(err(SettingKeys.STORAGE_ACCESS_KEY, "short")).isNotNull();
        assertThat(err(SettingKeys.STORAGE_SECRET_KEY, "has space inside value")).isNotNull();
    }

    @Test
    void publicBaseUrlMustBeHttps() {
        assertThat(err(SettingKeys.STORAGE_PUBLIC_BASE_URL, "https://s3.aulasvirtuales.cloud/aulas")).isNull();
        assertThat(err(SettingKeys.STORAGE_PUBLIC_BASE_URL, "http://s3.aulasvirtuales.cloud")).isNotNull();
    }

    @Test
    void unknownKeysAreRejected() {
        assertThatThrownBy(() -> SettingRegistry.require("nope.nothing")).isInstanceOf(DomainException.class);
    }
}
```

Run: `cd backend && ./mvnw -q test -Dtest=SettingRegistryTest` → Expected: FAIL (no compila).

- [ ] **Step 3: Implementar `SettingRegistry`**

```java
package cloud.aulasvirtuales.lms.settings.internal;

import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.net.URI;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Pattern;

/** Registro de claves conocidas: tipo (secreto o no) y validador (devuelve el motivo del rechazo, o null si es válido). */
final class SettingRegistry {

    record Definition(String key, boolean secret, Function<String, String> validator) { }

    private static final Pattern BUCKET = Pattern.compile("^[a-z0-9][a-z0-9.-]{1,61}[a-z0-9]$");
    private static final Pattern REGION = Pattern.compile("^[a-z0-9-]{1,32}$");
    private static final Pattern CREDENTIAL = Pattern.compile("^\\S{8,256}$");

    private static final Map<String, Definition> DEFINITIONS = Map.of(
            SettingKeys.STORAGE_ENDPOINT, new Definition(SettingKeys.STORAGE_ENDPOINT, false, SettingRegistry::endpoint),
            SettingKeys.STORAGE_REGION, new Definition(SettingKeys.STORAGE_REGION, false, v -> REGION.matcher(v).matches() ? null : "región no válida"),
            SettingKeys.STORAGE_BUCKET, new Definition(SettingKeys.STORAGE_BUCKET, false, v -> BUCKET.matcher(v).matches() ? null : "nombre de bucket no válido"),
            SettingKeys.STORAGE_ACCESS_KEY, new Definition(SettingKeys.STORAGE_ACCESS_KEY, true, v -> CREDENTIAL.matcher(v).matches() ? null : "access key no válida"),
            SettingKeys.STORAGE_SECRET_KEY, new Definition(SettingKeys.STORAGE_SECRET_KEY, true, v -> CREDENTIAL.matcher(v).matches() ? null : "secret key no válida"),
            SettingKeys.STORAGE_PUBLIC_BASE_URL, new Definition(SettingKeys.STORAGE_PUBLIC_BASE_URL, false, SettingRegistry::publicBaseUrl));

    private SettingRegistry() { }

    static Definition require(String key) {
        Definition d = DEFINITIONS.get(key);
        if (d == null) throw new DomainException(ErrorCode.VALIDATION, "unknown setting: " + key);
        return d;
    }

    private static String endpoint(String v) {
        URI u = parse(v);
        if (u == null || u.getHost() == null) return "URL no válida";
        boolean loopback = "localhost".equals(u.getHost()) || "127.0.0.1".equals(u.getHost());
        boolean ok = "https".equals(u.getScheme()) || ("http".equals(u.getScheme()) && loopback);
        if (!ok) return "debe ser https (http solo para localhost)";
        if (u.getRawPath() != null && !u.getRawPath().isEmpty() && !"/".equals(u.getRawPath())) return "no debe incluir ruta";
        if (u.getRawQuery() != null) return "no debe incluir parámetros";
        return null;
    }

    private static String publicBaseUrl(String v) {
        URI u = parse(v);
        if (u == null || u.getHost() == null || !"https".equals(u.getScheme().toLowerCase(Locale.ROOT))) return "debe ser una URL https";
        return null;
    }

    private static URI parse(String v) {
        try {
            URI u = URI.create(v);
            return u.getScheme() == null ? null : u;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
```

Run: `cd backend && ./mvnw -q test -Dtest=SettingRegistryTest` → Expected: PASS.

- [ ] **Step 4: Test del servicio (falla)**

```java
package cloud.aulasvirtuales.lms.settings.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.settings.AuditEntry;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.settings.SettingView;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

class PlatformSettingServiceTest extends AbstractIntegrationTest {

    @Autowired PlatformSettings settings;
    @Autowired DataSource dataSource;
    @Autowired SettingsCipher cipher;

    JdbcClient jdbc;
    UUID actor;

    @BeforeEach
    void setUp() {
        jdbc = JdbcClient.create(dataSource);
        actor = UUID.randomUUID();
        jdbc.sql("insert into platform_user(id, email, password_hash) values (:id, :e, 'x')")
                .param("id", actor).param("e", "settings-" + actor + "@test").update();
    }

    @AfterEach
    void cleanUp() {
        jdbc.sql("delete from platform_setting").update();
        jdbc.sql("delete from platform_audit where actor = :a").param("a", actor).update();
        jdbc.sql("delete from platform_user where id = :a").param("a", actor).update();
        jdbc.sql("update platform_setting_version set version = version + 1 where id = 1").update();
    }

    @Test
    void storesPlainValuesAndEncryptsSecrets() {
        settings.update(actor, Map.of(SettingKeys.STORAGE_BUCKET, "aulas-prod", SettingKeys.STORAGE_SECRET_KEY, "super-secret-value"));

        assertThat(settings.fresh().values()).containsEntry(SettingKeys.STORAGE_BUCKET, "aulas-prod")
                .containsEntry(SettingKeys.STORAGE_SECRET_KEY, "super-secret-value");
        byte[] stored = jdbc.sql("select value_cipher from platform_setting where key = :k").param("k", SettingKeys.STORAGE_SECRET_KEY)
                .query(byte[].class).single();
        assertThat(new String(stored)).doesNotContain("super-secret-value");
        assertThat(jdbc.sql("select value_plain from platform_setting where key = :k").param("k", SettingKeys.STORAGE_SECRET_KEY)
                .query(String.class).optional()).isEmpty();
    }

    @Test
    void viewMasksSecrets() {
        settings.update(actor, Map.of(SettingKeys.STORAGE_ACCESS_KEY, "AKIA1234567890", SettingKeys.STORAGE_REGION, "auto"));

        List<SettingView> v = settings.view(SettingKeys.STORAGE);
        SettingView access = v.stream().filter(s -> s.key().equals(SettingKeys.STORAGE_ACCESS_KEY)).findFirst().orElseThrow();
        assertThat(access.secret()).isTrue();
        assertThat(access.set()).isTrue();
        assertThat(access.value()).isNull();
        assertThat(access.last4()).isEqualTo("7890");
        SettingView region = v.stream().filter(s -> s.key().equals(SettingKeys.STORAGE_REGION)).findFirst().orElseThrow();
        assertThat(region.value()).isEqualTo("auto");
        SettingView bucket = v.stream().filter(s -> s.key().equals(SettingKeys.STORAGE_BUCKET)).findFirst().orElseThrow();
        assertThat(bucket.set()).isFalse();
    }

    @Test
    void blankSecretKeepsTheStoredValueAndBlankPlainClearsIt() {
        settings.update(actor, Map.of(SettingKeys.STORAGE_SECRET_KEY, "super-secret-value", SettingKeys.STORAGE_REGION, "auto"));

        settings.update(actor, Map.of(SettingKeys.STORAGE_SECRET_KEY, "  ", SettingKeys.STORAGE_REGION, ""));

        assertThat(settings.fresh().values()).containsEntry(SettingKeys.STORAGE_SECRET_KEY, "super-secret-value")
                .doesNotContainKey(SettingKeys.STORAGE_REGION);
    }

    @Test
    void invalidValueRollsBackTheWholeUpdate() {
        assertThatThrownBy(() -> settings.update(actor, Map.of(SettingKeys.STORAGE_BUCKET, "good-bucket", SettingKeys.STORAGE_ENDPOINT, "ftp://nope")))
                .isInstanceOf(DomainException.class);
        assertThat(settings.fresh().values()).isEmpty();
    }

    @Test
    void versionAdvancesAndAuditNeverContainsValues() {
        long before = settings.fresh().version();
        settings.update(actor, Map.of(SettingKeys.STORAGE_SECRET_KEY, "super-secret-value"));

        assertThat(settings.fresh().version()).isGreaterThan(before);
        List<AuditEntry> audit = settings.recentAudit(10);
        assertThat(audit).anySatisfy(a -> {
            assertThat(a.actor()).isEqualTo(actor);
            assertThat(a.action()).isEqualTo("setting.update");
            assertThat(a.detail()).contains(SettingKeys.STORAGE_SECRET_KEY).doesNotContain("super-secret-value");
        });
    }

    @Test
    void clearRemovesAKeyAndIsAudited() {
        settings.update(actor, Map.of(SettingKeys.STORAGE_REGION, "auto"));
        settings.clear(actor, SettingKeys.STORAGE_REGION);

        assertThat(settings.fresh().values()).doesNotContainKey(SettingKeys.STORAGE_REGION);
        assertThat(settings.recentAudit(10)).anySatisfy(a -> assertThat(a.action()).isEqualTo("setting.clear"));
    }

    @Test
    void snapshotIsCachedUntilTheTtlExpires() {
        MutableClock clock = new MutableClock();
        PlatformSettingService svc = new PlatformSettingService(dataSource, cipher, new SettingsProperties("", Duration.ofSeconds(30)), clock);
        assertThat(svc.snapshot().values()).isEmpty();

        // cambio externo (otro proceso): la versión global sube y hay un valor nuevo
        jdbc.sql("insert into platform_setting(key, value_plain) values (:k, 'auto')").param("k", SettingKeys.STORAGE_REGION).update();
        jdbc.sql("update platform_setting_version set version = version + 1 where id = 1").update();

        assertThat(svc.snapshot().values()).isEmpty();                       // dentro del TTL: caché
        clock.advance(Duration.ofSeconds(31));
        assertThat(svc.snapshot().values()).containsEntry(SettingKeys.STORAGE_REGION, "auto");   // vencido: recarga
    }

    @Test
    void recentAuditClampsTheLimit() {
        assertThat(settings.recentAudit(0)).hasSizeLessThanOrEqualTo(1);
        assertThat(settings.recentAudit(10_000)).hasSizeLessThanOrEqualTo(200);
    }

    static final class MutableClock extends Clock {
        private Instant now = Instant.parse("2026-10-07T12:00:00Z");
        void advance(Duration d) { now = now.plus(d); }
        @Override public java.time.ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(java.time.ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
    }
}
```

Run: `cd backend && ./mvnw -q test -Dtest=PlatformSettingServiceTest` → Expected: FAIL (no compila).

- [ ] **Step 5: Implementar `PlatformSettingService`**

```java
package cloud.aulasvirtuales.lms.settings.internal;

import cloud.aulasvirtuales.lms.settings.AuditEntry;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.settings.SettingView;
import cloud.aulasvirtuales.lms.settings.internal.SettingRegistry.Definition;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Usa JDBC directo sobre el DataSource (las tablas son globales y sin RLS): no depende del contexto de tenant ni de Hibernate.
 */
@Service
public class PlatformSettingService implements PlatformSettings {

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final SettingsCipher cipher;
    private final SettingsProperties props;
    private final Clock clock;

    private volatile Snapshot cached;
    private volatile Instant loadedAt = Instant.MIN;

    @Autowired
    public PlatformSettingService(DataSource dataSource, SettingsCipher cipher, SettingsProperties props) {
        this(dataSource, cipher, props, Clock.systemUTC());
    }

    PlatformSettingService(DataSource dataSource, SettingsCipher cipher, SettingsProperties props, Clock clock) {
        this.jdbc = JdbcClient.create(dataSource);
        this.tx = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        this.cipher = cipher;
        this.props = props;
        this.clock = clock;
    }

    @Override
    public Snapshot snapshot() {
        Snapshot c = cached;
        if (c != null && Duration.between(loadedAt, clock.instant()).compareTo(props.cacheTtl()) < 0) return c;
        return refresh(c);
    }

    @Override
    public Snapshot fresh() {
        return refresh(null);
    }

    private synchronized Snapshot refresh(Snapshot known) {
        long version = jdbc.sql("select version from platform_setting_version where id = 1").query(Long.class).single();
        if (known != null && known.version() == version) {
            loadedAt = clock.instant();
            return known;
        }
        Map<String, String> values = new HashMap<>();
        for (Row r : jdbc.sql("select key, value_plain, value_cipher from platform_setting")
                .query((rs, i) -> new Row(rs.getString(1), rs.getString(2), rs.getBytes(3))).list()) {
            if (r.cipher() != null) values.put(r.key(), cipher.decrypt(r.key(), r.cipher()));
            else if (r.plain() != null) values.put(r.key(), r.plain());
        }
        Snapshot s = new Snapshot(version, Map.copyOf(values));
        cached = s;
        loadedAt = clock.instant();
        return s;
    }

    private record Row(String key, String plain, byte[] cipher) { }

    @Override
    public List<SettingView> view(Collection<String> keys) {
        Snapshot s = fresh();
        List<SettingView> out = new ArrayList<>();
        for (String k : keys) {
            Definition d = SettingRegistry.require(k);
            String v = s.values().get(k);
            boolean set = v != null;
            out.add(d.secret() ? new SettingView(k, true, set, null, set ? last4(v) : null) : new SettingView(k, false, set, v, null));
        }
        return out;
    }

    private static String last4(String v) {
        return v.length() <= 4 ? v : v.substring(v.length() - 4);
    }

    @Override
    public void update(UUID actor, Map<String, String> values) {
        List<String> changed = new ArrayList<>();
        tx.executeWithoutResult(status -> {
            for (Map.Entry<String, String> e : new TreeMap<>(values).entrySet()) {
                Definition d = SettingRegistry.require(e.getKey());
                if (e.getValue() == null) continue;
                String v = e.getValue().trim();
                if (v.isEmpty()) {
                    if (d.secret()) continue;
                    jdbc.sql("delete from platform_setting where key = :k").param("k", e.getKey()).update();
                    changed.add(e.getKey());
                    continue;
                }
                String error = d.validator().apply(v);
                if (error != null) throw new DomainException(ErrorCode.VALIDATION, e.getKey() + ": " + error);
                upsert(actor, d, v);
                changed.add(e.getKey());
            }
            if (changed.isEmpty()) return;
            bumpVersion();
            insertAudit(actor, "setting.update", null, "keys=" + String.join(",", changed));
        });
        if (!changed.isEmpty()) invalidate();
    }

    @Override
    public void clear(UUID actor, String key) {
        SettingRegistry.require(key);
        tx.executeWithoutResult(status -> {
            jdbc.sql("delete from platform_setting where key = :k").param("k", key).update();
            bumpVersion();
            insertAudit(actor, "setting.clear", key, null);
        });
        invalidate();
    }

    @Override
    public void recordAudit(UUID actor, String action, String key, String detail) {
        insertAudit(actor, action, key, detail);
    }

    @Override
    public List<AuditEntry> recentAudit(int limit) {
        int n = Math.max(1, Math.min(limit, 200));
        return jdbc.sql("""
                select a.id, a.at, a.actor, u.email, a.action, a.key, a.detail
                from platform_audit a left join platform_user u on u.id = a.actor
                order by a.at desc limit :n""").param("n", n)
                .query((rs, i) -> new AuditEntry(rs.getObject(1, UUID.class), rs.getTimestamp(2).toInstant(), rs.getObject(3, UUID.class),
                        rs.getString(4), rs.getString(5), rs.getString(6), rs.getString(7))).list();
    }

    private void upsert(UUID actor, Definition d, String value) {
        String plain = d.secret() ? null : value;
        byte[] blob = d.secret() ? cipher.encrypt(d.key(), value) : null;
        jdbc.sql("""
                insert into platform_setting(key, value_plain, value_cipher, version, updated_by, updated_at)
                values (:k, :p, :c, 1, :u, now())
                on conflict (key) do update set value_plain = excluded.value_plain, value_cipher = excluded.value_cipher,
                  version = platform_setting.version + 1, updated_by = excluded.updated_by, updated_at = now()""")
                .param("k", d.key()).param("p", plain).param("c", blob).param("u", actor).update();
    }

    private void bumpVersion() {
        jdbc.sql("update platform_setting_version set version = version + 1 where id = 1").update();
    }

    private void insertAudit(UUID actor, String action, String key, String detail) {
        jdbc.sql("insert into platform_audit(id, actor, action, key, detail) values (:id, :a, :ac, :k, :d)")
                .param("id", UUID.randomUUID()).param("a", actor).param("ac", action).param("k", key).param("d", detail).update();
    }

    private void invalidate() {
        cached = null;
        loadedAt = Instant.MIN;
    }
}
```

- [ ] **Step 6: Ejecutar tests del módulo y de modularidad**

Run: `cd backend && ./mvnw -q test -Dtest='SettingRegistryTest,PlatformSettingServiceTest,ModularityTest,ContextLoadsTest'`
Expected: PASS. Si `JdbcClient.param(String, null)` falla con tipo desconocido para `bytea`/`text` nulos, usar `.param("c", blob, java.sql.Types.BINARY)` y `.param("p", plain, java.sql.Types.VARCHAR)` en `upsert`, y `.param("k", key, Types.VARCHAR)` / `.param("d", detail, Types.VARCHAR)` en `insertAudit`.

- [ ] **Step 7: Commit**

```bash
git add backend/src
git commit -m "feat(backend): módulo settings con ajustes cifrados, versión global, caché y auditoría

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 4: Almacenamiento dinámico (`StorageConfigProvider`, `S3Clients`)

**Files:**
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/storage/internal/StorageProperties.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/storage/internal/StorageConfigProvider.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/storage/internal/S3Clients.java`
- Delete: `backend/src/main/java/cloud/aulasvirtuales/lms/storage/internal/S3Config.java`
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/storage/internal/S3ObjectStorage.java`
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/storage/internal/AssetService.java`
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/storage/internal/BucketInitializer.java`
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/shared/error/ErrorCode.java`, `backend/src/main/resources/messages.properties`, `backend/src/main/resources/messages_en.properties`
- Modify: `backend/src/test/java/cloud/aulasvirtuales/lms/storage/internal/BucketInitializerTest.java`
- Test: `StorageConfigProviderTest`, `S3ClientsTest`, `AssetEndpointsTest`, `AssetUploadNotConfiguredTest` (en `backend/src/test/java/cloud/aulasvirtuales/lms/storage/internal/`)

**Interfaces:**
- Consumes (Task 3): `PlatformSettings.snapshot()`, `SettingKeys.*`.
- Produces:

```java
// StorageProperties (record existente, 9 componentes en el mismo orden) añade:
public boolean isConfigured();   // endpoint o accessKey no vacíos
public String toString();        // enmascara accessKey y secretKey
// StorageConfigProvider (@Component)
public StorageProperties current();
static StorageProperties merge(StorageProperties env, Map<String, String> db);
// S3Clients (@Component)
public record Holder(StorageProperties props, S3Client s3, S3Presigner presigner) implements AutoCloseable { public void close(); }
public Holder holder();             // construye/reutiliza según la config actual; no exige configuración
public Holder requireConfigured();  // DomainException(STORAGE_NOT_CONFIGURED) si !props.isConfigured()
public static Holder build(StorageProperties p);
// ErrorCode.STORAGE_NOT_CONFIGURED(HttpStatus.SERVICE_UNAVAILABLE, "error.storage.not-configured")
```

- [ ] **Step 1: Tests que fallan**

`StorageConfigProviderTest`:

```java
package cloud.aulasvirtuales.lms.storage.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.settings.SettingKeys;
import java.util.Map;
import org.junit.jupiter.api.Test;

class StorageConfigProviderTest {

    static final StorageProperties ENV = new StorageProperties("", "us-east-1", "aulas", "", "", true, "", 10_485_760L, true);

    @Test
    void databaseValuesOverrideEnvironmentKeyByKey() {
        StorageProperties p = StorageConfigProvider.merge(ENV, Map.of(
                SettingKeys.STORAGE_ENDPOINT, "https://acct.r2.cloudflarestorage.com", SettingKeys.STORAGE_REGION, "auto",
                SettingKeys.STORAGE_ACCESS_KEY, "AKIA1234567890", SettingKeys.STORAGE_SECRET_KEY, "secret-value-123"));
        assertThat(p.endpoint()).isEqualTo("https://acct.r2.cloudflarestorage.com");
        assertThat(p.region()).isEqualTo("auto");
        assertThat(p.bucket()).isEqualTo("aulas");               // sin valor en BD: el del entorno
        assertThat(p.pathStyle()).isTrue();
        assertThat(p.maxUploadBytes()).isEqualTo(10_485_760L);
        assertThat(p.isConfigured()).isTrue();
    }

    @Test
    void nothingConfiguredMeansNotConfigured() {
        StorageProperties p = StorageConfigProvider.merge(ENV, Map.of());
        assertThat(p.isConfigured()).isFalse();
        assertThat(p.publicBaseUrl()).isEmpty();               // nunca null
    }

    @Test
    void toStringMasksCredentials() {
        StorageProperties p = new StorageProperties("https://e", "auto", "b", "AKIA1234567890", "secret-value-123", true, "", 1L, true);
        assertThat(p.toString()).doesNotContain("AKIA1234567890").doesNotContain("secret-value-123");
    }
}
```

`S3ClientsTest`:

```java
package cloud.aulasvirtuales.lms.storage.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import java.time.Duration;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class S3ClientsTest {

    static StorageProperties props(String bucket) {
        return new StorageProperties("http://localhost:9000", "us-east-1", bucket, "minio", "minio12345", true, "", 1L, true);
    }

    @Test
    void sameConfigReusesTheHolderAndAChangeBuildsANewOneWithDeferredClose() {
        StorageConfigProvider config = mock(StorageConfigProvider.class);
        ScheduledExecutorService closer = mock(ScheduledExecutorService.class);
        when(config.current()).thenReturn(props("a"));
        S3Clients clients = new S3Clients(config, closer, Duration.ofSeconds(60));

        S3Clients.Holder first = clients.holder();
        assertThat(clients.holder()).isSameAs(first);

        when(config.current()).thenReturn(props("b"));
        S3Clients.Holder second = clients.holder();
        assertThat(second).isNotSameAs(first);
        assertThat(second.props().bucket()).isEqualTo("b");
        verify(closer).schedule(any(Runnable.class), eq(60_000L), eq(TimeUnit.MILLISECONDS));
    }

    @Test
    void requireConfiguredFailsWhenNothingIsConfigured() {
        StorageConfigProvider config = mock(StorageConfigProvider.class);
        when(config.current()).thenReturn(new StorageProperties("", "us-east-1", "aulas", "", "", true, "", 1L, true));
        S3Clients clients = new S3Clients(config, mock(ScheduledExecutorService.class), Duration.ofSeconds(60));

        assertThatThrownBy(clients::requireConfigured).isInstanceOf(DomainException.class)
                .extracting(e -> ((DomainException) e).code().name()).isEqualTo("STORAGE_NOT_CONFIGURED");
    }
}
```

`AssetEndpointsTest` (integración; el contexto arranca con el almacenamiento sin configurar y `GET /api/public/tenant` no debe fallar):

```java
package cloud.aulasvirtuales.lms.storage.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

class AssetEndpointsTest extends AbstractIntegrationTest {

    /** @TestPropertySource no sirve aquí: el @DynamicPropertySource de AbstractIntegrationTest tiene prioridad. Se sustituye el proveedor por uno «sin configurar». */
    @TestConfiguration
    static class Unconfigured {
        @Bean
        @Primary
        StorageConfigProvider unconfiguredStorage(StorageProperties env, PlatformSettings settings) {
            return new StorageConfigProvider(env, settings) {
                @Override
                public StorageProperties current() {
                    return new StorageProperties("", "us-east-1", "aulas", "", "", true, "", 10_485_760L, true);
                }
            };
        }
    }

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;

    @Test
    void publicTenantDoesNotFailWhenStorageIsNotConfigured() {
        TestFixtures.ProvisionedTenant t = fixtures.provision("noS3");
        assertThat(mvc.get().uri("/api/public/tenant").header("Host", t.host())).hasStatusOk()
                .bodyJson().extractingPath("$.storage.uploadOrigin").isEqualTo("");
    }
}
```

`AssetUploadNotConfiguredTest` (sin almacenamiento configurado la subida responde 503 con el código `STORAGE_NOT_CONFIGURED`, no un 500):

```java
package cloud.aulasvirtuales.lms.storage.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

class AssetUploadNotConfiguredTest extends AbstractIntegrationTest {

    /** @TestPropertySource no sirve aquí: el @DynamicPropertySource de AbstractIntegrationTest tiene prioridad. Se sustituye el proveedor por uno «sin configurar». */
    @TestConfiguration
    static class Unconfigured {
        @Bean
        @Primary
        StorageConfigProvider unconfiguredStorage(StorageProperties env, PlatformSettings settings) {
            return new StorageConfigProvider(env, settings) {
                @Override
                public StorageProperties current() {
                    return new StorageProperties("", "us-east-1", "aulas", "", "", true, "", 10_485_760L, true);
                }
            };
        }
    }

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;

    @Test
    void uploadRequestReturns503WithAClearCodeWhenStorageIsNotConfigured() throws Exception {
        TestFixtures.ProvisionedTenant t = fixtures.provision("nos3");
        String admin = JsonPath.read(mvc.post().uri("/api/auth/login").header("Host", t.host()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"login\":\"%s\",\"password\":\"%s\"}".formatted(t.adminEmail(), t.adminPassword())).exchange()
                .getResponse().getContentAsString(), "$.accessToken");

        assertThat(mvc.post().uri("/api/tenant/assets/uploads").header("Host", t.host()).header("Authorization", "Bearer " + admin)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"filename\":\"a.png\",\"contentType\":\"image/png\",\"sizeBytes\":10,\"visibility\":\"PUBLIC\"}"))
                .hasStatus(503).bodyJson().extractingPath("$.code").isEqualTo("STORAGE_NOT_CONFIGURED");
    }
}
```

Run: `cd backend && ./mvnw -q test -Dtest='StorageConfigProviderTest,S3ClientsTest'` → Expected: FAIL (no compila).

- [ ] **Step 2: `ErrorCode` y mensajes**

En `ErrorCode.java`, antes de `INTERNAL_ERROR`:

```java
    STORAGE_NOT_CONFIGURED(HttpStatus.SERVICE_UNAVAILABLE, "error.storage.not-configured"),
```

`messages.properties` (junto a `error.asset.invalid`): `error.storage.not-configured=El almacenamiento de archivos aún no está configurado.`
`messages_en.properties`: `error.storage.not-configured=File storage is not configured yet.`

- [ ] **Step 3: `StorageProperties` con `isConfigured` y `toString` seguro**

Conservar los Javadoc existentes del record y añadir dentro del cuerpo:

```java
@ConfigurationProperties("app.storage")
public record StorageProperties(String endpoint, String region, String bucket, String accessKey, String secretKey,
                                boolean pathStyle, String publicBaseUrl, long maxUploadBytes, boolean conditionalPut) {

    /** Hay algún origen de credenciales/endpoint: sin ello las operaciones S3 no tienen a dónde ir. */
    public boolean isConfigured() {
        return !blank(endpoint) || !blank(accessKey);
    }

    private static boolean blank(String s) { return s == null || s.isBlank(); }

    @Override
    public String toString() {
        return "StorageProperties[endpoint=" + endpoint + ", region=" + region + ", bucket=" + bucket
                + ", accessKey=" + (blank(accessKey) ? "" : "****") + ", secretKey=" + (blank(secretKey) ? "" : "****")
                + ", pathStyle=" + pathStyle + ", publicBaseUrl=" + publicBaseUrl + "]";
    }
}
```

- [ ] **Step 4: `StorageConfigProvider`**

```java
package cloud.aulasvirtuales.lms.storage.internal;

import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import java.util.Map;
import org.springframework.stereotype.Component;

/** Configuración efectiva de almacenamiento: lo guardado en el portal (BD) gana, clave a clave, sobre el entorno. */
@Component
public class StorageConfigProvider {

    private final StorageProperties env;
    private final PlatformSettings settings;

    public StorageConfigProvider(StorageProperties env, PlatformSettings settings) {
        this.env = env;
        this.settings = settings;
    }

    public StorageProperties current() {
        return merge(env, settings.snapshot().values());
    }

    static StorageProperties merge(StorageProperties env, Map<String, String> db) {
        return new StorageProperties(
                pick(db, SettingKeys.STORAGE_ENDPOINT, env.endpoint()),
                pick(db, SettingKeys.STORAGE_REGION, env.region()),
                pick(db, SettingKeys.STORAGE_BUCKET, env.bucket()),
                pick(db, SettingKeys.STORAGE_ACCESS_KEY, env.accessKey()),
                pick(db, SettingKeys.STORAGE_SECRET_KEY, env.secretKey()),
                env.pathStyle(),
                pick(db, SettingKeys.STORAGE_PUBLIC_BASE_URL, env.publicBaseUrl()),
                env.maxUploadBytes(),
                env.conditionalPut());
    }

    private static String pick(Map<String, String> db, String key, String fallback) {
        String v = db.get(key);
        if (v != null && !v.isBlank()) return v;
        return fallback == null ? "" : fallback;
    }
}
```

- [ ] **Step 5: `S3Clients` (sustituye a `S3Config`; borrar `S3Config.java`)**

```java
package cloud.aulasvirtuales.lms.storage.internal;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.net.URI;
import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.checksums.RequestChecksumCalculation;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3Configuration;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

/**
 * Clientes S3 reconstruibles: se recrean cuando la configuración efectiva (BD sobre entorno) cambia. El cliente anterior se
 * cierra tras un periodo de gracia para no cortar operaciones en vuelo.
 */
@Component
public class S3Clients implements DisposableBean {

    public record Holder(StorageProperties props, S3Client s3, S3Presigner presigner) implements AutoCloseable {
        @Override
        public void close() {
            s3.close();
            presigner.close();
        }
    }

    private final StorageConfigProvider config;
    private final ScheduledExecutorService closer;
    private final Duration grace;
    private final AtomicReference<Holder> current = new AtomicReference<>();

    @Autowired
    public S3Clients(StorageConfigProvider config) {
        this(config, Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "s3-clients-closer");
            t.setDaemon(true);
            return t;
        }), Duration.ofSeconds(60));
    }

    S3Clients(StorageConfigProvider config, ScheduledExecutorService closer, Duration grace) {
        this.config = config;
        this.closer = closer;
        this.grace = grace;
    }

    public Holder holder() {
        StorageProperties now = config.current();
        Holder h = current.get();
        if (h != null && h.props().equals(now)) return h;
        synchronized (this) {
            h = current.get();
            if (h != null && h.props().equals(now)) return h;
            Holder fresh = build(now);
            current.set(fresh);
            if (h != null) {
                Holder old = h;
                closer.schedule(old::close, grace.toMillis(), TimeUnit.MILLISECONDS);
            }
            return fresh;
        }
    }

    public Holder requireConfigured() {
        Holder h = holder();
        if (!h.props().isConfigured()) throw new DomainException(ErrorCode.STORAGE_NOT_CONFIGURED);
        return h;
    }

    public static Holder build(StorageProperties p) {
        S3Configuration cfg = S3Configuration.builder().pathStyleAccessEnabled(p.pathStyle()).build();
        AwsCredentialsProvider creds = p.accessKey() == null || p.accessKey().isBlank()
                ? DefaultCredentialsProvider.create()
                : StaticCredentialsProvider.create(AwsBasicCredentials.create(p.accessKey(), p.secretKey()));
        Region region = Region.of(p.region() == null || p.region().isBlank() ? "us-east-1" : p.region());
        URI endpoint = p.endpoint() == null || p.endpoint().isBlank() ? null : URI.create(p.endpoint());
        var s3 = S3Client.builder().region(region).credentialsProvider(creds).serviceConfiguration(cfg)
                .requestChecksumCalculation(RequestChecksumCalculation.WHEN_REQUIRED);   // interoperabilidad MinIO/R2/GCS
        var presigner = S3Presigner.builder().region(region).credentialsProvider(creds).serviceConfiguration(cfg);
        if (endpoint != null) {
            s3.endpointOverride(endpoint);
            presigner.endpointOverride(endpoint);
        }
        return new Holder(p, s3.build(), presigner.build());
    }

    @Override
    public void destroy() {
        Holder h = current.getAndSet(null);
        if (h != null) h.close();
        closer.shutdownNow();
    }
}
```

- [ ] **Step 6: Refactorizar `S3ObjectStorage`**

```java
@Component
public class S3ObjectStorage implements ObjectStorage {

    private final S3Clients clients;

    public S3ObjectStorage(S3Clients clients) {
        this.clients = clients;
    }

    @Override
    public String presignPut(String key, String contentType, long sizeBytes, Duration ttl) {
        S3Clients.Holder h = clients.requireConfigured();
        var put = PutObjectRequest.builder().bucket(h.props().bucket()).key(key).contentType(contentType).contentLength(sizeBytes);
        if (h.props().conditionalPut()) put.ifNoneMatch("*");
        return h.presigner().presignPutObject(PutObjectPresignRequest.builder().signatureDuration(ttl).putObjectRequest(put.build()).build())
                .url().toString();
    }

    @Override
    public String presignGet(String key, Duration ttl) {
        S3Clients.Holder h = clients.requireConfigured();
        GetObjectRequest get = GetObjectRequest.builder().bucket(h.props().bucket()).key(key).build();
        return h.presigner().presignGetObject(GetObjectPresignRequest.builder().signatureDuration(ttl).getObjectRequest(get).build())
                .url().toString();
    }

    @Override
    public Optional<ObjectMeta> head(String key) {
        S3Clients.Holder h = clients.requireConfigured();
        try {
            HeadObjectResponse r = h.s3().headObject(HeadObjectRequest.builder().bucket(h.props().bucket()).key(key).build());
            return Optional.of(new ObjectMeta(r.contentLength(), r.contentType(), r.eTag()));
        } catch (S3Exception e) {
            if (e.statusCode() == 404 || e.statusCode() == 403) return Optional.empty();
            throw e;
        }
    }

    @Override
    public void delete(String key) {
        S3Clients.Holder h = clients.requireConfigured();
        h.s3().deleteObject(DeleteObjectRequest.builder().bucket(h.props().bucket()).key(key).build());
    }

    @Override
    public String publicUrl(String key) {
        StorageProperties props = clients.holder().props();
        String base = props.publicBaseUrl();
        if (base == null || base.isBlank()) {
            base = props.endpoint() == null || props.endpoint().isBlank()
                    ? "https://" + props.bucket() + ".s3." + props.region() + ".amazonaws.com"
                    : props.endpoint() + "/" + props.bucket();
        }
        return base.endsWith("/") ? base + key : base + "/" + key;
    }
}
```

(mantener los imports AWS usados; quitar los de `S3Client`/`S3Presigner` si quedan sin usar).

- [ ] **Step 7: `AssetService`**

Sustituir el campo `StorageProperties props` por `StorageConfigProvider config` (constructor `(AssetRepository assets, ObjectStorage storage, StorageConfigProvider config, PlatformTransactionManager txManager)`). En `requestUpload` y `complete` empezar con `StorageProperties props = config.current();`; `uploadHeaders` recibe el booleano (`private static Map<String, String> uploadHeaders(String contentType, boolean conditionalPut)`) y su llamada en `requestUpload` pasa a ser `uploadHeaders(r.contentType(), props.conditionalPut())`. Reemplazar `endpoints()` por:

```java
@Override
public StorageEndpoints endpoints() {
    StorageProperties props = config.current();
    String origin = "";
    if (props.endpoint() != null && !props.endpoint().isBlank()) {
        java.net.URI u = java.net.URI.create(props.endpoint());
        origin = u.getScheme() + "://" + u.getHost() + (u.getPort() == -1 ? "" : ":" + u.getPort());
    }
    return new StorageEndpoints(props.publicBaseUrl() == null ? "" : props.publicBaseUrl(), origin);
}
```

`PublicTenantController` no cambia: `Map.of("publicBaseUrl", …, "uploadOrigin", …)` recibe ahora siempre cadenas no nulas.

- [ ] **Step 8: `BucketInitializer`**

Constructores: público `@Autowired` `(S3Clients clients, StorageConfigProvider config)` (crea el executor como hoy) y package-private `(S3Clients clients, StorageConfigProvider config, ScheduledExecutorService retries)`. Sustituir `s3` por `clients.holder().s3()` y `props` por `config.current()` (por ejemplo `config.current().bucket()` en `ensureBucket`, `ensurePublicReadPolicy` y los mensajes). Reemplazar `attempt()` y `scheduleRetry(int)` por:

```java
/** @return true cuando el bucket existe y el paso de política terminó (no hay nada más que reintentar). */
private boolean attempt() {
    if (!config.current().isConfigured()) {
        log.info("Almacenamiento sin configurar: se reintentará cuando el portal lo configure");
        return false;
    }
    try {
        boolean ok = ensureBucket() && ensurePublicReadPolicy();
        if (ok) done.set(true);
        return ok;
    } catch (Exception e) {
        log.error("No se pudo preparar el bucket {}: {}", config.current().bucket(), e.toString());
        return false;
    }
}

private void scheduleRetry(int retry) {
    boolean waitingForConfig = !config.current().isConfigured();
    if (!waitingForConfig && retry > MAX_RETRIES) {
        log.error("Bucket {}: se agotaron los {} reintentos; configura el bucket y su política a mano (docs/deploy.md)",
                config.current().bucket(), MAX_RETRIES);
        return;
    }
    long delay = waitingForConfig ? 60 : delaySeconds(retry);
    try {
        retries.schedule(() -> {
            if (done.get()) return;
            if (attempt()) {
                log.info("Bucket {} preparado tras {} reintento(s)", config.current().bucket(), retry);
            } else {
                scheduleRetry(waitingForConfig ? 1 : retry + 1);
            }
        }, delay, TimeUnit.SECONDS);
    } catch (RuntimeException e) {
        log.warn("No se pudo programar el reintento del bucket {}: {}", config.current().bucket(), e.toString());
    }
}
```

- [ ] **Step 9: Adaptar `BucketInitializerTest`**

En `setUp` (los demás tests no cambian):

```java
s3 = mock(S3Client.class);
scheduler = mock(ScheduledExecutorService.class);
StorageProperties props = new StorageProperties("http://x", "us-east-1", "b", "k", "s", true, "", 1L, true);
StorageConfigProvider config = mock(StorageConfigProvider.class);
when(config.current()).thenReturn(props);
S3Clients clients = mock(S3Clients.class);
when(clients.holder()).thenReturn(new S3Clients.Holder(props, s3, mock(software.amazon.awssdk.services.s3.presigner.S3Presigner.class)));
init = new BucketInitializer(clients, config, scheduler);
```

Añadir el test:

```java
@Test
void unconfiguredStorageSchedulesAWaitWithoutTouchingS3() {
    StorageConfigProvider none = mock(StorageConfigProvider.class);
    when(none.current()).thenReturn(new StorageProperties("", "us-east-1", "b", "", "", true, "", 1L, true));
    BucketInitializer waiting = new BucketInitializer(mock(S3Clients.class), none, scheduler);

    waiting.run(null);

    verify(scheduler).schedule(any(Runnable.class), org.mockito.ArgumentMatchers.eq(60L), org.mockito.ArgumentMatchers.eq(java.util.concurrent.TimeUnit.SECONDS));
    verify(s3, never()).headBucket(any(HeadBucketRequest.class));
}
```

- [ ] **Step 10: Ejecutar tests**

Run: `cd backend && grep -rn "S3Client\|S3Presigner\|StorageProperties" src/test | grep -v "BucketInitializerTest\|StorageConfigProviderTest\|S3ClientsTest"`
Expected: sin coincidencias que rompan la compilación (adaptar cualquier otro uso al nuevo `S3Clients`/`StorageConfigProvider`).

Run: `cd backend && ./mvnw -q test -Dtest='StorageConfigProviderTest,S3ClientsTest,BucketInitializerTest,AssetEndpointsTest,AssetUploadNotConfiguredTest,AssetUploadFlowTest,MessageBundlesTest,ModularityTest'`
Expected: PASS

- [ ] **Step 11: Commit**

```bash
git add backend/src
git commit -m "feat(backend): almacenamiento reconfigurable en caliente (S3Clients, configuración BD sobre entorno)

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 5: API de administración del almacenamiento (probar, guardar, preparar bucket, orígenes)

**Files:**
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/storage/internal/StorageConnectionTester.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/storage/internal/BucketCorsPreparer.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/storage/internal/web/StorageSettingsDtos.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/storage/internal/web/PlatformStorageController.java`
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/auth/internal/security/RateLimitFilter.java`
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/storage/internal/StorageConnectionTesterTest.java`
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/storage/internal/BucketCorsPreparerTest.java`
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/storage/internal/web/PlatformStorageControllerTest.java`
- Modify test: `backend/src/test/java/cloud/aulasvirtuales/lms/auth/internal/security/RateLimitFilterTest.java`

**Interfaces:**
- Consumes (Tasks 3 y 4): `PlatformSettings` (`view`, `update`, `recordAudit`), `SettingKeys.STORAGE`, `StorageConfigProvider.current()`, `S3Clients.build/requireConfigured/Holder`, `StorageProperties`.
- Produces (la UI de la Task 10 consume estos contratos JSON):

```
GET  /api/platform/settings/storage          → {"fields":[{key,secret,set,value,last4}...], "configured":boolean}
PUT  /api/platform/settings/storage          body {endpoint?,region?,bucket?,accessKey?,secretKey?,publicBaseUrl?} → mismo JSON que GET
POST /api/platform/settings/storage/test     body opcional igual que PUT → {"ok":boolean,"step":"connect|put|get|delete|done","message":string,"elapsedMs":number}
POST /api/platform/settings/storage/prepare  → {"cors":"specific|wildcard"}
GET  /api/platform/settings/storage/origins  → {"storageOrigins":"https://a https://b"}
```

- [ ] **Step 1: Tests del probador y del preparador de CORS (fallan)**

`StorageConnectionTesterTest` (integración; el entorno de tests apunta a MinIO y al bucket `aulas-test`):

```java
package cloud.aulasvirtuales.lms.storage.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class StorageConnectionTesterTest extends AbstractIntegrationTest {

    @Autowired StorageConnectionTester tester;
    @Autowired StorageConfigProvider config;

    private StorageProperties withSecret(String secret) {
        StorageProperties p = config.current();
        return new StorageProperties(p.endpoint(), p.region(), p.bucket(), p.accessKey(), secret, p.pathStyle(), p.publicBaseUrl(), p.maxUploadBytes(), p.conditionalPut());
    }

    @Test
    void roundTripSucceedsAgainstTheConfiguredStore() {
        StorageConnectionTester.TestResult r = tester.test(config.current());
        assertThat(r.ok()).as(r.message()).isTrue();
        assertThat(r.step()).isEqualTo("done");
    }

    @Test
    void wrongSecretFailsAtPutWithoutLeakingIt() {
        StorageConnectionTester.TestResult r = tester.test(withSecret("wrong-secret-value"));
        assertThat(r.ok()).isFalse();
        assertThat(r.step()).isEqualTo("put");
        assertThat(r.message()).doesNotContain("wrong-secret-value").doesNotContain(config.current().secretKey());
    }

    @Test
    void unreachableEndpointFailsCleanly() {
        StorageProperties p = config.current();
        StorageProperties dead = new StorageProperties("http://localhost:1", p.region(), p.bucket(), p.accessKey(), p.secretKey(), true, "", 1L, true);
        StorageConnectionTester.TestResult r = tester.test(dead);
        assertThat(r.ok()).isFalse();
        assertThat(r.message()).doesNotContain(p.secretKey());
    }

    @Test
    void notConfiguredStoreIsReportedWithoutTryingToConnect() {
        StorageProperties none = new StorageProperties("", "auto", "b", "", "", true, "", 1L, true);
        StorageConnectionTester.TestResult r = tester.test(none);
        assertThat(r.ok()).isFalse();
        assertThat(r.step()).isEqualTo("connect");
    }
}
```

`BucketCorsPreparerTest`:

```java
package cloud.aulasvirtuales.lms.storage.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.PutBucketCorsRequest;
import software.amazon.awssdk.services.s3.model.PutBucketCorsResponse;
import software.amazon.awssdk.services.s3.model.S3Exception;

class BucketCorsPreparerTest {

    final BucketCorsPreparer preparer = new BucketCorsPreparer();
    final S3Client s3 = mock(S3Client.class);

    @Test
    void appliesThePlatformOriginsFirst() {
        assertThat(preparer.prepare(s3, "b", "aulasvirtuales.cloud")).isEqualTo("specific");

        ArgumentCaptor<PutBucketCorsRequest> c = ArgumentCaptor.forClass(PutBucketCorsRequest.class);
        verify(s3).putBucketCors(c.capture());
        assertThat(c.getValue().bucket()).isEqualTo("b");
        var rule = c.getValue().corsConfiguration().corsRules().get(0);
        assertThat(rule.allowedOrigins()).containsExactly("https://aulasvirtuales.cloud", "https://*.aulasvirtuales.cloud");
        assertThat(rule.allowedMethods()).containsExactlyInAnyOrder("PUT", "GET", "HEAD");
    }

    @Test
    void fallsBackToWildcardWhenTheProviderRejectsThePatterns() {
        when(s3.putBucketCors(any(PutBucketCorsRequest.class)))
                .thenThrow(S3Exception.builder().statusCode(400).build())
                .thenReturn(PutBucketCorsResponse.builder().build());

        assertThat(preparer.prepare(s3, "b", "x.cloud")).isEqualTo("wildcard");

        ArgumentCaptor<PutBucketCorsRequest> c = ArgumentCaptor.forClass(PutBucketCorsRequest.class);
        verify(s3, times(2)).putBucketCors(c.capture());
        List<String> last = c.getAllValues().get(1).corsConfiguration().corsRules().get(0).allowedOrigins();
        assertThat(last).containsExactly("*");
    }

    @Test
    void otherProviderErrorsPropagate() {
        when(s3.putBucketCors(any(PutBucketCorsRequest.class))).thenThrow(S3Exception.builder().statusCode(501).build());
        assertThatThrownBy(() -> preparer.prepare(s3, "b", "x.cloud")).isInstanceOf(S3Exception.class);
    }
}
```

Run: `cd backend && ./mvnw -q test -Dtest='StorageConnectionTesterTest,BucketCorsPreparerTest'` → Expected: FAIL (no compila).

- [ ] **Step 2: Implementar `StorageConnectionTester` y `BucketCorsPreparer`**

```java
package cloud.aulasvirtuales.lms.storage.internal;

import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;

/** Round trip PUT/GET/DELETE contra una configuración dada (sin guardarla). Los mensajes nunca incluyen las credenciales. */
@Component
public class StorageConnectionTester {

    public record TestResult(boolean ok, String step, String message, long elapsedMs) { }

    public TestResult test(StorageProperties p) {
        long t0 = System.nanoTime();
        if (!p.isConfigured()) return new TestResult(false, "connect", "Falta el endpoint o las credenciales", 0);
        String step = "put";
        String key = "_platform_healthcheck/" + UUID.randomUUID();
        try (S3Clients.Holder h = S3Clients.build(p)) {
            h.s3().putObject(PutObjectRequest.builder().bucket(p.bucket()).key(key).contentType("text/plain").build(), RequestBody.fromString("ok"));
            step = "get";
            String body = h.s3().getObjectAsBytes(GetObjectRequest.builder().bucket(p.bucket()).key(key).build()).asUtf8String();
            if (!"ok".equals(body)) return new TestResult(false, step, "El objeto leído no coincide con el escrito", ms(t0));
            step = "delete";
            h.s3().deleteObject(DeleteObjectRequest.builder().bucket(p.bucket()).key(key).build());
            return new TestResult(true, "done", "Conexión correcta", ms(t0));
        } catch (Exception e) {
            return new TestResult(false, step, describe(e, p), ms(t0));
        }
    }

    private static long ms(long t0) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0);
    }

    private static String describe(Exception e, StorageProperties p) {
        String text;
        if (e instanceof S3Exception s3) {
            String code = s3.awsErrorDetails() == null ? "" : " " + s3.awsErrorDetails().errorCode();
            text = "HTTP " + s3.statusCode() + code;
        } else {
            String m = e.getMessage() == null ? "" : e.getMessage();
            text = e.getClass().getSimpleName() + (m.isEmpty() ? "" : ": " + (m.length() > 200 ? m.substring(0, 200) : m));
        }
        return redact(redact(text, p.secretKey()), p.accessKey());
    }

    private static String redact(String text, String secret) {
        return secret == null || secret.isBlank() ? text : text.replace(secret, "****");
    }
}
```

```java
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
```

Run: `cd backend && ./mvnw -q test -Dtest='StorageConnectionTesterTest,BucketCorsPreparerTest'` → Expected: PASS.

- [ ] **Step 3: Test del controlador (falla)**

```java
package cloud.aulasvirtuales.lms.storage.internal.web;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.storage.internal.StorageConfigProvider;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import com.jayway.jsonpath.JsonPath;
import java.net.URI;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

class PlatformStorageControllerTest extends AbstractIntegrationTest {

    static final String BASE = "/api/platform/settings/storage";
    static final String HOST = "aulasvirtuales.cloud";

    @Autowired MockMvcTester mvc;
    @Autowired PlatformSettings settings;
    @Autowired StorageConfigProvider config;
    @Autowired DataSource dataSource;
    @Autowired TestFixtures fixtures;

    String root;
    UUID rootId;

    @BeforeEach
    void login() throws Exception {
        root = token(HOST, "root@aulasvirtuales.cloud", "RootPassw0rd!");
        rootId = JdbcClient.create(dataSource).sql("select id from platform_user where lower(email) = 'root@aulasvirtuales.cloud'").query(UUID.class).single();
    }

    @AfterEach
    void restoreEnvironmentConfiguration() {
        for (String k : SettingKeys.STORAGE) settings.clear(rootId, k);
    }

    private String token(String host, String login, String password) throws Exception {
        return JsonPath.read(mvc.post().uri("/api/auth/login").header("Host", host).contentType(MediaType.APPLICATION_JSON)
                .content("{\"login\":\"%s\",\"password\":\"%s\"}".formatted(login, password)).exchange().getResponse().getContentAsString(), "$.accessToken");
    }

    @Test
    void rejectsAnonymousAndTenantAdmins() throws Exception {
        assertThat(mvc.get().uri(BASE).header("Host", HOST)).hasStatus(401);
        TestFixtures.ProvisionedTenant t = fixtures.provision("stor");
        String tenantAdmin = token(t.host(), t.adminEmail(), t.adminPassword());
        assertThat(mvc.get().uri(BASE).header("Host", t.host()).header("Authorization", "Bearer " + tenantAdmin)).hasStatus(403);
    }

    @Test
    void secretsNeverLeaveTheApi() {
        assertThat(mvc.put().uri(BASE).header("Host", HOST).header("Authorization", "Bearer " + root).contentType(MediaType.APPLICATION_JSON)
                .content("{\"bucket\":\"aulas-test\",\"accessKey\":\"AKIA1234567890\",\"secretKey\":\"topsecret-abc-123\"}"))
                .hasStatusOk().bodyText().doesNotContain("topsecret-abc-123").doesNotContain("AKIA1234567890");

        assertThat(mvc.get().uri(BASE).header("Host", HOST).header("Authorization", "Bearer " + root)).hasStatusOk().bodyJson()
                .extractingPath("$.fields[?(@.key=='storage.r2.secret_key')].last4").asArray().containsExactly("-123");
    }

    @Test
    void updateChangesTheEffectiveConfiguration() {
        assertThat(mvc.put().uri(BASE).header("Host", HOST).header("Authorization", "Bearer " + root).contentType(MediaType.APPLICATION_JSON)
                .content("{\"bucket\":\"other-bucket\"}")).hasStatusOk();
        assertThat(config.current().bucket()).isEqualTo("other-bucket");
    }

    @Test
    void invalidValuesAreRejected() {
        assertThat(mvc.put().uri(BASE).header("Host", HOST).header("Authorization", "Bearer " + root).contentType(MediaType.APPLICATION_JSON)
                .content("{\"endpoint\":\"ftp://nope\"}")).hasStatus(422);
    }

    @Test
    void testEndpointSucceedsAgainstTheConfiguredStore() {
        assertThat(mvc.post().uri(BASE + "/test").header("Host", HOST).header("Authorization", "Bearer " + root)).hasStatusOk()
                .bodyJson().extractingPath("$.ok").isEqualTo(true);
    }

    @Test
    void testEndpointFailsForAWrongSecretWithoutLeakingIt() {
        assertThat(mvc.post().uri(BASE + "/test").header("Host", HOST).header("Authorization", "Bearer " + root).contentType(MediaType.APPLICATION_JSON)
                .content("{\"secretKey\":\"wrong-secret-value\"}")).hasStatusOk()
                .bodyJson().extractingPath("$.ok").isEqualTo(false);
        assertThat(mvc.post().uri(BASE + "/test").header("Host", HOST).header("Authorization", "Bearer " + root).contentType(MediaType.APPLICATION_JSON)
                .content("{\"secretKey\":\"wrong-secret-value\"}")).bodyText().doesNotContain("wrong-secret-value");
    }

    @Test
    void testIsAuditedWithoutValues() {
        mvc.post().uri(BASE + "/test").header("Host", HOST).header("Authorization", "Bearer " + root).contentType(MediaType.APPLICATION_JSON)
                .content("{\"secretKey\":\"wrong-secret-value\"}").exchange();
        assertThat(settings.recentAudit(10)).anySatisfy(a -> {
            assertThat(a.action()).isEqualTo("storage.test");
            assertThat(a.detail()).contains("ok=false").doesNotContain("wrong-secret-value");
        });
    }

    @Test
    void originsListTheStorageOrigin() {
        String host = URI.create(config.current().endpoint()).getHost();
        assertThat(mvc.get().uri(BASE + "/origins").header("Host", HOST).header("Authorization", "Bearer " + root)).hasStatusOk()
                .bodyJson().extractingPath("$.storageOrigins").asString().contains(host);
    }

    @Test
    void prepareNeverFailsWithAServerError() {
        int status = mvc.post().uri(BASE + "/prepare").header("Host", HOST).header("Authorization", "Bearer " + root).exchange().getResponse().getStatus();
        assertThat(status).isIn(200, 422);   // MinIO puede no implementar PutBucketCors: debe ser un error de validación claro, no un 500
    }
}
```

Run: `cd backend && ./mvnw -q test -Dtest=PlatformStorageControllerTest` → Expected: FAIL (404: el controlador no existe).

- [ ] **Step 4: DTOs y controlador**

`StorageSettingsDtos.java`:

```java
package cloud.aulasvirtuales.lms.storage.internal.web;

import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.settings.SettingView;
import cloud.aulasvirtuales.lms.storage.internal.StorageProperties;
import jakarta.validation.constraints.Size;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class StorageSettingsDtos {

    private StorageSettingsDtos() { }

    public record StorageView(List<SettingView> fields, boolean configured) { }

    /** Todos los campos son opcionales: ausente = sin cambio; en blanco = borrar (no secretos) o sin cambio (secretos). */
    public record StorageUpdate(@Size(max = 300) String endpoint, @Size(max = 32) String region, @Size(max = 63) String bucket,
                                @Size(max = 256) String accessKey, @Size(max = 256) String secretKey, @Size(max = 300) String publicBaseUrl) {

        public Map<String, String> toValues() {
            Map<String, String> m = new LinkedHashMap<>();
            if (endpoint != null) m.put(SettingKeys.STORAGE_ENDPOINT, endpoint);
            if (region != null) m.put(SettingKeys.STORAGE_REGION, region);
            if (bucket != null) m.put(SettingKeys.STORAGE_BUCKET, bucket);
            if (accessKey != null) m.put(SettingKeys.STORAGE_ACCESS_KEY, accessKey);
            if (secretKey != null) m.put(SettingKeys.STORAGE_SECRET_KEY, secretKey);
            if (publicBaseUrl != null) m.put(SettingKeys.STORAGE_PUBLIC_BASE_URL, publicBaseUrl);
            return m;
        }

        /** Configuración propuesta para «Probar conexión»: lo enviado (no vacío) sobre la efectiva actual. */
        public StorageProperties applyTo(StorageProperties base) {
            return new StorageProperties(or(endpoint, base.endpoint()), or(region, base.region()), or(bucket, base.bucket()),
                    or(accessKey, base.accessKey()), or(secretKey, base.secretKey()), base.pathStyle(), or(publicBaseUrl, base.publicBaseUrl()),
                    base.maxUploadBytes(), base.conditionalPut());
        }

        private static String or(String proposed, String fallback) {
            return proposed == null || proposed.isBlank() ? fallback : proposed.trim();
        }
    }
}
```

`PlatformStorageController.java`:

```java
package cloud.aulasvirtuales.lms.storage.internal.web;

import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import cloud.aulasvirtuales.lms.storage.internal.BucketCorsPreparer;
import cloud.aulasvirtuales.lms.storage.internal.S3Clients;
import cloud.aulasvirtuales.lms.storage.internal.StorageConfigProvider;
import cloud.aulasvirtuales.lms.storage.internal.StorageConnectionTester;
import cloud.aulasvirtuales.lms.storage.internal.StorageProperties;
import cloud.aulasvirtuales.lms.storage.internal.web.StorageSettingsDtos.StorageUpdate;
import cloud.aulasvirtuales.lms.storage.internal.web.StorageSettingsDtos.StorageView;
import jakarta.validation.Valid;
import java.net.URI;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import software.amazon.awssdk.services.s3.model.S3Exception;

@RestController
@RequestMapping("/api/platform/settings/storage")
@PreAuthorize("hasAuthority('PLATFORM_ADMIN')")
@ConditionalOnProperty(name = "app.platform.admin-api-enabled", havingValue = "true", matchIfMissing = true)
public class PlatformStorageController {

    private final PlatformSettings settings;
    private final StorageConfigProvider config;
    private final StorageConnectionTester tester;
    private final BucketCorsPreparer cors;
    private final S3Clients clients;
    private final String baseDomain;

    public PlatformStorageController(PlatformSettings settings, StorageConfigProvider config, StorageConnectionTester tester,
                                     BucketCorsPreparer cors, S3Clients clients, @Value("${app.tenancy.base-domain}") String baseDomain) {
        this.settings = settings;
        this.config = config;
        this.tester = tester;
        this.cors = cors;
        this.clients = clients;
        this.baseDomain = baseDomain;
    }

    @GetMapping
    public StorageView get() {
        return new StorageView(settings.view(SettingKeys.STORAGE), config.current().isConfigured());
    }

    @PutMapping
    public StorageView update(@Valid @RequestBody StorageUpdate body) {
        settings.update(actor(), body.toValues());
        return get();
    }

    @PostMapping("/test")
    public StorageConnectionTester.TestResult test(@RequestBody(required = false) StorageUpdate body) {
        StorageProperties proposed = body == null ? config.current() : body.applyTo(config.current());
        StorageConnectionTester.TestResult r = tester.test(proposed);
        settings.recordAudit(actor(), "storage.test", null, "ok=" + r.ok() + " step=" + r.step() + " ms=" + r.elapsedMs());
        return r;
    }

    @PostMapping("/prepare")
    public Map<String, String> prepare() {
        S3Clients.Holder h = clients.requireConfigured();
        try {
            String mode = cors.prepare(h.s3(), h.props().bucket(), baseDomain);
            settings.recordAudit(actor(), "storage.prepare_bucket", null, "cors=" + mode);
            return Map.of("cors", mode);
        } catch (S3Exception e) {
            settings.recordAudit(actor(), "storage.prepare_bucket", null, "failed http=" + e.statusCode());
            throw new DomainException(ErrorCode.VALIDATION, "El proveedor rechazó la configuración de CORS (HTTP " + e.statusCode() + ")");
        }
    }

    /** Valor exacto de STORAGE_ORIGINS que debe llevar el Worker público (su CSP no se actualiza sola). */
    @GetMapping("/origins")
    public Map<String, String> origins() {
        StorageProperties p = config.current();
        Set<String> origins = new LinkedHashSet<>();
        addOrigin(origins, p.endpoint());
        addOrigin(origins, p.publicBaseUrl());
        return Map.of("storageOrigins", String.join(" ", origins));
    }

    private static void addOrigin(Set<String> out, String url) {
        if (url == null || url.isBlank()) return;
        URI u = URI.create(url);
        if (u.getScheme() == null || u.getHost() == null) return;
        out.add(u.getScheme() + "://" + u.getHost() + (u.getPort() == -1 ? "" : ":" + u.getPort()));
    }

    private static UUID actor() {
        return AuthenticatedPrincipal.current().userId();
    }
}
```

- [ ] **Step 5: Límite de tasa para `test` y `prepare`**

En `RateLimitFilter` sustituir el `Map.of(...)` de `limits` por:

```java
this.limits = Map.of(
        "/api/auth/login", props.loginPerMinute(),
        "/api/auth/refresh", props.refreshPerMinute(),
        "/api/public/registrations", props.registrationsPerMinute(),
        "/api/auth/password-reset/request", props.passwordResetPerMinute(),
        "/api/platform/settings/storage/test", 10,
        "/api/platform/settings/storage/prepare", 10);
```

Añadir a `RateLimitFilterTest`:

```java
@Test
void platformStorageActionsAreLimitedToTenPerMinute() throws Exception {
    String path = "/api/platform/settings/storage/test";
    for (int i = 0; i < 10; i++) assertThat(post(path, path)).isEqualTo(200);
    assertThat(post(path, path)).isEqualTo(429);
}
```

- [ ] **Step 6: Ejecutar tests**

Run: `cd backend && ./mvnw -q test -Dtest='PlatformStorageControllerTest,StorageConnectionTesterTest,BucketCorsPreparerTest,RateLimitFilterTest,ModularityTest'`
Expected: PASS

- [ ] **Step 7: Commit**

```bash
git add backend/src
git commit -m "feat(backend): API de plataforma para configurar, probar y preparar el almacenamiento R2

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 6: Auditoría de plataforma (endpoint de lectura)

**Files:**
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/settings/internal/web/PlatformAuditController.java`
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/settings/internal/web/PlatformAuditControllerTest.java`

**Interfaces:**
- Consumes (Task 3): `PlatformSettings.recentAudit(int)`, `AuditEntry`.
- Produces: `GET /api/platform/audit?limit=50` → `[{id,at,actor,actorEmail,action,key,detail}]` (más reciente primero; `limit` 1..200).

- [ ] **Step 1: Test que falla**

```java
package cloud.aulasvirtuales.lms.settings.internal.web;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import com.jayway.jsonpath.JsonPath;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

class PlatformAuditControllerTest extends AbstractIntegrationTest {

    @Autowired MockMvcTester mvc;
    @Autowired PlatformSettings settings;
    @Autowired DataSource dataSource;

    String root;
    UUID rootId;

    @BeforeEach
    void login() throws Exception {
        root = JsonPath.read(mvc.post().uri("/api/auth/login").header("Host", "aulasvirtuales.cloud").contentType(MediaType.APPLICATION_JSON)
                .content("{\"login\":\"root@aulasvirtuales.cloud\",\"password\":\"RootPassw0rd!\"}").exchange().getResponse().getContentAsString(), "$.accessToken");
        rootId = JdbcClient.create(dataSource).sql("select id from platform_user where lower(email) = 'root@aulasvirtuales.cloud'").query(UUID.class).single();
    }

    @Test
    void listsRecentEntriesNewestFirst() {
        settings.recordAudit(rootId, "storage.test", null, "ok=true step=done ms=5");

        assertThat(mvc.get().uri("/api/platform/audit?limit=5").header("Host", "aulasvirtuales.cloud").header("Authorization", "Bearer " + root))
                .hasStatusOk().bodyJson().extractingPath("$[0].action").isEqualTo("storage.test");
    }

    @Test
    void requiresAPlatformAdmin() {
        assertThat(mvc.get().uri("/api/platform/audit").header("Host", "aulasvirtuales.cloud")).hasStatus(401);
    }
}
```

Run: `cd backend && ./mvnw -q test -Dtest=PlatformAuditControllerTest` → Expected: FAIL (404).

- [ ] **Step 2: Implementar**

```java
package cloud.aulasvirtuales.lms.settings.internal.web;

import cloud.aulasvirtuales.lms.settings.AuditEntry;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import java.util.List;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/platform/audit")
@PreAuthorize("hasAuthority('PLATFORM_ADMIN')")
@ConditionalOnProperty(name = "app.platform.admin-api-enabled", havingValue = "true", matchIfMissing = true)
public class PlatformAuditController {

    private final PlatformSettings settings;

    public PlatformAuditController(PlatformSettings settings) {
        this.settings = settings;
    }

    @GetMapping
    public List<AuditEntry> list(@RequestParam(defaultValue = "50") int limit) {
        return settings.recentAudit(limit);
    }
}
```

- [ ] **Step 3: Ejecutar tests**

Run: `cd backend && ./mvnw -q test -Dtest='PlatformAuditControllerTest,ModularityTest'`
Expected: PASS

- [ ] **Step 4: Commit**

```bash
git add backend/src
git commit -m "feat(backend): endpoint de auditoría de plataforma

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 7: Perfil `platform` (segundo proceso) y suite completa del backend

**Files:**
- Create: `backend/src/main/resources/application-platform.yml`
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/platform/internal/PlatformProfileConfigTest.java`

**Interfaces:**
- Produces: perfil de Spring `platform`: `spring.flyway.enabled=false`, `app.platform.admin-api-enabled=true`, `app.tenancy.platform-hosts=${ADMIN_PLATFORM_HOSTS:admin.aulasvirtuales.cloud}`, `app.proxy.token=${ADMIN_PROXY_TOKEN:}`. Se activa con `SPRING_PROFILES_ACTIVE=prod,platform`.

- [ ] **Step 1: Test que falla**

```java
package cloud.aulasvirtuales.lms.platform.internal;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;

@SpringJUnitConfig(classes = PlatformProfileConfigTest.Empty.class, initializers = ConfigDataApplicationContextInitializer.class)
@ActiveProfiles("platform")
class PlatformProfileConfigTest {

    @Configuration
    static class Empty { }

    @Autowired Environment env;

    @Test
    void secondProcessProfileDisablesFlywayAndServesThePlatformApiOnTheAdminHost() {
        assertThat(env.getProperty("spring.flyway.enabled")).isEqualTo("false");
        assertThat(env.getProperty("app.platform.admin-api-enabled")).isEqualTo("true");
        assertThat(env.getProperty("app.tenancy.platform-hosts")).isEqualTo("admin.aulasvirtuales.cloud");
        assertThat(env.getProperty("app.proxy.token")).isEmpty();
    }
}
```

Run: `cd backend && ./mvnw -q test -Dtest=PlatformProfileConfigTest` → Expected: FAIL (`spring.flyway.enabled` es `null`).

- [ ] **Step 2: Implementar**

`application-platform.yml`:

```yaml
# Perfil del segundo proceso (portal superadmin): mismo jar, otro host. Uso: SPRING_PROFILES_ACTIVE=prod,platform
# Solo la app pública ejecuta las migraciones; esta instancia arranca después de que `app` esté sana.
spring:
  flyway:
    enabled: false
app:
  platform:
    admin-api-enabled: true
  tenancy:
    # Host por el que llega el BFF del portal (X-Forwarded-Host): contexto PLATFORM.
    platform-hosts: ${ADMIN_PLATFORM_HOSTS:admin.aulasvirtuales.cloud}
  proxy:
    # Token distinto al de la app pública: comprometer el Worker público no autoriza hosts de plataforma.
    token: ${ADMIN_PROXY_TOKEN:}
```

- [ ] **Step 3: Ejecutar el test y TODA la suite del backend**

Run: `cd backend && ./mvnw -q test -Dtest=PlatformProfileConfigTest`
Expected: PASS

Run: `cd backend && ./mvnw -q verify`
Expected: BUILD SUCCESS (la suite completa, ~262 tests previos + los nuevos).

- [ ] **Step 4: Commit**

```bash
git add backend/src
git commit -m "feat(backend): perfil platform para el segundo proceso del portal superadmin

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

## Fase B — Frontend

Todos los comandos de esta fase, desde `frontend/` con Node 24: `export PATH=~/.nvm/versions/node/v24.14.0/bin:$PATH`.

### Task 8: `APP_MODE` en `env.ts` y en `proxy.ts`

**Files:**
- Modify: `frontend/src/lib/env.ts`, `frontend/src/lib/env.test.ts`
- Modify: `frontend/src/proxy.ts`, `frontend/src/proxy.test.ts`

**Interfaces:**
- Produces: `env().APP_MODE: 'all' | 'public' | 'admin'` (defecto `all`), `env().CF_ACCESS_CLIENT_ID` y `env().CF_ACCESS_CLIENT_SECRET: string` (defecto `''`). `proxy.ts` lee `process.env.APP_MODE` (como ya hace con `STORAGE_ORIGINS`). Comportamiento:
  - `all`: igual que hoy.
  - `public`: en el host de plataforma, `/login` y `/console/**` responden 404; `/register`, el tema y los tenants siguen igual.
  - `admin`: cualquier host es de plataforma; solo `/login` y `/console/**` se sirven; `/` → `/console`; el resto → `/login`.

- [ ] **Step 1: Tests que fallan**

En `env.test.ts`: añadir `'APP_MODE', 'CF_ACCESS_CLIENT_ID', 'CF_ACCESS_CLIENT_SECRET'` al array `KEYS`; en `applies defaults when nothing is set` ampliar el objeto esperado con `APP_MODE: 'all', CF_ACCESS_CLIENT_ID: '', CF_ACCESS_CLIENT_SECRET: '',`; y añadir dentro del `describe('env', …)`:

```ts
  it('accepts the three app modes and rejects anything else', () => {
    vi.stubEnv('APP_MODE', 'admin');
    expect(env().APP_MODE).toBe('admin');
    __resetEnvForTests();
    vi.stubEnv('APP_MODE', 'weird');
    expect(() => env()).toThrow();
  });
  it('reads the Cloudflare Access service token', () => {
    vi.stubEnv('CF_ACCESS_CLIENT_ID', 'id.access');
    vi.stubEnv('CF_ACCESS_CLIENT_SECRET', 'sec');
    expect(env().CF_ACCESS_CLIENT_ID).toBe('id.access');
    expect(env().CF_ACCESS_CLIENT_SECRET).toBe('sec');
  });
```

En `proxy.test.ts`, al final del archivo:

```ts
describe('proxy app modes', () => {
  const withMode = async (mode: string | undefined, fn: () => Promise<void>) => {
    const previous = process.env.APP_MODE;
    if (mode === undefined) delete process.env.APP_MODE; else process.env.APP_MODE = mode;
    try { await fn(); } finally { if (previous === undefined) delete process.env.APP_MODE; else process.env.APP_MODE = previous; }
  };
  const adminReq = (path: string, cookie?: string) =>
    new NextRequest(`https://admin.aulasvirtuales.cloud${path}`, { headers: { host: 'admin.aulasvirtuales.cloud', ...(cookie ? { cookie } : {}) } });

  it('all (default) keeps the console and the login on the platform host', async () => {
    await withMode(undefined, async () => {
      expect(rewrittenTo(await proxy(platformReq('/login')))).toContain('/platform/login');
      expect(redirectedTo(await proxy(platformReq('/console/tenants')))).toContain('/login?next=');
    });
  });

  it('public hides the console and the platform login but keeps registration, tenants and the theme', async () => {
    await withMode('public', async () => {
      expect((await proxy(platformReq('/console/tenants'))).status).toBe(404);
      expect((await proxy(platformReq('/login'))).status).toBe(404);
      expect(rewrittenTo(await proxy(platformReq('/register')))).toContain('/platform/register');
      expect(rewrittenTo(await proxy(tenantReq('/login')))).toContain('/tenant/login');
      expect(rewrittenTo(await proxy(platformReq('/theme.css')))).toBe('');
    });
  });

  it('admin treats every host as platform and only serves the login and the console', async () => {
    await withMode('admin', async () => {
      const login = await proxy(adminReq('/login'));
      expect(rewrittenTo(login)).toContain('/platform/login');
      expect(requestHeader(login, 'x-tenant-kind')).toBe('platform');
      expect(redirectedTo(await proxy(adminReq('/')))).toContain('/console');
      expect(redirectedTo(await proxy(adminReq('/register')))).toContain('/login');
      expect(redirectedTo(await proxy(adminReq('/admin/users')))).toContain('/login');
      expect(redirectedTo(await proxy(adminReq('/console/tenants')))).toContain('/login?next=');
      const ok = await proxy(adminReq('/console/tenants', `av_at=${jwt(future())}; av_kind=PLATFORM`));
      expect(rewrittenTo(ok)).toContain('/platform/console/tenants');
    });
  });
});
```

- [ ] **Step 2: Ejecutar y comprobar que fallan**

Run: `cd frontend && pnpm vitest run src/lib/env.test.ts src/proxy.test.ts`
Expected: FAIL (los modos no existen).

- [ ] **Step 3: Implementar `env.ts`**

Añadir al objeto `shape`, tras `COOKIE_SECURE`:

```ts
  /** all: dev/Docker (todo en un host) · public: Worker público (sin consola de plataforma) · admin: portal superadmin. */
  APP_MODE: z.enum(['all', 'public', 'admin']).default('all'),
  /** Service token de Cloudflare Access para llamar a la API protegida (solo el Worker admin lo define). */
  CF_ACCESS_CLIENT_ID: z.string().default(''),
  CF_ACCESS_CLIENT_SECRET: z.string().default(''),
```

- [ ] **Step 4: Implementar `proxy.ts`**

Tras el bloque de `const PROTECTED_PLATFORM = …`:

```ts
type AppMode = 'all' | 'public' | 'admin';
/** Se lee de process.env (como STORAGE_ORIGINS): el proxy no usa env(). */
function appMode(): AppMode {
  const m = process.env.APP_MODE;
  return m === 'public' || m === 'admin' ? m : 'all';
}
/** Rutas del portal superadmin tal como las ve el navegador (el proxy las reescribe a /platform/...). */
const PLATFORM_ONLY = [/^\/login$/, /^\/console(\/|$)/];
```

Reemplazar la línea que calcula `kind`:

```ts
  const mode = appMode();
  const kind: 'platform' | 'tenant' = mode === 'admin' || isPlatformHost(host, baseDomain) ? 'platform' : 'tenant';
```

Y justo después de `const passthrough = PASSTHROUGH.some((re) => re.test(path));`, antes del `if (!passthrough) {` existente, insertar:

```ts
  if (!passthrough) {
    const platformOnly = PLATFORM_ONLY.some((re) => re.test(path));
    // Worker público: la consola y el login de plataforma no existen (los sirve el portal admin).
    if (mode === 'public' && kind === 'platform' && platformOnly) return new Response(null, { status: 404, headers: { 'cache-control': 'no-store' } });
    // Portal admin: solo login y consola; la raíz lleva a la consola y todo lo demás al login.
    if (mode === 'admin' && !platformOnly) return NextResponse.redirect(new URL(path === '/' ? '/console' : '/login', url.origin));
  }
```

- [ ] **Step 5: Ejecutar tests y comprobar tipos**

Run: `cd frontend && pnpm vitest run src/lib/env.test.ts src/proxy.test.ts && pnpm typecheck`
Expected: PASS

- [ ] **Step 6: Commit**

```bash
git add frontend/src
git commit -m "feat(frontend): APP_MODE (all/public/admin) en env y proxy

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 9: Cabeceras del service token de Cloudflare Access

**Files:**
- Create: `frontend/src/lib/bff/access.ts`
- Test: `frontend/src/lib/bff/access.test.ts`
- Modify: `frontend/src/lib/bff/upstream.ts`, `frontend/src/lib/tenant/server.ts`, `frontend/src/app/bff/[...path]/route.ts`, `frontend/src/app/bff/auth/_shared.ts`

**Interfaces:**
- Consumes (Task 8): `env().CF_ACCESS_CLIENT_ID`, `env().CF_ACCESS_CLIENT_SECRET`.
- Produces: `accessHeaders(e: { CF_ACCESS_CLIENT_ID: string; CF_ACCESS_CLIENT_SECRET: string }): Record<string, string>`; `UpstreamOpts.extraHeaders?: Record<string, string>`.

- [ ] **Step 1: Test que falla**

```ts
// @vitest-environment node
import { __resetEnvForTests } from '@/lib/env';
import { fetchBackend } from '@/lib/tenant/server';
import { accessHeaders } from './access';
import { buildUpstreamRequest } from './upstream';

vi.mock('server-only', () => ({}));

describe('accessHeaders', () => {
  it('returns the Cloudflare Access service token headers only when both parts are set', () => {
    expect(accessHeaders({ CF_ACCESS_CLIENT_ID: 'id.access', CF_ACCESS_CLIENT_SECRET: 's3cret' }))
      .toEqual({ 'CF-Access-Client-Id': 'id.access', 'CF-Access-Client-Secret': 's3cret' });
    expect(accessHeaders({ CF_ACCESS_CLIENT_ID: 'id.access', CF_ACCESS_CLIENT_SECRET: '' })).toEqual({});
    expect(accessHeaders({ CF_ACCESS_CLIENT_ID: '', CF_ACCESS_CLIENT_SECRET: '' })).toEqual({});
  });
});

describe('buildUpstreamRequest with extra headers', () => {
  it('adds the extra headers to the upstream request', () => {
    const incoming = new Request('https://admin.example/bff/platform/tenants', { method: 'GET' });
    const req = buildUpstreamRequest(incoming, 'platform/tenants', {
      apiBaseUrl: 'https://admin-api.example', host: 'admin.example', proxyToken: 't', ipHeader: 'x-forwarded-for',
      extraHeaders: { 'CF-Access-Client-Id': 'id' },
    });
    expect(req.headers.get('CF-Access-Client-Id')).toBe('id');
    expect(req.headers.get('X-Proxy-Token')).toBe('t');
    expect(req.url).toBe('https://admin-api.example/api/platform/tenants');
  });
});

describe('fetchBackend', () => {
  afterEach(() => {
    vi.restoreAllMocks();
    delete process.env.CF_ACCESS_CLIENT_ID;
    delete process.env.CF_ACCESS_CLIENT_SECRET;
    __resetEnvForTests();
  });

  it('sends the Access service token when configured', async () => {
    process.env.API_BASE_URL = 'http://api.test';
    process.env.CF_ACCESS_CLIENT_ID = 'id.access';
    process.env.CF_ACCESS_CLIENT_SECRET = 'sec';
    __resetEnvForTests();
    const spy = vi.spyOn(globalThis, 'fetch').mockResolvedValue(new Response('{}'));

    await fetchBackend('/api/auth/me', { host: 'admin.test' });

    const headers = new Headers((spy.mock.calls[0]![1] as RequestInit).headers);
    expect(headers.get('CF-Access-Client-Id')).toBe('id.access');
    expect(headers.get('CF-Access-Client-Secret')).toBe('sec');
  });

  it('sends no Access headers when the service token is not configured', async () => {
    process.env.API_BASE_URL = 'http://api.test';
    __resetEnvForTests();
    const spy = vi.spyOn(globalThis, 'fetch').mockResolvedValue(new Response('{}'));

    await fetchBackend('/api/auth/me', { host: 'inst.test' });

    expect(new Headers((spy.mock.calls[0]![1] as RequestInit).headers).has('CF-Access-Client-Id')).toBe(false);
  });
});
```

Run: `cd frontend && pnpm vitest run src/lib/bff/access.test.ts` → Expected: FAIL (no existen `access.ts` ni `extraHeaders`).

- [ ] **Step 2: Implementar**

`src/lib/bff/access.ts`:

```ts
/** Cabeceras del service token de Cloudflare Access (solo el Worker admin las define; en el público no hay token → objeto vacío). */
export function accessHeaders(e: { CF_ACCESS_CLIENT_ID: string; CF_ACCESS_CLIENT_SECRET: string }): Record<string, string> {
  if (!e.CF_ACCESS_CLIENT_ID || !e.CF_ACCESS_CLIENT_SECRET) return {};
  return { 'CF-Access-Client-Id': e.CF_ACCESS_CLIENT_ID, 'CF-Access-Client-Secret': e.CF_ACCESS_CLIENT_SECRET };
}
```

`upstream.ts`: añadir al `UpstreamOpts` `extraHeaders?: Record<string, string>;` y en `buildUpstreamRequest`, justo antes de `if (!headers.has('accept'))`:

```ts
  for (const [name, value] of Object.entries(o.extraHeaders ?? {})) headers.set(name, value);
```

`lib/tenant/server.ts`: importar `import { accessHeaders } from '@/lib/bff/access';` y en `fetchBackend`, tras la línea de `X-Proxy-Token`:

```ts
  for (const [name, value] of Object.entries(accessHeaders(env()))) h.set(name, value);
```

`app/bff/[...path]/route.ts` y `app/bff/auth/_shared.ts`: importar `accessHeaders` y añadir `extraHeaders: accessHeaders(e)` al objeto de opciones de `buildUpstreamRequest` (en `route.ts` junto a `accessToken: access`; en `_shared.ts` tras `ipHeader: e.CLIENT_IP_HEADER`).

- [ ] **Step 3: Ejecutar tests**

Run: `cd frontend && pnpm vitest run src/lib/bff src/lib/tenant src/app/bff && pnpm typecheck`
Expected: PASS

- [ ] **Step 4: Commit**

```bash
git add frontend/src
git commit -m "feat(frontend): el BFF envía el service token de Cloudflare Access a la API protegida

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 10: Páginas del portal — Ajustes → Almacenamiento y Auditoría

**Files:**
- Modify: `frontend/messages/es.json`, `frontend/messages/en.json`
- Modify: `frontend/src/lib/api/types.ts`
- Modify: `frontend/src/components/app/platform-shell.tsx`
- Create: `frontend/src/app/platform/console/settings/storage/{page.tsx,lazy-storage-form.tsx,storage-form.tsx,storage-form.test.tsx}`
- Create: `frontend/src/app/platform/console/audit/{page.tsx,audit-table.tsx,audit-table.test.tsx}`

**Interfaces:**
- Consumes (Task 5 y 6): endpoints `platform/settings/storage` (GET/PUT), `…/test`, `…/prepare`, `…/origins`, `platform/audit?limit=`.
- Produces: rutas del navegador `/console/settings/storage` y `/console/audit`; tipos `SettingView`, `StorageSettings`, `StorageTestResult`, `AuditEntry` en `@/lib/api/types`.

- [ ] **Step 1: Textos (es/en) y tipos**

En `messages/es.json`, en la línea del objeto `nav` que contiene `"platform": "Plataforma", "tenants": "Instituciones", "themes": "Temas", "language": "Idioma"`, añadir al final: `, "storage": "Almacenamiento", "audit": "Auditoría"`. En `messages/en.json` la línea equivalente (`"platform": "Platform", "tenants": "Institutions", "themes": "Themes", "language": "Language"`) recibe `, "storage": "Storage", "audit": "Audit"`.

Insertar dos espacios de nombres nuevos entre el cierre de `platform` y `admin`. En `es.json`, reemplazar con la herramienta Edit el texto

```
  },
  "admin": {
    "settings": { "title": "Ajustes"
```

por

```
  },
  "platformStorage": {
    "title": "Almacenamiento (Cloudflare R2)",
    "description": "Credenciales y bucket donde se guardan los logos y archivos de las instituciones. Los cambios se aplican en la plataforma pública en menos de un minuto, sin reiniciar.",
    "endpoint": "Endpoint de R2", "endpointHelp": "Formato https://<id-de-cuenta>.r2.cloudflarestorage.com",
    "region": "Región", "regionHelp": "Para R2 usa «auto».",
    "bucket": "Bucket", "publicBaseUrl": "URL pública del bucket", "publicBaseUrlHelp": "Dominio personalizado del bucket, por ejemplo https://s3.aulasvirtuales.cloud/aulas",
    "accessKey": "Access key", "secretKey": "Secret key",
    "secretKeep": "Guardada. Déjala en blanco para conservarla o escribe una nueva para reemplazarla.", "secretMissing": "Aún no hay un valor guardado.",
    "save": "Guardar", "saved": "Almacenamiento guardado", "test": "Probar conexión", "prepare": "Preparar bucket (CORS)",
    "prepared": "CORS aplicado al bucket", "preparedWildcard": "CORS aplicado con el origen «*» (el proveedor rechazó los patrones)",
    "testOk": "Conexión correcta ({ms} ms)", "testFailed": "Falló en el paso «{step}»: {message}",
    "originsTitle": "Configuración del Worker público",
    "originsBody": "La política de seguridad (CSP) del sitio público la fija el Worker. Asigna este valor a la variable STORAGE_ORIGINS y vuelve a desplegarlo una vez.",
    "originsEmpty": "Aún no hay orígenes: configura el endpoint y la URL pública.", "copy": "Copiar", "copied": "Copiado"
  },
  "platformAudit": {
    "title": "Auditoría", "description": "Cambios y pruebas de configuración de la plataforma. Nunca se registran valores.",
    "when": "Fecha", "who": "Quién", "action": "Acción", "key": "Clave", "detail": "Detalle", "empty": "Aún no hay actividad",
    "actions": { "settingUpdate": "Ajustes actualizados", "settingClear": "Ajuste borrado", "storageTest": "Prueba de conexión", "storagePrepareBucket": "Bucket preparado" }
  },
  "admin": {
    "settings": { "title": "Ajustes"
```

y en `en.json` el mismo bloque sustituyendo `"settings": { "title": "Settings"` como ancla, con estos textos:

```
  "platformStorage": {
    "title": "Storage (Cloudflare R2)",
    "description": "Credentials and bucket where institutions' logos and files are stored. Changes reach the public platform in under a minute, without restarting.",
    "endpoint": "R2 endpoint", "endpointHelp": "Format https://<account-id>.r2.cloudflarestorage.com",
    "region": "Region", "regionHelp": "For R2 use \"auto\".",
    "bucket": "Bucket", "publicBaseUrl": "Public bucket URL", "publicBaseUrlHelp": "Custom domain of the bucket, for example https://s3.aulasvirtuales.cloud/aulas",
    "accessKey": "Access key", "secretKey": "Secret key",
    "secretKeep": "Saved. Leave it blank to keep it or type a new one to replace it.", "secretMissing": "There is no saved value yet.",
    "save": "Save", "saved": "Storage saved", "test": "Test connection", "prepare": "Prepare bucket (CORS)",
    "prepared": "CORS applied to the bucket", "preparedWildcard": "CORS applied with the \"*\" origin (the provider rejected the patterns)",
    "testOk": "Connection OK ({ms} ms)", "testFailed": "Failed at step \"{step}\": {message}",
    "originsTitle": "Public Worker configuration",
    "originsBody": "The public site's content security policy (CSP) is set by the Worker. Assign this value to the STORAGE_ORIGINS variable and redeploy it once.",
    "originsEmpty": "There are no origins yet: set the endpoint and the public URL.", "copy": "Copy", "copied": "Copied"
  },
  "platformAudit": {
    "title": "Audit", "description": "Configuration changes and tests on the platform. Values are never recorded.",
    "when": "Date", "who": "Who", "action": "Action", "key": "Key", "detail": "Detail", "empty": "There is no activity yet",
    "actions": { "settingUpdate": "Settings updated", "settingClear": "Setting cleared", "storageTest": "Connection test", "storagePrepareBucket": "Bucket prepared" }
  },
```

(en `admin.settings` ya empieza con `"settings": { "title": "Settings"`; conservar ese texto tras el nuevo bloque.)

`src/lib/api/types.ts`: añadir al final:

```ts
export interface SettingView { key: string; secret: boolean; set: boolean; value: string | null; last4: string | null }
export interface StorageSettings { fields: SettingView[]; configured: boolean }
export interface StorageTestResult { ok: boolean; step: string; message: string; elapsedMs: number }
export interface AuditEntry { id: string; at: string; actor: string; actorEmail: string | null; action: string; key: string | null; detail: string | null }
```

Run: `cd frontend && pnpm vitest run src/lib/i18n/messages.test.ts` → Expected: PASS (mismas claves en es y en).

- [ ] **Step 2: Navegación**

En `platform-shell.tsx` cambiar el import de iconos a `import { Building2, HardDrive, Palette, ScrollText, Shapes } from 'lucide-react';` y ampliar `items`:

```tsx
    items: [
      { href: '/console/tenants', label: t('tenants'), icon: Building2 },
      { href: '/console/themes', label: t('themes'), icon: Palette },
      { href: '/console/design', label: t('design'), icon: Shapes },
      { href: '/console/settings/storage', label: t('storage'), icon: HardDrive },
      { href: '/console/audit', label: t('audit'), icon: ScrollText },
    ],
```

- [ ] **Step 3: Tests que fallan (formulario y tabla)**

`storage-form.test.tsx`:

```tsx
import { renderWithProviders as render, screen, userEvent, waitFor } from '@/test/render';
import { expectNoA11yViolations } from '@/test/a11y';
import type { StorageSettings } from '@/lib/api/types';
import { StorageForm } from './storage-form';

const refresh = vi.fn();
vi.mock('next/navigation', () => ({ useRouter: () => ({ refresh, push: vi.fn(), replace: vi.fn() }) }));

const initial: StorageSettings = {
  configured: true,
  fields: [
    { key: 'storage.r2.endpoint', secret: false, set: true, value: 'https://acct.r2.cloudflarestorage.com', last4: null },
    { key: 'storage.r2.region', secret: false, set: true, value: 'auto', last4: null },
    { key: 'storage.r2.bucket', secret: false, set: true, value: 'aulas', last4: null },
    { key: 'storage.r2.access_key', secret: true, set: true, value: null, last4: '7890' },
    { key: 'storage.r2.secret_key', secret: true, set: false, value: null, last4: null },
    { key: 'storage.r2.public_base_url', secret: false, set: false, value: null, last4: null },
  ],
};
const ORIGINS = 'https://acct.r2.cloudflarestorage.com https://s3.aulasvirtuales.cloud';

describe('StorageForm', () => {
  beforeEach(() => { vi.restoreAllMocks(); refresh.mockClear(); });

  it('shows saved secrets only as a masked placeholder', () => {
    render(<StorageForm initial={initial} origins={ORIGINS} />);
    expect(screen.getByLabelText(/Access key/)).toHaveAttribute('placeholder', '••••7890');
    expect(screen.getByLabelText(/Access key/)).toHaveValue('');
    expect(screen.getByLabelText(/Secret key/)).toHaveAttribute('placeholder', '');
  });

  it('saves the plain fields and leaves blank secrets out of the request', async () => {
    const bodies: unknown[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (_u, init) => { bodies.push(JSON.parse(String(init?.body))); return Response.json(initial); });
    render(<StorageForm initial={initial} origins={ORIGINS} />);
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(bodies).toHaveLength(1));
    expect(bodies[0]).toEqual({ endpoint: 'https://acct.r2.cloudflarestorage.com', region: 'auto', bucket: 'aulas', publicBaseUrl: '' });
    await waitFor(() => expect(refresh).toHaveBeenCalled());
  });

  it('sends a secret only when the administrator types one', async () => {
    const bodies: Record<string, unknown>[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (_u, init) => { bodies.push(JSON.parse(String(init?.body))); return Response.json(initial); });
    render(<StorageForm initial={initial} origins={ORIGINS} />);
    await userEvent.type(screen.getByLabelText(/Secret key/), 'new-secret-value-1');
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(bodies).toHaveLength(1));
    expect(bodies[0]!.secretKey).toBe('new-secret-value-1');
    expect(bodies[0]).not.toHaveProperty('accessKey');
  });

  it('reports a successful connection test with its timing', async () => {
    const urls: string[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (u) => { urls.push(String(u)); return Response.json({ ok: true, step: 'done', message: 'Conexión correcta', elapsedMs: 42 }); });
    render(<StorageForm initial={initial} origins={ORIGINS} />);
    await userEvent.click(screen.getByRole('button', { name: 'Probar conexión' }));
    expect(await screen.findByText('Conexión correcta (42 ms)')).toBeInTheDocument();
    expect(urls[0]).toBe('/bff/platform/settings/storage/test');
  });

  it('reports the failing step of a connection test', async () => {
    vi.spyOn(globalThis, 'fetch').mockResolvedValue(Response.json({ ok: false, step: 'put', message: 'HTTP 403 SignatureDoesNotMatch', elapsedMs: 7 }));
    render(<StorageForm initial={initial} origins={ORIGINS} />);
    await userEvent.click(screen.getByRole('button', { name: 'Probar conexión' }));
    expect(await screen.findByText('Falló en el paso «put»: HTTP 403 SignatureDoesNotMatch')).toBeInTheDocument();
  });

  it('copies the STORAGE_ORIGINS value for the public Worker', async () => {
    const writeText = vi.fn().mockResolvedValue(undefined);
    Object.defineProperty(navigator, 'clipboard', { value: { writeText }, configurable: true });
    render(<StorageForm initial={initial} origins={ORIGINS} />);
    expect(screen.getByText(ORIGINS)).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: 'Copiar' }));
    expect(writeText).toHaveBeenCalledWith(ORIGINS);
  });

  it('has no accessibility violations', async () => {
    const { container } = render(<StorageForm initial={initial} origins={ORIGINS} />);
    await expectNoA11yViolations(container);
  });
});
```

`audit-table.test.tsx`:

```tsx
import { renderWithProviders as render, screen } from '@/test/render';
import { expectNoA11yViolations } from '@/test/a11y';
import type { AuditEntry } from '@/lib/api/types';
import { AuditTable } from './audit-table';

const entry = (over: Partial<AuditEntry>): AuditEntry => ({
  id: '00000000-0000-4000-8000-000000000001', at: '2026-10-07T12:30:00Z', actor: '00000000-0000-4000-8000-0000000000aa',
  actorEmail: 'root@aulasvirtuales.cloud', action: 'setting.update', key: null, detail: 'keys=storage.r2.bucket', ...over,
});

describe('AuditTable', () => {
  it('renders the actor, a translated action and the detail', () => {
    render(<AuditTable entries={[entry({}), entry({ id: '2', action: 'storage.prepare_bucket', detail: 'cors=specific' }), entry({ id: '3', action: 'something.new', detail: null })]} />);
    expect(screen.getAllByText('root@aulasvirtuales.cloud')).toHaveLength(3);
    expect(screen.getByText('Ajustes actualizados')).toBeInTheDocument();
    expect(screen.getByText('Bucket preparado')).toBeInTheDocument();
    expect(screen.getByText('something.new')).toBeInTheDocument();   // acción desconocida: se muestra tal cual
    expect(screen.getByText('keys=storage.r2.bucket')).toBeInTheDocument();
  });

  it('shows an empty state', () => {
    render(<AuditTable entries={[]} />);
    expect(screen.getByText('Aún no hay actividad')).toBeInTheDocument();
  });

  it('has no accessibility violations', async () => {
    const { container } = render(<AuditTable entries={[entry({})]} />);
    await expectNoA11yViolations(container);
  });
});
```

Run: `cd frontend && pnpm vitest run src/app/platform/console/settings src/app/platform/console/audit` → Expected: FAIL (los componentes no existen).

- [ ] **Step 4: Implementar la tabla de auditoría**

`audit-table.tsx`:

```tsx
'use client';
import { useFormatter, useTranslations } from 'next-intl';
import { Table, TableBody, TableCell, TableEmpty, TableHead, TableHeader, TableRow } from '@/components/ui';
import type { AuditEntry } from '@/lib/api/types';

/** 'storage.prepare_bucket' → 'storagePrepareBucket' (los puntos separan niveles en las claves de next-intl). */
const actionKey = (action: string) => action.replace(/[._](\w)/g, (_, c: string) => c.toUpperCase());
const KNOWN = new Set(['settingUpdate', 'settingClear', 'storageTest', 'storagePrepareBucket']);

export function AuditTable({ entries }: { entries: AuditEntry[] }) {
  const t = useTranslations('platformAudit');
  const format = useFormatter();
  return (
    <Table>
      <TableHeader>
        <TableRow>
          <TableHead>{t('when')}</TableHead>
          <TableHead>{t('who')}</TableHead>
          <TableHead>{t('action')}</TableHead>
          <TableHead>{t('key')}</TableHead>
          <TableHead>{t('detail')}</TableHead>
        </TableRow>
      </TableHeader>
      <TableBody>
        {entries.length === 0 ? <TableEmpty colSpan={5}>{t('empty')}</TableEmpty> : entries.map((e) => (
          <TableRow key={e.id}>
            <TableCell>{format.dateTime(new Date(e.at), { dateStyle: 'medium', timeStyle: 'short' })}</TableCell>
            <TableCell>{e.actorEmail ?? e.actor}</TableCell>
            <TableCell>{KNOWN.has(actionKey(e.action)) ? t(`actions.${actionKey(e.action)}`) : e.action}</TableCell>
            <TableCell>{e.key ?? '—'}</TableCell>
            <TableCell>{e.detail ?? '—'}</TableCell>
          </TableRow>
        ))}
      </TableBody>
    </Table>
  );
}
```

`audit/page.tsx`:

```tsx
import { getTranslations } from 'next-intl/server';
import { PageHeader } from '@/components/app/page-header';
import type { AuditEntry } from '@/lib/api/types';
import { requireSession, serverApi } from '@/lib/auth/server';
import { AuditTable } from './audit-table';

export default async function AuditPage() {
  const t = await getTranslations('platformAudit');
  const { access } = await requireSession('/console/audit');
  const entries = await serverApi<AuditEntry[]>('/api/platform/audit?limit=100', access);
  return (
    <>
      <PageHeader title={t('title')} description={t('description')} />
      <AuditTable entries={entries} />
    </>
  );
}
```

- [ ] **Step 5: Implementar el formulario de almacenamiento**

`storage-form.tsx`:

```tsx
'use client';
import { useTranslations } from 'next-intl';
import { useRouter } from 'next/navigation';
import { useState } from 'react';
import * as z from 'zod/mini';
import { Alert, Button, Card, CardContent, CardDescription, CardHeader, CardTitle, Field, Input, useToast } from '@/components/ui';
import { useApiForm } from '@/components/forms/use-api-form';
import { api } from '@/lib/api/client';
import type { SettingView, StorageSettings, StorageTestResult } from '@/lib/api/types';

const schema = z.object({
  endpoint: z.string().check(z.trim(), z.maxLength(300)),
  region: z.string().check(z.trim(), z.maxLength(32)),
  bucket: z.string().check(z.trim(), z.maxLength(63)),
  publicBaseUrl: z.string().check(z.trim(), z.maxLength(300)),
  accessKey: z.string().check(z.trim(), z.maxLength(256)),
  secretKey: z.string().check(z.trim(), z.maxLength(256)),
});
type Values = z.output<typeof schema>;

/** Los no secretos se envían siempre (en blanco = borrar); los secretos solo si se escribieron (en blanco = conservar el guardado). */
function toBody(v: Values): Record<string, string> {
  const body: Record<string, string> = { endpoint: v.endpoint, region: v.region, bucket: v.bucket, publicBaseUrl: v.publicBaseUrl };
  if (v.accessKey) body.accessKey = v.accessKey;
  if (v.secretKey) body.secretKey = v.secretKey;
  return body;
}

const field = (fields: SettingView[], key: string) => fields.find((f) => f.key === key);
const plain = (fields: SettingView[], key: string) => field(fields, key)?.value ?? '';

export interface StorageFormProps { initial: StorageSettings; origins: string }

export function StorageForm({ initial, origins }: StorageFormProps) {
  const t = useTranslations('platformStorage');
  const te = useTranslations('errors');
  const { toast } = useToast();
  const router = useRouter();
  const [result, setResult] = useState<StorageTestResult | null>(null);
  const [testing, setTesting] = useState(false);
  const [preparing, setPreparing] = useState(false);
  const access = field(initial.fields, 'storage.r2.access_key');
  const secret = field(initial.fields, 'storage.r2.secret_key');

  const { form, onSubmit, formError, pending } = useApiForm({
    schema, fallbackError: te('network'),
    defaultValues: {
      endpoint: plain(initial.fields, 'storage.r2.endpoint'), region: plain(initial.fields, 'storage.r2.region'),
      bucket: plain(initial.fields, 'storage.r2.bucket'), publicBaseUrl: plain(initial.fields, 'storage.r2.public_base_url'),
      accessKey: '', secretKey: '',
    },
    mutate: (v) => api.put<StorageSettings>('platform/settings/storage', toBody(v)),
    onSuccess: () => { toast({ title: t('saved'), tone: 'success' }); setResult(null); router.refresh(); },
  });
  const { register, formState: { errors } } = form;

  const runTest = async () => {
    setTesting(true);
    setResult(null);
    try {
      setResult(await api.post<StorageTestResult>('platform/settings/storage/test', toBody(form.getValues())));
    } catch (e) {
      toast({ title: e instanceof Error ? e.message : te('network'), tone: 'danger' });
    } finally {
      setTesting(false);
    }
  };

  const prepare = async () => {
    setPreparing(true);
    try {
      const r = await api.post<{ cors: string }>('platform/settings/storage/prepare');
      toast({ title: t(r.cors === 'wildcard' ? 'preparedWildcard' : 'prepared'), tone: 'success' });
    } catch (e) {
      toast({ title: e instanceof Error ? e.message : te('network'), tone: 'danger' });
    } finally {
      setPreparing(false);
    }
  };

  const copy = async () => {
    await navigator.clipboard.writeText(origins);
    toast({ title: t('copied'), tone: 'success' });
  };

  return (
    <div className="grid max-w-2xl gap-9">
      <form onSubmit={onSubmit} noValidate className="grid gap-7">
        {formError ? <Alert tone="danger">{formError}</Alert> : null}
        <Field htmlFor="endpoint" label={t('endpoint')} help={t('endpointHelp')} error={errors.endpoint?.message}>
          <Input id="endpoint" inputMode="url" autoComplete="off" {...register('endpoint')} />
        </Field>
        <Field htmlFor="region" label={t('region')} help={t('regionHelp')} error={errors.region?.message}>
          <Input id="region" autoComplete="off" {...register('region')} />
        </Field>
        <Field htmlFor="bucket" label={t('bucket')} error={errors.bucket?.message}>
          <Input id="bucket" autoComplete="off" {...register('bucket')} />
        </Field>
        <Field htmlFor="publicBaseUrl" label={t('publicBaseUrl')} help={t('publicBaseUrlHelp')} error={errors.publicBaseUrl?.message}>
          <Input id="publicBaseUrl" inputMode="url" autoComplete="off" {...register('publicBaseUrl')} />
        </Field>
        <Field htmlFor="accessKey" label={t('accessKey')} help={access?.set ? t('secretKeep') : t('secretMissing')} error={errors.accessKey?.message}>
          <Input id="accessKey" type="password" autoComplete="off" placeholder={access?.set ? `••••${access.last4 ?? ''}` : ''} {...register('accessKey')} />
        </Field>
        <Field htmlFor="secretKey" label={t('secretKey')} help={secret?.set ? t('secretKeep') : t('secretMissing')} error={errors.secretKey?.message}>
          <Input id="secretKey" type="password" autoComplete="off" placeholder={secret?.set ? `••••${secret.last4 ?? ''}` : ''} {...register('secretKey')} />
        </Field>
        <div className="flex flex-wrap items-center gap-4">
          <Button type="submit" loading={pending}>{t('save')}</Button>
          <Button type="button" variant="secondary" loading={testing} onClick={runTest}>{t('test')}</Button>
          <Button type="button" variant="secondary" loading={preparing} onClick={prepare}>{t('prepare')}</Button>
        </div>
        {result ? (
          <Alert tone={result.ok ? 'success' : 'danger'}>
            {result.ok ? t('testOk', { ms: result.elapsedMs }) : t('testFailed', { step: result.step, message: result.message })}
          </Alert>
        ) : null}
      </form>

      <Card>
        <CardHeader>
          <CardTitle>{t('originsTitle')}</CardTitle>
          <CardDescription>{t('originsBody')}</CardDescription>
        </CardHeader>
        <CardContent>
          {origins ? (
            <div className="flex flex-wrap items-center gap-4">
              <code className="break-all rounded-sm bg-bg-sunken px-4 py-2 text-sm text-fg-primary">{origins}</code>
              <Button type="button" variant="secondary" size="sm" onClick={copy}>{t('copy')}</Button>
            </div>
          ) : <p className="text-fg-muted">{t('originsEmpty')}</p>}
        </CardContent>
      </Card>
    </div>
  );
}
```

`lazy-storage-form.tsx`:

```tsx
'use client';
import dynamic from 'next/dynamic';
import { Skeleton } from '@/components/ui/skeleton';

/** react-hook-form + zod pesan ≈ 45 KB gzip: el formulario va en un chunk aparte (mismo criterio que `admin/settings/lazy-settings-form.tsx`). */
export const LazyStorageForm = dynamic(() => import('./storage-form').then((m) => m.StorageForm), {
  loading: () => (
    <div className="grid max-w-2xl gap-7" aria-hidden>
      <Skeleton variant="text" className="w-1/3" /><Skeleton variant="rect" className="h-control" /><Skeleton variant="rect" className="h-control" />
    </div>
  ),
});
```

`settings/storage/page.tsx`:

```tsx
import { getTranslations } from 'next-intl/server';
import { PageHeader } from '@/components/app/page-header';
import type { StorageSettings } from '@/lib/api/types';
import { requireSession, serverApi } from '@/lib/auth/server';
import { LazyStorageForm } from './lazy-storage-form';

export default async function StorageSettingsPage() {
  const t = await getTranslations('platformStorage');
  const { access } = await requireSession('/console/settings/storage');
  const [settings, origins] = await Promise.all([
    serverApi<StorageSettings>('/api/platform/settings/storage', access),
    serverApi<{ storageOrigins: string }>('/api/platform/settings/storage/origins', access),
  ]);
  return (
    <>
      <PageHeader title={t('title')} description={t('description')} />
      <LazyStorageForm initial={settings} origins={origins.storageOrigins} />
    </>
  );
}
```

- [ ] **Step 6: Ejecutar tests**

Run: `cd frontend && pnpm vitest run src/app/platform src/lib/i18n && pnpm typecheck && pnpm lint`
Expected: PASS

- [ ] **Step 7: Commit**

```bash
git add frontend/src frontend/messages
git commit -m "feat(frontend): consola de plataforma — ajustes de almacenamiento R2 y auditoría

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 11: Worker admin, scripts de despliegue y E2E

**Files:**
- Modify: `frontend/wrangler.jsonc`, `frontend/package.json`
- Create: `frontend/wrangler.admin.jsonc`
- Create: `frontend/e2e/platform-storage.spec.ts`

**Interfaces:**
- Produces: Worker `aulasvirtuales-admin` (dominio personalizado `admin.aulasvirtuales.cloud`, `APP_MODE=admin`); el Worker público pasa a `APP_MODE=public`. Secretos del admin: `API_BASE_URL`, `BFF_PROXY_TOKEN`, `CF_ACCESS_CLIENT_ID`, `CF_ACCESS_CLIENT_SECRET`. Scripts `cf:deploy:public` y `cf:deploy:admin` (se ejecutan tras `pnpm cf:build`).

- [ ] **Step 1: Configuración**

`wrangler.jsonc`: añadir `"APP_MODE": "public"` al objeto `vars` (con la misma línea que ya contiene `APP_BASE_DOMAIN`, `CLIENT_IP_HEADER`…).

`wrangler.admin.jsonc`:

```jsonc
{
  "$schema": "node_modules/wrangler/config-schema.json",
  // Mismo bundle OpenNext que el Worker público (`pnpm cf:build`), desplegado con APP_MODE=admin.
  "name": "aulasvirtuales-admin",
  "main": ".open-next/worker.js",
  "compatibility_date": "2026-09-01",
  "compatibility_flags": ["nodejs_compat", "global_fetch_strictly_public"],
  "assets": { "directory": ".open-next/assets", "binding": "ASSETS" },
  "vars": { "APP_MODE": "admin", "APP_BASE_DOMAIN": "aulasvirtuales.cloud", "CLIENT_IP_HEADER": "cf-connecting-ip", "COOKIE_SECURE": "true" },
  // Dominio personalizado: Cloudflare crea el registro DNS y el certificado. No usa rutas wildcard.
  "routes": [{ "pattern": "admin.aulasvirtuales.cloud", "custom_domain": true }]
}
```

`package.json` scripts: añadir tras `cf:deploy`:

```json
    "cf:deploy:public": "wrangler deploy",
    "cf:deploy:admin": "wrangler deploy -c wrangler.admin.jsonc"
```

(asegurar la coma de la línea anterior).

- [ ] **Step 2: E2E**

`e2e/platform-storage.spec.ts`:

```ts
import { expect, test } from '@playwright/test';
import { expectAccessible } from './a11y';

const email = process.env.E2E_PLATFORM_EMAIL;
const password = process.env.E2E_PLATFORM_PASSWORD;

test.skip(!email || !password, 'E2E_PLATFORM_EMAIL / E2E_PLATFORM_PASSWORD no definidas');

test('platform console: the storage settings page is accessible and can test the connection', async ({ page }) => {
  await page.goto('/login');
  await page.getByLabel(/Correo o usuario/).fill(email ?? '');
  await page.getByLabel(/^Contraseña/).fill(password ?? '');
  await page.getByRole('button', { name: 'Entrar' }).click();
  await page.waitForURL(/\/console\/tenants/);

  await page.getByRole('link', { name: 'Almacenamiento' }).first().click();
  await expect(page).toHaveURL(/\/console\/settings\/storage/);
  await expect(page.getByRole('heading', { level: 1, name: /Almacenamiento/ })).toBeVisible();
  await expectAccessible(page);

  await page.getByRole('button', { name: 'Probar conexión' }).click();
  await expect(page.getByRole('status').or(page.getByRole('alert')).filter({ hasText: /Conexión correcta|Falló/ })).toBeVisible();

  await page.getByRole('link', { name: 'Auditoría' }).first().click();
  await expect(page).toHaveURL(/\/console\/audit/);
  await expect(page.getByRole('cell', { name: 'Prueba de conexión' }).first()).toBeVisible();
});
```

- [ ] **Step 3: Compuertas completas del frontend**

Run: `cd frontend && pnpm lint && pnpm typecheck && pnpm test && pnpm build`
Expected: todo en verde; `pnpm build` termina con `✔ Presupuesto OK` (máximo 300 KB por ruta). Si `/console/settings/storage` supera el presupuesto, mover más código al chunk `lazy` (el formulario ya va en `LazyStorageForm`).

Run (opcional, requiere backend y MinIO de desarrollo en marcha; ver `frontend/README.md`): `cd frontend && E2E_PLATFORM_EMAIL=… E2E_PLATFORM_PASSWORD=… pnpm e2e e2e/platform-storage.spec.ts`
Expected: PASS

- [ ] **Step 4: Commit**

```bash
git add frontend
git commit -m "feat(frontend): Worker admin (wrangler.admin.jsonc), scripts de despliegue y E2E del portal

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

## Fase C — Infraestructura

### Task 12: `platform-app` en Docker Compose, Caddy y script de comprobación

**Files:**
- Modify: `infra/docker-compose.api.yml`
- Modify: `infra/caddy/Caddyfile.api`
- Modify: `infra/.env.example`
- Create: `infra/smoke-admin.sh`

**Interfaces:**
- Consumes (Task 7): perfil `platform`; (Task 1) `PLATFORM_ADMIN_API_ENABLED`.
- Produces: servicio `platform-app` (host `admin-api.<dominio>`), variables de `.env` `ADMIN_PROXY_TOKEN`, `SETTINGS_MASTER_KEY`, `PLATFORM_ADMIN_API_ENABLED_APP` (interruptor de corte de la app pública).

- [ ] **Step 1: `docker-compose.api.yml`**

En el servicio `app`, dentro de `environment:` (junto a `PLATFORM_ADMIN_PASSWORD`), añadir:

```yaml
      # true hasta el corte (docs/deploy.md §6): con false la app pública deja de servir /api/platform/** y el login de plataforma.
      PLATFORM_ADMIN_API_ENABLED: ${PLATFORM_ADMIN_API_ENABLED_APP:-true}
      SETTINGS_MASTER_KEY: ${SETTINGS_MASTER_KEY:-}
```

Añadir el servicio nuevo entre `app` y `postgres`:

```yaml
  # Segundo proceso del mismo jar: portal superadmin (perfil `platform`), solo accesible por admin-api.<dominio-base> tras Cloudflare Access.
  platform-app:
    image: aulasvirtuales/backend:${APP_VERSION:-latest}
    restart: unless-stopped
    environment:
      SPRING_PROFILES_ACTIVE: prod,platform
      PORT: 8080
      JAVA_TOOL_OPTIONS: "-XX:MaxRAMPercentage=40 -XX:+UseG1GC"
      PROXY_TRUSTED_HOPS: 1
      ADMIN_PROXY_TOKEN: ${ADMIN_PROXY_TOKEN:?ADMIN_PROXY_TOKEN es obligatoria}
      ADMIN_PLATFORM_HOSTS: ${ADMIN_PLATFORM_HOSTS:-admin.${APP_BASE_DOMAIN}}
      DB_URL: ${DB_URL:-jdbc:postgresql://postgres:5432/aulas}
      DB_USER: ${DB_USER:-aulas_app}
      DB_PASSWORD: ${DB_PASSWORD:?DB_PASSWORD es obligatoria}
      DB_POOL_SIZE: ${DB_POOL_SIZE_ADMIN:-4}
      APP_BASE_DOMAIN: ${APP_BASE_DOMAIN}
      AUTH_ISSUER: ${AUTH_ISSUER:-https://${APP_BASE_DOMAIN}}
      AUTH_JWT_PRIVATE_KEY_PEM: ${AUTH_JWT_PRIVATE_KEY_PEM:?AUTH_JWT_PRIVATE_KEY_PEM es obligatoria}
      AUTH_JWT_KEY_ID: ${AUTH_JWT_KEY_ID:-k1}
      PLATFORM_ADMIN_EMAIL: ${PLATFORM_ADMIN_EMAIL:?PLATFORM_ADMIN_EMAIL es obligatoria}
      PLATFORM_ADMIN_PASSWORD: ${PLATFORM_ADMIN_PASSWORD:?PLATFORM_ADMIN_PASSWORD es obligatoria}
      INTERNAL_TOKEN: ${INTERNAL_TOKEN:?INTERNAL_TOKEN es obligatoria en producción}
      SETTINGS_MASTER_KEY: ${SETTINGS_MASTER_KEY:?SETTINGS_MASTER_KEY es obligatoria}
      # Respaldo si aún no hay ajustes en BD; lo guardado en el portal los sobrescribe.
      S3_ENDPOINT: ${S3_ENDPOINT:-}
      S3_REGION: ${S3_REGION:-auto}
      S3_BUCKET: ${S3_BUCKET:-aulas}
      S3_ACCESS_KEY: ${S3_ACCESS_KEY:-}
      S3_SECRET_KEY: ${S3_SECRET_KEY:-}
      S3_PATH_STYLE: ${S3_PATH_STYLE:-true}
      S3_PUBLIC_BASE_URL: ${S3_PUBLIC_BASE_URL:-}
      SPRINGDOC_ENABLED: "false"
    depends_on:
      app:
        condition: service_healthy
    healthcheck:
      test: ["CMD-SHELL", "curl -fs http://localhost:8080/actuator/health/readiness || exit 1"]
      interval: 15s
      timeout: 5s
      retries: 10
      start_period: 60s
```

En el servicio `caddy`, `depends_on: [app]` pasa a `depends_on: [app, platform-app]`. Cambiar el comentario inicial del archivo para mencionar el segundo proceso.

- [ ] **Step 2: `Caddyfile.api`**

Tras el snippet `(app_upstream)` añadir:

```
(platform_upstream) {
	dynamic a {
		name platform-app
		port 8080
		refresh 5s
		versions ipv4
	}
	lb_try_duration 5s
	health_uri /actuator/health/readiness
}
```

Y al final del archivo:

```
# Portal superadmin: otro proceso, protegido por Cloudflare Access (hay una excepción solo para el desafío ACME, ver docs/deploy.md §6).
admin-api.{$APP_BASE_DOMAIN} {
	@internal path /internal /internal/*
	handle @internal {
		respond 404
	}

	@api path /api/* /.well-known/* /actuator/health/*
	handle @api {
		encode zstd gzip
		reverse_proxy {
			import platform_upstream
		}
	}

	handle {
		respond 404
	}
}
```

- [ ] **Step 3: `.env.example`**

Añadir al final de `infra/.env.example`:

```
# ---- Portal superadmin (segundo proceso `platform-app`) ----
# OBLIGATORIA: openssl rand -hex 32. Distinta de PROXY_TOKEN; es el BFF_PROXY_TOKEN del Worker aulasvirtuales-admin.
ADMIN_PROXY_TOKEN=
# OBLIGATORIA: openssl rand -base64 32 (32 bytes). Cifra los secretos de platform_setting. Guarda una copia fuera del servidor:
# sin ella los secretos guardados en el portal no se pueden descifrar (se pueden volver a introducir).
SETTINGS_MASTER_KEY=
# true hasta el corte; false desactiva /api/platform/** y el login de plataforma en la app pública (docs/deploy.md §6).
PLATFORM_ADMIN_API_ENABLED_APP=true
# Host que el BFF del portal envía como X-Forwarded-Host (por defecto admin.<APP_BASE_DOMAIN>).
# ADMIN_PLATFORM_HOSTS=admin.aulasvirtuales.cloud
```

- [ ] **Step 4: `infra/smoke-admin.sh`** (ejecutable: `chmod +x infra/smoke-admin.sh`)

```bash
#!/usr/bin/env bash
# Comprobaciones del despliegue con el portal superadmin separado.
# Uso: API=https://api.aulasvirtuales.cloud ADMIN_API=https://admin-api.aulasvirtuales.cloud PROXY_TOKEN=... [EXPECT_PLATFORM_CLOSED=1] ./infra/smoke-admin.sh
set -euo pipefail
API="${API:?API es obligatoria (p. ej. https://api.aulasvirtuales.cloud)}"
ok() { echo "OK    $*"; }
fail() { echo "FALLO $*"; exit 1; }

code=$(curl -s -o /dev/null -w '%{http_code}' "$API/actuator/health/readiness")
[[ "$code" == 200 ]] || fail "readiness de la app pública: HTTP $code"
ok "readiness de la app pública"

code=$(curl -s -o /dev/null -w '%{http_code}' "$API/internal/tls/allow")
[[ "$code" == 404 ]] || fail "/internal es público: HTTP $code"
ok "/internal no se publica"

if [[ -n "${PROXY_TOKEN:-}" ]]; then
  code=$(curl -s -o /dev/null -w '%{http_code}' -X POST -H 'Content-Type: application/json' -H "X-Proxy-Token: $PROXY_TOKEN" \
    -H "X-Forwarded-Host: ${PLATFORM_HOST:-aulasvirtuales.cloud}" "$API/api/auth/login" -d '{"login":"smoke","password":"smoke"}')
  if [[ "${EXPECT_PLATFORM_CLOSED:-}" == 1 ]]; then
    [[ "$code" == 404 ]] || fail "login de plataforma en la app pública: HTTP $code (esperado 404)"
    ok "login de plataforma cerrado en la app pública"
  else
    echo "INFO  login de plataforma en la app pública: HTTP $code (404 = cerrado, 401 = abierto)"
  fi
fi

if [[ -n "${ADMIN_API:-}" ]]; then
  code=$(curl -s -o /dev/null -w '%{http_code}' "$ADMIN_API/api/platform/tenants")
  # Sin credenciales de Access, Cloudflare debe bloquear (302 al login de Access o 403) antes de llegar a la app (que daría 401).
  case "$code" in
    302|403) ok "admin-api bloqueado por Access (HTTP $code)" ;;
    *) fail "admin-api sin Access: HTTP $code (esperado 302 o 403)" ;;
  esac
fi
echo "OK"
```

- [ ] **Step 5: Validar**

Run: `docker compose -f infra/docker-compose.api.yml --env-file infra/.env.example config -q 2>&1 | head` (el `.env.example` deja variables obligatorias vacías: el único error aceptable es el de variables `:?` sin definir). Con un `.env` temporal completo debe imprimir la configuración sin errores:

Run: `ADMIN_PROXY_TOKEN=x SETTINGS_MASTER_KEY=x PROXY_TOKEN=x INTERNAL_TOKEN=x DB_PASSWORD=x DB_MIGRATION_PASSWORD=x AUTH_JWT_PRIVATE_KEY_PEM=x PLATFORM_ADMIN_EMAIL=a@b.c PLATFORM_ADMIN_PASSWORD=x APP_BASE_DOMAIN=aulasvirtuales.cloud docker compose -f infra/docker-compose.api.yml config -q`
Expected: sin salida (válido). Si Docker no está instalado en la máquina local, esta validación se hace en el servidor en la Task 13.

Run: `bash -n infra/smoke-admin.sh`
Expected: sin salida.

- [ ] **Step 6: Commit**

```bash
git add infra
git commit -m "feat(infra): servicio platform-app, host admin-api en Caddy y smoke-admin

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

## Fase D — Despliegue (operación; los pasos marcados «USUARIO» requieren al usuario)

Contexto de acceso: servidor `ssh root@94.130.223.29` (solo llave); CT 103 con `pct exec 103 -- …`; código en `/opt/aulasvirtuales` del CT; Cloudflare account `9f2195939eccc3a8be1a44f6f3427f83`, zona `7993e2fb60a67bbf7e80386afcdb8d5c`. **Nunca imprimir secretos**: se pasan por tuberías o los escribe el propio usuario.

### Task 13: Despliegue del portal y corte de la app pública

**Files:** ninguno (operación). Documenta el resultado en la Task 14.

- [ ] **Step 1: Compuertas locales completas**

Run: `cd backend && ./mvnw -q verify` → Expected: BUILD SUCCESS.
Run: `cd frontend && export PATH=~/.nvm/versions/node/v24.14.0/bin:$PATH && pnpm lint && pnpm typecheck && pnpm test && pnpm build` → Expected: todo verde y `✔ Presupuesto OK`.

- [ ] **Step 2: Secretos nuevos en el servidor (no se muestran)**

Script `provision-secrets.sh` (se envía por la entrada estándar; no deja archivos en el CT):

```bash
#!/usr/bin/env bash
set -euo pipefail
cd /opt/aulasvirtuales/infra
umask 077
grep -q '^ADMIN_PROXY_TOKEN=' .env || printf 'ADMIN_PROXY_TOKEN=%s\n' "$(openssl rand -hex 32)" >> .env
grep -q '^SETTINGS_MASTER_KEY=' .env || printf 'SETTINGS_MASTER_KEY=%s\n' "$(openssl rand -base64 32)" >> .env
grep -q '^PLATFORM_ADMIN_API_ENABLED_APP=' .env || echo 'PLATFORM_ADMIN_API_ENABLED_APP=true' >> .env
chmod 600 .env
echo "variables definidas:"; cut -d= -f1 .env | tr '\n' ' '; echo
```

Run: `ssh -o BatchMode=yes root@94.130.223.29 "pct exec 103 -- bash -s" < provision-secrets.sh`
Expected: la lista de nombres incluye `ADMIN_PROXY_TOKEN`, `SETTINGS_MASTER_KEY`, `PLATFORM_ADMIN_API_ENABLED_APP`.

**USUARIO:** guardar una copia de `SETTINGS_MASTER_KEY` fuera del servidor (gestor de contraseñas): `ssh root@94.130.223.29 "pct exec 103 -- grep '^SETTINGS_MASTER_KEY=' /opt/aulasvirtuales/infra/.env"`.

- [ ] **Step 3: Subir el código y levantar los servicios**

```bash
cd <repo> && COPYFILE_DISABLE=1 tar czf - --exclude=target --exclude=.idea --exclude='*.iml' backend infra/docker-compose.api.yml infra/caddy/Caddyfile.api infra/postgres infra/smoke-admin.sh \
  | ssh -o BatchMode=yes root@94.130.223.29 'pct exec 103 -- tar xzf - -C /opt/aulasvirtuales'
ssh -o BatchMode=yes root@94.130.223.29 'pct exec 103 -- bash -c "cd /opt/aulasvirtuales && export DOCKER_BUILDKIT=1 && docker compose -f infra/docker-compose.api.yml --env-file infra/.env config -q && (nohup docker compose -f infra/docker-compose.api.yml --env-file infra/.env up -d --build > /root/deploy.log 2>&1 &)"'
```

Esperar (la compilación tarda unos minutos): `ssh root@94.130.223.29 'pct exec 103 -- bash -c "until ! pgrep -f \"docker compose\" >/dev/null; do sleep 5; done; tail -n 15 /root/deploy.log; docker ps --format \"{{.Names}} {{.Status}}\""'`
Expected: `infra-app-1`, `infra-app-2`, `infra-platform-app-1`, `infra-postgres-1`, `infra-caddy-1` en estado `healthy`/`Up`. La migración `V8` la aplica `app` (`docker logs infra-app-1 | grep -i "migrat"`). Si `platform-app` queda `unhealthy`: `docker logs infra-platform-app-1 | tail -50`.

- [ ] **Step 4: DNS de `admin-api` y emisión del certificado — USUARIO**

1. En Cloudflare → DNS de `aulasvirtuales.cloud`: crear registro **A** `admin-api` → `188.40.169.110`, **solo DNS (nube gris)**.
2. Esperar 1–2 min y comprobar que Caddy emitió el certificado:
   `curl -s -o /dev/null -w '%{http_code}\n' https://admin-api.aulasvirtuales.cloud/actuator/health/readiness` → Expected: `200`.
3. Cuando responda 200, volver a editar el registro y **activar el proxy (nube naranja)**. (Antes de eso, hacer el Step 5.)

- [ ] **Step 5: Ruta sin Worker para `admin-api` y aplicaciones de Access**

Ruta sin Worker (evita que el wildcard del Worker público capture `admin-api`), con el token de wrangler:

```bash
CFG=~/Library/Preferences/.wrangler/config/default.toml; TOK=$(grep -E '^oauth_token' $CFG | sed 's/.*= *"\(.*\)"/\1/')
curl -s -X POST -H "Authorization: Bearer $TOK" -H "Content-Type: application/json" \
  "https://api.cloudflare.com/client/v4/zones/7993e2fb60a67bbf7e80386afcdb8d5c/workers/routes" --data '{"pattern":"admin-api.aulasvirtuales.cloud/*"}'
```
Expected: `"success":true`.

**USUARIO — Cloudflare Zero Trust → Access → Applications (team `kiwikoders`):**
1. *Service token*: Access → Service Auth → Create Service Token, nombre `aulasvirtuales-admin-worker`, duración sin caducidad. Copia **Client ID** y **Client Secret** (el secreto se muestra una sola vez; no pegarlo en el chat).
2. App **«Portal superadmin»**: Self-hosted, dominio `admin.aulasvirtuales.cloud`. Política *Allow* → *Emails*: los correos del equipo superadmin.
3. App **«API portal superadmin»**: Self-hosted, dominio `admin-api.aulasvirtuales.cloud`. Políticas: (a) acción *Service Auth* → *Service Token* = `aulasvirtuales-admin-worker`; (b) *Allow* → los mismos correos del paso 2 (para diagnóstico desde el navegador).
4. App **«ACME admin-api»**: Self-hosted, dominio `admin-api.aulasvirtuales.cloud` con ruta `/.well-known/acme-challenge/*`, política acción *Bypass* → *Everyone*. (Sin esto, la renovación del certificado de Caddy fallaría con Access delante.)

- [ ] **Step 6: Desplegar el Worker del portal**

```bash
cd frontend && export PATH=~/.nvm/versions/node/v24.14.0/bin:$PATH CLOUDFLARE_ACCOUNT_ID=9f2195939eccc3a8be1a44f6f3427f83
pnpm cf:build
printf 'https://admin-api.aulasvirtuales.cloud' | npx wrangler secret put API_BASE_URL -c wrangler.admin.jsonc
ssh -o BatchMode=yes root@94.130.223.29 "pct exec 103 -- grep '^ADMIN_PROXY_TOKEN=' /opt/aulasvirtuales/infra/.env" | cut -d= -f2- | tr -d '\n' | npx wrangler secret put BFF_PROXY_TOKEN -c wrangler.admin.jsonc
```

**USUARIO** (en su terminal, para que el secreto no pase por el chat):
```bash
cd frontend && export PATH=~/.nvm/versions/node/v24.14.0/bin:$PATH CLOUDFLARE_ACCOUNT_ID=9f2195939eccc3a8be1a44f6f3427f83
npx wrangler secret put CF_ACCESS_CLIENT_ID -c wrangler.admin.jsonc
npx wrangler secret put CF_ACCESS_CLIENT_SECRET -c wrangler.admin.jsonc
```

Después: `cd frontend && pnpm cf:deploy:admin` → Expected: `Deployed aulasvirtuales-admin triggers` con `admin.aulasvirtuales.cloud (custom domain)`.

- [ ] **Step 7: Verificar el portal**

Run: `API=https://api.aulasvirtuales.cloud ADMIN_API=https://admin-api.aulasvirtuales.cloud ./infra/smoke-admin.sh`
Expected: `OK` (la app pública sana, `/internal` cerrado, `admin-api` bloqueado sin Access).

**USUARIO:** abrir `https://admin.aulasvirtuales.cloud`, pasar Access (OTP por correo) y entrar con `PLATFORM_ADMIN_EMAIL` / `PLATFORM_ADMIN_PASSWORD` del `.env` del servidor (`ssh … grep '^PLATFORM_ADMIN' /opt/aulasvirtuales/infra/.env`). Comprobar: Instituciones, Temas y Componentes cargan; **Almacenamiento** muestra el formulario; **Auditoría** se abre.

- [ ] **Step 8: Configurar R2 desde el portal — USUARIO**

1. Cloudflare → R2: crear el bucket (por ejemplo `aulas`); *Settings → Custom Domains*: conectar `s3.aulasvirtuales.cloud` al bucket.
2. R2 → Manage API tokens → crear token *Object Read & Write* limitado al bucket; copiar *Access Key ID*, *Secret Access Key* y el endpoint `https://<account-id>.r2.cloudflarestorage.com`.
3. En el portal → Almacenamiento: endpoint, región `auto`, bucket, URL pública `https://s3.aulasvirtuales.cloud` (o `…/aulas` según cómo conecte el dominio el bucket), access key y secret key → **Probar conexión** (debe decir «Conexión correcta») → **Guardar** → **Preparar bucket (CORS)**.
4. Copiar el valor de «Configuración del Worker público» (`STORAGE_ORIGINS`).

- [ ] **Step 9: Verificar la recarga en la app pública**

En ≤ 1 minuto: `ssh root@94.130.223.29 'pct exec 103 -- bash -c "docker logs --since 3m infra-app-1 2>&1 | grep -i \"bucket\" | tail -5"'`
Expected: «Bucket … preparado» y sin más errores de credenciales. Probar una subida real: entrar como administrador de una institución → Tema → subir logo → debe guardarse y verse.

- [ ] **Step 10: Corte (cerrar `/api/platform/**` en la app pública)**

Solo con el portal verificado (Steps 7–9):

1. En `frontend/wrangler.jsonc` poner `STORAGE_ORIGINS` con el valor copiado (reemplaza `https://s3.aulasvirtuales.cloud` si hace falta) y commitear.
2. Servidor: `ssh root@94.130.223.29 "pct exec 103 -- bash -c \"cd /opt/aulasvirtuales/infra && sed -i 's/^PLATFORM_ADMIN_API_ENABLED_APP=.*/PLATFORM_ADMIN_API_ENABLED_APP=false/' .env && cd .. && docker compose -f infra/docker-compose.api.yml --env-file infra/.env up -d app\""`
3. Worker público: `cd frontend && pnpm cf:build && pnpm cf:deploy:public` (ya con `APP_MODE=public`).
4. Comprobar: `API=https://api.aulasvirtuales.cloud ADMIN_API=https://admin-api.aulasvirtuales.cloud PROXY_TOKEN=$(ssh root@94.130.223.29 "pct exec 103 -- grep '^PROXY_TOKEN=' /opt/aulasvirtuales/infra/.env" | cut -d= -f2-) EXPECT_PLATFORM_CLOSED=1 ./infra/smoke-admin.sh` → Expected: `OK` con «login de plataforma cerrado en la app pública».
5. `curl -s -o /dev/null -w '%{http_code}\n' https://aulasvirtuales.cloud/console/tenants` → Expected: `404`; `https://aulasvirtuales.cloud/` → `200`; `https://admin.aulasvirtuales.cloud/` → redirección de Access (302).
6. Humo de tenants: `https://<tenant>.aulasvirtuales.cloud/login` carga y un registro nuevo en `https://aulasvirtuales.cloud/register` funciona.

Rollback si algo falla: poner `PLATFORM_ADMIN_API_ENABLED_APP=true` y recrear `app`; redeploy del Worker público con `APP_MODE` quitado de `vars` (modo `all`).

---

### Task 14: Documentación y memoria del proyecto

**Files:**
- Modify: `docs/deploy.md`
- Modify: `memory/decisions/0022-portal-superadmin-separado.md`, `memory/knowledge/infra-produccion.md`, `memory/context/estado-actual.md`, `memory/knowledge/aprendizajes.md`, `memory/tasks/backlog.md`

- [ ] **Step 1: `docs/deploy.md` — sección nueva**

Añadir al final (tras «## 5. Logs y observabilidad») un `## 6. Portal superadmin separado` que cubra, en prosa y comandos, lo implementado: dos procesos (`app` y `platform-app`, perfil `platform`, hosts `api.` y `admin-api.`), el Worker `aulasvirtuales-admin` (`APP_MODE=admin`, dominio personalizado, secretos `API_BASE_URL`, `BFF_PROXY_TOKEN`, `CF_ACCESS_CLIENT_ID/SECRET`), Cloudflare Access (tres apps, incluida la excepción ACME), variables de `.env` (`ADMIN_PROXY_TOKEN`, `SETTINGS_MASTER_KEY`, `PLATFORM_ADMIN_API_ENABLED_APP`), la configuración de R2 desde el portal y la limitación de `STORAGE_ORIGINS`, el orden de corte y el rollback (copiados de la Task 13), y la nota de que `S3_ENDPOINT`/`S3_ACCESS_KEY` vacíos significan «almacenamiento sin configurar» (para S3 de AWS con IAM hay que fijar `S3_ENDPOINT=https://s3.<región>.amazonaws.com`). Añadir `APP_MODE` a la lista de variables de la §3 y `SETTINGS_MASTER_KEY`, `ADMIN_PROXY_TOKEN` a la §4.

- [ ] **Step 2: Memoria**

- `0022-portal-superadmin-separado.md`: `estado: aceptada` y una línea «Implementado el 2026-10-07; plan `docs/superpowers/plans/2026-10-07-portal-superadmin.md`; desviaciones: `APP_MODE` de runtime y `platform_audit.detail` como `text`».
- `infra-produccion.md`: sección «Portal superadmin» con hosts (`admin.`, `admin-api.`), servicios del compose, ubicación de `SETTINGS_MASTER_KEY` (copia fuera del servidor), apps de Access, rutas sin Worker (`admin-api` añadida), el Worker `aulasvirtuales-admin` y cómo operar (alta de ajustes, rotación de la clave maestra = re-introducir secretos).
- `estado-actual.md`: actualizar `actualizado` y añadir el bloque «Portal superadmin (2026-10-07)» con qué cambió y qué quedó pendiente.
- `aprendizajes.md`: añadir (a) `JdbcClient` sobre el `DataSource` evita el contexto multi-tenant de Hibernate para tablas globales; (b) Access delante de un origen con ACME HTTP-01 exige una app *Bypass* para `/.well-known/acme-challenge/*`; (c) `APP_MODE` de runtime permite un solo build para dos Workers.
- `backlog.md`: añadir pendientes — ampliar el disco del CT 103 (dos procesos Java + Postgres), respaldos vzdump del CT 103, UI/comando para rotar `SETTINGS_MASTER_KEY`, `STORAGE_ORIGINS` dinámico en la CSP, SMTP/`EmailSender` real, 2FA TOTP para plataforma, rate limit por usuario en acciones de plataforma.

- [ ] **Step 3: Verificación y commit**

Run: `git status --short` → solo archivos de documentación y memoria modificados.

```bash
git add docs memory
git commit -m "docs: portal superadmin separado (despliegue, ADR aceptado y memoria)

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

## Auto-revisión (cobertura de la spec)

| Sección de la spec | Tareas |
|---|---|
| §3.1 Dos procesos, un jar (flag, bootstrap, token `kind=platform`) | 1, 7, 12 |
| §3.2 Frontend (modos, wrangler admin, cabeceras de Access) | 8, 9, 11 |
| §4.1 Datos (V8) | 2 |
| §4.2 Módulo de ajustes (registro, cifrado, versión, caché, auditoría) | 2, 3 |
| §4.3 Almacenamiento dinámico (`S3Clients`, `STORAGE_NOT_CONFIGURED`) | 4 |
| §4.4 API del portal (`test`, `prepare`, `origins`, auditoría, límite de tasa) | 5, 6 |
| §5 Frontend del portal (Almacenamiento, Auditoría, navegación, i18n) | 10 |
| §6 Despliegue y operación (compose, Caddy, DNS, Access, Workers, corte) | 12, 13 |
| §7 Seguridad (enmascarado, AAD, tokens separados) | 3, 4, 5, 12 |
| §8 Pruebas (backend, frontend, smoke) | 1–11, 12 (smoke), 13 |
| §9 Riesgos (orden de corte, cierre diferido, disco, Access) | 4, 13, 14 |
