---
tipo: conocimiento
estado: vigente
fecha: 2026-10-06
tags: [moodle, moodle5, arquitectura, plugins, dimensionamiento]
---

# Moodle 5.0 — Arquitectura core, plugins y dimensionamiento

Análisis del código real de `MOODLE_500_STABLE` (v5.0.11, `version.php`: `$version = 2025041411.00`, `$branch = '500'`, `$maturity = MATURITY_STABLE`). Sin carpeta `public/` (esa separación llega en 5.1): el docroot es la raíz del repo. Mapa general: [[moodle-00-mapa]]. Notas hermanas: [[moodle-bootstrap-routing-di]], [[moodle-eventos-hooks-tareas-cache]], [[moodle-datos-dml-xmldb-upgrade]], [[moodle-frontend-i18n-privacidad]].

## 1. Idea arquitectónica central

Moodle es un **monolito PHP modular "plugin-first"**: casi todo (actividades, autenticación, matriculación, bloques, informes, tipos de pregunta, temas, almacenes de caché, motores de búsqueda, proveedores de IA) es un *plugin* que se descubre por convención de directorios. El **core** son los *subsistemas* (`core_course`, `core_user`, `core_grades`, `core_files`, `core_message`...) más `lib/`. No hay un ORM ni framework MVC global: hay un gran **service-locator de globales** (`$CFG`, `$DB`, `$PAGE`, `$OUTPUT`, `$USER`...) heredado de 2002, sobre el que se está injertando gradualmente arquitectura moderna (PSR-4, DI con PHP-DI, Slim router, PSR-14 hooks, atributos PHP 8, enums).

> [!tip] Clave de lectura
> Dos Moodles conviven: el "legacy" (scripts `.php` por URL como `course/view.php`, `lib.php` con funciones `{plugin}_{callback}`, globales) y el "moderno" (`classes/` con namespaces `core\...`, `core_user\route\api\preferences`, DI, hooks). Todo lo nuevo en 5.x se escribe en estilo moderno; lo legacy sigue siendo el 80 % del código.

## 2. Estructura de directorios (raíz del repo)

| Directorio | Contenido | Notas |
|---|---|---|
| `lib/` | Núcleo: `setup.php`, `moodlelib.php`, `accesslib.php`, `dml/`, `ddl/`, `xmldb/`, `classes/`, `amd/`, `templates/`, terceros (`slim/`, `php-di/`, `mustache/`, `guzzlehttp/`...) | `lib/components.json` define plugintypes y subsistemas |
| `admin/` | Admin UI, `admin/tool/*` (41 plugins), `admin/settings/*.php`, `admin/cli/*` (install, upgrade, cron, purge_caches...), `environment.xml` | |
| `mod/` | 23 módulos de actividad | assign, quiz, forum, workshop, lesson, scorm, lti, data, glossary, h5pactivity, bigbluebuttonbn, subsection, qbank (nuevo) |
| `course/` | Cursos, formatos (`course/format/{topics,weeks,social,singleactivity}`), `course/report` | Editor reactivo (`course/format/amd/src`) |
| `user/`, `group/`, `cohort/`, `enrol/`, `auth/`, `login/` | Identidad, matriculación (13 plugins `enrol`), autenticación (10 plugins) | |
| `grade/` | Libro de calificaciones: `grade/report/*`, `grade/export/*`, `grade/import/*`, `grade/grading/form/{rubric,guide}`, `grade/penalty/duedate` (nuevo) | |
| `question/` | Banco de preguntas: `question/type` (19), `question/bank` (19 qbank plugins), `question/behaviour` (11), `question/format` (7) | |
| `blocks/` | 42 bloques | |
| `theme/` | `boost` (base, Bootstrap 5.3.3) y `classic` (hijo) | |
| `backup/` | Motor backup/restore (`moodle2`) con tasks/steps | 65k LOC |
| `calendar/`, `badges/`, `competency/`, `completion/`, `availability/`, `message/`, `notes/`, `blog/`, `comment/`, `rating/`, `tag/`, `search/`, `analytics/`, `reportbuilder/`, `customfield/`, `communication/`, `contentbank/`, `h5p/`, `payment/`, `sms/`, `ai/`, `privacy/`, `files/`, `cache/`, `webservice/`, `mnet/`, `repository/`, `portfolio/`, `plagiarism/`, `local/`, `report/` | Subsistemas y plugins sectoriales | `local/` está vacío (zona de personalizaciones) |
| `lang/en/` | 81 ficheros de strings del core (idioma fuente) | Otros idiomas vía AMOS/lang packs en `$CFG->dataroot/lang` |
| `pix/`, `media/`, `iplookup/`, `install/`, `error/`, `userpix/`, `help.php` | Recursos y utilidades | |

