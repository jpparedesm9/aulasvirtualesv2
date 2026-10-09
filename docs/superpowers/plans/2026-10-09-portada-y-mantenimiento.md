# Portada editable y modo mantenimiento — plan de implementación

> **Para agentes:** SUB-SKILL OBLIGATORIO: usar superpowers:subagent-driven-development (recomendado) o superpowers:executing-plans para ejecutar este plan tarea por tarea. Los pasos usan casillas `- [ ]`.

**Objetivo:** que el administrador de cada institución edite su página principal con un editor de bloques sin código (borrador, vista previa, publicar, historial) que sustituye al login como puerta de entrada de los visitantes, y que pueda poner la institución en mantenimiento con mensaje propio.

**Arquitectura:** módulo Modulith nuevo `site` (tablas `site_home`, `site_home_revision`, `site_maintenance`, V14) con contenido JSON tipado y validado en el servidor; endpoints públicos `/api/public/site/{home,maintenance}`; un filtro de servlet responde 503 a la API en mantenimiento. En el frontend, un `SiteRenderer` único pinta la portada pública y la vista previa del editor; la ruta `/` pasa a un grupo propio que decide entre portada (sin sesión) y panel (con sesión); el mantenimiento se resuelve en `requireSession`, sin tocar el proxy salvo quitar `/` de las rutas protegidas.

**Stack:** Spring Boot 4 + Modulith + Flyway + Postgres RLS; Next.js 16 + React 19 + next-intl + TanStack Query + zod + Tailwind v4 (tokens v2); Vitest + axe; Playwright.

**Spec:** `docs/superpowers/specs/2026-10-09-portada-editable-y-mantenimiento-diseno.md` (ajustada tras explorar el código: mantenimiento en `/api/public/site/maintenance`, portada por defecto dibujada por el frontend, cursos destacados elegidos a mano). Contexto: `memory/00-index.md`, `memory/context/estado-actual.md`, ADR-0016/0019 (temas), 0025 (archivos solo en S3), 0029 (sin `loading.tsx`).

## Global Constraints

- Rama `claude/sharp-clarke-e8vh63`; **una tarea = un commit** en español con prefijo (`feat:`, `test:`, `docs:`) y los trailers `Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>` y `Claude-Session: https://claude.ai/code/session_01CAeY1W7gyVpVPG4zaxW5V9`. **No desplegar a producción.** Sin secretos reales en repo, tests ni logs.
- TDD estricto: ver fallar el test, implementar, ver pasar. No editar migraciones aplicadas (la última es V13; esta es **V14**).
- Toda tabla nueva con `tenant_id` lleva RLS forzada + política `tenant_isolation` y entra en `RlsInvariantTest.EXPECTED`; además en un `BackupContributor` o en la lista de excluidas de `BackupFlowTest.everyTenantTableIsEitherBackedUpOrExplicitlyExcluded`.
- Límites de contenido (copiados de la spec): máx. **40 bloques**, **2.000** caracteres por texto, **200 KB** por documento, ids de bloque únicos, tipos de lista cerrada, URLs solo `https:` o ruta relativa interna que empiece por `/` (nunca `//`), imágenes con `assetId` de propósito `SITE_IMAGE` y texto alternativo obligatorio (o `decorative: true`), JPEG/PNG/WebP/AVIF ≤ **5 MB**, historial **20** revisiones, autoguardado a **1,5 s**, caché de estado de mantenimiento **5 s**, `Retry-After` por defecto **300** s, 12 cursos destacados como máximo.
- Capacidades nuevas: `tenant:site:manage`, `tenant:maintenance:manage`, `tenant:maintenance:bypass` (el rol `admin` las recibe porque `DefaultRoles` usa `Capabilities.ALL`; V14 hace el *backfill* a las instituciones existentes como V9).
- Auditoría: `site.home.publish`, `site.home.restore`, `site.maintenance.update`, `site.maintenance.platform_hold` (`PlatformSettings.recordAudit(actor, action, key, detail)`); cambios de la institución se auditan con el mismo mecanismo y el usuario actual.
- Frontend (reglas del repo): sin `hex`/`px` en `className`, componentes de `src/components/ui`, `motion-reduce:`, sin `loading.tsx` (hay un test que lo impide), sin `node:fs` en `src`, mensajes **es y en con las mismas claves** (test de paridad), toda export en mayúscula de `ui` con entrada en `src/design/registry.tsx`, presupuesto **300 KB gzip por ruta** (`node scripts/check-bundle.mjs`; hoy el máximo es 289 KB). El editor va en un chunk diferido (patrón `lazy.tsx`).
- Comandos (Node 22 vía `npx`, Postgres local): backend `cd backend && ./mvnw -q -Dtest=<Clase> -Dtest.external-db=jdbc:postgresql://localhost:5432/aulas test`; frontend `cd frontend && npx vitest run <ruta>`, `npx eslint .`, `npx tsc --noEmit`, `npx next build && node scripts/check-bundle.mjs`. Si Postgres no corre, arrancarlo y reiniciar la base `aulas` limpia antes de cada ejecución completa.
- Protocolo por tarea: leer los archivos que se modifican, escribir el test y verlo fallar, implementar lo mínimo, ver pasar el test de la tarea **y** la suite del módulo tocado, `git add` explícito (nunca `-A`), commit.

## Review Focus

Entradas que la spec implica pero ninguna tarea de arquitectura cubre por sí sola; cada una tiene su test en la tarea indicada.

