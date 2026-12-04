# Documentos: conexión con la clave y OCR listo para usar — plan de implementación

> **For agentic workers:** REQUIRED SUB-SKILL: superpowers:subagent-driven-development or superpowers:executing-plans. Los pasos usan casillas.

**Goal:** el administrador de plataforma conecta documentos pegando solo la clave; el módulo `media` ofrece «convierte este archivo» (texto, JSON e imágenes guardados en el almacenamiento privado y un evento al terminar); la consola de plataforma tiene «Probar OCR» para subir un archivo y ver el retorno completo.

**Architecture:** todo vive en el módulo `media`: paquete nuevo `media.internal.documents` (ajustes, conexión, trabajos, recogida), reutilizando `VideoServiceClients`, el receptor `/api/webhooks/video-service` y los ajustes cifrados. El envío es síncrono en la petición (`platform-app`); la recogida es una tarea con arriendo de fila en `app`, y el webhook solo adelanta la revisión. La tabla `media_document_job` (V65) es global y la comparten las dos instancias.

**Tech Stack:** Spring Boot / Java 21, Jackson 3 (`tools.jackson`), Flyway, JUnit 5 + AssertJ, `FakeVideoService`, `InMemoryObjectStorage`; SDK `com.kiwikoders.video:video-sdk:0.8.0`; Next.js + next-intl + Vitest.

**Spec:** `docs/superpowers/specs/2026-12-04-documentos-conexion-y-ocr-diseno.md` (autoridad). Guía del servicio: `../VideoProcessor/docs/integration/documents.md`.

**Dónde se trabaja:** un git worktree en la rama `documentos-ocr` (superpowers:using-git-worktrees), creada desde `main`.

## Global Constraints

- Sin `git push`, etiqueta ni despliegue sin la aprobación del usuario, paso a paso. La prueba real de OCR (gasta GPU) se aprueba aparte.
- Cada commit termina con `Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>`. Mensajes en español con prefijo convencional (`feat(media): …`).
- No añadir a ningún commit los archivos sin seguimiento que ya están en el repo (`.impeccable/`, `aulasvirtuales-promo/`, `build/`, `docs/*.docx|xlsx|pptx`, `docs/demo-fase-1/`…): `git add` solo con rutas explícitas.
- Comentarios de código en inglés, formato Natural Docs (`Function:`, `Parameters:`, sin `@param`). Si se toca un archivo con comentarios en español, se traducen (`VideoServiceConnector`, `VideoServiceWebhookController`, `VideoServiceClients`…).
- Primero la prueba, después el código.
- SDK `com.kiwikoders.video:video-sdk` `0.7.0` → `0.8.0` (Maven Central). No se cambian el gateway, el SDK ni ComputeHub.
- Ajustes nuevos: `media.documents.api_key` (cifrado), `media.documents.project_id`, `media.documents.webhook_secret` (cifrado), `media.documents.secrets_version`, `media.documents.ocr` (`on`|`off`, ausente = `on`). La URL del servicio es `media.videoservice.api_base_url` (por omisión `https://video-api.kiwikoders.com`).
- Misma URL de webhook para video y documentos: `/api/webhooks/video-service` (`VideoServiceProperties.webhookUrl()`). Mismo proyecto: claves de proyectos distintos se rechazan en los dos sentidos.
- Crear documento: `fromUpload`, `externalId` = id del trabajo, `expiresInDays(7)`, `outputs ["json","md","images"]`, `ocr` = `force` si se pide OCR y `off` si no (nunca `auto`).
- Recogida cada 15 s; plazo de 2 h desde el envío; 10 fallos reales dan el trabajo por fallido; los transitorios (`isTransient()`) no cuentan. Fallido por plazo o por fallos ⇒ `deleteDocument(id, true)`.
- Topes de salida: JSON 32 MiB, Markdown 8 MiB, cada imagen 16 MiB, 500 imágenes, 200 MiB en total. Respuestas JSON de las llamadas de documentos: 4 MiB (las de video siguen en 256 KiB).
- Almacenamiento: `platform/prv/documents/<trabajo>/` (pruebas) y `t/<tenant>/prv/documents/<trabajo>/` (instituciones); dentro, `document.md`, `document.json`, `images/<sha256>.png`. Toda clave lleva `/prv/`.
- Prueba en consola: archivo de hasta 10 MB; vistas previas de Markdown y JSON con los primeros 200 KB; borrado automático de las pruebas a los 7 días.
- Ningún secreto, clave ni URL firmada en logs, columnas, respuestas (salvo URL prefirmadas de nuestro almacenamiento) ni `toString()`. De una `VideoServiceException` se registran solo `status()` y `code()` (`VideoServiceClients.safeDescription`).
- Flyway `V65`, primera línea `-- compat: additive`. Sin GRANT (default privileges).
- Frontend: antes de escribir código de Next, leer la guía que toque en `frontend/node_modules/next/dist/docs/` (`frontend/AGENTS.md`). Textos en `messages/es.json` y `messages/en.json`.
- Comandos: `cd backend && ./mvnw -B verify` (una prueba: `./mvnw -B test -Dtest=Name`); `cd frontend && pnpm test && pnpm typecheck && pnpm lint && pnpm build` con Node 24 (`source ~/.nvm/nvm.sh && nvm use 24`).

