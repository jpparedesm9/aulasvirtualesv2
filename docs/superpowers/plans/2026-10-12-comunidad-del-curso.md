# Comunidad del curso (muro de foro por curso) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Un muro de conversación por curso (categorías fijas, temas, respuestas en 2 niveles, reacciones, no leídos, adjuntos S3, búsqueda, moderación posterior) con avisos por el módulo `notification`.

**Architecture:** Módulo Spring Modulith `forum` (API pública vacía; implementación en `internal`) con tablas por tenant bajo RLS forzada (`V18`), almacenes `JdbcTemplate`/`JdbcClient` como en `notification`, autorización por capability en el nodo del curso + matrícula, Markdown validado fail-closed en el servidor, frontend Next.js en rutas nuevas con carga diferida.

**Tech Stack:** Spring Boot 4 / Java 21, PostgreSQL 17 (tsvector `spanish`), Flyway, Testcontainers; Next.js 16, TanStack Query, next-intl (es/en), Vitest + axe.

**Spec:** `docs/superpowers/specs/2026-10-12-comunidad-del-curso-diseno.md` (autoridad vinculante; este plan es su argumento). Decisiones del usuario: [[foro-hoja-de-ruta]].

## Global Constraints

- Rama `feature/foro-comunidad`; base `main` en `76a2c8a` (última migración V17 → esta es `V18__forum.sql`; Flyway sin out-of-order).
- Módulos Modulith: API pública en la raíz del paquete, implementación en `internal`; `forum` nadie depende de él; `shared` es `OPEN`. Nunca importar `*.internal.*` de otro módulo.
- Toda tabla nueva: `tenant_id` + `ENABLE`/`FORCE ROW LEVEL SECURITY` + política `tenant_isolation` (`tenant_id = app_current_tenant()`), sin `GRANT` (privilegios por defecto como V9+). El dueño de la migración es SUPERUSER en producción: todo `UPDATE/INSERT … SELECT` de backfill filtra explícitamente por `tenant_id`.
- Controladores: `@PreAuthorize("hasRole('USER')")` a nivel de clase (excluye tokens de plataforma); un `@PreAuthorize` de método reemplaza al de clase.
- Errores: `DomainException(ErrorCode.X)`; el texto de un 422 genérico no llega al cliente (usar propiedades estructuradas si hace falta). Código nuevo: `FORUM_READ_ONLY` (409, `error.forum.read-only`) en `ErrorCode` y en `messages*.properties`.
- Textos: es y en completos; `Messages` devuelve la clave si falta el texto → las pruebas de completitud leen los `.properties`.
- Paginación por cursor con tiempos en µs y años 1..9999 (patrón `notification.internal.Cursor`); `limit` por defecto 20, máximo 50.
- Reglas de contenido: cuerpo 1..10 000, título 1..200, ≤ 5 adjuntos por mensaje, edición hasta 15 min o mientras no tenga respuestas; categoría `ANNOUNCEMENTS` solo con `forum:announce`.
- Frontend: tokens de tema, es/en, axe sin violaciones, `prefers-reduced-motion`; presupuesto **300 KB gzip por ruta** (`pnpm build` lo comprueba; margen del shell ≈ 3 KB: editor y renderizado con `next/dynamic`).
- Sin tiempo real; sin menciones, seguir temas, digest, calificación, IA (fuera de alcance, spec §1).
- Commits terminan con `Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>` y `Claude-Session: https://claude.ai/code/session_01GkwYs4VhtEQzfPuLP6WnPa`. Los implementadores no hacen push; el controlador sí.

## Rulings iniciales (enmiendas a la spec detectadas al planificar)

- **R-a (Markdown e imágenes).** La portada (`lib/site/markdown.tsx`) solo admite párrafos, negrita, cursiva, listas y enlaces. El muro añade citas (`> `) y vídeo de YouTube (línea que contiene solo la URL). Las **imágenes no van en el Markdown**: los adjuntos se muestran bajo el cuerpo del mensaje (las imágenes en línea con `<img>`, el resto como descarga). Evita un `![](…)` que la política fail-closed tendría que validar y ocultar.
- **R-b (política de URLs compartida).** `SiteUrlPolicy` (módulo `site`) es lo que valida enlaces fail-closed; `forum` no puede importarlo. Se **mueve sin cambiar lógica** a `shared.markdown.SafeUrlPolicy` (Task 2) y `site` y `forum` la usan.
- **R-c (acceso).** `canView = permissions.has(user, forum:view, courseNode) && !courses.isHiddenFor(course, user) && (enrollments.isEnrolled(user, course) || permissions.has(user, forum:moderate, courseNode))`; fallo ⇒ 404 si no puede ver el curso, 403 si lo ve pero carece de la capability de escritura. Estudiantes y docentes reciben el rol en el nodo del curso al matricularse (`Permissions.assignRole`), por eso la capability se evalúa en el nodo.
- **R-d (destinatarios del anuncio).** Se añade `Enrollments.enrolledUserIds(UUID courseId): List<UUID>` (matrículas `effective`), API pública del módulo `enrollment`.

## Review Focus

