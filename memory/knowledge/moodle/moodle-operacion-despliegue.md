---
tipo: conocimiento
estado: vigente
fecha: 2026-10-06
tags: [moodle, moodle5, operacion, despliegue, rendimiento, cron, cache]
---

# Moodle 5.0 - Operacion, despliegue y rendimiento

Parte de [[moodle-00-mapa]]. Ver tambien [[moodle-datos-dml-xmldb-upgrade]], [[moodle-eventos-hooks-tareas-cache]], [[moodle-rendimiento-cache-modinfo-reuso]], [[moodle-backup-restore-copia-cursos]], [[moodle-modelo-datos-catalogo]] (tablas `task_*`, `config*`, `sessions`, `logstore_standard_log`), [[moodle-arquitectura-core]] y [[moodle-seguridad-privacidad]].

> [!info] Version estudiada
> `version.php`: `$release = '5.0.11 (Build: 20261005)'`, `$version = 2025041411.00`, `$branch = '500'`, `MATURITY_STABLE`. **No existe `public/`**: en 5.0 el docroot sigue siendo la raiz del repo (`index.php`, `lib/`, `admin/` en la raiz). La separacion `public/` llega en 5.1 (`admin/environment.xml` ya contiene bloques `<MOODLE version="5.1" requires="4.2.3">`, `5.2`, `5.3` en la misma rama de codigo porque el fichero se comparte entre versiones). Moodle 5.0 solo se puede actualizar desde >= 4.2.3 (`<MOODLE version="5.0" requires="4.2.3">`).

## 1. Requisitos (admin/environment.xml, bloque 5.0 + composer.json)

| Elemento | Requisito 5.0 |
|---|---|
| PHP | **>= 8.2.0** (`composer.json`: `"php": ">=8.2.0"`) |
| Extensiones obligatorias | `iconv, mbstring, curl, openssl, ctype, zip, zlib, gd, simplexml, spl, pcre, dom, xml, xmlreader, intl, json, hash, fileinfo, sodium`; opcionales: `tokenizer, soap, exif`; drivers: `mysqli`, `pgsql`, `sqlsrv` |
| BD soportadas | **PostgreSQL >= 14**, **MariaDB >= 10.11**, **MySQL >= 8.4**, **Aurora MySQL 8.0**, **SQL Server >= 14.0** (2017). Oracle ya NO esta soportado (aparecia en versiones antiguas del XML). Drivers en `lib/dml/`: `pgsql_native_`, `mariadb_native_`, `mysqli_native_`, `auroramysql_native_`, `sqlsrv_native_moodle_database.php`. `$CFG->dblibrary` solo `'native'`. |
| Unicode | obligatorio (`UNICODE level="required"`); MySQL `utf8mb4_unicode_ci` |
| Servidor web | Apache/Nginx + PHP-FPM; soporte `X-Sendfile`/`X-Accel-Redirect` (`$CFG->xsendfile`) para servir ficheros sin pasar por PHP |
| Memoria | `memory_limit` >= 128M recomendado; `$CFG->extramemorylimit = '1024M'` para tareas intensivas (backup, restore) |

## 2. Anatomia del despliegue

```
 Navegador / Moodle App
        |
   Balanceador (TLS)  --> $CFG->reverseproxy / sslproxy
        |
  Nodos web (Nginx+PHP-FPM, stateless salvo moodledata compartido)
        |-- $CFG->dataroot  (moodledata, FS compartido NFS/EFS)     <- ficheros de usuario, filedir/, sessions/, cache/, temp/, lang/, localcache/
        |-- $CFG->tempdir, cachedir, backuptempdir (COMPARTIDOS entre nodos)
        |-- $CFG->localcachedir (por nodo)
        |-- Redis (sesiones + MUC) / memcached (sesiones)
        |-- BD primaria (+ replicas de solo lectura)
  Nodos cron (admin/cli/cron.php cada minuto, N procesos concurrentes)
```

### 2.1 `config.php` (generado desde `config-dist.php`)

