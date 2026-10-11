# Notificaciones (campana y correo inmediato) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Un módulo `notification` con el que los demás módulos avisan a usuarios, y que da al usuario campana, lista, preferencias por tipo y por curso, y correo inmediato.

**Architecture:** El aviso es una fila en BD escrita en la transacción del productor (`Notifications.publish`); el correo es una entrega derivada, asíncrona y sin garantías que sale después del commit por el módulo `mail`. Los tipos de aviso los registran los módulos productores (`NotificationTypes`). Interfaz: campana con sondeo de 60 s, lista y preferencias.

**Tech Stack:** Spring Boot 4 / Java 21 / Spring Modulith, `JdbcClient` (patrón de `AiUsageQueries`), Flyway, Testcontainers; Next.js 16, React Hook Form no necesario, Vitest.

**Spec:** `docs/superpowers/specs/2026-10-11-notificaciones-diseno.md` (aprobada). Rama `feature/notificaciones`, base `3b123dc`.

## Global Constraints

- Migración `V17__notifications.sql` aditiva; tablas `notification` y `notification_preference` con `tenant_id`, RLS **forzada**, política `tenant_isolation`; ambas en `RlsInvariantTest.EXPECTED` y en la lista de excluidas de `BackupFlowTest`.
- Modos: `ALL` (campana + correo), `IN_APP` (campana), `NONE`. Precedencia: **obligatorio > curso > tipo > modo por defecto del tipo**. Un tipo obligatorio no puede tener `NONE` por defecto. Sin combinaciones tipo+curso.
- `NotificationType.code` cumple `^[a-z][a-z0-9_.-]{0,63}$`; código duplicado = fallo de arranque. Tipo del módulo: `system.test` (obligatorio, modo `ALL`), no se lista en las preferencias.
- `link`: nulo, o empieza por `/`, no empieza por `//`, ≤ 512 caracteres (en la aplicación **y** por `CHECK`). `params`: ≤ 5 elementos, ≤ 200 caracteres cada uno, texto plano.
- `email_requested_at` se marca al crear la fila solo para modo `ALL` dentro del tope `app.notifications.max-email-per-publish` (1500, en el orden recibido); el resto recibe campana sin correo y un `WARN` con las cifras.
- `app.notifications.*`: `retention` 90 días, `max-email-per-publish` 1500, `default-page-size` 20, `max-page-size` 50, `unread-cap` 100, `cleanup-delay` 24 h. Sondeo de la campana: 60 s, pausado con la pestaña oculta.
- API bajo `/api/tenant/notifications`, solo usuarios de institución, todo filtrado por el usuario de la sesión; el aviso ajeno responde 404; `POST /test` exige la capability `tenant:settings:manage` (`@perm.has`).
- Sin cola duradera ni reintentos: un correo que falla se registra con el destinatario enmascarado (`MaskedAddress`) (ver §13 a de la spec) y no afecta a nadie. Nunca se registran cuerpos ni parámetros.
- Límites Modulith: API pública en `cloud.aulasvirtuales.lms.notification`, el resto en `internal`/`internal.web`; `ModularityTest` en verde. Textos de UI en `messages/es.json` y `en.json`; textos de avisos en `messages.properties` y `messages_en.properties` (claves `notification.<código>.title|body|email.subject|email.body|pref.label|pref.description`, `notification.email.footer`, `notification.unknown.title|body`).
- Ejecución: Docker necesario para tests de integración (`docker ps`; si falla, `sudo dockerd > /tmp/claude-0/dockerd.log 2>&1 &`). Backend: `cd backend && ./mvnw -q test -Dtest=<Clase>`. Frontend con Node 22: `npm_config_engine_strict=false pnpm i --frozen-lockfile` una vez; luego `npx vitest run <ruta>`, `npx tsc --noEmit`, `npx eslint .` desde `frontend/`. Commits con las líneas de atribución exigidas por la sesión; **no hacer push** (lo hace el controlador).

## Review Focus

1. Destinatarios con duplicados, el propio actor y usuarios no activos: no reciben fila ni correo; publicar dos veces seguidas no choca con ninguna restricción (Task 5).
2. El usuario cambia su idioma entre recibir y leer un aviso: la lista lo muestra en el idioma nuevo (Task 6).
3. `cursor` manipulado o basura, y `limit` 0, negativo o enorme: respuesta 4xx clara (cursor) o valor acotado (límite), nunca 500 (Tasks 3 y 6).
4. `EmailSender` lanza en cada envío (proveedor incompleto): las filas quedan guardadas, el productor no se entera y los demás destinatarios se procesan (Task 5).
5. Dos `PUT` simultáneos de la misma preferencia: sin error 500 por restricción única (Task 3, `INSERT … ON CONFLICT`).

