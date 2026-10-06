---
tipo: conocimiento
estado: vigente
fecha: 2026-10-06
tags: [moodle, moodle5, cursos, course-format, modinfo]
---

# Moodle 5.0 — Modelo de curso, secciones, módulos y formatos

Parte de [[moodle-00-mapa]]. Código analizado: rama `MOODLE_500_STABLE` v5.0.11 (`version.php`: `$version = 2025041411.00`). Notas relacionadas: [[moodle-actividades-bloques-filtros-editores]], [[moodle-backup-restore-copia-cursos]], [[moodle-file-api-repositorios-contentbank-h5p]], [[moodle-rendimiento-cache-modinfo-reuso]], [[moodle-arquitectura-core]].

## 1. Jerarquía de datos

```
context(system) -> course_categories (árbol path/depth) -> course
course -> course_sections (1..n, section=0 es "General")
course_sections.sequence = "12,15,19"  (CSV ordenado de course_modules.id)
course_modules (cmid) -> modules.name  +  instance (id en tabla mod_<nombre>)
```

El curso NO contiene actividades directamente: cada actividad tiene **dos filas**: una en `course_modules` (el "slot" en el curso: visibilidad, grupo, completion, availability, sección) y otra en la tabla propia del plugin (`page`, `forum`, `quiz`...). Se enlazan por la pareja polimórfica `course_modules.module` (FK a `modules.id`, que da el nombre del plugin) + `course_modules.instance` (id en `{modname}`), sin FK real en BD.

### Tablas (de `lib/db/install.xml`)

| Tabla | Campos clave / notas |
|---|---|
| `course` | `category`, `sortorder`, `fullname` (char 1333), `shortname`, `idnumber`, `summary`, `format` (default `topics`), `startdate`, `enddate`, `relativedatesmode`, `marker` (sección resaltada), `visible`/`visibleold`, `groupmode`, `groupmodeforce`, `defaultgroupingid`, `lang`, `theme`, `calendartype`, `enablecompletion`, `showgrades`, `showreports`, `newsitems`, `maxbytes`, `legacyfiles`, `downloadcontent`, `showactivitydates`, `showcompletionconditions`, **`cacherev`** (revisión de caché modinfo), `originalcourseid` (curso origen en copia/restore), `requested`, `pdfexportfont`, `timecreated/modified`. Índices: category, idnumber, shortname, sortorder |
| `course_categories` | árbol por **materialized path**: `parent`, `path` ("/1/5/9"), `depth`, `sortorder`, `coursecount`, `visible/visibleold`, `theme`, `idnumber` |
| `course_sections` | `course`, `section` (nº posición, UNIQUE `course,section`), `name`, `summary(+format)`, `sequence` (TEXT CSV de cmids), `visible`, `availability` (JSON), **`component` + `itemid`** (nuevo: sección delegada a un plugin, ver §4), `timemodified` |
| `course_modules` | `course`, `module`, `instance`, `section` (FK a `course_sections.id`), `idnumber`, `added`, `indent`, `visible`, `visibleoncoursepage` (stealth), `visibleold`, `groupmode`, `groupingid`, `completion`, `completiongradeitemnumber`, `completionview`, `completionexpected`, `completionpassgrade`, `showdescription`, `availability` (JSON), `deletioninprogress` (borrado asíncrono), `downloadcontent`, `lang`, `score` |
| `modules` | `name` (char 20), `visible`, `cron`, `lastcron`, `search`. Catálogo de tipos de actividad instalados |
| `course_format_options` | `courseid`, `format`, `sectionid` (0 = opción de curso), `name`, `value` TEXT. UNIQUE (`courseid,format,sectionid,name`). Es un EAV para opciones específicas del formato (p.ej. `hiddensections`, `coursedisplay`, `activitytype`) |
| `course_modules_completion` / `course_modules_viewed` | estado de finalización por usuario y cm |
| `course_request`, `course_completion_*` | solicitud de curso por usuarios y reglas de finalización de curso |
| `groups`, `groupings`, `groups_members` | grupos de curso; `course_modules.groupmode` (0 no, 1 separados, 2 visibles) y `groupingid` filtran por actividad; `course.groupmodeforce` obliga el modo del curso a todas las actividades |
| `context` | polimórfico (`contextlevel`+`instanceid`, `path`, `depth`): CONTEXT_COURSE y CONTEXT_MODULE (cmid) cuelgan roles, archivos, filtros, bloques |

