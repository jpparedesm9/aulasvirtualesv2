---
tipo: conocimiento
estado: vigente
fecha: 2026-10-06
tags: [moodle, moodle5, profundo, bloques, dashboard, ui]
---

# Moodle 5.0.11 — Bloques (`blocks/*`) en profundidad

Parte de [[moodle-00-mapa]]. Amplía el inventario de [[moodle-actividades-bloques-filtros-editores]] (sección 2) y se complementa con [[moodle-profundo-plantillas-pagina-bloques]] (cómo se cargan/renderizan por contexto), [[moodle-ux-temas-navegacion]], [[moodle-mensajeria-calendario-social]] (calendario) y [[moodle-finalizacion-competencias-insignias]].

> [!info] Corrección de inventario
> En el código 5.0.11 hay **39 bloques** (no ~45): `ls blocks/` = accessreview, activity_modules, activity_results, admin_bookmarks, badges, blog_menu, blog_recent, blog_tags, calendar_month, calendar_upcoming, comments, completionstatus, course_list, course_summary, feedback, globalsearch, glossary_random, html, login, lp, mentees, myoverview, myprofile, navigation, news_items, online_users, private_files, recent_activity, recentlyaccessedcourses, recentlyaccesseditems, rss_client, search_forums, section_links, selfcompletion, settings, site_main_menu, social_activities, starredcourses, tag_flickr, tag_youtube, tags, timeline. (Los directorios `classes/`, `amd/`, `tests/` no son bloques.) Rutas relativas a la raíz del código Moodle.

## 1. Mecánica común (lo que comparten TODOS los bloques)

| Aspecto | Hecho verificado | Ref. |
|---|---|---|
| Clase base | `block_base` (`blocks/moodleblock.class.php`); cada bloque implementa `init()` y `get_content()` que llena `$this->content->text/footer`. Se cachea **solo por petición** (`if ($this->content !== null) return`). No hay caché persistente de contenido en el core de bloques. | `moodleblock.class.php:217` (`get_content_for_output`) |
| Dónde puede ir | `applicable_formats()`; valor por defecto `['all'=>true,'mod'=>false,'tag'=>false]` (curso + home + dashboard + admin, NO actividades). Las claves son prefijos de `pagetype` (`my`, `course-view`, `site-index`, `mod-quiz`…) | `moodleblock.class.php:401-404` |
| Config de instancia | Se guarda en `block_instances.configdata` como `base64(serialize($obj))` (¡PHP serializado!) | `moodleblock.class.php:461` (lectura) y `:518` (escritura) |
| Permiso de ver | `moodle/block:view` en el contexto del bloque (`CONTEXT_BLOCK=80`); si falta, el bloque devuelve `null` | `moodleblock.class.php:221` |
| Permiso de añadir | Cada bloque define `block/<x>:addinstance` (curso/sitio) y `block/<x>:myaddinstance` (dashboard `/my`) en `db/access.php` | cada `blocks/*/db/access.php` |
| Instancia única/múltiple | `instance_allow_multiple()`; el selector "Añadir un bloque" filtra además por `can_block_be_added()`, `blocks_name_allowed_in_format()`, `user_can_addto()`, bloques no borrables y "no añadibles por el tema" | `lib/blocklib.php:202-246` |
| Boost oculta de "Añadir bloque" | `theme_boost/unaddableblocks` = `navigation,settings,course_list,section_links` (los bloques de navegación legacy quedan obsoletos: Boost usa navegación primaria/secundaria + índice de curso) | `theme/boost/settings.php:30-34`; `lib/blocklib.php:439-446` |
| Privacidad/backup | Casi todos tienen `classes/privacy/provider.php` (125 proveedores en `blocks/*/classes/privacy`) y `backup/moodle2/…_block_task` (se incluyen automáticamente con el curso) | — |
| App móvil | `get_content_for_external()` / `get_config_for_external()` (p. ej. `blocks/html/block_html.php`, `glossary_random`, `mentees`) | — |

> [!tip] Patrón "bloque moderno" (dashboard): el bloque PHP es una cáscara vacía
> `timeline`, `myoverview`, `recentlyaccessedcourses`, `starredcourses` y `recentlyaccesseditems` renderizan un contenedor mustache y **toda la lógica corre en JS (AMD) llamando a web services del core** (`core_calendar_get_action_events_by_timesort`, `core_course_get_enrolled_courses_by_timeline_classification`, `core_course_get_recent_courses`, `block_starredcourses_get_starred_courses`). Es el patrón a imitar: backend REST + widget React.

