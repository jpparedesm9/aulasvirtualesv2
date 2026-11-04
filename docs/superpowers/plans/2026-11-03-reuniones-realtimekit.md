# Reuniones RealtimeKit grabadas a R2 — Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Un evento ONLINE del calendario puede ser «Reunión en la plataforma» (Cloudflare RealtimeKit): docente y alumnos entran desde AulasVirtuales, cada sesión se graba sola como MP4 directo a un bucket R2 bandeja, el backend la mueve al bucket principal como `asset` y el docente la publica como vídeo S3 del curso.

**Architecture:** Todo lo nuevo vive en el módulo `calendar` (`calendar/internal/realtimekit/` cliente REST + verificación de webhook; `calendar/internal/` reunión, grabaciones, importación, sondeo). `storage` gana dos importaciones de objeto (copia entre buckets y descarga por URL) en `Assets`. `material` gana `publishRecording` y el interruptor `meetings_enabled` en `Materials`. `media` y el Worker de media no cambian. Frontend: selector en el diálogo del evento, botón «Entrar», página `/meet/[eventId]` fuera del shell, sección «Grabaciones» para editores, página de consola `/console/settings/realtimekit`.

**Tech Stack:** Java 21, Spring Boot 4.1.1 + Modulith, PostgreSQL 17 con RLS, `java.net.http.HttpClient`, AWS SDK S3 (R2), Flyway V39. Next.js 16 / React 19 / TanStack Query / next-intl, `@cloudflare/realtimekit-react` + `@cloudflare/realtimekit-react-ui`, Workers via OpenNext.

**Spec:** `docs/superpowers/specs/2026-11-03-reuniones-realtimekit-diseno.md` (aprobada 2026-11-03). Base: `main` en `1d5ec9c8`, última migración V38.

## Rulings de diseño (lo que la spec deja abierto, decidido aquí)

1. **Dónde se expone `meetingsEnabled` al frontend:** en `CalendarPage` (respuesta de `GET /api/tenant/calendar` y `/courses/{id}/calendar/upcoming`, que la pestaña ya pide). Cero peticiones nuevas. El diálogo lo recibe por prop.
2. **URLs base de RealtimeKit configurables** para los tests: `app.calendar.realtimekit.api-base-url` (defecto `https://api.cloudflare.com/client/v4`) y `app.calendar.realtimekit.webhook-keys-url` (defecto `https://api.realtime.cloudflare.com/.well-known/webhooks.json`), apuntadas a `FakeRealtimeKit` desde `AbstractIntegrationTest.containerProps`, como Bunny.
3. **La copia de objetos vive en `storage`**: `Assets.importFromBucket(...)` y `Assets.importFromUrl(...)` crean el asset READY y hacen el movimiento; `calendar` no toca S3. El cliente S3 es el de siempre (`S3Clients.holder().s3()`, mismas credenciales, bucket origen como parámetro).
4. **Página de reunión fuera de `(app)`**: `src/app/tenant/meet/[eventId]/page.tsx` (precedente `tenant/unirse`, sin shell). `proxy.ts` la añade a las rutas protegidas del tenant y relaja `Permissions-Policy` solo ahí.
5. **Notificación `event.recording_ready`** solo al creador del evento (`created_by`), modo `IN_APP`, enlace al calendario del curso con `?evento=<id>`.
6. **Búsqueda por prefijo en la bandeja (spec §5.2)**: se omite. La clave es `storagePath + "/" + outputFileName` del webhook; si no existe, se va directo al respaldo por URL.
7. **Nombre de la tabla de ítems**: `course_item` (JPA `CourseItem`); quien implemente lo confirma con `\d` antes de escribir la V39.
8. **El `PUT` del interruptor no comprueba configuración** (`material` no puede depender de `calendar`): el frontend deshabilita el interruptor cuando `GET /api/platform/settings/realtimekit` devuelve `configured=false`, y `calendar` vuelve a comprobar la configuración al entrar (`MEETINGS_NOT_CONFIGURED`).

## Global Constraints

- Ningún log, excepción ni respuesta lleva token de participante, token de API, claves R2 ni `download_url`. Los secretos solo salen de `PlatformSettings` cifrados.
- `ModularityTest` en verde en cada commit: `calendar` usa solo las API públicas de `material` (`Materials`), `storage` (`Assets`), `tenancy`, `notification`, `settings`, `shared`.
- Webhook: firma sobre bytes crudos, nunca sobre JSON reserializado; `400` solo a firma inválida o cuerpo ilegible; lo demás `200`.
- TDD; un commit por tarea; mensajes en español (`feat(calendar): …`); sin push ni despliegue sin pedirlo. Última línea de cada commit: `Co-Authored-By: Claude Fable 5.1 <noreply@anthropic.com>`.
- Backend: `cd backend && ./mvnw test` (temporización inestable conocida: `BillingReconcilerTest`, `MailDispatcherTest`). Frontend: `pnpm typecheck && pnpm lint && pnpm test && pnpm build` (el `build` corre `check-bundle.mjs`).
- Textos nuevos en `frontend/messages/es.json` **y** `en.json`.
- RLS forzada + `tenant_isolation` en toda tabla nueva; `definer_lookup` (patrón `V12__media_bunny.sql:40`) sobre `event` y `event_recording`.

## Review Focus

- Tarea 5: entrar dos veces a la vez a un evento sin reunión crea **una sola** reunión en RealtimeKit (bloqueo de fila); el segundo recibe el mismo `meeting_id`.
- Tarea 6: un webhook con firma válida de una reunión que no es nuestra (o ya desvinculada y sin grabaciones) responde `200` y no escribe nada; un `RECORDING` que llega después de `UPLOADED` no retrocede el estado.
- Tarea 8: el job es idempotente: ejecutarlo dos veces sobre la misma fila `IMPORTING` crea un solo asset y una sola copia; bandeja vacía → respaldo por URL; URL caducada → `FAILED download-expired`.
- Tarea 9: publicar una grabación de un evento de institución → `409 EVENT_WITHOUT_COURSE`; publicar dos veces → `409 RECORDING_ALREADY_PUBLISHED`; borrar una publicada desde el evento → `409 RECORDING_PUBLISHED`; borrar el vídeo del curso hace desaparecer la grabación del evento.
- Tarea 12: `/meet/<id>` sin sesión redirige al login; `Permissions-Policy` relajada **solo** en `/meet/*` (`/courses/*` sigue con `camera=()`).

