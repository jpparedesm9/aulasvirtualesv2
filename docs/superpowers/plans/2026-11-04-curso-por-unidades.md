# Curso por unidades y apartados — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** La ficha del curso muestra una rejilla de unidades con progreso; cada unidad tiene una página con cinco apartados fijos (recursos, actividades, evaluación, proyecto, clases síncronas); el docente organiza los ítems por apartado y enlaza las clases del calendario a una unidad, sin perder ninguna función existente.

**Architecture:** «Unidad» = `course_section` sin renombrar nada; cada `course_item` gana una columna `block` (apartado) y cada `event` una `section_id` opcional (V40 aditiva). El frontend añade la rejilla de unidades (sustituye a `CourseHome`), la ruta `/courses/{id}/units/{sectionId}`, agrupa el índice del aula y el editor por apartado y añade «Unidad» al diálogo de evento. Todo lo demás (aula, foros, tareas, calendario, progreso, grabaciones) se reutiliza tal cual.

**Tech Stack:** Spring Boot 3 / Java 21, Flyway, PostgreSQL con RLS, JdbcClient + JPA (material), Spring Modulith; Next.js 16, React 19, TanStack Query, next-intl, Tailwind 4, Vitest, Playwright.

**Spec:** `docs/superpowers/specs/2026-11-04-curso-por-unidades-diseno.md`

## Global Constraints

- Migración **V40** con primera línea `-- compat: additive` (`MigrationHeaderTest`, `MIN_VERSION = 40`); solo `ALTER TABLE … ADD COLUMN`, `UPDATE` e índice; sin `GRANT`.
- `block` ∈ `RESOURCES | ACTIVITIES | ASSESSMENT | PROJECT | LIVE`, en ese orden fijo en toda la interfaz. Defecto por tipo: `FORUM`/`ASSIGNMENT` → `ACTIVITIES`; `publishRecording` → `LIVE`; el resto → `RESOURCES`.
- `ModularityTest` verde: `calendar` lee título y posición de una sección solo por la SPI `Materials.section(UUID, Instant)`; `material` no depende de `calendar`.
- Número de unidad = `section.position + 1` en todas las pantallas y roles (con huecos si hay borradores). Si el título casa con `/^(unidad|secci[oó]n)\s+\d+$/i`, se pinta solo «Unidad n» (sin overline duplicado).
- Posiciones: el servidor sigue siendo denso por unidad; la traducción apartado → unidad excluye SIEMPRE el ítem movido (spec §11.1).
- Pestañas de la ficha: valores `content | community | calendar | participants | overview` sin cambiar; textos «Unidades · Comunidad · Calendario · Participantes · Acerca de». Por defecto `content` si `showContent`, si no `community`, si no `overview`.
- Presupuesto de bundle: `/tenant/courses/[id]` límite actual 321 KB (`frontend/scripts/check-bundle.mjs`); `/tenant/courses/[id]/units/[sectionId]` nueva: 300 KB. Lo que solo se monta al pulsar va en `React.lazy`; lo que se monta al cargar cuenta aunque sea `next/dynamic`.
- Copia: claves nuevas en `frontend/messages/es.json` y `en.json` (español primero); nunca colores literales (tokens `bg-*`, `fg-*`, `status-*`, `COVER_CLASSES`); estados siempre en texto.
- Node 24: `export PATH="$HOME/.nvm/versions/node/v24.14.0/bin:$PATH"`. Backend: `cd backend && ./mvnw -q test -Dtest=<Clase>` (Testcontainers). Frontend: `cd frontend && pnpm vitest run <ruta>`; `pnpm typecheck`; `pnpm lint`.
- Commits: `feat(unidades): …` / `test(unidades): …` / `docs(unidades): …`, última línea `Co-Authored-By: Claude Fable 5.1 <noreply@anthropic.com>`.

## Review Focus

- Mover un ítem hacia abajo dentro de su apartado cuando hay un ítem de otro apartado en medio debe dejarlo exactamente donde se soltó, en el optimista y tras el refresco (Task 4, `toSectionPosition`; Task 1, `moveDownInsideSameSectionLandsWhereDropped`).
- El estudiante nunca ve una unidad en borrador: ni en la rejilla, ni en la lista lateral, ni en la insignia de un evento, ni por URL directa a `/units/{id}` (404) (Tasks 2, 3, 6).
- Una unidad programada aparece bloqueada con su fecha, no es un enlace, no cuenta en el progreso y no entra en «anterior/siguiente» del aula (Tasks 2, 5, 7).
- Un evento de la institución con unidad, o con una unidad de otro curso, responde 422 y nunca se guarda (Task 3).
- Enlaces antiguos `?tab=content`, `?item=&t=` (para quien edita, salto al aula en vista previa) y `/courses/{id}/community` siguen funcionando (Task 5).

---

## File Structure

Backend (`backend/src/main/java/cloud/aulasvirtuales/lms/`):
- `material/ItemBlock.java` (enum público con `defaultFor(ItemKind)`), `material/SectionRef.java` (record público), `material/Materials.java` (SPI: `section`, sobrecargas con `ItemBlock`).
- `material/internal/domain/CourseItem.java` (campo `block`), `MaterialViews.java` (`ItemView.block`, marcador bloqueado), `MaterialService.java` (altas, `moveItem`, `publishRecording`, `section`), `web/MaterialRequests.java`, `web/MaterialController.java`.
- `calendar/internal/EventStore.java` (`Row.sectionId`), `EventService.java` (`Spec.section`, validación), `EventViews.java` (`SectionView`), `web/EventRequests.java`, `RecordingPublisher.java`.
- `resources/db/migration/V40__unidades_apartados.sql`.
- Tests: `material/V40MigrationTest.java`, `material/MaterialBlocksFlowTest.java`, `calendar/EventSectionFlowTest.java`.

