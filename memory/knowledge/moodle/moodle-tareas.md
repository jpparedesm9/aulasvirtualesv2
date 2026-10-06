---
tipo: conocimiento
estado: vigente
fecha: 2026-10-06
tags: [moodle, moodle5, evaluacion, assign, tareas, marking-workflow]
---

# Moodle 5.0 — Tareas (`mod/assign`)

Parte de [[moodle-00-mapa]]. Publica notas vía [[moodle-libro-calificaciones]]; puede usar rúbricas/guías ([[moodle-calificacion-avanzada-reportes]]) y penalizaciones por retraso (nuevo en 5.0). Modelo propuesto: [[moodle-evaluacion-modelo-postgresql]].

## 1. Modelo de datos (`mod/assign/db/install.xml`)

| Tabla | Campos clave | Notas |
|---|---|---|
| `assign` | `duedate`, `allowsubmissionsfromdate`, `cutoffdate`, `gradingduedate`, `grade` (>0 puntos máx.; <0 = -id de `scale`; 0 sin nota), `submissiondrafts`, `requiresubmissionstatement`, `sendnotifications`, `sendlatenotifications`, `sendstudentnotifications`, `teamsubmission`, `requireallteammemberssubmit`, `teamsubmissiongroupingid`, `preventsubmissionnotingroup`, `blindmarking`, `hidegrader`, `revealidentities`, `markingworkflow`, `markingallocation`, `markinganonymous`, `attemptreopenmethod` (`none/manual/automatic/untilpass`), `maxattempts` (-1 ilimitado), `timelimit`, `submissionattachments`, `activity(+format)` (instrucciones de actividad), `gradepenalty` (5.0) | Configuración |
| `assign_submission` | `assignment`, `userid` (0 en entrega grupal), `groupid` (0 si individual), `attemptnumber`, `latest` (1 = intento vigente), `status` (`new/draft/submitted/reopened`), `timestarted` (con `timelimit`), `timecreated/modified` | **Una fila por (usuario o grupo) x intento** |
| `assign_grades` | `assignment`, `userid`, `attemptnumber`, `grade` (-1 = sin nota), `grader`, `penalty` (% aplicado, 5.0), `timecreated/modified` | Nota por usuario e intento (aunque la entrega sea grupal) |
| `assign_user_flags` | `userid`, `assignment`, `locked`, `mailed`, `extensionduedate`, `workflowstate`, `allocatedmarker` | Estado por usuario (no por intento): bloqueo de entrega, prórroga, **flujo de calificación** y marcador asignado |
| `assign_user_mapping` | `assignment`, `userid` | IDs aleatorios para **calificación anónima** (el id de la fila = "Participante N") |
| `assign_overrides` | `assignid`, `userid`/`groupid`, `allowsubmissionsfromdate`, `duedate`, `cutoffdate`, `timelimit`, `sortorder` | Excepciones por usuario/grupo (caché `mod_assign\cache\overrides`) |
| `assign_plugin_config` | `assignment`, `plugin`, `subtype` (`assignsubmission`/`assignfeedback`), `name`, `value` | **Configuración key/value de cada subplugin por tarea** (`enabled`, `maxfilesubmissions`, `maxsubmissionsizebytes`, `wordlimit`...) |

Tablas de subplugins (extienden con datos propios):

| Plugin | Tabla | Contenido |
|---|---|---|
| `assignsubmission_onlinetext` | `assignsubmission_onlinetext(assignment, submission, onlinetext, onlineformat)` | Texto en línea con editor |
| `assignsubmission_file` | `assignsubmission_file(assignment, submission, numfiles)` | Contador; los archivos están en el File API (`component='assignsubmission_file'`, `filearea='submission_files'`, `itemid=submission.id`) |
| `assignsubmission_comments` | sin tablas propias: usa `comment` core | Comentarios del estudiante bajo la entrega |
| `assignfeedback_comments` | `assignfeedback_comments(assignment, grade, commenttext, commentformat)` | Feedback en texto |
| `assignfeedback_file` | `assignfeedback_file(assignment, grade, numfiles)` | Archivos de feedback (File API) |
| `assignfeedback_editpdf` | `..._annot` (anotaciones: `pageno,x,y,endx,endy,path,type,colour,draft`), `..._cmnt` (comentarios), `..._quick` (comentarios rápidos por usuario), `..._rot` (rotaciones) | Anotación sobre PDF; convierte entregas a PDF (requiere `ghostscript`, ajuste `pathtogs`) y genera PDF anotado |
| `assignfeedback_offline` | sin tablas; **hoja de calificación CSV** descargable/subible | Calificación offline masiva |

