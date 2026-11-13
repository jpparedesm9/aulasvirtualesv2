# Frente E, entrega 1: el calificador — plan de implementación

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Un libro de notas por curso: estructura por bloques o categorías, «Suma de puntos» o «Porcentajes», cuadrícula del docente, «Mis notas», cierre con foto, CSV, y certificados leyendo la nota oficial.

**Architecture:** Nuevo módulo `gradebook`. Guarda la estructura, las celdas manuales/cualitativas, las exoneraciones, el historial y las fotos de cierre; **lee** las notas de las tareas por un puerto nuevo del módulo `assignment` y **calcula los totales al pedirlos** con una función pura. `certificate` pasa a depender de `gradebook` (nunca al revés); `gradebook` depende de `assignment`, `catalog`, `enrollment`, `material`, `access`, `tenancy`, `shared`.

**Tech Stack:** Spring Boot 4 / Java 21 / Spring Modulith, PostgreSQL 17 RLS forzada, Flyway; Next.js 16, TanStack Query, next-intl, Vitest + vitest-axe, Playwright.

**Spec:** `docs/superpowers/specs/2026-11-12-frente-e-calificador-diseno.md` (aprobada; ADR-0115). Léela entera.

## Global Constraints

- Módulo nuevo `backend/src/main/java/cloud/aulasvirtuales/lms/gradebook/` (`package-info.java` `@ApplicationModule(displayName = "Calificador")`); API pública en la raíz, implementación en `internal/`, web en `internal/web/`. `certificate` → `gradebook` permitido; `gradebook` no importa nada de `certificate`; `assignment` y `catalog` no importan `gradebook`.
- Migración `V55__gradebook.sql`, cabecera `-- compat: additive`; tablas con `tenant_id`, RLS forzada `tenant_isolation`; sincronizar `RlsInvariantTest.EXPECTED`, `BackupFlowTest` (`everyTenantTableIsEitherBackedUpOrExplicitlyExcluded`), `MigrationHeaderTest`, `MessageBundlesTest`, `ModularityTest`.
- Escalas: `10` o `100`; 2 decimales, redondeo `HALF_UP` solo al mostrar; cálculo con `BigDecimal` sin redondeo intermedio. Nota mínima por defecto: `7.00` (escala 10) / `70.00` (escala 100).
- Métodos: `SUM` (solo ítems) y `PERCENT` (ítems o categorías). Los porcentajes de los hijos de un `PERCENT` suman **exactamente `100.00`** (se valida al guardar; `0.00` permitido). Profundidad: raíz → bloque/categoría → categoría → ítems (máximo 2 niveles bajo la raíz).
- Ítems: `ACTIVITY` (tarea; nota de solo lectura en el libro, siempre publicada), `MANUAL` (máximo `> 0` y `≤ 1000`, 2 decimales; nace oculto), `QUALITATIVE` (2–10 etiquetas de ≤ 40 caracteres; nace oculto; no entra en totales).
- Estados de celda: `PENDING`, `GRADED`, `MISSED` (cerrada sin entrega, vale 0), `EXEMPT`. Cuentan `GRADED` y `MISSED`.
- Motivo obligatorio (1–500 caracteres) para exonerar y para reabrir.
- Nota oficial = calculada solo con lo publicado; es la de «Mis notas», certificados y exportación oficial.
- Capacidad nueva `grades:viewall` (componente `gradebook`, riesgo 2) concedida a MANAGER; calificar = `assignment:grade` + `CourseGroups`; estructura/publicar/cerrar = `course:update`; esquema de la institución = `tenant:settings:manage`; cierre por periodo = `period:manage`.
- Toda escritura llama a `CourseView.requireWritable()` (409 `COURSE_READ_ONLY`); un bloque cerrado responde 409 `GRADEBOOK_BLOCK_CLOSED`.
- Concurrencia en celdas: versión optimista; conflicto → 409 `GRADEBOOK_CONFLICT`.
- CSV: UTF-8 con BOM, `;` como separador al exportar; al importar se acepta `;` o `,` y decimales con `.` o `,`; ≤ 2 MiB, ≤ 5000 filas; protección contra inyección de fórmulas como `forum/internal/CsvWriter`.
- Errores de validación: `VALIDATION` (422) con `errors:[{field, reason, …}]`.
- Revisión de certificados solo por cambios de **una persona** (ADR-0113); acciones sobre todo el curso no emiten.
- Textos es/en con paridad; axe; 320 px en `mobile-reflow.spec.ts` (Tarea 14).
- Presupuesto de bundle: rutas nuevas ≤ 300 KB; `/tenant/courses/[id]` está en 322/322 — el enlace nuevo va en el menú «Gestionar» y en la cabecera; si hace falta subir ese límite a 323, una línea con comentario y se dice en el informe.