Scripts de entrada en raíz: `index.php`, `r.php` (router), `file.php`, `pluginfile.php`, `draftfile.php`, `tokenpluginfile.php`, `install.php`, `config-dist.php` (plantilla del `config.php` real, que no se versiona).

## 3. Tipos de plugin (lista completa)

Fuente: `lib/components.json` (clave `plugintypes`) que consume `lib/classes/component.php` (`core\component::fetch_plugintypes()`). Hay **42 tipos** activos + 1 deprecado (`mnetservice` → `mnet/service`). Conteo de plugins en el repo (carpetas con `version.php`):

| Tipo | Ruta | Nº | Ejemplos |
|---|---|---|---|
| `mod` | `mod` | 23 | assign, quiz, forum, lesson, workshop, scorm, lti, h5pactivity, subsection |
| `block` | `blocks` | 42 | myoverview, timeline, calendar_month, html, navigation |
| `tool` | `admin/tool` | 41 | uploaduser, mfa, dataprivacy, lp, oauth2, task, usertours, policy, log |
| `qtype` | `question/type` | 19 | multichoice, truefalse, essay, shortanswer, numerical, ddmarker |
| `qbank` | `question/bank` | 19 | editquestion, history, usage, importquestions, tagquestion |
| `report` | `report` | 20 | log, progress, participation, insights, security |
| `repository` | `repository` | 21 | upload, url, s3, nextcloud, onedrive, googledocs |
| `enrol` | `enrol` | 13 | manual, self, cohort, meta, guest, lti, fee, database, ldap, flatfile |
| `filter` | `filter` | 13 | mathjaxloader, mediaplugin, urltolink, displayh5p |
| `qbehaviour` | `question/behaviour` | 11 | adaptive, interactive, deferredfeedback, immediatefeedback |
| `auth` | `auth` | 10 | manual, email, oauth2, ldap, lti, shibboleth, webservice, none, nologin, db |
| `gradereport` | `grade/report` | 7 | grader, user, overview, singleview, history, outcomes, summary |
| `qformat` | `question/format` | 7 | gift, xml, aiken, missingword, multianswer |
| `availability` | `availability/condition` | 6 | completion, date, grade, group, grouping, profile |
| `customfield` | `customfield/field` | 6 | checkbox, date, number, select, text, textarea |
| `dataformat` | `dataformat` | 6 | csv, excel, html, json, ods, pdf |
| `profilefield` | `user/profile/field` | 6 | checkbox, datetime, menu, social, text, textarea |
| `media` | `media/player` | 5 | videojs, youtube, vimeo, html5audio, html5video |
| `cachestore` | `cache/stores` | 5 | file, redis, apcu, session, static |
| `format` | `course/format` | 4 | topics, weeks, social, singleactivity |
| `gradeexport` | `grade/export` | 4 | ods, txt, xls, xml |
| `message` | `message/output` | 4 | popup, email, airnotifier, sms |
| `aiprovider` | `ai/provider` | 3 | openai, azureai, ollama |
| `gradeimport` | `grade/import` | 3 | csv, direct, xml |
| `portfolio` | `portfolio` | 3 | download, flickr, googledocs |
| `aiplacement` | `ai/placement` | 2 | courseassist, editor |
| `communication` | `communication/provider` | 2 | matrix, customlink |
| `editor` | `lib/editor` | 2 | tiny, textarea (Atto eliminado en 5.0) |
| `fileconverter` | `files/converter` | 2 | unoconv, googledrive |
| `gradingform` | `grade/grading/form` | 2 | rubric, guide |
| `search` | `search/engine` | 2 | simpledb, solr |
| `smsgateway` | `sms/gateway` | 2 | aws, modica |
| `theme` | `theme` | 2 | boost, classic |
| `webservice` | `webservice` | 2 | rest, soap |
| `antivirus`, `calendartype`, `cachelock`, `contenttype`, `gradepenalty`, `h5plib`, `mlbackend`, `paygw` | varios | 1 c/u | clamav, gregorian, file, h5p, duedate, v128, python, paypal |
| `coursereport`, `plagiarism`, `local` | `course/report`, `plagiarism`, `local` | 0 | puntos de extensión vacíos (no hay plugins empaquetados) |