> [!warning] Anti-patrón central
> `course_sections.sequence` como CSV en TEXT y `course_modules.module/instance` sin FK obligan a código de "integridad" (`course_integrity_check()` en `course/lib.php`) y a reconstruir caché cada vez que se mueve algo. La nueva plataforma debe usar columnas `position` y FKs reales.

## 2. ERD (modelo Moodle)

```mermaid
erDiagram
  COURSE_CATEGORIES ||--o{ COURSE_CATEGORIES : "parent (path/depth)"
  COURSE_CATEGORIES ||--o{ COURSE : "category"
  COURSE ||--o{ COURSE_SECTIONS : "course"
  COURSE ||--o{ COURSE_MODULES : "course"
  COURSE_SECTIONS ||--o{ COURSE_MODULES : "section (+ sequence CSV)"
  MODULES ||--o{ COURSE_MODULES : "module"
  COURSE_MODULES ||..|| MOD_INSTANCE : "instance (polimorfico, sin FK)"
  COURSE ||--o{ COURSE_FORMAT_OPTIONS : "courseid"
  COURSE_SECTIONS ||--o{ COURSE_FORMAT_OPTIONS : "sectionid"
  COURSE_SECTIONS }o..o| MOD_SUBSECTION : "component=mod_subsection, itemid=subsection.id"
  COURSE_MODULES ||--o| CONTEXT : "CONTEXT_MODULE instanceid=cmid"
  COURSE ||--o| CONTEXT : "CONTEXT_COURSE instanceid=id"
  COURSE_MODULES ||--o{ COURSE_MODULES_COMPLETION : "coursemoduleid"
  COURSE ||--o{ GROUPS : "courseid"
  COURSE_MODULES }o--o| GROUPINGS : "groupingid"
  MOD_INSTANCE { int id string name text intro int introformat int course }
  COURSE_MODULES { int id int course int module int instance int section json availability int visible }
```

Convención de las tablas `mod_*`: toda tabla de actividad tiene `id`, `course`, `name`, `intro`, `introformat`, `timemodified` (+ columnas propias). `mod_subsection` es la excepción mínima: `id, course, name, timemodified`.

## 3. Ciclo de vida: crear curso y añadir actividad

**`create_course($data, $editoroptions)`** (`course/lib.php:1908`), en orden:
1. valida/normaliza (`sortorder=0`, completa `lang`, `calendartype`, defaults de `moodlecourse` config);
2. `$DB->insert_record('course')` → crea `context_course::instance()`;
3. guarda summary con editor + `overviewfiles` (filearea `course/overviewfiles`);
4. `course_get_format($id)->update_course_format_options($data)` (rellena `course_format_options`);
5. `fix_course_sortorder()` y `cache_helper::purge_by_event('changesincourse')`;
6. dispara `\core\event\course_created`, hook `\core_course\hook\after_course_created`;
7. `blocks_add_default_course_blocks()` (bloques por defecto según formato, `base::get_default_blocks()`);
8. crea secciones 0..`numsections` con `course_create_section()`;
9. `enrol_course_updated()` (instancias de matrícula por defecto: manual, self, guest).

**`create_module($moduleinfo)`** → `add_moduleinfo()` en `course/modlib.php:49`:
1. `can_add_moduleinfo()` (capability `mod/X:addinstance`);
2. dentro de `start_delegated_transaction()`: `add_course_module($newcm)` (inserta `course_modules` con `instance=0` y crea el contexto) → llama `{modname}_add_instance($moduleinfo,$mform)` (inserta en la tabla del plugin y devuelve id) → `UPDATE course_modules SET instance`;
3. guarda ficheros de `intro` (`file_save_draft_area_files`), tags;
4. `course_add_cm_to_section()` (añade cmid al `sequence` de la sección);
5. evento `course_module_created`; `edit_module_post_actions()` (completion, availability, calendario, grade items) y `rebuild_course_cache(courseid, partial)`.

