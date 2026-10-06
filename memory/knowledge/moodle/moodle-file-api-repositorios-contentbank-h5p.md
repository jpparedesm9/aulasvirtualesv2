---
tipo: conocimiento
estado: vigente
fecha: 2026-10-06
tags: [moodle, moodle5, archivos, file-api, repositorios, contentbank, h5p, portfolio, plagiarism]
---

# Moodle 5.0 — File API, almacenamiento por hash, repositorios, Content bank, H5P, portfolios, plagio y MoodleNet

Parte de [[moodle-00-mapa]]. Relacionado: [[moodle-curso-modelo-datos-y-formatos]] (contextos), [[moodle-actividades-bloques-filtros-editores]] (editor y `*_pluginfile`), [[moodle-backup-restore-copia-cursos]] (ficheros en `.mbz`).

## 1. Modelo: metadatos en BD + contenido deduplicado por SHA-1 en disco

```
tabla files (metadatos)                          moodledata/filedir/ab/cd/abcdef...(sha1)   <- contenido, 1 copia por contenido
 contenthash ───────────────────────────────────► (nombre de archivo = sha1 del contenido)
 pathnamehash (sha1 de contextid+component+filearea+itemid+filepath+filename), UNIQUE
 contextid, component, filearea, itemid, filepath, filename  ← "dirección lógica"
```

Dos "ficheros" lógicos con el mismo contenido comparten un único archivo físico. Borrar una fila `files` sólo elimina el blob físico cuando ya nadie lo referencia (`file_system::is_file_removable()` y limpieza diferida en cron → `trashdir`).

### Tabla `files` (`lib/db/install.xml` L2632)
| Campo | Significado |
|---|---|
| `contenthash` (char 40) | sha1 del contenido → ruta física `filedir/<h[0:2]>/<h[2:4]>/<hash>` (`file_system_filedir::get_contentdir_from_hash`) |
| `pathnamehash` (char 40, UNIQUE) | sha1 de la ruta lógica completa |
| `contextid` | contexto propietario (curso, módulo, usuario, bloque, sistema...) — **la autorización depende del contexto** |
| `component` | dueño: `mod_page`, `course`, `user`, `block_html`, `question`, `core`, `backup`, `contentbank`... |
| `filearea` | área dentro del componente: `content`, `intro`, `attachment`, `draft`, `private`, `overviewfiles`, `summary`, `submission_files`, `backup`... |
| `itemid` | id de la entidad (post, entrega, usuario, draftid...) |
| `filepath` / `filename` | carpetas virtuales (`/a/b/`) y nombre; los directorios son filas con `filename='.'` |
| `userid`, `author`, `license` (FK lógica a `license.shortname`), `source`, `mimetype`, `filesize`, `status` (>0 = infectado/perdido), `sortorder`, `timecreated/modified` | |
| `referencefileid` | si no es nulo, el fichero es **proxy de un archivo externo** (ver §4) |

Índices: `component,filearea,contextid,itemid`, `contenthash`, `pathnamehash` (único), `license`, `filename`.

Otras tablas: `files_reference` (`repositoryid`, `reference`, `referencehash`, `lastsync`; único `referencehash,repositoryid`), `file_conversion` (conversiones de documentos: `sourcefileid`, `targetformat`, `status`, `converter`, `destfileid`), `license` (CC, copyright...).

