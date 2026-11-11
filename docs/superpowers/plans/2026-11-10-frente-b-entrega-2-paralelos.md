# Frente B, entrega 2: paralelos — plan de implementación

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Un curso puede tener varios paralelos: cada estudiante pertenece a uno, un docente atiende uno, varios o todos, y cada curso decide si sus docentes ven todos los paralelos o solo los suyos.

**Architecture:** El paralelo es una entidad del módulo de matrícula (`course_group`, `course_group_member` con dueño de la pertenencia). El módulo publica una sola regla, «estudiantes visibles para quien mira», que consumen tareas, foro, avance, insignias y calendario. Calificar deja de exigir `course:update` y pasa a un permiso propio. La pantalla de paralelos es una subruta del curso para no pesar en la página del curso.

**Tech Stack:** Spring Boot 4 / Java 21 / Spring Modulith (`enrollment`, `catalog`, `access`, `assignment`, `forum`, `material`, `gamification`, `calendar`), PostgreSQL 17 con RLS forzada, Flyway; Next.js 16 App Router + BFF, next-intl, TanStack Query; Vitest + vitest-axe, Playwright (proyectos `chromium` y `mobile`).

**Spec:** `docs/superpowers/specs/2026-11-10-frente-b-administracion-escolar-diseno.md` (§3, §4, §8 «Lo que ninguna entrega puede saltarse», §9 puntos 2, 3 y 6, §10). Decisión: `memory/decisions/0106-paralelo-como-grupo-del-curso-periodo-y-permiso-de-calificar.md`.

## Global Constraints

- **Un curso sin paralelos, o con `group_mode = NONE`, se comporta exactamente como hoy.** Cada listado que se toca lleva una prueba de regresión para ese caso.
- **Migraciones aditivas**, primera línea `-- compat: additive`, numeradas a partir del siguiente número libre en `main` al implementarse (**renumeradas el 2026-11-10 a `V46`–`V48`** al integrar `main`, que trajo `V45__cancelacion.sql`; al escribir el plan era `V45`; otra rama local, `feat/cobros-cancelacion`, lleva una `V44` propia que tendrá que renumerarse). Si `main` avanzó, se toma el siguiente libre y se anota.
- **Tabla nueva:** `tenant_id uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE`, `ENABLE` + `FORCE ROW LEVEL SECURITY`, política `tenant_isolation` (`USING`/`WITH CHECK (tenant_id = app_current_tenant())`), alta en `RlsInvariantTest.EXPECTED` y en un `BackupContributor`.
- **Permiso nuevo:** constante en `access/Capabilities.java` y en `ALL`, alta en `access/internal/DefaultRoles.java` y migración que lo concede **por arquetipo** a los roles de las instituciones existentes (patrón de `V18__forum.sql:143-170`).
- **La regla de visibilidad vive en un solo sitio** (`enrollment/CourseGroups`). Ningún otro módulo la reimplementa. Se resuelve una vez por petición.
- **Un docente restringido que pide por URL a un estudiante de otro paralelo recibe 404**, no una lista vacía ni 403.
- **Peso:** ningún límite de `frontend/scripts/check-bundle.mjs` sube. `/tenant/courses/[id]` está a 318 de 321 KB: la pantalla de paralelos es una subruta y todo diálogo nuevo se monta con `React.lazy` tras un clic.
- Todo texto de interfaz en `frontend/messages/es.json` **y** `en.json`. La palabra es «paralelo» (en inglés, *section*).
- Cada `ErrorCode` nuevo lleva su clave en `backend/src/main/resources/messages.properties` y `messages_en.properties`.
- Las pantallas nuevas pasan `expectNoA11yViolations` en Vitest y entran en `frontend/e2e/mobile-reflow.spec.ts` (320 px y axe).
- Código, comentarios, nombres de prueba y commits en español. Commits convencionales. Nunca `git stash`. Sin push.
- Backend: `cd backend && ./mvnw -B test -Dtest=<Clase>`. Frontend: Node 24 (`export PATH="$HOME/.nvm/versions/node/v24.14.0/bin:$PATH"`), `cd frontend && pnpm test && pnpm typecheck && pnpm lint && pnpm build`.

## Decisiones tomadas al planificar

Completan la spec donde no bajaba al detalle. Las tres últimas se apartan de su letra y van al mensaje final para el usuario.

1. **Con `ENROL` y `MANUAL` en conflicto gana `ENROL`.** Si un método con paralelo de destino alcanza a un estudiante que tenía un paralelo puesto a mano, el del método lo sustituye.
2. **La restricción afecta a las filas de estudiantes.** Un docente restringido sigue viendo a sus colegas docentes del curso en la lista de participantes.
3. **Un evento dirigido a un paralelo lo ven** sus miembros y los docentes que ven ese paralelo (asignados a él, sin asignar, o con `group:access_all`).
4. **Quien puede editar el curso pero no calificar tampoco entrega.** La regla del que entrega pasa a «matriculado, sin `course:update` y sin `assignment:grade`».
5. **(Se aparta de §4.4.) La pantalla de paralelos es una subruta** (`/courses/{id}/groups`, enlazada desde «Gestionar»), no una pestaña: una pestaña contaría en el peso de la página del curso.
6. **(Se aparta de §4.4.) «Mover a varios a la vez» vive en la pantalla de paralelos** («Añadir personas»), no en la lista de participantes, que solo ofrece mover a una persona. La lista de participantes es una importación estática de la página del curso y no admite una selección múltiple sin pasar el límite de peso.
7. **(Amplía §4.4.) La lista de insignias de la vista de participación** (`BadgeService.students`) también respeta la regla de visibilidad: es un listado de estudiantes para docentes que la spec no nombró.

## Review Focus

1. **Curso sin paralelos o en `NONE`:** participantes, entregas, pendientes de calificar, informe del foro, avance, insignias y calendario devuelven lo mismo que antes. Prueba de regresión en las Tareas 5, 6, 7 y 8.
2. **Acceso por URL fuera del propio paralelo:** un docente restringido pide el detalle de una entrega, califica, pide el avance o el CSV del foro de un estudiante de otro paralelo. Espera 404 o que el estudiante no aparezca. Pruebas en las Tareas 6 y 7.
3. **Varias matrículas de la misma persona:** con matrícula manual y por cohorte, quitar una conserva el paralelo; quitar la última lo borra; suspender no lo borra. Pruebas en las Tareas 3 y 4.
4. **Borrar un paralelo en uso:** métodos y eventos que apuntaban a él quedan sin paralelo y un evento que era de un paralelo pasa a verlo todo el curso. La confirmación de la interfaz lo dice. Pruebas en las Tareas 2, 8 y 11.
5. **Cambiar el modo de ida y vuelta** (`SEPARATE` → `NONE` → `SEPARATE`): las pertenencias se conservan y la restricción vuelve intacta. Prueba en la Tarea 5.
6. **Docente recién matriculado en un curso `SEPARATE`:** ve todo hasta que se le asigna un paralelo (riesgo aceptado en la spec §4.3). La pantalla de paralelos lo avisa. Prueba en la Tarea 11.

