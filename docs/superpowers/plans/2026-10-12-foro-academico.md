# Foro académico (foro como actividad del curso) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Un ítem `FORUM` en el material del curso que crea un espacio de foro con consigna, 4 políticas de participación, fecha límite y cierre, respuesta aceptada, informe de participación con CSV y avisos de plazo.

**Architecture:** El motor del foro (`forum`) se parametriza por espacio (`spaceId`); el muro conserva sus rutas. La configuración de la actividad vive en `forum_activity` (1:1 con `forum_space`); `material` expone una API mínima para crear/consultar el ítem `FORUM` y publica `ItemDeleted`; `forum` no es importado por nadie. Las políticas son una estrategia (`SpacePolicy`) consultada por servicios y consultas; «responde primero» es un único predicado de lectura.

**Tech Stack:** Spring Boot 4 / Java 21 / Spring Modulith, PostgreSQL 17 (RLS forzada), Flyway, Testcontainers; Next.js 16, TanStack Query, next-intl (es/en), Vitest + axe.

**Spec:** `docs/superpowers/specs/2026-10-12-foro-academico-diseno.md` (autoridad vinculante). Contexto previo: [[foro-hoja-de-ruta]], spec/plan de la comunidad (`docs/superpowers/*/2026-10-12-comunidad-del-curso*.md`).

## Global Constraints

- Rama `feature/foro-academico`; base `main` en `d8ce499`; última migración V18 → esta es `V19__forum_activity.sql` (Flyway sin out-of-order).
- Módulos Modulith: API pública en la raíz del paquete, implementación en `internal`; `forum` usa solo APIs públicas de otros módulos (`material`, `catalog`, `access`, `enrollment`, `storage`, `notification`, `identity`); `material` **no importa `forum`**; `shared` es `OPEN`.
- Toda tabla nueva: `tenant_id` + `ENABLE`/`FORCE ROW LEVEL SECURITY` + política `tenant_isolation`, sin `GRANT`. El dueño de la migración es SUPERUSER en producción: todo backfill filtra por `tenant_id`.
- Controladores: `@PreAuthorize("hasRole('USER')")` a nivel de clase. Errores con `DomainException(ErrorCode.X)`; código nuevo `FORUM_POLICY` (409, `error.forum.policy`) en `ErrorCode` y en `messages*.properties` (es y en).
- **Las rutas actuales del muro no cambian de forma ni de comportamiento**: la suite actual del foro (1432 pruebas en total del backend) debe seguir en verde sin modificar sus expectativas. `ForumAccess.requireX(courseId)` se conserva (resuelve el espacio `WALL`); se añaden sobrecargas `(courseId, spaceId)`.
- Un `spaceId` que no pertenece al curso de la ruta ⇒ 404 (nunca 403, no se revela existencia). Quien no puede ver la actividad (ítem no publicado y sin `course:update`) ⇒ 404.
- Cursores: el patrón de `ForumCursor` (prefijo por tipo, µs, años 1..9999, 422 nunca 500).
- Textos es/en completos (las pruebas de completitud leen los `.properties` y `messages/{es,en}.json`).
- Frontend: tokens, axe sin violaciones, `prefers-reduced-motion`, presupuesto **300 KB gzip por ruta** (`pnpm build`/`check-bundle.mjs`; ruta más pesada hoy `/tenant/admin/site` 298 KB, margen **2 KB**; ruta del curso 283 KB). Diálogo, tabla de participación y páginas de actividad tras `next/dynamic`; no tocar chunks compartidos.
- Node 22 en este entorno: `npx vitest run`, `npx tsc --noEmit`, `npx eslint`, y `npm_config_engine_strict=false pnpm build` para el gate.
- Fuera de alcance: calificación/finalización, grupos, rúbricas, aviso al publicar la actividad, edición con historial.
- Commits terminan con `Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>` y `Claude-Session: https://claude.ai/code/session_01GkwYs4VhtEQzfPuLP6WnPa`. Los implementadores no hacen push.

## Review Focus

1. **Fugas de «responde primero»**: un estudiante sin respuesta propia no ve mensajes ajenos ni sus adjuntos, reacciones, conteos, resultados de búsqueda, informe, cursores o avisos; con una respuesta propia lo ve todo; docentes/moderadores siempre. (Tasks 8, 10)
2. **IDOR por `spaceId`**: un espacio de otro curso o de otro tenant, o un ítem no publicado, nunca se lee ni se escribe (404); el muro y las actividades no se mezclan. (Tasks 3, 4, 5)
3. **Regresión del muro** tras parametrizar por espacio (rutas, permisos, solo lectura, búsqueda, adjuntos, limpieza). (Tasks 3, 4)
4. **Concurrencia de las políticas**: dos temas simultáneos en «un tema por estudiante», dos aceptaciones simultáneas, creación/borrado atómico ítem+espacio. (Tasks 5, 7, 9)
5. **CSV e informe**: inyección de fórmulas en nombres, estudiantes de participación cero, matrícula suspendida/expirada, tope de filas, sin correos en el CSV. (Task 10)

---

### Task 1: Migración V19, tipo `FORUM` e índice parcial del muro

