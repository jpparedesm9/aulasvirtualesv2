# Frente B, entrega 3: periodo académico — plan de implementación

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Una institución puede crear periodos académicos (año lectivo, semestre o convocatoria), asignarlos a cursos y cohortes, y al cerrar un periodo sus cursos quedan en solo lectura hasta que alguien lo reabre.

**Architecture:** El periodo es una entidad del módulo de catálogo (`academic_period`). El catálogo es el único que responde «¿este curso es de solo lectura?»: lo publica en `CourseView.readOnly` y en `CourseView.requireWritable()`. No hay un punto de paso único: cada módulo (catálogo, matrícula, material, tareas, foro, calendario) llama a esa pregunta en su puerta de escritura, y cada tarea automática salta los cursos cerrados. La interfaz recibe el estado ya resuelto por el servidor (`CourseAccess`, `SpaceInfo`, `AssignmentView`, `EventView`) y solo añade el aviso.

**Tech Stack:** Spring Boot 4 / Java 21 / Spring Modulith (`catalog`, `enrollment`, `access`, `material`, `assignment`, `forum`, `calendar`), PostgreSQL 17 con RLS forzada, Flyway; Next.js 16 App Router + BFF, next-intl, TanStack Query; Vitest + vitest-axe, Playwright (proyectos `chromium` y `mobile`).

**Spec:** `docs/superpowers/specs/2026-11-10-frente-b-administracion-escolar-diseno.md` (§5, §7, §8 «Lo que ninguna entrega puede saltarse», §9 punto 1, §10, §11 decisiones 5, 6, 15 y 16). Decisión: `memory/decisions/0106-paralelo-como-grupo-del-curso-periodo-y-permiso-de-calificar.md`.

## Global Constraints

- **Una institución sin periodos, y un curso sin periodo, se comportan exactamente como hoy.** Cada listado y cada puerta que se toca lleva una prueba de regresión para ese caso.
- **Solo `CLOSED` cambia algo.** Un curso de un periodo `PLANNED` o `ACTIVE` se escribe igual que uno sin periodo.
- **La pregunta vive en un solo sitio** (`catalog`): `CourseView.readOnly`, `CourseView.requireWritable()`, `Courses.isReadOnly`. Ningún otro módulo lee `academic_period` desde Java. La única excepción son las dos consultas nativas de la Tarea 7, que filtran en SQL por la razón que allí se explica.
- **Orden de las comprobaciones en una escritura:** primero el permiso de siempre (403 o 404, sin cambios), después `409 COURSE_READ_ONLY`. Ninguna prueba de permisos existente cambia de resultado.
- **Las lecturas siguen funcionando en un curso cerrado**, también las que escriben por dentro: crear el muro del foro al abrirlo, marcar un tema como leído, registrar avance de lectura o de vídeo, unirse a una reunión.
- **Migración aditiva**, primera línea `-- compat: additive`, con el siguiente número libre en `main` al implementarse (al escribir el plan, `V49`; si `main` avanzó, se toma el siguiente y se anota en el runbook).
- **Tabla nueva:** `tenant_id uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE`, `ENABLE` + `FORCE ROW LEVEL SECURITY`, política `tenant_isolation` (`USING`/`WITH CHECK (tenant_id = app_current_tenant())`), alta en `RlsInvariantTest.EXPECTED` y en un `BackupContributor` (patrón de `V47__course_groups.sql`).
- **Permiso nuevo:** constante en `access/Capabilities.java` y en `ALL`, y migración que lo concede por arquetipo a las instituciones existentes (bloque `DO` de `V47__course_groups.sql`). `admin` lo recibe por `Capabilities.ALL`; no se añade a ningún otro rol de `DefaultRoles`.
- **Peso:** ningún límite de `frontend/scripts/check-bundle.mjs` sube. `/tenant/courses/[id]` está a 319 de 321 KB: lo que se monte al cargar esa página (aviso, selector) reutiliza componentes que ya están en el paquete, y todo diálogo nuevo va en `lazy.tsx` y se monta tras un clic. Si `pnpm build` pasa el límite, se carga en diferido; el límite no se toca.
- Todo texto de interfaz en `frontend/messages/es.json` **y** `en.json`. La palabra es «periodo» (en inglés, *term*). El aviso dice «Periodo cerrado: este curso es de solo lectura».
- Cada `ErrorCode` nuevo lleva su clave en `backend/src/main/resources/messages.properties` y `messages_en.properties`.
- Las pantallas nuevas pasan `expectNoA11yViolations` en Vitest y entran en `frontend/e2e/mobile-reflow.spec.ts` (320 px y axe).
- TDD: cada tarea ve fallar sus pruebas antes de implementar, y lo deja dicho en su informe.
- Código, comentarios, nombres de prueba y commits en español. Commits convencionales. Nunca `git stash`. Sin push.
- Backend: `cd backend && ./mvnw -B test -Dtest=<Clase>`. Frontend: Node 24 (`export PATH="$HOME/.nvm/versions/node/v24.14.0/bin:$PATH"`), `cd frontend && pnpm test && pnpm typecheck && pnpm lint && pnpm build`.

## Decisiones tomadas al planificar

Completan la spec donde no bajaba al detalle. Las marcadas con (★) cambian lo que ve una persona y van al mensaje final para el usuario.

1. **(★) Un curso de solo lectura no se saca de su periodo.** Editar el curso, moverlo de categoría, cambiarle o quitarle el periodo y borrarlo responden 409 mientras su periodo esté cerrado. La única salida es reabrir el periodo (`period:manage`). Es la lectura literal de «no hay excepciones por curso» y evita que quien tiene `course:update` se salte el cierre.
2. **(★) No se asigna un curso a un periodo cerrado** (409 `PERIOD_CLOSED`). Para añadir un curso a un periodo ya cerrado: reabrir, asignar, cerrar.
3. **(★) Un periodo con cursos no se borra** (409 `PERIOD_IN_USE`). Borrar uno cerrado reabriría sus cursos sin que nadie lo decida. Las cohortes que apuntaban a un periodo borrado quedan sin periodo (`ON DELETE SET NULL`).
4. **Quién ve la lista de periodos:** quien tiene `course:browse` (todo usuario), porque el filtro de la lista de cursos la necesita. El número de cursos de cada periodo solo se devuelve a quien tiene `period:manage`.
5. **Quién asigna el periodo de un curso:** quien tiene `course:update` en ese curso (selector en Ajustes, como dice la spec). El de una cohorte, quien tiene `cohort:manage`. El periodo de una cohorte es informativo: no restringe nada.
6. **(★) La lista de cursos por defecto esconde los periodos planificados y los cerrados** (spec §5.3: «periodos activos más cursos sin periodo»). Un curso de un periodo `PLANNED` se encuentra con el filtro y en «Mis cursos».
7. **(★) Responder a la asistencia de un evento y entrar a una reunión siguen permitidos** en un curso cerrado: la spec lista qué deja de funcionar y eso no está. Crear, editar y borrar eventos del curso sí se bloquean, y no salen recordatorios.
8. **(★) Fijar y cerrar un tema del foro se bloquean** en un curso cerrado (ya se bloquean hoy cuando el foro está en solo lectura). Ocultar, restituir y resolver denuncias siguen permitidos, como pide la spec.
9. **(★) Borrar una cohorte conectada a un curso cerrado se rechaza** (409 `COURSE_READ_ONLY`): borrarla daría de baja a sus miembros de ese curso y rompería la foto fija. Reabrir el periodo o quitar antes el método.
10. **Una grabación que llega cuando el curso ya está cerrado no se publica sola:** queda lista y alguien la publica a mano si el periodo se reabre.
11. **El foro contesta `COURSE_READ_ONLY`, no `FORUM_READ_ONLY`,** cuando la causa es el periodo, y «Reabrir el foro» no se ofrece ni funciona en un curso cerrado (la spec: el cierre manda sobre la reapertura).
12. **`CourseAccess` y `EventView.canEdit` bajan a `false` en un curso cerrado**, y `CourseAccess` añade `readOnly`. Son contratos de interfaz («qué puedes hacer ahora»); las puertas del servidor no dependen de ellos y comprueban el permiso real antes del 409. No se hace lo mismo con `materials.canEdit`, que también decide lecturas (ver borradores).
13. **No se crea el curso con periodo:** se asigna después, en Ajustes. La carga masiva de la entrega 4 no crea cursos.