## Review Focus

1. **Cambiar el máximo de una tarea ya calificada** — el libro recalcula al momento con el máximo nuevo; la foto de un bloque cerrado no cambia. Prueba en Tarea 6.
2. **Borrar una tarea** que tenía exoneraciones o estaba colocada en una categoría — sus filas del libro desaparecen sin romper totales; si era hijo con % de un `PERCENT`, la estructura avisa que los porcentajes ya no suman 100. Prueba en Tarea 5.
3. **Importar «8,5»** (coma decimal) y «8.5» — ambos valen 8.50; «8,555» → error de 2 decimales. Prueba en Tarea 10.
4. **Dos docentes editan la misma celda** — el segundo recibe 409 `GRADEBOOK_CONFLICT` con el valor actual. Prueba en Tarea 7.
5. **Un docente restringido a un paralelo** — ni la cuadrícula, ni la exportación, ni la importación tocan personas de otros paralelos. Prueba en Tareas 6, 7 y 10.

---

### Task 1: Esquema V55, capacidad y respaldo

**Files:**
- Create: `backend/src/main/resources/db/migration/V55__gradebook.sql`, `backend/src/main/java/cloud/aulasvirtuales/lms/gradebook/package-info.java`, `.../gradebook/internal/GradebookBackupContributor.java`
- Modify: `backend/.../access/Capabilities.java` (`GRADES_VIEWALL = "grades:viewall"`, en `ALL`), `backend/.../access/internal/DefaultRoles.java`
- Test: `RlsInvariantTest`, `BackupFlowTest`, `MigrationHeaderTest`, `backend/src/test/java/cloud/aulasvirtuales/lms/gradebook/internal/GradebookSchemaTest.java`

**Interfaces:**
- Produces tablas (nombres finales; columnas mínimas):
  - `gradebook_category(id, tenant_id, course_id, parent_id NULL=raíz, kind 'ROOT'|'BLOCK'|'CATEGORY', name, method 'SUM'|'PERCENT', weight numeric(5,2) NULL, position, starts_on, ends_on, template_block_id uuid NULL, status 'OPEN'|'CLOSED', closed_at, closed_by, version)`; una sola `ROOT` por curso (índice parcial único).
  - `gradebook_item(id, tenant_id, course_id, category_id, source 'ACTIVITY'|'MANUAL'|'QUALITATIVE', activity_item_id NULL, name, max_points numeric(6,2) NULL, labels jsonb NULL, weight numeric(5,2) NULL, published bool, position)`; único `(course_id, activity_item_id)`.
  - `gradebook_cell(id, tenant_id, item_id NULL, activity_item_id NULL, course_id, user_id, points numeric(6,2) NULL, label text NULL, exempt bool, exempt_reason, updated_by, updated_at, version)` — exactamente uno de `item_id`/`activity_item_id`.
  - `gradebook_cell_history(id, tenant_id, course_id, user_id, ref uuid, before jsonb, after jsonb, reason, actor_id, source, at)` (solo crece).
  - `gradebook_snapshot(id, tenant_id, category_id, user_id, cells jsonb, totals jsonb, taken_at)`.
  - `gradebook_template(tenant_id PK, payload jsonb, editable bool, updated_at)`; el esquema va en la sección `grading` de `tenant.settings` (Tarea 4).
- Capacidad `grades:viewall` por migración (patrón V49/V51: `INSERT INTO capability`, bloque `DO` por institución, `role_capability` para arquetipo MANAGER) y en `DefaultRoles` (`admin` ya tiene `ALL`).
- `GradebookBackupContributor.getOrder()` = 80; respalda todas las tablas anteriores (también historial y fotos).

- [ ] **Step 1: Write the failing tests** — `GradebookSchemaTest.theNewTablesHaveForcedRls`, `existingTenantsGetGradesViewallForManagersOnly` (copia de `CertificateSchemaTest`), `oneRootPerCourse`, `cellRefersToExactlyOneItem`; `RlsInvariantTest.EXPECTED` con las 6 tablas con `tenant_id`; `BackupFlowTest` con su ida y vuelta.
- [ ] **Step 2: Run** `cd backend && ./mvnw -B -q test -Dtest='GradebookSchemaTest,RlsInvariantTest,BackupFlowTest,MigrationHeaderTest,ModularityTest'` — Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** lo mismo — Expected: PASS.
- [ ] **Step 5: Commit** `feat(calificador): esquema V55, capacidad grades:viewall y respaldo`

