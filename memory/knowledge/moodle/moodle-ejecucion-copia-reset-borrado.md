---
tipo: conocimiento
estado: vigente
fecha: 2026-10-06
tags: [moodle, moodle5, ejecucion, backup]
---

# Moodle 5.0.11 en ejecución — Copia asíncrona, reset, papelera y borrado

> [!info] Alcance
> Segunda parte de [[moodle-ejecucion-backup-restore]] (leer antes: método, entorno, tiempos de backup/restore y fallos F1–F7). Aquí: copia de curso (`copy_helper` + `asynchronous_copy_task`), reset de curso, papelera de reciclaje (`tool_recyclebin`), `delete_course`, `delete_user` y backup automatizado. Teoría en [[moodle-backup-restore-copia-cursos]]; huella de datos teórica en [[moodle-huella-datos-por-flujo]]; colas y cron en [[moodle-cron-colas-observado]].
> **[obs]** = observado en la instancia; **[cód]** = leído en el código. Scripts: `memory/attachments/moodle-lab/backup/`.

## 1. Copia de curso asíncrona (`core_backup\copy`)

### 1.1 Ciclo completo observado [obs]
Disparo con `copy_helper::process_formdata()` + `copy_helper::create_copy()` (`bk_copy.php`) y ejecución con `admin/cli/adhoc_task.php --id=<n>` (no se ejecutó `cron.php` completo: la cola tenía 610 `send_login_notifications` ajenas).

| Paso | Qué ocurre | BD |
|---|---|---|
| 1. `create_copy()` (0,10–0,15 s, síncrono en la petición web) | crea `backup_controller(TYPE_1COURSE, MODE_COPY=80)`, un **curso placeholder** `restore_dbops::create_new_course()` y un `restore_controller(TARGET_NEW_COURSE)` | `backup_controllers`: fila **backup** `status=700 (AWAITING)`, `purpose=80`, `execution=2 (DELAYED)`, `itemid=<curso origen>`; fila **restore** `status=200`, `itemid=<curso nuevo>`; curso nuevo con `shortname='copying'`, `fullname='Course copying in progress'` |
| 1b. cola | `queue_adhoc_task(\core\task\asynchronous_copy_task)` | `task_adhoc` 1 fila, `customdata={"backupid":"…","restoreid":"…"}`, `faildelay=0` |
| 2. el worker (cron) ejecuta el task | carga controllers, fija `users` según `userdata`+roles conservados, **ejecuta el backup**, extrae el `.mbz` en el basepath, `prepare_copy()`, **ejecuta el restore** | backup `700→800→1000`; restore `200→600 (NEED_PRECHECK)→800→1000`; `progress` 0→1 (`core\progress\db_updater`) |
| 3. fin | `async_helper::send_message` | `notifications`: «Moodle Copy course completed successfully» al usuario; curso con el nombre/shortname/fechas elegidos; fila de `task_adhoc` borrada |

Traza real de estados (sondeo cada 0,5 s con `bk_poll_controllers.sh`):

| t | Copia sin usuarios (curso 45 → 148/147) | Copia con usuarios (1 507 matrículas, 2 301 intentos) |
|---|---|---|
| 0 | backup 700, restore 200 | backup 700, restore 200 |
| 1,7 s | backup 800 (progress 0) | backup 800 |
| 2,2 s | backup **1000**, restore 800 | 6 s: backup 800 progress 0,305 |
| 2,8 s | restore **1000** | 93 s: progress 0,481 |
| | **Total 1,2 s** (adhoc: 1,57 s pared, 2 531 consultas, 50,5 MB) | 94–97 s: backup 1000, restore 600→800 |
| | | 99–120 s: restore 800 progress 0,107→0,825 |
| | | 120–546 s: **progress 0,857 fijo** durante 7 min (el quiz) |
| | | 554 s: restore 1000. **Total 553 s**, **1 239 248 consultas**, **81,1 MB** pico |

Desglose con usuarios: backup ≈ 93 s + restore ≈ 457 s (el restore directo medido en [[moodle-ejecucion-backup-restore]] fue 455–515 s; el overhead de la copia es el backup). La copia tiene **2 fases secuenciales en un solo proceso**, sin paralelismo.

