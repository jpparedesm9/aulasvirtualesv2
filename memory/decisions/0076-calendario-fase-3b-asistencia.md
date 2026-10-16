---
tipo: adr
estado: aceptada
fecha: 2026-10-16
tags: [decision, calendario, asistencia, backend, frontend]
---

# ADR-0076 — Calendario, fase 3B: asistencia «Asistiré» / «No asistiré» por ocurrencia

## Contexto
La fase 3 del calendario (spec `docs/superpowers/specs/2026-10-16-calendario-fase-3-diseno.md`, §3B) se dividió en cuatro subproyectos; el 3A (vista de mes y recorte de portada) está en [[0075-calendario-fase-3a-vista-de-mes-y-recorte]] y este ADR recoge el **3B**: que quien ve un evento diga si va o no, y que el docente vea cuántos van. Parte del calendario de eventos ([[0072-calendario-de-eventos-fase-1]]) y de las series ([[0074-calendario-fase-2-eventos-que-se-repiten]]), cuyas ocurrencias son filas normales de `event`: la respuesta es **por ocurrencia**.

El plan `docs/superpowers/plans/2026-10-16-calendario-fase-3b-asistencia.md` lo dividió en 6 tareas (5 de código y esta de documentación), ejecutadas con subagentes en la rama `feat/calendario-fase-3b` (base `main` `104cc364`; commits `d9bcb2c` V34, RLS y respaldo; `056a52d` `AttendanceStore` y `attendance` en `EventView`; `cbba593` servicio, API y `EVENT_ATTENDANCE_CLOSED`; `c4ca191` botones en tarjeta y detalle; `0f4b2a7` lista de asistentes diferida; más el de documentación). La rama está **implementada, sin fusionar ni desplegar**: falta la revisión final de la rama, la fusión y el despliegue de `docs/deploy.md` §29.

## Decisión
- **Respuestas y reglas.** `GOING` o `NOT_GOING`; sin «Tal vez», cupo ni lista de espera. Se puede cambiar o retirar. Responde quien **ve** el evento **y** es de su audiencia (de curso: matrícula vigente y curso no oculto para él; de institución: cualquier usuario de la institución). Solo mientras el evento no haya terminado (`now < endsAt`): después, responder o retirar da **422 `EVENT_ATTENDANCE_CLOSED`**, también en el instante exacto del fin. Todos ven los totales; solo quien puede editar el evento ve la lista y cuántos de la audiencia no han respondido. Responder **no avisa** a nadie.
- **V34 `event_attendance`** (`tenant_id`, `event_id`, `user_id`, `status`, `responded_at`; PK `(event_id, user_id)`; CHECK `event_attendance_status_ck`; índices `event_attendance_tenant_idx` y `event_attendance_user_idx`) con RLS `ENABLE` + `FORCE` y la política `tenant_isolation`, como el resto de tablas del calendario. **Las tres FK cascadan** (`ON DELETE CASCADE`): borrar el evento o la ocurrencia, el usuario o la institución borra sus respuestas, sin trabajo extra en los borrados existentes. La tabla entra en el **respaldo por institución tras `event`** (sin él la FK no se podría restaurar). Migración aditiva: no toca filas existentes y el código anterior no la lee.
- **Un agregado por lista, no una consulta por evento.** `AttendanceStore.summaries` calcula en **una sola consulta** (`count(*) FILTER (WHERE status = …)` por estado y `max(status) FILTER (WHERE user_id = :me)` para la respuesta propia, agrupado por evento, con `event_id IN (...)`) los totales y la respuesta propia de todos los eventos de `/calendar`, `upcoming` o la lista de un curso. La audiencia de cada curso (matrícula y curso oculto) se **memoriza por curso dentro de la petición**, así que `canRespond` no cuesta una consulta por evento. Un `EventView` suelto (detalle, `PATCH`, creación) pasa por la misma ruta (`views(List.of(e))`) y añade esa consulta de agregado una vez.
- **API.** `PUT /api/tenant/events/{id}/attendance?scope=THIS|ALL` con `{ "status": "GOING" | "NOT_GOING" }`, `DELETE` del mismo recurso, y `GET /api/tenant/events/{id}/attendees` (solo editores) → `{ going: [{id, name}], notGoing: [...], noResponse: n }`. `EventView.attendance` es `{ going, notGoing, mine, canRespond }`. `scope=ALL` escribe la misma respuesta en la ocurrencia y en todas las siguientes de la serie que aún no hayan terminado (incluidas las desprendidas; las anteriores no cambian). Orden de las comprobaciones: 404, 403, 422.
- **Frontend.** Botones de alternancia «Asistiré» / «No asistiré» (`aria-pressed`) con los totales, en la tarjeta y en el detalle; en una serie, la casilla «También para las siguientes de la serie» manda `scope=ALL`. El detalle ofrece a los editores «Ver asistentes», y la lista (`AttendeesPanel`) es un `React.lazy` que se monta **solo al pulsar el botón**, así que no cuenta en el presupuesto (REGLA de `frontend/scripts/check-bundle.mjs`, ver [[aprendizajes]]).
- **Presupuesto.** `/tenant/courses/[id]` queda en **314 KB** (256 inicial + 57/58 diferidos) frente a la excepción de **315 KB**; eran 313 KB antes de 3B. Los botones de asistencia de la tarjeta gastaron 1 KB del margen; la lista de asistentes, al ir con `React.lazy`, no gasta nada.