### Clases (`lib/filestorage/`)
| Clase | Rol |
|---|---|
| `file_storage` (`get_file_storage()`) | API de alto nivel: `create_file_from_string/pathname/url/storedfile/reference`, `get_file`, `get_area_files`, `get_directory_files`, `delete_area_files`, `move_area_files_to_new_context`, `get_unused_filename`, `get_user_draft_items`, `convert_image`/previews, `cron()` (borra drafts > 4 días, previews huérfanas, ficheros de contextos borrados), referencias (`create_file_from_reference`, `search_references`, `update_references_to_storedfile`, `import_external_file`) |
| `stored_file` | objeto de un fichero: `get_content()`, `copy_content_to()`, `get_content_file_handle()`, `get_psr_stream()`, `delete()`, `rename()`, `replace_file_with()`, `extract_to_storage()` |
| `file_system` (abstracta) / `file_system_filedir` | backend de bytes. Extensible: `$CFG->alternative_file_system_class` (ej. `\local_myfilestorage\file_system` con S3/objeto, `config-dist.php:1200`), `xsendfile` |
| `file_packer`, `zip_packer`, `tgz_packer`, `mbz_packer`, `zip_archive`, `tgz_extractor` | empaquetado (backup, descargas) |
| `lib/filebrowser/file_browser.php` (+ `file_info_context_*`) | navegación virtual por contexto para el selector de ficheros y WebDAV (`get_file_info`) |
| `lib/filelib.php` | helpers procedimentales (L5422 líneas): draft areas, `send_stored_file`, `file_pluginfile`, `download_file_content` (cURL con `curl_security_helper` anti-SSRF), `mimeinfo()` |

> [!tip] Idea clave
> La "identidad" de un fichero **no** es un id sino la tupla (contexto, componente, área, itemid, ruta, nombre). Esto da aislamiento por contexto y permite que cada plugin gestione sus áreas, pero complica referencias y migraciones.

## 2. Draft area: el patrón de subida desde formularios

1. Al abrir un formulario con editor/`filemanager`, `file_prepare_standard_editor()` / `file_prepare_draft_area(&$draftitemid, $contextid, $component, $filearea, $itemid, $options, $text)` (`lib/filelib.php:408`) copia los ficheros existentes al **área de borrador del usuario**: `contextid = ctx(user)`, `component='user'`, `filearea='draft'`, `itemid=$draftitemid` (generado por `file_get_unused_draft_itemid()`).
2. El navegador sube/edita ficheros contra el draft (`repository/draftfiles_ajax.php`, `repository/repository_ajax.php`, widget `filepicker.js`); se aplican cuotas y *rate limit* (`DRAFT_AREA_BUCKET_CAPACITY=50`, `DRAFT_AREA_BUCKET_LEAK=0.2`).
3. Al enviar el formulario, `file_save_draft_area_files($draftitemid, $contextid, $component, $filearea, $itemid, $options, $text)` (L1107) **sincroniza** el draft con el área definitiva: crea/actualiza/borra ficheros (dedupe por hash), reescribe en el texto las URLs `@@PLUGINFILE@@`/`draftfile.php` y aplica `maxfiles`, `maxbytes`, `areamaxbytes`, `subdirs`, `accepted_types`.
4. Los drafts huérfanos los borra `file_storage::cron()` (> 4 días, `filepath='/' AND filename='.'`).

Endpoints PHP: `draftfile.php`, `pluginfile.php`, `tokenpluginfile.php` (acceso con token de web service, sin cookies, CORS abierto), `file.php` (legacy curso), `webservice/pluginfile.php`.

## 3. Servir ficheros: `pluginfile.php` y autorización por componente

`pluginfile.php` → `file_pluginfile($relativepath, $forcedownload, $preview, $offline, $embed)` (`lib/filelib.php:4485`). URL: `/pluginfile.php/{contextid}/{component}/{filearea}/{itemid}/{path…}/{filename}`.