**[cód]** `copy_helper.class.php` L84 (`create_copy`), L124 (`get_copies`); `lib/classes/task/asynchronous_copy_task.php`; el backup de copia **no pasa por `backup_courses`** (esa tabla es solo del backup automático). Los permisos de la copia (roles que se conservan) se guardan en `keptroles` dentro del `copydata` serializado del `restore_controller` (`backup_controllers.controller`, objeto PHP serializado).

### 1.2 Cuando falla: copia del curso 2 [obs]
La copia del curso 2 (con la categoría `top` de F1) **falla durante el restore** (~1,7 s) y deja el sistema así:

| Elemento | Estado tras el fallo |
|---|---|
| Curso placeholder | existe, `shortname='copying'`, medio poblado |
| `backup_controllers` | backup `1000` (OK), restore **`800` para siempre** |
| `task_adhoc` | sigue en cola con `faildelay=60`, `attemptsavailable=11` (reintentos con backoff exponencial) |
| `copy_helper::get_copies()` | **lo devuelve como copia "en curso"** (`status 800`, destino `LIVE_bk_c2fail`): la UI de copias mostraría una copia infinita |
| Reintento del task | `Course copy: Can not load backup controller for copy, marking job as failed` → **borra el curso placeholder** (`delete_course`, que pasa por la papelera de categoría: aparece un item `copying` / «Course copying in progress» en `tool_recyclebin_category`) y elimina el adhoc; **el controller restore sigue en 800** |
| Directorio temporal | `moodledata/temp/backup/<backupid>/` (≈ 50 MB de XML) **no se limpia** |

Con usuarios, el fallo F2 (`_order=''`, ver nota 1) se manifestó a los ~9 s de restore dejando medio curso. Resultado idéntico al ciclo anterior. **[cód]** `asynchronous_copy_task::execute`: si el backup no está en 700+`EXECUTION_DELAYED` marca error y borra el destino; **no hay `try/catch` alrededor del restore**, por eso el estado queda en 800.

## 2. Reset de curso (`reset_course_userdata`) [obs]

Curso 149 (restaurado con usuarios: 1 509 matrículas, 2 301 intentos, completion, grupos, foro). Opciones: reset de eventos, notas, comentarios, finalización, `unenrol_users=[student]`, grupos (miembros), gradebook (notas), assign, foros (todo), quiz (intentos), **desplazar fechas +30 días**.

**Tiempo: 19,25 s, 78 502 consultas, 48 MB** (el restore de lo mismo: 455 s; el reset es **~24× más rápido** porque borra por lotes). `status` por componente: Date, Events, Notes, Blog associations, Completion data, Roles (Unenrol 1 505), Groups, Assignments, Forums, Quizzes (attempts, grades, open/close dates), Gradebook — todos `ok`.

| Tabla (curso 149) | Antes | Después |
|---|---:|---:|
| `quiz_attempts` / `question_usages` / `question_attempts` / `question_attempt_steps` | 2 301 / 2 301 / 23 002 / 66 697 | **0** |
| `quiz_grades`, `grade_grades` | 483, 1 452 | **0** |
| `user_enrolments`, `role_assignments` | 1 509, 1 507 | **4, 2** (los no-estudiante) |
| `course_modules_completion`, `course_completions`, `course_completion_crit_compl` | 13, 3, 3 | **0** |
| `forum_discussions` / `forum_posts` | 5 / 6 | **0** |
| `groups_members` | 11 | **0** (los grupos y agrupamientos se conservan) |
| `grade_grades_history` | 969 | **2 421** (+1 452: el borrado de notas **se audita**, no se purga) |
| `event` | 2 (`course` + `open`) | **4** (el evento manual `course` **se borró** por `reset_events`; los de módulo se **re-crean con fechas desplazadas**: due/gradingdue/open/close +30 d) |
| `course.startdate` | 1791241200 | **+30 días** (1793833200) |
| Se conserva | `course_modules`, `question_*` (banco), `grade_items`, `groups`, `groupings`, criterios de finalización, `enrol` (métodos) | = |

**[cód]** `reset_course_userdata` (`lib/moodlelib.php` L5091): requiere `$data->id` (el script falló la 1.ª vez con `courseid`); dispara `course_reset_started`/`ended`; `timeshift = reset_start_date - reset_start_date_old`; cada módulo implementa `X_reset_userdata`/`X_reset_course_form_*` ([[moodle-actividades-contrato-core]]). Los registros de `logstore_standard_log` **no** se tocan (+4 481 por los propios eventos de desmatrícula/roles).

