---
tipo: conocimiento
estado: vigente
fecha: 2026-10-06
tags: [moodle, moodle5, evaluacion, workshop, lesson, scorm, h5p, feedback, choice, forum, data, rating]
---

# Moodle 5.0 — Otras actividades evaluativas con motor propio

Parte de [[moodle-00-mapa]]. Cada actividad guarda sus datos y **publica** una o más notas al libro ([[moodle-libro-calificaciones]]) con `grade_update()` (`itemnumber` distinto por nota). Para actividades con preguntas ver [[moodle-motor-preguntas]]; para quiz y tareas, [[moodle-cuestionario]] y [[moodle-tareas]].

> [!note] `survey` ya no existe
> En `mod/` de 5.0.11 solo hay: `assign, bigbluebuttonbn, book, choice, data, feedback, folder, forum, glossary, h5pactivity, imscp, label, lesson, lti, page, qbank, quiz, resource, scorm, subsection, url, wiki, workshop`. La encuesta `survey` fue retirada; la sustituye `feedback`. Calificables según `FEATURE_GRADE_HAS_GRADE`: assign, quiz, lesson, scorm, h5pactivity, workshop, data, forum, glossary, lti, bigbluebuttonbn. No lo son: choice, feedback, book, page, url, folder, label, imscp, resource.

## Resumen comparativo

| Actividad | Nota al libro | Origen de la nota | Items (`itemnumber`) | Tablas centrales |
|---|---|---|---|---|
| workshop | Sí (2) | Evaluación entre pares + evaluación de la calidad de la evaluación | 0 envío, 1 evaluación (`grade`, `gradinggrade`) | `workshop_submissions`, `workshop_assessments`, `workshop_grades`, `workshop_aggregations` |
| lesson | Sí (1) | % de aciertos / puntos personalizados | 0 | `lesson_pages`, `lesson_answers`, `lesson_attempts`, `lesson_grades`, `lesson_branch`, `lesson_timer` |
| scorm | Sí (1) | Tracking CMI del paquete | 0 | `scorm_scoes`, `scorm_attempt`, `scorm_scoes_value`, `scorm_element` |
| h5pactivity | Sí (1) | xAPI statements | 0 | `h5pactivity_attempts`, `h5pactivity_attempts_results` |
| forum | Sí (2) | ratings de mensajes y/o calificación del foro | 0 rating, 1 grade_forum | `rating`, `forum_grades` |
| data | Sí (1) | ratings de entradas | 0 | `rating` (+ `data.assessed`) |
| choice | No | votación | - | `choice_options`, `choice_answers` |
| feedback | No | encuesta (anónima opcional) | - | `feedback_item`, `feedback_completed`, `feedback_value` |

## 1. Workshop — evaluación entre pares (`mod/workshop`)

**Fases** (`workshop::PHASE_*`, `mod/workshop/locallib.php:49`): `SETUP 10 -> SUBMISSION 20 -> ASSESSMENT 30 -> EVALUATION 40 -> CLOSED 50`; `workshop.phase` guarda la actual; `switchphase.php`/`phaseswitchassessment` permiten cambio automático.

**Tablas**:
- `workshop`: `strategy` (plugin de formulario), `evaluation` (plugin de evaluación), `grade` (máx. del envío), `gradinggrade` (máx. de la evaluación), `useexamples`, `examplesmode`, `usepeerassessment`, `useselfassessment`, `submissionstart/end`, `assessmentstart/end`, `overallfeedbackmode`, `latesubmissions`, `nattachments`.
- `workshop_submissions`: `authorid`, `title`, `content`, `grade` (calculada), `gradeover/gradeoverby` (anulación docente), `feedbackauthor`, `published`, `late`, `example` (ejemplo de práctica).
- `workshop_assessments`: `submissionid`, `reviewerid`, `weight`, `grade` (nota que el revisor da al envío, 0-100), `gradinggrade` (calidad de la evaluación), `gradinggradeover`, `feedbackauthor`, `feedbackreviewer`.
- `workshop_grades`: una fila por `(assessmentid, dimensionid)` con `grade`, `peercomment`.
- `workshop_aggregations(workshopid,userid,gradinggrade,timegraded)`: nota agregada de evaluación por usuario.

