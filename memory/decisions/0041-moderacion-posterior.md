---
tipo: adr
estado: aceptada
fecha: 2026-10-12
tags: [decision, foro, comunidad, moderacion, seguridad]
---

# ADR-0041 — Moderación posterior: se publica al instante; se reporta y se oculta después, con lápidas

## Contexto
Un muro de curso sin fricción pide publicar sin aprobación previa; un curso real (colegios y universidades) pide además poder retirar contenido ofensivo sin perder la evidencia. El producto decidió moderación posterior (D4).

## Decisión
- **Publicar de inmediato.** Quien tiene `forum:post` puede **reportar** (una vez por mensaje), y es una escritura: en un espacio de solo lectura responde 409 `FORUM_READ_ONLY` y sin `forum:post`, 403; `forum:moderate` (docente, administrador) **oculta** y desoculta, **fija**, **cierra** y resuelve reportes (`DISMISSED`/`HIDDEN`). Ocultar y resolver están permitidos aunque el espacio sea de solo lectura; el resto de escrituras responden 409 `FORUM_READ_ONLY`.
- **Lápidas.** Borrar un mensaje con respuestas lo deja como «eliminado» (`deleted_at`, cuerpo vaciado, reacciones quitadas); sin respuestas se borra físicamente. Un mensaje oculto o eliminado devuelve a los no moderadores solo el marcador; el autor y los moderadores ven el contenido de un oculto. La búsqueda excluye ocultos y eliminados.
- **R7 — el autor no puede borrar mientras haya contenido oculto.** No puede borrar un mensaje oculto ni la raíz de un tema que contenga algún mensaje oculto: así borrar la raíz no sirve para eliminar la evidencia de un reporte por la cascada. Un moderador siempre puede.
- **R8 — el título del tema se oculta con la raíz.** Si la raíz está oculta (o eliminada), el título se devuelve `null` con `hidden: true` a quien no modera ni es el autor de la raíz: en el muro, el tema abierto y la búsqueda.
- **Forma de la búsqueda.** `SearchHit` = `{topicId, postId, topicTitle, snippet, author, createdAt, category}` con `postId` y `snippet` **nulos** en un acierto solo de título (lo ven moderadores y el autor de la raíz oculta, nunca el cuerpo) y `topicTitle` nulo en una respuesta de un tema con raíz oculta. El `snippet` es texto plano (`ts_headline` sin marcas).
- **Respuestas de los endpoints:** reportar 200 sin cuerpo; ocultar/desocultar devuelven el mensaje; fijar/cerrar devuelven el resumen del tema; resolver y reabrir 204; el motivo es obligatorio (1..500).

## Consecuencias
- **Avisos y R8:** con la raíz oculta o eliminada los avisos no reenvían el título: `forum.reply` no se envía, `forum.moderated` de una respuesta cita el extracto de esa respuesta (texto de su autor, el destinatario) y el de cerrar el tema cita el extracto de la raíz (lo recibe su autor). Sin claves de i18n nuevas.
- Sigue siendo posible que un autor borre la raíz de su tema (sin contenido oculto) y se lleve las respuestas, reacciones y adjuntos de otros; los avisos de esas respuestas enlazan a un 404. Es lo que mandaban la spec y el plan: decisión de producto abierta.
- Reportes de un mensaje que luego se elimina quedan en la cola; los resueltos se limpian a los 90 días (`app.forum.report-retention`), los pendientes no.
- El rechazo fail-closed de Markdown ([[0030-portada-por-bloques-json-validado]]) sobre-bloquea `<letra`, `]:` y `][`; afecta a cursos de programación.

Spec: `docs/superpowers/specs/2026-10-12-comunidad-del-curso-diseno.md` (D4, §4, §6, §14). Plan: `docs/superpowers/plans/2026-10-12-comunidad-del-curso.md`.
Relacionado: [[0039-foro-motor-con-espacios]], [[0040-lectura-por-marca-de-agua]], [[0037-aviso-persistido-correo-derivado]]
