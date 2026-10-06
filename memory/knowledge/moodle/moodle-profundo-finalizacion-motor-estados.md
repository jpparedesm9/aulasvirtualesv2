---
tipo: conocimiento
estado: vigente
fecha: 2026-10-06
tags: [moodle, moodle5, profundo, finalizacion, completion, agregacion]
---

# Moodle 5.0.11 en profundidad: motor de finalización (actividad y curso)

> [!info] Alcance
> Amplía [[moodle-finalizacion-competencias-insignias]] (sección 1) con el **algoritmo real** de `lib/completionlib.php` y `completion/`: estados, reglas, disparadores, tablas, cachés, criterios de curso, agregación y cron. Se relaciona con las restricciones ([[moodle-profundo-availability-motor-restricciones]]) porque la condición `completion` lee estos estados, y con el diseño propuesto en [[moodle-profundo-diseno-equivalente-restricciones-finalizacion]]. Base de actividades: [[moodle-actividades-contrato-core]]; gradebook: [[moodle-libro-calificaciones]].

## 1. Modelo de datos (verificado en `lib/db/install.xml`)

| Tabla | Líneas | Clave única | Contenido |
|---|---|---|---|
| `course_modules` (columnas de config) | 322-360 | `id` | `completion` (0 NONE, 1 MANUAL, 2 AUTOMATIC), `completionview`, `completiongradeitemnumber` (NULL = no exige nota), `completionpassgrade`, `completionexpected`; las reglas propias del módulo viven en **la tabla del módulo** (`forum.completionposts`...) |
| `course_modules_completion` | 361-377 | `(userid, coursemoduleid)` | `completionstate` 0..3, `overrideby` (userid del docente), `timemodified`. **Sin fila = incompleto**. **Ya no tiene columna `viewed`** |
| `course_modules_viewed` | 4823-4838 | `(userid, coursemoduleid)` | **Nueva tabla**: una fila = "visto" (`timecreated`); sin fila = no visto. Separa "visto" de "estado" |
| `course_completion_defaults` | 4035-4054 | `(course, module)` | valores por defecto de reglas por tipo de módulo en el curso (`customrules` en texto/JSON) |
| `course_completion_criteria` | 160-179 | — | criterios de curso (una fila por criterio; en `activity` y `course` una fila **por actividad/curso**) |
| `course_completion_aggr_methd` | 143-159 | `(course, criteriatype)` | método: `1=ALL, 2=ANY` (comentario del XML cita 3 fraction/4 unit **no implementados** en 5.0.11); `criteriatype NULL` = agregación global |
| `course_completion_crit_compl` | 180-200 | `(userid, course, criteriaid)` | cumplimiento de un criterio por usuario: `gradefinal`, `unenroled`, `rpl` (registro de aprendizaje previo, columna del objeto PHP), `timecompleted` |
| `course_completions` | 201-217 | `(userid, course)` | `timeenrolled`, `timestarted`, `timecompleted` (NULL = no completado), **`reaggregate`** (marca de tiempo = pendiente de agregar) |

```mermaid
erDiagram
  course_modules ||--o{ course_modules_completion : "estado por usuario"
  course_modules ||--o{ course_modules_viewed : "visto por usuario"
  course ||--o{ course_completion_criteria : define
  course ||--o{ course_completion_aggr_methd : "ALL/ANY por tipo"
  course_completion_criteria ||--o{ course_completion_crit_compl : "cumple (usuario)"
  course ||--o{ course_completions : "estado de curso (usuario)"
  course_modules_completion {
    int completionstate "0 1 2 3"
    int overrideby "docente o NULL"
  }
  course_completions {
    int timecompleted "NULL = no"
    int reaggregate "ts pendiente"
  }
```

## 2. Estados y constantes (`lib/completionlib.php:~50-110`)

