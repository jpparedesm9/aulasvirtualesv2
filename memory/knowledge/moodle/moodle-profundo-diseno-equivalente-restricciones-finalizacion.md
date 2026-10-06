---
tipo: conocimiento
estado: vigente
fecha: 2026-10-06
tags: [moodle, moodle5, profundo, diseno, postgresql, spring-boot, availability, finalizacion]
---

# Diseño equivalente para la nueva plataforma: restricciones de acceso + finalización

> [!info] Propósito
> Traduce lo aprendido en [[moodle-profundo-availability-motor-restricciones]] y [[moodle-profundo-finalizacion-motor-estados]] a un diseño para **Spring Boot + PostgreSQL + Next.js**: máquinas de estado, esquema SQL, eventos de dominio, cálculo diferido/incremental y **15 casos de prueba dorados** derivados del código real de Moodle 5.0.11. Complementa [[moodle-sintesis-nueva-plataforma]] y el modelo de datos de [[moodle-evaluacion-modelo-postgresql]].

## 1. Principios de diseño (decisiones tomadas a partir del código de Moodle)

| # | Decisión | Por qué (hallazgo en Moodle) |
|---|---|---|
| D1 | El árbol de restricciones es **dato** (`jsonb`), la evaluación es **función pura** | `tree::check_available` no tiene estado; Moodle lo recalcula por petición |
| D2 | **Materializar** `item_access(user, item)` y **explicar** el motivo | Moodle no tiene caché de resultado y sus listados son aproximados (solo group/grouping/profile) |
| D3 | **Tabla de dependencias** (`availability_dependency`) | Moodle no detecta ciclos ni limpia hojas huérfanas; solo `completion_value_used` barre en memoria |
| D4 | Finalización de actividad = **estado persistido + resultado por regla** | `get_data` recalcula "otros datos" cada vez |
| D5 | Finalización de curso = **agregador declarativo** con histórico | Mezcla fija de 3 sub-agregaciones + global; monótona; `reaggregate` + cron |
| D6 | **Eventos de dominio + outbox**, siempre emitidos (con `bulk=true` si procede) | `isbulkupdate` de Moodle omite evento y agregación |
| D7 | Reglas dependientes del **tiempo** con `next_recheck_at` | `date`, `duration`, `completionexpected` no dependen de eventos |
| D8 | Semántica única y documentada para las divergencias de Moodle | `max` exclusivo; profile PHP vs SQL; bypass bajo NOT; FAIL como "no completada" |

## 2. Máquinas de estado

### 2.1 Acceso a un elemento (por usuario)

```mermaid
stateDiagram-v2
  [*] --> NOT_EVALUATED
  NOT_EVALUATED --> AVAILABLE: evaluate() true
  NOT_EVALUATED --> LOCKED_VISIBLE: false y hay nodos a mostrar (show=true)
  NOT_EVALUATED --> HIDDEN: false y totallyHide (show/showc=false)
  LOCKED_VISIBLE --> AVAILABLE: dependencia cumplida / fecha alcanzada
  HIDDEN --> LOCKED_VISIBLE: cambia el nodo que ocultaba
  HIDDEN --> AVAILABLE: se cumple todo
  AVAILABLE --> LOCKED_VISIBLE: cambio que invalida (revocar finalización, salir de grupo, until)
  AVAILABLE --> HIDDEN: idem con showc=false
  AVAILABLE --> BYPASS: permiso ignoreAvailability
  LOCKED_VISIBLE --> BYPASS: permiso
  HIDDEN --> BYPASS: permiso
```

`BYPASS` no es un estado almacenado sino un **atributo derivado** (`can_bypass`) para el rol; se calcula al consultar, no se materializa por usuario-con-permiso (evita millones de filas para docentes).

### 2.2 Finalización de actividad (por usuario × actividad)

```mermaid
stateDiagram-v2
  [*] --> INCOMPLETE
  INCOMPLETE --> COMPLETE: todas las reglas OK, sin nota de aprobado exigible
  INCOMPLETE --> COMPLETE_PASS: reglas OK + nota >= gradepass
  INCOMPLETE --> COMPLETE_FAIL: reglas OK + nota < gradepass (item visible)
  COMPLETE_FAIL --> COMPLETE_PASS: recalificación aprobada
  COMPLETE_PASS --> COMPLETE_FAIL: recalificación suspensa
  COMPLETE --> INCOMPLETE: regla deja de cumplirse (borrar post, quitar nota)
  COMPLETE_PASS --> INCOMPLETE: idem
  COMPLETE_FAIL --> INCOMPLETE: idem
  INCOMPLETE --> OVERRIDDEN_COMPLETE: docente fuerza COMPLETE
  OVERRIDDEN_COMPLETE --> OVERRIDDEN_COMPLETE: recálculos automáticos IGNORADOS
  OVERRIDDEN_COMPLETE --> INCOMPLETE: docente fuerza INCOMPLETE (override=INCOMPLETE sigue siendo recalculable)
  COMPLETE --> INCOMPLETE: modo MANUAL, alumno desmarca
  INCOMPLETE --> COMPLETE: modo MANUAL, alumno marca
```

