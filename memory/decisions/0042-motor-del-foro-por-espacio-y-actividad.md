---
tipo: adr
estado: aceptada
fecha: 2026-10-12
tags: [decision, foro, actividad, material, politicas, avisos]
---

# ADR-0042 — El foro como actividad del curso: el mismo motor, parametrizado por espacio

## Contexto
La comunidad ([[0039-foro-motor-con-espacios]]) es un muro libre. La educación formal pide un foro **dentro del material**, con consigna, reglas de participación, plazos, respuesta aceptada y avisos de plazo. Los módulos de calificación y de finalización no existen todavía.

## Decisión
- **Un espacio por actividad.** `forum_space.kind` admite `WALL` y `ACTIVITY`; el `UNIQUE(course_id)` pasa a un índice único parcial `WHERE kind = 'WALL'` (un muro por curso, varias actividades). La configuración vive en `forum_activity` (1:1 con el espacio, `item_id` único) con consigna, política, `accept_answers`, `due_at`, `close_at` y las marcas de aviso. `course_item.kind` admite `FORUM` (V19 hace `DROP/ADD` de `course_item_kind_check` y de `course_item_kind_ck`: un `FORUM` no lleva página, archivo, enlace ni vídeo). Material reutiliza orden, borrador/programado/publicado y borrado; `material` no importa nada de `forum`.
- **Rutas duales con `SpaceRef`.** Todo el motor acepta un `spaceId`: las rutas del muro no cambian (resuelven el espacio `WALL`) y las de actividad cuelgan de `/forum/spaces/{spaceId}/…`. Un `spaceId` nulo se rechaza (el muro solo se pide con `SpaceRef.wall()`, R8) y uno ajeno al curso responde 404. `ForumAccess` primero llama a `materials.canView(courseId)` y luego a `activityItem(...)`; un ítem ausente o no visible es 404 para quien no edita (R6); nunca se captura la `DomainException` (riesgo de transacción marcada de solo retroceso).
- **Creación y borrado atómicos.** `POST /forum/activities` crea ítem, espacio, actividad y, según la política, el tema semilla en una sola transacción. Borrar el ítem dispara `ItemDeleted` y el módulo borra el espacio, con `Assets.delete` de los adjuntos de ese espacio antes de la cascada (R9: no queda un espacio `ACTIVITY` huérfano, y `ForumNotifier` degrada con aviso en el log en vez de lanzar si falta la fila de actividad). Un espacio `ACTIVITY` cuyo ítem no es visible es invisible para los estudiantes (`ActivitySpaceVisibility`, R2).
- **`close_at` es solo lectura, `due_at` solo marca.** Exactamente en `close_at` el espacio ya es solo lectura (409 `FORUM_READ_ONLY`; ocultar y resolver siguen permitidos). `reopened_at` reabre **únicamente** el solo lectura por fin de curso y **no anula `close_at`**. `due_at` no bloquea nada: un mensaje es «tarde» si `created_at > due_at` (estricto).
- **Políticas** (`SpacePolicy`, una estrategia por política): `OPEN` como el muro; `SINGLE_DEBATE` con tema semilla (título del ítem, cuerpo la consigna) donde los estudiantes solo responden; `ONE_PER_STUDENT` con un tema no semilla por estudiante, protegido por un bloqueo asesor por espacio y autor (`pg_advisory_xact_lock`): un tema propio **oculto sigue contando** y **borrar el propio libera el cupo**; `RESPOND_FIRST` con semilla y filtro de lectura ([[0043-responde-primero-filtro-de-lectura]]). La política solo cambia mientras no hay mensajes (si no, 409 `FORUM_POLICY`).
- **Respuesta aceptada.** Con `accept_answers`, la marca la ponen el autor del tema o un moderador; una por tema (índice único parcial), marcar otra **reemplaza**; quitarla (`DELETE`) exige también `accept_answers`. Son **solo marcas**: no se reordena el hilo (la spec no lo pedía). Una lápida limpia la aceptación.
- **Avisos** (SPI de notificaciones): `forum.due-reminder` (`ALL`, 24 h antes de `due_at`, a los matriculados sin participación), `forum.activity-closed` (`IN_APP`, al llegar `close_at`) y `forum.answer-accepted` (`IN_APP`, al autor de la respuesta, no si se la acepta a sí mismo; lo registra y publica T11, R5). Un trabajo por institución cada 15 min (`app.forum.activity-tick`, `PT15M`) toma cada aviso con un `UPDATE … SET …_at = now() WHERE …_at IS NULL` atómico (claim) y publica en la misma transacción: idempotente sin ShedLock, tolerante a que dos instancias coincidan. **R11:** si al llegar `close_at` la actividad no está visible (despublicada o aún borrador), el aviso de cierre se reclama **en silencio** para que una publicación posterior no lo dispare. Editar `due_at` **no reinicia** `reminder_sent_at`.
- **Fuera de alcance:** calificación, finalización y grupos (la participación por estudiante queda lista para engancharlos), rúbricas, plagio, aviso al publicar la actividad, edición con historial y la IA del proyecto 4.

## Consecuencias
- El refactor por espacio (~20 puntos de `ForumAccess`) lo cubre la suite del muro más las pruebas de aislamiento muro/actividad.
- `PUT /forum/activities/{spaceId}` mezcla campos parciales con fechas reemplazadas: un cuerpo sin fechas las borra, así que el frontend envía siempre ambas.
- Un rol personalizado con `course:update` y sin permisos de foro puede ver fallar tarde la creación con 404.
- El título del tema semilla queda desfasado si se renombra el ítem por las rutas de material.
- `ActivityViews` (estado `UPCOMING`) reimplementa parte de la regla de visibilidad de material; candidato a un campo `liveForStudents` calculado por `material`.
- **Respaldo parcial:** el ítem `FORUM` entra en el respaldo (el material respalda `course_item` de todos los tipos), pero `forum_activity` y `forum_space` no (como la comunidad). Tras restaurar, el ítem reaparece pero la actividad no: `by-item` da 404 y no se puede recrear sobre ese ítem; hay que borrar el ítem huérfano y crear una actividad nueva. Incluir la actividad en el respaldo queda como decisión de producto en [[backlog]]. Corregido en la ola final de invariantes ([[0045-invariantes-del-ciclo-de-vida-de-la-actividad]]).

Spec: `docs/superpowers/specs/2026-10-12-foro-academico-diseno.md` (D1–D8, §3–§7, §14). Plan: `docs/superpowers/plans/2026-10-12-foro-academico.md`.
Relacionado: [[0039-foro-motor-con-espacios]], [[0041-moderacion-posterior]], [[0026-modelo-material-curso]], [[0037-aviso-persistido-correo-derivado]], [[0043-responde-primero-filtro-de-lectura]], [[0044-informe-de-participacion-y-csv]]
