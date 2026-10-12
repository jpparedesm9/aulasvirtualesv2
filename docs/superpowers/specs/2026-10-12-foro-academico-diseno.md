# Foro académico (foro como actividad del curso) — diseño

Fecha: 2026-10-12 · Estado: diseño aprobado en conversación; spec pendiente de revisión · ADR previstos: [[0042-motor-del-foro-por-espacio-y-actividad]], [[0043-responde-primero-filtro-de-lectura]], [[0044-informe-de-participacion-y-csv]] · Migración `V19__forum_activity.sql` · Plan: `docs/superpowers/plans/2026-10-12-foro-academico.md` (por escribir)

Base de código: `main` en `d8ce499` (última migración: V18; módulo `forum` con el muro del curso ya fusionado). Rama de trabajo: `feature/foro-academico`. Es el **proyecto 3 de 4** ([[foro-hoja-de-ruta]]): (1) notificaciones y (2) comunidad del curso, hechos; (3) **foro académico — esta spec**; (4) IA y diferenciación.

## 1. Problema y objetivo

La comunidad es un muro libre. Un docente de educación formal necesita además un foro **dentro del material del curso**: con una consigna, reglas de participación, plazos y un informe de quién participó. **Objetivo:** el foro como actividad (ítem de sección `FORUM`), que reutiliza el motor del muro con otro tipo de espacio, con políticas de participación, fecha límite y cierre, respuesta aceptada, informe de participación con exportación CSV y avisos de plazo.

**Fuera de alcance (a propósito):** calificación y finalización (no existen el libro de calificaciones ni el motor de finalización; la participación por estudiante queda lista para engancharlos), grupos, rúbricas, detección de plagio, aviso al publicar la actividad, edición con historial, comentarios anclados al vídeo y la IA del proyecto 4.

## 2. Decisiones

| # | Decisión | Origen |
|---|---|---|
| D1 | Alcance «foro-actividad sin calificar»: ítem en el material, consigna, 4 políticas, 2 fechas, respuesta aceptada, informe + CSV, avisos | usuario |
| D2 | La actividad es un ítem `FORUM` de `course_item` (orden, borrador/programado/publicado y borrado reutilizados); el módulo `forum` posee el espacio y las reglas | usuario |
| D3 | Políticas `OPEN`, `SINGLE_DEBATE`, `ONE_PER_STUDENT`, `RESPOND_FIRST`; la respuesta aceptada es una opción aparte | usuario |
| D4 | Dos fechas opcionales: `due_at` (blanda, «tarde» solo se marca) y `close_at` (dura, solo lectura) | usuario |
| D5 | Respuesta aceptada: el autor del tema o un moderador; una por tema; marcar otra reemplaza | usuario |
| D6 | El motor se parametriza por espacio (`spaceId`); el muro conserva sus rutas; la configuración de la actividad vive en `forum_activity` 1:1 | usuario |
| D7 | Una actividad por ítem; la política no cambia cuando ya hay mensajes | diseño |
| D8 | Sin capabilities nuevas: `course:update` crea/edita la actividad; `forum:*` ya existentes para participar, moderar y ver el informe | diseño |

## 3. Modelo de datos (`V19`)

Todas las tablas con `tenant_id` y RLS forzada (`tenant_isolation`, sin GRANT).

- **`forum_space`:** el `CHECK` de `kind` admite `ACTIVITY` además de `WALL`. `UNIQUE(course_id)` se sustituye por un índice único parcial `WHERE kind = 'WALL'`.
- **`forum_activity`** `(space_id PK → forum_space ON DELETE CASCADE, tenant_id, item_id UNIQUE → course_item ON DELETE CASCADE, prompt text CHECK (length 1..10000), policy text CHECK ('OPEN','SINGLE_DEBATE','ONE_PER_STUDENT','RESPOND_FIRST'), accept_answers boolean NOT NULL DEFAULT false, due_at timestamptz, close_at timestamptz, reminder_sent_at timestamptz, closed_notified_at timestamptz, created_at)`; `CHECK (due_at IS NULL OR close_at IS NULL OR close_at >= due_at)`.
- **`forum_post`:** `accepted_at timestamptz`, `accepted_by uuid → app_user ON DELETE SET NULL`; índice único parcial por tema `(topic_id) WHERE accepted_at IS NOT NULL` (una aceptada por tema).
- **`forum_topic`:** `seed boolean NOT NULL DEFAULT false` (tema sembrado por el sistema en `SINGLE_DEBATE` y `RESPOND_FIRST`).
- **`course_item`:** el `kind` admite `FORUM` y `course_item_kind_ck` exige que un ítem `FORUM` no tenga página, archivo, enlace ni vídeo.
- Índices: `forum_activity(due_at) WHERE reminder_sent_at IS NULL AND due_at IS NOT NULL`, `forum_activity(close_at) WHERE closed_notified_at IS NULL AND close_at IS NOT NULL`, `forum_topic(space_id, author_id) WHERE NOT seed` (política un tema por estudiante).
- Se actualizan `RlsInvariantTest.EXPECTED` y `BackupFlowTest.excluded` (las tablas nuevas quedan fuera del respaldo, como la comunidad).