## 3. Papelera de reciclaje (`tool_recyclebin`)

**Ajustes [obs]**: `coursebinenable=1`, `categorybinenable=1`, expiración 604 800 s (7 d), `autohide=1`. **[cód]** (`course_bin.php` L131-135 y `category_bin.php` L127-131) la papelera hace un **backup real** con `backup::MODE_AUTOMATED` → **respeta los ajustes `backup_auto_*`** (`backup_auto_users=1`: **incluye datos de usuario**, `backup_auto_logs=0`, etc.) y lo guarda en `files` (`component='tool_recyclebin'`, `filearea='recyclebin_course'|'recyclebin_category'`, `itemid=<id del item>`) más una fila en `tool_recyclebin_course` o `tool_recyclebin_category`.

### 3.1 Borrar una actividad y restaurarla (curso 147, quiz sin intentos) [obs]

| Paso | Tiempo | Huella |
|---|---:|---|
| `course_delete_module(quiz)` | **0,41 s** | `course_modules` 6→5, `quiz` 1→0, **`tool_recyclebin_course` 0→1**, `files tool_recyclebin` +2 filas (+6 294 B: `backup.mbz` + dir), **`question_bank_entries` 45→37** (se borra el banco del quiz: −8 preguntas), `event` 2→1, `grade_items` 3→2, `backup_controllers` +1 (purpose 50 = AUTOMATED) |
| `course_bin->restore_item()` | **0,28 s** | cm nuevo, `question_bank_entries` 37→45 (**IDs nuevos**), `event` 1→2, `grade_items` 2→3, el item sale de la papelera y sus ficheros se borran; mensajes `Unknown setting: overwrite_conf / course_fullname / course_shortname / course_startdate` (inofensivos: ajustes de curso que no aplican en restore de actividad) |

**Consecuencia [obs]**: la actividad restaurada es **una actividad nueva** (otro `cmid`, otro `instance`, otro `grade_items.id`, otras preguntas). Las restricciones de *otras* actividades que apuntaban al cm borrado **no se reparan**: cuando después se borró y restauró el curso entero, la page con condición de finalización del quiz terminó con `{"type":"completion","cm":0,"e":1}` y el aviso `Restored item (<AVAILABILITY_CMNAME_694/>) has availability condition on module that was not restored`.

### 3.2 Borrar un curso y restaurarlo desde la papelera de categoría [obs]

| Paso | Tiempo | Huella |
|---|---:|---|
| `delete_course()` (curso sin usuarios, 6 cms) | **0,66 s** | curso y sus filas hijas fuera; `tool_recyclebin_category` 96→97; fichero `backup.mbz` de ≈ 26 KB |
| `category_bin->restore_item()` | **0,59 s** | **curso nuevo con otro id** (147→148), mismo `shortname`; `fullname` igual; **un foro "Announcements" extra** (7 cms en vez de 6) porque `create_new_course` + `create_course` crea el foro de novedades |
| `delete_course()` de un curso **con 1 506 usuarios y 2 301 intentos** | **104,8 s, 873 467 consultas, 88 MB** | de ellos **≈ 92 s son el backup de la papelera** (con usuarios) y ≈ 13 s el borrado real (§4); fichero `backup.mbz` de **1,23 MB** |
| `restore_item()` de ese curso | falló (F2: `_order=''`) en ~9 s, dejando un curso a medias | **la papelera guarda un backup que no se puede restaurar** y nadie lo sabe hasta que se necesita |

Limpieza: al ejecutar la papelera de categoría con cursos de laboratorio quedaron 12 items propios (`LIVE_bk_*`, `DEMO101_1`, `copying`) que se eliminaron con `category_bin->delete_item()` (`bk_bin_cleanup.php`). La purga por expiración (`\tool_recyclebin\task\cleanup_course_bin` y `cleanup_category_bin`) no se ejecutó.