## 2. Tabla maestra de los 39 bloques

Leyenda "Dónde": `my`=dashboard `/my` (pagetype `my-index`), `curso`=`course-view-*`, `sitio`=`site-index`, `todo`=default (`all`, sin `mod`/`tag`). Prioridad para la nueva plataforma: **MVP** / **v2** / **omitir**.

| Bloque | Propósito | Dónde se usa | Tablas propias | Capabilities (`block/*`) | Datos que consulta | Caché / tareas | Prio. |
|---|---|---|---|---|---|---|---|
| `accessreview` | Resumen de errores de accesibilidad del curso | curso, sitio (no mod/my) | — | `accessreview:addinstance`, `:view` | Resultados del toolkit de accesibilidad (`tool_brickfield`: `scheduler::is_course_analyzed`, requiere registro) | Análisis programado por Brickfield | omitir |
| `activity_modules` | Lista tipos de actividad presentes en el curso (enlaces a `mod/X/index.php`) | todo salvo mod/my/admin/tag | — | `activity_modules:addinstance` | `get_fast_modinfo` (modinfo) | — (modinfo cacheado) | omitir (lo cubre el índice del curso) |
| `activity_results` | Mejores/peores notas (o grupos) de UNA actividad | curso, mod | — | `activity_results:addinstance` | `grade_items` + `grade_grades` (`SELECT * FROM {grade_grades} WHERE itemid=? AND finalgrade IS NOT NULL ORDER BY finalgrade, timemodified DESC`), `groups`, `groups_members`, escalas | ninguna | v2 |
| `admin_bookmarks` | Favoritos de páginas de admin | sitio/todo | — | `addinstance`, `myaddinstance` | preferencia de usuario con marcadores | — | omitir |
| `badges` | Insignias recientes del usuario (por defecto 10) | site-index, curso, my | — | `badges:addinstance`, `:myaddinstance` | `badges_get_user_badges($USER->id,$courseid,0,n)`; solo si `enablebadges` (`can_block_be_added`) | — | v2 |
| `blog_menu` | Menú del blog | todo salvo my/tag | — | `blog_menu:addinstance` | `$CFG->bloglevel`, entradas de blog (`post`) | — | omitir |
| `blog_recent` | Entradas de blog recientes | idem | — | `blog_recent:addinstance` | `blog_entry` API | — | omitir |
| `blog_tags` | Nube de etiquetas de blog | idem | — | `blog_tags:addinstance` | `tag`, `tag_instance` (`SELECT t.id,…COUNT(DISTINCT ti.id)…`, L124); requiere `enableblogs && usetags` | — | omitir |
| `calendar_month` | Mini-calendario mensual | `my` (por defecto en dashboard), curso, sitio | — | `addinstance`, `myaddinstance` | `calendar_information::create` + `calendar_get_view($calendar,'monthblock')`; tabla core `event` | — | **MVP** |
| `calendar_upcoming` | Próximos eventos (mini) | curso, sitio, my | — | `addinstance`, `myaddinstance` | idem con vista `upcoming_mini` | — | v2 |
| `comments` | Comentarios en una página (hilo plano) | todo | — (usa tabla core `comments`, área `page_comments`, componente `block_comments`) | `addinstance`, `myaddinstance` | API `comment`; requiere `$CFG->usecomments` | — | omitir |
| `completionstatus` | Estado de finalización del curso del usuario | curso | — | `completionstatus:addinstance` | `completion_info::get_completions`, criterios activity/course/otros, `is_course_complete` | — | v2 (concepto MVP como "progreso") |
| `course_list` | Lista de cursos (míos o por categoría) | todo | — | `addinstance`, `myaddinstance` | `enrol_get_my_courses()`; vista de categorías si >200 cursos | — | omitir |
| `course_summary` | Muestra el `summary` del curso | todo salvo mod/tag/my | — | `course_summary:addinstance` | `course.summary` + `format_text(...noclean=true)` | — | omitir (va en cabecera del curso) |
| `feedback` | Enlaces a Feedbacks del sitio | sitio, curso | — | `feedback:addinstance` | `mod_feedback` (mapa de cursos del feedback de sitio) | — | omitir |
| `globalsearch` | Caja de búsqueda global | todo (si búsqueda global activa) | — | `addinstance`, `myaddinstance` | `core_search\manager::is_global_search_enabled()` | — | v2 (con búsqueda) |
| `glossary_random` | Entrada aleatoria/última de un glosario | todo | — | `addinstance`, `myaddinstance` | `glossary_entries` (`WHERE glossaryid=? AND approved=1 ORDER BY timemodified`) | **Cachea el HTML en `configdata->cache`** + `nexttime` (refresh en días, medianoche) | omitir |
| `html` | Bloque de texto/HTML libre | todo | — | `html:addinstance`, `:myaddinstance` | `configdata->text`, ficheros `block_html/content` | — | **MVP** (como "bloque de texto") |
| `login` | Formulario de login en portada | sitio | — | `login:addinstance` | `authlib`, reCAPTCHA | — | omitir |
| `lp` | Planes de aprendizaje a revisar | sitio, curso, my | — | `addinstance`, `myaddinstance` | `core_competency` (plans, competencies) si `core_competency/enabled` | — | v2 (con competencias) |
| `mentees` | Lista de "hijos/tutorados" del usuario | todo salvo tag | — | `mentees:addinstance`, `:myaddinstance` | `role_assignments`⨝`context(CONTEXT_USER)`⨝`user` | — | v2 (padres/tutores) |
| `myoverview` | **Mis cursos** (tarjetas/lista, filtros, favoritos, ocultos) | **solo my** | — | `myoverview:myaddinstance` | WS `core_course_get_enrolled_courses_by_timeline_classification`, `enrol_get_my_courses`, `user_lastaccess`, `favourite`, prefs de usuario | prefs `block_myoverview_*` | **MVP** |
| `myprofile` | Datos del usuario en bloque | todo | — | `addinstance`, `myaddinstance` | `user` + campos de perfil | — | omitir |
| `navigation` | Árbol de navegación legacy | todo | — | `addinstance`, `myaddinstance` | `global_navigation` (árbol PHP) | pref `nav_in_tab_panel_globalnav*` | omitir |
| `news_items` | Últimos mensajes del foro de avisos | curso/todo | — | `addinstance`, `myaddinstance` | `forum_get_course_forum($id,'news')`, `forum_discussions`, `forum_posts` | — | v2 (anuncios) |
| `online_users` | Usuarios activos en los últimos N min (def. 5) | todo | — | `addinstance`, `myaddinstance`, `online_users:viewlist` | `user.lastaccess` (sitio) / `user_lastaccess.timeaccess` (curso), `user_preferences` (visibilidad), grupos | — | omitir |
| `private_files` | Árbol de "Mis archivos privados" | todo | — | `addinstance`, `myaddinstance` | `files` (`component='user', filearea='private'`) | — | v2 |
| `recent_activity` | Cambios desde el último acceso (altas/ediciones/borrados + actividad por módulo) | todo salvo my/tag | **`block_recent_activity`** (id, courseid, cmid, timecreated, userid, action, modname) | `addinstance`, `viewaddupdatemodule`, `viewdeletemodule` | tabla propia + callbacks `mod_X_print_recent_activity` | Observers `db/events.php`; tarea `cleanup` (hora aleatoria diaria) | v2 |
| `recentlyaccessedcourses` | Cursos accedidos recientemente | **my** | — | `myaddinstance` | WS `core_course_get_recent_courses` → `user_lastaccess` | — | **MVP** |
| `recentlyaccesseditems` | Últimas actividades/recursos visitados | **my** | **`block_recentlyaccesseditems`** (courseid, cmid, userid, timeaccess; único `userid,courseid,cmid`) | `myaddinstance` | Observer de `course_module_viewed` / `course_module_deleted` | Evento (escritura en cada vista) | v2 |
| `rss_client` | Titulares de feeds RSS | todo salvo tag | **`block_rss_client`** (userid, title, preferredtitle, description, shared, url, skiptime, skipuntil) | `addinstance`, `myaddinstance`, `manageownfeeds`, `manageanyfeeds` | SimplePie (`lib/simplepie`) | Tarea `refreshfeeds` cada 5 min; back-off 5 min→×2→máx 12 h | omitir |
| `search_forums` | Buscador de foros | sitio, curso | — | `search_forums:addinstance` | `mod_forum` search | — | omitir |
| `section_links` | Enlaces a secciones (weeks/topics) | `course-view-weeks/topics/section-*` | — | `section_links:addinstance` | `course_format::get_last_section_number` | — | omitir |
| `selfcompletion` | Botón "marcar curso completo" (criterio self) | curso | — | `selfcompletion:addinstance` | `completion_info` + criterio `self` | — | omitir |
| `settings` | Administración legacy (árbol de ajustes) | todo | — | `addinstance`, `myaddinstance` | `settingsnav` | pref `nav_in_tab_panel_settingsnav*` | omitir |
| `site_main_menu` | Actividades de la sección 0 en portada | sitio | — | `site_main_menu:addinstance` | modinfo | — | omitir |
| `social_activities` | Foro social en formato social | `course-view-social` | — | `social_activities:addinstance` | modinfo | — | omitir |
| `starredcourses` | Cursos marcados con estrella | **my** | — | `myaddinstance` | WS propio `block_starredcourses_get_starred_courses`; `favourite` | — | **MVP** (junto a myoverview) |
| `tag_flickr` | Fotos Flickr por tag | solo páginas `tag` | — | `addinstance` | API externa Flickr | — | omitir |
| `tag_youtube` | Vídeos YouTube por tag | solo `tag` | — | `addinstance` | API Google | — | omitir |
| `tags` | Nube de etiquetas | todo | — | `addinstance`, `myaddinstance` | `core_tag_tag`; `usetags` | — | omitir |
| `timeline` | **Línea de tiempo** (próximas entregas) | **solo my** | — | `timeline:myaddinstance` | WS `core_calendar_get_action_events_by_*` | prefs `block_timeline_user_*` | **MVP** |