**Files:**
- Create: `backend/src/main/resources/db/migration/V19__forum_activity.sql`
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/material/ItemKind.java` (+ `FORUM`); `backend/src/main/java/cloud/aulasvirtuales/lms/forum/internal/SpaceStore.java` (el `INSERT … ON CONFLICT` del muro usa el índice parcial); `ErrorCode.java` (+ `FORUM_POLICY`), `messages.properties`, `messages_en.properties`; `RlsInvariantTest.java` (`EXPECTED`) y `BackupFlowTest.java` (`excluded`) con `forum_activity`; tipo de TypeScript `ItemKind` en `frontend/src/lib/api/types.ts` (+ `'FORUM'`).
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/forum/V19MigrationTest.java` (patrón de `V18MigrationTest`)

**Interfaces:**
- Produces: `forum_space.kind ∈ {WALL, ACTIVITY}`, índice único parcial `forum_space(course_id) WHERE kind = 'WALL'` (sustituye al `UNIQUE(course_id)`; buscar el nombre real de la restricción en V18); tabla `forum_activity` y columnas exactamente como en spec §3 (`space_id` PK→`forum_space` cascade, `item_id` UNIQUE→`course_item` cascade, `prompt` 1..10000, `policy` CHECK de 4 valores, `accept_answers`, `due_at`, `close_at`, `reminder_sent_at`, `closed_notified_at`, CHECK `close_at >= due_at`); `forum_post.accepted_at/accepted_by` con índice único parcial `(topic_id) WHERE accepted_at IS NOT NULL`; `forum_topic.seed boolean NOT NULL DEFAULT false`; `course_item.kind` admite `FORUM` y `course_item_kind_ck` extendido (FORUM exige todas las demás referencias nulas); índices de spec §3.

- [ ] **Step 1: Failing tests** `V19MigrationTest`: `wallIsStillUniquePerCourse` (segundo `WALL` del mismo curso falla); `severalActivitySpacesPerCourseAllowed`; `activityKindRejectsUnknown` (`kind='X'`); `policyRejectsUnknown`; `closeAtMustNotPrecedeDueAt`; `activityIsUniquePerItem`; `deletingItemCascadesToActivityAndSpace`; `onlyOneAcceptedPostPerTopic` (dos posts del mismo tema con `accepted_at` falla); `forumItemRejectsOtherReferences` (ítem `FORUM` con `link_url` falla; ítem `FORUM` limpio válido); `rlsHidesActivityOfOtherTenant`; `postsOfExistingWallSurviveMigration` (los datos de V18 siguen ahí). Añadir `forum_activity` a `EXPECTED`/`excluded`.
- [ ] **Step 2: Run** `cd backend && ./mvnw -q -Dtest='V19MigrationTest,RlsInvariantTest,SpaceStore*' test` → FAIL.
- [ ] **Step 3: Implement** `V19__forum_activity.sql` (RLS forzada en `forum_activity`; `DROP/ADD CONSTRAINT` de los `CHECK` de `forum_space.kind` y `course_item_kind_ck`), `ItemKind.FORUM`, el `ON CONFLICT (course_id) WHERE kind = 'WALL'` de `SpaceStore.ensure`, `ErrorCode.FORUM_POLICY`, textos es/en y el tipo TypeScript.
- [ ] **Step 4: Run** los tests anteriores + `ForumAccessTest`, `ForumSpaceFlowTest`, `ModularityTest` → PASS.
- [ ] **Step 5: Commit** `feat(foro): migración V19 de la actividad y tipo de ítem FORUM`.

---

### Task 2: API pública de `material` para ítems de actividad

**Files:**
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/material/Materials.java`; `.../material/internal/MaterialService.java`; `.../material/internal/domain/CourseItem.java` (fábrica `activity(...)`); `.../material/internal/MaterialViews.java` (el ítem `FORUM` aparece en el material del docente y, si está publicado, del estudiante); `frontend/src/lib/api/types.ts` solo si hace falta
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/material/internal/MaterialActivityItemTest.java`

**Interfaces:**
- Produces (API pública, sin dependencia de `forum`): en `Materials`: `UUID createActivityItem(UUID courseId, UUID sectionId, String title)` (ítem `FORUM` en borrador al final de la sección; exige `course:update` en el curso; 404 si la sección no es del curso); `Optional<ActivityItemView> activityItem(UUID courseId, UUID itemId)` con `record ActivityItemView(UUID itemId, UUID sectionId, String title, PublicationStatus status, Instant publishAt, boolean visibleToCurrentUser)` (visible = el usuario edita el material, o el ítem y su sección están publicados — misma regla que el material del estudiante); `void renameActivityItem(UUID courseId, UUID itemId, String title)` (`course:update`). Publicación, programación, orden y borrado de `FORUM` usan las rutas existentes de `material`; `deleteItem` publica `ItemDeleted(courseId, itemId, FORUM)`.

