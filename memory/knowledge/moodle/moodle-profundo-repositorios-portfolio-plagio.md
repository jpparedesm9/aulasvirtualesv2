---
tipo: conocimiento
estado: vigente
fecha: 2026-10-06
tags: [moodle, moodle5, profundo, repositorios, oauth2, portfolio, plagiarism, filepicker]
---

# Moodle 5.0.11 — Repositorios (`repository_*`), OAuth2, portfolios y plagio (análisis profundo)

Profundiza la sección 4 y 7 de [[moodle-file-api-repositorios-contentbank-h5p]] (que solo describe la API en abstracto). Aquí está **cada repositorio real del código**, el flujo exacto del *filepicker*, las tablas OAuth2 y el pipeline de portfolio. Relacionado: [[moodle-interoperabilidad-lti-oauth-estandares]], [[moodle-seguridad-privacidad]]. Rutas relativas a la raíz de Moodle 5.0.11.

> [!info] Inventario real
> `repository/` tiene **21 plugins** en 5.0.11: `areafiles`, `contentbank`, `coursefiles`, `dropbox`, `equella`, `filesystem`, `flickr`, `flickr_public`, `googledocs`, `local`, `merlot`, `nextcloud`, `onedrive`, `recent`, `s3`, `upload`, `url`, `user`, `webdav`, `wikimedia`, `youtube`. Habilitados por defecto en una instalación nueva: `upload`, `local`, `recent`, `user`, `url`, `contentbank`, `areafiles`, `youtube`, `wikimedia` (los que traen `db/install.php`). `portfolio/` tiene **3**: `download`, `flickr`, `googledocs`. `plagiarism/` **no incluye ningún plugin**, solo la interfaz.

## 1. Modelo de datos

| Tabla (`lib/db/install.xml`) | Campos | Función |
|---|---|---|
| `repository` | `id`, `type` (nombre del plugin), `visible`, `sortorder` | **Tipo** instalado/activado por el admin |
| `repository_instances` | `id`, `name`, `typeid`, `userid`, `contextid`, `username`, `password`, `timecreated/modified`, `readonly` | **Instancia** configurada (sitio, curso o usuario). `contextid` decide quién puede verla |
| `repository_instance_config` | `instanceid`, `name`, `value` | Opciones por instancia (p. ej. `webdav_server`, `fs_path`, `issuerid`) |
| `files` | ... `source`, `author`, `license`, `referencefileid` | Archivo; si `referencefileid` != null es un **alias** a `files_reference` |
| `files_reference` | `repositoryid`, `lastsync`, `reference` (texto serializado propio del repo), `referencehash` | Referencia a un archivo en un repositorio externo (único por `referencehash+repositoryid`) |
| `oauth2_issuer` | `name`, `image`, `baseurl`, `clientid`, `clientsecret`, `loginscopes`, `loginscopesoffline`, `loginparams*`, `alloweddomains`, `scopessupported`, `enabled`, `showonloginpage`, `basicauth`, `sortorder`, `requireconfirmation`, `servicetype`, `loginpagename`, `systememail` | Proveedor OAuth2/OIDC |
| `oauth2_endpoint` | `issuerid`, `name`, `url` (`authorization_endpoint`, `token_endpoint`, `userinfo_endpoint`, `webdav_endpoint`, `ocs_endpoint`...) | Endpoints del issuer |
| `oauth2_system_account` | `issuerid`, `refreshtoken`, `grantedscopes`, `email`, `username` | **Cuenta de servicio** (acceso offline del sitio) |
| `oauth2_access_token` | `issuerid`, `token`, `expires`, `scope` | Token de la cuenta de sistema (uno por issuer) |
| `oauth2_refresh_token` | `userid`, `issuerid`, `token`, `scopehash` | Refresh token por usuario (si `autorefresh`) |
| `oauth2_user_field_mapping` | `issuerid`, `externalfield`, `internalfield` (único por interno) | Mapeo de claims `userinfo` a campos de `user` |
| `repository_onedrive_access` | `permissionid`, `itemid` | Permisos temporales concedidos en OneDrive (`remove_temp_access_task`) |