`update_moduleinfo()` (línea 590) y `course_delete_module($cmid,$async)` (`course/lib.php:705`; con `async=true` marca `deletioninprogress=1` y encola `\core_course\task\course_delete_modules`) cierran el CRUD.

## 4. Subsecciones (nuevo en 5.0: `mod_subsection`) y secciones delegadas

- `mod/subsection` es una actividad normal (tabla `subsection`: `id, course, name, timemodified`) cuyo `add_instance` crea además una **fila en `course_sections` con `component='mod_subsection'` e `itemid=subsection.id`**. Así una sección "anidada" aparece dentro de otra sección como una actividad más; sólo se admite 1 nivel.
- La integración se hace con la clase `\mod_subsection\courseformat\sectiondelegate` que extiende `core_courseformat\sectiondelegatemodule` (`course/format/classes/sectiondelegatemodule.php`) → `core_courseformat\sectiondelegate` (`course/format/classes/sectiondelegate.php`: `instance()`, `has_delegate_class()`, `preprocess_section_name()`, `put_section_state_extra_updates()`, `get_section_action_menu()`, `get_parent_section()`, `section_updated()`).
- `section_info` expone `is_delegated()`, `get_component_instance()`, `is_orphan()`; `course_modinfo` expone `get_section_info_by_component()`, `has_delegated_sections()`, `get_sections_delegated_by_cm()`. Las secciones delegadas se ocultan de `get_listed_section_info_all()` (no aparecen en el índice principal).
- `backup_plan_builder::build_delegated_section_plan()` ([[moodle-backup-restore-copia-cursos]]) añade la sección delegada al plan al respaldar la actividad.
- Patrón reutilizable: `component/itemid` en `course_sections` = "esta sección es propiedad de un plugin". Se podría extender (otros plugins pueden implementar `sectiondelegate`).

## 5. Formatos de curso (`course/format/*`)

En 5.0 sólo quedan 4 formatos en core: **topics**, **weeks**, **singleactivity**, **social** (más `formatlegacy.php` para compat.). Los antiguos (`scorm`, `lams`) ya no existen.

| Formato | Para qué | Opciones (`course_format_options`) |
|---|---|---|
| `topics` | secciones temáticas numeradas/nombradas | `hiddensections`, `coursedisplay` (`COURSE_DISPLAY_SINGLEPAGE`=0 / `MULTIPAGE`=1) |
| `weeks` | secciones por semana calculadas desde `course.startdate` (`automaticenddate`) | idem + `automaticenddate` |
| `singleactivity` | el curso es una sola actividad (`activitytype`); `uses_sections()` false | `activitytype` (limitado por capability `mod/X:addinstance`) |
| `social` | foro social (sin secciones; `newsitems`) | — |

### API de formato: `core_courseformat\base` (`course/format/classes/base.php`, 2233 líneas)
Cada plugin `format_X` define `class format_X extends core_courseformat\base` en `lib.php`. Métodos sobrescribibles relevantes:
`uses_sections()`, `uses_course_index()`, `uses_indentation()`, `supports_ajax()`/`supports_components()` (editor reactivo), `get_section_name()`/`get_default_section_name()`, `get_view_url()`, `course_format_options($foreditform)`, `section_format_options()`, `get_format_options($section)`, `update_course_format_options()`, `create_edit_form_elements()`, `ajax_section_move()`, `can_delete_section()`/`delete_section()`, `delete_module()`, `move_section_after()`, `duplicate_section()`, `is_section_current()`, `is_section_visible()`, `allow_stealth_module_visibility()`, `get_default_blocks()`, `get_editor_custom_strings()`, `get_sections_preferences()` (colapsado de secciones guardado como user preference), `get_renderer()`/`get_output_classname()` (cada formato puede sobrescribir las clases de salida), `get_stateactions_instance()` y `get_stateupdates_instance()`.
Instancia: `course_get_format($courseorid)` → `base::instance()` con cache estática; `base::reset_course_cache()`.

> [!tip] Idea clave
> El formato es **estrategia de presentación + opciones**, no un modelo de datos distinto: todos los formatos comparten `course_sections`/`course_modules`. Los datos propios del formato van a `course_format_options` (EAV).

## 6. Editor de curso reactivo (nuevo desde 4.x, consolidado en 5.0)