1. **Enlace o imagen hostil** (`javascript:`, `data:`, `//evil.example`, `https://` sin host) en un botón, enlace Markdown o vídeo → se rechaza con 422 al guardar y, aunque llegara a la BD, el renderizador no lo emite como `href` (Tareas 2 y 9).
2. **Dos administradores editando a la vez** → el segundo guardado da 409 `VERSION_CONFLICT`; el editor ofrece recargar o sobrescribir, nunca pisa en silencio (Tareas 3 y 16).
3. **Ventana de mantenimiento incoherente**: `endsAt` ≤ `startsAt` → 422; ventana ya vencida → la institución no está en mantenimiento aunque `enabled` siga activo; sin fin → `Retry-After: 300` (Tarea 5).
4. **Bucle de sesión en mantenimiento**: `/api/auth/login`, `refresh`, `logout` y `/api/public/**` no se bloquean; un alumno con el access vencido se refresca y ve la pantalla, no un 503 ni un bucle al login (Tareas 6 y 11).
5. **Curso destacado borrado, oculto o de otra institución**, o `assetId` de otra institución en el contenido → se omite sin error en la portada pública y se rechaza el asset ajeno al guardar (Tareas 3 y 4).

---

## Mapa de archivos

Backend (paquete `cloud.aulasvirtuales.lms.site`; el paquete raíz solo expone interfaces y DTOs públicos):
- `site/SiteHome.java` (interfaz pública), `site/SiteMaintenanceState.java` (record), `site/package-info.java`.
- `site/internal/domain/{SiteHomeEntity,SiteHomeRevision,SiteMaintenanceEntity}.java`, `site/internal/repo/*Repository.java`.
- `site/internal/content/{SiteContentValidator,SiteContent,SiteBlockTypes}.java` — esquema y reglas (puro, sin Spring).
- `site/internal/{HomeService,MaintenanceService,MaintenanceFilter,SiteBackupContributor}.java`.
- `site/internal/web/{SiteAdminController,SitePublicController,SiteMaintenanceController,PlatformMaintenanceController,SiteDtos}.java`.
- `db/migration/V14__site_home_maintenance.sql`.

Frontend:
- `src/lib/site/{schema.ts,types.ts,markdown.tsx,safe-url.ts,default-home.ts,templates.ts,server.ts,client.ts}`.
- `src/components/site/{site-renderer.tsx,blocks/*.tsx,public-home.tsx,maintenance-screen.tsx,maintenance-banner.tsx}`.
- `src/components/app/tenant-frame.tsx` (marco del tenant compartido).
- `src/app/tenant/(home)/{layout.tsx,page.tsx}` (nuevo) y `(app)/page.tsx` → se mueve a `(home)`.
- `src/app/tenant/(app)/admin/site/*` (editor), `…/admin/maintenance/*`, `src/app/platform/console/tenants/[id]/tenant-maintenance-card.tsx`.

---

## Parte A — Backend

### Task 1: Migración V14, capacidades, módulo `site`, respaldo e invariante de RLS

