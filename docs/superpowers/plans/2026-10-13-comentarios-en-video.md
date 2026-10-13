# Comentarios anclados a un minuto del vídeo Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** En un vídeo alojado en S3, los matriculados dejan comentarios anclados a un segundo, los ven ordenados por tiempo y saltan al segundo pulsándolo.

**Architecture:** Un espacio de foro de tipo `VIDEO` por ítem de vídeo S3 (tabla `forum_video`, V21), creado de forma perezosa; cada comentario es un tema con `video_second`; el motor del foro (respuestas, reacciones, reportes, moderación, solo lectura) se reutiliza sin cambios. `Materials` gana una consulta pública del ítem de vídeo; el frontend añade un panel diferido bajo el reproductor y el soporte de enlace `?item=&t=`.

**Tech Stack:** Spring Boot 4 / Java 21 / Spring Modulith, PostgreSQL 17 con RLS, Flyway, JdbcClient, Testcontainers; Next.js 16 BFF, TanStack Query v5, next-intl es/en, Vitest + axe.

**Spec:** `docs/superpowers/specs/2026-10-13-comentarios-en-video-diseno.md` (autoridad; este plan es su argumento). Rama `feature/comentarios-video`. Patrones a seguir: `V19__forum_activity.sql` + `forum/internal/{ActivitySpaceVisibility, ActivityItemCleanup, ActivityStore, SpaceStore.ensureWall}` (espacio ligado a un ítem), `forum/internal/{ForumTopicService, TopicStore, ForumCursor, ForumViews}` (temas y cursores), `forum/internal/ForumNotifier.link` (enlaces de aviso), `RlsInvariantTest.EXPECTED`, `frontend/src/lib/community/*` (cliente, hooks, claves) y `frontend/src/components/ui/native-video.tsx`.

## Global Constraints

- Última migración existente: V20 → la nueva es **V21**, aditiva (tabla nueva, columna nullable, CHECK de `forum_space.kind` ampliado con DROP/ADD).
- Solo vídeo con `MediaProvider.S3` y estado `READY`; Bunny, YouTube y cualquier otro ítem ⇒ `by-item` responde 404 y nunca se crea espacio. `ItemKind.VIDEO` es el único ítem admitido.
- `video_second`: entero 0..86 399 (CHECK en BD y validación en servidor); si el ítem declara `durationSeconds` no puede superarlo; obligatorio al crear un tema en un espacio `VIDEO` y **prohibido** (422) en cualquier otro espacio. Varios comentarios en el mismo segundo son válidos.
- Título automático del tema: `m:ss` (o `h:mm:ss` desde una hora), categoría fija `GENERAL`; el cliente no manda título, categoría ni adjuntos en un espacio `VIDEO`.
- Un espacio `VIDEO` se comporta como `OPEN` (política) y hereda la regla de solo lectura del curso; sin `close_at`. Sin capabilities nuevas.
- El espacio se crea con `INSERT … ON CONFLICT (item_id) DO NOTHING` en transacción nueva (patrón `SpaceStore.ensureWall`); dos peticiones simultáneas dejan un solo espacio.
- Visibilidad: `SpaceVisibility` para `VIDEO` = el ítem del material es visible para quien pregunta (como `ActivitySpaceVisibility`); si no, 404.
- Orden de temas en `VIDEO`: `video_second ASC, created_at ASC, id ASC`, cursor opaco propio validado (cualquier cursor ajeno o corrupto ⇒ 422, nunca 500); el muro y las actividades **no cambian** de orden ni de cursor.
- `forum` posee el espacio; `material`/`media` no dependen de `forum` (Spring Modulith, `ModularityTest`). RLS forzada en `forum_video` (entra en `RlsInvariantTest.EXPECTED`).
- Frontend: paridad es/en (prueba existente), axe, `isError` de TanStack v5 puede coexistir con datos (no ocultar comentarios ya cargados), presupuesto de bundle 300 KB por ruta (ruta del curso hoy 290 KB; el gate cuenta los chunks de `next/dynamic`; `/tenant/admin/site` 298 KB no se toca).
- `Messages` devuelve la clave si falta el texto: toda clave nueva en es y en.
- Sin Bunny/YouTube, rangos de minutos, adjuntos, interruptor por vídeo, ni búsqueda de comentarios (fuera de alcance).

