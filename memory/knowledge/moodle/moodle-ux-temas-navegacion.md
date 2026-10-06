---
tipo: conocimiento
estado: vigente
fecha: 2026-10-06
tags: [moodle, moodle5, ux, temas, boost, scss, navegacion, reactive]
---

# Moodle 5.0 - Experiencia de usuario, temas y navegacion

Parte de [[moodle-00-mapa]]. Relacionado: [[moodle-actividades-bloques-filtros-editores]], [[moodle-curso-modelo-datos-y-formatos]] (formatos de curso), [[moodle-operacion-despliegue]] (cache de temas/JS), [[moodle-seguridad-privacidad]] (accesibilidad), [[moodle-mapa-conceptos-glosario]].

> [!info] Alcance
> Moodle 5.0.11. El front-end es **servidor-renderizado (PHP + Mustache)** con "islas" de JS AMD/ES6 y un framework reactivo solo en la edicion de curso. No es una SPA.

## 1. Temas disponibles (core 5.0)

`theme/` solo contiene **dos temas**: `boost` y `classic` (verificado: `ls theme/` -> `boost`, `classic` + scripts `styles.php`, `javascript.php`, `image.php`, `font.php`). No hay `boost_union` ni otros en core (son plugins comunitarios).

| Tema | Rol |
|---|---|
| `theme/boost` | tema por defecto moderno: Bootstrap **5.3.3** (`theme/boost/thirdpartylibs.xml`), FontAwesome 6, layout de **drawers** (cajones laterales), navegacion primaria/secundaria |
| `theme/classic` | **tema hijo de boost** (`$THEME->parents = ['boost']`, `theme/classic/config.php` L167): vuelve al estilo "Clean" con bloques y barra de navegacion tradicional; solo anade SCSS y plantillas |

Ajustes de Boost (`theme/boost/settings.php`): presets (`default`, `plain` en `theme/boost/scss/preset/`), SCSS inicial/final personalizado, color de marca (`brandcolor`), imagen de fondo/login, y `$CFG->themeorder` (`course`, `category`, `session`, `user`, `cohort`, `site`) para elegir tema por curso/categoria/cohorte/usuario (`course.theme`, `course_categories.theme`, `cohort.theme`, `user.theme`; `allowcoursethemes`, `allowuserthemes`...).

## 2. Pipeline de estilos y activos

```
theme/boost/scss/{preset/default.scss + moodle/*.scss + bootstrap/ + fontawesome/}
   -> theme/boost/lib.php::theme_boost_get_main_scss_content($theme)    # elige preset, inyecta variables y SCSS extra
   -> lib/classes/scss.php (core_scss, scssphp)  -> CSS (postprocess: autoprefixer en theme/boost/classes/autoprefixer.php, lib/classes/rtlcss.php para RTL)
   -> cache en moodledata (localcache) + MUC `postprocessedcss`  -> servido por theme/styles.php
```

- `theme/boost/scss/moodle/*.scss` (52 ficheros): un parcial por area (`courseindex.scss`, `drawer.scss`, `primarynavigation.scss`, `secondarynavigation.scss`, `tertiarynavigation.scss`, `moremenu.scss`, `blocks.scss`, `grade.scss`, `question.scss`, `message.scss`, `reportbuilder.scss`, `tool_usertours.scss`, `toasts.scss`, `sticky-footer.scss`, `process-monitor.scss`...). Hay un parcial `bs4-compat.scss` (compat. de clases Bootstrap 4 para plugins que aun no migraron: la migracion BS4->BS5 se completo en 5.0).
- `$THEME->scss = function($theme) { return theme_boost_get_main_scss_content($theme); }` -> los temas hijos declaran `$THEME->parents` y `$THEME->extrascsscallback`, `$THEME->prescsscallback` (variables Bootstrap) y `$THEME->precompiledcsscallback`.
- Modo desarrollador: `themedesignermode`, `cachejs=false`, `cachetemplates=false`, purga `admin/cli/purge_caches.php --theme`; build offline `admin/cli/build_theme_css.php`; grunt (`Gruntfile.js`, `package.json`) compila AMD/ES6 (`amd/src` -> `amd/build`), SCSS y valida.
- Iconos: sistema `pix_icon` con mapeo FontAwesome (`fontawesomeiconmapping` MUC), `\core\output\icon_system_fontawesome`.

## 3. Layouts de pagina (`pagelayouts`)

