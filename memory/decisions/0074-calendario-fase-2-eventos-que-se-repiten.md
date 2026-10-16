---
tipo: adr
estado: aceptada
fecha: 2026-10-15
tags: [decision, calendario, recurrencia, backend, frontend]
---

# ADR-0074 — Calendario, fase 2: eventos que se repiten (series materializadas, alcance «solo este» o «toda la serie»)

## Contexto
La fase 1 ([[0072-calendario-de-eventos-fase-1]]) creaba eventos sueltos: una clase semanal de un cuatrimestre eran 30 eventos a mano. La spec `docs/superpowers/specs/2026-10-15-calendario-fase-2-recurrencia-diseno.md` (aprobada por el usuario el 2026-10-15) acotó la fase 2 y el plan `docs/superpowers/plans/2026-10-15-calendario-fase-2-recurrencia.md` la dividió en 10 tareas (6 de backend, de la migración V33 al borrado con alcance y el `.ics` de la serie; 3 de frontend; y esta de documentación), ejecutadas con subagentes en la rama `feat/calendario-fase-2-recurrencia` (commits `255d7f45..816c93df` más el de documentación). El análisis partió de los eventos recurrentes de Skool y de un subconjunto de la `RRULE` de RFC 5545.

## Decisión
Se mantiene lo que decidió la spec:
- **Ocurrencias materializadas.** Tabla nueva `event_series` (Flyway **V33**) con la regla y una fila normal de `event` por ocurrencia, ligada con `series_id`. Todo lo de la fase 1 (rango, recordatorio, `.ics`, `?evento=`, widget, respaldo) sigue funcionando por ocurrencia. Se descartan la expansión virtual de una `RRULE` (rehacer recordatorio, `.ics`, enlaces y vistas) y un horizonte móvil (job extra).
- **Reglas:** `DAILY`, `WEEKLY` (días elegidos, al menos uno) y `MONTHLY` (mismo día del mes; los meses sin ese día se saltan, como en RFC 5545), intervalo 1–4. Fin obligatorio: `until` (día local inclusivo) o `count`; tope de 100 ocurrencias y de 366 días. Sin anual, sin «el segundo martes», sin series infinitas.
- **Hora de pared:** cada ocurrencia conserva la hora local en la zona del evento (`ZonedDateTime`); una hora inexistente en el salto de verano se corre hacia delante.
- **Alcance:** `scope=THIS` (por defecto) o `scope=ALL`, en `PATCH` y `DELETE` de `/api/tenant/events/{id}`; sin «este y los siguientes». `THIS` edita la fila y la **desprende** (`detached`); no cambia la regla (422 `EVENT_SCOPE_INVALID`). `ALL` toca solo las futuras no desprendidas (`starts_at >= ahora`): si cambia solo la hora, cada futura pasa a esa hora de pared en su día y conserva su id; si cambia el día, la zona o la regla, el evento editado es el nuevo ancla y la regeneración se aplica **desde él** (las anteriores se quedan; ver F5 más abajo). Un `PATCH` con `ALL` y `recurrence` sobre un evento suelto lo convierte en la primera ocurrencia.
- **Borrado:** `THIS` borra la fila y guarda su día en `excluded_dates` para que una regeneración no lo resucite; `ALL` borra las futuras y, si quedan pasadas, conserva la serie como historia con `until_date` = día local de la última que queda; si no, la borra.
- **Avisos:** crear una serie avisa **una vez** (`event.created` de la primera ocurrencia, con «se repite …»); el recordatorio de 24 h sigue por ocurrencia; borrar una ocurrencia futura avisa `event.cancelled` de ella y borrar la serie, una vez; editar no avisa.
- **`.ics`:** el de una ocurrencia no cambia; `GET /api/tenant/events/{id}.ics?scope=ALL` devuelve todas las futuras, un `VEVENT` con su `UID` por cada una, sin `RRULE` ni `EXDATE`.
- **`EventView`:** `series: { id, freq, interval, weekdays, until, count, startDate } | null` y `detached`. Errores 422 nuevos `EVENT_RECURRENCE_INVALID` y `EVENT_SCOPE_INVALID`.
- **Concurrencia:** las ediciones de toda la serie y la generación bloquean la fila de `event_series` (`SELECT … FOR UPDATE`); `UNIQUE (series_id, series_date)` es la red de seguridad.
- **Respaldo:** `event_series` entra antes que `event`, por la clave foránea.
- **Frontend:** bloque «Repetir» en el diálogo (frecuencia, intervalo, chips de días con el del inicio fijo, fin «el [fecha]» o «tras [N] veces», frase de resumen), elección de alcance al editar y al borrar (sin el número de ocurrencias futuras: ver M6), icono y resumen en tarjeta y detalle, «Añadir la serie (.ics)»; textos en español e inglés; el diálogo sigue con `React.lazy`.

