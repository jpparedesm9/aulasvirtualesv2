---
tipo: conocimiento
estado: vigente
fecha: 2026-10-06
tags: [moodle, moodle5, evaluacion, postgresql, modelo-datos, propuesta]
---

# Propuesta — Modelo de evaluación simplificado para PostgreSQL (inspirado en Moodle 5.0)

Síntesis del área de evaluación de [[moodle-00-mapa]]: [[moodle-libro-calificaciones]], [[moodle-calificacion-avanzada-reportes]], [[moodle-banco-preguntas]], [[moodle-motor-preguntas]], [[moodle-cuestionario]], [[moodle-tareas]], [[moodle-otras-actividades-evaluativas]].

> [!note] Es una **propuesta de diseño**, no código de Moodle. Los nombres de tablas son nuevos (esquema `assessment`, `gradebook`, `qbank`). Se indica de qué tabla Moodle deriva cada una.

## 1. Principios heredados de Moodle (lo que SÍ se conserva)

1. **Fuente de verdad en el módulo; el libro es proyección** (`grade_update()`): cada actividad guarda lo suyo y publica notas con clave natural `(course, source_type, source_id, item_number)`.
2. **Preguntas versionadas e inmutables**: identidad (`question_bank_entries`) + versión (`question_versions` -> `question`); los usos referencian `(entry, version|NULL)`; los intentos fijan la versión.
3. **Intento = log de eventos** (`question_attempt_steps` append-only): estado actual = último evento; permite regrade, revisión histórica y auditoría.
4. **Comportamiento separado del tipo de pregunta**: *cuándo y cómo* se califica (diferido, interactivo, adaptativo, manual) vs *qué es correcto*.
5. **Libro con raw/final/overridden/locked/hidden** y agregación jerárquica con `needsupdate` (aquí: cola de recálculo).
6. **Historial de notas** append-only (`grade_grades_history`).
7. **Rúbricas** como método de calificación genérico por `grading_area`.

Lo que se simplifica: tablas `qtype_*_options` -> `jsonb`; EAV `question_attempt_step_data` -> `jsonb`; enteros `0/timestamp` -> `timestamptz NULL`; contextos Moodle -> `course_id` + ACL por recurso.

## 2. ERD — Libro de calificaciones

```mermaid
erDiagram
  courses ||--o{ grade_categories : tiene
  grade_categories ||--o{ grade_categories : parent
  grade_categories ||--o{ grade_items : categoria
  grade_items ||--o{ grade_entries : celdas
  users ||--o{ grade_entries : usuario
  grade_scales ||--o{ grade_items : escala
  grade_entries ||--o{ grade_entry_history : "append-only"
  grade_items {
    uuid id PK
    uuid course_id FK
    uuid category_id FK
    text item_type "ACTIVITY|MANUAL|CATEGORY|COURSE"
    text source_type "QUIZ|ASSIGN|WORKSHOP|..."
    uuid source_id
    int  item_number
    text name
    text grade_type "VALUE|SCALE|TEXT|NONE"
    numeric grade_min
    numeric grade_max
    numeric grade_pass
    uuid scale_id
    numeric weight
    numeric extra_credit_weight
    text formula
    timestamptz hidden_until
    boolean hidden
    timestamptz locked_at
    boolean needs_regrade
  }
  grade_entries {
    uuid id PK
    uuid item_id FK
    uuid user_id FK
    numeric raw_grade
    numeric penalty_amount
    numeric final_grade
    timestamptz overridden_at
    timestamptz excluded_at
    timestamptz locked_at
    text aggregation_status "USED|DROPPED|NO_VALUE"
    numeric aggregation_weight
    text feedback
  }
```