| Ajuste | Funcion |
|---|---|
| `$CFG->dbtype` (`'pgsql'`, `'mariadb'`, `'mysqli'`, `'auroramysql'`, `'sqlsrv'`), `dbhost`, `dbname`, `dbuser`, `dbpass`, `prefix` (`mdl_`) | conexion |
| `$CFG->dboptions` | `dbpersist`, `dbsocket`, `dbport`, `dbhandlesoptions` (pgbouncer), `dbcollation`, `dbschema` (PG), `ssl` (`prefer/disable/require/verify-full`), `fetchbuffersize` (PG, pgbouncer en modo transaction requiere `0`), `clientcompress`, `connecttimeout`, `logall/logslow/logerror` (escriben en `log_queries`), `bulkinsertsize`, **`readonly`** (replicas: `instance`, `latency`, `exclude_tables`; implementado en `lib/dml/moodle_read_replica_trait.php`; soportado en pgsql y mysqli) |
| `$CFG->wwwroot`, `$CFG->dataroot`, `$CFG->admin` | URL y rutas |
| `$CFG->reverseproxy = true` / `$CFG->sslproxy = true` | detras de proxy: URL externa y TLS terminado antes (`lib/setuplib.php` L669, L745) |
| `$CFG->cookiesecure` (por defecto 1 en admin UI), `$CFG->cookiehttponly` (por defecto 1, `lib/classes/session/manager.php` L322), `$CFG->allowframembedding` | cookies/embebido |
| `$CFG->session_handler_class` | `'\core\session\file'` (por defecto), `'\core\session\database'`, `'\core\session\redis'`, `'\core\session\memcached'`. Sin configurar: **fichero** en `dataroot/sessions` salvo `$CFG->dbsessions` (`manager::get_handler_class()` L243-253). |
| `session_redis_*` | `host` (varios hosts = cluster), `port`, `database`, `auth`, `prefix`, `acquire_lock_timeout` (120 s), `lock_expire`, `lock_retry` (100 ms), `encrypt`, `serializer_use_igbinary`, `compressor` |
| `$CFG->enable_read_only_sessions` | libera el lock de sesion en paginas marcadas `READ_ONLY_SESSION` -> mas paralelismo por usuario (`session/manager.php` L84, L120) |
| `$CFG->session_update_timemodified_frequency = 20` | reduce escrituras a `sessions` |
| `$CFG->tempdir`, `cachedir`, `backuptempdir`, `localcachedir`, `localrequestdir` | los 3 primeros deben ser compartidos; el cache local por nodo |
| `$CFG->lock_factory = 'auto'` | `db_record_lock_factory`, `file_lock_factory`, `postgres_lock_factory` (advisory locks), `mysql_lock_factory` (`lib/classes/lock/`); "auto" elige el especifico de la BD |
| `$CFG->altcacheconfigpath` | ruta de `muc/config.php` (config de MUC en fichero, no en BD) |
| `$CFG->upgradekey`, `$CFG->noreplyuserid`, `$CFG->supportuserid` | seguridad/mail |
| `$CFG->forced_plugin_settings`, `$CFG->somecoresetting` | **fijar settings por config.php** (config-as-code; los marca como bloqueados en UI) |
| `$CFG->preventexecpath`, `$CFG->preventscheduledtaskchanges`, `$CFG->disableupdateautodeploy` | endurecimiento |
| `$CFG->xsendfile`, `$CFG->xsendfilealiases` | offload de descargas |
| `$CFG->enrolments_sync_interval`, `$CFG->maxcoursesincategory` (10000), `$CFG->maxgradesperpage` (200000), `$CFG->progresspollinterval` | limites de escala |
| `$CFG->debug*`, `themedesignermode`, `cachejs`, `cachetemplates`, `noemailever`, `divertallemailsto` | desarrollo (NUNCA en produccion) |
| `$CFG->urlrewriteclass` | URL limpias via plugin |
| `$CFG->customscripts` | override de scripts (puede romper upgrades) |

> [!warning] Config en dos sitios
> La configuracion vive en **tres capas**: `config.php` (arranque/infra), tablas `config`/`config_plugins` (UI admin; ver [[moodle-modelo-datos-catalogo]]) y `muc/config.php` en moodledata (MUC). Replicar la separacion "infra por entorno vs. ajustes de negocio en BD".

## 3. Cron, tareas programadas y cola ad-hoc

