# Proveedor de vídeo propio (`VIDEO_SERVICE`) — plan de implementación

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Integrar el servicio de vídeo de Kiwikoders como cuarto proveedor `VIDEO_SERVICE` de AulasVirtuales, predeterminado cuando está configurado, con subida directa por PUT prefirmado, estado por webhook + sondeo, reproducción embebida con token local, y copia e indexado de la transcripción/conocimiento en la base de datos de AV.

**Architecture:** Mismo patrón que Bunny (ajustes de plataforma cifrados → `ConfigProvider` → `HttpClient` propio → `MediaService` ramificando por proveedor → webhook que solo dispara una relectura de la API → sondeo de respaldo), más tres tablas con RLS para el conocimiento y un trabajo de embeddings calcado de `SemanticIndexJobs`. Frontend: ticket de subida discriminado por `provider`, reproductor en iframe con protocolo `vp-player` y un `IframeVideoControl` que da a comentarios y capítulos el mismo contrato que el `<video>` nativo.

**Tech Stack:** Spring Boot 3.4 Modulith / Java 21 / Flyway V37 / PostgreSQL RLS / Jackson 3 / Testcontainers; Next.js 15 (OpenNext en Workers) / React Query / zod / Vitest / Playwright.

**Spec:** `docs/superpowers/specs/2026-10-27-proveedor-video-service-diseno.md` (la autoridad; este plan la argumenta). Contrato externo copiado en `docs/integration/video-service/` (`videos.md`, `VerifyWebhook.java`, vectores, ejemplos).

## Global Constraints

- Migración **`V37__video_service.sql`** exactamente como el §4 del spec. V10 no existe y no se crea. Una sola migración.
- Nombres fijos: enum `MediaProvider.VIDEO_SERVICE`; claves `media.videoservice.{api_base_url,delivery_base_url,project_id,api_key,playback_secret,webhook_secret,profile,analysis,analysis_language}`; ruta de consola `/console/settings/video-service`; webhook `POST /api/webhooks/video-service`; variable de frontend `VIDEO_SERVICE_ORIGINS`; propiedades `app.media.videoservice.*`.
- Secretos: nunca en `.env`, repo, logs, `toString`, respuestas HTTP ni mensajes de excepción. URLs prefirmadas: nunca persistidas ni logueadas.
- Webhook: HMAC sobre **bytes crudos**, `"sha256=" + hex(HMAC-SHA256(secret, ts + "." + body))`, ventana ±300 s, `MessageDigest.isEqual`, `401` vacío si falla, `200` siempre después, cuerpo ≤ 64 KB, **nunca** aplicar el `status` del cuerpo.
- Token de reproducción: `hex(HMAC-SHA256(secret UTF-8, "v1\n"+videoId+"\n"+exp))`, `exp ≤ now+86400`.
- Llamadas HTTP al servicio y a `AiGateway` **fuera de toda transacción** (`@Transactional(NOT_SUPPORTED)` o fuera del método transaccional).
- `READY` es terminal en `media_video`; `VideoStatusChanged` solo cuando cambia `status`.
- RLS forzada con política `tenant_isolation` en toda tabla nueva con `tenant_id`.
- Frontend: presupuesto de bundle (gate en `pnpm build`); componentes nuevos con `next/dynamic`; mensajes i18n en `es.json` **y** `en.json`.
- Cada tarea termina con `./mvnw test -pl backend -Dtest=<clases>` o `pnpm test` en verde y un commit.

## Review Focus

1. Un PUT al bucket con `Content-Type` distinto del firmado (navegador que normaliza `video/MP4`) → el bucket responde 403: la tarea 7 fija minúsculas en backend y la 12 reenvía exactamente `ticket.headers`.
2. Webhook `video.ready` que llega **antes** que `video.upload_completed` (desorden) → nunca debe retroceder `READY` → `PROCESSING` (tarea 8, test «desordenado»).
3. Token caducado a mitad de clase → `tokenexpired` → renovación con `setSource` sin recargar y sin perder posición (tarea 13).
4. Institución con dominio propio recién verificado que no puede reproducir hasta la sincronización de orígenes (tarea 10 + ayuda en dominios).
5. `chunks.jsonl` con líneas corruptas o un `knowledge.json` de otro `arev` → se descarta sin dejar la ingesta a medias (tarea 16).

---

## Fase A — proveedor, subida, estado, reproducción

### Task 1: Migración V37, enum y entidades

**Files:**
- Create: `backend/src/main/resources/db/migration/V37__video_service.sql`
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/media/MediaProvider.java`, `media/internal/domain/MediaVideo.java`, `media/internal/repo/MediaVideoRepository.java`, `material/internal/domain/TenantQuota.java`, `media/internal/MediaBackupContributor.java`, `media/internal/RemoteDeletions.java`
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/media/internal/MediaVideoTenantLookupRlsTest.java` (extender), `media/internal/MediaVideoRepositoryTest.java` (nuevo o extender), `media/internal/MediaVideoTest.java`

**Interfaces:**
- Produces: `MediaProvider.VIDEO_SERVICE`; `MediaVideo.videoService(UUID id, String externalId, String title, long declaredBytes, UUID createdBy, Instant uploadExpiresAt)`; `boolean MediaVideo.applyRemoteVideoService(VideoStatus next, Double durationSec, Long bytes, String errorCode, String analysisStatus, Integer analysisArev, String analysisError)` (respeta `INGEST_FAILED` del mismo `arev`, spec §3.4); `int MediaVideo.recordIngestFailure()` / `resetIngestFailures()`; getters `getUploadExpiresAt/getAnalysisStatus/getAnalysisArev/getAnalysisError/getAnalysisIngestFailures`; `TenantQuota.getVideoProvider()/setVideoProvider(MediaProvider)`; `RemoteDeletions.enqueue(String provider, String libraryId, String externalId)` y `claim` devolviendo `provider`; `MediaVideoRepository.videoBytesInUse` contando `VIDEO_SERVICE` (§3.3.5 del spec); `idsCreatedBefore` ya parametrizado por proveedor.