Frontend (`frontend/src/`):
- `lib/material/blocks.ts` (+ `.test.ts`): orden, iconos, tonos, `groupByBlock`, `toSectionPosition`, `unitNumber`, `unitTitle`, `isLockedSection`.
- `lib/api/types.ts`, `lib/calendar/types.ts`, `lib/material/outline.ts`, `lib/material/hooks.ts`, `lib/material/upload.ts`, `lib/material/video-uploads.ts`, `lib/assignment/types.ts`, `lib/community/types.ts`, `lib/courses/cover.ts`, `lib/material/classroom.ts`.
- `app/tenant/(app)/courses/[id]/units/units-grid.tsx`, `unit-card.tsx`, `unit-state.ts`, `content-search.tsx`, `lazy.tsx` (+ tests). `content/course-home.tsx` y su test se borran.
- `app/tenant/(app)/courses/[id]/units/[sectionId]/page.tsx`, `unit-view.tsx`, `units-rail.tsx`, `block-card.tsx`, `live-block.tsx` (+ tests).
- `app/tenant/(app)/courses/[id]/content/content-tab.tsx`, `course-view.tsx`, `outline-panel.tsx`, `classroom-view.tsx`, `section-panel.tsx`, `section-items.tsx` → `block-list.tsx`, `item-row.tsx`, `add-menu.tsx`, `content-editor.tsx`, `add-*-dialog.tsx`.
- `app/tenant/(app)/courses/[id]/calendar/event-form.ts`, `event-dialog.tsx`, `event-card.tsx`, `event-detail-dialog.tsx`, `publish-recording-dialog.tsx`.
- `messages/es.json`, `messages/en.json`; `scripts/check-bundle.mjs`; `e2e/material-flows.spec.ts`.
- Memoria: `memory/decisions/0097-curso-por-unidades-y-apartados.md`, `memory/context/estado-actual.md`, `memory/knowledge/aprendizajes.md`, `memory/tasks/backlog.md`, `memory/00-index.md`.

---

### Task 1: Backend — apartado del ítem (V40, enum, vistas, altas, `move`, SPI)

**Files:**
- Create: `backend/src/main/resources/db/migration/V40__unidades_apartados.sql`, `material/ItemBlock.java`, `material/SectionRef.java`
- Modify: `material/Materials.java`, `material/internal/domain/CourseItem.java`, `material/internal/MaterialViews.java`, `material/internal/MaterialService.java`, `material/internal/web/MaterialRequests.java`, `material/internal/web/MaterialController.java`, `forum/internal/ActivityService.java`, `forum/internal/web/ActivityRequests.java` (+ su controlador), `assignment/internal/AssignmentService.java`, `assignment/internal/web/AssignmentRequests.java` (+ su controlador)
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/material/V40MigrationTest.java`, `material/MaterialBlocksFlowTest.java`

**Interfaces:**
- Produces: `public enum ItemBlock { RESOURCES, ACTIVITIES, ASSESSMENT, PROJECT, LIVE; public static ItemBlock defaultFor(ItemKind kind) }` (`ACTIVITIES` si `kind.isActivity()`, si no `RESOURCES`).
- Produces: `public record SectionRef(UUID id, UUID courseId, String title, int position, boolean live) {}`; en `Materials`: `Optional<SectionRef> section(UUID sectionId, Instant at)` (sin comprobar permisos: quien llama ya validó el acceso; `live = liveAt(at)`; vacío si no existe en la institución actual).
- Produces: `Materials.createActivityItem(UUID courseId, UUID sectionId, String title, ItemKind kind, ItemBlock block)`; la sobrecarga de 4 args delega con `ItemBlock.defaultFor(kind)`. `Materials.publishRecording(...)` crea el ítem con `LIVE`.
- Produces: `MaterialViews.ItemView` gana `ItemBlock block` justo después de `kind`. `MaterialRequests.CreateItem(ItemKind kind, String title, String url, UUID assetId, ItemBlock block)`, `CreateVideoUpload(…, ItemBlock block)` (último), `MoveItem(UUID sectionId, Integer position, ItemBlock block)` (nulo = conservar). `ActivityRequests.Create` y `AssignmentRequests.Create` ganan `ItemBlock block` opcional (último campo).
- Produces: `MaterialService.moveItem(UUID itemId, UUID targetSectionId, int position, ItemBlock block)`; `createLink/createYouTube/createFile(…, ItemBlock block)`; `createVideoUpload(…, ItemBlock block)`.

- [ ] **Step 1: Escribir `V40__unidades_apartados.sql`**

```sql
-- compat: additive
-- Curso por unidades (spec docs/superpowers/specs/2026-11-04-curso-por-unidades-diseno.md §4.2): apartado del ítem y unidad del evento.
ALTER TABLE course_item ADD COLUMN block text NOT NULL DEFAULT 'RESOURCES'
  CONSTRAINT course_item_block_ck CHECK (block IN ('RESOURCES','ACTIVITIES','ASSESSMENT','PROJECT','LIVE'));
