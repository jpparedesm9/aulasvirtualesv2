# Gamificación del foro (insignias privadas) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Un estudiante gana tres insignias privadas (`FIRST_PARTICIPATION`, `ON_TIME_5`, `ACCEPTED_ANSWER`) por su conducta en las actividades del foro, recibe un aviso en la campana y las ve en su perfil; el docente las ve por estudiante en el informe de participación.

**Architecture:** El módulo `forum` publica dos eventos públicos (`ActivityPostPublished`, `AnswerAccepted`) en su paquete raíz; un módulo nuevo `gamification` los escucha con un `@EventListener` que, tras el commit, concede la insignia en una transacción nueva (patrón de `MaterialService.onVideoStatusChanged`, **no** `@TransactionalEventListener`). Dos tablas nuevas (`badge_award`, `activity_mark`, V20) con RLS forzada. El informe de participación no cambia en el backend: el frontend pide las insignias aparte y añade una columna.

**Tech Stack:** Spring Boot 4 / Java 21 / Spring Modulith, PostgreSQL 17 con RLS, Flyway, JdbcClient, Testcontainers; Next.js 16 BFF, TanStack Query v5, next-intl es/en, Vitest + axe.

**Spec:** `docs/superpowers/specs/2026-10-12-gamificacion-diseno.md` (autoridad; este plan es su argumento). Rama `feature/gamificacion`. Patrones a seguir: `forum/internal/ActivityJobs` (transacciones, aislamiento de fallos), `forum/internal/ForumNotificationTypes` + `ForumNotifier` (avisos), `V19__forum_activity.sql` (RLS), `RlsInvariantTest.EXPECTED`.

## Global Constraints

- Última migración existente: V19 → la nueva es **V20**, solo aditiva (dos tablas nuevas, sin tocar tablas existentes).
- Catálogo fijo: `FIRST_PARTICIPATION`, `ON_TIME_5` (umbral **5**, constante de código), `ACCEPTED_ANSWER`. Cada insignia se gana **una sola vez por persona** (`UNIQUE (user_id, badge_code)`), nunca se revoca.
- `forum` **no** depende de `gamification` (sin ciclo en Spring Modulith); `ModularityTest` debe pasar. API pública de `gamification` en su paquete raíz, implementación en `internal`.
- Los eventos solo se emiten para espacios `ACTIVITY` (no el muro) y solo cuando el autor **no** modera (`!ctx.canModerate()`); `onTime` = `due_at` existe y `created_at <= due_at`; sin `due_at`, `onTime = false`.
- Entrega: `@EventListener` + `TransactionSynchronization.afterCommit` + transacción nueva (`REQUIRES_NEW`) con el contexto de institución vigente; sin sincronización activa se ejecuta de inmediato en transacción nueva. **Prohibido** `@TransactionalEventListener` (la tabla `event_publication` no existe: el commit fallaría). Un fallo del otorgamiento se captura, se registra solo la clase de la excepción y **no** afecta al mensaje del estudiante.
- Aviso `gamification.badge-earned`: modo `IN_APP`, no obligatorio; enlace `/profile#badges`; la insignia y su aviso van en la **misma** transacción nueva (un fallo del aviso revierte la insignia).
- RLS forzada en las dos tablas (`tenant_id = app_current_tenant()`); ambas entran en `RlsInvariantTest.EXPECTED`.
- `GET /gamification/me/badges`: solo las propias, `userId` siempre de la sesión. Vista del docente: `forum:moderate` o `course:update` en el curso, 404 si el curso no existe o es de otra institución, solo estudiantes del curso (`Enrollments.enrolledStudentIds`), máximo 5 000, sin correos.
- Frontend: paridad es/en completa (prueba existente), axe en las dos superficies, `isError` de TanStack v5 puede coexistir con datos (no ocultar el resto de la pantalla), presupuesto de bundle 300 KB por ruta (el perfil hoy 275 KB, participación 244 KB, `/tenant/admin/site` 298 KB no se toca; el gate cuenta los chunks de `next/dynamic`).
- Mensajes de error/texto: `Messages` devuelve la clave si falta el texto → toda clave nueva en `es` y `en`.
- Sin puntos, niveles, tablas de posiciones, insignias visibles a compañeros, correo, ni reconciliación (fuera de alcance, en el backlog).

