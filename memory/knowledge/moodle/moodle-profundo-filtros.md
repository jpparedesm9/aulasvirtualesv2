---
tipo: conocimiento
estado: vigente
fecha: 2026-10-06
tags: [moodle, moodle5, profundo, filtros, contenido, seguridad]
---

# Moodle 5.0.11 — Filtros (`filter/*`) y tubería `format_text` en profundidad

Parte de [[moodle-00-mapa]]. Amplía [[moodle-actividades-bloques-filtros-editores]] (sección de filtros). Relacionadas: [[moodle-profundo-editores-media]] (HTMLPurifier, editor, media), [[moodle-seguridad-privacidad]], [[moodle-contextos-roles-capabilities]], [[moodle-rendimiento-cache-modinfo-reuso]], [[moodle-mod-contenido-interactivo-externo]] (H5P).

> [!info] Corrección de inventario
> En 5.0.11 hay **13 filtros** (no ~25): `activitynames, algebra, codehighlighter, data, displayh5p, emailprotect, emoticon, glossary, mathjaxloader, mediaplugin, multilang, tex, urltolink` (`ls filter/`). **No existen** `censor`, `tidy`, `multilang2`, `wiki`, `oembed`, etc. en este árbol. Rutas relativas a la raíz de Moodle.

## 1. Cómo se aplican: `format_text` → `filter_manager`

### 1.1 Tubería de `format_text()`

`format_text($text,$format,$options)` en `lib/weblib.php:499` solo normaliza opciones y delega en `\core\formatting::format_text()` (`lib/classes/formatting.php:162`). Opciones válidas (`weblib.php:576-589`): `text, format, context, trusted, clean, filter, para, newlines, overflowdiv, blanktarget, allowid, noclean`.

| Paso | Qué ocurre | Ref. |
|---|---|---|
| 0 | Texto vacío → `''`. Markdown nunca es "trusted". `$clean` = `!(trusted && trusttext_active())` salvo que se pase explícito. `$CFG->forceclean` fuerza limpieza siempre. | `formatting.php:177-198` |
| 1 | Contexto: parámetro, o `$PAGE->context`. En instalación/pre-upgrade se desactiva el filtrado (`should_filter_string`, L441). | `formatting.php:200-213` |
| 2 | `filter_manager::instance()->setup_page_for_filters($PAGE,$context)` → cada filtro activo puede encolar JS/CSS (`setup()`). Si `filter=false` → `null_filter_manager`. | `formatting.php:215-225` |
| 3 | **Formato**: `FORMAT_HTML`, `FORMAT_MOODLE` (texto→HTML con `text_to_html`), `FORMAT_MARKDOWN` (`markdown_to_html`), `FORMAT_PLAIN` (`s()+nl2br`, **sin filtros**; `FORMAT_WIKI` lanza excepción). | `formatting.php:227-281` |
| 4 | Para HTML/Moodle/Markdown: **3 etapas de filtro** `pre_format` → (formato) → `pre_clean` → `clean_text()` (HTMLPurifier, si `$clean`) → **`post_clean`**. | `formatting.php:228-241` |
| 5 | Seguridad final: `draftfile.php` en el HTML → `brokenfile.php#`; en debug avisa de `@@PLUGINFILE@@` sin reescribir. | `formatting.php:283-297` |
| 6 | `overflowdiv` envuelve en `<div class="no-overflow">`; `blanktarget` añade `target=_blank rel=noreferrer` vía DOMDocument. | `formatting.php:300-330` |

> [!warning] Hecho de seguridad clave
> Los filtros por defecto actúan en la etapa **`post_clean`** (la implementación base `filter_stage_post_clean` llama a `filter()`; ningún filtro del core sobrescribe `pre_format`/`pre_clean`: `filter/classes/text_filter.php:80-130`). Es decir, **actúan DESPUÉS de HTMLPurifier**: por eso pueden generar `<iframe>`, `<video>`, `<a class=...>` o `<img>` que el purificador habría eliminado. La seguridad de esos filtros descansa en su propio código (listas permitidas, `s()`/escape), no en el purificador.

`format_string()` (`formatting.php:55`) también filtra títulos/nombres, **solo** con los filtros marcados "aplicar a cadenas" (`$CFG->stringfilters`, `filterall`; `lib/filterlib.php:345-360`; defaults `lib/db/install.php:130-131`) y etapa `string` (`filter_stage_string`).

### 1.2 Resolución de qué filtros están activos en un contexto

