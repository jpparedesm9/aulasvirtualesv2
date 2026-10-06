---
tipo: conocimiento
estado: vigente
fecha: 2026-10-06
tags: [moodle, moodle5, profundo, editor, tinymce, media, archivos, seguridad]
---

# Moodle 5.0.11 — Editores, media, content bank, conversores, antivirus y purificación HTML

Parte de [[moodle-00-mapa]]. Complementa [[moodle-file-api-repositorios-contentbank-h5p]] (File API/repositorios), [[moodle-profundo-filtros]] (tubería `format_text`) y [[moodle-seguridad-privacidad]]. Rutas relativas a la raíz de Moodle.

## 1. Editor Tiny (`lib/editor/tiny`, TinyMCE 7.7.1)

### 1.1 Arquitectura

| Aspecto | Hecho | Ref. |
|---|---|---|
| Motor | **TinyMCE 7.7.1** empaquetado en `lib/editor/tiny/js/tinymce` (`thirdpartylibs.xml:7`); versión del plugin `editor_tiny` 2025041400 | `lib/editor/tiny/version.php` |
| Selección de editor | `$CFG->texteditors = 'tiny,textarea'` (por defecto) → `editors_get_preferred_editor()`; el elemento de formulario `editor` (`lib/form/editor.php`) llama `$editor->use_editor($id,$options,$fpoptions)` | `lib/db/install.php:132`; `lib/form/editor.php:304-440` |
| Formato soportado | **Solo `FORMAT_HTML`** (`get_supported_formats()` = HTML; preferido HTML). Los textos Markdown/Moodle-auto-format se convierten al editar. | `lib/editor/tiny/classes/editor.php:114-127` |
| Carga | `use_editor()` construye un objeto de config JSON (`css`, `context`, `filepicker`, `draftitemid`, `currentLanguage`, `branding`, `extended_valid_elements`, `language`, `plugins`) y lo inyecta con `js_amd_inline` → `require(['editor_tiny/editor'], Tiny => Tiny.setupForElementId({elementId, options}))` | `classes/editor.php:145-215` |
| Ajustes sitio | `extended_valid_elements` por defecto `script[*],p[*],i[*]` (relajar el validador de TinyMCE; la limpieza real es server-side), `branding` | `classes/editor.php:164-166` |
| Menús y barra | Menú: `file, edit, view, insert, format, tools, table, help`; barra por defecto: history (undo/redo), formatting (bold/italic), view (fullscreen), alignment, indentation, lists, comments; quickbars `bold italic \| quicklink h2 h3 blockquote` | `lib/editor/tiny/amd/src/defaults.js:20-110` |
| Gestor de plugins | `\editor_tiny\manager::get_plugin_configuration()`: une los plugins **de TinyMCE** (listados explícitamente en `get_tinymce_plugins()`, `manager.php:270+`; menos los deshabilitados) con los plugins **Moodle** (`tiny_*`, subplugins `editor_tiny/plugin`), filtrando con `plugininfo::is_enabled($context,$options,$fpoptions,$editor)` (p. ej. se desactivan si no hay almacenamiento de ficheros) | `classes/manager.php:38-86,229-270` |
| Contrato de plugin Moodle | clase `\tiny_X\plugininfo extends \editor_tiny\plugin` con interfaces opcionales `plugin_with_buttons` (botones), `plugin_with_menuitems`, `plugin_with_configuration` (`get_plugin_configuration_for_context`), `plugin_with_configuration_for_external` (app móvil) | `lib/editor/tiny/classes/plugin*.php` |
| WS | `editor_tiny_get_configuration` (`classes/external/get_configuration.php`) para la app móvil | `lib/editor/tiny/db/services.php` |

Plugins de TinyMCE habilitados (cadena de `get_tinymce_plugins`): `anchor, autosave(propio), charmap, code, codesample, directionality, emoticons, fullscreen, help, image, insertdatetime, link, lists, media, nonbreaking, pagebreak, preview, quickbars, save, searchreplace, table, visualblocks, visualchars, wordcount` (menús/botones en `manager.php:134-230`).

