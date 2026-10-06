---
tipo: conocimiento
estado: vigente
fecha: 2026-10-06
tags: [moodle, moodle5, dml, ddl, xmldb, upgrade, install, configuracion, admin-settings]
---

# Moodle 5.0 — Capa de datos (DML/DDL/XMLDB), instalación/upgrade y configuración

Cómo Moodle accede, define y migra su base de datos y cómo gestiona la configuración. Contexto: [[moodle-arquitectura-core]]; catálogo de tablas: [[moodle-modelo-datos-catalogo]]; cache/locks/eventos: [[moodle-eventos-hooks-tareas-cache]]; despliegue: [[moodle-operacion-despliegue]].

## 1. Filosofía

Moodle **no usa ORM**. Tiene una capa DML propia (`moodle_database`) que abstrae 5 motores con SQL "casi portable" parametrizado, y una capa DDL (`database_manager`) que genera DDL por motor desde un esquema XML neutro (**XMLDB**). El resultado: un esquema *lowest-common-denominator* sin tipos avanzados (sin JSONB, enum, uuid, arrays, FK reales).

Todas las tablas llevan el prefijo `$CFG->prefix` (`mdl_` por defecto): en código se escribe `{user}` y el driver reemplaza por `mdl_user` (`fix_sql_params`).

## 2. DML — `lib/dml/`

| Fichero | Rol |
|---|---|
| `moodle_database.php` (3 052 líneas) | clase abstracta; API pública de acceso |
| `pgsql_native_moodle_database.php` (1 734) | PostgreSQL con `pg_query_params` (consultas parametrizadas nativas) |
| `mysqli_native_moodle_database.php`, `mariadb_native_...`, `auroramysql_native_...`, `sqlsrv_native_...` | otros motores (el oficialmente favorecido por el equipo es PostgreSQL/MariaDB/MySQL) |
| `moodle_recordset.php` + `*_recordset.php` | iteración con cursor (streaming) |
| `moodle_transaction.php` | objeto transacción delegada |
| `moodle_temptables.php` | tablas temporales por motor |
| `moodle_read_replica_trait.php` | réplicas de lectura (`$CFG->dboptions['readonly']`); renombrado de `slave` en 5.0 |
| `database_column_info.php` | metadatos de columnas (cacheados en MUC `databasemeta` por `dbfamily`) |

### API principal (métodos reales de `moodle_database`)

| Familia | Métodos |
|---|---|
| Lectura de filas | `get_record`, `get_record_select`, `get_record_sql`, `get_records`, `get_records_select`, `get_records_list`, `get_records_sql`, `get_records_menu`, `get_records_sql_menu` |
| Recordsets (streaming) | `get_recordset`, `get_recordset_select`, `get_recordset_list`, `get_recordset_sql`, `export_table_recordset` |
| Campos | `get_field`, `get_field_select`, `get_field_sql`, `get_fieldset`, `get_fieldset_select`, `get_fieldset_sql` |
| Escritura | `insert_record` (devuelve id), `insert_records`, `insert_record_raw`, `import_record`, `update_record`, `set_field`, `set_field_select`, `delete_records`, `delete_records_select`, `delete_records_list`, `delete_records_subquery` |
| Conteos/existencia | `count_records`, `count_records_select`, `count_records_sql`, `record_exists*`, `get_counted_records_sql` (ventana `COUNT(*) OVER()`, 4.4+) |
| Helpers SQL | `get_in_or_equal($items, SQL_PARAMS_QM|NAMED, $prefix, $equal, $onempty)`, `sql_like`, `sql_equal`, `sql_concat`, `sql_concat_join`, `sql_group_concat`, `sql_substr`, `sql_position`, `sql_cast_char2int`, `sql_compare_text`, `sql_isempty`, `sql_order_by_text`, `sql_order_by_null`, `sql_regex`, `sql_bitand/or/xor`, `sql_intersect`, `sql_length`, `sql_ceil`, `sql_modulo` |
| Transacciones | `start_delegated_transaction()`, `is_transaction_started()`, `commit_delegated_transaction()`, `rollback_delegated_transaction()` |
| Meta | `get_tables`, `get_indexes`, `get_columns`, `get_manager()`, `reset_caches`, `get_dbfamily`, `get_dbvendor` |
| Locks de BD | `get_session_lock`, `release_session_lock`, `session_lock_supported` |