**Files:**
- Create: `backend/src/main/resources/db/migration/V14__site_home_maintenance.sql`, `site/package-info.java`, `site/internal/domain/{SiteHomeEntity,SiteHomeRevision,SiteMaintenanceEntity}.java`, `site/internal/repo/{SiteHomeRepository,SiteHomeRevisionRepository,SiteMaintenanceRepository}.java`, `site/internal/SiteBackupContributor.java`
- Modify: `access/Capabilities.java`, `storage/AssetPurpose.java`, `storage/internal/AssetTypePolicy.java`, `storage/internal/web/AssetController.java` (los assets `SITE_IMAGE` no se piden por el endpoint genérico), `test/.../RlsInvariantTest.java` (`EXPECTED`), `test/.../backup/internal/BackupFlowTest.java` (excluidas)
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/site/SiteSchemaTest.java`

**Interfaces:**
- Produces: constantes `Capabilities.TENANT_SITE_MANAGE`, `TENANT_MAINTENANCE_MANAGE`, `TENANT_MAINTENANCE_BYPASS` (y en `ALL`); `AssetPurpose.SITE_IMAGE`; entidades JPA con `@TenantId`; repos `SiteHomeRepository extends JpaRepository<SiteHomeEntity, UUID>` (id = tenant_id), `SiteHomeRevisionRepository` (`List<…> findByOrderByVersionDesc()`), `SiteMaintenanceRepository` (id = tenant_id).

- [ ] **Step 1: Test que falla** — `SiteSchemaTest` (extiende `AbstractIntegrationTest`): (a) `capability` contiene las tres capacidades nuevas; (b) un tenant recién aprovisionado (`TestFixtures.provision`) tiene las tres en `capabilitiesOf(admin)`; (c) con RLS, insertar en `site_home` con otro `tenant_id` falla; (d) `asset_purpose_check` acepta `SITE_IMAGE`. Añadir `site_home`, `site_home_revision`, `site_maintenance` a `RlsInvariantTest.EXPECTED` y `site_home_revision`, `site_maintenance` a la lista `excluded` de `BackupFlowTest` con comentario («historial» y «el mantenimiento no se restaura»).
- [ ] **Step 2: Verlo fallar** — `./mvnw -q -Dtest='SiteSchemaTest,RlsInvariantTest,BackupFlowTest' …` → FAIL (tablas y capacidades inexistentes).
- [ ] **Step 3: V14** — tablas de la spec §3 con `tenant_id` PK/FK a `tenant(id) ON DELETE CASCADE`, RLS forzada + `tenant_isolation`; `site_home(tenant_id PK, draft jsonb NOT NULL, published jsonb, draft_version int NOT NULL DEFAULT 1, published_version int NOT NULL DEFAULT 0, show_to_signed_in boolean NOT NULL DEFAULT false, published_at, published_by, updated_at, updated_by)`; `site_home_revision(id uuid PK, tenant_id, version int, content jsonb, note text, created_at, created_by)` con índice `(tenant_id, version DESC)`; `site_maintenance(tenant_id PK, enabled boolean, title jsonb, message jsonb, starts_at, ends_at, show_ends_at boolean, platform_hold boolean NOT NULL DEFAULT false, platform_hold_message text, updated_at, updated_by)` con `CHECK (ends_at IS NULL OR starts_at IS NULL OR ends_at > starts_at)`; ampliar `asset_purpose_check` con `'SITE_IMAGE'`; `INSERT INTO capability` de las tres (componente `site`, riesgos 1/2/2) y bloque `DO $$` de *backfill* igual al de V9 (fijar `app.tenant_id` por vuelta; dar las tres al rol `archetype='MANAGER'` en el nodo de nivel 10).
- [ ] **Step 4: Código** — constantes en `Capabilities` (y en `ALL`), `AssetPurpose.SITE_IMAGE`, `AssetTypePolicy`: para `SITE_IMAGE` solo JPEG/PNG/WebP/AVIF ≤ 5 MB; `AssetController` rechaza `SITE_IMAGE` en el endpoint genérico (igual que el material); entidades/repos; `SiteBackupContributor` (`getOrder()` = 50) con `BackupTable.of("site_home", "t.tenant_id")`.
- [ ] **Step 5: Verlo pasar** — mismas clases + `ModulithStructureTest`/test de verificación de módulos que ya exista (`grep -rl "ApplicationModules" backend/src/test`) → PASS.
- [ ] **Step 6: Commit** — `feat(site): migración V14, capacidades y módulo site`.

### Task 2: Esquema y validador del contenido de la portada

**Files:**
- Create: `site/internal/content/{SiteContentValidator,SiteContent,SiteBlockTypes}.java`
- Test: `site/internal/content/SiteContentValidatorTest.java` (JUnit puro, sin Spring)

**Interfaces:**
- Produces: `SiteContentValidator(Set<String> locales, String defaultLocale)` con `ValidatedContent validate(JsonNode doc)` que lanza `DomainException(ErrorCode.VALIDATION, "<ruta>: <motivo>")`; `record ValidatedContent(JsonNode doc, Set<UUID> assetIds, Set<UUID> courseIds)` (los ids que el servicio debe comprobar); `SiteBlockTypes.ALL = hero, richText, image, features, featuredCourses, announcement, faq, cta, video, loginCard, footer, spacer`.

- [ ] **Step 1: Tests que fallan** (un método por regla, con las constantes de los Global Constraints): documento válido mínimo pasa; `schemaVersion != 1` → error; 41 bloques → error; documento > 200 KB → error; texto de 2.001 caracteres → error; tipo desconocido → error; id de bloque duplicado → error; texto traducible sin el idioma por defecto → error; idioma no soportado en un mapa → error; **URLs hostiles** (`javascript:alert(1)`, `data:text/html,x`, `//evil.example`, `https://`, `HTTP://x` con mayúsculas se normaliza o se rechaza de forma explícita) en `hero.primaryButton.href`, `cta`, `footer.links[]`, enlaces dentro de Markdown de `richText`, `announcement.link` → error; ruta relativa `/courses` y `https://ejemplo.org/a` → ok; imagen sin `alt` y sin `decorative` → error; `features` con 1 o 5 columnas → error; `faq` con 0 pares → error; `featuredCourses` con 0 o 13 `courseIds` o ids no UUID → error; `video` con `kind: youtube` e id que no cumple `^[A-Za-z0-9_-]{11}$` → error; propiedades desconocidas dentro de `props` → error (lista cerrada); se devuelven `assetIds` y `courseIds` recolectados.
- [ ] **Step 2: Verlo fallar** — `./mvnw -q -Dtest=SiteContentValidatorTest …` → FAIL (clase inexistente).
- [ ] **Step 3: Implementar** `SiteContentValidator` recorriendo el `JsonNode` con una tabla `SiteBlockTypes` → especificación de propiedades (nombre, tipo: `text | markdown | url | asset | enum | int | list`, obligatoria, límites). El Markdown se valida con un escáner de enlaces `[texto](url)` que aplica la misma regla de URL; no se interpreta HTML (las `<` se toleran como texto pero el frontend las escapa).
- [ ] **Step 4: Verlo pasar** → PASS.
- [ ] **Step 5: Commit** — `feat(site): validador del contenido de la portada`.

### Task 3: Borrador, publicación, historial y portada pública

**Files:**
- Create: `site/SiteHome.java`, `site/internal/HomeService.java`, `site/internal/web/{SiteAdminController,SitePublicController,SiteDtos}.java`
- Modify: `shared/error/ErrorCode.java` (+`VERSION_CONFLICT`: `HttpStatus.CONFLICT`, `error.site.version-conflict`), `messages.properties` y `messages_en.properties`
- Test: `site/SiteHomeFlowTest.java` (usa `TestFixtures.provision` + `TenantApi`; `InMemoryObjectStorage`)

**Interfaces:**
- Consumes: `SiteContentValidator` (Tarea 2), `Courses.findAll`, `Assets.findAll/publicUrl`, `TenantLookup`.
- Produces (REST, JSON):
  - `GET /api/tenant/site/home` → `{ draft, draftVersion, publishedVersion, publishedAt, dirty, showToSignedIn }` (`tenant:site:manage`); sin fila se crea el borrador vacío `{schemaVersion:1,blocks:[]}`.
  - `PUT /api/tenant/site/home/draft` body `{ expectedVersion:int, content }` → 200 `{ draftVersion }`; 409 `VERSION_CONFLICT` si `expectedVersion != draft_version`; el contenido pasa por el validador **y** `assetIds` deben ser assets `SITE_IMAGE` `READY` de la institución y `courseIds` existentes (si no, 422).
  - `POST /api/tenant/site/home/publish` body `{ note? }` → publica el borrador **validando de nuevo** (idioma por defecto obligatorio), crea revisión, poda a 20, `published_version = draft_version`, la invalidación de la caché del BFF la dispara el cliente con `revalidateSite()` (Tareas 16 y 17), audita `site.home.publish`.
  - `GET /api/tenant/site/home/revisions` → `[ {id, version, note, createdAt, createdBy} ]`; `GET …/revisions/{id}` → `{ content }`; `POST …/revisions/{id}/restore` → copia al **borrador** (sube `draft_version`) y audita `site.home.restore`.
  - `PUT /api/tenant/site/home/settings` body `{ showToSignedIn:boolean }`.
  - `POST /api/tenant/site/home/discard` → el borrador vuelve a lo publicado (o vacío).
  - Pública: `GET /api/public/site/home` → `{ content|null, version, showToSignedIn, assets:{<assetId>:<url>}, courses:[{id,fullName,summary}] }` con `Cache-Control: public, max-age=30`; `courses` solo los de `featuredCourses` del **publicado** que existan y `visible`; `assets` solo los referenciados.