Cada pagina PHP declara `$PAGE->set_pagelayout('...')`; el tema mapea el nombre a un fichero de `layout/` (`theme/boost/config.php`, `$THEME->layouts`):

| Layout | Fichero | Regiones / opciones |
|---|---|---|
| `base`, `standard`, `course`, `coursecategory`, `incourse`, `frontpage`, `admin`, `mycourses`, `mydashboard`, `mypublic`, `report` | `layout/drawers.php` | `side-pre` (bloques); `frontpage` y otras con `nonavbar`; `course` con `langmenu`; `mydashboard` con `langmenu`+`nocontextheader`; **`activityheader`** configura cabecera de actividad (titulo, descripcion, indicadores de finalizacion) por layout |
| `login` | `layout/login.php` | formulario centrado, `nologinlinks` |
| `popup` | `layout/columns1.php` | sin navegacion (`nofooter`, `nonavbar`, `nocustommenu`) |
| `frametop` | `columns1.php` | marcos |
| `embedded` | `layout/embedded.php` | contenido embebido (iframes, H5P, LTI) |
| `maintenance` | `layout/maintenance.php` | modo mantenimiento |
| `print` | `columns1.php` | impresion |
| `redirect`, `secure` | `embedded.php`, `secure.php` | SEB / examen seguro (`secure` sin navegacion) |

Plantillas: `theme/boost/templates/` (`drawers.mustache`, `drawer.mustache`, `columns2.mustache`, `navbar.mustache`, `footer.mustache`, `head.mustache`, `language_menu.mustache`, `courseindexdrawercontrols.mustache`, `blocks-drawer.mustache`...). El motor es **Mustache** (`lib/templates/` + `*/templates/`, 338 ficheros entre `lib/amd/src` y `lib/templates`), con renderizado JS compartido (`core/templates` en el cliente, mismas plantillas). `$OUTPUT`, `core_renderer` (`lib/classes/output/core_renderer.php`, `theme/boost/classes/output/core_renderer.php`), `renderable`/`templatable` + `export_for_template()`; **hooks de salida** `core\hook\output\{before_standard_head_html_generation, before_footer_html_generation, after_http_headers, before_http_headers, ...}` (`lib/classes/hook/output/`).

## 4. Navegacion

| Elemento | Implementacion |
|---|---|
| **Navegacion primaria** (barra superior: Inicio, Panel, Mis cursos, Administracion del sitio, enlaces custom) | `lib/classes/navigation/views/primary.php` (`\core\navigation\views\primary::initialise()`), `$CFG->custommenuitems`, "more menu" responsive (`theme/boost/scss/moodle/moremenu.scss`, `core/moremenu` JS) |
| **Navegacion secundaria** (pestanas de contexto: Curso, Participantes, Calificaciones, Informes, Configuracion... o Ajustes/Permisos/Actividad en una actividad) | `lib/classes/navigation/views/secondary.php`; el modulo la extiende via `<mod>_extend_settings_navigation` o hooks; `$PAGE->secondarynav` |
| **Navegacion terciaria** (selector/acciones debajo de las pestanas: filtro de grupo, "Anadir actividad", etc.) | `tertiarynavigation.scss`, renderables `core\output\select_menu`, `action_bar` |
| **Indice del curso** (arbol izquierdo colapsable con secciones/actividades y estado de finalizacion) | `course/format/templates/local/courseindex/{courseindex,section,cm,cmcompletion,drawer}.mustache`, JS reactivo `core_courseformat/local/courseindex/*`; drawer izquierdo `drawer-open-index` (preferencia `drawer-open-index` en `user_preferences`) |
| **Drawer derecho de bloques** | `blocks-drawer.mustache`, `drawer-open-block`; boton "Abrir cajon de bloques" |
| **Menu de usuario** | `core\output\user_menu` + `core_user\output\myprofile`; opciones del hook `core_user\hook\extend_user_menu`; "Cambiar rol a...", "Entrar como", "Cerrar sesion" (requiere `sesskey`) |
| **Breadcrumbs** | `navbar.mustache` + `theme/boost/classes/boostnavbar.php` (`core\navigation\...navigation_node`) |
| **Busqueda global** | `search/` + bloque; `core/search` |
| Notificaciones/mensajes | popovers `message_popup` (`message/output/popup`): `popover-region.scss`, polling AJAX; canales de salida `message/output/{popup,email,airnotifier,sms}` (`sms` es nuevo en 5.0) |
| Idioma | `language_menu.mustache` |