```sql
CREATE TABLE grade_categories (
  id uuid PRIMARY KEY, course_id uuid NOT NULL REFERENCES courses,
  parent_id uuid REFERENCES grade_categories, path ltree NOT NULL,
  name text NOT NULL,
  aggregation text NOT NULL DEFAULT 'SUM_NATURAL'
    CHECK (aggregation IN ('MEAN','WEIGHTED_MEAN','SUM_NATURAL','MEDIAN','MIN','MAX','MODE','EXTRA_CREDIT_MEAN')),
  drop_lowest int NOT NULL DEFAULT 0, keep_highest int NOT NULL DEFAULT 0,
  aggregate_only_graded boolean NOT NULL DEFAULT true
);

CREATE TABLE grade_items (
  id uuid PRIMARY KEY, course_id uuid NOT NULL, category_id uuid REFERENCES grade_categories,
  item_type text NOT NULL, source_type text, source_id uuid, item_number int NOT NULL DEFAULT 0,
  name text NOT NULL, grade_type text NOT NULL DEFAULT 'VALUE',
  grade_min numeric(12,5) NOT NULL DEFAULT 0, grade_max numeric(12,5) NOT NULL DEFAULT 100,
  grade_pass numeric(12,5), scale_id uuid, weight numeric(8,5) NOT NULL DEFAULT 0,
  formula text, hidden boolean NOT NULL DEFAULT false, hidden_until timestamptz,
  locked_at timestamptz, needs_regrade boolean NOT NULL DEFAULT true,
  UNIQUE NULLS NOT DISTINCT (course_id, item_type, source_type, source_id, item_number)
);

CREATE TABLE grade_entries (
  id uuid PRIMARY KEY, item_id uuid NOT NULL REFERENCES grade_items ON DELETE CASCADE,
  user_id uuid NOT NULL, raw_grade numeric(12,5), penalty_amount numeric(12,5) NOT NULL DEFAULT 0,
  final_grade numeric(12,5), overridden_at timestamptz, excluded_at timestamptz, locked_at timestamptz,
  aggregation_status text, aggregation_weight numeric(8,5), feedback text,
  updated_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE (user_id, item_id)
);
CREATE INDEX ON grade_entries (item_id) INCLUDE (user_id, final_grade);

-- Historial append-only (alimentado por trigger o EntityListener)
CREATE TABLE grade_entry_history (
  id bigserial PRIMARY KEY, entry_id uuid NOT NULL, item_id uuid NOT NULL, user_id uuid NOT NULL,
  action text NOT NULL, source text NOT NULL, actor_id uuid,
  old_values jsonb, new_values jsonb, at timestamptz NOT NULL DEFAULT now()
);
```

- Mapeo Moodle: `grade_items`, `grade_grades`, `grade_categories`, `grade_*_history` ([[moodle-libro-calificaciones]]).
- Recalculo: `grade_items.needs_regrade` + cola `regrade_queue(course_id, user_id NULL, requested_at)`; worker recorre el árbol por `path` desde hojas a raíz.
- Escalas: `grade_scales(id, course_id NULL, name, values text[])`; letras: `grade_letters(scope_type, scope_id, lower_boundary, letter)`.

## 3. ERD — Banco de preguntas y cuestionario (versionado + event log)

```mermaid
erDiagram
  question_banks ||--o{ question_categories : contiene
  question_categories ||--o{ question_categories : parent
  question_categories ||--o{ question_entries : categoria
  question_entries ||--o{ question_versions : versiones
  quizzes ||--o{ quiz_slots : slots
  quizzes ||--o{ quiz_sections : secciones
  quiz_slots ||--o| question_usage_refs : "pregunta fija"
  quiz_slots ||--o| question_set_filters : "aleatoria"
  question_usage_refs }o--|| question_entries : "entry + version?"
  quizzes ||--o{ quiz_attempts : intentos
  quiz_attempts ||--o{ question_attempts : "por slot"
  question_attempts }o--|| question_versions : "version fija"
  question_attempts ||--o{ question_attempt_steps : "event log"
  quizzes ||--o{ quiz_overrides : excepciones
  quizzes ||--o{ quiz_access_rules : politicas
```

