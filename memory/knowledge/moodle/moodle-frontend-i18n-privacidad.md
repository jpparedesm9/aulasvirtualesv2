---
tipo: conocimiento
estado: vigente
fecha: 2026-10-06
tags: [moodle, moodle5, output, mustache, boost, javascript, reactive, i18n, privacidad, gdpr]
---

# Moodle 5.0 — Output API, temas, JavaScript, i18n y Privacy API

Capa de presentación y transversales de cumplimiento. Contexto: [[moodle-arquitectura-core]], [[moodle-bootstrap-routing-di]]. Para las APIs que consume el JS ver [[moodle-webservices-api-externa]]; despliegue/build en [[moodle-operacion-despliegue]].

## 1. Output API (renderizado en servidor)

### Piezas
| Pieza | Fichero | Función |
|---|---|---|
| `$OUTPUT` | `bootstrap_renderer` (`lib/classes/output/bootstrap_renderer.php`) → `core_renderer` | Renderer del tema; `header()`, `footer()`, `heading()`, `notification()`, `render_from_template()`, `render($renderable)` |
| Variantes | `core_renderer_ajax`, `core_renderer_cli`, `core_renderer_maintenance` | para `AJAX_SCRIPT`, CLI, mantenimiento |
| Renderers de plugin | `plugin_renderer_base` → `$PAGE->get_renderer('mod_forum')` → `mod/forum/renderer.php` o `classes/output/renderer.php` | un renderer por componente, sobreescribible por el tema |
| Interfaces | `renderable` (marcador), `templatable::export_for_template(renderer_base)`, `named_templatable::get_template_name()` | un objeto "vista" que se exporta a un contexto Mustache |
| Fábrica | `$THEME->rendererfactory = 'theme_overridden_renderer_factory'` (`theme/boost/config.php`) | permite que `theme_boost\output\core_renderer` sobreescriba renderers |
| Componentes | `lib/classes/output/*` (83 ficheros): `action_menu`, `paging_bar`, `html_writer`, `inplace_editable`, `single_button`, `dynamic_tabs`, `activity_header`, `comboboxsearch`, `local\collapsable_section`, `stored_progress_bar`, `task_indicator` (5.0) ... |
| Hooks | `core\hook\output\*` para inyectar HTML (ver [[moodle-eventos-hooks-tareas-cache]]) |

### Mustache (plantillas)
- Motor: `lib/mustache` + `core\output\mustache_engine`. Plantillas `{componente}/templates/{nombre}.mustache`, referenciadas como `core/select_menu`, `mod_forum/discussion_list`. En el repo: ~1 270 plantillas (135 en `lib/templates`, 52 en `mod/forum`).
- Cabecera obligatoria con `@template`, **variables requeridas y "Example context (json)"** (usado por el *Component Library* `admin/tool/componentlibrary` para previsualizar y por tests de contexto).
- **Helpers** registrados en `renderer_base::get_mustache()`: `{{#str}}clave, componente{{/str}}`, `{{#cleanstr}}`, `{{#pix}}icono, componente{{/pix}}`, `{{#js}}...{{/js}}` (bloque JS con `require([...])`; no anidable: `disallowednestedhelpers => ['js']`), `{{#quote}}`, `{{#shortentext}}`, `{{#userdate}}`, `{{uniqid}}`, `{{config.wwwroot}}` (subconjunto seguro de `$CFG` expuesto a JS).
- **La misma plantilla se renderiza en PHP y en JS** (`core/templates` + Mustache.js) → permite actualizaciones AJAX sin duplicar vistas. Las plantillas llegan al cliente por `core_output_load_template` / `core_output_load_template_with_dependencies` o por la ruta REST v2 `/api/rest/v2/templates/{themename}/{component}/{identifier}` (`lib/classes/route/api/templates.php`).
- Caché de compilación en `localcache/mustache/{themerev}/{themename}`; se invalida con `theme_get_revision()` (`purge_caches`).
- Sobrescritura por tema: `theme/boost/templates/core/...` reemplaza `lib/templates/...`; el tema hijo (`classic`, `$THEME->parents = ['boost']`) puede reescribir de nuevo.

### `$PAGE` (`lib/pagelib.php`, clase `moodle_page`)
Modelo de la página: `set_url`, `set_context`, `set_course`, `set_cm`, `set_title`, `set_heading`, `set_pagelayout('incourse')`, `set_secondary_active_tab`, `activityheader`, `requires` (`page_requirements_manager`: `js_call_amd`, `css`, `string_for_js`), bloques (`blocks`), `navigation`/`primarynav`/`secondarynav`, `add_body_class`, `add_header_action`. El **layout** (`$THEME->layouts` en `config.php` del tema: `base, standard, course, coursecategory, incourse, frontpage, admin, mycourses, mydashboard, mypublic, login, popup, frametop, embedded, maintenance, print, redirect, report, secure`) elige un fichero `theme/boost/layout/{columns1,columns2,drawers,login,embedded,maintenance,secure}.php` que ensambla `templates/drawers.mustache` (índice de curso, drawer de bloques, navegación primaria/secundaria).