### 1.2 Plugins Moodle `tiny_*` (11)

| Plugin | Qué hace | Capability / ajustes | Tablas / WS | Notas |
|---|---|---|---|---|
| `tiny_media` | Insertar **imagen** (con alt, tamaño), **vídeo/audio** (con subtítulos `.vtt`, poster), gestor de "ficheros usados" | `tiny/media:use`; solo habilitado si hay `maxfiles` o `return_types & FILE_EXTERNAL` | WS `tiny_media_preview` (`classes/external/preview.php`); `manage.php` (formulario `manage_files_form`) | Usa el filepicker `image`/`media`/`subtitle` (`plugininfo.php:36-120`) |
| `tiny_link` | Insertar/editar enlaces, adjuntar ficheros como enlace | `tiny/link:use` | — | Filepicker `link` (`accepted_types='*'`) |
| `tiny_h5p` | Insertar H5P: **incrustar por URL** y/o **subir `.h5p`** (queda en el repositorio/área de editor) | permisos `tiny/h5p:addembed` (embed) y `moodle/h5p:deploy` (upload); combinado `uploadandembed` | — | Config `storeinrepo:true` (`classes/plugininfo.php:48-70`); la salida se renderiza con el filtro `displayh5p` |
| `tiny_equation` | Editor de ecuaciones LaTeX con paleta de símbolos (ajustes de grupos: operadores, flechas, griegos, matrices) y **vista previa vía filtros** | `tiny/equation:use`; `settings.php` (listas editables de símbolos) | WS `tiny_equation_filter` → `filter_manager::filter_text()` (`classes/external/filter.php:76`) | Inserta `$$…$$` (ejemplo `$$\pi$$`); se compone con `filter_mathjaxloader` |
| `tiny_recordrtc` | Grabar **audio/vídeo/pantalla** desde el navegador (MediaRecorder; mp3 con lame) y subirlo | `tiny/recordrtc:use`, `:recordaudio`, `:recordvideo`, `:recordscreen`; ajustes `allowedtypes`, bitrate audio/vídeo/pantalla, límites de tiempo | — | Sube con el mismo `editor_tiny/uploader` (`base_recorder.js:29`); bitrates audio 24-320 kbps; pantalla HD 1280×720 / FHD 1920×1080 (`classes/constants.php`) |
| `tiny_aiplacement` | Botones **Generar texto / Generar imagen** con el subsistema de IA del core (`core_ai`) | habilitado si el proveedor de IA lo permite (`utils::is_html_editor_placement_action_available`); la imagen exige poder tener ficheros; política de aceptación `core_ai/policy` | — | `plugininfo.php:33-115`; ver [[moodle-ia-sms-comunicacion-pagos]] |
| `tiny_autosave` | **Autoguardado de borradores** en servidor | `tiny/autosave:use`; ajuste `staleperiod` (def. **4 días**) | Tabla **`tiny_autosave`** (elementid, contextid, pagehash, userid, drafttext, draftid, pageinstance, timemodified); WS `tiny_autosave_resume_session`, `_update_session`, `_reset_session` | Ver 1.4 |
| `tiny_accessibilitychecker` | Verificador de accesibilidad (contraste de color, alt, tablas…) | `tiny/accessibilitychecker:use` | — | `amd/src/checker.js`, `colorbase.js` |
| `tiny_html` | Vista de **código fuente** con CodeMirror (carga diferida) | `tiny/html:use` | — | `amd/src/codemirror-lazy.js`, beautify |
| `tiny_noautolink` | Botón para marcar texto como "no auto-enlazar" (`<span class="nolink">`) | `tiny/noautolink:use` | — | Interactúa con los filtros ([[moodle-profundo-filtros]]) |
| `tiny_premium` | Activa plugins **premium de Tiny Cloud** (a11ycheck, advcode, footnotes, mergetags, autocorrect, advtable, casechange, checklist, editimage, export, formatpainter, linkchecker, math, pageembed, permanentpen, powerpaste, tableofcontents, spellchecker, typography) | `tiny/premium:use` + una por función; **requiere `tiny_premium/apikey`**; los scripts se cargan en runtime desde `https://cdn.tiny.cloud/1/<apikey>/tinymce/<version>/plugins.min.js` | — | `plugins/premium/amd/src/plugin.js:50-75`; `plugininfo.php:42`. **No es open source**: licencia/servicio de terceros |