## 5. Curso moderno (5.0)

- **Course editor reactivo**: `course/format/amd/src/local/courseeditor/{courseeditor,mutations,exporter,contenttree,dndsection,dndcmitem,fileuploader}.js` sobre el framework propio `lib/amd/src/local/reactive/{reactive,basecomponent,statemanager,dragdrop,debug,debugpanel,logger,overlay}.js` (estado inmutable observable tipo store + componentes que se re-renderizan por diffs; el servidor devuelve **state updates** JSON mediante los web services `core_courseformat_*` (`course/format/classes/stateactions.php`, `stateupdates.php`)). Acciones: mover/duplicar/eliminar/ocultar secciones y actividades, drag & drop, subir ficheros arrastrando, edicion en linea de nombres, edicion masiva (`bulkedittoggler`, `bulkedittools`).
- **Formatos de curso** (`course/format/`): `topics`, `weeks`, `social`, `singleactivity` (+ `formatlegacy`) -- extensibles; `base.php` (`core_courseformat\base`) con `get_course_format_options()`, `ajax_section_move()` etc. Plantillas en `course/format/templates/local/content/*` (`section`, `cm`, `delegatedsection`, `sectionnavigation`).
- **Subsecciones** (`mod/subsection`, `course/format/classes/sectiondelegate.php`, `sectiondelegatemodule.php`): una seccion delegada a un modulo; guardada en `course_sections.component/itemid` (ver [[moodle-modelo-datos-catalogo]]).
- **Course overview page** (nuevo en 5.0): `course/overview.php` (copyright 2025, `moodle/course:viewoverview`) + `course/format/classes/output/local/overview/{overviewpage,overviewtable,activityname}.php` y `core_courseformat\activityoverviewbase`; cada actividad aporta su tabla de "resumen" con `mod/<mod>/classes/courseformat/overview.php` (en 5.0.11: `assign`, `feedback`, `workshop`); evento `course_overview_viewed`. Es la vista tabular "por tipo de actividad" para docentes y alumnos (entregas pendientes, estado, fechas).
- **Disponibilidad y finalizacion visibles**: `course_modules.availability` (JSON) mostrado como chips; "activity dates" (`lib/classes/activity_dates.php`), condiciones de finalizacion (`course.showcompletionconditions`), botones de finalizacion manual (`cmcompletion.mustache`).
- **Cabecera de actividad** estandar (`activityheader` layout option, `core_course\output\activity_header`): titulo, descripcion, fechas, estado de finalizacion, y barra secundaria.
- **Banco de preguntas como modulo** (`mod/qbank`): UI de banco por actividad/curso (plugins `question/bank/*`, 19 sub-plugins de columnas/acciones).

## 6. Panel (Dashboard) y bloques

- `my/index.php` (panel), `my/courses.php` ("Mis cursos"), `my/indexsys.php` (plantilla por defecto del sitio), `my/classes/` (externals + privacy). Paginas guardadas en tabla `my_pages` (`userid`, `name`, `private`, `sortorder`) con **instancias de bloque** (`block_instances`, `block_positions`, `pagetypepattern`).
- Bloques por defecto del panel: `myoverview` (cursos en progreso/futuros/pasados, vista tarjeta/lista/resumen, favoritos, ocultos), `timeline` (proximas entregas/eventos), `calendar_month`, `calendar_upcoming`, `recentlyaccesseditems`, `recentlyaccessedcourses`, `starredcourses`, `badges`, `completionstatus`, `private_files`, `online_users`, `news_items`, `tags`, `rss_client`, `html`... (~42 plugins `blocks/*`).
- Reinicio global: `admin/cli/dashboard_reset.php`; permitir personalizacion (`moodle/my:manageblocks`).
- **No hay un "Learner dashboard" distinto en 5.0**: lo mas cercano son `block_myoverview` + `block_timeline` + `course/overview.php`.

## 7. Editor, ayudas y usabilidad