---

### Task 1: Permiso propio de calificar (`assignment:grade`)

**Files:**
- Create: `backend/src/main/resources/db/migration/V46__assignment_grade.sql`
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/access/Capabilities.java`, `access/internal/DefaultRoles.java`
- Modify: `assignment/internal/AssignmentAccess.java`, `GradingService.java`, `AssignmentViews.java`
- Modify: `frontend/src/lib/assignment/types.ts` y los componentes de `frontend/src/app/tenant/(app)/courses/[id]/` que usan `canGrade` para mostrar controles de **configuración** de la tarea
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/assignment/internal/web/GradingPermissionFlowTest.java` (crear, sobre `AssignmentFlowSupport`), `assignment/AssignmentGradeMigrationTest.java` (crear, patrón de `AssignmentMigrationTest`)

**Interfaces:**
- Produces:
  - `Capabilities.ASSIGNMENT_GRADE = "assignment:grade"`, en `ALL`. Por defecto: `admin` (por `ALL`), `teacher`, `assistant`.
  - `AssignmentAccess.Ctx(CourseView course, UUID userId, ActivityItemView item, boolean canEdit, boolean canGrade)`; `Ctx requireGrade(UUID courseId, UUID itemId)` (403 si no puede calificar).
  - `AssignmentView` gana `boolean canEdit` (configurar) junto al `canGrade` que ya tiene, que pasa a significar solo «puede calificar».
  - La migración concede `assignment:grade` a los arquetipos `MANAGER`, `EDITING_TEACHER` y `TEACHER` de cada institución.

- [ ] **Step 1: Pruebas que fallan**

```java
@Test void anAssistantListsGradesAndReturnsSubmissions()      // rol assistant: GET submissions 200, PUT grade 200, DELETE grade 200
@Test void anAssistantCannotConfigureTheAssignment()          // PATCH assignment → 403; la vista trae canGrade=true y canEdit=false
@Test void whoCanGradeCannotSubmit()                          // assistant matriculado: POST entrega → 403
@Test void aTeacherStillGradesAndConfigures()                 // rol teacher: sin cambios; canGrade=true, canEdit=true, pendingToGrade presente
@Test void aStudentCannotGrade()                              // GET submissions → 403; canGrade=false, pendingToGrade ausente
// AssignmentGradeMigrationTest
@Test void existingTenantsGetTheCapabilityByArchetype()       // tras la migración: MANAGER, EDITING_TEACHER y TEACHER la tienen en el nodo de sistema; STUDENT y AUTHENTICATED no
```

- [ ] **Step 2:** Run `cd backend && ./mvnw -B test -Dtest='GradingPermissionFlowTest,AssignmentGradeMigrationTest'` → FAIL.
- [ ] **Step 3: Implementar.** Migración con el patrón de `V18__forum.sql` (un solo permiso, tres arquetipos). `AssignmentAccess` recibe `Permissions` y calcula `canGrade` con `permissions.has(userId, ASSIGNMENT_GRADE, course.nodeId())`. `GradingService.list`, `detail`, `grade` y `returnSubmission` pasan de `requireEdit` a `requireGrade`. `AssignmentViews.of` decide `pendingToGrade` con `ctx.canGrade()`. `requireSubmitter` rechaza a quien tenga `canEdit` **o** `canGrade`. `AssignmentService.update`, `limits` y `create` siguen con `canEdit`.
- [ ] **Step 4:** Frontend: `AssignmentDto.canEdit: boolean`; los controles de configuración de la tarea dependen de `canEdit` y el panel de entregas y el contador, de `canGrade`. Añadir el caso a las pruebas de componente que ya cubren esos controles.
- [ ] **Step 5:** Run `./mvnw -B test -Dtest='GradingPermissionFlowTest,AssignmentGradeMigrationTest,GradingFlowTest,SubmissionFlowTest,MigrationHeaderTest,ModularityTest'` → PASS. Run `cd frontend && pnpm test && pnpm typecheck && pnpm lint` → PASS.
- [ ] **Step 6: Commit** `feat(tareas): permiso propio de calificar, separado de editar el curso`

---

### Task 2: Paralelos del curso: esquema, modo y gestión

**Files:**
- Create: `backend/src/main/resources/db/migration/V47__course_groups.sql`
- Create: `enrollment/internal/domain/CourseGroup.java`, `CourseGroupMember.java`, `enrollment/internal/repo/CourseGroupRepository.java`, `CourseGroupMemberRepository.java`, `enrollment/internal/CourseGroupService.java`, `enrollment/internal/web/CourseGroupController.java`
- Modify: `access/Capabilities.java`, `access/internal/DefaultRoles.java`, `shared/error/ErrorCode.java`, `messages.properties`, `messages_en.properties`
- Modify: `catalog/internal/domain/Course.java`, `catalog/CourseView.java`, `catalog/internal/CatalogService.java` (construcción de `CourseView`, `updateCourse`, `CourseAccess`), `catalog/internal/web/CatalogController.java` (`CourseDto`, `PatchCourse`)
- Modify: `enrollment/internal/EnrollmentBackupContributor.java`
- Modify: `backend/src/test/java/cloud/aulasvirtuales/lms/RlsInvariantTest.java` y la prueba que construye `CourseView` a mano (`forum/internal/ForumNotifierVideoTitleTest.java`)
- Test: `enrollment/internal/CourseGroupFlowTest.java` (crear, con la preparación de `EnrollmentFlowTest`)

**Interfaces:**
- Produces (esquema):
  - `course_group(id, tenant_id, course_id → course ON DELETE CASCADE, name text 1..100, id_number text ≤100 NULL, description text DEFAULT '', sort_order int DEFAULT 0, created_at)`; único `(course_id, lower(name))`; único `(course_id, id_number)` donde no es nulo.
  - `course_group_member(id, tenant_id, group_id → course_group CASCADE, course_id → course CASCADE, user_id → app_user CASCADE, source_type text CHECK IN ('MANUAL','ENROL'), source_id uuid NULL → enrol_method(id) ON DELETE CASCADE, added_at)`; `UNIQUE (group_id, user_id)`; `CHECK ((source_type = 'ENROL') = (source_id IS NOT NULL))`; índice `(course_id, user_id)`.
  - `course.group_mode text NOT NULL DEFAULT 'NONE' CHECK (group_mode IN ('NONE','VISIBLE','SEPARATE'))`.
  - `enrol_method.group_id uuid NULL → course_group(id) ON DELETE SET NULL`, con `CHECK (group_id IS NULL OR type IN ('SELF','COHORT'))`.
  - Permisos `group:manage` (`MANAGER`, `EDITING_TEACHER`) y `group:access_all` (`MANAGER`).
