# Frente B, entrega 4: carga masiva de usuarios por CSV — plan de implementación

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Un administrador sube un CSV con sus estudiantes y docentes; cada persona queda con su cuenta (sin contraseña, con enlace de bienvenida), su rol, su cohorte, sus cursos y su paralelo, con vista previa, trabajo en segundo plano, informe por fila y bienvenidas que nunca se pierden en silencio.

**Architecture:** Un módulo nuevo, `userimport`, orquesta la carga: analiza el CSV, valida filas con un solo validador (vista previa y carga), guarda el trabajo y sus filas, y un planificador lo procesa persona a persona en transacciones cortas, actuando como el administrador que lo lanzó. Lo que la carga necesita de otros módulos entra por puertas públicas nuevas y pequeñas: `identity` (alta sin contraseña), `billing` (cupos libres al momento), `auth` (bienvenida por el carril masivo), `catalog` y `enrollment` (resolver referencias, añadir a cohorte, matricular con paralelo). Las bienvenidas pasan por una cola persistida que un planificador entrega a `sendBulk` a un ritmo muy por debajo de su capacidad.

**Tech Stack:** Spring Boot 4 / Java 21 / Spring Modulith (`userimport` nuevo; `identity`, `auth`, `billing`, `access`, `catalog`, `enrollment`), PostgreSQL 17 con RLS forzada, Flyway; Next.js 16 App Router + BFF, next-intl, TanStack Query; Vitest + vitest-axe, Playwright.

**Spec:** `docs/superpowers/specs/2026-11-10-frente-b-administracion-escolar-diseno.md` (§6 entera, §2 «Sería un fracaso», §8 «Lo que ninguna entrega puede saltarse», §9 punto 4, §10, §11 decisiones 7–10). Decisiones previas: `memory/decisions/0052-bienvenida-con-enlace-y-aviso-de-cambio.md`, `0062-…` (tope de usuarios), `0101-…` (usuarios activos del mes), `0036-envio-asincrono-acotado-sin-cola-duradera.md`, `0106-paralelo-como-grupo-del-curso-periodo-y-permiso-de-calificar.md`.

## Global Constraints

- **Lo de hoy no cambia:** crear un usuario a mano (con contraseña y la bienvenida inmediata de ADR-0052), la importación de matrículas de un curso, y el inicio de sesión de cuentas con contraseña se comportan exactamente como hoy. Cada puerta que se toca lleva su prueba de regresión.
- **Un solo validador:** la vista previa y la carga ejecutan el mismo código de validación por fila; la carga vuelve a validar cada persona al procesarla.
- **Por fila, no todo o nada:** una fila con error se salta y queda en el informe; las demás se aplican.
- **Transacciones cortas:** ninguna transacción del trabajo abarca a más de una persona. El candado de cupos (`billing:users:<tenant>`, hasta el commit) solo se toma en la transacción que crea una cuenta.
- **Una `DomainException` que cruza un servicio `@Transactional` marca la transacción como solo-reversión:** cada paso que puede fallar (crear cuenta, cada asignación) va en su propia transacción, y el fallo se anota en otra transacción corta. Nunca se captura una `DomainException` dentro de la misma transacción para seguir escribiendo en ella.
- **El trabajo actúa como quien lo lanzó:** el procesamiento fija `TenantContext.runAs(tenantId)` y un `SecurityContext` con el `AuthenticatedPrincipal` de `created_by` (patrón de `calendar/internal/FeedService.asUser`), de modo que cada asignación comprueba sus permisos de siempre (`cohort:manage`, `enrol:manage`, `group:manage`, `roles:manage`, solo lectura del periodo) con los permisos vivos del administrador.
- **Nadie lee las tablas internas de otro módulo:** `userimport` usa solo APIs públicas (paquete raíz) de otros módulos; `ModularityTest` pasa. Ningún otro módulo depende de `userimport`.
- **Migración aditiva**, primera línea `-- compat: additive`, con el siguiente número libre en `main` al implementarse (al escribir el plan, `V50`).
- **Tablas nuevas:** `tenant_id uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE`, `ENABLE` + `FORCE ROW LEVEL SECURITY`, política `tenant_isolation` (`USING`/`WITH CHECK (tenant_id = app_current_tenant())`), alta en `RlsInvariantTest.EXPECTED` y **excluidas del respaldo** en `BackupFlowTest` con su motivo (spec §7: son operación, no datos de la institución).
- **Correo:** las altas de una carga **no publican `UserCreated`** (no disparan la bienvenida inmediata por el carril transaccional). La bienvenida de la carga sale solo por la cola persistida y `EmailSender.sendBulk`. El enlace se genera al entregar (7 días desde la entrega).
- **Ritmo de la cola:** como máximo `app.user-import.welcome-per-tick` (por defecto **50**) entregas por institución y por pasada, cada `app.user-import.welcome-delay` (por defecto **PT1M**). El carril masivo garantiza 500 por institución; 50 por minuto no lo llena nunca.
- **Límites del archivo:** 2 MB (en bytes) y 5000 filas de datos; cabecera obligatoria; UTF-8 (con o sin BOM).
- **Errores nuevos** (`ErrorCode`) con su clave en `messages.properties` y `messages_en.properties`; motivos por fila con texto en español e inglés.
- **Peso:** ningún límite de `frontend/scripts/check-bundle.mjs` sube. `/tenant/admin/users` usa el límite por defecto (300 KB); el diálogo de importación se monta con `React.lazy` tras un clic (patrón `lazyDialog` de `courses/[id]/lazy.tsx`). No se añade nada al shell compartido (`/tenant/design` y `/tenant/admin/site` están a menos de 0,5 KB de su límite efectivo).
- Todo texto de interfaz en `frontend/messages/es.json` **y** `en.json`. La pantalla nueva pasa `expectNoA11yViolations` y entra en la suite de 320 px.
- TDD: cada tarea ve fallar sus pruebas antes de implementar y lo deja dicho en su informe.
- Código, comentarios, nombres de prueba y commits en español. Commits convencionales. Nunca `git stash`. Sin push.
- Backend: `cd backend && ./mvnw -B test -Dtest=<Clase>`. Frontend: Node 24 (`export PATH="$HOME/.nvm/versions/node/v24.14.0/bin:$PATH"`), `cd frontend && pnpm test && pnpm typecheck && pnpm lint && pnpm build`. En pruebas, `app.scheduling.enabled=false`: los trabajos se invocan llamando a sus beans `*Jobs` bajo `TenantContext.runAs`.