## 4. Fronteras entre módulos

- **`material` (API pública nueva, mínima):** `ItemKind.FORUM`; `Materials.createActivityItem(courseId, sectionId, title)` → `itemId` (crea el ítem en borrador al final de la sección; exige `course:update`); `Materials.activityItem(courseId, itemId)` → vista con título, `status`, `publishAt` y si el usuario actual puede verlo; `Materials.renameActivityItem(...)` si se edita el título desde la actividad. `material` **no importa nada de `forum`**.
- **`forum`:** crea el espacio y la actividad con el ítem en una sola transacción; escucha `ItemDeleted` (filtrando `kind == FORUM`) para borrar el espacio (los adjuntos se limpian con el mecanismo de la comunidad: `Assets.delete` antes del borrado en cascada). Visibilidad para un estudiante: ítem publicado (`Materials`) además de la regla de acceso del muro.
- El `ModularityTest` verifica que no hay ciclo.

## 5. API HTTP

El motor existente se expone también bajo `/api/tenant/courses/{courseId}/forum/spaces/{spaceId}/…` (temas, mensajes, ediciones, reacciones, reportes, moderación, búsqueda, adjuntos y `space`). Las rutas actuales del muro no cambian (usan el espacio `WALL`). `ForumAccess.requireView/Write/Moderate/Reopen` aceptan `(courseId, spaceId)`; con `spaceId` ausente resuelven el muro. Un `spaceId` que no pertenece al curso de la ruta responde 404.

| Método y ruta | Qué hace |
|---|---|
| `POST /forum/activities` | Crea ítem + espacio + actividad (+ tema semilla si la política lo pide) en una transacción. Cuerpo: `sectionId, title, prompt, policy, acceptAnswers, dueAt, closeAt`. `course:update` |
| `GET /forum/activities/by-item/{itemId}` | Resuelve el ítem a su `spaceId` con la vista de la actividad: título, consigna, política, fechas, `acceptAnswers`, estado (`UPCOMING`/`OPEN`/`OVERDUE`/`CLOSED`), mi participación (`topics`, `replies`) y los permisos (`SpaceInfo`) |
| `PUT /forum/activities/{spaceId}` | Edita consigna, fechas, `acceptAnswers` y título. La política solo cambia mientras no haya mensajes (si no, 409 `FORUM_POLICY`) |
| `PUT` · `DELETE /spaces/{spaceId}/topics/{id}/accepted` | Marca (cuerpo `{postId}`) o quita la respuesta aceptada: autor del tema o moderador; exige `accept_answers`; reemplaza la anterior |
| `GET /forum/activities/{spaceId}/participation?cursor=&limit=` | Informe paginado: cada estudiante matriculado (incluidos los de participación cero) con `topics`, `replies`, `firstAt`, `lastAt`, `late`, `acceptedAnswers`. `forum:moderate` o `course:update` |
| `GET /forum/activities/{spaceId}/participation.csv` | Mismo informe en CSV (UTF-8 con BOM); tope de 20 000 filas; `Cache-Control: no-store`; `Content-Disposition` con nombre saneado; celdas que empiezan por `=`, `+`, `-`, `@`, tabulación o retorno se prefijan con `'` |

## 6. Reglas de las políticas

Las evalúa un componente propio (`SpacePolicy`, estrategia por política) que consultan `ForumTopicService`, `ForumPostService`, la búsqueda y las vistas:

