# Tareas (actividad `assignment`)

Fecha: 2026-10-13 · Estado: spec para revisión · Referencia: [[moodle-tareas]] (`mod/assign` 5.0) y el patrón de actividad del foro (V19).

## Intención

El docente puede añadir a una sección del curso una **tarea**: enunciado, fechas y tipo de entrega. El estudiante la
entrega (archivos, texto en línea y/o enlace) desde el aula; el docente revisa las entregas en un panel, califica y
deja feedback; el estudiante ve su nota y comentarios y la tarea cuenta para su progreso.

**Éxito:** un docente crea una tarea en menos de un minuto; un estudiante la entrega desde el aula sin salir de
ella; el docente ve quién entregó, quién está tarde y qué falta calificar, y califica sin descargar nada; el
estudiante recibe aviso al ser calificado.

## Decisiones tomadas

| Tema | Decisión |
|---|---|
| Alcance v1 | **Núcleo**: instrucciones, fechas, entrega, un intento, calificación numérica con feedback en texto, panel docente. Sin grupos, rúbricas, calificación ciega, flujo de calificación ni plagio. |
| Tipos de entrega | Archivos, texto en línea y enlace; el docente habilita uno o varios. |
| Edición | El estudiante puede **reemplazar su entrega hasta que se califique**. Sin borradores: al guardar queda entregada. |
| Tardía | Pasada la fecha de entrega se marca «tardía» (cálculo en servidor). Con **fecha límite** opcional, después no se acepta. Antes de la apertura no se acepta. |
| Notas | Puntos sobre un máximo (0–1000, 2 decimales) guardados **en la entrega**. El libro de calificaciones es un subproyecto posterior que consumirá un evento de dominio. |
| Visibilidad de la nota | Inmediata al guardar la calificación, con aviso al estudiante. |
| Progreso | **Entregar** completa el ítem (`ProgressRecorder`), sin esperar la calificación. |
| Integración | Nuevo `ItemKind.ASSIGNMENT` en `course_item`, mismo patrón que `FORUM`: la crea el módulo `assignment` con `Materials.createActivityItem`; publicar, programar, ordenar y borrar usan las rutas normales del material. |

## Modelo de datos (Flyway V24)

Todas las tablas con `tenant_id`, RLS forzada y sin `GRANT` (como V9+).

- `course_item`: `kind` admite `'ASSIGNMENT'` (sin página, archivo, enlace ni vídeo; mismo CHECK que `FORUM`).
- `assignment_activity` (1:1 con el ítem): `item_id` (PK/FK `course_item` ON DELETE CASCADE), `instructions` (texto, ≤ 10 000),
  `accept_files`, `accept_text`, `accept_link` (al menos uno), `max_files` (1–10), `max_file_bytes`, `max_words`
  (nullable), `open_at`, `due_at`, `cutoff_at` (nullable; `open_at ≤ due_at ≤ cutoff_at`), `max_points`
  (`numeric(6,2)`, >0), `reminder_sent_at`.
- `assignment_submission`: `id`, `item_id` FK, `user_id` FK, `text`, `link_url`, `submitted_at`, `updated_at`,
  `late` (boolean, fijada al entregar), `points` (nullable), `feedback` (nullable), `graded_by`, `graded_at`;
  `UNIQUE (item_id, user_id)`. Un intento por estudiante: reabrir/intentos añadirá `attempt` a la clave.
- `assignment_submission_file`: `submission_id` FK ON DELETE CASCADE, `asset_id` FK, `position`.
- `asset.purpose`: nuevo `ASSIGNMENT_SUBMISSION` (privado, tope propio, no cuenta en la cuota de material; igual que
  `FORUM_ATTACHMENT`).

## Reglas de negocio

- **Quién entrega:** usuario matriculado con rol de estudiante y la tarea visible (ítem y sección vivos). Los
  editores no entregan.
- **Ventana:** `now < open_at` ⇒ 409 cerrada; `cutoff_at` pasado ⇒ 409; entre `due_at` y `cutoff_at` ⇒ se acepta con
  `late = true`. Reemplazar una entrega ya tardía no la vuelve a tiempo (se conserva `late`).
- **Edición:** permitida mientras `graded_at IS NULL`. Calificada ⇒ 409 salvo que el docente **devuelva** la entrega
  (borra puntos y feedback), lo que la deja editable otra vez.
- **Validación:** al menos un contenido según los tipos habilitados; límite de palabras y de archivos; enlace
  `https` por la política de enlaces existente (`LinkPolicy`); archivos por el flujo de subida de activos
  existente con el nuevo propósito.
- **Calificación:** `0 ≤ points ≤ max_points`; solo editores del curso (`course:update`); feedback ≤ 10 000.
  Cambiar `max_points` con entregas calificadas se rechaza si alguna nota lo excede.
