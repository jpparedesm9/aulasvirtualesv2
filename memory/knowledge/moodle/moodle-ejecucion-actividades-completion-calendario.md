---
tipo: conocimiento
estado: vigente
fecha: 2026-10-06
tags: [moodle, moodle5, ejecucion, completion, calendario, eventos]
---

# Ejecución en vivo: finalización automática y calendario

> [!info] Método
> **OBSERVADO** = ejecutado en la instancia Moodle 5.0.11, curso `LIVE_act_comp` (alumnos `act_s1`, `act_s2`, docente `act_teacher`), mediante `add_moduleinfo` (generator), `completion_info::set_module_viewed`, `assign::save_submission/submit_for_grading/save_grade`, API de criterios de curso y la CLI `admin/cli/scheduled_task.php`. **CÓDIGO** = leído. Script: `memory/attachments/moodle-lab/actividades/80_comp_cal.php`; salidas en `resultados/80_comp_cal.txt` y `81_completion_cron.txt`. Teoría: [[moodle-profundo-finalizacion-motor-estados]], [[moodle-finalizacion-competencias-insignias]], [[moodle-mensajeria-calendario-social]], [[moodle-profundo-diseno-equivalente-restricciones-finalizacion]]. Formato de [[moodle-huella-datos-por-flujo]].

---

## 1. Calendario: eventos que crean las actividades (tabla `event`)

Se crearon 6 actividades con fechas (assign, quiz, forum, choice, lesson, workshop) en una sola ejecución (0,16 s CPU; 914 lecturas / 171 escrituras, incluye gradebook): **`event` +13 filas**, todas con `courseid=<curso>`, `userid=<creador, admin>`, `groupid=0`, `component=NULL` y `instance=<id de la instancia del módulo>`.

| Actividad | Campo origen | `eventtype` | `name` (inglés) | `type` (CALENDAR_EVENT_TYPE) |
|---|---|---|---|---|
| assign | `duedate` | `due` | "X is due" | 1 (acción) |
| assign | `gradingduedate` | `gradingdue` | "X is due to be graded" | 1 |
| assign | `allowsubmissionsfromdate`, `cutoffdate` | **ninguno** | - | - |
| quiz | `timeopen` / `timeclose` | `open` / `close` | "X opens" / "X closes" | 0 (estándar) / 1 |
| forum (Moodle 5) | `duedate` | `due` | "X is due" | 1 (`cutoffdate` no crea evento) |
| choice | `timeopen` / `timeclose` | `open` / `close` | "X opens" / "X closes" | 0 / 1 |
| lesson | `available` / `deadline` | `open` / `close` | "X opens" / "X closes" | 0 / 1 |
| workshop | `submissionstart/end`, `assessmentstart/end` | `opensubmission`, `closesubmission`, `openassessment`, `closeassessment` | "X opens for submissions", "deadline for submissions", ... | 0 / 1 / 0 / 1 |
| assign (extensión por alumno) | `assign_user_flags.extensionduedate` | `extension` | "X is due (extension)" | evento **individual**: `userid=alumno` (OBSERVADO en [[moodle-ejecucion-actividades-evaluativas]], paso A8) |

Hallazgos:
- Cada actividad **sincroniza sus eventos** al guardar (`*_update_events`/`calendar_event::create`); el evento se identifica por (`modulename`, `instance`, `eventtype`). Las fechas "abre/cierra" son `type=0/1` (los tipos *acción* aparecen en el bloque "Timeline" del Panel).
- Los eventos de actividad llevan `userid` del último editor, **no** del destinatario; la visibilidad se calcula por `courseid`/`groupid` y capacidades (`moodle/calendar:...`) en lectura. Sólo las extensiones/overrides son de usuario.
- Cada alta de evento emite `\core\event\calendar_event_created` (2 en la creación de la tarea).
- Captura del calendario del alumno: `94-estudiante-calendario-eventos.jpg`.

---

## 2. Finalización por actividad (OBSERVADO)

### 2.1 Finalización por "ver" (completionview=1)
Página con `completion=2` (automática) y `completionview=1`. Acción de alumno: `completion_info::set_module_viewed($cm,$userid)` (lo llama `mod/page/view.php`).

| Paso | Tabla | Efecto |
|---|---|---|
| X1 s1 ve la página (0,03 s CPU, 535 lecturas / 4 escrituras) | `course_modules_viewed` | +1 (`coursemoduleid`, `userid`, `timecreated`): tabla propia de "vistas" (separada del estado) |
| | `course_modules_completion` | +1 con `completionstate=1`, `overrideby=NULL`, `timemodified`; evento `course_module_completion_updated` (x2 con el aviso de vista) |

### 2.2 Finalización por entrega + calificación + ver (assign)
Tarea con `completionview=1`, `completionsubmit=1`, `completionusegrade=1` (las tres reglas deben cumplirse = AND).