Convenciones: la clave del array devuelto por `get_records*` es la **primera columna** (normalmente `id`; si no es única hay filas perdidas/avisos); `$limitfrom,$limitnum` se traducen a `LIMIT/OFFSET`; parámetros `?` o `:name` (nunca mezclados); `sql_compare_text()` es necesario para comparar columnas `TEXT` en algunos motores (5.0: `{user_preferences}.value` pasó a TEXT).

Ejemplo canónico:

```php
$sql = "SELECT d.id, d.name, u.firstname
          FROM {forum_discussions} d
          JOIN {user} u ON u.id = d.userid
         WHERE d.forum = :forum AND d.timemodified > :since";
$rows = $DB->get_records_sql($sql, ['forum' => $forumid, 'since' => $t], 0, 50);
[$insql, $inparams] = $DB->get_in_or_equal($courseids, SQL_PARAMS_NAMED, 'c');
$DB->get_records_select('course', "id $insql", $inparams);
$transaction = $DB->start_delegated_transaction();
try { /* ... */ $transaction->allow_commit(); } catch (Exception $e) { $transaction->rollback($e); }
```

### Transacciones delegadas
`start_delegated_transaction()` permite **anidar**: solo la más externa abre la transacción real; si cualquier nivel hace `rollback($e)` se revierte todo y se relanza la excepción. No se debe llamar `commit` manual: `allow_commit()` marca el nivel. Esto se enlaza con la Events API: observers `internal=false` esperan al commit y se descartan en rollback ([[moodle-eventos-hooks-tareas-cache]]). En PostgreSQL el aislamiento es el del servidor (READ COMMITTED); no hay control explícito de niveles.

### Réplicas de lectura
`$CFG->dboptions['readonly']` con `instance`, `latency`, `exclude_tables`; el driver decide `want_read_replica()` por consulta si no hay transacción ni escrituras recientes a la tabla.

## 3. XMLDB — esquema neutro (`lib/xmldb/`, `*/db/install.xml`)

Cada componente define sus tablas en `db/install.xml` (84 ficheros, **488 tablas**; core: `lib/db/install.xml` con 257, versión de esquema `20251208`). Tipos disponibles (`xmldb_constants.php`) y su frecuencia en el XML del core: `int` (1 476), `char` (505), `text` (231), `number` (57), más `float`, `binary`, `datetime` (legacy, casi sin uso). Claves: `primary` (257), `foreign` (322), `unique` (22).

```xml
<TABLE NAME="forum_discussions" COMMENT="Forums are composed of discussions">
  <FIELDS>
    <FIELD NAME="id" TYPE="int" LENGTH="10" NOTNULL="true" SEQUENCE="true"/>
    <FIELD NAME="forum" TYPE="int" LENGTH="10" NOTNULL="true" DEFAULT="0" SEQUENCE="false"/>
    <FIELD NAME="name" TYPE="char" LENGTH="255" NOTNULL="true" SEQUENCE="false"/>
    <FIELD NAME="timemodified" TYPE="int" LENGTH="10" NOTNULL="true" DEFAULT="0" SEQUENCE="false"/>
  </FIELDS>
  <KEYS>
    <KEY NAME="primary" TYPE="primary" FIELDS="id"/>
    <KEY NAME="forum" TYPE="foreign" FIELDS="forum" REFTABLE="forum" REFFIELDS="id"/>
  </KEYS>
  <INDEXES><INDEX NAME="course" UNIQUE="false" FIELDS="course"/></INDEXES>
</TABLE>
```

