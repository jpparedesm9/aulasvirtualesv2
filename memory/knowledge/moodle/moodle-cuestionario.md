---
tipo: conocimiento
estado: vigente
fecha: 2026-10-06
tags: [moodle, moodle5, evaluacion, quiz, cuestionario, intentos, access-rules]
---

# Moodle 5.0 — Cuestionario (`mod/quiz`)

Parte de [[moodle-00-mapa]]. Se apoya en [[moodle-banco-preguntas]] (qué preguntas) y [[moodle-motor-preguntas]] (cómo se intenta y califica) y publica notas con [[moodle-libro-calificaciones]]. Modelo propuesto: [[moodle-evaluacion-modelo-postgresql]].

## 1. Modelo de datos (`mod/quiz/db/install.xml`)

| Tabla | Campos clave | Notas |
|---|---|---|
| `quiz` | `timeopen`, `timeclose`, `timelimit`, `overduehandling` (`autosubmit`/`graceperiod`/`autoabandon`), `graceperiod`, `preferredbehaviour`, `canredoquestions`, `attempts` (0=ilimitado), `attemptonlast`, `grademethod`, `grade` (máx. del quiz), `sumgrades` (suma de maxmarks), `decimalpoints`, `questiondecimalpoints`, `questionsperpage`, `navmethod` (`free`/`sequential`), `shuffleanswers`, `delay1/delay2`, `password`, `subnet`, `browsersecurity`, `allowofflineattempts`, `precreateattempts`, columnas `review*` (bitmasks), `completion*` | Configuración global de la actividad |
| `quiz_sections` | `quizid`, `firstslot`, `heading`, `shufflequestions` | Secciones por rango de slot; cada quiz tiene >= 1 |
| `quiz_slots` | `quizid`, `slot`, `page`, `displaynumber`, `requireprevious`, `maxmark`, `quizgradeitemid` | **No tiene `questionid`**: la pregunta se une por `question_references` / `question_set_references` con `component='mod_quiz'`, `questionarea='slot'`, `itemid=quiz_slots.id` (ver [[moodle-banco-preguntas]]) |
| `quiz_grade_items` | `quizid`, `sortorder`, `name` | Subtotales por grupo de slots (`quiz_slots.quizgradeitemid`); se calculan en el intento (`grade_calculator::compute_grade_item_totals()`) pero **no** son ítems del libro |
| `quiz_attempts` | `quiz`, `userid`, `attempt` (nº), `uniqueid` (FK única a `question_usages.id`), `layout` (texto), `currentpage`, `preview`, `state`, `timestart`, `timefinish`, `timemodified`, `timemodifiedoffline`, `timecheckstate`, `sumgrades`, `gradednotificationsenttime` | Un intento = un `question_usage` |
| `quiz_grades` | `quiz`, `userid`, `grade`, `timemodified` | Nota final **agregada por usuario** (según `grademethod`), escalada a `quiz.grade`; cache que se publica al libro |
| `quiz_feedback` | `quizid`, `feedbacktext`, `mingrade`, `maxgrade` | Retroalimentación global por rango de nota |
| `quiz_overrides` | `quiz`, `groupid` o `userid`, `timeopen`, `timeclose`, `timelimit`, `attempts`, `password` | Excepciones por usuario/grupo (caché `override_cache`, `override_manager`) |
| `quiz_reports` | `name`, `displayorder`, `capability` | Registro de plugins de informe |
| `quizaccess_seb_quizsettings`, `quizaccess_seb_template` | Config de Safe Exam Browser | ver §6 |

### ERD (cuestionario + banco + motor)

```mermaid
erDiagram
  quiz ||--o{ quiz_sections : tiene
  quiz ||--o{ quiz_slots : tiene
  quiz ||--o{ quiz_grade_items : subtotales
  quiz ||--o{ quiz_attempts : intentos
  quiz ||--o{ quiz_overrides : excepciones
  quiz ||--o{ quiz_feedback : rangos
  quiz ||--o{ quiz_grades : "nota final"
  quiz_grade_items ||--o{ quiz_slots : agrupa
  quiz_slots ||--o| question_references : "itemid (area slot)"
  quiz_slots ||--o| question_set_references : "itemid (aleatoria)"
  question_references }o--|| question_bank_entries : "entry + version?"
  question_set_references }o--|| question_categories : "filtercondition"
  question_bank_entries ||--o{ question_versions : versiones
  question_versions }|--|| question : definicion
  question_categories ||--o{ question_bank_entries : contiene
  quiz_attempts ||--|| question_usages : uniqueid
  question_usages ||--o{ question_attempts : "slot"
  question_attempts }o--|| question : "questionid (version)"
  question_attempts ||--o{ question_attempt_steps : "sequencenumber"
  question_attempt_steps ||--o{ question_attempt_step_data : "name/value"
  quiz_attempts }o--|| user : userid
```