| Constante | Valor | Se persiste | Significado |
|---|---|---|---|
| `COMPLETION_INCOMPLETE` | 0 | sí | No completada |
| `COMPLETION_COMPLETE` | 1 | sí | Completada |
| `COMPLETION_COMPLETE_PASS` | 2 | sí | Completada con nota de aprobado |
| `COMPLETION_COMPLETE_FAIL` | 3 | sí | Completada **con nota de suspenso** (cuenta como "no completada" para `completion` availability e=0; ver nota abajo) |
| `COMPLETION_COMPLETE_FAIL_HIDDEN` | 4 | **no** | Suspendido con ítem de nota **oculto**; solo interno: se traduce a `COMPLETE` (para la regla "nota") o a `INCOMPLETE` (si exige aprobado) |
| `COMPLETION_UNKNOWN` | -1 | no | `possibleresult` "no sé": fuerza recálculo |
| `COMPLETION_GRADECHANGE` | -2 | no | Marcador heredado |
| `COMPLETION_TRACKING_NONE/MANUAL/AUTOMATIC` | 0/1/2 | sí (`course_modules.completion`) | Modo |
| `COMPLETION_AND/OR` | true/false | — | Combina reglas de una actividad |
| `COMPLETION_AGGREGATION_ALL/ANY` | 1/2 | sí (aggr_methd) | Combina criterios de curso |

`COMPLETION_COMPLETE_FAIL` y `COMPLETE_PASS` son **subtipos** de "completado": `update_state` trata "esperaba COMPLETE y ya está PASS/FAIL" como sin cambio.

## 3. Modos de seguimiento

| Modo | Quién fija el estado | Regla |
|---|---|---|
| `NONE` (0) | nadie | `is_enabled($cm)` devuelve 0 ⇒ `update_state` no hace nada |
| `MANUAL` (1) | el propio alumno (casilla) vía `course/togglecompletion.php` o WS `core_completion_update_activity_completion_status_manually` | `update_state($cm, COMPLETE\|INCOMPLETE)` fija **directamente** (L638-646); exige `moodle/course:togglecompletion` y modo manual |
| `AUTOMATIC` (2) | el sistema | `update_state` llama `internal_get_state` (L684) que agrega **vista + nota + nota-de-aprobado + reglas propias** |
| Override docente | `moodle/course:overridecompletion` | `update_state($cm,$state,$userid,$override=true)` (WS `core_completion_override_activity_completion_status`); guarda `overrideby=$USER->id` |

Reglas del override (L628-635): en modo automático, si el estado actual es `COMPLETE` con `overrideby` ≠ NULL y la llamada **no** es otro override, se **ignora** cualquier recálculo (el "completar a mano" se congela). Un override a `INCOMPLETE` **sigue** siendo recalculable por los disparadores normales. Un nuevo `view` con override vigente también vuelve a permitir recalcular (`set_module_viewed` L807).

## 4. `update_state` paso a paso (`lib/completionlib.php:574`)

```text
update_state(cm, possibleresult=UNKNOWN, userid=0, override=false, isbulk=false):
  1. si el plugin mod_<x> está deshabilitado: return
  2. si !is_enabled(cm) (sitio+curso+cm.completion): return
  3. si override y !can overridecompletion: excepción
  4. userid = userid ?: $USER
  5. si cm.completion == AUTOMATIC: borrar de la caché core/completion la entrada de ese cm (clave userid_courseid)
  6. current = get_data(cm, false, userid)
  7. si possibleresult == current.state  O (possibleresult==COMPLETE y current in {PASS,FAIL}): return   # cortocircuito de rendimiento
  8. si AUTOMATIC y current.overrideby!=NULL y current.state==COMPLETE y !override: return   # override congelado
  9. si MANUAL o override: newstate = possibleresult (solo COMPLETE|INCOMPLETE; otro valor => error de sistema)
     sino:                newstate = internal_get_state(cm, userid, current)
 10. si newstate != current.state:
        current.{state,timemodified,overrideby} = ...
        internal_set_data(cm, current, isbulk)
        dispatch hook after_cm_completion_updated   # solo resetea caché de estado del curso (format)
```

`possibleresult` es una **pista de optimización** del llamador: `COMPLETE` si el evento solo puede completar (nuevo post), `INCOMPLETE` si solo puede descompletar (borrar post), `UNKNOWN` si no se sabe. Con pista correcta se aborta pronto sin consultar reglas.

### 4.1 `internal_get_state` (L684) – agregación AND de reglas

```text
state_list = get_core_completion_state(cm, user)
    # {completiongrade, passgrade?, viewed?} -> sólo las reglas activas
si el módulo soporta FEATURE_COMPLETION_HAS_RULES y tiene clase custom_completion:
    custom = new custom_completion(cm, user, state_list).get_overall_completion_state()
    si custom == INCOMPLETE: return INCOMPLETE          # cortocircuito
    state_list += custom
reducir(state_list) con prioridad:
    algún INCOMPLETE -> INCOMPLETE
    sino algún FAIL   -> COMPLETE_FAIL
    sino algún PASS   -> COMPLETE_PASS
    sino              -> COMPLETE
si no hay reglas activas: COMPLETE      # (p.ej. automatic sin reglas = completada al disparar)
```

