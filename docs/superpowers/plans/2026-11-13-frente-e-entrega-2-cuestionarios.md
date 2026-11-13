# Frente E, entrega 2: cuestionarios — plan de implementación

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Cuestionarios en el curso, con:
- banco de preguntas por curso, importación de Moodle (XML y GIFT) y ocho tipos de pregunta;
- intentos con tiempo controlado por el servidor y envío automático;
- calificación manual, recalificación e informe;
- notas en el calificador y en los certificados mediante un puerto común de actividades.

**Architecture:** Hay dos módulos nuevos.
- **`grading`** («Notas de actividades») solo contiene la API: el puerto `ActivityGradeSource`, que implementa cada actividad, y la fachada `ActivityGrades`, que las une.
  - `gradebook` y `certificate` dejan de leer `assignment` y pasan a leer la fachada.
  - `assignment` y `quiz` implementan el puerto.
- **`quiz`** («Cuestionarios») sigue el patrón de `assignment`:
  - el ítem `QUIZ` del material, más tablas propias;
  - una foto de cada pregunta por intento;
  - la nota se calcula al pedirla;
  - la corrección son funciones puras sin Spring.

**Tech Stack:** Spring Boot 4 / Java 21 / Spring Modulith, PostgreSQL 17 con RLS forzada, Flyway; Next.js 16, TanStack Query, next-intl, Vitest + vitest-axe, Playwright (Node ≥ 20; con Node 18 falla).

**Spec:** `docs/superpowers/specs/2026-11-13-frente-e-entrega-2-cuestionarios-diseno.md` (aprobada; ADR-0116). Léela entera. La spec del calificador, `docs/superpowers/specs/2026-11-12-frente-e-calificador-diseno.md`, da las reglas del libro que aquí se respetan.

## Global Constraints

### Módulos y migración
- **`grading`** (`backend/.../lms/grading/`, `@ApplicationModule(displayName = "Notas de actividades")`): API pública en la raíz; la fachada en `internal/`. No importa ningún otro módulo de la aplicación, salvo `shared` y `material.ItemKind`.
- **`quiz`** (`backend/.../lms/quiz/`, `displayName = "Cuestionarios"`): API en la raíz, implementación en `internal/`, web en `internal/web/`, corrección pura en `internal/grading/`.
- **Dependencias:** `quiz` no importa `gradebook` ni `certificate`. `gradebook` y `certificate` no importan `assignment` ni `quiz` para las notas (los eventos de `assignment` que ya escucha `certificate` se quedan).
- **Migración** `V56__quiz.sql`, con la cabecera `-- compat: additive`.
  - Cada tabla lleva `tenant_id` y RLS forzada `tenant_isolation`.
  - Hay que sincronizar `RlsInvariantTest.EXPECTED`, `BackupFlowTest`, `MigrationHeaderTest`, `MessageBundlesTest` y `ModularityTest`.

### Tipos de pregunta
- Enum `QuestionType`: `SINGLE_CHOICE`, `MULTI_CHOICE`, `TRUE_FALSE`, `SHORT_ANSWER`, `NUMERICAL`, `MATCHING`, `ORDERING`, `ESSAY` y `DESCRIPTION` (texto informativo: sin respuesta ni puntaje).
- **★ Enunciado y retroalimentación (decisión de planificación):**
  - Usan Markdown restringido, el mismo subconjunto que `frontend/src/lib/site/markdown.tsx`: párrafos, `**negrita**`, `*cursiva*`, listas con `-` y enlaces.
  - Cada pregunta puede llevar hasta 5 imágenes (`AssetPurpose.QUIZ_IMAGE`), que se muestran tras el enunciado.
  - El texto de las opciones es plano, de 1 a 1000 caracteres.
  - El editor de páginas que la spec daba por existente no existe, porque `PAGE` aún no se crea.
- **Límites:**

  | Campo | Límite |
  |---|---|
  | Nombre | 1–255 |
  | Enunciado | 1–20 000 |
  | Retroalimentación | ≤ 5000 |
  | Opciones | 2–20 |
  | Pares de emparejar | 2–20 (más 0–10 distractores) |
  | Elementos de ordenar | 2–20 |
  | Límite de palabras del ensayo | 1–10 000 |
  | Nombre de categoría | 1–100 |
  | Casillas por cuestionario | ≤ 200 |

### Puntos y fracciones
- Fracción de una opción: de `-1` a `1`, con hasta 7 decimales (los «33,33333 %» de Moodle).
- Puntaje de una casilla y por defecto: `> 0` y `≤ 100`, con 2 decimales.
- Nota del cuestionario `max_points`: `> 0` y `≤ 1000`, con 2 decimales; por defecto `10.00`.
- Cálculo exacto con `BigDecimal`; solo se redondea al mostrar (`HALF_UP`, 2 decimales).
- **Nota de un intento** = Σ puntos / Σ puntajes de sus casillas no `DESCRIPTION` × `max_points`.
- **Método** (`HIGHEST` por defecto, `AVERAGE`, `FIRST`, `LAST`): se aplica sobre los intentos `GRADED` que no son vista previa. Con `AVERAGE` es la media aritmética de las notas.

### Configuración del cuestionario
- **Intentos:** `null` es ilimitado; si no, de 1 a 10. Por defecto, 1.
- **Límite de tiempo:** `null`, o de 1 a 600 minutos.
- **Clave de acceso:** ≤ 50 caracteres, guardada en claro (el docente la dicta).
- **Revisión** (`jsonb`): `{"afterAttempt":{"marks":true,"correctness":false,"rightAnswer":false,"feedback":false},"afterClose":{"marks":true,"correctness":true,"rightAnswer":true,"feedback":true}}`.
  - Con `afterAttempt.marks=false`, «nota solo después del cierre», hace falta `close_at`; si falta, 422 `field=review`.
- **Páginas:** `ALL` (todas en una), `EACH` (una por página) o `MANUAL` (los saltos de la estructura).
- **Barajar:** `shuffle_questions` y `shuffle_options`, ambos `false` por defecto.

### Intento
- **Estados:** `IN_PROGRESS`, `SUBMITTED` (efímero, antes de corregir), `NEEDS_GRADING` y `GRADED`.
- **Hora límite** `deadline_at` = mín(`started_at` + límite, `close_at` efectivo de la persona).
- **Autoguardado:** espera de 800 ms en el navegador, con `seq` creciente por pregunta. Un `seq` menor o igual al guardado responde 409 `QUIZ_STALE_ANSWER` con la respuesta y el `seq` actuales.
- **Tareas automáticas:** `app.quiz.tick` = `PT1M`; recordatorio 24 h antes del cierre; los intentos de vista previa se borran tras 24 h.

### Errores
Códigos nuevos en `ErrorCode`, con claves `error.quiz.*` en es y en:

| Código | Estado | Cuándo |
|---|---|---|
| `QUIZ_NOT_OPEN` | 409 | fuera de la ventana |
| `QUIZ_NO_ATTEMPTS_LEFT` | 409 | sin intentos disponibles |
| `QUIZ_PASSWORD` | 403 | clave incorrecta |
| `QUIZ_ATTEMPT_CLOSED` | 409 | intento enviado o fuera de su hora límite |
| `QUIZ_STALE_ANSWER` | 409 | secuencia vieja |
| `QUIZ_STRUCTURE_LOCKED` | 409 | estructura bloqueada |
| `QUIZ_NOT_ENOUGH_QUESTIONS` | 409 | faltan preguntas para el azar |
| `QUIZ_REGRADE_INCOMPATIBLE` | 409 | recalificación imposible |
| `GRADEBOOK_OPEN_ACTIVITIES` | 409 | cerrar un bloque con actividades abiertas |

La validación usa `VALIDATION` (422) con `errors:[{field, reason}]`.

### Permisos
- Sin capacidades nuevas.
- **Rendir:** matrícula de estudiante activa, sin `course:update` ni `assignment:grade`.
- **Banco, cuestionario, excepciones y recalificar:** `course:update`.
- **Informe, calificar y CSV:** `assignment:grade`, más `CourseGroups.visibleStudents`. Una persona no visible responde 404.
- **Escrituras:**
  - Toda escritura llama a `CourseView.requireWritable()` (409 `COURSE_READ_ONLY`).
  - **Excepción:** la tarea periódica envía los intentos vencidos, y los de cursos de solo lectura (spec §7).

### Integración con el resto de la plataforma
- **Calificador:**
  - El tipo de columna es `ASSIGNMENT` o `QUIZ`.
  - Columna oculta para los estudiantes ⇔ `marksVisible=false`, y fuera de la vista oficial.
  - No se cierra un bloque con columnas cuyo `openUntil > now`.
- **Certificados:** la revisión se dispara por cambios de **una persona** (ADR-0113). El barrido de cierres revisa a todas las personas matriculadas al cierre general de un cuestionario.
- **Eventos públicos de `quiz`:**
  - `QuizAttemptSubmitted(UUID courseId, UUID itemId, UUID userId, UUID attemptId, Instant at)`;
  - `QuizGradeChanged(UUID courseId, UUID itemId, UUID userId, Instant at)`.