### `layout` del intento

Cadena `"1,2,0,3,4,0"`: números = **slots** en orden (ya barajados/seleccionados), `0` = salto de página. `quiz_attempt::determine_layout()` la explota por `explode(',0', ...)`. Así cada intento tiene su propia composición y paginación sin tablas extra.

## 2. Ciclo de vida del intento (`mod/quiz/classes/quiz_attempt.php`)

Estados (constantes `NOT_STARTED`, `IN_PROGRESS`, `OVERDUE`, `SUBMITTED`, `FINISHED`, `ABANDONED`; `NOT_STARTED` y `SUBMITTED` son nuevos en 5.0, MDL-68806):

```mermaid
stateDiagram-v2
  [*] --> notstarted: precreate_attempts (tarea, antes de timeopen)
  [*] --> inprogress: quiz_attempt_save_started
  notstarted --> inprogress: el usuario empieza
  inprogress --> submitted: process_submit
  submitted --> finished: process_grade_submission
  inprogress --> overdue: process_going_overdue (graceperiod)
  overdue --> submitted: envio dentro de gracia
  overdue --> abandoned: pasa graceperiod
  inprogress --> abandoned: autoabandon
  inprogress --> submitted: autosubmit al vencer
```

- **Creación**: `quiz_prepare_and_start_new_attempt()` (`mod/quiz/locallib.php:2085`) -> `quiz_create_attempt()` -> `quiz_start_new_attempt()` (elige preguntas: para slots aleatorios usa `random_question_loader`, baraja secciones con `shufflequestions`, construye `layout`) -> `quiz_attempt_save_started()` (o `quiz_attempt_save_not_started()` para pre-crear). Si el intento previo está sin terminar se reutiliza.
- **Envío** (nuevo en 5.0): `process_submit()` guarda las respuestas (`quba->process_all_actions`), fija `timefinish` y `state=submitted`; luego `process_grade_submission()` hace `quba->finish_all_questions()`, `sumgrades = quba->get_total_mark()`, `state=finished`, `recompute_final_grade()` (-> `quiz_grades` + `quiz_grade_item_update`) y llama `access_manager->current_attempt_finished()`. Dos pasos permiten calificar en segundo plano (`mod/quiz/classes/task/grade_submission.php`). `process_finish()` está deprecado.
- **Tiempo**: `access_manager->get_end_time($attempt)` = mínimo entre `timeclose` y `timestart + timelimit`. `handle_if_time_expired()` aplica `overduehandling`: `autosubmit` (envía y califica con `timefinish`=cierre), `graceperiod` (pasa a `overdue`; en `graceperiod` segundos permite enviar; luego `abandon`), `autoabandon`. `quiz_attempts.timecheckstate` es el próximo instante que el cron (`update_overdue_attempts`) debe revisar; `NULL` = nunca.
- **Navegación**: `navmethod='sequential'` impide volver atrás; `questionsperpage` + `quiz_slots.page`; `requireprevious` bloquea hasta contestar la previa.
- **Revisión**: `display_options::make_from_quiz($quiz,$when)` con las 4 fases `DURING=0x10000`, `IMMEDIATELY_AFTER=0x01000`, `LATER_WHILE_OPEN=0x00100`, `AFTER_CLOSE=0x00010`; cada columna `review*` es un bitmask de esas fases (intento, corrección, nota, feedback específico/general, respuesta correcta, feedback global). `quiz_grade_item_update` deriva `grade_items.hidden` de aquí (§ [[moodle-libro-calificaciones]]).
- **Autoguardado**: `mod/quiz/autosave.ajax.php` + `process_all_autosaves`.

## 3. Notas

