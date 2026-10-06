---
tipo: conocimiento
estado: vigente
fecha: 2026-10-06
tags: [moodle, moodle5, mensajeria, notificaciones, calendario, foros, comentarios, tags, comunicacion]
---

# Moodle 5.0 - Comunicación y notificaciones: mensajería, calendario y herramientas sociales

Parte de [[moodle-00-mapa]]. Relacionadas: [[moodle-ia-sms-comunicacion-pagos]], [[moodle-webservices-api-externa]], [[moodle-busqueda-analitica-reportes]], [[moodle-arquitectura-core]].

## 1. Dos sistemas distintos: mensajes vs. notificaciones

Moodle separa lo que **escribe una persona a otra(s)** (mensajería) de lo que **genera el sistema** (notificaciones). Ambos pasan por un único punto de entrada: `message_send(\core\message\message $eventdata)` en `lib/messagelib.php`.

| | Mensajería | Notificación |
|---|---|---|
| Tabla | `messages` + `message_conversations` | `notifications` |
| Emisor | usuario | sistema (`useridfrom` puede ser noreply) |
| Contenedor | conversación (individual, grupo, self) | usuario destinatario |
| Estado leído | `message_user_actions` (acciones `MESSAGE_ACTION_READ=1`, `MESSAGE_ACTION_DELETED=2` por usuario) | `timeread` en la propia fila |
| Canales | popup/UI, correo, push | popup, correo, push, sms |
| Preferencias | por usuario y proveedor | por usuario, proveedor y canal |

> [!info] Historia
> Hasta 3.5 existían `message` y `message_read` (tablas aún presentes en `lib/db/install.xml`, solo para migración); el modelo actual con conversaciones es de 3.6+.

### 1.1 Modelo de mensajería (`message/classes/api.php`)

Tablas (campos reales de `lib/db/install.xml`):

| Tabla | Campos |
|---|---|
| `message_conversations` | `type`, `name`, `convhash` (sha1 de ids de miembros, evita duplicar chats 1-a-1), `component`, `itemtype`, `itemid`, `contextid`, `enabled`, `timecreated`, `timemodified` |
| `message_conversation_members` | `conversationid`, `userid`, `timecreated` |
| `messages` | `useridfrom`, `conversationid`, `subject`, `fullmessage`, `fullmessageformat`, `fullmessagehtml`, `smallmessage`, `fullmessagetrust`, `customdata`, `timecreated` |
| `message_user_actions` | `userid`, `messageid`, `action` (leído/borrado por usuario: el borrado es **por usuario**, no global) |
| `message_conversation_actions` | acciones por conversación (favorita, silenciada) |
| `message_contacts`, `message_contact_requests`, `message_users_blocked` | agenda, solicitudes y bloqueos |
| `message_providers`, `message_processors` | catálogo de tipos de mensaje y canales |

Tipos de conversación: `MESSAGE_CONVERSATION_TYPE_INDIVIDUAL=1`, `_GROUP=2`, `_SELF=3`. Una conversación de grupo puede enlazarse a un recurso (`component/itemtype/itemid`, p. ej. grupo de curso `core_group`/`groups`). Privacidad: `can_send_message()` considera bloqueos, preferencia de privacidad (`get_user_privacy_messaging_preference`), contacto y capacidad `moodle/site:sendmessage`.

Funciones destacadas de `\core_message\api`: `get_conversations`, `get_conversation_messages`, `send_message_to_conversation`, `create_conversation`, `mark_all_messages_as_read`, `set_favourite_conversation`, `create_contact_request`, `confirm_contact_request`, `search_messages`, `count_unread_conversations`. WS correspondientes: 45 funciones `core_message_*` en `lib/db/services.php`.

### 1.2 Notificaciones y proveedores

- Cada componente declara en `db/messages.php` sus **proveedores** (tipos de mensaje): `lib/db/messages.php` (23 en core), `mod/forum/db/messages.php` (`posts`, `digests`)... En total hay 15 archivos `db/messages.php` y unas 88 declaraciones en el árbol.
- Cada proveedor define `defaults` por canal con constantes `MESSAGE_PERMITTED` (0x08), `MESSAGE_FORCED` (0x0c), `MESSAGE_DISALLOWED` (0x04) y `MESSAGE_DEFAULT_ENABLED` (0x01), definidas en `message/lib.php`, más una `capability` opcional.
- Se sincroniza a la tabla `message_providers` (`name`, `component`, `capability`) al instalar (`message_update_providers`).
- Preferencias del usuario: tabla `user_preferences` con claves `message_provider_<componente>_<nombre>_enabled` (`lib/messagelib.php`).

