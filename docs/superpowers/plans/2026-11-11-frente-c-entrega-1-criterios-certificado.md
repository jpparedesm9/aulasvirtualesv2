# Frente C, entrega 1: criterios y estado del certificado — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Que cada curso pueda configurar sus certificados (participación y aprobación) y que el servidor calcule, para cada participante, si cumple los criterios, mostrando «lo que te falta» al participante y la lista con visto bueno a los instructores. Sin emisión todavía (entrega 2).

**Architecture:** Un módulo nuevo `certificate` que no conoce las tablas de nadie: lee por cuatro puertas públicas nuevas (`material.CourseCompletion`, `assignment.CourseGrades`, `calendar.LiveAttendance`, `enrollment.Enrollments.studentIdsAnyState`) y guarda solo su configuración por curso y los vistos buenos. La decisión vive en una clase pura (`CertificateRules`) probada sin base de datos; `CertificateEvaluator` reúne las entradas en lote y la aplica. Datos nuevos en la migración V51: horas del curso, cédula del usuario, marca «obligatorio» de los ítems, sesión celebrada y entrada ligada al evento.

**Tech Stack:** Spring Boot 4, Java 21, Spring Modulith, PostgreSQL 17 con RLS forzada, Flyway, JdbcClient; Next.js 16, TanStack Query, next-intl, Vitest + vitest-axe, Playwright.

**Spec:** `docs/superpowers/specs/2026-11-11-frente-c-certificados-diseno.md` (aprobada 2026-11-11). Esta entrega cubre §4 (criterios y elegibilidad, sin la emisión automática), §8.1 (recuadro del curso), §8.2 (configuración, lista, filtros, visto bueno, exportación CSV), §8.4 (permisos), §9 (datos nuevos) y §10 (periodo cerrado). Queda para la entrega 2: plantillas (§5), emisión y regla de §4.6 (§6), verificación (§7), «Mis certificados» y avisos, lista de la institución (§8.3) y respaldo de certificados emitidos (§11).

## Global Constraints

- Migración nueva **V51**, primera línea `-- compat: additive`; toda tabla nueva con `tenant_id uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE`, `ENABLE` + `FORCE ROW LEVEL SECURITY` y política `tenant_isolation` (`USING`/`WITH CHECK tenant_id = app_current_tenant()`); añadirla a `RlsInvariantTest.EXPECTED` y a un `BackupContributor` (o a la lista `excluded` de `BackupFlowTest` con comentario).
- Módulos: lo público va en el paquete raíz del módulo; nada de `internal` entre módulos; `ModularityTest` en verde. `certificate` depende de los demás; ningún módulo depende de `certificate`.
- Eventos entre módulos: `ApplicationEventPublisher` + `@EventListener` síncrono (convención del repo; no hay `event_publication`).
- Permisos: dos capacidades nuevas, `certificate:issue` (componente `certificate`, riesgo 2; MANAGER, EDITING_TEACHER, TEACHER) y `certificate:manage` (riesgo 3; MANAGER), en `Capabilities`, `Capabilities.ALL`, `DefaultRoles` y concedidas a las instituciones existentes en V51 con el bloque `DO $$` de V46/V49. Configurar el certificado de un curso exige `course:update` en el nodo del curso.
- Orden de comprobaciones en escrituras de curso: permiso (403) antes que `requireWritable()` (409 `COURSE_READ_ONLY`). La configuración del certificado respeta el periodo cerrado; el visto bueno **no** (spec §10).
- Docente restringido a paralelos (modo `SEPARATE`): solo ve y da visto bueno a quienes `CourseGroups.visiblePeople` le devuelve.
- Textos: español en la interfaz, paridad exacta `messages/{es,en}.json` y `messages{,_en}.properties` (`MessageBundlesTest`). Errores nuevos en `ErrorCode` con sus dos mensajes.
- Frontend: 320 px sin desplazamiento horizontal y axe sin violaciones (frente A); presupuesto de `frontend/scripts/check-bundle.mjs`. `/tenant/courses/[id]` está a ~0,65 KB de su techo (320,84 de 321): lo nuevo de esa ruta se carga con `React.lazy` y no se monta al cargar salvo el recuadro del estudiante; si aun así se pasa, se sube el límite a 322 **con un comentario** en el script (precedente: `/tenant/admin/site`).
- Pruebas del backend con `./mvnw -B clean test` (los `target/classes` viejos conservan migraciones renumeradas). Nunca `git stash`. Commits en la rama de trabajo.
- Nada de esta entrega se despliega solo: sale junto con la entrega 2.

## Review Focus

1. **Docente restringido** pide la lista o da visto bueno por id a un estudiante de otro paralelo → no aparece en la lista y el visto bueno responde 404 para ese id sin tocar los demás (Tarea 7).
2. **Tarea obligatoria sin fecha y sin entrega** → el participante queda «en curso» para siempre, no con 0; **con fecha de corte vencida** → cuenta 0; **entregada sin calificar** → «pendiente de calificación» (Tarea 4).
3. **Sesión dirigida al paralelo B** → no cuenta en el denominador de un estudiante del A; una sesión que nunca se inició no cuenta para nadie (Tarea 5).
4. **Ítem programado que aún no se publica** → no es obligatorio hasta su hora; al llegarla, el total sube sin que nada lo avise (Tarea 3 y Tarea 6).
5. **Matrícula vencida o suspendida** → el participante sigue en la lista con su estado; una matrícula borrada lo saca (Tarea 7).

---

## File Structure

**Backend** (`backend/src/main/java/cloud/aulasvirtuales/lms/…`, abreviado `L/`; tests en `backend/src/test/java/cloud/aulasvirtuales/lms/…`, abreviado `T/`):