- [ ] **Step 1: Failing tests:** `teacherCreatesActivityItemInDraftAtEndOfSection`; `studentCannotCreateActivityItem` (403); `sectionOfAnotherCourseIs404`; `draftActivityIsNotVisibleToStudent` y `publishedActivityIsVisible` (incluida la sección programada/borrador ⇒ no visible); `scheduledActivityBecomesVisibleWhenDue` (usar `publishDue` existente); `renameChangesTitleOnlyForEditors`; `deletingActivityItemPublishesItemDeletedWithForumKind`; `materialOutlineShowsForumItemsToStudentsOnlyWhenPublished`; `existingKindsUnaffected` (la suite de material sigue verde).
- [ ] **Step 2: Run** `./mvnw -q -Dtest='MaterialActivityItemTest,Material*Test' test` → FAIL.
- [ ] **Step 3: Implement** los tres métodos en `MaterialService` reutilizando `MaterialAccess` y los repositorios; revisar cada `switch`/condición sobre `ItemKind` (`MaterialService` líneas ~197, 365, 382, 476, 510, 673) para que `FORUM` no rompa lecturas de archivo/vídeo y el `CHECK` de la tabla se respete.
- [ ] **Step 4: Run** pruebas de `material` completas + `ModularityTest` → PASS.
- [ ] **Step 5: Commit** `feat(material): API pública de ítems de actividad y tipo FORUM`.

---

### Task 3: `ForumAccess` y servicios parametrizados por espacio (sin rutas nuevas)

**Files:**
- Modify: `forum/internal/ForumAccess.java` (sobrecargas `(courseId, spaceId)`), `SpaceStore.java` (`find(spaceId)`, `ensureWall`), `ForumTopicService`, `ForumPostService`, `ModerationService`, `ForumSearchService`, `ForumAttachmentService` (cada método recibe el `Ctx` ya resuelto o el `spaceId`; los puntos de llamada actuales del muro pasan el espacio del muro), `ForumViews` si dependía de `ctx.space()` implícito
- Test: `forum/internal/ForumSpaceScopingTest.java` (+ la suite actual)

**Interfaces:**
- Consumes: `Ctx(course, userId, space, canPost, canAnnounce, canModerate, canReopen)` y `SpaceView(id, courseId, writable, reopened)` existentes.
- Produces: `ForumAccess.requireView/Write/Moderate/Reopen(UUID courseId, UUID spaceId)`: valida que el espacio pertenece al curso (si no, 404) y que el usuario puede verlo; para un espacio `ACTIVITY` exige además que la actividad sea visible (`Materials.activityItem(...).visibleToCurrentUser()` — la consulta a `forum_activity` llega en Task 5: aquí un punto de extensión `SpaceVisibility` con implementación `ALWAYS` para el muro). Las versiones `(courseId)` siguen resolviendo el muro. `SpaceView` gana `kind`.

- [ ] **Step 1: Failing tests** `ForumSpaceScopingTest` (crear un espacio `ACTIVITY` por SQL en un helper de prueba): `spaceOfAnotherCourseIs404`; `spaceOfAnotherTenantIs404` (RLS); `wallAndActivityTopicsDoNotMix` (un tema en la actividad no aparece en el listado del muro y viceversa; ids cruzados ⇒ 404); `wallRoutesBehaveAsBefore` (smoke del flujo de `ForumTopicsFlowTest` sin cambios); `requireViewWithSpaceKeepsReadOnlyRule` (curso terminado ⇒ 409 al escribir). La suite actual del foro debe pasar **sin editar sus expectativas**.
- [ ] **Step 2: Run** `./mvnw -q -Dtest='ForumSpaceScopingTest' test` → FAIL.
- [ ] **Step 3: Implement** el refactor mecánico: el `spaceId` viaja desde la entrada del servicio hasta los stores (que ya filtran por espacio); ningún store debe seguir derivando el espacio del curso. Mantener cada archivo de producción < ~400 líneas.
- [ ] **Step 4: Run** el paquete `forum` completo + `RlsInvariantTest` + `ModularityTest` → PASS (misma cuenta de pruebas previas + las nuevas).
- [ ] **Step 5: Commit** `refactor(foro): el motor recibe el espacio (el muro conserva su comportamiento)`.

---

### Task 4: Rutas del motor bajo `/spaces/{spaceId}`

**Files:**
- Modify: controladores `ForumController`, `ForumPostsController`, `ForumModerationController`, `ForumSearchController`, `ForumAttachmentsController`, `ForumSpaceController` — cada endpoint existente se registra **también** bajo `/api/tenant/courses/{courseId}/forum/spaces/{spaceId}/…` (mismo método de servicio; las rutas del muro llaman con el espacio `WALL` resuelto)
- Test: `forum/internal/web/ForumSpaceRoutesTest.java`

**Interfaces:**
- Produces: para cada ruta actual `R` bajo `/forum/R`, existe `/forum/spaces/{spaceId}/R` con idéntica semántica (temas, mensajes, edición, reacciones, reportes, moderación, búsqueda, adjuntos, `space`). `GET /forum/spaces/{spaceId}/space` devuelve `SpaceInfo` (+ `kind`).

- [ ] **Step 1: Failing tests:** `topicLifecycleWorksOnActivitySpace` (crear tema, responder, reaccionar, reportar, ocultar, buscar y subir adjunto sobre un espacio `ACTIVITY` por las rutas nuevas); `idsFromWallAre404OnActivityRoutesAndViceVersa`; `outsiderGets404OnSpaceRoutes`; `spaceInfoCarriesKind`; `adjuntosOfActivityCleanedWithSpace` (el borrado del espacio limpia los assets, como el muro con el curso).
- [ ] **Step 2: Run** → FAIL. **Step 3: Implement** (mapeos adicionales o rutas con variable opcional; sin duplicar lógica). **Step 4: Run** paquete `forum` + `ModularityTest` → PASS.
- [ ] **Step 5: Commit** `feat(foro): rutas del motor por espacio`.

