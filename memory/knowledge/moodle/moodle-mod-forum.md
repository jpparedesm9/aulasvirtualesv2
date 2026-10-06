---
tipo: conocimiento
estado: vigente
fecha: 2026-10-06
tags: [moodle, moodle5, forum, colaboracion, actividades]
---

# mod_forum: el foro de Moodle 5.0

Parte de [[moodle-00-mapa]]. Contrato común de actividades en [[moodle-actividades-contrato-core]]; arquitectura plugin propuesta en [[moodle-actividad-como-plugin]]; prioridad en [[moodle-priorizacion-actividades]]. Otras actividades colaborativas: [[moodle-mod-colaboracion-aprendizaje]].

> [!info] Alcance
> Código leído en `mod/forum/` (Moodle 5.0.11, `version.php` raíz `2025041411`). Es la actividad con más superficie funcional (10 tablas, 36 capabilities, 24 eventos, 3 tareas cron, 1 subplugin `forumreport_summary`). Un foro "bien hecho" es probablemente el módulo más difícil de replicar con fidelidad.

## 1. Propósito pedagógico

Comunicación asíncrona estructurada: anuncios del docente, debate guiado, preguntas y respuestas, portafolio/blog por estudiante, y evaluación de participación (calificación del foro + ratings por post). Es la columna vertebral de la interacción docente-estudiante.

## 2. Tipos de foro (`forum.type`)

Definidos en `forum_get_forum_types()` y `forum_get_forum_types_all()` (`mod/forum/lib.php` ~L5330):

| `type` | Comportamiento | Notas técnicas |
|---|---|---|
| `general` | Foro abierto: cualquiera con `mod/forum:startdiscussion` abre temas | Tipo por defecto |
| `eachuser` | Cada usuario puede abrir exactamente **un** debate | Restricción en `forum_user_can_post_discussion()` (L3531) |
| `single` | Un único debate "simple"; sin lista de temas | El primer post se crea con la actividad; `forum_discussions` tiene 1 fila |
| `qanda` | Pregunta-respuesta: el estudiante debe postear antes de ver las respuestas de otros | Capability `mod/forum:viewqandawithoutposting`, `mod/forum:addquestion` |
| `blog` | Estilo blog: lista de posts expandidos, cualquiera responde | Layout distinto |
| `news` | "Avisos": solo uno por curso, creado automáticamente; los alumnos no postean | `forum_observer::course_created` lo crea (`db/events.php`); capabilities `addnews`/`replynews` |
| `social` | Foro "social" (solo en `_all`, creado por formato de curso social) | Raro en la práctica |

> [!tip] Idea
> Los "tipos" son en realidad **políticas de participación** sobre el mismo modelo hilo/post. En la nueva plataforma conviene modelarlos como un `ForumPolicy` (strategy) en lugar de ramificar con `if (type == ...)`.

## 3. Modelo de datos (`mod/forum/db/install.xml`)

| Tabla | Campos clave | Rol |
|---|---|---|
| `forum` | `course`, `type`, `name`, `intro`, `duedate`, `cutoffdate`, `assessed`, `assesstimestart/finish`, `scale`, `grade_forum`, `grade_forum_notify`, `maxbytes`, `maxattachments`, `forcesubscribe`, `trackingtype`, `rsstype`, `rssarticles`, `warnafter`, `blockafter`, `blockperiod`, `completiondiscussions`, `completionreplies`, `completionposts`, `displaywordcount`, `lockdiscussionafter` | Configuración de la instancia |
| `forum_discussions` | `forum`, `course`, `name`, `firstpost`, `userid`, `groupid`, `assessed`, `timemodified`, `usermodified`, `timestart`, `timeend`, `pinned`, `timelocked` | Hilo/tema. `groupid` = -1 todos los participantes; `timestart/timeend` = publicación programada; `pinned` y `timelocked` |
| `forum_posts` | `discussion`, `parent`, `userid`, `created`, `modified`, `mailed`, `subject`, `message`, `messageformat`, `messagetrust`, `attachment`, `totalscore`, `mailnow`, `deleted`, `privatereplyto`, `wordcount`, `charcount` | Árbol adjacente (`parent`; 0 = post raíz). `deleted` = borrado lógico; `privatereplyto` = respuesta privada |
| `forum_subscriptions` | `userid`, `forum` | Suscripción a nivel foro |
| `forum_discussion_subs` | `forum`, `userid`, `discussion`, `preference` | Suscripción/exclusión por debate (preference = timestamp de la preferencia) |
| `forum_digests` | `userid`, `forum`, `maildigest` | Preferencia de resumen por foro (-1 usa la del usuario) |
| `forum_read` | `userid`, `forumid`, `discussionid`, `postid`, `firstread`, `lastread` | Seguimiento de lectura **por post** |
| `forum_track_prefs` | `userid`, `forumid` | Foros que el usuario NO quiere rastrear |
| `forum_queue` | `userid`, `discussionid`, `postid`, `timemodified` | Cola de posts pendientes de resumen/envío diferido |
| `forum_grades` | `forum`, `itemnumber`, `userid`, `grade` | Calificación del foro por usuario (avanzado: grading de participación) |