```php
// mod/forum/db/messages.php (real)
$messageproviders = [
  'posts' => ['defaults' => [
      'popup' => MESSAGE_PERMITTED + MESSAGE_DEFAULT_ENABLED,
      'email' => MESSAGE_PERMITTED + MESSAGE_DEFAULT_ENABLED,
      'airnotifier' => MESSAGE_PERMITTED + MESSAGE_DEFAULT_ENABLED]],
  'digests' => [...]
];
```

Creación (patrón universal):

```php
$m = new \core\message\message();
$m->component = 'mod_forum'; $m->name = 'posts';
$m->userfrom = $from; $m->userto = $to;
$m->subject = ...; $m->fullmessage = ...; $m->fullmessageformat = FORMAT_MARKDOWN;
$m->fullmessagehtml = ...; $m->smallmessage = ...; $m->notification = 1;
$m->contexturl = ...; message_send($m);
```

### 1.3 Canales de salida (`message/output/*`)

| Plugin | Canal | Tablas/notas |
|---|---|---|
| `message_popup` | Notificaciones en la campana de la UI | `message_popup`, `message_popup_notifications` |
| `message_email` | Correo (incluye digests y respuesta por correo con `admin/tool/messageinbound`) | `message_email_messages` |
| `message_airnotifier` | Push móvil vía servidor AirNotifier de Moodle | `message_airnotifier_devices`, `user_devices` (`pushid`, `platform`, `appid`) |
| `message_sms` | SMS vía `sms/` (ver [[moodle-ia-sms-comunicacion-pagos]]) | nuevo en 4.5 |

Pipeline: `message_send` -> comprueba `$CFG->noemailever`, usuario suspendido/borrado, preferencias por canal -> inserta registro (`messages` o `notifications`) -> envía a cada procesador habilitado (algunos **sincrónicos**, p. ej. email vía `email_to_user`, otros por **tarea ad hoc**) -> dispara eventos (`message_sent`, `notification_sent`). Tareas relacionadas: digests de foro (`mod_forum\task\send_user_digests`, `send_user_notifications`) y `message/classes/task/migrate_message_data` (migración legado).

### 1.4 Mensajería entrante

`admin/tool/messageinbound` + `lib/classes/message/inbound/`: tablas `messageinbound_handlers`, `messageinbound_datakeys`, `messageinbound_messagelist`; permite **responder por correo** a posts del foro (dirección con clave `+datakey`).

## 2. Calendario (`calendar/`)

### 2.1 Modelo

Tabla `event` (campos reales): `name`, `description`, `format`, `categoryid`, `courseid`, `groupid`, `userid`, `repeatid`, `component`, `modulename`, `instance`, `type`, `eventtype`, `timestart`, `timeduration`, `timesort`, `visible`, `uuid`, `sequence`, `subscriptionid`, `priority`, `location`.

| Concepto | Valores |
|---|---|
| `eventtype` (alcance) | `site` (1), `course` (2), `group` (4), `user` (8), `category` (16) (`CALENDAR_EVENT_*`); además tipos de módulo como `due`, `open`, `close`, `gradingdue`, `expectcompletionon`, `course` |
| `type` | `CALENDAR_EVENT_TYPE_STANDARD=0`, `CALENDAR_EVENT_TYPE_ACTION=1` (el evento ofrece una acción: "Enviar tarea", "Intentar cuestionario", "Calificar") |
| `component`/`modulename`/`instance` | eventos **generados automáticamente** por actividades (fechas límite de `assign`, `quiz`, `lesson`, `choice`...) |
| Repetición | `repeatid` + `rrule_manager.php` (parser RFC 5545 RRULE; crea ocurrencias) |
| Suscripciones iCal | tabla `event_subscriptions` (`url`, `categoryid`, `courseid`, `groupid`, `userid`, `eventtype`, `pollinterval`, `lastupdated`, `name`); `calendar_update_subscription_events()`; tarea `calendar_cron_task` |
| Exportar | `calendar/export.php` + `export_execute.php`: .ics por usuario con token de autenticación (`user_private_key`) para suscripción desde Google/Outlook |
| Tipos de calendario | `calendar/type/gregorian` y `type_factory`/`type_base` (extensible a otros calendarios) |