---

### Task 0: Verificación en staging (manual, antes de código)

**Files:** `docs/deploy.md` (sección nueva «Reuniones RealtimeKit», solo notas de lo verificado); `docs/integration/realtimekit/recording-status-update.example.json`.

Con el app de staging de RealtimeKit, un bucket R2 `aulasvirtuales-rtk-inbox` y un token R2 limitado a ese bucket:

- [ ] Crear reunión con `storage_config.type: "cloudflare"` (JSON de la spec §2.2, `record_on_start: true`). Entrar desde dos navegadores ~60 s, salir, esperar el `UPLOADED`. Comprobar que el objeto aparece en la bandeja bajo `<path>/<file_name_prefix>…mp4`. Si la API rechaza `cloudflare`, probar `type: "aws"` + `host: "<account_id>.r2.cloudflarestorage.com"` + `region: "auto"`. Anotar cuál funcionó y el `output_file_name` real.
- [ ] Con `aws s3api copy-object --endpoint-url https://<account_id>.r2.cloudflarestorage.com --bucket aulasvirtualescloud --key t/prueba/prv/2026/x --copy-source aulasvirtuales-rtk-inbox/<key>` comprobar si R2 admite copia entre buckets (anotar sí/no). Borrar el objeto de prueba.
- [ ] Anotar los nombres de los presets por defecto del app y confirmar en el editor de presets que el de participante no puede iniciar/parar grabación ni expulsar.
- [ ] Registrar un webhook de prueba a un receptor temporal y guardar un payload real de `recording.statusUpdate` (sin URLs ni ids reales) en `docs/integration/realtimekit/recording-status-update.example.json`.
- [ ] Commit `docs(calendar): verificación en staging de RealtimeKit (bandeja R2, copia, presets, webhook)`.

### Task 1: Migración V39

**Files:** Create `backend/src/main/resources/db/migration/V39__event_meeting.sql`; Test `backend/src/test/java/cloud/aulasvirtuales/lms/calendar/V39MigrationTest.java`.

**Interfaces:** Produces columnas `event.meeting_provider`, `event.meeting_id`, `event.meeting_live_since`; tabla `event_recording` (columnas de la spec §4.1, con `rtk_meeting_id uuid NOT NULL`, `asset_id … ON DELETE CASCADE`, `published_item_id … REFERENCES course_item(id) ON DELETE SET NULL`); función `event_tenant_by_meeting(uuid)`; `tenant_quota.meetings_enabled boolean NOT NULL DEFAULT false`; políticas `tenant_isolation` + `definer_lookup` sobre `event` y `event_recording`.

- [ ] Test (patrón `V36MigrationTest`, helper `owner(tenant, j -> …)`): `recordingTableHasForcedRls` (`relforcerowsecurity` true); `deletingTheAssetDeletesTheRecordingRow` (insert asset + recording READY, delete asset → 0 filas); `readyRequiresAsset` (insert status READY con asset NULL → `DataIntegrityViolationException`); `tenantByMeetingFindsCurrentAndFormerMeetings` (event con `meeting_id` X → X; recording con `rtk_meeting_id` Y y event.meeting_id NULL → Y; Z desconocido → null); `meetingsEnabledDefaultsToFalse`.
- [ ] Ejecutar: `./mvnw test -Dtest=V39MigrationTest` → falla (migración inexistente).
- [ ] Escribir la V39 exactamente como la spec §4.1, más `definer_lookup` sobre `event` y `event_recording` (copiar `V12__media_bunny.sql:40-41` cambiando la tabla).
- [ ] `./mvnw test -Dtest=V39MigrationTest` → PASS. `./mvnw test` → suite verde (los tests de migración previos no deben cambiar).
- [ ] Commit `feat(calendar): V39 reunión por evento y grabaciones`.

### Task 2: Ajustes, cliente REST de RealtimeKit y fake

**Files:** Modify `settings/SettingKeys.java`, `settings/internal/SettingRegistry.java`, `shared/.../ErrorCode.java` (`MEETINGS_NOT_CONFIGURED`, `MEETINGS_NOT_ENABLED`, `MEETING_NOT_AVAILABLE`, `MEETING_CLOSED`, `MEETING_PROVIDER_ERROR`, `RECORDING_NOT_READY`, `RECORDING_ALREADY_PUBLISHED`, `RECORDING_PUBLISHED`, `EVENT_WITHOUT_COURSE`, con sus HTTP 409/502); Create `calendar/internal/realtimekit/RealtimeKitConfig.java`, `RealtimeKitConfigProvider.java`, `RealtimeKitClient.java`, `RealtimeKitException.java`, `RealtimeKitProperties.java`; Modify `backend/src/main/resources/application.yml` (`app.calendar.realtimekit.api-base-url`, `webhook-keys-url`, `connect-timeout: PT5S`, `request-timeout: PT15S`); Create `test/.../support/FakeRealtimeKit.java`; Modify `test/.../AbstractIntegrationTest.java` (`containerProps` apunta ambas URLs al fake); Test `calendar/internal/realtimekit/RealtimeKitClientTest.java`.

**Interfaces:**
- `record RealtimeKitConfig(String accountId, String appId, String apiToken, String inboxBucket, String inboxAccessKey, String inboxSecretKey, String presetHost, String presetParticipant) { boolean isConfigured(); }` (`isConfigured` = accountId, appId, apiToken, inboxBucket, inboxAccessKey, inboxSecretKey no vacíos; presets con defecto `group_call_host` / `group_call_participant`).
- `RealtimeKitConfigProvider.current()` / `require()` (lanza `DomainException(ErrorCode.MEETINGS_NOT_CONFIGURED)`).
- `RealtimeKitClient`:
  - `record CreateMeeting(String title, int maxSeconds, String fileNamePrefix, String storagePath)`; `UUID createMeeting(RealtimeKitConfig c, CreateMeeting m)` → `POST {api}/accounts/{accountId}/realtime/kit/{appId}/meetings` con el JSON de la spec §2.2 (`storage_config.type` = lo verificado en la Tarea 0; `path` = `storagePath`; `account_id` = `c.accountId()`; `realtimekit_bucket_config.enabled = true`).
  - `record AddParticipant(UUID meetingId, UUID userId, String name, String picture, String presetName, Instant expiresOn)`; `String addParticipant(RealtimeKitConfig c, AddParticipant p)` → devuelve `data.token`.
  - `record RecordingStatus(UUID id, String status, String outputFileName, Long fileSize, Integer durationSeconds, Instant startedTime, Instant stoppedTime, String downloadUrl, Instant downloadUrlExpiry)`; `Optional<RecordingStatus> recording(RealtimeKitConfig c, UUID recordingId)` (404 → vacío).
  - `boolean probe(RealtimeKitConfig c)` → `GET …/presets` 200.
  - `RealtimeKitException(int status, String code)` sin cuerpo en el mensaje; `isTransient()` = status 0, 429, ≥500.
