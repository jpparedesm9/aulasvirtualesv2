---
tipo: adr
estado: aceptada
fecha: 2026-10-13
tags: [decision, foro, frontend, ux, skool, accesibilidad]
---

# ADR-0049 — Foro: el tema se abre en un diálogo y la caja de comentario copia a Skool

## Contexto
El foro del curso ([[0039-foro-motor-con-espacios]], [[0042-motor-del-foro-por-espacio-y-actividad]]) abría cada tema en su propia página y escribía con un editor Markdown (pestañas «Escribir / Vista previa» y barra de negrita, cursiva, lista, cita, enlace). Al usuario no le gustó: prefiere el patrón de skool.com, donde un clic en un tema abre un **diálogo sobre la lista** y ahí se conversa, con una caja de comentario de **una sola línea con íconos**.

## Decisión
- **El tema se abre en un diálogo** (`TopicDialog`, Radix) sobre el muro y sobre la lista de temas de una actividad. Contenido: el mismo `TopicView` con la prop `modal` (sin «volver», sin tarjetas con borde, avatares, el título es el título accesible del diálogo, la caja de comentario va justo bajo el mensaje y borrar la raíz cierra el diálogo). No hay un segundo árbol de componentes: una sola lógica de hilo para página y diálogo.
- **La página del tema se conserva** (`/courses/[id]/community/[topicId]` y la de actividad): la usan los avisos de la campana, la búsqueda y los enlaces compartidos. El enlace de cada tarjeta mantiene esa dirección; un clic normal abre el diálogo y un clic con Ctrl/Cmd/Mayús/Alt (o botón central) hace lo de siempre.
- **Dirección y «atrás»:** `?tema=ID` en la URL, gestionado con `history.pushState`/`replaceState` (Next integra ambos con `useSearchParams`) y un estado local; abrir apila, cerrar desapila si se apiló aquí o reemplaza si el diálogo se abrió al cargar. Se recarga y se comparte. Mismo criterio que [[0048-busqueda-semantica-del-foro-sin-pgvector]] para el modo de búsqueda (`history.replaceState`, sin `router.*` para un cambio de solo presentación).
- **`Composer` sustituye al editor Markdown** en comentarios, respuestas, edición, vídeo y «Nuevo tema»: una píldora que crece al escribir con adjuntar, enlace, vídeo de YouTube y emoji **dentro**; «Cancelar / Comentar» salen al enfocar o escribir. El valor sigue siendo el Markdown restringido del foro: el enlace inserta `[texto](url)` y el vídeo una línea con solo la dirección (se incrusta), así que **el backend, `ForumMarkdown` y las reglas de validación no cambian**. «Nuevo tema» pasó a un diálogo. `Editor` (Markdown con vista previa) se conserva solo para la consigna de una actividad (docentes).
- **Vocabulario:** «respuestas» pasa a «comentarios» (como Skool); «Enviar respuesta» → «Comentar».
- **Sin GIF:** el botón GIF de Skool exige un proveedor externo (Giphy/Tenor), clave y política de privacidad; no se simula.

## Consecuencias
- Cada caja de comentario pide `/auth/me` (clave `['me']`, compartida y en caché) para mostrar el avatar propio; se retiró la comprobación de pruebas de que `/auth/me` no se pidiera sin «aceptar respuestas».
- `AttachmentsPicker` desapareció: queda `useAttachmentPicker` + `AttachmentList`, y el clip vive en el `Composer`. La ayuda larga de adjuntos (`attachmentsHelp`) se retiró; las reglas se explican al rechazar un archivo.
- Presupuesto de bundle sin cambios en el máximo (298 KB en `/tenant/admin/site`; ruta del curso 290 KB): el diálogo del tema y el formulario van en `next/dynamic`. El `Composer` del comentario de vídeo también sigue diferido.
- Los comentarios de vídeo ([[0047-comentarios-de-video-sobre-el-motor-del-foro]]) usan el `Composer` pero conservan su panel bajo el reproductor.