Arquitectura moderna en `calendar/classes/local/event/`: entidades (`event`, `action_event`), `vault` (`event_vault`), `factories`, `mappers`, `strategies` (`raw_event_retrieval_strategy`), `proxies` perezosos (`cm_info_proxy`, `coursecat_proxy`), `value_objects` (`event_times`, `event_description`) y `local/api.php` (`get_events`, `get_action_events_by_timesort`). Los módulos publican eventos con `\core_calendar\...\action_factory` en callbacks `mod_X_core_calendar_provide_event_action` y `mod_X_core_calendar_is_event_visible`.

Eventos de actividad: cuando `assign`, `quiz`, etc. guardan una fecha, actualizan `event` (`calendar_event::create`) o se regeneran con la tarea `refresh_mod_calendar_events_task`.

### 2.2 WS y UI

17 funciones `core_calendar_*` (`get_calendar_monthly_view`, `get_calendar_upcoming_view`, `submit_create_update_form`, `delete_calendar_events`, `get_calendar_action_events_by_timesort`, `get_calendar_export_token`...). Vista mensual/semana/día/próximos; bloques `calendar_month`, `calendar_upcoming`, `timeline` (action events de varios cursos).

## 3. Foros como núcleo de comunicación (`mod/forum`)

Tablas: `forum`, `forum_discussions`, `forum_posts`, `forum_subscriptions`, `forum_discussion_subs`, `forum_digests`, `forum_read`, `forum_track_prefs`, `forum_queue` (mensajes diferidos por el retardo de edición), `forum_grades`.

| Aspecto | Valor |
|---|---|
| Tipos | `general`, `eachuser`, `single`, `qanda`, `blog` (`forum_get_forum_types()`), más `news`, `social` (`forum_get_forum_types_all()`) |
| Suscripción | `FORUM_CHOOSESUBSCRIBE=0`, `FORUM_FORCESUBSCRIBE=1`, `FORUM_INITIALSUBSCRIBE=2`, `FORUM_DISALLOWSUBSCRIBE=3` |
| Notificación | proveedor `posts` (tiempo real vía tarea) y `digests` (resumen diario); cron `mod_forum\task\cron_task`, `send_user_notifications`, `send_user_digests` |
| Arquitectura moderna | `mod/forum/classes/local/{entities,vaults,factories,managers,renderers,exporters,builders,data_mappers}` (patrón DDD: `forum`, `discussion`, `post`; `vault` = repositorio) |
| Extras | calificación de foros (`forum_grades`), búsqueda (`search/post.php`), `rating`, `tags`, adjuntos, bloqueo de discusión, límite de mensajes, fijado, mover, exportar |
| Reuso | Foro de avisos (`news`, base del bloque `news_items`) |

## 4. Herramientas sociales transversales

| Subsistema | Tablas | Diseño |
|---|---|---|
| **Comentarios** (`comment/`) | `comments` (`contextid`, `component`, `commentarea`, `itemid`, `content`, `format`, `userid`) | comentarios polimórficos por (contexto, componente, área, ítem); AJAX `comment_ajax.php`; callbacks `X_comment_*` validan permisos por plugin |
| **Valoraciones** (`rating/`) | `rating` (`contextid`, `component`, `ratingarea`, `itemid`, `scaleid`, `rating`, `userid`) | agregación `RATING_AGGREGATE_AVERAGE/COUNT/MAXIMUM/MINIMUM/SUM`, usa `scale`; alimenta calificaciones de foro/glosario/BD |
| **Etiquetas** (`tag/`) | `tag` (`tagcollid`, `name`, `rawname`, `isstandard`), `tag_instance` (`tagid`, `component`, `itemtype`, `itemid`, `contextid`, `tiuserid`, `ordering`), `tag_area`, `tag_coll`, `tag_correlation` | **colecciones** de etiquetas por área (cursos, mensajes), etiquetas estándar vs libres, correlación para sugerencias; páginas `tag/index.php`, bloques `tags`, `tag_flickr`, `tag_youtube` |
| **Blogs** (`blog/`) | tabla `post` (campo `module`='blog'/'blog_external'), `blog_association`, `blog_external` | blogs personales por usuario con ámbito sitio/curso/grupo; RSS por blog (`rsslib.php`); bloques `blog_menu/recent/tags` |
| **Notas** (`notes/`) | `post` (`module`='notes') con `publishstate`: `draft`, `public`, `site` | notas del docente sobre un estudiante (por curso/sitio) |
| **Favoritos** (`favourites/`) | `favourite` (`component`, `itemtype`, `itemid`, `contextid`, `userid`, `ordering`) | servicio genérico (`service_factory`); usado por cursos destacados y conversaciones favoritas |
| **RSS** (`rss/`) | - | `rss/file.php` genera feeds por token de usuario; bloque `rss_client` consume feeds externos |