- **Avisos:** `quiz.graded` y `quiz.reminder`, ninguno obligatorio.
- **Calendario:** vencimiento de tipo `"QUIZ"`.
- **CSV:** UTF-8 con BOM, `;`, coma decimal y protección contra fórmulas (como `forum/internal/CsvWriter`).
- **Importación:** ≤ 10 MiB y ≤ 2000 preguntas por archivo.
- **Frontend:**
  - Textos es/en con paridad; axe en cada pantalla nueva; 320 px en `mobile-reflow.spec.ts`.
  - Presupuesto de bundle: las rutas nuevas ≤ 300 KB. A `/tenant/courses/[id]` le queda menos de 1 KB: **todo** lo del cuestionario en esa página va con `React.lazy`.
  - Si aun así hay que subir el límite, se sube 1 KB en una línea comentada y se dice en el informe.

## Review Focus

1. **Dos pestañas o dos dispositivos en el mismo intento.**
   - **Comportamiento esperado:** gana el `seq` mayor. La pestaña vieja recibe 409, carga la respuesta actual y avisa «Esta respuesta cambió en otra ventana»; nunca pisa en silencio.
   - **Pruebas:** Tarea 8 (servidor) y Tarea 13 (pantalla).
2. **El reloj del dispositivo va 10 minutos adelantado o atrasado.**
   - **Comportamiento esperado:** el contador usa la diferencia con la hora del servidor y muestra el tiempo real que queda.
   - **Prueba:** Tarea 13, con la hora del servidor simulada.
3. **El intento vence mientras el estudiante está sin conexión.**
   - **Comportamiento esperado:** al volver, las respuestas encoladas que el servidor rechaza con `QUIZ_ATTEMPT_CLOSED` se descartan, y la pantalla explica que el intento se envió con lo guardado y muestra la revisión permitida.
   - **Pruebas:** Tarea 8 (rechazo) y Tarea 13 (pantalla).
4. **Una categoría con exactamente N preguntas y 45 personas que empiezan a la vez**, con N casillas al azar de ella.
   - **Comportamiento esperado:** cada intento tiene las N, sin repetir; ninguno falla.
   - **Prueba:** Tarea 8, intentos concurrentes.
5. **Moodle XML con HTML en CDATA, entidades (`&aacute;`, `&nbsp;`) y «ñ»; GIFT con escapes (`\=`, `\~`, `\#`, `\{`, `\}`, `\:`) y codificación UTF-8 con BOM.**
   - **Comportamiento esperado:** el texto llega íntegro y legible.
   - **Prueba:** Tarea 6.

---

### Task 1: Puerto común de actividades y el calificador

**Files:**
- Create:
  - `backend/.../grading/{package-info,ActivityGradeSource,ActivityGrades}.java`
  - `.../grading/internal/ActivityGradesFacade.java`
- Modify:
  - `assignment/internal/AssignmentGradeQueries.java`: implementa `ActivityGradeSource` y borra `assignment/AssignmentGradeSource.java`.
  - `assignment/internal/CourseGradeQueries.java`: su `closedBetween` pasa al puerto; borra `assignment/CourseGrades.java`.
  - `gradebook/internal/{StructureService,GradebookReader,CellService,ClosingService,CourseBook,GradebookCsv}.java`.
  - `gradebook/internal/GradebookActivityCleanup.java`: `kind.isGradable()`.
  - `material/ItemKind.java`: añade `isGradable()` = `ASSIGNMENT`.
  - `shared/error/ErrorCode.java`: añade `GRADEBOOK_OPEN_ACTIVITIES`.
- Test:
  - `.../grading/internal/ActivityGradesFacadeTest.java`;
  - las pruebas existentes de `gradebook` y `assignment`, adaptadas a los tipos nuevos sin cambiar lo que comprueban;
  - `.../gradebook/internal/ClosingServiceTest.java` (casos nuevos).

**Interfaces:**
- Produces `interface ActivityGradeSource`:
  - `ItemKind kind()`;
  - `List<ActivityColumn> columns(UUID courseId, Instant now)`;
  - `Map<UUID, List<ActivityColumn>> columns(Collection<UUID> courseIds, Instant now)`;
  - `Map<UUID, Map<UUID, ActivityCell>> cells(UUID courseId, Collection<UUID> userIds, Instant now)`;
  - `Map<UUID, Map<UUID, ActivityCell>> cellsOf(UUID userId, Collection<UUID> courseIds, Instant now)`;
  - `List<Closed> closedBetween(Instant after, Instant upTo)`.
- Records y enum de ese puerto:
  - `enum State { PENDING, SUBMITTED, GRADED, MISSED }`.
  - `record ActivityColumn(UUID itemId, ItemKind kind, String title, BigDecimal maxPoints, Instant dueAt, Instant cutoffAt, boolean live, boolean marksVisible, Instant openUntil, int sectionPosition, int position)`.
    - `marksVisible`: los estudiantes ya pueden ver las notas (siempre `true` en tareas).
    - `openUntil`: no nulo solo si la actividad sigue abierta para alguien después de `now` (siempre `null` en tareas, que conservan la regla de E1).
  - `record ActivityCell(State state, BigDecimal points, String feedback, Instant gradedAt)` (sin cambios).
  - `record Closed(UUID courseId, UUID itemId, UUID userId, boolean everyone, Instant at)`.
    - `userId` no nulo: cierre por excepción de esa persona.
    - `everyone`: revisar a todas las personas matriculadas (cuestionarios), y no solo a `PENDING`/`MISSED` (tareas).
- Produces `interface ActivityGrades`: los mismos cinco métodos de lectura sin `kind()`, que unen todas las fuentes.
  - Las columnas salen ordenadas por `(sectionPosition, position)`.
  - `cells` y `cellsOf` hacen una consulta por fuente.
- Consumes: nada nuevo.

- [ ] **Step 1: Write the failing tests.**
  - `ActivityGradesFacadeTest`:
    - mezcla dos fuentes falsas y las ordena por sección y posición;
    - una sola llamada por fuente en `cells`;
    - `closedBetween` concatena.
  - `ClosingServiceTest`:
    - `refusesToCloseWithAnOpenActivity` (columna con `openUntil` futuro → 409 `GRADEBOOK_OPEN_ACTIVITIES` y la lista `open:[{activityItemId,title,until}]`);
    - `hiddenMarksColumnIsOutOfTheOfficialViewAndTheSnapshotForStudents` (`marksVisible=false` → `forStudents=false`);
    - `periodCloseReportsCoursesWithOpenActivities` (el `BlockedCourse` del cierre por periodo lleva `open` y el código `GRADEBOOK_OPEN_ACTIVITIES`).
- [ ] **Step 2: Run** `cd backend && ./mvnw -B -q test -Dtest='ActivityGradesFacadeTest,ClosingServiceTest,ModularityTest'` — Expected: FAIL.
- [ ] **Step 3: Implement.**
  - En `CourseBook`, la columna de actividad es `forStudents = live && marksVisible`, y `kind` llega a la vista: el frontend lo muestra en la Tarea 14.
  - El preview de cierre añade `open`.
- [ ] **Step 4: Run** `./mvnw -B -q test -Dtest='*Gradebook*,*gradebook*,*Assignment*,ActivityGradesFacadeTest,ModularityTest'` — Expected: PASS, **sin cambiar ninguna aserción de E1**.
- [ ] **Step 5: Commit** `refactor(calificador): puerto común de notas de actividades`

### Task 2: Certificados sobre actividades calificables

**Files:**
- Modify:
  - `certificate/internal/CertificateEvaluator.java` (líneas 70 y 96–98: `kind().isGradable()` y celdas de `ActivityGrades`);
  - `CertificateService.java:178,311` (`isGradable()`: un curso con solo cuestionarios puede exigir aprobación; el conteo de la vista de ajustes cuenta actividades calificables);
  - `CertificateJobs.java` (barrido sobre `ActivityGrades.closedBetween`: con `everyone`, encola a todas las personas matriculadas del curso; con `userId`, solo a esa persona; si no, como hoy);
  - `gradebook/CourseGradebook` y su implementación, si sus métodos `exemptActivityItems`/`missedAtCourseClose` filtran por `ASSIGNMENT`.
- Test: `certificate/internal/CertificateGradableActivitiesTest.java`, más las pruebas de certificados existentes.

**Interfaces:**
- Consumes: `ActivityGrades` y `ActivityGradeSource.Closed` (Tarea 1); `ItemKind.isGradable()`.
- Produces: el barrido conserva su cursor (`closed_until`) y su idempotencia. Un cierre por persona y uno general en el mismo tramo no encolan dos veces a la misma persona.

