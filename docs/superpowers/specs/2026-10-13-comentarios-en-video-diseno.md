# Comentarios anclados a un minuto del vídeo — diseño

Fecha: 2026-10-13 · Estado: diseño aprobado en conversación; spec pendiente de revisión · ADR previsto: [[0047-comentarios-de-video-sobre-el-motor-del-foro]]

Base de código: `main` en `3ecaee4` (última migración: V20; foro de la comunidad V18 y foro académico V19 ya en producción). Rama de trabajo: `feature/comentarios-video`. Es el **subproyecto 4c de 4** ([[foro-hoja-de-ruta]]); 4a (gamificación) está fusionada y 4b (búsqueda semántica) es el siguiente.

## 1. Problema y objetivo

Un estudiante ve una clase en vídeo, se detiene en un momento concreto y tiene una duda. Hoy solo puede preguntar en el muro de la comunidad, sin contexto. Objetivo: que pueda dejar un comentario **anclado al segundo del vídeo**, que los demás matriculados vean los comentarios del vídeo ordenados por tiempo y que al pulsar el minuto de uno el vídeo salte a ese punto. Meta: más participación y dudas con contexto.

**Fuera de alcance (a propósito):** vídeos de Bunny y de YouTube (iframes de otro dominio: leer y mover el segundo exige `player.js` / la IFrame API; quedan como ampliación; en ellos el panel no aparece), comentarios de rango («del minuto 2 al 3»), adjuntos en los comentarios de vídeo, un interruptor «cerrar comentarios» por vídeo, comentarios privados al docente, búsqueda por contenido (la semántica es 4b), subtítulos o transcripción.

## 2. Decisiones

| # | Decisión | Origen |
|---|---|---|
| V1 | El anclaje funciona solo con vídeo alojado en S3 (`MediaProvider.S3`); con Bunny/YouTube no hay panel | usuario |
| V2 | Los comentarios viven en el motor del foro: un espacio `VIDEO` por ítem de vídeo; cada comentario es un tema con su segundo; las respuestas son mensajes normales | usuario |
| V3 | Todos los matriculados ven todos los comentarios; moderación posterior (publicar al instante, ocultar después) | usuario |
| V4 | Automáticos en todo vídeo S3: el espacio se crea la primera vez que alguien abre los comentarios | usuario |
| V5 | Sin capabilities nuevas: `forum:view` y `forum:post` existentes; moderan `forum:moderate`/`course:update` como ya está | diseño |
| V6 | Título automático «m:ss» / «h:mm:ss» (el cliente no manda título ni categoría); categoría fija `GENERAL` | diseño |

## 3. Modelo de datos (`V21`, aditiva, RLS forzada)

- `forum_space.kind`: el CHECK admite `'VIDEO'` además de `'WALL'` y `'ACTIVITY'` (DROP/ADD de `forum_space_kind_check`, como hizo V19).
- `forum_video(space_id uuid PK → forum_space ON DELETE CASCADE, tenant_id → tenant ON DELETE CASCADE, item_id uuid NOT NULL UNIQUE → course_item ON DELETE CASCADE, created_at timestamptz NOT NULL DEFAULT now())`, con `ENABLE` + `FORCE ROW LEVEL SECURITY` y política `tenant_isolation` (USING y WITH CHECK `tenant_id = app_current_tenant()`), igual que `forum_activity`.
- `forum_topic.video_second int NULL CHECK (video_second IS NULL OR video_second BETWEEN 0 AND 86399)`. Que solo los temas de un espacio `VIDEO` lo lleven (y que lo lleven todos) lo exige el servicio.
- Índice `forum_topic_video_idx ON forum_topic(space_id, video_second, created_at, id) WHERE video_second IS NOT NULL`.
- `forum_video` entra en `RlsInvariantTest.EXPECTED`; el ítem se restaura con el respaldo del material pero el espacio y sus comentarios no (como las actividades: el foro está fuera del respaldo; se anota en el ADR).

## 4. Fronteras entre módulos

- `forum` posee el espacio `VIDEO` y las reglas; `material` y `media` no dependen de `forum`.
- `Materials` (API pública) gana una consulta de solo lectura para otros módulos: `Optional<VideoItemView> videoItem(UUID courseId, UUID itemId)` con `VideoItemView(UUID itemId, UUID sectionId, String title, MediaProvider provider, Integer durationSeconds, boolean visibleToCurrentUser)`; vacío si el ítem no existe o no es de vídeo (misma regla de visibilidad que `activityItem`, `ItemKind.VIDEO`). El proveedor y la duración vienen de `media.Videos`/`VideoView` (`provider`, `durationSeconds`, que puede ser `null` en S3).
- `SpaceVisibility`: nueva implementación para `VIDEO` (como `ActivitySpaceVisibility`): visible solo si el ítem del material es visible para quien pregunta; si no, 404.
- Borrado: `ItemDeleted` con `kind = VIDEO` (el listener de `ActivityItemCleanup` se amplía o se añade uno paralelo) borra el espacio `VIDEO` del ítem; `CourseDeleted` ya limpia todos los espacios del curso. Sin adjuntos que limpiar.