### 1.3 Integración con la File API: `draftitemid`, filepicker y `pluginfile`

Es el flujo más importante de entender para el modelo de ficheros de la nueva plataforma.

```
Formulario (PHP)                     Navegador (Tiny)                    Servidor (File API)
──────────────────                   ─────────────────                   ───────────────────
file_prepare_standard_editor()   →   draftitemid (itemid)
   copia ficheros del área real          │ pega/arrastra imagen
   (contexto/componente/área/id)         ▼
   a draft area del usuario         editor_tiny/uploader POST
   y reescribe @@PLUGINFILE@@ →        /repository/repository_ajax.php?action=upload
   draftfile.php/<userctx>/user/draft/<itemid>/…                     repo "upload" → files(component=user, filearea=draft, itemid)
                                         │ (antivirus: repository/upload/lib.php:149)
                                         ▼
al guardar:                           texto HTML con URLs draftfile.php
file_postupdate_standard_editor() →  file_save_draft_area_files()  → mueve a (contexto destino, componente, área, itemid)
   guarda en BD texto con @@PLUGINFILE@@                                y sustituye URL draft → @@PLUGINFILE@@
al mostrar:
file_rewrite_pluginfile_urls($text,'pluginfile.php',$ctx,$comp,$area,$id)  → URL real + format_text()
```

| Pieza | Detalle | Ref. |
|---|---|---|
| Opciones de editor | `maxfiles`, `maxbytes`, `areamaxbytes`, `subdirs`, `return_types` (def. 15), `context`, `trusttext`, `noclean`, `enable_filemanagement`, `removeorphaneddrafts`, **`autosave` (def. true)** | `lib/form/editor.php:60-98` |
| Draft item | Si `maxfiles != 0` y no hay draft, `file_get_unused_draft_itemid()`. El editor recibe **cinco filepickers** (`image` = `web_image`, `media` = `video,audio`, `link` = `*`, `subtitle` = `.vtt`, `h5p` = `.h5p` solo si `moodle/h5p:deploy`) cada uno con `itemid=$draftitemid`, `env='editor'` | `lib/form/editor.php:341-410` |
| Invitados | `maxfiles=0` si invitado o sin sesión | `lib/form/editor.php:325-328` |
| Preparar | `file_prepare_standard_editor()` (L144) / `file_prepare_draft_area()` (L408): copia el área real al draft del usuario y convierte `@@PLUGINFILE@@` en URL `draftfile.php` | `lib/filelib.php` |
| Subida | `uploader.js` hace `POST` multipart a `/repository/repository_ajax.php?action=upload` con `repo_upload_file`, `itemid`, `repo_id` (el repositorio `upload`), `env`, `sesskey`, `client_id`, `savepath`, `ctx_id`, `accepted_types[]`. Responde `{url}` o evento `fileexists` | `lib/editor/tiny/amd/src/uploader.js:28-130` |
| Seguridad de subida | `repository_upload::upload()` (L53) ejecuta `\core\antivirus\manager::scan_file($_FILES[..]['tmp_name'], name, deleteinfected=true)` justo tras validar el `$_FILES` (L149) | `repository/upload/lib.php:149`; `repository/lib.php:1363` |
| Guardar | `file_postupdate_standard_editor()` (L245) / `file_save_draft_area_files()` (L1107): mueve ficheros al contexto/componente/área definitivos y reescribe URL de draft a `@@PLUGINFILE@@/` (`filelib.php:1334-1355`) | `lib/filelib.php` |
| Mostrar | `file_rewrite_pluginfile_urls()` (L492) cambia `@@PLUGINFILE@@/` por `…/pluginfile.php/<ctx>/<comp>/<area>/<itemid>/` (o lo inverso con `PLUGINFILE_REWRITE_REVERSE`); `format_text` emite aviso en debug si queda un token sin reescribir | `lib/filelib.php:492-530` |
| Servir draft | `draftfile.php`: exige login, no invitado, contexto `CONTEXT_USER` **del propio usuario**, componente `user`, área `draft`; `send_stored_file(..., forcedownload=true)` | `draftfile.php:25-100` |
| Servir definitivo | `pluginfile.php` → `file_pluginfile()` (`filelib.php:4485`) delega en la callback `<componente>_pluginfile()` (p. ej. `block_html_pluginfile`) que valida contexto/capability y llama `send_stored_file()`; cabeceras de caché, `forcedownload`, `filter` (opción `filteruploadedfiles`) | `pluginfile.php:36-50`; `lib/filelib.php:2712` |
| Limpieza | Los drafts de más de **4 días** (`component='user' AND filearea='draft'`) se purgan en el cron de `file_storage` | `lib/filestorage/file_storage.php:2273-2280` |
| Tabla `files` | `contenthash` (SHA1 del contenido; deduplicación), `pathnamehash` único, `contextid, component, filearea, itemid, filepath, filename, userid, filesize, mimetype, status, source, author, license, referencefileid` | `lib/db/install.xml:2634-2667` |

