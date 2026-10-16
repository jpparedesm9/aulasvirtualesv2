# Calendario de eventos, fase 2: eventos que se repiten

Fecha: 2026-10-15 · Estado: spec para revisión · Parte de: [calendario fase 1](2026-10-15-calendario-de-eventos-diseno.md) (ADR-0072, en producción desde el 2026-10-15) · Referencia: eventos recurrentes de Skool y la regla `RRULE` de RFC 5545 (solo un subconjunto).

## Intención

El docente agenda **una vez** su clase en vivo de cada martes y jueves, en lugar de crear 30 eventos a mano. Los estudiantes ven cada ocurrencia en el calendario como hoy, con su recordatorio 24 h antes. Cuando una clase concreta cambia (se adelanta, cambia el enlace, se suspende), el docente edita o borra **solo esa ocurrencia**. Cuando cambia todo el curso (otra hora, otro enlace, termina antes), edita **toda la serie** de una vez.

**Éxito:** crear una clase semanal de un cuatrimestre lleva lo mismo que crear un evento suelto más dos clics («Cada semana», «Termina el…»). Suspender la clase del feriado es borrar esa ocurrencia, sin tocar el resto. Cambiar la hora del curso a mitad de semestre mueve todas las clases futuras y deja intactas las pasadas.

## Decisiones tomadas

| Tema | Decisión |
|---|---|
| Enfoque | **Ocurrencias materializadas.** Una tabla nueva `event_series` guarda la regla y cada ocurrencia es una fila normal de `event` con `series_id`. Todo lo de la fase 1 sigue funcionando por ocurrencia sin cambios: consulta por rango, recordatorio, `.ics`, enlace `?evento=ID`, widget, respaldo. Se descartan la expansión virtual de una `RRULE` (habría que rehacer recordatorio, `.ics`, enlaces y vistas) y un horizonte móvil (job extra). |
| Reglas admitidas | `DAILY`, `WEEKLY` y `MONTHLY`, con **intervalo 1–4** («cada 2 semanas»). Semanal: **días de la semana** elegidos (al menos uno; el del inicio siempre cuenta). Mensual: **el mismo día del mes** que el inicio; los meses que no tienen ese día (29–31) se saltan, como en RFC 5545. Sin anual, sin «el segundo martes del mes» ni series infinitas. |
| Fin de la serie | Obligatorio: **en una fecha** (`until`, día local inclusivo en la zona del evento) **o tras N veces** (`count`). Tope: **100 ocurrencias** y fecha final como mucho **366 días** después del inicio. Un curso de un año con dos clases por semana cabe. |
| Hora de cada ocurrencia | La misma **hora de pared** en la zona del evento: una clase a las 18:00 de Guayaquil o de Madrid sigue a las 18:00 tras un cambio de horario de verano. Una hora inexistente en el salto de verano se corre hacia delante, como hace `java.time`. |
| Alcance de una edición | Dos opciones, como pidió el usuario: **«Solo este evento»** (`scope=THIS`, por defecto) y **«Todos los eventos de la serie»** (`scope=ALL`). Sin «este y los siguientes» (`FOLLOWING`): «terminar la serie aquí» se hace editando toda la serie con una fecha de fin. |
| «Solo este evento» | Edita esa fila y la marca **desprendida** (`detached`): los cambios posteriores de toda la serie ya no la mueven. Con este alcance no se puede cambiar la regla (422). |
| «Todos los eventos de la serie» | Aplica el cambio a las ocurrencias **futuras y no desprendidas** (`starts_at >= ahora`). Las pasadas y las desprendidas no se tocan: son historia o excepciones a propósito. Contenido, lugar y portada se copian tal cual. Si cambia **solo la hora** del evento editado (el mismo día local), cada ocurrencia futura pasa a esa hora de pared en su propio día y conserva su id. Si cambia **el día** del evento editado, **su zona horaria** o **la regla** (frecuencia, intervalo, días o fin), el evento editado pasa a ser el nuevo ancla y la regeneración se aplica **desde él**: las ocurrencias futuras no desprendidas desde el evento editado (o desde su hora nueva, si es anterior) se borran y se generan de nuevo, con ids nuevos; **las anteriores no cambian** (revisión final, F5: antes se borraban también las futuras anteriores al editado). Si cambia solo la hora, las demás se mueven solo si la hora del editado cambió de verdad; editar «todos» desde una ocurrencia desprendida la vuelve a unir a la serie (F1). |
| Convertir un evento suelto en serie | `PATCH` con `scope=ALL` y `recurrence` sobre un evento sin serie: el evento pasa a ser la primera ocurrencia. No se puede volver de serie a suelto: se borra la serie y se crea un evento. |
| Borrado | **«Solo este evento»**: borra la fila y guarda su día en `excluded_dates` de la serie, para que una regeneración no lo resucite. **«Todos los eventos de la serie»**: borra las ocurrencias **futuras**. Si quedan pasadas, la serie se conserva como historia y su fin pasa a `until_date` = día local de la última que queda (con `occurrence_count` nulo); si no, se borra la serie. |
| Avisos | **Crear una serie avisa una vez** (`event.created` de la primera ocurrencia, con «se repite …» en el texto), no una por ocurrencia. El recordatorio de 24 h sigue **por ocurrencia**. Borrar una ocurrencia futura avisa `event.cancelled` de esa ocurrencia; borrar toda la serie avisa **una vez**. Editar no avisa, igual que en la fase 1. |
| Añadir al calendario personal | El `.ics` de una ocurrencia no cambia. Nuevo: `GET …/events/{id}.ics?scope=ALL` devuelve **todas las ocurrencias futuras** de la serie en un solo archivo, cada una como `VEVENT` con su `UID`. Así se añaden de una vez a Google, Outlook o Apple sin implementar `RRULE` y `EXDATE`. El feed de suscripción sigue en la fase 3. |
| Permisos | Los de la fase 1: el ámbito (curso o institución) es el de la serie y todas sus ocurrencias lo comparten. |
| Respaldos | `event_series` entra en el respaldo antes que `event`, por la clave foránea. |
| Fuera de la fase 2 | `FOLLOWING`, mensual por «enésimo día de la semana», anual, series sin fin, `RRULE` dentro del `.ics`, avisos al editar. La fase 3 sigue igual: vista de mes, asistencia, feed de suscripción, audiencia por cohorte y recorte de la portada. |