- `FakeRealtimeKit.get()` singleton `HttpServer` (como `FakeVideoService`): rutas de arriba; guarda las peticiones (`lastCreateMeeting()`, `participants()`, `meetingsCreated()`); `setRecording(UUID, RecordingStatus)`; `failNextWith(int status)`; sirve `GET /.well-known/webhooks.json` con `{"data":{"publicKey":"<PEM>"}}` de un `KeyPair` RSA 2048 generado al arrancar (`rotateKeys()` para el test de rotación; `keyFetches()` contador); `String sign(byte[] body)` → Base64 RSA-SHA256 con la privada.

- [ ] Tests: `createMeetingSendsRecordOnStartAndStorageConfig` (el JSON recibido por el fake tiene `record_on_start=true`, `recording_config.storage_config.bucket` = inbox, `path` = `storagePath`, `max_seconds` = 3600, y `Authorization` = `Bearer <apiToken>`); `addParticipantReturnsTokenAndSetsExpiry` (`token.expires_on` = ISO de `expiresOn`, `custom_participant_id` = userId); `recordingNotFoundIsEmpty`; `serverErrorIsTransientAndCarriesNoBody` (500 con cuerpo `{"secret":"x"}` → `isTransient()` y `getMessage()` no contiene `secret`); `registryMarksSecrets` (`SettingRegistry` da `secret=true` para `api_token`, `inbox_access_key`, `inbox_secret_key`; rechaza `account_id` que no sea hex de 32).
- [ ] Ejecutar `./mvnw test -Dtest='RealtimeKitClientTest'` → falla.
- [ ] Implementar: claves `meetings.realtimekit.{account_id,app_id,api_token,inbox_bucket,inbox_access_key,inbox_secret_key,preset_host,preset_participant}` + lista `REALTIMEKIT`; `def(...)` con validadores (hex32 / uuid / no vacío / bucket `^[a-z0-9][a-z0-9-]{1,61}[a-z0-9]$`); `RealtimeKitClient` con `HttpClient` (misma forma que `BunnyHttpClient.send`), `ObjectMapper`, timeouts de `RealtimeKitProperties`.
- [ ] `./mvnw test -Dtest='RealtimeKitClientTest,ModularityTest'` → PASS.
- [ ] Commit `feat(calendar): ajustes y cliente REST de RealtimeKit con fake de pruebas`.

### Task 3: Interruptor `meetings_enabled` en `material`

**Files:** Modify `material/Materials.java`, `material/internal/MaterialService.java`, `material/internal/QuotaService.java`, `material/internal/domain/TenantQuota.java`, `material/internal/web/PlatformQuotaController.java`, `material/internal/web/QuotaDtos.java`; Test `material/internal/web/PlatformMeetingsToggleTest.java`.

**Interfaces:** `boolean Materials.meetingsEnabled()` (tenant actual; `false` si no hay fila) y `void Materials.setMeetingsEnabled(boolean)`; `GET /api/platform/tenants/{tenantId}/meetings` → `record MeetingsDto(UUID tenantId, boolean enabled)`; `PUT` mismo path con `record MeetingsUpdate(boolean enabled)` → `MeetingsDto`; auditoría `calendar.meetings.update` con `"tenant=<id> enabled=<bool>"` (ruling 8: sin comprobar configuración aquí).

- [ ] Tests (misma forma que los tests existentes de `PlatformQuotaController`): `meetingsToggleRoundTrip` (PUT `{"enabled":true}` → 200; GET `enabled=true`; `Materials.meetingsEnabled()` true dentro de `TenantContext.runAs(tenantId, …)`); `toggleIsAudited` (`settings.recentAudit(10)` contiene acción `calendar.meetings.update`); `nonPlatformUserGets403`.
- [ ] Ejecutar → falla. Implementar (columna `meetings_enabled` en `TenantQuota` con `isMeetingsEnabled()/setMeetingsEnabled(boolean)`, `QuotaService.setMeetingsEnabled(boolean)` que crea la fila con los defectos si no existe, igual que `setVideoProvider`).
- [ ] Tests PASS; commit `feat(material): interruptor de reuniones por institución`.

### Task 4: Evento con proveedor de reunión

**Files:** Modify `calendar/internal/EventService.java`, `EventStore.java` (`Row` + `insert` con id + `update`), `EventRules.java`, `EventViews.java`, `web/EventRequests.java`, `web/EventController.java`, `web/CalendarController.java` (+ el DTO que devuelve, `CalendarPage` o como se llame); Test `calendar/internal/web/EventMeetingFlowTest.java`.

**Interfaces:**
- `Spec` y `EventRequests.Create/Update` ganan `String meetingProvider` (`null` = sin cambio en `Update`; `""` = quitar; `"REALTIMEKIT"`).
- `EventStore.Row` gana `String meetingProvider, UUID meetingId, Instant meetingLiveSince`; `insert(Row)` escribe `r.id()` (la fila trae el id generado con `UUID.randomUUID()` en `EventService.create`/`createSeries`); nuevos `boolean setMeeting(UUID id, UUID meetingId)` (`WHERE meeting_id IS NULL`), `boolean clearMeeting(UUID id)`, `boolean setLive(UUID meetingId, Instant since)` (`since` nulo = fin), `Optional<Row> lockForMeeting(UUID id)` (`SELECT … FOR UPDATE`).
- `EventViews.EventView` gana `MeetingView meeting` (`record MeetingView(String provider, boolean live, boolean joinable, Instant opensAt, Instant closesAt)`, nulo sin proveedor). `opensAt = startsAt − 15 min`, `closesAt = startsAt + duration + 2 h`, `joinable = now ∈ [opensAt, closesAt]` con `CalendarClock`.
- `CalendarPage` gana `boolean meetingsEnabled` (de `Materials.meetingsEnabled()`).
- Reglas en `EventRules`: `static String requireMeetingProvider(String provider, String locationKind)` → `null | "REALTIMEKIT"`; otro valor → `EVENT_LOCATION_INVALID`; `REALTIMEKIT` con `locationKind != ONLINE` → `EVENT_LOCATION_INVALID`. En `EventService`: proveedor `REALTIMEKIT` exige `materials.meetingsEnabled()` (si no, `MEETINGS_NOT_ENABLED`); `location_url = "https://" + tenants.require().primaryHostname() + "/meet/" + id` ignorando la enviada (`requireLocation` no se llama para la URL en ese caso). En `update`: cambio de `startsAt` o `durationMinutes` con `meetingId` presente → `clearMeeting`; `meetingProvider = ""` → `clearMeeting`, `meeting_provider = NULL`, y la `locationUrl` del cuerpo pasa por `requireLocation`.

