# Calendario fase 3D — Suscripción al calendario (feed `.ics` por usuario) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** que cada usuario genere un enlace secreto de su calendario que Google Calendar, Outlook y Apple Calendar refresquen solos, con los eventos que ese usuario ve, y que pueda rotarlo o desactivarlo.

**Architecture:** V36 crea `calendar_feed` (un token por usuario, solo su hash SHA-256, RLS forzada, fuera del respaldo). En el módulo `calendar`, `FeedStore` (JdbcClient) y `FeedService` gestionan el token; un controlador con sesión crea, consulta y desactiva, y uno público (`/api/public/calendar/feed/{token}.ics`) resuelve el token bajo la RLS de la institución del host, actúa «como ese usuario» (principal de solo lectura) y reutiliza la consulta del calendario y `IcsWriter`. El Worker del frontend expone la misma ruta en el host de la institución con un proxy anónimo, y `/calendar` gana «Suscribirse» con un diálogo diferido.

**Tech Stack:** Spring Boot 3.4 / Java 21 / Spring Modulith / JdbcClient / Flyway / PostgreSQL 17 (RLS forzada); Next.js 16 / React 19 / next-intl / TanStack Query / Vitest; Cloudflare Workers (OpenNext).

**Spec:** `docs/superpowers/specs/2026-10-16-calendario-fase-3-diseno.md` (§3D «Suscripción al calendario»; aprobada el 2026-10-16). Fases previas: ADR-0072, 0074, 0075, 0076, 0079.

## Global Constraints

- Enlace secreto por usuario: `https://<institución>/api/public/calendar/feed/<token>.ics` (y su forma `webcal://`).
- Contenido: los eventos que **ese usuario ve** (mismas reglas que `/calendar`, incluida la cohorte de 3C), desde **30 días atrás** hasta **180 días adelante**, **como mucho 500**; cada evento con el mismo `VEVENT` que el `.ics` actual (`UID` estable, `SEQUENCE`). **Sin entregas.** `X-WR-CALNAME` con el nombre de la institución.
- Token: **32 bytes aleatorios en base64url**; en la base solo su **hash SHA-256**. **Uno por usuario**: generar uno nuevo invalida el anterior; también se puede **revocar**. **Nunca se registra en logs.**
- Seguridad: ruta pública protegida por el token; la institución sale del host; usuario suspendido o borrado ⇒ **404** (como un token inválido); **límite de peticiones por IP** en el filtro existente; `Cache-Control: private, max-age=900`; la consulta corre «como ese usuario» en modo de solo lectura; el token **no** entra en el respaldo.
- Gestión en `/calendar`: botón «Suscribirse» → diálogo con el enlace y «Copiar», instrucciones breves para Google, Outlook y Apple, «Generar un enlace nuevo» (avisa de que el anterior deja de funcionar) y «Desactivar».
- Datos: tabla `calendar_feed` (`tenant_id`, `user_id` único FK `app_user` ON DELETE CASCADE, `token_hash` único, `created_at`, `last_used_at`), RLS forzada; la búsqueda por hash corre bajo la RLS de la institución del host (un token de otra institución no se encuentra).
- API: `POST /api/tenant/calendar/feed` (crea o rota; devuelve el enlace **una sola vez**), `GET` (si existe y cuándo se usó; **nunca** el token), `DELETE` (desactivar). `GET /api/public/calendar/feed/{token}.ics`.
- Presupuesto: `pnpm build` con «✔ Presupuesto OK»; el diálogo va con `React.lazy` (se monta al pulsar «Suscribirse»).
- Commits en español, con `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`. Nunca `git stash` a secas. Rama `feat/calendario-fase-3d` desde `main` (`31a67ef5`).

### Decisiones del controlador (rulings previos a la ejecución)