- Produces (código):
  - `CourseView(..., Instant endAt, String groupMode)`; `CourseDto.groupMode`; `PatchCourse.groupMode` (valor fuera de los tres → 422 `VALIDATION`); `CourseAccess.canManageGroups`.
  - `Capabilities.GROUP_MANAGE`, `Capabilities.GROUP_ACCESS_ALL`.
  - `ErrorCode.GROUP_NAME_TAKEN` (409, `error.group.name-taken`), `GROUP_ID_NUMBER_TAKEN` (409, `error.group.id-number-taken`).
  - REST `/api/tenant/courses/{courseId}/groups`: `GET` → `List<GroupDto>` (exige `enrol:view`); `POST` (201), `PATCH /{groupId}`, `DELETE /{groupId}` (exigen `group:manage`).
  - `record GroupDto(UUID id, String name, String idNumber, String description, int students, int teachers)` y `record GroupBody(@NotBlank @Size(max = 100) String name, @Size(max = 100) String idNumber, @Size(max = 2000) String description)`. En esta tarea `students` y `teachers` valen 0; los rellena la Tarea 3.
  - Respaldo, en este orden dentro del contribuyente de matrícula: `cohort`, `cohort_member`, `course_group`, `enrol_method`, `enrollment`, `course_group_member` (las claves foráneas no son diferibles: el orden las satisface).

- [ ] **Step 1: Pruebas que fallan**

```java
@Test void aCourseStartsWithoutGroupsAndInModeNone()              // GET groups → []; GET course → groupMode "NONE"
@Test void createRenameAndDeleteAGroup()                          // 201 → PATCH nombre → GET lo refleja → DELETE 204 → GET []
@Test void namesAreUniquePerCourseIgnoringCase()                  // "A" y "a" en el mismo curso → 409 GROUP_NAME_TAKEN; en otro curso → 201
@Test void idNumberIsUniquePerCourse()                            // → 409 GROUP_ID_NUMBER_TAKEN
@Test void onlyGroupManageWritesAndEnrolViewReads()               // assistant: GET 200, POST 403; estudiante: GET 403
@Test void theModeIsChangedWithTheCourseAndValidated()            // PATCH course {"groupMode":"SEPARATE"} → 200; {"groupMode":"X"} → 422
@Test void courseAccessSaysWhoCanManageGroups()                   // teacher true, assistant false
@Test void groupsOfOneInstitutionAreInvisibleToAnother()          // RLS: otra institución no los ve
@Test void deletingTheCourseDeletesItsGroups()
```

- [ ] **Step 2:** Run `./mvnw -B test -Dtest=CourseGroupFlowTest` → FAIL.
- [ ] **Step 3: Implementar** migración, entidades, repositorios, servicio y controlador; `Course.groupMode`; `CourseView` con su campo nuevo en los dos sitios que lo construyen; `CourseAccess.canManageGroups`; permisos, errores y mensajes; `RlsInvariantTest.EXPECTED` con las dos tablas; contribuyente de respaldo en el orden indicado.
- [ ] **Step 4:** Run `./mvnw -B test -Dtest='CourseGroupFlowTest,RlsInvariantTest,BackupFlowTest,MigrationHeaderTest,ModularityTest,EnrollmentFlowTest'` → PASS.
- [ ] **Step 5: Commit** `feat(paralelos): paralelos del curso, modo por curso y permisos`

---

### Task 3: Pertenencia a un paralelo

**Files:**
- Modify: `enrollment/internal/CourseGroupService.java`, `enrollment/internal/web/CourseGroupController.java`, `enrollment/internal/EnrollmentService.java` (`remove`, `removeMethod`), `shared/error/ErrorCode.java`, los dos `messages*.properties`
- Test: `enrollment/internal/CourseGroupMembershipFlowTest.java` (crear)

**Interfaces:**
- Consumes: tablas y permisos de la Tarea 2; `EnrollmentRepository.findByCourseIdAndUserId`; `Permissions.courseRoles()` para saber el arquetipo de un `roleCode`.
- Produces:
  - `GET /courses/{courseId}/groups/{groupId}/members` → `List<GroupMemberDto>` (`enrol:view`), con `record GroupMemberDto(UserRef user, boolean teaching, String source)` (`source`: `MANUAL` o `ENROL`).
  - `POST /courses/{courseId}/groups/{groupId}/members` cuerpo `{"userIds":[…]}` (≤ 500) → `List<MemberResult>` con `record MemberResult(UUID userId, String outcome)`; `outcome`: `ADDED`, `MOVED`, `ALREADY`, `NOT_ENROLLED`, `PROTECTED`. Exige `group:manage`.
  - `DELETE /courses/{courseId}/groups/{groupId}/members/{userId}` → 204; 409 `GROUP_MEMBERSHIP_PROTECTED` (`error.group.membership-protected`) si la pertenencia es `ENROL`.
  - `void CourseGroupService.onEnrollmentsRemoved(UUID courseId, Collection<UUID> userIds)`: borra las pertenencias de quien ya no tiene ninguna fila de matrícula en el curso.
  - `GroupDto.students` y `GroupDto.teachers` reales (personas con matrícula vigente; `teaching` = alguna matrícula vigente con arquetipo `EDITING_TEACHER` o `TEACHER`).
- Reglas: «es docente» si alguna de sus matrículas en el curso tiene rol de arquetipo docente; si no, es estudiante. Un estudiante tiene como mucho una pertenencia en el curso: añadirlo a otro paralelo lo **mueve** (si su pertenencia actual es `ENROL` → `PROTECTED`, no se toca). Un docente acumula.

- [ ] **Step 1: Pruebas que fallan**

```java
@Test void aStudentBelongsToOneGroupAndAddingMovesHer()        // A luego B → outcome MOVED; members(A) vacío, members(B) la contiene
@Test void aTeacherCanBelongToSeveralGroups()                  // profe en A y B → ADDED dos veces; ambos lo listan con teaching=true
@Test void onlyEnrolledPeopleCanBeAdded()                      // usuario sin matrícula → NOT_ENROLLED y no se crea fila
@Test void addingTwiceIsANoOp()                                // → ALREADY
@Test void removingAManualMembership()                         // DELETE → 204; ya no aparece
@Test void suspendingAnEnrolmentKeepsTheMembershipButNotTheCount()   // suspender: la fila sigue; GroupDto.students baja a 0; reactivar: vuelve a 1
@Test void removingTheLastEnrolmentRemovesTheMembership()      // baja de la única matrícula → la pertenencia desaparece
@Test void removingOneOfTwoEnrolmentsKeepsTheMembership()      // manual + cohorte; baja la manual → sigue en su paralelo
@Test void deletingAnEnrolMethodCleansMembershipsOfThoseLeftWithoutEnrolment()
@Test void deletingTheUserOrTheGroupCascades()
@Test void countsSeparateStudentsFromTeachers()                // 2 estudiantes y 1 docente → students 2, teachers 1
```

- [ ] **Step 2:** Run `./mvnw -B test -Dtest=CourseGroupMembershipFlowTest` → FAIL.
- [ ] **Step 3: Implementar.** `EnrollmentService.remove` y `removeMethod` llaman a `onEnrollmentsRemoved` después de borrar las filas (los borrados por cascada de curso y usuario ya los cubre la base).
- [ ] **Step 4:** Run `./mvnw -B test -Dtest='CourseGroupMembershipFlowTest,CourseGroupFlowTest,EnrollmentFlowTest'` → PASS.
- [ ] **Step 5: Commit** `feat(paralelos): pertenencia con un paralelo por estudiante y limpieza al quedar sin matrícula`