```sql
-- Banco ---------------------------------------------------------------
CREATE TABLE question_banks (id uuid PRIMARY KEY, course_id uuid, name text NOT NULL,
  scope text NOT NULL DEFAULT 'COURSE' CHECK (scope IN ('COURSE','SHARED','ACTIVITY_PRIVATE')));

CREATE TABLE question_categories (id uuid PRIMARY KEY, bank_id uuid NOT NULL REFERENCES question_banks,
  parent_id uuid REFERENCES question_categories, name text NOT NULL, idnumber text);

CREATE TABLE question_entries (            -- identidad estable (question_bank_entries)
  id uuid PRIMARY KEY, category_id uuid NOT NULL REFERENCES question_categories,
  idnumber text, owner_id uuid, next_version int NOT NULL DEFAULT 1,
  UNIQUE (category_id, idnumber)
);

CREATE TABLE question_versions (           -- question_versions + question
  id uuid PRIMARY KEY, entry_id uuid NOT NULL REFERENCES question_entries ON DELETE CASCADE,
  version int NOT NULL, status text NOT NULL DEFAULT 'DRAFT' CHECK (status IN ('DRAFT','READY','HIDDEN')),
  qtype text NOT NULL, name text NOT NULL, default_mark numeric(8,3) NOT NULL DEFAULT 1,
  penalty numeric(5,4) NOT NULL DEFAULT 0.3333333,
  content jsonb NOT NULL,                  -- texto, opciones/answers[{text,fraction,feedback}], hints[], config del qtype
  tags text[] NOT NULL DEFAULT '{}',
  created_by uuid, created_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE (entry_id, version)
);
CREATE INDEX question_versions_ready_idx ON question_versions (entry_id, version DESC) WHERE status = 'READY';
CREATE INDEX question_versions_content_gin ON question_versions USING gin (content jsonb_path_ops);

-- Usos ---------------------------------------------------------------
CREATE TABLE question_usage_refs (         -- question_references
  id uuid PRIMARY KEY, component text NOT NULL, area text NOT NULL, item_id uuid NOT NULL,
  entry_id uuid NOT NULL REFERENCES question_entries, version int,          -- NULL = última READY
  UNIQUE (component, area, item_id)
);
CREATE TABLE question_set_filters (        -- question_set_references (aleatorias)
  id uuid PRIMARY KEY, component text NOT NULL, area text NOT NULL, item_id uuid NOT NULL,
  bank_id uuid NOT NULL REFERENCES question_banks, filter jsonb NOT NULL,   -- {category:[..],subcategories:true,tags:[..]}
  UNIQUE (component, area, item_id)
);

-- Cuestionario ------------------------------------------------------------
CREATE TABLE quizzes (id uuid PRIMARY KEY, course_id uuid NOT NULL, name text NOT NULL,
  open_at timestamptz, close_at timestamptz, time_limit_sec int,
  overdue_handling text NOT NULL DEFAULT 'AUTOSUBMIT', grace_sec int NOT NULL DEFAULT 0,
  max_attempts int NOT NULL DEFAULT 0, grade_method text NOT NULL DEFAULT 'HIGHEST',
  max_grade numeric(10,5) NOT NULL DEFAULT 10, sum_marks numeric(10,5) NOT NULL DEFAULT 0,
  preferred_behaviour text NOT NULL DEFAULT 'deferredfeedback', nav_method text NOT NULL DEFAULT 'FREE',
  review_options jsonb NOT NULL DEFAULT '{}',   -- por fase DURING/IMMEDIATELY_AFTER/LATER_WHILE_OPEN/AFTER_CLOSE
  access_rules jsonb NOT NULL DEFAULT '[]');    -- password, ip, delay, seb, offline...
CREATE TABLE quiz_sections (id uuid PRIMARY KEY, quiz_id uuid REFERENCES quizzes, first_slot int, heading text, shuffle boolean);
CREATE TABLE quiz_slots (id uuid PRIMARY KEY, quiz_id uuid REFERENCES quizzes, slot int NOT NULL, page int NOT NULL,
  max_mark numeric(8,3) NOT NULL, require_previous boolean DEFAULT false, UNIQUE (quiz_id, slot));
CREATE TABLE quiz_overrides (id uuid PRIMARY KEY, quiz_id uuid REFERENCES quizzes, user_id uuid, group_id uuid,
  open_at timestamptz, close_at timestamptz, time_limit_sec int, max_attempts int);

CREATE TABLE quiz_attempts (
  id uuid PRIMARY KEY, quiz_id uuid NOT NULL REFERENCES quizzes, user_id uuid NOT NULL,
  attempt_no int NOT NULL, state text NOT NULL CHECK (state IN ('NOT_STARTED','IN_PROGRESS','OVERDUE','SUBMITTED','FINISHED','ABANDONED')),
  layout jsonb NOT NULL,                      -- [[slot,slot],[slot]] por página
  started_at timestamptz, submitted_at timestamptz, deadline_at timestamptz, next_check_at timestamptz,
  sum_marks numeric(10,5), is_preview boolean NOT NULL DEFAULT false,
  UNIQUE (quiz_id, user_id, attempt_no)
);
CREATE INDEX ON quiz_attempts (next_check_at) WHERE next_check_at IS NOT NULL;

-- Motor: intento por pregunta + log de pasos ------------------------------
CREATE TABLE question_attempts (
  id uuid PRIMARY KEY, quiz_attempt_id uuid NOT NULL REFERENCES quiz_attempts ON DELETE CASCADE,
  slot int NOT NULL, question_version_id uuid NOT NULL REFERENCES question_versions,
  behaviour text NOT NULL, variant int NOT NULL DEFAULT 1, max_mark numeric(8,3) NOT NULL,
  min_fraction numeric(6,4) NOT NULL DEFAULT 0, max_fraction numeric(6,4) NOT NULL DEFAULT 1,
  flagged boolean NOT NULL DEFAULT false,
  question_summary text, right_answer text, response_summary text,       -- snapshots para informes
  UNIQUE (quiz_attempt_id, slot)
);
CREATE TABLE question_attempt_steps (
  id bigserial PRIMARY KEY, question_attempt_id uuid NOT NULL REFERENCES question_attempts ON DELETE CASCADE,
  seq int NOT NULL, state text NOT NULL,              -- todo|invalid|complete|needsgrading|gaveup|gradedright|...|mangr*
  fraction numeric(6,4), created_at timestamptz NOT NULL DEFAULT now(), actor_id uuid,
  data jsonb NOT NULL DEFAULT '{}',                   -- {"response":{...},"behaviour":{"submit":1},"cache":{"order":[3,1,2]}}
  UNIQUE (question_attempt_id, seq)
);
```