- [ ] **Step 1: Tests que fallan** (`SiteHomeFlowTest`): sin fila, GET devuelve borrador vacío y la pública `content:null`; guardar y leer el borrador; **conflicto**: dos `PUT` con la misma `expectedVersion` → el segundo 409 (Review Focus 2); guardar contenido inválido → 422; publicar y leer la pública (sin autenticación, por host); publicar 22 veces deja 20 revisiones y conserva las más nuevas; restaurar una revisión deja el borrador con ese contenido y `dirty=true` sin tocar lo publicado; `discard`; un usuario sin `tenant:site:manage` → 403 en todos los de `/api/tenant/site/**`; un curso borrado u oculto no aparece en `courses` y no rompe (Review Focus 5); la pública de otra institución no ve datos de ésta (RLS); auditoría registrada.
- [ ] **Step 2: Verlo fallar** → FAIL.
- [ ] **Step 3: Implementar** `HomeService` (transaccional; bloqueo `PESSIMISTIC_WRITE` de la fila `site_home` al guardar/publicar; sin llamadas de red dentro de la transacción), controladores con `@PreAuthorize("@perm.has('tenant:site:manage')")`, DTOs en `SiteDtos`. La caché del BFF no es del backend: el backend solo responde.
- [ ] **Step 4: Verlo pasar** + `ModulithStructureTest` → PASS.
- [ ] **Step 5: Commit** — `feat(site): borrador, publicación, historial y portada pública`.

### Task 4: Imágenes de la portada

**Files:**
- Modify: `site/internal/web/SiteAdminController.java`, `site/internal/HomeService.java`
- Test: `site/SiteImageFlowTest.java`

**Interfaces:**
- Consumes: `Assets.requestUpload(UploadRequest, UUID)`, `Assets.complete`.
- Produces: `POST /api/tenant/site/images` body `{filename, contentType, sizeBytes}` → `UploadTicket` (propósito `SITE_IMAGE`, visibilidad `PUBLIC`, 201); `POST /api/tenant/site/images/{assetId}/complete` → `AssetView` (rechaza assets que no sean `SITE_IMAGE`).

- [ ] **Step 1: Tests que fallan:** ticket con `image/png` ok, con `application/pdf` → 422, con 6 MB → 422; `complete` de un asset de otro propósito → 422; un `assetId` de **otra institución** o `PENDING` en el contenido del borrador → 422 al guardar (Review Focus 5); la pública devuelve la URL pública solo de los assets referenciados y `READY`.
- [ ] **Step 2: Verlo fallar** → FAIL. **Step 3: Implementar** reutilizando `Assets` (sin duplicar la política de tipos). **Step 4:** PASS. **Step 5: Commit** — `feat(site): subida de imágenes de la portada`.

### Task 5: Modo mantenimiento (servicio, ajustes, retención de plataforma)

**Files:**
- Create: `site/SiteMaintenanceState.java`, `site/internal/MaintenanceService.java`, `site/internal/web/{SiteMaintenanceController,PlatformMaintenanceController}.java`
- Test: `site/MaintenanceFlowTest.java`

**Interfaces:**
- Produces: `record SiteMaintenanceState(boolean active, String title, String message, Instant endsAt, boolean showEndsAt)`; `MaintenanceService.state(UUID tenantId, Instant now)` (puro, con `Clock`), `stateCached(UUID tenantId)` (caché en memoria 5 s, `invalidate(UUID)` al escribir).
- REST: `GET|PUT /api/tenant/site/maintenance` (`tenant:maintenance:manage`) con `{enabled, title:{es,en}, message:{es,en}, startsAt|null, endsAt|null, showEndsAt, platformHold:boolean(solo lectura), platformHoldMessage}`; el `PUT` valida `endsAt > startsAt` (422), textos ≤ 2.000 caracteres y el Markdown con las reglas de URL de la Tarea 2; **si `platformHold` está activo y el PUT intenta `enabled=false`, se acepta el cambio de los textos pero la institución sigue en mantenimiento** (la respuesta lo indica) — nunca 5xx. `GET /api/public/site/maintenance` → `{active,title,message,endsAt|null}` resueltos según `Accept-Language` con respaldo al idioma por defecto. `GET|PUT /api/platform/tenants/{id}/maintenance` (patrón de `PlatformQuotaController.video-provider`, `TenantContext.runAs`) con `{hold:boolean, message}` auditado `site.maintenance.platform_hold`.
- Regla de estado: `active = platformHold || (enabled && (startsAt==null || now>=startsAt) && (endsAt==null || now<endsAt))`.

- [ ] **Step 1: Tests que fallan:** tabla de casos de `state` con reloj fijo (apagado; encendido sin ventana; antes de `startsAt`; dentro; **después de `endsAt` → inactivo aunque `enabled`** — Review Focus 3; solo `endsAt`; `platformHold` solo); `endsAt <= startsAt` → 422; el idioma del mensaje (es/en) y el respaldo; la caché devuelve el valor viejo hasta `invalidate` (el `PUT` invalida); un administrador de plataforma activa la retención, el de la institución no puede apagarla; permisos (403 sin `tenant:maintenance:manage`; los endpoints de plataforma exigen `PLATFORM_ADMIN`); auditoría.
- [ ] **Step 2: Verlo fallar** → FAIL. **Step 3: Implementar.** **Step 4:** PASS. **Step 5: Commit** — `feat(site): modo mantenimiento por institución`.

### Task 6: Filtro 503 de la API en mantenimiento

**Files:**
- Create: `site/internal/MaintenanceFilter.java`
- Modify: `shared/error/ErrorCode.java` (+`MAINTENANCE`: `HttpStatus.SERVICE_UNAVAILABLE`, `error.maintenance`), mensajes es/en
- Test: `site/MaintenanceFilterTest.java` (integración con `ProbeController`/endpoints reales)