- [ ] **Step 1: Escribir V37** con el SQL del §4 del spec, incluidas las tres tablas de conocimiento con RLS (copiar el bloque RLS de `V22__forum_post_embedding.sql`) y el `GRANT` de la función igual al de `media_video_tenant` en V12.
- [ ] **Step 2: Tests que fallan**: `MediaVideoTenantLookupRlsTest.byProviderFindsVideoServiceRowWithoutTenantContext()` (inserta fila `VIDEO_SERVICE` con `runAs`, consulta `SELECT media_video_tenant_by_provider('VIDEO_SERVICE', ?)` sin tenant y espera el tenant; con `'BUNNY'` espera `null`); `MediaVideoRepositoryTest.videoBytesInUseCountsVideoServiceDeclaredWhilePendingAndDeclaredPlusSizeWhenReady()`; `MediaVideoTest.applyRemoteVideoServiceNeverLeavesReady()`, `...deletedBecomesFailedRemoteDeleted()` y `...keepsIngestFailedForSameArevAndResetsOnNewArev()`.
- [ ] **Step 3: Ejecutar** `./mvnw -pl backend test -Dtest='MediaVideoTenantLookupRlsTest,MediaVideoRepositoryTest,MediaVideoTest'` → FAIL (enum/columnas inexistentes).
- [ ] **Step 4: Implementar** enum, entidad (campos y métodos del bloque Interfaces, mapeo de estado del §3.4 del spec), `TenantQuota.videoProvider` (sustituye `bunnyEnabled`; arreglar compilación de `QuotaService` provisionalmente mapeando `isBunnyEnabled()` → `videoProvider == BUNNY`), `RemoteDeletions` con `provider`, validador de respaldo, SQL de `videoBytesInUse`.
- [ ] **Step 5: Ejecutar** los mismos tests → PASS; además `./mvnw -pl backend test -Dtest='*Flyway*,*Backup*'` → PASS.
- [ ] **Step 6: Commit** `feat(media): V37 proveedor VIDEO_SERVICE, análisis y conocimiento en el modelo`.

### Task 2: Ajustes de plataforma y configuración

**Files:**
- Modify: `settings/SettingKeys.java`, `settings/internal/SettingRegistry.java`, `backend/src/main/resources/application.yml` (bloque `app.media.videoservice`)
- Create: `media/internal/videoservice/VideoServiceProperties.java`, `VideoServiceConfig.java`, `VideoServiceConfigProvider.java`
- Test: `media/internal/videoservice/VideoServiceConfigProviderTest.java`, `settings/internal/SettingRegistryTest.java` (extender)

**Interfaces:**
- Produces: `SettingKeys.VIDEO_SERVICE_API_BASE_URL … VIDEO_SERVICE_ANALYSIS_LANGUAGE`, `List<String> SettingKeys.VIDEO_SERVICE`; `record VideoServiceConfig(String apiBaseUrl, String deliveryBaseUrl, String projectId, String apiKey, String playbackSecret, String webhookSecret, String profile, String analysis, String analysisLanguage)` con `isConfigured()`, `canVerifyWebhooks()`, `analysisRequested()`, `deliveryOrigin()`, `withProposed(VideoServiceConfig)`, `toString()` enmascarado; `VideoServiceConfigProvider.current()/require()`; `VideoServiceProperties` con los campos del §5 del spec y `webhookUrl()`.

- [ ] **Step 1: Tests que fallan**: `SettingRegistryTest` con los nueve validadores (valores válidos e inválidos de la tabla §3.1: `prj_` de 26 Crockford, `vp_` corto rechazado, `on/off`, `pt-BR` válido, `PT` inválido); `VideoServiceConfigProviderTest` (sin ajustes → no configurado; `DataAccessException` → vacío sin lanzar; `toString` sin `vp_`; `analysisRequested()` true si ausente).
- [ ] **Step 2: Ejecutar** → FAIL.
- [ ] **Step 3: Implementar** (secretas: `api_key`, `playback_secret`, `webhook_secret`; `VideoServiceProperties` falla al arrancar si `playbackTtl > PT24H`).
- [ ] **Step 4: Ejecutar** → PASS.
- [ ] **Step 5: Commit** `feat(settings): ajustes media.videoservice.* y configuración del proveedor`.

### Task 3: Firmas y cliente HTTP

**Files:**
- Create: `media/internal/videoservice/VideoServiceSignatures.java`, `VideoServiceHttpClient.java`, `VideoServiceException.java`, `VideoServiceStatus.java`, records `VideoServiceVideoView`, `CreateUploadRequest`, `UploadGrantView`, `AnalysisView`
- Create (recursos de test): `backend/src/test/resources/videoservice/webhook-vector.json`, `playback-vector.json` (copiados verbatim de `docs/integration/video-service/`)
- Test: `VideoServiceSignaturesTest.java`, `VideoServiceHttpClientTest.java`, `VideoServiceStatusTest.java`

**Interfaces:**
- Produces: `VideoServiceSignatures.playbackToken(String secret, String videoId, long exp): String`; `VideoServiceSignatures.verifyWebhook(String secret, String tsHeader, byte[] rawBody, String sigHeader, long nowSec, long toleranceSec): boolean`; `VideoServiceHttpClient` con los métodos del §5 del spec; `VideoServiceException(int status, String code, String message)`; `VideoServiceStatus.fromApi(String): Optional<VideoStatus>`; `VideoServiceVideoView(String id, String status, String externalId, Double durationSec, Long bytes, String errorCode, String analysisStatus, Integer analysisArev, String analysisError, Instant uploadExpiresAt)`.

- [ ] **Step 1: Tests que fallan**: `VideoServiceSignaturesTest` recorre los 55 vectores de `webhook-vector.json` y los de `playback-vector.json` (leer la forma de los ficheros antes de escribir el test; `docs/integration/video-service/VerifyWebhookTest.java` muestra cómo se recorren); `VideoServiceHttpClientTest` con `com.sun.net.httpserver.HttpServer`: cabecera `Authorization: Bearer`, `404` en `getVideo` → vacío, `409` con cuerpo `{"error":{"code":"UPLOAD_NOT_FOUND"}}` → `VideoServiceException.code()`, cuerpo > 256 KB → excepción con mensaje fijo, plazo total expirado → mensaje fijo sin la URL; `VideoServiceStatusTest` (tabla §3.4).
- [ ] **Step 2: Ejecutar** → FAIL.
- [ ] **Step 3: Implementar** copiando la estructura de `BunnyHttpClient` (sin redirecciones, `nanoTime`, `reader` virtual, `@PreDestroy`) y el cuerpo de `VerifyWebhook.java` verbatim.
- [ ] **Step 4: Ejecutar** → PASS.
- [ ] **Step 5: Commit** `feat(media): cliente HTTP y firmas del servicio de vídeo`.