- Nota de intento: `sumgrades` (suma de `mark = fraction*maxmark`). Nota del quiz: `quiz_rescale_grade($sumgrades,$quiz)` = `sumgrades * quiz.grade / quiz.sumgrades`.
- `grademethod` (`mod/quiz/lib.php:61`): `QUIZ_GRADEHIGHEST`(1), `QUIZ_GRADEAVERAGE`(2), `QUIZ_ATTEMPTFIRST`(3), `QUIZ_ATTEMPTLAST`(4); implementado en `grade_calculator::compute_final_grade_from_attempts()` (`mod/quiz/classes/grade_calculator.php:209`).
- `grade_calculator` también: `recompute_quiz_sumgrades()`, `recompute_all_attempt_sumgrades()`, `recompute_all_final_grades()`, `update_quiz_maximum_grade($newgrade)` (reescala `quiz_grades` y `quiz_feedback`). Cambiar maxmark de un slot -> recalcula todo.
- Regrade de intentos: informe Overview (`mod/quiz/report/overview/report.php`, acciones `dryrunregrade`/`regrade`) -> `quba->regrade_all_questions()`.
- Calificación manual: informe `grading` crea steps `-comment/-mark`; luego `quiz_attempt::process_...` recalcula `sumgrades` y notifica (`quiz_notify_attempt_manual_grading_completed`).
- Vista previa: `quiz_attempts.preview=1`, no cuenta ni publica nota (`quiz_delete_previews`).

## 4. Preguntas aleatorias (resumen operativo)

`quiz_slots` con `question_set_references` (`filtercondition` JSON con categoría, subcategorías, tags). Al iniciar el intento `random_question_loader::get_next_filtered_question_id()` elige entre preguntas `ready` priorizando las **menos usadas por el usuario** en intentos previos del quiz. Si no hay suficientes: error `notenoughrandomquestions`. Estructura editable en `mod/quiz/classes/structure.php` (`add_random_questions`, `add_question`, `move_slot`, secciones, `update_slot_maxmark`, `populate_grade_items`).

## 5. Reglas de acceso (`mod/quiz/accessrule/*`, plugins `quizaccess_*`)

Base `mod_quiz\local\access_rule_base` (`mod/quiz/classes/local/access_rule_base.php`); gestor `mod_quiz\access_manager`. Contrato por regla: `make()` (devuelve null si no aplica), `prevent_access()`, `prevent_new_attempt($numprev,$last)`, `is_finished()`, `description()`, `end_time($attempt)`, `time_left_display()`, preflight (`is_preflight_check_required`, `add_preflight_check_form_fields`, `validate_preflight_check`), `attempt_must_be_in_popup()`, `setup_attempt_page()`, `get_superceded_rules()`, `add_settings_form_fields()/save_settings()/get_settings_sql()`.

| Regla | Qué impone |
|---|---|
| `openclosedate` | Ventana `timeopen`/`timeclose` |
| `timelimit` | `quiz.timelimit`; aporta `end_time` y cuenta atrás |
| `numattempts` | Máximo de intentos (`attempts`), usa overrides |
| `delaybetweenattempts` | `delay1` (tras intento 1) y `delay2` (resto) |
| `password` | Contraseña de acceso (preflight) |
| `ipaddress` | `subnet` (CIDR, rangos) |
| `securewindow` | Pop-up seguro JS (`browsersecurity='securewindow'`) |
| `seb` | **Safe Exam Browser**: `quizaccess_seb_quizsettings` (`requiresafeexambrowser`, `allowedbrowserexamkeys`, `showsebdownloadlink`, URL filtering `expressionsallowed/blocked`, `quitpassword`, etc.) + `quizaccess_seb_template`; valida cabeceras `HTTP_X_SAFEEXAMBROWSER_CONFIGKEYHASH` y `..._REQUESTHASH` en `seb_access_manager` (`config_key.php`); genera enlace `sebs://` (`link_generator.php`) |
| `offlineattempts` | Intentos sin conexión desde la app móvil (`allowofflineattempts`, `timemodifiedoffline`); requiere `enablemobilewebservice`; rechaza enviar si el servidor tiene datos más nuevos |

Orden y combinación: el `access_manager` instancia todas las reglas aplicables y evalúa en cadena; mensajes agregados en página de inicio; una regla puede declarar a otras como reemplazadas (`get_superceded_rules`; hook de extensión, ninguna regla del núcleo lo usa).

## 6. Informes (`mod/quiz/report/*`, plugins `quiz_*`)

| Informe | Función |
|---|---|
| `overview` | Tabla de intentos con nota, estados, filtro por grupo/estado; **regrade** y borrado masivo |
| `responses` | Respuestas por intento y pregunta (resumen, respuesta correcta); descarga |
| `statistics` | Análisis de ítems: facilidad, desviación, índice de discriminación, eficiencia, coeficiente de error; cálculo en `report/statistics/classes/calculator.php` (`calculate($quizid,$whichattempts,...)`), cacheado en `question_statistics`; tareas de limpieza `report/statistics/classes/task` |
| `grading` | Calificación manual por pregunta (essay): lista intentos que `needsgrading`, ordena, califica en lote |

