---
tipo: adr
estado: aceptada
fecha: 2026-10-07
tags: [decision, material, contenido, cuotas, youtube]
---

# ADR-0026: Modelo del material de curso — secciones e ítems tipados, publicación por fecha y cuotas por institución

## Contexto
Los docentes deben organizar el material del curso (texto, archivos, enlaces y vídeo) y los estudiantes consumirlo
(spec `docs/superpowers/specs/2026-10-07-material-de-curso-y-bunny-diseno.md`). Moodle resuelve esto con un formulario por tipo, «modo edición»
y archivos identificados por una tupla de textos. La regla [[0025-archivos-solo-en-s3-videos-bunny]] obliga a que ningún byte viva en la plataforma.

## Decisión
- **Secciones (`course_section`) e ítems (`course_item`)** con `position` densa y UNIQUE diferible; toda mutación de secciones o ítems de un curso
  toma un bloqueo asesor por curso (`material:<courseId>`) **antes** de cargar la entidad, para que dos docentes no choquen. Orden de bloqueos:
  curso primero y después institución, nunca al revés.
- **Columnas tipadas por tipo de ítem** (`page_html`/`page_doc`, `asset_id`, `link_url`, `video_id`) con un CHECK que exige solo las del tipo; FK
  compuesta `(section_id, course_id)` para que un ítem no apunte a una sección de otro curso; FK de `asset_id` y `video_id` con `NO ACTION`
  (el borrado individual de un archivo o vídeo en uso falla; borrar el curso los limpia por evento) y un archivo solo puede estar en un ítem.
- **Publicación**: `DRAFT | PUBLISHED | SCHEDULED`; `publish_at` es la fecha de publicación (real o programada). La lectura trata lo programado con
  fecha alcanzada como publicado; una tarea periódica lo materializa y emite `ItemPublished`. Un ítem solo es visible si su sección también lo es.
- **Archivos** en `asset` con propósito `COURSE_MATERIAL` (tipos y tope propios; SVG y demás tipos activos siempre `attachment`); subida directa a
  R2 y `HEAD` al completar; los endpoints genéricos de assets rechazan ese propósito (422 `ASSET_INVALID`): el material se sirve solo por el
  módulo `material`.
- **Cuotas** (`tenant_quota` > ajuste de plataforma `material.default.*` > fábrica 5 GiB / 200 MiB): se comprueban al pedir el ticket y **otra vez
  al completar** (con el bloqueo de la institución en la misma transacción); `tenant_quota` no se respalda (es de plataforma).
- **Vídeo**: módulo `media` con `media_video` (YouTube ahora, Bunny en la fase 2). Único global solo para el GUID de Bunny (índice parcial): el
  mismo vídeo de YouTube puede estar en varios cursos e instituciones.
- **Permisos**: editar = `course:update` en el nodo del curso; ver = `course:view` en el nodo y curso no oculto.

## Consecuencias
Edición en el sitio sin formularios por tipo, borrado sin huérfanos en R2 (también al borrar el curso, evento `CourseDeleted`) y cuotas fiables
ante subidas concurrentes. Costes: una consulta de assets y vídeos por vista (agrupada) y un bloqueo por curso en cada mutación. Los assets
`PENDING` de tickets nunca completados quedan huérfanos hasta la tarea de limpieza de la fase 2 (ver [[backlog]]). Pendiente para la fase 2: el webhook de Bunny llega sin
institución y el spec prevé una función `SECURITY DEFINER` para resolverla; con `FORCE ROW LEVEL SECURITY` la función del dueño puede no ver
filas de otras instituciones, así que hay que probarlo con el rol real antes de apoyarse en ella.

Relacionado: [[0025-archivos-solo-en-s3-videos-bunny]] · [[0017-almacenamiento-s3]] · [[0013-multitenancy-rls]] · [[0024-respaldo-nativo-institucion]] · [[decisions/README|ADR]]
