---
tipo: adr
estado: aceptada
fecha: 2026-10-12
tags: [decision, foro, actividad, seguridad, lectura]
---

# ADR-0043 — «Responde primero»: un solo predicado de lectura, solo en SQL

## Contexto
En la política `RESPOND_FIRST` un estudiante que no ha publicado en el tema semilla solo debe ver la consigna; en cuanto publica, ve todo. El riesgo es la fuga por **cualquier** consulta que olvide el filtro (conteos, no leídos, reacciones, adjuntos, búsqueda, cursores, avisos).

## Decisión
- **Un predicado único:** `RespondFirstFilter` construye por petición un `Scope(viewerId, restricted)`. Está restringido quien no modera y no tiene ningún mensaje propio **no eliminado** en el tema semilla. Un mensaje es visible si es la raíz del tema semilla, o es del propio viewer, no eliminado y de un tema visible (el semilla o uno cuya raíz es suya).
- **Solo SQL.** El predicado (`POST_VISIBLE`) se aplica dentro de la consulta; nunca se recorta en memoria una página ya leída, así que ni los cursores ni los totales revelan nada. Sin restricción cada fragmento es la expresión original y el muro devuelve exactamente lo de siempre.
- **Rutas de lectura enumeradas** (todas reciben el `Scope`): lista de temas (respuestas, última actividad y su autor se recalculan con solo lo visible), mensajes del tema, `parent_id` (nulo si el padre no es visible), reacciones (solo las propias), adjuntos, no leídos, búsqueda, `myTopics`/`myReplies`, y los avisos a destinatarios (`forum.reply`/`forum.moderated` no se envían a quien no puede ver el mensaje).
- **Canales laterales revisados:** conteos y orden por última actividad (calculados con lo visible), cursores (derivados de lo visible), reacciones ajenas, adjuntos de otros, `parent_id` y título del tema.
- **El informe de participación no se filtra** (R4): es una superficie solo para docentes ([[0044-informe-de-participacion-y-csv]]).

## Consecuencias (residuos conocidos y aceptados)
- `canEdit`/`canDelete` cuentan respuestas ocultas: solo alcanzable por un ex moderador degradado.
- En los anuncios, `seeingOthers` hace una consulta de permisos por estudiante (rendimiento; agrupar después).
- Un docente se juzga solo por `forum:moderate`; si falta, **falla cerrado** (ve como estudiante).
- El escaneo por tiempo de respuesta es despreciable.
- La carrera de participación (publicar en el semilla mientras se lista) solo afecta al propio viewer.
- Un viewer restringido que pierde su participación no puede quitar una reacción propia; `myReplies` cuenta respuestas propias en temas que luego dejan de ser visibles.

Spec: `docs/superpowers/specs/2026-10-12-foro-academico-diseno.md` (§6, §9). Plan: `docs/superpowers/plans/2026-10-12-foro-academico.md`.
Relacionado: [[0042-motor-del-foro-por-espacio-y-actividad]], [[0041-moderacion-posterior]], [[0044-informe-de-participacion-y-csv]]