**Estrategias de evaluación** (plugins `workshopform_*`, `mod/workshop/form/*`): `accumulative` (`workshopform_accumulative(sort, description, grade, weight)`: criterios con escala y peso), `comments` (solo comentarios), `numerrors` (nº de errores -> mapa a nota `workshopform_numerrors_map`), `rubric` (`workshopform_rubric`, `_levels`, `_config`).

**Cálculo de notas**:
1. Nota del envío (`aggregate_submission_grades_process`, `locallib.php:3258`): media ponderada de `assessments.grade` por `weight` (omite sin nota y peso 0), `workshop_submissions.grade`.
2. Nota de la evaluación (plugin `workshopeval_best`, `mod/workshop/eval/best/lib.php`): normaliza cada evaluación a 0-100, calcula una **evaluación media hipotética**, distancia de cada evaluación a la media y a las "mejores" (distancia mínima), y asigna `gradinggrade = 100 - distancia` (ajustable por "comparison"/`consistency`). Los evaluadores que se alejan del consenso reciben menos nota.
3. Publicación: `workshop_update_grades` -> `grade_update(... itemnumber 0 = submissiongrades, 1 = assessmentgrades)` (`mod/workshop/lib.php:1122,1129`).

**Asignación de revisores** (`mod/workshop/allocation/*`): `manual`, `random` (con número de revisiones por envío/revisor, autoevaluación, permitir sin enviar), `scheduled` (automática al cierre de la fase de envío).

## 2. Lesson (`mod/lesson`)

- **Páginas con ramificación**: `lesson_pages(prevpageid, nextpageid, qtype, qoption, layout, display, title, contents)` lista doblemente enlazada; `qtype` distingue tipos de página: preguntas (`multichoice`, `truefalse`, `shortanswer`, `numerical`, `matching`, `essay`; `lesson_page::TYPE_QUESTION=0`) y de estructura (`branchtable`, `endofbranch`, `cluster`, `endofcluster`; `TYPE_STRUCTURE=1`) en `mod/lesson/pagetypes/`.
- `lesson_answers(pageid, jumpto, score, grade, answer, response)`: cada respuesta lleva **destino** (`jumpto`: página, siguiente, `LESSON_RANDOMPAGE -60`, `LESSON_RANDOMBRANCH -70`, `LESSON_CLUSTERJUMP -80`, fin) y puntos (`score`).
- Intentos: `lesson_attempts(pageid, userid, answerid, retry, correct, useranswer, timeseen)`, `lesson_branch` (historial de tablas de contenido), `lesson_timer` (`starttime`, `lessontime`), `lesson_grades(userid, grade, late, completed)` por reintento.
- Nota (`lesson_grade($lesson,$ntries,$userid)`, `mod/lesson/locallib.php:277`): modo normal = nº de correctas / nº de preguntas vistas x `lesson.grade`; modo `custom` = suma de `score` de la respuesta elegida / total posible; `maxattempts` por pregunta; `usemaxgrade` en reintentos (máx. vs media); ensayos con calificación manual cuentan aparte (`requires_manual_grading`). `practice=1` no publica nota. `lesson_update_grades()`/`lesson_get_user_grades()` publican con `grade_update('mod/lesson',...,0,...)` (`lib.php:723`).
- Otros: `dependency`/`conditions` (prerrequisitos: tiempo, nota, completar otra lección), overrides (`lesson_overrides`), `allowofflineattempts`, `mediafile`, `slideshow`, `progressbar`.
- Lesson NO usa el question engine: tiene su propia lógica de corrección por tipo de página (`lesson_page_type_*`).

## 3. SCORM (`mod/scorm`)