---

### Task 4: Métodos de matrícula con paralelo de destino

**Files:**
- Modify: `enrollment/internal/domain/EnrolMethod.java`, `enrollment/internal/EnrollmentService.java` (`MethodSpec`, `applySpec`, `createMethod`, `updateMethod`, `selfEnrol`, `createSyncedEnrollment`, `onMemberAdded`, `applyRemoval`, `syncCohortMethod`, `syncAllCohortMethods`), `enrollment/internal/web/EnrollmentController.java` (`MethodDto`, `MethodBody`), `enrollment/internal/CourseGroupService.java`
- Test: `enrollment/internal/GroupTargetFlowTest.java` (crear)

**Interfaces:**
- Consumes: Tarea 3 (pertenencias, `onEnrollmentsRemoved`).
- Produces:
  - `MethodSpec(..., boolean clearAvailability, UUID groupId, boolean clearGroup)`; `MethodBody` gana `UUID groupId` y `Boolean clearGroup`; `MethodDto` gana `UUID groupId`.
  - Validación: `groupId` solo en `SELF` y `COHORT`, y de un paralelo del mismo curso; si no, 422 `VALIDATION`.
  - `void CourseGroupService.reconcileTargets(UUID courseId, UUID userId)`: deja la pertenencia `ENROL` de esa persona como dicta la regla; y `void reconcileTargets(UUID courseId)` para todo el curso.
- Regla que implementa `reconcileTargets`: entre las matrículas de la persona en el curso cuyo método tiene paralelo de destino, manda la del método con menor `sort_order` (a igualdad, el más antiguo). La persona queda con **una** pertenencia `ENROL` a ese paralelo y `source_id` de ese método. Para un estudiante, esa pertenencia sustituye a cualquier otra, también a una `MANUAL`. Si ninguna matrícula suya tiene método con destino, no queda pertenencia `ENROL`. Una matrícula suspendida cuenta (regla 1 de la spec §4.2: suspender no saca del paralelo).

- [ ] **Step 1: Pruebas que fallan**

```java
@Test void aCohortMethodWithATargetPutsItsMembersInThatGroup()      // crear método COHORT con groupId → los miembros quedan en el paralelo, source ENROL
@Test void joiningAndLeavingTheCohortJoinsAndLeavesTheGroup()       // alta en cohorte → entra; baja (removedAction UNENROL) → sale
@Test void leavingTheCohortWithAnotherEnrolmentLeavesNoGroup()      // tenía además matrícula manual → sigue en el curso, sin paralelo
@Test void selfEnrolmentWithATargetLandsInTheGroup()
@Test void changingTheTargetMovesEveryone()                         // PATCH método groupId B → todos pasan a B; clearGroup → nadie con ENROL
@Test void withTwoMethodsTheLowerSortOrderWins()                    // dos cohortes con destinos A y B → queda en el de menor sort_order
@Test void aMethodTargetReplacesAManualMembershipOfAStudent()       // estaba en B a mano → pasa a A (ENROL)
@Test void anEnrolSourcedMembershipCannotBeEditedByHand()           // POST a otro paralelo → PROTECTED; DELETE → 409
@Test void theTargetMustBeAGroupOfTheSameCourseAndOfAnAllowedType() // paralelo de otro curso → 422; método MANUAL con groupId → 422
@Test void deletingTheGroupLeavesTheMethodWithoutTarget()           // DELETE paralelo → método.groupId null; las matrículas siguen
@Test void thePeriodicReconciliationRepairsADriftedMembership()     // se borra a mano la fila (SQL) → jobs.reconcile(true) la repone
```

- [ ] **Step 2:** Run `./mvnw -B test -Dtest=GroupTargetFlowTest` → FAIL.
- [ ] **Step 3: Implementar.** Cada camino que crea, reactiva o borra una matrícula por método llama a `reconcileTargets(courseId, userId)` al final; `createMethod`/`updateMethod` con destino llaman a `reconcileTargets(courseId)`; `syncAllCohortMethods` reconcilia los cursos que tienen algún método con destino.
- [ ] **Step 4:** Run `./mvnw -B test -Dtest='GroupTargetFlowTest,CourseGroupMembershipFlowTest,EnrollmentFlowTest'` → PASS.
- [ ] **Step 5: Commit** `feat(paralelos): paralelo de destino en los métodos de cohorte y de auto-matrícula`

---

### Task 5: La regla de visibilidad y la lista de participantes

**Files:**
- Create: `enrollment/CourseGroups.java`, `enrollment/GroupRef.java`, `enrollment/internal/CourseGroupQueries.java`
- Modify: `enrollment/internal/EnrollmentService.java` (`participants`), `enrollment/internal/web/EnrollmentController.java` (`ParticipantDto`, parámetro `group`), `enrollment/internal/web/CourseGroupController.java`
- Test: `enrollment/internal/GroupVisibilityFlowTest.java` (crear)

**Interfaces:**
- Consumes: Tareas 2 a 4; `Courses.require(courseId).groupMode()`; `Permissions.has(userId, GROUP_ACCESS_ALL, nodeId)`.
- Produces (API pública del módulo, la única fuente de la regla):

```java
public record GroupRef(UUID id, String name) { }

public interface CourseGroups {
    /** Paralelos del curso, por orden y nombre. */
    List<GroupRef> of(UUID courseId);
    /** Paralelos de la persona en el curso. */
    List<GroupRef> groupsOf(UUID userId, UUID courseId);
    /** Paralelos por persona, para pintar una lista sin una consulta por fila. */
    Map<UUID, List<GroupRef>> groupsByUser(UUID courseId, Collection<UUID> userIds);
    /** ¿Tiene esta persona su vista limitada a sus paralelos en este curso? */
    boolean isRestricted(UUID viewerId, UUID courseId);
    /**
     * Estudiantes con matrícula vigente que quien mira puede ver. {@code group}: null = todos los visibles,
     * {@link #NO_GROUP} = los que no tienen paralelo, otro valor = ese paralelo.
     */
    List<UUID> visibleStudentIds(UUID viewerId, UUID courseId, UUID group);
    /** ¿Puede quien mira ver a este estudiante? */
    boolean canSeeStudent(UUID viewerId, UUID courseId, UUID studentId);
    /** ¿Ve quien mira este paralelo? Miembro, docente no restringido, o restringido que lo tiene asignado. */
    boolean seesGroup(UUID viewerId, UUID courseId, UUID groupId);
    UUID NO_GROUP = new UUID(0L, 0L);
}
```

  - Regla de `isRestricted`: el curso está en `SEPARATE`, quien mira no tiene `group:access_all`, tiene una matrícula vigente con arquetipo `EDITING_TEACHER` o `TEACHER`, y pertenece a algún paralelo.
  - Un filtro `group` que quien mira no ve devuelve lista vacía.
  - `ParticipantDto` gana `List<GroupRef> groups`. `GET /courses/{courseId}/participants` gana `group` (`<uuid>` o `none`). Para un docente restringido, las filas de **estudiantes** se limitan a los visibles; las de docentes no se filtran.
  - `GET /courses/{courseId}/groups/mine` → `List<GroupRef>`: los paralelos de quien llama. Cualquier persona con matrícula vigente (404 si no la tiene y tampoco puede ver el curso).