## Review Focus

1. **Dos aperturas simultáneas de los comentarios de un vídeo** no pueden crear dos espacios ni fallar con 500 (T3).
2. **Un vídeo no S3, no READY, en borrador, de otro curso o de otra institución** responde 404 idéntico a "no existe"; nunca revela que existe ni crea filas (T3).
3. **Límites de `videoSecond`** (−1, 0, 86 399, 86 400, no numérico, mayor que la duración declarada, enviado fuera de un espacio `VIDEO`) y **varios comentarios en el mismo segundo con cursor estable** (T4).
4. **El muro y las actividades no cambian** (orden, cursor, respuestas JSON, avisos) y los eventos de gamificación no se emiten para `VIDEO` (T4).
5. **El enlace del aviso** `?item=&t=` se interpreta de forma segura (t no numérico/negativo/enorme se ignora), el vídeo se posiciona tras `loadedmetadata` sin autoplay y reanudar tras caducar la URL no pierde el segundo (T5).

---

### Task 1: Migración V21 e invariantes de RLS

**Files:**
- Create: `backend/src/main/resources/db/migration/V21__forum_video.sql`, `backend/src/test/java/cloud/aulasvirtuales/lms/forum/V21MigrationTest.java`
- Modify: `backend/src/test/java/cloud/aulasvirtuales/lms/RlsInvariantTest.java` (añadir `forum_video` a `EXPECTED`)

**Interfaces:**
- Produces: `forum_space.kind` CHECK admite `'WALL','ACTIVITY','VIDEO'` (DROP/ADD de `forum_space_kind_check`); tabla `forum_video(space_id uuid PRIMARY KEY REFERENCES forum_space(id) ON DELETE CASCADE, tenant_id uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE, item_id uuid NOT NULL UNIQUE REFERENCES course_item(id) ON DELETE CASCADE, created_at timestamptz NOT NULL DEFAULT now())` con `ENABLE` + `FORCE ROW LEVEL SECURITY` y política `tenant_isolation` (USING y WITH CHECK `tenant_id = app_current_tenant()`), igual que `forum_activity` en V19; columna `forum_topic.video_second int NULL CHECK (video_second IS NULL OR video_second BETWEEN 0 AND 86399)`; índice `forum_topic_video_idx ON forum_topic(space_id, video_second, created_at, id) WHERE video_second IS NOT NULL`.

- [ ] **Step 1: Write the failing tests** — `V21MigrationTest`: `kindAcceptsVideoAndStillRejectsOthers`, `forumVideoIsUniquePerItem`, `deletingTheItemDeletesTheVideoSpaceAndItsTopics`, `deletingTheCourseDeletesEverything`, `videoSecondRejectsOutOfRangeValues` (−1 y 86 400 fallan; 0 y 86 399 valen), `videoSecondMayBeNullForExistingTopics`, `rlsHidesOtherTenantsRows` (dos instituciones, como `V20MigrationTest`; la inserción cruzada se rechaza con "row-level security"), `topicVideoIndexIsPartial`. Añadir `forum_video` a `RlsInvariantTest.EXPECTED`.
- [ ] **Step 2: Run** `cd backend && ./mvnw -q test -Dtest='V21MigrationTest,RlsInvariantTest'` → FAIL.
- [ ] **Step 3: Implement** `V21__forum_video.sql` con la forma de V19 (cabecera citando la spec §3).
- [ ] **Step 4: Run** los mismos tests y `V18MigrationTest,V19MigrationTest,V20MigrationTest` → PASS.
- [ ] **Step 5: Commit** `feat(video): migración V21 con espacios de comentarios de vídeo`.

---

### Task 2: `Materials.videoItem` (consulta pública del ítem de vídeo)