Se modela `OVERRIDDEN_COMPLETE` como `state=COMPLETE` + `overridden_by IS NOT NULL` (igual que Moodle) para no multiplicar estados.

### 2.3 Finalización de curso (por usuario × curso)

```mermaid
stateDiagram-v2
  [*] --> NOT_TRACKED
  NOT_TRACKED --> ENROLLED: matrícula activa con rol evaluable
  ENROLLED --> IN_PROGRESS: primer criterio cumplido
  IN_PROGRESS --> PENDING_AGGREGATION: criterio cumplido (reaggregate_requested_at)
  ENROLLED --> PENDING_AGGREGATION: tick de tiempo / alta
  PENDING_AGGREGATION --> IN_PROGRESS: agregación = false
  PENDING_AGGREGATION --> COMPLETED: agregación = true (completed_at = max(criterion.completed_at))
  COMPLETED --> COMPLETED: monótono, no se recalcula
  COMPLETED --> ENROLLED: reset administrativo (archiva histórico)
  COMPLETED --> REVOKED: evento explícito (decisión nueva)
```

## 3. Esquema PostgreSQL

```sql
-- 3.1 Restricciones --------------------------------------------------------
-- content_item(id, course_id, section_id, kind, visible, group_mode, grouping_id, completion_mode, ...) ya existe en el modelo de curso.
ALTER TABLE content_item
  ADD COLUMN availability          jsonb,              -- árbol {op,c,show|showc}; NULL = sin restricción
  ADD COLUMN availability_version  int NOT NULL DEFAULT 1;   -- versión del esquema del JSON
ALTER TABLE course_section
  ADD COLUMN availability          jsonb;

-- Hojas aplanadas: permite detectar ciclos, reevaluar por evento y avisar "esta actividad es dependencia".
CREATE TABLE availability_dependency (
  id           bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  owner_type   text   NOT NULL CHECK (owner_type IN ('ITEM','SECTION')),
  owner_id     bigint NOT NULL,
  kind         text   NOT NULL CHECK (kind IN ('DATE','GRADE','COMPLETION','GROUP','GROUPING','PROFILE')),
  ref_id       bigint,               -- grade_item_id | content_item_id | group_id | grouping_id | NULL
  ref_key      text,                 -- campo de perfil, o 'PREVIOUS' para cm=-1
  fires_at     timestamptz           -- solo DATE: instante de cambio de verdad
);
-- Unicidad con expresiones (no permitidas dentro de PRIMARY KEY): índice único aparte.
CREATE UNIQUE INDEX availability_dependency_uq ON availability_dependency
  (owner_type, owner_id, kind, coalesce(ref_id,0), coalesce(ref_key,''), coalesce(fires_at,'epoch'::timestamptz));
CREATE INDEX ON availability_dependency (kind, ref_id);          -- "¿quién depende de X?"
CREATE INDEX ON availability_dependency (fires_at) WHERE kind = 'DATE';

-- Resultado materializado (solo para usuarios SIN bypass). Una fila por (usuario, elemento restringido).
CREATE TABLE item_access (
  user_id        bigint NOT NULL,
  owner_type     text   NOT NULL,
  owner_id       bigint NOT NULL,
  status         text   NOT NULL CHECK (status IN ('AVAILABLE','LOCKED_VISIBLE','HIDDEN')),
  reason         jsonb,             -- [{nodeId, kind, params, negated}] nodos a explicar (equivale a result::shownodes)
  input_hash     bigint NOT NULL,   -- hash de entradas usadas (para saltar reevaluaciones inútiles)
  evaluated_at   timestamptz NOT NULL DEFAULT now(),
  next_recheck_at timestamptz,      -- próxima fecha-límite relevante (DATE) o NULL
  PRIMARY KEY (user_id, owner_type, owner_id)
);
CREATE INDEX ON item_access (owner_type, owner_id, status);
CREATE INDEX ON item_access (next_recheck_at) WHERE next_recheck_at IS NOT NULL;

-- 3.2 Finalización de actividad -------------------------------------------
CREATE TABLE completion_rule_config (          -- 1:1 con content_item
  content_item_id   bigint PRIMARY KEY,
  tracking_mode     smallint NOT NULL CHECK (tracking_mode IN (0,1,2)),  -- NONE, MANUAL, AUTOMATIC
  require_view      boolean  NOT NULL DEFAULT false,
  require_grade     boolean  NOT NULL DEFAULT false,   -- completiongradeitemnumber != NULL
  require_pass      boolean  NOT NULL DEFAULT false,
  expected_at       timestamptz,
  custom_rules      jsonb    NOT NULL DEFAULT '{}'     -- {"posts":3,"replies":1} | {"minAttempts":2,"passOrExhaust":true}
);

CREATE TABLE activity_viewed (                 -- equivale a course_modules_viewed
  user_id bigint NOT NULL, content_item_id bigint NOT NULL,
  first_viewed_at timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (user_id, content_item_id)
);

CREATE TABLE activity_completion (             -- equivale a course_modules_completion
  user_id         bigint   NOT NULL,
  content_item_id bigint   NOT NULL,
  state           smallint NOT NULL CHECK (state IN (0,1,2,3)),     -- INCOMPLETE, COMPLETE, PASS, FAIL
  overridden_by   bigint,                                           -- usuario docente; NULL = automático
  updated_at      timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (user_id, content_item_id)
);
CREATE INDEX ON activity_completion (content_item_id) WHERE state <> 0;

CREATE TABLE activity_completion_rule_state ( -- NUEVO: explica qué regla falta (Moodle lo recalcula al vuelo)
  user_id bigint NOT NULL, content_item_id bigint NOT NULL,
  rule_code text NOT NULL,       -- VIEW, GRADE, PASSGRADE, forum.posts, quiz.minAttempts ...
  state smallint NOT NULL, evaluated_at timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (user_id, content_item_id, rule_code)
);

-- 3.3 Finalización de curso ------------------------------------------------
CREATE TABLE course_completion_criterion (
  id         bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  course_id  bigint NOT NULL,
  type       text   NOT NULL CHECK (type IN ('SELF','DATE','DURATION','ACTIVITY','GRADE','ROLE','COURSE')),  -- UNENROL omitido (inoperante en Moodle)
  group_code text   NOT NULL DEFAULT 'GENERAL',    -- subagregación: GENERAL | ACTIVITIES | ROLES | PREREQUISITES | libre
  ref_id     bigint,                               -- content_item_id | prerequisite course_id | role_id
  params     jsonb  NOT NULL DEFAULT '{}'          -- {"endAt":..} {"days":30} {"minGrade":70}
);
CREATE TABLE course_completion_aggregation (
  course_id  bigint NOT NULL,
  group_code text   NOT NULL,                      -- 'ROOT' para global
  method     text   NOT NULL CHECK (method IN ('ALL','ANY','AT_LEAST_N')),
  threshold  int,                                  -- para AT_LEAST_N (Moodle contempló fraction/unit pero no los implementó)
  PRIMARY KEY (course_id, group_code)
);
CREATE TABLE criterion_progress (                -- course_completion_crit_compl
  user_id bigint NOT NULL, criterion_id bigint NOT NULL,
  completed_at timestamptz NOT NULL, value numeric,        -- gradefinal / unenroled...
  PRIMARY KEY (user_id, criterion_id)
);
CREATE TABLE course_completion (                 -- course_completions
  user_id bigint NOT NULL, course_id bigint NOT NULL,
  enrolled_at timestamptz, started_at timestamptz, completed_at timestamptz,
  reaggregate_requested_at timestamptz,          -- equivale a reaggregate
  revoked_at timestamptz,
  PRIMARY KEY (user_id, course_id)
);
CREATE INDEX ON course_completion (reaggregate_requested_at) WHERE completed_at IS NULL AND reaggregate_requested_at IS NOT NULL;

-- 3.4 Eventos / cola --------------------------------------------------------
CREATE TABLE outbox_event (
  id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  type text NOT NULL, aggregate_type text, aggregate_id bigint,
  payload jsonb NOT NULL, created_at timestamptz NOT NULL DEFAULT now(), processed_at timestamptz
);
CREATE TABLE eval_queue (                        -- trabajo incremental deduplicado
  user_id bigint NOT NULL, course_id bigint NOT NULL, scope text NOT NULL,   -- 'ACCESS' | 'COMPLETION' | 'COURSE'
  reason text, enqueued_at timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (user_id, course_id, scope)        -- INSERT ... ON CONFLICT DO NOTHING = debounce
);
```