## 2. Arquitectura de plugins (OO)

- `assign_plugin` base (`mod/assign/assignmentplugin.php`) -> `assign_submission_plugin` (`submissionplugin.php`) y `assign_feedback_plugin` (`feedbackplugin.php`).
- Contrato de **submission**: `get_settings()/save_settings()`, `get_form_elements()`, `save($submission,$data)`, `view_summary()`, `is_empty()/submission_is_empty($data)`, `precheck_submission()`, `submit_for_grading()`, `copy_submission()`, `lock()/unlock()`, `revert_to_draft()`, `remove()`, `add_attempt($old,$new)`, `submission_summary_for_messages()` (5.0), `settings_validation()` (5.0 MDL-83440), `format_for_log()`, `get_files()`.
- Contrato de **feedback**: `get_form_elements_for_user()`, `save()`, `view()`, `format_for_gradebook()`/`text_for_gradebook()`/`files_for_gradebook()` (feedback enviado al libro), `supports_quickgrading()`, `get_quickgrading_html()`, `save_quickgrading_changes()`, `grading_action()`, `get_grading_batch_operations()`, `supports_review_panel()`.
- Cada plugin se habilita por tarea con `assign_plugin_config(name='enabled')` y su visibilidad con `is_visible()`.

## 3. Flujo de entrega y calificación

```mermaid
stateDiagram-v2
  [*] --> new: se abre la tarea
  new --> draft: guarda borrador (submissiondrafts=1)
  new --> submitted: envia (sin borradores)
  draft --> submitted: "Enviar para calificar"
  submitted --> draft: docente revierte (process_revert_to_draft)
  submitted --> reopened: nuevo intento (add_attempt)
  reopened --> draft
```

- Intento: `get_user_submission($userid,$create,$attemptnumber)` (`locallib.php:3769`); grupal: `get_group_submission($userid,$groupid,$create,...)` (`:3250`) con `userid=0, groupid=<id>`. La tabla guarda el **intento más reciente con `latest=1`**.
- Calificación: `save_grade($userid,$data)` (`:8871`) -> `apply_grade_to_user()` (`:8688`) -> `update_grade($grade,$reopenattempt)` (`:3022`; valida rango: `grade>0` entre 0 y máx., escala por `scale` id) -> `reopen_submission_if_required()` (`:8826`) -> `gradebook_item_update($submission,$grade)` (`:6112`).
- **Publicación al libro**: `assign_grade_item_update()` (`mod/assign/lib.php:1026`) y `assign_update_grades`; `grade_update('mod/assign', ..., $itemnumber=0, $grades, $params)` (`lib.php:1072`). Particularidades en `gradebook_item_update`: no publica con **calificación ciega** (a menos que sea anónima del marcador); con **marking workflow** no publica (envía `-1`) hasta `released`; en **entrega grupal** replica la nota a cada miembro (`groups_get_members`).
- Notificaciones al estudiante (`sendstudentnotifications`), prórrogas (`assign_user_flags.extensionduedate`, evento `extension_granted`), bloqueo (`locked`).
- Nota con feedback: `assign_feedback_plugin::format_for_gradebook()` convierte el feedback del plugin en `feedback` de `grade_grades`.

### Intentos múltiples (`attemptreopenmethod`)

| Valor | Comportamiento |
|---|---|
| `none` | 1 intento |
| `manual` | El docente reabre ("Permitir otro intento") |
| `automatic` | Reabre al calificar |
| `untilpass` | Reabre mientras la nota < `gradepass` del ítem |