### Task 4: `FakeVideoService` y soporte de pruebas

**Files:**
- Create: `backend/src/test/java/cloud/aulasvirtuales/lms/support/FakeVideoService.java`, `support/VideoServiceTestSettings.java`
- Modify: `backend/src/test/java/cloud/aulasvirtuales/lms/material/internal/MaterialFlowSupport.java` (helper `setVideoProvider(MediaProvider|null)` que sustituye a `setBunnyEnabled`), nuevo `VideoServiceFlowSupport.java` (clon de `VideoFlowSupport`)

**Interfaces:**
- Produces: `FakeVideoService.get()`, constantes `API_KEY`, `PROJECT_ID`, `PLAYBACK_SECRET`, `WEBHOOK_SECRET`, helpers del §8 del spec; `VideoServiceTestSettings.configure(PlatformSettings, UUID actor, String baseUrl)` fija `api_base_url=baseUrl`, `delivery_base_url=baseUrl + "/delivery"`, y el resto de constantes; `VideoServiceFlowSupport` con `requestServiceVideo(...)`, `completeServiceVideo(itemId)`, `postWebhook(event, videoId, bodyMutator)`.

- [ ] **Step 1: Escribir el fake** (rutas del §8 del spec; `POST /v1/videos` guarda el cuerpo recibido para asertos, devuelve `201` con `upload.url = baseUrl + "/bucket/" + id`, y `PUT /bucket/{id}` acepta cualquier cuerpo; `failWith` evaluado antes de la clave, como `FakeBunny`).
- [ ] **Step 2: Test de humo** `FakeVideoServiceTest` (crear → GET → complete → ready con `setStatus`).
- [ ] **Step 3: Ejecutar** → PASS.
- [ ] **Step 4: Commit** `test(media): FakeVideoService y soporte de flujos`.

### Task 5: Controlador de plataforma, probador y DTOs

**Files:**
- Create: `media/internal/web/PlatformVideoServiceController.java`, `VideoServiceSettingsDtos.java`, `media/internal/videoservice/VideoServiceConnectionTester.java`
- Modify: `auth/internal/security/RateLimitFilter.java` (`/api/platform/settings/video-service/test` y `/sync-origins` 10/min)
- Test: `media/internal/web/PlatformVideoServiceControllerTest.java`

**Interfaces:**
- Consumes: Task 2, 3, 4. `VideoServiceOriginsSync` llega en Task 10: aquí el `POST /sync-origins` se cablea contra una interfaz `OriginsSync { SyncResult sync(); }` con una implementación provisional que devuelve `GET /v1/allowed-origins` sin `PUT` (se sustituye en Task 10).
- Produces: `GET /api/platform/settings/video-service` → `VideoServiceView(List<SettingView> fields, boolean configured, boolean playbackReady, boolean webhookReady, String webhookUrl, String deliveryOrigin, List<String> desiredOrigins, OriginsStatus origins, String corsRuleJson)`; `PUT` con `VideoServiceUpdate` (campos opcionales con `@Size` según validadores; `null` = sin cambio; blanco borra no-secreto y conserva secreto); `POST /test` → `TestResult(ok, step, message, elapsedMs)`; `POST /sync-origins` → `SyncResult(List<String> origins, int max, boolean changed, boolean overflow)`.

- [ ] **Step 1: Tests que fallan**: GET enmascara secretos (`value` null, `last4`); PUT con `project_id` distinto y vídeos `VIDEO_SERVICE` existentes → 422 `error.media.project-in-use`; PUT con `api_key` distinta y vídeos existentes → 200; `/test` con el fake: `ok=true, step="delivery"`; con `failWith(GET,/v1/allowed-origins,401)` → `ok=false, step="auth"`; `/test` audita `videoservice.test`; `/test` 11.ª llamada en un minuto → 429; sin `PLATFORM_ADMIN` → 403.
- [ ] **Step 2: Ejecutar** → FAIL.
- [ ] **Step 3: Implementar** (clonar `PlatformBunnyController`, `BunnySettingsDtos`, `BunnyConnectionTester`; `HEAD <delivery>/assets/player.js` con el mismo `HttpClient`).
- [ ] **Step 4: Ejecutar** → PASS.
- [ ] **Step 5: Commit** `feat(platform): consola de ajustes del servicio de vídeo (API)`.

### Task 6: Selección del proveedor por institución

**Files:**
- Modify: `material/internal/QuotaService.java`, `material/internal/web/PlatformQuotaController.java`, `material/internal/web/QuotaDtos.java`, `media/Videos.java` (+ `MediaService.videoServiceConfigured()`)
- Test: `material/internal/VideoServiceProviderSelectionTest.java` (nuevo, extiende `VideoServiceFlowSupport`), `PlatformQuotaControllerTest` (si existe, extender)

**Interfaces:**
- Produces: `QuotaService.videoDestination()` según la tabla §3.2; `QuotaService.videoProviderOverride(): Optional<MediaProvider>`, `setVideoProvider(MediaProvider nullable)`; `VideoProviderUpdate(MediaProvider videoProvider)` (nullable; `YOUTUBE` → 422); `VideoProviderDto(UUID tenantId, MediaProvider videoProvider, MediaProvider effectiveProvider, boolean bunnyConfigured, boolean videoServiceConfigured, long s3MaxVideoBytes, long videoServiceMaxVideoBytes)`; `QuotaView.destination` puede ser `VIDEO_SERVICE`; `videoMax` para `VIDEO_SERVICE` = `min(<máximo por vídeo efectivo: tenant > ajuste > BUILTIN_MAX_VIDEO_BYTES 1 GiB>, 5_000_000_000L)` (spec §3.2; **no** `VideoLimits.maxVideoBytes()`, que es la base del corte de Bunny).

