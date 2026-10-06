---
tipo: conocimiento
estado: vigente
fecha: 2026-10-06
tags: [moodle, moodle5, actividades, recursos, bloques, filtros, editor]
---

# Moodle 5.0 — Inventario de actividades y recursos, bloques, filtros, editores y media

Parte de [[moodle-00-mapa]]. Contrato del plugin de actividad (`*_supports`, `add_instance`...) en [[moodle-curso-modelo-datos-y-formatos]]. Cómo cada plugin respalda sus datos en [[moodle-backup-restore-copia-cursos]]. Ficheros de cada actividad en [[moodle-file-api-repositorios-contentbank-h5p]].

> [!warning] Cambios 5.0 verificados en código
> - **`mod_chat` y `mod_survey` fueron eliminados del core** (`mod/UPGRADING.md`: "Remove mod_chat / mod_survey for Moodle 5.0"; sus estilos se movieron a los plugins). El directorio `mod/` ya no los contiene.
> - **`mod_subsection`** (nuevo en 5.0) y **`mod_qbank`** (bancos de preguntas compartidos como actividad, nuevo en 5.0) aparecen en `mod/`.
> - El editor **Atto fue eliminado**: sólo quedan `lib/editor/tiny` (TinyMCE, por defecto) y `lib/editor/textarea` (fallback).
> - La rama analizada no tiene carpeta `public/` (es el layout previo a 5.1).

## 1. Directorio `mod/` real (v5.0.11)

`assign, bigbluebuttonbn, book, choice, data, feedback, folder, forum, glossary, h5pactivity, imscp, label, lesson, lti, page, qbank, quiz, resource, scorm, subsection, url, wiki, workshop` (23 plugins).

### Clasificación por finalidad (`FEATURE_MOD_PURPOSE` / `FEATURE_MOD_ARCHETYPE`)

| Finalidad (MOD_PURPOSE_*) | Plugins |
|---|---|
| `content` | page, resource (archivo), folder, url, label, book, imscp, subsection, qbank |
| `assessment` | quiz, workshop, assign (assignment archetype) |
| `collaboration` | forum, glossary, data (base de datos), wiki |
| `communication` | choice, feedback, bigbluebuttonbn |
| `interactivecontent` | h5pactivity, scorm, lesson, imscp |
| `other` | lti |

Nota: `wiki` es `collaboration`; `assign` es `assessment`. Arquetipos: `MOD_ARCHETYPE_RESOURCE` (page, resource, folder, url, label, book, imscp, subsection: sin calificación, sólo "ver"), `MOD_ARCHETYPE_ASSIGNMENT` (assign), `MOD_ARCHETYPE_OTHER` (resto), `MOD_ARCHETYPE_SYSTEM` (no se puede añadir a mano).

### Inventario funcional y tablas (de `mod/*/db/install.xml`)