- **R1 — El enlace no caduca solo:** se rota o se desactiva (como dice la spec); el diálogo advierte que quien tenga el enlace ve los eventos. Coste si es incorrecto: un enlace filtrado sirve hasta que el usuario lo rote.
- **R2 — El `VEVENT` es el del `.ics` actual,** incluido `LOCATION` con el enlace de la reunión en línea (la spec pide el mismo `VEVENT`). Coste si es incorrecto: el enlace de Zoom/Meet viaja en el feed; quitarlo es una línea en `IcsWriter`.
- **R3 — Sin interruptor por institución ni aviso por correo** al generar o desactivar el enlace (la spec no los pide): van al backlog.
- **R4 — Tope de 500:** si la ventana tiene más, se priorizan los eventos desde ahora en adelante y después los pasados más recientes; la salida va en orden cronológico.
- **R5 — Solo cuentas `ACTIVE` sirven el feed:** `PENDING`, `SUSPENDED` o inexistente ⇒ 404; el bloqueo temporal por intentos de contraseña (`locked`) no lo corta.
- **R6 — `last_used_at` se actualiza como mucho una vez por hora** (cada suscriptor refresca a menudo; evita una escritura por petición).
- **R7 — Un token con forma inválida** (no 43 caracteres base64url, o sin `.ics`) ⇒ 404 sin consultar la base.
- **R8 — La URL vive en el host de la institución** (el Worker): una ruta de Next `app/api/public/calendar/feed/[file]/route.ts` reenvía el GET al backend **sin cookies ni sesión**, con el host y el token de proxy como el BFF, y devuelve cuerpo, `Content-Type` y `Cache-Control`.
- **R9 — Límite:** 60 GET por minuto e IP para el prefijo `/api/public/calendar/feed/` (propiedad `app.rate-limit.calendar-feed-per-minute`, por defecto 60), con un contador por plantilla de ruta (como `PUBLIC_SITE_KEY`).
- **R10 — Feed vacío:** un `VCALENDAR` válido sin `VEVENT`, con `X-WR-TIMEZONE` de la zona del usuario (o `UTC`).
- **R11 — Solo usuarios de institución** (`hasRole('USER')`) gestionan su enlace; los de plataforma no.

## Review Focus

1. **Token de otra institución presentado en el host de esta:** 404 (la RLS de la institución del host no lo encuentra) — Task 3.
2. **Dos «Generar un enlace nuevo» seguidos:** solo funciona el último; el anterior y el primero dan 404 — Task 2 (rotación) y Task 3 (feed).
3. **El usuario pierde la matrícula o sale de la cohorte:** el siguiente refresco ya no trae esos eventos — Task 3.
4. **Token deformado** (mayúsculas cambiadas, sin `.ics`, demasiado corto, con caracteres fuera de base64url): 404, nunca 500 — Task 3.
5. **La respuesta pública no fija cookies ni expone el token:** sin `Set-Cookie`, `Cache-Control: private, max-age=900`, y el token no aparece en ningún log de la aplicación — Task 3 y Task 4.

---

### Task 1: V36 `calendar_feed` y `FeedStore`

