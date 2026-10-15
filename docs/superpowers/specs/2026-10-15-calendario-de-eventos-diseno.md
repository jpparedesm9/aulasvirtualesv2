# Calendario de eventos (módulo `calendar`, fase 1)

Fecha: 2026-10-15 · Estado: spec para revisión · Referencia: eventos de Skool ([crear un evento](https://help.skool.com/article/146-how-to-create-an-event-in-your-group), [permisos por evento](https://help.skool.com/article/149-how-to-set-permissions-for-an-event)) y los patrones del proyecto: actividades del foro (V19, `ActivityScheduler`), tareas (ADR-0056), avisos (ADR-0037, ADR-0059), ficha del curso estilo Skool (ADR-0070).

## Intención

El docente de un curso y el administrador de la institución **agendan eventos** (clases en vivo por Zoom, Meet o Teams, talleres presenciales, tutorías) y los estudiantes los ven en un **calendario** dentro de la ficha del curso y en uno general de la institución, junto con las **fechas de entrega** que ya existen (tareas y actividades del foro). Cada miembro recibe un **recordatorio 24 h antes** (en la plataforma y por correo, según sus preferencias), puede **unirse** a la reunión desde la plataforma y **añadir el evento a su calendario personal** (archivo `.ics` o Google Calendar). Las horas se muestran **en la zona horaria del usuario**.

**Éxito:** un docente agenda una clase en vivo en menos de un minuto sin salir de la ficha; el estudiante ve en «Próximos» la clase del martes y la entrega del viernes con su hora local, recibe el aviso un día antes y entra a Zoom con un clic; el enlace deja de viajar por el foro o por correo.

## Decisiones tomadas

| Tema | Decisión |
|---|---|
| Alcance de la fase 1 | Eventos **puntuales** (sin recurrencia), pestaña Calendario en la ficha, página `/calendar` de la institución, widget «Próximos eventos» en la columna derecha, recordatorio 24 h, `.ics` y enlace a Google, zona horaria del usuario aplicada a toda la plataforma. |
| Ámbito del evento | **De curso** (`course_id` presente: lo ven los miembros del curso) o **de institución** (`course_id` nulo: lo ven todos los usuarios activos). No hay audiencia por nivel ni por plan (Skool); la audiencia por cohorte queda para después. |
| Quién crea y edita | Evento de curso: quien edita el curso (`course:update`, es decir, el docente con rol `EDITING_TEACHER` y el administrador). Evento de institución: capability nueva **`event:manage`**, sembrada en el rol MANAGER. Cualquiera con el permiso edita o borra cualquier evento de su ámbito (no solo el creador), como con el material. |
| Lugar | `ONLINE` con **enlace** de reunión (`https`, cualquier proveedor: Zoom, Meet, Teams…) o `IN_PERSON` con **dirección** en texto. Sin integración OAuth con Zoom ni videollamada propia (Skool Call). |
| Fechas | `starts_at` **instante** (UTC) + `duration_minutes` (30–1440, como Skool) + `timezone` IANA del evento (la que eligió quien lo creó, por defecto la suya) para mostrar «hora del evento» y para generar el `.ics`. `ends_at` se deriva. |
| Zona horaria del usuario | El perfil ya guarda `timezone` (IANA, por defecto `UTC`). Pasa a devolverse en `/api/auth/me` y el frontend formatea **todas** las fechas con ella (`next-intl` `timeZone`), en servidor y cliente por igual (sin desajuste de hidratación). Un usuario con `UTC` ve un aviso en la pestaña para fijar su zona. |
| Entregas en el calendario | Las fechas límite de **tareas** (`assignment_activity.due_at`) y **actividades del foro** (`due_at`/`close_at`) se **leen** y se muestran como entradas de solo lectura («Entrega»); no se duplican en la tabla de eventos. |
| Recordatorio | Un tipo de aviso `event.reminder` que se dispara **24 h antes** (ventana del scheduler de 15 min), una sola vez por evento (`reminder_sent_at`), a toda la audiencia. Modo por defecto `ALL` (plataforma + correo), **no obligatorio** (el usuario puede silenciarlo). Más un `event.created` solo en la plataforma, por defecto `IN_APP`, al publicar. |
| Añadir al calendario | `GET …/events/{id}.ics` (archivo RFC 5545 con `UID`, `DTSTART` en UTC, `DURATION`, `SUMMARY`, `DESCRIPTION`, `LOCATION`/`URL`, `SEQUENCE` que crece al editar) y un enlace a Google Calendar construido en el cliente. Sin feed de suscripción (fase 3). |
| Portada | Imagen opcional con el flujo de activos existente, propósito nuevo `EVENT_COVER` (público bajo `pub/`, como `SITE_IMAGE`; cuenta en la cuota de la institución). |
| Descripción | Markdown restringido del foro (`ForumMarkdown`), ≤ 5 000 caracteres; se escribe con el `Composer` sin adjuntos. |
| Borrado | Físico. Al borrar un evento con audiencia se emite `event.cancelled` (`ALL`, no obligatorio) para que lleguen a saber que ya no hay reunión. Borrar el curso borra sus eventos en cascada (sin aviso). |
| Respaldos | `event` entra en el respaldo nativo de la institución (orden tras los cursos); `reminder_sent_at` se conserva. |
| Fuera de la fase 1 | Recurrencia, vista de mes, RSVP/asistencia, feed de suscripción, audiencia por cohorte, editar «solo esta ocurrencia», integraciones con proveedores. |

## Modelo de datos (Flyway V32)

Tabla con `tenant_id`, RLS forzada y sin `GRANT` (como V9+).

- `event`: `id` (PK), `tenant_id` FK `tenant` ON DELETE CASCADE, `course_id` (nullable, FK `course` ON DELETE CASCADE), `title` (1–200), `description` (≤ 5 000, puede estar vacía), `starts_at timestamptz NOT NULL`, `duration_minutes integer NOT NULL CHECK (BETWEEN 30 AND 1440)`, `timezone text NOT NULL` (IANA validada en la aplicación; ≤ 64), `location_kind text NOT NULL CHECK (IN ('ONLINE','IN_PERSON'))`, `location_url text` (≤ 512; obligatorio si `ONLINE`), `location_address text` (≤ 300; obligatorio si `IN_PERSON`), `cover_asset_id uuid` (nullable, FK `asset`), `created_by uuid NOT NULL`, `created_at`, `updated_at`, `sequence integer NOT NULL DEFAULT 0` (para el `.ics`), `reminder_sent_at timestamptz` (nullable). `CHECK` de coherencia lugar ↔ campos.
- Índices: `event_tenant_starts_idx (tenant_id, starts_at)`, `event_course_starts_idx (tenant_id, course_id, starts_at)`.
- `asset.purpose`: nuevo valor `EVENT_COVER`.
- Capability `event:manage` (`component = 'calendar'`, `risk = 2`), concedida al rol con `archetype = 'MANAGER'` de cada institución (mismo bloque PL/pgSQL que V31).
- No hay tabla de audiencia: se resuelve al consultar (miembros del curso con matrícula efectiva, o todos los usuarios activos de la institución).

## Reglas de negocio

- **Ver:** un evento de curso lo ven quienes ven el curso con matrícula efectiva (estudiantes y docentes) y quienes lo editan; uno de institución, cualquier usuario activo. Un evento de un curso oculto solo lo ven los editores (misma regla que el material).
- **Crear/editar/borrar:** de curso ⇒ `course:update` sobre ese curso; de institución ⇒ `event:manage`. El servidor rechaza con 403 lo demás.
- **Validación:** `starts_at` no más de 2 años en el futuro ni más de 1 año en el pasado (edición de eventos pasados permitida para corregir el título); `duration_minutes` 30–1440; `timezone` válida (`ZoneId.of`); `location_url` `https` por la política de enlaces existente (`LinkPolicy`), nunca `javascript:`; `title` sin saltos de línea.
- **Edición:** cambiar fecha, hora o lugar incrementa `sequence`; si el recordatorio ya se envió y el evento se mueve a **más de 24 h en el futuro**, `reminder_sent_at` se anula para que vuelva a avisar. Si se mueve a menos de 24 h y aún no se avisó, el scheduler avisa en su siguiente vuelta.
- **Recordatorio:** el scheduler (cada 15 min, `TenantContext.runAs` por institución activa, como `ActivityScheduler`) toma los eventos con `reminder_sent_at IS NULL AND starts_at BETWEEN now AND now + 24h` y publica `event.reminder` a la audiencia; marca `reminder_sent_at` en la misma transacción (idempotente ante dos instancias por `UPDATE … WHERE reminder_sent_at IS NULL` que devuelve 0 filas en la segunda). Un evento creado con menos de 24 h de antelación recibe el aviso en la siguiente vuelta.
- **Entregas:** el módulo `calendar` define la SPI `DeadlineSource` (`List<Deadline> upcoming(UUID courseId, Instant from, Instant to)` con `kind` `ASSIGNMENT`/`ACTIVITY`, `itemId`, `title`, `at`, `href`); la implementan `assignment` y `forum` con sus reglas de visibilidad actuales (solo ítems publicados y visibles para el usuario). Sin dependencia inversa: `calendar` no conoce sus tablas.
- **Zona horaria:** `PATCH /api/tenant/users/{id}` ya acepta `timezone`; `/api/auth/me` la expone. El servidor **nunca** convierte: entrega instantes ISO en UTC y el cliente formatea con la zona del usuario. El `.ics` lleva `DTSTART` en UTC y `X-WR-TIMEZONE` con la del evento.

## API (HTTP, REST)

Lectura (cualquier usuario autenticado del tenant):
- `GET /api/tenant/calendar?from&to&courseId?` — eventos visibles para mí en el rango (máx. 92 días), más las entregas de `DeadlineSource` de mis cursos (o del curso dado); ordenados por fecha. Respuesta `{ events: EventView[], deadlines: DeadlineView[] }`.
- `GET /api/tenant/courses/{c}/calendar/upcoming?limit=3` — para el widget de la columna derecha (eventos y entregas, próximos a partir de ahora).
- `GET /api/tenant/events/{id}` — detalle con `canEdit`.
- `GET /api/tenant/events/{id}.ics` — `text/calendar`, `Content-Disposition: attachment`.

Escritura:
- `POST /api/tenant/courses/{c}/events` y `POST /api/tenant/events` (institución) — `{ title, description, startsAt, durationMinutes, timezone, locationKind, locationUrl?, locationAddress?, coverAssetId? }` → 201 `EventView`.
- `PATCH /api/tenant/events/{id}` — mismos campos, parciales.
- `DELETE /api/tenant/events/{id}` — 204.
- Portada: `POST /api/tenant/events/cover` → ticket de subida (flujo de activos con propósito `EVENT_COVER`) y `…/complete`, como los adjuntos del foro.

`EventView`: `id, courseId, courseName, title, description, startsAt, endsAt, durationMinutes, timezone, locationKind, locationUrl (solo si puedo unirme: miembro o editor), locationAddress, coverUrl, createdBy { id, name }, canEdit, sequence`. Errores como problemas RFC 9457 (`EVENT_INVALID_WINDOW`, `EVENT_LOCATION_REQUIRED`).

## Eventos y avisos

- Tipos (registro en `NotificationTypes`, textos en `messages*.properties` y preferencias en el perfil): `event.created` (`IN_APP`, no obligatorio; a la audiencia, salvo el actor), `event.reminder` (`ALL`, no obligatorio), `event.cancelled` (`ALL`, no obligatorio). El enlace del aviso lleva a la ficha con la pestaña abierta: `/courses/{c}?tab=calendar&evento={id}` o `/calendar?evento={id}`.
- Correo con la plantilla HTML común (ADR-0059): asunto «Mañana: {título}», cuerpo con fecha y hora **en la zona del evento** y nota «hora de {zona}», lugar o botón «Unirse», y enlace a la plataforma. Sin `.ics` adjunto en la fase 1 (el correo enlaza al detalle, que ofrece la descarga).
- Evento de dominio `EventCancelled` no hace falta: el aviso se publica en el servicio al borrar, tras el commit (`afterCommit`, como el foro).

## Frontend

- **Zona horaria (prerrequisito):** `MeResponse.timezone` → `TenantFrame` la pasa a `NextIntlClientProvider` y `i18n/request.ts` la lee de la misma fuente (`/me` en caché de la petición); sin sesión, `UTC`. `useFormatter().dateTime` ya la respeta en toda la plataforma (fechas del material, entregas, avisos). Prueba de regresión: una fecha fija se pinta igual en servidor y cliente para `America/Guayaquil`.
- **Pestaña Calendario** en `CourseView` (valor `calendar`, entre Aula y Participantes; visible a quien ve Aula): lista «Próximos» agrupada por día (eventos y entregas mezclados), chips «Próximos | Entregas», etiqueta «Hora de {zona del usuario}», tarjeta de evento con hora, duración, lugar, autor, «Unirse» (activo desde 15 min antes hasta el fin; antes muestra la hora), «Añadir» (menú: `.ics`, Google Calendar) y «Editar/Borrar» para quien puede. Botón «Nuevo evento» a la derecha de las pestañas para `canUpdate`. Eventos pasados: enlace «Ver anteriores» (últimos 30 días).
- **Diálogo «Nuevo evento»** (`next/dynamic`): título, fecha y hora (en la zona elegida), duración (selector 30 min…24 h), zona (lista IANA, por defecto la del usuario), lugar (En línea con enlace / Presencial con dirección), descripción (`Composer`), portada (subida con recorte opcional en fase posterior; ahora solo subida). Validación con `zod` espejo de la del servidor.
- **Detalle del evento** en un diálogo sobre la lista (`?evento=ID`, mismo patrón `history` que `?tema=`), compartible y con «atrás».
- **`/calendar` de la institución:** entrada «Calendario» en el menú (Espacio: Inicio, Cursos, Calendario), misma lista con todos mis cursos y los eventos de institución; «Nuevo evento» para `event:manage`.
- **Widget «Próximos eventos»** en `CourseRail` (3 entradas; «Ver calendario» abre la pestaña).
- **Perfil:** el campo de zona horaria ya existe; se añade un aviso en la pestaña Calendario cuando la zona es `UTC` («Fija tu zona horaria para ver las horas correctas»).
- Textos es/en; accesibilidad (fechas con `<time datetime>`, estados en texto, foco en los diálogos); presupuesto: la pestaña y el diálogo van en `next/dynamic`; la ruta `/tenant/courses/[id]` está en 309 de 310 KB, así que la pestaña **debe** cargarse de forma diferida y medirse en el plan (si no cabe, subir la excepción con ADR, como en 0070).

## Pruebas

Backend: permisos (curso vs institución, 403), validaciones (ventana, duración, zona, lugar), visibilidad por audiencia y curso oculto, aislamiento entre instituciones (RLS), recordatorio (ventana de 24 h, una sola vez, dos instancias, reprogramar a más de 24 h), avisos `created`/`cancelled`, `.ics` (campos, `SEQUENCE`), `DeadlineSource` de tareas y actividades con sus reglas de visibilidad, respaldo y restauración de `event`, `ModularityTest`. Frontend: formateo con zona del usuario (servidor = cliente), pestaña (agrupación por día, chips, «Unirse» según la hora, menú «Añadir»), diálogo de creación (validación, lugar condicional), detalle con `?evento=`, widget, `/calendar`, regresión de `CourseView` (pestañas y `?tab=calendar`).

## Riesgos y preguntas abiertas

- **Cambio de zona horaria global:** aplicar la zona del usuario a toda la plataforma corrige las fechas de entrega actuales (hoy en UTC) pero cambia lo que ven todos los usuarios con zona configurada; avisar a las instituciones.
- **Audiencia grande:** un evento de institución con miles de usuarios genera miles de avisos; el módulo de avisos ya acota el envío (ADR-0036), pero conviene medirlo en la primera institución grande.
- **Presupuesto de bundle** de la ficha (309/310 KB): la pestaña diferida es obligatoria.
- **Pregunta:** ¿debe el docente sin edición (`TEACHER`, rol `assistant`) poder crear eventos de su curso? Propuesta: no en la fase 1 (igual que no edita material).
