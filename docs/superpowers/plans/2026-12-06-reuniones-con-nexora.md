# Reuniones con Nexora Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Un evento ONLINE con «Reunión en la plataforma» puede usar Nexora (ComputeHub «Reuniones») en lugar de RealtimeKit, por evento y por institución, sin grabación, con medición real de minutos.

**Architecture:** `event.meeting_provider` admite `NEXORA`; una interfaz `MeetingBackend` con dos implementaciones (RealtimeKit y Nexora) detrás de `MeetingService`; un cliente REST de Nexora; webhook firmado con HMAC que mide minutos de forma idempotente; página de ajustes de consola con solo la clave `nx_`; sala `<nexora-meeting>` en `/meet/*`. RealtimeKit y su grabación quedan intactos.

**Tech Stack:** Spring Boot / Java (Modulith, `JdbcClient`, Flyway, `java.net.http.HttpClient`), Postgres con RLS, Next.js 15 + React 19, Vitest, next-intl.

**Spec:** `docs/superpowers/specs/2026-12-06-reuniones-con-nexora-diseno.md` (aprobado 2026-12-06). Contrato de Nexora: `../Nexora/docs/api.md` e `integracion.md`.

## Global Constraints

- Todo comentario de código en **inglés**, formato Natural Docs (`Class:` / `Function:` / `Parameters:` / `Returns:` / `Throws:`, sin `@param`); textos de UI, mensajes de error, claves i18n y la memoria Obsidian en español.
- Primero la prueba, después el código. Pruebas nuevas en el mismo paquete que lo que prueban.
- **No tocar RealtimeKit** (cliente, webhook, grabaciones, ajustes, kit del frontend): solo se reutiliza y se envuelve.
- Los ids de Nexora (`mtg_…`) **no son uuid**: viven en `event.meeting_ref`; `event.meeting_id` vale `event.id` en eventos `NEXORA`.
- Nunca registrar ni guardar tokens de participante, la clave `nx_` ni el secreto del webhook; `toString` enmascarado; las excepciones llevan solo el motivo y el estado HTTP.
- Errores de Nexora: `{"error":{"code","message"}}`; se decide por `code` (`TENANT_SUSPENDED` 402, `BUDGET_EXCEEDED` 402, `SERVICE_DISABLED` 403, `KEY_SERVICE_MISMATCH` 403, `INVALID_KEY` 401, `RATE_LIMITED` 429, `NOT_FOUND` 404).
- Trabajo directo a `main` (flujo de AulasVirtuales), un commit por tarea. **No hacer `git push`, no empujar etiquetas, no desplegar y no llamar a Nexora real** sin la orden expresa del usuario; las pruebas usan `FakeNexora`.
- Migración nueva `V66` (la última es `V65__media_document_job.sql`), aditiva, sin `GRANT` (privilegios por default privileges, como V9+).
- El navegador nunca llama a `/v1` de Nexora. Sin `maxParticipants` en `POST /v1/meetings` (el tope lo fija el operador en Nexora, spec §4.9) y sin `permissions` (el valor por defecto de Nexora ya deja `canShareScreen` apagado).

## Review Focus

1. **Avisos repetidos o desordenados:** el mismo `meeting.ended` dos veces (o `participant.*` antes de `meeting.started`) mide los minutos una sola vez (T6).
2. **Cambiar la hora con gente dentro:** se descarta la reunión (`meeting_ref` a `NULL`) y el `meeting.ended` tardío de la anterior igualmente se mide, sin tocar el «en curso» de la nueva (T6).
3. **Nexora sin configurar, suspendida o sin presupuesto:** `join` y la creación responden con códigos propios y distintos de `MEETING_PROVIDER_ERROR`; la clave caducada o de otro servicio (`INVALID_KEY`, `KEY_SERVICE_MISMATCH`) se nombra en «Probar conexión» (T2, T5).
4. **Fugas:** ni el token, ni la clave, ni el secreto, ni la firma aparecen en logs, `toString` ni mensajes de excepción (T2, T3, T5, T6).
5. **Convivencia:** un evento `REALTIMEKIT` creado antes sigue entrando, midiéndose y recibiendo su webhook igual; cambiar el proveedor de la institución no toca eventos existentes (T4, T5).

---

### Task 1: Migración V66 y almacén

**Files:**
- Create: `backend/src/main/resources/db/migration/V66__nexora_meetings.sql`
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/calendar/internal/EventStore.java` (junto a `setMeeting`/`clearMeeting`, líneas ~106-115, y métodos nuevos de sesión medida)
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/calendar/V66MigrationTest.java`, `EventStoreNexoraTest`; ajustar `RlsInvariantTest`

