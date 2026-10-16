# Calendario fase 3C — Audiencia por cohorte Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** que un evento (o una serie) pueda limitarse a una cohorte de la institución, y que esa audiencia la decida un solo sitio para la visibilidad, las listas, los avisos y la asistencia; antes, quitar el coste por usuario de `EventAudience`.

**Architecture:** V35 añade `cohort_id` (FK `cohort` ON DELETE SET NULL) a `event` y `event_series`. El módulo `enrollment` expone una interfaz pública nueva `Cohorts` (consultas JDBC sobre `cohort` / `cohort_member`). En `calendar`, `EventAudience` pasa a ser el único predicado de audiencia (`includes` para el usuario actual con sus cohortes cargadas una vez por petición, `recipients` para terceros) y `EventAccess.canSee` = el curso existe y (`includes` o `canEdit`). Un servicio `EventCohorts` valida la cohorte elegida y sirve las elegibles. En el frontend, el diálogo gana «Para: Todo el curso / Una cohorte» y la tarjeta y el detalle una etiqueta con el nombre.

**Tech Stack:** Spring Boot 3.4 / Java 21 / Spring Modulith / JdbcClient / Flyway / PostgreSQL 17 (RLS forzada); Next.js 16 / React 19 / next-intl / TanStack Query / Vitest.

**Spec:** `docs/superpowers/specs/2026-10-16-calendario-fase-3-diseno.md` (§3C «Audiencia por cohorte»; aprobada el 2026-10-16). Fases previas: ADR-0072, 0074, 0075, 0076.

## Global Constraints

- Un evento (o una serie) puede limitarse a **una cohorte** de la institución (las de V9: `cohort`, `cohort_member`). Sin cohorte, como hoy: todo el curso o toda la institución.
- Quién lo ve: evento de curso con cohorte → los miembros con matrícula vigente del curso **que además sean de la cohorte**; evento de institución con cohorte → los miembros de la cohorte; **quien puede editar el evento lo ve siempre**.
- Aplica en `canSee`, en la consulta del calendario y de próximos eventos, en la audiencia de los avisos (creado, recordatorio, cancelado) y en la asistencia de 3B. **Un único sitio decide la audiencia y todos lo usan.**
- Cohortes ofrecidas: en un curso, las que tienen **al menos un miembro matriculado** en él; en la institución, todas. El docente no necesita `cohort:view`: `GET /api/tenant/calendar/cohorts?courseId=` devuelve id y nombre de las elegibles.
- Series: la cohorte vive en la serie y se copia a sus ocurrencias; cambiarla con «Todos» la cambia en las futuras (es un cambio de contenido: **no regenera**).
- Borrar la cohorte: `cohort_id` pasa a nulo (`ON DELETE SET NULL`) y el evento vuelve a verse en todo su ámbito (aceptado y documentado: la cohorte acota relevancia, no es un permiso de confidencialidad).
- La audiencia se calcula al consultar: entrar o salir de la cohorte cambia lo que se ve al momento. Los avisos ya enviados no se retiran.
- Datos: `event.cohort_id` y `event_series.cohort_id` (FK `cohort` ON DELETE SET NULL), índice por `cohort_id`. La matrícula expone la interfaz pública nueva `Cohorts` (miembros de una cohorte; cohortes de un usuario; cohortes con miembros en un curso).
- Frontend: el selector en el diálogo y una etiqueta con el nombre de la cohorte en la tarjeta y el detalle.
- Presupuesto: `/tenant/courses/[id]` ≤ **315 KB** (hoy 314); `pnpm build` con «✔ Presupuesto OK». El diálogo es `React.lazy` (no cuenta); la etiqueta de la tarjeta sí cuenta.
- Commits en español, con `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`. Nunca `git stash` a secas. Rama `feat/calendario-fase-3c` desde `main` (`6d6a5bdf`).

### Decisiones del controlador (rulings previos a la ejecución)