## Review Focus

1. **Institución sin periodos:** la lista de cursos por defecto, «Mis cursos», `CourseAccess` y cada escritura devuelven lo mismo que antes. Pruebas en las Tareas 3, 4, 6, 8, 9, 10 y 11.
2. **Escapar del cierre:** quien tiene `course:update` intenta quitar o cambiar el periodo, mover o borrar un curso cerrado; quien tiene `forum:reopen` intenta reabrir el foro. Espera 409. Pruebas en las Tareas 3 y 10.
3. **Lecturas que escriben:** en un curso cerrado, abrir el foro por primera vez (crea el muro), abrir un tema (marca leído) y registrar avance responden 200. Pruebas en las Tareas 8 y 10.
4. **Reabrir aplica lo pendiente:** material programado que venció con el periodo cerrado, una persona que salió de la cohorte y una matrícula que caducó se aplican en el primer repaso tras reabrir. Pruebas en las Tareas 7 y 8.
5. **Los cursos cerrados no atascan los repasos:** con más filas pendientes en cursos cerrados que el tamaño de la tanda (200), una fila pendiente de un curso abierto se procesa igual. Prueba en la Tarea 7.
6. **Respaldo:** restaurar un paquete con periodos devuelve los periodos, el periodo de cada curso y su estado de solo lectura; restaurar uno anterior deja los cursos sin periodo. Prueba en la Tarea 1.

---

### Task 1: Esquema, permiso, errores y respaldo

**Files:**
- Create: `backend/src/main/resources/db/migration/V49__academic_period.sql`
- Create: `catalog/internal/domain/AcademicPeriod.java`, `catalog/internal/repo/AcademicPeriodRepository.java`
- Modify: `catalog/internal/domain/Course.java` y `catalog/internal/repo/CourseRepository.java` (solo la columna y el recuento)
- Modify: `access/Capabilities.java`, `shared/error/ErrorCode.java`, `messages.properties`, `messages_en.properties`
- Modify: `catalog/internal/CatalogBackupContributor.java`
- Modify: `backend/src/test/java/cloud/aulasvirtuales/lms/RlsInvariantTest.java`
- Test: `catalog/AcademicPeriodMigrationTest.java` (crear, patrón de `enrollment/CourseGroupsMigrationTest`), `backup/internal/PeriodBackupTest.java` (crear, patrón de `ProgressBackupTest`)

**Interfaces:**
- Produces (esquema):
  - `academic_period(id, tenant_id, name text 1..120, code text ≤50 NULL, starts_on date NULL, ends_on date NULL, status text NOT NULL DEFAULT 'PLANNED' CHECK (status IN ('PLANNED','ACTIVE','CLOSED')), created_at)`; único `(tenant_id, lower(name))`; `CHECK (starts_on IS NULL OR ends_on IS NULL OR ends_on >= starts_on)`.
  - `course.period_id uuid NULL REFERENCES academic_period(id) ON DELETE SET NULL`, con índice.
  - `cohort.period_id uuid NULL REFERENCES academic_period(id) ON DELETE SET NULL`.
  - Permiso `period:manage` (`component` `catalog`, `risk` 2), concedido al arquetipo `MANAGER` de cada institución.
- Produces (código):
  - `Capabilities.PERIOD_MANAGE = "period:manage"`, en `ALL`.
  - `ErrorCode.COURSE_READ_ONLY` (409, `error.course.read-only`), `PERIOD_NAME_TAKEN` (409, `error.period.name-taken`), `PERIOD_CLOSED` (409, `error.period.closed`), `PERIOD_IN_USE` (409, `error.period.in-use`).
  - Entidad `AcademicPeriod` (`@TenantId`, `enum Status { PLANNED, ACTIVE, CLOSED }`) y su repositorio, con `Set<UUID> findIdsByStatus(Status)` y `boolean existsByNameIgnoreCase(String)`.
  - `Course.periodId` (`@Column(name = "period_id") private UUID periodId`, con el patrón de `categoryId`: getter y `setPeriodId(UUID)` que llama a `touch()`) y `long CourseRepository.countByPeriodId(UUID)`. Nada lo usa aún.
  - Respaldo: en `CatalogBackupContributor`, `academic_period` **antes** de `course` (`BackupTable.of("academic_period", "t.created_at, t.id")`); el contribuyente de matrícula (orden 60) restaura `cohort` después.

- [ ] **Step 1: Pruebas que fallan**

```java
// AcademicPeriodMigrationTest
@Test void existingTenantsGetPeriodManageOnTheManagerArchetypeOnly()   // MANAGER sí; EDITING_TEACHER, TEACHER, STUDENT, AUTHENTICATED no
@Test void aNewTenantAdminHasPeriodManage()                            // por Capabilities.ALL
@Test void endsBeforeStartsIsRejectedByTheSchema()
// PeriodBackupTest (los periodos y sus asignaciones se siembran por JDBC: la API llega en las Tareas 2 y 3)
@Test void aRoundTripRestoresPeriodsAndTheirCoursesAndCohorts()        // periodo CLOSED con un curso y una cohorte → respaldo → borrar → restaurar: mismo periodo, mismo estado, period_id intacto en ambos
@Test void aPackageWithoutThePeriodTableRestoresCoursesWithoutPeriod() // paquete sin academic_period: restaura, cursos con period_id nulo, aviso de tabla ausente
```

- [ ] **Step 2:** Run `./mvnw -B test -Dtest='AcademicPeriodMigrationTest,PeriodBackupTest'` → FAIL.
- [ ] **Step 3: Implementar** la migración (tabla, RLS, columnas, permiso con el bloque `DO` de V47), la constante, los cuatro errores con sus textos en los dos idiomas, las entidades, los repositorios, `RlsInvariantTest.EXPECTED` y el contribuyente de respaldo.
- [ ] **Step 4:** Run `./mvnw -B clean test -Dtest='AcademicPeriodMigrationTest,PeriodBackupTest,RlsInvariantTest,BackupFlowTest,MigrationHeaderTest,MessageBundlesTest,ModularityTest'` → PASS.
- [ ] **Step 5: Commit** `feat(periodos): tabla de periodos académicos, permiso period:manage y respaldo`

---

### Task 2: API de periodos