### Task 2: Función de cálculo

**Files:**
- Create: `backend/.../gradebook/internal/calc/{GradeCalculator,Node,CellValue,Result}.java`
- Test: `.../gradebook/internal/calc/GradeCalculatorTest.java`, `.../calc/MoodleReferenceCasesTest.java`

**Interfaces:**
- Produces: `record CellValue(State state, BigDecimal points, BigDecimal max)` con `enum State { PENDING, GRADED, MISSED, EXEMPT }`; `Node` = categoría (`id`, `method`, `weight`, hijos) o ítem (`id`, `weight` si su padre es `PERCENT`, `cell`); `Result GradeCalculator.compute(Node root)` → por nodo: `BigDecimal ratio` (0..1, `null` si nada cuenta), `boolean definitive`, `int pending`, `BigDecimal effectiveWeight` (peso real tras repartir).
- Reglas (spec §5): `SUM` = Σpuntos/Σmáximos de los que cuentan; `PERCENT` = media ponderada de los hijos con `ratio != null`, repartiendo los porcentajes entre ellos; `definitive` = sin `PENDING` en el subárbol; los cualitativos no entran en el árbol.

- [ ] **Step 1: Write the failing tests** — `GradeCalculatorTest`: suma con pendientes; `MISSED` cuenta 0; `EXEMPT` sale del numerador y del denominador; `PERCENT` reparte (40/60 con un hijo vacío → el otro pesa 100 % en la nota al día); `definitive` falso con un pendiente; árbol de 2 niveles; todo exonerado → `ratio null`; peso `0.00` no cuenta. `MoodleReferenceCasesTest`: los casos de «Natural, solo calificadas» y de media ponderada de `memory/knowledge/moodle/moodle-profundo-calificaciones-casos-dorados.md` y `moodle-validacion-calificaciones-casos-dorados.md` que encajan en estas reglas, con su identificador (GC-…/V-…) en el nombre del test; los descartados, listados en un comentario con su motivo.
- [ ] **Step 2: Run** `./mvnw -B -q test -Dtest='GradeCalculatorTest,MoodleReferenceCasesTest'` — Expected: FAIL.
- [ ] **Step 3: Implement** (sin Spring; puro).
- [ ] **Step 4: Run** — Expected: PASS.
- [ ] **Step 5: Commit** `feat(calificador): función de cálculo con los casos de referencia de Moodle`

### Task 3: Puerto de notas de las tareas