**Interfaces:**
- Consumes: `MaintenanceService.stateCached`, `Permissions.has(userId, "tenant:maintenance:bypass")`, `AuthenticatedPrincipal.find()`, `TenantContext.current()`.
- Produces: `OncePerRequestFilter` registrado con `FilterRegistrationBean` en un orden **posterior** a la cadena de Spring Security y a `TenantContextFilter` (el test fija esa propiedad: el filtro ve principal y tenant). Para tenants en mantenimiento responde `503` `application/problem+json` (mismo formato que `ProblemAuthHandlers`, con `code: MAINTENANCE`, título/detalle localizados) y `Retry-After` = segundos hasta `endsAt` (mínimo 1) o 300. **Exentos:** `/api/public/**`, `/api/auth/**`, `/actuator/**`, `/.well-known/**`, `/internal/**`, `/api/webhooks/**`, sesiones `PLATFORM`, principals con `bypass`. No hay principal ni tenant → no actúa.

- [ ] **Step 1: Tests que fallan:** institución activa → `GET /api/tenant/me/courses` con un alumno responde 503 + `Retry-After` + `code=MAINTENANCE`; el mismo endpoint con el administrador (tiene `bypass`) responde 200; `/api/public/tenant`, `/api/public/site/maintenance`, `POST /api/auth/login`, `POST /api/auth/refresh` y `POST /api/auth/logout` responden con normalidad en mantenimiento (Review Focus 4); `/api/auth/me` de un alumno **funciona** (el frontend lo necesita para saber que no tiene `bypass`; añadirlo a exentos explícitamente y probarlo); otra institución no afectada; con `platformHold`; al apagar, la siguiente petición pasa tras `invalidate`; un token de plataforma pasa.
- [ ] **Step 2: Verlo fallar** → FAIL. **Step 3: Implementar** (decidir el orden con un test que lo demuestre, no por suposición). **Step 4:** PASS + suites `AuthFlowTest` y `RateLimit*` (no deben cambiar). **Step 5: Commit** — `feat(site): el modo mantenimiento responde 503 a la API`.

### Task 7: Pruebas de respaldo/restauración y de aislamiento

**Files:**
- Modify/Test: `backup/internal/BackupFlowTest.java` (un método nuevo), `site/SiteIsolationTest.java`

- [ ] **Step 1: Tests que fallan:** respaldar una institución con portada publicada, restaurar sobre una institución a la que se le activó el mantenimiento **después** → la portada vuelve a su contenido y el mantenimiento **sigue como estaba** (no se restaura); `site_home` aparece en el manifiesto; con `assetId` de imagen la restauración conserva la referencia válida.
- [ ] **Step 2–4:** verlos fallar, ajustar lo mínimo (p. ej. orden del contributor o columnas) y verlos pasar. **Step 5: Commit** — `test(site): respaldo y aislamiento de la portada`.

---

## Parte B — Frontend: modelo y renderizado

### Task 8: Esquema zod, tipos, URL segura y Markdown

**Files:**
- Create: `src/lib/site/{schema.ts,types.ts,safe-url.ts,markdown.tsx}` y sus `*.test.ts(x)`

**Interfaces:**
- Produces: `siteContentSchema` (zod 4) con las mismas reglas y límites que el validador del backend; `type SiteContent`, `SiteBlock` (unión discriminada por `type`); `safeHref(url: string): string | null` (solo `https:`/ruta que empieza por `/` y no `//`); `localized(value: Record<string,string>|undefined, locale: string, fallback: string): string`; `<Markdown source locale />` que renderiza un subconjunto (párrafos, **negrita**, *cursiva*, listas `-`, enlaces `[t](u)`) como elementos React **sin `dangerouslySetInnerHTML`**, descartando los enlaces cuyo `safeHref` es `null` (se muestra solo el texto).

- [ ] **Step 1: Tests que fallan:** `safeHref` con `javascript:`, `data:`, `//x`, `https://`, `/ok`, `https://a.b/c` (Review Focus 1); el schema rechaza/acepta los mismos casos que `SiteContentValidatorTest` (fixtures JSON compartidas en `src/lib/site/fixtures/` y copiadas en `backend/src/test/resources/site/` para evitar divergencias — el backend las usa en un test parametrizado, añadirlo a la Tarea 2 si no está); `Markdown` convierte `<script>` en texto escapado, no emite `href` hostil, soporta lista y negrita.
- [ ] **Step 2–4:** fallar, implementar, pasar. **Step 5: Commit** — `feat(site): esquema, URL segura y Markdown del contenido`.

### Task 9: Bloques y `SiteRenderer`

**Files:**
- Create: `src/components/site/blocks/{hero,rich-text,image,features,announcement,cta,spacer,footer}.tsx`, `src/components/site/site-renderer.tsx`, tests `*.test.tsx`
- Modify: `src/components/ui/index.ts` solo si se crea un componente de `ui` nuevo (p. ej. `Accordion`) → entrada en `src/design/registry.tsx`; `messages/{es,en}.json` (`site.*`)

**Interfaces:**
- Produces: `<SiteRenderer content={SiteContent} locale={string} defaultLocale={string} assets={Record<string,string>} courses={SiteCourse[]} signedIn={boolean} registrationOpen={boolean} />` — omite bloques con `hidden: true`; cada bloque usa solo tokens/utilidades del design system; imágenes con `alt` (o `alt=""` + `aria-hidden` si `decorative`); botones y enlaces pasan por `safeHref` (Review Focus 1); botones del héroe/`cta` navegan con el `Link` de `ui` (que ya reporta navegación pendiente).

- [ ] **Step 1: Tests que fallan** por bloque (contenido en es y en, respaldo al idioma por defecto cuando falta el idioma pedido, `hidden`, `decorative`, enlace hostil no renderiza `href`) y `expectNoA11yViolations` sobre una portada completa de todos los bloques simples.
- [ ] **Step 2–4:** fallar, implementar, pasar. **Step 5: Commit** — `feat(site): renderizado de bloques simples`.