Tablas **transversales** usadas por foro (no están en su install.xml): `rating` (`contextid, component, ratingarea, itemid, scaleid, rating, userid`), `comments`, `tag`/`tag_instance`, `files` (adjuntos y embebidos con `component='mod_forum'`, áreas `post`, `attachment`, `intro`), `event` (duedate), `grade_items`.

```sql
-- Árbol de un debate
SELECT * FROM forum_posts WHERE discussion = :d ORDER BY created;  -- parent construye el árbol en memoria
```

> [!warning] Pérdida de contexto
> `forum_discussions` duplica `forum` y `course`, y `forum_discussions.firstpost` apunta al post raíz y `forum_posts.discussion` apunta de vuelta (referencia circular): al crear un debate se inserta el post con `discussion=0` y luego se actualiza. En PostgreSQL usar FK diferible o crear ambos en una transacción con el orden adecuado.

## 4. Características clave

### 4.1 Suscripciones (`classes/subscriptions.php`)
Modo del foro (`forum.forcesubscribe`), constantes en `lib.php` L39-42:

| Constante | Valor | Significado |
|---|---|---|
| `FORUM_CHOOSESUBSCRIBE` | 0 | Opcional (el usuario elige) |
| `FORUM_FORCESUBSCRIBE` | 1 | Obligatoria (no puede darse de baja) |
| `FORUM_INITIALSUBSCRIBE` | 2 | Auto-suscripción inicial, pero puede cancelar |
| `FORUM_DISALLOWSUBSCRIBE` | 3 | Suscripción deshabilitada |

API: `is_subscribed()`, `subscribe_user()`, `unsubscribe_user()`, `fetch_subscribed_users()` (resuelve usuarios matriculados + grupos + capability), `subscribe_user_to_discussion()`. Usa caches de petición (`fetch_subscription_cache`, `fill_subscription_cache_for_course`) para evitar N+1. Los observers de `db/events.php` re-sincronizan al cambiar matrículas (`user_enrolment_deleted`), roles (`role_assigned`) y al crear un módulo (`course_module_created` aplica `INITIALSUBSCRIBE`).

### 4.2 Seguimiento de lectura (read tracking)
`FORUM_TRACKING_OFF=0`, `OPTIONAL=1`, `FORCED=2` (`lib.php` L47-58). Funciones `forum_tp_*` (L4134-4784): `forum_tp_mark_post_read`, `forum_tp_count_forum_unread_posts`, `forum_tp_get_course_unread_posts`, `forum_tp_can_track_forums`, `forum_tp_is_tracked`, `forum_tp_start_tracking/stop_tracking`, `forum_tp_clean_read_records` (tarea). Un post se considera "no leído" si es más nuevo que `forum_oldpostdays` (settings) y no existe fila en `forum_read`. Tracking forzado requiere `forum_allowforcedreadtracking` (admin). Coste: una fila por (usuario, post leído) -> tabla de crecimiento rápido.