| Archivo | Responsabilidad |
|---|---|
| `resources/db/migration/V51__certificate_criteria.sql` | Todo el esquema de la entrega y las dos capacidades |
| `L/access/Capabilities.java`, `L/access/internal/DefaultRoles.java` | `CERTIFICATE_ISSUE`, `CERTIFICATE_MANAGE` |
| `L/shared/error/ErrorCode.java` + `messages{,_en}.properties` | Errores nuevos |
| `L/catalog/…` | `hours` en curso (`Course`, `CourseView`, `CourseDto`, `PatchCourse`, `updateCourse`) |
| `L/identity/…`, `L/userimport/internal/…` | `nationalId` en usuario, edición y columna CSV |
| `L/material/CourseCompletion.java` + `L/material/internal/CourseCompletionQueries.java` | Ítems obligatorios vivos y completados |
| `L/assignment/CourseGrades.java` + `L/assignment/internal/CourseGradeQueries.java` | Nota de un conjunto de tareas |
| `L/calendar/LiveAttendance.java` + `L/calendar/internal/LiveAttendanceQueries.java` | Sesiones celebradas y asistidas |
| `L/enrollment/Enrollments.java` (+ impl.) | `studentIdsAnyState` |
| `L/certificate/package-info.java` | Módulo «Certificados» |
| `L/certificate/internal/CertificateConfigStore.java` | `course_certificate` |
| `L/certificate/internal/EndorsementStore.java` | `certificate_endorsement` |
| `L/certificate/internal/CertificateRules.java` | Decisión pura por participante |
| `L/certificate/internal/CertificateEvaluator.java` | Reúne entradas en lote y aplica las reglas |
| `L/certificate/internal/CertificateService.java` | Casos de uso con permisos |
| `L/certificate/internal/web/CertificateController.java` | API |
| `L/certificate/internal/CertificateBackupContributor.java` | Respaldo de configuración y vistos buenos |

**Frontend** (`frontend/src/…`):

| Archivo | Responsabilidad |
|---|---|
| `lib/certificates/{api,hooks,types,errors}.ts` | Cliente y claves de consulta |
| `app/tenant/(app)/courses/[id]/certificates/{page,lazy,certificates-view,settings-form,participants-table}.tsx` | Subruta de gestión |
| `app/tenant/(app)/courses/[id]/certificate-card.tsx` | Recuadro «Tu certificado» (cargado con `React.lazy`) |
| `app/tenant/(app)/courses/[id]/course-view.tsx`, `course-rail.tsx` | Entrada «Certificados» en «Gestionar» y montaje del recuadro |
| `app/tenant/(app)/courses/[id]/content/item-row.tsx`, `lib/material/hooks.ts` | Marca «Obligatorio para el certificado» |
| `app/tenant/(app)/courses/[id]/settings-panel.tsx` | Campo «Horas» |
| `app/tenant/(app)/admin/users/[id]/user-detail.tsx` | Campo «Cédula o documento» |
| `lib/user-import/template.ts` | Columna `cedula` en la plantilla |
| `e2e/certificates.spec.ts`, `e2e/mobile-reflow.spec.ts` | E2E y 320 px |

---

### Task 1: Esquema V51, capacidades y errores

**Files:**
- Create: `backend/src/main/resources/db/migration/V51__certificate_criteria.sql`
- Modify: `L/access/Capabilities.java`, `L/access/internal/DefaultRoles.java`, `L/shared/error/ErrorCode.java`, `backend/src/main/resources/messages.properties`, `messages_en.properties`, `T/RlsInvariantTest.java`
- Test: `T/certificate/internal/CertificateSchemaTest.java`

**Interfaces:**
- Produces: tablas y columnas de abajo; `Capabilities.CERTIFICATE_ISSUE = "certificate:issue"`, `Capabilities.CERTIFICATE_MANAGE = "certificate:manage"`; `ErrorCode.CERTIFICATE_NO_GRADED_ITEMS` (422, `error.certificate.no-graded-items`), `ErrorCode.CERTIFICATE_INVALID_CONFIG` (422, `error.certificate.invalid-config`).

V51 contiene exactamente:
- `ALTER TABLE course_item ADD COLUMN required_for_certificate boolean NOT NULL DEFAULT true;`
- `ALTER TABLE course ADD COLUMN hours numeric(6,1) CHECK (hours IS NULL OR (hours > 0 AND hours <= 9999));`
- `ALTER TABLE app_user ADD COLUMN national_id text CHECK (national_id IS NULL OR char_length(national_id) BETWEEN 1 AND 30);`
- `ALTER TABLE event ADD COLUMN meeting_held_at timestamptz;` (primera vez que la reunión del evento se inició; nunca se borra)
- `ALTER TABLE event_meeting_join ADD COLUMN event_id uuid REFERENCES event(id) ON DELETE CASCADE;` + `CREATE INDEX event_meeting_join_event_idx ON event_meeting_join(event_id, user_id);`
- `course_certificate (tenant_id, course_id uuid PRIMARY KEY REFERENCES course(id) ON DELETE CASCADE, participation_enabled boolean NOT NULL DEFAULT false, approval_enabled boolean NOT NULL DEFAULT false, min_attendance_percent int CHECK (… BETWEEN 1 AND 100), min_grade_percent int NOT NULL DEFAULT 70 CHECK (… BETWEEN 1 AND 100), require_endorsement boolean NOT NULL DEFAULT false, updated_by uuid REFERENCES app_user(id) ON DELETE SET NULL, updated_at timestamptz NOT NULL DEFAULT now())`, RLS.
- `certificate_endorsement (tenant_id, course_id uuid NOT NULL REFERENCES course(id) ON DELETE CASCADE, user_id uuid NOT NULL REFERENCES app_user(id) ON DELETE CASCADE, endorsed_by uuid REFERENCES app_user(id) ON DELETE SET NULL, endorsed_at timestamptz NOT NULL DEFAULT now(), PRIMARY KEY (course_id, user_id))`, RLS.
- `INSERT INTO capability` de las dos capacidades y el bloque `DO $$` de V49 concediendo `certificate:issue` a `archetype IN ('MANAGER','EDITING_TEACHER','TEACHER')` y `certificate:manage` a `'MANAGER'`.

- [ ] **Step 1: Write the failing test** `CertificateSchemaTest extends AbstractIntegrationTest`:
  - `theNewTablesHaveForcedRls()` — `pg_class.relforcerowsecurity` es `true` para `course_certificate` y `certificate_endorsement`.
  - `existingTenantsGetTheCapabilitiesByArchetype()` — en una institución provisionada antes (fixtures), `admin` tiene ambas; `teacher` y `assistant` tienen `certificate:issue` y no `certificate:manage`; `student` ninguna.
  - `itemsAreRequiredByDefault()` — un ítem creado por la API tiene `required_for_certificate = true`.