- Tablas: **`filter_active`** (`filter` char32, `contextid`, `active`, `sortorder`) y **`filter_config`** (`filter`, `contextid`, `name`, `value`) — `lib/db/install.xml:437-465`.
- Estados (`lib/filterlib.php:26-32`): `TEXTFILTER_ON=1`, `TEXTFILTER_INHERIT=0`, `TEXTFILTER_OFF=-1`, `TEXTFILTER_DISABLED=-9999` (apagado globalmente). Se administran en `admin/filters.php` (global, con orden ↑↓: `filter_set_global_state($f,$state,$move)` `filterlib.php:88`) y por contexto en `filter/manage.php` (`filter_set_local_state` L395, `filter_set_local_config` L440).
- Algoritmo (`filter_get_active_in_context`, `filterlib.php:518-585`): toma los contextos de `$context->path`, y por cada filtro calcula `MAX(active*depth) > -MIN(active*depth)` — es decir, **gana el estado fijado en el contexto más profundo**; un `-9999` en el sistema vence a todo. El **orden de ejecución** es el `sortorder` del filtro (el del contexto sistema). La config local (`filter_config`) se une solo para el contexto exacto. Límite de seguridad: 10 000 filas.
- Instanciación (`filter/classes/filter_manager.php:101-153`): una instancia de clase `\filter_<nombre>\text_filter($context,$localconfig)` por contexto, con caché en memoria del proceso (`$textfilters[$context->id]`). Compatibilidad con la clase legacy `filter/<x>/filter.php` (desaprobada, MDL-82427).
- Cadena (`filter_manager.php:163-188,225-237`): `foreach filtro: $text = $filtro->filter_stage_<etapa>($text,$options)`; al final de `post_clean` se eliminan `<nolink>`.
- Filtros activos **por defecto** (instalación): `activitynames` (ON, mueve +1), `emoticon` (ON), `mathjaxloader` (ON, mueve −1), `mediaplugin` (ON), `urltolink` (ON, mueve −1) — `filter/*/db/install.php`. El resto: DISABLED hasta que el admin los active en `admin/filters.php`.
- Precarga: `filter_preload_activities(course_modinfo)` (`filterlib.php:587`) hace una sola consulta para tener todas las activaciones de actividades de un curso.
- Etiquetas de exclusión estándar: `<nolink>…</nolink>`, `<span class="nolink">…</span>` (permitidos por HTMLPurifier: `lib/weblib.php:1145`) hacen que los filtros de auto-enlace los omitan.
- Rendimiento: **no hay caché de salida** de `format_text` (las opciones `nocache`/`smiley` están desaprobadas, `weblib.php:559-574`); se filtra en cada vista. Cachés solo intra-petición (modo REQUEST) o tabla `cache_filters` (usada por `tex`).
- Modo diagnóstico: `$CFG->perfdebug > 7` instancia `performance_measuring_filter_manager` (`filter_manager.php:68`).

### 1.3 Ajustes globales transversales

`filtermatchoneperpage`/`filtermatchonepertext` (solo el primer match por página/texto; `admin/settings/plugins.php:309`, `filterlib.php:895`), `filteruploadedfiles` (aplicar filtros al servir ficheros HTML subidos; `plugins.php:307`), `filterall`/`stringfilters`.

### 1.4 Motor de auto-enlace compartido: `filter_phrases()`

`lib/filterlib.php:848-965`. Lo usan `activitynames`, `glossary` y `data`. Objeto de frase: `filter_object($phrase,$hreftagbegin,$hreftagend,$casesensitive,$fullmatch,$replacementphrase,$callback,$callbackdata)` (`filter/classes/filter_object.php:82`). Recorrido: (1) escapa `#*%`, (2) **extrae** (sustituye por marcadores) las zonas ignoradas — por defecto `<head>`, `<nolink>`, `span.nolink`, `<script>`, `<textarea>`, `<select>`, `<a>` (`filterlib.php:864-868`) —, (3) extrae etiquetas sueltas, (4) aplica `preg_replace` de cada frase (ordenadas de más larga a más corta, deduplicadas con `filter_remove_duplicates`) y (5) restaura. Complejidad O(frases × texto): **es el coste dominante** de los filtros de auto-enlace en cursos grandes.

## 2. Catálogo de filtros (13)