- [ ] **Step 1: Write the failing tests** — con una fuente falsa de tipo `QUIZ` registrada en el contexto de prueba:
  - `approvalAcceptsACourseWhoseOnlyGradedItemsAreQuizzes`;
  - `missedQuizResolvesApprovalNotParticipation`;
  - `closeWithEveryoneQueuesPeopleWhoAlreadyTookIt`;
  - `perPersonCloseQueuesOnlyThatPerson`;
  - `assignmentOnlyCoursesBehaveAsBefore` (repite un caso existente de `CertificateGradebookTest`).
- [ ] **Step 2: Run** `./mvnw -B -q test -Dtest='Certificate*'` — Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** — Expected: PASS; `ModularityTest` PASS (`certificate` ya no importa `assignment.AssignmentGradeSource` ni `CourseGrades`).
- [ ] **Step 5: Commit** `refactor(certificados): aprobación y barrido sobre actividades calificables`

### Task 3: Esquema V56, módulo `quiz` y el ítem `QUIZ`

**Files:**
- Create:
  - `backend/src/main/resources/db/migration/V56__quiz.sql`;
  - `backend/.../quiz/package-info.java`;
  - `.../quiz/internal/QuizBackupContributor.java`.
- Modify:
  - `material/ItemKind.java`: `QUIZ`; `isActivity()` y `isGradable()` lo incluyen;
  - `material/ItemBlock.java`: `defaultFor(QUIZ)` = `ASSESSMENT`;
  - `material/internal/web/MaterialController.java:92`: rechaza `QUIZ`;
  - `material/internal/MaterialViews.java:188`;
  - `storage/AssetPurpose.java` (`QUIZ_IMAGE`), `storage/internal/AssetTypePolicy.java` (solo imágenes, sin SVG) y `AssetService.java` (tope de material);
  - `shared/error/ErrorCode.java`: los códigos `QUIZ_*` de Global Constraints;
  - `backend/src/main/resources/messages*.properties`.
- Test:
  - `.../quiz/internal/QuizSchemaTest.java`;
  - `RlsInvariantTest`, `BackupFlowTest`, `MigrationHeaderTest`, `MessageBundlesTest`.

**Interfaces:**
- Produces las tablas, con nombres finales y columnas mínimas:
  - **`quiz_question_category`:** `id`, `tenant_id`, `course_id`, `name`, `position`. Único `(course_id, name)`.
  - **`quiz_question`:**
    - identidad y ubicación: `id`, `tenant_id`, `course_id`, `category_id`;
    - contenido: `type`, `name`, `text_md`, `images jsonb` (lista de `asset_id`), `default_points numeric(5,2)`, `general_feedback_md`, `data jsonb`;
    - control: `version int`, `archived_at`, `origin` (`'MANUAL'|'IMPORT'|'COPY'`), `created_by`, `created_at`, `updated_at`;
    - índice por `(course_id, category_id) WHERE archived_at IS NULL`.
  - **`quiz_activity`:**
    - clave: `item_id` (PK, FK a `course_item` con cascade), `tenant_id`;
    - fechas y límites: `open_at`, `close_at`, `time_limit_minutes`, `max_attempts`;
    - nota: `grade_method`, `max_points numeric(6,2)`;
    - acceso y presentación: `password`, `shuffle_questions`, `shuffle_options`, `paging`, `review jsonb`;
    - recordatorio: `reminder_sent_at`;
    - auditoría: `created_at`, `updated_at`;
    - CHECK `open_at < close_at`.
  - **`quiz_slot`:** `id`, `tenant_id`, `item_id`, `position`, `page int`, `question_id` NULL, `random_category_id` NULL, `points numeric(5,2)`.
    - CHECK: exactamente uno de los dos.
    - FK `question_id` sin cascade: la pregunta se archiva, no se borra.
  - **`quiz_override`:** `id`, `tenant_id`, `item_id`, `user_id`, `open_at`, `close_at`, `time_limit_minutes`, `max_attempts`. Único `(item_id, user_id)`.
  - **`quiz_attempt`:**
    - identidad: `id`, `tenant_id`, `item_id`, `course_id`, `user_id`, `number`;
    - estado: `state`, `preview bool`;
    - tiempos: `started_at`, `deadline_at` (índice parcial `WHERE state='IN_PROGRESS'`), `submitted_at`;
    - nota: `raw_points numeric(9,4)`, `raw_max numeric(9,4)`.
    - Único `(item_id, user_id, number) WHERE NOT preview`. Índice único parcial: un solo `IN_PROGRESS` por `(item_id, user_id)`.
  - **`quiz_attempt_question`:**
    - identidad y posición: `id`, `tenant_id`, `attempt_id` (cascade), `position`, `page`, `slot_id`;
    - pregunta: `question_id`, `question_version`, `snapshot jsonb`, `option_order jsonb`, `points_max numeric(5,2)`;
    - respuesta: `response jsonb`, `seq int`, `saved_at`, `flagged bool`;
    - corrección: `fraction numeric(8,7)`, `points numeric(9,4)`, `manual bool`, `comment`, `graded_by`, `graded_at`.
  - **`quiz_grade_history`:** solo crece. `id`, `tenant_id`, `attempt_question_id`, `attempt_id`, `before jsonb`, `after jsonb`, `source` (`'MANUAL'|'REGRADE'`), `actor_id`, `at`.
- Restricciones de `course_item` (`course_item_kind_check`, `course_item_kind_ck`): se reconstruyen con `QUIZ`, como en V24.
- `QuizBackupContributor.getOrder()` = 76, después de `assignment` (75) y antes de `gradebook` (80). Respalda todas las tablas.

- [ ] **Step 1: Write the failing tests.**
  - `QuizSchemaTest`:
    - `theNewTablesHaveForcedRls`;
    - `slotHasExactlyOneSource`;
    - `onlyOneAttemptInProgressPerPerson`;
    - `courseItemAcceptsQuiz`.
  - `RlsInvariantTest.EXPECTED` con las 8 tablas; `BackupFlowTest` de ida y vuelta.
  - `MaterialControllerTest`: crear un `QUIZ` por la ruta genérica → 422.
- [ ] **Step 2: Run** `./mvnw -B -q test -Dtest='QuizSchemaTest,RlsInvariantTest,BackupFlowTest,MigrationHeaderTest,MessageBundlesTest,ModularityTest,MaterialControllerTest'` — Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** — Expected: PASS.
- [ ] **Step 5: Commit** `feat(cuestionarios): esquema V56, módulo quiz e ítem QUIZ`

### Task 4: Corrección por tipo (funciones puras)

**Files:**
- Create:
  - `backend/.../quiz/internal/grading/{QuestionData,Response,Grader,Graders,TextMatch,NumberParse}.java`;
  - `.../quiz/internal/grading/QuestionDataValidator.java`.
- Test:
  - `.../quiz/internal/grading/GradersTest.java`;
  - `.../grading/QuestionDataValidatorTest.java`;
  - `.../grading/MoodleQuestionCasesTest.java`.

**Interfaces:**
- Produces `sealed interface QuestionData` con un record por tipo (forma del `jsonb` `data`):
  - `Choice(List<Option> options, boolean shuffle)`, con `Option(String id, String text, BigDecimal fraction, String feedbackMd)`, para `SINGLE_CHOICE` y `MULTI_CHOICE`;
  - `TrueFalse(boolean correct, String feedbackTrueMd, String feedbackFalseMd)`;
  - `ShortAnswer(List<Accepted> answers, boolean caseSensitive, boolean ignoreAccents)`, con `Accepted(String text, BigDecimal fraction, String feedbackMd)`;
  - `Numerical(List<NumAnswer> answers)`, con `NumAnswer(BigDecimal value, BigDecimal tolerance, BigDecimal fraction, String feedbackMd)`;
  - `Matching(List<Pair> pairs, List<String> distractors)`, con `Pair(String id, String prompt, String answer)`;
  - `Ordering(List<OrderItem> items)`, con `OrderItem(String id, String text)`, en el orden correcto;
  - `Essay(Integer minWords, Integer maxWords, String graderInfoMd)`;
  - `Description()`.
  - Los `id` son estables entre ediciones (uuid corto). Recalificar compara por `id`.
- Produces `sealed interface Response`:
  - `Chosen(Set<String> optionIds)`;
  - `Bool(Boolean value)`;
  - `Text(String value)`;
  - `Matched(Map<String,String> pairIdToAnswer)`;
  - `Ordered(List<String> itemIds)`.
- Produces:
  - `Optional<BigDecimal> Graders.fraction(QuestionType type, QuestionData data, Response response)`. Devuelve vacío para `ESSAY` y `DESCRIPTION`; una respuesta nula o en blanco vale `0`.
  - `List<FieldError> QuestionDataValidator.validate(QuestionType, QuestionData)` con los límites de Global Constraints. Además:
    - `SINGLE_CHOICE` necesita una opción con fracción `1`;
    - `MULTI_CHOICE` necesita que la suma de las fracciones positivas sea `1` (± `0.0000001`);
    - `SHORT_ANSWER` y `NUMERICAL` necesitan alguna respuesta con fracción `1`.