**Interfaces:**
- Produces (`EventStore`): `boolean setMeetingRef(UUID eventId, String ref)`, `Optional<String> meetingRef(UUID eventId)`, `boolean recordSession(UUID tenantId, String sessionId, UUID eventId, int minutes)` (devuelve `true` solo si insertó; `ON CONFLICT (session_id) DO NOTHING`); `clearMeeting` pasa a poner también `meeting_ref = NULL`.
- Produces (SQL): `event.meeting_ref text`, `tenant_quota.meetings_provider text`, tabla `event_meeting_session`.

- [ ] **Step 1: Escribir `V66MigrationTest`** (patrón de `V39MigrationTest`): `meetingProviderAcceptsNexora()` (insertar evento con `NEXORA` y con `REALTIMEKIT` funciona, con `FOO` falla por el `CHECK`); `meetingRefOnlyWithNexora()` (`meeting_ref` con proveedor `REALTIMEKIT` viola el `CHECK`); `meetingRefIsUnique()`; `tenantQuotaProviderDefaultsNull()` y rechaza valores fuera de `REALTIMEKIT`/`NEXORA`; `eventMeetingSessionIsTenantIsolated()` (otra institución no ve filas, RLS forzada).
- [ ] **Step 2: Ejecutar** `cd backend && ./mvnw -q -Dtest=V66MigrationTest test` → falla (columnas inexistentes).
- [ ] **Step 3: Escribir `V66__nexora_meetings.sql`** según spec §4.1: ampliar el `CHECK` de `event.meeting_provider` (borrar y recrear la restricción por su nombre real; mirar V39), `event.meeting_ref` con `CHECK (meeting_ref IS NULL OR meeting_provider = 'NEXORA')` e índice único parcial, `tenant_quota.meetings_provider` con `CHECK` (`NULL`, `REALTIMEKIT`, `NEXORA`), `event_meeting_session(tenant_id uuid NOT NULL REFERENCES tenant ON DELETE CASCADE, session_id text PRIMARY KEY, event_id uuid NOT NULL REFERENCES event ON DELETE CASCADE, minutes int NOT NULL CHECK (minutes >= 0), created_at timestamptz NOT NULL DEFAULT now())` con `ENABLE` + `FORCE ROW LEVEL SECURITY` y la política `tenant_isolation` de V42.
- [ ] **Step 4: Escribir `EventStoreNexoraTest`**: `setMeetingRefStoresAndReads`, `clearMeetingAlsoClearsRef`, `recordSessionIsIdempotent` (segunda llamada con el mismo `sessionId` devuelve `false`).
- [ ] **Step 5: Implementar** los tres métodos y el cambio de `clearMeeting` en `EventStore` (`JdbcClient`, mismo estilo que `setMeeting`).
- [ ] **Step 6: Registrar la tabla** en `RlsInvariantTest` (con RLS, fuera del respaldo) y en `CalendarBackupContributor` solo si la prueba de respaldo lo exige. Ejecutar `./mvnw -q -Dtest='V66MigrationTest,EventStoreNexoraTest,RlsInvariantTest,BackupFlowTest' test` → verde.
- [ ] **Step 7: Commit** `feat(calendar): V66 nexora meetings schema and store`.

### Task 2: Cliente de Nexora, simulado y errores

**Files:**
- Create: `calendar/internal/nexora/NexoraClient.java`, `NexoraConfig.java`, `NexoraConfigProvider.java`, `NexoraProperties.java`, `NexoraException.java` (paquete `cloud.aulasvirtuales.lms.calendar.internal.nexora`, calcados de `realtimekit/`)
- Create: `backend/src/test/java/cloud/aulasvirtuales/lms/support/FakeNexora.java`
- Modify: `shared/error/ErrorCode.java` (junto a `MEETING_PROVIDER_ERROR`, línea ~125), mensajes `error.meeting.*` en los `messages*.properties` del backend, `AbstractIntegrationTest` (`r.add("app.calendar.nexora.default-base-url", () -> FakeNexora.get().baseUrl())`, `reset()` entre pruebas como `FakeRealtimeKit`)
- Test: `NexoraClientTest`, `NexoraConfigTest`

