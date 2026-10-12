# Comunidad del curso (muro de foro por curso) — diseño

Fecha: 2026-10-12 · Estado: diseño aprobado en conversación; spec pendiente de revisión · ADR previstos: [[0039-foro-motor-con-espacios]], [[0040-lectura-por-marca-de-agua]], [[0041-moderacion-posterior]] · Migración `V18__forum.sql` · Plan: `docs/superpowers/plans/2026-10-12-comunidad-del-curso.md` (por escribir)

Base de código: `main` en `76a2c8a` (última migración: V17). Rama de trabajo: `feature/foro-comunidad`. Es el **proyecto 2 de 4** de la funcionalidad de foros (ver [[foro-hoja-de-ruta]]): (1) notificaciones — hecho, (2) **comunidad del curso — esta spec**, (3) foro académico, (4) IA y diferenciación.

## 1. Problema y objetivo

Hoy el curso es un repositorio de material: no hay dónde preguntar, presentarse o conversar. **Objetivo:** un muro permanente por curso, al estilo Skool, con categorías, temas, respuestas en 2 niveles, reacciones, no leídos, adjuntos en S3, búsqueda y moderación, usando las notificaciones ya construidas.

**Fuera de alcance (a propósito):** menciones con `@` y seguir temas; resumen (digest) por correo; políticas del foro académico, plazos, finalización y calificación (proyecto 3); IA, gamificación y comentarios anclados a un minuto del vídeo (proyecto 4); comunidad a nivel de institución; editar con historial; bandeja del docente; tiempo real; entrada en el respaldo de la institución.

## 2. Decisiones (del usuario y de diseño)

| # | Decisión | Origen |
|---|---|---|
| D1 | Alcance «núcleo»: categorías, temas, respuestas en 2 niveles, reacciones, fijar/cerrar/ocultar/reportar, no leídos, adjuntos S3 + enlaces de YouTube, avisos, búsqueda de texto completo | usuario |
| D2 | Contenido en **Markdown restringido** validado en el servidor (mismo estilo fail-closed que la portada) y renderizado con `lib/site/markdown.tsx`; barra de formato mínima, sin editor visual | usuario |
| D3 | **Cuatro categorías fijas** por curso en un enum (`ANNOUNCEMENTS`, `QUESTIONS`, `INTRODUCTIONS`, `GENERAL`), con nombre traducido; sin administración de categorías | usuario |
| D4 | **Moderación posterior**: se publica de inmediato; cualquiera reporta; docente/administrador oculta, cierra, fija | usuario |
| D5 | Reacciones: conjunto fijo `LIKE`, `HELPED`, `CELEBRATE`; una por usuario y mensaje, modificable | usuario |
| D6 | Avisos mínimos: anuncio (obligatorio, a todos los matriculados), respuesta (al autor), moderación (obligatorio, al autor) | usuario |
| D7 | Módulo `forum` con **espacios** (`forum_space`; hoy solo `WALL`) para que el proyecto 3 añada otros tipos sin migrar datos | usuario |
| D8 | Archivos solo a S3 con el flujo de assets existente; ningún vídeo a Bunny; los vídeos son enlaces de YouTube | usuario (regla previa) |
| D9 | Curso terminado ⇒ solo lectura; el administrador puede reactivar | usuario (regla previa) |
| D10 | Lectura por **marca de agua por tema** (`last_read_at`), nunca una fila por mensaje | diseño |
| D11 | Sin tiempo real: refresco al volver a la pestaña; sondeo solo donde ya exista (campana) | diseño ([[0038-sondeo-en-lugar-de-tiempo-real]]) |

## 3. Modelo de datos (`V18`)

Todas las tablas con `tenant_id` y RLS forzada (`tenant_isolation`, sin GRANT: privilegios por defecto), `ON DELETE CASCADE` desde `course`/`tenant`.