- [ ] **Step 2: Run** `cd backend && ./mvnw -B -q test -Dtest=CertificateSchemaTest` — Expected: FAIL (tablas inexistentes).
- [ ] **Step 3: Implement** V51, las constantes en `Capabilities` (y en `ALL`), `DefaultRoles` (teacher y assistant reciben `CERTIFICATE_ISSUE`), los dos `ErrorCode` con sus mensajes es/en («Activa al menos una tarea obligatoria para usar el certificado de aprobación.» / «Mark at least one assignment as required to use the approval certificate.»; «La configuración del certificado no es válida.» / «The certificate settings are not valid.»), y las dos tablas en `RlsInvariantTest.EXPECTED`.
- [ ] **Step 4: Run** `./mvnw -B -q test -Dtest='CertificateSchemaTest,RlsInvariantTest,MigrationHeaderTest,MessageBundlesTest'` — Expected: PASS. (`BackupFlowTest` fallará hasta la Tarea 6: las dos tablas aún no tienen contribuidor; es lo esperado, y la Tarea 6 lo cierra.)
- [ ] **Step 5: Commit** `feat(certificados): V51 con criterios, capacidades y errores`

### Task 2: Horas del curso y cédula del usuario

**Files:**
- Modify: `L/catalog/CourseView.java`, `L/catalog/internal/domain/Course.java`, `L/catalog/internal/CatalogService.java` (`view`, `updateCourse`, `moveCourse`), `L/catalog/internal/web/CatalogController.java` (`PatchCourse`, `CourseDto`); `L/identity/UserAccount.java`, `L/identity/UserAccounts.java`, `L/identity/NewUserWithoutPassword.java`, `L/identity/internal/domain/AppUser.java`, `L/identity/internal/UserAccountService.java`, `L/identity/internal/web/TenantUserController.java` (`PatchUser`); `L/userimport/internal/{UserCsv,UserImportService,RowValidator,UserImportJobs}.java`; todos los `new CourseView(`, `new UserAccount(` y `new NewUserWithoutPassword(` (buscarlos con grep).
- Test: `T/catalog/internal/CourseHoursFlowTest.java`, `T/identity/internal/NationalIdFlowTest.java`, `T/userimport/internal/UserCsvTest.java` (ampliar)

**Interfaces:**
- Produces: `CourseView.hours()` (`BigDecimal`, nulo si no hay; último componente del record); `PatchCourse(… , BigDecimal hours, Boolean clearHours)`; `CourseDto.hours`; `UserAccount.nationalId()` (`String`, último componente); `UserAccounts.update(UUID id, String displayName, String locale, String timezone, UserAccount.UserStatusView status, String nationalId)` (nulo = sin cambio, en blanco = borrar); `NewUserWithoutPassword(String username, String email, String displayName, String locale, String nationalId)`; `UserCsv.ParsedRow.nationalId()`.

- [ ] **Step 1: Write the failing tests:**
  - `CourseHoursFlowTest.patchSetsAndClearsHours()` — `PATCH /api/tenant/courses/{id} {"hours":40}` → `$.hours == 40.0`; `{"hours":7.5}` → `7.5`; `{"clearHours":true}` → `$.hours` nulo; `{"hours":0}` → 400.
  - `CourseHoursFlowTest.closedPeriodBlocksHours()` — curso de un periodo cerrado: `{"hours":10}` → 409 `COURSE_READ_ONLY`.
  - `NationalIdFlowTest.managerSetsAndClearsNationalId()` — `PATCH /api/tenant/users/{id} {"nationalId":"1712345678"}` → `$.nationalId == "1712345678"`; `{"nationalId":""}` → nulo; 31 caracteres → 400.
  - `NationalIdFlowTest.userWithoutUsersManageCannotSetIt()` → 403.
  - `UserCsvTest.readsTheNationalIdColumn()` — cabeceras `correo;cedula` y `email,document` y `email,national_id` dan `nationalId == "0912345678"`; sin la columna, `null`.
  - `UserImportFlowTest` (existente): añadir `aNewAccountGetsItsNationalId()` y `anExistingAccountKeepsItsNationalId()` (la carga no toca datos de cuentas existentes, como ya hace con el nombre).
- [ ] **Step 2: Run** `./mvnw -B -q test -Dtest='CourseHoursFlowTest,NationalIdFlowTest,UserCsvTest,UserImportFlowTest'` — Expected: FAIL.
- [ ] **Step 3: Implement.** `hours` sigue la semántica de los demás campos de `updateCourse` (nulo = sin cambio; `clearHours` borra; validación `@DecimalMin(value="0.5")` `@DecimalMax("9999")` y múltiplo de 0,5 en el controlador → 400). `nationalId` se recorta; vacío borra; `@Size(max=30)`. CSV: columna `NATIONAL_ID` con alias `cedula`, `documento`, `document`, `national_id`; se guarda en el `payload` con la clave `nationalId`; valor de más de 30 caracteres → problema `national-id-invalid` (claves `import.problem.national-id-invalid` es/en: «La cédula o documento tiene más de 30 caracteres.» / «The ID number is longer than 30 characters.»); solo se aplica al crear la cuenta.
- [ ] **Step 4: Run** lo mismo — Expected: PASS; y `./mvnw -B -q test -Dtest='Catalog*,*UserAccount*,UserImport*,MessageBundlesTest'` — Expected: PASS.
- [ ] **Step 5: Commit** `feat(curso,usuarios): horas del curso y cédula o documento`

### Task 3: Marca «obligatorio» y puerta `CourseCompletion`

**Files:**
- Create: `L/material/CourseCompletion.java`, `L/material/internal/CourseCompletionQueries.java`
- Modify: `L/material/internal/domain/CourseItem.java`, `L/material/internal/MaterialService.java`, `L/material/internal/web/MaterialController.java`, `MaterialRequests.java`, `MaterialViews.java` (`ItemView`)
- Test: `T/material/internal/RequiredForCertificateFlowTest.java`, `T/material/internal/CourseCompletionTest.java`

**Interfaces:**
- Produces:
```java
package cloud.aulasvirtuales.lms.material;
public interface CourseCompletion {
    record RequiredItem(UUID itemId, UUID sectionId, ItemKind kind, String title, int sectionPosition, int position) { }
    /** Ítems vivos en {@code at} (sección e ítem vivos), que no son PAGE y están marcados obligatorios, en el orden del curso. Sin sesión: bajo el TenantContext. */
    List<RequiredItem> requiredLiveItems(UUID courseId, Instant at);
    /** Para cada usuario, los ítems del curso que tiene completados (vacío si ninguno). */
    Map<UUID, Set<UUID>> completedItems(UUID courseId, Collection<UUID> userIds);
}
```
- Produces: `PUT /api/tenant/items/{itemId}/required-for-certificate` con `{"required": boolean}` → `ItemView`; `ItemView.requiredForCertificate` (boolean).