- Soporta **SCORM 1.2**, **SCORM 2004** (secuenciación) y **AICC** (`scorm.version`, `datamodels/scorm_12.php`, `aicc.php`). Paquete `.zip` con `imsmanifest.xml` -> `scorm_scoes` (`manifest, organization, parent, identifier, launch, scormtype` = `sco`/`asset`, `title`, `sortorder`) + `scorm_scoes_data` (metadatos) + secuenciación `scorm_seq_*` (objetivos, `rolluprule`, `ruleconds`, `mapinfo`).
- **Tracking moderno (normalizado)**: `scorm_attempt(userid, scormid, attempt)`, `scorm_element(element)` (catálogo de claves CMI como `cmi.core.score.raw`), `scorm_scoes_value(scoid, attemptid, elementid, value, timemodified)` (EAV optimizado). El JS player (`mod/scorm/player.js`, `datamodels/scorm_12.js`) envía `LMSSetValue` -> `datamodel.php` -> `scorm_insert_track()` (`locallib.php:452`) con `forcecompleted`.
- **Nota**: `grademethod` (`GRADESCOES 0` nº de SCOs completados, `GRADEHIGHEST 1`, `GRADEAVERAGE 2`, `GRADESUM 3`) sobre cada intento (`scorm_grade_user_attempt`, `locallib.php:729`) y `whatgrade` entre intentos (`HIGHESTATTEMPT 0`, `AVERAGEATTEMPT 1`, `FIRSTATTEMPT 2`, `LASTATTEMPT 3`); `scorm_grade_user()`; `maxgrade`, `maxattempt`, `lastattemptlock`, `forcenewattempt`, `masteryoverride`. Publica con `grade_update('mod/scorm', ...)` (`lib.php:696`).
- Completado por estado (`completionstatusrequired`: passed/completed), puntuación mínima (`completionscorerequired`), todos los SCOs (`completionstatusallscos`).

## 4. H5P (`mod/h5pactivity`)

- Contenido H5P renderizado en iframe; el reproductor emite **xAPI** (`Experience API`); el servidor recibe sentencias por `core_xapi_statement_post` -> `\mod_h5pactivity\xapi\handler` -> `\mod_h5pactivity\local\attempt::save_statement()` (`classes/local/attempt.php:157`).
- Tablas: `h5pactivity_attempts(h5pactivityid, userid, attempt, rawscore, maxscore, scaled, duration, completion, success)` y `h5pactivity_attempts_results(attemptid, subcontent, interactiontype, description, correctpattern, response, additionals, rawscore, maxscore, duration, completion, success)` para sub-interacciones.
- Nota: `grademethod` (`GRADEMANUAL 0`, `GRADEHIGHESTATTEMPT 1`, `GRADEAVERAGEATTEMPT 2`, `GRADELASTATTEMPT 3`, `GRADEFIRSTATTEMPT 4`, `mod/h5pactivity/classes/local/manager.php:50-62`); `enabletracking`; calculadora en `classes/local/grader.php`; informes de intentos (`classes/local/report/{attempts,participants,results}.php`).
- `FEATURE_GRADE_OUTCOMES` soportado.

## 5. Forum y Data: ratings (`rating/`)

- Tabla genérica `rating(contextid, component, ratingarea, itemid, scaleid, rating, userid)`: cualquier componente puede ser calificable por pares/docentes (foro, glosario, data, comentarios).
- `rating_manager` (`rating/lib.php`) con agregaciones `RATING_AGGREGATE_AVERAGE 1`, `COUNT 2`, `MAXIMUM 3`, `MINIMUM 4`, `SUM 5`; `get_user_grades($options)` calcula la nota por autor del ítem calificado y la publica (`forum_update_grades` -> `grade_update('mod/forum',..., 0, $ratings, $item)`).
- `forum.assessed` (método de agregación), `scale` (positivo = máx., negativo = -id de escala), `assesstimestart/finish` ventana de ratings; capabilities `mod/forum:rate`, `viewanyrating`.
- Nuevo (4.x+): **calificación del foro completo** `forum.grade_forum` + tabla `forum_grades(forum, itemnumber, userid, grade)` con `FEATURE_ADVANCED_GRADING` (rúbricas), y `itemnumber=1` ([[moodle-calificacion-avanzada-reportes]]); `forum_grade_item_update($forum,$ratings,$forumgrades)` (`mod/forum/lib.php:805`).
- `data` (base de datos): `data.assessed`, `data.scale`; ratings sobre entradas; `FEATURE_RATE`, `FEATURE_GRADE_HAS_GRADE`.

## 6. Choice y Feedback (sin nota)