- **`forum_space`** `(id, tenant_id, course_id UNIQUE → course, kind text CHECK ('WALL'), reopened_at timestamptz NULL, created_at)`. Se crea al primer acceso (`INSERT … ON CONFLICT DO NOTHING`).
- **`forum_topic`** `(id, tenant_id, space_id, category text CHECK (4 valores), author_id → app_user ON DELETE SET NULL, title text CHECK (length 1..200), pinned_at, closed_at, closed_by, last_activity_at, last_activity_by → app_user ON DELETE SET NULL, reply_count int, created_at)`. El cuerpo del tema es su `forum_post` raíz.
- **`forum_post`** `(id, tenant_id, topic_id → forum_topic, parent_id → forum_post, depth smallint CHECK (0..2), author_id → app_user ON DELETE SET NULL, body text CHECK (length 1..10000), body_search tsvector GENERATED (to_tsvector('spanish', body)), edited_at, deleted_at, hidden_at, hidden_by, created_at)`. `depth` 0 = raíz del tema; 1 = respuesta al tema; 2 = respuesta a una respuesta (sin más niveles; una restricción lo impide: `depth = 0 ⇔ parent_id IS NULL`). El título del tema participa en la búsqueda mediante `forum_topic.title_search tsvector GENERATED`.
- **`forum_reaction`** `(post_id, user_id, kind text CHECK ('LIKE','HELPED','CELEBRATE'), tenant_id, created_at)`, PK `(post_id, user_id)`.
- **`forum_read`** `(topic_id, user_id, tenant_id, last_read_at)`, PK `(topic_id, user_id)`. Un tema está sin leer para un usuario si no hay fila o `last_activity_at > last_read_at`; el autor de la última actividad no cuenta como no leído.
- **`forum_report`** `(id, tenant_id, post_id, reporter_id, reason text CHECK (length ≤ 500), created_at, resolved_at, resolved_by, resolution text CHECK ('DISMISSED','HIDDEN'))`, UNIQUE `(post_id, reporter_id)`.
- **`forum_attachment`** `(post_id, asset_id → asset, tenant_id)`, PK `(post_id, asset_id)`. Nuevo valor `AssetPurpose.FORUM_ATTACHMENT` (S3 privado).
- Índices: `forum_topic(space_id, pinned_at DESC NULLS LAST, last_activity_at DESC, id DESC)`; `forum_post(topic_id, created_at, id)`; GIN sobre `body_search` y `title_search`; `forum_report(tenant_id) WHERE resolved_at IS NULL`.
- Backfill: capabilities nuevas para instituciones existentes por **arquetipo** (patrón de V14, filtrando siempre por `tenant_id` porque el dueño de la migración es superusuario y no está sujeto a RLS).
- Se actualizan `RlsInvariantTest.EXPECTED` y `BackupFlowTest.excluded`.

## 4. Permisos

Capabilities nuevas en `Capabilities` (y en `ALL`): `forum:view`, `forum:post`, `forum:announce`, `forum:moderate`, `forum:reopen`. Se asignan en `DefaultRoles` y, para instituciones existentes, en la migración:

- `STUDENT`: `forum:view`, `forum:post`.
- `TEACHER` y `EDITING_TEACHER`: además `forum:announce`, `forum:moderate`.
- `MANAGER`: todas, incluida `forum:reopen`.

Acceso a un curso: `Permissions.has(userId, cap, courseNodeId)` **y** (matrícula vigente `Enrollments.isEnrolled` **o** `forum:moderate` en el nodo). Un usuario no matriculado y sin esa capacidad recibe 404 (no revela que el curso existe). Los tokens de plataforma quedan excluidos (`hasRole('USER')` a nivel de clase, como en notificaciones).

**Solo lectura.** `writable(space) = course.endAt == null || now < endAt || reopened_at != null`. Toda escritura (tema, respuesta, edición, borrado, reacción, reporte, moderación de tipo fijar/cerrar) en un espacio no escribible responde 409 `FORUM_READ_ONLY`. Ocultar y resolver reportes sí se permite a moderadores (es mantenimiento).

## 5. API pública del módulo (raíz del paquete)

**Ninguna** en esta fase: ningún otro módulo depende de `forum`. Su única salida hacia fuera son los tipos de aviso, que registra por el SPI de `notification`. Si la cascada de BD no basta para limpiar los assets de adjuntos al borrar un curso (§9), el módulo escucha `CourseDeleted`.

## 6. API HTTP (`/api/tenant/courses/{courseId}/forum`)

Todas con `@PreAuthorize("hasRole('USER')")` a nivel de clase y comprobación de acceso al curso en el servicio.