**Interfaces:**
- `settings/SettingKeys.java` (movido aquí desde T3, porque `NexoraConfigProvider` lo lee): `NEXORA_API_KEY = "meetings.nexora.api_key"`, `NEXORA_BASE_URL = "meetings.nexora.base_url"`, `NEXORA_WEBHOOK_SECRET = "meetings.nexora.webhook_secret"`, `MEETINGS_PROVIDER = "meetings.provider"` y la lista `NEXORA`; T3 añade solo su validación en `SettingRegistry`.
- `record NexoraConfig(String apiKey, String baseUrl, String webhookSecret)`: `isConfigured()` = clave no vacía y `baseUrl` https (o `http://` solo a `localhost` o `127.0.0.1`, como `RealtimeKitProperties`; el simulado escucha en `127.0.0.1`); `toString` enmascara clave y secreto.
- `NexoraConfigProvider`: `NexoraConfig current()` (lee `SettingKeys.NEXORA_*`; sin BD de ajustes = sin configurar, como `RealtimeKitConfigProvider`; `base_url` vacío usa `NexoraProperties.defaultBaseUrl`) y `NexoraConfig require()` (lanza `DomainException(ErrorCode.MEETINGS_NOT_CONFIGURED)`).
- `NexoraProperties` bajo `app.calendar.nexora`: `defaultBaseUrl` (vacío por defecto; `CALENDAR_NEXORA_BASE_URL`), `connectTimeout` `PT5S`, `requestTimeout` `PT15S`; mismas validaciones `https` salvo localhost.
- `NexoraException(int status, String code)`: `status()`, `code()`, `isTransient()` (0, 429 o ≥ 500); el mensaje no lleva cuerpos.
- `NexoraClient`: `String createMeeting(NexoraConfig c, CreateMeeting m)` (devuelve `mtg_…`); `String addParticipant(NexoraConfig c, String meetingRef, AddParticipant p)` (devuelve el token); `void endMeeting(NexoraConfig, String)`; `void deleteMeeting(NexoraConfig, String)`; `Optional<MeetingState> meeting(NexoraConfig, String)`; `List<SessionInfo> sessions(NexoraConfig, String)`; `void checkKey(NexoraConfig)`; `Connected connect(NexoraConfig, String webhookUrl)`. Registros: `CreateMeeting(String title, String metadata)`, `AddParticipant(String role, String name, String externalId, Instant expiresAt)`, `MeetingState(String status)`, `SessionInfo(String id, Instant startedAt, Instant endedAt, int participantSeconds)`, `Connected(String webhookUrl, String secret, String secretsVersion)`.
- Nuevos `ErrorCode`: `MEETING_SERVICE_SUSPENDED` (409), `MEETING_SERVICE_DISABLED` (409), `MEETING_SERVICE_BUDGET_EXCEEDED` (409), con claves `error.meeting.service-suspended|disabled|budget-exceeded`.
- `FakeNexora.get()` (servidor HTTP local como `FakeRealtimeKit`): `baseUrl()`, `reset()`, `requests()`, `meetingsCreated()`, `participants()`, `lastCreateMeeting()`, `failNextWith(int status, String code)`, `sessions(String meetingId, List<SessionInfo>)`, `setSecret(String)`, y `signWebhook(byte[] body, long t)` que produce la cabecera `Nexora-Signature` real (HMAC-SHA256 de `t.cuerpo`).

- [ ] **Step 1: Escribir `NexoraClientTest`** contra `FakeNexora`: `createMeetingSendsTitleAndMetadataOnlyAndReturnsId` (el cuerpo no lleva `maxParticipants` ni `permissions`; cabecera `Authorization: Bearer nx_…`), `addParticipantSendsRoleNameExternalIdAndExpiresAt` (devuelve el token), `suspendedTenantMapsToCode402TenantSuspended`, `serviceDisabledMapsTo403`, `rateLimitedIsTransient`, `notFoundReturnsEmptyMeeting`, `connectReturnsSecretAndVersion`, `exceptionMessageHasNoBodyOrToken` (el cuerpo de error del simulado lleva un texto marcador que no debe aparecer en `getMessage()`), `noRedirectsFollowed`.
- [ ] **Step 2: Escribir `NexoraConfigTest`**: `toStringMasksSecrets`, `unconfiguredWithoutKey`, `insecureBaseUrlRejectedExceptLocalhost`.
- [ ] **Step 3: Ejecutar** `./mvnw -q -Dtest='NexoraClientTest,NexoraConfigTest' test` → falla (no compila).
- [ ] **Step 4: Implementar** las clases con `java.net.http.HttpClient` (`followRedirects(NEVER)`, tiempos de `NexoraProperties`), el `ObjectMapper` del contexto y los registros de arriba; mapear `error.code` de la respuesta a `NexoraException(status, code)`.
- [ ] **Step 5: Implementar `FakeNexora`** (misma estructura que `FakeRealtimeKit`, ids `mtg_`/`ptc_`/`rms_` de 26 caracteres Crockford) y enchufarlo en `AbstractIntegrationTest`.
- [ ] **Step 6: Ejecutar** las dos pruebas → verde; `./mvnw -q -Dtest=ModularityTest test` → verde.
- [ ] **Step 7: Commit** `feat(calendar): nexora client, config and fake`.