---

### Task 1: Migración e invariantes

**Files:**
- Create: `backend/src/main/resources/db/migration/V17__notifications.sql`
- Modify: `backend/src/test/java/cloud/aulasvirtuales/lms/RlsInvariantTest.java` (EXPECTED), `backend/src/test/java/cloud/aulasvirtuales/lms/backup/internal/BackupFlowTest.java` (~l.443, conjunto `excluded`: añadir `notification`, `notification_preference` con comentario «efímeras / ajustes de usuario: no se respaldan»)
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/notification/V17MigrationTest.java` (mismo estilo que `ai/V16MigrationTest`)

**Interfaces:**
- Produces: tablas según spec §3 (columnas, `CHECK`, índices, únicos parciales, cascadas). `notification(id, tenant_id, user_id, type, course_id, actor_id, params jsonb, link, created_at, read_at, email_requested_at)`; `notification_preference(id, tenant_id, user_id, type, course_id, mode, updated_at)`.

- [ ] **Step 1: Test que falla** — `V17MigrationTest`: las dos tablas tienen RLS forzada; insertar un aviso con `link='//evil.test'` o `'http://x'` o de 513 caracteres viola el `CHECK`; `params` que no es array o tiene 6 elementos viola el `CHECK`; una preferencia con `type` y `course_id` a la vez, o con ninguno, viola el `CHECK`; `mode='MAYBE'` viola el `CHECK`; dos preferencias iguales `(user_id, type)` o `(user_id, course_id)` violan el único parcial; borrar el usuario borra sus avisos y preferencias; borrar el curso borra los avisos del curso y sus preferencias; `actor_id` se pone a nulo al borrar al actor; existen los cuatro índices de `notification`.
- [ ] **Step 2:** `./mvnw -q test -Dtest=V17MigrationTest` → FAIL (tablas inexistentes).
- [ ] **Step 3:** Escribir `V17__notifications.sql` con el patrón de RLS de `V9` (`ENABLE` + `FORCE` + política `tenant_isolation`) y los índices de spec §3 (`(user_id, created_at DESC, id DESC)`, parcial `(user_id, created_at DESC) WHERE read_at IS NULL`, `(created_at)`, `(course_id) WHERE course_id IS NOT NULL`); actualizar `RlsInvariantTest.EXPECTED` y `BackupFlowTest.excluded`.
- [ ] **Step 4:** `./mvnw -q test -Dtest='V17MigrationTest,RlsInvariantTest,BackupFlowTest'` → PASS.
- [ ] **Step 5: Commit** `feat(notificaciones): migración V17 con avisos y preferencias`.

### Task 2: API pública, registro de tipos, resolución de modo y propiedades

**Files:**
- Create en `backend/src/main/java/cloud/aulasvirtuales/lms/notification/`: `NotificationMode.java`, `NotificationType.java`, `NotificationTypes.java`, `NotificationRequest.java`, `Notifications.java`; en `.../notification/internal/`: `NotificationTypeRegistry.java`, `SystemNotificationTypes.java`, `ModeResolver.java`, `NotificationProperties.java`
- Modify: `backend/src/main/resources/application.yml` (bloque `app.notifications` con los valores de Global Constraints; `cleanup-delay: PT24H`, `cleanup-initial-delay: PT10M`)
- Test (en `src/test/.../notification/` y `/internal/`): `NotificationTypeTest`, `NotificationRequestTest`, `NotificationTypeRegistryTest`, `ModeResolverTest`, `NotificationPropertiesTest`

**Interfaces:**
- Produces:
  - `enum NotificationMode { ALL, IN_APP, NONE }`
  - `record NotificationType(String code, NotificationMode defaultMode, boolean mandatory)` (validación en el constructor compacto)
  - `interface NotificationTypes { List<NotificationType> types(); }`
  - `record NotificationRequest(String type, Collection<UUID> recipients, UUID actorId, UUID courseId, List<String> params, String link)` (validación de tipo no vacío, recipients no nulo, params y link según Global Constraints; `IllegalArgumentException`)
  - `interface Notifications { void publish(NotificationRequest request); }`
  - `@Component NotificationTypeRegistry(List<NotificationTypes> providers)` con `Optional<NotificationType> find(String code)`, `NotificationType require(String code)` (`IllegalArgumentException` si no existe), `List<NotificationType> all()` ordenada por código
  - `@Component SystemNotificationTypes implements NotificationTypes` → `system.test` (`ALL`, obligatorio)
  - `final class ModeResolver { static NotificationMode resolve(NotificationType type, NotificationMode coursePref, NotificationMode typePref) }` (preferencias nulas = sin excepción)
  - `@ConfigurationProperties("app.notifications") record NotificationProperties(Duration retention, int maxEmailPerPublish, int defaultPageSize, int maxPageSize, int unreadCap, Duration cleanupDelay, Duration cleanupInitialDelay)` con `@DefaultValue` y validación ≥ 1 / > 0

- [ ] **Step 1: Tests que fallan.** `NotificationTypeTest`: código `Forum.Reply` o vacío o de 65 caracteres → `IllegalArgumentException`; obligatorio con `NONE` por defecto → ídem; `forum.reply` válido. `NotificationRequestTest`: `link` `//x`, `http://x`, `x`, 513 caracteres → error; `/courses/1` y `null` válidos; 6 params o uno de 201 caracteres → error; recipients vacío válido. `NotificationTypeRegistryTest`: dos proveedores con el mismo código → excepción al construir; `require("nope")` → `IllegalArgumentException`; `all()` incluye `system.test` y está ordenada. `ModeResolverTest` (tabla): obligatorio ignora `NONE` de curso y de tipo; curso `NONE` gana a tipo `ALL`; sin curso, tipo `IN_APP` gana al por defecto `ALL`; sin preferencias, por defecto. `NotificationPropertiesTest` (con `Binder`, como `MailPropertiesTest`): defaults 90 días / 1500 / 20 / 50 / 100 / PT24H; valores ≤ 0 → error.
- [ ] **Step 2:** `./mvnw -q test -Dtest='NotificationTypeTest,NotificationRequestTest,NotificationTypeRegistryTest,ModeResolverTest,NotificationPropertiesTest'` → FAIL.
- [ ] **Step 3:** Implementar las clases con las firmas de Interfaces y el YAML (`app.notifications`).
- [ ] **Step 4:** Misma orden + `ModularityTest` → PASS.
- [ ] **Step 5: Commit** `feat(notificaciones): API pública, registro de tipos y resolución de modo`.