Flujo:
1. Parsea `contextid`, `component`, `filearea`; `get_context_info_array()` → `[$context,$course,$cm]`.
2. Ramas por componente: `blog`, `user` (profile, icon, private, draft, backup), `course` (summary, overviewfiles, legacy), `coursecat`, `backup` (áreas `course`/`section`/`activity`/`automated` con capacidad de descarga), `question`, `grade`, `badges`, `group`, `block_*`, **`mod_*`** (y subplugins).
3. Para módulos: `require_course_login($course, true, $cm)`; si `filearea==='intro'` y la capability lo permite, se sirve sin más; en otro caso invoca el callback **`{component}_pluginfile($course,$cm,$context,$filearea,$args,$forcedownload,$options)`** del plugin (p.ej. `page_pluginfile()` en `mod/page/lib.php:319`) que comprueba capacidades y llama `send_stored_file()`. Si el callback no envía, termina en `send_file_not_found()`.
4. `send_stored_file()` gestiona caché HTTP (`lifetime`), `Content-Disposition`, *range requests* (`byteserving_send_file`), `X-Sendfile`/`X-Accel-Redirect` (`file_system::xsendfile`), previews y filtros.

> [!warning] Seguridad
> **No hay lista de control de acceso por fichero**: el permiso se resuelve en el callback del plugin dueño. Esto da flexibilidad pero implica que cada plugin debe implementarlo correctamente. En la nueva plataforma, centralizarlo.

También: `lib/classes/antivirus/{manager,scanner,quarantine}.php` + plugin `antivirus/clamav` (escaneo al subir; `files.status`), y `lib/classes/files/curl_security_helper.php` (bloquea SSRF por IP/puertos al descargar URLs).

## 4. Repositorios (`repository/*`, API de repositorios)

Un **repositorio** es un conector que lista/busca ficheros de una fuente y los trae a una draft area (copia) o los enlaza (referencia/alias). Se invoca desde el *file picker*.

Tablas:
| Tabla | Rol |
|---|---|
| `repository` | tipo instalado: `type` (nombre del plugin), `visible`, `sortorder` |
| `repository_instances` | instancia configurada: `typeid`, `name`, `userid`, `contextid` (sitio/curso/usuario), credenciales (`username`,`password`), `readonly` |
| `repository_instance_config` | pares `name/value` por instancia |
| `files_reference` + `files.referencefileid` | referencias a ficheros externos (alias) |

Clase base `repository` en `repository/lib.php` (2800+ líneas) con métodos para el plugin: `get_listing($path,$page)`, `search($text,$page)`, `get_file($url,$filename)`, `check_login()/print_login()/logout()`, `supported_filetypes()`, `supported_returntypes()` (retorno por constantes **`FILE_INTERNAL=2`** copia, **`FILE_EXTERNAL=1`** enlace URL, **`FILE_REFERENCE=4`** alias, **`FILE_CONTROLLED_LINK=8`** enlace controlado con permisos en el origen), `sync_reference(stored_file)`, `send_file()`, `get_reference_details()`, `type_config_form()`, `instance_config_form()`, `callback()` (OAuth). Utilidades: `repository::copy_to_area()`, `move_to_filepool()`, `antivir_scan_file()`.

Repositorios incluidos en 5.0 (con retornos soportados, verificados en cada `lib.php`):

| Plugin | Fuente | Retornos |
|---|---|---|
| `upload` | subida desde el equipo | INTERNAL (+FILE_AREA) |
| `user` ("Private files") | archivos privados del usuario | INTERNAL, REFERENCE |
| `recent` | archivos recientes | INTERNAL |
| `local` | ficheros del sitio/curso/actividades (contextos) | INTERNAL, REFERENCE |
| `coursefiles` | archivos legacy del curso | INTERNAL, REFERENCE |
| `areafiles` | área de ficheros de un componente | EXTERNAL |
| `contentbank` | Content bank | INTERNAL, REFERENCE |
| `url` | descarga desde URL | EXTERNAL, INTERNAL |
| `webdav` | servidor WebDAV | EXTERNAL, INTERNAL |
| `filesystem` | carpeta del servidor | INTERNAL, REFERENCE |
| `dropbox` | Dropbox (OAuth2) | EXTERNAL, INTERNAL, REFERENCE |
| `googledocs` | Google Drive | INTERNAL, CONTROLLED_LINK |
| `onedrive` | Microsoft OneDrive | INTERNAL, CONTROLLED_LINK |
| `nextcloud` | Nextcloud/ownCloud (OAuth2) | INTERNAL, REFERENCE, CONTROLLED_LINK |
| `s3` | Amazon S3 (`S3.php` embebido) | INTERNAL |
| `equella`, `merlot` | repositorios institucionales | INTERNAL/REFERENCE, EXTERNAL |
| `flickr`, `flickr_public`, `wikimedia`, `youtube` | contenido público | EXTERNAL, INTERNAL |

