---
tipo: conocimiento
estado: vigente
fecha: 2026-10-06
tags: [moodle, moodle5, backup, restore, mbz, copia-de-cursos]
---

# Moodle 5.0 — Backup, restore, importación y copia de cursos

Parte de [[moodle-00-mapa]]. Modelo del curso en [[moodle-curso-modelo-datos-y-formatos]]; ficheros dentro del backup en [[moodle-file-api-repositorios-contentbank-h5p]]; reutilización y rendimiento en [[moodle-rendimiento-cache-modinfo-reuso]].

## 1. Visión general

Un backup de Moodle es un **paquete `.mbz`** (zip, o tar.gz según `mbz_packer`, `lib/filestorage/mbz_packer.php`) con un árbol de XML + un directorio `files/` indexado por `contenthash`. Es el **único formato de intercambio completo** de cursos: se usa para backup/restore, importar contenido de otro curso, copiar cursos (asíncrono) y copias automáticas programadas.

Está implementado como un **motor de planes** (patrón Command/Composite) con tres capas: *controller → plan → tasks → steps*, común a backup y restore (`backup/util/plan/*`).

```
backup_controller (type=course|section|activity, format=moodle2, mode, interactive, userid)
  └ backup_plan (backup_plan_builder::build_plan)
      ├ backup_root_task      (settings globales: users, files, anonymize, blocks, comments, badges, logs...)
      ├ backup_course_task    (course.xml, enrolments, roles, filtros, gradebook, groups, questions, completion...)
      │   ├ backup_section_task   × cada sección (sections/section_<id>/section.xml)
      │   ├ backup_activity_task  × cada cm (activities/<mod>_<cmid>/<mod>.xml + module.xml ...)
      │   └ backup_block_task     × cada bloque (blocks/<name>_<id>/block.xml)
      └ backup_final_task     (users.xml, files.xml, moodle_backup.xml, zip, store en filearea)
```

Constantes (`backup/backup.class.php`): `TYPE_1COURSE|1SECTION|1ACTIVITY`; formatos `FORMAT_MOODLE='moodle2'`, `MOODLE1`, `IMSCC1`, `IMSCC11`; modos `MODE_GENERAL=10`, `IMPORT=20`, `SAMESITE=40`, `AUTOMATED=50`, `CONVERTED=60`, `ASYNC=70`, `COPY=80`; ejecución `EXECUTION_INMEDIATE=1|DELAYED=2`; estados `STATUS_CREATED 100 → PLANNED 300 → CONFIGURED 400 → SETTING_UI 500 → NEED_PRECHECK 600 → AWAITING 700 → EXECUTING 800 → FINISHED_ERR 900 | FINISHED_OK 1000`; restore: `TARGET_NEW_COURSE=2`, `CURRENT_ADDING=1`, `CURRENT_DELETING=0`, `EXISTING_ADDING=4`, `EXISTING_DELETING=3`; `backup::VERSION=2025041400`, `RELEASE='5.0'`.

## 2. Estructura del paquete `.mbz` (moodle2)

```
moodle_backup.xml        # manifiesto: versión, origen, settings, contenidos (secciones, actividades), ficheros
course/course.xml  roles.xml  enrolments.xml  filters.xml  comments.xml  badges.xml  calendar.xml
     completiondefaults.xml  competencies.xml  contentbank.xml  inforef.xml
sections/section_<id>/section.xml  inforef.xml
activities/<modname>_<cmid>/module.xml  <modname>.xml  grades.xml  grading.xml  grade_history.xml
     roles.xml  filters.xml  comments.xml  completion.xml  calendar.xml  logs.xml  xapistate.xml  inforef.xml
blocks/<name>_<instanceid>/block.xml  inforef.xml
files.xml  groups.xml  users.xml  roles.xml  scales.xml  outcomes.xml  questions.xml
gradebook.xml  grade_history.xml  completion.xml  logs.xml
files/<2 primeros chars del sha1>/<sha1>      # contenido deduplicado
```
(Nombres tomados de `backup/moodle2/backup_{root,course,section,activity,final}_task.class.php`.)