## Review Focus

1. **Guardar la clave de documentos rompe el video.** Documentos nunca escribe `media.videoservice.*`; registra la misma URL de webhook; desconectar uno no toca al otro; la clave de documentos pegada en video se rechaza antes de `connectIntegration`. Fijado en Task 1 (`savingDocumentsKeyLeavesVideoSettingsUntouched`, `documentsKeyInVideoFieldIsRejectedBeforeConnect`).
2. **Un aviso queda sin atender por compartir receptor.** La firma se verifica con el secreto de video y, si falla o falta, con el de documentos; los avisos de video siguen igual. Fijado en Task 3 (`documentEventSignedWithDocumentsSecretMarksJobDue`, `videoEventsUnchanged`).
3. **Objetos fuera de `/prv/` o con un nombre que viene del servicio.** El nombre de una imagen se valida (`^images/extracted/[0-9a-f]{64}\.png$`) antes de usarlo en una clave, así que nada como `../` llega al almacenamiento. Fijado en Task 4 (`everyStoredKeyContainsPrv`, `foreignImageNameFailsTheJob`).
4. **Dos instancias recogen el mismo trabajo:** dos eventos, o una borra el remoto mientras la otra descarga. Arriendo con `lease_token` y escritura final condicionada a ese token. Fijado en Task 4 (`twoCollectorsPublishOneEvent`).
5. **Fuga de secretos o URL firmadas** en la base, en logs o en el mensaje de error que viene del servicio. Fijado en Tasks 2 y 4 (`noSecretOrSignedUrlInRowsOrLogs`, `remoteErrorMessageIsStoredWithoutUrls`).

## File Structure

| Ruta (bajo `backend/src/main/java/cloud/aulasvirtuales/lms/` salvo indicación) | Qué |
|---|---|
| `backend/pom.xml` | SDK a `0.8.0` |
| `settings/SettingKeys.java`, `settings/internal/SettingRegistry.java` | claves `media.documents.*` |
| `media/internal/documents/DocumentsConfig.java`, `DocumentsConfigProvider.java` | ajustes vigentes (descifrados, `toString` enmascarado) |
| `media/internal/documents/DocumentsConnector.java`, `DocumentsSecretsRefresher.java` | conectar, refrescar y desconectar |
| `media/internal/videoservice/VideoServiceConnector.java`, `VideoServiceClients.java` | endurecer video; cliente de documentos con 4 MiB |
| `media/internal/web/PlatformDocumentsSettingsController.java`, `DocumentsDtos.java` | ajustes de documentos y API de pruebas |
| `backend/src/main/resources/db/migration/V65__media_document_job.sql` | tabla de trabajos |
| `media/DocumentConversions.java`, `DocumentConversionRequest.java`, `DocumentConversionView.java`, `DocumentConverted.java`, `DocumentConversionFailed.java` | API pública y eventos |
| `media/internal/documents/DocumentJobStore.java`, `DocumentConversionService.java`, `SignedUploader.java` | trabajos y envío |
| `media/internal/documents/DocumentCollector.java`, `DocumentScheduler.java` | recogida, guardado, limpieza |
| `media/internal/web/VideoServiceWebhookController.java` | eventos `document.*` y doble secreto |
| `media/internal/web/PlatformDocumentTestsController.java` | «Probar OCR» |
| `shared/error/ErrorCode.java`, `shared/error/ProblemAdvice.java`, `messages*.properties` | códigos y textos nuevos |
| `backend/src/test/java/cloud/aulasvirtuales/lms/support/FakeVideoService.java`, `VideoServiceTestSettings.java` | rutas `/v1/documents`, claves por servicio |
| `backend/src/test/java/cloud/aulasvirtuales/lms/RlsInvariantTest.java`, `backup/internal/BackupFlowTest.java` | exclusiones |
| `frontend/src/app/platform/console/settings/video-service/documents-section.tsx` (+ test) | sección Documentos |
| `frontend/src/app/platform/console/settings/ocr-test/` (`page.tsx`, `ocr-test-panel.tsx`, test) | página «Probar OCR» |
| `frontend/src/lib/api/types.ts`, `frontend/src/components/app/platform-shell.tsx`, `frontend/messages/{es,en}.json`, `frontend/src/i18n/zones.ts` | tipos, navegación, textos |
| `docs/deploy.md` §33, `memory/…`, `CHANGELOG.md` | documentación y memoria |