| Filtro | Qué hace | Activación y datos | Costo | Etapa/ref. | Reemplazo moderno |
|---|---|---|---|---|---|
| `mathjaxloader` | Detecta `\( \)`, `\[ \]`, `$$ $$` (y delimitadores extra), los envuelve en `<span class="nolink">` y `<span class="filter_mathjaxloader_equation">`; el navegador carga **MathJax 3.2.2 desde CDN** (`https://cdn.jsdelivr.net/npm/mathjax@3.2.2/es5/tex-mml-chtml.js`) y compone en cliente | Ajustes `httpsurl`, `texfiltercompatibility` (convierte `<tex>`, `[tex]`, `$$` a `\( \)`), `mathjaxconfig`, `additionaldelimiters`; mapea idioma Moodle→MathJax (`classes/text_filter.php:35-70`); `setup()` encola `filter_mathjaxloader/loader` | Servidor: 1-2 regex por texto; cliente: MathJax pesado | `classes/text_filter.php:99-156`; `settings.php:33-55`; ON por defecto (`db/install.php:32`) | **KaTeX** (más rápido, SSR posible) o MathJax autoalojado; tokenizar `$…$` en el parser Markdown (remark-math + rehype-katex) |
| `tex` | Convierte `<tex>`, `$$`, `\[ \]`, `\( \)`, `[tex]` en imágenes servidas por `filter/tex/pix.php`; las compila en servidor con `latex`+`dvips`+`convert`/`dvisvgm` o **mimetex** binario (hay `mimetex.linux`, `.linux.aarch64`, `.exe`, `.darwin`, `.freebsd`) | Cachea en tabla `cache_filters` (`filter='tex'`, `md5key`, `rawtext`) (`classes/text_filter.php:113-118`); rutas en `settings.php:39-45` | Alto (procesos externos, I/O) | `classes/text_filter.php:45-211` | Omitir; KaTeX/MathJax. Sustituir binarios nativos por render cliente. |
| `algebra` | `<algebra>…</algebra>` o `@@…@@` → TeX con script Perl `algebra2tex.pl` → imagen vía `tex` | Requiere Perl + `AlgParser.pm`; omite marcadores `PLUGINFILE`/`DRAFTFILE` (`classes/text_filter.php:50-80`) | Alto, legacy | `filter/algebra/` | Omitir |
| `urltolink` | Convierte URLs `http(s)://` y `www.` en `<a href class="_blanktarget">`; opcional `embedimages` (jpg/png/gif → `<img>`) | Ajuste `formats` (por defecto HTML, Markdown, Moodle; `settings.php:29-32`); regex por segmentos de dominio, IP, puerto, ruta, query, fragmento; salta cadenas >4096 y tags `href=`/`src=`/`background` | Medio-bajo (regex por palabra) | `classes/text_filter.php:36-161`; ON (`db/install.php:31`) | Parser Markdown con `autolink` (remark-gfm) + `rel="noopener noreferrer nofollow"`; o linkify en cliente |
| `emoticon` | Sustituye texto (`:-)`, `(y)`…) por `<img>`/icono del tema (`get_emoticon_manager`) | Ajuste `formats`; caché estática por idioma+tema; excluye `<script>`, `<pre>`, `span.nolink` (`classes/text_filter.php:66-141`) | Bajo (`str_replace` masivo) | ON por defecto | Emoji Unicode nativo / picker de emojis en el editor |
| `multilang` | Selecciona la variante de idioma de bloques `<span lang="es" class="multilang">…</span><span lang="en" …>` según `current_language()`, con cadena de idiomas padre; `<lang lang="..">` en modo antiguo | Regex sobre secuencias consecutivas de spans; devuelve el 1.º si no hay coincidencia (`classes/text_filter.php:43-124`); el purificador tiene un hack `xxxlang` para conservarlos (`weblib.php:1148-1149,1190-1195`) | Medio (regex con backtracking; puede devolver `null` → se devuelve el texto original) | `multilang/` | Contenido localizado en columnas/tabla (`content_translation(entity, field, locale)`) o campos `jsonb {"es":..,"en":..}` — **no** HTML con spans |
| `activitynames` | Auto-enlaza el **nombre de las actividades del curso** visibles al usuario | Solo si el contexto tiene curso; usa `get_fast_modinfo` (cm visibles, `uservisible`, con vista); ordena por longitud desc.; excluye el cm actual; tolera dobles espacios/NBSP; caché modo REQUEST por curso+usuario (`classes/text_filter.php:37-168`) | Medio-alto en cursos con cientos de actividades | ON (`db/install.php:29`) | Menciones explícitas `[[actividad]]`/enlace insertado por el editor; no auto-enlazar por coincidencia de texto |
| `glossary` | Auto-enlaza conceptos/alias/categorías de los **glosarios del curso** (con `usedynalink`), con tooltip y modal | `\mod_glossary\local\concept_cache::get_concepts($courseid)`; objetos `filter_object` con callback (`classes/text_filter.php:51-176`); enlaces `class="glossary autolink concept glossaryidN"` + `data-entryid`; JS `filter_glossary/autolinker` (`setup`); excluye la entrada actual (`$GLOSSARY_EXCLUDEENTRY`) | Alto (todos los conceptos × cada texto) | `:182-238` | Tooltips por plugin del editor / resaltado en cliente con diccionario del curso cargado una vez |
| `data` | Auto-enlaza el contenido de campos *texto* marcados "autolink" de bases de datos (`mod_data`) del curso y del sitio | SQL: `data`⨝`data_fields`⨝`data_records`⨝`data_content` donde `df.type='text'` y `param1='1'`; ignora contenido numérico <1000; caché estática por curso/usuario (`classes/text_filter.php:30-151`) | Medio-alto | `data/` | Omitir (módulo de BD de baja prioridad) |
| `mediaplugin` | Reemplaza `<a href=".mp4/.mp3/youtube...">` y `<video>/<audio>` por el reproductor adecuado (ver [[moodle-profundo-editores-media]]) | `core_media_manager` (`get_embeddable_markers`); respeta `class=nomediaplugin`; confiable si `noclean` o `allowobjectembed`; ignora fragmentos >4096 (`classes/text_filter.php:59-232`) | Medio | ON (`db/install.php:30`) | Componente `<MediaPlayer>` (Video.js/Plyr/`<video>`) + oEmbed validando dominios |
| `displayh5p` | Convierte **URL de contenido H5P** (local `…/x.h5p` o de fuentes permitidas) en `<iframe src=…/h5p/embed.php?url=…>` | Ajuste `allowedsources` (lista de URLs con `[id]`); la fuente local siempre permitida; muestra botón editar si `$USER->editing` (`classes/text_filter.php:38-256`) | Bajo-medio | `displayh5p/` | Iframe de un servicio H5P propio (`h5p-standalone`/lumi) con lista blanca |
| `emailprotect` | Ofusca direcciones de e-mail (`obfuscate_text`/`obfuscate_mailto`) contra spiders | Regex `mailto:` y emails sueltos (`classes/text_filter.php:31-70`) | Bajo | — | Omitir (o ofuscar en cliente) |
| `codehighlighter` | Si hay `<pre class="language-xx"><code>` carga **Prism** (`filter_codehighlighter/prism-init`) | Solo detecta e inyecta JS (`classes/text_filter.php:30-48`) | Bajo | — | **Shiki/Prism/highlight.js** en cliente sobre bloques de código Markdown |

