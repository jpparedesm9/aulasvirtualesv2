---
tipo: conocimiento
estado: vigente
fecha: 2026-10-06
tags: [moodle, moodle5, actividades, completion, calendario, capabilities, supports]
---

# El contrato de una actividad Moodle: `mod_xxx_supports`, finalización, calendario, fechas, eventos y capabilities

Parte de [[moodle-00-mapa]]. Describe **qué debe cumplir un módulo para integrarse en el curso**. Es la base de la propuesta [[moodle-actividad-como-plugin]]. Actividades concretas: [[moodle-mod-forum]], [[moodle-mod-colaboracion-aprendizaje]], [[moodle-mod-recursos-contenido]], [[moodle-mod-contenido-interactivo-externo]]. Priorización: [[moodle-priorizacion-actividades]].

> [!info] Inventario real de `mod/` en MOODLE_500_STABLE (v5.0.11)
> 23 módulos: `assign, bigbluebuttonbn, book, choice, data, feedback, folder, forum, glossary, h5pactivity, imscp, label, lesson, lti, page, qbank, quiz, resource, scorm, subsection, url, wiki, workshop`. **No existen** `chat` ni `survey` (retirados en 5.0, ver `UPGRADING.md`). Los 23 tienen `backup/moodle2/`.

## 1. Anatomía de un plugin `mod_xxx`

| Archivo / carpeta | Función |
|---|---|
| `version.php` | `$plugin->component`, `version`, `requires`, `maturity` |
| `db/install.xml` | Esquema (XMLDB), tablas `{xxx}` con `id, course, name, intro, introformat, timemodified` en casi todas |
| `db/upgrade.php` | Migraciones numeradas por versión |
| `db/access.php` | Capabilities (`captype`, `contextlevel`, `archetypes`, `clonepermissionsfrom`, `riskbitmask`) |
| `db/events.php`, `classes/observer.php` | Observers de eventos |
| `db/tasks.php` | Tareas programadas (cron) |
| `db/messages.php` | Proveedores de mensajes/notificaciones |
| `db/services.php` | Web services (para la app móvil / API) |
| `lib.php` | **Callbacks obligatorios**: `xxx_supports`, `xxx_add_instance`, `xxx_update_instance`, `xxx_delete_instance` |
| `mod_form.php` | Formulario de configuración (clase `mod_xxx_mod_form`) |
| `view.php`, `index.php` | Vista de actividad / listado por curso |
| `classes/event/` | Eventos de dominio |
| `classes/completion/custom_completion.php` | Reglas de finalización propias |
| `classes/dates.php` | "Fechas importantes" de la actividad |
| `classes/privacy/provider.php` | GDPR (exportar/borrar datos de usuario) |
| `classes/search/` | Indexación global |
| `backup/moodle2/` | Backup/restore (necesario para **duplicar**) |
| `classes/courseformat/overview.php` | (5.0) Página "Resumen de actividad" (en `assign`, `feedback`, `workshop`) |

Descubrimiento: `core_component::get_plugin_list('mod')` + `component_callback($component, $function, $params, $default)` (`lib/moodlelib.php` L7460) resuelve `mod_<name>_<callback>` por convención de nombres; es el mecanismo de "registro de plugins" de Moodle (por **convención de nombres de función**, no por interfaz).

Tablas `course_modules` (core): `course, module, instance, section, idnumber, visible, visibleoncoursepage, groupmode, groupingid, completion, completiongradeitemnumber, completionview, completionexpected, completionpassgrade, showdescription, availability (json), deletioninprogress, downloadcontent, lang`. **`course_modules` es el "puntero polimórfico"**: `module` -> tabla `modules`; `instance` -> id en la tabla del plugin (`forum.id`, etc.). Es una asociación polimórfica débil (sin FK real).

## 2. `FEATURE_*` (`lib/moodlelib.php` L410-509)