- [ ] **Step 1: Tests que fallan**: las siete filas de la tabla §3.2 (configurar/limpiar `VideoServiceTestSettings` y `BunnyTestSettings`); `PUT video-provider {"videoProvider":null}` vuelve al defecto; `{"videoProvider":"YOUTUBE"}` → 422; auditoría `material.video_provider.update` con `tenant=<id> provider=<x|default>`; `GET …/material/quota` expone `videoProvider:"VIDEO_SERVICE"` y `maxVideoBytes` acotado.
- [ ] **Step 2: Ejecutar** → FAIL.
- [ ] **Step 3: Implementar**; eliminar el mapeo provisional de Task 1 y todo uso de `bunnyEnabled`.
- [ ] **Step 4: Ejecutar** → PASS; también `-Dtest='VideoUploadFlowTest,S3VideoUploadFlowTest'` (Bunny y S3 siguen funcionando con `setVideoProvider`).
- [ ] **Step 5: Commit** `feat(material): destino de vídeo por institución con VIDEO_SERVICE por defecto`.

### Task 7: Subida: crear, completar, renovar (backend)

**Files:**
- Modify: `media/Videos.java` (+ records `RemoteUpload`, `UploadGrant` en `media/`), `media/internal/MediaService.java`, `material/internal/MaterialService.java`, `material/internal/MaterialViews.java`, `material/internal/web/MaterialController.java` + `MaterialRequests.java` (`durationSeconds` en `CreateVideoUpload`), `shared/error/ErrorCode.java`, `backend/src/main/resources/messages.properties`, `messages_en.properties`
- Test: `material/internal/VideoServiceUploadFlowTest.java`

**Interfaces:**
- Consumes: Task 1–6.
- Produces: `Videos.createRemoteUpload(UUID videoId, UUID tenantId, String title, String filename, long sizeBytes, String contentType, Integer durationSeconds): RemoteUpload`; `registerVideoService(UUID videoId, RemoteUpload r, String title, long declaredBytes, UUID createdBy): VideoView`; `discardRemoteUpload(RemoteUpload)`; `completeVideoServiceUpload(UUID videoId, Integer durationSeconds): VideoView` (lanza `DomainException` con los códigos del §3.3.3); `renewVideoServiceUpload(UUID): UploadGrant`; `VideoUploadTicket.videoService(UUID itemId, UploadGrant g)` → `provider="VIDEO_SERVICE"`, `uploadUrl`, `headers`, `expiresAt`; `ErrorCode.VIDEO_UPLOAD_NOT_VISIBLE(409)`, `VIDEO_UPLOAD_EXPIRED(410)`, `VIDEO_UPLOAD_NOT_PENDING(409)`; `MaterialService.videoContentTypeForService(String): String` (minúsculas, sin parámetros, valida la regex o `VIDEO_FORMAT_UNSUPPORTED`).

- [ ] **Step 1: Tests que fallan** (lista del §8 del spec, `VideoServiceUploadFlowTest`): entre ellos `ticketCarriesProviderAndNoStore`, `createSendsExternalIdCollectionTitleAndAnalysis` (inspeccionar el cuerpo guardado por el fake: `externalId == videoId`, `collection == tenantId`, `analysis.enabled == true`, `durationSec == 90`), `createRetriesWithoutAnalysisOn403`, `contentTypeIsLowercased` (`Video/MP4;codecs=x` → `video/mp4`), `txFailureAfterCreateDeletesRemote` (provocar el fallo de la segunda transacción con una sección borrada entre el create remoto y el registro, usando un `TransactionSynchronization` de test o un `@MockitoSpyBean` sobre `Videos.registerVideoService`; elegir la vía más simple que compile en el módulo), `completeNotFoundRetriesLater` (409 del fake → 409 `VIDEO_UPLOAD_NOT_VISIBLE`, fila sin cambios), `completeSizeMismatchFails`, `renewExpiredFails410`, `quotaCheckedAtTicketAndComplete`, `onlyEditors`, `crossTenant404`, `concurrentTicketsRespectQuota`.
- [ ] **Step 2: Ejecutar** → FAIL.
- [ ] **Step 3: Implementar** según §3.3 del spec (orden de bloqueos curso → institución → fila; `NOT_SUPPORTED` en `create/complete/renew`; `discardRemoteUpload` con `try/catch` y log de clase).
- [ ] **Step 4: Ejecutar** → PASS.
- [ ] **Step 5: Commit** `feat(material): subida directa al servicio de vídeo (crear, completar, renovar)`.

### Task 8: Webhook, relectura, sondeo, limpieza y borrado

**Files:**
- Create: `media/internal/web/VideoServiceWebhookController.java`
- Modify: `media/internal/MediaService.java` (`onVideoServiceWebhook`, `refreshFromProvider` por proveedor, `delete`, `staleUploads/confirmAbandoned/lockAbandoned/deleteAbandoned`), `media/internal/MediaJobs.java` (`pollPending` por proveedor + sondeo de análisis; `processDeletions` por proveedor con reintento de cortesía), `media/internal/MediaScheduler.java` (puertas), `auth/internal/SecurityConfig.java` (líneas 37 y 66), `auth/internal/security/RateLimitFilter.java` (`/api/webhooks/video-service` 300)
- Test: `material/internal/VideoServiceWebhookFlowTest.java`, `VideoServiceDeletionFlowTest.java`, `media/internal/MediaJobsVideoServiceTest.java`

**Interfaces:**
- Consumes: Task 3 (`verifyWebhook`), Task 7.
- Produces: `POST /api/webhooks/video-service` (§3.4); `MediaService.onVideoServiceWebhook(String videoId, String event, Integer arev)`; `Videos.refreshFromProvider(UUID)` cubre `VIDEO_SERVICE`; `RemoteDeletions` con `provider`.

