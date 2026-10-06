---
tipo: conocimiento
estado: vigente
fecha: 2026-10-06
tags: [moodle, moodle5, recursos, contenido, book, page, resource, folder, url, label, imscp, subsection, qbank]
---

# Recursos y contenido estático (page, book, resource, folder, url, label, imscp, subsection, qbank)

Parte de [[moodle-00-mapa]]. Contrato común en [[moodle-actividades-contrato-core]]. Contenido interactivo/externo (SCORM, H5P, LTI, BBB) en [[moodle-mod-contenido-interactivo-externo]]. Colaborativas en [[moodle-mod-colaboracion-aprendizaje]] y [[moodle-mod-forum]]. Prioridades finales: [[moodle-priorizacion-actividades]].

> [!info] Idea central
> Los módulos de tipo **recurso** (`FEATURE_MOD_ARCHETYPE = MOD_ARCHETYPE_RESOURCE`: book, folder, imscp, label, page, resource, url y subsection) son los más simples: una tabla casi vacía + el **área de ficheros** (`files`) + finalización "por vista". Su valor está en la integración con el contenedor de curso (secciones, visibilidad, restricciones `availability`, finalización), no en sus tablas.

## 1. Tabla resumen (leída de `db/install.xml` y `lib.php` de cada módulo)

| Módulo | Tablas | Campos propios relevantes | `MOD_PURPOSE` | Finalización | Eventos | Caps propias |
|---|---|---|---|---|---|---|
| `page` | `page` | `content`, `contentformat`, `display`, `displayoptions`, `revision`, `legacyfiles` | CONTENT | vista | 2 | `view`, `addinstance`, `portfolioexport` |
| `book` | `book`, `book_chapters` | `numbering`, `navstyle`, `customtitles`, `revision`; capítulos: `pagenum`, `subchapter`, `title`, `content`, `hidden`, `importsrc` | CONTENT | vista | 6 | `read`, `edit`, `viewhiddenchapters`, `addinstance` |
| `resource` | `resource` (+`resource_old` legado) | `display`, `displayoptions`, `filterfiles`, `revision` | CONTENT | vista (+ `custom_completion` vacía) | 2 | `view`, `addinstance`, `portfolioexport` |
| `folder` | `folder` | `display`, `showexpanded`, `showdownloadfolder`, `forcedownload`, `revision` | CONTENT | vista | 4 | `view`, `managefiles`, `portfolioexport`, `addinstance` |
| `url` | `url` | `externalurl`, `display`, `displayoptions`, `parameters` | CONTENT | vista | 2 | `view`, `addinstance`, `portfolioexport` |
| `label` | `label` | solo `intro` (el contenido ES la descripción) | CONTENT | no (`COMPLETION_TRACKS_VIEWS` false), manual | 0 | `view`, `addinstance` |
| `imscp` | `imscp` | `structure` (manifiesto serializado), `keepold`, `revision` | INTERACTIVECONTENT | vista | 2 | `view`, `portfolioexport`, `addinstance` |
| `subsection` | `subsection` | `name` solamente | CONTENT | no (`FEATURE_COMPLETION` false) | 2 | `addinstance` (1) |
| `qbank` | `qbank` | `type` (standard, system...), `intro` | CONTENT | n/a | 1 | `view`, `addinstance` |

## 2. Page (`mod/page`)

**Propósito:** una página web simple (texto + imágenes + vídeo embebido) editada con el editor WYSIWYG. Es el "documento" por defecto del docente.
Una fila: `content` (HTML) + `contentformat`; ficheros embebidos en el área `content` (`component='mod_page'`). `display` (`RESOURCELIB_DISPLAY_*`: AUTO 0, EMBED 1, FRAME 2, NEW 3, DOWNLOAD 4, OPEN 5, POPUP 6) y `displayoptions` (serializado: `printheading`, `printintro`, `printlastmodified`, `popupwidth/height`). `revision` se incrementa en cada guardado y se usa para invalidar caches de ficheros (cache-busting en URLs `pluginfile.php`).
**Prioridad:** **MVP**.

## 3. Book (`mod/book`)

**Propósito:** contenido largo y navegable por capítulos/subcapítulos (apuntes, manuales).
`book_chapters`: orden por `pagenum` (entero secuencial, se reordena en `move.php`); `subchapter` = 0/1 (solo **dos niveles**); `hidden`; `importsrc` (origen en importación HTML). `book.numbering` (`BOOK_NUM_NONE/NUMBERS/BULLETS/INDENTED`), `navstyle` (índice/imágenes/texto). Herramientas con subplugins `booktool`: `exportimscp`, `importhtml`, `print` (`mod/book/tool/`). Capability `viewhiddenchapters`.
**Prioridad:** **MVP** (junto a page; o fusionar ambos como "Contenido" con páginas ordenadas).

