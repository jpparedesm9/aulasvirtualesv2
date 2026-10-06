---
tipo: conocimiento
estado: vigente
fecha: 2026-10-06
tags: [moodle, moodle5, ejecucion, evaluativas, assign, lesson, workshop]
---

# Ejecución en vivo: actividades evaluativas (Tarea, Lección, Taller)

> [!info] Método
> Todo lo marcado **OBSERVADO** se ejecutó en la instancia Moodle 5.0.11 (PostgreSQL) con cursos propios `LIVE_act_assign`, `LIVE_act_lesson`, `LIVE_act_workshop` y usuarios `act_teacher`, `act_s1..s4`. Las acciones de usuario se hicieron con la API PHP real (`assign::save_submission`, `mod_lesson_external::process_page`, `mod_workshop_external::update_assessment`...) y algunas con navegador (Playwright). Lo marcado **CÓDIGO** se leyó en el fuente y no se ejecutó. Formato heredado de [[moodle-huella-datos-por-flujo]]; contexto en [[moodle-laboratorio-ejecucion-real]]. Scripts en `memory/attachments/moodle-lab/actividades/` (`10_assign.php`, `30_lesson.php`, `40_workshop.php`, `lib.php`) y salidas crudas en `resultados/`.

> [!warning] Ruido en los conteos
> Los deltas por tabla son **globales** y otros agentes escribían en paralelo (role_assignments, question_*, quiz_attempts, logstore...). En las tablas siguientes sólo se listan las filas atribuibles a la acción. Tiempos: CPU de PHP del proceso (`getrusage`), `reads/writes` = consultas DML que cuenta `$DB`.

Notas relacionadas: [[moodle-tareas]], [[moodle-otras-actividades-evaluativas]], [[moodle-libro-calificaciones]], [[moodle-profundo-calificaciones-agregacion]], [[moodle-ejecucion-actividades-completion-calendario]].

---

## 1. TAREA (assign)

### 1.1 Configuración usada
Curso `LIVE_act_assign`. Creación con el mismo camino que el formulario `modedit.php` (`add_moduleinfo`, vía generator): `assignsubmission_onlinetext` + `assignsubmission_file` (2 archivos) + `assignfeedback_comments` + `assignfeedback_file`, `submissiondrafts=1`, `markingworkflow=1`, `attemptreopenmethod=manual`, `maxattempts=3`, `duedate=+3d`, `allowsubmissionsfromdate=-1h`, `cutoffdate=+5d`, `gradingduedate=+7d`, `grade=100`.

### 1.2 Pasos y huella (OBSERVADO)