## 2. Temas y estilos (Boost, SCSS, Bootstrap 5)

- Plugin type `theme` (`theme/boost`, `theme/classic`). **Boost** es el tema base real (todo lo demás hereda); `classic` solo ajusta SCSS y navegación.
- `theme/boost/config.php`: `$THEME->scss = function($theme) { return theme_boost_get_main_scss_content($theme); }`, `$THEME->prescsscallback`, `$THEME->extrascsscallback`, `$THEME->haseditswitch = true`, `$THEME->usescourseindex = true`, `$THEME->rendererfactory`.
- SCSS en `theme/boost/scss/`: `preset/` (presets *default* y *plain*, variables Bootstrap sobreescritas), `bootstrap/` (**Bootstrap 5.3.3** vendorizado, `thirdpartylibs.xml`), `moodle/*.scss` (≈ 60 parciales: `course.scss`, `drawer.scss`, `courseindex.scss`, `admin.scss`, `calendar.scss`, `forum`…), `fontawesome/`, `bs4-compat.scss` (compatibilidad Bootstrap 4 en transición) y `editor.scss`.
- **Compilación en servidor en tiempo de ejecución**: `core\scss` (`lib/classes/scss.php`, `lib/scssphp`) compila SCSS → CSS con `scssphp` y lo cachea por revisión (`theme/styles.php`, `theme_get_css_filename`, `$CFG->themerev`), combinando: pre-SCSS (variables definidas en ajustes del tema: color de marca, imagen de fondo...), preset, SCSS del core y de cada plugin (`{plugin}/styles.css` o `scss`), extra-SCSS (CSS personalizado del admin). Por eso el admin puede cambiar color de marca en la UI sin build. `admin/cli/build_theme_css.php` precompila.
- Iconos: `icon_system_fontawesome` (FontAwesome 6, mapeo `core/icon_system_fontawesome` y `{plugin}_get_fontawesome_icon_map()`), fallback `icon_system_standard` con `pix_icon`.
- Accesibilidad como requisito de diseño: `visually_hidden_text()` (reemplaza `sr_text`, 5.0), roles/ARIA en plantillas, `core/aria.js`, `core/toast` con opción `visuallyHidden` (5.0.7), tests Behat de accesibilidad.
- **Edición in-place** ("modo edición" con `editmode` switch en `core/edit_switch.js` + servicio `core_editmode`).

## 3. JavaScript

### Estado de la pila
| Capa | Estado en 5.0 |
|---|---|
| **AMD/ES modules** (`{componente}/amd/src/*.js` → `amd/build/*.min.js`) | Estándar actual. El código fuente es ES2015+ (`import`/`export`); se transpila con Babel + Rollup (`grunt amd`) y se sirve como módulos AMD vía `core/first` + RequireJS (`lib/requirejs.php`, `lib/classes/requirejs.php`). ~840 módulos fuente (~323 k LOC); `lib/amd/src` ≈ 115 módulos y 223 builds |
| **YUI3** (`yui/src`, ~21 k LOC) | Legado. Los módulos de edición de curso YUI están **deprecados** (retirada en 6.0, `UPGRADING.md`); `$CFG->yui3version = '3.18.1'` |
| **jQuery** | Aún presente en `core/jquery`, pero 5.0 elimina dependencia en nuevos eventos (p. ej. `core/sortable_list` emite eventos nativos) |
| **Bootstrap 5 JS** | Vendorizado como módulos ES en `theme/boost/amd/src/bootstrap/*.js` (alert, dropdown, modal, offcanvas, popover, tab, toast...) |
| Toolchain | Node `>=22.11 <23`, `grunt` (`Gruntfile.js` + `.grunt/tasks/{javascript,sass,style,eslint,stylelint,watch,componentlibrary}.js`), Rollup, Babel 7, ESLint, Stylelint, Sass |

### Cargar JS desde PHP
```php
$PAGE->requires->js_call_amd('core_course/courseindex', 'init', [$params]);   // page_requirements_manager::js_call_amd
$PAGE->requires->strings_for_js(['save','cancel'], 'moodle');
```
y en plantillas: `{{#js}} require(['mod_forum/lock_toggle'], function(M){ M.init('#{{uniqid}}'); }); {{/js}}`.

