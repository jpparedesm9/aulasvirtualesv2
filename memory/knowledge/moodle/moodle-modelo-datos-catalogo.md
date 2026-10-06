---
tipo: conocimiento
estado: vigente
fecha: 2026-10-06
tags: [moodle, moodle5, modelo-datos, xmldb, postgresql]
---

# Moodle 5.0 - Catalogo del modelo de datos

Parte del mapa [[moodle-00-mapa]]. Complementa [[moodle-datos-dml-xmldb-upgrade]], [[moodle-contextos-roles-capabilities]], [[moodle-matricula-enrol]], [[moodle-banco-preguntas]], [[moodle-arquitectura-core]], [[moodle-operacion-despliegue]], [[moodle-seguridad-privacidad]] y [[moodle-mapa-conceptos-glosario]].

> [!info] Metodo
> Cifras obtenidas parseando **todos** los `db/install.xml` de la rama `MOODLE_500_STABLE` (v5.0.11, `version.php`: `$version = 2025041411.00`, `$branch = '500'`), excluyendo `tests/` y `node_modules/`. Un script Python (`xml.etree`) recorrio 83 ficheros XMLDB.

## 1. Cifras globales

| Metrica | Valor |
|---|---|
| Ficheros `install.xml` (componentes con esquema) | **83** |
| Tablas | **487** |
| Campos | 4 431 (media ~9 por tabla; max `user`=48, `bigbluebuttonbn`=46, `quiz`=43, `lesson`=42, `scorm`=41) |
| Claves `primary` | 487 (486 con `id` SEQUENCE; todas las tablas menos una usan `id` autoincremental) |
| Claves `foreign` | 577 |
| Claves `foreign-unique` | 20 |
| Claves `unique` | 52 |
| Indices explicitos (`<INDEX>`) | 450 (ademas de los que se derivan de cada `foreign`) |
| Tipos de campo | `int` 3 053 (69 %), `char` 802, `text` 470, `number` 100 (decimal), `float` 6 |
| Tablas `*_history` | 7 (`grade_items_history`, `grade_grades_history`, `grade_categories_history`, `grade_outcomes_history`, `scale_history`, ...) |

### Tablas por tipo de componente

| Tipo | Tablas | Comentario |
|---|---|---|
| `lib/` (core, un unico `lib/db/install.xml`) | **257** | Todos los subsistemas del nucleo viven en UN solo XML (`lib/db/install.xml`, `VERSION="20251208"`) |
| `mod/` (23 actividades + subplugins) | 128 | actividades y sus subplugins (assign submission/feedback, quiz accessrule, workshop form...) |
| `admin/tool/` | 38 | brickfield 10, dataprivacy 10, monitor 4, policy 3, mfa 3 |
| `question/` (qtypes) | 25 | `question/type/calculated` 5, `numerical` 3, `ddmarker` 3... |
| `enrol/` | 17 | `enrol/lti` 15 (!) |
| `grade/` (grading forms, rubric, guide) | 7 | |
| `message/output/`, `communication/`, `blocks/`, `auth/`, `repository/`, `search/`, `payment/` | 4+2+3+2+1+1+1 | |

Mayores componentes no-core (tablas): `mod/scorm` 13, `mod/forum` 10, `mod/lti` 9, `mod/quiz` 9, `mod/feedback` 8, `mod/lesson` 8, `mod/wiki` 7, `mod/assign` 7, `mod/glossary` 6, `mod/workshop` 5, `mod/data` 4.

### Los 257 del core, agrupados por prefijo (lib/db/install.xml)