## 4. Resource (`mod/resource`, "Archivo")

**Propósito:** exponer un fichero (PDF, docx, vídeo...) con control de visualización. El fichero real está en `files` (`component='mod_resource'`, `filearea='content'`, `itemid=0`); la tabla solo guarda ajustes. `resource_old` es legado de migración 1.x. `display` por defecto AUTO (embed si es multimedia, descarga si no), `filterfiles`. `resource_cm_info_view`/`resource_get_coursemodule_info` añaden icono, tamaño y tipo ("PDF 3,4 MB") en la página del curso sin consultar la actividad. `resource_dndupload_register` permite arrastrar-soltar archivos a una sección.
**Prioridad:** **MVP** (es el recurso más usado).

## 5. Folder (`mod/folder`)

Carpeta de ficheros con subdirectorios navegables; `showexpanded`, `showdownloadfolder` (descarga ZIP), `forcedownload`, `display` (página o en línea en el curso: `folder_cm_info_dynamic`/`folder_cm_info_view` renderizan el contenido dentro del tema del curso). `folder_reset_userdata`, capability `managefiles`. **Prioridad:** **MVP** (puede ser un recurso "multi-archivo").

## 6. URL (`mod/url`)

Enlace externo. `externalurl`, `display`, y `parameters` (variables de plantilla sustituibles: `userid`, `courseid`, `fullname`... al construir la URL: `url_get_variable_options` en `locallib.php`). **Prioridad:** **MVP** (trivial). Ojo SSRF/validación de esquema (solo http/https; Moodle limpia con `clean_param(PARAM_URL)`).

## 7. Label (`mod/label`, "Área de texto y medios")

No es navegable: su `intro` se pinta directamente en la página del curso (`FEATURE_NO_VIEW_LINK = true`, `label_cm_info_view`). Sin vista -> `COMPLETION_TRACKS_VIEWS` false. Útil para separadores, instrucciones y cabeceras. **Prioridad:** **MVP** como "bloque de texto" de sección (no necesita ser una actividad con ciclo completo).

## 8. IMS Content Package (`mod/imscp`)

Paquete IMS CP (zip con `imsmanifest.xml`) navegable con árbol lateral. `imscp.structure` guarda el manifiesto parseado (`imscp_parse_structure`, `locallib.php`) y los ficheros están en el área `content`. Es la versión "ligera" de SCORM: **sin tracking ni nota**, sin sequencing; muy rara hoy. **Prioridad:** **omitir** (SCORM/H5P/ZIP-HTML lo cubren; justificación: sin estándar de seguimiento, bajo uso).

## 9. Subsection (nuevo en 4.5/5.0) (`mod/subsection`)

Permite **anidar una sección completa dentro de otra** mediante una actividad. Mecanismo real (leer `mod/subsection/classes/manager.php`, `classes/courseformat/sectiondelegate.php`, `course/format/classes/sectiondelegate.php`):
- Tabla `subsection` solo con `id, course, name, timemodified`.
- La **sección delegada** es una fila en `course_sections` cuyos campos `component='mod_subsection'` e `itemid=<subsection.id>` (columnas existentes en `lib/db/install.xml`: `component`, `itemid`) la vinculan a la actividad. Esa sección no se muestra como sección normal del curso: aparece como tarjeta dentro de la sección padre y comparte `visible`/`availability` con el `course_modules` de la actividad (propagación: `course/format/classes/local/cmactions.php::update_delegated`).
- `manager::get_delegated_section_info()` **auto-repara**: si tras una restauración la sección delegada no existe, la crea con `formatactions::section(...)->create_delegated('mod_subsection', $instanceid, ...)`.
- `permission::can_add_subsection()` limita el anidamiento (no subsecciones dentro de subsecciones).
- Soportes: `FEATURE_QUICKCREATE`, `MOD_ARCHETYPE_RESOURCE`, sin intro, sin grupos, sin completion ni nota; `FEATURE_CAN_UNINSTALL` false. Único módulo del core con `mobileapp/` + `db/mobile.php`.
**Lección:** es el **patrón "actividad que contiene actividades"**: el curso es un árbol (curso -> sección -> [actividad | subsección -> actividades]). En un modelo nuevo es más natural un árbol (`parent_id`) de `course_node` con tipo `SECTION|ACTIVITY` que los pares `component/itemid`. **Prioridad:** **MVP si el modelo de curso es de árbol** (secciones anidadas 2 niveles); si no, v2.

## 10. Question bank (`mod/qbank`)