- [ ] **Step 1: Write the failing tests:**
  - `RequiredForCertificateFlowTest.editorTogglesTheFlag()` — `PUT … {"required":false}` → 200 y `$.requiredForCertificate == false`; el listado del material lo refleja.
  - `RequiredForCertificateFlowTest.studentCannotToggle()` → 403; `closedPeriodBlocksTheToggle()` → 409 `COURSE_READ_ONLY`; `pageItemsAreRejected()` → 422 `VALIDATION_FAILED` (una página nunca cuenta).
  - `CourseCompletionTest.onlyLiveRequiredNonPageItemsCount()` — curso con: vídeo publicado (cuenta), página publicada (no), enlace en borrador (no), tarea publicada marcada no obligatoria (no), archivo programado para dentro de 1 h (no a `now`, **sí** a `now + 2h`), ítem publicado en sección en borrador (no). Comprueba los ids y el orden por (`sectionPosition`, `position`).
  - `CourseCompletionTest.completedItemsByUser()` — dos usuarios con completados distintos; un tercero sin nada aparece con conjunto vacío.
- [ ] **Step 2: Run** `./mvnw -B -q test -Dtest='RequiredForCertificateFlowTest,CourseCompletionTest'` — Expected: FAIL.
- [ ] **Step 3: Implement.** El toggle sigue el patrón de `setPublishWhenReady` (permiso de edición del curso, luego `requireWritable`). `CourseCompletionQueries` usa `Publication.live` (la misma regla que `ProgressService.liveItems`) y `ItemProgressStore.completedByUser`; no depende de `AuthenticatedPrincipal`.
- [ ] **Step 4: Run** lo mismo y `./mvnw -B -q test -Dtest='*Material*,*Progress*,ModularityTest'` — Expected: PASS.
- [ ] **Step 5: Commit** `feat(material): marca obligatorio para el certificado y CourseCompletion`

### Task 4: Puerta `CourseGrades`

**Files:**
- Create: `L/assignment/CourseGrades.java`, `L/assignment/internal/CourseGradeQueries.java`
- Test: `T/assignment/internal/CourseGradesTest.java`

**Interfaces:**
- Produces:
```java
package cloud.aulasvirtuales.lms.assignment;
public interface CourseGrades {
    /** earned y possible en puntos; ungraded = entregas sin calificar; awaitingSubmission = sin entrega y sin fecha de cierre vencida. */
    record Grade(BigDecimal earned, BigDecimal possible, int ungraded, int awaitingSubmission) {
        public boolean resolved() { return ungraded == 0 && awaitingSubmission == 0; }
        /** null si possible es 0. Porcentaje entero truncado, solo para mostrar. */
        public Integer percent();
        /** earned * 100 >= minPercent * possible, sin redondeo; false si possible es 0. */
        public boolean reaches(int minPercent);
    }
    /** Nota de cada usuario sobre esas tareas (ids de ítems ASSIGNMENT); un id que no es tarea se ignora. */
    Map<UUID, Grade> grades(Collection<UUID> assignmentItemIds, Collection<UUID> userIds, Instant now);
}
```
Regla por tarea y usuario (spec §4.3): calificada → suma `points` a earned y `max_points` a possible; entregada sin calificar → `ungraded++`; sin entrega y con fecha de cierre vencida (`cutoff_at` si existe, si no `due_at`, comparada con `now`) → suma 0 a earned y `max_points` a possible; sin entrega en otro caso → `awaitingSubmission++`.

- [ ] **Step 1: Write the failing test** `CourseGradesTest`:
  - `gradedAssignmentsAreWeightedByPoints()` — tareas de 10 y 30 puntos calificadas 10 y 15 → earned 25, possible 40, `percent()==62`, `reaches(62)` true, `reaches(63)` false, `resolved()` true.
  - `submittedButUngradedIsPending()` → `ungraded == 1`, `resolved()` false.
  - `missingAfterCutoffCountsZero()` — sin entrega, `cutoff_at` ayer → earned 0, possible = max, `resolved()` true.
  - `missingAfterDueWithoutCutoffCountsZero()` — sin `cutoff_at`, `due_at` ayer → igual que arriba.
  - `missingWithoutDatesWaits()` y `missingBeforeCutoffWaits()` (`due_at` ayer, `cutoff_at` mañana) → `awaitingSubmission == 1`.
  - `returnedSubmissionIsUngraded()` — calificada y luego devuelta (`DELETE …/grade`) → `ungraded == 1`.
  - `noAssignmentsMeansZeroPossible()` → `percent()` nulo y `reaches(1)` false.
- [ ] **Step 2: Run** `./mvnw -B -q test -Dtest=CourseGradesTest` — Expected: FAIL.
- [ ] **Step 3: Implement** con una consulta en lote (`assignment_activity` LEFT JOIN `assignment_submission` por `item_id` y `user_id = ANY(:users)`), agregando en Java con `BigDecimal`.
- [ ] **Step 4: Run** lo mismo y `-Dtest='*Assignment*,*Grading*,*Submission*,ModularityTest'` — Expected: PASS.
- [ ] **Step 5: Commit** `feat(tareas): CourseGrades para la nota del certificado`

### Task 5: Sesión celebrada, entrada por evento y `LiveAttendance`

**Files:**
- Create: `L/calendar/LiveAttendance.java`, `L/calendar/internal/LiveAttendanceQueries.java`
- Modify: `L/calendar/internal/EventStore.java` (`recordJoin`, `setLive`), `L/calendar/internal/MeetingService.java` (llamada a `recordJoin`), `L/calendar/internal/RecordingService.java` si hace falta
- Test: `T/calendar/internal/LiveAttendanceTest.java`

**Interfaces:**
- Produces:
```java
package cloud.aulasvirtuales.lms.calendar;
public interface LiveAttendance {
    record Attendance(int held, int attended) {
        /** Entero truncado; null si held es 0. */
        public Integer percent();
        /** Sin mínimo o sin sesiones celebradas: true. Si no, attended * 100 >= minPercent * held. */
        public boolean reaches(Integer minPercent);
    }
    /** Para cada usuario: sesiones del curso celebradas (meeting_held_at no nulo) cuya audiencia lo incluye, y de esas, en cuántas entró. Sin sesión: bajo el TenantContext. */
    Map<UUID, Attendance> attendance(UUID courseId, Collection<UUID> userIds);
}
```
- Modifies: `EventStore.recordJoin(UUID tenantId, UUID eventId, UUID meetingId, UUID userId)` guarda `event_id`; `EventStore.setLive(UUID meetingId, Instant since)` con `since` no nulo pone además `meeting_held_at = COALESCE(meeting_held_at, :since)`.