UPDATE course_item SET block = 'ACTIVITIES' WHERE kind IN ('FORUM','ASSIGNMENT');
ALTER TABLE event ADD COLUMN section_id uuid REFERENCES course_section(id) ON DELETE SET NULL;
CREATE INDEX event_section_idx ON event (tenant_id, section_id) WHERE section_id IS NOT NULL;
```

- [ ] **Step 2: Escribir `V40MigrationTest` (mismo arnés que `V39MigrationTest`: `owner(tenant, j -> …)`, `TestFixtures`)**

```java
@Test void migrationHeaderIsAdditive()        // lee el recurso classpath:db/migration/V40__unidades_apartados.sql; primera línea == "-- compat: additive"
@Test void itemBlockDefaultsAndCheck()        // INSERT course_item(kind FILE, sin block) → block = 'RESOURCES'; INSERT con block 'OTRO' → DataIntegrityViolationException
@Test void eventSectionFkSetsNullOnDelete()   // event con section_id; DELETE course_section → SELECT section_id IS NULL
@Test void eventSectionIndexExists()          // pg_indexes WHERE indexname = 'event_section_idx' → 1
```

- [ ] **Step 3: Ejecutar y ver fallar** — `cd backend && ./mvnw -q test -Dtest=V40MigrationTest` → FAIL (recurso inexistente / columna `block` ausente).

- [ ] **Step 4: Crear `ItemBlock` y `SectionRef`; en `CourseItem` añadir `@Enumerated(EnumType.STRING) @Column(nullable = false) private ItemBlock block = ItemBlock.RESOURCES;`, `getBlock()`, `setBlock(ItemBlock)`; las fábricas `file/link/video/activity` ganan un último parámetro `ItemBlock block` (nulo → `defaultFor(kind)`).**

- [ ] **Step 5: Ejecutar `V40MigrationTest`** → PASS.

- [ ] **Step 6: Escribir `MaterialBlocksFlowTest` (integración, como `MaterialFlowTest`: docente y estudiante de `TestFixtures`, `MockMvc`/cliente de pruebas que ya use ese test)**

```java
@Test void createLinkDefaultsToResourcesAndAcceptsBlock()  // POST sections/{id}/items {kind:LINK,url} → block RESOURCES; con block:PROJECT → PROJECT
@Test void activityItemsDefaultToActivities()              // materials.createActivityItem(c, s, "Foro", FORUM) → ACTIVITIES; (…, ASSIGNMENT, ASSESSMENT) → ASSESSMENT
@Test void moveKeepsBlockWhenAbsentAndChangesItWhenGiven() // POST items/{id}/move {sectionId, position:0} conserva; {…, block:'LIVE'} cambia
@Test void moveDownInsideSameSectionLandsWhereDropped()    // [a(RESOURCES,0), x(ACTIVITIES,1), b(RESOURCES,2), c(RESOURCES,3)]; move a → position 2 ⇒ [x,b,a,c]
@Test void videoUploadTicketHonoursBlock()                 // POST courses/{id}/material/video-uploads {…, block:'LIVE'} → ítem con LIVE
@Test void publishedRecordingLandsInLive()                 // materials.publishRecording(...) → block LIVE
@Test void sectionRefReportsLiveness()                     // section(borrador, now).live == false; publicada → true; UUID ajeno → empty
@Test void itemViewCarriesBlock()                          // GET courses/{id}/material → $.sections[0].items[0].block == "RESOURCES"
```

- [ ] **Step 7: Ejecutar y ver fallar** — `./mvnw -q test -Dtest=MaterialBlocksFlowTest` → FAIL (compilación: firmas inexistentes).

- [ ] **Step 8: Implementar en `MaterialService`:** las altas reciben `ItemBlock block` (nulo → defecto); `moveItem(…, block)` hace `if (block != null) i.setBlock(block);` antes de `dest.add(...)`; `publishRecording` pasa `ItemBlock.LIVE`; `section(UUID, Instant)` = `sections.findById(id).map(s -> new SectionRef(s.getId(), s.getCourseId(), s.getTitle(), s.getPosition(), s.liveAt(at)))`. `MaterialViews.item(...)` añade `i.getBlock()`. Controlador: `b.block()` a cada llamada. `ActivityService.create` y `AssignmentService.create` ganan `ItemBlock block` y lo pasan a `createActivityItem(…, kind, block)`.

- [ ] **Step 9: Ejecutar** — `./mvnw -q test -Dtest='V40MigrationTest,MaterialBlocksFlowTest,MaterialFlowTest,ModularityTest,MigrationHeaderTest' -Dsurefire.failIfNoSpecifiedTests=false` y después el paquete `-Dtest='cloud.aulasvirtuales.lms.material.*Test,cloud.aulasvirtuales.lms.forum.*Test,cloud.aulasvirtuales.lms.assignment.*Test'` → PASS (ajustar los tests que construyen `ItemView`/`CreateItem` a mano).

- [ ] **Step 10: Commit** — `git add backend && git commit -m "feat(unidades): apartado del ítem (V40), altas y move con block, SPI section"`

---

### Task 2: Backend — unidades programadas como marcador bloqueado en la vista de estudiante

**Files:**
- Modify: `material/internal/MaterialViews.java:119-138`, `material/internal/ProgressService.java` (solo si cuenta secciones del DTO)
- Test: `material/MaterialBlocksFlowTest.java` (tres casos nuevos)

**Interfaces:**
- Produces: con `studentView`, una sección `SCHEDULED` con `publishAt > now` se emite como `SectionView(id, title, summary, position, SCHEDULED, publishAt, visibleToStudents=false, items=List.of())`. `DRAFT` no se emite nunca.

- [ ] **Step 1: Tests**

```java
@Test void studentViewListsFutureScheduledSectionAsLockedPlaceholder()  // visibleToStudents=false, items=[], publishAt presente, status SCHEDULED
@Test void studentViewStillHidesDraftSections()
@Test void progressIgnoresLockedPlaceholders()                           // GET courses/{id}/progress: sections sin el marcador; course.total no lo cuenta
```

- [ ] **Step 2: Ver fallar** — `./mvnw -q test -Dtest=MaterialBlocksFlowTest` → FAIL.
- [ ] **Step 3: Implementar en `MaterialViews.course`:** `if (studentView && !sectionLive) { if (s.getStatus() == PublicationStatus.SCHEDULED && s.getPublishAt() != null && s.getPublishAt().isAfter(now)) out.add(new SectionView(s.getId(), s.getTitle(), s.getSummary(), s.getPosition(), s.getStatus(), s.getPublishAt(), false, List.of())); continue; }`. Si `ProgressService` cuenta secciones desde el DTO, filtrar `visibleToStudents`.
- [ ] **Step 4: Ejecutar** `-Dtest='MaterialBlocksFlowTest,cloud.aulasvirtuales.lms.material.*Progress*Test'` → PASS.
- [ ] **Step 5: Commit** — `feat(unidades): la vista de estudiante incluye las unidades programadas como bloqueadas`

---

### Task 3: Backend — unidad del evento (`section_id`), vista, validación y grabaciones

**Files:**
- Modify: `calendar/internal/EventStore.java` (`Row.sectionId` tras `cohortId`, `withSection(UUID)`, SQL de `insert/update/find/between/futureOfSeries/allOfSeries/lastOfSeries`, `setSectionFrom(UUID seriesId, Instant from, UUID sectionId)`), `calendar/internal/EventService.java`, `calendar/internal/EventViews.java`, `calendar/internal/web/EventRequests.java`, `calendar/internal/RecordingPublisher.java`, `calendar/internal/web/EventRecordingController.java` (body `sectionId` opcional)
- Test: `calendar/EventSectionFlowTest.java`

**Interfaces:**
- Consumes: `Materials.section(UUID, Instant)` (Task 1).
- Produces: `EventViews.SectionView(UUID id, String title, int position)`; `EventView` gana `SectionView section` como último campo. `EventService.Spec` gana `SectionChange section` (último) con `public record SectionChange(UUID sectionId) {}`: `null` = sin cambio (al crear, sin unidad); `new SectionChange(null)` = quitar. `EventRequests.Create/Update` ganan `SectionBody section` con `public record SectionBody(UUID sectionId) { SectionChange toChange() }`. JSON: `{"section":{"sectionId":"…"}}` fija, `{"section":{"sectionId":null}}` quita, ausente no cambia.
- Produces: reglas en `EventService.create/update`: `courseId == null && sectionId != null` → `DomainException(ErrorCode.VALIDATION)`; `materials.section(sectionId, now)` vacío o `courseId` distinto → `VALIDATION`. Con `Scope.ALL` la unidad se propaga a las ocurrencias futuras (`store.setSectionFrom`), como la cohorte.
- Produces: en `views(rows, viewer)`, `section = materials.section(row.sectionId(), now)` → `SectionView` solo si `ref.live() || viewer puede editar el curso`; si no, `null`.
- Produces: `RecordingPublisher.publish(UUID eventId, UUID recordingId, UUID sectionId, String title)`: `sectionId == null` → `e.sectionId()`; ambos nulos → `VALIDATION`.

- [ ] **Step 1: Tests (`EventSectionFlowTest`, mismo arnés que los flow tests de `calendar/`)**

```java
@Test void createInCourseWithSectionReturnsSectionView()   // POST courses/{id}/events {…, section:{sectionId}} → $.section.id/title/position
@Test void institutionEventRejectsSection()                // POST tenant/events con section → 422
@Test void sectionOfAnotherCourseRejected()                // 422
@Test void updateWithNullSectionClearsAndAbsentKeeps()     // PATCH {"section":{"sectionId":null}} → null; PATCH {"title":"x"} → conserva
@Test void seriesUpdateAllPropagatesSection()              // PATCH ?scope=ALL → las ocurrencias futuras llevan la unidad
@Test void studentDoesNotSeeDraftSectionOnEvent()          // unidad en borrador: docente ve section; estudiante recibe null
@Test void rangeAndUpcomingCarrySection()                  // GET calendar?from&to&courseId y calendar/upcoming → events[].section
@Test void publishRecordingDefaultsToEventSection()        // POST events/{id}/recordings/{rid}/publish {title} → ítem en la unidad del evento, block LIVE
```

- [ ] **Step 2: Ver fallar** — `./mvnw -q test -Dtest=EventSectionFlowTest` → FAIL.
- [ ] **Step 3: Implementar.** Mapeo de `Row` en `EventStore` (`section_id`), `Spec`/`Requests`, validación, `views`, `RecordingPublisher`.
- [ ] **Step 4: Ejecutar** — `./mvnw -q test -Dtest='cloud.aulasvirtuales.lms.calendar.*Test,ModularityTest'` → PASS.
- [ ] **Step 5: Commit** — `feat(unidades): unidad opcional en los eventos del calendario y en la publicación de grabaciones`

---

### Task 4: Frontend — tipos, utilidades de apartados y copia

**Files:**
- Create: `frontend/src/lib/material/blocks.ts`, `blocks.test.ts`
- Modify: `lib/api/types.ts` (`export type ItemBlock = 'RESOURCES' | 'ACTIVITIES' | 'ASSESSMENT' | 'PROJECT' | 'LIVE'`; `MaterialItemDto.block: ItemBlock`), `lib/calendar/types.ts` (`EventView.section: { id: string; title: string; position: number } | null`; `EventInput.section?: { sectionId: string | null }`), `lib/material/outline.ts` (`applyItemMove(m, itemId, toSectionId, to, block?: ItemBlock)` escribe `block` en el ítem; `flattenItems` salta secciones con `!visibleToStudents`), `lib/material/hooks.ts` (`moveItem(id, sectionId, position, block?)`; `createLink/createYouTube(sectionId, url, title?, block?)`; `uploadFile(sectionId, file, { …, block? })`; `uploadVideo(sectionId, file, title?, { durationSeconds?, block? })`), `lib/material/upload.ts` y `video-uploads.ts` (el cuerpo lleva `block` solo si está definido), `lib/assignment/types.ts` (`CreateAssignmentInput.block?: ItemBlock`), `lib/community/types.ts` (`CreateActivityInput.block?: ItemBlock`), `lib/courses/cover.ts` (`export const coverForUnit = (position: number): Cover => COVERS[position % COVERS.length]!`), `lib/material/classroom.ts` (`export const unitHref = (courseId: string, sectionId: string) => \`/courses/${enc(courseId)}/units/${enc(sectionId)}\``), `messages/es.json`, `messages/en.json`.
- Test: `lib/material/outline.test.ts`, `lib/material/hooks.test.tsx` (cuerpos con `block`).