> [!tip] Consulta de listados "exactos"
> Con `item_access` materializado, el listado de participantes que ven una actividad es un `JOIN`, exacto incluso para `date/grade/completion` (lo que Moodle no logra):
> ```sql
> SELECT e.user_id FROM enrolment e
> LEFT JOIN item_access a ON a.user_id=e.user_id AND a.owner_type='ITEM' AND a.owner_id=:item
> WHERE e.course_id=:course AND e.status='ACTIVE'
>   AND (a.user_id IS NULL OR a.status='AVAILABLE' OR has_permission(e.user_id,:course,'ignoreAvailability'));
> ```

## 4. Eventos de dominio y quién los dispara

| Evento | Productor | Consumidores |
|---|---|---|
| `ContentItemViewed(user,item)` | API de visualización | Finalización (`require_view`) |
| `GradeChanged(user,gradeItem,final,bulk)` | Libro de calificaciones | Finalización (grade/pass), **Acceso** (condición GRADE), criterios de curso `GRADE` |
| `ActivityEventOccurred(user,item,type)` | Módulos (post, entrega, intento, respuesta) | Finalización (reglas propias) |
| `ActivityCompletionChanged(user,item,old,new,overriddenBy)` | Motor de finalización | **Acceso** (dependencias COMPLETION), criterios `ACTIVITY`, competencias, insignias, progreso |
| `CourseCriterionMet(user,course,criterion)` | Motor de criterios | Agregador de curso |
| `CourseCompleted(user,course)` | Agregador | Competencias, insignias, certificados, notificaciones, criterios `COURSE` (prerrequisito) |
| `GroupMembershipChanged(user,group)` / `GroupingChanged` | Grupos | **Acceso** (GROUP/GROUPING), listados |
| `UserProfileChanged(user,fields[])` | Perfiles | **Acceso** (PROFILE) |
| `EnrolmentChanged(user,course)` | Matrícula | `course_completion` (alta), acceso (bypass por rol) |
| `AvailabilityDefinitionChanged(owner)` | Editor de curso | Reconstrucción de `availability_dependency` + **reevaluación masiva** del owner |
| `CompletionRulesChanged(item)` | Editor | Reset/recálculo de estados (protegido por confirmación) |
| `TimeTick(at)` | Scheduler | Acceso (DATE), criterios `DATE/DURATION`, `expected_at` |