| Prefijo | N | Tablas / proposito |
|---|---|---|
| `competency*` | 17 | marcos, competencias, planes, evidencias, `competency_usercomp`, `competency_usercompcourse`, plantillas |
| `question*` | 15 | banco de preguntas (ver 3.4) |
| `badge*` | 14 | insignias, criterios, emitidas (`badge_issued`), backpacks, endosos |
| `course*` | 14 | `course`, `course_categories`, `course_sections`, `course_modules`, `course_modules_completion`, `course_completions`, `course_completion_criteria`, `course_format_options`, `course_request`, `course_published`, `course_modules_viewed` |
| `grade*` | 13 | `grade_items`, `grade_grades`, `grade_categories`, `grade_letters`, `grade_outcomes*`, `grade_settings`, `*_history`, `grade_import_*` |
| `message*` | 11 | conversaciones modernas: `message_conversations`, `message_conversation_members`, `messages`, `message_contacts`, `message_processors`, `message_providers`, `message_user_actions` |
| `mnet*` | 11 | federacion Moodle Networking (legado) |
| `user*` | 11 | `user`, `user_enrolments`, `user_preferences`, `user_info_field/category/data` (campos de perfil), `user_lastaccess`, `user_devices`, `user_password_history`, `user_password_resets`, `user_private_key` |
| `analytics*` | 9 | modelos de prediccion (learning analytics) |
| `role*` | 9 | `role`, `role_assignments`, `role_capabilities`, `role_allow_assign/override/switch/view`, `role_context_levels`, `role_names` |
| `adminpresets*` | 8 | presets de configuracion |
| `ai*` | 7 | **nuevo (4.5/5.0)**: `ai_providers`, `ai_action_register`, `ai_policy_register`, `ai_action_generate_text`, `..._summarise_text`, `..._explain_text`, `..._generate_image` |
| `oauth2*` | 6 | emisores, endpoints, tokens, mapeo de campos |
| `reportbuilder*` | 6 | Report builder (informes personalizados): report, column, filter, audience, schedule |
| `stats*` | 6 | `stats_daily/weekly/monthly`, `stats_user_*` |
| `external*` | 5 | `external_services`, `external_functions`, `external_tokens` (web services) |
| `h5p*` | 5, `portfolio*` 5, `tag*` 5 | |
| `backup*`, `block*`, `config*`, `customfield*`, `events*`, `grading*`, `log*`, `repository*`, `task*`, `messageinbound*` | 3 c/u | |
| resto (1-2) | | `cohort`, `cohort_members`, `groups`, `groups_members`, `groupings`, `groupings_groups`, `enrol`, `files`, `files_reference`, `context`, `context_temp`, `capabilities`, `modules`, `sessions`, `event`, `event_subscriptions`, `notifications`, `post` (blog), `comments`, `rating`, `scale`, `favourite`, `filter_active`, `filter_config`, `lock_db`, `cache_flags`, `cache_filters`, `license`, `payment_accounts`, `payment_gateways`, `payments`, `sms_gateways`, `sms_messages`, `communication`, `communication_user`, `contentbank_content`, `xapi_states`, `stored_progress`, `my_pages`, `registration_hubs`, `infected_files`, `upgrade_log`, `profiling`, `search_index_requests`, `moodlenet_share_progress`, `file_conversion` |

> [!tip] Lectura para la nueva plataforma
> Moodle tiene 487 tablas porque absorbe LMS + federacion + analitica + portafolio + mensajeria + pagos. Un MVP razonable necesita ~60-80 tablas (ver "Lecciones").

## 2. Convenciones del modelo (verificadas)

| Convencion | Evidencia |
|---|---|
| **PK `id` autoincremental** en 486/487 tablas. En XMLDB `TYPE="int" LENGTH="10" SEQUENCE="true"`; el generador SQL de PostgreSQL (`lib/ddl/postgres_sql_generator.php`, `getTypeSQL`) mapea `int` con LENGTH > 9 a `BIGINT` (si <=9 `INTEGER`, <=4 `SMALLINT`). Es decir, ids `BIGSERIAL` en PG. | `lib/ddl/postgres_sql_generator.php` L148-157 |
| **Tiempos como epoch `int`** (segundos UTC): `timecreated` en 164 tablas, `timemodified` en 172, `usermodified` en 56. Sin tipos fecha de BD. Otros: `timestart/timeend`, `timeopen/timeclose`, `duedate`. | install.xml |
| **Prefijo de tabla** configurable `$CFG->prefix = 'mdl_'` (`config-dist.php`). En XMLDB las tablas se escriben sin prefijo; en SQL se usa `{tabla}`. | `config-dist.php` L47 |
| **`course` / `courseid` denormalizado** en 90 tablas (37 `course`, 53 `courseid`): actividades (`quiz.course`, `assign.course`, `forum.course`), `grade_items.courseid`, `groups.courseid`, `enrol.courseid`, `logstore_standard_log.courseid`. Acelera filtros y backup. | conv.py |
| **FK logicas `*id`**: `userid` en 135 tablas, `contextid` en 48. | |
| **Tablas polimorficas** `component` + `itemid` (+`contextid`): 40 tablas con `component`, 16 con el par `component+itemid` (`role_assignments`, `groups_members`, `course_sections.component/itemid` para subsecciones, `tag_instance`, `files`: `component, filearea, itemid`, `question_references`: `component, questionarea, itemid`, `message_conversations`). | |
| **Contexto** como arbol materializado: `context(contextlevel, instanceid, path, depth, locked)`; `path` tipo `/1/3/17/45`. Niveles `CONTEXT_SYSTEM=10, USER=30, COURSECAT=40, COURSE=50, MODULE=70, BLOCK=80` (`lib/accesslib.php`). | `lib/accesslib.php` L122-136 |
| **Texto con formato**: pares `campo` + `campoformat` (106 tablas): `FORMAT_MOODLE=0, HTML=1, PLAIN=2, MARKDOWN=4`; mas `*trust` (`messagetrust`, `fullmessagetrust`). | |
| **Campos "custom" genericos**: `enrol.customint1..8, customchar1..3, customdec1..2, customtext1..4`, para que cada plugin de matricula reutilice columnas. | `lib/db/install.xml` tabla `enrol` |
| **Ordenacion** `sortorder` (39 tablas) y **jerarquia** con `parent` + `path` + `depth` (`course_categories`, `competency`, `context`, `question_categories`). | |
| **Visibilidad** `visible` + `visibleold` (visibilidad previa al ocultar el padre); `deleted`/`suspended` en `user` (borrado logico: `user.deleted=1`, nunca DELETE fisico). | |
| **Version/revision de cache**: `course.cacherev` (invalida `coursemodinfo`), `grade_items.needsupdate` (regrade pendiente), `course_completions.reaggregate`. | |
| **Auditoria**: tablas `*_history` (7) y `config_log`, `logstore_standard_log`, `upgrade_log`. | |
| **JSON-en-text** (25 tablas con `data/config/configdata/settings/other/customdata`): `logstore_standard_log.other`, `task_adhoc.customdata`, `block_instances.configdata`, `course_modules.availability` (condiciones de acceso JSON), `course_sections.availability`, `event`, `reportbuilder_report.conditiondata`... Es JSON serializado como `text`, no `jsonb`. | |