### Task 10: Bloques con datos o estado (cursos, FAQ, vídeo, tarjeta de ingreso)

**Files:**
- Create: `src/components/site/blocks/{featured-courses,faq,video,login-card}.tsx`, tests; `src/components/ui/accordion.tsx` si no existe un acordeón (usar `collapsible-section` si basta) + gallery

**Interfaces:**
- `featured-courses` recibe `courses` ya resuelto por el backend (usa `CourseCard` y `coverFor`), omite los ids sin dato; `faq` acordeón accesible (`aria-expanded`, teclado); `video` reutiliza `VideoFrame` (YouTube nocookie) y `NativeVideo` (archivo S3 por URL); `login-card` enlaza a `/login` y a `/register` solo si `registrationOpen`.

- [ ] **Step 1: Tests que fallan:** cada bloque con axe; `featured-courses` con un id sin curso no falla (Review Focus 5); `faq` se abre con teclado; `video` rechaza ids de YouTube inválidos mostrando nada. **Step 2–4:** ciclo. **Step 5: Commit** — `feat(site): bloques de cursos, preguntas, vídeo e ingreso`.

---

## Parte C — Frontend: rutas, portada pública y mantenimiento

### Task 11: Marco del tenant compartido y ruta `/` sin sesión

**Files:**
- Create: `src/components/app/tenant-frame.tsx` (server), `src/app/tenant/(home)/layout.tsx`, `src/lib/site/server.ts`, `src/components/site/public-home.tsx`, `src/lib/site/default-home.ts`
- Move: `src/app/tenant/(app)/page.tsx` → `src/app/tenant/(home)/page.tsx`
- Modify: `src/app/tenant/(app)/layout.tsx` (usa `TenantFrame`), `src/proxy.ts` (quitar `path === '/' ||` de `isProtected` del tenant), `src/proxy.test.ts`, mensajes
- Test: `src/app/tenant/(home)/page.test.tsx`, `src/proxy.test.ts`, `src/lib/site/server.test.ts`

**Interfaces:**
- Produces: `getSiteHome(host): Promise<SiteHomeResponse>` (`fetchBackend('/api/public/site/home', {host, next:{revalidate:60, tags:[`site:${host}`]}})`); `TenantFrame({ path, children })` = lo que hoy hace `(app)/layout.tsx` (sesión, tenant, tema, shell, vista previa `/design`); `defaultHome(tenantName, t): SiteContent` (héroe + botón «Ingresar»).
- Comportamiento de `(home)/layout.tsx` + `page.tsx`: sin sesión (`getSession()` nulo) → `PublicHome` (cabecera mínima con logo/nombre y «Ingresar», `SiteRenderer` con `content ?? defaultHome`); con sesión → `TenantFrame` con el panel de siempre y, si `showToSignedIn`, la portada encima. `/login?next=` y el resto de rutas no cambian. Sin `loading.tsx` (ADR-0029); los datos del panel siguen pidiéndose en paralelo con `/me`.

- [ ] **Step 1: Tests que fallan:** proxy: `/` sin cookie ya **no** redirige a `/login` en un tenant (y sigue protegiendo `/admin`, `/profile`, `/design`); página: sin sesión muestra el héroe por defecto con enlace a `/login`; con contenido publicado lo renderiza; con sesión y `showToSignedIn=false` muestra solo el panel; con `true`, portada + panel; sesión caducada con refresh válido sigue yendo a `/bff/auth/refresh` desde las rutas protegidas.
- [ ] **Step 2–4:** fallar, implementar, pasar + suites del proxy y de auth. **Step 5: Commit** — `feat(site): portada pública en la raíz del tenant`.

### Task 12: Pantalla de mantenimiento, franja de administrador y 503 en el cliente

**Files:**
- Create: `src/components/site/{maintenance-screen,maintenance-banner}.tsx`, `src/lib/site/maintenance.ts` (`getMaintenance(host)` con etiqueta `site:${host}`), tests
- Modify: `src/lib/auth/server.ts` (`authenticate`/`requireSession`/`requireCapability`), `src/components/app/tenant-frame.tsx`, `src/app/tenant/(home)/page.tsx`, `src/lib/api/client.ts` (manejo global de `MAINTENANCE`), `src/components/app/providers.tsx`, mensajes, `src/app/tenant/layout.tsx` (metadatos `robots: noindex` solo cuando está activo)

**Interfaces:**
- Produces: `MaintenanceScreen({ title, message, endsAt, showEndsAt, canSignOut })` (Markdown seguro, `role="status"`, sin controles que fallen en mantenimiento); `MaintenanceBanner({ href })` (franja fija con enlace a `/admin/maintenance`); `requireSession` consulta `getMaintenance(host)` **en paralelo con `/me`** y, si `active` y `!hasCapability(me,'tenant:maintenance:bypass')`, renderiza `MaintenanceScreen` en lugar de la página (nunca redirige a `/login`: Review Focus 4); `ApiError` con `code === 'MAINTENANCE'` dispara un evento que muestra la pantalla sin recargar.

- [ ] **Step 1: Tests que fallan:** alumno en mantenimiento ve la pantalla con el mensaje en su idioma y fin estimado solo si `showEndsAt`; administrador ve la página y la franja; sin mantenimiento no cambia nada (incluida la carga en paralelo: el test de concurrencia de `requireSession` sigue verde y se amplía con `getMaintenance`); visitante en `/` durante el mantenimiento ve la pantalla y `/login` sigue funcionando; el cliente convierte un 503 `MAINTENANCE` en la pantalla; axe en la pantalla; el HTML trae `noindex`.
- [ ] **Step 2–4:** ciclo. **Step 5: Commit** — `feat(site): pantalla de mantenimiento y franja de administrador`.

---

## Parte D — Frontend: editor

### Task 13: Estado del editor (reductor puro con deshacer)

**Files:**
- Create: `src/app/tenant/(app)/admin/site/editor-state.ts`, `editor-state.test.ts`

