---
tipo: conocimiento
estado: vigente
fecha: 2026-10-06
tags: [moodle, moodle5, profundo, themes, pagelayout, bloques, dashboard]
---

# Moodle 5.0.11 — Plantillas de página (pagelayouts de Boost), dashboard/curso y `block_manager`

Parte de [[moodle-00-mapa]]. Detalle de bloques concretos en [[moodle-profundo-bloques]]; temas, navegación primaria/secundaria y AMD en [[moodle-ux-temas-navegacion]]; permisos en [[moodle-contextos-roles-capabilities]]; contenido/editor en [[moodle-profundo-editores-media]]. Rutas relativas a la raíz de Moodle.

## 1. Cómo se elige y se pinta una página

1. El script PHP de la página declara: contexto (`$PAGE->set_context`), **`pagetype`** (`set_pagetype`, identidad para bloques), **`pagelayout`** (`set_pagelayout`, plantilla visual), `subpage` y regiones extra (`$PAGE->blocks->add_region('content')`). Por defecto `pagelayout='base'` (`lib/pagelib.php:202`).
2. `$OUTPUT->header()` → `theme_config::layout_file($pagelayout)` (`lib/classes/output/theme_config.php:2194`) busca el layout en `$THEME->layouts`; si el nombre no existe, cae a `standard` con aviso (`layout_info_for_page`, L2176-2183).
3. El archivo de layout (`theme/boost/layout/*.php`) prepara un **contexto de plantilla** (HTML de bloques, navegación primaria y secundaria, cabecera de actividad, índice de curso) y renderiza una mustache `theme_boost/*`.
4. Cada región de bloques se pinta con `$OUTPUT->blocks($region)` (`lib/classes/output/core_renderer.php:3804`) → `<aside id="block-region-<r>" data-blockregion data-droptarget>` con un `<h2 class="visually-hidden">` ("Bloques" / "Bloques complementarios" para `side-post` / "Bloques principales" para `content`); la región `content` usa `<section>` en vez de `<aside>` por accesibilidad. Para regiones personalizadas: `$OUTPUT->custom_block_region($name)` (L3849), que según `$THEME->blockrendermethod` (por defecto `'blocks'`, `theme_config.php:2311`) usa `blocks()` o `blocks_for_region()`.

## 2. Layouts de `theme/boost/config.php` (19)

Definidos en `theme/boost/config.php:38-174`. Todos los "con bloques" usan **una sola región `side-pre`** (cajón derecho "block drawer"); Boost no tiene `side-post` (el tema `classic` sí, `theme/classic/config.php:32+` con `side-pre` y `side-post`).

| Layout (`$PAGE->pagelayout`) | Archivo | Regiones | Opciones | Usado por (ejemplos verificados) |
|---|---|---|---|---|
| `base` | `drawers.php` | ninguna | — | Valor por defecto; páginas sin bloques |
| `standard` | `drawers.php` | `side-pre` (def.) | — | Fallback para layouts desconocidos |
| `course` | `drawers.php` | `side-pre` | `langmenu` | `course/view.php:116` |
| `coursecategory` | `drawers.php` | `side-pre` | — | `course/index.php:62` |
| `incourse` | `drawers.php` | `side-pre` | — | Actividades (`$cm` en `require_login`), p. ej. `mod/feedback/view.php:39`, `mod/lti/view.php:102` |
| `frontpage` | `drawers.php` | `side-pre` | `nonavbar` | `index.php:47` (portada, pagetype `site-index`) |
| `admin` | `drawers.php` | `side-pre` | — | Páginas de administración (`admin-*`) |
| `mycourses` | `drawers.php` | `side-pre` | `nonavbar` | `my/courses.php:54` |
| `mydashboard` | `drawers.php` | `side-pre` | `nonavbar`, `langmenu` | `my/index.php:96` |
| `mypublic` | `drawers.php` | `side-pre` | — | Perfil (`user/profile.php:94,110`), `user/view.php:170` |
| `login` | `login.php` | ninguna | `langmenu` | Pantalla de acceso |
| `popup` | `columns1.php` | ninguna | `nofooter`, `nonavbar`, cabecera de actividad sin título/finalización/descripción | Ventanas emergentes |
| `frametop` | `columns1.php` | ninguna | `nofooter`, `nocoursefooter`, sin `completion` en cabecera | Legacy de frames |
| `embedded` | `embedded.php` | `side-pre` (solo bloques *fake*) | — | `<iframe>`/`<object>` incrustados (necesita máximo espacio) |
| `maintenance` | `maintenance.php` | ninguna | — | Instalación/actualización/mantenimiento: **no debe tocar BD/caché** |
| `print` | `columns1.php` | ninguna | `nofooter`, `nonavbar=false`, `noactivityheader` | Impresión |
| `redirect` | `embedded.php` | ninguna | — | Mensajes de redirección |
| `report` | `drawers.php` | `side-pre` | — | Informes |
| `secure` | `secure.php` | `side-pre` | `activityheader.notitle=false` | Quizzes con navegador seguro/ventana segura |