- **R1 — Cambiar la cohorte de una ocurrencia de serie solo con «Todos».** Con `scope=THIS` y `audience` en el cuerpo ⇒ 422 `EVENT_SCOPE_INVALID` (como la regla). La audiencia de una serie es una; el diálogo deshabilita el selector con «Solo este evento», igual que «Repetir». Coste si es incorrecto: una ocurrencia suelta no puede tener otra cohorte (se puede crear un evento aparte).
- **R2 — «Todos» aplica la cohorte a todas las ocurrencias futuras, también a las desprendidas**, y a la serie; las pasadas conservan la suya. La audiencia no es contenido editable por ocurrencia (R1). Coste si es incorrecto: una desprendida futura cambia de audiencia junto con la serie.
- **R3 — El servidor valida la cohorte** al crear o al cambiarla: debe existir en la institución (la RLS oculta las ajenas) y, en un evento de curso, tener al menos un miembro con matrícula vigente en el curso (la misma regla que la lista ofrecida); si no, 422 `EVENT_COHORT_INVALID`. Una cohorte que no cambia en un PATCH no se revalida (el evento conserva una cohorte que dejó de ser elegible). Coste si es incorrecto: un 422 más estricto que la spec.
- **R4 — Quien edita y no es de la cohorte ve el evento pero no es su audiencia**: no recibe avisos, no ve botones de asistencia (`canRespond` false) y no cuenta en «sin responder». Sigue la definición de audiencia de la spec y de 3B. Coste si es incorrecto: el docente fuera de la cohorte no recibe el recordatorio.
- **R5 — Permisos de las cohortes elegibles:** con `courseId`, los de crear en el curso (404 si no lo ve, 403 si no lo edita); sin `courseId`, `event:manage` (403).
- **R6 — Arreglo previo de `EventAudience`:** `Courses.isHidden(courseId)` dice si el curso está oculto estructuralmente (no visible o bajo una categoría oculta), sin mirar permisos; `recipients` solo comprueba `isHiddenFor` por usuario cuando el curso está oculto. Coste si es incorrecto: ninguno funcional (mismo resultado, menos consultas).
- **R7 — Las cohortes del usuario se cargan una vez por petición** (un `Viewer` con su id y sus cohortes); el nombre de la cohorte de cada evento sale de una consulta por lista.

## Review Focus

1. **Alguien sale de la cohorte a mitad de una serie**: deja de ver las ocurrencias en la siguiente consulta y el recordatorio ya no le llega — Task 4.
2. **Se borra la cohorte**: el evento y su serie quedan sin cohorte y se ven en todo el curso; una ocurrencia regenerada después nace sin cohorte — Task 4.
3. **Docente fuera de la cohorte** (matriculado como profesor, no miembro): ve, edita y lista asistentes; no recibe avisos ni cuenta en «sin responder» — Task 4.
4. **Cohorte de otra institución o inexistente** en el cuerpo: 422 `EVENT_COHORT_INVALID`, nada escrito — Task 3.
5. **Quitar la cohorte con «Todos» en una serie**: las futuras pasan a todo el curso, las pasadas siguen limitadas — Task 3.

---

### Task 1: Coste por usuario de `EventAudience` (backlog «Antes de 3C»)

**Files:**
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/catalog/Courses.java`, `backend/src/main/java/cloud/aulasvirtuales/lms/catalog/internal/CatalogService.java`
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/calendar/internal/EventAudience.java`
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/calendar/internal/EventAudienceTest.java` (nuevo, Mockito sin Spring, como `storage/internal/StorageConfigProviderTest`)
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/catalog/internal/CatalogFlowTest.java`

**Interfaces:**
- Produces: `boolean Courses.isHidden(UUID courseId)` — oculto estructuralmente (`!visible` o categoría ancestro oculta), sin permisos; `false` si no existe.