| Paso | Observación |
|---|---|
| X3a s1 guarda **borrador** | `assign_submission.status=draft`; **no** hay fila en `course_modules_completion`: la regla "make a submission" se evalúa con `status=submitted`, no con borrador (el generator dejó `submissiondrafts=1`). |
| X3b s1 pulsa Enviar (`submit_for_grading`) | `status=submitted`; sigue sin completarse (falta ver y nota). Nota: `submit_for_grading` devolvió `false` mientras `allowsubmissionsfromdate` estaba en el futuro (1ª ejecución); `save_submission` en cambio guardó igualmente (ver [[moodle-ejecucion-actividades-evaluativas]]). |
| X4 docente califica 75 (`save_grade`) | `assign_grades` +1, `grade_grades.finalgrade=75` + evento `user_graded`; **completionusegrade se satisface pero el estado total sigue en 0** (`get_data` mostró `completionstate=0`, `completiongrade=1`, `viewed=1/0`, `customcompletion.completionsubmit=0/1`). Hay fila con `completionstate=0, timemodified=0`: Moodle crea la fila al evaluar sin completar. |
| X5 s1 ve la tarea | Se cumple la última regla: `course_modules_completion.completionstate=1`; `course_modules_viewed` +1 |

Conclusión: el estado `completionstate` (0 incompleto, 1 completo, 2 completo-aprobado, 3 completo-suspenso) se **recalcula cada vez que cambia cualquiera de las condiciones** (vista, entrega, nota); las condiciones se leen de `course_modules` (`completionview`, `completiongradeitemnumber`, `completionpassgrade`) y de la tabla `customdata`/columnas del propio módulo (`completionsubmit` en `assign`).

### 2.3 Finalización del curso (criterio "actividades")
X2: criterios `activity` para la página y la tarea, agregación ALL (0,02 s; 495 / 4):
- `course_completion_criteria` +2 (`criteriatype=4`, `module='page'|'assign'`, **`moduleinstance` = id del course_module, no de la instancia**).
- `course_completion_aggr_methd` +1 (`criteriatype=4`, `method=1` = ALL).

Al cumplirse la última actividad (X5, 0,03 s CPU; 582 / 13): `course_completion_crit_compl` +2, `course_completions` +1 (con `timestarted` y **`timecompleted` ya informado**, `reaggregate=0`), eventos `course_module_completion_updated` x2, **`course_completed`** y `notification_sent` (mensaje al alumno). Es decir, **el curso se completa de forma síncrona** en la misma petición que cambia la última actividad: no hace falta cron.

### 2.4 Cron de finalización
`php admin/cli/scheduled_task.php --execute='\core\task\completion_regular_task'` (Y1): 0,17 s, 102 consultas, 26,5 MB; recorre los cursos con criterios y agrega usuarios con `reaggregate`>0 o criterios basados en tiempo. En el servidor compartido procesó cursos de otros agentes (2 eventos `course_completed` ajenos): coste = cursos con finalización activa, no sólo el propio. Los criterios que dependen del tiempo (duración de matrícula, fecha) y la reagregación tras cambiar la configuración sí dependen de ese cron (CÓDIGO `lib/classes/task/completion_regular_task.php` -> `aggregate_completions`).

---

## Lecciones para la nueva plataforma
1. Tratar el calendario como una **proyección** de las fechas de actividad (tabla `calendar_event` con `source_type/source_id/event_type`), regenerada al guardar la actividad; las fechas de "apertura" (no accionables) separadas de las "entregas" (accionables); override por alumno/grupo como eventos propios.
2. La finalización debe ser un **motor de reglas por evento** (vista, entrega, nota, aprobado) con estado derivado y materializado (`completion_state`), recalculado al cambiar cualquier regla; evaluar `submitted` y no `draft` para "entrega".
3. Separar **vistas** (`module_view`: hecho puntual, barato) de **estado de finalización** (derivado) como hace Moodle (`course_modules_viewed` vs `course_modules_completion`).
4. Completar el curso **en línea** cuando la última regla basada en eventos se cumple, y reservar el cron sólo para criterios temporales y reagregación masiva; cuidar que `moduleinstance` guarde el id correcto (mezclar id de módulo con id de instancia es una fuente de bugs).
5. Emitir un evento de dominio `CourseCompleted` que dispare notificación, insignia y certificado.

## Qué NO se ejecutó (límites)
- Finalización manual por el alumno, fecha esperada de finalización, restricciones de acceso por finalización, criterio de calificación/duración/fecha de curso y competencias/insignias asociadas.
- Eventos de calendario por *group overrides* de quiz/assign y recordatorios de vencimiento (tareas `calendar` de aviso).
- Finalización "por calificación aprobatoria" (`completionpassgrade`) y por intentos del quiz.

## Rutas clave en el código
- `lib/completionlib.php` (`completion_info::set_module_viewed`, `update_state`, `internal_set_data`, `aggregate_completions`), `completion/criteria/completion_criteria_activity.php`, `lib/classes/task/completion_regular_task.php`, `lib/classes/completion/`, `course/format/classes/`.
- `calendar/lib.php` (`calendar_event::create`, `calendar_get_events`), `lib/classes/calendar/`; sincronizadores por actividad: `mod/assign/lib.php::assign_update_events`, `mod/quiz/lib.php::quiz_update_events`, `mod/forum/lib.php` (`forum_update_calendar`/hooks `mod_forum_core_calendar_*`), `mod/choice/lib.php` (`choice_refresh_events`), `mod/lesson/lib.php::lesson_update_events`, `mod/workshop/lib.php::workshop_calendar_update`.
- `mod/assign/classes/completion/custom_completion.php` (regla `completionsubmit`).
- Script: `memory/attachments/moodle-lab/actividades/80_comp_cal.php`.