Otras propiedades del tema (`config.php:176-191`): `$THEME->parents=[]`, `enable_dock=false`, `rendererfactory='theme_overridden_renderer_factory'`, `requiredblocks=''`, `addblockposition=BLOCK_ADDBLOCK_POSITION_FLATNAV`, `iconsystem=FONTAWESOME`, `haseditswitch=true`, `usescourseindex=true`, `activityheaderconfig=['notitle'=>true]` (Boost no repite el título de la actividad porque ya está en la cabecera).

### 2.1 Estructura de `drawers.php` (el layout principal) — `theme/boost/layout/drawers.php:25-107`

| Bloque de código | Qué prepara |
|---|---|
| L31 | `$addblockbutton = $OUTPUT->addblockbutton()` (solo visible en edición; `core_renderer.php:4859`) |
| L33-43 | Estado de cajones por usuario en **preferencias**: `drawer-open-index` (por defecto abierto) y `drawer-open-block` |
| L50-58 | `$blockshtml = $OUTPUT->blocks('side-pre')`; `hasblocks` si el HTML contiene `data-block=` o hay botón de añadir; si no hay bloques el cajón derecho se cierra. `core_course_drawer()` (`course/lib.php:3539`) = **índice del curso** (cajón izquierdo) |
| L63-73 | Navegación secundaria: `$PAGE->has_secondary_navigation()` → `\core\navigation\output\more_menu($PAGE->secondarynav,'nav-tabs',true,...)` + menú de desbordamiento |
| L75-77 | Navegación primaria: `\core\navigation\output\primary($PAGE)->export_for_template()` → `moremenu`, `mobileprimarynav`, `user`, `lang` |
| L78-80 | Menú de ajustes de la región principal (si no va en cabecera de acciones) |
| L82-83 | Cabecera de actividad: `$PAGE->activityheader->export_for_template()` |
| L85-105 | Arreglo de contexto → `theme_boost/drawers` |

`theme/boost/templates/drawers.mustache`: cajón izquierdo (índice de curso; `courseindexopen`), cajón derecho `drawer-right` con `{{{addblockbutton}}}{{{sidepreblocks}}}` (L77-94, guardando estado en la preferencia `drawer-open-block`), y `<div id="page" data-region="mainpage" class="drawers …">` con la barra primaria, navegación secundaria, cabecera, `{{{ output.main_content }}}` y pie. `firstview_fakeblocks()` fuerza abrir el cajón la primera vez (bloques *fake* de bienvenida).

Variantes más pequeñas: `columns1.php` (sin bloques; solo cabecera de actividad salvo `noactivityheader`), `columns2.php` (variante de 2 columnas con navegación primaria/secundaria y cajón de bloques; no calcula el índice de curso), `embedded.php` (solo bloques *fake* `data-block="_fake"`), `login.php`, `maintenance.php`, `secure.php` (cajón de bloques + cabecera, navbar segura `navbar-secure.mustache`).

## 3. Dashboard (`/my`): páginas por usuario + bloques de la región `content`

### 3.1 Estructura de datos

