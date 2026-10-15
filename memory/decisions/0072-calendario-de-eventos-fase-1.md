---
tipo: adr
estado: aceptada
fecha: 2026-10-15
tags: [decision, calendario, eventos, frontend, backend, zona-horaria]
---

# ADR-0072 — Calendario de eventos, fase 1: eventos de curso e institución, recordatorio 24 h, `.ics` y zona horaria del usuario

## Contexto
Skool ofrece un calendario de comunidad con eventos (clase en vivo, enlace de reunión, recordatorio, «añadir a mi calendario») y lo muestra en la ficha de la comunidad. El análisis del 2026-10-15, hecho tras [[0070-ficha-del-curso-estilo-skool-comunidad-como-portada]] y [[0071-feed-de-la-comunidad-estilo-skool-pildora-chips-y-tarjeta]], concluyó que la plataforma no tenía dónde publicar una sesión en vivo ni ver juntas las fechas de entrega, y que todas las fechas se pintaban en la zona del navegador o en UTC aunque el perfil ya guardaba `timezone`. La spec `docs/superpowers/specs/2026-10-15-calendario-de-eventos-diseno.md` (aprobada por el usuario) acotó una fase 1 y el plan `docs/superpowers/plans/2026-10-15-calendario-de-eventos.md` la dividió en 13 tareas (7 de backend y 6 de frontend), ejecutadas en la rama `worktree-calendario-eventos`.

## Decisión
Se mantiene lo que decidió la spec:
- **Módulo `calendar`** con la tabla `event` (Flyway **V32**): evento **de curso** (`course_id`, lo ven los miembros del curso) o **de institución** (`course_id` nulo, lo ven todos los usuarios activos); `starts_at` instante UTC, `duration_minutes` 30–1440, `timezone` IANA del evento, lugar `ONLINE` (enlace `https`) o `IN_PERSON` (dirección), descripción con el Markdown del foro (≤ 5 000), portada opcional, `sequence` para el `.ics` y `reminder_sent_at`. RLS por tenant, borrado físico, cascada con el curso.
- **Permisos:** evento de curso ⇒ `course:update` (docente editor y administrador); evento de institución ⇒ capability nueva **`event:manage`** sembrada en el rol MANAGER. Quien tiene el permiso edita o borra cualquier evento de su ámbito.
- **API:** `GET /api/tenant/calendar?from&to&courseId?` (máx. 92 días; eventos visibles y entregas), `GET /api/tenant/courses/{c}/calendar/upcoming?limit=3`, `GET/PATCH/DELETE /api/tenant/events/{id}`, `GET /api/tenant/events/{id}.ics`, `POST /api/tenant/courses/{c}/events`, `POST /api/tenant/events` y la portada `POST /api/tenant/events/cover` + `…/complete` (propósito de activo `EVENT_COVER`, público bajo `pub/`, cuenta en la cuota).
- **Entregas de solo lectura:** `calendar.DeadlineSource` lo implementan `assignment` y `forum`; las fechas límite se leen, no se copian en `event`.
- **Avisos:** `event.created` (`IN_APP`), `event.reminder` 24 h antes (scheduler cada 15 min, una vez por evento, `ALL`) y `event.cancelled` (`ALL`) al borrar; ninguno obligatorio. Correo con la plantilla común y la hora en la zona del evento.
- **`.ics` RFC 5545** (`DTSTART` en UTC, `DURATION`, `SEQUENCE`, `UID`, plegado de líneas) y enlace a Google Calendar construido en el cliente.
- **Zona horaria del usuario en toda la plataforma:** `/api/auth/me` devuelve `timezone`; `next-intl` la usa en servidor y cliente; aviso en la pestaña si la zona es `UTC` (al final, solo para quien puede cambiarla: ver Desviaciones).
- **Frontend:** pestaña **Calendario** en la ficha del curso (lista «Próximos» por día, chips «Próximos | Entregas», tarjeta con «Unirse», «Añadir», «Editar/Borrar», detalle en diálogo con `?evento=`), diálogo «Nuevo evento» con validación `zod` espejo del servidor, página **`/calendar`** de la institución con entrada en el menú, widget **«Próximos eventos»** en `CourseRail`.
- Fuera de la fase 1: recurrencia, vista de mes, RSVP, feed de suscripción, audiencia por cohorte y recorte de la portada.