**Files:**
- Create: `backend/src/main/resources/db/migration/V36__calendar_feed.sql`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/calendar/internal/FeedStore.java`
- Modify: `backend/src/test/java/cloud/aulasvirtuales/lms/RlsInvariantTest.java` (`EXPECTED` + `"calendar_feed"`)
- Modify: `backend/src/test/java/cloud/aulasvirtuales/lms/backup/internal/BackupFlowTest.java` (lista de tablas excluidas del respaldo: `"calendar_feed", // secreto de suscripción: nunca se respalda (spec calendario 3D)`)
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/calendar/V36MigrationTest.java`, `backend/src/test/java/cloud/aulasvirtuales/lms/calendar/internal/FeedStoreTest.java`

**Interfaces:**
- Produces:
  - Tabla `calendar_feed(tenant_id uuid NOT NULL FK tenant ON DELETE CASCADE, user_id uuid NOT NULL UNIQUE FK app_user ON DELETE CASCADE, token_hash text NOT NULL UNIQUE CHECK (char_length(token_hash) = 64), created_at timestamptz NOT NULL DEFAULT now(), last_used_at timestamptz)`, PK `user_id`, RLS `ENABLE` + `FORCE` con `tenant_isolation`.
  - `record FeedStore.Feed(UUID userId, Instant createdAt, Instant lastUsedAt)`
  - `void FeedStore.replace(UUID userId, String tokenHash)` — inserta o sustituye (rota) el hash del usuario, `created_at = now()`, `last_used_at = NULL`.
  - `Optional<Feed> FeedStore.find(UUID userId)`
  - `Optional<UUID> FeedStore.userByHash(String tokenHash)`
  - `boolean FeedStore.delete(UUID userId)`
  - `void FeedStore.touch(UUID userId, Instant now)` — `last_used_at = now` solo si es nulo o anterior a `now - 1 h` (R6).

- [ ] **Step 1: Pruebas que fallan** — `V36MigrationTest` (patrón `V34MigrationTest`; `confdeltype::text`): RLS forzada y política; las dos FK en cascada (`app_user:c`, `tenant:c`); `user_id` único (segundo insert del mismo usuario ⇒ `DataIntegrityViolationException`) y `token_hash` único; un hash de 10 caracteres falla el CHECK; borrar el usuario borra su fila. `FeedStoreTest` (bajo `TenantContext.runAs`): `replace` dos veces deja una sola fila con el último hash; `userByHash` del hash viejo vacío y del nuevo el usuario; desde otra institución `userByHash` del mismo hash vacío; `touch` escribe la primera vez, no vuelve a escribir 10 minutos después y sí 2 horas después; `delete` devuelve `true` y luego `find` vacío.
  Run: `backend/mvnw -q -f backend/pom.xml test -Dtest='V36MigrationTest,FeedStoreTest'` — Expected: FAIL.
- [ ] **Step 2: Implementar** la migración (comentario de cabecera citando la spec §3D) y `FeedStore` (`@Component`, JdbcClient; `replace` con `INSERT … ON CONFLICT (user_id) DO UPDATE`).
- [ ] **Step 3:** Run: `backend/mvnw -q -f backend/pom.xml test -Dtest='V36MigrationTest,FeedStoreTest,RlsInvariantTest,BackupFlowTest,V35MigrationTest'` — Expected: PASS.
- [ ] **Step 4: Commit** `feat(calendar): V36 calendar_feed con RLS forzada, fuera del respaldo`.

---

### Task 2: Gestionar el enlace (crear o rotar, consultar, desactivar)

**Files:**
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/calendar/internal/FeedService.java`, `backend/src/main/java/cloud/aulasvirtuales/lms/calendar/internal/FeedTokens.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/calendar/internal/web/CalendarFeedController.java`
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/calendar/internal/FeedTokensTest.java`, `backend/src/test/java/cloud/aulasvirtuales/lms/calendar/internal/web/CalendarFeedFlowTest.java`

**Interfaces:**
- Consumes: `FeedStore` (Task 1), `TenantLookup.require().primaryHostname()`, `EventAccess.currentUser()`.
- Produces:
  - `FeedTokens`: `static String newToken()` (32 bytes de `SecureRandom`, base64url sin relleno ⇒ 43 caracteres); `static String hash(String token)` (SHA-256 en hexadecimal, 64 caracteres); `static boolean wellFormed(String token)` (43 caracteres `[A-Za-z0-9_-]`).
  - `record FeedService.Created(String url, String webcalUrl, Instant createdAt)`; `record FeedService.Status(boolean active, Instant createdAt, Instant lastUsedAt)`.
  - `Created FeedService.create()` (rota si ya había uno), `Status FeedService.status()`, `void FeedService.revoke()` — siempre del usuario actual.
  - HTTP (`@PreAuthorize("hasRole('USER')")`, `Cache-Control: no-store`): `POST /api/tenant/calendar/feed` → 201 `Created` con `url = "https://" + host + "/api/public/calendar/feed/" + token + ".ics"` y `webcalUrl` igual con `webcal://`; `GET` → 200 `Status` (`active: false` y nulos si no hay); `DELETE` → 204 (idempotente).