- **`inforef.xml`** por cada nivel lista las referencias a IDs externas usadas (`userref`, `fileref`, `question_categoryref`, `roleref`, `scaleref`, `outcomeref`, `groupref`...). Se rellenan con *anotaciones* (`annotate_ids('user','userid')`, `annotate_files('mod_page','intro',null)`) durante la generación de cada elemento; después `backup_final_task` genera `users.xml`, `files.xml`, `questions.xml`... **sólo con lo anotado**. Esto asegura portabilidad y minimalismo.
- Los enlaces internos en contenido HTML se **codifican** en el backup: `backup_page_activity_task::encode_content_links()` convierte `https://site/mod/page/view.php?id=5` en `$@PAGEVIEWBYID*5@$`; en el restore, `restore_decode_rule('PAGEVIEWBYID', '/mod/page/view.php?id=$1', 'course_module')` lo reescribe con el nuevo cmid (tras mapeo).

## 3. Cómo está implementado (clases)

| Capa | Ruta | Responsabilidad |
|---|---|---|
| Controller | `backup/controller/backup_controller.class.php`, `restore_controller.class.php`, `base_controller.class.php` | máquina de estados, checksum, serialización completa (`save_controller` → `backup_controllers.controller` TEXT con objeto PHP serializado), `execute_plan()` |
| Plan builder | `backup/moodle2/backup_plan_builder.class.php`, `restore_plan_builder.class.php` | arma el árbol de tasks según `type` (`build_activity_plan`, `build_section_plan`, `build_course_plan`, `build_delegated_section_plan` para subsecciones) |
| Factories | `backup/util/factories/backup_factory.class.php`, `restore_factory.class.php`, `convert_factory.class.php` | instancian tasks por formato |
| Tasks | `backup/moodle2/backup_*_task.class.php`, `restore_*_task.class.php`; base `backup/util/plan/base_task.class.php` | agrupan steps + **settings** (ej. `userinfo`, `files`, `anonymize`) |
| Steps | `backup/moodle2/backup_stepslib.php` (`backup_course_structure_step`, `backup_gradebook_structure_step`, `backup_groups_structure_step`, `backup_main_structure_step`, `backup_zip_contents`, `backup_store_backup_file`...), `restore_stepslib.php` (`restore_section_structure_step`, `restore_course_structure_step`, `restore_module_structure_step`, `restore_gradebook_structure_step`, `restore_decode_interlinks`, `restore_rebuild_course_cache`...) | unidad atómica: *execution step* o *structure step* |
| Estructura XML | `backup/util/structure/backup_nested_element.class.php`, `backup_final_element`, `backup_attribute`, `backup_optigroup` | DSL para describir el árbol y `set_source_table('page', ['id' => backup::VAR_ACTIVITYID])` / `set_source_sql` |
| XML IO | `backup/util/xml/xml_writer.class.php`, `output/`, `parser/` (SAX parser), `contenttransformer/` | escritura streaming; parser dirigido por `restore_path_element` (SAX) → baja memoria |
| Settings | `backup/util/settings/{root,course,section,activity}/*`, `setting_dependency` | árbol de ajustes con dependencias (si no `users` entonces no `comments`...) |
| UI | `backup/util/ui/*` (`backup_ui`, `restore_ui`, stages) y plantillas | asistente multi-etapa (initial, schema, confirmation, final / restore: confirm, destination, settings, schema, review, process, complete) |
| DB ops | `backup/util/dbops/backup_controller_dbops.class.php`, `restore_dbops.class.php`, `backup_plan_dbops` | crea tablas temporales, `get_moodle_backup_information()`, crea cursos, mapeos |
| Helpers | `backup/util/helper/` (`backup_cron_helper`, `async_helper`, `copy_helper`, `backup_general_helper`, `backup_file_manager`, `restore_prechecks_helper`, `restore_decode_*`, `backup_anonymizer_helper`) | |

### Tablas de soporte
| Tabla | Rol |
|---|---|
| `backup_controllers` | `backupid` (char 32 único), `operation` (backup/restore), `type`, `itemid`, `format`, `interactive`, `purpose`(=mode), `userid`, `status`, `execution`, `executiontime`, `checksum`, `progress` (float), `controller` (**objeto serializado**), timestamps |
| `backup_courses` | por curso: `laststarttime`, `lastendtime`, `laststatus` (OK/ERROR/UNFINISHED/SKIPPED/WARNING/NOTYETRUN/QUEUED), `nextstarttime` (copias automáticas) |
| `backup_logs` | log por `backupid` (nivel 10-50) |
| `backup_ids_temp` | **tabla temporal** por operación: `backupid, itemname, itemid, newitemid, parentitemid, info`; guarda anotaciones (backup) y el **mapeo old→new id** (restore). Clave única `(backupid,itemname,itemid)` |
| `backup_files_temp` | tabla temporal de ficheros anotados |
| `stored_progress`, `task_adhoc` | progreso para UI y cola de tareas asíncronas |