Constantes (valor string): `FEATURE_GRADE_HAS_GRADE`, `GRADE_HAS_PENALTY`, `GRADE_OUTCOMES`, `ADVANCED_GRADING`, `CONTROLS_GRADE_VISIBILITY`, `PLAGIARISM`, `COMPLETION`, `COMPLETION_TRACKS_VIEWS`, `COMPLETION_HAS_RULES`, `NO_VIEW_LINK`, `IDNUMBER`, `GROUPS`, `GROUPINGS`, `GROUPMEMBERSONLY`, `MOD_ARCHETYPE` (`MOD_ARCHETYPE_OTHER=0, RESOURCE=1, ASSIGNMENT=2, SYSTEM=3`), `MOD_INTRO`, `MODEDIT_DEFAULT_COMPLETION`, `COMMENT`, `RATE`, `BACKUP_MOODLE2`, `PUBLISHES_QUESTIONS`, `CAN_DISPLAY`, `CAN_UNINSTALL`, `SHOW_DESCRIPTION`, `USES_QUESTIONS`, `MOD_PURPOSE` (`administration, assessment, collaboration, communication, content, interactivecontent, other, interface`), `QUICKCREATE`.

Se consultan con `plugin_supports('mod', $name, $feature)`. Devuelven `true`/`false`/`null` (desconocido) o un string (para `MOD_PURPOSE`).

### Matriz comparativa (leída de cada `xxx_supports()`)

Leyenda: Y = true, N = false (explícito), `.` = no declarado (null -> se comporta como false), propósito: CONT contenido, COLAB colaboración, COMM comunicación, EVAL evaluación, INT contenido interactivo, OTRO.

| Módulo | GRUPOS | AGRUP. | INTRO | VISTA=compl. | REGLAS compl. | NOTA | OUTCOMES | RATE | COMMENT | PLAGIO | ADV.GRADING | BACKUP/copia | Propósito | Arquetipo |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| assign | Y | Y | Y | Y | Y | Y (+penalty) | Y | . | Y | Y | Y | Y | EVAL | - |
| bigbluebuttonbn | Y | Y | Y | Y | Y | Y | N | . | . | . | . | Y | COMM | - |
| book | N | N | Y | Y | . | N | N | . | . | . | . | Y | CONT | RESOURCE |
| choice | Y | Y | Y | Y | Y | N | N | . | . | . | . | Y | COMM | - |
| data | Y | Y | Y | Y | Y | Y | Y | Y | Y | . | . | Y | COLAB | - |
| feedback | Y | Y | Y | Y | Y | N | N | . | . | . | . | Y | COMM | - |
| folder | N | N | Y | Y | . | N | N | . | . | . | . | Y | CONT | RESOURCE |
| forum | Y | Y | Y | Y | Y | Y | Y | Y | . | Y | Y | Y (no desinstalable) | COLAB | - |
| glossary | N | N | Y | Y | Y | Y | Y | Y | Y | . | . | Y | COLAB | - |
| h5pactivity | Y | Y | Y | Y | . (`MODEDIT_DEFAULT_COMPLETION` Y) | Y | Y | . | . | . | . | Y | INT | - |
| imscp | N | N | Y | Y | . | N | N | . | . | . | . | Y | INT | RESOURCE |
| label | N | N | Y | **N** (`NO_VIEW_LINK` Y) | . | N | N | . | . | . | . | Y | CONT | RESOURCE |
| lesson | Y | Y | Y | Y | Y | Y | Y | . | . | . | . | Y | INT | - |
| lti | N | N | Y | Y | . | Y | Y | . | . | . | . | Y | OTRO | - |
| page | N | N | Y | Y | . | N | N | . | . | . | . | Y | CONT | RESOURCE |
| qbank | . | . | . (`SHOW_DESCRIPTION` Y) | N | N | . | N | . | N | . | . | Y | CONT | - (`CAN_DISPLAY` N, `USES/PUBLISHES_QUESTIONS` Y) |
| quiz | Y | Y | Y | Y | Y | Y | Y | . | . | Y | . | Y | EVAL | - (`CONTROLS_GRADE_VISIBILITY` Y, `USES_QUESTIONS` Y) |
| resource | N | N | Y | Y | . | N | N | . | . | . | . | Y | CONT | RESOURCE |
| scorm | Y | Y | Y | Y | Y | Y | Y | . | . | . | . | Y | INT | - |
| subsection | N | N | N | N | N (`FEATURE_COMPLETION` N) | N | N | . | . | . | . | Y | CONT | RESOURCE (`QUICKCREATE` Y, no desinstalable) |
| url | N | N | Y | Y | . | N | N | . | . | . | . | Y | CONT | RESOURCE |
| wiki | Y | Y | Y | Y | . | N | N | N | Y | . | . | Y | COLAB | - |
| workshop | Y | Y | Y | Y | . | Y | . | . | . | Y | . | Y | EVAL | - |