- [ ] **Step 1: Pruebas que fallan** — `FeedTokensTest`: `newToken()` mide 43 y cumple `wellFormed`; dos llamadas difieren; `hash` es determinista, mide 64 y es hex; `wellFormed` rechaza 42/44 caracteres, `+`, `/`, `=` y espacios. `CalendarFeedFlowTest` (montaje como `AttendanceFlowTest`): `POST` ⇒ 201, `url` empieza por `https://<host de la institución>/api/public/calendar/feed/` y acaba en `.ics`, `webcalUrl` empieza por `webcal://`; `GET` ⇒ `active: true`, `createdAt` presente y **el cuerpo no contiene el token**; en la base (superusuario) `token_hash` es el SHA-256 del token y el token no aparece en ninguna columna; un segundo `POST` cambia el hash (rotación, Review Focus 2); `DELETE` ⇒ 204 y `GET` ⇒ `active: false`; un segundo `DELETE` ⇒ 204; sin sesión ⇒ 401.
  Run: `backend/mvnw -q -f backend/pom.xml test -Dtest='FeedTokensTest,CalendarFeedFlowTest'` — Expected: FAIL.
- [ ] **Step 2: Implementar** `FeedTokens`, `FeedService` (`@Transactional`) y el controlador.
- [ ] **Step 3:** Run el mismo comando — Expected: PASS.
- [ ] **Step 4: Commit** `feat(calendar): crear, rotar, consultar y desactivar el enlace de suscripción`.

---

### Task 3: El feed público

**Files:**
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/calendar/internal/IcsWriter.java` (`writeFeed`)
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/calendar/internal/CalendarQueryService.java` (`feedRows`)
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/calendar/internal/FeedService.java` (`render`)
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/calendar/internal/web/PublicCalendarFeedController.java`
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/auth/internal/security/RateLimitFilter.java`, `RateLimitProperties.java` (R9)
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/calendar/internal/IcsWriterTest.java`, `backend/src/test/java/cloud/aulasvirtuales/lms/calendar/internal/web/PublicCalendarFeedFlowTest.java`

**Interfaces:**
- Consumes: `FeedStore.userByHash`, `FeedStore.touch`, `FeedTokens.wellFormed`/`hash` (Tasks 1–2); `EventAccess.viewer()`, `canSee(Row, Viewer)` / `visibleTo(Viewer)` y `EventStore.between` (3C); `UserAccounts.findById`; `TenantLookup.require()` (`name`, `primaryHostname`).
- Produces:
  - `static String IcsWriter.writeFeed(List<EventStore.Row> rows, String uidDomain, String calendarName, String timezone, Function<EventStore.Row, String> publicUrl)` — cabecera de `write` más `X-WR-CALNAME:<nombre escapado>`, un `VEVENT` por fila con el mismo formato que `write`, sin filas un calendario vacío (R10).
  - `List<EventStore.Row> CalendarQueryService.feedRows(Instant now)` — eventos visibles para el usuario actual en `[now − 30 d, now + 180 d)`, sin fechas límite, sin el tope de 92 días, como mucho 500 con la prioridad de R4, en orden cronológico; un `Viewer` y la memo de `visibleTo` como en `rows`.
  - `Optional<String> FeedService.render(String token)` — vacío si el token no es válido (R7), no existe o el usuario no está `ACTIVE` (R5); si existe, ejecuta `feedRows` con un `AuthenticatedPrincipal(userId, tenantId, USER, locale)` en el `SecurityContextHolder` solo durante la llamada (restaurando el anterior en `finally`), `@Transactional(readOnly = true)` para la lectura, y después `touch`.
  - HTTP: `GET /api/public/calendar/feed/{file}` → 200 `text/calendar;charset=utf-8` con `Cache-Control: private, max-age=900`, o 404 (`NOT_FOUND`) sin distinguir el motivo. El token no se escribe en ningún log ni mensaje de error.