Total ≈ **327 plugins** de tipos raíz + los **subplugins** (assignsubmission/assignfeedback, quizaccess, quiz reports, workshopform/allocation/eval, datafield/datapreset, ltisource/ltiservice, logstore, mfa `factor`, tiny plugins, bbbext, booktool, scormreport, forumreport), hasta ~400 directorios con `version.php` (fuera de `lib/` y tests: `find . -name version.php` = 399).

### Subplugins
Declarados en `db/subplugins.json` del plugin padre. Los **padres que admiten subplugins** están fijados en `core\component::$supportsubplugins = ['mod','editor','tool','local']`. Ejemplos reales:

```json
// mod/assign/db/subplugins.json
{"plugintypes": {"assignsubmission": "mod/assign/submission", "assignfeedback": "mod/assign/feedback"}}
// mod/quiz/db/subplugins.json
{"plugintypes": {"quiz": "mod/quiz/report", "quizaccess": "mod/quiz/accessrule"}}
```
En 5.0 se retiró `subplugins.php` (solo JSON) y se admite la clave `subplugintypes` con rutas relativas al plugin (ver `UPGRADING.md` sección 5.0, MDL-83705).

## 4. Convención de componente "frankenstyle"

`{tipo}_{nombre}` en minúsculas sin guiones bajos extra en el nombre: `mod_forum`, `block_myoverview`, `tool_task`, `auth_oauth2`, `theme_boost`, `qtype_essay`. El **core** se llama `core` y sus subsistemas `core_{subsistema}` (`core_course`, `core_user`; lista en `lib/components.json` → `subsystems`, ~50 con ruta real: `course`, `grades`→`grade`, `files`, `message`, `question`, `badges`, `competency`, `privacy`, `reportbuilder`, `ai`, `sms`, `payment`...).

Se propaga a **todo**:

| Dónde | Patrón | Ejemplo |
|---|---|---|
| Namespace PHP (autoload PSR-4 desde `classes/`) | `{componente}\{subnamespace}\clase` | `mod_forum\task\cron_task` → `mod/forum/classes/task/cron_task.php` |
| Autoload (`core\component::classloader`) | también soporta clases sin namespace `{componente}_{...}` | `mod_forum_observer` (legacy) |
| Strings | `get_string('id', 'mod_forum')` (alias `forum` para mod) | `mod/forum/lang/en/forum.php` |
| Capabilities | `{tipo}/{nombre}:{accion}` | `mod/forum:viewdiscussion` |
| Config | tabla `config_plugins` (`plugin`,`name`,`value`) | `get_config('mod_forum','displaymode')` |
| Plantillas | `{componente}/{plantilla}` | `core/select_menu`, `mod_forum/discussion_list` |
| JS AMD | `{componente}/{modulo}` | `core/ajax`, `core_course/...` |
| Eventos | `\{componente}\event\{nombre}` | `\mod_forum\event\discussion_created` |
| Tablas | **sin** prefijo de componente obligatorio, por convención `{plugin}_{tabla}` | `forum`, `forum_discussions`, `forum_posts` |
| Web services | `{componente}_{funcion}` | `core_auth_confirm_user` |

