# Gestión de cursos en tabla Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Página `/admin/courses` con todos los cursos de la institución en una tabla filtrable, con edición en panel lateral y eliminación; `/courses` no cambia.

**Architecture:** Página de servidor `requireCapability('course:update')` que precarga la primera página; vista de cliente que consulta `tenant/courses` (ya paginado) con un filtro nuevo `status`. La edición reutiliza `PATCH /courses/{id}` y `POST /courses/{id}/move`; la eliminación, `DELETE /courses/{id}`.

**Tech Stack:** Spring Boot 3.4 / JPA (JPQL en `CourseRepository`), Next.js 15 + React 19 + TypeScript, next-intl, TanStack Query, Vitest + Testing Library, JUnit con `AbstractIntegrationTest`.

**Spec:** `docs/superpowers/specs/2026-11-23-gestion-de-cursos-en-tabla-diseno.md`

## Global Constraints

- Comentarios de código **en inglés**, formato Natural Docs (`Function:` / `Parameters:` / `Returns:` / `Throws:`; sin `@param` en Java). Textos de interfaz y claves i18n en español (`frontend/messages/es.json`) con su par en `en.json`.
- Permiso de la página: `course:update`. Crear: `course:create`. Eliminar: `course:delete`.
- No tocar `/courses` (`courses-view.tsx`, `page.tsx`) ni el panel `[id]/settings-panel.tsx` más allá de importar `periodChange` desde su nuevo sitio.
- Frontend exige Node 24 (nvm); sin `gh`. Trabajo directo a `main` al final, sin PR (CLAUDE.md).
- Sin tarjetas ni selector Lista | Tarjetas en esta página.

## Review Focus

- Filtro `status` inválido (`?status=xyz`) → 400 `VALIDATION`, no 500 ni ignorar en silencio.
- `status=hidden` para un usuario sin `course:viewhidden` → lista vacía, no ocultos filtrados.
- Curso en período cerrado (`readOnly`): se ve «Solo lectura» y no ofrece editar ni eliminar (el backend respondería 409).
- Eliminar el único curso de la última página: la vista vuelve a la página anterior, no queda en una página vacía.
- Búsqueda con `%`, `_` o tildes («matematica» vs «Matemática») sigue funcionando (el servidor ya escapa; la tabla no debe romper la consulta).

---

### Task 1: Filtro `status` en `GET /api/tenant/courses`

**Files:**
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/catalog/internal/repo/CourseRepository.java` (consulta `search`)
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/catalog/internal/CatalogService.java:408` (`searchCourses`)
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/catalog/internal/web/CatalogController.java:101` (`courses`)
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/catalog/internal/CourseListByStatusFlowTest.java` (nuevo, mismo molde que `CourseListByPeriodFlowTest`)

**Interfaces:**
- Produces: `GET /api/tenant/courses?status=visible|hidden|readonly` (ausente o `all` = sin filtro). `CatalogService.searchCourses(String query, UUID categoryId, boolean includeSubcategories, boolean includeHidden, String period, String status, Pageable pageable)`.
- `visible` = `visible=true`; `hidden` = `visible=false`; `readonly` = período con estado CLOSED (`periods.findIdsByStatus(AcademicPeriod.Status.CLOSED)`).

- [ ] **Step 1: Write the failing test** `CourseListByStatusFlowTest` con los casos: (a) tres cursos (visible, oculto, en período cerrado) → `?includeHidden=true&status=hidden` devuelve solo el oculto, `status=visible` los dos visibles, `status=readonly` solo el del período cerrado, sin `status` los tres; (b) `?status=xyz` → `hasStatus(400)`; (c) alumno con `?status=hidden&includeHidden=true` → `totalElements` 0. Crear cursos con `{"shortName":..,"fullName":..,"visible":false}` y cerrar período como en `periodWithCourse` del test existente.
- [ ] **Step 2: Run it** — `cd backend && ./mvnw -q -Dtest=CourseListByStatusFlowTest test`. Expected: FAIL (el filtro no existe; `status=hidden` devuelve todos).
- [ ] **Step 3: Implement** — en `search` (JPQL) añade `and (:hiddenOnly = false or c.visible = false) and (:visibleOnly = false or c.visible = true) and (:onlyClosed = false or c.periodId in :closedIds)` con los parámetros `hiddenOnly`, `visibleOnly`, `onlyClosed`, `closedIds` (cuando `onlyClosed` es falso pasar `Set.of(UUID.randomUUID())`, como ya hace el servicio con las otras listas). En `searchCourses`, `status` nulo o `all` no filtra; `visible`/`hidden`/`readonly` activan su bandera; cualquier otro valor lanza `DomainException(ErrorCode.VALIDATION)`. En el controlador añade `@RequestParam(required = false) String status`. Actualiza el Javadoc de `searchCourses` con el parámetro nuevo (en inglés).
- [ ] **Step 4: Run** `./mvnw -q -Dtest='CourseListByStatusFlowTest,CourseListByPeriodFlowTest,CatalogFlowTest' test`. Expected: PASS (las dos existentes siguen verdes: el cambio es aditivo).
- [ ] **Step 5: Commit** — `git add` los cuatro archivos; `feat(catalog): status filter on course search`.