- [ ] **Step 1: Tests que fallan**: `VideoServiceWebhookFlowTest` — `missingHeaders401`, `badSignature401`, `staleTimestamp401`, `bodyOver64Kb401`, `unknownVideo200WithoutFetch`, `readyPublishesEventOnce` (`@RecordApplicationEvents`), `readyThenUploadCompletedOutOfOrderKeepsReady`, `uploadFailedSetsErrorCode`, `analysisReadyStoresArev`, `tenantIsolation` (el webhook de un vídeo del tenant A actualiza solo A), `noRereadWithin10s`, `bodyStatusIsIgnored` (cuerpo dice `ready`, fake dice `processing` → `PROCESSING`); `VideoServiceDeletionFlowTest` — `removeItemEnqueuesProviderDeletion`, `processDeletionsCallsDeleteFilesTrue`, `404CountsAsDone`, `courtesyRetryAfterFirstOk`; `MediaJobsVideoServiceTest` — `pollPendingRefreshesVideoServiceRows`, `pollsReadyVideosWithRunningAnalysis`, `cleanupRemovesAbandonedVideoServiceUploads`.
- [ ] **Step 2: Ejecutar** → FAIL.
- [ ] **Step 3: Implementar** (clonar `BunnyWebhookController`; `readBounded` con 64 KB; despacho por proveedor en `MediaService`/`MediaJobs`; `MediaScheduler.poll()` corre si `bunnyConfigured() || videoServiceConfigured()`).
- [ ] **Step 4: Ejecutar** → PASS; además `BunnyWebhookFlowTest`, `VideoUploadFlowTest` → PASS (sin regresión).
- [ ] **Step 5: Commit** `feat(media): webhook, sondeo, limpieza y borrado remoto para VIDEO_SERVICE`.

### Task 9: Reproducción (backend) y comentarios

**Files:**
- Modify: `media/PlaybackUrl.java` (campos `protocol`, `base`, `playerOrigin`), `media/internal/MediaService.java` (`playbackUrl` por proveedor), `material/internal/MaterialService.java` (`playback`: `VIDEO_SERVICE` en `PROCESSING|READY`), `material/internal/MaterialViews.java` (`PlaybackView` + 3 campos; `VideoInfo.hasKnowledge`), `forum/internal/VideoSpaces.java:42`
- Test: `material/internal/VideoServicePlaybackFlowTest.java`, `forum/internal/VideoSpacesTest` (extender si existe; si no, caso en el flow test)

**Interfaces:**
- Produces: `PlaybackUrl(String embedUrl, String protocol, String base, String playerOrigin, Instant expiresAt)`; `PlaybackView(String type, String protocol, String embedUrl, String base, String playerOrigin, String url, Instant expiresAt)` con fábricas `iframe(PlaybackUrl)` y `file(url, expiresAt)`; `GET /api/tenant/items/{id}/playback` devuelve `protocol:"video-service"`, `embedUrl` con `&progress=5`, `base`, `playerOrigin`, `expiresAt = now + playbackTtl`.

- [ ] **Step 1: Tests que fallan**: `tokenMatchesReferenceSigner` (recalcular `sig` con `VideoServiceSignatures.playbackToken` a partir de `exp` extraído de la URL), `expWithinTtl`, `processingIsPlayable`, `createdIs409`, `bunnyAndYouTubeKeepProtocol`, `commentSpaceExistsForReadyVideoServiceItem` (`VideoSpaces.byItem` → presente) y `absentWhileProcessing`.
- [ ] **Step 2: Ejecutar** → FAIL.
- [ ] **Step 3: Implementar**.
- [ ] **Step 4: Ejecutar** → PASS; `VideoPlaybackFlowTest`, `S3VideoEdgePlaybackFlowTest`, tests del foro de vídeo → PASS.
- [ ] **Step 5: Commit** `feat(material): reproducción embebida del servicio de vídeo con token local`.

### Task 10: Sincronización de orígenes permitidos

**Files:**
- Create: `media/internal/videoservice/VideoServiceOriginsSync.java`
- Modify: `media/internal/MediaScheduler.java` (`@Scheduled(fixedDelayString="${app.media.videoservice.origins-sync-delay:PT10M}", initialDelayString="PT2M")`), `PlatformVideoServiceController` (sustituir la implementación provisional; `sync()` tras `PUT`), `tenancy/TenantLookup.java` (+ `List<String> verifiedCustomHostnames()` con implementación JDBC global sin RLS en `tenancy/internal`), `storage/internal/BucketCorsPreparer.java` (`prepare(s3, bucket, baseDomain, List<String> extraOrigins)`; el llamador de «Preparar bucket» pasa `verifiedCustomHostnames()`), `storage/` (exponer en la interfaz pública del módulo un `Storage.prepareBucketCors(List<String> extraOrigins)` que use la configuración S3 vigente, para que `media` lo invoque sin depender de `internal`)
- Test: `media/internal/videoservice/VideoServiceOriginsSyncTest.java`

**Interfaces:**
- Consumes: `TenancyProperties.baseDomain()`.
- Produces: `VideoServiceOriginsSync.desired(): List<String>` (comodín primero, resto ordenado, ≤ 50), `sync(): SyncResult(origins, max, changed, overflow)` que, si `changed` y el S3 está configurado, llama a `Storage.prepareBucketCors(customHostnameOrigins)`; auditoría `videoservice.origins.sync` (`changed=<b> count=<n> cors=<specific|wildcard|skipped>`) y `videoservice.origins.overflow`.

- [ ] **Step 1: Tests que fallan**: `desiredHasWildcardFirstAndVerifiedCustomOnly` (dominios `PENDING` y `SUBDOMAIN` excluidos), `syncPutsOnlyWhenDifferent` (`count(PUT)` 1 tras dos `sync()`), `overflowSendsFirst50AndAudits` (51 dominios), `putAfterSettingsUpdate`, `changedListRewritesBucketCorsWithCustomDomains` (con `InMemoryObjectStorage`/fake S3 de los tests de `storage`: la regla contiene `https://<base>`, `https://*.<base>` y el dominio propio), `prepareBucketFromStorageScreenKeepsCustomDomains`.
- [ ] **Step 2: Ejecutar** → FAIL.
- [ ] **Step 3: Implementar**.
- [ ] **Step 4: Ejecutar** → PASS.
- [ ] **Step 5: Commit** `feat(media): sincronización de orígenes permitidos con el servicio de vídeo`.