`maxattempts` limita (`ASSIGN_UNLIMITED_ATTEMPTS = -1`); `add_attempt()` crea la nueva `assign_submission` con `status='reopened'` y pide a cada plugin copiar (`copy_previous_attempt`) o iniciar vacío. La nota del libro es la del **último intento calificado** (ver `get_user_grades_for_gradebook`).

### Flujo de calificación (marking workflow) y asignación de marcadores

- Si `markingworkflow=1`, `assign_user_flags.workflowstate` recorre `notmarked -> inmarking -> readyforreview -> inreview -> readyforrelease -> released` (constantes `ASSIGN_MARKING_WORKFLOW_STATE_*`). `get_marking_workflow_states_for_current_user()` limita transiciones por capacidad: `mod/assign:grade` (in marking, ready for review), `mod/assign:reviewgrades` o `managegrades` (in review, ready for release), `mod/assign:releasegrades` o `managegrades` (released). La nota solo llega al libro al llegar a `released`.
- `markingallocation=1` permite asignar un **marcador** por estudiante (`allocatedmarker`) con filtros "sin marcador" (`ASSIGN_MARKER_FILTER_NO_MARKER=-1`); operaciones por lote (`batchsetallocatedmarkerform`, `batchsetmarkingworkflowstateform`).
- Estado de calificación: `get_grading_status($userid)` (`:9459`) devuelve el workflowstate o `graded/notgraded`.

### Calificación ciega y anónima

`blindmarking=1`: oculta identidad; `assign_user_mapping` asigna ID aleatorio estable (`allocate_unique_ids()`, `get_uniqueid_for_user()`); `revealidentities` (acción `reveal_identities()`), `markinganonymous` (anónimo también para marcadores cuando el flujo está activo), `hidegrader` oculta al docente.

### Entregas grupales

`teamsubmission=1`: una `assign_submission` por grupo (`userid=0`); `teamsubmissiongroupingid` limita agrupamiento; `requireallteammemberssubmit` exige que todos pulsen enviar; `preventsubmissionnotingroup` bloquea a usuarios sin grupo; usuarios en varios grupos usan "grupo por defecto". La calificación puede ser individual o aplicada a todo el grupo ("Aplicar al grupo").

## 4. Panel de calificación y tabla

`gradingtable.php` (`assign_grading_table`, SQL con joins a `assign_submission` `latest`, `assign_grades`, `assign_user_flags`), filtros `ASSIGN_FILTER_*` (`submitted`, `notsubmitted`, `requiregrading`, `graded`, `grantedextension`, `draft`), calificación rápida (`quickgradingform.php`), operaciones por lote (bloquear, desbloquear, revertir a borrador, aplicar prórroga, descargar todas), descarga ZIP (`classes/downloader.php`), hoja CSV (feedback offline), calificación avanzada (`get_grading_manager($ctx,'mod_assign','submissions')`) y el nuevo panel unificado vía `mod_assign\grades\gradeitems` (`classes/grades/`) que implementa `component_gradeitem`.

## 5. Penalización por entrega tardía (5.0)

`assign.gradepenalty=1` y módulo habilitado en `gradepenalty_enabledmodules`. Al calificar y al enviar tarde se calcula con `penalty_manager::apply_grade_penalty_to_user()`; `assign_grades.penalty` y `grade_grades.deductedmark` registran el descuento; `mod/assign/classes/penalty/helper.php` (`is_penalty_enabled`, `apply_penalty_to_user`) y `penalty_recalculator.php` recalculan si cambian reglas. Detalles en [[moodle-calificacion-avanzada-reportes]] §2.

## 6. Plagio (`plagiarism/`)

Subsistema de plugins `plagiarism_*` (API en `plagiarism/lib.php`, `plagiarism/classes`); no hay detector en el núcleo. Assign dispara eventos `assessable_submitted` (y el evento core `assessable_uploaded` de los plugins de entrega) y llama a `plagiarism_print_disclosure($cmid)` y `plagiarism_get_links()`; los proveedores (Turnitin, Copyleaks, etc., externos) escuchan y guardan sus propios resultados. Activación global `enableplagiarism` y por actividad.