### Task 1: SDK 0.8.0, ajustes y conexión de documentos

**Files:** `backend/pom.xml`; `settings/SettingKeys.java`; `settings/internal/SettingRegistry.java`; `media/internal/documents/{DocumentsConfig,DocumentsConfigProvider,DocumentsConnector,DocumentsSecretsRefresher}.java`; `media/internal/videoservice/{VideoServiceConnector,VideoServiceClients}.java`; `media/internal/web/{PlatformDocumentsSettingsController,DocumentsDtos}.java`; `messages.properties`, `messages_en.properties`; tests `media/internal/documents/DocumentsConnectorTest.java`, `media/internal/web/PlatformDocumentsSettingsControllerTest.java`, `PlatformVideoServiceControllerTest.java` (casos nuevos); `support/FakeVideoService.java`, `support/VideoServiceTestSettings.java`.

**Interfaces:**
- Produce `SettingKeys.DOCUMENTS_API_KEY|DOCUMENTS_PROJECT_ID|DOCUMENTS_WEBHOOK_SECRET|DOCUMENTS_SECRETS_VERSION|DOCUMENTS_OCR|DOCUMENTS_REGISTERED_WEBHOOK_URL` y la lista `SettingKeys.DOCUMENTS`. Validación igual que su par de video (`VS_API_KEY`, `VS_PROJECT_ID`, `VS_WEBHOOK_SECRET`, 64 hex, `on|off`, ≤ 4096).
- `public record DocumentsConfig(String apiBaseUrl, String projectId, String apiKey, String webhookSecret, String ocr)`, con `isConfigured()` (clave y proyecto), `canVerifyWebhooks()` y `ocrRequested()` (ausente = on).
- `DocumentsConfigProvider.current()`, `require()` (`DomainException(ErrorCode.DOCUMENTS_NOT_CONFIGURED)`, 409).
- `DocumentsConnector.save(UUID actor, String typedApiKey, String ocr)`, `refresh()`, `disconnect(UUID actor)`.
- `VideoServiceClients.callDocuments(DocumentsConfig c, Function<VideoServiceClient,T> op)`, con `MAX_DOCUMENT_RESPONSE_BYTES = 4 * 1024 * 1024`.
- REST (`PLATFORM_ADMIN`): `GET|PUT /api/platform/settings/video-service/documents` y `DELETE /api/platform/settings/video-service/documents/connection`. El cuerpo es `DocumentsUpdate(@Size(max=300) String apiKey, @Pattern("on|off") String ocr)`; la respuesta, `DocumentsView(boolean configured, boolean apiKeySet, String projectId, boolean webhookReady, boolean webhookRegistered, String webhookUrl, boolean ocr)`.
- `FakeVideoService.keyScope(String apiKey, String projectId, List<String> services)`: `GET /v1/integration` y `POST /v1/integration/connect` responden según el `Authorization`, con `services` y `playback: null` cuando falta `video`.

- [ ] Pruebas que fallan (`DocumentsConnectorTest`, controlador):
  - `savesOnlyKeyWithDocumentsService`: una clave con `services=["video"]` ⇒ `VALIDATION` con la clave de mensaje `error.media.documents-key-not-documents`, ningún `POST /v1/integration/connect` (`fake.count("POST","/v1/integration/connect") == 0`) y ningún ajuste escrito.
  - `rejectsOtherProjectBothWays`: video en `prj_A` y documentos en `prj_B` ⇒ rechazo con `error.media.documents-project-mismatch`; al revés, una clave de video de `prj_B` con documentos en `prj_A` se rechaza con la misma clave.
  - `savingDocumentsKeyLeavesVideoSettingsUntouched`: la instantánea de las claves `SettingKeys.VIDEO_SERVICE` es idéntica antes y después; el webhook registrado es `props.webhookUrl()`.
  - `documentsOnlyInstallWorks`: sin video, `save` guarda la clave, el proyecto, el secreto y la versión; `DocumentsView.configured == true`.
  - `rejectedWebhookUrlConnectsWithoutIt`: con `fake.rejectWebhookUrl()` guarda igual y `webhookRegistered == false`.
  - `refreshPicksRotatedSecret`: tras `fake.rotate…`, `refresh()` cambia `media.documents.webhook_secret` y no toca los de video.
  - `crossDisconnects`: desconectar documentos deja video conectado, y al revés.
  - `documentsKeyInVideoFieldIsRejectedBeforeConnect` (en `PlatformVideoServiceControllerTest`): `PUT /api/platform/settings/video-service` con una clave `services=["documents"]` ⇒ 422 sin connect; una respuesta sin `services` (gateway antiguo) se sigue aceptando. `videoRefreshSkipsNullPlayback`: `refresh()` de video con `playback: null` no lanza ni escribe.
  - `toStringMasksSecrets`: `DocumentsConfig.toString()` no contiene la clave ni el secreto.