> [!note] Cómo se relacionan con el editor
> `tiny_equation` y `tiny_h5p` **previsualizan usando los mismos filtros**: el WS `tiny_equation_filter` llama a `filter_manager::instance()->filter_text($content,$context)` (`lib/editor/tiny/plugins/equation/classes/external/filter.php:76`). El editor inserta la sintaxis (`$$\pi$$`, URL H5P) y el filtro la hace renderizable.

## 3. Costo y riesgos

| Riesgo | Detalle |
|---|---|
| Rendimiento acumulativo | Se filtra cada `format_text`/`format_string` en cada vista, sin caché de resultado; `activitynames`+`glossary`+`data` ejecutan miles de `preg_replace` por texto en cursos grandes. |
| Superficie XSS | Filtros post-limpieza producen HTML sin purificar (iframes, enlaces). Mitigación Moodle: generan solo estructuras fijas con valores escapados (`s()`), `displayh5p` solo URL permitidas. |
| Orden importa | Los defaults de instalación reflejan dependencias: `mathjaxloader` y `urltolink` suben una posición (`move=-1`) y `activitynames` baja (`move=+1`): así `mathjaxloader` envuelve las fórmulas en `span.nolink` ANTES de que `activitynames`/`glossary` auto-enlacen (que saltan `nolink`), y `urltolink` crea los `<a>` antes de que `mediaplugin` los convierta en reproductores. |
| Estado por contexto | Un curso/categoría/actividad puede apagar un filtro; cada `format_text` requiere resolver el contexto (consulta con `GROUP BY` sobre `filter_active`, una vez por contexto y petición). |
| Dependencias externas | MathJax por CDN (RGPD/offline), binarios `latex`/`mimetex`/Perl, API de H5P. |