**Files:**
- Create: `catalog/internal/PeriodService.java`, `catalog/internal/web/PeriodController.java`, `catalog/Periods.java`, `catalog/PeriodRef.java`
- Test: `catalog/internal/PeriodFlowTest.java` (crear, con la preparación de `CatalogFlowTest`)

**Interfaces:**
- Consumes: entidades, repositorios, permiso y errores de la Tarea 1.
- Produces:
  - `GET /api/tenant/periods` → `List<PeriodDto>` ordenada por `starts_on` descendente (nulos al final) y nombre. Exige `course:browse` en el nodo de sistema.
  - `POST /api/tenant/periods` (201), `PATCH /api/tenant/periods/{id}`, `PUT /api/tenant/periods/{id}/status`, `DELETE /api/tenant/periods/{id}` (204). Exigen `period:manage`.
  - `record PeriodDto(UUID id, String name, String code, LocalDate startsOn, LocalDate endsOn, String status, Long courseCount)`; `courseCount` (de `countByPeriodId`) es `null` para quien no tiene `period:manage`.
  - `record PeriodBody(@NotBlank @Size(max = 120) String name, @Size(max = 50) String code, LocalDate startsOn, LocalDate endsOn)`; `record PatchPeriod(@Size(min = 1, max = 120) String name, @Size(max = 50) String code, LocalDate startsOn, LocalDate endsOn, Boolean clearDates)`; `record StatusBody(@NotNull String status)`.
  - API pública del catálogo: `interface Periods { Optional<PeriodRef> find(UUID id); PeriodRef require(UUID id); Map<UUID, String> names(Collection<UUID> ids); }` y `record PeriodRef(UUID id, String name, String status)` con `boolean closed()`. `require` responde 404 `NOT_FOUND`.
- Reglas: cualquier cambio de estado entre los tres es válido (activar, cerrar, reabrir, volver a planificado); un estado fuera de los tres → 422 `VALIDATION`. Nombre repetido sin distinguir mayúsculas → 409 `PERIOD_NAME_TAKEN`. Fin anterior al inicio → 422 `VALIDATION`. Borrar un periodo con algún curso → 409 `PERIOD_IN_USE` (la guarda se escribe aquí; su prueba por la API está en la Tarea 3, que es la que permite asignar un curso).

- [ ] **Step 1: Pruebas que fallan**

```java
@Test void createEditAndListAPeriod()                         // 201 PLANNED → PATCH nombre y fechas → GET lo refleja, courseCount 0
@Test void namesAreUniqueIgnoringCase()                       // "Año 2026" y "año 2026" → 409 PERIOD_NAME_TAKEN; renombrarse a sí mismo no choca
@Test void anEndBeforeTheStartIsRejected()                    // 422, en POST y en PATCH
@Test void theStatusMovesFreelyAmongTheThree()                // PLANNED→ACTIVE→CLOSED→ACTIVE→PLANNED, 200 cada uno; "X" → 422
@Test void onlyPeriodManageWrites()                           // teacher: POST, PATCH, PUT status, DELETE → 403
@Test void everyoneListsButOnlyManagersSeeTheCourseCount()    // estudiante: GET 200 con courseCount null; admin: número
@Test void aPeriodWithoutCoursesIsDeleted()                   // 204; GET ya no lo trae
@Test void periodsOfOneInstitutionAreInvisibleToAnother()     // RLS
@Test void twoPeriodsCanBeActiveAtOnce()
```

- [ ] **Step 2:** Run `./mvnw -B test -Dtest=PeriodFlowTest` → FAIL.
- [ ] **Step 3: Implementar** servicio (clase `@Transactional`, permisos con `permissions.has(userId, capability)` como `CohortService.require`), controlador y la interfaz `Periods` implementada por el servicio.
- [ ] **Step 4:** Run `./mvnw -B test -Dtest='PeriodFlowTest,CatalogFlowTest,ModularityTest'` → PASS.
- [ ] **Step 5: Commit** `feat(periodos): crear, editar, activar, cerrar y reabrir periodos`

---

### Task 3: El periodo del curso y el curso de solo lectura (catálogo)

**Files:**
- Modify: `catalog/CourseView.java`, `catalog/Courses.java`, `catalog/internal/CatalogService.java`, `catalog/internal/web/CatalogController.java`
- Modify: toda prueba que construya `CourseView` a mano (`grep -rn "new CourseView(" backend/src`)
- Test: `catalog/internal/CoursePeriodFlowTest.java` (crear)

**Interfaces:**
- Consumes: Tareas 1 y 2.
- Produces:
  - `CourseView(..., String groupMode, UUID periodId, boolean readOnly)` con `public void requireWritable()` (lanza `DomainException(ErrorCode.COURSE_READ_ONLY)` si `readOnly`).
  - `Courses.isReadOnly(UUID courseId)` (`false` si el curso no existe) y `Courses.readOnlyAmong(Collection<UUID> courseIds)` → `Set<UUID>`.
  - `CatalogService.view(Course)` deja de ser estática: resuelve `readOnly` con `periodRepo.findById(periodId)` para un curso (caché de primer nivel dentro de la transacción) y con una sola consulta `findIdsByStatus(CLOSED)` para las listas (`findAll`, `visibleCourses`, `searchCourses`). Un curso sin periodo no hace ninguna consulta más.
  - `PatchCourse` gana `UUID periodId` y `Boolean clearPeriod` (gana `clearPeriod` si vienen los dos). `CourseDto` gana `periodId` y `readOnly`.
  - `CourseAccess` gana `boolean readOnly`; con `readOnly`, `canUpdate`, `canDelete`, `canManageEnrolments`, `canConfigureEnrolments` y `canManageGroups` valen `false` y `canViewEnrolments` no cambia.
- Reglas:
  - `updateCourse` (también por `POST /courses/{id}/move`) y `deleteCourse`: tras el permiso de siempre, 409 `COURSE_READ_ONLY` si el curso es de solo lectura.
  - Asignar un periodo que no existe → 404; uno `CLOSED` → 409 `PERIOD_CLOSED`.
  - `Courses.setGroupMode` no se toca (su llamador, matrícula, pone la puerta en la Tarea 6).

- [ ] **Step 1: Pruebas que fallan**

```java
@Test void aCourseStartsWithoutPeriodAndWritable()              // GET course: periodId null, readOnly false; access.readOnly false y permisos como siempre
@Test void assignAndClearThePeriodFromTheCourseSettings()       // PATCH {"periodId":P} → refleja, courseCount del periodo 1; PATCH {"clearPeriod":true} → null
@Test void closingThePeriodMakesItsCoursesReadOnlyAndReopeningUndoesIt()   // PUT status CLOSED → readOnly true; ACTIVE → false; un curso de otro periodo no cambia
@Test void aPlannedOrActivePeriodDoesNotRestrictAnything()
@Test void aReadOnlyCourseCannotBeEditedMovedDeletedOrTakenOutOfItsPeriod() // PATCH nombre, PATCH clearPeriod, PATCH otro periodo, POST move, DELETE → 409 COURSE_READ_ONLY, también para el admin
@Test void aCourseCannotBeAssignedToAClosedPeriod()             // 409 PERIOD_CLOSED
@Test void withoutCourseUpdateTheAnswerIsStill403()             // estudiante sobre un curso cerrado: 403, no 409
@Test void courseAccessDropsWritePermissionsWhileReadOnly()     // teacher: canUpdate, canManageEnrolments, canManageGroups false; canViewEnrolments true; readOnly true
@Test void aPeriodWithCoursesCannotBeDeleted()                  // 409 PERIOD_IN_USE
@Test void myCoursesCarryThePeriodAndTheReadOnlyFlag()          // GET /me/courses → course.periodId y course.readOnly
```