Notas:
- "REGLAS compl." marcada con `Y` en `xxx_supports` **y** con clase `classes/completion/custom_completion.php` en: assign, bigbluebuttonbn, choice, data, feedback, forum, glossary, lesson, quiz, scorm. Las clases `custom_completion` de `folder`, `label`, `resource`, `url` existen pero devuelven lista vacía de reglas (solo vista).
- **Copiar/duplicar** una actividad = `duplicate_module()` (`course/lib.php` ~L3138): hace backup (`backup::TYPE_1ACTIVITY`) y restore en el mismo curso, y exige `FEATURE_BACKUP_MOODLE2`. No hay un "clone" propio por actividad: **la serialización de backup es el mecanismo de copia**.
- **Móvil:** el único `mobileapp/` + `db/mobile.php` presente en `mod/` del core 5.0 es `subsection`; el resto de actividades se exponen a la app móvil por web services (`db/services.php`, `classes/external.php`) y la app trae sus handlers fuera del core. Para la nueva plataforma: **API REST primero**.
- "Soporte de plagio" = hook al subsistema `plagiarism/`; "advanced grading" = rúbricas/guías (`grade/grading/`).

### Conteo (de los árboles reales)

| Módulo | Tablas | Capabilities (`access.php`) | Eventos (`classes/event`) | `dates.php` | `custom_completion` | Callbacks calendario |
|---|---|---|---|---|---|---|
| assign | 7 | 18 | 35 | sí | sí | sí (completos) |
| bigbluebuttonbn | 3 | 14 | 18 | no | sí | `provide_event_action`, `is_event_visible` |
| book | 2 | 4 | 6 | no | no | `provide_event_action` |
| choice | 3 | 6 | 8 | sí | sí | completos |
| data | 4 | 19 | 12 | sí | sí | completos |
| feedback | 8 | 12 | 4 | sí | sí | completos |
| folder | 1 | 4 | 4 | no | sí (vacía) | `provide_event_action` |
| forum | 10 | 36 | 24 | sí | sí | completos |
| glossary | 6 | 16 | 13 | no | sí | `provide_event_action` |
| h5pactivity | 3 | 4 | 4 | no | no | no |
| imscp | 1 | 3 | 2 | no | no | `provide_event_action` |
| label | 1 | 2 | 0 | no | sí (vacía) | `provide_event_action` |
| lesson | 8 | 7 | 23 | sí | sí | completos |
| lti | 9 | 8 | 3 | no | no | `provide_event_action` |
| page | 1 | 3 | 2 | no | no | `provide_event_action` |
| qbank | 1 | 2 | 1 | no | no | no |
| quiz | 9 | 18 | 47 | sí | sí | completos |
| resource | 2 | 3 | 2 | no | sí (vacía) | `provide_event_action` |
| scorm | 13 | 7 | 11 | sí | sí | completos |
| subsection | 1 | 1 | 2 | no | no | no |
| url | 1 | 3 | 2 | no | sí (vacía) | `provide_event_action` |
| wiki | 7 | 10 | 16 | no | no | `provide_event_action` |
| workshop | 5 + subplugins | 19 | 15 | sí | no | completos |

## 3. Finalización de actividad (completion)

### Modelo
- `course_modules.completion`: 0 = off (`COMPLETION_TRACKING_NONE`), 1 = manual (`COMPLETION_TRACKING_MANUAL`, el estudiante marca), 2 = automática (`COMPLETION_TRACKING_AUTOMATIC`) con reglas.
- Reglas **core**: `completionview` (vista requerida), `completionusegrade` (nota existente), `completionpassgrade` (nota aprobatoria), `completionexpected` (fecha esperada, genera evento de calendario).
- Reglas **custom** por módulo: columnas propias en la tabla de la actividad (`forum.completiondiscussions/replies/posts`, `choice.completionsubmit`, `lesson.completionendreached/timespent`, `scorm.completionstatusrequired/scorerequired/statusallscos`, `data|glossary.completionentries`, `feedback.completionsubmit`, `bigbluebuttonbn.completionattendance/engagement*`, `assign.completionsubmit`, `quiz.completionminattempts/passorattemptsexhausted`).
- Estado por usuario: `course_modules_completion(coursemoduleid, userid, completionstate, overrideby, timemodified)`; vistas en `course_modules_viewed`. Estados (`lib/completionlib.php` L73-100): `COMPLETION_INCOMPLETE=0`, `COMPLETE=1`, `COMPLETE_PASS=2`, `COMPLETE_FAIL=3`, `COMPLETE_FAIL_HIDDEN=4`, `COMPLETION_UNKNOWN=-1`. Agregación de criterios `COMPLETION_AND/OR`. A nivel curso: `course_completion_criteria`, `course_completion_crit_compl`, `course_completions`, `course_completion_aggr_methd`.
- Valores por defecto por tipo de actividad: `course_completion_defaults` (FEATURE `MODEDIT_DEFAULT_COMPLETION`).