- **choice**: `choice_options(choiceid, text, maxanswers)`, `choice_answers(choiceid, userid, optionid)`; ajustes `allowmultiple`, `allowupdate`, `limitanswers`, `showresults`, `publish` (anónimo/nombres), `timeopen/close`. No tiene `FEATURE_GRADE_HAS_GRADE`; sí finalización por respuesta (`completionsubmit`).
- **feedback**: constructor de encuestas: `feedback_item(feedback, template, name, label, presentation, typ, hasvalue, position, required, dependitem, dependvalue)` con tipos (`multichoice`, `multichoicerated`, `textfield`, `textarea`, `numeric`, `info`, `label`, `captcha`; los saltos de página se modelan con `position`/ítems `label`) como subplugins `feedback/item`; respuestas `feedback_completed` + `feedback_value(item, completed, value)` (EAV) y tablas `*tmp` para guardados parciales; `anonymous`, `multiple_submit`, `autonumbering`, plantillas `feedback_template` reutilizables y mapa de sitio `feedback_sitecourse_map` (feedback de portada para varios cursos). Sin notas; análisis y exportación CSV.

## Lecciones para la nueva plataforma

- **Replicar** el patrón "una actividad -> N ítems de nota" con `itemNumber` (workshop envío/evaluación, foro rating/nota) en el `GradePublisher` común; no asumir una sola nota por actividad.
- **Priorizar por valor**: Moodle tiene 8+ motores de evaluación; para MVP replicar quiz + tareas + rúbricas; luego **autoevaluación/coevaluación (workshop)** con `assessments` ponderadas y un servicio `PeerGradeAggregator` (media ponderada) + `AssessmentQualityEvaluator` (estrategia "best": distancia al consenso) como interfaz.
- **Replicar** tracking de contenido interactivo como **eventos xAPI normalizados**: tabla `learning_statements(actor, verb, object, result jsonb, timestamp)` y vistas de intento (en lugar de `scorm_scoes_value` EAV). Esto cubre H5P y SCORM (por un adaptador CMI -> xAPI como `scorm-again`/`pipwerks`) con un único almacenamiento.
- **Replicar** `rating` genérico (`target_type`, `target_id`, `scale_id`, `rating`, `user_id`) para foros/glosarios/entradas con agregaciones configurables; **evitar** crear una escala por actividad: reutilizar `scale` global/curso.
- **Evitar** el modelo lesson de listas enlazadas `prevpageid/nextpageid` + `jumpto` mágicos (-60/-70/-80): modelar el flujo como grafo (`lesson_nodes`, `lesson_edges(condition)`) o árbol con reglas explícitas de ramificación; mantener calificación por tipo con strategy.
- **Evitar** EAV (`feedback_value`, `scorm_scoes_value`) salvo cuando el esquema es abierto; usar `jsonb` indexado en PostgreSQL.
- **Feedback/encuestas**: tabla `survey`, `survey_item(type, config jsonb, depends_on)`, `survey_response(anonymous bool)` + `survey_answer(item_id, value jsonb)`; separar la identidad en anónimas (hash/salt por encuesta) para cumplir privacidad.
- **SCORM**: si se requiere, aislarlo como microservicio de reproductor (iframe + API CMI) que emite eventos al backend; no mezclar su secuenciación 2004 con el modelo core.

## Rutas clave en el código

- `mod/workshop/{db/install.xml,locallib.php,lib.php}`, `mod/workshop/form/{accumulative,comments,numerrors,rubric}/`, `mod/workshop/eval/best/lib.php`, `mod/workshop/allocation/{manual,random,scheduled}/`.
- `mod/lesson/{db/install.xml,locallib.php (lesson_grade 277),pagetypes/*,lib.php}`.
- `mod/scorm/{db/install.xml,locallib.php,datamodels/,lib.php (scorm_grade_item_update, 696)}`, `mod/scorm/player.js`, `mod/scorm/datamodel.php`.
- `mod/h5pactivity/{db/install.xml,classes/local/{attempt,grader,manager}.php,classes/xapi/handler.php}`.
- `rating/lib.php`, `mod/forum/lib.php` (`forum_grade_item_update`), `mod/forum/db/install.xml` (`forum_grades`), `mod/data/lib.php`.
- `mod/choice/db/install.xml`, `mod/feedback/db/install.xml`, `mod/feedback/item/*`.