- [ ] **Step 1: Pruebas que fallan**
  - `IcsWriterTest`: `writeFeed` con dos filas lleva `X-WR-CALNAME:` con el nombre escapado (coma y punto y coma) y dos `BEGIN:VEVENT` con `UID` y `SEQUENCE`; sin filas no tiene `BEGIN:VEVENT` y sí `END:VCALENDAR`.
  - `PublicCalendarFeedFlowTest` (`@MockitoBean CalendarClock` fijo; curso con profesor, alumna y alumno; cohorte con la alumna, como `CohortAudienceFlowTest`; el token se obtiene con `POST /api/tenant/calendar/feed` y la ruta con su `url`):
    - `feedHasWhatTheUserSees`: la alumna ve el evento del curso, el de institución y el de su cohorte; el alumno no ve el de la cohorte; ninguno trae entregas (`ASSIGNMENT`), `Content-Type` `text/calendar`, `Cache-Control` `private, max-age=900`, sin `Set-Cookie` (Review Focus 5).
    - `windowIsThirtyDaysBackAndOneEightyAhead`: eventos a −31 d, −29 d, +179 d y +181 d ⇒ solo los de −29 y +179.
    - `atMostFiveHundredPreferringUpcoming` (R4): 30 pasados y 480 futuros ⇒ 500 `VEVENT`, los 480 futuros incluidos.
    - `rotatedRevokedSuspendedAndForeignTokensAre404`: tras rotar, el viejo 404 y el nuevo 200; tras `DELETE`, 404; con la cuenta suspendida (`PATCH` de administración del usuario), 404; el mismo token pedido en el host de otra institución, 404 (Review Focus 1–2).
    - `membershipChangesShowOnNextRefresh`: quitar a la alumna de la cohorte ⇒ el siguiente GET ya no trae ese evento (Review Focus 3).
    - `malformedTokensAre404`: sin `.ics`, 42 caracteres, con `+`, en mayúsculas cambiadas ⇒ 404 (Review Focus 4).
    - `rateLimitedPerIp`: con `app.rate-limit.calendar-feed-per-minute=3` en la prueba (`@TestPropertySource`), la cuarta petición da 429.
    - `lastUsedAtIsTouched`: tras un GET, `GET /api/tenant/calendar/feed` muestra `lastUsedAt`.
    - `tokenNeverLogged` (Review Focus 5): con `@ExtendWith(OutputCaptureExtension.class)`, un GET válido, uno con token rotado (404) y uno deformado no dejan el token en la salida capturada.
  - Para suspender la cuenta, usar el mismo endpoint de administración de usuarios que ya usan las pruebas de identidad (buscar `SUSPENDED` en `backend/src/test/java/cloud/aulasvirtuales/lms/identity`).
  Run: `backend/mvnw -q -f backend/pom.xml test -Dtest='IcsWriterTest,PublicCalendarFeedFlowTest'` — Expected: FAIL.
- [ ] **Step 2: Implementar** lo de Interfaces y R9 (`RateLimitProperties.calendarFeedPerMinute` con `@DefaultValue("60")`; en `RateLimitFilter.routeKey`, un GET con prefijo `/api/public/calendar/feed/` usa la clave `"GET /api/public/calendar/feed/*"`).
- [ ] **Step 3:** Run: `backend/mvnw -q -f backend/pom.xml test` (suite completa) — Expected: PASS salvo los intermitentes conocidos (LedgerServiceTest, MemberLifecycleTest.aRefund…, MailDispatcherTest.closeWaits…, BillingReconcilerTest), reejecutados solos si fallan.
- [ ] **Step 4: Commit** `feat(calendar): feed público del calendario por token, como ese usuario y con límite por IP`.

---

### Task 4: El feed en el host de la institución (Worker)

**Files:**
- Create: `frontend/src/app/api/public/calendar/feed/[file]/route.ts`
- Test: `frontend/src/app/api/public/calendar/feed/[file]/route.test.ts`

**Interfaces:**
- Consumes: el helper `buildUpstreamRequest` y `hostOf` que usa `frontend/src/app/bff/[...path]/route.ts` (léelo), con `API_BASE_URL`, `BFF_PROXY_TOKEN` y `CLIENT_IP_HEADER`.
- Produces: `GET /api/public/calendar/feed/{file}` en el Worker → reenvía a `${API_BASE_URL}/api/public/calendar/feed/{file}` con el host y el token de proxy, **sin** reenviar cookies ni cabecera `Authorization` (aunque el navegador tenga sesión); devuelve el estado, el cuerpo, `Content-Type` y `Cache-Control` del backend y nada más (en particular, ninguna `Set-Cookie`); si el backend no responde, 502. No registra la URL.

- [ ] **Step 1: Pruebas que fallan** (`fetch` simulado): reenvía a la URL del backend con el `file` codificado y el host original; no lleva `cookie` ni `authorization` aunque la petición entrante los tenga; copia `200`, `text/calendar` y `private, max-age=900`; copia un 404; no copia una `set-cookie` del backend; error de red ⇒ 502.
  Run (Node 24, desde `frontend/`): `pnpm exec vitest run "src/app/api/public/calendar/feed/[file]/route.test.ts"` — Expected: FAIL.