| Plugin | Qué hace | Tablas propias |
|---|---|---|
| `assign` | Entrega de tareas, calificación, feedback, extensiones, grupos, marcadores, flujo de calificación, entregas en grupo | `assign`, `assign_submission` (por `userid`/`groupid`/`attemptnumber`/`status`/`latest`), `assign_grades`, `assign_plugin_config`, `assign_user_mapping`, `assign_user_flags` (extensiones, bloqueos), `assign_overrides` |
| `bigbluebuttonbn` | Videoconferencia BigBlueButton con grabaciones | `bigbluebuttonbn`, `bigbluebuttonbn_logs`, `bigbluebuttonbn_recordings` |
| `book` | Libro multipágina (capítulos/subcapítulos) | `book`, `book_chapters` |
| `choice` | Encuesta de una pregunta (votación) | `choice`, `choice_options`, `choice_answers` |
| `data` | Base de datos de entradas con campos configurables (campos tipo texto, imagen, URL, latlong...) | `data`, `data_fields`, `data_records`, `data_content` |
| `feedback` | Encuestas con ítems tipificados, anónimas, plantillas, sitio | `feedback`, `feedback_template`, `feedback_item`, `feedback_completed(tmp)`, `feedback_value(tmp)`, `feedback_sitecourse_map` |
| `folder` | Carpeta de ficheros | `folder` (los ficheros van a `files`) |
| `forum` | Foros (general, Q&A, un debate, blog, social), suscripciones, digest, adjuntos, calificación | `forum`, `forum_discussions`, `forum_posts`, `forum_queue`, `forum_subscriptions`, `forum_digests`, `forum_read`, `forum_track_prefs`, `forum_discussion_subs`, `forum_grades` |
| `glossary` | Glosario colaborativo con auto-enlace (filtro `glossary`) | `glossary`, `glossary_entries`, `glossary_alias`, `glossary_categories`, `glossary_entries_categories`, `glossary_formats` |
| `h5pactivity` | Contenido H5P con tracking xAPI y calificación | `h5pactivity`, `h5pactivity_attempts`, `h5pactivity_attempts_results` |
| `imscp` | Paquete de contenido IMS | `imscp` |
| `label` | Texto/medios en línea en la página del curso (no tiene vista propia) | `label` |
| `lesson` | Lección ramificada con páginas, preguntas y saltos | `lesson`, `lesson_pages`, `lesson_answers`, `lesson_attempts`, `lesson_grades`, `lesson_timer`, `lesson_branch`, `lesson_overrides` |
| `lti` | Cliente LTI 1.1/1.3 (herramienta externa), servicios | `lti`, `lti_types`, `lti_types_config`, `lti_tool_proxies`, `lti_tool_settings`, `lti_submission`, `lti_access_tokens`, `lti_types_categories`, `lti_coursevisible` |
| `page` | Página HTML editable (editor TinyMCE) | `page` (columnas `content`, `contentformat`, `display`, `displayoptions`, `revision`) |
| `qbank` | **Nuevo**: contenedor de banco de preguntas compartible entre cursos; `FEATURE_CAN_DISPLAY=false` (no se pinta en la página de curso), `FEATURE_USES_QUESTIONS`, `PUBLISHES_QUESTIONS`, sin completion/grade | `qbank` |
| `quiz` | Cuestionarios con banco de preguntas, intentos, navegación, reglas de acceso (plugins `accessrule/*`: password, timelimit, ipaddress, seb, ...) e informes (`report/*`: overview, grading, responses, statistics) | `quiz`, `quiz_slots`, `quiz_sections`, `quiz_attempts`, `quiz_grades`, `quiz_feedback`, `quiz_overrides`, `quiz_grade_items`, `quiz_reports` |
| `resource` | Un fichero (o archivo principal) | `resource` (+ `resource_old` histórico) |
| `scorm` | Reproductor SCORM 1.2/2004 y AICC | `scorm`, `scorm_scoes`, `scorm_scoes_data`, `scorm_attempt`, `scorm_scoes_value`, `scorm_element`, `scorm_seq_*`, `scorm_aicc_session` |
| `subsection` | **Nuevo**: sección anidada dentro de una sección (delega a `course_sections`) | `subsection` |
| `url` | Enlace externo | `url` |
| `wiki` | Wiki colaborativa versionada (colectivo/individual) | `wiki`, `wiki_subwikis`, `wiki_pages`, `wiki_versions`, `wiki_synonyms`, `wiki_links`, `wiki_locks` |
| `workshop` | Evaluación entre pares (envío → evaluación → calificación) con estrategias (`form/*`: accumulative, comments, numerrors, rubric) y evaluación (`eval/best`) | `workshop`, `workshop_submissions`, `workshop_assessments`, `workshop_grades`, `workshop_aggregations` |