- Tabla **`my_pages`** (`lib/db/install.xml:829-840`): `id, userid (NULL = página por defecto del sistema), name, private (1 = Dashboard privado / 0 = público), sortorder`; índice `userid, private`.
- Nombres: `MY_PAGE_DEFAULT='__default'` (Dashboard `/my/`) y `MY_PAGE_COURSES='__courses'` (**"Mis cursos"** `/my/courses.php`); perfil público `user-profile` (`my/lib.php:30-33`).
- `my_get_page($userid,$private,$pagename)` (`my/lib.php:44`): devuelve la página **personalizada del usuario** si existe y `forcedefaultmymoodle` está apagado; si no, **la del sistema** (`userid IS NULL`).
- Bloques = filas de `block_instances` con `pagetypepattern='my-index'` y **`subpagepattern = my_pages.id`**; `parentcontextid` = contexto del sistema (versión por defecto) o del **usuario** (versión personal).

### 3.2 Ciclo de vida: copia-al-editar (copy-on-write)

1. Primera vez que el usuario pulsa "Personalizar esta página": `my_copy_page($userid,…)` (`my/lib.php:72-176`) **clona** la fila de `my_pages` (con `userid`), **clona cada `block_instance` del sistema** (`parentcontextid` = contexto de usuario, `subpagepattern` nuevo), llama `instance_copy()` del bloque (copia ficheros/datos), copia los **overrides de roles/capabilities** del contexto de bloque original y clona las `block_positions`.
2. `my_reset_page($userid)` (`my/lib.php:177`) borra la copia y vuelve al default; `my_reset_page_for_all_users` (L232) lo hace masivo (admin).
3. Permisos: `moodle/my:manageblocks` para personalizar el propio Dashboard (`my/index.php`: `set_blocks_editing_capability('moodle/my:manageblocks')`), `moodle/my:configsyspages` para editar la página por defecto del sistema (`lib/db/access.php:640,1817`). Interruptores: `enabledashboard`, `allowguestmymoodle`, `forcedefaultmymoodle`, `defaulthomepage`/`user_home_page_preference` (`my/index.php:52-60`).

### 3.3 `my/index.php` y `my/courses.php`

`my/index.php:96-100`: `set_pagelayout('mydashboard')`, `set_pagetype('my-index')`, **`$PAGE->blocks->add_region('content')`**, `set_subpage($currentpage->id)`; en la salida: `$OUTPUT->addblockbutton('content')` y `$OUTPUT->custom_block_region('content')` (L190-192). Es decir, el dashboard es una página **vacía** cuyo único contenido son los bloques de la región `content` (más `side-pre` en el cajón). Invitado: usa la página del sistema, sin edición. Dispara el evento `dashboard_viewed`.

### 3.4 Preset por defecto (instalación)

`blocks_add_default_system_blocks()` (`lib/blocklib.php:2779+`):

| Página | Región | Bloques por defecto |
|---|---|---|
| Admin (`admin-*`, sistema) | `side-pre` | `admin_bookmarks` |
| Dashboard `my-index` (subpage = `__default`) | `side-post`(=`BLOCK_POS_RIGHT`) | `recentlyaccesseditems` |
| Dashboard `my-index` | `content` | `timeline`, `calendar_month` |
| "Mis cursos" `my-index` (subpage = `__courses`) | `content` | `myoverview` |

(`BLOCK_POS_LEFT='side-pre'`, `BLOCK_POS_RIGHT='side-post'` en `lib/blocklib.php:34-35`; en Boost `side-post` no existe, y los bloques de región desconocida caen en la región por defecto: `load_blocks`, L795-823).

## 4. Curso y portada: presets de bloques

- Al crear un curso (`course/lib.php:2012`, también en upgrade `lib/upgradelib.php:1127`) se llama `blocks_add_default_course_blocks($course)` (`lib/blocklib.php:2742-2777`): orden de precedencia `$CFG->defaultblocks_override` → (portada) `defaultblocks_site` → `defaultblocks_<formato>` → `course_get_format($course)->get_default_blocks()` (`course/format/classes/base.php:1064`: usa `$CFG->defaultblocks` o vacío; el formato Topics devuelve `[]`, `course/format/topics/lib.php:197`). **Por defecto en 5.0 un curso nuevo NO trae ningún bloque**.
- Las instancias se crean con `pagetypepattern='course-view-*'` (curso) o `site-index` (portada) en `parentcontextid = contexto del curso`.
- `supports_news()` de un formato se deduce de si sus bloques por defecto incluyen `news_items` (`base.php:1988-1998`).
- `pagetype` del curso: `'course-view-'.$course->format` (`course/view.php:146`), p. ej. `course-view-topics`; layout `course` (`course/view.php:116`). `user/view.php:86` fuerza el mismo pagetype para que el perfil-en-curso muestre los mismos bloques.