## Decisiones tomadas al planificar

Completan la spec donde no bajaba al detalle. Las marcadas con (★) cambian lo que ve una persona y van al mensaje final para el usuario.

1. **Módulo propio `userimport`.** Ponerlo en `identity` crearía un ciclo (`enrollment` ya depende de `identity`).
2. **(★) La columna `rol` exige además `roles:manage`.** Hoy cambiar roles exige `roles:manage`; sin esta regla, quien solo tiene `users:manage` podría darse `admin` por CSV. Una fila con `rol` y sin ese permiso es un error de esa fila.
3. **(★) En una cuenta existente se ignora la columna `rol`** (spec: «no se modifican su nombre, usuario ni rol») y el informe lo anota. En una cuenta nueva, el rol se **añade** (`Permissions.assignRole(…, systemNodeId(), "manual", "")`), nunca reemplaza.
4. **(★) Una cohorte por nombre que coincide con varias cohortes es un error de esa fila** («cohorte ambigua: usa su código»). El `id_number` se busca primero.
5. **Curso:** se busca por `id_number` y, si no, por nombre corto sin distinguir mayúsculas. **Paralelo:** por `id_number` y luego por nombre dentro del curso (misma búsqueda que la importación de matrículas).
6. **(★) Separador:** se decide **en la línea de cabecera** (la que tenga más `;` que `,` usa `;`), no en todo el texto como hoy en la importación de matrículas, que lee como `,` un archivo con `;` si algún nombre lleva coma. Se admiten comillas con el escape `""`; un salto de línea dentro de comillas es un error de esa fila.
7. **(★) Las filas de una persona se agrupan por correo (sin distinguir mayúsculas):** los datos de la cuenta salen de la primera fila; en las demás, `nombre`, `usuario`, `rol` e `idioma` se ignoran y el informe lo anota si difieren.
8. **Nombre de usuario derivado:** parte local del correo, sin tildes (NFD), en minúsculas; cada carácter fuera de `[a-z0-9._-]` pasa a `.`; puntos repetidos colapsan y se quitan los de los extremos; si queda con menos de 3 caracteres se completa con dígitos (`ab` → `ab1`); como máximo 64; si ya existe en la institución **o en una fila anterior del mismo archivo**, se añade `2`, `3`… recortando para no pasar de 64. La vista previa muestra el usuario propuesto; el informe, el que quedó.
9. **(★) El trabajo actúa con los permisos vivos de quien lo lanzó.** Si pierde un permiso a mitad de la carga, las filas siguientes que lo necesitan fallan con «sin permiso». Si su cuenta se borra, el trabajo termina en `FAILED`.
10. **(★) Cupos a mitad de carga:** la carga no arranca si las cuentas nuevas no caben en los cupos libres al lanzarla. Si mientras corre otro administrador ocupa cupos, las altas que ya no quepan fallan con «sin cupos en el plan» y el trabajo sigue con las personas que ya tienen cuenta.
11. **(★) Ritmo de bienvenidas:** 50 por minuto por institución (configurable). Una carga de 1500 cuentas tarda unos 30 minutos en entregar todas sus bienvenidas.
12. **(★) «Enviar bienvenida» (acción de la lista de usuarios)** pone en la misma cola a las cuentas activas que **nunca han entrado**; las demás se saltan y la respuesta dice cuántas. Reenviar invalida el enlace anterior de esa cuenta (como hoy, ADR-0052).
13. **(★) Al entregar, una bienvenida se salta** si la cuenta ya no está activa o ya entró alguna vez («saltada», no «entregada»).
14. **Iniciar sesión en una cuenta sin contraseña** responde credenciales incorrectas como hoy, pero **no cuenta para el bloqueo**.
15. **Informe:** CSV `linea;correo;usuario;resultado;motivo` en el idioma de quien lanzó la carga, con BOM y `;` (lo abre Excel en español). Resultados: `CREADA`, `EXISTENTE`, `ERROR` (en inglés `CREATED`, `EXISTING`, `ERROR`).
16. **Plantilla descargable:** se genera en el navegador con las cabeceras del idioma de la interfaz y una fila de ejemplo.
17. **Retención:** trabajos, filas y entradas de la cola de más de 30 días se borran en una limpieza diaria. Mientras un trabajo está activo no se borra.

## Review Focus

1. **Carga de 1500 filas:** la cola de bienvenidas nunca envía más de 50 por pasada y por institución; ninguna transacción abarca a dos personas. Pruebas en las Tareas 4 y 7.
2. **Vista previa = carga:** el mismo archivo da los mismos resultados por fila en la vista previa y en el informe cuando nada cambió entre medias; y si algo cambió (una cohorte borrada), la carga lo detecta. Pruebas en las Tareas 6 y 7.
3. **Reinicio a mitad de un trabajo:** el siguiente procesamiento continúa sin duplicar cuentas, matrículas ni bienvenidas. Prueba en la Tarea 7.
4. **Choques de nombre de usuario:** dos filas con la misma parte local en dominios distintos, y una con un usuario que ya existe, reciben usuarios distintos. Pruebas en las Tareas 6 y 7.
5. **Escalada de privilegios:** un administrador con `users:manage` pero sin `roles:manage` no puede dar roles por CSV; sin `cohort:manage`/`enrol:manage`, las asignaciones de esa fila fallan. Pruebas en las Tareas 6 y 7.
6. **Correo que no sale:** una entrega que lanza `MailException` queda pendiente y se reintenta (hasta 5 intentos, luego `FAILED`); la pantalla nunca dice «recibidas». Prueba en la Tarea 4.