- [ ] **Step 1: Pruebas que fallan** (curso con paralelos A y B; estudiantes a1, a2 en A, b1 en B, s0 sin paralelo; `profeA` asistente en A, `profeAB` en A y B, `profeLibre` sin asignar, `admin`)

```java
@Test void inModeNoneNobodyIsRestricted()                        // profeA ve a1, a2, b1, s0
@Test void inModeVisibleNobodyIsRestricted()
@Test void inSeparateAnAssignedTeacherSeesOnlyHerGroups()        // profeA → a1, a2; profeAB → a1, a2, b1
@Test void inSeparateAnUnassignedTeacherAndTheAdminSeeEveryone() // profeLibre y admin → los cuatro
@Test void theGroupFilterNarrowsAndNoGroupListsTheUnassigned()   // admin: group=B → b1; group=none → s0
@Test void filteringByAGroupSheCannotSeeReturnsNothing()         // profeA con group=B → vacío
@Test void switchingTheModeBackAndForthKeepsMembershipsAndRestrictions() // SEPARATE → NONE → SEPARATE: mismo resultado que al principio
@Test void participantsCarryTheirGroupsAndRespectTheRestriction() // profeA: filas de a1, a2 y de los docentes; cada fila con groups
@Test void aPersonWithTwoEnrolmentsShowsTheSameGroupOnBothRows()
@Test void aCourseWithoutGroupsListsParticipantsExactlyAsBefore() // regresión: mismas filas, groups vacío
@Test void anyEnrolledPersonCanReadHerOwnGroups()                // a1 → [A]; s0 → []
@Test void canSeeStudentAndSeesGroupAgreeWithTheLists()
```

- [ ] **Step 2:** Run `./mvnw -B test -Dtest=GroupVisibilityFlowTest` → FAIL.
- [ ] **Step 3: Implementar** `CourseGroupQueries` con SQL (como `CohortQueries`) y la lista de participantes sobre `groupsByUser` (una consulta, no una por fila).
- [ ] **Step 4:** Run `./mvnw -B test -Dtest='GroupVisibilityFlowTest,EnrollmentFlowTest,ModularityTest'` → PASS.
- [ ] **Step 5: Commit** `feat(paralelos): regla de visibilidad por paralelo y participantes con su paralelo`

---

### Task 6: Entregas y calificación por paralelo

**Files:**
- Modify: `assignment/internal/GradingService.java`, `AssignmentViews.java`, `assignment/internal/web/GradingController.java`
- Test: `assignment/internal/web/GradingByGroupFlowTest.java` (crear, sobre `AssignmentFlowSupport`)

**Interfaces:**
- Consumes: `CourseGroups.visibleStudentIds`, `canSeeStudent` (Tarea 5); `requireGrade` (Tarea 1).
- Produces: `GET …/submissions` gana `group` (`<uuid>` o `none`); `GradingService.list(UUID courseId, UUID itemId, String status, String group, String cursor, Integer limit)`. El listado y `pendingToGrade` usan `visibleStudentIds(viewer, courseId, group)`. `detail`, `grade` y `returnSubmission` responden 404 si `canSeeStudent` es falso.

- [ ] **Step 1: Pruebas que fallan** (misma población que la Tarea 5, todos con entrega)

```java
@Test void aRestrictedTeacherListsOnlyHerStudents()                 // profeA → a1, a2
@Test void pendingToGradeCountsOnlyWhatTheViewerSees()              // profeA → 2; admin → 4
@Test void sheGetsA404ForASubmissionOfAnotherGroup()                // GET detalle de b1 → 404
@Test void sheCannotGradeOrReturnASubmissionOfAnotherGroup()        // PUT grade b1 → 404; DELETE grade b1 → 404; la entrega no cambia
@Test void theGroupFilterWorksForAnUnrestrictedTeacher()            // profeLibre: group=B → b1; group=none → s0
@Test void aCourseWithoutGroupsGradesExactlyAsBefore()              // regresión
```

- [ ] **Step 2:** Run `./mvnw -B test -Dtest=GradingByGroupFlowTest` → FAIL.
- [ ] **Step 3: Implementar.** El conjunto visible se pide una vez por petición.
- [ ] **Step 4:** Run `./mvnw -B test -Dtest='GradingByGroupFlowTest,GradingFlowTest,GradingPermissionFlowTest,SubmissionFlowTest'` → PASS.
- [ ] **Step 5: Commit** `feat(paralelos): entregas y calificación limitadas al paralelo de quien califica`

---

### Task 7: Foro, avance e insignias por paralelo

**Files:**
- Modify: `forum/internal/ParticipationService.java`, `forum/internal/web/ForumParticipationController.java`, `material/internal/ProgressService.java`, `gamification/internal/BadgeService.java` y su controlador
- Test: `forum/internal/web/ParticipationByGroupFlowTest.java`, `material/internal/ProgressByGroupFlowTest.java`, y un caso en la prueba de flujo que ya cubre `BadgeService.students`

**Interfaces:**
- Consumes: `CourseGroups.visibleStudentIds`, `canSeeStudent`.
- Produces: `GET …/forum/activities/{spaceId}/participation` y `…/participation.csv` ganan `group`; `ParticipationService.page(UUID courseId, UUID spaceId, String group, String cursor, Integer limit)` y `csv(UUID courseId, UUID spaceId, String group)`. `ProgressService.participants` descarta los ids que quien mira no ve. `BadgeService.students(courseId)` lista solo a los visibles.
- No cambian los recordatorios ni los avisos (`AssignmentJobs`, `ActivityJobs`, `ForumNotifier`): van a estudiantes, no son listados para docentes.

- [ ] **Step 1: Pruebas que fallan**

```java
@Test void theParticipationReportOfARestrictedTeacherListsOnlyHerStudents()
@Test void theCsvRespectsTheRestrictionAndTheFilter()               // profeA: sin b1; admin con group=B: solo b1
@Test void progressOfAStudentOfAnotherGroupIsNotReturned()          // profeA pide a1 y b1 → responde solo a1
@Test void badgesListOnlyVisibleStudents()
@Test void withoutGroupsTheThreeListsAreUnchanged()                 // regresión
```

- [ ] **Step 2:** Run las tres clases → FAIL.
- [ ] **Step 3: Implementar.**
- [ ] **Step 4:** Run esas clases más `ProgressFlowTest` y las pruebas de participación y de insignias que ya existían → PASS.
- [ ] **Step 5: Commit** `feat(paralelos): informe del foro, avance e insignias limitados al paralelo`

---

### Task 8: Eventos dirigidos a un paralelo