- Reglas, según spec §5:
  - **`TextMatch`:** recorta los extremos y colapsa los espacios internos. Sin `caseSensitive`, compara en minúsculas con `Locale.ROOT`. Con `ignoreAccents`, normaliza NFD y quita las marcas combinantes. `*` coincide con cualquier secuencia; `\*` es un asterisco literal.
  - **`NumberParse`:** acepta `,` o `.` como separador decimal y un signo. Rechaza separadores de miles y más de un separador.

- [ ] **Step 1: Write the failing tests.**
  - `GradersTest`:
    - `singleChoiceNegativeFractionFloorsAtZero`;
    - `multiChoiceSumsAndClampsToOne`;
    - `multiChoiceWrongPickSubtracts`;
    - `shortAnswerFirstMatchWins`;
    - `shortAnswerWildcard`;
    - `shortAnswerIgnoresAccentsOnlyWhenAsked` («canción» y «cancion»);
    - `shortAnswerCaseSensitive`;
    - `numericalAcceptsDecimalComma` («3,14» con margen `0.01` → 1);
    - `numericalRejectsThousandsSeparator` («1.000,5» → 0);
    - `matchingCountsCorrectPairsIgnoringDistractors` (2 de 3 → `0.6666667` exacto a 7 decimales);
    - `orderingPartialByPosition`;
    - `essayAndDescriptionAreNotAutoGraded`;
    - `blankResponseIsZero`.
  - `MoodleQuestionCasesTest`: casos de `memory/knowledge/moodle/moodle-motor-preguntas.md` y `moodle-profundo-tipos-pregunta-comportamientos.md` que encajan (multichoice con fracciones, shortanswer con `*`, numérica con tolerancia), con su referencia en el nombre. Los descartados se listan en un comentario, con su motivo.
  - `QuestionDataValidatorTest`: un caso por regla.
- [ ] **Step 2: Run** `./mvnw -B -q test -Dtest='GradersTest,MoodleQuestionCasesTest,QuestionDataValidatorTest'` — Expected: FAIL.
- [ ] **Step 3: Implement** sin Spring y sin base de datos. La deserialización del `jsonb` va con Jackson y discriminador `type`.
- [ ] **Step 4: Run** — Expected: PASS.
- [ ] **Step 5: Commit** `feat(cuestionarios): corrección pura de los ocho tipos`

### Task 5: Banco de preguntas por curso

**Files:**
- Create:
  - `backend/.../quiz/internal/{BankService,BankStore,QuizAccess,QuestionImages}.java`;
  - `.../quiz/internal/web/BankController.java`.
- Test: `.../quiz/internal/web/BankControllerTest.java`.

**Interfaces:**
- Produces: `QuizAccess` es la única fuente de las reglas de permisos de este módulo, como `assignment/internal/AssignmentAccess`. Expone `requireEdit(courseId)`, `requireGrade(courseId)`, `canAttempt(courseId, userId)` y `visibleStudents(viewer, courseId, userIds)`.
- Produces los endpoints `/api/tenant/courses/{courseId}/question-bank` (`course:update`):
  - **Categorías:** `GET /categories` (con el recuento de preguntas activas), `POST /categories`, `PATCH /categories/{id}` y `DELETE /categories/{id}` (409 `VALIDATION`, `reason=notEmpty`, si tiene preguntas activas o archivadas en uso).
    - «General» se crea al primer acceso al banco si no hay ninguna.
  - **Preguntas:**
    - `GET /questions?category=&type=&q=&cursor=` (paginado de 50 en 50; no incluye archivadas);
    - `POST /questions`;
    - `GET /questions/{id}`, que añade `usedInQuizzesWithAttempts: [{itemId,title}]` para el aviso de spec §4;
    - `PUT /questions/{id}`: sube `version` y, con `?asNew=true`, crea una pregunta nueva en su lugar;
    - `DELETE /questions/{id}`: archiva si alguna casilla la usa y borra si no.
  - **Imágenes:** `POST /images`, con ticket de subida `QUIZ_IMAGE`, como `AssignmentUploadService`.
  - **Copia:**
    - `GET /copy-sources` (cursos de la institución donde quien llama tiene `course:update`, salvo este);
    - `POST /copy {fromCourseId, questionIds?, categoryIds?, targetCategoryId}`: copia las preguntas con `origin='COPY'`, `version=1` y copia de las imágenes, y devuelve el recuento.
- Validación: `QuestionDataValidator` (Tarea 4) y los límites de Global Constraints.

- [ ] **Step 1: Write the failing tests.**
  - CRUD de cada tipo, con ida y vuelta del `data`.
  - `editingBumpsVersion` y `saveAsNewKeepsTheOriginal`.
  - `deletingAUsedQuestionArchivesIt` y `archivedQuestionsAreNotListed`.
  - `deleteCategoryWithQuestionsIsRefused`.
  - `copyFromAnotherCourseRequiresCourseUpdateThere` (403 sin `course:update` en el origen).
  - `copyDuplicatesImages`.
  - `studentGets403`, `readOnlyCourseGets409`.
  - `otherTenantIsInvisible` (RLS).
- [ ] **Step 2: Run** `./mvnw -B -q test -Dtest=BankControllerTest` — Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** — Expected: PASS.
- [ ] **Step 5: Commit** `feat(cuestionarios): banco de preguntas por curso, categorías y copia`

### Task 6: Importación de Moodle XML y GIFT

**Files:**
- Create:
  - `backend/.../quiz/internal/importing/{GiftParser,MoodleXmlParser,HtmlToMarkdown,ImportedQuestion,ImportReport,ImportService}.java`;
  - en `BankController`, o en `.../web/ImportController.java`, los endpoints de importación.
- Test:
  - `.../quiz/internal/importing/{GiftParserTest,MoodleXmlParserTest,HtmlToMarkdownTest,ImportServiceTest}.java`;
  - fixtures en `backend/src/test/resources/quiz/import/{todos-los-tipos.xml,todos-los-tipos.gift,no-soportados.xml,escapes.gift,entidades.xml}`.

**Interfaces:**
- Produces:
  - `POST /api/tenant/courses/{courseId}/question-bank/import/preview`: multipart `file`, formato detectado por la extensión y el contenido.
    - Devuelve `{token, format, total, byType:{TYPE:n}, categories:[path], skipped:[{index, name, reason}], simplified:[{index,name}]}`.
    - Motivos de `skipped`: `unsupportedType:<qtype>`, `invalid:<campo>` o `empty`.
  - `POST .../import/confirm {token, targetCategoryId?}` → `{imported, categoriesCreated}`.
    - El token dura 15 minutos y es de quien lo creó (como la importación CSV del calificador).
    - Las categorías del archivo (`$course$/Unidad 1/Fracciones` → `Unidad 1 / Fracciones`, recortado a 100) se crean si no existen. Sin categoría en el archivo, se usa `targetCategoryId` o «General».
- **Correspondencia de tipos:**

  | Moodle | Plataforma |
  |---|---|
  | `multichoice` single | `SINGLE_CHOICE` |
  | `multichoice` multiple | `MULTI_CHOICE` |
  | `truefalse` | `TRUE_FALSE` |
  | `shortanswer` | `SHORT_ANSWER` (`usecase` → `caseSensitive`) |
  | `numerical` | `NUMERICAL`, sin unidades; si trae unidades, va a `simplified` |
  | `matching` | `MATCHING` |
  | `ordering` | `ORDERING` |
  | `essay` | `ESSAY` (`attachments` > 0 → `simplified`) |
  | `description` | `DESCRIPTION` |
  | el resto (`calculated*`, `multianswer`, `ddwtos`, `gapselect`, `ddimageortext`, `ddmarker`, `randomsamatch`…) | `skipped` |

  Los equivalentes en GIFT: `{T}`/`{F}`, `{=a ~b}`, `{~%50%a ~%50%b}`, `{=a =b}` (respuesta corta), `{#3.14:0.01}`, `{=x -> y}` (emparejar), `{}` (ensayo) y texto sin llaves (descripción).
- **`HtmlToMarkdown`:**
  - Convierte `p`, `br`, `strong`/`b`, `em`/`i`, `ul`/`ol`/`li` y `a[href http(s)]`.
  - El resto de etiquetas queda como su texto, y la pregunta se marca `simplified`.
  - Las entidades HTML se decodifican.
  - Cada `<img src="@@PLUGINFILE@@/x.png">` con su `<file encoding="base64">` se convierte en imagen `QUIZ_IMAGE`, hasta 5; las de más van a `simplified`.

- [ ] **Step 1: Write the failing tests.**
  - `GiftParserTest`: cada tipo, `::título::`, comentarios `//`, `$CATEGORY:`, escapes `\= \~ \# \{ \} \:`, retroalimentación `#`, fracciones `%33.33333%`, BOM.
  - `MoodleXmlParserTest`: cada tipo soportado; `no-soportados.xml`, cuyo informe exacto es `skipped` con `unsupportedType:calculated` y `unsupportedType:multianswer`; `entidades.xml` («Ñandú» y «á» íntegros); imágenes base64; categorías por ruta.
  - `HtmlToMarkdownTest`: una tabla pasa a texto y se marca `simplified`; un `javascript:` en un enlace se descarta.
  - `ImportServiceTest`: la vista previa no escribe nada; confirmar crea las preguntas con `origin='IMPORT'`; un token de otra persona da 404; un token vencido da 409; > 2000 preguntas o > 10 MiB → 422.