> [!note] Solo 3 bloques crean tablas propias en 5.0 (`recent_activity`, `recentlyaccesseditems`, `rss_client`). Los demás guardan su estado en `configdata` serializado, en `user_preferences` o reutilizan tablas del core.

## 3. Análisis detallado de los bloques relevantes

### 3.1 `timeline` — Línea de tiempo (el bloque más importante del dashboard)

- PHP (`blocks/timeline/block_timeline.php:48-67`): lee **3 preferencias de usuario** — `block_timeline_user_sort_preference`, `…_filter_preference`, `…_limit_preference` — y renderiza `\block_timeline\output\main` (mustache). Solo en `my` (`applicable_formats` L≈74).
- Constantes (`blocks/timeline/lib.php:29-41`): orden `sortbydates` (por defecto) | `sortbycourses`; filtro `all` | `overdue` | `next7days` (por defecto) | `next30days` | `next3months` | `next6months`; límite por defecto 5 (`BLOCK_TIMELINE_ACTIVITIES_LIMIT_DEFAULT`). En `main.php`: `COURSES_PER_PAGE = 2` en modo por-cursos.
- Desplazamientos de fecha (`classes/output/main.php`, `get_filter_offsets`): `all`/`overdue` usan `daysoffset=-14` (retrasadas hasta 14 días atrás; `overdue` limita a 1 día); el resto `offset=0` y `dayslimit` 7/30/90/180.
- JS (`blocks/timeline/amd/src/calendar_events_repository.js:61,106,152`) llama a tres WS: `core_calendar_get_action_events_by_course`, `…_by_courses`, `…_by_timesort`.
- **Back-end real** (`calendar/externallib.php:432` → `calendar/classes/local/api.php:127` → `calendar/classes/local/event/data_access/event_vault.php:201`):
  1. Cursos del usuario: `enrol_get_all_users_courses($user->id, $limittononsuspendedevents)` + sus grupos (`groups_get_user_groups`) + siempre el sitio (`SITEID`).
  2. Consulta `event` con `type = CALENDAR_EVENT_TYPE_ACTION (1)`, rango por **`timesort`** (índice `type, timesort`, `lib/db/install.xml:507`), paginación por **cursor** (`aftereventid`, `limitnum`=20 por defecto).
  3. Estrategia de recuperación (`calendar/classes/local/event/strategies/raw_event_retrieval_strategy.php:320-350`): agrupa por `modulename, instance, eventtype` y toma `MIN(priority)` → así un *override* de fecha (usuario/grupo) tapa el evento base.
  4. Cada fila pasa por callbacks del módulo (`calendar/classes/local/event/container.php:283` `core_calendar_provide_event_action` → genera la **acción** "Enviar tarea"/"Intentar cuestionario" con su URL y `actionable`; `:327` `core_calendar_is_event_visible`). Eventos de "finalización esperada" solo se muestran si el usuario no la ha completado (`container.php:177-187`).