- [ ] **Step 2:** Run `./mvnw -B test -Dtest=CoursePeriodFlowTest` → FAIL.
- [ ] **Step 3: Implementar.**
- [ ] **Step 4:** Run `./mvnw -B test -Dtest='CoursePeriodFlowTest,PeriodFlowTest,CatalogFlowTest,EnrollmentFlowTest,ForumNotifierVideoTitleTest,ModularityTest'` → PASS.
- [ ] **Step 5: Commit** `feat(periodos): periodo del curso y curso de solo lectura al cerrar el periodo`

---

### Task 4: Filtro por periodo en la lista de cursos

**Files:**
- Modify: `catalog/internal/repo/CourseRepository.java` (`search`), `catalog/internal/CatalogService.java` (`searchCourses`), `catalog/internal/web/CatalogController.java` (`courses`)
- Test: `catalog/internal/CourseListByPeriodFlowTest.java` (crear)

**Interfaces:**
- Produces: `GET /api/tenant/courses` gana el parámetro `period`: ausente o `current` → cursos sin periodo más los de periodos `ACTIVE`; `all` → todos; `none` → sin periodo; un UUID → los de ese periodo (el que sea su estado). Otro valor → 422 `VALIDATION`. Se combina con `query`, `categoryId` e `includeHidden` como hoy.

- [ ] **Step 1: Pruebas que fallan**

```java
@Test void withoutPeriodsTheDefaultListIsTheSameAsBefore()     // institución sin periodos: mismos cursos y mismo total que con period=all
@Test void theDefaultShowsActivePeriodsAndCoursesWithoutPeriod() // cursos: sin periodo, ACTIVE, PLANNED, CLOSED → salen los dos primeros
@Test void allNoneAndAnIdFilterAsTheyRead()                    // all: 4; none: 1; <id del cerrado>: 1
@Test void theFilterCombinesWithSearchAndCategory()
@Test void anInvalidValueIs422()
```

- [ ] **Step 2:** Run `./mvnw -B test -Dtest=CourseListByPeriodFlowTest` → FAIL.
- [ ] **Step 3: Implementar** el parámetro y la condición en la consulta `search`.
- [ ] **Step 4:** Run `./mvnw -B test -Dtest='CourseListByPeriodFlowTest,CatalogFlowTest'` → PASS.
- [ ] **Step 5: Commit** `feat(periodos): filtro por periodo en la lista de cursos`

---

### Task 5: Periodo de la cohorte

**Files:**
- Modify: `enrollment/internal/domain/Cohort.java`, `enrollment/internal/CohortService.java`, `enrollment/internal/web/CohortController.java`
- Test: `enrollment/internal/CohortPeriodFlowTest.java` (crear)

**Interfaces:**
- Consumes: `catalog.Periods` (Tarea 2).
- Produces: `CohortDto(..., long memberCount, UUID periodId)`; `CohortBody` gana `UUID periodId`; `PatchCohort` gana `UUID periodId` y `Boolean clearPeriod`. Un periodo que no existe → 404. El periodo de una cohorte se acepta en cualquier estado y no restringe nada.

- [ ] **Step 1: Pruebas que fallan**

```java
@Test void aCohortIsCreatedWithAPeriodAndItCanBeChangedAndCleared()
@Test void anUnknownPeriodIs404()
@Test void deletingThePeriodLeavesTheCohortWithoutPeriod()      // periodo sin cursos: DELETE 204 → cohorte con periodId null
@Test void aCohortOfAClosedPeriodKeepsWorking()                 // añadir y quitar miembros: 200
```

- [ ] **Step 2:** Run `./mvnw -B test -Dtest=CohortPeriodFlowTest` → FAIL.
- [ ] **Step 3: Implementar.**
- [ ] **Step 4:** Run `./mvnw -B test -Dtest='CohortPeriodFlowTest,ModularityTest'` más las clases de prueba que ya ejercitan `/api/tenant/cohorts` (`grep -rl "api/tenant/cohorts" backend/src/test`) → PASS.
- [ ] **Step 5: Commit** `feat(periodos): periodo de la cohorte`

---

### Task 6: Matrícula y paralelos: puertas de escritura

**Files:**
- Modify: `enrollment/internal/EnrollmentService.java`, `enrollment/internal/CourseGroupService.java`, `enrollment/internal/CohortService.java`
- Test: `enrollment/internal/ReadOnlyCourseEnrolmentFlowTest.java` (crear, con la preparación de `RestrictedTeacherEnrolmentFlowTest`: curso con paralelos, estudiantes y docentes)

**Interfaces:**
- Consumes: `CourseView.requireWritable()`, `Courses.isReadOnly` (Tarea 3).
- Produces: 409 `COURSE_READ_ONLY`, después del permiso de cada método, en:
  - `EnrollmentService`: `createMethod`, `updateMethod`, `deleteMethod`, `enrol`, `enrolAll`, `importRows` (también la vista previa), `updateEnrollment`, `unenrol`, `selfEnrol`, `selfUnenrol`.
  - `CourseGroupService`: `create`, `update`, `delete`, `addMembers`, `removeMember`, `setMode`.
  - `CohortService.delete`: si alguno de los métodos de la cohorte está en un curso de solo lectura (decisión 9).
- Las lecturas (`participants`, `listMethods`, `selfOptions`, `groups`, `members`, `mine`, `access`) no cambian.

- [ ] **Step 1: Pruebas que fallan**

```java
@Test void noEnrolmentWriteWorksInAReadOnlyCourse()        // admin: POST enrollments, PATCH, DELETE, import, import?dryRun, POST/PATCH/DELETE enrol-methods → 409 COURSE_READ_ONLY
@Test void noSectionWriteWorksInAReadOnlyCourse()          // POST/PATCH/DELETE groups, POST/DELETE members, PUT groups/mode → 409
@Test void selfEnrolAndSelfUnenrolAreRefused()             // 409; la matrícula existente sigue
@Test void readsKeepWorking()                              // participants, enrol-methods, groups, members, groups/access → 200 con los mismos datos
@Test void withoutThePermissionTheAnswerIsStill403()       // estudiante: POST enrollments → 403
@Test void reopeningThePeriodRestoresEveryWrite()
@Test void aCohortConnectedToAReadOnlyCourseCannotBeDeleted()   // 409; tras reabrir, 204
@Test void aCourseWithoutPeriodIsUntouched()               // regresión: todas las escrituras de arriba, 2xx
```

- [ ] **Step 2:** Run `./mvnw -B test -Dtest=ReadOnlyCourseEnrolmentFlowTest` → FAIL.
- [ ] **Step 3: Implementar** con `c.requireWritable()` justo después de la comprobación de permiso de cada método (`requireEnrolWrite`, `require`, `requireManage`, y tras `ENROL_SELF` en `selfEnrol`).
- [ ] **Step 4:** Run `./mvnw -B test -Dtest='ReadOnlyCourseEnrolmentFlowTest,EnrollmentFlowTest,RestrictedTeacherEnrolmentFlowTest,GroupTargetFlowTest,CourseGroupFlowTest'` → PASS.
- [ ] **Step 5: Commit** `feat(periodos): matrículas y paralelos no se escriben en un curso de solo lectura`