---

### Task 5: Crear, leer y editar la actividad; borrado con el ítem

**Files:**
- Create: `forum/internal/ActivityStore.java`, `forum/internal/ActivityService.java`, `forum/internal/ActivityViews.java`, `forum/internal/ActivityItemCleanup.java` (listener de `ItemDeleted`), `forum/internal/web/ForumActivitiesController.java`, `forum/internal/web/ActivityRequests.java`
- Modify: `ForumAccess` (la extensión `SpaceVisibility` de Task 3 ahora consulta `forum_activity` + `Materials.activityItem`)
- Test: `forum/internal/web/ForumActivitiesFlowTest.java`

**Interfaces:**
- Consumes: `Materials.createActivityItem/activityItem/renameActivityItem` (Task 2), `ForumMarkdownValidator.requireBody`.
- Produces: `POST /api/tenant/courses/{courseId}/forum/activities` body `{sectionId, title, prompt, policy, acceptAnswers, dueAt, closeAt}` → 201 `ActivityView`; `GET …/activities/by-item/{itemId}` → `ActivityView`; `PUT …/activities/{spaceId}` body `{title, prompt, acceptAnswers, dueAt, closeAt, policy?}`; `ActivityView(spaceId, itemId, courseId, title, prompt, policy, acceptAnswers, dueAt, closeAt, state, myTopics, myReplies, space: SpaceInfo)` con `state ∈ UPCOMING|OPEN|OVERDUE|CLOSED` (UPCOMING = ítem aún no visible para estudiantes, solo se devuelve a editores; OVERDUE = pasó `due_at` sin `close_at`; CLOSED = pasó `close_at`). Crear exige `course:update`; todo en una transacción (ítem + espacio `ACTIVITY` + `forum_activity` + tema semilla para `SINGLE_DEBATE`/`RESPOND_FIRST` con título = título del ítem, cuerpo = consigna, `seed = true`, autor = el docente). Validaciones: `policy` válida, `close_at >= due_at`, consigna 1..10000 por `ForumMarkdownValidator`. Cambiar `policy` con mensajes existentes ⇒ 409 `FORUM_POLICY`. `ItemDeleted(kind=FORUM)` ⇒ borra espacio y actividad tras `Assets.delete` de los adjuntos (patrón de `ForumCourseCleanup`). Un estudiante con el ítem no publicado recibe 404.

- [ ] **Step 1: Failing tests:** `teacherCreatesActivityWithItemSpaceAndSeedTopic` (política `SINGLE_DEBATE`: tema semilla creado; `OPEN`: sin semilla); `creationIsAtomic` (si falla la creación del espacio no queda ítem — forzar el fallo con consigna inválida o un fallo inyectado); `studentCannotCreate` (403); `invalidPolicyIs422`; `closeBeforeDueIs422`; `byItemResolvesSpaceForViewers`; `draftActivityIs404ForStudentAnd200ForTeacher` (consigna no se filtra); `publishedActivityVisibleAfterItemPublished`; `editPromptAndDatesByTeacherOnly`; `policyChangeWithPostsIs409`; `policyChangeWithoutPostsAllowed`; `deletingItemRemovesActivitySpaceAndAttachmentAssets`; `activityOfOtherCourseIs404`; `stateFollowsClock` (`UPCOMING/OPEN/OVERDUE/CLOSED` con reloj inyectado).
- [ ] **Step 2: Run** → FAIL. **Step 3: Implement** (servicio transaccional; el listener de `ItemDeleted` filtra por `kind`). **Step 4: Run** paquete `forum` + `material` + `ModularityTest` → PASS.
- [ ] **Step 5: Commit** `feat(foro): crear, leer y editar la actividad`.

---

### Task 6: Fecha de cierre en la regla de «solo lectura»

**Files:**
- Modify: `forum/internal/SpaceStore.java` / `ForumAccess` (el cálculo de `writable` de un espacio `ACTIVITY` incorpora `close_at`), `Clock` inyectado como en `ForumAccessTest`
- Test: `forum/internal/ForumActivityDeadlinesTest.java`

**Interfaces:**
- Produces: para espacios `ACTIVITY`: `writable = courseWritable && (close_at IS NULL OR now < close_at)`, donde `courseWritable` es la regla actual del curso (incluye `reopened_at` del espacio); ocultar/resolver reportes siguen permitidos en solo lectura; `SpaceInfo.writable` lo refleja. `due_at` no afecta a `writable`. Una función `isLate(Instant createdAt, ActivityRow)` = `due_at != null && createdAt > due_at` (pública dentro de `forum.internal`, usada por el informe).