### Llamadas a servidor (`core/ajax`, `lib/amd/src/ajax.js`)
```js
import Ajax from 'core/ajax';
const [res] = Ajax.call([{methodname: 'core_message_get_messages', args: {...}}]);
// o con fetchMany()/ fetch en módulos nuevos
```
Agrupa llamadas en **un POST batch JSON** a `lib/ajax/service.php` (o `service-nologin.php`) con `sesskey`; opción `cachekey` para permitir GET cacheable; `loginrequired=false` para endpoints públicos; promesas por llamada. Solo funciones marcadas `'ajax' => true` en `db/services.php` son invocables. Otros módulos: `core/fetch` (cliente para REST v2 nuevo), `core/notification`, `core/modal_*` (ModalFactory/ModalSaveCancel), `core/str` (`getString`, `getStrings` → servicio `core_get_string`), `core/templates` (`renderForPromise`), `core/pending` (rastreo de operaciones asíncronas para Behat), `core/localstorage`, `core/fragment` (carga fragmentos HTML por `{plugin}_output_fragment_{name}`), `core/form-autocomplete`, `core/inplace_editable`.

### Reactive (`lib/amd/src/reactive.js` + `lib/amd/src/local/reactive/`)
Mini-framework de estado reactivo propio, usado en el **editor de curso** y el índice de curso (`course/format/amd/src/courseeditor.js`, `local/courseeditor/{mutations,exporter,dndsection,...}.js`, `local/courseindex/*`):
- `Reactive` (`reactive.js`): contenedor con `state`, `mutations` (clase con métodos que son las **únicas** vías para cambiar estado), `components` registrados, `dispatch('mutationName', ...args)`.
- `StateManager` (`statemanager.js`): estado envuelto en **Proxy** + `StateMap`; solo muta en "modo escritura" controlado; emite eventos (`course.cm:updated`...); soporta actualizaciones por lotes del servidor (`processUpdates([{name:'cm', action:'put', fields:{...}}])`).
- `BaseComponent` (`basecomponent.js`): componente con `selectors`, `getWatchers()` (reacciona a cambios de estado: `'cm.visible:updated': this._refresh`), `stateReady`, `create/destroy`.
- `DragDrop` (`dragdrop.js`), `debug` panel y loggers.
El servidor responde a las mutaciones con **"state updates" estructurados** (`core_courseformat_get_state`, `_new_module`, `_update_course`... en `lib/db/services.php`, clases en `course/format/classes/external`, exporters PHP `core_courseformat\output\local\state\*`), así que servidor y cliente comparten el modelo de datos (`course`, `section`, `cm`). 5.0 deprecó el selector por id sin `#` en la inicialización y `addModule` → `newModule` (`UPGRADING.md`).

### Otros bloques
`core/modal_factory`, `core/dynamic_tabs`, `core/paged_content`, `core/datafilter` (filtros de informes), `core/form-autocomplete`, `core/chart_*` (Chart.js), `core/emoji`, `tiny` (editor TinyMCE como plugin `editor_tiny`; Atto fue eliminado en 5.0), `core_reportbuilder/*` (editor de informes), `core/toast`.

## 4. Strings / i18n

### Estructura
- Idioma fuente `en`: `lang/en/{componente}.php` para subsistemas (`lang/en/moodle.php`, `admin.php`, `error.php`...; 81 ficheros) y `{plugin}/lang/en/{componente}.php` para plugins (`mod/forum/lang/en/forum.php`; los de actividad usan el nombre corto, el resto frankenstyle `block_myoverview.php`). Formato: `$string['clave'] = 'Texto con {$a->campo}';`.
- Convenciones de claves: `pluginname`, `modulename`, `modulenameplural`, `{cap}` → `{plugin}:{capability}`; ayuda: `{clave}` + `{clave}_help`; privacidad `privacy:metadata:...`; eventos `event{nombre}`; cachés `cachedef_{nombre}`; capacidades `{plugin}:{cap}` ; ajustes `config{...}`.
- Otros idiomas: **paquetes de idioma** (`$CFG->dataroot/lang/{xx}` instalados desde `download.moodle.org` vía `tool_langimport`), generados desde **AMOS** (Moodle translation toolkit; no está en el repo, `lang/README.txt` indica que las traducciones se gestionan fuera). Se pueden **encadenar** (`parentlanguage` en `langconfig.php`: p. ej. `es_mx` → `es`) y se **personalizan localmente** (`lang/{xx}_local` + UI `tool_customlang`).
- API: `get_string($identifier, $component, $a = null)` (`lib/moodlelib.php:6974`) → `core_string_manager` (`get_string_manager()`, impl. `core\string_manager_standard`): resuelve idioma del usuario/curso/sitio con cadena de padres, carga ficheros con caché MUC `string` (con `staticacceleration`), `lang_string` para evaluación diferida (`new lang_string('x','mod_y')`), `get_strings()`, `string_exists()`, `get_list_of_languages()`, `get_list_of_countries()`, `get_list_of_currencies()`. `{$a}` admite string o objeto/array. En JS: `core/str`; en Mustache: `{{#str}}`.
- Idioma por petición: `lib/setup.php` decide `$CFG->lang` por `?lang=`, preferencia de usuario, curso forzado (`course.lang`), cookie (`MoodleSessionlang`), navegador (`setup_lang_from_browser`), sitio. Locale/zonas horarias vía `moodle_setlocale`, `core_date` (timezone IANA por usuario).
- Plurales: **no** hay reglas ICU; Moodle suele usar claves separadas (`one`/`many`) o cadenas con `{$a}`; hay RTL (`rtlcss`, `lib/classes/rtlcss.php`) y `langconfig` define dirección, formatos de fecha (`strftimedate...`), separador decimal.
- Multi-idioma de contenido: filtro `filter_multilang` (`<span lang="es" class="multilang">`), no un modelo de traducción de datos.