## Review Focus

Entradas y fallos que la spec implica pero ninguna prueba obvia cubre (cada línea tiene su prueba en la tarea indicada):

1. **Un fallo al conceder (excepción, aviso que falla) no puede dejar sin publicar ni revertir el mensaje del foro**: el endpoint sigue devolviendo 201 y el mensaje existe (T3).
2. **Contexto de institución tras el commit**: el otorgamiento en la transacción nueva debe ver/escribir solo su institución (RLS); un evento de la institución A nunca crea filas en B (T3).
3. **Carrera de dos actividades simultáneas del mismo estudiante**: dos transacciones que registran su 4.ª y 5.ª marca a la vez no deben dejar `ON_TIME_5` sin conceder (bloqueo asesor por usuario) (T3).
4. **Un docente o moderador nunca gana insignias**, ni por publicar ni por tener una respuesta aceptada si modera (T2/T3).
5. **Actividad cerrada, curso terminado, actividad o mensaje borrado/oculto después**: lo ganado se conserva; borrar un usuario borra sus filas (T1/T3).

---

### Task 1: Migración V20 e invariantes de RLS

**Files:**
- Create: `backend/src/main/resources/db/migration/V20__gamification.sql`, `backend/src/test/java/cloud/aulasvirtuales/lms/gamification/V20MigrationTest.java`
- Modify: `backend/src/test/java/cloud/aulasvirtuales/lms/RlsInvariantTest.java` (añadir `badge_award`, `activity_mark` a `EXPECTED`)

**Interfaces:**
- Produces: tabla `badge_award(id uuid pk default gen_random_uuid(), tenant_id → tenant ON DELETE CASCADE, user_id → app_user ON DELETE CASCADE, badge_code text CHECK IN ('FIRST_PARTICIPATION','ON_TIME_5','ACCEPTED_ANSWER'), awarded_at timestamptz NOT NULL default now(), course_id uuid NULL, space_id uuid NULL)` con `UNIQUE (user_id, badge_code)`; tabla `activity_mark(tenant_id → tenant ON DELETE CASCADE, user_id → app_user ON DELETE CASCADE, space_id uuid NOT NULL, on_time boolean NOT NULL, first_post_at timestamptz NOT NULL, PRIMARY KEY (user_id, space_id))`; índice parcial `activity_mark_on_time_idx ON activity_mark(user_id) WHERE on_time`. Ambas con `ENABLE` + `FORCE ROW LEVEL SECURITY` y política `tenant_isolation` (USING y WITH CHECK `tenant_id = app_current_tenant()`), igual que `forum_activity` en V19. Sin FK a tablas de `forum`/`material` (la actividad puede borrarse y la insignia permanece).

- [ ] **Step 1: Write the failing tests** — `V20MigrationTest`: `badgeAwardRejectsUnknownCode`, `badgeAwardIsUniquePerUserAndCode`, `activityMarkIsUniquePerUserAndSpace`, `deletingTheUserDeletesBadgesAndMarks`, `deletingTheActivitySpaceKeepsBadgesAndMarks` (sin FK al foro), `rlsHidesOtherTenantsRows` (dos instituciones). Añadir las dos tablas a `RlsInvariantTest.EXPECTED`.
- [ ] **Step 2: Run** `cd backend && ./mvnw -q test -Dtest='V20MigrationTest,RlsInvariantTest'` → FAIL (tablas inexistentes).
- [ ] **Step 3: Implement** `V20__gamification.sql` con la forma de V19 (comentario de cabecera citando la spec §3).
- [ ] **Step 4: Run** los mismos tests → PASS.
- [ ] **Step 5: Commit** `feat(gamificacion): migración V20 con insignias y marcas de actividad`.

---

### Task 2: El foro publica los eventos