### 2.1 Claves foraneas: declaradas pero NO aplicadas

El XMLDB declara 577 `KEY TYPE="foreign"` con `REFTABLE`/`REFFIELDS`, pero **Moodle no crea FOREIGN KEY constraints en la BD**. Verificado:

- `lib/ddl/sql_generator.php` L88: `public $foreign_keys = false;` ("True if the generator builds foreign keys").
- `lib/ddl/database_manager.php` L248: comentario explicito "note that Moodle, for now, shouldn't have any FOREIGN KEY for now, but indexes".
- `sql_generator.php` L365-390: para una clave `foreign` solo se emite `CREATE INDEX` (no unica); para `foreign-unique` e `unique`, indice UNIQUE.
- Consecuencia: la integridad referencial la mantiene **el codigo PHP** (p.ej. `delete_course()`, `delete_user()` en `lib/moodlelib.php`, `context_helper::delete_instance`, observers de eventos, tareas de limpieza `context_cleanup_task`, `\core\task\*cleanup*`). Es habitual encontrar huerfanos; hay CLIs para repararlos: `admin/cli/fix_orphaned_calendar_events.php`, `fix_orphaned_question_categories.php`, `fix_deleted_users.php`, `fix_course_sequence.php`, `check_database_schema.php`.
- Tambien existen "claves foraneas" no declaradas (p.ej. `course_modules_completion.coursemoduleid`, `course_completions.userid` no llevan `<KEY foreign>`; solo indice).

> [!warning] Anti-patron a NO replicar
> Sin FKs reales: huerfanos, borrados en cascada hechos a mano en PHP, y tareas de limpieza. En PostgreSQL deberiamos declarar FK reales con `ON DELETE` explicito (ver Lecciones).

### 2.2 Compatibilidad multi-BD condiciona el modelo

Moodle soporta cinco motores (`lib/dml/`: `pgsql_native`, `mariadb_native`, `mysqli_native`, `auroramysql_native`, `sqlsrv_native`). Efectos en el modelo:

- Solo tipos minimos (`int`, `char` max 1333, `text`, `number`, `float`) -> sin `jsonb`, `array`, `uuid`, `timestamptz`, `enum`.
- `char` limitado (p.ej. `course.fullname` 1333 por limite de indice de SQL Server/Oracle antiguo), sin NOT NULL en cadenas vacias (Oracle legacy tratado como `''`; todavia se evita NULL en `char`).
- Comparaciones de texto con helpers (`$DB->sql_like()`, `sql_concat()`, `sql_equal()`), paginacion con `limitfrom/limitnum`, y `get_in_or_equal()` para `IN (...)` (`lib/dml/moodle_database.php`).
- `idnumber`, `shortname` son cadenas con indices parciales; unicidad por aplicacion mas que por constraint.

## 3. Tablas nucleo por dominio

### 3.1 Identidad, acceso y matricula