El mapa componente→directorio está cacheado en `$CFG->cachedir/core_component.php` (`core\component::init()`, `is_cache_valid()` compara versión del core); se resetea con `purge_caches`.

## 5. Anatomía de un plugin (ejemplo real: `mod/forum`)

```
mod/forum/
  version.php            // $plugin->version=2025041401; ->requires=2025040800; ->component='mod_forum'
  lib.php                // callbacks legacy: forum_add_instance/update/delete, forum_supports(), forum_pluginfile()
  locallib.php           // helpers internos (no se carga siempre)
  settings.php           // admin_setting_* (solo se ejecuta con $ADMIN->fulltree)
  mod_form.php           // formulario moodleform de edición de la instancia
  view.php, index.php    // scripts de entrada "legacy"
  externallib.php        // legacy external API (también hay classes/external/)
  db/
    install.xml          // esquema XMLDB (10 tablas)
    upgrade.php          // xmldb_forum_upgrade($oldversion)
    access.php           // $capabilities (definición RBAC + archetypes)
    services.php         // $functions (web services) y $services
    events.php           // $observers (observadores de eventos)
    hooks.php            // $callbacks (listeners de Hooks API, PSR-14)
    caches.php           // $definitions de MUC
    tasks.php            // $tasks (scheduled tasks con cron-spec)
    messages.php, log.php, tag.php, subplugins.json, messageinbound_handlers.php
  classes/               // PSR-4: event/, task/, privacy/provider.php, output/, form/, local/, search/, analytics/, completion/, grades/, plugininfo/
  templates/             // Mustache (*.mustache) — 52 en forum
  amd/src/               // módulos ES6 → amd/build (minificados)
  lang/en/forum.php      // strings
  backup/moodle2/        // backup_/restore_ tasks y steps
  tests/                 // phpunit + behat + generators
  pix/, styles.css, rsslib.php...
```

Ficheros estándar y qué hace cada uno (conteo en el repo, excl. tests):

| Fichero | Rol | Nº aprox. en repo |
|---|---|---|
| `version.php` | Versión (YYYYMMDDXX), `requires`, `component`, `dependencies`, `supported`, `maturity` | ~400 |
| `db/install.xml` | Tablas XMLDB | 84 ficheros / 488 tablas |
| `db/upgrade.php` | Migraciones por saltos de versión | |
| `db/access.php` | Capabilities | 175 |
| `db/services.php` | Definición de funciones externas (WS + AJAX) | 68 ficheros, **754** funciones |
| `db/events.php` | Observers legacy | 30 |
| `db/hooks.php` | Listeners Hooks API | 19 |
| `db/caches.php` | Definiciones MUC | 22 ficheros (102 definiciones) |
| `db/tasks.php` | Tareas programadas | 43 |
| `classes/privacy/provider.php` | GDPR | ~470 (incluye subplugins y subsistemas) |
| `classes/event/*.php` | Clases de evento | 628 |
| `templates/*.mustache` | Plantillas | ~1270 |
| `amd/src/*.js` | JS AMD | ~840 |

### `version.php` y dependencias
`core\plugin_manager` (`lib/classes/plugin_manager.php`) lee `version.php` (con `$plugin`, ya no `$module`), calcula estado (`STATUS_*`), comprueba `dependencies` (componente→versión o `ANY_VERSION`), compatibilidad con `$branch`, `supported`/`incompatible`. Cada tipo tiene una clase `core\plugininfo\{tipo}` (49 en `lib/classes/plugininfo/`) que define habilitar/deshabilitar, páginas de gestión y desinstalación.

