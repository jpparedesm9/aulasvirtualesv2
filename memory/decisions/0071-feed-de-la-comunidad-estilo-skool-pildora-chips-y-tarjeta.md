---
tipo: adr
estado: aceptada
fecha: 2026-10-15
tags: [decision, frontend, backend, ux, skool, comunidad, foro, bundle]
---

# ADR-0071 — Feed de la comunidad al estilo de Skool: píldora «Escribe algo…», chips de categoría, fijados cálidos y tarjeta con participantes

## Contexto
Propuesta 2 del análisis que originó [[0070-ficha-del-curso-estilo-skool-comunidad-como-portada]]. El muro ya era la portada del curso, pero su feed seguía con el botón «Nuevo tema», las categorías como `Tabs` de Radix y una tarjeta de tema que no decía cuándo fue el último comentario ni quién participa. En Skool el feed invita a escribir con una caja con el avatar, filtra con chips y cada tarjeta trae la última actividad, los avatares de quienes comentaron y la miniatura de la primera imagen.

## Decisión
- **Píldora «Escribe algo…» con el avatar propio** (`useMe`, como la caja de comentario de [[0049-foro-modal-de-tema-y-caja-de-comentario-estilo-skool]]) sustituye al botón «Nuevo tema» y abre el mismo formulario (`NewTopic`, en `next/dynamic`). Es un **botón** con la piel del `Composer` (`COMPOSER_SHELL`, en `composer-shell.ts`), no una caja real: pasar por ella con el teclado no abre nada (abrir un diálogo al enfocar atrapa a quien tabula); Enter, espacio o clic sí. Solo aparece con `canPost && writable`, como antes el botón.
- **Chips de categoría** (`role="group"` + botones `aria-pressed`, desplazables en horizontal sin barra) en vez de `Tabs`: mismo filtro `useTopics(courseId, category)` y mismo `key` por filtro en `TopicList`. Seleccionado: `fill-strong` / `fg-on-strong`; el resto, borde `border-default` y `fill-subtle` al pasar. Tokens de tema, nunca colores literales.
- **Temas fijados con borde `status-warning`** (cálido) además del ícono de pin; el no leído conserva su borde izquierdo `accent` y ambos se combinan. El orden ya lo pone el backend (`pinned_at DESC NULLS LAST`).
- **Tarjeta de tema:** con `replyCount > 0`, «Nuevo comentario hace X» a partir de `lastActivityAt` (`relativeTime`); `AvatarGroup` con los últimos participantes a la derecha del pie; miniatura decorativa (`alt=""`, `loading="lazy"`, 80 px) de la primera imagen del mensaje raíz a la derecha del título y el extracto.
- **Dos campos nuevos en `TopicSummary` (backend `ForumViews`, sin migración):** `participants: AuthorView[]` (hasta 3, los últimos en comentar sin repetir, el más reciente primero: `PostStore.lastParticipants`, un `GROUP BY topic_id, author_id` con `max(created_at)` sobre respuestas vivas y visibles para el `scope`, recortado en la propia consulta con `row_number() OVER (PARTITION BY topic_id ORDER BY last_at DESC, author_id) <= 3` para que un hilo con cientos de autores no infle la página; las cuentas borradas no aparecen) y `thumbnail: string | null` (GET prefirmado en línea de la primera imagen READY adjunta a la raíz, con las mismas dos consultas que ya usaba `attachmentViews`; nulo si la raíz no es visible para quien pregunta, la misma regla que el extracto). `asRead()` los conserva. El contrato de `TopicSummary` crece en todos los espacios (muro, actividades, vídeo); los dos campos se omiten en el tipo del frontend solo donde el fixture lo construye a mano.
- **Presupuesto de bundle:** la ruta `/tenant/courses/[id]` pasa de 308 a **309 KB**; la excepción de 310 KB no cambia. Importar `COMPOSER_SHELL` desde `composer.tsx` la subía a 312 porque arrastraba el Composer entero (íconos, Popover, selector de adjuntos) al chunk inicial: por eso la constante vive en `composer-shell.ts`.

## Consecuencias
- Pruebas: `ForumTopicsFlowTest.wallSummaryCarriesLastParticipantsAndRootImageThumbnail` (backend); `topic-card.test.tsx` (último comentario, avatares, miniatura, borde cálido) y `wall.test.tsx` (píldora con avatar que abre el diálogo, chips con `aria-pressed`, fijado cálido; el mock de `fetch` responde también `/auth/me`). `./mvnw verify`: 2354 pruebas, solo los 2 fallos preexistentes de `V18MigrationTest`. Verificado a ojo contra el backend simulado en Node a 1440 y 800 px; **no probado contra el backend real** ni desplegado.
- Cualquier cliente que construya `TopicSummary` a mano (fixtures, `hooks.test.tsx`) debe traer `participants` y `thumbnail`.
- Las miniaturas son GET prefirmados de 10 minutos: si una lista en caché sobrevive a la firma, el `img` falla y la tarjeta la retira (`onError`) en vez de pintarla rota; la siguiente recarga del muro trae una firma nueva.
- Estado en [[estado-actual]]; aprendizajes en [[aprendizajes]]; el resto de propuestas (participantes para el estudiante, «Comienza aquí», clasificación, barra lateral) siguen en [[backlog]].