### Contrato `core_completion\activity_custom_completion` (`completion/classes/activity_custom_completion.php`)
Clase abstracta con 4 métodos:
```php
abstract public function get_state(string $rule): int;              // COMPLETION_COMPLETE | INCOMPLETE para una regla
abstract public static function get_defined_custom_rules(): array;  // ['completiondiscussions', ...]
abstract public function get_custom_rule_descriptions(): array;     // textos para UI
abstract public function get_sort_order(): array;                   // orden de despliegue ('completionview', ... 'completionusegrade')
```
El resultado (clase en `mod_<x>\completion\custom_completion`) se localiza con `activity_custom_completion::get_cm_completion_class($modname)`. `completion_info::get_core_completion_state()` (L1147) y `update_state($cm, $possible, $userid)` (L574) evalúan reglas y escriben en `course_modules_completion`.

Cuándo se recalcula: (a) al **ver** la actividad: `completion_info::set_module_viewed()` (L790); (b) al cambiar la **nota** (`inform_grade_changed` por gradebook); (c) por **acciones** del módulo (e.g. `forum` llama `completion->update_state` al borrar debates/posts, `mod/forum/lib.php` L3177 y L3267; BBB encola `completion_update_state`); (d) por tareas (BBB, expiración).

Ejemplo (forum): `custom_completion::get_state('completionreplies')` ejecuta `COUNT(*)` sobre `forum_posts` JOIN `forum_discussions` con `parent <> 0` y compara con `forum.completionreplies` (`mod/forum/classes/completion/custom_completion.php`). **No hay contador materializado**; se recalcula en SQL.

Acoplamientos: completion alimenta **restricciones de acceso** (`availability/condition/completion`), el informe de progreso y las insignias.

## 4. Calendario y fechas de actividad

### Tabla `event` (core, `lib/db/install.xml`)
`id, name, description, format, categoryid, courseid, groupid, userid, repeatid, component, modulename, instance, type, eventtype, timestart, timeduration, timesort, visible, uuid, sequence, timemodified, subscriptionid, priority, location`. Tipos: `type` = `CALENDAR_EVENT_TYPE_STANDARD (0)` / `ACTION (1)`; `eventtype` = `open|close|due|expectcompletionon|opensubmission|...` o `user|course|group|site`; `modulename+instance` apuntan a la actividad; `timesort` ordena; el índice `groupid-courseid-categoryid-visible-userid` sirve al calendario.

### Callbacks de módulo (convención de nombres en `mod/xxx/lib.php`)
| Callback | Uso | Ejemplo real |
|---|---|---|
| `mod_xxx_core_calendar_provide_event_action(calendar_event, action_factory, userid)` | Devuelve la **acción** del evento ("Responder a la consulta", "Abrir"), o `null` si ya no aplica (ya completado, cerrado, sin permiso). Usado por el bloque "Línea de tiempo" | `mod_choice_core_calendar_provide_event_action` (L1098): oculta si el cm no es `uservisible`, si `completionstate != INCOMPLETE`, si `timeclose` pasó o si ya hay respuesta; `actionable` = `timeopen <= now` |
| `mod_xxx_core_calendar_get_valid_event_timestart_range(event, instance)` | Rango válido al arrastrar el evento (min/max con mensaje) | forum: `duedate <= cutoffdate` |
| `mod_xxx_core_calendar_event_timestart_updated(event, instance)` | Persistir en la instancia el nuevo `timestart` (arrastrar en calendario edita `timeopen/timeclose/duedate`) | forum, choice, lesson, scorm, quiz, assign, data, feedback, workshop |
| `mod_xxx_core_calendar_get_event_action_string(eventtype)` | Etiqueta del botón según `eventtype` | choice, forum, feedback... |
| `mod_xxx_core_calendar_event_action_shows_item_count(event, itemcount)` | Mostrar "(3)" cuando hay varias acciones | `mod_forum_core_calendar_event_action_shows_item_count` (`itemcount > 1`) |
| `mod_xxx_core_calendar_is_event_visible(event)` | Visibilidad condicional | assign, bigbluebuttonbn |