**Files:**
- Create: `backend/.../assignment/AssignmentGradeSource.java` (interfaz pública), `backend/.../assignment/AssignmentReturned.java` (evento)
- Modify: `backend/.../assignment/internal/CourseGradeQueries.java` (o clase interna nueva), `.../assignment/internal/GradingService.java` (`returnSubmission` publica `AssignmentReturned`)
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/assignment/internal/AssignmentGradeSourceTest.java`

**Interfaces:**
- Produces: `interface AssignmentGradeSource { List<ActivityColumn> columns(UUID courseId); Map<UUID, Map<UUID, ActivityCell>> cells(UUID courseId, Collection<UUID> userIds, Instant now); }` (mapa `userId → itemId → celda`) con `record ActivityColumn(UUID itemId, String title, BigDecimal maxPoints, Instant dueAt, Instant cutoffAt, boolean live)` y `record ActivityCell(State state, BigDecimal points, String feedback, Instant gradedAt)` (`State`: `PENDING`, `SUBMITTED`, `GRADED`, `MISSED`). Cierre = `cutoff_at`, o `due_at` si falta; sin ninguno nunca es `MISSED`.
- Produces: `record AssignmentReturned(UUID courseId, UUID itemId, UUID userId, Instant at)`, publicado en la misma transacción que `returnSubmission`.

- [ ] **Step 1: Write the failing tests** — columnas con máximo y fechas en el orden del curso; una sola consulta para todo el lote (espía o contador); estados `SUBMITTED`, `GRADED`, `MISSED`, `PENDING`; `returnSubmission` publica `AssignmentReturned`.
- [ ] **Step 2: Run** `./mvnw -B -q test -Dtest=AssignmentGradeSourceTest` — Expected: FAIL.
- [ ] **Step 3: Implement** (reutiliza el patrón `CROSS JOIN unnest` de `CourseGradeQueries`).
- [ ] **Step 4: Run** — Expected: PASS; `ModularityTest` — PASS.
- [ ] **Step 5: Commit** `feat(tareas): puerto de notas por curso y evento de devolución`

### Task 4: Esquema y plantilla de la institución

**Files:**
- Create: `backend/.../gradebook/GradingScheme.java` (record público), `.../gradebook/internal/SchemeStore.java`, `.../gradebook/internal/TemplateStore.java`, `.../gradebook/internal/web/GradingSchemeController.java`
- Modify: `TenantAdminService.validateSettings` (sección `grading`)
- Test: `.../gradebook/internal/web/GradingSchemeControllerTest.java`

**Interfaces:**
- Produces: `record GradingScheme(int scale /*10|100*/, BigDecimal passing, boolean courseMayOverride, List<Band> bands)` con `record Band(BigDecimal from, BigDecimal to, String label)` (rangos sin huecos ni solapes dentro de la escala); por defecto `(10, 7.00, true, [])`.
- Produces: `GET/PUT /api/tenant/grading/scheme` y `GET/PUT /api/tenant/grading/template` (`tenant:settings:manage`); plantilla = `{editable, nodes:[{id, kind BLOCK|CATEGORY, name, method, weight, startsOn?, endsOn?, children:[…]}]}` validada con las reglas de Global Constraints; cada nodo de primer nivel tiene un `id` estable (lo usa el cierre por periodo).

- [ ] **Step 1: Write the failing tests** — valores por defecto; escala 100 con mínima 70; rango que se solapa → 422; plantilla con porcentajes que suman 90 → 422 con `field`; profundidad 3 → 422; categoría dentro de `SUM` → 422; sin capacidad → 403; los ids de la plantilla no cambian al renombrar.
- [ ] **Step 2: Run** `./mvnw -B -q test -Dtest=GradingSchemeControllerTest` — Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** — Expected: PASS.
- [ ] **Step 5: Commit** `feat(calificador): esquema y plantilla de la institución`

### Task 5: Estructura del libro del curso

**Files:**
- Create: `backend/.../gradebook/internal/StructureService.java`, `.../internal/web/StructureController.java`
- Test: `.../gradebook/internal/StructureServiceTest.java`

**Interfaces:**
- Consumes: `AssignmentGradeSource.columns` (T3), `TemplateStore` (T4), `Courses`, `Permissions`.
- Produces: `GET /api/tenant/courses/{courseId}/gradebook/structure` → árbol con categorías e ítems. Los de actividad aparecen aunque no tengan fila: colocación **virtual** en el bloque cuyas fechas contienen su `dueAt`, si no en la raíz; peso `0.00` y marca `unweighted` si su padre es `PERCENT`.
- Operaciones con `course:update`: crear/editar/mover/borrar categoría; crear ítem manual o cualitativo; editar ítem; mover ítem (crea la fila del ítem de actividad); publicar/ocultar (solo `MANUAL`/`QUALITATIVE`); aplicar plantilla (solo si no hay ítems manuales ni celdas); `PUT …/structure/weights` (porcentajes de un padre, validados a 100.00).
- La raíz por defecto es `SUM` sin hijos: la nota = Σ todas las tareas (compatibilidad con certificados, spec §5).
- Plantilla «no editable»: renombrar, pesos o añadir categorías en sus ramas → 409 `GRADEBOOK_TEMPLATE_LOCKED`; añadir ítems sí.
- Escucha `material.ItemDeleted` (ASSIGNMENT): borra la fila del ítem y las celdas/exoneraciones de esa actividad (Review Focus 2).

- [ ] **Step 1: Write the failing tests** — estructura por defecto; colocación virtual por fecha; porcentajes 100.00 / 99.99 → 422; ítem nuevo con 0 % marcado; categoría dentro de `SUM` → 422; profundidad 3 → 422; aplicar plantilla copia `template_block_id`; plantilla bloqueada → 409; publicar un ítem de actividad → 422; borrar una tarea limpia sus filas (Review Focus 2); periodo cerrado → 409; sin `course:update` → 403.
- [ ] **Step 2: Run** `./mvnw -B -q test -Dtest=StructureServiceTest` — Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** — Expected: PASS.
- [ ] **Step 5: Commit** `feat(calificador): estructura del libro del curso`

### Task 6: Lectura: cuadrícula, «Mis notas» y nota oficial

**Files:**
- Create: `backend/.../gradebook/CourseGradebook.java` (puerto público), `.../gradebook/internal/GradebookReader.java`, `.../internal/web/GradebookController.java`, `.../internal/web/MyGradesController.java`
- Test: `.../gradebook/internal/GradebookReaderTest.java`

**Interfaces:**
- Consumes: T2, T3, T5, `CourseGroups.visibleStudentIds`, `Enrollments.studentIdsAnyState`, celdas y fotos (T1).
- Produces: `interface CourseGradebook { Map<UUID, OfficialGrade> official(UUID courseId, Collection<UUID> userIds, Instant now); Set<UUID> exemptActivityItems(UUID courseId, UUID userId); }` con `record OfficialGrade(BigDecimal ratio /*0..1 o null*/, boolean definitive, int pending, int ungradedSubmissions)` — **solo lo publicado**, con las fotos de bloques cerrados mandando.
- Produces: `GET /api/tenant/courses/{courseId}/gradebook?group=&q=&page=` (`assignment:grade` o `grades:viewall`; filas de 50; columnas, celdas con estado, totales por categoría y del curso, `official` y `preview` con lo no publicado, marca `changedAfterClose`); `GET /api/tenant/courses/{courseId}/gradebook/me` y `GET /api/tenant/me/grades` (lista de cursos con su nota oficial). Valores en la escala del curso, redondeados a 2, con su equivalencia cualitativa.
- Una lectura = estructura + una consulta de la fuente de tareas + celdas + fotos; cálculo en memoria.

- [ ] **Step 1: Write the failing tests** — total con el máximo cambiado (Review Focus 1); la oficial ignora un manual oculto y `preview` lo incluye; la foto de un bloque cerrado manda y el cambio posterior sale como `changedAfterClose`; docente restringido solo ve su paralelo (Review Focus 5); `grades:viewall` sin calificar puede leer; el estudiante solo ve lo suyo y nada oculto; equivalencia aplicada; 50 filas × 40 ítems en < 300 ms (con margen para CI).
- [ ] **Step 2: Run** `./mvnw -B -q test -Dtest=GradebookReaderTest` — Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** — Expected: PASS.
- [ ] **Step 5: Commit** `feat(calificador): cuadrícula, «Mis notas» y nota oficial`

### Task 7: Celdas: calificar, exonerar e historial

**Files:**
- Create: `backend/.../gradebook/GradebookPersonChanged.java` (evento público), `.../gradebook/internal/CellService.java`, `.../internal/web/CellController.java`
- Test: `.../gradebook/internal/CellServiceTest.java`

**Interfaces:**
- Produces: `PUT /api/tenant/courses/{courseId}/gradebook/cells` `{itemId|activityItemId, userId, points?|label?, version}` (solo `MANUAL`/`QUALITATIVE`; puntos en [0, máximo], 2 decimales); `PUT …/cells/exempt` `{itemId|activityItemId, userId, exempt, reason, version}` (cualquier ítem); `GET …/cells/history?ref=&userId=`.
- Calificar = `assignment:grade` + `CourseGroups.canSeePerson`; `requireWritable`; bloque cerrado → 409 `GRADEBOOK_BLOCK_CLOSED`; versión vieja → 409 `GRADEBOOK_CONFLICT` con el valor actual (Review Focus 4).
- Cada cambio escribe historial (antes/después/motivo/actor/origen) en la misma transacción y publica `record GradebookPersonChanged(UUID courseId, UUID userId, Instant at)`.

- [ ] **Step 1: Write the failing tests** — escribir, corregir y vaciar una celda manual con historial; etiqueta válida e inválida en un cualitativo; puntos > máximo y 3 decimales → 422; exonerar sin motivo → 422; exonerar una tarea; conflicto de versión → 409; persona de otro paralelo → 403/404; bloque cerrado → 409; publica `GradebookPersonChanged`.
- [ ] **Step 2: Run** `./mvnw -B -q test -Dtest=CellServiceTest` — Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** — Expected: PASS.
- [ ] **Step 5: Commit** `feat(calificador): calificar, exonerar e historial de celdas`

### Task 8: Cerrar y reabrir bloques, el curso y un periodo

**Files:**
- Create: `backend/.../gradebook/internal/ClosingService.java`, `.../internal/web/ClosingController.java`
- Modify: `backend/.../catalog/Courses.java` (`List<UUID> idsOfPeriod(UUID periodId)`)
- Test: `.../gradebook/internal/ClosingServiceTest.java`

**Interfaces:**
- Produces: `GET …/gradebook/blocks/{categoryId}/close-preview` (celdas que contarán 0 y entregas sin calificar); `POST /api/tenant/courses/{courseId}/gradebook/blocks/{categoryId}/close` (`course:update`; 409 `GRADEBOOK_UNGRADED_SUBMISSIONS` con la lista si hay entregas sin calificar); `…/reopen {reason}`; `POST …/gradebook/close` (raíz: cierra todo); `POST /api/tenant/grading/periods/{periodId}/close-block {templateBlockId}` (`period:manage`) → `{closed:[…], missingBlock:[…], blocked:[{courseId, ungraded}]}`.
- Cerrar: celdas `PENDING` del bloque → `MISSED` en la foto (no se escribe en la tarea); guarda `gradebook_snapshot` por persona (celdas y totales); marca el bloque `CLOSED`. Reabrir borra las fotos del bloque y deja historial.

- [ ] **Step 1: Write the failing tests** — vista previa del cierre; cierre con entregas sin calificar → 409 con la lista; foto guardada y usada por la lectura; tarea calificada después del cierre → `changedAfterClose`; reabrir con motivo y volver a cerrar recoge el cambio; cierre del curso sin bloques vuelve definitiva la nota; cierre por periodo empareja por `template_block_id` e informa los que faltan y los bloqueados; no publica `GradebookPersonChanged`.
- [ ] **Step 2: Run** `./mvnw -B -q test -Dtest=ClosingServiceTest` — Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** — Expected: PASS.
- [ ] **Step 5: Commit** `feat(calificador): cerrar y reabrir bloques, el curso y un periodo`

### Task 9: Certificados con la nota oficial

**Files:**
- Modify: `backend/.../certificate/internal/CertificateEvaluator.java`, `.../CertificateRules.java`, `.../CertificateTriggers.java`, `.../CertificateJobs.java`
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/certificate/internal/CertificateGradebookTest.java` (+ ajustes de las pruebas existentes)