- [ ] Tests (patrón `CalendarQueryFlowTest`, reloj fijo, tenant con `meetings_enabled` puesto por SQL en `seed`): `createPlatformMeetingSetsLocationUrl` (POST con `"meetingProvider":"REALTIMEKIT"` y sin `locationUrl` → 201; `locationUrl` = `https://<host>/meet/<id>`; `meeting.provider` = `REALTIMEKIT`; `meeting.joinable` false con el reloj un día antes); `platformMeetingRequiresOnline` (IN_PERSON + proveedor → 422 `EVENT_LOCATION_INVALID`); `platformMeetingRequiresTenantSwitch` (tenant sin interruptor → 409 `MEETINGS_NOT_ENABLED`); `seriesCopiesProviderToEveryOccurrence` (3 ocurrencias; cada `locationUrl` acaba en su propio id); `movingTheEventDropsTheMeeting` (`meeting_id` sembrado por SQL; PATCH `startsAt` → `meeting_id` NULL; PATCH `title` → se conserva); `removingTheProviderRequiresAUrl` (`"meetingProvider":""` sin `locationUrl` → 422; con URL → 200 y `meeting` nulo); `calendarPageExposesMeetingsEnabled`.
- [ ] Ejecutar → falla. Implementar.
- [ ] `./mvnw test -Dtest='EventMeetingFlowTest,CalendarQueryFlowTest,ModularityTest'` → PASS; commit `feat(calendar): eventos con reunión en la plataforma`.

### Task 5: Entrar a la reunión

**Files:** Create `calendar/internal/MeetingService.java`, `calendar/internal/web/MeetingController.java`; Test `calendar/internal/web/MeetingJoinFlowTest.java`.

**Interfaces:** `POST /api/tenant/events/{id}/meeting/join` → `record MeetingJoin(String token, String role, Instant expiresAt, String title)`. `MeetingJoin MeetingService.join(UUID eventId)`, `@Transactional(propagation = NOT_SUPPORTED)`: `events.require(id, access.viewer())` → 404; sin proveedor → 409 `MEETING_NOT_AVAILABLE`; `materials.meetingsEnabled()` falso → 409 `MEETINGS_NOT_ENABLED`; `config.require()`; fuera de `[opensAt, closesAt]` → 409 `MEETING_CLOSED` con `opensAt`/`closesAt` en los detalles del problema; si `meetingId` nulo: `tx.execute` corto con `store.lockForMeeting(id)` → si sigue nulo, `client.createMeeting(cfg, new CreateMeeting(title, clamp(closesAt − now, 60, 86400), id sin guiones + "_", tenantId + "/" + id))` y `setMeeting`; luego `client.addParticipant(cfg, new AddParticipant(meetingId, userId, displayName, null, canEdit ? presetHost : presetParticipant, closesAt))`; `RealtimeKitException` → 502 `MEETING_PROVIDER_ERROR`. Nombre visible: el que `EventViews.Author` resuelve hoy para `createdBy`, aplicado al usuario actual.

- [ ] Tests: `hostGetsHostPresetAndParticipantGetsParticipantPreset` (docente → `role=HOST` y el fake recibió `preset_name=<presetHost>`; alumno → `PARTICIPANT`); `joinOutsideWindowIs409WithOpensAt` (reloj a `startsAt − 1 h`); `meetingIsCreatedOnce` (dos `join` concurrentes con `ExecutorService` → `fake.meetingsCreated() == 1`; ambos 200 con el mismo `meeting_id` en BD); `tokenExpiresAtWindowEnd` (`expiresAt` = `startsAt + duration + 2 h`); `joinWithoutProviderIs409`; `outsiderGets404`; `providerErrorIs502AndLeavesNoMeetingId` (`fake.failNextWith(500)`); `tokenIsNeverLogged` (appender de Logback de prueba sobre `cloud.aulasvirtuales.lms.calendar`: ningún evento contiene el token devuelto).
- [ ] Ejecutar → falla. Implementar.
- [ ] PASS; commit `feat(calendar): entrada a la reunión con token de RealtimeKit`.

### Task 6: Webhook de RealtimeKit y estados de grabación

**Files:** Create `calendar/internal/realtimekit/RealtimeKitWebhookVerifier.java`, `calendar/internal/web/RealtimeKitWebhookController.java`, `calendar/internal/RecordingStore.java`, `calendar/internal/RecordingService.java`, `calendar/internal/RecordingImportRequested.java`; Modify `auth/internal/SecurityConfig.java` (`permitAll` POST `/api/webhooks/realtimekit` y `BearerTokenResolver` lo ignora), `auth/internal/security/RateLimitFilter.java` (`Map.entry("/api/webhooks/realtimekit", 300)`); Tests `calendar/internal/realtimekit/RealtimeKitWebhookVerifierTest.java`, `calendar/internal/web/RealtimeKitWebhookTest.java`.