**Las dos precisiones de esta fase**, decididas al escribir el plan y llevadas a la spec:
1. **El hueco se identifica por el día local.** `event.series_date date` y `event_series.excluded_dates date[]` guardan el día en la zona de la serie, no un instante. Así cambiar la hora de toda la serie no descuadra los huecos ni los días borrados (con instantes habría que reescribir `excluded_dates` en cada desplazamiento). Coste si es incorrecto: una V34 para cambiar el tipo de columna.
2. **«Tras N veces» cuenta desde el ancla al regenerar.** Al regenerar desde una ocurrencia intermedia con una regla nueva, `count` cuenta desde ella (incluidos los huecos borrados), y el diálogo lo dice («tras N veces a partir de este evento») y lo precarga con las que quedan. Sin regla nueva (solo cambian el día o la zona), `count` se reescala para conservar el total planificado (F4).

## Desviaciones y decisiones durante la ejecución
Cada una salió de una tarea concreta, con su coste si resulta incorrecta, y está en el registro de la ejecución:

| Tema | Plan o spec | Decidido | Motivo y coste si es incorrecto |
|---|---|---|---|
| Pruebas de aviso de T4 y T6 | Descritas en prosa («copiar la lectura de campana de `EventFlowTest`») | El implementador deja aserciones reales | El plan no conoce el formato de la campana; si falla, la revisión lo marca y entra en el bucle. |
| Ayudantes de prueba de T7–T9 | Nombres orientativos | Se usan los del archivo existente | Ninguno de diseño. |
| `count` pasado de 366 días (T2) | El plan recortaba la ventana a inicio + 366 días también con `count` | **422** `EVENT_RECURRENCE_INVALID`, sin recorte silencioso | La spec dice «Más de 100 ocurrencias o un fin a más de 366 días ⇒ 422». Se comprueba la fecha de la `count`-ésima ocurrencia. Coste: series largas por `count` que antes se habrían recortado ahora se rechazan. |
| Día de inicio de la regla semanal (T2) | El generador añadía el día del ancla | `Recurrence.withStartDay(LocalDate)` lo fija **en la regla guardada** (semanal: añade el día; resto: identidad); T4 persiste `rule.withStartDay(día ancla)` al crear y T5 al convertir y al regenerar | Sin ello, regenerar desde un jueves una regla `{TH}` creada en martes borraba los martes. Coste: mover el día de toda la serie añade el día nuevo a los de la regla en lugar de sustituir el viejo. |
| Semanal sin días (T4/T5) | `withStartDay` normalizaba y ocultaba el caso | Comprobar WEEKLY con al menos un día **antes** de `withStartDay` (crear y `ALL`), con prueba de 422 al crear | La spec exige 422. Ninguno. |
| Regenerar desde una ocurrencia intermedia (T5) — **sustituido por F5** | La spec: «se generan de nuevo desde el evento editado» | ~~También se borran las futuras **anteriores** a ella~~; desde la revisión final, la regeneración se aplica desde la editada y las anteriores se quedan | El coste del Ruling original (un docente que edita «todos» desde una clase lejana perdía las clases intermedias) fue el hallazgo F5. |
| Orden al regenerar (T5, ronda 1) | Escribir el ancla movido y borrar las futuras | `deleteFutureOfSeries(keepId = editada)` **antes** de escribir la fila editada; si el día ancla nuevo ya lo ocupa una fila que se queda (desprendida o pasada) ⇒ **409** `CONFLICT`, no 500 | El orden del brief violaba el `UNIQUE (series_id, series_date)` (no diferible); `ProblemAdvice` lo muestra como 409. Coste: el docente debe borrar o mover antes esa ocurrencia. |
| Borrado con alcance (T5/T6) | — | `lockForUpdate` de la serie también con `THIS` | Para que un borrado concurrente no aborte una edición `ALL` con un 404 engañoso. Ninguno. |
| Borrar un evento pasado (T6) | La fase 1 avisaba `event.cancelled` siempre | Ya **no avisa** si la ocurrencia es pasada | La spec limita el aviso a ocurrencias futuras; avisar la cancelación de algo ya ocurrido no informa. Coste: un alumno no se entera de que se borró un evento pasado. |