- Entrada: `admin/cli/cron.php` (CLI) -> `\core\cron::run_main_process()` (`lib/classes/cron.php`). Opciones: `--stop`, `--list` (tareas en ejecucion), `--force`, `--enable/--disable`, `--disable-wait=600`, `--keep-alive=N` (proceso largo que sondea tareas nuevas; ajuste admin `cron_keepalive`, `\core\cron::DEFAULT_MAIN_PROCESS_KEEPALIVE`).
- Crontab tipico: `* * * * * php /var/www/moodle/admin/cli/cron.php` (cada minuto). La URL web `admin/cron.php` existe pero se desaconseja (`check/security/webcron.php` avisa).
- **Tareas programadas** (`\core\task\scheduled_task`): declaradas en `db/tasks.php` de cada componente (`lib/db/tasks.php` define **50**), se vuelcan a `task_scheduled` con `minute hour day month dayofweek`, `nextruntime`, `faildelay` (backoff exponencial), `disabled`, `customised`. 67 clases en `lib/classes/task/` (`session_cleanup_task`, `cache_cron_task`, `grade_cron_task`, `completion_regular_task`, `search_index_task`, `automated_backup_task`, `stats_cron_task`, `delete_incomplete_users_task`, `task_log_cleanup_task`, `file_trash_cleanup_task`, `send_failed_login_notifications_task`, `check_for_updates_task`...).
- **Cola ad-hoc** (`\core\task\adhoc_task`, `task_adhoc`): se encola con `\core\task\manager::queue_adhoc_task($task, $checkforexisting)`; `customdata` JSON, `userid` (ejecuta como usuario), `attemptsavailable` (reintentos), `faildelay`. Usada por backup/restore asincrono (`asynchronous_backup_task`, `asynchronous_restore_task`, `asynchronous_copy_task`), `badges_adhoc_task`, recalculo de notas, envio masivo.
- **Concurrencia**: `task_scheduled_concurrency_limit` (por defecto **3**), `task_adhoc_concurrency_limit`, y por clase `get_concurrency_limit()` / `$CFG->task_concurrency_limit_default` (`lib/classes/task/adhoc_task.php`); control con locks (`\core\lock\lock_factory`, tipo `cron`). Cada proceso registra `hostname`+`pid` en la fila de la tarea -> `cron.php --list`.
- Monitorizacion de salud de cola: `$CFG->expectedcronfrequency`, `adhoctaskagewarn/error`, `taskruntimewarn/error` (`config-dist.php` L709-721) y `lib/classes/check/` (`report/status`). Log de ejecucion en `task_log` con `\core\task\database_logger` / `$CFG->task_log_class` personalizable.
- CLI auxiliares: `admin/cli/scheduled_task.php` (ejecutar una), `admin/cli/adhoc_task.php` (ejecutar ad-hoc por clase/id), `admin/cli/automated_backups.php`.

> [!tip] No hay broker de mensajes
> Moodle NO usa RabbitMQ/Kafka: la "cola" es la tabla `task_adhoc` consultada por cron (polling por BD, `get_next_adhoc_task`). Es sencillo y transaccional pero limita latencia (>=1 min o `keep-alive`) y throughput.

## 4. Cache (MUC - Moodle Universal Cache) y sesiones