## 5. Estrategia de cálculo diferido / incremental

```text
1. EVENTO -> resolver AFECTADOS
   - ActivityCompletionChanged(A):  SELECT owner FROM availability_dependency WHERE kind='COMPLETION' AND ref_id=A  (+ 'PREVIOUS' resuelto por orden de curso)
   - GradeChanged(gi):              owners con kind='GRADE' AND ref_id=gi ; items cuya completion usa gi ; criterios GRADE del curso
   - GroupMembershipChanged(g):     owners con kind='GROUP' ref_id=g, o 'GROUPING' si g pertenece al agrupamiento
   - UserProfileChanged(fields):    owners con kind='PROFILE' AND ref_key IN fields
   -> INSERT INTO eval_queue(user, course, scope) ON CONFLICT DO NOTHING   (dedup/debounce)

2. WORKER (por curso+usuario, cola con SKIP LOCKED, lotes de 500 usuarios)
   - carga entradas en lote:  notas del usuario en el curso (1 SQL), completions del curso (1 SQL), grupos (1 SQL), perfil (1 SQL)
   - evalúa owners afectados -> compara input_hash -> UPSERT item_access (si no cambió, no escribe)
   - si cambió status: emite AccessChanged (notificar al alumno / invalidar caché de la UI)
   - emite follow-ups: ActivityCompletionChanged -> (otra pasada) con LÍMITE de profundidad = nº de items (ciclos ya prohibidos al guardar)

3. TIEMPO
   - min(next_recheck_at) por owner + criterios DATE/DURATION -> job cada minuto  (equivale a completion_regular_task)
   - al cruzar 't': encolar solo a usuarios afectados (WHERE availability_dependency.fires_at <= now AND no procesado)

4. CAMBIO DE DEFINICIÓN
   - al guardar: validar JSON (esquema + referencias existen + SIN CICLOS en el grafo de dependencias), reconstruir availability_dependency
   - reevaluar en background por usuario matriculado del curso, por lotes (no síncrono como el reset de Moodle)

5. RECONCILIACIÓN NOCTURNA
   - recomputar una muestra y comparar con lo materializado (detecta eventos perdidos, similar a daily_task/reaggregate)
```

**Lectura (camino caliente)**: `GET /courses/{id}/outline` hace 1 consulta a `content_item` + 1 a `item_access` + 1 a `activity_completion` del usuario (3 consultas por curso, equivalentes a `grabthelot`), y aplica `bypass` por permiso. Nunca evalúa árboles en la petición, salvo *fallback* si falta fila en `item_access` (evaluación on-demand + upsert).

## 6. Esqueleto Java (evaluador puro)

