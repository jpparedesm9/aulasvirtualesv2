---
tipo: adr
estado: aceptada
fecha: 2026-10-16
tags: [decision, calendario, cohortes, audiencia, backend, frontend]
---

# ADR-0077 — Calendario, fase 3C: eventos limitados a una cohorte

## Contexto
La fase 3 del calendario (spec `docs/superpowers/specs/2026-10-16-calendario-fase-3-diseno.md`, §3C) se dividió en cuatro subproyectos; el 3A (vista de mes y recorte) está en [[0075-calendario-fase-3a-vista-de-mes-y-recorte]], el 3B (asistencia) en [[0076-calendario-fase-3b-asistencia]] y este ADR recoge el **3C**: que un evento, o una serie, se pueda dirigir a **una cohorte** de la institución (las de V9: `cohort`, `cohort_member`) en vez de a todo su ámbito. Parte del calendario de eventos ([[0072-calendario-de-eventos-fase-1]]) y de las series ([[0074-calendario-fase-2-eventos-que-se-repiten]]).

El plan `docs/superpowers/plans/2026-10-16-calendario-fase-3c-cohorte.md` lo dividió en 7 tareas (6 de código y esta de documentación), ejecutadas con subagentes en la rama `feat/calendario-fase-3c` (base `main` `756557df`): `6e8bc163` arreglo previo de `EventAudience` (R6), `a2680c4e` V35 e interfaz pública `Cohorts`, `5da28c27` escritura de la cohorte (crear, editar, series), `EventCohorts`, `GET /api/tenant/calendar/cohorts` y `EVENT_COHORT_INVALID`, `cdbe6a4e` predicado único de audiencia (`EventAudience.includes` y `Viewer`) y listas, avisos y asistencia filtrados, `f7f4914f` tipos, cliente y etiqueta «Solo para {nombre}», `16981ddb` selector «Para: Todo el curso / Una cohorte» en el diálogo, más el de documentación. **Sin fusionar ni desplegar** (ver `docs/deploy.md` §30).

## Decisión
- **Quién ve un evento con cohorte.** Evento de curso con cohorte → los miembros con matrícula vigente del curso **que además son de la cohorte**; evento de institución con cohorte → los miembros de la cohorte; **quien puede editar el evento lo ve siempre**. Sin cohorte, como hasta ahora (todo el curso o toda la institución). La audiencia se calcula **al consultar**: entrar o salir de la cohorte cambia lo que se ve al momento; los avisos ya enviados no se retiran.
- **V35** (`V35__event_cohort.sql`, aditiva): `event.cohort_id` y `event_series.cohort_id`, `uuid` nulable, FK a `cohort(id)` con **`ON DELETE SET NULL`**, e índices parciales `event_cohort_idx` y `event_series_cohort_idx` (`WHERE cohort_id IS NOT NULL`). No toca filas: todas quedan sin cohorte. En el respaldo por institución las cohortes (orden 60, `EnrollmentBackupContributor`) entran antes que las series y los eventos (orden 80), así que la FK se restaura sin cambiar el contribuidor.
- **Borrar la cohorte no borra eventos:** `cohort_id` pasa a nulo y el evento (y su serie) vuelve a verse en todo su ámbito; una ocurrencia regenerada después nace sin cohorte. Es una decisión aceptada: **la cohorte acota relevancia, no es un permiso de confidencialidad**. Riesgo documentado: si una institución usara las cohortes como límite de confidencialidad (p. ej. un evento «solo directivos»), borrar la cohorte lo abriría a todo el curso; en ese caso habría que cambiar la FK a `ON DELETE CASCADE` (se borra el evento) o bloquear el borrado de cohortes con eventos. Hoy no hay ese uso y la spec elige el comportamiento más seguro para los datos (no perder el evento).
- **`Cohorts`** (interfaz pública del módulo de matrícula, para no leer sus tablas desde el calendario): `find`, `all()` (todas las cohortes de la institución), `withAnyMember(userIds)` (cohortes con al menos uno de esos usuarios como miembro: el filtro por curso lo hace quien llama, pasando los matriculados), `cohortIdsOf(userId)`, `memberIds(cohortId)` y `names(ids)` (nombres por lote).
- **Un único predicado de audiencia.** `EventAudience.includes(evento, viewer)` decide quién es audiencia y **todos lo usan**: `canSee`, el calendario y los próximos eventos, la lista de un curso, la audiencia de los avisos (creado, recordatorio, cancelado: `recipients`), `canRespond` y la lista de asistentes de 3B y el `.ics`. `recipients` aplica el mismo criterio en lote (miembros de la cohorte ∩ matriculados). Una sola definición evita que un sitio olvide la cohorte y filtre un evento a quien no debe.
- **Cohortes elegibles.** `GET /api/tenant/calendar/cohorts?courseId=` devuelve `{id, name}` de las cohortes que el docente puede elegir: en un curso, las que tienen **al menos un miembro matriculado** en él; en la institución, todas. El docente no necesita `cohort:view`.
- **Escritura y validación.** `audience: { cohortId }` en el cuerpo de crear y editar (`null` quita la cohorte). El servidor valida (`EventCohorts`): la cohorte debe existir en la institución (la RLS oculta las ajenas) y, en un evento de curso, ser elegible; si no, **422 `EVENT_COHORT_INVALID`**. En una serie la cohorte vive en la serie y se copia a las ocurrencias; cambiarla con «Todos» es un cambio de contenido y **no regenera** la serie.
- **Frontend.** El diálogo ofrece «Para: Todo el curso / Una cohorte» (o toda la institución) con las cohortes elegibles, y la tarjeta y el detalle llevan la etiqueta «Solo para {nombre}». El selector es un `React.lazy` (no cuenta en el presupuesto); la etiqueta de la tarjeta sí.