- Stores en `cache/stores/`: **`file`**, **`apcu`**, **`redis`**, `session`, `static`. (Los stores `memcached` y `mongodb` ya NO vienen en core 5.0; memcached solo se mantiene para *sesiones* via `\core\session\memcached`.)
- Definiciones en `lib/db/caches.php` (~60 en core): modos `MODE_APPLICATION` (42), `MODE_REQUEST` (15), `MODE_SESSION` (12). Claves relevantes: `string` (cadenas de idioma), `config`, `capabilities`, `roledefs`, `coursemodinfo` (`requirelockingbeforewrite => true`, `canuselocalstore`), `coursecat`, `coursecattree`, `plugin_manager`, `observers`, `eventinvalidation`, `htmlpurifier`, `questiondata`, `grade_categories`, `completion`, `groupdata`, `user_course_content_items`, `navigation_cache`, `routes`, `ai_ratelimit`, `ai_policy`, `postprocessedcss`, `fontawesomeiconmapping`, `theme_usedincontext`.
- Atributos de definicion (`cache/classes/definition.php`): `simplekeys`, `simpledata`, `staticacceleration`, `staticaccelerationsize`, `ttl`, `invalidationevents`, `requirelockingread/write`, `canuselocalstore`, `sharingoptions`, `mappingsonly`.
- Config: `muc/config.php` en moodledata (instancias de store -> mapeos definicion -> store), administrable en Admin > Plugins > Caching. Purga: `admin/cli/purge_caches.php` (por tipo `--muc`, `--theme`, `--lang`, `--js`, `--filter`, `--other`).
- **Sesiones**: por defecto en ficheros (`moodledata/sessions`) -> en cluster usar **Redis** (con locking de sesion: `session_redis_acquire_lock_timeout`) o `database` (tabla `sessions`). El lock de sesion serializa peticiones del mismo usuario (cuello de botella clasico; mitigado por `enable_read_only_sessions`). `admin/cli/kill_all_sessions.php`, `report/usersessions`.
- Caches clave para escala:
  - `coursemodinfo` / `get_fast_modinfo($course, $userid)` (`lib/modinfolib.php`): estructura completa del curso (secciones, modulos, disponibilidad) serializada por curso; se invalida con `course.cacherev` (`rebuild_course_cache()`). Es el motivo por el que una pagina de curso es "barata".
  - `accessdata` (`lib/accesslib.php`: `get_user_accessdata`, `load_all_capabilities`, `has_capability`): roles/capacidades del usuario en la sesion (`$USER->access`), con `$ACCESSLIB_PRIVATE->dirtycontexts` para invalidar. Cache `roledefs` (definiciones de rol) y `capabilities`.
  - `string`: cadenas de idioma, `$CFG->langstringcache`.
  - localcache en cada nodo (`localcachedir`): JS/CSS compilados, plantillas Mustache, `hook` manager (5.0.4 cambia a localcache, MDL-87107).

## 5. Logging, monitoreo y diagnostico

| Mecanismo | Detalle |
|---|---|
| **Sistema de eventos** | clases en `lib/classes/event/` (260 ficheros) y `\mod_x\event\*`; cada `\core\event\base` se despacha a observers (`db/events.php`) y al **log manager** (`lib/classes/log/manager.php`, `\core\log\manager`) |
| **Log stores** | `admin/tool/log/store/standard` (tabla `logstore_standard_log`), `admin/tool/log/store/database` (BD externa), y `legacy` ya no existe. Activables en paralelo (`tool_log` setting `enabled_stores`). `\tool_log\helper\buffered_writer` **bufferiza** eventos y los inserta en bloque (`insert_records` al `shutdown`/cada N) para reducir INSERTs. |
| Reader | `\tool_log\log\manager`, informes `report/log`, `report/loglive` (polling), `report/participation`, `report/outline`... leen de `\core\log\sql_reader` |
| Retencion | ajuste `logstore_standard / loglifetime` (0 = conservar siempre) + tarea `\logstore_standard\task\cleanup_task` (borra por `timecreated`) |
| **tool_monitor** | reglas sobre eventos con umbral (`tool_monitor_rules`: `plugin`, `eventname`, `frequency`, `timewindow`), suscripciones (`tool_monitor_subscriptions`), historial; notifica por mensajeria. Es "alertas por actividad" para docentes/admin, no un APM. |
| Slow queries | `dboptions['logslow'=>ms, 'logall', 'logerror']` -> tabla `log_queries` |
| Profiling | `$CFG->earlyprofilingenabled`, `lib/xhprof`/`tideways` -> `profiling` table, `admin/tool/profiling` |
| Checks | `lib/classes/check/` (access, environment, http, performance, security) agregados en `report/status` y `report/security`; CLI `admin/cli/checks.php` -> integrable con Nagios/Prometheus (exit codes) |
| Performance overview | `report/performance`, `check/performance/{cachejs, debugging, designermode, stats, backups, dbschema}` |

## 6. Instalacion, actualizacion y versionado