> [!tip] Resumen del modelo: **el texto HTML nunca contiene URLs absolutas de ficheros en BD**, sino `@@PLUGINFILE@@/nombre`; los binarios viven en `files` direccionados por (contexto, componente, área, itemid, ruta, nombre) con contenido deduplicado por hash en disco (`moodledata/filedir/ab/cd/<sha1>`).

### 1.4 `tiny_autosave` (detalle)

- Al abrir el formulario se calcula `pagehash = sha1($PAGE->url . '<>' . s($editor->get_text()))` y un `pageinstance` aleatorio de 16 bytes; backoff de 500 ms (`plugins/autosave/classes/plugininfo.php`). Solo se activa si `options['autosave']`.
- `autosave_manager` (`classes/autosave_manager.php`): `get_autosave_record()` busca por (elemento, contexto, `pagehash`, usuario); `create/update_autosave_record`, `resume_autosave_session()` (si el registro es de otra `pageinstance`, ofrece **restaurar**), `remove_autosave_record()`. Es **rancio** (`is_autosave_stale`, L179) si `timemodified < now - staleperiod (4 días)` **o** si algún fichero del draft asociado es más reciente (L196-205). Si cambia el draft id, copia los ficheros del draft antiguo al nuevo (`update_draftid_for_record`, L213).
- Complementa al plugin nativo `autosave`/`restoredraft` de TinyMCE (localStorage).

## 2. Reproductores de media (`media/player/*`)