### 4.2 Reglas núcleo (`get_core_completion_state`, L1147)

| Regla | Condición de activación | Cálculo |
|---|---|---|
| `completiongrade` ("recibir una nota") | `cm.completiongradeitemnumber` no NULL | `get_grade_completion` (L747): busca `grade_item(itemtype='mod', itemmodule, iteminstance, itemnumber)`; sin ítem o sin `grade_grade` ⇒ `INCOMPLETE`; si hay ⇒ `internal_get_grade_state` |
| `passgrade` ("nota de aprobado") | `cm.completionpassgrade=1` (además de la anterior) | `COMPLETE`→`COMPLETE_PASS`; si `FAIL`/`FAIL_HIDDEN`: `completiongrade` pasa a `COMPLETE` y `passgrade`=`FAIL` (o `INCOMPLETE` si el ítem está oculto) |
| `viewed` | `cm.completionview=1` | existe fila en `course_modules_viewed` (consulta directa a BD "en algunos casos la caché puede ser inválida") |

`internal_get_grade_state($item,$grade,$returnpassfail)` (L1583):

```text
si no hay grade o (finalgrade NULL y rawgrade NULL): INCOMPLETE
si item.gradepass > 0.000009 y (returnpassfail o !item.hidden):
     score = finalgrade ?? rawgrade
     si score >= gradepass: PASS
     sino si item.hidden: FAIL_HIDDEN
     sino FAIL
sino: COMPLETE (hay nota)
```

Efecto: en una actividad con `gradepass>0` visible, **sin** exigir "aprobado", el estado resultante ya es `PASS` o `FAIL` (para mostrar el icono verde/rojo), no `COMPLETE`.

### 4.3 Reglas propias (`activity_custom_completion`)

Contrato (`completion/classes/activity_custom_completion.php`): `get_state($rule)`, `get_defined_custom_rules()`, `get_custom_rule_descriptions()`, `get_sort_order()`; la base calcula `get_overall_completion_state()` (L119): **todas** las reglas activas deben ser COMPLETE; el primer `INCOMPLETE` corta; si alguna es FAIL ⇒ `COMPLETE_FAIL`. Las reglas "activas" salen de `cm.customdata['customcompletionrules']`, que el módulo rellena en `mod_<x>_get_coursemodule_info` **solo si `completion == AUTOMATIC`** (cacheado en modinfo).

Módulos con clase custom (14): assign, bigbluebuttonbn, choice, data, feedback, folder, forum, glossary, label, lesson, quiz, resource, scorm, url.

| Módulo | Reglas definidas | Cálculo (ejemplo real) |
|---|---|---|
| forum | `completiondiscussions`, `completionreplies`, `completionposts` | `COUNT` en `forum_discussions` / `forum_posts` (`parent<>0` para respuestas) `>=` umbral |
| quiz | `completionpassorattemptsexhausted`, `completionminattempts` | aprobar **o** agotar intentos (usa `access_manager::is_finished`); intentos terminados `>=` mínimo |
| otros | p.ej. assign `completionsubmit`, lesson `completionendreached/completiontimespent`, scorm estados, data/glossary entradas, feedback envío, choice respuesta | cada módulo consulta sus propias tablas |

## 5. Cómo se dispara (mapa de disparadores)

```mermaid
flowchart LR
  subgraph Disparadores
    V[Abrir actividad<br/>set_module_viewed] 
    G[Cambio de nota<br/>grade_grade.notify_changed]
    M[Evento del módulo<br/>post/entrega/intento/respuesta]
    T[Casilla manual / override<br/>togglecompletion o WS]
    R[Cambio de config<br/>reset_all_state]
  end
  V --> US[completion_info.update_state]
  G --> IG[inform_grade_changed] --> US
  M --> US
  T --> US
  R --> US
  US --> IGS[internal_get_state] --> ISD[internal_set_data]
  ISD --> TX[(course_modules_completion + _viewed)]
  ISD --> CA[caché core/completion + reset modinfo del usuario]
  ISD --> AG[mark_course_completions_activity_criteria<br/>+ aggregate_completions inline]
  ISD --> EV[[course_module_completion_updated]]
```