**Interfaces:**
- `boolean RealtimeKitWebhookVerifier.verify(byte[] body, String signatureB64)`: clave PEM de `webhook-keys-url` cacheada 1 h (`AtomicReference`); si la verificación falla, refresca una vez y reverifica; `Signature.getInstance("SHA256withRSA")`.
- `RecordingStore.Row(UUID id, UUID eventId, UUID rtkRecordingId, UUID rtkMeetingId, UUID rtkSessionId, String status, String error, UUID assetId, String inboxKey, Long sizeBytes, Integer durationSeconds, Instant startedAt, Instant stoppedAt, UUID publishedItemId, Instant createdAt, Instant updatedAt)`; `Optional<Row> findByRtkId(UUID)`, `Optional<Row> find(UUID)`, `List<Row> byEvent(UUID eventId)`, `UUID insert(Row)`, `boolean advance(UUID id, String to, Row patch)` (solo si el orden sube), `boolean fail(UUID id, String error)` (solo si no READY), `boolean ready(UUID id, UUID assetId)`, `List<Row> stale(Set<String> statuses, Instant before, int limit)`, `Optional<Row> lockImporting(UUID id)` (`FOR UPDATE SKIP LOCKED`), `boolean setPublished(UUID id, UUID itemId)`, `boolean delete(UUID id)`.
- `RecordingService`: `void onStatusUpdate(UUID meetingId, StatusPayload p)` con `record StatusPayload(UUID recordingId, String status, UUID sessionId, String outputFileName, Long fileSize, Integer durationSeconds, Instant startedTime, Instant stoppedTime, String downloadUrl, Instant downloadUrlExpiry)`, `void onMeetingStarted(UUID meetingId)`, `void onMeetingEnded(UUID meetingId)`: tenant con `SELECT event_tenant_by_meeting(?)` + `TenantContext.runAs`; evento = `event.meeting_id = ?` o, si no, el `event_id` de una fila con `rtk_meeting_id = ?`; orden `RECORDING < UPLOADING < IMPORTING < READY`; `UPLOADED` → `IMPORTING` + `inbox_key = tenantId + "/" + eventId + "/" + outputFileName` + publicar `RecordingImportRequested(UUID tenantId, UUID recordingId, String downloadUrl, Instant downloadUrlExpiry)` tras commit (`TransactionSynchronization`); `ERRORED` → `fail(id, "rtk-errored")`.
- Controlador: cabecera `rtk-signature`; `MAX_BODY = 256 * 1024`; `readBounded` como el de video-service; `event = n.path("event").asString("")`; rutas del JSON según `docs/integration/realtimekit/recording-status-update.example.json` (Tarea 0); campos ausentes o `meeting.id` no uuid → `200` e ignorar.

- [ ] Tests del verificador (unitarios con `FakeRealtimeKit`): `validSignaturePasses`; `tamperedBodyFails`; `rotatedKeyIsRefetchedOnce` (`fake.rotateKeys()` → primera verificación falla internamente, refetch, pasa; `fake.keyFetches()` sube en 1); `badSignatureDoesNotRefetchTwice`.
- [ ] Tests del controlador (integración, firma con `fake.sign(body)`): `invalidSignatureIs400`; `unknownMeetingIs200AndWritesNothing`; `recordingLifecycleRecordingUploadingUploaded` (tres POST → fila `IMPORTING` con `inbox_key = "<tenant>/<event>/<outputFileName>"`, `size_bytes`, `stopped_at`); `lateRecordingEventDoesNotRegress` (UPLOADED, luego RECORDING → sigue IMPORTING); `erroredBecomesFailed`; `meetingStartedAndEndedToggleLive` (`EventView.meeting.live` true → false); `recordingOfFormerMeetingStillResolves` (evento con `meeting_id` NULL y una fila con `rtk_meeting_id` → el UPLOADING se aplica); `bodyOver256KbIs400`.
- [ ] Ejecutar → falla. Implementar.
- [ ] PASS (+ `ModularityTest`); commit `feat(calendar): webhook de RealtimeKit y ciclo de estados de la grabación`.

### Task 7: Importación de objetos en `storage`

**Files:** Modify `storage/Assets.java`, `storage/internal/AssetService.java`, la clase que envuelve `S3Client` en `storage/internal/` (`S3ObjectStorage`: añadir `headObject(bucket, key)`, `copyObject(srcBucket, srcKey, dstKey)`, `putStream(key, contentType, InputStream, long)`, `deleteObject(bucket, key)`, `headBucket(bucket)`); Test `storage/internal/AssetImportTest.java` (con la infraestructura S3 de pruebas que ya use `storage`; si los tests de `storage` corren sin S3 real, un `S3Client` de interfaz implementado en memoria en `test/.../support/InMemoryS3.java`).

**Interfaces:**
- `record ImportRequest(String filename, String contentType, AssetPurpose purpose, UploadRequest.Visibility visibility, UUID ownerUserId)`.
- `AssetView Assets.importFromBucket(String sourceBucket, String sourceKey, ImportRequest r)`: `HEAD` origen (ausente → `DomainException(ErrorCode.NOT_FOUND)`); clave canónica `t/<tenant>/<prv|pub>/<Year.now()>/<assetId>`; `CopyObject` (`copySource = sourceBucket + "/" + sourceKey`); si el SDK responde con `NotImplemented` o `InvalidRequest` → `GET` origen en streaming + `putStream`; inserta el `Asset` **después** de la copia correcta con `status READY`, `size` del HEAD del destino, `completedAt` ahora; `DeleteObject` origen (fallo → log). Fuera de transacción salvo el insert.
- `AssetView Assets.importFromUrl(URI url, ImportRequest r)`: `HttpClient` con `BodyHandlers.ofInputStream()` → `putStream` (tope 5 GiB por `Content-Length`; sin `Content-Length` → `putStream` por multiparte del SDK); mismo cierre.
- `boolean Assets.bucketReachable(String bucket)` (`headBucket`), para el probador de la Tarea 10.

- [ ] Tests: `importFromBucketCreatesReadyAssetWithCanonicalKey` (key `^t/<tenant>/prv/\d{4}/<assetId>$`, `status READY`, origen borrado, `sizeBytes` correcto); `importFromBucketMissingSourceIs404AndCreatesNoAsset`; `importFromBucketFallsBackToStreamingWhenCopyUnsupported`; `importFromUrlStreamsToCanonicalKey` (`HttpServer` local de 1 MiB); `streamUrlWorksForImportedAsset` (`EdgeUrlSigner` con la clave canónica).
- [ ] Ejecutar → falla. Implementar.
- [ ] PASS; commit `feat(storage): importar objetos desde otro bucket o por URL como assets listos`.

### Task 8: Job de importación, sondeo y notificación

**Files:** Create `calendar/internal/RecordingImportJob.java`; Modify `calendar/internal/RecordingService.java` (`sweep`), `calendar/internal/CalendarJobs.java` (`tick` llama `recordings.sweep(now)`), `calendar/internal/CalendarNotificationTypes.java` (`RECORDING_READY = "event.recording_ready"`, `IN_APP`, no obligatoria), `calendar/internal/EventNotifier.java` (`void recordingReady(EventStore.Row e)` → destinatarios `List.of(e.createdBy())`, enlace como `publish`); Test `calendar/internal/RecordingImportJobTest.java`.