- [ ] **Step 2: Run** `./mvnw -B -q test -Dtest='GiftParserTest,MoodleXmlParserTest,HtmlToMarkdownTest,ImportServiceTest'` — Expected: FAIL.
- [ ] **Step 3: Implement.**
  - Moodle XML se lee con StAX del JDK, con entidades externas y DTD desactivadas (XXE).
  - GIFT, con un analizador escrito a mano.
  - **Sin dependencias nuevas.**
- [ ] **Step 4: Run** — Expected: PASS.
- [ ] **Step 5: Commit** `feat(cuestionarios): importar Moodle XML y GIFT con vista previa e informe`

### Task 7: Crear y configurar el cuestionario, su estructura y las excepciones

**Files:**
- Create:
  - `backend/.../quiz/internal/{QuizService,QuizStore,StructureService,OverrideService,QuizRules}.java`;
  - `.../quiz/internal/web/{QuizController,QuizStructureController,QuizOverrideController}.java`;
  - `.../quiz/internal/QuizItemCleanup.java` (`material.ItemDeleting` y `kind == QUIZ`).
- Test:
  - `.../quiz/internal/web/{QuizControllerTest,QuizStructureControllerTest,QuizOverrideControllerTest}.java`;
  - `.../quiz/internal/QuizRulesTest.java`.

**Interfaces:**
- Produces los endpoints, en `/api/tenant/courses/{courseId}/quizzes`:
  - `POST /sections/{sectionId}` `{title, block?}`: el bloque por defecto es `ASSESSMENT`. Crea el ítem en borrador con `Materials.createActivityItem(..., ItemKind.QUIZ, block)` y la fila `quiz_activity` en la misma transacción, como `AssignmentService.create`.
  - `GET /{itemId}`: configuración, más `structureLocked` y `attemptsCount`. El estudiante recibe la vista de la Tarea 8.
  - `PATCH /{itemId}`: título y configuración; valida según Global Constraints.
  - `GET` y `PUT /{itemId}/structure`:
    - `PUT` reemplaza toda la lista `[{questionId?|randomCategoryId?, points, page}]`.
    - Si hay intentos que no son vista previa, devuelve 409 `QUIZ_STRUCTURE_LOCKED`.
    - `GET` devuelve también `totalPoints` y `shortCategories:[{categoryId,name,needed,available}]`.
  - `GET`, `PUT /{itemId}/overrides/{userId}` y `DELETE`; solo para estudiantes matriculados del curso que quien llama puede ver.
- Produces `QuizRules`, puro:
  - `Window window(Settings s, Override o, Instant now)` (`NOT_OPEN`, `OPEN`, `CLOSED`);
  - `Instant effectiveClose(Settings, Override)`;
  - `Integer effectiveAttempts(...)`;
  - `Instant deadline(Instant startedAt, Settings, Override)`.
- `QuizItemCleanup` borra las imágenes que solo usaban sus intentos. El banco no se toca.

- [ ] **Step 1: Write the failing tests.**
  - `QuizRulesTest`:
    - la ventana con y sin fechas;
    - una excepción que hereda los campos vacíos;
    - `deadline` = mín(inicio + límite, cierre);
    - sin límite ni cierre → `null`.
  - `QuizControllerTest`:
    - crear deja el ítem en borrador y en «Evaluación»;
    - `marksOnlyAfterCloseRequiresCloseDate` (422 `field=review`);
    - `openAfterCloseIsRefused`.
  - `QuizStructureControllerTest`:
    - fijas y al azar;
    - `shortCategories`;
    - `lockedAfterARealAttempt`;
    - `previewAttemptsDoNotLock`;
    - `questionFromAnotherCourseIsRefused`.
  - `QuizOverrideControllerTest`: un docente restringido no ve personas de otro paralelo (404).
  - Borrar el ítem borra la configuración y los intentos, pero no las preguntas.
- [ ] **Step 2: Run** `./mvnw -B -q test -Dtest='QuizRulesTest,QuizControllerTest,QuizStructureControllerTest,QuizOverrideControllerTest'` — Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** — Expected: PASS.
- [ ] **Step 5: Commit** `feat(cuestionarios): crear, configurar, armar y excepciones por estudiante`

### Task 8: El intento: empezar, guardar, enviar y revisar

**Files:**
- Create:
  - `backend/.../quiz/internal/{AttemptService,AttemptStore,QuestionPicker,AttemptViews,ReviewPolicy}.java`;
  - `.../quiz/internal/web/AttemptController.java`;
  - `.../quiz/{QuizAttemptSubmitted,QuizGradeChanged}.java`.
- Test:
  - `.../quiz/internal/web/AttemptControllerTest.java`;
  - `.../quiz/internal/{QuestionPickerTest,ReviewPolicyTest,AttemptConcurrencyTest}.java`.

**Interfaces:**
- **Endpoints** (`/api/tenant/courses/{courseId}/quizzes/{itemId}`):
  - `GET /me`: vista del estudiante. Devuelve `{window, opensAt, closesAt, timeLimitMinutes, attemptsAllowed, attemptsUsed, gradeMethod, passwordRequired, bestGrade?, inProgressAttemptId?, attempts:[{id, number, state, startedAt, submittedAt, grade?}]}`. `grade` y `bestGrade` aparecen solo si la revisión deja ver la nota en ese momento.
  - `POST /attempts {password?}`: empieza o **retoma**; devuelve `201` o `200` con `{attemptId}`. Las comprobaciones siguen el orden de spec §7.
  - `GET /attempts/{id}`:
    - devuelve `{state, deadlineAt, serverNow, pages:[[position…]], questions:[{position, type, textMd, images, options (en el orden del intento), response, seq, flagged}]}`;
    - **nunca** trae fracciones, claves ni retroalimentación mientras el intento está `IN_PROGRESS`;
    - si el intento ya está enviado, devuelve la revisión según `ReviewPolicy`;
    - **si está vencido, primero lo envía**.
  - `PUT /attempts/{id}/answers/{position} {response, seq}`: 204, o 409 `QUIZ_STALE_ANSWER` con `{response, seq}` actuales, o 409 `QUIZ_ATTEMPT_CLOSED`.
  - `PUT /attempts/{id}/flags/{position} {flagged}`.
  - `POST /attempts/{id}/submit`: idempotente; devuelve la vista de revisión.
  - `POST /preview`: lo mismo para quien edita o califica, con `preview=true`. Sin ventana ni límite de intentos; sí con tiempo.
- **`QuestionPicker`:**
  - Recibe las casillas al azar, las candidatas de la categoría (no archivadas), las ya elegidas en este intento y cuántas veces vio cada una esta persona.
  - Devuelve una por casilla, sin repetir, y entre las menos vistas elige con `SecureRandom`.
  - Si faltan candidatas → `QUIZ_NOT_ENOUGH_QUESTIONS`.
- **Al empezar**, en una transacción:
  1. Bloquea `quiz_activity` en modo `SHARE`.
  2. Elige las preguntas y escribe la foto (`snapshot` = tipo, enunciado, imágenes y `data` completo con la clave).
  3. Baraja según la configuración.
  4. Calcula las páginas y `deadline_at`.
- **Al enviar:**
  - Corrige con `Graders` y guarda `fraction` y `points`.
  - El estado pasa a `NEEDS_GRADING` si hay `ESSAY`; si no, a `GRADED`.
  - Llama a `ProgressRecorder.activityParticipated` en el primer envío no vista previa.
  - Publica `QuizAttemptSubmitted`, y `QuizGradeChanged` si queda `GRADED`.
  - Las respuestas que llegan con `now > deadline_at` se rechazan; el envío usa lo guardado.
- **`ReviewPolicy`:** `Shown shown(Review review, boolean closed)` → `{marks, correctness, rightAnswer, feedback}`. `closed` = cierre efectivo de la persona ya pasado. El personal ve todo.