Contexto de acceso: `repository::check_capability()`; instancias a nivel de sitio, curso (`moodle/course:managefiles`) o usuario; la visibilidad depende del contexto (`get_contextvisibility`).

## 5. Content bank (`contentbank/`)

Almacén de **contenido reutilizable** (H5P, y ampliable) por contexto (sitio, categoría, curso), distinto de las actividades: se crea/edita/compartiren el banco y se inserta en cursos con el editor (TinyMCE H5P) o `repository_contentbank`.

- Tabla `contentbank_content` (`lib/db/install.xml` L4449): `name`, `contenttype` (plugin), `contextid`, `visibility` (`VISIBILITY_PUBLIC` / `VISIBILITY_UNLISTED`), `instanceid`, `configdata`, `usercreated`, `usermodified`, `timecreated/modified`. El fichero real está en `files` con `component='contentbank'`, `filearea='public'`, `itemid=contentbank_content.id`.
- API: `\core_contentbank\contentbank` (`contentbank/classes/contentbank.php`), `\core_contentbank\content`, `\core_contentbank\contenttype` (abstracta: `create_content`, `upload_content`, `replace_content`, `delete_content`, `rename_content`, `move_content`, `get_view_content`, `can_access/upload/delete/manage/edit/download/copy`, `get_implemented_features()`, `get_manageable_extensions()`, `get_contenttype_types()`). Subplugin en `contentbank/contenttype/h5p/` (`contenttype_h5p`).
- Soporta campos personalizados (`contentbank/customfield.php`, `classes/customfield/`), copia en backup (`backup_contentbankcontent_structure_step`).

## 6. H5P (`h5p/`, `mod/h5pactivity`, `contentbank/contenttype/h5p`)

- Moodle integra la librería oficial H5P (`h5p/h5plib/v128/` — core PHP `H5PCore`, `H5PEditor`, validator) mediante adaptadores propios: `h5p/classes/core.php`, `framework.php` (implementa `H5PFrameworkInterface`), `factory.php` (construye core/framework/storage/validator/editor), `file_storage.php` (guarda librerías y contenido en `files` con `component='core_h5p'` y áreas `libraries`, `content`, `cachedassets`, `export`), `editor*.php`, `player.php`, `api.php`, `helper.php`.
- Tablas: `h5p_libraries` (`machinename`, `title`, `major/minor/patchversion`, `runnable`, `embedtypes`, `preloadedjs/css`, `semantics` JSON, `enabled`...), `h5p_library_dependencies`, `h5p` (contenido: `jsoncontent`, `mainlibraryid`, `displayoptions`, `pathnamehash`, `contenthash`, `filtered`), `h5p_contents_libraries`, `h5p_libraries_cachedassets`.
- Flujo: se sube un `.h5p` (zip) → `core::save_h5p` valida y extrae librerías (instalación de librerías desde el paquete o desde el Hub, requiere capability `moodle/h5p:updatelibraries`) → contenido en `h5p`. La reproducción usa `h5p/embed.php` (iframe aislado) con filtro `displayh5p` o `mod_h5pactivity`.
- `mod_h5pactivity`: tablas `h5pactivity`, `h5pactivity_attempts`, `h5pactivity_attempts_results`; recibe sentencias **xAPI** del iframe (subsistema `lib/xapi/`, handler `mod_h5pactivity\xapi\handler`) y las convierte en calificación (`grade_update`) y reportes por pregunta. `backup_xapistate_structure_step` guarda el estado xAPI.