### Task 3: Persistencia (almacenes) y cursor

**Files:**
- Create: `.../notification/internal/Cursor.java`, `NotificationStore.java`, `PreferenceStore.java`
- Test: `.../notification/internal/CursorTest.java`, `NotificationStoreTest.java`, `PreferenceStoreTest.java` (los de almacén extienden `AbstractIntegrationTest`; usan `TestFixtures.provision` y ejecutan como tenant con `TenantContext.runAs`)

**Interfaces:**
- Consumes: `NotificationMode` (Task 2).
- Produces:
  - `record Cursor(Instant createdAt, UUID id)` con `String encode()` (base64url opaco) y `static Cursor decode(String)` que lanza `DomainException(ErrorCode.VALIDATION)` ante cualquier basura.
  - `@Component NotificationStore(JdbcClient)`: `record NewRow(UUID id, UUID userId, String type, UUID courseId, UUID actorId, List<String> params, String link, boolean emailRequested)`; `record Row(UUID id, String type, UUID courseId, UUID actorId, List<String> params, String link, Instant createdAt, Instant readAt)`; `void insertAll(List<NewRow> rows)` (lote; `tenant_id` de `TenantContext.require()`; `email_requested_at = now()` si `emailRequested`); `List<Row> list(UUID userId, int limit, Cursor after, boolean unreadOnly)` (orden `created_at DESC, id DESC`, keyset estricto); `int unreadCount(UUID userId, int cap)` (cuenta como máximo `cap`); `boolean markRead(UUID userId, UUID id)` (true si el aviso es del usuario, aunque ya estuviera leído); `int markAllRead(UUID userId)`; `int deleteOlderThan(Instant cutoff)`.
  - `@Component PreferenceStore(JdbcClient)`: `record Pref(UUID userId, String type, UUID courseId, NotificationMode mode)`; `List<Pref> find(Collection<UUID> userIds, String type, UUID courseId)` (las del tipo y las del curso, una consulta); `void setType(UUID userId, String type, NotificationMode mode)` y `void setCourse(UUID userId, UUID courseId, NotificationMode mode)` con `INSERT … ON CONFLICT … DO UPDATE`; `void clearType(UUID, String)`, `void clearCourse(UUID, UUID)`; `List<Pref> listForUser(UUID userId)`.