### Mapeo de IDs en restore (`set_mapping` / `get_mappingid`)
`restore_structure_step::set_mapping($itemname,$oldid,$newid,$restorefiles=false,$filesctxid=null,$parentid=null)` guarda en `backup_ids_temp`. Cada `process_<elemento>($data)` inserta la fila con IDs nuevas y registra el mapeo; los hijos hacen `$this->get_mappingid('forum_discussion',$data->discussion)`. Orden y dependencias están garantizados por el plan (secciones → cms → ...), y los ficheros se restauran con `add_related_files(component, filearea, mappingname)` ([[moodle-file-api-repositorios-contentbank-h5p]]).

## 4. Contrato de plugin: cada plugin aporta `backup/moodle2/`

### Actividades (`mod_X`)
Requisito: `FEATURE_BACKUP_MOODLE2 => true` en `X_supports()`; `backup_plan_builder.class.php` hace `require_once` de `mod/X/backup/moodle2/backup_X_activity_task.class.php` sólo si lo cumple. Ejemplo mínimo `mod/page/backup/moodle2/`:

- `backup_page_activity_task.class.php` (extiende `backup_activity_task`): `define_my_settings()`, `define_my_steps()` (añade `backup_page_activity_structure_step('page_structure','page.xml')`), `static encode_content_links($content)`.
- `backup_page_stepslib.php`: `define_structure()` — `new backup_nested_element('page', ['id'], [campos...])`, `set_source_table('page',['id'=>backup::VAR_ACTIVITYID])`, `annotate_files('mod_page','intro',null)`, `annotate_files('mod_page','content',null)`, `return $this->prepare_activity_structure($page)` (envuelve en `<activity>` con `moduleid`, `modulename`, `contextid`).
- `restore_page_activity_task.class.php`: `define_my_steps()`, `define_decode_contents()` (`restore_decode_content('page', ['intro','content'], 'page')`), `define_decode_rules()`, `define_restore_log_rules()`.
- `restore_page_stepslib.php`: `define_structure()` con `restore_path_element('page','/activity/page')`, `process_page($data)` (`$data->course = $this->get_courseid(); insert_record('page',$data); $this->apply_activity_instance($newitemid)`), `after_execute()` → `add_related_files`.

Actividades complejas (ej. `mod/forum/backup/moodle2/backup_forum_stepslib.php`): árbol anidado `forum → discussions → discussion → posts → post → ratings/tags`, más `subscriptions`, `digests`, `readposts`, `trackedprefs`, `grades`; elementos con datos de usuario se activan sólo `if ($userinfo)` y se anotan `userid`s. Hay `backup_forum_settingslib.php` para ajustes extra.

### Subplugins y plugins "contribuyentes"
Clases base en `backup/moodle2/`: `backup_plugin`, `backup_subplugin`, `backup_format_plugin` (datos de formato de curso: `course/format/*/backup/`), `backup_local_plugin`, `backup_enrol_plugin`, `backup_plagiarism_plugin`, `backup_qtype_plugin` / `backup_qtype_extrafields_plugin`, `backup_qbank_plugin`, `backup_gradingform_plugin`, `backup_theme_plugin`, `backup_report_plugin`, `backup_coursereport_plugin`, `backup_tool_plugin`. Mecanismo: el elemento padre declara un **punto de conexión** `$this->add_plugin_structure('format', $course, false)`; cada plugin del tipo aporta `define_course_plugin_structure()` o `define_section_plugin_structure()`; p.ej. `quizaccess_*` usa `backup_mod_quiz_access_subplugin`. Los hijos se serializan dentro del XML del padre bajo `<plugin_<tipo>_<nombre>_<punto>>`.

### Bloques
`backup_<bloque>_block_task.class.php` (+ `backup_default_block_task` para los que no definen). Los bloques con ficheros o configuración serializada se re-mapean en `restore_block_instance_structure_step` (`block_instances.configdata` base64+serialize se decodifica y reescribe; `restore_review_pending_block_positions` posteriores).

## 5. Flujos funcionales