### Task 11: Frontend — tipos, consola de ajustes, ficha de institución

**Files:**
- Modify: `frontend/src/lib/api/types.ts`, `frontend/src/components/app/platform-shell.tsx:50`, `frontend/messages/es.json`, `frontend/messages/en.json`, `frontend/src/app/platform/console/tenants/[id]/tenant-video-card.tsx`, `.../tenants/[id]/page.tsx`
- Create: `frontend/src/app/platform/console/settings/video-service/{page.tsx,lazy-video-service-form.tsx,video-service-form.tsx}`
- Test: `frontend/src/app/platform/console/settings/video-service/video-service-form.test.tsx`, `.../tenants/[id]/tenant-video-card.test.tsx`

**Interfaces:**
- Produces: tipos del §6 del spec (`VideoServiceSettings`, `VideoServiceTestResult`, `OriginsSyncResult`, `VideoProviderDto` nuevo, `MediaProvider` con `'VIDEO_SERVICE'`); namespace i18n `platformVideoService`; etiqueta de nav `videoService`.

- [ ] **Step 1: Tests que fallan**: formulario — campos secretos con `type="password"` y placeholder `••••<last4>`; `toBody` omite secretos no tecleados; «Probar conexión» muestra `Alert` con `step`; «Sincronizar» muestra `origins.length`; tarjeta — `Select` con cuatro opciones, `PUT` con `videoProvider:null` al elegir «Por defecto», alerta si no configurado, `Badge` con `effectiveProvider`.
- [ ] **Step 2: Ejecutar** `pnpm test -- video-service-form tenant-video-card` → FAIL.
- [ ] **Step 3: Implementar** (clonar `bunny-form.tsx`; `Select` de `@/components/ui`; textos es/en).
- [ ] **Step 4: Ejecutar** → PASS; `pnpm typecheck && pnpm lint` → PASS.
- [ ] **Step 5: Commit** `feat(console): ajustes del servicio de vídeo y selector de proveedor por institución`.

### Task 12: Frontend — subida y estado

**Files:**
- Modify: `frontend/src/lib/material/upload-task.ts`, `frontend/src/lib/material/hooks.ts:21`, `frontend/src/app/tenant/(app)/courses/[id]/content/add-file-dialog.tsx`, `item-row.tsx`, `frontend/src/lib/material/mp4/prepare.ts` (extraer `readDuration(file)`), `frontend/src/lib/env.ts`, `frontend/src/proxy.ts`, `frontend/src/lib/security/csp.ts` (`frameOnlyOrigins`), `frontend/wrangler.jsonc`, `frontend/wrangler.admin.jsonc`, `infra/docker-compose.prod.yml`, `infra/.env.example`
- Test: `frontend/src/lib/material/upload-task-video-service.test.ts`, `frontend/src/lib/security/csp.test.ts` (extender)

**Interfaces:**
- Consumes: `VideoServiceVideoUploadTicket`.
- Produces: `VideoUploadTask` con rama `VIDEO_SERVICE` (`#startPut` común; renovación si `expiresAt - now < 5 min`; `complete` con hasta 5 reintentos cada 3 s ante `VIDEO_UPLOAD_NOT_VISIBLE`; después `processing` + `#poll`); `hasPendingVideos` con `VIDEO_SERVICE`; `videoContentType(file)` minúsculas + mapa de extensiones; `CspOrigins.frameOnlyOrigins` (nuevo, solo `frame-src`) en `lib/security/csp.ts`; `proxy.ts` pasa `VIDEO_SERVICE_ORIGINS` a `connectOrigins` y `frameOnlyOrigins`.

- [ ] **Step 1: Tests que fallan** (clonar `upload-task-s3.test.ts`): `states queued→uploading→processing→done` (con `mockFetch` que devuelve el ítem `READY` en el segundo `GET material`), `renewsBeforePutWhenExpiring`, `completeRetriesOn409ThenProcessing`, `putSendsExactHeaders`, `jsonStringifyHidesUploadUrl`, `cancelDeletesItem`, `noMp4PrepForVideoService` (en `add-file-dialog.test`), `csp includes VIDEO_SERVICE_ORIGINS in frame-src and connect-src but not media-src`.
- [ ] **Step 2: Ejecutar** → FAIL.
- [ ] **Step 3: Implementar**.
- [ ] **Step 4: Ejecutar** → PASS; `pnpm typecheck && pnpm lint` → PASS.
- [ ] **Step 5: Commit** `feat(material): subida al servicio de vídeo desde el navegador y CSP`.

### Task 13: Frontend — reproducción, renovación, comentarios, reanudación

**Files:**
- Create: `frontend/src/lib/material/iframe-video-control.ts`
- Modify: `frontend/src/lib/progress/iframe-protocols.ts`, `frontend/src/lib/progress/use-iframe-progress.ts`, `frontend/src/app/tenant/(app)/courses/[id]/content/video-player.tsx`, `frontend/src/components/ui/video-frame.tsx` (prop `allow`), página del ítem (lectura de `?t=` → `initialTime`)
- Test: `frontend/src/lib/progress/iframe-protocols.test.ts` (extender), `frontend/src/lib/material/iframe-video-control.test.ts`, `.../content/video-player.test.tsx` (extender)

**Interfaces:**
- Produces: protocolo `'video-service'` en `useIframeProgress(protocol, src, beacon, active, {playerOrigin, onTokenExpired?, onError?})`; `createIframeVideoControl(iframeRef, playerOrigin): NativeVideoControl & {onTimeupdate(t)}`; `VideoPlayer` con `ready = status === 'READY' || (provider === 'VIDEO_SERVICE' && status === 'PROCESSING')` (aviso «procesando» encima del iframe en `PROCESSING`; comentarios solo en `READY`), muestra comentarios y conocimiento en la rama `video-service`; `embedUrl + '&start=<s>'` cuando procede.