## 5. `block_manager`: carga y renderizado por contexto

Clase `block_manager` (`lib/blocklib.php:122+`), una por `moodle_page` (`moodle_page::magic_get_blocks`, `lib/pagelib.php:704`; reemplazable con `$CFG->blockmanagerclass`).

### 5.1 Qué bloques se cargan (`load_blocks`, `lib/blocklib.php:659-824`)

```sql
SELECT bi.id, COALESCE(bp.id,bs.id) AS blockpositionid, bi.blockname, bi.parentcontextid, bi.showinsubcontexts,
       bi.pagetypepattern, bi.requiredbytheme, bi.subpagepattern, bi.defaultregion, bi.defaultweight,
       COALESCE(bp.visible, bs.visible, 1) AS visible,
       COALESCE(bp.region,  bs.region,  bi.defaultregion) AS region,
       COALESCE(bp.weight,  bs.weight,  bi.defaultweight) AS weight, bi.configdata, <ctx preload>
FROM block_instances bi
JOIN block b ON bi.blockname = b.name
LEFT JOIN block_positions bp ON bp.blockinstanceid=bi.id AND bp.contextid=:contexto_pagina AND bp.pagetype=:pagetype AND bp.subpage=:subpage
LEFT JOIN block_positions bs ON bs.blockinstanceid=bi.id AND bs.contextid=:contexto_sistema AND bs.pagetype=:pagetype AND bs.subpage=:subpage
WHERE (bi.parentcontextid IN (:ctxpagina, :ctxsistema) OR (bi.showinsubcontexts=1 AND bi.parentcontextid IN (<padres de la página>)))
  AND bi.pagetypepattern IN (<matching_page_type_patterns(pagetype)>)
  AND (bi.subpagepattern IS NULL OR bi.subpagepattern = :subpage)
  [AND (bp.visible=1 OR bp.visible IS NULL) AND (bs.visible=1 OR bs.visible IS NULL)]   -- salvo en modo edición
  AND b.visible = 1
  AND <requiredbytheme check>
ORDER BY region, weight, bi.id
```

Reglas:

| Concepto | Regla | Ref. |
|---|---|---|
| **Herencia por contexto** | Un bloque aparece si su `parentcontextid` es el contexto de la página, el del **sistema**, o un **ancestro** con `showinsubcontexts=1` (p. ej. bloque puesto en una categoría visible en todos sus cursos) | `blocklib.php:714-720` |
| **Patrones de pagetype** | `matching_page_type_patterns('mod-quiz-view')` = `['mod-quiz-view','mod-*-view','mod-quiz-*','mod-*','*']` (se añade cada prefijo+`-*` y `*`). Así `course-view-*` cubre todos los formatos y `*` cualquier página | `blocklib.php:2239-2255` |
| **Subpágina** | `subpagepattern` (NULL = todas; en dashboard = id de `my_pages`) | `blocklib.php:723-741` |
| **Override de posición** | `block_positions(blockinstanceid, contextid, pagetype, subpage, visible, region, weight)` permite ocultar/mover un bloque "heredado" solo en una página concreta sin tocar la instancia (la del contexto actual prevalece sobre la del sistema) | `lib/db/install.xml:2801-2820` |
| Visibilidad | Si el modo edición está apagado se filtran bloques ocultos; `b.visible=1` excluye bloques deshabilitados globalmente | `blocklib.php:708-710` |
| Bloques requeridos por el tema | `requiredbytheme=1` para `$THEME->requiredblocks` (vacío en Boost); se crean solos en el sistema (`add_block_required_by_theme`, L1198) | — |
| Regiones desconocidas | Si el tema no tiene esa región, el bloque cae en `defaultregion` | `blocklib.php:797-806` |
| Anclaje de tipo | `add_block()` en curso normaliza `course-view-*` (`blocklib.php:909`) | — |