### Callbacks de `lib.php`
Convención legacy: `{componente}_{callback}()` descubierta por `get_plugins_with_function('callback','lib.php')` / `component_callback()`. Ejemplos reales de `mod/forum/lib.php`: `forum_supports($feature)` (feature flags `FEATURE_GROUPS`, `FEATURE_GRADE_HAS_GRADE`, `FEATURE_BACKUP_MOODLE2`...), `forum_add_instance`, `forum_pluginfile`, `mod_forum_inplace_editable`, `mod_forum_core_calendar_provide_event_action`. En 4.3+ muchos se migraron a **hooks** (`#[replaces_callbacks('after_config')]` en `core\hook\after_config`).

## 6. Tipos de actividad vs. API común
Todo `mod` debe aportar `{mod}_add_instance`, `_update_instance`, `_delete_instance`, `_supports`; tablas con `course` + `name` + `intro`/`introformat`; fila en `course_modules` (cmid) y `modules`; contexto `CONTEXT_MODULE`; contexto de archivos por `component`+`filearea`+`itemid` en tabla `files` (almacén por SHA1 en `$CFG->dataroot/filedir`). Es el modelo que cualquier plataforma LMS reproduce: ver [[moodle-contextos-roles-capabilities]] y [[moodle-curso-modelo-datos-y-formatos]].

## 7. Dimensionamiento (medido sobre este checkout)

| Métrica | Valor |
|---|---|
| Tablas XMLDB (`<TABLE ` en `*/db/install.xml`, 84 ficheros) | **488** (core `lib/db/install.xml` = 257; resto en plugins) |
| Plugins empaquetados (tipos raíz) | 327 (+ subplugins ≈ 400 `version.php`) |
| PHP no-test (sin `lang/`, `lib/` profundo) | ≈ 1,5 M LOC; tests PHP ≈ 0,6 M LOC |
| JS fuente AMD (`amd/src`) | ≈ 323 k LOC; YUI heredado (`yui/src`) ≈ 21 k LOC |
| Plantillas Mustache | ≈ 84 k LOC (~1270 ficheros) |
| SCSS en `theme/` | ≈ 37 k LOC |
| Strings en `lang/en/` core | 81 ficheros ≈ 17,9 k líneas |
| Eventos, funciones WS, hooks | 628 clases evento, 754 funciones externas, 63 clases de hook |
| Terceros en `lib/thirdpartylibs.xml` | 82 librerías |

LOC PHP no-test por componente (aprox.):

| Componente | LOC | Componente | LOC |
|---|---|---|---|
| `mod/` | 401 k | `admin/` (incl. tools) | 193 k |
| `lib/*.php` (legacy libs) | 105 k | `lib/classes` | 139 k |
| `question/` | 93 k | `backup/` | 65 k |
| `course/` | 58 k | `grade/` | 54 k |
| `enrol/` | 43 k | `blocks/` | 28 k |
| `repository/` | 27 k | `user/` | 24 k |
| `reportbuilder/` | 24 k | `competency/` | 21 k |
| `calendar/` | 20 k | `report/` | 19 k |
| `badges/` | 19 k | `h5p/` | 17 k |
| `cache/` | 17 k | `message/` | 16 k |
| `auth/` | 14 k | `analytics/` | 13 k |
| `ai/` | 12 k | `search/` | 11 k |

Módulos mayores: `mod/assign` 58 k, `mod/quiz` 57 k, `mod/forum` 43 k, `mod/workshop` 31 k, `mod/data` 27 k, `mod/lesson` 26 k, `mod/lti` 25 k, `mod/scorm` 21 k. `lib/dml/moodle_database.php` 3 052 líneas; `lib/adminlib.php` 11 867 líneas (102 clases `admin_*`); `lib/setup.php` 1 213 líneas.

## 8. Requisitos de plataforma (Moodle 5.0)

Fuente: `admin/environment.xml` (bloque `<MOODLE version="5.0" requires="4.2.3">`), `composer.json`, `package.json`.