| Paso | Acción | Filas creadas / modificadas | CPU / consultas (r/w) |
|---|---|---|---|
| A1 | Crear la tarea | `course_modules` +1, `context` +1, `assign` +1, **`assign_plugin_config` +13** (una fila por plugin x opción: `enabled`, `maxfilesubmissions`...), `grade_items` +1 (`itemmodule=assign`, grademax 100) + categoría de curso, `event` +2 (`due` y `gradingdue`), `grade_items_history` +… | 0,05 s; 597 / 45 |
| A2 | Estudiante guarda borrador (texto + archivo) | `assign_submission` +1 (`status=draft`, `attemptnumber=0`, `latest=1`, `groupid=0`), `assignsubmission_onlinetext` +1, `assignsubmission_file` +1 (`numfiles`), `files` +4 (`submission_files` + directorio + versión en borrador), `grade_grades` +1 (fila vacía) | 0,05 s; 614 / 16 |
| A3 | Estudiante pulsa "Enviar tarea" | `assign_submission.status` pasa a `submitted` (UPDATE), `notifications` +1 (aviso al docente), **`assign_user_mapping` +4** (id "ciego" por usuario, se crea de forma perezosa para el flujo de calificación anónima/workflow) | 0,06 s; 551 / 8 |
| A4 | Docente califica 80 + comentario con `workflowstate=inmarking` | `assign_grades` +1 (`grade=80`, `grader`), `assign_user_flags` +1 (`workflowstate=inmarking`), `assignfeedback_comments` +1; **`grade_grades.finalgrade` sigue NULL** (el gradebook NO se actualiza mientras el estado no sea "released") | 0,04 s; 561 / 8 |
| A5 | Workflow -> `released` | `assign_user_flags.workflowstate=released`; `grade_grades.finalgrade=80`, `grade_grades_history` +2; evento `user_graded` | 0,05 s; 593 / 9 |
| A6 | Docente abre 2º intento (`addattempt=1`) | `assign_submission` +1 (`attemptnumber=1`, `status=reopened`, `latest=1`), la anterior pasa a `latest=0` | 0,05 s; 624 / 11 |
| A7 | Estudiante envía intento 2 | nueva fila `assignsubmission_onlinetext`/`_file` con `submission` = id del intento 2 (los plugins guardan **por intento**, no se pisa el contenido previo); `assign_submission.status=submitted` | 0,06 s; 598 / 12 |
| A8 | Extensión a s2 (`save_user_extension`) | `assign_user_flags.extensionduedate` (fila por usuario), **`event` +1** (`eventtype=extension`, `userid=s2`, "is due (extension)") | 0,04 s; 499 / 4 |
| A9 | s2 guarda envío tras `cutoffdate` con extensión | `assign_submission` +1 + plugins; `submissions_open(s2)` = true, `submissions_open(s3)` = false | 0,04 s; 598 / 11 |
| B1 | Tarea grupal (`teamsubmission=1`) + grupo con s1 y s2 | `groups` +1, `groups_members` +2, `assign` +1 (`teamsubmission=1`), `event` +1 | 0,05 s |
| B2 | s1 entrega por el grupo | **3 filas** en `assign_submission`: una de grupo (`userid=0`, `groupid=1`) + una por cada miembro (`userid=s1/s2`, `groupid=0`) con el mismo estado; texto en `assignsubmission_onlinetext` ligado a la fila de grupo | 0,04 s; 629 / 21 |
| B3 | Docente califica con "aplicar a todo el grupo" | `assign_grades` +2 (una por miembro, 70), `grade_grades.finalgrade=70` para s1 y s2; s3 (fuera del grupo) queda `NULL` | 0,05 s; 650 / 18 |

Eventos de log observados (`logstore_standard_log`): `course_module_created`, `calendar_event_created` x2, `grade_item_created`, `assignsubmission_onlinetext\event\submission_created` + `assessable_uploaded`, `assignsubmission_file\event\submission_created`, `mod_assign\event\assessable_submitted`, `workflow_state_updated`, `submission_graded`, `core\event\user_graded` (x2 por fila del gradebook), `extension_granted`.

**Adhoc/cron generadas:** ninguna por parte de assign; el aviso de entrega se manda en línea (`message_send` -> `notifications` + `message_popup_notifications`). Con correo desactivado el procesador email no escribe nada.

### 1.3 UI en navegador (OBSERVADO, Playwright)
En `LIVE_act_comp` el estudiante s2 abrió *Edit submission*, escribió texto y pulsó *Save* y luego *Submit assignment* + confirmar (capturas `80-estudiante-tarea-estado.jpg`, `81-estudiante-tarea-editar-envio.jpg`, `82-estudiante-tarea-enviada.jpg`). Resultado: `assign_submission.status=submitted`. Al abrir después el **calificador** (`action=grader`) como docente se insertó `assign_grades(userid=s2, grade=-1, grader=-1)` **sin que el docente calificara nada** (`83-docente-tarea-calificador.jpg`): la fila "-1" es el marcador de "sin nota" y hay que filtrarla en la migración.