**Files:**
- Create: `backend/src/main/resources/db/migration/V48__event_group.sql`
- Modify: `calendar/internal/EventStore.java` (`Row`, sus copias `with…`, `SELECT`, `insert`, `update`, `map`), `SeriesStore.java`, `EventAudience.java`, `EventAccess.java` (`AudienceKey`), `EventService.java`, `EventViews.java`, `calendar/internal/web/EventRequests.java`, `shared/error/ErrorCode.java`, los dos `messages*.properties`
- Test: `calendar/internal/EventGroupFlowTest.java` (crear, con la preparación de la prueba de flujo de la audiencia por cohorte)

**Interfaces:**
- Consumes: `CourseGroups.of`, `seesGroup`, `groupsOf`.
- Produces:
  - `event.group_id` y `event_series.group_id` (`uuid NULL → course_group(id) ON DELETE SET NULL`), con `CHECK (group_id IS NULL OR cohort_id IS NULL)` e índices parciales como los de `V35`.
  - `AudienceBody(UUID cohortId, UUID groupId)`; `EventView` gana `GroupView group` con `record GroupView(UUID id, String name)`; `AudienceKey(UUID courseId, UUID cohortId, UUID groupId)`.
  - `ErrorCode.EVENT_GROUP_INVALID` (422, `error.event.group-invalid`): paralelo que no es del curso del evento, evento sin curso, o paralelo junto con cohorte.
  - `EventAudience.includes`: con paralelo, solo quien cumple `seesGroup`. `recipients`: los matriculados vigentes que cumplen `seesGroup`.
  - Los cambios de audiencia de una serie («este y los siguientes») llevan el paralelo igual que hoy llevan la cohorte.

- [ ] **Step 1: Pruebas que fallan**

```java
@Test void anEventForAGroupIsSeenByItsMembersAndTheTeachersWhoSeeIt()   // a1 sí; b1 no; profeA sí; profeB (solo en B, SEPARATE) no; profeLibre y admin sí
@Test void onlyThoseWhoSeeItAreNotifiedAndReminded()
@Test void theSubscribedCalendarFeedRespectsTheGroup()                 // el .ics de b1 no trae el evento
@Test void aGroupOfAnotherCourseOrAnInstitutionEventIsRejected()       // 422 EVENT_GROUP_INVALID
@Test void cohortAndGroupTogetherAreRejected()
@Test void deletingTheGroupMakesTheEventCourseWide()                   // tras borrar el paralelo, b1 lo ve
@Test void aSeriesKeepsItsGroupFromAGivenDateOn()
@Test void eventsWithoutGroupBehaveAsBefore()                          // regresión
```

- [ ] **Step 2:** Run `./mvnw -B test -Dtest=EventGroupFlowTest` → FAIL.
- [ ] **Step 3: Implementar.**
- [ ] **Step 4:** Run `./mvnw -B test -Dtest='EventGroupFlowTest,*Calendar*Test,*Event*Test,MigrationHeaderTest,BackupFlowTest'` → PASS.
- [ ] **Step 5: Commit** `feat(paralelos): eventos del curso dirigidos a un paralelo`

---

### Task 9: Paralelo en la matrícula manual y en su importación CSV

**Files:**
- Modify: `enrollment/internal/EnrolmentCsv.java`, `enrollment/internal/EnrollmentService.java` (`enrol`, `updateEnrollment`, `importRows`), `enrollment/internal/web/EnrollmentController.java` (`EnrolBody`, `PatchEnrollment`, `ImportRowBody`)
- Modify: `frontend/src/lib/utils/csv.ts`, `csv.test.ts`
- Test: `enrollment/internal/EnrolmentCsvTest.java` (o la prueba que ya cubre el analizador), `enrollment/internal/EnrolWithGroupFlowTest.java` (crear)

**Interfaces:**
- Consumes: Tarea 3 (añadir a un paralelo con las reglas de estudiante y docente).
- Produces:
  - `EnrolmentCsv.Row(int line, String login, String role, Instant start, Instant end, String group, String parseError)`; cabeceras aceptadas para la columna: `paralelo`, `group`, `grupo`, `seccion`, `section`. Sin cabecera, es la quinta columna.
  - `EnrolBody` y `PatchEnrollment` ganan `UUID groupId`; `PatchEnrollment` además `Boolean clearGroup`. `ImportRowBody` gana `String group`.
  - En el CSV, `group` se resuelve contra `id_number` y, si no hay, contra el nombre sin distinguir mayúsculas. Si no existe, la fila es `ERROR` con mensaje `group-not-found` y **no** se matricula. La vista previa (`dryRun`) lo detecta igual.
  - Frontend: `CsvRow.group?: string`, con las mismas cabeceras.

- [ ] **Step 1: Pruebas que fallan**

```java
@Test void manualEnrolmentCanPlaceThePersonInAGroup()               // POST enrollments con groupId → queda en el paralelo
@Test void editingAnEnrolmentMovesOrClearsTheGroup()                // PATCH groupId B → MOVED; clearGroup → sin paralelo
@Test void theCsvPlacesEachRowInItsGroupByIdNumberOrName()
@Test void anUnknownGroupIsAnErrorOnThatRowOnly()                   // esa fila ERROR group-not-found y sin matrícula; las demás CREATED
@Test void theDryRunReportsTheSameErrorsWithoutWriting()
@Test void aFileWithoutTheColumnImportsAsBefore()                   // regresión
// EnrolmentCsvTest
@Test void parsesTheGroupColumnUnderAnyOfItsHeaders()
```

```ts
// csv.test.ts
it('lee la columna paralelo con cualquiera de sus cabeceras', …)
it('sin esa columna, las filas no llevan group', …)
```

- [ ] **Step 2:** Run backend y `pnpm test src/lib/utils/csv.test.ts` → FAIL.
- [ ] **Step 3: Implementar.**
- [ ] **Step 4:** Run `./mvnw -B test -Dtest='EnrolWithGroupFlowTest,EnrolmentCsvTest,EnrollmentFlowTest'` y `pnpm test src/lib/utils` → PASS.
- [ ] **Step 5: Commit** `feat(paralelos): paralelo al matricular a mano y en la importación CSV de matrículas`

---

### Task 10: Frontend: tipos, datos y modo de paralelos en los ajustes

**Files:**
- Modify: `frontend/src/lib/api/types.ts` (`CourseDto`, `CourseAccess`, `ParticipantDto`, `EnrolMethodDto`, `ImportResult`)
- Create: `frontend/src/lib/groups/types.ts`, `api.ts`, `hooks.ts`, `errors.ts` y sus pruebas
- Modify: `frontend/src/app/tenant/(app)/courses/[id]/settings-panel.tsx` y su prueba
- Modify: `frontend/messages/es.json`, `en.json` (espacio nuevo `groups`; claves nuevas en `courses`)