| Tabla | Proposito / campos clave |
|---|---|
| `user` | 48 columnas: `auth` (plugin de autenticacion), `confirmed`, `deleted`, `suspended`, `mnethostid`+`username` UNIQUE, `password` (hash), `idnumber`, nombres (`firstname, lastname, middlename, alternatename`, fonetico), `lang`, `timezone` (`99`=servidor), `calendartype`, `theme`, `firstaccess/lastaccess/lastlogin/currentlogin`, `lastip`, `secret`, `picture`, preferencias de correo (`maildisplay`, `maildigest`, `emailstop`). Indices en `username`, `email`, `idnumber`, `auth`, `deleted`, `lastaccess`... |
| `user_info_field/category/data` | campos de perfil personalizados (EAV) |
| `user_preferences` | clave-valor por usuario (`userid, name, value`) |
| `user_lastaccess` | ultimo acceso por curso (`userid, courseid, timeaccess`) |
| `cohort`, `cohort_members` | "grupos de sitio" (por `contextid`) |
| `role`, `capabilities`, `role_capabilities`, `role_assignments`, `role_context_levels`, `role_allow_*` | RBAC por contexto: `role_capabilities(roleid, contextid, capability, permission in {1,-1,-1000})` permite overrides en cualquier contexto; `role_assignments(roleid, contextid, userid, component, itemid)` |
| `context`, `context_temp` | arbol de contextos (path materializado) |
| `enrol` | instancia de metodo de matricula por curso (`enrol`=plugin: manual, self, guest, cohort, meta, database, ldap, lti, paypal, fee...; `courseid`, `status`, `roleid`, `enrolperiod`, `customint*`) |
| `user_enrolments` | **matricula**: `enrolid, userid, status, timestart, timeend`; UNIQUE(`enrolid, userid`) |
| `groups`, `groups_members`, `groupings`, `groupings_groups` | grupos de curso y agrupaciones |
| `sessions` | sesion en BD (`sid`, `userid`, `sessdata`, `state`, `firstip/lastip`) |
| `external_tokens/services/functions` | tokens API / servicios web (ver [[moodle-webservices-api-externa]]) |
| `user_private_key` | claves para scripts (iCal, RSS, "login via token") |
| `oauth2_*` | issuers OIDC/OAuth2 |

### 3.2 Contenido: sitio -> categoria -> curso -> seccion -> actividad

| Tabla | Proposito |
|---|---|
| `course_categories` | arbol con `parent`, `path`, `depth`, `sortorder`, `coursecount` |
| `course` | 36 columnas: `category`, `fullname`, `shortname`, `idnumber`, `format` (`topics`/`weeks`/`social`/`singleactivity`), `startdate/enddate`, `visible`, `groupmode`, `lang`, `theme`, `enablecompletion`, `cacherev`, `originalcourseid`. |
| `course_format_options` | opciones por formato (`courseid, format, sectionid, name, value`) |
| `course_sections` | `course, section(num), name, summary, sequence (CSV de cmids!), visible, availability(JSON), component+itemid (subseccion delegada)`; UNIQUE(`course, section`) |
| `modules` | tipos de actividad instalados (`name`=quiz, assign, forum...) |
| `course_modules` | **instancia generica de actividad en un curso**: `course, module (FK modules), instance (id en tabla del plugin: quiz.id etc.), section, visible, groupmode, groupingid, completion*, availability (JSON), deletioninprogress, idnumber` |
| tabla del plugin (`quiz`, `assign`, `forum`, `page`, `url`...) | configuracion especifica; PK propia; `course` denormalizado; enlace polimorfico desde `course_modules.instance` |
| `files`, `files_reference` | metadatos de ficheros; contenido en `moodledata/filedir` direccionado por SHA1 (`contenthash`); `component, filearea, itemid, contextid, filepath, filename` |
| `tag`, `tag_instance`, `tag_area`, `tag_coll` | etiquetado polimorfico |
| `comments`, `rating`, `favourite`, `post` (blog), `contentbank_content` | transversales polimorficos |
| `block_instances`, `block_positions`, `my_pages` | bloques y paginas de dashboard |
| `customfield_*` | campos personalizados (curso, grupo, ...) |

> [!warning] Anti-patron: `course_sections.sequence`
> Orden de actividades guardado como cadena CSV de `cmid` en la seccion (`sequence`). Requiere `fix_course_sequence.php` cuando se corrompe. Usar tabla `position` o `ORDER BY position`.

### 3.3 Evaluacion y calificaciones