## Rulings del controlador (R1–R7), con su coste si resultan incorrectos
| Ruling | Decidido | Coste si es incorrecto |
|---|---|---|
| R1 | La cohorte de una ocurrencia de serie solo se cambia con «Todos». `scope=THIS` con `audience` ⇒ 422 `EVENT_SCOPE_INVALID`. El diálogo deshabilita el selector con «Solo este evento», igual que «Repetir». | Una ocurrencia suelta no puede tener otra cohorte (se crea un evento aparte). |
| R2 | «Todos» aplica la cohorte a la serie y a **todas las ocurrencias futuras, también las desprendidas**; las pasadas conservan la suya. | Una desprendida futura cambia de audiencia junto con la serie. |
| R3 | El servidor valida la cohorte al crear o cambiarla (existe en la institución y, en curso, es elegible): 422 `EVENT_COHORT_INVALID`. Una cohorte que no cambia en un `PATCH` no se revalida. | Un 422 más estricto que la spec; un evento puede conservar una cohorte que dejó de ser elegible. |
| R4 | Quien edita y no es de la cohorte **ve** el evento pero **no es su audiencia**: no recibe avisos, no ve botones de asistencia (`canRespond` false) y no cuenta en «sin responder». | El docente fuera de la cohorte no recibe el recordatorio. |
| R5 | Permisos de las elegibles: con `courseId`, los de crear en el curso (404 si no lo ve, 403 si no lo edita); sin `courseId`, `event:manage` (403). | Un código de estado en un sitio. |
| R6 | Arreglo previo: `Courses.isHidden(courseId)` (curso oculto estructuralmente, sin mirar permisos) y `recipients` solo comprueba `isHiddenFor` por usuario cuando el curso está oculto. Cerró el pendiente «Antes de 3C» de 3B. | Ninguno funcional (mismo resultado, menos consultas). |
| R7 | Las cohortes del usuario se cargan **una vez por petición** (un `Viewer` con su id y sus cohortes); el nombre de la cohorte de cada evento sale de una consulta por lista. | Una consulta más por petición. |

## Decisiones tomadas durante la ejecución (además de R1–R7)
- **Un `Viewer` por petición:** `CalendarQueryService` lo calcula una vez y lo pasa a `EventService.views(rows, viewer)`; `views(rows)` sin `Viewer` lo calcula él (petición de un evento). Así una lista hace una sola consulta de cohortes del usuario (lo exige la prueba `listsDoNotQueryCohortsPerEvent`).
- **Regenerar una serie sin `audience`** da a las nuevas ocurrencias la cohorte **de la serie** (una ocurrencia pasada editada puede tener una más antigua; arreglo arrastrado de la Tarea 4). Una cohorte pedida igual a la de la serie no se revalida.
- **Excepción a «las pasadas conservan la suya»:** con «Todos», la ocurrencia que se edita recibe la cohorte nueva aunque esté en el pasado (lo manda el plan).
- **`.ics?scope=ALL`** descarta las ocurrencias futuras que el usuario no puede ver (una pasada puede conservar una cohorte antigua).
- **Elegibilidad con una lista `IN` de todos los matriculados:** vale para cursos normales; un curso con decenas de miles de matrículas chocaría con el límite de parámetros de PostgreSQL. Aplazado (ruling previo) y anotado en [[backlog]].
- **El diálogo nunca manda `audience` con «Solo este evento»** en una serie, y al **crear** siempre lo manda (`{cohortId: null}` para «Todo el curso»).

## Consecuencias
- **Con migración (V35), como 3B:** el despliegue es backend primero (Flyway 34 → 35) y Workers después (`docs/deploy.md` §30). Revertir solo el código es seguro (el código anterior no lee `cohort_id`), pero los eventos con cohorte volverían a verse en todo su ámbito mientras tanto; el esquema solo se revierte si ninguna fila tiene `cohort_id`.
- **Confidencialidad:** ver el riesgo arriba; la cohorte no es un permiso.
- **Coste de lectura:** el filtrado de las listas hace consultas por evento (curso, oculto, matrícula) para quien no edita; los menores aplazados proponen memorizarlas por (curso, cohorte). Ver [[backlog]] (sección «Calendario fase 3C»).
- **Asistencia con cohorte vieja:** `scope=ALL` de la asistencia aún no filtra los destinos por audiencia (una ocurrencia en curso con cohorte antigua podría escribir respuestas en futuras que ya no ve); pendiente barato en [[backlog]].
- **Presupuesto:** `/tenant/courses/[id]` queda en **314 KB** frente a la excepción de **315 KB**, sin cambio por 3C (el diálogo es `React.lazy`; la etiqueta de la tarjeta cabe en el margen). El margen sigue en 1 KB.
- **Pruebas, todas en verde:** backend completo 2506 pruebas, 0 fallos (medido en la Tarea 4; tras un último ajuste solo de calendario, las clases de calendario siguen en verde); frontend vitest 299 archivos / 3516 pruebas, `tsc` y lint limpios, y `pnpm build` con «✔ Presupuesto OK» y `/tenant/courses/[id]` en **314 KB** frente a 315. **Pendiente:** revisión final de la rama, fusión, despliegue y el humo de `docs/deploy.md` §30.3.
- Estado en [[estado-actual]]; pendientes en [[backlog]]; aprendizajes en [[aprendizajes]]. Siguiente subproyecto de la fase 3: 3D feed `.ics` (V36).