- **Instalacion**: web (`install.php`) o CLI `admin/cli/install.php` (`--lang --wwwroot --dataroot --dbtype --dbhost --dbname --dbuser --dbpass --prefix --fullname --shortname --adminuser --adminpass --adminemail --sitepreset --agree-license --non-interactive --upgradekey`) y `install_database.php` (solo esquema). `--sitepreset` aplica un preset (`admin/tool/admin_presets`).
- **Esquema**: `db/install.xml` (XMLDB) por componente; `lib/ddl/database_manager.php` lo traduce a SQL por motor.
- **Versionado de plugins**: cada plugin tiene `version.php` con `$plugin->version` (YYYYMMDDXX), `$plugin->requires` (version minima de core, p.ej. `mod/quiz`: `2025040800`), `$plugin->component`, `$plugin->maturity`, `$plugin->release`, `$plugin->dependencies`, `$plugin->supported`. Existen **412 `version.php`** (sin tests) en el arbol 5.0.
- **Upgrade**: se compara `version.php` con `config.version`/`config_plugins.version`. `admin/cli/upgrade.php` (`--non-interactive`, `--allow-unstable`, `--is-pending`) ejecuta `upgrade_core()` y `upgrade_noncore()` (`lib/upgradelib.php`) llamando a `xmldb_<component>_upgrade($oldversion)` en `db/upgrade.php`. Patron:

```php
if ($oldversion < 2025041406.07) {
    // Cambios con $dbman = $DB->get_manager(): add_field(), add_index(), change_field_type()...
    upgrade_main_savepoint(true, 2025041406.07);   // o upgrade_plugin_savepoint(true, $v, 'mod', 'quiz')
}
```
  Los **savepoints** hacen cada paso idempotente y reanudable: si el upgrade falla a medias se retoma desde el ultimo savepoint (`lib/upgradelib.php` L337 `upgrade_main_savepoint`, L411 `upgrade_plugin_savepoint`). `lib/db/upgrade.php` tiene 2 091 lineas (solo pasos desde la ultima version soportada); `upgrade_log` registra el avance.
- **Modo mantenimiento**: `admin/cli/maintenance.php --enable | --disable | --enablelater=MIN | --enableold`; flag `$CFG->maintenance_enabled` + fichero `moodledata/climaintenance.html`.
- **Otros CLI** (`admin/cli/`, 31 scripts): `cfg.php` (leer/escribir config: `--name --component --set --unset --json`), `reset_password.php`, `backup.php` (`--courseid --destination`), `restore_backup.php` (`--file --categoryid`), `delete_course.php`, `purge_caches.php`, `build_theme_css.php`, `alternative_component_cache.php` (cache de clasificacion de componentes para acelerar autoload), `dashboard_reset.php`, `mysql_collation.php`, `uninstall_plugins.php`, `generate_key.php`, `import.php`.
- **Hooks del upgrade y UPGRADING.md**: `UPGRADING.md` (raiz) lista cambios por version patch para desarrolladores; en 5.0.x destacan: hooks `core\hook\*`, `core_user\hook\...`, parametro `userid` nuevo, `clean_string()`, `nextversion` en `question_bank_entries` (5.0.5), HookManager usa localcache (5.0.4).

## 7. Novedades de 5.0 relevantes para la operacion

| Cambio | Evidencia |
|---|---|
| PHP 8.2 minimo; PostgreSQL 14, MariaDB 10.11, MySQL 8.4 | `admin/environment.xml` |
| **Router PSR-7/Slim** (`r.php`, `lib/classes/router.php`, `lib/classes/router/`, `lib/classes/route/{api,controller,shim}`): rutas por atributos `#[route]` con middleware (CORS, validacion, autenticacion, bootstrap Moodle), OpenAPI (`apidocs.php`). Cache `routes`. Primer paso hacia APIs REST internas | `lib/classes/router/middleware/*`, `lib/db/caches.php` |
| `core\param` convertido en **enum** (`lib/classes/param.php`) con alias `PARAM_*` retrocompatibles | `lib/moodlelib.php` L85+ |
| Hooks `core\hook\*` (`lib/classes/hook/`: `before_http_headers`, `before_footer_html_generation`, `after_config`, `output\*`, `access\after_role_assigned`...) sustituyen a callbacks `*_extend_navigation`; descubrimiento por `db/hooks.php` | `lib/classes/hook/` |
| **IA integrada** (`ai/`): subsistema `core_ai`, providers `ai/provider/{openai,azureai,ollama}`, placements `ai/placement/{courseassist,editor}`, tablas `ai_*`, rate limit (`ai_ratelimit`), politica de aceptacion (`ai_policy_register`) | `ai/`, `lib/db/install.xml` |
| **SMS** (`sms/`, `sms_gateways`, `sms_messages`) y **communication** (`communication/provider`; salas Matrix) como subsistemas | `sms/`, `communication/` |
| `mod_subsection` (subsecciones) y `mod_qbank` (banco de preguntas como modulo) | `mod/subsection`, `mod/qbank` |
| `core\clock` / `\core\di` (inyeccion de dependencias PHP-DI) | `lib/classes/clock.php`, `di.php` |