- [ ] **Step 1: Tests que fallan.** `CursorTest`: ida y vuelta conserva instante (microsegundos) e id; `decode("basura")`, `""`, base64 válido con contenido no válido → `DomainException`. `NotificationStoreTest`: `insertAll` de 3 filas y `list` devuelve el orden `created_at DESC, id DESC` incluso con **mismo `created_at`** (paginar de a 1 recorre las 3 sin repetir ni saltar); `unreadOnly` filtra; `unreadCount(user, 2)` con 5 no leídos devuelve 2; `markRead` de un aviso ajeno devuelve false y no cambia nada; `markAllRead` solo toca los del usuario; `emailRequested=true` deja `email_requested_at` no nulo y `false` lo deja nulo; `deleteOlderThan` borra solo los anteriores; **aislamiento**: un aviso de la institución B no aparece al ejecutar como A (RLS). `PreferenceStoreTest`: `setType` dos veces (y desde dos hilos a la vez, **Review Focus 5**) deja una fila y no lanza; `find` devuelve las del tipo y las del curso de varios usuarios; `clearType` borra; `listForUser` las devuelve todas.
- [ ] **Step 2:** `./mvnw -q test -Dtest='CursorTest,NotificationStoreTest,PreferenceStoreTest'` → FAIL.
- [ ] **Step 3:** Implementar con `JdbcClient` (patrón de `AiUsageQueries`); `params` se guarda como `jsonb` (serializar con el `ObjectMapper` del proyecto, Jackson 3).
- [ ] **Step 4:** Misma orden → PASS.
- [ ] **Step 5: Commit** `feat(notificaciones): almacenes de avisos y preferencias y cursor de paginación`.

### Task 4: Composición del correo

**Files:**
- Create: `.../notification/internal/NotificationEmailComposer.java`
- Modify: `backend/src/main/resources/messages.properties`, `messages_en.properties` (`notification.email.footer`, y las claves de `system.test`: `title`, `body`, `email.subject`, `email.body`, `pref.label`, `pref.description`)
- Test: `.../notification/internal/NotificationEmailComposerTest.java`

**Interfaces:**
- Consumes: `NotificationType` (Task 2), `shared.i18n.Messages` (`get(Locale, String, Object...)`), `identity.UserAccount` (`locale()`), `tenancy.TenantInfo` (`primaryHostname()`).
- Produces: `@Component NotificationEmailComposer(Messages messages)` con `record Composed(String subject, String body)` y `Composed compose(NotificationType type, List<String> params, String link, UserAccount recipient, TenantInfo tenant)`: asunto = `notification.<código>.email.subject`, cuerpo = `notification.<código>.email.body` con los parámetros posicionales + (si hay `link`) una línea con `https://<primaryHostname><link>` + el pie `notification.email.footer` con `https://<primaryHostname>/profile/notifications`. Texto plano; idioma = `recipient.locale()`.

- [ ] **Step 1: Test que falla** — para `system.test`: destinatario `es` → asunto y cuerpo en español, con enlace absoluto `https://aula.example.test/courses/1` y pie con `https://aula.example.test/profile/notifications`; destinatario `en` → en inglés; `link` nulo → sin línea de enlace; parámetros con `{`, `'` o saltos de línea no rompen el formato ni alteran las demás líneas del cuerpo (se insertan como valores, no como plantilla).
- [ ] **Step 2:** `./mvnw -q test -Dtest=NotificationEmailComposerTest` → FAIL.
- [ ] **Step 3:** Implementar y añadir las claves `es`/`en`.
- [ ] **Step 4:** Misma orden → PASS.
- [ ] **Step 5: Commit** `feat(notificaciones): composición del correo por idioma del destinatario`.

### Task 5: Servicio `publish`

**Files:**
- Create: `.../notification/internal/NotificationService.java` (`@Service`, implementa `Notifications`)
- Test: `.../notification/internal/NotificationServiceTest.java` (integración); `backend/src/test/java/cloud/aulasvirtuales/lms/support/TestNotificationTypes.java` (`@Component implements NotificationTypes` con `test.all` (`ALL`), `test.bell` (`IN_APP`), `test.must` (`ALL`, obligatorio). Los tipos `test.*` **no tienen textos**: `Messages` devuelve la propia clave cuando falta (no lanza), y no se debe crear un `messages.properties` de test porque taparía el de producción. Las aserciones de idioma y enlace usan `system.test`, que sí tiene textos)

**Interfaces:**
- Consumes: `NotificationTypeRegistry`, `ModeResolver`, `NotificationStore`, `PreferenceStore`, `NotificationEmailComposer`, `NotificationProperties`, `UserAccounts.findAllById`, `TenantLookup.require()`, `EmailSender`, `MaskedAddress`.
- Produces: `Notifications.publish(NotificationRequest)` con el flujo de spec §5: valida (`NotificationTypeRegistry.require`), quita actor y duplicados, descarta no `ACTIVE`, resuelve modos con **una** consulta de preferencias, inserta en lote (`emailRequested` solo `ALL` dentro del tope, en el orden recibido; `WARN` con cifras si se supera), y registra una `TransactionSynchronization.afterCommit` que compone y entrega a `EmailSender` cada correo capturando excepciones por destinatario. Sin transacción activa, abre la suya (`@Transactional`) y envía al terminar.