| Disparador | Código | Detalle |
|---|---|---|
| Vista de actividad | `set_module_viewed` (`completionlib.php:790`) | Si `completionview=1`: pone `viewed` en `internal_set_data` y llama `update_state(COMPLETE)`; "ya visto y sin override" ⇒ no hace nada. Debe llamarse **antes** de imprimir cabecera |
| Nota | `grade_grade::notify_changed` (`lib/grade/grade_grade.php:1181`) → `completion_info::inform_grade_changed` (L1548) | Solo si completion habilitado, modo ≠ manual, `completiongradeitemnumber` no NULL e `itemnumber` coincide, y solo ítems `itemtype='mod'`. Se **omite durante restore** (`restore_controller::is_executing`). Si se **borra** la nota ⇒ `possibleresult=INCOMPLETE`; si no, `internal_get_grade_state` |
| Eventos del módulo | ~18 archivos llaman `update_state` (assign:6, feedback:3, bigbluebuttonbn:3, forum:6...) | p.ej. foro: `forum.lib.php:3177` al borrar post ⇒ `update_state($cm, INCOMPLETE, $userid)` |
| Manual/override | `completion/classes/external.php:100` / `:169`; `course/togglecompletion.php` | — |
| Cambio de config | `course/modlib.php:750` y `completion/classes/manager.php:369` ⇒ `reset_all_state` (L962) | Si el formulario "desbloqueó" las reglas (`completionunlocked`), **se borra el estado de todos** y se recalcula para quienes tenían fila + usuarios "tracked" (`moodle/course:isincompletionreports`). Para manual solo `delete_all_state` |
| Cron | no hay recálculo de actividades por cron | Solo criterios de curso (§7) |
| Bulk | `isbulkupdate=true` (importaciones masivas de notas) | `internal_set_data` **hace `return` antes** de agregar el curso y **antes de disparar el evento** ⇒ ni badges ni competencias reaccionan en ese camino; el curso se agrega luego por cron |

### 5.1 `internal_set_data` (L1237) — persistencia, caché y cascada

```text
BEGIN
  upsert course_modules_completion (id por (cm,user))
  sincroniza course_modules_viewed: borra fila si viewed=0; inserta (timecreated=now) si viewed=1 y no existía
COMMIT
si data.userid == $USER->id:
    re-lee "otros datos" (nota, reglas propias) y actualiza caché core/completion[userid_courseid] (con cacherev)
    get_fast_modinfo(courseid, 0, reset=true)     # descarta modinfo estático del usuario
sino: delete caché core/completion de ese otro usuario
si isbulk: return
cid = api::mark_course_completions_activity_criteria({userid, courseid})   # criterio 'activity' -> crit_compl
si cid: aggregate_completions(cid)                                           # agrega y quizá completa el curso
trigger course_module_completion_updated  (relateduserid, overrideby, completionstate)
```

Notar el **orden**: primero se agrega el curso (que puede disparar `course_completed`), y **después** se lanza el evento de actividad.

## 6. Lectura y caché del estado (`get_data`, L1007)

- Devuelve registro `course_modules_completion` + `viewed` + `completiongrade/passgrade/viewed` + `customcompletion[rule]=estado` (los "otros datos").
- **Caché `core/completion`** (`lib/db/caches.php:280`, MODE_APPLICATION, TTL 3600 s, clave `"{userid}_{courseid}"`, valor `{cacherev, [cmid=>datos]}`): **solo para el usuario actual** (`$usecache = $userid == $USER->id`). Si `cacherev` del curso cambió ⇒ se descarta. Con `$wholecourse=true` (lo usa availability con `grabthelot`) lee **todo el curso** en una sola SQL (`course_modules LEFT JOIN course_modules_completion LEFT JOIN course_modules_viewed`).
- Para otro usuario (docente mirando a un alumno) **no hay caché**: una consulta `FULL JOIN` (simulada con `UNION`, L1656) por actividad.
- **Caché `core/coursecompletion`** (L290): `course_completions` por usuario/curso (`completion_completion::fetch`), TTL 3600; se purga completa (`purge()`) al borrar estado de actividad/curso porque "es difícil encontrar a los afectados".

## 7. Finalización de curso

### 7.1 Criterios (`completion/criteria/`, constantes en `completion_criteria.php:35-93`)