**Interfaces:**
- `void RecordingImportJob.run(UUID tenantId, UUID recordingId, String downloadUrl, Instant downloadUrlExpiry)`: se ejecuta en un `TaskExecutor` propio (`calendar-import`, 2 hilos) como `@TransactionalEventListener(AFTER_COMMIT)` de `RecordingImportRequested`, y desde `sweep` (sin URL). Dentro de `TenantContext.runAs`: `tx` corto `lockImporting(id)` (ausente → salir); si `assetId` nulo: `assets.importFromBucket(cfg.inboxBucket(), row.inboxKey(), new ImportRequest("<título>-<yyyy-MM-dd>.mp4", "video/mp4", COURSE_VIDEO, PRIVATE, event.createdBy()))`; `NOT_FOUND` → `client.recording(cfg, rtkId)` (o la URL recibida si vigente) → `assets.importFromUrl(...)`; sin URL vigente → `fail(id, "download-expired")`; éxito → `ready(id, assetId)` + `notifier.recordingReady(event)`. Intentos: `error = "<code>#<n>"`; `n ≥ 10` → `fail`.
- `void RecordingService.sweep(Instant now)`: filas `RECORDING`/`UPLOADING` con `updated_at < now − 30 min` → `client.recording` y `onStatusUpdate`; filas `IMPORTING` → `run`; eventos con `meeting_live_since < now − (duration + 2 h)` → `setLive(meetingId, null)`.

- [ ] Tests (S3 de pruebas de la Tarea 7 + `FakeRealtimeKit`): `importMovesObjectAndNotifiesCreator` (fila IMPORTING + objeto en la bandeja → READY, asset READY, bandeja vacía, una notificación `event.recording_ready` al creador y a nadie más); `importIsIdempotent` (dos `run` → 1 asset, 1 notificación); `missingInboxObjectFallsBackToDownloadUrl` (fake devuelve `download_url` de un servidor local → READY); `expiredDownloadUrlFails` (`FAILED`, `error` = `download-expired`); `tenRetriesThenFailed` (bandeja vacía y fake 500 → tras 10 `run` → `FAILED`); `sweepPollsStaleRecordings` (fila UPLOADING vieja; fake dice UPLOADED con objeto en bandeja → READY); `sweepClearsStaleLive`.
- [ ] Ejecutar → falla. Implementar.
- [ ] PASS; commit `feat(calendar): importación de grabaciones a R2 con sondeo y aviso al docente`.

### Task 9: API de grabaciones del docente y publicación en el curso

**Files:** Modify `material/Materials.java`, `material/internal/MaterialService.java`; Create `calendar/internal/web/EventRecordingController.java`; Modify `calendar/internal/RecordingService.java`, `calendar/internal/EventService.java` (`delete`: `Assets.delete` de cada grabación con `published_item_id` NULL antes de borrar el evento); Tests `material/internal/PublishRecordingTest.java`, `calendar/internal/web/EventRecordingFlowTest.java`.

**Interfaces:**
- `UUID Materials.publishRecording(UUID courseId, UUID sectionId, UUID assetId, String title, long sizeBytes, Integer durationSeconds, UUID createdBy)`: `tx.execute`: `lockedEditableSection(sectionId)` y `s.getCourseId().equals(courseId)` (si no, 404); `quotas.lockInstitution()`; `quotas.checkVideoUpload(sizeBytes)`; `videos.registerS3(assetId, title, sizeBytes, createdBy)`; `videos.markS3Ready(v.id(), sizeBytes, durationSeconds)`; `items.save(CourseItem.video(UUID.randomUUID(), courseId, s.getId(), title, nextItemPosition(s.getId()), v.id(), createdBy))`; `DataIntegrityViolationException` por `media_video_asset_uq` → `DomainException(RECORDING_ALREADY_PUBLISHED)`.
- Endpoints (`EventAccess.canEdit` → 403): `GET /api/tenant/events/{id}/recordings` → `List<RecordingView(UUID id, String status, String error, Instant startedAt, Instant stoppedAt, Integer durationSeconds, Long sizeBytes, UUID publishedItemId)>`; `GET …/recordings/{rid}/playback` → `Assets.StreamUrl` (`409 RECORDING_NOT_READY` si no READY); `POST …/recordings/{rid}/publish` con `record PublishBody(@NotNull UUID sectionId, @NotBlank @Size(max=200) String title)` → `201 {"itemId"}` (`409 EVENT_WITHOUT_COURSE`, `409 RECORDING_NOT_READY`, `409 RECORDING_ALREADY_PUBLISHED` si `published_item_id` no nulo o por el índice único); `DELETE …/recordings/{rid}` → `204` (`409 RECORDING_PUBLISHED` si `published_item_id` no nulo; si nulo: `store.delete` + `assets.delete(assetId)` si lo hay).

- [ ] Tests: `teacherListsRecordingsStudentGets403`; `playbackReturnsSignedUrlOnlyWhenReady`; `publishCreatesS3VideoItemReadyInSection` (ítem de vídeo, `media_video` `S3` `READY`, `published_item_id` = itemId, cuota de vídeo descontada); `publishTwiceIs409`; `publishInstitutionEventIs409`; `publishIntoOtherCourseSectionIs404`; `deletePublishedIs409`; `deleteUnpublishedRemovesAssetToo`; `deletingTheCourseVideoDropsTheRecording` (borrar el ítem → `GET recordings` ya no la lista); `deletingTheEventDeletesUnpublishedAssetsAndKeepsPublishedVideos`.
- [ ] Ejecutar → falla. Implementar.
- [ ] PASS (+ `ModularityTest`); commit `feat(calendar): grabaciones del evento: ver, publicar en el curso y borrar`.

### Task 10: Ajustes de plataforma de RealtimeKit (backend)

**Files:** Create `calendar/internal/web/PlatformRealtimeKitController.java`, `PlatformRealtimeKitDtos.java`; Test `calendar/internal/web/PlatformRealtimeKitSettingsTest.java`.