## 8. Videoconferencia: BigBlueButton y Zoom

- **BigBlueButton**: `mod/bigbluebuttonbn` (version.php `mod_bigbluebuttonbn`; tablas `bigbluebuttonbn` (46 cols), `bigbluebuttonbn_logs`, `bigbluebuttonbn_recordings`). Cliente HTTP firmado a un servidor BBB externo (`classes/broker.php`, `meeting.php`, `recording.php`); settings `server_url` + `shared_secret` (checksum SHA). Webhooks/callbacks `broker.php` para estado de grabaciones; tareas cron `classes/task/` para sincronizar grabaciones.
- **Zoom**: **no existe en core** (solo plugin comunitario `mod_zoom`, aparte). Para integrarlo en Moodle se usa tambien `mod/lti` (LTI 1.3 - ver [[moodle-interoperabilidad-lti-oauth-estandares]]) o `plugin` externo. En la nueva plataforma: abstraer `MeetingProvider` (BBB/Zoom/Jitsi/Teams) con webhooks.

## 9. Rendimiento a escala (miles de usuarios) - cuellos de botella conocidos

| Cuello | Causa en el codigo | Mitigacion en Moodle |
|---|---|---|
| **`logstore_standard_log`** | un INSERT por evento, tabla con 3 indices grandes, nunca podada; consultas de informes con `WHERE courseid` / `userid` | buffering (`buffered_writer`), `loglifetime`, desactivar el store `standard` y mandar a BD externa (`logstore_database`), particionar manualmente |
| **Regrade del gradebook** | `grade_regrade_final_grades($courseid)` (`lib/gradelib.php` L1162) recalcula todo el curso si hay `grade_items.needsupdate=1`; ocurre en la peticion o via `grade_cron_task`; `async` en 5.x (parametro `bool $async`) | marcar `needsupdate`, hacerlo asincrono, `$CFG->maxgradesperpage` |
| **Sesiones** | locking por sesion (fichero/Redis/DB); tabla `sessions` si usa BD | Redis + `enable_read_only_sessions`; `session_update_timemodified_frequency` |
| `config` global | cargado al inicio de cada request (cache estatica) | MUC `config`, APCu |
| **`get_fast_modinfo`** reconstruccion | al editar un curso se invalida `cacherev` y el primer request lo reconstruye con muchas consultas | `coursemodinfo` en Redis con `requirelockingbeforewrite` |
| `has_capability` en listados | muchos contextos por usuario | `accessdata` en sesion + `roledefs` cache |
| Backups de curso grandes | `backup/` XML en `tempdir`, ZIP en `filedir` | tareas ad-hoc asincronas, `backuptempdir` rapido y compartido |
| Cron monolitico | tareas largas bloquean slots | `task_*_concurrency_limit`, varios nodos cron, `keep-alive` |
| BD de lectura | consultas de informes pesadas | `dboptions['readonly']` con latencia configurable |
| Ficheros | descarga via PHP | `xsendfile`/`X-Accel-Redirect`; CDN; `filedir` por hash SHA1 = deduplicacion automatica |
| Busqueda | `search/` global (Solr/Elasticsearch/ OpenSearch, 2 engines en `search/engine`) | indexado por cron (`search_index_task`) |
| Forms/AJAX | JS AMD bajo demanda (`lib/javascript.php`, `theme/javascript.php`), plantillas Mustache | `cachejs`, `cachetemplates`, `build_theme_css.php` |

> [!warning] Anti-patron: monolito PHP con estado en FS compartido
> `moodledata` en NFS es el SPOF de latencia (muchas lecturas pequenas de `filedir`, cache de ficheros, sessions). En la nueva plataforma: objetos en S3/MinIO, sesiones stateless (JWT corto + refresh) o Redis, cache distribuida Redis.

## Lecciones para la nueva plataforma