- [ ] **Step 1: Pruebas que fallan**
  - `EventAudienceTest.visibleCourseNeedsNoPerUserCheck`: `courses.isHidden(c)` = false, `enrollments.enrolledUserIds(c)` = [a, b, actor] ⇒ `recipients(row(c), actor)` = [a, b] y `verify(courses, never()).isHiddenFor(any(), any())`.
  - `EventAudienceTest.hiddenCourseChecksEachUser`: `isHidden` = true, `isHiddenFor(c, a)` = false, `isHiddenFor(c, b)` = true ⇒ `recipients(row(c), null)` = [a].
  - `EventAudienceTest.institutionEventGoesToActiveUsers`: `courseId` nulo ⇒ `users.activeUserIds()` sin el actor; `courses` sin interacciones.
  - `CatalogFlowTest`: un curso con `visible=false` y otro bajo una categoría oculta dan `isHidden` true; uno visible, false (bean `Courses` inyectado, bajo `TenantContext.runAs`).

  Run: `backend/mvnw -q -f backend/pom.xml test -Dtest='EventAudienceTest,CatalogFlowTest'` — Expected: FAIL (`isHidden` no existe).
- [ ] **Step 2: Implementar** `Courses.isHidden` en `CatalogService` (reusa `hiddenCategoryIds`) y en `EventAudience.recipients` la rama de curso: `courses.isHidden(c) ? enrolled.filter(!isHiddenFor) : enrolled`. Javadoc de `recipients` actualizado.
- [ ] **Step 3:** Run: `backend/mvnw -q -f backend/pom.xml test -Dtest='EventAudienceTest,CatalogFlowTest,CalendarJobsTest,AttendanceFlowTest'` — Expected: PASS.
- [ ] **Step 4: Commit** `perf(calendar): EventAudience solo comprueba la ocultación por usuario si el curso está oculto`.

---

### Task 2: V35 y la interfaz pública `Cohorts`

**Files:**
- Create: `backend/src/main/resources/db/migration/V35__event_cohort.sql`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/enrollment/Cohorts.java`, `backend/src/main/java/cloud/aulasvirtuales/lms/enrollment/CohortRef.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/enrollment/internal/CohortQueries.java` (JdbcClient, implementa `Cohorts`)
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/calendar/V35MigrationTest.java`, `backend/src/test/java/cloud/aulasvirtuales/lms/enrollment/internal/CohortQueriesTest.java`

**Interfaces:**
- Produces:
  - `record CohortRef(UUID id, String name)`
  - `interface Cohorts`: `Optional<CohortRef> find(UUID cohortId)`; `List<CohortRef> all()` (por nombre); `List<CohortRef> withAnyMember(Collection<UUID> userIds)` (cohortes con al menos uno de esos usuarios, por nombre; lista vacía sin consultar); `Set<UUID> cohortIdsOf(UUID userId)`; `List<UUID> memberIds(UUID cohortId)`; `Map<UUID, String> names(Collection<UUID> cohortIds)` (una consulta; vacío sin consultar).
  - Columnas `event.cohort_id`, `event_series.cohort_id`.

- [ ] **Step 1: Pruebas que fallan**
  - `V35MigrationTest` (patrón `V33MigrationTest`/`V34MigrationTest`, conexión del dueño filtrando por `tenant_id`): las dos columnas existen, son `uuid` nulas; sus FK apuntan a `cohort` con `confdeltype = 'n'` (SET NULL; usar `confdeltype::text`); los índices `event_cohort_idx` y `event_series_cohort_idx` existen; borrar la cohorte deja `cohort_id` nulo en el evento y en la serie (las filas siguen).
  - `CohortQueriesTest` (cohortes y miembros creados por `/api/tenant/cohorts` como `EnrollmentFlowTest`, consultas bajo `TenantContext.runAs`): `all()` por nombre; `find` de una cohorte de otra institución vacío; `withAnyMember([u1])` solo las cohortes de u1, y `withAnyMember([])` vacío; `cohortIdsOf(u1)`; `memberIds`; `names([c1, c2])`.

  Run: `backend/mvnw -q -f backend/pom.xml test -Dtest='V35MigrationTest,CohortQueriesTest'` — Expected: FAIL.