## 5. Privacy API (GDPR) — `privacy/` (`core_privacy`)

Obligatoria para todo componente que almacene datos personales (471 `classes/privacy/provider.php` en el repo, incluidos subplugins). Interfaces (`privacy/classes/local/{metadata,request}/`):

| Interfaz | Propósito |
|---|---|
| `\core_privacy\local\metadata\provider` | `get_metadata(collection $items)`: declara tablas (`add_database_table`), ubicaciones externas (`add_external_location_link`), preferencias (`add_user_preference`), enlaces a subsistemas (`add_subsystem_link`) y plugins (`add_plugintype_link`) con claves de lang `privacy:metadata:*` |
| `\core_privacy\local\metadata\null_provider` | `get_reason()`: "no almacena datos" |
| `\core_privacy\local\request\plugin\provider` | `get_contexts_for_userid(int): contextlist`, `export_user_data(approved_contextlist)`, `delete_data_for_all_users_in_context(\context)`, `delete_data_for_user(approved_contextlist)` |
| `\core_privacy\local\request\core_userlist_provider` / `userlist_provider` | `get_users_in_context(userlist)`, `delete_data_for_users(approved_userlist)` (soporta borrado/ export por contexto para muchos usuarios, p. ej. retención) |
| `subsystem_provider`, `shared_data_provider`, `user_preference_provider`, `subplugin_provider` | integración entre componentes (forum puede delegar en rating/tag/comments/grading) |

Ejemplo real (`mod/forum/classes/privacy/provider.php`): implementa `metadata\provider`, `plugin\provider` y `core_userlist_provider`; `get_metadata()` declara `forum_digests`, `forum_discussions`, `forum_discussion_subs`, `forum_posts`, `forum_read`, `forum_subscriptions`, `forum_track_prefs`, `forum_queue`, `forum_grades` + enlaces `core_files`, `core_tag`, `core_rating`, `core_grades`, preferencias de usuario.

Orquestación: `core_privacy\manager` recopila todos los providers (`provider` por componente, caché) y `tool_dataprivacy` (`admin/tool/dataprivacy`) ofrece UI: **solicitudes** de exportación/borrado (`data_request`, tablas `tool_dataprivacy_request`, `_purpose`, `_category`, `_ctxinstance`, `_ctxlevel`, `_ctxexpired`, `_purposerole`, `_contextlist`...), **registro de propósitos y categorías** (`purpose`, `category`, `context_instance`), **retención** por contexto (`expired_context`, `expired_contexts_manager`, tarea programada), DPO (rol "Data Protection Officer"), validación de identidad (`api::...`), contexto de política de privacidad (`tool_policy`). Exporta en ZIP con `writer`/`content_writer` (HTML+JSON) vía tareas ad-hoc.

> [!warning] Costo de privacidad
> Para cada tabla con `userid` hay que escribir 4 métodos y tests; en Moodle es ~5 k LOC en `privacy/` + 470 providers. Un diseño con modelo de datos *convención sobre configuración* (metadatos declarativos por entidad) reduce ese costo.

## Lecciones para la nueva plataforma