- **Borrado:** al borrar el ítem o el curso caen en cascada actividad, entregas y filas de archivo; antes se borran
  los `asset` (objeto S3 tras el commit), como `ActivityItemCleanup` en el foro.

## API (HTTP, REST)

Estudiante:
- `GET /courses/{c}/assignments/{item}` — configuración + mi entrega + estado (`OPEN|LATE|CLOSED|SUBMITTED|GRADED`).
- `PUT /courses/{c}/assignments/{item}/submission` — `{ text?, linkUrl?, assetIds[] }`; crea o reemplaza.

Docente:
- `POST /courses/{c}/sections/{s}/assignments` — crea ítem + configuración (borrador).
- `PATCH /courses/{c}/assignments/{item}` — edita configuración.
- `GET /courses/{c}/assignments/{item}/submissions?status&cursor` — participantes matriculados con su estado
  (`NOT_SUBMITTED|SUBMITTED|LATE|GRADED`), puntos y fecha; paginación por cursor.
- `GET /courses/{c}/assignments/{item}/submissions/{userId}` — detalle con archivos (URL firmada de descarga).
- `PUT /courses/{c}/assignments/{item}/submissions/{userId}/grade` — `{ points, feedback }`.
- `DELETE …/grade` — devolver la entrega.

Descargas por URL firmada de corta vida del almacenamiento privado; el servidor valida pertenencia al curso.

## Eventos y avisos

- Evento de dominio `AssignmentSubmitted` / `AssignmentGraded` (para el libro y el progreso futuros).
- Tipos de aviso nuevos (registro en `NotificationTypes`, texto en es/en): `assignment.graded` (al estudiante),
  `assignment.reminder` (a quien no ha entregado, antes de `due_at`; tarea programada como `ActivityDeadlines`),
  `assignment.submitted` (a docentes; modo por defecto apagado para no saturar).
- `ProgressRecorder.activityParticipated` se reutiliza al entregar (sin dependencia nueva material→assignment: la
  dirección es assignment→material, como el foro).

## Frontend

- **Aula del estudiante:** `ItemContent` renderiza `AssignmentPanel` para `ASSIGNMENT`: enunciado, fechas con
  estado, formulario según tipos habilitados (subida de archivos reutilizando el componente de carga, textarea con
  contador de palabras, campo de enlace), entrega actual con «Reemplazar», y la nota con feedback cuando exista.
- **Editor del docente:** `AddMenu` gana «Tarea» → `AddAssignmentDialog` (título, enunciado, tipos, máximos, fechas,
  puntos). La fila del editor muestra el icono de tarea y un chip «N por calificar».
- **Panel de entregas:** ruta `/courses/{id}/assignments/{itemId}` (docente): tabla con filtro por estado,
  entregas con descarga, y panel de calificación (puntos, feedback, «Devolver»).
- Textos es/en, accesibilidad (estados en texto, foco, teclado), presupuesto de bundle ≤ 300 KB con carga
  diferida del panel docente.

## Pruebas

Backend: reglas de ventana (apertura, tardía, límite), edición hasta calificar y devolución, validación por tipo,
rango de puntos, aislamiento entre instituciones y entre cursos, cascada de borrado con assets, avisos y progreso,
`ModularityTest`. Frontend: panel del estudiante por estado, formulario por tipos, panel docente (filtros,
calificar, devolver), diálogo de creación, regresión del editor y del aula.

## Fuera de alcance de v1

Intentos múltiples y reabrir, prórrogas y excepciones por usuario/grupo, entrega grupal, flujo de calificación y
marcadores, calificación ciega, rúbricas, PDF anotado, descarga ZIP y hoja CSV, penalización por tardía, plagio,
libro de calificaciones, copias de seguridad de entregas (solo se respalda la configuración; ver riesgos).

## Riesgos y preguntas abiertas

- **Respaldo:** el respaldo nativo del curso debe incluir la configuración (si no, el ítem queda sin fila de
  actividad); las entregas quedarían fuera, igual que `item_progress` (ruling R2). Confirmar en el plan cómo
  trata hoy `forum_activity` el contributor y copiar el patrón.
- **Cuota de archivos:** las entregas no cuentan en la cuota de material; un tope propio por archivo y por tarea
  evita abusos, pero conviene una cuota de entregas por institución más adelante.
- **Permiso de calificar:** v1 usa `course:update` (quien edita el curso). Una capacidad propia
  (`assignment:grade`) para ayudantes queda para cuando exista la UI de roles por curso.
- **Notas sin libro:** al llegar el libro habrá que sembrarlo desde `assignment_submission` (migración o reproducir
  `AssignmentGraded`); el modelo guarda `graded_at` para facilitarlo.
- **Descargas:** las URL firmadas deben caducar pronto y no filtrarse en logs; revisar el patrón de `FORUM_ATTACHMENT`.