- [ ] **Step 2: Migración**

```sql
-- Calendario fase 3C: un evento o una serie pueden limitarse a una cohorte (spec 2026-10-16-calendario-fase-3-diseno §3C).
-- Borrar la cohorte no borra eventos: vuelven a verse en todo su ámbito.
ALTER TABLE event_series ADD COLUMN cohort_id uuid REFERENCES cohort(id) ON DELETE SET NULL;
ALTER TABLE event ADD COLUMN cohort_id uuid REFERENCES cohort(id) ON DELETE SET NULL;
CREATE INDEX event_series_cohort_idx ON event_series (cohort_id) WHERE cohort_id IS NOT NULL;
CREATE INDEX event_cohort_idx ON event (cohort_id) WHERE cohort_id IS NOT NULL;
```

- [ ] **Step 3: Implementar** `CohortRef`, `Cohorts` y `CohortQueries` (`@Component`, `@Transactional(readOnly = true)`, SQL sobre `cohort` / `cohort_member`; la RLS acota la institución).
- [ ] **Step 4:** Run: `backend/mvnw -q -f backend/pom.xml test -Dtest='V35MigrationTest,CohortQueriesTest,V33MigrationTest,V34MigrationTest,RlsInvariantTest,*Modul*'` — Expected: PASS (el orden del respaldo ya restaura `cohort` —enrollment, orden 60— antes que `event` —calendar, 80—).
- [ ] **Step 5: Commit** `feat(calendar): V35 cohort_id en event y event_series, e interfaz pública Cohorts`.

---

### Task 3: Escribir la cohorte (crear, editar, series) y verla en la vista