- Tabla `event` (`lib/db/install.xml:469-509`): `name, description, courseid, categoryid, groupid, userid, repeatid, component, modulename, instance, type, eventtype, timestart, timeduration, timesort, visible, uuid, sequence, priority, location`.

> [!example] Equivalente PostgreSQL para la nueva plataforma
> No replicar el modelo de "eventos materializados + callbacks". Calcular la lista de pendientes **por consulta** sobre las entidades (tareas, cuestionarios…) con una vista/consulta unificada:
> `SELECT a.id, a.course_id, a.kind, a.title, a.due_at, EXISTS(entrega) AS done FROM activity a JOIN enrollment e ON e.course_id=a.course_id AND e.user_id=:u AND e.status='active' LEFT JOIN activity_override o ON o.activity_id=a.id AND (o.user_id=:u OR o.group_id IN (mis grupos)) WHERE COALESCE(o.due_at,a.due_at) BETWEEN :from AND :to AND a.visible ORDER BY due_at, a.id LIMIT 20` con paginación keyset `(due_at,id)`. Índice `(course_id, due_at)`.

### 3.2 `myoverview` — Mis cursos

- Solo `my` (`blocks/myoverview/block_myoverview.php:74`), único permiso `myoverview:myaddinstance`. Se instala en la página `__courses` (`my/courses.php`, ver [[moodle-profundo-plantillas-pagina-bloques]]).
- Preferencias de usuario registradas en `blocks/myoverview/lib.php:81+` (con `permissioncallback = is_current_user`): `block_myoverview_user_grouping_preference` (por defecto `all`; valores `allincludinghidden, all, inprogress, future, past, favourites, hidden, customfield`), `…_sort_preference` (`title`, `lastaccessed` por defecto, `shortname`), `…_view_preference` (`card` por defecto, `list`, `summary`), paginación 12/24/48/96/todo, y la regex `block_myoverview_hidden_course_<id>` (0/1) para **ocultar un curso**.
- WS: `core_course_get_enrolled_courses_by_timeline_classification` (`course/externallib.php:4048`). Algoritmo:
  1. `course_get_enrolled_courses_for_logged_in_user()` (`course/lib.php:4057`) es un **Generator** que llama a `enrol_get_my_courses()` en bloques de `COURSE_DB_QUERY_LIMIT=1000`.
  2. Filtra **en PHP** con `course_filter_courses_by_timeline_classification()` (`course/lib.php:4154`), `…_by_favourites`, `…_by_customfield`.
  3. Clasificación (`course/lib.php:3947-3984`): *past* si `enddate` (+periodo de gracia) < ahora **o** el usuario completó el curso; *future* si `startdate` > ahora; en otro caso *inprogress*. Hay un hook `extend_course_classify_for_timeline` para plugins.
  4. Favoritos vía servicio `core_favourites` (componente `core_course`, tipo `courses`; tabla `favourite`); ocultos vía `user_preferences`.
  5. Orden por último acceso: `LEFT JOIN user_lastaccess ul ON ul.courseid=c.id AND ul.userid=:u` (`lib/enrollib.php:752`).