| Método y ruta | Qué hace |
|---|---|
| `GET /topics?category=&cursor=&limit=` | Muro. Fijados primero, luego `last_activity_at DESC`; cursor por clave `(pinned, last_activity_at, id)` acotado a años 1..9999; `limit` por defecto 20, máx. 50; cada tema con `unread`, autor, conteos y reacciones agregadas |
| `POST /topics` | Crea tema + post raíz + adjuntos. Categoría `ANNOUNCEMENTS` exige `forum:announce`; publica el aviso `forum.announcement` |
| `GET /topics/{id}` | Tema y sus mensajes (paginados por `(created_at, id)`); actualiza `forum_read` |
| `POST /topics/{id}/posts` | Responde (`parentId` = raíz o respuesta de nivel 1); tema cerrado ⇒ 409; publica `forum.reply` |
| `PUT /posts/{id}` · `DELETE /posts/{id}` | Edita / borra el propio. Se edita hasta 15 min después o mientras no tenga respuestas. Con respuestas, `DELETE` deja «eliminado por su autor» (`deleted_at`, cuerpo vaciado) |
| `PUT /posts/{id}/reaction` · `DELETE …` | Pone/cambia/quita la reacción propia (UPSERT; dos peticiones simultáneas no duplican) |
| `POST /posts/{id}/report` | Reporta (una vez por usuario) |
| `POST /posts/{id}/hide` · `/unhide` | Moderación; avisa `forum.moderated` al autor al ocultar |
| `PUT /topics/{id}/pin` · `/close` (y `DELETE`) | Fijar / cerrar; cerrar avisa `forum.moderated` |
| `GET /reports` · `POST /reports/{id}/resolve` | Cola de reportes (`forum:moderate`) |
| `GET /search?q=&cursor=` | Texto completo (`websearch_to_tsquery('spanish', …)`) solo en mensajes visibles; `q` de 2..100 caracteres |
| `POST /attachments` · `POST /attachments/{assetId}/complete` | Pide el ticket de subida (propósito `FORUM_ATTACHMENT`, privado) y, tras el `PUT` a S3, lo completa (solo su dueño); el tope de bytes es `app.forum.max-attachment-bytes` (10 MiB) y el tipo se limita a imágenes, PDF y texto; ningún vídeo |
| `PUT/DELETE /api/tenant/courses/{courseId}/forum/reopen` | Reactivar / volver a cerrar (`forum:reopen`) |

**Reglas de contenido.** Cuerpo 1..10 000 caracteres; título 1..200; hasta 5 adjuntos por mensaje (asset `READY`, del autor, propósito correcto, sin reutilizar entre mensajes); Markdown validado por un `ForumMarkdownValidator` fail-closed (sin HTML, sin esquemas peligrosos, enlaces `http(s)` y rutas internas, sin imágenes en el Markdown (los adjuntos se muestran bajo el mensaje), vídeo solo `youtube.com/watch?v=…`/`youtu.be/…`). Un mensaje oculto o eliminado devuelve a los no moderadores solo el marcador (sin cuerpo ni adjuntos ni reacciones del autor); los moderadores y el propio autor ven el contenido de un oculto. Límite de tasa por usuario en escrituras (reutiliza el filtro existente).

## 7. Avisos (SPI `NotificationTypes` del módulo `forum`)

| Tipo | Modo por defecto | Obligatorio | Destinatarios |
|---|---|---|---|
| `forum.announcement` | `ALL` | sí | todos los matriculados vigentes del curso salvo el autor |
| `forum.reply` | `IN_APP` | no | autor del tema o del mensaje respondido, si no es quien responde |
| `forum.moderated` | `ALL` | sí | autor del mensaje/tema afectado |

Se publican con `Notifications.publish(NotificationRequest(type, recipients, actorId, courseId, params, link))` **dentro de la transacción del productor**. `link` apunta a `/courses/{id}/community/{topicId}`. Textos es/en en `messages*.properties` (`notification.forum.*`); el tope de 1500 correos por publicación del módulo de avisos aplica a los anuncios.

## 8. Interfaz (`app/tenant/(app)/courses/[id]/community/…`)

Rutas: `/community` (muro con pestañas por categoría y «Nuevo tema»), `/community/[topicId]` (tema, respuestas en 2 niveles, reacciones, formulario), `/community/search`, `/community/moderation` (solo `forum:moderate`). Entrada «Comunidad» en la navegación del curso; aviso «Solo lectura» y botón «Reactivar» para `forum:reopen`.