- [ ] **Step 1: Write the failing test** `LiveAttendanceTest`:
  - `onlyHeldSessionsCount()` — tres eventos del curso: uno con reunión iniciada (llamar a `RecordingService.onMeetingStarted` o `EventStore.setLive`), uno con reunión creada y nunca iniciada, uno sin reunión → `held == 1` para un estudiante del curso.
  - `joinIsTiedToTheEvent()` — el estudiante entra (`MeetingService.join`, con el cliente de RealtimeKit falso de las pruebas existentes), la reunión termina y `clearMeeting` deja `event.meeting_id` nulo → sigue `attended == 1`.
  - `audienceByGroupAndCohort()` — sesión dirigida al paralelo B: no cuenta para un estudiante del A (`held == 0`) y sí para uno del B; sesión dirigida a una cohorte: solo para sus miembros.
  - `heldAtIsKeptAfterEnd()` — tras `onMeetingEnded`, `meeting_held_at` sigue con la hora del primer inicio; un segundo inicio no la cambia.
  - `reachesRules()` (unitaria del record): `new Attendance(0,0).reaches(80)` true; `new Attendance(5,4).reaches(80)` true; `new Attendance(5,3).reaches(80)` false; `reaches(null)` true.
- [ ] **Step 2: Run** `./mvnw -B -q test -Dtest=LiveAttendanceTest` — Expected: FAIL.
- [ ] **Step 3: Implement.** `LiveAttendanceQueries` lee los eventos del curso con `meeting_held_at` no nulo y decide la audiencia con `EventAudience.includes` (mismo predicado que el calendario; `viewer(userId)` por usuario) y las entradas con `event_meeting_join.event_id`. Las entradas viejas sin `event_id` no cuentan (spec §4.2: desde el despliegue).
- [ ] **Step 4: Run** lo mismo y `-Dtest='*Meeting*,*Recording*,*Event*,*Calendar*,ModularityTest'` — Expected: PASS.
- [ ] **Step 5: Commit** `feat(calendario): sesión celebrada, entrada por evento y LiveAttendance`

### Task 6: Módulo `certificate`: configuración, reglas y estado propio

**Files:**
- Create: `L/certificate/package-info.java` (`@ApplicationModule(displayName = "Certificados")`), `L/certificate/internal/{CertificateConfigStore,EndorsementStore,CertificateRules,CertificateEvaluator,CertificateService,CertificateBackupContributor}.java`, `L/certificate/internal/web/CertificateController.java`
- Modify: `L/enrollment/Enrollments.java` y su implementación (`studentIdsAnyState`), `L/catalog/internal/CatalogService.java` (`accessOf` / record `CourseAccess`: `canIssueCertificates`)
- Test: `T/certificate/internal/CertificateRulesTest.java` (unitaria), `T/certificate/internal/CertificateSettingsFlowTest.java`, `T/certificate/internal/MyCertificateStatusFlowTest.java`; `T/backup/internal/BackupFlowTest.java` (pasa a verde)

**Interfaces:**
- Consumes: `CourseCompletion`, `CourseGrades`, `LiveAttendance` (Tareas 3–5), `Courses`, `Permissions`, `CourseGroups`.
- Produces:
```java
// L/enrollment/Enrollments.java
/** Estudiantes (roles de arquetipo STUDENT) con cualquier matrícula en el curso: vigente, vencida o suspendida. */
List<UUID> studentIdsAnyState(UUID courseId);

// L/certificate/internal
enum Outcome { NOT_ENABLED, IN_PROGRESS, AWAITING_GRADING, AWAITING_ENDORSEMENT, NOT_REACHED, QUALIFIED }
record CertificateConfig(UUID courseId, boolean participation, boolean approval, Integer minAttendancePercent,
                         int minGradePercent, boolean requireEndorsement) { static CertificateConfig disabled(UUID courseId); }
record Inputs(int requiredDone, int requiredTotal, LiveAttendance.Attendance attendance, CourseGrades.Grade grade, boolean endorsed) { }
final class CertificateRules {
    static Outcome participation(CertificateConfig c, Inputs in);
    static Outcome approval(CertificateConfig c, Inputs in);
}
record ParticipantStatus(UUID userId, int requiredDone, int requiredTotal, List<CourseCompletion.RequiredItem> pending,
                         LiveAttendance.Attendance attendance, CourseGrades.Grade grade, boolean endorsed,
                         Outcome participation, Outcome approval) { }
class CertificateEvaluator { Map<UUID, ParticipantStatus> evaluate(CertificateConfig c, Collection<UUID> userIds, Instant now); }
```
Reglas (spec §4.1–§4.3; `common = requiredDone == requiredTotal && attendance.reaches(minAttendancePercent)`):
- `participation`: no activo → `NOT_ENABLED`; `!common` → `IN_PROGRESS`; `requireEndorsement && !endorsed` → `AWAITING_ENDORSEMENT`; si no → `QUALIFIED`.
- `approval`: no activo → `NOT_ENABLED`; `!common` → `IN_PROGRESS`; `grade.ungraded() > 0` → `AWAITING_GRADING`; `grade.awaitingSubmission() > 0` o `grade.possible()` = 0 → `IN_PROGRESS`; `!grade.reaches(minGradePercent)` → `NOT_REACHED`; `requireEndorsement && !endorsed` → `AWAITING_ENDORSEMENT`; si no → `QUALIFIED`.
- Los dos tipos son independientes (spec §4.1): un participante puede estar `QUALIFIED` en ambos.
- `pending` lista los obligatorios no completados, como mucho 20, en el orden del curso.