### Task 3: Ajustes de plataforma, conexión y recogida del secreto

**Files:**
- Modify: `settings/internal/SettingRegistry.java` (+ `SettingRegistryTest`); las claves ya existen desde T2
- Create: `calendar/internal/web/PlatformNexoraController.java`, `PlatformNexoraDtos.java`; `calendar/internal/nexora/NexoraSecretRefresher.java`
- Modify: `calendar/internal/CalendarJobs.java` (llamar al refresco)
- Test: `PlatformNexoraSettingsTest` (calcada de `PlatformRealtimeKitSettingsTest`), `NexoraSecretRefresherTest`

**Interfaces:**
- Consumes: `NexoraClient.checkKey`, `NexoraClient.connect`, `NexoraConfigProvider`.
- Produces: `GET/PUT /api/platform/settings/nexora` (vista con `configured`, `apiKeySet`, `baseUrl`, `webhookUrl`, `connected` y `provider` —el ajuste de plataforma `meetings.provider`, `REALTIMEKIT` por defecto—, sin secretos; el PUT acepta `apiKey`, `baseUrl` y `provider`, todos opcionales), `POST /api/platform/settings/nexora/test` (resultado `ok` o el código nombrado) y `POST /api/platform/settings/nexora/connect` (registra `https://<host del API>/api/webhooks/nexora`, guarda `webhook_secret`); `NexoraSecretRefresher.refresh()` (vuelve a llamar a `connect` y guarda el secreto si cambió; sin configurar no hace nada; fallos solo al log con la clase).
- `SettingRegistry`: `api_key` secreta (patrón `nx_` + resto sin espacios), `base_url` no secreta (https o `http://localhost`), `webhook_secret` secreta, `meetings.provider` en `{REALTIMEKIT, NEXORA}`.

- [ ] **Step 1: Escribir `PlatformNexoraSettingsTest`**: `getNeverReturnsSecrets`, `putStoresKeyEncryptedAndRejectsMalformed` (422 con `field`), `onlySuperAdmin` (403 a otros), `testReportsOkAgainstFake`, `testNamesSuspendedBudgetAndWrongService`, `connectRegistersWebhookUrlAndStoresSecret` (la petición al simulado lleva `webhookUrl` terminada en `/api/webhooks/nexora`), `connectIsIdempotent`.
- [ ] **Step 2: Escribir `NexoraSecretRefresherTest`**: `storesRotatedSecret` (el simulado cambia su secreto), `doesNothingWhenUnconfigured`, `swallowsFailuresWithoutLoggingBodies`.
- [ ] **Step 3: Ejecutar** `./mvnw -q -Dtest='PlatformNexoraSettingsTest,NexoraSecretRefresherTest,SettingRegistryTest' test` → falla.
- [ ] **Step 4: Implementar** claves, registro, controlador, DTO y refrescador; en `CalendarJobs.tick` llamar a `NexoraSecretRefresher.refresh()` como mucho cada 10 minutos (misma técnica que la tarea de secretos del servicio de vídeo: buscar `video-service` en los jobs de `material`). Auditoría con las acciones existentes de ajustes.
- [ ] **Step 5: Ejecutar** las pruebas → verde. Commit `feat(calendar): nexora platform settings, connect and secret refresh`.

### Task 4: Proveedor por institución y creación de eventos

**Files:**
- Modify: `material/Materials.java` (+ `material/internal/MaterialService.java:176`, `QuotaService.java:200-220`, `domain/TenantQuota.java:18,43-47`): `String meetingsProvider()` resuelve a `REALTIMEKIT` o `NEXORA` (anulador de la institución, si no `meetings.provider`, si no `REALTIMEKIT`)
- Modify: `material/internal/web/PlatformQuotaController.java:95-112`: el DTO de reuniones y su PUT ganan `provider` (nulo = el de la plataforma)
- Modify: `calendar/internal/EventRules.java:47-51` (`requireMeetingProvider` acepta `REALTIMEKIT`, `NEXORA` y `PLATFORM`), `EventService.java` (líneas ~86, ~328-337, ~355): resolver `PLATFORM` al proveedor vigente al crear o al añadir la reunión a un evento; un evento con proveedor ya fijado lo conserva
- Modify: `EventRequests.java` (comentarios; el `@Size(max = 32)` sirve)
- Test: `EventRulesTest`, `EventMeetingFlowTest` (casos nuevos), `PlatformQuotaControllerTest`