### Convenciones de modelado (visibles en todo el esquema)
- **PK**: siempre `id` autoincremental (`BIGSERIAL` en pgsql si `LENGTH>9`; `postgres_sql_generator::$sequence_name = 'BIGSERIAL'`, `INTEGER` mapea desde LENGTH 5-9, `SMALLINT` ≤4). `LENGTH` es "dígitos", no bytes: `int(10)` → `BIGINT`, `int(1)` → `SMALLINT` (usado como booleano).
- **Booleanos**: `int(1)` 0/1 (`deleted`, `suspended`, `confirmed`, `visible`).
- **Fechas**: `int(10)` Unix timestamp UTC (`timecreated`, `timemodified`, `timestart`, `timeend`); la zona horaria se aplica solo al mostrar (`userdate()`).
- **Texto enriquecido**: par `{campo}` (`text`) + `{campo}format` (`int(2)`: `FORMAT_MOODLE=0, HTML=1, PLAIN=2, MARKDOWN=4`), p.ej. `intro`/`introformat`, `message`/`messageformat`.
- **Referencias**: FKs `foreign` **no se crean como constraints**: `sql_generator::$foreign_keys = false` (`lib/ddl/sql_generator.php:89`) → solo se crea el índice. La integridad la garantiza el código (y `delete_*` en cascada manual). Esto permite borrados lentos, huérfanos y la necesidad de tareas de limpieza.
- **Polimorfismo**: columnas `component`+`itemtype`+`itemid`, o `contextid` + `contextlevel` (contexto), `tablename`+`recordid`, `plugin`+`name`+`value`. Muy flexible pero sin integridad referencial.
- **Config** como EAV: `config(name,value)`, `config_plugins(plugin,name,value)`, `user_preferences(userid,name,value)`, `config_log` (historial de cambios de admin).
- **Nombres**: minúsculas sin separadores (`firstpost`, `timemodified`), nombres de tabla en singular/plural mezclado, prefijo por plugin.
- **Almacén de ficheros**: tabla `files` (contenthash SHA1, pathnamehash UNIQUE, `contextid`, `component`, `filearea`, `itemid`, `filepath`, `filename`) + contenido en `$CFG->dataroot/filedir/ab/cd/<sha1>` (`lib/filestorage/file_system_filedir.php`): deduplicación por contenido.
- **Sesiones** (`sessions`), **cola** (`task_adhoc`), **logs** (`logstore_standard_log`) viven en la misma BD transaccional → tablas calientes.

### Validación
`admin/cli/check_database_schema.php` compara la BD real con `install.xml` (`database_manager::check_database_schema`). Editor XMLDB visual: `admin/tool/xmldb`.

## 4. DDL y upgrades (`lib/ddl/database_manager.php`)

`$dbman = $DB->get_manager();` ofrece: `table_exists`, `create_table`, `drop_table`, `rename_table`, `field_exists`, `add_field`, `drop_field`, `rename_field`, `change_field_type|precision|unsigned|notnull|default`, `add_key|drop_key|rename_key`, `add_index|drop_index|rename_index|index_exists`, `install_from_xmldb_file`, `create_temp_table`. Los generadores por motor (`postgres_sql_generator`, `mysql_sql_generator`, `mssql_sql_generator`) traducen. Nota: los DDL en PostgreSQL son transaccionales pero Moodle **no** envuelve upgrades en una única transacción (savepoints propios).

### Upgrade por pasos con "savepoints"
Cada componente tiene `db/upgrade.php` con `xmldb_{componente}_upgrade($oldversion)`; en el core `lib/db/upgrade.php` (2 091 líneas; en 5.0 el histórico se recortó: las líneas "Automatically generated Moodle v4.5.0 release upgrade line" marcan el punto de partida; versión mínima soportada para upgrade `requires="4.2.3"` en `admin/environment.xml`):