- [ ] **Step 1: Tests que fallan** (usar `RecordingEmailSender` de `support`; crear usuarios con `TenantApi.createUser`; ejecutar como tenant):
  - fila por destinatario válido; **Review Focus 1:** con destinatarios `[a, a, actor, inactivo, b]` solo `a` y `b` reciben fila, sin duplicado, y publicar dos veces seguidas crea 2 filas por usuario sin error;
  - la fila se **revierte** si la transacción del llamador revierte, y entonces no sale ningún correo;
  - `test.all` → fila con `email_requested_at` y un correo al destinatario; **el idioma y el enlace absoluto se comprueban con `system.test`** (usuarios `es` y `en`, correo en su idioma con `https://<host>/…`); `test.bell` → fila sin correo; preferencia de tipo `NONE` → sin fila; preferencia de curso `NONE` gana a tipo `ALL`; `test.must` ignora ambas;
  - **tope:** con `max-email-per-publish=2` y 5 destinatarios `ALL`: 5 filas, 2 con `email_requested_at` y 2 correos (los dos primeros recibidos), y un `WARN`;
  - **Review Focus 4:** si `EmailSender` lanza en todos los envíos, las filas siguen guardadas, `publish` no lanza y el log del fallo lleva `a***@dominio` y no el correo completo ni parámetros;
  - tipo sin registrar, `link` inválido o 6 parámetros → `IllegalArgumentException`; lista vacía → no hace nada;
  - la consulta de preferencias es una sola (contar con 50 destinatarios).
- [ ] **Step 2:** `./mvnw -q test -Dtest=NotificationServiceTest` → FAIL.
- [ ] **Step 3:** Implementar `NotificationService`; el inserto y el marcado de `emailRequested` ocurren en la misma sentencia en lote que el alta.
- [ ] **Step 4:** `./mvnw -q test -Dtest='NotificationServiceTest,ModularityTest,PasswordResetFlowTest,RegistrationFlowTest'` → PASS.
- [ ] **Step 5: Commit** `feat(notificaciones): publicación de avisos con correo inmediato tras el commit`.

### Task 6: Lectura de avisos (HTTP)

**Files:**
- Create en `.../notification/internal/`: `NotificationRenderer.java`, `NotificationInbox.java`; en `.../internal/web/`: `NotificationDtos.java`, `NotificationController.java`
- Modify: `messages.properties`, `messages_en.properties` (`notification.unknown.title`, `notification.unknown.body`)
- Test: `.../internal/NotificationRendererTest.java`, `.../internal/web/NotificationControllerTest.java`

**Interfaces:**
- Consumes: `NotificationStore`, `NotificationTypeRegistry`, `Messages`, `NotificationProperties`, `Cursor`.
- Produces:
  - `@Component NotificationRenderer`: `Rendered render(String type, List<String> params, Locale locale)` con `record Rendered(String title, String body)`; tipo desconocido o clave ausente → textos `notification.unknown.*`.
  - `@Service NotificationInbox`: `NotificationPage page(UUID userId, Integer limit, String cursor, boolean unreadOnly, Locale locale)` (límite nulo = `default-page-size`, acotado a `[1, max-page-size]`; pide `limit+1` filas para saber si hay más), `int unreadCount(UUID userId)`, `void markRead(UUID userId, UUID id)` (404 si no es suyo; idempotente), `void markAllRead(UUID userId)`.
  - DTOs: `NotificationItem(UUID id, String type, String title, String body, String link, UUID courseId, Instant createdAt, boolean read)`, `NotificationPage(List<NotificationItem> items, String nextCursor)`, `UnreadCount(int count)`.
  - `@RestController @RequestMapping("/api/tenant/notifications")`: `GET /`, `GET /unread-count`, `POST /{id}/read`, `POST /read-all`; usuario = `AuthenticatedPrincipal.current().userId()`.

- [ ] **Step 1: Tests que fallan.** `NotificationRendererTest`: tipo de prueba en `es` y `en` → título/cuerpo con los parámetros; tipo desconocido → genérico, sin lanzar. `NotificationControllerTest`: sin token → 401; lista del usuario en orden descendente con `nextCursor` y segunda página sin solapar; `unread=true`; **Review Focus 2:** con un aviso `system.test`, un usuario con `locale=es` ve el título en español y, tras cambiar su idioma a `en` (`UserAccounts.update`) y pedir con la cabecera `Accept-Language: en`, el mismo aviso sale en inglés (los tipos `test.*` se muestran con su clave, sin textos); **Review Focus 3:** `cursor=zzz` → 422 (`VALIDATION`), `limit=0` y `limit=-5` → se acotan a 1 (200), `limit=100000` → se acota a 50 (200); `unread-count` con 120 no leídos → `100`; `POST /{id}/read` de un aviso propio → 204 e idempotente, de otro usuario o de otra institución → 404; `read-all` deja `unread-count` en 0 y no toca los de otro usuario; un `NotificationStore` con un tipo retirado se muestra con el texto genérico.
- [ ] **Step 2:** `./mvnw -q test -Dtest='NotificationRendererTest,NotificationControllerTest'` → FAIL.
- [ ] **Step 3:** Implementar; la locale de la petición sale de `LocaleContextHolder` como en `PasswordResetService`.
- [ ] **Step 4:** Misma orden → PASS.
- [ ] **Step 5: Commit** `feat(notificaciones): API de lectura de avisos y contador de no leídos`.