**Interfaces:**
- Consumes: `NexoraConfigProvider.current()` (si el proveedor resuelto es `NEXORA` y no está configurado → `MEETINGS_NOT_CONFIGURED`).
- Produces: `Materials.meetingsProvider(): String`; `PlatformQuotaController` expone `provider` por institución; `EventService` guarda `meeting_provider = 'NEXORA'` cuando corresponde.

- [ ] **Step 1: Escribir pruebas**: `EventRulesTest.platformIsAcceptedAndNexoraIsAccepted`; `EventMeetingFlowTest`: `createWithPlatformUsesTenantOverrideNexora`, `createWithPlatformDefaultsToRealtimeKitUntilPlatformSwitches`, `createWithNexoraWithoutConfigurationIs409NotConfigured`, `existingRealtimeKitEventKeepsProviderAfterSwitch`, `explicitRealtimeKitStillAccepted`; `PlatformQuotaControllerTest`: `providerOverrideRoundTripsAndAudits`, `invalidProviderRejected`.
- [ ] **Step 2: Ejecutar** `./mvnw -q -Dtest='EventRulesTest,EventMeetingFlowTest,PlatformQuotaControllerTest' test` → falla.
- [ ] **Step 3: Implementar** la resolución y el DTO. La migración ya está hecha en T1; no tocar `EventStore.Row`.
- [ ] **Step 4: Ejecutar** → verde, más `ModularityTest` (la interfaz `Materials` es pública del módulo `material`). Commit `feat(calendar): per-institution meeting provider`.

### Task 5: Entrada a la sala por `MeetingBackend`

**Files:**
- Create: `calendar/internal/MeetingBackend.java`, `RealtimeKitMeetingBackend.java`, `NexoraMeetingBackend.java`
- Modify: `calendar/internal/MeetingService.java` (ensureMeeting y join, líneas 101-170), `EventService.java:409-412` (al limpiar la reunión por cambio de hora, terminar la de Nexora con `endMeeting` sin que un fallo de Nexora impida guardar), borrado de evento (`deleteMeeting`)
- Test: `MeetingJoinFlowTest` (casos Nexora), `NexoraMeetingBackendTest`

**Interfaces:**
- `interface MeetingBackend { String provider(); Created createMeeting(EventStore.Row event, UUID tenantId, Instant now); String issueToken(Handle meeting, EventStore.Row event, UUID userId, String displayName, boolean host); String serverUrl(); boolean supportsRecording(); void end(Handle meeting); record Created(UUID key, String ref) {} record Handle(UUID key, String ref) {} }`.
- `NexoraMeetingBackend`: `createMeeting` llama a `NexoraClient.createMeeting` con `title` y `metadata = tenantId + "/" + eventId` y devuelve `Created(event.id(), mtgRef)`; `issueToken` pasa `role` `host`/`participant`, `externalId = userId`, `expiresAt = event.meetingClosesAt()`; `serverUrl()` = `baseUrl`; `supportsRecording()` = `false`; traduce `NexoraException` (402 `TENANT_SUSPENDED`, 402 `BUDGET_EXCEEDED`, 403 `SERVICE_DISABLED`/`KEY_SERVICE_MISMATCH`) a `MEETING_SERVICE_*` y el resto a `MEETING_PROVIDER_ERROR`.
- `MeetingService.MeetingJoin` pasa a `(String token, String role, Instant expiresAt, String title, boolean recordingAllowed, String provider, String serverUrl)` con `toString` que sigue enmascarando el token. `ensureMeeting` guarda `meeting_id` y, si hay `ref`, `meeting_ref` en la misma transacción que bloquea la fila.

- [ ] **Step 1: Escribir pruebas** (`MeetingJoinFlowTest`): `nexoraJoinCreatesMeetingOnceAndIssuesHostToken`, `nexoraJoinIssuesParticipantTokenWithExpiryAtWindowClose`, `nexoraConcurrentFirstEntriesCreateOneMeeting` (varios hilos, `meetingsCreated() == 1`), `nexoraJoinRecordsJoinWithEventIdAsMeetingKey`, `nexoraJoinWhenUnconfiguredIs409NotConfigured`, `nexoraSuspendedMapsToServiceSuspendedCode`, `nexoraBudgetMapsToBudgetCode`, `realtimeKitJoinUnchanged` (el caso existente sigue verde), `joinResponseToStringHidesToken`, `closedWindowStillMeetingClosed`. `NexoraMeetingBackendTest`: `metadataCarriesTenantAndEvent`, `externalIdIsUserId`, `recordingNotSupported`. En `EventMeetingFlowTest`: `changingStartDiscardsNexoraMeetingAndEndsItRemotely`, `changingStartSurvivesNexoraDown`, `deletingEventDeletesRemoteMeeting`.
- [ ] **Step 2: Ejecutar** → falla.
- [ ] **Step 3: Implementar** la interfaz y las dos implementaciones (la de RealtimeKit solo envuelve el código actual de `MeetingService`; el comportamiento no cambia) y reescribir `MeetingService` para elegir por `event.meetingProvider()`.
- [ ] **Step 4: Ejecutar** `./mvnw -q -Dtest='MeetingJoinFlowTest,NexoraMeetingBackendTest,EventMeetingFlowTest,RealtimeKitClientTest,ModularityTest' test` → verde. Commit `feat(calendar): join Nexora meetings through MeetingBackend`.