```java
sealed interface AvailabilityNode permits Group, Condition {}
record Group(Op op, List<AvailabilityNode> children, Boolean show, List<Boolean> showc) implements AvailabilityNode {}
sealed interface Condition extends AvailabilityNode permits DateC, GradeC, CompletionC, GroupC, GroupingC, ProfileC {}

record Result(boolean available, Set<NodeId> shown, boolean hidden) {}

Result check(AvailabilityNode n, boolean not, EvalCtx ctx) {
  if (n instanceof Condition c) {
    boolean ok = c.test(not, ctx);                 // cada hoja aplica 'not' como Moodle (con sus excepciones)
    return new Result(ok, ok ? Set.of() : Set.of(c.id()), false);
  }
  var g = (Group) n;
  if (g.children().isEmpty()) return Result.ok();
  boolean innerNot = g.op().negative() ? !not : not;
  boolean and = g.op().and() ^ innerNot;           // De Morgan
  boolean allow = and, hide = g.show() != null && !g.show();
  var failed = new ArrayList<Result>();
  for (int i = 0; i < g.children().size(); i++) {
    var r = check(g.children().get(i), innerNot, ctx);
    if (!r.available()) {
      failed.add(r);
      if (g.showc() != null && !g.showc().get(i)) hide = true;   // "falso gana"
    }
    if (and && !r.available()) allow = false;                    // NO cortocircuito en AND
    else if (!and && r.available()) { allow = true; break; }     // cortocircuito en OR
  }
  if (allow) return Result.ok();
  return hide ? Result.hidden() : Result.fail(g.id(), failed);
}
```

Tras evaluar: `status = hidden ? HIDDEN : (available ? AVAILABLE : LOCKED_VISIBLE)`; sección padre no disponible ⇒ el elemento no está disponible pero **sin** copiar el motivo (se muestra en la sección).

## 7. Diagramas

### 7.1 Evaluación (nueva plataforma)

```mermaid
flowchart TD
  E[Evento de dominio] --> R[Resolver afectados vía availability_dependency]
  R --> Q[(eval_queue dedup)]
  Q --> W[Worker por curso+usuario]
  W --> L[Cargar entradas en lote: notas, completions, grupos, perfil]
  L --> V[check arbol: logica De Morgan, AND acumula, OR corta, showc]
  V --> S{seccion padre<br/>disponible?}
  S -- no --> N[available=false, motivo en la seccion]
  S -- si --> M[AVAILABLE / LOCKED_VISIBLE / HIDDEN + reason]
  N --> U[UPSERT item_access si input_hash cambio]
  M --> U
  U --> C{status cambio?}
  C -- si --> A[evento AccessChanged -> notificacion + invalidar cache UI]
  C -- no --> F[fin]
  T[TimeTick / next_recheck_at] --> Q
```

### 7.2 Cadena evento → finalización → competencia/insignia

```mermaid
flowchart LR
  EV1[ContentItemViewed] --> AC
  EV2[GradeChanged] --> AC
  EV3[ActivityEventOccurred] --> AC
  AC[Motor de finalización de actividad<br/>reglas AND + override] -->|UPSERT + outbox| ACC[[ActivityCompletionChanged]]
  ACC --> AVAIL[Reevaluar acceso de dependientes]
  ACC --> CRIT[Criterio ACTIVITY cumplido]
  ACC -->|COMPLETE o PASS| COMP[Competencias: evidencia log / recomendar / completar]
  ACC -->|COMPLETE, PASS o FAIL| BADGE[Insignias por actividad]
  CRIT --> PROG[criterion_progress + reaggregate_requested_at]
  TICK[TimeTick: DATE, DURATION, GRADE curso, prerrequisito] --> PROG
  PROG --> AGG[Agregador: subgrupos ALL/ANY + ROOT]
  AGG -->|true| CC[CourseCompletion.completed_at = max criterios]
  CC --> CCE[[CourseCompleted]]
  CCE --> COMP2[Competencias de curso]
  CCE --> BADGE2[Insignias de curso / conjunto]
  CCE --> CERT[Certificado]
  CCE --> NOTIF[Notificación coursecompleted]
  CCE --> PREREQ[Criterio COURSE de otros cursos]
```

## 8. Casos de prueba dorados (derivados del código)

> [!success] Validación empírica (2026-10-06)
> Los 15 casos TC-01…TC-15 se ejecutaron en una instancia Moodle 5.0.11 real (PostgreSQL): **todos coinciden salvo el matiz de sensibilidad a mayúsculas de TC-10 (❌ corregido)** y tres matices de redacción (TC-08, TC-09, TC-15 paso 5). Resultados y script en [[moodle-validacion-permisos-restricciones-finalizacion]].

> [!note] Convenciones
> `now` = instante de evaluación. `S` = estudiante sin permisos de bypass. Estados: 0 INCOMPLETE, 1 COMPLETE, 2 PASS, 3 FAIL. "Fuente" = comportamiento verificado en el código de Moodle 5.0.11.

### TC-01 · AND con `showc` mixto (condición compuesta + grupo) ✅ verificado en instancia
**Dado** `{"op":"&","showc":[true,false],"c":[{date >= T(futuro)},{group G}]}`.
| Entrada | Esperado |
|---|---|
| S no está en G, `now<T` | `HIDDEN` (el grupo falla con `showc=false` ⇒ oculta, sin motivo) |
| S en G, `now<T` | `LOCKED_VISIBLE`, motivo solo **fecha** ("Disponible desde T") |
| S no en G, `now>=T` | `HIDDEN` |
| S en G, `now>=T` | `AVAILABLE` |
Fuente: `tree.php:245-310` (`totallyhide`, `filter_nodes`).

