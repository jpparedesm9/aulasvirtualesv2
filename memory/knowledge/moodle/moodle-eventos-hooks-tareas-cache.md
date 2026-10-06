---
tipo: conocimiento
estado: vigente
fecha: 2026-10-06
tags: [moodle, moodle5, eventos, hooks, tareas, cache, sesiones, locks]
---

# Moodle 5.0 — Events, Hooks, Task/Cron, Cache (MUC), Lock y Sesiones

Infraestructura transversal que permite desacoplar plugins. Contexto: [[moodle-arquitectura-core]], [[moodle-bootstrap-routing-di]]. Ver también [[moodle-datos-dml-xmldb-upgrade]].

## 1. Tres mecanismos de extensión (no confundir)

| Mecanismo | Para qué | Semántica | Declaración | Clases |
|---|---|---|---|---|
| **Events API** | *Notificar hechos ya ocurridos* (log + observadores) | Síncrona, buffered, no puede abortar | `db/events.php` → `$observers` | `core\event\base`, `core\event\manager` |
| **Hooks API (PSR-14)** | *Puntos de extensión con datos mutables* ("antes de renderizar el pie", "tras configurar") | Síncrona, ordenada por prioridad, puede ser *stoppable*; el hook es un objeto que los listeners modifican | `db/hooks.php` → `$callbacks` | `core\hook\manager` (implementa `EventDispatcherInterface` + `ListenerProviderInterface`) |
| **Callbacks legacy en `lib.php`** | Funciones `{plugin}_{callback}` | Descubrimiento por nombre | `lib.php` | `get_plugins_with_function()`, `component_callback()` |

Regla: Events = "ha pasado X" (para auditoría y reacciones desacopladas); Hooks = "estoy a punto de hacer X, ¿alguien quiere intervenir?".

## 2. Events API

### Anatomía (`lib/classes/event/base.php`)
Cada evento es una clase final-ish `\{componente}\event\{nombre}` que extiende `\core\event\base` e implementa `init()`:

```php
// mod/forum/classes/event/discussion_created.php
class discussion_created extends \core\event\base {
    protected function init() {
        $this->data['crud'] = 'c';                          // c|r|u|d
        $this->data['edulevel'] = self::LEVEL_PARTICIPATING; // LEVEL_TEACHING=1, LEVEL_PARTICIPATING=2, LEVEL_OTHER=0
        $this->data['objecttable'] = 'forum_discussions';
    }
    public static function get_name() { return get_string('eventdiscussioncreated','mod_forum'); }
    public function get_description() { return "The user with id '$this->userid' has created the discussion ..."; }
}
// uso
$event = \mod_forum\event\discussion_created::create(['context'=>$ctx,'objectid'=>$id,'other'=>[...]]);
$event->trigger();
```
Propiedades persistidas: `eventname, component, action, target, objecttable, objectid, crud, edulevel, contextid, contextlevel, contextinstanceid, userid, courseid, relateduserid, anonymous, other(JSON), timecreated`. 628 clases de evento en el repo (260 en `lib/classes/event`).

### Despacho (`lib/classes/event/manager.php`)
1. `trigger()` → `manager::dispatch()`; ignora durante instalación inicial.
2. Se encola en `$buffer`; bucle `process_buffers()` evita recursión.
3. Los observers se leen de todos los `db/events.php` (`init_all_observers`, cacheados) y se ordenan por `priority` (mayor primero). Cada uno: `eventname` (admite `'\core\event\base'` para escuchar todo), `callback` (`'clase::metodo'` o callable), `includefile`, `priority`, **`internal`** (default `true`).
4. **Observers `internal=true`** se ejecutan inmediatamente, dentro de la transacción en curso. **`internal=false`** (externos) se **difieren hasta el commit** de la transacción DB (`database_transaction_commited()` desde la capa DML) y se descartan si hay rollback (`database_transaction_rolledback()`), "do not notify external observers while in DB transaction". Es un *transactional outbox* en memoria.
5. Los errores de observers durante instalación/upgrade se ignoran; si no, se avisa a desarrolladores.

### Log stores
Los eventos alimentan el **log** (`admin/tool/log`, subplugin `logstore` con `standard`/`database`): `logstore_standard_log` (tabla enorme de auditoría; escritura con `buffered_writer` en lote). Reports (`report_log`, `report_loglive`, `report_participation`) y analytics leen de ahí.