### 5.2 Instanciación y salida

- `create_all_block_instances()` (L1155) → `block_instance($name,$record,$page)` → `create_block_contents()` (L1250) → `block_base::get_content_for_output()` (`blocks/moodleblock.class.php:217`): comprueba `moodle/block:view` en el contexto del bloque (`CONTEXT_BLOCK`), crea `block_contents` (contenido, pie, título, `invisibleblock` si está oculto, controles de edición si `user_is_editing()` y `instance_can_be_edited()`, `collapsible` según `allowuserblockhiding` y la preferencia de usuario `block<id>hidden`, `dockable`); un bloque **vacío sin controles** no se pinta.
- `ensure_content_created()` (L1308) exige `moodle/block:view` en el contexto de la página.
- Edición: `process_url_actions()` (L1542, solo si `user_is_editing()`) atiende los parámetros de URL `bui_addblock` (+`bui_blockregion`), `bui_deleteid` (+`bui_confirm`), `bui_hideid`/`bui_showid`, `bui_editid`, `bui_moveid` (+`bui_newregion`,`bui_newweight`), con `sesskey`; `reposition_block()` (L990) actualiza `block_instances` o inserta/actualiza `block_positions` según el alcance (`showinsubcontexts`, patrón con `*`).
- Capacidades de edición: `moodle/site:manageblocks` (por defecto para `_blockseditingcap`, `lib/pagelib.php:258`; el dashboard la sustituye por `moodle/my:manageblocks`), `moodle/block:edit` (en el contexto del bloque) y `block/<x>:addinstance` / `myaddinstance`. `user_allowed_editing()` = tiene alguna `all_editing_caps()`.
- "Añadir un bloque": `get_addable_blocks()` (L202, filtros descritos en [[moodle-profundo-bloques]]) + `addblockbutton($region)` (renderer L4859); posición del botón configurable `BLOCK_ADDBLOCK_POSITION_FLATNAV|DEFAULT|CUSTOM` (`blocklib.php:49-51`; Boost usa `FLATNAV`).
- Bloques *fake* (`add_fake_block` `lib/blocklib.php:607`, `show_only_fake_blocks`, `$OUTPUT->firstview_fakeblocks()`): bloques no persistidos para avisos del sistema (p. ej. bienvenida del cajón o aviso de navegador seguro).

## 6. Resumen de la "gramática" de una página Moodle (modelo mental)

| Dimensión | Campo | Ejemplos |
|---|---|---|
| Qué es la página | `pagetype` | `my-index`, `course-view-topics`, `site-index`, `mod-quiz-view`, `user-profile` |
| Cómo se ve | `pagelayout` | `mydashboard`, `course`, `incourse`, `frontpage`, `popup` |
| Dónde (permiso y herencia) | `context` | sistema → categoría → curso → módulo; usuario (dashboard/perfil) |
| Sub-instancia | `subpage` | id de `my_pages` |
| Contenedores de widgets | regiones | `side-pre` (cajón), `content` (dashboard/perfil), `side-post` (classic) |
| Qué contenedores existen | tema | `$THEME->layouts[...]['regions']`, `add_region()` |

## Lecciones para la nueva plataforma