Los **tokens de usuario** (no sistema) no se guardan en BD: `core\oauth2\client::store_token` delega en la sesión (`lib/classes/oauth2/client.php:195-200`); solo el token de la cuenta de sistema se persiste en `oauth2_access_token` (L201-232) y se renueva cada hora (tarea `core\oauth2\refresh_system_tokens_task`, minuto 30, `lib/db/tasks.php:351`).

## 2. API de repositorio (clase base `repository`, `repository/lib.php`)

### 2.1 Constantes de tipo de retorno (L30-33)

| Constante | Valor | Significa |
|---|---|---|
| `FILE_EXTERNAL` | 1 | Se inserta un **enlace** (URL) en el contenido |
| `FILE_INTERNAL` | 2 | Se **copia** el archivo a Moodle (`files` en área draft) |
| `FILE_REFERENCE` | 4 | **Alias** (`files_reference`): contenido en origen, sincronizado (`sync_reference`) |
| `FILE_CONTROLLED_LINK` | 8 | Enlace **con control de acceso** en el origen (el repo comparte el archivo con el usuario final; Nextcloud/Google/OneDrive con cuenta de sistema) |

### 2.2 Ciclo de vida de plugin y de instancia

```text
repository_type (L57)    : create() / update_options() / update_visibility() / move_order() / delete($downloadcontents)
repository (abstract, L497):
   __construct($repositoryid, $context, $options, $readonly)       # carga repository_instances + repository_instance_config
   static get_instances(['currentcontext','context','onlyvisible','type','userid','accepted_types','return_types','disable_types'])  # L1018
   static create($type,$userid,$context,$params,$readonly)          # L1952 : crea instancia
   final check_capability()                                         # L753
```

**Control de acceso** (`check_capability`, L753-812): requiere `repository/<tipo>:view` en el contexto actual; si el repo es de **contexto usuario**, solo su dueño; si es de **curso**, solo desde ese curso (o módulo/bloque dentro); durante "login como" se bloquea si el repo `contains_private_data()` o es de usuario.

### 2.3 Métodos que implementa un plugin

| Método | Obligatorio | Descripción |
|---|---|---|
| `get_listing($path='', $page='')` (L2179) | sí | Devuelve array: `list` (ítems con `title`, `source`, `size`, `date`, `thumbnail`, `children`...), `path` (migas), `dynload`, `nologin`, `nosearch`, `norefresh`, `manage`, `total/perpage/page/pages`, `login*`, `issearchresult` |
| `search($text,$page)` | opcional | Buscar |
| `check_login()` / `print_login()` / `logout()` | si requiere cuenta | Formulario de login (JSON) o OAuth |
| `get_file($source,$filename)` | sí (si INTERNAL) | Descarga a ruta temporal; retorna `['path'=>..., 'url'=>...]` |
| `get_file_reference($source)` / `get_link($ref)` | EXTERNAL/REFERENCE | Serializa referencia / URL |
| `get_file_source_info($source)` | recomendado | Texto que queda en `files.source` |
| `sync_reference(stored_file)` | REFERENCE | Actualiza tamaño/contenido, con límite temporal |
| `send_file($storedfile, ...)` | REFERENCE | Sirve el archivo referenciado a un usuario final |
| `supported_returntypes()`, `supported_filetypes()` (L1895-1907) | sí | Combinación de `FILE_*` y tipos MIME aceptados |
| `callback()` | OAuth | Recibe el redirect del proveedor |
| `type_config_form()`, `instance_config_form()`, `get_type_option_names()`, `get_instance_option_names()` | config | Opciones de admin y de instancia |
| `contains_private_data()` (L1885) | sí | Si `true`, se oculta en "login como" |
| `cron()` | opcional | Mantenimiento |
| `has_moodle_files()` | repos internos | Marca que el origen son archivos de Moodle (usa `file_info`) |

### 2.4 Flujo del *filepicker* (cliente `repository/filepicker.js`, 2283 líneas, YUI; servidor `repository/repository_ajax.php`)

```text
Cliente (M.core_filepicker.show)                           Servidor (repository_ajax.php)
  abre dialogo -> carga lista de repos del cliente            action = sign|signin|list : check_login() ? prepare_listing(get_listing(path,page)) : print_login()
  elige repo, navega carpetas  ───POST list───────────────▶  JSON {list, path, ...}
  buscar                       ───POST search─────────────▶  prepare_listing(search(texto,page)), issearchresult=true
  login/logout                 ───POST login|logout───────▶  print_login()/logout()
  seleccionar archivo          ───POST download───────────▶  ver 2.5
  subir desde disco            ───POST upload (multipart)─▶  repository_upload::process_upload
  sobrescribir / borrar tmp    ───POST overwrite|deletetmpfile
  resultado ◀── JSON {url, id (itemid draft), file, icon} o event 'fileexists'
```