### Eventos legacy
Tablas `events_handlers`, `events_queue`, `events_queue_handlers` siguen en `install.xml` (API "Events 1" eliminada pero esquema remanente).

## 3. Hooks API

### Clase de hook
Objeto POPO (a menudo `final`) que expone datos y opcionalmente usa `core\hook\stoppable_trait` (PSR-14 `StoppableEventInterface`):

```php
// course/classes/hook/before_course_viewed.php
final class before_course_viewed implements described_hook {
    public $course;
    public function __construct(stdClass $course) { $this->course = $course; }
    public static function get_hook_description(): string { return 'Hook dispatched just before viewing a course in course/view.php.'; }
    public static function get_hook_tags(): array { return ['course','view','routing','navigation']; }
}
```
En 5.0 la metadata se declara con **atributos PHP 8**: `#[\core\attribute\tags('output')]`, `#[\core\attribute\label('...')]`, `#[\core\attribute\hook\replaces_callbacks('before_footer')]` (puente con callbacks legacy de `lib.php`; ver `core\hook\after_config::process_legacy_callbacks`).

### Registro y despacho
`db/hooks.php` (19 ficheros):

```php
$callbacks = [
  ['hook' => \core\hook\output\before_standard_footer_html_generation::class,
   'callback' => \core_userfeedback::class . '::before_standard_footer_html_generation'],
  ['hook' => \core_course\hook\before_course_viewed::class,
   'callback' => [\core_courseformat\hook_listener::class, 'before_course_viewed'], 'priority' => 999],
];
```
`core\hook\manager::get_instance()` (singleton, `final`): lee todos los `hooks.php` → `allcallbacks` ordenados por `priority` (defecto 100, **mayor primero**), soporta `disabled`, redirección de callbacks deprecados (`deprecated_callback_replacement`) y **overrides por admin** (`$CFG->hooks_callback_overrides`, página `admin/hooks.php`). En 5.0 la caché del manager usa **localcache** en vez de MUC. `dispatch($hook)` es PSR-14 estándar; los listeners reciben el objeto hook.

### Catálogo de hooks del core (63 clases, selección)
`core\hook\after_config`, `di_configuration`; `core\hook\output\{before_http_headers, after_http_headers, before_standard_head_html_generation, before_standard_top_of_body_html_generation, before_standard_footer_html_generation, after_standard_main_region_html_generation, before_footer_html_generation, before_html_attributes, extend_url}`; `core\hook\navigation\{primary_extend, secondary_extend}`; `core\hook\access\{after_role_assigned, after_role_switched, after_role_unassigned}`; `core\hook\task\after_failed_task_max_delay`; `core_course\hook\{before_course_viewed, after_course_content_updated}`; `core_enrol\hook\{before_user_enrolment_removed, after_user_enrolled}` (con `roleid` desde 5.0); `core_files\hook\before_file_created`; `core_completion\hook\after_cm_completion_updated`; `core_ai\hook\after_ai_action_settings_form_hook`; varios del restore (`core_backup\hook\*`).

> [!tip] Hooks de salida como "inyección de UI"
> Los hooks `output\*` son cómo un plugin mete HTML en cualquier página sin tocar el tema: p.ej. `core_message\hook_callbacks::add_messaging_widget` añade el widget de mensajería al final de la región principal (`lib/db/hooks.php`).

## 4. Task API: tareas programadas y ad-hoc

### Tablas
`task_scheduled` (definiciones con cron-spec y estado `lastruntime/nextruntime/faildelay/disabled/customised`), `task_adhoc` (cola con `component`, `classname`, `customdata`, `userid`, `nextruntime`, `faildelay`, `attemptsavailable`, `timestarted`, `firststartingtime`, `hostname`, `pid`), `task_log` (histórico con salida y rendimiento).

### Scheduled tasks (`core\task\scheduled_task`)
Declaradas en `db/tasks.php` (43 ficheros; `lib/db/tasks.php` define ~50 del core):