---

### Task 7: Matrícula: las tareas automáticas no tocan un curso cerrado

**Files:**
- Modify: `enrollment/internal/repo/EnrollmentRepository.java` (`findOutOfSync`, `findExpiredToUnenrol`), `enrollment/internal/EnrollmentService.java` (`syncAllCohortMethods`, `syncCohortMethod`, `onMemberAdded`, `onMemberRemoved`), `enrollment/internal/MembershipEnrollmentSync.java` (`visibleSorted`, `suspendPass`), `enrollment/internal/CourseGroupService.java` (`reconcileTargets(courseId)`)
- Test: `enrollment/internal/ReadOnlyCourseJobsTest.java` (crear; llama a `EnrollmentJobs.reconcile(true)` bajo `TenantContext.runAs`, como las pruebas de reconciliación existentes)

**Interfaces:**
- Consumes: `Courses.isReadOnly`, `Courses.readOnlyAmong`.
- Produces (comportamiento): mientras el periodo está cerrado, en sus cursos:
  - el repaso no cambia `effective` ni da de baja matrículas vencidas;
  - entrar o salir de una cohorte no crea ni quita matrículas, ni mueve de paralelo;
  - la sincronización de cohortes y de membresía de la institución los salta;
  - la reconciliación de paralelos de destino los salta.
  Al reabrir, el siguiente `reconcile(true)` aplica todo lo pendiente.
- **Por qué SQL en las dos consultas nativas:** se leen por tandas de 200 con `LIMIT`. Filtrar en Java después de leer dejaría la tanda llena de filas de cursos cerrados y las de cursos abiertos no se procesarían nunca. Las dos consultas añaden `AND NOT EXISTS (SELECT 1 FROM course c JOIN academic_period p ON p.id = c.period_id WHERE c.id = e.course_id AND p.status = 'CLOSED')`.

- [ ] **Step 1: Pruebas que fallan**

```java
@Test void whoLeavesTheCohortStaysInTheClosedCourse()            // curso cerrado con método de cohorte: quitar al miembro → sigue matriculado y en su paralelo
@Test void whoJoinsTheCohortIsNotEnrolledInTheClosedCourse()     // y sí en el curso abierto de la misma cohorte
@Test void anExpiredEnrolmentIsNotRemovedWhileClosed()           // endsAt pasado + método que da de baja: tras reconcile sigue; effective no cambia
@Test void reopeningAppliesWhatWasPending()                      // tras PUT status ACTIVE y reconcile(true): el que salió ya no está, el que entró está, la vencida se fue
@Test void closedCoursesDoNotStarveTheBatch()                    // 201 matrículas pendientes en un curso cerrado + 1 en uno abierto → la del abierto se procesa en la primera pasada
@Test void membershipSyncSkipsClosedCourses()                    // método MEMBERSHIP: un miembro nuevo de la institución no entra en el curso cerrado; uno que deja de serlo no se suspende
@Test void aCourseWithoutPeriodReconcilesAsBefore()              // regresión
```

- [ ] **Step 2:** Run `./mvnw -B test -Dtest=ReadOnlyCourseJobsTest` → FAIL.
- [ ] **Step 3: Implementar** el filtro SQL y los saltos por curso.
- [ ] **Step 4:** Run `./mvnw -B test -Dtest='ReadOnlyCourseJobsTest,GroupTargetFlowTest,EnrollmentFlowTest'` más las pruebas existentes de `MembershipEnrollmentSync` y de reconciliación → PASS.
- [ ] **Step 5: Commit** `feat(periodos): los repasos de matrícula saltan los cursos de solo lectura`

---

### Task 8: Material: puertas de escritura y publicaciones automáticas

**Files:**
- Modify: `material/internal/MaterialAccess.java`, `material/internal/MaterialService.java`
- Test: `material/internal/ReadOnlyCourseMaterialFlowTest.java` (crear, sobre `MaterialFlowSupport`); añadir casos a `MaterialSchedulerTest`, `VideoStatusFlowTest`, `PublishRecordingTest` y `ProgressFlowTest`

**Interfaces:**
- Consumes: `CourseView.requireWritable()`, `Courses.readOnlyAmong`.
- Produces:
  - `CourseView MaterialAccess.requireWrite(UUID courseId)` = `requireEdit` y después `requireWritable()`. `requireEdit` y `canEdit` no cambian (siguen sirviendo a lecturas y a banderas de interfaz).
  - Pasan a `requireWrite`: `lockedEditableSection`, `lockedEditableItem`, `requireEditableSectionCourse`, `editableSection`, `editableVideoOf`, `createSection`, `requestFileUpload`, `createActivityItem`, `renameActivityItem`, `createVideoUpload`. `courseQuota` se queda con `requireEdit`.
  - `requestVideoTranscription`: 409 tras su comprobación de permiso.
  - `publishDue(now)`: salta las secciones e ítems de cursos de solo lectura y los deja `SCHEDULED`.
  - `publishWaitingItems(videoId)`: salta los ítems de cursos de solo lectura (siguen en borrador con «publicar cuando esté listo»).
  - `publishRecordingAsSystem(...)`: lanza `COURSE_READ_ONLY` (el llamador ya lo registra y deja la grabación lista).
  - `ProgressService` no se toca.
- En los métodos con `Propagation.NOT_SUPPORTED`, la comprobación va dentro del `tx.execute` que ya comprueba el permiso, antes de cualquier llamada de red.

- [ ] **Step 1: Pruebas que fallan**

```java
// ReadOnlyCourseMaterialFlowTest
@Test void noContentWriteWorksInAReadOnlyCourse()        // crear/editar/mover/borrar sección e ítem, publicación, subir archivo, subir vídeo, pedir transcripción → 409 COURSE_READ_ONLY
@Test void theContentIsStillReadByEveryone()             // docente (con borradores) y estudiante: 200, mismo contenido que antes de cerrar
@Test void theQuotaIsStillRead()                         // GET cuota → 200
@Test void withoutCourseUpdateTheAnswerIsStill403()
@Test void aCourseWithoutPeriodIsUntouched()
// MaterialSchedulerTest
@Test void scheduledMaterialIsNotPublishedWhileClosedAndIsPublishedAfterReopening()
// VideoStatusFlowTest
@Test void aVideoThatBecomesReadyDoesNotPublishItsItemInAClosedCourse()
// PublishRecordingTest
@Test void aRecordingIsNotAutoPublishedIntoAClosedCourse()   // queda READY; tras reabrir, la publicación manual funciona
// ProgressFlowTest
@Test void progressIsStillRecordedInAReadOnlyCourse()        // beat y complete → 200 y la fila cambia
```

- [ ] **Step 2:** Run `./mvnw -B test -Dtest='ReadOnlyCourseMaterialFlowTest,MaterialSchedulerTest,VideoStatusFlowTest,PublishRecordingTest,ProgressFlowTest'` → FAIL (los casos nuevos).
- [ ] **Step 3: Implementar.**
- [ ] **Step 4:** Run las cinco clases más `MaterialSectionsFlowTest,MaterialItemsFlowTest,MaterialPublicationFlowTest` → PASS.
- [ ] **Step 5: Commit** `feat(periodos): el contenido no se edita ni se publica solo en un curso de solo lectura`