- [ ] `cd backend && ./mvnw -B test -Dtest='DocumentsConnectorTest,PlatformDocumentsSettingsControllerTest,PlatformVideoServiceControllerTest'` falla (las clases no existen).
- [ ] Implementación. Decisiones:
  - `DocumentsConnector` sigue el flujo de `VideoServiceConnector`: `getIntegration` → comprobaciones → `connectIntegration(webhookUrl)` (si da 400, otra vez con `null`) → `settings.update`, todo en una sola escritura. El `ocr` solo, sin clave escrita, guarda sin llamar al servicio.
  - Guardado de video: rechaza si `!view.services().isEmpty() && !view.services().contains("video")` (`error.media.video-service-key-not-video`) o si el proyecto difiere del de documentos. `obtained()` no lee `playback` nulo; `refresh()` de video sale con un aviso si es nulo.
  - Se añade `media.documents.registered_webhook_url` (no está en la lista del spec) para que la pantalla diga si el webhook quedó registrado.
  - `DocumentsSecretsRefresher`: `@ConditionalOnProperty(app.scheduling.enabled)`, el mismo plazo que el de video y separado de él: un fallo de uno no frena al otro.
- [ ] Las mismas pruebas pasan; además `./mvnw -B test -Dtest='Video*'`.
- [ ] Commit `feat(media): conexión de documentos con solo la clave y SDK 0.8.0`.

### Task 2: tabla de trabajos y envío

**Files:** `db/migration/V65__media_document_job.sql`; `media/{DocumentConversions,DocumentConversionRequest,DocumentConversionView,DocumentConverted,DocumentConversionFailed}.java`; `media/internal/documents/{DocumentJobStore,DocumentConversionService,SignedUploader}.java`; `shared/error/ErrorCode.java`; `messages*.properties`; tests `media/internal/documents/DocumentSubmitTest.java`, `RlsInvariantTest.java`, `BackupFlowTest.java`; `FakeVideoService.java` (rutas `POST /v1/documents`, `PUT /upload/<id>`, `POST /v1/documents/{id}/upload/complete`, `GET|DELETE /v1/documents/{id}`).

**Interfaces:**
- Tabla `media_document_job`: `id uuid PK`, `tenant_id uuid NULL REFERENCES tenant(id) ON DELETE CASCADE`, `reference varchar(200)`, `filename varchar(255) NOT NULL`, `content_type varchar(120) NOT NULL`, `size_bytes bigint NOT NULL`, `ocr boolean NOT NULL`, `status varchar(16) NOT NULL CHECK (status IN ('SUBMITTING','PROCESSING','READY','FAILED'))`, `remote_id varchar(64)`, `remote_deleted boolean NOT NULL DEFAULT false`, `pages int`, `scanned_pages int`, `image_count int`, `output_bytes bigint`, `warnings jsonb`, `error_code varchar(64)`, `error_message varchar(500)`, `storage_prefix varchar(200) NOT NULL`, `failures int NOT NULL DEFAULT 0`, `next_check_at timestamptz`, `lease_until timestamptz`, `lease_token uuid`, `created_at`, `submitted_at`, `finished_at`, `updated_at timestamptz`. Índices `(next_check_at) WHERE status='PROCESSING'`, `(tenant_id, created_at DESC)` y `(remote_id)`.
- `public interface DocumentConversions { DocumentConversionView request(DocumentConversionRequest r); Optional<DocumentConversionView> find(UUID id, UUID tenantId); List<DocumentConversionView> list(UUID tenantId, int limit); void delete(UUID id, UUID tenantId); }`. Con `tenantId` nulo son las pruebas de plataforma; toda consulta filtra `tenant_id IS NOT DISTINCT FROM ?`.
- `public record DocumentConversionRequest(String filename, String contentType, long sizeBytes, InputStreamSource content, UUID tenantId, String reference, Boolean ocr)`; con `ocr` nulo vale el ajuste.
- `public record DocumentConversionView(UUID id, UUID tenantId, String reference, String filename, String contentType, long sizeBytes, String status, boolean ocr, Integer pages, Integer scannedPages, Integer imageCount, List<String> warnings, String errorCode, String errorMessage, String storagePrefix, Instant createdAt, Instant finishedAt)`.
- `ErrorCode.DOCUMENTS_NOT_CONFIGURED` (409), `DOCUMENT_FILE_INVALID` (422, tipo no admitido o vacío) y `DOCUMENT_FILE_TOO_LARGE` (413).