Los eventos de calendario **se sincronizan en `add_instance`/`update_instance`** (p. ej. `choice_set_events($choice)` L125/L178; `\core_completion\api::update_completion_date_event(...)` para `completionexpected`, `completion/classes/api.php` L52).

### `core\activity_dates` (`lib/classes/activity_dates.php`)
Clase abstracta; `get_dates_for_module(cm_info, userid)` instancia `mod_<x>\dates` y llama `get_dates()` que devuelve `[['dataid'=>'duedate','label'=>'Vence:','timestamp'=>int], ...]`. Existe en: assign, choice, data, feedback, forum, lesson, quiz, scorm, workshop. Alimenta la franja **"Fechas importantes"** en la cabecera de la actividad y el panel "Resumen de actividad". Ejemplo `mod_forum\dates` expone solo `duedate` con etiqueta `activitydate:due`.

> [!tip] Patrón
> Cada actividad con fechas debe: (1) guardar sus columnas de fecha, (2) sincronizar filas `event` al guardar, (3) responder "¿qué acción procede para este usuario ahora?" (`provide_event_action`), (4) permitir mover la fecha desde el calendario (`timestart_updated`), (5) exponer fechas legibles (`dates`).

## 5. Eventos de dominio (`classes/event/*.php`)

Todos extienden `core\event\base` (`lib/classes/event/base.php`) con: `objecttable`, `crud` (`c/r/u/d`), `edulevel` (`LEVEL_TEACHING`, `LEVEL_PARTICIPATING` = 2, `LEVEL_OTHER`), `contextid`, `courseid`, `userid`, `relateduserid`, `other` (json). Se disparan con `$event->trigger()` y se despachan a: log (`logstore_standard_log`), observers (`db/events.php`), analytics, completion. Eventos mínimos de cualquier actividad: `course_module_viewed` y `course_module_instance_list_viewed` (todos los módulos, incluso `subsection`, `qbank`, lo tienen). Volumen: forum 24, quiz 47, assign 35, lesson 23, label 0.

Observers destacados: `mod_forum_observer::{user_enrolment_deleted, role_assigned, course_module_created, course_created, course_updated}`; `lesson/classes/group_observers.php` (limpieza overrides al borrar grupos).

## 6. Capabilities

Formato (`db/access.php`):
```php
'mod/choice:addinstance' => [
    'riskbitmask' => RISK_XSS,            // riesgos que implica
    'captype' => 'write',                 // read | write
    'contextlevel' => CONTEXT_COURSE,     // addinstance a nivel curso; el resto CONTEXT_MODULE
    'archetypes' => ['editingteacher' => CAP_ALLOW, 'manager' => CAP_ALLOW],
    'clonepermissionsfrom' => 'moodle/course:manageactivities',
],
```
Convenciones: siempre hay `mod/xxx:addinstance` (nivel **curso**) y `mod/xxx:view` (nivel **módulo**); capacidades de "escribir" (`startdiscussion`, `submit`, `choose`...), de "gestionar" (`manage`, `edit`) y de "ver informes" (`viewreports`, `viewresponses`). Resolución: `has_capability($cap, $context, $userid)` recorre contexto módulo -> curso -> categoría -> sitio con **overrides** por rol y asignaciones locales; `require_capability()` lanza excepción. Arquetipos por defecto: `guest, user, student, teacher (non-editing), editingteacher, manager, coursecreator`. Conteo por actividad en la tabla de la sección 2.

## 7. Callbacks adicionales de ciclo de vida