**Interfaces:**
- Produces: `editorReducer(state: EditorState, action: EditorAction): EditorState` con `EditorState = { content: SiteContent; selectedId: string|null; undo: SiteContent[]; locale: string }`; acciones `add(type, atIndex)`, `move(id, toIndex)`, `duplicate(id)`, `toggleHidden(id)`, `remove(id)`, `update(id, patch)`, `select(id|null)`, `undo()`, `replace(content)` (plantillas/restaurar), `setLocale(l)`; ids nuevos `b_<8 hex>`; `add`/`duplicate` respetan el máximo de 40 bloques; `newBlock(type)` devuelve un bloque válido por el schema (valores iniciales traducidos por el llamador).

- [ ] **Step 1–4:** tests (cada acción, tope de 40, deshacer tras `remove`, ids únicos al duplicar, contenido siempre válido contra `siteContentSchema`), fallar, implementar, pasar. **Step 5: Commit** — `feat(site): estado del editor de portada`.

### Task 14: Página `/admin/site`, paleta, lienzo y reordenado

**Files:**
- Create: `…/admin/site/{page.tsx,lazy.tsx,site-editor.tsx,palette.tsx,canvas.tsx,device-frame.tsx,site-editor.test.tsx}`
- Modify: `src/components/app/tenant-shell.tsx` (entrada «Página principal» si `tenant:site:manage`), mensajes `admin.site.*`

**Interfaces:**
- `page.tsx` usa `requireCapability('/admin/site','tenant:site:manage', load)` cargando borrador y la configuración del tenant en paralelo; `lazy.tsx` carga el editor con `next/dynamic` (patrón de `admin/theme/lazy-theme-editor.tsx`); `Canvas` renderiza el contenido con `SiteRenderer` dentro de `DeviceFrame` (ancho escritorio/tableta/móvil, `container` para que los breakpoints respondan al marco), cada bloque envuelto con selección, y la lista de bloques con el `SortableList` existente (arrastre, asa, botones Subir/Bajar y teclado); `Palette` agrega con botón y con «+» entre bloques; acciones duplicar/ocultar/eliminar con **deshacer** (toast con acción).

- [ ] **Step 1: Tests que fallan:** agregar un héroe lo selecciona y lo muestra en el lienzo; reordenar con los botones y con el teclado anuncia el cambio (`aria-live`); eliminar y deshacer; ocultar lo omite en la vista previa pero lo conserva; cambiar el ancho del marco; axe; foco devuelto al bloque tras mover.
- [ ] **Step 2–4:** ciclo. **Step 5: Commit** — `feat(site): editor visual de la portada (lienzo y paleta)`.

### Task 15: Panel de propiedades por bloque, idiomas e imágenes

**Files:**
- Create: `…/admin/site/properties/{index.tsx,hero.tsx,rich-text.tsx,image.tsx,features.tsx,featured-courses.tsx,announcement.tsx,faq.tsx,cta.tsx,video.tsx,login-card.tsx,footer.tsx,spacer.tsx}`, `locale-tabs.tsx`, `image-field.tsx`, `course-picker.tsx`, `src/lib/site/client.ts` (hooks `useUploadSiteImage`, `useCourseOptions`), tests

**Interfaces:**
- `PropertiesPanel({ block, onChange, locales, defaultLocale })` elige el formulario por `block.type`; `LocaleTabs` muestra pestañas por idioma de la institución con indicador de campos vacíos del idioma por defecto; `ImageField` sube con `putWithProgress` y `UploadRow` (flujo `POST /api/tenant/site/images` → PUT → `…/complete`), exige `alt` o «decorativa»; `CoursePicker` lista `GET /api/tenant/courses` (máx. 12). En pantallas estrechas el panel es un `Sheet` inferior.

- [ ] **Step 1: Tests que fallan:** editar el título del héroe en es y en; el aviso de idioma por defecto vacío; subir imagen (MSW) actualiza el bloque; imagen sin alt marca error; `CoursePicker` limita a 12; URL hostil en un botón muestra el error del schema; todos los formularios con etiqueta accesible y axe.
- [ ] **Step 2–4:** ciclo. **Step 5: Commit** — `feat(site): propiedades de los bloques, idiomas e imágenes`.

### Task 16: Autoguardado, conflicto, publicar, descartar, historial y plantillas

**Files:**
- Create: `…/admin/site/{use-autosave.ts,publish-bar.tsx,history-dialog.tsx,templates-dialog.tsx,conflict-dialog.tsx}`, `src/lib/site/templates.ts`, tests

**Interfaces:**
- `useAutosave({ content, version, save })` guarda 1,5 s después del último cambio con `PUT …/draft {expectedVersion, content}`, expone `status: 'saved'|'saving'|'error'|'conflict'` y `version`; ante 409 abre `ConflictDialog` («Recargar» trae el borrador del servidor; «Sobrescribir» reenvía con la versión del servidor); `PublishBar` (publicar con nota opcional, descartar, «Mostrar a quien ya ingresó», estado «Sin publicar»); `HistoryDialog` lista revisiones, vista previa con `SiteRenderer` y «Restaurar al borrador» (confirmación); `TEMPLATES = [institucion-educativa, academia-de-cursos, minima]` cada una válida contra `siteContentSchema`, con textos en es y en; aplicar una plantilla con contenido existente pide confirmación.

- [ ] **Step 1: Tests que fallan** (fake timers): un cambio dispara un único PUT tras 1,5 s aunque haya varios; 409 muestra el diálogo y **no** reintenta solo (Review Focus 2); publicar invalida el caché (`revalidateTag`) a través de un Server Action `revalidateSite()` que llama el cliente tras un publicar/guardar mantenimiento; plantillas válidas y aplicables; restaurar revisión; axe.
- [ ] **Step 2–4:** ciclo. **Step 5: Commit** — `feat(site): autoguardado, publicación, historial y plantillas`.

### Task 17: Pantalla de mantenimiento del administrador y tarjeta de plataforma