### 2.5 Acción `download` (L136-326) — la más importante

```text
validar que el tipo MIME del archivo está en accepted_types
sourcekey = sha1(source . repository::get_secret_key() . sesskey())  -> debe coincidir (anti-manipulación de 'source')   # L158
reference = repo->get_file_reference(source)
si (repositoryallowexternallinks || env=='url') && linkexternal=='yes' && repo soporta FILE_EXTERNAL:
      devolver {type:'link', url: repo->get_link(reference)}                                                           # no se copia nada
si no:
   record = {component:'user', filearea:'draft', itemid, license, author, source: get_file_source_info()}
   si !repo->file_is_accessible(source) -> error
   si usefilereference || usecontrolledlink: fs->create_file_from_reference(record, repo_id, reference)               # alias
   sino si repo->has_moodle_files(): repo->copy_to_area(reference, record, maxbytes, areamaxbytes)                    # copia interna
   sino: downloaded = repo->get_file(reference, filename)
         controles: maxbytes ; file_is_draft_area_limit_reached(areamaxbytes) ; file_is_draft_areas_limit_reached(userid)
         repository::move_to_filepool(downloaded.path, record)                                                          # antivirus + hash + files
```

Controles transversales: **cuota de área** (`areamaxbytes`), **máximo de borradores por usuario** (`maxdraftitemids`), **rate limit** de áreas borrador (*token bucket*: `DRAFT_AREA_BUCKET_CAPACITY=50`, `DRAFT_AREA_BUCKET_LEAK=0.2`, `lib/filelib.php:46-51,634-635`) y antivirus (`repository::antivir_scan_file`, `core\antivirus\manager::scan_file`).

Ajustes globales (`admin/settings/plugins.php:463-467`): `repositorycacheexpire=120` s, `repositorygetfiletimeout=30` s, `repositorysyncfiletimeout=1` s, `repositorysyncimagetimeout=3` s, `repositoryallowexternallinks=1`.

## 3. Catálogo de los 21 repositorios