| Tabla | Proposito |
|---|---|
| `grade_categories` | arbol de categorias del libro de calificaciones (`parent`, `path`, `aggregation`, `keephigh/droplow`) |
| `grade_items` | columnas del gradebook: `courseid, categoryid, itemtype (course/category/mod/manual), itemmodule, iteminstance, itemnumber, grademax/min, gradepass, scaleid, outcomeid, calculation, needsupdate, weightoverride, aggregationcoef` |
| `grade_grades` | nota por (`itemid`, `userid`) UNIQUE: `rawgrade` (de la actividad), `finalgrade` (tras agregacion/override), `overridden`, `excluded`, `hidden`, `locked`, `feedback` |
| `grade_letters`, `scale`, `grade_outcomes*`, `grade_settings` | escalas y letras |
| `*_history` | historial de cambios |
| `grading_areas/definitions/instances` + `gradingform_rubric_*`, `gradingform_guide_*` | metodos de calificacion avanzada (rubricas, guias) |
| `course_completions`, `course_completion_criteria`, `course_completion_crit_compl`, `course_modules_completion` | finalizacion de curso/actividad |
| `badge*`, `competency*` | insignias y competencias |

### 3.4 Quiz, banco de preguntas, tareas, foros

```
question_categories (contextid, parent)
   -> question_bank_entries (questioncategoryid, idnumber, ownerid, nextversion)
        -> question_versions (questionbankentryid, version, questionid, status)
             -> question (qtype, questiontext, defaultmark...)
                  -> question_answers, question_hints, qtype_*_options
question_references (usingcontextid, component, questionarea, itemid, questionbankentryid, version)   # "esta actividad usa esta entrada/version"
question_set_references (...filtercondition JSON...)                                              # preguntas aleatorias
quiz -> quiz_slots(slot, page, maxmark) / quiz_sections / quiz_attempts(uniqueid -> question_usages)
question_usages -> question_attempts(slot, questionid, maxmark...) -> question_attempt_steps(sequencenumber, state, fraction) -> question_attempt_step_data(name, value)
```

- Banco versionado desde 4.0 (entrada + versiones). En **5.0** el banco puede vivir en un modulo de curso `mod/qbank` (`mod/qbank/` existe; `config-dist.php`: `$CFG->corequestion_defaultqbankmod = 'qbank'`), es decir las preguntas pertenecen a un contexto de modulo y no a curso. `question_bank_entries.nextversion` (5.0.5) evita reutilizar numeros de version.
- `question_attempt_steps` implementa **event sourcing** del intento (cada interaccion es un paso inmutable; el estado se reconstruye reproduciendolo) -> `question_attempt_step_data` es EAV (`name,value`).
- **assign**: `assign` (config) + `assign_submission` (`assignment, userid, groupid, attemptnumber, latest, status`) + `assign_grades` + `assign_plugin_config` + `assign_user_flags` + `assign_user_mapping` + `assign_overrides`; los tipos de entrega/feedback son subplugins con sus propias tablas (`assignsubmission_file`, `assignsubmission_onlinetext`, `assignfeedback_comments`, `assignfeedback_editpdf_*`).
- **forum**: `forum`, `forum_discussions`, `forum_posts` (arbol por `parent`, `deleted`, `privatereplyto`), `forum_subscriptions`, `forum_read`, `forum_track_prefs`, `forum_digests`, `forum_queue`, `forum_grades`.
- **quiz**: 43 columnas de config; `quiz_overrides`, `quiz_feedback`, `quiz_grades`, `quiz_reports`, `quiz_slots`, `quiz_sections`, `quiz_grade_items` (5.0: multiples items de nota por quiz), `quizaccess_seb_*` (Safe Exam Browser).

### 3.5 Comunicacion, eventos, operacion

