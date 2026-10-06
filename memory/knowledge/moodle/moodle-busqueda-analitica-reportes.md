---
tipo: conocimiento
estado: vigente
fecha: 2026-10-06
tags: [moodle, moodle5, busqueda, analitica, reportbuilder, logs, informes, dataformat]
---

# Moodle 5.0 - Búsqueda, analítica, informes y logs

Parte de [[moodle-00-mapa]]. Relacionadas: [[moodle-mensajeria-calendario-social]] (eventos), [[moodle-admin-tools-catalogo]], [[moodle-webservices-api-externa]] (WS `core_reportbuilder_*`), [[moodle-arquitectura-core]].

## 1. Búsqueda global (`search/`)

### 1.1 Arquitectura

| Pieza | Clase / ruta |
|---|---|
| Fachada | `core_search\manager` (`instance()`, `search()`, `paged_search()`, `search_top()`, `index()`, `index_context()`, `request_index()`, `process_index_requests()`, `optimize_index()`, `delete_index()`) |
| **Área de búsqueda** | `core_search\base` (abstracta) y `base_activity`, `base_mod`, `base_block`: define qué se indexa (`get_recordset_by_timestamp`, `get_document`, `check_access`, `get_doc_url`, `uses_file_indexing`) |
| Documento | `core_search\document` (campos: `id, itemid, title, content, contextid, courseid, userid, owneruserid, modified, areaid, type, description1/2`, `filearea`, `modified`, etc.) y `document_factory` |
| Motor | `core_search\engine` (abstracta): `add_document(_batch)`, `execute_query($filters,$accessinfo,$limit)`, `delete`, `is_server_ready`, `get_query_total_count`, `optimize`; indexado por lotes con `SCHEMA_VERSION` |
| Categorías | `area_category` (Todo, Cursos, Foros, ...) para filtros de UI |
| UI/WS | `search/index.php`; WS `core_search_get_results`, `core_search_get_top_results`, `core_search_get_search_areas_list`, `core_search_view_results` |
| CLI | `search/cli/indexer.php`; tablas `search_index_requests` (cola de reindexados por contexto) |

### 1.2 Motores soportados en 5.0

| Motor | Estado |
|---|---|
| `search_simpledb` (`search/engine/simpledb`) | **Por defecto** (`admin/settings/plugins.php`: `searchengine` = `simpledb`). Usa la propia BD (`search_simpledb_index`, en `search/engine/simpledb/db/install.xml`), búsqueda de texto de la BD (en PostgreSQL usa `to_tsvector('simple', ...) @@ plainto_tsquery`, sin diccionario de idioma); sin indexado de archivos |
| `search_solr` (`search/engine/solr`) | Recomendado en producción; indexa archivos (Tika, `solr` engine), `setup_schema.php` crea el esquema |
| Elasticsearch | **No existe en el core de 5.0** (solo plugin externo) |

### 1.3 Áreas de búsqueda en core (`classes/search/*`, 35+)

`mod_{assign,book(activity+chapter),bigbluebuttonbn,choice,data(activity+entry),feedback,folder,forum(activity+post),glossary(activity+entry),h5pactivity,imscp,label,lesson,lti,page,quiz,resource,scorm,url,wiki(activity+collaborative_page),workshop}`, `core_user` (`user`, `course_teacher`), `core_course` (`course`, `section`, `customfield`), `core_message` (`message_sent`, `message_received`), `block_html`. Cada una respeta permisos con `check_access()` por documento y limita por contexto con `get_areas_user_accesses()`.

> [!tip] Seguridad por documento
> El motor recibe un `$accessinfo` (contextos accesibles por área) y **después** `manager::search()` llama a `check_access()` por cada documento devuelto (fuente de la "post-filtración" y de que los conteos no sean exactos).

## 2. Analítica de aprendizaje (`analytics/`)

Pipeline de ML supervisado con insights para docentes (`report/insights`, `admin/tool/analytics`).

### 2.1 Conceptos