| Repositorio | Origen | Retornos (`supported_returntypes`) | Autenticación / configuración | Detalles técnicos (líneas) |
|---|---|---|---|---|
| `upload` | Disco del usuario | INTERNAL | ninguna | `process_upload` (L81-295): lee `$_FILES['repo_upload_file']`, antivirus **antes** de nada (L146), normaliza nombre con `PARAM_FILE`, valida MIME vs `accepted_types`, `maxbytes`, cuotas de draft; si el nombre existe, ofrece `fileexists` (renombrar `unusedfilename` o `overwrite`) |
| `local` | **Archivos de Moodle** de otros contextos (sitio, categoría, curso, módulos) | INTERNAL \| REFERENCE | cap `repository/local:view` | navega con `file_browser`; `has_moodle_files=true`; `copy_to_area` |
| `user` | **Archivos privados** del usuario (`user/private`) | INTERNAL \| REFERENCE | contexto usuario | `send_file` propio (L172); `contains_private_data()` |
| `recent` | Últimos archivos del usuario | INTERNAL | ajustes `recentfilesnumber` (50) y `recentfilestimelimit` (24 sem = `6*4*WEEKSECS`) | SQL `L95-110`: `files` del usuario, `referencefileid IS NULL`, agrupado por `(contenthash, filename)` con `MAX(id)`, ordenado por `timemodified DESC`; excluye drafts ajenos |
| `coursefiles` | Archivos del curso | INTERNAL \| REFERENCE | cap por curso | listado vía `file_browser` + `get_link` |
| `areafiles` | Archivos de un área (editor de texto) | EXTERNAL | solo en editor | `get_listing` L53; no copia, enlaza |
| `contentbank` | Banco de contenidos | INTERNAL \| REFERENCE | por contexto | `search` L164; ver [[moodle-file-api-repositorios-contentbank-h5p]] |
| `url` | URL de **imagen**/HTML/CSS | INTERNAL \| EXTERNAL | ninguna | `parse_file` (L106-): `HEAD`, si `text/html` descarga y extrae `<img>`, `<style>`, `<link rel=css>`; límites `MAX_RECURSION_TIME`, `MAX_CSS_IMPORTS`; usa `curl` con proxy y **`CURLOPT_MAXREDIRS=3`**; debe respetar `curlsecurityblockedhosts` |
| `wikimedia` | Wikimedia Commons | INTERNAL \| EXTERNAL | ninguna | API `https://commons.wikimedia.org/w/api.php`; miniaturas `upload.wikimedia.org/.../thumb/` (`wikimedia.php:49,132-144`) |
| `youtube` | Vídeos (búsqueda) | **EXTERNAL** | **API key** (`apikey`) en ajustes de tipo | YouTube Data API v3: `maxResults`, `type=video` (L203-206); fuente `https://www.youtube.com/watch?v=<id>#<titulo>` (L216) |
| `flickr` | Fotos del usuario | INTERNAL \| EXTERNAL | **OAuth 1.0a** (`api_key`, `secret` por tipo; token por usuario) | `callback()` L397; `supported_filetypes=web_image` |
| `flickr_public` | Fotos públicas | INTERNAL \| EXTERNAL | `api_key`; instancia con `email_address`, `usewatermarks` | `global_search` L144 |
| `merlot` | Catálogo MERLOT (OER) | EXTERNAL | `licensekey` | `https://www.merlot.org/merlot/materials.rest?keywords=...&licenseKey=...` (L100) |
| `equella` | Repositorio institucional EQUELLA/openEQUELLA | INTERNAL \| REFERENCE | instancia: `equella_url`, `equella_select_restriction`, `equella_options`... (L333) | `sync_reference` (L208), `send_file` (L261) |
| `webdav` | Servidor WebDAV | INTERNAL \| EXTERNAL | instancia: `webdav_type` (0 http / 1 https `ssl://`), `webdav_server`, `webdav_port`, `webdav_path`, `webdav_user`, `webdav_password`, `webdav_auth` (`none`/`basic`/`digest`) | cliente `lib/webdavlib.php` (`webdav_client`), `get_listing` L100-170 |
| `s3` | Bucket Amazon S3 (o compatible) | INTERNAL | `access_key`, `secret_key`, `endpoint` (por defecto `s3.amazonaws.com`) | `new S3(access, secret, false, endpoint)` (L63); lista bucket/prefijo |
| `filesystem` | Directorio del **servidor** bajo `$CFG->dataroot/repository/` | INTERNAL \| REFERENCE | instancia: `fs_path`, `relativefiles` | `sync_reference` cada 60 s (L560); tarea `cron_task` (minuto `*`); `supports_relative_file` (HTML con recursos relativos) |
| `dropbox` | Dropbox personal | INTERNAL \| REFERENCE \| EXTERNAL | **OAuth2** (`dropbox_issuerid` + `dropbox_cachelimit`) | cliente `repository_dropbox\dropbox extends core\oauth2\client` con endpoints `get_api_endpoint/content`; paginación `has_additional_results`; `cron()` cada minuto cachea/sincroniza archivos pequeños; `sync_reference` 1 vez/día (L612) |
| `googledocs` | Google Drive/Docs | INTERNAL \| CONTROLLED_LINK | **OAuth2 `google`** (issuer + cuenta de sistema opcional); ajustes `defaultreturntype`, `supportedreturntypes` | Drive v3 (`https://www.googleapis.com/drive/v3`), exportación de Docs a RTF/ODT/DOCX/PDF por `exportformat` (L418-465); escopes del sistema vía `repository_googledocs_oauth2_system_scopes` |
| `onedrive` | Microsoft OneDrive/SharePoint | INTERNAL \| CONTROLLED_LINK | **OAuth2 `microsoft`** + cuenta de sistema; tabla `repository_onedrive_access` | Graph API; `remove_temp_access_task` (programada con `minute=R, hour=R`, es decir una vez al día a hora aleatoria) revoca permisos temporales |
| `nextcloud` | Nextcloud/ownCloud | INTERNAL \| REFERENCE \| CONTROLLED_LINK | **OAuth2 `nextcloud`** (issuer con endpoints `webdav` y `ocs`); `controlledlinkfoldername` | `SCOPES='files ocs'` (L57); cliente `webdav_client` + `ocs_client` (API *Open Collaboration Services*); `access_controlled_link_manager` crea shares a usuarios; `sync_reference` (L946) |