**Interfaces:**
- Consumes: `CourseGradebook.official` y `exemptActivityItems` (T6), `GradebookPersonChanged` (T7), `AssignmentReturned` (T3).
- Aprobación: nota = `OfficialGrade.ratio` frente a `minGradePercent` del certificado; «calificando» si `ungradedSubmissions > 0`; resuelta si `definitive`. Participación: un ítem obligatorio exonerado cuenta como completado. Revisión: `onGradebookPersonChanged` y `onReturned` llaman a `inAct(...)` para esa persona.
- `CourseGrades` (assignment) se conserva para el barrido `closedBetween`; si nadie más lo usa, se reduce a eso.

- [ ] **Step 1: Write the failing tests** — `CertificateGradebookTest`: libro por defecto con solo tareas obligatorias → misma nota y mismo resultado que hoy; una tarea no obligatoria calificada → la nota cambia (★); un manual oculto no cuenta; exonerado cuenta como completado para participación; nota manual a una persona encola su revisión; publicar un ítem o cerrar un bloque no encola a nadie; devolver una tarea encola a esa persona.
- [ ] **Step 2: Run** `./mvnw -B -q test -Dtest='CertificateGradebookTest,Certificate*'` — Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** — Expected: PASS; `ModularityTest` — PASS (`certificate` → `gradebook` sin ciclo).
- [ ] **Step 5: Commit** `feat(certificados): la aprobación usa la nota oficial del calificador`