| Flujo | Entrada UI | Mecánica |
|---|---|---|
| **Backup manual** | `backup/backup.php` | `backup_controller` (MODE_GENERAL) → wizard → plan → fichero en `files` con `component='backup'`, `filearea='course'|'section'|'activity'` (contexto del curso/cm) o `user/backup` (área privada del usuario) según preferencias |
| **Backup automatizado** | tarea programada `lib/classes/task/automated_backup_task.php` → `backup_cron_helper::run_automated_backup()` | selecciona cursos (`backup_courses.nextstarttime`), encola `course_backup_task` (adhoc) por curso, destino en `backup/automated` y/o directorio externo, rotación por `keep`, informe al admin |
| **Restore** | `backup/restore.php` / `restorefile.php` | `restore_controller` (target: nuevo curso, fusionar, borrar+restaurar) con `restore_prechecks_helper` (ve roles, compatibilidad, versión), mapea usuarios (`restore_dbops`) y roles |
| **Import** | `backup/import.php` | backup `MODE_IMPORT` (sin usuarios, sin fichero; en memoria) del curso origen + restore en el destino en una sola operación; permite elegir actividades/secciones |
| **Copia de curso** | `backup/copy.php`, `copyprogress.php` | `copy_helper::create_copy($copydata)` (`backup/util/helper/copy_helper.class.php:84`): crea `backup_controller(TYPE_1COURSE, MODE_COPY, interactive no)`, crea un curso vacío (`restore_dbops::create_new_course`), crea `restore_controller(TARGET_NEW_COURSE)`, marca backup `STATUS_AWAITING` y **encola `\core\task\asynchronous_copy_task`** (adhoc). El plan se ejecuta en cron/worker; progreso en `backup_controllers.progress` y notificación `async_helper::send_message()` |
| **Backup/restore asíncrono** | `$CFG->enableasyncbackup` (`async_helper::is_async_enabled()`) | si activo, `execution=EXECUTION_DELAYED` + `asynchronous_backup_task` / `asynchronous_restore_task` (`lib/classes/task/`) que recargan el controller por `backupid`, verifican estado `STATUS_AWAITING` y ejecutan con `db_updater` de progreso |
| **Backup de una actividad** | menú "Backup" de cm | `TYPE_1ACTIVITY`, fichero en `backup/activity` |
| **Duplicar actividad/sección** | `duplicate_module()` (`course/lib.php:3136`) | usa un backup de actividad + restore en el mismo curso (`MODE_IMPORT` / `TARGET_CURRENT_ADDING`), con renombrado "(copy)" |
| **Conversores** | `backup/converter/{moodle1,imscc1,imscc11}`, `backup/cc/` | restauran formatos antiguos (Moodle 1.9) o IMS Common Cartridge convirtiéndolos al formato moodle2 |

> [!warning] Detalles que importan
> - El `backup_controllers.controller` guarda el objeto PHP **serializado completo** (plan, tasks, settings): imposible de portar y frágil entre versiones (`backup::VERSION`, `release`). Moodle sólo garantiza restore hacia versiones iguales o superiores.
> - Los checksums (`calculate_checksum`) evitan manipulaciones del controller.
> - La anonimización (`backup_anonymizer_helper`) sustituye datos de usuario y sólo aplica a `MODE_` según capability `moodle/backup:anonymise`.
> - Capabilities: `moodle/backup:backupcourse|backupsection|backupactivity|backuptargetimport|downloadfile|configure|userinfo|anonymise`, `moodle/restore:restorecourse|restoresection|restoreactivity|restoretargetimport|uploadfile|configure|rolldates|userinfo|createuser|viewautomatedfilearea`.

## 6. Reset de curso (relacionado)

`course/reset.php` + `reset_course_userdata($data)` (`lib/moodlelib.php:5091`): borra datos de usuario (no estructura) tras un fin de curso, con opción de **desplazar fechas** (`reset_start_date` → `timeshift`: actualiza `course.startdate`, eventos `event.timestart`, `availability_date\condition::update_all_dates`, y cada módulo desplaza sus fechas en `X_reset_userdata($data)`/`X_reset_course_form_definition`). Dispara `course_reset_started`/`ended`. Es una alternativa barata a restore para "reutilizar el curso el siguiente periodo".

## 7. Comparativa con las alternativas de reutilización