Arquitectura Redux-like en JS, sin recargar página:

```
UI (componentes Mustache+JS)  ->  courseeditor.dispatch('cmHide', [ids])
   -> mutations.js (acciones) -> web service core_courseformat_update_course(action, courseid, ids, targetsectionid, targetcmid)
   -> PHP stateactions::cm_hide(stateupdates $updates, stdClass $course, array $ids, ...)
   -> stateupdates acumula {name, action: put|create|delete|remove, fields}  -> JSON
   -> statemanager.processUpdates() -> reactive components se re-renderizan
```

- JS base genérico: `lib/amd/src/local/reactive/` (`reactive.js`, `statemanager.js`, `basecomponent.js`, `dragdrop.js`, `overlay.js`, `debug.js`...).
- JS de curso: `course/format/amd/src/local/courseeditor/` (`courseeditor.js`, `mutations.js`, `contenttree.js`, `dndsection.js`, `dndcmitem.js`, `fileuploader.js`, `exporter.js`), `.../courseindex/` (`courseindex.js`, `cm.js`, `section.js`, `drawer.js`), `.../content/` (`section.js`, `actions.js`, `bulkedittools.js`).
- PHP: `course/format/classes/stateactions.php` (1217 líneas) con acciones: `cm_move`, `section_move`, `section_move_after`, `section_add`, `section_delete`, `section_hide/show`, `cm_show/hide/stealth`, `cm_duplicate`, `cm_delete`, `cm_moveright/moveleft` (indent), `cm_nogroups/visiblegroups/separategroups`, `section_content_collapsed/expanded`, `section_index_collapsed/expanded`, `cm_state`, `section_state`, `course_state`, `create_module`, `new_module`. `stateupdates.php`: `add_course_put()`, `add_section_put/create/delete/remove()`, `add_cm_put/create/delete/remove()`.
- Servicios en `course/format/classes/external/`: `update_course.php`, `get_state.php`, `create_module.php`, `new_module.php`, `file_handlers.php`. Se **valida por `is_callable([$actions,$action])`** y se devuelve el diff de estado (no la página).
- `course/format/classes/formatactions.php`: fachada `formatactions::course()/section()/cm($courseorid)` → `local/courseactions.php`, `sectionactions.php`, `cmactions.php` (API PHP de dominio reutilizable, usada también por webservices y backend).
- El **estado completo** (`course`, `section[]`, `cm[]`, `bulk`) se serializa desde `course/format/classes/output/local/state/*` (`course.php`, `section.php`, `cm.php`) y se hidrata en la carga inicial.
- Course index (panel lateral): árbol de secciones/actividades con indicadores de completion y colapso por usuario (user preferences vía `sections_preferences`).
- Nuevo 5.0: página **Activities overview** (`course/overview.php`, capability `moodle/course:viewoverview`) y `core_courseformat\activityoverviewbase` (`course/format/classes/activityoverviewbase.php`): cada módulo implementa `\mod_X\courseformat\overview` con `get_extra_overview_items()`, `get_due_date_overview()`, `get_actions_overview()`, `get_completion_overview()`, `get_grades_overviews()` (ej. `mod/assign/classes/courseformat/overview.php`). Es una tabla agregada por tipo de actividad.

## 7. API `core_course` y funciones de alto nivel (`course/lib.php`, 4976 líneas)

| Función | Qué hace |
|---|---|
| `create_course`, `update_course` | CRUD curso (valida fechas con `course_validate_dates`, no cambia `relativedatesmode` al actualizar) |
| `course_create_section`, `course_delete_section`, `move_section_to`, `course_update_section` | secciones |
| `add_course_module`, `course_add_cm_to_section`, `moveto_module`, `duplicate_module`, `set_coursemodule_visible/groupmode/idnumber` | cms |
| `course_delete_module`, `course_module_flag_for_async_deletion` | borrado diferido |
| `get_section_name`, `course_format_uses_sections`, `get_sorted_course_formats` | helpers |
| `course_get_cm_edit_actions`, `course_get_cm_move` | acciones de menú |
| `course_get_course_dates_for_user_ids` | fechas relativas por usuario (cache `course_user_dates`) |
| `course_classify_for_timeline`, `course_get_enrolled_courses_for_logged_in_user` | "My courses" / timeline |
| `course_check_updates`, `course_check_module_updates_since` | "hay novedades" en actividades |
| `course_integrity_check` | repara `sequence` vs `course_modules.section` |