---

### Task 9: Tareas: entregar, calificar, configurar y recordatorios

**Files:**
- Modify: `assignment/internal/SubmissionService.java`, `AssignmentUploadService.java`, `GradingService.java`, `AssignmentService.java`, `AssignmentJobs.java`, `AssignmentViews.java`
- Test: `assignment/internal/web/ReadOnlyCourseAssignmentFlowTest.java` (crear, sobre `AssignmentFlowSupport`); añadir un caso a `AssignmentJobsTest`

**Interfaces:**
- Consumes: `AssignmentAccess.Ctx.course()` (ya es un `CourseView`).
- Produces:
  - 409 `COURSE_READ_ONLY`, tras el permiso, en `submit`, `requestUpload`, `complete`, `grade`, `returnSubmission`, `update` y `create`. `GradingService.list` y `detail` no cambian.
  - `AssignmentView` gana `boolean readOnly`. `canEdit` y `canGrade` no se rebajan (la interfaz decide con ellos quién entrega).
  - `AssignmentJobs.remind` salta las tareas de cursos de solo lectura sin reclamar el recordatorio (si el periodo se reabre antes del plazo, sale).

- [ ] **Step 1: Pruebas que fallan**

```java
@Test void aStudentCannotSubmitOrUploadInAReadOnlyCourse()     // 409; la entrega anterior sigue intacta
@Test void aTeacherCannotGradeReturnOrConfigure()              // 409
@Test void submissionsAndGradesAreStillRead()                  // docente: lista y detalle 200; estudiante: su entrega y su nota 200
@Test void theViewSaysReadOnly()                               // AssignmentView.readOnly true; false sin periodo; canGrade sin cambios
@Test void reopeningRestoresSubmittingAndGrading()             // spec §9 punto 1
@Test void whoCannotGradeStillGets403()
// AssignmentJobsTest
@Test void noReminderIsSentForAReadOnlyCourse()                // y el recordatorio no queda reclamado
```

- [ ] **Step 2:** Run `./mvnw -B test -Dtest='ReadOnlyCourseAssignmentFlowTest,AssignmentJobsTest'` → FAIL.
- [ ] **Step 3: Implementar.**
- [ ] **Step 4:** Run las dos clases más `SubmissionFlowTest,GradingFlowTest,AssignmentConfigFlowTest,GradingByGroupFlowTest` → PASS.
- [ ] **Step 5: Commit** `feat(periodos): no se entrega ni se califica en un curso de solo lectura`

---

### Task 10: Foro y comentarios de vídeo

**Files:**
- Modify: `forum/internal/ForumAccess.java`, `SpaceStore.java` (`Row.view`, `ensureWall`), `ModerationService.java`, `ForumPostService.java`, `ActivityService.java`, `ActivityJobs.java`, y el DTO de `SpaceInfo` en `ForumViews.java`
- Test: `forum/internal/web/ReadOnlyCourseForumFlowTest.java` (crear, sobre `ForumFlowSupport`); añadir un caso a `ActivityJobsTest`

**Interfaces:**
- Consumes: `CourseView.readOnly`, `CourseView.requireWritable()`.
- Produces:
  - `SpaceView.writable` es `false` cuando el curso es de solo lectura, **también si el foro estaba reabierto**; `canReopen` es `false`. `SpaceInfo` gana `boolean courseReadOnly`.
  - `ForumAccess.requireWrite`: tras el 403 de siempre, 409 `COURSE_READ_ONLY` si el curso es de solo lectura; solo después, el `FORUM_READ_ONLY` de hoy.
  - `ModerationService.setReopened`: 409 `COURSE_READ_ONLY`. `pin` y `close` (tema): 409 `COURSE_READ_ONLY`. `hide`, `unhide` y `resolve` no cambian.
  - `ForumPostService.delete`: quien no modera recibe 409 `COURSE_READ_ONLY`; quien modera sigue pudiendo retirar.
  - `ActivityService.create` y `update` (también cuando solo cambian fechas o política): 409 tras el permiso.
  - `ActivityJobs.process`: salta las actividades de cursos de solo lectura.

- [ ] **Step 1: Pruebas que fallan**

```java
@Test void nobodyPostsRepliesEditsReactsOrReportsInAReadOnlyCourse()   // estudiante y docente: 409 COURSE_READ_ONLY (no FORUM_READ_ONLY)
@Test void videoCommentsAreClosedToo()
@Test void theSpaceSaysNotWritableAndWhy()                      // writable false, canReopen false, courseReadOnly true
@Test void reopeningTheForumIsRefusedAndAnEarlierReopeningDoesNotCount()  // foro reabierto tras endAt + periodo cerrado → writable false; PUT reopen → 409
@Test void moderatorsStillHideUnhideAndResolveReports()         // 200
@Test void pinningAndClosingATopicAreRefused()                  // 409
@Test void openingTheForumForTheFirstTimeAndReadingATopicWork() // curso cerrado sin muro creado: GET muro 200; GET tema 200 (marca leído)
@Test void theParticipationReportIsStillDownloaded()            // informe y CSV → 200
@Test void anActivityForumCannotBeCreatedOrEdited()             // también PATCH solo de fechas → 409
@Test void aCourseEndedButWithoutClosedPeriodStillAnswersForumReadOnly()   // regresión del comportamiento de hoy
// ActivityJobsTest
@Test void noReminderOrClosingNoticeForAReadOnlyCourse()
```

- [ ] **Step 2:** Run `./mvnw -B test -Dtest='ReadOnlyCourseForumFlowTest,ActivityJobsTest'` → FAIL.
- [ ] **Step 3: Implementar.**
- [ ] **Step 4:** Run las dos clases más `ForumPostsFlowTest,ForumModerationFlowTest,ForumAccessTest` y las de comentarios de vídeo → PASS.
- [ ] **Step 5: Commit** `feat(periodos): el foro de un curso de solo lectura no admite escritura y la moderación sigue`

---

### Task 11: Calendario: eventos del curso y recordatorios

**Files:**
- Modify: `calendar/internal/EventAccess.java`, `EventService.java`, `EventUploadService.java`, `CalendarJobs.java`, y la construcción de `EventView.canEdit`
- Test: `calendar/internal/web/ReadOnlyCourseEventFlowTest.java` (crear, con la preparación de `EventFlowTest`); añadir un caso a `CalendarJobsTest`

**Interfaces:**
- Consumes: `Courses.isReadOnly`, `CourseView.requireWritable()`.
- Produces:
  - `EventService.create` (evento de curso), `update` y `delete` (ocurrencia o serie) y `EventUploadService.requestUpload`: 409 `COURSE_READ_ONLY` tras el permiso. La puerta sigue usando el permiso real (`EventAccess.canEdit` sin rebajar): quien no puede editar recibe 403 como hoy. Los eventos de la institución (`courseId` nulo) no cambian.
  - `EventView.canEdit` (solo el dato que viaja a la interfaz) es `false` para un evento de un curso de solo lectura.
  - `CalendarJobs.remind` salta los eventos de cursos de solo lectura sin marcarlos como recordados.
  - `AttendanceService.respond`/`withdraw` y `MeetingService.join` no cambian (decisión 7).