> [!tip] Subplugins dentro de actividades
> - `assign`: `submission/{file,onlinetext,comments}` y `feedback/{comments,editpdf,file,offline}` (clases `assign_submission_plugin`/`assign_feedback_plugin`, tablas `assignsubmission_*`/`assignfeedback_*`).
> - `quiz`: `accessrule/*` (`quizaccess_*`) y `report/*` (`quiz_*`); los tipos de pregunta viven fuera en `question/type/*` y el banco en `question/bank/*` (`qbank_*`).
> - `workshop`: `form/*`, `eval/*`, `allocation/*`. `data`: `field/*`, `preset/*`. `forum`: `forumreport/*`. `lti`: `ltisource/*`, `ltiservice/*`.
> Patrón: **plugin padre define clase abstracta + subplugins con tabla propia**; se declaran con `db/subplugins.json` (existe en assign, bigbluebuttonbn, book, data, forum, lti, quiz, scorm, workshop).

### Servicios comunes que consumen las actividades (no son tablas del módulo)
`grade_items`/`grade_grades` (libro de calificaciones, `grade_update()` desde `*_grade_item_update()`), completion (`completion/`, `course_modules_completion`), calendario (`event`), `files`, `comments`, `rating`, `tag_instance`, `question_*`, `logstore_standard_log`, `search` (áreas de búsqueda), privacy providers, `message` (notificaciones) y `availability`.

## 2. Bloques (`blocks/*`)

Bloque = widget lateral/embebido, independiente de la actividad. 39 bloques en `blocks/` (accessreview, activity_modules, activity_results, admin_bookmarks, badges, blog_menu, blog_recent, blog_tags, calendar_month, calendar_upcoming, comments, completionstatus, course_list, course_summary, feedback, globalsearch, glossary_random, html, login, lp, mentees, myoverview, myprofile, navigation, news_items, online_users, private_files, recent_activity, recentlyaccessedcourses, recentlyaccesseditems, rss_client, search_forums, section_links, selfcompletion, settings, site_main_menu, social_activities, starredcourses, tag_flickr, tag_youtube, tags, timeline).

### Modelo de datos
| Tabla | Rol |
|---|---|
| `block` | catálogo de tipos instalados (`name` único, `visible`) |
| `block_instances` | instancia: `blockname`, **`parentcontextid`** (en qué contexto vive), `showinsubcontexts`, `pagetypepattern` (p.ej. `course-view-*`, `my-index`, `*`), `subpagepattern`, `defaultregion` (`side-pre`/`side-post`/regiones del tema), `defaultweight`, `configdata` (**objeto PHP serializado + base64**), `requiredbytheme` |
| `block_positions` | override de posición/visibilidad por página para bloques "sticky" |

Cada instancia tiene su propio **contexto** `CONTEXT_BLOCK` (80, `lib/accesslib.php:136`); así los roles/capacidades se pueden sobrescribir por bloque y los ficheros de un bloque (p.ej. `block_html` contenido) se guardan en `files.contextid = ctx(block)`.

### API
- `block_base` (clase `block_base` definida en `blocks/moodleblock.class.php`): `init()` (título), `get_content()` (devuelve `$this->content->text/footer`), `applicable_formats()` (dónde puede añadirse), `instance_allow_multiple()`, `has_config()`, `specialization()` (tras cargar config), `instance_create/delete/copy`, `user_can_addto()`, `get_content_for_output()`, `get_content_for_external()`/`get_config_for_external()` (app móvil), `get_required_javascript()`.
- `block_manager` (`lib/blocklib.php`): una instancia por `$PAGE`; `get_regions()`, `load_blocks()` (consulta `block_instances` aplicando coincidencia de `pagetypepattern` y contexto padre — herencia por contexto), `add_block()`, `reposition_block()`, `get_content_for_region()`, `process_url_actions()` (add/delete/edit/move/show/hide). Regiones por defecto `BLOCK_POS_LEFT='side-pre'`, `BLOCK_POS_RIGHT='side-post'`; el tema puede añadir regiones (`add_region()`), p.ej. "content" en Boost.
- Bloques por defecto del curso: `format::get_default_blocks()`. Bloques de la página de inicio de usuario ("Dashboard"): tabla `my_pages` + `block_instances` con `pagetypepattern='my-index'`.
- Backup: `backup/moodle2/backup_<bloque>_block_task.class.php` (se incluye automáticamente en el plan de curso: `backup_plan_dbops::get_blockids_from_courseid()`).