Base `attemptsreport` (`mod/quiz/report/attemptsreport*.php`) con `attemptsreport_table` (SQL con `qubaid_condition`) y opciones persistentes por usuario.

## 7. Notificaciones y tareas (`mod/quiz/classes/task`)

`update_overdue_attempts` (cron: revisa `timecheckstate`), `precreate_attempts` (tarea programada: crea intentos `notstarted` antes de `timeopen` según el ajuste avanzado `precreateperiod`, y `quiz.precreateattempts` por quiz), `grade_submission` (califica intentos `submitted`), `queue_all_quiz_open_notification_tasks`, `send_quiz_open_soon_notification_to_user`, `quiz_notify_attempt_manual_grading_completed`.

> [!warning] Escala
> Los intentos grandes (muchas preguntas x miles de estudiantes) cargan `question_attempts`/`steps` pesados. Moodle evita cargar objetos con `qubaid_condition` (subconsultas) y paginación en informes; precrear intentos y calificar en tarea de fondo mitigan los picos del inicio y fin de examen.

## Lecciones para la nueva plataforma

- **Replicar** `quiz_slots` que referencian preguntas por `(entry_id, version|NULL)` o por filtro (aleatorias) y **nunca** por `question.id`; el intento fija `question_version_id` al iniciar (inmutabilidad para revisión/regrade).
- **Replicar** la máquina de estados del intento `NOT_STARTED -> IN_PROGRESS -> OVERDUE? -> SUBMITTED -> FINISHED | ABANDONED`, **separando envío (rápido, durable) de calificación (asíncrona)**: `POST /attempts/{id}/submit` responde 202 y un worker (Spring `@Async`/cola) califica. Guardar `deadline_at` precalculado y `next_check_at` indexado (equivalente a `timecheckstate`) para un job barato que cierre vencidos.
- **Replicar** `layout` como array JSON `[[slot,...],[...]]` por intento (paginación y barajado por estudiante) en `quiz_attempts.layout jsonb`.
- **Replicar** access rules como **cadena de políticas** (`AccessRule` beans: ventana, límite de tiempo, nº intentos, retraso, contraseña, IP/CIDR, SEB/proctoring, offline) con contrato `evaluate(context) -> allow/deny/preflight`; los overrides por usuario/grupo (`quiz_overrides`) se resuelven antes de evaluar.
- **Replicar** las 4 fases de revisión (`DURING`, `IMMEDIATELY_AFTER`, `LATER_WHILE_OPEN`, `AFTER_CLOSE`) como `review_options` por fase (tabla o jsonb) y aplicarlas en el DTO del servidor (no en el cliente).
- **Evitar** `quiz_grades` como única fuente: mantenerla como cache derivada de intentos (`grademethod`) y emitir un evento `QuizGradeChanged` hacia el libro ([[moodle-libro-calificaciones]]).
- **Evitar** el cron único de Moodle: Spring Batch/Quartz con locks (ShedLock) para `overdue`, precreación y notificaciones.
- **Next.js**: pantalla de intento con autosave debounced + `sequence_check`, temporizador sincronizado con `deadline_at` del servidor; bloqueo SEB/IP en el middleware/gateway; informes de estadística como consultas SQL materializadas (facility, discrimination).

## Rutas clave en el código

- `mod/quiz/db/install.xml`, `mod/quiz/lib.php` (`quiz_grade_item_update` 670, `quiz_get_best_grade` 372, constantes), `mod/quiz/locallib.php` (`quiz_create_attempt` 101, `quiz_start_new_attempt` 161, `quiz_attempt_save_started` 359, `quiz_rescale_grade` 617, `quiz_prepare_and_start_new_attempt` 2085).
- `mod/quiz/classes/quiz_attempt.php` (`process_submit` 1864, `process_grade_submission` 1903, `handle_if_time_expired` 1640), `quiz_settings.php`, `structure.php`, `grade_calculator.php`, `access_manager.php`, `question/display_options.php`, `question/bank/qbank_helper.php`.
- `mod/quiz/accessrule/{openclosedate,timelimit,numattempts,delaybetweenattempts,password,ipaddress,securewindow,seb,offlineattempts}/`, `mod/quiz/classes/local/access_rule_base.php`.
- `mod/quiz/report/{overview,responses,statistics,grading}/`, `mod/quiz/report/attemptsreport.php`.
- `mod/quiz/classes/task/*`, `mod/quiz/UPGRADING.md` (estados NOT_STARTED/SUBMITTED, 5.0).
- `mod/quiz/attempt.php`, `processattempt.php`, `review.php`, `startattempt.php`, `summary.php`, `autosave.ajax.php` — controladores de página.