**Interfaces (`blocks.ts`):**
- `export const BLOCKS: readonly ItemBlock[] = ['RESOURCES','ACTIVITIES','ASSESSMENT','PROJECT','LIVE']`.
- `export const BLOCK_META: Record<ItemBlock, { icon: LucideIcon; cover: Cover; labelKey: \`block.${ItemBlock}\` }>` — iconos `BookOpen, Lightbulb, CircleCheck, Users, Play`; `cover` = `iris, sunset, sky, leaf, coral` (la cabecera de la tarjeta usa `COVER_CLASSES[cover]` con opacidad baja o los tokens `*-soft` del tema; nunca hex).
- `export function groupByBlock(items: readonly MaterialItemDto[]): Record<ItemBlock, MaterialItemDto[]>` (orden de sección dentro de cada apartado).
- `export function toSectionPosition(section: MaterialSectionDto, itemId: string, block: ItemBlock, indexInBlock: number): number` — listas sin `itemId`; `indexInBlock >= largo del apartado` ⇒ posición del último del apartado + 1 (o `items.length` si el apartado está vacío).
- `export const unitNumber = (s: Pick<MaterialSectionDto, 'position'>) => s.position + 1`.
- `export function unitTitle(s: Pick<MaterialSectionDto, 'title' | 'position'>, t: (key: string, values?: Record<string, string | number>) => string): { heading: string; overline: string | null }` — título que casa con `/^(unidad|secci[oó]n)\s+\d+$/i` ⇒ `{ heading: t('unitN', { n }), overline: null }`; si no `{ heading: s.title, overline: t('unitN', { n }) }` (`t` = `useTranslations('units')`).
- `export const isLockedSection = (s: MaterialSectionDto) => !s.visibleToStudents && s.status === 'SCHEDULED'`.