| Necesidad | Mecanismo Moodle | Costo | Notas |
|---|---|---|---|
| Archivo / traslado entre sitios | backup `.mbz` | alto | formato propio estable-ish |
| Reusar contenido entre cursos | import | medio | sin usuarios |
| Clonar curso completo | copy (async) | medio-alto | backup+restore sobre el mismo sitio |
| Siguiente edición del mismo curso | reset (+shift dates) | bajo | mantiene IDs, borra datos de usuario |
| Plantillas | curso plantilla + copy / `course_categories` + permisos | — | no hay "plantilla" como entidad; se usa un curso modelo (y la opción de Moodle de "Course templates" en `course/classes/...` vía copy) |

## Lecciones para la nueva plataforma

- **Replicar** el concepto de *paquete portable de curso* (export/import), pero con **JSON versionado** (`schemaVersion`) + `files/<sha256>` en ZIP en lugar de ~30 XML. Mantener el manifiesto (`manifest.json`) con versión de esquema, origen y lista de contenidos.
- **Replicar** el diseño **plan → tasks → steps** como pipeline ejecutado por un job asíncrono (Spring Batch o un worker con cola persistida): pasos idempotentes, progreso en una tabla `job_execution(id, type, status, progress, error, payload jsonb)`. Evitar serializar objetos Java; guardar sólo *parámetros* y *estado*.
- **Replicar** el contrato "cada módulo aporta su serializador": interfaz `ActivityExporter`/`ActivityImporter` (`export(ActivityContext) -> JsonNode`, `import(JsonNode, IdMapper)`) descubierta por `activity_type`; test de contrato obligatorio para cada nuevo tipo (equivalente a `FEATURE_BACKUP_MOODLE2`).
- **Replicar** el **IdMapper** (`backup_ids_temp`): mapa `(entityType, oldId) → newId` en memoria/tabla temporal durante la importación, con reglas de decodificación de enlaces internos (`$@PAGEVIEWBYID*id@$` → usar `activity://<uuid>` en el HTML guardado, resuelto al renderizar, y así evitar regex en el restore).
- **Replicar** anotaciones de dependencias (qué usuarios/archivos/preguntas se usan) para exportar sólo lo necesario y permitir "con/sin datos de usuario" y anonimización.
- **Evitar** las restricciones de compatibilidad por versión exacta: versionar y migrar el esquema del paquete (Jackson `@JsonVersion` + migradores) y no depender de clases.
- **Copy/Import/Reset**: implementar `clone` directamente en base de datos para el caso común (`INSERT ... SELECT` con remapeo de UUID dentro de una transacción) y reservar el paquete para movimiento entre instancias; `reset` como operación de dominio que desplaza fechas (`Duration`) y limpia datos de usuario por módulo vía evento `CourseResetRequested`.
- **Operación**: backups automáticos programados (`@Scheduled`/Quartz) con rotación y estado por curso (tabla `course_backup_status` ≈ `backup_courses`), notificación al finalizar y descarga firmada del fichero.

## Rutas clave en el código

- `backup/backup.class.php` (constantes), `backup/controller/*`, `backup/util/plan/*`, `backup/util/structure/*`, `backup/util/xml/*`
- `backup/moodle2/backup_plan_builder.class.php`, `restore_plan_builder.class.php`, `backup_stepslib.php`, `restore_stepslib.php`, `backup_*_task.class.php`, `backup_plugin.class.php`, `backup_format_plugin.class.php`, `backup_subplugin.class.php`
- `backup/util/dbops/backup_controller_dbops.class.php`, `restore_dbops.class.php`
- `backup/util/helper/copy_helper.class.php`, `async_helper.class.php`, `backup_cron_helper.class.php`, `restore_decode_rule.class.php`
- `backup/copy.php`, `backup/import.php`, `backup/restore.php`, `backup/backup.php`, `backup/externallib.php`
- `lib/classes/task/asynchronous_backup_task.php`, `asynchronous_restore_task.php`, `asynchronous_copy_task.php`, `automated_backup_task.php`, `course_backup_task.php`
- `lib/filestorage/mbz_packer.php`
- `mod/page/backup/moodle2/*`, `mod/forum/backup/moodle2/*`, `mod/quiz/backup/moodle2/*` (subplugin de accessrule)
- `lib/db/install.xml` (`backup_controllers` L3016, `backup_courses` L2747, `backup_logs` L3046)
- `course/reset.php`, `lib/moodlelib.php` (`reset_course_userdata` L5091)