### TC-02 · OR con `show=true` y cortocircuito ✅ verificado en instancia
**Dado** `{"op":"|","show":true,"c":[{group A},{completion X e=1}]}`.
- S sin A, X=INCOMPLETE ⇒ `LOCKED_VISIBLE` con **ambos** motivos ("alguno de").
- S sin A, X=COMPLETE ⇒ `AVAILABLE` (no se evalúa más).
- Misma estructura con `show=false` y sin cumplir ⇒ `HIDDEN`.

### TC-03 · "Ninguna de" (`!|`) con perfil y grupo ✅ verificado en instancia
**Dado** `{"op":"!|","showc":[true,true],"c":[{group 12},{profile city isequalto "Bogota"}]}`.
- S en grupo 12 ⇒ no disponible. S ciudad "Bogota" ⇒ no disponible. S sin grupo y ciudad "Cali" ⇒ disponible.
- Motivo para S en grupo 12: "No debe pertenecer al grupo 12" (texto negado).
Fuente: `get_logic_flags` (negación propagada), `profile` bajo `not`.

### TC-04 · Bypass `accessallgroups` bajo NOT ✅ verificado en instancia
**Dado** `{"op":"!|","showc":[true],"c":[{group 12}]}`; usuario U con permiso `accessAllGroups` **y** miembro del grupo 12 (sin permiso `ignoreAvailability`).
**Esperado** `AVAILABLE` (la condición de grupo devuelve `true` sin aplicar el NOT al bypass). Un alumno S en el grupo 12 ⇒ `LOCKED_VISIBLE`.
Fuente: `group/classes/condition.php:68-84`.

### TC-05 · Límites de nota y ausencia de nota (con y sin NOT) ✅ verificado en instancia
**Dado** `{"type":"grade","id":7,"min":50,"max":100}` con rango 0-100 de la actividad.
| Nota del usuario | Esperado | Con `!&` envolviendo la hoja |
|---|---|---|
| sin nota | no cumple | **cumple** |
| 49.99 | no | cumple |
| 50 | cumple | no |
| 99.99 | cumple | no |
| 100 | **no cumple** (`max` exclusivo) | cumple |
Fuente: `grade/classes/condition.php:110-125`.

### TC-06 · Tabla de verdad de la condición de finalización ✅ verificado en instancia
Actividad objetivo A con `passgrade` exigido.
| Estado de A | e=1 | e=0 | e=2 | e=3 |
|---|---|---|---|---|
| 0 | no | **sí** | no | no |
| 1 | sí | no | no | no |
| 2 | sí | no | **sí** | no |
| 3 | no | **sí** | no | **sí** |
Fuente: `completion/classes/condition.php:135-165`.

### TC-07 · Objetivo borrado bajo NOT y "actividad previa" ✅ verificado en instancia
- `{"op":"!|","showc":[true],"c":[{completion cm:999 e:1}]}` con cm 999 inexistente ⇒ **no disponible** (la hoja devuelve `false` sin aplicar NOT).
- Orden de curso: `[Página P (sin seguimiento), Quiz Q (automático), Foro F]`; F con `{"type":"completion","cm":-1,"e":1}` ⇒ la "previa" de F es **Q** (P se salta por no tener seguimiento). Si F fuera la primera actividad con seguimiento del curso ⇒ no hay previa ⇒ `false`.
Fuente: `completion/classes/condition.php:135-190`, `:262-330`.

### TC-08 · Cadena sección → actividad y actividad oculta ✅ verificado en instancia
- Sección S1 con `{"op":"&","showc":[true],"c":[{date >= T futuro}]}`; actividad X en S1 **sin** restricción propia ⇒ X `available=false`, **sin** motivo propio (el motivo está en la sección); alumno la ve bloqueada vía la sección; docente (bypass) la ve normal.
- Actividad con `visible=false` y restricción incumplida ⇒ no se genera texto de motivo (el alumno no la ve).
- ✅ Matiz verificado en instancia: para X (sin restricción propia) en sección restringida, `cm->uservisible=false` y `cm->availableinfo` vacío; el motivo vive en `section->availableinfo`. El alumno ve la **sección** restringida, no la actividad.
Fuente: `lib/modinfolib.php:2637-2655`, `info.php:175-205`.

### TC-09 · Límites de fecha ✅ verificado en instancia
`{date >= T}`: `now==T` ⇒ cumple; `now==T-1s` ⇒ no. `{date < T}`: `now==T` ⇒ **no cumple**; `now==T-1s` ⇒ cumple. Si `T` cae en medianoche local, el texto de "hasta" muestra el **día anterior** (✅ verificado; la zona es la del usuario que **consulta** el texto, `$USER`, no la del evaluado). Duplicar el curso con desplazamiento de fechas de +7 días ⇒ todas las `t` +7d.
Fuente: `date/classes/condition.php:94-125`, `:211-245`, `info.php:320`.