Editor: `<textarea>` con barra mínima (negrita, cursiva, lista, enlace, cita), vista previa con un renderizador propio del muro (`lib/community/forum-markdown.tsx`, que reutiliza el inline de `lib/site/markdown.tsx`) con citas y YouTube; las imágenes adjuntas se ven bajo el mensaje, selector de adjuntos con el flujo `requestUpload → PUT S3 → complete` existente. Datos con TanStack Query, «Cargar más», reacción optimista con reversión. Todo con teclado y ARIA (`aria-pressed` en reacciones), tokens de tema, `prefers-reduced-motion`, es/en, axe. Editor y renderizado se cargan de forma diferida (`next/dynamic`); la entrada de navegación no suma peso; **gate de 300 KB por ruta** comprobado en cada tarea de frontend (margen actual ≈ 3 KB en la ruta más pesada, que no es esta).

## 9. Retención, borrado y límites

- Borrar un curso borra en cascada la comunidad; los assets de adjuntos se borran con el mecanismo existente de assets huérfanos/`CourseDeleted` (a verificar en el plan; si la cascada no basta, un oyente de `CourseDeleted` llama a `Assets.delete`).
- Los reportes resueltos se limpian a los 90 días con un trabajo programado por institución (patrón de `NotificationJobs`/`NotificationScheduler`).
- La comunidad **no entra en el respaldo** de esta fase; queda en `BackupFlowTest.excluded` y en el backlog.

## 10. Seguridad

Aislamiento por RLS y por curso; no matriculado ⇒ 404; Markdown fail-closed y enlaces validados (sin `javascript:`, sin protocolo relativo); adjuntos privados con URL prefirmada de 10 min, solo para quien puede ver el mensaje; contenido oculto nunca viaja a no moderadores; cursores acotados; reacciones con UPSERT idempotente; sin nombres ni contenido en logs (solo ids).

## 11. Pruebas (TDD por tarea)

Backend (Testcontainers, Postgres 17): permisos por rol y no matriculado; profundidad máxima 2 y restricción de BD; Anuncios restringido; cierre; solo lectura al terminar el curso y reactivación; RLS entre instituciones; avisos con modo y destinatarios correctos; búsqueda en español (acentos, plurales); Markdown hostil; cursor manipulado; ocultos sin filtrar a estudiantes; dos reacciones simultáneas; edición dentro y fuera de ventana; límites de adjuntos y de tasa; `ModularityTest`, `RlsInvariantTest`, `BackupFlowTest`. Frontend: Vitest por componente y hook, axe, gate de bundle (`pnpm build`), completitud es/en.

## 12. Despliegue y entrega

`docs/deploy.md` §15, `infra/smoke-forum.sh` (verificación solo lectura), ADR 0039–0041, actualización de `estado-actual`, índice y aprendizajes. Antes de desplegar: respaldo de la base y prueba de V18 sobre una copia de producción.

## 13. Riesgos y puntos abiertos

- **Bundle:** el margen del shell es de 3 KB; el trabajo debe quedarse en rutas nuevas con carga diferida.
- **Búsqueda:** con mucho volumen, el GIN y `spanish` bastan; pgvector queda para el proyecto 4.
- **Anuncios masivos:** un curso muy grande dispara hasta 1500 correos inmediatos por anuncio (tope del módulo de avisos); el resto recibe solo la campana.
- **Borrado de assets** por cascada de curso: confirmar en el plan.
- **Respaldo:** la comunidad queda fuera hasta decidir qué debe restaurarse.

## 14. Enmiendas al planificar (2026-10-12)

- **a.** `forum_topic.last_activity_by` (quién hizo la última actividad) para que el autor no vea su propio tema como no leído.
- **b.** Las imágenes no van en el Markdown: se muestran como adjuntos bajo el mensaje. La portada solo admite párrafos, negrita, cursiva, listas y enlaces; el muro añade citas y YouTube en un renderizador propio.
- **c.** La política de URLs fail-closed (`SiteUrlPolicy`) se mueve sin cambios a `shared.markdown.SafeUrlPolicy` para que `forum` pueda usarla (un módulo no importa el `internal` de otro).
- **d.** `Enrollments.enrolledUserIds(courseId)` nueva en la API pública de `enrollment`, para los destinatarios del anuncio.
- **e.** El acceso se evalúa con la capability en el nodo del curso más matrícula vigente (o `forum:moderate`); un curso oculto responde 404.