```php
$tasks = [[
  'classname' => 'mod_forum\task\cron_task',
  'blocking' => 0, 'minute' => '*', 'hour' => '*', 'day' => '*', 'month' => '*', 'dayofweek' => '*'
]];
```
Soporta `R` = hora/minuto aleatorio (balanceo de carga entre sitios), `*/5`, listas. El admin puede personalizar (`customised`) o deshabilitar (`admin/tool/task`). Fail-delay exponencial (`task\manager::scheduled_task_failed`).
Clase: `execute()` + `get_name()`. 67 clases en `lib/classes/task/` (backup, cache cleanup, completion, grade cron, search index, session cleanup, delete unconfirmed users, etc.).

### Ad-hoc tasks (`core\task\adhoc_task`)
Cola de trabajos asíncronos con datos: `$task = new \mod_x\task\foo(); $task->set_custom_data([...]); $task->set_userid($USER->id); \core\task\manager::queue_adhoc_task($task, $checkforexisting=true);` Características reales (`lib/classes/task/manager.php`):
- Reintentos: `attemptsavailable` (default 12), `retry_until_success()`.
- **Concurrencia**: `get_concurrency_limit()` por clase de tarea + `task_adhoc_concurrency_limit` global; "QoS" reparte slots entre tipos de tarea (`get_next_adhoc_task`, `ensure_adhoc_task_qos`, modos `ADHOC_TASK_QUEUE_MODE_DISTRIBUTING|FILLING`); bloqueos con la Lock API (`get_concurrent_task_lock`).
- Retención de fallidas: `ADHOC_TASK_FAILED_RETENTION = 4 * WEEKSECS`; hook `after_failed_task_max_delay`.
- Usos clave: backup/restore asíncrono (`asynchronous_backup_task`, `asynchronous_restore_task`, `asynchronous_copy_task`), borrado de cursos, insignias, notificaciones masivas.

### Cron (`lib/classes/cron.php`, `admin/cli/cron.php`)
`\core\cron::run_main_process($keepalive)`: aborta si `CLI_MAINTENANCE` o `moodle_needs_upgrading()`; simula usuario admin (`setup_user`); registra `lastcronstart`/intervalo en `tool_task`; `run_scheduled_tasks()` (itera `get_next_scheduled_task`) y `run_adhoc_tasks()` (polling mientras `keepalive` 3 min por defecto, máx 15). Se ejecuta **cada minuto** desde crontab; se puede lanzar N procesos en paralelo (los locks evitan duplicados). Otras CLI: `admin/cli/adhoc_task.php`, `scheduled_task.php`. Cada tarea corre con su `prepare_core_renderer`/`reset_user_cache`; errores se capturan, se loguean en `task_log`.

## 5. Cache API (MUC — Moodle Universal Cache)

Directorio `cache/` (17 k LOC) + plugins `cachestore` (`apcu`, `file`, `redis`, `session`, `static`) y `cachelock` (`file`). En este checkout no hay stores memcached/mongodb empaquetados (solo los 5 indicados).

### Conceptos
| Concepto | Detalle |
|---|---|
| **Definición** | Declarada en `db/caches.php` (22 ficheros, 102 definiciones; `lib/db/caches.php` 65): `'nombre' => ['mode'=>..., 'simplekeys'=>true, 'simpledata'=>true, 'staticacceleration'=>true, 'staticaccelerationsize'=>30, 'ttl'=>..., 'maxsize'=>..., 'requireidentifiers'=>['dbfamily'], 'invalidationevents'=>['changesinforumdiscussions'], 'canuselocalstore'=>true, 'datasource'=>..., 'requiredataguarantee'=>..., 'requiresearchable'=>..., 'sharingoptions'=>...]` |
| **Modos** (`cache_store::MODE_*`, `cache/classes/store.php`) | `MODE_APPLICATION = 1` (compartido por todos los usuarios/nodos según store), `MODE_SESSION = 2` (por sesión/usuario), `MODE_REQUEST = 4` (solo la petición actual, en memoria) |
| **Stores** | Instancias configuradas en admin (`admin/tool/...`/`cache/admin.php`) y *mapeadas por modo* a definiciones; por defecto: application→`file` (en `dataroot/cache`), session→`session` (guardado en `$SESSION`), request→`static` |
| **Capacidades store** | `SUPPORTS_MULTIPLE_IDENTIFIERS`, `SUPPORTS_DATA_GUARANTEE`, `SUPPORTS_NATIVE_TTL`, `IS_SEARCHABLE` |
| **Static acceleration** | copia en memoria del proceso PHP para evitar viajes al store |
| **Invalidación** | por clave, por TTL, por **eventos** (`cache_helper::purge_by_event('changesincourse')`) vía caché `eventinvalidation` y por *purge* global (`purge_caches.php`) |
| **Locks** | `loader_with_locking_interface`/`cachelock_file` para evitar stampede en definiciones con `requirelockingread/write` |
| **Data sources** | `data_source_interface`: `load_for_cache($key)` construye el valor cuando hay miss |