Servicios web en `course/externallib.php` y `course/classes/external/*` (`core_course_get_contents`, `core_course_create_courses`, `core_course_duplicate_course`, `core_course_import_course`...). Hooks nuevos: `course/classes/hook/after_course_created.php`, `after_course_updated`, `before_course_deleted`, `before_course_viewed`, `after_form_definition*`, `after_form_submission`, `after_form_validation`, `before_activitychooserbutton_exported`; `course/format/classes/hook/after_cm_name_edited`, `after_course_content_updated`.

### Visibilidad (capas combinadas)
`course.visible`; `course_categories.visible`; `course_sections.visible`; `course_modules.visible` + `visibleoncoursepage` (**stealth**: visible a quien tenga enlace pero oculta de la página del curso, sólo si `allowstealth`); `visibleold` (recuerda estado al ocultar un padre); `availability` JSON en sección y cm (restricciones por fecha/grupo/agrupamiento/calificación/finalización/perfil: `availability/condition/*`); capability `moodle/course:viewhiddenactivities`. El cálculo final es `cm_info::uservisible` / `section_info::uservisible` dentro de modinfo (por usuario).

### Cursos y calendarios, fechas relativas
- `course.startdate/enddate` + `course.calendartype` (gregoriano por defecto). Eventos de actividad se escriben en `event` (`modulename`, `instance`, `courseid`); `course_module_update_calendar_events()` los regenera.
- **Relative dates** (`course.relativedatesmode`, requiere `$CFG->enablecourserelativedates`): las fechas de actividades (`mod/assign/classes/dates.php`) se desplazan respecto a la fecha de matriculación del usuario (`startoffset`); calculado en `course_get_course_dates_for_user_ids()` con cache `core/course_user_dates`.
- Grupos: `groupmode` de curso/actividad, `defaultgroupingid`; ver `group/`.

## 8. Plugin API de actividades (`mod_X`)

Estructura mínima (`mod/README.txt`): `version.php`, `lib.php`, `mod_form.php`, `view.php`, `index.php`, `db/install.xml`, `db/access.php` (capabilities), `db/upgrade.php`, `backup/moodle2/`, `pix/`, `lang/`, `classes/`.

Funciones obligatorias/habituales en `lib.php` (ej. `mod/page/lib.php`):
| Callback | Función |
|---|---|
| `page_supports($feature)` | declara `FEATURE_*`: `FEATURE_MOD_ARCHETYPE` (RESOURCE/ASSIGNMENT/OTHER/SYSTEM), `FEATURE_MOD_PURPOSE` (administration, assessment, collaboration, communication, content, interactivecontent, other), `FEATURE_MOD_INTRO`, `FEATURE_SHOW_DESCRIPTION`, `FEATURE_GROUPS`, `FEATURE_GROUPINGS`, `FEATURE_COMPLETION_TRACKS_VIEWS`, `FEATURE_COMPLETION_HAS_RULES`, `FEATURE_GRADE_HAS_GRADE`, `FEATURE_GRADE_OUTCOMES`, `FEATURE_ADVANCED_GRADING`, `FEATURE_BACKUP_MOODLE2`, `FEATURE_PLAGIARISM`, `FEATURE_COMMENT`, `FEATURE_RATE`, `FEATURE_USES_QUESTIONS`, `FEATURE_PUBLISHES_QUESTIONS`, `FEATURE_CAN_DISPLAY`, `FEATURE_CAN_UNINSTALL`, `FEATURE_NO_VIEW_LINK`, `FEATURE_QUICKCREATE`, `FEATURE_IDNUMBER`, `FEATURE_MODEDIT_DEFAULT_COMPLETION` (constantes en `lib/moodlelib.php:410-509`) |
| `page_add_instance($data,$mform)` / `_update_instance` / `_delete_instance($id)` | CRUD de la instancia (devuelve id) |
| `page_get_coursemodule_info($cm)` | devuelve `cached_cm_info` (nombre, icono, `customdata`, `content`) que se **cachea dentro de modinfo** |
| `page_pluginfile(...)`, `page_get_file_areas`, `page_get_file_info` | servir ficheros ([[moodle-file-api-repositorios-contentbank-h5p]]) |
| `page_reset_userdata`, `page_reset_course_form_*` | reset de curso |
| `page_view_actions/post_actions`, `page_check_updates_since`, `page_export_contents`, `page_dndupload_register/handle` | logs, novedades, export web service, subida por arrastre |
| `page_user_complete`, `page_user_outline`, `page_print_recent_activity` | informes |
| `\mod_X\courseformat\overview` | página "Activities overview" (5.0) |
| `\mod_X\courseformat\sectiondelegate` | sección delegada (sólo subsection) |
| `get_course_content_items` (callback) | entradas del activity chooser (`course/classes/local/service/content_item_service.php`) |