- Exporta con `course_summary_exporter` (id, fullname, shortname, summary, imagen de portada, progreso, `isfavourite`, `hidden`, categoría, `enddate`, `visible`).

> [!example] Lección SQL
> Hacer la clasificación y el filtrado **en SQL**: `WHERE (c.end_date IS NULL OR c.end_date >= now()) AND (c.start_date IS NULL OR c.start_date <= now()) AND NOT completed` + `LEFT JOIN course_favourite` + `LEFT JOIN user_course_pref`. Moodle lo hace en PHP con un tope de 1000 cursos por la imposibilidad de expresar completitud y plugins en una sola consulta.

### 3.3 `recentlyaccessedcourses` y `starredcourses`

- `recentlyaccessedcourses` (`block_recentlyaccessedcourses.php:47-66`): contenedor mustache + JS (`amd/src/main.js`). WS `core_course_get_recent_courses(userid, limit, offset, sort)` (`course/externallib.php:4357`): valida contexto de usuario y que `$userid == $USER->id` (o `moodle/user:viewalldetails`), usa `course_get_recent_courses` → `user_lastaccess`. Devuelve `course_summary_exporter` con `isfavourite`.
- `starredcourses` (`blocks/starredcourses/classes/external.php`): WS propio `block_starredcourses_get_starred_courses` sobre `favourite`.
- **`user_lastaccess(userid, courseid, timeaccess)`** se actualiza en `require_login()` al entrar a un curso → es la fuente de "recientes".

### 3.4 `calendar_month` / `calendar_upcoming`

- `calendar_month` (`blocks/calendar_month/block_calendar_month.php:38-72`): `\calendar_information::create(time(), $courseid, $categoryid)` → `calendar_get_view($calendar,'monthblock', isloggedin())` → plantilla mustache + `js_call_amd('core_calendar/popover')`; pie con enlace "calendario completo". Contexto: en `/my` usa `courseid=SITEID` (eventos de todos mis cursos); en un curso solo ese curso.
- `calendar_upcoming` (`block_calendar_upcoming.php:38-72`): igual con vista `upcoming_mini`; enlace a `/calendar/view.php?view=upcoming`.
- Visibilidad de eventos: se calcula por `courseid IN (mis cursos)`, `groupid IN (mis grupos)`, `userid=yo`, `categoryid`, y filtro `visible`. Ver detalle de tipos de evento (`user/course/group/category/site`) en [[moodle-mensajeria-calendario-social]].