```php
if ($oldversion < 2025041407.05) {
    // lógica de migración: $dbman->add_field(...), $DB->set_field_select(...)
    upgrade_main_savepoint(true, 2025041407.05);   // set_config('version', ...) + log + reinicia timeout
}
```
Variantes: `upgrade_mod_savepoint($r,$v,'forum')`, `upgrade_block_savepoint`, `upgrade_plugin_savepoint($r,$v,$type,$plugin)`. El savepoint **persiste la versión alcanzada**, así que un upgrade interrumpido se reanuda en el último paso (idempotencia por versión, no por transacción). `downgrade_exception` si la versión intenta retroceder.

### Flujo de instalación/upgrade (`admin/index.php`, `lib/upgradelib.php`)
1. `admin/index.php` carga `version.php`, compara `$version` con `$CFG->version`; comprueba entorno (`environment.xml`/`lib/environmentlib.php`), licencia, `upgrade_stale_php_files_present()` (detecta ficheros de versiones antiguas sin borrar), dependencias entre plugins (`core_plugin_manager::all_plugins_ok`).
2. **Instalación**: `install_core($version)` limpia directorios (cache, localcache, temp, `muc`), `$DB->get_manager()->install_from_xmldb_file(lib/db/install.xml)`, `xmldb_main_install()` (roles, contextos, usuarios admin/guest, capacidades, curso portada), savepoint, `upgrade_component_updated('moodle')`, `admin_apply_default_settings(NULL, true)`, purge de cachés.
3. **Upgrade core**: `upgrade_core($version)` → `xmldb_main_upgrade($CFG->version)` → después `upgrade_noncore()` recorre cada plugin type (`upgrade_plugins`, `upgrade_plugins_modules`, `upgrade_plugins_blocks`) llamando a su `xmldb_*_upgrade` o `db/install.php` (`xmldb_{plugin}_install`) si es nuevo.
4. Tras cada componente, `upgrade_component_updated($component)` re-sincroniza **todo lo declarativo**: `update_capabilities` (db/access.php → `capabilities`), `log_update_descriptions`, `external_update_descriptions` (db/services.php → `external_functions`, `external_services`), `\core\task\manager::reset_scheduled_tasks_for_component` (db/tasks.php), `\core_analytics\manager::update_default_models_for_component`, `message_update_providers` (db/messages.php), inbound handlers, tags, mnet. Y `cache_helper::update_definitions()` (db/caches.php). Es decir: **las definiciones declarativas se aplican en cada upgrade por diff** (no hay migración manual para ellas).
5. Settings: `upgradesettings.php` pide nuevos ajustes obligatorios; `upgrade_finished()`.
- CLI: `admin/cli/install.php`, `install_database.php`, `upgrade.php`, `maintenance.php` (modo mantenimiento `CLI_MAINTENANCE`), `purge_caches.php`, `uninstall_plugins.php`. `admin/cli/upgrade.php` gestiona el flag `outagelessupgrade` (actualizar sin modo mantenimiento) y `$CFG->upgradekey` protege el upgrade web.

### Notas de cambios para desarrolladores
5.0 usa `UPGRADING.md` (por componente, generado) en lugar de `upgrade.txt` (aún presentes como legado); las notas nuevas se escriben como fichero por issue en `.upgradenotes/` y se consolidan con `grunt upgradenotes` (`.grunt/upgradenotes.mjs`).

## 5. Configuración persistente y API de ajustes de admin