### Task 2: Página `/admin/courses` con tabla, búsqueda y filtros

**Files:**
- Create: `frontend/src/app/tenant/(app)/admin/courses/page.tsx`
- Create: `frontend/src/app/tenant/(app)/admin/courses/courses-admin-view.tsx`
- Create: `frontend/src/app/tenant/(app)/admin/courses/courses-admin-view.test.tsx`
- Modify: `frontend/messages/es.json`, `frontend/messages/en.json` (namespace nuevo `coursesAdmin`)

**Interfaces:**
- Consumes: `GET tenant/courses?page&size&query&categoryId&period&status&includeHidden=true` (Task 1); `CreateCourseDialog({ open, onOpenChange, categories })` de `courses/create-course-dialog.tsx`; `usePeriods` de `@/lib/periods/hooks`; `Table*`, `Badge`, `Select`, `Input`, `Pagination`, `Button`, `EmptyState` de `@/components/ui`; `PageHeader`.
- Produces: `CoursesAdminView({ initial: PageResponse<CourseDto>; categories: CategoryDto[]; periods: PeriodDto[]; canCreate: boolean; canDelete: boolean })`. Estado interno de filtros: `query`, `category`, `period`, `status` (`'__all'` = sin filtro; período por defecto `'all'`, a diferencia del catálogo), `page`.

- [ ] **Step 1: Write failing tests** en `courses-admin-view.test.tsx` (molde: `courses-view.test.tsx`, con `fetch` simulado): (a) pinta una fila por curso con nombre y código, categoría, período y badge de estado (`Visible`, `Oculto`, `Solo lectura`); (b) escribir en la búsqueda pide `query=` y reinicia `page=0`; (c) elegir estado «Ocultos» pide `status=hidden`; (d) «Limpiar filtros» restaura la petición sin parámetros (solo aparece con algún filtro activo); (e) lista vacía muestra `EmptyState`; (f) `expectNoA11yViolations`; (g) no hay botones «Tarjetas» ni «Lista».
- [ ] **Step 2: Run** `cd frontend && npx vitest run "src/app/tenant/(app)/admin/courses"`. Expected: FAIL (módulo inexistente).
- [ ] **Step 3: Implement `CoursesAdminView`** siguiendo `periods-view.tsx` (misma `Table stack`, `TableCell primary`/`label`). Columnas: Curso (nombre enlazado a `/courses/{id}` + código en gris), Categoría (`categories.find`), Período (`periods.find` o «—»), Estado, Acciones (placeholder vacío; se rellena en Task 3). Estado: `readOnly` → `Badge` neutral «Solo lectura»; si no, `visible` → success «Visible», oculto → warning «Oculto». Tamaño de página 25. Tras cambiar cualquier filtro, `setPage(0)`. `useApiQuery(['courses', 'admin', page, q, category, period, status], path, ...)` con `initialData: initial` solo cuando está sin filtros y en `page === 0`.
- [ ] **Step 4: Implement `page.tsx`**: `requireCapability('/admin/courses', 'course:update', (access) => Promise.all([serverApi<PageResponse<CourseDto>>('/api/tenant/courses?page=0&size=25&includeHidden=true&period=all', access), serverApi<CategoryDto[]>('/api/tenant/categories', access), serverApi<PeriodDto[]>('/api/tenant/periods', access).catch(() => [])]))`; pasar `canCreate={hasCapability(me, 'course:create')}` y `canDelete={hasCapability(me, 'course:delete')}`.
- [ ] **Step 5: Add i18n** `coursesAdmin` (es y en): `title` «Gestión de cursos», `description` «Gestiona los cursos de tu institución.», `search` «Buscar por nombre o código…», `allCategories`, `allPeriods`, `statusAll`/`statusVisible`/`statusHidden`/`statusReadonly`, columnas, `clearFilters`, `found` (plural ICU), `empty`/`emptyBody`.
- [ ] **Step 6: Run** el test del Step 2. Expected: PASS. Luego `npx tsc --noEmit` y `npx eslint` sobre la carpeta nueva.
- [ ] **Step 7: Commit** `feat(courses): admin course table with filters`.

### Task 3: Editar en panel lateral y eliminar

**Files:**
- Create: `frontend/src/lib/courses/period-change.ts` (mueve `periodChange` desde `[id]/settings-panel.tsx:30` y se importa en ambos)
- Create: `frontend/src/app/tenant/(app)/admin/courses/edit-course-sheet.tsx`
- Create: `frontend/src/app/tenant/(app)/admin/courses/edit-course-sheet.test.tsx`
- Modify: `courses-admin-view.tsx` (columna Acciones, menú ⋯, alerta de borrado), `[id]/settings-panel.tsx` (solo el import)