`moodleform_mod` (`course/moodleform_mod.php`) construye el formulario: secciones comunes (`standard_coursemodule_elements`: nombre, visibilidad, grupo, restricciones de acceso, completion, tags, competencias) + `definition()` del plugin. `course/modedit.php` orquesta (`prepare_new_moduleinfo_data`, `get_moduleinfo_data`).

## 9. Propuesta de modelado en PostgreSQL (nueva plataforma)

Objetivo: mantener la flexibilidad (actividades polimórficas, secciones anidadas) sin CSV ni EAV opacos.

```mermaid
erDiagram
  COURSE ||--o{ SECTION : has
  SECTION ||--o{ SECTION : "parent_section_id"
  SECTION ||--o{ COURSE_ITEM : "section_id + position"
  COURSE_ITEM ||--|| ACTIVITY : "activity_id (1:1 por tipo)"
  ACTIVITY_TYPE ||--o{ ACTIVITY : type
  COURSE_ITEM ||--o{ ITEM_RESTRICTION : availability
  ACTIVITY ||--o{ ACTIVITY_QUIZ : "tabla por tipo (PK=FK)"
  ACTIVITY ||--o{ ACTIVITY_ASSIGN : "tabla por tipo (PK=FK)"
  COURSE { uuid id text slug uuid category_id text format jsonb format_options int content_revision }
  SECTION { uuid id uuid course_id uuid parent_section_id int position text name bool visible }
  COURSE_ITEM { uuid id uuid section_id int position text activity_type uuid activity_id bool visible bool stealth jsonb availability }
```

Recomendaciones concretas:
1. **Un solo "slot" tipado + tablas de subtipo con PK=FK** (Class Table Inheritance): `course_item(id, course_id, section_id, position, activity_type, visible, availability jsonb, completion jsonb...)` y tablas `assignment`, `quiz`, `forum`, `page`... con `item_id uuid PRIMARY KEY REFERENCES course_item(id) ON DELETE CASCADE`. Elimina la pareja `module/instance` huérfana y da integridad referencial. Alternativa para tipos simples (page/url/label/file): columna `config jsonb` con validación por JSON Schema en Spring.
2. **Orden con `position`** (int o `numeric`/lexorank) y `UNIQUE (section_id, position) DEFERRABLE INITIALLY DEFERRED`; mover = `UPDATE` de posiciones, no editar un CSV. Mismo patrón para secciones.
3. **Secciones anidadas** con `parent_section_id` (autorreferencia) en vez del hack `component/itemid`; limitar profundidad en servicio.
4. **`availability` y `completion` como `jsonb`** (Moodle ya lo hace con JSON) con índice GIN sólo si se consulta; el árbol de condiciones se evalúa en el servicio.
5. **`course_format_options` → `jsonb format_options` en `course` y `section`** con tipos validados por formato (Bean Validation); si se necesitan consultas, columnas explícitas para las 3-4 opciones habituales (`display_mode`, `hidden_sections`).
6. **`content_revision bigint`** en `course` (equivalente a `cacherev`) incrementado en cada cambio estructural; clave de caché `course:{id}:{rev}` ([[moodle-rendimiento-cache-modinfo-reuso]]).
7. Categorías con `ltree` de PostgreSQL (o `parent_id` + CTE recursivo) en lugar de `path` varchar; `course.slug` único + `external_id` (idnumber) único parcial `WHERE external_id IS NOT NULL`.
8. IDs: `uuid` (v7) o `bigint identity`; timestamps `timestamptz` (Moodle usa epoch int).
9. Borrado asíncrono: columna `deletion_state` (`active|pending|deleted`) en `course_item` (réplica de `deletioninprogress`) + job (Spring Batch/`@Scheduled`/cola).