## 7. Portfolios (`portfolio/`, `lib/portfoliolib.php`)

Exportar contenido de Moodle (entregas, mensajes de foro, etc.) a servicios externos. Plugins: `portfolio/download` (zip), `portfolio/flickr`, `portfolio/googledocs`. Tablas: `portfolio_instance`, `portfolio_instance_config`, `portfolio_instance_user`, `portfolio_log` (anti-duplicados: `caller_class`, `caller_sha1`), `portfolio_tempdata` (datos temporales; ficheros en cola como `files` con itemid=id). Patrón: `portfolio_add_button` (botón en módulo) + `portfolio_caller_base` (cada módulo expone qué exportar, `lib/portfolio/caller.php`) + `portfolio_plugin_base` (destino, `lib/portfolio/plugin.php`) + `portfolio_exporter`. Legado de baja adopción.

## 8. API de plagio (`plagiarism/`)

No incluye plugins en 5.0, sólo la **API de extensión**: `plagiarism/lib.php` define `abstract class plagiarism_plugin` (`get_links($linkarray)`, `print_disclosure($cmid)`), `lib/plagiarismlib.php` (`plagiarism_get_links()`, `plagiarism_print_disclosure()`, `plagiarism_load_available_plugins()`). Los módulos que declaran `FEATURE_PLAGIARISM` (assign, forum, workshop) invocan los hooks para mostrar enlaces/puntuaciones junto a cada entrega; el servicio externo (Turnitin, Copyleaks...) lo implementa el plugin de terceros. Hay hooks de backup `backup_plagiarism_plugin`.

## 9. MoodleNet

`lib/classes/moodlenet/` (`activity_sender`, `course_sender`, `course_partial_sender`, `resource_packager`, `moodlenet_client`, `share_recorder`, `share_progress_table`, `utilities`) y `moodlenet/shareprogress.php`: permite **compartir una actividad o un curso (backup `.mbz`)** a un MoodleNet externo mediante OAuth2. Tabla `moodlenet_share_progress` (`type`, `courseid`, `cmid`, `userid`, `resourceurl`, `status`). Reutiliza el motor de backup ([[moodle-backup-restore-copia-cursos]]) para empaquetar. Es opcional y poco central.

## 10. Descargas de curso

`course/downloadcontent.php` (usa `core\content\export\zipwriter`) + callbacks `mod_X_export_contents()` / `\core\content\exporter` por actividad: permite "descargar contenido del curso" en un zip (`course.downloadcontent`, `course_modules.downloadcontent`), con `files/classes/archive_writer.php` (stream de zip).

## Lecciones para la nueva plataforma