- [ ] **Step 1: Failing tests:** `writeBeforeCloseAllowed`; `writeExactlyAtCloseIsReadOnly` (409 `FORUM_READ_ONLY`); `moderationStillAllowedAfterClose`; `dueDateDoesNotBlock`; `lateFlagOnlyAfterDue` (límite exacto); `courseEndedStillWinsOverOpenActivity`; `reopeningSpaceDoesNotOverrideCloseAt` (decisión: `reopened_at` solo reabre el cierre del curso, no el `close_at`; documentarlo en el ADR); `spaceInfoWritableFollowsClose`.
- [ ] **Step 2: Run** → FAIL. **Step 3: Implement.** **Step 4: Run** paquete `forum` → PASS.
- [ ] **Step 5: Commit** `feat(foro): cierre de la actividad como solo lectura`.

---

### Task 7: Políticas `SINGLE_DEBATE`, `ONE_PER_STUDENT` y `OPEN`

**Files:**
- Create: `forum/internal/SpacePolicy.java` (interfaz + implementaciones `Open`, `SingleDebate`, `OnePerStudent`, `RespondFirst` — esta última solo lo relativo a crear temas aquí), `forum/internal/SpacePolicies.java` (resolución por `policy`)
- Modify: `ForumTopicService.create` (consulta la política antes de crear), `TopicStore` (conteo de temas no semilla del autor)
- Test: `forum/internal/web/ForumPoliciesFlowTest.java`

**Interfaces:**
- Produces: `interface SpacePolicy { void checkCreateTopic(Ctx ctx, ActivityRow activity, long ownTopics); }` — `OPEN`: sin restricción; `SINGLE_DEBATE` y `RESPOND_FIRST`: solo moderadores crean temas (403 a estudiantes); `ONE_PER_STUDENT`: un estudiante con un tema no semilla vivo recibe 409 `FORUM_POLICY` al crear otro. La comprobación y la inserción comparten un bloqueo asesor por `(espacio, autor)` (`pg_advisory_xact_lock(hashtextextended('forum-topic:'||space||':'||author, 0))`) para que dos peticiones simultáneas dejen un solo tema. El muro no cambia (sin actividad ⇒ `Open`).

- [ ] **Step 1: Failing tests:** `studentCannotOpenTopicInSingleDebate` (403) y `teacherCanOpenTopicsThere`; `studentReplyToSeedTopicWorks`; `secondTopicPerStudentIs409`; `deletingOwnTopicAllowsANewOne`; `twoSimultaneousTopicsLeaveOne` (dos hilos); `otherStudentUnaffectedByMyTopicCount`; `openPolicyBehavesLikeWall`; `wallUnaffected`; `seedTopicDoesNotCountAsStudentTopic`.
- [ ] **Step 2: Run** → FAIL. **Step 3: Implement.** **Step 4: Run** paquete `forum` → PASS.
- [ ] **Step 5: Commit** `feat(foro): políticas de apertura de temas`.

---

### Task 8: Política «responde primero» (filtro de lectura)

**Files:**
- Create: `forum/internal/RespondFirstFilter.java` (predicado SQL + comprobación en memoria única)
- Modify: `TopicStore`, `PostStore`, `ReactionStore`, `AttachmentStore` (lectura), `SearchStore`, `ForumViews`, la consulta del informe (Task 10 la reutilizará), cálculo de `unread`/`reply_count` visibles
- Test: `forum/internal/web/ForumRespondFirstFlowTest.java`

**Interfaces:**
- Produces: un único punto `RespondFirstFilter.visibleTo(viewer, space)` que devuelve el criterio aplicado por **todas** las consultas del espacio con política `RESPOND_FIRST`: un viewer ve (a) siempre el tema semilla y su consigna, (b) los mensajes propios, (c) los de los demás **solo si** ha publicado al menos un mensaje no eliminado en el tema semilla, o es moderador/`course:update`. Se aplica a: árbol del tema, `reply_count` y `last_activity` expuestos, reacciones (conteos y `mine`), adjuntos, búsqueda (hits y snippets), cursores (no revelan ids ocultos), `unread`, exportes y avisos de respuesta. Nada de recorte en memoria tras paginar: el filtro va en el SQL.

- [ ] **Step 1: Failing tests** (matriz completa, con endpoints reales): `studentWithoutOwnReplySeesOnlyThePrompt`; `studentAfterReplySeesEverything`; `deletingOwnReplyRestoresRestriction` (decisión: sin mensajes propios vivos vuelve a ver solo la consigna); `teacherAndModeratorSeeAll`; `repliesCountAndLastActivityDoNotLeak`; `reactionsAndAttachmentsOfOthersHidden`; `searchDoesNotReturnOthersRepliesBeforeParticipating`; `paginationCursorDoesNotRevealHiddenIds`; `notificationOfReplyOnlyToRecipientsWhoMaySee` (el aviso a quien responde-primero no revela contenido); `otherPoliciesUnaffected`; `rejectedTimingOrCountSideChannels` (dos estudiantes, uno participó y otro no: comparar la respuesta del listado de temas — `reply_count`, orden y `unread` — no distingue).
- [ ] **Step 2: Run** → FAIL. **Step 3: Implement** (un predicado reutilizado; sin copias por consulta). **Step 4: Run** paquete `forum` completo + `ModularityTest` → PASS.
- [ ] **Step 5: Commit** `feat(foro): política responde primero con filtro de lectura único`.

---

### Task 9: Respuesta aceptada