**[cód]** La papelera se engancha con **callbacks de plugin** (no con observers): `tool_recyclebin_pre_course_module_delete($cm)` (`admin/tool/recyclebin/lib.php` L148), `tool_recyclebin_pre_course_delete($course)` (L171) y `…_pre_course_category_delete` (L194), invocados desde `course_delete_module`/`delete_course`; emite eventos `course_bin_item_created|restored|deleted` y `category_bin_item_*`; `$CFG->forced_plugin_settings['tool_recyclebin']` permite desactivarla por script (`delete_course.php --disablerecyclebin` fuerza **ambos** `coursebinenable` y `categorybinenable`; forzar solo el primero **no** desactiva la papelera de categoría — error cometido en el primer script).

## 4. `delete_course` — qué tablas se limpian (curso con usuarios, **sin papelera**) [obs]

Curso 153 (restore de curso 2): 1 506 matrículas, 2 301 intentos, 66 697 pasos.

**Tiempo: 12,96 s, 38 670 consultas, 48 MB** (con papelera: 104,8 s). Para un curso vacío/pequeño: 0,39–0,43 s y ≈ 453 consultas (incluyendo papelera).

| Tabla | Antes → después |
|---|---:|
| `question_attempt_steps` / `question_attempt_step_data` | 66 697 / 45 996 → 0 |
| `question_attempts` / `question_usages` / `quiz_attempts` / `quiz_grades` | 23 002 / 2 301 / 2 301 / 483 → 0 |
| `grade_grades` / `grade_items` / `grade_categories` / `grade_settings` | 1 449 / 3 / 1 / 1 → 0 |
| `user_enrolments` / `role_assignments` / `enrol` | 1 506 / 1 506 / 3 → 0 |
| `course_modules` / `course_sections` / `course_format_options` / `context` (curso+cm+bloques) | 6 / 2 / 2 / 7 → 0 |
| `quiz` / `quiz_slots` / `quiz_sections` / `quiz_feedback` / `assign` / `assign_plugin_config` / `forum` / `forum_discussions` / `forum_posts` / `page` / `resource` | 1 / 10 / 1 / 1 / 1 / 7 / 1 / 2 / 3 / 1 / 2 → 0 (−1 por actividad, `resource` −2) |
| `question_bank_entries` / `question_versions` / `question` / `question_answers` / `question_references` / `question_categories` | 8 / 8 / 8 / 16 / 10 / 2 → 0 |
| `files` (en contextos del curso) | 6 → 0 (las filas; el contenido físico lo purga `\core\task\file_trash_cleanup_task` en cron; no medido) |
| `groups`, `groups_members`, `groupings`, `course_completions`, `course_modules_completion`, `event` (curso) | los existentes → 0 |
| **Se conservan** (por diseño) | `grade_grades_history` **+1 449** (auditoría de las notas borradas), `grade_items_history` +3, `grade_categories_history` +1, `logstore_standard_log` **+4 482** (eventos `user_enrolment_deleted`, `role_unassigned`…), `backup_controllers`/`backup_logs` (nunca se purgan), `task_adhoc` pendientes del curso (`regrade_final_grades`, `refresh_mod_calendar_events_task`) |

Número de tablas con columna `course`/`courseid`: **90**; con `userid`: **135** (186 con alguna columna de referencia a usuario) — sin una sola FK declarada, cada nueva tabla de plugin debe registrar su limpieza en `X_delete_instance` o en el *privacy provider*.

## 5. `delete_user` [obs]

`delete_user()` sobre `bkusr1` y `bkusr2` (matriculados en el curso 45 con una nota, un hilo de foro, completion y pertenencia a un grupo): **0,27 s y 0,19 s, 133 consultas cada uno**.

Registro `mdl_user` resultante: `deleted=1`, `username` → `bkusr1@example.com.<timestamp>`, `email` → md5, `firstname/lastname` **se conservan**, **`password` (hash) se conserva**, `auth` sin cambios.

| Referencia (tabla.columna) | Antes | Después de `delete_user` |
|---|---:|---:|
| `user_enrolments.userid`, `role_assignments.userid`, `groups_members.userid`, `user_preferences.userid`, `grade_grades.userid` | 1 c/u | **0** (se limpian) |
| `forum_discussions.userid`/`usermodified`, `forum_posts.userid` | 1 | **1** (el contenido **permanece**, mostrado como usuario eliminado) |
| `course_modules_completion`, `course_completions`, `course_completion_crit_compl`, `course_modules_viewed` | 1 c/u | **1** (permanecen) |
| `grade_grades_history.userid` | 1 | **2** (+1: la baja se audita) |
| `logstore_standard_log` (`userid`/`relateduserid`) | 4 / 10 | 4 / 15 (+eventos) |
| `notifications.useridto` | 2 | 2 |
| `tool_dataprivacy_request` | 0 | **1** (`type=2` borrado, `status=2`, «Automatically created upon user deletion.») |
| contexto de usuario (`context` nivel 30) | existe | existe (se conserva) |