| Plugin | Rango (menor = primero) | Qué reproduce | Ajustes | Ref. |
|---|---|---|---|---|
| `media_videojs` | **2000** | Todo `html_video`, `html_audio`, `media_source` + `.f4v,.flv` (lista configurable `videoextensions`/`audioextensions`, intersectada con lo soportado) con **Video.js 8.21.1** (+ `videojs-youtube` 3.0.1 y `ogv.js` 1.9.0 para Ogg vía WASM); subtítulos/pistas; ajuste `youtube` (def. 1) y `limitsize` | `media/player/videojs/settings.php`; `classes/plugin.php:63,260,337,398`; `thirdpartylibs.xml` | |
| `media_youtube` | 1001 | URL de YouTube (vídeo y playlist) vía `<iframe>`; ajuste `nocookie` (def. 0 → `youtube-nocookie.com`) | `media/player/youtube/settings.php:33` | `classes/plugin.php:43-204` |
| `media_vimeo` | 1010 | `https://player.vimeo.com/video/<id>` en iframe; ajuste `donottrack` (`dnt=1`) | `media/player/vimeo/settings.php` | `classes/plugin.php:36-115` |
| `media_html5video` | 50 | `<video>` nativo para `html_video` | — | `classes/plugin.php:36,114,156` |
| `media_html5audio` | 20 | `<audio>` nativo | — | `classes/plugin.php:36,80,108` |
| "link" / SWF | — | **No existe plugin `swf` en 5.0.11** (Flash eliminado). El "link" no es un plugin: es el *fallback* `fallback_to_link()` del gestor | — | `media/classes/manager.php:286-320` |

- **Orden de ejecución**: `media_plugins_sortorder` (por defecto `'videojs,youtube'`: `lib/db/install.php:134`) → `core_media_manager::get_players()` instancia solo los habilitados en ese orden (`media/classes/manager.php:157-172`). `embed_alternatives()` (L236-284) pasa las URL alternativas a cada reproductor; el primero que `list_supported_urls()` las soporta genera el HTML y reemplaza el `PLACEHOLDER`; cuando no queda ninguno, se emite un enlace "mediafallbacklink". `OPTION_FALLBACK_TO_BLANK` devuelve vacío en vez de enlace.
- Opciones del gestor: `nolink`, `embedorblank`, `trusted`, `block`, `originaltext` (`manager.php:51-90`). `split_alternatives()` interpreta `?d=WxH` en la URL para tamaño.
- Dónde se invoca: el filtro `mediaplugin` ([[moodle-profundo-filtros]]), recursos tipo `mod_resource`/`mod_url` ([[moodle-mod-recursos-contenido]]) y `$OUTPUT->...`.
- HTMLPurifier tiene definidos `video/audio/source/track` (`lib/weblib.php:1156-1186`) pero **no `iframe`**: los iframes de YouTube/Vimeo/H5P solo existen porque los inserta el filtro **post-limpieza**.

## 3. Content Bank y tipos de contenido

- Núcleo: `contentbank/classes/{contentbank,contenttype,content,helper}.php`, UI `contentbank/index.php`, `view.php`, `edit.php`, campos personalizados `contentbank/customfield.php`.
- Tabla **`contentbank_content`** (`lib/db/install.xml:4450-4471`): `name, contenttype, contextid, visibility, instanceid, configdata, usercreated, usermodified, timecreated, timemodified`; índice `contextid, contenttype, instanceid`. El binario está en `files` (componente `contentbank`) y se enlaza por `instanceid` (la entidad `contenttype` define el área).
- Contrato `\core_contentbank\contenttype` (abstracto): `create_content`, `upload_content`, `replace_content`, `delete_content`, `rename_content`, `move_content`, `get_view_content`, `get_download_url`, `get_icon`; **`can_access/upload/delete/manage/edit/download/copy`** (finales, componen capability + hook `is_*_allowed()` del plugin); `get_implemented_features()`, `get_manageable_extensions()`, `get_contenttype_types()`.
- Único tipo en 5.0.11: **`contenttype_h5p`** (`contentbank/contenttype/h5p/classes/contenttype.php`): extensiones `.h5p`, render en iframe `h5p/embed.php`, `is_access_allowed` según `moodle/h5p:deploy`, `delete_content` primero elimina el contenido H5P desplegado (`\core_h5p\api::delete_content_from_pluginfile_url`) y luego la fila del banco. Ver [[moodle-file-api-repositorios-contentbank-h5p]].
- Capabilities (`lib/db/access.php:2545-2670`): `moodle/contentbank:access`, `:upload`, `:deleteanycontent`, `:deleteowncontent`, `:manageanycontent`, `:manageowncontent`, `:useeditor`, `:downloadcontent`, `:copyanycontent`, `:copycontent`, `:configurecustomfields`, `:changelockedcustomfields`.
- Contextos: el banco existe por contexto (sistema, categoría, curso) — un docente ve el de su curso + el del sitio.