| Tipo | Clase | Quién la marca (en 5.0.11) | Condición exacta |
|---|---|---|---|
| 1 SELF | `completion_criteria_self` | el propio alumno (`course/togglecompletion.php` o WS `core_completion_mark_course_self_completed`) | `complete()` ⇒ `mark_complete` |
| 2 DATE | `..._date` | **cron** `completion_regular_task` (SQL por `role_assignments` en contexto curso) | `timeend < now` (`mark_complete(timeend)`) |
| 3 UNENROL | `..._unenrol` | **nadie**: `review()` devuelve `false` y no hay cron ni observer en 5.0.11 (la columna `unenroled` existe pero ningún código la rellena) | criterio "muerto"/heredado |
| 4 ACTIVITY | `..._activity` | `api::mark_course_completions_activity_criteria` (inline desde `internal_set_data` y cron) | `completionstate = COMPLETE`, o `PASS`; si la actividad **no** exige aprobado (`completionpassgrade=0`) también cuenta `COMPLETE_FAIL`; si exige aprobado (`=1`) solo `PASS` (SQL `completion/classes/api.php:137-157`) |
| 5 DURATION | `..._duration` | cron | `(ue.timestart>0 y timestart+enrolperiod<now)` o `(timestart=0 y timecreated+enrolperiod<now)` |
| 6 GRADE | `..._grade` | cron | `grade_grades.finalgrade >= cr.gradepass` en el `grade_item` de tipo `course`; guarda `gradefinal` |
| 7 ROLE | `..._role` | un usuario con ese rol (docente) vía `togglecompletion.php?user&rolec` (exige `user_has_role_assignment($USER,..)`) | marcado manual por rol |
| 8 COURSE | `..._course` | cron | existe `course_completions.timecompleted NOT NULL` del curso prerrequisito (`courseinstance`) |

Notas:

- **`review($completion,$mark)` de date/duration/grade/course NO se invoca con marcado desde el core**; el cumplimiento real lo hace cada `cron()` con SQL directo. `review` se usa en pantallas de estado.
- Las SQL del cron buscan usuarios por **`role_assignments` en el contexto del curso** (cualquier rol asignado directamente en el curso), no por matrícula activa. La tarea diaria sí usa `gradebookroles` y matrícula activa (§7.3).
- Criterios "activity" y "course" tienen **una fila por actividad/curso** (varios por curso); los demás una sola.

### 7.2 Agregación (`aggregate_completions`, `completionlib.php:1753`)

```text
aggregate_completions(coursecompletionid=0, trace=false):
  rs = SELECT DISTINCT curso, criterio, usuario, tipo, ccocr.timecompleted
         FROM course_completion_criteria cr
         JOIN course c           (c.enablecompletion = 1)
         JOIN course_completions cco  ON cco.course=c.id
         LEFT JOIN course_completion_crit_compl ccocr ON criterio y usuario
        WHERE cco.timecompleted IS NULL AND cco.reaggregate > 0
              [ AND cco.id = :id          (modo inline, un usuario)
              | AND cco.reaggregate < :ahora ORDER BY curso, usuario  (modo cron) ]
  por cada (curso, usuario):
      overall   = método(global)        # por defecto ALL si no hay fila
      activity  = método(ACTIVITY)
      prereq    = método(COURSE)
      role      = método(ROLE)
      para cada criterio:
          timecompleted = max(timecompleted, ccocr.timecompleted)
          si tipo==ACTIVITY: acumular(activity, cumple)
          si tipo==COURSE:   acumular(prereq, cumple)
          si tipo==ROLE:     acumular(role, cumple)
          sino (SELF, DATE, UNENROL, DURATION, GRADE): acumular(overall, cumple)
      si role   != null: acumular(overall, role)
      si activity != null: acumular(overall, activity)
      si prereq != null: acumular(overall, prereq)
      si overall == true: completion_completion.mark_complete(timecompleted)
  al final: UPDATE course_completions SET reaggregate = 0 WHERE reaggregate>0 [AND reaggregate<ahora | AND id]
```

`completion_cron_aggregate($method,$data,&$state)` (L1729): ALL ⇒ `state=true` solo si todos true (un false lo fija en false para siempre); ANY ⇒ `true` si alguno true, `false` si ninguno (estado `null` inicial distingue "sin criterios").

Es decir, el modelo efectivo es:

```
curso_completo =  agg_overall( [self, date, duration, grade, unenrol]  ∪  { agg_activity(actividades) , agg_role(roles) , agg_course(prerrequisitos) } )
```

con tres sub-agregaciones propias (actividades, roles, cursos prerequisito) y una global. Cada una ALL/ANY, configurada en `course_completion_aggr_methd`.

### 7.3 Ciclo de vida y cron

| Pieza | Código | Frecuencia / disparador |
|---|---|---|
| Crear `course_completions` | `completion_daily_task` (`lib/classes/task/completion_daily_task.php:46`) | diaria (minuto/hora aleatorios): para usuarios con matrícula activa (`ue.status=0, e.status=0, timestart<now, timeend>now o 0`) y rol de `gradebookroles` **sin** fila → crea `timeenrolled=max(timecreated,timestart)` (el más antiguo entre varias matrículas) y `reaggregate=now` |
| Cumplir criterios por tiempo/nota/prerrequisito + agregar todo | `completion_regular_task` (`lib/classes/task/completion_regular_task.php:46`; `lib/db/tasks.php:153` cada minuto) | recorre `$COMPLETION_CRITERIA_TYPES` ejecutando `cron()` de cada clase y luego `aggregate_completions(0,true)` |
| Marca de "pendiente" | `completion_completion::mark_inprogress` (L130) pone `reaggregate=now` y `timestarted` | lo llama `completion_criteria_completion::mark_complete` (L109-130) cada vez que **un criterio** se cumple |
| Completar curso | `completion_completion::mark_complete` (L158) | **nunca cambia** `timecompleted` si ya existe (idempotente); guarda; dispara `\core\event\course_completed`; envía mensaje `coursecompleted` |
| Caché | `core/coursecompletion` actualizada en `_save()` | — |

> [!warning] La finalización de curso es **monótona**
> Una vez `timecompleted != NULL` no se recalcula (`aggregate_completions` filtra `cco.timecompleted IS NULL`) ni se revoca aunque cambien actividades, notas o criterios. Solo se borra con **reset** (`delete_course_completion_data` / `delete_all_completion_data`) o desbloqueando criterios.

### 7.4 Reset y bloqueo

| Operación | Efecto |
|---|---|
| `delete_course_completion_data` (L884) | Borra `course_completions` + `course_completion_crit_compl` del curso; purga cachés `completion` y `coursecompletion`. Se llama al **desbloquear** criterios (`course/completion.php:91`) |
| `clear_criteria` (L493) | Borra criterios + aggr_methd (y criterios de otros cursos que lo tengan como prerrequisito, salvo `$removetypecriteria=false`) + datos |
| `delete_all_completion_data` (L901) | Reset de curso (`lib/moodlelib.php:5193`): borra `course_modules_completion` + `course_modules_viewed` del curso + datos de curso |
| `delete_all_state($cm)` (L922) | Al borrar o recalcular una actividad: borra su estado y, si era criterio de curso, **borra `crit_compl` de ese criterio y todas las `course_completions` del curso** (fuerza reagregar) |
| `reset_all_state($cm)` (L962) | Recalcula (§5) |
| `is_course_locked` (L875) | `count(course_completion_crit_compl)>0` ⇒ los criterios del curso quedan bloqueados en el formulario; cambiar reglas de actividad también se bloquea si `count_user_data($cm)>0` |

## 8. De la finalización a competencias, insignias y mensajes

```mermaid
flowchart TD
  A[update_state automatic] --> B[internal_set_data]
  B --> C[(course_modules_completion)]
  B --> D[mark_course_completions_activity_criteria]
  D --> E[(course_completion_crit_compl)]
  E --> F[mark_inprogress: reaggregate = now]
  F --> G[aggregate_completions]
  G --> H{ALL/ANY ok?}
  H -- si --> I[completion_completion.mark_complete]
  I --> J[[course_completed]]
  I --> K[mensaje coursecompleted]
  B --> L[[course_module_completion_updated]]
  L --> M[badges: course_module_criteria_review<br/>COMPLETE, PASS o FAIL]
  L --> N[competency: observe_course_module_completion_updated<br/>solo COMPLETE o PASS]
  J --> O[badges: course_criteria_review]
  J --> P[competency: observe_course_completed]
  M --> Q[badge.issue si overall OK]
  O --> Q
  N --> R[competency add_evidence: log, recomendar o completar]
  P --> R
```