Efecto global medido en la BD (2 usuarios): `grade_grades` −2, `groups_members` −2, `role_assignments` −2, `user_enrolments` −2, `user_preferences` −2, `grade_grades_history` +2, `tool_dataprivacy_request` +2. **El borrado de usuario es un *soft delete* con limpieza parcial** (decide por plugin vía `core_user` hooks / `*_user_deleted` y `\core\event\user_deleted`). Consecuencia relevante: un restore posterior **re-engancha datos a la fila `deleted=1`** (ver [[moodle-ejecucion-backup-restore]] §3.3).

## 6. Backup automatizado (`automated_backups.php`) [obs/cód]

**No se activó** `backup_auto_active` (ajuste global; la instancia es compartida). Se probó la pieza que ejecuta cada tarea: `backup_cron_automated_helper::launch_automated_backup($course, time(), $adminid)` (`bk_auto.php`), idéntica a la de `\core\task\course_backup_task`:

| Dato | Observado |
|---|---|
| Curso 148 (sin usuarios) | **0,48–0,50 s**, 46 MB, status 1 (OK), 26,5 KB |
| Destino | `files` (`component='backup'`, `filearea='automated'`) del contexto del curso (`backup_auto_storage=0`); nombre `backup-moodle2-course-148-live_bk_copy_nodata-20261006-1743.mbz` |
| Re-ejecución en el mismo minuto | **sobrescribe** (mismo nombre); la rotación depende de `backup_auto_max_kept=1` |
| Ajustes por defecto | `backup_auto_users=1`, `logs=0`, `histories=0`, `skip_hidden=1`, `skip_modif_days=30`, `max_kept=1`, `weekdays=0000000` |

**[cód]** `automated_backup_task` (cron) → `backup_cron_automated_helper::run_automated_backup()` → recorre `backup_courses` (`nextstarttime`) y **encola un `course_backup_task` por curso** (adhoc, con bloqueo `course_backup_adhoc_task_<id>`), fija `laststatus` (`QUEUED→UNFINISHED→OK|ERROR`) y llama a `remove_excess_backups`. Con la actividad real de la instancia (1 506 usuarios, 2 301 intentos) un curso así tardaría ≈ 100 s por curso; el diseño es **secuencial por worker**, sin límite de duración por curso.

## 7. Integridad global al cierre de las pruebas [obs]

`check_database_schema.php` → ok; `fix_orphaned_calendar_events.php` → 0 erróneos; `fix_orphaned_question_categories.php` → 4 huérfanas (de cursos restaurados a medias) **eliminadas con `--fix`**; `bk_orphans.sql`: residuos restantes = 2 `question_bank_entries` sin categoría (de la fuente), `task_adhoc` huérfanos (ejecutados después con `adhoc_task.php --id`: «Course with id N not found… Skipping regrade», 0,2 s cada uno), 142 `backup_controllers` de cursos borrados y **4 controllers en `800`** (restores abortados). Directorios temporales que no se limpian: `moodledata/temp/backup/<id>` (≈ 51–54 MB cada uno por cada restore/copia fallido: 263 MB acumulados).

## 8. Escalado ×10 de estas operaciones (extrapolación lineal)

| Operación | 1× (1 506 usr / 2 301 int.) | 10× (15 060 usr / 23 010 int.) |
|---|---|---|
| Copia sin usuarios | 1,2 s | ~2–3 s (depende de nº de actividades, no de usuarios) |
| Copia con usuarios | 553 s (1,24 M consultas) | **≈ 92 min, 12,4 M consultas**; progreso congelado en 0,857 durante ~70 min |
| Reset (fechas + datos) | 19 s (78 k consultas) | **≈ 3 min** (0,8 M consultas) |
| `delete_course` sin papelera | 13 s (38,7 k) | **≈ 2,2 min** |
| `delete_course` con papelera (backup con usuarios) | 105 s (873 k) | **≈ 17–19 min** y un `.mbz` de ≈ 12 MB en `files` |
| `delete_user` | 0,2–0,3 s (133 consultas) | igual (no depende del tamaño de los cursos, pero las filas de log/historial crecen) |
| Papelera de actividad | 0,4 s | igual |