1. **Markdown hostil** (HTML crudo, `javascript:`, `//evil`, enlaces de referencia, esquemas con mayúsculas/Unicode, `\`, control, 10 001 caracteres) ⇒ rechazado en el servidor; en el cliente el renderizador nunca emite HTML ni `href` inseguro. (Tasks 3, 12)
2. **Contenido oculto/eliminado** nunca viaja a no moderadores: ni en el tema, ni en la búsqueda, ni en conteos de reacciones, ni en adjuntos, ni en el parámetro de un aviso. (Tasks 6, 8, 9)
3. **Adjuntos ajenos o reutilizados**: un `assetId` de otro usuario, de otro tenant, con otro propósito, `PENDING`, o ya ligado a otro mensaje ⇒ 422. (Task 6)
4. **Autor eliminado** (`author_id` NULL por `ON DELETE SET NULL`): lista, tema, aviso y búsqueda siguen funcionando con «Usuario eliminado». (Tasks 6, 13)
5. **Frontera de solo lectura**: curso que termina exactamente en `endAt`, tema cerrado, reactivación y vuelta a cerrar; moderar sigue permitido. (Tasks 4, 8)

---

### Task 1: Migración V18, propósito `FORUM_ATTACHMENT`, capabilities y roles

**Files:**
- Create: `backend/src/main/resources/db/migration/V18__forum.sql`
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/storage/AssetPurpose.java` (añade `FORUM_ATTACHMENT`); `.../storage/internal/AssetTypePolicy.java` (tipos permitidos del propósito: `image/png`, `image/jpeg`, `image/webp`, `image/gif`, `application/pdf`, `text/plain`; ningún vídeo) y donde se resuelva `maxUploadBytes` por propósito (nueva propiedad `app.forum.max-attachment-bytes`, 10 MiB por defecto; el efectivo nunca supera el tope técnico del PUT); `.../access/Capabilities.java` (+ `ALL`); `.../access/internal/DefaultRoles.java`; `backend/src/main/resources/application.yml`; `backend/src/test/java/cloud/aulasvirtuales/lms/RlsInvariantTest.java` (`EXPECTED`); `.../backup/BackupFlowTest.java` (`excluded`).
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/forum/V18MigrationTest.java` (patrón de `notification/V17MigrationTest`)

**Interfaces:**
- Consumes: tablas `tenant`, `course`, `app_user`, `asset`, `role`, `role_capability`, `scope_node` (arquetipos `STUDENT`, `TEACHER`, `EDITING_TEACHER`, `MANAGER`).
- Produces: tablas `forum_space`, `forum_topic`, `forum_post`, `forum_reaction`, `forum_read`, `forum_report`, `forum_attachment` exactamente como en spec §3 (más `forum_topic.last_activity_by uuid REFERENCES app_user ON DELETE SET NULL`, enmienda a de la spec); constantes `Capabilities.FORUM_VIEW="forum:view"`, `FORUM_POST="forum:post"`, `FORUM_ANNOUNCE="forum:announce"`, `FORUM_MODERATE="forum:moderate"`, `FORUM_REOPEN="forum:reopen"`.

- [ ] **Step 1: Write the failing tests** in `V18MigrationTest`: `createsSevenTablesWithForcedRls`; `postDepthRejectsThree` (insert con `depth=3` falla; `depth=0` con `parent_id` no nulo falla; `depth>0` sin `parent_id` falla); `topicCategoryRejectsUnknown`; `reactionKindRejectsUnknown`; `reportIsUniquePerReporter`; `spaceIsUniquePerCourse`; `bodySearchMatchesSpanishStemming` (`body='Corriendo ejercicios'` coincide con `plainto_tsquery('spanish','ejercicio')`); `deletingCourseCascadesEverything`; `deletingAuthorKeepsPostWithNullAuthor`; `assetPurposeAcceptsForumAttachment`; `backfillGrantsCapabilitiesByArchetypeOnlyWithinTenant` (dos tenants con roles; tras ejecutar el bloque de backfill sobre un tenant nuevo, STUDENT tiene `forum:view`,`forum:post`; TEACHER/EDITING_TEACHER además `forum:announce`,`forum:moderate`; MANAGER las cinco; nunca capabilities de un tenant en roles de otro). Añade `forum_*` a `RlsInvariantTest.EXPECTED`.
- [ ] **Step 2: Run** `cd backend && ./mvnw -q -Dtest=V18MigrationTest,RlsInvariantTest test` → FAIL (tablas inexistentes).
- [ ] **Step 3: Implement** `V18__forum.sql` siguiendo el DDL de spec §3 (checks de longitud, `depth`, generated `tsvector` con `to_tsvector('spanish', …)`, índices de spec §3, `ON DELETE CASCADE`/`SET NULL` indicados, RLS forzada, `DROP/ADD CONSTRAINT asset_purpose_check` incluyendo `FORUM_ATTACHMENT`, y un bloque `DO $$` de backfill por arquetipo copiando el patrón de `V14__site_home_maintenance.sql` líneas 68–95). Añade capabilities y `DefaultRoles`; propiedades `app.forum.*` (ver Task 11 para las de retención) en `application.yml`. `forum_*` entra en `BackupFlowTest.excluded`.
- [ ] **Step 4: Run** los mismos tests más `AssetTypePolicy` existentes y `ModularityTest` → PASS.
- [ ] **Step 5: Commit** `feat(foro): migración V18, propósito FORUM_ATTACHMENT y capabilities`.

---

### Task 2: Mover la política de URLs a `shared`

**Files:**
- Move: `.../site/internal/content/SiteUrlPolicy.java` → `.../shared/markdown/SafeUrlPolicy.java` (clase pública `SafeUrlPolicy`, mismos métodos estáticos y constantes, **sin cambio de lógica**); `src/test/.../site/internal/content/SiteUrlPolicyTest.java` → `src/test/.../shared/markdown/SafeUrlPolicyTest.java`
- Modify: `SiteContentValidator.java`, `MaintenanceService.java` (usan `SafeUrlPolicy`)

**Interfaces:**
- Produces: `cloud.aulasvirtuales.lms.shared.markdown.SafeUrlPolicy` con `isSafeUrl(String)`, `unsafeMarkdownLinks(String): List<String>` y las constantes `UNSUPPORTED_*`, `MAX_URL_LENGTH`.

- [ ] **Step 1:** Run `./mvnw -q -Dtest='SiteUrlPolicyTest,SiteContentValidator*,Maintenance*' test` → PASS (línea base).
- [ ] **Step 2:** `git mv` ambos ficheros; renombrar clase y `package`; actualizar imports y referencias (`grep -rn SiteUrlPolicy backend` debe quedar vacío). Actualizar el comentario «espejo» de `frontend/src/lib/site/safe-url.ts` (ahora «Espejo de SafeUrlPolicy»).
- [ ] **Step 3:** Run los mismos tests + `ModularityTest` → PASS con los mismos casos (cualquier cambio de comportamiento es un defecto).
- [ ] **Step 4: Commit** `refactor(shared): mover la política de URLs de la portada a shared`.

---

### Task 3: `ForumMarkdownValidator` y reglas de contenido

**Files:**
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/forum/internal/ForumMarkdownValidator.java`, `.../forum/internal/ForumProperties.java` (`@ConfigurationProperties("app.forum")`: `maxAttachmentBytes`, `editWindow=PT15M`, `reportRetention=P90D`, `cleanupDelay=PT24H`, `cleanupInitialDelay=PT10M`, `defaultPageSize=20`, `maxPageSize=50`), `forum/package-info.java`
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/forum/internal/ForumMarkdownValidatorTest.java`, `ForumPropertiesTest.java`

**Interfaces:**
- Consumes: `SafeUrlPolicy.unsafeMarkdownLinks(String)`, `DomainException(ErrorCode.VALIDATION)`.
- Produces: `final class ForumMarkdownValidator` con `static String requireBody(String raw)` (recorta extremos, `\r\n`→`\n`, exige 1..10 000, rechaza controles salvo `\n`/`\t`, rechaza `unsafeMarkdownLinks` no vacío, rechaza `![`) devolviendo el texto normalizado, y `static String requireTitle(String raw)` (1..200, sin controles, una sola línea).

- [ ] **Step 1: Failing tests** (`@ParameterizedTest` con `assertThatThrownBy(...).isInstanceOf(DomainException.class)` y `.extracting(code)=VALIDATION`): rechaza `"<script>alert(1)</script>"`, `"[x](javascript:alert(1))"`, `"[x](JaVaScRiPt:alert(1))"`, `"[x](//evil.test)"`, `"[x][ref]\n\n[ref]: https://a.test"`, `"<https://a.test>"`, `"![img](https://a.test/x.png)"`, `"[x](http://a.test)"` (solo https o ruta interna, como la portada), `"[x](/\\evil)"`, `"a\u0000b"`, cadena de 10 001 caracteres, cuerpo vacío o solo espacios, título de 201 caracteres y título con `\n`; acepta `"**hola** [curso](/courses/1)"`, `"> cita\n\n- a\n- b"`, `"https://youtu.be/dQw4w9WgXcQ"` (línea solo-URL de YouTube; el texto plano no es un enlace) y texto con acentos/emoji. `ForumPropertiesTest` fija los valores por defecto (patrón `NotificationPropertiesTest`, registrar el `@ConfigurationPropertiesScan` si hiciera falta).
- [ ] **Step 2: Run** `./mvnw -q -Dtest='ForumMarkdownValidatorTest,ForumPropertiesTest' test` → FAIL.
- [ ] **Step 3: Implement** ambos tipos; `requireBody` delega en `SafeUrlPolicy` y añade solo lo propio del foro (`![`, controles, longitudes).
- [ ] **Step 4: Run** → PASS. `ModularityTest` → PASS.
- [ ] **Step 5: Commit** `feat(foro): validación fail-closed del Markdown y propiedades`.

---

### Task 4: Acceso por curso, solo lectura y espacio

**Files:**
- Create: `forum/internal/ForumAccess.java`, `forum/internal/SpaceStore.java`
- Modify: `shared/error/ErrorCode.java` (+ `FORUM_READ_ONLY`), `messages.properties`, `messages_en.properties` (`error.forum.read-only`)
- Test: `forum/internal/ForumAccessTest.java` (integración con `AbstractIntegrationTest` y `TestFixtures`/`TenantApi`; patrón de `material/MaterialFlowSupport`: admin, docente, alumna y visita)

**Interfaces:**
- Consumes: `Courses.require/find/isHiddenFor`, `Permissions.has(userId, cap, nodeId)`, `Enrollments.isEnrolled`, `AuthenticatedPrincipal.current()`.
- Produces:
  - `record SpaceView(UUID id, UUID courseId, boolean writable, boolean reopened)`.
  - `ForumAccess`: `Ctx requireView(UUID courseId)` (regla R-c; devuelve `Ctx(CourseView course, UUID userId, SpaceView space, boolean canPost, boolean canAnnounce, boolean canModerate, boolean canReopen)`), `Ctx requireWrite(UUID courseId)` (`canPost` y `space.writable`, si no 403/409 `FORUM_READ_ONLY`), `Ctx requireModerate(UUID courseId)` (`forum:moderate`; **no** exige escribible), `Ctx requireReopen(UUID courseId)`. 
  - `SpaceStore`: `SpaceView ensure(UUID courseId, Instant courseEndAt, Instant now)` (`INSERT … ON CONFLICT DO NOTHING` + lectura) y `void setReopened(UUID courseId, boolean reopened)`; `writable = courseEndAt == null || now.isBefore(courseEndAt) || reopened_at != null`.

- [ ] **Step 1: Failing tests** `ForumAccessTest`: `studentEnrolledCanViewAndPost`; `outsiderGets404`; `unenrolledAdminWithModerateCanView` (el MANAGER sin matrícula entra por `forum:moderate`); `hiddenCourseIs404ForStudent`; `studentCannotAnnounceNorModerate`; `ensureIsIdempotentUnderConcurrency` (dos hilos, una fila); `courseEndedMakesWriteConflictButViewWorks`; `exactlyAtEndAtIsReadOnly`; `reopenedSpaceAcceptsWritesAfterEnd`; `moderateAllowedInReadOnly`; `suspendedEnrolmentCannotView`.
- [ ] **Step 2: Run** → FAIL.
- [ ] **Step 3: Implement** según firmas; `ForumAccess` es un `@Component` que centraliza la regla (única fuente, como `MaterialAccess`).
- [ ] **Step 4: Run** → PASS.
- [ ] **Step 5: Commit** `feat(foro): acceso por curso, solo lectura y espacios`.

---

### Task 5: Tipos de aviso y destinatarios

**Files:**
- Create: `forum/internal/ForumNotificationTypes.java` (`@Component implements NotificationTypes`), `forum/internal/ForumNotifier.java`
- Modify: `enrollment/Enrollments.java` (+ `List<UUID> enrolledUserIds(UUID courseId)`), `enrollment/internal/EnrollmentService.java`, `enrollment/internal/repo/EnrollmentRepository.java`; `messages.properties`/`messages_en.properties` (`notification.forum.announcement.*`, `.reply.*`, `.moderated.*` con la misma forma que `notification.system.test.*`: título, cuerpo, cuerpo de correo)
- Test: `forum/internal/ForumNotificationTypesTest.java`, `forum/internal/ForumNotifierTest.java`, ampliar `enrollment/EnrollmentsTest` (o el test existente de `Enrollments`), `notification/internal/NotificationMessagesCompletenessTest` debe cubrir los tipos nuevos

**Interfaces:**
- Consumes: `NotificationType(code, defaultMode, mandatory)`, `NotificationRequest(type, recipients, actorId, courseId, params, link)`, `NotificationRequest.clampParam`, `Notifications.publish`.
- Produces: tipos `forum.announcement` (`ALL`, obligatorio), `forum.reply` (`IN_APP`, no), `forum.moderated` (`ALL`, obligatorio). `ForumNotifier`: `announcement(CourseView, UUID actorId, String actorName, UUID topicId, String title)`, `reply(CourseView, UUID actorId, String actorName, UUID topicId, UUID recipientId, String title)`, `moderated(CourseView, UUID actorId, UUID topicId, UUID recipientId, String what)` (cada uno llama `publish` con `link="/courses/{id}/community/{topicId}"`, parámetros truncados con `clampParam`, y **omite** al autor como destinatario del propio aviso o a un destinatario nulo).

- [ ] **Step 1: Failing tests:** los tres tipos registrados con modo/obligatoriedad exactos y sin colisión de códigos; `announcementGoesToAllEnrolledExceptAuthor` (alumna y docente reciben; el autor no); `replyDoesNotNotifySelf`; `replyToDeletedAuthorIsSkipped`; `paramsAreClamped` (título de 200+ caracteres); `enrolledUserIdsReturnsOnlyEffectiveEnrolments` (suspendida/expirada no); completitud de textos es/en para los tres tipos.
- [ ] **Step 2: Run** → FAIL.
- [ ] **Step 3: Implement.** `enrolledUserIds` con consulta sobre `findByCourseIdAndEffectiveTrue` o equivalente (distinct).
- [ ] **Step 4: Run** → PASS (incluye `ModularityTest`: `forum` solo usa APIs públicas de `enrollment`, `notification`, `catalog`).
- [ ] **Step 5: Commit** `feat(foro): tipos de aviso y destinatarios del anuncio`.

---

### Task 6: Temas, mensajes y lectura (crear, listar, abrir, responder)

**Files:**
- Create: `forum/internal/TopicStore.java`, `forum/internal/PostStore.java`, `forum/internal/AttachmentStore.java`, `forum/internal/ForumCursor.java`, `forum/internal/ForumService.java`, `forum/internal/ForumViews.java` (records de salida), `forum/internal/web/ForumController.java`, `forum/internal/web/ForumRequests.java`
- Test: `forum/internal/web/ForumTopicsFlowTest.java`, `forum/internal/ForumCursorTest.java`, `forum/internal/PostStoreTest.java`

**Interfaces:**
- Consumes: `ForumAccess` (Task 4), `ForumMarkdownValidator` (Task 3), `ForumNotifier` (Task 5), `Assets.findAll`, `UserAccounts` (nombres de autor).
- Produces (HTTP, `/api/tenant/courses/{courseId}/forum`, spec §6):
  - `GET /topics?category=&cursor=&limit=` → `{items:[TopicSummary], nextCursor}` con `TopicSummary(id, category, title, author{id,name}|null, pinned, closed, unread, replyCount, lastActivityAt, createdAt, excerpt, reactions{LIKE,HELPED,CELEBRATE,mine})`; orden `pinned_at DESC NULLS LAST, last_activity_at DESC, id DESC`; `ForumCursor` codifica `(pinned?, lastActivityAt µs, id)`, rechaza años fuera de 1..9999 con 422 (no 500).
  - `POST /topics` body `{category,title,body,attachmentIds[]}` → 201 `TopicView`; categoría `ANNOUNCEMENTS` sin `forum:announce` ⇒ 403; publica `ForumNotifier.announcement`.
  - `GET /topics/{id}?cursor=&limit=` → `TopicView(topic, posts:[PostView], nextCursor)`; `PostView(id, parentId, depth, author|null, body|null, hidden, deleted, editedAt, createdAt, attachments:[{assetId,filename,contentType,sizeBytes,url}], reactions{counts,mine}, canEdit, canDelete)`; **oculto/eliminado ⇒ `body=null`, `attachments=[]`, reacciones vacías para quien no es moderador ni autor**; actualiza `forum_read` (UPSERT `last_read_at=now`).
  - `POST /topics/{id}/posts` body `{parentId,body,attachmentIds[]}` → 201 `PostView`; `parentId` debe ser el post raíz (depth→1) o un post de depth 1 (depth→2), en el mismo tema; tema cerrado ⇒ 409; incrementa `reply_count`, `last_activity_at`; publica `ForumNotifier.reply` al autor del post padre.
  - Reglas de adjuntos: ≤ 5; cada `assetId` debe ser `READY`, propósito `FORUM_ATTACHMENT`, `ownerUserId == userId`, y no estar en `forum_attachment` aún; si no ⇒ 422.
- `unread(topic, user)` = (no hay `forum_read` o `last_activity_at > last_read_at`) y `last_activity_by` distinto del usuario.

- [ ] **Step 1: Failing tests (`ForumTopicsFlowTest`, flujo completo con `TenantApi`):** `studentCreatesTopicAndSeesItInWall`; `announcementsRequiresAnnounceCapability` (alumna 403, docente 201, y se publica el aviso a la alumna); `listOrdersPinnedThenLastActivity`; `cursorWalksAllPagesWithoutRepeats` (3 temas, `limit=1`); `manipulatedCursorIs422NotFiveHundred` (años 0, 10000, basura base64); `unreadFlagFlipsAfterOpeningAndBackOnNewReply`; `ownLastActivityIsNotUnread`; `replyNestingStopsAtDepthTwo` (respuesta a depth 2 ⇒ 422); `replyParentMustBelongToTopic`; `closedTopicRejectsReply409`; `replyNotifiesParentAuthorOnly`; `deletedAuthorShowsNullAuthor` (borrar al usuario ⇒ la lista y el tema siguen, `author=null`); `attachmentOfAnotherUserIs422`, `attachmentPendingIs422`, `attachmentReusedInSecondPostIs422`, `attachmentOfOtherTenantIs422`, `sixAttachmentsIs422`; `outsiderGets404OnEveryEndpoint`; `otherTenantCannotReadTopic` (RLS). `ForumCursorTest`: round-trip, µs, años 1 y 9999 válidos, 0 y 10000 rechazados. `PostStoreTest`: inserción por lote de adjuntos y orden `(created_at, id)`.
- [ ] **Step 2: Run** `./mvnw -q -Dtest='ForumTopicsFlowTest,ForumCursorTest,PostStoreTest' test` → FAIL.
- [ ] **Step 3: Implement** almacenes con `JdbcTemplate`/`JdbcClient` y `ForumService` transaccional (cada escritura dentro de una transacción, `publish` dentro de ella); `ForumViews` construye las vistas ocultando según `canSeeHidden = isModerator || isAuthor`; URLs de adjuntos vía `Assets.downloadUrl(assetId, inline)` con `inline` solo para imágenes; controlador delgado, `@PreAuthorize("hasRole('USER')")` en la clase.
- [ ] **Step 4: Run** los tests anteriores + `ForumAccessTest` + `ModularityTest` → PASS.
- [ ] **Step 5: Commit** `feat(foro): temas, mensajes y marca de lectura`.

---

### Task 7: Editar, borrar y reaccionar

**Files:**
- Create: `forum/internal/ReactionStore.java`
- Modify: `ForumService`, `ForumController`, `PostStore`
- Test: `forum/internal/web/ForumPostsFlowTest.java`

**Interfaces:**
- Produces: `PUT /posts/{id}` body `{body}` → `PostView` (autor; hasta `editWindow` tras `created_at`, o mientras el post no tenga respuestas; marca `edited_at`; vuelve a validar Markdown); `DELETE /posts/{id}` → 204 (autor o moderador; con respuestas ⇒ `deleted_at=now()` y cuerpo reemplazado por cadena vacía y adjuntos retirados; sin respuestas ⇒ borrado físico, `reply_count` ajustado; borrar el post raíz borra el tema); `PUT /posts/{id}/reaction` body `{kind}` → 200 (`INSERT … ON CONFLICT (post_id,user_id) DO UPDATE SET kind`), `DELETE /posts/{id}/reaction` → 204 idempotente. Ambos exigen `requireWrite`.

- [ ] **Step 1: Failing tests:** `authorEditsWithinWindow`; `editAfterWindowWithRepliesIs403`; `editAfterWindowWithoutRepliesIsAllowed`; `editRevalidatesMarkdown` (422 con `<script>`); `otherStudentCannotEditOrDelete`; `deleteWithRepliesLeavesTombstone` (el hijo sigue; el cuerpo del padre es `null` y `deleted=true`); `deleteWithoutRepliesRemovesAndAdjustsCount`; `deleteRootRemovesTopic`; `moderatorCanDeleteAnyone`; `reactionUpsertChangesKind`; `twoConcurrentReactionsFromSameUserLeaveOneRow`; `removeReactionIsIdempotent`; `reactionInReadOnlyCourseIs409`; `reactionKindInvalidIs422`; `reactionOnHiddenPostByStudentIs404`.
- [ ] **Step 2: Run** → FAIL. **Step 3: Implement.** **Step 4: Run** → PASS.
- [ ] **Step 5: Commit** `feat(foro): edición, borrado y reacciones`.

---

### Task 8: Moderación, reportes y reactivación

**Files:**
- Create: `forum/internal/ReportStore.java`, `forum/internal/web/ForumModerationController.java`
- Modify: `ForumService` (o `ModerationService.java` si `ForumService` supera ~400 líneas), `TopicStore`, `PostStore`
- Test: `forum/internal/web/ForumModerationFlowTest.java`

**Interfaces:**
- Produces: `POST /posts/{id}/report` body `{reason}` (≤ 500; una vez por usuario, la segunda ⇒ 200 idempotente sin duplicar); `POST /posts/{id}/hide` y `/unhide` (`forum:moderate`; `hide` pone `hidden_at/hidden_by` y avisa `moderated` al autor; **no exige escribible**); `PUT`/`DELETE /topics/{id}/pin` y `/close` (`pinned_at`, `closed_at/closed_by`; cerrar avisa `moderated` al autor del tema; fijar/cerrar **exigen escribible**); `GET /reports?cursor=` → pendientes con el contenido y el motivo; `POST /reports/{id}/resolve` body `{resolution: DISMISSED|HIDDEN}` (`HIDDEN` oculta el post); `PUT`/`DELETE /forum/reopen` (`forum:reopen`, `SpaceStore.setReopened`).

- [ ] **Step 1: Failing tests:** `studentCannotHidePinCloseOrSeeReports` (403); `hideShowsTombstoneToStudentsAndContentToModerator`; `hiddenPostHiddenInTopicListExcerptSearchAndReactionCounts` (excerpt del tema oculto ya no filtra el cuerpo); `hideNotifiesAuthorWithMandatoryType`; `unhideRestores`; `reportTwiceBySameUserKeepsOneRow`; `reportReasonTooLongIs422`; `resolveHiddenHidesPost`; `resolveDismissedKeepsPost`; `pinPutsTopicFirst`; `closeBlocksReplies`; `reopenEnablesWritesAfterCourseEnd` y `reopenDeleteClosesAgain`; `moderationInReadOnlySpaceIsAllowedExceptPinAndClose`; `onlyManagerCanReopen` (docente 403).
- [ ] **Step 2: Run** → FAIL. **Step 3: Implement.** **Step 4: Run** → PASS.
- [ ] **Step 5: Commit** `feat(foro): moderación, reportes y reactivación`.

---

### Task 9: Búsqueda

**Files:**
- Modify: `PostStore`, `TopicStore`, `ForumService`, `ForumController`
- Test: `forum/internal/web/ForumSearchFlowTest.java`

**Interfaces:**
- Produces: `GET /search?q=&cursor=&limit=` → `{items:[{topicId, postId, topicTitle, snippet, author|null, createdAt, category}], nextCursor}` usando `websearch_to_tsquery('spanish', :q)` sobre `body_search` y `forum_topic.title_search`, ordenado por `ts_rank` descendente y `id` (cursor `(rank, id)`); `q` de 2..100 (si no ⇒ 422); excluye siempre `hidden_at`/`deleted_at` (también para moderadores: la búsqueda no es herramienta de moderación) y el contenido de otros cursos o tenants; `snippet` con `ts_headline` **escapado** (se devuelve texto plano; el frontend nunca inserta HTML).

- [ ] **Step 1: Failing tests:** `findsBySpanishStemmingAndAccents` («matemáticas» encuentra «matematica»); `findsTitleAndBody`; `neverReturnsHiddenOrDeleted`; `neverReturnsOtherCourseOrTenant`; `tooShortQueryIs422`; `operatorsInQueryAreHarmless` (`"a' OR 1=1 --"`, `"& | !"`); `snippetIsPlainText` (un cuerpo con `<b>` no se devuelve como HTML); `paginatesStably`.
- [ ] **Step 2: Run** → FAIL. **Step 3: Implement.** **Step 4: Run** → PASS.
- [ ] **Step 5: Commit** `feat(foro): búsqueda de texto completo`.

---

### Task 10: Subida de adjuntos

**Files:**
- Create: `forum/internal/web/ForumAttachmentsController.java` (o método en `ForumController`)
- Modify: `ForumService`
- Test: `forum/internal/web/ForumAttachmentsFlowTest.java` (con `InMemoryObjectStorage` como `MaterialFlowSupport`)

**Interfaces:**
- Consumes: `Assets.requestUpload(new UploadRequest(filename, contentType, sizeBytes, PRIVATE, AssetPurpose.FORUM_ATTACHMENT), userId)`, `Assets.complete(assetId)`, `Assets.maxUploadBytes`.
- Produces: `POST /attachments` body `{filename, contentType, sizeBytes}` → `UploadTicket` (exige `requireWrite`); el cliente hace el `PUT` a S3 y `POST /attachments/{assetId}/complete` → `{assetId, filename, contentType, sizeBytes}` (solo el dueño; `complete` del asset). Tipos y tope según Task 1; vídeo ⇒ 422 `ASSET_INVALID`.

- [ ] **Step 1: Failing tests:** `studentRequestsTicketAndCompletes`; `videoContentTypeIsRejected`; `oversizeIsRejected`; `outsiderGets404`; `readOnlyCourseRejectsTicket409`; `otherUserCannotCompleteMyAsset`; `completedAssetCanBeAttachedToPost` (flujo extremo a extremo con `POST /topics`); `attachmentDownloadUrlIsPresignedAndOnlyForViewers`.
- [ ] **Step 2: Run** → FAIL. **Step 3: Implement.** **Step 4: Run** → PASS.
- [ ] **Step 5: Commit** `feat(foro): subida de adjuntos a S3`.

---

### Task 11: Limpieza programada y borrado de curso

**Files:**
- Create: `forum/internal/ForumJobs.java`, `forum/internal/ForumScheduler.java` (patrón de `notification.internal.NotificationJobs/NotificationScheduler`, `@ConditionalOnProperty(app.scheduling.enabled)`), listener de `CourseDeleted` en `forum/internal/ForumCourseCleanup.java` (solo si la verificación del Step 1 muestra que los assets quedan huérfanos)
- Test: `forum/internal/ForumRetentionTest.java`, `forum/internal/ForumCourseDeletionTest.java`

**Interfaces:**
- Produces: `ForumJobs.cleanup()` borra `forum_report` con `resolved_at < now - reportRetention` en el tenant actual; `ForumScheduler.cleanup()` recorre `TenantLookup.activeTenantIds()` con `TenantContext.runAs` y registra solo la clase de la excepción. Al borrar un curso, los assets `FORUM_ATTACHMENT` de sus mensajes se eliminan con `Assets.delete(assetId)` (fila ya, objeto tras el commit).

- [ ] **Step 1: Failing tests:** `cleanupDeletesOnlyOldResolvedReports` (pendientes y recientes intactos); `schedulerContinuesAfterOneTenantFails`; `deletingCourseRemovesSpaceTopicsPostsAndAttachmentAssets` (primero medir si la cascada deja la fila `asset`/objeto S3: escribir el test para que falle si quedan).
- [ ] **Step 2: Run** → FAIL. **Step 3: Implement.** **Step 4: Run** → PASS. 
- [ ] **Step 5: Commit** `feat(foro): retención de reportes y limpieza al borrar un curso`.

---

### Task 12: Frontend — tipos, cliente, textos y renderizado del Markdown

**Files:**
- Create: `frontend/src/lib/community/{types.ts,constants.ts,api.ts,hooks.ts}`, `frontend/src/lib/community/forum-markdown.tsx` (+ pruebas), mensajes `community` en `frontend/messages/es.json` y `en.json` (bloque nuevo `community` con wall, categorías, reacciones, moderación, solo lectura, errores)
- Modify: `frontend/src/lib/site/markdown.tsx` (exportar sin cambiar comportamiento la función inline como `renderInline` si hoy es privada) y `frontend/src/lib/api/types.ts` si procede
- Test: `lib/community/forum-markdown.test.tsx`, `lib/community/hooks.test.tsx`, prueba de completitud es/en existente

**Interfaces:**
- Produces: tipos `ForumCategory`, `TopicSummary`, `TopicView`, `PostView`, `ReactionKind = 'LIKE'|'HELPED'|'CELEBRATE'`; `COMMUNITY_CATEGORIES`; hooks `useTopics(courseId, category)` (infinito, cursor), `useTopic(courseId, topicId)`, `useCreateTopic`, `useReply`, `useReact` (optimista con reversión), `useReport`; `ForumMarkdown({source})` (cliente) que renderiza párrafos, **negrita**, *cursiva*, listas, enlaces seguros (`safeMarkdownHref`), citas `> ` y una línea con solo una URL de YouTube como `<iframe>` de `youtube-nocookie.com` (reutiliza `youTubeId` de `lib/material/files`), y **nunca** HTML ni `href` inseguro.

- [ ] **Step 1: Failing tests** `forum-markdown.test.tsx`: `rendersBoldItalicListQuote`; `unsafeLinkRendersAsPlainText` (`[x](javascript:alert(1))`, `[x](//evil.test)`); `rawHtmlIsEscaped` (`<img src=x onerror=alert(1)>` aparece como texto); `youtubeOnlyLineBecomesEmbed` (iframe con `src` `https://www.youtube-nocookie.com/embed/<id>`, `title` traducido, sin autoplay); `youtubeInsideSentenceStaysLink`; `nonYoutubeUrlLineStaysPlainText`. `hooks.test.tsx`: `reactionIsOptimisticAndRevertsOnFailure`; `topicsPagesFollowCursor`.
- [ ] **Step 2: Run** `cd frontend && pnpm vitest run src/lib/community` → FAIL.
- [ ] **Step 3: Implement.** Escribe los textos es/en completos (`pnpm vitest run` de completitud debe pasar).
- [ ] **Step 4: Run** pruebas de `lib/community` y `lib/site` (el renderizador de la portada **no cambia de comportamiento**) → PASS; `pnpm tsc --noEmit` y `pnpm eslint src/lib/community` limpios.
- [ ] **Step 5: Commit** `feat(foro): tipos, cliente y renderizado seguro para la comunidad`.

---

### Task 13: Frontend — muro y nuevo tema

**Files:**
- Create: `frontend/src/app/tenant/(app)/courses/[id]/community/{page.tsx,wall.tsx,topic-card.tsx,new-topic.tsx,editor.tsx,attachments-picker.tsx,lazy.tsx}` y sus pruebas
- Test: `wall.test.tsx`, `new-topic.test.tsx`, `editor.test.tsx`, `attachments-picker.test.tsx`

**Interfaces:**
- Consumes: hooks de Task 12; flujo `requestUpload → putWithProgress → complete` de `lib/material/upload.ts` apuntando a `/forum/attachments`.
- Produces: `page.tsx` (servidor, resuelve idioma y permisos mínimos) que monta `Wall` con `next/dynamic` (`lazy.tsx`); `Wall` (pestañas Todos/Anuncios/Preguntas/Presentaciones/General, tarjetas con negrita si `unread`, pin, contadores, «Cargar más», banner «Solo lectura», botón «Reactivar» si `canReopen`); `NewTopic` (título, categoría — Anuncios solo si `canAnnounce` —, `Editor`, adjuntos); `Editor` (`<textarea>` + barra: negrita, cursiva, lista, enlace, cita; pestaña «Vista previa» con `ForumMarkdown`); `AttachmentsPicker` (≤ 5, tipos permitidos, progreso, quitar).

- [ ] **Step 1: Failing tests:** `wallShowsUnreadTopicsInBoldAndPinnedFirst`; `categoryTabsFilterByCategory`; `readOnlyBannerHidesComposer`; `announcementsCategoryHiddenWithoutPermission`; `editorToolbarInsertsMarkdownAroundSelection`; `previewTabRendersSafeMarkdown`; `submitCreatesTopicAndNavigatesToIt`; `attachmentPickerRejectsSixthFileAndVideo`; `uploadFailureShowsErrorAndKeepsDraft`; `wallHasNoAxeViolations`; `authorNullShowsDeletedUserLabel`.
- [ ] **Step 2: Run** `pnpm vitest run "src/app/tenant/(app)/courses/[id]/community"` → FAIL. **Step 3: Implement** (editor y renderizado detrás de `next/dynamic`). **Step 4: Run** → PASS; `pnpm tsc --noEmit`, `pnpm eslint`.
- [ ] **Step 5: Commit** `feat(foro): muro del curso y nuevo tema`.

---

### Task 14: Frontend — tema, respuestas y reacciones

**Files:**
- Create: `.../community/[topicId]/{page.tsx,topic-view.tsx,post-item.tsx,reply-box.tsx,reaction-bar.tsx,report-dialog.tsx}` y pruebas
- Test: `topic-view.test.tsx`, `reaction-bar.test.tsx`, `reply-box.test.tsx`, `report-dialog.test.tsx`

**Interfaces:**
- Produces: `TopicView` (tema + respuestas de nivel 1 con sus respuestas de nivel 2 sangradas, «Cargar más», marca de lectura al abrir), `PostItem` (autor o «Usuario eliminado», fecha relativa, cuerpo con `ForumMarkdown`, adjuntos —imágenes con `<img alt>` y el resto como enlace de descarga—, marcador «Mensaje retirado por moderación» / «Eliminado por su autor», editar/eliminar propios, «Reportar», acciones de moderación si procede), `ReactionBar` (3 botones `aria-pressed`, conteos, optimista), `ReplyBox` (solo en niveles 0 y 1; tema cerrado o solo lectura ⇒ deshabilitado con motivo), `ReportDialog` (motivo ≤ 500).

- [ ] **Step 1: Failing tests:** `repliesNestTwoLevelsAndSecondLevelHasNoReplyButton`; `hiddenPostShowsTombstoneForStudents`; `moderatorSeesHiddenContentWithBadge`; `reactionButtonsAreTogglesWithAriaPressed`; `reactionRevertsWhenServerFails`; `closedTopicDisablesReplyWithReason`; `editAndDeleteOnlyOnOwnPosts`; `reportDialogSendsReasonAndConfirms`; `imageAttachmentRendersAsImgWithAltAndOthersAsLinks`; `topicViewHasNoAxeViolations`.
- [ ] **Step 2: Run** → FAIL. **Step 3: Implement.** **Step 4: Run** → PASS (`tsc`, `eslint`).
- [ ] **Step 5: Commit** `feat(foro): tema, respuestas y reacciones`.

---

### Task 15: Frontend — búsqueda, moderación, navegación y gate de bundle

**Files:**
- Create: `.../community/search/{page.tsx,search-view.tsx}`, `.../community/moderation/{page.tsx,reports-view.tsx}` y pruebas
- Modify: `frontend/src/app/tenant/(app)/courses/[id]/course-view.tsx` (+ pestaña/enlace «Comunidad» hacia `/courses/{id}/community`, visible para quien tiene matrícula vigente o `forum:moderate`), su prueba `course-view.test.tsx`
- Test: `search-view.test.tsx`, `reports-view.test.tsx`

**Interfaces:**
- Produces: `SearchView` (caja con retardo, resultados con `snippet` como **texto**, enlace al tema, estados vacío/error); `ReportsView` (cola con motivo y contenido; «Ocultar» y «Descartar»; solo `forum:moderate`, si no 403→mensaje); en el tema, acciones fijar/cerrar para moderadores.

- [ ] **Step 1: Failing tests:** `searchRendersSnippetAsPlainText` (un snippet con `<b>x</b>` se ve como texto); `searchEmptyStateAndError`; `moderationQueueHideAndDismiss`; `moderationPageDeniedForStudent`; `courseViewShowsCommunityEntryForEnrolled`; `courseViewHidesCommunityEntryForOutsider`; axe de ambas pantallas.
- [ ] **Step 2: Run** → FAIL. **Step 3: Implement.**
- [ ] **Step 4: Run** `pnpm vitest run` completo, `pnpm tsc --noEmit`, `pnpm eslint .`, y `pnpm build` (gate de bundle: **ninguna ruta > 300 KB gzip**; anotar la ruta más pesada y el margen). Si el margen se agota, mover más código tras `next/dynamic` antes de seguir.
- [ ] **Step 5: Commit** `feat(foro): búsqueda, moderación y entrada en el curso`.

---

### Task 16: Despliegue, humo, ADR, memoria y verificación final

**Files:**
- Create: `infra/smoke-forum.sh` (verificación de solo lectura, patrón de `infra/smoke-notifications.sh`), `memory/decisions/0039-foro-motor-con-espacios.md`, `0040-lectura-por-marca-de-agua.md`, `0041-moderacion-posterior.md` (frontmatter `tipo: adr`, `estado: aceptada`, `fecha`, `tags`; wikilinks)
- Modify: `docs/deploy.md` (§15: respaldo previo, V18 sobre copia de producción, reconstruir `app` ×2 y los Workers, `pnpm build`, humo, comprobar capabilities en roles existentes, ajuste `app.forum.*`), `memory/context/estado-actual.md`, `memory/00-index.md`, `memory/tasks/backlog.md` (pendientes: comunidad fuera del respaldo; menciones/seguir; digest; índices si hace falta), `memory/knowledge/aprendizajes.md`, `memory/context/foro-hoja-de-ruta.md` (marcar subproyecto 2 como hecho)
- Test: suite completa

- [ ] **Step 1:** Escribir los tres ADR (contexto, decisión, consecuencias; enlazando spec y plan) y `deploy.md` §15, `smoke-forum.sh` (`bash -n` limpio).
- [ ] **Step 2:** Run `cd backend && ./mvnw -q verify` (suite completa, Docker activo) → BUILD SUCCESS; anotar el número de pruebas. Run `cd frontend && pnpm vitest run && pnpm tsc --noEmit && pnpm eslint . && pnpm build` → todo verde; anotar el número de pruebas y la ruta más pesada con su margen.
- [ ] **Step 3:** Actualizar la memoria con cifras reales, commit SHA y rama; `memory/context/estado-actual.md` (campo `actualizado`).
- [ ] **Step 4: Commit** `docs(foro): ADR, despliegue, humo y memoria`.