- [ ] Pruebas que fallan (`DocumentSubmitTest`):
  - `submitCreatesUploadsAndCompletes`: un PDF de 2 KB ⇒ `POST /v1/documents` con el cuerpo `externalId == jobId`, `expiresInDays == 7`, `options.outputs == ["json","md","images"]`, `options.ocr == "force"`; el `PUT` lleva exactamente `upload.headers` y los 2 KB; después `complete`. La vista queda `PROCESSING` con `remote_id` y `next_check_at` ≈ ahora + 15 s.
  - `ocrOffSendsOff`: con `ocr=false` el cuerpo lleva `"ocr":"off"`; el valor `auto` nunca aparece en ningún cuerpo.
  - `serviceFailureLeavesJobFailed`: `fake.failWith("POST","/v1/documents",422,"OCR_NOT_AVAILABLE")` ⇒ la vista es `FAILED` con `errorCode == "OCR_NOT_AVAILABLE"`, sin excepción.
  - `rejectsUnsupportedType`: `application/zip` ⇒ `DOCUMENT_FILE_INVALID` y ninguna fila.
  - `notConfigured` ⇒ `DOCUMENTS_NOT_CONFIGURED`.
  - `tenantScoping`: `find(id, otroTenant)` está vacío; `find(id, null)` no ve trabajos de institución.
  - `noSecretOrSignedUrlInRowsOrLogs`: ninguna columna de texto de la fila ni ninguna línea capturada del log (`OutputCaptureExtension`) contiene la clave, el secreto, `X-Amz-` ni la URL de subida.
  - `RlsInvariantTest` y `BackupFlowTest`: `media_document_job` está en sus listas de exclusión, con un comentario que dice que es global, que el módulo la aísla y que no se respalda (V65).
- [ ] `./mvnw -B test -Dtest='DocumentSubmitTest,RlsInvariantTest,BackupFlowTest,MigrationHeaderTest'` falla.
- [ ] Implementación. Decisiones:
  - El `content_type` se normaliza (minúsculas, sin parámetros) y debe estar entre los de la guía §2.3. Si falta o es `application/octet-stream`, se deduce de la extensión.
  - Fila `SUBMITTING` en una transacción corta, HTTP fuera de transacción y actualización a `PROCESSING` o `FAILED`.
  - `SignedUploader` hace un `PUT` con `VideoServiceClients.http()` (sin redirecciones) y un plazo `app.media.documents.upload-timeout` (PT2M). Solo acepta `https`, o el origen de la API (el falso, en pruebas). Nunca registra la URL.
  - `error_message` sale de `DocumentRunError.message`/`code`, nunca de `getMessage()` de una excepción del SDK: de esas, solo `code()`.
- [ ] Las mismas pruebas pasan.
- [ ] Commit `feat(media): trabajos de conversión de documentos (V65) y envío al servicio`.

### Task 3: webhook de documentos

**Files:** `media/internal/web/VideoServiceWebhookController.java`; `media/internal/documents/DocumentJobStore.java` (`markDue`); test `media/internal/web/VideoServiceWebhookDocumentsTest.java`.

**Interfaces:** `DocumentJobStore.markDue(String remoteId)`, que es `UPDATE … SET next_check_at = now() WHERE remote_id = ? AND status = 'PROCESSING'` y devuelve el número de filas.

- [ ] Pruebas que fallan:
  - `documentEventSignedWithVideoSecretMarksJobDue` y `documentEventSignedWithDocumentsSecretMarksJobDue` (los secretos de video y de documentos son distintos): 200 y `next_check_at <= now()`. El cuerpo es `{"event":"document.ready","run":1,"document":{"id":"doc_…"}}`.
  - `documentsOnlyInstall`: sin secreto de video, el de documentos verifica.
  - `badSignature401`: firmado con otro secreto ⇒ 401 y la fila no cambia.
  - `unknownDocument200`: 200 y ninguna fila tocada.
  - `bodyStatusIsIgnored`: `document.failed` no cambia `status`, solo `next_check_at`.
  - `videoEventsUnchanged`: un `video.ready` firmado con el secreto de video sigue llamando a `onVideoServiceWebhook`.