- **TinyMCE 7.7.1** (`lib/editor/tiny/`, `\editor_tiny\manager`, `editor_tiny\plugin`): plugins Moodle en `lib/editor/tiny/plugins/` -- `accessibilitychecker`, `aiplacement` (asistente IA en editor, `ai/placement/editor`), `autosave`, `equation`, `h5p`, `html`, `link`, `media`, `noautolink`, `premium` (plugins premium de Tiny), `recordrtc`. **Atto fue eliminado**: `lib/editor/` solo tiene `tiny` y `textarea` (+ tema SCSS `$THEME->editor_scss`).
- **Plantilla de formularios**: `moodleform` (`lib/formslib.php`) con `repeat_elements`, `add_action_buttons`, `setType()` obligatorio (PARAM_*), ayuda contextual `addHelpButton()` (`*_help`).
- **Notificaciones tipo toast**: `core/toast` (`theme/boost/scss/moodle/toasts.scss`), modales (`core/modal*`), `core/notification`, `core/fragment` (carga de HTML parcial desde servidor), `core/ajax` (llamadas a web services via `lib/ajax/service.php` con `sesskey`), `core/pending` (para tests Behat).
- **User tours** (`admin/tool/usertours`): tours guiados por pagina; tablas `tool_usertours_tours`, `tool_usertours_steps`; filtros de audiencia (`accessdate`, `category`, `course`, `courseformat`, `role`, `theme`, cohorte), exportacion/importacion JSON, 5.0 trae tours por defecto (panel, curso, calendario...). JS en `admin/tool/usertours/amd/src/` con `core/popper2`.
- **Moodle App** (movil, aparte): se conecta por **web services** (`MOODLE_OFFICIAL_MOBILE_SERVICE` = `moodle_mobile_app`; `admin/tool/mobile/`: ajustes de la app, deteccion de URL `admin/tool/mobile/launch.php`, `tokenpluginfile.php`, push `message_airnotifier`; `$CFG->enablemobilewebservice`). Cada plugin declara `db/mobile.php` (`addons`) con plantillas+JS que la app ejecuta (CoreCourseModuleDelegate). Ver [[moodle-webservices-api-externa]].
- **Informes** (Report builder): `reportbuilder/` UI de arrastrar y soltar para informes personalizados (fuentes de datos, filtros, audiencias, programacion) con tablas `reportbuilder_*`.
- **Accesibilidad**: skip links (`lib/templates/skip_links.mustache`), foco gestionado en drawers/modales, bloque `accessreview` + `tool_brickfield` (ver [[moodle-seguridad-privacidad]]).
- **Internacionalizacion visual**: RTL por RTLCSS; selector de idioma; `{{#str}}clave, componente{{/str}}` en Mustache (resuelve cadenas en servidor o via `core/str` en JS con carga perezosa).
- **Telemetria UX**: eventos de `report/...` y `block_recentlyaccesseditems`; `core_userfeedback` (`lib/classes/userfeedback.php`, "Dar feedback" en footer).

## 8. Ciclo de vida de una pagina (para entender el coste)

```
GET /course/view.php?id=2
 config.php -> lib/setup.php (autoload, $DB, $CFG, sesion)
 require_login($course)                      # session, matricula, politicas
 $PAGE->set_pagelayout('course'); $PAGE->set_url(...)
 $format = course_get_format($course); $renderer = $format->get_renderer($PAGE)
 get_fast_modinfo($course)                    # coursemodinfo cache
 $OUTPUT->header()  -> theme layout drawers.php -> navbar + primary/secondary nav + courseindex (Mustache)
 render sections/cms (content output classes) ; $PAGE->requires->js_call_amd('core_courseformat/local/courseeditor','init',...)
 $OUTPUT->footer()  -> JS AMD (requirejs) inline + <script> de require_js, cron-less
```

> [!tip] Idea util
> Todo el estado de edicion del curso se serializa (`courseeditor.getState()`) y las mutaciones son comandos validados en servidor (`stateactions`). Es un buen modelo para el editor de la nueva plataforma: **comandos idempotentes que devuelven un diff de estado**.

## Lecciones para la nueva plataforma