- [ ] **Step 1: Tests que fallan**: `parsesVpPlayerTimeupdateAsTick`, `ignoresOtherOrigin`, `tokenExpiredCallsHandler`; control — `seek posts {source:'vp-host',name:'seek',time}` y `play`, `pause posts pause`, `currentTime reflects last timeupdate`; player — `rendersIframeWithStartParam`, `rendersIframeWhileProcessingForVideoServiceOnly` (S3 en `PROCESSING` sigue mostrando solo el aviso), `onTokenExpiredReloadsAndPostsSetSource` (mock de `usePlayback.reload` que resuelve un `base` nuevo), `showsCommentsPanelForVideoServiceOnlyWhenReady`.
- [ ] **Step 2: Ejecutar** → FAIL.
- [ ] **Step 3: Implementar** (`postMessage` siempre con `playerOrigin`, nunca `'*'`).
- [ ] **Step 4: Ejecutar** → PASS; `pnpm typecheck && pnpm lint` → PASS.
- [ ] **Step 5: Commit** `feat(material): reproductor embebido del servicio de vídeo con renovación y comentarios`.

### Task 14: e2e Playwright

**Files:**
- Create: `frontend/e2e/support/fake-video-service-api.ts`, `frontend/e2e/support/fake-embed.html` (página estática que emite `vp-player` `ready`/`timeupdate` y obedece `seek`), `frontend/e2e/material-video-service.spec.ts`
- Modify: configuración e2e para apuntar `media.videoservice.api_base_url` al fake (fijar los ajustes de plataforma por API con el usuario `root` al inicio del spec, como `BunnyTestSettings` hace en backend)

- [ ] **Step 1: Escribir el spec**: login docente → añadir vídeo (WebM grabado con `recordWebm`) → `page.route` del PUT al «bucket» → fila de subida → `processing` → el fake marca `ready` → badge desaparece → vista de alumno reproduce el iframe (fake-embed) → progreso registrado → `expectAccessible`.
- [ ] **Step 2: Ejecutar** `pnpm e2e -- material-video-service` → PASS.
- [ ] **Step 3: Commit** `test(e2e): flujo completo del servicio de vídeo`.

### Task 15: Documentación de despliegue y variables

**Files:**
- Modify: `docs/deploy.md` (nueva §33 «Proveedor de vídeo propio (V37)» con el contenido del §10 del spec), `docs/deploy.md` §9.5 (nota de que `bunny_enabled` ya no existe), `infra/.env.example`, `backend/README.md` (si lista variables)

- [ ] **Step 1: Escribir §33** (10.1 pasos manuales en el panel del servicio, 10.2 despliegue, 10.3 reversión, tabla de variables, humo).
- [ ] **Step 2: Commit** `docs(deploy): §33 proveedor de vídeo propio (V37)`.

## Fase B — conocimiento del vídeo

### Task 16: Ingesta del análisis

**Files:**
- Create: `media/internal/videoservice/VideoKnowledgeIngest.java`, `VideoKnowledgeStore.java`, `VideoChunkStore.java`, `VideoKnowledgeJobs.java`, evento `media/VideoKnowledgeReady.java`
- Modify: `media/internal/MediaScheduler.java` (`@Scheduled(fixedDelay=PT1M)` → `knowledgeJobs.tick()` por tenant con `runAs`), `media/internal/videoservice/VideoServiceHttpClient.java` (`getAnalysis`, `downloadArtifact(url, maxBytes)` sin auth)
- Test: `media/internal/videoservice/VideoKnowledgeIngestTest.java` (integración con `FakeVideoService.setKnowledge`), recursos `backend/src/test/resources/videoservice/{knowledge.sample.json,chunks.sample.jsonl,knowledge.sample.md}` (sintéticos, 3 capítulos, 12 chunks)

**Interfaces:**
- Produces: `VideoKnowledgeJobs.tick()`; `VideoKnowledgeStore.upsert(UUID videoId, UUID tenantId, KnowledgeDoc doc, String markdown)`; `VideoChunkStore.replace(UUID videoId, UUID tenantId, int arev, List<ChunkLine> lines)` (borra `arev` distinto, upsert por `(video_id, chunk_id)`, `text_hash = sha256(text)`); `VideoKnowledgeStore.find(UUID videoId): Optional<KnowledgeDoc>`; `hasKnowledge(UUID)`.

- [ ] **Step 1: Tests que fallan**: `ingestsKnowledgeAndChunks` (filas y `arev`), `rejectsKnowledgeOfOtherVideoOrArev`, `skipsInvalidChunkLinesAndCounts`, `newArevReplacesChunksAndKeepsEmbeddingsWithSameHash` (sembrar una fila de embedding con el mismo `text_hash` y comprobar que sigue), `tooLargeArtifactIsRejected` (`maxKnowledgeBytes` pequeño en el test), `tenFailuresMarkIngestFailedAndRefreshKeepsIt` (10 `failWith` seguidos → `analysis_ingest_failures = 10`, `INGEST_FAILED`; un `refreshFromProvider` posterior con el mismo `arev` no lo revierte; un `arev` nuevo sí y pone el contador a 0), `successResetsFailureCounter`, `rlsBlocksCrossTenantRead`.
- [ ] **Step 2: Ejecutar** → FAIL.
- [ ] **Step 3: Implementar** (descarga con tope por bytes leídos, no por `Content-Length`; `REQUIRES_NEW` para escribir; nunca loguear las URLs de artefactos).
- [ ] **Step 4: Ejecutar** → PASS.
- [ ] **Step 5: Commit** `feat(media): ingesta del conocimiento del vídeo (resumen, capítulos, transcripción, chunks)`.

### Task 17: Embeddings de los chunks

**Files:**
- Create: `media/internal/videoservice/VideoChunkIndexJobs.java`, `VideoChunkEmbeddingStore.java`
- Modify: `media/internal/MediaScheduler.java` (`@Scheduled(fixedDelay=PT2M)`)
- Test: `media/internal/videoservice/VideoChunkIndexJobsTest.java` (con el fake de IA existente, como `SemanticIndexJobsTest`)