- [ ] `./mvnw -B test -Dtest='VideoServiceWebhook*'` falla.
- [ ] Implementación: `verify(videoSecret) || verify(documentsSecret)`; si un secreto está vacío, se salta. El enrutado depende del prefijo del evento: `document.ready|document.failed|document.reprocess_failed` con `document.id` que cumpla `^doc_[0-9A-Za-z]{1,64}$` ⇒ `markDue`. Nada se descarga dentro de la petición. Se mantienen el tope de 64 KB y el 200 sin oráculo.
- [ ] Pasan; además `./mvnw -B test -Dtest='*VideoService*'`.
- [ ] Commit `feat(media): el webhook del servicio atiende avisos de documentos`.

### Task 4: recogida, almacenamiento, eventos y limpieza

**Files:** `media/internal/documents/{DocumentCollector,DocumentScheduler}.java`; `DocumentJobStore.java`; `application.yml` (`app.media.documents.*`); `FakeVideoService.java` (`GET /v1/documents/{id}/runs/{n}/artifacts[?include=images]` y servir los artefactos); tests `media/internal/documents/DocumentCollectorTest.java`.

**Interfaces:**
- `public record DocumentConverted(UUID jobId, UUID tenantId, String reference, String markdownKey, String jsonKey, Map<String,String> images, int pages, boolean ocr)`, donde `images` va de `figures[].path` del servicio a nuestra clave.
- `public record DocumentConversionFailed(UUID jobId, UUID tenantId, String reference, String errorCode)`.
- `DocumentCollector.tick()`: devuelve cuántos trabajos terminó. `DocumentScheduler`: `@Scheduled(fixedDelayString="${app.media.documents.poll-delay:PT15S}")` y `cleanup()` cada `PT1H`; los dos con `@ConditionalOnProperty(app.scheduling.enabled)`.
- `FakeVideoService.setDocument(String id, String status, int pages, String json, String md, Map<String,byte[]> images)` y `documentDeleted(String id)`.

- [ ] Pruebas que fallan:
  - `readyJobIsStoredAndEventPublished`: claves `platform/prv/documents/<id>/document.md`, `…/document.json` y `…/images/<sha>.png` con los bytes exactos; estado `READY`; un solo `DocumentConverted` con el mapa `path → clave` completo; `DELETE /v1/documents/{id}?deleteFiles=true` llamado una vez.
  - `everyStoredKeyContainsPrv`: lo comprueba sobre todas las claves escritas (plataforma e institución, `t/<tenant>/prv/documents/…`).
  - `foreignImageNameFailsTheJob`: una imagen con `name` `images/extracted/../../x.png` ⇒ `FAILED` `OUTPUT_INVALID`, nada escrito bajo el prefijo.
  - `failedRemoteStoresCodeAndDeletes`: `failed` con `error.code=EXTRACTION_FAILED` ⇒ `FAILED`, `DocumentConversionFailed` y un borrado remoto.
  - `remoteErrorMessageIsStoredWithoutUrls`: un mensaje con `https://…?X-Amz-Signature=…` se guarda con `<url>` y cortado a 500 caracteres.
  - `noWebhookStillFinishes`: sin `markDue`, con el reloj avanzado, el trabajo termina.
  - `deadlineFailsAndCancels`: con `submitted_at` de hace 2 h 1 min ⇒ `FAILED` `TIMEOUT` y `DELETE` remoto.
  - `tenFailuresFailTheJob`: 10 respuestas 404/422 seguidas ⇒ `FAILED` con borrado; 10 respuestas 503 ⇒ sigue `PROCESSING` con `failures == 0`.
  - Topes: un JSON de 32 MiB + 1 byte, 501 imágenes o un total de 200 MiB + 1 byte ⇒ `FAILED` `OUTPUT_TOO_LARGE` sin objetos parciales.
  - `over300ImagesAreCollected`: con 320 imágenes la respuesta de artefactos supera 256 KiB y aun así las 320 se guardan.
  - `remoteDeleteFailureKeepsResult`: el `DELETE` da 500 ⇒ sigue `READY` con `remote_deleted == false`.
  - `twoCollectorsPublishOneEvent`: dos `tick()` en hilos a la vez sobre el mismo trabajo ⇒ un evento, una escritura y un `DELETE`.
  - `deletedWhileCollectingLeavesNothing`: se borra el trabajo mientras la recogida descarga (el falso lo hace al servir el primer artefacto) ⇒ ningún objeto bajo el prefijo, ningún evento y un `DELETE` remoto.
  - `cleanupRemovesOldTests`: una prueba de plataforma de 7 días y 1 minuto ⇒ se borran la fila y sus objetos; los trabajos de institución no se tocan.
