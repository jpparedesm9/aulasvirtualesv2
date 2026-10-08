# Material de curso — Fase 2: Bunny completo — Plan de implementación

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Que un docente suba vídeos directamente del navegador a Bunny Stream (TUS, sin que un solo byte pase por el backend) con progreso, pausa y reintento por ítem; que el estado del vídeo se mantenga al día por webhook firmado y por un sondeo de respaldo; que estudiantes y docentes lo reproduzcan con una URL firmada de 15 minutos; que la cuota de vídeo se reserve al pedir la subida y se libere si falla; y que el superadministrador configure Bunny (cifrado, auditado, en caliente) y las cuotas de vídeo desde el portal.

**Architecture:** El módulo `media` pasa a tener un cliente HTTP de Bunny (`java.net.http`, sin redirecciones, con límites de tiempo), las firmas TUS y de reproducción, una colección de Bunny por institución (`media_collection`), una cola global de borrados remotos (`media_remote_deletion`), el webhook público `POST /api/webhooks/bunny-stream` (HMAC del cuerpo exacto; solo es un aviso: el estado se relee por API) y dos tareas periódicas (sondeo cada 2 min y cola de borrados). El webhook encuentra la institución con la función `media_video_tenant(text)` `SECURITY DEFINER` más una política `definer_lookup` que solo cumple el dueño de la tabla (con `FORCE ROW LEVEL SECURITY` y dueño no superusuario, un `SECURITY DEFINER` solo no basta). El módulo `material` orquesta la subida (permiso → cuota → vídeo en Bunny → registro con la cuota recomprobada bajo bloqueo por institución → firma), la reproducción, `publish_when_ready` (escucha `VideoStatusChanged`) y la limpieza de abandonados. El frontend añade `upload-task.ts` (contrato con el Plan 3; `tus-js-client` con `import()` diferido), un registro de subidas activas, el reproductor (`VideoFrame`) en el visor y en la vista previa del docente, y la pantalla «Vídeo (Bunny Stream)» del portal.

**Tech Stack:** Spring Boot 4 + Spring Modulith 2.1 + JPA/Hibernate (RLS por tenant) + Flyway + `java.net.http.HttpClient` + Jackson 3 (`tools.jackson`) + Testcontainers Postgres 17 (sin MinIO, Bunny simulado con `com.sun.net.httpserver.HttpServer`); Next.js 16 + React 19 + next-intl + TanStack Query 5 + `tus-js-client` 4 (carga diferida) + Tailwind v4 + Vitest/axe + Playwright.

**Spec:** `docs/superpowers/specs/2026-10-07-material-de-curso-y-bunny-diseno.md` (§5 Bunny verificado, §7 cuotas, §9 seguridad, §11 fase 2) · Plan 1 (base que este plan consume tal cual): `docs/superpowers/plans/2026-10-07-material-fase-1-contenido-base.md` · ADR nuevo `memory/decisions/0027-video-bunny-subida-directa-reproduccion-firmada.md` (Task 30) · Reglas vigentes [[0025-archivos-solo-en-s3-videos-bunny]] y ADR-0026 (Plan 1).

**Desviaciones deliberadas (justificadas en la tarea dueña y en el ADR 0027):**
1. **Ruta y código del contrato entre fases.** El spec (§5) y el Plan 1 («Puntos de extensión») hablaban de `POST /courses/{id}/items/video-upload` y de `MEDIA_NOT_CONFIGURED` 503. Manda el contrato fijado con el Plan 3: `POST /api/tenant/courses/{courseId}/material/video-uploads` y `MEDIA_NOT_CONFIGURED` **409**. En la respuesta, `videoId` es el **GUID de Bunny** (lo que exige la cabecera TUS `VideoId`), no el id de `media_video`.
2. **Reserva de cuota sin carreras.** El spec solo dice «comprueba permiso y cuota»: aquí se comprueba antes de llamar a Bunny (rápido) y **otra vez** bajo un bloqueo asesor por institución justo antes de registrar el vídeo; si la segunda comprobación falla, el vídeo ya creado en Bunny se encola para borrarse (nunca bloquea al docente).
3. **Webhook fuera del filtro de institución.** `TenantContextFilter` respondería `404 TENANT_NOT_FOUND` a `api.<dominio>` (no es host de plataforma ni de institución): `/api/webhooks/**` se excluye del filtro y de la validación del Bearer, y queda `permitAll` solo para `POST /api/webhooks/bunny-stream`.
4. **Endpoints adicionales** no listados en el spec pero necesarios: `POST /api/tenant/items/{itemId}/video-upload/renew` (firma nueva para reanudar tras caducar la anterior; el Plan 3 lo consume) y `PUT /api/tenant/items/{itemId}/publish-when-ready` (casilla «Publicar cuando esté listo»).
5. **`UPLOADING` reservado.** La API de Bunny no distingue «creado» de «subiéndose» (estado 0 en ambos casos): la fase 2 nunca escribe `UPLOADING`; el progreso de subida vive en el cliente (`UploadTask`).
6. **CDN de miniaturas en la CSP.** La CSP la construye el Worker con variables de entorno (como `STORAGE_ORIGINS`): `img-src` del host del CDN de Bunny llega por una variable nueva `MEDIA_CDN_ORIGINS` que la pantalla del portal muestra para copiar.
7. **`media` depende también de `tenancy`** (`TenantLookup.activeTenantIds()` para el sondeo por institución, como `EnrollmentScheduler`); el Plan 1 preveía solo `media → shared, settings`.
8. **Cola de borrados global.** `media_remote_deletion` no lleva `tenant_id` (solo biblioteca y GUID): la procesa una sola tarea global con `FOR UPDATE SKIP LOCKED`, sin recorrer instituciones.

## Global Constraints

- Paquete raíz `cloud.aulasvirtuales.lms`; todo lo nuevo de Bunny en el módulo `media` (API pública en la raíz, el resto en `internal`); la orquestación de curso en `material`; nada de `package-info.java` nuevo.
- Dependencias: `media → shared, settings, tenancy`; `material → catalog, access, storage, media, settings, tenancy, shared` (sin cambios). `media` nunca depende de `material`; `ModularityTest` verde.
- Migración nueva `V12__media_bunny.sql` (V11 es la del Plan 1; Flyway sin `out-of-order`). El REVOKE de `platform_audit` va en la «siguiente migración libre» (sin número fijo en el backlog).
- Tablas con `tenant_id` nuevas: solo `media_collection` (RLS activada y forzada, política `tenant_isolation`, alta en `RlsInvariantTest.EXPECTED`, excluida del respaldo como configuración de plataforma). `media_remote_deletion` es global (sin `tenant_id`, sin RLS). Sin `GRANT` en la migración (default privileges de init).
- Webhook: `POST /api/webhooks/bunny-stream`, público, cuerpo ≤ 16 KB leído como `byte[]` sin reserializar; cabeceras `X-BunnyStream-Signature` (hex de HMAC-SHA256), `X-BunnyStream-Signature-Version: v1`, `X-BunnyStream-Signature-Algorithm: hmac-sha256`; clave = `media.bunny.readonly_key`; comparación `MessageDigest.isEqual`; firma inválida → 401; vídeo desconocido u otra biblioteca → 200 sin efecto; el campo `Status` del cuerpo se ignora siempre.
- Mapeo de estados (solo API, spec §5): `0 → CREATED`; `1, 2, 3, 7, 8 → PROCESSING`; `4 → READY` (guarda `length`, `storageSize`, miniatura `https://<cdn_host>/<guid>/<thumbnailFileName>`); `5, 6 → FAILED`; cualquier otro código no cambia nada. `GET` 404 → `FAILED` con `error = 'bunny-not-found'`.
- Firmas: TUS `SHA256_HEX(libraryId + apiKey + expire + videoId)` con `expire = ahora + 24 h` (segundos Unix); reproducción `token = SHA256_HEX(tokenKey + videoId + expires)` con `expires = ahora + 15 min`; URL `https://player.mediadelivery.net/embed/{libraryId}/{videoId}?token={token}&expires={expires}`; hex en minúsculas.
- Cliente Bunny: `https://video.bunnycdn.com` (`app.media.bunny.api-base-url`, env `MEDIA_BUNNY_API_BASE_URL`), cabeceras `AccessKey` y `Accept: application/json`, `connect-timeout` 5 s, `request-timeout` 10 s, sin redirecciones, respuesta ≤ 256 KB; los mensajes de error nunca incluyen claves ni cuerpos.
- TUS en el navegador: endpoint `https://video.bunnycdn.com/tusupload`, cabeceras `AuthorizationSignature`, `AuthorizationExpire`, `VideoId`, `LibraryId`, metadatos `filetype`, `title`, `collection`, `retryDelays = [0, 3000, 5000, 10000, 20000, 60000]`; antes de reanudar, si quedan < 300 s de firma se pide otra (`…/video-upload/renew`).
- Claves de ajuste: `media.bunny.library_id` (`^[0-9]{1,12}$`), `media.bunny.api_key`, `media.bunny.token_key`, `media.bunny.readonly_key` (secretas, `^\S{8,256}$`), `media.bunny.cdn_host` (host sin esquema); `material.default.video_bytes_limit`, `material.default.max_video_bytes` (enteros 1..2^50). La API solo devuelve los últimos 4 caracteres de los secretos; nunca en logs (`BunnyConfig.toString()` las omite).
- Cuotas de vídeo de fábrica: `video_bytes_limit` = `53687091200` (50 GiB por institución), `max_video_bytes` = `5368709120` (5 GiB por vídeo); prioridad `tenant_quota` > ajuste de plataforma > fábrica. Uso de vídeo = Σ BUNNY `READY` `coalesce(nullif(size_bytes, 0), declared_size_bytes, 0)` + Σ BUNNY `CREATED|UPLOADING|PROCESSING` `declared_size_bytes`; `FAILED` no cuenta. `QUOTA_EXCEEDED`/`UPLOAD_TOO_LARGE` de vídeo llevan además la propiedad `quota: "video"`.
- Errores nuevos: `MEDIA_NOT_CONFIGURED` 409, `VIDEO_NOT_READY` 409, `MEDIA_PROVIDER_ERROR` 502 (propiedad de mensaje: código HTTP de Bunny).
- Respuestas con firmas (`video-uploads`, `renew`, `playback`) con `Cache-Control: no-store`.
- Tareas periódicas (solo en `app`; `platform-app` tiene `app.scheduling.enabled=false`): sondeo `app.media.bunny.poll-delay` = `PT2M` para BUNNY `CREATED|UPLOADING|PROCESSING` con `updated_at` de más de `poll-min-age` = `PT3M`, bloqueo `pg_try_advisory_xact_lock(hashtextextended('media-poll:' || app.tenant_id, 0))` y reclamo (`updated_at = now()`); cola de borrados `app.media.bunny.deletion-delay` = `PT1M`, 20 por pasada, espera `min(6 h, 1 min · 2^intentos)`; limpieza `app.material.cleanup-delay` = `PT1H`: BUNNY `CREATED|UPLOADING` con `created_at` de más de `PT48H`, assets `PENDING` de más de `PT24H` y `COURSE_MATERIAL` `READY` sin ítem de más de `PT24H` (`completed_at`).
- Tests de backend: `AbstractIntegrationTest` (Testcontainers Postgres 17), sin MinIO (`InMemoryObjectStorage`), **sin llamadas reales a Bunny**: `support/FakeBunny` (un `HttpServer` local por JVM) y `AbstractIntegrationTest` fija `app.media.bunny.api-base-url` a su URL; vectores de firma calculados fuera de la implementación (constantes obtenidas con `shasum`/`openssl` y, en los tests de flujo, un `MessageDigest` propio del test).
- Frontend: solo componentes de `src/components/ui/` y tokens v2; nada de hex ni `px` en `className`/`style`; componentes nuevos de `ui/` (`VideoFrame`, `CopyField`, `UploadRow`) exportados en `ui/index.ts`, con entrada en `src/design/registry.tsx` y test con axe; textos en `messages/{es,en}.json` con las mismas claves; sentence case; `prefers-reduced-motion` (`motion-reduce:`).
- Presupuesto: 300 KB gzip por ruta (inicial + `next/dynamic`) verificado con `pnpm build`; `tus-js-client@4.3.1` (versión exacta, publicada hace más de dos semanas) solo por `import('tus-js-client')` dentro de la subida; el reproductor es un `<iframe>` (cero JS propio).
- CSP: `frame-src` + `https://player.mediadelivery.net`; `connect-src` + `https://video.bunnycdn.com`; `img-src` + `MEDIA_CDN_ORIGINS` (orígenes separados por espacios, p. ej. `https://vz-xxxx.b-cdn.net`). Iframe del reproductor: `allow="accelerometer; gyroscope; encrypted-media; picture-in-picture; fullscreen"`, `allowFullScreen`, `loading="lazy"`, `referrerPolicy="strict-origin-when-cross-origin"`, sin `autoplay`.
- Node ≥ 24 (`export PATH=~/.nvm/versions/node/v24.14.0/bin:$PATH`); backend `./mvnw` desde `backend/`; frontend `pnpm` desde `frontend/`.
- Commits en español con prefijo (`feat(backend):`, `feat(frontend):`, `test:`, `docs:`, `chore:`) y la línea final `Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>`.
- Credenciales reales de Bunny: solo en la terminal del usuario (variables de entorno) o en el portal; **nunca** en el repositorio, en tests, en el plan ni en el chat.

## Review Focus

1. **Webhook duplicado o fuera de orden.** Bunny reintenta y no garantiza orden; si el servicio aplicara el estado del cuerpo, un aviso viejo «en proceso» degradaría un vídeo `READY`, y dos avisos iguales publicarían dos veces. El servicio ignora el cuerpo, relee la API y solo emite `VideoStatusChanged` si algo cambió, con la fila bloqueada (`PESSIMISTIC_WRITE`). Test: `BunnyWebhookFlowTest#duplicateAndOutOfOrderNoticesAreIdempotent` (Task 12).
2. **Firma calculada sobre el cuerpo reserializado.** Si el controlador recibiera un objeto (`@RequestBody Map`) y lo volviera a serializar, cualquier espacio o reordenación invalidaría el HMAC (o, peor, se validaría otra cosa). Se firma el `byte[]` exacto. Tests: `BunnyWebhookVerifierTest#aReserializedBodyNoLongerMatches` y `BunnyWebhookFlowTest#rejectsBadSignaturesReserializedBodiesAndOtherAlgorithms` (Task 12).
3. **Subida reanudada después de caducar la firma.** Una pausa larga (o una red caída) deja `AuthorizationExpire` en el pasado: reanudar con las mismas cabeceras da 401/403 sin reintento útil. `UploadTask.resume()` pide una firma nueva si quedan < 300 s. Tests: `upload-task.test.ts › asks for a fresh signature when resuming after it expired` (Task 20) y `VideoUploadFlowTest#aFreshSignatureCanBeRequestedForAPendingUpload` (Task 10).
4. **Vídeo fallido (o perdido en una carrera) tras reservar cuota.** La reserva usa `declared_size_bytes`; si el vídeo pasa a `FAILED`, o dos peticiones simultáneas reservan con el mismo uso, la cuota quedaría ocupada o se superaría. `FAILED` deja de contar y la segunda reserva se recomprueba bajo bloqueo. Tests: `VideoStatusFlowTest#failedVideosReleaseTheirReservation` (Task 11) y `VideoUploadFlowTest#concurrentReservationsNeverExceedTheVideoQuota` (Task 10).
5. **Reproducción con un token caducado.** TanStack Query conserva datos en caché: al volver a un vídeo (anterior/siguiente) se montaría el `<iframe>` con una URL de hace más de 15 min y el reproductor daría 403. `usePlayback` nunca entrega para montar una URL a menos de 60 s de caducar y la vuelve a pedir. Tests: `playback.test.tsx › never mounts the player with an expired signed URL` (Task 21) y `VideoPlaybackFlowTest#studentsGetASignedFifteenMinuteUrlOnlyForPublishedItems` (Task 14).

## Contratos que consume el Plan 3

**Backend (REST tenant, `/api/tenant`):**

| Método y ruta | Cuerpo | Respuesta |
|---|---|---|
| `POST /courses/{courseId}/material/video-uploads` | `{sectionId, title?, filename, sizeBytes, contentType}` | 201 `{itemId, videoId, libraryId, endpoint, signature, expire, collectionId}` (`no-store`); 409 `MEDIA_NOT_CONFIGURED`, 409 `QUOTA_EXCEEDED` (`availableBytes`, `limitBytes`, `quota:"video"`), 422 `UPLOAD_TOO_LARGE` (`maxBytes`, `quota:"video"`), 502 `MEDIA_PROVIDER_ERROR` |
| `POST /items/{itemId}/video-upload/renew` | — | 200 mismo cuerpo que el anterior (`no-store`); 409 `CONFLICT` si el vídeo ya no está `CREATED|UPLOADING` |
| `PUT /items/{itemId}/publish-when-ready` | `{enabled}` | `ItemView` |
| `GET /items/{itemId}/playback` | — | `{embedUrl, expiresAt}` (`no-store`); 409 `VIDEO_NOT_READY` |
| `GET /courses/{courseId}/material/quota` | — | `QuotaView {fileBytesUsed, fileBytesLimit, maxFileBytes, videoBytesUsed, videoBytesLimit, maxVideoBytes}` |

`ItemView` gana `publishWhenReady` (al final). Plataforma: `GET|PUT /api/platform/settings/bunny`, `POST /api/platform/settings/bunny/test`; `QuotaDefaultsDto`/`TenantQuotaUpdate`/`TenantQuotaDto` ganan los campos de vídeo al final. Webhook: `POST /api/webhooks/bunny-stream`.

**Java público (`media`):** `Videos` ampliado (`bunnyConfigured`, `createRemote`, `registerBunny`, `signUpload`, `discardRemote`, `bunnyBytesInUse`, `refreshFromProvider`, `playbackUrl`, `staleUploads`); records `RemoteVideo`, `TusUpload`, `PlaybackUrl`; evento `VideoStatusChanged(UUID videoId, VideoStatus status)`. **`material`:** `QuotaView` con 6 componentes.

**Frontend:** `src/lib/material/upload-task.ts` (`UploadState`, `UploadTask`, `createVideoUploadTask` — contrato exacto —, más `TUS_RETRY_DELAYS`, `videoContentType`); `src/lib/material/video-uploads.ts` (`startVideoUpload`, `uploadForItem`, `useItemUpload`, `useUploadTaskState`, `hasActiveUploads`); `src/lib/material/playback.ts` (`usePlayback`, `isPlaybackFresh`, `playbackKey`, `PLAYBACK_MARGIN_MS`); `MaterialActions.uploadVideo(sectionId, file, title?) → UploadTask` y `MaterialActions.setPublishWhenReady(itemId, enabled)`; `uploadErrorText(code, t)` en `errors.ts`; componentes `VideoFrame`, `CopyField`, `UploadRow` en `src/components/ui/`; tipos `VideoUploadTicket`, `PlaybackDto`, `BunnySettings`, `BunnyTestResult`, `MaterialItemDto.publishWhenReady?`.

## Estructura de archivos

**Backend — crear** (`backend/src/main/java/cloud/aulasvirtuales/lms/…` salvo indicación)
- `resources/db/migration/V12__media_bunny.sql` — colección por institución, cola de borrados, índice de subidas abandonadas, política `definer_lookup` y función `media_video_tenant`.
- `media/{RemoteVideo,TusUpload,PlaybackUrl,VideoStatusChanged}.java` — API pública nueva.
- `media/internal/{BunnyConfig,BunnyConfigProvider,BunnyProperties,BunnySignatures,BunnyStatus,BunnyVideo,BunnyException,BunnyHttpClient,BunnyConnectionTester,BunnyWebhookVerifier,RemoteDeletions,MediaJobs,MediaScheduler}.java`.
- `media/internal/domain/MediaCollection.java`, `media/internal/repo/MediaCollectionRepository.java`.
- `media/internal/web/{PlatformBunnyController,BunnySettingsDtos,BunnyWebhookController}.java`.

**Backend — modificar**
- `media/Videos.java`, `media/internal/MediaService.java`, `media/internal/domain/MediaVideo.java`, `media/internal/repo/MediaVideoRepository.java` (todos del Plan 1).
- `material/QuotaView.java`, `material/internal/{QuotaService,MaterialService,MaterialViews,MaterialJobs,MaterialScheduler}.java`, `material/internal/domain/{CourseItem,TenantQuota}.java`, `material/internal/repo/CourseItemRepository.java`, `material/internal/web/{MaterialController,MaterialRequests,PlatformQuotaController,QuotaDtos}.java` (todos del Plan 1).
- `storage/Assets.java`, `storage/internal/AssetService.java`, `storage/internal/repo/AssetRepository.java`.
- `settings/SettingKeys.java`, `settings/internal/SettingRegistry.java`; `shared/error/ErrorCode.java`; `auth/internal/SecurityConfig.java`; `tenancy/internal/resolve/TenantContextFilter.java`.
- `resources/{application.yml,messages.properties,messages_en.properties}`; `test/resources/application-test.yml`.

**Backend — tests** (`backend/src/test/java/cloud/aulasvirtuales/lms/…`)
- Crear: `support/{FakeBunny,BunnyTestSettings}.java`; `media/internal/{MediaVideoTenantLookupRlsTest,BunnySignaturesTest,BunnyStatusTest,BunnyHttpClientTest,BunnyWebhookVerifierTest,MediaBunnyServiceTest}.java`; `media/internal/web/PlatformBunnyControllerTest.java`; `material/internal/{VideoFlowSupport,VideoUploadFlowTest,VideoStatusFlowTest,BunnyWebhookFlowTest,MediaJobsTest,VideoPlaybackFlowTest,MaterialVideoQuotaTest,MaterialCleanupTest}.java`.
- Modificar: `AbstractIntegrationTest.java`, `RlsInvariantTest.java`, `backup/internal/BackupFlowTest.java`, `settings/internal/SettingRegistryTest.java`, `support/ProbeController.java`, `shared/error/ProblemAdviceTest.java`, `material/internal/web/PlatformQuotaControllerTest.java` (Plan 1).

**Frontend — crear** (`frontend/…`)
- `src/lib/material/{upload-task,video-uploads,playback}.ts` + `upload-task.test.ts`, `video-uploads.test.ts`, `playback.test.tsx`.
- `src/components/ui/{video-frame,copy-field,upload-row}.tsx` + `src/components/ui/__tests__/media-ui.test.tsx`.
- `src/app/tenant/(app)/courses/[id]/content/{video-status,video-preview-dialog}.tsx` + `content-video.test.tsx`.
- `src/app/platform/console/settings/bunny/{page,lazy-bunny-form,bunny-form}.tsx` + `bunny-form.test.tsx`.
- `e2e/material-video.spec.ts`, `e2e/support/fake-bunny-api.ts`.

**Frontend — modificar**
- `package.json` / `pnpm-lock.yaml` (`tus-js-client`), `src/lib/api/types.ts`, `src/lib/material/{hooks,errors}.ts` (+ `errors.test.ts`), `src/lib/security/{csp.ts,csp.test.ts}`, `src/proxy.ts`, `src/proxy.test.ts`, `src/lib/env.ts`, `.env.example`, `wrangler.jsonc`, `wrangler.admin.jsonc`, `src/components/ui/{index.ts,progress-bar.tsx}`, `src/design/registry.tsx`, `src/components/app/platform-shell.tsx`, `src/app/platform/console/audit/audit-table.tsx`, `src/app/tenant/(app)/courses/[id]/content/{add-file-dialog,item-row,item-meta,item-viewer,content-items.test,material-viewer.test}.tsx`, `src/app/platform/console/settings/material/{quota-defaults-form,quota-defaults-form.test}.tsx`, `src/app/platform/console/tenants/[id]/{tenant-quota-card,tenant-quota-card.test}.tsx`, `messages/{es,en}.json`, `README.md`.

**Infra, docs y memoria:** `infra/smoke-media.sh`, `infra/docker-compose.prod.yml` (variable `MEDIA_CDN_ORIGINS` del frontend), `docs/deploy.md` (§9), `memory/decisions/0027-video-bunny-subida-directa-reproduccion-firmada.md`, `memory/context/estado-actual.md`, `memory/knowledge/aprendizajes.md`, `memory/00-index.md`, `memory/tasks/backlog.md`.

**Mapa de tareas:** 1 spike CORS (bloqueante) · 2 V12 y RLS del webhook · 3 errores · 4 ajustes · 5 firmas y estados · 6 cliente HTTP y Bunny simulado · 7 portal (API) · 8 subida en `media` · 9 cuota de vídeo · 10 endpoint de subida · 11 refresco y `publish_when_ready` · 12 webhook · 13 sondeo y cola de borrados · 14 reproducción · 15 limpieza · 16 cuotas de vídeo en plataforma · 17 compuerta backend · 18 CSP · 19 tipos, errores, i18n y dependencia · 20 `upload-task.ts` · 21 registro de subidas y reproducción · 22 componentes de `ui/` · 23 editor · 24 visor y vista previa · 25 pantalla Bunny del portal · 26 cuotas de vídeo en el portal · 27 pulido · 28 E2E y presupuesto · 29 humo · 30 docs, ADR y memoria · 31 verificación final.

---

### Task 1: Spike real contra Bunny — ¿puede el navegador subir por TUS desde el origen de una institución? (BLOQUEANTE)

La documentación de Bunny no menciona CORS para `https://video.bunnycdn.com/tusupload`. Todo el diseño (ningún byte por el backend) depende de que un navegador en `https://<institución>.aulasvirtuales.cloud` (o un dominio propio) pueda hacer `POST`/`PATCH`/`HEAD` allí y **leer** las cabeceras `Location` y `Upload-Offset`. Esta tarea es manual, se hace con la biblioteca real del usuario y **ninguna otra tarea empieza hasta que pase** (o hasta que el usuario decida la alternativa).

**Files:**
- Crear (desechables, fuera del repo): `$TMPDIR/bunny-spike/index.html`, `$TMPDIR/bunny-spike/sample.mp4`.
- Modify: `memory/knowledge/aprendizajes.md` (bloque nuevo al final con el resultado).

**Interfaces:**
- Consumes: biblioteca de Stream real del usuario (id, clave API y, para el paso 6, clave de token).
- Produces: veredicto APROBADO/FALLIDO registrado en `memory/knowledge/aprendizajes.md`; si FALLIDO, decisión del usuario sobre la alternativa antes de seguir.

- [ ] **Step 1: Pedir las credenciales (nunca al repositorio)**

Pide al usuario que, en **su** terminal (no en el chat ni en un archivo), exporte:

```bash
export BUNNY_LIBRARY_ID=…        # Stream → biblioteca → API → «Video Library ID»
export BUNNY_API_KEY=…           # Stream → biblioteca → API → «API Key»
export BUNNY_TOKEN_KEY=…         # Stream → biblioteca → Security → «Token authentication key» (solo para el paso 6)
export ORIGIN=https://demo.aulasvirtuales.cloud   # un origen de institución real o verosímil
```

Si el usuario prefiere que el agente ejecute los comandos, que pegue las exportaciones directamente en la sesión de shell del agente; el agente no las repite en sus respuestas ni las escribe en disco.

- [ ] **Step 2: Crear un vídeo de prueba y su firma TUS**

```bash
mkdir -p "$TMPDIR/bunny-spike" && cd "$TMPDIR/bunny-spike"
GUID=$(curl -fsS -X POST -H "AccessKey: $BUNNY_API_KEY" -H 'Accept: application/json' -H 'Content-Type: application/json' \
  -d '{"title":"spike-cors"}' "https://video.bunnycdn.com/library/$BUNNY_LIBRARY_ID/videos" | sed -n 's/.*"guid":"\([^"]*\)".*/\1/p')
EXPIRE=$(( $(date +%s) + 86400 ))
SIG=$(printf '%s' "$BUNNY_LIBRARY_ID$BUNNY_API_KEY$EXPIRE$GUID" | shasum -a 256 | cut -d' ' -f1)
echo "guid=$GUID expire=$EXPIRE"
```

Expected: un GUID de 36 caracteres. (Si sale vacío: clave o biblioteca incorrectas; corrígelo antes de seguir.)

- [ ] **Step 3: Preflight CORS con `curl`**

```bash
for O in "$ORIGIN" "http://spike.localhost:8787"; do
  echo "=== Origin: $O"
  curl -s -i -X OPTIONS "https://video.bunnycdn.com/tusupload" \
    -H "Origin: $O" \
    -H "Access-Control-Request-Method: POST" \
    -H "Access-Control-Request-Headers: authorizationsignature,authorizationexpire,videoid,libraryid,tus-resumable,upload-length,upload-metadata,content-type" \
    | tr -d '\r' | grep -iE '^(HTTP/|access-control-)'
  curl -s -i -X OPTIONS "https://video.bunnycdn.com/tusupload" \
    -H "Origin: $O" -H "Access-Control-Request-Method: PATCH" \
    -H "Access-Control-Request-Headers: authorizationsignature,authorizationexpire,videoid,libraryid,tus-resumable,upload-offset,content-type" \
    | tr -d '\r' | grep -iE '^(HTTP/|access-control-)'
done
```

Criterios de **aprobación** (los dos orígenes, los dos métodos):
1. Estado `200` o `204`.
2. `Access-Control-Allow-Origin` es `*` o exactamente el origen enviado.
3. `Access-Control-Allow-Methods` incluye `POST`, `PATCH` y `HEAD` (o `*`).
4. `Access-Control-Allow-Headers` incluye todas las pedidas (o `*`).
5. En una respuesta real (paso 4), `Access-Control-Expose-Headers` incluye `Location` y `Upload-Offset` (sin ellas `tus-js-client` no puede leer dónde seguir).

- [ ] **Step 4: Subida real desde un navegador**

Crea `$TMPDIR/bunny-spike/index.html` (desechable; `tus-js-client` desde jsDelivr con versión exacta):

```html
<!doctype html>
<meta charset="utf-8">
<title>Spike TUS Bunny</title>
<script src="https://cdn.jsdelivr.net/npm/tus-js-client@4.3.1/dist/tus.min.js"></script>
<input type="file" id="f" accept="video/*"> <button id="go">Subir</button>
<pre id="log"></pre>
<script>
  const q = new URLSearchParams(location.search);
  const log = (m) => { document.getElementById('log').textContent += m + '\n'; };
  document.getElementById('go').onclick = () => {
    const file = document.getElementById('f').files[0];
    const upload = new tus.Upload(file, {
      endpoint: 'https://video.bunnycdn.com/tusupload',
      retryDelays: [0, 3000, 5000, 10000, 20000, 60000],
      headers: { AuthorizationSignature: q.get('sig'), AuthorizationExpire: q.get('expire'), VideoId: q.get('video'), LibraryId: q.get('lib') },
      metadata: { filetype: file.type, title: 'spike-cors' },
      onError: (e) => log('ERROR ' + e),
      onProgress: (a, b) => log('progreso ' + Math.round((a / b) * 100) + ' %'),
      onSuccess: () => log('OK ' + upload.url),
    });
    upload.start();
  };
</script>
```

```bash
cd "$TMPDIR/bunny-spike" && python3 -m http.server 8787 &
echo "http://spike.localhost:8787/?lib=$BUNNY_LIBRARY_ID&video=$GUID&expire=$EXPIRE&sig=$SIG"
```

Abre esa URL en Chrome (DevTools → Network abierto), elige un MP4 pequeño (1–20 MB) y pulsa «Subir». Pausa a mitad (corta la red con «Offline» en DevTools 5 s y vuelve a «No throttling») para comprobar la reanudación.

Expected (aprobación): la consola de la página termina en `OK https://video.bunnycdn.com/tusupload/…`, ninguna petición aparece como `(failed) CORS` en Network, y la respuesta del `POST` muestra `Access-Control-Expose-Headers` con `Location` y `Upload-Offset`.

- [ ] **Step 5: Confirmar que Bunny recibió el archivo**

```bash
curl -fsS -H "AccessKey: $BUNNY_API_KEY" -H 'Accept: application/json' \
  "https://video.bunnycdn.com/library/$BUNNY_LIBRARY_ID/videos/$GUID" | grep -o '"status":[0-9]*'
```

Expected: `"status":1`, `2`, `3` o `4` (subido / en proceso / terminado). `0` significa que el archivo no llegó.

- [ ] **Step 6: (Recomendado) comprobar la fórmula del token de reproducción**

Solo si la biblioteca ya tiene activada «Embed view token authentication» y el estado del paso 5 es `4`:

```bash
EXP=$(( $(date +%s) + 900 ))
TOKEN=$(printf '%s' "$BUNNY_TOKEN_KEY$GUID$EXP" | shasum -a 256 | cut -d' ' -f1)
curl -s -o /dev/null -w 'con token: %{http_code}\n' "https://player.mediadelivery.net/embed/$BUNNY_LIBRARY_ID/$GUID?token=$TOKEN&expires=$EXP"
curl -s -o /dev/null -w 'sin token: %{http_code}\n' "https://player.mediadelivery.net/embed/$BUNNY_LIBRARY_ID/$GUID"
```

Expected: `con token: 200` y `sin token: 403` (o distinto de 200).

- [ ] **Step 7: Limpiar**

```bash
curl -s -o /dev/null -w '%{http_code}\n' -X DELETE -H "AccessKey: $BUNNY_API_KEY" "https://video.bunnycdn.com/library/$BUNNY_LIBRARY_ID/videos/$GUID"
kill %1 2>/dev/null; rm -rf "$TMPDIR/bunny-spike"
```

- [ ] **Step 8: Veredicto y ramificación**

- **APROBADO** (pasos 3, 4 y 5 cumplen todos los criterios): el resto del plan sigue tal cual.
- **FALLIDO** (cualquier criterio de 3–5 falla): **el resto del plan queda bloqueado**. No se implementa nada más hasta que el usuario elija, con estos datos delante:
  1. **Worker de Cloudflare como pasarela TUS** en `upload.<dominio-base>`: el navegador sube al Worker (mismo sitio, CORS propio) y el Worker reenvía en *streaming* a `video.bunnycdn.com/tusupload` con las mismas cabeceras firmadas. Ningún byte pasa por el backend (sí por el borde de Cloudflare); límite de 100 MB por petición del plan de Workers ⇒ `chunkSize` de `tus-js-client` ≤ 50 MB; requiere enmendar ADR-0025/0027, un `wrangler.upload.jsonc` y una tarea nueva entre la 1 y la 2. Las Tasks 20 y 28 cambian solo el `endpoint`.
  2. **Pedir a Bunny** (soporte) que habilite CORS para `*.aulasvirtuales.cloud` y los dominios propios: sin coste de arquitectura, pero sin plazo y sin cubrir dominios nuevos de forma automática.
  3. **Posponer Bunny**: la plataforma sigue con YouTube (Fase 1) y este plan se congela.
- **Registro** en `memory/knowledge/aprendizajes.md` (en ambos casos), al final:

```markdown
## 2026-10-07 (spike TUS Bunny)
- Preflight `OPTIONS https://video.bunnycdn.com/tusupload` desde `<origen>`: <estado>, `Access-Control-Allow-Origin: <valor>`, métodos `<valor>`, cabeceras `<valor>`, `Access-Control-Expose-Headers: <valor>`.
- Subida real con `tus-js-client@4.3.1` desde `http://spike.localhost:8787`: <OK/fallo y motivo>; reanudación tras corte de red: <OK/fallo>.
- Token de reproducción `SHA256_HEX(tokenKey + videoId + expires)`: <200/403 o no comprobado>.
- Veredicto: <APROBADO / FALLIDO → alternativa elegida por el usuario>.
```

- [ ] **Step 9: Commit**

```bash
git add memory/knowledge/aprendizajes.md
git commit -m "docs: resultado del spike de CORS de TUS contra Bunny Stream

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 2: Migración V12 y búsqueda de institución para el webhook (probada con un dueño no superusuario)

**Files:**
- Create: `backend/src/main/resources/db/migration/V12__media_bunny.sql`
- Create: `backend/src/test/java/cloud/aulasvirtuales/lms/media/internal/MediaVideoTenantLookupRlsTest.java`
- Modify: `backend/src/test/java/cloud/aulasvirtuales/lms/RlsInvariantTest.java` (constante `EXPECTED`, l. 22-24 hoy; tras el Plan 1 incluye `media_video`, `course_section`, `course_item`, `tenant_quota`)
- Modify: `backend/src/test/java/cloud/aulasvirtuales/lms/backup/internal/BackupFlowTest.java` (`excluded` de `everyTenantTableIsEitherBackedUpOrExplicitlyExcluded`, l. 305-309 hoy; tras el Plan 1 termina en `"tenant_quota");`)

**Interfaces:**
- Consumes: `media_video` (V11), `tenant`, `app_current_tenant()` (V1); rol `aulas_app` creado por `db-test-app-role.sql`; `spring.flyway.url|user|password` (superusuario del contenedor).
- Produces: tablas `media_collection` (RLS) y `media_remote_deletion` (global); índice `media_video_stale_upload_idx`; política `definer_lookup ON media_video FOR SELECT`; función `media_video_tenant(p_external_id text) RETURNS uuid` `SECURITY DEFINER`.

**Por qué este test:** en Testcontainers Flyway corre como superusuario y los superusuarios ignoran la RLS incluso con `FORCE`, así que un `SECURITY DEFINER` «funciona» en los tests y falla en producción, donde el dueño es `aulas` (`NOSUPERUSER`, ver la consecuencia de V7 en [[0019-tokens-tema-v2]] y el aprendizaje del backfill de V9). El test crea una base nueva cuyo dueño es un rol `NOSUPERUSER NOBYPASSRLS`, migra con ese rol y consulta con `aulas_app`.

- [ ] **Step 1: Escribir el test que falla**

```java
package cloud.aulasvirtuales.lms.media.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * La función media_video_tenant debe resolver la institución de un vídeo de Bunny en producción, donde el dueño de las tablas
 * NO es superusuario y FORCE ROW LEVEL SECURITY también le aplica. Se reproduce con una base propia migrada por un dueño
 * NOSUPERUSER NOBYPASSRLS y consultada con el rol de runtime aulas_app.
 */
class MediaVideoTenantLookupRlsTest extends AbstractIntegrationTest {

    static final String OWNER = "media_owner_nosuper";

    @Autowired Environment env;

    DriverManagerDataSource admin;
    DriverManagerDataSource owner;
    DriverManagerDataSource app;
    String database;

    @BeforeEach
    void databaseOwnedByANonSuperuser() {
        String url = env.getRequiredProperty("spring.flyway.url");
        admin = new DriverManagerDataSource(url, env.getRequiredProperty("spring.flyway.user"), env.getRequiredProperty("spring.flyway.password"));
        JdbcTemplate su = new JdbcTemplate(admin);
        su.execute("DO $$ BEGIN IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = '" + OWNER + "') THEN "
                + "CREATE ROLE " + OWNER + " LOGIN PASSWORD 'owner' NOSUPERUSER NOBYPASSRLS; END IF; END $$");
        database = "rls_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        su.execute("CREATE DATABASE " + database + " OWNER " + OWNER);
        String dbUrl = url.replaceFirst("(jdbc:postgresql://[^/]+/)[^?]*", "$1" + database);
        owner = new DriverManagerDataSource(dbUrl, OWNER, "owner");
        JdbcTemplate o = new JdbcTemplate(owner);
        o.execute("GRANT USAGE ON SCHEMA public TO aulas_app");
        o.execute("ALTER DEFAULT PRIVILEGES IN SCHEMA public GRANT SELECT, INSERT, UPDATE, DELETE ON TABLES TO aulas_app");
        Flyway.configure().dataSource(owner).locations("classpath:db/migration").load().migrate();
        app = new DriverManagerDataSource(dbUrl, "aulas_app", "aulas_app");
    }

    @AfterEach
    void dropDatabase() {
        new JdbcTemplate(admin).execute("DROP DATABASE IF EXISTS " + database + " WITH (FORCE)");
    }

    UUID tenant(String slug) {
        UUID id = UUID.randomUUID();
        new JdbcTemplate(owner).update("INSERT INTO tenant(id, slug, name, status) VALUES (?, ?, ?, 'ACTIVE')", id, slug, slug);
        return id;
    }

    /** El dueño también está sujeto a la RLS: inserta con su institución fijada en la transacción. */
    void bunnyVideo(UUID tenant, String guid) {
        JdbcTemplate o = new JdbcTemplate(owner);
        new TransactionTemplate(new JdbcTransactionManager(owner)).executeWithoutResult(s -> {
            o.queryForObject("SELECT set_config('app.tenant_id', ?, true)", String.class, tenant.toString());
            o.update("INSERT INTO media_video(id, tenant_id, provider, external_id, title, status) VALUES (?, ?, 'BUNNY', ?, 'V', 'PROCESSING')",
                    UUID.randomUUID(), tenant, guid);
        });
    }

    Integer countAs(UUID tenant) {
        JdbcTemplate a = new JdbcTemplate(app);
        return new TransactionTemplate(new JdbcTransactionManager(app)).execute(s -> {
            if (tenant != null) a.queryForObject("SELECT set_config('app.tenant_id', ?, true)", String.class, tenant.toString());
            return a.queryForObject("SELECT count(*) FROM media_video", Integer.class);
        });
    }

    @Test
    void theOwnerIsReallyNotASuperuser() {
        assertThat(new JdbcTemplate(owner).queryForObject(
                "SELECT rolsuper OR rolbypassrls FROM pg_roles WHERE rolname = current_user", Boolean.class)).isFalse();
    }

    @Test
    void theRuntimeRoleResolvesTheInstitutionWithoutSeeingOtherRows() {
        UUID a = tenant("rls-a");
        UUID b = tenant("rls-b");
        String guidA = UUID.randomUUID().toString();
        String guidB = UUID.randomUUID().toString();
        bunnyVideo(a, guidA);
        bunnyVideo(b, guidB);

        JdbcTemplate runtime = new JdbcTemplate(app);
        assertThat(runtime.queryForObject("SELECT media_video_tenant(?)", UUID.class, guidA)).isEqualTo(a);
        assertThat(runtime.queryForObject("SELECT media_video_tenant(?)", UUID.class, guidB)).isEqualTo(b);
        assertThat(runtime.queryForObject("SELECT media_video_tenant(?)", UUID.class, UUID.randomUUID().toString())).isNull();

        assertThat(countAs(null)).isZero();                 // sin institución, aulas_app no ve nada
        assertThat(countAs(a)).isEqualTo(1);                // con la suya, solo lo suyo
        assertThat(countAs(b)).isEqualTo(1);
    }

    @Test
    void withoutTheDefinerPolicyASecurityDefinerAloneSeesNothing() {
        UUID a = tenant("rls-c");
        String guid = UUID.randomUUID().toString();
        bunnyVideo(a, guid);
        new JdbcTemplate(owner).execute("DROP POLICY definer_lookup ON media_video");
        assertThat(new JdbcTemplate(app).queryForObject("SELECT media_video_tenant(?)", UUID.class, guid)).isNull();
    }
}
```

- [ ] **Step 2: Ejecutarlo y ver que falla**

Run: `cd backend && ./mvnw -q test -Dtest=MediaVideoTenantLookupRlsTest`
Expected: FAIL — `function media_video_tenant(unknown) does not exist` (y `policy "definer_lookup" … does not exist` en el tercer test).

- [ ] **Step 3: Escribir la migración**

`V12__media_bunny.sql`:

```sql
-- Material de curso, fase 2: Bunny Stream (spec docs/superpowers/specs/2026-10-07-material-de-curso-y-bunny-diseno.md §5).
-- Colección de Bunny por institución, cola global de borrados remotos y búsqueda de la institución de un vídeo para el webhook.
-- Sin GRANT: el rol de runtime recibe DML por las default privileges de init (como V9 y V11).

-- ---------------------------------------------------------------- colección de Bunny de cada institución
-- Una biblioteca para toda la plataforma y una colección por institución; si cambia la biblioteca se crea otra colección.
CREATE TABLE media_collection (
  tenant_id     uuid PRIMARY KEY REFERENCES tenant(id) ON DELETE CASCADE,
  library_id    text NOT NULL CHECK (library_id ~ '^[0-9]{1,12}$'),
  collection_id text NOT NULL CHECK (length(collection_id) BETWEEN 1 AND 64),
  created_at    timestamptz NOT NULL DEFAULT now()
);
ALTER TABLE media_collection ENABLE ROW LEVEL SECURITY;
ALTER TABLE media_collection FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON media_collection
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

-- ---------------------------------------------------------------- borrados pendientes en Bunny (global: solo biblioteca y GUID)
-- Borrar un ítem nunca espera a Bunny: la fila se procesa con reintentos y espera exponencial (tarea de media).
CREATE TABLE media_remote_deletion (
  id              uuid PRIMARY KEY,
  library_id      text NOT NULL,
  external_id     text NOT NULL,
  attempts        int NOT NULL DEFAULT 0 CHECK (attempts >= 0),
  next_attempt_at timestamptz NOT NULL DEFAULT now(),
  last_error      text CHECK (last_error IS NULL OR length(last_error) <= 200),
  created_at      timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT media_remote_deletion_uq UNIQUE (library_id, external_id)
);
CREATE INDEX media_remote_deletion_due_idx ON media_remote_deletion(next_attempt_at);

-- ---------------------------------------------------------------- subidas abandonadas (limpieza a las 48 h)
CREATE INDEX media_video_stale_upload_idx ON media_video(created_at)
  WHERE provider = 'BUNNY' AND status IN ('CREATED','UPLOADING');

-- ---------------------------------------------------------------- institución de un vídeo para el webhook (llega sin host)
-- Con FORCE ROW LEVEL SECURITY y un dueño que no es superusuario (producción migra con `aulas`), una función SECURITY DEFINER
-- sigue sujeta a tenant_isolation y no vería filas de ninguna institución. Esta política solo la cumple el dueño de la tabla
-- (dentro de la función current_user es el dueño); aulas_app nunca la cumple. Las políticas permisivas se combinan con OR.
CREATE POLICY definer_lookup ON media_video FOR SELECT
  USING (current_user = (SELECT pg_get_userbyid(c.relowner) FROM pg_class c WHERE c.oid = 'public.media_video'::regclass));

-- Devuelve solo el tenant_id de un GUID de Bunny (los GUID no son adivinables); nada más sale de la tabla.
CREATE FUNCTION media_video_tenant(p_external_id text) RETURNS uuid
  LANGUAGE sql STABLE SECURITY DEFINER
  SET search_path = pg_catalog, public
AS $$
  SELECT tenant_id FROM public.media_video WHERE provider = 'BUNNY' AND external_id = p_external_id
$$;
```

- [ ] **Step 4: Registrar la tabla nueva en la RLS esperada y en las exclusiones del respaldo**

En `RlsInvariantTest.java`, añade `"media_collection"` al `Set.of(...)` de `EXPECTED` (tras `"tenant_quota"`).

En `BackupFlowTest#everyTenantTableIsEitherBackedUpOrExplicitlyExcluded`, la última línea de `excluded` pasa a:

```java
                "tenant_quota",                            // cuota fijada por la plataforma: restaurar un respaldo no debe cambiarla
                "media_collection");                       // referencia a la biblioteca de Bunny de la plataforma; se recrea sola
```

- [ ] **Step 5: Ejecutar y ver que pasa**

Run: `cd backend && ./mvnw -q test -Dtest='MediaVideoTenantLookupRlsTest,RlsInvariantTest,BackupFlowTest,MaterialSchemaTest'`
Expected: PASS (3 + 1 + 12 + 7 tests).

- [ ] **Step 6: Commit**

```bash
git add backend/src/main/resources/db/migration/V12__media_bunny.sql \
  backend/src/test/java/cloud/aulasvirtuales/lms/media/internal/MediaVideoTenantLookupRlsTest.java \
  backend/src/test/java/cloud/aulasvirtuales/lms/RlsInvariantTest.java \
  backend/src/test/java/cloud/aulasvirtuales/lms/backup/internal/BackupFlowTest.java
git commit -m "feat(backend): V12 con colección por institución, cola de borrados y búsqueda de institución para el webhook de Bunny

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 3: Códigos de error de vídeo

**Files:**
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/shared/error/ErrorCode.java` (antes de `INTERNAL_ERROR`, hoy l. 35; tras el Plan 1 va después de `LINK_INVALID`)
- Modify: `backend/src/main/resources/messages.properties`, `backend/src/main/resources/messages_en.properties` (al final)
- Modify: `backend/src/test/java/cloud/aulasvirtuales/lms/support/ProbeController.java` (endpoint nuevo junto a `quota()` del Plan 1)
- Modify: `backend/src/test/java/cloud/aulasvirtuales/lms/shared/error/ProblemAdviceTest.java` (test nuevo)

**Interfaces:**
- Consumes: `DomainException`, `ProblemAdvice.handleDomain` (Plan 1, Task 2).
- Produces: `ErrorCode.MEDIA_NOT_CONFIGURED` (409, `error.media.not-configured`), `ErrorCode.VIDEO_NOT_READY` (409, `error.media.video-not-ready`), `ErrorCode.MEDIA_PROVIDER_ERROR` (502, `error.media.provider`, argumento = código HTTP de Bunny).

- [ ] **Step 1: Escribir el test que falla**

`ProbeController.java`:

```java
    @GetMapping("/api/public/probe/media")
    public String media(@RequestParam String kind) {
        throw switch (kind) {
            case "config" -> new DomainException(ErrorCode.MEDIA_NOT_CONFIGURED);
            case "ready" -> new DomainException(ErrorCode.VIDEO_NOT_READY);
            default -> new DomainException(ErrorCode.MEDIA_PROVIDER_ERROR, 503);
        };
    }
```

(import `org.springframework.web.bind.annotation.RequestParam` si falta).

`ProblemAdviceTest.java`:

```java
    @Test
    void mediaErrorsHaveStableCodesAndStatuses() {
        assertThat(mvc.get().uri("/api/public/probe/media?kind=config").header("Host", "aulasvirtuales.cloud"))
                .hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("MEDIA_NOT_CONFIGURED");
        assertThat(mvc.get().uri("/api/public/probe/media?kind=ready").header("Host", "aulasvirtuales.cloud"))
                .hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("VIDEO_NOT_READY");
        var provider = mvc.get().uri("/api/public/probe/media?kind=provider").header("Host", "aulasvirtuales.cloud").header("Accept-Language", "es");
        assertThat(provider).hasStatus(502).bodyJson().extractingPath("$.code").isEqualTo("MEDIA_PROVIDER_ERROR");
        assertThat(mvc.get().uri("/api/public/probe/media?kind=provider").header("Host", "aulasvirtuales.cloud").header("Accept-Language", "es"))
                .bodyJson().extractingPath("$.detail").asString().contains("503");
    }
```

- [ ] **Step 2: Ejecutarlo y ver que falla**

Run: `cd backend && ./mvnw -q test -Dtest=ProblemAdviceTest`
Expected: FAIL de compilación — `cannot find symbol: variable MEDIA_NOT_CONFIGURED`.

- [ ] **Step 3: Implementación mínima**

`ErrorCode.java`, antes de `INTERNAL_ERROR(...)`:

```java
    MEDIA_NOT_CONFIGURED(HttpStatus.CONFLICT, "error.media.not-configured"),
    VIDEO_NOT_READY(HttpStatus.CONFLICT, "error.media.video-not-ready"),
    MEDIA_PROVIDER_ERROR(HttpStatus.BAD_GATEWAY, "error.media.provider"),
```

`messages.properties` (al final):

```properties
error.media.not-configured=La biblioteca de vídeo (Bunny Stream) no está configurada en esta plataforma.
error.media.video-not-ready=El vídeo todavía no está listo para reproducirse.
error.media.provider=La biblioteca de vídeo no respondió correctamente (código {0}).
```

`messages_en.properties` (al final):

```properties
error.media.not-configured=The video library (Bunny Stream) is not configured on this platform.
error.media.video-not-ready=The video is not ready to play yet.
error.media.provider=The video library did not respond correctly (code {0}).
```

- [ ] **Step 4: Ejecutar y ver que pasa**

Run: `cd backend && ./mvnw -q test -Dtest='ProblemAdviceTest,MessageBundlesTest'`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add backend/src/main/java/cloud/aulasvirtuales/lms/shared/error/ErrorCode.java backend/src/main/resources/messages*.properties \
  backend/src/test/java/cloud/aulasvirtuales/lms/support/ProbeController.java \
  backend/src/test/java/cloud/aulasvirtuales/lms/shared/error/ProblemAdviceTest.java
git commit -m "feat(backend): errores de vídeo sin configurar, no listo y fallo del proveedor

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 4: Ajustes de Bunny y cuotas de vídeo por defecto

**Files:**
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/settings/SettingKeys.java` (tras `MATERIAL_DEFAULTS` del Plan 1, Task 7)
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/settings/internal/SettingRegistry.java` (`DEFINITIONS` con `Map.ofEntries` del Plan 1; patrones nuevos junto a `CREDENTIAL`, hoy l. 17-19)
- Modify: `backend/src/test/java/cloud/aulasvirtuales/lms/settings/internal/SettingRegistryTest.java` (tests nuevos)

**Interfaces:**
- Consumes: `SettingRegistry.def(...)`, `SettingRegistry::bytes`, `CREDENTIAL` (Plan 1).
- Produces: `SettingKeys.BUNNY_LIBRARY_ID = "media.bunny.library_id"`, `BUNNY_API_KEY = "media.bunny.api_key"`, `BUNNY_TOKEN_KEY = "media.bunny.token_key"`, `BUNNY_READONLY_KEY = "media.bunny.readonly_key"`, `BUNNY_CDN_HOST = "media.bunny.cdn_host"`, `List<String> BUNNY`; `MATERIAL_DEFAULT_VIDEO_BYTES_LIMIT = "material.default.video_bytes_limit"`, `MATERIAL_DEFAULT_MAX_VIDEO_BYTES = "material.default.max_video_bytes"`, ambos dentro de `MATERIAL_DEFAULTS` (que pasa a tener 4 claves).

- [ ] **Step 1: Escribir los tests que fallan**

```java
    @Test
    void bunnyKeysAreRegisteredWithTheirSecrecy() {
        assertThat(SettingKeys.BUNNY).containsExactly(SettingKeys.BUNNY_LIBRARY_ID, SettingKeys.BUNNY_API_KEY, SettingKeys.BUNNY_TOKEN_KEY,
                SettingKeys.BUNNY_READONLY_KEY, SettingKeys.BUNNY_CDN_HOST);
        assertThat(SettingRegistry.require(SettingKeys.BUNNY_API_KEY).secret()).isTrue();
        assertThat(SettingRegistry.require(SettingKeys.BUNNY_TOKEN_KEY).secret()).isTrue();
        assertThat(SettingRegistry.require(SettingKeys.BUNNY_READONLY_KEY).secret()).isTrue();
        assertThat(SettingRegistry.require(SettingKeys.BUNNY_LIBRARY_ID).secret()).isFalse();
        assertThat(SettingRegistry.require(SettingKeys.BUNNY_CDN_HOST).secret()).isFalse();
    }

    @Test
    void bunnyValuesAreValidated() {
        assertThat(err(SettingKeys.BUNNY_LIBRARY_ID, "12345")).isNull();
        assertThat(err(SettingKeys.BUNNY_LIBRARY_ID, "12a45")).isNotNull();
        assertThat(err(SettingKeys.BUNNY_LIBRARY_ID, "1234567890123")).isNotNull();
        assertThat(err(SettingKeys.BUNNY_API_KEY, "abcd-1234-efgh")).isNull();
        assertThat(err(SettingKeys.BUNNY_API_KEY, "corta")).isNotNull();
        assertThat(err(SettingKeys.BUNNY_TOKEN_KEY, "con espacio dentro")).isNotNull();
        assertThat(err(SettingKeys.BUNNY_CDN_HOST, "vz-1234abcd-567.b-cdn.net")).isNull();
        assertThat(err(SettingKeys.BUNNY_CDN_HOST, "https://vz-1.b-cdn.net")).isNotNull();
        assertThat(err(SettingKeys.BUNNY_CDN_HOST, "vz-1.b-cdn.net/ruta")).isNotNull();
        assertThat(err(SettingKeys.BUNNY_CDN_HOST, "localhost")).isNotNull();
    }

    @Test
    void videoQuotaDefaultsArePartOfTheMaterialDefaults() {
        assertThat(SettingKeys.MATERIAL_DEFAULTS).contains(SettingKeys.MATERIAL_DEFAULT_VIDEO_BYTES_LIMIT, SettingKeys.MATERIAL_DEFAULT_MAX_VIDEO_BYTES);
        assertThat(err(SettingKeys.MATERIAL_DEFAULT_VIDEO_BYTES_LIMIT, "53687091200")).isNull();
        assertThat(err(SettingKeys.MATERIAL_DEFAULT_MAX_VIDEO_BYTES, "0")).isNotNull();
    }
```

- [ ] **Step 2: Ejecutarlos y ver que fallan**

Run: `cd backend && ./mvnw -q test -Dtest=SettingRegistryTest`
Expected: FAIL de compilación — `cannot find symbol: variable BUNNY`.

- [ ] **Step 3: Implementación mínima**

`SettingKeys.java` — sustituye el bloque del material del Plan 1 por:

```java
    // Cuotas por defecto del material de curso (bytes).
    public static final String MATERIAL_DEFAULT_FILE_BYTES_LIMIT = "material.default.file_bytes_limit";
    public static final String MATERIAL_DEFAULT_MAX_FILE_BYTES = "material.default.max_file_bytes";
    public static final String MATERIAL_DEFAULT_VIDEO_BYTES_LIMIT = "material.default.video_bytes_limit";
    public static final String MATERIAL_DEFAULT_MAX_VIDEO_BYTES = "material.default.max_video_bytes";

    public static final List<String> MATERIAL_DEFAULTS = List.of(MATERIAL_DEFAULT_FILE_BYTES_LIMIT, MATERIAL_DEFAULT_MAX_FILE_BYTES,
            MATERIAL_DEFAULT_VIDEO_BYTES_LIMIT, MATERIAL_DEFAULT_MAX_VIDEO_BYTES);

    // Bunny Stream (spec de material §5): una biblioteca para toda la plataforma.
    public static final String BUNNY_LIBRARY_ID = "media.bunny.library_id";
    public static final String BUNNY_API_KEY = "media.bunny.api_key";          // AccessKey de la API y firma TUS
    public static final String BUNNY_TOKEN_KEY = "media.bunny.token_key";      // autenticación por token del reproductor
    public static final String BUNNY_READONLY_KEY = "media.bunny.readonly_key"; // secreto del HMAC del webhook
    public static final String BUNNY_CDN_HOST = "media.bunny.cdn_host";        // miniaturas

    public static final List<String> BUNNY = List.of(BUNNY_LIBRARY_ID, BUNNY_API_KEY, BUNNY_TOKEN_KEY, BUNNY_READONLY_KEY, BUNNY_CDN_HOST);
```

`SettingRegistry.java` — patrones nuevos junto a `CREDENTIAL`:

```java
    private static final Pattern LIBRARY_ID = Pattern.compile("^[0-9]{1,12}$");
    /** Host DNS sin esquema, puerto ni ruta y con al menos un punto (p. ej. vz-1234abcd-567.b-cdn.net). */
    private static final Pattern HOSTNAME = Pattern.compile("^(?=.{1,253}$)[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?(?:\\.[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?)+$");
```

y estas entradas al final de `Map.ofEntries(...)` (tras las dos del material del Plan 1):

```java
            def(SettingKeys.MATERIAL_DEFAULT_VIDEO_BYTES_LIMIT, false, SettingRegistry::bytes),
            def(SettingKeys.MATERIAL_DEFAULT_MAX_VIDEO_BYTES, false, SettingRegistry::bytes),
            def(SettingKeys.BUNNY_LIBRARY_ID, false, v -> LIBRARY_ID.matcher(v).matches() ? null : "id de biblioteca no válido"),
            def(SettingKeys.BUNNY_API_KEY, true, v -> CREDENTIAL.matcher(v).matches() ? null : "clave API no válida"),
            def(SettingKeys.BUNNY_TOKEN_KEY, true, v -> CREDENTIAL.matcher(v).matches() ? null : "clave de token no válida"),
            def(SettingKeys.BUNNY_READONLY_KEY, true, v -> CREDENTIAL.matcher(v).matches() ? null : "clave de solo lectura no válida"),
            def(SettingKeys.BUNNY_CDN_HOST, false, v -> HOSTNAME.matcher(v).matches() ? null : "host del CDN no válido (sin https:// ni ruta)"));
```

- [ ] **Step 4: Ejecutar y ver que pasa**

Run: `cd backend && ./mvnw -q test -Dtest='SettingRegistryTest,PlatformSettingServiceTest,MaterialQuotaFlowTest'`
Expected: PASS (`MaterialQuotaFlowTest` limpia ahora las 4 claves de `MATERIAL_DEFAULTS` en su `@AfterEach`).

- [ ] **Step 5: Commit**

```bash
git add backend/src/main/java/cloud/aulasvirtuales/lms/settings backend/src/test/java/cloud/aulasvirtuales/lms/settings/internal/SettingRegistryTest.java
git commit -m "feat(backend): ajustes cifrados de Bunny Stream y cuotas de vídeo por defecto

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 5: Firmas de Bunny y mapeo de estados (funciones puras)

**Files:**
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/media/internal/{BunnySignatures,BunnyStatus}.java`
- Create: `backend/src/test/java/cloud/aulasvirtuales/lms/media/internal/{BunnySignaturesTest,BunnyStatusTest}.java`

**Interfaces:**
- Consumes: `VideoStatus` (Plan 1).
- Produces: `BunnySignatures.tusSignature(String libraryId, String apiKey, long expire, String videoId) → String`, `playbackToken(String tokenKey, String videoId, long expires) → String`, `hmacSha256Hex(String key, byte[] body) → String` (hex en minúsculas); `BunnyStatus.fromApi(int code) → Optional<VideoStatus>`.

Los vectores de los tests se calcularon fuera de la implementación (2026-10-07):

```text
printf '%s' "12345test-api-key-000017672256008f1c2b9e-0000-4000-8000-000000000001" | shasum -a 256
→ ebdd1ce240925dbba1c02dc9c4da42cc69043bc6c34aacd457c498abb818aed1
printf '%s' "test-token-key-00008f1c2b9e-0000-4000-8000-0000000000011767226500" | shasum -a 256
→ 6675f06ee357862b4e7abef8bdd189dc0673c926cfaf94a2824d8eb8fba4af26
printf '%s' '{"VideoLibraryId":12345,"VideoGuid":"8f1c2b9e-0000-4000-8000-000000000001","Status":3}' | openssl dgst -sha256 -hmac test-readonly-key-0000
→ 4ea6d58f7a8967d0c862993f3b7e64dfec7e51bce298b0585a147a14481ddb58
(mismo JSON con un espacio tras cada «:» y «,») → ff23fb2353ab71c0508d97bcc42620f492db26eb34f20cacf2222a98d88f433e
```

- [ ] **Step 1: Escribir los tests que fallan**

`BunnySignaturesTest.java`:

```java
package cloud.aulasvirtuales.lms.media.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

/** Vectores calculados con shasum/openssl (ver el plan de la fase 2, Task 5): no se derivan de la implementación. */
class BunnySignaturesTest {

    static final String GUID = "8f1c2b9e-0000-4000-8000-000000000001";

    @Test
    void tusSignatureIsSha256OfLibraryKeyExpireAndVideo() {
        assertThat(BunnySignatures.tusSignature("12345", "test-api-key-0000", 1_767_225_600L, GUID))
                .isEqualTo("ebdd1ce240925dbba1c02dc9c4da42cc69043bc6c34aacd457c498abb818aed1");
    }

    @Test
    void playbackTokenIsSha256OfTokenKeyVideoAndExpires() {
        assertThat(BunnySignatures.playbackToken("test-token-key-0000", GUID, 1_767_226_500L))
                .isEqualTo("6675f06ee357862b4e7abef8bdd189dc0673c926cfaf94a2824d8eb8fba4af26");
    }

    @Test
    void webhookHmacCoversTheExactBytes() {
        byte[] compact = "{\"VideoLibraryId\":12345,\"VideoGuid\":\"8f1c2b9e-0000-4000-8000-000000000001\",\"Status\":3}".getBytes(StandardCharsets.UTF_8);
        byte[] spaced = "{\"VideoLibraryId\": 12345, \"VideoGuid\": \"8f1c2b9e-0000-4000-8000-000000000001\", \"Status\": 3}".getBytes(StandardCharsets.UTF_8);
        assertThat(BunnySignatures.hmacSha256Hex("test-readonly-key-0000", compact))
                .isEqualTo("4ea6d58f7a8967d0c862993f3b7e64dfec7e51bce298b0585a147a14481ddb58");
        assertThat(BunnySignatures.hmacSha256Hex("test-readonly-key-0000", spaced))
                .isEqualTo("ff23fb2353ab71c0508d97bcc42620f492db26eb34f20cacf2222a98d88f433e");
    }
}
```

`BunnyStatusTest.java`:

```java
package cloud.aulasvirtuales.lms.media.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.media.VideoStatus;
import org.junit.jupiter.api.Test;

/** Solo se interpreta el estado de la API (spec §5): los códigos del webhook (3 = terminado) no coinciden con estos. */
class BunnyStatusTest {

    @Test
    void mapsEveryDocumentedApiCode() {
        assertThat(BunnyStatus.fromApi(0)).contains(VideoStatus.CREATED);
        for (int processing : new int[]{1, 2, 3, 7, 8}) assertThat(BunnyStatus.fromApi(processing)).as("%d", processing).contains(VideoStatus.PROCESSING);
        assertThat(BunnyStatus.fromApi(4)).contains(VideoStatus.READY);
        assertThat(BunnyStatus.fromApi(5)).contains(VideoStatus.FAILED);
        assertThat(BunnyStatus.fromApi(6)).contains(VideoStatus.FAILED);
    }

    @Test
    void unknownCodesChangeNothing() {
        assertThat(BunnyStatus.fromApi(-1)).isEmpty();
        assertThat(BunnyStatus.fromApi(9)).isEmpty();
        assertThat(BunnyStatus.fromApi(42)).isEmpty();
    }
}
```

- [ ] **Step 2: Ejecutarlos y ver que fallan**

Run: `cd backend && ./mvnw -q test -Dtest='BunnySignaturesTest,BunnyStatusTest'`
Expected: FAIL de compilación — `cannot find symbol: class BunnySignatures` / `BunnyStatus`.

- [ ] **Step 3: Implementación mínima**

`BunnySignatures.java`:

```java
package cloud.aulasvirtuales.lms.media.internal;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** Firmas de Bunny Stream (spec §5). Todas en hex minúsculas; las claves nunca salen de aquí ni se registran. */
public final class BunnySignatures {
    private static final HexFormat HEX = HexFormat.of();

    private BunnySignatures() { }

    /** Firma de la subida TUS: SHA256_HEX(libraryId + apiKey + expire + videoId). */
    public static String tusSignature(String libraryId, String apiKey, long expire, String videoId) {
        return sha256Hex(libraryId + apiKey + expire + videoId);
    }

    /** Token del reproductor con autenticación por token: SHA256_HEX(tokenKey + videoId + expires). */
    public static String playbackToken(String tokenKey, String videoId, long expires) {
        return sha256Hex(tokenKey + videoId + expires);
    }

    /** HMAC-SHA256 del cuerpo EXACTO del webhook con la clave de solo lectura. */
    public static String hmacSha256Hex(String key, byte[] body) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HEX.formatHex(mac.doFinal(body));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HmacSHA256 no disponible", e);
        }
    }

    static String sha256Hex(String value) {
        try {
            return HEX.formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("SHA-256 no disponible", e);
        }
    }
}
```

`BunnyStatus.java`:

```java
package cloud.aulasvirtuales.lms.media.internal;

import cloud.aulasvirtuales.lms.media.VideoStatus;
import java.util.Optional;

/** Estado de la API de Bunny → estado propio (spec §5). Un código desconocido no cambia nada. */
final class BunnyStatus {
    private BunnyStatus() { }

    static Optional<VideoStatus> fromApi(int code) {
        return switch (code) {
            case 0 -> Optional.of(VideoStatus.CREATED);
            case 1, 2, 3, 7, 8 -> Optional.of(VideoStatus.PROCESSING);   // Uploaded, Processing, Transcoding, JIT
            case 4 -> Optional.of(VideoStatus.READY);                     // Finished
            case 5, 6 -> Optional.of(VideoStatus.FAILED);                 // Error, UploadFailed
            default -> Optional.empty();
        };
    }
}
```

- [ ] **Step 4: Ejecutar y ver que pasa**

Run: `cd backend && ./mvnw -q test -Dtest='BunnySignaturesTest,BunnyStatusTest'`
Expected: PASS (3 + 2 tests).

- [ ] **Step 5: Commit**

```bash
git add backend/src/main/java/cloud/aulasvirtuales/lms/media/internal/BunnySignatures.java \
  backend/src/main/java/cloud/aulasvirtuales/lms/media/internal/BunnyStatus.java \
  backend/src/test/java/cloud/aulasvirtuales/lms/media/internal/BunnySignaturesTest.java \
  backend/src/test/java/cloud/aulasvirtuales/lms/media/internal/BunnyStatusTest.java
git commit -m "feat(backend): firmas TUS, token de reproducción, HMAC del webhook y mapeo de estados de Bunny

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 6: Configuración y cliente HTTP de Bunny, y Bunny simulado para los tests

**Files:**
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/media/internal/{BunnyProperties,BunnyConfig,BunnyConfigProvider,BunnyVideo,BunnyException,BunnyHttpClient}.java`
- Create: `backend/src/test/java/cloud/aulasvirtuales/lms/support/{FakeBunny,BunnyTestSettings}.java`
- Create: `backend/src/test/java/cloud/aulasvirtuales/lms/media/internal/BunnyHttpClientTest.java`
- Modify: `backend/src/test/java/cloud/aulasvirtuales/lms/AbstractIntegrationTest.java` (método `containerProps`, l. 39-56: una línea al principio)
- Modify: `backend/src/main/resources/application.yml` (bloque `app.media` del Plan 1, tras `youtube:`)
- Modify: `backend/src/test/resources/application-test.yml` (bloque `app.media` del Plan 1)

**Interfaces:**
- Consumes: `PlatformSettings.snapshot()`, `SettingKeys.BUNNY_*` (Task 4); `DomainException`, `ErrorCode.MEDIA_NOT_CONFIGURED` (Task 3); bean `tools.jackson.databind.ObjectMapper`.
- Produces:
  - `@ConfigurationProperties("app.media.bunny") record BunnyProperties(String apiBaseUrl, String tusEndpoint, String playerBaseUrl, String webhookBaseUrl, Duration connectTimeout, Duration requestTimeout, Duration uploadSignatureTtl, Duration playbackTtl, Duration pollMinAge)` con `webhookUrl()`.
  - `record BunnyConfig(String libraryId, String apiKey, String tokenKey, String readonlyKey, String cdnHost)` con `isConfigured()`, `canSignPlayback()`, `canVerifyWebhooks()`, `cdnOrigin()`, `withProposed(...)` y `toString()` sin claves.
  - `BunnyConfigProvider.current() → BunnyConfig`, `require() → BunnyConfig` (409 `MEDIA_NOT_CONFIGURED`).
  - `record BunnyVideo(String guid, int status, int length, long storageSize, int encodeProgress, String thumbnailFileName)`; `BunnyException(int status, String message)` con `status()` (0 = red/tiempo).
  - `BunnyHttpClient`: `createCollection(BunnyConfig, String name) → String`, `countCollections(BunnyConfig) → long`, `createVideo(BunnyConfig, String title, String collectionId) → String`, `getVideo(BunnyConfig, String guid) → Optional<BunnyVideo>` (404 → vacío), `deleteVideo(BunnyConfig, String guid)` (404 = hecho).
  - Tests: `FakeBunny` (`LIBRARY_ID`, `API_KEY`, `TOKEN_KEY`, `READONLY_KEY`, `CDN_HOST`, `get()`, `baseUrl()`, `reset()`, `video(guid)`, `videoCount()`, `collectionCount()`, `count(method, pathSuffix)`, `setStatus(guid, status, length, storageSize)`, `failWith(method, pathSuffix, status)`, `clearFailures()`); `BunnyTestSettings.rootId(DataSource)`, `configure(PlatformSettings, UUID)`, `clear(PlatformSettings, UUID)`.

- [ ] **Step 1: Bunny simulado y ajustes de prueba (soporte de tests)**

`support/FakeBunny.java`:

```java
package cloud.aulasvirtuales.lms.support;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * API de Bunny Stream simulada en un HttpServer local (uno por JVM). AbstractIntegrationTest apunta
 * app.media.bunny.api-base-url aquí: ningún test llama a Bunny de verdad. Valida AccessKey y la biblioteca.
 */
public final class FakeBunny {
    public static final String LIBRARY_ID = "12345";
    public static final String API_KEY = "test-api-key-0000";
    public static final String TOKEN_KEY = "test-token-key-0000";
    public static final String READONLY_KEY = "test-readonly-key-0000";
    public static final String CDN_HOST = "vz-test.b-cdn.net";

    public record Video(String guid, String title, String collectionId, int status, int length, long storageSize) { }
    public record Request(String method, String path, String accessKey) { }

    private static final Pattern COLLECTIONS = Pattern.compile("^/library/([^/]+)/collections$");
    private static final Pattern VIDEOS = Pattern.compile("^/library/([^/]+)/videos$");
    private static final Pattern VIDEO = Pattern.compile("^/library/([^/]+)/videos/([^/]+)$");
    private static final FakeBunny INSTANCE = new FakeBunny();

    private final HttpServer server;
    private final JsonMapper json = JsonMapper.builder().build();
    private final Map<String, Video> videos = new ConcurrentHashMap<>();
    private final Map<String, String> collections = new ConcurrentHashMap<>();
    private final Map<String, Integer> failures = new ConcurrentHashMap<>();
    private final List<Request> requests = new CopyOnWriteArrayList<>();

    private FakeBunny() {
        try {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/", this::handle);
        server.start();
    }

    public static FakeBunny get() { return INSTANCE; }

    public String baseUrl() { return "http://127.0.0.1:" + server.getAddress().getPort(); }

    public void reset() { videos.clear(); collections.clear(); failures.clear(); requests.clear(); }

    public Optional<Video> video(String guid) { return Optional.ofNullable(videos.get(guid)); }

    public int videoCount() { return videos.size(); }

    public int collectionCount() { return collections.size(); }

    /** Peticiones con ese método cuya ruta, tras /library/{id}, empieza por {@code pathSuffix} (p. ej. "/videos"). */
    public long count(String method, String pathSuffix) {
        String prefix = "/library/" + LIBRARY_ID + pathSuffix;
        return requests.stream().filter(r -> r.method().equals(method) && r.path().startsWith(prefix)).count();
    }

    /** Estado de la API (0 Created … 4 Finished, 5 Error, 6 UploadFailed) que devolverá GET. */
    public void setStatus(String guid, int status, int length, long storageSize) {
        videos.computeIfPresent(guid, (k, v) -> new Video(v.guid(), v.title(), v.collectionId(), status, length, storageSize));
    }

    /** Responde {@code status} a toda petición METHOD cuya ruta, tras /library/{id}, empiece por {@code pathSuffix}. */
    public void failWith(String method, String pathSuffix, int status) { failures.put(method + " " + pathSuffix, status); }

    public void clearFailures() { failures.clear(); }

    private void handle(HttpExchange ex) throws IOException {
        try {
            String method = ex.getRequestMethod();
            String path = ex.getRequestURI().getPath();
            String key = ex.getRequestHeaders().getFirst("AccessKey");
            requests.add(new Request(method, path, key));
            byte[] body = ex.getRequestBody().readAllBytes();
            for (Map.Entry<String, Integer> f : failures.entrySet()) {
                String[] mp = f.getKey().split(" ", 2);
                if (mp[0].equals(method) && path.startsWith("/library/" + LIBRARY_ID + mp[1])) {
                    reply(ex, f.getValue(), "{\"message\":\"fallo simulado\"}");
                    return;
                }
            }
            if (!API_KEY.equals(key)) {
                reply(ex, 401, "{\"message\":\"Unauthorized\"}");
                return;
            }
            Matcher m = COLLECTIONS.matcher(path);
            if (m.matches() && LIBRARY_ID.equals(m.group(1))) {
                if (method.equals("POST")) {
                    String guid = UUID.randomUUID().toString();
                    collections.put(guid, json.readTree(body).path("name").asString(""));
                    reply(ex, 200, "{\"guid\":\"" + guid + "\",\"videoCount\":0}");
                    return;
                }
                if (method.equals("GET")) {
                    reply(ex, 200, "{\"totalItems\":" + collections.size() + ",\"currentPage\":1,\"itemsPerPage\":1,\"items\":[]}");
                    return;
                }
            }
            m = VIDEOS.matcher(path);
            if (m.matches() && LIBRARY_ID.equals(m.group(1)) && method.equals("POST")) {
                JsonNode n = json.readTree(body);
                Video v = new Video(UUID.randomUUID().toString(), n.path("title").asString(""), n.path("collectionId").asString(""), 0, 0, 0);
                videos.put(v.guid(), v);
                reply(ex, 200, videoJson(v));
                return;
            }
            m = VIDEO.matcher(path);
            if (m.matches() && LIBRARY_ID.equals(m.group(1))) {
                Video v = videos.get(m.group(2));
                if (v == null) {
                    reply(ex, 404, "{\"message\":\"Not found\"}");
                    return;
                }
                if (method.equals("GET")) {
                    reply(ex, 200, videoJson(v));
                    return;
                }
                if (method.equals("DELETE")) {
                    videos.remove(v.guid());
                    reply(ex, 200, "{\"success\":true}");
                    return;
                }
            }
            reply(ex, 404, "{\"message\":\"Not found\"}");
        } finally {
            ex.close();
        }
    }

    private static String videoJson(Video v) {
        return "{\"guid\":\"%s\",\"videoLibraryId\":%s,\"title\":\"%s\",\"collectionId\":\"%s\",\"status\":%d,\"length\":%d,\"storageSize\":%d,\"encodeProgress\":%d,\"thumbnailFileName\":\"thumbnail.jpg\"}"
                .formatted(v.guid(), LIBRARY_ID, v.title().replace("\"", ""), v.collectionId(), v.status(), v.length(), v.storageSize(), v.status() == 4 ? 100 : 0);
    }

    private static void reply(HttpExchange ex, int status, String body) throws IOException {
        byte[] b = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", "application/json");
        ex.sendResponseHeaders(status, b.length);
        try (OutputStream out = ex.getResponseBody()) {
            out.write(b);
        }
    }
}
```

`support/BunnyTestSettings.java`:

```java
package cloud.aulasvirtuales.lms.support;

import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Configura Bunny (apuntando a FakeBunny) como lo haría el superadministrador, y lo borra después del test. */
public final class BunnyTestSettings {
    private BunnyTestSettings() { }

    public static UUID rootId(DataSource dataSource) {
        return JdbcClient.create(dataSource).sql("select id from platform_user where lower(email) = 'root@aulasvirtuales.cloud'")
                .query(UUID.class).single();
    }

    public static void configure(PlatformSettings settings, UUID actor) {
        settings.update(actor, Map.of(
                SettingKeys.BUNNY_LIBRARY_ID, FakeBunny.LIBRARY_ID,
                SettingKeys.BUNNY_API_KEY, FakeBunny.API_KEY,
                SettingKeys.BUNNY_TOKEN_KEY, FakeBunny.TOKEN_KEY,
                SettingKeys.BUNNY_READONLY_KEY, FakeBunny.READONLY_KEY,
                SettingKeys.BUNNY_CDN_HOST, FakeBunny.CDN_HOST));
    }

    public static void clear(PlatformSettings settings, UUID actor) {
        for (String k : SettingKeys.BUNNY) settings.clear(actor, k);
    }
}
```

`AbstractIntegrationTest.containerProps` — primera línea del método (import `cloud.aulasvirtuales.lms.support.FakeBunny`):

```java
        r.add("app.media.bunny.api-base-url", () -> FakeBunny.get().baseUrl());   // nunca la API real de Bunny
```

- [ ] **Step 2: Escribir el test del cliente que falla**

`BunnyHttpClientTest.java`:

```java
package cloud.aulasvirtuales.lms.media.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.support.FakeBunny;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.time.Duration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class BunnyHttpClientTest {

    final FakeBunny bunny = FakeBunny.get();
    final BunnyConfig config = new BunnyConfig(FakeBunny.LIBRARY_ID, FakeBunny.API_KEY, "", "", "");
    HttpServer odd;
    String oddBase;

    static BunnyProperties props(String base, Duration timeout) {
        return new BunnyProperties(base, "https://video.bunnycdn.com/tusupload", "https://player.mediadelivery.net/embed",
                "https://api.example.test", Duration.ofSeconds(2), timeout, Duration.ofHours(24), Duration.ofMinutes(15), Duration.ofMinutes(3));
    }

    BunnyHttpClient client(String base, Duration timeout) { return new BunnyHttpClient(props(base, timeout), JsonMapper.builder().build()); }

    @BeforeEach
    void start() throws IOException {
        bunny.reset();
        odd = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        odd.createContext("/library/12345/videos/slow", ex -> {
            try { Thread.sleep(1_500); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            ex.sendResponseHeaders(200, -1);
            ex.close();
        });
        odd.createContext("/library/12345/collections", ex -> {
            ex.getResponseHeaders().add("Location", "https://evil.example/");
            ex.sendResponseHeaders(302, -1);
            ex.close();
        });
        odd.start();
        oddBase = "http://127.0.0.1:" + odd.getAddress().getPort();
    }

    @AfterEach
    void stop() { odd.stop(0); }

    @Test
    void createsCollectionsAndVideosWithTheAccessKeyHeader() {
        BunnyHttpClient c = client(bunny.baseUrl(), Duration.ofSeconds(3));
        String collection = c.createCollection(config, "tenant-x");
        String guid = c.createVideo(config, "Clase 1", collection);
        assertThat(bunny.video(guid)).hasValueSatisfying(v -> {
            assertThat(v.title()).isEqualTo("Clase 1");
            assertThat(v.collectionId()).isEqualTo(collection);
        });
        assertThat(c.countCollections(config)).isEqualTo(1);
        assertThat(bunny.count("POST", "/videos")).isEqualTo(1);
    }

    @Test
    void readsTheVideoAndTreatsMissingOnesAsAbsent() {
        BunnyHttpClient c = client(bunny.baseUrl(), Duration.ofSeconds(3));
        String guid = c.createVideo(config, "Clase", "");
        bunny.setStatus(guid, 4, 125, 9_000L);
        assertThat(c.getVideo(config, guid)).hasValueSatisfying(v -> {
            assertThat(v.status()).isEqualTo(4);
            assertThat(v.length()).isEqualTo(125);
            assertThat(v.storageSize()).isEqualTo(9_000L);
            assertThat(v.thumbnailFileName()).isEqualTo("thumbnail.jpg");
        });
        assertThat(c.getVideo(config, "00000000-0000-4000-8000-000000000000")).isEmpty();
    }

    @Test
    void deletingTwiceIsFine() {
        BunnyHttpClient c = client(bunny.baseUrl(), Duration.ofSeconds(3));
        String guid = c.createVideo(config, "Clase", "");
        c.deleteVideo(config, guid);
        c.deleteVideo(config, guid);
        assertThat(bunny.video(guid)).isEmpty();
    }

    @Test
    void errorsCarryTheStatusButNeverTheKey() {
        BunnyHttpClient c = client(bunny.baseUrl(), Duration.ofSeconds(3));
        BunnyConfig wrong = new BunnyConfig(FakeBunny.LIBRARY_ID, "otra-clave-12345678", "", "", "");
        assertThatThrownBy(() -> c.countCollections(wrong)).isInstanceOfSatisfying(BunnyException.class, e -> {
            assertThat(e.status()).isEqualTo(401);
            assertThat(e.getMessage()).doesNotContain("otra-clave-12345678");
        });
        bunny.failWith("POST", "/videos", 500);
        assertThatThrownBy(() -> c.createVideo(config, "X", "")).isInstanceOfSatisfying(BunnyException.class, e -> assertThat(e.status()).isEqualTo(500));
    }

    @Test
    void neverFollowsRedirectsAndGivesUpAfterTheTimeout() {
        BunnyHttpClient c = client(oddBase, Duration.ofMillis(300));
        assertThatThrownBy(() -> c.countCollections(config)).isInstanceOfSatisfying(BunnyException.class, e -> assertThat(e.status()).isEqualTo(302));
        assertThatThrownBy(() -> c.deleteVideo(config, "slow")).isInstanceOf(BunnyException.class);   // GUID inválido: ni se envía
        assertThatThrownBy(() -> c.getVideo(config, "slow")).isInstanceOf(BunnyException.class);
    }

    @Test
    void timesOutOnSlowAnswers() throws IOException {
        HttpServer slow = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        slow.createContext("/", ex -> {
            try { Thread.sleep(1_500); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            ex.sendResponseHeaders(200, -1);
            ex.close();
        });
        slow.start();
        try {
            BunnyHttpClient c = client("http://127.0.0.1:" + slow.getAddress().getPort(), Duration.ofMillis(300));
            assertThatThrownBy(() -> c.countCollections(config)).isInstanceOfSatisfying(BunnyException.class, e -> assertThat(e.status()).isZero());
        } finally {
            slow.stop(0);
        }
    }
}
```

- [ ] **Step 3: Ejecutarlo y ver que falla**

Run: `cd backend && ./mvnw -q test -Dtest=BunnyHttpClientTest`
Expected: FAIL de compilación — `cannot find symbol: class BunnyHttpClient` / `BunnyProperties` / `BunnyConfig`.

- [ ] **Step 4: Implementación mínima**

`BunnyProperties.java`:

```java
package cloud.aulasvirtuales.lms.media.internal;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** Extremos y tiempos de Bunny Stream. Las credenciales NO están aquí: son ajustes de plataforma cifrados (BunnyConfigProvider). */
@ConfigurationProperties("app.media.bunny")
public record BunnyProperties(@DefaultValue("https://video.bunnycdn.com") String apiBaseUrl,
                              @DefaultValue("https://video.bunnycdn.com/tusupload") String tusEndpoint,
                              @DefaultValue("https://player.mediadelivery.net/embed") String playerBaseUrl,
                              @DefaultValue("https://api.aulasvirtuales.cloud") String webhookBaseUrl,
                              @DefaultValue("5s") Duration connectTimeout,
                              @DefaultValue("10s") Duration requestTimeout,
                              @DefaultValue("24h") Duration uploadSignatureTtl,
                              @DefaultValue("15m") Duration playbackTtl,
                              @DefaultValue("3m") Duration pollMinAge) {

    /** URL que el superadministrador pega en Bunny (paso manual 2). */
    public String webhookUrl() {
        return webhookBaseUrl.replaceAll("/+$", "") + "/api/webhooks/bunny-stream";
    }
}
```

`BunnyConfig.java`:

```java
package cloud.aulasvirtuales.lms.media.internal;

/** Credenciales vigentes de Bunny (descifradas). toString() nunca incluye las claves: este objeto puede acabar en un log. */
public record BunnyConfig(String libraryId, String apiKey, String tokenKey, String readonlyKey, String cdnHost) {

    public BunnyConfig {
        libraryId = blankToEmpty(libraryId);
        apiKey = blankToEmpty(apiKey);
        tokenKey = blankToEmpty(tokenKey);
        readonlyKey = blankToEmpty(readonlyKey);
        cdnHost = blankToEmpty(cdnHost);
    }

    /** Biblioteca y clave API: basta para subir y consultar. */
    public boolean isConfigured() { return !libraryId.isEmpty() && !apiKey.isEmpty(); }

    public boolean canSignPlayback() { return isConfigured() && !tokenKey.isEmpty(); }

    public boolean canVerifyWebhooks() { return !readonlyKey.isEmpty(); }

    /** Origen del CDN para la CSP del Worker (MEDIA_CDN_ORIGINS), o "" si no hay host. */
    public String cdnOrigin() { return cdnHost.isEmpty() ? "" : "https://" + cdnHost; }

    /** Lo propuesto (no vacío) sobre lo vigente: para «Probar conexión» antes de guardar. */
    public BunnyConfig withProposed(String libraryId, String apiKey, String tokenKey, String readonlyKey, String cdnHost) {
        return new BunnyConfig(or(libraryId, this.libraryId), or(apiKey, this.apiKey), or(tokenKey, this.tokenKey),
                or(readonlyKey, this.readonlyKey), or(cdnHost, this.cdnHost));
    }

    @Override
    public String toString() {
        return "BunnyConfig[libraryId=" + libraryId + ", cdnHost=" + cdnHost + ", apiKey=" + (apiKey.isEmpty() ? "-" : "****") + "]";
    }

    private static String blankToEmpty(String s) { return s == null ? "" : s.trim(); }

    private static String or(String proposed, String current) { return proposed == null || proposed.isBlank() ? current : proposed.trim(); }
}
```

`BunnyConfigProvider.java`:

```java
package cloud.aulasvirtuales.lms.media.internal;

import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.util.Map;
import org.springframework.stereotype.Component;

/** Credenciales de Bunny guardadas en el portal (cifradas). Recarga en caliente: la caché de ajustes dura app.settings.cache-ttl. */
@Component
public class BunnyConfigProvider {

    private final PlatformSettings settings;

    public BunnyConfigProvider(PlatformSettings settings) {
        this.settings = settings;
    }

    public BunnyConfig current() {
        Map<String, String> v;
        try {
            v = settings.snapshot().values();
        } catch (RuntimeException e) {
            v = Map.of();      // BD de ajustes no disponible: «sin configurar», nunca un 500
        }
        return new BunnyConfig(v.get(SettingKeys.BUNNY_LIBRARY_ID), v.get(SettingKeys.BUNNY_API_KEY), v.get(SettingKeys.BUNNY_TOKEN_KEY),
                v.get(SettingKeys.BUNNY_READONLY_KEY), v.get(SettingKeys.BUNNY_CDN_HOST));
    }

    public BunnyConfig require() {
        BunnyConfig c = current();
        if (!c.isConfigured()) throw new DomainException(ErrorCode.MEDIA_NOT_CONFIGURED);
        return c;
    }
}
```

`BunnyVideo.java`:

```java
package cloud.aulasvirtuales.lms.media.internal;

/** Lo que interesa de GET /library/{id}/videos/{guid}. {@code status} es el código de la API (no el del webhook). */
public record BunnyVideo(String guid, int status, int length, long storageSize, int encodeProgress, String thumbnailFileName) { }
```

`BunnyException.java`:

```java
package cloud.aulasvirtuales.lms.media.internal;

/** Fallo hablando con Bunny. {@code status} = código HTTP, o 0 si no hubo respuesta. El mensaje nunca lleva claves ni cuerpos. */
public class BunnyException extends RuntimeException {
    private final int status;

    public BunnyException(int status, String message) {
        super(message);
        this.status = status;
    }

    public int status() { return status; }
}
```

`BunnyHttpClient.java`:

```java
package cloud.aulasvirtuales.lms.media.internal;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Cliente mínimo de la API de Bunny Stream (spec §5): cabecera AccessKey, sin redirecciones, límites de tiempo y de tamaño de
 * respuesta. Ningún byte de vídeo pasa por aquí: solo metadatos.
 */
@Component
public class BunnyHttpClient {

    private static final int MAX_BODY = 256 * 1024;
    private static final Pattern GUID = Pattern.compile("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");
    private static final Pattern LIBRARY = Pattern.compile("^[0-9]{1,12}$");

    private final BunnyProperties props;
    private final ObjectMapper mapper;
    private final HttpClient http;

    public BunnyHttpClient(BunnyProperties props, ObjectMapper mapper) {
        this.props = props;
        this.mapper = mapper;
        this.http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).connectTimeout(props.connectTimeout()).build();
    }

    public String createCollection(BunnyConfig c, String name) {
        return guidOf(send(c, "POST", "/collections", Map.of("name", name)));
    }

    /** Consulta barata que valida biblioteca y clave API («Probar conexión»). */
    public long countCollections(BunnyConfig c) {
        return send(c, "GET", "/collections?page=1&itemsPerPage=1", null).path("totalItems").asLong(0);
    }

    public String createVideo(BunnyConfig c, String title, String collectionId) {
        Map<String, String> body = collectionId == null || collectionId.isBlank()
                ? Map.of("title", title) : Map.of("title", title, "collectionId", collectionId);
        return guidOf(send(c, "POST", "/videos", body));
    }

    public Optional<BunnyVideo> getVideo(BunnyConfig c, String guid) {
        try {
            JsonNode n = send(c, "GET", "/videos/" + requireGuid(guid), null);
            return Optional.of(new BunnyVideo(n.path("guid").asString(guid), n.path("status").asInt(-1), n.path("length").asInt(0),
                    n.path("storageSize").asLong(0), n.path("encodeProgress").asInt(0), n.path("thumbnailFileName").asString("")));
        } catch (BunnyException e) {
            if (e.status() == 404) return Optional.empty();
            throw e;
        }
    }

    /** Borrar algo que ya no existe cuenta como hecho (la cola de borrados reintenta sin miedo). */
    public void deleteVideo(BunnyConfig c, String guid) {
        try {
            send(c, "DELETE", "/videos/" + requireGuid(guid), null);
        } catch (BunnyException e) {
            if (e.status() != 404) throw e;
        }
    }

    private JsonNode send(BunnyConfig c, String method, String path, Object body) {
        if (!LIBRARY.matcher(c.libraryId()).matches()) throw new BunnyException(0, "id de biblioteca no válido");
        URI uri = URI.create(props.apiBaseUrl().replaceAll("/+$", "") + "/library/" + c.libraryId() + path);
        HttpRequest.Builder b = HttpRequest.newBuilder(uri).timeout(props.requestTimeout())
                .header("AccessKey", c.apiKey()).header("Accept", "application/json");
        try {
            if (body == null) b.method(method, HttpRequest.BodyPublishers.noBody());
            else b.header("Content-Type", "application/json").method(method, HttpRequest.BodyPublishers.ofByteArray(mapper.writeValueAsBytes(body)));
            HttpResponse<InputStream> r = http.send(b.build(), HttpResponse.BodyHandlers.ofInputStream());
            try (InputStream in = r.body()) {
                byte[] bytes = in.readNBytes(MAX_BODY + 1);
                if (r.statusCode() < 200 || r.statusCode() >= 300) throw new BunnyException(r.statusCode(), "Bunny respondió HTTP " + r.statusCode());
                if (bytes.length > MAX_BODY) throw new BunnyException(r.statusCode(), "respuesta de Bunny demasiado grande");
                return bytes.length == 0 ? mapper.createObjectNode() : mapper.readTree(bytes);
            }
        } catch (HttpTimeoutException e) {
            throw new BunnyException(0, "tiempo de espera agotado con Bunny");
        } catch (IOException e) {
            throw new BunnyException(0, "sin conexión con Bunny (" + e.getClass().getSimpleName() + ")");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BunnyException(0, "petición a Bunny interrumpida");
        } catch (JacksonException e) {
            throw new BunnyException(0, "respuesta de Bunny no válida");
        }
    }

    private static String guidOf(JsonNode n) {
        String guid = n.path("guid").asString("");
        if (!GUID.matcher(guid).matches()) throw new BunnyException(0, "Bunny no devolvió un identificador válido");
        return guid;
    }

    private static String requireGuid(String guid) {
        if (guid == null || !GUID.matcher(guid).matches()) throw new BunnyException(0, "identificador de vídeo no válido");
        return guid;
    }
}
```

`application.yml`, dentro de `app.media` (tras el bloque `youtube:` del Plan 1):

```yaml
    bunny:
      # API de Bunny Stream (los tests la apuntan a un servidor local). Las credenciales son ajustes del portal, no variables.
      api-base-url: ${MEDIA_BUNNY_API_BASE_URL:https://video.bunnycdn.com}
      tus-endpoint: https://video.bunnycdn.com/tusupload
      player-base-url: https://player.mediadelivery.net/embed
      # Base pública de la API para la URL del webhook que se pega en Bunny (topología Cloudflare: api.<dominio>).
      webhook-base-url: ${MEDIA_BUNNY_WEBHOOK_BASE_URL:https://api.${APP_BASE_DOMAIN:aulasvirtuales.cloud}}
      connect-timeout: 5s
      request-timeout: 10s
      upload-signature-ttl: 24h
      playback-ttl: 15m
      poll-min-age: 3m
      poll-delay: ${MEDIA_BUNNY_POLL_DELAY:PT2M}
      deletion-delay: ${MEDIA_BUNNY_DELETION_DELAY:PT1M}
```

`application-test.yml`, dentro de `app.media` (junto a `youtube:`):

```yaml
    bunny:
      request-timeout: 2s
```

- [ ] **Step 5: Ejecutar y ver que pasa**

Run: `cd backend && ./mvnw -q test -Dtest='BunnyHttpClientTest,ContextLoadsTest,ModularityTest'`
Expected: PASS.

- [ ] **Step 6: Commit**

```bash
git add backend/src/main/java/cloud/aulasvirtuales/lms/media/internal backend/src/main/resources/application.yml \
  backend/src/test/resources/application-test.yml backend/src/test/java/cloud/aulasvirtuales/lms/support/FakeBunny.java \
  backend/src/test/java/cloud/aulasvirtuales/lms/support/BunnyTestSettings.java \
  backend/src/test/java/cloud/aulasvirtuales/lms/AbstractIntegrationTest.java \
  backend/src/test/java/cloud/aulasvirtuales/lms/media/internal/BunnyHttpClientTest.java
git commit -m "feat(backend): cliente HTTP de Bunny con límites, configuración en caliente y Bunny simulado para los tests

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 7: API del portal para Bunny (ver, guardar y probar conexión)

**Files:**
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/media/internal/BunnyConnectionTester.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/media/internal/web/{BunnySettingsDtos,PlatformBunnyController}.java`
- Create: `backend/src/test/java/cloud/aulasvirtuales/lms/media/internal/web/PlatformBunnyControllerTest.java`

**Interfaces:**
- Consumes: `PlatformSettings.view/update/validate/recordAudit/recentAudit`, `SettingKeys.BUNNY` (Task 4); `BunnyConfigProvider`, `BunnyConfig.withProposed`, `BunnyHttpClient.countCollections`, `BunnyProperties.webhookUrl` (Task 6); `AuthenticatedPrincipal`.
- Produces: `BunnyConnectionTester.test(BunnyConfig) → TestResult(boolean ok, String step, String message, long elapsedMs)`; `BunnySettingsDtos.BunnyView(List<SettingView> fields, boolean configured, String webhookUrl, String cdnOrigin, boolean playbackReady, boolean webhookReady)`, `BunnySettingsDtos.BunnyUpdate(String libraryId, String apiKey, String tokenKey, String readonlyKey, String cdnHost)` con `toValues()` y `applyTo(BunnyConfig)`; REST `GET|PUT /api/platform/settings/bunny`, `POST /api/platform/settings/bunny/test`; auditoría `bunny.test`.

- [ ] **Step 1: Escribir el test que falla**

```java
package cloud.aulasvirtuales.lms.media.internal.web;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.support.BunnyTestSettings;
import cloud.aulasvirtuales.lms.support.FakeBunny;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import com.jayway.jsonpath.JsonPath;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

class PlatformBunnyControllerTest extends AbstractIntegrationTest {

    static final String BASE = "/api/platform/settings/bunny";
    static final String HOST = "aulasvirtuales.cloud";

    @Autowired MockMvcTester mvc;
    @Autowired PlatformSettings settings;
    @Autowired DataSource dataSource;
    @Autowired TestFixtures fixtures;

    String root;
    UUID rootId;

    @BeforeEach
    void login() throws Exception {
        FakeBunny.get().reset();
        root = JsonPath.read(mvc.post().uri("/api/auth/login").header("Host", HOST).contentType(MediaType.APPLICATION_JSON)
                .content("{\"login\":\"root@aulasvirtuales.cloud\",\"password\":\"RootPassw0rd!\"}").exchange().getResponse().getContentAsString(),
                "$.accessToken");
        rootId = BunnyTestSettings.rootId(dataSource);
    }

    @AfterEach
    void clear() { BunnyTestSettings.clear(settings, rootId); }

    MvcTestResult get() { return mvc.get().uri(BASE).header("Host", HOST).header("Authorization", "Bearer " + root).exchange(); }

    MvcTestResult send(String method, String uri, String json) {
        var req = method.equals("PUT") ? mvc.put().uri(uri) : mvc.post().uri(uri);
        return req.header("Host", HOST).header("Authorization", "Bearer " + root).contentType(MediaType.APPLICATION_JSON).content(json).exchange();
    }

    String all() {
        return "{\"libraryId\":\"%s\",\"apiKey\":\"%s\",\"tokenKey\":\"%s\",\"readonlyKey\":\"%s\",\"cdnHost\":\"%s\"}"
                .formatted(FakeBunny.LIBRARY_ID, FakeBunny.API_KEY, FakeBunny.TOKEN_KEY, FakeBunny.READONLY_KEY, FakeBunny.CDN_HOST);
    }

    @Test
    void onlyPlatformAdmins() {
        assertThat(mvc.get().uri(BASE).header("Host", HOST)).hasStatus(401);
        TestFixtures.ProvisionedTenant t = fixtures.provision("bun");
        TenantApi api = new TenantApi(mvc, t.host());
        String admin = api.login(t.adminEmail(), t.adminPassword());
        assertThat(api.get(admin, BASE)).hasStatus(403);
    }

    @Test
    void showsTheWebhookUrlAndStartsUnconfigured() {
        var r = get();
        assertThat(r).hasStatusOk().bodyJson().extractingPath("$.configured").isEqualTo(false);
        assertThat(r).bodyJson().extractingPath("$.webhookUrl").isEqualTo("https://api.aulasvirtuales.cloud/api/webhooks/bunny-stream");
        assertThat(r).bodyJson().extractingPath("$.fields.length()").isEqualTo(5);
    }

    @Test
    void savesSecretsEncryptedAndOnlyShowsTheirLastFourCharacters() throws Exception {
        var r = send("PUT", BASE, all());
        assertThat(r).hasStatusOk().bodyJson().extractingPath("$.configured").isEqualTo(true);
        assertThat(r).bodyJson().extractingPath("$.playbackReady").isEqualTo(true);
        assertThat(r).bodyJson().extractingPath("$.webhookReady").isEqualTo(true);
        assertThat(r).bodyJson().extractingPath("$.cdnOrigin").isEqualTo("https://vz-test.b-cdn.net");
        assertThat(r).bodyJson().extractingPath("$.fields[?(@.key=='media.bunny.api_key')].last4").isEqualTo(java.util.List.of("0000"));
        String body = r.getResponse().getContentAsString();
        assertThat(body).doesNotContain(FakeBunny.API_KEY).doesNotContain(FakeBunny.TOKEN_KEY).doesNotContain(FakeBunny.READONLY_KEY);
        assertThat(send("PUT", BASE, "{\"libraryId\":\"abc\"}")).hasStatus(422);
        assertThat(send("PUT", BASE, "{\"cdnHost\":\"https://vz.b-cdn.net\"}")).hasStatus(422);
    }

    @Test
    void testConnectionQueriesCollectionsWithTheRealKeyAndIsAudited() throws Exception {
        assertThat(send("POST", BASE + "/test", all())).hasStatusOk().bodyJson().extractingPath("$.ok").isEqualTo(true);
        var bad = send("POST", BASE + "/test", all().replace(FakeBunny.API_KEY, "clave-equivocada-123"));
        assertThat(bad).hasStatusOk().bodyJson().extractingPath("$.ok").isEqualTo(false);
        assertThat(bad).bodyJson().extractingPath("$.step").isEqualTo("collections");
        assertThat(bad.getResponse().getContentAsString()).doesNotContain("clave-equivocada-123");
        assertThat(FakeBunny.get().count("GET", "/collections")).isEqualTo(2);
        assertThat(send("POST", BASE + "/test", "{}")).hasStatusOk().bodyJson().extractingPath("$.step").isEqualTo("config");
        assertThat(settings.recentAudit(10)).anyMatch(e -> "bunny.test".equals(e.action()) && e.detail().contains("ok=false"));
    }
}
```

- [ ] **Step 2: Ejecutarlo y ver que falla**

Run: `cd backend && ./mvnw -q test -Dtest=PlatformBunnyControllerTest`
Expected: FAIL — `GET /api/platform/settings/bunny` responde 404 (no hay controlador) en `showsTheWebhookUrlAndStartsUnconfigured`.

- [ ] **Step 3: Implementación mínima**

`BunnyConnectionTester.java`:

```java
package cloud.aulasvirtuales.lms.media.internal;

import java.util.concurrent.TimeUnit;
import org.springframework.stereotype.Component;

/** «Probar conexión»: una consulta de colecciones con la clave real valida biblioteca y API key (spec §6). Sin guardar nada. */
@Component
public class BunnyConnectionTester {

    public record TestResult(boolean ok, String step, String message, long elapsedMs) { }

    private final BunnyHttpClient client;

    public BunnyConnectionTester(BunnyHttpClient client) {
        this.client = client;
    }

    public TestResult test(BunnyConfig c) {
        long t0 = System.nanoTime();
        if (!c.isConfigured()) return new TestResult(false, "config", "Falta el id de biblioteca o la clave API", 0);
        try {
            long n = client.countCollections(c);
            return new TestResult(true, "done", "Conexión correcta (" + n + " colecciones)", ms(t0));
        } catch (BunnyException e) {
            return new TestResult(false, "collections", describe(e), ms(t0));
        }
    }

    static String describe(BunnyException e) {
        return switch (e.status()) {
            case 401, 403 -> "Bunny rechazó la clave API para esta biblioteca (HTTP " + e.status() + ")";
            case 404 -> "La biblioteca no existe (HTTP 404)";
            case 0 -> e.getMessage();
            default -> "Bunny respondió HTTP " + e.status();
        };
    }

    private static long ms(long t0) { return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0); }
}
```

`web/BunnySettingsDtos.java`:

```java
package cloud.aulasvirtuales.lms.media.internal.web;

import cloud.aulasvirtuales.lms.media.internal.BunnyConfig;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.settings.SettingView;
import jakarta.validation.constraints.Size;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class BunnySettingsDtos {
    private BunnySettingsDtos() { }

    /** playbackReady = hay clave de token; webhookReady = hay clave de solo lectura (los dos pasos manuales dependen de ellas). */
    public record BunnyView(List<SettingView> fields, boolean configured, String webhookUrl, String cdnOrigin,
                            boolean playbackReady, boolean webhookReady) { }

    /** Ausente = sin cambio; en blanco = borrar (no secretos) o conservar (secretos), como el almacenamiento. */
    public record BunnyUpdate(@Size(max = 12) String libraryId, @Size(max = 256) String apiKey, @Size(max = 256) String tokenKey,
                              @Size(max = 256) String readonlyKey, @Size(max = 253) String cdnHost) {

        public Map<String, String> toValues() {
            Map<String, String> m = new LinkedHashMap<>();
            if (libraryId != null) m.put(SettingKeys.BUNNY_LIBRARY_ID, libraryId);
            if (apiKey != null) m.put(SettingKeys.BUNNY_API_KEY, apiKey);
            if (tokenKey != null) m.put(SettingKeys.BUNNY_TOKEN_KEY, tokenKey);
            if (readonlyKey != null) m.put(SettingKeys.BUNNY_READONLY_KEY, readonlyKey);
            if (cdnHost != null) m.put(SettingKeys.BUNNY_CDN_HOST, cdnHost);
            return m;
        }

        public BunnyConfig applyTo(BunnyConfig current) {
            return current.withProposed(libraryId, apiKey, tokenKey, readonlyKey, cdnHost);
        }
    }
}
```

`web/PlatformBunnyController.java`:

```java
package cloud.aulasvirtuales.lms.media.internal.web;

import cloud.aulasvirtuales.lms.media.internal.BunnyConfig;
import cloud.aulasvirtuales.lms.media.internal.BunnyConfigProvider;
import cloud.aulasvirtuales.lms.media.internal.BunnyConnectionTester;
import cloud.aulasvirtuales.lms.media.internal.BunnyConnectionTester.TestResult;
import cloud.aulasvirtuales.lms.media.internal.BunnyProperties;
import cloud.aulasvirtuales.lms.media.internal.web.BunnySettingsDtos.BunnyUpdate;
import cloud.aulasvirtuales.lms.media.internal.web.BunnySettingsDtos.BunnyView;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

/** Pantalla «Vídeo (Bunny Stream)» del portal superadmin (spec §6), con el mismo patrón que /settings/storage. */
@RestController
@RequestMapping("/api/platform/settings/bunny")
@PreAuthorize("hasAuthority('PLATFORM_ADMIN')")
@ConditionalOnProperty(name = "app.platform.admin-api-enabled", havingValue = "true", matchIfMissing = true)
public class PlatformBunnyController {

    private final PlatformSettings settings;
    private final BunnyConfigProvider config;
    private final BunnyConnectionTester tester;
    private final BunnyProperties props;

    public PlatformBunnyController(PlatformSettings settings, BunnyConfigProvider config, BunnyConnectionTester tester, BunnyProperties props) {
        this.settings = settings;
        this.config = config;
        this.tester = tester;
        this.props = props;
    }

    @GetMapping
    public BunnyView get() {
        BunnyConfig c = config.current();
        return new BunnyView(settings.view(SettingKeys.BUNNY), c.isConfigured(), props.webhookUrl(), c.cdnOrigin(),
                c.canSignPlayback(), c.canVerifyWebhooks());
    }

    @PutMapping
    public BunnyView update(@Valid @RequestBody BunnyUpdate body) {
        settings.update(actor(), body.toValues());
        return get();
    }

    @PostMapping("/test")
    public TestResult test(@Valid @RequestBody(required = false) BunnyUpdate body) {
        if (body != null) body.toValues().forEach(settings::validate);
        BunnyConfig proposed = body == null ? config.current() : body.applyTo(config.current());
        TestResult r = tester.test(proposed);
        settings.recordAudit(actor(), "bunny.test", null, "ok=" + r.ok() + " step=" + r.step() + " ms=" + r.elapsedMs());
        return r;
    }

    private static UUID actor() { return AuthenticatedPrincipal.current().userId(); }
}
```

- [ ] **Step 4: Ejecutar y ver que pasa**

Run: `cd backend && ./mvnw -q test -Dtest='PlatformBunnyControllerTest,PlatformAdminApiDisabledTest,ModularityTest'`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add backend/src/main/java/cloud/aulasvirtuales/lms/media/internal \
  backend/src/test/java/cloud/aulasvirtuales/lms/media/internal/web/PlatformBunnyControllerTest.java
git commit -m "feat(backend): API del portal para configurar y probar Bunny Stream con secretos enmascarados

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 8: Subida a Bunny en el módulo `media` (colección por institución, registro, firma TUS y cola de borrados)

**Files:**
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/media/{RemoteVideo,TusUpload}.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/media/internal/RemoteDeletions.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/media/internal/domain/MediaCollection.java`, `backend/src/main/java/cloud/aulasvirtuales/lms/media/internal/repo/MediaCollectionRepository.java`
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/media/Videos.java` (Plan 1, Task 5: métodos nuevos al final)
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/media/internal/MediaService.java` (Plan 1, Tasks 5-6: campos, constructor, `delete` y bloque «Bunny» nuevo)
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/media/internal/domain/MediaVideo.java` (Plan 1: fábrica `bunny` y `getCreatedAt`)
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/media/internal/repo/MediaVideoRepository.java` (Plan 1: archivo completo)
- Create: `backend/src/test/java/cloud/aulasvirtuales/lms/media/internal/MediaBunnyServiceTest.java`

**Interfaces:**
- Consumes: `BunnyConfigProvider`, `BunnyHttpClient`, `BunnyProperties`, `BunnySignatures`, `BunnyException` (Tasks 5-6); tablas `media_collection` y `media_remote_deletion` (Task 2); `ErrorCode.MEDIA_NOT_CONFIGURED/MEDIA_PROVIDER_ERROR` (Task 3).
- Produces:
  - `record RemoteVideo(String libraryId, String guid, String collectionId)`; `record TusUpload(String libraryId, String videoId, String endpoint, String signature, long expire, String collectionId)`.
  - `Videos.bunnyConfigured() → boolean`, `createRemote(String title) → RemoteVideo` (sin transacción; 409/502), `registerBunny(RemoteVideo, String title, long declaredBytes, UUID createdBy) → VideoView`, `signUpload(UUID videoId) → TusUpload` (409 `CONFLICT` si no está `CREATED|UPLOADING`), `discardRemote(RemoteVideo)`, `bunnyBytesInUse() → long`; `Videos.delete` encola el borrado remoto de los vídeos BUNNY.
  - `RemoteDeletions.enqueue(String libraryId, String externalId)`; `MediaCollection(UUID tenantId)` con `assign(libraryId, collectionId)`; `MediaVideo.bunny(UUID id, String guid, String title, long declaredBytes, UUID createdBy)`; `MediaVideoRepository.bunnyBytesInUse()`, `findByProviderAndExternalId(MediaProvider, String)`.

- [ ] **Step 1: Escribir el test que falla**

```java
package cloud.aulasvirtuales.lms.media.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.media.MediaProvider;
import cloud.aulasvirtuales.lms.media.RemoteVideo;
import cloud.aulasvirtuales.lms.media.TusUpload;
import cloud.aulasvirtuales.lms.media.VideoStatus;
import cloud.aulasvirtuales.lms.media.VideoView;
import cloud.aulasvirtuales.lms.media.Videos;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.BunnyTestSettings;
import cloud.aulasvirtuales.lms.support.FakeBunny;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.UUID;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

class MediaBunnyServiceTest extends AbstractIntegrationTest {

    @Autowired Videos videos;
    @Autowired PlatformSettings settings;
    @Autowired DataSource dataSource;
    @Autowired TestFixtures fixtures;

    final FakeBunny bunny = FakeBunny.get();
    TestFixtures.ProvisionedTenant t;
    UUID rootId;

    @BeforeEach
    void seed() {
        bunny.reset();
        rootId = BunnyTestSettings.rootId(dataSource);
        BunnyTestSettings.configure(settings, rootId);
        t = fixtures.provision("mbs");
    }

    @AfterEach
    void clear() { BunnyTestSettings.clear(settings, rootId); }

    <T> T as(TestFixtures.ProvisionedTenant tenant, Supplier<T> action) { return TenantContext.runAs(tenant.tenantId(), action); }

    static ErrorCode code(Throwable e) { return ((DomainException) e).code(); }

    /** Implementación independiente de la del servicio (MessageDigest directo). */
    static String sha256(String s) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
    }

    boolean queued(String guid) {
        return new JdbcTemplate(dataSource).queryForObject("SELECT count(*) FROM media_remote_deletion WHERE external_id = ?", Integer.class, guid) == 1;
    }

    @Test
    void withoutBunnyNothingIsCreated() {
        BunnyTestSettings.clear(settings, rootId);
        assertThat(as(t, () -> videos.bunnyConfigured())).isFalse();
        assertThatThrownBy(() -> as(t, () -> videos.createRemote("Clase"))).satisfies(e -> assertThat(code(e)).isEqualTo(ErrorCode.MEDIA_NOT_CONFIGURED));
        assertThat(bunny.videoCount()).isZero();
    }

    @Test
    void eachInstitutionGetsOneCollectionThatIsReused() {
        RemoteVideo a1 = as(t, () -> videos.createRemote("A1"));
        RemoteVideo a2 = as(t, () -> videos.createRemote("A2"));
        TestFixtures.ProvisionedTenant other = fixtures.provision("mbs2");
        RemoteVideo b = as(other, () -> videos.createRemote("B"));
        assertThat(a1.libraryId()).isEqualTo(FakeBunny.LIBRARY_ID);
        assertThat(a2.collectionId()).isEqualTo(a1.collectionId());
        assertThat(b.collectionId()).isNotEqualTo(a1.collectionId());
        assertThat(bunny.collectionCount()).isEqualTo(2);
        assertThat(bunny.video(a1.guid())).hasValueSatisfying(v -> assertThat(v.collectionId()).isEqualTo(a1.collectionId()));
    }

    @Test
    void registeredUploadsAreSignedFor24HoursAndReserveQuota() throws Exception {
        RemoteVideo r = as(t, () -> videos.createRemote("Clase"));
        VideoView v = as(t, () -> videos.registerBunny(r, "Clase", 700, t.adminUserId()));
        assertThat(v.provider()).isEqualTo(MediaProvider.BUNNY);
        assertThat(v.status()).isEqualTo(VideoStatus.CREATED);
        assertThat(v.externalId()).isEqualTo(r.guid());
        assertThat(v.embedUrl()).isNull();

        TusUpload up = as(t, () -> videos.signUpload(v.id()));
        long now = Instant.now().getEpochSecond();
        assertThat(up.expire()).isBetween(now + 86_400 - 60, now + 86_400 + 60);
        assertThat(up.videoId()).isEqualTo(r.guid());
        assertThat(up.libraryId()).isEqualTo(FakeBunny.LIBRARY_ID);
        assertThat(up.endpoint()).isEqualTo("https://video.bunnycdn.com/tusupload");
        assertThat(up.collectionId()).isEqualTo(r.collectionId());
        assertThat(up.signature()).isEqualTo(sha256(FakeBunny.LIBRARY_ID + FakeBunny.API_KEY + up.expire() + r.guid()));

        assertThat(as(t, () -> videos.bunnyBytesInUse())).isEqualTo(700L);
        assertThat(as(fixtures.provision("mbs3"), () -> videos.bunnyBytesInUse())).isZero();
    }

    @Test
    void providerFailuresAre502AndDiscardedVideosAreQueued() {
        bunny.failWith("POST", "/videos", 500);
        assertThatThrownBy(() -> as(t, () -> videos.createRemote("Clase"))).satisfies(e -> assertThat(code(e)).isEqualTo(ErrorCode.MEDIA_PROVIDER_ERROR));
        bunny.clearFailures();
        RemoteVideo r = as(t, () -> videos.createRemote("Clase"));
        as(t, () -> { videos.discardRemote(r); return null; });
        assertThat(queued(r.guid())).isTrue();
    }

    @Test
    void deletingABunnyVideoQueuesItsRemoteDeletionAndFreesTheQuota() {
        RemoteVideo r = as(t, () -> videos.createRemote("Clase"));
        VideoView v = as(t, () -> videos.registerBunny(r, "Clase", 500, t.adminUserId()));
        as(t, () -> { videos.delete(v.id()); return null; });
        assertThat(as(t, () -> videos.find(v.id()))).isEmpty();
        assertThat(queued(r.guid())).isTrue();
        assertThat(as(t, () -> videos.bunnyBytesInUse())).isZero();
    }
}
```

- [ ] **Step 2: Ejecutarlo y ver que falla**

Run: `cd backend && ./mvnw -q test -Dtest=MediaBunnyServiceTest`
Expected: FAIL de compilación — `cannot find symbol: class RemoteVideo` / `method createRemote`.

- [ ] **Step 3: API pública**

`media/RemoteVideo.java`:

```java
package cloud.aulasvirtuales.lms.media;

/** Vídeo ya creado en Bunny y aún sin registrar (o descartado): biblioteca, GUID y colección de la institución. */
public record RemoteVideo(String libraryId, String guid, String collectionId) { }
```

`media/TusUpload.java`:

```java
package cloud.aulasvirtuales.lms.media;

/** Credencial temporal de subida TUS directa del navegador (spec §5). {@code videoId} es el GUID de Bunny; {@code expire} en segundos Unix. */
public record TusUpload(String libraryId, String videoId, String endpoint, String signature, long expire, String collectionId) { }
```

`media/Videos.java` — añade al final de la interfaz (imports `java.util.UUID` ya presentes):

```java
    /** ¿Hay biblioteca y clave API de Bunny? Sin ellas los docentes siguen con archivos, enlaces y YouTube. */
    boolean bunnyConfigured();
    /** Crea el vídeo en Bunny (y la colección de la institución si aún no existe). Sin transacción. 409 MEDIA_NOT_CONFIGURED, 502 MEDIA_PROVIDER_ERROR. */
    RemoteVideo createRemote(String title);
    /** Registra un vídeo ya creado en Bunny (CREATED) reservando {@code declaredBytes} de cuota hasta que Bunny dé su tamaño real. */
    VideoView registerBunny(RemoteVideo remote, String title, long declaredBytes, UUID createdBy);
    /** Firma TUS de 24 h (también para renovar). 404 si no es un vídeo de Bunny de la institución; 409 si ya no espera subida. */
    TusUpload signUpload(UUID videoId);
    /** Encola el borrado en Bunny de un vídeo que no llegó a registrarse; nunca bloquea. */
    void discardRemote(RemoteVideo remote);
    /** Bytes de vídeo de la institución actual: tamaño real de los READY + declarado de los pendientes (spec §7). */
    long bunnyBytesInUse();
```

y cambia el comentario de `delete` por `/** Borra el registro; si es de Bunny, encola el borrado remoto (no espera a Bunny). */`.

- [ ] **Step 4: Dominio, repositorios y cola**

`MediaVideo.java` — añade:

```java
    public static MediaVideo bunny(UUID id, String guid, String title, long declaredBytes, UUID createdBy) {
        MediaVideo v = new MediaVideo();
        v.id = id;
        v.provider = MediaProvider.BUNNY;
        v.externalId = guid;
        v.title = title;
        v.status = VideoStatus.CREATED;
        v.encodeProgress = 0;
        v.declaredSizeBytes = declaredBytes;
        v.createdBy = createdBy;
        return v;
    }

    public Instant getCreatedAt() { return createdAt; }
```

`MediaVideoRepository.java` completo:

```java
package cloud.aulasvirtuales.lms.media.internal.repo;

import cloud.aulasvirtuales.lms.media.MediaProvider;
import cloud.aulasvirtuales.lms.media.internal.domain.MediaVideo;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface MediaVideoRepository extends JpaRepository<MediaVideo, UUID> {

    Optional<MediaVideo> findByProviderAndExternalId(MediaProvider provider, String externalId);

    /** Uso de cuota de vídeo de la institución actual (la RLS acota a ella). FAILED no cuenta. */
    @Query(value = """
            SELECT CAST(coalesce(sum(CASE
                     WHEN status = 'READY' THEN coalesce(nullif(size_bytes, 0), declared_size_bytes, 0)
                     WHEN status IN ('CREATED','UPLOADING','PROCESSING') THEN coalesce(declared_size_bytes, 0)
                     ELSE 0 END), 0) AS bigint)
            FROM media_video WHERE provider = 'BUNNY'""", nativeQuery = true)
    long bunnyBytesInUse();
}
```

`media/internal/domain/MediaCollection.java`:

```java
package cloud.aulasvirtuales.lms.media.internal.domain;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;

/** Colección de Bunny de una institución en la biblioteca vigente (la RLS de media_collection la aísla). */
@Entity
@Table(name = "media_collection")
public class MediaCollection {
    @Id @Column(name = "tenant_id") private UUID tenantId;
    @Column(name = "library_id", nullable = false) private String libraryId;
    @Column(name = "collection_id", nullable = false) private String collectionId;
    @Column(name = "created_at", nullable = false) private Instant createdAt = Instant.now();

    protected MediaCollection() { }

    public MediaCollection(UUID tenantId) { this.tenantId = tenantId; }

    public void assign(String libraryId, String collectionId) {
        this.libraryId = libraryId;
        this.collectionId = collectionId;
        this.createdAt = Instant.now();
    }

    public UUID getTenantId() { return tenantId; }
    public String getLibraryId() { return libraryId; }
    public String getCollectionId() { return collectionId; }
}
```

`media/internal/repo/MediaCollectionRepository.java`:

```java
package cloud.aulasvirtuales.lms.media.internal.repo;

import cloud.aulasvirtuales.lms.media.internal.domain.MediaCollection;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface MediaCollectionRepository extends JpaRepository<MediaCollection, UUID> { }
```

`media/internal/RemoteDeletions.java`:

```java
package cloud.aulasvirtuales.lms.media.internal;

import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Cola global de borrados en Bunny (tabla media_remote_deletion, sin RLS: solo biblioteca y GUID). La procesa MediaJobs. */
@Component
public class RemoteDeletions {

    private final JdbcTemplate jdbc;

    public RemoteDeletions(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** Idempotente; participa en la transacción en curso (si se deshace, no queda nada encolado). */
    public void enqueue(String libraryId, String externalId) {
        if (libraryId == null || libraryId.isBlank() || externalId == null || externalId.isBlank()) return;
        jdbc.update("INSERT INTO media_remote_deletion(id, library_id, external_id) VALUES (?, ?, ?) ON CONFLICT (library_id, external_id) DO NOTHING",
                UUID.randomUUID(), libraryId, externalId);
    }
}
```

- [ ] **Step 5: Servicio**

`MediaService.java` — imports nuevos: `cloud.aulasvirtuales.lms.media.RemoteVideo`, `cloud.aulasvirtuales.lms.media.TusUpload`, `cloud.aulasvirtuales.lms.media.VideoStatus`, `cloud.aulasvirtuales.lms.media.internal.domain.MediaCollection`, `cloud.aulasvirtuales.lms.media.internal.repo.MediaCollectionRepository`, `cloud.aulasvirtuales.lms.shared.tenant.TenantContext`, `java.time.Instant`, `org.slf4j.Logger`, `org.slf4j.LoggerFactory`, `org.springframework.context.ApplicationEventPublisher`, `org.springframework.jdbc.core.JdbcTemplate`, `org.springframework.jdbc.core.ResultSetExtractor`, `org.springframework.transaction.PlatformTransactionManager`, `org.springframework.transaction.support.TransactionTemplate`. Sustituye campos y constructor:

```java
    private static final Logger log = LoggerFactory.getLogger(MediaService.class);

    private final MediaVideoRepository videos;
    private final YouTubeTitles titles;
    private final MediaCollectionRepository collections;
    private final BunnyConfigProvider bunnyConfig;
    private final BunnyHttpClient bunny;
    private final BunnyProperties bunnyProps;
    private final RemoteDeletions deletions;
    private final ApplicationEventPublisher events;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;

    public MediaService(MediaVideoRepository videos, YouTubeTitles titles, MediaCollectionRepository collections, BunnyConfigProvider bunnyConfig,
                        BunnyHttpClient bunny, BunnyProperties bunnyProps, RemoteDeletions deletions, ApplicationEventPublisher events,
                        JdbcTemplate jdbc, PlatformTransactionManager txManager) {
        this.videos = videos;
        this.titles = titles;
        this.collections = collections;
        this.bunnyConfig = bunnyConfig;
        this.bunny = bunny;
        this.bunnyProps = bunnyProps;
        this.deletions = deletions;
        this.events = events;
        this.jdbc = jdbc;
        this.tx = new TransactionTemplate(txManager);
    }
```

`delete` pasa a:

```java
    @Override
    public void delete(UUID videoId) {
        videos.findById(videoId).ifPresent(v -> {
            if (v.getProvider() == MediaProvider.BUNNY) deletions.enqueue(bunnyConfig.current().libraryId(), v.getExternalId());
            videos.delete(v);
        });
    }
```

y añade el bloque (antes de `view`):

```java
    // ------------------------------------------------------------------ Bunny Stream (spec §5)

    @Override
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public boolean bunnyConfigured() { return bunnyConfig.current().isConfigured(); }

    @Override
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public RemoteVideo createRemote(String title) {
        BunnyConfig c = bunnyConfig.require();
        String collectionId = ensureCollection(c);
        try {
            return new RemoteVideo(c.libraryId(), bunny.createVideo(c, truncate(title), collectionId), collectionId);
        } catch (BunnyException e) {
            throw providerError(e);
        }
    }

    @Override
    public VideoView registerBunny(RemoteVideo remote, String title, long declaredBytes, UUID createdBy) {
        return view(videos.save(MediaVideo.bunny(UUID.randomUUID(), remote.guid(), truncate(title), declaredBytes, createdBy)));
    }

    @Override
    @Transactional(readOnly = true)
    public TusUpload signUpload(UUID videoId) {
        BunnyConfig c = bunnyConfig.require();
        MediaVideo v = videos.findById(videoId).filter(x -> x.getProvider() == MediaProvider.BUNNY)
                .orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        if (v.getStatus() != VideoStatus.CREATED && v.getStatus() != VideoStatus.UPLOADING) throw new DomainException(ErrorCode.CONFLICT);
        String collectionId = collections.findById(TenantContext.require()).map(MediaCollection::getCollectionId).orElse("");
        long expire = Instant.now().plus(bunnyProps.uploadSignatureTtl()).getEpochSecond();
        return new TusUpload(c.libraryId(), v.getExternalId(), bunnyProps.tusEndpoint(),
                BunnySignatures.tusSignature(c.libraryId(), c.apiKey(), expire, v.getExternalId()), expire, collectionId);
    }

    @Override
    public void discardRemote(RemoteVideo remote) {
        deletions.enqueue(remote.libraryId(), remote.guid());
    }

    @Override
    @Transactional(readOnly = true)
    public long bunnyBytesInUse() { return videos.bunnyBytesInUse(); }

    /** Colección de la institución en la biblioteca vigente; se crea una sola vez, bajo bloqueo asesor por institución. */
    private String ensureCollection(BunnyConfig c) {
        UUID tenant = TenantContext.require();
        String known = tx.execute(s -> collections.findById(tenant).filter(m -> m.getLibraryId().equals(c.libraryId()))
                .map(MediaCollection::getCollectionId).orElse(null));
        if (known != null) return known;
        return tx.execute(s -> {
            jdbc.query("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))", (ResultSetExtractor<Void>) rs -> null, "media-collection:" + tenant);
            MediaCollection m = collections.findById(tenant).orElseGet(() -> new MediaCollection(tenant));
            if (c.libraryId().equals(m.getLibraryId())) return m.getCollectionId();
            try {
                m.assign(c.libraryId(), bunny.createCollection(c, "tenant-" + tenant));
            } catch (BunnyException e) {
                throw providerError(e);
            }
            collections.save(m);
            return m.getCollectionId();
        });
    }

    private static DomainException providerError(BunnyException e) {
        log.warn("Bunny Stream falló: {}", e.getMessage());
        return new DomainException(ErrorCode.MEDIA_PROVIDER_ERROR, e.status());
    }
```

- [ ] **Step 6: Ejecutar y ver que pasa**

Run: `cd backend && ./mvnw -q test -Dtest='MediaBunnyServiceTest,MediaServiceTest,MaterialItemsFlowTest,ModularityTest'`
Expected: PASS (los tests de YouTube del Plan 1 siguen verdes).

- [ ] **Step 7: Commit**

```bash
git add backend/src/main/java/cloud/aulasvirtuales/lms/media \
  backend/src/test/java/cloud/aulasvirtuales/lms/media/internal/MediaBunnyServiceTest.java
git commit -m "feat(backend): vídeos de Bunny con colección por institución, firma TUS de 24 h y cola de borrados remotos

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 9: Cuota de vídeo en `material`

**Files:**
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/material/QuotaView.java` (Plan 1, Task 12: archivo completo)
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/material/internal/QuotaService.java` (Plan 1, Tasks 12 y 14: archivo completo)
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/material/internal/domain/TenantQuota.java` (Plan 1: método nuevo)
- Create: `backend/src/test/java/cloud/aulasvirtuales/lms/material/internal/MaterialVideoQuotaTest.java`

**Interfaces:**
- Consumes: `Videos.bunnyBytesInUse()` (Task 8); `SettingKeys.MATERIAL_DEFAULT_VIDEO_BYTES_LIMIT/MAX_VIDEO_BYTES` (Task 4); `MaterialFlowSupport.tenantSql/setQuota` (Plan 1).
- Produces: `record QuotaView(long fileBytesUsed, long fileBytesLimit, long maxFileBytes, long videoBytesUsed, long videoBytesLimit, long maxVideoBytes)`; `QuotaService.BUILTIN_VIDEO_BYTES_LIMIT = 53_687_091_200L`, `BUILTIN_MAX_VIDEO_BYTES = 5_368_709_120L`; `record Defaults(long fileBytesLimit, long maxFileBytes, long videoBytesLimit, long maxVideoBytes)`; `checkVideoUpload(long sizeBytes)`; `lockVideoQuota()` (`MANDATORY`); `saveOverride(Long fileBytesLimit, Long maxFileBytes, Long videoBytesLimit, Long maxVideoBytes) → TenantQuota`; `TenantQuota.setVideoLimits(Long, Long)`.

- [ ] **Step 1: Escribir el test que falla**

```java
package cloud.aulasvirtuales.lms.material.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.support.BunnyTestSettings;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;

@Import(MaterialFlowSupport.MemoryStorage.class)
class MaterialVideoQuotaTest extends MaterialFlowSupport {

    @Autowired PlatformSettings settings;

    String quota() { return "/api/tenant/courses/" + courseId + "/material/quota"; }

    @AfterEach
    void clearDefaults() {
        UUID root = BunnyTestSettings.rootId(dataSource);
        for (String k : SettingKeys.MATERIAL_DEFAULTS) settings.clear(root, k);
    }

    void video(String status, Long sizeBytes, Long declared) {
        tenantSql(jdbc -> jdbc.update("""
                INSERT INTO media_video(id, tenant_id, provider, external_id, title, status, size_bytes, declared_size_bytes)
                VALUES (?, ?, 'BUNNY', ?, 'V', ?, ?, ?)""", UUID.randomUUID(), t.tenantId(), UUID.randomUUID().toString(), status, sizeBytes, declared));
    }

    @Test
    void videoUsageCountsRealSizeOfReadyVideosPlusReservationsOfPendingOnes() {
        var empty = api.get(teacher, quota());
        assertThat(empty).hasStatusOk().bodyJson().extractingPath("$.videoBytesUsed").isEqualTo(0);
        assertThat(empty).bodyJson().extractingPath("$.videoBytesLimit").isEqualTo(53_687_091_200L);
        assertThat(empty).bodyJson().extractingPath("$.maxVideoBytes").isEqualTo(5_368_709_120L);

        video("CREATED", null, 100L);
        video("PROCESSING", null, 200L);
        video("READY", 300L, 999L);       // real, no declarado
        video("READY", 0L, 50L);          // Bunny aún sin tamaño: cuenta lo declarado
        video("FAILED", null, 7_000L);    // no cuenta
        assertThat(api.get(teacher, quota())).bodyJson().extractingPath("$.videoBytesUsed").isEqualTo(650);
        assertThat(api.get(teacher, quota())).bodyJson().extractingPath("$.fileBytesUsed").isEqualTo(0);
    }

    @Test
    void institutionVideoQuotaWinsOverPlatformDefaults() {
        settings.update(BunnyTestSettings.rootId(dataSource), Map.of(SettingKeys.MATERIAL_DEFAULT_VIDEO_BYTES_LIMIT, "1000",
                SettingKeys.MATERIAL_DEFAULT_MAX_VIDEO_BYTES, "400"));
        assertThat(api.get(teacher, quota())).bodyJson().extractingPath("$.videoBytesLimit").isEqualTo(1000);
        tenantSql(jdbc -> jdbc.update("""
                INSERT INTO tenant_quota(tenant_id, video_bytes_limit, max_video_bytes) VALUES (?, 5000, 900)
                ON CONFLICT (tenant_id) DO UPDATE SET video_bytes_limit = 5000, max_video_bytes = 900""", t.tenantId()));
        var r = api.get(teacher, quota());
        assertThat(r).bodyJson().extractingPath("$.videoBytesLimit").isEqualTo(5000);
        assertThat(r).bodyJson().extractingPath("$.maxVideoBytes").isEqualTo(900);
    }
}
```

- [ ] **Step 2: Ejecutarlo y ver que falla**

Run: `cd backend && ./mvnw -q test -Dtest=MaterialVideoQuotaTest`
Expected: FAIL — `$.videoBytesUsed` no existe en la respuesta (`QuotaView` solo tiene los campos de archivos).

- [ ] **Step 3: Implementación mínima**

`QuotaView.java` completo:

```java
package cloud.aulasvirtuales.lms.material;

/** Uso y límites efectivos de la institución (bytes): archivos (R2) y vídeo (Bunny). */
public record QuotaView(long fileBytesUsed, long fileBytesLimit, long maxFileBytes,
                        long videoBytesUsed, long videoBytesLimit, long maxVideoBytes) { }
```

`TenantQuota.java` — añade:

```java
    public void setVideoLimits(Long videoBytesLimit, Long maxVideoBytes) {
        this.videoBytesLimit = videoBytesLimit;
        this.maxVideoBytes = maxVideoBytes;
        this.updatedAt = Instant.now();
    }
```

`QuotaService.java` completo:

```java
package cloud.aulasvirtuales.lms.material.internal;

import cloud.aulasvirtuales.lms.material.QuotaView;
import cloud.aulasvirtuales.lms.material.internal.domain.TenantQuota;
import cloud.aulasvirtuales.lms.material.internal.repo.TenantQuotaRepository;
import cloud.aulasvirtuales.lms.media.Videos;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.storage.AssetPurpose;
import cloud.aulasvirtuales.lms.storage.Assets;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Cuotas (spec §7). Límite efectivo = tenant_quota > ajuste de plataforma > fábrica. Archivos: bytes READY de COURSE_MATERIAL,
 * comprobados al pedir el ticket y al completar. Vídeo: real de los READY + declarado de los pendientes, comprobado antes de
 * llamar a Bunny y otra vez bajo bloqueo por institución antes de registrar.
 */
@Service
@Transactional(readOnly = true)
public class QuotaService {

    public static final long BUILTIN_FILE_BYTES_LIMIT = 5_368_709_120L;    // 5 GiB por institución
    public static final long BUILTIN_MAX_FILE_BYTES = 209_715_200L;        // 200 MiB por archivo
    public static final long BUILTIN_VIDEO_BYTES_LIMIT = 53_687_091_200L;  // 50 GiB por institución
    public static final long BUILTIN_MAX_VIDEO_BYTES = 5_368_709_120L;     // 5 GiB por vídeo

    public record Defaults(long fileBytesLimit, long maxFileBytes, long videoBytesLimit, long maxVideoBytes) { }

    private final TenantQuotaRepository quotas;
    private final Assets assets;
    private final Videos videos;
    private final PlatformSettings settings;
    private final JdbcTemplate jdbc;

    public QuotaService(TenantQuotaRepository quotas, Assets assets, Videos videos, PlatformSettings settings, JdbcTemplate jdbc) {
        this.quotas = quotas;
        this.assets = assets;
        this.videos = videos;
        this.settings = settings;
        this.jdbc = jdbc;
    }

    public Defaults defaults() {
        Map<String, String> v = settings.snapshot().values();
        return new Defaults(positive(v.get(SettingKeys.MATERIAL_DEFAULT_FILE_BYTES_LIMIT), BUILTIN_FILE_BYTES_LIMIT),
                positive(v.get(SettingKeys.MATERIAL_DEFAULT_MAX_FILE_BYTES), BUILTIN_MAX_FILE_BYTES),
                positive(v.get(SettingKeys.MATERIAL_DEFAULT_VIDEO_BYTES_LIMIT), BUILTIN_VIDEO_BYTES_LIMIT),
                positive(v.get(SettingKeys.MATERIAL_DEFAULT_MAX_VIDEO_BYTES), BUILTIN_MAX_VIDEO_BYTES));
    }

    public Optional<TenantQuota> override() {
        return quotas.findById(TenantContext.require());
    }

    public QuotaView current() {
        Defaults d = defaults();
        TenantQuota o = override().orElse(null);
        return new QuotaView(
                assets.readyBytes(AssetPurpose.COURSE_MATERIAL),
                pick(o == null ? null : o.getFileBytesLimit(), d.fileBytesLimit()),
                pick(o == null ? null : o.getMaxFileBytes(), d.maxFileBytes()),
                videos.bunnyBytesInUse(),
                pick(o == null ? null : o.getVideoBytesLimit(), d.videoBytesLimit()),
                pick(o == null ? null : o.getMaxVideoBytes(), d.maxVideoBytes()));
    }

    public void checkFileUpload(long sizeBytes) {
        QuotaView q = current();
        if (sizeBytes > q.maxFileBytes()) {
            throw new DomainException(ErrorCode.UPLOAD_TOO_LARGE, q.maxFileBytes()).withProperty("maxBytes", q.maxFileBytes());
        }
        if (q.fileBytesUsed() + sizeBytes > q.fileBytesLimit()) throw exceeded(q.fileBytesLimit(), q.fileBytesUsed());
    }

    /** Tras completar la subida (el archivo ya cuenta como READY). */
    public void checkAfterUpload() {
        QuotaView q = current();
        if (q.fileBytesUsed() > q.fileBytesLimit()) throw exceeded(q.fileBytesLimit(), q.fileBytesUsed());
    }

    /** Antes de crear el vídeo en Bunny y otra vez, bajo {@link #lockVideoQuota()}, antes de registrarlo. */
    public void checkVideoUpload(long sizeBytes) {
        QuotaView q = current();
        if (sizeBytes > q.maxVideoBytes()) {
            throw new DomainException(ErrorCode.UPLOAD_TOO_LARGE, q.maxVideoBytes())
                    .withProperty("maxBytes", q.maxVideoBytes()).withProperty("quota", "video");
        }
        if (q.videoBytesUsed() + sizeBytes > q.videoBytesLimit()) {
            throw exceeded(q.videoBytesLimit(), q.videoBytesUsed()).withProperty("quota", "video");
        }
    }

    /** Serializa las reservas de vídeo de la institución hasta el final de la transacción en curso (que debe existir). */
    @Transactional(propagation = Propagation.MANDATORY)
    public void lockVideoQuota() {
        jdbc.query("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))", (ResultSetExtractor<Void>) rs -> null,
                "quota-video:" + TenantContext.require());
    }

    /** Fija (o borra con nulos) las cuotas de archivos de la institución actual. */
    @Transactional
    public TenantQuota saveFileOverride(Long fileBytesLimit, Long maxFileBytes) {
        UUID tenantId = TenantContext.require();
        TenantQuota q = quotas.findById(tenantId).orElseGet(() -> new TenantQuota(tenantId));
        q.setFileLimits(fileBytesLimit, maxFileBytes);
        return quotas.save(q);
    }

    /** Fija (o borra con nulos) las cuatro cuotas de la institución actual. Lo usa solo la API de plataforma. */
    @Transactional
    public TenantQuota saveOverride(Long fileBytesLimit, Long maxFileBytes, Long videoBytesLimit, Long maxVideoBytes) {
        UUID tenantId = TenantContext.require();
        TenantQuota q = quotas.findById(tenantId).orElseGet(() -> new TenantQuota(tenantId));
        q.setFileLimits(fileBytesLimit, maxFileBytes);
        q.setVideoLimits(videoBytesLimit, maxVideoBytes);
        return quotas.save(q);
    }

    static DomainException exceeded(long limit, long used) {
        long available = Math.max(0, limit - used);
        return new DomainException(ErrorCode.QUOTA_EXCEEDED, available).withProperty("availableBytes", available).withProperty("limitBytes", limit);
    }

    private static long pick(Long override, long fallback) { return override != null ? override : fallback; }

    private static long positive(String raw, long fallback) {
        if (raw == null || raw.isBlank()) return fallback;
        try {
            long n = Long.parseLong(raw.trim());
            return n > 0 ? n : fallback;
        } catch (NumberFormatException e) {
            return fallback;
        }
    }
}
```

(El `exceeded(QuotaView)` del Plan 1 desaparece: si `MaterialService` lo usa en algún punto, sustitúyelo por `QuotaService.exceeded(q.fileBytesLimit(), q.fileBytesUsed())`.)

- [ ] **Step 4: Ejecutar y ver que pasa**

Run: `cd backend && ./mvnw -q test -Dtest='MaterialVideoQuotaTest,MaterialQuotaFlowTest,MaterialFilesFlowTest,PlatformQuotaControllerTest'`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add backend/src/main/java/cloud/aulasvirtuales/lms/material \
  backend/src/test/java/cloud/aulasvirtuales/lms/material/internal/MaterialVideoQuotaTest.java
git commit -m "feat(backend): cuota de vídeo con tamaño real de los listos y reserva de los pendientes

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 10: Endpoint de subida de vídeo (contrato con el Plan 3) y renovación de la firma

**Files:**
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/material/internal/MaterialService.java` (bloque nuevo «vídeo (Bunny)» tras el bloque «archivos» del Plan 1)
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/material/internal/MaterialViews.java` (record nuevo)
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/material/internal/web/MaterialRequests.java` (record nuevo)
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/material/internal/web/MaterialController.java` (dos endpoints)
- Create: `backend/src/test/java/cloud/aulasvirtuales/lms/material/internal/{VideoFlowSupport,VideoUploadFlowTest}.java`

**Interfaces:**
- Consumes: `Videos.bunnyConfigured/createRemote/registerBunny/signUpload/discardRemote` (Task 8); `QuotaService.checkVideoUpload/lockVideoQuota` (Task 9); `MaterialService.editableSection/editableItem/lockCourse/nextItemPosition/blank/truncate/userId`, `CourseItem.video(...)` (Plan 1).
- Produces:
  - `MaterialViews.VideoUploadTicket(UUID itemId, String videoId, String libraryId, String endpoint, String signature, long expire, String collectionId)` con `static of(UUID itemId, TusUpload t)`.
  - `MaterialRequests.CreateVideoUpload(UUID sectionId, String title, String filename, long sizeBytes, String contentType)`.
  - `MaterialService.createVideoUpload(UUID courseId, UUID sectionId, String title, String filename, long sizeBytes) → VideoUploadTicket`, `renewVideoUpload(UUID itemId) → VideoUploadTicket`, `static titleFromFilename(String)`.
  - REST `POST /api/tenant/courses/{courseId}/material/video-uploads` → 201, `POST /api/tenant/items/{itemId}/video-upload/renew` → 200; ambos `Cache-Control: no-store`.
  - Test: `VideoFlowSupport` (base de los tests de vídeo: Bunny configurado contra `FakeBunny`).

- [ ] **Step 1: Escribir la base de tests y el test que falla**

`VideoFlowSupport.java`:

```java
package cloud.aulasvirtuales.lms.material.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.support.BunnyTestSettings;
import cloud.aulasvirtuales.lms.support.FakeBunny;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/** MaterialFlowSupport + Bunny configurado contra FakeBunny. Cada subclase lleva @Import(MaterialFlowSupport.MemoryStorage.class). */
abstract class VideoFlowSupport extends MaterialFlowSupport {

    @Autowired PlatformSettings settings;

    final FakeBunny bunny = FakeBunny.get();
    UUID rootId;

    @BeforeEach
    void configureBunny() {
        bunny.reset();
        rootId = BunnyTestSettings.rootId(dataSource);
        BunnyTestSettings.configure(settings, rootId);
    }

    @AfterEach
    void clearBunny() { BunnyTestSettings.clear(settings, rootId); }

    MvcTestResult requestVideoUpload(String token, String sectionId, String filename, long size) {
        return api.post(token, "/api/tenant/courses/" + courseId + "/material/video-uploads",
                "{\"sectionId\":\"%s\",\"filename\":\"%s\",\"sizeBytes\":%d,\"contentType\":\"video/mp4\"}".formatted(sectionId, filename, size));
    }

    /** Pide la subida como lo hace el navegador y devuelve el id del ítem creado. */
    String videoItem(String sectionId, String filename, long size) {
        var r = requestVideoUpload(teacher, sectionId, filename, size);
        assertThat(r).hasStatus(201);
        return TenantApi.json(r, "$.itemId");
    }

    String guidOf(String itemId) {
        return ((java.util.List<Object>) TenantApi.json(getMaterial(teacher, false), "$.sections[*].items[?(@.id=='" + itemId + "')].video.externalId"))
                .get(0).toString();
    }

    String videoIdOf(String itemId) {
        return ((java.util.List<Object>) TenantApi.json(getMaterial(teacher, false), "$.sections[*].items[?(@.id=='" + itemId + "')].video.videoId"))
                .get(0).toString();
    }

    String videoStatusOf(String itemId) {
        return ((java.util.List<Object>) TenantApi.json(getMaterial(teacher, false), "$.sections[*].items[?(@.id=='" + itemId + "')].video.status"))
                .get(0).toString();
    }

    long videoBytesUsed() {
        return ((Number) TenantApi.json(api.get(teacher, "/api/tenant/courses/" + courseId + "/material/quota"), "$.videoBytesUsed")).longValue();
    }

    void setVideoQuota(Long limit, Long max) {
        tenantSql(jdbc -> jdbc.update("""
                INSERT INTO tenant_quota(tenant_id, video_bytes_limit, max_video_bytes) VALUES (?, ?, ?)
                ON CONFLICT (tenant_id) DO UPDATE SET video_bytes_limit = EXCLUDED.video_bytes_limit, max_video_bytes = EXCLUDED.max_video_bytes""",
                t.tenantId(), limit, max));
    }

    boolean deletionQueued(String guid) {
        return new JdbcTemplate(dataSource).queryForObject("SELECT count(*) FROM media_remote_deletion WHERE external_id = ?", Integer.class, guid) == 1;
    }

    /** Implementación propia del test (no la del servicio). */
    static String sha256(String s) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
```

`VideoUploadFlowTest.java`:

```java
package cloud.aulasvirtuales.lms.material.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.support.BunnyTestSettings;
import cloud.aulasvirtuales.lms.support.FakeBunny;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Import;

@Import(MaterialFlowSupport.MemoryStorage.class)
class VideoUploadFlowTest extends VideoFlowSupport {

    @Test
    void withoutBunnyTeachersGetAClearConflictAndNothingIsCreated() {
        BunnyTestSettings.clear(settings, rootId);
        String s = section("Vídeos");
        assertThat(requestVideoUpload(teacher, s, "clase.mp4", 1_000)).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("MEDIA_NOT_CONFIGURED");
        assertThat(itemTitles(teacher, s)).isEmpty();
        assertThat(bunny.count("POST", "/videos")).isZero();
    }

    @Test
    void createsADraftVideoItemReservesQuotaAndSignsTheTusUpload() throws Exception {
        String s = section("Vídeos");
        var r = requestVideoUpload(teacher, s, "Clase_1.mp4", 1_000);
        assertThat(r).hasStatus(201);
        assertThat(r.getResponse().getHeader("Cache-Control")).contains("no-store");
        assertThat(r.getResponse().getContentAsString()).doesNotContain(FakeBunny.API_KEY);
        String itemId = TenantApi.json(r, "$.itemId");
        String videoId = TenantApi.json(r, "$.videoId");
        long expire = ((Number) TenantApi.json(r, "$.expire")).longValue();
        assertThat(bunny.video(videoId)).hasValueSatisfying(v -> assertThat(v.title()).isEqualTo("Clase 1"));
        assertThat((String) TenantApi.json(r, "$.libraryId")).isEqualTo(FakeBunny.LIBRARY_ID);
        assertThat((String) TenantApi.json(r, "$.endpoint")).isEqualTo("https://video.bunnycdn.com/tusupload");
        assertThat((String) TenantApi.json(r, "$.collectionId")).isEqualTo(bunny.video(videoId).orElseThrow().collectionId());
        long now = Instant.now().getEpochSecond();
        assertThat(expire).isBetween(now + 86_400 - 60, now + 86_400 + 60);
        assertThat((String) TenantApi.json(r, "$.signature")).isEqualTo(sha256(FakeBunny.LIBRARY_ID + FakeBunny.API_KEY + expire + videoId));

        assertThat(itemTitles(teacher, s)).containsExactly("Clase 1");
        assertThat(guidOf(itemId)).isEqualTo(videoId);
        assertThat(videoStatusOf(itemId)).isEqualTo("CREATED");
        assertThat(getMaterial(teacher, false)).bodyJson().extractingPath("$.sections[0].items[0].status").isEqualTo("DRAFT");
        assertThat(getMaterial(teacher, false)).bodyJson().extractingPath("$.sections[0].items[0].video.provider").isEqualTo("BUNNY");
        assertThat(getMaterial(teacher, false)).bodyJson().extractingPath("$.sections[0].items[0].video.embedUrl").isNull();
        assertThat(videoBytesUsed()).isEqualTo(1_000);
    }

    @Test
    void onlyEditorsOnlySectionsOfThatCourseAndOnlyVideos() {
        String s = section("Vídeos");
        assertThat(requestVideoUpload(student, s, "clase.mp4", 10)).hasStatus(403);
        String otherCourse = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"OTV\",\"fullName\":\"Otro\"}"), "$.id");
        String foreign = TenantApi.json(api.post(admin, "/api/tenant/courses/" + otherCourse + "/sections", "{\"title\":\"Ajena\"}"), "$.id");
        assertThat(api.post(admin, "/api/tenant/courses/" + courseId + "/material/video-uploads",
                "{\"sectionId\":\"%s\",\"filename\":\"a.mp4\",\"sizeBytes\":10,\"contentType\":\"video/mp4\"}".formatted(foreign))).hasStatus(404);
        assertThat(api.post(teacher, "/api/tenant/courses/" + courseId + "/material/video-uploads",
                "{\"sectionId\":\"%s\",\"filename\":\"a.pdf\",\"sizeBytes\":10,\"contentType\":\"application/pdf\"}".formatted(s))).hasStatus(422);
        assertThat(bunny.count("POST", "/videos")).isZero();
    }

    @Test
    void tooLargeAndOverQuotaAreRejectedBeforeCallingBunny() {
        setVideoQuota(1_000L, 600L);
        String s = section("Vídeos");
        var big = requestVideoUpload(teacher, s, "grande.mp4", 601);
        assertThat(big).hasStatus(422).bodyJson().extractingPath("$.code").isEqualTo("UPLOAD_TOO_LARGE");
        assertThat(big).bodyJson().extractingPath("$.maxBytes").isEqualTo(600);
        assertThat(big).bodyJson().extractingPath("$.quota").isEqualTo("video");
        assertThat(requestVideoUpload(teacher, s, "uno.mp4", 600)).hasStatus(201);
        var over = requestVideoUpload(teacher, s, "dos.mp4", 500);
        assertThat(over).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("QUOTA_EXCEEDED");
        assertThat(over).bodyJson().extractingPath("$.availableBytes").isEqualTo(400);
        assertThat(bunny.count("POST", "/videos")).isEqualTo(1);
    }

    @Test
    void concurrentReservationsNeverExceedTheVideoQuota() throws Exception {
        setVideoQuota(1_000L, null);
        String s = section("Vídeos");
        ExecutorService pool = Executors.newFixedThreadPool(4);
        List<Future<Integer>> results = new ArrayList<>();
        try {
            for (int i = 0; i < 4; i++) {
                int n = i;
                results.add(pool.submit(() -> requestVideoUpload(teacher, s, "v" + n + ".mp4", 600).getResponse().getStatus()));
            }
            List<Integer> statuses = new ArrayList<>();
            for (Future<Integer> f : results) statuses.add(f.get(60, TimeUnit.SECONDS));
            assertThat(statuses).filteredOn(st -> st == 201).hasSize(1);
            assertThat(statuses).filteredOn(st -> st == 409).hasSize(3);
        } finally {
            pool.shutdownNow();
        }
        assertThat(videoBytesUsed()).isEqualTo(600);
        // Cada vídeo creado en Bunny por una petición perdedora queda en la cola de borrados.
        long losersInBunny = bunny.count("POST", "/videos") - 1;
        long queued = new org.springframework.jdbc.core.JdbcTemplate(dataSource).queryForObject(
                "SELECT count(*) FROM media_remote_deletion WHERE created_at > now() - interval '1 minute'", Long.class);
        assertThat(queued).isGreaterThanOrEqualTo(losersInBunny);
    }

    @Test
    void providerErrorsLeaveNothingBehind() {
        bunny.failWith("POST", "/videos", 500);
        String s = section("Vídeos");
        assertThat(requestVideoUpload(teacher, s, "clase.mp4", 10)).hasStatus(502).bodyJson().extractingPath("$.code").isEqualTo("MEDIA_PROVIDER_ERROR");
        assertThat(itemTitles(teacher, s)).isEmpty();
        assertThat(videoBytesUsed()).isZero();
    }

    @Test
    void aFreshSignatureCanBeRequestedForAPendingUpload() {
        String s = section("Vídeos");
        var first = requestVideoUpload(teacher, s, "clase.mp4", 10);
        String itemId = TenantApi.json(first, "$.itemId");
        String videoId = TenantApi.json(first, "$.videoId");
        var renewed = api.post(teacher, "/api/tenant/items/" + itemId + "/video-upload/renew", "{}");
        assertThat(renewed).hasStatusOk();
        assertThat(renewed.getResponse().getHeader("Cache-Control")).contains("no-store");
        assertThat((String) TenantApi.json(renewed, "$.videoId")).isEqualTo(videoId);
        long expire = ((Number) TenantApi.json(renewed, "$.expire")).longValue();
        assertThat((String) TenantApi.json(renewed, "$.signature")).isEqualTo(sha256(FakeBunny.LIBRARY_ID + FakeBunny.API_KEY + expire + videoId));
        assertThat(api.post(student, "/api/tenant/items/" + itemId + "/video-upload/renew", "{}")).hasStatus(403);

        tenantSql(jdbc -> jdbc.update("UPDATE media_video SET status = 'READY' WHERE external_id = ?", videoId));
        assertThat(api.post(teacher, "/api/tenant/items/" + itemId + "/video-upload/renew", "{}")).hasStatus(409);
        String yt = youtube(s, "https://youtu.be/dQw4w9WgXcQ");
        assertThat(api.post(teacher, "/api/tenant/items/" + yt + "/video-upload/renew", "{}")).hasStatus(404);
    }

    @Test
    void deletingAPendingVideoItemQueuesTheRemoteDeletionAndReleasesQuota() {
        String s = section("Vídeos");
        String itemId = videoItem(s, "clase.mp4", 800);
        String guid = guidOf(itemId);
        assertThat(api.delete(teacher, "/api/tenant/items/" + itemId)).hasStatus(204);
        assertThat(deletionQueued(guid)).isTrue();
        assertThat(videoBytesUsed()).isZero();
    }
}
```

- [ ] **Step 2: Ejecutarlo y ver que falla**

Run: `cd backend && ./mvnw -q test -Dtest=VideoUploadFlowTest`
Expected: FAIL — `POST …/material/video-uploads` responde 404 (no existe el endpoint); falla la primera aserción de estado de cada test.

- [ ] **Step 3: Implementación mínima**

`MaterialViews.java` — record nuevo junto a los demás (import `cloud.aulasvirtuales.lms.media.TusUpload`):

```java
    /** Respuesta del contrato con el Plan 3: {@code videoId} es el GUID de Bunny (cabecera TUS VideoId); {@code expire} en segundos. */
    public record VideoUploadTicket(UUID itemId, String videoId, String libraryId, String endpoint, String signature, long expire, String collectionId) {
        public static VideoUploadTicket of(UUID itemId, TusUpload t) {
            return new VideoUploadTicket(itemId, t.videoId(), t.libraryId(), t.endpoint(), t.signature(), t.expire(), t.collectionId());
        }
    }
```

`MaterialRequests.java` — record nuevo (import `jakarta.validation.constraints.Pattern`):

```java
    /** Subida de vídeo a Bunny: solo metadatos; el archivo va directo del navegador a Bunny por TUS. */
    public record CreateVideoUpload(@NotNull UUID sectionId,
                                    @Size(max = 255) String title,
                                    @NotBlank(message = "{validation.required}") @Size(max = 255) String filename,
                                    @Min(1) long sizeBytes,
                                    @NotBlank(message = "{validation.required}") @Pattern(regexp = "^video/[A-Za-z0-9.+-]{1,100}$") String contentType) { }
```

`MaterialService.java` — imports `cloud.aulasvirtuales.lms.material.internal.MaterialViews.VideoUploadTicket`, `cloud.aulasvirtuales.lms.media.RemoteVideo`, `cloud.aulasvirtuales.lms.media.VideoView` (si falta) y el bloque, tras «archivos»:

```java
    // ------------------------------------------------------------------ vídeo (Bunny, subida TUS directa del navegador)

    /**
     * Permiso → Bunny configurado → cuota (rápido, sin red) → vídeo en Bunny (sin transacción) → registro con la cuota
     * recomprobada bajo bloqueo por institución → firma TUS de 24 h. Si el registro falla, el vídeo remoto se encola para
     * borrarse: nunca queda cuota reservada ni un vídeo huérfano en Bunny.
     */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public VideoUploadTicket createVideoUpload(UUID courseId, UUID sectionId, String title, String filename, long sizeBytes) {
        String name = blank(title) ? titleFromFilename(filename) : truncate(title.strip());
        UUID me = userId();
        tx.executeWithoutResult(st -> {
            requireSectionOf(courseId, sectionId);
            if (!videos.bunnyConfigured()) throw new DomainException(ErrorCode.MEDIA_NOT_CONFIGURED);
            quotas.checkVideoUpload(sizeBytes);
        });
        RemoteVideo remote = videos.createRemote(name);
        UUID itemId;
        try {
            itemId = tx.execute(st -> {
                CourseSection s = requireSectionOf(courseId, sectionId);
                quotas.lockVideoQuota();
                quotas.checkVideoUpload(sizeBytes);
                lockCourse(courseId);
                VideoView v = videos.registerBunny(remote, name, sizeBytes, me);
                return items.save(CourseItem.video(UUID.randomUUID(), courseId, s.getId(), name, nextItemPosition(s.getId()), v.id(), me)).getId();
            });
        } catch (RuntimeException e) {
            tx.executeWithoutResult(st -> videos.discardRemote(remote));
            throw e;
        }
        return tx.execute(st -> VideoUploadTicket.of(itemId, videos.signUpload(items.findById(itemId).orElseThrow().getVideoId())));
    }

    /** Firma nueva para reanudar una subida pendiente (la anterior caduca a las 24 h). */
    @Transactional(readOnly = true)
    public VideoUploadTicket renewVideoUpload(UUID itemId) {
        CourseItem i = editableItem(itemId);
        if (i.getKind() != ItemKind.VIDEO) throw new DomainException(ErrorCode.NOT_FOUND);
        return VideoUploadTicket.of(i.getId(), videos.signUpload(i.getVideoId()));
    }

    private CourseSection requireSectionOf(UUID courseId, UUID sectionId) {
        CourseSection s = editableSection(sectionId);
        if (!s.getCourseId().equals(courseId)) throw new DomainException(ErrorCode.NOT_FOUND);
        return s;
    }

    /** "Clase_1-final.mp4" → "Clase 1 final" (mismo criterio que el frontend, titleFromFilename). */
    static String titleFromFilename(String filename) {
        String stem = filename.replaceAll("\\.[^.]+$", "").replaceAll("[_-]+", " ").replaceAll("\\s+", " ").strip();
        return truncate(stem.isEmpty() ? filename : stem);
    }
```

`MaterialController.java` — imports `cloud.aulasvirtuales.lms.material.internal.MaterialViews.VideoUploadTicket`, `…MaterialRequests.CreateVideoUpload` (y `CacheControl`/`ResponseEntity` del Plan 1, Task 13):

```java
    /** Contrato con el Plan 3. Lleva una firma: nunca se cachea. */
    @PostMapping("/courses/{courseId}/material/video-uploads")
    public ResponseEntity<VideoUploadTicket> videoUpload(@PathVariable UUID courseId, @Valid @RequestBody CreateVideoUpload b) {
        VideoUploadTicket ticket = material.createVideoUpload(courseId, b.sectionId(), b.title(), b.filename(), b.sizeBytes());
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore()).body(ticket);
    }

    @PostMapping("/items/{itemId}/video-upload/renew")
    public ResponseEntity<VideoUploadTicket> renewVideoUpload(@PathVariable UUID itemId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(material.renewVideoUpload(itemId));
    }
```

- [ ] **Step 4: Ejecutar y ver que pasa**

Run: `cd backend && ./mvnw -q test -Dtest='VideoUploadFlowTest,MaterialItemsFlowTest,MaterialQuotaFlowTest,ModularityTest'`
Expected: PASS (8 tests en `VideoUploadFlowTest`).

- [ ] **Step 5: Commit**

```bash
git add backend/src/main/java/cloud/aulasvirtuales/lms/material \
  backend/src/test/java/cloud/aulasvirtuales/lms/material/internal/VideoFlowSupport.java \
  backend/src/test/java/cloud/aulasvirtuales/lms/material/internal/VideoUploadFlowTest.java
git commit -m "feat(backend): subida de vídeo directa a Bunny con reserva de cuota sin carreras y renovación de la firma

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 11: Estado leído de la API, `VideoStatusChanged` y «Publicar cuando esté listo»

**Files:**
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/media/VideoStatusChanged.java`
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/media/Videos.java` (método nuevo)
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/media/internal/MediaService.java` (bloque «Bunny»: `refreshFromProvider`)
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/media/internal/domain/MediaVideo.java` (`applyRemote`, `markFailed`)
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/media/internal/repo/MediaVideoRepository.java` (`lockById`)
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/material/internal/domain/CourseItem.java` (Plan 1: `setPublishWhenReady`)
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/material/internal/repo/CourseItemRepository.java` (Plan 1: `findByVideoId`)
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/material/internal/MaterialViews.java` (Plan 1: `ItemView.publishWhenReady` al final y su construcción en `item(...)`)
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/material/internal/MaterialService.java` (`setPublishWhenReady`, `onVideoStatusChanged`; `setItemPublication` limpia la marca)
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/material/internal/web/{MaterialRequests,MaterialController}.java`
- Create: `backend/src/test/java/cloud/aulasvirtuales/lms/material/internal/VideoStatusFlowTest.java`

**Interfaces:**
- Consumes: `BunnyHttpClient.getVideo`, `BunnyStatus.fromApi`, `BunnyConfig.cdnHost` (Tasks 5-6); `VideoFlowSupport` (Task 10); `ItemPublished` (Plan 1).
- Produces: `record VideoStatusChanged(UUID videoId, VideoStatus status)`; `Videos.refreshFromProvider(UUID videoId) → Optional<VideoView>` (sin transacción durante la llamada; emite el evento solo si el estado cambia); `MediaVideo.applyRemote(VideoStatus, int progress, int length, long storageSize, String thumbnailUrl) → boolean`, `markFailed(String reason) → boolean`; `MediaVideoRepository.lockById(UUID)`; `CourseItem.setPublishWhenReady(boolean)`; `CourseItemRepository.findByVideoId(UUID)`; `ItemView.publishWhenReady`; `MaterialService.setPublishWhenReady(UUID itemId, boolean enabled) → ItemView`, `@EventListener onVideoStatusChanged(VideoStatusChanged)`; `MaterialRequests.SetPublishWhenReady(Boolean enabled)`; REST `PUT /api/tenant/items/{itemId}/publish-when-ready`.

- [ ] **Step 1: Escribir el test que falla**

```java
package cloud.aulasvirtuales.lms.material.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.material.ItemPublished;
import cloud.aulasvirtuales.lms.media.VideoStatusChanged;
import cloud.aulasvirtuales.lms.media.Videos;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;

@Import(MaterialFlowSupport.MemoryStorage.class)
@RecordApplicationEvents
class VideoStatusFlowTest extends VideoFlowSupport {

    @Autowired Videos videos;
    @Autowired ApplicationEvents events;

    void refresh(String itemId) {
        UUID videoId = UUID.fromString(videoIdOf(itemId));
        TenantContext.runAs(t.tenantId(), () -> videos.refreshFromProvider(videoId));
    }

    @Test
    void refreshReadsTheApiAndMapsItsStatusCodes() {
        String s = section("Vídeos");
        String item = videoItem(s, "clase.mp4", 1_000);
        bunny.setStatus(guidOf(item), 3, 0, 0);                  // API 3 = Transcoding
        refresh(item);
        assertThat(videoStatusOf(item)).isEqualTo("PROCESSING");

        bunny.setStatus(guidOf(item), 4, 125, 9_000);            // API 4 = Finished
        refresh(item);
        var view = getMaterial(teacher, false);
        assertThat(view).bodyJson().extractingPath("$.sections[0].items[0].video.status").isEqualTo("READY");
        assertThat(view).bodyJson().extractingPath("$.sections[0].items[0].video.durationSeconds").isEqualTo(125);
        assertThat(view).bodyJson().extractingPath("$.sections[0].items[0].video.thumbnailUrl")
                .isEqualTo("https://vz-test.b-cdn.net/" + guidOf(item) + "/thumbnail.jpg");

        String other = videoItem(s, "otra.mp4", 10);
        bunny.setStatus(guidOf(other), 6, 0, 0);                 // API 6 = UploadFailed
        refresh(other);
        assertThat(videoStatusOf(other)).isEqualTo("FAILED");
    }

    @Test
    void failedVideosReleaseTheirReservation() {
        String s = section("Vídeos");
        String item = videoItem(s, "clase.mp4", 600);
        assertThat(videoBytesUsed()).isEqualTo(600);
        bunny.setStatus(guidOf(item), 5, 0, 0);                  // API 5 = Error
        refresh(item);
        assertThat(videoStatusOf(item)).isEqualTo("FAILED");
        assertThat(videoBytesUsed()).isZero();

        String ready = videoItem(s, "lista.mp4", 600);
        bunny.setStatus(guidOf(ready), 4, 60, 9_000);
        refresh(ready);
        assertThat(videoBytesUsed()).isEqualTo(9_000);           // tamaño real de Bunny, no el declarado
    }

    @Test
    void aVideoDeletedInBunnyBecomesFailed() {
        String s = section("Vídeos");
        String item = videoItem(s, "clase.mp4", 10);
        bunny.reset();                                           // Bunny ya no lo conoce
        refresh(item);
        assertThat(videoStatusOf(item)).isEqualTo("FAILED");
    }

    @Test
    void publishWhenReadyPublishesTheItemOnceTheVideoIsReady() {
        String s = section("Vídeos");
        String item = videoItem(s, "clase.mp4", 10);
        var on = api.put(teacher, "/api/tenant/items/" + item + "/publish-when-ready", "{\"enabled\":true}");
        assertThat(on).hasStatusOk().bodyJson().extractingPath("$.publishWhenReady").isEqualTo(true);
        assertThat(on).bodyJson().extractingPath("$.status").isEqualTo("DRAFT");

        bunny.setStatus(guidOf(item), 4, 30, 500);
        refresh(item);
        refresh(item);                                           // segundo aviso idéntico: sin efecto
        var view = getMaterial(teacher, false);
        assertThat(view).bodyJson().extractingPath("$.sections[0].items[0].status").isEqualTo("PUBLISHED");
        assertThat(view).bodyJson().extractingPath("$.sections[0].items[0].publishWhenReady").isEqualTo(false);
        assertThat(events.stream(VideoStatusChanged.class).filter(e -> e.status().name().equals("READY")).count()).isEqualTo(1);
        assertThat(events.stream(ItemPublished.class).count()).isEqualTo(1);
    }

    @Test
    void publishWhenReadyRulesForReadyFailedAndOtherKinds() {
        String s = section("Vídeos");
        String ready = videoItem(s, "lista.mp4", 10);
        bunny.setStatus(guidOf(ready), 4, 30, 500);
        refresh(ready);
        assertThat(api.put(teacher, "/api/tenant/items/" + ready + "/publish-when-ready", "{\"enabled\":true}"))
                .hasStatusOk().bodyJson().extractingPath("$.status").isEqualTo("PUBLISHED");      // ya estaba listo: se publica ahora

        String failed = videoItem(s, "rota.mp4", 10);
        bunny.setStatus(guidOf(failed), 5, 0, 0);
        refresh(failed);
        assertThat(api.put(teacher, "/api/tenant/items/" + failed + "/publish-when-ready", "{\"enabled\":true}")).hasStatus(409);

        String link = link(s, "Enlace", "https://example.org");
        assertThat(api.put(teacher, "/api/tenant/items/" + link + "/publish-when-ready", "{\"enabled\":true}")).hasStatus(422);
        assertThat(api.put(student, "/api/tenant/items/" + ready + "/publish-when-ready", "{\"enabled\":true}")).hasStatus(403);
    }
}
```

- [ ] **Step 2: Ejecutarlo y ver que falla**

Run: `cd backend && ./mvnw -q test -Dtest=VideoStatusFlowTest`
Expected: FAIL de compilación — `cannot find symbol: class VideoStatusChanged` / `method refreshFromProvider`.

- [ ] **Step 3: `media`**

`media/VideoStatusChanged.java`:

```java
package cloud.aulasvirtuales.lms.media;

import java.util.UUID;

/** El estado de un vídeo cambió tras releerlo en Bunny (webhook o sondeo). Se publica dentro de la transacción que lo guarda. */
public record VideoStatusChanged(UUID videoId, VideoStatus status) { }
```

`Videos.java` — añade:

```java
    /** Relee el estado en la API de Bunny (sin transacción durante la llamada) y publica VideoStatusChanged si cambió. Vacío si no aplica. */
    Optional<VideoView> refreshFromProvider(UUID videoId);
```

`MediaVideo.java` — añade (import `java.util.Objects`):

```java
    /**
     * Aplica el estado leído en Bunny y devuelve true si algo cambió (así se deduplican webhooks y sondeos repetidos).
     * Siempre renueva updated_at: el sondeo no lo vuelve a pedir antes de poll-min-age.
     */
    public boolean applyRemote(VideoStatus next, int progress, int length, long storageSize, String thumbnail) {
        int p = Math.max(0, Math.min(100, progress));
        Integer duration = next == VideoStatus.READY ? Integer.valueOf(Math.max(0, length)) : durationSeconds;
        Long size = next == VideoStatus.READY ? Long.valueOf(Math.max(0L, storageSize)) : sizeBytes;
        String thumb = next == VideoStatus.READY ? thumbnail : thumbnailUrl;
        String err = next == VideoStatus.FAILED ? "bunny-status" : null;
        boolean changed = next != status || p != encodeProgress || !Objects.equals(duration, durationSeconds)
                || !Objects.equals(size, sizeBytes) || !Objects.equals(thumb, thumbnailUrl) || !Objects.equals(err, error);
        status = next;
        encodeProgress = p;
        durationSeconds = duration;
        sizeBytes = size;
        thumbnailUrl = thumb;
        error = err;
        updatedAt = Instant.now();
        return changed;
    }

    public boolean markFailed(String reason) {
        boolean changed = status != VideoStatus.FAILED || !Objects.equals(error, reason);
        status = VideoStatus.FAILED;
        error = reason;
        updatedAt = Instant.now();
        return changed;
    }
```

`MediaVideoRepository.java` — añade (imports `jakarta.persistence.LockModeType`, `org.springframework.data.jpa.repository.Lock`, `org.springframework.data.repository.query.Param`):

```java
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select v from MediaVideo v where v.id = :id")
    Optional<MediaVideo> lockById(@Param("id") UUID id);
```

`MediaService.java` — en el bloque «Bunny» (imports `cloud.aulasvirtuales.lms.media.VideoStatusChanged`, `java.util.Optional` si falta):

```java
    @Override
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public Optional<VideoView> refreshFromProvider(UUID videoId) {
        BunnyConfig c = bunnyConfig.current();
        if (!c.isConfigured()) return Optional.empty();
        String guid = tx.execute(s -> videos.findById(videoId).filter(v -> v.getProvider() == MediaProvider.BUNNY)
                .map(MediaVideo::getExternalId).orElse(null));
        if (guid == null) return Optional.empty();
        Optional<BunnyVideo> remote;
        try {
            remote = bunny.getVideo(c, guid);                       // fuera de toda transacción
        } catch (BunnyException e) {
            log.info("No se pudo leer el vídeo {} en Bunny: {}", guid, e.getMessage());
            return Optional.empty();
        }
        return tx.execute(s -> videos.lockById(videoId).map(v -> {
            VideoStatus before = v.getStatus();
            boolean changed = remote.map(r -> applyRemote(v, r, c)).orElseGet(() -> v.markFailed("bunny-not-found"));
            if (changed && v.getStatus() != before) events.publishEvent(new VideoStatusChanged(v.getId(), v.getStatus()));
            return view(v);
        }));
    }

    /** Solo el estado de la API (spec §5); un código desconocido no cambia nada. */
    private static boolean applyRemote(MediaVideo v, BunnyVideo r, BunnyConfig c) {
        Optional<VideoStatus> next = BunnyStatus.fromApi(r.status());
        if (next.isEmpty()) return false;
        String thumb = c.cdnHost().isEmpty() || r.thumbnailFileName().isBlank() ? null
                : "https://" + c.cdnHost() + "/" + v.getExternalId() + "/" + r.thumbnailFileName();
        return v.applyRemote(next.get(), r.encodeProgress(), r.length(), r.storageSize(), thumb);
    }
```

- [ ] **Step 4: `material`**

`CourseItem.java` — añade:

```java
    public void setPublishWhenReady(boolean value) { this.publishWhenReady = value; touch(); }
```

`CourseItemRepository.java` — añade:

```java
    List<CourseItem> findByVideoId(UUID videoId);
```

`MaterialViews.java` — `ItemView` gana un componente final y `item(...)` lo rellena:

```java
    public record ItemView(UUID id, UUID sectionId, ItemKind kind, String title, int position, PublicationStatus status, Instant publishAt,
                           boolean visibleToStudents, FileInfo file, LinkInfo link, VideoInfo video, boolean publishWhenReady) { }
```

```java
        return new ItemView(i.getId(), i.getSectionId(), i.getKind(), i.getTitle(), i.getPosition(), i.getStatus(), i.getPublishAt(),
                visible, file, link, video, i.isPublishWhenReady());
```

`MaterialRequests.java`:

```java
    public record SetPublishWhenReady(@NotNull Boolean enabled) { }
```

`MaterialService.java` — imports `cloud.aulasvirtuales.lms.media.VideoStatus`, `cloud.aulasvirtuales.lms.media.VideoStatusChanged`; en `setItemPublication` (Plan 1, Task 10), justo después de `CourseItem i = editableItem(itemId);`, añade `i.setPublishWhenReady(false);   // una decisión manual gana a la automática`; y el bloque, al final de «vídeo (Bunny)»:

```java
    /** Casilla «Publicar cuando esté listo» (spec §6). Si el vídeo ya está listo, publica ahora; si falló, 409. */
    public ItemView setPublishWhenReady(UUID itemId, boolean enabled) {
        CourseItem i = editableItem(itemId);
        if (i.getKind() != ItemKind.VIDEO) throw new DomainException(ErrorCode.VALIDATION);
        VideoView v = videos.find(i.getVideoId()).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        Instant now = Instant.now();
        if (enabled && v.status() == VideoStatus.FAILED) throw new DomainException(ErrorCode.CONFLICT);
        if (enabled && v.status() == VideoStatus.READY) {
            publishNow(i, now);
            i.setPublishWhenReady(false);
        } else {
            i.setPublishWhenReady(enabled);
        }
        return views.item(i, section(i.getSectionId()), now);
    }

    /** Un vídeo quedó listo: se publican los ítems en borrador que lo pidieron (en la misma transacción que guarda el estado). */
    @EventListener
    public void onVideoStatusChanged(VideoStatusChanged event) {
        if (event.status() != VideoStatus.READY) return;
        Instant now = Instant.now();
        for (CourseItem i : items.findByVideoId(event.videoId())) {
            if (i.isPublishWhenReady() && i.getStatus() == PublicationStatus.DRAFT) {
                publishNow(i, now);
                i.setPublishWhenReady(false);
            }
        }
    }

    private void publishNow(CourseItem i, Instant now) {
        if (i.getStatus() == PublicationStatus.PUBLISHED) return;
        i.publish(now);
        events.publishEvent(new ItemPublished(i.getCourseId(), i.getSectionId(), i.getId()));
    }
```

`MaterialController.java` (import `…MaterialRequests.SetPublishWhenReady`):

```java
    @PutMapping("/items/{itemId}/publish-when-ready")
    public ItemView publishWhenReady(@PathVariable UUID itemId, @Valid @RequestBody SetPublishWhenReady b) {
        return material.setPublishWhenReady(itemId, b.enabled());
    }
```

- [ ] **Step 5: Ejecutar y ver que pasa**

Run: `cd backend && ./mvnw -q test -Dtest='VideoStatusFlowTest,VideoUploadFlowTest,MaterialPublicationFlowTest,MaterialSchedulerTest,ModularityTest'`
Expected: PASS.

- [ ] **Step 6: Commit**

```bash
git add backend/src/main/java/cloud/aulasvirtuales/lms/media backend/src/main/java/cloud/aulasvirtuales/lms/material \
  backend/src/test/java/cloud/aulasvirtuales/lms/material/internal/VideoStatusFlowTest.java
git commit -m "feat(backend): estado del vídeo leído en la API de Bunny y publicar cuando esté listo

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 12: Webhook público de Bunny (HMAC del cuerpo exacto, solo aviso)

**Files:**
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/media/internal/BunnyWebhookVerifier.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/media/internal/web/BunnyWebhookController.java`
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/media/internal/MediaService.java` (método `onBunnyWebhook`)
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/auth/internal/SecurityConfig.java` (l. 32-35 `permitAll`; l. 57-62 `ignored`)
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/tenancy/internal/resolve/TenantContextFilter.java` (l. 36-40, `shouldNotFilter`)
- Create: `backend/src/test/java/cloud/aulasvirtuales/lms/media/internal/BunnyWebhookVerifierTest.java`
- Create: `backend/src/test/java/cloud/aulasvirtuales/lms/material/internal/BunnyWebhookFlowTest.java`

**Interfaces:**
- Consumes: `BunnySignatures.hmacSha256Hex` (Task 5); `BunnyConfigProvider` (Task 6); función `media_video_tenant(text)` (Task 2); `MediaService.refreshFromProvider` (Task 11); `TenantContext.runAs`.
- Produces: `BunnyWebhookVerifier.verify(String readonlyKey, byte[] body, String signature, String version, String algorithm) → boolean` y constantes de cabecera; `MediaService.onBunnyWebhook(String guid)`; `POST /api/webhooks/bunny-stream` (público, sin contexto de institución).

- [ ] **Step 1: Escribir los tests que fallan**

`BunnyWebhookVerifierTest.java`:

```java
package cloud.aulasvirtuales.lms.media.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

/** Vectores de la Task 5 (openssl): el HMAC cubre los bytes exactos del cuerpo. */
class BunnyWebhookVerifierTest {

    static final String KEY = "test-readonly-key-0000";
    static final byte[] BODY = "{\"VideoLibraryId\":12345,\"VideoGuid\":\"8f1c2b9e-0000-4000-8000-000000000001\",\"Status\":3}".getBytes(StandardCharsets.UTF_8);
    static final String SIG = "4ea6d58f7a8967d0c862993f3b7e64dfec7e51bce298b0585a147a14481ddb58";

    @Test
    void acceptsTheExactBodyWithVersionV1AndHmacSha256() {
        assertThat(BunnyWebhookVerifier.verify(KEY, BODY, SIG, "v1", "hmac-sha256")).isTrue();
        assertThat(BunnyWebhookVerifier.verify(KEY, BODY, SIG.toUpperCase(), "v1", "HMAC-SHA256")).isTrue();
    }

    @Test
    void aReserializedBodyNoLongerMatches() {
        byte[] spaced = "{\"VideoLibraryId\": 12345, \"VideoGuid\": \"8f1c2b9e-0000-4000-8000-000000000001\", \"Status\": 3}".getBytes(StandardCharsets.UTF_8);
        assertThat(BunnyWebhookVerifier.verify(KEY, spaced, SIG, "v1", "hmac-sha256")).isFalse();
    }

    @Test
    void rejectsOtherVersionsAlgorithmsKeysAndMissingValues() {
        assertThat(BunnyWebhookVerifier.verify(KEY, BODY, SIG, "v2", "hmac-sha256")).isFalse();
        assertThat(BunnyWebhookVerifier.verify(KEY, BODY, SIG, "v1", "hmac-sha1")).isFalse();
        assertThat(BunnyWebhookVerifier.verify("otra-clave-000000", BODY, SIG, "v1", "hmac-sha256")).isFalse();
        assertThat(BunnyWebhookVerifier.verify("", BODY, SIG, "v1", "hmac-sha256")).isFalse();
        assertThat(BunnyWebhookVerifier.verify(KEY, BODY, null, "v1", "hmac-sha256")).isFalse();
        assertThat(BunnyWebhookVerifier.verify(KEY, BODY, SIG, null, null)).isFalse();
        assertThat(BunnyWebhookVerifier.verify(KEY, BODY, SIG.substring(1), "v1", "hmac-sha256")).isFalse();
    }
}
```

`BunnyWebhookFlowTest.java`:

```java
package cloud.aulasvirtuales.lms.material.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.media.VideoStatusChanged;
import cloud.aulasvirtuales.lms.media.internal.BunnySignatures;
import cloud.aulasvirtuales.lms.support.FakeBunny;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

@Import(MaterialFlowSupport.MemoryStorage.class)
@RecordApplicationEvents
class BunnyWebhookFlowTest extends VideoFlowSupport {

    static final String URI = "/api/webhooks/bunny-stream";
    static final String API_HOST = "api.aulasvirtuales.cloud";

    @Autowired ApplicationEvents events;

    static String body(String library, String guid, int status) {
        return "{\"VideoLibraryId\":" + library + ",\"VideoGuid\":\"" + guid + "\",\"Status\":" + status + "}";
    }

    static String sign(String body) { return BunnySignatures.hmacSha256Hex(FakeBunny.READONLY_KEY, body.getBytes(StandardCharsets.UTF_8)); }

    MvcTestResult post(String host, String body, String signature, String version, String algorithm) {
        var req = mvc.post().uri(URI).header("Host", host).contentType(MediaType.APPLICATION_JSON).content(body.getBytes(StandardCharsets.UTF_8));
        if (signature != null) req = req.header("X-BunnyStream-Signature", signature);
        if (version != null) req = req.header("X-BunnyStream-Signature-Version", version);
        if (algorithm != null) req = req.header("X-BunnyStream-Signature-Algorithm", algorithm);
        return req.exchange();
    }

    MvcTestResult notice(String guid, int status) {
        String b = body(FakeBunny.LIBRARY_ID, guid, status);
        return post(API_HOST, b, sign(b), "v1", "hmac-sha256");
    }

    long readyEvents() { return events.stream(VideoStatusChanged.class).filter(e -> e.status().name().equals("READY")).count(); }

    @Test
    void aSignedNoticeMakesTheServerReadTheRealStateFromTheApi() {
        String item = videoItem(section("Vídeos"), "clase.mp4", 10);
        String guid = guidOf(item);
        bunny.setStatus(guid, 4, 90, 1_234);                     // la API dice «Finished»
        assertThat(notice(guid, 3)).hasStatusOk();               // el webhook dice 3: se ignora el cuerpo
        assertThat(videoStatusOf(item)).isEqualTo("READY");
        assertThat(notice(guid, 5)).hasStatusOk();               // un cuerpo con «Error» no degrada nada: la API sigue diciendo 4
        assertThat(videoStatusOf(item)).isEqualTo("READY");
        assertThat(bunny.count("GET", "/videos/" + guid)).isEqualTo(2);
    }

    @Test
    void reachableOnTheApiHostWithoutATenantOrAToken() {
        String item = videoItem(section("Vídeos"), "clase.mp4", 10);
        String b = body(FakeBunny.LIBRARY_ID, guidOf(item), 3);
        assertThat(post(API_HOST, b, sign(b), "v1", "hmac-sha256")).hasStatusOk();          // no 404 TENANT_NOT_FOUND
        assertThat(post("aulasvirtuales.cloud", b, sign(b), "v1", "hmac-sha256")).hasStatusOk();
        assertThat(mvc.post().uri(URI).header("Host", API_HOST).header("Authorization", "Bearer basura").contentType(MediaType.APPLICATION_JSON)
                .content(b).header("X-BunnyStream-Signature", sign(b)).header("X-BunnyStream-Signature-Version", "v1")
                .header("X-BunnyStream-Signature-Algorithm", "hmac-sha256")).hasStatusOk();
    }

    @Test
    void rejectsBadSignaturesReserializedBodiesAndOtherAlgorithms() {
        String item = videoItem(section("Vídeos"), "clase.mp4", 10);
        String b = body(FakeBunny.LIBRARY_ID, guidOf(item), 3);
        String spaced = b.replace(":", ": ").replace(",", ", ");
        assertThat(post(API_HOST, b, "00" + sign(b).substring(2), "v1", "hmac-sha256")).hasStatus(401);
        assertThat(post(API_HOST, spaced, sign(b), "v1", "hmac-sha256")).hasStatus(401);
        assertThat(post(API_HOST, b, sign(b), "v2", "hmac-sha256")).hasStatus(401);
        assertThat(post(API_HOST, b, sign(b), "v1", "hmac-sha1")).hasStatus(401);
        assertThat(post(API_HOST, b, null, null, null)).hasStatus(401);
        settings.clear(rootId, cloud.aulasvirtuales.lms.settings.SettingKeys.BUNNY_READONLY_KEY);
        assertThat(post(API_HOST, b, sign(b), "v1", "hmac-sha256")).hasStatus(401);
        assertThat(bunny.count("GET", "/videos")).isZero();
    }

    @Test
    void duplicateAndOutOfOrderNoticesAreIdempotent() {
        String item = videoItem(section("Vídeos"), "clase.mp4", 10);
        String guid = guidOf(item);
        bunny.setStatus(guid, 4, 90, 1_234);
        for (int i = 0; i < 3; i++) assertThat(notice(guid, 3)).hasStatusOk();
        assertThat(notice(guid, 1)).hasStatusOk();              // aviso viejo («Uploaded») que llega tarde
        assertThat(videoStatusOf(item)).isEqualTo("READY");
        assertThat(readyEvents()).isEqualTo(1);
    }

    @Test
    void unknownVideosAndOtherLibrariesAreAcknowledgedWithoutCallingBunny() {
        assertThat(notice(UUID.randomUUID().toString(), 3)).hasStatusOk();
        String item = videoItem(section("Vídeos"), "clase.mp4", 10);
        String b = body("99999", guidOf(item), 3);
        assertThat(post(API_HOST, b, sign(b), "v1", "hmac-sha256")).hasStatusOk();
        String junk = "{\"VideoLibraryId\":12345,\"VideoGuid\":\"../../x\",\"Status\":3}";
        assertThat(post(API_HOST, junk, sign(junk), "v1", "hmac-sha256")).hasStatusOk();
        assertThat(bunny.count("GET", "/videos")).isZero();
    }

    @Test
    void aNoticeOnlyTouchesTheInstitutionThatOwnsTheVideo() {
        String mine = videoItem(section("Vídeos"), "mio.mp4", 10);
        TestFixtures.ProvisionedTenant other = fixtures.provision("whk");
        TenantApi otherApi = new TenantApi(mvc, other.host());
        String otherAdmin = otherApi.login(other.adminEmail(), other.adminPassword());
        String otherCourse = TenantApi.json(otherApi.post(otherAdmin, "/api/tenant/courses", "{\"shortName\":\"WHK\",\"fullName\":\"Otro\"}"), "$.id");
        String otherSection = TenantApi.json(otherApi.post(otherAdmin, "/api/tenant/courses/" + otherCourse + "/sections", "{\"title\":\"S\"}"), "$.id");
        String otherItem = TenantApi.json(otherApi.post(otherAdmin, "/api/tenant/courses/" + otherCourse + "/material/video-uploads",
                "{\"sectionId\":\"%s\",\"filename\":\"suyo.mp4\",\"sizeBytes\":10,\"contentType\":\"video/mp4\"}".formatted(otherSection)), "$.itemId");
        String otherGuid = ((java.util.List<Object>) TenantApi.json(otherApi.get(otherAdmin, "/api/tenant/courses/" + otherCourse + "/material"),
                "$.sections[*].items[?(@.id=='" + otherItem + "')].video.externalId")).get(0).toString();

        bunny.setStatus(otherGuid, 4, 10, 100);
        assertThat(notice(otherGuid, 3)).hasStatusOk();
        assertThat(videoStatusOf(mine)).isEqualTo("CREATED");
        assertThat(((java.util.List<Object>) TenantApi.json(otherApi.get(otherAdmin, "/api/tenant/courses/" + otherCourse + "/material"),
                "$.sections[*].items[?(@.id=='" + otherItem + "')].video.status")).get(0)).isEqualTo("READY");
    }
}
```

- [ ] **Step 2: Ejecutarlos y ver que fallan**

Run: `cd backend && ./mvnw -q test -Dtest='BunnyWebhookVerifierTest,BunnyWebhookFlowTest'`
Expected: FAIL de compilación — `cannot find symbol: class BunnyWebhookVerifier`.

- [ ] **Step 3: Implementación mínima**

`BunnyWebhookVerifier.java`:

```java
package cloud.aulasvirtuales.lms.media.internal;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Locale;

/** Verificación del webhook de Bunny Stream (spec §5): HMAC-SHA256 del cuerpo EXACTO, versión v1, comparación en tiempo constante. */
public final class BunnyWebhookVerifier {
    public static final String SIGNATURE = "X-BunnyStream-Signature";
    public static final String VERSION = "X-BunnyStream-Signature-Version";
    public static final String ALGORITHM = "X-BunnyStream-Signature-Algorithm";

    private BunnyWebhookVerifier() { }

    public static boolean verify(String readonlyKey, byte[] body, String signature, String version, String algorithm) {
        if (readonlyKey == null || readonlyKey.isBlank() || body == null || signature == null) return false;
        if (!"v1".equals(version) || algorithm == null || !"hmac-sha256".equals(algorithm.toLowerCase(Locale.ROOT))) return false;
        byte[] expected = BunnySignatures.hmacSha256Hex(readonlyKey, body).getBytes(StandardCharsets.US_ASCII);
        byte[] given = signature.trim().toLowerCase(Locale.ROOT).getBytes(StandardCharsets.US_ASCII);
        return MessageDigest.isEqual(expected, given);
    }
}
```

`MediaService.java` — en el bloque «Bunny»:

```java
    /**
     * Aviso de Bunny ya verificado: localiza la institución del vídeo con media_video_tenant (SECURITY DEFINER + política
     * definer_lookup, V12) y relee el estado por API dentro de su contexto. Un GUID desconocido no hace nada.
     */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public void onBunnyWebhook(String guid) {
        UUID tenant = jdbc.queryForObject("SELECT media_video_tenant(?)", UUID.class, guid);
        if (tenant == null) return;
        TenantContext.runAs(tenant, () -> {
            UUID videoId = tx.execute(s -> videos.findByProviderAndExternalId(MediaProvider.BUNNY, guid).map(MediaVideo::getId).orElse(null));
            if (videoId != null) refreshFromProvider(videoId);
        });
    }
```

`web/BunnyWebhookController.java`:

```java
package cloud.aulasvirtuales.lms.media.internal.web;

import cloud.aulasvirtuales.lms.media.internal.BunnyConfig;
import cloud.aulasvirtuales.lms.media.internal.BunnyConfigProvider;
import cloud.aulasvirtuales.lms.media.internal.BunnyWebhookVerifier;
import cloud.aulasvirtuales.lms.media.internal.MediaService;
import java.util.regex.Pattern;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Webhook de Bunny Stream: solo un AVISO. Se firma el cuerpo tal cual llegó (byte[], nunca reserializado), se ignora el
 * campo Status (sus códigos no coinciden con los de la API) y se relee el vídeo por API. Responde 200 aunque el vídeo no
 * exista, para que Bunny no reintente en vano; 401 si la firma no es válida.
 */
@RestController
public class BunnyWebhookController {

    private static final int MAX_BODY = 16 * 1024;
    private static final Pattern GUID = Pattern.compile("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");

    private final BunnyConfigProvider config;
    private final MediaService media;
    private final ObjectMapper mapper;

    public BunnyWebhookController(BunnyConfigProvider config, MediaService media, ObjectMapper mapper) {
        this.config = config;
        this.media = media;
        this.mapper = mapper;
    }

    @PostMapping("/api/webhooks/bunny-stream")
    public ResponseEntity<Void> receive(@RequestBody(required = false) byte[] body,
                                        @RequestHeader(value = BunnyWebhookVerifier.SIGNATURE, required = false) String signature,
                                        @RequestHeader(value = BunnyWebhookVerifier.VERSION, required = false) String version,
                                        @RequestHeader(value = BunnyWebhookVerifier.ALGORITHM, required = false) String algorithm) {
        BunnyConfig c = config.current();
        if (body == null || body.length > MAX_BODY || !BunnyWebhookVerifier.verify(c.readonlyKey(), body, signature, version, algorithm)) {
            return ResponseEntity.status(401).build();
        }
        JsonNode n;
        try {
            n = mapper.readTree(body);
        } catch (JacksonException e) {
            return ResponseEntity.ok().build();
        }
        String guid = n.path("VideoGuid").asString("");
        String library = n.path("VideoLibraryId").asString("");
        if (GUID.matcher(guid).matches() && library.equals(c.libraryId())) media.onBunnyWebhook(guid);
        return ResponseEntity.ok().build();
    }
}
```

`SecurityConfig.java` — tras la línea de `permitAll()` de los `POST` de `/api/auth/…` (l. 34-35):

```java
                    // Webhook de Bunny: público; se autentica por HMAC del cuerpo (BunnyWebhookController).
                    a.requestMatchers(HttpMethod.POST, "/api/webhooks/bunny-stream").permitAll();
```

y en `bearerTokenResolver`, dentro del `OrRequestMatcher` (l. 57-62), añade `paths.matcher("/api/webhooks/**"),` (un `Authorization` basura no debe dar 401 a Bunny).

`TenantContextFilter.shouldNotFilter` (l. 36-40):

```java
    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String p = request.getRequestURI();
        // Los webhooks llegan al host de la API (api.<dominio>), que no es de plataforma ni de institución: resuelven la
        // institución por sí mismos (Bunny: media_video_tenant) en lugar de por el host.
        return p.startsWith("/actuator") || p.startsWith("/internal/") || p.startsWith("/api/webhooks/");
    }
```

- [ ] **Step 4: Ejecutar y ver que pasa**

Run: `cd backend && ./mvnw -q test -Dtest='BunnyWebhookVerifierTest,BunnyWebhookFlowTest,TenantResolutionTest,AuthFlowTest,RefreshGraceTest,ModularityTest'`
Expected: PASS (los tests existentes de resolución de host y de autenticación siguen verdes con la exclusión de `/api/webhooks/`).

- [ ] **Step 5: Commit**

```bash
git add backend/src/main/java/cloud/aulasvirtuales/lms/media backend/src/main/java/cloud/aulasvirtuales/lms/auth/internal/SecurityConfig.java \
  backend/src/main/java/cloud/aulasvirtuales/lms/tenancy/internal/resolve/TenantContextFilter.java \
  backend/src/test/java/cloud/aulasvirtuales/lms/media/internal/BunnyWebhookVerifierTest.java \
  backend/src/test/java/cloud/aulasvirtuales/lms/material/internal/BunnyWebhookFlowTest.java
git commit -m "feat(backend): webhook de Bunny firmado con HMAC del cuerpo exacto que relee el estado por API

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 13: Sondeo de respaldo cada 2 min y cola de borrados remotos

**Files:**
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/media/internal/{MediaJobs,MediaScheduler}.java`
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/media/internal/RemoteDeletions.java` (Task 8: `claim`, `done`, `failed`)
- Create: `backend/src/test/java/cloud/aulasvirtuales/lms/material/internal/MediaJobsTest.java`

**Interfaces:**
- Consumes: `MediaService.refreshFromProvider` (Task 11); `BunnyHttpClient.deleteVideo` (Task 6); `TenantLookup.activeTenantIds()`, `TenantContext.runAs`; `BunnyProperties.pollMinAge`.
- Produces: `RemoteDeletions.Due(UUID id, String libraryId, String externalId, int attempts)`, `claim(int limit) → List<Due>` (reclama con `FOR UPDATE SKIP LOCKED` y programa el siguiente intento), `done(UUID)`, `failed(UUID, String)`; `MediaJobs.pollPending() → int` (institución actual), `processDeletions() → int` (global); `MediaScheduler` (`@Scheduled` con `app.media.bunny.poll-delay` y `deletion-delay`).

- [ ] **Step 1: Escribir el test que falla**

```java
package cloud.aulasvirtuales.lms.material.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.media.internal.MediaJobs;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.BunnyTestSettings;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

@Import(MaterialFlowSupport.MemoryStorage.class)
class MediaJobsTest extends VideoFlowSupport {

    @Autowired MediaJobs jobs;

    int poll() { return TenantContext.runAs(t.tenantId(), () -> jobs.pollPending()); }

    void quietFor(String guid, String interval) {
        tenantSql(jdbc -> jdbc.update("UPDATE media_video SET updated_at = now() - ?::interval WHERE external_id = ?", interval, guid));
    }

    Integer attempts(String guid) {
        return new JdbcTemplate(dataSource).queryForObject("SELECT attempts FROM media_remote_deletion WHERE external_id = ?", Integer.class, guid);
    }

    @Test
    void pollingOnlyRereadsVideosThatWentQuietForThreeMinutes() {
        String item = videoItem(section("Vídeos"), "clase.mp4", 10);
        String guid = guidOf(item);
        bunny.setStatus(guid, 4, 60, 500);
        assertThat(poll()).isZero();                             // recién creado: aún no
        quietFor(guid, "4 minutes");
        assertThat(poll()).isEqualTo(1);
        assertThat(videoStatusOf(item)).isEqualTo("READY");
        assertThat(poll()).isZero();                             // ya no está pendiente
    }

    @Test
    void aClaimedVideoIsNotPolledAgainRightAway() {
        String item = videoItem(section("Vídeos"), "clase.mp4", 10);
        String guid = guidOf(item);
        bunny.setStatus(guid, 2, 0, 0);                          // sigue en proceso
        quietFor(guid, "10 minutes");
        assertThat(poll()).isEqualTo(1);
        assertThat(poll()).isZero();                             // el reclamo renovó updated_at
        assertThat(videoStatusOf(item)).isEqualTo("PROCESSING");
    }

    @Test
    void deletingTheItemNeverWaitsForBunnyAndTheQueueRetriesUntilItAccepts() {
        String item = videoItem(section("Vídeos"), "clase.mp4", 10);
        String guid = guidOf(item);
        bunny.failWith("DELETE", "/videos", 500);
        assertThat(api.delete(teacher, "/api/tenant/items/" + item)).hasStatus(204);
        assertThat(jobs.processDeletions()).isZero();
        assertThat(attempts(guid)).isEqualTo(1);
        assertThat(jobs.processDeletions()).isZero();            // aún no toca: espera exponencial
        assertThat(attempts(guid)).isEqualTo(1);

        bunny.clearFailures();
        new JdbcTemplate(dataSource).update("UPDATE media_remote_deletion SET next_attempt_at = now() WHERE external_id = ?", guid);
        assertThat(jobs.processDeletions()).isGreaterThanOrEqualTo(1);
        assertThat(deletionQueued(guid)).isFalse();
        assertThat(bunny.video(guid)).isEmpty();
    }

    @Test
    void withoutBunnyTheJobsDoNothing() {
        BunnyTestSettings.clear(settings, rootId);
        assertThat(poll()).isZero();
        assertThat(jobs.processDeletions()).isZero();
    }
}
```

- [ ] **Step 2: Ejecutarlo y ver que falla**

Run: `cd backend && ./mvnw -q test -Dtest=MediaJobsTest`
Expected: FAIL de compilación — `cannot find symbol: class MediaJobs`.

- [ ] **Step 3: Implementación mínima**

`RemoteDeletions.java` — añade (imports `java.util.List`, `org.springframework.transaction.annotation.Transactional`):

```java
    public record Due(UUID id, String libraryId, String externalId, int attempts) { }

    /** Reclama hasta {@code limit} borrados vencidos y programa ya el siguiente intento: min(6 h, 1 min · 2^intentos). */
    @Transactional
    public List<Due> claim(int limit) {
        return jdbc.query("""
                UPDATE media_remote_deletion d
                   SET attempts = d.attempts + 1,
                       next_attempt_at = now() + least(interval '6 hours', interval '1 minute' * power(2, d.attempts))
                 WHERE d.id IN (SELECT id FROM media_remote_deletion WHERE next_attempt_at <= now()
                                ORDER BY next_attempt_at LIMIT ? FOR UPDATE SKIP LOCKED)
                RETURNING d.id, d.library_id, d.external_id, d.attempts""",
                (rs, i) -> new Due(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getInt(4)), limit);
    }

    public void done(UUID id) { jdbc.update("DELETE FROM media_remote_deletion WHERE id = ?", id); }

    public void failed(UUID id, String error) {
        String e = error == null ? "" : error;
        jdbc.update("UPDATE media_remote_deletion SET last_error = ? WHERE id = ?", e.length() > 200 ? e.substring(0, 200) : e, id);
    }
```

`MediaJobs.java`:

```java
package cloud.aulasvirtuales.lms.media.internal;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Cuerpo de las tareas periódicas de vídeo. El sondeo es por institución (bloqueo asesor + reclamo atómico renovando updated_at);
 * las llamadas a Bunny siempre fuera de transacción. La cola de borrados es global y se reparte con SKIP LOCKED.
 */
@Component
public class MediaJobs {
    private static final Logger log = LoggerFactory.getLogger(MediaJobs.class);
    private static final int POLL_BATCH = 50;
    private static final int DELETE_BATCH = 20;

    private final MediaService media;
    private final RemoteDeletions deletions;
    private final BunnyHttpClient bunny;
    private final BunnyConfigProvider config;
    private final BunnyProperties props;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;

    MediaJobs(MediaService media, RemoteDeletions deletions, BunnyHttpClient bunny, BunnyConfigProvider config, BunnyProperties props,
              JdbcTemplate jdbc, PlatformTransactionManager txManager) {
        this.media = media;
        this.deletions = deletions;
        this.bunny = bunny;
        this.config = config;
        this.props = props;
        this.jdbc = jdbc;
        this.tx = new TransactionTemplate(txManager);
    }

    /** Relee los vídeos pendientes (CREATED/UPLOADING/PROCESSING) sin noticias desde hace poll-min-age, por si el webhook no llegó. */
    public int pollPending() {
        if (!config.current().isConfigured()) return 0;
        Instant before = Instant.now().minus(props.pollMinAge());
        List<UUID> claimed = tx.execute(s -> {
            Boolean locked = jdbc.queryForObject(
                    "SELECT pg_try_advisory_xact_lock(hashtextextended('media-poll:' || coalesce(current_setting('app.tenant_id', true), ''), 0))",
                    Boolean.class);
            if (!Boolean.TRUE.equals(locked)) return List.<UUID>of();
            return jdbc.queryForList("""
                    UPDATE media_video SET updated_at = now()
                     WHERE id IN (SELECT id FROM media_video
                                   WHERE provider = 'BUNNY' AND status IN ('CREATED','UPLOADING','PROCESSING') AND updated_at < ?
                                   ORDER BY updated_at LIMIT ? FOR UPDATE SKIP LOCKED)
                    RETURNING id""", UUID.class, Timestamp.from(before), POLL_BATCH);
        });
        for (UUID id : claimed) media.refreshFromProvider(id);
        return claimed.size();
    }

    /** Borra en Bunny lo encolado (ítems eliminados, subidas descartadas). Un fallo solo reprograma el intento. */
    public int processDeletions() {
        BunnyConfig c = config.current();
        if (!c.isConfigured()) return 0;
        int done = 0;
        for (RemoteDeletions.Due d : deletions.claim(DELETE_BATCH)) {
            if (!d.libraryId().equals(c.libraryId())) {
                deletions.failed(d.id(), "pertenece a otra biblioteca (" + d.libraryId() + ")");
                continue;
            }
            try {
                bunny.deleteVideo(c, d.externalId());
                deletions.done(d.id());
                done++;
            } catch (BunnyException e) {
                deletions.failed(d.id(), e.getMessage());
                if (d.attempts() >= 10) log.warn("El vídeo {} sigue sin poder borrarse en Bunny tras {} intentos", d.externalId(), d.attempts());
            }
        }
        return done;
    }
}
```

`MediaScheduler.java`:

```java
package cloud.aulasvirtuales.lms.media.internal;

import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.tenancy.TenantLookup;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Sondeo de respaldo del estado de los vídeos y cola de borrados en Bunny (apagado con app.scheduling.enabled=false). */
@Component
@ConditionalOnProperty(name = "app.scheduling.enabled", havingValue = "true", matchIfMissing = true)
class MediaScheduler {
    private static final Logger log = LoggerFactory.getLogger(MediaScheduler.class);

    private final TenantLookup tenants;
    private final MediaJobs jobs;

    MediaScheduler(TenantLookup tenants, MediaJobs jobs) {
        this.tenants = tenants;
        this.jobs = jobs;
    }

    @Scheduled(fixedDelayString = "${app.media.bunny.poll-delay:PT2M}", initialDelayString = "${app.media.bunny.poll-initial-delay:PT1M}")
    void poll() {
        for (UUID tenantId : tenants.activeTenantIds()) {
            try {
                TenantContext.runAs(tenantId, () -> jobs.pollPending());
            } catch (RuntimeException e) {
                log.warn("Sondeo de vídeos fallido para el tenant {}: {}", tenantId, e.toString());
            }
        }
    }

    @Scheduled(fixedDelayString = "${app.media.bunny.deletion-delay:PT1M}", initialDelayString = "${app.media.bunny.deletion-initial-delay:PT1M}")
    void deletions() {
        try {
            jobs.processDeletions();
        } catch (RuntimeException e) {
            log.warn("Cola de borrados de Bunny fallida: {}", e.toString());
        }
    }
}
```

- [ ] **Step 4: Ejecutar y ver que pasa**

Run: `cd backend && ./mvnw -q test -Dtest='MediaJobsTest,ModularityTest'`
Expected: PASS (`ModularityTest` acepta `media → tenancy`: no hay ciclo).

- [ ] **Step 5: Commit**

```bash
git add backend/src/main/java/cloud/aulasvirtuales/lms/media/internal \
  backend/src/test/java/cloud/aulasvirtuales/lms/material/internal/MediaJobsTest.java
git commit -m "feat(backend): sondeo de respaldo de vídeos pendientes y cola de borrados en Bunny con reintentos

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 14: Reproducción firmada de 15 minutos

**Files:**
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/media/PlaybackUrl.java`
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/media/Videos.java` (método nuevo)
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/media/internal/MediaService.java` (bloque «Bunny»: `playbackUrl`)
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/material/internal/MaterialService.java` (`playback`)
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/material/internal/web/MaterialController.java` (endpoint)
- Create: `backend/src/test/java/cloud/aulasvirtuales/lms/material/internal/VideoPlaybackFlowTest.java`

**Interfaces:**
- Consumes: `BunnySignatures.playbackToken` (Task 5); `BunnyConfig.canSignPlayback`, `BunnyProperties.playerBaseUrl/playbackTtl` (Task 6); `MaterialAccess.requireView/canEdit`, `CourseSection/CourseItem.liveAt` (Plan 1).
- Produces: `record PlaybackUrl(String embedUrl, Instant expiresAt)` (`expiresAt` nulo para YouTube); `Videos.playbackUrl(UUID videoId) → PlaybackUrl` (409 `VIDEO_NOT_READY`, 409 `MEDIA_NOT_CONFIGURED` sin clave de token); `MaterialService.playback(UUID itemId) → PlaybackUrl`; REST `GET /api/tenant/items/{itemId}/playback` con `Cache-Control: no-store`.

- [ ] **Step 1: Escribir el test que falla**

```java
package cloud.aulasvirtuales.lms.material.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.media.Videos;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.FakeBunny;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.time.Instant;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;

@Import(MaterialFlowSupport.MemoryStorage.class)
class VideoPlaybackFlowTest extends VideoFlowSupport {

    static final Pattern EMBED = Pattern.compile("^https://player\\.mediadelivery\\.net/embed/12345/([0-9a-f-]{36})\\?token=([0-9a-f]{64})&expires=(\\d+)$");

    @Autowired Videos videos;

    String playback(String itemId) { return "/api/tenant/items/" + itemId + "/playback"; }

    String readyVideo(String sectionId) {
        String item = videoItem(sectionId, "clase.mp4", 10);
        bunny.setStatus(guidOf(item), 4, 60, 500);
        TenantContext.runAs(t.tenantId(), () -> videos.refreshFromProvider(UUID.fromString(videoIdOf(item))));
        return item;
    }

    @Test
    void studentsGetASignedFifteenMinuteUrlOnlyForPublishedItems() {
        String s = section("Vídeos");
        String item = readyVideo(s);
        assertThat(api.get(student, playback(item))).hasStatus(404);       // borrador: ni siquiera existe para la alumna
        publishSection(s);
        publishItem(item);

        var r = api.get(student, playback(item));
        assertThat(r).hasStatusOk();
        assertThat(r.getResponse().getHeader("Cache-Control")).contains("no-store");
        String url = TenantApi.json(r, "$.embedUrl");
        Matcher m = EMBED.matcher(url);
        assertThat(m.matches()).as(url).isTrue();
        assertThat(m.group(1)).isEqualTo(guidOf(item));
        long expires = Long.parseLong(m.group(3));
        long now = Instant.now().getEpochSecond();
        assertThat(expires).isBetween(now + 900 - 60, now + 900 + 60);
        assertThat(m.group(2)).isEqualTo(sha256(FakeBunny.TOKEN_KEY + guidOf(item) + expires));
        assertThat(Instant.parse(TenantApi.json(r, "$.expiresAt")).getEpochSecond()).isEqualTo(expires);
        assertThat(api.get(outsider, playback(item))).hasStatus(403);
    }

    @Test
    void teachersPreviewTheirDrafts() {
        String item = readyVideo(section("Vídeos"));
        assertThat(api.get(teacher, playback(item))).hasStatusOk();
    }

    @Test
    void notReadyAndMissingTokenKeyAreConflicts() {
        String s = section("Vídeos");
        String pending = videoItem(s, "pendiente.mp4", 10);
        assertThat(api.get(teacher, playback(pending))).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("VIDEO_NOT_READY");
        String ready = readyVideo(s);
        settings.clear(rootId, SettingKeys.BUNNY_TOKEN_KEY);
        assertThat(api.get(teacher, playback(ready))).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("MEDIA_NOT_CONFIGURED");
    }

    @Test
    void youTubeItemsReturnTheirNoCookieEmbedAndOtherKindsAreNotFound() {
        String s = section("Vídeos");
        String yt = youtube(s, "https://youtu.be/dQw4w9WgXcQ");
        var r = api.get(teacher, playback(yt));
        assertThat(r).hasStatusOk().bodyJson().extractingPath("$.embedUrl").isEqualTo("https://www.youtube-nocookie.com/embed/dQw4w9WgXcQ");
        assertThat(r).bodyJson().extractingPath("$.expiresAt").isNull();
        assertThat(api.get(teacher, playback(link(s, "Enlace", "https://example.org")))).hasStatus(404);
    }

    @Test
    void anotherInstitutionCannotSignOurVideos() {
        String item = readyVideo(section("Vídeos"));
        TestFixtures.ProvisionedTenant other = fixtures.provision("pbk");
        TenantApi otherApi = new TenantApi(mvc, other.host());
        String otherAdmin = otherApi.login(other.adminEmail(), other.adminPassword());
        assertThat(otherApi.get(otherAdmin, playback(item))).hasStatus(404);
    }
}
```

- [ ] **Step 2: Ejecutarlo y ver que falla**

Run: `cd backend && ./mvnw -q test -Dtest=VideoPlaybackFlowTest`
Expected: FAIL — `GET /api/tenant/items/{id}/playback` responde 404 en `teachersPreviewTheirDrafts` (no hay endpoint).

- [ ] **Step 3: Implementación mínima**

`media/PlaybackUrl.java`:

```java
package cloud.aulasvirtuales.lms.media;

import java.time.Instant;

/** URL del reproductor. Para Bunny va firmada y caduca en {@code expiresAt}; para YouTube {@code expiresAt} es nulo. */
public record PlaybackUrl(String embedUrl, Instant expiresAt) { }
```

`Videos.java` — añade:

```java
    /** URL de reproducción: Bunny firmada 15 min (409 VIDEO_NOT_READY / MEDIA_NOT_CONFIGURED) o YouTube sin cookies. */
    PlaybackUrl playbackUrl(UUID videoId);
```

`MediaService.java` — en el bloque «Bunny» (imports `cloud.aulasvirtuales.lms.media.PlaybackUrl`, `java.time.temporal.ChronoUnit`):

```java
    @Override
    @Transactional(readOnly = true)
    public PlaybackUrl playbackUrl(UUID videoId) {
        MediaVideo v = videos.findById(videoId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        if (v.getProvider() == MediaProvider.YOUTUBE) return new PlaybackUrl(new YouTubeLink(v.getExternalId()).embedUrl(), null);
        if (v.getStatus() != VideoStatus.READY) throw new DomainException(ErrorCode.VIDEO_NOT_READY);
        BunnyConfig c = bunnyConfig.current();
        if (!c.canSignPlayback()) throw new DomainException(ErrorCode.MEDIA_NOT_CONFIGURED);
        Instant expiresAt = Instant.now().plus(bunnyProps.playbackTtl()).truncatedTo(ChronoUnit.SECONDS);
        long expires = expiresAt.getEpochSecond();
        String token = BunnySignatures.playbackToken(c.tokenKey(), v.getExternalId(), expires);
        return new PlaybackUrl(bunnyProps.playerBaseUrl() + "/" + c.libraryId() + "/" + v.getExternalId()
                + "?token=" + token + "&expires=" + expires, expiresAt);
    }
```

`MaterialService.java` — en el bloque «vídeo (Bunny)» (import `cloud.aulasvirtuales.lms.media.PlaybackUrl`):

```java
    /** Exige sesión y acceso efectivo; a quien no edita solo se le firma si sección e ítem están vivos (si no, 404). */
    @Transactional(readOnly = true)
    public PlaybackUrl playback(UUID itemId) {
        CourseItem i = items.findById(itemId).filter(x -> x.getKind() == ItemKind.VIDEO)
                .orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        CourseView c = access.requireView(i.getCourseId());
        if (!access.canEdit(c)) {
            Instant now = Instant.now();
            if (!section(i.getSectionId()).liveAt(now) || !i.liveAt(now)) throw new DomainException(ErrorCode.NOT_FOUND);
        }
        return videos.playbackUrl(i.getVideoId());
    }
```

`MaterialController.java` (import `cloud.aulasvirtuales.lms.media.PlaybackUrl`):

```java
    /** URL firmada de 15 min: nunca se cachea (ni en el navegador ni en el BFF). */
    @GetMapping("/items/{itemId}/playback")
    public ResponseEntity<PlaybackUrl> playback(@PathVariable UUID itemId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(material.playback(itemId));
    }
```

- [ ] **Step 4: Ejecutar y ver que pasa**

Run: `cd backend && ./mvnw -q test -Dtest='VideoPlaybackFlowTest,MaterialFilesFlowTest,ModularityTest'`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add backend/src/main/java/cloud/aulasvirtuales/lms/media backend/src/main/java/cloud/aulasvirtuales/lms/material \
  backend/src/test/java/cloud/aulasvirtuales/lms/material/internal/VideoPlaybackFlowTest.java
git commit -m "feat(backend): reproducción de Bunny con token firmado de 15 minutos y sin caché

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 15: Limpieza de lo abandonado (subidas de vídeo, assets pendientes y material huérfano)

**Files:**
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/storage/Assets.java` (Plan 1, Task 4: dos métodos nuevos)
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/storage/internal/repo/AssetRepository.java` (Plan 1: dos consultas)
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/storage/internal/AssetService.java` (dos métodos tras `delete`)
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/media/Videos.java`, `media/internal/MediaService.java`, `media/internal/repo/MediaVideoRepository.java` (`staleUploads`)
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/material/internal/{MaterialService,MaterialJobs,MaterialScheduler}.java` (Plan 1, Tasks 8 y 11)
- Modify: `backend/src/main/resources/application.yml` (bloque `app.material` del Plan 1)
- Create: `backend/src/test/java/cloud/aulasvirtuales/lms/material/internal/MaterialCleanupTest.java`

**Interfaces:**
- Consumes: `Assets.delete` (Plan 1); `MaterialService.removeItem/lockCourse/applyItemPositions` (Plan 1); `Videos.delete` (Task 8).
- Produces: `Assets.deleteStalePending(Instant before) → int`, `Assets.readyIdsCompletedBefore(AssetPurpose, Instant before) → List<UUID>`; `Videos.staleUploads(Instant before) → List<UUID>`; `MaterialService.CleanupResult(int staleVideos, int pendingAssets, int orphanAssets)`, `MaterialService.cleanup(Instant now, Duration staleUploadAge, Duration orphanAge) → CleanupResult`; `MaterialJobs.cleanup() → CleanupResult` (bloqueo `material-cleanup:<tenant>`); `MaterialScheduler.cleanup()` (`app.material.cleanup-delay` = `PT1H`); propiedades `app.material.stale-upload-age` = `PT48H`, `app.material.orphan-asset-age` = `PT24H`.

- [ ] **Step 1: Escribir el test que falla**

```java
package cloud.aulasvirtuales.lms.material.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.storage.AssetPurpose;
import cloud.aulasvirtuales.lms.storage.Assets;
import cloud.aulasvirtuales.lms.storage.UploadRequest;
import cloud.aulasvirtuales.lms.storage.UploadTicket;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;

@Import(MaterialFlowSupport.MemoryStorage.class)
class MaterialCleanupTest extends VideoFlowSupport {

    @Autowired MaterialJobs jobs;
    @Autowired Assets assets;

    MaterialService.CleanupResult cleanup() { return TenantContext.runAs(t.tenantId(), () -> jobs.cleanup()); }

    void age(String sql, Object id) { tenantSql(jdbc -> jdbc.update(sql, id)); }

    UUID readyMaterialWithoutItem(String name) {
        UploadTicket ticket = TenantContext.runAs(t.tenantId(), () -> assets.requestUpload(
                new UploadRequest(name, "application/pdf", 4, UploadRequest.Visibility.PRIVATE, AssetPurpose.COURSE_MATERIAL), t.adminUserId()));
        storage.put(key(ticket.assetId().toString()), "application/pdf", new byte[4]);
        TenantContext.runAs(t.tenantId(), () -> assets.complete(ticket.assetId()));
        return ticket.assetId();
    }

    @Test
    void abandonedVideoUploadsAreRemovedAfter48Hours() {
        String s = section("Vídeos");
        String old = videoItem(s, "vieja.mp4", 100);
        String recent = videoItem(s, "nueva.mp4", 100);
        String oldGuid = guidOf(old);
        age("UPDATE media_video SET created_at = now() - interval '49 hours' WHERE external_id = ?", oldGuid);

        MaterialService.CleanupResult r = cleanup();
        assertThat(r.staleVideos()).isEqualTo(1);
        assertThat(itemTitles(teacher, s)).containsExactly("nueva");
        assertThat((java.util.List<Object>) cloud.aulasvirtuales.lms.support.TenantApi.json(getMaterial(teacher, false), "$.sections[0].items[*].position"))
                .containsExactly(0);                                // posiciones densas tras quitar el ítem
        assertThat(deletionQueued(oldGuid)).isTrue();
        assertThat(deletionQueued(guidOf(recent))).isFalse();
        assertThat(videoBytesUsed()).isEqualTo(100);
    }

    @Test
    void videosThatFinishedUploadingAreNeverCleanedAsAbandoned() {
        String s = section("Vídeos");
        String item = videoItem(s, "procesando.mp4", 100);
        String guid = guidOf(item);
        tenantSql(jdbc -> jdbc.update("UPDATE media_video SET status = 'PROCESSING', created_at = now() - interval '72 hours' WHERE external_id = ?", guid));
        assertThat(cleanup().staleVideos()).isZero();
        assertThat(itemTitles(teacher, s)).containsExactly("procesando");
    }

    @Test
    void pendingAndOrphanedFilesAreDeletedAfter24HoursButReferencedOnesStay() {
        String s = section("Archivos");
        String pending = ticket(teacher, "nunca-subido.pdf", "application/pdf", 4);
        age("UPDATE asset SET created_at = now() - interval '25 hours' WHERE id = ?::uuid", pending);
        String freshPending = ticket(teacher, "subiendo.pdf", "application/pdf", 4);

        UUID orphan = readyMaterialWithoutItem("huerfano.pdf");
        age("UPDATE asset SET completed_at = now() - interval '25 hours' WHERE id = ?", orphan);
        UUID freshOrphan = readyMaterialWithoutItem("recien.pdf");

        String used = uploadFile(s, "usado.pdf", "application/pdf", new byte[]{1, 2, 3, 4});
        tenantSql(jdbc -> jdbc.update("UPDATE asset SET completed_at = now() - interval '25 hours' WHERE purpose = 'COURSE_MATERIAL' AND original_filename = 'usado.pdf'"));

        MaterialService.CleanupResult r = cleanup();
        assertThat(r.pendingAssets()).isEqualTo(1);
        assertThat(r.orphanAssets()).isEqualTo(1);
        assertThat(TenantContext.runAs(t.tenantId(), () -> assets.find(UUID.fromString(pending)))).isEmpty();
        assertThat(TenantContext.runAs(t.tenantId(), () -> assets.find(UUID.fromString(freshPending)))).isPresent();
        assertThat(TenantContext.runAs(t.tenantId(), () -> assets.find(orphan))).isEmpty();
        assertThat(storage.exists(key(orphan.toString()))).isFalse();
        assertThat(TenantContext.runAs(t.tenantId(), () -> assets.find(freshOrphan))).isPresent();
        assertThat(itemTitles(teacher, s)).containsExactly("usado");
        assertThat(api.get(teacher, "/api/tenant/items/" + used + "/file?disposition=attachment")).hasStatusOk();
    }
}
```

- [ ] **Step 2: Ejecutarlo y ver que falla**

Run: `cd backend && ./mvnw -q test -Dtest=MaterialCleanupTest`
Expected: FAIL de compilación — `cannot find symbol: method cleanup()` / `class CleanupResult`.

- [ ] **Step 3: `storage` y `media`**

`Assets.java` — añade (imports `java.time.Instant`, `java.util.List`):

```java
    /** Borra los assets PENDING creados antes de {@code before} (subidas abandonadas): fila ya, objeto tras el commit. */
    int deleteStalePending(Instant before);
    /** Ids de los assets READY de ese propósito completados antes de {@code before} (para buscar huérfanos). */
    List<UUID> readyIdsCompletedBefore(AssetPurpose purpose, Instant before);
```

`AssetRepository.java` — añade (imports `java.time.Instant`, `java.util.List`):

```java
    @Query("select a.id from Asset a where a.status = :status and a.createdAt < :before")
    List<UUID> idsByStatusCreatedBefore(@Param("status") Asset.Status status, @Param("before") Instant before);

    @Query("select a.id from Asset a where a.purpose = :purpose and a.status = :status and a.completedAt < :before")
    List<UUID> idsByPurposeStatusCompletedBefore(@Param("purpose") AssetPurpose purpose, @Param("status") Asset.Status status,
                                                 @Param("before") Instant before);
```

`AssetService.java` — tras `delete` (imports `java.time.Instant`, `java.util.List`):

```java
    @Override
    public int deleteStalePending(Instant before) {
        List<UUID> ids = assets.idsByStatusCreatedBefore(Asset.Status.PENDING, before);
        ids.forEach(this::delete);
        return ids.size();
    }

    @Override
    @Transactional(readOnly = true)
    public List<UUID> readyIdsCompletedBefore(AssetPurpose purpose, Instant before) {
        return assets.idsByPurposeStatusCompletedBefore(purpose, Asset.Status.READY, before);
    }
```

`Videos.java` — añade (imports `java.time.Instant`, `java.util.List`):

```java
    /** Vídeos de Bunny en CREATED/UPLOADING creados antes de {@code before} (subidas abandonadas, spec §5). */
    List<UUID> staleUploads(Instant before);
```

`MediaVideoRepository.java` — añade (imports `cloud.aulasvirtuales.lms.media.VideoStatus`, `java.time.Instant`, `java.util.Collection`, `java.util.List`):

```java
    @Query("select v.id from MediaVideo v where v.provider = :provider and v.status in :statuses and v.createdAt < :before")
    List<UUID> idsCreatedBefore(@Param("provider") MediaProvider provider, @Param("statuses") Collection<VideoStatus> statuses,
                                @Param("before") Instant before);
```

`MediaService.java` — en el bloque «Bunny»:

```java
    @Override
    @Transactional(readOnly = true)
    public List<UUID> staleUploads(Instant before) {
        return videos.idsCreatedBefore(MediaProvider.BUNNY, List.of(VideoStatus.CREATED, VideoStatus.UPLOADING), before);
    }
```

- [ ] **Step 4: `material`**

`MaterialService.java` — imports `java.time.Duration`, `cloud.aulasvirtuales.lms.storage.AssetPurpose` (si falta); al final del bloque «vídeo (Bunny)»:

```java
    public record CleanupResult(int staleVideos, int pendingAssets, int orphanAssets) { }

    /**
     * Limpieza de lo abandonado (spec §5 y punto reservado del Plan 1): vídeos de Bunny que nunca terminaron de subirse
     * (con su ítem; el borrado remoto va a la cola), assets PENDING y material READY sin ítem. Corre en la institución actual.
     */
    public CleanupResult cleanup(Instant now, Duration staleUploadAge, Duration orphanAge) {
        int staleVideos = 0;
        for (UUID videoId : videos.staleUploads(now.minus(staleUploadAge))) {
            List<CourseItem> owners = items.findByVideoId(videoId);
            if (owners.isEmpty()) videos.delete(videoId);
            for (CourseItem i : owners) {
                lockCourse(i.getCourseId());
                UUID sectionId = i.getSectionId();
                removeItem(i);
                applyItemPositions(items.findBySectionIdOrderByPositionAsc(sectionId));
            }
            staleVideos++;
        }
        int pending = assets.deleteStalePending(now.minus(orphanAge));
        int orphans = 0;
        for (UUID assetId : assets.readyIdsCompletedBefore(AssetPurpose.COURSE_MATERIAL, now.minus(orphanAge))) {
            if (!items.existsByAssetId(assetId)) {
                assets.delete(assetId);
                orphans++;
            }
        }
        return new CleanupResult(staleVideos, pending, orphans);
    }
```

`MaterialJobs.java` — campos y constructor nuevos y método `cleanup` (imports `java.time.Duration`, `org.springframework.beans.factory.annotation.Value`):

```java
    private final MaterialService material;
    private final JdbcTemplate jdbc;
    private final Duration staleUploadAge;
    private final Duration orphanAssetAge;

    MaterialJobs(MaterialService material, JdbcTemplate jdbc,
                 @Value("${app.material.stale-upload-age:PT48H}") Duration staleUploadAge,
                 @Value("${app.material.orphan-asset-age:PT24H}") Duration orphanAssetAge) {
        this.material = material;
        this.jdbc = jdbc;
        this.staleUploadAge = staleUploadAge;
        this.orphanAssetAge = orphanAssetAge;
    }

    @Transactional
    public MaterialService.CleanupResult cleanup() {
        Boolean locked = jdbc.queryForObject(
                "SELECT pg_try_advisory_xact_lock(hashtextextended('material-cleanup:' || coalesce(current_setting('app.tenant_id', true), ''), 0))",
                Boolean.class);
        if (!Boolean.TRUE.equals(locked)) return new MaterialService.CleanupResult(0, 0, 0);
        return material.cleanup(Instant.now(), staleUploadAge, orphanAssetAge);
    }
```

`MaterialScheduler.java` — método nuevo:

```java
    @Scheduled(fixedDelayString = "${app.material.cleanup-delay:PT1H}", initialDelayString = "${app.material.cleanup-initial-delay:PT5M}")
    void cleanup() {
        for (UUID tenantId : tenants.activeTenantIds()) {
            try {
                TenantContext.runAs(tenantId, () -> jobs.cleanup());
            } catch (RuntimeException e) {
                log.warn("Limpieza de material fallida para el tenant {}: {}", tenantId, e.toString());
            }
        }
    }
```

`application.yml`, dentro de `app.material` (tras `publish-delay` del Plan 1):

```yaml
    # Limpieza de lo abandonado: subidas de vídeo sin terminar (48 h), assets PENDING y material READY sin ítem (24 h).
    cleanup-delay: ${MATERIAL_CLEANUP_DELAY:PT1H}
    stale-upload-age: PT48H
    orphan-asset-age: PT24H
```

- [ ] **Step 5: Ejecutar y ver que pasa**

Run: `cd backend && ./mvnw -q test -Dtest='MaterialCleanupTest,MaterialSchedulerTest,AssetPurposeTest,ThemeFlowTest,ModularityTest'`
Expected: PASS.

- [ ] **Step 6: Commit**

```bash
git add backend/src/main/java/cloud/aulasvirtuales/lms/storage backend/src/main/java/cloud/aulasvirtuales/lms/media \
  backend/src/main/java/cloud/aulasvirtuales/lms/material backend/src/main/resources/application.yml \
  backend/src/test/java/cloud/aulasvirtuales/lms/material/internal/MaterialCleanupTest.java
git commit -m "feat(backend): limpieza de subidas de vídeo abandonadas, assets pendientes y material huérfano

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 16: Cuotas de vídeo en la API de plataforma

**Files:**
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/material/internal/web/QuotaDtos.java` (Plan 1, Task 14: archivo completo)
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/material/internal/web/PlatformQuotaController.java` (Plan 1: `defaults`, `updateDefaults`, `updateTenantQuota`, `view`)
- Modify: `backend/src/test/java/cloud/aulasvirtuales/lms/material/internal/web/PlatformQuotaControllerTest.java` (Plan 1: test nuevo y limpieza de Bunny)

**Interfaces:**
- Consumes: `QuotaService.defaults/current/override/saveOverride` (Task 9); `SettingKeys.MATERIAL_DEFAULT_VIDEO_*` (Task 4); `BunnyTestSettings` (Task 6).
- Produces: `QuotaDefaultsDto(Long fileBytesLimit, Long maxFileBytes, Long videoBytesLimit, Long maxVideoBytes)` (vídeo opcional en el PUT: ausente = sin cambio); `TenantQuotaUpdate(Long fileBytesLimit, Long maxFileBytes, Long videoBytesLimit, Long maxVideoBytes)` (PUT reemplaza las cuatro; nulo = valor por defecto); `TenantQuotaDto(UUID tenantId, Long fileBytesLimit, Long maxFileBytes, long effectiveFileBytesLimit, long effectiveMaxFileBytes, long fileBytesUsed, Long videoBytesLimit, Long maxVideoBytes, long effectiveVideoBytesLimit, long effectiveMaxVideoBytes, long videoBytesUsed)`.

- [ ] **Step 1: Escribir el test que falla**

En `PlatformQuotaControllerTest.java` añade el test (imports `cloud.aulasvirtuales.lms.support.BunnyTestSettings`, `cloud.aulasvirtuales.lms.support.FakeBunny`) y, en el `@AfterEach` existente, `BunnyTestSettings.clear(settings, rootId);`:

```java
    @Test
    void videoQuotasAreManagedLikeFileQuotasAndApplyToUploads() {
        var d = get("/api/platform/material/quota-defaults");
        assertThat(d).hasStatusOk().bodyJson().extractingPath("$.videoBytesLimit").isEqualTo(53_687_091_200L);
        assertThat(d).bodyJson().extractingPath("$.maxVideoBytes").isEqualTo(5_368_709_120L);
        assertThat(put("/api/platform/material/quota-defaults",
                "{\"fileBytesLimit\":1073741824,\"maxFileBytes\":104857600,\"videoBytesLimit\":2147483648,\"maxVideoBytes\":1073741824}"))
                .hasStatusOk().bodyJson().extractingPath("$.videoBytesLimit").isEqualTo(2_147_483_648L);
        assertThat(put("/api/platform/material/quota-defaults", "{\"fileBytesLimit\":1,\"maxFileBytes\":1,\"videoBytesLimit\":0}")).hasStatus(422);

        String uri = "/api/platform/tenants/" + t.tenantId() + "/quota";
        var r = put(uri, "{\"fileBytesLimit\":null,\"maxFileBytes\":null,\"videoBytesLimit\":1000,\"maxVideoBytes\":null}");
        assertThat(r).hasStatusOk().bodyJson().extractingPath("$.effectiveVideoBytesLimit").isEqualTo(1000);
        assertThat(r).bodyJson().extractingPath("$.effectiveMaxVideoBytes").isEqualTo(1_073_741_824);
        assertThat(r).bodyJson().extractingPath("$.videoBytesUsed").isEqualTo(0);
        assertThat(r).bodyJson().extractingPath("$.videoBytesLimit").isEqualTo(1000);

        FakeBunny.get().reset();
        BunnyTestSettings.configure(settings, rootId);
        TenantApi api = new TenantApi(mvc, t.host());
        String admin = api.login(t.adminEmail(), t.adminPassword());
        String course = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"PQV\",\"fullName\":\"Vídeo\"}"), "$.id");
        String section = TenantApi.json(api.post(admin, "/api/tenant/courses/" + course + "/sections", "{\"title\":\"S\"}"), "$.id");
        assertThat(api.post(admin, "/api/tenant/courses/" + course + "/material/video-uploads",
                "{\"sectionId\":\"%s\",\"filename\":\"a.mp4\",\"sizeBytes\":2000,\"contentType\":\"video/mp4\"}".formatted(section))).hasStatus(409);
        assertThat(settings.recentAudit(20)).anyMatch(e -> "material.quota.update".equals(e.action()) && e.detail().contains("video=1000"));
    }
```

- [ ] **Step 2: Ejecutarlo y ver que falla**

Run: `cd backend && ./mvnw -q test -Dtest=PlatformQuotaControllerTest`
Expected: FAIL — `$.videoBytesLimit` no existe en la respuesta de `quota-defaults`.

- [ ] **Step 3: Implementación mínima**

`QuotaDtos.java` completo:

```java
package cloud.aulasvirtuales.lms.material.internal.web;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.util.UUID;

/** DTO de la API de plataforma (archivos de la fase 1 + vídeo de la fase 2, al final de cada record). */
public final class QuotaDtos {
    private QuotaDtos() { }

    static final long MAX_BYTES = 1L << 50;

    /** En el PUT, los campos de vídeo ausentes no cambian (los clientes de la fase 1 solo envían los de archivos). */
    public record QuotaDefaultsDto(@NotNull @Positive @Max(MAX_BYTES) Long fileBytesLimit, @NotNull @Positive @Max(MAX_BYTES) Long maxFileBytes,
                                   @Positive @Max(MAX_BYTES) Long videoBytesLimit, @Positive @Max(MAX_BYTES) Long maxVideoBytes) { }

    /** Reemplaza las cuatro cuotas de la institución; nulo (o ausente) = usar el valor por defecto de plataforma. */
    public record TenantQuotaUpdate(@Positive @Max(MAX_BYTES) Long fileBytesLimit, @Positive @Max(MAX_BYTES) Long maxFileBytes,
                                    @Positive @Max(MAX_BYTES) Long videoBytesLimit, @Positive @Max(MAX_BYTES) Long maxVideoBytes) { }

    public record TenantQuotaDto(UUID tenantId, Long fileBytesLimit, Long maxFileBytes, long effectiveFileBytesLimit,
                                 long effectiveMaxFileBytes, long fileBytesUsed,
                                 Long videoBytesLimit, Long maxVideoBytes, long effectiveVideoBytesLimit,
                                 long effectiveMaxVideoBytes, long videoBytesUsed) { }
}
```

`PlatformQuotaController.java` — sustituye `defaults`, `updateDefaults`, `updateTenantQuota` y `view` (import `java.util.LinkedHashMap`):

```java
    @GetMapping("/material/quota-defaults")
    public QuotaDefaultsDto defaults() {
        QuotaService.Defaults d = quotas.defaults();
        return new QuotaDefaultsDto(d.fileBytesLimit(), d.maxFileBytes(), d.videoBytesLimit(), d.maxVideoBytes());
    }

    @PutMapping("/material/quota-defaults")
    public QuotaDefaultsDto updateDefaults(@Valid @RequestBody QuotaDefaultsDto body) {
        Map<String, String> values = new LinkedHashMap<>();
        values.put(SettingKeys.MATERIAL_DEFAULT_FILE_BYTES_LIMIT, Long.toString(body.fileBytesLimit()));
        values.put(SettingKeys.MATERIAL_DEFAULT_MAX_FILE_BYTES, Long.toString(body.maxFileBytes()));
        if (body.videoBytesLimit() != null) values.put(SettingKeys.MATERIAL_DEFAULT_VIDEO_BYTES_LIMIT, Long.toString(body.videoBytesLimit()));
        if (body.maxVideoBytes() != null) values.put(SettingKeys.MATERIAL_DEFAULT_MAX_VIDEO_BYTES, Long.toString(body.maxVideoBytes()));
        settings.update(actor(), values);
        return defaults();
    }

    @PutMapping("/tenants/{tenantId}/quota")
    public TenantQuotaDto updateTenantQuota(@PathVariable UUID tenantId, @Valid @RequestBody TenantQuotaUpdate body) {
        requireTenant(tenantId);
        TenantQuotaDto out = TenantContext.runAs(tenantId, () -> {
            quotas.saveOverride(body.fileBytesLimit(), body.maxFileBytes(), body.videoBytesLimit(), body.maxVideoBytes());
            return view(tenantId);
        });
        settings.recordAudit(actor(), "material.quota.update", null, "tenant=" + tenantId + " file=" + body.fileBytesLimit()
                + " max=" + body.maxFileBytes() + " video=" + body.videoBytesLimit() + " maxVideo=" + body.maxVideoBytes());
        return out;
    }

    private TenantQuotaDto view(UUID tenantId) {
        QuotaView q = quotas.current();
        TenantQuota o = quotas.override().orElse(null);
        return new TenantQuotaDto(tenantId, o == null ? null : o.getFileBytesLimit(), o == null ? null : o.getMaxFileBytes(),
                q.fileBytesLimit(), q.maxFileBytes(), q.fileBytesUsed(),
                o == null ? null : o.getVideoBytesLimit(), o == null ? null : o.getMaxVideoBytes(),
                q.videoBytesLimit(), q.maxVideoBytes(), q.videoBytesUsed());
    }
```

- [ ] **Step 4: Ejecutar y ver que pasa**

Run: `cd backend && ./mvnw -q test -Dtest='PlatformQuotaControllerTest,MaterialVideoQuotaTest'`
Expected: PASS (los cuatro tests del Plan 1 siguen verdes: sus PUT sin campos de vídeo son válidos).

- [ ] **Step 5: Commit**

```bash
git add backend/src/main/java/cloud/aulasvirtuales/lms/material/internal/web \
  backend/src/test/java/cloud/aulasvirtuales/lms/material/internal/web/PlatformQuotaControllerTest.java
git commit -m "feat(backend): cuotas de vídeo por defecto y por institución en la API de plataforma

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 17: Compuerta del backend

**Files:** ninguno (si algo falla, se corrige en la tarea dueña).

**Interfaces:**
- Consumes: Tasks 2-16.
- Produces: backend verde y modular antes de tocar el frontend.

- [ ] **Step 1: Ejecutar la suite completa**

Run: `cd backend && ./mvnw -q verify`
Expected: BUILD SUCCESS. Comprueba en la salida que corrieron `MediaVideoTenantLookupRlsTest`, `BunnySignaturesTest`, `BunnyStatusTest`, `BunnyHttpClientTest`, `BunnyWebhookVerifierTest`, `MediaBunnyServiceTest`, `PlatformBunnyControllerTest`, `VideoUploadFlowTest`, `VideoStatusFlowTest`, `BunnyWebhookFlowTest`, `MediaJobsTest`, `VideoPlaybackFlowTest`, `MaterialVideoQuotaTest`, `MaterialCleanupTest`, `PlatformQuotaControllerTest`, `RlsInvariantTest`, `BackupFlowTest`, `ModularityTest`, `MessageBundlesTest`.

- [ ] **Step 2: Ninguna clave en los logs de la suite**

Run: `cd backend && grep -rl "test-api-key-0000\|test-token-key-0000\|test-readonly-key-0000" target/surefire-reports/*.txt target/surefire-reports/*-output.txt 2>/dev/null | wc -l`
Expected: `0` (las claves de prueba solo aparecen en el código de los tests, nunca en la salida).

- [ ] **Step 3: Commit (solo si hubo correcciones)**

```bash
git status --short
```

Expected: árbol limpio. Si hubo que corregir algo, se commitea en la tarea dueña con su mensaje.

---

### Task 18: CSP para el reproductor, la subida TUS y las miniaturas de Bunny

**Files:**
- Modify: `frontend/src/lib/security/csp.ts` (interfaz `CspOrigins`, constantes `MEDIA_*` y líneas `img`/`connect` de `buildCsp` del Plan 1, Task 16)
- Modify: `frontend/src/proxy.ts` (l. 54-58: orígenes y llamada a `buildCsp`)
- Modify: `frontend/src/lib/env.ts` (l. 8-9: variable nueva tras `STORAGE_ORIGINS`)
- Modify: `frontend/src/lib/security/csp.test.ts` (l. 31-33 y el test del Plan 1; test nuevo)
- Modify: `frontend/src/proxy.test.ts` (l. 157-158 y 167-169; test nuevo)
- Modify: `frontend/.env.example`, `frontend/wrangler.jsonc` (l. 8, `vars`), `frontend/wrangler.admin.jsonc` (l. 12, `vars`), `infra/docker-compose.prod.yml` (l. 92, entorno del frontend), `frontend/README.md` (tabla de variables)

**Interfaces:**
- Consumes: `buildCsp`, `MEDIA_FRAME_ORIGINS`, `MEDIA_IMG_ORIGINS`, `CspOrigins.frameOrigins` (Plan 1, Task 16); `originOf`.
- Produces: `CspOrigins.mediaImgOrigins?: string[]`; `MEDIA_FRAME_ORIGINS = ['https://www.youtube-nocookie.com', 'https://player.mediadelivery.net']`; `MEDIA_CONNECT_ORIGINS = ['https://video.bunnycdn.com']`; variable de entorno `MEDIA_CDN_ORIGINS` (orígenes separados por espacios).

Tras el Plan 1 y este cambio, las directivas quedan: `img-src 'self' data: <STORAGE_ORIGINS> https://i.ytimg.com <MEDIA_CDN_ORIGINS>`, `connect-src 'self' <STORAGE_ORIGINS> https://video.bunnycdn.com`, `frame-src 'self' <STORAGE_ORIGINS> https://www.youtube-nocookie.com https://player.mediadelivery.net`. Las aserciones existentes que terminaban en `;` justo después de `data:` o del origen S3 (`csp.test.ts:32`, `proxy.test.ts:158,168,169`) se actualizan aquí (si el Plan 1 ya lo hizo para `i.ytimg.com`, solo cambia lo de Bunny).

- [ ] **Step 1: Escribir los tests que fallan**

`csp.test.ts` — sustituye el test `ignores empty origins` por:

```ts
  it('ignores empty origins', () => {
    expect(buildCsp('n', { imgOrigins: [''], connectOrigins: [] })).toContain("img-src 'self' data: https://i.ytimg.com;");
  });
```

en el test del Plan 1 (`allows YouTube (nocookie) players…`) cambia las dos expectativas de `frame-src` por:

```ts
    expect(c).toContain("frame-src 'self' https://s3.aulasvirtuales.cloud https://www.youtube-nocookie.com https://player.mediadelivery.net;");
    expect(buildCsp('n', { imgOrigins: [], connectOrigins: [] })).toContain("frame-src 'self' https://www.youtube-nocookie.com https://player.mediadelivery.net;");
```

y añade:

```ts
  it('allows the Bunny player, direct TUS uploads and the Bunny CDN thumbnails only', () => {
    const c = buildCsp('n', { imgOrigins: [], connectOrigins: [], mediaImgOrigins: ['https://vz-test.b-cdn.net'] });
    expect(c).toContain("connect-src 'self' https://video.bunnycdn.com;");
    expect(c).toContain("img-src 'self' data: https://i.ytimg.com https://vz-test.b-cdn.net;");
    expect(c).toContain('https://player.mediadelivery.net');
    expect(buildCsp('n', { imgOrigins: [], connectOrigins: [] })).not.toContain('b-cdn.net');
    expect(c).not.toContain('https://iframe.mediadelivery.net');
  });
```

`proxy.test.ts` — en `adds STORAGE_ORIGINS to img-src and connect-src…` la línea del CSP sin orígenes pasa a `expect(bare).toContain("img-src 'self' data: https://i.ytimg.com;");`; en `ignores malformed STORAGE_ORIGINS…` las dos primeras expectativas pasan a:

```ts
      expect(csp).toContain("img-src 'self' data: https://s3.example https://i.ytimg.com;");
      expect(csp).toContain("connect-src 'self' https://s3.example https://video.bunnycdn.com;");
```

y añade:

```ts
  it('adds MEDIA_CDN_ORIGINS to img-src only, ignoring malformed entries', async () => {
    try {
      process.env.MEDIA_CDN_ORIGINS = 'https://vz-test.b-cdn.net/ruta basura;x';
      const csp = (await proxy(platformReq('/register'))).headers.get('content-security-policy') ?? '';
      expect(csp).toContain("img-src 'self' data: https://i.ytimg.com https://vz-test.b-cdn.net;");
      expect(csp).toContain("connect-src 'self' https://video.bunnycdn.com;");
      expect(csp).not.toContain('basura');
    } finally {
      delete process.env.MEDIA_CDN_ORIGINS;
    }
  });
```

- [ ] **Step 2: Ejecutarlos y ver que fallan**

Run: `cd frontend && export PATH=~/.nvm/versions/node/v24.14.0/bin:$PATH && pnpm vitest run src/lib/security src/proxy.test.ts`
Expected: FAIL — `expected "…connect-src 'self';…" to contain "connect-src 'self' https://video.bunnycdn.com;"`.

- [ ] **Step 3: Implementación mínima**

`csp.ts` — interfaz y constantes:

```ts
export interface CspOrigins {
  imgOrigins: string[];
  connectOrigins: string[];
  /** Orígenes que la página puede incrustar en <iframe> (PDF prefirmados de S3). Los reproductores van en MEDIA_FRAME_ORIGINS. */
  frameOrigins?: string[];
  /** Host del CDN de Bunny para las miniaturas (MEDIA_CDN_ORIGINS). */
  mediaImgOrigins?: string[];
}

/** Reproductores admitidos (spec de material §9): YouTube sin cookies y el reproductor de Bunny Stream. */
export const MEDIA_FRAME_ORIGINS = ['https://www.youtube-nocookie.com', 'https://player.mediadelivery.net'] as const;
export const MEDIA_IMG_ORIGINS = ['https://i.ytimg.com'] as const;
/** Subida TUS directa del navegador a Bunny (ningún byte de vídeo pasa por el backend). */
export const MEDIA_CONNECT_ORIGINS = ['https://video.bunnycdn.com'] as const;
```

y en `buildCsp`:

```ts
  const img = ["'self'", 'data:', ...clean(origins.imgOrigins), ...MEDIA_IMG_ORIGINS, ...clean(origins.mediaImgOrigins ?? [])].join(' ');
  const connect = ["'self'", ...clean(origins.connectOrigins), ...MEDIA_CONNECT_ORIGINS].join(' ');
```

`proxy.ts` (l. 54-58):

```ts
  // Solo orígenes bien formados (originOf descarta basura, `;` y comillas); 'null' es el origen opaco de data:/blob:.
  const parseOrigins = (raw: string | undefined) => (raw ?? '').split(/\s+/).map(originOf).filter((o) => o && o !== 'null');
  const origins = parseOrigins(process.env.STORAGE_ORIGINS);
  const mediaCdn = parseOrigins(process.env.MEDIA_CDN_ORIGINS);
```

```ts
  const csp = buildCsp(nonce, { imgOrigins: origins, connectOrigins: origins, frameOrigins: origins, mediaImgOrigins: mediaCdn },
    { dev: process.env.NODE_ENV === 'development', selfFraming });
```

`env.ts`, tras `STORAGE_ORIGINS`:

```ts
  /** Origen del CDN de Bunny (miniaturas de vídeo) en img-src; lo muestra el portal en «Vídeo (Bunny Stream)». */
  MEDIA_CDN_ORIGINS: z.string().default(''),
```

`.env.example`: añade `MEDIA_CDN_ORIGINS=` (vacío en desarrollo). `wrangler.jsonc` y `wrangler.admin.jsonc`: añade `"MEDIA_CDN_ORIGINS": ""` dentro de `vars` (el valor real se copia del portal al configurar Bunny; ver `docs/deploy.md` §9). `infra/docker-compose.prod.yml`, en el entorno del servicio `frontend` tras `STORAGE_ORIGINS`: `MEDIA_CDN_ORIGINS: ${MEDIA_CDN_ORIGINS:-}`. `frontend/README.md`, tabla «Variables de entorno», fila nueva: `| \`MEDIA_CDN_ORIGINS\` | vacío | Origen del CDN de Bunny (\`https://vz-….b-cdn.net\`) en \`img-src\` para las miniaturas de vídeo; lo muestra el portal |`.

- [ ] **Step 4: Ejecutar y ver que pasa**

Run: `cd frontend && pnpm vitest run src/lib/security src/proxy.test.ts && pnpm typecheck`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add frontend/src/lib/security frontend/src/proxy.ts frontend/src/proxy.test.ts frontend/src/lib/env.ts frontend/.env.example \
  frontend/wrangler.jsonc frontend/wrangler.admin.jsonc frontend/README.md infra/docker-compose.prod.yml
git commit -m "feat(frontend): CSP con el reproductor de Bunny, la subida TUS directa y las miniaturas del CDN

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 19: Tipos, errores, textos y dependencia `tus-js-client`

**Files:**
- Modify: `frontend/package.json`, `frontend/pnpm-lock.yaml` (dependencia exacta)
- Modify: `frontend/src/lib/api/types.ts` (bloque del material del Plan 1, Task 17)
- Modify: `frontend/src/lib/material/errors.ts` (Plan 1: casos nuevos y `uploadErrorText`)
- Modify: `frontend/src/lib/material/errors.test.ts` (Plan 1: test nuevo)
- Modify: `frontend/messages/es.json`, `frontend/messages/en.json` (espacio `material`: claves nuevas; `material.fileVideo` se borra en la Task 23, cuando deja de usarse)

**Interfaces:**
- Consumes: `isApiError`, `ApiError.problem` (`lib/api/problem`); `formatBytes`.
- Produces: tipos `VideoUploadTicket { itemId; videoId; libraryId; endpoint; signature; expire: number; collectionId }`, `PlaybackDto { embedUrl: string; expiresAt: string | null }`, `BunnySettings { fields: SettingView[]; configured; webhookUrl; cdnOrigin; playbackReady; webhookReady }`, `BunnyTestResult = StorageTestResult`; `MaterialQuotaDto` con `videoBytesUsed`, `videoBytesLimit`, `maxVideoBytes`; `MaterialItemDto.publishWhenReady?: boolean`; `materialErrorMessage` reconoce `MEDIA_NOT_CONFIGURED`, `VIDEO_NOT_READY`, `MEDIA_PROVIDER_ERROR` y `quota: "video"`; `uploadErrorText(code: string | undefined, t) → string`.

- [ ] **Step 1: Escribir el test que falla**

En `errors.test.ts` añade (import `uploadErrorText` junto a `materialErrorMessage`):

```ts
describe('video errors', () => {
  it('distinguishes video quota and size from file quota and size', () => {
    const quota = new ApiError(409, 'QUOTA_EXCEEDED', 'x', {}, { status: 409, code: 'QUOTA_EXCEEDED', availableBytes: 1024, quota: 'video' } as never);
    expect(materialErrorMessage(quota, t, 'f')).toBe('videoQuotaExceeded{"available":"1.0 KB"}');
    const big = new ApiError(422, 'UPLOAD_TOO_LARGE', 'x', {}, { status: 422, code: 'UPLOAD_TOO_LARGE', maxBytes: 1048576, quota: 'video' } as never);
    expect(materialErrorMessage(big, t, 'f')).toBe('videoTooLarge{"max":"1.0 MB"}');
    expect(materialErrorMessage(new ApiError(409, 'MEDIA_NOT_CONFIGURED', 'x'), t, 'f')).toBe('videoUnavailable');
    expect(materialErrorMessage(new ApiError(409, 'VIDEO_NOT_READY', 'x'), t, 'f')).toBe('videoNotReady');
    expect(materialErrorMessage(new ApiError(502, 'MEDIA_PROVIDER_ERROR', 'x'), t, 'f')).toBe('videoProviderError');
  });

  it('turns upload task codes into messages', () => {
    expect(uploadErrorText('MEDIA_NOT_CONFIGURED', t)).toBe('videoUnavailable');
    expect(uploadErrorText('QUOTA_EXCEEDED', t)).toBe('videoQuotaFull');
    expect(uploadErrorText('UPLOAD_TOO_LARGE', t)).toBe('videoTooLargeShort');
    expect(uploadErrorText('PROCESSING_FAILED', t)).toBe('videoFailedBody');
    expect(uploadErrorText('MEDIA_PROVIDER_ERROR', t)).toBe('videoProviderError');
    expect(uploadErrorText('UPLOAD_FAILED', t)).toBe('uploadFailed');
    expect(uploadErrorText(undefined, t)).toBe('uploadFailed');
  });
});
```

- [ ] **Step 2: Ejecutarlo y ver que falla**

Run: `cd frontend && pnpm vitest run src/lib/material/errors.test.ts`
Expected: FAIL — `uploadErrorText is not a function` y `expected 'quotaExceeded{…}' to be 'videoQuotaExceeded{…}'`.

- [ ] **Step 3: Dependencia**

```bash
cd frontend && pnpm view tus-js-client@4.3.1 version time --json | head -c 400
```

Expected: `4.3.1` y una fecha de publicación de hace más de dos semanas. (Si no existe, elige la última 4.x publicada hace más de dos semanas y usa esa versión exacta aquí y en la Task 1.)

```bash
cd frontend && pnpm add tus-js-client@4.3.1 --save-exact
```

- [ ] **Step 4: Tipos y errores**

`types.ts` — cambia `MaterialQuotaDto` y `MaterialItemDto` del Plan 1 y añade los tipos nuevos tras `TenantQuotaDto`:

```ts
export interface MaterialItemDto {
  id: string; sectionId: string; kind: ItemKind; title: string; position: number; status: PublicationStatus; publishAt: string | null;
  visibleToStudents: boolean; file: MaterialFileInfo | null; link: { url: string } | null; video: MaterialVideoInfo | null;
  /** Solo VIDEO: se publicará solo cuando el vídeo esté listo (fase 2). */
  publishWhenReady?: boolean;
}
export interface MaterialQuotaDto { fileBytesUsed: number; fileBytesLimit: number; maxFileBytes: number; videoBytesUsed: number; videoBytesLimit: number; maxVideoBytes: number }
/** Respuesta de POST …/material/video-uploads y de …/video-upload/renew: `videoId` es el GUID de Bunny; `expire` en segundos Unix. */
export interface VideoUploadTicket { itemId: string; videoId: string; libraryId: string; endpoint: string; signature: string; expire: number; collectionId: string }
/** URL del reproductor; `expiresAt` nulo para YouTube. */
export interface PlaybackDto { embedUrl: string; expiresAt: string | null }
export interface BunnySettings { fields: SettingView[]; configured: boolean; webhookUrl: string; cdnOrigin: string; playbackReady: boolean; webhookReady: boolean }
export type BunnyTestResult = StorageTestResult;
```

`errors.ts` completo:

```ts
import { isApiError } from '@/lib/api/problem';
import { formatBytes } from '@/lib/utils/datetime';

type T = (key: string, values?: Record<string, string | number>) => string;

/** Traduce los errores del material (claves de `material.*`); el resto cae en el mensaje del backend o en `fallback`. */
export function materialErrorMessage(e: unknown, t: T, fallback: string): string {
  if (!isApiError(e)) return fallback;
  const extra = (e.problem ?? {}) as unknown as { availableBytes?: number; maxBytes?: number; quota?: string };
  const video = extra.quota === 'video';
  switch (e.code) {
    case 'QUOTA_EXCEEDED': return t(video ? 'videoQuotaExceeded' : 'quotaExceeded', { available: formatBytes(extra.availableBytes ?? 0) });
    case 'UPLOAD_TOO_LARGE': return t(video ? 'videoTooLarge' : 'fileTooLarge', { max: formatBytes(extra.maxBytes ?? 0) });
    case 'LINK_INVALID': return t('linkInvalid');
    case 'ASSET_INVALID': return t('fileTypeInvalid');
    case 'FORBIDDEN': return t('forbidden');
    case 'CONFLICT': return t('conflict');
    case 'MEDIA_NOT_CONFIGURED': return t('videoUnavailable');
    case 'VIDEO_NOT_READY': return t('videoNotReady');
    case 'MEDIA_PROVIDER_ERROR': return t('videoProviderError');
    default: return e.message || fallback;
  }
}

/** Texto para `UploadTask.error` (código de la API o de la propia subida: UPLOAD_FAILED, PROCESSING_FAILED). */
export function uploadErrorText(code: string | undefined, t: T): string {
  switch (code) {
    case 'MEDIA_NOT_CONFIGURED': return t('videoUnavailable');
    case 'QUOTA_EXCEEDED': return t('videoQuotaFull');
    case 'UPLOAD_TOO_LARGE': return t('videoTooLargeShort');
    case 'MEDIA_PROVIDER_ERROR': return t('videoProviderError');
    case 'PROCESSING_FAILED': return t('videoFailedBody');
    case 'FORBIDDEN': return t('forbidden');
    default: return t('uploadFailed');
  }
}
```

- [ ] **Step 5: Textos (es/en)**

En `messages/es.json`, dentro de `material`, añade (no borres aún `fileVideo`: el diálogo del Plan 1 lo usa hasta la Task 23):

```json
"fileVideoReady": "Se subirá a la biblioteca de vídeo. Puedes seguir trabajando mientras sube.",
"videoUnavailable": "La biblioteca de vídeo no está activada en esta plataforma. Publica el vídeo en YouTube y agrégalo con «Enlace o vídeo de YouTube».",
"videoTooLarge": "El vídeo supera el máximo de {max}.",
"videoTooLargeShort": "El vídeo supera el tamaño máximo permitido.",
"videoQuotaExceeded": "No queda espacio para vídeos: disponibles {available}.",
"videoQuotaFull": "Se alcanzó la cuota de vídeo de la institución.",
"videoQuotaLabel": "Espacio de vídeo de la institución",
"videoQuotaWarning": "Queda poco espacio para vídeos.",
"videoProviderError": "La biblioteca de vídeo no respondió. Inténtalo de nuevo en unos minutos.",
"videoNotReady": "El vídeo aún no está listo.",
"videoUploadStarted": "Subida iniciada: puedes seguir trabajando",
"uploadQueued": "Preparando…",
"uploadUploading": "Subiendo",
"uploadPaused": "En pausa",
"uploadProcessing": "Procesando el vídeo…",
"uploadDone": "Listo",
"uploadFailedState": "Error en la subida",
"uploadCanceled": "Cancelada",
"uploadPause": "Pausar la subida de «{title}»",
"uploadResume": "Reanudar la subida de «{title}»",
"uploadRetry": "Reintentar la subida de «{title}»",
"uploadCancel": "Cancelar la subida de «{title}»",
"uploadProgress": "Progreso de la subida de «{title}»",
"videoCREATED": "Esperando la subida",
"videoUPLOADING": "Subiendo",
"videoPROCESSING": "Procesando",
"videoFAILED": "Error al procesar",
"videoREADY": "Listo",
"publishWhenReady": "Publicar cuando esté listo",
"publishWhenReadyOff": "No publicar automáticamente",
"publishWhenReadyBadge": "Se publica al estar listo",
"toastPublishWhenReady": "Se publicará en cuanto el vídeo esté listo",
"toastPublishWhenReadyOff": "Ya no se publicará automáticamente",
"videoProcessing": "El vídeo se está procesando. Estará disponible en unos minutos.",
"videoFailedBody": "No se pudo procesar el vídeo. Elimínalo y vuelve a subirlo.",
"videoPlaybackError": "No se pudo cargar el reproductor. Vuelve a intentarlo.",
"previewVideo": "Ver vídeo",
"previewVideoTitle": "Vista previa: {title}"
```

En `messages/en.json`, dentro de `material`, añade:

```json
"fileVideoReady": "It will be uploaded to the video library. You can keep working while it uploads.",
"videoUnavailable": "The video library is not enabled on this platform. Publish the video on YouTube and add it with “Link or YouTube video”.",
"videoTooLarge": "The video is larger than {max}.",
"videoTooLargeShort": "The video exceeds the maximum allowed size.",
"videoQuotaExceeded": "Not enough video storage left: {available} available.",
"videoQuotaFull": "The institution's video quota is full.",
"videoQuotaLabel": "Institution video storage",
"videoQuotaWarning": "Video storage is running low.",
"videoProviderError": "The video library did not respond. Please try again in a few minutes.",
"videoNotReady": "The video is not ready yet.",
"videoUploadStarted": "Upload started: you can keep working",
"uploadQueued": "Preparing…",
"uploadUploading": "Uploading",
"uploadPaused": "Paused",
"uploadProcessing": "Processing the video…",
"uploadDone": "Ready",
"uploadFailedState": "Upload failed",
"uploadCanceled": "Cancelled",
"uploadPause": "Pause uploading “{title}”",
"uploadResume": "Resume uploading “{title}”",
"uploadRetry": "Retry uploading “{title}”",
"uploadCancel": "Cancel uploading “{title}”",
"uploadProgress": "Upload progress of “{title}”",
"videoCREATED": "Waiting for upload",
"videoUPLOADING": "Uploading",
"videoPROCESSING": "Processing",
"videoFAILED": "Processing failed",
"videoREADY": "Ready",
"publishWhenReady": "Publish when ready",
"publishWhenReadyOff": "Don't publish automatically",
"publishWhenReadyBadge": "Publishes when ready",
"toastPublishWhenReady": "It will be published as soon as the video is ready",
"toastPublishWhenReadyOff": "It will no longer be published automatically",
"videoProcessing": "The video is being processed. It will be available in a few minutes.",
"videoFailedBody": "The video could not be processed. Delete it and upload it again.",
"videoPlaybackError": "The player could not be loaded. Please try again.",
"previewVideo": "Watch video",
"previewVideoTitle": "Preview: {title}"
```

- [ ] **Step 6: Ejecutar y ver que pasa**

Run: `cd frontend && pnpm vitest run src/lib/material src/lib/i18n && pnpm typecheck`
Expected: PASS y `tsc` sin errores (las claves nuevas aún no las usa ningún componente; los tests del Plan 1 siguen verdes).

- [ ] **Step 7: Commit**

```bash
git add frontend/package.json frontend/pnpm-lock.yaml frontend/src/lib/api/types.ts frontend/src/lib/material/errors.ts \
  frontend/src/lib/material/errors.test.ts frontend/messages/es.json frontend/messages/en.json
git commit -m "feat(frontend): tipos, errores y textos del vídeo de Bunny y dependencia tus-js-client

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 20: `upload-task.ts` — subida TUS con pausa, reanudación, firma renovada y reintento (contrato con el Plan 3)

**Files:**
- Create: `frontend/src/lib/material/upload-task.ts`
- Create: `frontend/src/lib/material/upload-task.test.ts`

**Interfaces:**
- Consumes: `api` (`lib/api/client`), `isApiError`; `VideoUploadTicket`, `CourseMaterialDto` (Task 19); `extensionOf`, `titleFromFilename` (Plan 1, `files.ts`); `POST tenant/courses/{courseId}/material/video-uploads`, `POST tenant/items/{itemId}/video-upload/renew`, `GET tenant/courses/{courseId}/material`, `DELETE tenant/items/{itemId}` (backend).
- Produces (exacto, lo consume el Plan 3):

```ts
export type UploadState = 'queued' | 'uploading' | 'paused' | 'processing' | 'done' | 'failed' | 'canceled';
export interface UploadTask {
  readonly id: string; readonly itemId: string | null; readonly file: File; readonly kind: 'video' | 'file';
  readonly state: UploadState; readonly progress: number; /* 0..1 */ readonly error?: string;
  pause(): void; resume(): void; cancel(): void; retry(): void;
  subscribe(listener: (task: UploadTask) => void): () => void;
}
export function createVideoUploadTask(args: { courseId: string; sectionId: string; file: File; title?: string }): UploadTask;
```

  Además: `TUS_RETRY_DELAYS`, `RENEW_MARGIN_S = 300`, `videoContentType(file: Pick<File, 'name' | 'type'>): string`. `error` contiene un código estable (`MEDIA_NOT_CONFIGURED`, `QUOTA_EXCEEDED`, `UPLOAD_TOO_LARGE`, `MEDIA_PROVIDER_ERROR`, `FORBIDDEN`, `UPLOAD_FAILED`, `PROCESSING_FAILED`); la interfaz lo traduce con `uploadErrorText`.

- [ ] **Step 1: Escribir el test que falla**

```ts
import type { VideoUploadTicket } from '@/lib/api/types';
import { createVideoUploadTask, TUS_RETRY_DELAYS, videoContentType, type UploadState, type UploadTask } from './upload-task';

const { FakeUpload } = vi.hoisted(() => {
  class FakeUpload {
    static instances: FakeUpload[] = [];
    static mode: 'hold' | 'succeed' | 'fail401' = 'hold';
    url: string | null = null;
    started = 0;
    aborted: boolean[] = [];
    constructor(public file: File, public options: Record<string, any>) { FakeUpload.instances.push(this); }
    start() {
      this.started++;
      queueMicrotask(() => {
        this.options.onProgress?.(5, 10);
        if (FakeUpload.mode === 'succeed') this.options.onSuccess?.();
        if (FakeUpload.mode === 'fail401') this.options.onError?.(Object.assign(new Error('tus: 401'), { originalResponse: { getStatus: () => 401 } }));
      });
    }
    abort(terminate?: boolean) { this.aborted.push(Boolean(terminate)); return Promise.resolve(); }
  }
  return { FakeUpload };
});
vi.mock('tus-js-client', () => ({ Upload: FakeUpload }));

const EXPIRE = Math.floor(Date.now() / 1000) + 86_400;
const ticket = (over: Partial<VideoUploadTicket> = {}): VideoUploadTicket => ({
  itemId: 'i1', videoId: 'g-1', libraryId: '12345', endpoint: 'https://video.bunnycdn.com/tusupload', signature: 'sig-1', expire: EXPIRE, collectionId: 'col-1', ...over,
});
const material = (status: string) => ({ courseId: 'c1', canEdit: true, sections: [{ id: 's1', title: 'S', summary: '', position: 0, status: 'DRAFT', publishAt: null,
  visibleToStudents: false, items: [{ id: 'i1', sectionId: 's1', kind: 'VIDEO', title: 'Clase 1', position: 0, status: 'DRAFT', publishAt: null, visibleToStudents: false,
    file: null, link: null, video: { videoId: 'v1', provider: 'BUNNY', externalId: 'g-1', status, durationSeconds: null, thumbnailUrl: null, embedUrl: null } }] }] });

type Call = { url: string; method: string; body: unknown };
function mockFetch(route: (url: string, method: string) => Response | undefined): Call[] {
  const calls: Call[] = [];
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
    const url = String(input);
    const method = init?.method ?? 'GET';
    calls.push({ url, method, body: init?.body ? JSON.parse(String(init.body)) : undefined });
    return route(url, method) ?? new Response(null, { status: 204 });
  });
  return calls;
}
const problem = (status: number, code: string) => Response.json({ status, code, detail: code }, { status, headers: { 'content-type': 'application/problem+json' } });
function track(task: UploadTask) {
  const seen: UploadState[] = [task.state];
  task.subscribe((t) => { if (seen.at(-1) !== t.state) seen.push(t.state); });
  return seen;
}
const video = (name = 'Clase_1.mp4', type = '') => new File(['x'.repeat(10)], name, { type });

describe('createVideoUploadTask', () => {
  beforeEach(() => { vi.restoreAllMocks(); FakeUpload.instances = []; FakeUpload.mode = 'hold'; });
  afterEach(() => vi.useRealTimers());

  it('asks for the ticket, uploads with the signed headers and ends when the video is ready', async () => {
    vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout'] });
    FakeUpload.mode = 'succeed';
    let reads = 0;
    const calls = mockFetch((url, method) => {
      if (url.endsWith('/material/video-uploads')) return Response.json(ticket(), { status: 201 });
      if (method === 'GET' && url.endsWith('/material')) return Response.json(material(++reads < 2 ? 'PROCESSING' : 'READY'));
      return undefined;
    });
    const task = createVideoUploadTask({ courseId: 'c1', sectionId: 's1', file: video() });
    const seen = track(task);
    await vi.waitFor(() => expect(task.state).toBe('processing'));
    expect(calls[0]).toEqual({ url: '/bff/tenant/courses/c1/material/video-uploads', method: 'POST',
      body: { sectionId: 's1', title: 'Clase 1', filename: 'Clase_1.mp4', sizeBytes: 10, contentType: 'video/mp4' } });
    const up = FakeUpload.instances.at(-1)!;
    expect(up.options.endpoint).toBe('https://video.bunnycdn.com/tusupload');
    expect(up.options.retryDelays).toEqual(TUS_RETRY_DELAYS);
    expect(up.options.headers).toEqual({ AuthorizationSignature: 'sig-1', AuthorizationExpire: String(EXPIRE), VideoId: 'g-1', LibraryId: '12345' });
    expect(up.options.metadata).toEqual({ filetype: 'video/mp4', title: 'Clase 1', collection: 'col-1' });
    expect(task.itemId).toBe('i1');
    await vi.advanceTimersByTimeAsync(5_000);
    await vi.advanceTimersByTimeAsync(5_000);
    await vi.waitFor(() => expect(task.state).toBe('done'));
    expect(seen).toEqual(['queued', 'uploading', 'processing', 'done']);
    expect(task.progress).toBe(1);
  });

  it('pauses, resumes and cancels (deleting the item)', async () => {
    const calls = mockFetch((url) => (url.endsWith('/video-uploads') ? Response.json(ticket(), { status: 201 }) : undefined));
    const task = createVideoUploadTask({ courseId: 'c1', sectionId: 's1', file: video('a.mp4', 'video/mp4') });
    await vi.waitFor(() => expect(task.progress).toBe(0.5));
    const up = FakeUpload.instances.at(-1)!;
    task.pause();
    expect(task.state).toBe('paused');
    expect(up.aborted).toEqual([false]);
    task.resume();
    await vi.waitFor(() => expect(up.started).toBe(2));
    expect(task.state).toBe('uploading');
    task.cancel();
    expect(task.state).toBe('canceled');
    expect(up.aborted).toEqual([false, true]);
    await vi.waitFor(() => expect(calls).toContainEqual({ url: '/bff/tenant/items/i1', method: 'DELETE', body: undefined }));
  });

  it('asks for a fresh signature when resuming after it expired', async () => {
    const calls = mockFetch((url) => {
      if (url.endsWith('/video-uploads')) return Response.json(ticket({ expire: Math.floor(Date.now() / 1000) + 330 }), { status: 201 });
      if (url.endsWith('/video-upload/renew')) return Response.json(ticket({ signature: 'sig-2' }));
      return undefined;
    });
    const task = createVideoUploadTask({ courseId: 'c1', sectionId: 's1', file: video() });
    await vi.waitFor(() => expect(task.state).toBe('uploading'));
    expect(calls.some((c) => c.url.endsWith('/video-upload/renew'))).toBe(false);   // al empezar la firma aún valía
    task.pause();
    const real = Date.now.bind(Date);
    vi.spyOn(Date, 'now').mockImplementation(() => real() + 60_000);              // pasa 1 min: quedan < 300 s de firma
    task.resume();
    const up = FakeUpload.instances.at(-1)!;
    await vi.waitFor(() => expect(up.options.headers.AuthorizationSignature).toBe('sig-2'));
    expect(calls).toContainEqual({ url: '/bff/tenant/items/i1/video-upload/renew', method: 'POST', body: undefined });
    expect(up.started).toBe(2);
  });

  it('fails with the API code and retries from scratch', async () => {
    let first = true;
    const calls = mockFetch((url) => {
      if (!url.endsWith('/video-uploads')) return undefined;
      if (first) { first = false; return problem(409, 'MEDIA_NOT_CONFIGURED'); }
      return Response.json(ticket(), { status: 201 });
    });
    const task = createVideoUploadTask({ courseId: 'c1', sectionId: 's1', file: video() });
    await vi.waitFor(() => expect(task.state).toBe('failed'));
    expect(task.error).toBe('MEDIA_NOT_CONFIGURED');
    expect(FakeUpload.instances).toHaveLength(0);                                  // tus-js-client ni se cargó
    task.retry();
    await vi.waitFor(() => expect(task.state).toBe('uploading'));
    expect(calls.filter((c) => c.url.endsWith('/video-uploads'))).toHaveLength(2);
  });

  it('never retries what Bunny rejects with 401/403 and reports a processing failure', async () => {
    vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout'] });
    FakeUpload.mode = 'fail401';
    mockFetch((url) => (url.endsWith('/video-uploads') ? Response.json(ticket(), { status: 201 }) : undefined));
    const rejected = createVideoUploadTask({ courseId: 'c1', sectionId: 's1', file: video() });
    await vi.waitFor(() => expect(rejected.state).toBe('failed'));
    expect(rejected.error).toBe('UPLOAD_FAILED');
    const up = FakeUpload.instances.at(-1)!;
    const status = (s: number) => Object.assign(new Error('x'), { originalResponse: { getStatus: () => s } });
    expect(up.options.onShouldRetry(status(403))).toBe(false);
    expect(up.options.onShouldRetry(status(500))).toBe(true);

    vi.restoreAllMocks();
    FakeUpload.mode = 'succeed';
    mockFetch((url, method) => {
      if (url.endsWith('/video-uploads')) return Response.json(ticket(), { status: 201 });
      if (method === 'GET' && url.endsWith('/material')) return Response.json(material('FAILED'));
      return undefined;
    });
    const broken = createVideoUploadTask({ courseId: 'c1', sectionId: 's1', file: video() });
    await vi.waitFor(() => expect(broken.state).toBe('processing'));
    await vi.advanceTimersByTimeAsync(5_000);
    await vi.waitFor(() => expect(broken.state).toBe('failed'));
    expect(broken.error).toBe('PROCESSING_FAILED');
  });

  it('derives a video content type from the extension when the browser gives none', () => {
    expect(videoContentType({ name: 'clase.MOV', type: '' })).toBe('video/quicktime');
    expect(videoContentType({ name: 'clase.mkv', type: 'application/octet-stream' })).toBe('video/x-matroska');
    expect(videoContentType({ name: 'x.bin', type: 'video/webm' })).toBe('video/webm');
  });
});
```

- [ ] **Step 2: Ejecutarlo y ver que falla**

Run: `cd frontend && pnpm vitest run src/lib/material/upload-task.test.ts`
Expected: FAIL — `Failed to resolve import "./upload-task"`.

- [ ] **Step 3: Implementación mínima**

`upload-task.ts`:

```ts
import { api } from '@/lib/api/client';
import { isApiError } from '@/lib/api/problem';
import type { CourseMaterialDto, VideoUploadTicket } from '@/lib/api/types';
import { extensionOf, titleFromFilename } from './files';

export type UploadState = 'queued' | 'uploading' | 'paused' | 'processing' | 'done' | 'failed' | 'canceled';
export interface UploadTask {
  readonly id: string; readonly itemId: string | null; readonly file: File; readonly kind: 'video' | 'file';
  readonly state: UploadState; readonly progress: number; /* 0..1 */ readonly error?: string;
  pause(): void; resume(): void; cancel(): void; retry(): void;
  subscribe(listener: (task: UploadTask) => void): () => void;
}

/** Reintentos de tus-js-client que recomienda Bunny (spec §5). */
export const TUS_RETRY_DELAYS = [0, 3000, 5000, 10000, 20000, 60000];
/** Si a la firma le quedan menos segundos que esto, se pide otra antes de (re)empezar (la firma dura 24 h). */
export const RENEW_MARGIN_S = 300;
const POLL_DELAYS_MS = [5000, 5000, 10000, 15000];
const POLL_LIMIT_MS = 2 * 60 * 60 * 1000;

const VIDEO_TYPES: Record<string, string> = {
  mp4: 'video/mp4', m4v: 'video/x-m4v', mov: 'video/quicktime', webm: 'video/webm', mkv: 'video/x-matroska', avi: 'video/x-msvideo', wmv: 'video/x-ms-wmv',
};

/** Tipo del vídeo para el backend y los metadatos TUS: el del navegador si es video/*; si no, el de la extensión. */
export function videoContentType(file: Pick<File, 'name' | 'type'>): string {
  const t = (file.type || '').split(';')[0]!.trim().toLowerCase();
  if (t.startsWith('video/')) return t;
  return VIDEO_TYPES[extensionOf(file.name)] ?? 'video/mp4';
}

interface TusUploadLike { options: { headers?: Record<string, string> }; start(): void; abort(shouldTerminate?: boolean): Promise<void> }
type TusError = Error & { originalResponse?: { getStatus(): number } | null };

const enc = encodeURIComponent;
const newId = () => globalThis.crypto?.randomUUID?.() ?? `u-${Date.now()}-${Math.random().toString(36).slice(2)}`;
const tusHeaders = (t: VideoUploadTicket): Record<string, string> =>
  ({ AuthorizationSignature: t.signature, AuthorizationExpire: String(t.expire), VideoId: t.videoId, LibraryId: t.libraryId });

/**
 * Vídeo directo del navegador a Bunny por TUS (ningún byte pasa por el backend). Estados: queued → uploading ⇄ paused →
 * processing (subido, Bunny codifica; se consulta el material hasta READY/FAILED) → done | failed | canceled.
 */
class VideoUploadTask implements UploadTask {
  readonly id = newId();
  readonly kind = 'video' as const;
  readonly file: File;
  #state: UploadState = 'queued';
  #progress = 0;
  #error: string | undefined;
  #itemId: string | null = null;
  #ticket: VideoUploadTicket | null = null;
  #upload: TusUploadLike | null = null;
  #pollTimer: ReturnType<typeof setTimeout> | null = null;
  readonly #title: string;
  readonly #listeners = new Set<(task: UploadTask) => void>();

  constructor(private readonly courseId: string, private readonly sectionId: string, file: File, title?: string) {
    this.file = file;
    this.#title = title?.trim() || titleFromFilename(file.name);
    queueMicrotask(() => { void this.#begin(); });
  }

  get state() { return this.#state; }
  get progress() { return this.#progress; }
  get error() { return this.#error; }
  get itemId() { return this.#itemId; }

  subscribe(listener: (task: UploadTask) => void): () => void {
    this.#listeners.add(listener);
    return () => { this.#listeners.delete(listener); };
  }

  pause(): void {
    if (this.#state !== 'uploading' || !this.#upload) return;
    void this.#upload.abort(false);
    this.#set({ state: 'paused' });
  }

  resume(): void {
    if (this.#state !== 'paused' || !this.#upload) return;
    const upload = this.#upload;
    this.#set({ state: 'uploading' });
    void (async () => {
      try {
        upload.options.headers = tusHeaders(await this.#freshTicket());
        upload.start();
      } catch (e) { this.#fail(e); }
    })();
  }

  cancel(): void {
    if (this.#state === 'done' || this.#state === 'canceled') return;
    this.#stopPolling();
    const upload = this.#upload;
    this.#set({ state: 'canceled' });
    if (upload) void upload.abort(true).catch(() => undefined);
    if (this.#itemId) void api.delete<void>(`tenant/items/${enc(this.#itemId)}`).catch(() => undefined);
  }

  retry(): void {
    if (this.#state !== 'failed') return;
    if (!this.#itemId) { void this.#begin(); return; }
    if (this.#error === 'PROCESSING_FAILED') {                   // Bunny no pudo codificarlo: vídeo nuevo
      const old = this.#itemId;
      this.#itemId = null;
      this.#ticket = null;
      this.#upload = null;
      void api.delete<void>(`tenant/items/${enc(old)}`).catch(() => undefined).then(() => this.#begin());
      return;
    }
    this.#upload = null;                                         // TUS nuevo desde cero con una firma vigente
    void this.#startTus();
  }

  #set(patch: { state?: UploadState; progress?: number; error?: string | undefined }) {
    if (patch.state !== undefined) this.#state = patch.state;
    if (patch.progress !== undefined) this.#progress = patch.progress;
    if ('error' in patch) this.#error = patch.error;
    for (const l of [...this.#listeners]) l(this);
  }

  #fail(e: unknown) {
    if (this.#state === 'canceled') return;
    this.#stopPolling();
    const code = isApiError(e) ? e.code : e instanceof Error && e.message === 'PROCESSING_FAILED' ? 'PROCESSING_FAILED' : 'UPLOAD_FAILED';
    this.#set({ state: 'failed', error: code });
  }

  async #begin() {
    this.#set({ state: 'queued', progress: 0, error: undefined });
    try {
      this.#ticket = await api.post<VideoUploadTicket>(`tenant/courses/${enc(this.courseId)}/material/video-uploads`, {
        sectionId: this.sectionId, title: this.#title, filename: this.file.name, sizeBytes: this.file.size, contentType: videoContentType(this.file),
      });
      this.#itemId = this.#ticket.itemId;
      if (this.#state === 'canceled') {
        void api.delete<void>(`tenant/items/${enc(this.#itemId)}`).catch(() => undefined);
        return;
      }
      await this.#startTus();
    } catch (e) { this.#fail(e); }
  }

  /** Firma vigente: si quedan menos de RENEW_MARGIN_S segundos, pide otra para el mismo vídeo (…/video-upload/renew). */
  async #freshTicket(): Promise<VideoUploadTicket> {
    const now = Math.floor(Date.now() / 1000);
    if (this.#ticket && this.#ticket.expire - now > RENEW_MARGIN_S) return this.#ticket;
    this.#ticket = await api.post<VideoUploadTicket>(`tenant/items/${enc(this.#itemId!)}/video-upload/renew`);
    return this.#ticket;
  }

  async #startTus() {
    try {
      const ticket = await this.#freshTicket();
      const { Upload } = await import('tus-js-client');          // carga diferida: fuera del bundle inicial
      if (this.#state === 'canceled') return;
      const upload = new Upload(this.file, {
        endpoint: ticket.endpoint,
        retryDelays: TUS_RETRY_DELAYS,
        uploadSize: this.file.size,
        headers: tusHeaders(ticket),
        metadata: { filetype: videoContentType(this.file), title: this.#title, collection: ticket.collectionId },
        storeFingerprintForResuming: false,                      // reanudar tras recargar la página llega con la bandeja (fase 3)
        onProgress: (sent: number, total: number | null) => {
          if (this.#state === 'uploading') this.#set({ progress: total ? Math.min(0.99, sent / total) : 0 });
        },
        onError: (err: TusError) => this.#fail(err),
        onShouldRetry: (err: TusError) => {
          const s = err.originalResponse?.getStatus() ?? 0;
          return s !== 401 && s !== 403 && s !== 404;             // firma caducada o rechazada: reintentar no sirve
        },
        onSuccess: () => {
          this.#set({ state: 'processing', progress: 1 });
          this.#poll(0, Date.now());
        },
      }) as unknown as TusUploadLike;
      this.#upload = upload;
      this.#set({ state: 'uploading', error: undefined });
      upload.start();
    } catch (e) { this.#fail(e); }
  }

  /** Consulta el material (mismo endpoint que useCourseMaterial) hasta READY/FAILED; tras 2 h se queda en «procesando». */
  #poll(step: number, startedAt: number) {
    if (Date.now() - startedAt > POLL_LIMIT_MS) return;
    const delay = POLL_DELAYS_MS[Math.min(step, POLL_DELAYS_MS.length - 1)]!;
    this.#pollTimer = setTimeout(async () => {
      try {
        const m = await api.get<CourseMaterialDto>(`tenant/courses/${enc(this.courseId)}/material`);
        const item = m.sections.flatMap((s) => s.items).find((i) => i.id === this.#itemId);
        if (!item) { this.#set({ state: 'canceled' }); return; }          // lo borraron mientras se procesaba
        if (item.video?.status === 'READY') { this.#set({ state: 'done' }); return; }
        if (item.video?.status === 'FAILED') { this.#fail(new Error('PROCESSING_FAILED')); return; }
      } catch {
        // red caída: se vuelve a intentar en la siguiente vuelta
      }
      if (this.#state === 'processing') this.#poll(step + 1, startedAt);
    }, delay);
  }

  #stopPolling() {
    if (this.#pollTimer) clearTimeout(this.#pollTimer);
    this.#pollTimer = null;
  }
}

export function createVideoUploadTask(args: { courseId: string; sectionId: string; file: File; title?: string }): UploadTask {
  return new VideoUploadTask(args.courseId, args.sectionId, args.file, args.title);
}
```

- [ ] **Step 4: Ejecutar y ver que pasa**

Run: `cd frontend && pnpm vitest run src/lib/material/upload-task.test.ts && pnpm typecheck && pnpm lint`
Expected: PASS (6 tests); `tsc` acepta las opciones de `tus-js-client` (si sus tipos exigen otra firma en `onProgress`/`onShouldRetry`, ajusta solo la anotación del parámetro, no el comportamiento).

- [ ] **Step 5: Commit**

```bash
git add frontend/src/lib/material/upload-task.ts frontend/src/lib/material/upload-task.test.ts
git commit -m "feat(frontend): tarea de subida TUS de vídeo con pausa, firma renovada, reintento y espera de procesamiento

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 21: Registro de subidas activas, reproducción firmada y acciones del material

**Files:**
- Create: `frontend/src/lib/material/video-uploads.ts`, `frontend/src/lib/material/video-uploads.test.ts`
- Create: `frontend/src/lib/material/playback.ts`, `frontend/src/lib/material/playback.test.tsx`
- Modify: `frontend/src/lib/material/hooks.ts` (Plan 1, Task 17: `useCourseMaterial` y `useMaterialActions`)
- Modify: `frontend/src/lib/material/hooks.test.tsx` (Plan 1: test nuevo)

**Interfaces:**
- Consumes: `createVideoUploadTask`, `UploadTask`, `UploadState` (Task 20); `apiFetch`, `api`; `PlaybackDto`, `CourseMaterialDto`, `MaterialItemDto` (Task 19); `useApiQuery` con `refetchInterval` (`lib/api/hooks.ts`).
- Produces:
  - `video-uploads.ts`: `startVideoUpload(args) → UploadTask`, `uploadForItem(itemId) → UploadTask | undefined`, `hasActiveUploads() → boolean`, `useItemUpload(itemId) → UploadTask | undefined`, `useUploadTaskState(task?) → { state, progress, error } | null`; aviso `beforeunload` mientras haya subidas `queued|uploading|paused`.
  - `playback.ts`: `PLAYBACK_MARGIN_MS = 60_000`, `playbackKey(itemId)`, `isPlaybackFresh(p?, now?) → boolean`, `usePlayback(itemId, enabled = true)`.
  - `hooks.ts`: `hasPendingVideos(m?) → boolean`; `useCourseMaterial` refresca cada 10 s mientras haya vídeos de Bunny pendientes; `MaterialActions.uploadVideo(sectionId, file, title?) → UploadTask`, `MaterialActions.setPublishWhenReady(itemId, enabled) → Promise<MaterialItemDto>`.

- [ ] **Step 1: Escribir los tests que fallan**

`video-uploads.test.ts`:

```ts
import { renderHook, act } from '@testing-library/react';
import { hasActiveUploads, startVideoUpload, uploadForItem, useItemUpload, useUploadTaskState } from './video-uploads';

const { fakeTask } = vi.hoisted(() => ({
  fakeTask: () => {
    const listeners = new Set<(t: unknown) => void>();
    const t: Record<string, any> = {
      id: `t-${Math.random()}`, itemId: null, file: new File(['x'], 'a.mp4'), kind: 'video', state: 'queued', progress: 0, error: undefined,
      pause() {}, resume() {}, retry() {}, cancel() { t.emit({ state: 'canceled' }); },
      subscribe(l: (x: unknown) => void) { listeners.add(l); return () => listeners.delete(l); },
      emit(p: Record<string, unknown>) { Object.assign(t, p); listeners.forEach((l) => l(t)); },
    };
    return t;
  },
}));
vi.mock('./upload-task', () => ({ createVideoUploadTask: vi.fn(() => fakeTask()) }));

const args = { courseId: 'c1', sectionId: 's1', file: new File(['x'], 'a.mp4') };
const unload = () => { const e = new Event('beforeunload', { cancelable: true }); window.dispatchEvent(e); return e.defaultPrevented; };

describe('video uploads registry', () => {
  it('tracks uploads by item and guards the tab only while they run', () => {
    const task = startVideoUpload(args) as unknown as Record<string, any>;
    expect(hasActiveUploads()).toBe(true);
    task.emit({ itemId: 'i1', state: 'uploading' });
    expect(uploadForItem('i1')).toBe(task);
    expect(unload()).toBe(true);
    task.emit({ state: 'done' });
    expect(uploadForItem('i1')).toBeUndefined();
    expect(hasActiveUploads()).toBe(false);
    expect(unload()).toBe(false);
  });

  it('keeps failed uploads so the row can offer a retry, and re-renders on every change', () => {
    const task = startVideoUpload(args) as unknown as Record<string, any>;
    act(() => task.emit({ itemId: 'i2', state: 'uploading', progress: 0.25 }));
    const { result } = renderHook(() => useUploadTaskState(useItemUpload('i2')));
    expect(result.current).toEqual({ state: 'uploading', progress: 0.25, error: undefined });
    act(() => task.emit({ state: 'failed', error: 'UPLOAD_FAILED' }));
    expect(result.current).toEqual({ state: 'failed', progress: 0.25, error: 'UPLOAD_FAILED' });
    expect(uploadForItem('i2')).toBe(task);
    act(() => task.cancel());
    expect(uploadForItem('i2')).toBeUndefined();
  });
});
```

`playback.test.tsx`:

```tsx
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { render, screen } from '@testing-library/react';
import { isPlaybackFresh, playbackKey, usePlayback } from './playback';

function Player({ itemId }: { itemId: string }) {
  const { data } = usePlayback(itemId);
  return isPlaybackFresh(data) ? <iframe title="reproductor" src={data!.embedUrl} /> : <p>cargando</p>;
}

const at = (ms: number) => new Date(Date.now() + ms).toISOString();
const client = () => new QueryClient({ defaultOptions: { queries: { retry: false } } });

describe('usePlayback', () => {
  beforeEach(() => vi.restoreAllMocks());

  it('never mounts the player with an expired signed URL', async () => {
    const qc = client();
    qc.setQueryData(playbackKey('i1'), { embedUrl: 'https://player.mediadelivery.net/embed/1/g?token=viejo&expires=1', expiresAt: at(-1_000) });
    const fetch = vi.spyOn(globalThis, 'fetch').mockImplementation(async () =>
      Response.json({ embedUrl: 'https://player.mediadelivery.net/embed/1/g?token=nuevo&expires=2', expiresAt: at(900_000) }));
    render(<QueryClientProvider client={qc}><Player itemId="i1" /></QueryClientProvider>);
    expect(screen.queryByTitle('reproductor')).toBeNull();
    expect(await screen.findByTitle('reproductor')).toHaveAttribute('src', expect.stringContaining('token=nuevo'));
    expect(fetch).toHaveBeenCalledWith('/bff/tenant/items/i1/playback', expect.anything());
  });

  it('reuses a URL that is still fresh', () => {
    const qc = client();
    qc.setQueryData(playbackKey('i1'), { embedUrl: 'https://player.mediadelivery.net/embed/1/g?token=vigente&expires=3', expiresAt: at(600_000) });
    const fetch = vi.spyOn(globalThis, 'fetch');
    render(<QueryClientProvider client={qc}><Player itemId="i1" /></QueryClientProvider>);
    expect(screen.getByTitle('reproductor')).toHaveAttribute('src', expect.stringContaining('token=vigente'));
    expect(fetch).not.toHaveBeenCalled();
  });

  it('keeps a one-minute margin and treats YouTube URLs as never expiring', () => {
    expect(isPlaybackFresh(undefined)).toBe(false);
    expect(isPlaybackFresh({ embedUrl: 'x', expiresAt: at(30_000) })).toBe(false);
    expect(isPlaybackFresh({ embedUrl: 'x', expiresAt: at(120_000) })).toBe(true);
    expect(isPlaybackFresh({ embedUrl: 'x', expiresAt: null })).toBe(true);
  });
});
```

En `hooks.test.tsx` añade (import `hasPendingVideos` junto a `materialKey`):

```tsx
  it('marks videos to publish when ready and knows when to keep refreshing', async () => {
    const calls: { url: string; method?: string; body?: string }[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
      calls.push({ url: String(input), method: init?.method, body: init?.body ? String(init.body) : undefined });
      return Response.json({});
    });
    const qc = new QueryClient({ defaultOptions: { queries: { retry: false } } });
    const wrapper = ({ children }: { children: ReactNode }) => <QueryClientProvider client={qc}>{children}</QueryClientProvider>;
    const { result } = renderHook(() => useMaterialActions('c1'), { wrapper });
    await result.current.setPublishWhenReady('i1', true);
    expect(calls[0]).toEqual({ url: '/bff/tenant/items/i1/publish-when-ready', method: 'PUT', body: '{"enabled":true}' });

    const withVideo = (status: string): CourseMaterialDto => ({ ...material, sections: [{ ...material.sections[0]!, items: [{ id: 'v', sectionId: 's1', kind: 'VIDEO',
      title: 'V', position: 0, status: 'DRAFT', publishAt: null, visibleToStudents: false, file: null, link: null,
      video: { videoId: 'm', provider: 'BUNNY', externalId: 'g', status: status as never, durationSeconds: null, thumbnailUrl: null, embedUrl: null } }] }] });
    expect(hasPendingVideos(withVideo('PROCESSING'))).toBe(true);
    expect(hasPendingVideos(withVideo('READY'))).toBe(false);
    expect(hasPendingVideos(material)).toBe(false);
  });
```

- [ ] **Step 2: Ejecutarlos y ver que fallan**

Run: `cd frontend && pnpm vitest run src/lib/material`
Expected: FAIL — `Failed to resolve import "./video-uploads"` / `"./playback"` y `hasPendingVideos is not a function`.

- [ ] **Step 3: Implementación mínima**

`video-uploads.ts`:

```ts
'use client';
import { useSyncExternalStore } from 'react';
import { createVideoUploadTask, type UploadState, type UploadTask } from './upload-task';

/**
 * Subidas de vídeo en curso de esta pestaña (fase 2: una barra por ítem; la bandeja flotante de la fase 3 reutiliza este registro).
 * Las terminadas o canceladas salen del registro; las fallidas se quedan para ofrecer «Reintentar».
 */
const tasks = new Map<string, UploadTask>();
const listeners = new Set<() => void>();
let version = 0;
const RUNNING: ReadonlySet<UploadState> = new Set(['queued', 'uploading', 'paused']);

function guardUnload(e: BeforeUnloadEvent) {
  e.preventDefault();
  e.returnValue = '';                                  // los navegadores muestran su propio aviso
}

function emit() {
  version++;
  if (typeof window !== 'undefined') {
    if (hasActiveUploads()) window.addEventListener('beforeunload', guardUnload);
    else window.removeEventListener('beforeunload', guardUnload);
  }
  for (const l of [...listeners]) l();
}

export function startVideoUpload(args: { courseId: string; sectionId: string; file: File; title?: string }): UploadTask {
  const task = createVideoUploadTask(args);
  tasks.set(task.id, task);
  task.subscribe((t) => {
    if (t.state === 'done' || t.state === 'canceled') tasks.delete(t.id);
    emit();
  });
  emit();
  return task;
}

export function uploadForItem(itemId: string): UploadTask | undefined {
  for (const t of tasks.values()) if (t.itemId === itemId) return t;
  return undefined;
}

export function hasActiveUploads(): boolean {
  for (const t of tasks.values()) if (RUNNING.has(t.state)) return true;
  return false;
}

const subscribe = (l: () => void) => { listeners.add(l); return () => { listeners.delete(l); }; };

/** La subida activa de un ítem (o undefined); se vuelve a renderizar cuando cambia cualquier subida. */
export function useItemUpload(itemId: string): UploadTask | undefined {
  useSyncExternalStore(subscribe, () => version, () => 0);
  return uploadForItem(itemId);
}

/** Instantánea reactiva de una subida (estado, progreso 0..1 y código de error). */
export function useUploadTaskState(task: UploadTask | undefined): { state: UploadState; progress: number; error: string | undefined } | null {
  useSyncExternalStore(
    (cb) => (task ? task.subscribe(() => cb()) : () => undefined),
    () => (task ? `${task.state}|${task.progress}|${task.error ?? ''}` : ''),
    () => '',
  );
  return task ? { state: task.state, progress: task.progress, error: task.error } : null;
}
```

`playback.ts`:

```ts
'use client';
import { useQuery } from '@tanstack/react-query';
import { apiFetch } from '@/lib/api/client';
import type { PlaybackDto } from '@/lib/api/types';

/** Una URL firmada a menos de esto de caducar no se usa para montar el reproductor (Bunny la rechazaría a mitad de carga). */
export const PLAYBACK_MARGIN_MS = 60_000;
export const playbackKey = (itemId: string) => ['material-playback', itemId] as const;

export function isPlaybackFresh(p: PlaybackDto | undefined, now = Date.now()): boolean {
  if (!p) return false;
  if (!p.expiresAt) return true;                      // YouTube: no caduca
  return new Date(p.expiresAt).getTime() - now > PLAYBACK_MARGIN_MS;
}

/**
 * URL firmada (15 min) del reproductor. Se considera obsoleta un minuto antes de caducar, así que al volver a montar el
 * reproductor (anterior/siguiente) se pide otra; mientras está montado no se refresca (recargaría el vídeo a mitad).
 */
export function usePlayback(itemId: string, enabled = true) {
  return useQuery<PlaybackDto>({
    queryKey: playbackKey(itemId),
    queryFn: () => apiFetch<PlaybackDto>(`tenant/items/${encodeURIComponent(itemId)}/playback`),
    enabled,
    staleTime: (q) => {
      const p = q.state.data as PlaybackDto | undefined;
      return p?.expiresAt ? Math.max(0, new Date(p.expiresAt).getTime() - Date.now() - PLAYBACK_MARGIN_MS) : Infinity;
    },
    gcTime: 0,
    refetchOnWindowFocus: false,
    retry: false,
  });
}
```

`hooks.ts` — imports `type UploadTask` de `./upload-task` y `startVideoUpload` de `./video-uploads`; sustituye `useCourseMaterial` y añade `hasPendingVideos`:

```ts
const PENDING_VIDEO = new Set(['CREATED', 'UPLOADING', 'PROCESSING']);

/** ¿Algún vídeo de Bunny sigue subiéndose o procesándose? Mientras tanto la lista se refresca sola. */
export function hasPendingVideos(m: CourseMaterialDto | undefined): boolean {
  return Boolean(m?.sections.some((s) => s.items.some((i) => i.video?.provider === 'BUNNY' && PENDING_VIDEO.has(i.video.status))));
}

export function useCourseMaterial(courseId: string, view: MaterialView) {
  return useApiQuery<CourseMaterialDto>(materialKey(courseId, view), `tenant/courses/${enc(courseId)}/material${view === 'student' ? '?view=student' : ''}`,
    { refetchInterval: (m) => (hasPendingVideos(m) ? 10_000 : false) });
}
```

y, dentro del objeto que devuelve `useMaterialActions`, tras `uploadFile`:

```ts
      /** Subida directa a Bunny (TUS). Devuelve la tarea al instante; la lista se refresca cuando el ítem existe y al terminar. */
      uploadVideo: (sectionId: string, file: File, title?: string): UploadTask => {
        const task = startVideoUpload({ courseId, sectionId, file, title });
        let last = task.state;
        task.subscribe((t) => {
          if (t.state === last) return;
          last = t.state;
          if (t.state !== 'paused' && t.state !== 'queued') void refresh();
        });
        return task;
      },
      setPublishWhenReady: (id: string, enabled: boolean) => run(api.put<MaterialItemDto>(`${item(id)}/publish-when-ready`, { enabled })),
```

- [ ] **Step 4: Ejecutar y ver que pasa**

Run: `cd frontend && pnpm vitest run src/lib/material && pnpm typecheck && pnpm lint`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add frontend/src/lib/material
git commit -m "feat(frontend): registro de subidas activas, URL de reproducción que nunca se usa caducada y acciones de vídeo

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 22: Componentes del sistema de diseño — `VideoFrame`, `CopyField`, `UploadRow`

**Files:**
- Create: `frontend/src/components/ui/{video-frame,copy-field,upload-row}.tsx`
- Modify: `frontend/src/components/ui/index.ts` (tres `export * from` al final)
- Modify: `frontend/src/design/registry.tsx` (demo `UploadRowDemo` junto a las demás demos; tres entradas en `GALLERY`)
- Create: `frontend/src/components/ui/__tests__/media-ui.test.tsx`

**Interfaces:**
- Consumes: `cn`, `Button`, `IconButton`, `ProgressBar`; tokens `bg-bg-sunken`, `bg-bg-surface`, `border-border-subtle`, `text-fg-*`, `text-status-danger-fg`.
- Produces:
  - `VideoFrame(props: { src: string; title: string; className?: string })` — `<iframe>` 16:9 con `allow="accelerometer; gyroscope; encrypted-media; picture-in-picture; fullscreen"`, `allowFullScreen`, `loading="lazy"`, `referrerPolicy="strict-origin-when-cross-origin"`, sin autoplay.
  - `CopyField(props: { label: string; value: string; copyLabel: string; copiedLabel: string; description?: string; className?: string })` — grupo con nombre, valor en `<code>`, botón y anuncio `role="status"`.
  - `type UploadRowState = 'queued' | 'uploading' | 'paused' | 'processing' | 'done' | 'failed' | 'canceled'`, `interface UploadRowLabels { state; progress; pause; resume; retry; cancel }`, `UploadRow(props: { name; state; progress /* 0..1 */; labels; error?; onPause?; onResume?; onRetry?; onCancel?; className? })` — el estado se anuncia solo cuando cambia (el porcentaje va en la barra).

- [ ] **Step 1: Escribir el test que falla**

`media-ui.test.tsx`:

```tsx
import { CopyField, UploadRow, VideoFrame } from '@/components/ui';
import { expectNoA11yViolations } from '@/test/a11y';
import { fireEvent, renderWithProviders as render, screen, userEvent, waitFor } from '@/test/render';

const labels = { state: 'Subiendo', progress: 'Progreso de la subida de «clase.mp4»', pause: 'Pausar la subida de «clase.mp4»',
  resume: 'Reanudar la subida de «clase.mp4»', retry: 'Reintentar la subida de «clase.mp4»', cancel: 'Cancelar la subida de «clase.mp4»' };

describe('VideoFrame', () => {
  it('embeds a titled, lazy, non-autoplaying player with only the allowed features', async () => {
    const { container } = render(<VideoFrame src="https://player.mediadelivery.net/embed/1/g?token=t&expires=1" title="Vídeo: Clase 1" />);
    const frame = screen.getByTitle('Vídeo: Clase 1');
    expect(frame).toHaveAttribute('loading', 'lazy');
    expect(frame.getAttribute('allow')).toContain('encrypted-media');
    expect(frame.getAttribute('allow')).toContain('fullscreen');
    expect(frame.getAttribute('allow')).not.toContain('autoplay');
    expect(frame).toHaveAttribute('referrerpolicy', 'strict-origin-when-cross-origin');
    await expectNoA11yViolations(container);
  });
});

describe('CopyField', () => {
  it('copies the value and announces it', async () => {
    const writeText = vi.fn(async () => {});
    Object.defineProperty(navigator, 'clipboard', { value: { writeText }, configurable: true });
    const { container } = render(<CopyField label="URL del webhook" value="https://api.example/api/webhooks/bunny-stream" copyLabel="Copiar" copiedLabel="Copiado" />);
    expect(screen.getByRole('group', { name: 'URL del webhook' })).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: 'Copiar' }));
    await waitFor(() => expect(writeText).toHaveBeenCalledWith('https://api.example/api/webhooks/bunny-stream'));
    expect(await screen.findByRole('status')).toHaveTextContent('Copiado');
    await expectNoA11yViolations(container);
  });
});

describe('UploadRow', () => {
  it('offers only the actions that fit each state', async () => {
    const onPause = vi.fn();
    const { container, rerender } = render(<UploadRow name="clase.mp4" state="uploading" progress={0.42} labels={labels}
      onPause={onPause} onCancel={vi.fn()} onResume={vi.fn()} onRetry={vi.fn()} />);
    expect(screen.getByRole('progressbar', { name: 'Progreso de la subida de «clase.mp4»' })).toHaveAttribute('aria-valuenow', '42');
    expect(screen.getByRole('status')).toHaveTextContent('Subiendo');
    await userEvent.click(screen.getByRole('button', { name: 'Pausar la subida de «clase.mp4»' }));
    expect(onPause).toHaveBeenCalled();
    expect(screen.queryByRole('button', { name: /Reintentar/ })).toBeNull();
    await expectNoA11yViolations(container);

    rerender(<UploadRow name="clase.mp4" state="failed" progress={0.42} labels={{ ...labels, state: 'Error en la subida' }}
      error="No se pudo subir." onRetry={vi.fn()} onCancel={vi.fn()} />);
    expect(screen.getByRole('button', { name: 'Reintentar la subida de «clase.mp4»' })).toBeInTheDocument();
    expect(screen.queryByRole('progressbar')).toBeNull();
    expect(screen.queryByRole('button', { name: /Cancelar/ })).toBeNull();
    expect(screen.getByText('No se pudo subir.')).toBeInTheDocument();
  });
});
```

- [ ] **Step 2: Ejecutarlo y ver que falla**

Run: `cd frontend && pnpm vitest run src/components/ui/__tests__/media-ui.test.tsx`
Expected: FAIL — `VideoFrame` no se exporta de `@/components/ui` (elemento inválido / `undefined`).

- [ ] **Step 3: Implementación mínima**

`video-frame.tsx`:

```tsx
import { cn } from '@/lib/utils/cn';

export interface VideoFrameProps { src: string; title: string; className?: string }

/** Reproductor incrustado 16:9 (YouTube sin cookies o Bunny Stream). Sin autoplay; pantalla completa e imagen en imagen permitidas. */
export function VideoFrame({ src, title, className }: VideoFrameProps) {
  return (
    <div className={cn('aspect-video w-full overflow-hidden rounded-xl bg-bg-sunken', className)}>
      <iframe src={src} title={title} className="size-full border-0" loading="lazy"
        allow="accelerometer; gyroscope; encrypted-media; picture-in-picture; fullscreen" allowFullScreen
        referrerPolicy="strict-origin-when-cross-origin" />
    </div>
  );
}
```

`copy-field.tsx`:

```tsx
'use client';
import { Check, Copy } from 'lucide-react';
import { useEffect, useId, useState } from 'react';
import { cn } from '@/lib/utils/cn';
import { Button } from './button';

export interface CopyFieldProps { label: string; value: string; copyLabel: string; copiedLabel: string; description?: string; className?: string }

const ICON = { 'aria-hidden': true, strokeWidth: 1.75 } as const;

/** Valor de solo lectura con botón «Copiar» (URL del webhook, variables del Worker). La copia se anuncia a los lectores de pantalla. */
export function CopyField({ label, value, copyLabel, copiedLabel, description, className }: CopyFieldProps) {
  const id = useId();
  const [copied, setCopied] = useState(false);
  useEffect(() => {
    if (!copied) return undefined;
    const timer = setTimeout(() => setCopied(false), 2000);
    return () => clearTimeout(timer);
  }, [copied]);
  const copy = async () => {
    try {
      await navigator.clipboard.writeText(value);
      setCopied(true);
    } catch {
      setCopied(false);
    }
  };
  return (
    <div role="group" aria-labelledby={`${id}-label`} className={cn('grid gap-2', className)}>
      <span id={`${id}-label`} className="text-sm font-medium text-fg-primary">{label}</span>
      {description ? <p className="text-sm text-fg-muted">{description}</p> : null}
      <div className="flex flex-wrap items-center gap-4">
        <code className="min-w-0 flex-1 break-all rounded-sm bg-bg-sunken px-4 py-2 text-sm text-fg-primary">{value}</code>
        <Button type="button" variant="secondary" size="sm" onClick={copy} leading={copied ? <Check {...ICON} /> : <Copy {...ICON} />}>
          {copied ? copiedLabel : copyLabel}
        </Button>
      </div>
      <span role="status" className="sr-only">{copied ? copiedLabel : ''}</span>
    </div>
  );
}
```

`upload-row.tsx`:

```tsx
'use client';
import { Pause, Play, RotateCcw, X } from 'lucide-react';
import { cn } from '@/lib/utils/cn';
import { IconButton } from './icon-button';
import { ProgressBar } from './progress-bar';

export type UploadRowState = 'queued' | 'uploading' | 'paused' | 'processing' | 'done' | 'failed' | 'canceled';
export interface UploadRowLabels { state: string; progress: string; pause: string; resume: string; retry: string; cancel: string }
export interface UploadRowProps {
  name: string;
  state: UploadRowState;
  /** 0..1 */
  progress: number;
  labels: UploadRowLabels;
  error?: string;
  onPause?: () => void;
  onResume?: () => void;
  onRetry?: () => void;
  onCancel?: () => void;
  className?: string;
}

const ICON = { 'aria-hidden': true, strokeWidth: 1.75 } as const;
const ACTIVE: ReadonlySet<UploadRowState> = new Set(['queued', 'uploading', 'paused', 'processing']);

/** Una subida: nombre, estado (se anuncia solo al cambiar; el porcentaje va en la barra) y pausar/reanudar/reintentar/cancelar. */
export function UploadRow({ name, state, progress, labels, error, onPause, onResume, onRetry, onCancel, className }: UploadRowProps) {
  const percent = Math.round(Math.max(0, Math.min(1, progress)) * 100);
  const showBar = state === 'queued' || state === 'uploading' || state === 'paused';
  return (
    <div data-state={state} className={cn('grid gap-2 rounded-lg border border-border-subtle bg-bg-surface px-4 py-3', className)}>
      <div className="flex items-center gap-4">
        <span className="min-w-0 flex-1 truncate text-sm font-medium text-fg-primary">{name}</span>
        <span role="status" className={cn('shrink-0 text-xs', state === 'failed' ? 'text-status-danger-fg' : 'text-fg-muted')}>{labels.state}</span>
        {state === 'uploading' && onPause ? <IconButton label={labels.pause} variant="ghost" size="sm" onClick={onPause}><Pause {...ICON} /></IconButton> : null}
        {state === 'paused' && onResume ? <IconButton label={labels.resume} variant="ghost" size="sm" onClick={onResume}><Play {...ICON} /></IconButton> : null}
        {state === 'failed' && onRetry ? <IconButton label={labels.retry} variant="ghost" size="sm" onClick={onRetry}><RotateCcw {...ICON} /></IconButton> : null}
        {ACTIVE.has(state) && onCancel ? <IconButton label={labels.cancel} variant="ghost" size="sm" onClick={onCancel}><X {...ICON} /></IconButton> : null}
      </div>
      {showBar ? <ProgressBar value={percent} label={labels.progress} showValue /> : null}
      {error ? <p className="text-xs text-status-danger-fg">{error}</p> : null}
    </div>
  );
}
```

`index.ts` — al final:

```ts
export * from './video-frame';
export * from './copy-field';
export * from './upload-row';
```

`registry.tsx` — demo (junto a las demás):

```tsx
function UploadRowDemo() {
  const labels = (state: string) => ({ state, progress: 'Progreso de la subida', pause: 'Pausar la subida', resume: 'Reanudar la subida',
    retry: 'Reintentar la subida', cancel: 'Cancelar la subida' });
  return (
    <Stack>
      <UI.UploadRow name="clase-1.mp4" state="uploading" progress={0.42} labels={labels('Subiendo')} onPause={() => {}} onCancel={() => {}} />
      <UI.UploadRow name="clase-2.mp4" state="paused" progress={0.7} labels={labels('En pausa')} onResume={() => {}} onCancel={() => {}} />
      <UI.UploadRow name="clase-3.mp4" state="processing" progress={1} labels={labels('Procesando el vídeo…')} onCancel={() => {}} />
      <UI.UploadRow name="clase-4.mp4" state="failed" progress={0.3} labels={labels('Error en la subida')} error="No se pudo subir. Inténtalo de nuevo." onRetry={() => {}} />
    </Stack>
  );
}
```

y en `GALLERY`:

```tsx
  { group: 'Datos', name: 'UploadRow', render: () => <UploadRowDemo /> },
  { group: 'Formularios', name: 'CopyField', render: () => (
    <Stack><UI.CopyField label="URL del webhook" value="https://api.aulasvirtuales.cloud/api/webhooks/bunny-stream" copyLabel="Copiar" copiedLabel="Copiado" /></Stack>
  ) },
  { group: 'Superficies', name: 'VideoFrame', render: () => <div className="max-w-md"><UI.VideoFrame src="about:blank" title="Reproductor de ejemplo" /></div> },
```

- [ ] **Step 4: Ejecutar y ver que pasa**

Run: `cd frontend && pnpm vitest run src/components/ui src/design && pnpm lint && pnpm typecheck`
Expected: PASS (incluido `registry.test.tsx`: los tres componentes nuevos tienen entrada).

- [ ] **Step 5: Commit**

```bash
git add frontend/src/components/ui frontend/src/design/registry.tsx
git commit -m "feat(frontend): componentes VideoFrame, CopyField y UploadRow en el sistema de diseño

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 23: Editor — subir vídeos, progreso por ítem, estado y «Publicar cuando esté listo»

**Files:**
- Create: `frontend/src/app/tenant/(app)/courses/[id]/content/video-status.tsx`
- Modify: `frontend/src/app/tenant/(app)/courses/[id]/content/add-file-dialog.tsx` (Plan 1, Task 21: archivo completo)
- Modify: `frontend/src/app/tenant/(app)/courses/[id]/content/item-row.tsx` (Plan 1, Task 21: archivo completo)
- Modify: `frontend/src/app/tenant/(app)/courses/[id]/content/item-meta.tsx` (Plan 1: `formatDuration` e `itemMeta` de Bunny)
- Modify: `frontend/src/app/tenant/(app)/courses/[id]/content/content-items.test.tsx` (Plan 1: la línea que esperaba «La biblioteca de vídeo llegará pronto»)
- Modify: `frontend/messages/es.json`, `frontend/messages/en.json` (borrar `material.fileVideo`, que deja de usarse)
- Create: `frontend/src/app/tenant/(app)/courses/[id]/content/content-video.test.tsx`

**Interfaces:**
- Consumes: `MaterialActions.uploadVideo/setPublishWhenReady`, `useItemUpload`, `useUploadTaskState`, `UploadTask` (Tasks 20-21); `uploadErrorText`, `materialErrorMessage` (Task 19); `UploadRow`, `Badge`, `Alert` (ui); `PublicationMenu`, `StatusBadge`, `KindIcon`, `itemMeta` (Plan 1); `VideoPreviewDialog` (Task 24 — en esta tarea el menú «Ver vídeo» se añade en la Task 24).
- Produces: `VideoStatusBadge({ status })` (nada cuando `READY`), `ItemUpload({ task, title })`; `formatDuration(seconds) → string`; `AddFileDialog` acepta vídeos (si Bunny no está configurado, aviso claro y el diálogo sigue abierto); `ItemRow` muestra la subida activa, el estado del vídeo, la marca «Se publica al estar listo» y la acción del menú.

- [ ] **Step 1: Escribir el test que falla**

En `content-items.test.tsx` (Plan 1) sustituye `expect(within(dialog).getByText(/La biblioteca de vídeo llegará pronto/)).toBeInTheDocument();` por `expect(within(dialog).getByText(/Se subirá a la biblioteca de vídeo/)).toBeInTheDocument();`.

`content-video.test.tsx`:

```tsx
import type { CourseMaterialDto, MaterialItemDto, MaterialSectionDto } from '@/lib/api/types';
import { uploadForItem } from '@/lib/material/video-uploads';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, waitFor, within } from '@/test/render';
import { ContentEditor } from './content-editor';

const { FakeUpload } = vi.hoisted(() => {
  class FakeUpload {
    static instances: FakeUpload[] = [];
    aborted: boolean[] = [];
    constructor(public file: File, public options: Record<string, any>) { FakeUpload.instances.push(this); }
    start() { queueMicrotask(() => this.options.onProgress?.(1, 2)); }
    abort(terminate?: boolean) { this.aborted.push(Boolean(terminate)); return Promise.resolve(); }
  }
  return { FakeUpload };
});
vi.mock('tus-js-client', () => ({ Upload: FakeUpload }));

type Call = { url: string; method: string; body?: unknown };
const section = (items: MaterialItemDto[]): MaterialSectionDto => ({ id: 's1', title: 'Unidad 1', summary: '', position: 0, status: 'DRAFT', publishAt: null, visibleToStudents: false, items });
const bunnyItem = (id: string, status: string, over: Partial<MaterialItemDto> = {}): MaterialItemDto => ({ id, sectionId: 's1', kind: 'VIDEO', title: 'Clase 1', position: 0,
  status: 'DRAFT', publishAt: null, visibleToStudents: false, file: null, link: null, publishWhenReady: false,
  video: { videoId: 'm1', provider: 'BUNNY', externalId: 'g-1', status: status as never, durationSeconds: null, thumbnailUrl: null, embedUrl: null }, ...over });
const quota = { fileBytesUsed: 0, fileBytesLimit: 1000, maxFileBytes: 500, videoBytesUsed: 0, videoBytesLimit: 1000, maxVideoBytes: 100 };
const ticket = (itemId: string) => ({ itemId, videoId: 'g-1', libraryId: '12345', endpoint: 'https://video.bunnycdn.com/tusupload', signature: 's',
  expire: Math.floor(Date.now() / 1000) + 86_400, collectionId: 'c' });

function mockApi(calls: Call[], opts: { items?: () => MaterialItemDto[]; upload?: () => Response } = {}) {
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
    const url = String(input);
    const method = init?.method ?? 'GET';
    calls.push({ url, method, body: init?.body ? JSON.parse(String(init.body)) : undefined });
    if (method === 'GET' && url.endsWith('/material')) {
      const m: CourseMaterialDto = { courseId: 'c1', canEdit: true, sections: [section(opts.items?.() ?? [])] };
      return Response.json(m);
    }
    if (method === 'GET' && url.endsWith('/material/quota')) return Response.json(quota);
    if (url.endsWith('/material/video-uploads')) return opts.upload?.() ?? Response.json(ticket('v1'), { status: 201 });
    if (method === 'DELETE') return new Response(null, { status: 204 });
    return Response.json(bunnyItem('v9', 'PROCESSING'));
  });
}

async function openFileDialog() {
  await userEvent.click(await screen.findByRole('button', { name: 'Agregar a «Unidad 1»' }));
  await userEvent.click(await screen.findByRole('menuitem', { name: 'Archivo' }));
  return screen.findByRole('dialog');
}

describe('ContentEditor — vídeo', () => {
  beforeEach(() => { vi.restoreAllMocks(); FakeUpload.instances = []; });
  afterEach(() => { for (const id of ['v1', 'v2', 'v3']) uploadForItem(id)?.cancel(); });

  it('uploads a video straight to Bunny and shows its progress in the row', async () => {
    const calls: Call[] = [];
    let created = false;
    mockApi(calls, { items: () => (created ? [bunnyItem('v1', 'CREATED')] : []), upload: () => { created = true; return Response.json(ticket('v1'), { status: 201 }); } });
    const { container } = render(<ContentEditor courseId="c1" />);
    const dialog = await openFileDialog();
    await userEvent.upload(within(dialog).getByLabelText(/^Archivo/), new File(['x'.repeat(10)], 'Clase_1.mp4', { type: 'video/mp4' }));
    expect(within(dialog).getByText(/Se subirá a la biblioteca de vídeo/)).toBeInTheDocument();
    await userEvent.click(within(dialog).getByRole('button', { name: 'Subir' }));
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
    expect(calls.find((c) => c.url.endsWith('/material/video-uploads'))?.body)
      .toEqual({ sectionId: 's1', title: 'Clase 1', filename: 'Clase_1.mp4', sizeBytes: 10, contentType: 'video/mp4' });
    const bar = await screen.findByRole('progressbar', { name: 'Progreso de la subida de «Clase 1»' });
    await waitFor(() => expect(bar).toHaveAttribute('aria-valuenow', '50'));
    await userEvent.click(screen.getByRole('button', { name: 'Pausar la subida de «Clase 1»' }));
    expect(FakeUpload.instances.at(-1)!.aborted).toEqual([false]);
    expect(await screen.findByText('En pausa')).toBeInTheDocument();
    await expectNoA11yViolations(container);
  });

  it('without Bunny the teacher sees a clear notice and nothing is uploaded', async () => {
    const calls: Call[] = [];
    mockApi(calls, { upload: () => Response.json({ status: 409, code: 'MEDIA_NOT_CONFIGURED', detail: 'x' },
      { status: 409, headers: { 'content-type': 'application/problem+json' } }) });
    render(<ContentEditor courseId="c1" />);
    const dialog = await openFileDialog();
    await userEvent.upload(within(dialog).getByLabelText(/^Archivo/), new File(['x'], 'clase.mp4', { type: 'video/mp4' }));
    await userEvent.click(within(dialog).getByRole('button', { name: 'Subir' }));
    expect(await within(dialog).findByText(/La biblioteca de vídeo no está activada/)).toBeInTheDocument();
    expect(screen.getByRole('dialog')).toBeInTheDocument();
    expect(FakeUpload.instances).toHaveLength(0);
  });

  it('checks the video limits before asking for an upload', async () => {
    const calls: Call[] = [];
    mockApi(calls);
    render(<ContentEditor courseId="c1" />);
    const dialog = await openFileDialog();
    await userEvent.upload(within(dialog).getByLabelText(/^Archivo/), new File(['x'.repeat(200)], 'larga.mp4', { type: 'video/mp4' }));
    expect(within(dialog).getByText('El vídeo supera el máximo de 100 B.')).toBeInTheDocument();
    await userEvent.click(within(dialog).getByRole('button', { name: 'Subir' }));
    expect(calls.some((c) => c.url.endsWith('/material/video-uploads'))).toBe(false);
  });

  it('shows the processing state and lets the teacher publish when ready', async () => {
    const calls: Call[] = [];
    mockApi(calls, { items: () => [bunnyItem('v2', 'PROCESSING')] });
    render(<ContentEditor courseId="c1" />);
    expect(await screen.findByText('Procesando')).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: 'Acciones de «Clase 1»' }));
    await userEvent.click(await screen.findByRole('menuitem', { name: 'Publicar cuando esté listo' }));
    await waitFor(() => expect(calls).toContainEqual({ url: '/bff/tenant/items/v2/publish-when-ready', method: 'PUT', body: { enabled: true } }));
  });

  it('marks the items that will publish themselves', async () => {
    mockApi([], { items: () => [bunnyItem('v3', 'PROCESSING', { publishWhenReady: true })] });
    render(<ContentEditor courseId="c1" />);
    expect(await screen.findByText('Se publica al estar listo')).toBeInTheDocument();
  });
});
```

- [ ] **Step 2: Ejecutarlo y ver que falla**

Run: `cd frontend && pnpm vitest run "src/app/tenant/(app)/courses/[id]/content"`
Expected: FAIL — el diálogo sigue rechazando vídeos (no aparece «Se subirá a la biblioteca de vídeo») y no hay `Procesando`.

- [ ] **Step 3: Implementación mínima**

`video-status.tsx`:

```tsx
'use client';
import { useTranslations } from 'next-intl';
import { Badge, UploadRow } from '@/components/ui';
import type { VideoStatus } from '@/lib/api/types';
import { uploadErrorText } from '@/lib/material/errors';
import type { UploadState, UploadTask } from '@/lib/material/upload-task';
import { useUploadTaskState } from '@/lib/material/video-uploads';

const TONE: Record<VideoStatus, 'neutral' | 'info' | 'success' | 'danger'> = { CREATED: 'neutral', UPLOADING: 'info', PROCESSING: 'info', READY: 'success', FAILED: 'danger' };

/** Estado del vídeo de Bunny en la fila del editor; nada cuando ya está listo. */
export function VideoStatusBadge({ status }: { status: VideoStatus }) {
  const t = useTranslations('material');
  if (status === 'READY') return null;
  return <Badge tone={TONE[status]}>{t(`video${status}`)}</Badge>;
}

const STATE_KEY: Record<UploadState, string> = {
  queued: 'uploadQueued', uploading: 'uploadUploading', paused: 'uploadPaused', processing: 'uploadProcessing',
  done: 'uploadDone', failed: 'uploadFailedState', canceled: 'uploadCanceled',
};

/** Subida activa de un ítem: barra con pausar/reanudar/reintentar/cancelar (la bandeja flotante completa llega en la fase 3). */
export function ItemUpload({ task, title }: { task: UploadTask; title: string }) {
  const t = useTranslations('material');
  const snap = useUploadTaskState(task);
  if (!snap) return null;
  return (
    <UploadRow name={task.file.name} state={snap.state} progress={snap.progress}
      error={snap.state === 'failed' ? uploadErrorText(snap.error, t) : undefined}
      labels={{ state: t(STATE_KEY[snap.state]), progress: t('uploadProgress', { title }), pause: t('uploadPause', { title }),
        resume: t('uploadResume', { title }), retry: t('uploadRetry', { title }), cancel: t('uploadCancel', { title }) }}
      onPause={() => task.pause()} onResume={() => task.resume()} onRetry={() => task.retry()} onCancel={() => task.cancel()} />
  );
}
```

`item-meta.tsx` — añade y cambia la rama del vídeo de `itemMeta`:

```tsx
/** 75 → "1:15"; 3725 → "1:02:05". */
export function formatDuration(seconds: number): string {
  const s = Math.max(0, Math.round(seconds));
  const h = Math.floor(s / 3600);
  const m = Math.floor((s % 3600) / 60);
  const pad = (n: number) => String(n).padStart(2, '0');
  return h > 0 ? `${h}:${pad(m)}:${pad(s % 60)}` : `${m}:${pad(s % 60)}`;
}
```

```tsx
  if (item.video) return item.video.provider === 'YOUTUBE' ? 'YouTube' : item.video.durationSeconds ? formatDuration(item.video.durationSeconds) : '';
```

`add-file-dialog.tsx` completo:

```tsx
'use client';
import { Upload } from 'lucide-react';
import { useTranslations } from 'next-intl';
import { useId, useRef, useState, type FormEvent } from 'react';
import { Alert, Button, Dialog, DialogContent, DialogFooter, Field, Input, ProgressBar, useToast } from '@/components/ui';
import type { MaterialQuotaDto } from '@/lib/api/types';
import { materialErrorMessage, uploadErrorText } from '@/lib/material/errors';
import { contentTypeOf, isAllowedMaterialType, isVideoFile, titleFromFilename } from '@/lib/material/files';
import { useMaterialQuota, type MaterialActions } from '@/lib/material/hooks';
import type { UploadTask } from '@/lib/material/upload-task';
import { formatBytes } from '@/lib/utils/datetime';

export function AddFileDialog({ open, onOpenChange, courseId, sectionId, actions }: { open: boolean; onOpenChange: (open: boolean) => void; courseId: string; sectionId: string; actions: MaterialActions }) {
  const t = useTranslations('material');
  const tc = useTranslations('common');
  const { data: quota } = useMaterialQuota(courseId, open);
  const abort = useRef<AbortController | null>(null);
  const change = (o: boolean) => { if (!o) abort.current?.abort(); onOpenChange(o); };
  return (
    <Dialog open={open} onOpenChange={change}>
      <DialogContent title={t('fileTitle')} description={t('fileBody', { max: quota ? formatBytes(quota.maxFileBytes) : '…' })} closeLabel={tc('close')}>
        <FileForm sectionId={sectionId} actions={actions} quota={quota} abort={abort} onClose={() => change(false)} />
      </DialogContent>
    </Dialog>
  );
}

/** La subida de vídeo pide permiso al backend antes de enviar un byte: espera a que salga de «en cola» (subiendo o fallida). */
function started(task: UploadTask): Promise<UploadTask> {
  return new Promise((resolve) => {
    if (task.state !== 'queued') { resolve(task); return; }
    const off = task.subscribe((t) => { if (t.state !== 'queued') { off(); resolve(t); } });
  });
}

function FileForm({ sectionId, actions, quota, abort, onClose }: { sectionId: string; actions: MaterialActions; quota: MaterialQuotaDto | undefined; abort: { current: AbortController | null }; onClose: () => void }) {
  const t = useTranslations('material');
  const tc = useTranslations('common');
  const { toast } = useToast();
  const fileId = useId();
  const titleId = useId();
  const [file, setFile] = useState<File | null>(null);
  const [title, setTitle] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [notice, setNotice] = useState<string | null>(null);
  const [progress, setProgress] = useState<number | null>(null);
  const [starting, setStarting] = useState(false);
  const isVideo = file ? isVideoFile(file) : false;

  /** Comprobación antes de subir (spec §6 y §7); el backend vuelve a comprobarlo todo. */
  const problem = (f: File): string | null => {
    if (isVideoFile(f)) {
      if (quota && f.size > quota.maxVideoBytes) return t('videoTooLarge', { max: formatBytes(quota.maxVideoBytes) });
      if (quota && quota.videoBytesUsed + f.size > quota.videoBytesLimit) {
        return t('videoQuotaExceeded', { available: formatBytes(Math.max(0, quota.videoBytesLimit - quota.videoBytesUsed)) });
      }
      return null;
    }
    if (!isAllowedMaterialType(contentTypeOf(f))) return t('fileTypeInvalid');
    if (quota && f.size > quota.maxFileBytes) return t('fileTooLarge', { max: formatBytes(quota.maxFileBytes) });
    if (quota && quota.fileBytesUsed + f.size > quota.fileBytesLimit) {
      return t('quotaExceeded', { available: formatBytes(Math.max(0, quota.fileBytesLimit - quota.fileBytesUsed)) });
    }
    return null;
  };

  const pick = (f: File | null) => {
    setFile(f);
    setNotice(null);
    setError(f ? problem(f) : null);
    if (f) setTitle(titleFromFilename(f.name));
  };

  const submitVideo = async (f: File) => {
    setStarting(true);
    const task = await started(actions.uploadVideo(sectionId, f, title));
    setStarting(false);
    if (task.state === 'failed') {
      task.cancel();                                          // fuera del registro de subidas: no llegó a crear el ítem
      if (task.error === 'MEDIA_NOT_CONFIGURED') setNotice(t('videoUnavailable'));
      else setError(uploadErrorText(task.error, t));
      return;
    }
    toast({ title: t('videoUploadStarted'), tone: 'success' });
    onClose();
  };

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    if (!file) { setError(t('fileRequired')); return; }
    const p = problem(file);
    if (p) { setError(p); return; }
    setError(null);
    setNotice(null);
    if (isVideoFile(file)) { await submitVideo(file); return; }
    abort.current = new AbortController();
    setProgress(0);
    try {
      await actions.uploadFile(sectionId, file, { title, onProgress: setProgress, signal: abort.current.signal });
      toast({ title: t('created'), tone: 'success' });
      onClose();
    } catch (err) {
      setProgress(null);
      if ((err as Error).name !== 'AbortError') setError(materialErrorMessage(err, t, t('uploadFailed')));
    }
  };

  const busy = progress !== null || starting;
  return (
    <form onSubmit={submit} noValidate className="grid gap-7">
      {notice ? <Alert tone="info">{notice}</Alert> : null}
      <Field htmlFor={fileId} label={t('fileLabel')} error={error ?? undefined} required requiredLabel={tc('required')}
        help={isVideo && !error ? t('fileVideoReady') : undefined}>
        <Input id={fileId} type="file" onChange={(e) => pick(e.target.files?.[0] ?? null)} disabled={busy} invalid={Boolean(error)} />
      </Field>
      <Field htmlFor={titleId} label={t('titleLabel')}>
        <Input id={titleId} value={title} maxLength={255} onChange={(e) => setTitle(e.target.value)} disabled={busy} />
      </Field>
      {progress !== null ? <ProgressBar value={progress} label={t('fileUploading', { percent: progress })} showValue /> : null}
      <DialogFooter className="mt-0">
        <Button variant="secondary" onClick={onClose}>{tc('cancel')}</Button>
        <Button type="submit" loading={busy} leading={<Upload aria-hidden strokeWidth={1.75} />}>{t('upload')}</Button>
      </DialogFooter>
    </form>
  );
}
```

`item-row.tsx` completo:

```tsx
'use client';
import { FolderInput, Timer, TimerOff, Trash2 } from 'lucide-react';
import { useTranslations } from 'next-intl';
import { useState, type ReactNode } from 'react';
import { AlertDialog, AlertDialogContent, Badge, DropdownMenuItem, InlineEditableText, useToast } from '@/components/ui';
import type { MaterialItemDto, MaterialSectionDto } from '@/lib/api/types';
import type { MaterialActions } from '@/lib/material/hooks';
import { useItemUpload } from '@/lib/material/video-uploads';
import { itemMeta, KindIcon } from './item-meta';
import { PublicationMenu } from './publication-menu';
import { StatusBadge } from './status-badge';
import { ItemUpload, VideoStatusBadge } from './video-status';

const ICON = { 'aria-hidden': true, strokeWidth: 1.75 } as const;

export interface ItemRowProps { item: MaterialItemDto; sections: MaterialSectionDto[]; handle: ReactNode; actions: MaterialActions; onError: (e: unknown) => void }

export function ItemRow({ item, sections, handle, actions, onError }: ItemRowProps) {
  const t = useTranslations('material');
  const tc = useTranslations('common');
  const { toast } = useToast();
  const [confirm, setConfirm] = useState(false);
  const upload = useItemUpload(item.id);
  const hiddenBySection = item.status === 'PUBLISHED' && !item.visibleToStudents;
  const bunny = item.video?.provider === 'BUNNY' ? item.video : null;
  const canAutoPublish = bunny !== null && bunny.status !== 'READY' && bunny.status !== 'FAILED' && item.status === 'DRAFT';

  const togglePublishWhenReady = () => {
    const next = !item.publishWhenReady;
    actions.setPublishWhenReady(item.id, next)
      .then(() => toast({ title: t(next ? 'toastPublishWhenReady' : 'toastPublishWhenReadyOff'), tone: 'success' }))
      .catch(onError);
  };

  return (
    <div className="grid gap-3 rounded-lg px-3 py-3 transition-colors duration-150 hover:bg-fill-subtle">
      <div className="flex flex-wrap items-center gap-4">
        {handle}
        <KindIcon kind={item.kind} />
        <div className="grid min-w-0 flex-1 gap-1">
          <InlineEditableText value={item.title} editLabel={t('rename', { title: item.title })} inputLabel={t('titleLabel')} textClassName="text-sm font-medium"
            onSave={async (title) => { try { await actions.renameItem(item.id, title); } catch (e) { onError(e); throw e; } }} />
          <span className="truncate text-xs text-fg-muted">{itemMeta(item)}</span>
        </div>
        {bunny && !upload ? <VideoStatusBadge status={bunny.status} /> : null}
        {item.publishWhenReady ? <Badge tone="accent">{t('publishWhenReadyBadge')}</Badge> : null}
        <StatusBadge status={item.status} publishAt={item.publishAt} />
        {hiddenBySection ? <Badge tone="warning">{t('hiddenBySection')}</Badge> : null}
        <PublicationMenu label={t('itemActions', { title: item.title })} status={item.status} publishAt={item.publishAt}
          onChange={(status, at) => actions.setItemPublication(item.id, status, at)} onError={onError}>
          {canAutoPublish ? (
            <DropdownMenuItem onSelect={togglePublishWhenReady}>
              {item.publishWhenReady ? <TimerOff {...ICON} /> : <Timer {...ICON} />}{t(item.publishWhenReady ? 'publishWhenReadyOff' : 'publishWhenReady')}
            </DropdownMenuItem>
          ) : null}
          {sections.filter((s) => s.id !== item.sectionId).map((s) => (
            <DropdownMenuItem key={s.id} onSelect={() => { actions.moveItem(item.id, s.id, s.items.length).catch(onError); }}>
              <FolderInput {...ICON} />{t('moveTo', { section: s.title })}
            </DropdownMenuItem>
          ))}
          <DropdownMenuItem tone="danger" onSelect={() => setConfirm(true)}><Trash2 {...ICON} />{tc('delete')}</DropdownMenuItem>
        </PublicationMenu>
        <AlertDialog open={confirm} onOpenChange={setConfirm}>
          <AlertDialogContent tone="danger" title={t('deleteItemConfirm', { title: item.title })} description={t('deleteItemBody')}
            confirmLabel={tc('delete')} cancelLabel={tc('cancel')} onError={onError}
            onConfirm={async () => { upload?.cancel(); await actions.deleteItem(item.id); setConfirm(false); toast({ title: t('deleted'), tone: 'success' }); }} />
        </AlertDialog>
      </div>
      {upload ? <ItemUpload task={upload} title={item.title} /> : null}
    </div>
  );
}
```

- [ ] **Step 4: Ejecutar y ver que pasa**

En `messages/es.json` y `messages/en.json` borra la clave `material.fileVideo` (ya no la usa ningún componente).

Run: `cd frontend && pnpm vitest run "src/app/tenant/(app)/courses/[id]/content" src/lib/i18n && pnpm lint && pnpm typecheck`
Expected: PASS (los tests de las Tasks 20-22 del Plan 1 siguen verdes).

- [ ] **Step 5: Commit**

```bash
git add "frontend/src/app/tenant/(app)/courses/[id]/content" frontend/messages/es.json frontend/messages/en.json
git commit -m "feat(frontend): subir vídeos a Bunny desde el editor con progreso por ítem y publicar cuando esté listo

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 24: Reproductor en el visor del estudiante y vista previa del docente

**Files:**
- Create: `frontend/src/app/tenant/(app)/courses/[id]/content/{bunny-player,video-preview-dialog}.tsx`
- Modify: `frontend/src/app/tenant/(app)/courses/[id]/content/item-viewer.tsx` (Plan 1, Task 22: `ItemBody`)
- Modify: `frontend/src/app/tenant/(app)/courses/[id]/content/item-row.tsx` (Task 23: acción «Ver vídeo»)
- Modify: `frontend/src/app/tenant/(app)/courses/[id]/content/material-viewer.test.tsx` (Plan 1: tests nuevos)
- Modify: `frontend/src/app/tenant/(app)/courses/[id]/content/content-video.test.tsx` (Task 23: test nuevo)

**Interfaces:**
- Consumes: `usePlayback`, `isPlaybackFresh` (Task 21); `VideoFrame` (Task 22); `Alert`, `Skeleton`, `Dialog`, `DialogContent` (ui).
- Produces: `BunnyPlayer({ itemId, title, status })` — muestra el aviso de «procesando» o «error», un esqueleto mientras llega la URL y el `VideoFrame` solo con una URL vigente; `VideoPreviewDialog({ itemId, title, open, onOpenChange })`; el visor usa `VideoFrame` también para YouTube.

- [ ] **Step 1: Escribir los tests que fallan**

En `material-viewer.test.tsx` (Plan 1) añade:

```tsx
describe('MaterialViewer — Bunny', () => {
  beforeEach(() => vi.restoreAllMocks());

  const bunny = (status: string): MaterialItemDto => ({ ...base, id: 'b1', sectionId: 's1', kind: 'VIDEO', title: 'Clase Bunny', position: 0,
    video: { videoId: 'mv2', provider: 'BUNNY', externalId: 'g-1', status: status as never, durationSeconds: 75, thumbnailUrl: null, embedUrl: null } });
  const course = (item: MaterialItemDto): CourseMaterialDto => ({ courseId: 'c1', canEdit: false, sections: [
    { id: 's1', title: 'Unidad 1', summary: '', position: 0, status: 'PUBLISHED', publishAt: null, visibleToStudents: true, items: [item] }] });

  it('plays Bunny videos with a freshly signed URL and the right iframe permissions', async () => {
    const signed = 'https://player.mediadelivery.net/embed/12345/g-1?token=abc&expires=9';
    const calls: string[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => {
      calls.push(String(input));
      if (String(input).endsWith('/playback')) return Response.json({ embedUrl: signed, expiresAt: new Date(Date.now() + 900_000).toISOString() });
      return Response.json(course(bunny('READY')));
    });
    const { container } = render(<MaterialViewer courseId="c1" />);
    expect(await screen.findByText('1:15')).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: /Clase Bunny/ }));
    const frame = await screen.findByTitle('Vídeo: Clase Bunny');
    expect(frame).toHaveAttribute('src', signed);
    expect(frame.getAttribute('allow')).toContain('encrypted-media');
    expect(calls).toContain('/bff/tenant/items/b1/playback');
    await expectNoA11yViolations(container);
  });

  it('explains the wait while the video is still processing', async () => {
    const fetch = vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json(course(bunny('PROCESSING'))));
    render(<MaterialViewer courseId="c1" />);
    await userEvent.click(await screen.findByRole('button', { name: /Clase Bunny/ }));
    expect(await screen.findByText(/El vídeo se está procesando/)).toBeInTheDocument();
    expect(fetch.mock.calls.some(([u]) => String(u).endsWith('/playback'))).toBe(false);
  });
});
```

En `content-video.test.tsx` (Task 23) añade dentro del `describe`:

```tsx
  it('lets the teacher preview a ready video before publishing it', async () => {
    const calls: Call[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
      const url = String(input);
      calls.push({ url, method: init?.method ?? 'GET' });
      if (url.endsWith('/playback')) return Response.json({ embedUrl: 'https://player.mediadelivery.net/embed/12345/g-1?token=t&expires=9', expiresAt: new Date(Date.now() + 900_000).toISOString() });
      if (url.endsWith('/material/quota')) return Response.json(quota);
      return Response.json({ courseId: 'c1', canEdit: true, sections: [section([bunnyItem('v4', 'READY')])] });
    });
    render(<ContentEditor courseId="c1" />);
    await userEvent.click(await screen.findByRole('button', { name: 'Acciones de «Clase 1»' }));
    await userEvent.click(await screen.findByRole('menuitem', { name: 'Ver vídeo' }));
    const dialog = await screen.findByRole('dialog', { name: 'Vista previa: Clase 1' });
    expect(await within(dialog).findByTitle('Vídeo: Clase 1')).toHaveAttribute('src', expect.stringContaining('player.mediadelivery.net'));
    expect(calls.some((c) => c.url === '/bff/tenant/items/v4/playback')).toBe(true);
  });
```

- [ ] **Step 2: Ejecutarlos y ver que fallan**

Run: `cd frontend && pnpm vitest run "src/app/tenant/(app)/courses/[id]/content"`
Expected: FAIL — `Unable to find an element with the title: Vídeo: Clase Bunny` y `Unable to find role="menuitem" and name "Ver vídeo"`.

- [ ] **Step 3: Implementación mínima**

`bunny-player.tsx`:

```tsx
'use client';
import { useTranslations } from 'next-intl';
import { Alert, Skeleton, VideoFrame } from '@/components/ui';
import type { VideoStatus } from '@/lib/api/types';
import { isPlaybackFresh, usePlayback } from '@/lib/material/playback';

/** Reproductor de Bunny: solo pide la URL firmada si el vídeo está listo y nunca monta el iframe con una URL a punto de caducar. */
export function BunnyPlayer({ itemId, title, status }: { itemId: string; title: string; status: VideoStatus }) {
  const t = useTranslations('material');
  const ready = status === 'READY';
  const { data, isError } = usePlayback(itemId, ready);
  if (status === 'FAILED') return <Alert tone="danger">{t('videoFailedBody')}</Alert>;
  if (!ready) return <Alert tone="info">{t('videoProcessing')}</Alert>;
  if (isError) return <Alert tone="danger">{t('videoPlaybackError')}</Alert>;
  if (!data || !isPlaybackFresh(data)) return <Skeleton variant="rect" className="aspect-video w-full rounded-xl" />;
  return <VideoFrame src={data.embedUrl} title={t('videoTitle', { title })} />;
}
```

`video-preview-dialog.tsx`:

```tsx
'use client';
import { useTranslations } from 'next-intl';
import { Dialog, DialogContent } from '@/components/ui';
import { BunnyPlayer } from './bunny-player';

/** Vista previa del docente (también de borradores): el backend firma para quien tiene course:update. */
export function VideoPreviewDialog({ itemId, title, open, onOpenChange }: { itemId: string; title: string; open: boolean; onOpenChange: (open: boolean) => void }) {
  const t = useTranslations('material');
  const tc = useTranslations('common');
  return (
    <Dialog open={open} onOpenChange={onOpenChange}>
      <DialogContent size="lg" title={t('previewVideoTitle', { title })} closeLabel={tc('close')}>
        {open ? <BunnyPlayer itemId={itemId} title={title} status="READY" /> : null}
      </DialogContent>
    </Dialog>
  );
}
```

`item-viewer.tsx` — en `ItemBody`, sustituye la rama `if (item.video?.embedUrl) { … }` por (imports `VideoFrame` de `@/components/ui` y `BunnyPlayer` de `./bunny-player`):

```tsx
  if (item.video?.provider === 'BUNNY') return <BunnyPlayer itemId={item.id} title={item.title} status={item.video.status} />;
  if (item.video?.embedUrl) return <VideoFrame src={item.video.embedUrl} title={t('videoTitle', { title: item.title })} />;
```

`item-row.tsx` (Task 23) — imports `CirclePlay` (lucide) y `VideoPreviewDialog` de `./video-preview-dialog`; estado `const [preview, setPreview] = useState(false);`; dentro de `PublicationMenu`, como primer hijo:

```tsx
          {bunny?.status === 'READY' ? (
            <DropdownMenuItem onSelect={() => setPreview(true)}><CirclePlay {...ICON} />{t('previewVideo')}</DropdownMenuItem>
          ) : null}
```

y tras el `AlertDialog`:

```tsx
        {bunny?.status === 'READY' ? <VideoPreviewDialog itemId={item.id} title={item.title} open={preview} onOpenChange={setPreview} /> : null}
```

- [ ] **Step 4: Ejecutar y ver que pasa**

Run: `cd frontend && pnpm vitest run "src/app/tenant/(app)/courses/[id]" && pnpm lint && pnpm typecheck`
Expected: PASS (el test de YouTube del Plan 1 sigue viendo `iframe[src="https://www.youtube-nocookie.com/embed/…"]` con el mismo `title`).

- [ ] **Step 5: Commit**

```bash
git add "frontend/src/app/tenant/(app)/courses/[id]/content"
git commit -m "feat(frontend): reproductor de Bunny con URL firmada en el visor y vista previa para el docente

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 25: Portal superadmin — pantalla «Vídeo (Bunny Stream)»

**Files:**
- Create: `frontend/src/app/platform/console/settings/bunny/{page,lazy-bunny-form,bunny-form}.tsx`
- Create: `frontend/src/app/platform/console/settings/bunny/bunny-form.test.tsx`
- Modify: `frontend/src/components/app/platform-shell.tsx` (import `Clapperboard`; entrada de menú tras la de almacenamiento, l. 35)
- Modify: `frontend/src/app/platform/console/audit/audit-table.tsx` (l. 8, `KNOWN`)
- Modify: `frontend/messages/es.json`, `frontend/messages/en.json` (`nav.bunny`, `platformAudit.actions.bunnyTest`, espacio `platformBunny`)

**Interfaces:**
- Consumes: `GET|PUT /api/platform/settings/bunny`, `POST /api/platform/settings/bunny/test` (Task 7); `BunnySettings`, `BunnyTestResult`, `SettingView` (Task 19); `CopyField` (Task 22); `useApiForm` (`components/forms/use-api-form`), `requireSession`, `serverApi`, `PageHeader`.
- Produces: ruta `/console/settings/bunny`; `BunnyForm({ initial })`; `LazyBunnyForm`; claves `nav.bunny`, `platformAudit.actions.bunnyTest`, espacio `platformBunny`.

- [ ] **Step 1: Escribir el test que falla**

`bunny-form.test.tsx`:

```tsx
import type { BunnySettings } from '@/lib/api/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, waitFor } from '@/test/render';
import { BunnyForm } from './bunny-form';

const refresh = vi.fn();
vi.mock('next/navigation', () => ({ useRouter: () => ({ refresh, push: vi.fn(), replace: vi.fn() }) }));

const initial: BunnySettings = {
  configured: true, webhookUrl: 'https://api.aulasvirtuales.cloud/api/webhooks/bunny-stream', cdnOrigin: 'https://vz-test.b-cdn.net',
  playbackReady: true, webhookReady: false,
  fields: [
    { key: 'media.bunny.library_id', secret: false, set: true, value: '12345', last4: null },
    { key: 'media.bunny.api_key', secret: true, set: true, value: null, last4: '0000' },
    { key: 'media.bunny.token_key', secret: true, set: true, value: null, last4: '1111' },
    { key: 'media.bunny.readonly_key', secret: true, set: false, value: null, last4: null },
    { key: 'media.bunny.cdn_host', secret: false, set: true, value: 'vz-test.b-cdn.net', last4: null },
  ],
};

describe('BunnyForm', () => {
  beforeEach(() => { vi.restoreAllMocks(); refresh.mockClear(); });

  it('masks saved secrets, shows the webhook URL and the two manual steps', async () => {
    const { container } = render(<BunnyForm initial={initial} />);
    expect(screen.getByLabelText(/^Clave API/)).toHaveAttribute('placeholder', '••••0000');
    expect(screen.getByLabelText(/^Clave API/)).toHaveValue('');
    expect(screen.getByLabelText(/^Clave de solo lectura/)).toHaveAttribute('placeholder', '');
    expect(screen.getByRole('group', { name: 'URL del webhook' })).toHaveTextContent('https://api.aulasvirtuales.cloud/api/webhooks/bunny-stream');
    expect(screen.getByRole('group', { name: 'MEDIA_CDN_ORIGINS' })).toHaveTextContent('https://vz-test.b-cdn.net');
    const steps = screen.getByRole('list', { name: 'Dos pasos manuales en Bunny' });
    expect(steps).toHaveTextContent(/Embed view token authentication/);
    expect(steps).toHaveTextContent(/Webhook/);
    expect(screen.getByText('Clave de token guardada')).toBeInTheDocument();
    expect(screen.getByText('Falta la clave de solo lectura')).toBeInTheDocument();
    await expectNoA11yViolations(container);
  });

  it('saves the plain fields and only the secrets the administrator types', async () => {
    const bodies: Record<string, unknown>[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (_u, init) => { bodies.push(JSON.parse(String(init?.body))); return Response.json(initial); });
    render(<BunnyForm initial={initial} />);
    await userEvent.type(screen.getByLabelText(/^Clave de solo lectura/), 'readonly-key-12345');
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(bodies).toHaveLength(1));
    expect(bodies[0]).toEqual({ libraryId: '12345', cdnHost: 'vz-test.b-cdn.net', readonlyKey: 'readonly-key-12345' });
    await waitFor(() => expect(refresh).toHaveBeenCalled());
    expect(screen.getByLabelText(/^Clave de solo lectura/)).toHaveValue('');
  });

  it('tests the connection with the proposed values', async () => {
    const calls: { url: string; body: unknown }[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (u, init) => {
      calls.push({ url: String(u), body: JSON.parse(String(init?.body)) });
      return Response.json({ ok: false, step: 'collections', message: 'Bunny rechazó la clave API para esta biblioteca (HTTP 401)', elapsedMs: 80 });
    });
    render(<BunnyForm initial={initial} />);
    await userEvent.type(screen.getByLabelText(/^Clave API/), 'otra-clave-123456');
    await userEvent.click(screen.getByRole('button', { name: 'Probar conexión' }));
    expect(await screen.findByText(/Bunny rechazó la clave API/)).toBeInTheDocument();
    expect(calls[0]).toEqual({ url: '/bff/platform/settings/bunny/test', body: { libraryId: '12345', cdnHost: 'vz-test.b-cdn.net', apiKey: 'otra-clave-123456' } });
  });

  it('says clearly when Bunny is not configured yet', () => {
    render(<BunnyForm initial={{ ...initial, configured: false }} />);
    expect(screen.getByText(/Bunny Stream no está configurado/)).toBeInTheDocument();
  });
});
```

- [ ] **Step 2: Ejecutarlo y ver que falla**

Run: `cd frontend && pnpm vitest run src/app/platform/console/settings/bunny`
Expected: FAIL — `Failed to resolve import "./bunny-form"`.

- [ ] **Step 3: Implementación mínima**

`bunny-form.tsx`:

```tsx
'use client';
import { useTranslations } from 'next-intl';
import { useRouter } from 'next/navigation';
import { useState } from 'react';
import * as z from 'zod/mini';
import { Alert, Badge, Button, Card, CardContent, CardDescription, CardHeader, CardTitle, CopyField, Field, Input, useToast } from '@/components/ui';
import { useApiForm } from '@/components/forms/use-api-form';
import { api } from '@/lib/api/client';
import type { BunnySettings, BunnyTestResult, SettingView } from '@/lib/api/types';

const schema = z.object({
  libraryId: z.string().check(z.trim(), z.maxLength(12)),
  cdnHost: z.string().check(z.trim(), z.maxLength(253)),
  apiKey: z.string().check(z.trim(), z.maxLength(256)),
  tokenKey: z.string().check(z.trim(), z.maxLength(256)),
  readonlyKey: z.string().check(z.trim(), z.maxLength(256)),
});
type Values = z.output<typeof schema>;
type SecretName = 'apiKey' | 'tokenKey' | 'readonlyKey';

/** Los no secretos se envían siempre (en blanco = borrar); los secretos solo si se escribieron (en blanco = conservar). */
function toBody(v: Values): Record<string, string> {
  const body: Record<string, string> = { libraryId: v.libraryId, cdnHost: v.cdnHost };
  if (v.apiKey) body.apiKey = v.apiKey;
  if (v.tokenKey) body.tokenKey = v.tokenKey;
  if (v.readonlyKey) body.readonlyKey = v.readonlyKey;
  return body;
}

const field = (fields: SettingView[], key: string) => fields.find((f) => f.key === key);

/** Pantalla «Vídeo (Bunny Stream)» (spec §6): ajustes cifrados, prueba de conexión, URL del webhook y los dos pasos manuales. */
export function BunnyForm({ initial }: { initial: BunnySettings }) {
  const t = useTranslations('platformBunny');
  const te = useTranslations('errors');
  const { toast } = useToast();
  const router = useRouter();
  const [result, setResult] = useState<BunnyTestResult | null>(null);
  const [testing, setTesting] = useState(false);

  const { form, onSubmit, formError, pending } = useApiForm({
    schema, fallbackError: te('network'),
    defaultValues: {
      libraryId: field(initial.fields, 'media.bunny.library_id')?.value ?? '', cdnHost: field(initial.fields, 'media.bunny.cdn_host')?.value ?? '',
      apiKey: '', tokenKey: '', readonlyKey: '',
    },
    mutate: (v) => api.put<BunnySettings>('platform/settings/bunny', toBody(v)),
    onSuccess: () => {
      form.resetField('apiKey'); form.resetField('tokenKey'); form.resetField('readonlyKey');
      toast({ title: t('saved'), tone: 'success' });
      setResult(null);
      router.refresh();
    },
  });
  const { register, formState: { errors } } = form;

  const runTest = async () => {
    setTesting(true);
    setResult(null);
    try {
      setResult(await api.post<BunnyTestResult>('platform/settings/bunny/test', toBody(form.getValues())));
    } catch (e) {
      toast({ title: e instanceof Error ? e.message : te('network'), tone: 'danger' });
    } finally {
      setTesting(false);
    }
  };

  const secret = (name: SecretName, key: string) => {
    const f = field(initial.fields, key);
    return (
      <Field htmlFor={name} label={t(name)} help={f?.set ? t('secretKeep') : t('secretMissing')} error={errors[name]?.message}>
        <Input id={name} type="password" autoComplete="new-password" placeholder={f?.set ? `••••${f.last4 ?? ''}` : ''} {...register(name)} />
      </Field>
    );
  };

  return (
    <div className="grid max-w-2xl gap-9">
      {!initial.configured ? <Alert tone="warning">{t('notConfigured')}</Alert> : null}
      <form onSubmit={onSubmit} noValidate className="grid gap-7">
        {formError ? <Alert tone="danger">{formError}</Alert> : null}
        <Field htmlFor="libraryId" label={t('libraryId')} help={t('libraryIdHelp')} error={errors.libraryId?.message}>
          <Input id="libraryId" inputMode="numeric" autoComplete="off" {...register('libraryId')} />
        </Field>
        {secret('apiKey', 'media.bunny.api_key')}
        {secret('tokenKey', 'media.bunny.token_key')}
        {secret('readonlyKey', 'media.bunny.readonly_key')}
        <Field htmlFor="cdnHost" label={t('cdnHost')} help={t('cdnHostHelp')} error={errors.cdnHost?.message}>
          <Input id="cdnHost" autoComplete="off" {...register('cdnHost')} />
        </Field>
        <div className="flex flex-wrap items-center gap-4">
          <Button type="submit" loading={pending}>{t('save')}</Button>
          <Button type="button" variant="secondary" loading={testing} onClick={runTest}>{t('test')}</Button>
        </div>
        {result ? (
          <Alert tone={result.ok ? 'success' : 'danger'}>
            {result.ok ? t('testOk', { ms: result.elapsedMs, message: result.message }) : t('testFailed', { step: result.step, message: result.message })}
          </Alert>
        ) : null}
      </form>

      <Card>
        <CardHeader><CardTitle>{t('webhookTitle')}</CardTitle><CardDescription>{t('webhookBody')}</CardDescription></CardHeader>
        <CardContent><CopyField label={t('webhookLabel')} value={initial.webhookUrl} copyLabel={t('copy')} copiedLabel={t('copied')} /></CardContent>
      </Card>

      <Card>
        <CardHeader><CardTitle id="bunny-steps-title">{t('stepsTitle')}</CardTitle><CardDescription>{t('stepsBody')}</CardDescription></CardHeader>
        <CardContent>
          <ol aria-labelledby="bunny-steps-title" className="grid list-decimal gap-6 pl-6 text-sm text-fg-primary">
            <li className="grid gap-2">
              <span>{t('step1')}</span>
              <span><Badge tone={initial.playbackReady ? 'success' : 'neutral'}>{t(initial.playbackReady ? 'step1Ready' : 'step1Pending')}</Badge></span>
            </li>
            <li className="grid gap-2">
              <span>{t('step2')}</span>
              <span><Badge tone={initial.webhookReady ? 'success' : 'neutral'}>{t(initial.webhookReady ? 'step2Ready' : 'step2Pending')}</Badge></span>
            </li>
          </ol>
        </CardContent>
      </Card>

      <Card>
        <CardHeader><CardTitle>{t('workerTitle')}</CardTitle><CardDescription>{t('workerBody')}</CardDescription></CardHeader>
        <CardContent>
          {initial.cdnOrigin
            ? <CopyField label="MEDIA_CDN_ORIGINS" value={initial.cdnOrigin} copyLabel={t('copy')} copiedLabel={t('copied')} />
            : <p className="text-sm text-fg-muted">{t('workerEmpty')}</p>}
        </CardContent>
      </Card>

      <Card>
        <CardHeader><CardTitle>{t('checkTitle')}</CardTitle><CardDescription>{t('checkBody')}</CardDescription></CardHeader>
      </Card>
    </div>
  );
}
```

`lazy-bunny-form.tsx`:

```tsx
'use client';
import dynamic from 'next/dynamic';
import { Skeleton } from '@/components/ui/skeleton';

/** react-hook-form + zod en un chunk aparte (mismo criterio que lazy-storage-form). */
export const LazyBunnyForm = dynamic(() => import('./bunny-form').then((m) => m.BunnyForm), {
  loading: () => (
    <div className="grid max-w-2xl gap-7" aria-hidden>
      <Skeleton variant="text" className="w-1/3" /><Skeleton variant="rect" className="h-control" /><Skeleton variant="rect" className="h-control" />
    </div>
  ),
});
```

`page.tsx`:

```tsx
import { getTranslations } from 'next-intl/server';
import { PageHeader } from '@/components/app/page-header';
import type { BunnySettings } from '@/lib/api/types';
import { requireSession, serverApi } from '@/lib/auth/server';
import { LazyBunnyForm } from './lazy-bunny-form';

export default async function BunnySettingsPage() {
  const t = await getTranslations('platformBunny');
  const { access } = await requireSession('/console/settings/bunny');
  const settings = await serverApi<BunnySettings>('/api/platform/settings/bunny', access);
  return (
    <>
      <PageHeader title={t('title')} description={t('description')} />
      <LazyBunnyForm initial={settings} />
    </>
  );
}
```

`platform-shell.tsx`: añade `Clapperboard` al import de `lucide-react` y, tras la entrada de almacenamiento:

```tsx
      { href: '/console/settings/bunny', label: t('bunny'), icon: Clapperboard },
```

`audit-table.tsx` l. 8: `const KNOWN = new Set(['settingUpdate', 'settingClear', 'storageTest', 'storagePrepareBucket', 'bunnyTest']);`

Textos — `es.json`: en `nav` `"bunny": "Vídeo (Bunny)"`; en `platformAudit.actions` `"bunnyTest": "Prueba de Bunny Stream"`; y el espacio:

```json
"platformBunny": {
  "title": "Vídeo (Bunny Stream)",
  "description": "Biblioteca de vídeo de la plataforma. Los cambios se aplican en menos de un minuto, sin reiniciar; las claves se guardan cifradas.",
  "notConfigured": "Bunny Stream no está configurado: los docentes siguen usando archivos, enlaces y YouTube, y ven un aviso al intentar subir un vídeo.",
  "libraryId": "Id de la biblioteca",
  "libraryIdHelp": "Stream → tu biblioteca → API → «Video Library ID».",
  "apiKey": "Clave API",
  "tokenKey": "Clave de autenticación por token",
  "readonlyKey": "Clave de solo lectura (webhook)",
  "cdnHost": "Host del CDN",
  "cdnHostHelp": "Stream → tu biblioteca → API → «CDN Hostname», por ejemplo vz-1234abcd-567.b-cdn.net (sin https://).",
  "secretKeep": "Guardada. Déjala en blanco para conservarla o escribe una nueva para reemplazarla.",
  "secretMissing": "Aún no hay un valor guardado.",
  "save": "Guardar",
  "saved": "Bunny Stream guardado",
  "test": "Probar conexión",
  "testOk": "Conexión correcta ({ms} ms): {message}",
  "testFailed": "Falló en el paso «{step}»: {message}",
  "webhookTitle": "Webhook",
  "webhookBody": "Bunny avisa aquí cuando un vídeo cambia de estado. Pégala en el paso 2.",
  "webhookLabel": "URL del webhook",
  "copy": "Copiar",
  "copied": "Copiado",
  "stepsTitle": "Dos pasos manuales en Bunny",
  "stepsBody": "Bunny no permite configurarlos por API: hazlos una vez en su panel.",
  "step1": "En tu biblioteca → Security, activa «Embed view token authentication» y copia la «Token authentication key» en «Clave de autenticación por token».",
  "step1Ready": "Clave de token guardada",
  "step1Pending": "Falta la clave de token",
  "step2": "En tu biblioteca → API → Webhook, pega la URL del webhook y guarda. Copia también la «Read-only API key» en «Clave de solo lectura».",
  "step2Ready": "Clave de solo lectura guardada",
  "step2Pending": "Falta la clave de solo lectura",
  "workerTitle": "Configuración del Worker público",
  "workerBody": "Para que se vean las miniaturas de los vídeos, asigna este valor a la variable MEDIA_CDN_ORIGINS del Worker y vuelve a desplegarlo una vez.",
  "workerEmpty": "Configura el host del CDN para obtener el valor.",
  "checkTitle": "Comprobar la primera reproducción",
  "checkBody": "La clave de token no se puede validar desde aquí. Sube un vídeo corto en un curso de prueba, espera a que esté «Listo» y ábrelo: si el reproductor muestra un error 403, la clave de token o el paso 1 no son correctos."
}
```

`en.json`: en `nav` `"bunny": "Video (Bunny)"`; en `platformAudit.actions` `"bunnyTest": "Bunny Stream test"`; y:

```json
"platformBunny": {
  "title": "Video (Bunny Stream)",
  "description": "The platform's video library. Changes apply in under a minute without restarting; keys are stored encrypted.",
  "notConfigured": "Bunny Stream is not configured: teachers keep using files, links and YouTube, and see a notice when they try to upload a video.",
  "libraryId": "Library ID",
  "libraryIdHelp": "Stream → your library → API → “Video Library ID”.",
  "apiKey": "API key",
  "tokenKey": "Token authentication key",
  "readonlyKey": "Read-only key (webhook)",
  "cdnHost": "CDN host",
  "cdnHostHelp": "Stream → your library → API → “CDN Hostname”, for example vz-1234abcd-567.b-cdn.net (without https://).",
  "secretKeep": "Saved. Leave it blank to keep it or type a new one to replace it.",
  "secretMissing": "No value saved yet.",
  "save": "Save",
  "saved": "Bunny Stream saved",
  "test": "Test connection",
  "testOk": "Connection OK ({ms} ms): {message}",
  "testFailed": "Failed at step “{step}”: {message}",
  "webhookTitle": "Webhook",
  "webhookBody": "Bunny notifies this URL when a video changes state. Paste it in step 2.",
  "webhookLabel": "Webhook URL",
  "copy": "Copy",
  "copied": "Copied",
  "stepsTitle": "Two manual steps in Bunny",
  "stepsBody": "Bunny does not allow configuring them through its API: do them once in its dashboard.",
  "step1": "In your library → Security, enable “Embed view token authentication” and copy the “Token authentication key” into “Token authentication key”.",
  "step1Ready": "Token key saved",
  "step1Pending": "Token key missing",
  "step2": "In your library → API → Webhook, paste the webhook URL and save. Also copy the “Read-only API key” into “Read-only key”.",
  "step2Ready": "Read-only key saved",
  "step2Pending": "Read-only key missing",
  "workerTitle": "Public Worker configuration",
  "workerBody": "To show video thumbnails, set the Worker's MEDIA_CDN_ORIGINS variable to this value and redeploy it once.",
  "workerEmpty": "Set the CDN host to get the value.",
  "checkTitle": "Check the first playback",
  "checkBody": "The token key cannot be validated from here. Upload a short video to a test course, wait until it is “Ready” and open it: if the player shows a 403 error, the token key or step 1 is wrong."
}
```

- [ ] **Step 4: Ejecutar y ver que pasa**

Run: `cd frontend && pnpm vitest run src/app/platform src/lib/i18n src/components/app && pnpm lint && pnpm typecheck`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add frontend/src/app/platform/console/settings/bunny frontend/src/components/app/platform-shell.tsx \
  frontend/src/app/platform/console/audit/audit-table.tsx frontend/messages/es.json frontend/messages/en.json
git commit -m "feat(frontend): pantalla de Bunny Stream en el portal con webhook, pasos manuales y prueba de conexión

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 26: Portal superadmin — cuotas de vídeo por defecto y por institución

**Files:**
- Modify: `frontend/src/lib/api/types.ts` (`QuotaDefaultsDto`, `TenantQuotaDto` del Plan 1)
- Modify: `frontend/src/app/platform/console/settings/material/quota-defaults-form.tsx` (Plan 1, Task 24: archivo completo)
- Modify: `frontend/src/app/platform/console/settings/material/quota-defaults-form.test.tsx` (Plan 1)
- Modify: `frontend/src/app/platform/console/tenants/[id]/tenant-quota-card.tsx` (Plan 1, Task 24: archivo completo)
- Modify: `frontend/src/app/platform/console/tenants/[id]/tenant-quota-card.test.tsx` (Plan 1)
- Modify: `frontend/messages/es.json`, `frontend/messages/en.json` (espacio `platformQuota`)

**Interfaces:**
- Consumes: `GET|PUT /api/platform/material/quota-defaults`, `GET|PUT /api/platform/tenants/{tenantId}/quota` con los campos de vídeo (Task 16); `bytesToMb`, `mbToBytes`, `parseMb` (Plan 1); `QuotaBar`.
- Produces: `QuotaDefaultsDto { fileBytesLimit; maxFileBytes; videoBytesLimit; maxVideoBytes }`; `TenantQuotaDto` + `videoBytesLimit: number | null; maxVideoBytes: number | null; effectiveVideoBytesLimit; effectiveMaxVideoBytes; videoBytesUsed`; formularios con los cuatro límites; tarjeta de la institución con dos barras de uso.

- [ ] **Step 1: Actualizar los tests (fallan)**

`quota-defaults-form.test.tsx` — sustituye el test por:

```tsx
  it('edits the four defaults in MiB and sends bytes', async () => {
    const calls: { url: string; body: unknown }[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
      calls.push({ url: String(input), body: init?.body ? JSON.parse(String(init.body)) : undefined });
      return Response.json({ fileBytesLimit: 1_073_741_824, maxFileBytes: 209_715_200, videoBytesLimit: 107_374_182_400, maxVideoBytes: 5_368_709_120 });
    });
    const { container } = render(<QuotaDefaultsForm initial={{ fileBytesLimit: 5_368_709_120, maxFileBytes: 209_715_200, videoBytesLimit: 53_687_091_200, maxVideoBytes: 5_368_709_120 }} />);
    const limit = screen.getByRole('textbox', { name: /Espacio total de archivos/ });
    const video = screen.getByRole('textbox', { name: /Espacio total de vídeo/ });
    expect(limit).toHaveValue('5120');
    expect(video).toHaveValue('51200');
    await expectNoA11yViolations(container);
    await userEvent.clear(video);
    await userEvent.type(video, '0');
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    expect(screen.getByText('Escribe un número entero mayor que cero.')).toBeInTheDocument();
    await userEvent.clear(limit);
    await userEvent.type(limit, '1024');
    await userEvent.clear(video);
    await userEvent.type(video, '102400');
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(calls).toContainEqual({ url: '/bff/platform/material/quota-defaults',
      body: { fileBytesLimit: 1_073_741_824, maxFileBytes: 209_715_200, videoBytesLimit: 107_374_182_400, maxVideoBytes: 5_368_709_120 } }));
  });
```

`tenant-quota-card.test.tsx` — `initial` y el test pasan a:

```tsx
const initial = { tenantId: 't1', fileBytesLimit: null, maxFileBytes: null, effectiveFileBytesLimit: 5_368_709_120, effectiveMaxFileBytes: 209_715_200, fileBytesUsed: 1_073_741_824,
  videoBytesLimit: null, maxVideoBytes: null, effectiveVideoBytesLimit: 53_687_091_200, effectiveMaxVideoBytes: 5_368_709_120, videoBytesUsed: 10_737_418_240 };

describe('TenantQuotaCard', () => {
  beforeEach(() => vi.restoreAllMocks());

  it('shows file and video usage and saves overrides, empty meaning the default', async () => {
    const calls: { url: string; body: unknown }[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
      calls.push({ url: String(input), body: init?.body ? JSON.parse(String(init.body)) : undefined });
      return Response.json({ ...initial, videoBytesLimit: 21_474_836_480, effectiveVideoBytesLimit: 21_474_836_480 });
    });
    const { container } = render(<TenantQuotaCard tenantId="t1" initial={initial} />);
    expect(screen.getByRole('meter', { name: 'Espacio de archivos en uso' })).toHaveAttribute('aria-valuetext', '1.00 GB de 5.00 GB');
    expect(screen.getByRole('meter', { name: 'Espacio de vídeo en uso' })).toHaveAttribute('aria-valuetext', '10.0 GB de 50.0 GB');
    await expectNoA11yViolations(container);
    await userEvent.type(screen.getByRole('textbox', { name: /Espacio total de vídeo/ }), '20480');
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(calls).toContainEqual({ url: '/bff/platform/tenants/t1/quota',
      body: { fileBytesLimit: null, maxFileBytes: null, videoBytesLimit: 21_474_836_480, maxVideoBytes: null } }));
    expect(await screen.findByRole('meter', { name: 'Espacio de vídeo en uso' })).toHaveAttribute('aria-valuetext', '10.0 GB de 20.0 GB');
  });
});
```

(Los textos `aria-valuetext` usan `formatBytes` del repo: si su formato para 10 GiB o 50 GiB difiere de «10.0 GB»/«50.0 GB», copia en el test exactamente lo que devuelve `formatBytes(10_737_418_240)` y `formatBytes(53_687_091_200)`.)

- [ ] **Step 2: Ejecutarlos y ver que fallan**

Run: `cd frontend && pnpm vitest run src/app/platform/console`
Expected: FAIL — `Unable to find role="textbox" and name /Espacio total de vídeo/` (y error de tipos de `initial` en `pnpm typecheck`).

- [ ] **Step 3: Implementación mínima**

`types.ts`:

```ts
export interface QuotaDefaultsDto { fileBytesLimit: number; maxFileBytes: number; videoBytesLimit: number; maxVideoBytes: number }
export interface TenantQuotaDto {
  tenantId: string; fileBytesLimit: number | null; maxFileBytes: number | null; effectiveFileBytesLimit: number; effectiveMaxFileBytes: number; fileBytesUsed: number;
  videoBytesLimit: number | null; maxVideoBytes: number | null; effectiveVideoBytesLimit: number; effectiveMaxVideoBytes: number; videoBytesUsed: number;
}
```

`quota-defaults-form.tsx` completo:

```tsx
'use client';
import { useTranslations } from 'next-intl';
import { useRouter } from 'next/navigation';
import { useState, type FormEvent } from 'react';
import { Alert, Button, Card, CardContent, CardDescription, CardHeader, CardTitle, Field, Input, useToast } from '@/components/ui';
import { api } from '@/lib/api/client';
import { isApiError } from '@/lib/api/problem';
import type { QuotaDefaultsDto } from '@/lib/api/types';
import { bytesToMb, mbToBytes, parseMb } from '@/lib/material/units';

type Key = keyof QuotaDefaultsDto;
const KEYS: Key[] = ['fileBytesLimit', 'maxFileBytes', 'videoBytesLimit', 'maxVideoBytes'];

export function QuotaDefaultsForm({ initial }: { initial: QuotaDefaultsDto }) {
  const t = useTranslations('platformQuota');
  const tc = useTranslations('common');
  const te = useTranslations('errors');
  const { toast } = useToast();
  const router = useRouter();
  const [values, setValues] = useState<Record<Key, string>>(() =>
    Object.fromEntries(KEYS.map((k) => [k, String(bytesToMb(initial[k]))])) as Record<Key, string>);
  const [errors, setErrors] = useState<Partial<Record<Key, string>>>({});
  const [formError, setFormError] = useState<string | null>(null);
  const [pending, setPending] = useState(false);

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    const parsed = Object.fromEntries(KEYS.map((k) => [k, parseMb(values[k])])) as Record<Key, number | null>;
    setErrors(Object.fromEntries(KEYS.filter((k) => parsed[k] === null).map((k) => [k, t('invalid')])));
    if (KEYS.some((k) => parsed[k] === null)) return;
    setPending(true);
    setFormError(null);
    try {
      await api.put<QuotaDefaultsDto>('platform/material/quota-defaults',
        Object.fromEntries(KEYS.map((k) => [k, mbToBytes(parsed[k]!)])) as unknown as QuotaDefaultsDto);
      toast({ title: t('saved'), tone: 'success' });
      router.refresh();
    } catch (err) {
      setFormError(isApiError(err) && err.message ? err.message : te('generic'));
    } finally {
      setPending(false);
    }
  };

  return (
    <Card>
      <CardHeader><CardTitle>{t('defaultsTitle')}</CardTitle><CardDescription>{t('defaultsBody')}</CardDescription></CardHeader>
      <CardContent>
        <form onSubmit={submit} noValidate className="grid max-w-md gap-7">
          {formError ? <Alert tone="danger">{formError}</Alert> : null}
          {KEYS.map((k) => (
            <Field key={k} htmlFor={`qd-${k}`} label={t(k)} error={errors[k]} required requiredLabel={tc('required')}>
              <Input id={`qd-${k}`} inputMode="numeric" value={values[k]} onChange={(e) => setValues((v) => ({ ...v, [k]: e.target.value }))} invalid={Boolean(errors[k])} />
            </Field>
          ))}
          <div><Button type="submit" loading={pending}>{tc('save')}</Button></div>
        </form>
      </CardContent>
    </Card>
  );
}
```

`tenant-quota-card.tsx` completo:

```tsx
'use client';
import { useTranslations } from 'next-intl';
import { useState, type FormEvent } from 'react';
import { Alert, Button, Card, CardContent, CardDescription, CardHeader, CardTitle, Field, Input, QuotaBar, useToast } from '@/components/ui';
import { api } from '@/lib/api/client';
import { isApiError } from '@/lib/api/problem';
import type { TenantQuotaDto } from '@/lib/api/types';
import { bytesToMb, mbToBytes, parseMb } from '@/lib/material/units';
import { formatBytes } from '@/lib/utils/datetime';

type Key = 'fileBytesLimit' | 'maxFileBytes' | 'videoBytesLimit' | 'maxVideoBytes';
const KEYS: Key[] = ['fileBytesLimit', 'maxFileBytes', 'videoBytesLimit', 'maxVideoBytes'];
const EFFECTIVE: Record<Key, keyof TenantQuotaDto> = {
  fileBytesLimit: 'effectiveFileBytesLimit', maxFileBytes: 'effectiveMaxFileBytes', videoBytesLimit: 'effectiveVideoBytesLimit', maxVideoBytes: 'effectiveMaxVideoBytes',
};
const toField = (n: number | null) => (n == null ? '' : String(bytesToMb(n)));

export function TenantQuotaCard({ tenantId, initial }: { tenantId: string; initial: TenantQuotaDto }) {
  const t = useTranslations('platformQuota');
  const tc = useTranslations('common');
  const te = useTranslations('errors');
  const { toast } = useToast();
  const [quota, setQuota] = useState(initial);
  const [values, setValues] = useState<Record<Key, string>>(() => Object.fromEntries(KEYS.map((k) => [k, toField(initial[k])])) as Record<Key, string>);
  const [errors, setErrors] = useState<Partial<Record<Key, string>>>({});
  const [formError, setFormError] = useState<string | null>(null);
  const [pending, setPending] = useState(false);

  /** Vacío = valor por defecto (null); si no, MiB enteros positivos (undefined = no válido). */
  const read = (raw: string): number | null | undefined => (raw.trim() === '' ? null : parseMb(raw) ?? undefined);

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    const parsed = Object.fromEntries(KEYS.map((k) => [k, read(values[k])])) as Record<Key, number | null | undefined>;
    setErrors(Object.fromEntries(KEYS.filter((k) => parsed[k] === undefined).map((k) => [k, t('invalid')])));
    if (KEYS.some((k) => parsed[k] === undefined)) return;
    setPending(true);
    setFormError(null);
    try {
      const body = Object.fromEntries(KEYS.map((k) => [k, parsed[k] === null ? null : mbToBytes(parsed[k]!)]));
      setQuota(await api.put<TenantQuotaDto>(`platform/tenants/${encodeURIComponent(tenantId)}/quota`, body));
      toast({ title: t('saved'), tone: 'success' });
    } catch (err) {
      setFormError(isApiError(err) && err.message ? err.message : te('generic'));
    } finally {
      setPending(false);
    }
  };

  return (
    <Card>
      <CardHeader><CardTitle>{t('tenantTitle')}</CardTitle><CardDescription>{t('tenantBody')}</CardDescription></CardHeader>
      <CardContent className="grid gap-7">
        <QuotaBar label={t('usage')} value={quota.fileBytesUsed} max={quota.effectiveFileBytesLimit}
          valueText={t('usageValue', { used: formatBytes(quota.fileBytesUsed), limit: formatBytes(quota.effectiveFileBytesLimit) })} />
        <QuotaBar label={t('videoUsage')} value={quota.videoBytesUsed} max={quota.effectiveVideoBytesLimit}
          valueText={t('usageValue', { used: formatBytes(quota.videoBytesUsed), limit: formatBytes(quota.effectiveVideoBytesLimit) })} />
        <form onSubmit={submit} noValidate className="grid max-w-md gap-7">
          {formError ? <Alert tone="danger">{formError}</Alert> : null}
          {KEYS.map((k) => (
            <Field key={k} htmlFor={`tq-${k}`} label={t(k)} error={errors[k]} help={t('defaultValue', { value: formatBytes(quota[EFFECTIVE[k]] as number) })}>
              <Input id={`tq-${k}`} inputMode="numeric" value={values[k]} onChange={(e) => setValues((v) => ({ ...v, [k]: e.target.value }))} invalid={Boolean(errors[k])} />
            </Field>
          ))}
          <div><Button type="submit" loading={pending}>{tc('save')}</Button></div>
        </form>
      </CardContent>
    </Card>
  );
}
```

Textos — `es.json`, dentro de `platformQuota`: cambia `"description"` por `"Límites de espacio para los archivos y los vídeos de los cursos. Cada institución puede tener los suyos."` y añade `"videoBytesLimit": "Espacio total de vídeo (MB)"`, `"maxVideoBytes": "Tamaño máximo por vídeo (MB)"`, `"videoUsage": "Espacio de vídeo en uso"`. `en.json`: `"description": "Storage limits for course files and videos. Each institution can have its own."`, `"videoBytesLimit": "Total video storage (MB)"`, `"maxVideoBytes": "Maximum size per video (MB)"`, `"videoUsage": "Video storage in use"`.

- [ ] **Step 4: Ejecutar y ver que pasa**

Run: `cd frontend && pnpm vitest run src/app/platform src/lib/i18n && pnpm lint && pnpm typecheck`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add frontend/src/lib/api/types.ts frontend/src/app/platform/console frontend/messages/es.json frontend/messages/en.json
git commit -m "feat(frontend): cuotas de vídeo por defecto y por institución en el portal superadmin

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 27: Pulido de interfaz (criterios de `emil-design-eng`, dentro de los tokens)

**Files:**
- Modify: `frontend/src/components/ui/{upload-row,video-frame,progress-bar}.tsx`
- Modify: `frontend/src/components/ui/__tests__/media-ui.test.tsx` (aserciones nuevas)

**Interfaces:**
- Consumes: componentes de la Task 22; utilidades de `tw-animate-css` ya usadas por `Dialog` (`animate-in`, `fade-in-0`, `slide-in-from-bottom-*`).
- Produces: sin cambios de API; solo movimiento y respuesta visual.

- [ ] **Step 1: Repasar con la skill**

Carga la skill `emil-design-eng` y revisa estas superficies con sus criterios: la fila de subida aparece con un movimiento corto (150-200 ms, `ease-out`, solo `opacity`/`transform`); la barra de progreso no «salta» (transición corta y `ease-out`) y no se anima con `prefers-reduced-motion`; el reproductor no parpadea al pasar del esqueleto al `iframe` (aparición con opacidad); nada animado como respuesta a acciones de teclado (pausar/reanudar con teclado cambian el estado al instante); los botones de icono responden al pulsar (ya lo hace `Button`). Lo que la skill proponga fuera de esta lista se anota en `memory/knowledge/aprendizajes.md` (Task 30), no se implementa aquí.

- [ ] **Step 2: Escribir los tests que fallan**

En `media-ui.test.tsx`, al final del test de `UploadRow` (primer `render`, antes del `rerender`):

```tsx
    const row = container.querySelector('[data-state="uploading"]')!;
    expect(row.className).toContain('animate-in');
    expect(row.className).toContain('motion-reduce:animate-none');
    expect(screen.getByRole('progressbar').firstElementChild!.className).toContain('motion-reduce:transition-none');
```

y en el test de `VideoFrame`:

```tsx
    expect(frame.parentElement!.className).toContain('animate-in');
    expect(frame.parentElement!.className).toContain('motion-reduce:animate-none');
```

- [ ] **Step 3: Ejecutarlos y ver que fallan**

Run: `cd frontend && pnpm vitest run src/components/ui/__tests__/media-ui.test.tsx`
Expected: FAIL — `expected '…' to contain 'animate-in'`.

- [ ] **Step 4: Implementación mínima**

`upload-row.tsx` — clase del contenedor:

```tsx
    <div data-state={state} className={cn('grid gap-2 rounded-lg border border-border-subtle bg-bg-surface px-4 py-3',
      'animate-in fade-in-0 slide-in-from-bottom-1 duration-200 ease-out motion-reduce:animate-none', className)}>
```

`video-frame.tsx` — clase del contenedor:

```tsx
    <div className={cn('aspect-video w-full overflow-hidden rounded-xl bg-bg-sunken animate-in fade-in-0 duration-200 ease-out motion-reduce:animate-none', className)}>
```

`progress-bar.tsx` — relleno (afecta a todas las barras: mejora general de accesibilidad):

```tsx
        <div className={cn('h-full rounded-full transition-[width] duration-300 ease-out motion-reduce:transition-none', TONES[tone])} style={{ width: `${v}%` }} />
```

- [ ] **Step 5: Ejecutar, revisar en `/design` y en el curso**

Run: `cd frontend && pnpm vitest run && pnpm lint`
Expected: PASS. Después `pnpm dev`, abre `http://<slug>.localhost:3000/design` (UploadRow, CopyField, VideoFrame) y un curso con un vídeo subiéndose; con «Emular prefers-reduced-motion» de las DevTools nada se anima.

- [ ] **Step 6: Commit**

```bash
git add frontend/src/components/ui
git commit -m "feat(frontend): pulido de movimiento de subidas, reproductor y barras respetando reduced-motion

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 28: E2E con Bunny simulado y presupuesto de bundle

**Files:**
- Create: `frontend/e2e/support/fake-bunny-api.ts`
- Create: `frontend/e2e/material-video.spec.ts`
- Modify: `frontend/README.md` (sección «E2E»: variables y nota de la API de Bunny simulada)

**Interfaces:**
- Consumes: fixtures `test`, `login`, `Tenant` y `expectAccessible` (`e2e/`); backend real (perfil `dev`) arrancado con `MEDIA_BUNNY_API_BASE_URL=http://127.0.0.1:18090`; `E2E_PLATFORM_EMAIL`/`E2E_PLATFORM_PASSWORD` (sin ellas el spec se omite, como `platform-console.spec.ts`).
- Produces: `startFakeBunnyApi(port?) → FakeBunnyApi { url; videos; finish(guid); close() }` y `BUNNY` (credenciales de prueba); flujo E2E docente sube → Bunny «termina» (webhook firmado) → alumna reproduce con URL firmada; cifras de bundle de `/courses/[id]` y `/console/settings/bunny`.

- [ ] **Step 1: API de Bunny simulada y el E2E**

`e2e/support/fake-bunny-api.ts`:

```ts
import { randomUUID } from 'node:crypto';
import { createServer, type Server } from 'node:http';

/** Credenciales de prueba (no son de Bunny): el backend de desarrollo apunta a este servidor con MEDIA_BUNNY_API_BASE_URL. */
export const BUNNY = { libraryId: '12345', apiKey: 'e2e-api-key-0000', tokenKey: 'e2e-token-key-0000', readonlyKey: 'e2e-readonly-key-0000', cdnHost: 'vz-e2e.b-cdn.net' } as const;

export interface FakeBunnyApi { url: string; videos: Map<string, { title: string; status: number }>; finish(guid: string): void; close(): Promise<void> }

export async function startFakeBunnyApi(port = Number(process.env.E2E_BUNNY_PORT ?? 18090)): Promise<FakeBunnyApi> {
  const videos = new Map<string, { title: string; status: number }>();
  const base = `/library/${BUNNY.libraryId}`;
  const server: Server = createServer((req, res) => {
    let body = '';
    req.on('data', (c: Buffer) => { body += c.toString('utf8'); });
    req.on('end', () => {
      const send = (status: number, json: unknown) => { res.writeHead(status, { 'content-type': 'application/json' }); res.end(JSON.stringify(json)); };
      if (req.headers.accesskey !== BUNNY.apiKey) return send(401, { message: 'Unauthorized' });
      const path = (req.url ?? '').split('?')[0]!;
      if (path === `${base}/collections`) return req.method === 'POST' ? send(200, { guid: randomUUID() }) : send(200, { totalItems: 1, items: [] });
      if (path === `${base}/videos` && req.method === 'POST') {
        const guid = randomUUID();
        videos.set(guid, { title: (JSON.parse(body || '{}') as { title?: string }).title ?? '', status: 0 });
        return send(200, { guid });
      }
      const m = new RegExp(`^${base}/videos/([0-9a-f-]{36})$`).exec(path);
      const v = m ? videos.get(m[1]!) : undefined;
      if (!m || !v) return send(404, { message: 'Not found' });
      if (req.method === 'DELETE') { videos.delete(m[1]!); return send(200, { success: true }); }
      return send(200, { guid: m[1], status: v.status, length: 42, storageSize: 1234, encodeProgress: v.status === 4 ? 100 : 0, thumbnailFileName: 'thumbnail.jpg' });
    });
  });
  await new Promise<void>((resolve) => server.listen(port, '127.0.0.1', resolve));
  return {
    url: `http://127.0.0.1:${port}`,
    videos,
    finish: (guid) => { const v = videos.get(guid); if (v) v.status = 4; },
    close: () => new Promise<void>((resolve) => server.close(() => resolve())),
  };
}
```

`e2e/material-video.spec.ts`:

```ts
import { createHmac } from 'node:crypto';
import type { Page } from '@playwright/test';
import { expectAccessible } from './a11y';
import { expect, login, test, type Tenant } from './fixtures';
import { BUNNY, startFakeBunnyApi, type FakeBunnyApi } from './support/fake-bunny-api';

const API = process.env.E2E_API_BASE_URL ?? 'http://localhost:8080';
const PLATFORM_EMAIL = process.env.E2E_PLATFORM_EMAIL;
const PLATFORM_PASSWORD = process.env.E2E_PLATFORM_PASSWORD;
const PASSWORD = 'ClaveUser123!';

test.skip(!PLATFORM_EMAIL || !PLATFORM_PASSWORD, 'Necesita E2E_PLATFORM_EMAIL/E2E_PLATFORM_PASSWORD para configurar Bunny');

let bunny: FakeBunnyApi;

/** Configura Bunny como el superadministrador (API de plataforma del backend de desarrollo, host localhost = plataforma). */
async function platform(method: string, path: string, body?: unknown) {
  const login = await fetch(`${API}/api/auth/login`, { method: 'POST', headers: { 'content-type': 'application/json' },
    body: JSON.stringify({ login: PLATFORM_EMAIL, password: PLATFORM_PASSWORD }) });
  const { accessToken } = (await login.json()) as { accessToken: string };
  const res = await fetch(`${API}${path}`, { method, headers: { 'content-type': 'application/json', authorization: `Bearer ${accessToken}` }, body: body ? JSON.stringify(body) : undefined });
  if (!res.ok) throw new Error(`${method} ${path} → ${res.status}`);
}

test.beforeAll(async () => {
  bunny = await startFakeBunnyApi();
  await platform('PUT', '/api/platform/settings/bunny', { libraryId: BUNNY.libraryId, apiKey: BUNNY.apiKey, tokenKey: BUNNY.tokenKey, readonlyKey: BUNNY.readonlyKey, cdnHost: BUNNY.cdnHost });
});

test.afterAll(async () => {
  await platform('PUT', '/api/platform/settings/bunny', { libraryId: '' });     // biblioteca en blanco = «sin configurar»
  await bunny.close();
});

async function call<T = unknown>(page: Page, method: string, path: string, body?: unknown): Promise<T> {
  return page.evaluate(async ({ method, path, body }) => {
    const res = await fetch(`/bff/${path}`, { method, headers: { 'content-type': 'application/json', accept: 'application/json' }, body: body === undefined ? undefined : JSON.stringify(body) });
    const text = await res.text();
    if (!res.ok) throw new Error(`${method} ${path} → ${res.status} ${text}`);
    return (text ? JSON.parse(text) : undefined) as T;
  }, { method, path, body });
}

/** TUS de Bunny y su reproductor simulados en la red del navegador (con CORS, como si Bunny lo permitiera: lo comprueba la Task 1). */
async function stubBunnyNetwork(page: Page) {
  const cors = { 'access-control-allow-origin': '*', 'access-control-allow-headers': '*', 'access-control-allow-methods': 'POST, PATCH, HEAD, OPTIONS',
    'access-control-expose-headers': 'Location, Upload-Offset, Upload-Length, Tus-Resumable', 'tus-resumable': '1.0.0' };
  await page.route('https://video.bunnycdn.com/tusupload**', async (route) => {
    const req = route.request();
    if (req.method() === 'OPTIONS') return route.fulfill({ status: 204, headers: cors });
    if (req.method() === 'POST') return route.fulfill({ status: 201, headers: { ...cors, location: 'https://video.bunnycdn.com/tusupload/e2e-upload' } });
    if (req.method() === 'PATCH') {
      const offset = Number(req.headers()['upload-offset'] ?? 0) + (req.postDataBuffer()?.length ?? 0);
      return route.fulfill({ status: 204, headers: { ...cors, 'upload-offset': String(offset) } });
    }
    return route.fulfill({ status: 200, headers: { ...cors, 'upload-offset': '0' } });
  });
  await page.route('https://player.mediadelivery.net/**', (r) => r.fulfill({ status: 200, contentType: 'text/html', body: '<!doctype html><title>Reproductor</title>' }));
}

async function loginAs(page: Page, t: Tenant, username: string) {
  await page.goto(`http://${t.host}/login`);
  await page.getByLabel(/Correo o usuario/).fill(username);
  await page.getByLabel(/^Contraseña/).fill(PASSWORD);
  await page.getByRole('button', { name: 'Entrar' }).click();
  await page.waitForURL(`http://${t.host}/`);
}

test('a teacher uploads a video straight to Bunny and a student plays it with a signed URL', async ({ page, browser, tenant }) => {
  await stubBunnyNetwork(page);
  await login(page, tenant);
  await page.goto(`http://${tenant.host}/courses`);
  const student = await call<{ user: { id: string } }>(page, 'POST', 'tenant/users',
    { username: 'alumna-video', email: `alumna-video@${tenant.slug}.test`, displayName: 'Alumna vídeo', password: PASSWORD, locale: 'es' });
  const course = await call<{ id: string }>(page, 'POST', 'tenant/courses', { shortName: 'VID101', fullName: 'Vídeo 101' });
  await call(page, 'POST', `tenant/courses/${course.id}/enrollments`, { userIds: [student.user.id], roleCode: 'student' });
  await call(page, 'POST', `tenant/courses/${course.id}/sections`, { title: 'Unidad 1' });

  await page.goto(`http://${tenant.host}/courses/${course.id}`);
  await page.getByRole('button', { name: 'Agregar a «Unidad 1»' }).click();
  await page.getByRole('menuitem', { name: 'Archivo' }).click();
  const dialog = page.getByRole('dialog');
  await dialog.getByLabel(/^Archivo/).setInputFiles({ name: 'clase.mp4', mimeType: 'video/mp4', buffer: Buffer.alloc(64 * 1024, 1) });
  await expect(dialog.getByText(/Se subirá a la biblioteca de vídeo/)).toBeVisible();
  await dialog.getByRole('button', { name: 'Subir' }).click();
  await expect(page.getByText('Procesando el vídeo…')).toBeVisible({ timeout: 30_000 });
  await expectAccessible(page);

  // Bunny termina de codificar y avisa por webhook (firmado con la clave de solo lectura sobre el cuerpo exacto).
  const guid = [...bunny.videos.keys()].at(-1)!;
  bunny.finish(guid);
  const body = JSON.stringify({ VideoLibraryId: Number(BUNNY.libraryId), VideoGuid: guid, Status: 3 });
  const signature = createHmac('sha256', BUNNY.readonlyKey).update(body).digest('hex');
  const hook = await fetch(`${API}/api/webhooks/bunny-stream`, { method: 'POST', body, headers: { 'content-type': 'application/json',
    'x-bunnystream-signature': signature, 'x-bunnystream-signature-version': 'v1', 'x-bunnystream-signature-algorithm': 'hmac-sha256' } });
  expect(hook.status).toBe(200);
  await expect(page.getByText('Procesando el vídeo…')).toHaveCount(0, { timeout: 30_000 });

  await page.getByRole('button', { name: 'Acciones de la sección «Unidad 1»' }).click();
  await page.getByRole('menuitem', { name: 'Publicar' }).click();
  await page.getByRole('button', { name: 'Acciones de «clase»' }).click();
  await page.getByRole('menuitem', { name: 'Publicar' }).click();

  const ctx = await browser.newContext();
  const phone = await ctx.newPage();
  await stubBunnyNetwork(phone);
  await loginAs(phone, tenant, 'alumna-video');
  await phone.goto(`http://${tenant.host}/courses/${course.id}`);
  await phone.getByRole('button', { name: /clase/ }).click();
  const frame = phone.locator('iframe[title="Vídeo: clase"]');
  await expect(frame).toBeVisible();
  await expect(frame).toHaveAttribute('src', new RegExp(`^https://player\\.mediadelivery\\.net/embed/${BUNNY.libraryId}/${guid}\\?token=[0-9a-f]{64}&expires=\\d+$`));
  await expectAccessible(phone);
  await ctx.close();
});
```

`frontend/README.md`, sección «E2E»: añade al comando del backend `MEDIA_BUNNY_API_BASE_URL=http://127.0.0.1:18090` y la viñeta: «`material-video.spec.ts` levanta en :18090 (`E2E_BUNNY_PORT`) una API de Bunny simulada (`e2e/support/fake-bunny-api.ts`), configura Bunny con claves de prueba por la API de plataforma (necesita `E2E_PLATFORM_*`) y lo deja «sin configurar» al terminar; la subida TUS y el reproductor se simulan con `page.route`. Nunca usa la biblioteca real.»

- [ ] **Step 2: Ejecutar el E2E**

Run (backend con `MEDIA_BUNNY_API_BASE_URL=http://127.0.0.1:18090 MEDIA_YOUTUBE_OEMBED_ENABLED=false PLATFORM_ADMIN_EMAIL=root@aulasvirtuales.cloud PLATFORM_ADMIN_PASSWORD='RootPassw0rd!' ./mvnw -q spring-boot:run -Dspring-boot.run.profiles=dev`): `cd frontend && E2E_PLATFORM_EMAIL=root@aulasvirtuales.cloud E2E_PLATFORM_PASSWORD='RootPassw0rd!' pnpm e2e e2e/material-video.spec.ts`
Expected: 1 passed (axe sin violaciones). El polling de la tarea (5-15 s) o el refresco de la lista (10 s) quitan «Procesando el vídeo…» antes de 30 s.

- [ ] **Step 3: Presupuesto de bundle**

Run: `cd frontend && pnpm build`
Expected: `check-bundle.mjs` sin rutas por encima de 300 KB. Anota `inicial / lazy / total` de `/courses/[id]` y de `/console/settings/bunny`. Comprueba además que `tus-js-client` no está en el JS inicial de ninguna ruta:

```bash
cd frontend && for f in $(node -e "const m=require('./.next/build-manifest.json');console.log([...new Set(Object.values(m.pages||{}).flat().concat(m.rootMainFiles||[]))].join(' '))"); do grep -l "tus-js-client\|tusResumable\|Tus-Resumable" ".next/$f" 2>/dev/null; done | wc -l
```

Expected: `0` (TUS solo vive en el chunk asíncrono que carga `import('tus-js-client')`). Si `/courses/[id]` superara el límite: mover `AddFileDialog` a `next/dynamic` dentro de `content/lazy.tsx` (mismo patrón que el editor) y repetir.

- [ ] **Step 4: Commit**

```bash
git add frontend/e2e/support/fake-bunny-api.ts frontend/e2e/material-video.spec.ts frontend/README.md
git commit -m "test: E2E de vídeo con Bunny simulado (subida TUS, webhook firmado y reproducción firmada)

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 29: Script de humo contra la biblioteca real (`infra/smoke-media.sh`)

**Files:**
- Create: `infra/smoke-media.sh` (ejecutable)

**Interfaces:**
- Consumes: biblioteca real (variables `BUNNY_LIBRARY_ID`, `BUNNY_API_KEY`, `BUNNY_TOKEN_KEY`, solo en la terminal de quien lo ejecuta); API pública desplegada; un origen de institución.
- Produces: comprobación manual antes de publicar (spec §10): clave y biblioteca, webhook alcanzable y protegido, CORS de TUS desde la institución, subida TUS real opcional, codificación y reproducción firmada (con y sin token). Borra siempre el vídeo de prueba.

- [ ] **Step 1: Escribir el script**

```bash
#!/usr/bin/env bash
# Humo del vídeo contra la biblioteca REAL de Bunny Stream (no corre en CI ni en los tests). Antes de publicar (spec §10).
# Credenciales SOLO en el entorno de tu terminal, nunca en el repositorio:
#   export BUNNY_LIBRARY_ID=… BUNNY_API_KEY=… BUNNY_TOKEN_KEY=…
# Uso: ./infra/smoke-media.sh https://api.aulasvirtuales.cloud https://demo.aulasvirtuales.cloud [video-corto.mp4]
set -euo pipefail
API="${1:?URL pública de la API, p. ej. https://api.aulasvirtuales.cloud}"
ORIGIN="${2:?Origen de una institución, p. ej. https://demo.aulasvirtuales.cloud}"
SAMPLE="${3:-}"
: "${BUNNY_LIBRARY_ID:?exporta BUNNY_LIBRARY_ID}"; : "${BUNNY_API_KEY:?exporta BUNNY_API_KEY}"; : "${BUNNY_TOKEN_KEY:?exporta BUNNY_TOKEN_KEY}"
B=https://video.bunnycdn.com
LIB="$B/library/$BUNNY_LIBRARY_ID"
sha256() { if command -v sha256sum >/dev/null; then printf '%s' "$1" | sha256sum | cut -d' ' -f1; else printf '%s' "$1" | shasum -a 256 | cut -d' ' -f1; fi; }
step() { printf '\n== %s\n' "$1"; }
fail() { echo "FALLO: $1" >&2; exit 1; }

step "1. Clave API y biblioteca (consulta de colecciones)"
curl -fsS -o /dev/null -H "AccessKey: $BUNNY_API_KEY" -H 'Accept: application/json' "$LIB/collections?page=1&itemsPerPage=1" \
  || fail "Bunny rechazó la clave API o la biblioteca"
echo OK

step "2. Webhook público alcanzable y protegido (sin firma ⇒ 401, nunca 404)"
code=$(curl -s -o /dev/null -w '%{http_code}' -X POST -H 'Content-Type: application/json' -d '{}' "$API/api/webhooks/bunny-stream")
[[ "$code" == 401 ]] || fail "el webhook respondió $code (esperado 401; 404 = ruta o host mal publicados)"
echo OK

step "3. Vídeo de prueba"
GUID=$(curl -fsS -X POST -H "AccessKey: $BUNNY_API_KEY" -H 'Accept: application/json' -H 'Content-Type: application/json' \
  -d '{"title":"smoke-media"}' "$LIB/videos" | sed -n 's/.*"guid":"\([^"]*\)".*/\1/p')
[[ -n "$GUID" ]] || fail "Bunny no devolvió un GUID"
trap 'curl -s -o /dev/null -X DELETE -H "AccessKey: $BUNNY_API_KEY" "$LIB/videos/$GUID"; echo "(vídeo de prueba borrado)"' EXIT
echo "guid=$GUID"

step "4. CORS de TUS desde el origen de la institución"
pre=$(curl -s -i -X OPTIONS "$B/tusupload" -H "Origin: $ORIGIN" -H 'Access-Control-Request-Method: PATCH' \
  -H 'Access-Control-Request-Headers: authorizationsignature,authorizationexpire,videoid,libraryid,tus-resumable,upload-offset,content-type' | tr -d '\r')
echo "$pre" | grep -qiE "^access-control-allow-origin: (\*|$ORIGIN)$" || fail "sin Access-Control-Allow-Origin para $ORIGIN (ver Task 1 del plan de la fase 2)"
echo OK

if [[ -z "$SAMPLE" ]]; then echo; echo "OK (sin vídeo de muestra: se omiten la subida y la reproducción)"; exit 0; fi

step "5. Subida TUS real"
EXPIRE=$(( $(date +%s) + 86400 ))
SIG=$(sha256 "$BUNNY_LIBRARY_ID$BUNNY_API_KEY$EXPIRE$GUID")
SIZE=$(wc -c < "$SAMPLE" | tr -d ' ')
META="filetype $(printf 'video/mp4' | base64),title $(printf 'smoke-media' | base64)"
AUTH=(-H "AuthorizationSignature: $SIG" -H "AuthorizationExpire: $EXPIRE" -H "VideoId: $GUID" -H "LibraryId: $BUNNY_LIBRARY_ID" -H 'Tus-Resumable: 1.0.0')
LOC=$(curl -fsS -i -X POST "$B/tusupload" "${AUTH[@]}" -H "Upload-Length: $SIZE" -H "Upload-Metadata: $META" | tr -d '\r' | sed -n 's/^[Ll]ocation: //p')
[[ -n "$LOC" ]] || fail "TUS no devolvió Location"
[[ "$LOC" == http* ]] || LOC="https://video.bunnycdn.com$LOC"
curl -fsS -o /dev/null -X PATCH "$LOC" "${AUTH[@]}" -H 'Upload-Offset: 0' -H 'Content-Type: application/offset+octet-stream' --data-binary @"$SAMPLE"
echo "subido ($SIZE bytes); esperando la codificación (máx. 10 min)"
st=""
for _ in $(seq 1 60); do
  st=$(curl -fsS -H "AccessKey: $BUNNY_API_KEY" -H 'Accept: application/json' "$LIB/videos/$GUID" | sed -n 's/.*"status":\([0-9]*\).*/\1/p')
  [[ "$st" == 4 ]] && break
  [[ "$st" == 5 || "$st" == 6 ]] && fail "Bunny marcó el vídeo como fallido (estado $st)"
  sleep 10
done
[[ "$st" == 4 ]] || fail "la codificación no terminó a tiempo (estado $st)"
echo OK

step "6. Reproducción firmada (token de 15 min)"
EXP=$(( $(date +%s) + 900 ))
TOKEN=$(sha256 "$BUNNY_TOKEN_KEY$GUID$EXP")
ok=$(curl -s -o /dev/null -w '%{http_code}' "https://player.mediadelivery.net/embed/$BUNNY_LIBRARY_ID/$GUID?token=$TOKEN&expires=$EXP")
[[ "$ok" == 200 ]] || fail "reproductor con token: $ok (¿clave de token incorrecta?)"
bare=$(curl -s -o /dev/null -w '%{http_code}' "https://player.mediadelivery.net/embed/$BUNNY_LIBRARY_ID/$GUID")
[[ "$bare" != 200 ]] || fail "el reproductor responde 200 SIN token: activa «Embed view token authentication» (paso manual 1)"
echo OK
echo; echo "OK"
```

- [ ] **Step 2: Comprobar sintaxis y uso sin credenciales**

Run: `chmod +x infra/smoke-media.sh && bash -n infra/smoke-media.sh && (env -u BUNNY_LIBRARY_ID ./infra/smoke-media.sh https://api.example https://demo.example; echo "salida=$?")`
Expected: sin errores de sintaxis y `exporta BUNNY_LIBRARY_ID` con `salida=1` (nunca llama a Bunny sin credenciales).

- [ ] **Step 3: Commit**

```bash
git add infra/smoke-media.sh
git commit -m "chore: script de humo de vídeo contra la biblioteca real de Bunny

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 30: Documentación de despliegue, ADR 0027 y memoria

**Files:**
- Modify: `docs/deploy.md` (sección nueva «## 9. Vídeo con Bunny Stream (V12)» al final, tras la §8 del Plan 1)
- Create: `memory/decisions/0027-video-bunny-subida-directa-reproduccion-firmada.md`
- Modify: `memory/context/estado-actual.md` (property `actualizado`; viñeta en «Hecho»; «En curso»)
- Modify: `memory/knowledge/aprendizajes.md` (property `actualizado`; bloque nuevo al final)
- Modify: `memory/00-index.md` (línea nueva tras la del material, fase 1)
- Modify: `memory/tasks/backlog.md` (línea del REVOKE de `platform_audit`; pendientes nuevos)

**Interfaces:**
- Consumes: todo lo anterior (nombres exactos de tablas, endpoints, claves, variables y pasos manuales).
- Produces: guía de despliegue de V12 y de Bunny, ADR aceptado, memoria al día (properties `tipo`, `estado`, `fecha`, `tags` para `dashboard.base`).

- [ ] **Step 1: `docs/deploy.md` §9**

```markdown
## 9. Vídeo con Bunny Stream (V12)

- **Migración `V12__media_bunny.sql`**: tablas `media_collection` (colección de Bunny por institución, RLS forzada; no entra en los respaldos) y
  `media_remote_deletion` (cola global de borrados en Bunny, sin datos de la institución), la política `definer_lookup` y la función
  `media_video_tenant(text)` `SECURITY DEFINER` para que el webhook encuentre la institución de un vídeo. Debe migrarla el **rol dueño** (`aulas`);
  si alguna vez se cambia el dueño de `media_video`, la política lo sigue automáticamente (`pg_get_userbyid(relowner)`).
- **El REVOKE de `platform_audit`** sigue pendiente y irá en la siguiente migración libre (Flyway no aplica versiones menores que la última).
- **Configurar Bunny** (portal → «Vídeo (Bunny)», `/console/settings/bunny`): id de biblioteca, clave API, clave de token, clave de solo
  lectura y host del CDN (Stream → biblioteca → API / Security). **Probar conexión** consulta las colecciones con la clave real. Las claves se
  guardan cifradas (`SETTINGS_MASTER_KEY`) y la app pública las recarga en menos de 30 s.
- **Los dos pasos manuales en Bunny** (no se pueden hacer por API):
  1. Biblioteca → **Security** → activar **«Embed view token authentication»** y copiar la «Token authentication key» al portal.
  2. Biblioteca → **API → Webhook** → pegar la URL que muestra el portal: `https://api.<dominio-base>/api/webhooks/bunny-stream`
     (`MEDIA_BUNNY_WEBHOOK_BASE_URL` la cambia si la API se publica en otro host). Copiar también la «Read-only API key» al portal.
- **Rutas**: el webhook entra por `api.<dominio-base>` (Caddy `Caddyfile.api` ya reenvía `/api/*` a `app`) y no necesita host de institución
  ni token. En la topología de servidor único (`Caddyfile`) vale también `https://<dominio-base>/api/webhooks/bunny-stream`.
- **CSP del Worker**: añadir a `vars` de `wrangler.jsonc` y `wrangler.admin.jsonc` `"MEDIA_CDN_ORIGINS": "https://<cdn-host>"` (el portal muestra
  el valor exacto en «Configuración del Worker público») y redesplegar los Workers. El reproductor (`player.mediadelivery.net`) y la subida TUS
  (`video.bunnycdn.com`) ya están fijos en la CSP.
- **Tareas periódicas** (solo `app`): sondeo de vídeos pendientes cada `MEDIA_BUNNY_POLL_DELAY` (`PT2M`), cola de borrados cada
  `MEDIA_BUNNY_DELETION_DELAY` (`PT1M`) y limpieza de lo abandonado cada `MATERIAL_CLEANUP_DELAY` (`PT1H`: subidas sin terminar a las 48 h,
  assets pendientes y material huérfano a las 24 h).
- **Cuotas de vídeo**: por defecto 50 GiB por institución y 5 GiB por vídeo; se cambian en `/console/settings/material` y en la ficha de cada
  institución. **Confirmar las tarifas vigentes de Bunny antes de fijarlas** (almacenamiento desde 0,01 USD/GB, entrega desde 0,005 USD/GB).
- **Comprobar la primera reproducción**: `./infra/smoke-media.sh https://api.<dominio-base> https://<institución>.<dominio-base> video-corto.mp4`
  con `BUNNY_LIBRARY_ID`, `BUNNY_API_KEY` y `BUNNY_TOKEN_KEY` exportadas en tu terminal. Después, en un curso de prueba: subir un vídeo corto,
  esperar a «Listo» (el webhook lo marca en segundos; si no llega, el sondeo en ≤ 5 min), publicarlo y abrirlo como estudiante. Un 403 en el
  reproductor = clave de token o paso 1 mal hechos; un vídeo que se queda en «Procesando» más de 5 min con Bunny en «Finished» = el webhook
  no llega (revisa el paso 2 y que `curl -X POST https://api.<dominio-base>/api/webhooks/bunny-stream` responda 401).
- **Respaldos**: solo se respaldan las referencias (`media_video`); los bytes de Bunny no ([[0025-archivos-solo-en-s3-videos-bunny]]).
```

En `memory/tasks/backlog.md`, sustituye la línea del REVOKE de `platform_audit` (l. 57; el Plan 1 la dejó como «V12 o la siguiente libre…») por:

```markdown
- Seguridad: REVOKE UPDATE/DELETE sobre `platform_audit` para el rol de runtime (parametrizado por rol) en la **siguiente migración libre** (Flyway sin out-of-order: nunca un número menor que la última aplicada; hoy V11 = material y V12 = Bunny); validar el JWT de Access en el origen `admin-api` (hoy solo su presencia); rate limit por usuario en acciones de plataforma.
```

y añade al final del backlog:

```markdown
## Vídeo (tras la fase 2 del material)
- Borrar en Bunny los vídeos de una institución eliminada (hoy `ON DELETE CASCADE` borra las filas y deja los vídeos remotos).
- `MEDIA_CDN_ORIGINS` (y `STORAGE_ORIGINS`) dinámicos en la CSP del Worker, sin redesplegar.
- Reanudar subidas tras recargar la página (huellas de `tus-js-client`) con la bandeja de subidas de la fase 3.
```

- [ ] **Step 2: ADR 0027**

`memory/decisions/0027-video-bunny-subida-directa-reproduccion-firmada.md`:

```markdown
---
tipo: adr
estado: aceptada
fecha: 2026-10-07
tags: [decision, video, bunny, seguridad, cuotas, webhook]
---

# ADR-0027: Vídeo en Bunny Stream — subida TUS directa del navegador, estado por API y reproducción firmada

## Contexto
La regla [[0025-archivos-solo-en-s3-videos-bunny]] manda los vídeos a bunny.net y prohíbe que los bytes pasen por la plataforma. El modelo de
material ([[0026-modelo-material-curso]]) ya reservaba `media_video` con estados, tamaño declarado y `publish_when_ready`. Bunny documenta TUS,
la firma de subida, el token del reproductor y un webhook firmado, pero no menciona CORS para TUS, no permite configurar el webhook ni la
autenticación por token por API, y los códigos de estado del webhook no coinciden con los de la API.

## Decisión
- **Subida**: el backend comprueba permiso, que Bunny esté configurado y la cuota; crea el vídeo en Bunny (colección por institución) sin
  transacción; vuelve a comprobar la cuota **bajo un bloqueo asesor por institución** y registra `media_video(CREATED)` + el ítem en borrador;
  devuelve la firma TUS `SHA256_HEX(libraryId + apiKey + expire + videoId)` de 24 h. Si el registro falla, el vídeo remoto va a la cola de
  borrados. El navegador sube con `tus-js-client` (carga diferida) y puede pedir una firma nueva (`…/video-upload/renew`) para reanudar.
- **Estado**: el webhook (`POST /api/webhooks/bunny-stream`, público, HMAC-SHA256 del cuerpo exacto con la clave de solo lectura, comparación
  en tiempo constante) es solo un aviso: se ignora su `Status` y se relee el vídeo por API (0 → CREATED; 1, 2, 3, 7, 8 → PROCESSING;
  4 → READY; 5, 6 → FAILED), con la fila bloqueada y emitiendo `VideoStatusChanged` solo si cambia. Un sondeo cada 2 min cubre los avisos
  perdidos. La institución del vídeo se obtiene con `media_video_tenant(text)` `SECURITY DEFINER` **más** la política `definer_lookup` (con
  `FORCE ROW LEVEL SECURITY` y dueño no superusuario, un `SECURITY DEFINER` solo no ve filas); probado con un dueño `NOSUPERUSER`.
- **Reproducción**: `GET /api/tenant/items/{id}/playback` firma `https://player.mediadelivery.net/embed/{library}/{video}?token=…&expires=…`
  (`SHA256_HEX(tokenKey + videoId + expires)`, 15 min, `no-store`) solo con acceso efectivo e ítem visible (o `course:update`). El cliente
  nunca monta el reproductor con una URL a menos de 60 s de caducar.
- **Cuota de vídeo**: real de los READY + declarado de los pendientes; FAILED no cuenta. Límites de fábrica 50 GiB / 5 GiB.
- **Limpieza**: subidas sin terminar a las 48 h (ítem incluido), assets PENDING y material READY huérfano a las 24 h; borrados en Bunny por
  una cola global con reintentos exponenciales, que nunca bloquea al docente.
- **Plataforma**: claves `media.bunny.*` cifradas, auditadas y en caliente; pantalla con «Probar conexión», URL del webhook y los dos pasos
  manuales; `MEDIA_CDN_ORIGINS` para las miniaturas en la CSP del Worker.

## Consecuencias
Ningún byte de vídeo toca el backend y la clave API nunca sale del servidor. Costes: dos pasos manuales en Bunny, una variable más en el Worker,
una tabla global (cola) y una política RLS extra que solo cumple el dueño. El CORS de `video.bunnycdn.com` quedó verificado con el spike de la
Task 1 (si hubiera fallado, la alternativa documentada era un Worker de Cloudflare como pasarela TUS). Los vídeos de una institución borrada
quedan en Bunny (backlog).

Relacionado: [[0025-archivos-solo-en-s3-videos-bunny]] · [[0026-modelo-material-curso]] · [[0013-multitenancy-rls]] · [[0018-frontend-bff-cloudflare]] · [[0022-portal-superadmin-separado]] · [[decisions/README|ADR]]
```

- [ ] **Step 3: Memoria**

`memory/context/estado-actual.md`: property `actualizado: 2026-10-07` (si ya la tiene, se queda) y, al final de «Hecho»:

```markdown
- **Material de curso, fase 2 — Bunny Stream (2026-10-07):** plan `docs/superpowers/plans/2026-10-07-material-fase-2-bunny.md` ([[0027-video-bunny-subida-directa-reproduccion-firmada]]).
  Spike de CORS de TUS contra la biblioteca real (resultado en [[aprendizajes]]); migración `V12` (colección por institución, cola de borrados,
  `media_video_tenant` + política `definer_lookup` probadas con un dueño `NOSUPERUSER`); cliente HTTP de Bunny; subida TUS directa del navegador
  con firma de 24 h, renovación y reserva de cuota sin carreras; webhook firmado (HMAC del cuerpo exacto) que relee el estado por API; sondeo cada
  2 min; reproducción firmada de 15 min; «Publicar cuando esté listo»; cuota de vídeo; limpieza de abandonados; pantalla «Vídeo (Bunny)» del
  portal; CSP (`player.mediadelivery.net`, `video.bunnycdn.com`, `MEDIA_CDN_ORIGINS`); `infra/smoke-media.sh`; despliegue en `docs/deploy.md` §9.
```

y en «En curso» sustituye la viñeta de la fase 2 por:

```markdown
- Material de curso, fase 3 (experiencia avanzada): página rica con autoguardado, arrastrar varios archivos, bandeja de subidas (consume `upload-task.ts` y `video-uploads.ts`), acciones en bloque.
```

`memory/knowledge/aprendizajes.md`: property `actualizado: 2026-10-07` y, al final (tras el bloque del spike de la Task 1):

```markdown
## 2026-10-07 (material de curso, fase 2: Bunny)
- `SECURITY DEFINER` no salta `FORCE ROW LEVEL SECURITY` si el dueño no es superusuario: hace falta una política que solo cumpla el dueño
  (`current_user = pg_get_userbyid(relowner)`). Los tests con Testcontainers migran como superusuario y no lo detectan: el test crea una base
  propia con un dueño `NOSUPERUSER NOBYPASSRLS` y migra con Flyway programático.
- Un webhook firmado se valida sobre el `byte[]` exacto (`@RequestBody byte[]`); deserializar y volver a serializar cambia espacios y orden.
- Un webhook en `api.<dominio>` no pasa el filtro de institución por host (`TENANT_NOT_FOUND`): las rutas de webhook se excluyen y resuelven
  la institución por su cuenta.
- La API de Bunny no distingue «creado» de «subiéndose» (estado 0): el progreso de subida vive en el cliente.
- Reservar cuota contra un proveedor externo: comprobar antes de llamar (barato) y otra vez bajo bloqueo asesor antes de registrar; si la
  segunda falla, compensar encolando el borrado remoto.
- TanStack Query y URLs firmadas: `staleTime` como función de `expiresAt` menos un margen, `gcTime: 0` y no montar nunca el reproductor con
  una URL a punto de caducar.
- `tus-js-client` con `import()` dentro de la acción de subir no cuenta en el bundle inicial ni en los chunks `next/dynamic` de la ruta.
```

`memory/00-index.md`, tras la línea del material (fase 1):

```markdown
- Material de curso (fase 2, Bunny Stream): plan `docs/superpowers/plans/2026-10-07-material-fase-2-bunny.md` · ADR [[0027-video-bunny-subida-directa-reproduccion-firmada]] · despliegue: `docs/deploy.md` §9 · humo: `infra/smoke-media.sh`
```

- [ ] **Step 4: Comprobar enlaces y properties**

Run: `grep -n "0027-video-bunny-subida-directa-reproduccion-firmada" memory/00-index.md memory/context/estado-actual.md && head -6 memory/decisions/0027-video-bunny-subida-directa-reproduccion-firmada.md && grep -n "siguiente migración libre" memory/tasks/backlog.md`
Expected: dos coincidencias de wikilink, el frontmatter con `tipo`, `estado`, `fecha`, `tags` y la línea del REVOKE sin número fijo.

- [ ] **Step 5: Commit**

```bash
git add docs/deploy.md memory/decisions/0027-video-bunny-subida-directa-reproduccion-firmada.md memory/context/estado-actual.md \
  memory/knowledge/aprendizajes.md memory/00-index.md memory/tasks/backlog.md
git commit -m "docs: despliegue de Bunny Stream (V12), ADR 0027 y memoria al día

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 31: Verificación final

**Files:** ninguno (si algo falla, se corrige en la tarea dueña y se vuelve a ejecutar todo).

**Interfaces:**
- Consumes: todo lo anterior.
- Produces: evidencia de que la fase es desplegable.

- [ ] **Step 1: Backend completo**

Run: `cd backend && ./mvnw -q verify`
Expected: BUILD SUCCESS, con los tests listados en la Task 17.

- [ ] **Step 2: Frontend completo**

Run: `cd frontend && export PATH=~/.nvm/versions/node/v24.14.0/bin:$PATH && pnpm lint && pnpm typecheck && pnpm test && pnpm build`
Expected: todo verde; `check-bundle.mjs` sin rutas por encima de 300 KB.

- [ ] **Step 3: E2E**

Run (backend `dev` con MinIO, `MEDIA_YOUTUBE_OEMBED_ENABLED=false`, `MEDIA_BUNNY_API_BASE_URL=http://127.0.0.1:18090` y `PLATFORM_ADMIN_*`): `cd frontend && E2E_PLATFORM_EMAIL=… E2E_PLATFORM_PASSWORD=… pnpm e2e`
Expected: toda la suite verde, incluidos `material-flows.spec.ts` (Plan 1) y `material-video.spec.ts`.

- [ ] **Step 4: Humo contra la biblioteca real (con el usuario)**

Pide al usuario que, con sus credenciales exportadas en su terminal y tras desplegar (`docs/deploy.md` §9), ejecute `./infra/smoke-media.sh https://api.<dominio-base> https://<institución>.<dominio-base> video-corto.mp4` y haga la comprobación de la primera reproducción.
Expected: `OK` en los seis pasos y el vídeo reproducido como estudiante.

- [ ] **Step 5: Registrar el resultado**

Añade a la viñeta de la fase 2 en `memory/context/estado-actual.md` las cifras reales (tests del backend, tests de Vitest, KB de `/courses/[id]` y `/console/settings/bunny`, E2E, humo) y haz commit:

```bash
git add memory/context/estado-actual.md
git commit -m "docs: verificación final del material de curso, fase 2 (Bunny)

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

## Autorrevisión

**Cobertura del spec y del encargo, punto por punto:**

| Requisito | Tarea(s) |
|---|---|
| Spike real de CORS de TUS como primera tarea, con `curl -i -X OPTIONS`, página desechable, criterios y ramificación | 1 |
| Claves `media.bunny.*` (cifradas, auditadas, en caliente), `SettingKeys`/`SettingRegistry`, controlador GET/PUT/POST test | 4, 6, 7 |
| Pantalla del portal junto a storage y material: secretos enmascarados, «Probar conexión», URL del webhook, dos pasos manuales, comprobación de la primera reproducción | 25 |
| Cliente HTTP (`java.net.http`, timeouts, `AccessKey`; crear/consultar/borrar vídeos; colecciones) | 6 |
| Colección por institución | 2, 8 |
| Subida TUS directa (firma, 24 h, `tus-js-client` diferido, progreso, reintento por ítem) | 8, 10, 20, 21, 23 |
| Contrato con el Plan 3 (endpoint, cuerpo, respuesta, errores; `upload-task.ts` exacto) | 10, 20 |
| Webhook público HMAC sobre el cuerpo exacto, solo aviso, mapeo API ≠ webhook, idempotente, 200 si no existe | 5, 11, 12 |
| Resolución de institución con `SECURITY DEFINER` + política, probada con rol sin privilegios y dueño no superusuario | 2, 12 |
| Sondeo de respaldo cada 2 min con bloqueo asesor (> 3 min) | 13 |
| Reproducción firmada 15 min, `no-store`, acceso efectivo e ítem publicado o `course:update` | 14 |
| Reproductor en el visor y vista previa del docente con `allow` correctos | 22, 24 |
| Cuota de vídeo (real + declarado; `QUOTA_EXCEEDED`/`UPLOAD_TOO_LARGE`) y límites por defecto | 4, 9, 10 |
| Cuotas de vídeo en el portal (por defecto y por institución) | 16, 26 |
| Limpieza: Bunny 48 h, assets PENDING y READY huérfanos 24 h, borrado remoto con cola que no bloquea | 8, 13, 15 |
| `publish_when_ready` | 11, 23 |
| CSP (`frame-src`, `connect-src`, `img-src` del CDN) | 18 |
| Aviso claro sin Bunny configurado | 10, 23, 25 |
| `infra/smoke-media.sh` | 29 |
| `docs/deploy.md` (pasos manuales y primera reproducción), ADR 0027, memoria y backlog («siguiente migración libre») | 30 |
| Sistema de diseño, registro de la galería, i18n es/en, axe, `prefers-reduced-motion`, presupuesto con `pnpm build`, pulido `emil-design-eng` | 18-28 |
| Tests sin MinIO ni Bunny real; vectores independientes | 2, 5, 6, 8-16 |

**Placeholders:** ninguno (no hay TBD/TODO ni pasos sin código). Los únicos valores que se completan al ejecutar son el registro del spike (plantilla en la Task 1) y las cifras reales de la verificación (Task 31).

**Consistencia de nombres con el Plan 1:** se usan tal cual `media_video`, `course_item.publish_when_ready`, `tenant_quota.video_bytes_limit|max_video_bytes`, `Videos`, `VideoView`, `MediaProvider`, `VideoStatus`, `MediaService`, `MediaVideo`, `MediaVideoRepository`, `Materials`, `QuotaView` (+3 componentes al final), `QuotaService`, `TenantQuota`, `MaterialService` y sus ayudantes (`editableSection`, `editableItem`, `section`, `removeItem`, `lockCourse`, `applyItemPositions`, `nextItemPosition`, `blank`, `truncate`, `userId`), `MaterialViews.ItemView/VideoInfo`, `MaterialRequests`, `MaterialController`, `PlatformQuotaController`, `QuotaDtos`, `MaterialJobs`, `MaterialScheduler`, `MaterialFlowSupport`, `ItemPublished`, `SettingKeys.MATERIAL_DEFAULTS`, `SettingRegistry.def/bytes`, `Assets.delete`, `MEDIA_FRAME_ORIGINS`, `MEDIA_IMG_ORIGINS`, `useCourseMaterial`, `useMaterialActions`, `MaterialActions`, `materialErrorMessage`, `titleFromFilename`, `extensionOf`, `isVideoFile`, `QuotaBar`, `AddFileDialog`, `ItemRow`, `ItemViewer`, `QuotaDefaultsForm`, `TenantQuotaCard`, `bytesToMb/mbToBytes/parseMb`.

**Consistencia con el CONTRATO:** `POST /api/tenant/courses/{courseId}/material/video-uploads` con `{sectionId, title, filename, sizeBytes, contentType}` → 201 `{itemId, videoId, libraryId, endpoint, signature, expire, collectionId}`; errores `MEDIA_NOT_CONFIGURED` (409), `QUOTA_EXCEEDED`, `UPLOAD_TOO_LARGE`; `GET /api/tenant/items/{id}/playback` → `{embedUrl, expiresAt}`; `upload-task.ts` exporta exactamente `UploadState`, `UploadTask` y `createVideoUploadTask` con las firmas fijadas; `processing` = subido y esperando la codificación, con consulta del material hasta `READY`/`FAILED`.