API (base `/api/tenant/courses/{courseId}/certificate`):
- `GET` → `CertificateSettings { participation, approval, minAttendancePercent, minGradePercent, requireEndorsement, requiredItems: int, requiredAssignments: int, canConfigure: boolean }`. Exige `certificate:issue` o `course:update` en el nodo del curso (403 si no).
- `PUT` con `{participation, approval, minAttendancePercent (null o 1..100), minGradePercent (1..100), requireEndorsement}` → `CertificateSettings`. Exige `course:update`; luego `requireWritable()`; `approval = true` sin ninguna tarea obligatoria viva → 422 `CERTIFICATE_NO_GRADED_ITEMS`; valores fuera de rango → 422 `CERTIFICATE_INVALID_CONFIG`.
- `GET /me` → `MyCertificateStatus { enabled: boolean, participation: Outcome, approval: Outcome, requiredDone, requiredTotal, pending: [{itemId, title}], attendance: {held, attended, percent, minPercent}, grade: {percent, minPercent, ungraded, awaitingSubmission} | null, requireEndorsement, endorsed }`. Solo para un estudiante del curso (`studentIdsAnyState` lo contiene); para cualquier otro → 404. Con ambos tipos apagados → `{enabled:false}` y el resto omitido.
- `CourseAccess.canIssueCertificates` = `certificate:issue` en el nodo del curso.

- [ ] **Step 1: Write the failing tests:**
  - `CertificateRulesTest` (sin Spring), tabla de casos: participación sin activar; obligatorios incompletos; asistencia bajo el mínimo; sin sesiones celebradas con mínimo 80 (cumple); visto bueno requerido sin dar / dado; aprobación con una tarea sin calificar (`AWAITING_GRADING`), sin entregar (`IN_PROGRESS`), con `possible` 0 (`IN_PROGRESS`), 69,99 % con mínimo 70 (`NOT_REACHED`), 70 % exacto (`QUALIFIED`); ambos activos y aprobando → ambos `QUALIFIED`; `requiredTotal == 0` → común cumplido.
  - `CertificateSettingsFlowTest`: `defaultsWhenNeverConfigured()` (ambos `false`, mínimo 70); `teacherConfigures()` (PUT 200 y GET lo devuelve); `assistantCanReadButNotConfigure()` (`GET` 200 con `canConfigure:false`, `PUT` 403); `studentGets403()`; `approvalNeedsARequiredAssignment()` (422 `CERTIFICATE_NO_GRADED_ITEMS`); `outOfRangeIs422()` (`minGradePercent: 0` y `101`); `closedPeriodBlocksSettings()` (409 `COURSE_READ_ONLY`).
  - `MyCertificateStatusFlowTest`: `studentSeesWhatIsMissing()` — dos obligatorios, completa uno → `requiredDone 1`, `pending` con el título del otro, `participation: IN_PROGRESS`; completa el otro → `QUALIFIED`. `scheduledItemJoinsTheTotalWhenLive()` — un ítem programado para dentro de 1 h no cuenta; con el reloj de prueba avanzado 2 h cuenta y el estado vuelve a `IN_PROGRESS`. `suspendedEnrolmentStillGetsItsStatus()` — matrícula suspendida → 200. `teacherGets404()`. `disabledCourse()` → `{enabled:false}`.
  - `BackupFlowTest` en verde: `course_certificate` y `certificate_endorsement` en `CertificateBackupContributor` (orden 70; `BackupTable.of("course_certificate", "t.course_id")`, `BackupTable.of("certificate_endorsement", "t.course_id, t.user_id")`). Un paquete anterior se restaura con las dos tablas vacías («not present in the backup», el aviso de siempre).
- [ ] **Step 2: Run** `./mvnw -B -q test -Dtest='CertificateRulesTest,CertificateSettingsFlowTest,MyCertificateStatusFlowTest,BackupFlowTest'` — Expected: FAIL.
- [ ] **Step 3: Implement.** `CertificateEvaluator` hace como mucho una llamada a cada puerta por evaluación (en lote para todos los `userIds`) y lee los vistos buenos del curso de una vez. El reloj es el `Clock`/`clock.now()` que ya usan los servicios (para poder avanzarlo en pruebas).
- [ ] **Step 4: Run** lo mismo y `-Dtest='ModularityTest,RlsInvariantTest,*Catalog*,*Enrollment*'` — Expected: PASS.
- [ ] **Step 5: Commit** `feat(certificados): configuración por curso, reglas y estado del participante`

### Task 7: Lista de participantes y visto bueno

**Files:**
- Modify: `L/certificate/internal/CertificateService.java`, `L/certificate/internal/web/CertificateController.java`, `L/certificate/internal/EndorsementStore.java`
- Test: `T/certificate/internal/CertificateParticipantsFlowTest.java`

**Interfaces:**
- Consumes: Tarea 6.
- Produces:
  - `GET /api/tenant/courses/{courseId}/certificate/participants?group=<uuid|none>&state=<all|qualified|awaiting-endorsement|awaiting-grading|in-progress|not-reached>` → `{ restricted: boolean, rows: [ParticipantRow] }` con `ParticipantRow { userId, displayName, username, groups: [{id,name}], enrolmentStatus: "ACTIVE"|"SUSPENDED"|"EXPIRED", requiredDone, requiredTotal, attendance: {held, attended, percent}, grade: {percent, ungraded, awaitingSubmission} | null, endorsed, endorsedBy: string|null, endorsedAt, participation: Outcome, approval: Outcome }`, ordenado por `displayName`. `state` filtra si **alguno** de los dos tipos activos está en ese estado.
  - `PUT /api/tenant/courses/{courseId}/certificate/endorsements` con `{ "userIds": [..] (1..500), "endorsed": boolean }` → `{ changed: int }`.
  - Ambos exigen `certificate:issue` en el nodo del curso; **no** exigen `requireWritable` (spec §10).

- [ ] **Step 1: Write the failing test** `CertificateParticipantsFlowTest`:
  - `listsStudentsWithTheirStatus()` — tres estudiantes en distintos estados; un docente y un «Profesor sin edición» matriculados **no** aparecen; las filas traen `requiredDone/Total` y los `Outcome` de la Tarea 6.
  - `suspendedAndExpiredStayInTheList()` — matrícula suspendida → `enrolmentStatus "SUSPENDED"`; con `ends_at` vencido → `"EXPIRED"`; matrícula borrada → no aparece.
  - `restrictedTeacherSeesOnlyHisGroup()` — curso `SEPARATE`, docente (rol TEACHER) asignado al paralelo A: `restricted: true` y solo filas del A; `PUT endorsements` con un id del A y otro del B → 404 `NOT_FOUND` y **ninguno** cambia.
  - `endorseAndRetractInBulk()` — `endorsed:true` para dos → `changed 2`, la lista muestra `endorsed`, `endorsedBy` y `AWAITING_ENDORSEMENT` pasa a `QUALIFIED`; repetir → `changed 0`; `endorsed:false` → vuelve.
  - `endorsingAllowedWhenPeriodClosed()` → 200 con el periodo cerrado.
  - `stateAndGroupFilters()` — `state=qualified` y `group=none` devuelven solo lo esperado.
  - `studentGets403()`; `moreThan500Ids()` → 400.
  - `threeHundredStudentsInOneRequest()` — 300 estudiantes con 10 obligatorios: responde en menos de 2 s (`assertTimeoutPreemptively`) y con un número de consultas acotado (no una por estudiante).