### 3.5 `completionstatus`

- Solo curso (`block_completionstatus.php:37-48`). Flujo (`:40-200`): comprueba `completion_info::is_enabled_for_site()` y `->is_enabled()` (si no, solo el editor ve un aviso); `get_completions($USER->id)` carga criterios; solo si el usuario `is_tracked_user`.
- Agrega: **actividades** (criterio tipo `ACTIVITY`, solo las `get_user_activities_with_completion` visibles → "x de y"), **prerrequisitos de curso** (tipo `COURSE`) y el resto como filas individuales; estado global con `is_course_complete`, `count_course_user_data`, y `completion_completion` (aviso `pending_update` si hay cambios no reflejados en BD).
- Datos: `course_completion_criteria`, `course_completion_crit_compl`, `course_completions`, `course_modules_completion`. Ver [[moodle-finalizacion-competencias-insignias]].

### 3.6 `activity_results`

- Config de instancia: `activitygradeitemid`, `showbest`, `showworst`, `usegroups`, `nameformat` (completo/ID/anónimo), `gradeformat` (porcentaje/fracción/absoluto/escala) — formulario `blocks/activity_results/edit_form.php:69-82` con valores por defecto/bloqueo del admin (`config_*_locked`).
- Lógica (`block_activity_results.php:143-…`): resuelve el `grade_item` → exige `gradetype` VALUE o SCALE → carga todas las notas finales (`:205`, sin LIMIT; se ordena en PHP) → si `usegroups` y modo de grupo es VISIBLEGROUPS (o SEPARATE con `accessallgroups`) calcula **promedio por grupo** (JOIN `groups`⨝`groups_members`) y muestra mejores/peores grupos; si no, usuarios. Respeta `activity->hidden` y anonimiza según `nameformat`.
- Riesgo de rendimiento: lee todas las notas del ítem en cada vista. Alternativa: `SELECT … ORDER BY final_grade DESC LIMIT n` y agregados `AVG() GROUP BY group_id`.

### 3.7 `html` — bloque de texto con ficheros

- `block_html.php:51-82`: lee `config->text`, reescribe `@@PLUGINFILE@@` con `file_rewrite_pluginfile_urls($text,'pluginfile.php',$this->context->id,'block_html','content',NULL)` y llama `format_text(..., FORMAT_HTML o el guardado, $filteropt)` con `overflowdiv=true`. **`noclean=true` si `content_is_trusted()`**.
- `content_is_trusted()` (`:167-193`): solo es confiable (permite JS) cuando el bloque vive en el dashboard privado del propio usuario (`CONTEXT_USER` + `$SCRIPT==='/my/index.php'` o WS de la misma página); en perfil público **nunca**; en otros contextos la confianza depende de `trusttext`. 
- Guardado (`instance_config_save`, `:132-141`): `file_save_draft_area_files($data->text['itemid'], $this->context->id, 'block_html', 'content', 0, ['subdirs'=>true], $data->text['text'])` — es el patrón estándar de **draft area → área definitiva** (ver [[moodle-profundo-editores-media]]). `instance_delete()` borra `block_html` del contexto (`:143-148`). `block_html_pluginfile` en `blocks/html/lib.php:34` sirve los ficheros.
- Tiene `has_config` con un único ajuste global `block_html_allowcssclasses` (permite al editor añadir clases CSS al bloque; `blocks/html/settings.php:28`). Ventana "reciente" por defecto de `recent_activity`: `COURSE_MAX_RECENT_PERIOD = 172800` s = 2 días (`course/lib.php:41`).

### 3.8 `mentees`

- SQL exacto (`block_mentees.php:61`): `FROM role_assignments ra, context c, user u WHERE ra.userid = :yo AND ra.contextid = c.id AND c.instanceid = u.id AND c.contextlevel = CONTEXT_USER ORDER BY <orden de nombres>`. Es decir, un "mentor" es quien tiene **un rol asignado en el contexto de usuario del tutorado** (rol típico "Parent"). Muestra `<ul>` con enlaces al perfil.
- El permiso de ver notas/actividad del hijo proviene de las capabilities del rol en ese contexto (p. ej. `moodle/user:viewdetails`), ver [[moodle-contextos-roles-capabilities]].
- Para la nueva plataforma: tabla `guardian_link(guardian_user_id, student_user_id, relation, verified_at)` con reglas explícitas en vez de roles contextuales.