Uso:
```php
$cache = \cache::make('core', 'string');   // application
$cache->get($key); $cache->set($key, $val); $cache->delete($key);
$cache = \cache::make('mod_forum', 'forum_count_discussions'); // MODE_REQUEST
```

Cachés críticas del core (`lib/db/caches.php`): `string` (lang strings), `langmenu`, `databasemeta` (metadatos de tablas por `dbfamily`), `eventinvalidation`, `coursemodinfo` (info de módulos de curso, la más pesada), `capabilities`, `roledefs`, `routes`, `config`, `plugin_functions`, `coursecat*`, `courseeditorstate`, `userselections`, `grade_categories`, `htmlpurifier`, `observers`, `questiondata`, `ai_policy`, `ai_ratelimit`, etc.

> [!warning] Coherencia en clúster
> `file` store local por nodo = inconsistencias. En multi-nodo: Redis para application/session y `localcachedir` por nodo para cachés inmutables (`canuselocalstore`). `bootstrap.php` en localcache evita consultas de config por petición. El caché de componentes (`core_component.php`) y DI compilado también viven en localcache.

## 6. Lock API (`lib/classes/lock/`)

Interfaz `lock_factory`: `get_lock($resource, $timeout, $maxlifetime = 86400)`, `release_lock(lock $lock)`, `supports_timeout()`, `supports_auto_release()`, `is_available()`. Implementaciones: `db_record_lock_factory` (filas en tabla `lock_db`), `mysql_lock_factory` (`GET_LOCK`), **`postgres_lock_factory`** (advisory locks `pg_try_advisory_lock`), `file_lock_factory` (flock en `$CFG->dataroot/lock`), `installation_lock_factory`, más `timing_wrapper`. `lock_config::get_lock_factory_class()` elige: instalación → installation; `$CFG->lock_factory` explícito; si `auto`, la factory específica del `dbtype`. Uso: `$lockfactory = \core\lock\lock_config::get_lock_factory('mod_x'); if ($lock = $lockfactory->get_lock('recurso', 10)) { ...; $lock->release(); }`. Usado por cron (ejecución única de scheduled tasks, concurrencia adhoc), cache, upgrades, restore, creación de contextos.

## 7. Sesiones

- `core\session\manager` (API pública): `start()`, `init_empty_session()`, `kill_session()`, `terminate_current()`, `login_user()`, `set_user()`, `write_close()`, `get_handler_class()`.
- **Handlers** (`lib/classes/session/`): `database` (tabla `sessions`: `sid, userid, sessdata(text), timecreated, timemodified, firstip, lastip, state`; el comentario de `install.xml` la califica de "now recommended"), `file` (`$CFG->session_file_save_path`), `memcached`, `redis` (`session_redis_host/port/prefix/acquire_lock_timeout/lock_expire`).
- **Bloqueo de sesión**: PHP serializa peticiones de la misma sesión. Moodle ofrece **sesiones read-only** (`READ_ONLY_SESSION` + `$CFG->enable_read_only_sessions`) para `lib/ajax/service.php` y pluginfile, liberando el lock tras `start()`; requiere que cachés `session`-mode estén mapeadas fuera del store de sesión.
- Objetos: `$_SESSION['USER']` y `$_SESSION['SESSION']` → globales `$USER`/`$SESSION`. `sesskey` por usuario para CSRF. Timeout `$CFG->sessiontimeout` (8 h por defecto) con aviso 20 min antes; `session_cleanup_task` purga.
- Sin sesiones: `NO_MOODLE_COOKIES` en CLI, WS (`WS_SERVER`) y rutas `#[route(cookies:false)]` → auth por token.

