# Workers opcionales: plan de implementación

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** que un equipo de desarrollo o una instalación propia entregue lo público y el SCORM desde el backend, sin Workers de Cloudflare.

**Architecture:** una ruta pública nueva del backend (`/api/public/files/<clave>`) replica al Worker público y es el destino por defecto de `publicUrl` cuando el portal no tiene «URL pública». El controlador de SCORM de desarrollo pasa a activarse por propiedad, con comprobación de host para el aislamiento. Producción no cambia: sigue con su «URL pública» y sus Workers.

**Tech Stack:** Spring Boot 4.1, Java 21, Spring Security, JUnit 5 + AssertJ + MockMvcTester, Testcontainers (Postgres).

**Spec:** `docs/superpowers/specs/2026-12-08-workers-opcionales-diseno.md`

## Global Constraints

- Todo comentario de código en inglés, formato Natural Docs (`Class:` / `Function:`, `Parameters:` / `Returns:`, sin `@param`); si tocas un archivo con comentarios en español, tradúcelos (`CLAUDE.md`).
- Textos de interfaz, mensajes de error y la memoria Obsidian, en español.
- Patrón de clave pública idéntico al del Worker: `^t/[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}/pub/\d{4}/[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$` (`media-worker/src/public.ts`, `PUBLIC_KEY_PATTERN`).
- Tope público: 32 MiB (`32 * 1024 * 1024`), como `PUBLIC_MAX_BYTES`.
- Cabeceras de un `200` público, como el Worker: `Content-Type` guardado (o `application/octet-stream`), `Content-Length`, `Cache-Control: public, max-age=3600`, `X-Content-Type-Options: nosniff`, `Access-Control-Allow-Origin: *`, `Content-Security-Policy: default-src 'none'; sandbox`.
- Fallo del almacén: `502` con `Cache-Control: no-store`. Almacén sin configurar: `503` con `Cache-Control: no-store`.
- Producción no se toca: ningún valor de `application.yml` cambia de comportamiento con la «URL pública» ya puesta; nada se despliega desde este plan.
- MinIO solo como doble de pruebas; el almacén real es siempre el S3 de un proveedor.
- Suites con `LC_ALL=en_US.UTF-8 TESTCONTAINERS_RYUK_DISABLED=true`; frontend con Node 24 (`source ~/.nvm/nvm.sh && nvm use 24`).
- Se trabaja directo en `main`; un commit por tarea, con el trailer `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`.

## Review Focus

1. **Rutas trucadas en la ruta pública** (`%2e%2e`, `//`, `pub/../prv/`, mayúsculas, barra final): el cortafuegos de Spring puede responder `400` antes del controlador; lo que importa es que nunca sea `200` y que el almacén no se toque. La tarea 1 lo prueba con la lista del Worker.
2. **Spring Security reescribiendo cabeceras:** `HeaderWriterFilter` añade `Cache-Control: no-cache, no-store` y `X-Frame-Options` si la respuesta no los trae. La tarea 1 comprueba el `Cache-Control` final de un `200` y de un `502`.
3. **Host con puerto, mayúsculas o `X-Forwarded-Host`** en el SCORM: la comprobación usa el nombre de host de la petición sin puerto y sin distinguir mayúsculas, y no confía en `X-Forwarded-Host`. La tarea 3 lo prueba.
4. **`publicUrl` con bases con o sin barra final** y con «URL pública» vacía o en blanco: la tarea 2 lo prueba.
5. **Objeto vacío** (0 bytes): `200` con `Content-Length: 0`, como el Worker. La tarea 1 lo prueba.

---

### Task 1: Ruta pública del backend