- **Next.js App Router + shadcn/Radix + Tailwind** como equivalente de Boost; definir un **design system con tokens** (`:root` CSS variables, dark mode) en vez de SCSS monolitico; conservar el concepto de *temas por contexto* (sitio, categoria/escuela, curso, cohorte, usuario) como `theme_id` resuelto en el servidor con `themeorder` configurable y cache.
- **Layouts nombrados** (`standard`, `course`, `login`, `embedded`, `secure`...) -> `layout.tsx` anidados por segmento de ruta; reservar un layout `exam/secure` sin navegacion para pruebas con proctoring y un layout `embedded` para iframes/LTI.
- **Navegacion en 3 niveles** (primaria global, secundaria por contexto -- curso/actividad --, terciaria de acciones) es un patron probado: expondrla desde el backend como un **endpoint `GET /api/navigation?context=...`** filtrado por permisos del usuario (como `primary.php`/`secondary.php`), con "more menu" responsivo y breadcrumbs derivados del arbol de contexto.
- **Editor de curso reactivo**: replicar el patron `state + mutations` con TanStack Query/Zustand y drag&drop (dnd-kit); API de **comandos** (`POST /courses/{id}/commands` con `moveSection`, `toggleVisibility`...) que devuelve el delta de estado y soporta *undo*; optimistic updates. Evitar el `sequence` CSV de Moodle (ver [[moodle-modelo-datos-catalogo]]).
- **Indice de curso persistente** (drawer izquierdo colapsable con progreso de finalizacion) y **cabecera de actividad estandar** (fechas, finalizacion, ajustes) deberian ser componentes base; recordar estado del drawer por usuario (`user_preference`).
- **Pagina "Resumen del curso" por tipo de actividad** (`course/overview.php` de 5.0) -> interfaz Java `ActivityOverviewProvider` que cada tipo de actividad implementa para exponer columnas/estado (entregas pendientes, intentos...), y una tabla generica en el front.
- **Dashboard configurable** por widgets (equivalente a bloques): tabla `dashboard_widget(user_id, type, position, config jsonb)` con widgets base (cursos, timeline, calendario, recientes) y plantilla por defecto del sitio; no implementar el sistema generico de bloques por pagina (`block_instances` con `pagetypepattern`) salvo necesidad.
- **Editor rico**: TipTap/Lexical (o TinyMCE) con sanitizado en servidor, autosave, comprobador de accesibilidad y grabacion de audio/video (como `recordrtc`); **tours de usuario** configurables (Driver.js/Shepherd) con audiencia por rol/curso.
- **Accesibilidad e i18n de serie**: componentes accesibles (Radix), toasts `aria-live`, skip links, `prefers-reduced-motion`, dark mode; mensajes ICU; RTL via CSS logical properties. No dejar la accesibilidad para despues como hizo Moodle (bloque `accessreview`/Brickfield nacieron tarde).
- **App movil**: en vez de plantillas ejecutadas por la app (`db/mobile.php`), ofrecer una **PWA** del mismo Next.js + API REST versionada (OpenAPI), reutilizando el router/`apidocs` ya apuntado por Moodle 5.0 (`lib/classes/router`), mas Web Push/FCM para notificaciones.

## Rutas clave en el codigo

- `theme/boost/config.php` (layouts), `theme/boost/lib.php`, `theme/boost/layout/{drawers,columns1,columns2,embedded,login,maintenance,secure}.php`, `theme/boost/templates/*.mustache`, `theme/boost/scss/{preset,moodle,bootstrap,fontawesome}/`, `theme/boost/classes/{boostnavbar,autoprefixer}.php`, `theme/boost/classes/output/core_renderer.php`
- `theme/classic/config.php` (`$THEME->parents = ['boost']`), `theme/{styles,javascript,image,font}.php`
- `lib/classes/navigation/views/{primary,secondary,view}.php`, `lib/classes/output/`, `lib/templates/`, `lib/amd/src/` (`drawer.js`, `modal*.js`, `toast.js`, `fragment.js`, `ajax.js`, `local/reactive/*`)
- `course/format/` (`classes/{base,stateactions,stateupdates,sectiondelegate}.php`, `amd/src/local/{courseeditor,content,courseindex}`, `templates/local/{content,courseindex}`, `classes/output/local/overview/`), `course/view.php`, `course/overview.php`, `course/format/{topics,weeks,social,singleactivity}`
- `my/index.php`, `my/courses.php`, `blocks/{myoverview,timeline,calendar_month,...}`, `lib/blocklib.php` (`block_manager`)
- `lib/editor/tiny/`, `admin/tool/usertours/`, `admin/tool/mobile/`, `reportbuilder/`
- `lib/classes/rtlcss.php`, `lib/classes/scss.php`, `lib/classes/output/icon_system_fontawesome.php`
- `admin/cli/build_theme_css.php`, `admin/cli/purge_caches.php`, `Gruntfile.js`, `package.json`