**Interfaces:**
- Consumes: los contratos REST de las Tareas 2, 3 y 5.
- Produces:
  - Tipos: `GroupMode = 'NONE' | 'VISIBLE' | 'SEPARATE'`; `GroupRef { id: string; name: string }`; `GroupDto { id; name; idNumber: string | null; description; students: number; teachers: number }`; `GroupMemberDto { user: UserRef; teaching: boolean; source: 'MANUAL' | 'ENROL' }`; `MemberResult { userId: string; outcome: 'ADDED' | 'MOVED' | 'ALREADY' | 'NOT_ENROLLED' | 'PROTECTED' }`.
  - `CourseDto.groupMode: GroupMode`; `CourseAccess.canManageGroups: boolean`; `ParticipantDto.groups: GroupRef[]`; `EnrolMethodDto.groupId: string | null`.
  - `groupsApi` y hooks: `useGroups(courseId)` (clave `['groups', courseId]`), `useGroupMembers(courseId, groupId)`, `useMyGroups(courseId)`, y las mutaciones de crear, editar, borrar, añadir y quitar, que invalidan `['groups', courseId]` y `['participants', courseId]`.
  - `groupErrorMessage(e, t, fallback)` para `GROUP_NAME_TAKEN`, `GROUP_ID_NUMBER_TAKEN` y `GROUP_MEMBERSHIP_PROTECTED`.
  - Ajustes del curso: grupo de radios «Paralelos» con tres opciones y una frase cada una; envía `groupMode` en el `PATCH` del curso.

Textos de las tres opciones (es): «No separar: todos los docentes ven a todos los estudiantes.» · «Visibles: cada docente trabaja con sus paralelos, pero puede ver los demás.» · «Separados: un docente asignado a un paralelo ve y califica solo a sus estudiantes.»

- [ ] **Step 1: Pruebas que fallan**

```tsx
it('muestra el modo actual y guarda el elegido', async () => { /* PATCH con groupMode 'SEPARATE' */ });
it('cada opción lleva su explicación y el grupo no tiene fallos de accesibilidad', async () => { … });
// lib/groups
it('las mutaciones invalidan paralelos y participantes', …)
it('traduce los errores conocidos y deja pasar el mensaje del servidor en los demás', …)
```

- [ ] **Step 2:** Run `cd frontend && pnpm test src/lib/groups "src/app/tenant/(app)/courses/[id]/settings-panel"` → FAIL.
- [ ] **Step 3: Implementar.**
- [ ] **Step 4:** Run `pnpm test && pnpm typecheck && pnpm lint && pnpm build` → PASS, con `/tenant/courses/[id]` dentro de su límite.
- [ ] **Step 5: Commit** `feat(paralelos): tipos y datos del frontend y modo de paralelos en los ajustes del curso`

---

### Task 11: Frontend: pantalla de paralelos del curso

**Files:**
- Create: `frontend/src/app/tenant/(app)/courses/[id]/groups/page.tsx`, `groups-view.tsx`, `group-dialog.tsx`, `group-members.tsx`, `add-members-dialog.tsx`, `lazy.tsx` y sus pruebas
- Modify: `frontend/src/app/tenant/(app)/courses/[id]/course-view.tsx` (entrada «Paralelos» en el menú «Gestionar», como enlace a la subruta)
- Modify: `frontend/messages/es.json`, `en.json` (`groups`)

**Interfaces:**
- Consumes: `lib/groups` (Tarea 10); `tenant/courses/{id}/participants` para buscar personas matriculadas.
- Produces: ruta `/courses/{id}/groups`. Quien no tiene `canViewEnrolments` recibe `notFound()`. Con `canManageGroups` aparecen crear, editar, borrar, añadir y quitar; sin él, la pantalla es de solo lectura.
- Contenido: migas del curso; tabla apilable (`Table stack`) con nombre, identificador, estudiantes y docentes; al elegir un paralelo, sus miembros en dos listas (docentes y estudiantes) con el origen («por matrícula» para `ENROL`, que no se puede quitar); «Añadir personas» con búsqueda entre los matriculados y selección múltiple, que muestra el resultado por persona (`MOVED`, `PROTECTED`…); borrar con confirmación que dice el número de miembros y que **los eventos dirigidos a ese paralelo pasarán a verlos todo el curso**.
- Aviso fijo cuando el curso está en `SEPARATE` y hay docentes sin paralelo: «Docentes sin paralelo asignado ven todos los paralelos», con sus nombres.

- [ ] **Step 1: Pruebas que fallan**

```tsx
it('lista los paralelos con sus contadores y sin fallos de accesibilidad', …)
it('sin permiso de gestión no muestra crear, editar ni borrar', …)
it('crear un paralelo con nombre repetido muestra el error junto al campo', …)
it('añadir varias personas muestra el resultado de cada una', …)        // una MOVED, una PROTECTED
it('una pertenencia por matrícula no ofrece «Quitar» y dice de dónde viene', …)
it('borrar pide confirmación con el número de miembros y el aviso de los eventos', …)
it('en modo separado avisa de los docentes sin paralelo', …)
it('el menú «Gestionar» enlaza a la pantalla de paralelos', …)          // en course-view.test.tsx
```

- [ ] **Step 2:** Run `pnpm test "src/app/tenant/(app)/courses/[id]/groups" "src/app/tenant/(app)/courses/[id]/course-view"` → FAIL.
- [ ] **Step 3: Implementar.** Los diálogos, con `React.lazy` montados tras el clic.
- [ ] **Step 4:** Run `pnpm test && pnpm typecheck && pnpm lint && pnpm build` → PASS; anotar el peso de `/tenant/courses/[id]` y de la ruta nueva.
- [ ] **Step 5: Commit** `feat(paralelos): pantalla de paralelos del curso`

---

### Task 12: Frontend: paralelo en participantes, matrícula y métodos

**Files:**
- Modify: `participants-panel.tsx`, `enrol-dialog.tsx`, `edit-enrollment-dialog.tsx`, `method-dialog.tsx`, `methods-panel.tsx`, `import-dialog.tsx` (todos en `frontend/src/app/tenant/(app)/courses/[id]/`) y sus pruebas
- Modify: `frontend/messages/es.json`, `en.json` (`enrol`)

**Interfaces:**
- Consumes: `useGroups` (Tarea 10); parámetros `group` y campos `groupId`/`clearGroup` del backend (Tareas 4, 5 y 9).
- Produces: en un curso **con** paralelos: columna «Paralelo» y filtro (todos, cada paralelo, «Sin paralelo») en participantes; selector de paralelo al matricular y al editar una matrícula (desactivado, con su motivo, si la pertenencia es por matrícula); «Paralelo de destino» en el diálogo de método para cohorte y auto-matrícula, y su nombre en la lista de métodos; columna «Paralelo» en la vista previa de la importación. En un curso **sin** paralelos no aparece ninguno de esos controles.

- [ ] **Step 1: Pruebas que fallan**

```tsx
it('sin paralelos, la lista de participantes no muestra columna ni filtro', …)        // regresión
it('con paralelos, muestra el de cada persona y filtra por uno o por «Sin paralelo»', …) // la petición lleva group=<id> o group=none
it('matricular envía el paralelo elegido', …)
it('editar una matrícula mueve o quita el paralelo', …)                               // groupId o clearGroup
it('el paralelo puesto por un método no se puede cambiar y lo explica', …)
it('el diálogo de método ofrece paralelo de destino solo en cohorte y auto-matrícula', …)
it('la vista previa de la importación muestra el paralelo de cada fila', …)
```

