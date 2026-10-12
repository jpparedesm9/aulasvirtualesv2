---
tipo: adr
estado: aceptada
fecha: 2026-10-12
tags: [decision, gamificacion, foro, insignias, eventos, notificaciones]
---

# ADR-0046 — Insignias privadas del foro, concedidas por eventos y en una cola acotada

## Contexto
El objetivo de producto es más participación en el foro académico ([[0042-motor-del-foro-por-espacio-y-actividad]]). Se añaden tres insignias fijas (`FIRST_PARTICIPATION`, `ON_TIME_5`, `ACCEPTED_ANSWER`) que ve solo su dueño; el docente ve cuáles tiene cada estudiante. El módulo nuevo `gamification` (migración V20) no puede crear un ciclo con `forum`, y el proyecto no tiene la tabla `event_publication` de Spring Modulith.

## Decisión
- **Eventos públicos del módulo origen, sin ciclo.** `forum` publica `ActivityPostPublished` y `AnswerAccepted` (paquete raíz `cloud.aulasvirtuales.lms.forum`); `gamification` los escucha y `forum` no depende de `gamification`. El informe de participación no cambia en el backend: la columna «Insignias» es una consulta aparte del frontend.
- **Sin `@TransactionalEventListener`.** No existe `event_publication`, así que un oyente transaccional haría fallar el commit del foro (mismo motivo que `MaterialService.onVideoStatusChanged`). El oyente es un `@EventListener` que registra una sincronización `afterCommit`; sin sincronización activa (trabajos, llamadas directas) concede de inmediato en una transacción nueva.
- **R2 — la concesión corre en una cola acotada, no en la hebra de la petición.** Dentro de `afterCommit` la conexión del foro sigue tomada, y la concesión (`REQUIRES_NEW`) pedía una segunda: con el pool de producción (8) una ráfaga de mensajes simultáneos podía dejar todas las conexiones en manos de hebras que esperan otra y parar la instancia ~30 s. `BadgeDispatcher` (al estilo de `MailDispatcher`, [[0036-envio-asincrono-acotado-sin-cola-duradera]]): 2 trabajadores sobre hilos virtuales, `ArrayBlockingQueue` de 1000, `AbortPolicy`; con la cola llena o al apagar descarta la tarea y lo registra (tipo de evento e id del mensaje, sin datos personales). La institución se captura al recibir el evento y se restablece en el trabajador. Un bloqueo asesor de Postgres por usuario (`pg_advisory_xact_lock`) serializa las concesiones de una misma persona (la cuenta de marcas «a tiempo»).
- **Se pierde el evento** si la cola se llena, si hay apagado con tareas pendientes o si la concesión falla; no hay reintento ni reconciliación (candidata en [[backlog]]).
- **Reglas.** Insignias **por persona dentro de la institución** (`UNIQUE (user_id, badge_code)`), nunca revocadas; `course_id`/`space_id` son referencias blandas (sin FK): borrar la actividad no quita la insignia. `activity_mark` guarda una fila por estudiante y actividad con `on_time` del **primer** mensaje; `ON_TIME_5` se concede con 5 o más marcas a tiempo. El umbral 5 es una constante de código (`BadgeAwarding.ON_TIME_TARGET`), no un ajuste. `first_post_at` es la **hora de la concesión**, no el `created_at` del mensaje.
- **Insignia y aviso en la misma transacción.** Cada concesión es `INSERT … ON CONFLICT DO NOTHING` y solo una fila nueva publica el aviso `gamification.badge-earned` (`IN_APP`, no obligatorio: en la campana por defecto; el estudiante puede optar por correo en sus preferencias). Un aviso que falla revierte la insignia **y la marca de actividad**: el progreso de «A tiempo» de esa actividad se pierde hasta que la persona participe de nuevo en ella.
- **Nombre fijado al conceder.** El aviso lleva el nombre de la insignia en el idioma del destinatario en ese momento (el render solo sustituye parámetros posicionales); el código va como dato estable.
- **Docentes y moderadores no ganan.** El foro no emite `ActivityPostPublished` cuando `ctx.canModerate()`, y `AcceptanceService` omite `AnswerAccepted` si el autor de la respuesta puede moderar (o no tiene cuenta); aceptarse a sí mismo tampoco cuenta.
- **Vista del docente.** `GET /courses/{id}/gamification/students` exige `forum:moderate` o `course:update` en el nodo del curso, **sin** `ForumAccess.requireView`: difiere a propósito del informe de participación (R10 de [[0044-informe-de-participacion-y-csv]]), de modo que quien edita el curso sin estar matriculado entra (200) y quien no tiene ninguna capability recibe 403. Devuelve solo ids y códigos (sin correos ni nombres), ordenados por el texto del id, con un máximo de **5 000** estudiantes y **truncado silencioso**.
- **Sin interfaz pública `Badges`:** ningún otro módulo lee insignias (YAGNI).
- **Respaldos.** `badge_award` y `activity_mark` están excluidas de los respaldos (`BackupFlowTest.excluded`): las insignias no se restauran. Decisión de producto, coherente con las tablas del foro, que tampoco se respaldan.

## Consecuencias
- Un reinicio o un pico que desborde la cola deja a alguien sin una insignia que merecía; no se detecta. Mitigación futura: trabajo de reconciliación que recalcule desde el foro.
- Quien tiene más de 5 000 estudiantes matriculados no ve a los que sobran en la vista del docente.
- Otras clases de prueba que publican esos eventos no esperan a la cola: una concesión tardía podría afectar a pruebas que cuentan filas globales (se vigiló en la verificación final).
- El umbral de «A tiempo» solo cambia con una versión nueva.

Spec: `docs/superpowers/specs/2026-10-12-gamificacion-diseno.md` (§13 enmiendas). Plan: `docs/superpowers/plans/2026-10-12-gamificacion.md`.
Relacionado: [[0042-motor-del-foro-por-espacio-y-actividad]], [[0044-informe-de-participacion-y-csv]], [[0036-envio-asincrono-acotado-sin-cola-duradera]], [[0037-aviso-persistido-correo-derivado]]