**Files:**
- Create: `forum/internal/AcceptanceService.java`, `forum/internal/web/ForumAcceptanceController.java`
- Modify: `PostStore` (marcar/quitar), `ForumViews` (`accepted` en `PostView`, `resolved` en `TopicSummary`/`TopicView`)
- Test: `forum/internal/web/ForumAcceptanceFlowTest.java`

**Interfaces:**
- Produces: `PUT /spaces/{spaceId}/topics/{id}/accepted` body `{postId}` y `DELETE …/accepted`; requiere `accept_answers` en la actividad (si no, 409 `FORUM_POLICY`); lo hace el autor del tema o un moderador; el post debe ser de ese tema, visible y no oculto/eliminado; reemplaza la anterior en una sola sentencia/transacción (con el bloqueo de fila del tema); exige espacio escribible. `PostView.accepted: boolean`, `TopicSummary.resolved`. Publica `forum.answer-accepted` al autor del post (Task 11 registra el tipo; aquí `ForumNotifier.answerAccepted(...)` con el tipo ya registrado en esa tarea — si aún no existe, la llamada se añade en Task 11).

- [ ] **Step 1: Failing tests:** `topicAuthorAcceptsAnswer`; `moderatorAccepts`; `otherStudentCannotAccept` (403); `acceptWithoutOptionIs409`; `acceptingAnotherReplacesThePrevious` (un solo `accepted`); `twoConcurrentAcceptancesLeaveOne`; `hiddenOrDeletedPostCannotBeAccepted`; `postOfAnotherTopicIs404`; `acceptedAppearsFirstInTopicView` (el campo `accepted` y `resolved` en el resumen); `acceptInClosedActivityIs409`; `removeAcceptance`; `acceptedAnswerNotLeakedUnderRespondFirst`.
- [ ] **Step 2: Run** → FAIL. **Step 3: Implement.** **Step 4: Run** paquete `forum` → PASS.
- [ ] **Step 5: Commit** `feat(foro): respuesta aceptada`.

---

### Task 10: Informe de participación y CSV

**Files:**
- Create: `forum/internal/ParticipationService.java`, `forum/internal/ParticipationStore.java`, `forum/internal/CsvWriter.java`, `forum/internal/web/ForumParticipationController.java`
- Test: `forum/internal/web/ForumParticipationFlowTest.java`, `forum/internal/CsvWriterTest.java`

**Interfaces:**
- Consumes: `Enrollments.enrolledUserIds(courseId)` (matrículas efectivas), `isLate` (Task 6), `UserAccounts` para nombres, `RespondFirstFilter` NO aplica (el informe es del docente).
- Produces: `GET /forum/activities/{spaceId}/participation?cursor=&limit=` → `{items:[{userId, name, username, topics, replies, firstAt, lastAt, late, acceptedAnswers}], nextCursor}` paginado por `(nombre normalizado, id)`; incluye a **todos** los estudiantes matriculados con matrícula efectiva (rol estudiante), también con participación cero; `forum:moderate` o `course:update`. `GET …/participation.csv`: cabecera fija localizada, UTF-8 con BOM, hasta 20 000 filas (más ⇒ 422 con código estructurado), `Cache-Control: no-store`, `Content-Disposition: attachment; filename="participacion-<slug>.csv"` con nombre saneado; `CsvWriter` prefija con `'` toda celda que empiece por `=`, `+`, `-`, `@`, tabulación o retorno y cita según RFC 4180; el CSV **no incluye correos**.

- [ ] **Step 1: Failing tests:** `reportListsStudentsWithZeroParticipation`; `countsTopicsRepliesAndLate`; `suspendedOrExpiredEnrolmentNotListed`; `studentCannotSeeReport` (403); `paginatesStablyWithTies`; `csvEscapesFormulaInjection` (`=cmd|...`, `+1`, `-2`, `@x`, `\t=1`); `csvQuotesCommasQuotesAndNewlines`; `csvHasBomAndNoStoreAndSafeFilename`; `csvOver20000RowsRejectedWithStructuredCode`; `reportOfOtherCourseIs404`; `deletedUserShownAsDeleted` (autor nulo no rompe); `csvDoesNotContainEmails`. `CsvWriterTest` cubre el escapado en aislamiento.
- [ ] **Step 2: Run** → FAIL. **Step 3: Implement** (consulta agregada única, sin N+1). **Step 4: Run** → PASS.
- [ ] **Step 5: Commit** `feat(foro): informe de participación y exportación CSV`.

---

### Task 11: Avisos de plazo, cierre y respuesta aceptada

**Files:**
- Create: `forum/internal/ActivityJobs.java`, `forum/internal/ActivityScheduler.java` (patrón de `ForumScheduler`; cada 15 min configurable `app.forum.activity-tick`)
- Modify: `forum/internal/ForumNotificationTypes.java` (+3 tipos), `ForumNotifier.java` (+`dueReminder`, `activityClosed`, `answerAccepted`), `ForumProperties` (`activityTick`, `reminderLead` PT24H), `application.yml`, `messages*.properties` (`notification.forum.due-reminder.*`, `.activity-closed.*`, `.answer-accepted.*`), `AcceptanceService` (llama a `answerAccepted`)
- Test: `forum/internal/ActivityJobsTest.java`, `ForumNotificationTypesTest` ampliado, la prueba de completitud de textos