- **Reimplementar el patron cron/ad-hoc con jobs duraderos**: tabla `job` en PostgreSQL con `SELECT ... FOR UPDATE SKIP LOCKED` (o Spring Batch + Quartz/JobRunr) para: backups, importaciones, recalculo de notas, envio de notificaciones, indexado. Mantener `attempts_available`, `fail_delay` exponencial, `concurrency_limit` por tipo y `locked_by (host,pid)`; el equivalente de `--keep-alive` es un worker siempre activo (no un cron por minuto).
- **Stateless + 12-factor**: config por variables de entorno (`config.php` solo para infra); ajustes de negocio en tabla tipada con cache Redis; ficheros en S3 (con hash de contenido SHA-256 para deduplicar como `filedir`); sesion Redis o JWT. Evitar FS compartido.
- **Cache en 2 niveles** (Caffeine L1 + Redis L2) con definiciones declarativas por dominio, equivalentes a `coursemodinfo`, `accessdata`, `roledefs`: cachear la "vista de curso" por curso con `cache_rev` en BD y los permisos efectivos por usuario/contexto; invalidacion por evento (`@TransactionalEventListener`).
- **Logging de eventos de aprendizaje**: copiar el modelo `logstore_standard_log` (evento, componente, accion, objeto, contexto, usuario, curso, IP, origen) pero escribir **asincrono por lotes** (cola en memoria/Kafka-lite -> `COPY`) y **particionar por mes** con retencion automatica; separar "audit log" (seguridad, inmutable) de "learning analytics" (xAPI/eventos) como Moodle empieza con `xapi_states`.
- **Notas asincronas**: no recalcular el gradebook en el request; marcar `grade_item.dirty` y procesar por curso en worker (replicando `needsupdate`), con idempotencia.
- **Despliegue**: contenedores (Spring Boot jar + Next.js standalone), PostgreSQL gestionado con replica de lectura (`@Transactional(readOnly=true)` -> routing a replica, analogo a `dboptions['readonly']` con `latency`), Redis, S3, Nginx/Ingress. Health checks tipo `lib/classes/check/*` -> Spring Actuator (`/actuator/health`, readiness de cola y BD) + Prometheus.
- **Upgrades**: migraciones Flyway versionadas con marcas idempotentes (equivalente a savepoints) y `requires` entre modulos; modo mantenimiento por feature-flag con pagina estatica (`climaintenance.html`).
- **Integraciones externas**: patron "puerto/adaptador" para videoconferencia (`BigBlueButton` via API firmada + webhooks; Zoom/Meet via OAuth) y LTI 1.3 para el resto; verificar firma de callbacks y reintentar con cola.
- **Observabilidad desde el dia 1**: logs de consultas lentas (equivalente `logslow`), trazas (OpenTelemetry), metricas de cola (edad del job mas antiguo = `adhoctaskageerror`), alertas por reglas de negocio configurables (como `tool_monitor`).

## Rutas clave en el codigo

- `config-dist.php` (plantilla comentada de todos los `$CFG->*`), `lib/setup.php`, `lib/setuplib.php`
- `admin/environment.xml` (requisitos por version), `composer.json`, `version.php`
- `admin/cli/*.php` (31 CLIs): `cron.php`, `install.php`, `upgrade.php`, `maintenance.php`, `cfg.php`, `backup.php`, `restore_backup.php`, `purge_caches.php`, `kill_all_sessions.php`, `checks.php`, `adhoc_task.php`, `scheduled_task.php`
- `lib/classes/cron.php`, `lib/classes/task/manager.php`, `lib/classes/task/adhoc_task.php`, `lib/classes/task/scheduled_task.php`, `lib/db/tasks.php`
- `cache/` (`cache/classes/*`, `cache/stores/{apcu,file,redis,session,static}`), `lib/db/caches.php`
- `lib/classes/session/{manager,handler,file,database,redis,memcached}.php`
- `lib/classes/lock/*` (factories), `lib/dml/moodle_read_replica_trait.php`
- `lib/upgradelib.php`, `lib/db/upgrade.php`, `lib/db/install.xml`
- `lib/modinfolib.php` (`get_fast_modinfo`, `rebuild_course_cache`), `lib/accesslib.php`, `lib/gradelib.php` (`grade_regrade_final_grades`)
- `admin/tool/log/` (+ `store/standard`, `store/database`, `classes/helper/buffered_writer.php`), `admin/tool/monitor/`
- `lib/classes/check/` y `report/status`, `report/performance`, `report/security`
- `mod/bigbluebuttonbn/`; `lib/classes/router.php`, `r.php`; `ai/`, `sms/`, `communication/`