**Files:**
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/calendar/internal/EventStore.java` (Row + SQL + `setCohortFrom`), `SeriesStore.java` (`SeriesRow.cohortId`, `insert`, `setCohort`), `EventService.java`, `EventViews.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/calendar/internal/EventCohorts.java`
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/calendar/internal/web/EventRequests.java`, `web/CalendarController.java`
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/shared/error/ErrorCode.java`, `backend/src/main/resources/messages.properties`, `messages_en.properties`
- Modify (constructores de `EventStore.Row`): `AttendanceStoreTest`, `CalendarJobsTest`, `EventStoreTest`, `IcsWriterTest`, `SeriesStoreTest` (y cualquier otro `new EventStore.Row(` que encuentre `grep`)
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/calendar/internal/web/EventCohortFlowTest.java`

**Interfaces:**
- Consumes: `Cohorts` (Task 2), `Enrollments.enrolledUserIds`.
- Produces:
  - `EventStore.Row` gana el último componente `UUID cohortId` (con `withCohort(UUID)`); `int EventStore.setCohortFrom(UUID seriesId, Instant from, UUID cohortId)` (todas las de la serie con `starts_at >= from`, desprendidas incluidas).
  - `SeriesStore.SeriesRow` gana `UUID cohortId`; `insert(..., UUID cohortId)`; `void setCohort(UUID seriesId, UUID cohortId)`.
  - `EventService.Spec` gana `CohortChange cohort` (nulo = sin cambio); `public record CohortChange(UUID cohortId)` (`cohortId` nulo = sin cohorte).
  - `EventCohorts`: `List<CohortRef> eligible(UUID courseId)` (con permisos de R5) y `UUID requireValid(UUID courseId, UUID cohortId)` (R3; nulo pasa).
  - `EventViews.CohortView(UUID id, String name)`; `EventView` gana el último campo `CohortView cohort`.
  - `ErrorCode.EVENT_COHORT_INVALID` (422, `error.event.cohort-invalid`): es «La cohorte no es válida para este evento.», en «The cohort is not valid for this event.».
  - HTTP: `Create` y `Update` ganan `AudienceBody audience` (`record AudienceBody(UUID cohortId)`; ausente = sin cambio en `Update` y sin cohorte en `Create`); `GET /api/tenant/calendar/cohorts?courseId=` → `[{ id, name }]`.

- [ ] **Step 1: Pruebas que fallan** — `EventCohortFlowTest` (montaje como `AttendanceFlowTest`: reloj fijo, profesor y dos alumnos matriculados, una cohorte «Turno noche» con un alumno y otra «Vacía» sin matriculados del curso, limpieza del tenant en `@AfterEach`):
  - `createWithCohortShowsItInTheView`: crear con `"audience":{"cohortId":…}` ⇒ 201 y `$.cohort.name` = «Turno noche»; sin `audience` ⇒ `$.cohort` nulo.
  - `invalidCohortsAre422` (Review Focus 4): id aleatorio, la cohorte «Vacía» en el curso y una cohorte de otra institución ⇒ 422 `EVENT_COHORT_INVALID` y ningún evento creado.
  - `patchChangesAndClearsTheCohort`: PATCH con `audience` cambia; con `"audience":{"cohortId":null}` la quita; sin `audience` no la toca.
  - `seriesCopiesTheCohortAndAllChangesTheFuture` (R2, Review Focus 5): serie semanal de 4 con cohorte ⇒ las 4 la tienen; con el reloj tras la primera, desprender la tercera y quitar la cohorte con `scope=ALL` desde la segunda ⇒ la primera la conserva, segunda a cuarta (incluida la desprendida) quedan sin cohorte, y la serie también (comprobar `event_series.cohort_id` con el superusuario).
  - `thisScopeCannotChangeASeriesCohort` (R1): PATCH `scope=THIS` con `audience` en una ocurrencia ⇒ 422 `EVENT_SCOPE_INVALID`.
  - `eligibleCohorts` (R5): con `courseId`, el profesor recibe solo «Turno noche»; un alumno 403; un ajeno 404; sin `courseId`, el administrador recibe todas por nombre y el profesor 403.

  Run: `backend/mvnw -q -f backend/pom.xml test -Dtest=EventCohortFlowTest` — Expected: FAIL.
- [ ] **Step 2: Implementar.** `cohort_id` en `SELECT`/`insert`/`update`/`map` de `EventStore` y `SeriesStore`; `EventService`: `create` y `createSeries` validan con `EventCohorts.requireValid` y guardan la cohorte en la fila y en la serie; `insertOccurrence` y `copyEdited` copian `cohortId`; `update` con `scope=THIS` y `p.cohort() != null` en una ocurrencia de serie ⇒ `EVENT_SCOPE_INVALID`; en `updateSeries`, si `p.cohort() != null`, validar, `seriesStore.setCohort` y `store.setCohortFrom(series, now, cohort)` antes de desplazar o regenerar (la editada recibe la cohorte por `applyChanges`); `convertToSeries` pasa la cohorte a la serie; `views` resuelve los nombres con `Cohorts.names` en una consulta por lista. `CalendarController` expone las elegibles.
- [ ] **Step 3:** Run: `backend/mvnw -q -f backend/pom.xml test -Dtest='EventCohortFlowTest,EventFlowTest,EventSeriesFlowTest,CalendarQueryFlowTest,AttendanceFlowTest,EventStoreTest,SeriesStoreTest,IcsWriterTest,CalendarJobsTest,AttendanceStoreTest'` — Expected: PASS.
- [ ] **Step 4: Commit** `feat(calendar): cohorte del evento y de la serie, elegibles y validación`.

---

### Task 4: La audiencia por cohorte en un solo sitio (ver, listar, avisar, asistir)

**Files:**
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/calendar/internal/EventAudience.java`, `EventAccess.java`, `CalendarQueryService.java`, `EventService.java` (`views`), `AttendanceService.java`
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/calendar/internal/web/CohortAudienceFlowTest.java`, `EventAudienceTest.java` (Task 1)

**Interfaces:**
- Consumes: `Cohorts.cohortIdsOf`, `Cohorts.memberIds` (Task 2); `Row.cohortId` (Task 3).
- Produces:
  - `record EventAudience.Viewer(UUID userId, Set<UUID> cohorts)`; `boolean EventAudience.includes(EventStore.Row e, Viewer v)` — la cohorte primero (si la hay y no está en `v.cohorts`, false); de institución, true; de curso, curso no oculto para él y matrícula vigente. Único predicado de audiencia.
  - `recipients(e, exceptActor)` limitado a `Cohorts.memberIds(e.cohortId())` cuando hay cohorte.
  - `EventAudience` gana `Cohorts` en su constructor (actualizar `EventAudienceTest`).
  - `EventAudience.Viewer EventAccess.viewer()` (una consulta); `boolean canSee(Row e, Viewer v)` = el curso existe y (`audience.includes(e, v)` o `canEdit(e)`); `canSee(Row e)` delega con `viewer()`; `isAudience(Row e, Viewer v)` delega en `includes`.
  - `CalendarQueryService.rows` y `EventService.views` calculan el `Viewer` una vez (en `views`, la audiencia se memoriza por curso y cohorte).

- [ ] **Step 1: Pruebas que fallan** — `CohortAudienceFlowTest` (`@MockitoBean Notifications` y `@MockitoBean CalendarClock` como `CalendarJobsTest`; profesor matriculado fuera de la cohorte, alumna en la cohorte, alumno fuera):
  - `onlyCohortMembersSeeACourseEvent`: la alumna lo ve en `/calendar`, en `upcoming`, por id y en `.ics`; el alumno fuera no lo ve en las listas y recibe 404 por id, en `.ics`, en `.ics?scope=ALL` de la serie y en `PUT …/attendance`; el profesor lo ve (R4).
  - `noticesGoOnlyToTheCohort` (R4, Review Focus 3): el aviso de alta, el recordatorio (`jobs.tick`) y la cancelación llevan solo a la alumna; `/attendees` del profesor cuenta 1 en `noResponse` y el profesor tiene `canRespond` false.
  - `institutionEventWithCohort`: un miembro sin matrícula lo ve; un no miembro 404; el administrador (`event:manage`) lo ve.
  - `membershipChangesApplyAtOnce` (Review Focus 1): añadir al alumno a la cohorte lo hace visible en la siguiente consulta; quitarlo lo oculta y el siguiente recordatorio no le llega.
  - `deletingTheCohortOpensTheEvent` (Review Focus 2): `DELETE /api/tenant/cohorts/{id}` ⇒ el evento y la serie quedan con `cohort` nulo y el alumno fuera los ve; una regeneración posterior («Todos» con otro día) crea ocurrencias sin cohorte.
  - `listsDoNotQueryCohortsPerEvent` (R7): con 3 eventos de cohorte en el rango, `@MockitoSpyBean Cohorts` ⇒ `cohortIdsOf` 1 vez y `names` 1 vez por `GET /api/tenant/calendar`.
  - `EventAudienceTest`: `includes` con cohorte ajena false aunque esté matriculado; `recipients` con cohorte = intersección con `memberIds`.

  Run: `backend/mvnw -q -f backend/pom.xml test -Dtest='CohortAudienceFlowTest,EventAudienceTest'` — Expected: FAIL.
- [ ] **Step 2: Implementar** lo de Interfaces; `AttendanceService.requireOpen` usa `isAudience(e, access.viewer())`.
- [ ] **Step 3:** Run: `backend/mvnw -q -f backend/pom.xml test` (suite completa) — Expected: PASS salvo los intermitentes conocidos (LedgerServiceTest, MemberLifecycleTest.aRefund…, MailDispatcherTest.closeWaits…, BillingReconcilerTest), reejecutados solos si fallan.
- [ ] **Step 4: Commit** `feat(calendar): la audiencia por cohorte decide ver, listas, avisos y asistencia`.

---

### Task 5: Frontend — tipos, cliente y etiqueta de la cohorte

**Files:**
- Modify: `frontend/src/lib/calendar/types.ts`, `api.ts`, `api.test.ts`, `hooks.ts`
- Modify: `frontend/src/app/tenant/(app)/courses/[id]/calendar/event-card.tsx` (`EventOrigin`), `event-card.test.tsx`, `fixtures.ts`
- Modify: `frontend/messages/es.json`, `en.json`

**Interfaces:**
- Produces: `interface CohortOption { id: string; name: string }`; `EventView.cohort: CohortOption | null`; `EventInput.audience?: { cohortId: string | null }`; `calendarApi.eligibleCohorts(courseId: string | null)` → `GET tenant/calendar/cohorts[?courseId=]`; `useEligibleCohorts(courseId: string | null, enabled: boolean)` (clave `calendarKey('cohorts', courseId)`); claves `calendar.cohortOnly` («Solo para {name}» / «Only for {name}»), `calendar.form.audience` («Para» / «For»), `form.audienceCourse` («Todo el curso» / «The whole course»), `form.audienceInstitution` («Toda la institución» / «The whole institution»), `form.audienceCohort` («Una cohorte» / «One cohort»), `form.cohort` («Cohorte» / «Cohort»), `form.cohortRequired` («Elige una cohorte» / «Choose a cohort»), `errors.EVENT_COHORT_INVALID` («La cohorte no es válida para este evento.» / «The cohort is not valid for this event.»).

- [ ] **Step 1: Pruebas que fallan** — `api.test.ts`: `eligibleCohorts('c1')` pide `/bff/tenant/calendar/cohorts?courseId=c1` y `eligibleCohorts(null)` `/bff/tenant/calendar/cohorts`; `event-card.test.tsx`: con `cohort: { id: 'k1', name: 'Turno noche' }` se ve «Solo para Turno noche»; sin cohorte, no. Fixture `event(...)` con `cohort: null`.
- [ ] **Step 2: Implementar**; la etiqueta es un `Badge` en `EventOrigin` (así sale en la tarjeta y el detalle).
- [ ] **Step 3:** desde `frontend/` con Node 24: `pnpm exec vitest run && pnpm exec tsc --noEmit && pnpm lint && pnpm build` — Expected: verde y «✔ Presupuesto OK» con `/tenant/courses/[id]` ≤ 315 KB; si pasa, `DONE_WITH_CONCERNS` con la cifra (no subir la excepción).
- [ ] **Step 4: Commit** `feat(calendar): cohorte en la vista del evento y etiqueta en la tarjeta y el detalle`.

---

### Task 6: Frontend — «Para» en el diálogo del evento

**Files:**
- Modify: `frontend/src/app/tenant/(app)/courses/[id]/calendar/event-form.ts`, `event-dialog.tsx`, `event-dialog.test.tsx`

**Interfaces:**
- Consumes: `useEligibleCohorts`, `CohortOption`, `EventInput.audience`, claves de Task 5.
- Produces: `EventDraft` gana `audience: 'ALL' | 'COHORT'` y `cohortId: string` (`''` sin elegir); `validateDraft` da `errors.cohortId = 'form.cohortRequired'` si `COHORT` sin cohorte y añade `audience: { cohortId }` a la entrada (`null` con `ALL`).

- [ ] **Step 1: Pruebas que fallan** (`event-dialog.test.tsx`, mismo `fetch` simulado del fichero, con `/calendar/cohorts` devolviendo «Turno noche»):
  - Crear con «Una cohorte» y «Turno noche» envía `audience: { cohortId }`; con «Todo el curso», `audience: { cohortId: null }`.
  - «Una cohorte» sin elegir muestra «Elige una cohorte» y no envía nada.
  - Sin cohortes elegibles no se muestra «Para» (y en `/calendar`, el texto de la primera opción es «Toda la institución»).
  - Editar sin tocar la cohorte no manda `audience`; cambiarla sí.
  - En una ocurrencia de serie, con «Solo este evento» el selector está deshabilitado (R1) y con «Todos» se habilita.
  - Editar un evento cuya cohorte ya no está en las elegibles la muestra seleccionada (se añade a las opciones).
  - El 422 `EVENT_COHORT_INVALID` muestra su texto (añadirlo a `KNOWN_ERRORS`).

  Run: `pnpm exec vitest run "src/app/tenant/(app)/courses/[id]/calendar/event-dialog.test.tsx"` — Expected: FAIL.
- [ ] **Step 2: Implementar**: `RadioGroup` «Para» + `Select` de cohortes junto a «Repetir», deshabilitados como él con `series && scope === 'THIS'`; el diff de edición compara `cohortId` con `event.cohort?.id ?? null`.
- [ ] **Step 3:** `pnpm exec vitest run && pnpm exec tsc --noEmit && pnpm lint && pnpm build` — Expected: verde; presupuesto igual que tras la Task 5 (el diálogo es diferido).
- [ ] **Step 4: Commit** `feat(calendar): «Para: todo el curso o una cohorte» en el diálogo del evento`.

---

### Task 7: Documentación — ADR-0079, despliegue §31 y memoria

**Files:**
- Create: `memory/decisions/0079-calendario-fase-3c-audiencia-por-cohorte.md`
- Modify: `memory/decisions/README.md`, `memory/00-index.md`, `memory/context/estado-actual.md`, `memory/knowledge/aprendizajes.md`, `memory/tasks/backlog.md` (marcar el «Antes de 3C» y `[x]` 3C), `docs/deploy.md` (§31)

- [ ] **Step 1: ADR-0079** (properties `tipo: adr`, `estado: aceptada`, `fecha`, `tags`; estructura de ADR-0076; wikilinks a 0072, 0074, 0075, 0076): V35 y el SET NULL; `Cohorts`; `EventAudience` como único predicado y el `Viewer`; R1–R7 con su coste; el riesgo de confidencialidad de la spec (si una institución usa cohortes como límite de confidencialidad, cambiar a `ON DELETE CASCADE` o bloquear el borrado); cifras de pruebas y presupuesto.
- [ ] **Step 2: §31** con la estructura de §29: cabecera «sin fusionar ni desplegar» (Flyway 34 → 35); 30.1 respaldo `pre-v35-<fecha>.dump` y ensayo en `aulas_v35test` comprobando con el rol dueño las dos columnas, sus FK con `confdeltype = 'n'`, los dos índices y que el recuento de `event` y `event_series` no cambia y ninguna fila tiene cohorte; 30.2 backend primero y Workers después (comandos de §28.1); 30.3 humo (crear para una cohorte, ver como miembro y no verlo como ajeno, aviso solo a la cohorte, borrar la cohorte y verlo abierto); 30.4 reversión (solo código: Workers primero; esquema solo si ninguna fila tiene `cohort_id`: `ALTER TABLE event DROP COLUMN cohort_id; ALTER TABLE event_series DROP COLUMN cohort_id; DELETE FROM flyway_schema_history WHERE version = '35';` en una transacción con la guarda `DO $$ … RAISE EXCEPTION`).
- [ ] **Step 3: Memoria** como en 3B (estado-actual con `actualizado`, índice, aprendizajes, backlog con los menores que dejen las revisiones).
- [ ] **Step 4: Commit** `docs(calendar): fase 3C (audiencia por cohorte), ADR-0079 y despliegue §31`.