| Concepto | Clase | Ejemplos |
|---|---|---|
| **Analysable** | `core_analytics\analysable` | `course`, `user`, `site` |
| **Analyser** | `local/analyser/{base,by_course,sitewide}` + `core\analytics\analyser\{courses,student_enrolments,users,site_courses}` | Itera analysables y genera muestras |
| **Target** (qué predecir) | `local/target/{base,binary,discrete,linear}` | `course_dropout`, `no_teaching`, `no_recent_accesses`, `no_access_since_course_start`, `upcoming_activities_due`, `course_gradetopass`, `course_completion`, `course_competencies`, `course_enrolments` |
| **Indicator** (variables) | `local/indicator/{base,binary,discrete,linear}` (114 clases en total) | `any_access_after_end`, `any_write_action_in_course`, `read_actions`, `completion_enabled`, **`cognitive_depth`** y **`social_breadth`** de cada actividad (Community of Inquiry) |
| **Time splitting** | `local/time_splitting/*` (`equal_parts`, `accumulative_parts`, `periodic`...) + `core\analytics\time_splitting\{quarters, deciles, single_range, upcoming_week, past_month, one_month_after_start, ...}` | Cuándo y con qué ventana calcular |
| **Model** | `core_analytics\model` | Combinación target + indicadores + time splitting + procesador |
| **Predictor** | `core_analytics\predictor`, `classifier`, `regressor` | Entrena y predice mediante el backend |
| **Insights** | `insights_generator`, `prediction_action`, `bulk_action` | Notificaciones al docente con acciones ("enviar mensaje", "ver informe", "ignorar") |

### 2.2 Modelos incluidos (`lib/db/analytics.php`)

`course_dropout` (estudiantes en riesgo, usa ~60 indicadores incl. cognitive_depth/social_breadth por módulo; **requiere entrenamiento**), `no_teaching` (cursos sin docente, sin ML: regla), `upcoming_activities_due` (pendientes próxima semana, `upcoming_week`), `no_access_since_course_start` (`one_month_after_start`), `no_recent_accesses` (`past_month`). Cada modelo declara `timesplitting`, `enabled`.

### 2.3 Backend de ML

- `const DEFAULT_MLBACKEND = '\mlbackend_python\processor'` (`analytics/classes/manager.php`).
- `lib/mlbackend/python` llama a un paquete pip **`moodlemlbackend`** (TensorFlow) por línea de comandos; comprueba versión con `python -m moodlemlbackend.version`.
- **El backend PHP-ML fue eliminado** del core (`UPGRADING.md`, sección `mlbackend_php`: "has been removed and replaced by mlbackend_python as the new default"). Pasa a un plugin externo `moodlehq/moodle-mlbackend_php`.
- Fuente de datos: el log estándar (`manager::get_analytics_logstore()` -> `logstore_standard_log`).

### 2.4 Tablas

`analytics_models` (`enabled`, `trained`, `name`, `target`, `indicators` JSON, `timesplitting`, `predictionsprocessor`, `version`, `contextids`), `analytics_models_log` (evaluaciones: score, dir, indicadores), `analytics_predictions` (`modelid`, `contextid`, `sampleid`, `rangeindex`, `prediction`, `predictionscore`, `calculations`, `timestart`, `timeend`), `analytics_prediction_actions` (acción del docente), `analytics_train_samples`, `analytics_predict_samples`, `analytics_used_files`, `analytics_used_analysables`, `analytics_indicator_calc` (caché de cálculos).

## 3. Report Builder (`reportbuilder/`)

Constructor de informes personalizados (3.11+) con **fuentes**, **entidades**, **columnas**, **condiciones**, **filtros**, **audiencias** y **programaciones**.

| Concepto | Detalle |
|---|---|
| Informe | tabla `reportbuilder_report` (`name`, `source`, `type`: 0 personalizado / 1 sistema, `uniquerows`, `conditiondata`, `settingsdata`, `contextid`, `component`, `area`, `itemid`); `reportbuilder_column` (con `aggregation`, `sortenabled`, `sortorder`), `reportbuilder_filter`, `reportbuilder_user_filter` (filtros guardados por usuario), `reportbuilder_audience`, `reportbuilder_schedule` |
| **Datasource** (fuente) | `core_reportbuilder\datasource` abstracta. 16 en core: `courses`, `participants`, `categories`, `users` (`user/`), `cohorts`, `groups`, `files`, `tags`, `comments`, `blogs`, `notes`, `badges` (badges, users), `competencies`, `roles`, `task_logs` |
| **Entidad** | `local/entities/base` + `course`, `user`; en componentes: `enrol`, `enrolment`, `completion`, `group`, `cohort`, `badge`, `tag`, `context`, `access`, `ai_action_register`, `token`, `service`... (34 en total en `*/classes/reportbuilder/local/entities`) |
| Columnas | `local/report/column` con tipos `TYPE_INTEGER/TEXT/TIMESTAMP/BOOLEAN/FLOAT/LONGTEXT`; **agregaciones** `avg, count, countdistinct, max, min, sum, percent, groupconcat, groupconcatdistinct, date` |
| Filtros | `local/filters/`: `text`, `number`, `select`, `boolean_select`, `date`, `duration`, `filesize`, `category`, `cohort`, `course_selector`, `user`, `tags`, `autocomplete`, `audience` |
| Audiencias | `reportbuilder/audience/{allusers, admins, manual, systemrole}` + `cohortmember` (a quién se comparte el informe) |
| **System reports** | `system_report` (informes fijos incrustados en pantallas de admin, no editables: `reports_list`, `report_access_list`, `report_schedules`; también usados en `admin/tool/dataprivacy`, `ai/usage_report`) |
| Programación | `reportbuilder_schedule` + tarea `send_schedules`: envío periódico de CSV/Excel/HTML/JSON/ODS por correo (usa **dataformat**) |
| WS | 26 funciones `core_reportbuilder_*` (`reports_add`, `columns_add`, `filters_set`, `audiences_delete`...) y UI AMD/Mustache |