| Requisito | Valor |
|---|---|
| PHP | `>= 8.2.0` (`composer.json`: `"php": ">=8.2.0"`) |
| Extensiones obligatorias | iconv, mbstring, curl, openssl, ctype, zip, zlib, gd, simplexml, spl, pcre, dom, xml, xmlreader, intl, json, hash, fileinfo, sodium |
| Opcionales | tokenizer, soap, exif; drivers `mysqli`/`pgsql`/`sqlsrv` según BD |
| BD soportadas | PostgreSQL ≥ 14, MySQL ≥ 8.4, MariaDB ≥ 10.11, MS SQL Server ≥ 14.0 (2017), Aurora MySQL 8.0. **Oracle eliminado en 5.0** (`UPGRADING.md`) |
| Drivers DML | `pgsql`, `mariadb`, `mysqli`, `auroramysql`, `sqlsrv` (`lib/dml/*_native_moodle_database.php`) |
| Node (build front) | `>=22.11.0 <23`; Grunt, Babel 7.17, Rollup, Sass, ESLint, stylelint |
| Cron | CLI `admin/cli/cron.php` cada minuto |
| Almacenamiento | `$CFG->dataroot` (filedir, cache, localcache, temp, sessions, lang) — compartido en clúster; `localcachedir` por nodo |
| Cachés externas opcionales | Redis (cachestore y sesiones), APCu, Memcached (sesiones) |

## 9. Novedades arquitectónicas 5.0 respecto a 4.x

Extraído de `UPGRADING.md` (secciones 5.0 … 5.0.10), `lib/classes/router*`, `lib/components.json`:

| Novedad | Evidencia |
|---|---|
| **Router Slim 4 + OpenAPI** (`r.php`, REST v2 `/api/rest/v2`), atributo `#[route]`, validación de request/response por esquemas | `lib/classes/router.php`, `lib/classes/router/*`, `lib/classes/route/api/templates.php`, `user/classes/route/api/preferences.php` → ver [[moodle-bootstrap-routing-di]] |
| **DI con PHP-DI** (`core\di`) y hook `di_configuration` | `lib/classes/di.php` |
| **Hooks API PSR-14** consolidada (63 clases de hook, `#[tags]`, `#[label]`, `#[replaces_callbacks]`); cache de hooks en localcache no MUC | `lib/classes/hook/*`, `UPGRADING.md` |
| `core\param` pasa a **enum PHP 8.1** (`param::ALPHA`, `param::RAW`) con atributo `param_clientside_regex` | `lib/classes/param.php` |
| `core\clock` (PSR-20) inyectable | `lib/classes/clock.php`, `system_clock.php` |
| **Subsistema IA**: `core_ai` + plugins `aiprovider` (openai, azureai, ollama) y `aiplacement` (courseassist, editor) | `ai/classes/manager.php`, `lib/components.json` |
| `sms` (gateways aws/modica), `communication` (matrix), `payment` (paygw), `gradepenalty` (duedate) | subsistemas nuevos en `components.json` |
| **Subsections** (`mod_subsection`) y editor de curso reactivo (`format` con "componentes"; JS YUI de edición **deprecado**, retirada en 6.0) | `UPGRADING.md` (core_courseformat), `mod/subsection/` |
| **Bootstrap 5.3.3** en Boost | `theme/boost/thirdpartylibs.xml` |
| Eliminados: **Atto**, auth CAS (a repo externo), auth_mnet, block_mnet_hosts, Oracle, `subplugins.php`, módulos chat y survey (de admin presets) | `UPGRADING.md` |
| Analytics deshabilitado por defecto en instalaciones nuevas | `UPGRADING.md` |
| Terminología `slave→replica` en DML (`moodle_read_replica_trait`) | `lib/dml/` |
| Upgrade notes por fichero (`.upgradenotes/`, `grunt upgradenotes`) en vez de `upgrade.txt` | `.grunt/upgradenotes.mjs`, `UPGRADING.md` |
| `{user_preferences}.value` pasa de CHAR a TEXT (cambia cómo consultar) | `UPGRADING.md` 5.0 core/Changed |