> [!warning] Riesgo de seguridad: SSRF
> `repository_url`, `youtube`, `wikimedia`, `merlot` y los clientes OAuth hacen peticiones salientes con URLs controladas por el usuario. Moodle las canaliza por `core\files\curl_security_helper` (listas `curlsecurityblockedhosts`/`curlsecurityallowedport`). En la nueva plataforma: bloquear IPs privadas/metadata (`169.254.169.254`), limitar redirecciones, esquema `https`, tamaño máximo y timeouts.

## 4. OAuth2 en el núcleo (`lib/classes/oauth2/`)

```text
issuer (tabla)  1---N endpoint  1---1 system_account  1---N user_field_mapping
client extends \oauth2_client (lib/oauthlib.php)
   auth_url()/token_url()  -> desde endpoint 'authorization_endpoint'/'token_endpoint'
   get_login_scopes(), get_additional_login_parameters()
   upgrade_token($code)    -> intercambia el code por access_token (+refresh si offline)
   is_logged_in()          -> token de sesión vigente o intercambio con oauth2_refresh_token si can_autorefresh()
   get_userinfo() / map_userinfo_to_fields()  (claims -> campos de usuario, con rutas anidadas tipo "address.region")
   system client           -> token persistido en oauth2_access_token; refresh_system_tokens_task cada hora; si falla, notifica a admins
```

Servicios predefinidos (`lib/classes/oauth2/service/`): `google`, `microsoft`, `facebook`, `linkedin`, `nextcloud`, `clever`, `moodlenet`, `imsobv2p1` (Open Badges), `custom` (OIDC genérico). `api::create_standard_issuer($type)` (`api.php:83-118`) pre-carga endpoints y escopes. El repositorio recibe el *issuer* elegido en su configuración (`issuerid`) y solicita escopes con `get_system_scopes_for_issuer` (cada plugin aporta los suyos con `oauth2_system_scopes()`).

Redirect URI único del proveedor: `admin/oauth2callback.php`. El parámetro OAuth `state` **es la URL local de retorno** (`returnurl->out_as_local_url`, `lib/oauthlib.php:531`), que lleva `sesskey`; el callback lo exige como `PARAM_LOCALURL` y verifica `confirm_sesskey` (`admin/oauth2callback.php:35-68`) antes de redirigir, por ejemplo a `repository/repository_callback.php?repo_id=..` que carga el plugin por `repo_id` y llama `$repo->callback()` (L20-70). Es un `state` sin nonce aleatorio: en la nueva plataforma usar `state` aleatorio guardado en sesión + PKCE.

## 5. Portfolio (`lib/portfoliolib.php`, `lib/portfolio/*`, `portfolio/*`)

**Tablas**: `portfolio_instance(plugin, name, visible)`, `portfolio_instance_config(instance, name, value)`, `portfolio_instance_user(instance, userid, name, value)`, `portfolio_log(userid, time, portfolio, caller_class, caller_file, caller_component, caller_sha1, tempdataid, returnurl, continueurl)` (anti-duplicado), `portfolio_tempdata(data, expirytime, userid, instance, queued)` (el exportador serializado; su `id` es el `itemid` de los ficheros temporales).

Patrón de **tres actores**:

| Rol | Clase | Quién la implementa | Responsabilidad |
|---|---|---|---|
| Origen | `portfolio_caller_base` / `portfolio_module_caller_base` (`lib/portfolio/caller.php:39,498`) | los módulos: `mod_assign` (`assign_portfolio_caller`), `mod_forum` (`forum_portfolio_caller`), `mod_glossary` (completo y por entrada), `mod_data`, `mod_workshop` | `load_data()`, `prepare_package()`, `get_sha1()`, `expected_time()`, `check_permissions()`, `supported_formats()`, `get_return_url()` |
| Destino | `portfolio_plugin_base` (`lib/portfolio/plugin.php:44`) `push` o `pull` | `portfolio_download`, `portfolio_flickr`, `portfolio_googledocs` | `prepare_package()`, `send_package()`, `expected_time()`, `get_interactive_continue_url()`, `steal_control($stage)` (OAuth) |
| Orquestador | `portfolio_exporter` (`lib/portfolio/exporter.php:45`) | núcleo | Etapas, estado en `portfolio_tempdata`, log |