---

### Task 1: Esquema, módulo y errores

**Files:**
- Create: `backend/src/main/resources/db/migration/V50__user_import.sql`
- Create: `userimport/package-info.java` (`@ApplicationModule(displayName = "Carga masiva de usuarios")`), `userimport/internal/domain/{UserImportJob,UserImportRow,WelcomeQueueEntry}.java`, `userimport/internal/repo/{UserImportJobRepository,UserImportRowRepository,WelcomeQueueRepository}.java`
- Modify: `shared/error/ErrorCode.java`, `messages.properties`, `messages_en.properties`
- Modify: `backend/src/test/java/cloud/aulasvirtuales/lms/RlsInvariantTest.java`, `backup/internal/BackupFlowTest.java` (exclusiones)
- Test: `userimport/UserImportSchemaTest.java` (crear)

**Interfaces:**
- Produces (esquema):
  - `user_import_job(id, tenant_id, status text CHECK IN ('PENDING','RUNNING','COMPLETED','FAILED'), send_welcome boolean, created_by uuid NULL REFERENCES app_user(id) ON DELETE SET NULL, created_by_locale text, total_rows int, total_people int, processed_people int DEFAULT 0, created_count int DEFAULT 0, existing_count int DEFAULT 0, error_rows int DEFAULT 0, error text NULL, created_at, started_at NULL, finished_at NULL)`; índice único parcial `(tenant_id) WHERE status IN ('PENDING','RUNNING')` (un trabajo activo por institución).
  - `user_import_row(id, tenant_id, job_id → user_import_job ON DELETE CASCADE, line int, email_key text, payload jsonb, status text CHECK IN ('PENDING','DONE','ERROR'), outcome text NULL CHECK IN ('CREATED','EXISTING','ERROR'), reason text NULL, note text NULL, user_id uuid NULL, username text NULL)`; índice `(job_id, status, email_key)`.
  - `welcome_queue(id, tenant_id, user_id → app_user ON DELETE CASCADE, job_id NULL → user_import_job ON DELETE SET NULL, status text CHECK IN ('PENDING','DELIVERED','SKIPPED','FAILED'), attempts int DEFAULT 0, last_error text NULL, created_at, delivered_at NULL)`; índice `(status, created_at)`; índice único parcial `(user_id) WHERE status = 'PENDING'` (una cuenta no tiene dos bienvenidas pendientes).
- Produces (código):
  - `ErrorCode.IMPORT_BUSY` (409, `error.import.busy`), `IMPORT_EXCEEDS_PLAN` (409, `error.import.exceeds-plan`, propiedades `newAccounts`, `freeSeats`), `IMPORT_FILE_INVALID` (422, `error.import.file-invalid`, con el motivo como argumento).
  - Entidades con `@TenantId`, `payload` con `@JdbcTypeCode(SqlTypes.JSON)`.

- [ ] **Step 1: Pruebas que fallan**

```java
@Test void theThreeTablesAreTenantIsolated()                 // RlsInvariantTest.EXPECTED y política tenant_isolation
@Test void onlyOneActiveJobPerTenant()                       // segundo PENDING en la misma institución → DataIntegrityViolation; en otra, cabe
@Test void deletingAJobDeletesItsRowsAndKeepsTheQueue()      // filas en cascada; welcome_queue.job_id → null
@Test void onlyOnePendingWelcomePerAccount()
@Test void theTablesAreExcludedFromTheBackup()               // BackupFlowTest sigue en verde con la exclusión y su motivo
```

- [ ] **Step 2:** Run `./mvnw -B test -Dtest='UserImportSchemaTest,RlsInvariantTest,BackupFlowTest'` → FAIL.
- [ ] **Step 3: Implementar.**
- [ ] **Step 4:** Run `./mvnw -B clean test -Dtest='UserImportSchemaTest,RlsInvariantTest,BackupFlowTest,MigrationHeaderTest,MessageBundlesTest,ModularityTest'` → PASS.
- [ ] **Step 5: Commit** `feat(carga-masiva): tablas del trabajo, de sus filas y de la cola de bienvenidas`

---

### Task 2: Cuentas sin contraseña, primer acceso y bloqueo

**Files:**
- Modify: `identity/UserAccounts.java`, `identity/UserAccount.java`, `identity/internal/UserAccountService.java`, `identity/internal/web/TenantUserController.java`, `identity/internal/repo/AppUserRepository.java`
- Modify: `auth/internal/LocalPasswordAuthMethod.java`
- Modify: toda prueba que construya `UserAccount` a mano
- Test: `identity/internal/PasswordlessAccountTest.java` (crear), casos en `identity/internal/AppUserLockoutTest.java` y en la prueba de flujo de `/api/tenant/users`

**Interfaces:**
- Produces:
  - `UserAccount` gana `Instant lastLoginAt` (nulo = nunca entró) y `boolean hasPassword`.
  - `UserAccount UserAccounts.createWithoutPassword(NewUserWithoutPassword n)` con `record NewUserWithoutPassword(String username, String email, String displayName, String locale)`: valida el formato del usuario (`^[a-z0-9._-]{3,64}$`), el correo, la unicidad (409 `CONFLICT` como hoy) y el idioma contra `supportedLocales()`; pasa por `UserSlotGuard.requireSlot()` (409 `PLAN_LIMIT_REACHED`); crea la cuenta `ACTIVE` con `password_hash` nulo; **no publica `UserCreated`**.
  - `GET /api/tenant/users` gana `neverLoggedIn=true` (cuentas activas con `last_login_at` nulo); el DTO lleva `lastLoginAt`.
  - Iniciar sesión en una cuenta sin contraseña: `INVALID_CREDENTIALS` sin llamar a `recordFailure`.