### 4.3 Notificaciones y digest
Tareas (`db/tasks.php`): `mod_forum\task\cron_task` (cada minuto) que encola `send_user_notifications` (adhoc, por lotes de usuarios) y `send_user_digests`. `forum_posts.mailed` (`FORUM_MAILED_PENDING/SUCCESS/ERROR`) y `mailnow` (capability `mod/forum:canmailnow` salta el retardo de edición `maxeditingtime`). Proveedores de mensajes en `db/messages.php`: `posts` y `digests` (popup + email + airnotifier). `maildigest` en `forum_digests` y preferencia de usuario: 0 sin resumen, 1 completo, 2 asuntos. Soporte de respuesta por correo en `db/messageinbound_handlers.php`. `forum_get_email_message_id()` (L390) genera Message-ID estable para hilado en clientes de correo.

### 4.4 Ratings y calificación
`FEATURE_RATE` true: usa la API común `rating/` (tabla `rating`) con capabilities `mod/forum:rate`, `viewrating`, `viewanyrating`, `viewallratings`. Agregación (promedio, cuenta, máx, mín, suma) en `forum.assessed`; los ratings alimentan el libro de calificaciones (`forum_grade_item_update`). Además existe calificación directa del foro (`grade_forum`, `forum_grades`, capability `mod/forum:grade`, `FEATURE_ADVANCED_GRADING` con rúbricas) y `FEATURE_PLAGIARISM`. Ver el libro en la nota del otro equipo.

### 4.5 Grupos
`FEATURE_GROUPS` y `FEATURE_GROUPINGS` true. `forum_discussions.groupid` (-1 = todos); constante `FORUM_POSTS_ALL_USER_GROUPS = -2`. Capabilities `mod/forum:canposttomygroups` y `accessallgroups` (core). Modos del curso: sin grupos / separados / visibles. `forum_user_can_see_group_discussion()` (L3735).

### 4.6 Moderación y control de tiempo
- `pinned` (`FORUM_DISCUSSION_PINNED`), `timelocked` + `lockdiscussionafter` (cierre automático tras N días sin actividad; `mod/forum:canoverridediscussionlock`).
- `duedate` (fecha límite de participación, evento de calendario) y `cutoffdate` (después no se puede postear; `mod/forum:canoverridecutoff`).
- `blockafter/blockperiod/warnafter`: limitación de posts por periodo (`mod/forum:postwithoutthrottling`).
- Publicación diferida (`timestart/timeend`) si `forum_enabletimedposts` (setting global): `mod/forum:viewhiddentimedposts`.
- Respuestas privadas (`privatereplyto`, caps `postprivatereply`, `readprivatereplies`).
- Dividir (`splitdiscussions`), mover (`movediscussions`), favoritos (`cantogglefavourite` + core `favourites`).
- Ventana de edición `maxeditingtime` (config global, 30 min) antes de enviar correo.

### 4.7 Exportación
`mod/forum/export.php` -> `mod_forum\form\export_form` + `core\dataformat::download_data()` (CSV, XLSX, JSON, ODS, HTML... según plugins `dataformat_*`). Filtros: debates, usuarios, rango `from/to`; opciones `striphtml`, `humandates`. Campos: `id, discussion, parent, userid, userfullname, created, modified, mailed, subject, message, messageformat, messagetrust, attachment, totalscore, mailnow, deleted, privatereplyto, privatereplytofullname, wordcount, charcount`. Caps: `exportforum`, `exportdiscussion`, `exportpost`, `exportownpost`. También exportación a portfolio (`portfolio_caller`, ver `classes/local/exporters/post.php` es otra cosa: exportadores de la capa web service).

### 4.8 Forum summary report (`mod/forum/report/summary/`, subplugin `forumreport_summary`)
Informe por curso o por foro con una fila por participante: **postcount, replycount, attachmentcount, earliestpost, latestpost** (`summary_table::col_postcount/col_replycount/col_attachmentcount/col_earliestpost/col_latestpost`). Filtros: `FILTER_FORUM=1`, `FILTER_GROUPS=2`, `FILTER_DATES=3`. Acciones masivas (mensaje a seleccionados) y exportación por usuario. Capabilities `forumreport/summary:view` y `forumreport/summary:viewall`. Implementación llamativa: **rellena una tabla temporal `forum_report_summary_counts` desde el log estándar** (`logstore_standard_log`) para contar vistas/posts por fecha, es decir depende de `logstore`. En la nueva plataforma: vista SQL/materializada sobre `forum_post` + eventos de dominio, sin acoplarse al log.

