# Progreso del estudiante en el curso (subproyecto P)

Fecha: 2026-10-13 · Estado: spec para revisión · Parte 1 de 3 del rediseño de la pantalla del curso
(P progreso → A aula del estudiante → E editor del docente).

## Intención

El aula (A) y el editor (E) estilo Coursera/Udemy necesitan saber qué ha visto cada estudiante. Hoy no existe
progreso. P entrega el **dato y su API**, sin cambio visual: miniaturas, índice lateral y checks son de A y E.

**Éxito:** un estudiante matriculado acumula progreso automáticamente al ver vídeos y abrir material; puede
reanudar donde se quedó; ve su % de curso; quien gestiona matrículas ve el % por estudiante en Participantes.

## Decisiones tomadas

| Tema | Decisión |
|---|---|
| Qué es «completado» | Vídeo: ≥ 90 % de la duración realmente reproducida (saltar al final no cuenta). Archivo y enlace: al abrirlo. Foro: al publicar un mensaje en él. El estudiante puede marcar/desmarcar a mano. |
| Quién ve el progreso | El estudiante el suyo; quien ya ve matrículas (`canViewEnrolments`) ve el % por estudiante en Participantes. Sin reporte nuevo. |
| Modelo | Latido del cliente + decisión del servidor (no «el cliente decide»; no registro de tramos). |
| Ítem despublicado/oculto/borrado | Deja de contar en el %; la fila se conserva (se borra solo con el ítem). |
| Alcance de registro | Solo matriculado como aprendiz que **no** puede editar el curso. El docente que prueba no genera datos. |

## Modelo de datos — `V23__item_progress.sql`

Tabla `item_progress`:

| Columna | Tipo | Nota |
|---|---|---|
| `tenant_id` | uuid NOT NULL → `tenant(id)` ON DELETE CASCADE | RLS |
| `user_id` | uuid NOT NULL | |
| `item_id` | uuid NOT NULL → ítem de material, ON DELETE CASCADE | |
| `course_id` | uuid NOT NULL | para el % por curso sin unir |
| `watched_seconds` | integer NOT NULL DEFAULT 0 | acumulado, tope = duración |
| `last_position` | integer NOT NULL DEFAULT 0 | segundos, para reanudar |
| `duration_seconds` | integer NULL | solo si el ítem no la trae (YouTube) |
| `completed_at` | timestamptz NULL | |
| `completed_by` | text NULL | `AUTO` o `MANUAL` |
| `last_beat_at` | timestamptz NULL | para topar el delta |
| `updated_at` | timestamptz NOT NULL DEFAULT now() | |

- Clave primaria `(tenant_id, user_id, item_id)`; índice `(tenant_id, course_id, user_id)`.
- `ENABLE` + `FORCE ROW LEVEL SECURITY` con política `tenant_isolation` (`app_current_tenant()`), como `forum_post_embedding`.
- La limpieza al borrar un ítem es la cascada de FK (el evento `ItemDeleted` ya existe si hiciera falta algo más).

## API (módulo `material`, prefijo `/api/tenant`)

| Método y ruta | Cuerpo / resultado | Permiso |
|---|---|---|
| `PUT /courses/{courseId}/items/{itemId}/progress` | `{deltaSeconds, position, duration?}` → `{completed, position}` | aprendiz matriculado |
| `POST /courses/{courseId}/items/{itemId}/progress/complete` | marca completado (abrió, publicó, manual) | aprendiz matriculado |
| `DELETE /courses/{courseId}/items/{itemId}/progress/complete` | desmarca (conserva posición) | aprendiz matriculado |
| `GET /courses/{courseId}/progress` | `{tracked, course, sections, items}`; `tracked=false` (200) si quien llama edita o no está matriculado | quien ve el curso |
| `GET /courses/{courseId}/progress/participants?userIds=a,b` | `[{userId, done, total, percent}]` para los `userIds` pedidos (máx. 100) que estén matriculados | `canViewEnrolments` |

Errores: 404 si el ítem no es del curso o no es visible para el estudiante (sin revelar existencia); 403 sin
matrícula de aprendiz; 422 en cuerpo inválido (delta negativa, posición fuera de rango).