### TC-10 · Operadores de perfil (decisión explícita de semántica) ❌ corregido (ver tabla)
| Condición | Valor del usuario | Moodle (PHP) |
|---|---|---|
| `isempty` | `"0"` | cumple (usa `empty()`) |
| `doesnotcontain` con `v=""` | cualquiera | cumple |
| `contains v="Bogota"` | `"bogota"` | **no** (sensible a mayúsculas en PHP) y **también no** en el SQL de listados con PostgreSQL (`$DB->sql_like(..., $casesensitive=true)` por defecto ⇒ `LIKE`). ❌ corregido: la versión previa decía "sí (LIKE insensible)"; ✅ verificado en instancia. Con MySQL de collation `_ci` sí sería insensible (depende del motor) |
| campo inexistente / invitado | — | `false`; bajo NOT ⇒ `true` |
**Decisión nueva plataforma**: elegir **insensible a mayúsculas y acentos** en ambos caminos (un único evaluador) y documentarlo; este caso fija la elección.
Fuente: `profile/classes/condition.php:272-330`, `:606-650`.

### TC-11 · Listados de participantes con condiciones "no permanentes" ✅ verificado en instancia
- `{"op":"&", c:[date>=T futuro, group G]}`, usuarios `[u1∈G, u2∉G, t=docente]` ⇒ lista Moodle `{u1,t}` (la fecha **no** filtra).
- `{"op":"|", c:[date>=T futuro, group G]}` ⇒ **todos** (un hijo que no restringe listas ⇒ "todos permitidos").
**En la nueva plataforma** (exacto con `item_access`) el esperado es `{t}` y `{t}` respectivamente mientras `now<T`; el caso documenta la **diferencia deliberada** respecto a Moodle.
Fuente: `tree.php:314-358`, `info.php:634-668`.

### TC-12 · Compuesta final: grupo + finalización dependiente + fecha ✅ verificado en instancia
**Dado** el ítem B con `{"op":"&","showc":[false,true,true],"c":[{group G},{completion A e:1},{date >= T}]}`; A tiene seguimiento **automático** con regla "vista"; B tiene `completion=automatic, require_view`.
1. S∉G ⇒ B `HIDDEN`.
2. S∈G, A=0, `now<T` ⇒ B `LOCKED_VISIBLE` con motivos {completion A, fecha}.
3. S abre A ⇒ evento `ContentItemViewed` ⇒ A=1 ⇒ `ActivityCompletionChanged` ⇒ reevaluar B ⇒ motivos {fecha}.
4. `now>=T` (tick) ⇒ B `AVAILABLE` y se emite `AccessChanged`.
5. S abre B ⇒ B=1 (vista) ⇒ cualquier ítem C con `{completion B e:1}` se desbloquea.
6. Docente fuerza A a INCOMPLETE (override) ⇒ B vuelve a `LOCKED_VISIBLE`; **B conserva** su finalización (no es recursiva).
Fuente: secuencia `completionlib.php:574-672` + `condition.php:135`.

### TC-13 · Finalización automática: vista + nota + aprobado (reducción AND) ✅ verificado en instancia
Actividad con `require_view`, `require_grade`, `require_pass`, `gradepass=50`.
| Paso | Estado reglas | Resultado |
|---|---|---|
| sin vista, sin nota | view=0 | 0 |
| vista, sin nota | grade=INCOMPLETE | 0 |
| vista, nota 40 | grade=COMPLETE, pass=FAIL, view=COMPLETE | **3 (FAIL)** |
| vista, nota 60 (recalificación) | pass=PASS | **2 (PASS)** |
| ítem de nota **oculto**, nota 40 | pass=FAIL_HIDDEN→INCOMPLETE | 0 |
| mismo caso **sin** `require_pass` y `gradepass=50` visible, nota 40 | grade=FAIL (se muestra) | 3 |
Prioridad de reducción: `INCOMPLETE > FAIL > PASS > COMPLETE`.
Fuente: `completionlib.php:684-738`, `:1147-1184`, `:1583-1617`.

### TC-14 · Override congelado ✅ verificado en instancia
Actividad automática con regla "nota". Docente `override→COMPLETE` (`overridden_by=T`). Llega nota 0 ⇒ estado **se mantiene 1** (ignora recálculo). Docente `override→INCOMPLETE`; llega nueva nota válida ⇒ **se recalcula** (vuelve a 1/2/3). Intentar override sin permiso ⇒ `403`.
Fuente: `completionlib.php:591-597`, `:628-635`.