**Interfaces:**
- Produces: `periodChange(current: string | null, next: string): { periodId?: string; clearPeriod?: true }`; `EditCourseSheet({ course: CourseDto; categories: CategoryDto[]; open: boolean; onOpenChange: (o: boolean) => void })` — campos: nombre completo, nombre corto, categoría, período (`PeriodSelect`), visible. Envía `PATCH tenant/courses/{id}` con `{ fullName, shortName, visible, ...periodChange(...) }` y, si cambió la categoría, `POST tenant/courses/{id}/move`; luego `invalidateQueries({ queryKey: ['courses'] })` y toast `courses.saved`.

- [ ] **Step 1: Write failing tests**: `edit-course-sheet.test.tsx` (envía el PATCH con los valores editados; no manda `periodId` si no cambió; llama a `move` solo si cambió la categoría; 409 `CONFLICT` muestra el aviso de duplicado; nombre vacío muestra `auth.fieldRequired` sin llamar a la API) y en `courses-admin-view.test.tsx` (fila `readOnly` no ofrece «Editar» ni «Eliminar»; «Eliminar» abre `AlertDialog` y tras confirmar llama `DELETE` y, si era el único de la última página, pide `page` anterior; sin `canDelete` no aparece «Eliminar»).
- [ ] **Step 2: Run** `npx vitest run "src/app/tenant/(app)/admin/courses" "src/app/tenant/(app)/courses"`. Expected: FAIL.
- [ ] **Step 3: Implement** extracción de `periodChange`, `EditCourseSheet` (basado en el formulario de `settings-panel.tsx`, sin fechas, horas ni resumen) y las acciones de fila: botón «Editar» (abre el panel), enlace «Abrir», menú ⋯ con «Eliminar» (`DropdownMenuItem tone="danger"` → `AlertDialog` con `AlertDialogContent` como en `settings-panel.tsx`). Ocultar «Editar» y «Eliminar» cuando `course.readOnly`. El panel se monta al primer uso (patrón `lazy.tsx` de `admin/periods`: añadir `admin/courses/lazy.tsx` con `LazyEditCourseSheet`).
- [ ] **Step 4: Run** los tests del Step 2 y `npx vitest run "src/app/tenant/(app)/courses"` completo. Expected: PASS (el panel de ajustes sigue verde tras mover `periodChange`).
- [ ] **Step 5: Commit** `feat(courses): edit sheet and delete from admin table`.

### Task 4: Entrada de menú «Gestión de cursos»

**Files:**
- Modify: `frontend/src/components/app/tenant-shell.tsx:72` (grupo `courses` de Administración)
- Modify: `frontend/messages/es.json`, `en.json` (clave `nav.courseManagement`; el bloque `nav` empieza en la línea 13)
- Test: el test de `tenant-shell` si existe (`tenant-shell.test.tsx`); si no, añadir `tenant-shell.test.tsx` mínimo con `can`.

**Interfaces:**
- Consumes: `can(me, 'course:update')`. Produce el enlace `/admin/courses` con ícono `Table2` (lucide) o `ListChecks`.

- [ ] **Step 1: Write failing test**: con `course:update` aparece el enlace «Gestión de cursos» a `/admin/courses` bajo Administración › Cursos; sin él, no aparece; «Cursos» de Espacio de trabajo sigue apuntando a `/courses`.
- [ ] **Step 2: Run** el test. Expected: FAIL.
- [ ] **Step 3: Implement** `if (can(me, 'course:update')) courses.unshift({ href: '/admin/courses', label: t('courseManagement'), icon: <Icon> });` y las dos claves i18n.
- [ ] **Step 4: Run** el test y `npx vitest run src/components/app`. Expected: PASS.
- [ ] **Step 5: Commit** `feat(nav): course management entry under Administration`.

### Task 5: Verificación, documentación y memoria

**Files:**
- Modify: `CHANGELOG.md` («Sin publicar»), `memory/context/estado-actual.md`
- Create: `memory/decisions/0145-gestion-de-cursos-en-tabla.md` (ADR; usar la skill obsidian-markdown, properties `tipo`, `estado`, `fecha`, `tags`, wikilinks)
- Modify: `memory/knowledge/aprendizajes.md` (si salió algo no obvio)

- [ ] **Step 1: Suites** — `cd frontend && npx vitest run` y `npx tsc --noEmit && npx eslint src`; backend `./mvnw -q -Dtest='Catalog*,CourseList*' test`. Expected: todo verde.
- [ ] **Step 2: Verificar en navegador** con `preview_start` (pila local desechable, ver `entorno-local-frontend-node24-y-pruebas`): iniciar sesión como admin, abrir `/admin/courses`; comprobar tabla, búsqueda, cada filtro de estado, limpiar filtros, editar un curso (nombre y categoría), eliminar uno, un curso `readOnly`, vista móvil (`resize_window`), y que `/courses` sigue mostrando tarjetas. Captura de pantalla como prueba.
- [ ] **Step 3: Documentar** CHANGELOG, `estado-actual.md` (campo `actualizado` y qué cambió), ADR y aprendizajes.
- [ ] **Step 4: Fusionar y empujar** a `main` sin PR (CLAUDE.md), una sola espera de CI. **No** empujar etiqueta: no se pidió desplegar.
- [ ] **Step 5: Commit** `docs: course table admin (ADR 0145, changelog, state)`.