- [ ] `./mvnw -B test -Dtest=DocumentCollectorTest` falla.
- [ ] Implementación. Decisiones:
  - **Arriendo:** en una transacción corta, `UPDATE … SET lease_until = now()+interval '10 minutes', lease_token = ? WHERE id IN (SELECT id … WHERE status='PROCESSING' AND next_check_at <= now() AND (lease_until IS NULL OR lease_until < now()) ORDER BY next_check_at LIMIT 5 FOR UPDATE SKIP LOCKED) RETURNING …`. Toda escritura posterior lleva `AND lease_token = ?`; si no cambia ninguna fila, se descarta lo hecho y no se publica nada; si además la fila ya no existe, se borra lo escrito bajo el prefijo (`deleteAll`).
  - **Cadencia** (`next_check_at` según la edad desde `submitted_at`): menos de 2 min, 15 s; menos de 10 min, 30 s; menos de 30 min, 60 s; después, 5 min. Un transitorio solo reprograma.
  - Una fila `SUBMITTING` de más de 15 min (el proceso murió a mitad) ⇒ `FAILED` `SUBMIT_INTERRUPTED`, con borrado remoto si tiene `remote_id`.
  - Sin documentos configurados, la recogida no consulta nada; el plazo de 2 h los da por fallidos sin borrado remoto y queda el vencimiento a 7 días.
  - Descarga una a una con `downloadArtifact(url, tope)` y `putStream` de cada una; nunca todo en memoria. El tope total se suma mientras se descarga. Ante un fallo de guardado, `deleteAll(listKeys(prefix))`.
  - Artefactos de `currentRun`; `document.md` y `document.json` se guardan tal como llegan.
  - El evento se publica después del commit. Si un oyente lanza una excepción, se registra y el trabajo sigue `READY`.
- [ ] Pasa; además `./mvnw -B test -Dtest='Document*,ModularityTest'`.
- [ ] Commit `feat(media): recogida de documentos convertidos, guardado privado y eventos`.

### Task 5: API de «Probar OCR»

**Files:** `media/internal/web/{PlatformDocumentTestsController,DocumentsDtos}.java`; `shared/error/ProblemAdvice.java`; `messages*.properties`; test `media/internal/web/PlatformDocumentTestsControllerTest.java`.

**Interfaces** (`PLATFORM_ADMIN`; las sirve `platform-app`):
- `POST /api/platform/documents/tests` (multipart: `file`, `ocr?` `true|false`) ⇒ 201 `DocumentTestSummary`.
- `GET /api/platform/documents/tests` ⇒ `DocumentTestList(boolean configured, boolean defaultOcr, List<DocumentTestSummary> items)` (las 50 últimas).
- `GET /api/platform/documents/tests/{id}` ⇒ `DocumentTestDetail(DocumentTestSummary summary, String markdownPreview, boolean markdownTruncated, String jsonPreview, boolean jsonTruncated, List<ImageLink> images, List<String> warnings, String markdownUrl, String jsonUrl)`, con `ImageLink(String name, String url)` (URL prefirmadas de 15 min).
- `DELETE /api/platform/documents/tests/{id}` ⇒ 204.
- `DocumentTestSummary(UUID id, String filename, long sizeBytes, String status, boolean ocr, Integer pages, Integer imageCount, Long durationMs, String errorCode, String errorMessage, Instant createdAt)`.

- [ ] Pruebas que fallan:
  - `uploadAndList`: un PDF con `ocr=false` ⇒ 201 `PROCESSING`; la lista lo trae.
  - `notConfigured`: `GET` ⇒ `configured == false`; `POST` ⇒ 409 `DOCUMENTS_NOT_CONFIGURED`.
  - `detailOfReady`: un `document.md` de 300 KB ⇒ `markdownPreview` de ≤ 204 800 bytes UTF-8 sin cortar un carácter y `markdownTruncated == true`; `images.size()` igual al número guardado; las URL llevan `/prv/`.
  - `detailOfFailed`: trae `errorCode` y `errorMessage` y no tiene vistas previas.
  - `deleteRemovesFilesAndRow` ⇒ 204, sin objetos bajo el prefijo y `GET` 404.
  - `deleteWhileProcessingCancelsRemote`: borrar una prueba `PROCESSING` llama a `deleteDocument(remoteId, true)` (cancela el trabajo y no gasta más GPU); si esa llamada falla, la prueba se borra igual y queda el vencimiento a 7 días.
  - `tooLarge`: un archivo de 10 MB + 1 ⇒ 413 `DOCUMENT_FILE_TOO_LARGE`; la importación de preguntas sigue dando `IMPORT_FILE_INVALID` (`ImportServiceTest` intacto).
  - `requiresPlatformAdmin`: un usuario de institución recibe 403.