## Revisión final de la rama (2026-10-16): ola de correcciones
La revisión final de toda la rama (`531e4ba9..1bd58d0f`) dio 1 crítico, 4 importantes y 7 menores; el controlador decidió cada uno (`.superpowers/sdd/2026-10-15-calendario-fase-2-recurrencia/final-fixes.md`) y se aplicaron en una sola ola con pruebas:

| Punto | Problema | Decidido |
|---|---|---|
| F0 | `RlsInvariantTest` fallaba: `event_series` no estaba en la lista cerrada de tablas con tenant | Añadida junto a `event`. |
| F1 (crítico) | «Todos» desde una ocurrencia desprendida movía la serie entera a su hora o a su día | El desplazamiento solo vuelve a fechar si la hora de la editada cambió de verdad; «Todos» la vuelve a unir (`detached = false`) al desplazar y al regenerar; «cambió la zona» compara la zona del PATCH (si viene) con la de la serie; el diálogo compara el borrador con la regla de la serie normalizada con el mismo día de inicio. |
| F2 | El aviso de «borrar todos» parecía de una sola clase | `cancelled(row, suffix)`: « · se cancelan también las siguientes de la serie (N)». |
| F3 | Mover una serie semanal de día añadía el día en vez de sustituirlo | El diálogo sustituye el día de inicio viejo por el nuevo al cambiar la fecha (crear o «Todos»); al crear, un `until` anterior a la nueva fecha pasa a fecha + 3 meses. |
| F4 | «Tras N veces» se precargaba con el total original | `event_series.start_date date NOT NULL` en V33 (editada en su sitio: no desplegada); sin regla nueva, `count` se reescala restando los huecos de la regla vieja anteriores al primer día regenerado; el diálogo precarga `remainingCount`. |
| F5 | Regenerar desde una ocurrencia posterior borraba las futuras anteriores | Se borran solo las futuras no desprendidas con `starts_at >= min(editada, su hora nueva)`; el aviso dice «La nueva repetición se aplica desde este evento; los anteriores no cambian.» |
| M6 | La spec pedía decir cuántas futuras se borran | Quitado de la spec: el frontend no conoce las filas de la serie. |
| M7 | El 409 de día ocupado salía como error genérico | `calendar.errors.CONFLICT` propio en el diálogo. |
| M8 | El resumen de tarjeta y detalle tomaba el día de la ocurrencia | Usa `series.startDate`. |
| M9 | `view()` leía la serie por evento (N+1) | `EventService.views(rows)` con memo por `seriesId` en `range` y `upcoming`. |