`xxx_get_coursemodule_info()` (rellena `cm_info` cacheable: nombre, icono, `customdata` con fechas/reglas; evita consultar la actividad al pintar el curso; ver `choice_get_coursemodule_info` L1268), `xxx_cm_info_dynamic()`/`xxx_cm_info_view()` (modificar presentación por usuario: label, folder, lesson, quiz, wiki, subsection), `xxx_reset_userdata()` + `xxx_reset_course_form_definition()` (reiniciar curso: borrar respuestas), `xxx_get_extra_capabilities()`, `xxx_get_view_actions()/xxx_get_post_actions()` (clasificación de eventos para reportes), `xxx_dndupload_register/handle()` (drag-and-drop: folder, h5pactivity, label, page, resource, scorm, url), `xxx_grade_item_update()/xxx_update_grades()` (puente al gradebook), `xxx_pluginfile()` (servir ficheros), `xxx_check_updates_since()` (la app móvil detecta cambios).

## Lecciones para la nueva plataforma

- Capturar `supports` como **datos de manifiesto** (JSON/Java record), no como una función de 25 `case`: `capabilities: {groups:true, grading:true, completion:{views:true, rules:[...]}, comments:true, ratings:true, backup:true}`. Evita el "null = false" ambiguo de Moodle (usar enum `TRUE/FALSE/UNSPECIFIED` solo si hace falta).
- Reemplazar el puntero polimórfico débil `course_modules.module + instance` por `activity(id, course_id, section_id, type, config jsonb)` y tablas hijas con `activity_id` FK real, o por tabla única + `jsonb`; conservar `completion_mode`, `completion_expected`, `availability jsonb`, `visible`, `group_mode` como columnas de primer nivel.
- Implementar `CompletionRule` como SPI (`Strategy`): `String id()`, `CompletionState evaluate(User, Activity)`, `ruleDescription()`, y resolverlo por registro; calcular por **eventos de dominio** y guardar el estado materializado en `activity_completion(activity_id, user_id, state, source, updated_at)` (Moodle recalcula con COUNT y lo pasa a cache).
- Calendario: tabla `calendar_event(source_type, source_id, event_type, start_at, duration, action_url)` poblada por un `CalendarSyncListener` que escucha `ActivityCreated/Updated`; las "acciones pendientes" de un usuario se calculan con una `ActionProvider` por tipo (equivalente a `provide_event_action`) y se sirven en una vista "Línea de tiempo" en Next.js.
- Interfaz `ActivityDates` -> campo opcional `dates()` del plugin que devuelve `[{key,label,instant}]` para la cabecera del curso.
- Eventos: modelar `DomainEvent` con `type`, `aggregate_id`, `actor_id`, `context` y publicarlos con `ApplicationEventPublisher` + outbox transaccional en PostgreSQL; el log de auditoría, completion, analytics y notificaciones son suscriptores independientes.
- Copia de actividad = **exportar/importar su JSON** (backup unitario). Diseñar desde el inicio cada actividad con `export()/import()` (equivale a `backup/moodle2`), de forma que "duplicar", "importar desde otro curso" y "plantillas de curso" salgan gratis.
- Autorización: `capability` como `(permission_key, scope)`; evaluar con `PermissionEvaluator` (Spring Security) en tres niveles curso/actividad/grupo y roles con overrides; no replicar los 36 permisos del foro: agruparlos en 8-10 permisos coarse-grained al inicio.

## Rutas clave en el código

- `lib/moodlelib.php` (`FEATURE_*` L410-509, `plugin_supports`, `component_callback` L7460), `lib/modinfolib.php` (`cm_info`, `get_fast_modinfo`)
- `lib/db/install.xml` (`course_modules`, `course_modules_completion`, `course_modules_viewed`, `course_sections`, `event`, `course_completion_*`)
- `lib/completionlib.php` (`completion_info`, constantes `COMPLETION_*`), `completion/classes/activity_custom_completion.php`, `completion/classes/api.php`
- `lib/classes/activity_dates.php`, `calendar/lib.php`, `calendar/classes/action_factory.php`
- `lib/classes/event/base.php`
- `course/lib.php` (`duplicate_module`)
- `mod/*/lib.php` (`xxx_supports`, `mod_xxx_core_calendar_*`), `mod/*/classes/{dates.php,completion/custom_completion.php,event/}`, `mod/*/db/access.php`
- `availability/condition/{completion,date,grade,group,grouping,profile}/` (restricciones de acceso)