### 3.9 `recent_activity`

- Observers de `\core\event\course_module_created/updated/deleted` insertan en `block_recent_activity` (action 0/1/2: `CM_CREATED/UPDATED/DELETED`). La consulta (`block_recent_activity.php:127-160`) usa `GROUP BY cmid` con `MIN(action)/MAX(action)` para netear "creado y borrado en el intervalo".
- `get_timestart()` (`:86-96`): `now - COURSE_MAX_RECENT_PERIOD` redondeado a 100 s, o el último acceso al curso (`$USER->lastcourseaccess`) si es más reciente.
- Además delega por módulo en `component_callback('mod_X','print_recent_activity',…)` (`:197-213`) — cada actividad pinta sus propios novedades (foros, wikis…).
- Tarea `\block_recent_activity\task\cleanup` (diaria, hora aleatoria `R`) purga filas antiguas.

### 3.10 `rss_client` y `glossary_random` (como ejemplos de lo que NO copiar)

- `rss_client`: tabla propia `block_rss_client`; la instancia guarda `config->rssid[]`; la tarea `refreshfeeds` (`*/5`) recorre **todos** los feeds con `skipuntil`; back-off exponencial `max(5 min, skiptime*2)` hasta 12 h (`classes/task/refreshfeeds.php:41,143-149`). Riesgo SSRF → usa `curl_security_helper`.
- `glossary_random`: guarda el HTML renderizado **dentro de `configdata`** (`config->cache`) y reescribe la instancia al caducar (`nexttime = medianoche + DAYSECS*refresh`) — escritura en BD durante una petición de lectura: anti-patrón.

### 3.11 `navigation` / `settings` (legacy)

- Construyen el árbol PHP `global_navigation`/`settingsnav` (`block_navigation.php:123`, `block_settings.php:105`), con AJAX de expansión (`block_navigation/navblock`), preferencias de acoplado `nav_in_tab_panel_*` y redirecciones `?dock/undock`. En Boost 5.0 no se pueden añadir (`unaddableblocks`) porque la UI usa **navegación primaria + secundaria + índice de curso** (ver [[moodle-ux-temas-navegacion]]).

### 3.12 Otros con lógica propia relevante

| Bloque | Detalle verificado |
|---|---|
| `online_users` | `classes/fetcher.php:69-115`: usa `user.lastaccess > :timefrom` (sitio) o `user_lastaccess` (curso), `MAX()` si hay agrupación por grupos, y respeta preferencia de privacidad (`up.value`=1). Config `block_online_users_timetosee` (min). Máx. 50 usuarios en lista; botón "mensaje" si `moodle/site:sendmessage`. |
| `comments` | Usa el API `comment` con `area='page_comments'`, `itemid=0`, `component='block_comments'`; `set_view_permission(true)`; si `usecomments` está apagado solo el editor ve aviso (`block_comments.php:46-85`). |
| `private_files` | `renderer->private_files_tree()` + modal `core_user/private_files` si `moodle/user:manageownfiles` (`block_private_files.php:43-76`). |
| `badges` | `numberofbadges` por defecto 10; en sitio `courseid=null` (todas). |
| `news_items` | Obtiene el foro `news` del curso (`forum_get_course_forum`), exige `mod/forum:viewdiscussion`, ordena con `forum_get_default_sort_order(true,'p.modified','d',false)`, enlaza a crear tema si `forum_user_can_post_discussion`. |
| `course_summary` | Usa `noclean=true` (`block_course_summary.php:~58`): HTML del resumen sin purificar — confía en que `course.summary` solo lo edita personal autorizado. |
| `lp` | Se oculta si `core_competency/enabled` está apagado o el usuario es invitado (`block_lp.php:60-80`). |

## 4. Priorización para la nueva plataforma