## 4. Conversores de documentos (`files/converter/*`)

| Pieza | Detalle | Ref. |
|---|---|---|
| API | `\core_files\converter` (`start_conversion`, `poll_conversion`, `can_convert_format_to`); interfaz `converter_interface` (`are_requirements_met`, `start_document_conversion`, `poll_conversion_status`, `supports`, `get_supported_conversions`). Elige el primer conversor habilitado que soporte (from→to), con *fallback* al siguiente si falla | `files/classes/converter.php:74-244`; `converter_interface.php` |
| Persistencia | Tabla **`file_conversion`** (`usermodified, sourcefileid, targetformat, status, statusmessage, converter, destfileid, data`); `\core_files\conversion` es una `persistent` con estados PENDING 0, IN_PROGRESS 1, COMPLETE 2, FAILED −1; tarea `conversion_cleanup_task` | `lib/db/install.xml:2686-2699`; `files/classes/conversion.php:37-62` |
| `fileconverter_unoconv` | Ejecuta **`unoconv`** (LibreOffice) con `exec()`: `unoconv -f <fmt> -o <out> <in>` en un directorio único temporal (borrado en `shutdown`); config `$CFG->pathtounoconv`; valida versión mínima y ruta; estado FAILED si código ≠ 0, fichero ausente o tamaño 0 | `files/converter/unoconv/classes/converter.php:82-200,263-360` |
| `fileconverter_googledrive` | Convierte **subiendo a Google Drive** (OAuth2 de sistema: `issuerid` → `\core\oauth2\api::get_system_oauth_client`), subida *resumable*, exporta a PDF y borra | `files/converter/googledrive/classes/converter.php:70-218` |
| Consumidor principal | `assign_feedback_editpdf` convierte envíos DOCX/ODT/PPT a PDF para anotar | `mod/assign/feedback/editpdf/classes/document_services.php:187-205`, `combined_document.php` |

## 5. Antivirus (`lib/antivirus/*`, `lib/classes/antivirus`)

- Gestor `\core\antivirus\manager` (`manager.php:70-165`): `scan_file($file,$filename,$deleteinfected)` itera los antivirus habilitados (`$CFG->antiviruses`, vacío por defecto: `lib/db/install.php:133`). En caso de **infección**: notifica (mensajería a admins), **cuarentena** (ZIP en carpeta `antivirus_quarantine` con detalles, `quarantine.php:39-75`), dispara el evento `virus_infected_file_detected`, borra el fichero y lanza `scanner_exception`; en caso de **error** de escaneo: evento `antivirus_scan_file_error` y política "tratar como virus" o "reintentar". `scan_data()` para contenido en memoria. Tarea `antivirus_cleanup_task` limpia la cuarentena (`lib/db/tasks.php:396`).
- Dónde se invoca: subida de repositorio (`repository/upload/lib.php:149`, `repository/lib.php:1363`), importación de backups de MoodleNet (`admin/tool/moodlenet/.../import_backup_helper.php:89`).
- `antivirus_clamav` (`lib/antivirus/clamav`): métodos `commandline` (`clamscan`) o **socket unix/TCP** (`pathtounixsocket`, `tcpsockethost`, `tcpsocketport`); en socket usa el protocolo `nINSTREAM` por trozos (32 MB, `scanner.php:31,320`) y para unix intenta primero `SCAN` y cae a `INSTREAM`; ajustes `clamfailureonupload` (`donothing`/`actlikevirus`/`tryagain`) y `tries` (`settings.php:37-73`).

## 6. Purificación HTML: `clean_text` + HTMLPurifier