**Copia (namespace `units`, es / en):** `unitN` «Unidad {n}» / «Unit {n}»; `unitsLabel` «Unidades» / «Units»; `gridTitle` «Mis unidades de estudio» / «My study units»; `courseProgress` «Avance del curso» / «Course progress»; `block.RESOURCES` «Recursos de aprendizaje» / «Learning resources»; `block.ACTIVITIES` «Actividades de aprendizaje autónomo» / «Self-paced activities»; `block.ASSESSMENT` «Evaluación de la unidad» / «Unit assessment»; `block.PROJECT` «Proyecto interdisciplinario» / «Interdisciplinary project»; `block.LIVE` «Clases síncronas» / «Live classes»; `state.done` «Completada» / «Completed»; `state.inProgress` «En curso» / «In progress»; `state.available` «Disponible» / «Available»; `state.locked` «Bloqueada» / «Locked»; `opensOn` «Se abre el {date}» / «Opens on {date}»; `percentDone` «{percent} % completado» / «{percent}% completed»; `counts` «{resources, plural, one {# recurso} other {# recursos}} · {activities, plural, one {# actividad} other {# actividades}}»; `nextClass` «Próxima clase: {date}» / «Next class: {date}»; `nextDue` «Próxima entrega: {date}» / «Next due: {date}»; `due` «Entrega: {date}» / «Due: {date}»; `editContent` «Editar contenido» / «Edit content»; `editUnit` «Editar unidad» / «Edit unit»; `search` «Buscar en el contenido» / «Search the content»; `join` «Unirse a la clase» / «Join the class»; `recordings` «Grabaciones ({count})» / «Recordings ({count})»; `viewCalendar` «Ver en el calendario» / «View in the calendar»; `newClass` «Nueva clase» / «New class»; `noClasses` «No hay clases programadas» / «No classes scheduled»; `empty.RESOURCES` «Todavía no hay recursos en esta unidad»; `empty.ACTIVITIES` «Todavía no hay actividades»; `empty.ASSESSMENT.student` «El docente aún no publicó la evaluación de esta unidad»; `empty.ASSESSMENT.editor` «Agrega aquí la evaluación (una tarea). Los cuestionarios con intentos llegarán en otra entrega»; `empty.PROJECT` «Todavía no hay proyecto»; `blockMenu` «Apartado» / «Block»; `unitBadge` «Unidad {n} · {title}». Además en `material`: `sectionDefaultTitle` → «Unidad {n}», `addSection` → «Nueva unidad», `sectionsLabel` → «Unidades del curso», `editorSummary` → «{sections, plural, one {# unidad} other {# unidades}} · {items, …}», `deleteSectionConfirm` → «¿Eliminar la unidad «{title}»?», `sectionToggle` → «Mostrar u ocultar la unidad «{title}»», `moveTo` → «Mover a la unidad «{section}»». En `courses`: `tabContent` → «Unidades» / «Units». En `calendar.form`: `section` «Unidad» / «Unit», `sectionNone` «Sin unidad» / «No unit».

- [ ] **Step 1: Tests `blocks.test.ts`**

```ts
it('groupByBlock keeps the five keys in order and the section order inside each one');
it('toSectionPosition: moving down inside the block skips an item of another block', () => {
  // a(RESOURCES,0) x(ACTIVITIES,1) b(RESOURCES,2) c(RESOURCES,3); a → index 1 of RESOURCES
  expect(toSectionPosition(section, 'a', 'RESOURCES', 1)).toBe(2);
});
it('toSectionPosition: end of block goes right after its last item; empty block goes to the section end');
it('toSectionPosition: moving into another block uses that block list without the item');
it('unitTitle hides the overline for "Sección 3" and "Unidad 3" and keeps it for "Funciones lineales"');
it('isLockedSection is true only for scheduled placeholders');
```
`outline.test.ts`: `applyItemMove(..., 'LIVE')` deja `block: 'LIVE'`; `flattenItems` omite marcadores.

- [ ] **Step 2: Ver fallar** — `cd frontend && pnpm vitest run src/lib/material` → FAIL.
- [ ] **Step 3: Implementar** `blocks.ts`, tipos, hooks, outline, upload, cover, classroom y copia es/en.
- [ ] **Step 4: Ejecutar** `pnpm vitest run src/lib` + `pnpm typecheck` → PASS.
- [ ] **Step 5: Commit** — `feat(unidades): tipos, utilidades de apartados y copia`

---

### Task 5: Frontend — rejilla de unidades en la ficha (sustituye a `CourseHome`)

**Files:**
- Create: `courses/[id]/units/units-grid.tsx`, `unit-card.tsx`, `unit-state.ts`, `content-search.tsx`, `lazy.tsx` (`export const LazyUnitsGrid = dynamic(() => import('./units-grid').then((m) => m.UnitsGrid), { loading })`); tests `unit-state.test.ts`, `units-grid.test.tsx`, `content-search.test.tsx`.
- Modify: `content/content-tab.tsx`, `content/lazy.tsx` (quitar `LazyCourseHome`), `course-view.tsx`, `course-view.test.tsx`, `content/content-tab.test.tsx`.
- Delete: `content/course-home.tsx`, `content/course-home.test.tsx`.

**Interfaces:**
- Consumes: `useCourseMaterial(courseId, view)`, `useCourseProgress(courseId)`, `useCalendarRange(from, to, courseId)` con `from = startOfDay(today, timezone)`, `to = startOfDay(addDays(today, AHEAD_DAYS), timezone)` (exportar `AHEAD_DAYS` y `PAST_DAYS` desde `calendar/calendar-tab.tsx`; helpers de `calendar/format.ts`), `BLOCK_META`, `unitTitle`, `isLockedSection`, `coverForUnit`, `unitHref`.
- Produces (`unit-state.ts`): `export type UnitState = 'done' | 'inProgress' | 'available' | 'locked' | 'untracked'`; `export function unitState(section: MaterialSectionDto, progress: CourseProgress | undefined): { state: UnitState; percent: number | null }`; `export function unitContext(section: MaterialSectionDto, page: CalendarPage | undefined, opts: { now: number; timezone: string; locale: string; t: (k: string, v?: Record<string, string | number>) => string }): string | null` — prioridad: próxima clase (`events` con `section?.id === section.id` y `startsAt >= now`) → próxima entrega (`deadlines` cuyo `itemId` esté en la unidad) → `counts` (recursos = `RESOURCES`, actividades = el resto) → `null` si no hay ítems.
- Produces: `UnitsGrid({ courseId, view: 'student' | 'editor', timezone, canEdit, onEdit?: () => void })` — `h2` «Mis unidades de estudio», `ProgressBar` «Avance del curso» solo con `progress.tracked`, botón «Editar contenido» (`canEdit && onEdit`), rejilla `grid gap-6 sm:grid-cols-2 xl:grid-cols-3`, vacío `EmptyState` con `material.emptyStudentTitle/emptyStudent`, debajo `ContentSearch`.
- Produces: `UnitCard({ section, state, percent, context, href: string | null, cover, badge?: 'DRAFT' | 'SCHEDULED' })` — `NextLink` solo con `href`; overline/heading de `unitTitle`; estado en texto («Completada · 100 %», «Bloqueada · Se abre el 24 nov»); `badge` para la vista de editor.
- Produces: `ContentSearch({ courseId, sections, progress, preview })` — botón `aria-expanded` «Buscar en el contenido»; abierto: `Input` de búsqueda + `LazyVideoSearch` (si hay vídeo transcrito) + `OutlinePanel` filtrado con `filterByTitle` y `forceOpen`.
- `ContentTab({ courseId, canEdit })`: estudiante → `LazyUnitsGrid view="student"`; editor con `?edit=1` → `LazyContentEditor` (`trailing` = interruptor; en vista previa `LazyUnitsGrid view="student"`); editor sin `edit` → `LazyUnitsGrid view="editor" onEdit` que escribe `edit=1` con `history.replaceState`. La resolución de `?item=&t=` se conserva tal cual.
- `CourseView`: orden `content, community, calendar, participants, overview`; `fallback = showContent ? 'content' : space ? 'community' : 'overview'`.

- [ ] **Step 1: Tests**
  - `unit-state.test.ts`: `done` a 100; `inProgress` a 60; `available` a 0 con `tracked`; `untracked` sin seguimiento; `locked` para marcador; `unitContext` prefiere clase > entrega > conteos y devuelve `null` sin ítems.
  - `units-grid.test.tsx`: una tarjeta por unidad; «Unidad 2» como overline y «Funciones lineales» como título; una titulada «Sección 1» no repite el rótulo; la bloqueada no tiene `link` y dice «Bloqueada · Se abre el …»; «Avance del curso» solo con `tracked`; «Editar contenido» solo en `view="editor"` con `canEdit`; «Buscar en el contenido» abre y filtra; `expectNoA11yViolations`.
  - `course-view.test.tsx`: pestañas `['Unidades','Comunidad','Calendario','Acerca de']` (estudiante) y con `Participantes` (editor); por defecto «Unidades» en ambos; sin contenido y con espacio → «Comunidad»; `?tab=content` → «Unidades»; `?tab=community` sigue montando el muro.
  - `content-tab.test.tsx`: editor sin `edit` → rejilla + botón; `?edit=1` → editor; interruptor «Ver como estudiante» muestra la rejilla de estudiante; `?item=` válido → `router.replace` al aula en vista previa.
- [ ] **Step 2: Ver fallar** — `pnpm vitest run "src/app/tenant/(app)/courses/[id]"` → FAIL.
- [ ] **Step 3: Implementar; borrar `course-home.tsx` y su test; actualizar `content/lazy.tsx`.**
- [ ] **Step 4: Ejecutar** `pnpm vitest run "src/app/tenant/(app)/courses"` + `pnpm typecheck` + `pnpm lint` → PASS.
- [ ] **Step 5: Commit** — `feat(unidades): rejilla de unidades como portada de la ficha del curso`

---

### Task 6: Frontend — página de la unidad `/courses/{id}/units/{sectionId}`

**Files:**
- Create: `courses/[id]/units/[sectionId]/page.tsx`, `unit-view.tsx`, `units-rail.tsx`, `block-card.tsx`, `live-block.tsx`; tests `page.test.tsx`, `unit-view.test.tsx`, `block-card.test.tsx`, `live-block.test.tsx`.

**Interfaces:**
- `page.tsx`: `requireSession(\`/courses/${id}/units/${sectionId}\`, (access) => loadWithPrimary(serverApiOrNull<CourseDto>(…), [serverApi<CourseAccess>(…/access), serverApi<MyCourse[]>('/api/tenant/me/courses')]))`; `showContent = caps.canUpdate || roles.length > 0`, si no `redirect(courseHref)`; `view = caps.canUpdate && firstParam(sp.preview) !== '1' ? 'editor' : 'student'`; material inicial con `serverApi<CourseMaterialDto>(\`…/material${view === 'student' ? '?view=student' : ''}\`)`; si la unidad no está o (`isLockedSection` y `view === 'student'`) → `notFound()`. Pasa `initialMaterial` a `UnitView`, que lo siembra con `initialData` en `useCourseMaterial(courseId, view)` (misma clave `materialKey`).
- `UnitView({ courseId, course, sectionId, view, canEdit, timezone, initialMaterial })`: `CourseBreadcrumbs` con `trail=[{ label: heading }]`; grid `lg:grid-cols-[16rem_minmax(0,1fr)] gap-7`; cabecera (overline «{shortName} · Unidad n» o solo «{shortName}» si el título ya es «Unidad n», `h1`, resumen, chips `percentDone` con `progress.tracked` y `nextDue`/`nextClass` el más cercano); «Editar unidad» (`canEdit`) → `/courses/{id}?tab=content&edit=1&unit={sectionId}`; rejilla `grid gap-6 md:grid-cols-2 xl:grid-cols-3` con `BlockCard` ×4 (`PROJECT` con `xl:col-span-2`) y `LiveBlock`.
- `UnitsRail({ courseId, sections, progress, currentId })`: `nav aria-label={t('unitsLabel')}`; por unidad: punto `COVER_CLASSES[coverForUnit(position)]`, `heading`, estado como icono + `sr-only` (`state.*`); actual `aria-current="page"`; bloqueada sin enlace y `title={t('opensOn')}`; `< lg`: `flex gap-2 overflow-x-auto` con la piel de los chips del muro.
- `BlockCard({ block, items, courseId, progress, deadlines, preview, canEdit })`: `section aria-labelledby`; cabecera `BLOCK_META[block]` (icono + `t(labelKey)`); filas `button` → `router.push(learnHref(courseId, { item: item.id, preview }))` con `KIND_ICONS[item.kind]`, título, `itemMeta`, estado (`itemState`), «Entrega: {date}» si hay `deadline` con ese `itemId`; vacío `t(\`empty.${block}\`)` (`ASSESSMENT`: `.student`/`.editor` según `canEdit`).
- `LiveBlock({ courseId, sectionId, events, recordings, now, timezone, canEdit, meetingsEnabled })`: `events` = `page.events.filter((e) => e.section?.id === sectionId && Date.parse(e.endsAt) >= now)`; próxima en grande (fecha y hora con `formatTime`), `JoinLink`, hasta 3 siguientes, «Grabaciones (n)» con `recordings = items LIVE de tipo VIDEO` (cada una abre `learnHref`), «Ver en el calendario» → `/courses/{id}?tab=calendar`, «Nueva clase» (`canEdit`) → `LazyEventDialog courseId defaultTimezone meetingsEnabled initialSection={sectionId}`; sin nada: `noClasses`.

- [ ] **Step 1: Tests**
  - `page.test.tsx` (como `page.test.tsx` de la ficha): redirige sin contenido; `notFound` para unidad ausente y para marcador bloqueado si no edita; `view` `student`/`editor`/`student` con `?preview=1`.
  - `unit-view.test.tsx`: cinco tarjetas en orden; cabecera «MAT · Unidad 2» + «Funciones lineales»; para «Sección 2», solo «Unidad 2»; chips; «Editar unidad» solo `canEdit`; axe.
  - `block-card.test.tsx`: la fila abre `learnHref` con `preview`; «Entrega: …» desde `deadlines`; vacío de Evaluación por rol.
  - `live-block.test.tsx` (fixtures de `calendar/fixtures.ts`): próxima clase en la zona; «Unirse» dentro de la ventana; «Grabaciones (2)»; `noClasses`; «Nueva clase» abre el diálogo con la unidad.
- [ ] **Step 2: Ver fallar** — `pnpm vitest run "src/app/tenant/(app)/courses/[id]/units"` → FAIL.
- [ ] **Step 3: Implementar.**
- [ ] **Step 4: Ejecutar** + `pnpm typecheck` → PASS.
- [ ] **Step 5: Commit** — `feat(unidades): página de la unidad con los cinco apartados`

---

### Task 7: Frontend — índice del aula agrupado por apartado

**Files:**
- Modify: `content/outline-panel.tsx`, `content/outline-panel.test.tsx`, `content/classroom-view.tsx`, `content/classroom-view.test.tsx`.

**Interfaces:**
- `OutlinePanel`: no pinta `isLockedSection`; cabecera de unidad con `unitTitle(s, t).heading`; dentro del `ul` de la unidad, antes de las filas de cada apartado con ítems, `<li role="presentation"><p className="ds-overline px-2 pt-2">{t(BLOCK_META[block].labelKey)}</p></li>` siguiendo `BLOCKS`.
- `ClassroomView`: overline del artículo = `${unitTitle(entry.section, tu).heading} · ${tu(BLOCK_META[entry.item.block].labelKey)}`.

- [ ] **Step 1: Tests** — `outline-panel.test.tsx`: subtítulos solo de apartados con ítems y en orden; marcador bloqueado ausente; cuenta «hechos/total» intacta. `classroom-view.test.tsx`: overline «Unidad 2 · Recursos de aprendizaje»; «Siguiente» no entra en un marcador.
- [ ] **Step 2: Ver fallar.** → FAIL
- [ ] **Step 3: Implementar.**
- [ ] **Step 4: Ejecutar** `pnpm vitest run "src/app/tenant/(app)/courses/[id]/content"` → PASS.
- [ ] **Step 5: Commit** — `feat(unidades): índice del aula agrupado por apartado`

---

### Task 8: Frontend — editor del docente por apartados

**Files:**
- Create: `content/block-list.tsx`, `content/block-list.test.tsx` (sustituye a `section-items.tsx`, que se borra).
- Modify: `content/section-panel.tsx` (sin API nueva: recibe `BlockList` como `children`), `content/item-row.tsx`, `content/add-menu.tsx`, `content/content-editor.tsx`, `content/add-link-dialog.tsx`, `content/add-file-dialog.tsx`, `content/add-forum-dialog.tsx`, `content/add-assignment-dialog.tsx`, tests `content-editor.test.tsx`, `content-items.test.tsx`, `add-*-dialog.test.tsx`.

**Interfaces:**
- `BlockList({ courseId, section, sections, actions, onError, readOnly, timezone, events, meetingsEnabled })`: por cada `block` de `BLOCKS`: `h4` con icono y `t(labelKey)`, a la derecha `AddMenu block={block}` y, en `LIVE`, `Button` «Nueva clase» (`LazyEventDialog … initialSection={section.id}`); `SortableList listId={\`${section.id}:${block}\`} group="items" items={groupByBlock(section.items)[block]}`; `onMove(id, toList, to)` → `const [sectionId, block] = toList.split(':')`; comprueba que `sectionId` e `id` pertenecen al curso; `actions.moveItem(id, sectionId, toSectionPosition(target, id, block, to), block)`; vacío = `<p className="px-2 py-1 text-sm text-fg-muted">{t(\`empty.${block}\`)}</p>` (editor). En `LIVE`, antes de la lista, las clases de la unidad (`events.filter(e => e.section?.id === section.id)`) como filas compactas: fecha/hora (`formatTime`), `EventPlace`, `OwnerActions`.
- `ContentEditor`: `useCalendarRange(startOfDay(addDays(today, -PAST_DAYS)), startOfDay(addDays(today, AHEAD_DAYS)), courseId)` y pasa `events`/`meetingsEnabled` a cada `BlockList`; lee `?unit=` (`useSearchParams`) y, una vez, `fold.reveal(unit)` + `document.getElementById(\`unit-${unit}\`)?.scrollIntoView({ block: 'start' })` (añadir `id` al `Card` de `SectionPanel`).
- `AddMenu({ courseId, section, block, actions })`: pasa `block` a `createLink/createYouTube/uploadFile/uploadVideo` y a `LazyAddForumDialog`/`LazyAddAssignmentDialog` (prop `block`, que lo pone en `CreateActivityInput.block`/`CreateAssignmentInput.block`). El `AddMenu` de `headerExtra` en la cabecera de la unidad usa `block="RESOURCES"`.
- `ItemRow`: en `PublicationMenu`, `DropdownMenuSub` «Apartado» con cinco `DropdownMenuCheckboxItem` (actual marcado) → `actions.moveItem(item.id, item.sectionId, toSectionPosition(section, item.id, target, Number.MAX_SAFE_INTEGER), target)`; «Mover a la unidad {x}» envía `item.block`. (`ItemRow` recibe `section` además de `sections`.)

- [ ] **Step 1: Tests** — `block-list.test.tsx`: cinco cabeceras en orden; cada «Agregar» llama a `actions.createLink(..., block)` con su apartado (espiar `actions`); `onMove` dentro del apartado envía la posición de unidad traducida (fixture de spec §11.1 → `position 2`); vacío en una línea; «Nueva clase» solo en LIVE; las clases de la unidad se listan. `content-items.test.tsx`: submenú «Apartado» mueve con `block`; «Mover a la unidad» conserva `block`. `content-editor.test.tsx`: `?unit=` despliega esa unidad.
- [ ] **Step 2: Ver fallar.** → FAIL
- [ ] **Step 3: Implementar; borrar `section-items.tsx`.**
- [ ] **Step 4: Ejecutar** `pnpm vitest run "src/app/tenant/(app)/courses/[id]/content"` + `pnpm typecheck` + `pnpm lint` → PASS.
- [ ] **Step 5: Commit** — `feat(unidades): editor del docente por apartados`

---

### Task 9: Frontend — «Unidad» en el calendario y en las grabaciones

**Files:**
- Modify: `calendar/event-form.ts` (`EventDraft.sectionId: string`, `''` = sin unidad; `draftFrom` lo toma de `event.section?.id`; la función que convierte el borrador en `EventInput` emite `section: { sectionId: sectionId || null }` al crear, y al editar solo si cambió respecto a `event.section?.id ?? ''`), `calendar/event-dialog.tsx` (prop `initialSection?: string`; `Field` «Unidad» con `Select` solo si `courseId`; opciones = `useCourseMaterial(courseId, 'editor', !!courseId)` → `[{ value: '', label: t('form.sectionNone') }, ...sections.map(s => ({ value: s.id, label: unitTitle(s, tu).heading }))]`), `calendar/event-card.tsx` y `event-detail-dialog.tsx` (`Badge size="sm"` con `t('units.unitBadge', { n, title })` si `event.section`), `calendar/publish-recording-dialog.tsx` (prop `defaultSectionId?: string` → estado inicial del `Select`; `recordings-panel.tsx` pasa `event.section?.id`), `calendar/lazy.tsx` (propaga `initialSection`), tests `event-dialog.test.tsx`, `event-card.test.tsx`, `recordings-panel.test.tsx`.

**Interfaces:**
- Consumes: `EventView.section`, `EventInput.section` (Task 4); `unitTitle` (Task 4).
- Produces: `EventDialog`/`LazyEventDialog` aceptan `initialSection?: string` (usado por Tasks 6 y 8).

- [ ] **Step 1: Tests** — diálogo: «Unidad» solo con `courseId`; `initialSection` preseleccionado; crear envía `section.sectionId`; editar sin tocarlo no envía `section`; quitarla envía `{ sectionId: null }`. Tarjeta y detalle: insignia «Unidad 2 · Funciones lineales». Grabaciones: `defaultSectionId` preseleccionado en «Publicar en el curso…».
- [ ] **Step 2: Ver fallar.** → FAIL
- [ ] **Step 3: Implementar.**
- [ ] **Step 4: Ejecutar** `pnpm vitest run "src/app/tenant/(app)/courses/[id]/calendar"` + `pnpm typecheck` → PASS.
- [ ] **Step 5: Commit** — `feat(unidades): unidad en el diálogo de evento, tarjetas y publicación de grabaciones`

---

### Task 10: Presupuesto, E2E, verificación a ojo, ADR y memoria

**Files:**
- Modify: `frontend/scripts/check-bundle.mjs`, `frontend/e2e/material-flows.spec.ts`, `memory/context/estado-actual.md`, `memory/knowledge/aprendizajes.md`, `memory/tasks/backlog.md`, `memory/00-index.md`.
- Create: `memory/decisions/0097-curso-por-unidades-y-apartados.md`.

- [ ] **Step 1: Medir** — `cd frontend && pnpm build` → anotar `inicial / lazy / total` de `/tenant/courses/[id]`, `/tenant/courses/[id]/units/[sectionId]` y `/tenant/courses/[id]/learn`. Si la ficha supera 321 KB: mover a `React.lazy` lo que no se monta al cargar (submenú «Apartado», `EventDialog` del editor, `ContentSearch` abierto); si sigue por encima, subir `ROUTE_LIMITS_KB['/tenant/courses/[id]']` a lo medido con un comentario que cite ADR-0097 y la cifra.
- [ ] **Step 2: E2E** — en `material-flows.spec.ts`: `test('unidades: crear, agregar en dos apartados, publicar y verla como estudiante', …)`: el docente crea una unidad, agrega un enlace en Recursos y una tarea en Evaluación, publica unidad e ítems; el estudiante ve «Unidad 1» en la rejilla, entra y encuentra el enlace bajo «Recursos de aprendizaje» y la tarea bajo «Evaluación de la unidad»; `expectAccessible` en la rejilla y la página de unidad. Ejecutar `pnpm e2e --grep unidades` contra el entorno de desarrollo (`make up`, `infra/README.md`) → PASS.
- [ ] **Step 3: Revisión a ojo** — `demo.localhost:3000` (o el backend simulado de ADR-0070) a 800 y 1440 px: ficha como estudiante y como docente, página de unidad, editor con `?unit=`, aula, diálogo de evento con «Unidad». Lo que se desvíe del mockup se corrige aquí.
- [ ] **Step 4: ADR-0097** (`tipo: adr`, `estado: aceptada`, `fecha`, tags `[decision, frontend, backend, curso, unidades, apartados, calendario, bundle]`): contexto (tres referencias del usuario), decisión (unidad = sección; `block`; `event.section_id`; Unidades por defecto como enmienda a [[0070-ficha-del-curso-estilo-skool-comunidad-como-portada]] y [[0054-editor-docente-compacto]]; marcadores bloqueados; numeración por posición; ventana de 60/−30 días; cifras de bundle), consecuencias (no objetivos → backlog; pruebas; qué no se verificó).
- [ ] **Step 5: Memoria** — `estado-actual.md` (sección nueva arriba y `actualizado`), `aprendizajes.md` (traducción de posiciones excluyendo el ítem; qué hubo que diferir por bundle), `backlog.md` (cuestionarios con intentos y tiempo; metadatos del proyecto; «Calificaciones» y «Mensajes»; bloqueo secuencial; fecha de cierre editable de la unidad; progreso en «Mis cursos»; numeración sin huecos), `00-index.md` (spec, plan y ADR-0097).
- [ ] **Step 6: Suite completa** — `cd backend && ./mvnw -q verify` (anotar los fallos preexistentes de `V18MigrationTest` si siguen) y `cd frontend && pnpm test && pnpm typecheck && pnpm lint && pnpm build` → PASS.
- [ ] **Step 7: Commit** — `docs(unidades): ADR-0097, memoria, presupuesto y E2E`