### Task 7: Preferencias, aviso de prueba y completitud de textos

**Files:**
- Create en `.../notification/internal/`: `NotificationPreferences.java`; en `.../internal/web/`: `PreferenceDtos.java`, `NotificationPreferencesController.java`, `NotificationTestController.java`
- Test: `.../internal/NotificationPreferencesTest.java`, `.../internal/web/NotificationPreferencesControllerTest.java`, `.../internal/NotificationMessagesCompletenessTest.java`

**Interfaces:**
- Consumes: `PreferenceStore`, `NotificationTypeRegistry`, `ModeResolver`, `Messages`, `catalog.Courses.find(UUID)`, `Notifications.publish`.
- Produces:
  - `@Service NotificationPreferences`: `PreferencesView get(UUID userId, Locale locale)`; `void setType(UUID userId, String code, NotificationMode modeOrNull)` (404 `DomainException` si el tipo no existe o es `system.*`; 422 si es obligatorio; `null` borra); `void setCourse(UUID userId, UUID courseId, NotificationMode modeOrNull)` (404 si `Courses.find` está vacío; `null` borra).
  - DTOs: `PreferenceType(String code, String label, String description, boolean mandatory, NotificationMode defaultMode, NotificationMode mode)`, `MutedCourse(UUID courseId, NotificationMode mode)`, `PreferencesView(List<PreferenceType> types, List<MutedCourse> courses)`, `ModeRequest(NotificationMode mode)`.
  - Rutas: `GET /api/tenant/notifications/preferences`, `PUT …/preferences/types/{code}`, `PUT …/preferences/courses/{courseId}`; `POST /api/tenant/notifications/test` con `@PreAuthorize("@perm.has('tenant:settings:manage')")` que publica `system.test` con el propio usuario como destinatario (y sin actor) y responde 204.
  - Las claves `pref.label`/`pref.description` de `system.test` ya existen (Task 4).

- [ ] **Step 1: Tests que fallan.** `NotificationPreferencesTest`: `get` lista los tipos registrados salvo `system.*`, con `mode` efectivo = el del usuario o el por defecto; `setType` sobre obligatorio → 422; sobre `system.test` → 404; sobre código inexistente → 404; `null` borra; `setCourse` con curso inexistente → 404 y con curso real crea la excepción. `NotificationPreferencesControllerTest`: 401 sin token; flujo `PUT` → `GET` refleja el cambio; `PUT` con `null` vuelve al valor por defecto; `PUT` simultáneo duplicado sin 500; `POST /test` con un usuario normal → 403, con el administrador → 204 y aparece un aviso `system.test` en su lista y un correo (`RecordingEmailSender`) en su idioma; el aviso de prueba llega aunque tenga silenciado el curso o el tipo (obligatorio). `NotificationMessagesCompletenessTest`: para **cada** tipo de `NotificationTypeRegistry.all()` salvo los de código `test.*` (que no tienen textos), incluido `system.test`, existen en `es` y en `en` todas las claves `title`, `body`, `email.subject`, `email.body`, `pref.label`, `pref.description` y las comunes (`notification.email.footer`, `notification.unknown.title|body`); la ausencia de una falla el test con el nombre de la clave.
- [ ] **Step 2:** `./mvnw -q test -Dtest='NotificationPreferencesTest,NotificationPreferencesControllerTest,NotificationMessagesCompletenessTest'` → FAIL.
- [ ] **Step 3:** Implementar.
- [ ] **Step 4:** Misma orden + `ModularityTest` → PASS.
- [ ] **Step 5: Commit** `feat(notificaciones): preferencias por tipo y por curso y aviso de prueba`.

### Task 8: Retención por institución

**Files:**
- Create: `.../notification/internal/NotificationJobs.java`, `NotificationScheduler.java`
- Test: `.../notification/internal/NotificationRetentionTest.java`