**Files:**
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/storage/internal/web/PublicFileController.java`
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/auth/internal/security/RateLimitFilter.java` (prefijo nuevo, junto a `CERTIFICATE_VERIFY_PREFIX`)
- Modify: el record `RateLimitProperties` (campo nuevo `@DefaultValue("600") int publicFilesPerMinute`) y `backend/src/main/resources/application.yml` (`public-files-per-minute: 600`, junto a `calendar-feed-per-minute`)
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/storage/internal/web/PublicFileControllerTest.java`

**Interfaces:**
- Consumes: `ObjectStorage.head(String) -> Optional<ObjectMeta>`, `ObjectStorage.read(String) -> InputStream`, `ObjectStorage.MissingObjectException`, `DomainException` con `ErrorCode.STORAGE_NOT_CONFIGURED` (lo lanza `S3Clients` sin almacén).
- Produces: ruta `GET|HEAD /api/public/files/**`; constantes públicas `PublicFileController.PUBLIC_KEY_PATTERN` (`java.util.regex.Pattern`) y `PublicFileController.MAX_BYTES` (`long`).

- [ ] **Step 1: Escribir las pruebas que fallan**

Clase `PublicFileControllerTest extends AbstractIntegrationTest`, con el `InMemoryObjectStorage` del contexto de pruebas (mira cómo lo obtiene `AbstractIntegrationTest`). Clave `PUB = "t/00000000-0000-0000-0000-000000000001/pub/2026/00000000-0000-0000-0000-000000000002"`, ruta `BASE = "/api/public/files/"`.

```java
@Test void servesAPublicObjectWithTheWorkerHeaders()
// put(PUB, "image/png", 100 bytes) → GET BASE+PUB: 200, body == bytes, Content-Type image/png, Content-Length 100,
// Cache-Control "public, max-age=3600", X-Content-Type-Options nosniff, Access-Control-Allow-Origin "*",
// Content-Security-Policy "default-src 'none'; sandbox"

@Test void headReturnsHeadersWithoutBody()          // HEAD: 200, Content-Length 100, body empty
@Test void emptyObjectIsServed()                    // 0 bytes: 200, Content-Length 0
@Test void missingObjectIs404()
@Test void objectOverTheCapIs404()                  // head reports MAX_BYTES + 1 → 404, no read
@Test void storeFailureIs502NoStore()               // read throws RuntimeException → 502, Cache-Control no-store
@Test void storageNotConfiguredIs503NoStore()       // head throws DomainException(STORAGE_NOT_CONFIGURED) → 503, Cache-Control no-store
@Test void postIsNotAllowed()                       // POST → 405

@ParameterizedTest @ValueSource(strings = {
    "t/00000000-0000-0000-0000-000000000001/prv/2026/00000000-0000-0000-0000-000000000002",
    "t/00000000-0000-0000-0000-000000000001/scorm/x/index.html",
    "_platform_healthcheck/x",
    "T/00000000-0000-0000-0000-000000000001/PUB/2026/00000000-0000-0000-0000-000000000002",
    "t/00000000-0000-0000-0000-000000000001/pub/2026/00000000-0000-0000-0000-000000000002/",
    "t/00000000-0000-0000-0000-000000000001/pub/26/00000000-0000-0000-0000-000000000002" })
void anythingButAPublicKeyIs404WithoutTouchingTheStore(String key)
// status 404; the store saw no head and no read (count calls with a spy or a counting wrapper)

@ParameterizedTest @MethodSource("trickedPaths")
void trickedPathsNeverReachTheStore(String path)
// status is 400 or 404 (the firewall may answer first), never 200; no head, no read
```

`trickedPaths` son las rutas trucadas de `media-worker/test/public.test.ts` (líneas 55–59) sobre la base `/api/public/files/`: `PUB + "/../../prv/2026/x"`, `PUB` con `/pub/` sustituido por `/pub/../prv/`, `pub` como `%70ub`, `PUB + "%2e%2e"` y `"/" + PUB` (doble barra).

- [ ] **Step 2: Ejecutar y verlas fallar**

Run: `cd backend && LC_ALL=en_US.UTF-8 TESTCONTAINERS_RYUK_DISABLED=true ./mvnw -q -B test -Dtest=PublicFileControllerTest`
Expected: FAIL (la ruta no existe).

- [ ] **Step 3: Implementar `PublicFileController`**

`@RestController` en `storage/internal/web`, método `void serve(HttpServletRequest, HttpServletResponse)` mapeado a `GET` y `HEAD` de `/api/public/files/**`. Toma la clave del resto de la ruta sin decodificar (como `DevContentController.rawAfter`), la valida con `PUBLIC_KEY_PATTERN` antes de cualquier llamada al almacén, hace `head`, aplica el tope, y en `GET` copia `read` a la respuesta. Escribe las cabeceras de las Global Constraints **antes** del cuerpo, para que `HeaderWriterFilter` no ponga las suyas. `DomainException` con `STORAGE_NOT_CONFIGURED` → `503 no-store`; `MissingObjectException` → `404`; cualquier otro `RuntimeException` → `502 no-store`.

- [ ] **Step 4: Límite de peticiones**

En `RateLimitFilter`, prefijo `PUBLIC_FILES_PREFIX = "/api/public/files/"`, clave de contador `"GET " + PUBLIC_FILES_PREFIX + "*"` para `GET` y `HEAD` (como `CERTIFICATE_VERIFY_*`), con el límite `publicFilesPerMinute`. Añade a la prueba existente de `RateLimitFilter` un caso: la petición 601 de una IP en un minuto da `429`.

- [ ] **Step 5: Ejecutar y verlas pasar**

Run: `cd backend && LC_ALL=en_US.UTF-8 TESTCONTAINERS_RYUK_DISABLED=true ./mvnw -q -B test -Dtest='PublicFileControllerTest,RateLimitFilter*Test'`
Expected: PASS.

- [ ] **Step 6: Commit**

```bash
git add backend/src/main/java/cloud/aulasvirtuales/lms/storage/internal/web/PublicFileController.java backend/src/test/java/cloud/aulasvirtuales/lms/storage/internal/web/PublicFileControllerTest.java backend/src/main/java/cloud/aulasvirtuales/lms/auth/internal/security/RateLimitFilter.java backend/src/main/resources/application.yml
git commit -m "feat(storage): the backend serves public files like the public Worker"
```
(Añade también el archivo de `RateLimitProperties` y la prueba del limitador que hayas tocado.)

---

### Task 2: `publicUrl` cae a la ruta del backend y el entorno local la usa

**Files:**
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/storage/internal/S3ObjectStorage.java` (constructor y `publicUrl`)
- Modify: `backend/src/main/resources/application.yml` (sección `app.storage`)
- Modify: `backend/src/main/resources/application-dev.yml` (valor y comentario de almacenamiento)
- Modify: `infra/compose.dev.yml` (`STORAGE_ORIGINS` por defecto y el comentario de `S3_*`)
- Modify: `infra/.env.example` (variable nueva)
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/storage/internal/S3ObjectStorageTest.java`; ajustar `ObjectStorageContract.java:63`

**Interfaces:**
- Consumes: la ruta de la tarea 1.
- Produces: propiedad `app.storage.public-files-base-url` (variable `PUBLIC_FILES_BASE_URL`); constructor `S3ObjectStorage(S3Clients clients, StorageConfigProvider config, @Value("${app.storage.public-files-base-url}") String publicFilesBaseUrl)`.

- [ ] **Step 1: Escribir las pruebas que fallan**

En `S3ObjectStorageTest`, junto a `publicUrlUsesEffectiveConfigWithoutBuildingS3Clients`:

```java
@Test void publicUrlFallsBackToTheBackendRouteWithoutAPublicBaseUrl()
// StorageProperties with publicBaseUrl "" and endpoint "https://s3.example" →
// new S3ObjectStorage(clients, config, "http://localhost:8080/api/public/files").publicUrl("t/a/pub/2026/b")
//   == "http://localhost:8080/api/public/files/t/a/pub/2026/b"

@Test void publicUrlFallbackIgnoresATrailingSlashAndABlankPublicBaseUrl()
// publicBaseUrl "   " and base "http://localhost:8080/api/public/files/" → same result as above, one slash

@Test void aConfiguredPublicBaseUrlStillWins()
// publicBaseUrl "https://s3.aulasvirtuales.cloud" → "https://s3.aulasvirtuales.cloud/t/a/pub/2026/b"
```

Actualiza las otras llamadas a `new S3ObjectStorage(` del archivo y la de `ObjectStorageContract.java:63` con un tercer argumento (`"http://localhost:8080/api/public/files"`).

- [ ] **Step 2: Ejecutar y verlas fallar**

Run: `cd backend && LC_ALL=en_US.UTF-8 TESTCONTAINERS_RYUK_DISABLED=true ./mvnw -q -B test -Dtest=S3ObjectStorageTest`
Expected: FAIL de compilación (constructor de dos argumentos).

- [ ] **Step 3: Implementar**

- `application.yml`, en `app.storage`: `public-files-base-url: ${PUBLIC_FILES_BASE_URL:${PUBLIC_API_BASE_URL:https://api.${APP_BASE_DOMAIN:aulasvirtuales.cloud}}/api/public/files}`, con un comentario en inglés: base de la ruta pública del backend; solo se usa cuando el portal no tiene «URL pública».
- `publicUrl`: con `publicBaseUrl` en blanco usa `publicFilesBaseUrl`; quita la rama `endpoint/bucket` y la de `amazonaws.com` (ninguna funciona con un bucket privado). Une base y clave con una sola barra.
- `application-dev.yml`: `app.storage.public-files-base-url: ${PUBLIC_FILES_BASE_URL:http://localhost:8080/api/public/files}` y corrige el comentario: sin `S3_PUBLIC_BASE_URL` lo público lo sirve el backend.
- `infra/compose.dev.yml`: `STORAGE_ORIGINS: ${STORAGE_ORIGINS:-http://localhost:8080}` y el comentario de `S3_*` dice que con un bucket de desarrollo lo público sale del backend.
- `infra/.env.example`: `PUBLIC_FILES_BASE_URL=` comentado, con una línea que explica cuándo hace falta (casi nunca: se deriva de `PUBLIC_API_BASE_URL`).

- [ ] **Step 4: Ejecutar y verlas pasar**

Run: `cd backend && LC_ALL=en_US.UTF-8 TESTCONTAINERS_RYUK_DISABLED=true ./mvnw -q -B test -Dtest='S3ObjectStorageTest,PlatformStorageControllerTest,StorageConfigProviderTest'`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add backend/src/main/java/cloud/aulasvirtuales/lms/storage/internal/S3ObjectStorage.java backend/src/main/resources/application.yml backend/src/main/resources/application-dev.yml infra/compose.dev.yml infra/.env.example backend/src/test/java/cloud/aulasvirtuales/lms/storage/internal/S3ObjectStorageTest.java backend/src/test/java/cloud/aulasvirtuales/lms/storage/internal/ObjectStorageContract.java
git commit -m "feat(storage): without a public base URL, public files come from the backend"
```

---

### Task 3: SCORM por el backend activado por propiedad, con comprobación de host

**Files:**
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/scorm/internal/web/DevContentController.java` (activación, comprobación de host; traducir sus comentarios al inglés)
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/auth/internal/SecurityConfig.java` (las dos decisiones por perfil, líneas ~49 y ~111)
- Modify: `backend/src/main/resources/application.yml`, `application-dev.yml`, `backend/src/test/resources/application-test.yml`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/scorm/internal/BackendDeliveryGuard.java` (comprobación al arrancar)
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/scorm/internal/web/DevContentControllerTest.java`; `backend/src/test/java/cloud/aulasvirtuales/lms/scorm/internal/BackendDeliveryGuardTest.java`

**Interfaces:**
- Consumes: `ScormProperties.contentBaseUrl()`, `app.billing.public-api-base-url`.
- Produces: propiedad `app.scorm.backend-delivery` (variable `SCORM_BACKEND_DELIVERY`; boolean, por defecto `false`; `true` en `application-dev.yml` y `application-test.yml`).

Ruling: la ruta sigue siendo `/api/dev/scorm` y la clase conserva su nombre. Renombrarlas cambia `SCORM_CONTENT_BASE_URL` de quien ya lo tenga puesto y no aporta nada; el spec deja los nombres al constructor.

- [ ] **Step 1: Escribir las pruebas que fallan**

En `DevContentControllerTest`, sustituye `devRouteOnlyExistsInDevAndTestProfiles` por:

```java
@Test void routeExistsOnlyWithBackendDelivery()
// DevContentController carries @ConditionalOnProperty(name = "app.scorm.backend-delivery", havingValue = "true")
// and no @Profile

@Test void aRequestForAnotherHostIs404()
// valid token and file, request Host "api.example.com" (content-base-url host is "localhost") → 404, store not read

@Test void hostCheckIgnoresPortAndCase()
// Host "LOCALHOST:8080" → 200 for the same file

@Test void forwardedHostIsNotTrusted()
// Host "api.example.com" + X-Forwarded-Host "localhost" → 404
```

`BackendDeliveryGuardTest` (prueba unitaria, sin contexto):

```java
@Test void outsideDevAContentHostEqualToTheApiHostFailsStartup()
// backendDelivery true, profiles none, content "https://api.example.com/api/dev/scorm", api "https://api.example.com"
// → IllegalStateException whose message names app.scorm.content-base-url

@Test void outsideDevAMissingContentBaseUrlFailsStartup()     // content "" → IllegalStateException
@Test void outsideDevADistinctContentHostStarts()            // content "https://contenido.example.com/api/dev/scorm" → no exception
@Test void devAndTestSkipTheCheck()                          // profile "dev", same host → no exception
@Test void disabledDeliverySkipsTheCheck()                   // backendDelivery false → no exception
```

- [ ] **Step 2: Ejecutar y verlas fallar**

Run: `cd backend && LC_ALL=en_US.UTF-8 TESTCONTAINERS_RYUK_DISABLED=true ./mvnw -q -B test -Dtest='DevContentControllerTest,BackendDeliveryGuardTest'`
Expected: FAIL.

- [ ] **Step 3: Implementar**

- `DevContentController`: `@ConditionalOnProperty(name = "app.scorm.backend-delivery", havingValue = "true")` en lugar de `@Profile`. Antes de `authorize`, en `player` y en `file`: si `request.getServerName()` no es igual (sin mayúsculas) al host de `URI.create(props.contentBaseUrl())`, responde `404`. `getServerName()` viene de la cabecera `Host`; no se lee `X-Forwarded-Host`.
- `SecurityConfig`: las dos condiciones `env.matchesProfiles("dev", "test")` pasan a `env.getProperty("app.scorm.backend-delivery", Boolean.class, false)`. El comentario explica que la ruta existe cuando el backend entrega el SCORM.
- `BackendDeliveryGuard`: componente cuyo constructor llama a un método estático `check(boolean backendDelivery, boolean devOrTest, String contentBaseUrl, String publicApiBaseUrl)` (así se prueba sin contexto). Fuera de `dev` y `test`, con la entrega encendida, el host de `app.scorm.content-base-url` debe existir y ser distinto del host de `app.billing.public-api-base-url`. Mensaje de error en inglés, nombrando las dos propiedades.
- `application.yml`: `backend-delivery: ${SCORM_BACKEND_DELIVERY:false}` en `app.scorm`, con un comentario en inglés (para instalaciones sin el Worker de SCORM; exige un host de contenido propio). `application-dev.yml` y `application-test.yml`: `backend-delivery: true`.

- [ ] **Step 4: Ejecutar y verlas pasar, con la suite de SCORM y la de seguridad**

Run: `cd backend && LC_ALL=en_US.UTF-8 TESTCONTAINERS_RYUK_DISABLED=true ./mvnw -q -B test -Dtest='*Scorm*Test,DevContentControllerTest,BackendDeliveryGuardTest,LaunchControllerTest,TrackControllerTest,*Security*Test'`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add backend/src/main/java/cloud/aulasvirtuales/lms/scorm backend/src/main/java/cloud/aulasvirtuales/lms/auth/internal/SecurityConfig.java backend/src/main/resources/application.yml backend/src/main/resources/application-dev.yml backend/src/test/resources/application-test.yml backend/src/test/java/cloud/aulasvirtuales/lms/scorm
git commit -m "feat(scorm): the backend can deliver SCORM content outside dev, only on its own host"
```

---

### Task 4: Runbook, desarrollo y memoria

**Files:**
- Modify: `docs/deploy.md` (sección nueva al final: «60. Sin Workers: lo público y el SCORM por el backend»)
- Modify: el `README` de desarrollo que explica `make up` (búscalo con `grep -rl "make up" README.md infra/README.md docs/`)
- Create: `memory/decisions/0151-workers-opcionales.md`
- Modify: `memory/context/estado-actual.md`, `memory/knowledge/aprendizajes.md` (si algo de lo aprendido lo merece), `CHANGELOG.md` («Sin publicar»)

**Interfaces:**
- Consumes: los nombres de las tareas 1–3 (`/api/public/files/`, `app.storage.public-files-base-url`, `PUBLIC_FILES_BASE_URL`, `app.scorm.backend-delivery`, `SCORM_BACKEND_DELIVERY`).

- [ ] **Step 1: Runbook §60**

Contenido: cuándo usar cada modo (producción con Workers; local e instalación propia sin ellos); qué valores pone cada uno («URL pública» vacía o `https://api.<dominio>/api/public/files`; `STORAGE_ORIGINS` con el origen de la API; `SCORM_BACKEND_DELIVERY=true` y `SCORM_CONTENT_BASE_URL=https://contenido.<dominio>/api/dev/scorm`); el bloque de Caddy de ejemplo para `contenido.{$APP_BASE_DOMAIN}` hacia `app_upstream`, solo `/api/dev/scorm/*`, y `respond 404` para todo lo demás (no se añade al `Caddyfile.api` de producción); la regla de caché de Cloudflare necesaria si algún día lo público sale del backend detrás de Cloudflare (`/api/public/files/*`, «Eligible for cache»); y cómo volver a los Workers (poner de nuevo la «URL pública» y `SCORM_CONTENT_BASE_URL` del Worker).

- [ ] **Step 2: README de desarrollo**

Una sección corta: con `make up` y un bucket de desarrollo en el portal, logos, SCORM y vídeo funcionan sin Workers; sin bucket, las subidas siguen respondiendo `STORAGE_NOT_CONFIGURED`.

- [ ] **Step 3: Memoria**

ADR `0151-workers-opcionales.md` con las properties `tipo: decision`, `estado: aceptada`, `fecha: 2026-12-08`, `tags`; enlaza [[0150-almacenamiento-independiente-del-proveedor]] y el spec. Callout nuevo en `estado-actual.md`. Línea en `CHANGELOG.md`, sección «Sin publicar», por módulo (backend, infra).

- [ ] **Step 4: Comprobación completa**

Run: `make check`
Expected: PASS (backend, frontend, Workers).

- [ ] **Step 5: Prueba local con un bucket real (spec §6, e2e)**

La CI no tiene bucket, así que esto es manual: con `make up`, el bucket de prueba de OVH en el portal («URL pública» vacía) y un logo subido en una institución, la página muestra el logo y su URL empieza por `http://localhost:8080/api/public/files/`. Anota el resultado en `estado-actual.md`; si no hay credenciales a mano, dilo en lugar de darlo por hecho.

- [ ] **Step 6: Commit y push**

```bash
git add docs/deploy.md memory CHANGELOG.md
git add <el README que tocaste>
git commit -m "docs: runbook and memory for optional Workers"
git push origin main
```