- [ ] **Step 2: Run** `./mvnw -B -q test -Dtest=CertificateParticipantsFlowTest` — Expected: FAIL.
- [ ] **Step 3: Implement.** La visibilidad sale de `CourseGroups.isRestricted` (una vez) y `CourseGroups.visiblePeople` sobre `studentIdsAnyState`; el estado de matrícula, de un método nuevo en `Enrollments`: `Map<UUID, String> studentEnrolmentStates(UUID courseId, Instant now)` (una entrada por estudiante con cualquier matrícula; valor `"ACTIVE"` si alguna está vigente, si no `"SUSPENDED"` si alguna está suspendida, si no `"EXPIRED"`); los paralelos, de `CourseGroups.groupsByUser`. Nombres: `UserAccounts` en lote.
- [ ] **Step 4: Run** lo mismo y `./mvnw -B clean test` — Expected: BUILD SUCCESS.
- [ ] **Step 5: Commit** `feat(certificados): lista de participantes y visto bueno en bloque`

### Task 8: Frontend: subruta «Certificados» del curso

**Files:**
- Create: `frontend/src/lib/certificates/{api.ts,hooks.ts,types.ts,errors.ts}` (+ `api.test.ts`, `hooks.test.tsx`), `frontend/src/app/tenant/(app)/courses/[id]/certificates/{page.tsx,lazy.tsx,certificates-view.tsx,settings-form.tsx,participants-table.tsx}` (+ `certificates-view.test.tsx`, `page.test.tsx`)
- Modify: `frontend/src/app/tenant/(app)/courses/[id]/course-view.tsx` (entrada en «Gestionar»), `frontend/src/lib/api/types.ts` (`CourseAccess.canIssueCertificates`), `frontend/messages/{es,en}.json` (namespace raíz `certificates`)

**Interfaces:**
- Consumes: API de las Tareas 6 y 7.
- Produces: `useCertificateSettings(courseId)`, `useSaveCertificateSettings(courseId)`, `useCertificateParticipants(courseId, {group, state})`, `useEndorse(courseId)` (invalida `['certificates', courseId]`), `useMyCertificate(courseId)`; claves bajo `['certificates', courseId]`.

Pantalla (spec §8.2; boceto 3 de las pantallas): página como la de paralelos (`requireSession`, `CourseAccess`; `notFound()` si `!canIssueCertificates && !canUpdate`; `CourseBreadcrumbs` con `certificates.title`; vista con `next/dynamic` y diálogos con `React.lazy`). Arriba, **Configuración** (solo editable si `canConfigure` y el curso no es de solo lectura; si no, se lee): casillas «Certificado de participación» y «Certificado de aprobación», «Nota mínima (%)», «Asistencia mínima a sesiones en vivo (%)» (vacío = sin mínimo), «Exigir visto bueno del instructor», y el resumen «N ítems obligatorios · M tareas obligatorias» con aviso si son 0. Debajo, la **lista**: filtros de paralelo (reutilizar `group-filter.tsx`) y estado, casillas por fila y «Seleccionar todos», acciones «Dar visto bueno» y «Quitar visto bueno» sobre la selección, «Exportar CSV» (generado en el navegador con BOM y `;`, columnas `nombre;usuario;paralelo;matricula;obligatorios;asistencia;nota;visto_bueno;participacion;aprobacion`), aviso `certificates.restricted` si `restricted`. Estados con insignia y texto (no solo color): `QUALIFIED` «Cumple», `AWAITING_ENDORSEMENT` «Falta visto bueno», `AWAITING_GRADING` «Pendiente de calificación», `IN_PROGRESS` «En curso», `NOT_REACHED` «No alcanzó la nota», `NOT_ENABLED` «—». Tabla apilada bajo 640 px (`expectStackedLabels`), sin desbordar a 320 px.

- [ ] **Step 1: Write the failing tests** (`vi.spyOn(globalThis,'fetch')` con `mockApi`, como `groups-view.test.tsx`):
  - `certificates-view.test.tsx`: `muestra la configuración y guarda` (PUT con el cuerpo exacto); `sin canConfigure la configuración es de solo lectura`; `filtra por estado y paralelo` (la URL lleva `state=` y `group=`); `da visto bueno a los seleccionados` (PUT `endorsements` con los ids y `endorsed:true`, y refresca); `exporta CSV con BOM y punto y coma`; `docente restringido ve el aviso`; `aviso cuando no hay tareas obligatorias y se activa aprobación`; `sin violaciones de axe` y `etiquetas apiladas`.
  - `page.test.tsx`: `notFound sin permisos`.
  - `course-view.test.tsx` (existente): `«Gestionar» muestra Certificados con canIssueCertificates`.
- [ ] **Step 2: Run** `cd frontend && pnpm vitest run src/app/tenant/\(app\)/courses/\[id\]/certificates src/lib/certificates` — Expected: FAIL.
- [ ] **Step 3: Implement** según la descripción de arriba; errores con `lib/certificates/errors.ts` (`CERTIFICATE_NO_GRADED_ITEMS`, `CERTIFICATE_INVALID_CONFIG`, `COURSE_READ_ONLY`).
- [ ] **Step 4: Run** lo mismo, `pnpm typecheck`, `pnpm lint` y `pnpm build` — Expected: PASS y presupuesto en verde (ver Global Constraints sobre `/tenant/courses/[id]`).
- [ ] **Step 5: Commit** `feat(certificados): pantalla de certificados del curso con visto bueno`

### Task 9: Frontend: recuadro del estudiante, marca de ítem, horas y cédula