**Files:**
- Create: `src/app/tenant/(app)/admin/maintenance/{page.tsx,maintenance-form.tsx,maintenance-form.test.tsx}`, `src/app/platform/console/tenants/[id]/{tenant-maintenance-card.tsx,tenant-maintenance-card.test.tsx}`
- Modify: `src/components/app/tenant-shell.tsx` (entrada «Mantenimiento» con `tenant:maintenance:manage`), `src/app/platform/console/tenants/[id]/page.tsx`, mensajes

**Interfaces:**
- `MaintenanceForm`: interruptor, título y mensaje por idioma (`LocaleTabs`), programación (inicio/fin con validación `fin > inicio`), «Mostrar hora de fin», **vista previa** con `MaintenanceScreen`, aviso y controles bloqueados si `platformHold`; guardar llama a `PUT /api/tenant/site/maintenance` + `revalidateSite()`. `TenantMaintenanceCard` (patrón de `tenant-video-card.tsx`): interruptor de retención y mensaje contra `PUT /api/platform/tenants/{id}/maintenance`.

- [ ] **Step 1–4:** tests (guardar, error de fechas, bloqueo por retención, vista previa, axe, tarjeta de plataforma), ciclo. **Step 5: Commit** — `feat(site): pantalla de mantenimiento y tarjeta de plataforma`.

---

## Parte E — Integración y cierre

### Task 18: E2E, presupuesto de bundle y paridad de mensajes

**Files:**
- Create: `frontend/e2e/site-home.spec.ts`, `frontend/e2e/maintenance.spec.ts`
- Modify: `frontend/scripts/check-bundle.mjs` solo si hace falta (no subir el límite de 300 KB), mensajes

- [ ] **Step 1: E2E que fallan** (Playwright + axe, patrón de `material-flows`): (1) el administrador abre `/admin/site`, aplica una plantilla, edita un título, publica; un visitante sin sesión en `/` ve esa portada y el botón «Ingresar» lleva a `/login`; (2) el administrador activa el mantenimiento con un mensaje: el visitante ve la pantalla, `GET /api/tenant/me/courses` con el token de un alumno responde 503, el administrador sigue entrando y ve la franja, y al apagarlo todo vuelve; (3) la portada con `showToSignedIn` aparece sobre el panel.
- [ ] **Step 2: Ejecutar** `npx playwright test e2e/site-home.spec.ts e2e/maintenance.spec.ts` con backend y front locales (guía en `frontend/README.md`) → ver el fallo inicial, ajustar lo que el E2E destape (anotar en `aprendizajes`), repetir hasta PASS.
- [ ] **Step 3: Gates completos:** `npx eslint .`, `npx tsc --noEmit`, `npx vitest run`, `npx next build && node scripts/check-bundle.mjs` (todas las rutas ≤ 300 KB; si `/admin/site` se pasa, dividir propiedades por tipo con `next/dynamic`), backend `./mvnw -q verify` sobre base limpia, E2E completo (17 previos + los nuevos). Registrar los números reales.
- [ ] **Step 4: Commit** — `test(site): E2E de la portada y el mantenimiento`.

### Task 19: Memoria, ADR, despliegue y revisión final

**Files:**
- Create: `memory/decisions/0030-portada-por-bloques-json-validado.md`, `memory/decisions/0031-modo-mantenimiento-por-institucion.md`
- Modify: `docs/deploy.md` (nueva §11), `memory/context/estado-actual.md` (`actualizado: 2026-10-09` y qué cambió), `memory/knowledge/aprendizajes.md`, `memory/00-index.md`, `memory/tasks/backlog.md` (páginas múltiples, editor de menús, 503 real del HTML, formulario de contacto, edición colaborativa), `memory/decisions/README.md` si lista ADR

- [ ] **Step 1:** ADR con las propiedades `tipo/estado/fecha/tags`, wikilinks `[[ ]]` y la skill `obsidian-markdown`: 0030 (bloques JSON validado frente a HTML libre y a lienzo libre; ruta `/` pública; cursos elegidos a mano) y 0031 (permiso `bypass` en vez de IP; 503 solo en la API y 200 + `noindex` en el HTML; retención de plataforma; mantenimiento fuera del respaldo).
- [ ] **Step 2:** `docs/deploy.md` §11: probar V14 sobre una copia de producción, comprobar que `aulas_app` recibe DML por las default privileges, redeploy de **los dos** Workers, y el aviso de cambio de comportamiento («`/` de cada institución deja de ir a `/login` y muestra la portada por defecto»); sin variables nuevas.
- [ ] **Step 3: Revisión independiente** con `requesting-code-review` (subagente que lee el diff completo contra la spec y este plan), aplicar los hallazgos con `receiving-code-review`, y `verification-before-completion` (ejecutar de nuevo los gates y citar la salida).
- [ ] **Step 4: Commit** — `docs: memoria, ADR 0030/0031 y despliegue de la portada y el mantenimiento`. Fusionar a `main` y subir **solo** si el usuario lo pide en ese momento.

---

## Autorrevisión del plan frente a la spec

- Cobertura: §3 datos → T1; §4 contenido → T2/T8–T10; §5 API → T3–T5; §6 mantenimiento (backend → T5–T6; frontend → T12); §7 editor → T13–T16 y T17; §8 seguridad → T2, T8, T9 (URLs, Markdown, RLS en T1/T7); §9 pruebas → cada tarea + T18; §10 despliegue → T19; ajuste de la ruta `/` y del proxy → T11.
- Consistencia de nombres: `SiteContent`/`siteContentSchema`, `SiteMaintenanceState`, `VERSION_CONFLICT`, `MAINTENANCE`, `revalidateSite()`, `TenantFrame`, `getSiteHome`/`getMaintenance`, capacidades `tenant:site:manage|maintenance:manage|maintenance:bypass` se usan igual en todas las tareas.
- Desviaciones respecto a la spec original, ya reflejadas en la spec: mantenimiento en `/api/public/site/maintenance`; portada por defecto dibujada por el frontend; cursos destacados elegidos a mano.
- Proporción: 19 tareas, cada una con su ciclo rojo-verde y su commit; los cuerpos de las funciones quedan al implementador, salvo las reglas que la spec fija.