1. **Separar "tipo de página" de "plantilla visual"**: Moodle usa `pagetype` (identidad, para bloques/permisos/URLs) y `pagelayout` (UI). En Next.js: ruta (`/dashboard`, `/courses/[id]`, `/courses/[id]/activities/[id]`) = identidad; *layout* = componentes de `app/**/layout.tsx` (con `<AppShell sidebar="course-index" rightDrawer>`).
2. **Layouts mínimos**: de los 19 de Boost, 5 familias bastan: (a) *shell con cajones* (índice del curso izq. + panel derecho opcional), (b) *sin chrome* (login, impresión, embebido, mantenimiento), (c) *actividad inmersiva* (modo examen seguro), (d) *centrado/cabecera mínima*. Las demás son parametrizaciones (`nonavbar`, `nofooter`, `activityheader`).
3. **Dashboard configurable simple**: tabla `dashboard_layout(id, owner_user_id NULL=default, kind: home|my_courses)` + `dashboard_widget(layout_id, widget_type, region, weight, config jsonb, visible)`. Reutilizar la idea **copy-on-write**: el usuario ve el layout por defecto del sistema hasta que lo personaliza; entonces se clona (incluyendo configuración y overrides) y puede **restablecer** (borra la copia). Permisos separados: `dashboard.customize` (usuario) y `dashboard.configure_default` (admin).
4. **Widgets de curso**: Moodle por defecto NO añade bloques a cursos nuevos (preset vacío; configurable por formato). Recomendación: la página de curso es una vista fija (secciones + índice + progreso) y solo ofrecer un puñado de widgets opcionales (anuncios, calendario, progreso) con "plantilla de curso" aplicable al crear.
5. **Herencia por contexto de widgets** (bloque en categoría visible en todos sus cursos + override por página en `block_positions`) es potente pero compleja: modelar `widget_instance(scope_type, scope_id, applies_to_subscopes bool, page_key pattern)` solo si hay un caso de uso real (anuncio institucional en todos los cursos de una categoría); si no, instancias por curso.
6. **Patrón de coincidencia jerárquico de pagetype** (`mod-quiz-view`, `mod-*-view`, `mod-quiz-*`, `mod-*`, `*`) es una buena forma de definir "dónde aplica" un widget; implementar como lista de claves de ruta y *match* por prefijo.
7. **Accesibilidad estructural**: Moodle etiqueta cada región con `<h2 class="visually-hidden">`; replicarlo (landmarks `aside`/`section`, títulos ocultos).
8. **Estado de UI en el servidor** (`drawer-open-index`, `drawer-open-block`, `block<id>hidden`) se guarda como preferencia de usuario; en la nueva plataforma, `localStorage` + sincronización opcional con `user_preference`.
9. **Layout de mantenimiento sin dependencias** (no toca BD ni caché): crear una página estática independiente del backend para modo mantenimiento.

## Rutas clave en el código

- `theme/boost/config.php:38-191` (layouts, propiedades); `theme/boost/layout/{drawers,columns1,columns2,embedded,login,maintenance,secure}.php`; `theme/boost/templates/{drawers,columns1,columns2,embedded,login,maintenance,secure,navbar,navbar-secure,drawer,blocks-drawer}.mustache`; `theme/boost/settings.php:30-34` (unaddableblocks); `theme/classic/config.php:32+`
- `lib/classes/output/theme_config.php:2176,2194,2311`; `lib/classes/output/core_renderer.php:3804,3849,4859`; `lib/pagelib.php:202,258,704,1062-1083,1320,1588`
- `lib/blocklib.php` (L34-51 constantes, L122 `block_manager`, L202 `get_addable_blocks`, L659 `load_blocks`, L826 `add_block`, L990 `reposition_block`, L1155 `create_all_block_instances`, L1250 `create_block_contents`, L1542 `process_url_actions`, L2239 `matching_page_type_patterns`, L2512 `blocks_name_allowed_in_format`, L2742 `blocks_add_default_course_blocks`, L2779 `blocks_add_default_system_blocks`)
- `blocks/moodleblock.class.php:217,401,461,518`
- `my/index.php:96-100,190-192`; `my/courses.php:54-59`; `my/lib.php:30-33,44,72,177,232`; `user/profile.php:94-130`
- `course/view.php:116,146`; `course/index.php:62`; `index.php:47,109`; `course/lib.php:2012,3539`; `course/format/classes/base.php:1064,1988`; `course/format/topics/lib.php:197`
- `lib/db/install.xml:829` (`my_pages`), `:2776` (`block_instances`), `:2801` (`block_positions`); `lib/db/access.php:381,640,1817,1887,1899` (`moodle/site:manageblocks`, `moodle/my:configsyspages`, `moodle/my:manageblocks`, `moodle/block:view`, `moodle/block:edit`)