## 5. API HTTP

- `GET /api/tenant/courses/{courseId}/forum/video/by-item/{itemId}` → `{spaceId, durationSeconds|null, writable}`. Crea el espacio si no existe (`INSERT … ON CONFLICT (item_id) DO NOTHING` en transacción nueva, patrón de `SpaceStore.ensureWall`) cuando el ítem es un vídeo S3 visible; 404 si el ítem no existe, no es de vídeo, el proveedor no es S3, no es visible para quien pregunta o el curso es ajeno. Exige poder ver el foro del curso (`ForumAccess`).
- Todo lo demás son las rutas por espacio existentes (`/forum/spaces/{spaceId}/…`):
  - `POST …/topics` en un espacio `VIDEO`: cuerpo `{body, videoSecond}`; el servidor fija título (`m:ss`) y categoría (`GENERAL`). `videoSecond` es obligatorio (422 si falta), entero entre 0 y 86 399, y si el ítem declara `durationSeconds` no puede superarlo (422). En un espacio que no es `VIDEO`, enviarlo es 422. Sin `attachmentIds`.
  - `GET …/topics`: en un espacio `VIDEO` ordena por `video_second` ascendente (cursor `(video_second, created_at, id)`, validado como los demás cursores) e incluye `videoSecond` en cada resumen.
  - Respuestas, reacciones, reportes, ocultar/mostrar, editar y borrar usan los endpoints existentes sin cambios.
- Reglas de las políticas: un espacio `VIDEO` se comporta como `OPEN` (cualquier matriculado con `forum:post` abre comentarios). Solo lectura al terminar el curso (regla del curso del motor); sin `close_at`.

## 6. Reglas y casos límite

- Un segundo fuera de la duración conocida del vídeo, negativo o no numérico es 422; **varios comentarios en el mismo segundo son válidos** (se ordenan por `created_at`).
- Un vídeo cuyo estado no es `READY` (subiendo/fallido) no admite comentarios nuevos: `by-item` responde 404 hasta que esté listo.
- Un ítem de vídeo en borrador o programado: no visible para estudiantes ⇒ 404; el docente que edita sí lo ve (comenta o prueba).
- Cambiar de proveedor del ítem (S3 → otro) no existe en el producto; si apareciera, el espacio queda huérfano pero invisible (el 404 por proveedor lo oculta).
- Avisos: las respuestas disparan el `forum.reply` existente; su enlace lleva al visor del ítem con el segundo (`?item={itemId}&t={segundos}`). El visor del contenido hoy no acepta ese parámetro: la tarea del frontend añade la lectura de `item` y `t` (abrir el ítem y mover el vídeo a `t` tras `loadedmetadata`, sin reproducir automáticamente).
- Sin eventos para gamificación (los espacios `VIDEO` no son `ACTIVITY`).

## 7. Interfaz

- En el visor de un ítem de vídeo S3, debajo del reproductor, el panel diferido «Comentarios del vídeo» (`next/dynamic`, componente propio que reutiliza los del foro parametrizados por `spaceId`/`basePath`).
- Botón «Comentar en m:ss» (toma `video.currentTime` redondeado hacia abajo y pausa el vídeo); lista ordenada por minuto; cada comentario muestra su minuto como botón (`<button>` con nombre accesible «Ir al minuto m:ss») que mueve el vídeo y lo reproduce. Respuestas, reacciones y moderación con los componentes existentes.
- `NativeVideo` expone una vía para leer y fijar el tiempo (ref/callbacks) sin cambiar su comportamiento actual (reanudar tras caducar la URL, reintentos, subtítulos).
- Errores: TanStack v5, `isError` puede coexistir con datos: los comentarios ya cargados siguen visibles; sin datos, `Alert` con reintento. El panel no aparece para Bunny ni YouTube.
- Paridad es/en completa, axe, presupuesto de bundle: la ruta `/tenant/courses/[id]` está en 290 KB (límite 300; el gate cuenta los chunks diferidos). Si el panel no cabe, se mueve a una ruta propia sin perder la funcionalidad.

## 8. Seguridad

- RLS forzada en `forum_video`; el espacio se resuelve siempre por curso y se verifica que pertenece al curso de la ruta (como el resto de rutas por espacio); un estudiante no matriculado o de otro curso/institución recibe 404.
- El cuerpo pasa por el validador de Markdown del foro; sin entrada libre de título ni categoría.
- `videoSecond` se valida en el servidor; el cliente no decide la duración.

## 9. Pruebas (TDD por tarea)

Backend (Testcontainers): `V21MigrationTest` (CHECK de `kind`, único por ítem, cascada al borrar el ítem y el curso, RLS con dos instituciones, `video_second` fuera de rango); `by-item` crea el espacio solo para vídeo S3 visible y READY, es idempotente ante dos peticiones simultáneas, 404 para Bunny/YouTube/PAGE/FORUM/borrador/curso ajeno/no matriculado; `videoSecond` obligatorio y acotado en `VIDEO`, prohibido fuera, tope por duración; título automático y categoría fija; varios comentarios en el mismo segundo; orden por segundo con cursor estable; respuestas, ocultar, borrar y reportar heredados; solo lectura al terminar el curso; borrar el ítem borra el espacio y sus comentarios; el motor del muro y de las actividades sigue igual; `RlsInvariantTest` y `ModularityTest`.
Frontend: botón «Comentar» toma el segundo actual y pausa; pulsar un minuto mueve y reproduce; `?item=&t=` abre el ítem y posiciona el vídeo; el panel no aparece sin S3; error sin ocultar datos; axe; paridad es/en; presupuesto de bundle.