### Task 6: Webhook, medición idempotente y reconciliación

**Files:**
- Create: `calendar/internal/nexora/NexoraWebhookVerifier.java`, `NexoraWebhookParser.java`, `calendar/internal/web/NexoraWebhookController.java`, `calendar/internal/NexoraMeetingEvents.java`
- Modify: `auth/internal/SecurityConfig.java` (`permitAll` en ~línea 74 y exención de CSRF en ~línea 120), `auth/internal/security/RateLimitFilter.java:145` (300 por minuto por IP) y `RateLimitFilterTest`, `RecordingService.sweep` o `CalendarJobs` para la reconciliación
- Test: `NexoraWebhookVerifierTest`, `NexoraWebhookTest`, `NexoraSweepTest`

**Interfaces:**
- `NexoraWebhookVerifier.boolean verify(byte[] body, String signatureHeader)`: parsea `t=<seg>,v1=<hex>`, rechaza `t` a más de 300 s del reloj (pasado o futuro), HMAC-SHA256 de `t + "." + cuerpo` con **el texto** del secreto de `NexoraConfig.webhookSecret()`, comparación en tiempo constante; sin secreto configurado = `false`.
- `NexoraMeetingEvents`: `void onStarted(UUID tenantId, UUID eventId, String meetingRef)` (fija «en curso» solo si `meeting_ref` coincide), `void onEnded(UUID tenantId, UUID eventId, String sessionId, double participantMinutes)` (**no** exige coincidencia de `meeting_ref`; inserta con `EventStore.recordSession` y solo si insertó llama `UsageMeter.addMeetingMinutes(tenantId, (int) Math.ceil(participantMinutes))`; limpia «en curso» si la reunión vigente coincide).
- `NexoraWebhookController`: `POST /api/webhooks/nexora`, cabecera `Nexora-Signature`, cuerpo ≤ 256 KB leído con tope; `400` si falta o falla la firma o el JSON es inválido; `200` en lo demás (evento desconocido, `metadata` mal formada, evento o institución inexistentes, `participant.*`); la institución sale de `metadata` (`tenantId/eventId`) **solo después** de verificar la firma y se ejecuta con `TenantContext.runAs`.
- **Sin doble medición:** el barrido actual de RealtimeKit (`RecordingService.sweep` → `EventStore.staleLive`/`clearStaleLive`, que estima `duración × countJoins`) debe **excluir** los eventos `NEXORA` (filtro `meeting_provider = 'REALTIMEKIT'` en `staleLive`; como `meeting_id = event.id` en Nexora, sin el filtro se medirían dos veces). `clearStaleLive` sí limpia el «en curso» de los `NEXORA` tras reconciliarlos. Prueba: `nexoraStaleLiveIsNotMeteredByRealtimeKitSweep`.
- Reconciliación: para eventos `NEXORA` «en curso» pasada su duración + 2 h (lista aparte, p. ej. `EventStore.staleLiveNexora(Instant now)`) consultar `NexoraClient.sessions(...)` y medir las sesiones cerradas que falten con la misma `recordSession`.