### TC-15 · Finalización de curso: agregación mixta, FAIL y monotonía ✅ verificado en instancia
**Dado** criterios: ACTIVITY{A,B} método **ANY**; GRADE ≥ 70; agregación `ROOT=ALL`. A sin `require_pass`; B con `require_pass`.
1. A=3 (FAIL) ⇒ criterio ACTIVITY(A) **cumplido** (A no exige aprobado ⇒ FAIL cuenta). B=3 ⇒ **no** cumple (exige PASS).
2. Nota de curso 65 ⇒ `ROOT = ANY-activity(true) AND grade(false)` ⇒ **no** completo.
3. Tick: nota 70 ⇒ `criterion_progress(GRADE)`; agregación ⇒ `completed_at = max(timecompleted de los criterios)` ⇒ evento `CourseCompleted` una sola vez.
4. Docente cambia A a INCOMPLETE o baja la nota a 50 ⇒ el curso **permanece completado** (monótono). Solo un reset administrativo lo reabre.
5. Criterio `COURSE` (prerrequisito P): P completado el día D ⇒ criterio cumplido con `completed_at=D` **por el camino cron** (`completion_criteria_course::cron` hace `mark_complete($record->timecompleted)`; ✅ verificado). ❌ matiz corregido: el camino `review()` on-demand llama `mark_complete()` sin fecha ⇒ `completed_at=now` (verificado). La nueva plataforma debe fijar siempre la fecha del prerrequisito.
Fuente: `completion/classes/api.php:137-157`, `completionlib.php:1729-1897`, `completion_completion.php:158-175`.

## 9. Pruebas de propiedades (además de los dorados)

- **Dualidad De Morgan**: `check(!&[c...], not) == check(|[!c...], not)`; `check(!|[c...]) == check(&[!c...])` (excepto hojas con bypass/borrado, documentadas en TC-04/TC-07).
- **Monotonía de AND**: añadir un hijo a un `&` nunca puede pasar de no-disponible a disponible.
- **Idempotencia**: reevaluar con las mismas entradas no cambia `item_access` ni emite eventos (`input_hash`).
- **Sin ciclos**: guardar un grafo con ciclo ⇒ `422` con el camino del ciclo.
- **Convergencia**: tras N eventos en orden aleatorio, el estado materializado == evaluación completa desde cero.

## Lecciones para la nueva plataforma

- Implementar **primero** el evaluador puro y los 15 casos dorados como test de contrato (JUnit parametrizado con JSON de entrada/salida); después la materialización.
- **Exactitud en listados** es una mejora real sobre Moodle, pero cuesta almacenamiento: `item_access` solo para elementos *con* restricción y usuarios *sin* bypass; particionar por `course_id`/hash si hay millones de filas.
- Mantener **un único camino de evaluación** (Java) para PHP/SQL-like de Moodle; si se necesita SQL para analítica, generar la vista desde `item_access`, no reimplementar condiciones en SQL.
- Evitar el reset síncrono: modelar `CompletionRulesChanged` como trabajo en segundo plano con barra de progreso y *dry-run* que muestre cuántos usuarios cambiarían de estado y qué elementos se bloquearían.
- Definir **SLA de latencia**: acceso por evento < 2 s p95; criterios por tiempo < 1 min; reconciliación nocturna. Exponer `evaluated_at` en la API.
- Conservar los **estados 0-3** y `overridden_by` (compatibilidad con migración de datos Moodle; ver [[moodle-huella-datos-por-flujo]]).
- Cubrir con tests los efectos en cascada **completion → acceso → completion** (TC-12) con detección de profundidad máxima.

## Rutas clave en el código

| Tema (comportamiento de referencia) | Ruta:línea |
|---|---|
| Árbol/lógica/showc | `availability/classes/tree.php:137`, `:245`, `:579` |
| `is_available` y motivo | `availability/classes/info.php:175` |
| Listados de usuarios | `availability/classes/tree.php:314`, `:360`; `availability/classes/info_module.php:96`, `:116` |
| Integración con `cm_info` | `lib/modinfolib.php:2621`, `:2737`, `:3555` |
| Condiciones | `availability/condition/{date:94, grade:110, completion:135, group:68, grouping:81, profile:178}/classes/condition.php` |
| `update_state` / reglas / AND | `lib/completionlib.php:574`, `:684`, `:1147`, `:1583` |
| Persistencia y cascada | `lib/completionlib.php:1237` |
| Criterios de curso (activity SQL) | `completion/classes/api.php:133` |
| Agregación | `lib/completionlib.php:1729`, `:1753` |
| Marcado de curso | `completion/completion_completion.php:158`; `completion/completion_criteria_completion.php:109` |
| Observers insignias/competencias | `lib/db/events.php:43-80`; `badges/classes/observer.php:34`, `:116`; `competency/classes/api.php:4651`, `:4720` |
| Tareas cron | `lib/classes/task/completion_regular_task.php:46`; `lib/classes/task/completion_daily_task.php:46` |
| Esquema Moodle | `lib/db/install.xml:143-217`, `:322-377`, `:4035`, `:4823` |