## Modelo de datos (Flyway V33)

- **`event_series`:** `id` (PK), `tenant_id` (FK `tenant` ON DELETE CASCADE), `course_id` (nullable, FK `course` ON DELETE CASCADE), `freq text NOT NULL CHECK (IN ('DAILY','WEEKLY','MONTHLY'))`, `interval_n smallint NOT NULL CHECK (BETWEEN 1 AND 4)`, `weekdays smallint` (máscara de bits lunes=1 … domingo=64; obligatoria y 1–127 si `WEEKLY`, nula si no), `until_date date` (nullable), `occurrence_count smallint` (nullable, 1–100), `timezone text NOT NULL`, `start_date date NOT NULL` (día local del ancla de la regla: se fija al crear y al convertir y pasa al ancla nuevo al regenerar; añadida en la revisión final, F4), `excluded_dates date[] NOT NULL DEFAULT '{}'` (días locales borrados), `created_by uuid NOT NULL`, `created_at`, `updated_at`. `CHECK` de exactamente uno entre `until_date` y `occurrence_count`. RLS forzada con la política `tenant_isolation`, sin `GRANT` (como V9+).
- **`event`:** columnas nuevas `series_id uuid` (nullable, FK `event_series` ON DELETE CASCADE), `series_date date` (el día local, en la zona de la serie, del hueco que ocupa en la regla; nulo sin serie; cada regla da como mucho un hueco por día) y `detached boolean NOT NULL DEFAULT false`. `CHECK` de que `series_id` y `series_date` son ambos nulos o ambos no nulos. `UNIQUE (series_id, series_date)` e índice `(series_id, starts_at)`.
- Sin relleno: los eventos existentes quedan sin serie.

## Reglas de negocio

- **Generación:** desde el inicio del evento ancla, con `ZonedDateTime` en la zona del evento, se avanza según la regla. Cada hueco es la hora de pared del ancla en ese día. Se omiten los días de `excluded_dates` y se para en `until_date` (inclusive) o al llegar a `occurrence_count`. Esa cuenta incluye las ocurrencias ya borradas, para que el número de clases planificadas no cambie al suspender una. Al regenerar desde una ocurrencia intermedia con una regla nueva, `count` cuenta desde esa ocurrencia: el diálogo lo dice («tras N veces a partir de este evento») y lo precarga con las que quedan desde ella. Si solo cambian el día o la zona, `count` se reescala (las de antes, desde `event_series.start_date`, se descuentan) para que el total planificado no cambie. Más de 100 ocurrencias o un fin a más de 366 días ⇒ 422 `EVENT_RECURRENCE_INVALID`.
- **Validación de la regla:** intervalo fuera de 1–4, semanal sin días, días en una regla no semanal, `until` anterior al inicio, ambos o ninguno de `until`/`count`, o `count` fuera de 1–100 ⇒ 422 `EVENT_RECURRENCE_INVALID`. Cambiar la regla con `scope=THIS` ⇒ 422 `EVENT_SCOPE_INVALID`.
- **Pasada o futura:** una ocurrencia es «futura» si `starts_at >= ahora`; la que ya empezó cuenta como pasada y ninguna edición de la serie la toca.
- **Cada ocurrencia** cumple las reglas de la fase 1: ventana de fechas, duración y lugar.
- **`sequence`:** sube en cada ocurrencia cuyo cambio sea visible, igual que en la fase 1, para que el `.ics` reimportado la actualice.
- **Recordatorio:** el de la fase 1 vale por ocurrencia. Las ocurrencias regeneradas nacen sin marca de recordatorio. Las desplazadas por un cambio de hora se desarman con la misma regla de la fase 1.
- **Concurrencia:** las ediciones de toda la serie y la generación bloquean la fila de `event_series` (`SELECT … FOR UPDATE`), para que dos ediciones simultáneas no dupliquen ocurrencias. El `UNIQUE (series_id, series_date)` es la red de seguridad. Guardar el hueco como día local (y no como instante) hace que cambiar la hora de toda la serie no descuadre huecos ni días borrados.