| Tabla | Proposito |
|---|---|
| `messages`, `message_conversations`, `message_conversation_members`, `message_contacts`, `message_user_actions` | mensajeria privada/grupal; conversaciones tipo individual, grupo y self (`core_message\api::MESSAGE_CONVERSATION_TYPE_*`) |
| `notifications` | notificaciones in-app (`useridto`, `component`, `eventtype`, `timeread`) |
| `message_providers` / `message_processors` | catalogo de tipos de mensaje y canales (email, popup, mobile, SMS) |
| `event`, `event_subscriptions` | calendario (`eventtype`: site/course/group/user/category; `timestart, timeduration, modulename+instance`) |
| `logstore_standard_log` | **log de eventos** (admin/tool/log/store/standard): `eventname, component, action, target, objecttable, objectid, crud, edulevel, contextid, contextlevel, contextinstanceid, userid, courseid, relateduserid, anonymous, other(JSON), timecreated, origin, ip, realuserid`. Indices: `timecreated`, `(courseid, anonymous, timecreated)`, `(userid, contextlevel, contextinstanceid, crud, edulevel, timecreated)`. Es la tabla mas grande de cualquier instalacion. |
| `log`, `log_display`, `log_queries` | log legado y consultas lentas (`dboptions logall/logslow`) |
| `task_scheduled`, `task_adhoc`, `task_log` | cron: tareas programadas (`classname, minute, hour, day, month, dayofweek, nextruntime, faildelay, disabled`), cola ad-hoc (`classname, nextruntime, customdata JSON, attemptsavailable, timestarted, hostname, pid`), historico |
| `config`, `config_plugins`, `config_log` | **configuracion key/value** (ver 4) |
| `cache_flags`, `cache_filters`, `lock_db` | flags temporales, cache de filtros, locks en BD |
| `sessions`, `upgrade_log`, `registration_hubs`, `profiling` | infraestructura |
| `tool_monitor_*` (4), `tool_dataprivacy_*` (10), `tool_policy*` (3), `tool_mfa*` (3), `tool_usertours_*` (2), `tool_recyclebin_*` (2) | herramientas de admin |

## 4. Anti-patrones y decisiones discutibles (a evitar)

| Anti-patron | Donde | Alternativa en la nueva plataforma |
|---|---|---|
| **Config key/value global** `config(name,value)` y `config_plugins(plugin,name,value)` (todo `text`, sin tipo ni esquema); se carga completo en cada request (cache `config` MUC estatica). | `lib/db/install.xml`; `get_config()/set_config()` en `lib/moodlelib.php` | tabla de ajustes tipada `(scope, key, value jsonb, type)` + `@ConfigurationProperties` en Spring; cache Caffeine/Redis con invalidacion |
| **Sin FKs ni cascadas reales** | 2.1 | FKs reales + `ON DELETE CASCADE/SET NULL`; borrado logico solo donde se necesite (user) |
| **Columnas genericas `customint1..8`** | `enrol` | tabla hija por tipo o `jsonb` validado |
| **Orden en CSV** (`course_sections.sequence`) | | tabla con `position` o lista fraccionaria |
| **Polimorfismo por `component/itemid`** sin integridad | `files`, `tag_instance`, `role_assignments`... | aceptable para transversales (archivos, tags, comentarios) pero con CHECK / tabla de tipos registrados; preferir FK reales cuando el destino es unico |
| **Denormalizar `course` en cada actividad** | | OK como optimizacion; mantenerla por trigger/constraint `(id, course_id)` UNIQUE + FK compuesta |
| **Tablas `_history` duplicando columnas** | grade_*_history | tabla de auditoria generica (`entity, entity_id, changed_at, changed_by, diff jsonb`) o `pg_audit`/Envers (Hibernate Envers) |
| **EAV** `question_attempt_step_data`, `user_info_data`, `user_preferences` | | `jsonb` con esquema validado por JSON Schema |
| **Epoch `int`** | todo | `timestamptz` (UTC) + `Instant` en Java |
| **Un solo `lib/db/install.xml` de 257 tablas** | | modulos Spring (Spring Modulith) con migraciones Flyway/Liquibase por modulo |
| **Log y notas sin particionar** | `logstore_standard_log`, `grade_grades_history`, `message*` | `PARTITION BY RANGE (timecreated)` mensual + retencion por drop de particion |

> [!note] Mecanismo de cache MUC (Moodle Universal Cache)
> `lib/db/caches.php` declara **~60 definiciones de cache** (`string`, `config`, `coursemodinfo`, `capabilities`, `roledefs`, `coursecat`, `plugin_manager`, ...), con modos aplicacion (42), request (15), sesion (12). Es una abstraccion propia sobre `cache/stores/{apcu,file,redis,session,static}`. En el nuevo stack se reemplaza por Spring Cache (`@Cacheable`) + Caffeine (L1) + Redis (L2).

## 5. ERDs (mermaid)

### 5.1 Identidad, acceso y matricula

