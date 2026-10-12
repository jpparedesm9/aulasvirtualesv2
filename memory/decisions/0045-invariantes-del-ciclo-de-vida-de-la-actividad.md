---
tipo: adr
estado: aceptada
fecha: 2026-10-12
tags: [decision, foro, actividad, avisos, respuesta-aceptada, respaldo]
---

# ADR-0045 — Invariantes del ciclo de vida de la actividad del foro

## Contexto
La revisión de toda la rama `feature/foro-academico` (regla R13) encontró estados a los que la actividad podía llegar y de los que no salía bien: una moderadora podía borrar la consigna (raíz del tema semilla) y dejar `SINGLE_DEBATE`/`RESPOND_FIRST` inservibles; una fecha ya pasada al crear o editar disparaba «Actividad cerrada» en la siguiente pasada; las marcas de respuesta aceptada sobrevivían a apagar la opción sin que nadie pudiera quitarlas; el estado decía `OPEN` con el espacio en solo lectura por fin de curso; y la documentación del respaldo era inexacta.

## Decisión
- **La consigna no se borra.** `ForumPostService.delete` responde 409 `FORUM_POLICY` a la raíz de un tema `seed` (también a quien modera) y `canDelete` es falso para ella (`PostStore.Row.seedRoot`). Para quitar la actividad se borra su ítem del material (cascada del espacio). Ocultarla sigue siendo moderación válida: el encabezado muestra la consigna guardada en `forum_activity`.
- **Fechas ya alcanzadas nacen avisadas.** `ActivityStore.insert/update` reciben el `now` del `ForumClock`. Al crear, `due_at <= now` pone `reminder_sent_at` y `close_at <= now` pone `closed_notified_at`. Al editar, solo se marca si la fecha **se fija o cambia** a un instante ya alcanzado (`IS DISTINCT FROM` la guardada): el diálogo reenvía siempre las mismas fechas, y guardar cualquier otra cosa tras un cierre natural y antes de la pasada no debe comerse el aviso. Una fecha futura **no** borra una marca existente: como mucho un aviso de cada tipo por actividad, aunque se reabra (consistente con «editar `due_at` no reinicia el recordatorio», [[0042-motor-del-foro-por-espacio-y-actividad]]).
- **Respuesta aceptada condicionada a la opción, sin borrar.** Las vistas (`PostView.accepted`, `TopicSummary.resolved`) y el informe (`acceptedAnswers`, [[0044-informe-de-participacion-y-csv]]) solo muestran marcas con `forum_activity.accept_answers` encendido; un único predicado SQL `ActivityStore.acceptAnswersOn` lo aplica en `PostStore` y `TopicStore` (junto al criterio de [[0043-responde-primero-filtro-de-lectura]], sin copiarlo); `ParticipationStore`, que ya une `forum_activity`, filtra por `a.accept_answers`. Apagar la opción oculta las marcas; encenderla las devuelve. `DELETE …/accepted` sigue exigiendo la opción.
- **Estado = escritura.** `ActivityViews.state` es `CLOSED` siempre que el espacio no es escribible (fin de curso sin reactivar incluido), además de al llegar `close_at`; reactivar el espacio vuelve a `OPEN` mientras `close_at` no haya llegado.
- **Guardar sin cambios no edita.** El `PUT` de la actividad solo reescribe la raíz semilla si la consigna cambió (el diálogo envía siempre título y consigna); el título se reaplica siempre (no deja marca). El frontend invalida todo el ámbito del espacio de la actividad tras guardar.
- **Respaldo (documentación).** El ítem `FORUM` entra en el respaldo (material), `forum_activity`/`forum_space` no: tras restaurar, el ítem queda huérfano (`by-item` 404) y se borra para crear otra actividad. Incluir la actividad en el respaldo sigue siendo decisión de producto ([[backlog]]).

## Consecuencias
- Una actividad cerrada y reabierta moviendo `close_at` no vuelve a avisar del cierre; si se quisiera, haría falta distinguir la marca «puesta por fecha pasada» de la «aviso enviado».
- La raíz semilla aún se puede **editar** como mensaje y divergir de `forum_activity.prompt` (anotado en [[backlog]]).
- `PostStore` calcula dos `EXISTS` más por mensaje (tema semilla y opción): baratos por clave primaria.

Relacionado: [[0042-motor-del-foro-por-espacio-y-actividad]], [[0043-responde-primero-filtro-de-lectura]], [[0044-informe-de-participacion-y-csv]], [[0024-respaldo-nativo-institucion]]