**Files:**
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/material/VideoItemView.java`; Test: `backend/src/test/java/cloud/aulasvirtuales/lms/material/VideoItemQueryTest.java`
- Modify: `material/Materials.java`, `material/internal/MaterialService.java` (o el servicio que implementa `Materials`; seguir cómo se implementó `activityItem`)

**Interfaces:**
- Consumes: `ItemKind.VIDEO`, `media.Videos`/`VideoView` (`provider`, `status`, `durationSeconds`), la regla de visibilidad ya usada por `activityItem` (`visibleToCurrentUser`: edita el material del curso, o ítem y sección vivos).
- Produces: `public record VideoItemView(UUID itemId, UUID sectionId, String title, MediaProvider provider, VideoStatus status, Integer durationSeconds, boolean visibleToCurrentUser)` y `Optional<VideoItemView> Materials.videoItem(UUID courseId, UUID itemId)`: vacío si el ítem no existe, no es del curso o no es `ItemKind.VIDEO`; exige poder ver el curso (misma semántica que `activityItem`: el llamador comprueba `canView` antes). No depende de `forum`.

- [ ] **Step 1: Write the failing tests** — `VideoItemQueryTest` (servicio real): `returnsS3VideoWithDurationAndStatus`, `returnsEmptyForNonVideoItems` (PAGE/FILE/LINK/FORUM), `returnsEmptyForAnotherCoursesItem`, `reportsProviderYoutubeAndBunny`, `visibleToCurrentUserFollowsPublication` (borrador: el docente lo ve, el estudiante no), `durationMayBeNull`, `otherTenantItemIsNotFound` (RLS).
- [ ] **Step 2: Run** `cd backend && ./mvnw -q test -Dtest='VideoItemQueryTest'` → FAIL.
- [ ] **Step 3: Implement** el record, el método de la interfaz y su implementación reutilizando la carga del ítem y la vista del vídeo que ya existen (sin duplicar la regla de visibilidad: extraerla si hace falta, dejando `activityItem` intacto).
- [ ] **Step 4: Run** el test nuevo + paquete `material` + `ModularityTest` → PASS.
- [ ] **Step 5: Commit** `feat(video): consulta pública del ítem de vídeo en el material`.

---

### Task 3: Espacio `VIDEO`: creación perezosa, visibilidad, `by-item` y limpieza

**Files:**
- Create: `forum/internal/VideoSpaces.java` (creación/consulta del espacio de un ítem), `forum/internal/VideoSpaceVisibility.java` (o ampliar `ActivitySpaceVisibility` con el caso `VIDEO`, lo que deje una sola implementación de `SpaceVisibility`), `forum/internal/web/ForumVideoController.java`; Test: `forum/internal/web/ForumVideoSpaceFlowTest.java`
- Modify: `forum/internal/SpaceView.java` (`Kind.VIDEO`), `forum/internal/SpaceStore.java` (mapear `VIDEO`; método para hallar/crear el espacio por ítem y devolver el id del ítem de un espacio `VIDEO`), `forum/internal/ActivityItemCleanup.java` (o un listener paralelo: `ItemDeleted` con `kind == VIDEO` borra el espacio), y cualquier `switch` exhaustivo sobre `Kind` que deje de compilar.

**Interfaces:**
- Consumes: `Materials.canView`, `Materials.videoItem` (Task 2), `ForumAccess` (resolución del curso y del espacio), `SpaceStore` patrón `ensureWall`, `ActivitySpaceVisibility`.
- Produces: `GET /api/tenant/courses/{courseId}/forum/video/by-item/{itemId}` → `{spaceId, durationSeconds|null, writable}`; crea el espacio si no existe (`INSERT INTO forum_space(id, tenant_id, course_id, kind) …` + `INSERT INTO forum_video … ON CONFLICT (item_id) DO NOTHING`, en transacción `REQUIRES_NEW`, releyendo después) cuando el ítem es `ItemKind.VIDEO`, `provider == S3`, `status == READY` y `visibleToCurrentUser`; en cualquier otro caso 404 (mismo cuerpo que "no existe", sin crear filas). Exige poder ver el foro del curso (misma comprobación que las demás rutas). `SpaceVisibility` para `VIDEO`: `materials.canView(course)` y `materials.videoItem(course, itemId).map(visibleToCurrentUser)` con el `itemId` de `forum_video`; sin fila `forum_video` ⇒ no visible. Un espacio `VIDEO` nunca aparece en el muro ni en las rutas de actividades (los endpoints de actividad responden 409/404 como hoy para un espacio sin `forum_activity`).

- [ ] **Step 1: Write the failing tests** — `ForumVideoSpaceFlowTest` (endpoints reales, fixtures de `ForumActivityFixture`/`ForumFlowSupport`; vídeo S3 READY creado por la vía normal del material): `byItemCreatesTheSpaceOnceForS3ReadyVideo`, `twoSimultaneousOpensCreateOneSpace` (dos hilos con latch), `byItemIsIdempotent`, `bunnyAndYoutubeVideosAre404AndCreateNothing`, `nonVideoItemsAre404`, `videoNotReadyIs404`, `draftVideoIs404ForStudentsAndOkForTeacher`, `otherCourseItemIs404`, `otherTenantItemIs404`, `unenrolledUserIs404`, `studentCanReadTheSpaceTopicsList` (vacía, 200), `deletingTheItemDeletesTheSpace`, `deletingTheCourseDeletesTheSpace`, `videoSpaceIsNotReachableThroughActivityRoutes`, `wallAndActivitiesStillBehaveTheSame` (subconjunto representativo del flujo existente).
- [ ] **Step 2: Run** `cd backend && ./mvnw -q test -Dtest='ForumVideoSpaceFlowTest'` → FAIL.
- [ ] **Step 3: Implement** según Interfaces; estudiar `SpaceStore.ensureWall`, `ActivitySpaceVisibility`, `ActivityItemCleanup` y `ForumActivitiesController` (rutas `/api/tenant/courses/{courseId}/forum/…`, cómo se resuelven usuario y curso) y copiar las convenciones; sin dependencias nuevas de otros módulos que no sean sus API públicas.
- [ ] **Step 4: Run** el test nuevo, el paquete `forum` completo, `ModularityTest`, `RlsInvariantTest` → PASS.
- [ ] **Step 5: Commit** `feat(video): espacio de comentarios por vídeo S3 y consulta por ítem`.

---

### Task 4: Comentarios con segundo: crear, ordenar, resumen y aviso

**Files:**
- Create: `forum/internal/VideoComments.java` (formato del título `m:ss`, validación de `videoSecond`); Test: `forum/internal/VideoCommentsTest.java`, `forum/internal/web/ForumVideoCommentsFlowTest.java`
- Modify: `forum/internal/ForumTopicService.java` (crear tema en espacio `VIDEO`; `create(SpaceRef, …)` recibe `videoSecond`), `forum/internal/TopicStore.java` (`insert` con `video_second`; `Row.videoSecond`; ordenación y cursor propios para `VIDEO`), `forum/internal/ForumCursor.java` (cursor `V|second|createdAt|id`), `forum/internal/ForumViews.java` (`TopicSummary.videoSecond`, nulo fuera de `VIDEO`), `forum/internal/web/ForumRequests.java` + el controlador de temas (campo `videoSecond`), `forum/internal/ForumNotifier.java` (enlace de aviso para `VIDEO`)

**Interfaces:**
- Consumes: Task 3 (`SpaceView.Kind.VIDEO`, `forum_video`, `Materials.videoItem` para la duración declarada), `SpacePolicies` (un espacio `VIDEO` ⇒ política abierta), `ForumAccess.requireWrite`.
- Produces: `POST …/forum/spaces/{spaceId}/topics` en un espacio `VIDEO` con cuerpo `{body, videoSecond}`: 422 si falta `videoSecond`, es negativo, supera 86 399 o supera `durationSeconds` declarado, o si vienen `title`/`category`/`attachmentIds`; el servidor fija título `VideoComments.title(videoSecond)` (`"3:42"`, `"1:02:05"`) y categoría `GENERAL`; en cualquier otro espacio, enviar `videoSecond` ⇒ 422. `GET …/topics` en `VIDEO`: orden `video_second ASC, created_at ASC, id ASC`, cursor `ForumCursor.VideoTopic(second, createdAt, id)` con prefijo propio (un cursor del muro no vale aquí ni al revés ⇒ 422), `TopicSummary.videoSecond` (Integer, null fuera de `VIDEO`). Aviso `forum.reply` de un tema `VIDEO`: enlace `/courses/{courseId}?item={itemId}&t={videoSecond}` (resolver el `itemId` desde `forum_video` y el segundo desde el tema; si falta el ítem, omitir el aviso con un warn sin PII, como hace `link` para actividades). No se emiten `ActivityPostPublished` ni `AnswerAccepted` para `VIDEO` (condición `kind == ACTIVITY` existente; añadir prueba).

- [ ] **Step 1: Write the failing tests** — `VideoCommentsTest` (unitario): `titleFormats` (0→`0:00`, 59→`0:59`, 222→`3:42`, 3725→`1:02:05`, 86399→`23:59:59`). `ForumVideoCommentsFlowTest`: `studentCreatesCommentAtASecond`, `titleAndCategoryAreFixed`, `missingSecondIs422`, `secondBoundaries` (−1 y 86 400 ⇒ 422; 0 y 86 399 ⇒ 201), `secondAboveDeclaredDurationIs422` (duración declarada 120: 120 vale, 121 no), `secondOnNonVideoSpaceIs422` (muro y actividad), `titleCategoryAttachmentsRejectedInVideoSpace`, `severalCommentsAtTheSameSecondAreValid`, `listIsOrderedBySecondThenCreated`, `cursorIsStableWithTies` (4 comentarios en el mismo segundo, páginas de 2 sin duplicados ni saltos), `foreignOrCorruptCursorIs422`, `wallCursorRejectedInVideoSpace`, `summaryExposesVideoSecond`, `wallAndActivityTopicOrderUnchanged`, `repliesReactionsReportsHideAndDeleteWorkInVideoSpace`, `readOnlyAfterCourseEnds`, `unenrolledCannotComment`, `replyNoticeLinksToItemWithSecond`, `noGamificationEventsForVideoSpaces`.
- [ ] **Step 2: Run** `cd backend && ./mvnw -q test -Dtest='VideoCommentsTest,ForumVideoCommentsFlowTest'` → FAIL.
- [ ] **Step 3: Implement** según Interfaces. La ordenación y el cursor de `VIDEO` son una rama explícita en `TopicStore.page` (no tocar el SQL ni el cursor del muro/actividades); la validación contra la duración usa `Materials.videoItem`.
- [ ] **Step 4: Run** los tests nuevos + paquete `forum` completo + paquete `gamification` + `ModularityTest` + `RlsInvariantTest` → PASS.
- [ ] **Step 5: Commit** `feat(video): comentarios anclados a un segundo con orden y aviso`.

---

### Task 5: Frontend — cliente, `NativeVideo` controlable y enlace `?item=&t=`

**Files:**
- Create: `frontend/src/lib/video-comments/{types.ts,api.ts,hooks.ts,keys.ts}` (+ pruebas junto a cada archivo), `frontend/src/lib/video-comments/time.ts` (+ `time.test.ts`)
- Modify: `frontend/src/components/ui/native-video.tsx` (+ prueba), `frontend/src/lib/community/{types.ts,api.ts}` (`videoSecond` en `TopicSummary`, `videoSecond` en la entrada de `createTopic`, sin romper el muro), `frontend/src/app/tenant/(app)/courses/[id]/content/{video-player.tsx,item-viewer.tsx,material-viewer.tsx}` (+ pruebas), `frontend/messages/{es,en}.json`

**Interfaces:**
- Consumes: `GET tenant/courses/{courseId}/forum/video/by-item/{itemId}` y las rutas por espacio (Tasks 3–4); convenciones de `lib/community/{api,hooks,keys}.ts`.
- Produces: `formatSecond(s: number): string` y `parseSecond(raw: string | null): number | null` en `time.ts` (`parseSecond` devuelve `null` para vacío, no entero, negativo o > 86 399); `useVideoSpace(courseId, itemId, enabled)` (clave propia en `keys.ts`); `NativeVideo` acepta `controlRef?: React.Ref<NativeVideoControl>` con `NativeVideoControl { currentTime(): number; seek(seconds: number, play?: boolean): void; pause(): void }` (sin alterar reanudación tras caducar la URL, reintentos ni subtítulos) y `initialTime?: number` (posiciona tras `loadedmetadata` sin reproducir); `VideoPlayer` pasa `controlRef`/`initialTime` y solo en proveedor S3; `MaterialViewer`/`ItemViewer` leen `?item=` y `?t=` (con `useSearchParams`): abren el ítem indicado y pasan `initialTime` solo si `parseSecond` es válido; un `item` desconocido se ignora sin error.

- [ ] **Step 1: Write the failing tests:** `time.test.ts` (`formatSecond`: 0→`0:00`, 222→`3:42`, 3725→`1:02:05`; `parseSecond`: `"222"`→222, `"-1"`, `"abc"`, `"1.5"`, `"86400"`, `""`, `null`→null), `native-video.test.tsx` (`controlExposesCurrentTimeAndSeek`, `seekPlaysWhenAsked`, `initialTimeAppliesAfterLoadedMetadataWithoutAutoplay`, `resumeAfterExpiredUrlKeepsTheSecond` — comportamiento existente intacto), `material-viewer.test.tsx` (`opensTheItemFromTheQuery`, `invalidTimeIsIgnored`, `unknownItemIsIgnored`), hooks/api (`usesTheBffRouteAndKey`, `createTopicSendsVideoSecond`, `wallCreateTopicUnchanged`), paridad es/en.
- [ ] **Step 2: Run** `cd frontend && npx vitest run src/lib/video-comments src/components/ui "src/app/tenant/(app)/courses/[id]/content"` → FAIL.
- [ ] **Step 3: Implement.** **Step 4: Run** pruebas, `npx tsc --noEmit`, `npx eslint .`, i18n y `npm_config_engine_strict=false pnpm build` (anotar el peso de la ruta del curso, 290 KB de partida) → PASS.
- [ ] **Step 5: Commit** `feat(video): cliente de comentarios, vídeo controlable y enlace al minuto`.

---

### Task 6: Frontend — panel «Comentarios del vídeo»

**Files:**
- Create: `frontend/src/app/tenant/(app)/courses/[id]/content/video-comments/{panel.tsx,lazy.tsx,comment-form.tsx}` (+ `.test.tsx` de cada uno)
- Modify: `content/video-player.tsx` (monta el panel diferido bajo el reproductor S3), `frontend/messages/{es,en}.json` (`videoComments.*`), componentes del foro de `app/tenant/(app)/courses/[id]/community/` solo para parametrizarlos por `spaceId`/`basePath` si aún no lo están (sin cambiar el muro)

**Interfaces:**
- Consumes: `useVideoSpace`, `NativeVideoControl`/`initialTime` (Task 5), hooks por espacio de `lib/community` (`useTopics`, `useCreateTopic`, `useTopic`, reply, reacciones, reportes) y el editor Markdown del foro; Task 3–4 (API).
- Produces: `VideoCommentsPanel({ courseId, itemId, control })`: botón «Comentar en m:ss» (toma `control.currentTime()` redondeado hacia abajo y llama a `control.pause()`), formulario (Markdown, validación con `bodyProblem`, doble envío bloqueado, aborto al desmontar), lista ordenada por minuto (cada comentario muestra su minuto como `<button>` con nombre accesible «Ir al minuto m:ss» que hace `control.seek(s, true)`), respuestas/reacciones/reportes/moderación con los componentes existentes; estados: cargando (skeleton), vacío («Aún no hay comentarios»), error sin datos (`Alert` con reintento), error con datos (datos visibles + aviso discreto); solo lectura (`writable=false`) oculta el botón y el formulario con el aviso existente; el panel no se monta para proveedor distinto de S3 ni mientras `by-item` responde 404. Diferido con `next/dynamic` en `lazy.tsx`.

- [ ] **Step 1: Write the failing tests:** `commentButtonTakesTheCurrentSecondAndPauses`, `submitCreatesTheCommentAtThatSecond`, `doubleSubmitIsBlocked`, `clickingAMinuteSeeksAndPlays`, `listIsOrderedByMinute`, `emptyState`, `errorWithoutDataShowsRetry`, `errorWithDataKeepsTheComments`, `readOnlyHidesTheFormButKeepsTheList`, `panelNotShownForYoutubeBunnyOrWhenSpaceIs404`, `repliesAndReactionsReuseForumComponents`, `hasNoAxeViolations`, paridad es/en.
- [ ] **Step 2: Run** `cd frontend && npx vitest run "src/app/tenant/(app)/courses/[id]/content"` → FAIL.
- [ ] **Step 3: Implement** (panel tras `next/dynamic`, reutilizando todo lo posible de lo ya cargado por el foro). **Step 4: Run** pruebas, la suite completa de vitest, `npx tsc --noEmit`, `npx eslint .`, i18n y `npm_config_engine_strict=false pnpm build` + gate de bundle: la ruta del curso debe seguir ≤ 300 KB. Si no cabe, mover el panel a una ruta propia (`/courses/[id]/content/[itemId]/comments`) y dejar un enlace; informar en el reporte con las cifras.
- [ ] **Step 5: Commit** `feat(video): panel de comentarios bajo el reproductor`.

---

### Task 7: Despliegue, ADR, memoria y verificación final

**Files:**
- Create: `memory/decisions/0047-comentarios-de-video-sobre-el-motor-del-foro.md`, `memory/tasks/0006-despliegue-comentarios-video.md`
- Modify: `docs/deploy.md` (§18), `memory/decisions/README.md`, `memory/context/estado-actual.md`, `memory/00-index.md`, `memory/context/foro-hoja-de-ruta.md` (4c hecho en rama; 4b sigue), `memory/tasks/backlog.md`, `memory/knowledge/aprendizajes.md`, spec (§12 enmiendas durante la ejecución, factual)

- [ ] **Step 1:** ADR (formato de 0042–0046): comentarios sobre el motor del foro con espacio `VIDEO` y `forum_video`, solo S3 (por qué Bunny/YouTube quedan fuera y qué haría falta), título/categoría automáticos, orden y cursor propios, `Materials.videoItem`, enlace `?item=&t=`, límites (duración desconocida, sin respaldo de comentarios, sin adjuntos), umbral de bundle. `deploy.md` §18: V21 aditiva con DROP/ADD del CHECK de `forum_space.kind` (probar sobre copia de producción), orden respecto de V20, reconstruir `app` ×2 y los Workers, gate de bundle con cifras reales, humo opcional (GET `by-item` con un ítem real), límites conocidos. Guion `0006`.
- [ ] **Step 2:** `cd backend && ./mvnw -q verify; echo EXIT=$?` y leer los totales de `target/surefire-reports`; frontend `npx vitest run` completo, `npx tsc --noEmit`, `npx eslint .`, `npm_config_engine_strict=false pnpm build` y citar tamaños (ruta del curso, la más pesada y su margen) → todo en verde; si algo falla, reportar sin tocar código de la feature.
- [ ] **Step 3:** Actualizar la memoria con cifras reales y SHAs; no escribir ningún número que no venga de una orden ejecutada o del ledger. Sin menciones de modelos en los archivos del repositorio.
- [ ] **Step 4: Commit** `docs(video): ADR, despliegue y memoria de los comentarios de vídeo`.