Cada columna/filtro define su SQL (`add_field`, `add_join`) y usa **alias únicos** (`database::generate_alias`) para unir entidades dinámicamente.

> [!info] Evolución
> Report Builder sustituye al antiguo `report/customsql` y a `block_configurable_reports` y es la base del "Panel/Informes" de la UI de admin.

## 4. Informes de `report/*` (20 plugins en 5.0)

| Plugin | Qué muestra |
|---|---|
| `report_log` | Registros de eventos filtrables por curso/usuario/actividad (lee `logstore_standard_log` y otros stores), exportable |
| `report_loglive` | Log en tiempo casi real (refresco AJAX) |
| `report_outline` | Actividad por módulo (vistas, últimos accesos) |
| `report_participation` | Participación de estudiantes en una actividad por tipo de acción |
| `report_progress` | Matriz de finalización de actividades |
| `report_completion` | Finalización de curso por criterios |
| `report_stats` | Estadísticas diarias/semanales/mensuales (`stats_*` tablas, deshabilitado por defecto) |
| `report_competency` | Detalle de competencias por usuario |
| `report_insights` | Visualiza los insights de analítica |
| `report_eventlist` | Catálogo de eventos del sistema |
| `report_security` | Chequeos de seguridad (usa `core\check\*`) |
| `report_performance` | Rendimiento (caches, sesiones, tiempo) |
| `report_status` | Salud del sistema (checks de entorno) |
| `report_configlog`, `report_backups`, `report_courseoverview`, `report_infectedfiles`, `report_questioninstances`, `report_themeusage`, `report_usersessions` | Auditoría de configuración, copias, vista general, antivirus, banco de preguntas, uso de temas, sesiones activas |

Los checks de estado (`lib/classes/check/{access,environment,performance,security,...}`) alimentan `report_status`, `report_security` y `report_performance`.

## 5. Logs y eventos (`admin/tool/log`)

- **Evento**: clase hija de `\core\event\base` con `eventname`, `component`, `action`, `target`, `objecttable`, `objectid`, `crud` (c/r/u/d), `edulevel` (`LEVEL_OTHER=0`, `LEVEL_TEACHING=1`, `LEVEL_PARTICIPATING=2`), `contextid`, `userid`, `relateduserid`, `courseid`, `other` (JSON), `origin`, `ip`, `realuserid`. Hay ~628 clases `classes/event/*` en el árbol.
- **Log manager**: `tool_log\log\manager` implementa `\core\log\manager`; carga *stores* habilitados (`stores.php`, `setting_managestores`), escribe en lote al final de la petición (`dispose` en shutdown), interfaces `store` y `writer` (`add_entry`/`flush`).
- **Stores** (`admin/tool/log/store/`): `logstore_standard` (tabla `logstore_standard_log`, tarea `cleanup_task` con retención `loglifetime`), `logstore_database` (escribe a una BD externa, `classes/helper.php`).
- Tabla `logstore_standard_log`: `id, eventname, component, action, target, objecttable, objectid, crud, edulevel, contextid, contextlevel, contextinstanceid, userid, courseid, relateduserid, anonymous, other, timecreated, origin, ip, realuserid`.
- El log estándar es **fuente única** de `report_log`, `analytics`, `completion` por vistas, `tool_monitor` y estadísticas.
- Legado: tabla `log` (pre-2.7) sigue en `install.xml`.