- [ ] **Step 1: Write the failing tests.**
  - `AttemptControllerTest`, comprobaciones:
    - `startChecksInOrder`, con un caso por cada código de error de spec §7;
    - `resumesInsteadOfDuplicating`;
    - `wrongPasswordIs403`;
    - `readOnlyCourseCannotStart`;
    - `teacherCannotAttemptButCanPreview`.
  - `AttemptControllerTest`, respuestas:
    - `keyNeverLeavesTheServerWhileInProgress` (el JSON no contiene `fraction` ni `feedback`);
    - `staleSeqIs409WithCurrent`;
    - `answerAfterDeadlineIsRefusedAndAttemptSubmitsWithSaved`;
    - `readingAnOverdueAttemptSubmitsIt`;
    - `answerInAReadOnlyCourseIs409` (`COURSE_READ_ONLY`; el intento queda para el envío automático de la Tarea 9).
  - `AttemptControllerTest`, envío:
    - `submitIsIdempotent`;
    - `essayLeavesNeedsGrading`;
    - `firstSubmitCompletesTheItem`;
    - `previewDoesNotCountNorComplete`.
  - `AttemptControllerTest`, versión: `editedQuestionAppliesToNewAttemptsOnly`.
  - `QuestionPickerTest`: sin repetir; prefiere las menos vistas; error con pocas candidatas.
  - `ReviewPolicyTest`: los dos momentos y los valores por defecto.
  - `AttemptConcurrencyTest` (Review Focus 1 y 4):
    - 45 hilos empiezan a la vez con N casillas al azar de una categoría de N preguntas: todos tienen las N sin repetir;
    - dos escrituras con el mismo `seq`: una gana y la otra recibe 409.
- [ ] **Step 2: Run** `./mvnw -B -q test -Dtest='AttemptControllerTest,QuestionPickerTest,ReviewPolicyTest,AttemptConcurrencyTest'` — Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** — Expected: PASS.
- [ ] **Step 5: Commit** `feat(cuestionarios): intentos con foto, autoguardado por secuencia, envío y revisión`

### Task 9: Nota, puerto de actividades, tareas periódicas, calendario y avisos

**Files:**
- Create:
  - `backend/.../quiz/internal/{QuizGrades,QuizGradeQueries,QuizScheduler,QuizJobs,QuizDeadlineSource,QuizNotificationTypes,QuizNotifier}.java`.
- Test:
  - `.../quiz/internal/{QuizGradesTest,QuizGradeSourceTest,QuizJobsTest,QuizDeadlineSourceTest}.java`;
  - `.../certificate/internal/QuizCertificateFlowTest.java`;
  - `.../gradebook/internal/QuizGradebookTest.java`.

**Interfaces:**
- Produces `QuizGrades`, puro: `Optional<BigDecimal> grade(GradeMethod m, List<AttemptGrade> graded, BigDecimal maxPoints)`, con `AttemptGrade(int number, BigDecimal rawPoints, BigDecimal rawMax)`.
- Produces `QuizGradeQueries implements ActivityGradeSource` (`kind()` = `QUIZ`), con una consulta por lote:
  - **Estados (spec §9):**
    - `GRADED`: hay intentos no vista previa y ninguno `NEEDS_GRADING`.
    - `SUBMITTED`: algún intento `NEEDS_GRADING`.
    - `PENDING`: sin intentos enviados y la ventana de la persona no está cerrada.
    - `MISSED`: cerrada para la persona y sin intentos enviados.
  - **Puntos:** `QuizGrades` sobre `max_points`.
  - **Columnas:**
    - `dueAt` y `cutoffAt` = `close_at`;
    - `marksVisible` = `review.afterAttempt.marks || now >= close_at`;
    - `openUntil` = el mayor entre `close_at` y los cierres de excepción que siguen en el futuro, o el mayor `deadline_at` de los intentos `IN_PROGRESS`; si no hay nada abierto, `null`;
    - `live`, con la regla de `material.Publication.live`.
  - **`closedBetween`:** devuelve el cierre general con `everyone=true` y uno por cada excepción con `userId`.
- **`QuizJobs.tick(now)`**, cada `app.quiz.tick`:
  1. Envía los intentos `IN_PROGRESS` con `deadline_at <= now`, también en cursos de solo lectura.
  2. Envía todos los intentos `IN_PROGRESS` de cursos de solo lectura (`Courses.readOnlyAmong`).
  3. Manda el recordatorio `quiz.reminder` 24 h antes de `close_at` a quien no tiene intentos enviados, marcado con `reminder_sent_at`.
  4. Borra los intentos de vista previa con más de 24 h.
- **`QuizNotifier`:** `quiz.graded` cuando un intento pasa a `GRADED` por calificación manual o por recalificación (Tarea 10). No avisa cuando la corrección es automática al enviar, porque la persona ya ve su resultado.
- **`QuizDeadlineSource`:** `Deadline("QUIZ", courseId, itemId, title, close_at, link)`, solo para ítems visibles a quien consulta.
- **Certificados:** `CertificateTriggers` escucha `QuizGradeChanged` y `QuizAttemptSubmitted`, igual que `AssignmentGraded` y `AssignmentSubmitted`.

- [ ] **Step 1: Write the failing tests.**
  - `QuizGradesTest`: los cuatro métodos, el reescalado al cambiar `maxPoints` y que sin intentos calificados devuelve vacío.
  - `QuizGradeSourceTest`:
    - cada estado;
    - la excepción que retrasa `MISSED` para una persona;
    - `marksVisible` antes y después del cierre;
    - `openUntil` con una excepción futura y con un intento en curso;
    - `closedBetween` con el cierre general y por persona;
    - un lote se resuelve con una consulta.
  - `QuizJobsTest`:
    - el envío automático por vencimiento;
    - un curso de periodo cerrado envía con lo guardado;
    - el recordatorio una sola vez;
    - la limpieza de vistas previas.
  - `QuizGradebookTest`:
    - la columna del cuestionario junto a una tarea;
    - la nota oficial que excluye la columna oculta antes del cierre y la incluye después;
    - cerrar un bloque se rechaza con un ensayo por calificar y con una excepción futura;
    - un cuestionario sin fecha no bloquea y cuenta 0.
  - `QuizCertificateFlowTest`:
    - aprobar con un cuestionario;
    - el barrido al cierre revisa a quien rindió.
- [ ] **Step 2: Run** `./mvnw -B -q test -Dtest='QuizGradesTest,QuizGradeSourceTest,QuizJobsTest,QuizDeadlineSourceTest,QuizGradebookTest,QuizCertificateFlowTest'` — Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** — Expected: PASS.
- [ ] **Step 5: Commit** `feat(cuestionarios): nota en el calificador y certificados, envío automático, calendario y avisos`

### Task 10: Calificar, recalificar, informe y CSV

**Files:**
- Create:
  - `backend/.../quiz/internal/{ManualGradingService,RegradeService,QuizReportService,QuizResultsCsv}.java`;
  - `.../quiz/internal/web/QuizResultsController.java`.
- Test: `.../quiz/internal/web/QuizResultsControllerTest.java`, `.../quiz/internal/RegradeServiceTest.java`.

**Interfaces:**
- **Endpoints** (`/api/tenant/courses/{courseId}/quizzes/{itemId}/results`):
  - Informe, calificación y CSV (`assignment:grade`, por paralelo):
    - `GET /attempts?group=&state=&cursor=` → `[{attemptId, userId, name, number, state, startedAt, durationSeconds, grade}]`;
    - `GET /attempts/{attemptId}`: la vista completa del personal;
    - `GET /to-grade?position=` → las respuestas `ESSAY` pendientes (o todas las de una posición);
    - `PUT /attempts/{attemptId}/questions/{position}/grade {points, comment}`:
      - `points` de 0 a `points_max`, con 2 decimales; `comment` ≤ 10 000;
      - marca `manual=true` y escribe en el historial;
      - si ya no quedan ensayos pendientes, el intento pasa a `GRADED`;
      - publica `QuizGradeChanged` y avisa con `quiz.graded`;
    - `GET /stats` → `[{position, questionId, name, type, answered, meanFraction, options?:[{optionId, text, chosen}]}]`, agrupado por **pregunta** (en el azar, una fila por pregunta usada);
    - `GET /export.csv`.
  - Recalificar (`course:update`):
    - `POST /regrade/preview {questionId}` → `{changed, up, down, unchangedManual, incompatible:{reason}?}`;
    - `POST /regrade {questionId}`.
- **`RegradeService`:**
  - Toma la versión actual de la pregunta y la compara con la foto de cada intento afectado.
  - Es compatible si coinciden el tipo y el conjunto de `id` de opciones, pares o elementos; si no → 409 `QUIZ_REGRADE_INCOMPATIBLE` con `reason` (`typeChanged` u `optionsChanged`).
  - Al aplicar, reemplaza `data` en la foto, vuelve a corregir con `Graders` y deja las de `manual=true` sin cambios.
  - Escribe historial `REGRADE` y publica `QuizGradeChanged` por persona cuya nota cambió.
- **CSV:** columnas `Nombre;Correo;Intento;Estado;Inicio;Duración (min);Nota;P1;P2;…`. Las fechas van en la zona de la plataforma, con formato `yyyy-MM-dd HH:mm`.

- [ ] **Step 1: Write the failing tests.**
  - `QuizResultsControllerTest`:
    - un docente restringido solo ve su paralelo (404 al pedir a otra persona);
    - calificar el último ensayo pasa el intento a `GRADED` y publica el evento;
    - puntos fuera de rango → 422;
    - `stats` con el azar;
    - el CSV, con BOM, `;`, coma decimal y protección contra fórmulas;
    - un estudiante → 403.
  - `RegradeServiceTest`:
    - la vista previa exacta, con `up`, `down` y `unchangedManual`;
    - aplicar cambia las notas y el historial;
    - opciones cambiadas → 409 `optionsChanged`;
    - la respuesta manual intacta;
    - la vista previa no escribe nada.