- [ ] **Step 1: Pruebas que fallan**

```java
@Test void anAccountIsCreatedActiveWithoutPasswordAndWithoutWelcome()   // status ACTIVE, hasPassword false, ningún correo en el carril transaccional
@Test void theUsernameFormatTheEmailUniquenessAndTheLocaleAreChecked()
@Test void theSeatGuardStillApplies()                                    // plan con tope lleno → PLAN_LIMIT_REACHED (habilitar la imposición del plan como en BillingTestSupport)
@Test void loginToAnAccountWithoutPasswordFailsWithoutCountingForLockout()  // 10 intentos → sigue sin bloquear; failed_login_count 0
@Test void loginWithAWrongPasswordStillCountsForLockout()                   // regresión
@Test void theUsersListFiltersThoseWhoNeverLoggedIn()                       // y lleva lastLoginAt
@Test void creatingAUserByHandIsUnchanged()                                 // regresión: con contraseña y bienvenida inmediata
```

- [ ] **Step 2:** Run las clases nuevas y las modificadas → FAIL.
- [ ] **Step 3: Implementar.**
- [ ] **Step 4:** Run las de la tarea más las de identidad y autenticación existentes (`grep -rl "api/tenant/users\|api/auth/login" backend/src/test`) → PASS.
- [ ] **Step 5: Commit** `feat(cuentas): alta sin contraseña, primer acceso en la lista y sin bloqueo por intentos sin contraseña`

---

### Task 3: Cupos libres al momento

**Files:**
- Modify: `identity/UserSlotGuard.java`, `billing/internal/UserSlotGuardImpl.java`
- Test: `billing/internal/FreeSeatsTest.java` (crear, con `BillingTestSupport`)

**Interfaces:**
- Produces: `OptionalInt UserSlotGuard.freeSeats()` — vacío si el plan no tiene tope (o la imposición está desactivada); si no, `max(0, maxUsers − usados)` con el mismo recuento sin caché que `requireSlot` (usuarios activos del mes, ADR-0101). No toma el candado.

- [ ] **Step 1: Pruebas que fallan**

```java
@Test void freeSeatsAreTheCapMinusTheMonthlyActiveUsers()
@Test void anUnlimitedPlanHasNoFreeSeatCount()           // OptionalInt.empty()
@Test void theCountIsFreshNotCached()                    // crear una cuenta y volver a preguntar en el mismo segundo: baja en 1
@Test void neverNegative()
```

- [ ] **Step 2:** Run `./mvnw -B test -Dtest=FreeSeatsTest` → FAIL.
- [ ] **Step 3: Implementar.**
- [ ] **Step 4:** Run `FreeSeatsTest` y las pruebas existentes del guardián de cupos → PASS.
- [ ] **Step 5: Commit** `feat(cobros): cupos libres al momento para la carga masiva`

---

### Task 4: Bienvenida por el carril masivo, cola persistida y «Enviar bienvenida»

**Files:**
- Create: `auth/WelcomeMail.java` (API pública), su implementación en `auth/internal/PasswordResetService.java` (reutiliza la construcción del correo `mail.welcome-user.*` y `issueLink`)
- Create: `userimport/internal/WelcomeQueue.java` (encolar), `userimport/internal/WelcomeJobs.java` (entregar, limpiar), `userimport/internal/UserImportScheduler.java` (planificador del módulo; esta tarea añade la entrega de bienvenidas), `userimport/internal/web/WelcomeController.java`
- Create: `userimport/internal/UserImportProperties.java` (`app.user-import.*`) y sus valores en `application.yml`
- Test: `userimport/internal/WelcomeQueueTest.java` (crear), `auth/internal/WelcomeMailTest.java` (crear)

**Interfaces:**
- Produces:
  - `void WelcomeMail.sendBulk(UUID userId)`: genera un enlace nuevo de 7 días (invalida los anteriores), arma el correo de bienvenida de hoy y lo entrega con `EmailSender.sendBulk(tenantId, …)`. Propaga la `MailException` si el servicio de correo no lo acepta. No hace nada (y lo dice con su retorno o una excepción propia — elegir uno y documentarlo) si la cuenta no está activa.
  - `WelcomeQueue.enqueue(Collection<UUID> userIds, UUID jobIdOrNull)` → cuántas entraron (una cuenta con una pendiente no entra dos veces).
  - `WelcomeJobs.deliver()`: por institución, hasta `welcome-per-tick` entradas `PENDING` (las más antiguas, `FOR UPDATE SKIP LOCKED`); por cada una: si la cuenta no está activa o ya entró → `SKIPPED`; si no, `WelcomeMail.sendBulk` → `DELIVERED`; `MailException` → `attempts+1` y, a los 5 intentos, `FAILED` con `last_error`. Una transacción por entrada.
  - `WelcomeJobs.cleanup()`: borra entradas no pendientes de más de 30 días.
  - `POST /api/tenant/users/welcome` cuerpo `{"userIds":[…]}` (≤ 500), exige `users:manage` → `{queued, skipped}` (se saltan las cuentas que no están activas o ya entraron).
  - Propiedades: `app.user-import.welcome-per-tick` (50), `app.user-import.welcome-delay` (PT1M), `app.user-import.welcome-max-attempts` (5), `app.user-import.retention` (P30D).

- [ ] **Step 1: Pruebas que fallan**