Decisiones propias de la ola (con su coste si resultan incorrectas):
- **Reescalado de `count` desde el primer día regenerado** (el original o el nuevo si es anterior), no solo desde el original: así mover el día hacia atrás también conserva el total, coherente con F5. Coste: ninguno conocido; en el caso de F4 (mover hacia delante) es lo mismo.
- **La prueba F1 (a) cambia solo el enlace y aserta `sequence + 1` exacto** en las no movidas: el lugar es un cambio visible y la spec manda subir `sequence`; lo que deja de pasar es el cambio de hora y el desarme del recordatorio. La prueba F1 (b) (solo el título) aserta `sequence` sin cambios.
- **Al desplazar, la hora nueva se calcula en la zona de la serie** y `copyEdited` solo copia la zona si viene en el PATCH: una desprendida en otra zona no arrastra su zona a las demás.
- **Una desprendida movida a otro día que vuelve con «Todos» conserva su `series_date`** (su hueco original): un cambio de hora posterior de toda la serie la devuelve a su día de la regla. Coste: sorpresa si el docente quería mantenerla en el otro día (puede volver a desprenderla).
- **`remainingCount` del frontend no descuenta los días excluidos** (no los conoce); el backend cuenta huecos, así que coinciden salvo que el docente cambie el número.

## Consecuencias
- **V33** añade `event_series` (con `start_date`) y tres columnas a `event` (`series_id`, `series_date`, `detached`), aditiva y sin relleno. Despliegue en `docs/deploy.md` §27 (respaldo y ensayo sobre copia, sin variables nuevas, backend antes que los Workers, reversión del esquema solo con `event_series` vacía; revertir solo el código es seguro y es la vía con series).
- **Backend primero es obligatorio:** el frontend nuevo manda `recurrence` y `scope`; un backend anterior crearía un evento suelto o rechazaría la petición.
- **Regenerar da ids nuevos:** un `.ics` ya importado de esas ocurrencias queda huérfano en el calendario personal; se acepta, y el `.ics` de la serie se puede volver a importar.
- **Mensual en día 29–31 salta meses** (comportamiento estándar); el resumen lo dice («el día 31 de cada mes»).
- **El texto «se repite …» de los avisos va en español** también en el bundle inglés, el mismo problema que ya anota [[backlog]] para los avisos del calendario.
- **Presupuesto de bundle:** `/tenant/courses/[id]` queda en **323 KB** (256 inicial + 68 diferidos) frente a la excepción de 325 KB: **2 KB de margen**, es un riesgo para la fase 3 y para cualquier cambio de esa ruta.
- **Pruebas por tarea, todas en verde:** `V33MigrationTest` 3, `OccurrenceGeneratorTest` 14, `SeriesStoreTest` 1, `CalendarBackupTest` 3, `EventSeriesFlowTest` 26, `EventFlowTest` 9, `IcsWriterTest` 7, `CalendarQueryFlowTest` 6, `CalendarJobsTest` 3; en el frontend, vitest de `calendar`, `course` y `lib` (72 archivos, 792 pruebas), `tsc` y lint limpios y `npm run build` con «Presupuesto OK». La revisión final de la rama completa está hecha y su ola de correcciones aplicada (sección anterior). **Verificación tras la ola de la revisión final (2026-10-16):** suite completa del backend 2460 pruebas, 1 fallo (`LedgerServiceTest`, intermitente conocido y ajeno, en verde al repetirlo solo); entre ellas `RlsInvariantTest` 2, `V33MigrationTest` 4, `OccurrenceGeneratorTest` 15, `SeriesStoreTest` 1, `EventSeriesFlowTest` 31, `CalendarQueryFlowTest` 6. Frontend: vitest completo 291 archivos / 3420 pruebas, `tsc` y lint limpios, `npm run build` con «✔ Presupuesto OK» y `/tenant/courses/[id]` en 323 KB (256 + 68; excepción 325). La rama no está fusionada ni desplegada, y no se ha probado a ojo contra el backend real.
- Minors diferidos de las revisiones por tarea, agrupados, en [[backlog]] (sección «Calendario fase 2»). Estado en [[estado-actual]]; aprendizajes en [[aprendizajes]].