## 7. Eventos, privacidad y backup

Eventos (`mod/assign/classes/event/*`): `submission_created`, `submission_graded`, `submission_locked`, `extension_granted`, `identities_revealed`, `marker_updated`, `workflow_state_updated`... Útiles para el outbox de la nueva plataforma. Privacidad GDPR en `classes/privacy`. Backup/restore con subplugins en `backup/moodle2`.

## Lecciones para la nueva plataforma

- **Replicar** `submission` por `(participant, attempt)` con `latest` booleano + `grades` por usuario/intento; en PostgreSQL añadir índice parcial único `UNIQUE(assignment_id, participant_id) WHERE latest`. Participante = usuario o grupo (`participant_type`, `participant_id`) en lugar del truco `userid=0`+`groupid`.
- **Replicar** el flujo de marking workflow como máquina de estados explícita (`NOT_MARKED -> IN_MARKING -> READY_FOR_REVIEW -> IN_REVIEW -> READY_FOR_RELEASE -> RELEASED`) con permisos por transición, y **publicar al libro solo en `RELEASED`**; añadir `allocated_marker_id`. Mantener "workflow state" por usuario pero considerar versionarlo por intento.
- **Replicar** la calificación ciega con tabla `participant_alias(assignment_id, user_id, alias)`; ocultar identidad en DTOs del servidor mientras `identities_revealed = false`.
- **Replicar** el patrón de plugins de entrega/feedback como **tipos de componente**: `submission_type` (`TEXT`, `FILE`, `COMMENT`) y `feedback_type` (`COMMENT`, `FILE`, `ANNOTATED_PDF`, `OFFLINE_CSV`) con configuración en `assignment_plugin_config(assignment_id, plugin, key, value jsonb)` (equivale a `assign_plugin_config`). Archivos en S3/MinIO con metadatos en `stored_files(component, filearea, item_id)`.
- **Evitar** la lógica monolítica `locallib.php` (~10 000 líneas): separar `SubmissionService`, `GradingService`, `MarkingWorkflowService`, `AttemptService`, `PenaltyService`, y publicar eventos de dominio (`SubmissionGraded`) hacia el libro.
- **Replicar** extensiones y overrides (`user_flags.extension_due_at`, `assign_overrides`) y el estado "tarde" calculado en servidor (`submitted_at > effective_due_at`) para penalizaciones configurables (tabla de reglas jerárquica).
- **Anotación PDF**: no replicar `ghostscript` en el monolito; usar un servicio de conversión (LibreOffice/Gotenberg) y un visor anotable en el frontend (PDF.js + capa de anotaciones guardadas como JSON por página).
- **Plagio**: definir un puerto `PlagiarismProvider` (async, webhooks) sin acoplarlo al núcleo.

## Rutas clave en el código

- `mod/assign/db/install.xml`, `mod/assign/lib.php` (`assign_grade_item_update` 1026, `assign_supports` 383), `mod/assign/locallib.php` (clase `assign`: `update_grade` 3022, `get_group_submission` 3250, `get_user_submission` 3769, `gradebook_item_update` 6112, `submit_for_grading` 6861, `save_grade` 8871, `add_attempt` 9103, `get_grading_status` 9459, constantes líneas 30-88).
- `mod/assign/assignmentplugin.php`, `submissionplugin.php`, `feedbackplugin.php`, `gradingtable.php`, `quickgradingform.php`, `gradeform.php`.
- `mod/assign/submission/{onlinetext,file,comments}/`, `mod/assign/feedback/{comments,file,editpdf,offline}/`.
- `mod/assign/classes/penalty/helper.php`, `penalty_recalculator.php`, `classes/grades/`, `classes/event/`, `classes/downloader.php`.
- `plagiarism/lib.php`, `mod/assign/UPGRADING.md` (5.0: `settings_validation`, `submission_summary_for_messages`).