**Etapas** (`lib/portfolio/constants.php`; `process_stage`, `exporter.php:194-253`): `1 CONFIG` -> `2 CONFIRM` -> `3 QUEUEORWAIT` -> `4 PACKAGE` -> `5 SEND` -> `6 CLEANUP` -> `7 FINISHED`. Cada etapa guarda el exportador (`save()`), permite al plugin "robar el control" (`steal_control`, para redirecciones OAuth) y, si el tiempo esperado es alto (`PORTFOLIO_TIME_LOW|MODERATE|HIGH|FORCEQUEUE`), **encola** (`queued=1`) y la tarea `core\task\portfolio_cron_task` empaqueta/envía en segundo plano y limpia `portfolio_tempdata` caducadas.

**Formatos** (`PORTFOLIO_FORMAT_*`): `file`, `image`, `video`, `text`, `pdf`, `document`, `spreadsheet`, `presentation`, `plainhtml`, `richhtml`, `rich`, `mbkp` (backup), `leap2a` (e-portfolio con manifiesto Atom/XML). El botón (`portfolio_add_button`, `lib/portfoliolib.php:77`) declara qué formatos ofrece el origen; solo se muestran destinos que aceptan intersección de formatos.

Estado real: `download` zip, `flickr` (imágenes) y `googledocs` (OAuth2 vía `portfolio_googledocs`). Adopción casi nula; **no replicar**: una acción "Exportar" -> `.zip` es suficiente.

## 6. Plagiarism API (`plagiarism/lib.php`, `lib/plagiarismlib.php`)

Es una **interfaz sin plugin**: `abstract class plagiarism_plugin { get_links($linkarray); print_disclosure($cmid); }` (`plagiarism/lib.php:44-60`). Un proveedor (Turnitin, Copyleaks, Ouriginal...) implementa `plagiarism_plugin_<nombre>` y:

| Gancho | Qué ocurre |
|---|---|
| `plagiarism_get_links($linkarray)` (`lib/plagiarismlib.php:37-58`) | Los módulos lo llaman al mostrar una entrega/mensaje con `['userid','file','cmid','course','assignment'|'forum'|'discussion'|'content']`; concatena el HTML de **todos** los plugins; solo si `$CFG->enableplagiarism`. Usado en `mod_assign` (renderer L1397), `mod_forum` (`lib.php:2627`, `exporters/post.php`), `mod_workshop`, informes de intentos de `mod_quiz` |
| `plagiarism_print_disclosure($cmid)` | Aviso legal en formularios de entrega (assign, forum `post.php:1154`, workshop `submission.php:212`) |
| Eventos | Los plugins observan `\core\event\assessable_uploaded` / `assessable_submitted` para enviar el contenido al servicio externo y guardan sus propios resultados en tablas propias |
| `plagiarism_cron_task` (`lib/classes/task/plagiarism_cron_task.php:29`) | Llama `cron()` de cada plugin |
| Privacidad | `plagiarism/classes/privacy/{plagiarism_provider,plagiarism_user_provider,provider}.php` (subsistema de exportación/borrado) |

## Lecciones para la nueva plataforma