Mapeos Moodle: `quiz`, `quiz_slots`, `quiz_sections`, `quiz_attempts` ([[moodle-cuestionario]]); `question_usages` se **elimina** (el `quiz_attempt` ya es el contenedor; si otras actividades usan preguntas, introducir `question_usages(id, component, ref_id)` genérico); `question_attempts`, `question_attempt_steps` ([[moodle-motor-preguntas]]).

> [!tip] Vista de "estado actual"
> `CREATE VIEW question_attempt_current AS SELECT DISTINCT ON (question_attempt_id) * FROM question_attempt_steps ORDER BY question_attempt_id, seq DESC;` (o columna denormalizada `last_seq`). Mark = `fraction * max_mark`; `quiz_attempts.sum_marks = SUM(mark)`.

## 4. ERD — Tareas y rúbricas

```mermaid
erDiagram
  assignments ||--o{ submissions : "por participante+intento"
  assignments ||--o{ assignment_grades : notas
  assignments ||--o{ participant_flags : estado
  assignments ||--o{ assignment_plugin_config : config
  submissions ||--o{ submission_items : "texto/archivos"
  assignment_grades ||--o{ feedback_items : feedback
  assignment_grades ||--o| rubric_assessments : rubrica
  rubrics ||--o{ rubric_criteria : criterios
  rubric_criteria ||--o{ rubric_levels : niveles
  rubric_assessments ||--o{ rubric_assessment_items : filling
```

```sql
CREATE TABLE submissions (
  id uuid PRIMARY KEY, assignment_id uuid NOT NULL, participant_type text NOT NULL CHECK (participant_type IN ('USER','GROUP')),
  participant_id uuid NOT NULL, attempt_no int NOT NULL DEFAULT 0, latest boolean NOT NULL DEFAULT true,
  status text NOT NULL CHECK (status IN ('NEW','DRAFT','SUBMITTED','REOPENED')),
  started_at timestamptz, submitted_at timestamptz, UNIQUE (assignment_id, participant_type, participant_id, attempt_no));
CREATE UNIQUE INDEX one_latest ON submissions (assignment_id, participant_type, participant_id) WHERE latest;

CREATE TABLE assignment_grades (id uuid PRIMARY KEY, assignment_id uuid NOT NULL, user_id uuid NOT NULL, attempt_no int NOT NULL DEFAULT 0,
  grader_id uuid, grade numeric(10,5), penalty_pct numeric(6,3) NOT NULL DEFAULT 0,
  UNIQUE (assignment_id, user_id, attempt_no));
CREATE TABLE participant_flags (assignment_id uuid, user_id uuid, locked boolean DEFAULT false, extension_due_at timestamptz,
  workflow_state text NOT NULL DEFAULT 'NOT_MARKED', allocated_marker_id uuid, alias text, PRIMARY KEY (assignment_id, user_id));

CREATE TABLE rubrics (id uuid PRIMARY KEY, owner_scope text, owner_id uuid, name text, options jsonb, copied_from uuid);
CREATE TABLE rubric_criteria (id uuid PRIMARY KEY, rubric_id uuid REFERENCES rubrics, sort int, description text, max_score numeric);
CREATE TABLE rubric_levels (id uuid PRIMARY KEY, criterion_id uuid REFERENCES rubric_criteria, score numeric, definition text);
CREATE TABLE rubric_assessments (id uuid PRIMARY KEY, rubric_id uuid, target_type text, target_id uuid, rater_id uuid, computed_grade numeric, status text);
CREATE TABLE rubric_assessment_items (assessment_id uuid, criterion_id uuid, level_id uuid, score numeric, remark text, PRIMARY KEY (assessment_id, criterion_id));
```