- **`OPEN`:** como el muro.
- **`SINGLE_DEBATE`:** el tema semilla se crea con la actividad (título = título del ítem, cuerpo = consigna, `seed = true`); los estudiantes no abren temas (403) y solo responden. Los moderadores pueden abrir temas.
- **`ONE_PER_STUDENT`:** cada estudiante abre exactamente un tema no semilla (el segundo da 409 `FORUM_POLICY`); si borra el suyo, puede crear otro. La comprobación y la inserción comparten el bloqueo del espacio para que dos peticiones simultáneas dejen un tema.
- **`RESPOND_FIRST`:** tema semilla como en `SINGLE_DEBATE`. Un estudiante que **no ha publicado** una respuesta en el tema semilla solo ve la consigna: los mensajes de otros no aparecen en el hilo, ni sus conteos, reacciones, adjuntos, búsqueda, informe ni cursor. En cuanto publica, ve todo. Moderadores y docentes siempre lo ven todo. El filtro es un predicado único que aplican las consultas (no un recorte en memoria).
- **Plazos:** `close_at` hace el espacio no escribible (409 `FORUM_READ_ONLY`, la misma regla del curso terminado; ocultar y resolver reportes siguen permitidos). `due_at` no bloquea: un mensaje es «tarde» si `created_at > due_at`.
- **Respuesta aceptada:** solo con `accept_answers`; aceptar y quitar son escrituras (respetan solo lectura) y notifican al autor de la respuesta aceptada.

## 7. Avisos

Tres tipos nuevos en el SPI de notificaciones (`ForumNotificationTypes`):

| Tipo | Modo por defecto | Obligatorio | Destinatarios |
|---|---|---|---|
| `forum.due-reminder` | `ALL` | no | estudiantes matriculados sin participación, 24 h antes de `due_at` |
| `forum.activity-closed` | `IN_APP` | no | estudiantes matriculados sin participación, al llegar `close_at` |
| `forum.answer-accepted` | `IN_APP` | no | autor de la respuesta aceptada (no si se la acepta a sí mismo) |

Un trabajo programado por institución (patrón `ForumScheduler`) busca actividades con `due_at` dentro de las próximas 24 h y `reminder_sent_at IS NULL`, publica el aviso y marca `reminder_sent_at`; análogo para el cierre con `closed_notified_at`. Idempotente y a prueba de reintentos (marca en la misma transacción que la publicación). El tope de 1500 correos por publicación del módulo de avisos aplica.

## 8. Interfaz

- **Material:** el menú «+» de la sección gana «Foro» (diálogo diferido: título, consigna con el editor existente, política con su explicación, aceptar respuestas, fecha límite, cierre). Los ítems `FORUM` se muestran con icono, título e insignia de estado; el visor enlaza a la actividad.
- **Actividad** (`/courses/[id]/community/activities/[itemId]`): el servidor resuelve el ítem a su espacio; reutiliza los componentes del muro con un `spaceId` opcional (lista de temas, tarjetas, composición, tema, reacciones, moderación, búsqueda). Encabezado con consigna, fechas y estado, y una nota de lo que falta por hacer. En `RESPOND_FIRST` el estudiante que no participó ve la consigna y un aviso. Botón «Marcar como aceptada» y tema «resuelto» con insignia. Docentes: «Participación» (tabla ordenable + descarga CSV) y editar actividad.
- Es y en completos; axe sin violaciones; «tarde», «vencido» y «cerrado» siempre con texto.
- **Bundle:** la ruta del curso está en 283 KB (margen 17 KB) y la más pesada, `/tenant/admin/site`, en 298 KB (margen 2 KB); el diálogo, la tabla de participación y las páginas de la actividad van tras `next/dynamic`; no se toca ningún chunk compartido; el gate se comprueba en cada tarea de frontend.

## 9. Seguridad

Todo pasa por `ForumAccess` (404 para quien no ve la actividad; un `spaceId` ajeno al curso, 404); RLS en las tablas nuevas; el filtro de `RESPOND_FIRST` es un único predicado reutilizado en lectura, conteos, búsqueda, informe y avisos; el CSV protege contra inyección de fórmulas y no incluye correos (solo nombre visible y nombre de usuario); mensajes y consignas pasan por `ForumMarkdownValidator`; la consigna de una actividad no publicada no se filtra a estudiantes.

## 10. Pruebas (TDD por tarea)

La suite actual del foro es la red de seguridad del refactor por espacio; se añaden pruebas de aislamiento muro/actividad, la matriz de las cuatro políticas (incl. todos los puntos de fuga de `RESPOND_FIRST`), plazos en el límite exacto, respuesta aceptada (reemplazo, permisos, concurrencia), informe y CSV (participación cero, paginación, tope, fórmulas), creación y borrado transaccional ítem/espacio, visibilidad de ítems no publicados, avisos únicos y tolerantes a fallos por tenant, IDOR entre cursos y espacios, RLS y V19 sobre un esquema con datos. Frontend: Vitest por componente/hook, axe y el gate de bundle.