- [ ] `./mvnw -B test -Dtest='PlatformDocumentTestsControllerTest,ImportServiceTest'` falla.
- [ ] Implementación: es una capa fina sobre `DocumentConversions` con `tenantId = null` y `reference = "platform-test"`. En `ProblemAdvice.handleMaxUploadSizeExceededException`, si la URI empieza por `/api/platform/documents/`, se responde `DOCUMENT_FILE_TOO_LARGE`. El JSON de la vista previa va como texto, sin reinterpretarlo.
- [ ] Pasa; después `./mvnw -B verify` completo.
- [ ] Commit `feat(media): API de pruebas de OCR en la consola de plataforma`.

### Task 6: consola

**Files:** `frontend/src/app/platform/console/settings/video-service/{documents-section.tsx,documents-section.test.tsx,video-service-form.tsx}`; `frontend/src/app/platform/console/settings/ocr-test/{page.tsx,ocr-test-panel.tsx,ocr-test-panel.test.tsx}`; `frontend/src/lib/api/types.ts`; `frontend/src/components/app/platform-shell.tsx`; `frontend/messages/{es,en}.json`; `frontend/src/i18n/zones.ts`.

**Interfaces:** los tipos TS `DocumentsSettings`, `DocumentTestSummary`, `DocumentTestList` y `DocumentTestDetail` copian los DTO de las Tasks 1 y 5. El espacio i18n nuevo es `platformDocuments`; la entrada de navegación `ocrTest` va en el grupo `platform.services`, tras `videoService`, con `href: '/console/settings/ocr-test'`.

- [ ] Pruebas que fallan (Vitest + Testing Library):
  - Sección: guarda la clave con `PUT …/documents` y el cuerpo `{apiKey}`; el interruptor de OCR viene encendido por omisión; el estado muestra «webhook sin registrar» cuando `webhookRegistered=false`; «Desconectar» llama a `DELETE …/documents/connection`; ante un 422, el mensaje del problema se muestra.
  - Página: sin clave, un aviso enlaza a `/console/settings/video-service`. La subida envía `FormData` con `file` y `ocr`. Con una prueba `PROCESSING` hay sondeo cada 5 s (temporizadores falsos), que se detiene cuando no queda ninguna en curso. El detalle muestra el Markdown en `<pre>` sin interpretar, las miniaturas, el JSON en un `<details>` cerrado, los avisos y los enlaces de descarga. Una fallida muestra el código y el motivo. «Borrar» pide confirmación. Un archivo de más de 10 MB se rechaza en el cliente.
  - `zones.test.ts` exige `platformDocuments` en la zona `console`.
- [ ] `pnpm test` falla.
- [ ] Implementación: leer antes la guía de páginas y componentes de cliente en `frontend/node_modules/next/dist/docs/`. Las páginas son de servidor con `requireSession` + `serverApi`, como `video-service/page.tsx`, y los paneles cliente usan `api` de `@/lib/api/client`. Sin librería de Markdown. Textos en es y en.
- [ ] `pnpm test && pnpm typecheck && pnpm lint && pnpm build` pasan.
- [ ] Commit `feat(frontend): sección Documentos y página Probar OCR`.

### Task 7: documentación y memoria

**Files:** `docs/deploy.md` (§33, subsección «Documentos»); `CHANGELOG.md` (línea `media` en la próxima versión, sin etiquetar); `memory/context/estado-actual.md`; `memory/decisions/0148-documentos-con-la-clave-y-ocr.md`; `memory/knowledge/aprendizajes.md`; `memory/decisions/README.md` y `memory/00-index.md` si listan los ADR.

- [ ] Sin prueba nueva: se comprueba con `grep -n "media.documents" docs/deploy.md` y con que los wikilinks de las notas nuevas existan.
- [ ] Contenido:
  - `deploy.md`: cómo conectar (activar Documentos en ComputeHub, la clave la pega el usuario), qué revisar tras el despliegue (V65 aditiva; scheduler y webhook en `app`; API en `platform-app`) y la prueba real con aprobación aparte por el gasto de GPU.
  - ADR: las decisiones del spec §10, más el ajuste extra `registered_webhook_url`, el arriendo con `lease_token` y la respuesta 413 propia.
  - Memoria en Obsidian con properties `tipo`, `estado`, `fecha` y `tags`.
- [ ] `cd backend && ./mvnw -B verify` y `cd frontend && pnpm test && pnpm typecheck && pnpm lint && pnpm build` en verde sobre la rama.
- [ ] Commit `docs: documentos con la clave y prueba de OCR`. Después se para y se pide al usuario aprobar la fusión a `main` y, por separado, la etiqueta y la prueba real.