### Task 10: Exportar e importar CSV

**Files:**
- Create: `backend/.../gradebook/internal/GradebookCsv.java`, `.../internal/web/GradebookCsvController.java`
- Modify: mover `forum/internal/CsvWriter` a `shared` (o copiarlo) para reutilizarlo
- Test: `.../gradebook/internal/GradebookCsvTest.java`

**Interfaces:**
- Produces: `GET /api/tenant/courses/{courseId}/gradebook/export.csv?view=official|full&group=` (`assignment:grade`/`grades:viewall`; solo filas visibles); columnas: usuario, nombre, cédula si existe, cada ítem en su orden, totales de categoría y del curso, equivalencia.
- Produces: `POST …/gradebook/import/preview` (`text/csv`) → filas con resultado y problemas por celda; `POST …/gradebook/import` aplica solo ítems `MANUAL`/`QUALITATIVE` (cada celda pasa por `CellService`: historial y evento); persona por usuario o correo; columnas por nombre de ítem.

- [ ] **Step 1: Write the failing tests** — BOM, `;`, fórmulas neutralizadas; vista `official` sin ocultos; «8,5» y «8.5» → 8.50, «8,555» → error (Review Focus 3); columna de una tarea → ignorada con aviso; persona de otro paralelo → error en su fila (Review Focus 5); 5001 filas o > 2 MiB → 422; la importación escribe historial.
- [ ] **Step 2: Run** `./mvnw -B -q test -Dtest=GradebookCsvTest` — Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** — Expected: PASS.
- [ ] **Step 5: Commit** `feat(calificador): exportar e importar notas en CSV`