## 11. Retención, despliegue y entrega

Borrar el ítem o el curso borra la actividad en cascada (adjuntos incluidos); la actividad queda fuera del respaldo. `docs/deploy.md` §16, `infra/smoke-forum.sh` ampliado (solo lectura), ADR 0042–0044 y actualización de la memoria. Antes de desplegar: respaldo y prueba de V19 sobre una copia de producción.

## 12. Riesgos y puntos abiertos

- **Refactor por espacio:** ~20 puntos de llamada de `ForumAccess`; mitigación: suite actual + pruebas de aislamiento; el plan lo trata como la primera tarea, aislada.
- **`RESPOND_FIRST`:** es la parte más delicada (fuga por cualquier consulta que olvide el predicado); se centraliza y se prueba por cada superficie.
- **`course_item` y el editor de contenido:** añadir un `kind` toca el visor, el esquema y los tipos del frontend de material; confirmar en el plan todos los `switch` sobre `ItemKind`.
- **Cierre/recordatorios:** dependen del reloj del servidor y de un trabajo diario/horario; en el plan se fija la cadencia (cada 15 min) y se prueba con el reloj inyectado.
- **Informe:** estudiantes con matrícula suspendida o expirada no cuentan como matriculados.

## 14. Enmiendas durante la ejecución

Cambios respecto a esta spec decididos durante la ejecución del plan (libro mayor `.superpowers/sdd/2026-10-12-foro-academico/progress.md`):

- **R1 — niveles de modelo por tarea:** sonnet para la mayoría, opus para T3, T5, T8, T10 y sus revisiones, haiku para repasos acotados; proceso, no producto.
- **R2 — el ayudante de pruebas que crea espacios `ACTIVITY` (T3/T4) inserta una actividad completa** (ítem `FORUM` publicado + `forum_activity`), porque T5 hace invisible un espacio `ACTIVITY` sin ítem visible (§4).
- **R3 — `adjuntosOfActivityCleanedWithSpace` pasa de T4 a T5**, donde existe la limpieza por `ItemDeleted`.
- **R4 — el informe de participación y el CSV no se filtran por `RESPOND_FIRST`** (§6 lo listaba entre las superficies filtradas): es una superficie solo para docentes.
- **R5 — el aviso `forum.answer-accepted` lo registra y publica T11**, no T9.
- **R6 — los llamadores del foro usan primero `materials.canView(courseId)` (falso ⇒ 404) y luego `activityItem(...)`**; ausente o no visible ⇒ 404 para quien no edita; nunca se captura la `DomainException` (§4).
- **R7 — el enlace de los avisos de un tema de actividad es `/courses/{courseId}/community/activities/{itemId}/{topicId}`** (el notificador solo conocía la URL del muro); `SpaceInfo` gana `spaceId` y `kind`.
- **R8 — `SpaceRef.of` y las sobrecargas por espacio rechazan un `spaceId` nulo** (el muro solo se pide con `wall()`), en lugar de tratarlo como el muro; cada mutación por id documenta que el llamador debe haber validado el id con una búsqueda por espacio.
- **R9 — T5 garantiza que no queda espacio `ACTIVITY` huérfano** (borrado por `ItemDeleted` con limpieza de adjuntos por espacio) y `ForumNotifier` degrada (aviso en el log, sin aviso) si falta la fila de actividad.
- **R10 — el informe pasa primero por `requireView`:** un usuario con solo `course:update`, sin matrícula ni `forum:moderate`, recibe 404 (§5 decía «`forum:moderate` o `course:update`»); los roles docentes por defecto tienen `forum:moderate`.
- **R11 — el aviso de cierre se reclama en silencio si al llegar `close_at` la actividad no está visible**, para que publicarla después no avise de un cierre ya pasado (§7).
- **R12 — la interfaz muestra «Participación» a quien modera o puede editar el curso, y «Editar» solo a quien puede editar el curso**, igual que las reglas del servidor (§8).
- **Además (no numeradas):** `late` es un recuento entero; la respuesta aceptada son solo marcas (no se reordena el hilo); `DELETE …/accepted` también exige `accept_answers`; `reopened_at` no anula `close_at`; `Enrollments.enrolledStudentIds` pasa a ser API pública; el BFF reenvía `Content-Disposition`.