## Desviaciones frente a la spec
Salieron de los rulings del controlador antes de ejecutar (R1–R6); cada una con su coste si resulta incorrecta:

| Tema | Spec | Decidido | Motivo y coste si es incorrecto |
|---|---|---|---|
| R1 — 404 frente a 403 | «403 a quien no ve el evento» | **404** a quien no ve el evento (o no existe) y **403** a quien lo ve pero no es de la audiencia (p. ej. un administrador que edita el curso sin estar matriculado) | La plataforma da 404 en `EventService.require` (GET, PATCH, `.ics`) para no revelar que el evento existe. Coste: cambiar un código de estado en un sitio. |
| R2 — `canRespond` | `attendance: { going, notGoing, mine }` | Se añade **`canRespond`** (es de la audiencia y el evento no terminó) | Sin él el frontend pintaría botones que dan 403 (editor no matriculado) o 422 (evento terminado). Coste: un campo de más en la respuesta. |
| R3 — `scope` en `DELETE` | «`DELETE` del mismo recurso» | `?scope=THIS\|ALL` también al retirar, por defecto `THIS` | Simétrico con `PUT`: quien marcó «Asistiré» para toda la serie puede retirarlo de una vez. Coste: ninguno relevante. |
| R4 — regenerar pierde respuestas | Sin especificar | Editar «Todos» cambiando el día, la regla o la zona **regenera** la serie (borra las ocurrencias futuras y crea otras con ids nuevos): sus respuestas se pierden por la cascada; la ocurrencia editada conserva las suyas. Cambiar solo la hora o el contenido («desplazar») conserva ids y respuestas | Una regeneración son clases nuevas en otros días. Coste: los alumnos vuelven a responder tras un cambio de día de la serie. |
| R5 — totales | Sin especificar | Los totales cuentan **todas las respuestas guardadas**, también las de quien después dejó el curso; `noResponse` cuenta solo a la audiencia actual que no respondió y nunca es negativo | Evita que un total baje al desmatricular a alguien. Coste: un total puede incluir a quien ya no está en el curso. |
| R6 — nada que pintar | Sin especificar | Sin respuestas y sin poder responder, **no se pinta nada** (ni «0 asistirán») | La tarjeta no se llena de ceros. Coste: ninguno. |

Además, en la ejecución: la consulta del plan para comprobar las tres cascadas (`confrelid::regclass::text || ':' || confdeltype`) **falla en PostgreSQL** («operator is not unique: text || char»); la prueba usa `confdeltype::text` y el plan quedó corregido. Y la Tarea 4 tocó también `frontend/src/lib/calendar/links.test.ts` (el valor por defecto de `attendance` en sus eventos de prueba).

Los menores que las revisiones por tarea dejaron aplazados están en [[backlog]] (sección «Calendario fase 3B»).

## Consecuencias
- **Con migración (V34), a diferencia del 3A:** el despliegue es backend primero (Flyway 33 → 34) y Workers después (`docs/deploy.md` §29). Revertir solo el código es seguro (el código anterior no lee la tabla); revertir el esquema solo si `event_attendance` está vacía.
- **Presupuesto de bundle casi agotado:** `/tenant/courses/[id]` en **314 KB** frente a **315 KB**: queda **1 KB de margen**. Cualquier cambio posterior que sume algo montado al cargar la ruta tendrá que recortar o diferir antes de subir la excepción. Ver [[backlog]].
- **Evento borrado entre la comprobación y la escritura:** el `upsert` choca con la FK y la API responde **409 CONFLICT** (el mapeo existente de `ProblemAdvice`), no 404. Es una carrera de milisegundos y se acepta.
- **Regenerar una serie reinicia las respuestas de las ocurrencias regeneradas** (R4): conviene que el diálogo de edición de «Todos» lo deje claro si se vuelve a tocar.
- **Sin avisos:** responder no genera notificación; si se quisiera avisar al docente, es un cambio aparte (el catálogo de avisos del calendario está en [[0072-calendario-de-eventos-fase-1]]).
- **Pruebas, todas en verde:** backend completo 2472 pruebas, 0 fallos (tras la Tarea 3); frontend vitest 299 archivos / 3498 pruebas, `tsc` y lint limpios, y `pnpm build` con «✔ Presupuesto OK». **Pendiente:** revisión final de la rama, fusión, despliegue y el humo de `docs/deploy.md` §29.3.
- Estado en [[estado-actual]]; pendientes en [[backlog]]; aprendizajes en [[aprendizajes]]. Siguientes subproyectos de la fase 3: 3C audiencia por cohorte (V35), 3D feed `.ics` (V36).