- [ ] **Step 2:** Run las pruebas de esos seis componentes → FAIL.
- [ ] **Step 3: Implementar.** `useGroups` se pide una vez en el panel y se pasa a los diálogos.
- [ ] **Step 4:** Run `pnpm test && pnpm typecheck && pnpm lint && pnpm build` → PASS. Si `/tenant/courses/[id]` pasa de 321 KB, se aligera (el filtro y la columna no deben traer componentes nuevos) y se anota; el límite no se sube.
- [ ] **Step 5: Commit** `feat(paralelos): paralelo en participantes, matrícula, métodos e importación`

---

### Task 13: Frontend: filtros de entregas y de participación, audiencia del evento y paralelo del estudiante

**Files:**
- Modify: `courses/[id]/assignments/[itemId]/submissions-panel.tsx`, `frontend/src/lib/assignment/api.ts`, `hooks.ts`
- Modify: `courses/[id]/community/activities/[itemId]/participation/participation-view.tsx`, `frontend/src/lib/community/api.ts`, `participation.ts`
- Modify: `courses/[id]/calendar/event-dialog.tsx`, `event-form.ts`, `frontend/src/lib/calendar/types.ts`
- Modify: `courses/[id]/page.tsx`, `course-rail.tsx`
- Modify: mensajes (`assignment`, `community`, `calendar`, `courses`) y las pruebas de cada componente

**Interfaces:**
- Consumes: `useGroups`, `useMyGroups`; parámetro `group` de entregas y participación (Tareas 6 y 7); `audience.groupId` y `EventView.group` (Tarea 8).
- Produces: selector «Paralelo» en el panel de entregas y en la vista de participación (y en su enlace de descarga del CSV), visible solo si el curso tiene paralelos; en el diálogo de evento de un curso con paralelos, tercera opción de audiencia «Un paralelo» con su selector, excluyente con la cohorte; el paralelo del estudiante junto a sus roles en la cabecera lateral del curso; `EVENT_GROUP_INVALID` en los errores conocidos del calendario.

- [ ] **Step 1: Pruebas que fallan**

```tsx
it('el panel de entregas filtra por paralelo y lo manda en la petición', …)
it('la vista de participación filtra por paralelo y el CSV lleva el mismo filtro', …)
it('sin paralelos no aparece ningún selector', …)                                       // en los dos
it('el diálogo de evento ofrece «Un paralelo» y envía audience.groupId', …)
it('elegir un paralelo deselecciona la cohorte', …)
it('un evento con paralelo abre el diálogo con esa audiencia', …)
it('el estudiante ve su paralelo en la cabecera del curso', …)
```

- [ ] **Step 2:** Run las pruebas de esos componentes → FAIL.
- [ ] **Step 3: Implementar.**
- [ ] **Step 4:** Run `pnpm test && pnpm typecheck && pnpm lint && pnpm build` → PASS.
- [ ] **Step 5: Commit** `feat(paralelos): filtros por paralelo, audiencia de eventos y paralelo del estudiante`

---

### Task 14: Pruebas de extremo a extremo, móvil y accesibilidad

**Files:**
- Create: `frontend/e2e/groups.spec.ts`
- Modify: `frontend/e2e/support/course-fixtures.ts` (paralelos, asistente), `frontend/e2e/mobile-reflow.spec.ts` (`rutas` y `rutasProfesor`)

**Interfaces:**
- Consumes: todo lo anterior. Necesita el backend de la rama en `:8080` contra una base desechable (nunca la de desarrollo del usuario).
- Produces: `CourseFixture` gana `groupAId`, `groupBId`, `assistantUsername`; la ruta `ficha: Paralelos` (`/courses/{id}/groups`) entra en `rutas` y en `rutasProfesor`.

- [ ] **Step 1: Escenarios** (`groups.spec.ts`, proyecto `chromium`)

```ts
test('un administrador crea dos paralelos, reparte a los estudiantes y separa el curso', …)
test('el «Profesor sin edición» del paralelo A ve y califica solo a los suyos y no puede editar el contenido', …)
  // lista de entregas sin b1; la URL directa de la entrega de b1 muestra «no encontrado»; no hay botón «Editar contenido»
test('una cohorte conectada con paralelo de destino deja a sus miembros en ese paralelo', …)
test('un evento para el paralelo A no aparece en el calendario del estudiante del B', …)
```

Cada escenario termina con `expectAccessible(page)`.

- [ ] **Step 2:** Run `cd frontend && pnpm exec playwright test groups` → FAIL hasta completar los ayudantes; después PASS.
- [ ] **Step 3:** Run `pnpm e2e` (todos los proyectos) → PASS, sin omitidas nuevas. Comprobar que `:3000` queda libre.
- [ ] **Step 4: Commit** `test(paralelos): recorridos de extremo a extremo, 320 px y axe`

---

### Task 15: Runbook, changelog y memoria

**Files:**
- Modify: `docs/deploy.md` (sección nueva al final, con el patrón de las secciones de módulo), `CHANGELOG.md`
- Modify: `memory/context/estado-actual.md`, `memory/tasks/backlog.md`, `memory/knowledge/aprendizajes.md`, `memory/knowledge/matricula-moodle-vs-plataforma.md`

- [ ] **Step 1: `docs/deploy.md`.** Sección «Paralelos y permiso de calificar»: las tres migraciones y que son aditivas; los permisos que se conceden por arquetipo a las instituciones existentes; **cambios de comportamiento que el operador debe avisar**: «Profesor sin edición» pasa a poder calificar y deja de poder entregar tareas; ningún curso cambia hasta que alguien le cree paralelos y elija un modo; comprobaciones tras desplegar (crear un paralelo en la institución de pruebas, poner el curso en «Separados» y entrar como docente asignado); vuelta atrás (`rollback.sh`: las migraciones son aditivas; al volver, los paralelos quedan en la base sin efecto).
- [ ] **Step 2: `CHANGELOG.md`**, bajo «Sin publicar»: una línea de backend y una de frontend.
- [ ] **Step 3: Memoria** (vault de Obsidian: propiedades del encabezado y `[[enlaces]]` intactos): en `matricula-moodle-vs-plataforma.md`, «Grupos/agrupamientos y matrícula a grupo» pasa a ✅ para grupos y deja agrupamientos en ⏳; `estado-actual.md` y `backlog.md` con la entrega 2 hecha y lo que haya ido al backlog; `aprendizajes.md` con lo aprendido.
- [ ] **Step 4:** Run `cd backend && ./mvnw -B test` y `cd frontend && pnpm test && pnpm typecheck && pnpm lint && pnpm build` → PASS (suites completas).
- [ ] **Step 5: Commit** `docs(paralelos): runbook, changelog y memoria`

---

## Orden y dependencias

- 1 es independiente (permiso de calificar).
- 2 → 3 → 4 → 5 (matrícula). 9 necesita la 3.
- 6 necesita la 1 y la 5. 7 y 8 necesitan la 5.
- 10 necesita 2, 3 y 5. 11 y 12 necesitan la 10 (la 12, además, 4 y 9). 13 necesita 6, 7, 8 y 10.
- 14 necesita todo lo anterior. 15 cierra.

Orden de ejecución: 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15.