## Lecciones para la nueva plataforma

- **Dos canales de eventos, bien separados**: eventos de dominio (hechos inmutables, auditables → `ApplicationEventPublisher` + `@TransactionalEventListener(phase = AFTER_COMMIT)` equivale al observer `internal=false`; `BEFORE_COMMIT`/`@EventListener` síncrono equivale a `internal=true`) y *hooks* de extensión (interfaces SPI/`ObjectProvider<List<Extension>>` ordenadas por `@Order`). No mezclar "notifico un hecho" con "pido permiso/modifico".
- **Patrón outbox real**: Moodle difiere observers externos al commit y los descarta en rollback pero solo en memoria; en Spring/PostgreSQL implementar *transactional outbox* (tabla `outbox_event` escrita en la misma transacción + relay con `SKIP LOCKED`/Debezium) para fiabilidad; reutilizar el mismo registro como `audit_log` (≈ `logstore_standard_log`, particionado por fecha en PostgreSQL).
- **Task API → cola de trabajos**: `task_scheduled` + `task_adhoc` ≈ Quartz/ShedLock + tabla `adhoc_task` con `SELECT ... FOR UPDATE SKIP LOCKED` (o JobRunr/db-scheduler). Replicar: reintentos con backoff, `attempts`, límites de concurrencia por tipo, `customdata` JSON (JSONB), userid propietario, log de ejecución (`task_log`). Evitar un cron de 1 min que sondea: usar `LISTEN/NOTIFY` o workers.
- **Cache con definiciones declarativas y tres alcances**: mapear MUC a Spring Cache + Caffeine (request/L1) + Redis (application/L2) y sesión en Redis (Spring Session); conservar **invalidación por evento de dominio** (`invalidationevents`) y claves con identificadores (`dbfamily`, `siteid`, `version`) para no mezclar entornos.
- **Evitar la cache más cara de Moodle (`coursemodinfo`)** como patrón: materializa estructura del curso en blob; en la nueva plataforma modelar curso/secciones/actividades con consultas indexadas y cache puntual por `courseId:version`.
- **Locks distribuidos**: `pg_advisory_xact_lock` (ya lo hace `postgres_lock_factory`) o ShedLock para tareas únicas; mantener el contrato `get_lock(resource, timeout, maxlifetime)` con auto-release.
- **Sesiones sin estado servidor**: Moodle sufre bloqueos de sesión (de ahí las "read-only sessions") y `$_SESSION` con objetos grandes. En Next.js+Spring: JWT/cookie de sesión opaca almacenada en Redis, sin bloqueo, y `sesskey` reemplazado por CSRF-token estándar/SameSite.
- **Hooks de UI** (`before_standard_footer_html_generation`, `primary_extend`): en Next.js equivalen a *slots* de componentes registrados por módulos (feature flags + registry), no a inyección de HTML desde backend.

## Rutas clave en el código

- `lib/classes/event/base.php`, `lib/classes/event/manager.php`, `lib/classes/event/*.php` (260 eventos core)
- `mod/forum/db/events.php`, `mod/forum/classes/event/discussion_created.php`
- `admin/tool/log/`, `admin/tool/log/store/{standard,database}`, `admin/tool/log/classes/helper/buffered_writer.php`
- `lib/classes/hook/` (`manager.php`, `after_config.php`, `output/`, `access/`, `navigation/`, `task/`), `lib/db/hooks.php`, `lib/classes/attribute/`
- `lib/classes/task/manager.php`, `scheduled_task.php`, `adhoc_task.php`, `lib/classes/cron.php`, `lib/db/tasks.php`, `admin/cli/cron.php`
- `cache/classes/` (`definition.php`, `store.php`, `application_cache.php`, `session_cache.php`, `request_cache.php`, `factory.php`, `config.php`), `cache/stores/`, `cache/locks/file/`, `lib/db/caches.php`
- `lib/classes/lock/` (`lock_config.php`, `postgres_lock_factory.php`, `db_record_lock_factory.php`), `config-dist.php` (sección `lock_factory`)
- `lib/classes/session/` (`manager.php`, `database.php`, `redis.php`, `file.php`, `memcached.php`), `lib/sessionlib.php`
