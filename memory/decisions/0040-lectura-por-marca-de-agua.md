---
tipo: adr
estado: aceptada
fecha: 2026-10-12
tags: [decision, foro, comunidad, no-leidos, rendimiento]
---

# ADR-0040 — «No leído» se calcula con una marca de agua por tema, no con una fila por mensaje

## Contexto
El muro debe mostrar qué temas tienen actividad nueva para cada usuario. Una fila `(mensaje, usuario)` crece con mensajes × lectores y cada lectura de un tema escribiría N filas; en un curso con cientos de matriculados y mensajes diarios es la tabla más grande de la base sin aportar nada que la interfaz use.

## Decisión
- `forum_read(topic_id, user_id, tenant_id, last_read_at)`, PK `(topic_id, user_id)`: **una fila por tema y usuario**. Un tema es «sin leer» si no hay fila o `last_activity_at > last_read_at`.
- `forum_topic.last_activity_by`: quién hizo la última actividad. Quien la hizo no ve el tema como no leído (no hay que marcar nada al publicar).
- **Refinamiento (R6, absorbido en la Task 7):** `last_read_at` se guarda como el `last_activity_at` **que el lector vio** al abrir el tema, no `now()`. Con `now()` (instante de inicio de la transacción) una respuesta concurrente quedaba marcada como leída sin haberla visto. `last_activity_at` es monótono (`GREATEST`/reloj real) para que una respuesta concurrente no lo haga retroceder; así la comparación es estable.
- Abrir un tema es una escritura (UPSERT de la marca); el muro lo refleja invalidando su caché al ver un tema.
- Se descartan: filas por mensaje (volumen), marca por curso (no distingue temas) y contadores desnormalizados por usuario.

## Consecuencias
- Coste constante por lectura y tabla pequeña. No hay «marcar un mensaje como leído» ni conteo de respuestas nuevas por tema; solo un indicador por tema.
- Todo tema abierto cuenta como leído hasta su última actividad vista, aunque el lector no haya paginado hasta el final (las respuestas se cargan por páginas): aceptado.
- El digest futuro puede reutilizar la marca. Si más adelante se quiere «siguiente respuesta nueva», habrá que añadir un cursor de mensaje, no filas por mensaje.
- Los cursores de paginación del muro y de los mensajes se acotan a años 1..9999 y usan µs; el de búsqueda codifica el rango real con los bits IEEE-754 ([[aprendizajes]]).

Spec: `docs/superpowers/specs/2026-10-12-comunidad-del-curso-diseno.md` (D10, §3, §14). Plan: `docs/superpowers/plans/2026-10-12-comunidad-del-curso.md`.
Relacionado: [[0039-foro-motor-con-espacios]], [[0038-sondeo-en-lugar-de-tiempo-real]], [[0037-aviso-persistido-correo-derivado]]