## Lecciones para la nueva plataforma

- **Replicar**: separación "slot en el curso" vs "contenido de la actividad"; es lo que permite mover/ocultar/duplicar/restaurar actividades genéricamente. Hacerlo con herencia de tablas tipadas y FK real.
- **Replicar**: contrato de plugin de actividad en Spring: interfaz `ActivityModule` con `supports(Feature)`, `create/update/delete`, `contentInfo(cm)` (equivalente a `get_coursemodule_info`), `backupContributor`, `overviewProvider`, usando `FEATURE_*` como `enum Feature` y `Purpose` (assessment, content, collaboration...). Descubrir módulos con `@Component` + `ServiceLoader`/Spring `ObjectProvider`.
- **Replicar**: las acciones de edición como API de **comandos que devuelven un diff de estado** (`stateactions` → `stateupdates`): `POST /courses/{id}/actions/{action}` → `[{name:'cm', action:'put', fields:{...}}]`; en Next.js usar un store (Zustand/Redux Toolkit/React Query con `setQueryData`) que aplique el diff; drag&drop optimista con rollback. Evita rehidratar toda la página.
- **Replicar**: el 'course index' + 'activities overview' + colapso de secciones por usuario (tabla `user_course_ui_prefs`).
- **Evitar**: `sequence` CSV, EAV `course_format_options`, `module/instance` sin FK, `section` numérica como identidad (Moodle usa número de posición como clave de URL y la renumera al mover) y flags de visibilidad dispersos; modelar `visibility` como enum (`visible|hidden|stealth`) + restricciones `jsonb`.
- **Evitar** el patrón "formatos = clases PHP con herencia de 2000 líneas": usar un conjunto reducido (`topics`, `weeks`, `single_activity`) como estrategia de render en Next.js (React components por formato) y opciones en `jsonb`.
- **Mapear** `course_modinfo/cm_info` a un DTO precalculado por curso (`CourseStructureView`) cacheado en Redis/Caffeine e invalidado por `content_revision`; las restricciones por usuario se evalúan sobre ese DTO, no por consulta.
- Mantener **fechas relativas** como funcionalidad opcional (`relative_dates boolean`) calculando `offset = enrolment.start - course.start`.

## Rutas clave en el código

- `lib/db/install.xml` (tablas `course` L70, `course_categories` L121, `course_modules` L322, `course_sections` L378, `course_format_options` L420, `modules` L812, `context` L1198)
- `course/lib.php` (`create_course` L1908, `update_course` L2059, `create_module` L3018, `duplicate_module` L3136, `course_delete_module` L705, `course_integrity_check` L296)
- `course/modlib.php` (`add_moduleinfo` L49, `update_moduleinfo` L590, `can_add_moduleinfo`, `get_moduleinfo_data`)
- `course/moodleform_mod.php`, `course/modedit.php`, `course/view.php`, `course/overview.php`
- `course/format/classes/base.php`, `stateactions.php`, `stateupdates.php`, `formatactions.php`, `sectiondelegate.php`, `sectiondelegatemodule.php`, `activityoverviewbase.php`
- `course/format/classes/external/update_course.php`, `get_state.php`
- `course/format/amd/src/local/courseeditor/*`, `courseindex/*`, `content/*`; `lib/amd/src/local/reactive/*`
- `course/format/topics|weeks|singleactivity|social/lib.php`
- `mod/subsection/` (`classes/courseformat/sectiondelegate.php`, `classes/manager.php`, `db/install.xml`)
- `lib/modinfolib.php` (`course_modinfo`, `cm_info`, `section_info`, `get_fast_modinfo` L2873, `rebuild_course_cache` L3079)
- `lib/moodlelib.php` L410-509 (constantes `FEATURE_*`, `MOD_PURPOSE_*`, `MOD_ARCHETYPE_*`)
- `mod/README.txt`, `mod/page/lib.php` (plantilla de callbacks)