- [ ] **Step 1: Escribir `NexoraWebhookVerifierTest`** con el vector de `../Nexora/docs/api.md` («Firma»: secreto `ejemplo-no-real-secreto-de-webhook-000000000`, `t=1796396400`, firma `7366c072bbd06af73f036822380b67c0f4a43e589bff073e92e56be966dbcebc`, con un reloj fijo): `validSignatureAccepted`, `tamperedBodyRejected`, `wrongSecretRejected`, `oldTimestampRejected`, `futureTimestampRejected`, `malformedHeaderRejected`, `missingSecretRejects`.
- [ ] **Step 2: Escribir `NexoraWebhookTest`** (HTTP real contra el contexto): `badSignatureIs400`, `unknownEventTypeIs200`, `metadataFromAnotherTenantOrMalformedIs200AndIgnored`, `endedMetersCeilOfParticipantMinutes` (2,01 min → 3), `duplicateEndedMetersOnce`, `endedBeforeStartedStillMeters`, `staleEndedAfterHourChangeStillMetersAndKeepsNewLiveState` (Review Focus 2), `startedSetsLiveOnlyWhenRefMatches`, `participantEventsIgnored`, `oversizedBodyIs400`, `logsContainNoBodyOrSignature`; `RealtimeKitWebhookTest` existente sigue verde.
- [ ] **Step 3: Escribir `NexoraSweepTest`**: `lostEndedNoticeIsMeteredFromSessions`, `alreadyMeteredSessionNotCountedAgain`, `nexoraDownLeavesLiveStateForNextSweep`.
- [ ] **Step 4: Ejecutar** `./mvnw -q -Dtest='NexoraWebhookVerifierTest,NexoraWebhookTest,NexoraSweepTest,RateLimitFilterTest' test` → falla.
- [ ] **Step 5: Implementar** verificador, analizador (JSON del evento: `id`, `type`, `data.*`), controlador, `NexoraMeetingEvents`, rutas de seguridad y reconciliación.
- [ ] **Step 6: Ejecutar** esas pruebas más `RealtimeKitWebhookTest,RecordingPipelineFlowTest,ModularityTest` → verde. Commit `feat(calendar): nexora webhook, idempotent metering and sweep`.

### Task 7: Sala `<nexora-meeting>`, tipos y CSP en el frontend

**Files:**
- Create: `frontend/src/app/tenant/meet/[eventId]/nexora-meeting.tsx`, `nexora-meeting.test.tsx`
- Modify: `meet-room.tsx` (elegir componente por `join.provider`; motivos de salida), `lib/calendar/types.ts` (`MeetingView.provider: 'REALTIMEKIT' | 'NEXORA'`; `MeetingJoin` + `provider`, `serverUrl: string | null`; `EventInput.meetingProvider?: 'REALTIMEKIT' | 'PLATFORM' | ''`), `app/tenant/(app)/courses/[id]/calendar/event-form.ts` (enviar `'PLATFORM'` al crear o añadir la reunión), `lib/security/csp.ts` y `src/proxy.ts:174-177` (`NEXORA_ORIGINS` se suma a `realtimeOrigins`, mismo filtro `realtimeSource`), `frontend/wrangler.jsonc` y `infra/.env.example` (`NEXORA_ORIGINS`), `messages/es.json` y `messages/en.json` (`meet.leave.{ended,kicked,suspended,replaced,error}` y `meet.noRecording`)
- Test: `meet-room.test.tsx`, `event-dialog.test.tsx`/`event-form` casos nuevos, `proxy.test.ts`, pruebas de `lib/security/csp`

**Interfaces:**
- `NexoraMeetingRoom({ serverUrl, token, locale, onLeft, onError }: { serverUrl: string; token: string; locale: 'es' | 'en'; onLeft: (reason: string) => void; onError: () => void })` (export por defecto, carga perezosa con `next/dynamic` y `ssr: false` como `rtk-meeting.tsx`): inserta una sola vez `<script type="module" src="${serverUrl}/ui/v1/nexora-meeting.js">` (`script-src` ya es `'nonce-…' 'strict-dynamic'`: un script insertado por el código de la página se permite), espera `customElements.whenDefined('nexora-meeting')`, renderiza `React.createElement('nexora-meeting', { token, locale, ref })` dentro de un contenedor de altura definida y escucha `joined`/`left` (`event.detail.reason`). No cambia la `key` ni mueve el elemento.
- Motivos de `left`: `left`, `ended`, `kicked`, `suspended`, `replaced`, `error`. El elemento ya muestra su propia pantalla final; `onLeft(reason)`: con `left` (la persona pulsó «Salir») `MeetRoom` navega de inmediato al evento; con cualquier otro motivo deja visible la pantalla final del elemento y muestra debajo el botón «Volver al evento» (nadie es redirigido antes de leer por qué salió). La prueba `reportsLeftReason` fija ambos comportamientos.