## 14.bis Enmiendas durante la ejecución (2026-10-12)

- **f. Marca de lectura (R6).** `forum_read.last_read_at` guarda el `last_activity_at` que el lector vio al abrir el tema, no `now()`; `last_activity_at` es monótono bajo respuestas concurrentes. Se añadió el índice de `forum_post.parent_id` a `V18` (necesario para la cascada de borrado). Ver [[0040-lectura-por-marca-de-agua]].
- **g. Borrado y moderación (R7, R8).** El autor no puede borrar un mensaje oculto ni la raíz de un tema que contenga algún mensaje oculto (un moderador sí). Si la raíz está oculta o eliminada, el **título** se devuelve `null` con `hidden: true` a quien no modera ni es el autor de la raíz (muro, tema, búsqueda). Ver [[0041-moderacion-posterior]].
- **h. Endpoint del espacio (R10).** `GET /api/tenant/courses/{courseId}/forum/space` → `{courseId, writable, reopened, canPost, canAnnounce, canModerate, canReopen}` (por `ForumAccess.requireView`), porque la interfaz no tenía otra forma de conocer permisos y estado de solo lectura.
- **i. Límite de adjuntos.** El tope de bytes vive en `app.storage.forum.max-attachment-bytes` (`S3_FORUM_MAX_ATTACHMENT_BYTES`, 10 MiB; efectivo = mínimo con el tope técnico de material), no en `app.forum.*` (R2). Tipos: png, jpeg, webp, gif, pdf y texto plano; vídeo, SVG, exceso de tamaño y tipo que no coincide responden 422 `ASSET_INVALID`. `app.forum.*` contiene `edit-window`, `report-retention`, `cleanup-delay`, `cleanup-initial-delay`, `default-page-size` y `max-page-size`.
- **j. Huérfanos y cuota (R9).** La limpieza periódica también borra los assets `FORUM_ATTACHMENT` `READY` de más de 24 h sin mensaje (cada uno bajo el mismo bloqueo asesor `forum-attachment:<id>` que adjuntar y tras volver a comprobarlo, así un mensaje que se publica a la vez no pierde su adjunto); los `PENDING` abandonados los barre el trabajo de assets existente; `CourseDeleted` limpia los adjuntos del curso. **No se construyó cuota ni límite de subida** (decisión abierta, ver `memory/tasks/backlog.md`).
- **k. Forma de la búsqueda.** `GET /search` devuelve `{items:[{topicId, postId, topicTitle, snippet, author, createdAt, category}], nextCursor}`; `postId` y `snippet` son nulos en un acierto solo de título (moderadores y autor de la raíz oculta) y `topicTitle` es nulo en una respuesta de un tema con raíz oculta. El `snippet` es texto plano y el cursor codifica el rango con los bits IEEE-754.
- **l. Respuestas de moderación.** Reportar exige `forum:post` y un espacio escribible (como cualquier escritura: 403 sin la capability, 409 `FORUM_READ_ONLY` en solo lectura); responde 200 sin cuerpo. Ocultar/desocultar: el mensaje. Fijar/cerrar: el resumen del tema. Resolver reporte y reabrir/cerrar la comunidad: 204. Motivo obligatorio de 1..500 caracteres. Una escritura en un espacio de solo lectura responde 409 `FORUM_READ_ONLY` (`error.forum.read-only`).
- **m. Acceso.** Fallo de visibilidad ⇒ 404; usuario que ve el curso pero carece de `forum:post`/`forum:announce` ⇒ 403. Un curso oculto o no matriculado sin `forum:moderate` ⇒ 404.
- **n. Límites conocidos.** Los avisos ya no reenvían el título de una raíz oculta o eliminada (R8): `forum.reply` no se envía en ese caso, `forum.moderated` de una respuesta cita el extracto de la propia respuesta y el de cerrar un tema con la raíz oculta o eliminada cita el extracto de la raíz (lo recibe su autor); `SafeUrlPolicy` rechaza `<letra`, `]:` y `][`; el borrado de la raíz por su autor (sin contenido oculto) elimina las respuestas ajenas; los controles de formato (Cf) y la longitud en unidades UTF-16 no se endurecieron. Detalle y seguimiento en `memory/tasks/backlog.md`.