**Files:**
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/forum/ActivityPostPublished.java`, `.../forum/AnswerAccepted.java`; Test: `backend/src/test/java/cloud/aulasvirtuales/lms/forum/internal/web/ForumGamificationEventsTest.java`
- Modify: `forum/internal/ForumTopicService.java` (`create` y `reply` del espacio), `forum/internal/AcceptanceService.java` (`accept`); inyectar `ApplicationEventPublisher`.

**Interfaces:**
- Produces (paquete raíz `cloud.aulasvirtuales.lms.forum`, públicos): `record ActivityPostPublished(UUID userId, UUID courseId, UUID spaceId, UUID postId, boolean onTime)` y `record AnswerAccepted(UUID authorId, UUID accepterId, UUID courseId, UUID spaceId, UUID postId)`. Se publican con `ApplicationEventPublisher.publishEvent` dentro de la transacción del servicio.
- Reglas: `ActivityPostPublished` solo si `ctx.space().kind() == ACTIVITY` y `!ctx.canModerate()`; `onTime = due_at != null && !createdAt.isAfter(due_at)` (usar `ActivityDeadlines`/la fila de `ActivityStore`; sin `due_at` → `false`). `AnswerAccepted` solo cuando cambia la marca (dentro del `if (!post.accepted())`), con `post.authorId()` (puede ser `null` si la cuenta se borró → no se publica).
- Consumes: `ForumAccess.Ctx`, `SpacePolicies.activityOf(spaceId)` (da `ActivityStore.Row` con `dueAt`), `ForumClock`.

- [ ] **Step 1: Write the failing tests** (con `ApplicationEvents`/`@RecordApplicationEvents` de Spring Test, endpoints reales): `topicInActivityPublishesPostEvent`, `replyInActivityPublishesPostEvent`, `wallPostPublishesNothing`, `moderatorPostPublishesNothing`, `onTimeIsTrueUntilDueAtInclusive` (`created_at == due_at` → true, `+1 µs` → false), `noDueDateMeansNotOnTime`, `acceptingPublishesAnswerAccepted`, `acceptingTheAlreadyAcceptedPostPublishesNothing`, `acceptedPostWithDeletedAuthorPublishesNothing`, `eventsAreNotPublishedWhenTheRequestFails` (política 409/403 → ningún evento).
- [ ] **Step 2: Run** `cd backend && ./mvnw -q test -Dtest='ForumGamificationEventsTest'` → FAIL.
- [ ] **Step 3: Implement** los dos records y la publicación en los tres puntos; sin lógica de insignias en `forum`.
- [ ] **Step 4: Run** el test nuevo y el paquete `forum` + `ModularityTest` + `RlsInvariantTest` → PASS (ningún comportamiento existente cambia).
- [ ] **Step 5: Commit** `feat(foro): eventos de participación y de respuesta aceptada`.

---

### Task 3: Núcleo de `gamification`: concesión, aviso y escucha

**Files:**
- Create (todo bajo `backend/src/main/java/cloud/aulasvirtuales/lms/gamification/`): `package-info.java`, `BadgeCode.java` (enum público), `internal/BadgeStore.java`, `internal/BadgeAwarding.java`, `internal/BadgeEventListener.java`, `internal/GamificationNotificationTypes.java`; textos en `messages*.properties`; Test: `backend/src/test/java/cloud/aulasvirtuales/lms/gamification/internal/BadgeAwardingTest.java`, `GamificationFlowTest.java`

**Interfaces:**
- Consumes: `forum.ActivityPostPublished`, `forum.AnswerAccepted` (Task 2); `Notifications.publish(NotificationRequest)` y `NotificationTypes` (módulo `notification`); tablas de Task 1; `PlatformTransactionManager` para el `TransactionTemplate` `REQUIRES_NEW`.
- Produces: `enum BadgeCode { FIRST_PARTICIPATION, ON_TIME_5, ACCEPTED_ANSWER }` (público); `BadgeStore` (JdbcClient): `boolean insertAward(UUID user, BadgeCode code, UUID courseId, UUID spaceId)` (`INSERT … ON CONFLICT (user_id, badge_code) DO NOTHING`, devuelve si insertó), `void insertMark(UUID user, UUID spaceId, boolean onTime, Instant at)` (`ON CONFLICT DO NOTHING`), `int countOnTimeMarks(UUID user)`, `void lockUser(UUID user)` (`pg_advisory_xact_lock(hashtextextended('badge:'||user, 0))`); `BadgeAwarding`: `void onPost(ActivityPostPublished e)` → bloquea al usuario, inserta la marca, concede `FIRST_PARTICIPATION` y, si `countOnTimeMarks >= 5`, `ON_TIME_5`; `void onAccepted(AnswerAccepted e)` → ignora si `authorId.equals(accepterId)`, concede `ACCEPTED_ANSWER`; cada concesión nueva publica `NotificationRequest("gamification.badge-earned", [user], null, courseId, [badgeCode], "/profile#badges")` en la misma transacción. Tipo registrado: `NotificationType("gamification.badge-earned", IN_APP, false)`; textos `notification.gamification.badge-earned.{title,body,email.subject,email.body,pref.label,pref.description}` en es/en (el título/cuerpo usan el nombre localizado de la insignia: resolver el nombre a partir del código con claves `gamification.badge.<CODE>.name` es/en en el mismo `messages`).
- `BadgeEventListener`: `@EventListener` para ambos eventos; con sincronización activa registra `afterCommit` y ejecuta el otorgamiento en transacción `REQUIRES_NEW`; sin sincronización, lo ejecuta de inmediato en transacción nueva; captura `RuntimeException`, registra solo `e.getClass().getSimpleName()` y el id del evento.

- [ ] **Step 1: Write the failing tests** — `BadgeAwardingTest`/`GamificationFlowTest` (Testcontainers, flujo real con endpoints del foro donde se pueda): `firstPostAwardsFirstParticipationOnceAndNotifiesOnce`, `twoIdenticalEventsGiveOneBadgeAndOneNotice`, `fourOnTimeActivitiesAreNotEnoughFifthAwardsOnTime5`, `secondPostInSameActivityDoesNotAddAMark`, `firstPostLateThenOnTimeDoesNotCount`, `activityWithoutDueDateParticipatesButNotOnTime`, `acceptedAnswerAwardsOnlyForAnotherAccepter`, `selfAcceptanceAwardsNothing`, `onlyTheFirstAcceptedAnswerNotifies`, `moderatorNeverEarns` (el evento no llega), `deletingPostOrActivityKeepsBadges`, `forumRequestStillSucceedsWhenAwardingFails` (forzar el fallo del aviso: la API del foro responde 201 y el mensaje existe; no queda insignia), `eventFromTenantANeverWritesInTenantB`, `simultaneousFourthAndFifthMarkStillAwardsOnTime5` (dos hilos con el mismo usuario en dos actividades; el bloqueo asesor serializa), `notificationTypeRegisteredInAppNotMandatory`, `textsCompleteInSpanishAndEnglish` (la prueba de completitud existente cubre el tipo y las claves de nombre de insignia).
- [ ] **Step 2: Run** `cd backend && ./mvnw -q test -Dtest='BadgeAwardingTest,GamificationFlowTest,NotificationMessagesCompletenessTest'` → FAIL.
- [ ] **Step 3: Implement** el módulo siguiendo `ActivityJobs` para transacciones y aislamiento; mirar `MaterialService.onVideoStatusChanged` para el patrón `afterCommit` + `REQUIRES_NEW` y cómo conserva el contexto de institución (el mismo hilo); sin dependencia de `forum.internal`.
- [ ] **Step 4: Run** los tests anteriores + `ModularityTest` + `RlsInvariantTest` + paquete `forum` → PASS.
- [ ] **Step 5: Commit** `feat(gamificacion): concesión de insignias por eventos del foro`.

---

### Task 4: API de insignias

**Files:**
- Create: `gamification/Badges.java` (API pública, raíz), `gamification/internal/BadgeService.java`, `gamification/internal/web/GamificationController.java`; Test: `gamification/internal/web/GamificationApiTest.java`
- Modify: `BadgeStore` (lecturas)

**Interfaces:**
- Produces HTTP (bajo `/api/tenant/…`, como los demás controladores; el BFF añade `/bff/tenant/…`): `GET /api/tenant/gamification/me/badges` → `{items:[{code, earned, awardedAt|null, progress:{current,target}|null}]}` en el orden del catálogo; `progress` solo en `ON_TIME_5` (`current = min(marcas a tiempo, 5)`, `target = 5`). `GET /api/tenant/courses/{courseId}/gamification/students` → `{items:[{userId, badges:[codes]}]}` con los estudiantes del curso (`Enrollments.enrolledStudentIds`, máximo 5 000, orden estable por `userId`), exige `forum:moderate` o `course:update` (misma comprobación que el informe de participación: estudiar `ParticipationService`/`ForumAccess` y `Permissions`), 403 si autenticado sin permiso, 404 si el curso no existe o es de otra institución. `Badges` (interfaz pública mínima) expone lo que otro módulo necesite leer; si nada lo necesita, no se crea (YAGNI) y se documenta.
- Consumes: `BadgeStore`, `Enrollments`, `Permissions`.

- [ ] **Step 1: Write the failing tests:** `meReturnsCatalogWithEarnedAndProgress`, `meNeverReturnsOthersBadges`, `progressCapsAtTarget`, `studentsViewRequiresModerateOrCourseUpdate` (403 estudiante), `studentsViewOfOtherTenantCourseIs404`, `studentsViewListsOnlyEnrolledStudentsOfThatCourse`, `studentsViewContainsNoEmails`, `studentsViewIsStablyOrdered`, `unauthenticatedIs401`.
- [ ] **Step 2: Run** → FAIL. **Step 3: Implement.** **Step 4: Run** `GamificationApiTest` + paquete `gamification` + `ModularityTest` + `RlsInvariantTest` → PASS.
- [ ] **Step 5: Commit** `feat(gamificacion): API de insignias propias y vista del docente`.

---

### Task 5: Frontend — cliente y sección «Mis insignias» en el perfil

**Files:**
- Create: `frontend/src/lib/gamification/{types.ts,api.ts,hooks.ts,keys.ts}` (+ pruebas junto a cada archivo), `frontend/src/app/tenant/(app)/profile/badges-section.tsx` (+ `.test.tsx`)
- Modify: `frontend/src/app/tenant/(app)/profile/lazy-forms.tsx` (o el archivo `lazy` equivalente: importar la sección con `next/dynamic`), `profile/page.tsx` (montar la sección con ancla `id="badges"`), `frontend/messages/{es,en}.json` (`gamification.*`)

**Interfaces:**
- Consumes: `GET /gamification/me/badges` vía BFF (Task 4); convenciones de `lib/community/{api,hooks,keys}.ts` para el cliente y las claves.
- Produces: tipos `BadgeCode`, `BadgeDto {code, earned, awardedAt, progress}`; hook `useMyBadges()`; `BadgesSection` (3 tarjetas: ganada = nombre + fecha; bloqueada = nombre + pista de cómo ganarla; `ON_TIME_5` bloqueada muestra «n de 5» con texto y `role="progressbar"` + `aria-valuenow/min/max`); textos es/en: nombres y pistas de las tres insignias, estado ganada/bloqueada, título «Mis insignias»; si `isError` con datos, mostrar los datos y un aviso discreto; sin datos y con error, un `Alert` con reintento.

- [ ] **Step 1: Write the failing tests:** `showsEarnedBadgeWithDate`, `showsLockedBadgeWithHint`, `onTime5ShowsProgressAsTextAndProgressbar`, `errorDoesNotHideTheRestOfTheProfile` (el perfil renderiza el resto aunque la sección falle), `keepsDataWhenARefetchFails`, `hasNoAxeViolations`, hooks: `usesBffRouteAndKey`; paridad es/en (prueba existente).
- [ ] **Step 2: Run** `cd frontend && npx vitest run src/lib/gamification "src/app/tenant/(app)/profile"` → FAIL.
- [ ] **Step 3: Implement** (sección tras `next/dynamic`, sin tocar los formularios existentes).
- [ ] **Step 4: Run** pruebas, `npx tsc --noEmit`, `npx eslint .`, i18n y `npm_config_engine_strict=false pnpm build` (anotar el peso de `/tenant/profile`; límite 300 KB) → PASS.
- [ ] **Step 5: Commit** `feat(gamificacion): sección «Mis insignias» en el perfil`.

---

### Task 6: Frontend — columna «Insignias» en la participación del docente

**Files:**
- Create: `frontend/src/lib/gamification/students.ts` (+ prueba)
- Modify: `frontend/src/app/tenant/(app)/courses/[id]/community/activities/[itemId]/participation/participation-view.tsx` (+ `participation-view.test.tsx`), `frontend/messages/{es,en}.json`

**Interfaces:**
- Consumes: `GET /courses/{courseId}/gamification/students` (Task 4); `ParticipationRow` (`userId`) existente; claves/`useInfiniteQuery` del informe.
- Produces: hook `useCourseBadges(courseId)` (una petición por pantalla, no por página del informe); columna `<TableHead>Insignias</TableHead>` con, por fila, las insignias del estudiante como etiquetas con texto (nombre localizado; vacío → «—»); si la petición falla (o está cargando) la tabla se muestra igual **sin romperse** y aparece un aviso discreto de que las insignias no están disponibles; sin duplicar el informe.

- [ ] **Step 1: Write the failing tests:** `showsBadgesPerStudent`, `studentWithoutBadgesShowsDash`, `badgesFailureKeepsTheTableAndWarns`, `badgesRequestIsMadeOncePerScreenNotPerPage`, `columnHeaderAndCellsAreAccessible` (axe), `rowsLoadedLaterGetTheirBadgesFromTheSameResponse`.
- [ ] **Step 2: Run** `cd frontend && npx vitest run "src/app/tenant/(app)/courses/[id]/community/activities" src/lib/gamification` → FAIL.
- [ ] **Step 3: Implement.** **Step 4: Run** pruebas, tsc, eslint, i18n y `pnpm build` (anotar participación y la más pesada; margen) → PASS.
- [ ] **Step 5: Commit** `feat(gamificacion): columna de insignias en el informe de participación`.

---

### Task 7: Despliegue, ADR, memoria y verificación final

**Files:**
- Create: `memory/decisions/0046-insignias-por-eventos-del-foro.md`, `memory/tasks/0005-despliegue-gamificacion.md`
- Modify: `docs/deploy.md` (§17), `memory/decisions/README.md`, `memory/context/estado-actual.md`, `memory/00-index.md`, `memory/context/foro-hoja-de-ruta.md` (subproyecto 4a hecho en rama), `memory/tasks/backlog.md` (reconciliación, vista del docente > 5 000, umbral configurable, insignias manuales), `memory/knowledge/aprendizajes.md`, spec (§13 enmiendas durante la ejecución, factual)

- [ ] **Step 1:** ADR (formato de 0042–0045): eventos sin `@TransactionalEventListener` y por qué, sin ciclo `forum`↔`gamification`, insignias por persona y nunca revocadas, aviso+insignia en la misma transacción, límites (evento perdido, vista del docente ≤ 5 000), umbral 5. `deploy.md` §17: V20 aditiva, orden (después del foro académico V19), reconstruir `app` ×2 y los Workers, gate de bundle con cifras reales, límites conocidos. Guion `0005`.
- [ ] **Step 2:** `cd backend && ./mvnw -q verify; echo EXIT=$?` y leer los totales de `target/surefire-reports`; frontend: `npx vitest run` completo, `npx tsc --noEmit`, `npx eslint .`, `npm_config_engine_strict=false pnpm build` y citar tamaños (perfil, participación, la más pesada y su margen) → todo en verde.
- [ ] **Step 3:** Actualizar la memoria con cifras reales y SHAs; no escribir ningún número que no venga de una orden ejecutada o de un informe.
- [ ] **Step 4: Commit** `docs(gamificacion): ADR, despliegue y memoria de las insignias`.