**Interfaces:**
- Consumes: `NotificationStore.deleteOlderThan`, `NotificationProperties`, `TenantLookup.activeTenantIds()`, `TenantContext.runAs`.
- Produces: `@Component NotificationJobs` con `int cleanup()` (borra los anteriores a `now - retention` de la institución actual); `@Component @ConditionalOnProperty(app.scheduling.enabled, matchIfMissing=true) NotificationScheduler` con `@Scheduled(fixedDelayString="${app.notifications.cleanup-delay:PT24H}", initialDelayString="${app.notifications.cleanup-initial-delay:PT10M}") void cleanup()` que recorre las instituciones activas capturando el fallo de cada una (patrón de `MaterialScheduler`).

- [ ] **Step 1: Test que falla** — con dos instituciones, cada una con un aviso de hace 100 días y otro de hace 1 día: `cleanup()` ejecutado como cada institución borra solo el viejo de **esa** institución; el programador, ejecutado fuera de contexto de tenant, limpia ambas (y una institución que lanza no impide limpiar la otra); los avisos recientes sobreviven; con `app.scheduling.enabled=false` el programador no existe como bean.
- [ ] **Step 2:** `./mvnw -q test -Dtest=NotificationRetentionTest` → FAIL.
- [ ] **Step 3:** Implementar.
- [ ] **Step 4:** Misma orden → PASS; luego `./mvnw -q test` completo → `BUILD SUCCESS` (anotar el total).
- [ ] **Step 5: Commit** `feat(notificaciones): retención de avisos por institución`.

### Task 9: Campana y hueco en la cabecera

**Files:**
- Create: `frontend/src/lib/notifications/constants.ts` (`POLL_MS = 60_000`, `PANEL_SIZE = 20`), `frontend/src/lib/notifications/use-unread-count.ts`, `frontend/src/components/notifications/notification-row.tsx`, `frontend/src/components/notifications/notification-bell.tsx`
- Modify: `frontend/src/components/app/app-shell.tsx` (nueva prop opcional `notifications?: ReactNode`, renderizada en `trailing` antes del `LocaleSwitcher`), `frontend/src/components/app/tenant-shell.tsx` (pasa `<NotificationBell />`; `platform-shell.tsx` no cambia), `frontend/src/lib/api/types.ts`, `frontend/messages/{es,en}.json` (bloque `notifications`)
- Test: `frontend/src/lib/notifications/use-unread-count.test.ts`, `frontend/src/components/notifications/notification-bell.test.tsx`

**Interfaces:**
- Consumes: `GET /bff/tenant/notifications/unread-count`, `GET /bff/tenant/notifications?limit=20`, `POST …/{id}/read`, `POST …/read-all` mediante `api` de `@/lib/api/client`; `useNavigate` de `@/lib/nav/use-navigate`; `Popover`, `IconButton`, `Badge` de `@/components/ui`.
- Produces: tipos `NotificationMode = 'ALL'|'IN_APP'|'NONE'`, `NotificationItem`, `NotificationPage` (espejo de los DTO); `useUnreadCount(): { count: number; refresh: () => void }`; `NotificationBell()`; `NotificationRow({ item, onActivate })` reutilizable por la lista de la Task 10.

- [ ] **Step 1: Tests que fallan.** `use-unread-count.test`: pide al montar y cada `POLL_MS` (temporizadores simulados); con `document.visibilityState='hidden'` no pide; al volver a `visible` y al evento `focus` pide una vez; un error de red no rompe el hook ni cambia el contador. `notification-bell.test`: botón con etiqueta accesible «Avisos, 3 sin leer» (y «Avisos» sin contador cuando 0); insignia «99+» con 100; al abrir carga los últimos 20 y muestra título, texto y hora; pulsar un aviso llama a `POST /{id}/read`, navega a su `link` y cierra el panel; un aviso sin `link` solo se marca; «Marcar todas como leídas» llama a `read-all` y deja el contador en 0; enlaces «Ver todos» (`/notifications`) y «Preferencias» (`/profile/notifications`); lista vacía muestra el estado vacío; `expectNoA11yViolations`; el shell de plataforma no renderiza campana.
- [ ] **Step 2:** `npx vitest run src/lib/notifications src/components/notifications` → FAIL.
- [ ] **Step 3:** Implementar; textos de interfaz en `es`/`en` con las mismas claves.
- [ ] **Step 4:** Misma orden + `src/components/app` → PASS; `npx tsc --noEmit` y `npx eslint .` limpios.
- [ ] **Step 5: Commit** `feat(notificaciones): campana de avisos en la cabecera`.

### Task 10: Lista completa y preferencias