- [ ] **Step 2: Run** `./mvnw -B -q test -Dtest='QuizResultsControllerTest,RegradeServiceTest'` — Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** `./mvnw -B -q test -Dtest='Quiz*,*Quiz*,Bank*,Attempt*,Regrade*,Gift*,MoodleXml*,Graders*,ModularityTest'` — Expected: PASS.
- [ ] **Step 5: Commit** `feat(cuestionarios): calificar ensayos, recalificar con vista previa, informe y CSV`

### Task 11: Frontend: base del cliente y banco de preguntas

**Files:**
- Create:
  - `frontend/src/lib/quiz/{api,hooks,types,errors}.ts`;
  - `frontend/src/app/tenant/(app)/courses/[id]/questions/{page,bank-view,category-list,question-list,question-editor,type-editors,import-dialog,copy-dialog,lazy}.tsx`.
- Modify:
  - `frontend/src/lib/api/types.ts:118` (`ItemKind` con `'QUIZ'`);
  - `frontend/messages/{es,en}.json` (espacio `quiz.bank.*` y textos de error `error.quiz.*`);
  - el enlace «Banco de preguntas» en el menú «Gestionar» del curso, para `course:update`.
- Test: `*.test.tsx` junto a cada componente, con vitest-axe.

**Interfaces:**
- Consumes los endpoints de las Tareas 5 y 6.
- Produces:
  - `useBankCategories(courseId)`;
  - `useQuestions(courseId, filter)`;
  - `useQuestion(courseId, id)`;
  - `useSaveQuestion`, `useArchiveQuestion`, `useImportPreview`, `useImportConfirm`, `useCopyQuestions`;
  - `quizErrorMessage(code)`.
- Editores por tipo:
  - los textos usan el subconjunto Markdown, con una vista previa renderizada por `frontend/src/lib/site/markdown.tsx`;
  - cada opción lleva su fracción, elegida en una lista con los valores de Moodle (100, 90, 83,33333, 80, 75, 70, 66,66667, 60, 50, 40, 33,33333, 30, 25, 20, 16,66667, 14,28571, 12,5, 11,11111, 10, 5, 0 y sus negativos);
  - las imágenes se suben como en la tarea;
  - si `usedInQuizzesWithAttempts` no está vacío, el editor avisa y ofrece «Guardar como pregunta nueva».

- [ ] **Step 1: Write the failing tests.**
  - `question-editor.test.tsx`:
    - cada tipo crea su `data` esperado;
    - la validación «una opción al 100 %»;
    - el aviso de uso con intentos;
    - axe.
  - `import-dialog.test.tsx`: la vista previa muestra los recuentos por tipo, las omitidas con su motivo y las simplificadas, y luego se confirma.
  - `copy-dialog.test.tsx`.
  - `bank-view.test.tsx`: el filtro por tipo y el borrado que archiva («Se archivó porque la usa un cuestionario»).
- [ ] **Step 2: Run** `cd frontend && pnpm vitest run src/app/tenant/\(app\)/courses/\[id\]/questions src/lib/quiz` — Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** lo mismo, más `pnpm typecheck && pnpm lint` — Expected: PASS.
- [ ] **Step 5: Commit** `feat(cuestionarios): banco de preguntas en el frontend con importación y copia`

### Task 12: Frontend: crear y editar el cuestionario, y el panel del aula

**Files:**
- Create:
  - en `frontend/src/app/tenant/(app)/courses/[id]/content/`: `add-quiz-dialog.tsx`, `quiz-panel.tsx` (estudiante y personal), `quiz-settings-form.tsx`, `quiz-structure-editor.tsx` y `quiz-overrides.tsx`.
- Modify:
  - `add-menu.tsx` («Cuestionario» en el menú «Agregar» de cada bloque);
  - `item-content.tsx:49` (`QUIZ` → `LazyQuizPanel`);
  - `item-row.tsx:132`;
  - `item-meta.tsx:15` (el icono de `QUIZ`);
  - `lazy.tsx`;
  - `block-list.tsx:78`: el texto vacío de «Evaluación», que pasa a «Agrega aquí la evaluación: una tarea o un cuestionario.», con su equivalente en inglés;
  - los mensajes es/en.
- Test: `*.test.tsx` de cada archivo nuevo, más `frontend/scripts/check-bundle.mjs` vía `pnpm build`.

**Interfaces:**
- Consumes los endpoints de las Tareas 7 y 8 (`GET /me`, `POST /attempts`, `POST /preview`).
- Produces `useQuiz`, `useSaveQuiz`, `useStructure`, `useSaveStructure`, `useOverrides` y `useQuizMe` en `lib/quiz/hooks.ts`.
- El panel del personal tiene tres pestañas: «Configuración», «Preguntas» y «Resultados». «Resultados» monta lazy el componente de la Tarea 14.
- El estudiante ve los datos de `GET /me` y el botón «Comenzar» o «Continuar».
  - Si hay límite de tiempo, antes de empezar aparece un diálogo de confirmación con «El tiempo corre aunque cierres la ventana».
  - Si hay clave, aparece el campo de clave.
  - Al empezar se navega a la ruta del intento (Tarea 13).
- «Nota solo después del cierre» queda desactivada sin fecha de cierre y lo explica.
- La estructura bloqueada muestra por qué y enlaza a «Recalificar».

- [ ] **Step 1: Write the failing tests.**
  - `add-quiz-dialog.test.tsx`: crea en el bloque elegido y propone «Evaluación».
  - `quiz-settings-form.test.tsx`: la regla de la nota después del cierre; las fechas invertidas.
  - `quiz-structure-editor.test.tsx`:
    - añadir del banco y al azar;
    - saltos de página;
    - suma de puntos;
    - aviso de categoría corta;
    - estado bloqueado.
  - `quiz-panel.test.tsx`: los estados del estudiante (sin abrir, abierto, en curso, sin intentos, cerrado), el diálogo de tiempo y la clave.
  - `quiz-overrides.test.tsx`.
  - axe en todos.
- [ ] **Step 2: Run** `pnpm vitest run src/app/tenant/\(app\)/courses/\[id\]/content` — Expected: FAIL.
- [ ] **Step 3: Implement.** Todo lo nuevo de esta página va con `React.lazy`.
- [ ] **Step 4: Run** lo mismo, más `pnpm typecheck && pnpm lint && pnpm build` — Expected: PASS, con `/tenant/courses/[id]` dentro de su presupuesto (o con +1 KB comentado, según Global Constraints).
- [ ] **Step 5: Commit** `feat(cuestionarios): crear, configurar y armar el cuestionario; panel del aula`

### Task 13: Frontend: pantalla del intento y revisión

**Files:**
- Create:
  - en `frontend/src/app/tenant/(app)/courses/[id]/quizzes/[itemId]/attempt/[attemptId]/`: `page.tsx`, `attempt-view.tsx`, `question-renderers.tsx`, `nav-panel.tsx`, `timer.tsx`, `save-status.tsx` y `review-view.tsx`;
  - `frontend/src/lib/quiz/autosave.ts`.
- Test: los `*.test.tsx` junto a cada componente y `frontend/src/lib/quiz/autosave.test.ts`.

**Interfaces:**
- Consumes `GET /attempts/{id}`, `PUT .../answers/{position}`, `PUT .../flags/{position}` y `POST .../submit` (Tarea 8).
- Produces `createAutosave({attemptId, send, storage})`. Hace cuatro cosas:
  - espera 800 ms por pregunta;
  - incrementa `seq` por pregunta;
  - guarda en `localStorage` (clave `quiz:<attemptId>:<position>`) lo no confirmado y lo reintenta con espera creciente al volver la conexión;
  - ante 409 `QUIZ_STALE_ANSWER`, adopta la respuesta del servidor y emite `conflict`; ante 409 `QUIZ_ATTEMPT_CLOSED` o `COURSE_READ_ONLY`, vacía la cola y emite `closed`.
- **Contador:** `offset = serverNow − Date.now()` al cargar; tiempo que queda = `deadlineAt − (Date.now() + offset)`. Anuncios en `aria-live="polite"` a los 5 minutos y a 1 minuto; a 0, envía y muestra la revisión.
- **Renderizadores por tipo:**
  - opción única → `radio`;
  - varias respuestas → `checkbox`;
  - verdadero o falso → `radio`;
  - respuesta corta y numérica → `input` (la numérica con `inputMode="decimal"`);
  - emparejar → un `select` por enunciado;
  - ordenar → lista con botones «Subir» y «Bajar» accesibles por teclado (sin arrastrar);
  - ensayo → `textarea` con contador de palabras;
  - descripción → solo el texto.
- **Panel de navegación:** respondida, sin responder y marcada, con texto y no solo con color. A 320 px se pliega y el contador queda fijo arriba.
- **Terminar:** resumen con las preguntas sin responder y confirmación.