```mermaid
erDiagram
    USER ||--o{ USER_ENROLMENTS : "userid"
    ENROL ||--o{ USER_ENROLMENTS : "enrolid"
    COURSE ||--o{ ENROL : "courseid"
    ROLE ||--o{ ROLE_ASSIGNMENTS : "roleid"
    USER ||--o{ ROLE_ASSIGNMENTS : "userid"
    CONTEXT ||--o{ ROLE_ASSIGNMENTS : "contextid"
    ROLE ||--o{ ROLE_CAPABILITIES : "roleid"
    CONTEXT ||--o{ ROLE_CAPABILITIES : "contextid (override)"
    CAPABILITIES ||--o{ ROLE_CAPABILITIES : "capability"
    COHORT ||--o{ COHORT_MEMBERS : "cohortid"
    USER ||--o{ COHORT_MEMBERS : "userid"
    COURSE ||--o{ GROUPS : "courseid"
    GROUPS ||--o{ GROUPS_MEMBERS : "groupid"
    USER ||--o{ GROUPS_MEMBERS : "userid"
    USER { bigint id PK
      string username "UNIQUE con mnethostid"
      string auth
      string password
      bool deleted
      bool suspended }
    CONTEXT { bigint id PK
      int contextlevel
      bigint instanceid
      string path "/1/3/17"
      int depth }
    USER_ENROLMENTS { bigint id PK
      int status
      bigint timestart
      bigint timeend }
```

### 5.2 Contenido del curso

```mermaid
erDiagram
    COURSE_CATEGORIES ||--o{ COURSE_CATEGORIES : "parent"
    COURSE_CATEGORIES ||--o{ COURSE : "category"
    COURSE ||--o{ COURSE_SECTIONS : "course"
    COURSE ||--o{ COURSE_MODULES : "course"
    COURSE_SECTIONS ||--o{ COURSE_MODULES : "section"
    MODULES ||--o{ COURSE_MODULES : "module"
    COURSE_MODULES ||--o| QUIZ : "instance (polimorfico)"
    COURSE_MODULES ||--o| ASSIGN : "instance (polimorfico)"
    COURSE_MODULES ||--o| FORUM : "instance (polimorfico)"
    COURSE_MODULES ||--o{ COURSE_MODULES_COMPLETION : "coursemoduleid"
    COURSE ||--o{ COURSE_FORMAT_OPTIONS : "courseid"
    CONTEXT ||--o{ FILES : "contextid"
    COURSE_MODULES { bigint id PK
      bigint course
      bigint module
      bigint instance
      bigint section
      text availability "JSON"
      int completion }
    COURSE_SECTIONS { bigint id PK
      int section
      text sequence "CSV de cmid"
      text availability "JSON" }
```

### 5.3 Evaluacion

```mermaid
erDiagram
    COURSE ||--o{ GRADE_ITEMS : "courseid"
    GRADE_CATEGORIES ||--o{ GRADE_ITEMS : "categoryid"
    GRADE_CATEGORIES ||--o{ GRADE_CATEGORIES : "parent"
    GRADE_ITEMS ||--o{ GRADE_GRADES : "itemid"
    USER ||--o{ GRADE_GRADES : "userid"
    SCALE ||--o{ GRADE_ITEMS : "scaleid"
    QUESTION_CATEGORIES ||--o{ QUESTION_BANK_ENTRIES : "questioncategoryid"
    QUESTION_BANK_ENTRIES ||--o{ QUESTION_VERSIONS : "questionbankentryid"
    QUESTION_VERSIONS }o--|| QUESTION : "questionid"
    QUESTION_BANK_ENTRIES ||--o{ QUESTION_REFERENCES : "questionbankentryid"
    QUIZ ||--o{ QUIZ_SLOTS : "quizid"
    QUIZ ||--o{ QUIZ_ATTEMPTS : "quiz"
    QUIZ_ATTEMPTS }o--|| QUESTION_USAGES : "uniqueid"
    QUESTION_USAGES ||--o{ QUESTION_ATTEMPTS : "questionusageid"
    QUESTION_ATTEMPTS ||--o{ QUESTION_ATTEMPT_STEPS : "questionattemptid"
    ASSIGN ||--o{ ASSIGN_SUBMISSION : "assignment"
    ASSIGN ||--o{ ASSIGN_GRADES : "assignment"
    GRADE_ITEMS { bigint id PK
      string itemtype "course|category|mod|manual"
      string itemmodule
      bigint iteminstance
      int needsupdate }
    GRADE_GRADES { bigint id PK
      decimal rawgrade
      decimal finalgrade
      int overridden }
```

### 5.4 Comunicacion y operacion