```java
// WelcomeMailTest
@Test void theWelcomeGoesThroughTheBulkLaneWithAFreshSevenDayLink()   // sendBulk recibe el correo; el token caduca en 7 días; el anterior queda invalidado
// WelcomeQueueTest
@Test void deliveringTakesAtMostFiftyPerTickAndTenant()              // 120 pendientes → 50, 50, 20 en tres pasadas
@Test void anAccountThatAlreadyLoggedInOrIsSuspendedIsSkipped()
@Test void aMailExceptionLeavesItPendingAndAfterFiveAttemptsFailed()
@Test void anAccountHasAtMostOnePendingWelcome()
@Test void sendWelcomeQueuesOnlyActiveAccountsThatNeverLoggedIn()    // POST /users/welcome → {queued, skipped}; sin users:manage → 403
@Test void oldEntriesAreCleanedAfterThirtyDays()
```

- [ ] **Step 2:** Run `./mvnw -B test -Dtest='WelcomeMailTest,WelcomeQueueTest'` → FAIL.
- [ ] **Step 3: Implementar.** Para la prueba del carril masivo, usar el doble de `EmailSender` que ya usen las pruebas de correo (buscar cómo se capturan los envíos en las pruebas de `PasswordResetService`/`NotificationService`).
- [ ] **Step 4:** Run las dos clases, las de `PasswordResetService` existentes y `ModularityTest` → PASS.
- [ ] **Step 5: Commit** `feat(carga-masiva): bienvenidas por una cola persistida y el carril masivo`

---

### Task 5: Puertas públicas de catálogo y matrícula

**Files:**
- Modify: `catalog/Courses.java`, `catalog/internal/CatalogService.java`, `catalog/internal/repo/CourseRepository.java`
- Create: `enrollment/Roster.java` (API pública) y su implementación en `enrollment/internal/` (delegando en `CohortService`, `EnrollmentService` y `CourseGroupService`)
- Test: `enrollment/internal/RosterTest.java` (crear)

**Interfaces:**
- Produces:
  - `Optional<CourseView> Courses.findByRef(String ref)`: `id_number` exacto y, si no, nombre corto sin distinguir mayúsculas.
  - `enrollment.Roster`:
    - `CohortLookup resolveCohort(String ref)` → `record CohortLookup(UUID cohortId, String problem)` con `problem` ∈ {`null`, `cohort-not-found`, `cohort-ambiguous`} (`id_number` primero; nombre exacto; varias con ese nombre → ambigua).
    - `GroupLookup resolveGroup(UUID courseId, String ref)` → `problem` ∈ {`null`, `group-not-found`} (misma búsqueda que la importación de matrículas).
    - `void addToCohort(UUID cohortId, UUID userId)`: comprueba `cohort:manage` del usuario actual; idempotente; dispara la matrícula por cohorte como hoy.
    - `void enrol(UUID courseId, UUID userId, String courseRoleCode, UUID groupIdOrNull)`: comprueba lo que hoy exige matricular a mano (`enrol:manage`, no restringido, `group:manage` si lleva paralelo) y el periodo cerrado (409 `COURSE_READ_ONLY`); idempotente (si ya tiene esa matrícula manual, no duplica; si tiene paralelo distinto, lo mueve con las reglas de hoy, `GROUP_MEMBERSHIP_PROTECTED` incluido).
  - Los fallos son las `DomainException` de siempre (`FORBIDDEN`, `NOT_FOUND`, `COURSE_READ_ONLY`, `GROUP_MEMBERSHIP_PROTECTED`…): quien llama decide en qué transacción los recibe.

- [ ] **Step 1: Pruebas que fallan**

```java
@Test void courseByIdNumberAndByShortNameIgnoringCase()
@Test void cohortByIdNumberThenNameAndAmbiguousName()
@Test void groupByIdNumberThenName()
@Test void addToCohortEnrolsInItsConnectedCoursesAndIsIdempotent()
@Test void enrolWithASectionAndAgainIsIdempotent()
@Test void permissionsAreTheCurrentUsers()      // sin cohort:manage / enrol:manage / group:manage → FORBIDDEN
@Test void aClosedPeriodCourseRefuses()         // COURSE_READ_ONLY
```

- [ ] **Step 2:** Run `./mvnw -B test -Dtest=RosterTest` → FAIL.
- [ ] **Step 3: Implementar.**
- [ ] **Step 4:** Run `RosterTest`, `EnrollmentFlowTest`, `GroupTargetFlowTest`, `ReadOnlyCourseEnrolmentFlowTest`, `ModularityTest` → PASS.
- [ ] **Step 5: Commit** `feat(matricula): puertas públicas para resolver referencias, añadir a cohorte y matricular`

---

### Task 6: Lectura del CSV, validación y vista previa

**Files:**
- Create: `userimport/internal/UserCsv.java` (lector), `userimport/internal/RowValidator.java` (validador único), `userimport/internal/UserImportService.java` (vista previa; la Tarea 7 añade la carga), `userimport/internal/web/UserImportController.java`
- Test: `userimport/internal/UserCsvTest.java` (unitaria), `userimport/internal/web/UserImportPreviewFlowTest.java` (crear)