Novedad de 5.0: **los bancos de preguntas pasan a ser módulos de curso**. Antes las categorías de preguntas colgaban del contexto del curso o del quiz; ahora cada banco es una instancia `qbank` (con `type` `standard`/`system`...; `question_bank_helper::TYPE_SYSTEM` en `mod/qbank/classes/task/transfer_question_categories.php`, que migra las categorías antiguas con `create_default_open_instance`). Características: `FEATURE_PUBLISHES_QUESTIONS` y `FEATURE_USES_QUESTIONS` true; **`FEATURE_CAN_DISPLAY` false** (no se muestra en la página del curso: `mod/qbank/view.php` redirige a `question_edit_url($context)`); sin completion, grupos, comentarios, nota. Capabilities: `view`, `addinstance`. Permite compartir bancos entre quizzes y cursos mediante contexto de módulo + capability `moodle/question:*` (otro equipo documenta `question`).
**Prioridad:** depende del equipo de evaluación; se menciona porque **impone un patrón**: un recurso "contenedor" no visible para estudiantes que gobierna permisos. **v2** (junto con quiz).

## 11. Qué comparten (`lib.php` de cada recurso)

Todos implementan el mismo conjunto de callbacks (ver [[moodle-actividades-contrato-core]]): `xxx_supports`, `xxx_add_instance`, `xxx_update_instance`, `xxx_delete_instance`, `xxx_get_coursemodule_info` (rellena `cm_info` con nombre/icono/extra de forma cacheada), `xxx_cm_info_view`/`xxx_cm_info_dynamic`, `xxx_get_file_areas`/`xxx_pluginfile` (servir ficheros con control de acceso), `xxx_reset_userdata`, `xxx_get_view_actions`/`xxx_get_post_actions` (clasificación de eventos para logs), `xxx_dndupload_register/handle` (drag and drop), `mod_xxx_core_calendar_provide_event_action` (implementado en `book`, `folder`, `imscp`, `label`, `page`, `resource`, `url`).

`pluginfile.php` (raíz) delega en `xxx_pluginfile()` del módulo, que comprueba `require_login` + capability `view` + visibilidad del `cm`. Es el patrón de **descarga autorizada de adjuntos**.

## Lecciones para la nueva plataforma

- Unificar `page`, `book`, `label` y `subsection` en un único tipo **"Contenido"** (documento Markdown/HTML con páginas ordenadas) para el MVP y dejar `resource`, `folder`, `url` como subtipos de "Recurso" (`kind: FILE | LINK | FOLDER`): menos tablas, misma experiencia.
- Guardar ficheros en un `FileStorage` abstracto (MinIO/S3) con tabla `file_asset(component, area, item_id, path, checksum, size, mime)` análoga a `files` y servirlos por un endpoint autorizado que replique la verificación de `pluginfile.php`.
- Replicar el campo `revision` (entero incrementado al editar) para cache-busting de CDN/URLs de descarga.
- Mapear `display`/`displayoptions` a un campo `jsonb display_options` validado con JSON Schema por tipo, en lugar de columnas serializadas de PHP.
- Reproducir los **delegados de sección** como árbol: `course_node(id, parent_id, kind, position, visibility, availability jsonb)`; así `subsection` no necesita fila espejo en dos tablas ni el código de auto-reparación.
- Aplicar finalización "por vista" mediante un evento de dominio `ActivityViewed` consumido por el `CompletionService`; no cuesta nada y cubre 8 tipos de actividad.
- Validar `url.externalurl` en el servidor (esquema http/https, bloqueo de IPs internas si se hace unfurling) y sanear HTML de `page`/`book`/`label` con una lista blanca.
- `qbank` como módulo oculto enseña que un **contenedor de permisos** puede ser una actividad; en la nueva plataforma basta una entidad `QuestionBank` con ACL por curso/espacio sin forzarla a ser "actividad".

## Rutas clave en el código

- `mod/{page,book,resource,folder,url,label,imscp,subsection,qbank}/db/install.xml`, `db/access.php`, `lib.php`, `locallib.php`
- `mod/book/tool/{exportimscp,importhtml,print}/` (subplugins `booktool`)
- `mod/imscp/locallib.php` (`imscp_parse_manifestfile`, `imscp_parse_structure`)
- `mod/subsection/classes/{manager.php,permission.php,courseformat/sectiondelegate.php}`, `course/format/classes/{sectiondelegate.php,sectiondelegatemodule.php,local/cmactions.php}`, `lib/db/install.xml` (`course_sections.component/itemid`)
- `mod/qbank/{lib.php,view.php,classes/task/transfer_question_categories.php}`
- `lib/resourcelib.php` (`RESOURCELIB_DISPLAY_*`)
- `pluginfile.php` (servicio de ficheros)