### 4.9 Otras
- RSS (`rsstype`, `rsslib.php`), búsqueda global (`classes/search/`), tags en posts (`db/tag.php`), `FEATURE_COMMENT` no soportado en foro.
- Estimación de palabras/caracteres (`wordcount`, `charcount`, `displaywordcount`).
- Privacidad (GDPR): `classes/privacy/provider.php` exporta/borra por usuario.
- Capa moderna "local": `classes/local/{entities,vaults,factories,exporters,renderers,managers/capability.php,builders}`. Es una arquitectura de dominio dentro del plugin (entities `forum`, `discussion`, `post`, `author`; vaults = repositorios; `managers\capability` centraliza la autorización; exporters = DTOs a plantillas Mustache/WS). Es lo más cercano a un diseño en capas de Moodle y **un buen modelo a imitar** (Entity / Repository / CapabilityManager / DTO).

## 5. Capabilities (36 en `db/access.php`)

Agrupadas:

| Grupo | Capabilities |
|---|---|
| Ver/crear | `addinstance`, `viewdiscussion`, `startdiscussion`, `replypost`, `addnews`, `replynews`, `addquestion`, `createattachment` |
| Moderar | `editanypost`, `deleteownpost`, `deleteanypost`, `splitdiscussions`, `movediscussions`, `pindiscussions`, `canoverridediscussionlock`, `canoverridecutoff`, `postwithoutthrottling`, `canmailnow`, `viewhiddentimedposts` |
| Suscripciones | `viewsubscribers`, `managesubscriptions`, `allowforcesubscribe` |
| Ratings | `viewrating`, `viewanyrating`, `viewallratings`, `rate` |
| Privadas/Q&A | `postprivatereply`, `readprivatereplies`, `viewqandawithoutposting` |
| Exportar | `exportdiscussion`, `exportforum`, `exportpost`, `exportownpost` |
| Otros | `canposttomygroups`, `cantogglefavourite`, `grade` |

Patrón: cada capability tiene `archetypes` (`student`, `teacher`, `editingteacher`, `manager`) con `CAP_ALLOW`; riesgos (`riskbitmask`) para `deleteanypost` etc. Lo importante: **la autorización se evalúa en contexto de módulo** (`context_module`) y se hereda de curso/categoría/sitio, con overrides por rol ver [[moodle-actividades-contrato-core]].

## 6. Eventos (`classes/event/`, 24)

`discussion_created/updated/deleted/viewed/moved/pinned/unpinned/lock_updated`, `discussion_subscription_created/deleted`, `post_created/updated/deleted`, `subscription_created/deleted`, `subscription_mode_updated`, `readtracking_enabled/disabled`, `subscribers_viewed`, `user_report_viewed`, `course_searched`, `course_module_viewed`, `course_module_instance_list_viewed`, `assessable_uploaded`. Consumidos por: log estándar, completion (vista), analytics, y observers. Patrón a replicar: **evento de dominio inmutable con `objectid`, `contextid`, `userid`, `relateduserid`, `other`**.

## 7. Calendario y finalización

- Calendario: `forum.duedate` -> evento `FORUM_EVENT_TYPE_DUE` (`forum_update_calendar`), `mod_forum_core_calendar_provide_event_action()` (lib.php L6443; devuelve "Añadir un tema nuevo / Responder" y lo oculta si ya está completo), `mod_forum_core_calendar_get_valid_event_timestart_range()` (el vencimiento no puede pasar de `cutoffdate`), `mod_forum_core_calendar_event_timestart_updated()` (arrastrar el evento actualiza `duedate`), `classes/dates.php` (`mod_forum\dates` extiende `core\activity_dates`; expone "Vence").
- Finalización (`classes/completion/custom_completion.php`): reglas `completiondiscussions`, `completionreplies`, `completionposts` + `completionview` + `completionusegrade` + `completionpassgrade`. Se calcula con `COUNT` en `forum_discussions`/`forum_posts` por usuario (no se guarda contador).