Observers registrados en `lib/db/events.php:43-80`: badges (`course_module_completion_updated`, `course_completed`, `badge_awarded`, `user_updated`, `cohort_member_added`, `competency_evidence_created`) y competencias (`observe_course_module_completion_updated` L4651, `observe_course_completed` L4720). Particularidades:

- Competencias reaccionan a `COMPLETE`/`COMPLETE_PASS` (no a FAIL); insignias de actividad (`badges/classes/observer.php:34`) además aceptan `COMPLETE_FAIL`.
- Cada `course_module_competency`/`course_competency` tiene `ruleoutcome`: `NONE`, `EVIDENCE` (`ACTION_LOG`), `RECOMMEND` (log + recomendar), `COMPLETE` (`ACTION_COMPLETE`). Ver [[moodle-finalizacion-competencias-insignias]].
- El hook `after_cm_completion_updated` solo resetea la caché de estado del formato de curso (`course/format/classes/hook_listener.php:108`).

## 9. Interacción con availability

- La condición `completion` consulta `get_data` y por tanto ve **estados 0..3** (ver tabla de verdad en [[moodle-profundo-availability-motor-restricciones]] §5.3).
- Cuando se completa la actividad A del usuario actual, `get_fast_modinfo(...,reset)` reinicia la instancia estática, de modo que **la siguiente lectura de `uservisible` de B** (que depende de A) ya refleja el nuevo estado; **no hay recálculo "push"** hacia B. Para otros usuarios no hay nada cacheado: se recalcula al leer.
- `get_user_activities_with_completion` (L1366) excluye de la lista de actividades con seguimiento las que el usuario no puede ver por **restricciones de grupo/agrupamiento/perfil** (usa `info_module::filter_user_list`), de modo que el **% de progreso** del alumno no cuenta actividades que no le tocan.

## 10. Trampas y casos límite

1. **Sin fila ≠ incompleto "explícito"**: ausencia equivale a 0; el reporte debe hacer `LEFT JOIN`.
2. `completionstate=3` es "completada" para el contador de progreso del criterio de curso **si** la actividad no exige aprobado; pero para availability e=1 **no** lo es.
3. Un `COMPLETE_FAIL` puede volver a `COMPLETE_PASS` al recalificar; no hay estado "bloqueado".
4. `update_state` con `possibleresult` incorrecto puede **omitir** recálculos necesarios (L621); en módulos propios usar `UNKNOWN` ante la duda.
5. `internal_set_data` en bulk **no** dispara evento (badges/competencias no reaccionan).
6. `mark_course_completions_activity_criteria` en modo usuario usa `get_record_sql` ⇒ marca **un** criterio pendiente por llamada; los restantes se completan en la siguiente actualización o por cron.
7. UNENROL: criterio definido pero inoperante.
8. Fechas/duración/nota de curso: latencia hasta **1 minuto** (cron) y solo con `reaggregate>0` ⇒ si `course_completions` no existe aún (usuario recién matriculado, la daily no ha corrido), el primer `mark_complete` de criterio crea la fila vía `mark_inprogress`.
9. Cambiar reglas de una actividad con datos ⇒ "desbloqueo" ⇒ **borrado y recálculo masivo** (síncrono en la petición) ⇒ puede ocultar actividades posteriores que dependían de ello.
10. Caché `core/completion` es solo del usuario conectado; los listados de progreso de docentes (`get_progress_all`, L1496) leen `course_modules_completion` directamente en bloques de 1000 usuarios.

## Lecciones para la nueva plataforma