**Interfaces:**
- Produces: tipos `forum.due-reminder` (`ALL`, no obligatorio), `forum.activity-closed` (`IN_APP`, no), `forum.answer-accepted` (`IN_APP`, no). `ActivityJobs.tick(Instant now)`: (a) actividades con `due_at - reminderLead <= now < due_at` y `reminder_sent_at IS NULL` y publicadas ⇒ aviso a estudiantes matriculados efectivos **sin participación** (ningún mensaje vivo) y marca `reminder_sent_at` en la misma transacción; (b) actividades con `close_at <= now` y `closed_notified_at IS NULL` ⇒ aviso a estudiantes sin participación y marca. Idempotente; un tenant que falla no detiene el bucle; solo se registra la clase de la excepción.

- [ ] **Step 1: Failing tests:** `reminderGoesOnlyToStudentsWithoutParticipationOnce` (dos ticks ⇒ un aviso); `noReminderIfActivityNotPublished`; `noReminderAfterDue`; `closedNoticeOnceAtClose`; `answerAcceptedNotifiesAuthorNotSelf`; `schedulerContinuesAfterOneTenantFails`; `typesRegisteredWithExactModes`; `textsCompleteInSpanishAndEnglish`; `reminderRespectsEmailCapAndPreferences` (modo por usuario).
- [ ] **Step 2: Run** → FAIL. **Step 3: Implement.** **Step 4: Run** paquete `forum` + `NotificationMessagesCompletenessTest` + `ModularityTest` → PASS.
- [ ] **Step 5: Commit** `feat(foro): avisos de plazo, cierre y respuesta aceptada`.

---

### Task 12: Frontend — tipos, cliente por espacio y diálogo «Foro» en el material

**Files:**
- Modify: `frontend/src/lib/community/{types.ts,api.ts,hooks.ts,constants.ts,errors.ts}` (parametrizar por `spaceId` opcional: con él las rutas son `/forum/spaces/{spaceId}/…`, sin él las del muro; las query keys incluyen el espacio), `frontend/messages/{es,en}.json` (`community.activity.*`, `material.addForum`, textos de políticas y estados), `app/tenant/(app)/courses/[id]/content/{add-menu.tsx,lazy.tsx,item-row.tsx,item-viewer.tsx,material-viewer.tsx}` y `lib/api/types.ts`
- Create: `.../content/add-forum-dialog.tsx` (diferido), `lib/community/activity.ts` (hooks `useActivityByItem`, `useCreateActivity`, `useUpdateActivity`)
- Test: pruebas junto a cada archivo; `lib/community/*.test.ts(x)`

**Interfaces:**
- Produces: tipos `ActivityDto`, `ActivityState`, `SpacePolicyCode`, `ParticipationRow`; las funciones de `forumApi` aceptan `spaceId?: string`; `AddForumDialog` (título, consigna con `Editor`, política con descripción de cada una, aceptar respuestas, fecha límite y cierre; valida `closeAt >= dueAt` y consigna ≥ 1 carácter, usa `bodyProblem` de `lib/community/validate.ts`); el menú «+» muestra «Foro»; los ítems `FORUM` se ven con icono, título e insignia de estado y enlazan a `/courses/{courseId}/community/activities/{itemId}`.

- [ ] **Step 1: Failing tests:** `addMenuOffersForum`; `forumDialogValidatesDatesAndPrompt`; `forumDialogCreatesActivityAndClosesWithFocusBack`; `forumItemShowsBadgeAndLinksToActivity`; `studentSeesForumItemOnlyWhenPublished` (mock de material); `wallHooksStillUseWallRoutes` (sin `spaceId`); `spaceHooksUseSpaceRoutes`; `queryKeysDoNotCollideBetweenWallAndActivity`; completitud es/en.
- [ ] **Step 2: Run** `cd frontend && npx vitest run src/lib/community "src/app/tenant/(app)/courses/[id]/content"` → FAIL. **Step 3: Implement** (diálogo tras `next/dynamic`). **Step 4: Run** pruebas, `npx tsc --noEmit`, eslint, completitud i18n y `npm_config_engine_strict=false pnpm build` (gate; anotar la ruta del curso y la más pesada) → PASS.
- [ ] **Step 5: Commit** `feat(foro): diálogo de actividad y cliente por espacio`.

---

### Task 13: Frontend — página de la actividad y reutilización de componentes

**Files:**
- Create: `app/tenant/(app)/courses/[id]/community/activities/[itemId]/{page.tsx,lazy.tsx,activity-view.tsx,activity-header.tsx}` y `.../[itemId]/[topicId]/page.tsx`
- Modify: `community/wall.tsx`, `topic-card.tsx`, `new-topic.tsx`, `[topicId]/topic-view.tsx`, `post-item.tsx`, `reply-box.tsx` (aceptan `spaceId?` y `basePath` para los enlaces), `new-topic.tsx` (en `SINGLE_DEBATE`/`RESPOND_FIRST` la composición de temas solo para moderadores; en `ONE_PER_STUDENT` se oculta tras el primer tema con aviso)
- Test: `activity-view.test.tsx`, ajustes en las pruebas existentes