- Entrada: `clean_text($text,FORMAT_HTML,$options)` (`lib/weblib.php:981`) → solo si `is_purify_html_necessary()` (L1012: texto vacío, solo dígitos o con únicamente `p/em/strong/br` sin entidades **se salta** el purificador) → `purify_html()` (L1061).
- Librería: **HTML Purifier 4.18.0** (`lib/thirdpartylibs.xml`), en `lib/htmlpurifier/` con extensiones Moodle en `locallib.php` (esquemas URI extra `rtsp`, `rtmp`, `irc`, `mms`, `gopher`, `teamspeak`).
- **Caché de resultados**: cache `core/htmlpurifier` (modo APPLICATION, `canuselocalstore`; `lib/db/caches.php:97-100`) con clave `|<versión>|<allowobjectembed>|<allowid>|<texto>`; valor `true` = "no cambió". Caché del serializador en `$CFG->localcachedir/htmlpurifier/<version>` (`weblib.php:1071`).
- Configuración (L1107-1143): `HTML.DefinitionID=moodlehtml` (Rev 7), `CSS.Proprietary=true`, `Core.ConvertDocumentToFragment`, UTF-8, **doctype XHTML 1.0 Transitional**, **esquemas URI permitidos**: `http, https, ftp, irc, nntp, news, rtsp, rtmp, teamspeak, gopher, mms, mailto` (**NO** `data:` ni `javascript:`), `Attr.AllowedFrameTargets=['_blank']`.
- Interruptores: `allowobjectembed` (admin → activa `HTML.SafeObject`, `Output.FlashCompat`, `HTML.SafeEmbed`), `allowid` (opción de la llamada → `Attr.EnableID`), `forceclean` (siempre limpiar), `enabletrusttext` (`admin/settings/security.php:68-69`).
- **Lista blanca ampliada** por Moodle (L1144-1190): elementos `nolink`, `tex`, `algebra`, `lang` (+ atributo `lang`), atributo `span@xxxlang` (hack multilang), `bdi`, `span@dir`, **`video`** (`src, crossorigin, poster, preload, autoplay, playsinline, loop, muted, controls, width, height`), **`audio`**, **`source`**, **`track`** (`kind, srclang, label, default`) y módulo **Ruby**. Todo lo demás es la lista estándar de HTMLPurifier XHTML1.0-Transitional (no incluye `iframe`, `script`, `style` en línea peligroso, `form`, `object` salvo `allowobjectembed`).
- Trust text: textos de usuarios con capability `moodle/site:trustcontent` se guardan "trusted" y con `enabletrusttext` y `trusttext_active()` **no se limpian** al mostrarlos (`formatting.php:187-194`). Es excepción de administradores/gestores.

## Lecciones para la nueva plataforma