**Files:**
- Create: `frontend/src/app/tenant/(app)/notifications/page.tsx`, `notifications-list.tsx` (+ carga diferida si lo exige el patrón del repo), `frontend/src/app/tenant/(app)/profile/notifications/page.tsx`, `preferences-form.tsx`
- Modify: `frontend/src/lib/api/types.ts` (`NotificationPrefType`, `NotificationPrefs`), `frontend/messages/{es,en}.json`, `frontend/src/app/tenant/(app)/profile/page.tsx` (enlace a las preferencias)
- Test: `notifications-list.test.tsx`, `preferences-form.test.tsx`

**Interfaces:**
- Consumes: `GET /bff/tenant/notifications?cursor=` (paginación), `GET|PUT /bff/tenant/notifications/preferences…`, `POST /bff/tenant/notifications/test`; `NotificationRow` (Task 9); `hasCapability(me, 'tenant:settings:manage')` (servidor) para el botón de prueba; la API de cursos que ya usa la portada para «Mis cursos» (localizarla en `src/app/tenant/(home)` o `(app)`) para resolver los nombres.
- Produces: `NotificationsList()` y `PreferencesForm({ initial, courses, canSendTest })`.

- [ ] **Step 1: Tests que fallan.** `notifications-list.test`: carga la primera página, «Cargar más» pide con `cursor=<nextCursor>` y añade sin duplicar, desaparece cuando `nextCursor` es nulo, pulsar marca y navega, estado vacío, `expectNoA11yViolations`. `preferences-form.test`: una fila por tipo con selector de tres modos y su modo efectivo; los obligatorios aparecen fijos como «Siempre» y deshabilitados; cambiar un selector llama a `PUT …/types/{code}` con `{ mode }` y, si falla, vuelve al valor anterior con un mensaje; elegir «Valor por defecto» envía `{ mode: null }`; sección de cursos con selector por curso (`PUT …/courses/{id}`) mostrando el nombre del curso; el botón «Enviar aviso de prueba» solo aparece con `canSendTest`, llama a `POST /test` y confirma con un aviso; `expectNoA11yViolations`; paridad de claves `es`/`en` del bloque `notifications`.
- [ ] **Step 2:** `npx vitest run "src/app/tenant/(app)/notifications" "src/app/tenant/(app)/profile"` → FAIL.
- [ ] **Step 3:** Implementar páginas en servidor (`requireSession` + `serverApi`) y los componentes cliente.
- [ ] **Step 4:** Misma orden → PASS; `npx tsc --noEmit`, `npx eslint .` y `npx vitest run` completo limpios; `npx next build && node scripts/check-bundle.mjs` (máximo ≤ 300 KB; anotar las nuevas rutas).
- [ ] **Step 5: Commit** `feat(notificaciones): lista de avisos y pantalla de preferencias`.

### Task 11: Despliegue, humo, memoria y cierre

**Files:**
- Modify: `docs/deploy.md` (nueva §14 «Notificaciones (módulo `notification`, V17)»), `memory/00-index.md`, `memory/context/estado-actual.md`, `memory/knowledge/aprendizajes.md`
- Create: `infra/smoke-notifications.sh` (esqueleto de `infra/smoke-mail.sh`: sin sesión, `GET /api/tenant/notifications/unread-count` y `/preferences` responden `401`; con `API` y `USER_TOKEN` opcional, `unread-count` devuelve `"count"` y `preferences` devuelve `"types"`; nunca imprime el token), `memory/decisions/0037-aviso-persistido-correo-derivado.md`, `memory/decisions/0038-sondeo-en-lugar-de-tiempo-real.md` (formato exacto de `0034-cache-de-ia-en-postgres.md`, fecha 2026-10-11, enlaces `[[ ]]`)

- [ ] **Step 1:** Escribir la §14 verificando cada dato en el código: qué hace, migración aditiva, propiedades `app.notifications.*` con sus variables por *relaxed binding*, cómo probar de punta a punta con el botón «Enviar aviso de prueba» (campana + correo por Brevo), límite de 1500 correos por llamada y su relación con la cola de 2000, retención de 90 días, preferencias fuera del respaldo, «sin productores hasta el foro».
- [ ] **Step 2:** Escribir `smoke-notifications.sh` (`bash -n` y bit de ejecución) y los dos ADR.
- [ ] **Step 3:** Actualizar `estado-actual` (campo `actualizado` y nuevo punto al inicio con rama `feature/notificaciones`, cifras reales de pruebas), el índice y 3–5 aprendizajes concretos de esta implementación.
- [ ] **Step 4: Verificación:** `bash -n infra/smoke-notifications.sh`; `./mvnw -q test -Dtest=ModularityTest,ContextLoadsTest`. (Las suites completas las ejecuta el controlador sobre el HEAD final.)
- [ ] **Step 5: Commit** `docs(notificaciones): despliegue, humo y memoria de las notificaciones`.