**Interfaces:** `@RequestMapping("/api/platform/settings/realtimekit")`, `@PreAuthorize("hasAuthority('PLATFORM_ADMIN')")`, misma puerta `app.platform.admin-api-enabled` que `PlatformVideoServiceController`: `GET` → `record RealtimeKitView(List<SettingView> fields, boolean configured, String webhookUrl)` (`webhookUrl` = `<base pública del API>/api/webhooks/realtimekit`, con la misma propiedad que el controlador del servicio de vídeo usa para mostrar su webhook; si no la hay, propiedad nueva `app.public-api-base-url`); `PUT` con `record RealtimeKitUpdate(String accountId, String appId, String apiToken, String inboxBucket, String inboxAccessKey, String inboxSecretKey, String presetHost, String presetParticipant)` (secretos vacíos = sin cambio) → `settings.update(actor, …)`; `POST /test` → `record TestResult(boolean apiOk, boolean inboxOk, String error)` (`client.probe(cfg)` + `assets.bucketReachable(cfg.inboxBucket())`).

- [ ] Tests: `getMasksSecrets` (tras un PUT, `fields` de secretos con `secret=true`, `value=null`, `last4` presente); `putValidatesAccountId` (hex inválido → 422 con el campo); `testReportsApiAndInbox` (fake 200 + bucket de pruebas → `apiOk && inboxOk`); `webhookUrlEndsWithPath`; `nonPlatformUserGets403`.
- [ ] Ejecutar → falla. Implementar (misma estructura que `PlatformVideoServiceController`).
- [ ] PASS; commit `feat(calendar): ajustes de RealtimeKit en la consola de plataforma (API)`.

### Task 11: Frontend: tipos, diálogo del evento y botón «Entrar»

**Files:** Modify `frontend/src/lib/calendar/types.ts` (`EventView.meeting: MeetingView | null`; `interface MeetingView { provider: 'REALTIMEKIT'; live: boolean; joinable: boolean; opensAt: string; closesAt: string }`; `EventInput.meetingProvider?: 'REALTIMEKIT' | ''`; `CalendarPage.meetingsEnabled: boolean`; `interface MeetingJoin { token: string; role: 'HOST' | 'PARTICIPANT'; expiresAt: string; title: string }`), `api.ts` (`join: (id: string) => api.post<MeetingJoin>(\`tenant/events/${enc(id)}/meeting/join\`)`), `hooks.ts` (`useJoinMeeting()`); `courses/[id]/calendar/event-form.ts` (`EventDraft.meeting: 'EXTERNAL' | 'PLATFORM'`; `validateDraft` exige URL solo con `EXTERNAL`; con `PLATFORM` el `input` lleva `meetingProvider: 'REALTIMEKIT'` y ningún `locationUrl`; `changedFields` incluye `meetingProvider` y, al pasar a `EXTERNAL`, envía `meetingProvider: ''`), `event-dialog.tsx` (prop `meetingsEnabled: boolean`; `RadioGroup` «Enlace externo / Reunión en la plataforma» visible solo si `online && meetingsEnabled`; al editar, `meeting` inicial `PLATFORM` si `event.meeting`; cambio PLATFORM→EXTERNAL con confirmación `meetingSwitchConfirm`), `calendar-tab.tsx` (pasa `meetingsEnabled` del `CalendarPage`), `event-actions.tsx` (`JoinLink`: con `event.meeting` → `<Link href={\`/meet/${event.id}\`}>` sin `target`, deshabilitado fuera de `[opensAt, closesAt]` con `joinOpensAt` / `joinClosed`; `live` → punto «en curso»), `format.ts`; `messages/es.json`, `en.json` (`calendar.form.meeting`, `meetingExternal`, `meetingPlatform`, `meetingPlatformHelp`, `meetingSwitchConfirm`, `calendar.joinOpensAt`, `calendar.joinClosed`, `calendar.live`); Tests `event-dialog.test.tsx`, `event-card.test.tsx`.

- [ ] Tests: `creates a platform meeting without a url` (fetch spy: el POST lleva `meetingProvider: 'REALTIMEKIT'` y no `locationUrl`); `hides the platform option when meetings are disabled`; `switching back to external requires a url and sends an empty provider`; `join button points to /meet and is disabled before opensAt`; `shows the live dot`.
- [ ] `pnpm test -- event-dialog event-card` → falla. Implementar.
- [ ] `pnpm typecheck && pnpm lint && pnpm test` → PASS; commit `feat(calendar): diálogo con reunión en la plataforma y botón de entrada`.

### Task 12: Frontend: página de la reunión

**Files:** Create `frontend/src/app/tenant/meet/[eventId]/page.tsx` (servidor: `requireSession`, renderiza `<MeetRoom eventId />`), `meet-room.tsx` (`'use client'`), `rtk-meeting.tsx` (`'use client'`, único archivo que importa el kit), `meet-room.test.tsx`; Modify `frontend/package.json` (`@cloudflare/realtimekit-react`, `@cloudflare/realtimekit-react-ui`), `src/proxy.ts` (`/meet` en `PROTECTED_TENANT`; `Permissions-Policy` = `camera=(self), microphone=(self), display-capture=(self), geolocation=()` cuando `url.pathname.startsWith('/meet/')`), `src/lib/security/csp.ts` (`CspOrigins.realtimeOrigins?: string[]` → `connect-src` con cada origen y su `wss://` equivalente, `media-src` + `blob:`, nueva directiva `worker-src 'self' blob:`), `wrangler.jsonc` (`REALTIMEKIT_ORIGINS`: la lista obtenida en staging), `scripts/check-bundle.mjs` (`'/tenant/meet/[eventId]': <medido + 10 %>`), `src/proxy.test.ts`, `src/lib/security/csp.test.ts`; `messages` (`meet.title`, `meet.recordingNotice`, `meet.closed`, `meet.opensAt`, `meet.back`, `meet.providerError`, `meet.forbidden`, `meet.loading`).

**Interfaces:** `MeetRoom({ eventId }: { eventId: string })`: al montar `calendarApi.join(eventId)`; estados `loading | closed(opensAt) | forbidden | notFound | error | ready(join)`; `ready` → `const RtkMeetingLazy = dynamic(() => import('./rtk-meeting'), { ssr: false })` con `<RtkMeetingLazy authToken onLeft />`; `rtk-meeting.tsx`: `useRealtimeKitClient` + `initMeeting({ authToken })` + `<RealtimeKitProvider value={meeting}><RtkMeeting mode="fill" meeting={meeting} showSetupScreen /></RealtimeKitProvider>`; suscripción a `meeting.self.on('roomLeft', onLeft)` si el kit lo expone, si no solo el botón; cabecera fija con `join.title` y `meet.recordingNotice`; `onLeft` → `router.push(courseId ? \`/courses/${courseId}?tab=calendar\` : '/calendar')` (`courseId` viene de `useEvent(eventId)`).