## Lecciones para la nueva plataforma

1. **Copia de curso = clonado en BD, no backup+restore**: copiar estructura (`INSERT … SELECT` remapeando UUID) toma ~1 s con cualquier número de usuarios; copiar intentos debe ser una opción explícita. Moodle tarda 553 s y 1,24 M de consultas para clonar un curso con datos.
2. **Un job de copia necesita estados terminales y limpieza garantizada**: en Moodle un fallo deja `restore=800`, un curso `copying` visible, directorio temporal de 50 MB y una "copia en curso" eterna en la UI. Máquina de estados con `FAILED` + compensación (borrar destino, liberar temporales) en el mismo job.
3. **Reset como operación de dominio rápida** (19 s para 66 k pasos de intento): `DELETE … USING`/`TRUNCATE` por curso en una transacción + corrimiento de fechas con `Duration`, y registrar **auditoría** (Moodle escribe +1 452 filas en `grade_grades_history` al resetear notas).
4. **Papelera**: reutilizarla para actividades y cursos es buena idea (borrado lógico + retención 7 d), pero **no como backup completo síncrono**: bloquea la petición ~90 s con usuarios y puede guardar paquetes irrestaurables. Preferir *soft delete* (`deleted_at`, ocultar) y purga diferida; el backup en frío solo bajo demanda.
5. **Borrado de curso**: 90 tablas con `course/courseid`, 135 con `userid` y **ninguna FK** → limpieza dispersa por plugin y huérfanos garantizados cuando algo falla a medias. Diseñar con `ON DELETE CASCADE` en el grafo curso→actividad→intento y *soft delete* a nivel de curso con purga asíncrona.
6. **Borrado de usuario**: Moodle hace *soft delete* y deja contenido (foros, finalización, logs, hash de contraseña). Definir en la nueva plataforma la política: anonimizar (no conservar hash ni email), mantener autoría con alias, y que **un import nunca re-asocie datos a un usuario borrado**.
7. **Cola**: `task_adhoc` con `faildelay` exponencial y `attemptsavailable` es un buen modelo (reintentos con backoff), pero faltan *dead-letter* y limpieza de tareas de entidades borradas. Usar jobs con `entity_id` + `ON DELETE CASCADE` o verificación de existencia al iniciar.
8. **Backup automático**: modelar `course_backup_status(course_id, last_status, last_start, last_end, next_start)` como `backup_courses`, con política de rotación (`max_kept`) y destino configurable; ejecutar por curso en workers con *lock* (como `course_backup_adhoc_task_<id>`). Excluir historial/logs por defecto.

## Rutas clave en el código

- `backup/util/helper/copy_helper.class.php` (L84 `create_copy`, L124 `get_copies`), `lib/classes/task/asynchronous_copy_task.php`, `backup/util/helper/async_helper.class.php` (`send_message`), `backup/copy.php`, `backup/copyprogress.php`
- `lib/moodlelib.php`: `delete_user` L3593, `delete_course` L4684, `remove_course_contents` L4776, `reset_course_userdata` L5091; `course/lib.php` `course_delete_module` L705
- `admin/tool/recyclebin/classes/course_bin.php` (L96 `store_item`, L221 `restore_item`), `category_bin.php` (L106, L200), `event/` (observers), `task/`
- `backup/util/helper/backup_cron_helper.class.php` (L108 `run_automated_backup`, L449 `launch_automated_backup`, L615 `remove_excess_backups`), `lib/classes/task/automated_backup_task.php`, `course_backup_task.php`, `admin/cli/automated_backups.php`
- `lib/grade/grade_grade.php` L1202, `lib/classes/task/refresh_mod_calendar_events_task.php`, `admin/cli/adhoc_task.php`, `admin/cli/delete_course.php`
- Scripts del laboratorio: `bk_copy.php`, `bk_poll_controllers.sh`, `bk_reset.php`, `bk_recycle.php`, `bk_bin_restore.php`, `bk_bin_cleanup.php`, `bk_delete_course.php`, `bk_delete_user.php`, `bk_user_refs.php`, `bk_auto.php`, `bk_course_counts.php`, `bk_orphans.sql`