- [ ] **Step 1: Write the failing tests.**
  - `autosave.test.ts`:
    - la espera;
    - el `seq` creciente;
    - sin red, encola en `localStorage` y reenvía;
    - el conflicto adopta la respuesta del servidor (Review Focus 1);
    - `closed` vacía la cola (Review Focus 3).
  - `timer.test.tsx`:
    - con el reloj del dispositivo ±10 min respecto de `serverNow`, muestra el tiempo correcto (Review Focus 2);
    - anuncios a los 5 y a 1 minuto;
    - a 0 llama a enviar.
  - `question-renderers.test.tsx`: cada tipo produce su `Response` y es usable con teclado.
  - `attempt-view.test.tsx`:
    - las páginas;
    - marcar;
    - el resumen de terminar;
    - el aviso «Sin guardar»;
    - el mensaje de intento enviado por tiempo.
  - `review-view.test.tsx`: muestra solo lo que permite la revisión recibida.
  - axe en todos.
- [ ] **Step 2: Run** `pnpm vitest run src/app/tenant/\(app\)/courses/\[id\]/quizzes src/lib/quiz` — Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** lo mismo, más `pnpm typecheck && pnpm lint && pnpm build` — Expected: PASS; la ruta nueva ≤ 300 KB.
- [ ] **Step 5: Commit** `feat(cuestionarios): pantalla del intento con autoguardado, contador del servidor y revisión`

### Task 14: Frontend: resultados, calificar, recalificar, calificador y calendario

**Files:**
- Create:
  - en `frontend/src/app/tenant/(app)/courses/[id]/content/`: `quiz-results.tsx`, `quiz-grade-essays.tsx`, `quiz-regrade-dialog.tsx` y `quiz-stats.tsx`.
- Modify:
  - `frontend/src/lib/calendar/types.ts:137` (`kind` con `'QUIZ'`) y `calendar/deadline-card.tsx`;
  - en la cuadrícula del calificador (`courses/[id]/grades/grade-grid.tsx`) y en «Mis notas», el tipo de columna (icono y enlace al cuestionario) y «Oculta hasta el cierre» en la columna con `marksVisible=false`;
  - en `close-block-dialog.tsx`, la lista `open` del 409 `GRADEBOOK_OPEN_ACTIVITIES`;
  - mensajes es/en.
- Test: los `*.test.tsx` correspondientes.

**Interfaces:**
- Consumes los endpoints de la Tarea 10 y la vista del calificador con `kind`, `marksVisible` y `open` (Tarea 1).
- **Resultados:** tabla de intentos con filtros por paralelo y estado; enlace a cada intento; «Calificar ensayos» (por pregunta o por intento, con puntos y comentario); estadísticas por pregunta; «Recalificar» desde una fila de pregunta; «Exportar CSV».
- **«Recalificar»:**
  - muestra la vista previa: «12 cambian, 3 bajan, 2 no cambian: calificadas a mano»;
  - si es incompatible, explica el motivo y no deja confirmar.

- [ ] **Step 1: Write the failing tests.**
  - `quiz-results.test.tsx`: los filtros y la paginación.
  - `quiz-grade-essays.test.tsx`: los puntos fuera de rango; el guardado pasa a calificado.
  - `quiz-regrade-dialog.test.tsx`: la vista previa y el estado incompatible.
  - `quiz-stats.test.tsx`.
  - `close-block-dialog.test.tsx`: lista los cuestionarios abiertos con su fecha.
  - `grade-grid.test.tsx`: la columna `QUIZ` y la marca «Oculta hasta el cierre».
  - `deadline-card.test.tsx`: el tipo `QUIZ`.
  - axe.
- [ ] **Step 2: Run** `pnpm vitest run src/app/tenant/\(app\)/courses/\[id\] src/lib/calendar` — Expected: FAIL.
- [ ] **Step 3: Implement** (lazy dentro del panel del cuestionario).
- [ ] **Step 4: Run** lo mismo, más `pnpm typecheck && pnpm lint && pnpm build` — Expected: PASS.
- [ ] **Step 5: Commit** `feat(cuestionarios): resultados, calificar ensayos, recalificar y columnas en el calificador`

### Task 15: E2E, 320 px, runbook, changelog y memoria

**Files:**
- Create:
  - `frontend/e2e/quiz.spec.ts`;
  - `frontend/e2e/fixtures/quiz/{banco.gift,banco.xml}`, con todos los tipos soportados, uno no soportado y una imagen.
- Modify:
  - `frontend/e2e/mobile-reflow.spec.ts` (banco, editor, panel, intento, revisión y resultados a 320 px);
  - `frontend/e2e/support/course-fixtures.ts` (crear un cuestionario por API);
  - `docs/deploy.md` (§46 «Cuestionarios (V56)»: orden de despliegue, humos con sesión, vuelta atrás y límites conocidos);
  - `CHANGELOG.md` («Sin publicar»);
  - `memory/context/estado-actual.md`, `memory/tasks/backlog.md` (lo de spec §13) y `memory/knowledge/aprendizajes.md`.
- Test: los e2e.

**Interfaces:**
- Consumes todo lo anterior.
- **§46 debe incluir:**
  - **Vuelta atrás:** la versión anterior no conoce `QUIZ`, y los ítems `QUIZ` existentes harían fallar la vista del material. Antes de volver atrás, borrar los ítems `QUIZ` (SQL con recuento, solo con el rol dueño, con la app detenida) o aceptar el riesgo. Hay que decir cuál.
  - **★ Decisiones visibles para las instituciones:** no se cierra un trimestre con un cuestionario abierto; editar una pregunta a mitad de examen; la nota oculta hasta el cierre.
  - **Humos con sesión:** importar un GIFT, rendir un examen con tiempo, calificar un ensayo, recalificar, ver la nota en el calificador y cerrar un bloque.

- [ ] **Step 1: Write the e2e.** `quiz.spec.ts` sigue el flujo de spec §15:
  1. El docente importa `banco.gift` (vista previa con una omitida), crea un cuestionario en «Evaluación» con 3 fijas y 2 al azar, 2 minutos de límite, 2 intentos y «nota después del cierre», y lo publica.
  2. El estudiante empieza y responde; recarga a mitad y conserva sus respuestas; marca una pregunta; deja que el tiempo venza (con un límite de 1 minuto en una excepción) y ve «Enviado por tiempo».
  3. El docente califica el ensayo; la columna aparece en el calificador y «Mis notas» no la muestra hasta el cierre. Con el cierre adelantado por API, la muestra.
  4. Se recalifica una pregunta corregida, con vista previa y aplicación.
  5. Cerrar el bloque se rechaza mientras hay una excepción abierta.
  6. axe en cada pantalla.
- [ ] **Step 2: Run** con un backend de la rama sobre una base desechable (compose propio, sin tocar `aulasvirtuales-dev`; ver Task 14 de E1 y `frontend/README.md`): `PATH=/Users/juanpabloparedesmunoz/.nvm/versions/node/v24.14.0/bin:$PATH pnpm exec playwright test e2e/quiz.spec.ts e2e/mobile-reflow.spec.ts` — Expected: PASS en `chromium` y `mobile`.
- [ ] **Step 3: Run** la e2e completa — Expected: sin fallos nuevos. Las fallas ajenas que pasan solas se anotan en el informe.
- [ ] **Step 4: Escribir** §46, el changelog y la memoria (con wikilinks y propiedades `tipo`, `estado`, `fecha`, `tags`).
- [ ] **Step 5: Commit** `test(cuestionarios): e2e, 320 px; docs: runbook §46, changelog y memoria`

## Decisiones de planificación (★ = las ve una persona)

1. ★ **Enunciado en Markdown restringido, más hasta 5 imágenes.** El editor de páginas que la spec daba por existente no existe (`PAGE` aún no se crea). Al importar, el HTML de Moodle se simplifica: las tablas y los estilos pasan a texto, y el informe lo marca como «simplificada». Coste si es incorrecta: preguntas con tablas o fórmulas se ven planas hasta que haya un editor de texto con formato.
2. **El puerto vive en un módulo nuevo `grading`, solo API.** Así ni `gradebook` ni `certificate` dependen de las actividades, y las actividades no dependen del calificador. Coste si es incorrecta: un módulo más en el mapa de Modulith.
3. **Las tareas conservan exactamente su comportamiento de E1** (`marksVisible=true`, `openUntil=null`). Las pruebas de E1 no cambian sus aserciones.
4. **Sin dependencias nuevas:** StAX del JDK para XML (con XXE desactivado) y un analizador de GIFT propio.
5. ★ **«Quiz.graded» no avisa la corrección automática al enviar,** porque la persona ya ve su resultado. Solo avisa la calificación manual y la recalificación.
6. **Ordenar se responde con botones «Subir» y «Bajar»**, sin arrastrar, por accesibilidad y por 320 px. Arrastrar queda en el backlog.
7. ★ **Las fracciones de las opciones se eligen de la lista de valores de Moodle**, no se escriben a mano, para que la importación y la edición coincidan.