- **Un único servicio de "archivos externos" con plugins**: interfaz `ExternalFileSource { listing(path,page); search(q); fetch(ref); capabilities(); }` y registro de *instancias* con `scope ∈ {site, course, user}`. Tablas mínimas: `file_source_type`, `file_source_instance(scope, owner_id, config jsonb encriptado)`, `external_file_reference(source_instance_id, reference, last_sync)`.
- **MVP**: `upload` (subida directa a almacenamiento S3/MinIO con URLs prefirmadas desde el navegador), `recent`/`user` (archivos privados), `local/coursefiles` (reutilizar archivos del curso). **v2**: `url` (con SSRF-guard), `youtube`/`vimeo` como **embeds** (EXTERNAL) y Google Drive/OneDrive vía OAuth2. **v3**: Nextcloud/WebDAV/S3 externo/Dropbox. **No migrar**: `merlot`, `equella`, `flickr*`, `wikimedia` (valorar solo Wikimedia/Unsplash como sugerencia de imágenes), `filesystem`.
- **Modelo de 4 retornos** (copia, enlace, referencia con sync, enlace con control de acceso) es útil como enumeración `ReturnType { COPY, LINK, REFERENCE, CONTROLLED_LINK }`; en MVP basta `COPY` y `LINK`.
- **No hay *filepicker* monolítico**: en Next.js construir un componente `<FilePicker sources=[...] accept=... maxBytes=...>` que consume `GET /file-sources/{id}/list?path=`, `POST /files/import`; evitar enviar `source` crudo: Moodle firma `sha1(source + secret + sesskey)` (L158) -> usar **HMAC con TTL** o IDs opacos.
- **Antivirus y cuotas antes de aceptar**: escaneo (ClamAV vía `clamd`) en el pipeline de subida, cuota por usuario/área, máximo de borradores y *token bucket* de creación de áreas borrador (50/0.2 por defecto).
- **OAuth2**: tablas `oauth_issuer`, `oauth_endpoint`, `oauth_system_account`, `oauth_user_token(user_id, issuer_id, refresh_token cifrado, scope_hash)`; token de acceso de usuario **solo en sesión/caché**, refresh tokens cifrados (KMS); cuenta de **servicio** para "enlace controlado" y job horario que renueva y avisa a admins. Spring Security `OAuth2AuthorizedClientService` cubre el 80%.
- **Claims -> usuario**: replicar `oauth2_user_field_mapping` (mapeo configurable de claims OIDC a campos) para SSO.
- **Sincronización de referencias**: Moodle sincroniza *perezosamente* al servir (`sync_reference` con TTL: 60 s filesystem, 1 día dropbox/url) y por cron para pequeños; usar `ETag/If-None-Match` o `lastModified` y TTL configurable.
- **Portfolio**: omitir. Ofrecer "Descargar mis entregas (ZIP)" y, si hay demanda, "exportar a Drive" como acción asíncrona reutilizando el mismo servicio OAuth2.
- **Plagio**: definir desde el inicio **puntos de extensión** en vez de plugin: evento `SubmissionSubmitted(userId, courseId, assignmentId, fileIds|text)` y endpoint de **webhook de resultados** `POST /integrations/plagiarism/{provider}/report` que guarda `similarity_score` y `report_url` por entrega (`plagiarism_result`). El componente UI "enlaces" (`get_links`) = slot de badge en la vista de entrega. Disclosure como texto configurable por actividad.

## Rutas clave en el código

- `repository/lib.php` (`repository_type` L57, `repository` L497, `check_capability` L753, `get_instances` L1018, `get_listing` L2179, `sync_reference` L2718, `get_secret_key` L2845), `repository/repository_ajax.php` (acciones L98-346), `repository/repository_callback.php`, `repository/filepicker.js`, `repository/draftfiles_ajax.php`, `repository/draftfiles_manager.php`.
- `repository/{upload,local,user,recent,coursefiles,areafiles,contentbank,url,wikimedia,youtube,flickr,flickr_public,merlot,equella,webdav,s3,filesystem,dropbox,googledocs,onedrive,nextcloud}/lib.php`; `repository/dropbox/classes/dropbox.php`; `repository/nextcloud/classes/{ocs_client,access_controlled_link_manager,issuer_management}.php`; `repository/onedrive/db/install.xml`; `repository/*/db/tasks.php`; `repository/*/db/access.php` (capacidad `repository/<tipo>:view`).
- `lib/classes/oauth2/{client,api,issuer,endpoint,system_account,access_token,user_field_mapping,refresh_system_tokens_task}.php`, `lib/classes/oauth2/service/*.php`, `lib/db/tasks.php:351`.
- `lib/db/install.xml` (`files` + `files_reference` + `repository*` + `oauth2_*` + `portfolio_*`), `lib/filelib.php` (L46-51 bucket, L611 `file_is_draft_area_limit_reached`), `lib/webdavlib.php`.
- `lib/portfoliolib.php`, `lib/portfolio/{caller,plugin,exporter,constants,formats}.php`, `lib/classes/task/portfolio_cron_task.php`, `portfolio/{download,flickr,googledocs}/lib.php`.
- `plagiarism/lib.php`, `lib/plagiarismlib.php`, `lib/classes/task/plagiarism_cron_task.php`, `lib/classes/event/assessable_{uploaded,submitted}.php`, `admin/settings/subsystems.php:40` (`enableplagiarism`).
