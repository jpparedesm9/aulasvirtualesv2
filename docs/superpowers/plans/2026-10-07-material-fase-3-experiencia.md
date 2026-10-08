# Material de curso — Fase 3: experiencia avanzada — Plan de implementación

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Que el docente escriba **páginas ricas** (títulos, listas, tablas, enlaces, imágenes y archivos subidos a R2, vídeos de YouTube o de la institución) con **autoguardado de borrador** y HTML **sanitizado en el servidor**; que **suelte varios archivos** sobre una sección y los siga en una **bandeja de subidas** flotante (progreso, pausa, reintento, cancelar, aviso al cerrar); que aplique **acciones en bloque** atómicas; y que busque por título con **atajos de teclado** — todo con el sistema de diseño, accesible y dentro del presupuesto de bundle.

**Architecture:** Backend: migración `V13__material_experiencia.sql` (versión de página, `course_page_draft` con TTL y `course_page_asset`), `PageService` (crear, leer, guardar con versión optimista y 409 `PAGE_CONFLICT`, borradores por usuario, vista del estudiante, imágenes/archivos de la página), `PageSanitizer` (OWASP Java HTML Sanitizer, lista blanca, reproductores como nodos tipados), `PageDocPolicy` (documento ProseMirror acotado) y `POST /courses/{id}/material/bulk` atómico. Frontend: editor **ProseMirror** (sin TipTap) en una ruta a pantalla completa `(focus)/courses/[id]/pages/[itemId]` cargada con `next/dynamic`; `RichContent` (visor puro, sin efectos) para el estudiante; store de subidas en módulo (`useSyncExternalStore`, sin dependencias) con concurrencia 3 que envuelve el `UploadTask` del CONTRATO (vídeo: Fase 2; archivo: adaptador nuevo sobre `uploadMaterialFile` de la Fase 1); `DropZone`, `UploadTray`, `SelectionBar`, `Kbd`, `HighlightText` y `RichContent` en `src/components/ui/`.

**Tech Stack:** Spring Boot 4 + Spring Modulith + JPA/Hibernate (RLS) + Flyway + JdbcTemplate + Jackson 3 (`tools.jackson`) + OWASP Java HTML Sanitizer `20240325.1` + Testcontainers Postgres 17 (sin MinIO); Next.js 16 + React 19 + next-intl + TanStack Query + Radix (`radix-ui`) + Tailwind v4 + ProseMirror (`prosemirror-*`, MIT) + Vitest/axe + Playwright.

**Spec:** `docs/superpowers/specs/2026-10-07-material-de-curso-y-bunny-diseno.md` (§6 y §11, fase 3). Se apoya en el **Plan 1** (`docs/superpowers/plans/2026-10-07-material-fase-1-contenido-base.md`: tablas V11, `MaterialService`, `MaterialViews`, `MaterialFlowSupport`, `useMaterialActions`, `SortableList`, `ContentEditor`, `MaterialViewer`…) y en el **CONTRATO** que crea el **Plan 2** (`docs/superpowers/plans/2026-10-07-material-fase-2-bunny.md`: `POST /api/tenant/courses/{courseId}/material/video-uploads`, `GET /api/tenant/items/{id}/playback`, `frontend/src/lib/material/upload-task.ts`). ADR nuevo `memory/decisions/0028-pagina-rica-editor-sanitizacion.md` y enmienda de `0026-modelo-material-curso.md` (Task 26).

## Decisiones de diseño (justificadas)

1. **Editor: ProseMirror directo, no TipTap.** Medido en local (esbuild `--minify`, gzip -9, React externo): **TipTap 3.1** (`@tiptap/react` + `starter-kit` + `extension-image` + `TableKit` + `Placeholder`) = **117 KiB gzip**; **ProseMirror** (`view`, `state`, `model`, `transform`, `commands`, `keymap`, `history`, `schema-list`, `dropcursor`, `inputrules`, `tables`) = **75 KiB gzip**. Ambos MIT. `scripts/check-bundle.mjs` suma a cada ruta su JS inicial **y** sus chunks `next/dynamic` (300 KB): una ruta con el shell `(app)` parte de ≈ 200 KB (README: `/design` 209 KB iniciales), así que TipTap la llevaría a ≈ 330 KB. El editor vive en una ruta **sin shell** (`src/app/tenant/(focus)/…`, suelo ≈ 153 KB con next-intl + react-query): ProseMirror + código propio ≈ 100 KB → **≈ 255-270 KB**, con margen. Se fijan versiones exactas: `prosemirror-model@1.25.4`, `prosemirror-state@1.4.4`, `prosemirror-view@1.41.8`, `prosemirror-commands@1.7.1`, `prosemirror-keymap@1.2.3`, `prosemirror-history@1.5.0`, `prosemirror-schema-list@1.5.1`, `prosemirror-dropcursor@1.8.2`, `prosemirror-inputrules@1.5.1`, `prosemirror-tables@1.8.5` (sin `gapcursor`: necesitaría CSS global). La Task 24 mide el resultado real.
2. **Autoguardado: borrador de servidor por (página, usuario) con TTL**, como `tiny_autosave` de Moodle (`memory/knowledge/moodle/moodle-profundo-editores-media.md` §1.4: registro por usuario, «rancio» a los 4 días, restaurar al abrir) pero sin `pagehash`: tabla `course_page_draft(item_id, user_id, doc, base_version, updated_at)` con *upsert* y purga a los 4 días (`app.material.draft-ttl`, `P4D`). El borrador **no** publica nada: el estudiante solo ve lo guardado con «Guardar». Cada guardado sube `course_item.page_version`; borrador y guardado envían la versión en que se basan y el servidor responde **409 `PAGE_CONFLICT`** (con `currentVersion`) si otra edición la cambió: nunca se pisa una versión más nueva sin una acción explícita («Sobrescribir con mis cambios»). Se descarta `localStorage` (se pierde al cambiar de equipo y no ve los conflictos).
3. **HTML: el editor envía `doc` (JSON) + `html`; el servidor valida el `doc` (`PageDocPolicy`: raíz `doc`, tipos de nodo y marca conocidos, profundidad ≤ 40, ≤ 1 MiB) y sanitiza el `html` con OWASP (≤ 1 000 000 caracteres).** `page_html` (lo que ve el estudiante) es siempre el HTML sanitizado; `page_doc` solo sirve para reabrir el editor (que vuelve a filtrar al parsear con su esquema).
4. **Sin `iframe`, `script`, `style` ni `src` en el HTML guardado.** Imágenes y archivos son `img[data-asset-id]` / `a[data-asset-id]` que apuntan a assets **de esa página** (`course_page_asset`); el visor les pone una URL firmada al mostrar (idea de Moodle: URL lógicas en el HTML, §«Lecciones» 2). Los reproductores son `figure[data-embed="youtube"][data-youtube-id]` (id de 11 caracteres) y `figure[data-embed="video"][data-item-id]` (un ítem `VIDEO` del mismo curso); el visor los convierte en un `<iframe>` de `www.youtube-nocookie.com` o en la URL de `GET /items/{id}/playback` (CONTRATO).
5. **Bandeja de subidas sin dependencias nuevas:** store de módulo + `useSyncExternalStore` (el proyecto no usa zustand ni similares). Concurrencia 3. El módulo de vídeo de la Fase 2 se importa con `import()` al empezar la primera subida de vídeo; la bandeja y los diálogos de interacción se cargan con `React.lazy` (mismo criterio que `ToastProvider`: no hacen falta para que la ruta quede usable, ADR-0010).
6. **Imágenes de página fuera de la bandeja:** se suben en línea desde el editor (progreso bajo la barra de herramientas) y solo se insertan cuando el servidor las confirma; así el borrador nunca guarda un nodo «a medio subir».

## Discrepancias detectadas y su corrección

| # | Dónde | Discrepancia | Corrección en este plan |
|---|---|---|---|
| 1 | Spec §5 / Plan 1 «Puntos de extensión» | Subida de vídeo como `POST …/items/video-upload` y `MEDIA_NOT_CONFIGURED` 503 | Se consume solo el CONTRATO: `POST /api/tenant/courses/{courseId}/material/video-uploads` y `MEDIA_NOT_CONFIGURED` **409**. El frontend decide por `code`, nunca por el estado HTTP. |
| 2 | Spec §4 | `page_html`/`page_doc` sin versión ni borrador ni adjuntos | `V13`: `course_item.page_version`, `course_page_draft`, `course_page_asset` (Task 1). |
| 3 | Plan 1 Task 9 (`MaterialItemsFlowTest#youTubeLinksBecomeNoCookieVideos`) | Afirma que `{kind: PAGE}` responde 422 | Desde la Task 5 responde 201: se cambia esa aserción. |
| 4 | Plan 1 Task 27 (`memory/tasks/backlog.md`) | El REVOKE de `platform_audit` quedó como «V12 o la siguiente libre» | V12 es la Fase 2 y V13 esta: se reescribe como «la **siguiente migración libre**» sin número (Task 26). |
| 5 | Plan 1 §«Puntos de extensión» | «El buscador por título ya existe en el visor» | Se refina (resaltado, recuento anunciado, `/`) y se añade al editor (Task 19). |
| 6 | Plan 1 Tasks 19 y 21 | Entre secciones solo se mueve arrastrando o con «Mover a…» (al final) | `SortableList` permite cruzar a la sección vecina con ↑/↓ en el borde (Task 14). |
| 7 | Spec §6 «edición en el lugar» | Un editor rico dentro de la pestaña superaría 300 KB | Página rica en ruta propia a pantalla completa; el resto (renombrar, publicar, mover) sigue en el sitio. |

## Global Constraints

- Paquete raíz `cloud.aulasvirtuales.lms`; todo lo nuevo de backend vive en `material` (API) y `material.internal*`. `ModularityTest` debe seguir verde. Dependencia nueva: `com.googlecode.owasp-java-html-sanitizer:owasp-java-html-sanitizer:20240325.1` (`<!-- fijado 2026-10-07 -->`).
- Migración `V13__material_experiencia.sql` (V11 = Fase 1, V12 = Fase 2; Flyway sin `out-of-order`). Toda tabla nueva con `tenant_id`: `ENABLE` + `FORCE ROW LEVEL SECURITY` + `CREATE POLICY tenant_isolation … USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant())`, alta en `RlsInvariantTest.EXPECTED` y en `MaterialBackupContributor`. Sin `GRANT` (default privileges).
- Ningún byte de archivo ni vídeo pasa por el backend: imágenes y archivos de página usan el ticket de la Fase 1 (`POST /courses/{id}/material/uploads`) → `PUT` directo a R2 → `POST /items/{itemId}/page/assets` (HEAD + recomprobación de cuota); los vídeos, la subida TUS del CONTRATO.
- Límites: documento ≤ **1 048 576** bytes (UTF-8 del JSON), HTML ≤ **1 000 000** caracteres, profundidad ≤ **40**, pegado ≤ **2 000 000** caracteres (cliente), **≤ 100 archivos** por soltado, **≤ 500 ítems** por acción en bloque, **3** subidas simultáneas, borrador caduca a los **4 días**, adjuntos sin usar se recogen al guardar si tienen más de **1 hora**.
- Errores nuevos: `PAGE_CONFLICT` 409 (propiedad `currentVersion`), `PAGE_TOO_LARGE` 422 (propiedad `maxBytes`). Se reutilizan `VALIDATION`, `NOT_FOUND`, `FORBIDDEN`, `CONFLICT`, `QUOTA_EXCEEDED`.
- Permisos: igual que la Fase 1 (`MaterialAccess`): editar = `course:update`; el estudiante solo lee páginas vivas (sección e ítem) y nunca el documento del editor (`GET /page` → 403).
- Tests backend: `AbstractIntegrationTest`, `MaterialFlowSupport` (Plan 1) con `InMemoryObjectStorage`; sin MinIO ni llamadas externas.
- Frontend: solo `src/components/ui/` y tokens v2 (sin hex ni `px` en `className`/`style`; recuerda que la escala está redefinida: `h-7` = 20 px, `gap-4` = 8 px). Componente nuevo de `ui/` → `ui/index.ts` + entrada en `src/design/registry.tsx` + test con axe en `src/components/ui/__tests__/`. Componentes de funcionalidad compartidos entre rutas en `src/components/material/` (sin galería: no son primitivas).
- Reglas de `react-hooks` 7 (`eslint-config-next` 16): nada de `setState` síncrono en el cuerpo de un efecto ni lectura de `ref.current` durante el render.
- i18n es/en con las mismas claves (`src/lib/i18n/messages.test.ts`); espacios nuevos `uploads`, `pageEditor`, `shortcuts`; claves nuevas en `material`.
- Presupuesto: 300 KB gzip por ruta (`pnpm build`); se miden `/courses/[id]`, `/courses/[id]/pages/[itemId]` y `/design`.
- Node ≥ 24 (`export PATH=~/.nvm/versions/node/v24.14.0/bin:$PATH`); backend `./mvnw` desde `backend/`; frontend `pnpm` desde `frontend/`. Commits en español con prefijo y la línea final `Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>`.
- Precondición: los Planes 1 y 2 están implementados (existen `V11`, `V12`, `MaterialService`, `frontend/src/lib/material/upload-task.ts`). Si algún archivo de la Fase 1 o 2 ya cambió respecto a lo citado, **conserva sus cambios** y aplica solo lo que esta fase añade.

## Review Focus

1. **XSS en el HTML pegado o guardado.** Cargas conocidas (`<script>`, `onerror`, `javascript:` codificado, `data:`, `iframe`, `svg`, *mutation XSS* con `<math><style>`, `figure` con id inyectado) no deben sobrevivir. Tests: `PageSanitizerTest#knownXssPayloadsNeverSurvive` (Task 3), `MaterialPagesFlowTest#savedHtmlIsSanitizedOnTheServer` (Task 6), `page-core.test.ts` «pasted HTML never brings scripts, handlers or foreign images» (Task 20).
2. **Pegado de contenido enorme.** Ni el servidor acepta ni el cliente envía un documento > 1 MiB o un HTML > 1 000 000 caracteres; la página no cambia. Tests: `MaterialPagesFlowTest#hugeContentIsRejectedWithoutChangingThePage` (Task 6), `autosave.test.ts` «never sends a document above 1 MiB» (Task 21), `page-editor.test.tsx` «refuses huge pastes» (Task 22).
3. **Soltar 30 archivos a la vez.** Solo 3 subidas simultáneas; cada una que termina arranca la siguiente; un fallo no detiene el resto. Test: `upload-store.test.ts` «runs at most three uploads at a time with thirty files» (Task 15).
4. **Cuota agotada a mitad de lote.** Se encolan solo los archivos que caben (acumulando) y se explica el resto antes de subir; si aun así el servidor responde `QUOTA_EXCEEDED`, esa subida falla y las demás siguen. Tests: `batch.test.ts` «quota exhausted halfway: only what fits is planned» (Task 15), `content-drop.test.tsx` «quota exhausted halfway…» (Task 17), `MaterialPageAssetsFlowTest#quotaIsRecheckedForPageFiles` (Task 7).
5. **Cierre de pestaña con subidas activas.** `beforeunload` se registra mientras haya subidas en cola, subiendo, en pausa o procesando, y se retira al terminar. Tests: `upload-store.test.ts` «guards beforeunload only while uploads are active» (Task 15) y E2E «closing the tab warns while a video upload is paused» (Task 25).
6. **Autoguardado que pisa una edición más nueva.** Borrador y guardado con versión base vieja → 409 `PAGE_CONFLICT`; el cliente deja de autoguardar hasta que la persona elige. Tests: `MaterialPagesFlowTest#autosaveCannotOverwriteANewerVersion` (Task 6), `autosave.test.ts` «stops on conflict until the base version changes» (Task 21), `page-editor.test.tsx` «shows the conflict and lets the teacher overwrite» (Task 22).
7. **Acción en bloque a medias.** Un id ajeno (otro curso u otra institución) o una sección destino ajena → 404 y **ningún** cambio. Test: `MaterialBulkFlowTest#isAllOrNothing` (Task 9).

## Contratos que consume esta fase

**Del Plan 1 (nombres exactos):** tablas `course_section`, `course_item` (`page_html`, `page_doc`), `asset.purpose`; Java `MaterialService` (`editableSection`, `editableItem`, `section`, `removeItem`, `lockCourse`, `applyItemPositions`, `nextItemPosition`, `requireTitle`, `blank`, `truncate`, `userId`), `MaterialAccess` (`requireEdit`, `requireView`, `canEdit`), `MaterialViews` (`ItemView`, `item(CourseItem, CourseSection, Instant)`), `QuotaService.checkAfterUpload`, `Assets.find/complete/findAll/downloadUrl/delete`, `CourseItem`, `CourseItemRepository`, `MaterialJobs`, `MaterialScheduler`, `MaterialController`, `MaterialRequests`, `MaterialBackupContributor`, `ItemPublished`, `PublicationStatus`, `ItemKind`; tests `MaterialFlowSupport` (`section`, `link`, `youtube`, `ticket`, `requestTicket`, `uploadFile`, `key`, `publishSection`, `publishItem`, `tenantSql`, `setQuota`, `getMaterial`, `itemTitles`). Frontend: `MaterialItemDto`, `MaterialSectionDto`, `CourseMaterialDto`, `MaterialQuotaDto`, `UploadTicket`; `contentTypeOf`, `isVideoFile`, `isAllowedMaterialType`, `classifyUrl`, `youTubeId`, `titleFromFilename` (`files.ts`); `filterByTitle`, `flattenItems` (`outline.ts`); `putWithProgress`, `uploadMaterialFile` (`upload.ts`); `useCourseMaterial`, `useMaterialQuota`, `useMaterialActions`, `MaterialActions`, `materialKey`, `materialQuotaKey` (`hooks.ts`); `materialErrorMessage` (`errors.ts`); `SortableList`, `SortableLabels`, `InlineEditableText`, `CollapsibleSection`, `QuotaBar`; `ContentEditor`, `SectionPanel`, `SectionItems`, `ItemRow`, `AddMenu`, `MaterialViewer`, `ItemViewer`, `useSortLabels` (carpeta `content/`).

**Del CONTRATO (Plan 2):** `POST /api/tenant/courses/{courseId}/material/video-uploads` `{sectionId, title, filename, sizeBytes, contentType}` → 201 `{itemId, videoId, libraryId, endpoint, signature, expire, collectionId}` (errores `MEDIA_NOT_CONFIGURED` 409, `QUOTA_EXCEEDED`, `UPLOAD_TOO_LARGE`); `GET /api/tenant/items/{id}/playback` → `{embedUrl, expiresAt}`; `frontend/src/lib/material/upload-task.ts` (`UploadState`, `UploadTask`, `createVideoUploadTask`).

**Que esta fase produce:** REST `POST /api/tenant/sections/{sectionId}/items {kind: PAGE, title}`; `GET|PUT /api/tenant/items/{itemId}/page`; `PUT|DELETE /api/tenant/items/{itemId}/page/draft`; `GET /api/tenant/items/{itemId}/page/render`; `POST /api/tenant/items/{itemId}/page/assets`; `GET /api/tenant/items/{itemId}/page/assets/{assetId}/file?disposition=inline|attachment`; `POST /api/tenant/courses/{courseId}/material/bulk {action: PUBLISH|UNPUBLISH|MOVE|DELETE, itemIds, targetSectionId?}` → `{action, affected}`. Frontend: `createFileUploadTask`, `createUploadStore`/`getUploadStore`, `planDrop`, `classifyDroppedText`, `createAutosave`, `createPageSchema`, `pageCommands`, `buildPagePlugins`, `docToHtml`, componentes `Kbd`, `HighlightText`, `SelectionBar`, `DropZone`, `UploadTray`, `RichContent`.

## Estructura de archivos

**Backend — crear** (`backend/src/main/java/cloud/aulasvirtuales/lms/…` salvo indicación)
- `resources/db/migration/V13__material_experiencia.sql` — versión de página, borradores y adjuntos de página.
- `material/internal/PageSanitizer.java` — lista blanca OWASP del HTML de páginas.
- `material/internal/PageDocPolicy.java` — validación del documento del editor.
- `material/internal/PageAssetStore.java` — adjuntos de página (JdbcTemplate).
- `material/internal/PageDrafts.java` — borradores por (página, usuario) (JdbcTemplate, *upsert*).
- `material/internal/PageService.java` — páginas: crear, leer, guardar, borradores, vista del estudiante, adjuntos, purga.
- `material/internal/BulkAction.java` — acciones en bloque.
- `material/internal/web/PageController.java` — REST de páginas.

**Backend — modificar**
- `backend/pom.xml` (dependencia OWASP).
- `shared/error/ErrorCode.java`, `resources/messages.properties`, `resources/messages_en.properties`, `resources/application.yml` (`app.material.draft-ttl`).
- `material/internal/domain/CourseItem.java` (página: fábrica, versión, guardado), `material/internal/repo/CourseItemRepository.java` (`lockById`, `findByCourseIdAndKind`).
- `material/internal/MaterialService.java` (constructor + `removeItem` + `bulk`), `material/internal/MaterialViews.java` (`BulkResult`), `material/internal/MaterialJobs.java`, `material/internal/MaterialScheduler.java`, `material/internal/MaterialBackupContributor.java`, `material/internal/web/MaterialController.java`, `material/internal/web/MaterialRequests.java`.

**Backend — tests** (`backend/src/test/java/cloud/aulasvirtuales/lms/…`)
- Crear: `material/internal/{MaterialPageSchemaTest,PageSanitizerTest,PageDocPolicyTest,MaterialPagesFlowTest,MaterialPageAssetsFlowTest,MaterialDraftPurgeTest,MaterialBulkFlowTest,MaterialPageBackupTest}.java`.
- Modificar: `RlsInvariantTest.java`, `support/ProbeController.java`, `shared/error/ProblemAdviceTest.java`, `material/internal/MaterialItemsFlowTest.java` (una aserción).

**Frontend — crear** (`frontend/…`)
- `src/lib/material/{page-api,file-upload-task,upload-store,batch}.ts` y tests `{page-api,file-upload-task,upload-store,batch}.test.ts`.
- `src/lib/material/page/{schema,serialize,commands,plugins,autosave}.ts` y tests `page-core.test.ts`, `autosave.test.ts`.
- `src/lib/utils/{text-match,shortcuts,before-unload}.ts` y tests `{text-match,shortcuts}.test.ts`.
- `src/components/ui/{kbd,highlight-text,selection-bar,drop-zone,upload-tray,rich-content}.tsx` y `src/components/ui/rich-content-classes.ts`; tests `src/components/ui/__tests__/{experience-ui,upload-tray,rich-content}.test.tsx`.
- `src/components/material/{upload-tray-host,shortcuts-dialog,page-body}.tsx` y tests `{upload-tray-host,page-body}.test.tsx`.
- `src/app/tenant/(app)/courses/[id]/layout.tsx`.
- `src/app/tenant/(app)/courses/[id]/content/section-drop-target.tsx`, `use-selection.ts`, `use-enqueue-uploads.ts` y tests `{content-drop,content-bulk,content-search,content-pages}.test.tsx`.
- `src/app/tenant/(focus)/layout.tsx`; `src/app/tenant/(focus)/courses/[id]/pages/[itemId]/{page,page-editor-screen,editor-skeleton,lazy,page-editor,editor-toolbar,link-dialog,insert-video-dialog}.tsx` y `page-editor.test.tsx`.
- `e2e/material-experience.spec.ts`.

**Frontend — modificar**
- `package.json` / `pnpm-lock.yaml` (ProseMirror), `src/lib/api/types.ts`, `src/lib/material/{hooks,errors}.ts`, `messages/{es,en}.json`, `src/components/ui/{index.ts,checkbox.tsx,inline-editable-text.tsx,sortable-list.tsx}`, `src/design/registry.tsx`, `src/app/tenant/(app)/courses/[id]/content/{content-editor,section-panel,section-items,item-row,add-menu,sort-labels,item-viewer,material-viewer}.tsx|ts`, `README.md`.

**Docs y memoria:** `docs/deploy.md`, `memory/decisions/0028-pagina-rica-editor-sanitizacion.md` (nuevo), `memory/decisions/0026-modelo-material-curso.md` (enmienda), `memory/context/estado-actual.md`, `memory/knowledge/aprendizajes.md`, `memory/00-index.md`, `memory/tasks/backlog.md`.

**Mapa de tareas:** 1 V13 · 2 errores · 3 sanitizador · 4 documento · 5-8 páginas (crear, guardar/borradores/visor, adjuntos, purga) · 9 bloque · 10 respaldo y compuerta backend · 11 base frontend · 12-13 componentes · 14 `SortableList` · 15-16 subidas y bandeja · 17 soltar/pegar · 18 selección · 19 buscador y atajos · 20-22 editor · 23 visor y alta · 24 pulido y presupuesto · 25 E2E · 26 docs/ADR/memoria · 27 verificación.

---

### Task 1: Migración V13 y esquema de páginas

**Files:**
- Create: `backend/src/main/resources/db/migration/V13__material_experiencia.sql`
- Create: `backend/src/test/java/cloud/aulasvirtuales/lms/material/internal/MaterialPageSchemaTest.java`
- Modify: `backend/src/test/java/cloud/aulasvirtuales/lms/RlsInvariantTest.java` (constante `EXPECTED`)
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/material/internal/MaterialBackupContributor.java` (`tables()`)

**Interfaces:**
- Consumes: `course_item`, `asset`, `app_user`, `tenant` (V1–V12); `app_current_tenant()`; `BackupTable.of(String table, String orderBy)`.
- Produces: columna `course_item.page_version int NOT NULL DEFAULT 0` (CHECK `course_item_page_version_ck`); tablas `course_page_asset(asset_id PK, tenant_id, item_id, created_at)` y `course_page_draft(item_id, user_id, tenant_id, doc jsonb, base_version, updated_at, PK (item_id, user_id))` con RLS; ambas en el respaldo.

- [ ] **Step 1: Escribir el test de esquema que falla**

```java
package cloud.aulasvirtuales.lms.material.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.transaction.support.TransactionTemplate;

/** Invariantes de V13: versión solo en páginas, un borrador por (página, usuario) y acotado, adjuntos únicos, aislamiento. */
class MaterialPageSchemaTest extends AbstractIntegrationTest {

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;
    @Autowired Environment env;
    @Autowired DataSource appDataSource;

    JdbcTemplate owner;
    TestFixtures.ProvisionedTenant t;
    UUID courseId;
    UUID sectionId;

    @BeforeEach
    void seed() {
        owner = new JdbcTemplate(new DriverManagerDataSource(env.getRequiredProperty("spring.flyway.url"),
                env.getRequiredProperty("spring.flyway.user"), env.getRequiredProperty("spring.flyway.password")));
        t = fixtures.provision("mpsch");
        TenantApi api = new TenantApi(mvc, t.host());
        String admin = api.login(t.adminEmail(), t.adminPassword());
        courseId = UUID.fromString(TenantApi.json(api.post(admin, "/api/tenant/courses",
                "{\"shortName\":\"PSC%d\",\"fullName\":\"Páginas\"}".formatted(System.nanoTime() % 100_000)), "$.id"));
        sectionId = UUID.randomUUID();
        owner.update("INSERT INTO course_section(id, tenant_id, course_id, title, position) VALUES (?,?,?,?,0)", sectionId, t.tenantId(), courseId, "S");
    }

    private UUID page(int position) {
        UUID id = UUID.randomUUID();
        owner.update("INSERT INTO course_item(id, tenant_id, course_id, section_id, kind, title, position, page_html, page_doc) "
                + "VALUES (?,?,?,?,'PAGE','P',?,'','{\"type\":\"doc\"}'::jsonb)", id, t.tenantId(), courseId, sectionId, position);
        return id;
    }

    private UUID asset() {
        UUID id = UUID.randomUUID();
        owner.update("INSERT INTO asset(id, tenant_id, storage_key, content_type, size_bytes, original_filename, visibility, status, purpose) VALUES (?,?,?,?,?,?,?,?,?)",
                id, t.tenantId(), "t/" + t.tenantId() + "/prv/x/" + id, "image/png", 1, "a.png", "PRIVATE", "READY", "COURSE_MATERIAL");
        return id;
    }

    private void draft(UUID item, String doc) {
        owner.update("INSERT INTO course_page_draft(item_id, user_id, tenant_id, doc, base_version) VALUES (?,?,?,?::jsonb,0)",
                item, t.adminUserId(), t.tenantId(), doc);
    }

    @Test
    void onlyPagesHaveAVersion() {
        UUID p = page(0);
        owner.update("UPDATE course_item SET page_version = 3 WHERE id = ?", p);
        assertThatThrownBy(() -> owner.update("INSERT INTO course_item(id, tenant_id, course_id, section_id, kind, title, position, link_url, page_version) "
                + "VALUES (?,?,?,?,'LINK','L',1,'https://example.org',1)", UUID.randomUUID(), t.tenantId(), courseId, sectionId))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> owner.update("UPDATE course_item SET page_version = -1 WHERE id = ?", p))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void oneBoundedDraftPerPageAndUserThatDiesWithThePage() {
        UUID p = page(0);
        draft(p, "{\"type\":\"doc\"}");
        assertThatThrownBy(() -> draft(p, "{\"type\":\"doc\"}")).isInstanceOf(DataIntegrityViolationException.class);
        UUID q = page(1);
        assertThatThrownBy(() -> draft(q, "[1,2]")).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> draft(q, "{\"t\":\"" + "x".repeat(1_100_000) + "\"}")).isInstanceOf(DataIntegrityViolationException.class);
        owner.update("DELETE FROM course_item WHERE id = ?", p);
        assertThat(owner.queryForObject("SELECT count(*) FROM course_page_draft WHERE item_id = ?", Integer.class, p)).isZero();
    }

    @Test
    void anAssetBelongsToOnePageAndCannotBeDeletedBehindItsBack() {
        UUID p = page(0);
        UUID a = asset();
        owner.update("INSERT INTO course_page_asset(asset_id, tenant_id, item_id) VALUES (?,?,?)", a, t.tenantId(), p);
        UUID other = page(1);
        assertThatThrownBy(() -> owner.update("INSERT INTO course_page_asset(asset_id, tenant_id, item_id) VALUES (?,?,?)", a, t.tenantId(), other))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> owner.update("DELETE FROM asset WHERE id = ?", a)).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void pageRowsAreInvisibleFromAnotherInstitution() {
        UUID p = page(0);
        draft(p, "{\"type\":\"doc\"}");
        owner.update("INSERT INTO course_page_asset(asset_id, tenant_id, item_id) VALUES (?,?,?)", asset(), t.tenantId(), p);
        TestFixtures.ProvisionedTenant other = fixtures.provision("mpsch2");
        JdbcTemplate app = new JdbcTemplate(appDataSource);
        TransactionTemplate tx = new TransactionTemplate(new JdbcTransactionManager(appDataSource));
        Integer foreign = tx.execute(s -> {
            app.queryForObject("SELECT set_config('app.tenant_id', ?, true)", String.class, other.tenantId().toString());
            return app.queryForObject("SELECT (SELECT count(*) FROM course_page_draft) + (SELECT count(*) FROM course_page_asset)", Integer.class);
        });
        Integer mine = tx.execute(s -> {
            app.queryForObject("SELECT set_config('app.tenant_id', ?, true)", String.class, t.tenantId().toString());
            return app.queryForObject("SELECT (SELECT count(*) FROM course_page_draft) + (SELECT count(*) FROM course_page_asset)", Integer.class);
        });
        assertThat(foreign).isZero();
        assertThat(mine).isEqualTo(2);
    }
}
```

- [ ] **Step 2: Ejecutarlo y ver que falla**

Run: `cd backend && ./mvnw -q test -Dtest=MaterialPageSchemaTest`
Expected: FAIL — `column "page_version" of relation "course_item" does not exist` y `relation "course_page_draft" does not exist`.

- [ ] **Step 3: Escribir la migración**

`backend/src/main/resources/db/migration/V13__material_experiencia.sql`:

```sql
-- Material de curso, fase 3 (spec docs/superpowers/specs/2026-10-07-material-de-curso-y-bunny-diseno.md §6 y §11; ADR 0028).
-- Página rica con autoguardado de borrador e imágenes/archivos propios de la página.
-- V11 = fase 1, V12 = fase 2 (Bunny). Flyway no usa out-of-order: esta migración siempre va después de ambas.
-- Mismo patrón que V9/V11: tenant_id + RLS forzada + política tenant_isolation; sin GRANT (default privileges de init).

-- ---------------------------------------------------------------- versión de la página
-- Cada «Guardar» la incrementa. Borrador y guardado envían la versión en que se basan: si otra edición ya la cambió,
-- el servidor responde 409 PAGE_CONFLICT y no pisa nada.
ALTER TABLE course_item ADD COLUMN page_version int NOT NULL DEFAULT 0;
ALTER TABLE course_item ADD CONSTRAINT course_item_page_version_ck
  CHECK (page_version >= 0 AND (kind = 'PAGE' OR page_version = 0));

-- ---------------------------------------------------------------- imágenes y archivos subidos desde una página
-- Son assets COURSE_MATERIAL (R2, cuentan en la cuota) que pertenecen a UNA página; el HTML los referencia con data-asset-id.
CREATE TABLE course_page_asset (
  asset_id   uuid PRIMARY KEY REFERENCES asset(id) ON DELETE RESTRICT,
  tenant_id  uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  item_id    uuid NOT NULL REFERENCES course_item(id) ON DELETE CASCADE,
  created_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX course_page_asset_item_idx ON course_page_asset(item_id, created_at);
ALTER TABLE course_page_asset ENABLE ROW LEVEL SECURITY;
ALTER TABLE course_page_asset FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON course_page_asset
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

-- ---------------------------------------------------------------- borradores de autoguardado (uno por página y usuario)
-- Idea de tiny_autosave de Moodle (registro por usuario, caduca a los 4 días). Nunca es visible para estudiantes.
CREATE TABLE course_page_draft (
  item_id      uuid NOT NULL REFERENCES course_item(id) ON DELETE CASCADE,
  user_id      uuid NOT NULL REFERENCES app_user(id) ON DELETE CASCADE,
  tenant_id    uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  doc          jsonb NOT NULL,
  base_version int NOT NULL CHECK (base_version >= 0),
  updated_at   timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (item_id, user_id),
  CONSTRAINT course_page_draft_doc_ck CHECK (jsonb_typeof(doc) = 'object' AND octet_length(doc::text) <= 1048576)
);
CREATE INDEX course_page_draft_updated_idx ON course_page_draft(updated_at);
ALTER TABLE course_page_draft ENABLE ROW LEVEL SECURITY;
ALTER TABLE course_page_draft FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON course_page_draft
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());
```

- [ ] **Step 4: Registrar las tablas en la RLS esperada y en el respaldo**

En `RlsInvariantTest.java`, añade `"course_page_asset", "course_page_draft"` al `Set.of(...)` de `EXPECTED` (conserva las tablas que añadió la Fase 2).

En `MaterialBackupContributor.tables()` (Plan 1, Task 1), la lista pasa a (conserva las entradas que haya añadido la Fase 2):

```java
        return List.of(BackupTable.of("course_section", "t.course_id, t.position, t.id"),
                BackupTable.of("course_item", "t.section_id, t.position, t.id"),
                BackupTable.of("course_page_asset", "t.item_id, t.created_at, t.asset_id"),   // después de asset (30) y course_item
                BackupTable.of("course_page_draft", "t.item_id, t.user_id"));
```

- [ ] **Step 5: Ejecutar y ver que pasa**

Run: `cd backend && ./mvnw -q test -Dtest='MaterialPageSchemaTest,MaterialSchemaTest,RlsInvariantTest,BackupFlowTest,ModularityTest'`
Expected: PASS (`BackupFlowTest#everyTenantTableIsEitherBackedUpOrExplicitlyExcluded` acepta las dos tablas porque están en el contributor).

- [ ] **Step 6: Commit**

```bash
git add backend/src/main/resources/db/migration/V13__material_experiencia.sql \
  backend/src/main/java/cloud/aulasvirtuales/lms/material/internal/MaterialBackupContributor.java \
  backend/src/test/java/cloud/aulasvirtuales/lms/material/internal/MaterialPageSchemaTest.java \
  backend/src/test/java/cloud/aulasvirtuales/lms/RlsInvariantTest.java
git commit -m "feat(backend): V13 con versión de página, borradores de autoguardado y adjuntos de página

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 2: Códigos de error de página

**Files:**
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/shared/error/ErrorCode.java` (antes de `INTERNAL_ERROR`)
- Modify: `backend/src/main/resources/messages.properties`, `backend/src/main/resources/messages_en.properties` (al final)
- Modify: `backend/src/test/java/cloud/aulasvirtuales/lms/support/ProbeController.java` (endpoint nuevo)
- Modify: `backend/src/test/java/cloud/aulasvirtuales/lms/shared/error/ProblemAdviceTest.java` (test nuevo)

**Interfaces:**
- Consumes: `DomainException.withProperty` (Plan 1, Task 2).
- Produces: `ErrorCode.PAGE_CONFLICT` (409, `error.page.conflict`), `ErrorCode.PAGE_TOO_LARGE` (422, `error.page.too-large`).

- [ ] **Step 1: Escribir el test que falla**

En `ProbeController.java`, junto a `quota()`:

```java
    @GetMapping("/api/public/probe/page-conflict")
    public String pageConflict() {
        throw new DomainException(ErrorCode.PAGE_CONFLICT, 3).withProperty("currentVersion", 3);
    }
```

En `ProblemAdviceTest.java`:

```java
    @Test
    void pageConflictsTellTheCurrentVersion() {
        var r = mvc.get().uri("/api/public/probe/page-conflict").header("Host", "aulasvirtuales.cloud").header("Accept-Language", "es");
        assertThat(r).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("PAGE_CONFLICT");
        assertThat(mvc.get().uri("/api/public/probe/page-conflict").header("Host", "aulasvirtuales.cloud"))
                .bodyJson().extractingPath("$.currentVersion").isEqualTo(3);
    }
```

- [ ] **Step 2: Ejecutarlo y ver que falla**

Run: `cd backend && ./mvnw -q test -Dtest=ProblemAdviceTest`
Expected: FAIL de compilación — `cannot find symbol: variable PAGE_CONFLICT`.

- [ ] **Step 3: Implementación mínima**

`ErrorCode.java`, antes de `INTERNAL_ERROR(...)`:

```java
    PAGE_CONFLICT(HttpStatus.CONFLICT, "error.page.conflict"),
    PAGE_TOO_LARGE(HttpStatus.UNPROCESSABLE_CONTENT, "error.page.too-large"),
```

`messages.properties` (al final):

```properties
error.page.conflict=Otra persona guardó una versión más nueva de la página (versión {0}).
error.page.too-large=La página supera el tamaño máximo permitido ({0} bytes).
```

`messages_en.properties` (al final):

```properties
error.page.conflict=Someone saved a newer version of the page (version {0}).
error.page.too-large=The page exceeds the maximum allowed size ({0} bytes).
```

- [ ] **Step 4: Ejecutar y ver que pasa**

Run: `cd backend && ./mvnw -q test -Dtest='ProblemAdviceTest,MessageBundlesTest'`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add backend/src/main/java/cloud/aulasvirtuales/lms/shared/error/ErrorCode.java backend/src/main/resources/messages*.properties \
  backend/src/test/java/cloud/aulasvirtuales/lms/support/ProbeController.java \
  backend/src/test/java/cloud/aulasvirtuales/lms/shared/error/ProblemAdviceTest.java
git commit -m "feat(backend): errores PAGE_CONFLICT y PAGE_TOO_LARGE con sus datos en problem+json

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 3: Sanitizador OWASP del HTML de páginas

**Files:**
- Modify: `backend/pom.xml` (dependencia nueva, tras el bloque `<!-- OpenAPI -->`)
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/material/internal/PageSanitizer.java`
- Create: `backend/src/test/java/cloud/aulasvirtuales/lms/material/internal/PageSanitizerTest.java`

**Interfaces:**
- Consumes: `org.owasp.html.HtmlPolicyBuilder`, `PolicyFactory`, `AttributePolicy`, `ElementPolicy`.
- Produces: `PageSanitizer.MAX_HTML_CHARS = 1_000_000`; `static String sanitize(String html, Set<UUID> pageAssets, Set<UUID> courseVideoItems)`; `static Set<UUID> referencedAssets(String sanitizedHtml)`.

- [ ] **Step 1: Comprobar la dependencia**

Run: `cd backend && grep -n "owasp-java-html-sanitizer" pom.xml || echo "no está"`
Expected: `no está` (no es dependencia todavía). Comprueba en Maven Central que `20240325.1` sigue siendo la última versión sin avisos de seguridad; si hay una posterior estable, úsala y anótala en el comentario.

- [ ] **Step 2: Escribir el test que falla**

`PageSanitizerTest.java`:

```java
package cloud.aulasvirtuales.lms.material.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class PageSanitizerTest {

    static final UUID IMAGE = UUID.fromString("11111111-1111-4111-8111-111111111111");
    static final UUID FOREIGN = UUID.fromString("22222222-2222-4222-8222-222222222222");
    static final UUID VIDEO_ITEM = UUID.fromString("33333333-3333-4333-8333-333333333333");

    static String clean(String html) { return PageSanitizer.sanitize(html, Set.of(IMAGE), Set.of(VIDEO_ITEM)); }

    @Test
    void keepsTheEditorVocabulary() {
        String out = clean("<h2>Unidad</h2><p>Texto <strong>fuerte</strong>, <em>énfasis</em>, <u>subrayado</u>, <s>tachado</s> y <code>x</code>.</p>"
                + "<ul><li><p>uno</p></li></ul><ol><li><p>dos</p></li></ol><blockquote><p>cita</p></blockquote><pre><code>let a = 1;</code></pre><hr />"
                + "<table><tbody><tr><th colspan=\"2\"><p>Cabecera</p></th></tr><tr><td><p>a</p></td><td rowspan=\"999\"><p>b</p></td></tr></tbody></table>");
        for (String tag : List.of("<h2>", "<strong>", "<em>", "<u>", "<s>", "<code>", "<ul>", "<ol>", "<li>", "<blockquote>", "<pre>", "<hr",
                "<table>", "<tbody>", "<tr>", "colspan=\"2\"", "<td>")) {
            assertThat(out).as(tag).contains(tag);
        }
        assertThat(out).doesNotContain("rowspan");
    }

    @Test
    void knownXssPayloadsNeverSurvive() {
        List<String> payloads = List.of(
                "<script>alert(1)</script>",
                "<img src=x onerror=alert(1)>",
                "<svg/onload=alert(1)>",
                "<iframe src=\"https://evil.example\"></iframe>",
                "<a href=\"javascript:alert(1)\">x</a>",
                "<a href=\"JaVaScRiPt:alert(1)\">x</a>",
                "<a href=\"&#106;avascript:alert(1)\">x</a>",
                "<a href=\"data:text/html;base64,PHNjcmlwdD5hbGVydCgxKTwvc2NyaXB0Pg==\">x</a>",
                "<a href=\"vbscript:msgbox(1)\">x</a>",
                "<p onclick=\"alert(1)\" style=\"background:url(javascript:alert(1))\">x</p>",
                "<math><mtext><table><mglyph><style><img src=x onerror=alert(1)>",
                "<object data=\"x.swf\"></object><embed src=\"x.swf\">",
                "<form action=\"https://evil.example\"><input name=\"p\"></form>",
                "<base href=\"https://evil.example/\"><meta http-equiv=\"refresh\" content=\"0;url=https://evil.example\">",
                "<style>body{background:url(javascript:alert(1))}</style>",
                "<details open ontoggle=alert(1)>",
                "<figure data-embed=\"youtube\" data-youtube-id='x\" onload=\"alert(1)'></figure>",
                "<img data-asset-id=\"" + IMAGE + "\" src=\"javascript:alert(1)\" onerror=\"alert(1)\">");
        for (String p : payloads) {
            assertThat(clean(p).toLowerCase()).as(p).doesNotContain("<script", "javascript:", "vbscript:", "data:text", "onerror", "onload",
                    "onclick", "ontoggle", "<iframe", "<svg", "<math", "<style", "<object", "<embed", "<form", "<input", "<base", "<meta",
                    "style=", " src=");
        }
    }

    @Test
    void imagesAndFilesAreReferencesToThisPageOnly() {
        String own = clean("<img data-asset-id=\"" + IMAGE + "\" src=\"https://tracker.example/p.gif\" alt=\"Diagrama\" width=\"9000\">");
        assertThat(own).contains("data-asset-id=\"" + IMAGE + "\"").contains("alt=\"Diagrama\"").doesNotContain("src=", "width=", "tracker");
        assertThat(clean("<img data-asset-id=\"" + FOREIGN + "\" alt=\"ajena\">")).doesNotContain("<img");
        assertThat(clean("<img src=\"https://tracker.example/p.gif\" alt=\"externa\">")).doesNotContain("<img");
        assertThat(clean("<p><a data-asset-id=\"" + IMAGE + "\">guia.pdf</a></p>")).contains("data-asset-id=\"" + IMAGE + "\"").contains("guia.pdf");
        String foreignFile = clean("<p><a data-asset-id=\"" + FOREIGN + "\">ajeno.pdf</a></p>");
        assertThat(foreignFile).contains("ajeno.pdf").doesNotContain("<a", "data-asset-id");
    }

    @Test
    void linksAreHttpHttpsOrMailtoAndNeverLeakTheOpener() {
        String out = clean("<p><a href=\"https://example.org/libro\" target=\"_blank\">Libro</a> <a href=\"mailto:docente@example.org\">Correo</a> "
                + "<a href=\"/admin\">rel</a> <a href=\"//evil.example\">pr</a> <a href=\"ftp://example.org\">ftp</a> <a href=\"https://e.org\" target=\"_self\">s</a></p>");
        assertThat(out).contains("href=\"https://example.org/libro\"").contains("target=\"_blank\"").contains("noopener").contains("noreferrer")
                .contains("mailto:");
        assertThat(out).doesNotContain("/admin", "evil.example", "ftp:", "_self");
    }

    @Test
    void playersAreTypedNodesOfAllowedSources() {
        assertThat(clean("<figure data-embed=\"youtube\" data-youtube-id=\"dQw4w9WgXcQ\"><figcaption>Clase</figcaption></figure>"))
                .contains("data-embed=\"youtube\"").contains("data-youtube-id=\"dQw4w9WgXcQ\"").contains("<figcaption>Clase</figcaption>");
        assertThat(clean("<figure data-embed=\"video\" data-item-id=\"" + VIDEO_ITEM + "\"><figcaption>Grabación</figcaption></figure>"))
                .contains("data-item-id=\"" + VIDEO_ITEM + "\"");
        assertThat(clean("<figure data-embed=\"video\" data-item-id=\"" + FOREIGN + "\"><figcaption>Ajeno</figcaption></figure>"))
                .doesNotContain("<figure", "data-item-id");
        assertThat(clean("<figure data-embed=\"youtube\" data-youtube-id=\"corto\"></figure>")).doesNotContain("<figure");
        assertThat(clean("<figure data-embed=\"vimeo\" data-youtube-id=\"dQw4w9WgXcQ\"></figure>")).doesNotContain("<figure");
        assertThat(clean("<figure><iframe src=\"https://www.youtube.com/embed/dQw4w9WgXcQ\"></iframe></figure>")).doesNotContain("<figure", "<iframe");
    }

    @Test
    void referencedAssetsAreReadFromTheSanitizedHtml() {
        String out = clean("<p><img data-asset-id=\"" + IMAGE + "\" alt=\"a\"></p><p><a data-asset-id=\"" + FOREIGN + "\">x</a></p>");
        assertThat(PageSanitizer.referencedAssets(out)).containsExactly(IMAGE);
        assertThat(PageSanitizer.sanitize(null, Set.of(), Set.of())).isEmpty();
    }
}
```

- [ ] **Step 3: Ejecutarlo y ver que falla**

Run: `cd backend && ./mvnw -q test -Dtest=PageSanitizerTest`
Expected: FAIL de compilación — `cannot find symbol: variable PageSanitizer`.

- [ ] **Step 4: Implementación mínima**

`backend/pom.xml`, tras el bloque `<!-- OpenAPI -->`:

```xml
		<!-- Sanitización del HTML de las páginas del material (lista blanca; ADR 0028) -->
		<dependency>
			<groupId>com.googlecode.owasp-java-html-sanitizer</groupId>
			<artifactId>owasp-java-html-sanitizer</artifactId>
			<version>20240325.1</version> <!-- fijado 2026-10-07 -->
		</dependency>
```

`material/internal/PageSanitizer.java`:

```java
package cloud.aulasvirtuales.lms.material.internal;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.owasp.html.AttributePolicy;
import org.owasp.html.HtmlPolicyBuilder;
import org.owasp.html.PolicyFactory;

/**
 * HTML de las páginas del material (spec §6, ADR 0028) con lista blanca de OWASP Java HTML Sanitizer. Sin iframe, script, style,
 * formularios ni atributos de evento. Enlaces solo http/https/mailto, con rel="noopener noreferrer". Imágenes y archivos solo como
 * referencias a assets de ESTA página (data-asset-id, nunca src: la URL firmada la pone el visor). Reproductores como nodos
 * tipados (figure data-embed="youtube|video") que el visor convierte en el reproductor de un dominio permitido.
 */
final class PageSanitizer {

    static final int MAX_HTML_CHARS = 1_000_000;

    private static final Pattern YOUTUBE_ID = Pattern.compile("^[A-Za-z0-9_-]{11}$");
    private static final Pattern CELL_SPAN = Pattern.compile("^[1-9][0-9]?$");
    private static final Pattern EMBED = Pattern.compile("^(youtube|video)$");
    private static final Pattern BLANK = Pattern.compile("^_blank$");
    private static final Pattern SAFE_HREF = Pattern.compile("^(https?://|mailto:)", Pattern.CASE_INSENSITIVE);
    private static final Pattern ASSET_REF = Pattern.compile("data-asset-id=\"([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})\"");
    private static final AttributePolicy HREF = (element, attribute, value) -> SAFE_HREF.matcher(value).find() ? value : null;

    private PageSanitizer() { }

    static String sanitize(String html, Set<UUID> pageAssets, Set<UUID> courseVideoItems) {
        Set<String> assets = pageAssets.stream().map(UUID::toString).collect(Collectors.toUnmodifiableSet());
        Set<String> videos = courseVideoItems.stream().map(UUID::toString).collect(Collectors.toUnmodifiableSet());
        PolicyFactory policy = new HtmlPolicyBuilder()
                .allowElements("p", "br", "h2", "h3", "h4", "strong", "em", "u", "s", "code", "pre", "blockquote",
                        "ul", "ol", "li", "hr", "table", "thead", "tbody", "tr", "th", "td", "figcaption")
                .allowAttributes("colspan", "rowspan").matching(CELL_SPAN).onElements("th", "td")
                // Enlaces externos y enlaces a archivos de esta página
                .allowElements("a")
                .allowUrlProtocols("http", "https", "mailto")
                .allowAttributes("href").matching(HREF).onElements("a")
                .allowAttributes("target").matching(BLANK).onElements("a")
                .requireRelsOnLinks("noopener", "noreferrer")
                .allowAttributes("data-asset-id").matching((el, attr, v) -> assets.contains(v) ? v : null).onElements("a", "img")
                // Imágenes: solo assets de la página; sin src (lo pone el visor con una URL firmada)
                .allowAttributes("alt").onElements("img")
                .allowElements((el, attrs) -> value(attrs, "data-asset-id") != null ? el : null, "img")
                // Reproductores tipados
                .allowAttributes("data-embed").matching(EMBED).onElements("figure")
                .allowAttributes("data-youtube-id").matching(YOUTUBE_ID).onElements("figure")
                .allowAttributes("data-item-id").matching((el, attr, v) -> videos.contains(v) ? v : null).onElements("figure")
                .allowElements(PageSanitizer::figure, "figure")
                .toFactory();
        return policy.sanitize(html == null ? "" : html);
    }

    /** Ids de assets que el HTML (ya sanitizado) sigue usando: para recoger los que sobran. */
    static Set<UUID> referencedAssets(String sanitizedHtml) {
        Set<UUID> out = new LinkedHashSet<>();
        Matcher m = ASSET_REF.matcher(sanitizedHtml == null ? "" : sanitizedHtml);
        while (m.find()) out.add(UUID.fromString(m.group(1)));
        return out;
    }

    /** Un figure solo sobrevive como reproductor completo: youtube con id válido, o video con un ítem de vídeo del curso. */
    private static String figure(String element, List<String> attrs) {
        String embed = value(attrs, "data-embed");
        String youtube = value(attrs, "data-youtube-id");
        String item = value(attrs, "data-item-id");
        if ("youtube".equals(embed) && youtube != null && item == null) return element;
        if ("video".equals(embed) && item != null && youtube == null) return element;
        return null;
    }

    /** {@code attrs} alterna nombre y valor (contrato de ElementPolicy; ya filtrado por las políticas de atributo). */
    private static String value(List<String> attrs, String name) {
        for (int i = 0; i + 1 < attrs.size(); i += 2) if (attrs.get(i).equals(name)) return attrs.get(i + 1);
        return null;
    }
}
```

- [ ] **Step 5: Ejecutar y ver que pasa**

Run: `cd backend && ./mvnw -q test -Dtest='PageSanitizerTest,ModularityTest'`
Expected: PASS. Si alguna aserción de formato falla (p. ej. OWASP escribe `<hr />`), corrige el **test** para comprobar presencia/ausencia, nunca relajes la política.

- [ ] **Step 6: Commit**

```bash
git add backend/pom.xml backend/src/main/java/cloud/aulasvirtuales/lms/material/internal/PageSanitizer.java \
  backend/src/test/java/cloud/aulasvirtuales/lms/material/internal/PageSanitizerTest.java
git commit -m "feat(backend): sanitizador OWASP del HTML de páginas con reproductores tipados y cargas XSS conocidas

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 4: Política del documento del editor

**Files:**
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/material/internal/PageDocPolicy.java`
- Create: `backend/src/test/java/cloud/aulasvirtuales/lms/material/internal/PageDocPolicyTest.java`

**Interfaces:**
- Consumes: `tools.jackson.databind.JsonNode`, `tools.jackson.databind.ObjectMapper`; `ErrorCode.VALIDATION`, `ErrorCode.PAGE_TOO_LARGE` (Task 2).
- Produces: `PageDocPolicy.MAX_DOC_BYTES = 1_048_576`, `MAX_DEPTH = 40`, `NODES`, `MARKS`; `static String require(JsonNode doc, ObjectMapper mapper)` (devuelve el JSON serializado); `static DomainException tooLarge(long maxBytes)`.

- [ ] **Step 1: Escribir el test que falla**

```java
package cloud.aulasvirtuales.lms.material.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

class PageDocPolicyTest {

    final ObjectMapper mapper = JsonMapper.builder().build();

    JsonNode json(String s) { return mapper.readTree(s); }

    static ErrorCode code(Throwable e) { return ((DomainException) e).code(); }

    @Test
    void acceptsTheEditorSchema() {
        String doc = "{\"type\":\"doc\",\"content\":[{\"type\":\"heading\",\"attrs\":{\"level\":2},\"content\":[{\"type\":\"text\",\"text\":\"Hola\","
                + "\"marks\":[{\"type\":\"strong\"},{\"type\":\"link\",\"attrs\":{\"href\":\"https://e.org\"}}]}]},"
                + "{\"type\":\"table\",\"content\":[{\"type\":\"table_row\",\"content\":[{\"type\":\"table_header\",\"content\":[{\"type\":\"paragraph\"}]}]}]},"
                + "{\"type\":\"youtube\",\"attrs\":{\"videoId\":\"dQw4w9WgXcQ\",\"title\":\"\"}}]}";
        assertThat(PageDocPolicy.require(json(doc), mapper)).contains("\"heading\"").contains("\"youtube\"");
    }

    @Test
    void rejectsOtherRootsUnknownNodesAndMarks() {
        for (String bad : new String[] {"[]", "{\"type\":\"paragraph\"}", "{\"type\":\"doc\",\"content\":[{\"type\":\"iframe\"}]}",
                "{\"type\":\"doc\",\"content\":[{\"type\":\"paragraph\",\"content\":[{\"type\":\"text\",\"text\":\"x\",\"marks\":[{\"type\":\"script\"}]}]}]}",
                "{\"type\":\"doc\",\"content\":{\"type\":\"paragraph\"}}", "null"}) {
            assertThatThrownBy(() -> PageDocPolicy.require(json(bad), mapper)).as(bad).satisfies(e -> assertThat(code(e)).isEqualTo(ErrorCode.VALIDATION));
        }
        assertThatThrownBy(() -> PageDocPolicy.require(null, mapper)).satisfies(e -> assertThat(code(e)).isEqualTo(ErrorCode.VALIDATION));
    }

    @Test
    void rejectsDeepOrHugeDocuments() {
        StringBuilder deep = new StringBuilder("{\"type\":\"doc\",\"content\":[");
        for (int i = 0; i < 50; i++) deep.append("{\"type\":\"blockquote\",\"content\":[");
        deep.append("{\"type\":\"paragraph\"}");
        deep.append("]}".repeat(50)).append("]}");
        assertThatThrownBy(() -> PageDocPolicy.require(json(deep.toString()), mapper)).satisfies(e -> assertThat(code(e)).isEqualTo(ErrorCode.VALIDATION));

        String huge = "{\"type\":\"doc\",\"content\":[{\"type\":\"paragraph\",\"content\":[{\"type\":\"text\",\"text\":\"" + "x".repeat(1_100_000) + "\"}]}]}";
        assertThatThrownBy(() -> PageDocPolicy.require(json(huge), mapper)).satisfies(e -> {
            assertThat(code(e)).isEqualTo(ErrorCode.PAGE_TOO_LARGE);
            assertThat(((DomainException) e).properties()).containsEntry("maxBytes", (long) PageDocPolicy.MAX_DOC_BYTES);
        });
    }
}
```

- [ ] **Step 2: Ejecutarlo y ver que falla**

Run: `cd backend && ./mvnw -q test -Dtest=PageDocPolicyTest`
Expected: FAIL de compilación — `cannot find symbol: variable PageDocPolicy`.

- [ ] **Step 3: Implementación mínima**

```java
package cloud.aulasvirtuales.lms.material.internal;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Documento del editor (JSON de ProseMirror) que se guarda en page_doc para reeditar. No se muestra a estudiantes (eso es
 * page_html, sanitizado), pero se acota igual: raíz doc, nodos y marcas del esquema del editor, profundidad y tamaño máximos.
 */
final class PageDocPolicy {

    static final int MAX_DOC_BYTES = 1_048_576;
    static final int MAX_DEPTH = 40;
    static final Set<String> NODES = Set.of("doc", "paragraph", "heading", "blockquote", "code_block", "horizontal_rule", "bullet_list",
            "ordered_list", "list_item", "hard_break", "text", "image", "attachment", "youtube", "video", "table", "table_row",
            "table_header", "table_cell");
    static final Set<String> MARKS = Set.of("strong", "em", "underline", "strike", "code", "link");

    private PageDocPolicy() { }

    static String require(JsonNode doc, ObjectMapper mapper) {
        if (doc == null || !doc.isObject() || !"doc".equals(doc.path("type").asString(""))) throw new DomainException(ErrorCode.VALIDATION);
        String json = mapper.writeValueAsString(doc);
        if (json.getBytes(StandardCharsets.UTF_8).length > MAX_DOC_BYTES) throw tooLarge(MAX_DOC_BYTES);
        walk(doc, 0);
        return json;
    }

    static DomainException tooLarge(long maxBytes) {
        return new DomainException(ErrorCode.PAGE_TOO_LARGE, maxBytes).withProperty("maxBytes", maxBytes);
    }

    private static void walk(JsonNode node, int depth) {
        if (depth > MAX_DEPTH || !node.isObject() || !NODES.contains(node.path("type").asString(""))) throw new DomainException(ErrorCode.VALIDATION);
        JsonNode marks = node.path("marks");
        if (marks.isArray()) {
            for (JsonNode m : marks) if (!m.isObject() || !MARKS.contains(m.path("type").asString(""))) throw new DomainException(ErrorCode.VALIDATION);
        } else if (!marks.isMissingNode()) {
            throw new DomainException(ErrorCode.VALIDATION);
        }
        JsonNode content = node.path("content");
        if (content.isArray()) {
            for (JsonNode child : content) walk(child, depth + 1);
        } else if (!content.isMissingNode()) {
            throw new DomainException(ErrorCode.VALIDATION);
        }
    }
}
```

- [ ] **Step 4: Ejecutar y ver que pasa**

Run: `cd backend && ./mvnw -q test -Dtest=PageDocPolicyTest`
Expected: PASS (3 tests).

- [ ] **Step 5: Commit**

```bash
git add backend/src/main/java/cloud/aulasvirtuales/lms/material/internal/PageDocPolicy.java \
  backend/src/test/java/cloud/aulasvirtuales/lms/material/internal/PageDocPolicyTest.java
git commit -m "feat(backend): validación del documento del editor (esquema, profundidad y tamaño)

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 5: Ítems `PAGE` — dominio, almacenes y creación

**Files:**
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/material/internal/domain/CourseItem.java` (campo, fábrica, getters, `savePage`)
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/material/internal/repo/CourseItemRepository.java` (`lockById`, `findByCourseIdAndKind`)
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/material/internal/{PageAssetStore,PageDrafts,PageService}.java`
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/material/internal/MaterialService.java` (constructor; `removeItem`)
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/material/internal/web/MaterialController.java` (constructor; rama `PAGE`)
- Modify: `backend/src/test/java/cloud/aulasvirtuales/lms/material/internal/MaterialItemsFlowTest.java` (aserción de `PAGE`)
- Create: `backend/src/test/java/cloud/aulasvirtuales/lms/material/internal/MaterialPagesFlowTest.java`

**Interfaces:**
- Consumes: `MaterialService.editableSection/editableItem/lockCourse/nextItemPosition/blank/truncate/userId/removeItem` (Plan 1); `MaterialViews.item(CourseItem, CourseSection, Instant)`; `Assets.delete`; `TenantContext.require()`.
- Produces:
  - `CourseItem.page(UUID id, UUID courseId, UUID sectionId, String title, int position, String html, String doc, UUID createdBy)`, `int getPageVersion()`, `Instant getUpdatedAt()`, `void savePage(String html, String doc)` (incrementa la versión).
  - `CourseItemRepository.lockById(UUID) → Optional<CourseItem>` (`SELECT … FOR UPDATE`), `findByCourseIdAndKind(UUID, ItemKind) → List<CourseItem>`.
  - `PageAssetStore`: `attach(UUID itemId, UUID assetId)`, `exists(UUID assetId)`, `assetsOf(UUID itemId) → List<UUID>`, `attachedBefore(UUID itemId, Instant cutoff) → List<UUID>`, `delete(UUID assetId)`, `deleteAllOf(UUID itemId)`.
  - `PageDrafts`: `record Draft(String doc, int baseVersion, Instant savedAt)`, `find(UUID itemId, UUID userId) → Optional<Draft>`, `upsert(UUID itemId, UUID userId, String doc, int baseVersion) → Instant`, `delete(UUID itemId, UUID userId)`, `docsOf(UUID itemId) → List<String>`, `deleteOlderThan(Instant) → int`.
  - `PageService` (constructor definitivo para las Tasks 6-8): `DEFAULT_TITLE = "Página"`, `EMPTY_DOC`, `createPage(UUID sectionId, String title) → ItemView`, ayudante `editablePage(UUID itemId) → CourseItem`.
  - REST: `POST /api/tenant/sections/{sectionId}/items {kind: PAGE, title?}` → 201 `ItemView`.

- [ ] **Step 1: Escribir el test que falla**

`MaterialPagesFlowTest.java` (la Task 6 le añade tests):

```java
package cloud.aulasvirtuales.lms.material.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.support.TenantApi;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Import;
import tools.jackson.databind.json.JsonMapper;

@Import(MaterialFlowSupport.MemoryStorage.class)
class MaterialPagesFlowTest extends MaterialFlowSupport {

    static final JsonMapper JSON = JsonMapper.builder().build();
    static final String DOC = "{\"type\":\"doc\",\"content\":[{\"type\":\"paragraph\",\"content\":[{\"type\":\"text\",\"text\":\"Hola\"}]}]}";

    String createPage(String token, String sectionId, String title) {
        var r = api.post(token, "/api/tenant/sections/" + sectionId + "/items", "{\"kind\":\"PAGE\",\"title\":\"%s\"}".formatted(title));
        assertThat(r).hasStatus(201);
        return TenantApi.json(r, "$.id");
    }

    String pageUri(String id) { return "/api/tenant/items/" + id + "/page"; }

    String saveBody(String doc, String html, int base) {
        return JSON.writeValueAsString(Map.of("doc", JSON.readTree(doc), "html", html, "baseVersion", base));
    }

    String draftBody(String doc, int base) {
        return JSON.writeValueAsString(Map.of("doc", JSON.readTree(doc), "baseVersion", base));
    }

    @Test
    void teachersCreateEmptyDraftPages() {
        String s = section("Unidad 1");
        var r = api.post(teacher, "/api/tenant/sections/" + s + "/items", "{\"kind\":\"PAGE\",\"title\":\"Bienvenida\"}");
        assertThat(r).hasStatus(201).bodyJson().extractingPath("$.kind").isEqualTo("PAGE");
        assertThat(r).bodyJson().extractingPath("$.status").isEqualTo("DRAFT");
        assertThat(api.post(teacher, "/api/tenant/sections/" + s + "/items", "{\"kind\":\"PAGE\"}"))
                .hasStatus(201).bodyJson().extractingPath("$.title").isEqualTo("Página");
        assertThat(api.post(student, "/api/tenant/sections/" + s + "/items", "{\"kind\":\"PAGE\",\"title\":\"X\"}")).hasStatus(403);
        assertThat(itemTitles(teacher, s)).containsExactly("Bienvenida", "Página");
    }
}
```

En `MaterialItemsFlowTest#youTubeLinksBecomeNoCookieVideos` (Plan 1, Task 9) cambia la última línea a:

```java
        assertThat(api.post(teacher, items(s), "{\"kind\":\"PAGE\",\"title\":\"Página\"}")).hasStatus(201);   // fase 3: páginas
```

- [ ] **Step 2: Ejecutarlo y ver que falla**

Run: `cd backend && ./mvnw -q test -Dtest='MaterialPagesFlowTest,MaterialItemsFlowTest'`
Expected: FAIL — `expected status 201 but was 422` (el controlador aún rechaza `PAGE`).

- [ ] **Step 3: Dominio y repositorio**

`CourseItem.java`: añade el campo tras `pageDoc`, la fábrica junto a las demás y los métodos:

```java
    @Column(name = "page_version", nullable = false) private int pageVersion;
```

```java
    public static CourseItem page(UUID id, UUID courseId, UUID sectionId, String title, int position, String html, String doc, UUID createdBy) {
        CourseItem i = new CourseItem(id, courseId, sectionId, ItemKind.PAGE, title, position, createdBy);
        i.pageHtml = html;
        i.pageDoc = doc;
        return i;
    }
```

```java
    public int getPageVersion() { return pageVersion; }
    public Instant getUpdatedAt() { return updatedAt; }

    /** Guarda contenido YA sanitizado y sube la versión (la versión base la compara PageService con la fila bloqueada). */
    public void savePage(String html, String doc) {
        this.pageHtml = html;
        this.pageDoc = doc;
        this.pageVersion++;
        touch();
    }
```

`CourseItemRepository.java` (imports `cloud.aulasvirtuales.lms.material.ItemKind`, `jakarta.persistence.LockModeType`, `java.util.Optional`, `org.springframework.data.jpa.repository.Lock`, `org.springframework.data.jpa.repository.Query`, `org.springframework.data.repository.query.Param`):

```java
    /** SELECT … FOR UPDATE: guardado y autoguardado de una página se serializan y comparan la versión real. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select i from CourseItem i where i.id = :id")
    Optional<CourseItem> lockById(@Param("id") UUID id);

    List<CourseItem> findByCourseIdAndKind(UUID courseId, ItemKind kind);
```

- [ ] **Step 4: Almacenes de adjuntos y borradores**

`material/internal/PageAssetStore.java`:

```java
package cloud.aulasvirtuales.lms.material.internal;

import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.storage.Assets;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Imágenes y archivos subidos desde una página (course_page_asset). Con RLS: todo se limita a la institución actual. */
@Component
class PageAssetStore {

    private final JdbcTemplate jdbc;
    private final Assets assets;

    PageAssetStore(JdbcTemplate jdbc, Assets assets) {
        this.jdbc = jdbc;
        this.assets = assets;
    }

    void attach(UUID itemId, UUID assetId) {
        jdbc.update("INSERT INTO course_page_asset(asset_id, tenant_id, item_id) VALUES (?, ?, ?)", assetId, TenantContext.require(), itemId);
    }

    boolean exists(UUID assetId) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM course_page_asset WHERE asset_id = ?)", Boolean.class, assetId));
    }

    List<UUID> assetsOf(UUID itemId) {
        return jdbc.queryForList("SELECT asset_id FROM course_page_asset WHERE item_id = ? ORDER BY created_at, asset_id", UUID.class, itemId);
    }

    List<UUID> attachedBefore(UUID itemId, Instant cutoff) {
        return jdbc.queryForList("SELECT asset_id FROM course_page_asset WHERE item_id = ? AND created_at < ? ORDER BY created_at",
                UUID.class, itemId, Timestamp.from(cutoff));
    }

    /** Quita el adjunto y borra el asset: la fila en esta transacción, el objeto de R2 tras el commit (Assets.delete). */
    void delete(UUID assetId) {
        jdbc.update("DELETE FROM course_page_asset WHERE asset_id = ?", assetId);
        assets.delete(assetId);
    }

    void deleteAllOf(UUID itemId) {
        for (UUID assetId : assetsOf(itemId)) delete(assetId);
    }
}
```

`material/internal/PageDrafts.java`:

```java
package cloud.aulasvirtuales.lms.material.internal;

import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Borradores de autoguardado: uno por (página, usuario), con upsert; caducan con la tarea periódica (Task 8). */
@Component
class PageDrafts {

    record Draft(String doc, int baseVersion, Instant savedAt) { }

    private final JdbcTemplate jdbc;

    PageDrafts(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    Optional<Draft> find(UUID itemId, UUID userId) {
        return jdbc.query("SELECT doc::text AS doc, base_version, updated_at FROM course_page_draft WHERE item_id = ? AND user_id = ?",
                (rs, n) -> new Draft(rs.getString("doc"), rs.getInt("base_version"), rs.getTimestamp("updated_at").toInstant()), itemId, userId)
                .stream().findFirst();
    }

    Instant upsert(UUID itemId, UUID userId, String doc, int baseVersion) {
        Instant now = Instant.now();
        jdbc.update("""
                INSERT INTO course_page_draft(item_id, user_id, tenant_id, doc, base_version, updated_at) VALUES (?, ?, ?, ?::jsonb, ?, ?)
                ON CONFLICT (item_id, user_id) DO UPDATE
                  SET doc = EXCLUDED.doc, base_version = EXCLUDED.base_version, updated_at = EXCLUDED.updated_at""",
                itemId, userId, TenantContext.require(), doc, baseVersion, Timestamp.from(now));
        return now;
    }

    void delete(UUID itemId, UUID userId) {
        jdbc.update("DELETE FROM course_page_draft WHERE item_id = ? AND user_id = ?", itemId, userId);
    }

    List<String> docsOf(UUID itemId) {
        return jdbc.queryForList("SELECT doc::text FROM course_page_draft WHERE item_id = ?", String.class, itemId);
    }

    int deleteOlderThan(Instant cutoff) {
        return jdbc.update("DELETE FROM course_page_draft WHERE updated_at < ?", Timestamp.from(cutoff));
    }
}
```

- [ ] **Step 5: Servicio de páginas (creación) y cableado**

`material/internal/PageService.java` (las Tasks 6, 7 y 8 le añaden métodos; el constructor ya es el definitivo):

```java
package cloud.aulasvirtuales.lms.material.internal;

import cloud.aulasvirtuales.lms.material.ItemKind;
import cloud.aulasvirtuales.lms.material.internal.MaterialViews.ItemView;
import cloud.aulasvirtuales.lms.material.internal.domain.CourseItem;
import cloud.aulasvirtuales.lms.material.internal.domain.CourseSection;
import cloud.aulasvirtuales.lms.material.internal.repo.CourseItemRepository;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.storage.Assets;
import java.time.Instant;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

/**
 * Páginas ricas del material (spec §6, ADR 0028). El editor guarda su documento (JSON de ProseMirror, para reeditar) y el HTML;
 * el servidor valida el documento, sanitiza el HTML con lista blanca y versiona la página. El autoguardado escribe un borrador
 * por (página, usuario) con la versión en que se basa: si otra edición ya la cambió, 409 PAGE_CONFLICT y no se pisa nada.
 */
@Service
@Transactional
public class PageService {

    static final String DEFAULT_TITLE = "Página";
    static final String EMPTY_DOC = "{\"type\":\"doc\",\"content\":[{\"type\":\"paragraph\"}]}";

    final MaterialService material;
    final CourseItemRepository items;
    final MaterialViews views;
    final MaterialAccess access;
    final PageAssetStore pageAssets;
    final PageDrafts drafts;
    final Assets assets;
    final QuotaService quotas;
    final ObjectMapper mapper;
    final TransactionTemplate tx;

    public PageService(MaterialService material, CourseItemRepository items, MaterialViews views, MaterialAccess access, PageAssetStore pageAssets,
                       PageDrafts drafts, Assets assets, QuotaService quotas, ObjectMapper mapper, PlatformTransactionManager txManager) {
        this.material = material;
        this.items = items;
        this.views = views;
        this.access = access;
        this.pageAssets = pageAssets;
        this.drafts = drafts;
        this.assets = assets;
        this.quotas = quotas;
        this.mapper = mapper;
        this.tx = new TransactionTemplate(txManager);
    }

    /** Página vacía en borrador al final de la sección. */
    public ItemView createPage(UUID sectionId, String title) {
        CourseSection s = material.editableSection(sectionId);
        material.lockCourse(s.getCourseId());
        String name = MaterialService.blank(title) ? DEFAULT_TITLE : MaterialService.truncate(title.strip());
        CourseItem i = items.save(CourseItem.page(UUID.randomUUID(), s.getCourseId(), s.getId(), name,
                material.nextItemPosition(s.getId()), "", EMPTY_DOC, MaterialService.userId()));
        return views.item(i, s, Instant.now());
    }

    CourseItem editablePage(UUID itemId) {
        CourseItem i = material.editableItem(itemId);
        if (i.getKind() != ItemKind.PAGE) throw new DomainException(ErrorCode.NOT_FOUND);
        return i;
    }
}
```

> Nota: `PageService` llama solo a **métodos** de `MaterialService` (nunca a sus campos): es un proxy de Spring y sus campos están vacíos en el proxy.

`MaterialService.java`: añade el campo `final PageAssetStore pageAssets;`, el parámetro `PageAssetStore pageAssets` **al final** del constructor existente (tras `PlatformTransactionManager txManager` y los que haya añadido la Fase 2) con `this.pageAssets = pageAssets;`, y como **primera línea** de `removeItem`:

```java
        if (i.getKind() == ItemKind.PAGE) pageAssets.deleteAllOf(i.getId());   // fase 3: imágenes y archivos de la página (antes de la fila)
```

`MaterialController.java`: import `cloud.aulasvirtuales.lms.material.internal.PageService`; campo `private final PageService pages;`; constructor `public MaterialController(MaterialService material, PageService pages)` (conserva otros parámetros de la Fase 2); en `createItem` la rama `PAGE` pasa a:

```java
            case PAGE -> pages.createPage(sectionId, b.title());
```

- [ ] **Step 6: Ejecutar y ver que pasa**

Run: `cd backend && ./mvnw -q test -Dtest='MaterialPagesFlowTest,MaterialItemsFlowTest,MaterialFilesFlowTest,ModularityTest'`
Expected: PASS.

- [ ] **Step 7: Commit**

```bash
git add backend/src/main/java/cloud/aulasvirtuales/lms/material \
  backend/src/test/java/cloud/aulasvirtuales/lms/material/internal/MaterialPagesFlowTest.java \
  backend/src/test/java/cloud/aulasvirtuales/lms/material/internal/MaterialItemsFlowTest.java
git commit -m "feat(backend): ítems de página con almacenes de adjuntos y borradores

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 6: Lectura, guardado versionado, borradores y vista del estudiante

**Files:**
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/material/internal/PageService.java` (records y métodos)
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/material/internal/web/MaterialRequests.java` (`SavePage`, `SaveDraft`)
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/material/internal/web/PageController.java`
- Modify: `backend/src/test/java/cloud/aulasvirtuales/lms/material/internal/MaterialPagesFlowTest.java` (tests nuevos)

**Interfaces:**
- Consumes: `PageSanitizer.sanitize/MAX_HTML_CHARS` (Task 3), `PageDocPolicy.require/tooLarge` (Task 4), `PageDrafts`, `PageAssetStore`, `CourseItemRepository.lockById/findByCourseIdAndKind` (Task 5); `MaterialAccess.requireView/requireEdit/canEdit`, `MaterialService.section`, `Assets.findAll/downloadUrl`.
- Produces:
  - records `PageService.PageAssetView(UUID assetId, String filename, String contentType, long sizeBytes, String url)`, `PageDraftView(JsonNode doc, int baseVersion, Instant savedAt)`, `PageView(UUID itemId, UUID courseId, UUID sectionId, String title, PublicationStatus status, int version, JsonNode doc, String html, Instant updatedAt, PageDraftView draft, List<PageAssetView> assets)`, `RenderedPage(UUID itemId, String title, int version, String html, List<PageAssetView> assets)`, `DraftSaved(int baseVersion, Instant savedAt)`.
  - `PageService`: `page(UUID) → PageView`, `save(UUID, JsonNode doc, String html, int baseVersion) → PageView`, `saveDraft(UUID, JsonNode doc, int baseVersion) → DraftSaved`, `discardDraft(UUID)`, `render(UUID) → RenderedPage`; ayudantes `visiblePage(UUID)`, `assetViews(UUID)`; constantes `GC_GRACE = 1 h`, `INLINE_IMAGES`.
  - `MaterialRequests.SavePage(JsonNode doc, String html, Integer baseVersion)`, `MaterialRequests.SaveDraft(JsonNode doc, Integer baseVersion)`.
  - REST `GET|PUT /api/tenant/items/{itemId}/page`, `PUT|DELETE /api/tenant/items/{itemId}/page/draft`, `GET /api/tenant/items/{itemId}/page/render` (lecturas con `Cache-Control: no-store`).

- [ ] **Step 1: Escribir los tests que fallan**

Añade a `MaterialPagesFlowTest`:

```java
    @Test
    void savedHtmlIsSanitizedOnTheServer() {
        String s = section("Unidad 1");
        String p = createPage(teacher, s, "Bienvenida");
        String html = "<h2>Hola</h2><p onclick=\"alert(1)\">Texto <a href=\"https://example.org\" target=\"_blank\">enlace</a></p>"
                + "<script>alert(1)</script><iframe src=\"https://evil.example\"></iframe><img src=x onerror=alert(1)>"
                + "<figure data-embed=\"youtube\" data-youtube-id=\"dQw4w9WgXcQ\"><figcaption>Clase</figcaption></figure>";
        var r = api.put(teacher, pageUri(p), saveBody(DOC, html, 0));
        assertThat(r).hasStatusOk().bodyJson().extractingPath("$.version").isEqualTo(1);
        String saved = TenantApi.json(r, "$.html");
        assertThat(saved).contains("<h2>Hola</h2>", "noopener", "data-youtube-id=\"dQw4w9WgXcQ\"")
                .doesNotContain("<script", "onclick", "<iframe", "onerror", "alert");
        assertThat(api.get(teacher, pageUri(p))).hasStatusOk().bodyJson().extractingPath("$.doc.content[0].content[0].text").isEqualTo("Hola");
    }

    @Test
    void autosaveCannotOverwriteANewerVersion() {
        String s = section("Unidad 1");
        String p = createPage(teacher, s, "Compartida");
        assertThat(api.put(admin, pageUri(p), saveBody(DOC, "<p>de la administradora</p>", 0))).hasStatusOk();   // versión 1
        var stale = api.put(teacher, pageUri(p) + "/draft", draftBody(DOC, 0));
        assertThat(stale).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("PAGE_CONFLICT");
        assertThat(stale).bodyJson().extractingPath("$.currentVersion").isEqualTo(1);
        assertThat(api.put(teacher, pageUri(p), saveBody(DOC, "<p>vieja</p>", 0))).hasStatus(409);
        assertThat(api.get(teacher, pageUri(p))).bodyJson().extractingPath("$.html").isEqualTo("<p>de la administradora</p>");
        assertThat(api.put(teacher, pageUri(p) + "/draft", draftBody(DOC, 1))).hasStatusOk().bodyJson().extractingPath("$.baseVersion").isEqualTo(1);
        assertThat(api.put(teacher, pageUri(p), saveBody(DOC, "<p>nueva</p>", 1))).hasStatusOk().bodyJson().extractingPath("$.version").isEqualTo(2);
    }

    @Test
    void draftsBelongToTheirAuthorAndDisappearOnSave() {
        String s = section("Unidad 1");
        String p = createPage(teacher, s, "Borradores");
        String draftDoc = "{\"type\":\"doc\",\"content\":[{\"type\":\"paragraph\",\"content\":[{\"type\":\"text\",\"text\":\"sin guardar\"}]}]}";
        assertThat(api.put(teacher, pageUri(p) + "/draft", draftBody(draftDoc, 0))).hasStatusOk();
        assertThat(api.get(teacher, pageUri(p))).bodyJson().extractingPath("$.draft.doc.content[0].content[0].text").isEqualTo("sin guardar");
        assertThat(api.get(teacher, pageUri(p))).bodyJson().extractingPath("$.draft.baseVersion").isEqualTo(0);
        assertThat(api.get(admin, pageUri(p))).bodyJson().extractingPath("$.draft").isNull();
        assertThat(api.put(teacher, pageUri(p), saveBody(draftDoc, "<p>sin guardar</p>", 0))).hasStatusOk();
        assertThat(api.get(teacher, pageUri(p))).bodyJson().extractingPath("$.draft").isNull();
        assertThat(api.put(admin, pageUri(p) + "/draft", draftBody(draftDoc, 1))).hasStatusOk();
        assertThat(api.delete(admin, pageUri(p) + "/draft")).hasStatus(204);
        assertThat(api.get(admin, pageUri(p))).bodyJson().extractingPath("$.draft").isNull();
    }

    @Test
    void hugeContentIsRejectedWithoutChangingThePage() {
        String s = section("Unidad 1");
        String p = createPage(teacher, s, "Grande");
        var html = api.put(teacher, pageUri(p), saveBody(DOC, "x".repeat(1_000_001), 0));
        assertThat(html).hasStatus(422).bodyJson().extractingPath("$.code").isEqualTo("PAGE_TOO_LARGE");
        assertThat(html).bodyJson().extractingPath("$.maxBytes").isEqualTo(1_000_000);
        String hugeDoc = "{\"type\":\"doc\",\"content\":[{\"type\":\"paragraph\",\"content\":[{\"type\":\"text\",\"text\":\"" + "y".repeat(1_100_000) + "\"}]}]}";
        assertThat(api.put(teacher, pageUri(p), saveBody(hugeDoc, "<p>y</p>", 0))).hasStatus(422).bodyJson().extractingPath("$.code").isEqualTo("PAGE_TOO_LARGE");
        assertThat(api.put(teacher, pageUri(p) + "/draft", draftBody(hugeDoc, 0))).hasStatus(422);
        assertThat(api.put(teacher, pageUri(p), saveBody("{\"type\":\"doc\",\"content\":[{\"type\":\"iframe\"}]}", "<p>x</p>", 0))).hasStatus(422);
        var still = api.get(teacher, pageUri(p));
        assertThat(still).bodyJson().extractingPath("$.version").isEqualTo(0);
        assertThat(still).bodyJson().extractingPath("$.draft").isNull();
    }

    @Test
    void studentsOnlyRenderLivePagesAndNeverReadTheEditorDocument() {
        String s = section("Unidad 1");
        String p = createPage(teacher, s, "Lectura");
        assertThat(api.put(teacher, pageUri(p), saveBody(DOC, "<p>Hola</p>", 0))).hasStatusOk();
        assertThat(api.get(student, pageUri(p) + "/render")).hasStatus(404);
        publishSection(s);
        publishItem(p);
        var r = api.get(student, pageUri(p) + "/render");
        assertThat(r).hasStatusOk().bodyJson().extractingPath("$.html").isEqualTo("<p>Hola</p>");
        assertThat(r.getResponse().getHeader("Cache-Control")).contains("no-store");
        assertThat(api.get(student, pageUri(p))).hasStatus(403);
        assertThat(api.get(outsider, pageUri(p) + "/render")).hasStatus(403);
        assertThat(api.get(teacher, pageUri(link(s, "Enlace", "https://example.org")) + "/render")).hasStatus(404);
    }

    @Test
    void embeddedVideosMustBeVideosOfTheSameCourse() {
        String s = section("Unidad 1");
        String p = createPage(teacher, s, "Con vídeo");
        String mine = youtube(s, "https://youtu.be/dQw4w9WgXcQ");
        String otherCourse = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"OTRA\",\"fullName\":\"Otra\"}"), "$.id");
        String otherSection = TenantApi.json(api.post(admin, "/api/tenant/courses/" + otherCourse + "/sections", "{\"title\":\"Ajena\"}"), "$.id");
        String foreign = TenantApi.json(api.post(admin, "/api/tenant/sections/" + otherSection + "/items",
                "{\"kind\":\"VIDEO\",\"url\":\"https://youtu.be/dQw4w9WgXcQ\"}"), "$.id");
        String html = "<figure data-embed=\"video\" data-item-id=\"" + mine + "\"><figcaption>Mío</figcaption></figure>"
                + "<figure data-embed=\"video\" data-item-id=\"" + foreign + "\"><figcaption>Ajeno</figcaption></figure>";
        String saved = TenantApi.json(api.put(teacher, pageUri(p), saveBody(DOC, html, 0)), "$.html");
        assertThat(saved).contains("data-item-id=\"" + mine + "\"").doesNotContain(foreign);
    }
```

- [ ] **Step 2: Ejecutarlos y ver que fallan**

Run: `cd backend && ./mvnw -q test -Dtest=MaterialPagesFlowTest`
Expected: FAIL — `PUT /api/tenant/items/{id}/page` responde 404/405 (no hay controlador).

- [ ] **Step 3: Peticiones**

`MaterialRequests.java` (import `tools.jackson.databind.JsonNode`):

```java
    /** Guardado: documento del editor + su HTML (el servidor lo sanitiza) + versión en que se basa la edición. */
    public record SavePage(@NotNull JsonNode doc, @NotNull String html, @NotNull @Min(0) Integer baseVersion) { }

    /** Autoguardado del borrador (solo el documento: nadie más lo ve). */
    public record SaveDraft(@NotNull JsonNode doc, @NotNull @Min(0) Integer baseVersion) { }
```

- [ ] **Step 4: Servicio**

`PageService.java`: imports `cloud.aulasvirtuales.lms.catalog.CourseView`, `cloud.aulasvirtuales.lms.material.PublicationStatus`, `cloud.aulasvirtuales.lms.storage.AssetView`, `java.time.Duration`, `java.util.Comparator`, `java.util.List`, `java.util.Map`, `java.util.Set`, `java.util.stream.Collectors`, `tools.jackson.databind.JsonNode`; tras las constantes:

```java
    static final Duration GC_GRACE = Duration.ofHours(1);
    static final Set<String> INLINE_IMAGES = Set.of("image/png", "image/jpeg", "image/gif", "image/webp");

    public record PageAssetView(UUID assetId, String filename, String contentType, long sizeBytes, String url) { }
    public record PageDraftView(JsonNode doc, int baseVersion, Instant savedAt) { }
    public record PageView(UUID itemId, UUID courseId, UUID sectionId, String title, PublicationStatus status, int version, JsonNode doc,
                           String html, Instant updatedAt, PageDraftView draft, List<PageAssetView> assets) { }
    public record RenderedPage(UUID itemId, String title, int version, String html, List<PageAssetView> assets) { }
    public record DraftSaved(int baseVersion, Instant savedAt) { }
```

y los métodos (antes de `editablePage`):

```java
    /** Vista del editor: documento, HTML guardado, el borrador de quien pregunta (si lo hay) y los adjuntos con URL firmada. */
    @Transactional(readOnly = true)
    public PageView page(UUID itemId) {
        return view(editablePage(itemId));
    }

    /** Guarda: valida el documento, sanitiza el HTML, sube la versión, borra el borrador propio y recoge adjuntos sin uso. */
    public PageView save(UUID itemId, JsonNode doc, String html, int baseVersion) {
        CourseItem i = lockedPage(itemId);
        requireVersion(i, baseVersion);
        if (html.length() > PageSanitizer.MAX_HTML_CHARS) throw PageDocPolicy.tooLarge(PageSanitizer.MAX_HTML_CHARS);
        String docJson = PageDocPolicy.require(doc, mapper);
        String clean = PageSanitizer.sanitize(html, Set.copyOf(pageAssets.assetsOf(itemId)), courseVideoItems(i.getCourseId()));
        i.savePage(clean, docJson);
        drafts.delete(itemId, MaterialService.userId());
        collectGarbage(itemId, clean);
        return view(i);
    }

    /** Autoguardado: upsert del borrador propio si la versión base sigue siendo la actual (si no, 409 PAGE_CONFLICT). */
    public DraftSaved saveDraft(UUID itemId, JsonNode doc, int baseVersion) {
        CourseItem i = lockedPage(itemId);
        requireVersion(i, baseVersion);
        String docJson = PageDocPolicy.require(doc, mapper);
        return new DraftSaved(baseVersion, drafts.upsert(itemId, MaterialService.userId(), docJson, baseVersion));
    }

    public void discardDraft(UUID itemId) {
        editablePage(itemId);
        drafts.delete(itemId, MaterialService.userId());
    }

    /** Lo que ve un estudiante (o el docente en la vista previa): HTML sanitizado y adjuntos firmados. 404 si no está viva. */
    @Transactional(readOnly = true)
    public RenderedPage render(UUID itemId) {
        CourseItem i = visiblePage(itemId);
        return new RenderedPage(i.getId(), i.getTitle(), i.getPageVersion(), i.getPageHtml(), assetViews(i.getId()));
    }

    // ------------------------------------------------------------------ ayudantes

    /** Bloquea la fila ANTES de leerla (FOR UPDATE): la versión que se compara es la real, no una copia vieja del contexto. */
    private CourseItem lockedPage(UUID itemId) {
        CourseItem i = items.lockById(itemId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        access.requireEdit(i.getCourseId());
        if (i.getKind() != ItemKind.PAGE) throw new DomainException(ErrorCode.NOT_FOUND);
        return i;
    }

    CourseItem visiblePage(UUID itemId) {
        CourseItem i = items.findById(itemId).filter(x -> x.getKind() == ItemKind.PAGE)
                .orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        CourseView c = access.requireView(i.getCourseId());
        if (!access.canEdit(c)) {
            Instant now = Instant.now();
            if (!material.section(i.getSectionId()).liveAt(now) || !i.liveAt(now)) throw new DomainException(ErrorCode.NOT_FOUND);
        }
        return i;
    }

    private static void requireVersion(CourseItem i, int baseVersion) {
        if (i.getPageVersion() != baseVersion) {
            throw new DomainException(ErrorCode.PAGE_CONFLICT, i.getPageVersion()).withProperty("currentVersion", i.getPageVersion());
        }
    }

    private Set<UUID> courseVideoItems(UUID courseId) {
        return items.findByCourseIdAndKind(courseId, ItemKind.VIDEO).stream().map(CourseItem::getId).collect(Collectors.toUnmodifiableSet());
    }

    private PageView view(CourseItem i) {
        PageDraftView draft = drafts.find(i.getId(), MaterialService.userId())
                .map(d -> new PageDraftView(mapper.readTree(d.doc()), d.baseVersion(), d.savedAt())).orElse(null);
        return new PageView(i.getId(), i.getCourseId(), i.getSectionId(), i.getTitle(), i.getStatus(), i.getPageVersion(),
                mapper.readTree(i.getPageDoc()), i.getPageHtml(), i.getUpdatedAt(), draft, assetViews(i.getId()));
    }

    List<PageAssetView> assetViews(UUID itemId) {
        Map<UUID, AssetView> found = assets.findAll(pageAssets.assetsOf(itemId));
        return found.values().stream().sorted(Comparator.comparing(AssetView::originalFilename))
                .map(a -> new PageAssetView(a.id(), a.originalFilename(), a.contentType(), a.sizeBytes(),
                        INLINE_IMAGES.contains(a.contentType()) ? assets.downloadUrl(a.id(), true) : null))
                .toList();
    }

    /**
     * Borra los adjuntos que ni el HTML guardado ni ningún borrador usan. Solo los de más de GC_GRACE: una imagen recién subida
     * puede no estar aún en el borrador (el autoguardado espera 1,5 s) y no debe perderse por un guardado simultáneo.
     */
    private void collectGarbage(UUID itemId, String cleanHtml) {
        Set<UUID> used = PageSanitizer.referencedAssets(cleanHtml);
        List<String> draftDocs = drafts.docsOf(itemId);
        for (UUID a : pageAssets.attachedBefore(itemId, Instant.now().minus(GC_GRACE))) {
            String id = a.toString();
            if (used.contains(a) || draftDocs.stream().anyMatch(d -> d.contains(id))) continue;
            pageAssets.delete(a);
        }
    }
```

- [ ] **Step 5: Controlador**

`material/internal/web/PageController.java`:

```java
package cloud.aulasvirtuales.lms.material.internal.web;

import cloud.aulasvirtuales.lms.material.internal.PageService;
import cloud.aulasvirtuales.lms.material.internal.PageService.DraftSaved;
import cloud.aulasvirtuales.lms.material.internal.PageService.PageView;
import cloud.aulasvirtuales.lms.material.internal.PageService.RenderedPage;
import cloud.aulasvirtuales.lms.material.internal.web.MaterialRequests.SaveDraft;
import cloud.aulasvirtuales.lms.material.internal.web.MaterialRequests.SavePage;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/** Páginas ricas (ADR 0028). La autorización por curso la hace PageService (MaterialAccess); las lecturas no se cachean. */
@RestController
@RequestMapping("/api/tenant/items/{itemId}/page")
public class PageController {

    private final PageService pages;

    public PageController(PageService pages) {
        this.pages = pages;
    }

    @GetMapping
    public ResponseEntity<PageView> page(@PathVariable UUID itemId) {
        return noStore(pages.page(itemId));
    }

    @PutMapping
    public PageView save(@PathVariable UUID itemId, @Valid @RequestBody SavePage b) {
        return pages.save(itemId, b.doc(), b.html(), b.baseVersion());
    }

    @PutMapping("/draft")
    public DraftSaved saveDraft(@PathVariable UUID itemId, @Valid @RequestBody SaveDraft b) {
        return pages.saveDraft(itemId, b.doc(), b.baseVersion());
    }

    @DeleteMapping("/draft")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void discardDraft(@PathVariable UUID itemId) {
        pages.discardDraft(itemId);
    }

    @GetMapping("/render")
    public ResponseEntity<RenderedPage> render(@PathVariable UUID itemId) {
        return noStore(pages.render(itemId));
    }

    static <T> ResponseEntity<T> noStore(T body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }
}
```

- [ ] **Step 6: Ejecutar y ver que pasa**

Run: `cd backend && ./mvnw -q test -Dtest='MaterialPagesFlowTest,PageSanitizerTest,PageDocPolicyTest,ModularityTest'`
Expected: PASS (7 tests en `MaterialPagesFlowTest`).

- [ ] **Step 7: Commit**

```bash
git add backend/src/main/java/cloud/aulasvirtuales/lms/material \
  backend/src/test/java/cloud/aulasvirtuales/lms/material/internal/MaterialPagesFlowTest.java
git commit -m "feat(backend): guardado versionado de páginas con HTML sanitizado, borradores por usuario y vista del estudiante

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 7: Imágenes y archivos de la página

**Files:**
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/material/internal/PageService.java` (`attachAsset`, `assetUrl`)
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/material/internal/web/MaterialRequests.java` (`AttachPageAsset`)
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/material/internal/web/PageController.java` (dos endpoints)
- Create: `backend/src/test/java/cloud/aulasvirtuales/lms/material/internal/MaterialPageAssetsFlowTest.java`

**Interfaces:**
- Consumes: ticket de la Fase 1 (`POST /courses/{id}/material/uploads`); `Assets.find/complete/delete/downloadUrl`; `QuotaService.checkAfterUpload`; `CourseItemRepository.existsByAssetId`; `PageAssetStore` (Task 5).
- Produces: `PageService.attachAsset(UUID itemId, UUID assetId) → PageAssetView` (sin transacción durante el HEAD; recomprueba la cuota y borra el objeto si se supera), `PageService.assetUrl(UUID itemId, UUID assetId, boolean inline) → String`; `MaterialRequests.AttachPageAsset(UUID assetId)`; REST `POST /api/tenant/items/{itemId}/page/assets` → 201 `PageAssetView`, `GET /api/tenant/items/{itemId}/page/assets/{assetId}/file?disposition=` → `{url}` (`no-store`).

- [ ] **Step 1: Escribir el test que falla**

```java
package cloud.aulasvirtuales.lms.material.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.support.TenantApi;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import tools.jackson.databind.json.JsonMapper;

@Import(MaterialFlowSupport.MemoryStorage.class)
class MaterialPageAssetsFlowTest extends MaterialFlowSupport {

    static final JsonMapper JSON = JsonMapper.builder().build();

    String page(String sectionId) {
        var r = api.post(teacher, "/api/tenant/sections/" + sectionId + "/items", "{\"kind\":\"PAGE\",\"title\":\"Página\"}");
        assertThat(r).hasStatus(201);
        return TenantApi.json(r, "$.id");
    }

    String uploaded(String token, String name, String type, int size) {
        String id = ticket(token, name, type, size);
        storage.put(key(id), type, new byte[size]);
        return id;
    }

    MvcTestResult attach(String token, String pageId, String assetId) {
        return api.post(token, "/api/tenant/items/" + pageId + "/page/assets", "{\"assetId\":\"%s\"}".formatted(assetId));
    }

    MvcTestResult save(String pageId, String html, int base) {
        return api.put(teacher, "/api/tenant/items/" + pageId + "/page",
                JSON.writeValueAsString(Map.of("doc", JSON.readTree(PageService.EMPTY_DOC), "html", html, "baseVersion", base)));
    }

    long used() {
        return ((Number) TenantApi.json(api.get(teacher, "/api/tenant/courses/" + courseId + "/material/quota"), "$.fileBytesUsed")).longValue();
    }

    void age(String assetId) {
        tenantSql(jdbc -> jdbc.update("UPDATE course_page_asset SET created_at = now() - interval '2 hours' WHERE asset_id = ?::uuid", assetId));
    }

    @Test
    void pageImagesCountInTheQuotaAndAreServedSigned() {
        String s = section("Unidad 1");
        String p = page(s);
        String a = uploaded(teacher, "foto.png", "image/png", 4);
        assertThat(attach(teacher, p, a)).hasStatus(201).bodyJson().extractingPath("$.url").asString()
                .startsWith("memory://get/" + key(a)).contains("inline");
        assertThat(used()).isEqualTo(4);
        assertThat(save(p, "<p><img data-asset-id=\"" + a + "\" alt=\"Foto\"></p>", 0)).hasStatusOk()
                .bodyJson().extractingPath("$.html").asString().contains("data-asset-id=\"" + a + "\"");
        publishSection(s);
        publishItem(p);
        var render = api.get(student, "/api/tenant/items/" + p + "/page/render");
        assertThat(render).hasStatusOk().bodyJson().extractingPath("$.assets[0].assetId").isEqualTo(a);
        assertThat(render).bodyJson().extractingPath("$.assets[0].url").asString().startsWith("memory://get/");
    }

    @Test
    void unusedFilesAreCollectedAfterAGracePeriodUnlessADraftStillUsesThem() {
        String s = section("Unidad 1");
        String p = page(s);
        String a = uploaded(teacher, "a.png", "image/png", 4);
        String b = uploaded(teacher, "b.png", "image/png", 4);
        assertThat(attach(teacher, p, a)).hasStatus(201);
        assertThat(attach(teacher, p, b)).hasStatus(201);
        assertThat(save(p, "<p>sin imágenes</p>", 0)).hasStatusOk();       // recién subidas: no se recogen
        assertThat(storage.exists(key(a))).isTrue();
        age(a);
        age(b);
        String draftDoc = "{\"type\":\"doc\",\"content\":[{\"type\":\"paragraph\",\"content\":[{\"type\":\"image\",\"attrs\":{\"assetId\":\"" + b + "\",\"alt\":\"\"}}]}]}";
        assertThat(api.put(admin, "/api/tenant/items/" + p + "/page/draft",
                JSON.writeValueAsString(Map.of("doc", JSON.readTree(draftDoc), "baseVersion", 1)))).hasStatusOk();
        assertThat(save(p, "<p>sigue sin imágenes</p>", 1)).hasStatusOk();
        assertThat(storage.exists(key(a))).isFalse();                       // nadie la usa
        assertThat(storage.exists(key(b))).isTrue();                        // el borrador de otra persona la usa
        assertThat(used()).isEqualTo(4);
    }

    @Test
    void deletingThePageRemovesItsFiles() {
        String s = section("Unidad 1");
        String p = page(s);
        String a = uploaded(teacher, "guia.pdf", "application/pdf", 4);
        assertThat(attach(teacher, p, a)).hasStatus(201).bodyJson().extractingPath("$.url").isNull();
        assertThat(api.delete(teacher, "/api/tenant/items/" + p)).hasStatus(204);
        assertThat(storage.exists(key(a))).isFalse();
        assertThat(used()).isZero();
    }

    @Test
    void foreignOrReusedFilesAreRejected() {
        String s = section("Unidad 1");
        String p = page(s);
        String q = page(s);
        assertThat(attach(teacher, p, uploaded(admin, "x.png", "image/png", 4))).hasStatus(403);
        String a = uploaded(teacher, "a.png", "image/png", 4);
        assertThat(attach(teacher, p, a)).hasStatus(201);
        assertThat(attach(teacher, q, a)).hasStatus(409);
        String fileItemAsset = uploaded(teacher, "f.pdf", "application/pdf", 4);
        assertThat(createFile(teacher, s, fileItemAsset, "F")).hasStatus(201);
        assertThat(attach(teacher, p, fileItemAsset)).hasStatus(409);
        assertThat(attach(student, p, uploaded(teacher, "c.png", "image/png", 4))).hasStatus(403);
    }

    @Test
    void quotaIsRecheckedForPageFiles() {
        setQuota(10L, null);
        String s = section("Unidad 1");
        String p = page(s);
        String a = uploaded(teacher, "a.png", "image/png", 6);
        String b = uploaded(teacher, "b.png", "image/png", 6);              // los dos tickets se aceptaron con uso 0
        assertThat(attach(teacher, p, a)).hasStatus(201);
        var r = attach(teacher, p, b);
        assertThat(r).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("QUOTA_EXCEEDED");
        assertThat(storage.exists(key(b))).isFalse();
        assertThat(used()).isEqualTo(6);
    }

    @Test
    void studentsDownloadPageFilesOnlyWhenThePageIsLive() {
        String s = section("Unidad 1");
        String p = page(s);
        String a = uploaded(teacher, "guia.pdf", "application/pdf", 4);
        assertThat(attach(teacher, p, a)).hasStatus(201);
        String uri = "/api/tenant/items/" + p + "/page/assets/" + a + "/file?disposition=attachment";
        assertThat(api.get(student, uri)).hasStatus(404);
        publishSection(s);
        publishItem(p);
        assertThat(api.get(student, uri)).hasStatusOk().bodyJson().extractingPath("$.url").asString().contains("attachment");
        assertThat(api.get(student, "/api/tenant/items/" + p + "/page/assets/" + UUID.randomUUID() + "/file")).hasStatus(404);
    }
}
```

- [ ] **Step 2: Ejecutarlo y ver que falla**

Run: `cd backend && ./mvnw -q test -Dtest=MaterialPageAssetsFlowTest`
Expected: FAIL — `POST …/page/assets` responde 404/405.

- [ ] **Step 3: Implementación mínima**

`MaterialRequests.java`:

```java
    public record AttachPageAsset(@NotNull UUID assetId) { }
```

`PageService.java` (imports `cloud.aulasvirtuales.lms.storage.AssetPurpose`, `org.springframework.transaction.annotation.Propagation`), antes de «ayudantes»:

```java
    /**
     * Asocia a la página un archivo ya subido a R2 con un ticket del material: comprueba permiso y propiedad, completa (HEAD fuera
     * de transacción), recomprueba la cuota con el archivo ya READY y lo registra. Si la cuota se superó, borra el archivo (409).
     */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public PageAssetView attachAsset(UUID itemId, UUID assetId) {
        UUID me = MaterialService.userId();
        tx.executeWithoutResult(st -> {
            editablePage(itemId);
            AssetView a = assets.find(assetId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
            if (!AssetPurpose.COURSE_MATERIAL.name().equals(a.purpose()) || !me.equals(a.ownerUserId())) {
                throw new DomainException(ErrorCode.FORBIDDEN);
            }
            if (items.existsByAssetId(assetId) || pageAssets.exists(assetId)) throw new DomainException(ErrorCode.CONFLICT);
        });
        AssetView ready = assets.complete(assetId);
        try {
            return tx.execute(st -> {
                CourseItem i = editablePage(itemId);
                material.lockCourse(i.getCourseId());
                quotas.checkAfterUpload();
                pageAssets.attach(itemId, assetId);
                String url = INLINE_IMAGES.contains(ready.contentType()) ? assets.downloadUrl(assetId, true) : null;
                return new PageAssetView(assetId, ready.originalFilename(), ready.contentType(), ready.sizeBytes(), url);
            });
        } catch (DomainException e) {
            if (e.code() == ErrorCode.QUOTA_EXCEEDED) tx.executeWithoutResult(st -> assets.delete(assetId));
            throw e;
        }
    }

    /** URL firmada de un adjunto de la página, con las mismas reglas de visibilidad que render(). */
    @Transactional(readOnly = true)
    public String assetUrl(UUID itemId, UUID assetId, boolean inline) {
        visiblePage(itemId);
        if (!pageAssets.assetsOf(itemId).contains(assetId)) throw new DomainException(ErrorCode.NOT_FOUND);
        return assets.downloadUrl(assetId, inline);
    }
```

`PageController.java` (imports `cloud.aulasvirtuales.lms.material.internal.PageService.PageAssetView`, `cloud.aulasvirtuales.lms.material.internal.web.MaterialRequests.AttachPageAsset`, `java.util.Map`):

```java
    @PostMapping("/assets")
    @ResponseStatus(HttpStatus.CREATED)
    public PageAssetView attach(@PathVariable UUID itemId, @Valid @RequestBody AttachPageAsset b) {
        return pages.attachAsset(itemId, b.assetId());
    }

    /** {@code disposition=inline} solo se respeta para tipos seguros (Assets.downloadUrl). */
    @GetMapping("/assets/{assetId}/file")
    public ResponseEntity<Map<String, String>> file(@PathVariable UUID itemId, @PathVariable UUID assetId,
                                                    @RequestParam(defaultValue = "attachment") String disposition) {
        return noStore(Map.of("url", pages.assetUrl(itemId, assetId, "inline".equals(disposition))));
    }
```

- [ ] **Step 4: Ejecutar y ver que pasa**

Run: `cd backend && ./mvnw -q test -Dtest='MaterialPageAssetsFlowTest,MaterialPagesFlowTest,MaterialFilesFlowTest'`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add backend/src/main/java/cloud/aulasvirtuales/lms/material \
  backend/src/test/java/cloud/aulasvirtuales/lms/material/internal/MaterialPageAssetsFlowTest.java
git commit -m "feat(backend): imágenes y archivos de página con cuota recomprobada, descarga firmada y recogida de los sin uso

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 8: Caducidad de los borradores en la tarea periódica

**Files:**
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/material/internal/PageService.java` (`purgeStaleDrafts`)
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/material/internal/MaterialJobs.java` (constructor y `purgeDrafts`)
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/material/internal/MaterialScheduler.java` (`run`)
- Modify: `backend/src/main/resources/application.yml` (`app.material.draft-ttl`)
- Create: `backend/src/test/java/cloud/aulasvirtuales/lms/material/internal/MaterialDraftPurgeTest.java`

**Interfaces:**
- Consumes: `PageDrafts.deleteOlderThan` (Task 5); `TenantContext.runAs`; patrón de bloqueo asesor de `MaterialJobs.publishDue` (Plan 1, Task 11).
- Produces: `PageService.purgeStaleDrafts(Instant cutoff) → int`; `MaterialJobs.purgeDrafts() → int` (`@Transactional`, bloqueo `material-drafts:<tenant>`); propiedad `app.material.draft-ttl` (env `MATERIAL_DRAFT_TTL`, defecto `P4D`).

- [ ] **Step 1: Escribir el test que falla**

```java
package cloud.aulasvirtuales.lms.material.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import tools.jackson.databind.json.JsonMapper;

@Import(MaterialFlowSupport.MemoryStorage.class)
class MaterialDraftPurgeTest extends MaterialFlowSupport {

    static final JsonMapper JSON = JsonMapper.builder().build();

    @Autowired MaterialJobs jobs;

    String pageWithDraft(String sectionId, String title) {
        String p = TenantApi.json(api.post(teacher, "/api/tenant/sections/" + sectionId + "/items",
                "{\"kind\":\"PAGE\",\"title\":\"%s\"}".formatted(title)), "$.id");
        assertThat(api.put(teacher, "/api/tenant/items/" + p + "/page/draft",
                JSON.writeValueAsString(Map.of("doc", JSON.readTree(PageService.EMPTY_DOC), "baseVersion", 0)))).hasStatusOk();
        return p;
    }

    @Test
    void staleDraftsArePurgedAndFreshOnesStay() {
        String s = section("Unidad 1");
        String old = pageWithDraft(s, "Vieja");
        String fresh = pageWithDraft(s, "Reciente");
        tenantSql(jdbc -> jdbc.update("UPDATE course_page_draft SET updated_at = now() - interval '5 days' WHERE item_id = ?::uuid", old));
        assertThat(TenantContext.runAs(t.tenantId(), () -> jobs.purgeDrafts())).isEqualTo(1);
        assertThat(api.get(teacher, "/api/tenant/items/" + old + "/page")).bodyJson().extractingPath("$.draft").isNull();
        assertThat(api.get(teacher, "/api/tenant/items/" + fresh + "/page")).bodyJson().extractingPath("$.draft").isNotNull();
        assertThat(TenantContext.runAs(fixtures.provision("mat4").tenantId(), () -> jobs.purgeDrafts())).isZero();
    }
}
```

- [ ] **Step 2: Ejecutarlo y ver que falla**

Run: `cd backend && ./mvnw -q test -Dtest=MaterialDraftPurgeTest`
Expected: FAIL de compilación — `cannot find symbol: method purgeDrafts()`.

- [ ] **Step 3: Implementación mínima**

`PageService.java`, antes de «ayudantes»:

```java
    /** Tarea periódica: borradores sin tocar desde antes de {@code cutoff} (RLS: solo la institución actual). */
    public int purgeStaleDrafts(Instant cutoff) {
        return drafts.deleteOlderThan(cutoff);
    }
```

`MaterialJobs.java`: imports `java.time.Duration`, `org.springframework.beans.factory.annotation.Value`; campos `private final PageService pages;` y `private final Duration draftTtl;`; el constructor pasa a (conserva lo que haya añadido la Fase 2):

```java
    MaterialJobs(MaterialService material, PageService pages, JdbcTemplate jdbc, @Value("${app.material.draft-ttl:P4D}") Duration draftTtl) {
        this.material = material;
        this.pages = pages;
        this.jdbc = jdbc;
        this.draftTtl = draftTtl;
    }
```

y el método nuevo:

```java
    /** Borra los borradores de autoguardado sin tocar desde hace más de app.material.draft-ttl (como tiny_autosave: 4 días). */
    @Transactional
    public int purgeDrafts() {
        Boolean locked = jdbc.queryForObject(
                "SELECT pg_try_advisory_xact_lock(hashtextextended('material-drafts:' || coalesce(current_setting('app.tenant_id', true), ''), 0))",
                Boolean.class);
        if (!Boolean.TRUE.equals(locked)) return 0;
        return pages.purgeStaleDrafts(Instant.now().minus(draftTtl));
    }
```

`MaterialScheduler.run()`: dentro del `try`, tras `TenantContext.runAs(tenantId, () -> jobs.publishDue());`, añade:

```java
                TenantContext.runAs(tenantId, () -> jobs.purgeDrafts());
```

`application.yml`, dentro de `app.material` (tras `publish-delay`):

```yaml
    # Borradores de autoguardado de las páginas: se borran si nadie los toca en este plazo (ISO-8601).
    draft-ttl: ${MATERIAL_DRAFT_TTL:P4D}
```

- [ ] **Step 4: Ejecutar y ver que pasa**

Run: `cd backend && ./mvnw -q test -Dtest='MaterialDraftPurgeTest,MaterialSchedulerTest'`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add backend/src/main/java/cloud/aulasvirtuales/lms/material backend/src/main/resources/application.yml \
  backend/src/test/java/cloud/aulasvirtuales/lms/material/internal/MaterialDraftPurgeTest.java
git commit -m "feat(backend): los borradores de páginas caducan a los 4 días en la tarea periódica

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 9: Acciones en bloque atómicas

**Files:**
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/material/internal/BulkAction.java`
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/material/internal/MaterialViews.java` (record `BulkResult`)
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/material/internal/MaterialService.java` (bloque «acciones en bloque»)
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/material/internal/web/MaterialRequests.java` (`Bulk`)
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/material/internal/web/MaterialController.java` (endpoint)
- Create: `backend/src/test/java/cloud/aulasvirtuales/lms/material/internal/MaterialBulkFlowTest.java`

**Interfaces:**
- Consumes: `MaterialService.lockCourse/removeItem/applyItemPositions`, `MaterialAccess.requireEdit`, `CourseItem.publish/unpublish/moveTo`, `ItemPublished`.
- Produces: `enum BulkAction { PUBLISH, UNPUBLISH, MOVE, DELETE }`; `MaterialViews.BulkResult(BulkAction action, int affected)`; `MaterialService.bulk(UUID courseId, BulkAction action, List<UUID> itemIds, UUID targetSectionId) → BulkResult`; `MaterialRequests.Bulk(BulkAction action, List<UUID> itemIds, UUID targetSectionId)` (`@NotEmpty @Size(max = 500)`); REST `POST /api/tenant/courses/{courseId}/material/bulk`.

- [ ] **Step 1: Escribir el test que falla**

```java
package cloud.aulasvirtuales.lms.material.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.material.ItemPublished;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

@Import(MaterialFlowSupport.MemoryStorage.class)
@RecordApplicationEvents
class MaterialBulkFlowTest extends MaterialFlowSupport {

    @Autowired ApplicationEvents events;

    MvcTestResult bulk(String token, String action, List<String> ids, String target) {
        String list = ids.stream().map(id -> "\"" + id + "\"").collect(Collectors.joining(","));
        return api.post(token, "/api/tenant/courses/" + courseId + "/material/bulk",
                "{\"action\":\"%s\",\"itemIds\":[%s],\"targetSectionId\":%s}".formatted(action, list, target == null ? "null" : "\"" + target + "\""));
    }

    List<Object> statuses(String sectionId) {
        return TenantApi.json(getMaterial(teacher, false), "$.sections[?(@.id=='" + sectionId + "')].items[*].status");
    }

    List<Object> positions(String sectionId) {
        return TenantApi.json(getMaterial(teacher, false), "$.sections[?(@.id=='" + sectionId + "')].items[*].position");
    }

    @Test
    void publishesAndHidesSeveralItemsAtOnce() {
        String s = section("A");
        String a = link(s, "Uno", "https://example.org/1");
        String b = link(s, "Dos", "https://example.org/2");
        link(s, "Tres", "https://example.org/3");
        assertThat(bulk(teacher, "PUBLISH", List.of(a, b), null)).hasStatusOk().bodyJson().extractingPath("$.affected").isEqualTo(2);
        assertThat(statuses(s)).containsExactly("PUBLISHED", "PUBLISHED", "DRAFT");
        assertThat(events.stream(ItemPublished.class).count()).isEqualTo(2);
        assertThat(bulk(teacher, "PUBLISH", List.of(a), null)).hasStatusOk();
        assertThat(events.stream(ItemPublished.class).count()).isEqualTo(2);           // ya estaba publicado: sin evento nuevo
        assertThat(bulk(teacher, "UNPUBLISH", List.of(a, b), null)).hasStatusOk().bodyJson().extractingPath("$.action").isEqualTo("UNPUBLISH");
        assertThat(statuses(s)).containsExactly("DRAFT", "DRAFT", "DRAFT");
    }

    @Test
    void movesSeveralItemsToAnotherSectionKeepingDensePositions() {
        String s1 = section("A");
        String s2 = section("B");
        String a = link(s1, "Uno", "https://example.org/1");
        link(s1, "Dos", "https://example.org/2");
        String c = link(s1, "Tres", "https://example.org/3");
        link(s2, "Cuatro", "https://example.org/4");
        assertThat(bulk(teacher, "MOVE", List.of(c, a), s2)).hasStatusOk();
        assertThat(itemTitles(teacher, s1)).containsExactly("Dos");
        assertThat(itemTitles(teacher, s2)).containsExactly("Cuatro", "Tres", "Uno");
        assertThat(positions(s1)).containsExactly(0);
        assertThat(positions(s2)).containsExactly(0, 1, 2);
        assertThat(bulk(teacher, "MOVE", List.of(a), null)).hasStatus(422);
    }

    @Test
    void deletesSeveralItemsAndTheirFiles() {
        String s = section("A");
        String f1 = uploadFile(s, "uno.pdf", "application/pdf", new byte[]{1, 2, 3, 4});
        link(s, "Queda", "https://example.org");
        String f2 = uploadFile(s, "dos.pdf", "application/pdf", new byte[]{1, 2, 3, 4});
        List<Object> assets = TenantApi.json(getMaterial(teacher, false), "$.sections[0].items[*].file.assetId");
        assertThat(assets).hasSize(2);
        assertThat(bulk(teacher, "DELETE", List.of(f1, f2), null)).hasStatusOk().bodyJson().extractingPath("$.affected").isEqualTo(2);
        assertThat(itemTitles(teacher, s)).containsExactly("Queda");
        assertThat(positions(s)).containsExactly(0);
        for (Object asset : assets) assertThat(storage.exists(key(asset.toString()))).isFalse();
    }

    @Test
    void isAllOrNothing() {
        String s = section("A");
        String a = link(s, "Uno", "https://example.org/1");
        String otherCourse = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"OTRO\",\"fullName\":\"Otro\"}"), "$.id");
        String otherSection = TenantApi.json(api.post(admin, "/api/tenant/courses/" + otherCourse + "/sections", "{\"title\":\"Ajena\"}"), "$.id");
        String foreign = TenantApi.json(api.post(admin, "/api/tenant/sections/" + otherSection + "/items",
                "{\"kind\":\"LINK\",\"url\":\"https://example.org/x\"}"), "$.id");
        assertThat(bulk(teacher, "PUBLISH", List.of(a, foreign), null)).hasStatus(404);
        assertThat(bulk(teacher, "PUBLISH", List.of(a, UUID.randomUUID().toString()), null)).hasStatus(404);
        assertThat(bulk(teacher, "DELETE", List.of(a, foreign), null)).hasStatus(404);
        assertThat(bulk(teacher, "MOVE", List.of(a), otherSection)).hasStatus(404);
        assertThat(statuses(s)).containsExactly("DRAFT");
        assertThat(itemTitles(teacher, s)).containsExactly("Uno");

        TestFixtures.ProvisionedTenant other = fixtures.provision("mat5");
        TenantApi otherApi = new TenantApi(mvc, other.host());
        String otherAdmin = otherApi.login(other.adminEmail(), other.adminPassword());
        assertThat(otherApi.post(otherAdmin, "/api/tenant/courses/" + courseId + "/material/bulk",
                "{\"action\":\"DELETE\",\"itemIds\":[\"%s\"]}".formatted(a))).hasStatus(404);
        assertThat(itemTitles(teacher, s)).containsExactly("Uno");
    }

    @Test
    void onlyEditorsAndAtMostFiveHundredItems() {
        String s = section("A");
        String a = link(s, "Uno", "https://example.org/1");
        assertThat(bulk(student, "PUBLISH", List.of(a), null)).hasStatus(403);
        List<String> many = IntStream.range(0, 501).mapToObj(i -> UUID.randomUUID().toString()).toList();
        assertThat(bulk(teacher, "PUBLISH", many, null)).hasStatus(422);
        assertThat(bulk(teacher, "PUBLISH", List.of(), null)).hasStatus(422);
    }
}
```

- [ ] **Step 2: Ejecutarlo y ver que falla**

Run: `cd backend && ./mvnw -q test -Dtest=MaterialBulkFlowTest`
Expected: FAIL — `POST …/material/bulk` responde 404 (no hay endpoint).

- [ ] **Step 3: Implementación mínima**

`material/internal/BulkAction.java`:

```java
package cloud.aulasvirtuales.lms.material.internal;

/** Acciones en bloque sobre ítems del material (spec §6). UNPUBLISH es «Ocultar»: pasa a borrador. */
public enum BulkAction { PUBLISH, UNPUBLISH, MOVE, DELETE }
```

`MaterialViews.java`, junto a los demás records:

```java
    public record BulkResult(BulkAction action, int affected) { }
```

`MaterialRequests.java` (imports `cloud.aulasvirtuales.lms.material.internal.BulkAction`, `jakarta.validation.constraints.NotEmpty`, `java.util.List`):

```java
    /** Acción en bloque: todo o nada. {@code targetSectionId} solo para MOVE. */
    public record Bulk(@NotNull BulkAction action, @NotEmpty @Size(max = 500) List<@NotNull UUID> itemIds, UUID targetSectionId) { }
```

`MaterialService.java` (imports `cloud.aulasvirtuales.lms.material.internal.MaterialViews.BulkResult`, `java.util.LinkedHashSet`, `java.util.Map`, `java.util.Set`, `java.util.function.Function`, `java.util.stream.Collectors`), bloque antes de «ayudantes»:

```java
    // ------------------------------------------------------------------ acciones en bloque (todo o nada)

    /**
     * Publica, oculta (borrador), mueve o borra varios ítems del curso en UNA transacción y con el bloqueo del curso. Si un id no
     * existe, es de otro curso u otra institución (RLS), o la sección destino no es del curso: 404 y no cambia nada.
     */
    public BulkResult bulk(UUID courseId, BulkAction action, List<UUID> itemIds, UUID targetSectionId) {
        access.requireEdit(courseId);
        lockCourse(courseId);
        List<UUID> ids = itemIds.stream().distinct().toList();
        Map<UUID, CourseItem> found = items.findAllById(ids).stream().collect(Collectors.toMap(CourseItem::getId, Function.identity()));
        if (found.size() != ids.size() || found.values().stream().anyMatch(i -> !i.getCourseId().equals(courseId))) {
            throw new DomainException(ErrorCode.NOT_FOUND);
        }
        List<CourseItem> selected = ids.stream().map(found::get).toList();
        Instant now = Instant.now();
        switch (action) {
            case PUBLISH -> {
                for (CourseItem i : selected) {
                    if (i.getStatus() == PublicationStatus.PUBLISHED) continue;
                    i.publish(now);
                    events.publishEvent(new ItemPublished(i.getCourseId(), i.getSectionId(), i.getId()));
                }
            }
            case UNPUBLISH -> selected.forEach(CourseItem::unpublish);
            case MOVE -> moveAll(courseId, selected, targetSectionId);
            case DELETE -> deleteAll(selected);
        }
        return new BulkResult(action, selected.size());
    }

    private void moveAll(UUID courseId, List<CourseItem> moving, UUID targetSectionId) {
        if (targetSectionId == null) throw new DomainException(ErrorCode.VALIDATION);
        CourseSection target = sections.findById(targetSectionId).filter(x -> x.getCourseId().equals(courseId))
                .orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        Set<UUID> movingIds = moving.stream().map(CourseItem::getId).collect(Collectors.toSet());
        Set<UUID> origins = new LinkedHashSet<>();
        for (CourseItem i : moving) origins.add(i.getSectionId());
        origins.remove(target.getId());
        for (UUID origin : origins) {
            List<CourseItem> rest = new ArrayList<>(items.findBySectionIdOrderByPositionAsc(origin));
            rest.removeIf(x -> movingIds.contains(x.getId()));
            applyItemPositions(rest);
        }
        List<CourseItem> dest = new ArrayList<>(items.findBySectionIdOrderByPositionAsc(target.getId()));
        dest.removeIf(x -> movingIds.contains(x.getId()));
        for (CourseItem i : moving) {
            i.moveTo(target.getId());
            dest.add(i);
        }
        applyItemPositions(dest);
    }

    private void deleteAll(List<CourseItem> doomed) {
        Set<UUID> touched = new LinkedHashSet<>();
        for (CourseItem i : doomed) {
            touched.add(i.getSectionId());
            removeItem(i);
        }
        for (UUID sectionId : touched) applyItemPositions(items.findBySectionIdOrderByPositionAsc(sectionId));
    }
```

`MaterialController.java` (imports `cloud.aulasvirtuales.lms.material.internal.MaterialViews.BulkResult`, `…MaterialRequests.Bulk`):

```java
    @PostMapping("/courses/{courseId}/material/bulk")
    public BulkResult bulk(@PathVariable UUID courseId, @Valid @RequestBody Bulk b) {
        return material.bulk(courseId, b.action(), b.itemIds(), b.targetSectionId());
    }
```

- [ ] **Step 4: Ejecutar y ver que pasa**

Run: `cd backend && ./mvnw -q test -Dtest='MaterialBulkFlowTest,MaterialItemsFlowTest,MaterialSectionsFlowTest'`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add backend/src/main/java/cloud/aulasvirtuales/lms/material \
  backend/src/test/java/cloud/aulasvirtuales/lms/material/internal/MaterialBulkFlowTest.java
git commit -m "feat(backend): acciones en bloque atómicas (publicar, ocultar, mover, eliminar) sobre el material

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 10: Respaldo de páginas y compuerta del backend

**Files:**
- Create: `backend/src/test/java/cloud/aulasvirtuales/lms/material/internal/MaterialPageBackupTest.java`
- (Sin cambios de producción salvo que el test destape un fallo: las tablas entraron al contributor en la Task 1.)

**Interfaces:**
- Consumes: `POST /api/tenant/backups`, `POST /api/tenant/backups/{id}/restore` (V9); `MaterialFlowSupport`; endpoints de páginas (Tasks 5-7).
- Produces: garantía probada de que el respaldo con archivos restaura páginas, sus adjuntos (fila y objeto) y sus borradores.

- [ ] **Step 1: Escribir el test**

```java
package cloud.aulasvirtuales.lms.material.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.support.TenantApi;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Import;
import tools.jackson.databind.json.JsonMapper;

@Import(MaterialFlowSupport.MemoryStorage.class)
class MaterialPageBackupTest extends MaterialFlowSupport {

    static final JsonMapper JSON = JsonMapper.builder().build();

    @Test
    void restoringABackupBringsBackPagesTheirFilesAndDrafts() {
        String s = section("Unidad 1");
        String p = TenantApi.json(api.post(teacher, "/api/tenant/sections/" + s + "/items", "{\"kind\":\"PAGE\",\"title\":\"Bienvenida\"}"), "$.id");
        String a = ticket(teacher, "foto.png", "image/png", 4);
        storage.put(key(a), "image/png", new byte[]{1, 2, 3, 4});
        assertThat(api.post(teacher, "/api/tenant/items/" + p + "/page/assets", "{\"assetId\":\"%s\"}".formatted(a))).hasStatus(201);
        String html = "<p><img data-asset-id=\"" + a + "\" alt=\"Foto\"></p>";
        assertThat(api.put(teacher, "/api/tenant/items/" + p + "/page",
                JSON.writeValueAsString(Map.of("doc", JSON.readTree(PageService.EMPTY_DOC), "html", html, "baseVersion", 0)))).hasStatusOk();
        assertThat(api.put(teacher, "/api/tenant/items/" + p + "/page/draft",
                JSON.writeValueAsString(Map.of("doc", JSON.readTree(PageService.EMPTY_DOC), "baseVersion", 1)))).hasStatusOk();

        var job = api.post(admin, "/api/tenant/backups", "{\"includeFiles\":true}");
        assertThat(job).hasStatus(202).bodyJson().extractingPath("$.status").isEqualTo("COMPLETED");
        String backupId = TenantApi.json(job, "$.id");
        var detail = api.get(admin, "/api/tenant/backups/" + backupId);
        assertThat(detail).bodyJson().extractingPath("$.stats.course_page_asset").isEqualTo(1);
        assertThat(detail).bodyJson().extractingPath("$.stats.course_page_draft").isEqualTo(1);

        assertThat(api.delete(teacher, "/api/tenant/sections/" + s)).hasStatus(204);      // borra la página y su imagen de R2
        assertThat(storage.exists(key(a))).isFalse();

        assertThat(api.post(admin, "/api/tenant/backups/" + backupId + "/restore", "{\"confirm\":\"%s\"}".formatted(t.slug()))).hasStatus(202);
        String teacherAgain = api.login("profe", "ClaveUser123");
        var page = api.get(teacherAgain, "/api/tenant/items/" + p + "/page");
        assertThat(page).hasStatusOk().bodyJson().extractingPath("$.version").isEqualTo(1);
        assertThat(page).bodyJson().extractingPath("$.html").asString().contains(a);
        assertThat(page).bodyJson().extractingPath("$.draft.baseVersion").isEqualTo(1);
        assertThat(storage.exists(key(a))).isTrue();
    }
}
```

- [ ] **Step 2: Ejecutarlo**

Run: `cd backend && ./mvnw -q test -Dtest=MaterialPageBackupTest`
Expected: PASS a la primera. Si falla por orden de inserción, revisa que `course_page_asset` y `course_page_draft` vayan **después** de `course_item` en `MaterialBackupContributor` (Task 1) y que el contributor de `asset` tenga un orden menor que 70.

- [ ] **Step 3: Compuerta del backend completo**

Run: `cd backend && ./mvnw -q verify`
Expected: BUILD SUCCESS (incluidos `ModularityTest`, `RlsInvariantTest`, `BackupFlowTest`, `MessageBundlesTest` y todos los tests de las Fases 1 y 2).

- [ ] **Step 4: Commit**

```bash
git add backend/src/test/java/cloud/aulasvirtuales/lms/material/internal/MaterialPageBackupTest.java
git commit -m "test: el respaldo restaura páginas, sus imágenes y sus borradores

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 11: Frontend — tipos, API de páginas, acciones en bloque, errores e i18n

**Files:**
- Modify: `frontend/src/lib/api/types.ts` (bloque nuevo tras los tipos del material)
- Create: `frontend/src/lib/material/page-api.ts`, `frontend/src/lib/material/page-api.test.ts`
- Modify: `frontend/src/lib/material/hooks.ts` (`createPage`, `bulk`), `frontend/src/lib/material/hooks.test.tsx` (test nuevo)
- Modify: `frontend/src/lib/material/errors.ts` (tres casos), `frontend/src/lib/material/errors.test.ts` (test nuevo)
- Modify: `frontend/messages/es.json`, `frontend/messages/en.json` (claves nuevas en `material`; espacios `uploads`, `pageEditor`, `shortcuts`)

**Interfaces:**
- Consumes: `api` (`lib/api/client`), `UploadTicket`, `PublicationStatus` (types); `putWithProgress` (`lib/material/upload`); `contentTypeOf` (`lib/material/files`); `formatBytes`.
- Produces:
  - Tipos `BulkAction`, `BulkResultDto`, `PageDocJson`, `PageAssetDto`, `PageDraftDto`, `PageDto`, `RenderedPageDto`, `DraftSavedDto`.
  - `page-api.ts`: `pageKey(itemId)`, `renderedPageKey(itemId)`, `usePage(itemId)` (sin refrescos automáticos), `useRenderedPage(itemId)`, `savePage(itemId, {doc, html, baseVersion})`, `saveDraft(itemId, {doc, baseVersion})`, `discardDraft(itemId)`, `pageAssetUrl(itemId, assetId, disposition)`, `uploadPageAsset({courseId, itemId, file, onProgress?, signal?})`.
  - `useMaterialActions(courseId)` añade `createPage(sectionId, title) → Promise<MaterialItemDto>` y `bulk(action, itemIds, targetSectionId?) → Promise<BulkResultDto>`.
  - `materialErrorMessage` traduce `PAGE_CONFLICT` (`pageConflict`), `PAGE_TOO_LARGE` (`pageTooLarge`, `{max}`), `MEDIA_NOT_CONFIGURED` (`mediaNotConfigured`).

- [ ] **Step 1: Escribir los tests que fallan**

`page-api.test.ts`:

```ts
import { saveDraft, savePage, uploadPageAsset } from './page-api';

class FakeXhr {
  upload: { onprogress: ((e: { lengthComputable: boolean; loaded: number; total: number }) => void) | null } = { onprogress: null };
  onload: (() => void) | null = null;
  onerror: (() => void) | null = null;
  onabort: (() => void) | null = null;
  status = 0;
  open() {}
  setRequestHeader() {}
  send() { queueMicrotask(() => { this.upload.onprogress?.({ lengthComputable: true, loaded: 1, total: 2 }); this.status = 200; this.onload?.(); }); }
  abort() { this.onabort?.(); }
}

type Call = { url: string; method: string; body?: unknown };

describe('page api', () => {
  beforeEach(() => { vi.restoreAllMocks(); vi.stubGlobal('XMLHttpRequest', FakeXhr); });
  afterEach(() => vi.unstubAllGlobals());

  it('uploads a page image: ticket, direct PUT and attach to the page', async () => {
    const calls: Call[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
      const url = String(input);
      calls.push({ url, method: init?.method ?? 'GET', body: init?.body ? JSON.parse(String(init.body)) : undefined });
      if (url.endsWith('/material/uploads')) {
        return Response.json({ assetId: 'as1', uploadUrl: 'https://s3.test/put', headers: { 'Content-Type': 'image/png' }, expiresAt: '2099-01-01T00:00:00Z' }, { status: 201 });
      }
      return Response.json({ assetId: 'as1', filename: 'foto.png', contentType: 'image/png', sizeBytes: 4, url: 'https://s3.test/get' }, { status: 201 });
    });
    const progress: number[] = [];
    const asset = await uploadPageAsset({ courseId: 'c1', itemId: 'p1', file: new File(['%PNG'], 'foto.png', { type: 'image/png' }), onProgress: (p) => progress.push(p) });
    expect(asset.url).toBe('https://s3.test/get');
    expect(calls[0]).toEqual({ url: '/bff/tenant/courses/c1/material/uploads', method: 'POST', body: { filename: 'foto.png', contentType: 'image/png', sizeBytes: 4 } });
    expect(calls[1]).toEqual({ url: '/bff/tenant/items/p1/page/assets', method: 'POST', body: { assetId: 'as1' } });
    expect(progress.at(-1)).toBe(100);
  });

  it('saves pages and drafts with the version they are based on', async () => {
    const calls: Call[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
      calls.push({ url: String(input), method: init?.method ?? 'GET', body: init?.body ? JSON.parse(String(init.body)) : undefined });
      return Response.json({});
    });
    const doc = { type: 'doc' as const, content: [{ type: 'paragraph' }] };
    await savePage('p1', { doc, html: '<p>x</p>', baseVersion: 3 });
    await saveDraft('p1', { doc, baseVersion: 3 });
    expect(calls).toEqual([
      { url: '/bff/tenant/items/p1/page', method: 'PUT', body: { doc, html: '<p>x</p>', baseVersion: 3 } },
      { url: '/bff/tenant/items/p1/page/draft', method: 'PUT', body: { doc, baseVersion: 3 } },
    ]);
  });
});
```

En `hooks.test.tsx` añade:

```tsx
  it('sends bulk actions and new pages to their endpoints', async () => {
    const calls: { url: string; method?: string; body?: string }[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
      calls.push({ url: String(input), method: init?.method, body: init?.body ? String(init.body) : undefined });
      return Response.json({ action: 'PUBLISH', affected: 2 });
    });
    const qc = new QueryClient({ defaultOptions: { queries: { retry: false } } });
    const wrapper = ({ children }: { children: ReactNode }) => <QueryClientProvider client={qc}>{children}</QueryClientProvider>;
    const { result } = renderHook(() => useMaterialActions('c1'), { wrapper });
    await expect(result.current.bulk('PUBLISH', ['i1', 'i2'])).resolves.toEqual({ action: 'PUBLISH', affected: 2 });
    await result.current.createPage('s1', 'Página');
    expect(calls[0]).toEqual({ url: '/bff/tenant/courses/c1/material/bulk', method: 'POST', body: '{"action":"PUBLISH","itemIds":["i1","i2"],"targetSectionId":null}' });
    expect(calls.find((c) => c.url === '/bff/tenant/sections/s1/items')?.body).toBe('{"kind":"PAGE","title":"Página"}');
  });
```

En `errors.test.ts` añade:

```ts
  it('translates page conflicts, oversized pages and a missing video library', () => {
    expect(materialErrorMessage(new ApiError(409, 'PAGE_CONFLICT', 'x'), t, 'f')).toBe('pageConflict');
    const big = new ApiError(422, 'PAGE_TOO_LARGE', 'x', {}, { status: 422, code: 'PAGE_TOO_LARGE', maxBytes: 1048576 } as never);
    expect(materialErrorMessage(big, t, 'f')).toBe('pageTooLarge{"max":"1.0 MB"}');
    expect(materialErrorMessage(new ApiError(409, 'MEDIA_NOT_CONFIGURED', 'x'), t, 'f')).toBe('mediaNotConfigured');
  });
```

(Si la Fase 2 ya traduce `MEDIA_NOT_CONFIGURED` con otra clave, deja su rama y cambia solo la expectativa de esa línea a su clave.)

- [ ] **Step 2: Ejecutarlos y ver que fallan**

Run: `cd frontend && export PATH=~/.nvm/versions/node/v24.14.0/bin:$PATH && pnpm vitest run src/lib/material`
Expected: FAIL — `Failed to resolve import "./page-api"`, `result.current.bulk is not a function` y `expected 'x' to be 'pageConflict'`.

- [ ] **Step 3: Tipos**

`types.ts`, tras los tipos del material:

```ts
// ---- material, fase 3: páginas ricas y acciones en bloque
export type BulkAction = 'PUBLISH' | 'UNPUBLISH' | 'MOVE' | 'DELETE';
export interface BulkResultDto { action: BulkAction; affected: number }
/** Documento de ProseMirror tal como lo guarda el servidor (page_doc). */
export interface PageDocJson { type: 'doc'; content?: unknown[] }
export interface PageAssetDto { assetId: string; filename: string; contentType: string; sizeBytes: number; url: string | null }
export interface PageDraftDto { doc: PageDocJson; baseVersion: number; savedAt: string }
export interface PageDto {
  itemId: string; courseId: string; sectionId: string; title: string; status: PublicationStatus; version: number;
  doc: PageDocJson; html: string; updatedAt: string; draft: PageDraftDto | null; assets: PageAssetDto[];
}
export interface RenderedPageDto { itemId: string; title: string; version: number; html: string; assets: PageAssetDto[] }
export interface DraftSavedDto { baseVersion: number; savedAt: string }
```

- [ ] **Step 4: API de páginas**

`src/lib/material/page-api.ts`:

```ts
'use client';
import { useQuery } from '@tanstack/react-query';
import { api } from '@/lib/api/client';
import type { DraftSavedDto, PageAssetDto, PageDocJson, PageDto, RenderedPageDto, UploadTicket } from '@/lib/api/types';
import { contentTypeOf } from './files';
import { putWithProgress } from './upload';

const enc = encodeURIComponent;
const pagePath = (itemId: string) => `tenant/items/${enc(itemId)}/page`;

export const pageKey = (itemId: string) => ['page', itemId] as const;
export const renderedPageKey = (itemId: string) => ['page-render', itemId] as const;

/** Página para el editor. Sin refrescos automáticos: cambiar `version` desmonta el editor (se recarga solo a petición). */
export function usePage(itemId: string) {
  return useQuery({ queryKey: pageKey(itemId), queryFn: () => api.get<PageDto>(pagePath(itemId)), staleTime: Infinity, refetchOnWindowFocus: false, retry: false });
}

export function useRenderedPage(itemId: string) {
  return useQuery({ queryKey: renderedPageKey(itemId), queryFn: () => api.get<RenderedPageDto>(`${pagePath(itemId)}/render`), refetchOnWindowFocus: false });
}

export const savePage = (itemId: string, body: { doc: PageDocJson; html: string; baseVersion: number }) => api.put<PageDto>(pagePath(itemId), body);
export const saveDraft = (itemId: string, body: { doc: PageDocJson; baseVersion: number }) => api.put<DraftSavedDto>(`${pagePath(itemId)}/draft`, body);
export const discardDraft = (itemId: string) => api.delete<void>(`${pagePath(itemId)}/draft`);

/** URL firmada (10 min) de un adjunto de la página; `inline` solo se respeta para tipos seguros. */
export function pageAssetUrl(itemId: string, assetId: string, disposition: 'inline' | 'attachment'): Promise<string> {
  return api.get<{ url: string }>(`${pagePath(itemId)}/assets/${enc(assetId)}/file?disposition=${disposition}`).then((r) => r.url);
}

/** Imagen o archivo de una página: ticket del material (permiso + cuota) → PUT directo a R2 → asociarlo a la página. */
export async function uploadPageAsset({ courseId, itemId, file, onProgress, signal }: {
  courseId: string; itemId: string; file: File; onProgress?: (percent: number) => void; signal?: AbortSignal;
}): Promise<PageAssetDto> {
  const ticket = await api.post<UploadTicket>(`tenant/courses/${enc(courseId)}/material/uploads`, { filename: file.name, contentType: contentTypeOf(file), sizeBytes: file.size });
  onProgress?.(0);
  await putWithProgress(ticket.uploadUrl, ticket.headers, file, (p) => onProgress?.(Math.min(99, p)), signal);
  const asset = await api.post<PageAssetDto>(`${pagePath(itemId)}/assets`, { assetId: ticket.assetId });
  onProgress?.(100);
  return asset;
}
```

- [ ] **Step 5: Acciones y errores**

`hooks.ts`: amplía el import de tipos con `BulkAction`, `BulkResultDto` y añade, dentro del objeto que devuelve `useMaterialActions` (junto a `createYouTube`):

```ts
      createPage: (sectionId: string, title: string) => run(api.post<MaterialItemDto>(`${section(sectionId)}/items`, { kind: 'PAGE', title })),
      bulk: (action: BulkAction, itemIds: string[], targetSectionId: string | null = null) =>
        run(api.post<BulkResultDto>(`tenant/courses/${enc(courseId)}/material/bulk`, { action, itemIds, targetSectionId })),
```

`errors.ts`, dentro del `switch` antes de `default`:

```ts
    case 'PAGE_CONFLICT': return t('pageConflict');
    case 'PAGE_TOO_LARGE': return t('pageTooLarge', { max: formatBytes(extra.maxBytes ?? 0) });
    case 'MEDIA_NOT_CONFIGURED': return t('mediaNotConfigured');
```

(si la Fase 2 ya tiene la rama `MEDIA_NOT_CONFIGURED`, no la dupliques: `eslint no-duplicate-case`).

- [ ] **Step 6: Textos (es/en)**

En `messages/es.json`, dentro de `material`, añade:

```json
"addPage": "Página",
"addMany": "Varios archivos o vídeos…",
"pageDefaultTitle": "Página sin título",
"editPage": "Editar «{title}»",
"editPageShort": "Editar",
"dropHere": "Suelta para agregar a «{section}»",
"dropQueued": "{count, plural, one {# subida en la bandeja} other {# subidas en la bandeja}}",
"dropRejected": "{count, plural, one {# archivo no se puede subir} other {# archivos no se pueden subir}}",
"rejectType": "{name}: tipo no permitido",
"rejectTooLarge": "{name}: supera {max}",
"rejectQuota": "{name}: no cabe en la cuota (quedan {available})",
"rejectTooMany": "{name}: máximo {max} archivos por vez",
"rejectMore": "y {count} más",
"textIgnored": "Solo se pueden pegar o soltar enlaces.",
"select": "Seleccionar «{title}»",
"selectAll": "Seleccionar todo",
"bulkToolbar": "Acciones en bloque",
"selectionLabel": "{count, plural, one {# elemento seleccionado} other {# elementos seleccionados}}",
"clearSelection": "Quitar selección",
"bulkPublish": "Publicar",
"bulkUnpublish": "Ocultar",
"bulkMove": "Mover a…",
"bulkDelete": "Eliminar",
"bulkDeleteConfirm": "¿Eliminar {count, plural, one {# elemento} other {# elementos}}?",
"bulkDeleteBody": "Los archivos también se borran del almacenamiento. Esta acción no se puede deshacer.",
"bulkDonePUBLISH": "{count, plural, one {# elemento publicado} other {# elementos publicados}}",
"bulkDoneUNPUBLISH": "{count, plural, one {# elemento oculto} other {# elementos ocultos}}",
"bulkDoneMOVE": "{count, plural, one {# elemento movido} other {# elementos movidos}}",
"bulkDoneDELETE": "{count, plural, one {# elemento eliminado} other {# elementos eliminados}}",
"searchEditor": "Buscar por título",
"searchResults": "{count, plural, =0 {Sin resultados} one {# resultado} other {# resultados}}",
"searchReorderOff": "Mientras buscas no se puede reordenar.",
"shortcuts": "Atajos",
"dndMovedToSection": "«{title}» movido a «{section}», posición {position} de {total}.",
"pageConflict": "Otra persona guardó una versión más nueva de la página.",
"pageTooLarge": "La página supera el tamaño máximo de {max}.",
"mediaNotConfigured": "La biblioteca de vídeo no está configurada. Publica el vídeo en YouTube y pega el enlace.",
"pageUnavailable": "No se pudo cargar la página.",
"pageEmpty": "Esta página todavía está vacía.",
"videoUnavailable": "Este vídeo todavía no está disponible.",
"youtubeTitle": "Vídeo de YouTube: {title}",
"institutionVideoTitle": "Vídeo: {title}"
```

y los espacios nuevos (al nivel de `material`):

```json
"uploads": {
  "region": "Bandeja de subidas",
  "title": "Subidas",
  "summary": "{active, plural, =0 {Todo listo} other {# en curso}} · {total} en total",
  "collapse": "Contraer la bandeja",
  "expand": "Expandir la bandeja",
  "clearFinished": "Limpiar terminadas",
  "pause": "Pausar «{name}»",
  "resume": "Reanudar «{name}»",
  "retry": "Reintentar «{name}»",
  "cancel": "Cancelar «{name}»",
  "dismiss": "Quitar «{name}» de la lista",
  "stateQueued": "En cola",
  "stateUploading": "Subiendo {percent} %",
  "statePaused": "En pausa · {percent} %",
  "stateProcessing": "Procesando…",
  "stateDone": "Listo",
  "stateFailed": "Error: {reason}",
  "stateCanceled": "Cancelada",
  "announceDone": "«{name}» se subió.",
  "announceFailed": "«{name}» no se pudo subir.",
  "announceCanceled": "Se canceló «{name}».",
  "errorQUOTA_EXCEEDED": "sin espacio en la cuota",
  "errorUPLOAD_TOO_LARGE": "supera el tamaño máximo",
  "errorMEDIA_NOT_CONFIGURED": "la biblioteca de vídeo no está configurada",
  "errorASSET_INVALID": "tipo de archivo no permitido",
  "errorSTORAGE_FAILED": "el almacenamiento rechazó el archivo",
  "errorNETWORK": "fallo de red",
  "errorGeneric": "inténtalo de nuevo"
},
"pageEditor": {
  "back": "Volver al curso",
  "title": "Título de la página",
  "contentLabel": "Contenido de la página",
  "placeholder": "Escribe el contenido de la página…",
  "loadError": "No se pudo abrir la página.",
  "save": "Guardar",
  "saved": "Página guardada",
  "statusIdle": "Sin cambios",
  "statusPending": "Cambios sin guardar",
  "statusSaving": "Guardando borrador…",
  "statusSaved": "Borrador guardado a las {time}",
  "statusError": "No se pudo guardar el borrador; se reintentará",
  "toolbar": "Formato",
  "undo": "Deshacer",
  "redo": "Rehacer",
  "blockStyle": "Estilo de párrafo",
  "paragraph": "Texto normal",
  "heading": "Título {level}",
  "bold": "Negrita",
  "italic": "Cursiva",
  "underline": "Subrayado",
  "strike": "Tachado",
  "code": "Código",
  "bulletList": "Lista con viñetas",
  "orderedList": "Lista numerada",
  "blockquote": "Cita",
  "codeBlock": "Bloque de código",
  "horizontalRule": "Separador",
  "link": "Enlace",
  "image": "Imagen",
  "attachment": "Archivo",
  "video": "Vídeo",
  "table": "Tabla",
  "insertTable": "Insertar tabla",
  "addRow": "Añadir fila",
  "addColumn": "Añadir columna",
  "deleteTable": "Eliminar tabla",
  "shortcuts": "Atajos de teclado",
  "linkTitle": "Enlace",
  "linkUrl": "Dirección (URL)",
  "linkInvalid": "Usa una dirección http, https o mailto.",
  "linkApply": "Aplicar",
  "unlink": "Quitar enlace",
  "videoTitle": "Insertar vídeo",
  "videoYouTube": "Enlace de YouTube",
  "videoCaption": "Pie (opcional)",
  "videoInvalid": "Pega un enlace de YouTube válido.",
  "videoInsert": "Insertar",
  "videoInstitution": "Vídeos subidos al curso",
  "videoNone": "Este curso aún no tiene vídeos subidos.",
  "videoHint": "Los estudiantes lo verán cuando ese vídeo esté publicado.",
  "uploadsLabel": "Archivos que se están subiendo a la página",
  "uploadingImage": "Subiendo {name}: {percent} %",
  "uploadFailed": "No se pudo subir {name}.",
  "videoInEditor": "Los vídeos se suben desde el curso; aquí puedes insertarlos con «Vídeo».",
  "recoverTitle": "Hay cambios sin guardar del {date}",
  "recoverBody": "Puedes recuperarlos o descartarlos.",
  "recover": "Recuperar",
  "discard": "Descartar",
  "conflictTitle": "Otra persona guardó una versión más nueva",
  "conflictBody": "Tus cambios siguen aquí: carga la versión actual o sobrescríbela con la tuya.",
  "loadCurrent": "Cargar la versión actual",
  "overwrite": "Sobrescribir con mis cambios",
  "tooLarge": "La página supera {max}. Divide el contenido en varias páginas.",
  "pasteTooLarge": "El contenido pegado es demasiado grande."
},
"shortcuts": {
  "title": "Atajos de teclado",
  "content": "Contenido del curso",
  "editor": "Editor de páginas",
  "search": "Buscar por título",
  "help": "Mostrar estos atajos",
  "clear": "Quitar la selección o vaciar la búsqueda",
  "reorder": "Tomar y soltar con el asa; mover con las flechas",
  "crossSection": "En el borde de una sección: pasar a la vecina",
  "paste": "Con el foco en una sección: pegar un enlace o archivos",
  "rangeSelect": "Seleccionar un rango (Mayús + clic en la casilla)",
  "save": "Guardar la página",
  "bold": "Negrita",
  "italic": "Cursiva",
  "underline": "Subrayado",
  "link": "Enlace",
  "undo": "Deshacer",
  "redo": "Rehacer",
  "headings": "Título 2, 3 o 4",
  "paragraph": "Texto normal",
  "lists": "Lista con viñetas o numerada",
  "toolbarNav": "Moverse por la barra de formato",
  "space": "Espacio",
  "shift": "Mayús"
}
```

En `messages/en.json`, dentro de `material`:

```json
"addPage": "Page",
"addMany": "Several files or videos…",
"pageDefaultTitle": "Untitled page",
"editPage": "Edit “{title}”",
"editPageShort": "Edit",
"dropHere": "Drop to add to “{section}”",
"dropQueued": "{count, plural, one {# upload in the tray} other {# uploads in the tray}}",
"dropRejected": "{count, plural, one {# file cannot be uploaded} other {# files cannot be uploaded}}",
"rejectType": "{name}: file type not allowed",
"rejectTooLarge": "{name}: larger than {max}",
"rejectQuota": "{name}: does not fit in the quota ({available} left)",
"rejectTooMany": "{name}: at most {max} files at a time",
"rejectMore": "and {count} more",
"textIgnored": "Only links can be pasted or dropped.",
"select": "Select “{title}”",
"selectAll": "Select all",
"bulkToolbar": "Bulk actions",
"selectionLabel": "{count, plural, one {# item selected} other {# items selected}}",
"clearSelection": "Clear selection",
"bulkPublish": "Publish",
"bulkUnpublish": "Hide",
"bulkMove": "Move to…",
"bulkDelete": "Delete",
"bulkDeleteConfirm": "Delete {count, plural, one {# item} other {# items}}?",
"bulkDeleteBody": "Files are also removed from storage. This cannot be undone.",
"bulkDonePUBLISH": "{count, plural, one {# item published} other {# items published}}",
"bulkDoneUNPUBLISH": "{count, plural, one {# item hidden} other {# items hidden}}",
"bulkDoneMOVE": "{count, plural, one {# item moved} other {# items moved}}",
"bulkDoneDELETE": "{count, plural, one {# item deleted} other {# items deleted}}",
"searchEditor": "Search by title",
"searchResults": "{count, plural, =0 {No results} one {# result} other {# results}}",
"searchReorderOff": "Reordering is off while searching.",
"shortcuts": "Shortcuts",
"dndMovedToSection": "“{title}” moved to “{section}”, position {position} of {total}.",
"pageConflict": "Someone saved a newer version of the page.",
"pageTooLarge": "The page is larger than the {max} limit.",
"mediaNotConfigured": "The video library is not configured. Publish the video on YouTube and paste the link.",
"pageUnavailable": "The page could not be loaded.",
"pageEmpty": "This page is still empty.",
"videoUnavailable": "This video is not available yet.",
"youtubeTitle": "YouTube video: {title}",
"institutionVideoTitle": "Video: {title}"
```

```json
"uploads": {
  "region": "Upload tray",
  "title": "Uploads",
  "summary": "{active, plural, =0 {All done} other {# in progress}} · {total} in total",
  "collapse": "Collapse the tray",
  "expand": "Expand the tray",
  "clearFinished": "Clear finished",
  "pause": "Pause “{name}”",
  "resume": "Resume “{name}”",
  "retry": "Retry “{name}”",
  "cancel": "Cancel “{name}”",
  "dismiss": "Remove “{name}” from the list",
  "stateQueued": "Queued",
  "stateUploading": "Uploading {percent} %",
  "statePaused": "Paused · {percent} %",
  "stateProcessing": "Processing…",
  "stateDone": "Done",
  "stateFailed": "Error: {reason}",
  "stateCanceled": "Canceled",
  "announceDone": "“{name}” was uploaded.",
  "announceFailed": "“{name}” could not be uploaded.",
  "announceCanceled": "“{name}” was canceled.",
  "errorQUOTA_EXCEEDED": "not enough space left in the quota",
  "errorUPLOAD_TOO_LARGE": "larger than the maximum size",
  "errorMEDIA_NOT_CONFIGURED": "the video library is not configured",
  "errorASSET_INVALID": "file type not allowed",
  "errorSTORAGE_FAILED": "storage rejected the file",
  "errorNETWORK": "network failure",
  "errorGeneric": "please try again"
},
"pageEditor": {
  "back": "Back to the course",
  "title": "Page title",
  "contentLabel": "Page content",
  "placeholder": "Write the page content…",
  "loadError": "The page could not be opened.",
  "save": "Save",
  "saved": "Page saved",
  "statusIdle": "No changes",
  "statusPending": "Unsaved changes",
  "statusSaving": "Saving draft…",
  "statusSaved": "Draft saved at {time}",
  "statusError": "The draft could not be saved; retrying",
  "toolbar": "Formatting",
  "undo": "Undo",
  "redo": "Redo",
  "blockStyle": "Paragraph style",
  "paragraph": "Normal text",
  "heading": "Heading {level}",
  "bold": "Bold",
  "italic": "Italic",
  "underline": "Underline",
  "strike": "Strikethrough",
  "code": "Code",
  "bulletList": "Bulleted list",
  "orderedList": "Numbered list",
  "blockquote": "Quote",
  "codeBlock": "Code block",
  "horizontalRule": "Divider",
  "link": "Link",
  "image": "Image",
  "attachment": "File",
  "video": "Video",
  "table": "Table",
  "insertTable": "Insert table",
  "addRow": "Add row",
  "addColumn": "Add column",
  "deleteTable": "Delete table",
  "shortcuts": "Keyboard shortcuts",
  "linkTitle": "Link",
  "linkUrl": "Address (URL)",
  "linkInvalid": "Use an http, https or mailto address.",
  "linkApply": "Apply",
  "unlink": "Remove link",
  "videoTitle": "Insert video",
  "videoYouTube": "YouTube link",
  "videoCaption": "Caption (optional)",
  "videoInvalid": "Paste a valid YouTube link.",
  "videoInsert": "Insert",
  "videoInstitution": "Videos uploaded to the course",
  "videoNone": "This course has no uploaded videos yet.",
  "videoHint": "Students will see it once that video is published.",
  "uploadsLabel": "Files being uploaded to the page",
  "uploadingImage": "Uploading {name}: {percent} %",
  "uploadFailed": "{name} could not be uploaded.",
  "videoInEditor": "Videos are uploaded from the course; insert them here with “Video”.",
  "recoverTitle": "There are unsaved changes from {date}",
  "recoverBody": "You can recover or discard them.",
  "recover": "Recover",
  "discard": "Discard",
  "conflictTitle": "Someone saved a newer version",
  "conflictBody": "Your changes are still here: load the current version or overwrite it with yours.",
  "loadCurrent": "Load the current version",
  "overwrite": "Overwrite with my changes",
  "tooLarge": "The page is larger than {max}. Split the content into several pages.",
  "pasteTooLarge": "The pasted content is too large."
},
"shortcuts": {
  "title": "Keyboard shortcuts",
  "content": "Course content",
  "editor": "Page editor",
  "search": "Search by title",
  "help": "Show these shortcuts",
  "clear": "Clear the selection or the search",
  "reorder": "Pick up and drop with the handle; move with the arrows",
  "crossSection": "At the edge of a section: move to the next one",
  "paste": "With a section focused: paste a link or files",
  "rangeSelect": "Select a range (Shift + click on the checkbox)",
  "save": "Save the page",
  "bold": "Bold",
  "italic": "Italic",
  "underline": "Underline",
  "link": "Link",
  "undo": "Undo",
  "redo": "Redo",
  "headings": "Heading 2, 3 or 4",
  "paragraph": "Normal text",
  "lists": "Bulleted or numbered list",
  "toolbarNav": "Move along the formatting toolbar",
  "space": "Space",
  "shift": "Shift"
}
```

- [ ] **Step 7: Ejecutar y ver que pasa**

Run: `cd frontend && pnpm vitest run src/lib/material src/lib/i18n && pnpm typecheck`
Expected: PASS (`messages.test.ts` confirma las mismas claves en es y en).

- [ ] **Step 8: Commit**

```bash
git add frontend/src/lib/api/types.ts frontend/src/lib/material frontend/messages/es.json frontend/messages/en.json
git commit -m "feat(frontend): API de páginas, acciones en bloque y textos de la experiencia avanzada del material

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 12: Componentes `Kbd`, `HighlightText` y `SelectionBar`

**Files:**
- Create: `frontend/src/lib/utils/text-match.ts`
- Create: `frontend/src/components/ui/{kbd,highlight-text,selection-bar}.tsx`
- Modify: `frontend/src/components/ui/checkbox.tsx` (`'aria-label'` en `CheckboxProps`)
- Modify: `frontend/src/components/ui/inline-editable-text.tsx` (prop `display`)
- Modify: `frontend/src/components/ui/index.ts`, `frontend/src/design/registry.tsx`
- Create: `frontend/src/components/ui/__tests__/experience-ui.test.tsx`

**Interfaces:**
- Consumes: `cn`, `IconButton`, tokens (`bg-status-warning-soft`, `bg-fill-subtle`, `text-2xs`, `bg-bg-elevated`).
- Produces:
  - `foldForSearch(s: string): string`, `matchRanges(text: string, query: string): Array<[number, number]>` (rangos del texto original, sin tildes ni mayúsculas).
  - `Kbd({ children, className })`.
  - `HighlightText({ text, query, className })`.
  - `SelectionBar({ label, summary, clearLabel, onClear, children, className })` — `role="toolbar"`, recuento en `aria-live="polite"`.
  - `CheckboxProps['aria-label']?: string`; `InlineEditableTextProps.display?: ReactNode` (lo que se muestra en lugar de `value`, p. ej. resaltado).

- [ ] **Step 1: Escribir el test que falla**

`experience-ui.test.tsx`:

```tsx
import { useState } from 'react';
import { Checkbox, HighlightText, InlineEditableText, Kbd, SelectionBar } from '@/components/ui';
import { matchRanges } from '@/lib/utils/text-match';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent } from '@/test/render';

describe('matchRanges', () => {
  it('finds matches ignoring case and accents, in positions of the original text', () => {
    expect(matchRanges('Álgebra lineal', 'algebra')).toEqual([[0, 7]]);
    expect(matchRanges('Cálculo y cálculo', 'CALCULO')).toEqual([[0, 7], [10, 17]]);
    expect(matchRanges('Texto', '  ')).toEqual([]);
  });
});

describe('HighlightText', () => {
  it('marks the matches without changing the text', async () => {
    const { container } = render(<p><HighlightText text="Geometría analítica" query="analitica" /></p>);
    expect(container.querySelector('mark')?.textContent).toBe('analítica');
    expect(container.textContent).toBe('Geometría analítica');
    await expectNoA11yViolations(container);
  });
});

describe('Kbd', () => {
  it('renders a keyboard key', async () => {
    const { container } = render(<p>Pulsa <Kbd>/</Kbd> para buscar</p>);
    expect(container.querySelector('kbd')?.textContent).toBe('/');
    await expectNoA11yViolations(container);
  });
});

describe('SelectionBar', () => {
  it('is a labelled toolbar that announces the count and clears the selection', async () => {
    const onClear = vi.fn();
    const { container } = render(
      <SelectionBar label="Acciones en bloque" summary="3 elementos seleccionados" clearLabel="Quitar selección" onClear={onClear}>
        <button type="button">Publicar</button>
      </SelectionBar>,
    );
    expect(screen.getByRole('toolbar', { name: 'Acciones en bloque' })).toBeInTheDocument();
    expect(screen.getByText('3 elementos seleccionados')).toHaveAttribute('aria-live', 'polite');
    await userEvent.click(screen.getByRole('button', { name: 'Quitar selección' }));
    expect(onClear).toHaveBeenCalled();
    await expectNoA11yViolations(container);
  });
});

describe('Checkbox and InlineEditableText additions', () => {
  it('a checkbox can be named without a visible label', async () => {
    function Box() {
      const [on, setOn] = useState(false);
      return <Checkbox id="c1" checked={on} onCheckedChange={setOn} aria-label="Seleccionar «Uno»" />;
    }
    const { container } = render(<Box />);
    await userEvent.click(screen.getByRole('checkbox', { name: 'Seleccionar «Uno»' }));
    expect(screen.getByRole('checkbox', { name: 'Seleccionar «Uno»' })).toBeChecked();
    await expectNoA11yViolations(container);
  });

  it('the editable text can display a highlighted version of its value', () => {
    render(<InlineEditableText value="Unidad 1" editLabel="Renombrar «Unidad 1»" inputLabel="Título" onSave={() => {}}
      display={<HighlightText text="Unidad 1" query="uni" />} />);
    expect(screen.getByRole('button', { name: 'Renombrar «Unidad 1»' }).querySelector('mark')?.textContent).toBe('Uni');
  });
});
```

- [ ] **Step 2: Ejecutarlo y ver que falla**

Run: `cd frontend && pnpm vitest run src/components/ui/__tests__/experience-ui.test.tsx`
Expected: FAIL — `Failed to resolve import "@/lib/utils/text-match"`.

- [ ] **Step 3: Implementación mínima**

`src/lib/utils/text-match.ts`:

```ts
/** Plegado para buscar sin distinguir mayúsculas ni tildes (el mismo criterio que `filterByTitle`). */
export function foldForSearch(s: string): string {
  return s.normalize('NFD').replace(/\p{Diacritic}/gu, '').toLowerCase();
}

/** Rangos [inicio, fin) del texto ORIGINAL donde aparece la búsqueda, comparando sin tildes ni mayúsculas. */
export function matchRanges(text: string, query: string): Array<[number, number]> {
  const q = foldForSearch(query.trim());
  if (!q) return [];
  let folded = '';
  const origin: number[] = [];
  let i = 0;
  for (const ch of text) {
    const f = foldForSearch(ch);
    for (let k = 0; k < f.length; k++) origin.push(i);
    folded += f;
    i += ch.length;
  }
  origin.push(text.length);
  const out: Array<[number, number]> = [];
  let from = 0;
  for (;;) {
    const at = folded.indexOf(q, from);
    if (at < 0) break;
    const end = at + q.length;
    out.push([origin[at]!, origin[end]!]);
    from = end;
  }
  return out;
}
```

`src/components/ui/kbd.tsx`:

```tsx
import type { ReactNode } from 'react';
import { cn } from '@/lib/utils/cn';

/** Tecla de un atajo («/», «Ctrl», «S»…). Solo presentación: el atajo lo describe el texto que la acompaña. */
export function Kbd({ children, className }: { children: ReactNode; className?: string }) {
  return (
    <kbd className={cn('inline-flex h-7 min-w-7 items-center justify-center rounded-xs border border-border-subtle bg-fill-subtle px-2 font-mono text-2xs font-medium text-fg-muted', className)}>
      {children}
    </kbd>
  );
}
```

`src/components/ui/highlight-text.tsx`:

```tsx
import { Fragment, type ReactNode } from 'react';
import { matchRanges } from '@/lib/utils/text-match';

/** Resalta con <mark> lo que coincide con la búsqueda (sin tildes ni mayúsculas); el texto leído no cambia. */
export function HighlightText({ text, query, className }: { text: string; query: string; className?: string }) {
  const ranges = matchRanges(text, query);
  if (!ranges.length) return <span className={className}>{text}</span>;
  const parts: ReactNode[] = [];
  let last = 0;
  ranges.forEach(([start, end], i) => {
    if (start > last) parts.push(<Fragment key={`t${i}`}>{text.slice(last, start)}</Fragment>);
    parts.push(<mark key={`m${i}`} className="rounded-xs bg-status-warning-soft text-fg-primary">{text.slice(start, end)}</mark>);
    last = end;
  });
  if (last < text.length) parts.push(<Fragment key="end">{text.slice(last)}</Fragment>);
  return <span className={className}>{parts}</span>;
}
```

`src/components/ui/selection-bar.tsx`:

```tsx
'use client';
import { X } from 'lucide-react';
import type { ReactNode } from 'react';
import { cn } from '@/lib/utils/cn';
import { IconButton } from './icon-button';

export interface SelectionBarProps { label: string; summary: string; clearLabel: string; onClear: () => void; children: ReactNode; className?: string }

/** Barra de acciones en bloque: aparece con la selección, anuncia el recuento y se cierra con «Quitar selección». */
export function SelectionBar({ label, summary, clearLabel, onClear, children, className }: SelectionBarProps) {
  return (
    <div role="toolbar" aria-label={label}
      className={cn('sticky bottom-6 z-30 mx-auto flex w-full max-w-3xl flex-wrap items-center gap-4 rounded-xl border border-border-subtle bg-bg-elevated px-6 py-4 shadow-lg animate-in fade-in-0 slide-in-from-bottom-2 duration-200 ease-out motion-reduce:animate-none', className)}>
      <span className="text-sm font-medium text-fg-primary" aria-live="polite">{summary}</span>
      <div className="flex flex-1 flex-wrap items-center justify-end gap-2">{children}</div>
      <IconButton label={clearLabel} variant="ghost" size="sm" onClick={onClear}><X aria-hidden strokeWidth={1.75} /></IconButton>
    </div>
  );
}
```

`checkbox.tsx`: en `CheckboxProps` añade `'aria-label'?: string;` (el resto de props `aria-*` ya se reenvían a `C.Root`).

`inline-editable-text.tsx`: añade `display?: ReactNode;` a `InlineEditableTextProps` (import de tipo `ReactNode`), recíbelo en la desestructuración y sustituye `<span className={cn('truncate', textClassName)}>{value}</span>` por:

```tsx
      <span className={cn('truncate', textClassName)}>{display ?? value}</span>
```

`ui/index.ts`, al final:

```ts
export * from './kbd';
export * from './highlight-text';
export * from './selection-bar';
```

`design/registry.tsx`: demo junto a las demás

```tsx
function SelectionDemo() {
  const [count, setCount] = useState(3);
  if (!count) return <UI.Button variant="secondary" onClick={() => setCount(3)}>Seleccionar 3</UI.Button>;
  return (
    <div className="relative max-w-3xl">
      <UI.SelectionBar label="Acciones en bloque" summary={`${count} elementos seleccionados`} clearLabel="Quitar selección" onClear={() => setCount(0)}>
        <UI.Button size="sm" variant="secondary">Publicar</UI.Button>
        <UI.Button size="sm" variant="danger">Eliminar</UI.Button>
      </UI.SelectionBar>
    </div>
  );
}
```

y en `GALLERY`:

```tsx
  { group: 'Datos', name: 'Kbd', render: () => (
    <Row><span className="text-sm text-fg-muted">Buscar</span><UI.Kbd>/</UI.Kbd><span className="text-sm text-fg-muted">Guardar</span><UI.Kbd>Ctrl</UI.Kbd><UI.Kbd>S</UI.Kbd></Row>
  ) },
  { group: 'Datos', name: 'HighlightText', render: () => <p className="text-sm"><UI.HighlightText text="Geometría analítica y álgebra lineal" query="algebra" /></p> },
  { group: 'Superficies', name: 'SelectionBar', render: () => <SelectionDemo /> },
```

- [ ] **Step 4: Ejecutar y ver que pasa**

Run: `cd frontend && pnpm vitest run src/components/ui src/design && pnpm lint && pnpm typecheck`
Expected: PASS (incluido `registry.test.tsx`).

- [ ] **Step 5: Commit**

```bash
git add frontend/src/lib/utils/text-match.ts frontend/src/components/ui frontend/src/design/registry.tsx
git commit -m "feat(frontend): Kbd, HighlightText y SelectionBar en el sistema de diseño

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 13: Componentes `DropZone` y `UploadTray`

**Files:**
- Create: `frontend/src/components/ui/{drop-zone,upload-tray}.tsx`
- Modify: `frontend/src/components/ui/index.ts`, `frontend/src/design/registry.tsx`
- Create: `frontend/src/components/ui/__tests__/upload-tray.test.tsx`

**Interfaces:**
- Consumes: `Button`, `IconButton`, `ProgressBar`, `cn`.
- Produces:
  - `DropZone({ onFiles: (files: File[]) => void, onText?: (text: string) => void, label: string, disabled?: boolean, children, className? })` — acepta archivos soltados o pegados y, con `onText`, enlaces; ignora los arrastres internos de `SortableList`; aviso visual decorativo (`aria-hidden`).
  - `type UploadTrayState = 'queued' | 'uploading' | 'paused' | 'processing' | 'done' | 'failed' | 'canceled'`; `interface UploadTrayItem { id; name; state; progress /* 0..1 */; statusText; pausable? }`; `interface UploadTrayLabels { region; title; collapse; expand; clearFinished; pause(name); resume(name); retry(name); cancel(name); dismiss(name) }`.
  - `UploadTray({ items, summary, announcement, labels, onPause, onResume, onRetry, onCancel, onDismiss, onClearFinished, defaultCollapsed?, className? })` — región etiquetada fija abajo a la derecha, plegable (botón o Escape, el foco vuelve al botón), anuncio `aria-live="polite"`.

- [ ] **Step 1: Escribir el test que falla**

`upload-tray.test.tsx`:

```tsx
import { DropZone, UploadTray, type UploadTrayItem, type UploadTrayLabels } from '@/components/ui';
import { expectNoA11yViolations } from '@/test/a11y';
import { fireEvent, renderWithProviders as render, screen, userEvent } from '@/test/render';

const labels: UploadTrayLabels = {
  region: 'Bandeja de subidas', title: 'Subidas', collapse: 'Contraer la bandeja', expand: 'Expandir la bandeja', clearFinished: 'Limpiar terminadas',
  pause: (n) => `Pausar «${n}»`, resume: (n) => `Reanudar «${n}»`, retry: (n) => `Reintentar «${n}»`, cancel: (n) => `Cancelar «${n}»`,
  dismiss: (n) => `Quitar «${n}» de la lista`,
};
const items: UploadTrayItem[] = [
  { id: '1', name: 'clase.mp4', state: 'uploading', progress: 0.42, statusText: 'Subiendo 42 %', pausable: true },
  { id: '2', name: 'guia.pdf', state: 'failed', progress: 0.1, statusText: 'Error: fallo de red' },
  { id: '3', name: 'notas.txt', state: 'done', progress: 1, statusText: 'Listo' },
];

function tray(on = { pause: vi.fn(), resume: vi.fn(), retry: vi.fn(), cancel: vi.fn(), dismiss: vi.fn(), clear: vi.fn() }) {
  return {
    on,
    ui: <UploadTray items={items} summary="1 en curso · 3 en total" announcement="«notas.txt» se subió." labels={labels}
      onPause={on.pause} onResume={on.resume} onRetry={on.retry} onCancel={on.cancel} onDismiss={on.dismiss} onClearFinished={on.clear} />,
  };
}

describe('UploadTray', () => {
  it('is a labelled region with per-file controls and a polite announcement', async () => {
    const { on, ui } = tray();
    const { container } = render(ui);
    expect(screen.getByRole('region', { name: 'Bandeja de subidas' })).toBeInTheDocument();
    expect(screen.getByRole('progressbar', { name: 'clase.mp4' })).toHaveAttribute('aria-valuenow', '42');
    expect(screen.getByText('«notas.txt» se subió.')).toHaveAttribute('aria-live', 'polite');
    await userEvent.click(screen.getByRole('button', { name: 'Pausar «clase.mp4»' }));
    expect(on.pause).toHaveBeenCalledWith('1');
    await userEvent.click(screen.getByRole('button', { name: 'Reintentar «guia.pdf»' }));
    expect(on.retry).toHaveBeenCalledWith('2');
    await userEvent.click(screen.getByRole('button', { name: 'Quitar «notas.txt» de la lista' }));
    expect(on.dismiss).toHaveBeenCalledWith('3');
    await userEvent.click(screen.getByRole('button', { name: 'Limpiar terminadas' }));
    expect(on.clear).toHaveBeenCalled();
    expect(screen.queryByRole('button', { name: 'Pausar «guia.pdf»' })).toBeNull();
    await expectNoA11yViolations(container);
  });

  it('collapses with its button or Escape and returns the focus to the toggle', async () => {
    render(tray().ui);
    await userEvent.click(screen.getByRole('button', { name: 'Contraer la bandeja' }));
    expect(screen.getByRole('button', { name: 'Expandir la bandeja' })).toHaveAttribute('aria-expanded', 'false');
    expect(screen.getByText('guia.pdf')).not.toBeVisible();
    await userEvent.click(screen.getByRole('button', { name: 'Expandir la bandeja' }));
    screen.getByRole('button', { name: 'Cancelar «clase.mp4»' }).focus();
    await userEvent.keyboard('{Escape}');
    expect(screen.getByRole('button', { name: 'Expandir la bandeja' })).toHaveFocus();
  });
});

describe('DropZone', () => {
  it('accepts dropped files and links, ignores internal drags and hints while dragging', () => {
    const onFiles = vi.fn();
    const onText = vi.fn();
    render(<DropZone label="Suelta para agregar a «Unidad 1»" onFiles={onFiles} onText={onText}><p>Contenido</p></DropZone>);
    const zone = screen.getByText('Contenido');
    const file = new File(['x'], 'guia.pdf', { type: 'application/pdf' });
    fireEvent.dragEnter(zone, { dataTransfer: { types: ['Files'], files: [file] } });
    expect(screen.getByText('Suelta para agregar a «Unidad 1»')).toBeInTheDocument();
    fireEvent.drop(zone, { dataTransfer: { types: ['Files'], files: [file], getData: () => '' } });
    expect(onFiles).toHaveBeenCalledWith([file]);
    expect(screen.queryByText('Suelta para agregar a «Unidad 1»')).toBeNull();
    fireEvent.drop(zone, { dataTransfer: { types: ['text/uri-list'], files: [], getData: (t: string) => (t === 'text/uri-list' ? 'https://youtu.be/dQw4w9WgXcQ' : '') } });
    expect(onText).toHaveBeenCalledWith('https://youtu.be/dQw4w9WgXcQ');
    fireEvent.drop(zone, { dataTransfer: { types: ['application/x-aulas-sortable-items'], files: [], getData: () => '{}' } });
    expect(onFiles).toHaveBeenCalledTimes(1);
    expect(onText).toHaveBeenCalledTimes(1);
  });

  it('pastes links and files unless the focus is in a text field', () => {
    const onFiles = vi.fn();
    const onText = vi.fn();
    render(<DropZone label="Suelta" onFiles={onFiles} onText={onText}><button type="button">Acciones</button><input aria-label="Campo" /></DropZone>);
    fireEvent.paste(screen.getByRole('button', { name: 'Acciones' }), { clipboardData: { files: [], getData: () => 'https://example.org/libro' } });
    expect(onText).toHaveBeenCalledWith('https://example.org/libro');
    fireEvent.paste(screen.getByRole('textbox', { name: 'Campo' }), { clipboardData: { files: [], getData: () => 'https://example.org/otro' } });
    expect(onText).toHaveBeenCalledTimes(1);
  });
});
```

- [ ] **Step 2: Ejecutarlo y ver que falla**

Run: `cd frontend && pnpm vitest run src/components/ui/__tests__/upload-tray.test.tsx`
Expected: FAIL — `UploadTray` no se exporta de `@/components/ui` (elemento inválido).

- [ ] **Step 3: Implementación mínima**

`src/components/ui/drop-zone.tsx`:

```tsx
'use client';
import { useRef, useState, type ClipboardEvent, type DragEvent, type ReactNode } from 'react';
import { cn } from '@/lib/utils/cn';

export interface DropZoneProps { onFiles: (files: File[]) => void; onText?: (text: string) => void; label: string; disabled?: boolean; children: ReactNode; className?: string }

const isEditable = (el: EventTarget | null) =>
  el instanceof HTMLElement && (el.isContentEditable || el.tagName === 'INPUT' || el.tagName === 'TEXTAREA' || el.tagName === 'SELECT');

/**
 * Zona que acepta archivos (y, con `onText`, enlaces) soltados o pegados. Solo reacciona a arrastres con archivos o texto, nunca a
 * los arrastres internos de `SortableList` (tipos propios). El aviso es decorativo: el teclado tiene su alternativa (un menú).
 */
export function DropZone({ onFiles, onText, label, disabled, children, className }: DropZoneProps) {
  const [active, setActive] = useState(false);
  const depth = useRef(0);
  const accepts = (e: DragEvent) => {
    if (disabled) return false;
    const types = Array.from(e.dataTransfer?.types ?? []);
    return types.includes('Files') || (Boolean(onText) && (types.includes('text/uri-list') || types.includes('text/plain')));
  };
  return (
    <div className={cn('relative', className)}
      onDragEnter={(e) => { if (!accepts(e)) return; e.preventDefault(); depth.current += 1; setActive(true); }}
      onDragOver={(e) => { if (!accepts(e)) return; e.preventDefault(); e.dataTransfer.dropEffect = 'copy'; }}
      onDragLeave={(e) => { if (!accepts(e)) return; depth.current = Math.max(0, depth.current - 1); if (depth.current === 0) setActive(false); }}
      onDrop={(e) => {
        if (!accepts(e)) return;
        e.preventDefault();
        depth.current = 0;
        setActive(false);
        const files = Array.from(e.dataTransfer.files ?? []);
        if (files.length) { onFiles(files); return; }
        const text = e.dataTransfer.getData('text/uri-list') || e.dataTransfer.getData('text/plain');
        if (text && onText) onText(text);
      }}
      onPaste={(e: ClipboardEvent<HTMLDivElement>) => {
        if (disabled || isEditable(e.target)) return;
        const files = Array.from(e.clipboardData?.files ?? []);
        if (files.length) { e.preventDefault(); onFiles(files); return; }
        const text = e.clipboardData?.getData('text/plain') ?? '';
        if (text && onText) { e.preventDefault(); onText(text); }
      }}>
      {children}
      {active ? (
        <div aria-hidden className="pointer-events-none absolute inset-0 z-10 grid place-items-center rounded-lg border-2 border-dashed border-accent bg-accent-soft/80 text-sm font-medium text-fg-primary animate-in fade-in-0 duration-150 motion-reduce:animate-none">
          {label}
        </div>
      ) : null}
    </div>
  );
}
```

`src/components/ui/upload-tray.tsx`:

```tsx
'use client';
import { ChevronDown, Pause, Play, RotateCcw, X } from 'lucide-react';
import { useId, useRef, useState, type KeyboardEvent } from 'react';
import { cn } from '@/lib/utils/cn';
import { Button } from './button';
import { IconButton } from './icon-button';
import { ProgressBar } from './progress-bar';

export type UploadTrayState = 'queued' | 'uploading' | 'paused' | 'processing' | 'done' | 'failed' | 'canceled';
export interface UploadTrayItem { id: string; name: string; state: UploadTrayState; progress: number; statusText: string; pausable?: boolean }
export interface UploadTrayLabels {
  region: string; title: string; collapse: string; expand: string; clearFinished: string;
  pause: (name: string) => string; resume: (name: string) => string; retry: (name: string) => string;
  cancel: (name: string) => string; dismiss: (name: string) => string;
}
export interface UploadTrayProps {
  items: readonly UploadTrayItem[]; summary: string; announcement: string; labels: UploadTrayLabels;
  onPause: (id: string) => void; onResume: (id: string) => void; onRetry: (id: string) => void; onCancel: (id: string) => void;
  onDismiss: (id: string) => void; onClearFinished: () => void; defaultCollapsed?: boolean; className?: string;
}

const LIVE: ReadonlySet<UploadTrayState> = new Set(['queued', 'uploading', 'paused', 'processing']);
const ICON = { 'aria-hidden': true, strokeWidth: 1.75 } as const;

/** Bandeja de subidas (spec §6): progreso, pausa/reanudar, reintento y cancelar por archivo; anuncia solo los cambios de estado. */
export function UploadTray({ items, summary, announcement, labels, onPause, onResume, onRetry, onCancel, onDismiss, onClearFinished, defaultCollapsed = false, className }: UploadTrayProps) {
  const [collapsed, setCollapsed] = useState(defaultCollapsed);
  const toggle = useRef<HTMLButtonElement>(null);
  const listId = useId();
  const finished = items.some((i) => !LIVE.has(i.state));
  const onKeyDown = (e: KeyboardEvent<HTMLElement>) => {
    if (e.key !== 'Escape' || collapsed) return;
    e.stopPropagation();
    setCollapsed(true);
    toggle.current?.focus();
  };
  return (
    <section aria-label={labels.region} onKeyDown={onKeyDown}
      className={cn('fixed bottom-6 right-6 z-40 grid w-[min(24rem,calc(100vw-2rem))] gap-4 rounded-xl border border-border-subtle bg-bg-elevated p-6 shadow-xl animate-in fade-in-0 slide-in-from-bottom-2 duration-200 ease-out motion-reduce:animate-none', className)}>
      <div className="flex items-center gap-4">
        <div className="grid min-w-0 flex-1 gap-1">
          <h2 className="text-sm font-semibold text-fg-primary">{labels.title}</h2>
          <p className="truncate text-xs text-fg-muted">{summary}</p>
        </div>
        {finished ? <Button variant="ghost" size="sm" onClick={onClearFinished}>{labels.clearFinished}</Button> : null}
        <IconButton ref={toggle} label={collapsed ? labels.expand : labels.collapse} variant="ghost" size="sm" aria-expanded={!collapsed} aria-controls={listId}
          onClick={() => setCollapsed((c) => !c)}>
          <ChevronDown {...ICON} className={cn('transition-transform duration-200 ease-out motion-reduce:transition-none', collapsed && 'rotate-180')} />
        </IconButton>
      </div>
      <ul id={listId} hidden={collapsed} className="grid max-h-[50dvh] gap-5 overflow-y-auto">
        {items.map((item) => (
          <li key={item.id} className="grid gap-2" data-state={item.state}>
            <div className="flex items-center gap-2">
              <span className="min-w-0 flex-1 truncate text-sm font-medium text-fg-primary">{item.name}</span>
              {item.state === 'uploading' && item.pausable
                ? <IconButton label={labels.pause(item.name)} variant="ghost" size="sm" onClick={() => onPause(item.id)}><Pause {...ICON} /></IconButton> : null}
              {item.state === 'paused'
                ? <IconButton label={labels.resume(item.name)} variant="ghost" size="sm" onClick={() => onResume(item.id)}><Play {...ICON} /></IconButton> : null}
              {item.state === 'failed'
                ? <IconButton label={labels.retry(item.name)} variant="ghost" size="sm" onClick={() => onRetry(item.id)}><RotateCcw {...ICON} /></IconButton> : null}
              {LIVE.has(item.state)
                ? <IconButton label={labels.cancel(item.name)} variant="ghost" size="sm" onClick={() => onCancel(item.id)}><X {...ICON} /></IconButton>
                : <IconButton label={labels.dismiss(item.name)} variant="ghost" size="sm" onClick={() => onDismiss(item.id)}><X {...ICON} /></IconButton>}
            </div>
            {item.state === 'uploading' || item.state === 'paused' || item.state === 'processing'
              ? <ProgressBar value={item.progress * 100} label={item.name} tone={item.state === 'paused' ? 'info' : 'accent'} /> : null}
            <p className={cn('text-xs', item.state === 'failed' ? 'text-status-danger-fg' : 'text-fg-muted')}>{item.statusText}</p>
          </li>
        ))}
      </ul>
      <p className="sr-only" aria-live="polite" aria-atomic="true">{announcement}</p>
    </section>
  );
}
```

`ui/index.ts`, al final:

```ts
export * from './drop-zone';
export * from './upload-tray';
```

`design/registry.tsx`: demos

```tsx
function DropZoneDemo() {
  const [last, setLast] = useState('nada todavía');
  return (
    <UI.DropZone label="Suelta para agregar" onFiles={(files) => setLast(files.map((f) => f.name).join(', '))} onText={setLast}>
      <div className="grid min-h-12 place-items-center rounded-lg border border-dashed border-border-default p-6 text-sm text-fg-muted">
        Arrastra archivos o un enlace aquí · último: {last}
      </div>
    </UI.DropZone>
  );
}

const TRAY_LABELS: UI.UploadTrayLabels = {
  region: 'Bandeja de subidas', title: 'Subidas', collapse: 'Contraer la bandeja', expand: 'Expandir la bandeja', clearFinished: 'Limpiar terminadas',
  pause: (n) => `Pausar «${n}»`, resume: (n) => `Reanudar «${n}»`, retry: (n) => `Reintentar «${n}»`, cancel: (n) => `Cancelar «${n}»`,
  dismiss: (n) => `Quitar «${n}» de la lista`,
};
```

y en `GALLERY`:

```tsx
  { group: 'Formularios', name: 'DropZone', render: () => <DropZoneDemo /> },
  { group: 'Superficies', name: 'UploadTray', render: () => (
    <UI.UploadTray className="static w-full max-w-sm" summary="2 en curso · 4 en total" announcement="" labels={TRAY_LABELS}
      onPause={() => {}} onResume={() => {}} onRetry={() => {}} onCancel={() => {}} onDismiss={() => {}} onClearFinished={() => {}}
      items={[
        { id: '1', name: 'clase-01.mp4', state: 'uploading', progress: 0.42, statusText: 'Subiendo 42 %', pausable: true },
        { id: '2', name: 'clase-02.mp4', state: 'paused', progress: 0.1, statusText: 'En pausa · 10 %', pausable: true },
        { id: '3', name: 'guia.pdf', state: 'failed', progress: 0.3, statusText: 'Error: fallo de red' },
        { id: '4', name: 'notas.txt', state: 'done', progress: 1, statusText: 'Listo' },
      ]} />
  ) },
```

- [ ] **Step 4: Ejecutar y ver que pasa**

Run: `cd frontend && pnpm vitest run src/components/ui src/design && pnpm lint && pnpm typecheck`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add frontend/src/components/ui frontend/src/design/registry.tsx
git commit -m "feat(frontend): DropZone y UploadTray accesibles en el sistema de diseño

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 14: `SortableList` — pasar con el teclado a la sección vecina

**Files:**
- Modify: `frontend/src/components/ui/sortable-list.tsx` (tipos, prop `adjacent`, teclado, foco tras el cambio de lista)
- Modify: `frontend/src/components/ui/__tests__/sortable-list.test.tsx` (test nuevo)
- Modify: `frontend/src/app/tenant/(app)/courses/[id]/content/sort-labels.ts` (`movedToList`)
- Modify: `frontend/src/app/tenant/(app)/courses/[id]/content/section-items.tsx` (pasa `adjacent`)

**Interfaces:**
- Consumes: `SortableList`, `SortableLabels` (Plan 1, Task 19); `useSortLabels` (Plan 1, Task 20); clave `material.dndMovedToSection` (Task 11).
- Produces: `SortableLabels.movedToList?: (title, list, position, total) => string`; `interface AdjacentList { id: string; title: string; size: number }`; prop `adjacent?: { previous?: AdjacentList; next?: AdjacentList }`. Con un elemento tomado en el borde, ↑ lo lleva al **final** de la lista anterior y ↓ al **principio** de la siguiente: una sola llamada a `onMove(id, listaVecina, índice)`, anuncio y foco en su asa en la lista nueva. Sin `adjacent`, el comportamiento de la Fase 1 no cambia.

- [ ] **Step 1: Escribir el test que falla**

En `sortable-list.test.tsx` (añade `within` al import de `@/test/render`):

```tsx
  it('crosses to the neighbouring list with the keyboard at the edge and keeps the focus on the handle', async () => {
    function TwoLists() {
      const [lists, setLists] = useState({ a: [{ id: 'x', title: 'Equis' }], b: [{ id: 'y', title: 'Ye' }] });
      const move = (id: string, to: string, index: number) => setLists((l) => {
        const item = [...l.a, ...l.b].find((i) => i.id === id)!;
        const next = { a: l.a.filter((i) => i.id !== id), b: l.b.filter((i) => i.id !== id) };
        next[to as 'a' | 'b'].splice(index, 0, item);
        return next;
      });
      const withMoved: SortableLabels = { ...labels, movedToList: (t, list, p, n) => `«${t}» movido a «${list}», posición ${p} de ${n}.` };
      return (
        <>
          <SortableList listId="a" group="items" items={lists.a} getTitle={(i) => i.title} labels={withMoved} ariaLabel="Lista A" onMove={move}
            adjacent={{ next: { id: 'b', title: 'B', size: lists.b.length } }} renderItem={(i, h) => <div>{h}{i.title}</div>} />
          <SortableList listId="b" group="items" items={lists.b} getTitle={(i) => i.title} labels={withMoved} ariaLabel="Lista B" onMove={move}
            adjacent={{ previous: { id: 'a', title: 'A', size: lists.a.length } }} renderItem={(i, h) => <div>{h}{i.title}</div>} />
        </>
      );
    }
    render(<TwoLists />);
    screen.getByRole('button', { name: 'Reordenar «Ye»' }).focus();
    await userEvent.keyboard(' {ArrowUp}');
    expect(within(screen.getByRole('list', { name: 'Lista A' })).getAllByRole('listitem').map((li) => li.textContent)).toEqual(['Equis', 'Ye']);
    expect(screen.getByText('«Ye» movido a «A», posición 2 de 2.')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Reordenar «Ye»' })).toHaveFocus();
  });
```

- [ ] **Step 2: Ejecutarlo y ver que falla**

Run: `cd frontend && pnpm vitest run src/components/ui/__tests__/sortable-list.test.tsx`
Expected: FAIL — la lista A sigue con `['Equis']` (sin `adjacent`, ↑ en el borde no hace nada).

- [ ] **Step 3: Implementación mínima**

`sortable-list.tsx`:

1. En `SortableLabels` añade:

```ts
  /** Opcional: anuncio al pasar con el teclado a la lista vecina (si falta, se usa `dropped`). */
  movedToList?: (title: string, list: string, position: number, total: number) => string;
```

2. Tras `SortableLabels`:

```ts
export interface AdjacentList { id: string; title: string; size: number }
```

3. En `SortableListProps<T>` añade `adjacent?: { previous?: AdjacentList; next?: AdjacentList };` y recíbelo en la desestructuración del componente.

4. Antes del componente (módulo):

```ts
/** Asa que debe recibir el foco cuando su elemento llegue a otra lista (cambio de sección con el teclado). */
const handoff: { focusId: string | null } = { focusId: null };
```

5. Junto al efecto de foco existente:

```ts
  useEffect(() => {
    const id = handoff.focusId;
    if (!id) return;
    const el = handles.current.get(id);
    if (!el) return;
    handoff.focusId = null;
    el.focus();
  }, [items]);
```

6. En `onHandleKey`, sustituye la rama `if (e.key === 'ArrowUp' || e.key === 'ArrowDown') { … }` por:

```ts
    if (e.key === 'ArrowUp' || e.key === 'ArrowDown') {
      e.preventDefault();
      const up = e.key === 'ArrowUp';
      const next = Math.max(0, Math.min(total - 1, grabbed.index + (up ? -1 : 1)));
      const neighbour = up ? adjacent?.previous : adjacent?.next;
      if (next === grabbed.index && neighbour) {
        const g = grabbed;
        const toIndex = up ? neighbour.size : 0;
        setGrabbed(null);
        handoff.focusId = g.id;
        setAnnouncement(labels.movedToList
          ? labels.movedToList(title, neighbour.title, toIndex + 1, neighbour.size + 1)
          : labels.dropped(title, toIndex + 1, neighbour.size + 1));
        onMove(g.id, neighbour.id, toIndex);
        return;
      }
      if (next !== grabbed.index) {
        setGrabbed({ ...grabbed, index: next });
        setAnnouncement(labels.moved(title, next + 1, total));
      }
    }
```

`sort-labels.ts`, dentro del objeto:

```ts
    movedToList: (title: string, section: string, position: number, total: number) => t('dndMovedToSection', { title, section, position, total }),
```

`section-items.tsx`: antes del `return`, calcula las secciones vecinas y pásalas a `SortableList`:

```tsx
  const index = sections.findIndex((s) => s.id === section.id);
  const neighbour = (s: MaterialSectionDto | undefined) => (s ? { id: s.id, title: s.title, size: s.items.length } : undefined);
  const adjacent = { previous: neighbour(sections[index - 1]), next: neighbour(sections[index + 1]) };
```

```tsx
    <SortableList listId={section.id} group="items" adjacent={adjacent} /* …resto de props sin cambios… */ />
```

- [ ] **Step 4: Ejecutar y ver que pasa**

Run: `cd frontend && pnpm vitest run src/components/ui "src/app/tenant/(app)/courses/[id]/content" && pnpm lint && pnpm typecheck`
Expected: PASS (los tests de la Fase 1 siguen verdes: sin vecina, el borde no hace nada).

- [ ] **Step 5: Commit**

```bash
git add frontend/src/components/ui/sortable-list.tsx frontend/src/components/ui/__tests__/sortable-list.test.tsx \
  "frontend/src/app/tenant/(app)/courses/[id]/content/sort-labels.ts" "frontend/src/app/tenant/(app)/courses/[id]/content/section-items.tsx"
git commit -m "feat(frontend): reordenar con el teclado también entre secciones vecinas

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 15: Adaptador de archivos, store de subidas y planificación del lote

**Files:**
- Create: `frontend/src/lib/material/file-upload-task.ts`, `frontend/src/lib/material/file-upload-task.test.ts`
- Create: `frontend/src/lib/material/upload-store.ts`, `frontend/src/lib/material/upload-store.test.ts`
- Create: `frontend/src/lib/material/batch.ts`, `frontend/src/lib/material/batch.test.ts`

**Interfaces:**
- Consumes: CONTRATO `UploadState`, `UploadTask`, `createVideoUploadTask` (`./upload-task`, Fase 2); `uploadMaterialFile` (Fase 1); `isApiError`; `classifyUrl`, `contentTypeOf`, `isAllowedMaterialType`, `isVideoFile`, `titleFromFilename` (Fase 1); `MaterialQuotaDto`.
- Produces:
  - `createFileUploadTask(args: { courseId: string; sectionId: string; file: File; title?: string; upload?: typeof uploadMaterialFile }): UploadTask` (`kind: 'file'`; pausa = aborta el PUT y reanudar empieza de nuevo; `processing` mientras se crea el ítem; `error` = código: `QUOTA_EXCEEDED`, `UPLOAD_TOO_LARGE`, `ASSET_INVALID`, `STORAGE_FAILED`, `NETWORK`…); `uploadErrorCode(e: unknown): string`.
  - `upload-store.ts`: `UploadKind`, `UploadRequest { courseId; sectionId; file; kind; title? }`, `UploadEntry { id; courseId; sectionId; name; kind; sizeBytes; state; progress; error?; itemId }`, `UploadEvent { seq; type: 'done' | 'failed' | 'canceled'; name; courseId; error? }`, `UploadSnapshot { entries; active; lastEvent }`, `UploadStore { enqueue; pause; resume; retry; cancel; dismiss; clearFinished; subscribe; getSnapshot }`, `UPLOAD_CONCURRENCY = 3`, `createUploadStore(deps?: { startVideo?; startFile?; concurrency?; target? })`, `getUploadStore()` (singleton del navegador).
  - `batch.ts`: `MAX_FILES_PER_DROP = 100`, `MAX_DROPPED_TEXT = 2048`, `QuotaLike`, `RejectReason = 'type' | 'tooLarge' | 'quota' | 'tooMany'`, `PlannedUpload { file; kind; title }`, `Rejected { file; reason; limitBytes? }`, `DropPlan { accepted; rejected }`, `planDrop(files, quota)`, `DroppedText`, `classifyDroppedText(raw)`.

- [ ] **Step 1: Comprobar el CONTRATO de la Fase 2**

Run: `cd frontend && grep -n "export type UploadState\|export interface UploadTask\|export function createVideoUploadTask" src/lib/material/upload-task.ts`
Expected: las tres líneas. Si el archivo no existe, **detente**: esta tarea depende del Plan 2.

- [ ] **Step 2: Escribir los tests que fallan**

`file-upload-task.test.ts`:

```ts
import { ApiError } from '@/lib/api/problem';
import type { MaterialItemDto } from '@/lib/api/types';
import { createFileUploadTask } from './file-upload-task';

type Upload = NonNullable<Parameters<typeof createFileUploadTask>[0]['upload']>;

function deferredUpload() {
  const calls: { signal?: AbortSignal; onProgress?: (p: number) => void; resolve: (i: MaterialItemDto) => void; reject: (e: unknown) => void }[] = [];
  const upload: Upload = (opts) => new Promise((resolve, reject) => { calls.push({ signal: opts.signal, onProgress: opts.onProgress, resolve, reject }); });
  return { upload, calls };
}

const file = new File(['%PDF'], 'guia.pdf', { type: 'application/pdf' });

describe('createFileUploadTask', () => {
  it('reports progress and finishes with the created item', async () => {
    const { upload, calls } = deferredUpload();
    const task = createFileUploadTask({ courseId: 'c1', sectionId: 's1', file, upload });
    const seen: string[] = [];
    task.subscribe((t) => seen.push(`${t.state}:${t.progress}`));
    expect(task.kind).toBe('file');
    expect(task.state).toBe('uploading');
    calls[0]!.onProgress?.(50);
    calls[0]!.onProgress?.(99);
    calls[0]!.resolve({ id: 'i1' } as MaterialItemDto);
    await vi.waitFor(() => expect(task.state).toBe('done'));
    expect(task.itemId).toBe('i1');
    expect(task.progress).toBe(1);
    expect(seen).toContain('uploading:0.5');
    expect(seen).toContain('processing:0.99');
  });

  it('maps API and storage failures to codes and retries from scratch', async () => {
    const { upload, calls } = deferredUpload();
    const task = createFileUploadTask({ courseId: 'c1', sectionId: 's1', file, upload });
    calls[0]!.reject(new ApiError(409, 'QUOTA_EXCEEDED', 'x'));
    await vi.waitFor(() => expect(task.state).toBe('failed'));
    expect(task.error).toBe('QUOTA_EXCEEDED');
    task.retry();
    expect(calls).toHaveLength(2);
    expect(task.state).toBe('uploading');
    calls[1]!.reject(new Error('upload failed: 500'));
    await vi.waitFor(() => expect(task.error).toBe('STORAGE_FAILED'));
  });

  it('pausing aborts the PUT, resuming starts again and cancel is final', async () => {
    const { upload, calls } = deferredUpload();
    const task = createFileUploadTask({ courseId: 'c1', sectionId: 's1', file, upload });
    task.pause();
    expect(calls[0]!.signal?.aborted).toBe(true);
    expect(task.state).toBe('paused');
    calls[0]!.reject(new DOMException('Aborted', 'AbortError'));
    await Promise.resolve();
    expect(task.state).toBe('paused');
    task.resume();
    expect(calls).toHaveLength(2);
    task.cancel();
    expect(calls[1]!.signal?.aborted).toBe(true);
    expect(task.state).toBe('canceled');
    task.retry();
    task.resume();
    expect(calls).toHaveLength(2);
  });
});
```

`upload-store.test.ts`:

```ts
import { createUploadStore, type UploadRequest } from './upload-store';
import type { UploadState, UploadTask } from './upload-task';

class FakeTask implements UploadTask {
  readonly id = crypto.randomUUID();
  itemId: string | null = null;
  state: UploadState = 'uploading';
  progress = 0;
  error?: string;
  private listeners = new Set<(t: UploadTask) => void>();
  constructor(readonly file: File, readonly kind: 'video' | 'file') {}
  private emit(patch: Partial<Pick<FakeTask, 'state' | 'progress' | 'error' | 'itemId'>>) { Object.assign(this, patch); for (const l of this.listeners) l(this); }
  setProgress(p: number) { this.emit({ progress: p }); }
  finish() { this.emit({ state: 'done', progress: 1, itemId: `item-${this.file.name}` }); }
  fail(code: string) { this.emit({ state: 'failed', error: code }); }
  pause() { this.emit({ state: 'paused' }); }
  resume() { this.emit({ state: 'uploading' }); }
  cancel() { this.emit({ state: 'canceled' }); }
  retry() { this.emit({ state: 'uploading', error: undefined }); }
  subscribe(l: (t: UploadTask) => void) { this.listeners.add(l); return () => { this.listeners.delete(l); }; }
}

function setup() {
  const started: FakeTask[] = [];
  const target = new EventTarget();
  const store = createUploadStore({
    startFile: ({ file }) => { const t = new FakeTask(file, 'file'); started.push(t); return t; },
    startVideo: async ({ file }) => { const t = new FakeTask(file, 'video'); started.push(t); return t; },
    target: target as unknown as Window,
  });
  return { store, started, target };
}

const req = (name: string, kind: 'video' | 'file' = 'file'): UploadRequest => ({ courseId: 'c1', sectionId: 's1', file: new File(['x'], name), kind });
const flush = () => new Promise((r) => setTimeout(r, 0));

describe('upload store', () => {
  it('runs at most three uploads at a time with thirty files', async () => {
    const { store, started } = setup();
    store.enqueue(Array.from({ length: 30 }, (_, i) => req(`f${i}.pdf`)));
    await flush();
    expect(started).toHaveLength(3);
    expect(store.getSnapshot().entries.filter((e) => e.state === 'queued')).toHaveLength(27);
    started[0]!.finish();
    await flush();
    expect(started).toHaveLength(4);
    started[1]!.fail('QUOTA_EXCEEDED');                    // un fallo no detiene el resto
    await flush();
    expect(started).toHaveLength(5);
    expect(store.getSnapshot().entries.find((e) => e.name === 'f1.pdf')).toMatchObject({ state: 'failed', error: 'QUOTA_EXCEEDED' });
    expect(store.getSnapshot().active).toBe(28);
  });

  it('starts videos through the video factory and keeps their kind', async () => {
    const { store, started } = setup();
    store.enqueue([req('clase.mp4', 'video'), req('guia.pdf')]);
    await flush();
    expect(started.map((t) => t.kind)).toEqual(['video', 'file']);
    expect(store.getSnapshot().entries.map((e) => e.kind)).toEqual(['video', 'file']);
  });

  it('cancels queued uploads without starting them and retries failed ones', async () => {
    const { store, started } = setup();
    const ids = store.enqueue(['a', 'b', 'c', 'd'].map((n) => req(`${n}.pdf`)));
    store.cancel(ids[3]!);
    await flush();
    started.forEach((t) => t.finish());
    await flush();
    expect(started.map((t) => t.file.name)).toEqual(['a.pdf', 'b.pdf', 'c.pdf']);
    expect(store.getSnapshot().entries.find((e) => e.id === ids[3])?.state).toBe('canceled');
    const [again] = store.enqueue([req('e.pdf')]);
    await flush();
    started[3]!.fail('NETWORK');
    store.retry(again!);
    expect(store.getSnapshot().entries.find((e) => e.id === again)?.state).toBe('uploading');
  });

  it('guards beforeunload only while uploads are active', async () => {
    const { store, started, target } = setup();
    const unloadBlocked = () => { const e = new Event('beforeunload', { cancelable: true }); target.dispatchEvent(e); return e.defaultPrevented; };
    expect(unloadBlocked()).toBe(false);
    store.enqueue([req('a.pdf')]);
    expect(unloadBlocked()).toBe(true);                    // en cola ya cuenta
    await flush();
    started[0]!.pause();
    expect(unloadBlocked()).toBe(true);                    // en pausa también
    started[0]!.resume();
    started[0]!.finish();
    expect(unloadBlocked()).toBe(false);
  });

  it('emits one event per finished upload and forgets finished entries on demand', async () => {
    const { store, started } = setup();
    const [a, b] = store.enqueue([req('a.pdf'), req('b.pdf')]);
    await flush();
    started[0]!.setProgress(0.5);
    expect(store.getSnapshot().lastEvent).toBeNull();
    started[0]!.finish();
    expect(store.getSnapshot().lastEvent).toMatchObject({ seq: 1, type: 'done', name: 'a.pdf', courseId: 'c1' });
    started[1]!.fail('NETWORK');
    expect(store.getSnapshot().lastEvent).toMatchObject({ seq: 2, type: 'failed', name: 'b.pdf', error: 'NETWORK' });
    store.dismiss(a!);
    expect(store.getSnapshot().entries.map((e) => e.id)).toEqual([b]);
    store.clearFinished();
    expect(store.getSnapshot().entries).toEqual([]);
  });
});
```

`batch.test.ts`:

```ts
import { classifyDroppedText, MAX_FILES_PER_DROP, planDrop } from './batch';

const f = (name: string, size: number, type = '') => new File([new Uint8Array(size)], name, { type });
const quota = { fileBytesUsed: 0, fileBytesLimit: 10, maxFileBytes: 8 };

describe('planDrop', () => {
  it('classifies videos and documents, titles them after the file and refuses unknown types', () => {
    const plan = planDrop([f('Clase_1.mp4', 3, 'video/mp4'), f('guía-de estudio.pdf', 2, 'application/pdf'), f('virus.exe', 1, 'application/x-msdownload')], quota);
    expect(plan.accepted.map((p) => [p.file.name, p.kind, p.title])).toEqual([['Clase_1.mp4', 'video', 'Clase 1'], ['guía-de estudio.pdf', 'file', 'guía de estudio']]);
    expect(plan.rejected.map((r) => [r.file.name, r.reason])).toEqual([['virus.exe', 'type']]);
  });

  it('quota exhausted halfway: only what fits is planned', () => {
    const plan = planDrop([f('a.pdf', 4, 'application/pdf'), f('b.pdf', 4, 'application/pdf'), f('c.pdf', 4, 'application/pdf')], quota);
    expect(plan.accepted.map((p) => p.file.name)).toEqual(['a.pdf', 'b.pdf']);
    expect(plan.rejected.map((r) => [r.file.name, r.reason, r.limitBytes])).toEqual([['c.pdf', 'quota', 2]]);
  });

  it('refuses files above the per-file maximum and checks videos only when the quota knows about them', () => {
    expect(planDrop([f('grande.pdf', 9, 'application/pdf')], quota).rejected.map((r) => [r.reason, r.limitBytes])).toEqual([['tooLarge', 8]]);
    expect(planDrop([f('larga.mp4', 99, 'video/mp4')], quota).accepted).toHaveLength(1);
    const withVideo = { ...quota, videoBytesUsed: 5, videoBytesLimit: 10, maxVideoBytes: 6 };
    expect(planDrop([f('a.mp4', 7, 'video/mp4'), f('b.mp4', 6, 'video/mp4')], withVideo).rejected.map((r) => [r.file.name, r.reason]))
      .toEqual([['a.mp4', 'tooLarge'], ['b.mp4', 'quota']]);
  });

  it(`never plans more than ${MAX_FILES_PER_DROP} files per drop`, () => {
    const many = Array.from({ length: MAX_FILES_PER_DROP + 2 }, (_, i) => f(`n${i}.txt`, 0, 'text/plain'));
    const plan = planDrop(many, undefined);
    expect(plan.accepted).toHaveLength(MAX_FILES_PER_DROP);
    expect(plan.rejected.map((r) => r.reason)).toEqual(['tooMany', 'tooMany']);
  });
});

describe('classifyDroppedText', () => {
  it('turns a single link into an item and ignores long or multi-line text', () => {
    expect(classifyDroppedText(' https://youtu.be/dQw4w9WgXcQ ')).toEqual({ kind: 'youtube', url: 'https://youtu.be/dQw4w9WgXcQ' });
    expect(classifyDroppedText('#comentario\r\nhttps://example.org/libro')).toEqual({ kind: 'link', url: 'https://example.org/libro' });
    expect(classifyDroppedText('Este es un párrafo largo pegado por error')).toBeNull();
    expect(classifyDroppedText('https://a.org\nhttps://b.org')).toBeNull();
    expect(classifyDroppedText('javascript:alert(1)')).toBeNull();
    expect(classifyDroppedText(`https://e.org/${'a'.repeat(2100)}`)).toBeNull();
  });
});
```

- [ ] **Step 3: Ejecutarlos y ver que fallan**

Run: `cd frontend && pnpm vitest run src/lib/material/file-upload-task.test.ts src/lib/material/upload-store.test.ts src/lib/material/batch.test.ts`
Expected: FAIL — `Failed to resolve import "./file-upload-task"` (y `./upload-store`, `./batch`).

- [ ] **Step 4: Implementación mínima**

`src/lib/material/file-upload-task.ts`:

```ts
import { isApiError } from '@/lib/api/problem';
import { uploadMaterialFile } from './upload';
import type { UploadState, UploadTask } from './upload-task';

type Upload = typeof uploadMaterialFile;
export interface FileUploadArgs { courseId: string; sectionId: string; file: File; title?: string; upload?: Upload }

/** Código estable para la bandeja: el de la API (QUOTA_EXCEEDED…), STORAGE_FAILED si R2 rechazó el PUT, o NETWORK. */
export function uploadErrorCode(e: unknown): string {
  if (isApiError(e)) return e.code;
  if (e instanceof Error && /upload failed: \d+/.test(e.message)) return 'STORAGE_FAILED';
  return 'NETWORK';
}

/**
 * Adaptador de la subida de archivos de la Fase 1 (ticket → PUT a R2 → crear el ítem) al contrato `UploadTask` que comparte con
 * los vídeos, para que la bandeja los trate igual. Un PUT único no se puede reanudar: pausar aborta y reanudar empieza de nuevo
 * (por eso la bandeja solo ofrece «Pausar» en los vídeos). El ticket abandonado lo recoge la limpieza de la Fase 2.
 */
class FileUploadTask implements UploadTask {
  readonly id = crypto.randomUUID();
  readonly kind = 'file' as const;
  readonly file: File;
  itemId: string | null = null;
  state: UploadState = 'queued';
  progress = 0;
  error?: string;
  private controller: AbortController | null = null;
  private readonly listeners = new Set<(t: UploadTask) => void>();

  constructor(private readonly args: FileUploadArgs) {
    this.file = args.file;
  }

  start(): void {
    const controller = new AbortController();
    this.controller = controller;
    this.set({ state: 'uploading', progress: 0, error: undefined });
    const upload = this.args.upload ?? uploadMaterialFile;
    upload({
      courseId: this.args.courseId, sectionId: this.args.sectionId, file: this.file, title: this.args.title, signal: controller.signal,
      onProgress: (p) => { if (this.controller === controller) this.set({ progress: p / 100, state: p >= 99 ? 'processing' : 'uploading' }); },
    }).then(
      (item) => { if (this.controller === controller) this.set({ state: 'done', progress: 1, itemId: item.id }); },
      (e: unknown) => { if (this.controller === controller) this.set({ state: 'failed', error: uploadErrorCode(e) }); },
    );
  }

  pause(): void {
    if (this.state !== 'uploading') return;
    this.stop();
    this.set({ state: 'paused' });
  }

  resume(): void { if (this.state === 'paused') this.start(); }

  retry(): void { if (this.state === 'failed') this.start(); }

  cancel(): void {
    if (this.state === 'done' || this.state === 'canceled') return;
    this.stop();
    this.set({ state: 'canceled' });
  }

  subscribe(listener: (t: UploadTask) => void): () => void {
    this.listeners.add(listener);
    return () => { this.listeners.delete(listener); };
  }

  private stop(): void {
    const c = this.controller;
    this.controller = null;
    c?.abort();
  }

  private set(patch: Partial<Pick<FileUploadTask, 'state' | 'progress' | 'error' | 'itemId'>>): void {
    Object.assign(this, patch);
    for (const l of this.listeners) l(this);
  }
}

export function createFileUploadTask(args: FileUploadArgs): UploadTask {
  const task = new FileUploadTask(args);
  task.start();
  return task;
}
```

`src/lib/material/upload-store.ts`:

```ts
import { createFileUploadTask } from './file-upload-task';
import type { UploadState, UploadTask } from './upload-task';

export type UploadKind = 'video' | 'file';
export interface UploadRequest { courseId: string; sectionId: string; file: File; kind: UploadKind; title?: string }
export interface UploadEntry {
  readonly id: string; readonly courseId: string; readonly sectionId: string; readonly name: string; readonly kind: UploadKind;
  readonly sizeBytes: number; readonly state: UploadState; readonly progress: number; readonly error?: string; readonly itemId: string | null;
}
export interface UploadEvent { readonly seq: number; readonly type: 'done' | 'failed' | 'canceled'; readonly name: string; readonly courseId: string; readonly error?: string }
export interface UploadSnapshot { readonly entries: readonly UploadEntry[]; readonly active: number; readonly lastEvent: UploadEvent | null }
export interface UploadStore {
  enqueue(requests: readonly UploadRequest[]): string[];
  pause(id: string): void; resume(id: string): void; retry(id: string): void; cancel(id: string): void;
  dismiss(id: string): void; clearFinished(): void;
  subscribe(listener: () => void): () => void;
  getSnapshot(): UploadSnapshot;
}
type TaskArgs = { courseId: string; sectionId: string; file: File; title?: string };
type UnloadTarget = Pick<Window, 'addEventListener' | 'removeEventListener'>;
export interface UploadStoreDeps {
  startVideo?: (args: TaskArgs) => Promise<UploadTask>;
  startFile?: (args: TaskArgs) => UploadTask;
  concurrency?: number;
  /** Dónde se registra `beforeunload` (por defecto `window`; `null` en tests o SSR). */
  target?: UnloadTarget | null;
}

export const UPLOAD_CONCURRENCY = 3;
const ACTIVE: ReadonlySet<UploadState> = new Set(['queued', 'uploading', 'paused', 'processing']);
const RUNNING: ReadonlySet<UploadState> = new Set(['uploading', 'processing']);
const FINAL: ReadonlySet<UploadState> = new Set(['done', 'failed', 'canceled']);

interface Slot { entry: UploadEntry; file: File; title?: string; task: UploadTask | null; starting: boolean; unsubscribe?: () => void }

/**
 * Cola de subidas del navegador (bandeja, spec §6): como mucho `concurrency` a la vez, cada una envuelve un `UploadTask` (vídeo:
 * TUS de la Fase 2, cargado con import() al primer vídeo; archivo: adaptador de la Fase 1). Vive fuera de React: sigue al navegar
 * por la aplicación, y protege el cierre de la pestaña con `beforeunload` mientras haya algo activo (en cola, subiendo, en pausa
 * o procesando).
 */
export function createUploadStore(deps: UploadStoreDeps = {}): UploadStore {
  const startVideo = deps.startVideo ?? (async (a: TaskArgs) => (await import('./upload-task')).createVideoUploadTask(a));
  const startFile = deps.startFile ?? ((a: TaskArgs) => createFileUploadTask(a));
  const concurrency = deps.concurrency ?? UPLOAD_CONCURRENCY;
  const target: UnloadTarget | null = deps.target === undefined ? (typeof window === 'undefined' ? null : window) : deps.target;
  const slots: Slot[] = [];
  const listeners = new Set<() => void>();
  let snapshot: UploadSnapshot = { entries: [], active: 0, lastEvent: null };
  let seq = 0;
  let guarded = false;
  const onBeforeUnload = (e: Event) => {
    e.preventDefault();                                            // navegadores actuales: basta para mostrar el aviso
    try { (e as BeforeUnloadEvent).returnValue = ''; } catch { /* navegadores antiguos lo necesitan; algunos entornos no lo admiten */ }
  };

  function publish(event?: Omit<UploadEvent, 'seq'>) {
    const entries = slots.map((s) => s.entry);
    const active = entries.filter((e) => ACTIVE.has(e.state)).length;
    snapshot = { entries, active, lastEvent: event ? { ...event, seq: ++seq } : snapshot.lastEvent };
    if (target && active > 0 && !guarded) { target.addEventListener('beforeunload', onBeforeUnload); guarded = true; }
    if (target && active === 0 && guarded) { target.removeEventListener('beforeunload', onBeforeUnload); guarded = false; }
    for (const l of listeners) l();
  }

  function sync(slot: Slot, task: UploadTask) {
    const before = slot.entry.state;
    slot.entry = { ...slot.entry, state: task.state, progress: task.progress, error: task.error, itemId: task.itemId };
    const finished = before !== task.state && FINAL.has(task.state);
    publish(finished ? { type: task.state as UploadEvent['type'], name: slot.entry.name, courseId: slot.entry.courseId, error: task.error } : undefined);
    pump();
  }

  function pump() {
    let running = slots.filter((s) => s.starting || (s.task !== null && RUNNING.has(s.task.state))).length;
    for (const slot of slots) {
      if (running >= concurrency) return;
      if (slot.task || slot.starting || slot.entry.state !== 'queued') continue;
      running += 1;
      start(slot);
    }
  }

  function start(slot: Slot) {
    slot.starting = true;
    const args: TaskArgs = { courseId: slot.entry.courseId, sectionId: slot.entry.sectionId, file: slot.file, title: slot.title };
    Promise.resolve()
      .then(() => (slot.entry.kind === 'video' ? startVideo(args) : startFile(args)))
      .then((task) => {
        slot.starting = false;
        if (slot.entry.state === 'canceled') { task.cancel(); return; }
        slot.task = task;
        slot.unsubscribe = task.subscribe((t) => sync(slot, t));
        sync(slot, task);
      })
      .catch((e: unknown) => {
        slot.starting = false;
        slot.entry = { ...slot.entry, state: 'failed', error: e instanceof Error && e.message ? e.message : 'NETWORK' };
        publish({ type: 'failed', name: slot.entry.name, courseId: slot.entry.courseId, error: slot.entry.error });
        pump();
      });
  }

  const find = (id: string) => slots.find((s) => s.entry.id === id);

  return {
    enqueue(requests) {
      const ids = requests.map((r) => {
        const id = crypto.randomUUID();
        slots.push({
          entry: { id, courseId: r.courseId, sectionId: r.sectionId, name: r.file.name, kind: r.kind, sizeBytes: r.file.size, state: 'queued', progress: 0, itemId: null },
          file: r.file, title: r.title, task: null, starting: false,
        });
        return id;
      });
      publish();
      pump();
      return ids;
    },
    pause(id) { find(id)?.task?.pause(); },
    resume(id) { find(id)?.task?.resume(); },
    retry(id) {
      const s = find(id);
      if (!s) return;
      if (s.task) { s.task.retry(); return; }
      if (s.entry.state !== 'failed') return;
      s.entry = { ...s.entry, state: 'queued', error: undefined };
      publish();
      pump();
    },
    cancel(id) {
      const s = find(id);
      if (!s || FINAL.has(s.entry.state)) return;
      if (s.task) { s.task.cancel(); return; }
      s.entry = { ...s.entry, state: 'canceled' };
      publish({ type: 'canceled', name: s.entry.name, courseId: s.entry.courseId });
      pump();
    },
    dismiss(id) {
      const i = slots.findIndex((s) => s.entry.id === id);
      if (i < 0 || ACTIVE.has(slots[i]!.entry.state)) return;
      slots[i]!.unsubscribe?.();
      slots.splice(i, 1);
      publish();
    },
    clearFinished() {
      for (let i = slots.length - 1; i >= 0; i--) {
        if (ACTIVE.has(slots[i]!.entry.state)) continue;
        slots[i]!.unsubscribe?.();
        slots.splice(i, 1);
      }
      publish();
    },
    subscribe(listener) {
      listeners.add(listener);
      return () => { listeners.delete(listener); };
    },
    getSnapshot: () => snapshot,
  };
}

let singleton: UploadStore | null = null;

/** Cola única del navegador (persiste al navegar). En el servidor no se usa: el host pinta una instantánea vacía. */
export function getUploadStore(): UploadStore {
  singleton ??= createUploadStore();
  return singleton;
}
```

`src/lib/material/batch.ts`:

```ts
import type { MaterialQuotaDto } from '@/lib/api/types';
import { classifyUrl, contentTypeOf, isAllowedMaterialType, isVideoFile, titleFromFilename } from './files';

export const MAX_FILES_PER_DROP = 100;
export const MAX_DROPPED_TEXT = 2048;

/** Cuota de la Fase 1 y, si la Fase 2 los expone, los campos de vídeo (si no están, el servidor decide al pedir la subida). */
export type QuotaLike = MaterialQuotaDto & Partial<{ videoBytesUsed: number; videoBytesLimit: number; maxVideoBytes: number }>;
export type RejectReason = 'type' | 'tooLarge' | 'quota' | 'tooMany';
export interface PlannedUpload { file: File; kind: 'video' | 'file'; title: string }
export interface Rejected { file: File; reason: RejectReason; limitBytes?: number }
export interface DropPlan { accepted: PlannedUpload[]; rejected: Rejected[] }

/**
 * Clasifica lo soltado (spec §6: vídeos a Bunny, documentos a R2, título del nombre del archivo) y comprueba ANTES de subir el
 * tamaño máximo y la cuota acumulando en orden: con la cuota a punto de agotarse, entra lo que cabe y el resto se explica.
 */
export function planDrop(files: readonly File[], quota: QuotaLike | undefined): DropPlan {
  const accepted: PlannedUpload[] = [];
  const rejected: Rejected[] = [];
  let fileUsed = quota?.fileBytesUsed ?? 0;
  let videoUsed = quota?.videoBytesUsed ?? 0;
  files.forEach((file, index) => {
    if (index >= MAX_FILES_PER_DROP) { rejected.push({ file, reason: 'tooMany' }); return; }
    const title = titleFromFilename(file.name);
    if (isVideoFile(file)) {
      if (quota?.maxVideoBytes !== undefined && file.size > quota.maxVideoBytes) { rejected.push({ file, reason: 'tooLarge', limitBytes: quota.maxVideoBytes }); return; }
      if (quota?.videoBytesLimit !== undefined && videoUsed + file.size > quota.videoBytesLimit) {
        rejected.push({ file, reason: 'quota', limitBytes: Math.max(0, quota.videoBytesLimit - videoUsed) });
        return;
      }
      videoUsed += file.size;
      accepted.push({ file, kind: 'video', title });
      return;
    }
    if (!isAllowedMaterialType(contentTypeOf(file))) { rejected.push({ file, reason: 'type' }); return; }
    if (quota && file.size > quota.maxFileBytes) { rejected.push({ file, reason: 'tooLarge', limitBytes: quota.maxFileBytes }); return; }
    if (quota && fileUsed + file.size > quota.fileBytesLimit) {
      rejected.push({ file, reason: 'quota', limitBytes: Math.max(0, quota.fileBytesLimit - fileUsed) });
      return;
    }
    fileUsed += file.size;
    accepted.push({ file, kind: 'file', title });
  });
  return { accepted, rejected };
}

export type DroppedText = { kind: 'youtube' | 'link'; url: string } | null;

/** Un único enlace (text/uri-list admite comentarios «#») se convierte en ítem; un texto largo o con varias líneas se ignora. */
export function classifyDroppedText(raw: string): DroppedText {
  const lines = raw.split(/\r?\n/).map((l) => l.trim()).filter((l) => l && !l.startsWith('#'));
  if (lines.length !== 1) return null;
  const text = lines[0]!;
  if (text.length > MAX_DROPPED_TEXT || /\s/.test(text)) return null;
  const kind = classifyUrl(text);
  return kind === 'invalid' ? null : { kind, url: text };
}
```

- [ ] **Step 5: Ejecutar y ver que pasa**

Run: `cd frontend && pnpm vitest run src/lib/material && pnpm lint && pnpm typecheck`
Expected: PASS.

- [ ] **Step 6: Commit**

```bash
git add frontend/src/lib/material/file-upload-task.ts frontend/src/lib/material/file-upload-task.test.ts \
  frontend/src/lib/material/upload-store.ts frontend/src/lib/material/upload-store.test.ts \
  frontend/src/lib/material/batch.ts frontend/src/lib/material/batch.test.ts
git commit -m "feat(frontend): cola de subidas con concurrencia 3, aviso al cerrar y planificación de lotes con cuota

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 16: Bandeja flotante en el curso

**Files:**
- Create: `frontend/src/components/material/upload-tray-host.tsx`, `frontend/src/components/material/upload-tray-host.test.tsx`
- Create: `frontend/src/app/tenant/(app)/courses/[id]/layout.tsx`

**Interfaces:**
- Consumes: `getUploadStore`, `UploadStore`, `UploadEntry`, `UploadSnapshot` (Task 15); `UploadTray`, `UploadTrayItem` (Task 13, cargado con `React.lazy`); espacio i18n `uploads`; `materialKey`/`materialQuotaKey` (claves `['material', courseId]`, `['material-quota', courseId]`).
- Produces: `UploadTrayHost({ store?: UploadStore })` — no pinta nada sin subidas; traduce estados y errores; al terminar una subida refresca el material y la cuota de ese curso; layout `courses/[id]` que monta la bandeja (sigue visible al navegar por el curso).

- [ ] **Step 1: Escribir el test que falla**

`upload-tray-host.test.tsx`:

```tsx
import { createUploadStore } from '@/lib/material/upload-store';
import type { UploadState, UploadTask } from '@/lib/material/upload-task';
import { expectNoA11yViolations } from '@/test/a11y';
import { act, renderWithProviders as render, screen } from '@/test/render';
import { UploadTrayHost } from './upload-tray-host';

class FakeTask implements UploadTask {
  readonly id = crypto.randomUUID();
  itemId: string | null = null;
  state: UploadState = 'uploading';
  progress = 0;
  error?: string;
  private listeners = new Set<(t: UploadTask) => void>();
  constructor(readonly file: File, readonly kind: 'video' | 'file') {}
  private emit(patch: Partial<Pick<FakeTask, 'state' | 'progress' | 'error' | 'itemId'>>) { Object.assign(this, patch); for (const l of this.listeners) l(this); }
  setProgress(p: number) { this.emit({ progress: p }); }
  finish() { this.emit({ state: 'done', progress: 1, itemId: 'i1' }); }
  fail(code: string) { this.emit({ state: 'failed', error: code }); }
  pause() {} resume() {} cancel() {} retry() {}
  subscribe(l: (t: UploadTask) => void) { this.listeners.add(l); return () => { this.listeners.delete(l); }; }
}

describe('UploadTrayHost', () => {
  it('stays hidden without uploads and then shows progress, controls and announcements', async () => {
    const started: FakeTask[] = [];
    const store = createUploadStore({
      startFile: ({ file }) => { const t = new FakeTask(file, 'file'); started.push(t); return t; },
      startVideo: async ({ file }) => { const t = new FakeTask(file, 'video'); started.push(t); return t; },
      target: null,
    });
    const { container } = render(<UploadTrayHost store={store} />);
    expect(screen.queryByRole('region', { name: 'Bandeja de subidas' })).toBeNull();
    act(() => {
      store.enqueue([
        { courseId: 'c1', sectionId: 's1', file: new File(['x'], 'clase.mp4'), kind: 'video' },
        { courseId: 'c1', sectionId: 's1', file: new File(['x'], 'guia.pdf'), kind: 'file' },
      ]);
    });
    expect(await screen.findByRole('region', { name: 'Bandeja de subidas' })).toBeInTheDocument();
    await act(async () => { await new Promise((r) => setTimeout(r, 0)); started[0]!.setProgress(0.42); });
    expect(screen.getByText('Subiendo 42 %')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Pausar «clase.mp4»' })).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Pausar «guia.pdf»' })).toBeNull();
    await act(async () => { started[1]!.fail('QUOTA_EXCEEDED'); });
    expect(screen.getByText('Error: sin espacio en la cuota')).toBeInTheDocument();
    expect(screen.getByText('«guia.pdf» no se pudo subir.')).toBeInTheDocument();
    await act(async () => { started[0]!.finish(); });
    expect(screen.getByText('«clase.mp4» se subió.')).toBeInTheDocument();
    expect(screen.getByText(/Todo listo/)).toBeInTheDocument();
    await expectNoA11yViolations(container);
  });
});
```

- [ ] **Step 2: Ejecutarlo y ver que falla**

Run: `cd frontend && pnpm vitest run src/components/material`
Expected: FAIL — `Failed to resolve import "./upload-tray-host"`.

- [ ] **Step 3: Implementación mínima**

`src/components/material/upload-tray-host.tsx`:

```tsx
'use client';
import { useQueryClient } from '@tanstack/react-query';
import { useTranslations } from 'next-intl';
import { lazy, Suspense, useEffect, useSyncExternalStore } from 'react';
import type { UploadTrayItem } from '@/components/ui';
import { getUploadStore, type UploadEntry, type UploadSnapshot, type UploadStore } from '@/lib/material/upload-store';

/** La capa visual se descarga con la primera subida (no hace falta para que la ruta quede usable; mismo criterio que los toasts). */
const UploadTray = lazy(() => import('@/components/ui/upload-tray').then((m) => ({ default: m.UploadTray })));

const EMPTY: UploadSnapshot = { entries: [], active: 0, lastEvent: null };
const KNOWN_ERRORS = new Set(['QUOTA_EXCEEDED', 'UPLOAD_TOO_LARGE', 'MEDIA_NOT_CONFIGURED', 'ASSET_INVALID', 'STORAGE_FAILED', 'NETWORK']);
const noopSubscribe = () => () => {};
const emptySnapshot = () => EMPTY;

/** Bandeja de subidas del curso (spec §6). El estado vive en el store de módulo: sigue ahí al navegar dentro del curso. */
export function UploadTrayHost({ store }: { store?: UploadStore }) {
  const t = useTranslations('uploads');
  const qc = useQueryClient();
  const s = store ?? (typeof window === 'undefined' ? null : getUploadStore());
  const snap = useSyncExternalStore(s ? s.subscribe : noopSubscribe, s ? s.getSnapshot : emptySnapshot, emptySnapshot);
  const event = snap.lastEvent;

  useEffect(() => {
    if (event?.type !== 'done') return;
    void qc.invalidateQueries({ queryKey: ['material', event.courseId] });
    void qc.invalidateQueries({ queryKey: ['material-quota', event.courseId] });
  }, [event, qc]);

  if (!s || snap.entries.length === 0) return null;

  const reason = (code?: string) => t(code && KNOWN_ERRORS.has(code) ? `error${code}` : 'errorGeneric');
  const statusText = (e: UploadEntry): string => {
    const percent = Math.round(e.progress * 100);
    switch (e.state) {
      case 'queued': return t('stateQueued');
      case 'uploading': return t('stateUploading', { percent });
      case 'paused': return t('statePaused', { percent });
      case 'processing': return t('stateProcessing');
      case 'done': return t('stateDone');
      case 'failed': return t('stateFailed', { reason: reason(e.error) });
      case 'canceled': return t('stateCanceled');
    }
  };
  const items: UploadTrayItem[] = snap.entries.map((e) => ({ id: e.id, name: e.name, state: e.state, progress: e.progress, statusText: statusText(e), pausable: e.kind === 'video' }));
  const announcement = !event ? '' : event.type === 'done' ? t('announceDone', { name: event.name })
    : event.type === 'failed' ? t('announceFailed', { name: event.name }) : t('announceCanceled', { name: event.name });

  return (
    <Suspense fallback={null}>
      <UploadTray items={items} summary={t('summary', { active: snap.active, total: snap.entries.length })} announcement={announcement}
        labels={{
          region: t('region'), title: t('title'), collapse: t('collapse'), expand: t('expand'), clearFinished: t('clearFinished'),
          pause: (name) => t('pause', { name }), resume: (name) => t('resume', { name }), retry: (name) => t('retry', { name }),
          cancel: (name) => t('cancel', { name }), dismiss: (name) => t('dismiss', { name }),
        }}
        onPause={s.pause} onResume={s.resume} onRetry={s.retry} onCancel={s.cancel} onDismiss={s.dismiss} onClearFinished={s.clearFinished} />
    </Suspense>
  );
}
```

`src/app/tenant/(app)/courses/[id]/layout.tsx`:

```tsx
import type { ReactNode } from 'react';
import { UploadTrayHost } from '@/components/material/upload-tray-host';

/** La bandeja de subidas sigue visible al navegar por el curso (spec §6); su estado vive en un store de módulo. */
export default function CourseLayout({ children }: { children: ReactNode }) {
  return (
    <>
      {children}
      <UploadTrayHost />
    </>
  );
}
```

- [ ] **Step 4: Ejecutar y ver que pasa**

Run: `cd frontend && pnpm vitest run src/components/material "src/app/tenant/(app)/courses" && pnpm lint && pnpm typecheck`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add frontend/src/components/material "frontend/src/app/tenant/(app)/courses/[id]/layout.tsx"
git commit -m "feat(frontend): bandeja de subidas flotante que sigue al navegar por el curso

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 17: Soltar y pegar sobre una sección

**Files:**
- Create: `frontend/src/app/tenant/(app)/courses/[id]/content/use-enqueue-uploads.ts`
- Create: `frontend/src/app/tenant/(app)/courses/[id]/content/section-drop-target.tsx`
- Modify: `frontend/src/app/tenant/(app)/courses/[id]/content/add-menu.tsx` (opción «Varios archivos o vídeos…»)
- Modify: `frontend/src/app/tenant/(app)/courses/[id]/content/content-editor.tsx` (envuelve `SectionItems`)
- Create: `frontend/src/app/tenant/(app)/courses/[id]/content/content-drop.test.tsx`

**Interfaces:**
- Consumes: `planDrop`, `classifyDroppedText`, `MAX_FILES_PER_DROP`, `Rejected` (Task 15); `getUploadStore`, `UploadStore` (Task 15); `DropZone` (Task 13); `useMaterialQuota`, `MaterialActions.createLink/createYouTube` (Fase 1); `materialErrorMessage`; `formatBytes`.
- Produces: `describeRejections(rejected: readonly Rejected[], t): string`; `useEnqueueUploads(courseId: string, store?: UploadStore) → (sectionId: string, files: readonly File[]) => void`; `SectionDropTarget({ courseId, section, actions, children })`; opción de menú «Varios archivos o vídeos…» (alternativa de teclado al arrastre).

- [ ] **Step 1: Escribir el test que falla**

`content-drop.test.tsx`:

```tsx
import type { CourseMaterialDto } from '@/lib/api/types';
import { getUploadStore } from '@/lib/material/upload-store';
import { fireEvent, renderWithProviders as render, screen, userEvent, waitFor } from '@/test/render';
import { ContentEditor } from './content-editor';

vi.mock('@/lib/material/upload-store', async (importOriginal) => {
  const mod = await importOriginal<typeof import('@/lib/material/upload-store')>();
  const pending = (file: File, kind: 'video' | 'file') => ({
    id: file.name, itemId: null, file, kind, state: 'uploading' as const, progress: 0,
    pause() {}, resume() {}, cancel() {}, retry() {}, subscribe: () => () => {},
  });
  const store = mod.createUploadStore({ startFile: ({ file }) => pending(file, 'file'), startVideo: async ({ file }) => pending(file, 'video'), target: null });
  return { ...mod, getUploadStore: () => store };
});

type Call = { url: string; method: string; body?: unknown };
const material: CourseMaterialDto = { courseId: 'c1', canEdit: true, sections: [
  { id: 's1', title: 'Unidad 1', summary: '', position: 0, status: 'DRAFT', publishAt: null, visibleToStudents: false, items: [] },
] };

function mockApi(calls: Call[], quota = { fileBytesUsed: 0, fileBytesLimit: 100, maxFileBytes: 50 }) {
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
    const url = String(input);
    const method = init?.method ?? 'GET';
    calls.push({ url, method, body: init?.body ? JSON.parse(String(init.body)) : undefined });
    if (method === 'GET' && url.endsWith('/material')) return Response.json(material);
    if (method === 'GET' && url.endsWith('/material/quota')) return Response.json(quota);
    return Response.json({}, { status: method === 'POST' ? 201 : 200 });
  });
}

const f = (name: string, size: number, type: string) => new File([new Uint8Array(size)], name, { type });
const dropOn = (el: HTMLElement, dataTransfer: object) => { fireEvent.dragEnter(el, { dataTransfer }); fireEvent.drop(el, { dataTransfer }); };
const added = (before: number) => getUploadStore().getSnapshot().entries.slice(before).map((e) => [e.name, e.kind, e.sectionId]);

async function ready() {
  const list = await screen.findByRole('list', { name: 'Elementos de «Unidad 1»' });
  await screen.findByRole('meter', { name: 'Espacio de archivos de la institución' });     // la cuota ya está en caché
  return list;
}

describe('ContentEditor — soltar y pegar', () => {
  beforeEach(() => vi.restoreAllMocks());

  it('dropping files queues documents and videos and explains what was refused', async () => {
    mockApi([]);
    render(<ContentEditor courseId="c1" />);
    const list = await ready();
    const before = getUploadStore().getSnapshot().entries.length;
    dropOn(list, { types: ['Files'], getData: () => '',
      files: [f('guia.pdf', 10, 'application/pdf'), f('clase.mp4', 5, 'video/mp4'), f('virus.exe', 1, 'application/x-msdownload'), f('grande.pdf', 60, 'application/pdf')] });
    expect(added(before)).toEqual([['guia.pdf', 'file', 's1'], ['clase.mp4', 'video', 's1']]);
    expect(await screen.findByText('2 subidas en la bandeja')).toBeInTheDocument();
    expect(await screen.findByText('2 archivos no se pueden subir')).toBeInTheDocument();
    expect(screen.getByText(/virus\.exe: tipo no permitido · grande\.pdf: supera 50 B/)).toBeInTheDocument();
  });

  it('quota exhausted halfway: only the files that fit are queued', async () => {
    mockApi([], { fileBytesUsed: 90, fileBytesLimit: 100, maxFileBytes: 50 });
    render(<ContentEditor courseId="c1" />);
    const list = await ready();
    const before = getUploadStore().getSnapshot().entries.length;
    dropOn(list, { types: ['Files'], getData: () => '', files: [f('a.pdf', 6, 'application/pdf'), f('b.pdf', 6, 'application/pdf')] });
    expect(added(before)).toEqual([['a.pdf', 'file', 's1']]);
    expect(await screen.findByText(/b\.pdf: no cabe en la cuota \(quedan 4 B\)/)).toBeInTheDocument();
  });

  it('a dropped YouTube link becomes a video and long text is ignored', async () => {
    const calls: Call[] = [];
    mockApi(calls);
    render(<ContentEditor courseId="c1" />);
    const list = await ready();
    dropOn(list, { types: ['text/uri-list'], files: [], getData: (type: string) => (type === 'text/uri-list' ? 'https://youtu.be/dQw4w9WgXcQ' : '') });
    await waitFor(() => expect(calls).toContainEqual({ url: '/bff/tenant/sections/s1/items', method: 'POST', body: { kind: 'VIDEO', url: 'https://youtu.be/dQw4w9WgXcQ', title: null } }));
    dropOn(list, { types: ['text/plain'], files: [], getData: (type: string) => (type === 'text/plain' ? 'Un párrafo largo pegado por error' : '') });
    expect(await screen.findByText('Solo se pueden pegar o soltar enlaces.')).toBeInTheDocument();
    expect(calls.filter((c) => c.method === 'POST')).toHaveLength(1);
  });

  it('"Varios archivos o vídeos…" gives keyboard users the same path', async () => {
    mockApi([]);
    const { container } = render(<ContentEditor courseId="c1" />);
    await ready();
    const before = getUploadStore().getSnapshot().entries.length;
    await userEvent.click(screen.getByRole('button', { name: 'Agregar a «Unidad 1»' }));
    await userEvent.click(await screen.findByRole('menuitem', { name: 'Varios archivos o vídeos…' }));
    const input = container.querySelector<HTMLInputElement>('input[type="file"][multiple]')!;
    fireEvent.change(input, { target: { files: [f('uno.pdf', 3, 'application/pdf'), f('dos.mp4', 3, 'video/mp4')] } });
    expect(added(before)).toEqual([['uno.pdf', 'file', 's1'], ['dos.mp4', 'video', 's1']]);
  });
});
```

- [ ] **Step 2: Ejecutarlo y ver que falla**

Run: `cd frontend && pnpm vitest run "src/app/tenant/(app)/courses/[id]/content/content-drop.test.tsx"`
Expected: FAIL — `expected [] to deeply equal [['guia.pdf', …]]` (nadie escucha el soltado).

- [ ] **Step 3: Implementación mínima**

`content/use-enqueue-uploads.ts`:

```ts
'use client';
import { useTranslations } from 'next-intl';
import { useCallback } from 'react';
import { useToast } from '@/components/ui';
import { MAX_FILES_PER_DROP, planDrop, type Rejected } from '@/lib/material/batch';
import { useMaterialQuota } from '@/lib/material/hooks';
import { getUploadStore, type UploadStore } from '@/lib/material/upload-store';
import { formatBytes } from '@/lib/utils/datetime';

type Translate = (key: string, values?: Record<string, string | number>) => string;

/** «virus.exe: tipo no permitido · grande.pdf: supera 50 B · y 3 más». */
export function describeRejections(rejected: readonly Rejected[], t: Translate): string {
  const lines = rejected.slice(0, 3).map((r) => {
    const name = r.file.name;
    switch (r.reason) {
      case 'type': return t('rejectType', { name });
      case 'tooLarge': return t('rejectTooLarge', { name, max: formatBytes(r.limitBytes ?? 0) });
      case 'quota': return t('rejectQuota', { name, available: formatBytes(r.limitBytes ?? 0) });
      case 'tooMany': return t('rejectTooMany', { name, max: MAX_FILES_PER_DROP });
    }
  });
  if (rejected.length > 3) lines.push(t('rejectMore', { count: rejected.length - 3 }));
  return lines.join(' · ');
}

/** Encola en la bandeja lo que cabe y explica el resto (spec §6: tamaño y cuota se comprueban ANTES de subir). */
export function useEnqueueUploads(courseId: string, store?: UploadStore) {
  const t = useTranslations('material');
  const { toast } = useToast();
  const { data: quota } = useMaterialQuota(courseId);
  return useCallback((sectionId: string, files: readonly File[]) => {
    const plan = planDrop(files, quota);
    if (plan.accepted.length) {
      (store ?? getUploadStore()).enqueue(plan.accepted.map((p) => ({ courseId, sectionId, file: p.file, kind: p.kind, title: p.title })));
      toast({ title: t('dropQueued', { count: plan.accepted.length }), tone: 'info' });
    }
    if (plan.rejected.length) {
      toast({ title: t('dropRejected', { count: plan.rejected.length }), description: describeRejections(plan.rejected, t), tone: 'danger' });
    }
  }, [courseId, quota, store, t, toast]);
}
```

`content/section-drop-target.tsx`:

```tsx
'use client';
import { useTranslations } from 'next-intl';
import type { ReactNode } from 'react';
import { DropZone, useToast } from '@/components/ui';
import type { MaterialSectionDto } from '@/lib/api/types';
import { classifyDroppedText } from '@/lib/material/batch';
import { materialErrorMessage } from '@/lib/material/errors';
import type { MaterialActions } from '@/lib/material/hooks';
import { useEnqueueUploads } from './use-enqueue-uploads';

/** Soltar o pegar sobre una sección (spec §6): archivos y vídeos a la bandeja; YouTube → vídeo; otro enlace → LINK; texto → nada. */
export function SectionDropTarget({ courseId, section, actions, children }: { courseId: string; section: MaterialSectionDto; actions: MaterialActions; children: ReactNode }) {
  const t = useTranslations('material');
  const te = useTranslations('errors');
  const { toast } = useToast();
  const enqueue = useEnqueueUploads(courseId);
  const onText = (raw: string) => {
    const link = classifyDroppedText(raw);
    if (!link) { toast({ title: t('textIgnored'), tone: 'info' }); return; }
    const created = link.kind === 'youtube' ? actions.createYouTube(section.id, link.url) : actions.createLink(section.id, link.url);
    created.then(
      () => toast({ title: t('created'), tone: 'success' }),
      (e: unknown) => toast({ title: materialErrorMessage(e, t, te('generic')), tone: 'danger' }),
    );
  };
  return (
    <DropZone label={t('dropHere', { section: section.title })} onFiles={(files) => enqueue(section.id, files)} onText={onText}>
      {children}
    </DropZone>
  );
}
```

`add-menu.tsx`: añade `Files` al import de `lucide-react`, `useRef` al de `react`, `import { useEnqueueUploads } from './use-enqueue-uploads';`; dentro del componente:

```tsx
  const enqueue = useEnqueueUploads(courseId);
  const many = useRef<HTMLInputElement>(null);
```

en el `DropdownMenuContent`, tras la opción `addFile`:

```tsx
          <DropdownMenuItem onSelect={() => many.current?.click()}><Files {...ICON} />{t('addMany')}</DropdownMenuItem>
```

y, junto a los diálogos:

```tsx
      <input ref={many} type="file" multiple hidden aria-hidden tabIndex={-1}
        onChange={(e) => { const files = Array.from(e.target.files ?? []); e.target.value = ''; if (files.length) enqueue(section.id, files); }} />
```

`content-editor.tsx`: importa `SectionDropTarget` y, en `renderItem`, envuelve el hijo de `SectionPanel`:

```tsx
                <SectionDropTarget courseId={courseId} section={section} actions={actions}>
                  <SectionItems section={section} sections={data.sections} actions={actions} onError={onError} />
                </SectionDropTarget>
```

- [ ] **Step 4: Ejecutar y ver que pasa**

Run: `cd frontend && pnpm vitest run "src/app/tenant/(app)/courses/[id]/content" && pnpm lint && pnpm typecheck`
Expected: PASS (los tests de la Fase 1 siguen verdes).

- [ ] **Step 5: Commit**

```bash
git add "frontend/src/app/tenant/(app)/courses/[id]/content"
git commit -m "feat(frontend): soltar o pegar archivos, vídeos y enlaces sobre una sección con comprobación previa de cuota

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 18: Selección múltiple y acciones en bloque

**Files:**
- Create: `frontend/src/app/tenant/(app)/courses/[id]/content/use-selection.ts`
- Modify: `frontend/src/app/tenant/(app)/courses/[id]/content/item-row.tsx` (casilla, `courseId`, `query`)
- Modify: `frontend/src/app/tenant/(app)/courses/[id]/content/section-items.tsx` (archivo completo)
- Modify: `frontend/src/app/tenant/(app)/courses/[id]/content/section-panel.tsx` (prop `titleDisplay`)
- Modify: `frontend/src/app/tenant/(app)/courses/[id]/content/content-editor.tsx` (archivo completo)
- Create: `frontend/src/app/tenant/(app)/courses/[id]/content/content-bulk.test.tsx`

**Interfaces:**
- Consumes: `useMaterialActions(courseId).bulk` (Task 11); `SelectionBar`, `HighlightText`, `Checkbox` con `aria-label` (Task 12); `SectionDropTarget` (Task 17); `flattenItems` (Fase 1); `AlertDialog`, `DropdownMenu*`.
- Produces:
  - `useSelection(order: readonly string[]) → { selected: ReadonlySet<string>; toggle(id, checked, range): void; clear(): void; selectAll(): void }` (Mayús + clic selecciona el rango desde el último marcado; lo que deja de verse sale de la selección).
  - `ItemRowProps` += `courseId: string; query?: string; selected?: boolean; onSelectChange?: (checked: boolean, range: boolean) => void`.
  - `SectionItemsProps { courseId; section; sections; actions; onError; query?; disabled?; selected?; onSelect? }`.
  - `SectionPanelProps.titleDisplay?: ReactNode`.
  - Barra «Acciones en bloque»: Seleccionar todo, Publicar, Ocultar, Mover a…, Eliminar (con `AlertDialog`).

- [ ] **Step 1: Escribir el test que falla**

`content-bulk.test.tsx`:

```tsx
import type { CourseMaterialDto, MaterialItemDto } from '@/lib/api/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, waitFor, within } from '@/test/render';
import { ContentEditor } from './content-editor';

type Call = { url: string; method: string; body?: unknown };
const link = (id: string, title: string, position: number): MaterialItemDto => ({
  id, sectionId: 's1', kind: 'LINK', title, position, status: 'DRAFT', publishAt: null, visibleToStudents: false, file: null, link: { url: 'https://example.org' }, video: null,
});
const material: CourseMaterialDto = { courseId: 'c1', canEdit: true, sections: [
  { id: 's1', title: 'Unidad 1', summary: '', position: 0, status: 'DRAFT', publishAt: null, visibleToStudents: false, items: [link('i1', 'Uno', 0), link('i2', 'Dos', 1), link('i3', 'Tres', 2)] },
  { id: 's2', title: 'Unidad 2', summary: '', position: 1, status: 'DRAFT', publishAt: null, visibleToStudents: false, items: [] },
] };

function mockApi(calls: Call[]) {
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
    const url = String(input);
    const method = init?.method ?? 'GET';
    const body = init?.body ? JSON.parse(String(init.body)) : undefined;
    calls.push({ url, method, body });
    if (method === 'GET' && url.endsWith('/material')) return Response.json(material);
    if (method === 'GET' && url.endsWith('/material/quota')) return Response.json({ fileBytesUsed: 0, fileBytesLimit: 100, maxFileBytes: 50 });
    if (url.endsWith('/material/bulk')) return Response.json({ action: body.action, affected: body.itemIds.length });
    return Response.json({});
  });
}

describe('ContentEditor — acciones en bloque', () => {
  beforeEach(() => vi.restoreAllMocks());

  it('selects a range with Shift and publishes it in one request', async () => {
    const calls: Call[] = [];
    mockApi(calls);
    const { container } = render(<ContentEditor courseId="c1" />);
    await userEvent.click(await screen.findByRole('checkbox', { name: 'Seleccionar «Uno»' }));
    await userEvent.keyboard('{Shift>}');
    await userEvent.click(screen.getByRole('checkbox', { name: 'Seleccionar «Tres»' }));
    await userEvent.keyboard('{/Shift}');
    const bar = screen.getByRole('toolbar', { name: 'Acciones en bloque' });
    expect(within(bar).getByText('3 elementos seleccionados')).toBeInTheDocument();
    await expectNoA11yViolations(container);
    await userEvent.click(within(bar).getByRole('button', { name: 'Publicar' }));
    await waitFor(() => expect(calls).toContainEqual({ url: '/bff/tenant/courses/c1/material/bulk', method: 'POST',
      body: { action: 'PUBLISH', itemIds: ['i1', 'i2', 'i3'], targetSectionId: null } }));
    expect(await screen.findByText('3 elementos publicados')).toBeInTheDocument();
    await waitFor(() => expect(screen.queryByRole('toolbar', { name: 'Acciones en bloque' })).toBeNull());
  });

  it('moves the selection to another section and deletes after confirming', async () => {
    const calls: Call[] = [];
    mockApi(calls);
    render(<ContentEditor courseId="c1" />);
    await userEvent.click(await screen.findByRole('checkbox', { name: 'Seleccionar «Dos»' }));
    await userEvent.click(within(screen.getByRole('toolbar', { name: 'Acciones en bloque' })).getByRole('button', { name: 'Mover a…' }));
    await userEvent.click(await screen.findByRole('menuitem', { name: 'Unidad 2' }));
    await waitFor(() => expect(calls).toContainEqual({ url: '/bff/tenant/courses/c1/material/bulk', method: 'POST',
      body: { action: 'MOVE', itemIds: ['i2'], targetSectionId: 's2' } }));

    await userEvent.click(await screen.findByRole('checkbox', { name: 'Seleccionar «Uno»' }));
    await userEvent.click(within(screen.getByRole('toolbar', { name: 'Acciones en bloque' })).getByRole('button', { name: 'Eliminar' }));
    const dialog = await screen.findByRole('alertdialog', { name: '¿Eliminar 1 elemento?' });
    await userEvent.click(within(dialog).getByRole('button', { name: 'Eliminar' }));
    await waitFor(() => expect(calls).toContainEqual({ url: '/bff/tenant/courses/c1/material/bulk', method: 'POST',
      body: { action: 'DELETE', itemIds: ['i1'], targetSectionId: null } }));
  });
});
```

- [ ] **Step 2: Ejecutarlo y ver que falla**

Run: `cd frontend && pnpm vitest run "src/app/tenant/(app)/courses/[id]/content/content-bulk.test.tsx"`
Expected: FAIL — `Unable to find role="checkbox" and name "Seleccionar «Uno»"`.

- [ ] **Step 3: Selección**

`content/use-selection.ts`:

```ts
'use client';
import { useCallback, useMemo, useState } from 'react';

/** Selección de ítems para acciones en bloque: casilla a casilla o en rango (Mayús + clic) sobre el orden visible. */
export function useSelection(order: readonly string[]) {
  const [picked, setPicked] = useState<ReadonlySet<string>>(() => new Set());
  const [anchor, setAnchor] = useState<string | null>(null);
  const visible = useMemo(() => new Set(order), [order]);
  // Lo que deja de verse (filtrado, borrado o movido fuera) no se arrastra a la siguiente acción.
  const selected = useMemo<ReadonlySet<string>>(() => new Set([...picked].filter((id) => visible.has(id))), [picked, visible]);

  const toggle = useCallback((id: string, checked: boolean, range: boolean) => {
    setPicked((prev) => {
      const next = new Set(prev);
      const ids = range && anchor && visible.has(anchor)
        ? order.slice(Math.min(order.indexOf(anchor), order.indexOf(id)), Math.max(order.indexOf(anchor), order.indexOf(id)) + 1)
        : [id];
      for (const x of ids) {
        if (checked) next.add(x);
        else next.delete(x);
      }
      return next;
    });
    setAnchor(id);
  }, [anchor, order, visible]);

  const clear = useCallback(() => { setPicked(new Set()); setAnchor(null); }, []);
  const selectAll = useCallback(() => setPicked(new Set(order)), [order]);
  return { selected, toggle, clear, selectAll };
}
```

- [ ] **Step 4: Filas, lista de ítems y panel**

`item-row.tsx`:
- Imports: añade `Checkbox` y `HighlightText` al import de `@/components/ui`, y `useRef` al de `react`.
- Sustituye `ItemRowProps` por:

```ts
export interface ItemRowProps {
  courseId: string; item: MaterialItemDto; sections: MaterialSectionDto[]; handle: ReactNode; actions: MaterialActions; onError: (e: unknown) => void;
  query?: string; selected?: boolean; onSelectChange?: (checked: boolean, range: boolean) => void;
}
```

- Recibe `courseId`, `query = ''`, `selected`, `onSelectChange` en la desestructuración y añade `const shift = useRef(false);`.
- Antes de `{handle}`:

```tsx
      {onSelectChange ? (
        <span onClickCapture={(e) => { shift.current = e.shiftKey; }}>
          <Checkbox id={`select-${item.id}`} checked={Boolean(selected)} aria-label={t('select', { title: item.title })}
            onCheckedChange={(checked) => { onSelectChange(checked, shift.current); shift.current = false; }} />
        </span>
      ) : null}
```

- En el `InlineEditableText` del título añade `display={<HighlightText text={item.title} query={query} />}`.

(`courseId` lo usa la Task 23 para el enlace «Editar página».)

`section-items.tsx` completo (conserva la adyacencia de la Task 14):

```tsx
'use client';
import { useTranslations } from 'next-intl';
import { SortableList } from '@/components/ui';
import type { MaterialSectionDto } from '@/lib/api/types';
import type { MaterialActions } from '@/lib/material/hooks';
import { ItemRow } from './item-row';
import { useSortLabels } from './sort-labels';

export interface SectionItemsProps {
  courseId: string; section: MaterialSectionDto; sections: MaterialSectionDto[]; actions: MaterialActions; onError: (e: unknown) => void;
  query?: string; disabled?: boolean; selected?: ReadonlySet<string>; onSelect?: (id: string, checked: boolean, range: boolean) => void;
}

export function SectionItems({ courseId, section, sections, actions, onError, query = '', disabled, selected, onSelect }: SectionItemsProps) {
  const t = useTranslations('material');
  const labels = useSortLabels();
  const index = sections.findIndex((s) => s.id === section.id);
  const neighbour = (s: MaterialSectionDto | undefined) => (s ? { id: s.id, title: s.title, size: s.items.length } : undefined);
  const adjacent = { previous: neighbour(sections[index - 1]), next: neighbour(sections[index + 1]) };
  return (
    <SortableList listId={section.id} group="items" items={section.items} getTitle={(i) => i.title} labels={labels} adjacent={adjacent} disabled={disabled}
      ariaLabel={t('itemsLabel', { section: section.title })} onMove={(id, toList, to) => { actions.moveItem(id, toList, to).catch(onError); }}
      empty={<p className="rounded-lg border border-dashed border-border-default px-5 py-5 text-sm text-fg-muted">{t('sectionEmpty')}</p>}
      renderItem={(item, handle) => (
        <ItemRow courseId={courseId} item={item} sections={sections} handle={handle} actions={actions} onError={onError} query={query}
          selected={selected?.has(item.id) ?? false} onSelectChange={onSelect ? (checked, range) => onSelect(item.id, checked, range) : undefined} />
      )} />
  );
}
```

`section-panel.tsx`: añade `titleDisplay?: ReactNode;` a `SectionPanelProps`, recíbelo y pásalo al `InlineEditableText` del título como `display={titleDisplay}`.

- [ ] **Step 5: Editor con la barra de acciones en bloque**

`content-editor.tsx` completo (incluye el soltado de la Task 17; conserva cualquier prop que la Fase 2 haya añadido a `QuotaSummary` o `AddMenu`):

```tsx
'use client';
import { Eye, EyeOff, FolderInput, Plus, Trash2 } from 'lucide-react';
import { useTranslations } from 'next-intl';
import { useMemo, useState } from 'react';
import {
  Alert, AlertDialog, AlertDialogContent, Button, DropdownMenu, DropdownMenuContent, DropdownMenuItem, DropdownMenuTrigger,
  EmptyState, SelectionBar, Skeleton, SortableList, useToast,
} from '@/components/ui';
import type { BulkAction } from '@/lib/api/types';
import { materialErrorMessage } from '@/lib/material/errors';
import { useCourseMaterial, useMaterialActions } from '@/lib/material/hooks';
import { flattenItems } from '@/lib/material/outline';
import { AddMenu } from './add-menu';
import { QuotaSummary } from './quota-summary';
import { SectionDropTarget } from './section-drop-target';
import { SectionItems } from './section-items';
import { SectionPanel } from './section-panel';
import { useSortLabels } from './sort-labels';
import { useSelection } from './use-selection';

const ICON = { 'aria-hidden': true, strokeWidth: 1.75 } as const;

/** Editor en el sitio (spec §6): sin «modo edición»; reordenar arrastrando o con el teclado; acciones en bloque. */
export function ContentEditor({ courseId }: { courseId: string }) {
  const t = useTranslations('material');
  const tc = useTranslations('common');
  const te = useTranslations('errors');
  const { toast } = useToast();
  const { data, isPending, isError, refetch } = useCourseMaterial(courseId, 'editor');
  const actions = useMaterialActions(courseId);
  const labels = useSortLabels();
  const [creating, setCreating] = useState(false);
  const [confirmDelete, setConfirmDelete] = useState(false);
  const [busy, setBusy] = useState<BulkAction | null>(null);
  const order = useMemo(() => (data ? flattenItems(data.sections).map((f) => f.item.id) : []), [data]);
  const selection = useSelection(order);
  const onError = (e: unknown) => toast({ title: materialErrorMessage(e, t, te('generic')), tone: 'danger' });

  const addSection = async () => {
    setCreating(true);
    try { await actions.createSection(t('sectionDefaultTitle', { n: (data?.sections.length ?? 0) + 1 })); }
    catch (e) { onError(e); }
    finally { setCreating(false); }
  };

  /** Lanza el error (para que el AlertDialog siga abierto); los botones usan `bulk`, que lo convierte en toast. */
  const runBulk = async (action: BulkAction, target: string | null = null) => {
    setBusy(action);
    try {
      const result = await actions.bulk(action, [...selection.selected], target);
      toast({ title: t(`bulkDone${action}`, { count: result.affected }), tone: 'success' });
      selection.clear();
    } finally {
      setBusy(null);
    }
  };
  const bulk = (action: BulkAction, target: string | null = null) => { runBulk(action, target).catch(onError); };

  if (isPending) return <div className="grid gap-5" aria-busy="true"><Skeleton className="h-16" /><Skeleton className="h-16" /></div>;
  if (isError || !data) {
    return <Alert tone="danger" action={<Button variant="secondary" size="sm" onClick={() => void refetch()}>{tc('retry')}</Button>}>{t('loadError')}</Alert>;
  }
  const add = <Button variant="secondary" onClick={addSection} loading={creating} leading={<Plus {...ICON} />}>{t('addSection')}</Button>;
  const count = selection.selected.size;
  return (
    <div className="grid gap-7">
      <QuotaSummary courseId={courseId} />
      {data.sections.length === 0 ? <EmptyState title={t('emptyTitle')} description={t('emptyBody')} action={add} /> : (
        <>
          <SortableList listId="sections" group="sections" items={data.sections} getTitle={(s) => s.title} labels={labels}
            ariaLabel={t('sectionsLabel')} className="gap-6" onMove={(id, _list, to) => { actions.moveSection(id, to).catch(onError); }}
            renderItem={(section, handle) => (
              <SectionPanel section={section} handle={handle} actions={actions} onError={onError}
                headerExtra={<AddMenu courseId={courseId} section={section} actions={actions} />}>
                <SectionDropTarget courseId={courseId} section={section} actions={actions}>
                  <SectionItems courseId={courseId} section={section} sections={data.sections} actions={actions} onError={onError}
                    selected={selection.selected} onSelect={selection.toggle} />
                </SectionDropTarget>
              </SectionPanel>
            )} />
          <div>{add}</div>
          {count > 0 ? (
            <SelectionBar label={t('bulkToolbar')} summary={t('selectionLabel', { count })} clearLabel={t('clearSelection')} onClear={selection.clear}>
              <Button size="sm" variant="ghost" onClick={selection.selectAll}>{t('selectAll')}</Button>
              <Button size="sm" variant="secondary" loading={busy === 'PUBLISH'} leading={<Eye {...ICON} />} onClick={() => bulk('PUBLISH')}>{t('bulkPublish')}</Button>
              <Button size="sm" variant="secondary" loading={busy === 'UNPUBLISH'} leading={<EyeOff {...ICON} />} onClick={() => bulk('UNPUBLISH')}>{t('bulkUnpublish')}</Button>
              <DropdownMenu>
                <DropdownMenuTrigger asChild>
                  <Button size="sm" variant="secondary" loading={busy === 'MOVE'} leading={<FolderInput {...ICON} />}>{t('bulkMove')}</Button>
                </DropdownMenuTrigger>
                <DropdownMenuContent align="end">
                  {data.sections.map((s) => <DropdownMenuItem key={s.id} onSelect={() => bulk('MOVE', s.id)}>{s.title}</DropdownMenuItem>)}
                </DropdownMenuContent>
              </DropdownMenu>
              <Button size="sm" variant="danger" leading={<Trash2 {...ICON} />} onClick={() => setConfirmDelete(true)}>{t('bulkDelete')}</Button>
            </SelectionBar>
          ) : null}
        </>
      )}
      <AlertDialog open={confirmDelete} onOpenChange={setConfirmDelete}>
        <AlertDialogContent tone="danger" title={t('bulkDeleteConfirm', { count })} description={t('bulkDeleteBody')} confirmLabel={tc('delete')}
          cancelLabel={tc('cancel')} onError={onError} onConfirm={async () => { await runBulk('DELETE'); setConfirmDelete(false); }} />
      </AlertDialog>
    </div>
  );
}
```

- [ ] **Step 6: Ejecutar y ver que pasa**

Run: `cd frontend && pnpm vitest run "src/app/tenant/(app)/courses/[id]/content" && pnpm lint && pnpm typecheck`
Expected: PASS (2 tests nuevos; los de las Fases 1 y 2 y los de la Task 17 siguen verdes). El atajo Escape llega con la Task 19.

- [ ] **Step 7: Commit**

```bash
git add "frontend/src/app/tenant/(app)/courses/[id]/content"
git commit -m "feat(frontend): selección múltiple con rango y acciones en bloque con confirmación

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 19: Buscador refinado y atajos de teclado

**Files:**
- Create: `frontend/src/lib/utils/shortcuts.ts`, `frontend/src/lib/utils/shortcuts.test.ts`
- Create: `frontend/src/components/material/shortcuts-dialog.tsx`
- Modify: `frontend/src/app/tenant/(app)/courses/[id]/content/content-editor.tsx` (archivo completo)
- Modify: `frontend/src/app/tenant/(app)/courses/[id]/content/material-viewer.tsx` (resaltado, recuento, `/`)
- Create: `frontend/src/app/tenant/(app)/courses/[id]/content/content-search.test.tsx`
- Modify: `frontend/src/app/tenant/(app)/courses/[id]/content/content-bulk.test.tsx` (test de Escape)
- Modify: `frontend/src/app/tenant/(app)/courses/[id]/content/material-viewer.test.tsx` (test nuevo)
- Modify: `frontend/README.md` (sección «Atajos de teclado del material»)

**Interfaces:**
- Consumes: `filterByTitle`, `flattenItems` (Fase 1); `HighlightText`, `Kbd`, `Dialog`, `DialogContent` (Tasks 12 y sistema de diseño); espacio i18n `shortcuts`.
- Produces:
  - `isMacPlatform(): boolean`, `isEditableTarget(target: EventTarget | null): boolean`, `matchesShortcut(e: KeyboardEvent, combo: string): boolean` (`'/'`, `'?'`, `'escape'`, `'mod+s'`…), `useShortcuts(bindings: Record<string, (e: KeyboardEvent) => void>, enabled?: boolean)` (ignora las teclas simples mientras se escribe y dentro de diálogos o menús).
  - `ShortcutsDialog({ open, onOpenChange, scope: 'content' | 'editor' })`.
  - Atajos del contenido: `/` busca, `?` muestra los atajos, `Esc` quita la selección o vacía la búsqueda. Mientras se busca, reordenar se desactiva (las posiciones filtradas no son las reales) y se anuncia el recuento.

- [ ] **Step 1: Escribir los tests que fallan**

`src/lib/utils/shortcuts.test.ts`:

```ts
import { isEditableTarget, matchesShortcut } from './shortcuts';

const key = (k: string, init: KeyboardEventInit = {}) => new KeyboardEvent('keydown', { key: k, ...init });

describe('shortcuts', () => {
  it('matches keys with the platform modifier (jsdom is not a Mac)', () => {
    expect(matchesShortcut(key('/'), '/')).toBe(true);
    expect(matchesShortcut(key('?', { shiftKey: true }), '?')).toBe(true);
    expect(matchesShortcut(key('s', { ctrlKey: true }), 'mod+s')).toBe(true);
    expect(matchesShortcut(key('s'), 'mod+s')).toBe(false);
    expect(matchesShortcut(key('/', { ctrlKey: true }), '/')).toBe(false);
    expect(matchesShortcut(key('Escape'), 'escape')).toBe(true);
  });

  it('knows when the user is typing', () => {
    const editable = document.createElement('div');
    editable.setAttribute('contenteditable', 'true');
    const inner = document.createElement('p');
    editable.appendChild(inner);
    expect(isEditableTarget(document.createElement('input'))).toBe(true);
    expect(isEditableTarget(inner)).toBe(true);
    expect(isEditableTarget(document.createElement('button'))).toBe(false);
    expect(isEditableTarget(null)).toBe(false);
  });
});
```

`content-search.test.tsx`:

```tsx
import type { CourseMaterialDto, MaterialItemDto } from '@/lib/api/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent } from '@/test/render';
import { ContentEditor } from './content-editor';

const link = (id: string, sectionId: string, title: string, position: number): MaterialItemDto => ({
  id, sectionId, kind: 'LINK', title, position, status: 'DRAFT', publishAt: null, visibleToStudents: false, file: null, link: { url: 'https://example.org' }, video: null,
});
const material: CourseMaterialDto = { courseId: 'c1', canEdit: true, sections: [
  { id: 's1', title: 'Unidad 1', summary: '', position: 0, status: 'DRAFT', publishAt: null, visibleToStudents: false, items: [link('i1', 's1', 'Álgebra', 0), link('i2', 's1', 'Geometría', 1)] },
  { id: 's2', title: 'Unidad 2', summary: '', position: 1, status: 'DRAFT', publishAt: null, visibleToStudents: false, items: [link('i3', 's2', 'Cálculo', 0)] },
] };

function mockApi() {
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => {
    const url = String(input);
    if (url.endsWith('/material/quota')) return Response.json({ fileBytesUsed: 0, fileBytesLimit: 100, maxFileBytes: 50 });
    return Response.json(material);
  });
}

describe('ContentEditor — búsqueda y atajos', () => {
  beforeEach(() => vi.restoreAllMocks());

  it('"/" focuses the search, which filters, highlights, announces the count and pauses reordering', async () => {
    mockApi();
    const { container } = render(<ContentEditor courseId="c1" />);
    await screen.findByRole('button', { name: 'Renombrar «Unidad 1»' });
    await userEvent.keyboard('/');
    const search = screen.getByRole('searchbox', { name: 'Buscar por título' });
    expect(search).toHaveFocus();
    await userEvent.type(search, 'geometria');
    expect(screen.getByRole('status')).toHaveTextContent('1 resultado · Mientras buscas no se puede reordenar.');
    expect(container.querySelector('mark')?.textContent).toBe('Geometría');
    expect(screen.queryByRole('button', { name: 'Renombrar «Álgebra»' })).toBeNull();
    expect(screen.queryByRole('button', { name: /^Reordenar/ })).toBeNull();
    await userEvent.keyboard('{Escape}');
    expect(search).toHaveValue('');
    expect(screen.getByRole('button', { name: 'Reordenar «Unidad 1»' })).toBeInTheDocument();
    await expectNoA11yViolations(container);
  });

  it('"?" opens the shortcuts dialog', async () => {
    mockApi();
    render(<ContentEditor courseId="c1" />);
    await screen.findByRole('button', { name: 'Renombrar «Unidad 1»' });
    await userEvent.keyboard('?');
    expect(await screen.findByRole('dialog', { name: 'Atajos de teclado' })).toBeInTheDocument();
    expect(screen.getByText('Buscar por título', { selector: 'dt' })).toBeInTheDocument();
  });
});
```

En `content-bulk.test.tsx` (Task 18) añade:

```tsx
  it('Escape clears the selection', async () => {
    mockApi([]);
    render(<ContentEditor courseId="c1" />);
    await userEvent.click(await screen.findByRole('checkbox', { name: 'Seleccionar «Uno»' }));
    expect(screen.getByRole('toolbar', { name: 'Acciones en bloque' })).toBeInTheDocument();
    await userEvent.keyboard('{Escape}');
    expect(screen.queryByRole('toolbar', { name: 'Acciones en bloque' })).toBeNull();
  });
```

En `material-viewer.test.tsx` (Plan 1, Task 22) añade:

```tsx
  it('highlights matches, announces the count and focuses the search with "/"', async () => {
    mockApi([]);
    const { container } = render(<MaterialViewer courseId="c1" />);
    await screen.findByRole('button', { name: 'Unidad 1' });
    await userEvent.keyboard('/');
    expect(screen.getByRole('searchbox', { name: 'Buscar en el contenido' })).toHaveFocus();
    await userEvent.keyboard('algebra');
    expect(container.querySelector('mark')?.textContent).toBe('Álgebra');
    expect(screen.getByRole('status')).toHaveTextContent('1 resultado');
  });
```

- [ ] **Step 2: Ejecutarlos y ver que fallan**

Run: `cd frontend && pnpm vitest run src/lib/utils/shortcuts.test.ts "src/app/tenant/(app)/courses/[id]/content"`
Expected: FAIL — `Failed to resolve import "./shortcuts"` y `Unable to find role="searchbox"`.

- [ ] **Step 3: Atajos**

`src/lib/utils/shortcuts.ts`:

```ts
'use client';
import { useEffect, useRef } from 'react';

export type ShortcutHandler = (event: KeyboardEvent) => void;

export function isMacPlatform(): boolean {
  return typeof navigator !== 'undefined' && /Mac|iPhone|iPad/.test(navigator.platform || navigator.userAgent);
}

/** ¿La tecla va a un campo de texto o a un editor (contenteditable)? Entonces las teclas simples no son atajos. */
export function isEditableTarget(target: EventTarget | null): boolean {
  if (!(target instanceof HTMLElement)) return false;
  if (target.closest('input, textarea, select')) return true;
  return target.isContentEditable === true || target.closest('[contenteditable="true"], [contenteditable=""]') !== null;
}

/** `combo`: «/», «?», «escape», «mod+s», «mod+alt+2»… («mod» = ⌘ en Mac y Ctrl en el resto). */
export function matchesShortcut(e: KeyboardEvent, combo: string): boolean {
  const parts = combo.toLowerCase().split('+');
  const key = parts.pop() ?? '';
  const wantsMod = parts.includes('mod');
  const modPressed = isMacPlatform() ? e.metaKey : e.ctrlKey;
  if (wantsMod !== modPressed || parts.includes('alt') !== e.altKey) return false;
  if (parts.includes('shift') && !e.shiftKey) return false;
  return e.key.toLowerCase() === key;
}

/**
 * Atajos de página. Mientras se escribe solo valen los que llevan modificador y Escape; dentro de un diálogo o un menú no se
 * dispara nada (esos componentes gestionan su teclado).
 */
export function useShortcuts(bindings: Record<string, ShortcutHandler>, enabled = true) {
  const latest = useRef(bindings);
  useEffect(() => { latest.current = bindings; });
  useEffect(() => {
    if (!enabled) return;
    const onKey = (e: KeyboardEvent) => {
      if (e.defaultPrevented) return;
      const target = e.target instanceof HTMLElement ? e.target : null;
      if (target?.closest('[role="dialog"], [role="alertdialog"], [role="menu"]')) return;
      for (const [combo, handler] of Object.entries(latest.current)) {
        if (!matchesShortcut(e, combo)) continue;
        if (isEditableTarget(e.target) && !combo.includes('mod') && combo !== 'escape') continue;
        handler(e);
        return;
      }
    };
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, [enabled]);
}
```

`src/components/material/shortcuts-dialog.tsx`:

```tsx
'use client';
import { useTranslations } from 'next-intl';
import { Dialog, DialogContent, Kbd } from '@/components/ui';
import { isMacPlatform } from '@/lib/utils/shortcuts';

type Row = { label: string; keys: string[][] };

/** Lista de atajos (se abre con «?» en el contenido y con Mod+/ en el editor). Cada fila admite combinaciones alternativas. */
export function ShortcutsDialog({ open, onOpenChange, scope }: { open: boolean; onOpenChange: (open: boolean) => void; scope: 'content' | 'editor' }) {
  const t = useTranslations('shortcuts');
  const tc = useTranslations('common');
  const mod = isMacPlatform() ? '⌘' : 'Ctrl';
  const rows: Row[] = scope === 'content'
    ? [
      { label: t('search'), keys: [['/']] },
      { label: t('help'), keys: [['?']] },
      { label: t('clear'), keys: [['Esc']] },
      { label: t('reorder'), keys: [[t('space')], ['↑'], ['↓']] },
      { label: t('crossSection'), keys: [['↑'], ['↓']] },
      { label: t('paste'), keys: [[mod, 'V']] },
      { label: t('rangeSelect'), keys: [[t('shift')]] },
    ]
    : [
      { label: t('save'), keys: [[mod, 'S']] },
      { label: t('bold'), keys: [[mod, 'B']] },
      { label: t('italic'), keys: [[mod, 'I']] },
      { label: t('underline'), keys: [[mod, 'U']] },
      { label: t('link'), keys: [[mod, 'K']] },
      { label: t('undo'), keys: [[mod, 'Z']] },
      { label: t('redo'), keys: [[mod, '⇧', 'Z'], [mod, 'Y']] },
      { label: t('headings'), keys: [[mod, 'Alt', '2'], [mod, 'Alt', '3'], [mod, 'Alt', '4']] },
      { label: t('paragraph'), keys: [[mod, 'Alt', '0']] },
      { label: t('lists'), keys: [[mod, '⇧', '8'], [mod, '⇧', '7']] },
      { label: t('toolbarNav'), keys: [['←'], ['→']] },
      { label: t('help'), keys: [[mod, '/']] },
    ];
  return (
    <Dialog open={open} onOpenChange={onOpenChange}>
      <DialogContent title={t('title')} description={t(scope)} closeLabel={tc('close')}>
        <dl className="grid gap-4">
          {rows.map((row) => (
            <div key={row.label} className="flex flex-wrap items-center justify-between gap-4">
              <dt className="text-sm text-fg-default">{row.label}</dt>
              <dd className="flex flex-wrap items-center gap-4">
                {row.keys.map((combo) => (
                  <span key={combo.join('+')} className="inline-flex items-center gap-2">{combo.map((k) => <Kbd key={k}>{k}</Kbd>)}</span>
                ))}
              </dd>
            </div>
          ))}
        </dl>
      </DialogContent>
    </Dialog>
  );
}
```

- [ ] **Step 4: Editor con búsqueda y atajos**

`content-editor.tsx` completo (sustituye al de la Task 18):

```tsx
'use client';
import { Eye, EyeOff, FolderInput, Keyboard, Plus, Search, Trash2 } from 'lucide-react';
import { useTranslations } from 'next-intl';
import { lazy, Suspense, useMemo, useRef, useState } from 'react';
import {
  Alert, AlertDialog, AlertDialogContent, Button, DropdownMenu, DropdownMenuContent, DropdownMenuItem, DropdownMenuTrigger,
  EmptyState, HighlightText, Input, Kbd, SelectionBar, Skeleton, SortableList, useToast,
} from '@/components/ui';
import type { BulkAction } from '@/lib/api/types';
import { materialErrorMessage } from '@/lib/material/errors';
import { useCourseMaterial, useMaterialActions } from '@/lib/material/hooks';
import { filterByTitle, flattenItems } from '@/lib/material/outline';
import { useShortcuts } from '@/lib/utils/shortcuts';
import { AddMenu } from './add-menu';
import { QuotaSummary } from './quota-summary';
import { SectionDropTarget } from './section-drop-target';
import { SectionItems } from './section-items';
import { SectionPanel } from './section-panel';
import { useSortLabels } from './sort-labels';
import { useSelection } from './use-selection';

/** Se descarga al abrirlo (interacción): no cuenta para que la pestaña quede usable. */
const ShortcutsDialog = lazy(() => import('@/components/material/shortcuts-dialog').then((m) => ({ default: m.ShortcutsDialog })));
const ICON = { 'aria-hidden': true, strokeWidth: 1.75 } as const;

/** Editor en el sitio (spec §6): sin «modo edición»; reordenar arrastrando o con el teclado; acciones en bloque; buscador. */
export function ContentEditor({ courseId }: { courseId: string }) {
  const t = useTranslations('material');
  const tc = useTranslations('common');
  const te = useTranslations('errors');
  const { toast } = useToast();
  const { data, isPending, isError, refetch } = useCourseMaterial(courseId, 'editor');
  const actions = useMaterialActions(courseId);
  const labels = useSortLabels();
  const [creating, setCreating] = useState(false);
  const [query, setQuery] = useState('');
  const [shortcutsOpen, setShortcutsOpen] = useState(false);
  const [confirmDelete, setConfirmDelete] = useState(false);
  const [busy, setBusy] = useState<BulkAction | null>(null);
  const search = useRef<HTMLInputElement>(null);
  const searching = query.trim().length > 0;
  const sections = useMemo(() => (data ? filterByTitle(data.sections, query) : []), [data, query]);
  const order = useMemo(() => flattenItems(sections).map((f) => f.item.id), [sections]);
  const selection = useSelection(order);
  const onError = (e: unknown) => toast({ title: materialErrorMessage(e, t, te('generic')), tone: 'danger' });

  useShortcuts({
    '/': (e) => { e.preventDefault(); search.current?.focus(); },
    '?': (e) => { e.preventDefault(); setShortcutsOpen(true); },
    escape: () => {
      if (selection.selected.size > 0) selection.clear();
      else if (searching) setQuery('');
    },
  });

  const addSection = async () => {
    setCreating(true);
    try { await actions.createSection(t('sectionDefaultTitle', { n: (data?.sections.length ?? 0) + 1 })); }
    catch (e) { onError(e); }
    finally { setCreating(false); }
  };

  /** Lanza el error (para que el AlertDialog siga abierto); los botones usan `bulk`, que lo convierte en toast. */
  const runBulk = async (action: BulkAction, target: string | null = null) => {
    setBusy(action);
    try {
      const result = await actions.bulk(action, [...selection.selected], target);
      toast({ title: t(`bulkDone${action}`, { count: result.affected }), tone: 'success' });
      selection.clear();
    } finally {
      setBusy(null);
    }
  };
  const bulk = (action: BulkAction, target: string | null = null) => { runBulk(action, target).catch(onError); };

  if (isPending) return <div className="grid gap-5" aria-busy="true"><Skeleton className="h-16" /><Skeleton className="h-16" /></div>;
  if (isError || !data) {
    return <Alert tone="danger" action={<Button variant="secondary" size="sm" onClick={() => void refetch()}>{tc('retry')}</Button>}>{t('loadError')}</Alert>;
  }
  const add = <Button variant="secondary" onClick={addSection} loading={creating} leading={<Plus {...ICON} />}>{t('addSection')}</Button>;
  const count = selection.selected.size;
  return (
    <div className="grid gap-7">
      <QuotaSummary courseId={courseId} />
      {data.sections.length === 0 ? <EmptyState title={t('emptyTitle')} description={t('emptyBody')} action={add} /> : (
        <>
          <div className="flex flex-wrap items-center gap-4">
            <Input ref={search} type="search" aria-label={t('searchEditor')} placeholder={t('searchEditor')} value={query}
              onChange={(e) => setQuery(e.target.value)} leadingIcon={<Search {...ICON} />} trailing={<Kbd>/</Kbd>} className="max-w-md" />
            <Button variant="ghost" size="sm" onClick={() => setShortcutsOpen(true)} leading={<Keyboard {...ICON} />}>{t('shortcuts')}</Button>
            <p role="status" className="text-sm text-fg-muted">{searching ? `${t('searchResults', { count: order.length })} · ${t('searchReorderOff')}` : ''}</p>
          </div>
          {searching && sections.length === 0 ? <EmptyState illustration="search" title={t('searchEmpty', { query: query.trim() })} /> : (
            <SortableList listId="sections" group="sections" items={sections} getTitle={(s) => s.title} labels={labels} disabled={searching}
              ariaLabel={t('sectionsLabel')} className="gap-6" onMove={(id, _list, to) => { actions.moveSection(id, to).catch(onError); }}
              renderItem={(section, handle) => (
                <SectionPanel section={section} handle={handle} actions={actions} onError={onError}
                  titleDisplay={<HighlightText text={section.title} query={query} />}
                  headerExtra={<AddMenu courseId={courseId} section={section} actions={actions} />}>
                  <SectionDropTarget courseId={courseId} section={section} actions={actions}>
                    <SectionItems courseId={courseId} section={section} sections={data.sections} actions={actions} onError={onError}
                      query={query} disabled={searching} selected={selection.selected} onSelect={selection.toggle} />
                  </SectionDropTarget>
                </SectionPanel>
              )} />
          )}
          <div>{add}</div>
          {count > 0 ? (
            <SelectionBar label={t('bulkToolbar')} summary={t('selectionLabel', { count })} clearLabel={t('clearSelection')} onClear={selection.clear}>
              <Button size="sm" variant="ghost" onClick={selection.selectAll}>{t('selectAll')}</Button>
              <Button size="sm" variant="secondary" loading={busy === 'PUBLISH'} leading={<Eye {...ICON} />} onClick={() => bulk('PUBLISH')}>{t('bulkPublish')}</Button>
              <Button size="sm" variant="secondary" loading={busy === 'UNPUBLISH'} leading={<EyeOff {...ICON} />} onClick={() => bulk('UNPUBLISH')}>{t('bulkUnpublish')}</Button>
              <DropdownMenu>
                <DropdownMenuTrigger asChild>
                  <Button size="sm" variant="secondary" loading={busy === 'MOVE'} leading={<FolderInput {...ICON} />}>{t('bulkMove')}</Button>
                </DropdownMenuTrigger>
                <DropdownMenuContent align="end">
                  {data.sections.map((s) => <DropdownMenuItem key={s.id} onSelect={() => bulk('MOVE', s.id)}>{s.title}</DropdownMenuItem>)}
                </DropdownMenuContent>
              </DropdownMenu>
              <Button size="sm" variant="danger" leading={<Trash2 {...ICON} />} onClick={() => setConfirmDelete(true)}>{t('bulkDelete')}</Button>
            </SelectionBar>
          ) : null}
        </>
      )}
      <AlertDialog open={confirmDelete} onOpenChange={setConfirmDelete}>
        <AlertDialogContent tone="danger" title={t('bulkDeleteConfirm', { count })} description={t('bulkDeleteBody')} confirmLabel={tc('delete')}
          cancelLabel={tc('cancel')} onError={onError} onConfirm={async () => { await runBulk('DELETE'); setConfirmDelete(false); }} />
      </AlertDialog>
      {shortcutsOpen ? <Suspense fallback={null}><ShortcutsDialog open scope="content" onOpenChange={setShortcutsOpen} /></Suspense> : null}
    </div>
  );
}
```

`material-viewer.tsx` (visor del estudiante):
- Imports: `HighlightText` y `Kbd` desde `@/components/ui`; `useRef` ya está; `import { useShortcuts } from '@/lib/utils/shortcuts';`.
- Dentro del componente, antes de los `return`: `const searchRef = useRef<HTMLInputElement>(null);` y `useShortcuts({ '/': (e) => { e.preventDefault(); searchRef.current?.focus(); } });` (antes de cualquier `return` temprano, para respetar el orden de los hooks).
- El `Input` de búsqueda recibe `ref={searchRef}` y `trailing={<Kbd>/</Kbd>}`; justo debajo:

```tsx
      <p role="status" className="text-sm text-fg-muted">{query.trim() ? t('searchResults', { count: flattenItems(sections).length }) : ''}</p>
```

- El título de cada ítem pasa a `<HighlightText text={item.title} query={query} className="min-w-0 flex-1 truncate text-sm font-medium text-fg-primary" />` (en lugar del `span` con `{item.title}`).

`frontend/README.md`, sección nueva tras «Convenciones»:

```markdown
## Atajos de teclado del material

| Dónde | Atajo | Acción |
|---|---|---|
| Contenido del curso | `/` | Buscar por título (resalta y anuncia el recuento; mientras se busca no se reordena) |
| Contenido del curso | `?` | Mostrar los atajos |
| Contenido del curso | `Esc` | Quitar la selección o vaciar la búsqueda |
| Contenido del curso | `Espacio`, `↑`/`↓`, `Espacio` en el asa | Reordenar; en el borde, pasar a la sección vecina |
| Contenido del curso | `Ctrl/⌘ + V` con el foco en una sección | Pegar un enlace (YouTube → vídeo) o archivos |
| Contenido del curso | `Mayús` + clic en la casilla | Seleccionar un rango |
| Editor de páginas | `Ctrl/⌘ + S` | Guardar |
| Editor de páginas | `Ctrl/⌘ + B / I / U / K` | Negrita, cursiva, subrayado, enlace |
| Editor de páginas | `Ctrl/⌘ + Alt + 2/3/4/0` | Título 2/3/4, texto normal |
| Editor de páginas | `Ctrl/⌘ + ⇧ + 8 / 7` | Lista con viñetas / numerada |
| Editor de páginas | `←`/`→` en la barra | Moverse por la barra de formato |
| Editor de páginas | `Ctrl/⌘ + /` | Mostrar los atajos |

`useShortcuts` (`src/lib/utils/shortcuts.ts`) ignora las teclas simples mientras se escribe y dentro de diálogos y menús; no reutilices `Ctrl/⌘ + K` fuera del editor (es la paleta de comandos).
```

- [ ] **Step 5: Ejecutar y ver que pasa**

Run: `cd frontend && pnpm vitest run src/lib/utils "src/app/tenant/(app)/courses/[id]/content" src/components && pnpm lint && pnpm typecheck`
Expected: PASS (incluido `content-bulk.test.tsx` «Escape clears the selection»).

- [ ] **Step 6: Commit**

```bash
git add frontend/src/lib/utils/shortcuts.ts frontend/src/lib/utils/shortcuts.test.ts frontend/src/components/material/shortcuts-dialog.tsx \
  "frontend/src/app/tenant/(app)/courses/[id]/content" frontend/README.md
git commit -m "feat(frontend): buscador por título con resaltado y recuento, y atajos de teclado documentados

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 20: Núcleo del editor (ProseMirror)

**Files:**
- Modify: `frontend/package.json`, `frontend/pnpm-lock.yaml` (dependencias ProseMirror, versiones exactas)
- Create: `frontend/src/lib/material/page/{schema,serialize,commands,plugins}.ts`
- Create: `frontend/src/lib/material/page/page-core.test.ts`

**Interfaces:**
- Consumes: `prosemirror-model`, `prosemirror-state`, `prosemirror-view`, `prosemirror-commands`, `prosemirror-keymap`, `prosemirror-history`, `prosemirror-schema-list`, `prosemirror-dropcursor`, `prosemirror-inputrules`, `prosemirror-tables`.
- Produces:
  - `schema.ts`: `SAFE_HREF`, `PageSchemaOptions { resolveAssetUrl? }`, `createPageSchema(options?) → Schema` con nodos `doc` (`(block | embed)+`), `paragraph`, `heading` (2-4), `blockquote`, `code_block`, `horizontal_rule`, `bullet_list`, `ordered_list`, `list_item`, `attachment` (bloque `p > a[data-asset-id]`), `youtube` y `video` (grupo `embed`, solo en el nivel superior, `figure[data-embed]`), `text`, `hard_break`, `image` (`img[data-asset-id]`, nunca `src` externo), `table`, `table_row`, `table_header`, `table_cell`; marcas `link` (solo http/https/mailto, `target=_blank` + `rel=noopener noreferrer`), `strong`, `em`, `underline`, `strike`, `code`. Los mismos nombres que `PageDocPolicy` (Task 4).
  - `serialize.ts`: `docToHtml(doc, schema) → string` (sin `src` en las imágenes).
  - `commands.ts`: `pageCommands(schema)` → `{ undo, redo, bold, italic, underline, strike, code, paragraph, heading(level), codeBlock, bulletList, orderedList, blockquote, horizontalRule, hardBreak, splitListItem, liftListItem, sinkListItem, setLink(href), unlink, insertImage(assetId, alt, pos?), insertAttachment(assetId, filename, pos?), insertYouTube(videoId, title), insertVideo(itemId, title), insertTable(rows?, cols?), addRowAfter, addColumnAfter, deleteTable, nextCell, previousCell }`; `type PageCommands`; `isMarkActive(state, type)`, `type BlockKind`, `blockKind(state)`, `linkHref(state)`.
  - `plugins.ts`: `MAX_PASTE_CHARS = 2_000_000`, `PagePluginOptions { placeholder; onSave; onLink; onShortcuts; onFiles(files, pos); onTooLarge }`, `buildPagePlugins(schema, options) → Plugin[]` (tablas, historial, reglas de entrada Markdown, atajos, dropcursor, pegado/soltado, marcador de posición).

- [ ] **Step 1: Instalar ProseMirror (versiones exactas)**

Run:

```bash
cd frontend && export PATH=~/.nvm/versions/node/v24.14.0/bin:$PATH && pnpm add --save-exact \
  prosemirror-model@1.25.4 prosemirror-state@1.4.4 prosemirror-view@1.41.8 prosemirror-commands@1.7.1 \
  prosemirror-keymap@1.2.3 prosemirror-history@1.5.0 prosemirror-schema-list@1.5.1 prosemirror-dropcursor@1.8.2 \
  prosemirror-inputrules@1.5.1 prosemirror-tables@1.8.5
```

Expected: `package.json` con las diez versiones exactas (sin `^`). Todas son MIT (`pnpm licenses list --prod | grep prosemirror` lo confirma).

- [ ] **Step 2: Escribir el test que falla**

`src/lib/material/page/page-core.test.ts`:

```ts
import { DOMParser as PMDOMParser, Node as PMNode } from 'prosemirror-model';
import { EditorState, TextSelection, type Command } from 'prosemirror-state';
import { blockKind, isMarkActive, pageCommands } from './commands';
import { buildPagePlugins, MAX_PASTE_CHARS } from './plugins';
import { createPageSchema } from './schema';
import { docToHtml } from './serialize';

const ASSET = '11111111-1111-4111-8111-111111111111';
const ITEM = '33333333-3333-4333-8333-333333333333';
const schema = createPageSchema({ resolveAssetUrl: (id) => (id === ASSET ? 'https://s3.test/firmada' : undefined) });

function parse(html: string) {
  const el = document.createElement('div');
  el.innerHTML = html;
  return PMDOMParser.fromSchema(schema).parse(el);
}

function apply(state: EditorState, cmd: Command): EditorState {
  let next = state;
  cmd(state, (tr) => { next = state.apply(tr); });
  return next;
}

describe('page schema', () => {
  it('serializes the editor vocabulary to the HTML the server accepts, without signed URLs', () => {
    const doc = PMNode.fromJSON(schema, { type: 'doc', content: [
      { type: 'heading', attrs: { level: 2 }, content: [{ type: 'text', text: 'Unidad' }] },
      { type: 'paragraph', content: [
        { type: 'text', text: 'Ver ' },
        { type: 'text', text: 'libro', marks: [{ type: 'link', attrs: { href: 'https://example.org' } }] },
        { type: 'image', attrs: { assetId: ASSET, alt: 'Diagrama' } },
      ] },
      { type: 'bullet_list', content: [{ type: 'list_item', content: [{ type: 'paragraph', content: [{ type: 'text', text: 'uno' }] }] }] },
      { type: 'attachment', attrs: { assetId: ASSET, filename: 'guia.pdf' } },
      { type: 'youtube', attrs: { videoId: 'dQw4w9WgXcQ', title: 'Clase' } },
      { type: 'video', attrs: { itemId: ITEM, title: 'Grabación' } },
    ] });
    const html = docToHtml(doc, schema);
    expect(html).toContain('<h2>Unidad</h2>');
    expect(html).toContain('<a href="https://example.org" target="_blank" rel="noopener noreferrer">libro</a>');
    expect(html).toContain(`<img data-asset-id="${ASSET}" alt="Diagrama">`);
    expect(html).toContain(`<p><a data-asset-id="${ASSET}">guia.pdf</a></p>`);
    expect(html).toContain('<figure data-embed="youtube" data-youtube-id="dQw4w9WgXcQ"><figcaption>Clase</figcaption></figure>');
    expect(html).toContain(`<figure data-embed="video" data-item-id="${ITEM}"><figcaption>Grabación</figcaption></figure>`);
    expect(html).not.toContain('s3.test');
    expect(PMNode.fromJSON(schema, doc.toJSON()).eq(doc)).toBe(true);
  });

  it('pasted HTML never brings scripts, handlers or foreign images', () => {
    const doc = parse('<p onclick="alert(1)">Hola</p><script>alert(1)</script><img src="x" onerror="alert(1)"><a href="javascript:alert(1)">mal</a>'
      + '<iframe src="https://evil.example"></iframe><figure data-embed="youtube" data-youtube-id="dQw4w9WgXcQ"></figure>'
      + '<figure data-embed="youtube" data-youtube-id="x&quot; onload=&quot;y"></figure>');
    const json = JSON.stringify(doc.toJSON());
    expect(json).not.toContain('"image"');
    expect(json).not.toContain('javascript');
    expect(json.match(/"youtube"/g)).toHaveLength(1);
    const html = docToHtml(doc, schema);
    expect(html).not.toMatch(/onclick|onerror|onload|<script|<iframe|javascript:/);
    expect(html).toContain('Hola');
  });
});

describe('page commands', () => {
  it('insert embeds at the top level, tables with a header row, and toggle marks and block types', () => {
    let state = EditorState.create({ schema, doc: PMNode.fromJSON(schema, { type: 'doc', content: [
      { type: 'bullet_list', content: [{ type: 'list_item', content: [{ type: 'paragraph', content: [{ type: 'text', text: 'uno' }] }] }] },
    ] }) });
    const c = pageCommands(schema);
    state = state.apply(state.tr.setSelection(TextSelection.create(state.doc, 3)));     // dentro de la lista
    state = apply(state, c.insertYouTube('dQw4w9WgXcQ', 'Clase'));
    expect(state.doc.child(1).type.name).toBe('youtube');                               // fuera de la lista

    state = state.apply(state.tr.setSelection(TextSelection.create(state.doc, 3, 6)));  // «uno»
    state = apply(state, c.bold);
    expect(isMarkActive(state, schema.marks.strong)).toBe(true);
    expect(blockKind(state)).toBe('paragraph');

    let empty = EditorState.create({ schema, doc: PMNode.fromJSON(schema, { type: 'doc', content: [{ type: 'paragraph', content: [{ type: 'text', text: 'x' }] }] }) });
    empty = apply(empty, c.heading(3));
    expect(blockKind(empty)).toBe('h3');
    empty = apply(empty, c.insertTable(2, 3));
    const tables: PMNode[] = [];
    empty.doc.descendants((n) => { if (n.type.name === 'table') tables.push(n); });
    expect(tables).toHaveLength(1);
    expect(tables[0]!.childCount).toBe(2);
    expect(tables[0]!.child(0).childCount).toBe(3);
    expect(tables[0]!.child(0).child(0).type.name).toBe('table_header');
  });
});

describe('page plugins', () => {
  it('refuse huge pastes and hand pasted files to the uploader', () => {
    const onTooLarge = vi.fn();
    const onFiles = vi.fn();
    const plugins = buildPagePlugins(schema, { placeholder: 'Escribe…', onSave: vi.fn(), onLink: vi.fn(), onShortcuts: vi.fn(), onFiles, onTooLarge });
    const paste = plugins.find((p) => p.props.transformPastedHTML)!;
    expect(paste.props.transformPastedHTML!.call(paste, 'x'.repeat(MAX_PASTE_CHARS + 1), null as never)).toBe('');
    expect(onTooLarge).toHaveBeenCalled();
    expect(paste.props.transformPastedHTML!.call(paste, '<p>ok</p>', null as never)).toBe('<p>ok</p>');
    const file = new File(['x'], 'foto.png', { type: 'image/png' });
    const handled = paste.props.handlePaste!.call(paste, null as never, { clipboardData: { files: [file] } } as unknown as ClipboardEvent, null as never);
    expect(handled).toBe(true);
    expect(onFiles).toHaveBeenCalledWith([file], null);
  });
});
```

- [ ] **Step 3: Ejecutarlo y ver que falla**

Run: `cd frontend && pnpm vitest run src/lib/material/page/page-core.test.ts`
Expected: FAIL — `Failed to resolve import "./commands"`.

- [ ] **Step 4: Implementación mínima**

`src/lib/material/page/schema.ts`:

```ts
import { Schema, type MarkSpec, type NodeSpec } from 'prosemirror-model';
import { tableNodes } from 'prosemirror-tables';

/** Esquemas de enlace permitidos (los mismos que el sanitizador del servidor). */
export const SAFE_HREF = /^(https?:\/\/|mailto:)/i;
const YT_ID = /^[A-Za-z0-9_-]{11}$/;
const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;

export interface PageSchemaOptions {
  /** URL firmada (temporal) de un asset de la página, solo para pintarlo en el editor; el HTML que se guarda no la lleva. */
  resolveAssetUrl?: (assetId: string) => string | undefined;
}

/**
 * Esquema del editor de páginas (ADR 0028). Lo que no está aquí no entra al pegar (scripts, iframes, imágenes externas). Los
 * reproductores (`youtube`, `video`) son nodos tipados del grupo `embed`, solo en el nivel superior; los nombres coinciden con
 * `PageDocPolicy` del backend y su HTML con `PageSanitizer`.
 */
export function createPageSchema({ resolveAssetUrl }: PageSchemaOptions = {}): Schema {
  const nodes: Record<string, NodeSpec> = {
    doc: { content: '(block | embed)+' },
    paragraph: { group: 'block', content: 'inline*', parseDOM: [{ tag: 'p' }], toDOM: () => ['p', 0] },
    heading: {
      group: 'block', content: 'inline*', defining: true, attrs: { level: { default: 2 } },
      parseDOM: [
        { tag: 'h1', attrs: { level: 2 } }, { tag: 'h2', attrs: { level: 2 } }, { tag: 'h3', attrs: { level: 3 } },
        { tag: 'h4', attrs: { level: 4 } }, { tag: 'h5', attrs: { level: 4 } }, { tag: 'h6', attrs: { level: 4 } },
      ],
      toDOM: (node) => [`h${node.attrs.level as number}`, 0],
    },
    blockquote: { group: 'block', content: 'block+', defining: true, parseDOM: [{ tag: 'blockquote' }], toDOM: () => ['blockquote', 0] },
    code_block: {
      group: 'block', content: 'text*', marks: '', code: true, defining: true,
      parseDOM: [{ tag: 'pre', preserveWhitespace: 'full' }], toDOM: () => ['pre', ['code', 0]],
    },
    horizontal_rule: { group: 'block', parseDOM: [{ tag: 'hr' }], toDOM: () => ['hr'] },
    bullet_list: { group: 'block', content: 'list_item+', parseDOM: [{ tag: 'ul' }], toDOM: () => ['ul', 0] },
    ordered_list: { group: 'block', content: 'list_item+', attrs: { order: { default: 1 } }, parseDOM: [{ tag: 'ol' }], toDOM: () => ['ol', 0] },
    list_item: { content: 'paragraph block*', defining: true, parseDOM: [{ tag: 'li' }], toDOM: () => ['li', 0] },
    attachment: {
      group: 'block', atom: true, attrs: { assetId: {}, filename: { default: '' } },
      parseDOM: [{
        tag: 'p', priority: 60,
        getAttrs: (el) => {
          const a = el.querySelector(':scope > a[data-asset-id]');
          const id = a?.getAttribute('data-asset-id') ?? '';
          return a && el.childElementCount === 1 && UUID.test(id) ? { assetId: id, filename: a.textContent ?? '' } : false;
        },
      }],
      toDOM: (node) => ['p', ['a', { 'data-asset-id': node.attrs.assetId as string }, (node.attrs.filename as string) || 'archivo']],
    },
    youtube: {
      group: 'embed', atom: true, draggable: true, attrs: { videoId: {}, title: { default: '' } },
      parseDOM: [{
        tag: 'figure[data-embed="youtube"]',
        getAttrs: (el) => {
          const id = el.getAttribute('data-youtube-id') ?? '';
          return YT_ID.test(id) ? { videoId: id, title: el.textContent?.trim() ?? '' } : false;
        },
      }],
      toDOM: (node) => ['figure', { 'data-embed': 'youtube', 'data-youtube-id': node.attrs.videoId as string }, ['figcaption', (node.attrs.title as string) || 'YouTube']],
    },
    video: {
      group: 'embed', atom: true, draggable: true, attrs: { itemId: {}, title: { default: '' } },
      parseDOM: [{
        tag: 'figure[data-embed="video"]',
        getAttrs: (el) => {
          const id = el.getAttribute('data-item-id') ?? '';
          return UUID.test(id) ? { itemId: id, title: el.textContent?.trim() ?? '' } : false;
        },
      }],
      toDOM: (node) => ['figure', { 'data-embed': 'video', 'data-item-id': node.attrs.itemId as string }, ['figcaption', (node.attrs.title as string) || '']],
    },
    text: { group: 'inline' },
    hard_break: { inline: true, group: 'inline', selectable: false, parseDOM: [{ tag: 'br' }], toDOM: () => ['br'] },
    image: {
      inline: true, group: 'inline', draggable: true, attrs: { assetId: {}, alt: { default: '' } },
      parseDOM: [{
        tag: 'img[data-asset-id]',
        getAttrs: (el) => {
          const id = el.getAttribute('data-asset-id') ?? '';
          return UUID.test(id) ? { assetId: id, alt: el.getAttribute('alt') ?? '' } : false;
        },
      }],
      toDOM: (node) => {
        const src = resolveAssetUrl?.(node.attrs.assetId as string);
        return ['img', { 'data-asset-id': node.attrs.assetId as string, alt: node.attrs.alt as string, ...(src ? { src } : {}) }];
      },
    },
    ...tableNodes({ tableGroup: 'block', cellContent: 'paragraph+', cellAttributes: {} }),
  };
  const marks: Record<string, MarkSpec> = {
    link: {
      attrs: { href: {} }, inclusive: false,
      parseDOM: [{ tag: 'a[href]', getAttrs: (el) => { const href = el.getAttribute('href') ?? ''; return SAFE_HREF.test(href) ? { href } : false; } }],
      toDOM: (mark) => ['a', { href: mark.attrs.href as string, target: '_blank', rel: 'noopener noreferrer' }, 0],
    },
    strong: { parseDOM: [{ tag: 'strong' }, { tag: 'b', getAttrs: (el) => el.style.fontWeight !== 'normal' && null }], toDOM: () => ['strong', 0] },
    em: { parseDOM: [{ tag: 'em' }, { tag: 'i' }], toDOM: () => ['em', 0] },
    underline: { parseDOM: [{ tag: 'u' }], toDOM: () => ['u', 0] },
    strike: { parseDOM: [{ tag: 's' }, { tag: 'del' }, { tag: 'strike' }], toDOM: () => ['s', 0] },
    code: { parseDOM: [{ tag: 'code' }], toDOM: () => ['code', 0] },
  };
  return new Schema({ nodes, marks });
}
```

`src/lib/material/page/serialize.ts`:

```ts
import { DOMSerializer, type Node as PMNode, type Schema } from 'prosemirror-model';

/** HTML del documento para el servidor (que lo sanitiza otra vez): sin las URL firmadas de las imágenes, que caducan. */
export function docToHtml(doc: PMNode, schema: Schema): string {
  const container = document.createElement('div');
  container.appendChild(DOMSerializer.fromSchema(schema).serializeFragment(doc.content));
  container.querySelectorAll('img').forEach((img) => img.removeAttribute('src'));
  return container.innerHTML;
}
```

`src/lib/material/page/commands.ts`:

```ts
import { chainCommands, exitCode, setBlockType, toggleMark, wrapIn } from 'prosemirror-commands';
import { redo, undo } from 'prosemirror-history';
import type { MarkType, Node as PMNode, Schema } from 'prosemirror-model';
import type { Command, EditorState } from 'prosemirror-state';
import { liftListItem, sinkListItem, splitListItem, wrapInList } from 'prosemirror-schema-list';
import { addColumnAfter, addRowAfter, deleteTable, goToNextCell } from 'prosemirror-tables';

export type BlockKind = 'paragraph' | 'h2' | 'h3' | 'h4' | 'code' | 'other';

/** Comandos de la barra y de los atajos, construidos para un esquema concreto. */
export function pageCommands(schema: Schema) {
  const n = schema.nodes;
  const m = schema.marks;

  const insertAt = (node: PMNode, pos: number | null): Command => (state, dispatch) => {
    if (!dispatch) return true;
    const tr = pos === null ? state.tr.replaceSelectionWith(node) : state.tr.insert(Math.min(pos, state.doc.content.size), node);
    dispatch(tr.scrollIntoView());
    return true;
  };

  /** Los reproductores solo viven en el nivel superior: se insertan tras el bloque de primer nivel donde está el cursor. */
  const insertTopLevel = (node: PMNode): Command => (state, dispatch) => {
    if (!dispatch) return true;
    const { $from } = state.selection;
    const at = $from.depth > 0 ? $from.after(1) : state.doc.content.size;
    dispatch(state.tr.insert(at, node).scrollIntoView());
    return true;
  };

  const hardBreak: Command = (state, dispatch) => {
    if (dispatch) dispatch(state.tr.replaceSelectionWith(n.hard_break!.create()).scrollIntoView());
    return true;
  };

  return {
    undo, redo,
    bold: toggleMark(m.strong!), italic: toggleMark(m.em!), underline: toggleMark(m.underline!), strike: toggleMark(m.strike!), code: toggleMark(m.code!),
    paragraph: setBlockType(n.paragraph!),
    heading: (level: 2 | 3 | 4) => setBlockType(n.heading!, { level }),
    codeBlock: setBlockType(n.code_block!),
    bulletList: wrapInList(n.bullet_list!),
    orderedList: wrapInList(n.ordered_list!),
    blockquote: wrapIn(n.blockquote!),
    horizontalRule: insertAt(n.horizontal_rule!.create(), null),
    hardBreak: chainCommands(exitCode, hardBreak),
    splitListItem: splitListItem(n.list_item!),
    liftListItem: liftListItem(n.list_item!),
    sinkListItem: sinkListItem(n.list_item!),
    setLink: (href: string): Command => (state, dispatch) => {
      if (!dispatch) return true;
      const { from, to, empty } = state.selection;
      const mark = m.link!.create({ href });
      dispatch(empty ? state.tr.insert(from, schema.text(href, [mark])) : state.tr.removeMark(from, to, m.link!).addMark(from, to, mark));
      return true;
    },
    unlink: ((state, dispatch) => {
      const range = linkRange(state) ?? { from: state.selection.from, to: state.selection.to };
      if (dispatch) dispatch(state.tr.removeMark(range.from, range.to, m.link!));
      return true;
    }) as Command,
    insertImage: (assetId: string, alt: string, pos: number | null = null) => insertAt(n.image!.create({ assetId, alt }), pos),
    insertAttachment: (assetId: string, filename: string, pos: number | null = null) => insertAt(n.attachment!.create({ assetId, filename }), pos),
    insertYouTube: (videoId: string, title: string) => insertTopLevel(n.youtube!.create({ videoId, title })),
    insertVideo: (itemId: string, title: string) => insertTopLevel(n.video!.create({ itemId, title })),
    insertTable: (rows = 3, cols = 3): Command => (state, dispatch) => {
      if (!dispatch) return true;
      const cell = (type: 'table_header' | 'table_cell') => n[type]!.create(null, n.paragraph!.create());
      const header = n.table_row!.create(null, Array.from({ length: cols }, () => cell('table_header')));
      const body = Array.from({ length: Math.max(1, rows - 1) }, () => n.table_row!.create(null, Array.from({ length: cols }, () => cell('table_cell'))));
      dispatch(state.tr.replaceSelectionWith(n.table!.create(null, [header, ...body])).scrollIntoView());
      return true;
    },
    addRowAfter, addColumnAfter, deleteTable,
    nextCell: goToNextCell(1),
    previousCell: goToNextCell(-1),
  };
}

export type PageCommands = ReturnType<typeof pageCommands>;

export function isMarkActive(state: EditorState, type: MarkType | undefined): boolean {
  if (!type) return false;
  const { from, $from, to, empty } = state.selection;
  return empty ? Boolean(type.isInSet(state.storedMarks ?? $from.marks())) : state.doc.rangeHasMark(from, to, type);
}

export function blockKind(state: EditorState): BlockKind {
  const parent = state.selection.$from.parent;
  if (parent.type.name === 'paragraph') return 'paragraph';
  if (parent.type.name === 'heading') return `h${parent.attrs.level as 2 | 3 | 4}`;
  if (parent.type.name === 'code_block') return 'code';
  return 'other';
}

/** href del enlace bajo el cursor (para editarlo en el diálogo) o null. */
export function linkHref(state: EditorState): string | null {
  const type = state.schema.marks.link;
  const mark = type?.isInSet(state.selection.$from.marks());
  return mark ? (mark.attrs.href as string) : null;
}

function linkRange(state: EditorState): { from: number; to: number } | null {
  const type = state.schema.marks.link;
  if (!type) return null;
  const { $from } = state.selection;
  const start = $from.start();
  const found: { from: number; to: number }[] = [];
  $from.parent.forEach((child, offset) => {
    const from = start + offset;
    const to = from + child.nodeSize;
    if (type.isInSet(child.marks) && $from.pos >= from && $from.pos <= to) found.push({ from, to });
  });
  return found[0] ?? null;
}
```

`src/lib/material/page/plugins.ts`:

```ts
import { baseKeymap } from 'prosemirror-commands';
import { dropCursor } from 'prosemirror-dropcursor';
import { history } from 'prosemirror-history';
import { inputRules, textblockTypeInputRule, wrappingInputRule } from 'prosemirror-inputrules';
import { keymap } from 'prosemirror-keymap';
import type { Schema } from 'prosemirror-model';
import { Plugin } from 'prosemirror-state';
import { tableEditing } from 'prosemirror-tables';
import { Decoration, DecorationSet } from 'prosemirror-view';
import { pageCommands } from './commands';

/** Pegados por encima de esto se rechazan antes de parsearlos (el documento no puede superar 1 MiB). */
export const MAX_PASTE_CHARS = 2_000_000;

export interface PagePluginOptions {
  placeholder: string;
  onSave: () => void;
  onLink: () => void;
  onShortcuts: () => void;
  /** Archivos pegados o soltados en el editor (se suben a R2 y se insertan al terminar). */
  onFiles: (files: File[], pos: number | null) => void;
  onTooLarge: () => void;
}

export function buildPagePlugins(schema: Schema, o: PagePluginOptions): Plugin[] {
  const c = pageCommands(schema);
  const n = schema.nodes;
  return [
    tableEditing(),
    history(),
    inputRules({ rules: [
      wrappingInputRule(/^\s*([-+*])\s$/, n.bullet_list!),
      wrappingInputRule(/^(\d+)\.\s$/, n.ordered_list!, (match) => ({ order: Number(match[1]) }),
        (match, node) => node.childCount + (node.attrs.order as number) === Number(match[1])),
      wrappingInputRule(/^\s*>\s$/, n.blockquote!),
      textblockTypeInputRule(/^(#{2,4})\s$/, n.heading!, (match) => ({ level: match[1]!.length })),
      textblockTypeInputRule(/^```$/, n.code_block!),
    ] }),
    keymap({
      'Mod-z': c.undo, 'Shift-Mod-z': c.redo, 'Mod-y': c.redo,
      'Mod-b': c.bold, 'Mod-i': c.italic, 'Mod-u': c.underline, 'Mod-e': c.code, 'Shift-Mod-x': c.strike,
      'Mod-Alt-0': c.paragraph, 'Mod-Alt-2': c.heading(2), 'Mod-Alt-3': c.heading(3), 'Mod-Alt-4': c.heading(4),
      'Shift-Mod-8': c.bulletList, 'Shift-Mod-7': c.orderedList, 'Shift-Mod-b': c.blockquote,
      Enter: c.splitListItem, 'Mod-[': c.liftListItem, 'Mod-]': c.sinkListItem, 'Shift-Enter': c.hardBreak,
      // Fuera de una tabla devuelven false: Tab sigue moviendo el foco (sin trampa de teclado).
      Tab: c.nextCell, 'Shift-Tab': c.previousCell,
      'Mod-s': () => { o.onSave(); return true; },
      'Mod-k': () => { o.onLink(); return true; },
      'Mod-/': () => { o.onShortcuts(); return true; },
    }),
    keymap(baseKeymap),
    dropCursor({ color: 'var(--accent)', width: 2 }),
    new Plugin({
      props: {
        transformPastedHTML: (html) => { if (html.length > MAX_PASTE_CHARS) { o.onTooLarge(); return ''; } return html; },
        transformPastedText: (text) => { if (text.length > MAX_PASTE_CHARS) { o.onTooLarge(); return ''; } return text; },
        handlePaste: (_view, event) => {
          const files = Array.from(event.clipboardData?.files ?? []);
          if (!files.length) return false;
          o.onFiles(files, null);
          return true;
        },
        handleDrop: (view, event) => {
          const files = Array.from((event as DragEvent).dataTransfer?.files ?? []);
          if (!files.length) return false;
          event.preventDefault();
          o.onFiles(files, view.posAtCoords({ left: event.clientX, top: event.clientY })?.pos ?? null);
          return true;
        },
      },
    }),
    new Plugin({
      props: {
        decorations: (state) => {
          const first = state.doc.firstChild;
          if (state.doc.childCount !== 1 || !first?.isTextblock || first.content.size > 0) return null;
          return DecorationSet.create(state.doc, [Decoration.node(0, first.nodeSize, { class: 'is-empty', 'data-placeholder': o.placeholder })]);
        },
      },
    }),
  ];
}
```

- [ ] **Step 5: Ejecutar y ver que pasa**

Run: `cd frontend && pnpm vitest run src/lib/material/page && pnpm lint && pnpm typecheck`
Expected: PASS (4 tests).

- [ ] **Step 6: Commit**

```bash
git add frontend/package.json frontend/pnpm-lock.yaml frontend/src/lib/material/page
git commit -m "feat(frontend): núcleo del editor de páginas con ProseMirror (esquema, comandos, pegado seguro)

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 21: Autoguardado del borrador

**Files:**
- Create: `frontend/src/lib/material/page/autosave.ts`, `frontend/src/lib/material/page/autosave.test.ts`
- Create: `frontend/src/lib/utils/before-unload.ts`

**Interfaces:**
- Consumes: `isApiError` (`lib/api/problem`), `PageDocJson`.
- Produces: `PAGE_MAX_BYTES = 1_048_576`, `docBytes(doc) → number`, `type AutosaveStatus = 'idle' | 'pending' | 'saving' | 'saved' | 'error' | 'conflict' | 'tooLarge'`, `AutosaveState { status; savedAt; currentVersion }`, `AutosaveOptions { baseVersion; save(doc, baseVersion); delayMs? (1500); maxWaitMs? (10 000); maxBytes?; initialSavedAt? }`, `Autosave { schedule; flush; cancel; setBaseVersion; reportConflict; getState; subscribe; dispose }`, `createAutosave(options)`; `useBeforeUnload(active: boolean)`.

- [ ] **Step 1: Escribir el test que falla**

`autosave.test.ts`:

```ts
import { ApiError } from '@/lib/api/problem';
import type { PageDocJson } from '@/lib/api/types';
import { createAutosave, PAGE_MAX_BYTES } from './autosave';

const doc = (text: string): PageDocJson => ({ type: 'doc', content: [{ type: 'paragraph', content: [{ type: 'text', text }] }] });

describe('autosave', () => {
  beforeEach(() => vi.useFakeTimers());
  afterEach(() => vi.useRealTimers());

  it('debounces bursts of typing into one draft with the base version', async () => {
    const save = vi.fn(async () => ({ savedAt: '2026-10-07T10:00:00Z' }));
    const a = createAutosave({ baseVersion: 4, save });
    a.schedule(doc('h'));
    await vi.advanceTimersByTimeAsync(500);
    a.schedule(doc('ho'));
    await vi.advanceTimersByTimeAsync(500);
    a.schedule(doc('hola'));
    expect(a.getState().status).toBe('pending');
    await vi.advanceTimersByTimeAsync(1500);
    expect(save).toHaveBeenCalledTimes(1);
    expect(save).toHaveBeenCalledWith(doc('hola'), 4);
    expect(a.getState()).toMatchObject({ status: 'saved', savedAt: '2026-10-07T10:00:00Z' });
  });

  it('saves at least every ten seconds while typing without pause', async () => {
    const save = vi.fn(async () => ({ savedAt: 'x' }));
    const a = createAutosave({ baseVersion: 0, save });
    for (let i = 0; i < 12; i++) {
      a.schedule(doc(`v${i}`));
      await vi.advanceTimersByTimeAsync(1000);
    }
    expect(save.mock.calls.length).toBeGreaterThanOrEqual(1);
    expect(save.mock.calls[0]![0]).toEqual(doc('v9'));
  });

  it('stops on conflict until the base version changes', async () => {
    const save = vi.fn()
      .mockRejectedValueOnce(new ApiError(409, 'PAGE_CONFLICT', 'x', {}, { status: 409, code: 'PAGE_CONFLICT', currentVersion: 7 } as never))
      .mockResolvedValue({ savedAt: 'y' });
    const a = createAutosave({ baseVersion: 3, save });
    a.schedule(doc('mío'));
    await vi.advanceTimersByTimeAsync(1500);
    expect(a.getState()).toMatchObject({ status: 'conflict', currentVersion: 7 });
    a.schedule(doc('más'));
    await vi.advanceTimersByTimeAsync(5000);
    expect(save).toHaveBeenCalledTimes(1);
    a.setBaseVersion(7);
    await vi.advanceTimersByTimeAsync(1500);
    expect(save).toHaveBeenLastCalledWith(doc('más'), 7);
    expect(a.getState().status).toBe('saved');
  });

  it('never sends a document above 1 MiB', async () => {
    const save = vi.fn(async () => ({ savedAt: 'z' }));
    const a = createAutosave({ baseVersion: 0, save });
    a.schedule(doc('x'.repeat(PAGE_MAX_BYTES)));
    await vi.advanceTimersByTimeAsync(1500);
    expect(save).not.toHaveBeenCalled();
    expect(a.getState().status).toBe('tooLarge');
    a.schedule(doc('corto'));
    await vi.advanceTimersByTimeAsync(1500);
    expect(save).toHaveBeenCalledWith(doc('corto'), 0);
  });

  it('keeps the changes and retries after a network error', async () => {
    const save = vi.fn().mockRejectedValueOnce(new Error('red')).mockResolvedValue({ savedAt: 'w' });
    const a = createAutosave({ baseVersion: 0, save });
    a.schedule(doc('uno'));
    await vi.advanceTimersByTimeAsync(1500);
    expect(a.getState().status).toBe('error');
    await vi.advanceTimersByTimeAsync(1500);
    expect(save).toHaveBeenCalledTimes(2);
    expect(save).toHaveBeenLastCalledWith(doc('uno'), 0);
    expect(a.getState().status).toBe('saved');
  });
});
```

- [ ] **Step 2: Ejecutarlo y ver que falla**

Run: `cd frontend && pnpm vitest run src/lib/material/page/autosave.test.ts`
Expected: FAIL — `Failed to resolve import "./autosave"`.

- [ ] **Step 3: Implementación mínima**

`src/lib/material/page/autosave.ts`:

```ts
import { isApiError } from '@/lib/api/problem';
import type { PageDocJson } from '@/lib/api/types';

export const PAGE_MAX_BYTES = 1_048_576;
export type AutosaveStatus = 'idle' | 'pending' | 'saving' | 'saved' | 'error' | 'conflict' | 'tooLarge';
export interface AutosaveState { readonly status: AutosaveStatus; readonly savedAt: string | null; readonly currentVersion: number | null }
export interface AutosaveOptions {
  baseVersion: number;
  save: (doc: PageDocJson, baseVersion: number) => Promise<{ savedAt: string }>;
  delayMs?: number;
  maxWaitMs?: number;
  maxBytes?: number;
  initialSavedAt?: string | null;
}
export interface Autosave {
  schedule(doc: PageDocJson): void;
  flush(): Promise<void>;
  cancel(): void;
  setBaseVersion(version: number): void;
  reportConflict(currentVersion: number): void;
  getState(): AutosaveState;
  subscribe(listener: () => void): () => void;
  /** Cancela el temporizador (desmontaje). El objeto sigue usable: el modo estricto de React vuelve a montar. */
  dispose(): void;
}

export function docBytes(doc: unknown): number {
  return new TextEncoder().encode(JSON.stringify(doc)).length;
}

/**
 * Autoguardado del borrador (ADR 0028): espera `delayMs` tras el último cambio (y como mucho `maxWaitMs` escribiendo sin parar),
 * envía un único guardado a la vez con la versión base, nunca envía un documento mayor que `maxBytes` y, ante 409
 * PAGE_CONFLICT, se detiene hasta que la persona elija (cargar la versión actual o sobrescribir → `setBaseVersion`).
 * Los errores de red conservan los cambios y se reintentan.
 */
export function createAutosave({ baseVersion, save, delayMs = 1500, maxWaitMs = 10_000, maxBytes = PAGE_MAX_BYTES, initialSavedAt = null }: AutosaveOptions): Autosave {
  let base = baseVersion;
  let state: AutosaveState = { status: 'idle', savedAt: initialSavedAt, currentVersion: null };
  let pending: PageDocJson | null = null;
  let firstPendingAt: number | null = null;
  let timer: ReturnType<typeof setTimeout> | null = null;
  let inFlight: Promise<void> | null = null;
  const listeners = new Set<() => void>();
  const set = (patch: Partial<AutosaveState>) => { state = { ...state, ...patch }; for (const l of listeners) l(); };
  const clear = () => { if (timer) clearTimeout(timer); timer = null; };

  function arm() {
    clear();
    const now = Date.now();
    firstPendingAt ??= now;
    timer = setTimeout(() => { void run(); }, Math.max(0, Math.min(delayMs, firstPendingAt + maxWaitMs - now)));
  }

  async function run(): Promise<void> {
    clear();
    if (inFlight) await inFlight;
    if (!pending || state.status === 'conflict') return;
    const doc = pending;
    if (docBytes(doc) > maxBytes) { set({ status: 'tooLarge' }); return; }
    pending = null;
    firstPendingAt = null;
    set({ status: 'saving' });
    inFlight = save(doc, base).then(
      (r) => { set({ status: pending ? 'pending' : 'saved', savedAt: r.savedAt }); },
      (e: unknown) => {
        pending ??= doc;
        if (isApiError(e) && e.code === 'PAGE_CONFLICT') {
          const current = Number((e.problem as unknown as { currentVersion?: number } | undefined)?.currentVersion);
          set({ status: 'conflict', currentVersion: Number.isFinite(current) ? current : null });
        } else {
          set({ status: 'error' });
        }
      },
    ).finally(() => { inFlight = null; });
    await inFlight;
    if (pending && (state.status === 'pending' || state.status === 'error')) arm();
  }

  return {
    schedule(doc) {
      pending = doc;
      if (state.status === 'conflict') return;                // no se escribe nada hasta que la persona elija
      if (state.status !== 'saving') set({ status: 'pending' });
      arm();
    },
    flush: () => run(),
    cancel() {
      clear();
      pending = null;
      firstPendingAt = null;
      if (state.status === 'pending' || state.status === 'tooLarge' || state.status === 'error') set({ status: 'idle' });
    },
    setBaseVersion(version) {
      base = version;
      if (state.status === 'conflict') set({ status: pending ? 'pending' : 'idle', currentVersion: null });
      if (pending) arm();
    },
    reportConflict(currentVersion) {
      clear();
      set({ status: 'conflict', currentVersion });
    },
    getState: () => state,
    subscribe(listener) {
      listeners.add(listener);
      return () => { listeners.delete(listener); };
    },
    dispose() { clear(); },
  };
}
```

`src/lib/utils/before-unload.ts`:

```ts
'use client';
import { useEffect } from 'react';

/** Avisa al cerrar o recargar la pestaña mientras `active` (cambios sin guardar, subidas en curso). */
export function useBeforeUnload(active: boolean) {
  useEffect(() => {
    if (!active) return;
    const onBeforeUnload = (e: BeforeUnloadEvent) => {
      e.preventDefault();
      try { e.returnValue = ''; } catch { /* navegadores antiguos lo necesitan; algunos entornos no lo admiten */ }
    };
    window.addEventListener('beforeunload', onBeforeUnload);
    return () => window.removeEventListener('beforeunload', onBeforeUnload);
  }, [active]);
}
```

- [ ] **Step 4: Ejecutar y ver que pasa**

Run: `cd frontend && pnpm vitest run src/lib/material/page && pnpm lint && pnpm typecheck`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add frontend/src/lib/material/page/autosave.ts frontend/src/lib/material/page/autosave.test.ts frontend/src/lib/utils/before-unload.ts
git commit -m "feat(frontend): autoguardado del borrador con espera, conflicto de versión y límite de tamaño

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 22: Pantalla del editor de páginas

**Files:**
- Create: `frontend/src/components/ui/rich-content-classes.ts` (tipografía compartida con el visor de la Task 23)
- Create: `frontend/src/app/tenant/(focus)/layout.tsx`
- Create: `frontend/src/app/tenant/(focus)/courses/[id]/pages/[itemId]/{page,page-editor-screen,editor-skeleton,lazy,page-editor,editor-toolbar,link-dialog,insert-video-dialog}.tsx`
- Create: `frontend/src/app/tenant/(focus)/courses/[id]/pages/[itemId]/page-editor.test.tsx`

**Interfaces:**
- Consumes: `requireSession` (`lib/auth/server`), `UploadTrayHost` (Task 16), `usePage`, `savePage`, `saveDraft`, `discardDraft`, `uploadPageAsset` (Task 11), `createPageSchema`, `SAFE_HREF`, `pageCommands`, `linkHref`, `blockKind`, `isMarkActive`, `buildPagePlugins`, `docToHtml` (Task 20), `createAutosave`, `docBytes`, `PAGE_MAX_BYTES`, `useBeforeUnload` (Task 21), `useMaterialActions(courseId).renameItem`, `useCourseMaterial` (Fase 1), `youTubeId`, `isVideoFile`, `contentTypeOf`, `isAllowedMaterialType` (Fase 1), `ShortcutsDialog` (Task 19).
- Produces: `richContentClassName` (en `ui/rich-content-classes.ts`; la Task 23 lo reexporta desde `ui/rich-content.tsx`); ruta `/courses/[id]/pages/[itemId]` a pantalla completa (grupo `(focus)`, sin el shell, con sesión y bandeja); `PageEditorScreen({ courseId, itemId })`; `EditorSkeleton()`; `LazyPageEditor` (`next/dynamic`, `ssr: false`); `PageEditor({ courseId, page, onReload, onViewReady?, autosaveDelayMs? })`; `EDITOR_CLASS`; `EditorToolbar({ state, commands, label, onCommand, onLink, onImage, onAttachment, onVideo, onShortcuts })`; `LinkDialog({ open, onOpenChange, initialHref, onApply })`; `InsertVideoDialog({ open, onOpenChange, courseId, onYouTube, onVideo })`.

- [ ] **Step 1: Rutas de Next 16 y tipografía compartida**

Lee `node_modules/next/dist/docs/01-app/` sobre *route groups* (regla de `frontend/AGENTS.md`) y confirma que dos grupos (`(app)` y `(focus)`) pueden compartir el segmento `courses/[id]` mientras sus páginas no resuelvan a la misma URL, y que ambos deben usar el mismo nombre de parámetro (`[id]`).

Crea `src/components/ui/rich-content-classes.ts` (solo clases con tokens; la Task 23 lo reexporta junto a `RichContent`):

```ts
import { cn } from '@/lib/utils/cn';

/** Tipografía del contenido de una página: la usan el visor (RichContent) y la superficie del editor (lo que se escribe es lo que se verá). */
export const richContentClassName = cn(
  'max-w-none text-base leading-relaxed text-fg-default',
  '[&_h2]:mb-5 [&_h2]:mt-9 [&_h2]:text-xl [&_h2]:font-semibold [&_h2]:tracking-tight [&_h2]:text-fg-primary',
  '[&_h3]:mb-4 [&_h3]:mt-8 [&_h3]:text-lg [&_h3]:font-semibold [&_h3]:text-fg-primary [&_h4]:mb-3 [&_h4]:mt-7 [&_h4]:font-semibold',
  '[&_p]:my-5 [&_ul]:my-5 [&_ul]:list-disc [&_ul]:pl-9 [&_ol]:my-5 [&_ol]:list-decimal [&_ol]:pl-9 [&_li]:my-2',
  '[&_blockquote]:my-6 [&_blockquote]:border-l-4 [&_blockquote]:border-border-default [&_blockquote]:pl-6 [&_blockquote]:text-fg-muted',
  '[&_pre]:my-6 [&_pre]:overflow-x-auto [&_pre]:rounded-lg [&_pre]:bg-bg-sunken [&_pre]:p-6 [&_pre]:font-mono [&_pre]:text-sm [&_code]:font-mono [&_code]:text-sm',
  '[&_hr]:my-8 [&_hr]:border-border-subtle [&_a]:text-fg-link [&_a]:underline [&_a:hover]:text-fg-link-hover',
  '[&_img]:my-5 [&_img]:h-auto [&_img]:max-w-full [&_img]:rounded-lg',
  '[&_table]:my-6 [&_table]:block [&_table]:max-w-full [&_table]:overflow-x-auto [&_table]:border-collapse [&_table]:text-sm',
  '[&_th]:border [&_th]:border-border-subtle [&_th]:bg-fill-subtle [&_th]:px-4 [&_th]:py-3 [&_th]:text-left [&_th]:font-semibold',
  '[&_td]:border [&_td]:border-border-subtle [&_td]:px-4 [&_td]:py-3 [&_td]:align-top',
);
```

- [ ] **Step 2: Escribir el test que falla**

`page-editor.test.tsx`:

```tsx
import type { EditorView } from 'prosemirror-view';
import type { PageDto } from '@/lib/api/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { act, renderWithProviders as render, screen, userEvent, waitFor } from '@/test/render';
import { PageEditor } from './page-editor';
import { PageEditorScreen } from './page-editor-screen';

beforeAll(() => {
  // jsdom no calcula geometría ni tiene ClipboardEvent: ProseMirror los usa al pegar y al desplazar la selección.
  Range.prototype.getBoundingClientRect = () => new DOMRect();
  Range.prototype.getClientRects = () => ({ length: 0, item: () => null, [Symbol.iterator]: [][Symbol.iterator] }) as unknown as DOMRectList;
  document.elementFromPoint = () => null;
  if (!('ClipboardEvent' in window)) vi.stubGlobal('ClipboardEvent', class extends Event {});
});

type Call = { url: string; method: string; body?: Record<string, unknown> };

const page = (overrides: Partial<PageDto> = {}): PageDto => ({
  itemId: 'p1', courseId: 'c1', sectionId: 's1', title: 'Unidad 1: introducción', status: 'DRAFT', version: 2,
  doc: { type: 'doc', content: [{ type: 'paragraph', content: [{ type: 'text', text: 'Hola' }] }] }, html: '<p>Hola</p>',
  updatedAt: '2026-10-07T10:00:00Z', draft: null, assets: [], ...overrides,
});

function mockApi(calls: Call[], draftResponse?: () => Response) {
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
    const url = String(input);
    const method = init?.method ?? 'GET';
    const body = init?.body ? (JSON.parse(String(init.body)) as Record<string, unknown>) : undefined;
    calls.push({ url, method, body });
    if (url.endsWith('/page/draft') && method === 'PUT') {
      return draftResponse ? draftResponse() : Response.json({ baseVersion: body!.baseVersion, savedAt: '2026-10-07T10:05:00Z' });
    }
    if (url.endsWith('/page') && method === 'PUT') return Response.json({ ...page(), version: (body!.baseVersion as number) + 1, html: body!.html });
    if (url.endsWith('/material')) return Response.json({ courseId: 'c1', canEdit: true, sections: [] });
    return Response.json({});
  });
}

async function renderEditor(p: PageDto, calls: Call[], draftResponse?: () => Response) {
  mockApi(calls, draftResponse);
  let view: EditorView | null = null;
  const utils = render(<PageEditor courseId="c1" page={p} onReload={vi.fn()} autosaveDelayMs={10} onViewReady={(v) => { view = v; }} />);
  await waitFor(() => expect(view).not.toBeNull());
  return { ...utils, view: () => view! };
}

describe('PageEditor', () => {
  beforeEach(() => vi.restoreAllMocks());

  it('renders the document with an accessible toolbar', async () => {
    const { container } = await renderEditor(page(), []);
    expect(screen.getByRole('toolbar', { name: 'Formato' })).toBeInTheDocument();
    expect(screen.getByRole('textbox', { name: 'Contenido de la página' })).toHaveTextContent('Hola');
    expect(screen.getByRole('button', { name: 'Renombrar «Unidad 1: introducción»' })).toBeInTheDocument();
    await expectNoA11yViolations(container);
  });

  it('autosaves a draft after a pause and saves the page with its HTML', async () => {
    const calls: Call[] = [];
    const { view } = await renderEditor(page(), calls);
    act(() => { const v = view(); v.dispatch(v.state.tr.insertText(' mundo', 5)); });
    await waitFor(() => expect(calls).toContainEqual({ url: '/bff/tenant/items/p1/page/draft', method: 'PUT',
      body: { doc: { type: 'doc', content: [{ type: 'paragraph', content: [{ type: 'text', text: 'Hola mundo' }] }] }, baseVersion: 2 } }));
    expect(await screen.findByText(/Borrador guardado a las/)).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(calls).toContainEqual(expect.objectContaining({ url: '/bff/tenant/items/p1/page', method: 'PUT',
      body: expect.objectContaining({ html: '<p>Hola mundo</p>', baseVersion: 2 }) })));
    expect(await screen.findByText('Página guardada')).toBeInTheDocument();
  });

  it('shows the conflict and lets the teacher overwrite', async () => {
    const calls: Call[] = [];
    const conflict = () => new Response(JSON.stringify({ status: 409, code: 'PAGE_CONFLICT', detail: 'x', currentVersion: 5 }),
      { status: 409, headers: { 'content-type': 'application/problem+json' } });
    const { view } = await renderEditor(page(), calls, conflict);
    act(() => { const v = view(); v.dispatch(v.state.tr.insertText('!', 5)); });
    expect(await screen.findByText('Otra persona guardó una versión más nueva')).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: 'Sobrescribir con mis cambios' }));
    await waitFor(() => expect(calls).toContainEqual(expect.objectContaining({ url: '/bff/tenant/items/p1/page', method: 'PUT',
      body: expect.objectContaining({ baseVersion: 5 }) })));
  });

  it('offers to recover an unsaved draft', async () => {
    const draftDoc = { type: 'doc' as const, content: [{ type: 'paragraph', content: [{ type: 'text', text: 'Borrador sin guardar' }] }] };
    await renderEditor(page({ draft: { doc: draftDoc, baseVersion: 2, savedAt: '2026-10-07T09:00:00Z' } }), []);
    expect(screen.getByText(/Hay cambios sin guardar del/)).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: 'Recuperar' }));
    expect(screen.getByRole('textbox', { name: 'Contenido de la página' })).toHaveTextContent('Borrador sin guardar');
    expect(screen.queryByText(/Hay cambios sin guardar del/)).toBeNull();
  });

  it('drops scripts and foreign images when pasting', async () => {
    const { view } = await renderEditor(page(), []);
    act(() => { view().pasteHTML('<p>ok</p><img src="x" onerror="alert(1)"><script>alert(1)</script>'); });
    const json = JSON.stringify(view().state.doc.toJSON());
    expect(json).toContain('ok');
    expect(json).not.toContain('"image"');
    expect(screen.getByRole('textbox', { name: 'Contenido de la página' }).innerHTML).not.toMatch(/onerror|<script/);
  });

  it('refuses huge pastes', async () => {
    const { view } = await renderEditor(page(), []);
    act(() => { view().pasteHTML(`<p>${'x'.repeat(2_000_001)}</p>`); });
    expect(await screen.findByText('El contenido pegado es demasiado grande.')).toBeInTheDocument();
    expect(view().state.doc.textContent).toBe('Hola');
  });
});

describe('PageEditorScreen', () => {
  beforeEach(() => vi.restoreAllMocks());

  it('shows a recoverable error and a way back to the course', async () => {
    vi.spyOn(globalThis, 'fetch').mockImplementation(async () => new Response(JSON.stringify({ status: 500, code: 'INTERNAL_ERROR', detail: 'x' }),
      { status: 500, headers: { 'content-type': 'application/problem+json' } }));
    render(<PageEditorScreen courseId="c1" itemId="p1" />);
    expect(await screen.findByText('No se pudo abrir la página.')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Reintentar' })).toBeInTheDocument();
    expect(screen.getByRole('link', { name: /Volver al curso/ })).toHaveAttribute('href', '/courses/c1');
  });
});
```

- [ ] **Step 3: Ejecutarlo y ver que falla**

Run: `cd frontend && pnpm vitest run "src/app/tenant/(focus)"`
Expected: FAIL — `Failed to resolve import "./page-editor"`.

- [ ] **Step 4: Ruta, layout, pantalla y carga diferida**

`src/app/tenant/(focus)/layout.tsx`:

```tsx
import { headers } from 'next/headers';
import type { ReactNode } from 'react';
import { UploadTrayHost } from '@/components/material/upload-tray-host';
import { requireSession } from '@/lib/auth/server';

/** Pantallas a pantalla completa (sin el shell): el editor de páginas. Misma sesión que (app) y la misma bandeja de subidas. */
export default async function FocusLayout({ children }: { children: ReactNode }) {
  const h = await headers();
  await requireSession(h.get('x-pathname') ?? '/');
  return (
    <main id="main" className="min-h-dvh bg-bg-app">
      {children}
      <UploadTrayHost />
    </main>
  );
}
```

`…/pages/[itemId]/page.tsx`:

```tsx
import { PageEditorScreen } from './page-editor-screen';

export default async function CoursePageEditorRoute({ params }: { params: Promise<{ id: string; itemId: string }> }) {
  const { id, itemId } = await params;
  return <PageEditorScreen courseId={id} itemId={itemId} />;
}
```

`…/editor-skeleton.tsx`:

```tsx
import { Skeleton } from '@/components/ui/skeleton';

export function EditorSkeleton() {
  return (
    <div className="grid gap-5" aria-busy="true">
      <Skeleton className="h-9 w-1/2" />
      <Skeleton className="h-control" />
      <Skeleton className="h-[50dvh]" />
    </div>
  );
}
```

`…/lazy.tsx`:

```tsx
'use client';
import dynamic from 'next/dynamic';
import { EditorSkeleton } from './editor-skeleton';

/** El editor (ProseMirror ≈ 75 KB gzip) solo se descarga al abrir una página; sin SSR: necesita el DOM. */
export const LazyPageEditor = dynamic(() => import('./page-editor').then((m) => m.PageEditor), { ssr: false, loading: () => <EditorSkeleton /> });
```

`…/page-editor-screen.tsx`:

```tsx
'use client';
import { ChevronLeft } from 'lucide-react';
import NextLink from 'next/link';
import { useTranslations } from 'next-intl';
import { useState } from 'react';
import { Alert, Button, buttonVariants } from '@/components/ui';
import { usePage } from '@/lib/material/page-api';
import { EditorSkeleton } from './editor-skeleton';
import { LazyPageEditor } from './lazy';

export function PageEditorScreen({ courseId, itemId }: { courseId: string; itemId: string }) {
  const t = useTranslations('pageEditor');
  const tc = useTranslations('common');
  const { data, isPending, isError, refetch } = usePage(itemId);
  const [generation, setGeneration] = useState(0);
  /** «Cargar la versión actual»: se vuelve a pedir la página y el editor se monta de nuevo con ella. */
  const reload = async () => { await refetch(); setGeneration((g) => g + 1); };
  return (
    <div className="mx-auto grid w-full max-w-4xl gap-7 px-6 py-8 sm:px-9">
      <div>
        <NextLink href={`/courses/${courseId}`} className={buttonVariants({ variant: 'ghost', size: 'sm' })}>
          <ChevronLeft aria-hidden strokeWidth={1.75} className="size-icon" />{t('back')}
        </NextLink>
      </div>
      {isPending ? <EditorSkeleton />
        : isError || !data
          ? <Alert tone="danger" action={<Button variant="secondary" size="sm" onClick={() => void refetch()}>{tc('retry')}</Button>}>{t('loadError')}</Alert>
          : <LazyPageEditor key={`${data.itemId}:${data.version}:${generation}`} courseId={courseId} page={data} onReload={reload} />}
    </div>
  );
}
```

- [ ] **Step 5: Barra de formato y diálogos**

`…/editor-toolbar.tsx`:

```tsx
'use client';
import {
  Bold, ChevronDown, Clapperboard, Code, Heading, ImagePlus, Italic, Keyboard, Link2, List, ListOrdered, Minus, Paperclip, Quote,
  Redo2, Strikethrough, Table, Underline, Undo2,
} from 'lucide-react';
import { useTranslations } from 'next-intl';
import type { Command, EditorState } from 'prosemirror-state';
import { useRef, type KeyboardEvent, type MouseEvent, type ReactNode } from 'react';
import { Button, DropdownMenu, DropdownMenuContent, DropdownMenuItem, DropdownMenuTrigger, IconButton } from '@/components/ui';
import { blockKind, isMarkActive, linkHref, type PageCommands } from '@/lib/material/page/commands';

const ICON = { 'aria-hidden': true, strokeWidth: 1.75 } as const;

export interface EditorToolbarProps {
  state: EditorState; commands: PageCommands; label: string; onCommand: (cmd: Command) => void;
  onLink: () => void; onImage: () => void; onAttachment: () => void; onVideo: () => void; onShortcuts: () => void;
}

/** Barra de formato (patrón toolbar de WAI-ARIA): una sola parada de tabulación; ←/→/Inicio/Fin para moverse dentro. */
export function EditorToolbar({ state, commands, label, onCommand, onLink, onImage, onAttachment, onVideo, onShortcuts }: EditorToolbarProps) {
  const t = useTranslations('pageEditor');
  const bar = useRef<HTMLDivElement>(null);
  const marks = state.schema.marks;
  const kind = blockKind(state);
  const blockLabel = kind === 'paragraph' ? t('paragraph') : kind === 'code' ? t('codeBlock')
    : kind === 'other' ? t('blockStyle') : t('heading', { level: Number(kind.slice(1)) });
  const inTable = commands.addRowAfter(state);

  const onKeyDown = (e: KeyboardEvent<HTMLDivElement>) => {
    if (!['ArrowLeft', 'ArrowRight', 'Home', 'End'].includes(e.key)) return;
    const buttons = Array.from(bar.current?.querySelectorAll<HTMLButtonElement>('button:not([disabled])') ?? []);
    const index = buttons.indexOf(document.activeElement as HTMLButtonElement);
    if (index < 0) return;
    e.preventDefault();
    const next = e.key === 'Home' ? 0 : e.key === 'End' ? buttons.length - 1 : (index + (e.key === 'ArrowRight' ? 1 : -1) + buttons.length) % buttons.length;
    buttons.forEach((b, i) => b.setAttribute('tabindex', i === next ? '0' : '-1'));
    buttons[next]!.focus();
  };
  // Con el ratón, los botones no deben robar el foco (ni la selección) al editor.
  const keepFocus = (e: MouseEvent<HTMLDivElement>) => { if ((e.target as HTMLElement).closest('button')) e.preventDefault(); };
  const tool = (name: string, icon: ReactNode, action: () => void, pressed?: boolean) => (
    <IconButton label={name} variant="ghost" size="sm" tabIndex={-1} aria-pressed={pressed} onClick={action}>{icon}</IconButton>
  );
  const separator = <span aria-hidden className="mx-2 h-7 w-px bg-border-subtle" />;

  return (
    <div ref={bar} role="toolbar" aria-label={label} onKeyDown={onKeyDown} onMouseDown={keepFocus}
      className="sticky top-0 z-20 flex flex-wrap items-center gap-1 rounded-xl border border-border-subtle bg-bg-elevated px-3 py-2 shadow-sm">
      <IconButton label={t('undo')} variant="ghost" size="sm" tabIndex={0} onClick={() => onCommand(commands.undo)}><Undo2 {...ICON} /></IconButton>
      {tool(t('redo'), <Redo2 {...ICON} />, () => onCommand(commands.redo))}
      {separator}
      <DropdownMenu>
        <DropdownMenuTrigger asChild>
          <Button variant="ghost" size="sm" tabIndex={-1} aria-label={`${t('blockStyle')}: ${blockLabel}`} leading={<Heading {...ICON} />} trailing={<ChevronDown {...ICON} />}>
            {blockLabel}
          </Button>
        </DropdownMenuTrigger>
        <DropdownMenuContent align="start">
          <DropdownMenuItem onSelect={() => onCommand(commands.paragraph)}>{t('paragraph')}</DropdownMenuItem>
          {([2, 3, 4] as const).map((level) => (
            <DropdownMenuItem key={level} onSelect={() => onCommand(commands.heading(level))}>{t('heading', { level })}</DropdownMenuItem>
          ))}
          <DropdownMenuItem onSelect={() => onCommand(commands.codeBlock)}>{t('codeBlock')}</DropdownMenuItem>
        </DropdownMenuContent>
      </DropdownMenu>
      {separator}
      {tool(t('bold'), <Bold {...ICON} />, () => onCommand(commands.bold), isMarkActive(state, marks.strong))}
      {tool(t('italic'), <Italic {...ICON} />, () => onCommand(commands.italic), isMarkActive(state, marks.em))}
      {tool(t('underline'), <Underline {...ICON} />, () => onCommand(commands.underline), isMarkActive(state, marks.underline))}
      {tool(t('strike'), <Strikethrough {...ICON} />, () => onCommand(commands.strike), isMarkActive(state, marks.strike))}
      {tool(t('code'), <Code {...ICON} />, () => onCommand(commands.code), isMarkActive(state, marks.code))}
      {separator}
      {tool(t('bulletList'), <List {...ICON} />, () => onCommand(commands.bulletList))}
      {tool(t('orderedList'), <ListOrdered {...ICON} />, () => onCommand(commands.orderedList))}
      {tool(t('blockquote'), <Quote {...ICON} />, () => onCommand(commands.blockquote))}
      {tool(t('horizontalRule'), <Minus {...ICON} />, () => onCommand(commands.horizontalRule))}
      {separator}
      {tool(t('link'), <Link2 {...ICON} />, onLink, linkHref(state) !== null)}
      {tool(t('image'), <ImagePlus {...ICON} />, onImage)}
      {tool(t('attachment'), <Paperclip {...ICON} />, onAttachment)}
      {tool(t('video'), <Clapperboard {...ICON} />, onVideo)}
      <DropdownMenu>
        <DropdownMenuTrigger asChild>
          <IconButton label={t('table')} variant="ghost" size="sm" tabIndex={-1}><Table {...ICON} /></IconButton>
        </DropdownMenuTrigger>
        <DropdownMenuContent align="start">
          <DropdownMenuItem onSelect={() => onCommand(commands.insertTable(3, 3))}>{t('insertTable')}</DropdownMenuItem>
          <DropdownMenuItem disabled={!inTable} onSelect={() => onCommand(commands.addRowAfter)}>{t('addRow')}</DropdownMenuItem>
          <DropdownMenuItem disabled={!inTable} onSelect={() => onCommand(commands.addColumnAfter)}>{t('addColumn')}</DropdownMenuItem>
          <DropdownMenuItem disabled={!inTable} tone="danger" onSelect={() => onCommand(commands.deleteTable)}>{t('deleteTable')}</DropdownMenuItem>
        </DropdownMenuContent>
      </DropdownMenu>
      {separator}
      {tool(t('shortcuts'), <Keyboard {...ICON} />, onShortcuts)}
    </div>
  );
}
```

`…/link-dialog.tsx`:

```tsx
'use client';
import { useTranslations } from 'next-intl';
import { useId, useState, type FormEvent } from 'react';
import { Button, Dialog, DialogContent, DialogFooter, Field, Input } from '@/components/ui';
import { SAFE_HREF } from '@/lib/material/page/schema';

export interface LinkDialogProps { open: boolean; onOpenChange: (open: boolean) => void; initialHref: string | null; onApply: (href: string | null) => void }

export function LinkDialog({ open, onOpenChange, initialHref, onApply }: LinkDialogProps) {
  const t = useTranslations('pageEditor');
  const tc = useTranslations('common');
  return (
    <Dialog open={open} onOpenChange={onOpenChange}>
      <DialogContent title={t('linkTitle')} closeLabel={tc('close')}>
        <LinkForm initialHref={initialHref} onApply={onApply} onClose={() => onOpenChange(false)} />
      </DialogContent>
    </Dialog>
  );
}

function LinkForm({ initialHref, onApply, onClose }: { initialHref: string | null; onApply: (href: string | null) => void; onClose: () => void }) {
  const t = useTranslations('pageEditor');
  const tc = useTranslations('common');
  const id = useId();
  const [href, setHref] = useState(initialHref ?? '');
  const [error, setError] = useState<string | null>(null);
  const submit = (e: FormEvent) => {
    e.preventDefault();
    const value = href.trim();
    if (!SAFE_HREF.test(value)) { setError(t('linkInvalid')); return; }
    onApply(value);
    onClose();
  };
  return (
    <form onSubmit={submit} noValidate className="grid gap-7">
      <Field htmlFor={id} label={t('linkUrl')} error={error ?? undefined} required requiredLabel={tc('required')}>
        <Input id={id} type="url" inputMode="url" autoComplete="off" value={href} onChange={(e) => setHref(e.target.value)} invalid={Boolean(error)} />
      </Field>
      <DialogFooter className="mt-0">
        {initialHref ? <Button variant="secondary" onClick={() => { onApply(null); onClose(); }}>{t('unlink')}</Button> : null}
        <Button variant="secondary" onClick={onClose}>{tc('cancel')}</Button>
        <Button type="submit">{t('linkApply')}</Button>
      </DialogFooter>
    </form>
  );
}
```

`…/insert-video-dialog.tsx`:

```tsx
'use client';
import { useTranslations } from 'next-intl';
import { useId, useState, type FormEvent } from 'react';
import { Button, Dialog, DialogContent, DialogFooter, Field, Input } from '@/components/ui';
import { youTubeId } from '@/lib/material/files';
import { useCourseMaterial } from '@/lib/material/hooks';

export interface InsertVideoDialogProps {
  open: boolean; onOpenChange: (open: boolean) => void; courseId: string;
  onYouTube: (videoId: string, caption: string) => void; onVideo: (itemId: string, caption: string) => void;
}

/** Vídeo dentro de una página: un enlace de YouTube o un vídeo ya subido al curso (Bunny, Fase 2). Nunca un iframe pegado. */
export function InsertVideoDialog({ open, onOpenChange, courseId, onYouTube, onVideo }: InsertVideoDialogProps) {
  const t = useTranslations('pageEditor');
  const tc = useTranslations('common');
  return (
    <Dialog open={open} onOpenChange={onOpenChange}>
      <DialogContent title={t('videoTitle')} closeLabel={tc('close')}>
        <VideoForm courseId={courseId} onYouTube={onYouTube} onVideo={onVideo} onClose={() => onOpenChange(false)} />
      </DialogContent>
    </Dialog>
  );
}

function VideoForm({ courseId, onYouTube, onVideo, onClose }: Omit<InsertVideoDialogProps, 'open' | 'onOpenChange'> & { onClose: () => void }) {
  const t = useTranslations('pageEditor');
  const tc = useTranslations('common');
  const urlId = useId();
  const captionId = useId();
  const listId = useId();
  const { data } = useCourseMaterial(courseId, 'editor');
  const videos = (data?.sections ?? []).flatMap((s) => s.items).filter((i) => i.kind === 'VIDEO' && i.video?.provider === 'BUNNY');
  const [url, setUrl] = useState('');
  const [caption, setCaption] = useState('');
  const [error, setError] = useState<string | null>(null);
  const submit = (e: FormEvent) => {
    e.preventDefault();
    const id = youTubeId(url);
    if (!id) { setError(t('videoInvalid')); return; }
    onYouTube(id, caption.trim());
    onClose();
  };
  return (
    <div className="grid gap-8">
      <form onSubmit={submit} noValidate className="grid gap-6">
        <Field htmlFor={urlId} label={t('videoYouTube')} error={error ?? undefined}>
          <Input id={urlId} type="url" inputMode="url" autoComplete="off" value={url} onChange={(e) => setUrl(e.target.value)} invalid={Boolean(error)} />
        </Field>
        <Field htmlFor={captionId} label={t('videoCaption')}>
          <Input id={captionId} value={caption} maxLength={255} onChange={(e) => setCaption(e.target.value)} />
        </Field>
        <DialogFooter className="mt-0">
          <Button variant="secondary" onClick={onClose}>{tc('cancel')}</Button>
          <Button type="submit">{t('videoInsert')}</Button>
        </DialogFooter>
      </form>
      <section aria-labelledby={listId} className="grid gap-4">
        <h3 id={listId} className="text-sm font-semibold text-fg-primary">{t('videoInstitution')}</h3>
        <p className="text-xs text-fg-muted">{t('videoHint')}</p>
        {videos.length === 0 ? <p className="text-sm text-fg-muted">{t('videoNone')}</p> : (
          <ul className="grid gap-2">
            {videos.map((v) => (
              <li key={v.id}>
                <Button variant="secondary" size="sm" disabled={v.video?.status !== 'READY'} onClick={() => { onVideo(v.id, v.title); onClose(); }}>{v.title}</Button>
              </li>
            ))}
          </ul>
        )}
      </section>
    </div>
  );
}
```

- [ ] **Step 6: Editor**

`…/page-editor.tsx`:

```tsx
'use client';
import { useQueryClient } from '@tanstack/react-query';
import { useFormatter, useTranslations } from 'next-intl';
import { Node as PMNode } from 'prosemirror-model';
import { EditorState, type Command } from 'prosemirror-state';
import { EditorView } from 'prosemirror-view';
import { lazy, Suspense, useCallback, useEffect, useMemo, useRef, useState, useSyncExternalStore } from 'react';
import { Alert, Button, InlineEditableText, ProgressBar, useToast } from '@/components/ui';
import { richContentClassName } from '@/components/ui/rich-content-classes';
import { isApiError } from '@/lib/api/problem';
import type { PageDocJson, PageDto } from '@/lib/api/types';
import { materialErrorMessage } from '@/lib/material/errors';
import { contentTypeOf, isAllowedMaterialType, isVideoFile } from '@/lib/material/files';
import { useMaterialActions } from '@/lib/material/hooks';
import { createAutosave, docBytes, PAGE_MAX_BYTES } from '@/lib/material/page/autosave';
import { linkHref, pageCommands } from '@/lib/material/page/commands';
import { buildPagePlugins } from '@/lib/material/page/plugins';
import { createPageSchema } from '@/lib/material/page/schema';
import { docToHtml } from '@/lib/material/page/serialize';
import { discardDraft, saveDraft, savePage, uploadPageAsset } from '@/lib/material/page-api';
import { useBeforeUnload } from '@/lib/utils/before-unload';
import { cn } from '@/lib/utils/cn';
import { formatBytes } from '@/lib/utils/datetime';
import { EditorToolbar } from './editor-toolbar';
import { InsertVideoDialog } from './insert-video-dialog';
import { LinkDialog } from './link-dialog';

const ShortcutsDialog = lazy(() => import('@/components/material/shortcuts-dialog').then((m) => ({ default: m.ShortcutsDialog })));
const IMAGE_TYPES = new Set(['image/png', 'image/jpeg', 'image/gif', 'image/webp']);

/** Superficie del editor: los estilos del visor (lo que se ve es lo que verá el estudiante) más lo propio de ProseMirror. */
export const EDITOR_CLASS = cn(richContentClassName,
  'min-h-[50dvh] whitespace-pre-wrap break-words rounded-xl border border-border-subtle bg-bg-surface px-9 py-8 focus:outline-none focus-visible:focus-ring',
  '[&_.selectedCell]:bg-accent-soft [&_img.ProseMirror-selectednode]:ring-2 [&_img.ProseMirror-selectednode]:ring-accent',
  '[&_.is-empty]:before:pointer-events-none [&_.is-empty]:before:float-left [&_.is-empty]:before:h-0 [&_.is-empty]:before:text-fg-subtle [&_.is-empty]:before:content-[attr(data-placeholder)]');

type Upload = { id: string; name: string; percent: number };
type FilesHandler = (files: File[], pos: number | null) => void;
const noop = () => {};

export interface PageEditorProps {
  courseId: string;
  page: PageDto;
  onReload: () => void | Promise<void>;
  /** Pruebas e integraciones: la vista de ProseMirror ya montada. */
  onViewReady?: (view: EditorView) => void;
  autosaveDelayMs?: number;
}

/**
 * Editor de páginas (spec §6, ADR 0028): ProseMirror con la barra del sistema de diseño, autoguardado del borrador en el servidor
 * con versión base, recuperación del borrador, conflicto explícito, imágenes y archivos subidos directos a R2.
 */
export function PageEditor({ courseId, page, onReload, onViewReady, autosaveDelayMs = 1500 }: PageEditorProps) {
  const t = useTranslations('pageEditor');
  const tm = useTranslations('material');
  const te = useTranslations('errors');
  const format = useFormatter();
  const { toast } = useToast();
  const qc = useQueryClient();
  const actions = useMaterialActions(courseId);
  const mount = useRef<HTMLDivElement>(null);
  const viewRef = useRef<EditorView | null>(null);
  const imageInput = useRef<HTMLInputElement>(null);
  const fileInput = useRef<HTMLInputElement>(null);
  const urls = useRef(new Map<string, string>(page.assets.flatMap((a) => (a.url ? [[a.assetId, a.url] as [string, string]] : []))));
  const handlers = useRef({ save: noop, link: noop, shortcuts: noop, files: noop as FilesHandler, tooLarge: noop });
  const [title, setTitle] = useState(page.title);
  const [version, setVersion] = useState(page.version);
  const [recovery, setRecovery] = useState(page.draft);
  const [saving, setSaving] = useState(false);
  const [dialog, setDialog] = useState<'link' | 'video' | 'shortcuts' | null>(null);
  const [uploads, setUploads] = useState<Upload[]>([]);

  const [initialState] = useState(() => {
    const schema = createPageSchema({ resolveAssetUrl: (id) => urls.current.get(id) });
    let doc: PMNode;
    try { doc = PMNode.fromJSON(schema, page.doc); } catch { doc = schema.topNodeType.createAndFill()!; }
    return EditorState.create({ schema, doc, plugins: buildPagePlugins(schema, {
      placeholder: t('placeholder'),
      onSave: () => handlers.current.save(),
      onLink: () => handlers.current.link(),
      onShortcuts: () => handlers.current.shortcuts(),
      onFiles: (files, pos) => handlers.current.files(files, pos),
      onTooLarge: () => handlers.current.tooLarge(),
    }) });
  });
  const [editorState, setEditorState] = useState(initialState);
  const commands = useMemo(() => pageCommands(initialState.schema), [initialState]);
  const autosave = useMemo(() => createAutosave({
    baseVersion: page.version, initialSavedAt: page.draft?.savedAt ?? null, delayMs: autosaveDelayMs,
    save: (doc, base) => saveDraft(page.itemId, { doc, baseVersion: base }),
  }), [autosaveDelayMs, page.draft?.savedAt, page.itemId, page.version]);
  const status = useSyncExternalStore(autosave.subscribe, autosave.getState, autosave.getState);
  useBeforeUnload(status.status === 'pending' || status.status === 'saving' || uploads.length > 0);

  const run = useCallback((cmd: Command) => {
    const view = viewRef.current;
    if (!view) return;
    cmd(view.state, view.dispatch, view);
    view.focus();
  }, []);

  const uploadFiles = useCallback((files: File[], pos: number | null) => {
    for (const file of files) {
      if (isVideoFile(file)) { toast({ title: t('videoInEditor'), tone: 'info' }); continue; }
      if (!isAllowedMaterialType(contentTypeOf(file))) { toast({ title: tm('fileTypeInvalid'), description: file.name, tone: 'danger' }); continue; }
      const id = crypto.randomUUID();
      setUploads((u) => [...u, { id, name: file.name, percent: 0 }]);
      uploadPageAsset({ courseId, itemId: page.itemId, file, onProgress: (percent) => setUploads((u) => u.map((x) => (x.id === id ? { ...x, percent } : x))) })
        .then((asset) => {
          if (asset.url) urls.current.set(asset.assetId, asset.url);
          run(IMAGE_TYPES.has(asset.contentType)
            ? commands.insertImage(asset.assetId, asset.filename.replace(/\.[^.]+$/, ''), pos)
            : commands.insertAttachment(asset.assetId, asset.filename, pos));
        })
        .catch((e: unknown) => toast({ title: t('uploadFailed', { name: file.name }), description: materialErrorMessage(e, tm, te('generic')), tone: 'danger' }))
        .finally(() => setUploads((u) => u.filter((x) => x.id !== id)));
    }
  }, [commands, courseId, page.itemId, run, t, te, tm, toast]);

  const save = useCallback(async (baseOverride?: number) => {
    const view = viewRef.current;
    if (!view) return;
    const doc = view.state.doc.toJSON() as PageDocJson;
    if (docBytes(doc) > PAGE_MAX_BYTES) { toast({ title: t('tooLarge', { max: formatBytes(PAGE_MAX_BYTES) }), tone: 'danger' }); return; }
    const base = baseOverride ?? version;
    setSaving(true);
    autosave.cancel();
    try {
      const saved = await savePage(page.itemId, { doc, html: docToHtml(view.state.doc, view.state.schema), baseVersion: base });
      setVersion(saved.version);
      autosave.setBaseVersion(saved.version);
      setRecovery(null);
      void qc.invalidateQueries({ queryKey: ['material', courseId] });
      void qc.invalidateQueries({ queryKey: ['page-render', page.itemId] });
      toast({ title: t('saved'), tone: 'success' });
    } catch (e) {
      if (isApiError(e) && e.code === 'PAGE_CONFLICT') {
        const current = Number((e.problem as unknown as { currentVersion?: number } | undefined)?.currentVersion);
        autosave.reportConflict(Number.isFinite(current) ? current : base);
      } else {
        autosave.schedule(doc);
        toast({ title: materialErrorMessage(e, tm, te('generic')), tone: 'danger' });
      }
    } finally {
      setSaving(false);
    }
  }, [autosave, courseId, page.itemId, qc, t, te, tm, toast, version]);

  // Los plugins de ProseMirror llaman a la versión más reciente de estas funciones.
  useEffect(() => {
    handlers.current = {
      save: () => { void save(); },
      link: () => setDialog('link'),
      shortcuts: () => setDialog('shortcuts'),
      files: uploadFiles,
      tooLarge: () => toast({ title: t('pasteTooLarge'), tone: 'danger' }),
    };
  });

  useEffect(() => {
    const el = mount.current;
    if (!el) return;
    const view: EditorView = new EditorView(el, {
      state: initialState,
      attributes: { class: EDITOR_CLASS, role: 'textbox', 'aria-multiline': 'true', 'aria-label': t('contentLabel') },
      dispatchTransaction(tr) {
        const next = view.state.apply(tr);
        view.updateState(next);
        setEditorState(next);
        if (tr.docChanged) autosave.schedule(next.doc.toJSON() as PageDocJson);
      },
    });
    viewRef.current = view;
    onViewReady?.(view);
    return () => {
      void autosave.flush();
      autosave.dispose();
      view.destroy();
      viewRef.current = null;
    };
  }, [autosave, initialState, onViewReady, t]);

  const recover = () => {
    const view = viewRef.current;
    if (!view || !recovery) return;
    try {
      const restored = PMNode.fromJSON(view.state.schema, recovery.doc);
      if (recovery.baseVersion !== version) {           // borrador de una versión anterior: el autoguardado mostrará el conflicto
        setVersion(recovery.baseVersion);
        autosave.setBaseVersion(recovery.baseVersion);
      }
      view.dispatch(view.state.tr.replaceWith(0, view.state.doc.content.size, restored.content));
    } catch {
      toast({ title: te('generic'), tone: 'danger' });
    }
    setRecovery(null);
  };

  const discard = () => {
    setRecovery(null);
    discardDraft(page.itemId).catch((e: unknown) => toast({ title: materialErrorMessage(e, tm, te('generic')), tone: 'danger' }));
  };

  const overwrite = () => {
    const current = status.currentVersion ?? version;
    setVersion(current);
    autosave.setBaseVersion(current);
    void save(current);
  };

  const savedAt = status.savedAt ? t('statusSaved', { time: format.dateTime(new Date(status.savedAt), { timeStyle: 'short' }) }) : t('statusIdle');
  const statusText = status.status === 'pending' ? t('statusPending')
    : status.status === 'saving' ? t('statusSaving')
      : status.status === 'error' ? t('statusError') : savedAt;

  return (
    <div className="grid gap-6">
      <header className="flex flex-wrap items-center gap-4">
        <h1 className="min-w-0 flex-1 text-2xl font-semibold tracking-tight text-fg-primary">
          <InlineEditableText value={title} editLabel={tm('rename', { title })} inputLabel={t('title')}
            onSave={async (next) => {
              try {
                await actions.renameItem(page.itemId, next);
                setTitle(next);
              } catch (e) {
                toast({ title: materialErrorMessage(e, tm, te('generic')), tone: 'danger' });
                throw e;
              }
            }} />
        </h1>
        <p role="status" className="text-sm text-fg-muted">{statusText}</p>
        <Button onClick={() => void save()} loading={saving}>{t('save')}</Button>
      </header>
      {recovery ? (
        <Alert tone="info" title={t('recoverTitle', { date: format.dateTime(new Date(recovery.savedAt), { dateStyle: 'medium', timeStyle: 'short' }) })}
          action={<div className="flex flex-wrap gap-2"><Button size="sm" onClick={recover}>{t('recover')}</Button><Button size="sm" variant="secondary" onClick={discard}>{t('discard')}</Button></div>}>
          {t('recoverBody')}
        </Alert>
      ) : null}
      {status.status === 'conflict' ? (
        <Alert tone="warning" title={t('conflictTitle')}
          action={<div className="flex flex-wrap gap-2"><Button size="sm" variant="secondary" onClick={() => void onReload()}>{t('loadCurrent')}</Button><Button size="sm" onClick={overwrite}>{t('overwrite')}</Button></div>}>
          {t('conflictBody')}
        </Alert>
      ) : null}
      {status.status === 'tooLarge' ? <Alert tone="danger">{t('tooLarge', { max: formatBytes(PAGE_MAX_BYTES) })}</Alert> : null}
      <EditorToolbar state={editorState} commands={commands} label={t('toolbar')} onCommand={run}
        onLink={() => setDialog('link')} onImage={() => imageInput.current?.click()} onAttachment={() => fileInput.current?.click()}
        onVideo={() => setDialog('video')} onShortcuts={() => setDialog('shortcuts')} />
      {uploads.length ? (
        <ul aria-label={t('uploadsLabel')} className="grid gap-2">
          {uploads.map((u) => <li key={u.id}><ProgressBar value={u.percent} label={t('uploadingImage', { name: u.name, percent: u.percent })} showValue /></li>)}
        </ul>
      ) : null}
      <div ref={mount} />
      <input ref={imageInput} type="file" accept="image/png,image/jpeg,image/gif,image/webp" multiple hidden aria-hidden tabIndex={-1}
        onChange={(e) => { const files = Array.from(e.target.files ?? []); e.target.value = ''; if (files.length) uploadFiles(files, null); }} />
      <input ref={fileInput} type="file" multiple hidden aria-hidden tabIndex={-1}
        onChange={(e) => { const files = Array.from(e.target.files ?? []); e.target.value = ''; if (files.length) uploadFiles(files, null); }} />
      <LinkDialog open={dialog === 'link'} onOpenChange={(o) => setDialog(o ? 'link' : null)} initialHref={linkHref(editorState)}
        onApply={(href) => run(href ? commands.setLink(href) : commands.unlink)} />
      <InsertVideoDialog open={dialog === 'video'} onOpenChange={(o) => setDialog(o ? 'video' : null)} courseId={courseId}
        onYouTube={(videoId, caption) => run(commands.insertYouTube(videoId, caption))} onVideo={(itemId, caption) => run(commands.insertVideo(itemId, caption))} />
      {dialog === 'shortcuts' ? (
        <Suspense fallback={null}><ShortcutsDialog open scope="editor" onOpenChange={(o) => setDialog(o ? 'shortcuts' : null)} /></Suspense>
      ) : null}
    </div>
  );
}
```

- [ ] **Step 7: Ejecutar y ver que pasa**

Run: `cd frontend && pnpm vitest run "src/app/tenant/(focus)" src/lib/material && pnpm lint && pnpm typecheck`
Expected: PASS (7 tests). Si `react-hooks` marca algo, corrígelo sin desactivar la regla (los `setState` solo en manejadores y en `dispatchTransaction`; los `ref.current` solo en efectos y manejadores).

- [ ] **Step 8: Commit**

```bash
git add "frontend/src/app/tenant/(focus)" frontend/src/components/ui/rich-content-classes.ts
git commit -m "feat(frontend): editor de páginas a pantalla completa con autoguardado, recuperación, conflicto e imágenes a R2

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 23: Visor de páginas (`RichContent`) y alta de páginas en el curso

**Files:**
- Create: `frontend/src/components/ui/rich-content.tsx`, `frontend/src/components/ui/__tests__/rich-content.test.tsx`
- Modify: `frontend/src/components/ui/index.ts`, `frontend/src/design/registry.tsx`
- Create: `frontend/src/components/material/page-body.tsx`, `frontend/src/components/material/page-body.test.tsx`
- Modify: `frontend/src/app/tenant/(app)/courses/[id]/content/item-viewer.tsx` (rama `PAGE`)
- Modify: `frontend/src/app/tenant/(app)/courses/[id]/content/add-menu.tsx` (opción «Página»)
- Modify: `frontend/src/app/tenant/(app)/courses/[id]/content/item-row.tsx` (enlace «Editar»)
- Create: `frontend/src/app/tenant/(app)/courses/[id]/content/content-pages.test.tsx`
- Modify: `frontend/src/app/tenant/(app)/courses/[id]/content/{content-editor,content-items,content-tab,content-drop,content-bulk,content-search}.test.tsx` (mock de `next/navigation`)

**Interfaces:**
- Consumes: `useRenderedPage`, `pageAssetUrl` (Task 11); `useApiQuery`; CONTRATO `GET /api/tenant/items/{id}/playback` → `{embedUrl, expiresAt}`; `useMaterialActions(courseId).createPage` (Task 11); `buttonVariants`, `useRouter` (`next/navigation`).
- Produces:
  - `richContentClassName`; `type RichEmbed = { kind: 'youtube'; videoId; title } | { kind: 'video'; itemId; title }`; `type RichSegment`; `splitEmbeds(html) → RichSegment[]`; `withAssetSources(html, urls) → string`; `RichContent({ html, assetUrls?, onDownload?, renderEmbed, className? })` — sin efectos ni `iframe` del HTML: los reproductores los pinta quien llama.
  - `PageBody({ itemId })` — página para el estudiante (y la vista previa): esqueleto, error recuperable, vacío, imágenes firmadas, descargas firmadas, YouTube sin cookies y vídeo de la institución por `playback`.
  - Menú «Agregar» → «Página» (crea y abre el editor); fila de una página con «Editar» → `/courses/{courseId}/pages/{itemId}`.

- [ ] **Step 1: Escribir los tests que fallan**

`src/components/ui/__tests__/rich-content.test.tsx`:

```tsx
import { RichContent, splitEmbeds, withAssetSources } from '@/components/ui';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent } from '@/test/render';

const ASSET = '11111111-1111-4111-8111-111111111111';
const ITEM = '33333333-3333-4333-8333-333333333333';

describe('RichContent', () => {
  it('splits typed players out of the HTML and drops malformed ones', () => {
    const html = `<p>a</p><figure data-embed="youtube" data-youtube-id="dQw4w9WgXcQ"><figcaption>Clase &amp; repaso</figcaption></figure><p>b</p>`
      + `<figure data-embed="video" data-item-id="${ITEM}"><figcaption>Grabación</figcaption></figure><figure data-embed="youtube" data-youtube-id="corto"></figure>`;
    expect(splitEmbeds(html)).toEqual([
      { type: 'html', html: '<p>a</p>' },
      { type: 'embed', embed: { kind: 'youtube', videoId: 'dQw4w9WgXcQ', title: 'Clase & repaso' } },
      { type: 'html', html: '<p>b</p>' },
      { type: 'embed', embed: { kind: 'video', itemId: ITEM, title: 'Grabación' } },
    ]);
  });

  it('puts escaped signed URLs on page images and turns file references into links', () => {
    const html = `<p><img data-asset-id="${ASSET}" alt="Diagrama" /></p><p><a data-asset-id="${ASSET}">guia.pdf</a></p>`;
    const out = withAssetSources(html, { [ASSET]: 'https://s3.test/a?x=1&y="2"' });
    expect(out).toContain(`<img src="https://s3.test/a?x=1&amp;y=&quot;2&quot;" loading="lazy" data-asset-id="${ASSET}"`);
    expect(out).toContain(`<a href="#archivo-${ASSET}" data-asset-id="${ASSET}">guia.pdf</a>`);
  });

  it('renders players through the caller and downloads files on click', async () => {
    const onDownload = vi.fn();
    const { container } = render(
      <RichContent html={`<h2>Unidad</h2><p><a data-asset-id="${ASSET}">guia.pdf</a></p><figure data-embed="youtube" data-youtube-id="dQw4w9WgXcQ"><figcaption>Clase</figcaption></figure>`}
        onDownload={onDownload} renderEmbed={(e) => <div>Reproductor {e.kind}</div>} />,
    );
    expect(screen.getByRole('heading', { name: 'Unidad' })).toBeInTheDocument();
    expect(screen.getByText('Reproductor youtube')).toBeInTheDocument();
    expect(screen.getByText('Clase')).toBeInTheDocument();
    await userEvent.click(screen.getByRole('link', { name: 'guia.pdf' }));
    expect(onDownload).toHaveBeenCalledWith(ASSET);
    await expectNoA11yViolations(container);
  });
});
```

`src/components/material/page-body.test.tsx`:

```tsx
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, waitFor } from '@/test/render';
import { PageBody } from './page-body';

const IMAGE = '11111111-1111-4111-8111-111111111111';
const FILE = '22222222-2222-4222-8222-222222222222';
const ITEM = '33333333-3333-4333-8333-333333333333';

describe('PageBody', () => {
  beforeEach(() => vi.restoreAllMocks());

  it('renders the sanitized page with signed images, players and file downloads', async () => {
    const calls: string[] = [];
    const click = vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => {});
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => {
      const url = String(input);
      calls.push(url);
      if (url.endsWith('/page/render')) {
        return Response.json({ itemId: 'p1', title: 'Página', version: 1, assets: [
          { assetId: IMAGE, filename: 'foto.png', contentType: 'image/png', sizeBytes: 4, url: 'https://s3.test/foto?f=1' },
          { assetId: FILE, filename: 'guia.pdf', contentType: 'application/pdf', sizeBytes: 4, url: null },
        ], html: `<h2>Hola</h2><p><img data-asset-id="${IMAGE}" alt="Foto" /></p><p><a data-asset-id="${FILE}">guia.pdf</a></p>`
          + `<figure data-embed="youtube" data-youtube-id="dQw4w9WgXcQ"><figcaption>Clase</figcaption></figure>`
          + `<figure data-embed="video" data-item-id="${ITEM}"><figcaption>Grabación</figcaption></figure>` });
      }
      if (url.includes('/playback')) return Response.json({ embedUrl: 'https://player.mediadelivery.net/embed/1/v?token=t', expiresAt: '2099-01-01T00:00:00Z' });
      if (url.includes(`/page/assets/${FILE}/file`)) return Response.json({ url: 'https://s3.test/guia?attachment' });
      return Response.json({});
    });
    const { container } = render(<PageBody itemId="p1" />);
    expect(await screen.findByRole('heading', { name: 'Hola' })).toBeInTheDocument();
    expect(screen.getByRole('img', { name: 'Foto' })).toHaveAttribute('src', 'https://s3.test/foto?f=1');
    expect(screen.getByTitle('Vídeo de YouTube: Clase')).toHaveAttribute('src', 'https://www.youtube-nocookie.com/embed/dQw4w9WgXcQ');
    expect(await screen.findByTitle('Vídeo: Grabación')).toHaveAttribute('src', 'https://player.mediadelivery.net/embed/1/v?token=t');
    await userEvent.click(screen.getByRole('link', { name: 'guia.pdf' }));
    await waitFor(() => expect(click).toHaveBeenCalled());
    expect(calls.some((u) => u.endsWith(`/bff/tenant/items/p1/page/assets/${FILE}/file?disposition=attachment`))).toBe(true);
    await expectNoA11yViolations(container);
  });

  it('says when the page is empty and offers a retry when it fails', async () => {
    vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json({ itemId: 'p1', title: 'P', version: 0, html: '', assets: [] }));
    const { unmount } = render(<PageBody itemId="p1" />);
    expect(await screen.findByText('Esta página todavía está vacía.')).toBeInTheDocument();
    unmount();
    vi.restoreAllMocks();
    vi.spyOn(globalThis, 'fetch').mockImplementation(async () => new Response('{}', { status: 500, headers: { 'content-type': 'application/problem+json' } }));
    render(<PageBody itemId="p2" />);
    expect(await screen.findByText('No se pudo cargar la página.')).toBeInTheDocument();
  });
});
```

`content/content-pages.test.tsx`:

```tsx
import type { CourseMaterialDto } from '@/lib/api/types';
import { renderWithProviders as render, screen, userEvent, waitFor } from '@/test/render';
import { ContentEditor } from './content-editor';

const push = vi.fn();
vi.mock('next/navigation', () => ({ useRouter: () => ({ push, refresh: vi.fn(), replace: vi.fn() }) }));

const material: CourseMaterialDto = { courseId: 'c1', canEdit: true, sections: [
  { id: 's1', title: 'Unidad 1', summary: '', position: 0, status: 'DRAFT', publishAt: null, visibleToStudents: false, items: [
    { id: 'i9', sectionId: 's1', kind: 'PAGE', title: 'Bienvenida', position: 0, status: 'DRAFT', publishAt: null, visibleToStudents: false, file: null, link: null, video: null },
  ] },
] };

describe('ContentEditor — páginas', () => {
  beforeEach(() => { vi.restoreAllMocks(); push.mockReset(); });

  it('creates a page from the add menu and opens its editor; existing pages link to it', async () => {
    const calls: { url: string; method: string; body?: unknown }[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
      const url = String(input);
      const method = init?.method ?? 'GET';
      calls.push({ url, method, body: init?.body ? JSON.parse(String(init.body)) : undefined });
      if (method === 'POST' && url.endsWith('/sections/s1/items')) return Response.json({ id: 'p9', kind: 'PAGE', title: 'Página sin título' }, { status: 201 });
      if (url.endsWith('/material/quota')) return Response.json({ fileBytesUsed: 0, fileBytesLimit: 100, maxFileBytes: 50 });
      return Response.json(material);
    });
    render(<ContentEditor courseId="c1" />);
    expect(await screen.findByRole('link', { name: 'Editar «Bienvenida»' })).toHaveAttribute('href', '/courses/c1/pages/i9');
    await userEvent.click(screen.getByRole('button', { name: 'Agregar a «Unidad 1»' }));
    await userEvent.click(await screen.findByRole('menuitem', { name: 'Página' }));
    await waitFor(() => expect(calls).toContainEqual({ url: '/bff/tenant/sections/s1/items', method: 'POST', body: { kind: 'PAGE', title: 'Página sin título' } }));
    await waitFor(() => expect(push).toHaveBeenCalledWith('/courses/c1/pages/p9'));
  });
});
```

- [ ] **Step 2: Ejecutarlos y ver que fallan**

Run: `cd frontend && pnpm vitest run src/components "src/app/tenant/(app)/courses/[id]/content/content-pages.test.tsx"`
Expected: FAIL — `RichContent` no se exporta de `@/components/ui` y `Failed to resolve import "./page-body"`.

- [ ] **Step 3: `RichContent` en el sistema de diseño**

`src/components/ui/rich-content.tsx`:

```tsx
'use client';
import type { MouseEvent, ReactNode } from 'react';
import { cn } from '@/lib/utils/cn';
import { richContentClassName } from './rich-content-classes';

export { richContentClassName };

export type RichEmbed = { kind: 'youtube'; videoId: string; title: string } | { kind: 'video'; itemId: string; title: string };
export type RichSegment = { type: 'html'; html: string } | { type: 'embed'; embed: RichEmbed };

const FIGURE = /<figure\b([^>]*)>([\s\S]*?)<\/figure>/g;
const YT_ID = /^[A-Za-z0-9_-]{11}$/;
const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;
const IMG = /<img\b([^>]*?)data-asset-id="([0-9a-f-]{36})"/g;
const FILE_LINK = /<a\b([^>]*?)data-asset-id="([0-9a-f-]{36})"/g;
const ENTITIES: Record<string, string> = { amp: '&', lt: '<', gt: '>', quot: '"', apos: "'" };

const attr = (attrs: string, name: string) => new RegExp(`\\b${name}="([^"]*)"`).exec(attrs)?.[1] ?? null;
const escapeAttr = (s: string) => s.replace(/&/g, '&amp;').replace(/"/g, '&quot;').replace(/</g, '&lt;');

function decodeText(html: string): string {
  return html.replace(/<[^>]*>/g, '').replace(/&(#x[0-9a-f]+|#\d+|[a-z]+);/gi, (whole, e: string) => {
    if (e.startsWith('#')) {
      const n = e[1]?.toLowerCase() === 'x' ? parseInt(e.slice(2), 16) : parseInt(e.slice(1), 10);
      return Number.isFinite(n) ? String.fromCodePoint(n) : whole;
    }
    return ENTITIES[e.toLowerCase()] ?? whole;
  }).trim();
}

/** Trocea el HTML (ya sanitizado en el servidor) en HTML y reproductores tipados. Los mal formados se descartan. */
export function splitEmbeds(html: string): RichSegment[] {
  const out: RichSegment[] = [];
  let last = 0;
  for (const m of html.matchAll(FIGURE)) {
    const at = m.index ?? 0;
    if (at > last) out.push({ type: 'html', html: html.slice(last, at) });
    const attrs = m[1] ?? '';
    const title = decodeText(m[2] ?? '');
    const embed = attr(attrs, 'data-embed');
    const videoId = attr(attrs, 'data-youtube-id');
    const itemId = attr(attrs, 'data-item-id');
    if (embed === 'youtube' && videoId && YT_ID.test(videoId)) out.push({ type: 'embed', embed: { kind: 'youtube', videoId, title } });
    else if (embed === 'video' && itemId && UUID.test(itemId)) out.push({ type: 'embed', embed: { kind: 'video', itemId, title } });
    last = at + m[0].length;
  }
  if (last < html.length) out.push({ type: 'html', html: html.slice(last) });
  return out;
}

/** Pone a las imágenes de la página su URL firmada y convierte las referencias a archivos en enlaces que el visor intercepta. */
export function withAssetSources(html: string, urls: Readonly<Record<string, string>>): string {
  return html
    .replace(IMG, (whole, before: string, id: string) => (urls[id] ? `<img${before}src="${escapeAttr(urls[id])}" loading="lazy" data-asset-id="${id}"` : whole))
    .replace(FILE_LINK, (_whole, before: string, id: string) => `<a${before}href="#archivo-${id}" data-asset-id="${id}"`);
}

export interface RichContentProps {
  html: string;
  assetUrls?: Readonly<Record<string, string>>;
  onDownload?: (assetId: string) => void;
  renderEmbed: (embed: RichEmbed) => ReactNode;
  className?: string;
}

/**
 * Contenido de una página rica. El HTML llega sanitizado del servidor (lista blanca, ADR 0028); aquí solo se ponen URL firmadas y
 * los nodos tipados se sustituyen por el reproductor que decide quien llama (nunca un iframe que venga en el HTML). Sin efectos.
 */
export function RichContent({ html, assetUrls = {}, onDownload, renderEmbed, className }: RichContentProps) {
  const onClick = (e: MouseEvent<HTMLDivElement>) => {
    const link = (e.target as HTMLElement).closest('a[data-asset-id]');
    if (!link || !onDownload) return;
    e.preventDefault();
    onDownload(link.getAttribute('data-asset-id') ?? '');
  };
  return (
    <div className={cn(richContentClassName, className)} onClick={onClick}>
      {splitEmbeds(html).map((segment, i) => (segment.type === 'html'
        ? <div key={i} dangerouslySetInnerHTML={{ __html: withAssetSources(segment.html, assetUrls) }} />
        : (
          <figure key={i} className="my-7 grid gap-3">
            {renderEmbed(segment.embed)}
            {segment.embed.title ? <figcaption className="text-sm text-fg-muted">{segment.embed.title}</figcaption> : null}
          </figure>
        )))}
    </div>
  );
}
```

`ui/index.ts`: `export * from './rich-content';`

`design/registry.tsx`, en `GALLERY`:

```tsx
  { group: 'Datos', name: 'RichContent', render: () => (
    <UI.RichContent className="max-w-2xl"
      html={'<h2>Unidad 1</h2><p>Texto con <strong>negrita</strong> y un <a href="https://example.org" target="_blank" rel="noopener noreferrer">enlace</a>.</p>'
        + '<ul><li><p>Uno</p></li><li><p>Dos</p></li></ul><table><tbody><tr><th><p>Tema</p></th><th><p>Semana</p></th></tr><tr><td><p>Álgebra</p></td><td><p>1</p></td></tr></tbody></table>'
        + '<figure data-embed="youtube" data-youtube-id="dQw4w9WgXcQ"><figcaption>Clase grabada</figcaption></figure>'}
      renderEmbed={(e) => <div className="grid aspect-video place-items-center rounded-xl bg-bg-sunken text-sm text-fg-muted">Reproductor ({e.kind})</div>} />
  ) },
```

- [ ] **Step 4: Página para el estudiante**

`src/components/material/page-body.tsx`:

```tsx
'use client';
import { useTranslations } from 'next-intl';
import { Alert, Button, EmptyState, RichContent, Skeleton, useToast } from '@/components/ui';
import { useApiQuery } from '@/lib/api/hooks';
import { pageAssetUrl, useRenderedPage } from '@/lib/material/page-api';

const FRAME_ALLOW = 'accelerometer; encrypted-media; gyroscope; picture-in-picture; fullscreen';

/** Página rica para el estudiante (y la vista previa del docente): solo HTML sanitizado y reproductores de dominios permitidos. */
export function PageBody({ itemId }: { itemId: string }) {
  const t = useTranslations('material');
  const tc = useTranslations('common');
  const te = useTranslations('errors');
  const { toast } = useToast();
  const { data, isPending, isError, refetch } = useRenderedPage(itemId);
  if (isPending) return <div className="grid gap-4" aria-busy="true"><Skeleton className="h-7 w-2/3" /><Skeleton className="h-24" /><Skeleton className="h-24" /></div>;
  if (isError || !data) {
    return <Alert tone="danger" action={<Button variant="secondary" size="sm" onClick={() => void refetch()}>{tc('retry')}</Button>}>{t('pageUnavailable')}</Alert>;
  }
  if (!data.html.trim()) return <EmptyState title={t('pageEmpty')} />;
  const urls = Object.fromEntries(data.assets.flatMap((a) => (a.url ? [[a.assetId, a.url]] : [])));
  /** La URL firmada lleva Content-Disposition: attachment; un <a> efímero la abre sin salir de la página. */
  const download = async (assetId: string) => {
    try {
      const url = await pageAssetUrl(itemId, assetId, 'attachment');
      const a = document.createElement('a');
      a.href = url;
      a.rel = 'noopener';
      document.body.appendChild(a);
      a.click();
      a.remove();
    } catch {
      toast({ title: te('generic'), tone: 'danger' });
    }
  };
  return (
    <RichContent html={data.html} assetUrls={urls} onDownload={(id) => void download(id)}
      renderEmbed={(embed) => (embed.kind === 'youtube'
        ? <YouTubeFrame videoId={embed.videoId} title={t('youtubeTitle', { title: embed.title || 'YouTube' })} />
        : <InstitutionVideo itemId={embed.itemId} title={t('institutionVideoTitle', { title: embed.title })} />)} />
  );
}

function YouTubeFrame({ videoId, title }: { videoId: string; title: string }) {
  return (
    <div className="aspect-video overflow-hidden rounded-xl bg-bg-sunken">
      <iframe src={`https://www.youtube-nocookie.com/embed/${videoId}`} title={title} className="size-full" loading="lazy"
        allow={FRAME_ALLOW} allowFullScreen referrerPolicy="strict-origin-when-cross-origin" />
    </div>
  );
}

/** Vídeo de Bunny insertado en la página: URL de reproducción firmada del CONTRATO (15 min); si no está publicado, un aviso. */
function InstitutionVideo({ itemId, title }: { itemId: string; title: string }) {
  const t = useTranslations('material');
  const { data, isError } = useApiQuery<{ embedUrl: string; expiresAt: string }>(['page-playback', itemId], `tenant/items/${encodeURIComponent(itemId)}/playback`);
  if (isError) return <Alert tone="info">{t('videoUnavailable')}</Alert>;
  if (!data) return <Skeleton className="aspect-video" />;
  return (
    <div className="aspect-video overflow-hidden rounded-xl bg-bg-sunken">
      <iframe src={data.embedUrl} title={title} className="size-full" loading="lazy" allow={FRAME_ALLOW} allowFullScreen />
    </div>
  );
}
```

`item-viewer.tsx`: `import { PageBody } from '@/components/material/page-body';` y, como primera línea de `ItemBody`:

```tsx
  if (item.kind === 'PAGE') return <PageBody itemId={item.id} />;
```

- [ ] **Step 5: Alta de páginas y enlace al editor**

`add-menu.tsx`: añade `BookOpen` al import de `lucide-react`, `import { useRouter } from 'next/navigation';`, `useToast` al import de `@/components/ui`, `import { materialErrorMessage } from '@/lib/material/errors';`; dentro del componente:

```tsx
  const router = useRouter();
  const te = useTranslations('errors');
  const { toast } = useToast();
  const createPage = async () => {
    try {
      const item = await actions.createPage(section.id, t('pageDefaultTitle'));
      router.push(`/courses/${courseId}/pages/${item.id}`);
    } catch (e) {
      toast({ title: materialErrorMessage(e, t, te('generic')), tone: 'danger' });
    }
  };
```

y como primera opción del `DropdownMenuContent`:

```tsx
          <DropdownMenuItem onSelect={() => { void createPage(); }}><BookOpen {...ICON} />{t('addPage')}</DropdownMenuItem>
```

`item-row.tsx`: imports `FilePen` (`lucide-react`), `NextLink from 'next/link'`, `buttonVariants` (`@/components/ui`); tras el bloque del título (antes de `StatusBadge`):

```tsx
      {item.kind === 'PAGE' ? (
        <NextLink href={`/courses/${courseId}/pages/${item.id}`} aria-label={t('editPage', { title: item.title })}
          className={buttonVariants({ variant: 'secondary', size: 'sm' })}>
          <FilePen {...ICON} />{t('editPageShort')}
        </NextLink>
      ) : null}
```

En **cada** test que renderiza `ContentEditor`, `ContentTab` o `AddMenu` (`content-editor`, `content-items`, `content-tab`, `content-drop`, `content-bulk`, `content-search` y los que haya añadido la Fase 2), añade bajo los imports (como ya hacen `courses-view.test.tsx` y `participants-panel.test.tsx`):

```tsx
vi.mock('next/navigation', () => ({ useRouter: () => ({ push: vi.fn(), refresh: vi.fn(), replace: vi.fn() }) }));
```

- [ ] **Step 6: Ejecutar y ver que pasa**

Run: `cd frontend && pnpm vitest run && pnpm lint && pnpm typecheck`
Expected: PASS (suite completa de Vitest, incluido `registry.test.tsx`).

- [ ] **Step 7: Commit**

```bash
git add frontend/src/components/ui frontend/src/design/registry.tsx frontend/src/components/material \
  "frontend/src/app/tenant/(app)/courses/[id]/content"
git commit -m "feat(frontend): visor de páginas ricas sin efectos, alta de páginas y enlace al editor

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 24: Pulido de interfaz (`emil-design-eng`) y presupuesto de bundle

**Files:**
- Modify: `frontend/src/app/tenant/(app)/courses/[id]/content/item-row.tsx` (estado seleccionado)
- Modify: `frontend/src/components/ui/upload-tray.tsx` (entrada de cada fila)
- Modify: `frontend/src/app/tenant/(focus)/courses/[id]/pages/[itemId]/page-editor.tsx` (lista de subidas y estado)
- Modify: `frontend/src/app/tenant/(app)/courses/[id]/content/content-bulk.test.tsx`, `frontend/src/components/ui/__tests__/upload-tray.test.tsx`, `frontend/src/app/tenant/(focus)/courses/[id]/pages/[itemId]/page-editor.test.tsx` (aserciones nuevas)
- Modify: `frontend/README.md` (cifras de presupuesto)

**Interfaces:**
- Consumes: componentes de las Tasks 12-23; utilidades de `tw-animate-css` (`animate-in`, `fade-in-0`, `slide-in-from-*`).
- Produces: sin cambios de API; movimiento sutil (150-200 ms, `ease-out`, solo `transform`/`opacity`/colores) desactivado con `prefers-reduced-motion`; cifras reales del presupuesto.

- [ ] **Step 1: Repasar con la skill**

Carga la skill `emil-design-eng` y revisa con sus criterios: la bandeja, la barra de selección, el soltado, el editor (barra, estados de guardado, recuperación, conflicto, subidas en línea) y el visor de páginas. Criterios: respuesta inmediata al pulsar, movimientos cortos con `ease-out`, nada animado cuando la acción viene del teclado (reordenar con flechas o cambiar de sección = instantáneo), sin saltos de maquetación, esqueletos con la forma del contenido, estados vacíos con texto útil, errores con una acción para recuperarse, y todo apagado con `prefers-reduced-motion`. Lo que la skill proponga fuera de esta lista se anota como mejora en `memory/knowledge/aprendizajes.md` (Task 26); no se implementa aquí.

- [ ] **Step 2: Escribir los tests que fallan**

En `content-bulk.test.tsx`, primer test, tras el clic en «Seleccionar «Uno»»:

```tsx
    const row = screen.getByRole('checkbox', { name: 'Seleccionar «Uno»' }).closest('[data-selected]')!;
    expect(row).toHaveAttribute('data-selected', 'true');
    expect(row.className).toContain('bg-accent-soft');
    expect(row.className).toContain('motion-reduce:transition-none');
```

En `upload-tray.test.tsx`, primer test:

```tsx
    const li = screen.getByText('guia.pdf').closest('li')!;
    expect(li.className).toContain('animate-in');
    expect(li.className).toContain('motion-reduce:animate-none');
```

En `page-editor.test.tsx`, test «autosaves a draft…», tras comprobar el texto «Borrador guardado»:

```tsx
    const statusLine = screen.getByRole('status');
    expect(statusLine).toHaveAttribute('data-status', 'saved');
    expect(statusLine.className).toContain('transition-colors');
```

- [ ] **Step 3: Ejecutarlos y ver que fallan**

Run: `cd frontend && pnpm vitest run src/components/ui "src/app/tenant/(app)/courses/[id]/content/content-bulk.test.tsx" "src/app/tenant/(focus)"`
Expected: FAIL — `closest('[data-selected]')` es `null`, la fila de la bandeja no tiene `animate-in` y la línea de estado no tiene `data-status`.

- [ ] **Step 4: Implementación mínima**

`item-row.tsx`: el `div` raíz de la fila pasa a:

```tsx
    <div data-selected={selected ? 'true' : 'false'}
      className={cn('flex flex-wrap items-center gap-4 rounded-lg px-3 py-3 transition-colors duration-150 ease-out hover:bg-fill-subtle motion-reduce:transition-none',
        selected && 'bg-accent-soft hover:bg-accent-soft-hover')}>
```

(import `cn` de `@/lib/utils/cn`.)

`upload-tray.tsx`: el `li` de cada archivo pasa a:

```tsx
          <li key={item.id} className="grid gap-2 animate-in fade-in-0 slide-in-from-bottom-1 duration-200 ease-out motion-reduce:animate-none" data-state={item.state}>
```

`page-editor.tsx`: la línea de estado pasa a:

```tsx
        <p role="status" data-status={status.status}
          className={cn('text-sm transition-colors duration-200 ease-out motion-reduce:transition-none',
            status.status === 'error' ? 'text-status-danger-fg' : 'text-fg-muted')}>{statusText}</p>
```

y la lista de subidas en línea:

```tsx
        <ul aria-label={t('uploadsLabel')} className="grid gap-2 animate-in fade-in-0 duration-150 motion-reduce:animate-none">
```

- [ ] **Step 5: Ejecutar y verificar el presupuesto**

Run: `cd frontend && pnpm vitest run && pnpm lint && pnpm typecheck && pnpm build`
Expected: PASS y `check-bundle.mjs` sin rutas por encima de 300 KB. Anota las cifras (`total (inicial / lazy)`) de `/courses/[id]`, `/courses/[id]/pages/[itemId]` y `/design`. Referencias: el editor con ProseMirror ≈ 75 KB gzip de librería; la ruta del editor debería quedar ≈ 255-270 KB; `/courses/[id]` no debe contener ProseMirror (compruébalo con `grep -l "prosemirror" .next/static/chunks/*.js` frente a los chunks que lista el manifest de esa ruta).

Si una ruta supera el límite, en este orden y repitiendo `pnpm build` tras cada paso:
1. `/courses/[id]`: carga `SelectionBar` y el `AlertDialog` de borrado en bloque con `React.lazy` al primer elemento seleccionado (mismo patrón que `ShortcutsDialog`), y `DropZone` solo cuando `canEdit`.
2. `/courses/[id]/pages/[itemId]`: carga `LinkDialog` e `InsertVideoDialog` con `React.lazy` al abrirlos (son interacción, no hacen falta para que la página quede usable).
3. `/design`: la demo de `RichContent` con `React.lazy`.

En `frontend/README.md` («Presupuesto de bundle») añade las tres cifras medidas.

- [ ] **Step 6: Revisar en el navegador**

`pnpm dev`; abre `http://<slug>.localhost:3000/design` (Kbd, HighlightText, SelectionBar, DropZone, UploadTray, RichContent), un curso con material y una página en el editor. Con «Emular prefers-reduced-motion» de las DevTools comprueba que nada se anima.

- [ ] **Step 7: Commit**

```bash
git add frontend/src "frontend/src/app/tenant/(focus)" frontend/README.md
git commit -m "feat(frontend): pulido de movimiento y estados de la experiencia del material, con presupuesto verificado

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 25: E2E de la experiencia avanzada (Playwright, Bunny y R2 simulados a nivel de red)

**Files:**
- Create: `frontend/e2e/material-experience.spec.ts`
- Modify: `frontend/README.md` (sección «E2E»)

**Interfaces:**
- Consumes: fixtures `test`, `login`, `Tenant` (`e2e/fixtures.ts`), `expectAccessible` (`e2e/a11y.ts`), patrón de `e2e/courses-flows.spec.ts` (`call`, `createUser`, `loginAs`); backend real (`dev`) con MinIO en `E2E_STORAGE_ORIGINS` y `MEDIA_YOUTUBE_OEMBED_ENABLED=false`.
- Produces: seis flujos E2E: soltar varios archivos con un PUT a R2 que falla y se reintenta; vídeo por TUS con pausa/reanudar y la bandeja que sigue al editor; aviso al cerrar con una subida en pausa; acciones en bloque; página rica con pegado peligroso e imagen pegada que ve la alumna; buscador y atajos.

- [ ] **Step 1: Escribir el E2E**

```ts
import type { Locator, Page } from '@playwright/test';
import { expectAccessible } from './a11y';
import { expect, login, test, type Tenant } from './fixtures';

const PASSWORD = 'ClaveUser123!';
const STORAGE = process.env.E2E_STORAGE_ORIGINS ?? 'http://localhost:9000';
const PNG_1X1 = 'iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==';

/** Llamada JSON al BFF desde la propia página (misma sesión y mismo origen que la interfaz). */
async function call<T = unknown>(page: Page, method: string, path: string, body?: unknown): Promise<T> {
  return page.evaluate(async ({ method, path, body }) => {
    const res = await fetch(`/bff/${path}`, { method, headers: { 'content-type': 'application/json', accept: 'application/json' }, body: body === undefined ? undefined : JSON.stringify(body) });
    const text = await res.text();
    if (!res.ok) throw new Error(`${method} ${path} → ${res.status} ${text}`);
    return (text ? JSON.parse(text) : undefined) as T;
  }, { method, path, body });
}

async function createUser(page: Page, t: Tenant, username: string): Promise<string> {
  const res = await call<{ user: { id: string } }>(page, 'POST', 'tenant/users', { username, email: `${username}@${t.slug}.test`, displayName: `Persona ${username}`, password: PASSWORD, locale: 'es' });
  return res.user.id;
}

async function loginAs(page: Page, t: Tenant, username: string): Promise<void> {
  await page.goto(`http://${t.host}/login`);
  await page.getByLabel(/Correo o usuario/).fill(username);
  await page.getByLabel(/^Contraseña/).fill(PASSWORD);
  await page.getByRole('button', { name: 'Entrar' }).click();
  await page.waitForURL(`http://${t.host}/`);
}

async function courseWithSection(page: Page, tenant: Tenant, code: string) {
  await login(page, tenant);
  await page.goto(`http://${tenant.host}/courses`);
  const course = await call<{ id: string }>(page, 'POST', 'tenant/courses', { shortName: code, fullName: `Curso ${code}` });
  const section = await call<{ id: string }>(page, 'POST', `tenant/courses/${course.id}/sections`, { title: 'Unidad 1' });
  return { courseId: course.id, sectionId: section.id };
}

async function openCourse(page: Page, tenant: Tenant, courseId: string) {
  await page.goto(`http://${tenant.host}/courses/${courseId}`);
  await expect(page.getByRole('list', { name: 'Elementos de «Unidad 1»' })).toBeVisible();
}

/** Suelta archivos con un DataTransfer real del navegador. */
async function dropFiles(page: Page, target: Locator, files: { name: string; type: string; body: string }[]) {
  const dataTransfer = await page.evaluateHandle((list) => {
    const dt = new DataTransfer();
    for (const f of list) dt.items.add(new File([f.body], f.name, { type: f.type }));
    return dt;
  }, files);
  await target.dispatchEvent('dragenter', { dataTransfer });
  await target.dispatchEvent('dragover', { dataTransfer });
  await target.dispatchEvent('drop', { dataTransfer });
}

/** Sube varios archivos por el menú «Agregar» (la alternativa de teclado al arrastre). */
async function addMany(page: Page, files: { name: string; mimeType: string; buffer: Buffer }[]) {
  await page.getByRole('button', { name: 'Agregar a «Unidad 1»' }).click();
  const chooser = page.waitForEvent('filechooser');
  await page.getByRole('menuitem', { name: 'Varios archivos o vídeos…' }).click();
  await (await chooser).setFiles(files);
}

/** Bunny simulado a nivel de red: la API de subida (CONTRATO de la Fase 2) y el servidor TUS. Ningún byte sale del equipo. */
async function stubBunny(page: Page, { patchDelayMs = 0 } = {}) {
  let offset = 0;
  let length = 0;
  await page.route('**/bff/tenant/courses/*/material/video-uploads', async (route) => {
    const body = route.request().postDataJSON() as { sizeBytes: number };
    length = body.sizeBytes;
    await route.fulfill({ status: 201, json: {
      itemId: crypto.randomUUID(), videoId: crypto.randomUUID(), libraryId: '123', endpoint: 'https://video.bunnycdn.com/tusupload',
      signature: 'firma-e2e', expire: Math.floor(Date.now() / 1000) + 86_400, collectionId: 'col-e2e',
    } });
  });
  await page.route('https://video.bunnycdn.com/**', async (route) => {
    const req = route.request();
    const cors = {
      'access-control-allow-origin': '*', 'access-control-allow-headers': '*', 'access-control-allow-methods': 'POST, PATCH, HEAD, OPTIONS',
      'access-control-expose-headers': 'Location, Upload-Offset, Upload-Length, Tus-Resumable', 'tus-resumable': '1.0.0',
    };
    try {
      if (req.method() === 'OPTIONS') return await route.fulfill({ status: 204, headers: cors });
      if (req.method() === 'POST') return await route.fulfill({ status: 201, headers: { ...cors, location: 'https://video.bunnycdn.com/tusupload/e2e' } });
      if (req.method() === 'HEAD') {
        return await route.fulfill({ status: 200, headers: { ...cors, 'upload-offset': String(offset), 'upload-length': String(length), 'cache-control': 'no-store' } });
      }
      if (req.method() === 'PATCH') {
        if (patchDelayMs) await new Promise((r) => setTimeout(r, patchDelayMs));
        offset += req.postDataBuffer()?.length ?? 0;
        return await route.fulfill({ status: 204, headers: { ...cors, 'upload-offset': String(offset) } });
      }
      return await route.continue();
    } catch {
      // El navegador abortó la petición (pausa): ya no hay a quién responder.
    }
  });
}

test('dropping several files queues them in the tray; a failed PUT is retried and both land in the section', async ({ page, tenant }) => {
  const { courseId } = await courseWithSection(page, tenant, 'DND101');
  let failed = false;
  await page.route(`${STORAGE}/**`, async (route) => {
    if (route.request().method() === 'PUT' && !failed) {
      failed = true;
      return route.fulfill({ status: 500, body: 'fallo simulado' });
    }
    return route.continue();
  });
  await openCourse(page, tenant, courseId);
  await dropFiles(page, page.getByRole('list', { name: 'Elementos de «Unidad 1»' }), [
    { name: 'guia.pdf', type: 'application/pdf', body: '%PDF-1.4\n%%EOF\n' },
    { name: 'notas.txt', type: 'text/plain', body: 'apuntes de clase' },
    { name: 'virus.exe', type: 'application/x-msdownload', body: 'MZ' },
  ]);
  await expect(page.getByText('1 archivo no se puede subir')).toBeVisible();
  const tray = page.getByRole('region', { name: 'Bandeja de subidas' });
  await expect(tray.getByText('Error: el almacenamiento rechazó el archivo')).toBeVisible();
  await expectAccessible(page);
  const retry = tray.getByRole('button', { name: /^Reintentar/ });
  await expect(retry).toHaveCount(1);
  await retry.click();
  await expect(tray.getByText(/Todo listo/)).toBeVisible();
  await expect(page.getByRole('button', { name: 'Renombrar «guia»' })).toBeVisible();
  await expect(page.getByRole('button', { name: 'Renombrar «notas»' })).toBeVisible();
});

test('a video goes up through TUS with pause and resume, and the tray follows into the page editor', async ({ page, tenant }) => {
  await stubBunny(page, { patchDelayMs: 1500 });
  const { courseId, sectionId } = await courseWithSection(page, tenant, 'VID101');
  const pageItem = await call<{ id: string }>(page, 'POST', `tenant/sections/${sectionId}/items`, { kind: 'PAGE', title: 'Bienvenida' });
  await openCourse(page, tenant, courseId);
  await addMany(page, [{ name: 'clase.mp4', mimeType: 'video/mp4', buffer: Buffer.alloc(512 * 1024) }]);
  const tray = page.getByRole('region', { name: 'Bandeja de subidas' });
  await expect(tray.getByText(/Subiendo/)).toBeVisible();
  await tray.getByRole('button', { name: 'Pausar «clase.mp4»' }).click();
  await expect(tray.getByText(/En pausa/)).toBeVisible();
  await page.getByRole('link', { name: 'Editar «Bienvenida»' }).click();                 // navegación en el cliente
  await page.waitForURL(`**/courses/${courseId}/pages/${pageItem.id}`);
  await expect(tray).toBeVisible();
  await tray.getByRole('button', { name: 'Reanudar «clase.mp4»' }).click();
  await expect(tray.getByText(/Procesando|Listo/)).toBeVisible({ timeout: 20_000 });
  await expectAccessible(page);
});

test('closing the tab warns while a video upload is paused', async ({ page, tenant }) => {
  await stubBunny(page, { patchDelayMs: 5000 });
  const { courseId } = await courseWithSection(page, tenant, 'BUN101');
  await openCourse(page, tenant, courseId);
  await addMany(page, [{ name: 'larga.mp4', mimeType: 'video/mp4', buffer: Buffer.alloc(256 * 1024) }]);
  const tray = page.getByRole('region', { name: 'Bandeja de subidas' });
  await expect(tray.getByText(/Subiendo/)).toBeVisible();
  await tray.getByRole('button', { name: 'Pausar «larga.mp4»' }).click();
  const dialog = page.waitForEvent('dialog');
  await page.close({ runBeforeUnload: true });
  const shown = await dialog;
  expect(shown.type()).toBe('beforeunload');
  await shown.accept();
});

test('bulk actions publish, move and delete several items at once', async ({ page, tenant }) => {
  const { courseId, sectionId } = await courseWithSection(page, tenant, 'BLK101');
  await call(page, 'POST', `tenant/courses/${courseId}/sections`, { title: 'Unidad 2' });
  for (const title of ['Uno', 'Dos', 'Tres']) {
    await call(page, 'POST', `tenant/sections/${sectionId}/items`, { kind: 'LINK', url: `https://example.org/${title}`, title });
  }
  await openCourse(page, tenant, courseId);
  await page.getByRole('checkbox', { name: 'Seleccionar «Uno»' }).click();
  await page.keyboard.down('Shift');
  await page.getByRole('checkbox', { name: 'Seleccionar «Tres»' }).click();
  await page.keyboard.up('Shift');
  const bar = page.getByRole('toolbar', { name: 'Acciones en bloque' });
  await expect(bar.getByText('3 elementos seleccionados')).toBeVisible();
  await expectAccessible(page);
  await bar.getByRole('button', { name: 'Publicar' }).click();
  await expect(page.getByText('3 elementos publicados')).toBeVisible();
  await page.getByRole('checkbox', { name: 'Seleccionar «Dos»' }).click();
  await bar.getByRole('button', { name: 'Mover a…' }).click();
  await page.getByRole('menuitem', { name: 'Unidad 2' }).click();
  await expect(page.getByRole('list', { name: 'Elementos de «Unidad 2»' }).getByRole('button', { name: 'Renombrar «Dos»' })).toBeVisible();
  await page.getByRole('checkbox', { name: 'Seleccionar «Uno»' }).click();
  await bar.getByRole('button', { name: 'Eliminar' }).click();
  await page.getByRole('alertdialog').getByRole('button', { name: 'Eliminar' }).click();
  await expect(page.getByRole('button', { name: 'Renombrar «Uno»' })).toHaveCount(0);
});

test('a rich page autosaves, keeps pasted HTML safe and shows it to students with its image', async ({ page, browser, tenant }) => {
  const { courseId, sectionId } = await courseWithSection(page, tenant, 'PAG101');
  const studentId = await createUser(page, tenant, 'alumna-pag');
  await call(page, 'POST', `tenant/courses/${courseId}/enrollments`, { userIds: [studentId], roleCode: 'student' });
  await openCourse(page, tenant, courseId);
  await page.getByRole('button', { name: 'Agregar a «Unidad 1»' }).click();
  await page.getByRole('menuitem', { name: 'Página' }).click();
  await page.waitForURL(/\/pages\/[0-9a-f-]{36}$/);
  const editor = page.getByRole('textbox', { name: 'Contenido de la página' });
  await editor.click();
  await page.keyboard.type('Introducción a la unidad');
  await editor.evaluate((el) => {
    const dt = new DataTransfer();
    dt.setData('text/html', '<p>Pegado</p><img src="x" onerror="window.__xss=1"><script>window.__xss=1</script>');
    el.dispatchEvent(new ClipboardEvent('paste', { clipboardData: dt, bubbles: true, cancelable: true }));
  });
  await editor.evaluate((el, png) => {
    const bytes = Uint8Array.from(atob(png), (c) => c.charCodeAt(0));
    const dt = new DataTransfer();
    dt.items.add(new File([bytes], 'punto.png', { type: 'image/png' }));
    el.dispatchEvent(new ClipboardEvent('paste', { clipboardData: dt, bubbles: true, cancelable: true }));
  }, PNG_1X1);
  await expect(editor.locator('img[data-asset-id]')).toBeVisible();
  await expect(page.getByRole('status').filter({ hasText: /Borrador guardado/ })).toBeVisible();
  await expectAccessible(page);
  await page.getByRole('button', { name: 'Guardar' }).click();
  await expect(page.getByText('Página guardada')).toBeVisible();
  expect(await page.evaluate(() => (window as unknown as { __xss?: number }).__xss)).toBeUndefined();
  const pageId = page.url().split('/').pop()!;
  await call(page, 'PUT', `tenant/sections/${sectionId}/publication`, { status: 'PUBLISHED' });
  await call(page, 'PUT', `tenant/items/${pageId}/publication`, { status: 'PUBLISHED' });

  const ctx = await browser.newContext();
  const student = await ctx.newPage();
  await loginAs(student, tenant, 'alumna-pag');
  await student.goto(`http://${tenant.host}/courses/${courseId}`);
  await student.getByRole('button', { name: /Página sin título/ }).click();
  await expect(student.getByText('Introducción a la unidad')).toBeVisible();
  await expect(student.getByText('Pegado')).toBeVisible();
  await expect(student.locator(`img[src^="${STORAGE}"]`)).toBeVisible();
  await expect(student.locator('[onerror]')).toHaveCount(0);
  expect(await student.evaluate(() => (window as unknown as { __xss?: number }).__xss)).toBeUndefined();
  await expectAccessible(student);
  await ctx.close();
});

test('"/" searches the content by title and "?" lists the shortcuts', async ({ page, tenant }) => {
  const { courseId, sectionId } = await courseWithSection(page, tenant, 'BUS101');
  for (const title of ['Álgebra', 'Geometría', 'Cálculo']) {
    await call(page, 'POST', `tenant/sections/${sectionId}/items`, { kind: 'LINK', url: 'https://example.org/x', title });
  }
  await openCourse(page, tenant, courseId);
  await page.keyboard.press('/');
  const search = page.getByRole('searchbox', { name: 'Buscar por título' });
  await expect(search).toBeFocused();
  await page.keyboard.type('geometria');
  await expect(page.locator('mark')).toHaveText('Geometría');
  await expect(page.getByRole('status').filter({ hasText: '1 resultado' })).toBeVisible();
  await page.keyboard.press('Escape');
  await expect(search).toHaveValue('');
  await search.blur();
  await page.keyboard.type('?');
  await expect(page.getByRole('dialog', { name: 'Atajos de teclado' })).toBeVisible();
  await expectAccessible(page);
});
```

- [ ] **Step 2: Documentar y ejecutar**

En `frontend/README.md`, sección «E2E», añade:

```markdown
- La experiencia avanzada del material (`e2e/material-experience.spec.ts`) simula **Bunny** a nivel de red con `page.route`
  (la API `…/material/video-uploads` del contrato de la Fase 2 y el servidor TUS de `video.bunnycdn.com`); **R2** es el MinIO de
  `infra/docker-compose.dev.yml` y los fallos de subida se simulan interceptando el primer `PUT` a `E2E_STORAGE_ORIGINS`.
```

Run (backend `dev` con MinIO y `MEDIA_YOUTUBE_OEMBED_ENABLED=false`): `cd frontend && pnpm e2e e2e/material-experience.spec.ts`
Expected: 6 passed (axe sin violaciones). Si un test de vídeo falla por CORS en el TUS simulado, revisa que la Fase 2 añadió `https://video.bunnycdn.com` a `connect-src` (CSP) — no relajes la CSP en el test.

- [ ] **Step 3: Commit**

```bash
git add frontend/e2e/material-experience.spec.ts frontend/README.md
git commit -m "test: E2E de bandeja, soltado múltiple, acciones en bloque, página rica y atajos con Bunny y R2 simulados

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 26: Documentación de despliegue, ADR 0028, enmienda del ADR 0026 y memoria

**Files:**
- Modify: `docs/deploy.md` (sección nueva al final)
- Create: `memory/decisions/0028-pagina-rica-editor-sanitizacion.md`
- Modify: `memory/decisions/0026-modelo-material-curso.md` (sección «Enmienda» al final)
- Modify: `memory/context/estado-actual.md`, `memory/knowledge/aprendizajes.md`, `memory/00-index.md`, `memory/tasks/backlog.md`

**Interfaces:**
- Consumes: todo lo anterior (nombres exactos de tablas, endpoints, variables, cifras de la Task 24).
- Produces: guía de despliegue de V13, ADR aceptado, enmienda y memoria al día (properties `tipo`, `estado`, `fecha`, `tags`; wikilinks).

- [ ] **Step 1: `docs/deploy.md`**

Añade al final una sección con el siguiente número libre (tras la de la Fase 2):

```markdown
## Material de curso, fase 3 (V13)

- **Migración `V13__material_experiencia.sql`**: columna `course_item.page_version` y tablas `course_page_asset` y `course_page_draft`
  (RLS forzada, ambas en el respaldo de la institución). No hace backfill. Requiere V11 y V12 aplicadas (Flyway sin `out-of-order`).
- **Dependencia nueva del backend**: OWASP Java HTML Sanitizer (`20240325.1`); sanitiza el HTML de las páginas al guardar.
- **Borradores**: el autoguardado escribe un borrador por página y usuario; se borran a los `MATERIAL_DRAFT_TTL` (por defecto `P4D`) en la
  tarea periódica del material (solo la app pública: `platform-app` tiene `app.scheduling.enabled=false`).
- **Imágenes y archivos de páginas**: van directos a R2 con el ticket del material y cuentan en la cuota de archivos. La CSP no cambia:
  `STORAGE_ORIGINS` ya está en `img-src`.
- **Ruta nueva** `/courses/<id>/pages/<itemId>` (editor a pantalla completa, sin el shell); misma sesión y mismo BFF.
- **Acciones en bloque**: `POST /api/tenant/courses/<id>/material/bulk` (≤ 500 ítems, todo o nada).
```

- [ ] **Step 2: ADR 0028**

`memory/decisions/0028-pagina-rica-editor-sanitizacion.md`:

```markdown
---
tipo: adr
estado: aceptada
fecha: 2026-10-07
tags: [decision, material, editor, seguridad, autoguardado, frontend]
---

# ADR-0028: Página rica — ProseMirror, HTML sanitizado en el servidor y borrador de servidor con versión

## Contexto
La fase 3 del material (spec `docs/superpowers/specs/2026-10-07-material-de-curso-y-bunny-diseno.md` §6) pide páginas con títulos,
listas, tablas, enlaces, imágenes pegadas, vídeo y archivos, con autoguardado y sin abrir huecos de XSS. El presupuesto es de 300 KB gzip
por ruta contando los chunks `next/dynamic` ([[0010-frontend-accesibilidad-presupuesto]]). Moodle usa TinyMCE + HTMLPurifier y
`tiny_autosave` ([[moodle-profundo-editores-media]] §1.4 y §6).

## Decisión
- **Editor ProseMirror directo** (MIT, ≈ 75 KB gzip con tablas) en lugar de TipTap (≈ 117 KB gzip medido con StarterKit, imagen, tablas y
  marcador), en una ruta a pantalla completa `(focus)/courses/[id]/pages/[itemId]` sin el shell y cargado con `next/dynamic` (`ssr: false`).
- **El cliente envía `doc` (JSON) y `html`; el servidor manda**: `PageDocPolicy` acota el documento (tipos, profundidad 40, 1 MiB) y
  `PageSanitizer` (OWASP Java HTML Sanitizer) aplica una lista blanca sin `iframe`, `script`, `style` ni `src`; enlaces solo
  http/https/mailto con `rel="noopener noreferrer"`. Imágenes y archivos son referencias `data-asset-id` a assets **de esa página**
  (`course_page_asset`), y los reproductores, nodos tipados (`figure[data-embed=youtube|video]`) que el visor convierte en
  `youtube-nocookie.com` o en la URL firmada de Bunny.
- **Borrador de servidor por (página, usuario)** (`course_page_draft`, TTL 4 días) con la versión en que se basa; cada guardado sube
  `course_item.page_version` y el servidor responde 409 `PAGE_CONFLICT` si la versión base no es la actual: nunca se pisa una edición más nueva.
- **Visor sin efectos** (`RichContent`): trocea el HTML por los reproductores y pone URL firmadas con funciones puras.

## Consecuencias
XSS cerrado en el servidor aunque el cliente esté comprometido; el editor no encarece la pestaña del curso; los borradores sobreviven a
cambios de equipo y detectan conflictos. Costes: dos tablas y una columna (V13), un `SELECT … FOR UPDATE` por guardado, y la recogida de
adjuntos sin uso (con 1 h de margen para subidas en curso). `page_doc` puede divergir de `page_html` si un cliente malicioso los envía
distintos: solo afecta a su propia página (el estudiante solo ve `page_html`).

Relacionado: [[0026-modelo-material-curso]] · [[0025-archivos-solo-en-s3-videos-bunny]] · [[0013-multitenancy-rls]] · [[decisions/README|ADR]]
```

- [ ] **Step 3: Enmienda del ADR 0026**

Al final de `memory/decisions/0026-modelo-material-curso.md`:

```markdown
## Enmienda (2026-10-07, fase 3)
- Los ítems `PAGE` tienen versión (`course_item.page_version`), borradores por usuario (`course_page_draft`) y adjuntos propios
  (`course_page_asset`, cuentan en la cuota y se borran con la página o cuando dejan de usarse). Ver [[0028-pagina-rica-editor-sanitizacion]].
- Acciones en bloque (`publicar`, `ocultar`, `mover`, `eliminar`) en una transacción con el bloqueo del curso: todo o nada.
- Reordenar con teclado también cruza a la sección vecina.
```

- [ ] **Step 4: Memoria**

`memory/context/estado-actual.md`: property `actualizado` con la fecha del día y, al final de la lista «Hecho», la viñeta:

```markdown
- **Material de curso, fase 3 (experiencia avanzada):** plan `docs/superpowers/plans/2026-10-07-material-fase-3-experiencia.md`
  ([[0028-pagina-rica-editor-sanitizacion]], enmienda de [[0026-modelo-material-curso]]). V13 (versión de página, borradores con TTL,
  adjuntos de página); página rica con ProseMirror, HTML sanitizado con OWASP y nodos tipados para vídeo; autoguardado con conflicto de
  versión; soltar/pegar varios archivos y enlaces sobre una sección; bandeja de subidas con concurrencia 3, pausa/reanudar y aviso al
  cerrar; acciones en bloque atómicas; buscador con resaltado y atajos documentados.
```

`memory/knowledge/aprendizajes.md`: property `actualizado` con la fecha del día y, al final:

```markdown
## 2026-10-07 (material de curso, fase 3)
- `check-bundle.mjs` suma los chunks `next/dynamic` de cada ruta: un editor pesado no cabe en una ruta con shell; se aísla en su propia
  ruta. Lo que solo aparece tras una interacción (diálogos, la bandeja) va con `React.lazy`, como los toasts.
- ProseMirror directo (≈ 75 KB gzip con tablas) frente a TipTap (≈ 117 KB): la diferencia decide si cabe en 300 KB.
- `react-hooks` 7 prohíbe `setState` síncrono en efectos y leer `ref.current` en el render: el visor de HTML se resolvió con funciones
  puras (trocear por `figure` y reescribir `img`/`a`) en lugar de portales montados en un efecto.
- jsdom no implementa `ClipboardEvent` ni geometría de rangos: los tests de ProseMirror los simulan.
- Una versión optimista solo es fiable si se compara con la fila bloqueada **antes** de cargarla en el contexto de persistencia
  (`lockById` primero; luego permisos).
- OWASP Java HTML Sanitizer: las `ElementPolicy` reciben los atributos ya filtrados; así se exige `data-asset-id` en `img` y un
  reproductor completo en `figure`.
```

(Añade también lo que la skill `emil-design-eng` haya propuesto como mejora en la Task 24.)

`memory/00-index.md`, tras la línea del material (fase 1/2):

```markdown
- Material de curso (fase 3, experiencia avanzada): plan `docs/superpowers/plans/2026-10-07-material-fase-3-experiencia.md` · ADR [[0028-pagina-rica-editor-sanitizacion]] · despliegue: `docs/deploy.md` (sección V13) · atajos: `frontend/README.md`
```

`memory/tasks/backlog.md`: en la línea del REVOKE de `platform_audit`, sustituye la referencia a una versión concreta (sea «V10 …», «V12 o la siguiente libre …» o la que haya dejado la Fase 2) por:

```markdown
la **siguiente migración libre** (Flyway no tiene `out-of-order`: nunca puede ser menor que la última aplicada)
```

- [ ] **Step 5: Comprobar enlaces y properties**

Run: `grep -n "0028-pagina-rica-editor-sanitizacion" memory/00-index.md memory/context/estado-actual.md memory/decisions/0026-modelo-material-curso.md && head -6 memory/decisions/0028-pagina-rica-editor-sanitizacion.md && grep -n "REVOKE" memory/tasks/backlog.md`
Expected: tres coincidencias del ADR, el frontmatter con `tipo`, `estado`, `fecha`, `tags`, y la línea del REVOKE sin número de versión.

- [ ] **Step 6: Commit**

```bash
git add docs/deploy.md memory/decisions/0028-pagina-rica-editor-sanitizacion.md memory/decisions/0026-modelo-material-curso.md \
  memory/context/estado-actual.md memory/knowledge/aprendizajes.md memory/00-index.md memory/tasks/backlog.md
git commit -m "docs: despliegue de V13, ADR 0028 de la página rica, enmienda del ADR 0026 y memoria al día

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 27: Verificación final

**Files:** ninguno (solo verificación; si algo falla, se corrige en la tarea dueña y se repite todo).

**Interfaces:**
- Consumes: todo lo anterior.
- Produces: evidencia de que la fase es desplegable.

- [ ] **Step 1: Backend completo**

Run: `cd backend && ./mvnw -q verify`
Expected: BUILD SUCCESS. En la salida deben aparecer `MaterialPageSchemaTest`, `PageSanitizerTest`, `PageDocPolicyTest`, `MaterialPagesFlowTest`, `MaterialPageAssetsFlowTest`, `MaterialDraftPurgeTest`, `MaterialBulkFlowTest`, `MaterialPageBackupTest`, además de `ModularityTest`, `RlsInvariantTest`, `BackupFlowTest`, `MessageBundlesTest` y los de las Fases 1 y 2.

- [ ] **Step 2: Frontend completo**

Run: `cd frontend && export PATH=~/.nvm/versions/node/v24.14.0/bin:$PATH && pnpm lint && pnpm typecheck && pnpm test && pnpm build`
Expected: todo verde; `check-bundle.mjs` sin rutas por encima de 300 KB.

- [ ] **Step 3: E2E**

Run (backend `dev` con MinIO y `MEDIA_YOUTUBE_OEMBED_ENABLED=false`): `cd frontend && pnpm e2e`
Expected: toda la suite verde, incluidos los 6 flujos de `material-experience.spec.ts` y los de las Fases 1 y 2.

- [ ] **Step 4: Registrar el resultado**

Añade a la viñeta de la fase 3 en `memory/context/estado-actual.md` las cifras reales (tests del backend, tests de Vitest, KB de `/courses/[id]`, `/courses/[id]/pages/[itemId]` y `/design`, E2E) y haz commit:

```bash
git add memory/context/estado-actual.md
git commit -m "docs: verificación final del material de curso, fase 3

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

## Autorrevisión

**Cobertura del spec (§6 y §11, fase 3):**

| Requisito | Tareas |
|---|---|
| Página rica: títulos, listas, tablas, enlaces | 20 (esquema y comandos), 22 (barra), 23 (visor) |
| Imágenes pegadas o arrastradas a R2 (`COURSE_MATERIAL`) | 7 (backend), 11 (`uploadPageAsset`), 20 (pegado/soltado), 22 (inserción) |
| Vídeo incrustado (YouTube o de la institución) como nodo tipado | 3 (sanitizador), 20 (nodos), 22 (diálogo), 23 (`PageBody` + `playback`) |
| Archivos en la página | 7, 20 (`attachment`), 23 (descarga firmada) |
| Autoguardado de borrador | 1 (tabla), 6 (API), 8 (TTL), 21 (cliente), 22 (recuperar/conflicto) |
| Editor solo bajo demanda (`next/dynamic`) | 22 (`LazyPageEditor`), 24 (presupuesto) |
| Sanitización en el servidor, sin `iframe`/`script`, http/https/mailto, `noopener noreferrer`, cargas XSS | 3, 6 |
| `page_html` sanitizado + `page_doc` | 5, 6 |
| Soltar varios archivos: clasificación, título, YouTube/enlace, texto ignorado, cuota/tamaño antes de subir | 15 (`planDrop`, `classifyDroppedText`), 17 |
| Bandeja: progreso, pausa/reanudar, reintento, cancelar, persiste al navegar, `beforeunload`, teclado, `aria-live` | 13, 15, 16, 25 |
| Adaptador `createFileUploadTask` con el contrato `UploadTask` | 15 |
| Acciones en bloque atómicas con diálogo del sistema de diseño | 9, 18 |
| Reordenar entre secciones con arrastre y teclado | Fase 1 (arrastre y «Mover a…») + 14 (teclado en el borde) |
| Buscador por título refinado y atajos documentados | 12 (`HighlightText`), 19 |
| Pulido `emil-design-eng`, reduced-motion, vacíos, esqueletos, errores recuperables | 13, 16, 22, 23, 24 |
| E2E con Bunny/R2 simulados | 25 |
| ADR 0026 actualizado, memoria, backlog sin número de migración | 26 |
| Tablas nuevas con RLS y en el respaldo | 1, 10 |
| Componentes nuevos en la galería con axe | 12, 13, 23 |

**Placeholders:** ninguno de «TBD/TODO/implementar luego»; cada paso de código lleva el código completo. Las únicas instrucciones condicionales son de convivencia con la Fase 2 (conservar sus cambios, no duplicar la rama `MEDIA_NOT_CONFIGURED`) y el plan de contingencia del presupuesto (Task 24, con pasos concretos).

**Consistencia de nombres:**
- Plan 1: `MaterialService.editableSection/editableItem/section/removeItem/lockCourse/applyItemPositions/nextItemPosition/blank/truncate/userId`, `MaterialAccess.requireEdit/requireView/canEdit`, `MaterialViews.item`, `QuotaService.checkAfterUpload`, `MaterialFlowSupport` (`section`, `link`, `youtube`, `ticket`, `uploadFile`, `createFile`, `key`, `publishSection`, `publishItem`, `tenantSql`, `setQuota`, `getMaterial`, `itemTitles`), `useMaterialActions`, `materialKey`/`['material', courseId]`, `materialQuotaKey`/`['material-quota', courseId]`, `uploadMaterialFile`, `putWithProgress`, `contentTypeOf`, `isVideoFile`, `isAllowedMaterialType`, `classifyUrl`, `youTubeId`, `titleFromFilename`, `filterByTitle`, `flattenItems`, `SortableList`/`SortableLabels`, `InlineEditableText`, `useSortLabels`, `ContentEditor`, `SectionPanel`, `SectionItems`, `ItemRow`, `AddMenu`, `ItemViewer`, `MaterialViewer` — usados con esos nombres exactos.
- CONTRATO: `UploadState`, `UploadTask` (`id`, `itemId`, `file`, `kind`, `state`, `progress`, `error`, `pause`, `resume`, `cancel`, `retry`, `subscribe`), `createVideoUploadTask({ courseId, sectionId, file, title })`, `POST …/material/video-uploads`, `GET /items/{id}/playback` → `{embedUrl, expiresAt}`, `MEDIA_NOT_CONFIGURED`, `QUOTA_EXCEEDED`, `UPLOAD_TOO_LARGE`.
- Esquema del editor ↔ backend: los tipos de `createPageSchema` coinciden con `PageDocPolicy.NODES`/`MARKS`, y su HTML (`figure[data-embed]`, `img[data-asset-id]`, `p > a[data-asset-id]`, `a[target=_blank][rel]`) con la lista blanca de `PageSanitizer`.
- Errores: `PAGE_CONFLICT` (`currentVersion`) y `PAGE_TOO_LARGE` (`maxBytes`) en backend, `autosave.ts`, `page-editor.tsx` y `errors.ts`.

**Riesgos que vigilar al ejecutar:** formato exacto de salida de OWASP (los tests comprueban presencia/ausencia); compatibilidad de las rutas en dos *route groups* con Next 16 (Task 22, Step 1); que la Fase 2 haya añadido `https://video.bunnycdn.com` a `connect-src` y `https://player.mediadelivery.net` a `frame-src` (E2E y `PageBody`).