### Almacenes
- `$CFG` (de `config.php` y tabla `config`), `get_config('core'|plugin, name)`, `set_config($name,$value,$plugin)`, `unset_config`. Valores *forzados* en `config.php` (`$CFG->forced_plugin_settings['mod_forum']`) ganan sobre la BD y bloquean la UI.
- Se cachean en MUC `config` y en `localcache/bootstrap.php` (config inmutable validada con `hash_local_config_cache`), por eso `initialise_cfg()` es barato.
- Preferencias por usuario: `set_user_preference/get_user_preferences` → `user_preferences` (con registro de plugins via `{plugin}_user_preferences()` en `lib.php`).
- Banderas auxiliares: `config_plugins` + clases `admin_setting_flag` (p. ej. `advanced`, `locked`).

### Admin Settings API (`lib/adminlib.php`, 11 867 líneas)
Árbol de páginas `admin_root` > `admin_category` > `admin_settingpage` / `admin_externalpage`; cada ajuste es una subclase de `admin_setting` con `get_setting()`, `write_setting($data)`, `output_html()`, `validate`. Hay ~100 clases: `admin_setting_configtext`, `_configtextarea`, `_confightmleditor`, `_configpasswordunmask`, `_configcheckbox`, `_configmulticheckbox`, `_configselect`, `_configmultiselect`, `_configduration`, `_configtime`, `_configdirectory`, `_configfile`, `_configexecutable`, `_configiplist`, `_users_with_capability`, `_pickroles`, y las `*_with_advanced`/`*_with_lock` (valor + flags). Los nombres: `'mysetting'` → `config`; `'plugin/setting'` → `config_plugins`.

```php
// mod/forum/settings.php  (solo se ejecuta con $ADMIN->fulltree)
$settings->add(new admin_setting_configtext('forum_shortpost', get_string('shortpost','forum'),
        get_string('configshortpost','forum'), 300, PARAM_INT));
```
Los ficheros `settings.php` de cada plugin y `admin/settings/*.php` (top.php, plugins.php, server.php, users.php, courses.php, grades.php, ...) cuelgan sus páginas del árbol `$ADMIN`. Búsqueda de ajustes, valores por defecto (`admin_apply_default_settings`), registro de cambios (`config_log`) y "Admin presets" (`admin/tool/admin_presets`, `adminpresets/`) vienen de esta API. La UI de administración queda 100 % generada desde PHP; coste: un fichero monolítico y UI no desacoplada del backend.

### Checks de entorno
`admin/environment.xml` define por versión `PHP version`, `PHP_EXTENSIONS`, `DATABASE VENDOR`, `PHP_SETTINGS`(`memory_limit`, `max_input_vars`), `CUSTOM_CHECKS`; `lib/environmentlib.php` los evalúa; se muestran en `admin/environment.php` y el sistema de "Status checks" (`lib/classes/check/`, `report_status`).

## 6. Persistent / Exporter (ORM ligero moderno)
`core\persistent` (`lib/classes/persistent.php`): clase base de entidades con `define_properties()` (tipo `PARAM_*`, `default`, `null`, `choices`, `message`), `create()/read()/update()/delete()`, hooks `before_create/after_create/before_update/...`, validación `validate_*`, getters/setters tipados. `core\external\persistent_exporter` y `exporter` convierten a estructuras `external_*`. Se usa en subsistemas nuevos (competency, reportbuilder, customfield, ai, tool_dataprivacy, oauth2). Es el mayor equivalente a una **entidad JPA con validación** dentro de Moodle.

## Lecciones para la nueva plataforma