## 6. Dataformat (`dataformat/`)

Plugins de exportación tabular: `csv`, `excel` (xlsx, vía OpenSpout/`spout_base`), `html`, `json`, `ods`, `pdf`. Clase abstracta `core\dataformat\base` (`start_output`, `start_sheet`, `write_record`, `close_output`, `supports_html`); usado por Report Builder, `report_log`, `admin/tool/dataprivacy`, listados de participantes, exportación de calificaciones, etc.

## Lecciones para la nueva plataforma

- **Búsqueda**: usar **PostgreSQL FTS** (`tsvector` + `GIN`, diccionario `spanish`) como primera etapa (equivale a `simpledb`), con una interfaz `SearchArea` por entidad (curso, foro post, recurso, usuario, mensaje) y `SearchEngine` intercambiable por OpenSearch/Elasticsearch/Meilisearch si crece. Indexar por eventos de dominio + cola de reindexado (`search_index_requests`).
- **Permisos en búsqueda**: replicar el patrón de filtrar por contextos accesibles en la consulta y comprobar acceso por documento (defensa en profundidad); guardar `course_id`, `context_id`, `owner_id` y `visibility` en el documento indexado.
- **Analítica**: empezar por **indicadores reglados y heurísticos** (inactividad, no entrega, caída de acceso) en vez de ML; Moodle exige entrenar `course_dropout` con histórico y Python/TensorFlow, con baja adopción. Si se hace ML, microservicio Python (FastAPI) llamado desde Spring, con modelo "target + indicators + time splitting" como configuración en BD y **registro de predicciones y acciones del docente** (`analytics_predictions`, `prediction_actions`) para evaluar utilidad.
- **Modelo de actividad**: un único flujo de eventos `learning_event(user, course, context, component, action, target, crud, edulevel, other jsonb, ts)` particionado por mes en PostgreSQL (partitioning declarativo) con retención configurable; evita el bloqueo de `logstore_standard_log` (tabla enorme). Ofrecer sink adicional a Kafka/warehouse (equivalente a `logstore_database`).
- **Informes**: implementar Report Builder "ligero": definiciones de informe en JSON (fuente, columnas, filtros, agregaciones, audiencia) compiladas a SQL parametrizado con whitelist de entidades/joins; informes del sistema como vistas SQL/materialized views; exportación CSV/XLSX asíncrona y programación por correo.
- **Exportación**: capa `DataFormat` (CSV/XLSX/JSON/PDF) con streaming (`StreamingResponseBody`, Apache POI SXSSF) para no cargar todo en memoria.
- **Checks de salud** (`core\check`): endpoints Spring Boot Actuator `health`/custom checks (BD, cola, almacenamiento, SMTP, versión de dependencias) en lugar de informes "performance/status" manuales.
- **Evitar**: copiar los ~12 informes `report/*` tal cual; priorizar 5: actividad/participación, progreso/finalización, calificaciones, logs de auditoría, estado del sistema.
- **Frontend**: tablas con filtros del lado del servidor (paginación por cursor), constructor de informes con drag-and-drop en Next.js (React Table + esquema de filtros tipado).

## Rutas clave en el código

- `search/classes/manager.php`, `base.php`, `engine.php`, `document.php`; `search/engine/simpledb/classes/engine.php`, `search/engine/solr/`; `*/classes/search/*.php`; `search/cli/indexer.php`
- `analytics/classes/manager.php`, `model.php`, `predictor.php`, `local/{target,indicator,time_splitting,analyser}/`; `lib/classes/analytics/`; `lib/db/analytics.php`; `lib/mlbackend/python/classes/processor.php`; `admin/tool/analytics/`; `report/insights/`
- `reportbuilder/classes/datasource.php`, `system_report.php`, `local/entities/`, `local/filters/`, `local/aggregation/`, `local/report/column.php`, `reportbuilder/audience/`, `*/classes/reportbuilder/datasource/*.php`
- `report/{log,loglive,outline,participation,progress,completion,stats,competency,insights,eventlist,security,performance,status,...}/`; `lib/classes/check/`
- `admin/tool/log/classes/log/{manager,store,writer}.php`, `admin/tool/log/store/{standard,database}/`, `lib/classes/event/base.php`
- `dataformat/{csv,excel,html,json,ods,pdf}/`, `lib/classes/dataformat/`
- `lib/db/install.xml` (tablas `analytics_*`, `reportbuilder_*`, `search_*`, `log`, `event*`)