## API (HTTP, REST)

- **Crear:** `POST /api/tenant/courses/{c}/events` y `POST /api/tenant/events` aceptan un campo opcional `recurrence: { freq, interval, weekdays?: ["MO","TU",…], until?: "2027-03-31", count?: 24 }`. Responde la primera ocurrencia (201), como ya hacía.
- **Editar:** `PATCH /api/tenant/events/{id}?scope=THIS|ALL` (por defecto `THIS`). `recurrence` solo con `ALL`.
- **Borrar:** `DELETE /api/tenant/events/{id}?scope=THIS|ALL` (por defecto `THIS`).
- **`.ics`:** `GET /api/tenant/events/{id}.ics?scope=ALL` devuelve las ocurrencias futuras de la serie; sin `scope`, la ocurrencia.
- **`EventView`:** campos nuevos `series: { id, freq, interval, weekdays, until, count, startDate } | null` y `detached: boolean`. `GET /api/tenant/calendar` y `upcoming` los incluyen sin más cambios.
- **Errores nuevos:** `EVENT_RECURRENCE_INVALID` y `EVENT_SCOPE_INVALID`, ambos 422 con mensaje en `messages*.properties`.

## Frontend

- **Diálogo crear/editar:**
  - Bloque **«Repetir»**: «No se repite / Cada día / Cada semana / Cada mes», «cada [1–4]» y, en semanal, chips de días L M X J V S D, con el del inicio fijo.
  - **«Termina»**: «el [fecha]» o «tras [N] veces». Por defecto, tras 10 veces.
  - Una frase de resumen: «Se repite cada semana los martes y jueves, 12 veces».
  - Validación espejo de la del backend en `event-form.ts`.
- **Editar una ocurrencia de una serie:** el diálogo pregunta «Aplicar a: Solo este evento / Todos los eventos de la serie». El bloque «Repetir» solo se puede tocar con «Todos».
- **Borrar:** la confirmación ofrece las mismas dos opciones. (Se quitó «y dice cuántas ocurrencias futuras se borran» en la revisión final, M6: el frontend no conoce las filas de la serie, solo la regla, y los días excluidos o las desprendidas harían el número inexacto; el aviso de cancelación sí lo dice.)
- **Tarjeta y detalle:** icono de repetición con el resumen («Cada semana · martes y jueves»). En el detalle, «Añadir la serie (.ics)» además del `.ics` de la ocurrencia.
- **Textos:** en español e inglés (`messages/*.json`). El diálogo sigue cargándose con `React.lazy` y la ficha del curso respeta su presupuesto de 325 KB.

## Pruebas

- **Backend:**
  - Generador: diario, semanal con varios días, cada 2 semanas, mensual el día 31 que salta meses, `until` frente a `count`, tope de 100 y 366 días, hueco excluido, cambio de horario de verano en `America/New_York` y `Europe/Madrid`.
  - Crear serie y ver sus ocurrencias por rango, y un solo `event.created`.
  - Editar `THIS` desprende la ocurrencia. `ALL` solo cambia las futuras no desprendidas, desplaza la hora conservando ids y regenera al cambiar la regla, sin resucitar los huecos borrados.
  - Borrar `THIS` y `ALL`, con y sin pasadas, y avisos de cancelación.
  - `.ics` con `scope=ALL`.
  - Permisos: alumno 403, otro curso 404.
  - Errores 422, migración V33 (RLS, `CHECK`, `UNIQUE`), respaldo con `event_series` y dos ediciones concurrentes de la serie.
- **Frontend:** bloque «Repetir» y su resumen, validación espejo, elección de alcance al editar y al borrar, icono y resumen en la tarjeta, enlace del `.ics` de la serie.

## Riesgos y preguntas abiertas

- **Regenerar al cambiar la regla da ids nuevos:** un `.ics` ya importado de esas ocurrencias queda huérfano en el calendario personal. Se acepta: es el caso raro, y el `.ics` de la serie se puede volver a importar.
- **Mensual en día 29–31:** saltar meses puede sorprender («no hubo clase en febrero»). Se acepta por ser el comportamiento estándar, y el resumen lo dice: «el día 31 de cada mes».
- **Avisos en español en el bundle inglés:** el texto «se repite …» hereda el problema ya anotado en el backlog para los avisos del calendario.