## 8. Qué lo hace complejo

1. Autorización multifactor: capability x modo de grupo x tipo de foro x ventana de tiempo x bloqueo x respuesta privada x `qanda`.
2. Read tracking por post y por usuario (volumen) + caches por petición.
3. Pipeline de correo: edición diferida, `mailnow`, digest, hilado, inbound, adhoc tasks por lotes.
4. Doble vía de calificación (ratings agregados + grade_forum) integradas a gradebook.
5. Adjuntos y HTML con `messagetrust`/filtros (XSS) y área de ficheros.
6. Informe de resumen apoyado en el log.
7. Historia: dos UIs conviven (`FORUM_MODE_NESTED_V2` moderno vs. legacy en `lib.php` de 6900 líneas).

## 9. Prioridad para la nueva plataforma

**MVP** con alcance recortado: tipos `general`, `news` (anuncios) y `single`; hilos + respuestas anidadas (profundidad 1-2), adjuntos, suscripción por foro con notificación por email/in-app, no leídos (contador simple, no por post), grupos básicos, finalización por "nº de posts". **v2:** `qanda`, `eachuser`, ratings/calificación, digest, fijado/bloqueo, export CSV, informe de participación. **v3:** respuestas privadas, publicación diferida, inbound email, RSS.

## Lecciones para la nueva plataforma

- Modelar `Forum`, `Discussion`, `Post` (árbol con `parent_id` + `path`/ltree de PostgreSQL), `Subscription`, `ReadMarker`; usar una tabla de eventos de dominio en vez de depender del log como hace `forum_report_summary_counts`.
- Implementar los tipos de foro como **políticas** (`ParticipationPolicy`: `canStartDiscussion`, `canReply`, `visiblePosts`) para evitar los `if type` esparcidos de `lib.php`.
- Copiar la separación `entities / vaults / capability manager / exporters` de `mod/forum/classes/local/` -> Spring: `domain`, `repository`, `PolicyService`, `dto` (MapStruct) y controllers REST que devuelven DTOs consumidos por Next.js.
- Para no-leídos: en vez de una fila por post y usuario (`forum_read`), guardar `last_read_post_id`/`read_up_to` por (usuario, debate) y una exclusión para posts leídos fuera de orden; reduce volumen de forma drástica.
- Notificaciones: outbox pattern (tabla `notification_outbox` + `@Scheduled`/Spring Batch) en lugar del cron por minuto + `forum_posts.mailed`; respetar una ventana de edición configurable antes del primer envío.
- Autorización: `@PreAuthorize` con un `ForumPermissionEvaluator` por (contexto de actividad, rol, grupo); guardar capabilities como datos (rol->permiso->contexto) para soportar overrides, ver [[moodle-actividades-contrato-core]].
- Evitar: lógica de negocio en un único archivo de 6900 líneas, referencia circular `firstpost`/`discussion`, y HTML sin sanitizar (sanitizar al escribir con OWASP Java HTML Sanitizer, no confiar en un flag `messagetrust`).
- Totalizar participación mediante vistas SQL o `MATERIALIZED VIEW` refrescadas por evento (post creado/borrado) para el informe de resumen.

## Rutas clave en el código

- `mod/forum/db/install.xml`, `db/access.php`, `db/events.php`, `db/tasks.php`, `db/messages.php`, `db/messageinbound_handlers.php`, `db/services.php`
- `mod/forum/lib.php` (`forum_get_forum_types`, `forum_tp_*`, `forum_user_can_*`, `mod_forum_core_calendar_*`, `forum_supports`)
- `mod/forum/classes/subscriptions.php`, `classes/observer.php`, `classes/dates.php`, `classes/completion/custom_completion.php`
- `mod/forum/classes/local/{entities,vaults,factories,exporters,renderers,managers,builders}/`
- `mod/forum/classes/task/{cron_task,send_user_notifications,send_user_digests}.php`
- `mod/forum/export.php`, `mod/forum/classes/form/export_form.php`
- `mod/forum/report/summary/classes/summary_table.php`, `report/summary/db/access.php`
- `mod/forum/classes/event/*.php`