## 5. Flujo recomendado (publicación al libro)

```mermaid
sequenceDiagram
  participant S as Estudiante (Next.js)
  participant Q as QuizService
  participant E as Question Engine
  participant W as Worker async
  participant G as GradebookService
  S->>Q: PUT autosave (seq, response)
  Q->>E: process_action -> nuevo step
  S->>Q: POST submit
  Q-->>S: 202 (estado SUBMITTED)
  Q->>W: evento QuizAttemptSubmitted
  W->>E: finish_all_questions + total
  W->>Q: estado FINISHED, sum_marks
  W->>G: publish(course, QUIZ, quizId, 0, [{user, raw}])
  G->>G: upsert grade_entries + historial
  G->>G: marca needs_regrade -> cola
```

## 6. Decisiones clave y alternativas

| Decisión | Moodle | Propuesta | Razón |
|---|---|---|---|
| Config por qtype | ~25 tablas `qtype_*` | `question_versions.content jsonb` + JSON Schema/Jackson polimórfico | Menos migraciones; versionado trivial |
| `step_data` | EAV | `jsonb` en el step | Menos joins; indexable |
| Marcas de tiempo | `int` 0/ts | `timestamptz NULL` | Semántica explícita |
| `question_usages` | tabla intermedia | eliminar (attempt es contenedor) | Simplicidad; reintroducir solo si otra actividad usa preguntas |
| Recalculo | flag `needsupdate` + todo el curso | cola por (curso, usuario) | Escala |
| Contextos | system/course/module | `course_id` + ACL por recurso | RBAC más simple en Spring Security |
| Historial | espejo por tabla | `*_history` con `jsonb` antes/después | Mantenimiento |
| Aleatorias | `question_set_references` JSON | `question_set_filters.filter jsonb` | Igual idea, validada por esquema |

## Lecciones para la nueva plataforma

- Empezar con **Flyway** y las tablas de §2-§4 como migración inicial; todo `jsonb` con validación en servicio (Bean Validation + JSON Schema) y `CHECK` para enums.
- Mapear el dominio con **agregados DDD**: `QuestionEntry` (versiones como colección interna), `QuizAttempt` (question attempts + steps), `GradeItem`, `Assignment`/`Submission`; los steps se insertan por `INSERT` (nunca `UPDATE`).
- Usar **outbox + eventos de dominio** (`QuizAttemptFinished`, `SubmissionGraded`, `WorkshopGradesAggregated`) para publicar al libro; idempotencia por `(source_type, source_id, item_number, user_id)`.
- Particionar `question_attempt_steps` y `grade_entry_history` por rango temporal (o por `quiz_id` hash) cuando el volumen crezca; índices parciales para "intentos vivos" (`state IN ('IN_PROGRESS','OVERDUE')`).
- **Expose APIs** pensadas para Next.js: `GET /quizzes/{id}/attempts/{aid}` devuelve el DTO ya filtrado por fase de revisión; `GET /gradebook/courses/{id}/grader?cursor=` pagina por usuario; `PATCH /grades/bulk`.
- Reproducir los **tests de regresión conceptuales** de Moodle (regrade, penalización, aleatorias sin repetición, versión anclada) como pruebas de integración con Testcontainers.

## Rutas clave en el código

- Libro: `lib/gradelib.php`, `lib/grade/grade_item.php`, `lib/grade/grade_category.php`, `lib/db/install.xml` (`grade_*`).
- Preguntas: `lib/db/install.xml` (`question*`), `question/type/questiontypebase.php`, `question/classes/versions.php`, `question/engine/*`.
- Quiz: `mod/quiz/db/install.xml`, `mod/quiz/classes/quiz_attempt.php`, `grade_calculator.php`, `question/bank/qbank_helper.php`.
- Tareas: `mod/assign/db/install.xml`, `mod/assign/locallib.php`.
- Rúbricas: `grade/grading/form/rubric/db/install.xml`, `lib/db/install.xml` (`grading_*`).