**Interfaces:**
- Consumes: `useActivityByItem`, `SpaceInfo`, hooks por espacio.
- Produces: la página resuelve `itemId → ActivityDto` en el servidor (404 si no es visible); `ActivityHeader`: consigna con `ForumMarkdown`, fechas y estado (por vencer, vencido, cerrado — con texto, no solo color), política con su explicación y «lo que falta» («aún no has publicado tu respuesta», «ya usaste tu tema»); en `RESPOND_FIRST` un estudiante sin respuesta ve consigna + aviso y la lista de respuestas aparece al publicar (invalida la caché del hilo); solo lectura al cerrar con el banner existente.

- [ ] **Step 1: Failing tests:** `activityPageShowsPromptDatesAndState`; `statusUsesTextNotOnlyColor`; `singleDebateHidesTopicComposerForStudents`; `onePerStudentHidesComposerAfterOwnTopic`; `respondFirstShowsNoticeUntilStudentReplies` y `repliesAppearAfterPosting`; `closedActivityShowsReadOnlyBanner`; `linksStayInsideActivityPath`; `wallPageUnchanged`; `unpublishedActivityIs404PageForStudent`; axe de la página.
- [ ] **Step 2: Run** → FAIL. **Step 3: Implement** (rutas y componentes tras `next/dynamic`). **Step 4: Run** pruebas, tsc, eslint, `pnpm build` (anotar tamaños de las rutas nuevas y de las existentes; margen) → PASS.
- [ ] **Step 5: Commit** `feat(foro): página de la actividad`.

---

### Task 14: Frontend — respuesta aceptada, participación y CSV

**Files:**
- Create: `.../activities/[itemId]/participation/{page.tsx,participation-view.tsx}` y pruebas
- Modify: `post-item.tsx` (botón «Marcar como aceptada»/«Quitar», insignia «Respuesta aceptada», respuesta aceptada fijada arriba), `topic-card.tsx` (insignia «Resuelto»), `lib/community/hooks.ts` (`useAcceptAnswer` con optimista y reversión), `activity-header.tsx` (botón «Participación» y «Editar» para docentes), `messages/{es,en}.json`
- Test: `participation-view.test.tsx`, `post-item.test.tsx`, `hooks.test.tsx`

**Interfaces:**
- Produces: la tabla ordena por nombre, participación o tardíos, pagina con «Cargar más», marca «tarde» con texto, y el botón «Descargar CSV» es un enlace al endpoint (`download`, sin cargar el archivo en memoria); la aceptación solo se ofrece cuando `acceptAnswers` y el usuario es autor del tema o moderador, y en espacio escribible.

- [ ] **Step 1: Failing tests:** `participationShowsZeroParticipationStudents`; `tableSortsAndPaginates`; `lateMarkedWithText`; `csvLinkPointsToEndpointWithDownload`; `studentGetsDeniedState`; `acceptButtonOnlyForTopicAuthorOrModerator`; `acceptReplacesPreviousOptimistically`; `acceptRevertsOnFailure`; `acceptedAnswerShownFirstWithBadge`; `resolvedBadgeOnCard`; axe de la tabla; fallo de página siguiente conserva la lista (patrón ya usado).
- [ ] **Step 2: Run** → FAIL. **Step 3: Implement.** **Step 4: Run** pruebas, tsc, eslint, `pnpm build` (gate) → PASS.
- [ ] **Step 5: Commit** `feat(foro): respuesta aceptada y página de participación`.

---

### Task 15: Despliegue, humo, ADR, memoria y verificación final

**Files:**
- Create: `memory/decisions/0042-motor-del-foro-por-espacio-y-actividad.md`, `0043-responde-primero-filtro-de-lectura.md`, `0044-informe-de-participacion-y-csv.md`, `memory/tasks/0004-despliegue-foro-academico.md`
- Modify: `docs/deploy.md` (§16), `infra/smoke-forum.sh` (GET de `space` por espacio y de la actividad por ítem, solo lectura), `memory/decisions/README.md`, `memory/context/estado-actual.md`, `memory/00-index.md`, `memory/context/foro-hoja-de-ruta.md` (subproyecto 3 hecho en rama), `memory/tasks/backlog.md`, `memory/knowledge/aprendizajes.md`, spec (§ de enmiendas durante la ejecución, factual)

- [ ] **Step 1:** Escribir ADR (formato de 0039–0041), `deploy.md` §16 (respaldo previo, V19 sobre copia de producción —incluye el `DROP/ADD` de `course_item_kind_ck` y el índice parcial—, reconstruir `app` ×2, `platform-app` y los Workers, ajuste `app.forum.activity-tick`, gate de bundle con cifras reales, límites conocidos) y el guion de despliegue.
- [ ] **Step 2:** `cd backend && ./mvnw -q verify` → anotar totales leyendo `target/surefire-reports` (esperado: todas las pruebas anteriores más las nuevas, 0 fallos). Frontend: `npx vitest run` completo, `npx tsc --noEmit`, `npx eslint .`, `npm_config_engine_strict=false pnpm build` y citar tamaños (rutas nuevas, ruta del curso, la más pesada).
- [ ] **Step 3:** Actualizar la memoria con cifras reales y los SHAs; no escribir ningún número que no venga de una orden ejecutada o de un informe.
- [ ] **Step 4: Commit** `docs(foro): ADR, despliegue, humo y memoria del foro académico`.