- [ ] **Step 2: Implementar** la ruta (`export const dynamic = 'force-dynamic'`; solo `GET`). `src/proxy.ts` ya deja pasar `/api/`.
- [ ] **Step 3:** `pnpm exec vitest run && pnpm exec tsc --noEmit && pnpm lint` — Expected: verde.
- [ ] **Step 4: Commit** `feat(calendar): el feed del calendario se sirve desde el host de la institución`.

---

### Task 5: «Suscribirse» en `/calendar`

**Files:**
- Modify: `frontend/src/lib/calendar/types.ts`, `api.ts`, `api.test.ts`, `hooks.ts`
- Create: `frontend/src/app/tenant/(app)/calendar/subscribe-dialog.tsx`, `subscribe-dialog.test.tsx`
- Modify: `frontend/src/app/tenant/(app)/calendar/calendar-view.tsx` (botón y `React.lazy` del diálogo), `calendar-view.test.tsx`
- Modify: `frontend/messages/es.json`, `en.json` (`calendar.feed`)

**Interfaces:**
- Consumes: la API de la Task 2.
- Produces: `interface FeedStatus { active: boolean; createdAt: string | null; lastUsedAt: string | null }`, `interface FeedCreated { url: string; webcalUrl: string; createdAt: string }`; `calendarApi.feedStatus()`, `calendarApi.createFeed()`, `calendarApi.revokeFeed()`; `useFeedStatus(enabled: boolean)` (clave `calendarKey('feed')`), `useCreateFeed()`, `useRevokeFeed()`; `SubscribeDialog({ onClose })`; claves `calendar.feed.*`:
  - `subscribe` «Suscribirse» / «Subscribe»; `title` «Suscribirse al calendario» / «Subscribe to the calendar»
  - `intro` «Pega este enlace una vez en tu calendario y los eventos se actualizarán solos.» / «Paste this link once in your calendar app and events will update on their own.»
  - `warning` «Quien tenga este enlace ve tus eventos. No lo compartas; si se filtra, genera uno nuevo.» / «Anyone with this link sees your events. Don't share it; if it leaks, generate a new one.»
  - `create` «Crear enlace» / «Create link»; `copy` «Copiar» / «Copy»; `copied` «Enlace copiado» / «Link copied»; `openWebcal` «Abrir en mi calendario» / «Open in my calendar»
  - `onlyOnce` «Copia el enlace ahora: por seguridad no se vuelve a mostrar.» / «Copy the link now: for security it won't be shown again.»
  - `active` «Tienes un enlace activo desde {date}.» / «You have an active link since {date}.»; `lastUsed` «Último uso: {date}.» / «Last used: {date}.»
  - `rotate` «Generar un enlace nuevo» / «Generate a new link»; `rotateConfirm` «El enlace anterior dejará de funcionar en los calendarios donde lo pegaste.» / «The previous link will stop working in the calendars where you pasted it.»
  - `revoke` «Desactivar» / «Turn off»; `revokeConfirm` «Los calendarios donde lo pegaste dejarán de recibir eventos.» / «Calendars where you pasted it will stop receiving events.»
  - `howGoogle` «Google Calendar: Otros calendarios → Desde URL, pega el enlace.» / «Google Calendar: Other calendars → From URL, paste the link.»; `howOutlook` «Outlook: Agregar calendario → Suscribirse desde la web.» / «Outlook: Add calendar → Subscribe from web.»; `howApple` «Apple Calendar: Archivo → Nueva suscripción a calendario.» / «Apple Calendar: File → New Calendar Subscription.»
  - `delay` «Cada aplicación refresca a su ritmo: un cambio puede tardar unas horas en verse.» / «Each app refreshes at its own pace: a change may take a few hours to show.»
  - `error` «No se pudo completar. Inténtalo de nuevo.» / «Couldn't complete that. Please try again.»

