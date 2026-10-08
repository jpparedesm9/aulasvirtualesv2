# Material de curso — Fase 1: contenido base — Plan de implementación

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Que un docente organice el material de su curso en secciones con archivos (R2), enlaces y vídeos de YouTube, con borrador/publicado/programado y cuota de archivos por institución, y que el estudiante lo consuma en un visor accesible; el superadministrador fija las cuotas por defecto y por institución.

**Architecture:** Dos módulos Modulith nuevos: `media` (entidad `media_video`, análisis de enlaces de YouTube y título por oEmbed; Bunny llega en la Fase 2) y `material` (secciones, ítems, publicación y programación con tarea periódica, cuotas, permisos por nodo del curso, API REST). `storage` se amplía con un **propósito** de asset (`BRANDING`/`COURSE_MATERIAL`) con tipos y tope propios; los bytes van del navegador a R2 por URL prefirmada y el backend solo autoriza, aplica la cuota y verifica con `HEAD`. El frontend añade la pestaña «Contenido» del curso (editor en el sitio con reordenación por arrastre y teclado) y un visor del estudiante, ambos con los componentes del sistema de diseño y cargados con `next/dynamic`.

**Tech Stack:** Spring Boot 4 + Spring Modulith 2.1 + JPA/Hibernate (multi-tenant por RLS) + Flyway + `java.net.http.HttpClient` + Jackson 3 (`tools.jackson`) + Testcontainers Postgres 17 (sin MinIO); Next.js 16 + React 19 + next-intl + TanStack Query + Radix (`radix-ui`) + Tailwind v4 + Vitest/axe + Playwright.

**Spec:** `docs/superpowers/specs/2026-10-07-material-de-curso-y-bunny-diseno.md` (§11, fase 1) · ADR nuevo `memory/decisions/0026-modelo-material-curso.md` (Task 27) · Regla vigente ADR-0025.

**Desviaciones deliberadas respecto al spec (justificadas en la tarea dueña y en el ADR 0026):**
1. `media_video`: el único global `(provider, external_id)` del spec impediría insertar el mismo vídeo de YouTube en dos cursos o instituciones (y filtraría su existencia entre instituciones por la RLS). Se usa un índice único **parcial** solo para `BUNNY`.
2. `publish_at` guarda también la fecha real de publicación (`PUBLISHED`), no solo la programada: CHECK `(status = 'DRAFT') = (publish_at IS NULL)`.
3. `tenant_quota` **no** entra en el respaldo de la institución (es configuración de plataforma, como `tenant_domain`): se añade a las exclusiones del test de cobertura.
4. `storage` amplía su contrato de forma aditiva (`AssetPurpose`, `Assets.findAll/readyBytes/downloadUrl/delete`, `AssetView.purpose/ownerUserId`, `ObjectStorage.presignGet(key, ttl, disposition)`): el spec decía «sin cambios de contrato», pero sin esto no hay cuota, descarga segura ni borrado.
5. Los docentes no tienen `assets:upload`: el material usa su propio endpoint de subida (`POST /courses/{id}/material/uploads`) y el genérico `/api/tenant/assets/uploads` **rechaza** `COURSE_MATERIAL` (si no, un administrador se saltaría la cuota).
6. `material` depende además de `settings` (cuotas por defecto) y `tenancy` (validar la institución en los endpoints de plataforma).
7. El catálogo publica un evento nuevo `CourseDeleted` para que borrar un curso no deje objetos huérfanos en R2.
8. La CSP necesita también `frame-src` con `STORAGE_ORIGINS` (PDF en línea desde R2); el spec §9 solo lista YouTube y Bunny.

## Global Constraints

- Paquete raíz `cloud.aulasvirtuales.lms`; módulos nuevos `material` y `media`: API pública en la raíz del paquete, el resto en `internal` (sin `package-info.java`, como los demás módulos salvo `shared`).
- Dependencias permitidas: `material → catalog, access, storage, media, settings, tenancy, shared`; `media → shared` (en la Fase 2 también `settings`). `media` nunca depende de `material`. `ModularityTest` debe seguir verde.
- Migración `V11__material_contenido.sql`; la `V10` queda reservada para el REVOKE de `platform_audit` (ni crearla ni ocuparla).
- Toda tabla nueva con `tenant_id`: `ENABLE ROW LEVEL SECURITY` + `FORCE ROW LEVEL SECURITY` + `CREATE POLICY tenant_isolation … USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant())`, y alta en `RlsInvariantTest.EXPECTED`.
- El rol de runtime `aulas_app` recibe DML por las *default privileges* de `infra/postgres/init*/01-app-role.*` y `backend/src/test/resources/db-test-app-role.sql`: como en V9, la migración **no** lleva `GRANT`.
- Ningún byte de archivo pasa por el backend: ticket → `PUT` prefirmado del navegador a R2 → `Assets.complete` (HEAD de tamaño y tipo; si no coincide, borra el objeto).
- Tipos `COURSE_MATERIAL` (lista exacta): `application/pdf`, `application/msword`, `application/vnd.openxmlformats-officedocument.wordprocessingml.document`, `application/vnd.ms-excel`, `application/vnd.openxmlformats-officedocument.spreadsheetml.sheet`, `application/vnd.ms-powerpoint`, `application/vnd.openxmlformats-officedocument.presentationml.presentation`, `application/vnd.oasis.opendocument.text`, `application/vnd.oasis.opendocument.spreadsheet`, `application/vnd.oasis.opendocument.presentation`, `text/plain`, `text/csv`, `text/markdown`, `application/zip`, `application/x-zip-compressed`, `audio/mpeg`, `audio/mp4`, `audio/ogg`, `audio/wav`, `audio/webm`, `image/png`, `image/jpeg`, `image/gif`, `image/webp`, `image/svg+xml`.
- En línea (`inline`) solo: `application/pdf`, `image/png`, `image/jpeg`, `image/gif`, `image/webp`, `text/plain`, `audio/mpeg`, `audio/mp4`, `audio/ogg`, `audio/wav`, `audio/webm`. Todo lo demás (SVG incluido) se firma con `Content-Disposition: attachment`.
- Tope técnico de un PUT de material: `app.storage.material.max-upload-bytes` = `1073741824` (1 GiB, env `S3_MATERIAL_MAX_UPLOAD_BYTES`); `BRANDING` sigue con `app.storage.max-upload-bytes` = `10485760`.
- Cuotas de fábrica: `file_bytes_limit` = `5368709120` (5 GiB por institución) y `max_file_bytes` = `209715200` (200 MiB por archivo); claves de ajuste `material.default.file_bytes_limit` y `material.default.max_file_bytes`; prioridad: `tenant_quota` > ajuste de plataforma > fábrica.
- Uso de archivos = suma de `asset.size_bytes` con `purpose = 'COURSE_MATERIAL'` y `status = 'READY'` de la institución.
- Errores nuevos: `QUOTA_EXCEEDED` 409 (propiedades `availableBytes`, `limitBytes`), `UPLOAD_TOO_LARGE` 422 (`maxBytes`), `LINK_INVALID` 422.
- Permisos: editar = `course:update` en el nodo del curso; ver = `course:update`, o `course:view` en el nodo con el curso no oculto para el usuario; el estudiante solo ve secciones e ítems «vivos» (publicados, o programados con `publish_at <= now`). Plataforma: `@PreAuthorize("hasAuthority('PLATFORM_ADMIN')")` + `@ConditionalOnProperty(name = "app.platform.admin-api-enabled", havingValue = "true", matchIfMissing = true)`.
- YouTube: hosts exactos `youtube.com`, `www.youtube.com`, `m.youtube.com`, `youtu.be`; id `^[A-Za-z0-9_-]{11}$`; reproducción `https://www.youtube-nocookie.com/embed/{id}`; miniatura `https://i.ytimg.com/vi/{id}/hqdefault.jpg`; oEmbed `https://www.youtube.com/oembed`, 3 s, sin redirecciones, cuerpo ≤ 64 KB; no consume cuota.
- Tests backend: `AbstractIntegrationTest` (Testcontainers Postgres 17), sin MinIO; `InMemoryObjectStorage` con `@TestConfiguration` + `@Bean @Primary`; ninguna llamada externa (`app.media.youtube.oembed-enabled: false` en `application-test.yml`); fixtures con `TestFixtures` y `TenantApi`.
- Tarea periódica: `@ConditionalOnProperty(name = "app.scheduling.enabled", havingValue = "true", matchIfMissing = true)`, recorre `TenantLookup.activeTenantIds()` con `TenantContext.runAs`, bloqueo `pg_try_advisory_xact_lock(hashtextextended('material-publish:' || coalesce(current_setting('app.tenant_id', true), ''), 0))`, `app.material.publish-delay` = `PT1M`.
- Respaldo: `media_video` (orden 40) y `course_section`, `course_item` (orden 70) en `BackupContributor`; `tenant_quota` excluida.
- Frontend: solo componentes de `src/components/ui/` y tokens v2; nada de hex ni `px` en `className`/`style` (ESLint). Todo componente nuevo de `ui/`: exportado en `ui/index.ts`, con entrada en `src/design/registry.tsx` (lo exige `registry.test.tsx`) y test con axe en `src/components/ui/__tests__/`.
- Frontend: textos en `messages/{es,en}.json` con las mismas claves (`src/lib/i18n/messages.test.ts`); espacios de nombres nuevos `material` y `platformQuota`; sentence case.
- Presupuesto: 300 KB gzip por ruta (JS inicial + chunks `next/dynamic`), verificado por `pnpm build` (`scripts/check-bundle.mjs`); `/courses/[id]` mide hoy 241 KB: editor y visor van en `next/dynamic` y sin dependencias nuevas.
- Accesibilidad WCAG 2.2 AA: foco visible (`focus-visible:focus-ring`), objetivos táctiles con los tamaños de la librería (`Button`/`IconButton`, `h-control`), `prefers-reduced-motion` (`motion-reduce:`), reordenar con teclado con anuncio `aria-live`, alternativa sin arrastre («Mover a…»).
- CSP: `frame-src 'self'` + `STORAGE_ORIGINS` + `https://www.youtube-nocookie.com`; `media-src 'self'` + `STORAGE_ORIGINS`; `img-src` + `https://i.ytimg.com`.
- Flyway no tiene `out-of-order`: tras aplicar V11 ya no se aplicará una V10, así que el REVOKE de `platform_audit` se numerará V12 o superior (Task 27 actualiza el backlog).
- Node ≥ 24 (`export PATH=~/.nvm/versions/node/v24.14.0/bin:$PATH`); backend `./mvnw` desde `backend/`; frontend `pnpm` desde `frontend/`.
- Commits en español con prefijo (`feat(backend):`, `feat(frontend):`, `test:`, `docs:`) y la línea final `Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>`.

## Review Focus

1. **Cuota con subidas concurrentes.** Dos tickets aceptados con el mismo uso que juntos superan el límite: el segundo `POST /sections/{id}/items {kind: FILE}` debe responder `409 QUOTA_EXCEEDED` y borrar su objeto de R2 (recomprobación tras `complete`). Test: `MaterialFilesFlowTest#quotaIsRecheckedWhenTheUploadCompletes` (Task 13).
2. **Programado con la fecha ya alcanzada antes de que pase la tarea.** El estudiante debe verlo en cuanto llega la fecha (la lectura usa `Publication.live`), y la tarea solo lo materializa. Tests: `MaterialPublicationFlowTest#scheduledContentIsVisibleAsSoonAsItsDateArrives` (Task 10) y `MaterialSchedulerTest#dueContentIsMaterializedOnceAndAnnounced` (Task 11).
3. **Ítem publicado dentro de una sección en borrador.** No debe filtrarse ni en el listado ni por la descarga directa. Tests: `MaterialPublicationFlowTest#publishedItemInDraftSectionStaysHidden` (Task 10) y `MaterialFilesFlowTest#studentCannotDownloadHiddenFiles` (Task 13).
4. **Tipos activos servidos en línea.** `?disposition=inline` de un SVG debe firmar `attachment` (XSS en el origen de R2). Tests: `AssetTypePolicyTest#activeTypesAreNeverInline` (Task 3) y `MaterialFilesFlowTest#svgIsAlwaysDownloadedAsAttachment` (Task 13).
5. **Reordenar a la vez (dos docentes o doble clic).** Sin bloqueo, el UNIQUE diferido salta en el commit como 500 o deja posiciones repetidas. Test: `MaterialSectionsFlowTest#concurrentMovesKeepPositionsDense` (Task 8; bloqueo asesor por curso en `MaterialService.lockCourse`).

## Contratos que consumen los Planes 2 y 3

**Tablas (V11):** `course_section(id, tenant_id, course_id, title, summary, position, status, publish_at, created_at, updated_at)`; `course_item(id, tenant_id, course_id, section_id, kind, title, position, status, publish_at, publish_when_ready, page_html, page_doc, asset_id, link_url, video_id, created_by, created_at, updated_at)`; `media_video(id, tenant_id, provider, external_id, title, status, encode_progress, duration_seconds, size_bytes, thumbnail_url, declared_size_bytes, error, created_by, created_at, updated_at)`; `tenant_quota(tenant_id, video_bytes_limit, file_bytes_limit, max_video_bytes, max_file_bytes, updated_at)`; `asset.purpose`.

**Java público:** `media.Videos`, `media.VideoView`, `media.YouTubeLink`, `media.MediaProvider {BUNNY, YOUTUBE}`, `media.VideoStatus {CREATED, UPLOADING, PROCESSING, READY, FAILED}`; `material.Materials`, `material.QuotaView`, `material.ItemKind {PAGE, FILE, LINK, VIDEO}`, `material.PublicationStatus {DRAFT, PUBLISHED, SCHEDULED}`, eventos `material.ItemPublished(courseId, sectionId, itemId)` y `material.ItemDeleted(courseId, itemId, kind)`; `catalog.CourseDeleted(courseId)`; `storage.AssetPurpose {BRANDING, COURSE_MATERIAL}`.

**REST tenant (`/api/tenant`):**

| Método y ruta | Cuerpo | Respuesta |
|---|---|---|
| `GET /courses/{courseId}/material[?view=student]` | — | `CourseMaterialView` |
| `POST /courses/{courseId}/sections` | `{title, summary?}` | 201 `SectionView` |
| `PATCH /sections/{sectionId}` | `{title?, summary?}` | `SectionView` |
| `DELETE /sections/{sectionId}` | — | 204 |
| `POST /sections/{sectionId}/move` | `{position}` | `SectionView` |
| `PUT /sections/{sectionId}/publication` | `{status, publishAt?}` | `SectionView` |
| `POST /sections/{sectionId}/items` | `{kind: LINK\|VIDEO\|FILE, title?, url?, assetId?}` | 201 `ItemView` (`PAGE` → 422 hasta la Fase 3) |
| `PATCH /items/{itemId}` | `{title?, url?}` | `ItemView` |
| `DELETE /items/{itemId}` | — | 204 |
| `POST /items/{itemId}/move` | `{sectionId, position}` | `ItemView` |
| `PUT /items/{itemId}/publication` | `{status, publishAt?}` | `ItemView` |
| `POST /courses/{courseId}/material/uploads` | `{filename, contentType, sizeBytes}` | 201 `UploadTicket {assetId, uploadUrl, headers, expiresAt}` |
| `GET /items/{itemId}/file?disposition=inline\|attachment` | — | `{url}` (`Cache-Control: no-store`) |
| `GET /courses/{courseId}/material/quota` | — | `QuotaView {fileBytesUsed, fileBytesLimit, maxFileBytes}` |

`ItemView {id, sectionId, kind, title, position, status, publishAt, visibleToStudents, file: {assetId, filename, contentType, sizeBytes}|null, link: {url}|null, video: {videoId, provider, externalId, status, durationSeconds, thumbnailUrl, embedUrl}|null}`; `SectionView {id, title, summary, position, status, publishAt, visibleToStudents, items}`; `CourseMaterialView {courseId, canEdit, sections}`.

**REST plataforma (`/api/platform`):** `GET|PUT /material/quota-defaults` (`{fileBytesLimit, maxFileBytes}`); `GET|PUT /tenants/{tenantId}/quota` (PUT `{fileBytesLimit: number|null, maxFileBytes: number|null}`, respuesta `{tenantId, fileBytesLimit, maxFileBytes, effectiveFileBytesLimit, effectiveMaxFileBytes, fileBytesUsed}`).

**Ajustes:** `material.default.file_bytes_limit`, `material.default.max_file_bytes` (`SettingKeys.MATERIAL_DEFAULTS`).

**Frontend:** tipos `ItemKind`, `PublicationStatus`, `MediaProvider`, `VideoStatus`, `MaterialItemDto`, `MaterialSectionDto`, `CourseMaterialDto`, `MaterialQuotaDto`, `QuotaDefaultsDto`, `TenantQuotaDto` en `src/lib/api/types.ts`; `src/lib/material/{files,outline,upload,hooks,errors,units}.ts`; componentes `QuotaBar`, `InlineEditableText`, `CollapsibleSection`, `SortableList` en `src/components/ui/`; carpeta `src/app/tenant/(app)/courses/[id]/content/`; rutas `/courses/[id]` (pestaña `content`), `/console/settings/material`, `/console/tenants/[id]`; espacios i18n `material`, `platformQuota`, claves `nav.materialQuotas`, `courses.tabContent`.

### Puntos de extensión reservados

**Fase 2 (Bunny):** `MediaProvider.BUNNY` ya está en el enum y en el CHECK; `media_video` ya tiene `encode_progress`, `size_bytes`, `declared_size_bytes`, `error` e índice `media_video_pending_idx`; `course_item.publish_when_ready` existe (CHECK: solo `VIDEO`); `tenant_quota.video_bytes_limit`/`max_video_bytes` existen y `TenantQuota` los mapea. **Decisión:** el endpoint `POST /api/tenant/courses/{courseId}/material/video-uploads` **no existe** en la Fase 1 (sin 501): el frontend detecta un vídeo y muestra `material.fileVideo`. La Fase 2 crea en `MaterialController` ese endpoint, `GET /api/tenant/items/{itemId}/playback`, `POST /api/webhooks/bunny-stream`, `/api/platform/settings/bunny` (+ `/test`); añade a `ErrorCode` `MEDIA_NOT_CONFIGURED` (409) y `VIDEO_NOT_READY` (409); añade a `SettingKeys` `media.bunny.library_id|api_key|token_key|readonly_key|cdn_host` y `material.default.video_bytes_limit|max_video_bytes`; amplía `QuotaView` con `videoBytesUsed, videoBytesLimit, maxVideoBytes` (componentes al final) y los DTO de plataforma con los campos de vídeo; amplía `Videos` (subida TUS, refresco de estado, URL de reproducción) y publica `media.VideoStatusChanged(videoId, status)` para que `material` aplique `publish_when_ready`. **Ojo con el spec §4:** una función `SECURITY DEFINER` propiedad del dueño **no** se salta `FORCE ROW LEVEL SECURITY` cuando el dueño no es superusuario (producción migra con `aulas`, ver ADR-0019). Propuesta para la V12: política adicional `CREATE POLICY definer_lookup ON media_video FOR SELECT USING (current_user = (SELECT tableowner FROM pg_tables WHERE schemaname = 'public' AND tablename = 'media_video'))` más la función `media_video_tenant(text)` `SECURITY DEFINER` (dentro de ella `current_user` es el dueño; `aulas_app` nunca cumple la condición).

**Limpieza (fase 2, spec §5):** la tarea de limpieza que llega con Bunny debe borrar también, con `Assets.delete`, los assets `PENDING` de más de 24 h y los `COURSE_MATERIAL` `READY` sin `course_item` de más de 24 h (subida completada cuya creación de ítem falló): en la fase 1 cuentan en la cuota hasta entonces.

**Fase 3 (experiencia avanzada):** `PAGE` (hoy `POST …/items {kind: PAGE}` → 422) con `page_html` sanitizado + `page_doc` (`CourseItem` ya los mapea), autoguardado `PUT /api/tenant/items/{itemId}/page`, acciones en bloque `POST /api/tenant/courses/{courseId}/material/bulk`, arrastre de varios archivos y bandeja de subidas (reutilizan `contentTypeOf`, `isVideoFile`, `classifyUrl`, `uploadMaterialFile` con `onProgress`/`signal`). El buscador por título ya existe en el visor (filtrado en cliente).

## Estructura de archivos

**Backend — crear** (`backend/src/main/java/cloud/aulasvirtuales/lms/…` salvo indicación)
- `resources/db/migration/V11__material_contenido.sql` — esquema completo de la fase (y de las columnas reservadas).
- `storage/AssetPurpose.java` — propósito del asset.
- `storage/internal/AssetTypePolicy.java` — tipos permitidos por propósito, tipos seguros en línea y `Content-Disposition`.
- `storage/internal/MaterialUploadProperties.java` — tope técnico de subida de material.
- `media/{MediaProvider,VideoStatus,VideoView,YouTubeLink,Videos}.java` — API del módulo `media`.
- `media/internal/{MediaService,YouTubeLinks,YouTubeTitles,OEmbedYouTubeTitles,YouTubeProperties,MediaBackupContributor}.java`, `media/internal/domain/MediaVideo.java`, `media/internal/repo/MediaVideoRepository.java`.
- `catalog/CourseDeleted.java` — evento previo al borrado de un curso.
- `material/{ItemKind,PublicationStatus,Materials,QuotaView,ItemPublished,ItemDeleted}.java` — API del módulo `material`.
- `material/internal/{MaterialService,MaterialAccess,MaterialViews,Publication,LinkPolicy,QuotaService,MaterialJobs,MaterialScheduler,MaterialBackupContributor}.java`.
- `material/internal/domain/{CourseSection,CourseItem,TenantQuota}.java`, `material/internal/repo/{CourseSectionRepository,CourseItemRepository,TenantQuotaRepository}.java`.
- `material/internal/web/{MaterialController,MaterialRequests,PlatformQuotaController,QuotaDtos}.java`.

**Backend — modificar**
- `storage/{Assets,AssetView,UploadRequest,ObjectStorage}.java`, `storage/internal/{AssetService,S3ObjectStorage}.java`, `storage/internal/domain/Asset.java`, `storage/internal/repo/AssetRepository.java`, `storage/internal/web/AssetController.java`.
- `settings/SettingKeys.java`, `settings/internal/SettingRegistry.java` (`Map.of` → `Map.ofEntries`).
- `shared/error/{ErrorCode,DomainException,ProblemAdvice}.java`; `catalog/internal/CatalogService.java` (publica `CourseDeleted`).
- `resources/{application.yml,messages.properties,messages_en.properties}`; `test/resources/application-test.yml`.

**Backend — tests** (`backend/src/test/java/cloud/aulasvirtuales/lms/…`)
- Crear: `material/internal/{MaterialSchemaTest,MaterialFlowSupport,MaterialSectionsFlowTest,MaterialItemsFlowTest,MaterialPublicationFlowTest,MaterialSchedulerTest,MaterialQuotaFlowTest,MaterialFilesFlowTest,MaterialBackupTest,LinkPolicyTest}.java`, `material/internal/web/PlatformQuotaControllerTest.java`, `media/internal/{YouTubeLinksTest,MediaServiceTest,OEmbedYouTubeTitlesTest}.java`, `storage/internal/{AssetTypePolicyTest,AssetPurposeTest}.java`.
- Modificar: `RlsInvariantTest.java`, `backup/internal/BackupFlowTest.java`, `support/{InMemoryObjectStorage,ProbeController}.java`, `shared/error/ProblemAdviceTest.java`, `settings/internal/SettingRegistryTest.java`, `storage/internal/S3ObjectStorageTest.java`.

**Frontend — crear** (`frontend/…`)
- `src/lib/material/{files,outline,upload,hooks,errors,units}.ts` y sus tests (`hooks.test.tsx`; el resto `*.test.ts`).
- `src/components/ui/{quota-bar,inline-editable-text,collapsible-section,sortable-list}.tsx`, `src/components/ui/__tests__/{material-ui,sortable-list}.test.tsx`.
- `src/app/tenant/(app)/courses/[id]/content/`: `sort-labels.ts` y `{content-tab,content-editor,section-panel,section-items,item-row,add-menu,add-file-dialog,add-link-dialog,publication-menu,schedule-dialog,status-badge,item-meta,quota-summary,material-viewer,item-viewer,lazy}.tsx`, con tests `{content-editor,content-items,material-viewer,content-tab}.test.tsx`.
- `src/app/platform/console/settings/material/{page,quota-defaults-form}.tsx` + `quota-defaults-form.test.tsx`; `src/app/platform/console/tenants/[id]/tenant-quota-card.tsx` + test (sin react-hook-form: no necesitan `next/dynamic`).
- `e2e/material-flows.spec.ts`.

**Frontend — modificar**
- `src/lib/api/types.ts`, `src/lib/security/{csp.ts,csp.test.ts}`, `src/proxy.ts`, `src/components/ui/index.ts`, `src/design/registry.tsx`, `src/components/app/platform-shell.tsx`, `src/app/tenant/(app)/courses/[id]/{course-view,overview}.tsx`, `src/app/platform/console/tenants/[id]/page.tsx`, `messages/{es,en}.json`, `README.md`.

**Docs y memoria:** `docs/deploy.md` (§8), `memory/decisions/0026-modelo-material-curso.md`, `memory/context/estado-actual.md`, `memory/knowledge/aprendizajes.md`, `memory/00-index.md`, `memory/tasks/backlog.md`.

**Mapa de tareas:** 1 migración · 2 errores · 3-4 assets · 5-6 media · 7 ajustes · 8-11 material (secciones, ítems, publicación, tarea) · 12-13 cuota y archivos · 14 plataforma · 15 respaldo y compuerta backend · 16 CSP · 17 base frontend · 18-19 componentes · 20-21 editor · 22 visor · 23 integración y bundle · 24 portal · 25 pulido · 26 E2E · 27 docs/ADR/memoria · 28 verificación.

---

### Task 1: Migración V11 y esquema

**Files:**
- Create: `backend/src/main/resources/db/migration/V11__material_contenido.sql`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/media/internal/MediaBackupContributor.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/material/internal/MaterialBackupContributor.java`
- Create: `backend/src/test/java/cloud/aulasvirtuales/lms/material/internal/MaterialSchemaTest.java`
- Modify: `backend/src/test/java/cloud/aulasvirtuales/lms/RlsInvariantTest.java` (líneas 22-24, `EXPECTED`)
- Modify: `backend/src/test/java/cloud/aulasvirtuales/lms/backup/internal/BackupFlowTest.java` (líneas ~305-310, `excluded`)

**Interfaces:**
- Consumes: `tenant`, `course`, `asset`, `app_user` (V1–V9); `app_current_tenant()` (V1); `BackupContributor`/`BackupTable` (`shared.backup`).
- Produces: tablas `media_video`, `course_section`, `course_item`, `tenant_quota`; columna `asset.purpose text NOT NULL DEFAULT 'BRANDING'`; restricciones `course_section_position_uq`, `course_item_position_uq` (`DEFERRABLE INITIALLY DEFERRED`), `course_item_kind_ck`, `course_item_section_fk`, `media_video_bunny_uq`, `course_item_asset_uq`; contributors `MediaBackupContributor` (orden 40) y `MaterialBackupContributor` (orden 70).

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

/** Invariantes de V11 que la aplicación no debe poder romper: un tipo de ítem = sus columnas, posiciones únicas, ids de vídeo. */
class MaterialSchemaTest extends AbstractIntegrationTest {

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;
    @Autowired Environment env;
    @Autowired DataSource appDataSource;

    DriverManagerDataSource ownerDs;
    JdbcTemplate owner;
    TestFixtures.ProvisionedTenant t;
    TenantApi api;
    String admin;
    UUID courseId;

    @BeforeEach
    void seed() {
        ownerDs = new DriverManagerDataSource(env.getRequiredProperty("spring.flyway.url"),
                env.getRequiredProperty("spring.flyway.user"), env.getRequiredProperty("spring.flyway.password"));
        owner = new JdbcTemplate(ownerDs);
        t = fixtures.provision("msch");
        api = new TenantApi(mvc, t.host());
        admin = api.login(t.adminEmail(), t.adminPassword());
        courseId = course("SCH" + (System.nanoTime() % 100_000));
    }

    private UUID course(String code) {
        return UUID.fromString(TenantApi.json(api.post(admin, "/api/tenant/courses",
                "{\"shortName\":\"%s\",\"fullName\":\"Esquema\"}".formatted(code)), "$.id"));
    }

    private UUID section(UUID course, int position) {
        UUID id = UUID.randomUUID();
        owner.update("INSERT INTO course_section(id, tenant_id, course_id, title, position) VALUES (?,?,?,?,?)",
                id, t.tenantId(), course, "S" + position, position);
        return id;
    }

    private void item(UUID course, UUID section, String kind, int position, String linkUrl) {
        owner.update("INSERT INTO course_item(id, tenant_id, course_id, section_id, kind, title, position, link_url) VALUES (?,?,?,?,?,?,?,?)",
                UUID.randomUUID(), t.tenantId(), course, section, kind, "Ítem", position, linkUrl);
    }

    private void video(UUID tenant, String provider, String externalId) {
        owner.update("INSERT INTO media_video(id, tenant_id, provider, external_id, title, status) VALUES (?,?,?,?,?,'READY')",
                UUID.randomUUID(), tenant, provider, externalId, "Vídeo");
    }

    @Test
    void eachKindOnlyAcceptsItsOwnColumns() {
        UUID s = section(courseId, 0);
        item(courseId, s, "LINK", 0, "https://example.org");
        assertThatThrownBy(() -> item(courseId, s, "LINK", 1, null)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> item(courseId, s, "FILE", 1, "https://example.org")).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> item(courseId, s, "VIDEO", 1, null)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> item(courseId, s, "PAGE", 1, null)).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void anItemCannotPointToASectionOfAnotherCourse() {
        UUID s = section(courseId, 0);
        UUID other = course("OTRO" + (System.nanoTime() % 100_000));
        assertThatThrownBy(() -> item(other, s, "LINK", 0, "https://example.org")).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void positionsAreUniquePerCourseButCanBeSwappedInOneTransaction() {
        UUID a = section(courseId, 0);
        UUID b = section(courseId, 1);
        TransactionTemplate tx = new TransactionTemplate(new JdbcTransactionManager(ownerDs));
        tx.executeWithoutResult(s -> {
            owner.update("UPDATE course_section SET position = 1 WHERE id = ?", a);
            owner.update("UPDATE course_section SET position = 0 WHERE id = ?", b);
        });
        assertThat(owner.queryForObject("SELECT position FROM course_section WHERE id = ?", Integer.class, a)).isEqualTo(1);
        assertThatThrownBy(() -> tx.executeWithoutResult(s -> owner.update("UPDATE course_section SET position = 1 WHERE id = ?", b)))
                .hasStackTraceContaining("course_section_position_uq");
    }

    @Test
    void draftsHaveNoPublicationDateAndTheOthersDo() {
        assertThatThrownBy(() -> owner.update("INSERT INTO course_section(id, tenant_id, course_id, title, position, status, publish_at) VALUES (?,?,?,'X',0,'DRAFT',now())",
                UUID.randomUUID(), t.tenantId(), courseId)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> owner.update("INSERT INTO course_section(id, tenant_id, course_id, title, position, status) VALUES (?,?,?,'X',0,'SCHEDULED')",
                UUID.randomUUID(), t.tenantId(), courseId)).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void bunnyIdsAreGloballyUniqueWhileYouTubeIdsMayRepeat() {
        TestFixtures.ProvisionedTenant other = fixtures.provision("msch2");
        video(t.tenantId(), "YOUTUBE", "dQw4w9WgXcQ");
        video(other.tenantId(), "YOUTUBE", "dQw4w9WgXcQ");
        video(t.tenantId(), "YOUTUBE", "dQw4w9WgXcQ");
        String guid = UUID.randomUUID().toString();
        video(t.tenantId(), "BUNNY", guid);
        assertThatThrownBy(() -> video(other.tenantId(), "BUNNY", guid)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> video(t.tenantId(), "YOUTUBE", "corto")).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> video(t.tenantId(), "VIMEO", "dQw4w9WgXcQ")).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void assetsDefaultToBrandingPurpose() {
        UUID id = UUID.randomUUID();
        owner.update("INSERT INTO asset(id, tenant_id, storage_key, content_type, size_bytes, original_filename, visibility, status) VALUES (?,?,?,?,?,?,?,?)",
                id, t.tenantId(), "t/" + t.tenantId() + "/prv/x/" + id, "image/png", 1, "a.png", "PRIVATE", "PENDING");
        assertThat(owner.queryForObject("SELECT purpose FROM asset WHERE id = ?", String.class, id)).isEqualTo("BRANDING");
        assertThatThrownBy(() -> owner.update("UPDATE asset SET purpose = 'OTRO' WHERE id = ?", id)).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void rowsAreInvisibleFromAnotherInstitution() {
        section(courseId, 0);
        TestFixtures.ProvisionedTenant other = fixtures.provision("msch3");
        JdbcTemplate app = new JdbcTemplate(appDataSource);
        TransactionTemplate tx = new TransactionTemplate(new JdbcTransactionManager(appDataSource));
        Integer foreign = tx.execute(s -> {
            app.queryForObject("SELECT set_config('app.tenant_id', ?, true)", String.class, other.tenantId().toString());
            return app.queryForObject("SELECT count(*) FROM course_section", Integer.class);
        });
        Integer mine = tx.execute(s -> {
            app.queryForObject("SELECT set_config('app.tenant_id', ?, true)", String.class, t.tenantId().toString());
            return app.queryForObject("SELECT count(*) FROM course_section", Integer.class);
        });
        assertThat(foreign).isZero();
        assertThat(mine).isEqualTo(1);
    }
}
```

- [ ] **Step 2: Ejecutarlo y ver que falla**

Run: `cd backend && ./mvnw -q test -Dtest=MaterialSchemaTest`
Expected: FAIL — `relation "course_section" does not exist` (y `column "purpose" does not exist`).

- [ ] **Step 3: Escribir la migración**

```sql
-- Material de curso, fase 1 (spec docs/superpowers/specs/2026-10-07-material-de-curso-y-bunny-diseno.md §4).
-- Secciones e ítems del curso, vídeos (YouTube; Bunny en la fase 2, ya admitido por el esquema) y cuotas por institución.
-- Mismo patrón que V9: tenant_id + RLS forzada + política tenant_isolation. El rol de runtime (aulas_app) recibe
-- SELECT/INSERT/UPDATE/DELETE por las default privileges de init (infra/postgres/init*/01-app-role.*): no hay GRANT explícito.

-- ---------------------------------------------------------------- archivos: propósito del asset
ALTER TABLE asset ADD COLUMN purpose text NOT NULL DEFAULT 'BRANDING';
ALTER TABLE asset ADD CONSTRAINT asset_purpose_check CHECK (purpose IN ('BRANDING','COURSE_MATERIAL'));
CREATE INDEX asset_purpose_status_idx ON asset(tenant_id, purpose, status);

-- ---------------------------------------------------------------- vídeos
CREATE TABLE media_video (
  id                  uuid PRIMARY KEY,
  tenant_id           uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  provider            text NOT NULL CHECK (provider IN ('BUNNY','YOUTUBE')),
  external_id         text NOT NULL,
  title               text NOT NULL CHECK (length(title) BETWEEN 1 AND 255),
  status              text NOT NULL CHECK (status IN ('CREATED','UPLOADING','PROCESSING','READY','FAILED')),
  encode_progress     int NOT NULL DEFAULT 0 CHECK (encode_progress BETWEEN 0 AND 100),
  duration_seconds    int CHECK (duration_seconds IS NULL OR duration_seconds >= 0),
  size_bytes          bigint CHECK (size_bytes IS NULL OR size_bytes >= 0),          -- storageSize real de Bunny (fase 2)
  thumbnail_url       text,
  declared_size_bytes bigint CHECK (declared_size_bytes IS NULL OR declared_size_bytes >= 0), -- reserva de cuota (fase 2)
  error               text,
  created_by          uuid REFERENCES app_user(id) ON DELETE SET NULL,
  created_at          timestamptz NOT NULL DEFAULT now(),
  updated_at          timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT media_video_youtube_id_ck CHECK (provider <> 'YOUTUBE' OR external_id ~ '^[A-Za-z0-9_-]{11}$')
);
-- El GUID de Bunny identifica un vídeo en toda la plataforma; un mismo vídeo de YouTube puede insertarse en varios cursos e instituciones.
CREATE UNIQUE INDEX media_video_bunny_uq ON media_video(external_id) WHERE provider = 'BUNNY';
CREATE INDEX media_video_pending_idx ON media_video(updated_at) WHERE status IN ('CREATED','UPLOADING','PROCESSING');
ALTER TABLE media_video ENABLE ROW LEVEL SECURITY;
ALTER TABLE media_video FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON media_video
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

-- ---------------------------------------------------------------- secciones
CREATE TABLE course_section (
  id         uuid PRIMARY KEY,
  tenant_id  uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  course_id  uuid NOT NULL REFERENCES course(id) ON DELETE CASCADE,
  title      text NOT NULL CHECK (length(title) BETWEEN 1 AND 255),
  summary    text NOT NULL DEFAULT '',
  position   int NOT NULL CHECK (position >= 0),
  status     text NOT NULL DEFAULT 'DRAFT' CHECK (status IN ('DRAFT','PUBLISHED','SCHEDULED')),
  publish_at timestamptz,   -- PUBLISHED: fecha de publicación; SCHEDULED: fecha programada; DRAFT: nula
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_at timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT course_section_publication_ck CHECK ((status = 'DRAFT') = (publish_at IS NULL)),
  CONSTRAINT course_section_course_uq UNIQUE (id, course_id),
  -- diferible: reordenar renumera varias filas en una transacción
  CONSTRAINT course_section_position_uq UNIQUE (course_id, position) DEFERRABLE INITIALLY DEFERRED
);
CREATE INDEX course_section_due_idx ON course_section(publish_at) WHERE status = 'SCHEDULED';
ALTER TABLE course_section ENABLE ROW LEVEL SECURITY;
ALTER TABLE course_section FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON course_section
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

-- ---------------------------------------------------------------- ítems (columnas tipadas por caso, no JSON libre)
CREATE TABLE course_item (
  id                 uuid PRIMARY KEY,
  tenant_id          uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  course_id          uuid NOT NULL REFERENCES course(id) ON DELETE CASCADE,
  section_id         uuid NOT NULL,
  kind               text NOT NULL CHECK (kind IN ('PAGE','FILE','LINK','VIDEO')),
  title              text NOT NULL CHECK (length(title) BETWEEN 1 AND 255),
  position           int NOT NULL CHECK (position >= 0),
  status             text NOT NULL DEFAULT 'DRAFT' CHECK (status IN ('DRAFT','PUBLISHED','SCHEDULED')),
  publish_at         timestamptz,
  publish_when_ready boolean NOT NULL DEFAULT false,                 -- solo vídeo (fase 2)
  page_html          text,                                           -- PAGE: HTML ya sanitizado (fase 3)
  page_doc           jsonb,                                          -- PAGE: documento del editor (fase 3)
  asset_id           uuid REFERENCES asset(id) ON DELETE RESTRICT,   -- FILE
  link_url           text CHECK (link_url IS NULL OR length(link_url) <= 2048), -- LINK
  video_id           uuid REFERENCES media_video(id) ON DELETE RESTRICT,        -- VIDEO
  created_by         uuid REFERENCES app_user(id) ON DELETE SET NULL,
  created_at         timestamptz NOT NULL DEFAULT now(),
  updated_at         timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT course_item_section_fk FOREIGN KEY (section_id, course_id) REFERENCES course_section(id, course_id) ON DELETE CASCADE,
  CONSTRAINT course_item_publication_ck CHECK ((status = 'DRAFT') = (publish_at IS NULL)),
  CONSTRAINT course_item_kind_ck CHECK (
    (kind = 'PAGE'  AND page_html IS NOT NULL AND page_doc IS NOT NULL AND asset_id IS NULL AND link_url IS NULL AND video_id IS NULL) OR
    (kind = 'FILE'  AND asset_id IS NOT NULL AND page_html IS NULL AND page_doc IS NULL AND link_url IS NULL AND video_id IS NULL) OR
    (kind = 'LINK'  AND link_url IS NOT NULL AND page_html IS NULL AND page_doc IS NULL AND asset_id IS NULL AND video_id IS NULL) OR
    (kind = 'VIDEO' AND video_id IS NOT NULL AND page_html IS NULL AND page_doc IS NULL AND asset_id IS NULL AND link_url IS NULL)),
  CONSTRAINT course_item_when_ready_ck CHECK (NOT publish_when_ready OR kind = 'VIDEO'),
  CONSTRAINT course_item_position_uq UNIQUE (section_id, position) DEFERRABLE INITIALLY DEFERRED
);
CREATE INDEX course_item_course_idx ON course_item(course_id);
CREATE INDEX course_item_due_idx ON course_item(publish_at) WHERE status = 'SCHEDULED';
CREATE UNIQUE INDEX course_item_asset_uq ON course_item(asset_id) WHERE asset_id IS NOT NULL;
CREATE INDEX course_item_video_idx ON course_item(video_id) WHERE video_id IS NOT NULL;
ALTER TABLE course_item ENABLE ROW LEVEL SECURITY;
ALTER TABLE course_item FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON course_item
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

-- ---------------------------------------------------------------- cuotas por institución (NULL = valor por defecto de plataforma)
CREATE TABLE tenant_quota (
  tenant_id         uuid PRIMARY KEY REFERENCES tenant(id) ON DELETE CASCADE,
  video_bytes_limit bigint CHECK (video_bytes_limit IS NULL OR video_bytes_limit >= 0),
  file_bytes_limit  bigint CHECK (file_bytes_limit IS NULL OR file_bytes_limit >= 0),
  max_video_bytes   bigint CHECK (max_video_bytes IS NULL OR max_video_bytes > 0),
  max_file_bytes    bigint CHECK (max_file_bytes IS NULL OR max_file_bytes > 0),
  updated_at        timestamptz NOT NULL DEFAULT now()
);
ALTER TABLE tenant_quota ENABLE ROW LEVEL SECURITY;
ALTER TABLE tenant_quota FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON tenant_quota
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());
```

- [ ] **Step 4: Registrar las tablas nuevas en la RLS esperada y en el respaldo**

En `RlsInvariantTest.java` reemplaza la constante `EXPECTED` (líneas 22-24):

```java
    static final Set<String> EXPECTED = new TreeSet<>(Set.of("app_user", "refresh_token", "password_reset_token",
            "tenant_auth_method", "scope_node", "role", "role_capability", "role_assignment", "asset", "tenant_theme",
            "course_category", "course", "cohort", "cohort_member", "enrol_method", "enrollment", "backup_job", "backup_policy",
            "media_video", "course_section", "course_item", "tenant_quota"));
```

En `BackupFlowTest#everyTenantTableIsEitherBackedUpOrExplicitlyExcluded` reemplaza el `Set.of(...)` de `excluded`:

```java
        Set<String> excluded = Set.of(
                "refresh_token", "password_reset_token",   // secretos efímeros
                "tenant_domain",                           // configuración del entorno (DNS/TLS), no de los datos
                "backup_job", "backup_policy",             // el propio historial de respaldos
                "platform_audit",                          // auditoría de plataforma, fuera del alcance de la institución
                "tenant_quota");                           // cuota fijada por la plataforma: restaurar un respaldo no debe cambiarla
```

Crea `media/internal/MediaBackupContributor.java`:

```java
package cloud.aulasvirtuales.lms.media.internal;

import cloud.aulasvirtuales.lms.shared.backup.BackupContributor;
import cloud.aulasvirtuales.lms.shared.backup.BackupTable;
import java.util.List;
import org.springframework.stereotype.Component;

/** Referencias a vídeos. Los bytes de Bunny no se respaldan (ADR-0025): solo el registro. */
@Component
class MediaBackupContributor implements BackupContributor {
    @Override public int getOrder() { return 40; }

    @Override
    public List<BackupTable> tables() {
        return List.of(BackupTable.of("media_video", "t.created_at, t.id"));
    }
}
```

Crea `material/internal/MaterialBackupContributor.java`:

```java
package cloud.aulasvirtuales.lms.material.internal;

import cloud.aulasvirtuales.lms.shared.backup.BackupContributor;
import cloud.aulasvirtuales.lms.shared.backup.BackupTable;
import java.util.List;
import org.springframework.stereotype.Component;

/** Secciones e ítems (después de curso, asset y media_video, a los que referencian). tenant_quota queda fuera: es de plataforma. */
@Component
class MaterialBackupContributor implements BackupContributor {
    @Override public int getOrder() { return 70; }

    @Override
    public List<BackupTable> tables() {
        return List.of(BackupTable.of("course_section", "t.course_id, t.position, t.id"),
                BackupTable.of("course_item", "t.section_id, t.position, t.id"));
    }
}
```

- [ ] **Step 5: Ejecutar y ver que pasa**

Run: `cd backend && ./mvnw -q test -Dtest='MaterialSchemaTest,RlsInvariantTest,BackupFlowTest,ModularityTest'`
Expected: PASS (7 + 1 + 12 + 1 tests).

- [ ] **Step 6: Commit**

```bash
git add backend/src/main/resources/db/migration/V11__material_contenido.sql \
  backend/src/main/java/cloud/aulasvirtuales/lms/media/internal/MediaBackupContributor.java \
  backend/src/main/java/cloud/aulasvirtuales/lms/material/internal/MaterialBackupContributor.java \
  backend/src/test/java/cloud/aulasvirtuales/lms/material/internal/MaterialSchemaTest.java \
  backend/src/test/java/cloud/aulasvirtuales/lms/RlsInvariantTest.java \
  backend/src/test/java/cloud/aulasvirtuales/lms/backup/internal/BackupFlowTest.java
git commit -m "feat(backend): V11 con secciones, ítems, vídeos y cuotas del material de curso

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 2: Códigos de error y propiedades en problem+json

**Files:**
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/shared/error/ErrorCode.java` (líneas 33-35, antes de `INTERNAL_ERROR`)
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/shared/error/DomainException.java` (archivo completo, 15 líneas)
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/shared/error/ProblemAdvice.java` (líneas 35-38, `handleDomain`)
- Modify: `backend/src/main/resources/messages.properties`, `backend/src/main/resources/messages_en.properties` (al final)
- Modify: `backend/src/test/java/cloud/aulasvirtuales/lms/support/ProbeController.java` (nuevo endpoint)
- Modify: `backend/src/test/java/cloud/aulasvirtuales/lms/shared/error/ProblemAdviceTest.java` (nuevo test)

**Interfaces:**
- Consumes: `ProblemAdvice.problem(ErrorCode, Object...)`.
- Produces: `ErrorCode.QUOTA_EXCEEDED` (409, `error.quota.exceeded`), `ErrorCode.UPLOAD_TOO_LARGE` (422, `error.upload.too-large`), `ErrorCode.LINK_INVALID` (422, `error.link.invalid`); `DomainException withProperty(String name, Object value)`, `Map<String, Object> properties()`; cada propiedad se copia a la raíz del problem+json.

- [ ] **Step 1: Escribir el test que falla**

En `ProbeController.java` añade (junto a `conflict()`):

```java
    @GetMapping("/api/public/probe/quota")
    public String quota() {
        throw new DomainException(ErrorCode.QUOTA_EXCEEDED, 1024L).withProperty("availableBytes", 1024L).withProperty("limitBytes", 4096L);
    }
```

En `ProblemAdviceTest.java` añade:

```java
    @Test
    void domainPropertiesTravelInTheProblem() {
        var r = mvc.get().uri("/api/public/probe/quota").header("Host", "aulasvirtuales.cloud").header("Accept-Language", "es");
        assertThat(r).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("QUOTA_EXCEEDED");
        assertThat(mvc.get().uri("/api/public/probe/quota").header("Host", "aulasvirtuales.cloud"))
                .bodyJson().extractingPath("$.availableBytes").isEqualTo(1024);
        assertThat(mvc.get().uri("/api/public/probe/quota").header("Host", "aulasvirtuales.cloud"))
                .bodyJson().extractingPath("$.limitBytes").isEqualTo(4096);
    }
```

- [ ] **Step 2: Ejecutarlo y ver que falla**

Run: `cd backend && ./mvnw -q test -Dtest=ProblemAdviceTest`
Expected: FAIL de compilación — `cannot find symbol: variable QUOTA_EXCEEDED` / `method withProperty`.

- [ ] **Step 3: Implementación mínima**

`ErrorCode.java`, antes de `INTERNAL_ERROR(...)`:

```java
    QUOTA_EXCEEDED(HttpStatus.CONFLICT, "error.quota.exceeded"),
    UPLOAD_TOO_LARGE(HttpStatus.UNPROCESSABLE_CONTENT, "error.upload.too-large"),
    LINK_INVALID(HttpStatus.UNPROCESSABLE_CONTENT, "error.link.invalid"),
```

`DomainException.java` completo:

```java
package cloud.aulasvirtuales.lms.shared.error;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

public class DomainException extends RuntimeException {
    private final ErrorCode code;
    private final transient Object[] args;
    private final transient Map<String, Object> properties = new LinkedHashMap<>();

    public DomainException(ErrorCode code, Object... args) {
        super(code.name());
        this.code = code;
        this.args = args;
    }

    public ErrorCode code() { return code; }
    public Object[] args() { return args; }

    /** Dato estructurado para el cliente (p. ej. {@code availableBytes}); viaja como propiedad del problem+json. */
    public DomainException withProperty(String name, Object value) {
        properties.put(name, value);
        return this;
    }

    public Map<String, Object> properties() { return Collections.unmodifiableMap(properties); }
}
```

`ProblemAdvice.handleDomain`:

```java
    @ExceptionHandler(DomainException.class)
    public ProblemDetail handleDomain(DomainException ex) {
        ProblemDetail pd = problem(ex.code(), ex.args());
        ex.properties().forEach(pd::setProperty);
        return pd;
    }
```

`messages.properties` (al final):

```properties
error.quota.exceeded=No hay espacio suficiente en la cuota de archivos de la institución (disponibles: {0} bytes).
error.upload.too-large=El archivo supera el tamaño máximo permitido ({0} bytes).
error.link.invalid=El enlace no es válido: {0}
```

`messages_en.properties` (al final):

```properties
error.quota.exceeded=There is not enough space left in the institution's file quota ({0} bytes available).
error.upload.too-large=The file exceeds the maximum allowed size ({0} bytes).
error.link.invalid=The link is invalid: {0}
```

- [ ] **Step 4: Ejecutar y ver que pasa**

Run: `cd backend && ./mvnw -q test -Dtest='ProblemAdviceTest,MessageBundlesTest'`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add backend/src/main/java/cloud/aulasvirtuales/lms/shared/error backend/src/main/resources/messages*.properties \
  backend/src/test/java/cloud/aulasvirtuales/lms/support/ProbeController.java \
  backend/src/test/java/cloud/aulasvirtuales/lms/shared/error/ProblemAdviceTest.java
git commit -m "feat(backend): errores de cuota, tamaño y enlace con propiedades en problem+json

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 3: Assets con propósito (tipos y tope propios)

**Files:**
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/storage/AssetPurpose.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/storage/internal/AssetTypePolicy.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/storage/internal/MaterialUploadProperties.java`
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/storage/UploadRequest.java` (archivo completo, 13 líneas)
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/storage/AssetView.java` (archivo completo, 5 líneas)
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/storage/internal/domain/Asset.java` (campos l. 14-25, constructor l. 29-37, getters)
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/storage/internal/AssetService.java` (l. 26-56 `ALLOWED_TYPES`/constructor/`requestUpload`, l. 66-75 `complete`, l. 117-122 `view`)
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/storage/internal/web/AssetController.java` (l. 28-32 `requestUpload`)
- Modify: `backend/src/main/resources/application.yml` (bloque `app.storage`, tras `max-upload-bytes`)
- Create: `backend/src/test/java/cloud/aulasvirtuales/lms/storage/internal/AssetTypePolicyTest.java`
- Create: `backend/src/test/java/cloud/aulasvirtuales/lms/storage/internal/AssetPurposeTest.java`

**Interfaces:**
- Consumes: `Assets.requestUpload/complete` (contrato actual), `StorageConfigProvider.current()`.
- Produces: `enum AssetPurpose { BRANDING, COURSE_MATERIAL }`; `record UploadRequest(String filename, String contentType, long sizeBytes, Visibility visibility, AssetPurpose purpose)` + constructor de 4 argumentos (purpose = `null` → `BRANDING`) + `AssetPurpose purposeOrDefault()`; `record AssetView(UUID id, String contentType, long sizeBytes, String originalFilename, String visibility, String status, String url, String purpose, UUID ownerUserId)`; `AssetTypePolicy.allows(AssetPurpose, String)`, `isInlineSafe(String)`, `contentDisposition(boolean inline, String filename)`; `MaterialUploadProperties(long maxUploadBytes)` (`app.storage.material.max-upload-bytes`, defecto 1073741824).

- [ ] **Step 1: Escribir los tests que fallan**

`AssetTypePolicyTest.java`:

```java
package cloud.aulasvirtuales.lms.storage.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.storage.AssetPurpose;
import java.util.List;
import org.junit.jupiter.api.Test;

class AssetTypePolicyTest {

    static final String DOCX = "application/vnd.openxmlformats-officedocument.wordprocessingml.document";

    @Test
    void brandingKeepsItsOriginalList() {
        assertThat(AssetTypePolicy.allows(AssetPurpose.BRANDING, "image/png")).isTrue();
        assertThat(AssetTypePolicy.allows(AssetPurpose.BRANDING, "application/pdf")).isTrue();
        assertThat(AssetTypePolicy.allows(AssetPurpose.BRANDING, DOCX)).isFalse();
    }

    @Test
    void courseMaterialAcceptsDocumentsAudioAndImagesButNotVideoOrActiveContent() {
        for (String ok : List.of("application/pdf", DOCX, "application/vnd.ms-excel", "text/csv", "text/plain; charset=utf-8",
                "application/zip", "audio/mpeg", "image/svg+xml", "IMAGE/PNG")) {
            assertThat(AssetTypePolicy.allows(AssetPurpose.COURSE_MATERIAL, ok)).as(ok).isTrue();
        }
        for (String no : List.of("video/mp4", "text/html", "application/javascript", "application/x-msdownload", "")) {
            assertThat(AssetTypePolicy.allows(AssetPurpose.COURSE_MATERIAL, no)).as(no).isFalse();
        }
        assertThat(AssetTypePolicy.allows(AssetPurpose.COURSE_MATERIAL, null)).isFalse();
    }

    @Test
    void activeTypesAreNeverInline() {
        assertThat(AssetTypePolicy.isInlineSafe("application/pdf")).isTrue();
        assertThat(AssetTypePolicy.isInlineSafe("image/svg+xml")).isFalse();
        assertThat(AssetTypePolicy.isInlineSafe("text/html")).isFalse();
        assertThat(AssetTypePolicy.isInlineSafe(DOCX)).isFalse();
        assertThat(AssetTypePolicy.contentDisposition(true, "guía 1.pdf")).isEqualTo("inline; filename=\"gu_a_1.pdf\"");
        assertThat(AssetTypePolicy.contentDisposition(false, "x.svg")).isEqualTo("attachment; filename=\"x.svg\"");
    }
}
```

`AssetPurposeTest.java`:

```java
package cloud.aulasvirtuales.lms.storage.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.storage.AssetPurpose;
import cloud.aulasvirtuales.lms.storage.AssetView;
import cloud.aulasvirtuales.lms.storage.Assets;
import cloud.aulasvirtuales.lms.storage.UploadRequest;
import cloud.aulasvirtuales.lms.storage.UploadTicket;
import cloud.aulasvirtuales.lms.support.InMemoryObjectStorage;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.time.Year;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

@Import(AssetPurposeTest.MemoryStorage.class)
class AssetPurposeTest extends AbstractIntegrationTest {

    @TestConfiguration
    static class MemoryStorage {
        @Bean @Primary InMemoryObjectStorage memoryObjectStorage() { return new InMemoryObjectStorage(); }
    }

    static final String DOCX = "application/vnd.openxmlformats-officedocument.wordprocessingml.document";

    @Autowired Assets assets;
    @Autowired InMemoryObjectStorage storage;
    @Autowired TestFixtures fixtures;
    @Autowired MockMvcTester mvc;

    TestFixtures.ProvisionedTenant t;

    @BeforeEach
    void seed() { t = fixtures.provision("apur"); }

    <T> T as(Supplier<T> action) { return TenantContext.runAs(t.tenantId(), action); }

    UploadRequest material(String name, String type, long size) {
        return new UploadRequest(name, type, size, UploadRequest.Visibility.PRIVATE, AssetPurpose.COURSE_MATERIAL);
    }

    String key(UUID assetId) { return "t/" + t.tenantId() + "/prv/" + Year.now() + "/" + assetId; }

    static ErrorCode code(Throwable e) { return ((DomainException) e).code(); }

    @Test
    void courseMaterialAcceptsOfficeDocumentsAndKeepsItsPurpose() {
        UploadTicket ticket = as(() -> assets.requestUpload(material("guia.docx", DOCX, 3), t.adminUserId()));
        storage.put(key(ticket.assetId()), DOCX, new byte[]{1, 2, 3});
        AssetView v = as(() -> assets.complete(ticket.assetId()));
        assertThat(v.status()).isEqualTo("READY");
        assertThat(v.purpose()).isEqualTo("COURSE_MATERIAL");
        assertThat(v.ownerUserId()).isEqualTo(t.adminUserId());
    }

    @Test
    void brandingStillRejectsDocuments() {
        assertThatThrownBy(() -> as(() -> assets.requestUpload(
                new UploadRequest("guia.docx", DOCX, 3, UploadRequest.Visibility.PRIVATE), t.adminUserId())))
                .satisfies(e -> assertThat(code(e)).isEqualTo(ErrorCode.ASSET_INVALID));
    }

    @Test
    void eachPurposeHasItsOwnSizeCeiling() {
        long elevenMb = 11L * 1024 * 1024;
        assertThatThrownBy(() -> as(() -> assets.requestUpload(
                new UploadRequest("logo.png", "image/png", elevenMb, UploadRequest.Visibility.PUBLIC), t.adminUserId())))
                .satisfies(e -> assertThat(code(e)).isEqualTo(ErrorCode.ASSET_INVALID));
        UploadTicket ok = as(() -> assets.requestUpload(material("libro.pdf", "application/pdf", elevenMb), t.adminUserId()));
        storage.put(key(ok.assetId()), "application/pdf", new byte[(int) elevenMb]);
        assertThat(as(() -> assets.complete(ok.assetId())).status()).isEqualTo("READY");
        assertThatThrownBy(() -> as(() -> assets.requestUpload(material("enorme.pdf", "application/pdf", 2L << 30), t.adminUserId())))
                .satisfies(e -> assertThat(code(e)).isEqualTo(ErrorCode.ASSET_INVALID));
    }

    @Test
    void courseMaterialIsAlwaysPrivate() {
        assertThatThrownBy(() -> as(() -> assets.requestUpload(new UploadRequest("g.pdf", "application/pdf", 3,
                UploadRequest.Visibility.PUBLIC, AssetPurpose.COURSE_MATERIAL), t.adminUserId())))
                .satisfies(e -> assertThat(code(e)).isEqualTo(ErrorCode.ASSET_INVALID));
    }

    @Test
    void theGenericAssetEndpointRefusesCourseMaterial() {
        TenantApi api = new TenantApi(mvc, t.host());
        String admin = api.login(t.adminEmail(), t.adminPassword());
        assertThat(api.post(admin, "/api/tenant/assets/uploads",
                "{\"filename\":\"g.pdf\",\"contentType\":\"application/pdf\",\"sizeBytes\":3,\"visibility\":\"PRIVATE\",\"purpose\":\"COURSE_MATERIAL\"}"))
                .hasStatus(422);
        assertThat(api.post(admin, "/api/tenant/assets/uploads",
                "{\"filename\":\"l.png\",\"contentType\":\"image/png\",\"sizeBytes\":3,\"visibility\":\"PUBLIC\"}"))
                .hasStatus(201);
    }
}
```

- [ ] **Step 2: Ejecutarlos y ver que fallan**

Run: `cd backend && ./mvnw -q test -Dtest='AssetTypePolicyTest,AssetPurposeTest'`
Expected: FAIL de compilación — `cannot find symbol: class AssetPurpose` / `AssetTypePolicy`.

- [ ] **Step 3: Implementación mínima**

`storage/AssetPurpose.java`:

```java
package cloud.aulasvirtuales.lms.storage;

/** Para qué se sube un archivo: decide los tipos admitidos, el tope de tamaño y si cuenta en la cuota de material. */
public enum AssetPurpose { BRANDING, COURSE_MATERIAL }
```

`storage/UploadRequest.java` completo:

```java
package cloud.aulasvirtuales.lms.storage;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/** {@code purpose} nulo = {@link AssetPurpose#BRANDING} (compatibilidad con los clientes anteriores al material de curso). */
public record UploadRequest(@NotBlank(message = "{validation.required}") @Size(max = 255) String filename,
                            @NotBlank(message = "{validation.required}") String contentType,
                            @Min(1) long sizeBytes,
                            @NotNull Visibility visibility,
                            AssetPurpose purpose) {
    public enum Visibility { PUBLIC, PRIVATE }

    public UploadRequest(String filename, String contentType, long sizeBytes, Visibility visibility) {
        this(filename, contentType, sizeBytes, visibility, null);
    }

    public AssetPurpose purposeOrDefault() { return purpose == null ? AssetPurpose.BRANDING : purpose; }
}
```

`storage/AssetView.java` completo:

```java
package cloud.aulasvirtuales.lms.storage;

import java.util.UUID;

public record AssetView(UUID id, String contentType, long sizeBytes, String originalFilename, String visibility, String status, String url,
                        String purpose, UUID ownerUserId) { }
```

`storage/internal/MaterialUploadProperties.java`:

```java
package cloud.aulasvirtuales.lms.storage.internal;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** Tope técnico de un único PUT de material de curso. Los límites de negocio (por archivo y por institución) los aplica `material`. */
@ConfigurationProperties("app.storage.material")
public record MaterialUploadProperties(@DefaultValue("1073741824") long maxUploadBytes) { }
```

`storage/internal/AssetTypePolicy.java`:

```java
package cloud.aulasvirtuales.lms.storage.internal;

import cloud.aulasvirtuales.lms.storage.AssetPurpose;
import java.util.Locale;
import java.util.Set;

/** Tipos admitidos por propósito y cómo se sirve cada tipo (spec de material §4 y §9). */
final class AssetTypePolicy {

    static final Set<String> BRANDING = Set.of("image/png", "image/jpeg", "image/svg+xml", "image/webp", "image/x-icon",
            "image/vnd.microsoft.icon", "application/pdf");

    static final Set<String> COURSE_MATERIAL = Set.of(
            "application/pdf",
            "application/msword", "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            "application/vnd.ms-excel", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
            "application/vnd.ms-powerpoint", "application/vnd.openxmlformats-officedocument.presentationml.presentation",
            "application/vnd.oasis.opendocument.text", "application/vnd.oasis.opendocument.spreadsheet",
            "application/vnd.oasis.opendocument.presentation",
            "text/plain", "text/csv", "text/markdown",
            "application/zip", "application/x-zip-compressed",
            "audio/mpeg", "audio/mp4", "audio/ogg", "audio/wav", "audio/webm",
            "image/png", "image/jpeg", "image/gif", "image/webp", "image/svg+xml");

    /** Tipos que el navegador puede mostrar sin ejecutar nada. SVG y HTML quedan fuera: siempre `attachment`. */
    static final Set<String> INLINE_SAFE = Set.of("application/pdf", "image/png", "image/jpeg", "image/gif", "image/webp",
            "text/plain", "audio/mpeg", "audio/mp4", "audio/ogg", "audio/wav", "audio/webm");

    private AssetTypePolicy() { }

    static String normalize(String contentType) {
        if (contentType == null) return "";
        int semi = contentType.indexOf(';');
        return (semi < 0 ? contentType : contentType.substring(0, semi)).trim().toLowerCase(Locale.ROOT);
    }

    static boolean allows(AssetPurpose purpose, String contentType) {
        String t = normalize(contentType);
        return !t.isEmpty() && (purpose == AssetPurpose.COURSE_MATERIAL ? COURSE_MATERIAL : BRANDING).contains(t);
    }

    static boolean isInlineSafe(String contentType) {
        return INLINE_SAFE.contains(normalize(contentType));
    }

    static String contentDisposition(boolean inline, String filename) {
        String safe = filename == null || filename.isBlank() ? "archivo" : filename.replaceAll("[^A-Za-z0-9._-]", "_");
        return (inline ? "inline" : "attachment") + "; filename=\"" + safe + "\"";
    }
}
```

`Asset.java`: añade el import `cloud.aulasvirtuales.lms.storage.AssetPurpose`, el campo tras `ownerUserId`, el constructor nuevo y dos getters:

```java
    @Enumerated(EnumType.STRING) @Column(nullable = false) private AssetPurpose purpose = AssetPurpose.BRANDING;
```

```java
    public Asset(UUID id, String storageKey, String contentType, long sizeBytes, String originalFilename, Visibility visibility, UUID ownerUserId) {
        this(id, storageKey, contentType, sizeBytes, originalFilename, visibility, ownerUserId, AssetPurpose.BRANDING);
    }

    public Asset(UUID id, String storageKey, String contentType, long sizeBytes, String originalFilename, Visibility visibility, UUID ownerUserId,
                 AssetPurpose purpose) {
        this.id = id;
        this.storageKey = storageKey;
        this.contentType = contentType;
        this.sizeBytes = sizeBytes;
        this.originalFilename = originalFilename;
        this.visibility = visibility;
        this.ownerUserId = ownerUserId;
        this.purpose = purpose;
    }
```

```java
    public AssetPurpose getPurpose() { return purpose; }
    public UUID getOwnerUserId() { return ownerUserId; }
```

`AssetService.java`: borra la constante `ALLOWED_TYPES` (l. 26-27); añade el campo `private final MaterialUploadProperties material;` y sustituye el constructor, `requestUpload`, la comprobación de tamaño de `complete` y `view`:

```java
    public AssetService(AssetRepository assets, ObjectStorage storage, StorageConfigProvider config, MaterialUploadProperties material,
                        PlatformTransactionManager txManager) {
        this.assets = assets;
        this.storage = storage;
        this.config = config;
        this.material = material;
        this.tx = new TransactionTemplate(txManager);
    }

    @Override
    public UploadTicket requestUpload(UploadRequest r, UUID ownerUserId) {
        StorageProperties props = config.current();
        AssetPurpose purpose = r.purposeOrDefault();
        if (!AssetTypePolicy.allows(purpose, r.contentType())) throw new DomainException(ErrorCode.ASSET_INVALID, r.contentType());
        long max = maxBytes(purpose, props);
        if (r.sizeBytes() > max) throw new DomainException(ErrorCode.ASSET_INVALID, "size > " + max);
        if (purpose == AssetPurpose.COURSE_MATERIAL && r.visibility() != UploadRequest.Visibility.PRIVATE) {
            throw new DomainException(ErrorCode.ASSET_INVALID, "visibility");
        }
        UUID id = UUID.randomUUID();
        String scope = r.visibility() == UploadRequest.Visibility.PUBLIC ? "pub" : "prv";
        String key = "t/" + TenantContext.require() + "/" + scope + "/" + Year.now() + "/" + id;
        String safeName = r.filename().replaceAll("[^A-Za-z0-9._-]", "_");
        assets.save(new Asset(id, key, r.contentType(), r.sizeBytes(), safeName,
                Asset.Visibility.valueOf(r.visibility().name()), ownerUserId, purpose));
        String url = storage.presignPut(key, r.contentType(), r.sizeBytes(), UPLOAD_TTL);
        return new UploadTicket(id, url, uploadHeaders(r.contentType(), props.conditionalPut()), Instant.now().plus(UPLOAD_TTL));
    }

    private long maxBytes(AssetPurpose purpose, StorageProperties props) {
        return purpose == AssetPurpose.COURSE_MATERIAL ? material.maxUploadBytes() : props.maxUploadBytes();
    }
```

En `complete`, la condición de tamaño pasa a:

```java
        if (meta.sizeBytes() != a.getSizeBytes() || meta.sizeBytes() > maxBytes(a.getPurpose(), props) || !typeOk) {
```

y `view`:

```java
    private AssetView view(Asset a) {
        String url = a.getStatus() == Asset.Status.READY && a.getVisibility() == Asset.Visibility.PUBLIC
                ? storage.publicUrl(a.getStorageKey()) : null;
        return new AssetView(a.getId(), a.getContentType(), a.getSizeBytes(), a.getOriginalFilename(),
                a.getVisibility().name(), a.getStatus().name(), url, a.getPurpose().name(), a.getOwnerUserId());
    }
```

Añade `import cloud.aulasvirtuales.lms.storage.AssetPurpose;` (el `import cloud.aulasvirtuales.lms.storage.*;` ya lo cubre) y quita `import java.util.Set;` si queda sin uso.

`AssetController.requestUpload`:

```java
    @PostMapping("/uploads")
    @ResponseStatus(HttpStatus.CREATED)
    public UploadTicket requestUpload(@Valid @RequestBody UploadRequest body) {
        // El material de curso tiene su propio endpoint con permisos por curso y cuota (módulo material).
        if (body.purposeOrDefault() != AssetPurpose.BRANDING) throw new DomainException(ErrorCode.ASSET_INVALID, "purpose");
        return assets.requestUpload(body, AuthenticatedPrincipal.current().userId());
    }
```

con los imports `cloud.aulasvirtuales.lms.storage.AssetPurpose`, `cloud.aulasvirtuales.lms.shared.error.DomainException`, `cloud.aulasvirtuales.lms.shared.error.ErrorCode`.

`application.yml`, dentro de `app.storage` tras `max-upload-bytes: 10485760`:

```yaml
    material:
      # Tope técnico de un PUT de material de curso (los límites de negocio son las cuotas del módulo material).
      max-upload-bytes: ${S3_MATERIAL_MAX_UPLOAD_BYTES:1073741824}
```

- [ ] **Step 4: Ejecutar y ver que pasa**

Run: `cd backend && ./mvnw -q test -Dtest='AssetTypePolicyTest,AssetPurposeTest,ThemeFlowTest,BackupFlowTest,AssetEndpointsTest'`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add backend/src/main/java/cloud/aulasvirtuales/lms/storage backend/src/main/resources/application.yml \
  backend/src/test/java/cloud/aulasvirtuales/lms/storage/internal/AssetTypePolicyTest.java \
  backend/src/test/java/cloud/aulasvirtuales/lms/storage/internal/AssetPurposeTest.java
git commit -m "feat(backend): propósito de asset con tipos y tope propios para el material de curso

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 4: Assets — uso, descarga con disposición y borrado

**Files:**
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/storage/ObjectStorage.java` (tras `presignGet`, l. 15)
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/storage/internal/S3ObjectStorage.java` (tras `presignGet`, l. 46-51)
- Modify: `backend/src/test/java/cloud/aulasvirtuales/lms/support/InMemoryObjectStorage.java` (tras `presignGet`, l. 25)
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/storage/Assets.java` (archivo completo)
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/storage/internal/repo/AssetRepository.java` (archivo completo)
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/storage/internal/AssetService.java` (métodos nuevos tras `publicUrl`)
- Modify: `backend/src/test/java/cloud/aulasvirtuales/lms/storage/internal/S3ObjectStorageTest.java` (test nuevo)
- Modify: `backend/src/test/java/cloud/aulasvirtuales/lms/storage/internal/AssetPurposeTest.java` (tests nuevos)

**Interfaces:**
- Consumes: `AssetPurpose`, `AssetTypePolicy` (Task 3).
- Produces: `ObjectStorage.presignGet(String key, Duration ttl, String contentDisposition)`; `Assets.findAll(Collection<UUID>) → Map<UUID, AssetView>`, `Assets.downloadUrl(UUID assetId, boolean inline) → String`, `Assets.readyBytes(AssetPurpose) → long`, `Assets.delete(UUID assetId)` (fila en la transacción en curso; objeto de S3 tras el commit); `InMemoryObjectStorage.presignGet(key, ttl, cd)` = `"memory://get/" + key + "?disposition=" + URLEncoder.encode(cd, UTF_8)`.

- [ ] **Step 1: Escribir los tests que fallan**

En `S3ObjectStorageTest.java` añade (imports `java.time.Duration`):

```java
    @Test
    void presignedDownloadCarriesTheContentDisposition() {
        StorageConfigProvider config = mock(StorageConfigProvider.class);
        when(config.current()).thenReturn(new StorageProperties("http://localhost:9000", "us-east-1", "b", "k", "secret-12345", true, "", 1L, true));
        S3ObjectStorage storage = new S3ObjectStorage(new S3Clients(config), config);

        String url = storage.presignGet("t/x/prv/2026/a", Duration.ofMinutes(5), "attachment; filename=\"a.svg\"");

        assertThat(url).contains("response-content-disposition=attachment");
        assertThat(url).contains("a.svg");
    }
```

En `AssetPurposeTest.java` añade (imports `java.util.List`, `java.util.Map`, `java.net.URLEncoder`, `java.nio.charset.StandardCharsets`):

```java
    private UUID readyMaterial(String name, String type, int size) {
        UploadTicket ticket = as(() -> assets.requestUpload(material(name, type, size), t.adminUserId()));
        storage.put(key(ticket.assetId()), type, new byte[size]);
        as(() -> assets.complete(ticket.assetId()));
        return ticket.assetId();
    }

    @Test
    void readyBytesSumsOnlyReadyAssetsOfThatPurpose() {
        readyMaterial("a.pdf", "application/pdf", 5);
        readyMaterial("b.pdf", "application/pdf", 7);
        as(() -> assets.requestUpload(material("pendiente.pdf", "application/pdf", 100), t.adminUserId()));
        UploadTicket logo = as(() -> assets.requestUpload(new UploadRequest("l.png", "image/png", 3, UploadRequest.Visibility.PUBLIC), t.adminUserId()));
        storage.put("t/" + t.tenantId() + "/pub/" + Year.now() + "/" + logo.assetId(), "image/png", new byte[3]);
        assertThat(as(() -> assets.complete(logo.assetId())).status()).isEqualTo("READY");   // BRANDING: no cuenta
        assertThat(as(() -> assets.readyBytes(AssetPurpose.COURSE_MATERIAL))).isEqualTo(12L);
        assertThat(TenantContext.runAs(fixtures.provision("apur2").tenantId(), () -> assets.readyBytes(AssetPurpose.COURSE_MATERIAL))).isZero();
    }

    @Test
    void downloadUrlIsInlineOnlyForSafeTypes() {
        UUID pdf = readyMaterial("guia.pdf", "application/pdf", 4);
        UUID svg = readyMaterial("dibujo.svg", "image/svg+xml", 4);
        String enc = URLEncoder.encode("inline; filename=\"guia.pdf\"", StandardCharsets.UTF_8);
        assertThat(as(() -> assets.downloadUrl(pdf, true))).isEqualTo("memory://get/" + key(pdf) + "?disposition=" + enc);
        assertThat(as(() -> assets.downloadUrl(svg, true))).contains("attachment");
        assertThat(as(() -> assets.downloadUrl(pdf, false))).contains("attachment");
    }

    @Test
    void findAllReturnsTheRequestedAssets() {
        UUID a = readyMaterial("a.pdf", "application/pdf", 1);
        UUID b = readyMaterial("b.pdf", "application/pdf", 1);
        Map<UUID, AssetView> found = as(() -> assets.findAll(List.of(a, b, UUID.randomUUID())));
        assertThat(found).containsOnlyKeys(a, b);
        assertThat(as(() -> assets.findAll(List.of()))).isEmpty();
    }

    @Test
    void deleteRemovesTheRowAndThenTheObject() {
        UUID a = readyMaterial("a.pdf", "application/pdf", 2);
        as(() -> { assets.delete(a); return null; });
        assertThat(as(() -> assets.find(a))).isEmpty();
        assertThat(storage.exists(key(a))).isFalse();
    }
```

- [ ] **Step 2: Ejecutarlos y ver que fallan**

Run: `cd backend && ./mvnw -q test -Dtest='S3ObjectStorageTest,AssetPurposeTest'`
Expected: FAIL de compilación — `cannot find symbol: method presignGet(String,Duration,String)` / `readyBytes` / `downloadUrl` / `findAll` / `delete`.

- [ ] **Step 3: Implementación mínima**

`ObjectStorage.java`, tras `String presignGet(String key, Duration ttl);`:

```java
    /** GET prefirmado que fuerza {@code Content-Disposition} en la respuesta (p. ej. {@code attachment; filename="x.svg"}). */
    String presignGet(String key, Duration ttl, String contentDisposition);
```

`S3ObjectStorage.java`, tras el `presignGet` existente:

```java
    @Override
    public String presignGet(String key, Duration ttl, String contentDisposition) {
        S3Clients.Holder h = clients.requireConfigured();
        GetObjectRequest get = GetObjectRequest.builder().bucket(h.props().bucket()).key(key)
                .responseContentDisposition(contentDisposition).build();
        return h.presigner().presignGetObject(GetObjectPresignRequest.builder().signatureDuration(ttl).getObjectRequest(get).build())
                .url().toString();
    }
```

`InMemoryObjectStorage.java`, tras el `presignGet` existente (imports `java.net.URLEncoder`, `java.nio.charset.StandardCharsets`):

```java
    @Override public String presignGet(String key, Duration ttl, String contentDisposition) {
        return "memory://get/" + key + "?disposition=" + URLEncoder.encode(contentDisposition, StandardCharsets.UTF_8);
    }
```

`Assets.java` completo:

```java
package cloud.aulasvirtuales.lms.storage;

import java.util.Collection;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

public interface Assets {
    UploadTicket requestUpload(UploadRequest request, UUID ownerUserId);
    AssetView complete(UUID assetId);
    Optional<AssetView> find(UUID assetId);
    /** Assets de la institución actual por id (los que no existen se omiten). */
    Map<UUID, AssetView> findAll(Collection<UUID> assetIds);
    /** URL pública (asset PUBLIC) o GET prefirmado 10 min (PRIVATE). 409 si el asset no está READY. */
    String accessUrl(UUID assetId);
    /** GET prefirmado 10 min con Content-Disposition: {@code inline} solo si se pide y el tipo es seguro; si no, {@code attachment}. 409 si no está READY. */
    String downloadUrl(UUID assetId, boolean inline);
    Optional<String> publicUrl(UUID assetId);
    /** Bytes de los assets READY del propósito dado en la institución actual (cuotas). */
    long readyBytes(AssetPurpose purpose);
    /** Borra la fila en la transacción en curso y el objeto de S3 después del commit; un fallo de S3 solo se registra. */
    void delete(UUID assetId);
    /** Orígenes de storage que el frontend necesita para su CSP. */
    StorageEndpoints endpoints();
}
```

`AssetRepository.java` completo:

```java
package cloud.aulasvirtuales.lms.storage.internal.repo;

import cloud.aulasvirtuales.lms.storage.AssetPurpose;
import cloud.aulasvirtuales.lms.storage.internal.domain.Asset;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface AssetRepository extends JpaRepository<Asset, UUID> {

    @Query("select coalesce(sum(a.sizeBytes), 0) from Asset a where a.purpose = :purpose and a.status = :status")
    long sumSizeBytes(@Param("purpose") AssetPurpose purpose, @Param("status") Asset.Status status);
}
```

`AssetService.java`: añade el logger y los imports (`org.slf4j.Logger`, `org.slf4j.LoggerFactory`, `java.util.Collection`, `java.util.function.Function`, `java.util.stream.Collectors`, `org.springframework.transaction.support.TransactionSynchronization`, `org.springframework.transaction.support.TransactionSynchronizationManager`) y estos métodos tras `publicUrl`:

```java
    private static final Logger log = LoggerFactory.getLogger(AssetService.class);

    @Override
    @Transactional(readOnly = true)
    public Map<UUID, AssetView> findAll(Collection<UUID> assetIds) {
        if (assetIds.isEmpty()) return Map.of();
        return assets.findAllById(assetIds).stream().map(this::view).collect(Collectors.toMap(AssetView::id, Function.identity()));
    }

    @Override
    @Transactional(readOnly = true)
    public String downloadUrl(UUID assetId, boolean inline) {
        Asset a = assets.findById(assetId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        if (a.getStatus() != Asset.Status.READY) throw new DomainException(ErrorCode.CONFLICT);
        boolean asInline = inline && AssetTypePolicy.isInlineSafe(a.getContentType());
        return storage.presignGet(a.getStorageKey(), DOWNLOAD_TTL, AssetTypePolicy.contentDisposition(asInline, a.getOriginalFilename()));
    }

    @Override
    @Transactional(readOnly = true)
    public long readyBytes(AssetPurpose purpose) {
        return assets.sumSizeBytes(purpose, Asset.Status.READY);
    }

    @Override
    public void delete(UUID assetId) {
        assets.findById(assetId).ifPresent(a -> {
            String key = a.getStorageKey();
            assets.delete(a);
            afterCommit(() -> deleteObjectQuietly(key));
        });
    }

    private static void afterCommit(Runnable action) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            action.run();
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCommit() { action.run(); }
        });
    }

    private void deleteObjectQuietly(String key) {
        try {
            storage.delete(key);
        } catch (RuntimeException e) {
            log.warn("No se pudo borrar el objeto {} del almacenamiento: {}", key, e.toString());
        }
    }
```

- [ ] **Step 4: Ejecutar y ver que pasa**

Run: `cd backend && ./mvnw -q test -Dtest='S3ObjectStorageTest,AssetPurposeTest,BackupFlowTest'`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add backend/src/main/java/cloud/aulasvirtuales/lms/storage backend/src/test/java/cloud/aulasvirtuales/lms/support/InMemoryObjectStorage.java \
  backend/src/test/java/cloud/aulasvirtuales/lms/storage/internal/S3ObjectStorageTest.java \
  backend/src/test/java/cloud/aulasvirtuales/lms/storage/internal/AssetPurposeTest.java
git commit -m "feat(backend): uso por propósito, descarga con Content-Disposition y borrado de assets

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 5: Módulo `media` — enlaces de YouTube y `media_video`

**Files:**
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/media/{MediaProvider,VideoStatus,VideoView,YouTubeLink,Videos}.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/media/internal/{YouTubeLinks,MediaService}.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/media/internal/domain/MediaVideo.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/media/internal/repo/MediaVideoRepository.java`
- Create: `backend/src/test/java/cloud/aulasvirtuales/lms/media/internal/{YouTubeLinksTest,MediaServiceTest}.java`

**Interfaces:**
- Consumes: tabla `media_video` (Task 1); `ErrorCode.LINK_INVALID` (Task 2).
- Produces:
  - `enum MediaProvider { BUNNY, YOUTUBE }`, `enum VideoStatus { CREATED, UPLOADING, PROCESSING, READY, FAILED }`.
  - `record YouTubeLink(String videoId)` con `watchUrl()`, `embedUrl()` (`https://www.youtube-nocookie.com/embed/{id}`), `thumbnailUrl()`.
  - `record VideoView(UUID id, MediaProvider provider, String externalId, String title, VideoStatus status, Integer durationSeconds, Long sizeBytes, String thumbnailUrl, String embedUrl)` (`embedUrl` nulo para BUNNY).
  - `interface Videos { YouTubeLink parseYouTube(String url); String youTubeTitle(YouTubeLink link); VideoView createYouTube(YouTubeLink link, String title, UUID createdBy); Optional<VideoView> find(UUID videoId); Map<UUID, VideoView> findAll(Collection<UUID> videoIds); void delete(UUID videoId); }`
  - `MediaService.FALLBACK_TITLE = "Vídeo de YouTube"` (visibilidad de paquete).

- [ ] **Step 1: Escribir los tests que fallan**

`YouTubeLinksTest.java`:

```java
package cloud.aulasvirtuales.lms.media.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.media.YouTubeLink;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class YouTubeLinksTest {

    static final String ID = "dQw4w9WgXcQ";

    @Test
    void acceptsTheOfficialHostsAndUrlShapes() {
        for (String url : List.of("https://www.youtube.com/watch?v=" + ID, "https://youtube.com/watch?v=" + ID + "&t=10s",
                "http://YOUTUBE.com/watch?feature=share&v=" + ID, "https://m.youtube.com/watch?v=" + ID, "https://youtu.be/" + ID,
                "https://youtu.be/" + ID + "?si=abc", "https://www.youtube.com/embed/" + ID, "https://www.youtube.com/shorts/" + ID,
                "https://www.youtube.com/live/" + ID + "?feature=x", "  https://www.youtube.com/v/" + ID + "  ")) {
            assertThat(YouTubeLinks.parse(url)).as(url).contains(new YouTubeLink(ID));
        }
    }

    @Test
    void rejectsOtherHostsSchemesCredentialsAndMalformedIds() {
        for (String url : List.of("https://vimeo.com/123", "https://www.youtube.com.evil.com/watch?v=" + ID, "https://evil.com/youtu.be/" + ID,
                "javascript:alert(1)", "ftp://youtube.com/watch?v=" + ID, "https://user@youtube.com/watch?v=" + ID,
                "https://youtube.com:8443/watch?v=" + ID, "https://www.youtube.com/watch?v=corto", "https://www.youtube.com/playlist?list=PL1",
                "https://youtu.be/", "no es un enlace", "")) {
            assertThat(YouTubeLinks.parse(url)).as(url).isEmpty();
        }
        assertThat(YouTubeLinks.parse(null)).isEqualTo(Optional.empty());
    }

    @Test
    void buildsPrivacyEnhancedEmbedsAndThumbnails() {
        YouTubeLink link = new YouTubeLink(ID);
        assertThat(link.embedUrl()).isEqualTo("https://www.youtube-nocookie.com/embed/" + ID);
        assertThat(link.thumbnailUrl()).isEqualTo("https://i.ytimg.com/vi/" + ID + "/hqdefault.jpg");
        assertThat(link.watchUrl()).isEqualTo("https://www.youtube.com/watch?v=" + ID);
    }
}
```

`MediaServiceTest.java`:

```java
package cloud.aulasvirtuales.lms.media.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.media.MediaProvider;
import cloud.aulasvirtuales.lms.media.VideoStatus;
import cloud.aulasvirtuales.lms.media.VideoView;
import cloud.aulasvirtuales.lms.media.Videos;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class MediaServiceTest extends AbstractIntegrationTest {

    @Autowired Videos videos;
    @Autowired TestFixtures fixtures;

    TestFixtures.ProvisionedTenant t;

    @BeforeEach
    void seed() { t = fixtures.provision("med"); }

    @Test
    void createsReadyYouTubeVideosWithANoCookieEmbed() {
        VideoView v = TenantContext.runAs(t.tenantId(), () ->
                videos.createYouTube(videos.parseYouTube("https://youtu.be/dQw4w9WgXcQ"), "Clase 1", t.adminUserId()));
        assertThat(v.provider()).isEqualTo(MediaProvider.YOUTUBE);
        assertThat(v.status()).isEqualTo(VideoStatus.READY);
        assertThat(v.title()).isEqualTo("Clase 1");
        assertThat(v.embedUrl()).isEqualTo("https://www.youtube-nocookie.com/embed/dQw4w9WgXcQ");
        assertThat(TenantContext.runAs(t.tenantId(), () -> videos.find(v.id()))).contains(v);
        assertThat(TenantContext.runAs(t.tenantId(), () -> videos.findAll(List.of(v.id())))).containsOnlyKeys(v.id());
    }

    @Test
    void blankTitlesFallBackAndInvalidLinksAreRejected() {
        VideoView v = TenantContext.runAs(t.tenantId(), () ->
                videos.createYouTube(videos.parseYouTube("https://www.youtube.com/watch?v=dQw4w9WgXcQ"), "  ", t.adminUserId()));
        assertThat(v.title()).isEqualTo(MediaService.FALLBACK_TITLE);
        assertThatThrownBy(() -> videos.parseYouTube("https://vimeo.com/1"))
                .satisfies(e -> assertThat(((DomainException) e).code()).isEqualTo(ErrorCode.LINK_INVALID));
    }

    @Test
    void videosAreIsolatedPerInstitutionAndCanBeDeleted() {
        VideoView v = TenantContext.runAs(t.tenantId(), () ->
                videos.createYouTube(videos.parseYouTube("https://youtu.be/dQw4w9WgXcQ"), "Mía", t.adminUserId()));
        TestFixtures.ProvisionedTenant other = fixtures.provision("med2");
        assertThat(TenantContext.runAs(other.tenantId(), () -> videos.find(v.id()))).isEmpty();
        TenantContext.runAs(t.tenantId(), () -> videos.delete(v.id()));
        assertThat(TenantContext.runAs(t.tenantId(), () -> videos.find(v.id()))).isEmpty();
    }
}
```

- [ ] **Step 2: Ejecutarlos y ver que fallan**

Run: `cd backend && ./mvnw -q test -Dtest='YouTubeLinksTest,MediaServiceTest'`
Expected: FAIL de compilación — `package cloud.aulasvirtuales.lms.media does not exist`.

- [ ] **Step 3: Implementación mínima**

`media/MediaProvider.java`:

```java
package cloud.aulasvirtuales.lms.media;

/** Proveedor del vídeo. BUNNY llega en la fase 2 (el esquema ya lo admite). */
public enum MediaProvider { BUNNY, YOUTUBE }
```

`media/VideoStatus.java`:

```java
package cloud.aulasvirtuales.lms.media;

/** Estado del vídeo. Un vídeo de YouTube nace READY; los de Bunny recorren todos (fase 2, spec §5). */
public enum VideoStatus { CREATED, UPLOADING, PROCESSING, READY, FAILED }
```

`media/YouTubeLink.java`:

```java
package cloud.aulasvirtuales.lms.media;

import java.util.regex.Pattern;

/** Enlace de YouTube ya validado: solo el id de 11 caracteres; las URL se construyen siempre con hosts fijos. */
public record YouTubeLink(String videoId) {

    private static final Pattern ID = Pattern.compile("^[A-Za-z0-9_-]{11}$");

    public YouTubeLink {
        if (videoId == null || !ID.matcher(videoId).matches()) throw new IllegalArgumentException("id de YouTube no válido");
    }

    public String watchUrl() { return "https://www.youtube.com/watch?v=" + videoId; }

    /** Modo de privacidad mejorada (sin cookies hasta reproducir). */
    public String embedUrl() { return "https://www.youtube-nocookie.com/embed/" + videoId; }

    public String thumbnailUrl() { return "https://i.ytimg.com/vi/" + videoId + "/hqdefault.jpg"; }
}
```

`media/VideoView.java`:

```java
package cloud.aulasvirtuales.lms.media;

import java.util.UUID;

/** Vista de un vídeo para otros módulos. {@code embedUrl} es nulo para Bunny: su URL se firma por reproducción (fase 2). */
public record VideoView(UUID id, MediaProvider provider, String externalId, String title, VideoStatus status, Integer durationSeconds,
                        Long sizeBytes, String thumbnailUrl, String embedUrl) { }
```

`media/Videos.java`:

```java
package cloud.aulasvirtuales.lms.media;

import java.util.Collection;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** API del módulo media. En la fase 2 se amplía con la subida TUS a Bunny, el refresco de estado y la URL firmada. */
public interface Videos {
    /** Valida el enlace (hosts youtube.com, www., m., youtu.be; id de 11 caracteres). 422 LINK_INVALID si no lo es. */
    YouTubeLink parseYouTube(String url);
    /** Título por oEmbed (sin transacción, ≤ 3 s) o {@code "Vídeo de YouTube"} si no se puede obtener. */
    String youTubeTitle(YouTubeLink link);
    /** Registra un vídeo de YouTube (READY, sin cuota). Título en blanco = título por defecto. */
    VideoView createYouTube(YouTubeLink link, String title, UUID createdBy);
    Optional<VideoView> find(UUID videoId);
    Map<UUID, VideoView> findAll(Collection<UUID> videoIds);
    /** Borra el registro (en la fase 2 también el vídeo remoto de Bunny, con reintentos). */
    void delete(UUID videoId);
}
```

`media/internal/YouTubeLinks.java`:

```java
package cloud.aulasvirtuales.lms.media.internal;

import cloud.aulasvirtuales.lms.media.YouTubeLink;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/** Extrae el id de un enlace de YouTube aceptando solo los hosts oficiales (spec §5). */
final class YouTubeLinks {

    private static final Set<String> HOSTS = Set.of("youtube.com", "www.youtube.com", "m.youtube.com");
    private static final List<String> PATH_PREFIXES = List.of("/embed/", "/shorts/", "/live/", "/v/");
    private static final Pattern ID = Pattern.compile("^[A-Za-z0-9_-]{11}$");

    private YouTubeLinks() { }

    static Optional<YouTubeLink> parse(String raw) {
        if (raw == null) return Optional.empty();
        String s = raw.strip();
        if (s.isEmpty() || s.length() > 2048) return Optional.empty();
        URI u;
        try {
            u = new URI(s);
        } catch (URISyntaxException e) {
            return Optional.empty();
        }
        String scheme = u.getScheme() == null ? "" : u.getScheme().toLowerCase(Locale.ROOT);
        if (!scheme.equals("https") && !scheme.equals("http")) return Optional.empty();
        if (u.getHost() == null || u.getRawUserInfo() != null || u.getPort() != -1) return Optional.empty();
        String host = u.getHost().toLowerCase(Locale.ROOT);
        String path = u.getRawPath() == null ? "" : u.getRawPath();
        String id = null;
        if (host.equals("youtu.be")) {
            id = firstSegment(path);
        } else if (HOSTS.contains(host)) {
            if (path.equals("/watch")) {
                id = queryParam(u.getRawQuery(), "v");
            } else {
                for (String prefix : PATH_PREFIXES) {
                    if (path.startsWith(prefix)) id = firstSegment(path.substring(prefix.length() - 1));
                }
            }
        }
        return id != null && ID.matcher(id).matches() ? Optional.of(new YouTubeLink(id)) : Optional.empty();
    }

    /** "/abc/def" → "abc"; "/" → null. */
    private static String firstSegment(String path) {
        if (path == null || path.length() < 2) return null;
        int end = path.indexOf('/', 1);
        return end < 0 ? path.substring(1) : path.substring(1, end);
    }

    private static String queryParam(String rawQuery, String name) {
        if (rawQuery == null) return null;
        for (String pair : rawQuery.split("&")) {
            int eq = pair.indexOf('=');
            if (eq > 0 && pair.substring(0, eq).equals(name)) return pair.substring(eq + 1);
        }
        return null;
    }
}
```

`media/internal/domain/MediaVideo.java`:

```java
package cloud.aulasvirtuales.lms.media.internal.domain;

import cloud.aulasvirtuales.lms.media.MediaProvider;
import cloud.aulasvirtuales.lms.media.VideoStatus;
import cloud.aulasvirtuales.lms.media.YouTubeLink;
import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.TenantId;

@Entity
@Table(name = "media_video")
public class MediaVideo {
    @Id private UUID id;
    @TenantId @Column(name = "tenant_id", nullable = false) private UUID tenantId;
    @Enumerated(EnumType.STRING) @Column(nullable = false) private MediaProvider provider;
    @Column(name = "external_id", nullable = false) private String externalId;
    @Column(nullable = false) private String title;
    @Enumerated(EnumType.STRING) @Column(nullable = false) private VideoStatus status;
    @Column(name = "encode_progress", nullable = false) private int encodeProgress;
    @Column(name = "duration_seconds") private Integer durationSeconds;
    @Column(name = "size_bytes") private Long sizeBytes;
    @Column(name = "thumbnail_url") private String thumbnailUrl;
    @Column(name = "declared_size_bytes") private Long declaredSizeBytes;
    private String error;
    @Column(name = "created_by") private UUID createdBy;
    @Column(name = "created_at", nullable = false, updatable = false) private Instant createdAt = Instant.now();
    @Column(name = "updated_at", nullable = false) private Instant updatedAt = Instant.now();

    protected MediaVideo() { }

    public static MediaVideo youTube(UUID id, YouTubeLink link, String title, UUID createdBy) {
        MediaVideo v = new MediaVideo();
        v.id = id;
        v.provider = MediaProvider.YOUTUBE;
        v.externalId = link.videoId();
        v.title = title;
        v.status = VideoStatus.READY;
        v.encodeProgress = 100;
        v.thumbnailUrl = link.thumbnailUrl();
        v.createdBy = createdBy;
        return v;
    }

    public UUID getId() { return id; }
    public MediaProvider getProvider() { return provider; }
    public String getExternalId() { return externalId; }
    public String getTitle() { return title; }
    public VideoStatus getStatus() { return status; }
    public int getEncodeProgress() { return encodeProgress; }
    public Integer getDurationSeconds() { return durationSeconds; }
    public Long getSizeBytes() { return sizeBytes; }
    public String getThumbnailUrl() { return thumbnailUrl; }
    public Long getDeclaredSizeBytes() { return declaredSizeBytes; }
    public String getError() { return error; }
}
```

`media/internal/repo/MediaVideoRepository.java`:

```java
package cloud.aulasvirtuales.lms.media.internal.repo;

import cloud.aulasvirtuales.lms.media.internal.domain.MediaVideo;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface MediaVideoRepository extends JpaRepository<MediaVideo, UUID> { }
```

`media/internal/MediaService.java`:

```java
package cloud.aulasvirtuales.lms.media.internal;

import cloud.aulasvirtuales.lms.media.MediaProvider;
import cloud.aulasvirtuales.lms.media.VideoView;
import cloud.aulasvirtuales.lms.media.Videos;
import cloud.aulasvirtuales.lms.media.YouTubeLink;
import cloud.aulasvirtuales.lms.media.internal.domain.MediaVideo;
import cloud.aulasvirtuales.lms.media.internal.repo.MediaVideoRepository;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.util.Collection;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional
public class MediaService implements Videos {

    static final String FALLBACK_TITLE = "Vídeo de YouTube";
    private static final int MAX_TITLE = 255;

    private final MediaVideoRepository videos;

    public MediaService(MediaVideoRepository videos) {
        this.videos = videos;
    }

    @Override
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public YouTubeLink parseYouTube(String url) {
        return YouTubeLinks.parse(url).orElseThrow(() -> new DomainException(ErrorCode.LINK_INVALID, abbreviate(url)));
    }

    @Override
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public String youTubeTitle(YouTubeLink link) {
        return FALLBACK_TITLE;
    }

    @Override
    public VideoView createYouTube(YouTubeLink link, String title, UUID createdBy) {
        String name = title == null || title.isBlank() ? FALLBACK_TITLE : truncate(title.strip());
        return view(videos.save(MediaVideo.youTube(UUID.randomUUID(), link, name, createdBy)));
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<VideoView> find(UUID videoId) {
        return videos.findById(videoId).map(MediaService::view);
    }

    @Override
    @Transactional(readOnly = true)
    public Map<UUID, VideoView> findAll(Collection<UUID> videoIds) {
        if (videoIds.isEmpty()) return Map.of();
        return videos.findAllById(videoIds).stream().map(MediaService::view).collect(Collectors.toMap(VideoView::id, Function.identity()));
    }

    @Override
    public void delete(UUID videoId) {
        videos.findById(videoId).ifPresent(videos::delete);
    }

    static VideoView view(MediaVideo v) {
        String embed = v.getProvider() == MediaProvider.YOUTUBE ? new YouTubeLink(v.getExternalId()).embedUrl() : null;
        return new VideoView(v.getId(), v.getProvider(), v.getExternalId(), v.getTitle(), v.getStatus(), v.getDurationSeconds(),
                v.getSizeBytes(), v.getThumbnailUrl(), embed);
    }

    static String truncate(String s) { return s.length() > MAX_TITLE ? s.substring(0, MAX_TITLE) : s; }

    private static String abbreviate(String url) {
        if (url == null) return "";
        return url.length() > 80 ? url.substring(0, 80) + "…" : url;
    }
}
```

- [ ] **Step 4: Ejecutar y ver que pasa**

Run: `cd backend && ./mvnw -q test -Dtest='YouTubeLinksTest,MediaServiceTest,ModularityTest'`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add backend/src/main/java/cloud/aulasvirtuales/lms/media backend/src/test/java/cloud/aulasvirtuales/lms/media
git commit -m "feat(backend): módulo media con vídeos de YouTube validados

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 6: Título de YouTube por oEmbed (cliente HTTP acotado)

**Files:**
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/media/internal/{YouTubeTitles,OEmbedYouTubeTitles,YouTubeProperties}.java`
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/media/internal/MediaService.java` (constructor y `youTubeTitle`)
- Modify: `backend/src/main/resources/application.yml` (bloque `app`, tras `storage`)
- Modify: `backend/src/test/resources/application-test.yml` (bloque `app`)
- Create: `backend/src/test/java/cloud/aulasvirtuales/lms/media/internal/OEmbedYouTubeTitlesTest.java`
- Modify: `backend/src/test/java/cloud/aulasvirtuales/lms/media/internal/MediaServiceTest.java` (test nuevo)

**Interfaces:**
- Consumes: `YouTubeLink` (Task 5); bean `tools.jackson.databind.ObjectMapper` de Spring Boot (ya lo usa `BackupEngine`).
- Produces: `interface YouTubeTitles { Optional<String> title(YouTubeLink link); }` (interno); `@ConfigurationProperties("app.media.youtube") record YouTubeProperties(boolean oembedEnabled, String oembedUrl, Duration timeout)` (defectos `true`, `https://www.youtube.com/oembed`, `3s`); `Videos.youTubeTitle` usa oEmbed y cae a `"Vídeo de YouTube"`.

- [ ] **Step 1: Escribir los tests que fallan**

`OEmbedYouTubeTitlesTest.java` (servidor HTTP local del JDK: ninguna llamada a YouTube):

```java
package cloud.aulasvirtuales.lms.media.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.media.YouTubeLink;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class OEmbedYouTubeTitlesTest {

    static final YouTubeLink LINK = new YouTubeLink("dQw4w9WgXcQ");
    HttpServer server;
    String base;
    final AtomicInteger hits = new AtomicInteger();

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/ok", ex -> { hits.incrementAndGet(); reply(ex, 200, "{\"title\":\"  Clase 1: célula  \",\"author_name\":\"x\"}"); });
        server.createContext("/redirect", ex -> { ex.getResponseHeaders().add("Location", base + "/ok"); reply(ex, 302, ""); });
        server.createContext("/missing", ex -> reply(ex, 404, "{}"));
        server.createContext("/big", ex -> reply(ex, 200, "{\"title\":\"" + "x".repeat(70_000) + "\"}"));
        server.createContext("/slow", ex -> {
            try { Thread.sleep(1_500); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            reply(ex, 200, "{\"title\":\"Tarde\"}");
        });
        server.start();
        base = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterEach
    void stop() { server.stop(0); }

    static void reply(HttpExchange ex, int status, String body) throws IOException {
        byte[] b = body.getBytes(StandardCharsets.UTF_8);
        ex.sendResponseHeaders(status, b.length == 0 ? -1 : b.length);
        if (b.length > 0) {
            try (OutputStream out = ex.getResponseBody()) { out.write(b); }
        }
        ex.close();
    }

    OEmbedYouTubeTitles client(String path, boolean enabled, Duration timeout) {
        return new OEmbedYouTubeTitles(new YouTubeProperties(enabled, base + path, timeout), JsonMapper.builder().build());
    }

    @Test
    void readsAndTrimsTheTitle() {
        assertThat(client("/ok", true, Duration.ofSeconds(3)).title(LINK)).contains("Clase 1: célula");
    }

    @Test
    void neverFollowsRedirectsNorAcceptsErrorsOrHugeBodies() {
        assertThat(client("/redirect", true, Duration.ofSeconds(3)).title(LINK)).isEmpty();
        assertThat(hits.get()).isZero();
        assertThat(client("/missing", true, Duration.ofSeconds(3)).title(LINK)).isEmpty();
        assertThat(client("/big", true, Duration.ofSeconds(3)).title(LINK)).isEmpty();
    }

    @Test
    void givesUpAfterTheTimeout() {
        assertThat(client("/slow", true, Duration.ofMillis(300)).title(LINK)).isEmpty();
    }

    @Test
    void disabledMakesNoRequest() {
        assertThat(client("/ok", false, Duration.ofSeconds(3)).title(LINK)).isEmpty();
        assertThat(hits.get()).isZero();
    }
}
```

En `MediaServiceTest.java` añade:

```java
    @Test
    void titleFallsBackWhenOEmbedIsDisabledInTests() {
        assertThat(videos.youTubeTitle(videos.parseYouTube("https://youtu.be/dQw4w9WgXcQ"))).isEqualTo(MediaService.FALLBACK_TITLE);
    }
```

- [ ] **Step 2: Ejecutarlos y ver que fallan**

Run: `cd backend && ./mvnw -q test -Dtest='OEmbedYouTubeTitlesTest,MediaServiceTest'`
Expected: FAIL de compilación — `cannot find symbol: class OEmbedYouTubeTitles` / `YouTubeProperties`.

- [ ] **Step 3: Implementación mínima**

`media/internal/YouTubeTitles.java`:

```java
package cloud.aulasvirtuales.lms.media.internal;

import cloud.aulasvirtuales.lms.media.YouTubeLink;
import java.util.Optional;

/** Título de un vídeo de YouTube; vacío si no se puede obtener (nunca lanza). */
interface YouTubeTitles {
    Optional<String> title(YouTubeLink link);
}
```

`media/internal/YouTubeProperties.java`:

```java
package cloud.aulasvirtuales.lms.media.internal;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** oEmbed de YouTube: host fijo, límite de tiempo corto y desactivable (tests y E2E sin red externa). */
@ConfigurationProperties("app.media.youtube")
public record YouTubeProperties(@DefaultValue("true") boolean oembedEnabled,
                                @DefaultValue("https://www.youtube.com/oembed") String oembedUrl,
                                @DefaultValue("3s") Duration timeout) { }
```

`media/internal/OEmbedYouTubeTitles.java`:

```java
package cloud.aulasvirtuales.lms.media.internal;

import cloud.aulasvirtuales.lms.media.YouTubeLink;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/** GET a oEmbed sin seguir redirecciones, con límite de tiempo y de tamaño de respuesta (spec §5). */
@Component
class OEmbedYouTubeTitles implements YouTubeTitles {

    private static final Logger log = LoggerFactory.getLogger(OEmbedYouTubeTitles.class);
    private static final int MAX_BODY = 64 * 1024;
    private static final int MAX_TITLE = 255;

    private final YouTubeProperties props;
    private final ObjectMapper mapper;
    private final HttpClient http;

    OEmbedYouTubeTitles(YouTubeProperties props, ObjectMapper mapper) {
        this.props = props;
        this.mapper = mapper;
        this.http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).connectTimeout(props.timeout()).build();
    }

    @Override
    public Optional<String> title(YouTubeLink link) {
        if (!props.oembedEnabled()) return Optional.empty();
        URI uri = URI.create(props.oembedUrl() + "?format=json&url=" + URLEncoder.encode(link.watchUrl(), StandardCharsets.UTF_8));
        HttpRequest request = HttpRequest.newBuilder(uri).timeout(props.timeout()).header("Accept", "application/json").GET().build();
        try {
            HttpResponse<InputStream> response = http.send(request, HttpResponse.BodyHandlers.ofInputStream());
            try (InputStream in = response.body()) {
                if (response.statusCode() != 200) return Optional.empty();
                byte[] body = in.readNBytes(MAX_BODY + 1);
                if (body.length > MAX_BODY) return Optional.empty();
                String title = mapper.readTree(body).path("title").asString("").strip();
                if (title.isEmpty()) return Optional.empty();
                return Optional.of(title.length() > MAX_TITLE ? title.substring(0, MAX_TITLE) : title);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Optional.empty();
        } catch (IOException | RuntimeException e) {
            log.info("oEmbed de YouTube no disponible ({}): se usa el título por defecto", e.getClass().getSimpleName());
            return Optional.empty();
        }
    }
}
```

`MediaService.java`: nuevo campo `private final YouTubeTitles titles;`, constructor y `youTubeTitle`:

```java
    public MediaService(MediaVideoRepository videos, YouTubeTitles titles) {
        this.videos = videos;
        this.titles = titles;
    }

    @Override
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public String youTubeTitle(YouTubeLink link) {
        return titles.title(link).orElse(FALLBACK_TITLE);
    }
```

`application.yml`, dentro de `app:` tras el bloque `storage:`:

```yaml
  media:
    youtube:
      # Título de los vídeos pegados (oEmbed, host fijo, 3 s, sin redirecciones). false = sin llamadas externas.
      oembed-enabled: ${MEDIA_YOUTUBE_OEMBED_ENABLED:true}
      oembed-url: https://www.youtube.com/oembed
      timeout: 3s
```

`application-test.yml`, dentro de `app:`:

```yaml
  media:
    youtube:
      oembed-enabled: false
```

- [ ] **Step 4: Ejecutar y ver que pasa**

Run: `cd backend && ./mvnw -q test -Dtest='OEmbedYouTubeTitlesTest,MediaServiceTest,YouTubeLinksTest'`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add backend/src/main/java/cloud/aulasvirtuales/lms/media backend/src/main/resources/application.yml \
  backend/src/test/resources/application-test.yml backend/src/test/java/cloud/aulasvirtuales/lms/media
git commit -m "feat(backend): título de YouTube por oEmbed con límites de tiempo, tamaño y sin redirecciones

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 7: Ajustes de plataforma para las cuotas por defecto

**Files:**
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/settings/SettingKeys.java` (tras `STORAGE`, l. 13-14)
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/settings/internal/SettingRegistry.java` (l. 21-27, `DEFINITIONS`; validador nuevo)
- Modify: `backend/src/test/java/cloud/aulasvirtuales/lms/settings/internal/SettingRegistryTest.java` (test nuevo)

**Interfaces:**
- Consumes: `SettingRegistry.Definition(String key, boolean secret, Function<String, String> validator)`.
- Produces: `SettingKeys.MATERIAL_DEFAULT_FILE_BYTES_LIMIT = "material.default.file_bytes_limit"`, `SettingKeys.MATERIAL_DEFAULT_MAX_FILE_BYTES = "material.default.max_file_bytes"`, `SettingKeys.MATERIAL_DEFAULTS` (lista de ambas); `SettingRegistry.DEFINITIONS` con `Map.ofEntries`; validador «entero de bytes entre 1 y 2^50».

- [ ] **Step 1: Escribir el test que falla**

En `SettingRegistryTest.java`:

```java
    @Test
    void materialDefaultsArePositiveByteCounts() {
        for (String key : SettingKeys.MATERIAL_DEFAULTS) {
            assertThat(SettingRegistry.require(key).secret()).isFalse();
            assertThat(err(key, "209715200")).isNull();
            assertThat(err(key, " 5368709120 ")).isNull();
            assertThat(err(key, "0")).isNotNull();
            assertThat(err(key, "-1")).isNotNull();
            assertThat(err(key, "1.5")).isNotNull();
            assertThat(err(key, "mucho")).isNotNull();
            assertThat(err(key, "9999999999999999999")).isNotNull();
        }
        assertThat(SettingRegistry.require(SettingKeys.STORAGE_BUCKET).secret()).isFalse();
    }
```

- [ ] **Step 2: Ejecutarlo y ver que falla**

Run: `cd backend && ./mvnw -q test -Dtest=SettingRegistryTest`
Expected: FAIL de compilación — `cannot find symbol: variable MATERIAL_DEFAULTS`.

- [ ] **Step 3: Implementación mínima**

`SettingKeys.java`, tras la lista `STORAGE`:

```java
    // Cuotas por defecto del material de curso (bytes). La fase 2 añadirá material.default.video_bytes_limit,
    // material.default.max_video_bytes y media.bunny.{library_id,api_key,token_key,readonly_key,cdn_host}.
    public static final String MATERIAL_DEFAULT_FILE_BYTES_LIMIT = "material.default.file_bytes_limit";
    public static final String MATERIAL_DEFAULT_MAX_FILE_BYTES = "material.default.max_file_bytes";

    public static final List<String> MATERIAL_DEFAULTS = List.of(MATERIAL_DEFAULT_FILE_BYTES_LIMIT, MATERIAL_DEFAULT_MAX_FILE_BYTES);
```

`SettingRegistry.java`: sustituye `DEFINITIONS` y añade el validador (`Map.of` admite como máximo 10 pares; con `Map.ofEntries` se pueden seguir añadiendo claves en la fase 2):

```java
    private static final long MAX_BYTES = 1L << 50;   // 1 PiB: límite de cordura para cuotas

    private static final Map<String, Definition> DEFINITIONS = Map.ofEntries(
            def(SettingKeys.STORAGE_ENDPOINT, false, SettingRegistry::endpoint),
            def(SettingKeys.STORAGE_REGION, false, v -> REGION.matcher(v).matches() ? null : "región no válida"),
            def(SettingKeys.STORAGE_BUCKET, false, v -> BUCKET.matcher(v).matches() ? null : "nombre de bucket no válido"),
            def(SettingKeys.STORAGE_ACCESS_KEY, true, v -> CREDENTIAL.matcher(v).matches() ? null : "access key no válida"),
            def(SettingKeys.STORAGE_SECRET_KEY, true, v -> CREDENTIAL.matcher(v).matches() ? null : "secret key no válida"),
            def(SettingKeys.STORAGE_PUBLIC_BASE_URL, false, SettingRegistry::publicBaseUrl),
            def(SettingKeys.MATERIAL_DEFAULT_FILE_BYTES_LIMIT, false, SettingRegistry::bytes),
            def(SettingKeys.MATERIAL_DEFAULT_MAX_FILE_BYTES, false, SettingRegistry::bytes));

    private static Map.Entry<String, Definition> def(String key, boolean secret, Function<String, String> validator) {
        return Map.entry(key, new Definition(key, secret, validator));
    }

    private static String bytes(String v) {
        try {
            long n = Long.parseLong(v.trim());
            return n > 0 && n <= MAX_BYTES ? null : "debe estar entre 1 y " + MAX_BYTES + " bytes";
        } catch (NumberFormatException e) {
            return "debe ser un número entero de bytes";
        }
    }
```

- [ ] **Step 4: Ejecutar y ver que pasa**

Run: `cd backend && ./mvnw -q test -Dtest='SettingRegistryTest,PlatformSettingServiceTest,PlatformStorageControllerTest'`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add backend/src/main/java/cloud/aulasvirtuales/lms/settings backend/src/test/java/cloud/aulasvirtuales/lms/settings/internal/SettingRegistryTest.java
git commit -m "feat(backend): ajustes de plataforma para las cuotas por defecto del material

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 8: Módulo `material` — secciones, permisos y reordenación

**Files:**
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/material/{ItemKind,PublicationStatus,Materials,ItemDeleted}.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/material/internal/{Publication,MaterialAccess,MaterialViews,MaterialService}.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/material/internal/domain/{CourseSection,CourseItem}.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/material/internal/repo/{CourseSectionRepository,CourseItemRepository}.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/material/internal/web/{MaterialRequests,MaterialController}.java`
- Create: `backend/src/test/java/cloud/aulasvirtuales/lms/material/internal/{MaterialFlowSupport,MaterialSectionsFlowTest}.java`

**Interfaces:**
- Consumes: `Courses.require/find/isHiddenFor`, `CourseView.nodeId()` (catalog); `Permissions.has(UUID, String, long)`, `Capabilities.COURSE_UPDATE/COURSE_VIEW` (access); `Assets.findAll/delete` (Task 4); `Videos.findAll/delete` (Task 5); `AuthenticatedPrincipal.current()`.
- Produces:
  - `enum ItemKind { PAGE, FILE, LINK, VIDEO }`, `enum PublicationStatus { DRAFT, PUBLISHED, SCHEDULED }`, `record ItemDeleted(UUID courseId, UUID itemId, ItemKind kind)`.
  - `interface Materials { boolean canEdit(UUID courseId); boolean canView(UUID courseId); }` (la Task 12 añade `QuotaView quota()`).
  - `Publication.live(PublicationStatus, Instant publishAt, Instant now)`.
  - `MaterialAccess`: `CourseView requireEdit(UUID courseId)`, `CourseView requireView(UUID courseId)`, `boolean canEdit(CourseView)`, `boolean canEdit(UUID courseId)`, `boolean canView(UUID courseId)`.
  - `MaterialViews` con los records `FileInfo`, `LinkInfo`, `VideoInfo`, `ItemView`, `SectionView`, `CourseMaterialView` y `course(...)`, `section(CourseSection, List<CourseItem>, Instant)`, `item(CourseItem, CourseSection, Instant)`.
  - `MaterialService`: `material(UUID courseId, boolean studentView)`, `createSection(UUID courseId, String title, String summary)`, `updateSection(UUID sectionId, String title, String summary)`, `deleteSection(UUID sectionId)`, `moveSection(UUID sectionId, int position)`; ayudantes de paquete `editableSection(UUID)`, `section(UUID)`, `removeItem(CourseItem)`, `lockCourse(UUID)`, `applySectionPositions(List)`, `applyItemPositions(List)`, `nextItemPosition(UUID)`, `blank(String)`, `truncate(String)`, `userId()`.
  - `MaterialRequests`: `CreateSection(title, summary)`, `PatchSection(title, summary)`, `MoveSection(position)`, `CreateItem(kind, title, url, assetId)`, `PatchItem(title, url)`, `MoveItem(sectionId, position)`, `SetPublication(status, publishAt)`, `RequestUpload(filename, contentType, sizeBytes)`.
  - REST: `GET /api/tenant/courses/{courseId}/material[?view=student]`, `POST /api/tenant/courses/{courseId}/sections`, `PATCH|DELETE /api/tenant/sections/{sectionId}`, `POST /api/tenant/sections/{sectionId}/move`.
  - Test: `MaterialFlowSupport` (base de todos los tests de flujo del material).

- [ ] **Step 1: Escribir la base de tests y el test que falla**

`MaterialFlowSupport.java`:

```java
package cloud.aulasvirtuales.lms.material.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.support.InMemoryObjectStorage;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.time.Year;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Institución con un curso, una docente (rol teacher), una alumna (student) y una persona sin matrícula. Cada subclase lleva
 * {@code @Import(MaterialFlowSupport.MemoryStorage.class)} (así todas comparten el mismo contexto de Spring).
 */
abstract class MaterialFlowSupport extends AbstractIntegrationTest {

    @TestConfiguration
    static class MemoryStorage {
        @Bean @Primary InMemoryObjectStorage memoryObjectStorage() { return new InMemoryObjectStorage(); }
    }

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;
    @Autowired InMemoryObjectStorage storage;
    @Autowired DataSource dataSource;

    TestFixtures.ProvisionedTenant t;
    TenantApi api;
    String admin;
    String teacher;
    String student;
    String outsider;
    String courseId;

    @BeforeEach
    void seedCourse() {
        t = fixtures.provision("mat");
        api = new TenantApi(mvc, t.host());
        admin = api.login(t.adminEmail(), t.adminPassword());
        courseId = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"MAT1\",\"fullName\":\"Material 1\"}"), "$.id");
        enrol(api.createUser(admin, "profe"), "teacher");
        enrol(api.createUser(admin, "alumna"), "student");
        api.createUser(admin, "visita");
        teacher = api.login("profe", "ClaveUser123");
        student = api.login("alumna", "ClaveUser123");
        outsider = api.login("visita", "ClaveUser123");
    }

    void enrol(String userId, String role) {
        assertThat(api.post(admin, "/api/tenant/courses/" + courseId + "/enrollments",
                "{\"userIds\":[\"%s\"],\"roleCode\":\"%s\"}".formatted(userId, role))).hasStatus(201);
    }

    MvcTestResult getMaterial(String token, boolean asStudent) {
        return api.get(token, "/api/tenant/courses/" + courseId + "/material" + (asStudent ? "?view=student" : ""));
    }

    List<Object> sectionTitles(String token) { return TenantApi.json(getMaterial(token, false), "$.sections[*].title"); }

    List<Object> sectionPositions(String token) { return TenantApi.json(getMaterial(token, false), "$.sections[*].position"); }

    List<Object> itemTitles(String token, String sectionId) {
        return TenantApi.json(getMaterial(token, false), "$.sections[?(@.id=='" + sectionId + "')].items[*].title");
    }

    String section(String title) {
        var r = api.post(teacher, "/api/tenant/courses/" + courseId + "/sections", "{\"title\":\"%s\"}".formatted(title));
        assertThat(r).hasStatus(201);
        return TenantApi.json(r, "$.id");
    }

    String link(String sectionId, String title, String url) {
        var r = api.post(teacher, "/api/tenant/sections/" + sectionId + "/items",
                "{\"kind\":\"LINK\",\"title\":\"%s\",\"url\":\"%s\"}".formatted(title, url));
        assertThat(r).hasStatus(201);
        return TenantApi.json(r, "$.id");
    }

    String youtube(String sectionId, String url) {
        var r = api.post(teacher, "/api/tenant/sections/" + sectionId + "/items", "{\"kind\":\"VIDEO\",\"url\":\"%s\"}".formatted(url));
        assertThat(r).hasStatus(201);
        return TenantApi.json(r, "$.id");
    }

    MvcTestResult requestTicket(String token, String filename, String contentType, long size) {
        return api.post(token, "/api/tenant/courses/" + courseId + "/material/uploads",
                "{\"filename\":\"%s\",\"contentType\":\"%s\",\"sizeBytes\":%d}".formatted(filename, contentType, size));
    }

    String ticket(String token, String filename, String contentType, long size) {
        var r = requestTicket(token, filename, contentType, size);
        assertThat(r).hasStatus(201);
        return TenantApi.json(r, "$.assetId");
    }

    MvcTestResult createFile(String token, String sectionId, String assetId, String title) {
        return api.post(token, "/api/tenant/sections/" + sectionId + "/items",
                "{\"kind\":\"FILE\",\"assetId\":\"%s\",\"title\":\"%s\"}".formatted(assetId, title));
    }

    /** Subida completa como la hace el navegador: ticket → PUT a S3 (en memoria) → crear el ítem (HEAD incluido). */
    String uploadFile(String sectionId, String filename, String contentType, byte[] bytes) {
        String assetId = ticket(teacher, filename, contentType, bytes.length);
        storage.put(key(assetId), contentType, bytes);
        var r = createFile(teacher, sectionId, assetId, filename.replaceAll("\\.[^.]+$", ""));
        assertThat(r).hasStatus(201);
        return TenantApi.json(r, "$.id");
    }

    String key(String assetId) { return "t/" + t.tenantId() + "/prv/" + Year.now() + "/" + assetId; }

    void publishSection(String sectionId) {
        assertThat(api.put(teacher, "/api/tenant/sections/" + sectionId + "/publication", "{\"status\":\"PUBLISHED\"}")).hasStatusOk();
    }

    void publishItem(String itemId) {
        assertThat(api.put(teacher, "/api/tenant/items/" + itemId + "/publication", "{\"status\":\"PUBLISHED\"}")).hasStatusOk();
    }

    /** SQL directo con el rol de la aplicación y el tenant fijado (respeta la RLS). */
    void tenantSql(Consumer<JdbcTemplate> work) {
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        new TransactionTemplate(new JdbcTransactionManager(dataSource)).executeWithoutResult(s -> {
            jdbc.queryForObject("SELECT set_config('app.tenant_id', ?, true)", String.class, t.tenantId().toString());
            work.accept(jdbc);
        });
    }

    /** Lleva al pasado la fecha programada (simula que llegó la hora sin esperar). */
    void backdate(String table, String id) {
        assertThat(Set.of("course_section", "course_item")).contains(table);
        tenantSql(jdbc -> assertThat(jdbc.update("UPDATE " + table + " SET publish_at = now() - interval '1 minute' WHERE id = ?::uuid", id)).isEqualTo(1));
    }

    void setQuota(Long fileBytesLimit, Long maxFileBytes) {
        tenantSql(jdbc -> jdbc.update("""
                INSERT INTO tenant_quota(tenant_id, file_bytes_limit, max_file_bytes) VALUES (?, ?, ?)
                ON CONFLICT (tenant_id) DO UPDATE SET file_bytes_limit = EXCLUDED.file_bytes_limit, max_file_bytes = EXCLUDED.max_file_bytes""",
                t.tenantId(), fileBytesLimit, maxFileBytes));
    }
}
```

`MaterialSectionsFlowTest.java`:

```java
package cloud.aulasvirtuales.lms.material.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Import;

@Import(MaterialFlowSupport.MemoryStorage.class)
class MaterialSectionsFlowTest extends MaterialFlowSupport {

    @Test
    void teacherCreatesRenamesMovesAndDeletesSections() {
        String a = section("Unidad 1");
        section("Unidad 2");
        String c = section("Unidad 3");
        assertThat(sectionTitles(teacher)).containsExactly("Unidad 1", "Unidad 2", "Unidad 3");
        assertThat(sectionPositions(teacher)).containsExactly(0, 1, 2);

        assertThat(api.patch(teacher, "/api/tenant/sections/" + a, "{\"title\":\"Bienvenida\"}"))
                .hasStatusOk().bodyJson().extractingPath("$.title").isEqualTo("Bienvenida");
        assertThat(api.patch(teacher, "/api/tenant/sections/" + a, "{\"title\":\"\"}")).hasStatus(422);
        assertThat(api.patch(teacher, "/api/tenant/sections/" + a, "{\"title\":\"   \"}")).hasStatus(422);

        assertThat(api.post(teacher, "/api/tenant/sections/" + c + "/move", "{\"position\":0}"))
                .hasStatusOk().bodyJson().extractingPath("$.position").isEqualTo(0);
        assertThat(sectionTitles(teacher)).containsExactly("Unidad 3", "Bienvenida", "Unidad 2");
        assertThat(api.post(teacher, "/api/tenant/sections/" + c + "/move", "{\"position\":99}")).hasStatusOk();
        assertThat(sectionTitles(teacher)).containsExactly("Bienvenida", "Unidad 2", "Unidad 3");

        assertThat(api.delete(teacher, "/api/tenant/sections/" + a)).hasStatus(204);
        assertThat(sectionPositions(teacher)).containsExactly(0, 1);
        assertThat(getMaterial(teacher, false)).hasStatusOk().bodyJson().extractingPath("$.canEdit").isEqualTo(true);
    }

    @Test
    void studentsCannotEditAndOnlySeePublishedContent() {
        section("Borrador");
        assertThat(api.post(student, "/api/tenant/courses/" + courseId + "/sections", "{\"title\":\"X\"}")).hasStatus(403);
        var r = getMaterial(student, false);
        assertThat(r).hasStatusOk().bodyJson().extractingPath("$.sections.length()").isEqualTo(0);
        assertThat(r).bodyJson().extractingPath("$.canEdit").isEqualTo(false);
        assertThat(getMaterial(teacher, true)).hasStatusOk().bodyJson().extractingPath("$.canEdit").isEqualTo(false);
    }

    @Test
    void outsidersAndOtherInstitutionsSeeNothing() {
        String s = section("Privada");
        assertThat(getMaterial(outsider, false)).hasStatus(403);
        TestFixtures.ProvisionedTenant other = fixtures.provision("mat2");
        TenantApi otherApi = new TenantApi(mvc, other.host());
        String otherAdmin = otherApi.login(other.adminEmail(), other.adminPassword());
        assertThat(otherApi.get(otherAdmin, "/api/tenant/courses/" + courseId + "/material")).hasStatus(404);
        assertThat(otherApi.patch(otherAdmin, "/api/tenant/sections/" + s, "{\"title\":\"Robada\"}")).hasStatus(404);
    }

    @Test
    void hiddenCoursesAreNotFoundForStudents() {
        section("Unidad");
        assertThat(api.patch(admin, "/api/tenant/courses/" + courseId, "{\"visible\":false}")).hasStatusOk();
        assertThat(getMaterial(student, false)).hasStatus(404);
        assertThat(getMaterial(teacher, false)).hasStatusOk();
    }

    @Test
    void concurrentMovesKeepPositionsDense() throws Exception {
        List<String> ids = List.of(section("A"), section("B"), section("C"), section("D"));
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            List<Future<Integer>> results = new ArrayList<>();
            for (int round = 0; round < 12; round++) {
                String id = ids.get(round % ids.size());
                int to = (round * 3) % ids.size();
                results.add(pool.submit(() -> api.post(teacher, "/api/tenant/sections/" + id + "/move",
                        "{\"position\":%d}".formatted(to)).getResponse().getStatus()));
            }
            for (Future<Integer> f : results) assertThat(f.get(30, TimeUnit.SECONDS)).isEqualTo(200);
        } finally {
            pool.shutdownNow();
        }
        assertThat(sectionPositions(teacher)).containsExactly(0, 1, 2, 3);
    }
}
```

- [ ] **Step 2: Ejecutarlo y ver que falla**

Run: `cd backend && ./mvnw -q test -Dtest=MaterialSectionsFlowTest`
Expected: FAIL — las peticiones a `/api/tenant/courses/{id}/sections` responden 404 (no hay controlador) y la primera aserción `hasStatus(201)` de `section(...)` falla.

- [ ] **Step 3: API pública del módulo**

`material/ItemKind.java`:

```java
package cloud.aulasvirtuales.lms.material;

/** Tipo de ítem de sección. PAGE se crea a partir de la fase 3; VIDEO es YouTube en la fase 1 y también Bunny en la fase 2. */
public enum ItemKind { PAGE, FILE, LINK, VIDEO }
```

`material/PublicationStatus.java`:

```java
package cloud.aulasvirtuales.lms.material;

/** Borrador (solo editores), publicado o programado (visible cuando llega {@code publish_at}). */
public enum PublicationStatus { DRAFT, PUBLISHED, SCHEDULED }
```

`material/ItemDeleted.java`:

```java
package cloud.aulasvirtuales.lms.material;

import java.util.UUID;

/** Se publica (en la misma transacción) al borrar un ítem, después de borrar su archivo o su vídeo. */
public record ItemDeleted(UUID courseId, UUID itemId, ItemKind kind) { }
```

`material/Materials.java`:

```java
package cloud.aulasvirtuales.lms.material;

import java.util.UUID;

/** Consultas del material para otros módulos. */
public interface Materials {
    /** ¿Puede el usuario actual editar el material del curso ({@code course:update} en su nodo)? */
    boolean canEdit(UUID courseId);
    /** ¿Puede el usuario actual ver el material publicado del curso? */
    boolean canView(UUID courseId);
}
```

- [ ] **Step 4: Dominio y repositorios**

`material/internal/Publication.java`:

```java
package cloud.aulasvirtuales.lms.material.internal;

import cloud.aulasvirtuales.lms.material.PublicationStatus;
import java.time.Instant;

/** Regla única de visibilidad: publicado, o programado cuya fecha ya llegó (aunque la tarea periódica aún no lo haya materializado). */
public final class Publication {
    private Publication() { }

    public static boolean live(PublicationStatus status, Instant publishAt, Instant now) {
        return status == PublicationStatus.PUBLISHED
                || (status == PublicationStatus.SCHEDULED && publishAt != null && !publishAt.isAfter(now));
    }
}
```

`material/internal/domain/CourseSection.java`:

```java
package cloud.aulasvirtuales.lms.material.internal.domain;

import cloud.aulasvirtuales.lms.material.PublicationStatus;
import cloud.aulasvirtuales.lms.material.internal.Publication;
import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.TenantId;

@Entity
@Table(name = "course_section")
public class CourseSection {
    @Id private UUID id;
    @TenantId @Column(name = "tenant_id", nullable = false) private UUID tenantId;
    @Column(name = "course_id", nullable = false) private UUID courseId;
    @Column(nullable = false) private String title;
    @Column(nullable = false) private String summary = "";
    @Column(nullable = false) private int position;
    @Enumerated(EnumType.STRING) @Column(nullable = false) private PublicationStatus status = PublicationStatus.DRAFT;
    @Column(name = "publish_at") private Instant publishAt;
    @Column(name = "created_at", nullable = false, updatable = false) private Instant createdAt = Instant.now();
    @Column(name = "updated_at", nullable = false) private Instant updatedAt = Instant.now();

    protected CourseSection() { }

    public CourseSection(UUID id, UUID courseId, String title, String summary, int position) {
        this.id = id;
        this.courseId = courseId;
        this.title = title;
        this.summary = summary == null ? "" : summary;
        this.position = position;
    }

    public UUID getId() { return id; }
    public UUID getCourseId() { return courseId; }
    public String getTitle() { return title; }
    public String getSummary() { return summary; }
    public int getPosition() { return position; }
    public PublicationStatus getStatus() { return status; }
    public Instant getPublishAt() { return publishAt; }

    public void setTitle(String title) { this.title = title; touch(); }
    public void setSummary(String summary) { this.summary = summary; touch(); }
    public void setPosition(int position) { this.position = position; }
    public void publish(Instant at) { status = PublicationStatus.PUBLISHED; publishAt = at; touch(); }
    public void schedule(Instant at) { status = PublicationStatus.SCHEDULED; publishAt = at; touch(); }
    public void unpublish() { status = PublicationStatus.DRAFT; publishAt = null; touch(); }
    public boolean liveAt(Instant now) { return Publication.live(status, publishAt, now); }
    private void touch() { updatedAt = Instant.now(); }
}
```

`material/internal/domain/CourseItem.java`:

```java
package cloud.aulasvirtuales.lms.material.internal.domain;

import cloud.aulasvirtuales.lms.material.ItemKind;
import cloud.aulasvirtuales.lms.material.PublicationStatus;
import cloud.aulasvirtuales.lms.material.internal.Publication;
import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.annotations.TenantId;
import org.hibernate.type.SqlTypes;

/** Ítem de sección con columnas tipadas por caso (CHECK course_item_kind_ck). Las columnas de PAGE se rellenan desde la fase 3. */
@Entity
@Table(name = "course_item")
public class CourseItem {
    @Id private UUID id;
    @TenantId @Column(name = "tenant_id", nullable = false) private UUID tenantId;
    @Column(name = "course_id", nullable = false) private UUID courseId;
    @Column(name = "section_id", nullable = false) private UUID sectionId;
    @Enumerated(EnumType.STRING) @Column(nullable = false) private ItemKind kind;
    @Column(nullable = false) private String title;
    @Column(nullable = false) private int position;
    @Enumerated(EnumType.STRING) @Column(nullable = false) private PublicationStatus status = PublicationStatus.DRAFT;
    @Column(name = "publish_at") private Instant publishAt;
    @Column(name = "publish_when_ready", nullable = false) private boolean publishWhenReady;
    @Column(name = "page_html") private String pageHtml;
    @JdbcTypeCode(SqlTypes.JSON) @Column(name = "page_doc", columnDefinition = "jsonb") private String pageDoc;
    @Column(name = "asset_id") private UUID assetId;
    @Column(name = "link_url") private String linkUrl;
    @Column(name = "video_id") private UUID videoId;
    @Column(name = "created_by") private UUID createdBy;
    @Column(name = "created_at", nullable = false, updatable = false) private Instant createdAt = Instant.now();
    @Column(name = "updated_at", nullable = false) private Instant updatedAt = Instant.now();

    protected CourseItem() { }

    private CourseItem(UUID id, UUID courseId, UUID sectionId, ItemKind kind, String title, int position, UUID createdBy) {
        this.id = id;
        this.courseId = courseId;
        this.sectionId = sectionId;
        this.kind = kind;
        this.title = title;
        this.position = position;
        this.createdBy = createdBy;
    }

    public static CourseItem file(UUID id, UUID courseId, UUID sectionId, String title, int position, UUID assetId, UUID createdBy) {
        CourseItem i = new CourseItem(id, courseId, sectionId, ItemKind.FILE, title, position, createdBy);
        i.assetId = assetId;
        return i;
    }

    public static CourseItem link(UUID id, UUID courseId, UUID sectionId, String title, int position, String url, UUID createdBy) {
        CourseItem i = new CourseItem(id, courseId, sectionId, ItemKind.LINK, title, position, createdBy);
        i.linkUrl = url;
        return i;
    }

    public static CourseItem video(UUID id, UUID courseId, UUID sectionId, String title, int position, UUID videoId, UUID createdBy) {
        CourseItem i = new CourseItem(id, courseId, sectionId, ItemKind.VIDEO, title, position, createdBy);
        i.videoId = videoId;
        return i;
    }

    public UUID getId() { return id; }
    public UUID getCourseId() { return courseId; }
    public UUID getSectionId() { return sectionId; }
    public ItemKind getKind() { return kind; }
    public String getTitle() { return title; }
    public int getPosition() { return position; }
    public PublicationStatus getStatus() { return status; }
    public Instant getPublishAt() { return publishAt; }
    public boolean isPublishWhenReady() { return publishWhenReady; }
    public String getPageHtml() { return pageHtml; }
    public String getPageDoc() { return pageDoc; }
    public UUID getAssetId() { return assetId; }
    public String getLinkUrl() { return linkUrl; }
    public UUID getVideoId() { return videoId; }

    public void setTitle(String title) { this.title = title; touch(); }
    public void setLinkUrl(String url) { this.linkUrl = url; touch(); }
    public void setPosition(int position) { this.position = position; }
    public void moveTo(UUID sectionId) { this.sectionId = sectionId; touch(); }
    public void publish(Instant at) { status = PublicationStatus.PUBLISHED; publishAt = at; touch(); }
    public void schedule(Instant at) { status = PublicationStatus.SCHEDULED; publishAt = at; touch(); }
    public void unpublish() { status = PublicationStatus.DRAFT; publishAt = null; touch(); }
    public boolean liveAt(Instant now) { return Publication.live(status, publishAt, now); }
    private void touch() { updatedAt = Instant.now(); }
}
```

`material/internal/repo/CourseSectionRepository.java`:

```java
package cloud.aulasvirtuales.lms.material.internal.repo;

import cloud.aulasvirtuales.lms.material.PublicationStatus;
import cloud.aulasvirtuales.lms.material.internal.domain.CourseSection;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface CourseSectionRepository extends JpaRepository<CourseSection, UUID> {
    List<CourseSection> findByCourseIdOrderByPositionAsc(UUID courseId);
    long countByCourseId(UUID courseId);
    List<CourseSection> findByStatusAndPublishAtLessThanEqual(PublicationStatus status, Instant now);
}
```

`material/internal/repo/CourseItemRepository.java`:

```java
package cloud.aulasvirtuales.lms.material.internal.repo;

import cloud.aulasvirtuales.lms.material.PublicationStatus;
import cloud.aulasvirtuales.lms.material.internal.domain.CourseItem;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface CourseItemRepository extends JpaRepository<CourseItem, UUID> {
    List<CourseItem> findByCourseIdOrderByPositionAsc(UUID courseId);
    List<CourseItem> findBySectionIdOrderByPositionAsc(UUID sectionId);
    long countBySectionId(UUID sectionId);
    boolean existsByAssetId(UUID assetId);
    List<CourseItem> findByStatusAndPublishAtLessThanEqual(PublicationStatus status, Instant now);
}
```

- [ ] **Step 5: Permisos, vistas y servicio**

`material/internal/MaterialAccess.java`:

```java
package cloud.aulasvirtuales.lms.material.internal;

import cloud.aulasvirtuales.lms.access.Capabilities;
import cloud.aulasvirtuales.lms.access.Permissions;
import cloud.aulasvirtuales.lms.catalog.CourseView;
import cloud.aulasvirtuales.lms.catalog.Courses;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Autorización por curso (spec §8): editar = {@code course:update} en el nodo del curso; ver = editar, o {@code course:view}
 * en el nodo con el curso no oculto para el usuario. Un curso oculto responde 404 a quien no puede verlo, como el catálogo.
 */
@Component
public class MaterialAccess {

    private final Courses courses;
    private final Permissions permissions;

    public MaterialAccess(Courses courses, Permissions permissions) {
        this.courses = courses;
        this.permissions = permissions;
    }

    public CourseView requireEdit(UUID courseId) {
        CourseView c = courses.require(courseId);
        if (!canEdit(c)) throw new DomainException(ErrorCode.FORBIDDEN);
        return c;
    }

    public CourseView requireView(UUID courseId) {
        CourseView c = courses.require(courseId);
        if (canEdit(c)) return c;
        UUID me = userId();
        if (courses.isHiddenFor(courseId, me)) throw new DomainException(ErrorCode.NOT_FOUND);
        if (!permissions.has(me, Capabilities.COURSE_VIEW, c.nodeId())) throw new DomainException(ErrorCode.FORBIDDEN);
        return c;
    }

    public boolean canEdit(CourseView c) {
        return permissions.has(userId(), Capabilities.COURSE_UPDATE, c.nodeId());
    }

    public boolean canEdit(UUID courseId) {
        return courses.find(courseId).map(this::canEdit).orElse(false);
    }

    public boolean canView(UUID courseId) {
        try {
            requireView(courseId);
            return true;
        } catch (DomainException e) {
            return false;
        }
    }

    private static UUID userId() { return AuthenticatedPrincipal.current().userId(); }
}
```

`material/internal/MaterialViews.java`:

```java
package cloud.aulasvirtuales.lms.material.internal;

import cloud.aulasvirtuales.lms.material.ItemKind;
import cloud.aulasvirtuales.lms.material.PublicationStatus;
import cloud.aulasvirtuales.lms.material.internal.domain.CourseItem;
import cloud.aulasvirtuales.lms.material.internal.domain.CourseSection;
import cloud.aulasvirtuales.lms.media.MediaProvider;
import cloud.aulasvirtuales.lms.media.VideoStatus;
import cloud.aulasvirtuales.lms.media.VideoView;
import cloud.aulasvirtuales.lms.media.Videos;
import cloud.aulasvirtuales.lms.storage.AssetView;
import cloud.aulasvirtuales.lms.storage.Assets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** Vistas JSON del material (la API las devuelve tal cual). Agrupa las consultas de archivos y vídeos para no hacer N+1. */
@Component
public class MaterialViews {

    public record FileInfo(UUID assetId, String filename, String contentType, long sizeBytes) { }
    public record LinkInfo(String url) { }
    public record VideoInfo(UUID videoId, MediaProvider provider, String externalId, VideoStatus status, Integer durationSeconds,
                            String thumbnailUrl, String embedUrl) { }
    public record ItemView(UUID id, UUID sectionId, ItemKind kind, String title, int position, PublicationStatus status, Instant publishAt,
                           boolean visibleToStudents, FileInfo file, LinkInfo link, VideoInfo video) { }
    public record SectionView(UUID id, String title, String summary, int position, PublicationStatus status, Instant publishAt,
                              boolean visibleToStudents, List<ItemView> items) { }
    public record CourseMaterialView(UUID courseId, boolean canEdit, List<SectionView> sections) { }

    private final Assets assets;
    private final Videos videos;

    public MaterialViews(Assets assets, Videos videos) {
        this.assets = assets;
        this.videos = videos;
    }

    /** Curso completo; con {@code studentView} solo queda lo que un estudiante ve en {@code now}. */
    public CourseMaterialView course(UUID courseId, boolean canEdit, List<CourseSection> sections, List<CourseItem> items,
                                     boolean studentView, Instant now) {
        Refs refs = refs(items);
        Map<UUID, List<CourseItem>> bySection = new HashMap<>();
        for (CourseItem i : items) bySection.computeIfAbsent(i.getSectionId(), k -> new ArrayList<>()).add(i);
        List<SectionView> out = new ArrayList<>();
        for (CourseSection s : sections) {
            boolean sectionLive = s.liveAt(now);
            if (studentView && !sectionLive) continue;
            List<ItemView> views = new ArrayList<>();
            for (CourseItem i : bySection.getOrDefault(s.getId(), List.of())) {
                boolean live = sectionLive && i.liveAt(now);
                if (studentView && !live) continue;
                views.add(item(i, live, refs));
            }
            out.add(new SectionView(s.getId(), s.getTitle(), s.getSummary(), s.getPosition(), s.getStatus(), s.getPublishAt(), sectionLive, views));
        }
        return new CourseMaterialView(courseId, canEdit && !studentView, out);
    }

    public SectionView section(CourseSection s, List<CourseItem> items, Instant now) {
        Refs refs = refs(items);
        boolean live = s.liveAt(now);
        return new SectionView(s.getId(), s.getTitle(), s.getSummary(), s.getPosition(), s.getStatus(), s.getPublishAt(), live,
                items.stream().map(i -> item(i, live && i.liveAt(now), refs)).toList());
    }

    public ItemView item(CourseItem i, CourseSection s, Instant now) {
        return item(i, s.liveAt(now) && i.liveAt(now), refs(List.of(i)));
    }

    private record Refs(Map<UUID, AssetView> assets, Map<UUID, VideoView> videos) { }

    private Refs refs(List<CourseItem> items) {
        List<UUID> assetIds = items.stream().map(CourseItem::getAssetId).filter(Objects::nonNull).toList();
        List<UUID> videoIds = items.stream().map(CourseItem::getVideoId).filter(Objects::nonNull).toList();
        return new Refs(assets.findAll(assetIds), videos.findAll(videoIds));
    }

    private static ItemView item(CourseItem i, boolean visible, Refs refs) {
        FileInfo file = null;
        LinkInfo link = null;
        VideoInfo video = null;
        switch (i.getKind()) {
            case FILE -> {
                AssetView a = refs.assets().get(i.getAssetId());
                if (a != null) file = new FileInfo(a.id(), a.originalFilename(), a.contentType(), a.sizeBytes());
            }
            case LINK -> link = new LinkInfo(i.getLinkUrl());
            case VIDEO -> {
                VideoView v = refs.videos().get(i.getVideoId());
                if (v != null) video = new VideoInfo(v.id(), v.provider(), v.externalId(), v.status(), v.durationSeconds(), v.thumbnailUrl(), v.embedUrl());
            }
            case PAGE -> { }
        }
        return new ItemView(i.getId(), i.getSectionId(), i.getKind(), i.getTitle(), i.getPosition(), i.getStatus(), i.getPublishAt(),
                visible, file, link, video);
    }
}
```

`material/internal/MaterialService.java`:

```java
package cloud.aulasvirtuales.lms.material.internal;

import cloud.aulasvirtuales.lms.catalog.CourseView;
import cloud.aulasvirtuales.lms.material.ItemDeleted;
import cloud.aulasvirtuales.lms.material.Materials;
import cloud.aulasvirtuales.lms.material.internal.MaterialViews.CourseMaterialView;
import cloud.aulasvirtuales.lms.material.internal.MaterialViews.SectionView;
import cloud.aulasvirtuales.lms.material.internal.domain.CourseItem;
import cloud.aulasvirtuales.lms.material.internal.domain.CourseSection;
import cloud.aulasvirtuales.lms.material.internal.repo.CourseItemRepository;
import cloud.aulasvirtuales.lms.material.internal.repo.CourseSectionRepository;
import cloud.aulasvirtuales.lms.media.Videos;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import cloud.aulasvirtuales.lms.storage.Assets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Secciones e ítems del material de un curso. Toda operación que cambia posiciones toma antes un bloqueo asesor por curso:
 * así dos reordenaciones simultáneas se serializan y las posiciones quedan densas (0..n-1) sin chocar con el UNIQUE diferido.
 */
@Service
@Transactional
public class MaterialService implements Materials {

    static final int MAX_TITLE = 255;

    final CourseSectionRepository sections;
    final CourseItemRepository items;
    final MaterialAccess access;
    final MaterialViews views;
    final Assets assets;
    final Videos videos;
    final ApplicationEventPublisher events;
    final JdbcTemplate jdbc;
    final TransactionTemplate tx;

    public MaterialService(CourseSectionRepository sections, CourseItemRepository items, MaterialAccess access, MaterialViews views,
                           Assets assets, Videos videos, ApplicationEventPublisher events, JdbcTemplate jdbc,
                           PlatformTransactionManager txManager) {
        this.sections = sections;
        this.items = items;
        this.access = access;
        this.views = views;
        this.assets = assets;
        this.videos = videos;
        this.events = events;
        this.jdbc = jdbc;
        this.tx = new TransactionTemplate(txManager);
    }

    // ------------------------------------------------------------------ API del módulo

    @Override
    @Transactional(readOnly = true)
    public boolean canEdit(UUID courseId) { return access.canEdit(courseId); }

    @Override
    @Transactional(readOnly = true)
    public boolean canView(UUID courseId) { return access.canView(courseId); }

    // ------------------------------------------------------------------ lectura

    /** Editores: todo (salvo que pidan la vista de estudiante). Resto: solo secciones e ítems vivos. */
    @Transactional(readOnly = true)
    public CourseMaterialView material(UUID courseId, boolean studentView) {
        CourseView c = access.requireView(courseId);
        boolean editor = access.canEdit(c);
        return views.course(courseId, editor, sections.findByCourseIdOrderByPositionAsc(courseId),
                items.findByCourseIdOrderByPositionAsc(courseId), studentView || !editor, Instant.now());
    }

    // ------------------------------------------------------------------ secciones

    public SectionView createSection(UUID courseId, String title, String summary) {
        access.requireEdit(courseId);
        lockCourse(courseId);
        int position = (int) sections.countByCourseId(courseId);
        CourseSection s = sections.save(new CourseSection(UUID.randomUUID(), courseId, requireTitle(title), summary, position));
        return views.section(s, List.of(), Instant.now());
    }

    public SectionView updateSection(UUID sectionId, String title, String summary) {
        CourseSection s = editableSection(sectionId);
        if (title != null) s.setTitle(requireTitle(title));
        if (summary != null) s.setSummary(summary);
        return views.section(s, items.findBySectionIdOrderByPositionAsc(sectionId), Instant.now());
    }

    public void deleteSection(UUID sectionId) {
        CourseSection s = editableSection(sectionId);
        lockCourse(s.getCourseId());
        for (CourseItem i : items.findBySectionIdOrderByPositionAsc(sectionId)) removeItem(i);
        sections.delete(s);
        sections.flush();
        applySectionPositions(sections.findByCourseIdOrderByPositionAsc(s.getCourseId()));
    }

    public SectionView moveSection(UUID sectionId, int position) {
        CourseSection s = editableSection(sectionId);
        lockCourse(s.getCourseId());
        List<CourseSection> list = new ArrayList<>(sections.findByCourseIdOrderByPositionAsc(s.getCourseId()));
        list.removeIf(x -> x.getId().equals(sectionId));
        list.add(Math.clamp(position, 0, list.size()), s);
        applySectionPositions(list);
        return views.section(s, items.findBySectionIdOrderByPositionAsc(sectionId), Instant.now());
    }

    // ------------------------------------------------------------------ ayudantes (los usan también las tareas siguientes)

    CourseSection section(UUID sectionId) {
        return sections.findById(sectionId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
    }

    CourseSection editableSection(UUID sectionId) {
        CourseSection s = section(sectionId);
        access.requireEdit(s.getCourseId());
        return s;
    }

    /** Borra el ítem y, después, su archivo (objeto de S3 tras el commit) o su vídeo. */
    void removeItem(CourseItem i) {
        items.delete(i);
        items.flush();
        if (i.getAssetId() != null) assets.delete(i.getAssetId());
        if (i.getVideoId() != null) videos.delete(i.getVideoId());
        events.publishEvent(new ItemDeleted(i.getCourseId(), i.getId(), i.getKind()));
    }

    void lockCourse(UUID courseId) {
        jdbc.query("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))", (ResultSetExtractor<Void>) rs -> null, "material:" + courseId);
    }

    static void applySectionPositions(List<CourseSection> ordered) {
        for (int i = 0; i < ordered.size(); i++) if (ordered.get(i).getPosition() != i) ordered.get(i).setPosition(i);
    }

    static void applyItemPositions(List<CourseItem> ordered) {
        for (int i = 0; i < ordered.size(); i++) if (ordered.get(i).getPosition() != i) ordered.get(i).setPosition(i);
    }

    int nextItemPosition(UUID sectionId) { return (int) items.countBySectionId(sectionId); }

    static String requireTitle(String title) {
        if (title == null || title.isBlank()) throw new DomainException(ErrorCode.VALIDATION);
        return truncate(title.strip());
    }

    static boolean blank(String s) { return s == null || s.isBlank(); }

    static String truncate(String s) { return s.length() > MAX_TITLE ? s.substring(0, MAX_TITLE) : s; }

    static UUID userId() { return AuthenticatedPrincipal.current().userId(); }
}
```

- [ ] **Step 6: Peticiones y controlador**

`material/internal/web/MaterialRequests.java` (todas las peticiones del módulo; las tareas 9, 10, 12 y 13 las usan):

```java
package cloud.aulasvirtuales.lms.material.internal.web;

import cloud.aulasvirtuales.lms.material.ItemKind;
import cloud.aulasvirtuales.lms.material.PublicationStatus;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.UUID;

public final class MaterialRequests {
    private MaterialRequests() { }

    public record CreateSection(@NotBlank(message = "{validation.required}") @Size(max = 255) String title, @Size(max = 5000) String summary) { }

    public record PatchSection(@Size(min = 1, max = 255) String title, @Size(max = 5000) String summary) { }

    public record MoveSection(@NotNull @Min(0) Integer position) { }

    /** LINK y VIDEO (YouTube) usan {@code url}; FILE usa {@code assetId} (de un ticket de subida); PAGE llega en la fase 3. */
    public record CreateItem(@NotNull ItemKind kind, @Size(max = 255) String title, @Size(max = 2048) String url, UUID assetId) { }

    public record PatchItem(@Size(min = 1, max = 255) String title, @Size(max = 2048) String url) { }

    public record MoveItem(@NotNull UUID sectionId, @NotNull @Min(0) Integer position) { }

    /** {@code publishAt} solo para SCHEDULED (futuro); se ignora en los demás estados. */
    public record SetPublication(@NotNull PublicationStatus status, Instant publishAt) { }

    public record RequestUpload(@NotBlank(message = "{validation.required}") @Size(max = 255) String filename,
                                @NotBlank(message = "{validation.required}") @Size(max = 255) String contentType,
                                @Min(1) long sizeBytes) { }
}
```

`material/internal/web/MaterialController.java`:

```java
package cloud.aulasvirtuales.lms.material.internal.web;

import cloud.aulasvirtuales.lms.material.internal.MaterialService;
import cloud.aulasvirtuales.lms.material.internal.MaterialViews.CourseMaterialView;
import cloud.aulasvirtuales.lms.material.internal.MaterialViews.SectionView;
import cloud.aulasvirtuales.lms.material.internal.web.MaterialRequests.CreateSection;
import cloud.aulasvirtuales.lms.material.internal.web.MaterialRequests.MoveSection;
import cloud.aulasvirtuales.lms.material.internal.web.MaterialRequests.PatchSection;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

/** Material del curso. La autorización depende del nodo del curso: la comprueba el servicio (MaterialAccess). */
@RestController
@RequestMapping("/api/tenant")
public class MaterialController {

    private final MaterialService material;

    public MaterialController(MaterialService material) {
        this.material = material;
    }

    /** {@code view=student}: el editor ve exactamente lo que vería un estudiante («Ver como estudiante»). */
    @GetMapping("/courses/{courseId}/material")
    public CourseMaterialView material(@PathVariable UUID courseId, @RequestParam(required = false) String view) {
        return material.material(courseId, "student".equals(view));
    }

    @PostMapping("/courses/{courseId}/sections")
    @ResponseStatus(HttpStatus.CREATED)
    public SectionView createSection(@PathVariable UUID courseId, @Valid @RequestBody CreateSection b) {
        return material.createSection(courseId, b.title(), b.summary());
    }

    @PatchMapping("/sections/{sectionId}")
    public SectionView patchSection(@PathVariable UUID sectionId, @Valid @RequestBody PatchSection b) {
        return material.updateSection(sectionId, b.title(), b.summary());
    }

    @DeleteMapping("/sections/{sectionId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteSection(@PathVariable UUID sectionId) {
        material.deleteSection(sectionId);
    }

    @PostMapping("/sections/{sectionId}/move")
    public SectionView moveSection(@PathVariable UUID sectionId, @Valid @RequestBody MoveSection b) {
        return material.moveSection(sectionId, b.position());
    }
}
```

- [ ] **Step 7: Ejecutar y ver que pasa**

Run: `cd backend && ./mvnw -q test -Dtest='MaterialSectionsFlowTest,ModularityTest'`
Expected: PASS (5 + 1 tests).

- [ ] **Step 8: Commit**

```bash
git add backend/src/main/java/cloud/aulasvirtuales/lms/material \
  backend/src/test/java/cloud/aulasvirtuales/lms/material/internal/MaterialFlowSupport.java \
  backend/src/test/java/cloud/aulasvirtuales/lms/material/internal/MaterialSectionsFlowTest.java
git commit -m "feat(backend): módulo material con secciones, permisos por curso y reordenación serializada

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 9: Ítems de enlace y de YouTube (crear, renombrar, mover entre secciones, borrar)

**Files:**
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/material/internal/LinkPolicy.java`
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/material/internal/MaterialService.java` (bloque nuevo «ítems» antes de «ayudantes»; ayudante `editableItem`)
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/material/internal/web/MaterialController.java` (cuatro endpoints nuevos)
- Create: `backend/src/test/java/cloud/aulasvirtuales/lms/material/internal/{LinkPolicyTest,MaterialItemsFlowTest}.java`

**Interfaces:**
- Consumes: `Videos.parseYouTube/youTubeTitle/createYouTube/delete` (Tasks 5-6); `MaterialService.editableSection/section/removeItem/lockCourse/applyItemPositions/nextItemPosition/blank/truncate/userId` (Task 8); `MaterialRequests.CreateItem/PatchItem/MoveItem` (Task 8); `ErrorCode.LINK_INVALID`.
- Produces: `LinkPolicy.require(String url) → URI` (solo http/https, con host, sin credenciales, ≤ 2048); `MaterialService.createLink(UUID sectionId, String title, String url)`, `createYouTube(UUID sectionId, String title, String url)` (sin transacción mientras pide el título), `updateItem(UUID itemId, String title, String url)`, `deleteItem(UUID itemId)`, `moveItem(UUID itemId, UUID targetSectionId, int position)`, ayudante `editableItem(UUID)`; REST `POST /api/tenant/sections/{sectionId}/items` (LINK, VIDEO; FILE y PAGE → 422 en esta tarea), `PATCH|DELETE /api/tenant/items/{itemId}`, `POST /api/tenant/items/{itemId}/move`.

- [ ] **Step 1: Escribir los tests que fallan**

`LinkPolicyTest.java`:

```java
package cloud.aulasvirtuales.lms.material.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.util.List;
import org.junit.jupiter.api.Test;

class LinkPolicyTest {

    @Test
    void acceptsHttpAndHttpsWithAHost() {
        assertThat(LinkPolicy.require(" https://example.org/libro?x=1#p2 ").toString()).isEqualTo("https://example.org/libro?x=1#p2");
        assertThat(LinkPolicy.require("http://intranet.local/aula").getHost()).isEqualTo("intranet.local");
    }

    @Test
    void rejectsScriptsDataCredentialsAndOversizedLinks() {
        for (String bad : List.of("javascript:alert(1)", "data:text/html,hola", "ftp://example.org", "mailto:a@b.c",
                "https://user:pw@example.org", "https://", "/relativo", "", "https://example.org/" + "a".repeat(2100))) {
            assertThatThrownBy(() -> LinkPolicy.require(bad)).as(bad)
                    .satisfies(e -> assertThat(((DomainException) e).code()).isEqualTo(ErrorCode.LINK_INVALID));
        }
        assertThatThrownBy(() -> LinkPolicy.require(null)).isInstanceOf(DomainException.class);
    }
}
```

`MaterialItemsFlowTest.java`:

```java
package cloud.aulasvirtuales.lms.material.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.media.Videos;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;

@Import(MaterialFlowSupport.MemoryStorage.class)
class MaterialItemsFlowTest extends MaterialFlowSupport {

    @Autowired Videos videos;

    String items(String sectionId) { return "/api/tenant/sections/" + sectionId + "/items"; }

    @Test
    void linksDefaultToTheirHostAndRejectDangerousSchemes() {
        String s = section("Unidad 1");
        var r = api.post(teacher, items(s), "{\"kind\":\"LINK\",\"url\":\"https://example.org/libro?x=1\"}");
        assertThat(r).hasStatus(201).bodyJson().extractingPath("$.title").isEqualTo("example.org");
        assertThat(r).bodyJson().extractingPath("$.link.url").isEqualTo("https://example.org/libro?x=1");
        assertThat(r).bodyJson().extractingPath("$.status").isEqualTo("DRAFT");
        assertThat(r).bodyJson().extractingPath("$.visibleToStudents").isEqualTo(false);
        for (String bad : List.of("javascript:alert(1)", "data:text/html,hola", "ftp://example.org", "https://user:pw@example.org")) {
            assertThat(api.post(teacher, items(s), "{\"kind\":\"LINK\",\"url\":\"%s\"}".formatted(bad)))
                    .hasStatus(422).bodyJson().extractingPath("$.code").isEqualTo("LINK_INVALID");
        }
    }

    @Test
    void youTubeLinksBecomeNoCookieVideos() {
        String s = section("Vídeos");
        var r = api.post(teacher, items(s), "{\"kind\":\"VIDEO\",\"url\":\"https://youtu.be/dQw4w9WgXcQ\"}");
        assertThat(r).hasStatus(201).bodyJson().extractingPath("$.kind").isEqualTo("VIDEO");
        assertThat(r).bodyJson().extractingPath("$.title").isEqualTo("Vídeo de YouTube");
        assertThat(r).bodyJson().extractingPath("$.video.provider").isEqualTo("YOUTUBE");
        assertThat(r).bodyJson().extractingPath("$.video.embedUrl").isEqualTo("https://www.youtube-nocookie.com/embed/dQw4w9WgXcQ");
        assertThat(r).bodyJson().extractingPath("$.video.thumbnailUrl").isEqualTo("https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg");
        assertThat(api.post(teacher, items(s), "{\"kind\":\"VIDEO\",\"title\":\"Clase grabada\",\"url\":\"https://www.youtube.com/watch?v=dQw4w9WgXcQ\"}"))
                .hasStatus(201).bodyJson().extractingPath("$.title").isEqualTo("Clase grabada");
        assertThat(api.post(teacher, items(s), "{\"kind\":\"VIDEO\",\"url\":\"https://vimeo.com/1\"}"))
                .hasStatus(422).bodyJson().extractingPath("$.code").isEqualTo("LINK_INVALID");
        assertThat(api.post(teacher, items(s), "{\"kind\":\"PAGE\",\"title\":\"Página\"}")).hasStatus(422);
    }

    @Test
    void itemsCanBeRenamedMovedAcrossSectionsAndDeleted() {
        String a = section("A");
        String b = section("B");
        String l1 = link(a, "Uno", "https://example.org/1");
        String l2 = link(a, "Dos", "https://example.org/2");
        link(b, "Tres", "https://example.org/3");
        String v = youtube(b, "https://youtu.be/dQw4w9WgXcQ");

        assertThat(api.patch(teacher, "/api/tenant/items/" + l1, "{\"title\":\"Primero\"}"))
                .hasStatusOk().bodyJson().extractingPath("$.title").isEqualTo("Primero");
        assertThat(api.patch(teacher, "/api/tenant/items/" + l1, "{\"url\":\"https://example.org/nuevo\"}"))
                .hasStatusOk().bodyJson().extractingPath("$.link.url").isEqualTo("https://example.org/nuevo");
        assertThat(api.patch(teacher, "/api/tenant/items/" + v, "{\"url\":\"https://example.org\"}")).hasStatus(422);

        assertThat(api.post(teacher, "/api/tenant/items/" + l2 + "/move", "{\"sectionId\":\"%s\",\"position\":0}".formatted(b)))
                .hasStatusOk().bodyJson().extractingPath("$.sectionId").isEqualTo(b);
        assertThat(itemTitles(teacher, a)).containsExactly("Primero");
        assertThat(itemTitles(teacher, b)).containsExactly("Dos", "Tres", "Vídeo de YouTube");
        assertThat((List<Object>) TenantApi.json(getMaterial(teacher, false), "$.sections[?(@.id=='" + b + "')].items[*].position"))
                .containsExactly(0, 1, 2);

        List<Object> videoIds = TenantApi.json(getMaterial(teacher, false), "$.sections[*].items[?(@.id=='" + v + "')].video.videoId");
        UUID videoId = UUID.fromString((String) videoIds.get(0));
        assertThat(api.delete(teacher, "/api/tenant/items/" + v)).hasStatus(204);
        assertThat(TenantContext.runAs(t.tenantId(), () -> videos.find(videoId))).isEmpty();
        assertThat(itemTitles(teacher, b)).containsExactly("Dos", "Tres");
    }

    @Test
    void onlyEditorsManageItemsAndSectionsOfOtherCoursesAreOffLimits() {
        String s = section("A");
        String l = link(s, "Uno", "https://example.org/1");
        assertThat(api.post(student, items(s), "{\"kind\":\"LINK\",\"url\":\"https://example.org\"}")).hasStatus(403);
        assertThat(api.delete(student, "/api/tenant/items/" + l)).hasStatus(403);
        String otherCourse = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"OTRO\",\"fullName\":\"Otro\"}"), "$.id");
        String foreignSection = TenantApi.json(api.post(admin, "/api/tenant/courses/" + otherCourse + "/sections", "{\"title\":\"Ajena\"}"), "$.id");
        assertThat(api.post(admin, "/api/tenant/items/" + l + "/move", "{\"sectionId\":\"%s\",\"position\":0}".formatted(foreignSection)))
                .hasStatus(404);
    }
}
```

- [ ] **Step 2: Ejecutarlos y ver que fallan**

Run: `cd backend && ./mvnw -q test -Dtest='LinkPolicyTest,MaterialItemsFlowTest'`
Expected: FAIL de compilación — `cannot find symbol: class LinkPolicy`.

- [ ] **Step 3: Implementación mínima**

`material/internal/LinkPolicy.java`:

```java
package cloud.aulasvirtuales.lms.material.internal;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;

/** Enlaces externos: solo http(s) con host, sin credenciales y ≤ 2048 caracteres (nada de javascript:, data:, etc.). */
final class LinkPolicy {
    static final int MAX_LENGTH = 2048;

    private LinkPolicy() { }

    static URI require(String raw) {
        if (raw == null) throw invalid("");
        String s = raw.strip();
        if (s.isEmpty() || s.length() > MAX_LENGTH) throw invalid(s);
        URI u;
        try {
            u = new URI(s);
        } catch (URISyntaxException e) {
            throw invalid(s);
        }
        String scheme = u.getScheme() == null ? "" : u.getScheme().toLowerCase(Locale.ROOT);
        if (!(scheme.equals("http") || scheme.equals("https")) || u.getHost() == null || u.getRawUserInfo() != null) throw invalid(s);
        return u;
    }

    private static DomainException invalid(String raw) {
        return new DomainException(ErrorCode.LINK_INVALID, raw.length() > 80 ? raw.substring(0, 80) + "…" : raw);
    }
}
```

`MaterialService.java`: añade los imports `cloud.aulasvirtuales.lms.material.ItemKind`, `cloud.aulasvirtuales.lms.material.internal.MaterialViews.ItemView`, `cloud.aulasvirtuales.lms.media.VideoView`, `cloud.aulasvirtuales.lms.media.YouTubeLink`, `java.net.URI`, `org.springframework.transaction.annotation.Propagation`, y este bloque antes de «ayudantes»:

```java
    // ------------------------------------------------------------------ ítems

    /** Enlace externo en borrador; el título por defecto es el host. */
    public ItemView createLink(UUID sectionId, String title, String url) {
        URI uri = LinkPolicy.require(url);
        CourseSection s = editableSection(sectionId);
        lockCourse(s.getCourseId());
        String name = blank(title) ? uri.getHost() : title.strip();
        CourseItem i = items.save(CourseItem.link(UUID.randomUUID(), s.getCourseId(), s.getId(), truncate(name),
                nextItemPosition(s.getId()), uri.toString(), userId()));
        return views.item(i, s, Instant.now());
    }

    /** Vídeo de YouTube en borrador. El título por defecto se pide por oEmbed fuera de toda transacción (≤ 3 s). */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public ItemView createYouTube(UUID sectionId, String title, String url) {
        YouTubeLink link = videos.parseYouTube(url);
        tx.executeWithoutResult(st -> editableSection(sectionId));          // permisos antes de salir a la red
        String name = blank(title) ? videos.youTubeTitle(link) : title.strip();
        UUID me = userId();
        return tx.execute(st -> {
            CourseSection s = editableSection(sectionId);
            lockCourse(s.getCourseId());
            VideoView v = videos.createYouTube(link, name, me);
            CourseItem i = items.save(CourseItem.video(UUID.randomUUID(), s.getCourseId(), s.getId(), truncate(name),
                    nextItemPosition(s.getId()), v.id(), me));
            return views.item(i, s, Instant.now());
        });
    }

    /** Renombrar (cualquier tipo) o cambiar la URL (solo LINK). */
    public ItemView updateItem(UUID itemId, String title, String url) {
        CourseItem i = editableItem(itemId);
        if (title != null) i.setTitle(requireTitle(title));
        if (url != null) {
            if (i.getKind() != ItemKind.LINK) throw new DomainException(ErrorCode.VALIDATION);
            i.setLinkUrl(LinkPolicy.require(url).toString());
        }
        return views.item(i, section(i.getSectionId()), Instant.now());
    }

    public void deleteItem(UUID itemId) {
        CourseItem i = editableItem(itemId);
        lockCourse(i.getCourseId());
        UUID sectionId = i.getSectionId();
        removeItem(i);
        applyItemPositions(items.findBySectionIdOrderByPositionAsc(sectionId));
    }

    /** Mueve el ítem a {@code position} de una sección del mismo curso (también la propia); renumera origen y destino. */
    public ItemView moveItem(UUID itemId, UUID targetSectionId, int position) {
        CourseItem i = editableItem(itemId);
        CourseSection target = sections.findById(targetSectionId).filter(x -> x.getCourseId().equals(i.getCourseId()))
                .orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        lockCourse(i.getCourseId());
        UUID from = i.getSectionId();
        if (!from.equals(targetSectionId)) {
            List<CourseItem> rest = new ArrayList<>(items.findBySectionIdOrderByPositionAsc(from));
            rest.removeIf(x -> x.getId().equals(itemId));
            applyItemPositions(rest);
        }
        List<CourseItem> dest = new ArrayList<>(items.findBySectionIdOrderByPositionAsc(targetSectionId));
        dest.removeIf(x -> x.getId().equals(itemId));
        i.moveTo(targetSectionId);
        dest.add(Math.clamp(position, 0, dest.size()), i);
        applyItemPositions(dest);
        return views.item(i, target, Instant.now());
    }
```

y, en «ayudantes»:

```java
    CourseItem editableItem(UUID itemId) {
        CourseItem i = items.findById(itemId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        access.requireEdit(i.getCourseId());
        return i;
    }
```

`MaterialController.java`: imports `cloud.aulasvirtuales.lms.material.internal.MaterialViews.ItemView`, `cloud.aulasvirtuales.lms.material.internal.web.MaterialRequests.CreateItem`, `…MoveItem`, `…PatchItem`, `cloud.aulasvirtuales.lms.shared.error.DomainException`, `cloud.aulasvirtuales.lms.shared.error.ErrorCode`, y los endpoints:

```java
    @PostMapping("/sections/{sectionId}/items")
    @ResponseStatus(HttpStatus.CREATED)
    public ItemView createItem(@PathVariable UUID sectionId, @Valid @RequestBody CreateItem b) {
        return switch (b.kind()) {
            case LINK -> material.createLink(sectionId, b.title(), b.url());
            case VIDEO -> material.createYouTube(sectionId, b.title(), b.url());
            case FILE, PAGE -> throw new DomainException(ErrorCode.VALIDATION);     // FILE: Task 13; PAGE: fase 3
        };
    }

    @PatchMapping("/items/{itemId}")
    public ItemView patchItem(@PathVariable UUID itemId, @Valid @RequestBody PatchItem b) {
        return material.updateItem(itemId, b.title(), b.url());
    }

    @DeleteMapping("/items/{itemId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteItem(@PathVariable UUID itemId) {
        material.deleteItem(itemId);
    }

    @PostMapping("/items/{itemId}/move")
    public ItemView moveItem(@PathVariable UUID itemId, @Valid @RequestBody MoveItem b) {
        return material.moveItem(itemId, b.sectionId(), b.position());
    }
```

- [ ] **Step 4: Ejecutar y ver que pasa**

Run: `cd backend && ./mvnw -q test -Dtest='LinkPolicyTest,MaterialItemsFlowTest,MaterialSectionsFlowTest'`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add backend/src/main/java/cloud/aulasvirtuales/lms/material \
  backend/src/test/java/cloud/aulasvirtuales/lms/material/internal/LinkPolicyTest.java \
  backend/src/test/java/cloud/aulasvirtuales/lms/material/internal/MaterialItemsFlowTest.java
git commit -m "feat(backend): ítems de enlace y de YouTube con renombrado, movimiento entre secciones y borrado

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 10: Publicación, programación y vista del estudiante

**Files:**
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/material/ItemPublished.java`
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/material/internal/MaterialService.java` (bloque nuevo «publicación» antes de «ayudantes»)
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/material/internal/web/MaterialController.java` (dos endpoints)
- Create: `backend/src/test/java/cloud/aulasvirtuales/lms/material/internal/MaterialPublicationFlowTest.java`

**Interfaces:**
- Consumes: `CourseSection/CourseItem.publish/schedule/unpublish/liveAt`, `Publication.live` (Task 8); `MaterialRequests.SetPublication`; `MaterialFlowSupport.backdate/publishSection/publishItem`.
- Produces: `record ItemPublished(UUID courseId, UUID sectionId, UUID itemId)` (al pasar un ítem a PUBLISHED, manual o por la tarea); `MaterialService.setSectionPublication(UUID, PublicationStatus, Instant)`, `setItemPublication(UUID, PublicationStatus, Instant)`; REST `PUT /api/tenant/sections/{sectionId}/publication`, `PUT /api/tenant/items/{itemId}/publication` con `{status, publishAt?}` (SCHEDULED exige fecha futura, si no 422).

- [ ] **Step 1: Escribir el test que falla**

```java
package cloud.aulasvirtuales.lms.material.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.material.ItemPublished;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;

@Import(MaterialFlowSupport.MemoryStorage.class)
@RecordApplicationEvents
class MaterialPublicationFlowTest extends MaterialFlowSupport {

    @Autowired ApplicationEvents events;

    List<Object> studentItems() { return TenantApi.json(getMaterial(student, false), "$.sections[*].items[*].title"); }

    @Test
    void publishedItemInDraftSectionStaysHidden() {
        String s = section("Unidad 1");
        String visible = link(s, "Visible", "https://example.org/1");
        link(s, "Borrador", "https://example.org/2");
        publishItem(visible);
        assertThat(getMaterial(student, false)).bodyJson().extractingPath("$.sections.length()").isEqualTo(0);
        assertThat(TenantApi.json(getMaterial(teacher, false), "$.sections[0].items[0].visibleToStudents").toString()).isEqualTo("false");

        publishSection(s);
        assertThat(studentItems()).containsExactly("Visible");
        assertThat(getMaterial(teacher, true)).bodyJson().extractingPath("$.sections[0].items.length()").isEqualTo(1);
        assertThat(events.stream(ItemPublished.class).count()).isEqualTo(1);

        assertThat(api.put(teacher, "/api/tenant/items/" + visible + "/publication", "{\"status\":\"DRAFT\"}"))
                .hasStatusOk().bodyJson().extractingPath("$.publishAt").isNull();
        assertThat(studentItems()).isEmpty();
    }

    @Test
    void scheduledContentIsVisibleAsSoonAsItsDateArrives() {
        String s = section("Semana 2");
        String l = link(s, "Lectura", "https://example.org/lectura");
        String inOneHour = Instant.now().plus(1, ChronoUnit.HOURS).toString();
        assertThat(api.put(teacher, "/api/tenant/sections/" + s + "/publication", "{\"status\":\"SCHEDULED\",\"publishAt\":\"%s\"}".formatted(inOneHour)))
                .hasStatusOk().bodyJson().extractingPath("$.status").isEqualTo("SCHEDULED");
        assertThat(api.put(teacher, "/api/tenant/items/" + l + "/publication", "{\"status\":\"SCHEDULED\",\"publishAt\":\"%s\"}".formatted(inOneHour)))
                .hasStatusOk();
        assertThat(studentItems()).isEmpty();

        backdate("course_section", s);
        backdate("course_item", l);
        assertThat(studentItems()).containsExactly("Lectura");                         // sin esperar a la tarea periódica
        assertThat(getMaterial(teacher, false)).bodyJson().extractingPath("$.sections[0].status").isEqualTo("SCHEDULED");
        assertThat(getMaterial(teacher, false)).bodyJson().extractingPath("$.sections[0].visibleToStudents").isEqualTo(true);
    }

    @Test
    void schedulingRequiresAFutureDateAndOnlyEditorsPublish() {
        String s = section("Unidad");
        assertThat(api.put(teacher, "/api/tenant/sections/" + s + "/publication", "{\"status\":\"SCHEDULED\"}")).hasStatus(422);
        assertThat(api.put(teacher, "/api/tenant/sections/" + s + "/publication",
                "{\"status\":\"SCHEDULED\",\"publishAt\":\"2020-01-01T00:00:00Z\"}")).hasStatus(422);
        assertThat(api.put(student, "/api/tenant/sections/" + s + "/publication", "{\"status\":\"PUBLISHED\"}")).hasStatus(403);
        assertThat(api.put(teacher, "/api/tenant/sections/" + s + "/publication", "{\"status\":\"PUBLISHED\"}"))
                .hasStatusOk().bodyJson().extractingPath("$.publishAt").isNotNull();
    }
}
```

- [ ] **Step 2: Ejecutarlo y ver que falla**

Run: `cd backend && ./mvnw -q test -Dtest=MaterialPublicationFlowTest`
Expected: FAIL de compilación — `cannot find symbol: class ItemPublished`.

- [ ] **Step 3: Implementación mínima**

`material/ItemPublished.java`:

```java
package cloud.aulasvirtuales.lms.material;

import java.util.UUID;

/** Un ítem pasó a publicado (a mano o por la tarea de programados). Lo consumirán notificaciones y progreso. */
public record ItemPublished(UUID courseId, UUID sectionId, UUID itemId) { }
```

`MaterialService.java`: imports `cloud.aulasvirtuales.lms.material.ItemPublished`, `cloud.aulasvirtuales.lms.material.PublicationStatus`, y el bloque:

```java
    // ------------------------------------------------------------------ publicación

    public SectionView setSectionPublication(UUID sectionId, PublicationStatus status, Instant publishAt) {
        CourseSection s = editableSection(sectionId);
        Instant now = Instant.now();
        switch (status) {
            case DRAFT -> s.unpublish();
            case PUBLISHED -> { if (s.getStatus() != PublicationStatus.PUBLISHED) s.publish(now); }
            case SCHEDULED -> s.schedule(future(publishAt, now));
        }
        return views.section(s, items.findBySectionIdOrderByPositionAsc(sectionId), now);
    }

    public ItemView setItemPublication(UUID itemId, PublicationStatus status, Instant publishAt) {
        CourseItem i = editableItem(itemId);
        Instant now = Instant.now();
        switch (status) {
            case DRAFT -> i.unpublish();
            case PUBLISHED -> {
                if (i.getStatus() != PublicationStatus.PUBLISHED) {
                    i.publish(now);
                    events.publishEvent(new ItemPublished(i.getCourseId(), i.getSectionId(), i.getId()));
                }
            }
            case SCHEDULED -> i.schedule(future(publishAt, now));
        }
        return views.item(i, section(i.getSectionId()), now);
    }

    private static Instant future(Instant at, Instant now) {
        if (at == null || !at.isAfter(now)) throw new DomainException(ErrorCode.VALIDATION);
        return at;
    }
```

`MaterialController.java` (import `…MaterialRequests.SetPublication`):

```java
    @PutMapping("/sections/{sectionId}/publication")
    public SectionView sectionPublication(@PathVariable UUID sectionId, @Valid @RequestBody SetPublication b) {
        return material.setSectionPublication(sectionId, b.status(), b.publishAt());
    }

    @PutMapping("/items/{itemId}/publication")
    public ItemView itemPublication(@PathVariable UUID itemId, @Valid @RequestBody SetPublication b) {
        return material.setItemPublication(itemId, b.status(), b.publishAt());
    }
```

- [ ] **Step 4: Ejecutar y ver que pasa**

Run: `cd backend && ./mvnw -q test -Dtest='MaterialPublicationFlowTest,MaterialItemsFlowTest,MaterialSectionsFlowTest'`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add backend/src/main/java/cloud/aulasvirtuales/lms/material \
  backend/src/test/java/cloud/aulasvirtuales/lms/material/internal/MaterialPublicationFlowTest.java
git commit -m "feat(backend): borrador, publicado y programado con vista de estudiante

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 11: Tarea periódica que materializa lo programado

**Files:**
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/material/internal/{MaterialJobs,MaterialScheduler}.java`
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/material/internal/MaterialService.java` (método `publishDue` en «publicación»)
- Modify: `backend/src/main/resources/application.yml` (bloque `app`, tras `backup`)
- Create: `backend/src/test/java/cloud/aulasvirtuales/lms/material/internal/MaterialSchedulerTest.java`

**Interfaces:**
- Consumes: `TenantLookup.activeTenantIds()`, `TenantContext.runAs`; `CourseSectionRepository/CourseItemRepository.findByStatusAndPublishAtLessThanEqual` (Task 8); `ItemPublished` (Task 10).
- Produces: `MaterialService.publishDue(Instant now) → int`; `MaterialJobs.publishDue() → int` (`@Transactional`, bloqueo asesor por institución); `MaterialScheduler` (`@Scheduled(fixedDelayString = "${app.material.publish-delay:PT1M}")`); propiedad `app.material.publish-delay`.

- [ ] **Step 1: Escribir el test que falla**

```java
package cloud.aulasvirtuales.lms.material.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.material.ItemPublished;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;

@Import(MaterialFlowSupport.MemoryStorage.class)
@RecordApplicationEvents
class MaterialSchedulerTest extends MaterialFlowSupport {

    @Autowired MaterialJobs jobs;
    @Autowired ApplicationEvents events;

    @Test
    void dueContentIsMaterializedOnceAndAnnounced() {
        String s = section("Semana 3");
        String l = link(s, "Guía", "https://example.org/guia");
        String later = link(s, "Más tarde", "https://example.org/despues");
        String soon = Instant.now().plus(1, ChronoUnit.HOURS).toString();
        api.put(teacher, "/api/tenant/sections/" + s + "/publication", "{\"status\":\"SCHEDULED\",\"publishAt\":\"%s\"}".formatted(soon));
        api.put(teacher, "/api/tenant/items/" + l + "/publication", "{\"status\":\"SCHEDULED\",\"publishAt\":\"%s\"}".formatted(soon));
        api.put(teacher, "/api/tenant/items/" + later + "/publication", "{\"status\":\"SCHEDULED\",\"publishAt\":\"%s\"}".formatted(soon));
        backdate("course_section", s);
        backdate("course_item", l);

        assertThat(TenantContext.runAs(t.tenantId(), () -> jobs.publishDue())).isEqualTo(2);
        assertThat(getMaterial(teacher, false)).bodyJson().extractingPath("$.sections[0].status").isEqualTo("PUBLISHED");
        assertThat(getMaterial(teacher, false)).bodyJson().extractingPath("$.sections[0].items[0].status").isEqualTo("PUBLISHED");
        assertThat(getMaterial(teacher, false)).bodyJson().extractingPath("$.sections[0].items[1].status").isEqualTo("SCHEDULED");
        assertThat(events.stream(ItemPublished.class).count()).isEqualTo(1);

        assertThat(TenantContext.runAs(t.tenantId(), () -> jobs.publishDue())).isZero();
        assertThat(TenantContext.runAs(fixtures.provision("mat3").tenantId(), () -> jobs.publishDue())).isZero();
    }
}
```

- [ ] **Step 2: Ejecutarlo y ver que falla**

Run: `cd backend && ./mvnw -q test -Dtest=MaterialSchedulerTest`
Expected: FAIL de compilación — `cannot find symbol: class MaterialJobs`.

- [ ] **Step 3: Implementación mínima**

`MaterialService.java`, al final del bloque «publicación»:

```java
    /** Materializa lo programado cuya fecha llegó (la lectura ya lo trata como publicado). Devuelve cuántas filas cambió. */
    public int publishDue(Instant now) {
        int changed = 0;
        for (CourseSection s : sections.findByStatusAndPublishAtLessThanEqual(PublicationStatus.SCHEDULED, now)) {
            s.publish(s.getPublishAt());
            changed++;
        }
        for (CourseItem i : items.findByStatusAndPublishAtLessThanEqual(PublicationStatus.SCHEDULED, now)) {
            i.publish(i.getPublishAt());
            events.publishEvent(new ItemPublished(i.getCourseId(), i.getSectionId(), i.getId()));
            changed++;
        }
        return changed;
    }
```

`material/internal/MaterialJobs.java`:

```java
package cloud.aulasvirtuales.lms.material.internal;

import java.time.Instant;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Cuerpo transaccional de la tarea periódica. El bloqueo asesor de transacción evita que dos instancias materialicen a la vez
 * la misma institución (la que no lo obtiene simplemente la omite), como EnrollmentJobs.
 */
@Component
public class MaterialJobs {
    private final MaterialService material;
    private final JdbcTemplate jdbc;

    MaterialJobs(MaterialService material, JdbcTemplate jdbc) {
        this.material = material;
        this.jdbc = jdbc;
    }

    @Transactional
    public int publishDue() {
        Boolean locked = jdbc.queryForObject(
                "SELECT pg_try_advisory_xact_lock(hashtextextended('material-publish:' || coalesce(current_setting('app.tenant_id', true), ''), 0))",
                Boolean.class);
        if (!Boolean.TRUE.equals(locked)) return 0;
        return material.publishDue(Instant.now());
    }
}
```

`material/internal/MaterialScheduler.java`:

```java
package cloud.aulasvirtuales.lms.material.internal;

import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.tenancy.TenantLookup;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Publica lo programado cuya fecha llegó, institución por institución (apagado con app.scheduling.enabled=false). */
@Component
@ConditionalOnProperty(name = "app.scheduling.enabled", havingValue = "true", matchIfMissing = true)
class MaterialScheduler {
    private static final Logger log = LoggerFactory.getLogger(MaterialScheduler.class);

    private final TenantLookup tenants;
    private final MaterialJobs jobs;

    MaterialScheduler(TenantLookup tenants, MaterialJobs jobs) {
        this.tenants = tenants;
        this.jobs = jobs;
    }

    @Scheduled(fixedDelayString = "${app.material.publish-delay:PT1M}", initialDelayString = "${app.material.publish-initial-delay:PT1M}")
    void run() {
        for (UUID tenantId : tenants.activeTenantIds()) {
            try {
                TenantContext.runAs(tenantId, () -> jobs.publishDue());
            } catch (RuntimeException e) {
                log.warn("Publicación programada fallida para el tenant {}: {}", tenantId, e.toString());
            }
        }
    }
}
```

`application.yml`, dentro de `app:` tras `backup:`:

```yaml
  material:
    # Cada cuánto se materializa lo programado (la lectura ya lo muestra en cuanto llega su fecha).
    publish-delay: ${MATERIAL_PUBLISH_DELAY:PT1M}
```

- [ ] **Step 4: Ejecutar y ver que pasa**

Run: `cd backend && ./mvnw -q test -Dtest='MaterialSchedulerTest,MaterialPublicationFlowTest,ModularityTest'`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add backend/src/main/java/cloud/aulasvirtuales/lms/material backend/src/main/resources/application.yml \
  backend/src/test/java/cloud/aulasvirtuales/lms/material/internal/MaterialSchedulerTest.java
git commit -m "feat(backend): tarea periódica que publica el material programado con bloqueo por institución

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 12: Cuota de archivos y ticket de subida

**Files:**
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/material/QuotaView.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/material/internal/QuotaService.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/material/internal/domain/TenantQuota.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/material/internal/repo/TenantQuotaRepository.java`
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/material/Materials.java` (método `quota()`)
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/material/internal/MaterialService.java` (campo y constructor; bloque «archivos»; `quota()`)
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/material/internal/web/MaterialController.java` (dos endpoints)
- Create: `backend/src/test/java/cloud/aulasvirtuales/lms/material/internal/MaterialQuotaFlowTest.java`

**Interfaces:**
- Consumes: `Assets.readyBytes(AssetPurpose.COURSE_MATERIAL)`, `Assets.requestUpload` (Tasks 3-4); `PlatformSettings.snapshot()`, `SettingKeys.MATERIAL_DEFAULT_*` (Task 7); `ErrorCode.QUOTA_EXCEEDED/UPLOAD_TOO_LARGE` + `DomainException.withProperty` (Task 2); `MaterialFlowSupport.setQuota/requestTicket` (Task 8).
- Produces:
  - `record QuotaView(long fileBytesUsed, long fileBytesLimit, long maxFileBytes)` (la fase 2 añade al final `videoBytesUsed, videoBytesLimit, maxVideoBytes`).
  - `Materials.quota() → QuotaView` (institución actual).
  - `TenantQuota` (`@Id tenantId`, `Long videoBytesLimit, fileBytesLimit, maxVideoBytes, maxFileBytes`, `setFileLimits(Long, Long)`).
  - `QuotaService`: `BUILTIN_FILE_BYTES_LIMIT = 5_368_709_120L`, `BUILTIN_MAX_FILE_BYTES = 209_715_200L`, `record Defaults(long fileBytesLimit, long maxFileBytes)`, `Defaults defaults()`, `QuotaView current()`, `Optional<TenantQuota> override()`, `void checkFileUpload(long sizeBytes)`, `void checkAfterUpload()`.
  - `MaterialService.requestFileUpload(UUID courseId, String filename, String contentType, long sizeBytes) → UploadTicket`, `courseQuota(UUID courseId) → QuotaView`.
  - REST `POST /api/tenant/courses/{courseId}/material/uploads` (201 `UploadTicket`), `GET /api/tenant/courses/{courseId}/material/quota`.

- [ ] **Step 1: Escribir el test que falla**

```java
package cloud.aulasvirtuales.lms.material.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

@Import(MaterialFlowSupport.MemoryStorage.class)
class MaterialQuotaFlowTest extends MaterialFlowSupport {

    static final String PDF = "application/pdf";

    @Autowired PlatformSettings settings;
    @Autowired DataSource rawDataSource;

    UUID root() {
        return JdbcClient.create(rawDataSource).sql("select id from platform_user where lower(email) = 'root@aulasvirtuales.cloud'").query(UUID.class).single();
    }

    @AfterEach
    void clearDefaults() {
        for (String k : SettingKeys.MATERIAL_DEFAULTS) settings.clear(root(), k);
    }

    String quota() { return "/api/tenant/courses/" + courseId + "/material/quota"; }

    @Test
    void quotaShowsFactoryDefaultsAndIsOnlyForEditors() {
        var r = api.get(teacher, quota());
        assertThat(r).hasStatusOk().bodyJson().extractingPath("$.fileBytesUsed").isEqualTo(0);
        assertThat(r).bodyJson().extractingPath("$.fileBytesLimit").isEqualTo(5_368_709_120L);
        assertThat(r).bodyJson().extractingPath("$.maxFileBytes").isEqualTo(209_715_200);
        assertThat(api.get(student, quota())).hasStatus(403);
    }

    @Test
    void ticketsAreSignedForPrivateMaterial() {
        var r = requestTicket(teacher, "guia.pdf", PDF, 4);
        assertThat(r).hasStatus(201).bodyJson().extractingPath("$.uploadUrl").asString().startsWith("memory://put/t/" + t.tenantId() + "/prv/");
        assertThat(requestTicket(student, "guia.pdf", PDF, 4)).hasStatus(403);
        assertThat(requestTicket(teacher, "clase.mp4", "video/mp4", 4)).hasStatus(422).bodyJson().extractingPath("$.code").isEqualTo("ASSET_INVALID");
    }

    @Test
    void tooLargeFilesAreRejectedBeforeUploading() {
        var r = requestTicket(teacher, "enorme.pdf", PDF, 209_715_201L);
        assertThat(r).hasStatus(422).bodyJson().extractingPath("$.code").isEqualTo("UPLOAD_TOO_LARGE");
        assertThat(r).bodyJson().extractingPath("$.maxBytes").isEqualTo(209_715_200);
    }

    @Test
    void institutionQuotaWinsOverDefaultsAndReportsWhatIsLeft() {
        setQuota(1_000L, null);
        var r = requestTicket(teacher, "grande.pdf", PDF, 2_000);
        assertThat(r).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("QUOTA_EXCEEDED");
        assertThat(r).bodyJson().extractingPath("$.availableBytes").isEqualTo(1000);
        assertThat(r).bodyJson().extractingPath("$.limitBytes").isEqualTo(1000);
        assertThat(api.get(teacher, quota())).bodyJson().extractingPath("$.fileBytesLimit").isEqualTo(1000);
        assertThat(requestTicket(teacher, "chico.pdf", PDF, 900)).hasStatus(201);
    }

    @Test
    void platformDefaultsApplyWhenTheInstitutionHasNoOverride() {
        settings.update(root(), Map.of(SettingKeys.MATERIAL_DEFAULT_MAX_FILE_BYTES, "1000"));
        assertThat(requestTicket(teacher, "a.pdf", PDF, 1_001)).hasStatus(422);
        assertThat(api.get(teacher, quota())).bodyJson().extractingPath("$.maxFileBytes").isEqualTo(1000);
        setQuota(null, 5_000L);
        assertThat(requestTicket(teacher, "a.pdf", PDF, 1_001)).hasStatus(201);
    }
}
```

- [ ] **Step 2: Ejecutarlo y ver que falla**

Run: `cd backend && ./mvnw -q test -Dtest=MaterialQuotaFlowTest`
Expected: FAIL — `GET …/material/quota` y `POST …/material/uploads` responden 404 (`hasStatusOk` falla).

- [ ] **Step 3: Implementación mínima**

`material/QuotaView.java`:

```java
package cloud.aulasvirtuales.lms.material;

/** Uso y límites efectivos de archivos de la institución (bytes). La fase 2 añade al final los campos de vídeo. */
public record QuotaView(long fileBytesUsed, long fileBytesLimit, long maxFileBytes) { }
```

`Materials.java`, nuevo método:

```java
    /** Cuota efectiva y uso de archivos de la institución actual. */
    QuotaView quota();
```

`material/internal/domain/TenantQuota.java`:

```java
package cloud.aulasvirtuales.lms.material.internal.domain;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;

/** Cuotas propias de una institución; NULL = valor por defecto de plataforma. La RLS de tenant_quota la aísla. */
@Entity
@Table(name = "tenant_quota")
public class TenantQuota {
    @Id @Column(name = "tenant_id") private UUID tenantId;
    @Column(name = "video_bytes_limit") private Long videoBytesLimit;
    @Column(name = "file_bytes_limit") private Long fileBytesLimit;
    @Column(name = "max_video_bytes") private Long maxVideoBytes;
    @Column(name = "max_file_bytes") private Long maxFileBytes;
    @Column(name = "updated_at", nullable = false) private Instant updatedAt = Instant.now();

    protected TenantQuota() { }

    public TenantQuota(UUID tenantId) { this.tenantId = tenantId; }

    public UUID getTenantId() { return tenantId; }
    public Long getVideoBytesLimit() { return videoBytesLimit; }
    public Long getFileBytesLimit() { return fileBytesLimit; }
    public Long getMaxVideoBytes() { return maxVideoBytes; }
    public Long getMaxFileBytes() { return maxFileBytes; }

    public void setFileLimits(Long fileBytesLimit, Long maxFileBytes) {
        this.fileBytesLimit = fileBytesLimit;
        this.maxFileBytes = maxFileBytes;
        this.updatedAt = Instant.now();
    }
}
```

`material/internal/repo/TenantQuotaRepository.java`:

```java
package cloud.aulasvirtuales.lms.material.internal.repo;

import cloud.aulasvirtuales.lms.material.internal.domain.TenantQuota;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface TenantQuotaRepository extends JpaRepository<TenantQuota, UUID> { }
```

`material/internal/QuotaService.java`:

```java
package cloud.aulasvirtuales.lms.material.internal;

import cloud.aulasvirtuales.lms.material.QuotaView;
import cloud.aulasvirtuales.lms.material.internal.domain.TenantQuota;
import cloud.aulasvirtuales.lms.material.internal.repo.TenantQuotaRepository;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.storage.AssetPurpose;
import cloud.aulasvirtuales.lms.storage.Assets;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Cuota de archivos (spec §7). Límite efectivo = tenant_quota > ajuste de plataforma > valor de fábrica. Uso = bytes READY de
 * COURSE_MATERIAL. Se comprueba al pedir el ticket (uso + tamaño declarado) y otra vez al completar (uso real, con el archivo ya
 * READY): así dos subidas en paralelo aceptadas con el mismo uso no pueden superar juntas el límite.
 */
@Service
@Transactional(readOnly = true)
public class QuotaService {

    public static final long BUILTIN_FILE_BYTES_LIMIT = 5_368_709_120L;   // 5 GiB por institución
    public static final long BUILTIN_MAX_FILE_BYTES = 209_715_200L;       // 200 MiB por archivo

    public record Defaults(long fileBytesLimit, long maxFileBytes) { }

    private final TenantQuotaRepository quotas;
    private final Assets assets;
    private final PlatformSettings settings;

    public QuotaService(TenantQuotaRepository quotas, Assets assets, PlatformSettings settings) {
        this.quotas = quotas;
        this.assets = assets;
        this.settings = settings;
    }

    public Defaults defaults() {
        Map<String, String> v = settings.snapshot().values();
        return new Defaults(positive(v.get(SettingKeys.MATERIAL_DEFAULT_FILE_BYTES_LIMIT), BUILTIN_FILE_BYTES_LIMIT),
                positive(v.get(SettingKeys.MATERIAL_DEFAULT_MAX_FILE_BYTES), BUILTIN_MAX_FILE_BYTES));
    }

    public Optional<TenantQuota> override() {
        return quotas.findById(TenantContext.require());
    }

    public QuotaView current() {
        Defaults d = defaults();
        Optional<TenantQuota> o = override();
        long limit = o.map(TenantQuota::getFileBytesLimit).orElse(null) instanceof Long l ? l : d.fileBytesLimit();
        long max = o.map(TenantQuota::getMaxFileBytes).orElse(null) instanceof Long m ? m : d.maxFileBytes();
        return new QuotaView(assets.readyBytes(AssetPurpose.COURSE_MATERIAL), limit, max);
    }

    public void checkFileUpload(long sizeBytes) {
        QuotaView q = current();
        if (sizeBytes > q.maxFileBytes()) {
            throw new DomainException(ErrorCode.UPLOAD_TOO_LARGE, q.maxFileBytes()).withProperty("maxBytes", q.maxFileBytes());
        }
        if (q.fileBytesUsed() + sizeBytes > q.fileBytesLimit()) throw exceeded(q);
    }

    /** Tras completar la subida (el archivo ya cuenta como READY). */
    public void checkAfterUpload() {
        QuotaView q = current();
        if (q.fileBytesUsed() > q.fileBytesLimit()) throw exceeded(q);
    }

    static DomainException exceeded(QuotaView q) {
        long available = Math.max(0, q.fileBytesLimit() - q.fileBytesUsed());
        return new DomainException(ErrorCode.QUOTA_EXCEEDED, available)
                .withProperty("availableBytes", available).withProperty("limitBytes", q.fileBytesLimit());
    }

    private static long positive(String raw, long fallback) {
        if (raw == null || raw.isBlank()) return fallback;
        try {
            long n = Long.parseLong(raw.trim());
            return n > 0 ? n : fallback;
        } catch (NumberFormatException e) {
            return fallback;
        }
    }
}
```

`MaterialService.java`: añade el campo `final QuotaService quotas;` y reemplaza el constructor:

```java
    public MaterialService(CourseSectionRepository sections, CourseItemRepository items, MaterialAccess access, MaterialViews views,
                           Assets assets, Videos videos, QuotaService quotas, ApplicationEventPublisher events, JdbcTemplate jdbc,
                           PlatformTransactionManager txManager) {
        this.sections = sections;
        this.items = items;
        this.access = access;
        this.views = views;
        this.assets = assets;
        this.videos = videos;
        this.quotas = quotas;
        this.events = events;
        this.jdbc = jdbc;
        this.tx = new TransactionTemplate(txManager);
    }
```

imports `cloud.aulasvirtuales.lms.material.QuotaView`, `cloud.aulasvirtuales.lms.storage.AssetPurpose`, `cloud.aulasvirtuales.lms.storage.UploadRequest`, `cloud.aulasvirtuales.lms.storage.UploadTicket`; en «API del módulo»:

```java
    @Override
    @Transactional(readOnly = true)
    public QuotaView quota() { return quotas.current(); }
```

y el bloque «archivos» antes de «ayudantes»:

```java
    // ------------------------------------------------------------------ archivos (R2, subida directa del navegador)

    /** Comprueba permiso, tamaño máximo y cuota, y firma el PUT. Ningún byte pasa por aquí. */
    public UploadTicket requestFileUpload(UUID courseId, String filename, String contentType, long sizeBytes) {
        access.requireEdit(courseId);
        quotas.checkFileUpload(sizeBytes);
        return assets.requestUpload(new UploadRequest(filename, contentType, sizeBytes, UploadRequest.Visibility.PRIVATE,
                AssetPurpose.COURSE_MATERIAL), userId());
    }

    @Transactional(readOnly = true)
    public QuotaView courseQuota(UUID courseId) {
        access.requireEdit(courseId);
        return quotas.current();
    }
```

`MaterialController.java` (imports `cloud.aulasvirtuales.lms.material.QuotaView`, `cloud.aulasvirtuales.lms.storage.UploadTicket`, `…MaterialRequests.RequestUpload`):

```java
    @PostMapping("/courses/{courseId}/material/uploads")
    @ResponseStatus(HttpStatus.CREATED)
    public UploadTicket requestUpload(@PathVariable UUID courseId, @Valid @RequestBody RequestUpload b) {
        return material.requestFileUpload(courseId, b.filename(), b.contentType(), b.sizeBytes());
    }

    @GetMapping("/courses/{courseId}/material/quota")
    public QuotaView quota(@PathVariable UUID courseId) {
        return material.courseQuota(courseId);
    }
```

- [ ] **Step 4: Ejecutar y ver que pasa**

Run: `cd backend && ./mvnw -q test -Dtest='MaterialQuotaFlowTest,MaterialSectionsFlowTest'`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add backend/src/main/java/cloud/aulasvirtuales/lms/material \
  backend/src/test/java/cloud/aulasvirtuales/lms/material/internal/MaterialQuotaFlowTest.java
git commit -m "feat(backend): cuota de archivos por institución y ticket de subida directa a R2

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 13: Ítems de archivo — completar, descargar y borrar sin huérfanos

**Files:**
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/catalog/CourseDeleted.java`
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/catalog/internal/CatalogService.java` (l. 174-180, `deleteCourse`)
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/material/internal/MaterialService.java` (bloque «archivos»: `createFile`, `fileUrl`, `onCourseDeleted`)
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/material/internal/web/MaterialController.java` (`createItem` case FILE; endpoint de descarga)
- Create: `backend/src/test/java/cloud/aulasvirtuales/lms/material/internal/MaterialFilesFlowTest.java`

**Interfaces:**
- Consumes: `Assets.find/complete/delete/downloadUrl` (Tasks 3-4), `AssetView.purpose()/ownerUserId()/originalFilename()`; `QuotaService.checkAfterUpload` (Task 12); `MaterialFlowSupport.ticket/createFile/uploadFile/key/setQuota/publishSection/publishItem`.
- Produces: `record CourseDeleted(UUID courseId)` (el catálogo lo publica antes de borrar, en la misma transacción); `MaterialService.createFile(UUID sectionId, String title, UUID assetId) → ItemView` (sin transacción durante el HEAD), `fileUrl(UUID itemId, boolean inline) → String`, `@EventListener onCourseDeleted(CourseDeleted)`; REST `POST /api/tenant/sections/{sectionId}/items {kind: FILE, assetId, title?}`, `GET /api/tenant/items/{itemId}/file?disposition=inline|attachment` → `{url}` con `Cache-Control: no-store`.

- [ ] **Step 1: Escribir el test que falla**

```java
package cloud.aulasvirtuales.lms.material.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.support.TenantApi;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Import;

@Import(MaterialFlowSupport.MemoryStorage.class)
class MaterialFilesFlowTest extends MaterialFlowSupport {

    static final String PDF = "application/pdf";
    static final byte[] FOUR = {1, 2, 3, 4};

    String file(String itemId, String disposition) { return "/api/tenant/items/" + itemId + "/file?disposition=" + disposition; }

    String assetOf(String itemId) {
        return ((java.util.List<Object>) TenantApi.json(getMaterial(teacher, false), "$.sections[*].items[?(@.id=='" + itemId + "')].file.assetId"))
                .get(0).toString();
    }

    @Test
    void teacherUploadsAFileAndStudentsDownloadItOncePublished() {
        String s = section("Lecturas");
        String item = uploadFile(s, "guia.pdf", PDF, FOUR);
        var view = getMaterial(teacher, false);
        assertThat(view).bodyJson().extractingPath("$.sections[0].items[0].kind").isEqualTo("FILE");
        assertThat(view).bodyJson().extractingPath("$.sections[0].items[0].title").isEqualTo("guia");
        assertThat(view).bodyJson().extractingPath("$.sections[0].items[0].file.sizeBytes").isEqualTo(4);
        assertThat(view).bodyJson().extractingPath("$.sections[0].items[0].file.contentType").isEqualTo(PDF);
        assertThat(api.get(teacher, "/api/tenant/courses/" + courseId + "/material/quota")).bodyJson().extractingPath("$.fileBytesUsed").isEqualTo(4);

        assertThat(api.get(student, file(item, "inline"))).hasStatus(404);
        publishSection(s);
        publishItem(item);
        String assetId = assetOf(item);
        var r = api.get(student, file(item, "inline"));
        assertThat(r).hasStatusOk();
        assertThat(r.getResponse().getHeader("Cache-Control")).contains("no-store");
        assertThat(r).bodyJson().extractingPath("$.url")
                .isEqualTo("memory://get/" + key(assetId) + "?disposition=" + URLEncoder.encode("inline; filename=\"guia.pdf\"", StandardCharsets.UTF_8));
        assertThat(api.get(student, file(item, "attachment"))).bodyJson().extractingPath("$.url").asString().contains("attachment");
        assertThat(api.get(outsider, file(item, "inline"))).hasStatus(403);
    }

    @Test
    void svgIsAlwaysDownloadedAsAttachment() {
        String s = section("Imágenes");
        String item = uploadFile(s, "dibujo.svg", "image/svg+xml", FOUR);
        assertThat(api.get(teacher, file(item, "inline"))).hasStatusOk().bodyJson().extractingPath("$.url").asString()
                .contains("attachment").doesNotContain("inline");
    }

    @Test
    void studentCannotDownloadHiddenFiles() {
        String s = section("Borrador");
        String item = uploadFile(s, "guia.pdf", PDF, FOUR);
        publishItem(item);                                   // ítem publicado, sección en borrador
        assertThat(api.get(student, file(item, "attachment"))).hasStatus(404);
        String linkItem = link(s, "Enlace", "https://example.org");
        assertThat(api.get(teacher, file(linkItem, "attachment"))).hasStatus(404);
    }

    @Test
    void quotaIsRecheckedWhenTheUploadCompletes() {
        setQuota(10L, null);
        String s = section("Cuota");
        String a = ticket(teacher, "a.pdf", PDF, 6);         // 0 + 6 ≤ 10
        String b = ticket(teacher, "b.pdf", PDF, 6);         // 0 + 6 ≤ 10 (a aún no está READY)
        storage.put(key(a), PDF, new byte[6]);
        storage.put(key(b), PDF, new byte[6]);
        assertThat(createFile(teacher, s, a, "A")).hasStatus(201);
        var r = createFile(teacher, s, b, "B");
        assertThat(r).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("QUOTA_EXCEEDED");
        assertThat(r).bodyJson().extractingPath("$.availableBytes").isEqualTo(4);
        assertThat(storage.exists(key(b))).isFalse();
        assertThat(api.get(teacher, "/api/tenant/courses/" + courseId + "/material/quota")).bodyJson().extractingPath("$.fileBytesUsed").isEqualTo(6);
    }

    @Test
    void sizeMismatchesAndForeignAssetsAreRejected() {
        String s = section("Archivos");
        String declared4 = ticket(teacher, "a.pdf", PDF, 4);
        storage.put(key(declared4), PDF, new byte[3]);
        assertThat(createFile(teacher, s, declared4, "A")).hasStatus(422).bodyJson().extractingPath("$.code").isEqualTo("ASSET_INVALID");
        assertThat(storage.exists(key(declared4))).isFalse();

        String adminAsset = ticket(admin, "b.pdf", PDF, 4);
        storage.put(key(adminAsset), PDF, FOUR);
        assertThat(createFile(teacher, s, adminAsset, "B")).hasStatus(403);
        assertThat(createFile(admin, s, adminAsset, "B")).hasStatus(201);
        assertThat(createFile(admin, s, adminAsset, "Otra vez")).hasStatus(409);
    }

    @Test
    void deletingTheItemOrTheCourseRemovesTheObjects() {
        String s = section("Borrar");
        String one = uploadFile(s, "uno.pdf", PDF, FOUR);
        String two = uploadFile(s, "dos.pdf", PDF, FOUR);
        String keyOne = key(assetOf(one));
        String keyTwo = key(assetOf(two));
        assertThat(api.delete(teacher, "/api/tenant/items/" + one)).hasStatus(204);
        assertThat(storage.exists(keyOne)).isFalse();
        assertThat(storage.exists(keyTwo)).isTrue();
        assertThat(api.delete(admin, "/api/tenant/courses/" + courseId)).hasStatus(204);
        assertThat(storage.exists(keyTwo)).isFalse();
    }
}
```

- [ ] **Step 2: Ejecutarlo y ver que falla**

Run: `cd backend && ./mvnw -q test -Dtest=MaterialFilesFlowTest`
Expected: FAIL — `uploadFile` recibe 422 al crear el ítem `FILE` (el controlador aún lo rechaza) y no existe `/items/{id}/file`.

- [ ] **Step 3: Implementación mínima**

`catalog/CourseDeleted.java`:

```java
package cloud.aulasvirtuales.lms.catalog;

import java.util.UUID;

/** Se publica (en la misma transacción) justo antes de borrar un curso: los módulos limpian lo que vive fuera de la BD. */
public record CourseDeleted(UUID courseId) { }
```

`CatalogService.deleteCourse` (import `cloud.aulasvirtuales.lms.catalog.CourseDeleted`):

```java
    public void deleteCourse(UUID id) {
        Course c = course(id);
        requireCapability(userId(), Capabilities.COURSE_DELETE, c.getNodeId());
        events.publishEvent(new CourseDeleted(id));     // p. ej. el material borra sus objetos de S3 y sus vídeos
        courses.delete(c);          // matrículas, métodos y material caen por ON DELETE CASCADE
        courses.flush();
        permissions.deleteNode(c.getNodeId());     // y con el nodo, las asignaciones de rol del curso
    }
```

`MaterialService.java`: imports `cloud.aulasvirtuales.lms.catalog.CourseDeleted`, `cloud.aulasvirtuales.lms.storage.AssetView`, `org.springframework.context.event.EventListener`, y, en el bloque «archivos»:

```java
    /**
     * Completa la subida (HEAD en S3 fuera de transacción), vuelve a comprobar la cuota con el archivo ya READY y crea el ítem
     * en borrador. Si la cuota se superó entre el ticket y el final de la subida, borra el archivo y responde QUOTA_EXCEEDED.
     */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public ItemView createFile(UUID sectionId, String title, UUID assetId) {
        if (assetId == null) throw new DomainException(ErrorCode.VALIDATION);
        UUID me = userId();
        tx.executeWithoutResult(st -> {
            editableSection(sectionId);
            AssetView a = assets.find(assetId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
            if (!AssetPurpose.COURSE_MATERIAL.name().equals(a.purpose()) || !me.equals(a.ownerUserId())) {
                throw new DomainException(ErrorCode.FORBIDDEN);
            }
            if (items.existsByAssetId(assetId)) throw new DomainException(ErrorCode.CONFLICT);
        });
        AssetView ready = assets.complete(assetId);
        try {
            return tx.execute(st -> {
                CourseSection s = editableSection(sectionId);
                lockCourse(s.getCourseId());
                quotas.checkAfterUpload();
                String name = blank(title) ? ready.originalFilename().replaceAll("\\.[^.]+$", "") : title.strip();
                CourseItem i = items.save(CourseItem.file(UUID.randomUUID(), s.getCourseId(), s.getId(), truncate(name),
                        nextItemPosition(s.getId()), assetId, me));
                return views.item(i, s, Instant.now());
            });
        } catch (DomainException e) {
            if (e.code() == ErrorCode.QUOTA_EXCEEDED) tx.executeWithoutResult(st -> assets.delete(assetId));
            throw e;
        }
    }

    /** URL firmada 10 min; a quien no edita solo se le firma si sección e ítem están vivos (si no, 404: no revela su existencia). */
    @Transactional(readOnly = true)
    public String fileUrl(UUID itemId, boolean inline) {
        CourseItem i = items.findById(itemId).filter(x -> x.getKind() == ItemKind.FILE)
                .orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        CourseView c = access.requireView(i.getCourseId());
        if (!access.canEdit(c)) {
            Instant now = Instant.now();
            if (!section(i.getSectionId()).liveAt(now) || !i.liveAt(now)) throw new DomainException(ErrorCode.NOT_FOUND);
        }
        return assets.downloadUrl(i.getAssetId(), inline);
    }

    /** El catálogo avisa antes de borrar el curso: se borran los objetos de S3 y los vídeos (las filas caerían por cascada). */
    @EventListener
    public void onCourseDeleted(CourseDeleted event) {
        lockCourse(event.courseId());
        for (CourseItem i : items.findByCourseIdOrderByPositionAsc(event.courseId())) removeItem(i);
        sections.deleteAll(sections.findByCourseIdOrderByPositionAsc(event.courseId()));
        sections.flush();
    }
```

`MaterialController.java`: en `createItem` sustituye la rama `case FILE, PAGE` por:

```java
            case FILE -> material.createFile(sectionId, b.title(), b.assetId());
            case PAGE -> throw new DomainException(ErrorCode.VALIDATION);     // las páginas llegan en la fase 3
```

y añade (imports `java.util.Map`, `org.springframework.http.CacheControl`, `org.springframework.http.ResponseEntity`):

```java
    /** {@code disposition=inline} solo se respeta para tipos seguros (PDF, imágenes rasterizadas, texto, audio). */
    @GetMapping("/items/{itemId}/file")
    public ResponseEntity<Map<String, String>> file(@PathVariable UUID itemId, @RequestParam(defaultValue = "attachment") String disposition) {
        String url = material.fileUrl(itemId, "inline".equals(disposition));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Map.of("url", url));
    }
```

- [ ] **Step 4: Ejecutar y ver que pasa**

Run: `cd backend && ./mvnw -q test -Dtest='MaterialFilesFlowTest,MaterialQuotaFlowTest,CatalogFlowTest,EnrollmentFlowTest,ModularityTest'`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add backend/src/main/java/cloud/aulasvirtuales/lms/catalog backend/src/main/java/cloud/aulasvirtuales/lms/material \
  backend/src/test/java/cloud/aulasvirtuales/lms/material/internal/MaterialFilesFlowTest.java
git commit -m "feat(backend): ítems de archivo con recomprobación de cuota, descarga segura y limpieza al borrar

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 14: Endpoints de plataforma — cuotas por defecto y por institución

**Files:**
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/material/internal/web/{QuotaDtos,PlatformQuotaController}.java`
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/material/internal/QuotaService.java` (método `saveFileOverride`)
- Create: `backend/src/test/java/cloud/aulasvirtuales/lms/material/internal/web/PlatformQuotaControllerTest.java`

**Interfaces:**
- Consumes: `QuotaService.defaults/current/override` (Task 12); `PlatformSettings.update/clear/recordAudit/recentAudit` (settings); `TenantLookup.byId(UUID)` (tenancy); `TenantContext.runAs`.
- Produces: `QuotaService.saveFileOverride(Long fileBytesLimit, Long maxFileBytes) → TenantQuota` (institución actual); `QuotaDtos.QuotaDefaultsDto(Long fileBytesLimit, Long maxFileBytes)`, `QuotaDtos.TenantQuotaUpdate(Long fileBytesLimit, Long maxFileBytes)`, `QuotaDtos.TenantQuotaDto(UUID tenantId, Long fileBytesLimit, Long maxFileBytes, long effectiveFileBytesLimit, long effectiveMaxFileBytes, long fileBytesUsed)`; REST `GET|PUT /api/platform/material/quota-defaults`, `GET|PUT /api/platform/tenants/{tenantId}/quota`; auditoría `material.quota.update`.

- [ ] **Step 1: Escribir el test que falla**

```java
package cloud.aulasvirtuales.lms.material.internal.web;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import com.jayway.jsonpath.JsonPath;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

class PlatformQuotaControllerTest extends AbstractIntegrationTest {

    static final String HOST = "aulasvirtuales.cloud";

    @Autowired MockMvcTester mvc;
    @Autowired PlatformSettings settings;
    @Autowired DataSource dataSource;
    @Autowired TestFixtures fixtures;

    String root;
    UUID rootId;
    TestFixtures.ProvisionedTenant t;

    @BeforeEach
    void login() throws Exception {
        root = JsonPath.read(mvc.post().uri("/api/auth/login").header("Host", HOST).contentType(MediaType.APPLICATION_JSON)
                .content("{\"login\":\"root@aulasvirtuales.cloud\",\"password\":\"RootPassw0rd!\"}").exchange().getResponse().getContentAsString(),
                "$.accessToken");
        rootId = JdbcClient.create(dataSource).sql("select id from platform_user where lower(email) = 'root@aulasvirtuales.cloud'").query(UUID.class).single();
        t = fixtures.provision("pq");
    }

    @AfterEach
    void clearDefaults() {
        for (String k : SettingKeys.MATERIAL_DEFAULTS) settings.clear(rootId, k);
    }

    MvcTestResult get(String uri) { return mvc.get().uri(uri).header("Host", HOST).header("Authorization", "Bearer " + root).exchange(); }

    MvcTestResult put(String uri, String json) {
        return mvc.put().uri(uri).header("Host", HOST).header("Authorization", "Bearer " + root).contentType(MediaType.APPLICATION_JSON).content(json).exchange();
    }

    @Test
    void onlyPlatformAdminsManageQuotas() {
        assertThat(mvc.get().uri("/api/platform/material/quota-defaults").header("Host", HOST)).hasStatus(401);
        TenantApi api = new TenantApi(mvc, t.host());
        String tenantAdmin = api.login(t.adminEmail(), t.adminPassword());
        assertThat(api.get(tenantAdmin, "/api/platform/tenants/" + t.tenantId() + "/quota")).hasStatus(403);
    }

    @Test
    void defaultsCanBeReadAndChanged() {
        assertThat(get("/api/platform/material/quota-defaults")).hasStatusOk().bodyJson().extractingPath("$.maxFileBytes").isEqualTo(209_715_200);
        assertThat(put("/api/platform/material/quota-defaults", "{\"fileBytesLimit\":1073741824,\"maxFileBytes\":104857600}"))
                .hasStatusOk().bodyJson().extractingPath("$.fileBytesLimit").isEqualTo(1_073_741_824);
        assertThat(get("/api/platform/material/quota-defaults")).bodyJson().extractingPath("$.maxFileBytes").isEqualTo(104_857_600);
        assertThat(put("/api/platform/material/quota-defaults", "{\"fileBytesLimit\":0,\"maxFileBytes\":1}")).hasStatus(422);
        assertThat(put("/api/platform/material/quota-defaults", "{\"maxFileBytes\":1}")).hasStatus(422);
    }

    @Test
    void institutionOverridesApplyEndToEndAndAreAudited() {
        String uri = "/api/platform/tenants/" + t.tenantId() + "/quota";
        assertThat(get(uri)).hasStatusOk().bodyJson().extractingPath("$.fileBytesLimit").isNull();
        var r = put(uri, "{\"fileBytesLimit\":1000,\"maxFileBytes\":null}");
        assertThat(r).hasStatusOk().bodyJson().extractingPath("$.effectiveFileBytesLimit").isEqualTo(1000);
        assertThat(r).bodyJson().extractingPath("$.effectiveMaxFileBytes").isEqualTo(209_715_200);
        assertThat(r).bodyJson().extractingPath("$.fileBytesUsed").isEqualTo(0);

        TenantApi api = new TenantApi(mvc, t.host());
        String admin = api.login(t.adminEmail(), t.adminPassword());
        String course = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"PQ1\",\"fullName\":\"Cuotas\"}"), "$.id");
        assertThat(api.post(admin, "/api/tenant/courses/" + course + "/material/uploads",
                "{\"filename\":\"a.pdf\",\"contentType\":\"application/pdf\",\"sizeBytes\":2000}")).hasStatus(409);

        assertThat(put(uri, "{\"fileBytesLimit\":null,\"maxFileBytes\":null}")).hasStatusOk()
                .bodyJson().extractingPath("$.effectiveFileBytesLimit").isEqualTo(5_368_709_120L);
        assertThat(settings.recentAudit(20)).anyMatch(e -> "material.quota.update".equals(e.action()) && e.detail().contains(t.tenantId().toString()));
    }

    @Test
    void unknownInstitutionsAreNotFound() {
        assertThat(get("/api/platform/tenants/" + UUID.randomUUID() + "/quota")).hasStatus(404);
        assertThat(put("/api/platform/tenants/" + t.tenantId() + "/quota", "{\"fileBytesLimit\":-5}")).hasStatus(422);
    }
}
```

- [ ] **Step 2: Ejecutarlo y ver que falla**

Run: `cd backend && ./mvnw -q test -Dtest=PlatformQuotaControllerTest`
Expected: FAIL — `GET /api/platform/material/quota-defaults` responde 404 (no hay controlador).

- [ ] **Step 3: Implementación mínima**

`QuotaService.java` (imports `java.util.UUID`, `cloud.aulasvirtuales.lms.material.internal.domain.TenantQuota`):

```java
    /** Fija (o borra con nulos) las cuotas de archivos de la institución actual. Lo usa solo la API de plataforma. */
    @Transactional
    public TenantQuota saveFileOverride(Long fileBytesLimit, Long maxFileBytes) {
        UUID tenantId = TenantContext.require();
        TenantQuota q = quotas.findById(tenantId).orElseGet(() -> new TenantQuota(tenantId));
        q.setFileLimits(fileBytesLimit, maxFileBytes);
        return quotas.save(q);
    }
```

`material/internal/web/QuotaDtos.java`:

```java
package cloud.aulasvirtuales.lms.material.internal.web;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.util.UUID;

/** DTO de la API de plataforma. La fase 2 añade los campos de vídeo al final de cada record. */
public final class QuotaDtos {
    private QuotaDtos() { }

    static final long MAX_BYTES = 1L << 50;

    public record QuotaDefaultsDto(@NotNull @Positive @Max(MAX_BYTES) Long fileBytesLimit, @NotNull @Positive @Max(MAX_BYTES) Long maxFileBytes) { }

    /** Nulo = usar el valor por defecto de plataforma. */
    public record TenantQuotaUpdate(@Positive @Max(MAX_BYTES) Long fileBytesLimit, @Positive @Max(MAX_BYTES) Long maxFileBytes) { }

    public record TenantQuotaDto(UUID tenantId, Long fileBytesLimit, Long maxFileBytes, long effectiveFileBytesLimit,
                                 long effectiveMaxFileBytes, long fileBytesUsed) { }
}
```

`material/internal/web/PlatformQuotaController.java`:

```java
package cloud.aulasvirtuales.lms.material.internal.web;

import cloud.aulasvirtuales.lms.material.QuotaView;
import cloud.aulasvirtuales.lms.material.internal.QuotaService;
import cloud.aulasvirtuales.lms.material.internal.domain.TenantQuota;
import cloud.aulasvirtuales.lms.material.internal.web.QuotaDtos.QuotaDefaultsDto;
import cloud.aulasvirtuales.lms.material.internal.web.QuotaDtos.TenantQuotaDto;
import cloud.aulasvirtuales.lms.material.internal.web.QuotaDtos.TenantQuotaUpdate;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.tenancy.TenantLookup;
import jakarta.validation.Valid;
import java.util.Map;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

/** Cuotas de material desde el portal superadmin (spec §6 y §8). Las de una institución se leen y escriben en su contexto (RLS). */
@RestController
@RequestMapping("/api/platform")
@PreAuthorize("hasAuthority('PLATFORM_ADMIN')")
@ConditionalOnProperty(name = "app.platform.admin-api-enabled", havingValue = "true", matchIfMissing = true)
public class PlatformQuotaController {

    private final QuotaService quotas;
    private final PlatformSettings settings;
    private final TenantLookup tenants;

    public PlatformQuotaController(QuotaService quotas, PlatformSettings settings, TenantLookup tenants) {
        this.quotas = quotas;
        this.settings = settings;
        this.tenants = tenants;
    }

    @GetMapping("/material/quota-defaults")
    public QuotaDefaultsDto defaults() {
        QuotaService.Defaults d = quotas.defaults();
        return new QuotaDefaultsDto(d.fileBytesLimit(), d.maxFileBytes());
    }

    @PutMapping("/material/quota-defaults")
    public QuotaDefaultsDto updateDefaults(@Valid @RequestBody QuotaDefaultsDto body) {
        settings.update(actor(), Map.of(SettingKeys.MATERIAL_DEFAULT_FILE_BYTES_LIMIT, Long.toString(body.fileBytesLimit()),
                SettingKeys.MATERIAL_DEFAULT_MAX_FILE_BYTES, Long.toString(body.maxFileBytes())));
        return defaults();
    }

    @GetMapping("/tenants/{tenantId}/quota")
    public TenantQuotaDto tenantQuota(@PathVariable UUID tenantId) {
        requireTenant(tenantId);
        return TenantContext.runAs(tenantId, () -> view(tenantId));
    }

    @PutMapping("/tenants/{tenantId}/quota")
    public TenantQuotaDto updateTenantQuota(@PathVariable UUID tenantId, @Valid @RequestBody TenantQuotaUpdate body) {
        requireTenant(tenantId);
        TenantQuotaDto out = TenantContext.runAs(tenantId, () -> {
            quotas.saveFileOverride(body.fileBytesLimit(), body.maxFileBytes());
            return view(tenantId);
        });
        settings.recordAudit(actor(), "material.quota.update", null,
                "tenant=" + tenantId + " file=" + body.fileBytesLimit() + " max=" + body.maxFileBytes());
        return out;
    }

    private TenantQuotaDto view(UUID tenantId) {
        QuotaView q = quotas.current();
        TenantQuota o = quotas.override().orElse(null);
        return new TenantQuotaDto(tenantId, o == null ? null : o.getFileBytesLimit(), o == null ? null : o.getMaxFileBytes(),
                q.fileBytesLimit(), q.maxFileBytes(), q.fileBytesUsed());
    }

    private void requireTenant(UUID tenantId) {
        if (tenants.byId(tenantId).isEmpty()) throw new DomainException(ErrorCode.NOT_FOUND);
    }

    private static UUID actor() { return AuthenticatedPrincipal.current().userId(); }
}
```

- [ ] **Step 4: Ejecutar y ver que pasa**

Run: `cd backend && ./mvnw -q test -Dtest='PlatformQuotaControllerTest,PlatformAdminApiDisabledTest,ModularityTest'`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add backend/src/main/java/cloud/aulasvirtuales/lms/material \
  backend/src/test/java/cloud/aulasvirtuales/lms/material/internal/web/PlatformQuotaControllerTest.java
git commit -m "feat(backend): cuotas de material por defecto y por institución en la API de plataforma

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 15: Respaldo y restauración del material + compuerta del backend

**Files:**
- Create: `backend/src/test/java/cloud/aulasvirtuales/lms/material/internal/MaterialBackupTest.java`
- (Sin cambios de producción salvo que el test destape un fallo: los contributors existen desde la Task 1.)

**Interfaces:**
- Consumes: `MaterialBackupContributor`, `MediaBackupContributor` (Task 1); endpoints de respaldo `POST /api/tenant/backups`, `POST /api/tenant/backups/{id}/restore` (V9); `MaterialFlowSupport`.
- Produces: garantía probada de que un respaldo con archivos restaura secciones, ítems, vídeos y objetos de R2 con los mismos ids.

- [ ] **Step 1: Escribir el test**

```java
package cloud.aulasvirtuales.lms.material.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.support.TenantApi;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Import;

@Import(MaterialFlowSupport.MemoryStorage.class)
class MaterialBackupTest extends MaterialFlowSupport {

    @Test
    void restoringABackupWithFilesBringsTheMaterialBack() {
        String s = section("Unidad 1");
        String l = link(s, "Bibliografía", "https://example.org/libro");
        String v = youtube(s, "https://youtu.be/dQw4w9WgXcQ");
        String f = uploadFile(s, "guia.pdf", "application/pdf", new byte[]{1, 2, 3, 4});
        publishSection(s);
        for (String item : List.of(l, v, f)) publishItem(item);
        String assetId = TenantApi.json(getMaterial(teacher, false), "$.sections[0].items[2].file.assetId");

        var job = api.post(admin, "/api/tenant/backups", "{\"includeFiles\":true}");
        assertThat(job).hasStatus(202).bodyJson().extractingPath("$.status").isEqualTo("COMPLETED");
        String backupId = TenantApi.json(job, "$.id");
        var detail = api.get(admin, "/api/tenant/backups/" + backupId);
        assertThat(detail).hasStatusOk().bodyJson().extractingPath("$.stats.course_item").isEqualTo(3);
        assertThat(detail).bodyJson().extractingPath("$.stats.media_video").isEqualTo(1);

        assertThat(api.delete(teacher, "/api/tenant/sections/" + s)).hasStatus(204);       // borra también el PDF de R2
        assertThat(storage.exists(key(assetId))).isFalse();

        assertThat(api.post(admin, "/api/tenant/backups/" + backupId + "/restore", "{\"confirm\":\"%s\"}".formatted(t.slug()))).hasStatus(202);
        String teacherAgain = api.login("profe", "ClaveUser123");
        assertThat(itemTitles(teacherAgain, s)).containsExactly("Bibliografía", "Vídeo de YouTube", "guia");
        assertThat(storage.exists(key(assetId))).isTrue();
        String studentAgain = api.login("alumna", "ClaveUser123");
        assertThat(api.get(studentAgain, "/api/tenant/items/" + f + "/file?disposition=inline")).hasStatusOk();
    }
}
```

- [ ] **Step 2: Ejecutarlo**

Run: `cd backend && ./mvnw -q test -Dtest=MaterialBackupTest`
Expected: PASS a la primera (los contributors se registraron en la Task 1). Si falla por orden de inserción (FK de `course_item` hacia `asset` o `media_video`), corrige `getOrder()` de los contributors: `media_video` debe ir antes que `course_item` (40 < 70) y `asset` (30) antes que ambos.

- [ ] **Step 3: Compuerta del backend completo**

Run: `cd backend && ./mvnw -q verify`
Expected: BUILD SUCCESS con todos los tests (incluidos `ModularityTest`, `RlsInvariantTest`, `BackupFlowTest#everyTenantTableIsEitherBackedUpOrExplicitlyExcluded`, `MessageBundlesTest`).

- [ ] **Step 4: Commit**

```bash
git add backend/src/test/java/cloud/aulasvirtuales/lms/material/internal/MaterialBackupTest.java
git commit -m "test: el respaldo con archivos restaura secciones, ítems, vídeos y objetos del material

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 16: CSP para YouTube y PDF en línea

**Files:**
- Modify: `frontend/src/lib/security/csp.ts` (interfaz `CspOrigins` l. 1-4; `buildCsp` l. 8-27)
- Modify: `frontend/src/proxy.ts` (l. 58, llamada a `buildCsp`)
- Modify: `frontend/src/lib/security/csp.test.ts` (test nuevo)

**Interfaces:**
- Consumes: `buildCsp(nonce, origins, opts)`, `STORAGE_ORIGINS` (leído en `proxy.ts` l. 55).
- Produces: `CspOrigins.frameOrigins?: string[]`; constantes `MEDIA_FRAME_ORIGINS = ['https://www.youtube-nocookie.com']` y `MEDIA_IMG_ORIGINS = ['https://i.ytimg.com']` (la fase 2 añade `https://player.mediadelivery.net`, `https://video.bunnycdn.com` en `connect-src` y el host del CDN de Bunny); `frame-src 'self' <STORAGE_ORIGINS> https://www.youtube-nocookie.com`; `media-src 'self' <STORAGE_ORIGINS>`.

- [ ] **Step 1: Escribir el test que falla**

En `csp.test.ts`, dentro del `describe('buildCsp', …)`:

```ts
  it('allows YouTube (nocookie) players, their thumbnails and S3 documents in frames', () => {
    const c = buildCsp('n', { imgOrigins: [], connectOrigins: [], frameOrigins: ['https://s3.aulasvirtuales.cloud'] });
    expect(c).toContain("frame-src 'self' https://s3.aulasvirtuales.cloud https://www.youtube-nocookie.com;");
    expect(c).toContain("img-src 'self' data: https://i.ytimg.com;");
    expect(c).toContain("media-src 'self' https://s3.aulasvirtuales.cloud;");   // audio del material servido desde S3
    expect(c).not.toContain('https://www.youtube.com');
    expect(buildCsp('n', { imgOrigins: [], connectOrigins: [] })).toContain("frame-src 'self' https://www.youtube-nocookie.com;");
  });
```

- [ ] **Step 2: Ejecutarlo y ver que falla**

Run: `cd frontend && export PATH=~/.nvm/versions/node/v24.14.0/bin:$PATH && pnpm vitest run src/lib/security/csp.test.ts`
Expected: FAIL — `expected "…frame-src 'self';…" to contain "frame-src 'self' https://s3.aulasvirtuales.cloud https://www.youtube-nocookie.com;"`.

- [ ] **Step 3: Implementación mínima**

`csp.ts`, interfaz y constantes:

```ts
export interface CspOrigins {
  imgOrigins: string[];
  connectOrigins: string[];
  /** Orígenes que la página puede incrustar en <iframe> (PDF prefirmados de S3). Los reproductores van en MEDIA_FRAME_ORIGINS. */
  frameOrigins?: string[];
}

/** Reproductores y miniaturas de vídeo admitidos (spec de material §9). La fase 2 añade los de Bunny. */
export const MEDIA_FRAME_ORIGINS = ['https://www.youtube-nocookie.com'] as const;
export const MEDIA_IMG_ORIGINS = ['https://i.ytimg.com'] as const;
```

y, en `buildCsp`, las líneas de `img`, la nueva `frame` y la directiva:

```ts
  const img = ["'self'", 'data:', ...clean(origins.imgOrigins), ...MEDIA_IMG_ORIGINS].join(' ');
  const connect = ["'self'", ...clean(origins.connectOrigins)].join(' ');
  const frame = ["'self'", ...clean(origins.frameOrigins ?? []), ...MEDIA_FRAME_ORIGINS].join(' ');
  const media = ["'self'", ...clean(origins.frameOrigins ?? [])].join(' ');
```

```ts
    `frame-src ${frame}`,
    `media-src ${media}`,
```

(sustituye la línea literal `"frame-src 'self'",`; `media-src` es nueva: sin ella el `<audio>` de un archivo del material cae en `default-src 'self'` y se bloquea).

`proxy.ts` l. 58:

```ts
  const csp = buildCsp(nonce, { imgOrigins: origins, connectOrigins: origins, frameOrigins: origins }, { dev: process.env.NODE_ENV === 'development', selfFraming });
```

- [ ] **Step 4: Ejecutar y ver que pasa**

Run: `cd frontend && pnpm vitest run src/lib/security src/proxy.test.ts`
Expected: PASS (los tests existentes siguen verdes: `img-src 'self' data: https://s3…` sigue siendo prefijo).

- [ ] **Step 5: Commit**

```bash
git add frontend/src/lib/security/csp.ts frontend/src/lib/security/csp.test.ts frontend/src/proxy.ts
git commit -m "feat(frontend): CSP admite el reproductor de YouTube sin cookies y los PDF de S3 en marcos

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 17: Tipos, utilidades, hooks, subida con progreso e i18n del material

**Files:**
- Modify: `frontend/src/lib/api/types.ts` (l. 54 `AssetView`; bloque nuevo tras `BackupUploadTicket`, l. ~95)
- Create: `frontend/src/lib/material/{files,outline,upload,hooks,errors}.ts`
- Create: `frontend/src/lib/material/{files,outline,upload,errors}.test.ts`, `frontend/src/lib/material/hooks.test.tsx`
- Modify: `frontend/messages/es.json`, `frontend/messages/en.json` (espacio `material` nuevo; `courses.tabContent`)

**Interfaces:**
- Consumes: `api`, `apiFetch` (`lib/api/client.ts`), `useApiQuery` (`lib/api/hooks.ts`), `isApiError` (`lib/api/problem.ts`), `formatBytes` (`lib/utils/datetime.ts`), `UploadTicket` (types).
- Produces:
  - Tipos TS: `ItemKind`, `PublicationStatus`, `MediaProvider`, `VideoStatus`, `MaterialFileInfo`, `MaterialVideoInfo`, `MaterialItemDto`, `MaterialSectionDto`, `CourseMaterialDto`, `MaterialQuotaDto`, `QuotaDefaultsDto`, `TenantQuotaDto`; `AssetView.purpose?`, `AssetView.ownerUserId?`.
  - `files.ts`: `MATERIAL_CONTENT_TYPES`, `contentTypeOf(file: Pick<File, 'name' | 'type'>): string`, `isVideoFile(file): boolean`, `isAllowedMaterialType(ct: string): boolean`, `canShowInline(ct: string): boolean`, `titleFromFilename(name: string): string`, `youTubeId(raw: string): string | null`, `type UrlKind = 'youtube' | 'link' | 'invalid'`, `classifyUrl(raw: string): UrlKind`, `extensionOf(name: string): string`, `hostOf(url: string): string`.
  - `outline.ts`: `moveInArray<T>(list, from, to): T[]`, `interface FlatItem { item; section }`, `flattenItems(sections): FlatItem[]`, `filterByTitle(sections, query): MaterialSectionDto[]`, `applySectionMove(m, sectionId, to)`, `applyItemMove(m, itemId, toSectionId, to)`.
  - `upload.ts`: `interface UploadOptions { title?: string; onProgress?: (percent: number) => void; signal?: AbortSignal }`, `putWithProgress(url, headers, body, onProgress?, signal?): Promise<void>`, `uploadMaterialFile(opts): Promise<MaterialItemDto>`.
  - `hooks.ts`: `type MaterialView = 'editor' | 'student'`, `materialKey(courseId, view)`, `materialQuotaKey(courseId)`, `useCourseMaterial(courseId, view)`, `useMaterialQuota(courseId, enabled?)`, `fetchFileUrl(itemId, disposition)`, `useMaterialActions(courseId)` → `{ createSection, renameSection, deleteSection, moveSection, setSectionPublication, createLink, createYouTube, uploadFile, renameItem, deleteItem, moveItem, setItemPublication }`, `type MaterialActions`.
  - `errors.ts`: `materialErrorMessage(e: unknown, t: (key: string, values?: Record<string, string | number>) => string, fallback: string): string`.
  - Claves i18n `material.*` (lista completa abajo) y `courses.tabContent`.

- [ ] **Step 1: Escribir los tests que fallan**

`files.test.ts`:

```ts
import { canShowInline, classifyUrl, contentTypeOf, hostOf, isAllowedMaterialType, isVideoFile, titleFromFilename, youTubeId } from './files';

describe('material files', () => {
  it('infers the content type from the extension when the browser gives none', () => {
    expect(contentTypeOf({ name: 'guia.PDF', type: '' })).toBe('application/pdf');
    expect(contentTypeOf({ name: 'notas.md', type: 'application/octet-stream' })).toBe('text/markdown');
    expect(contentTypeOf({ name: 'x.docx', type: 'application/vnd.openxmlformats-officedocument.wordprocessingml.document' }))
      .toBe('application/vnd.openxmlformats-officedocument.wordprocessingml.document');
    expect(contentTypeOf({ name: 'raro.xyz', type: '' })).toBe('');
  });

  it('accepts the same types as the backend and spots videos', () => {
    expect(isAllowedMaterialType('application/pdf')).toBe(true);
    expect(isAllowedMaterialType('text/plain; charset=utf-8')).toBe(true);
    expect(isAllowedMaterialType('text/html')).toBe(false);
    expect(isAllowedMaterialType('video/mp4')).toBe(false);
    expect(isVideoFile({ name: 'clase.MOV', type: '' })).toBe(true);
    expect(isVideoFile({ name: 'clase.bin', type: 'video/webm' })).toBe(true);
    expect(isVideoFile({ name: 'guia.pdf', type: 'application/pdf' })).toBe(false);
    expect(canShowInline('application/pdf')).toBe(true);
    expect(canShowInline('image/svg+xml')).toBe(false);
  });

  it('builds titles from file names', () => {
    expect(titleFromFilename('Guía_de-estudio.v2.pdf')).toBe('Guía de estudio.v2');
    expect(titleFromFilename('.pdf')).toBe('.pdf');
  });

  it('recognises YouTube links exactly like the backend', () => {
    expect(youTubeId('https://youtu.be/dQw4w9WgXcQ?si=1')).toBe('dQw4w9WgXcQ');
    expect(youTubeId('https://www.youtube.com/watch?v=dQw4w9WgXcQ&t=3')).toBe('dQw4w9WgXcQ');
    expect(youTubeId('https://m.youtube.com/shorts/dQw4w9WgXcQ')).toBe('dQw4w9WgXcQ');
    expect(youTubeId('https://www.youtube.com.evil.com/watch?v=dQw4w9WgXcQ')).toBeNull();
    expect(youTubeId('https://youtube.com:8443/watch?v=dQw4w9WgXcQ')).toBeNull();
    expect(classifyUrl('https://youtu.be/dQw4w9WgXcQ')).toBe('youtube');
    expect(classifyUrl('https://example.org/libro')).toBe('link');
    expect(classifyUrl('javascript:alert(1)')).toBe('invalid');
    expect(classifyUrl('no es url')).toBe('invalid');
    expect(hostOf('https://www.example.org/a')).toBe('www.example.org');
  });
});
```

`outline.test.ts`:

```ts
import type { CourseMaterialDto, MaterialItemDto, MaterialSectionDto } from '@/lib/api/types';
import { applyItemMove, applySectionMove, filterByTitle, flattenItems, moveInArray } from './outline';

const item = (id: string, sectionId: string, title: string, position: number): MaterialItemDto => ({
  id, sectionId, kind: 'LINK', title, position, status: 'PUBLISHED', publishAt: null, visibleToStudents: true, file: null, link: { url: 'https://e.org' }, video: null,
});
const section = (id: string, title: string, position: number, items: MaterialItemDto[]): MaterialSectionDto => ({
  id, title, summary: '', position, status: 'PUBLISHED', publishAt: null, visibleToStudents: true, items,
});
const material: CourseMaterialDto = { courseId: 'c1', canEdit: true, sections: [
  section('s1', 'Unidad 1', 0, [item('a', 's1', 'Álgebra', 0), item('b', 's1', 'Geometría', 1)]),
  section('s2', 'Unidad 2', 1, [item('c', 's2', 'Cálculo', 0)]),
] };

describe('material outline', () => {
  it('moves inside an array clamping the target', () => {
    expect(moveInArray(['a', 'b', 'c'], 2, 0)).toEqual(['c', 'a', 'b']);
    expect(moveInArray(['a', 'b', 'c'], 0, 9)).toEqual(['b', 'c', 'a']);
  });

  it('flattens items in reading order', () => {
    expect(flattenItems(material.sections).map((f) => f.item.id)).toEqual(['a', 'b', 'c']);
  });

  it('filters by title ignoring case and accents', () => {
    expect(filterByTitle(material.sections, 'algebra').map((s) => s.items.map((i) => i.id))).toEqual([['a']]);
    expect(filterByTitle(material.sections, 'UNIDAD 2')[0]!.items).toHaveLength(1);
    expect(filterByTitle(material.sections, 'zzz')).toEqual([]);
    expect(filterByTitle(material.sections, '  ')).toHaveLength(2);
  });

  it('applies optimistic moves with dense positions', () => {
    const moved = applyItemMove(material, 'b', 's2', 0);
    expect(moved.sections[0]!.items.map((i) => [i.id, i.position])).toEqual([['a', 0]]);
    expect(moved.sections[1]!.items.map((i) => [i.id, i.position, i.sectionId])).toEqual([['b', 0, 's2'], ['c', 1, 's2']]);
    expect(applySectionMove(material, 's2', 0).sections.map((s) => [s.id, s.position])).toEqual([['s2', 0], ['s1', 1]]);
    expect(applyItemMove(material, 'nope', 's2', 0)).toBe(material);
  });
});
```

`upload.test.ts`:

```ts
import { putWithProgress, uploadMaterialFile } from './upload';

class FakeXhr {
  static last: FakeXhr | null = null;
  static status = 200;
  upload: { onprogress: ((e: { lengthComputable: boolean; loaded: number; total: number }) => void) | null } = { onprogress: null };
  onload: (() => void) | null = null;
  onerror: (() => void) | null = null;
  onabort: (() => void) | null = null;
  status = 0;
  method = '';
  url = '';
  headers: Record<string, string> = {};
  body: unknown = null;
  open(method: string, url: string) { this.method = method; this.url = url; }
  setRequestHeader(k: string, v: string) { this.headers[k] = v; }
  send(body: unknown) {
    this.body = body;
    FakeXhr.last = this;
    queueMicrotask(() => { this.upload.onprogress?.({ lengthComputable: true, loaded: 5, total: 10 }); this.status = FakeXhr.status; this.onload?.(); });
  }
  abort() { this.onabort?.(); }
}

describe('material upload', () => {
  beforeEach(() => { vi.restoreAllMocks(); vi.stubGlobal('XMLHttpRequest', FakeXhr); FakeXhr.status = 200; });
  afterEach(() => vi.unstubAllGlobals());

  it('PUTs straight to storage with every signed header and reports progress', async () => {
    const progress: number[] = [];
    await putWithProgress('https://s3.test/put', { 'Content-Type': 'application/pdf', 'If-None-Match': '*' }, new Blob(['x']), (p) => progress.push(p));
    expect(FakeXhr.last!.method).toBe('PUT');
    expect(FakeXhr.last!.headers).toEqual({ 'Content-Type': 'application/pdf', 'If-None-Match': '*' });
    expect(progress).toEqual([50]);
  });

  it('rejects when storage answers with an error', async () => {
    FakeXhr.status = 403;
    await expect(putWithProgress('https://s3.test/put', {}, new Blob(['x']))).rejects.toThrow('403');
  });

  it('asks for a ticket, uploads and creates the FILE item titled after the file', async () => {
    const calls: { url: string; body: unknown }[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
      const url = String(input);
      calls.push({ url, body: init?.body ? JSON.parse(String(init.body)) : undefined });
      if (url.endsWith('/material/uploads')) return Response.json({ assetId: 'as1', uploadUrl: 'https://s3.test/put', headers: { 'Content-Type': 'application/pdf' }, expiresAt: '2026-01-01T00:00:00Z' });
      return Response.json({ id: 'i1', kind: 'FILE', title: 'Guía 1' }, { status: 201 });
    });
    const progress: number[] = [];
    const file = new File(['%PDF'], 'Guía_1.pdf', { type: '' });
    const created = await uploadMaterialFile({ courseId: 'c1', sectionId: 's1', file, onProgress: (p) => progress.push(p) });
    expect(created.id).toBe('i1');
    expect(calls[0]).toEqual({ url: '/bff/tenant/courses/c1/material/uploads', body: { filename: 'Guía_1.pdf', contentType: 'application/pdf', sizeBytes: 4 } });
    expect(calls[1]).toEqual({ url: '/bff/tenant/sections/s1/items', body: { kind: 'FILE', assetId: 'as1', title: 'Guía 1' } });
    expect(progress.at(-1)).toBe(100);
  });
});
```

`errors.test.ts`:

```ts
import { ApiError } from '@/lib/api/problem';
import { materialErrorMessage } from './errors';

const t = (key: string, values?: Record<string, string | number>) => `${key}${values ? JSON.stringify(values) : ''}`;

describe('materialErrorMessage', () => {
  it('translates quota, size and link problems with their data', () => {
    const quota = new ApiError(409, 'QUOTA_EXCEEDED', 'x', {}, { status: 409, code: 'QUOTA_EXCEEDED', availableBytes: 2048 } as never);
    expect(materialErrorMessage(quota, t, 'f')).toBe('quotaExceeded{"available":"2.0 KB"}');
    const big = new ApiError(422, 'UPLOAD_TOO_LARGE', 'x', {}, { status: 422, code: 'UPLOAD_TOO_LARGE', maxBytes: 1048576 } as never);
    expect(materialErrorMessage(big, t, 'f')).toBe('fileTooLarge{"max":"1.0 MB"}');
    expect(materialErrorMessage(new ApiError(422, 'LINK_INVALID', 'x'), t, 'f')).toBe('linkInvalid');
    expect(materialErrorMessage(new ApiError(403, 'FORBIDDEN', 'x'), t, 'f')).toBe('forbidden');
    expect(materialErrorMessage(new Error('red'), t, 'f')).toBe('f');
  });
});
```

`hooks.test.tsx`:

```tsx
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { renderHook, waitFor } from '@testing-library/react';
import type { ReactNode } from 'react';
import type { CourseMaterialDto } from '@/lib/api/types';
import { materialKey, useMaterialActions } from './hooks';

const material: CourseMaterialDto = { courseId: 'c1', canEdit: true, sections: [
  { id: 's1', title: 'A', summary: '', position: 0, status: 'DRAFT', publishAt: null, visibleToStudents: false, items: [] },
  { id: 's2', title: 'B', summary: '', position: 1, status: 'DRAFT', publishAt: null, visibleToStudents: false, items: [] },
] };

describe('useMaterialActions', () => {
  beforeEach(() => vi.restoreAllMocks());

  it('reorders optimistically, calls the API and refetches', async () => {
    const calls: { url: string; method?: string; body?: string }[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
      calls.push({ url: String(input), method: init?.method, body: init?.body ? String(init.body) : undefined });
      return Response.json({});
    });
    const qc = new QueryClient({ defaultOptions: { queries: { retry: false } } });
    qc.setQueryData(materialKey('c1', 'editor'), material);
    const wrapper = ({ children }: { children: ReactNode }) => <QueryClientProvider client={qc}>{children}</QueryClientProvider>;
    const { result } = renderHook(() => useMaterialActions('c1'), { wrapper });

    const pending = result.current.moveSection('s2', 0);
    expect(qc.getQueryData<CourseMaterialDto>(materialKey('c1', 'editor'))!.sections.map((s) => s.id)).toEqual(['s2', 's1']);
    await pending;
    await waitFor(() => expect(calls[0]).toEqual({ url: '/bff/tenant/sections/s2/move', method: 'POST', body: '{"position":0}' }));
  });
});
```

- [ ] **Step 2: Ejecutarlos y ver que fallan**

Run: `cd frontend && pnpm vitest run src/lib/material`
Expected: FAIL — `Failed to resolve import "./files"` (y el resto de módulos).

- [ ] **Step 3: Tipos**

`types.ts` l. 54, `AssetView`:

```ts
export interface AssetView { id: string; contentType: string; sizeBytes: number; originalFilename: string; visibility: string; status: string; url: string | null; purpose?: string; ownerUserId?: string | null }
```

y, tras `BackupUploadTicket`:

```ts
// ---- material de curso (spec 2026-10-07 material-de-curso-y-bunny)
export type ItemKind = 'PAGE' | 'FILE' | 'LINK' | 'VIDEO';
export type PublicationStatus = 'DRAFT' | 'PUBLISHED' | 'SCHEDULED';
export type MediaProvider = 'BUNNY' | 'YOUTUBE';
export type VideoStatus = 'CREATED' | 'UPLOADING' | 'PROCESSING' | 'READY' | 'FAILED';
export interface MaterialFileInfo { assetId: string; filename: string; contentType: string; sizeBytes: number }
export interface MaterialVideoInfo { videoId: string; provider: MediaProvider; externalId: string; status: VideoStatus; durationSeconds: number | null; thumbnailUrl: string | null; embedUrl: string | null }
export interface MaterialItemDto {
  id: string; sectionId: string; kind: ItemKind; title: string; position: number; status: PublicationStatus; publishAt: string | null;
  visibleToStudents: boolean; file: MaterialFileInfo | null; link: { url: string } | null; video: MaterialVideoInfo | null;
}
export interface MaterialSectionDto { id: string; title: string; summary: string; position: number; status: PublicationStatus; publishAt: string | null; visibleToStudents: boolean; items: MaterialItemDto[] }
export interface CourseMaterialDto { courseId: string; canEdit: boolean; sections: MaterialSectionDto[] }
export interface MaterialQuotaDto { fileBytesUsed: number; fileBytesLimit: number; maxFileBytes: number }
export interface QuotaDefaultsDto { fileBytesLimit: number; maxFileBytes: number }
export interface TenantQuotaDto { tenantId: string; fileBytesLimit: number | null; maxFileBytes: number | null; effectiveFileBytesLimit: number; effectiveMaxFileBytes: number; fileBytesUsed: number }
```

- [ ] **Step 4: Utilidades**

`files.ts`:

```ts
/** Tipos de archivo del material (mismo listado que `AssetTypePolicy.COURSE_MATERIAL` del backend). */
const EXT_TYPES: Record<string, string> = {
  pdf: 'application/pdf',
  doc: 'application/msword', docx: 'application/vnd.openxmlformats-officedocument.wordprocessingml.document',
  xls: 'application/vnd.ms-excel', xlsx: 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet',
  ppt: 'application/vnd.ms-powerpoint', pptx: 'application/vnd.openxmlformats-officedocument.presentationml.presentation',
  odt: 'application/vnd.oasis.opendocument.text', ods: 'application/vnd.oasis.opendocument.spreadsheet', odp: 'application/vnd.oasis.opendocument.presentation',
  txt: 'text/plain', csv: 'text/csv', md: 'text/markdown', zip: 'application/zip',
  mp3: 'audio/mpeg', m4a: 'audio/mp4', ogg: 'audio/ogg', wav: 'audio/wav', weba: 'audio/webm',
  png: 'image/png', jpg: 'image/jpeg', jpeg: 'image/jpeg', gif: 'image/gif', webp: 'image/webp', svg: 'image/svg+xml',
};
const VIDEO_EXT = new Set(['mp4', 'mov', 'm4v', 'webm', 'mkv', 'avi', 'wmv']);
const INLINE = new Set(['application/pdf', 'image/png', 'image/jpeg', 'image/gif', 'image/webp', 'text/plain', 'audio/mpeg', 'audio/mp4', 'audio/ogg', 'audio/wav', 'audio/webm']);
export const MATERIAL_CONTENT_TYPES: ReadonlySet<string> = new Set([...Object.values(EXT_TYPES), 'application/x-zip-compressed']);

const base = (ct: string) => ct.split(';')[0]!.trim().toLowerCase();

export function extensionOf(name: string): string {
  const i = name.lastIndexOf('.');
  return i <= 0 ? '' : name.slice(i + 1).toLowerCase();
}

/** Tipo declarado por el navegador o, si no lo da (o da octet-stream), el de la extensión. */
export function contentTypeOf(file: Pick<File, 'name' | 'type'>): string {
  const t = base(file.type || '');
  if (t && t !== 'application/octet-stream') return t;
  return EXT_TYPES[extensionOf(file.name)] ?? '';
}

export function isVideoFile(file: Pick<File, 'name' | 'type'>): boolean {
  return base(file.type || '').startsWith('video/') || VIDEO_EXT.has(extensionOf(file.name));
}

export function isAllowedMaterialType(contentType: string): boolean { return MATERIAL_CONTENT_TYPES.has(base(contentType)); }

export function canShowInline(contentType: string): boolean { return INLINE.has(base(contentType)); }

export function titleFromFilename(name: string): string {
  const stem = name.replace(/\.[^.]+$/, '');
  const title = stem.replace(/[_-]+/g, ' ').replace(/\s+/g, ' ').trim();
  return (title || name).slice(0, 255);
}

const YT_HOSTS = new Set(['youtube.com', 'www.youtube.com', 'm.youtube.com']);
const YT_ID = /^[A-Za-z0-9_-]{11}$/;

/** Mismo análisis que `YouTubeLinks` del backend: hosts oficiales, sin credenciales ni puerto, id de 11 caracteres. */
export function youTubeId(raw: string): string | null {
  let u: URL;
  try { u = new URL(raw.trim()); } catch { return null; }
  if (!/^https?:$/.test(u.protocol) || u.username || u.password || u.port) return null;
  const host = u.hostname.toLowerCase();
  let id: string | null = null;
  if (host === 'youtu.be') id = u.pathname.split('/')[1] ?? null;
  else if (YT_HOSTS.has(host)) {
    if (u.pathname === '/watch') id = u.searchParams.get('v');
    else id = /^\/(?:embed|shorts|live|v)\/([^/]+)/.exec(u.pathname)?.[1] ?? null;
  }
  return id && YT_ID.test(id) ? id : null;
}

export type UrlKind = 'youtube' | 'link' | 'invalid';

/** Un enlace de YouTube se inserta como vídeo; cualquier otro http(s) es un enlace (spec §6). */
export function classifyUrl(raw: string): UrlKind {
  if (youTubeId(raw)) return 'youtube';
  try {
    const u = new URL(raw.trim());
    return /^https?:$/.test(u.protocol) && u.hostname && !u.username && !u.password ? 'link' : 'invalid';
  } catch { return 'invalid'; }
}

export function hostOf(url: string): string {
  try { return new URL(url).hostname; } catch { return url; }
}
```

`outline.ts`:

```ts
import type { CourseMaterialDto, MaterialItemDto, MaterialSectionDto } from '@/lib/api/types';

export function moveInArray<T>(list: readonly T[], from: number, to: number): T[] {
  const next = list.slice();
  if (from < 0 || from >= next.length) return next;
  const [moved] = next.splice(from, 1);
  next.splice(Math.max(0, Math.min(to, next.length)), 0, moved as T);
  return next;
}

export interface FlatItem { item: MaterialItemDto; section: MaterialSectionDto }

/** Orden de lectura del visor (anterior/siguiente). */
export function flattenItems(sections: readonly MaterialSectionDto[]): FlatItem[] {
  return sections.flatMap((section) => section.items.map((item) => ({ item, section })));
}

const fold = (s: string) => s.normalize('NFD').replace(/\p{Diacritic}/gu, '').toLowerCase();

/** Sección cuyo título coincide: entera; si no, solo sus ítems que coinciden. Sin coincidencias: fuera. */
export function filterByTitle(sections: readonly MaterialSectionDto[], query: string): MaterialSectionDto[] {
  const q = fold(query.trim());
  if (!q) return sections.slice();
  return sections.flatMap((s) => {
    if (fold(s.title).includes(q)) return [s];
    const items = s.items.filter((i) => fold(i.title).includes(q));
    return items.length ? [{ ...s, items }] : [];
  });
}

const renumber = <T extends { position: number }>(xs: T[]): T[] => xs.map((x, i) => (x.position === i ? x : { ...x, position: i }));

export function applySectionMove(m: CourseMaterialDto, sectionId: string, to: number): CourseMaterialDto {
  const from = m.sections.findIndex((s) => s.id === sectionId);
  if (from < 0) return m;
  return { ...m, sections: renumber(moveInArray(m.sections, from, to)) };
}

export function applyItemMove(m: CourseMaterialDto, itemId: string, toSectionId: string, to: number): CourseMaterialDto {
  const source = m.sections.find((s) => s.items.some((i) => i.id === itemId));
  const item = source?.items.find((i) => i.id === itemId);
  if (!source || !item || !m.sections.some((s) => s.id === toSectionId)) return m;
  return {
    ...m,
    sections: m.sections.map((s) => {
      if (s.id !== toSectionId && s.id !== source.id) return s;
      const items = s.items.filter((i) => i.id !== itemId);
      if (s.id === toSectionId) items.splice(Math.max(0, Math.min(to, items.length)), 0, { ...item, sectionId: toSectionId });
      return { ...s, items: renumber(items) };
    }),
  };
}
```

`upload.ts`:

```ts
import { api } from '@/lib/api/client';
import type { MaterialItemDto, UploadTicket } from '@/lib/api/types';
import { contentTypeOf, titleFromFilename } from './files';

export interface UploadOptions { title?: string; onProgress?: (percent: number) => void; signal?: AbortSignal }

/** PUT directo a S3 con TODAS las cabeceras firmadas y progreso real (fetch no informa del progreso de subida). */
export function putWithProgress(url: string, headers: Record<string, string>, body: Blob, onProgress?: (percent: number) => void, signal?: AbortSignal): Promise<void> {
  return new Promise((resolve, reject) => {
    const xhr = new XMLHttpRequest();
    xhr.open('PUT', url);
    for (const [k, v] of Object.entries(headers)) xhr.setRequestHeader(k, v);
    xhr.upload.onprogress = (e) => { if (e.lengthComputable && onProgress) onProgress(Math.round((e.loaded / e.total) * 100)); };
    xhr.onload = () => (xhr.status >= 200 && xhr.status < 300 ? resolve() : reject(new Error(`upload failed: ${xhr.status}`)));
    xhr.onerror = () => reject(new Error('upload failed: network'));
    xhr.onabort = () => reject(new DOMException('Aborted', 'AbortError'));
    signal?.addEventListener('abort', () => xhr.abort(), { once: true });
    xhr.send(body);
  });
}

/** Ticket (permiso + cuota) → PUT a R2 → crear el ítem FILE (el backend hace HEAD y recomprueba la cuota). */
export async function uploadMaterialFile({ courseId, sectionId, file, title, onProgress, signal }: UploadOptions & { courseId: string; sectionId: string; file: File }): Promise<MaterialItemDto> {
  const enc = encodeURIComponent;
  const ticket = await api.post<UploadTicket>(`tenant/courses/${enc(courseId)}/material/uploads`, { filename: file.name, contentType: contentTypeOf(file), sizeBytes: file.size });
  onProgress?.(0);
  await putWithProgress(ticket.uploadUrl, ticket.headers, file, (p) => onProgress?.(Math.min(99, p)), signal);
  const created = await api.post<MaterialItemDto>(`tenant/sections/${enc(sectionId)}/items`, { kind: 'FILE', assetId: ticket.assetId, title: title?.trim() || titleFromFilename(file.name) });
  onProgress?.(100);
  return created;
}
```

`hooks.ts`:

```ts
'use client';
import { useQueryClient } from '@tanstack/react-query';
import { useMemo } from 'react';
import { api } from '@/lib/api/client';
import { useApiQuery } from '@/lib/api/hooks';
import type { CourseMaterialDto, MaterialItemDto, MaterialQuotaDto, MaterialSectionDto, PublicationStatus } from '@/lib/api/types';
import { applyItemMove, applySectionMove } from './outline';
import { uploadMaterialFile, type UploadOptions } from './upload';

export type MaterialView = 'editor' | 'student';
const enc = encodeURIComponent;

export const materialKey = (courseId: string, view: MaterialView) => ['material', courseId, view] as const;
export const materialQuotaKey = (courseId: string) => ['material-quota', courseId] as const;

export function useCourseMaterial(courseId: string, view: MaterialView) {
  return useApiQuery<CourseMaterialDto>(materialKey(courseId, view), `tenant/courses/${enc(courseId)}/material${view === 'student' ? '?view=student' : ''}`);
}

export function useMaterialQuota(courseId: string, enabled = true) {
  return useApiQuery<MaterialQuotaDto>(materialQuotaKey(courseId), `tenant/courses/${enc(courseId)}/material/quota`, { enabled });
}

/** URL firmada (10 min) del archivo de un ítem; `inline` solo se respeta para tipos seguros. */
export function fetchFileUrl(itemId: string, disposition: 'inline' | 'attachment'): Promise<string> {
  return api.get<{ url: string }>(`tenant/items/${enc(itemId)}/file?disposition=${disposition}`).then((r) => r.url);
}

/** Mutaciones del editor. Reordenar es optimista; todo refresca material y cuota al terminar (también si falla). */
export function useMaterialActions(courseId: string) {
  const qc = useQueryClient();
  return useMemo(() => {
    const refresh = () => Promise.all([qc.invalidateQueries({ queryKey: ['material', courseId] }), qc.invalidateQueries({ queryKey: materialQuotaKey(courseId) })]);
    async function run<T>(p: Promise<T>): Promise<T> {
      try { return await p; } finally { await refresh(); }
    }
    const optimistic = (update: (m: CourseMaterialDto) => CourseMaterialDto) =>
      qc.setQueryData<CourseMaterialDto>(materialKey(courseId, 'editor'), (m) => (m ? update(m) : m));
    const section = (id: string) => `tenant/sections/${enc(id)}`;
    const item = (id: string) => `tenant/items/${enc(id)}`;
    return {
      createSection: (title: string) => run(api.post<MaterialSectionDto>(`tenant/courses/${enc(courseId)}/sections`, { title })),
      renameSection: (id: string, title: string) => run(api.patch<MaterialSectionDto>(section(id), { title })),
      deleteSection: (id: string) => run(api.delete<void>(section(id))),
      moveSection: (id: string, position: number) => {
        optimistic((m) => applySectionMove(m, id, position));
        return run(api.post<MaterialSectionDto>(`${section(id)}/move`, { position }));
      },
      setSectionPublication: (id: string, status: PublicationStatus, publishAt: string | null = null) =>
        run(api.put<MaterialSectionDto>(`${section(id)}/publication`, { status, publishAt })),
      createLink: (sectionId: string, url: string, title?: string) =>
        run(api.post<MaterialItemDto>(`${section(sectionId)}/items`, { kind: 'LINK', url, title: title || null })),
      createYouTube: (sectionId: string, url: string, title?: string) =>
        run(api.post<MaterialItemDto>(`${section(sectionId)}/items`, { kind: 'VIDEO', url, title: title || null })),
      uploadFile: (sectionId: string, file: File, options: UploadOptions = {}) => run(uploadMaterialFile({ courseId, sectionId, file, ...options })),
      renameItem: (id: string, title: string) => run(api.patch<MaterialItemDto>(item(id), { title })),
      deleteItem: (id: string) => run(api.delete<void>(item(id))),
      moveItem: (id: string, sectionId: string, position: number) => {
        optimistic((m) => applyItemMove(m, id, sectionId, position));
        return run(api.post<MaterialItemDto>(`${item(id)}/move`, { sectionId, position }));
      },
      setItemPublication: (id: string, status: PublicationStatus, publishAt: string | null = null) =>
        run(api.put<MaterialItemDto>(`${item(id)}/publication`, { status, publishAt })),
    };
  }, [courseId, qc]);
}

export type MaterialActions = ReturnType<typeof useMaterialActions>;
```

`errors.ts`:

```ts
import { isApiError } from '@/lib/api/problem';
import { formatBytes } from '@/lib/utils/datetime';

type T = (key: string, values?: Record<string, string | number>) => string;

/** Traduce los errores del material (claves de `material.*`); el resto cae en el mensaje del backend o en `fallback`. */
export function materialErrorMessage(e: unknown, t: T, fallback: string): string {
  if (!isApiError(e)) return fallback;
  const extra = (e.problem ?? {}) as unknown as { availableBytes?: number; maxBytes?: number };
  switch (e.code) {
    case 'QUOTA_EXCEEDED': return t('quotaExceeded', { available: formatBytes(extra.availableBytes ?? 0) });
    case 'UPLOAD_TOO_LARGE': return t('fileTooLarge', { max: formatBytes(extra.maxBytes ?? 0) });
    case 'LINK_INVALID': return t('linkInvalid');
    case 'ASSET_INVALID': return t('fileTypeInvalid');
    case 'FORBIDDEN': return t('forbidden');
    case 'CONFLICT': return t('conflict');
    default: return e.message || fallback;
  }
}
```

- [ ] **Step 5: Textos (es/en)**

En `messages/es.json` añade `"tabContent": "Contenido"` dentro de `courses` y el espacio nuevo:

```json
"material": {
  "previewAsStudent": "Ver como estudiante",
  "addSection": "Nueva sección",
  "sectionDefaultTitle": "Sección {n}",
  "sectionsLabel": "Secciones del contenido",
  "itemsLabel": "Elementos de «{section}»",
  "sectionEmpty": "Esta sección está vacía. Usa Agregar para sumar archivos, enlaces o vídeos.",
  "emptyTitle": "Este curso aún no tiene contenido",
  "emptyBody": "Crea una sección y agrega archivos, enlaces o vídeos de YouTube.",
  "emptyStudentTitle": "Todavía no hay contenido",
  "emptyStudent": "Cuando el docente publique material lo verás aquí.",
  "loadError": "No se pudo cargar el contenido.",
  "add": "Agregar",
  "addMenuLabel": "Agregar a «{section}»",
  "addFile": "Archivo",
  "addLink": "Enlace o vídeo de YouTube",
  "rename": "Renombrar «{title}»",
  "titleLabel": "Título",
  "titleHelp": "Si lo dejas vacío usaremos el título del vídeo o el nombre del sitio.",
  "sectionActions": "Acciones de la sección «{title}»",
  "itemActions": "Acciones de «{title}»",
  "deleteSectionConfirm": "¿Eliminar la sección «{title}»?",
  "deleteSectionBody": "{count, plural, =0 {La sección está vacía.} one {También se eliminará # elemento.} other {También se eliminarán # elementos.}} Esta acción no se puede deshacer.",
  "deleteItemConfirm": "¿Eliminar «{title}»?",
  "deleteItemBody": "Si es un archivo, también se borra del almacenamiento. Esta acción no se puede deshacer.",
  "deleted": "Eliminado",
  "publish": "Publicar",
  "unpublish": "Pasar a borrador",
  "schedule": "Programar publicación…",
  "statusDRAFT": "Borrador",
  "statusPUBLISHED": "Publicado",
  "scheduledFor": "Se publica el {date}",
  "hiddenBySection": "Oculto: la sección está en borrador",
  "toastPublished": "Publicado: ya lo ven los estudiantes",
  "toastDraft": "Pasó a borrador",
  "toastScheduled": "Publicación programada",
  "scheduleTitle": "Programar publicación",
  "scheduleBody": "Los estudiantes lo verán automáticamente a partir de esa fecha.",
  "scheduleAt": "Fecha y hora",
  "scheduleConfirm": "Programar",
  "scheduleInvalid": "Elige una fecha y hora futuras.",
  "moveTo": "Mover a «{section}»",
  "dragHandle": "Reordenar «{title}»",
  "dndInstructions": "Pulsa Espacio para tomar el elemento, usa las flechas para moverlo y vuelve a pulsar Espacio para soltarlo. Escape cancela.",
  "dndGrabbed": "«{title}» tomado. Posición {position} de {total}.",
  "dndMoved": "«{title}»: posición {position} de {total}.",
  "dndDropped": "«{title}» soltado en la posición {position} de {total}.",
  "dndCancelled": "Movimiento de «{title}» cancelado.",
  "fileTitle": "Subir archivo",
  "fileBody": "PDF, Office, OpenDocument, texto, CSV, ZIP, audio o imágenes. Máximo {max} por archivo.",
  "fileLabel": "Archivo",
  "fileRequired": "Elige un archivo.",
  "fileUploading": "Subiendo… {percent} %",
  "fileTooLarge": "El archivo supera el máximo de {max}.",
  "fileVideo": "La biblioteca de vídeo llegará pronto. Mientras tanto, publica el vídeo en YouTube y pega el enlace.",
  "fileTypeInvalid": "Este tipo de archivo no está permitido.",
  "quotaExceeded": "No queda espacio suficiente: disponibles {available}.",
  "uploadFailed": "No se pudo subir el archivo. Inténtalo de nuevo.",
  "upload": "Subir",
  "linkTitle": "Agregar enlace",
  "linkBody": "Pega un enlace. Si es de YouTube se insertará el vídeo.",
  "linkUrl": "Dirección (URL)",
  "linkInvalid": "Escribe una dirección http o https válida.",
  "linkDetectedYouTube": "Vídeo de YouTube detectado",
  "linkDetectedLink": "Enlace externo",
  "created": "Agregado al curso",
  "quotaLabel": "Espacio de archivos de la institución",
  "quotaValue": "{used} de {limit}",
  "quotaWarning": "Queda poco espacio para archivos.",
  "quotaFull": "Se alcanzó la cuota de archivos: no se pueden subir más.",
  "kindPAGE": "Página",
  "kindFILE": "Archivo",
  "kindLINK": "Enlace",
  "kindVIDEO": "Vídeo",
  "search": "Buscar en el contenido",
  "searchEmpty": "Nada coincide con «{query}»",
  "itemCount": "{count, plural, =0 {Sin elementos} one {# elemento} other {# elementos}}",
  "backToList": "Volver al contenido",
  "viewerPosition": "{position} de {total}",
  "viewerNav": "Navegación entre elementos",
  "openLink": "Abrir enlace",
  "openLinkHint": "Se abre en una pestaña nueva.",
  "download": "Descargar",
  "noPreview": "Este archivo no se puede mostrar aquí. Descárgalo para abrirlo.",
  "videoTitle": "Vídeo: {title}",
  "pdfTitle": "Documento: {title}",
  "forbidden": "No tienes permiso para editar este contenido.",
  "conflict": "Otro cambio se cruzó con el tuyo. Vuelve a intentarlo."
}
```

En `messages/en.json` añade `"tabContent": "Content"` dentro de `courses` y:

```json
"material": {
  "previewAsStudent": "View as student",
  "addSection": "New section",
  "sectionDefaultTitle": "Section {n}",
  "sectionsLabel": "Content sections",
  "itemsLabel": "Items in “{section}”",
  "sectionEmpty": "This section is empty. Use Add to include files, links or videos.",
  "emptyTitle": "This course has no content yet",
  "emptyBody": "Create a section and add files, links or YouTube videos.",
  "emptyStudentTitle": "No content yet",
  "emptyStudent": "You will see the material here once your teacher publishes it.",
  "loadError": "The content could not be loaded.",
  "add": "Add",
  "addMenuLabel": "Add to “{section}”",
  "addFile": "File",
  "addLink": "Link or YouTube video",
  "rename": "Rename “{title}”",
  "titleLabel": "Title",
  "titleHelp": "Leave it empty to use the video title or the site name.",
  "sectionActions": "Actions for section “{title}”",
  "itemActions": "Actions for “{title}”",
  "deleteSectionConfirm": "Delete section “{title}”?",
  "deleteSectionBody": "{count, plural, =0 {The section is empty.} one {# item will also be deleted.} other {# items will also be deleted.}} This cannot be undone.",
  "deleteItemConfirm": "Delete “{title}”?",
  "deleteItemBody": "If it is a file, it is also removed from storage. This cannot be undone.",
  "deleted": "Deleted",
  "publish": "Publish",
  "unpublish": "Move to draft",
  "schedule": "Schedule publication…",
  "statusDRAFT": "Draft",
  "statusPUBLISHED": "Published",
  "scheduledFor": "Publishes on {date}",
  "hiddenBySection": "Hidden: the section is a draft",
  "toastPublished": "Published: students can see it now",
  "toastDraft": "Moved to draft",
  "toastScheduled": "Publication scheduled",
  "scheduleTitle": "Schedule publication",
  "scheduleBody": "Students will see it automatically from that date.",
  "scheduleAt": "Date and time",
  "scheduleConfirm": "Schedule",
  "scheduleInvalid": "Choose a future date and time.",
  "moveTo": "Move to “{section}”",
  "dragHandle": "Reorder “{title}”",
  "dndInstructions": "Press Space to pick up the item, use the arrow keys to move it and press Space again to drop it. Escape cancels.",
  "dndGrabbed": "“{title}” picked up. Position {position} of {total}.",
  "dndMoved": "“{title}”: position {position} of {total}.",
  "dndDropped": "“{title}” dropped at position {position} of {total}.",
  "dndCancelled": "Moving “{title}” was cancelled.",
  "fileTitle": "Upload file",
  "fileBody": "PDF, Office, OpenDocument, text, CSV, ZIP, audio or images. Up to {max} per file.",
  "fileLabel": "File",
  "fileRequired": "Choose a file.",
  "fileUploading": "Uploading… {percent} %",
  "fileTooLarge": "The file is larger than {max}.",
  "fileVideo": "The video library is coming soon. Meanwhile, publish the video on YouTube and paste the link.",
  "fileTypeInvalid": "This file type is not allowed.",
  "quotaExceeded": "Not enough space left: {available} available.",
  "uploadFailed": "The file could not be uploaded. Please try again.",
  "upload": "Upload",
  "linkTitle": "Add link",
  "linkBody": "Paste a link. YouTube links are embedded as videos.",
  "linkUrl": "Address (URL)",
  "linkInvalid": "Enter a valid http or https address.",
  "linkDetectedYouTube": "YouTube video detected",
  "linkDetectedLink": "External link",
  "created": "Added to the course",
  "quotaLabel": "Institution file storage",
  "quotaValue": "{used} of {limit}",
  "quotaWarning": "File storage is running low.",
  "quotaFull": "The file quota is full: no more uploads are possible.",
  "kindPAGE": "Page",
  "kindFILE": "File",
  "kindLINK": "Link",
  "kindVIDEO": "Video",
  "search": "Search the content",
  "searchEmpty": "Nothing matches “{query}”",
  "itemCount": "{count, plural, =0 {No items} one {# item} other {# items}}",
  "backToList": "Back to content",
  "viewerPosition": "{position} of {total}",
  "viewerNav": "Item navigation",
  "openLink": "Open link",
  "openLinkHint": "Opens in a new tab.",
  "download": "Download",
  "noPreview": "This file cannot be shown here. Download it to open it.",
  "videoTitle": "Video: {title}",
  "pdfTitle": "Document: {title}",
  "forbidden": "You are not allowed to edit this content.",
  "conflict": "Another change crossed yours. Please try again."
}
```

- [ ] **Step 6: Ejecutar y ver que pasa**

Run: `cd frontend && pnpm vitest run src/lib/material src/lib/i18n && pnpm typecheck`
Expected: PASS y `tsc` sin errores.

- [ ] **Step 7: Commit**

```bash
git add frontend/src/lib/api/types.ts frontend/src/lib/material frontend/messages/es.json frontend/messages/en.json
git commit -m "feat(frontend): tipos, utilidades, hooks y subida con progreso del material de curso

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 18: Componentes del sistema de diseño — `QuotaBar`, `InlineEditableText`, `CollapsibleSection`

**Files:**
- Create: `frontend/src/components/ui/{quota-bar,inline-editable-text,collapsible-section}.tsx`
- Modify: `frontend/src/components/ui/index.ts` (tres `export * from` al final)
- Modify: `frontend/src/design/registry.tsx` (demo `InlineEditDemo` junto a las demás demos; tres entradas en `GALLERY`)
- Create: `frontend/src/components/ui/__tests__/material-ui.test.tsx`

**Interfaces:**
- Consumes: `cn` (`lib/utils/cn`), `inputClassName` (`ui/input`), tokens `bg-accent`, `bg-status-warning`, `bg-status-danger`, `text-status-*-fg`, `focus-visible:focus-ring`, `h-control`, `h-control-sm`, `size-icon`, `size-icon-sm`.
- Produces:
  - `QuotaBar(props: { value: number; max: number; label: string; valueText: string; warningAt?: number; className?: string })`, `quotaTone(value: number, max: number, warningAt?: number): 'ok' | 'warning' | 'danger'`.
  - `InlineEditableText(props: { value: string; onSave: (next: string) => void | Promise<void>; editLabel: string; inputLabel: string; maxLength?: number; disabled?: boolean; className?: string; textClassName?: string })` — Enter guarda, Escape cancela, perder el foco guarda, vacío o igual no llama a `onSave`, el foco vuelve al botón.
  - `CollapsibleSection(props: { title: ReactNode; meta?: ReactNode; actions?: ReactNode; defaultOpen?: boolean; open?: boolean; onOpenChange?: (open: boolean) => void; headingLevel?: 2 | 3; children: ReactNode; className?: string })`.

- [ ] **Step 1: Escribir el test que falla**

`material-ui.test.tsx`:

```tsx
import { useState } from 'react';
import { CollapsibleSection, InlineEditableText, QuotaBar, quotaTone } from '@/components/ui';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, waitFor } from '@/test/render';

describe('QuotaBar', () => {
  it('exposes a labelled meter and changes tone at 80 % and 100 %', async () => {
    const { container } = render(<QuotaBar label="Espacio de archivos" value={1} max={5} valueText="1 GB de 5 GB" />);
    const meter = screen.getByRole('meter', { name: 'Espacio de archivos' });
    expect(meter).toHaveAttribute('aria-valuetext', '1 GB de 5 GB');
    expect(quotaTone(1, 5)).toBe('ok');
    expect(quotaTone(4, 5)).toBe('warning');
    expect(quotaTone(5, 5)).toBe('danger');
    expect(quotaTone(1, 0)).toBe('danger');
    await expectNoA11yViolations(container);
  });
});

function Editable({ onSave }: { onSave: (v: string) => Promise<void> }) {
  const [value, setValue] = useState('Unidad 1');
  return <InlineEditableText value={value} editLabel={`Renombrar «${value}»`} inputLabel="Título" onSave={async (v) => { await onSave(v); setValue(v); }} />;
}

describe('InlineEditableText', () => {
  it('renames with Enter and returns focus to the trigger', async () => {
    const onSave = vi.fn(async () => {});
    const { container } = render(<Editable onSave={onSave} />);
    await expectNoA11yViolations(container);
    await userEvent.click(screen.getByRole('button', { name: 'Renombrar «Unidad 1»' }));
    const input = screen.getByRole('textbox', { name: 'Título' });
    expect(input).toHaveFocus();
    await userEvent.clear(input);
    await userEvent.type(input, 'Bienvenida{Enter}');
    expect(onSave).toHaveBeenCalledWith('Bienvenida');
    await waitFor(() => expect(screen.getByRole('button', { name: 'Renombrar «Bienvenida»' })).toHaveFocus());
  });

  it('Escape cancels and empty or unchanged values are not saved', async () => {
    const onSave = vi.fn(async () => {});
    render(<Editable onSave={onSave} />);
    await userEvent.click(screen.getByRole('button', { name: 'Renombrar «Unidad 1»' }));
    await userEvent.type(screen.getByRole('textbox', { name: 'Título' }), ' cambio{Escape}');
    expect(screen.getByRole('button', { name: 'Renombrar «Unidad 1»' })).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: 'Renombrar «Unidad 1»' }));
    await userEvent.clear(screen.getByRole('textbox', { name: 'Título' }));
    await userEvent.keyboard('{Enter}');
    expect(onSave).not.toHaveBeenCalled();
  });

  it('keeps editing when saving fails', async () => {
    const onSave = vi.fn(async () => { throw new Error('409'); });
    render(<Editable onSave={onSave} />);
    await userEvent.click(screen.getByRole('button', { name: 'Renombrar «Unidad 1»' }));
    await userEvent.type(screen.getByRole('textbox', { name: 'Título' }), ' bis{Enter}');
    await waitFor(() => expect(screen.getByRole('textbox', { name: 'Título' })).toHaveFocus());
  });
});

describe('CollapsibleSection', () => {
  it('toggles a labelled region and hides closed content from assistive tech', async () => {
    const { container } = render(<CollapsibleSection title="Unidad 1" meta="3 elementos"><p>Lectura</p></CollapsibleSection>);
    const toggle = screen.getByRole('button', { name: 'Unidad 1' });
    expect(toggle).toHaveAttribute('aria-expanded', 'true');
    expect(screen.getByRole('region', { name: 'Unidad 1' })).toBeInTheDocument();
    await userEvent.click(toggle);
    expect(toggle).toHaveAttribute('aria-expanded', 'false');
    expect(screen.getByText('Lectura').closest('[inert]')).not.toBeNull();
    await expectNoA11yViolations(container);
  });
});
```

- [ ] **Step 2: Ejecutarlo y ver que falla**

Run: `cd frontend && pnpm vitest run src/components/ui/__tests__/material-ui.test.tsx`
Expected: FAIL — `QuotaBar` no se exporta de `@/components/ui` (`undefined is not a function` / elemento inválido).

- [ ] **Step 3: Implementación mínima**

`quota-bar.tsx`:

```tsx
import { cn } from '@/lib/utils/cn';

export interface QuotaBarProps { value: number; max: number; label: string; valueText: string; warningAt?: number; className?: string }

/** Uso frente a límite (spec §7: avisos al 80 % y al 100 %). */
export function quotaTone(value: number, max: number, warningAt = 0.8): 'ok' | 'warning' | 'danger' {
  if (max <= 0) return 'danger';
  const ratio = value / max;
  return ratio >= 1 ? 'danger' : ratio >= warningAt ? 'warning' : 'ok';
}

const BAR = { ok: 'bg-accent', warning: 'bg-status-warning', danger: 'bg-status-danger' } as const;
const TEXT = { ok: 'text-fg-muted', warning: 'text-status-warning-fg', danger: 'text-status-danger-fg' } as const;

export function QuotaBar({ value, max, label, valueText, warningAt = 0.8, className }: QuotaBarProps) {
  const tone = quotaTone(value, max, warningAt);
  const pct = max > 0 ? Math.min(100, Math.max(0, (value / max) * 100)) : 100;
  return (
    <div className={cn('grid gap-3', className)} data-tone={tone}>
      <div className="flex flex-wrap items-baseline justify-between gap-4 text-sm">
        <span className="font-medium text-fg-primary">{label}</span>
        <span className={cn('tabular-nums', TEXT[tone])}>{valueText}</span>
      </div>
      <div role="meter" aria-label={label} aria-valuemin={0} aria-valuemax={max} aria-valuenow={Math.min(value, max)} aria-valuetext={valueText}
        className="h-1.5 overflow-hidden rounded-full bg-fill-subtle-hover">
        <div className={cn('h-full rounded-full transition-[width] duration-300 ease-out motion-reduce:transition-none', BAR[tone])} style={{ width: `${pct}%` }} />
      </div>
    </div>
  );
}
```

`inline-editable-text.tsx`:

```tsx
'use client';
import { Pencil } from 'lucide-react';
import { useEffect, useRef, useState, type KeyboardEvent } from 'react';
import { cn } from '@/lib/utils/cn';
import { inputClassName } from './input';

export interface InlineEditableTextProps {
  value: string;
  onSave: (next: string) => void | Promise<void>;
  /** Nombre accesible del botón; debe contener el texto visible (WCAG 2.5.3), p. ej. «Renombrar «Unidad 1»». */
  editLabel: string;
  inputLabel: string;
  maxLength?: number;
  disabled?: boolean;
  className?: string;
  textClassName?: string;
}

/** Renombrar en línea (spec §6): clic → campo; Enter o perder el foco guarda, Escape cancela; el foco vuelve al botón. */
export function InlineEditableText({ value, onSave, editLabel, inputLabel, maxLength = 255, disabled, className, textClassName }: InlineEditableTextProps) {
  const [editing, setEditing] = useState(false);
  const [draft, setDraft] = useState(value);
  const [saving, setSaving] = useState(false);
  const input = useRef<HTMLInputElement>(null);
  const trigger = useRef<HTMLButtonElement>(null);
  const finishing = useRef(false);
  const returnFocus = useRef(false);

  useEffect(() => {
    if (editing) { input.current?.focus(); input.current?.select(); }
    else if (returnFocus.current) { returnFocus.current = false; trigger.current?.focus(); }
  }, [editing]);

  const start = () => {
    if (disabled) return;
    finishing.current = false;
    setDraft(value);
    setEditing(true);
  };

  const finish = async (commit: boolean) => {
    if (finishing.current) return;
    finishing.current = true;
    const next = draft.trim();
    if (!commit || !next || next === value) {
      returnFocus.current = true;
      setEditing(false);
      return;
    }
    setSaving(true);
    try {
      await onSave(next);
      returnFocus.current = true;
      setEditing(false);
    } catch {
      finishing.current = false;          // el llamador ya avisó del error: se sigue editando
      input.current?.focus();
    } finally {
      setSaving(false);
    }
  };

  const onKeyDown = (e: KeyboardEvent<HTMLInputElement>) => {
    if (e.key === 'Enter') { e.preventDefault(); void finish(true); }
    else if (e.key === 'Escape') { e.preventDefault(); e.stopPropagation(); void finish(false); }
  };

  if (editing) {
    return (
      <input ref={input} aria-label={inputLabel} value={draft} maxLength={maxLength} disabled={saving} aria-busy={saving}
        onChange={(e) => setDraft(e.target.value)} onKeyDown={onKeyDown} onBlur={() => void finish(true)}
        className={cn(inputClassName, 'h-control-sm', className)} />
    );
  }
  return (
    <button ref={trigger} type="button" onClick={start} disabled={disabled} aria-label={editLabel} title={editLabel}
      className={cn('group inline-flex min-w-0 max-w-full items-center gap-3 rounded-sm text-left text-fg-primary transition-colors duration-150 hover:text-fg-link focus-visible:focus-ring disabled:cursor-default disabled:hover:text-fg-primary', className)}>
      <span className={cn('truncate', textClassName)}>{value}</span>
      {disabled ? null : <Pencil aria-hidden strokeWidth={1.75} className="size-icon-sm shrink-0 text-fg-subtle opacity-0 transition-opacity duration-150 group-hover:opacity-100 group-focus-visible:opacity-100 motion-reduce:transition-none" />}
    </button>
  );
}
```

`collapsible-section.tsx`:

```tsx
'use client';
import { ChevronDown } from 'lucide-react';
import { useId, useState, type ReactNode } from 'react';
import { cn } from '@/lib/utils/cn';

export interface CollapsibleSectionProps {
  title: ReactNode; meta?: ReactNode; actions?: ReactNode; defaultOpen?: boolean; open?: boolean;
  onOpenChange?: (open: boolean) => void; headingLevel?: 2 | 3; children: ReactNode; className?: string;
}

/** Sección plegable (patrón acordeón: botón dentro del encabezado + región). Cerrada, su contenido queda `inert`. */
export function CollapsibleSection({ title, meta, actions, defaultOpen = true, open: controlled, onOpenChange, headingLevel = 3, children, className }: CollapsibleSectionProps) {
  const [inner, setInner] = useState(defaultOpen);
  const open = controlled ?? inner;
  const id = useId();
  const Heading = headingLevel === 2 ? 'h2' : 'h3';
  const toggle = () => {
    const next = !open;
    if (controlled === undefined) setInner(next);
    onOpenChange?.(next);
  };
  return (
    <section className={cn('rounded-xl border border-border-subtle bg-bg-surface', className)}>
      <div className="flex items-center gap-4 px-6 py-4">
        <Heading className="min-w-0 flex-1 text-base font-semibold tracking-tight text-fg-primary">
          <button type="button" id={`${id}-title`} aria-expanded={open} aria-controls={`${id}-panel`} onClick={toggle}
            className="flex h-control w-full items-center gap-4 rounded-md text-left focus-visible:focus-ring">
            <ChevronDown aria-hidden strokeWidth={1.75}
              className={cn('size-icon shrink-0 text-fg-muted transition-transform duration-200 ease-out motion-reduce:transition-none', open ? 'rotate-0' : '-rotate-90')} />
            <span className="min-w-0 flex-1 truncate">{title}</span>
          </button>
        </Heading>
        {meta ? <div className="shrink-0 text-sm text-fg-muted">{meta}</div> : null}
        {actions ? <div className="flex shrink-0 items-center gap-2">{actions}</div> : null}
      </div>
      <div id={`${id}-panel`} role="region" aria-labelledby={`${id}-title`} inert={!open}
        className={cn('grid transition-[grid-template-rows] duration-200 ease-out motion-reduce:transition-none', open ? 'grid-rows-[1fr]' : 'grid-rows-[0fr]')}>
        <div className="min-h-0 overflow-hidden"><div className="px-6 pb-6">{children}</div></div>
      </div>
    </section>
  );
}
```

`ui/index.ts`, al final:

```ts
export * from './quota-bar';
export * from './inline-editable-text';
export * from './collapsible-section';
```

`design/registry.tsx`: añade la demo (junto a `SwitchDemo`):

```tsx
function InlineEditDemo() {
  const [value, setValue] = useState('Unidad 1 · Introducción');
  return (
    <Stack>
      <UI.InlineEditableText value={value} onSave={setValue} editLabel={`Renombrar «${value}»`} inputLabel="Título" />
      <UI.InlineEditableText value="Sin permiso de edición" onSave={() => {}} editLabel="Sin permiso de edición" inputLabel="Título" disabled />
    </Stack>
  );
}
```

y en `GALLERY` (grupo `Formularios`, `Datos` y `Superficies`):

```tsx
  { group: 'Formularios', name: 'InlineEditableText', render: () => <InlineEditDemo /> },
```

```tsx
  { group: 'Datos', name: 'QuotaBar', render: () => (
    <Stack>
      <UI.QuotaBar label="Espacio de archivos" value={1.2} max={5} valueText="1,2 GB de 5 GB" />
      <UI.QuotaBar label="Casi lleno" value={4.3} max={5} valueText="4,3 GB de 5 GB" />
      <UI.QuotaBar label="Cuota alcanzada" value={5} max={5} valueText="5 GB de 5 GB" />
    </Stack>
  ) },
```

```tsx
  { group: 'Superficies', name: 'CollapsibleSection', render: () => (
    <div className="grid max-w-xl gap-5">
      <UI.CollapsibleSection title="Unidad 1 · Introducción" meta="3 elementos"><p className="text-sm text-fg-muted">Lecturas y vídeos de la semana.</p></UI.CollapsibleSection>
      <UI.CollapsibleSection title="Unidad 2 · Plegada" meta="Vacía" defaultOpen={false}><p className="text-sm text-fg-muted">Sin contenido.</p></UI.CollapsibleSection>
    </div>
  ) },
```

- [ ] **Step 4: Ejecutar y ver que pasa**

Run: `cd frontend && pnpm vitest run src/components/ui src/design && pnpm lint`
Expected: PASS (incluido `registry.test.tsx`: los tres componentes tienen entrada) y ESLint sin errores.

- [ ] **Step 5: Commit**

```bash
git add frontend/src/components/ui frontend/src/design/registry.tsx
git commit -m "feat(frontend): QuotaBar, InlineEditableText y CollapsibleSection en el sistema de diseño

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 19: Componente `SortableList` (arrastrar y soltar + teclado + anuncios)

**Files:**
- Create: `frontend/src/components/ui/sortable-list.tsx`
- Modify: `frontend/src/components/ui/index.ts` (`export * from './sortable-list';`)
- Modify: `frontend/src/design/registry.tsx` (demo `SortableDemo` y entrada `SortableList` en el grupo `Datos`)
- Create: `frontend/src/components/ui/__tests__/sortable-list.test.tsx`

**Interfaces:**
- Consumes: `IconButton` (`ui/icon-button`), `cn`.
- Produces:
  - `interface SortableLabels { handle(title: string): string; grabbed(title: string, position: number, total: number): string; moved(…): string; dropped(…): string; cancelled(title: string): string; instructions: string }`.
  - `SortableList<T extends { id: string }>(props: { listId: string; group: string; items: readonly T[]; getTitle: (item: T) => string; renderItem: (item: T, handle: ReactNode) => ReactNode; onMove: (itemId: string, toListId: string, toIndex: number) => void; labels: SortableLabels; ariaLabel: string; disabled?: boolean; empty?: ReactNode; className?: string })`.
  - `sortableMime(group: string): string` (`application/x-aulas-sortable-<group>`): solo las listas del mismo `group` aceptan el arrastre (las secciones no aceptan ítems y viceversa); entre listas del mismo grupo se puede mover (ítems entre secciones).
  - Teclado en el asa: Espacio/Intro toma y suelta, ↑/↓ mueve (vista previa local), Escape cancela; `onMove` se llama una sola vez al soltar si cambió la posición; anuncios en una región `aria-live="assertive"`.

- [ ] **Step 1: Escribir el test que falla**

```tsx
import { useState } from 'react';
import { SortableList, sortableMime, type SortableLabels } from '@/components/ui';
import { expectNoA11yViolations } from '@/test/a11y';
import { fireEvent, renderWithProviders as render, screen, userEvent } from '@/test/render';

const labels: SortableLabels = {
  handle: (t) => `Reordenar «${t}»`,
  grabbed: (t, p, n) => `«${t}» tomado. Posición ${p} de ${n}.`,
  moved: (t, p, n) => `«${t}»: posición ${p} de ${n}.`,
  dropped: (t, p, n) => `«${t}» soltado en la posición ${p} de ${n}.`,
  cancelled: (t) => `Movimiento de «${t}» cancelado.`,
  instructions: 'Espacio para tomar, flechas para mover.',
};
const initial = [{ id: 'a', title: 'Alfa' }, { id: 'b', title: 'Beta' }, { id: 'c', title: 'Gamma' }];

function List({ onMove }: { onMove: (id: string, list: string, to: number) => void }) {
  return (
    <SortableList listId="s1" group="items" items={initial} getTitle={(i) => i.title} labels={labels} ariaLabel="Elementos" onMove={onMove}
      renderItem={(item, handle) => <div className="flex items-center gap-4">{handle}<span>{item.title}</span></div>} />
  );
}

describe('SortableList', () => {
  it('reorders with the keyboard, announcing each step, and moves once on drop', async () => {
    const onMove = vi.fn();
    const { container } = render(<List onMove={onMove} />);
    await expectNoA11yViolations(container);
    const handle = screen.getByRole('button', { name: 'Reordenar «Beta»' });
    handle.focus();
    await userEvent.keyboard(' ');
    expect(screen.getByText('«Beta» tomado. Posición 2 de 3.')).toBeInTheDocument();
    await userEvent.keyboard('{ArrowUp}');
    expect(screen.getByText('«Beta»: posición 1 de 3.')).toBeInTheDocument();
    expect(screen.getAllByRole('listitem').map((li) => li.textContent)).toEqual(['Beta', 'Alfa', 'Gamma']);
    expect(screen.getByRole('button', { name: 'Reordenar «Beta»' })).toHaveFocus();
    expect(onMove).not.toHaveBeenCalled();
    await userEvent.keyboard(' ');
    expect(onMove).toHaveBeenCalledWith('b', 's1', 0);
    expect(screen.getByText('«Beta» soltado en la posición 1 de 3.')).toBeInTheDocument();
  });

  it('Escape restores the original order without moving', async () => {
    const onMove = vi.fn();
    render(<List onMove={onMove} />);
    screen.getByRole('button', { name: 'Reordenar «Alfa»' }).focus();
    await userEvent.keyboard(' {ArrowDown}{ArrowDown}{Escape}');
    expect(screen.getAllByRole('listitem').map((li) => li.textContent)).toEqual(['Alfa', 'Beta', 'Gamma']);
    expect(screen.getByText('Movimiento de «Alfa» cancelado.')).toBeInTheDocument();
    expect(onMove).not.toHaveBeenCalled();
  });

  it('accepts drops only from its own group, including from other lists', () => {
    const onMove = vi.fn();
    render(<List onMove={onMove} />);
    const target = screen.getAllByRole('listitem')[0]!;
    const transfer = (group: string, payload: object) => ({ types: [sortableMime(group)], getData: () => JSON.stringify(payload), dropEffect: 'none' });
    fireEvent.dragOver(target, { dataTransfer: transfer('items', { id: 'x', from: 's2' }) });
    fireEvent.drop(target, { dataTransfer: transfer('items', { id: 'x', from: 's2' }) });
    expect(onMove).toHaveBeenCalledWith('x', 's1', 1);        // jsdom: rect de alto 0 → «debajo» del primero
    onMove.mockClear();
    fireEvent.drop(target, { dataTransfer: { types: [sortableMime('sections')], getData: () => JSON.stringify({ id: 'z', from: 'secs' }) } });
    expect(onMove).not.toHaveBeenCalled();
  });

  it('renders the empty state as a drop target', () => {
    function Empty() {
      const [items] = useState<{ id: string; title: string }[]>([]);
      return <SortableList listId="s9" group="items" items={items} getTitle={(i) => i.title} labels={labels} ariaLabel="Vacía" onMove={() => {}}
        renderItem={(i) => <span>{i.title}</span>} empty={<p>Nada aún</p>} />;
    }
    render(<Empty />);
    expect(screen.getByText('Nada aún')).toBeInTheDocument();
  });
});
```

- [ ] **Step 2: Ejecutarlo y ver que falla**

Run: `cd frontend && pnpm vitest run src/components/ui/__tests__/sortable-list.test.tsx`
Expected: FAIL — `sortableMime is not a function` (no existe el componente).

- [ ] **Step 3: Implementación mínima**

`sortable-list.tsx`:

```tsx
'use client';
import { GripVertical } from 'lucide-react';
import { useEffect, useId, useRef, useState, type DragEvent, type KeyboardEvent, type ReactNode } from 'react';
import { cn } from '@/lib/utils/cn';
import { IconButton } from './icon-button';

export interface SortableLabels {
  handle: (title: string) => string;
  grabbed: (title: string, position: number, total: number) => string;
  moved: (title: string, position: number, total: number) => string;
  dropped: (title: string, position: number, total: number) => string;
  cancelled: (title: string) => string;
  instructions: string;
}

export interface SortableListProps<T extends { id: string }> {
  listId: string;
  /** Solo se aceptan arrastres del mismo grupo (p. ej. «sections» o «items»). */
  group: string;
  items: readonly T[];
  getTitle: (item: T) => string;
  renderItem: (item: T, handle: ReactNode) => ReactNode;
  onMove: (itemId: string, toListId: string, toIndex: number) => void;
  labels: SortableLabels;
  ariaLabel: string;
  disabled?: boolean;
  empty?: ReactNode;
  className?: string;
}

export const sortableMime = (group: string) => `application/x-aulas-sortable-${group.toLowerCase()}`;

function reorder<T>(list: readonly T[], from: number, to: number): T[] {
  const next = list.slice();
  const [moved] = next.splice(from, 1);
  next.splice(to, 0, moved as T);
  return next;
}

/**
 * Lista reordenable accesible: arrastre nativo (también entre listas del mismo grupo) y teclado en el asa con vista previa
 * local, anuncio en vivo y una sola llamada a `onMove` al soltar. Sin dependencias (presupuesto de bundle).
 */
export function SortableList<T extends { id: string }>({ listId, group, items, getTitle, renderItem, onMove, labels, ariaLabel, disabled, empty, className }: SortableListProps<T>) {
  const [grabbed, setGrabbed] = useState<{ id: string; from: number; index: number } | null>(null);
  const [armed, setArmed] = useState<string | null>(null);
  const [dragging, setDragging] = useState<string | null>(null);
  const [dropIndex, setDropIndex] = useState<number | null>(null);
  const [announcement, setAnnouncement] = useState('');
  const handles = useRef(new Map<string, HTMLButtonElement>());
  const hintId = useId();
  const mime = sortableMime(group);
  const order = grabbed ? reorder(items, grabbed.from, grabbed.index) : items;

  useEffect(() => { if (grabbed) handles.current.get(grabbed.id)?.focus(); }, [grabbed]);

  const onHandleKey = (e: KeyboardEvent<HTMLButtonElement>, item: T, index: number) => {
    const total = items.length;
    const title = getTitle(item);
    if (e.key === ' ' || e.key === 'Enter') {
      e.preventDefault();
      if (!grabbed) {
        setGrabbed({ id: item.id, from: index, index });
        setAnnouncement(labels.grabbed(title, index + 1, total));
      } else {
        const g = grabbed;
        setGrabbed(null);
        setAnnouncement(labels.dropped(title, g.index + 1, total));
        if (g.index !== g.from) onMove(g.id, listId, g.index);
      }
      return;
    }
    if (!grabbed) return;
    if (e.key === 'ArrowUp' || e.key === 'ArrowDown') {
      e.preventDefault();
      const next = Math.max(0, Math.min(total - 1, grabbed.index + (e.key === 'ArrowUp' ? -1 : 1)));
      if (next !== grabbed.index) {
        setGrabbed({ ...grabbed, index: next });
        setAnnouncement(labels.moved(title, next + 1, total));
      }
    } else if (e.key === 'Escape') {
      e.preventDefault();
      setGrabbed(null);
      setAnnouncement(labels.cancelled(title));
    }
  };

  const accepts = (e: DragEvent) => Array.from(e.dataTransfer?.types ?? []).includes(mime);
  const indexAt = (e: DragEvent<HTMLElement>, index: number) => {
    const r = e.currentTarget.getBoundingClientRect();
    return e.clientY < r.top + r.height / 2 ? index : index + 1;
  };
  const onDragOver = (e: DragEvent<HTMLElement>, index: number) => {
    if (disabled || !accepts(e)) return;
    e.preventDefault();
    e.stopPropagation();
    e.dataTransfer.dropEffect = 'move';
    setDropIndex(indexAt(e, index));
  };
  const onDrop = (e: DragEvent<HTMLElement>, index: number) => {
    if (disabled || !accepts(e)) return;
    e.preventDefault();
    e.stopPropagation();
    setDropIndex(null);
    setDragging(null);
    const raw = e.dataTransfer.getData(mime);
    if (!raw) return;
    const { id, from } = JSON.parse(raw) as { id: string; from: string };
    let to = items.length === 0 ? 0 : indexAt(e, index);
    if (from === listId) {
      const current = items.findIndex((x) => x.id === id);
      if (current < to) to -= 1;
      if (current === to) return;
    }
    onMove(id, listId, to);
  };

  return (
    <>
      <p id={hintId} className="sr-only">{labels.instructions}</p>
      <ul aria-label={ariaLabel} className={cn('grid gap-2', className)}
        onDragOver={items.length === 0 ? (e) => onDragOver(e, 0) : undefined}
        onDrop={items.length === 0 ? (e) => onDrop(e, 0) : undefined}
        onDragLeave={() => setDropIndex(null)}>
        {order.length === 0 && empty ? <li className="list-none">{empty}</li> : null}
        {order.map((item, index) => {
          const title = getTitle(item);
          const isGrabbed = grabbed?.id === item.id;
          const handle = disabled ? null : (
            <IconButton ref={(el) => { if (el) handles.current.set(item.id, el); else handles.current.delete(item.id); }}
              label={labels.handle(title)} variant="ghost" size="sm" aria-pressed={isGrabbed} aria-describedby={hintId}
              onKeyDown={(e) => onHandleKey(e, item, index)} onPointerDown={() => setArmed(item.id)}
              className="cursor-grab touch-none active:cursor-grabbing">
              <GripVertical aria-hidden strokeWidth={1.75} />
            </IconButton>
          );
          return (
            <li key={item.id} data-state={isGrabbed ? 'grabbed' : dragging === item.id ? 'dragging' : 'idle'}
              draggable={!disabled && armed === item.id}
              onDragStart={(e) => {
                e.dataTransfer.effectAllowed = 'move';
                e.dataTransfer.setData(mime, JSON.stringify({ id: item.id, from: listId }));
                setDragging(item.id);
              }}
              onDragEnd={() => { setArmed(null); setDragging(null); setDropIndex(null); }}
              onDragOver={(e) => onDragOver(e, index)} onDrop={(e) => onDrop(e, index)}
              className={cn('relative list-none rounded-lg transition-[box-shadow,opacity] duration-150 ease-out motion-reduce:transition-none',
                isGrabbed && 'shadow-md ring-2 ring-accent', dragging === item.id && 'opacity-50')}>
              {dropIndex === index ? <span aria-hidden className="pointer-events-none absolute inset-x-0 top-0 h-0.5 rounded-full bg-accent" /> : null}
              {renderItem(item, handle)}
              {dropIndex === index + 1 && index === order.length - 1 ? <span aria-hidden className="pointer-events-none absolute inset-x-0 bottom-0 h-0.5 rounded-full bg-accent" /> : null}
            </li>
          );
        })}
      </ul>
      <div aria-live="assertive" aria-atomic="true" className="sr-only">{announcement}</div>
    </>
  );
}
```

`ui/index.ts`: `export * from './sortable-list';`

`design/registry.tsx`, demo e entrada (grupo `Datos`):

```tsx
function SortableDemo() {
  const [items, setItems] = useState([{ id: '1', title: 'Bienvenida' }, { id: '2', title: 'Guía de estudio' }, { id: '3', title: 'Clase grabada' }]);
  const labels: UI.SortableLabels = {
    handle: (t) => `Reordenar «${t}»`, grabbed: (t, p, n) => `«${t}» tomado. Posición ${p} de ${n}.`,
    moved: (t, p, n) => `«${t}»: posición ${p} de ${n}.`, dropped: (t, p, n) => `«${t}» soltado en la posición ${p} de ${n}.`,
    cancelled: (t) => `Movimiento de «${t}» cancelado.`, instructions: 'Espacio para tomar, flechas para mover, Espacio para soltar.',
  };
  return (
    <div className="max-w-md">
      <UI.SortableList listId="demo" group="demo" items={items} getTitle={(i) => i.title} labels={labels} ariaLabel="Elementos de ejemplo"
        onMove={(id, _list, to) => setItems((xs) => { const from = xs.findIndex((x) => x.id === id); const next = xs.slice(); const [m] = next.splice(from, 1); next.splice(to, 0, m!); return next; })}
        renderItem={(item, handle) => <div className="flex items-center gap-4 rounded-lg border border-border-subtle bg-bg-surface px-4 py-3 text-sm">{handle}{item.title}</div>} />
    </div>
  );
}
```

```tsx
  { group: 'Datos', name: 'SortableList', render: () => <SortableDemo /> },
```

- [ ] **Step 4: Ejecutar y ver que pasa**

Run: `cd frontend && pnpm vitest run src/components/ui src/design && pnpm lint && pnpm typecheck`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add frontend/src/components/ui frontend/src/design/registry.tsx
git commit -m "feat(frontend): SortableList accesible con arrastre entre listas y reordenación por teclado

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 20: Pestaña «Contenido» del docente — secciones

**Files:**
- Create: `frontend/src/app/tenant/(app)/courses/[id]/content/{sort-labels.ts,status-badge.tsx,schedule-dialog.tsx,publication-menu.tsx,section-panel.tsx,content-editor.tsx}`
- Create: `frontend/src/app/tenant/(app)/courses/[id]/content/content-editor.test.tsx`

**Interfaces:**
- Consumes: `useCourseMaterial`, `useMaterialActions`, `MaterialActions` (Task 17); `materialErrorMessage` (Task 17); `SortableList`, `SortableLabels`, `InlineEditableText` (Tasks 18-19); `Alert`, `AlertDialog`, `AlertDialogContent`, `Badge`, `Button`, `Card`, `Dialog`, `DialogContent`, `DialogFooter`, `DropdownMenu*`, `EmptyState`, `Field`, `IconButton`, `Input`, `Skeleton`, `useToast`; `toIsoOrNull`, `toLocalInput` (`lib/utils/datetime`).
- Produces:
  - `useSortLabels(): SortableLabels` (claves `material.dragHandle`, `dndGrabbed`, `dndMoved`, `dndDropped`, `dndCancelled`, `dndInstructions`).
  - `StatusBadge({ status, publishAt })`.
  - `ScheduleDialog({ open, onOpenChange, onSubmit: (iso: string) => Promise<unknown>, initial: string | null })`.
  - `PublicationMenu({ label, status, publishAt, onChange: (status, publishAt) => Promise<unknown>, onError, children? })` — Publicar / Pasar a borrador / Programar… + acciones extra (`children`).
  - `SectionPanel({ section, handle, actions, onError, headerExtra?, children })`.
  - `ContentEditor({ courseId })` — editor en el sitio; la Task 21 le añade ítems, «Agregar» y la barra de cuota.

- [ ] **Step 1: Escribir el test que falla**

`content-editor.test.tsx`:

```tsx
import type { CourseMaterialDto, MaterialSectionDto } from '@/lib/api/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { fireEvent, renderWithProviders as render, screen, userEvent, waitFor } from '@/test/render';
import { ContentEditor } from './content-editor';

type Call = { url: string; method: string; body?: unknown };
const section = (id: string, title: string, position: number): MaterialSectionDto => ({
  id, title, summary: '', position, status: 'DRAFT', publishAt: null, visibleToStudents: false, items: [],
});

function mockApi(material: CourseMaterialDto, calls: Call[]) {
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
    const url = String(input);
    const method = init?.method ?? 'GET';
    calls.push({ url, method, body: init?.body ? JSON.parse(String(init.body)) : undefined });
    if (method === 'GET' && url.endsWith('/material')) return Response.json(material);
    if (method === 'GET' && url.endsWith('/material/quota')) return Response.json({ fileBytesUsed: 0, fileBytesLimit: 100, maxFileBytes: 10 });
    if (method === 'DELETE') return new Response(null, { status: 204 });
    return Response.json({}, { status: method === 'POST' ? 201 : 200 });
  });
}

describe('ContentEditor — secciones', () => {
  beforeEach(() => vi.restoreAllMocks());

  it('shows the empty state and creates the first section', async () => {
    const calls: Call[] = [];
    mockApi({ courseId: 'c1', canEdit: true, sections: [] }, calls);
    const { container } = render(<ContentEditor courseId="c1" />);
    expect(await screen.findByText('Este curso aún no tiene contenido')).toBeInTheDocument();
    await expectNoA11yViolations(container);
    await userEvent.click(screen.getByRole('button', { name: 'Nueva sección' }));
    await waitFor(() => expect(calls).toContainEqual({ url: '/bff/tenant/courses/c1/sections', method: 'POST', body: { title: 'Sección 1' } }));
  });

  it('renames inline, publishes from the menu and reorders with the keyboard', async () => {
    const calls: Call[] = [];
    mockApi({ courseId: 'c1', canEdit: true, sections: [section('s1', 'Unidad 1', 0), section('s2', 'Unidad 2', 1)] }, calls);
    const { container } = render(<ContentEditor courseId="c1" />);
    await userEvent.click(await screen.findByRole('button', { name: 'Renombrar «Unidad 1»' }));
    const input = screen.getByRole('textbox', { name: 'Título' });
    await userEvent.clear(input);
    await userEvent.type(input, 'Bienvenida{Enter}');
    await waitFor(() => expect(calls).toContainEqual({ url: '/bff/tenant/sections/s1', method: 'PATCH', body: { title: 'Bienvenida' } }));

    await userEvent.click(screen.getByRole('button', { name: 'Acciones de la sección «Unidad 2»' }));
    await userEvent.click(await screen.findByRole('menuitem', { name: 'Publicar' }));
    await waitFor(() => expect(calls).toContainEqual({ url: '/bff/tenant/sections/s2/publication', method: 'PUT', body: { status: 'PUBLISHED', publishAt: null } }));
    expect(await screen.findByText('Publicado: ya lo ven los estudiantes')).toBeInTheDocument();

    screen.getByRole('button', { name: 'Reordenar «Unidad 2»' }).focus();
    await userEvent.keyboard(' {ArrowUp} ');
    await waitFor(() => expect(calls).toContainEqual({ url: '/bff/tenant/sections/s2/move', method: 'POST', body: { position: 0 } }));
    await expectNoA11yViolations(container);
  });

  it('schedules only in the future', async () => {
    const calls: Call[] = [];
    mockApi({ courseId: 'c1', canEdit: true, sections: [section('s1', 'Unidad 1', 0)] }, calls);
    render(<ContentEditor courseId="c1" />);
    await userEvent.click(await screen.findByRole('button', { name: 'Acciones de la sección «Unidad 1»' }));
    await userEvent.click(await screen.findByRole('menuitem', { name: 'Programar publicación…' }));
    const dialog = await screen.findByRole('dialog', { name: 'Programar publicación' });
    const when = screen.getByLabelText(/Fecha y hora/);
    fireEvent.change(when, { target: { value: '2001-01-01T10:00' } });
    await userEvent.click(screen.getByRole('button', { name: 'Programar' }));
    expect(await screen.findByText('Elige una fecha y hora futuras.')).toBeInTheDocument();
    fireEvent.change(when, { target: { value: '2099-01-01T10:00' } });
    await userEvent.click(screen.getByRole('button', { name: 'Programar' }));
    await waitFor(() => expect(calls.find((c) => c.url === '/bff/tenant/sections/s1/publication')?.body).toMatchObject({ status: 'SCHEDULED' }));
    await waitFor(() => expect(dialog).not.toBeInTheDocument());
  });

  it('deletes a section after confirming', async () => {
    const calls: Call[] = [];
    mockApi({ courseId: 'c1', canEdit: true, sections: [section('s1', 'Unidad 1', 0)] }, calls);
    render(<ContentEditor courseId="c1" />);
    await userEvent.click(await screen.findByRole('button', { name: 'Acciones de la sección «Unidad 1»' }));
    await userEvent.click(await screen.findByRole('menuitem', { name: 'Eliminar' }));
    await userEvent.click(await screen.findByRole('button', { name: 'Eliminar' }));
    await waitFor(() => expect(calls).toContainEqual({ url: '/bff/tenant/sections/s1', method: 'DELETE', body: undefined }));
  });
});
```

- [ ] **Step 2: Ejecutarlo y ver que falla**

Run: `cd frontend && pnpm vitest run "src/app/tenant/(app)/courses/[id]/content"`
Expected: FAIL — `Failed to resolve import "./content-editor"`.

- [ ] **Step 3: Implementación mínima**

`sort-labels.ts`:

```ts
'use client';
import { useTranslations } from 'next-intl';
import { useMemo } from 'react';
import type { SortableLabels } from '@/components/ui';

export function useSortLabels(): SortableLabels {
  const t = useTranslations('material');
  return useMemo(() => ({
    handle: (title: string) => t('dragHandle', { title }),
    grabbed: (title: string, position: number, total: number) => t('dndGrabbed', { title, position, total }),
    moved: (title: string, position: number, total: number) => t('dndMoved', { title, position, total }),
    dropped: (title: string, position: number, total: number) => t('dndDropped', { title, position, total }),
    cancelled: (title: string) => t('dndCancelled', { title }),
    instructions: t('dndInstructions'),
  }), [t]);
}
```

`status-badge.tsx`:

```tsx
'use client';
import { useFormatter, useTranslations } from 'next-intl';
import { Badge } from '@/components/ui';
import type { PublicationStatus } from '@/lib/api/types';

export function StatusBadge({ status, publishAt }: { status: PublicationStatus; publishAt: string | null }) {
  const t = useTranslations('material');
  const f = useFormatter();
  if (status === 'PUBLISHED') return <Badge tone="success" dot>{t('statusPUBLISHED')}</Badge>;
  if (status === 'SCHEDULED') {
    const date = publishAt ? f.dateTime(new Date(publishAt), { dateStyle: 'medium', timeStyle: 'short' }) : '';
    return <Badge tone="info" dot>{t('scheduledFor', { date })}</Badge>;
  }
  return <Badge tone="neutral" dot>{t('statusDRAFT')}</Badge>;
}
```

`schedule-dialog.tsx` (el formulario se monta al abrir: su estado empieza siempre desde `initial`):

```tsx
'use client';
import { useTranslations } from 'next-intl';
import { useId, useState, type FormEvent } from 'react';
import { Button, Dialog, DialogContent, DialogFooter, Field, Input } from '@/components/ui';
import { toIsoOrNull, toLocalInput } from '@/lib/utils/datetime';

export function ScheduleDialog({ open, onOpenChange, onSubmit, initial }: { open: boolean; onOpenChange: (open: boolean) => void; onSubmit: (iso: string) => Promise<unknown>; initial: string | null }) {
  const t = useTranslations('material');
  const tc = useTranslations('common');
  return (
    <Dialog open={open} onOpenChange={onOpenChange}>
      <DialogContent title={t('scheduleTitle')} description={t('scheduleBody')} closeLabel={tc('close')}>
        <ScheduleForm initial={initial} onSubmit={onSubmit} onClose={() => onOpenChange(false)} />
      </DialogContent>
    </Dialog>
  );
}

function ScheduleForm({ initial, onSubmit, onClose }: { initial: string | null; onSubmit: (iso: string) => Promise<unknown>; onClose: () => void }) {
  const t = useTranslations('material');
  const tc = useTranslations('common');
  const id = useId();
  const [value, setValue] = useState(toLocalInput(initial));
  const [error, setError] = useState<string | null>(null);
  const [pending, setPending] = useState(false);
  const submit = async (e: FormEvent) => {
    e.preventDefault();
    const iso = toIsoOrNull(value);
    if (!iso || new Date(iso).getTime() <= Date.now()) { setError(t('scheduleInvalid')); return; }
    setPending(true);
    setError(null);
    try { await onSubmit(iso); onClose(); }
    catch { setPending(false); return; }      // el menú ya avisó con un toast; el diálogo sigue abierto
    setPending(false);
  };
  return (
    <form onSubmit={submit} noValidate className="grid gap-7">
      <Field htmlFor={id} label={t('scheduleAt')} error={error ?? undefined} required requiredLabel={tc('required')}>
        <Input id={id} type="datetime-local" value={value} onChange={(e) => setValue(e.target.value)} invalid={Boolean(error)} />
      </Field>
      <DialogFooter className="mt-0">
        <Button variant="secondary" onClick={onClose}>{tc('cancel')}</Button>
        <Button type="submit" loading={pending}>{t('scheduleConfirm')}</Button>
      </DialogFooter>
    </form>
  );
}
```

`publication-menu.tsx`:

```tsx
'use client';
import { CalendarClock, Ellipsis, Eye, EyeOff } from 'lucide-react';
import { useTranslations } from 'next-intl';
import { useState, type ReactNode } from 'react';
import { DropdownMenu, DropdownMenuContent, DropdownMenuItem, DropdownMenuSeparator, DropdownMenuTrigger, IconButton, useToast } from '@/components/ui';
import type { PublicationStatus } from '@/lib/api/types';
import { ScheduleDialog } from './schedule-dialog';

const ICON = { 'aria-hidden': true, strokeWidth: 1.75 } as const;
const TOAST: Record<PublicationStatus, string> = { PUBLISHED: 'toastPublished', DRAFT: 'toastDraft', SCHEDULED: 'toastScheduled' };

export interface PublicationMenuProps {
  label: string;
  status: PublicationStatus;
  publishAt: string | null;
  onChange: (status: PublicationStatus, publishAt: string | null) => Promise<unknown>;
  onError: (e: unknown) => void;
  children?: ReactNode;
}

/** Menú «…» de una sección o un ítem: publicar, pasar a borrador, programar y acciones extra (mover, eliminar). */
export function PublicationMenu({ label, status, publishAt, onChange, onError, children }: PublicationMenuProps) {
  const t = useTranslations('material');
  const { toast } = useToast();
  const [scheduling, setScheduling] = useState(false);
  const change = async (next: PublicationStatus, at: string | null = null) => {
    try {
      await onChange(next, at);
      toast({ title: t(TOAST[next]), tone: 'success' });
    } catch (e) {
      onError(e);
      throw e;
    }
  };
  const fireAndForget = (next: PublicationStatus) => { change(next).catch(() => undefined); };
  return (
    <>
      <DropdownMenu>
        <DropdownMenuTrigger asChild>
          <IconButton label={label} variant="ghost" size="sm"><Ellipsis {...ICON} /></IconButton>
        </DropdownMenuTrigger>
        <DropdownMenuContent align="end">
          {status !== 'PUBLISHED' ? <DropdownMenuItem onSelect={() => fireAndForget('PUBLISHED')}><Eye {...ICON} />{t('publish')}</DropdownMenuItem> : null}
          {status !== 'DRAFT' ? <DropdownMenuItem onSelect={() => fireAndForget('DRAFT')}><EyeOff {...ICON} />{t('unpublish')}</DropdownMenuItem> : null}
          <DropdownMenuItem onSelect={() => setScheduling(true)}><CalendarClock {...ICON} />{t('schedule')}</DropdownMenuItem>
          {children ? <><DropdownMenuSeparator />{children}</> : null}
        </DropdownMenuContent>
      </DropdownMenu>
      <ScheduleDialog open={scheduling} onOpenChange={setScheduling} initial={status === 'SCHEDULED' ? publishAt : null} onSubmit={(iso) => change('SCHEDULED', iso)} />
    </>
  );
}
```

`section-panel.tsx`:

```tsx
'use client';
import { Trash2 } from 'lucide-react';
import { useTranslations } from 'next-intl';
import { useState, type ReactNode } from 'react';
import { AlertDialog, AlertDialogContent, Card, DropdownMenuItem, InlineEditableText, useToast } from '@/components/ui';
import type { MaterialSectionDto } from '@/lib/api/types';
import type { MaterialActions } from '@/lib/material/hooks';
import { PublicationMenu } from './publication-menu';
import { StatusBadge } from './status-badge';

export interface SectionPanelProps {
  section: MaterialSectionDto;
  handle: ReactNode;
  actions: MaterialActions;
  onError: (e: unknown) => void;
  headerExtra?: ReactNode;
  children: ReactNode;
}

export function SectionPanel({ section, handle, actions, onError, headerExtra, children }: SectionPanelProps) {
  const t = useTranslations('material');
  const tc = useTranslations('common');
  const { toast } = useToast();
  const [confirm, setConfirm] = useState(false);
  return (
    <Card padding="none">
      <div className="flex flex-wrap items-center gap-4 border-b border-border-subtle px-5 py-4">
        {handle}
        <h3 className="min-w-0 flex-1 text-base font-semibold tracking-tight">
          <InlineEditableText value={section.title} editLabel={t('rename', { title: section.title })} inputLabel={t('titleLabel')}
            onSave={async (title) => { try { await actions.renameSection(section.id, title); } catch (e) { onError(e); throw e; } }} />
        </h3>
        <StatusBadge status={section.status} publishAt={section.publishAt} />
        {headerExtra}
        <PublicationMenu label={t('sectionActions', { title: section.title })} status={section.status} publishAt={section.publishAt}
          onChange={(status, at) => actions.setSectionPublication(section.id, status, at)} onError={onError}>
          <DropdownMenuItem tone="danger" onSelect={() => setConfirm(true)}><Trash2 aria-hidden strokeWidth={1.75} />{tc('delete')}</DropdownMenuItem>
        </PublicationMenu>
      </div>
      <div className="px-5 py-4">{children}</div>
      <AlertDialog open={confirm} onOpenChange={setConfirm}>
        <AlertDialogContent tone="danger" title={t('deleteSectionConfirm', { title: section.title })}
          description={t('deleteSectionBody', { count: section.items.length })} confirmLabel={tc('delete')} cancelLabel={tc('cancel')} onError={onError}
          onConfirm={async () => { await actions.deleteSection(section.id); setConfirm(false); toast({ title: t('deleted'), tone: 'success' }); }} />
      </AlertDialog>
    </Card>
  );
}
```

`content-editor.tsx`:

```tsx
'use client';
import { Plus } from 'lucide-react';
import { useTranslations } from 'next-intl';
import { useState } from 'react';
import { Alert, Button, EmptyState, Skeleton, SortableList, useToast } from '@/components/ui';
import { materialErrorMessage } from '@/lib/material/errors';
import { useCourseMaterial, useMaterialActions } from '@/lib/material/hooks';
import { SectionPanel } from './section-panel';
import { useSortLabels } from './sort-labels';

/** Editor en el sitio (spec §6): sin «modo edición»; reordenar arrastrando o con el teclado desde el asa. */
export function ContentEditor({ courseId }: { courseId: string }) {
  const t = useTranslations('material');
  const tc = useTranslations('common');
  const te = useTranslations('errors');
  const { toast } = useToast();
  const { data, isPending, isError, refetch } = useCourseMaterial(courseId, 'editor');
  const actions = useMaterialActions(courseId);
  const labels = useSortLabels();
  const [creating, setCreating] = useState(false);
  const onError = (e: unknown) => toast({ title: materialErrorMessage(e, t, te('generic')), tone: 'danger' });

  const addSection = async () => {
    setCreating(true);
    try { await actions.createSection(t('sectionDefaultTitle', { n: (data?.sections.length ?? 0) + 1 })); }
    catch (e) { onError(e); }
    finally { setCreating(false); }
  };

  if (isPending) return <div className="grid gap-5" aria-busy="true"><Skeleton className="h-16" /><Skeleton className="h-16" /></div>;
  if (isError || !data) {
    return <Alert tone="danger" action={<Button variant="secondary" size="sm" onClick={() => void refetch()}>{tc('retry')}</Button>}>{t('loadError')}</Alert>;
  }
  const add = <Button variant="secondary" onClick={addSection} loading={creating} leading={<Plus aria-hidden strokeWidth={1.75} />}>{t('addSection')}</Button>;
  return (
    <div className="grid gap-7">
      {data.sections.length === 0 ? <EmptyState title={t('emptyTitle')} description={t('emptyBody')} action={add} /> : (
        <>
          <SortableList listId="sections" group="sections" items={data.sections} getTitle={(s) => s.title} labels={labels}
            ariaLabel={t('sectionsLabel')} className="gap-6" onMove={(id, _list, to) => { actions.moveSection(id, to).catch(onError); }}
            renderItem={(section, handle) => (
              <SectionPanel section={section} handle={handle} actions={actions} onError={onError}>
                <p className="text-sm text-fg-muted">{t('itemCount', { count: section.items.length })}</p>
              </SectionPanel>
            )} />
          <div>{add}</div>
        </>
      )}
    </div>
  );
}
```

- [ ] **Step 4: Ejecutar y ver que pasa**

Run: `cd frontend && pnpm vitest run "src/app/tenant/(app)/courses/[id]/content" && pnpm lint && pnpm typecheck`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add "frontend/src/app/tenant/(app)/courses/[id]/content"
git commit -m "feat(frontend): editor de secciones en el sitio con renombrado, publicación, programación y reordenación

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 21: Pestaña «Contenido» del docente — ítems, «Agregar» y cuota

**Files:**
- Create: `frontend/src/app/tenant/(app)/courses/[id]/content/{item-meta,item-row,section-items,add-menu,add-link-dialog,add-file-dialog,quota-summary}.tsx`
- Modify: `frontend/src/app/tenant/(app)/courses/[id]/content/content-editor.tsx` (barra de cuota arriba; `SectionPanel` con `headerExtra={<AddMenu …/>}` y `<SectionItems …/>` como hijo)
- Create: `frontend/src/app/tenant/(app)/courses/[id]/content/content-items.test.tsx`

**Interfaces:**
- Consumes: `MaterialActions.createLink/createYouTube/uploadFile/renameItem/deleteItem/moveItem/setItemPublication`, `useMaterialQuota` (Task 17); `classifyUrl`, `contentTypeOf`, `isAllowedMaterialType`, `isVideoFile`, `titleFromFilename`, `extensionOf`, `hostOf` (Task 17); `QuotaBar`, `quotaTone`, `SortableList` (Tasks 18-19); `PublicationMenu`, `StatusBadge`, `SectionPanel`, `useSortLabels` (Task 20); `ProgressBar`, `formatBytes`.
- Produces:
  - `KindIcon({ kind })`, `itemMeta(item: MaterialItemDto): string` (`item-meta.tsx`, también para el visor).
  - `ItemRow({ item, sections, handle, actions, onError })` — renombrar en línea, estado, menú con publicar/borrador/programar, «Mover a «sección»» y eliminar.
  - `SectionItems({ section, sections, actions, onError })` — `SortableList` de grupo `items` (arrastre entre secciones).
  - `AddMenu({ courseId, section, actions })`, `AddLinkDialog({ open, onOpenChange, sectionId, actions })`, `AddFileDialog({ open, onOpenChange, courseId, sectionId, actions })`.
  - `QuotaSummary({ courseId })` — `QuotaBar` + aviso al 80 % y al 100 %.

- [ ] **Step 1: Escribir el test que falla**

`content-items.test.tsx`:

```tsx
import type { CourseMaterialDto, MaterialItemDto, MaterialSectionDto } from '@/lib/api/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, waitFor, within } from '@/test/render';
import { ContentEditor } from './content-editor';

type Call = { url: string; method: string; body?: unknown };
const link = (id: string, sectionId: string, title: string, position: number): MaterialItemDto => ({
  id, sectionId, kind: 'LINK', title, position, status: 'DRAFT', publishAt: null, visibleToStudents: false, file: null, link: { url: 'https://example.org/x' }, video: null,
});
const section = (id: string, title: string, position: number, items: MaterialItemDto[]): MaterialSectionDto => ({
  id, title, summary: '', position, status: 'DRAFT', publishAt: null, visibleToStudents: false, items,
});
const material: CourseMaterialDto = { courseId: 'c1', canEdit: true, sections: [
  section('s1', 'Unidad 1', 0, [link('i1', 's1', 'Bibliografía', 0)]),
  section('s2', 'Unidad 2', 1, []),
] };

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

function mockApi(calls: Call[], quota = { fileBytesUsed: 10, fileBytesLimit: 100, maxFileBytes: 50 }) {
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
    const url = String(input);
    const method = init?.method ?? 'GET';
    calls.push({ url, method, body: init?.body ? JSON.parse(String(init.body)) : undefined });
    if (method === 'GET' && url.endsWith('/material')) return Response.json(material);
    if (method === 'GET' && url.endsWith('/material/quota')) return Response.json(quota);
    if (url.endsWith('/material/uploads')) return Response.json({ assetId: 'as1', uploadUrl: 'https://s3.test/put', headers: { 'Content-Type': 'application/pdf' }, expiresAt: '2099-01-01T00:00:00Z' }, { status: 201 });
    return Response.json({}, { status: method === 'POST' ? 201 : 200 });
  });
}

async function openAdd(label: string, option: string) {
  await userEvent.click(await screen.findByRole('button', { name: `Agregar a «${label}»` }));
  await userEvent.click(await screen.findByRole('menuitem', { name: option }));
  return screen.findByRole('dialog');
}

describe('ContentEditor — ítems', () => {
  beforeEach(() => { vi.restoreAllMocks(); vi.stubGlobal('XMLHttpRequest', FakeXhr); });
  afterEach(() => vi.unstubAllGlobals());

  it('pasting a YouTube link creates a video and any other link a LINK', async () => {
    const calls: Call[] = [];
    mockApi(calls);
    const { container } = render(<ContentEditor courseId="c1" />);
    let dialog = await openAdd('Unidad 1', 'Enlace o vídeo de YouTube');
    await userEvent.type(within(dialog).getByRole('textbox', { name: /Dirección/ }), 'https://youtu.be/dQw4w9WgXcQ');
    expect(within(dialog).getByText('Vídeo de YouTube detectado')).toBeInTheDocument();
    await userEvent.click(within(dialog).getByRole('button', { name: 'Agregar' }));
    await waitFor(() => expect(calls).toContainEqual({ url: '/bff/tenant/sections/s1/items', method: 'POST', body: { kind: 'VIDEO', url: 'https://youtu.be/dQw4w9WgXcQ', title: null } }));

    dialog = await openAdd('Unidad 2', 'Enlace o vídeo de YouTube');
    await userEvent.type(within(dialog).getByRole('textbox', { name: /Dirección/ }), 'javascript:alert(1)');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Agregar' }));
    expect(await within(dialog).findByText('Escribe una dirección http o https válida.')).toBeInTheDocument();
    await userEvent.clear(within(dialog).getByRole('textbox', { name: /Dirección/ }));
    await userEvent.type(within(dialog).getByRole('textbox', { name: /Dirección/ }), 'https://example.org/libro');
    await userEvent.type(within(dialog).getByRole('textbox', { name: 'Título' }), 'Libro');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Agregar' }));
    await waitFor(() => expect(calls).toContainEqual({ url: '/bff/tenant/sections/s2/items', method: 'POST', body: { kind: 'LINK', url: 'https://example.org/libro', title: 'Libro' } }));
    await expectNoA11yViolations(container);
  });

  it('refuses videos and oversized files before uploading, then uploads a PDF straight to storage', async () => {
    const calls: Call[] = [];
    mockApi(calls);
    render(<ContentEditor courseId="c1" />);
    const dialog = await openAdd('Unidad 1', 'Archivo');
    const input = within(dialog).getByLabelText(/^Archivo/);
    await userEvent.upload(input, new File(['x'], 'clase.mp4', { type: 'video/mp4' }));
    expect(within(dialog).getByText(/La biblioteca de vídeo llegará pronto/)).toBeInTheDocument();
    await userEvent.upload(input, new File(['x'.repeat(60)], 'grande.pdf', { type: 'application/pdf' }));
    expect(within(dialog).getByText('El archivo supera el máximo de 50 B.')).toBeInTheDocument();
    await userEvent.upload(input, new File(['%PDF'], 'Guía_1.pdf', { type: 'application/pdf' }));
    expect(within(dialog).getByRole('textbox', { name: 'Título' })).toHaveValue('Guía 1');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Subir' }));
    await waitFor(() => expect(calls).toContainEqual({ url: '/bff/tenant/sections/s1/items', method: 'POST', body: { kind: 'FILE', assetId: 'as1', title: 'Guía 1' } }));
    expect(calls.find((c) => c.url.endsWith('/material/uploads'))?.body).toEqual({ filename: 'Guía_1.pdf', contentType: 'application/pdf', sizeBytes: 4 });
  });

  it('moves an item to another section from its menu and asks before deleting', async () => {
    const calls: Call[] = [];
    mockApi(calls);
    render(<ContentEditor courseId="c1" />);
    await userEvent.click(await screen.findByRole('button', { name: 'Acciones de «Bibliografía»' }));
    await userEvent.click(await screen.findByRole('menuitem', { name: 'Mover a «Unidad 2»' }));
    await waitFor(() => expect(calls).toContainEqual({ url: '/bff/tenant/items/i1/move', method: 'POST', body: { sectionId: 's2', position: 0 } }));
    await userEvent.click(await screen.findByRole('button', { name: 'Acciones de «Bibliografía»' }));
    await userEvent.click(await screen.findByRole('menuitem', { name: 'Eliminar' }));
    expect(await screen.findByRole('alertdialog', { name: '¿Eliminar «Bibliografía»?' })).toBeInTheDocument();
  });

  it('warns when the quota is almost full', async () => {
    mockApi([], { fileBytesUsed: 85, fileBytesLimit: 100, maxFileBytes: 50 });
    render(<ContentEditor courseId="c1" />);
    expect(await screen.findByRole('meter', { name: 'Espacio de archivos de la institución' })).toHaveAttribute('aria-valuetext', '85 B de 100 B');
    expect(screen.getByText('Queda poco espacio para archivos.')).toBeInTheDocument();
  });
});
```

- [ ] **Step 2: Ejecutarlo y ver que falla**

Run: `cd frontend && pnpm vitest run "src/app/tenant/(app)/courses/[id]/content/content-items.test.tsx"`
Expected: FAIL — `Unable to find role="button" and name "Agregar a «Unidad 1»"`.

- [ ] **Step 3: Implementación mínima**

`item-meta.tsx`:

```tsx
'use client';
import { BookOpen, CirclePlay, FileText, Link2 } from 'lucide-react';
import { useTranslations } from 'next-intl';
import type { ItemKind, MaterialItemDto } from '@/lib/api/types';
import { extensionOf, hostOf } from '@/lib/material/files';
import { formatBytes } from '@/lib/utils/datetime';

const ICONS = { PAGE: BookOpen, FILE: FileText, LINK: Link2, VIDEO: CirclePlay } as const;

export function KindIcon({ kind }: { kind: ItemKind }) {
  const t = useTranslations('material');
  const Icon = ICONS[kind];
  return (
    <span className="inline-flex size-9 shrink-0 items-center justify-center rounded-md bg-fill-subtle text-fg-muted">
      <Icon aria-hidden strokeWidth={1.75} className="size-icon" />
      <span className="sr-only">{t(`kind${kind}`)}</span>
    </span>
  );
}

/** Línea secundaria: tamaño y extensión del archivo, host del enlace o proveedor del vídeo. */
export function itemMeta(item: MaterialItemDto): string {
  if (item.file) return [formatBytes(item.file.sizeBytes), extensionOf(item.file.filename).toUpperCase()].filter(Boolean).join(' · ');
  if (item.link) return hostOf(item.link.url);
  if (item.video) return item.video.provider === 'YOUTUBE' ? 'YouTube' : '';
  return '';
}
```

`item-row.tsx`:

```tsx
'use client';
import { FolderInput, Trash2 } from 'lucide-react';
import { useTranslations } from 'next-intl';
import { useState, type ReactNode } from 'react';
import { AlertDialog, AlertDialogContent, Badge, DropdownMenuItem, InlineEditableText, useToast } from '@/components/ui';
import type { MaterialItemDto, MaterialSectionDto } from '@/lib/api/types';
import type { MaterialActions } from '@/lib/material/hooks';
import { itemMeta, KindIcon } from './item-meta';
import { PublicationMenu } from './publication-menu';
import { StatusBadge } from './status-badge';

const ICON = { 'aria-hidden': true, strokeWidth: 1.75 } as const;

export interface ItemRowProps { item: MaterialItemDto; sections: MaterialSectionDto[]; handle: ReactNode; actions: MaterialActions; onError: (e: unknown) => void }

export function ItemRow({ item, sections, handle, actions, onError }: ItemRowProps) {
  const t = useTranslations('material');
  const tc = useTranslations('common');
  const { toast } = useToast();
  const [confirm, setConfirm] = useState(false);
  const hiddenBySection = item.status === 'PUBLISHED' && !item.visibleToStudents;
  return (
    <div className="flex flex-wrap items-center gap-4 rounded-lg px-3 py-3 transition-colors duration-150 hover:bg-fill-subtle">
      {handle}
      <KindIcon kind={item.kind} />
      <div className="grid min-w-0 flex-1 gap-1">
        <InlineEditableText value={item.title} editLabel={t('rename', { title: item.title })} inputLabel={t('titleLabel')} textClassName="text-sm font-medium"
          onSave={async (title) => { try { await actions.renameItem(item.id, title); } catch (e) { onError(e); throw e; } }} />
        <span className="truncate text-xs text-fg-muted">{itemMeta(item)}</span>
      </div>
      <StatusBadge status={item.status} publishAt={item.publishAt} />
      {hiddenBySection ? <Badge tone="warning">{t('hiddenBySection')}</Badge> : null}
      <PublicationMenu label={t('itemActions', { title: item.title })} status={item.status} publishAt={item.publishAt}
        onChange={(status, at) => actions.setItemPublication(item.id, status, at)} onError={onError}>
        {sections.filter((s) => s.id !== item.sectionId).map((s) => (
          <DropdownMenuItem key={s.id} onSelect={() => { actions.moveItem(item.id, s.id, s.items.length).catch(onError); }}>
            <FolderInput {...ICON} />{t('moveTo', { section: s.title })}
          </DropdownMenuItem>
        ))}
        <DropdownMenuItem tone="danger" onSelect={() => setConfirm(true)}><Trash2 {...ICON} />{tc('delete')}</DropdownMenuItem>
      </PublicationMenu>
      <AlertDialog open={confirm} onOpenChange={setConfirm}>
        <AlertDialogContent tone="danger" title={t('deleteItemConfirm', { title: item.title })} description={t('deleteItemBody')}
          confirmLabel={tc('delete')} cancelLabel={tc('cancel')} onError={onError}
          onConfirm={async () => { await actions.deleteItem(item.id); setConfirm(false); toast({ title: t('deleted'), tone: 'success' }); }} />
      </AlertDialog>
    </div>
  );
}
```

`section-items.tsx`:

```tsx
'use client';
import { useTranslations } from 'next-intl';
import { SortableList } from '@/components/ui';
import type { MaterialSectionDto } from '@/lib/api/types';
import type { MaterialActions } from '@/lib/material/hooks';
import { ItemRow } from './item-row';
import { useSortLabels } from './sort-labels';

export function SectionItems({ section, sections, actions, onError }: { section: MaterialSectionDto; sections: MaterialSectionDto[]; actions: MaterialActions; onError: (e: unknown) => void }) {
  const t = useTranslations('material');
  const labels = useSortLabels();
  return (
    <SortableList listId={section.id} group="items" items={section.items} getTitle={(i) => i.title} labels={labels}
      ariaLabel={t('itemsLabel', { section: section.title })} onMove={(id, toList, to) => { actions.moveItem(id, toList, to).catch(onError); }}
      empty={<p className="rounded-lg border border-dashed border-border-default px-5 py-5 text-sm text-fg-muted">{t('sectionEmpty')}</p>}
      renderItem={(item, handle) => <ItemRow item={item} sections={sections} handle={handle} actions={actions} onError={onError} />} />
  );
}
```

`add-menu.tsx`:

```tsx
'use client';
import { FileUp, Link2, Plus } from 'lucide-react';
import { useTranslations } from 'next-intl';
import { useState } from 'react';
import { Button, DropdownMenu, DropdownMenuContent, DropdownMenuItem, DropdownMenuTrigger } from '@/components/ui';
import type { MaterialSectionDto } from '@/lib/api/types';
import type { MaterialActions } from '@/lib/material/hooks';
import { AddFileDialog } from './add-file-dialog';
import { AddLinkDialog } from './add-link-dialog';

const ICON = { 'aria-hidden': true, strokeWidth: 1.75 } as const;

/** Un solo botón «Agregar» por sección (spec §6). */
export function AddMenu({ courseId, section, actions }: { courseId: string; section: MaterialSectionDto; actions: MaterialActions }) {
  const t = useTranslations('material');
  const [dialog, setDialog] = useState<'file' | 'link' | null>(null);
  return (
    <>
      <DropdownMenu>
        <DropdownMenuTrigger asChild>
          <Button variant="secondary" size="sm" aria-label={t('addMenuLabel', { section: section.title })} leading={<Plus {...ICON} />}>{t('add')}</Button>
        </DropdownMenuTrigger>
        <DropdownMenuContent align="end">
          <DropdownMenuItem onSelect={() => setDialog('file')}><FileUp {...ICON} />{t('addFile')}</DropdownMenuItem>
          <DropdownMenuItem onSelect={() => setDialog('link')}><Link2 {...ICON} />{t('addLink')}</DropdownMenuItem>
        </DropdownMenuContent>
      </DropdownMenu>
      <AddFileDialog open={dialog === 'file'} onOpenChange={(o) => setDialog(o ? 'file' : null)} courseId={courseId} sectionId={section.id} actions={actions} />
      <AddLinkDialog open={dialog === 'link'} onOpenChange={(o) => setDialog(o ? 'link' : null)} sectionId={section.id} actions={actions} />
    </>
  );
}
```

`add-link-dialog.tsx`:

```tsx
'use client';
import { useTranslations } from 'next-intl';
import { useId, useState, type FormEvent } from 'react';
import { Button, Dialog, DialogContent, DialogFooter, Field, Input, useToast } from '@/components/ui';
import { materialErrorMessage } from '@/lib/material/errors';
import { classifyUrl } from '@/lib/material/files';
import type { MaterialActions } from '@/lib/material/hooks';

export function AddLinkDialog({ open, onOpenChange, sectionId, actions }: { open: boolean; onOpenChange: (open: boolean) => void; sectionId: string; actions: MaterialActions }) {
  const t = useTranslations('material');
  const tc = useTranslations('common');
  return (
    <Dialog open={open} onOpenChange={onOpenChange}>
      <DialogContent title={t('linkTitle')} description={t('linkBody')} closeLabel={tc('close')}>
        <LinkForm sectionId={sectionId} actions={actions} onClose={() => onOpenChange(false)} />
      </DialogContent>
    </Dialog>
  );
}

function LinkForm({ sectionId, actions, onClose }: { sectionId: string; actions: MaterialActions; onClose: () => void }) {
  const t = useTranslations('material');
  const tc = useTranslations('common');
  const te = useTranslations('errors');
  const { toast } = useToast();
  const urlId = useId();
  const titleId = useId();
  const [url, setUrl] = useState('');
  const [title, setTitle] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [pending, setPending] = useState(false);
  const kind = url.trim() ? classifyUrl(url) : null;

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    if (kind === null || kind === 'invalid') { setError(t('linkInvalid')); return; }
    setPending(true);
    setError(null);
    try {
      const name = title.trim() || undefined;
      if (kind === 'youtube') await actions.createYouTube(sectionId, url.trim(), name);
      else await actions.createLink(sectionId, url.trim(), name);
      toast({ title: t('created'), tone: 'success' });
      onClose();
    } catch (err) {
      setError(materialErrorMessage(err, t, te('generic')));
    } finally {
      setPending(false);
    }
  };

  return (
    <form onSubmit={submit} noValidate className="grid gap-7">
      <Field htmlFor={urlId} label={t('linkUrl')} error={error ?? undefined} required requiredLabel={tc('required')}
        help={kind === 'youtube' ? t('linkDetectedYouTube') : kind === 'link' ? t('linkDetectedLink') : undefined}>
        <Input id={urlId} type="url" inputMode="url" autoComplete="off" value={url} onChange={(e) => setUrl(e.target.value)} invalid={Boolean(error)} />
      </Field>
      <Field htmlFor={titleId} label={t('titleLabel')} help={t('titleHelp')}>
        <Input id={titleId} value={title} maxLength={255} onChange={(e) => setTitle(e.target.value)} />
      </Field>
      <DialogFooter className="mt-0">
        <Button variant="secondary" onClick={onClose}>{tc('cancel')}</Button>
        <Button type="submit" loading={pending}>{t('add')}</Button>
      </DialogFooter>
    </form>
  );
}
```

`add-file-dialog.tsx`:

```tsx
'use client';
import { Upload } from 'lucide-react';
import { useTranslations } from 'next-intl';
import { useId, useRef, useState, type FormEvent } from 'react';
import { Button, Dialog, DialogContent, DialogFooter, Field, Input, ProgressBar, useToast } from '@/components/ui';
import type { MaterialQuotaDto } from '@/lib/api/types';
import { materialErrorMessage } from '@/lib/material/errors';
import { contentTypeOf, isAllowedMaterialType, isVideoFile, titleFromFilename } from '@/lib/material/files';
import { useMaterialQuota, type MaterialActions } from '@/lib/material/hooks';
import { formatBytes } from '@/lib/utils/datetime';

export function AddFileDialog({ open, onOpenChange, courseId, sectionId, actions }: { open: boolean; onOpenChange: (open: boolean) => void; courseId: string; sectionId: string; actions: MaterialActions }) {
  const t = useTranslations('material');
  const tc = useTranslations('common');
  const { data: quota } = useMaterialQuota(courseId, open);
  const abort = useRef<AbortController | null>(null);
  const change = (o: boolean) => { if (!o) abort.current?.abort(); onOpenChange(o); };
  return (
    <Dialog open={open} onOpenChange={change}>
      <DialogContent title={t('fileTitle')} description={t('fileBody', { max: quota ? formatBytes(quota.maxFileBytes) : '…' })} closeLabel={tc('close')}>
        <FileForm sectionId={sectionId} actions={actions} quota={quota} abort={abort} onClose={() => change(false)} />
      </DialogContent>
    </Dialog>
  );
}

function FileForm({ sectionId, actions, quota, abort, onClose }: { sectionId: string; actions: MaterialActions; quota: MaterialQuotaDto | undefined; abort: { current: AbortController | null }; onClose: () => void }) {
  const t = useTranslations('material');
  const tc = useTranslations('common');
  const { toast } = useToast();
  const fileId = useId();
  const titleId = useId();
  const [file, setFile] = useState<File | null>(null);
  const [title, setTitle] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [progress, setProgress] = useState<number | null>(null);

  /** Comprobación antes de subir (spec §6: «comprobación antes de subir»); el backend vuelve a comprobarlo todo. */
  const problem = (f: File): string | null => {
    if (isVideoFile(f)) return t('fileVideo');
    if (!isAllowedMaterialType(contentTypeOf(f))) return t('fileTypeInvalid');
    if (quota && f.size > quota.maxFileBytes) return t('fileTooLarge', { max: formatBytes(quota.maxFileBytes) });
    if (quota && quota.fileBytesUsed + f.size > quota.fileBytesLimit) {
      return t('quotaExceeded', { available: formatBytes(Math.max(0, quota.fileBytesLimit - quota.fileBytesUsed)) });
    }
    return null;
  };

  const pick = (f: File | null) => {
    setFile(f);
    setError(f ? problem(f) : null);
    if (f) setTitle(titleFromFilename(f.name));
  };

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    if (!file) { setError(t('fileRequired')); return; }
    const p = problem(file);
    if (p) { setError(p); return; }
    abort.current = new AbortController();
    setProgress(0);
    setError(null);
    try {
      await actions.uploadFile(sectionId, file, { title, onProgress: setProgress, signal: abort.current.signal });
      toast({ title: t('created'), tone: 'success' });
      onClose();
    } catch (err) {
      setProgress(null);
      if ((err as Error).name !== 'AbortError') setError(materialErrorMessage(err, t, t('uploadFailed')));
    }
  };

  const busy = progress !== null;
  return (
    <form onSubmit={submit} noValidate className="grid gap-7">
      <Field htmlFor={fileId} label={t('fileLabel')} error={error ?? undefined} required requiredLabel={tc('required')}>
        <Input id={fileId} type="file" onChange={(e) => pick(e.target.files?.[0] ?? null)} disabled={busy} invalid={Boolean(error)} />
      </Field>
      <Field htmlFor={titleId} label={t('titleLabel')}>
        <Input id={titleId} value={title} maxLength={255} onChange={(e) => setTitle(e.target.value)} disabled={busy} />
      </Field>
      {busy ? <ProgressBar value={progress ?? 0} label={t('fileUploading', { percent: progress ?? 0 })} showValue /> : null}
      <DialogFooter className="mt-0">
        <Button variant="secondary" onClick={onClose}>{tc('cancel')}</Button>
        <Button type="submit" loading={busy} leading={<Upload aria-hidden strokeWidth={1.75} />}>{t('upload')}</Button>
      </DialogFooter>
    </form>
  );
}
```

`quota-summary.tsx`:

```tsx
'use client';
import { useTranslations } from 'next-intl';
import { Alert, QuotaBar, quotaTone } from '@/components/ui';
import { useMaterialQuota } from '@/lib/material/hooks';
import { formatBytes } from '@/lib/utils/datetime';

/** Cuota visible (spec §6) con avisos al 80 % y al 100 % (spec §7). */
export function QuotaSummary({ courseId }: { courseId: string }) {
  const t = useTranslations('material');
  const { data } = useMaterialQuota(courseId);
  if (!data) return null;
  const tone = quotaTone(data.fileBytesUsed, data.fileBytesLimit);
  return (
    <div className="grid gap-4">
      <QuotaBar label={t('quotaLabel')} value={data.fileBytesUsed} max={data.fileBytesLimit}
        valueText={t('quotaValue', { used: formatBytes(data.fileBytesUsed), limit: formatBytes(data.fileBytesLimit) })} />
      {tone === 'warning' ? <Alert tone="warning">{t('quotaWarning')}</Alert> : null}
      {tone === 'danger' ? <Alert tone="danger">{t('quotaFull')}</Alert> : null}
    </div>
  );
}
```

`content-editor.tsx`: imports `AddMenu`, `QuotaSummary`, `SectionItems`; en el `return` final añade `<QuotaSummary courseId={courseId} />` como primer hijo del `div.grid` y sustituye `renderItem` por:

```tsx
            renderItem={(section, handle) => (
              <SectionPanel section={section} handle={handle} actions={actions} onError={onError}
                headerExtra={<AddMenu courseId={courseId} section={section} actions={actions} />}>
                <SectionItems section={section} sections={data.sections} actions={actions} onError={onError} />
              </SectionPanel>
            )} />
```

- [ ] **Step 4: Ejecutar y ver que pasa**

Run: `cd frontend && pnpm vitest run "src/app/tenant/(app)/courses/[id]/content" && pnpm lint && pnpm typecheck`
Expected: PASS (los tests de la Task 20 siguen verdes: la barra de cuota y «Agregar» no cambian sus nombres de rol).

- [ ] **Step 5: Commit**

```bash
git add "frontend/src/app/tenant/(app)/courses/[id]/content"
git commit -m "feat(frontend): agregar archivos, enlaces y YouTube por sección con cuota visible y mover entre secciones

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 22: Visor del estudiante

**Files:**
- Create: `frontend/src/app/tenant/(app)/courses/[id]/content/{material-viewer,item-viewer}.tsx`
- Create: `frontend/src/app/tenant/(app)/courses/[id]/content/material-viewer.test.tsx`

**Interfaces:**
- Consumes: `useCourseMaterial(courseId, 'student')`, `fetchFileUrl` (Task 17); `useApiQuery` (`lib/api/hooks`); `filterByTitle`, `flattenItems`, `FlatItem` (Task 17); `canShowInline` (Task 17); `CollapsibleSection` (Task 18); `KindIcon`, `itemMeta` (Task 21); `Alert`, `Button`, `Card`, `CardContent`, `EmptyState`, `Input`, `Skeleton`, `useToast`.
- Produces:
  - `MaterialViewer({ courseId })` — buscador por título, secciones plegables (abiertas al buscar), lista de ítems con icono y tamaño/host, visor con anterior/siguiente; al volver, el foco regresa al ítem abierto.
  - `ItemViewer({ entry: FlatItem, position, total, onPrevious?, onNext?, onBack })` — vídeo de YouTube (`youtube-nocookie`), PDF/imagen/audio/texto en línea (URL firmada `inline`), botón Descargar (URL firmada `attachment`) y enlace externo con `rel="noopener noreferrer"`.

- [ ] **Step 1: Escribir el test que falla**

```tsx
import type { CourseMaterialDto, MaterialItemDto } from '@/lib/api/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, waitFor } from '@/test/render';
import { MaterialViewer } from './material-viewer';

const base = { status: 'PUBLISHED', publishAt: '2026-01-01T00:00:00Z', visibleToStudents: true, file: null, link: null, video: null } as const;
const video: MaterialItemDto = { ...base, id: 'v1', sectionId: 's1', kind: 'VIDEO', title: 'Clase grabada', position: 0,
  video: { videoId: 'mv1', provider: 'YOUTUBE', externalId: 'dQw4w9WgXcQ', status: 'READY', durationSeconds: null, thumbnailUrl: null, embedUrl: 'https://www.youtube-nocookie.com/embed/dQw4w9WgXcQ' } };
const pdf: MaterialItemDto = { ...base, id: 'f1', sectionId: 's1', kind: 'FILE', title: 'Guía', position: 1,
  file: { assetId: 'a1', filename: 'guia.pdf', contentType: 'application/pdf', sizeBytes: 2048 } };
const link: MaterialItemDto = { ...base, id: 'l1', sectionId: 's2', kind: 'LINK', title: 'Álgebra en línea', position: 0, link: { url: 'https://example.org/algebra' } };
const material: CourseMaterialDto = { courseId: 'c1', canEdit: false, sections: [
  { id: 's1', title: 'Unidad 1', summary: 'Lo esencial.', position: 0, status: 'PUBLISHED', publishAt: null, visibleToStudents: true, items: [video, pdf] },
  { id: 's2', title: 'Unidad 2', summary: '', position: 1, status: 'PUBLISHED', publishAt: null, visibleToStudents: true, items: [link] },
] };

function mockApi(calls: string[]) {
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => {
    const url = String(input);
    calls.push(url);
    if (url.includes('/material?view=student')) return Response.json(material);
    if (url.includes('disposition=inline')) return Response.json({ url: 'https://s3.test/guia.pdf?inline' });
    if (url.includes('disposition=attachment')) return Response.json({ url: 'https://s3.test/guia.pdf?attachment' });
    return Response.json({});
  });
}

describe('MaterialViewer', () => {
  beforeEach(() => vi.restoreAllMocks());

  it('lists published sections and filters by title ignoring accents', async () => {
    const calls: string[] = [];
    mockApi(calls);
    const { container } = render(<MaterialViewer courseId="c1" />);
    expect(await screen.findByRole('button', { name: 'Unidad 1' })).toHaveAttribute('aria-expanded', 'true');
    expect(screen.getByText('Lo esencial.')).toBeInTheDocument();
    await expectNoA11yViolations(container);
    await userEvent.type(screen.getByRole('searchbox', { name: 'Buscar en el contenido' }), 'algebra');
    expect(screen.getByRole('button', { name: /Álgebra en línea/ })).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /Clase grabada/ })).toBeNull();
    await userEvent.clear(screen.getByRole('searchbox', { name: 'Buscar en el contenido' }));
    await userEvent.type(screen.getByRole('searchbox', { name: 'Buscar en el contenido' }), 'zzz');
    expect(screen.getByText('Nada coincide con «zzz»')).toBeInTheDocument();
  });

  it('opens items with previous/next: YouTube without cookies, PDF inline, downloads signed', async () => {
    const calls: string[] = [];
    mockApi(calls);
    const click = vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => {});
    const { container } = render(<MaterialViewer courseId="c1" />);
    await userEvent.click(await screen.findByRole('button', { name: /Clase grabada/ }));
    expect(screen.getByRole('heading', { name: 'Clase grabada' })).toHaveFocus();
    expect(screen.getByTitle('Vídeo: Clase grabada')).toHaveAttribute('src', 'https://www.youtube-nocookie.com/embed/dQw4w9WgXcQ');
    expect(screen.getByText('1 de 3')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Anterior' })).toBeDisabled();
    await expectNoA11yViolations(container);

    await userEvent.click(screen.getByRole('button', { name: 'Siguiente' }));
    expect(await screen.findByTitle('Documento: Guía')).toHaveAttribute('src', 'https://s3.test/guia.pdf?inline');
    await userEvent.click(screen.getByRole('button', { name: 'Descargar' }));
    await waitFor(() => expect(click).toHaveBeenCalled());
    expect(calls.some((u) => u.endsWith('/bff/tenant/items/f1/file?disposition=attachment'))).toBe(true);

    await userEvent.click(screen.getByRole('button', { name: 'Siguiente' }));
    const open = screen.getByRole('link', { name: /Abrir enlace/ });
    expect(open).toHaveAttribute('href', 'https://example.org/algebra');
    expect(open).toHaveAttribute('rel', 'noopener noreferrer');
    expect(screen.getByRole('button', { name: 'Siguiente' })).toBeDisabled();

    await userEvent.click(screen.getByRole('button', { name: 'Volver al contenido' }));
    await waitFor(() => expect(screen.getByRole('button', { name: /Álgebra en línea/ })).toHaveFocus());
  });

  it('shows a friendly empty state', async () => {
    vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json({ courseId: 'c1', canEdit: false, sections: [] }));
    render(<MaterialViewer courseId="c1" />);
    expect(await screen.findByText('Todavía no hay contenido')).toBeInTheDocument();
  });
});
```

- [ ] **Step 2: Ejecutarlo y ver que falla**

Run: `cd frontend && pnpm vitest run "src/app/tenant/(app)/courses/[id]/content/material-viewer.test.tsx"`
Expected: FAIL — `Failed to resolve import "./material-viewer"`.

- [ ] **Step 3: Implementación mínima**

`item-viewer.tsx`:

```tsx
'use client';
import { ChevronLeft, ChevronRight, Download, ExternalLink } from 'lucide-react';
import { useTranslations } from 'next-intl';
import { useEffect, useRef, useState } from 'react';
import { Button, buttonVariants, Card, CardContent, Skeleton, useToast } from '@/components/ui';
import { useApiQuery } from '@/lib/api/hooks';
import type { MaterialFileInfo, MaterialItemDto } from '@/lib/api/types';
import { canShowInline } from '@/lib/material/files';
import { fetchFileUrl } from '@/lib/material/hooks';
import type { FlatItem } from '@/lib/material/outline';
import { itemMeta } from './item-meta';

const ICON = { 'aria-hidden': true, strokeWidth: 1.75 } as const;

export interface ItemViewerProps { entry: FlatItem; position: number; total: number; onPrevious?: () => void; onNext?: () => void; onBack: () => void }

export function ItemViewer({ entry, position, total, onPrevious, onNext, onBack }: ItemViewerProps) {
  const t = useTranslations('material');
  const tc = useTranslations('common');
  const { item, section } = entry;
  const heading = useRef<HTMLHeadingElement>(null);
  useEffect(() => { heading.current?.focus(); }, [item.id]);
  const titleId = `viewer-title-${item.id}`;
  return (
    <article key={item.id} aria-labelledby={titleId} className="grid gap-6">
      <div className="flex flex-wrap items-center justify-between gap-4">
        <Button variant="ghost" size="sm" onClick={onBack} leading={<ChevronLeft {...ICON} />}>{t('backToList')}</Button>
        <span className="text-sm tabular-nums text-fg-muted">{t('viewerPosition', { position, total })}</span>
      </div>
      <header className="grid gap-2">
        <p className="ds-overline">{section.title}</p>
        <h3 id={titleId} ref={heading} tabIndex={-1} className="text-xl font-semibold tracking-tight text-fg-primary focus:outline-none">{item.title}</h3>
      </header>
      <ItemBody item={item} />
      <nav aria-label={t('viewerNav')} className="flex items-center justify-between gap-4 border-t border-border-subtle pt-6">
        <Button variant="secondary" onClick={onPrevious} disabled={!onPrevious} leading={<ChevronLeft {...ICON} />}>{tc('previous')}</Button>
        <Button variant="secondary" onClick={onNext} disabled={!onNext} trailing={<ChevronRight {...ICON} />}>{tc('next')}</Button>
      </nav>
    </article>
  );
}

function ItemBody({ item }: { item: MaterialItemDto }) {
  const t = useTranslations('material');
  if (item.video?.embedUrl) {
    return (
      <div className="aspect-video overflow-hidden rounded-xl bg-bg-sunken">
        <iframe src={item.video.embedUrl} title={t('videoTitle', { title: item.title })} className="size-full" loading="lazy"
          allow="accelerometer; encrypted-media; gyroscope; picture-in-picture; fullscreen" allowFullScreen referrerPolicy="strict-origin-when-cross-origin" />
      </div>
    );
  }
  if (item.link) {
    return (
      <Card>
        <CardContent className="grid gap-5">
          <p className="break-all text-sm text-fg-muted">{item.link.url}</p>
          <div>
            {/* Enlace con aspecto de botón (buttonVariants): `Button asChild` no admite icono y texto como hijos múltiples. */}
            <a href={item.link.url} target="_blank" rel="noopener noreferrer" className={buttonVariants({ variant: 'primary', size: 'md' })}>
              {t('openLink')}<ExternalLink {...ICON} className="size-icon" /><span className="sr-only"> ({t('openLinkHint')})</span>
            </a>
          </div>
        </CardContent>
      </Card>
    );
  }
  if (item.file) return <FileBody item={item} file={item.file} />;
  return <p className="text-sm text-fg-muted">{t('noPreview')}</p>;
}

function FileBody({ item, file }: { item: MaterialItemDto; file: MaterialFileInfo }) {
  const t = useTranslations('material');
  const te = useTranslations('errors');
  const { toast } = useToast();
  const inline = canShowInline(file.contentType);
  const { data } = useApiQuery<{ url: string }>(['material-file', item.id, 'inline'], `tenant/items/${encodeURIComponent(item.id)}/file?disposition=inline`, { enabled: inline });
  const [downloading, setDownloading] = useState(false);

  /** La URL firmada lleva Content-Disposition: attachment; un <a> efímero la abre sin salir de la página. */
  const download = async () => {
    setDownloading(true);
    try {
      const url = await fetchFileUrl(item.id, 'attachment');
      const a = document.createElement('a');
      a.href = url;
      a.rel = 'noopener';
      document.body.appendChild(a);
      a.click();
      a.remove();
    } catch {
      toast({ title: te('generic'), tone: 'danger' });
    } finally {
      setDownloading(false);
    }
  };

  let preview = null;
  if (inline && data?.url) {
    if (file.contentType === 'application/pdf') preview = <iframe src={data.url} title={t('pdfTitle', { title: item.title })} className="h-[70dvh] w-full rounded-xl border border-border-subtle bg-bg-surface" />;
    else if (file.contentType.startsWith('image/')) preview = <img src={data.url} alt={item.title} className="max-h-[70dvh] w-auto max-w-full rounded-xl object-contain" />;
    else if (file.contentType.startsWith('audio/')) preview = <audio controls src={data.url} className="w-full" aria-label={item.title} />;
    else preview = <iframe src={data.url} title={item.title} className="h-[50dvh] w-full rounded-xl border border-border-subtle bg-bg-surface" />;
  }
  return (
    <div className="grid gap-5">
      {preview ?? (inline ? <Skeleton className="h-[50dvh]" /> : <p className="text-sm text-fg-muted">{t('noPreview')}</p>)}
      <div className="flex flex-wrap items-center gap-4">
        <Button onClick={download} loading={downloading} leading={<Download {...ICON} />}>{t('download')}</Button>
        <span className="text-sm text-fg-muted">{itemMeta(item)}</span>
      </div>
    </div>
  );
}
```

`material-viewer.tsx`:

```tsx
'use client';
import { Search } from 'lucide-react';
import { useTranslations } from 'next-intl';
import { useEffect, useMemo, useRef, useState } from 'react';
import { Alert, Button, CollapsibleSection, EmptyState, Input, Skeleton } from '@/components/ui';
import { useCourseMaterial } from '@/lib/material/hooks';
import { filterByTitle, flattenItems } from '@/lib/material/outline';
import { ItemViewer } from './item-viewer';
import { itemMeta, KindIcon } from './item-meta';

/** Visor del estudiante (spec §6): solo lo publicado, secciones plegables, buscador por título y anterior/siguiente. */
export function MaterialViewer({ courseId }: { courseId: string }) {
  const t = useTranslations('material');
  const tc = useTranslations('common');
  const { data, isPending, isError, refetch } = useCourseMaterial(courseId, 'student');
  const [query, setQuery] = useState('');
  const [currentId, setCurrentId] = useState<string | null>(null);
  const lastOpened = useRef<string | null>(null);
  const sections = useMemo(() => (data ? filterByTitle(data.sections, query) : []), [data, query]);
  const flat = useMemo(() => (data ? flattenItems(data.sections) : []), [data]);

  useEffect(() => {
    if (currentId === null && lastOpened.current) document.getElementById(`material-item-${lastOpened.current}`)?.focus();
  }, [currentId]);

  if (isPending) return <div className="grid gap-5" aria-busy="true"><Skeleton className="h-control" /><Skeleton className="h-16" /><Skeleton className="h-16" /></div>;
  if (isError || !data) {
    return <Alert tone="danger" action={<Button variant="secondary" size="sm" onClick={() => void refetch()}>{tc('retry')}</Button>}>{t('loadError')}</Alert>;
  }
  if (data.sections.length === 0) return <EmptyState title={t('emptyStudentTitle')} description={t('emptyStudent')} />;

  const index = flat.findIndex((f) => f.item.id === currentId);
  if (index >= 0) {
    const go = (i: number) => { lastOpened.current = flat[i]!.item.id; setCurrentId(flat[i]!.item.id); };
    return (
      <ItemViewer entry={flat[index]!} position={index + 1} total={flat.length} onBack={() => setCurrentId(null)}
        onPrevious={index > 0 ? () => go(index - 1) : undefined} onNext={index < flat.length - 1 ? () => go(index + 1) : undefined} />
    );
  }

  const open = (id: string) => { lastOpened.current = id; setCurrentId(id); };
  return (
    <div className="grid gap-6">
      <Input type="search" aria-label={t('search')} placeholder={t('search')} value={query} onChange={(e) => setQuery(e.target.value)}
        leadingIcon={<Search aria-hidden strokeWidth={1.75} />} />
      {sections.length === 0 ? <EmptyState illustration="search" title={t('searchEmpty', { query: query.trim() })} /> : sections.map((s) => (
        <CollapsibleSection key={s.id} title={s.title} meta={t('itemCount', { count: s.items.length })} open={query.trim() ? true : undefined}>
          {s.summary ? <p className="mb-5 whitespace-pre-line text-sm text-fg-muted">{s.summary}</p> : null}
          <ul className="grid gap-2">
            {s.items.map((item) => (
              <li key={item.id}>
                <button type="button" id={`material-item-${item.id}`} onClick={() => open(item.id)}
                  className="flex w-full items-center gap-4 rounded-lg px-3 py-3 text-left transition-colors duration-150 hover:bg-fill-subtle focus-visible:focus-ring">
                  <KindIcon kind={item.kind} />
                  <span className="min-w-0 flex-1 truncate text-sm font-medium text-fg-primary">{item.title}</span>
                  <span className="shrink-0 text-xs text-fg-muted">{itemMeta(item)}</span>
                </button>
              </li>
            ))}
          </ul>
        </CollapsibleSection>
      ))}
    </div>
  );
}
```

- [ ] **Step 4: Ejecutar y ver que pasa**

Run: `cd frontend && pnpm vitest run "src/app/tenant/(app)/courses/[id]/content" && pnpm lint && pnpm typecheck`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add "frontend/src/app/tenant/(app)/courses/[id]/content"
git commit -m "feat(frontend): visor del estudiante con buscador, secciones plegables, anterior/siguiente, PDF en línea y descarga

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 23: Pestaña «Contenido» en la ficha del curso y presupuesto de bundle

**Files:**
- Create: `frontend/src/app/tenant/(app)/courses/[id]/content/{content-tab,lazy}.tsx`
- Create: `frontend/src/app/tenant/(app)/courses/[id]/content/content-tab.test.tsx`
- Modify: `frontend/src/app/tenant/(app)/courses/[id]/course-view.tsx` (l. 1-37: import, `showContent`, `defaultValue`, trigger y contenido)
- Modify: `frontend/src/app/tenant/(app)/courses/[id]/overview.tsx` (l. 22: quitar el párrafo `contentSoon`)
- Modify: `frontend/messages/es.json`, `frontend/messages/en.json` (borrar `courses.contentSoon`)

**Interfaces:**
- Consumes: `ContentEditor` (Tasks 20-21), `MaterialViewer` (Task 22), `Switch`, `Skeleton`; `CourseAccess.canUpdate`, `myRoles` (props existentes de `CourseView`).
- Produces: `LazyContentEditor`, `LazyMaterialViewer` (`next/dynamic`); `ContentTab({ courseId, canEdit })` con el interruptor «Ver como estudiante»; pestaña `content` (por defecto para quien edita o está matriculado).

- [ ] **Step 1: Escribir el test que falla**

`content-tab.test.tsx`:

```tsx
import { renderWithProviders as render, screen, userEvent, waitFor } from '@/test/render';
import { ContentTab } from './content-tab';

const material = { courseId: 'c1', canEdit: true, sections: [] };

describe('ContentTab', () => {
  beforeEach(() => vi.restoreAllMocks());

  it('students get the viewer only', async () => {
    const calls: string[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => { calls.push(String(input)); return Response.json(material); });
    render(<ContentTab courseId="c1" canEdit={false} />);
    expect(await screen.findByText('Todavía no hay contenido')).toBeInTheDocument();
    expect(screen.queryByRole('switch', { name: 'Ver como estudiante' })).toBeNull();
    expect(calls).toContain('/bff/tenant/courses/c1/material?view=student');
  });

  it('editors switch between the editor and the student preview', async () => {
    const calls: string[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => {
      calls.push(String(input));
      if (String(input).endsWith('/quota')) return Response.json({ fileBytesUsed: 0, fileBytesLimit: 10, maxFileBytes: 5 });
      return Response.json(material);
    });
    render(<ContentTab courseId="c1" canEdit />);
    expect(await screen.findByText('Este curso aún no tiene contenido')).toBeInTheDocument();
    await userEvent.click(screen.getByRole('switch', { name: 'Ver como estudiante' }));
    expect(await screen.findByText('Todavía no hay contenido')).toBeInTheDocument();
    await waitFor(() => expect(calls).toContain('/bff/tenant/courses/c1/material?view=student'));
  });
});
```

- [ ] **Step 2: Ejecutarlo y ver que falla**

Run: `cd frontend && pnpm vitest run "src/app/tenant/(app)/courses/[id]/content/content-tab.test.tsx"`
Expected: FAIL — `Failed to resolve import "./content-tab"`.

- [ ] **Step 3: Implementación mínima**

`content/lazy.tsx`:

```tsx
'use client';
import dynamic from 'next/dynamic';
import { Skeleton } from '@/components/ui/skeleton';

const loading = () => <div className="grid gap-5" aria-hidden><Skeleton className="h-16" /><Skeleton className="h-16" /></div>;

/** Editor y visor en chunks propios: la ficha del curso no los descarga hasta abrir la pestaña (presupuesto de bundle). */
export const LazyContentEditor = dynamic(() => import('./content-editor').then((m) => m.ContentEditor), { loading });
export const LazyMaterialViewer = dynamic(() => import('./material-viewer').then((m) => m.MaterialViewer), { loading });
```

`content/content-tab.tsx`:

```tsx
'use client';
import { useTranslations } from 'next-intl';
import { useState } from 'react';
import { Switch } from '@/components/ui';
import { LazyContentEditor, LazyMaterialViewer } from './lazy';

/** Quien edita trabaja en el sitio y puede previsualizar lo que ve un estudiante; el resto ve el visor. */
export function ContentTab({ courseId, canEdit }: { courseId: string; canEdit: boolean }) {
  const t = useTranslations('material');
  const [preview, setPreview] = useState(false);
  if (!canEdit) return <LazyMaterialViewer courseId={courseId} />;
  return (
    <div className="grid gap-7">
      <div className="flex justify-end">
        <Switch id="material-preview" checked={preview} onCheckedChange={setPreview} label={t('previewAsStudent')} />
      </div>
      {preview ? <LazyMaterialViewer courseId={courseId} /> : <LazyContentEditor courseId={courseId} />}
    </div>
  );
}
```

`course-view.tsx`: añade `import { ContentTab } from './content/content-tab';`, la variable y la pestaña:

```tsx
  const showPeople = caps.canViewEnrolments;
  const showContent = caps.canUpdate || myRoles.length > 0;
```

```tsx
      <Tabs defaultValue={showContent ? 'content' : 'overview'}>
        <TabsList aria-label={t('tabsLabel')}>
          {showContent ? <TabsTrigger value="content">{t('tabContent')}</TabsTrigger> : null}
          <TabsTrigger value="overview">{t('tabOverview')}</TabsTrigger>
          {showPeople ? <TabsTrigger value="participants">{t('tabParticipants')}</TabsTrigger> : null}
          {showPeople ? <TabsTrigger value="methods">{t('tabMethods')}</TabsTrigger> : null}
          {caps.canUpdate ? <TabsTrigger value="settings">{t('tabSettings')}</TabsTrigger> : null}
        </TabsList>
        {showContent ? <TabsContent value="content"><ContentTab courseId={course.id} canEdit={caps.canUpdate} /></TabsContent> : null}
        <TabsContent value="overview"><Overview course={course} selfOptions={selfOptions} myRoles={myRoles} /></TabsContent>
```

(el resto de `TabsContent` no cambia).

`overview.tsx` l. 22: borra `<p className="text-sm text-fg-muted">{t('contentSoon')}</p>`. En `messages/es.json` y `messages/en.json` borra la clave `courses.contentSoon`.

- [ ] **Step 4: Ejecutar tests, lint, tipos y presupuesto**

Run: `cd frontend && pnpm vitest run "src/app/tenant/(app)/courses" && pnpm lint && pnpm typecheck && pnpm build`
Expected: PASS; `check-bundle.mjs` imprime `/courses/[id]` por debajo de 300 KB (antes 241 KB; editor + visor en lazy ≈ 20-30 KB). Si supera el límite: mover `AddFileDialog`/`AddLinkDialog`/`ScheduleDialog` a `next/dynamic` dentro de `content/lazy.tsx` (mismo patrón) y repetir.

- [ ] **Step 5: Commit**

```bash
git add "frontend/src/app/tenant/(app)/courses/[id]" frontend/messages/es.json frontend/messages/en.json
git commit -m "feat(frontend): pestaña Contenido en la ficha del curso con vista previa de estudiante

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 24: Portal superadmin — cuotas por defecto y por institución

**Files:**
- Create: `frontend/src/lib/material/units.ts`, `frontend/src/lib/material/units.test.ts`
- Create: `frontend/src/app/platform/console/settings/material/{page,quota-defaults-form}.tsx`, `quota-defaults-form.test.tsx`
- Create: `frontend/src/app/platform/console/tenants/[id]/tenant-quota-card.tsx`, `tenant-quota-card.test.tsx`
- Modify: `frontend/src/app/platform/console/tenants/[id]/page.tsx` (l. 22-23: pedir la cuota; tras la `Card` de l. 28-38: tarjeta nueva)
- Modify: `frontend/src/components/app/platform-shell.tsx` (import `Gauge`; l. 35-36: entrada de menú)
- Modify: `frontend/messages/es.json`, `frontend/messages/en.json` (`nav.materialQuotas`, espacio `platformQuota`)

**Interfaces:**
- Consumes: `GET|PUT /api/platform/material/quota-defaults`, `GET|PUT /api/platform/tenants/{tenantId}/quota` (Task 14); `QuotaDefaultsDto`, `TenantQuotaDto` (Task 17); `QuotaBar` (Task 18); `requireSession`, `serverApi` (`lib/auth/server`); `api` (`lib/api/client`).
- Produces: `bytesToMb(n)`, `mbToBytes(mb)`, `parseMb(raw): number | null`; ruta `/console/settings/material`; `QuotaDefaultsForm({ initial })`; `TenantQuotaCard({ tenantId, initial })`; clave `nav.materialQuotas`; espacio `platformQuota`.

- [ ] **Step 1: Escribir los tests que fallan**

`units.test.ts`:

```ts
import { bytesToMb, mbToBytes, parseMb } from './units';

describe('quota units', () => {
  it('converts between bytes and MiB and validates input', () => {
    expect(bytesToMb(209_715_200)).toBe(200);
    expect(mbToBytes(5120)).toBe(5_368_709_120);
    expect(parseMb(' 200 ')).toBe(200);
    expect(parseMb('0')).toBeNull();
    expect(parseMb('1.5')).toBeNull();
    expect(parseMb('-3')).toBeNull();
    expect(parseMb('abc')).toBeNull();
  });
});
```

`quota-defaults-form.test.tsx`:

```tsx
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, waitFor } from '@/test/render';
import { QuotaDefaultsForm } from './quota-defaults-form';

vi.mock('next/navigation', () => ({ useRouter: () => ({ refresh: vi.fn() }) }));

describe('QuotaDefaultsForm', () => {
  beforeEach(() => vi.restoreAllMocks());

  it('edits defaults in MiB and sends bytes', async () => {
    const calls: { url: string; body: unknown }[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
      calls.push({ url: String(input), body: init?.body ? JSON.parse(String(init.body)) : undefined });
      return Response.json({ fileBytesLimit: 1_073_741_824, maxFileBytes: 104_857_600 });
    });
    const { container } = render(<QuotaDefaultsForm initial={{ fileBytesLimit: 5_368_709_120, maxFileBytes: 209_715_200 }} />);
    const limit = screen.getByRole('textbox', { name: /Espacio total de archivos/ });
    expect(limit).toHaveValue('5120');
    await expectNoA11yViolations(container);
    await userEvent.clear(limit);
    await userEvent.type(limit, '0');
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    expect(screen.getByText('Escribe un número entero mayor que cero.')).toBeInTheDocument();
    await userEvent.clear(limit);
    await userEvent.type(limit, '1024');
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(calls).toContainEqual({ url: '/bff/platform/material/quota-defaults', body: { fileBytesLimit: 1_073_741_824, maxFileBytes: 209_715_200 } }));
  });
});
```

`tenant-quota-card.test.tsx`:

```tsx
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, waitFor } from '@/test/render';
import { TenantQuotaCard } from './tenant-quota-card';

const initial = { tenantId: 't1', fileBytesLimit: null, maxFileBytes: null, effectiveFileBytesLimit: 5_368_709_120, effectiveMaxFileBytes: 209_715_200, fileBytesUsed: 1_073_741_824 };

describe('TenantQuotaCard', () => {
  beforeEach(() => vi.restoreAllMocks());

  it('shows usage and saves overrides, empty meaning the default', async () => {
    const calls: { url: string; body: unknown }[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
      calls.push({ url: String(input), body: init?.body ? JSON.parse(String(init.body)) : undefined });
      return Response.json({ ...initial, fileBytesLimit: 2_147_483_648, effectiveFileBytesLimit: 2_147_483_648 });
    });
    const { container } = render(<TenantQuotaCard tenantId="t1" initial={initial} />);
    expect(screen.getByRole('meter', { name: 'Espacio de archivos en uso' })).toHaveAttribute('aria-valuetext', '1.00 GB de 5.00 GB');
    await expectNoA11yViolations(container);
    await userEvent.type(screen.getByRole('textbox', { name: /Espacio total de archivos/ }), '2048');
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(calls).toContainEqual({ url: '/bff/platform/tenants/t1/quota', body: { fileBytesLimit: 2_147_483_648, maxFileBytes: null } }));
    expect(await screen.findByRole('meter', { name: 'Espacio de archivos en uso' })).toHaveAttribute('aria-valuetext', '1.00 GB de 2.00 GB');
  });
});
```

- [ ] **Step 2: Ejecutarlos y ver que fallan**

Run: `cd frontend && pnpm vitest run src/lib/material/units.test.ts src/app/platform/console`
Expected: FAIL — `Failed to resolve import "./units"` / `"./quota-defaults-form"` / `"./tenant-quota-card"`.

- [ ] **Step 3: Implementación mínima**

`lib/material/units.ts`:

```ts
const MB = 1024 * 1024;

export const bytesToMb = (bytes: number) => Math.round(bytes / MB);
export const mbToBytes = (mb: number) => mb * MB;

/** Entero positivo de MiB (lo que escribe el superadministrador) o null si no es válido. */
export function parseMb(raw: string): number | null {
  const s = raw.trim();
  if (!/^\d+$/.test(s)) return null;
  const n = Number(s);
  return n > 0 && Number.isSafeInteger(n * MB) ? n : null;
}
```

`platform/console/settings/material/quota-defaults-form.tsx`:

```tsx
'use client';
import { useTranslations } from 'next-intl';
import { useRouter } from 'next/navigation';
import { useState, type FormEvent } from 'react';
import { Alert, Button, Card, CardContent, CardDescription, CardHeader, CardTitle, Field, Input, useToast } from '@/components/ui';
import { api } from '@/lib/api/client';
import { isApiError } from '@/lib/api/problem';
import type { QuotaDefaultsDto } from '@/lib/api/types';
import { bytesToMb, mbToBytes, parseMb } from '@/lib/material/units';

export function QuotaDefaultsForm({ initial }: { initial: QuotaDefaultsDto }) {
  const t = useTranslations('platformQuota');
  const tc = useTranslations('common');
  const te = useTranslations('errors');
  const { toast } = useToast();
  const router = useRouter();
  const [limit, setLimit] = useState(String(bytesToMb(initial.fileBytesLimit)));
  const [max, setMax] = useState(String(bytesToMb(initial.maxFileBytes)));
  const [errors, setErrors] = useState<{ limit?: string; max?: string }>({});
  const [formError, setFormError] = useState<string | null>(null);
  const [pending, setPending] = useState(false);

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    const l = parseMb(limit);
    const m = parseMb(max);
    setErrors({ limit: l === null ? t('invalid') : undefined, max: m === null ? t('invalid') : undefined });
    if (l === null || m === null) return;
    setPending(true);
    setFormError(null);
    try {
      await api.put<QuotaDefaultsDto>('platform/material/quota-defaults', { fileBytesLimit: mbToBytes(l), maxFileBytes: mbToBytes(m) });
      toast({ title: t('saved'), tone: 'success' });
      router.refresh();
    } catch (err) {
      setFormError(isApiError(err) && err.message ? err.message : te('generic'));
    } finally {
      setPending(false);
    }
  };

  return (
    <Card>
      <CardHeader><CardTitle>{t('defaultsTitle')}</CardTitle><CardDescription>{t('defaultsBody')}</CardDescription></CardHeader>
      <CardContent>
        <form onSubmit={submit} noValidate className="grid max-w-md gap-7">
          {formError ? <Alert tone="danger">{formError}</Alert> : null}
          <Field htmlFor="qd-limit" label={t('fileBytesLimit')} error={errors.limit} required requiredLabel={tc('required')}>
            <Input id="qd-limit" inputMode="numeric" value={limit} onChange={(e) => setLimit(e.target.value)} invalid={Boolean(errors.limit)} />
          </Field>
          <Field htmlFor="qd-max" label={t('maxFileBytes')} error={errors.max} required requiredLabel={tc('required')}>
            <Input id="qd-max" inputMode="numeric" value={max} onChange={(e) => setMax(e.target.value)} invalid={Boolean(errors.max)} />
          </Field>
          <div><Button type="submit" loading={pending}>{tc('save')}</Button></div>
        </form>
      </CardContent>
    </Card>
  );
}
```

`platform/console/settings/material/page.tsx`:

```tsx
import { getTranslations } from 'next-intl/server';
import { PageHeader } from '@/components/app/page-header';
import type { QuotaDefaultsDto } from '@/lib/api/types';
import { requireSession, serverApi } from '@/lib/auth/server';
import { QuotaDefaultsForm } from './quota-defaults-form';

export default async function MaterialQuotaPage() {
  const t = await getTranslations('platformQuota');
  const { access } = await requireSession('/console/settings/material');
  const defaults = await serverApi<QuotaDefaultsDto>('/api/platform/material/quota-defaults', access);
  return (
    <>
      <PageHeader title={t('title')} description={t('description')} />
      <QuotaDefaultsForm initial={defaults} />
    </>
  );
}
```

`platform/console/tenants/[id]/tenant-quota-card.tsx`:

```tsx
'use client';
import { useTranslations } from 'next-intl';
import { useState, type FormEvent } from 'react';
import { Alert, Button, Card, CardContent, CardDescription, CardHeader, CardTitle, Field, Input, QuotaBar, useToast } from '@/components/ui';
import { api } from '@/lib/api/client';
import { isApiError } from '@/lib/api/problem';
import type { TenantQuotaDto } from '@/lib/api/types';
import { bytesToMb, mbToBytes, parseMb } from '@/lib/material/units';
import { formatBytes } from '@/lib/utils/datetime';

const toField = (n: number | null) => (n == null ? '' : String(bytesToMb(n)));

export function TenantQuotaCard({ tenantId, initial }: { tenantId: string; initial: TenantQuotaDto }) {
  const t = useTranslations('platformQuota');
  const tc = useTranslations('common');
  const te = useTranslations('errors');
  const { toast } = useToast();
  const [quota, setQuota] = useState(initial);
  const [limit, setLimit] = useState(toField(initial.fileBytesLimit));
  const [max, setMax] = useState(toField(initial.maxFileBytes));
  const [errors, setErrors] = useState<{ limit?: string; max?: string }>({});
  const [formError, setFormError] = useState<string | null>(null);
  const [pending, setPending] = useState(false);

  /** Vacío = valor por defecto (null); si no, MiB enteros positivos. */
  const read = (raw: string): number | null | undefined => (raw.trim() === '' ? null : parseMb(raw) ?? undefined);

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    const l = read(limit);
    const m = read(max);
    setErrors({ limit: l === undefined ? t('invalid') : undefined, max: m === undefined ? t('invalid') : undefined });
    if (l === undefined || m === undefined) return;
    setPending(true);
    setFormError(null);
    try {
      const saved = await api.put<TenantQuotaDto>(`platform/tenants/${encodeURIComponent(tenantId)}/quota`, {
        fileBytesLimit: l === null ? null : mbToBytes(l), maxFileBytes: m === null ? null : mbToBytes(m),
      });
      setQuota(saved);
      toast({ title: t('saved'), tone: 'success' });
    } catch (err) {
      setFormError(isApiError(err) && err.message ? err.message : te('generic'));
    } finally {
      setPending(false);
    }
  };

  return (
    <Card>
      <CardHeader><CardTitle>{t('tenantTitle')}</CardTitle><CardDescription>{t('tenantBody')}</CardDescription></CardHeader>
      <CardContent className="grid gap-7">
        <QuotaBar label={t('usage')} value={quota.fileBytesUsed} max={quota.effectiveFileBytesLimit}
          valueText={t('usageValue', { used: formatBytes(quota.fileBytesUsed), limit: formatBytes(quota.effectiveFileBytesLimit) })} />
        <form onSubmit={submit} noValidate className="grid max-w-md gap-7">
          {formError ? <Alert tone="danger">{formError}</Alert> : null}
          <Field htmlFor="tq-limit" label={t('fileBytesLimit')} error={errors.limit} help={t('defaultValue', { value: formatBytes(quota.effectiveFileBytesLimit) })}>
            <Input id="tq-limit" inputMode="numeric" value={limit} onChange={(e) => setLimit(e.target.value)} invalid={Boolean(errors.limit)} />
          </Field>
          <Field htmlFor="tq-max" label={t('maxFileBytes')} error={errors.max} help={t('defaultValue', { value: formatBytes(quota.effectiveMaxFileBytes) })}>
            <Input id="tq-max" inputMode="numeric" value={max} onChange={(e) => setMax(e.target.value)} invalid={Boolean(errors.max)} />
          </Field>
          <div><Button type="submit" loading={pending}>{tc('save')}</Button></div>
        </form>
      </CardContent>
    </Card>
  );
}
```

`platform/console/tenants/[id]/page.tsx`: importa `TenantQuotaDto` y `TenantQuotaCard`; pide la cuota junto al tenant y añade la tarjeta tras la `Card` existente:

```tsx
  const [tenant, quota] = await Promise.all([
    serverApi<TenantInfo>(`/api/platform/tenants/${id}`, access),
    serverApi<TenantQuotaDto>(`/api/platform/tenants/${id}/quota`, access),
  ]);
```

```tsx
      <div className="mt-7"><TenantQuotaCard tenantId={tenant.id} initial={quota} /></div>
```

`platform-shell.tsx`: añade `Gauge` al import de `lucide-react` y, tras la entrada de almacenamiento:

```tsx
      { href: '/console/settings/material', label: t('materialQuotas'), icon: Gauge },
```

Textos — `es.json`: en `nav` `"materialQuotas": "Cuotas de material"` y:

```json
"platformQuota": {
  "title": "Cuotas de material",
  "description": "Límites de espacio para los archivos de los cursos. Cada institución puede tener los suyos.",
  "defaultsTitle": "Valores por defecto",
  "defaultsBody": "Se aplican a las instituciones que no tienen cuota propia.",
  "fileBytesLimit": "Espacio total de archivos (MB)",
  "maxFileBytes": "Tamaño máximo por archivo (MB)",
  "saved": "Cuotas guardadas",
  "invalid": "Escribe un número entero mayor que cero.",
  "tenantTitle": "Cuotas de material",
  "tenantBody": "Deja un campo vacío para usar el valor por defecto de la plataforma.",
  "usage": "Espacio de archivos en uso",
  "usageValue": "{used} de {limit}",
  "defaultValue": "Vigente: {value}"
}
```

`en.json`: en `nav` `"materialQuotas": "Material quotas"` y:

```json
"platformQuota": {
  "title": "Material quotas",
  "description": "Storage limits for course files. Each institution can have its own.",
  "defaultsTitle": "Defaults",
  "defaultsBody": "They apply to institutions without their own quota.",
  "fileBytesLimit": "Total file storage (MB)",
  "maxFileBytes": "Maximum size per file (MB)",
  "saved": "Quotas saved",
  "invalid": "Enter a whole number greater than zero.",
  "tenantTitle": "Material quotas",
  "tenantBody": "Leave a field empty to use the platform default.",
  "usage": "File storage in use",
  "usageValue": "{used} of {limit}",
  "defaultValue": "In effect: {value}"
}
```

- [ ] **Step 4: Ejecutar y ver que pasa**

Run: `cd frontend && pnpm vitest run src/lib/material src/app/platform src/lib/i18n src/components/app && pnpm lint && pnpm typecheck`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add frontend/src/lib/material/units.ts frontend/src/lib/material/units.test.ts frontend/src/app/platform/console \
  frontend/src/components/app/platform-shell.tsx frontend/messages/es.json frontend/messages/en.json
git commit -m "feat(frontend): cuotas de material por defecto y por institución en el portal superadmin

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 25: Pulido de interfaz (criterios de `emil-design-eng`, dentro de los tokens)

**Files:**
- Modify: `frontend/src/components/ui/sortable-list.tsx` (clases del `li` y del asa; indicador de soltado)
- Modify: `frontend/src/components/ui/inline-editable-text.tsx` (altura estable entre texto y campo)
- Modify: `frontend/src/app/tenant/(app)/courses/[id]/content/item-viewer.tsx` (entrada del `article`)
- Modify: `frontend/src/components/ui/__tests__/{sortable-list,material-ui}.test.tsx`, `frontend/src/app/tenant/(app)/courses/[id]/content/material-viewer.test.tsx` (aserciones nuevas)

**Interfaces:**
- Consumes: componentes de las Tasks 18-22; utilidades de `tw-animate-css` ya usadas por `Dialog` (`animate-in`, `fade-in-0`, `slide-in-from-bottom-*`).
- Produces: sin cambios de API; solo comportamiento visual y de movimiento.

- [ ] **Step 1: Repasar con la skill**

Carga la skill `emil-design-eng` y revisa estas superficies con sus criterios: respuesta inmediata al pulsar (escala breve en el asa), movimientos cortos (150-200 ms) con `ease-out`, animar solo `transform`/`opacity`, nada animado cuando la acción viene del teclado (reordenar con flechas = instantáneo), sin saltos de maquetación al pasar de texto a campo, y todo desactivado con `prefers-reduced-motion`. Lo que la skill proponga fuera de esta lista se anota como mejora en `memory/knowledge/aprendizajes.md` (Task 27), no se implementa aquí.

- [ ] **Step 2: Escribir los tests que fallan**

En `sortable-list.test.tsx`, dentro del primer test, tras pulsar Espacio la primera vez:

```tsx
    const grabbed = screen.getAllByRole('listitem').find((li) => li.getAttribute('data-state') === 'grabbed')!;
    expect(grabbed.className).toContain('scale-[1.01]');
    expect(grabbed.className).toContain('motion-reduce:scale-100');
    expect(screen.getByRole('button', { name: 'Reordenar «Beta»' }).className).toContain('active:scale-95');
```

En `material-ui.test.tsx`, en el primer test de `InlineEditableText`, antes del clic y después de abrir el campo:

```tsx
    expect(screen.getByRole('button', { name: 'Renombrar «Unidad 1»' }).className).toContain('h-control-sm');
```

```tsx
    expect(input.className).toContain('h-control-sm');
```

En `material-viewer.test.tsx`, tras abrir «Clase grabada»:

```tsx
    const article = screen.getByRole('article');
    expect(article.className).toContain('animate-in');
    expect(article.className).toContain('motion-reduce:animate-none');
```

- [ ] **Step 3: Ejecutarlos y ver que fallan**

Run: `cd frontend && pnpm vitest run src/components/ui "src/app/tenant/(app)/courses/[id]/content/material-viewer.test.tsx"`
Expected: FAIL — `expected '…' to contain 'scale-[1.01]'` (y las otras dos clases).

- [ ] **Step 4: Implementación mínima**

`sortable-list.tsx` — clases del `li`:

```tsx
              className={cn('relative list-none rounded-lg transition-[box-shadow,opacity,transform] duration-150 ease-out motion-reduce:transition-none',
                isGrabbed && 'scale-[1.01] shadow-md ring-2 ring-accent motion-reduce:scale-100', dragging === item.id && 'opacity-50')}>
```

asa:

```tsx
              className="cursor-grab touch-none transition-[color,background-color,transform] duration-100 ease-out active:scale-95 active:cursor-grabbing motion-reduce:active:scale-100">
```

indicadores de soltado (los dos `span`): añade `animate-in fade-in-0 duration-150 motion-reduce:animate-none` a su `className`.

`inline-editable-text.tsx`: añade `h-control-sm` al `className` del botón (el campo ya lo usa), de modo que alternar texto/campo no mueve la fila.

`item-viewer.tsx`: el `article` pasa a

```tsx
    <article key={item.id} aria-labelledby={titleId} className="grid gap-6 animate-in fade-in-0 slide-in-from-bottom-1 duration-200 ease-out motion-reduce:animate-none">
```

- [ ] **Step 5: Ejecutar, revisar en `/design` y en el curso**

Run: `cd frontend && pnpm vitest run && pnpm lint`
Expected: PASS. Después `pnpm dev`, abre `http://<slug>.localhost:3000/design` (QuotaBar, InlineEditableText, CollapsibleSection, SortableList) y un curso con material; comprueba con «Emular prefers-reduced-motion» de las DevTools que nada se anima.

- [ ] **Step 6: Commit**

```bash
git add frontend/src/components/ui "frontend/src/app/tenant/(app)/courses/[id]/content"
git commit -m "feat(frontend): pulido de movimiento e interacción del material respetando reduced-motion

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 26: E2E del material (Playwright + axe)

**Files:**
- Create: `frontend/e2e/material-flows.spec.ts`
- Modify: `frontend/README.md` (sección «E2E»: variable `MEDIA_YOUTUBE_OEMBED_ENABLED=false` en el backend)

**Interfaces:**
- Consumes: fixtures `test`, `login`, `Tenant` (`e2e/fixtures.ts`), `expectAccessible` (`e2e/a11y.ts`); backend real (perfil `dev`, MinIO de `infra/docker-compose.dev.yml` en :9000) con `MEDIA_YOUTUBE_OEMBED_ENABLED=false`.
- Produces: dos flujos E2E: docente construye y publica el contenido / la alumna solo ve lo publicado; y el visor cabe en 375 px.

- [ ] **Step 1: Escribir el E2E**

```ts
import type { Page } from '@playwright/test';
import { expectAccessible } from './a11y';
import { expect, login, test, type Tenant } from './fixtures';

const PASSWORD = 'ClaveUser123!';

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

/** Ni YouTube ni miniaturas reales: el reproductor se sirve vacío desde la red simulada. */
async function stubYouTube(page: Page) {
  await page.route('https://www.youtube-nocookie.com/**', (r) => r.fulfill({ status: 200, contentType: 'text/html', body: '<!doctype html><title>Reproductor</title>' }));
  await page.route('https://i.ytimg.com/**', (r) => r.fulfill({ status: 404 }));
}

async function addFromMenu(page: Page, section: string, option: string) {
  await page.getByRole('button', { name: `Agregar a «${section}»` }).click();
  await page.getByRole('menuitem', { name: option }).click();
  return page.getByRole('dialog');
}

test('the teacher builds the content and the student only sees what is published', async ({ page, browser, tenant }) => {
  await stubYouTube(page);
  await login(page, tenant);
  await page.goto(`http://${tenant.host}/courses`);
  const studentId = await createUser(page, tenant, 'alumna-mat');
  const course = await call<{ id: string }>(page, 'POST', 'tenant/courses', { shortName: 'BIO101', fullName: 'Biología 101' });
  await call(page, 'POST', `tenant/courses/${course.id}/enrollments`, { userIds: [studentId], roleCode: 'student' });

  await page.goto(`http://${tenant.host}/courses/${course.id}`);
  await expect(page.getByRole('tab', { name: 'Contenido' })).toHaveAttribute('aria-selected', 'true');
  await page.getByRole('button', { name: 'Nueva sección' }).click();
  await page.getByRole('button', { name: 'Renombrar «Sección 1»' }).click();
  await page.getByRole('textbox', { name: 'Título' }).fill('Unidad 1');
  await page.keyboard.press('Enter');
  await expect(page.getByRole('button', { name: 'Renombrar «Unidad 1»' })).toBeVisible();

  let dialog = await addFromMenu(page, 'Unidad 1', 'Enlace o vídeo de YouTube');
  await dialog.getByRole('textbox', { name: /Dirección/ }).fill('https://youtu.be/dQw4w9WgXcQ');
  await expect(dialog.getByText('Vídeo de YouTube detectado')).toBeVisible();
  await dialog.getByRole('textbox', { name: 'Título' }).fill('Clase grabada');
  await dialog.getByRole('button', { name: 'Agregar' }).click();
  await expect(page.getByRole('button', { name: 'Renombrar «Clase grabada»' })).toBeVisible();

  dialog = await addFromMenu(page, 'Unidad 1', 'Enlace o vídeo de YouTube');
  await dialog.getByRole('textbox', { name: /Dirección/ }).fill('https://example.org/libro');
  await dialog.getByRole('textbox', { name: 'Título' }).fill('Bibliografía');
  await dialog.getByRole('button', { name: 'Agregar' }).click();
  await expect(page.getByRole('button', { name: 'Renombrar «Bibliografía»' })).toBeVisible();

  dialog = await addFromMenu(page, 'Unidad 1', 'Archivo');
  await dialog.getByLabel(/^Archivo/).setInputFiles({ name: 'guia.pdf', mimeType: 'application/pdf', buffer: Buffer.from('%PDF-1.4\n%%EOF\n') });
  await dialog.getByRole('button', { name: 'Subir' }).click();
  await expect(page.getByRole('button', { name: 'Renombrar «guia»' })).toBeVisible();
  await expect(page.getByRole('meter', { name: 'Espacio de archivos de la institución' })).toBeVisible();
  await expectAccessible(page);

  // Reordenar con el teclado: la bibliografía sube al primer lugar
  await page.getByRole('button', { name: 'Reordenar «Bibliografía»' }).focus();
  await page.keyboard.press('Space');
  await page.keyboard.press('ArrowUp');
  await page.keyboard.press('Space');
  await expect(page.getByRole('list', { name: 'Elementos de «Unidad 1»' }).getByRole('listitem').first()).toContainText('Bibliografía');

  // Publicar sección, vídeo y PDF; la bibliografía queda en borrador
  await page.getByRole('button', { name: 'Acciones de la sección «Unidad 1»' }).click();
  await page.getByRole('menuitem', { name: 'Publicar' }).click();
  for (const title of ['Clase grabada', 'guia']) {
    await page.getByRole('button', { name: `Acciones de «${title}»` }).click();
    await page.getByRole('menuitem', { name: 'Publicar' }).click();
  }
  await page.getByRole('switch', { name: 'Ver como estudiante' }).click();
  await expect(page.getByRole('button', { name: /Clase grabada/ })).toBeVisible();
  await expect(page.getByRole('button', { name: /Bibliografía/ })).toHaveCount(0);

  const ctx = await browser.newContext();
  const student = await ctx.newPage();
  await stubYouTube(student);
  await loginAs(student, tenant, 'alumna-mat');
  await student.goto(`http://${tenant.host}/courses/${course.id}`);
  await expect(student.getByRole('switch', { name: 'Ver como estudiante' })).toHaveCount(0);
  await student.getByRole('button', { name: /Clase grabada/ }).click();
  await expect(student.locator('iframe[src="https://www.youtube-nocookie.com/embed/dQw4w9WgXcQ"]')).toBeVisible();
  await student.getByRole('button', { name: 'Siguiente' }).click();
  await expect(student.getByRole('heading', { name: 'guia' })).toBeVisible();
  await expect(student.locator('iframe[title="Documento: guia"]')).toBeVisible();
  await expectAccessible(student);
  await ctx.close();
});

test('the student viewer fits a phone screen', async ({ browser, page, tenant }) => {
  await login(page, tenant);
  await page.goto(`http://${tenant.host}/courses`);
  const course = await call<{ id: string }>(page, 'POST', 'tenant/courses', { shortName: 'MOV101', fullName: 'Curso móvil' });
  const section = await call<{ id: string }>(page, 'POST', `tenant/courses/${course.id}/sections`, { title: 'Semana 1 con un título largo para probar el ajuste' });
  const link = await call<{ id: string }>(page, 'POST', `tenant/sections/${section.id}/items`, { kind: 'LINK', url: 'https://example.org/una/ruta/muy/larga/que/no/debe/desbordar', title: 'Lectura' });
  await call(page, 'PUT', `tenant/sections/${section.id}/publication`, { status: 'PUBLISHED' });
  await call(page, 'PUT', `tenant/items/${link.id}/publication`, { status: 'PUBLISHED' });
  const studentId = await createUser(page, tenant, 'alumna-movil');
  await call(page, 'POST', `tenant/courses/${course.id}/enrollments`, { userIds: [studentId], roleCode: 'student' });

  const ctx = await browser.newContext({ viewport: { width: 375, height: 812 } });
  const phone = await ctx.newPage();
  await loginAs(phone, tenant, 'alumna-movil');
  await phone.goto(`http://${tenant.host}/courses/${course.id}`);
  await phone.getByRole('button', { name: /Lectura/ }).click();
  await expect(phone.getByRole('link', { name: /Abrir enlace/ })).toBeVisible();
  expect(await phone.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth)).toBe(true);
  await expectAccessible(phone);
  await ctx.close();
});
```

- [ ] **Step 2: Documentar la variable y ejecutar**

En `frontend/README.md`, sección «E2E», en el comando del backend añade `MEDIA_YOUTUBE_OEMBED_ENABLED=false` (sin llamadas a YouTube) y una viñeta: «El material de curso sube archivos al MinIO de `infra/docker-compose.dev.yml` (:9000); el reproductor de YouTube se simula con `page.route`».

Run (backend en marcha con `MEDIA_YOUTUBE_OEMBED_ENABLED=false PLATFORM_ADMIN_EMAIL=… ./mvnw -q spring-boot:run -Dspring-boot.run.profiles=dev`): `cd frontend && pnpm e2e e2e/material-flows.spec.ts`
Expected: 2 passed (axe sin violaciones).

- [ ] **Step 3: Commit**

```bash
git add frontend/e2e/material-flows.spec.ts frontend/README.md
git commit -m "test: E2E del material de curso (docente publica, estudiante ve lo publicado, móvil)

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 27: Documentación de despliegue, ADR 0026 y memoria

**Files:**
- Modify: `docs/deploy.md` (sección nueva «## 8. Material de curso (V11)» al final, tras §7)
- Create: `memory/decisions/0026-modelo-material-curso.md`
- Modify: `memory/context/estado-actual.md` (property `actualizado`, viñeta nueva en «Hecho (2026-10-07)», «En curso»)
- Modify: `memory/knowledge/aprendizajes.md` (property `actualizado`; bloque nuevo al final)
- Modify: `memory/00-index.md` (línea nueva tras la de «Catálogo, matrícula y respaldos», l. 24)
- Modify: `memory/tasks/backlog.md` (l. 57: numeración del REVOKE de `platform_audit`)

**Interfaces:**
- Consumes: todo lo anterior (nombres exactos de tablas, endpoints, claves y variables).
- Produces: guía de despliegue de V11, ADR aceptado y memoria al día (properties `tipo`, `estado`, `fecha`, `tags` para `dashboard.base`).

- [ ] **Step 1: `docs/deploy.md` §8**

```markdown
## 8. Material de curso (V11)

- **Migración `V11__material_contenido.sql`**: tablas `course_section`, `course_item`, `media_video`, `tenant_quota` (RLS forzada) y columna
  `asset.purpose` (`BRANDING` por defecto: los assets existentes no cambian). No hace backfill. Flyway aplica V11 aunque no exista V10, pero
  **después ya no aplicará una V10** (versión inferior a la última aplicada; el proyecto no activa `out-of-order` y la validación falla): el
  REVOKE de `platform_audit` que estaba reservado como V10 se numerará con la siguiente versión libre (V12 o superior).
- **Archivos**: van directos del navegador a R2 (PUT prefirmado) con el CORS que ya prepara «Preparar bucket». Tope técnico por PUT:
  `S3_MATERIAL_MAX_UPLOAD_BYTES` (por defecto 1 GiB); los límites de negocio son las cuotas.
- **Cuotas**: por defecto 5 GiB por institución y 200 MiB por archivo; se cambian en el portal (`/console/settings/material`) y por institución en
  su ficha (`/console/tenants/<id>`). `tenant_quota` no entra en los respaldos de la institución.
- **CSP del frontend**: `STORAGE_ORIGINS` debe incluir el origen de las URL prefirmadas (el endpoint S3 que emite el backend): ahora también se
  usa en `frame-src` (PDF en línea) y `media-src` (audio). YouTube (`www.youtube-nocookie.com`, `i.ytimg.com`) va fijo en la CSP.
- **YouTube**: el título se pide por oEmbed (3 s, sin redirecciones). `MEDIA_YOUTUBE_OEMBED_ENABLED=false` lo apaga (E2E o redes cerradas).
- **Tarea periódica**: publica lo programado cada `MATERIAL_PUBLISH_DELAY` (por defecto `PT1M`) con bloqueo asesor por institución; la lectura
  ya muestra lo programado en cuanto llega su fecha. Solo corre en la app pública (`platform-app` tiene `app.scheduling.enabled=false`).
- **Vídeos de Bunny**: fase 2 (aún no hay subida de vídeo; el editor lo indica).
```

En `memory/tasks/backlog.md` (l. 57) cambia «V10 (la V9 ya es catálogo/matrícula/respaldos)» por «V12 o la siguiente libre (V11 es el material de curso; una V10 ya no se aplicaría tras V11)».

- [ ] **Step 2: ADR 0026**

`memory/decisions/0026-modelo-material-curso.md`:

```markdown
---
tipo: adr
estado: aceptada
fecha: 2026-10-07
tags: [decision, material, contenido, cuotas, youtube]
---

# ADR-0026: Modelo del material de curso — secciones e ítems tipados, publicación por fecha y cuotas por institución

## Contexto
Los docentes deben organizar el material del curso (texto, archivos, enlaces y vídeo) y los estudiantes consumirlo
(spec `docs/superpowers/specs/2026-10-07-material-de-curso-y-bunny-diseno.md`). Moodle resuelve esto con un formulario por tipo, «modo edición»
y archivos identificados por una tupla de textos. La regla [[0025-archivos-solo-en-s3-videos-bunny]] obliga a que ningún byte viva en la plataforma.

## Decisión
- **Secciones (`course_section`) e ítems (`course_item`)** con `position` densa y UNIQUE diferible; toda reordenación toma un bloqueo asesor por
  curso (`material:<courseId>`) para que dos docentes no choquen.
- **Columnas tipadas por tipo de ítem** (`page_html`/`page_doc`, `asset_id`, `link_url`, `video_id`) con un CHECK que exige solo las del tipo; FK
  compuesta `(section_id, course_id)` para que un ítem no apunte a una sección de otro curso.
- **Publicación**: `DRAFT | PUBLISHED | SCHEDULED`; `publish_at` es la fecha de publicación (real o programada). La lectura trata lo programado con
  fecha alcanzada como publicado; una tarea periódica lo materializa y emite `ItemPublished`. Un ítem solo es visible si su sección también lo es.
- **Archivos** en `asset` con propósito `COURSE_MATERIAL` (tipos y tope propios; SVG y demás tipos activos siempre `attachment`); subida directa a
  R2 y `HEAD` al completar; el endpoint genérico de assets rechaza ese propósito.
- **Cuotas** (`tenant_quota` > ajuste de plataforma `material.default.*` > fábrica 5 GiB / 200 MiB): se comprueban al pedir el ticket y **otra vez
  al completar**; `tenant_quota` no se respalda (es de plataforma).
- **Vídeo**: módulo `media` con `media_video` (YouTube ahora, Bunny en la fase 2). Único global solo para el GUID de Bunny: el mismo vídeo de
  YouTube puede estar en varios cursos e instituciones.
- **Permisos**: editar = `course:update` en el nodo del curso; ver = `course:view` en el nodo y curso no oculto.

## Consecuencias
Edición en el sitio sin formularios por tipo, borrado sin huérfanos en R2 (también al borrar el curso, evento `CourseDeleted`) y cuotas fiables
ante subidas concurrentes. Costes: una consulta de assets y vídeos por vista (agrupada), un bloqueo por curso en cada reordenación y un
`SECURITY DEFINER` pendiente de resolver para el webhook de Bunny (con `FORCE ROW LEVEL SECURITY` y dueño sin BYPASSRLS no basta; ver plan de
la fase 1, «Puntos de extensión reservados»).

Relacionado: [[0025-archivos-solo-en-s3-videos-bunny]] · [[0017-almacenamiento-s3]] · [[0013-multitenancy-rls]] · [[0024-respaldo-nativo-institucion]] · [[decisions/README|ADR]]
```

- [ ] **Step 3: Memoria**

`memory/context/estado-actual.md`: cambia la property `actualizado: 2026-10-07` (si ya tiene esa fecha, se queda) y añade al final de «Hecho (2026-10-07)»:

```markdown
- **Material de curso, fase 1 (2026-10-07):** plan `docs/superpowers/plans/2026-10-07-material-fase-1-contenido-base.md` ([[0026-modelo-material-curso]]).
  Migración `V11` (secciones, ítems tipados, `media_video`, `tenant_quota`, `asset.purpose`); módulos `material` y `media`; archivos a R2 con
  propósito `COURSE_MATERIAL` y recomprobación de cuota al completar; enlaces y YouTube (`youtube-nocookie`, título por oEmbed); borrador /
  publicado / programado con tarea periódica; cuotas por defecto y por institución en el portal; pestaña «Contenido» con edición en el sitio,
  reordenar arrastrando y con teclado, «Ver como estudiante»; visor del estudiante con buscador, anterior/siguiente y PDF en línea. Pendiente:
  fase 2 (Bunny) y fase 3 (página rica, bandeja de subidas, acciones en bloque).
```

y en «En curso» sustituye la viñeta «Siguiente fase de dominio: secciones/contenido del curso…» por:

```markdown
- Material de curso, fase 2 (Bunny Stream): empezar por el spike de CORS de `video.bunnycdn.com/tusupload` y resolver el `SECURITY DEFINER` del webhook con RLS forzada.
```

`memory/knowledge/aprendizajes.md`: property `actualizado: 2026-10-07` y, al final:

```markdown
## 2026-10-07 (material de curso, fase 1)
- `Map.of` admite como máximo 10 pares: los registros de ajustes que crecen usan `Map.ofEntries`.
- Un UNIQUE global `(provider, external_id)` en una tabla con RLS filtra la existencia de filas de otras instituciones (el INSERT falla aunque la
  fila no se vea) y además impide reutilizar recursos públicos (YouTube): índice único parcial solo donde el id es global (Bunny).
- `FORCE ROW LEVEL SECURITY` también se aplica al dueño de la tabla si no es superusuario: una función `SECURITY DEFINER` del dueño no ve filas
  de otras instituciones (relevante para el webhook de Bunny).
- UNIQUE `DEFERRABLE INITIALLY DEFERRED` permite renumerar posiciones en una transacción, pero la violación aparece en el commit (500 difícil de
  traducir): se serializa con un bloqueo asesor por curso.
- La CSP necesita `media-src` para `<audio>` desde S3 y `frame-src` para PDF prefirmados; `img-src` no cubre ninguno de los dos.
- `Button asChild` del sistema de diseño no admite icono + texto como hijos múltiples (Slot): para un enlace con aspecto de botón, `buttonVariants` en el `<a>`.
```

`memory/00-index.md`, tras la línea de «Catálogo, matrícula y respaldos» (l. 24):

```markdown
- Material de curso (fase 1): spec `docs/superpowers/specs/2026-10-07-material-de-curso-y-bunny-diseno.md` · plan `docs/superpowers/plans/2026-10-07-material-fase-1-contenido-base.md` · ADR [[0026-modelo-material-curso]] · despliegue: `docs/deploy.md` §8
```

- [ ] **Step 4: Comprobar enlaces y properties**

Run: `grep -n "0026-modelo-material-curso" memory/00-index.md memory/context/estado-actual.md docs/deploy.md && head -6 memory/decisions/0026-modelo-material-curso.md`
Expected: tres coincidencias y el frontmatter con `tipo`, `estado`, `fecha`, `tags`.

- [ ] **Step 5: Commit**

```bash
git add docs/deploy.md memory/decisions/0026-modelo-material-curso.md memory/context/estado-actual.md memory/knowledge/aprendizajes.md \
  memory/00-index.md memory/tasks/backlog.md
git commit -m "docs: despliegue de V11, ADR 0026 del modelo de material y memoria al día

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 28: Verificación final

**Files:** ninguno (solo verificación; si algo falla, se corrige en la tarea dueña y se vuelve a ejecutar todo).

**Interfaces:**
- Consumes: todo lo anterior.
- Produces: evidencia de que la fase es desplegable.

- [ ] **Step 1: Backend completo**

Run: `cd backend && ./mvnw -q verify`
Expected: BUILD SUCCESS. Revisa en la salida que corrieron `MaterialSchemaTest`, `MaterialSectionsFlowTest`, `MaterialItemsFlowTest`, `MaterialPublicationFlowTest`, `MaterialSchedulerTest`, `MaterialQuotaFlowTest`, `MaterialFilesFlowTest`, `MaterialBackupTest`, `PlatformQuotaControllerTest`, `MediaServiceTest`, `OEmbedYouTubeTitlesTest`, `YouTubeLinksTest`, `LinkPolicyTest`, `AssetTypePolicyTest`, `AssetPurposeTest`, `RlsInvariantTest`, `ModularityTest`, `MessageBundlesTest`.

- [ ] **Step 2: Frontend completo**

Run: `cd frontend && export PATH=~/.nvm/versions/node/v24.14.0/bin:$PATH && pnpm lint && pnpm typecheck && pnpm test && pnpm build`
Expected: todo verde; `check-bundle.mjs` sin rutas por encima de 300 KB (anota la cifra de `/courses/[id]` y de `/console/tenants/[id]` para el estado del proyecto).

- [ ] **Step 3: E2E**

Run (backend `dev` con MinIO y `MEDIA_YOUTUBE_OEMBED_ENABLED=false`): `cd frontend && pnpm e2e`
Expected: toda la suite verde, incluidos los 2 flujos de `material-flows.spec.ts`.

- [ ] **Step 4: Registrar el resultado**

Añade a la viñeta del material en `memory/context/estado-actual.md` las cifras reales (tests del backend, tests de Vitest, KB de `/courses/[id]`, E2E) y haz commit:

```bash
git add memory/context/estado-actual.md
git commit -m "docs: verificación final del material de curso, fase 1

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```