### 1.4 Hallazgos
- **Las reglas de fechas viven en el controlador, no en `save_submission()`** (CÓDIGO: `process_save_submission` y `edit_submission_page` comprueban `submissions_open()`; `save_submission` no). OBSERVADO: tras el `cutoffdate`, `save_submission` de s3 devolvió `true` y creó un borrador, mientras que `submissions_open(s3)=false`. `submit_for_grading` sí comprueba (línea ~6885). En la nueva plataforma las ventanas de tiempo deben validarse en la capa de servicio.
- Estados de entrega = `assign_submission.status` (`new`, `draft`, `submitted`, `reopened`) + versión por `attemptnumber`/`latest`; el estado de calificación = `assign_user_flags.workflowstate` (`inmarking`, `readyforreview`, `inreview`, `readyforrelease`, `released`). Con `markingworkflow=1` el gradebook sólo se rellena al llegar a `released` (comprobado: A4 deja `finalgrade=NULL`).
- La **entrega grupal duplica filas** (grupo + una por miembro) y la calificación se "propaga" copiando `assign_grades` por miembro.
- La **extensión** es un `assign_user_flags.extensionduedate` más un evento de calendario individual (`event.userid=alumno`, `eventtype=extension`).
- `assign_plugin_config` (EAV de 13 filas por instancia) es el patrón de configuración de subplugins: modelo equivalente = JSONB por actividad.

---

## 2. LECCIÓN (lesson)

### 2.1 Configuración
`LIVE_act_lesson`: lección `grade=100`, `maxattempts=3`, `retake=1`, `custom=1` (puntuación personalizada), `ongoing=1`, `progressbar=1`. Cuatro páginas creadas con el generator (`lesson_page::create`, el mismo código del editor): P1 *branch table* con 2 botones ("Ruta A", "Ruta B"), P2 verdadero/falso, P3 opción múltiple, P4 contenido de la ruta B. Las ramas se fijaron por SQL tras crear las páginas (el generator no resuelve ids): P1.A -> P2, P1.B -> P4, P3 correcta -> fin (`LESSON_EOL = -9`). Navegación = `lesson_answers.jumpto` (valores relativos: `0` esta página, `-1` siguiente, `-9` fin, o id de página).

### 2.2 Huella (OBSERVADO)

| Paso | Efecto en tablas |
|---|---|
| L1 crear lección | `lesson` +1, `course_modules` +1, `grade_items` +1 (grademax 100), 0 páginas. 0,05 s |
| L2 4 páginas | `lesson_pages` +4 (lista doblemente enlazada `prevpageid`/`nextpageid`, `qtype` 20=branch, 2=T/F, 3=multichoice), `lesson_answers` +7 (respuesta **y** salto **y** puntuación `score` en la misma fila: la opción es una "respuesta con destino"). 0,03 s |
| L3 s1 intento 1 (Ruta A, T/F mal, T/F bien, MC bien, finish) | `lesson_timer` +1 (`starttime`, `lessontime`, `completed`), `lesson_branch` +1 (rastro de la rama tomada), **`lesson_attempts` +3** (1 por respuesta enviada, incluida la fallida: `correct`, `answerid`, `useranswer`, `retry=0`), `lesson_grades` +1 (`grade=100`), `grade_grades.finalgrade=100`. 0,12 s; 698 / 23 |
| L4 retake: Ruta B -> P4 -> fin | `lesson_timer` +1, `lesson_branch` +2 con **`retry=1`**; **no hay nueva fila en `lesson_grades`** (no se contestó ninguna pregunta; la nota 100 previa permanece). 0,03 s |
| L5 s2: Ruta A, T/F mal+bien, MC mal | `lesson_attempts` +3 (T/F `correct=0`, T/F `correct=1`, MC `correct=0`), `lesson_grades` +1 (`grade=50`: 1 punto de 2 posibles), `grade_grades.finalgrade=50`. 0,07 s |

Eventos: `lesson_started`, `question_answered` x3, `lesson_ended`, `user_graded`, `page_created` x4. Cron/adhoc: ninguna.