- **No copiar el esquema literal**: Moodle sacrifica tipos (sin FK, booleanos como `int(1)`, fechas como epoch, EAV para config) por portabilidad entre 5 motores. En PostgreSQL usar `uuid`/`bigint identity`, `boolean`, `timestamptz`, `jsonb`, `CHECK`, `ENUM`/tablas de dominio, **FK reales con `ON DELETE`** e índices parciales; esto elimina la clase de bugs "huérfanos" y las tareas de limpieza.
- **Migraciones versionadas e idempotentes** (Flyway/Liquibase, un esquema por módulo, ver [[moodle-arquitectura-core]]): replicar la virtud del savepoint (versión persistida por paso) con la tabla `flyway_schema_history`; evitar migraciones de datos largas en el mismo despliegue (usar jobs ad-hoc como los `adhoc_task` de upgrade).
- **Definiciones declarativas sincronizadas en cada release** (capabilities, funciones de servicio, tareas programadas, plantillas de mensajes): en Spring cargar desde YAML/JSON versionado en el módulo y *reconciliarlas por diff* en el arranque (`ApplicationRunner`/Flyway repeatable migrations `R__capabilities.sql`) — es el mecanismo más útil de `upgrade_component_updated`.
- **Transacciones**: adoptar `@Transactional` (propagación REQUIRED = delegated transaction anidada) y eventos `AFTER_COMMIT` (≈ observers externos). Evitar `get_records_sql` con SQL a mano portátil: usar Spring Data JPA/jOOQ/QueryDSL; reservar SQL nativo de PostgreSQL (CTE, `WINDOW`, `LATERAL`, `jsonb`) para informes.
- **Paginación y conteo**: Moodle añadió `get_counted_records_sql` (`COUNT(*) OVER()`) por rendimiento; en PostgreSQL usar keyset pagination para listas grandes (logs, calificaciones) y evitar `OFFSET` profundo.
- **Config administrable**: la API `admin_setting_*` genera UI desde código; en la nueva plataforma definir ajustes con un esquema declarativo (clave, tipo, validación, ámbito sitio/curso/usuario, `locked`, `advanced`) que alimente tanto el backend (`@ConfigurationProperties` + tabla `setting`) como un formulario React autogenerado (JSON Schema + RJSF). Soportar *forzado por entorno* (como `forced_plugin_settings`).
- **Archivos por contenido**: replicar el modelo `files` + `filedir` con SHA-256 y metadatos (contexto/área/item) pero sobre object storage (S3/MinIO) con URLs presignadas; mantener deduplicación y una tabla de referencias para recolección de huérfanos.
- **Preferir entidades con validación declarativa** (patrón `core\persistent`) → entidades JPA + Bean Validation + DTOs MapStruct; evitar "objetos stdClass" polimórficos.
- **Sizing/índices**: las tablas calientes de Moodle (`logstore_standard_log`, `sessions`, `task_adhoc`, `files`, `course_modules_completion`, `grade_grades_history`) deben diseñarse con particionado temporal, retención y almacenamiento aparte (Redis para sesiones, cola dedicada) desde el inicio.

## Rutas clave en el código

- `lib/dml/moodle_database.php`, `lib/dml/pgsql_native_moodle_database.php`, `lib/dml/moodle_transaction.php`, `lib/dml/moodle_read_replica_trait.php`
- `lib/xmldb/` (`xmldb_table.php`, `xmldb_field.php`, `xmldb_key.php`, `xmldb_constants.php`, `xmldb.xsd`), `lib/ddl/database_manager.php`, `lib/ddl/postgres_sql_generator.php`, `lib/ddl/sql_generator.php` (`$foreign_keys = false`)
- `lib/db/install.xml` (257 tablas core), `lib/db/install.php`, `lib/db/upgrade.php`, `lib/upgradelib.php` (`install_core`, `upgrade_core`, `upgrade_noncore`, `upgrade_component_updated`, `upgrade_*_savepoint`)
- `admin/index.php`, `admin/cli/{install,upgrade,maintenance,purge_caches,check_database_schema}.php`
- `admin/environment.xml`, `lib/environmentlib.php`
- `lib/adminlib.php`, `admin/settings/*.php`, `mod/forum/settings.php`, `admin/tool/admin_presets`
- `lib/classes/persistent.php`, `lib/classes/external/persistent_exporter.php`
- `lib/filestorage/file_system_filedir.php`, `lib/filestorage/file_storage.php`
- `config-dist.php` (`dbtype`, `dboptions`, `prefix`)