> [!warning] Deuda técnica
> `configdata` serializado en PHP (no consultable ni portable) y selección por `pagetypepattern` con comodines (`course-view-*`) son específicos de la arquitectura de páginas PHP; no replicar.

## 3. Filtros (`filter/*`)

Transforman el HTML de texto formateado al mostrarlo (tiempo de render, no al guardar). Disponibles: `activitynames`, `algebra`, `codehighlighter`, `data`, `displayh5p`, `emailprotect`, `emoticon`, `glossary`, `mathjaxloader`, `mediaplugin`, `multilang`, `tex`, `urltolink`.

- Clase base `\core_filters\text_filter` → `filter/classes/text_filter.php` (`filter($text, array $options)`, `setup($page,$context)`, `filter_stage_pre_format|pre_clean|post_clean|string`). Gestor `filter_manager` (`filter/classes/filter_manager.php`) con variantes `null_filter_manager` y `performance_measuring_filter_manager`.
- Activación **jerárquica por contexto**: tablas `filter_active` (`filter`, `contextid`, `active`, `sortorder`) y `filter_config` (`filter`, `contextid`, `name`, `value`). Estados `TEXTFILTER_ON=1`, `TEXTFILTER_INHERIT=0`, `TEXTFILTER_OFF=-1`, `TEXTFILTER_DISABLED=-9999` (`lib/filterlib.php`). Se hereda de sistema → categoría → curso → módulo.
- Uso: todo texto con formato pasa por `format_text($text, $format, ['context'=>$ctx])` (`lib/weblib.php`), que ejecuta filtros activos + limpieza (`clean_text`, HTMLPurifier). Las URLs `@@PLUGINFILE@@` se reescriben con `file_rewrite_pluginfile_urls()`.
- `mediaplugin` convierte enlaces a audio/vídeo/YouTube/Vimeo usando los **reproductores** de `media/player/{html5audio,html5video,videojs,vimeo,youtube}` (`core_media_manager`).

## 4. Editores (`lib/editor`)

| Editor | Notas |
|---|---|
| `tiny` (por defecto) | TinyMCE integrado. Plugins propios de Moodle en `lib/editor/tiny/plugins/`: `accessibilitychecker`, `aiplacement` (IA), `autosave`, `equation`, `h5p`, `html`, `link`, `media`, `noautolink`, `premium`, `recordrtc`. Configuración por contexto, `tinystrings.json`, `loader.php`, subplugins (`subplugins.php`) |
| `textarea` | `<textarea>` simple |
| (no existe) `atto` | eliminado |

Integración con ficheros: el elemento de formulario `editor` usa `file_prepare_standard_editor()`/`file_postupdate_standard_editor()` (`lib/filelib.php:144/245`) y el *draft area* del usuario (`itemid` de `files` con `component='user', filearea='draft'`). Esto es el mecanismo para insertar imágenes en un texto: se suben a draft, se guardan en la actividad al enviar el formulario y el texto queda con `@@PLUGINFILE@@/img.png` ([[moodle-file-api-repositorios-contentbank-h5p]]).

## 5. Descubrimiento y añadido de actividades (Activity chooser)

`course/classes/local/service/content_item_service.php` + repositorio `caching_content_item_readonly_repository` construyen la lista de "content items" por usuario; cada módulo puede ampliar vía callback `get_course_content_items` (`lti_get_course_content_items()` en `mod/lti/lib.php:238` expone cada herramienta LTI preconfigurada como un item; `mod_subsection_get_course_content_items()` en `mod/subsection/lib.php:322`), con favoritos y recomendaciones del administrador (`course/recommendations.php`). Las acciones de arrastrar-soltar ficheros se enrutan con `*_dndupload_register()`.

## 6. Hooks y eventos

- Eventos de dominio (`classes/event/*`): `course_module_created|updated|deleted`, `course_viewed`, `course_module_viewed`, etc.; los consume log, completion, calendario, búsqueda, analytics y bloques (observers en `db/events.php`).
- Hooks (5.0, nuevo sistema `\core\hook`): `\core_course\hook\*`, `\core_courseformat\hook\*`, más callbacks en `db/hooks.php` de cada plugin (ej. `mod/subsection/db/hooks.php`).