### 2.3 Hallazgos
- Para procesar una página por API hay que enviar **los campos del formulario Moodle** (`_qf__lesson_display_answer_form_truefalse=1`, `id=<cmid>`, `pageid`, `answerid`) porque el motor lee `$_POST` con `moodleform::get_data()`; en la rama (*branch table*) el campo es `jumpto` (id de página destino), no el id de respuesta. Enviar sólo `answerid` produce "no answer given". Es el contrato que usa también la app móvil (ver [[moodle-profundo-contrato-app-movil-api]]).
- Una pregunta fallida con salto "esta página" **no abandona la página**, pero cada intento queda registrado (`lesson_attempts` guarda el historial de respuestas, incluidas las fallidas; en L3 la nota quedó en 100 con 3 filas de intento: 1 fallida + 2 correctas).
- `lesson_branch` guarda el recorrido de contenido; `lesson_attempts.retry` numera los reintentos del alumno; la nota final = `lesson_grades` (puntos/posibles x `grade`) y se sincroniza con `grade_grades` en el `finish`.
- El estudiante en navegador ve la página inicial con los botones de la *branch table* (`86-estudiante-leccion-rama.jpg`).

---

## 3. TALLER (workshop)

### 3.1 Configuración
`LIVE_act_workshop`: estrategia `accumulative` con 2 dimensiones (Claridad, Contenido; 10 pts, pesos 1 y 2), evaluación `best`, `grade=80` (nota de envío) + `gradinggrade=20` (nota de evaluación). Las dimensiones se insertaron por SQL en `workshopform_accumulative` (equivalente al formulario *Edit assessment form*).

### 3.2 Fases y huella (OBSERVADO, 4 estudiantes)

| Paso | Acción | Huella |
|---|---|---|
| W1 | Crear taller | `workshop` +1 (`phase=10`), `grade_items` +2: **itemnumber 0 = nota del envío (max 80)** y **itemnumber 1 = nota de evaluación (max 20)** |
| W3 | `switch_phase(20)` | `workshop.phase=20`; evento `phase_switched` |
| W4 | 4 envíos (`add_submission`) | `workshop_submissions` +4 (`authorid`, `title`, `content`, `grade` NULL); eventos `submission_created`+`submission_updated`+`assessable_uploaded` |
| W5 | fase 30 | sólo cambia `phase` |
| W6 | Asignación de pares: cada alumno evalúa a los otros 3 (`add_allocation`) | `workshop_assessments` +12 (`submissionid`, `reviewerid`, `weight=1`, `grade` NULL) |
| W7 | 12 evaluaciones (`update_assessment`) | `workshop_grades` +24 (una fila por dimensión: `dimensionid`, `grade`, `peercomment`), `workshop_assessments.grade` = nota agregada de la rúbrica sobre 100 (p. ej. dim. 10 y 10 -> 100; 2 y 3 con pesos 1:2 -> 26,67) |
| W8 | fase 40 (evaluation) | sólo `phase` |
| W9 | "Recalcular": `aggregate_submission_grades` + `workshop_best_evaluation::update_grading_grades(comparison=5)` + `aggregate_grading_grades` | `workshop_submissions.grade` (media ponderada de las notas recibidas), `workshop_assessments.gradinggrade` (calidad del evaluador, 0-100), `workshop_aggregations` +4 (`gradinggrade` por alumno), `workshopeval_best_settings` +1. 0,03 s |
| W10 | fase 50 (closed) | `grade_grades` +8 (4 por item), `user_graded` x12, `grade_items_history`. 0,07 s; 794 / 74 |

Resultados numéricos del cálculo (OBSERVADO): s1 recibe 96,67 / 93,33 / 26,67 -> nota de envío 72,22 (x 0,8 = 57,78 en el libro). El alumno s4, que puso notas atípicas (2 y 3), recibió `gradinggrade` 42,9 / 45,9 / 39,9 en sus tres evaluaciones; su nota de evaluación en el libro = 8,58 de 20, frente a 19,6-19,99 de los otros tres. Con **solo 2 evaluadores por envío** el algoritmo `best` dio 100 a todos (una corrida previa, `resultados/40_workshop_2rev.txt`): con dos evaluaciones ambas están equidistantes de la media, ambas son "las mejores" y la distancia a la mejor es 0.