### Task 11: Frontend: cuadrícula del docente

**Files:**
- Create: `frontend/src/app/tenant/(app)/courses/[id]/grades/{page.tsx,lazy.tsx,gradebook-view.tsx,grade-grid.tsx,cell-editor.tsx,cell-history-dialog.tsx,exempt-dialog.tsx,close-block-dialog.tsx,import-dialog.tsx}` (+ tests), `frontend/src/lib/gradebook/{api,hooks,types,format}.ts`
- Modify: `frontend/src/app/tenant/(app)/courses/[id]/course-view.tsx` (entrada «Calificaciones» en «Gestionar» para `canGrade || canViewAllGrades || canUpdate`), `CourseAccess` en el backend (`CatalogService.accessOf`) y en `frontend/src/lib/api/types.ts` (`canGrade`, `canViewAllGrades`), `frontend/messages/{es,en}.json`

**Interfaces:**
- Consumes: T5–T8, T10.
- Produces: la pantalla del docente de spec §8: cuadrícula con primera columna fija, columnas agrupadas por bloque/categoría, totales, filtro por paralelo, búsqueda, páginas de 50; edición con teclado (flechas, Tab, Intro, Esc) de celdas manuales y cualitativas; tareas de solo lectura con enlace; exonerar, historial, publicar/ocultar, cerrar/reabrir con vista previa; exportar; importar con vista previa.

- [ ] **Step 1: Write the failing tests** — la celda manual envía el cuerpo exacto con `version`; el 409 de conflicto muestra el valor actual y permite reintentar; tarea de solo lectura; exonerar exige motivo; cerrar muestra la vista previa y la lista de entregas sin calificar; publicar cambia el ícono; el teclado mueve el foco por la cuadrícula; axe.
- [ ] **Step 2: Run** `pnpm vitest run "src/app/tenant/(app)/courses/[id]/grades" src/lib/gradebook` — Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** `pnpm vitest run`, `pnpm typecheck`, `pnpm lint`, `pnpm build` — Expected: PASS (presupuesto: Global Constraints).
- [ ] **Step 5: Commit** `feat(calificador): cuadrícula del docente`

### Task 12: Frontend: estructura del libro

**Files:**
- Create: `frontend/src/app/tenant/(app)/courses/[id]/grades/{structure-panel.tsx,category-dialog.tsx,item-dialog.tsx,weights-editor.tsx}` (+ tests)
- Modify: `frontend/messages/{es,en}.json`

**Interfaces:**
- Consumes: T5.
- Produces: árbol editable con método por categoría, porcentajes con suma en vivo («suman 90 %»), marca «sin porcentaje» en ítems nuevos, mover ítems entre categorías, ítems manuales y cualitativos, aplicar la plantilla, aviso de plantilla bloqueada.

- [ ] **Step 1: Write the failing tests** — la suma en vivo impide guardar si no es 100,00; `SUM` no ofrece añadir categorías; errores 422 por campo; plantilla bloqueada deshabilita lo prohibido; axe.
- [ ] **Step 2: Run** `pnpm vitest run "src/app/tenant/(app)/courses/[id]/grades"` — Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** `pnpm vitest run`, `pnpm typecheck`, `pnpm lint`, `pnpm build` — Expected: PASS.
- [ ] **Step 5: Commit** `feat(calificador): editor de la estructura del libro`

### Task 13: Frontend: «Mis notas», esquema de la institución y cierre por periodo

**Files:**
- Create: `frontend/src/app/tenant/(app)/courses/[id]/grades/my-grades-view.tsx` (el estudiante ve esta vista en la misma ruta), `frontend/src/app/tenant/(app)/profile/grades/{page.tsx,my-courses-grades.tsx}`, `frontend/src/app/tenant/(app)/admin/grading/{page.tsx,scheme-form.tsx,template-editor.tsx}` (+ tests)
- Modify: `frontend/src/components/app/user-menu.tsx` («Mis notas»), `frontend/src/components/app/tenant-shell.tsx` («Calificación» con `tenant:settings:manage`), `frontend/src/app/tenant/(app)/admin/periods/periods-view.tsx` y un diálogo «Cerrar un bloque en todos los cursos», cabecera del curso (enlace «Mis notas» para estudiantes), `frontend/messages/{es,en}.json`