**Interfaces:**
- Produces: `VideoChunkIndexJobs.tick()`; `VideoChunkEmbeddingStore.pending(model, dims, limit)`, `save(chunkId, tenantId, videoId, model, dims, float[] vector, float norm, byte[] hash)`; `search(UUID courseId, Set<UUID> visibleItemIds, String model, float[] query, int limit): List<Hit>` con `forum_dot`.

- [ ] **Step 1: Tests que fallan**: `embedsPendingChunksOutsideTransaction`, `skipsWhenEmbeddingDisabled`, `reembedsWhenModelChanges`, `poisonTextIsParkedAfterThreeStrikes`, `searchRanksByDotAndFiltersItems`.
- [ ] **Step 2: Ejecutar** → FAIL.
- [ ] **Step 3: Implementar** calcando `SemanticIndexJobs`/`EmbeddingStore`.
- [ ] **Step 4: Ejecutar** → PASS.
- [ ] **Step 5: Commit** `feat(media): embeddings de los chunks del vídeo`.

### Task 18: API de conocimiento y búsqueda

**Files:**
- Modify: `material/internal/web/MaterialController.java` (3 endpoints), `material/internal/MaterialService.java` (`knowledge(itemId)`, `knowledgeMarkdown(itemId)`, `searchVideos(courseId, q, limit)`), `material/Materials.java` (fachada `videoKnowledge`, `searchVideoChunks`), `material/internal/MaterialViews.java` (`VideoKnowledgeDto`, `VideoSearchHit`), `auth/internal/security/RateLimitFilter.java` (búsqueda 30/min), `shared/error/ErrorCode.java` (`VIDEO_SEARCH_NOT_READY` 503)
- Test: `material/internal/VideoSearchFlowTest.java`, `VideoKnowledgeApiFlowTest.java`

**Interfaces:**
- Produces: `GET /api/tenant/items/{itemId}/knowledge`, `GET /api/tenant/items/{itemId}/knowledge/markdown`, `GET /api/tenant/courses/{courseId}/videos/search?q&limit` (§3.9 del spec); `ItemView.video.hasKnowledge`.

- [ ] **Step 1: Tests que fallan**: `knowledgeVisibleToStudentOfPublishedItem`, `knowledge404ForDraftToStudent`, `markdownOnlyForEditors`, `searchReturnsVisibleItemsOnly`, `search503WithoutEmbeddings`, `searchRateLimited`, `hasKnowledgeFlagInMaterial`.
- [ ] **Step 2: Ejecutar** → FAIL.
- [ ] **Step 3: Implementar** (`AiGateway.embed` fuera de tx; candidatos ≤ 2 000; `snippet` ≤ 300 chars).
- [ ] **Step 4: Ejecutar** → PASS.
- [ ] **Step 5: Commit** `feat(material): API de conocimiento del vídeo y búsqueda semántica en los vídeos del curso`.

### Task 19: Frontend — panel de conocimiento y búsqueda

**Files:**
- Create: `.../content/lazy-video-knowledge-panel.tsx`, `video-knowledge-panel.tsx`, `video-search.tsx`
- Modify: `video-player.tsx` (montar el panel en la rama `video-service` y también en la rama `file` si `hasKnowledge`), `item-meta.tsx` (insignia «Transcrito»), página de contenido del curso (caja de búsqueda), `types.ts`, `messages/{es,en}.json`
- Test: `video-knowledge-panel.test.tsx`, `video-search.test.tsx`

- [ ] **Step 1: Tests que fallan**: pestañas renderizan `oneLine`, capítulos con `mm:ss`, clic en capítulo llama `control.seek(startSec, true)`, transcripción filtra por texto, sin conocimiento no renderiza nada, Markdown solo con `canEdit`; búsqueda — resultado navega a `?t=<startSec>`, `503` muestra «No disponible todavía».
- [ ] **Step 2: Ejecutar** → FAIL.
- [ ] **Step 3: Implementar** (texto plano siempre; `next/dynamic`).
- [ ] **Step 4: Ejecutar** → PASS; `pnpm build` (presupuesto de bundle) → PASS.
- [ ] **Step 5: Commit** `feat(material): panel de conocimiento del vídeo y búsqueda en los vídeos`.

### Task 20: Memoria y cierre

**Files:**
- Modify: `memory/context/estado-actual.md`, `memory/tasks/0008-despliegue-proveedor-video-service.md` (marcar lo hecho), `memory/knowledge/aprendizajes.md`, `memory/tasks/backlog.md`

- [ ] **Step 1: Actualizar** las notas (frontmatter `tipo/estado/fecha/tags`, wikilinks) con lo implementado, lo pendiente de despliegue y los aprendizajes.
- [ ] **Step 2: Suite completa**: `./mvnw -pl backend test` y `cd frontend && pnpm test && pnpm typecheck && pnpm lint && pnpm build` → PASS.
- [ ] **Step 3: Commit** `docs(memory): proveedor de vídeo propio implementado; pendiente de despliegue`.

---

## Auto-revisión del plan (hecha al escribirlo)

- **Cobertura del spec**: §3.1 → T2, T5, T11; §3.2 → T1, T6, T11; §3.3 → T7, T12; §3.4 → T8; §3.5 → T9, T13; §3.6 → T8; §3.7 → T6, T7; §3.8 → T10; §3.9 → T16–T19; §4 → T1; §7 (seguridad) distribuido en T3, T5, T8, T9, T12, T13, T16; §8 (pruebas) → cada tarea; §10 → T15.
- **Consistencia de tipos**: `RemoteUpload`/`UploadGrant` (T7) los consume `VideoUploadTicket.videoService` (T7) y el frontend `VideoServiceVideoUploadTicket` (T11/T12); `PlaybackUrl` con 5 campos (T9) ↔ `PlaybackDto` (T11/T13); `VideoProviderDto` (T6) ↔ tarjeta (T11); `SyncResult` (T5/T10) ↔ `OriginsSyncResult` (T11); `hasKnowledge` (T9 campo, T18 relleno, T19 uso).
- **Orden**: T1→T2→T3→T4→T5→T6→T7→T8→T9→T10 secuenciales (cada una compila sobre la anterior); T11–T13 pueden ir en paralelo entre sí tras T10; T14 tras T13; T16→T17→T18→T19 secuenciales tras T9; T15 y T20 al final.