```mermaid
erDiagram
    MESSAGE_CONVERSATIONS ||--o{ MESSAGES : "conversationid"
    MESSAGE_CONVERSATIONS ||--o{ MESSAGE_CONVERSATION_MEMBERS : "conversationid"
    USER ||--o{ NOTIFICATIONS : "useridto"
    FORUM ||--o{ FORUM_DISCUSSIONS : "forum"
    FORUM_DISCUSSIONS ||--o{ FORUM_POSTS : "discussion"
    FORUM_POSTS ||--o{ FORUM_POSTS : "parent"
    CONTEXT ||--o{ LOGSTORE_STANDARD_LOG : "contextid"
    USER ||--o{ LOGSTORE_STANDARD_LOG : "userid"
    USER ||--o{ TASK_ADHOC : "userid"
    TASK_SCHEDULED { bigint id PK
      string classname
      string minute
      bigint nextruntime }
    TASK_ADHOC { bigint id PK
      string classname
      text customdata "JSON"
      bigint nextruntime }
    CONFIG_PLUGINS { string plugin
      string name
      text value }
```

## Lecciones para la nueva plataforma

- **Replicar el nucleo conceptual, no las 487 tablas**: `user`, `course`, `course_section`, `activity` (equiv. `course_modules`), `enrollment`, `role/permission` por contexto, `grade_item/grade`, `question_bank`, `attempt`, `file`, `message/notification`, `audit_log`, `job`. ~60-80 tablas en el MVP; resto como modulos opcionales.
- **PK `BIGSERIAL`/`bigint identity` o UUIDv7** y `created_at/updated_at timestamptz` con auditoria JPA (`@CreatedDate`, `@LastModifiedDate`); nunca `int` epoch.
- **FKs reales con `ON DELETE`** y `CHECK` para polimorfismo; elimina las tareas de limpieza de huerfanos que Moodle necesita. Aprovechar que solo soportamos PostgreSQL: `jsonb` (con indices GIN) para config de actividad/availability, `ltree` o `path text` + `text_pattern_ops` para jerarquias (categorias, contextos), `tstzrange` para ventanas de acceso, particionado nativo para logs.
- **Mantener el patron "actividad generica + tabla especifica"** (`course_modules` + `quiz`) como `activity (id, course_id, section_id, type, position, visible, availability jsonb)` + tablas por tipo con `activity_id` como PK/FK 1:1 (herencia JPA `JOINED`); asi se obtienen plugins de actividad sin el `instance` polimorfico sin FK.
- **Contextos como arbol materializado** (`context.path`) es una buena idea para permisos jerarquicos: replicar con `ltree` y la consulta "permisos efectivos del usuario" cacheada por usuario (ver [[moodle-seguridad-privacidad]] y `accesslib`; modelo de usuarios en [[moodle-usuarios-perfil]], gradebook en [[moodle-libro-calificaciones]], curso en [[moodle-curso-modelo-datos-y-formatos]]).
- **Modelar la evaluacion en capas** como Moodle (`rawgrade` de la actividad vs `finalgrade` agregada; `overridden`, `excluded`, `needsupdate`) pero evitando el regrade sincrono completo: marcar items "dirty" y recalcular asincrono (job) por curso.
- **Evitar**: config global key/value sin tipos, CSV en columnas, columnas `customN`, tablas `_history` clonadas, EAV para datos de intentos masivos (usar `jsonb` + indices), un log monolitico sin particionar.
- **Banco de preguntas versionado** (`entry -> versions`, `references` con version fija o "ultima") y **intentos como secuencia inmutable de pasos** son patrones valiosos para auditoria y re-calificacion; replicar con tablas `question_entry`, `question_version`, `attempt_step` (append-only).
- **Migraciones**: un modulo Flyway por bounded context (analogo a `db/install.xml` + `db/upgrade.php` por plugin, ver [[moodle-operacion-despliegue]]).

## Rutas clave en el codigo

- `lib/db/install.xml` - esquema core (257 tablas); `lib/db/upgrade.php` (2 091 lineas, savepoints `upgrade_main_savepoint`)
- `lib/xmldb/` - parser/editor XMLDB; `lib/xmldb/xmldb.xsd` - esquema XSD del esquema
- `lib/ddl/sql_generator.php`, `lib/ddl/postgres_sql_generator.php`, `lib/ddl/database_manager.php` - generacion DDL (FKs desactivadas)
- `lib/dml/moodle_database.php` (+ `pgsql_native_moodle_database.php`, `mariadb_*`, `mysqli_*`, `auroramysql_*`, `sqlsrv_*`) - capa DML; `lib/dml/moodle_read_replica_trait.php`
- `lib/accesslib.php` - contextos, capabilities, RBAC
- `lib/db/caches.php` - definiciones MUC; `cache/stores/`
- `mod/*/db/install.xml`, `question/type/*/db/install.xml`, `enrol/*/db/install.xml`, `admin/tool/*/db/install.xml`
- `admin/tool/log/store/standard/db/install.xml` - `logstore_standard_log`
- `admin/cli/check_database_schema.php`, `fix_*.php` - reparacion