## Desviaciones al implementar
| Tema | Plan o spec | Implementado | Motivo |
|---|---|---|---|
| Comprobación de permisos | Interfaz nueva en `access` | `access.Permissions.has(userId, capability)` reutilizada | Ya existía como interfaz pública de `PermissionService`. |
| Relleno de `event:manage` en V32 | `INSERT INTO role_capability` sin `node_id` | Incluye la columna `node_id` | El esquema real la exige. |
| `event:manage` en instituciones nuevas | `IdentityTenantInitializer` | `access/internal/DefaultRoles` vía `Capabilities.ALL` | El inicializador no concede capabilities; el rol MANAGER nuevo se siembra con `ALL`. |
| Visibilidad | `canSee(row, userId)` | `canSee(Row)` sobre el usuario actual | La firma ignoraba `userId` en la rama del editor; nadie evalúa a terceros (la audiencia usa matrícula + `isHiddenFor`). |
| Avisos tras el commit | `afterCommit` que publica directamente | `afterCommit` + transacción **`REQUIRES_NEW`** con `try/catch` | Un `publish` `REQUIRED` se une a la transacción terminada y su propio `afterCommit` (el correo de `event.cancelled`) nunca se dispara. |
| `V17MigrationTest` | Sin cambios | Cuenta solo las filas de su tenant | Conecta como superusuario (ignora RLS) y contaba los avisos que dejan las pruebas nuevas. |
| Rango con `courseId` | Excluía los eventos de institución | Los incluye si el curso es visible | La pestaña del curso y el widget deben mostrar también los de la institución. |
| Rango inválido | `VALIDATION` | `CALENDAR_RANGE_INVALID` → **400** | `VALIDATION` mapea a 422 y la spec pide 400. |
| Cuota de la portada | Aritmética propia en `EventUploadService` | `material.Materials.checkFileUpload` → `QuotaService` | Cuenta los bytes PENDING de 24 h y no duplica la lógica; el tope por archivo es el del material. |
| Vista previa de la portada | `URL.createObjectURL` | `data:` URL (`FileReader` abortable) | La CSP admite `img-src data:` pero no `blob:`. |
| Zona en la ficha | `useMe()` en el cliente | Prop `timezone` desde `page.tsx` (`requireSession`) | Sin parpadeo en UTC ni segunda petición a `/me`. |
| Presupuesto de `/tenant/courses/[id]` | Caber en la excepción de 310 KB | **319 KB** (256 inicial + 64 lazy); excepción a **325 KB**; el diálogo de crear/editar con `React.lazy` | El script cuenta todos los chunks `next/dynamic`: la pestaña (se monta al cargar con `?tab=calendar`) con su detalle y el widget del rail en el inicial. Con el diálogo de crear/editar también en `next/dynamic` medía 362 KB (`zod` ≈34 KB y el `Composer`); como solo se monta al pulsar «Nuevo evento» o «Editar», la REGLA del script permite `React.lazy` y deja de contar. |
| Aviso de zona `UTC` (revisión final, I1) | Aviso en la pestaña para todos los que tengan `UTC`, con enlace a `/profile` | Solo para quien tiene `users:manage` (`canEditProfile` desde las páginas); `/profile` muestra la zona de `/me` a todos | La zona solo se edita con `users:manage` (`PATCH /api/tenant/users/{id}`): a alumnos y docentes el aviso los mandaba a una página donde no pueden cambiarla. El autoservicio (`PATCH /api/tenant/me/preferences`) queda pendiente de decisión del usuario en [[backlog]]. |
| Mover un evento ya recordado (revisión final, I2) | Solo se rearmaba el recordatorio si el evento pasaba a más de 24 h | Si cambia `startsAt`, sigue en el futuro y el recordatorio ya salió, se limpia `reminder_sent_at` y la siguiente pasada reenvía `event.reminder` con la hora nueva | Sin aviso, quien recibió «Mañana: Clase — 10:00» llegaba tarde a una clase adelantada; no hay tipo `event.rescheduled` (la lista de tipos es cerrada en la fase 1). |

## Consecuencias
- **V32** añade `event`, el propósito `EVENT_COVER` en `asset_purpose_check` y la capability `event:manage` (con relleno para el rol MANAGER de cada institución existente). Despliegue en `docs/deploy.md` §26 (respaldo previo y ensayo de V32 sobre copia; variables `CALENDAR_*` opcionales).
- **La zona del usuario se aplica en toda la plataforma**: cualquier fecha que antes se veía en UTC o en la del navegador (material, entregas, avisos) se ve ahora en la de su perfil. Las cuentas con `UTC` por defecto que puedan editar su perfil verán el aviso de la pestaña.
- **Dependencia `assignment`/`forum` → `calendar`** (`AssignmentDeadlineSource` y `ForumDeadlineSource` implementan `calendar.DeadlineSource`); `calendar` solo conoce la interfaz y recibe la lista de fuentes, sin ciclo entre módulos (ModularityTest). Una fuente nueva de fechas límite se añade implementando la interfaz, no tocando `calendar`.
- **Presupuesto de bundle**: `/tenant/courses/[id]` queda en 319/325 KB, 9 KB sobre los 310 que tenía; las rutas de visitantes no cambian. El diálogo de crear/editar (≈43 KB con `zod`) se descarga al abrirlo (`React.lazy` + `Suspense` con `DialogLoading`). Recortarla (`ForumMarkdown` duplicado; métodos con MEMBERSHIP; preparación del vídeo) queda en [[backlog]].
- **El aviso de `UTC` solo lo ven los administradores** (`users:manage`); alumnos y docentes ven las horas en la zona que les fije un administrador y, mientras no exista el autoservicio, no pueden corregirla. Zona vacía o no IANA: `/me` responde `UTC`, el `PATCH` de usuario guarda `UTC` si viene en blanco y responde 422 si no es IANA; el frontend toma la zona solo de `getTimeZone()`.
- **El recordatorio se reenvía al mover un evento ya recordado** que sigue en el futuro (con el título «Mañana: …» del recordatorio normal, aunque sea el mismo día; ver [[backlog]]).
- Pruebas: `event-dialog.test.tsx` y `calendar-tab.test.tsx` llevan `testTimeout` de 20 s (bajo carga, o con la importación en frío del diálogo diferido, pasaban de 5 s). No se ha comprobado a ojo contra el backend real.
- Minors diferidos de las revisiones (backend, frontend, pruebas, docs), fase 2 (recurrencia) y fase 3 (vista de mes, RSVP, feed de suscripción, audiencia por cohorte, portada con recorte) en [[backlog]]. Estado en [[estado-actual]]; aprendizajes en [[aprendizajes]].