- [ ] **Step 1: Pruebas que fallan**

```java
@Test void courseEventsCannotBeCreatedEditedOrDeletedInAReadOnlyCourse()  // también una serie y la portada → 409
@Test void whoCannotEditStillGets403()                           // estudiante: PATCH evento del curso cerrado → 403
@Test void theEventsAreStillListedAndTheirEditFlagIsOff()        // GET 200, canEdit false
@Test void institutionEventsAreUntouched()                       // crear y editar un evento sin curso → 2xx
@Test void attendanceCanStillBeAnswered()                        // respond → 200
@Test void aCourseWithoutPeriodIsUntouched()
// CalendarJobsTest
@Test void noReminderForAnEventOfAReadOnlyCourseAndItStaysPending()   // tras reabrir dentro de la ventana, sale
```

- [ ] **Step 2:** Run `./mvnw -B test -Dtest='ReadOnlyCourseEventFlowTest,CalendarJobsTest'` → FAIL.
- [ ] **Step 3: Implementar.**
- [ ] **Step 4:** Run las dos clases más `EventFlowTest,EventSeriesFlowTest,AttendanceFlowTest,EventRecordingFlowTest,RecordingPipelineFlowTest` → PASS. Run `./mvnw -B clean test` (suite completa del backend) → PASS.
- [ ] **Step 5: Commit** `feat(periodos): los eventos de un curso de solo lectura no se editan ni se recuerdan`

---

### Task 12: Frontend: datos de periodos y pantalla `/admin/periods`

**Files:**
- Create: `frontend/src/lib/periods/{types,api,hooks,errors}.ts` con sus pruebas (patrón de `frontend/src/lib/groups/`)
- Create: `frontend/src/app/tenant/(app)/admin/periods/{page.tsx,periods-view.tsx,period-dialog.tsx,close-period-dialog.tsx,lazy.tsx}` con sus pruebas (patrón de `admin/cohorts/`)
- Modify: `frontend/src/components/app/tenant-shell.tsx` (entrada de menú), `frontend/messages/{es,en}.json` (espacios `periods` y `nav.periods`)

**Interfaces:**
- Consumes: API de la Tarea 2.
- Produces:
  - `PeriodDto { id; name; code: string | null; startsOn: string | null; endsOn: string | null; status: 'PLANNED' | 'ACTIVE' | 'CLOSED'; courseCount: number | null }`.
  - `periodsApi.{list, create, update, setStatus, remove}`; `periodsKey = ['periods']`; `usePeriods()`, `useCreatePeriod()`, `useUpdatePeriod()`, `useSetPeriodStatus()`, `useDeletePeriod()`. Cambiar el estado invalida también `['courses']` y `['course']`.
  - `periodErrorMessage(e, t, fallback)` con `PERIOD_NAME_TAKEN`, `PERIOD_IN_USE`, `PERIOD_CLOSED`, `FORBIDDEN`.
  - Página: `requireCapability('/admin/periods', 'period:manage', …)`; entrada «Periodos» en el grupo de cursos del menú, visible con `period:manage`.
- Pantalla: tabla `<Table stack>` con nombre, código, fechas, estado y número de cursos; «Nuevo periodo»; por fila «Editar», «Activar», «Cerrar», «Reabrir» y «Eliminar» según el estado. «Cerrar» abre una confirmación que dice cuántos cursos quedan en solo lectura. «Eliminar» solo se ofrece con 0 cursos.

- [ ] **Step 1: Pruebas que fallan** (Vitest): lista con sus estados y acciones por estado; crear y editar; nombre repetido marca el campo; la confirmación de cierre nombra el número de cursos («3 cursos quedarán en solo lectura»; con 0, lo dice); reabrir; eliminar ausente con cursos; vacío; sin violaciones de accesibilidad; la entrada de menú aparece solo con el permiso.
- [ ] **Step 2:** Run `pnpm test -- periods` → FAIL.
- [ ] **Step 3: Implementar.** Diálogos en `lazy.tsx` con `next/dynamic` + `DialogLoading`, montados tras el primer clic.
- [ ] **Step 4:** Run `pnpm test && pnpm typecheck && pnpm lint && pnpm build` → PASS (`/tenant/admin/periods` bajo 300 KB).
- [ ] **Step 5: Commit** `feat(periodos): pantalla de periodos académicos`

---

### Task 13: Frontend: selector de periodo en el curso y en la cohorte

**Files:**
- Modify: `frontend/src/lib/api/types.ts` (`CourseDto.periodId`, `CourseDto.readOnly`, `CourseAccess.readOnly`, `CohortDto.periodId`, `MyCourse.course.periodId` y `.readOnly`)
- Modify: `frontend/src/app/tenant/(app)/courses/[id]/settings-panel.tsx`, `admin/cohorts/cohort-dialog.tsx`, `admin/cohorts/cohorts-view.tsx`
- Modify: los datos de prueba que construyen `CourseDto` (`src/lib/site/…`, `admin/site/properties/test-courses.ts` y las pruebas de la página del curso)
- Create: `frontend/src/components/app/period-select.tsx` con su prueba

**Interfaces:**
- Consumes: `usePeriods()` (Tarea 12); `PatchCourse.periodId`/`clearPeriod` (Tarea 3); cuerpo de cohorte con `periodId`/`clearPeriod` (Tarea 5).
- Produces: `PeriodSelect({ value, onChange, id, allowClosed })`: opción «Sin periodo» y un periodo por línea con su estado; sin `allowClosed`, los cerrados salen desactivados. Si la institución no tiene periodos, el selector no se pinta.
- Ajustes del curso: el periodo viaja en el mismo `PATCH` que el resto. La cohorte admite periodos en cualquier estado (`allowClosed`). La lista de cohortes muestra el periodo en una columna cuando alguna lo tiene.

- [ ] **Step 1: Pruebas que fallan:** el selector no aparece sin periodos; asignar y quitar el periodo del curso envía `periodId` / `clearPeriod`; un periodo cerrado no se puede elegir para un curso y sí para una cohorte; `PERIOD_CLOSED` del servidor muestra su texto; la columna de la cohorte.
- [ ] **Step 2:** Run `pnpm test -- settings-panel cohort period-select` → FAIL.
- [ ] **Step 3: Implementar.**
- [ ] **Step 4:** Run `pnpm test && pnpm typecheck && pnpm lint && pnpm build` → PASS (`/tenant/courses/[id]` dentro de 321 KB; si no, el selector se carga en diferido).
- [ ] **Step 5: Commit** `feat(periodos): elegir el periodo de un curso y de una cohorte`

---

### Task 14: Frontend: filtro por periodo y «Anteriores»

**Files:**
- Modify: `frontend/src/app/tenant/(app)/courses/page.tsx`, `courses/courses-view.tsx`, `frontend/src/app/tenant/(app)/(home)/dashboard.tsx`, `frontend/src/lib/site/client.ts`