## 10. Retención, despliegue y entrega

- Migración V21 aditiva (columna nullable, tabla nueva, CHECK ampliado de una tabla pequeña con DROP/ADD): no tiene dependencia funcional de V20 (gamificación), pero Flyway aplica las migraciones en orden: si V20 aún no está en producción se aplicará con ella. V18–V19 ya están en producción. Despliegue: reconstruir `app` ×2 y los Workers; sin ajustes nuevos. Probar V21 sobre copia de producción como siempre.
- Entrega con el mismo proceso: plan → ejecución por subagentes con revisión por tarea → revisión final → ADR 0047, `docs/deploy.md` §18, guion `memory/tasks/0006-despliegue-comentarios-video.md`, estado y aprendizajes en la memoria de Obsidian.

## 11. Riesgos y puntos abiertos

- **Bundle de la ruta del curso** (290 KB, margen 10 KB): el panel debe reutilizar lo ya cargado o salir a una ruta propia.
- **Duración de vídeos S3 desconocida** (`durationSeconds` puede ser `null`): solo se valida el máximo absoluto de 86 399 s; un comentario más allá del final real queda sin efecto al saltar. Se acepta y se anota.
- **Los comentarios no se respaldan** (foro fuera del respaldo): coherente con el foro; decisión de producto ya anotada.
- **El enlace de aviso depende del parámetro `item`/`t` del visor**, que hoy no existe; se construye en esta entrega.

## 12. Enmiendas durante la ejecución

Cambios respecto a lo escrito arriba, decididos durante la implementación y la revisión (rama `feature/comentarios-video`, ADR [[0047-comentarios-de-video-sobre-el-motor-del-foro]]):

- **Enlace del aviso para quien edita (R2).** El §6 decía que el visor abre el ítem con `?item=&t=`. Para los usuarios que pueden editar la pestaña de contenido muestra el editor, y el visor del estudiante solo existe en la vista previa. Un `?item=` válido (presente en el material) abre la pestaña en **vista previa** con ese ítem y segundo; si el ítem no existe se queda el editor. Los estudiantes no cambian. Además, `seek` e `initialTime` ignoran valores no finitos y se acotan a ≥ 0 (y a la duración si se conoce).
- **Botón estático y hilo diferido (R3).** El §7 describía un botón «Comentar en m:ss» con la hora viva. Quedó un botón de nombre estable **«Comentar en este momento»**, sin temporizador ni sondeo: el segundo se toma al pulsar (redondeado hacia abajo, con pausa) y el encabezado del formulario dice «Comentar en m:ss». El hilo de un comentario (`PostItem`, respuestas, reacciones) se carga con `next/dynamic` al expandirlo.
- **Cuadro de respuesta a demanda y bundle medido (R4, R5).** El editor y `ReplyBox` se cargan solo al pulsar «Responder» en un hilo. El §7 y el §11 daban por válido el gate de bundle; el gate marca **289 KB** en `/tenant/courses/[id]` pero **no cuenta los `next/dynamic` anidados**. La medida honesta es una traza de red real: 263,1 KB al cargar la página, 270,9 al abrir un vídeo S3, 276,6 al expandir un hilo, 283,2 al pulsar «Responder» y 284,5 al abrir «Reportar» (peor flujo de un estudiante: 284,5 KB, límite 300). No hizo falta una ruta propia para el panel.
- **Fijar es 409.** En un espacio `VIDEO`, fijar o desfijar un tema responde 409 `FORUM_POLICY` (el §5 no lo decía); el frontend no ofrece fijar.
- **Adjuntos, 422.** Crear o responder con adjuntos en un espacio `VIDEO` es 422; una lista vacía se acepta. Enviar categoría o título también es 422.
- **`videoSecond` en otros espacios.** Un `videoSecond` no nulo en el muro o en una actividad es 422 (ya lo decía el §5); es un cambio de comportamiento de la API existente, sin ningún cliente que lo enviara. El campo se lee sin tipo para que Jackson no convierta valores: un no entero es 422, no 400. Se omite del JSON cuando es `null`.
- **`ForumAccess.requireCourseView`.** Para `by-item` se añadió una comprobación que aplica solo la regla del curso, sin resolver ni crear el muro: un 404 no deja filas.
- **Respaldo.** `forum_video` se añadió a las tablas excluidas de `BackupFlowTest` (los comentarios no se respaldan, como el resto del foro).
- **Pendientes.** Los menores diferidos y las decisiones abiertas están en `memory/tasks/backlog.md` → «Comentarios en vídeo: pendientes y menores diferidos».