**Interfaces:**
- Consumes: Tareas 2, 3 y 5; `Permissions` (`role`, `courseRoles`, `has`).
- Produces:
  - `UserCsv.parse(byte[] content)` → `ParsedFile(List<ParsedRow> rows)` o `IMPORT_FILE_INVALID` (sin cabecera, sin columna de correo, más de 2 MB, más de 5000 filas, no es UTF-8). Cabeceras (sin distinguir mayúsculas, sin tildes): `correo|email`, `nombre|name`, `usuario|username`, `rol|role`, `cohorte|cohort`, `curso|course`, `rol_curso|course_role`, `paralelo|group`, `idioma|locale`. Una columna desconocida se ignora. Separador por la cabecera (decisión 6). BOM tolerado.
  - `ParsedRow(int line, String email, String name, String username, String role, String cohort, String course, String courseRole, String group, String locale, String parseProblem)`.
  - `RowValidator.validate(List<ParsedRow>)` → por fila `RowCheck(int line, String emailKey, Outcome outcome /* CREATE, EXISTING, ERROR */, String username, List<String> problems, List<String> notes, Plan plan)` donde `Plan` lleva lo resuelto (rol, cohorte, curso, rol de curso, paralelo). Agrupa por correo (decisión 7) y deriva el usuario (decisión 8). Comprueba permisos del usuario actual: `rol` exige `roles:manage`; cohorte exige `cohort:manage`; curso exige `enrol:manage` (y `group:manage` con paralelo); el periodo cerrado del curso es un problema de la fila.
  - Problemas (claves `userImport.problems.<clave>` en la interfaz y `import.problem.<clave>` en los mensajes del servidor): `email-missing`, `email-invalid`, `name-missing` (cuenta nueva), `username-invalid`, `username-taken` (el indicado ya existe y es de otra persona), `role-not-found`, `role-forbidden`, `cohort-not-found`, `cohort-ambiguous`, `cohort-forbidden`, `course-not-found`, `course-forbidden`, `course-read-only`, `course-role-not-found`, `group-without-course`, `group-not-found`, `group-forbidden`, `locale-invalid`, `parse-error`.
  - Notas: `role-ignored-existing`, `account-data-ignored` (filas siguientes de la misma persona con datos distintos).
  - `POST /api/tenant/user-imports/preview` (cuerpo `text/csv`; exige `users:manage`) → `PreviewDto { rows: RowDto[], summary: { newAccounts, existingAccounts, assignments, errorRows, freeSeats /* null = sin tope */, fits } }` con `RowDto { line, email, username, outcome, problems[], notes[] }`. Síncrona; no escribe nada.

- [ ] **Step 1: Pruebas que fallan**

```java
// UserCsvTest
@Test void headersInSpanishOrEnglishAnyCaseAndOrder()
@Test void theSeparatorIsDecidedByTheHeaderLine()      // «correo;nombre» con un nombre «Pérez, Ana» → bien leído
@Test void bomQuotesAndEscapedQuotes()
@Test void limitsAndMissingHeaderAreFileErrors()      // 5001 filas, 2 MB + 1 byte, sin columna de correo
// UserImportPreviewFlowTest
@Test void aRowPerOutcome()                           // nueva, existente, error con su motivo
@Test void rowsOfTheSamePersonAreGroupedByEmail()     // dos cursos en dos filas; la segunda con otro nombre → nota
@Test void derivedUsernamesNeverCollide()             // ana@a.org y ana@b.org y un «ana» existente → ana2, ana3
@Test void referencesThatDoNotExistAreRowErrors()     // cohorte, curso, paralelo sin curso, rol de curso
@Test void anAmbiguousCohortNameIsAnError()
@Test void permissionsAreCheckedPerRow()              // sin roles:manage, la fila con rol → role-forbidden; las demás pasan
@Test void aClosedPeriodCourseIsARowError()
@Test void theSummarySaysWhetherTheNewAccountsFit()  // tope con 2 cupos y 3 nuevas → fits false, freeSeats 2; sin tope → null
@Test void thePreviewWritesNothing()
@Test void withoutUsersManageIs403()
```

- [ ] **Step 2:** Run `./mvnw -B test -Dtest='UserCsvTest,UserImportPreviewFlowTest'` → FAIL.
- [ ] **Step 3: Implementar.**
- [ ] **Step 4:** Run las dos clases y `ModularityTest` → PASS.
- [ ] **Step 5: Commit** `feat(carga-masiva): lectura del CSV, validación por fila y vista previa`

---

### Task 7: El trabajo: lanzar, procesar, informe y limpieza

**Files:**
- Modify: `userimport/internal/UserImportService.java`, `userimport/internal/web/UserImportController.java`, `userimport/internal/UserImportScheduler.java`
- Create: `userimport/internal/UserImportJobs.java` (procesar, limpiar), `userimport/internal/ImportReport.java` (CSV del informe)
- Test: `userimport/internal/web/UserImportJobFlowTest.java` (crear)

**Interfaces:**
- Consumes: Tareas 1–6.
- Produces:
  - `POST /api/tenant/user-imports?sendWelcome=true|false` (cuerpo `text/csv`; `users:manage`) → 202 `JobDto`. Valida con `RowValidator`; si las cuentas nuevas sin error no caben en `freeSeats()` → 409 `IMPORT_EXCEEDS_PLAN` (con `newAccounts` y `freeSeats`); si ya hay un trabajo activo → 409 `IMPORT_BUSY`; si ninguna fila es válida → 422 `IMPORT_FILE_INVALID`. Guarda el trabajo (`PENDING`, `created_by`, `created_by_locale`, totales) y una fila por línea con su `payload` y `email_key`; las filas con error de validación quedan ya en `ERROR` con su motivo. El archivo no se guarda.
  - `GET /api/tenant/user-imports` (los de los últimos 30 días, más recientes primero) y `GET /api/tenant/user-imports/{id}` → `JobDto { id, status, sendWelcome, totalRows, totalPeople, processedPeople, createdCount, existingCount, errorRows, welcomesQueued, welcomesDelivered, welcomesFailed, createdBy, createdAt, startedAt, finishedAt, error }` (los contadores de bienvenida salen de `welcome_queue` por `job_id`).
  - `GET /api/tenant/user-imports/{id}/report` → `text/csv` con `Content-Disposition: attachment` (decisión 15).
  - `UserImportJobs.process()`: por institución, toma el trabajo activo (lo pasa a `RUNNING`), y procesa hasta `app.user-import.people-per-tick` (por defecto **25**) personas por pasada, cada una con las filas `PENDING` de su `email_key` (`FOR UPDATE SKIP LOCKED`), actuando como `created_by` (constraint global). Por persona, en este orden y cada paso en su propia transacción: (1) re-validar con `RowValidator`; (2) cuenta: si existe por correo → `EXISTING`; si no, `createWithoutPassword` (+ rol de la primera fila con `assignRole` aditivo) y, si `sendWelcome`, `WelcomeQueue.enqueue` en la misma transacción → `CREATED`, guardando `user_id` y `username` en todas sus filas; si falla (`PLAN_LIMIT_REACHED`, `CONFLICT`) → todas sus filas `ERROR` con el motivo; (3) por cada fila, cohorte y matrícula con paralelo vía `Roster` → fila `DONE`, o `ERROR` con su motivo (la cuenta ya creada se conserva). Contadores del trabajo al día en la misma transacción que cada paso. Cuando no quedan filas `PENDING` → `COMPLETED`. Sin `created_by` → `FAILED`.
  - `UserImportJobs.cleanup()`: borra trabajos terminados de más de 30 días (sus filas en cascada).
  - Planificador: `process` cada `app.user-import.process-delay` (por defecto PT10S), `cleanup` diaria; ambos por institución con `TenantContext.runAs`, condicionados a `app.scheduling.enabled`.