**Files:**
- Create: `frontend/src/app/tenant/(app)/courses/[id]/certificate-card.tsx` (+ `certificate-card.test.tsx`)
- Modify: `course-rail.tsx` (monta `certificate-card` con `React.lazy` solo si `member`), `content/item-row.tsx` y `lib/material/hooks.ts` (`setRequiredForCertificate`), `lib/api/types.ts` (`MaterialItemDto.requiredForCertificate`, `CourseDto.hours`, `UserAccount.nationalId`, `PatchUser.nationalId`), `settings-panel.tsx`, `admin/users/[id]/user-detail.tsx`, `lib/user-import/template.ts`, `messages/{es,en}.json`; sus tests existentes.

**Interfaces:**
- Consumes: `useMyCertificate` (Tarea 8), API de las Tareas 2 y 3.

- [ ] **Step 1: Write the failing tests:**
  - `certificate-card.test.tsx`: `no pinta nada si enabled es false`; `participación en curso: barra y «Te falta completar: <título>» (como mucho 3 y «y N más»)`; `aprobación pendiente de calificación`; `asistencia 3 de 5 sesiones (mínimo 80 %)`; `cumple pero falta visto bueno`; `cumple: «Ya cumples los requisitos del certificado de …»` (la emisión llega en la entrega 2); `sin violaciones de axe`.
  - `item-row.test.tsx`: `el menú ofrece «Obligatorio para el certificado» con casilla y llama a PUT required-for-certificate`; `no se ofrece en páginas`; `el ítem no obligatorio muestra la marca «No obligatorio»`.
  - `settings-panel.test.tsx`: `guarda las horas (40 y 7,5) y las borra`.
  - `user-detail.test.tsx`: `guarda y borra la cédula; más de 30 caracteres muestra error`.
  - `template.test.ts`: `la plantilla incluye la columna cedula (es) / document (en)`.
- [ ] **Step 2: Run** `pnpm vitest run` sobre esos archivos — Expected: FAIL.
- [ ] **Step 3: Implement.** El recuadro va en `course-rail.tsx`, debajo de la barra de progreso, con `React.lazy` + `Suspense` sin indicador (no ocupa espacio mientras carga) y solo se pide `GET /me` si `member`.
- [ ] **Step 4: Run** `pnpm vitest run`, `pnpm typecheck`, `pnpm lint`, `pnpm build` — Expected: PASS y presupuesto en verde.
- [ ] **Step 5: Commit** `feat(certificados): recuadro del participante, marca obligatorio, horas y cédula`

### Task 10: E2E, 320 px, runbook, changelog y memoria

**Files:**
- Create: `frontend/e2e/certificates.spec.ts`
- Modify: `frontend/e2e/mobile-reflow.spec.ts`, `frontend/e2e/support/course-fixtures.ts` (si hace falta un ayudante), `docs/deploy.md` (§42 «Certificados, entrega 1 (V51)»), `CHANGELOG.md` («Sin publicar»), `memory/context/estado-actual.md`, `memory/tasks/backlog.md`

- [ ] **Step 1: Write** `certificates.spec.ts` sobre `buildCourseFixture` + `addSections`: el profesor activa participación con visto bueno; el alumno ve «Te falta completar…»; completa los obligatorios y ve «Falta el visto bueno»; el profesor filtra «Falta visto bueno», lo da y el alumno ve «Ya cumples…»; el asistente restringido al paralelo B no ve al alumno del A; axe en las dos pantallas. En `mobile-reflow.spec.ts`: la ruta `/courses/<id>/certificates` en `rutas` (admin) y en `rutasProfesor`, y el recuadro en «la vista de la estudiante».
- [ ] **Step 2: Run** la e2e completa contra un backend de la rama sobre una base desechable (nunca la de desarrollo del usuario): `cd frontend && pnpm e2e --reporter=list` — Expected: 0 fallos.
- [ ] **Step 3: Write** §42 en `docs/deploy.md`: qué es, V51 (`additive`, columnas y tablas, capacidades concedidas por arquetipo), que **no se despliega sola** (sale con la entrega 2), avisos ★ (todos los ítems quedan obligatorios por defecto; la asistencia solo cuenta sesiones de la plataforma desde el despliegue; tarea sin entrega cuenta 0 tras su cierre; matrícula vencida o suspendida sigue en la lista; el visto bueno funciona con el periodo cerrado; la cédula la llena la institución), vuelta atrás (V51 aditiva; el backend anterior ignora las columnas) y pruebas. `CHANGELOG.md` en «Sin publicar» (backend y frontend). Memoria: sección del frente C en `estado-actual.md` y los menores diferidos en `backlog.md`.
- [ ] **Step 4: Run** `cd backend && ./mvnw -B clean test` y `cd frontend && pnpm vitest run && pnpm typecheck && pnpm lint && pnpm build` — Expected: todo en verde.
- [ ] **Step 5: Commit** `docs(certificados): e2e, runbook §42, changelog y memoria de la entrega 1`

---

## Decisiones de planificación (★ = las ve una persona)

1. **Dos entregas** (spec §14): esta calcula y muestra; la entrega 2 emite. Ninguna se despliega sola.
2. **Módulo `certificate`** consumidor de cuatro puertas públicas nuevas; ningún módulo depende de él.
3. ★ **Todos los ítems existentes quedan obligatorios** (columna con `DEFAULT true`); las páginas nunca cuentan.
4. **Sesión celebrada = `event.meeting_held_at`** (primer inicio, nunca se borra); **asistencia = entrada con `event_id`**. Las entradas anteriores a V51 no cuentan (spec §4.2).
5. ★ **La cédula de una cuenta existente no se cambia por CSV** (como el nombre y el rol); se edita en el detalle del usuario.
6. **`certificate:issue`** para visto bueno (y en la entrega 2 emitir y regenerar): administrador, «Profesor» y «Profesor sin edición»; **`certificate:manage`** (plantillas, revocar, lista de la institución): administrador. Configurar el certificado de un curso exige `course:update`.
7. ★ **Un curso sin ningún ítem obligatorio** cumple lo común al instante; la configuración avisa con «0 ítems obligatorios».
8. ★ **Aprobación sin tareas obligatorias**: no se puede activar (422); si se quitan después, el estado queda «En curso» y la configuración lo avisa.
9. **El estado se calcula al vuelo** en cada petición (sin tabla de estados); la entrega 2 decidirá qué guarda para la emisión automática y la regla de §4.6.
10. **Exportar CSV en el navegador**, como la plantilla de la carga masiva.