## Reglas del servidor

1. **Elegibilidad:** el llamador tiene matrícula de aprendiz y no tiene permiso de edición del curso; si no, 403 (latido) o sin efecto en el hook de eventos.
2. **Delta acotada:** `delta_efectiva = min(deltaSeconds, 30, segundos_desde(last_beat_at) + 2)`; el primer latido usa 30. Nunca negativa.
3. **Tope:** `watched_seconds = min(watched_seconds + delta_efectiva, duración)`. Duración = `video.durationSeconds` del ítem; si es nula, la `duration` del latido (1 ≤ d ≤ 86 400) se guarda una vez.
4. **Completado automático:** al llegar `watched_seconds ≥ 0,9 × duración` y `completed_at IS NULL` ⇒ `completed_at = now()`, `completed_by = AUTO`.
5. **Monótono:** ningún latido des-completa. Solo `DELETE …/complete` lo hace; luego el vídeo puede volver a completarse por visionado.
6. **Posición:** `last_position` se guarda siempre (acotada a la duración); si ya completó y vuelve a ver, se actualiza igual.
7. **% de curso:** `done / total` sobre ítems `PUBLISHED` cuya sección es visible a estudiantes (misma regla que `visibleToStudents`); `total = 0` ⇒ `percent = 0`. Secciones igual.
8. **Archivo/enlace:** `POST …/complete` al abrirse. **Foro:** el evento de mensaje publicado en el espacio del ítem dispara el completado (se reutiliza un evento del foro; ver riesgo abierto: `ActivityPostPublished` solo existe para actividades, hay que confirmar o añadir el de los ítems de tipo foro).

## Frontend (`src/lib/progress`)

- `useProgressBeacon(item)`: S3 con `timeupdate` del `<video>`; YouTube y Bunny por `postMessage` directo (sin cargar sus scripts). Latido cada ~15 s de reproducción real, y al pausar, terminar u ocultar la pestaña (`fetch` con `keepalive`, para conservar las cabeceras de sesión del BFF).
- Reanudar: el reproductor abre en `position`; el `?t=` del enlace manda sobre él.
- `useCourseProgress(courseId)`: TanStack Query sobre `GET …/progress`, invalidada por cada completado.
- Un latido fallido se descarta en silencio y reintenta en el siguiente; el progreso **nunca** bloquea ni rompe la reproducción.
- En P solo se crean los hooks, el cliente de la API y el cableado en `VideoPlayer`/`ItemViewer`; sin UI nueva salvo el % en la pestaña Participantes.

## Pruebas

- **Servicio:** delta acotada por tiempo real, tope por duración, umbral 90 %, monotonicidad, desmarcar y volver a completar, duración nula, ítems despublicados fuera del %.
- **Seguridad:** RLS entre tenants; docente no registra; estudiante no lee ni escribe lo ajeno; 404 en ítem de otro curso o no visible.
- **API/flujo:** latidos → completado → `GET progress` coherente; participantes paginados y permiso.
- **Frontend:** hook con reproductor simulado (latidos periódicos, sendBeacon al ocultar, reanudar, fallo silencioso).
- **Migración:** aplica sobre una copia con datos y no afecta a las tablas existentes (aditiva).

## Fuera de alcance de P

Aula del estudiante, índice lateral, miniaturas, checks visibles, editor compacto (A y E); reporte detallado
exportable por ítem; certificados o requisitos de finalización; progreso de actividades calificadas (hay
`ActivityPostPublished` y gamificación aparte).

## Riesgos y preguntas abiertas

- **IFrame API de YouTube y player.js de Bunny** necesitan sus scripts (CSP `script-src`): verificar y añadir los orígenes mínimos.
- **Latido con CSRF/BFF:** `sendBeacon` no manda cabeceras; confirmar que el BFF de Cloudflare lo acepta o usar `fetch keepalive`.
- **Duración de YouTube** puede faltar en los datos: se cubre con la del latido, verificar en el reproductor real.
- **Evento del foro:** confirmar qué evento se publica al responder en un ítem de tipo foro del material; si no existe, P lo añade (aditivo) en `ForumTopicService`.