- [ ] **Step 1: Escribir pruebas**: `nexora-meeting.test.tsx` (con `customElements` simulado): `loadsScriptOnceFromServerUrl`, `rendersElementWithTokenAndLocale`, `reportsLeftReason`, `reportsErrorWhenScriptFails`, `removesElementOnUnmount`; `meet-room.test.tsx`: `usesNexoraRoomWhenProviderIsNexora`, `usesRealtimeKitRoomOtherwise`, `showsNoRecordingNoticeForNexora`, `mapsServiceSuspendedErrorToItsOwnText`; `event-form`: `createsWithPlatformProvider`, `editKeepsExistingProvider`; `proxy.test.ts` y CSP: `nexoraOriginsAddConnectSrcWithWssTwinOnlyInMeet`, `scriptSrcUnchanged`, `invalidNexoraOriginDropped`.
- [ ] **Step 2: Ejecutar** `cd frontend && pnpm vitest run "src/app/tenant/meet" src/proxy.test.ts src/lib/security "src/app/tenant/(app)/courses/[id]/calendar"` → falla.
- [ ] **Step 3: Implementar** lo anterior, con los textos en español e inglés.
- [ ] **Step 4: Ejecutar** esas pruebas, `pnpm typecheck`, `pnpm lint` y `pnpm build` + `node scripts/check-bundle.mjs` → verde (el presupuesto de `/tenant/meet/[eventId]` no se toca). Commit `feat(frontend): Nexora meeting room, event form and CSP`.

### Task 8: Consola de plataforma

**Files:**
- Create: `frontend/src/app/platform/console/settings/nexora/{page.tsx,lazy-nexora-form.tsx,nexora-form.tsx,nexora-form.test.tsx}` (copia de `settings/video-service/` y `realtimekit/`)
- Modify: `components/app/platform-shell.tsx:54` (entrada de menú «Reuniones (Nexora)») y su prueba, `lib/api/types.ts` (tipos de `/api/platform/settings/nexora`), `app/platform/console/tenants/[id]/tenant-meetings-card.tsx` (+ prueba): selector de proveedor `Por defecto de la plataforma / RealtimeKit / Nexora` junto al interruptor; el ajuste de plataforma `meetings.provider` en la página de Nexora; `messages/es.json` y `en.json`

**Interfaces:**
- Consumes: endpoints de T3 y T4. El formulario muestra el campo de la clave (nunca la devuelve), «Probar conexión», «Conectar» (muestra la URL del webhook), el estado de conexión y los códigos nombrados (`TENANT_SUSPENDED`, `SERVICE_DISABLED`, `BUDGET_EXCEEDED`, `KEY_SERVICE_MISMATCH`, `INVALID_KEY`); «Avanzado» con `base_url`.

- [ ] **Step 1: Escribir `nexora-form.test.tsx`**: `showsOnlyKeyFieldByDefault`, `savesKeyWithoutEchoingIt`, `testShowsNamedBlockers`, `connectShowsWebhookUrl`, `advancedRevealsBaseUrl`; `tenant-meetings-card.test.tsx`: `providerSelectorSendsOverrideAndNullForDefault`; `platform-shell.test.tsx`: `nexoraMenuEntryPresent`.
- [ ] **Step 2: Ejecutar** → falla. **Step 3: Implementar.** **Step 4:** pruebas, `pnpm typecheck` y `pnpm lint` en verde. Commit `feat(console): Nexora settings page and per-institution provider`.

### Task 9: Humo local, runbook y memoria

**Files:**
- Modify: `docs/deploy.md` (sección nueva «Reuniones con Nexora»: orden de pasos, variables `NEXORA_ORIGINS` y `CALENDAR_NEXORA_BASE_URL`, clave `nx_` desde la consola de ComputeHub sin pasar por el chat, conexión y prueba, activación por institución, vuelta atrás cambiando el proveedor, verificaciones pendientes), `memory/decisions/` (ADR nuevo «Reuniones con Nexora como segundo proveedor»), `memory/context/estado-actual.md`, `memory/00-index.md`, `memory/knowledge/aprendizajes.md`

- [ ] **Step 1:** `cd backend && ./mvnw -q verify` y `cd frontend && pnpm test && pnpm typecheck && pnpm lint` → verdes (anotar recuentos y los fallos inestables conocidos de la memoria).
- [ ] **Step 2:** El ADR `0149` ya existe (decisión aprobada): completarlo con lo decidido al implementar (desviaciones con su costo) y actualizar `estado-actual`, el índice y `aprendizajes` con `actualizado` y qué cambió; la nota dice «sin desplegar, sin probar contra Nexora real».
- [ ] **Step 3: Prueba real contra Nexora de staging: SOLO con la aprobación expresa del usuario** (gasta SFU; la clave `nx_` la pone él desde `~/.config/computehub/` y nunca pasa por el chat): una reunión de 2 personas desde AulasVirtuales en local con `NEXORA_ORIGINS`, comparando los minutos de AV con los de «Uso y cobro» de ComputeHub. Sin esa aprobación, este paso queda como pendiente en la memoria.
- [ ] **Step 4: Commit** `docs: Nexora meetings runbook and memory`. No empujar ni etiquetar sin orden.