> [!tip] Patrón polimórfico
> Comentarios, valoraciones, etiquetas y favoritos usan todos la tupla `(component, area/itemtype, itemid, contextid)` para colgarse de cualquier entidad. Es la forma de Moodle de lograr funcionalidad transversal sin FKs; en PostgreSQL se puede mantener como tabla genérica con índice compuesto, o por tabla específica si se desea integridad.

## 5. Eventos y observadores

Casi todo (matrículas, entregas, mensajes) emite **eventos** (`lib/classes/event/base`) registrados en `logstore_standard_log` y consumidos por observadores `db/events.php` y desde 4.4 por **Hooks** (`db/hooks.php`). Las notificaciones de calendario, insignias, competencias, `admin/tool/monitor` (reglas de suscripción sobre eventos) y analítica dependen de este bus. Ver [[moodle-busqueda-analitica-reportes]].

## Lecciones para la nueva plataforma

- **Separar mensajería de notificaciones** desde el modelo de datos: `conversation(type, hash, component, item)`, `conversation_member`, `message`, `message_user_state` (leído/borrado por usuario) y `notification(user_id, type, payload jsonb, read_at)`. Evita reconstruir el legado `message_read`.
- **Catálogo de tipos de notificación declarativo** (equivalente a `db/messages.php`): tabla `notification_type(code, component, default_channels, capability)` + preferencias por usuario/canal/estado (conectado/desconectado). Cada módulo registra los suyos al arrancar.
- **Pipeline de entrega asíncrono con adaptadores de canal**: `NotificationService` publica `NotificationRequested`; adaptadores `EmailChannel` (SMTP/SES), `PushChannel` (FCM/APNs/Web Push para la PWA), `InAppChannel` (SSE/WebSocket en Next.js), `SmsChannel`. Usar outbox + reintentos; digests diarios por `@Scheduled`.
- **Calendario**: modelar `calendar_event(scope, scope_id, source_component, source_id, event_type, starts_at, duration, rrule)` con **eventos derivados de actividades** (fechas de entrega) regenerados al cambiar la fuente; exponer feed iCal con token personal (`/api/v1/calendar/{token}.ics`) y soportar RRULE (librería `ical4j`). Almacenar tiempos en UTC (`timestamptz`) y zona IANA del usuario.
- **Foros**: replicar el set mínimo (hilos, respuestas, suscripción, digest, calificación opcional, adjuntos, búsqueda) usando patrón `vault/entity` -> en Spring: `Repository` + agregados de dominio. Evitar los 7 tipos de foro; empezar con "general" y "Q&A".
- **Funcionalidad transversal polimórfica** (comentarios, reacciones, etiquetas, favoritos): tablas genéricas `(target_type, target_id)` con índice compuesto y comprobación de permisos delegada a un `PermissionEvaluator` por tipo; cuidar integridad con jobs de limpieza (no hay FK).
- **Eventos de dominio como columna vertebral**: `ApplicationEventPublisher` + `@TransactionalEventListener` para notificaciones, calendario, analítica y auditoría (ver logstore en [[moodle-busqueda-analitica-reportes]]); es lo que más reutilizó Moodle.
- **No heredar**: mensajería sincrónica en el request web, preferencias en `user_preferences` con claves concatenadas (usar tabla tipada) y mezcla de `post` para blogs/notas.

## Rutas clave en el código

- `lib/messagelib.php` (`message_send`, `message_update_providers`), `lib/classes/message/message.php`, `lib/classes/message/manager.php`, `lib/db/messages.php`
- `message/classes/api.php`, `message/output/{popup,email,airnotifier,sms}/`, `admin/tool/messageinbound/`, `lib/classes/message/inbound/`
- `calendar/lib.php` (`CALENDAR_EVENT_*`), `calendar/classes/local/event/`, `calendar/classes/rrule_manager.php`, `calendar/export_execute.php`, `calendar/managesubscriptions.php`
- `mod/forum/lib.php`, `mod/forum/classes/local/`, `mod/forum/db/messages.php`, `mod/forum/db/install.xml`
- `comment/lib.php`, `rating/lib.php`, `tag/lib.php`, `tag/classes/`, `blog/lib.php`, `notes/lib.php`, `favourites/classes/service_factory.php`, `rss/file.php`
- `lib/db/install.xml` (tablas `messages`, `message_conversations`, `notifications`, `event`, `event_subscriptions`, `comments`, `rating`, `tag*`, `favourite`, `post`)