## 4. Qué reemplaza esto en un stack moderno (propuesta)

| Necesidad | Moodle | Plataforma nueva |
|---|---|---|
| Formato de texto | HTML (editor Tiny) + Markdown + "Moodle auto-format" + plano | **Un solo formato canónico**: HTML sanitizado (si se mantiene editor WYSIWYG) o Markdown/MDX. Guardar `body` + `format` + `body_rendered` precomputado. |
| Sanitización | HTMLPurifier (PHP) + hacks | **OWASP Java HTML Sanitizer** (servidor, política explícita) y/o **DOMPurify** en cliente; política de etiquetas/atributos versionada |
| Matemáticas | MathJax/tex/algebra | **KaTeX** (cliente, o SSR con `katex` en build); nodos `math` en el AST |
| Enlaces/auto-link | `urltolink`, `activitynames`, `glossary` | Linkify en el parser; menciones y referencias a entidades como nodos tipados (`{type:'activityRef', id}`) resueltos en cliente |
| Multi-idioma | `multilang` | i18n de la UI (next-intl) + contenido localizado por locale en BD |
| Medios | `mediaplugin` | Componente de reproductor + `oEmbed` con lista blanca de proveedores |
| Resaltado código | `codehighlighter` | Shiki/Prism |
| Pipeline | cadena de filtros por contexto con orden y config en BD | Pipeline **estático y determinista** (remark/rehype) con feature-flags por curso solo donde aporte (p. ej. `mathEnabled`); render cacheado al guardar |

## Lecciones para la nueva plataforma

1. **Renderizar al guardar, no al leer**: Moodle repite todo el pipeline en cada vista. Guardar `body_html_sanitized` (+ fuente) y invalidar al cambiar cursos/glosarios solo si hay auto-enlace.
2. **Separar sanitización y enriquecimiento** y decidir su orden: aplicar enriquecimiento *antes* de sanitizar con una política que permita solo los nodos generados (así se evita el "post-clean sin purificar" de Moodle).
3. **Evitar el auto-enlace por coincidencia de texto** (`activitynames`, `glossary`, `data`): es costoso, impredecible (colisiones, mayúsculas) y obliga a `nolink`. Preferir enlaces explícitos.
4. **Configuración jerárquica de filtros por contexto** (curso/categoría/actividad) es potente pero cara; empezar con flags a nivel sitio y curso (`feature_flag(scope_type, scope_id, key, value)`).
5. **KaTeX + sintaxis `$…$`/`$$…$$`** cubre >95 % de los casos; añadir compatibilidad de importación desde `\( \)` y `<tex>` en la migración de contenido de Moodle.
6. **No ejecutar binarios** (`latex`, `mimetex`, Perl) en el servidor web.
7. **Lista blanca para embebidos** (H5P, vídeo) a nivel de plataforma, con `sandbox` en los iframes y CSP.
8. Si hay que migrar contenido de Moodle: pipeline de conversión que resuelva `@@PLUGINFILE@@`, `<span lang>` multilang, `<nolink>`, `<tex>`.

## Rutas clave en el código

- `lib/weblib.php:499` (`format_text`), `:981` (`clean_text`), `:1012` (`is_purify_html_necessary`), `:1061` (`purify_html`)
- `lib/classes/formatting.php:55` (`format_string`), `:162` (`format_text`), `:441` (`should_filter_string`)
- `lib/filterlib.php:26-39` (estados), `:88` (`filter_set_global_state`), `:345` (`filter_get_string_filters`), `:395-498` (estado/config local), `:518` (`filter_get_active_in_context`), `:587` (`filter_preload_activities`), `:848` (`filter_phrases`)
- `filter/classes/filter_manager.php:101,126,163,225,266`; `filter/classes/text_filter.php:44-130`; `filter/classes/filter_object.php:82`
- `lib/db/install.xml:437-465` (`filter_active`, `filter_config`), `:514` (`cache_filters`)
- `admin/filters.php`, `filter/manage.php`, `admin/settings/plugins.php:307-309`
- Cada filtro: `filter/<x>/classes/text_filter.php` (líneas de `filter()`: activitynames 37, algebra 50, codehighlighter 30, data 30, displayh5p 38, emailprotect 31, emoticon 47, glossary 182, mathjaxloader 99, mediaplugin 59, multilang 43, tex 45, urltolink 36), `filter/<x>/db/install.php`, `filter/<x>/settings.php`