| Prio. | Widgets | Motivo |
|---|---|---|
| **MVP** | `myoverview` (mis cursos + filtros + favoritos + ocultar), `timeline` (próximas entregas), `recentlyaccessedcourses`, `starredcourses` (pueden fusionarse en "Mis cursos"), `calendar_month`, `html` (texto/anuncio configurable) | Es el contenido del dashboard por defecto de Moodle (`blocks_add_default_system_blocks`: `lib/blocklib.php:2779+` → `timeline`, `calendar_month`, `recentlyaccesseditems` y `myoverview`). |
| **v2** | `calendar_upcoming`, `completionstatus` (progreso), `activity_results`, `badges`, `news_items` (anuncios), `recent_activity`, `recentlyaccesseditems`, `private_files`, `mentees`, `lp`, `globalsearch` | Dependen de módulos que llegan después (completitud, insignias, competencias, búsqueda). |
| **omitir** | `navigation`, `settings`, `activity_modules`, `section_links`, `site_main_menu`, `social_activities`, `course_list`, `course_summary`, `login`, `admin_bookmarks`, `blog_*`, `tags`, `tag_flickr`, `tag_youtube`, `rss_client`, `glossary_random`, `online_users`, `comments`, `myprofile`, `feedback`, `search_forums`, `selfcompletion`, `accessreview` | Los cubre la navegación del SPA, páginas dedicadas o son funcionalidades marginales/legacy. |

## Lecciones para la nueva plataforma

1. **Widget = componente React + endpoint REST**, no HTML en el servidor. Moodle ya migró sus bloques del dashboard a ese patrón (PHP vacío + WS + mustache en cliente).
2. **Registro de widgets** (`widget_type`: clave, ámbitos permitidos `dashboard|course|home`, permiso de añadir, `config_schema` JSON) + **instancias** (`widget_instance`: `scope_type`, `scope_id`, `region`, `weight`, `config jsonb`). Reemplaza `block_instances.configdata` (PHP serializado base64): **nunca serializar objetos**; usar `jsonb` validado.
3. **Preferencias por usuario como `jsonb`** (`user_preference`): Moodle guarda sort/filter/view/ocultos como filas en `user_preferences` con regex (`block_myoverview_hidden_course_<id>`); mejor una tabla `user_course_state(user_id, course_id, hidden, favourite, last_access_at)`.
4. **"Pendientes" = consulta, no eventos materializados**: evitar `event` + callbacks por módulo + `timesort`; resolver con `UNION`/vista sobre las entidades y paginación keyset (3.1).
5. **Clasificar cursos en SQL** (en curso / futuro / pasado / completado) y paginar; Moodle lo hace en PHP con tope 1000.
6. **No guardar caché dentro de la configuración** (`glossary_random`) ni escribir en lecturas; usar Redis/Caffeine con TTL.
7. **Seguridad del bloque HTML**: sanitizar siempre en servidor; solo permitir JS "confiable" en el dashboard privado del propio usuario (regla de `content_is_trusted`) o directamente nunca.
8. **Tareas programadas**: solo `recent_activity.cleanup`, `rss_client.refreshfeeds` y observers; en Spring usar `@Scheduled` + eventos de dominio.
9. Evitar tablas por widget salvo que haya historial real (3 de 39 en Moodle).

## Rutas clave en el código

- `blocks/moodleblock.class.php` (L217 `get_content_for_output`, L401 `applicable_formats`, L461/518 configdata)
- `lib/blocklib.php` (L202 `get_addable_blocks`, L439 unaddable, L659 `load_blocks`, L2239 `matching_page_type_patterns`, L2742 `blocks_add_default_course_blocks`, L2779 `blocks_add_default_system_blocks`)
- `lib/db/install.xml` L2776 `block_instances`, L2801 `block_positions`, L469 `event`, L829 `my_pages`
- `blocks/timeline/{block_timeline.php,lib.php,classes/output/main.php,amd/src/calendar_events_repository.js}`
- `calendar/externallib.php:432`, `calendar/classes/local/api.php:127`, `calendar/classes/local/event/data_access/event_vault.php:201`, `calendar/classes/local/event/container.php:283,327`, `calendar/classes/local/event/strategies/raw_event_retrieval_strategy.php:320-350`
- `blocks/myoverview/{block_myoverview.php,lib.php,classes/output/main.php}`; `course/externallib.php:4048,4357`; `course/lib.php:3947,4057,4154,4523`
- `blocks/recentlyaccessedcourses`, `blocks/starredcourses/classes/external.php`, `blocks/recentlyaccesseditems/db/{install.xml,events.php}`
- `blocks/completionstatus/block_completionstatus.php:40`; `blocks/activity_results/block_activity_results.php:143,205`; `blocks/html/block_html.php:51,132,167`; `blocks/mentees/block_mentees.php:61`; `blocks/recent_activity/{block_recent_activity.php,db/{events,tasks,install.xml}}`; `blocks/rss_client/classes/task/refreshfeeds.php`; `blocks/online_users/classes/fetcher.php:69`
- `theme/boost/settings.php:30-34` (unaddableblocks)