- **Replicar el almacenamiento content-addressable**: tabla `stored_object(sha256 PK, size, mime, storage_key, created_at)` + `file_asset(id uuid, object_sha256 FK, owner_type, owner_id, area, path, name, uploaded_by, license, status, created_at)`; los blobs en S3/MinIO con clave `ab/cd/<sha256>`. Dedupe, copias baratas (copiar un curso copia sólo filas) y GC por referencias (`ref_count` o job). Preferir **SHA-256** a SHA-1.
- **Evitar** la tupla (`component`,`filearea`,`itemid`) como única identidad textual: usar FK polimórfica explícita (`owner_type`/`owner_id`) o tablas de enlace tipadas (`page_attachment`, `submission_file`) con restricción FK; así hay integridad y consultas de uso (`SELECT … FROM file_usage`).
- **Replicar el draft/staging**: subida directa a objeto con **URL pre-firmada** (S3 presigned PUT) a un área temporal por usuario; al guardar la entidad, un comando "attach" mueve/relaciona y expira lo no usado (TTL 4 días como Moodle). En Next.js: componente de subida con progreso, reintentos y chunked uploads (tus/multipart).
- **Autorización de descargas centralizada**: endpoint `GET /files/{id}` en Spring que resuelve el `owner` y delega a un `FileAccessPolicy` por tipo de dueño (equivalente a `*_pluginfile`), con soporte de `Range`, `ETag/Cache-Control` y redirección a URL firmada de corta vida (equivalente a X-Sendfile). Token por query para clientes sin cookies (como `tokenpluginfile.php`).
- **Repositorios externos** (Drive, OneDrive, Dropbox, URL): reducirlos a un **selector de importación** con conectores OAuth (copia al almacenamiento propio como `FILE_INTERNAL`); evitar la complejidad de `FILE_REFERENCE`/`CONTROLLED_LINK`/`files_reference.lastsync` en el MVP. Si se necesitan enlaces vivos, modelarlos como actividad `url`/`lti` y no como "ficheros proxy".
- **Seguridad**: antivirus (ClamAV vía INSTREAM) antes de confirmar el attach, `status` en el asset, límites por tipo/tamaño, anti-SSRF al descargar URLs (bloquear rangos privados, como `curl_security_helper`), `Content-Disposition: attachment` para HTML/SVG subido por usuarios y dominio separado para contenido de usuario.
- **Content bank/H5P**: tratar H5P como tipo de contenido propio (`content_item(type='h5p')`) reutilizable entre cursos y reproducido en iframe sandbox; usar la librería H5P estándar (`h5p-standalone` en Next.js para reproducir; edición con H5P Editor requiere PHP/Node — valorar el servicio Lumi/H5P-NodeJS-library como microservicio) y recibir xAPI a un endpoint propio (`/xapi/statements`) para calificaciones. Evitar replicar el portfolio y MoodleNet; plagio mediante integración LTI/webhook (`plagiarism_check_requested` evento).
- **Conversión y previews**: pipeline asíncrono (`file_conversion` como `job`) con LibreOffice/ImageMagick/ffmpeg en worker; el estado de conversión en tabla propia y thumbnails derivados `derived_asset(source_sha256, kind, width, key)`.
- **Cuotas**: replicar `maxbytes` por curso/actividad y `areamaxbytes` (cuota por área/usuario); aplicarlo en el backend, no sólo en UI.

## Rutas clave en el código

- `lib/filestorage/file_storage.php`, `stored_file.php`, `file_system.php`, `file_system_filedir.php` (`get_contentdir_from_hash` ≈ L176), `lib/filestorage/*packer.php`
- `lib/filelib.php` (`file_prepare_draft_area` L408, `file_save_draft_area_files` L1107, `send_stored_file` L2712, `file_pluginfile` L4485)
- `pluginfile.php`, `draftfile.php`, `tokenpluginfile.php`, `file.php`, `lib/filebrowser/*`
- `lib/db/install.xml` (`files` L2632, `files_reference` L2669, `file_conversion` L2685, `repository*` L2706-2740, `license` L2987, `portfolio_*` L2532-2600, `h5p*` L4360-4450, `contentbank_content` L4449, `moodlenet_share_progress` L4859)
- `repository/lib.php`, `repository/*/lib.php`, `repository/filepicker.js`, `repository/draftfiles_ajax.php`
- `contentbank/classes/{contentbank,content,contenttype}.php`, `contentbank/contenttype/h5p/`
- `h5p/classes/{core,framework,factory,file_storage,player,editor}.php`, `h5p/h5plib/v128/`, `mod/h5pactivity/`
- `portfolio/`, `lib/portfoliolib.php`, `lib/portfolio/{caller,plugin,exporter}.php`
- `plagiarism/lib.php`, `lib/plagiarismlib.php`
- `lib/classes/moodlenet/`, `moodlenet/shareprogress.php`
- `lib/classes/antivirus/`, `lib/classes/files/curl_security_helper.php`, `files/classes/archive_writer.php`
- `config-dist.php` L1200 (`alternative_file_system_class`)