## Lecciones para la nueva plataforma

- **Copiar la modularidad, no el mecanismo**: en Spring Boot usar *módulos Maven/Gradle por bounded context* (`course`, `enrol`, `assessment`, `grading`, `messaging`, `files`) con APIs públicas y eventos de dominio, en vez de plugins dinámicos por directorio; reservar un SPI (`ServiceLoader`/Spring `@ConditionalOnProperty`) solo para puntos realmente extensibles (proveedores de auth, de IA, almacenes de ficheros, gateways SMS).
- **Mantener la taxonomía de dominio**: Moodle demuestra que los puntos de variación reales de un LMS son `auth`, `enrol`, `mod` (tipos de actividad), `qtype`, `gradereport/export/import`, `format` (organización de curso), `message output`, `repository`, `filter`. Modelarlos como interfaces/estrategias con tabla de configuración (`plugin_config`).
- **Evitar los globales y la "tabla de configuración clave-valor sin tipos"**: reemplazar `$CFG/$USER/$PAGE` por contexto de petición inyectado (`@RequestScope`, `SecurityContext`) y configuración tipada (`@ConfigurationProperties` + tabla `config_plugins(plugin,name,value)` solo para ajustes administrables en caliente).
- **Un solo esquema versionado**: Moodle tiene 488 tablas porque cada plugin trae las suyas. Con Flyway/Liquibase, un esquema por módulo (`course.*`, `assessment.*`) en el mismo PostgreSQL con migraciones por módulo da el mismo aislamiento sin XMLDB.
- **Adoptar desde el día 1 lo que Moodle tardó 20 años en añadir**: DI, enrutado declarativo con OpenAPI (Moodle 5: `#[route]` + esquemas) → en Spring `springdoc-openapi` + validación Bean Validation; eventos tipados (PSR-14 hooks ≈ `ApplicationEventPublisher`); reloj inyectable (`java.time.Clock`); enums tipados en lugar de `PARAM_*` strings.
- **Evitar el monolito de 750+ funciones WS en `services.php`**: exponer una API REST versionada (`/api/v1`) generada desde controladores + DTOs, con tokens JWT/OAuth2 en lugar de sesión+cookie; mantener el patrón "una definición declarativa de operación → doc + validación" (`external_api`) vía OpenAPI.
- **Dimensionar con realismo**: el alcance funcional completo de Moodle son ~1,5 M LOC PHP, ~400 plugins y 488 tablas; el MVP debe elegir qué subsistemas replicar (usuarios/roles/cursos/matrícula/actividades básicas/calificaciones/mensajería/archivos) y dejar fuera `mnet`, `portfolio`, `plagiarism`, SCORM, etc.
- **Mapa Next.js**: Moodle renderiza en servidor con Mustache/Boost; en Next.js el equivalente de `templates/` + `renderer` son componentes React/Server Components, y el "theme" es un design system (Tailwind/shadcn) con tokens en vez de SCSS parametrizable.

## Rutas clave en el código

- `lib/components.json` — lista de plugintypes y subsistemas
- `lib/classes/component.php` — `core\component` (autoload PSR-4, mapas de plugins, `$supportsubplugins`)
- `lib/classes/plugin_manager.php`, `lib/classes/plugininfo/*.php` — gestión de plugins
- `version.php` — versión del core (`2025041411.00`, release 5.0.11)
- `admin/environment.xml`, `lib/environmentlib.php` — requisitos de entorno
- `composer.json`, `package.json` — dependencias PHP/Node
- `mod/forum/` — plugin de referencia (todos los ficheros estándar)
- `mod/assign/db/subplugins.json`, `mod/quiz/db/subplugins.json` — subplugins
- `UPGRADING.md`, `lib/UPGRADING.md`, `.upgradenotes/` — notas de cambios por versión
- `config-dist.php` — plantilla de configuración