- **Dos máquinas de estado separadas**: *ActivityCompletion* (por usuario×actividad, con estados `INCOMPLETE/COMPLETE/PASS/FAIL` + `overridden_by`) y *CourseCompletion* (por usuario×curso, monótona). Mantener la separación `viewed` (tabla propia) y `state`.
- **Estado persistido + proyección derivada**: persistir el estado y, aparte, un registro `completion_rule_result(user, cm, rule, state)` para explicar "qué regla falta" sin reconsultar tablas de dominio (Moodle recalcula cada vez en `get_data`).
- **Cálculo incremental por evento + reconciliación periódica**: disparar `update_state` desde eventos (vista, nota, entrega, post, intento) con la misma **pista `possibleresult`** (cortocircuito) y un job de reconciliación (equivalente a `completion_regular_task`) para reglas dependientes del tiempo (fecha, duración) y para recuperar eventos perdidos (bulk).
- **Criterios de curso como árbol de agregación declarativo** (`ALL/ANY` por grupo de criterios + global), en vez de la mezcla actual (tres sub-agregaciones fijas + global). Permitir `AT_LEAST_N` (el XML de Moodle ya contemplaba `fraction/unit`, nunca implementados).
- **Idempotencia**: `mark_complete` no cambia `timecompleted`; mantener la finalización de curso como hecho histórico y modelar la **revocación** como un evento explícito (`CourseCompletionRevoked`) para certificados/insignias.
- **Emitir siempre el evento** incluso en importaciones masivas (con flag `bulk` para procesarlo en lote asincrónico) para no perder insignias/competencias.
- **Outbox transaccional**: `internal_set_data` mezcla escritura, caché, agregación y evento en la misma petición; en Spring usar `@TransactionalEventListener(AFTER_COMMIT)` + tabla `outbox` para competencias/insignias/notificaciones.
- **Unificar `FAIL`**: decidir si "completada-suspensa" es un estado de finalización o una propiedad de la nota; Moodle lo trata distinto según el consumidor (availability vs criterio de curso vs competencias).
- **Reset auditado**: separar "reset de estado" (soft, con histórico) de "borrado". Moodle borra filas; en una plataforma con certificados conviene conservar histórico (`valid_to`).
- Esquema y casos de prueba: [[moodle-profundo-diseno-equivalente-restricciones-finalizacion]].

## Rutas clave en el código

| Tema | Ruta:línea |
|---|---|
| Constantes de estado/modo/agregación | `lib/completionlib.php:~50-110` |
| `completion_info::update_state` | `lib/completionlib.php:574` |
| `internal_get_state` | `lib/completionlib.php:684` |
| `get_grade_completion` | `lib/completionlib.php:747` |
| `set_module_viewed` | `lib/completionlib.php:790` |
| `delete_course_completion_data` / `delete_all_completion_data` / `delete_all_state` / `reset_all_state` | `lib/completionlib.php:884`, `:901`, `:922`, `:962` |
| `get_data` / `get_core_completion_state` / `get_other_cm_completion_data` | `lib/completionlib.php:1007`, `:1147`, `:1193` |
| `internal_set_data` | `lib/completionlib.php:1237` |
| `get_user_activities_with_completion` | `lib/completionlib.php:1366` |
| `inform_grade_changed` / `internal_get_grade_state` | `lib/completionlib.php:1548`, `:1583` |
| `completion_cron_aggregate` / `aggregate_completions` | `lib/completionlib.php:1729`, `:1753` |
| Datos de actividad+vista (UNION) | `lib/completionlib.php:1656` |
| `mark_course_completions_activity_criteria` | `completion/classes/api.php:133` |
| `completion_completion` (`mark_enrolled/inprogress/complete`) | `completion/completion_completion.php:108`, `:130`, `:158` |
| `completion_criteria_completion::mark_complete` | `completion/completion_criteria_completion.php:109` |
| Criterios (cron/review) | `completion/criteria/completion_criteria_{activity:149/205, course:101/155, date:94/150, duration:134/200, grade:114/188, role:106, self:97, unenrol:87}.php` |
| Constantes de tipo de criterio | `completion/criteria/completion_criteria.php:35-93` |
| Reglas propias: base | `completion/classes/activity_custom_completion.php:35`, `:119` |
| Reglas propias: ejemplos | `mod/forum/classes/completion/custom_completion.php`, `mod/quiz/classes/completion/custom_completion.php` |
| Tareas | `lib/classes/task/completion_regular_task.php:46`, `lib/classes/task/completion_daily_task.php:46`, `lib/db/tasks.php:153-169` |
| Disparador por nota | `lib/grade/grade_grade.php:1181` |
| Manual / override WS | `completion/classes/external.php:72`, `:149`; `course/togglecompletion.php` |
| Reset de curso | `lib/moodlelib.php:5193`; `course/completion.php:91` |
| Reset al cambiar reglas | `course/modlib.php:750`; `completion/classes/manager.php:369` |
| Observers | `lib/db/events.php:43-80`; `badges/classes/observer.php:34`, `:116`; `competency/classes/api.php:4651`, `:4720` |
| Cachés | `lib/db/caches.php:280` (`completion`), `:290` (`coursecompletion`) |
| Esquema | `lib/db/install.xml:143-217`, `:322-377`, `:4035`, `:4823` |