- [ ] **Step 1: Pruebas que fallan** (`fetch` simulado como en `event-dialog.test.tsx`):
  - `api.test.ts`: `createFeed` hace `POST /bff/tenant/calendar/feed`, `feedStatus` `GET` y `revokeFeed` `DELETE` de la misma ruta.
  - `subscribe-dialog.test.tsx`: sin enlace activo muestra `intro`, `warning` y «Crear enlace»; al crear muestra la URL en un campo de solo lectura, `onlyOnce`, «Copiar» (llama a `navigator.clipboard.writeText` con la URL y muestra «Enlace copiado») y «Abrir en mi calendario» con `href` = `webcalUrl`; con enlace activo muestra `active` con la fecha y no la URL; «Generar un enlace nuevo» pide confirmar con `rotateConfirm` y hace `POST`; «Desactivar» confirma con `revokeConfirm` y hace `DELETE`; las tres instrucciones y `delay` se ven; un error del servidor muestra `error`; axe sin violaciones.
  - `calendar-view.test.tsx`: el botón «Suscribirse» existe y al pulsarlo se carga el diálogo (no antes: no hay petición a `/calendar/feed` hasta el clic).
  Run: `pnpm exec vitest run src/lib/calendar/api.test.ts "src/app/tenant/(app)/calendar"` — Expected: FAIL.
- [ ] **Step 2: Implementar.** El diálogo con los componentes de `@/components/ui` (`Dialog`, `AlertDialog` para las confirmaciones, `Button`, `Input` de solo lectura); al cerrarlo se olvida la URL creada.
- [ ] **Step 3:** `pnpm exec vitest run && pnpm exec tsc --noEmit && pnpm lint && pnpm build` — Expected: verde y «✔ Presupuesto OK» (la ruta `/tenant/calendar` y `/tenant/courses/[id]` ≤ su límite; el diálogo es diferido).
- [ ] **Step 4: Commit** `feat(calendar): «Suscribirse» en /calendar con el enlace, rotación y desactivación`.

---

### Task 6: Documentación — ADR-0080, despliegue §32 y memoria

**Files:**
- Create: `memory/decisions/0080-calendario-fase-3d-suscripcion.md`
- Modify: `memory/decisions/README.md`, `memory/00-index.md`, `memory/context/estado-actual.md`, `memory/knowledge/aprendizajes.md`, `memory/tasks/backlog.md`, `docs/deploy.md` (§32)

- [ ] **Step 1: ADR-0080** (properties `tipo: adr`, `estado: aceptada`, `fecha`, `tags`; estructura de ADR-0079; wikilinks a 0072, 0074, 0075, 0076, 0079): V36 y por qué el token no entra en el respaldo; hash SHA-256; resolución por el host y RLS; el principal temporal de solo lectura; el proxy anónimo del Worker; R1–R11 con su coste; el riesgo de la spec (el enlace es un secreto en una URL) y lo pendiente de R3; cifras de pruebas y presupuesto.
- [ ] **Step 2: §32** con la estructura de §31: cabecera «sin fusionar ni desplegar» (Flyway 35 → 36); 32.1 respaldo `pre-v36-<fecha>.dump` y ensayo en `aulas_v36test` comprobando con el rol dueño la tabla, RLS forzada y política, PK, únicos, CHECK de 64 caracteres, FK en cascada y que el recuento de `event` no cambia; 32.2 backend primero y Workers después (comandos de §28.1) — el feed solo funciona con los dos desplegados; 32.3 humo (crear el enlace, abrirlo con `curl` y ver `text/calendar` y `private, max-age=900`, rotarlo y ver 404 en el viejo, desactivarlo y ver 404, pegarlo en Google Calendar de prueba); 32.4 reversión (solo código: Workers primero; esquema solo si `calendar_feed` está vacía, con la guarda `DO $$ … RAISE EXCEPTION` y `DELETE FROM flyway_schema_history WHERE version = '36'`).
- [ ] **Step 3: Memoria** como en 3C (estado-actual con `actualizado`, índice, aprendizajes, backlog con R3 y los menores que dejen las revisiones; marcar `[x]` el feed de la fase 3 y cerrar la fase 3 en el índice).
- [ ] **Step 4: Commit** `docs(calendar): fase 3D (suscripción al calendario), ADR-0080 y despliegue §32`.