### 3.3 Hallazgos
- **Las notas del taller NO llegan al gradebook hasta pasar a la fase `closed`** (en W9 existían `workshop_submissions.grade` y `gradinggrade` pero `grade_grades` sólo se llenó en W10).
- El algoritmo `best` (CÓDIGO `mod/workshop/eval/best/lib.php::process_assessments`): normaliza cada dimensión a 0-100, calcula la evaluación media hipotética, toma la(s) evaluación(es) más cercana(s) como referencia y puntúa a cada evaluador como `100 - distancia` con `distancia = media_ponderada(|delta| * delta^2 / (comparison * varianza))`; la varianza se limita inferiormente a 0,01. **Requiere >= 3 evaluadores por envío** para discriminar.
- Estado "fase" = un único entero en `workshop.phase` (10/20/30/40/50); las transiciones a `assessment` pueden hacerse automáticas por fecha (cron `phaseswitchassessment`, CÓDIGO).
- Captura: `87-docente-taller-cerrado.jpg` (tablero de fases con los contadores *expected/calculated*).

---

## Lecciones para la nueva plataforma
1. **Separar entrega, calificación y publicación**: `assign_submission` (estado), `assign_grades` + `assign_user_flags` (calificación y workflow) y `grade_grades` (publicación). El workflow de calificación es una máquina de estados que condiciona cuándo se publica la nota.
2. Validar **ventanas de tiempo en el servicio de dominio** (entrega, cutoff, extensión) y no sólo en el controlador; el diseño de Moodle permite saltarse el cutoff vía API interna.
3. Modelar **intento = fila versionada** (`attemptnumber`, `latest`) con contenido por plugin ligado al intento; una entrega grupal = una fila de grupo + proyección a miembros (mejor: relación `submission_group` sin duplicar estado).
4. Evitar filas "centinela" (`grade=-1`, `grader=-1`) creadas al abrir la pantalla de calificación: usar NULL/ausencia de fila.
5. Para lecciones modelar un **grafo de páginas** con aristas explícitas (tabla `page_edge`: origen, destino, condición, puntuación) en vez de `jumpto` entero con valores mágicos (-1, -9, 0); registrar intentos por respuesta y rastro de ramas por reintento.
6. El taller es un **proceso de varias fases con cálculo diferido**: guardar notas intermedias (agregado de envío, calidad del evaluador) y publicar al libro sólo al cerrar; exigir un mínimo de evaluadores (>= 3) o degradar el algoritmo `best`.
7. La configuración de subplugins como EAV (`assign_plugin_config`) se puede sustituir por JSONB validado por esquema.

## Rutas clave en el código
- `mod/assign/locallib.php`: `assign::save_submission`, `submit_for_grading`, `save_grade`, `save_user_extension`, `submissions_open`, `process_save_submission`, `add_attempt`.
- `mod/assign/submission/onlinetext|file`, `mod/assign/feedback/comments|file`, `mod/assign/lib.php` (`assign_update_events`).
- `mod/lesson/locallib.php` (`lesson::process_page_responses`), `mod/lesson/pagetypes/{branchtable,truefalse,multichoice}.php`, `mod/lesson/classes/external.php` (`launch_attempt`, `process_page`, `finish_attempt`).
- `mod/workshop/locallib.php` (`workshop::switch_phase`, `add_allocation`, `edit_assessment`, `aggregate_submission_grades`, `aggregate_grading_grades`), `mod/workshop/form/accumulative/lib.php`, `mod/workshop/eval/best/lib.php`.
- Scripts: `memory/attachments/moodle-lab/actividades/{10_assign,30_lesson,40_workshop}.php`.