**Interfaces:**
- Consumes: parámetro `period` (Tarea 4); `MyCourse.course.readOnly` (Tarea 13).
- Produces:
  - Lista «Todos»: un `Select` de periodo junto al de categoría, con «Periodos activos» (por defecto, no envía el parámetro), «Todos los periodos» (`all`), «Sin periodo» (`none`) y cada periodo. La clave de consulta pasa a `['courses', page, q, category, period]` y la condición de «lista inicial» incluye el valor por defecto. Sin periodos en la institución, el selector no se pinta.
  - «Mis cursos»: los cursos con `readOnly` van a una sección «Anteriores», debajo de los demás; sin ninguno, la sección no existe. Igual en el panel de inicio.
  - El selector de cursos del editor del sitio pide `period=all`.

- [ ] **Step 1: Pruebas que fallan:** el filtro añade `period` a la petición y a la clave; el valor por defecto usa la lista inicial del servidor y los demás no; «Anteriores» agrupa los de solo lectura y no aparece sin ellos; sin periodos no hay selector; el editor del sitio pide todos.
- [ ] **Step 2:** Run `pnpm test -- courses-view dashboard` → FAIL.
- [ ] **Step 3: Implementar.**
- [ ] **Step 4:** Run `pnpm test && pnpm typecheck && pnpm lint && pnpm build` → PASS.
- [ ] **Step 5: Commit** `feat(periodos): filtro por periodo en los cursos y sección «Anteriores»`

---

### Task 15: Frontend: aviso de solo lectura y controles desactivados

**Files:**
- Create: `frontend/src/components/app/read-only-notice.tsx` con su prueba
- Modify: `frontend/src/app/tenant/(app)/courses/[id]/course-view.tsx`, `groups/page.tsx` (o `groups-view.tsx`), `assignments/[itemId]/` (panel de entregas y de calificación), `content/assignment-panel.tsx`, `community/read-only-banner.tsx`, `overview.tsx` / `self-enrol-card.tsx`
- Modify: `frontend/src/lib/assignment/types.ts` (`readOnly`), `frontend/src/lib/community/types.ts` (`courseReadOnly`), y los `errors.ts` de `groups`, `community`, `assignment`, `material` y `lib/api/enrol-errors.ts` (caso `COURSE_READ_ONLY`)
- Modify: `frontend/messages/{es,en}.json`

**Interfaces:**
- Consumes: `CourseDto.readOnly`, `CourseAccess` ya rebajado (Tarea 3), `AssignmentView.readOnly` (Tarea 9), `SpaceInfo.courseReadOnly` (Tarea 10), `EventView.canEdit` ya rebajado (Tarea 11).
- Produces:
  - `ReadOnlyNotice()`: `<Alert tone="info">` con «Periodo cerrado: este curso es de solo lectura». Se pinta bajo la cabecera del curso, en la pantalla de paralelos y en la de una tarea cuando `readOnly`.
  - Con `CourseAccess` rebajado, «Gestionar» pierde «Ajustes» y «Métodos de matrícula», y contenido, participantes, paralelos y calendario pierden sus controles de edición sin tocar esos componentes. Se comprueba con pruebas, no se supone.
  - Tarea: el estudiante no ve el formulario de entrega y lee el aviso; el docente ve las entregas y las notas con calificar y devolver desactivados.
  - Foro: con `courseReadOnly`, el aviso del foro dice el motivo del periodo y no ofrece «Reabrir»; no se pintan dos avisos en la pestaña.
  - Auto-matrícula: la tarjeta no se ofrece en un curso de solo lectura.
  - Cada mapa de errores traduce `COURSE_READ_ONLY` (clave `<dominio>.errors.COURSE_READ_ONLY`), para quien llegue con la pantalla ya abierta cuando se cierra el periodo.

- [ ] **Step 1: Pruebas que fallan:** el aviso aparece con `readOnly` y no sin él; «Gestionar» sin «Ajustes» ni «Métodos»; sin botón «Editar contenido», sin «Matricular» ni «Nuevo evento»; formulario de entrega ausente y nota visible; calificar desactivado; foro con un solo aviso y sin «Reabrir»; cada mapa de errores devuelve el texto de `COURSE_READ_ONLY`; sin violaciones de accesibilidad.
- [ ] **Step 2:** Run `pnpm test` → FAIL (los casos nuevos).
- [ ] **Step 3: Implementar.**
- [ ] **Step 4:** Run `pnpm test && pnpm typecheck && pnpm lint && pnpm build` → PASS (`/tenant/courses/[id]` dentro de 321 KB).
- [ ] **Step 5: Commit** `feat(periodos): aviso de periodo cerrado y controles de escritura desactivados`

---

### Task 16: E2E, 320 px, runbook y memoria

**Files:**
- Create: `frontend/e2e/periods.spec.ts`
- Modify: `frontend/e2e/support/course-fixtures.ts` (`createPeriod`, `assignPeriod`, `setPeriodStatus`), `frontend/e2e/mobile-reflow.spec.ts`
- Modify: `docs/deploy.md` (sección nueva), `CHANGELOG.md`. `PRODUCT.md` no se toca (se corrige al cerrar la entrega 4)
- Create: `memory/decisions/<siguiente número libre>-periodo-academico-solo-lectura-por-modulo-y-foto-fija.md` (al escribir el plan, 0109)
- Modify: `memory/context/estado-actual.md`, `memory/tasks/backlog.md`, `memory/knowledge/aprendizajes.md`, `memory/00-index.md`

**Interfaces:**
- Consumes: todo lo anterior.
- Produces: `createPeriod(page, name): Promise<string>`, `assignPeriod(page, courseId, periodId): Promise<void>`, `setPeriodStatus(page, periodId, status): Promise<void>` (por el BFF, con `call`).

- [ ] **Step 1: E2E** (`periods.spec.ts`, escenarios; spec §9 punto 1):
  1. El administrador crea un periodo en `/admin/periods`, lo asigna a un curso desde Ajustes y lo activa.
  2. Lo cierra: la confirmación dice el número de cursos. El estudiante abre la tarea, lee el aviso y no tiene formulario de entrega; `probe` confirma 409 al entregar por la API. El docente ve la entrega y no puede calificar.
  3. El curso pasa a «Anteriores» en «Mis cursos» y deja la lista por defecto; el filtro «Todos los periodos» lo trae.
  4. El administrador reabre: el estudiante entrega y el docente califica.
- [ ] **Step 2: 320 px y axe:** `/admin/periods` (con un periodo sembrado y su gancho «Listo») y la página de un curso de solo lectura (aviso visible) entran en `mobile-reflow.spec.ts`.
- [ ] **Step 3:** Run `pnpm e2e` (con el backend de la rama levantado contra una base desechable) → PASS, sin fallos nuevos.
- [ ] **Step 4: Runbook** (`docs/deploy.md`, sección nueva): migración y su número, permiso concedido, qué avisar (decisiones ★), comprobaciones tras desplegar, vuelta atrás (un backend anterior no conoce el cierre: los cursos de periodos cerrados vuelven a ser editables hasta que regrese la versión nueva), límites conocidos. **Changelog**, **ADR** (decisiones 1 a 13 y por qué el filtro SQL de la Tarea 7), **memoria** (`estado-actual`, `backlog`, `aprendizajes`, índice).
- [ ] **Step 5:** Run suite completa: `cd backend && ./mvnw -B clean test`; `cd frontend && pnpm test && pnpm typecheck && pnpm lint && pnpm build` → PASS.
- [ ] **Step 6: Commit** `test(periodos): e2e del cierre y la reapertura` y `docs(periodos): runbook, changelog, ADR y memoria`