- [ ] **Step 1: Pruebas que fallan**

```java
@Test void aFileCreatesAccountsAssignsAndReportsPerRow()     // spec §9 punto 4 a pequeña escala: cuentas nuevas sin contraseña, rol añadido, cohorte, curso y paralelo; informe con CREADA/EXISTENTE/ERROR
@Test void theJobDoesNotStartIfTheNewAccountsDoNotFit()      // 409 IMPORT_EXCEEDS_PLAN
@Test void onlyOneActiveJobPerTenant()                       // 409 IMPORT_BUSY
@Test void existingAccountsKeepNameUsernameAndRoles()        // decisión 3
@Test void eachPassProcessesAtMostTwentyFivePeople()
@Test void aRestartMidJobResumesWithoutDuplicates()          // procesar, simular una persona con cuenta creada y filas aún PENDING, volver a procesar → EXISTING, sin segunda cuenta ni segunda bienvenida
@Test void somethingThatChangedSinceThePreviewIsDetected()   // borrar la cohorte entre el POST y el procesamiento → cohort-not-found en el informe
@Test void seatsTakenMidJobFailOnlyTheNewAccounts()          // decisión 10
@Test void theJobActsWithTheLaunchersLivePermissions()       // quitar enrol:manage a mitad → course-forbidden en las filas siguientes
@Test void welcomesAreQueuedOnlyWhenAskedAndNeverThroughTheTransactionalLane()
@Test void theReportIsACsvInTheLaunchersLanguage()
@Test void finishedJobsAreCleanedAfterThirtyDays()
@Test void withoutUsersManageIs403()
```

- [ ] **Step 2:** Run `./mvnw -B test -Dtest=UserImportJobFlowTest` → FAIL.
- [ ] **Step 3: Implementar.** La acción como `created_by` reutiliza el patrón de `FeedService.asUser` (`SecurityContextHolder` con `UsernamePasswordAuthenticationToken(principal, null, [ROLE_USER])`) y lo limpia siempre en `finally`.
- [ ] **Step 4:** Run `UserImportJobFlowTest`, `UserImportPreviewFlowTest`, `WelcomeQueueTest`, `ModularityTest`; después `./mvnw -B clean test` (suite completa) → PASS.
- [ ] **Step 5: Commit** `feat(carga-masiva): trabajo en segundo plano por tandas, informe por fila y limpieza`

---

### Task 8: Frontend: importar usuarios

**Files:**
- Create: `frontend/src/lib/user-import/{types,api,hooks,errors,template}.ts` con sus pruebas
- Create: `frontend/src/app/tenant/(app)/admin/users/import-users-dialog.tsx` (y sus piezas: vista previa, progreso) con sus pruebas
- Modify: `frontend/src/app/tenant/(app)/admin/users/users-table.tsx` (botón «Importar usuarios»), `lazy` del diálogo con `React.lazy`
- Modify: `frontend/messages/{es,en}.json` (espacio `userImport`)

**Interfaces:**
- Consumes: Tareas 6 y 7.
- Produces:
  - `userImportApi.{preview(file), start(file, sendWelcome), list(), get(id), downloadReport(id)}`: `preview` y `start` envían el archivo tal cual como `text/csv` (sin analizarlo en el navegador); `downloadReport` descarga por blob con el patrón de `lib/material/knowledge.ts` (reintento tras 401).
  - `useActiveImport()` (sondea `GET /user-imports/{id}` cada 3 s mientras esté `PENDING`/`RUNNING`, y deja de sondear al terminar), `userImportErrorMessage(e, t, fallback)` con `IMPORT_BUSY`, `IMPORT_EXCEEDS_PLAN` («Caben {freeSeats} de {newAccounts} cuentas nuevas»), `IMPORT_FILE_INVALID`, `FORBIDDEN`.
  - `downloadTemplate(locale)`: CSV con BOM, cabeceras del idioma y una fila de ejemplo (decisión 16).
- Pantalla (spec §6.5): botón «Importar usuarios» (con `users:manage`) → diálogo: elegir archivo y «Descargar plantilla»; «Vista previa» → contadores (nuevas, existentes, asignaciones, errores, cupos) y aviso si no caben; tabla de filas `<Table stack>` con filtro «Solo errores»; casilla «Enviar correo de bienvenida» marcada; «Importar» (desactivado si no caben o no hay filas válidas); luego progreso (`ProgressBar`: personas procesadas de total; «Bienvenidas entregadas al servicio de correo X de Y»), y «Descargar informe» al terminar. Si al abrir hay un trabajo activo, el diálogo muestra su progreso en vez del selector de archivo.