- **Separar "vista exportable" del dominio**: `templatable::export_for_template()` y los `exporter` (`core\external\exporter`) son DTOs de presentación. En Spring/Next.js: DTOs/`record` por caso de uso y serialización JSON; el cliente (React Server/Client Components) los renderiza. Evitar Mustache doble-render (PHP+JS): con Next.js ya hay un solo lenguaje de plantillas (JSX), pero conservar la idea de *contratos de datos documentados con ejemplo*.
- **Design system con tokens, no SCSS compilado en runtime**: Moodle compila SCSS en servidor para permitir temas personalizables por admin (color de marca). Replicar el *efecto* con CSS custom properties/tokens (Tailwind + CSS variables) que el backend sirve por tenant/sitio, evitando una compilación SCSS en PHP y la invalidación `themerev`.
- **Accesibilidad y Bootstrap/ARIA como criterio de aceptación** (WCAG 2.1 AA): Moodle lo incorpora en plantillas y tests Behat; adoptar Radix/shadcn (ARIA nativo), tests con axe + Playwright. No heredar el patrón "modales por todas partes" ni los helpers `{{#js}}`.
- **Estado reactivo del editor de curso = patrón a imitar**: `Reactive` + `StateManager` + mutaciones nombradas + actualizaciones de estado del servidor (`processUpdates`) → en React usar Zustand/Redux Toolkit o React Query con *mutations optimistas* y un endpoint que devuelve el *delta de estado* (`course/section/cm`), manteniendo drag&drop con `dnd-kit`. Evitar la mutación por Proxy, difícil de depurar.
- **Batch de llamadas API (`core/ajax`)**: útil para reducir latencia; en la nueva plataforma preferir REST/GraphQL con `fetch` cacheado en el cliente (TanStack Query) y *BFF* en Next.js; si se mantiene batching, tipar vía OpenAPI.
- **i18n**: replicar la cadena de fallback de idiomas (`es-419 → es → en`), strings con placeholders y plurales **ICU MessageFormat** (`next-intl`/`react-i18next`, backend `MessageSource` de Spring) en lugar de `{$a}` sin plural; claves por componente (`course.title`), flujo de traducción tipo AMOS/Weblate; persistir locale+zona horaria por usuario (`timestamptz` + IANA TZ), fechas formateadas en cliente con `Intl`.
- **Privacidad como contrato obligatorio por módulo**: copiar el enfoque (`metadata` → export → delete por contexto/usuario → listas de usuarios por contexto) como interfaz `PrivacyContributor` registrada con Spring (`List<PrivacyContributor>`) con tests de arquitectura (ArchUnit) que fallen si una entidad con `user_id` no tiene contributor; soportar solicitudes DSAR, retención por tipo de dato y exportación en ZIP vía job asíncrono.
- **Evitar legado dual (YUI+AMD+jQuery+Bootstrap 4/5 compat)**: es el principal costo de mantenimiento del frontend de Moodle; empezar con una sola pila moderna (TypeScript estricto, ESM, sin jQuery) y *theming* limitado a tokens documentados.
- **Component Library con contextos de ejemplo** (`admin/tool/componentlibrary`) → Storybook con fixtures por componente; es la práctica que mejor controla regresiones visuales.

## Rutas clave en el código

- `lib/classes/output/` (`renderer_base.php`, `core_renderer.php`, `mustache_*`, `templatable.php`, `renderable.php`, `named_templatable.php`, `requirements/page_requirements_manager.php`)
- `lib/outputlib.php`, `lib/pagelib.php`, `lib/templates/`, `mod/forum/templates/`
- `theme/boost/` (`config.php`, `layout/`, `templates/`, `scss/{preset,bootstrap,moodle}`, `amd/src/bootstrap/`, `classes/output/`), `theme/classic/config.php`, `theme/styles.php`, `lib/classes/scss.php`, `lib/scssphp/`
- `lib/amd/src/{ajax,templates,notification,str,modal_factory,fetch,reactive}.js`, `lib/amd/src/local/reactive/*.js`, `course/format/amd/src/courseeditor.js`, `course/format/amd/src/local/courseeditor/`
- `lib/ajax/service.php`, `lib/ajax/service-nologin.php`, `lib/external/classes/external_api.php`
- `Gruntfile.js`, `.grunt/tasks/`, `package.json`
- `lib/classes/string_manager_standard.php`, `lib/classes/string_manager.php`, `lib/classes/lang_string.php`, `lib/moodlelib.php` (`get_string`, `get_string_manager`), `lang/en/`, `lang/README.txt`, `admin/tool/langimport`, `admin/tool/customlang`
- `privacy/classes/` (`manager.php`, `local/metadata/`, `local/request/`), `mod/forum/classes/privacy/provider.php`, `admin/tool/dataprivacy/`, `admin/tool/policy/`