## Lecciones para la nueva plataforma

- **MVP de actividades** (por valor educativo): `page`, `resource/file`, `url`, `label`, `folder`, `assign`, `quiz` (+banco de preguntas), `forum`, `h5p` (vía contentbank), `lti` (integración externa), `bigbluebutton`/Jitsi/Zoom (videoconferencia vía LTI o API). Dejar para fases posteriores `lesson`, `workshop`, `wiki`, `glossary`, `data`, `feedback`, `scorm`.
- **Replicar** el concepto de *propósito/arquetipo* (`content`, `assessment`, `collaboration`, `communication`, `interactive`) para agrupar el selector de actividades y las vistas de "overview"; como `enum ActivityPurpose` en el modelo y filtro en el chooser de Next.js.
- **Replicar** el banco de preguntas como **entidad propia compartible** (lo que Moodle 5.0 hace con `mod_qbank`): `question_bank` con alcance (curso, categoría, sitio) y `question_reference(version, status)`; evita duplicar preguntas entre cursos y permite versionado.
- **Replicar** los subplugins de `assign` (tipo de entrega: archivo / texto en línea / comentarios; tipo de feedback: texto/archivo/anotación PDF) como estrategias (`SubmissionType`, `FeedbackType`) con tabla por tipo y `submission_id` FK.
- **Evitar** que cada actividad guarde su propia lógica de notas/completion/calendario: centralizar en servicios (`GradeService`, `CompletionService`, `CalendarService`) y que los módulos publiquen eventos de dominio (Spring `ApplicationEventPublisher`/outbox) en lugar de llamar `*_grade_item_update()`.
- **Bloques** → *widgets* por rol en el dashboard de Next.js (registro de widgets con `placement` por ruta y configuración `jsonb` tipada); no necesitan contexto ni `pagetypepattern`. Si se requiere permisos por widget, usar (`scope_type`,`scope_id`) con la misma jerarquía contexto→hijos.
- **Filtros** → *pipeline de sanitización/enriquecimiento* en el backend al guardar (HTML sanitizado con OWASP Java HTML Sanitizer) y en el frontend al renderizar (MathJax/KaTeX, resaltado de código, embed de vídeo con allowlist). Evitar el filtrado en cada render (coste) y la configuración por contexto salvo necesidad real (idioma, multilang).
- **Editor**: usar TipTap/Lexical o TinyMCE en Next.js; guardar HTML sanitizado + referencias de archivos por ID (no `@@PLUGINFILE@@` con regex) y un `file_usage` explícito.
- **Plugins**: definir ya el contrato de módulo de actividad (`ActivityModule`) y de subplugins (SPI) pero distribuir todo en un monolito modular (Spring Modulith) hasta que haga falta separar.

## Rutas clave en el código

- `mod/README.txt`, `mod/UPGRADING.md` (eliminación de chat/survey), `mod/*/lib.php`, `mod/*/db/install.xml`, `mod/*/db/subplugins.json`
- `mod/assign/submission/*`, `mod/assign/feedback/*`, `mod/quiz/accessrule/*`, `mod/quiz/report/*`, `mod/workshop/form|eval/*`
- `mod/qbank/lib.php` (`qbank_supports`), `mod/subsection/`
- `blocks/moodleblock.class.php` (clase `block_base`), `lib/blocklib.php` (`block_manager`), tablas `block_instances` (`lib/db/install.xml` L2776) y `block_positions` (L2801)
- `filter/classes/text_filter.php`, `filter/classes/filter_manager.php`, `lib/filterlib.php`, tablas `filter_active`/`filter_config`
- `lib/editor/tiny/` (`lib.php`, `plugins/*`), `lib/editor/textarea/`
- `media/player/*`, `media/classes/manager.php`
- `course/classes/local/service/content_item_service.php`, `course/recommendations.php`
- `lib/filelib.php` (`file_prepare_standard_editor` L144)