- [ ] **Step 1: Pruebas que fallan:** el archivo viaja como `text/csv`; contadores y filtro de errores; aviso y botón desactivado si no caben; la casilla manda `sendWelcome`; progreso con la frase «entregadas al servicio de correo» (nunca «recibidas»); el sondeo se detiene al terminar; un trabajo activo se retoma al abrir; descarga del informe y de la plantilla; cada error del servidor con su texto; sin violaciones de accesibilidad.
- [ ] **Step 2:** Run `pnpm test -- user-import` → FAIL.
- [ ] **Step 3: Implementar.**
- [ ] **Step 4:** Run `pnpm test && pnpm typecheck && pnpm lint && pnpm build` → PASS (anotar el peso de `/tenant/admin/users`).
- [ ] **Step 5: Commit** `feat(carga-masiva): pantalla para importar usuarios con vista previa, progreso e informe`

---

### Task 9: Frontend: «nunca han entrado» y «Enviar bienvenida»

**Files:**
- Modify: `frontend/src/app/tenant/(app)/admin/users/page.tsx`, `users-table.tsx`, `frontend/src/lib/api/types.ts` (`UserAccount.lastLoginAt`), `frontend/messages/{es,en}.json`

**Interfaces:**
- Consumes: Tarea 2 (`neverLoggedIn`, `lastLoginAt`) y Tarea 4 (`POST /users/welcome`).
- Produces: filtro «Nunca han entrado» (parámetro en la URL junto a `page`; la consulta del servidor y la del cliente cambian a la vez y la paginación lo conserva); casillas por fila con nombre accesible y «Seleccionar todos» de la página (con `users:manage`); acción «Enviar bienvenida» a las seleccionadas → aviso «{queued} en cola; {skipped} ya habían entrado o no están activas». La selección se limpia al cambiar de página o de filtro.

- [ ] **Step 1: Pruebas que fallan:** el filtro va a la URL y a la petición, y la paginación lo conserva; casillas con nombre accesible; la acción manda los ids y muestra el resultado; sin `users:manage` no hay casillas ni acción; la tabla apilada sigue cumpliendo `expectStackedLabels`; sin violaciones de accesibilidad.
- [ ] **Step 2:** Run `pnpm test -- users-table` → FAIL.
- [ ] **Step 3: Implementar.**
- [ ] **Step 4:** Run `pnpm test && pnpm typecheck && pnpm lint && pnpm build` → PASS.
- [ ] **Step 5: Commit** `feat(usuarios): filtro «nunca han entrado» y enviar la bienvenida a varias cuentas`

---

### Task 10: E2E, 320 px, runbook, PRODUCT.md y memoria

**Files:**
- Create: `frontend/e2e/user-import.spec.ts`
- Modify: `frontend/e2e/mobile-reflow.spec.ts`, `frontend/e2e/support/*` (lo que haga falta)
- Modify: `docs/deploy.md` (sección nueva), `CHANGELOG.md`, `PRODUCT.md` (línea 16: «importación masiva» pasa a ser verdad; revisar el resto de afirmaciones del frente B: paralelos y periodos ya existen)
- Create: `memory/decisions/<siguiente número libre>-carga-masiva-de-usuarios-trabajo-por-tandas-y-cola-de-bienvenidas.md` (al escribir el plan, 0110)
- Modify: `memory/context/estado-actual.md`, `memory/tasks/backlog.md`, `memory/knowledge/aprendizajes.md`, `memory/00-index.md`

**Interfaces:**
- Consumes: todo lo anterior.

- [ ] **Step 1: E2E** (`user-import.spec.ts`; spec §9 punto 4 a escala de prueba): el administrador descarga la plantilla, sube un CSV de unas 10 filas (cuentas nuevas y una existente, dos cursos para una persona, un paralelo, una cohorte, una fila con error) con `setInputFiles`, ve la vista previa con sus contadores y el error filtrable, importa con bienvenida, espera a `COMPLETED` (el trabajo lo procesa el planificador del backend de pruebas: comprobar que corre con `app.scheduling.enabled=true` en el perfil dev, o disparar el procesamiento como haga falta y decirlo), descarga el informe y comprueba por la API que las cuentas existen sin contraseña, están en su cohorte, curso y paralelo, y que la cola tiene sus bienvenidas; en la lista de usuarios, el filtro «Nunca han entrado» las muestra y «Enviar bienvenida» responde.
- [ ] **Step 2: 320 px y axe:** el diálogo de importación con una vista previa cargada entra en la suite (prueba propia en `mobile-reflow.spec.ts` que lo abre y espera la tabla), y `/admin/users` con el filtro activo.
- [ ] **Step 3:** Run `pnpm e2e` (con el backend de la rama contra una base desechable) → PASS, sin fallos nuevos.
- [ ] **Step 4: Runbook** (`docs/deploy.md`, sección nueva tras la del periodo): migración y su número; tablas excluidas del respaldo; propiedades `app.user-import.*`; qué avisar (decisiones ★); comprobaciones tras desplegar con una sesión (subir la plantilla con 3 filas); vuelta atrás (un backend anterior no conoce las tablas nuevas: un trabajo a medias queda parado y las bienvenidas pendientes no salen; las cuentas creadas siguen sin contraseña y pueden pedir «olvidé mi contraseña»); límites conocidos (el carril de correo en memoria no confirma la entrega; reinicio con correos ya entregados al servicio y aún en memoria). **Changelog**, **`PRODUCT.md`**, **ADR**, **memoria** (estado, backlog, aprendizajes, índice).
- [ ] **Step 5:** Run suite completa: `cd backend && ./mvnw -B clean test`; `cd frontend && pnpm test && pnpm typecheck && pnpm lint && pnpm build` → PASS.
- [ ] **Step 6: Commit** `test(carga-masiva): e2e de la carga y de la bienvenida` y `docs(carga-masiva): runbook, changelog, PRODUCT.md, ADR y memoria`