- [ ] Tests: `meet-room.test.tsx` (kit mockeado con `vi.mock('./rtk-meeting')`): `renders closed state with opening time on 409 MEETING_CLOSED`; `initialises the room with the token and shows the recording notice`; `proxy.test.ts`: `relaxes camera and microphone only under /meet`; `redirects anonymous /meet to login`; `csp.test.ts`: `adds realtime origins to connect, media and worker`.
- [ ] `pnpm test -- meet-room proxy csp` → falla. Implementar; `pnpm build` para medir el chunk de `/tenant/meet/[eventId]` y fijar su límite.
- [ ] Verificación en el navegador integrado con `pnpm dev` + backend local apuntando al app de staging: la sala arranca (cámara/micro pedidos), el indicador de grabación del kit aparece, la cabecera se ve; preset móvil: la UI cabe. Si la CSP bloquea algo, ampliar `REALTIMEKIT_ORIGINS` y anotar la lista final en `docs/deploy.md`.
- [ ] PASS; commit `feat(calendar): página de reunión con RealtimeKit`.

### Task 13: Frontend: sección «Grabaciones» del docente

**Files:** Create `courses/[id]/calendar/recordings-panel.tsx`, `recordings-panel.test.tsx`, `publish-recording-dialog.tsx`; Modify `courses/[id]/calendar/lazy.tsx` (`LazyRecordingsPanel` con `React.lazy`, como `LazyAttendeesPanel`), `event-detail-dialog.tsx` (bajo asistencia, solo `event.canEdit && event.meeting`), `src/lib/calendar/{types,api,hooks}.ts` (`interface RecordingView { id; status: 'RECORDING'|'UPLOADING'|'IMPORTING'|'READY'|'FAILED'; error: string|null; startedAt; stoppedAt; durationSeconds; sizeBytes; publishedItemId }`; `recordings(id)`, `recordingPlayback(id, rid)` → `{url, expiresAt}`, `publishRecording(id, rid, {sectionId, title})` → `{itemId}`, `deleteRecording(id, rid)`; `useRecordings(id)` con `refetchInterval` 30 s mientras exista una fila no terminal; `usePublishRecording`, `useDeleteRecording` invalidan `['calendar']`); secciones del curso: el hook que ya lista secciones en la pestaña de contenido; `messages` (`calendar.recordings.title`, `empty`, `status.RECORDING|UPLOADING|IMPORTING|READY|FAILED`, `failedEmpty`, `view`, `publish`, `publishTitle`, `section`, `publishedLink`, `delete`, `deleteConfirm`, `deletePublished`).

- [ ] Tests: `lists recordings with status, duration and size`; `view opens a native video with the signed url`; `publish posts section and title and shows the item link`; `delete asks for confirmation then calls the api`; `published recordings show the course link instead of delete`.
- [ ] Ejecutar → falla. Implementar.
- [ ] `pnpm typecheck && pnpm lint && pnpm test && pnpm build` (si `/tenant/courses/[id]` supera 319 KB: subir el límite a lo medido y anotarlo para el ADR); commit `feat(calendar): grabaciones del evento para el docente`.

### Task 14: Frontend: consola de plataforma

**Files:** Create `frontend/src/app/platform/console/settings/realtimekit/{page.tsx, realtimekit-form.tsx, lazy-realtimekit-form.tsx, realtimekit-form.test.tsx}`; Modify `src/components/app/platform-shell.tsx` (entrada `realtimekit` junto a `videoService`, icono `Video`), `src/lib/api/types.ts` (`RealtimeKitSettings { fields: SettingView[]; configured: boolean; webhookUrl: string }`, `RealtimeKitTestResult`, `MeetingsDto`), la página de institución de la consola donde vive el selector de proveedor de vídeo (buscar `video-provider` bajo `src/app/platform/console/`): interruptor «Reuniones en la plataforma» (`GET/PUT /api/platform/tenants/{id}/meetings`), deshabilitado con ayuda `meetingsNotConfigured` cuando `RealtimeKitSettings.configured` es falso; `messages` (`platformRealtimeKit.*` con la forma de `platformVideoService`: `title`, `description`, campos, `secretKeep`, `secretMissing`, `save`, `saved`, `test`, `testOk`, `testFailed`, `webhookTitle`, `webhookBody`, `webhookLabel`, `inboxTitle`, `inboxBody`, `copy`, `copied`; `platformTenant.meetings`, `meetingsHelp`, `meetingsNotConfigured`).

- [ ] Tests: `saves only typed secrets`; `test button reports api and inbox`; `meetings toggle is disabled when not configured`.
- [ ] Ejecutar → falla. Implementar (copiar `video-service-form.tsx` y su `page.tsx`).
- [ ] PASS; commit `feat(platform): ajustes de RealtimeKit e interruptor de reuniones por institución`.

### Task 15: Despliegue, humo en staging y memoria

**Files:** Modify `docs/deploy.md` (sección «Reuniones RealtimeKit»: app + presets + webhook, bucket bandeja y token R2, ampliar el token del backend a los dos buckets, ajustes en la consola, `REALTIMEKIT_ORIGINS` en `wrangler.jsonc`, V39 con respaldo previo, humo manual), `memory/context/estado-actual.md`, `memory/decisions/0095-reuniones-realtimekit-grabadas-a-r2.md`, `memory/knowledge/aprendizajes.md`, `memory/00-index.md`, `memory/backlog.md` (seguimientos de la spec §12).

- [ ] Suite completa backend y frontend en verde; `ModularityTest`; `docker build -f backend/Dockerfile backend` sin credenciales.
- [ ] Humo en `testing.` (manual, pasos en `deploy.md`): evento con reunión, dos navegadores, salir, esperar `READY`, «Ver», «Publicar», reproducir como alumno.
- [ ] ADR 0095 (formato de `0094-…`): decisiones de la spec §3 + lo verificado en la Tarea 0 (tipo de `storage_config` que funcionó, copia entre buckets sí/no, presets) + presupuesto de bundle si cambió.
- [ ] Commit `docs(memory): reuniones RealtimeKit grabadas a R2 (ADR 0095, estado, aprendizajes)`.