1. **Editor**: usar un editor WYSIWYG moderno (TipTap/ProseMirror, Lexical o el propio TinyMCE con licencia OSS) con salida HTML (o JSON ProseMirror + HTML renderizado). Evitar los cinco "filepickers" por tipo: bastará un único *upload* con `purpose` (image/media/link/subtitle).
2. **Modelo de adjuntos**: copiar la idea **borrador → definitivo**, simplificada: `upload_session(id, user_id, created_at)` + `file(owner_type, owner_id, field, ...)`. Subir a `/api/uploads` devuelve un `fileId` y URL firmada; al guardar la entidad se "adopta" el fichero. Mantener **URL lógicas en el HTML** (`<img data-file-id="…">`) en lugar de `@@PLUGINFILE@@` y resolver al renderizar (URL firmadas/CDN).
3. **Almacenamiento direccionado por hash** (`contenthash` SHA-256) + tabla `file` de metadatos: deduplicación gratis; S3/MinIO en vez de `moodledata/filedir`.
4. **Autoguardado**: tabla `draft(user_id, entity_key, content, updated_at)` con *upsert* por clave estable y TTL (Moodle usa 4 días); restaurar en el cliente. Evitar `pagehash` por URL+texto.
5. **Seguridad de subida**: pipeline `upload → antivirus (ClamAV INSTREAM/clamd) → mime sniffing → almacenamiento`, con **cuarentena** y eventos; rechazar o marcar el fichero según política (`actlikevirus`/`tryagain`). Reutilizar clamd por TCP.
6. **Sanitización**: política explícita (OWASP Java HTML Sanitizer) con la misma lista blanca de Moodle (sin `iframe`/`script`; `video/audio/source/track`; esquemas `http/https/mailto`) + `rel="noopener noreferrer"` y `target=_blank`. **Sanitizar al guardar y/o al renderizar**, con caché por hash de contenido (idea de la caché `htmlpurifier`).
7. **Embebidos** (YouTube/Vimeo/H5P) mediante nodos tipados + lista blanca de dominios, `sandbox` en `<iframe>`, y opción `nocookie`/`dnt` por defecto.
8. **Reproductor**: un componente (Video.js o `<video>` + HLS) con registro de proveedores ordenado y *fallback* a enlace (la arquitectura `core_media_manager` es válida); omitir Flash/SWF y el conversor `ogv.js`.
9. **Conversión de documentos**: servicio asíncrono (cola + worker con LibreOffice headless en contenedor aislado) con tabla `file_conversion(status,…)`; evitar `exec()` en el proceso web; Google Drive solo si hay motivo (privacidad).
10. **Content bank**: es un repositorio de objetos H5P/ficheros reutilizables por contexto. Para el MVP basta un "banco de recursos del curso/institución" con permisos `view/use/manage` (12 capabilities de Moodle → 3-4 permisos).
11. **IA en el editor** (`tiny_aiplacement`): exponer "generar texto/imagen" como un servicio backend con política de aceptación del usuario, auditoría y límites; ver [[moodle-ia-sms-comunicacion-pagos]].
12. **Plugins Premium de Tiny** son SaaS de terceros: no depender de ellos.

## Rutas clave en el código

- `lib/editor/tiny/classes/editor.php:145` (`use_editor`), `classes/manager.php:38,229,270,564-640`, `amd/src/{editor,uploader,defaults,options}.js`, `plugins/*/classes/plugininfo.php`, `plugins/autosave/classes/autosave_manager.php`, `plugins/autosave/db/{install.xml,services.php}`, `plugins/premium/amd/src/plugin.js:50-75`
- `lib/form/editor.php:304-440`; `lib/filelib.php` (L144 `file_prepare_standard_editor`, L245 `file_postupdate_standard_editor`, L372 `file_get_unused_draft_itemid`, L408 `file_prepare_draft_area`, L492 `file_rewrite_pluginfile_urls`, L1107 `file_save_draft_area_files`, L1334 conversión a `@@PLUGINFILE@@`, L2712 `send_stored_file`, L4485 `file_pluginfile`); `draftfile.php`; `pluginfile.php`; `lib/filestorage/file_storage.php:2273`
- `repository/repository_ajax.php`, `repository/upload/lib.php:149`
- `media/classes/{manager,player,player_external,player_native}.php`, `media/player/*/classes/plugin.php`, `lib/classes/plugininfo/media.php`, `lib/db/install.php:134`
- `contentbank/classes/*`, `contentbank/contenttype/h5p/classes/contenttype.php`, `lib/db/install.xml:4450`, `lib/db/access.php:2545`
- `files/classes/{converter,conversion,converter_interface}.php`, `files/converter/{unoconv,googledrive}/classes/converter.php`
- `lib/classes/antivirus/{manager,quarantine,scanner}.php`, `lib/antivirus/clamav/classes/scanner.php`, `lib/antivirus/clamav/settings.php`
- `lib/weblib.php:981-1215` (purificación), `lib/htmlpurifier/locallib.php`, `lib/db/caches.php:97`, `admin/settings/security.php:68`