**Interfaces:**
- Consumes: T4, T6, T8.
- Produces: «Mis notas» por curso (spec §8: ítems publicados, estados, cómo se compone, nota al día/definitiva, mínima, equivalencia) y la lista de todos los cursos; esquema y plantilla de la institución; cierre de un bloque en un periodo con su informe.

- [ ] **Step 1: Write the failing tests** — el estudiante no ve ítems ocultos ni la vista previa; «cómo se compone» muestra los pesos efectivos; equivalencia; esquema con rangos solapados → error; plantilla con suma ≠ 100 → error; el informe del cierre por periodo lista faltantes y bloqueados; las entradas de menú solo con su capacidad; axe.
- [ ] **Step 2: Run** `pnpm vitest run "src/app/tenant/(app)/courses/[id]/grades" "src/app/tenant/(app)/profile/grades" "src/app/tenant/(app)/admin/grading" "src/app/tenant/(app)/admin/periods"` — Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** `pnpm vitest run`, `pnpm typecheck`, `pnpm lint`, `pnpm build` — Expected: PASS.
- [ ] **Step 5: Commit** `feat(calificador): «Mis notas», esquema de la institución y cierre por periodo`

### Task 14: E2E, 320 px, runbook, changelog y memoria

**Files:**
- Create: `frontend/e2e/gradebook.spec.ts`
- Modify: `frontend/e2e/mobile-reflow.spec.ts`, `docs/deploy.md` (§45 «Calificador (V55)»), `CHANGELOG.md`, `memory/context/estado-actual.md`, `memory/tasks/backlog.md`, `memory/knowledge/aprendizajes.md`

- [ ] **Step 1: Write** la e2e: la institución fija escala 10 y una plantilla de 3 trimestres; el docente aplica la plantilla, crea una nota manual, califica una tarea y la celda manual, publica y exonera con motivo; el estudiante ve «Mis notas» sin lo oculto; el docente cierra el Trimestre 1 (vista previa con los 0), y una tarea calificada después sale marcada; exportar e importar CSV; el certificado de aprobación usa la nota oficial; axe. 320 px: cuadrícula, estructura, «Mis notas», «Calificación».
- [ ] **Step 2: Run** la e2e completa contra el backend de la rama sobre una base desechable (la levanta el controlador) — Expected: 0 fallos.
- [ ] **Step 3: Write** §45: V55, permisos, ★ cambios para las instituciones (la nota de los certificados incluye todas las tareas con el libro por defecto; las notas manuales nacen ocultas; cierre con foto), orden de despliegue, vuelta atrás (V55 aditiva), comprobaciones con sesión, límites conocidos. `CHANGELOG.md` en «Sin publicar». Memoria: estado, backlog (supletorio, importar desde Moodle, XLSX/PDF, métodos extra; E2 cuestionarios como siguiente) y aprendizajes.
- [ ] **Step 4: Run** `cd backend && ./mvnw -B clean test` (el controlador, sin backend de e2e en marcha) y `cd frontend && pnpm vitest run && pnpm typecheck && pnpm lint && pnpm build` — Expected: verde.
- [ ] **Step 5: Commit** `docs(calificador): e2e, runbook §45, changelog y memoria`

---

## Decisiones de planificación (★ = las ve una persona)

1. **Colocación virtual de las tareas:** no hay evento de «ítem creado»; el libro muestra cada tarea en el bloque de su fecha (o en la raíz) sin escribir nada hasta que el docente la mueva. Así no hace falta tocar el módulo `material`.
2. **El esquema de la institución vive en `tenant.settings`** (sección `grading`), como las políticas de contraseña; la plantilla, en su tabla.
3. **`certificate` → `gradebook`** (y `gradebook` → `assignment`): sin ciclos. `assignment` publica `AssignmentReturned` para que los certificados se enteren de una devolución (hoy no lo hacen).
4. ★ **«Mis notas» del curso usa la misma ruta `/courses/{id}/grades`**: el docente ve la cuadrícula; el estudiante, sus notas.
5. **Cierre por periodo desde el calificador** (endpoint propio con `period:manage`) en lugar de un evento de `catalog`: el periodo no cambia de estado; se cierran bloques.
