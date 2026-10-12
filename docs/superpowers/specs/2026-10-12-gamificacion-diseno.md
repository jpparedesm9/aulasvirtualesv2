# Gamificación del foro (insignias privadas) — diseño

Fecha: 2026-10-12 · Estado: diseño aprobado en conversación; spec pendiente de revisión · ADR previsto: [[0046-insignias-por-eventos-del-foro]]

Base de código: `main` en `a08b850` (última migración: V19; módulo `forum` con actividades ya fusionado). Rama de trabajo: `feature/gamificacion`. Es el **subproyecto 4a de 4** ([[foro-hoja-de-ruta]]): el proyecto 4 se descompone en 4a gamificación, 4b búsqueda semántica y 4c comentarios anclados al vídeo; cada uno con su spec, plan e implementación.

## 1. Problema y objetivo

El foro académico ya mide la participación (mensajes, puntualidad respecto de `due_at`, respuesta aceptada), pero el estudiante no recibe ningún reconocimiento por ella. Objetivo del usuario: **más participación en el foro** (no retención general ni diferenciación del producto). Mercado inicial: educación formal, donde un ranking público es un riesgo; por eso el reconocimiento es **privado** y se basa en conductas, no en cantidad.

**Fuera de alcance (a propósito):** puntos o niveles, tablas de posiciones, insignias visibles para los compañeros, insignias manuales del docente, aviso por correo, revocar insignias, reconciliación periódica (si falla un otorgamiento, la insignia no se concede hasta que haya un trabajo de reconciliación; queda en el backlog), insignias fuera del foro, impacto en calificaciones, catálogo configurable por la institución.

## 2. Decisiones

| # | Decisión | Origen |
|---|---|---|
| G1 | Meta: más participación en el foro (no retención general ni diferenciación) | usuario |
| G2 | Solo ve las insignias su dueño; el docente las ve por estudiante en el informe de participación; los compañeros no | usuario |
| G3 | Catálogo fijo de 3 insignias: `FIRST_PARTICIPATION`, `ON_TIME_5`, `ACCEPTED_ANSWER` | usuario |
| G4 | Al ganar: aviso en la campana por defecto (`IN_APP`, no obligatorio: el estudiante puede optar por correo en sus preferencias) y aparece en el perfil | usuario |
| G5 | Se otorgan por eventos del foro, tras el commit y en transacción propia (enfoque 1) | usuario |
| G6 | Módulo nuevo `gamification`, sin dependencia desde `forum` (los eventos son el único acoplamiento) | diseño |
| G7 | Las insignias son por persona dentro de la institución (no por curso) y no se revocan | diseño |

## 3. Modelo de datos (`V20`, RLS forzada por institución)

- `badge_award(id uuid pk, tenant_id, user_id → app_user ON DELETE CASCADE, badge_code text CHECK (FIRST_PARTICIPATION | ON_TIME_5 | ACCEPTED_ANSWER), awarded_at timestamptz, course_id uuid null, space_id uuid null)`, `UNIQUE (user_id, badge_code)`. `course_id`/`space_id` solo informativos (sin FK entre módulos: la actividad puede borrarse y la insignia permanece).
- `activity_mark(user_id → app_user ON DELETE CASCADE, space_id uuid, tenant_id, on_time boolean, first_post_at timestamptz)`, `UNIQUE (user_id, space_id)`. Una fila por estudiante y actividad en la que participó; `on_time` lo fija el **primer** mensaje del estudiante en esa actividad y no cambia después.
- Misma política RLS (`app_current_tenant()`) y forma de las migraciones V17–V19 (privilegios, `FORCE ROW LEVEL SECURITY`); las dos tablas entran en la prueba de invariantes de RLS existente (`RlsInvariantTest`).

## 4. Fronteras entre módulos

- `forum` publica dos eventos **públicos** en el paquete raíz `cloud.aulasvirtuales.lms.forum` (hoy vacío salvo `package-info`):
  - `ActivityPostPublished(UUID userId, UUID courseId, UUID spaceId, UUID postId, boolean onTime)`: al publicar un tema o una respuesta en un espacio `ACTIVITY` (no en el muro) por alguien **sin** capacidad de moderar en ese contexto (`!ctx.canModerate()`). `onTime` = `due_at` existe y `created_at <= due_at` (mismo cálculo que `ActivityDeadlines`, comparación inversa de «tarde»); sin `due_at`, `onTime = false`.
  - `AnswerAccepted(UUID authorId, UUID accepterId, UUID courseId, UUID spaceId, UUID postId)`: al aceptar una respuesta (solo cuando cambia la marca, como el aviso `forum.answer-accepted`).
- `gamification` (paquete raíz con su API pública: `Badges`; implementación en `internal`) depende de `forum` solo por esos eventos, de `notification` (`Notifications.publish`, `NotificationTypes`), de `enrollment` (`Enrollments.enrolledStudentIds`) y de `identity` (nombres solo si hace falta). `forum` **no** depende de `gamification` (evita el ciclo): el informe de participación no cambia en el backend.
- **Entrega de los eventos.** El proyecto no usa `@TransactionalEventListener` (la tabla `event_publication` de Spring Modulith no existe: un listener transaccional haría fallar el commit; ver el comentario de `MaterialService.onVideoStatusChanged`). El oyente es un `@EventListener` que registra una sincronización `afterCommit` y ejecuta el otorgamiento en una **transacción nueva** con el contexto de institución (`TenantContext`) restablecido, igual que ese patrón. Sin sincronización activa (pruebas, trabajos) se ejecuta de inmediato en transacción nueva. Un fallo se registra (solo la clase de la excepción) y **no** afecta al mensaje del estudiante.

## 5. Reglas de otorgamiento

| Insignia | Regla |
|---|---|
| `FIRST_PARTICIPATION` | llega el primer `ActivityPostPublished` del estudiante en la institución |
| `ON_TIME_5` | tras registrar la marca de una actividad (`INSERT … ON CONFLICT DO NOTHING` en `activity_mark`), el estudiante tiene **5 o más** marcas con `on_time = true` |
| `ACCEPTED_ANSWER` | llega el primer `AnswerAccepted` con `authorId <> accepterId` |

- Cada concesión es `INSERT … ON CONFLICT (user_id, badge_code) DO NOTHING`; solo si la fila se insertó se publica el aviso (idempotente: dos eventos iguales dan una insignia y un aviso).
- Una actividad sin `due_at` cuenta como participación pero no como «a tiempo». Si el primer mensaje del estudiante fue tarde, esa actividad no cuenta para `ON_TIME_5` aunque después publique a tiempo.
- No se revoca nada: borrar u ocultar el mensaje, quitar la aceptación, borrar la actividad o terminar el curso no afectan lo ganado. Un docente (o cualquiera con capacidad de moderar) nunca recibe estos eventos.
- El otorgamiento por evento no recupera eventos perdidos (reinicio entre el commit y el oyente, fallo del oyente): se asume y se documenta; la reconciliación queda en el backlog.

## 6. API HTTP (BFF `/bff/tenant/…`, sesión del usuario)

- `GET /gamification/me/badges` → `{items:[{code, earned, awardedAt|null, progress:{current, target}|null}]}` en el orden fijo del catálogo; `progress` solo para `ON_TIME_5` (`current` = marcas a tiempo, tope visual `target`=5). Cualquier usuario autenticado de la institución ve **solo las suyas**.
- `GET /courses/{courseId}/gamification/students` → por cada estudiante matriculado con matrícula efectiva (`Enrollments.enrolledStudentIds`): `{userId, badges:[codes]}`. Exige `forum:moderate` o `course:update` en el curso (404 si el curso no existe o es de otra institución). Devuelve como máximo 5 000 estudiantes (cursos mayores no se contemplan en la primera versión; se anota en el ADR) y no incluye correos.
- Los textos de la API son códigos; los nombres y las pistas de las insignias son i18n del frontend.

## 7. Avisos

Tipo nuevo `gamification.badge-earned`: modo `IN_APP`, no obligatorio. Lo registra un `NotificationTypes` del módulo; textos `notification.gamification.badge-earned.*` en `messages*.properties` (es/en), con el título de la insignia como parámetro; enlace `/profile#badges`. La insignia y su aviso se escriben en la **misma** transacción nueva: si el aviso falla, se revierte también la insignia y el estudiante la recibirá con su próxima participación (no hay reintento automático; límite documentado en el ADR).

## 8. Interfaz

- `/tenant/profile`: sección «Mis insignias» (diferida con `next/dynamic`, componente propio) con las 3 insignias: ganada (nombre, fecha) o bloqueada (nombre, pista de cómo ganarla y, en «A tiempo», el progreso «n de 5» con texto y `aria-valuenow`, no solo color). Si la lista falla se muestra el error sin ocultar el resto del perfil (patrón `isError` + datos de TanStack v5). Ancla `#badges`.
- Página de participación del docente: nueva columna «Insignias» (iconos con texto alternativo y nombre) que pide `GET /courses/{courseId}/gamification/students`; si esa petición falla, la tabla sigue mostrándose sin la columna y con un aviso discreto.
- Paridad es/en completa; axe en las dos superficies; presupuesto de bundle: el perfil hoy 275 KB, la página de participación 244 KB; ninguna ruta puede acercarse a 300 KB (la más pesada, `/tenant/admin/site`, 298 KB, no se toca).

## 9. Seguridad

- RLS forzada en las dos tablas; el controlador resuelve siempre el usuario de la sesión (nunca un `userId` del cliente para `me/badges`).
- La vista del docente exige `forum:moderate` o `course:update`, valida que el curso pertenece a la institución y devuelve solo códigos de insignia de estudiantes matriculados en **ese** curso.
- Los eventos solo llevan identificadores; los avisos solo el nombre de la insignia (sin contenido de mensajes).
- Sin entrada de texto libre del usuario: no hay riesgo de inyección en este módulo.

## 10. Pruebas (TDD por tarea)

Backend (Testcontainers): concesión idempotente de cada insignia (dos eventos → una fila y un aviso); `FIRST_PARTICIPATION` con el primer mensaje en una actividad y no con el muro; `ON_TIME_5`: 4 actividades a tiempo no bastan, la 5.ª sí; actividad sin `due_at` no cuenta; primer mensaje tarde y luego a tiempo no cuenta; dos mensajes en la misma actividad no duplican la marca; `ACCEPTED_ANSWER` solo con `authorId <> accepterId` y solo la primera vez; docente/moderador no recibe eventos ni insignias; borrar el mensaje/actividad no revoca; el fallo del oyente no afecta a la publicación del mensaje (el foro sigue devolviendo 201); la transacción nueva restablece el contexto de institución (RLS: nadie ve las insignias de otra institución); `me/badges` devuelve solo las propias y el progreso correcto; la vista del docente exige el permiso, devuelve 404 para un curso ajeno y solo estudiantes del curso; el aviso respeta el modo `IN_APP` y las preferencias; `RlsInvariantTest` y `ModularityTest` incluyen el módulo nuevo; completitud de textos de avisos.
Frontend: sección «Mis insignias» (ganada/bloqueada/progreso, error que no oculta el perfil, axe); columna «Insignias» (carga, fallo parcial, axe); paridad es/en; presupuesto de bundle.

## 11. Retención, despliegue y entrega

- Migración V20 aditiva (dos tablas nuevas, sin tocar tablas existentes): no bloquea el despliegue ni requiere probar contra una copia de producción más que el procedimiento habitual.
- Despliegue: reconstruir `app` ×2 y los Workers; sin ajustes nuevos de configuración. Depende de que el foro académico (V19) esté desplegado antes.
- Entrega con el mismo proceso: plan → ejecución por subagentes con revisión por tarea → revisión final → ADR 0046, `docs/deploy.md`, guion `memory/tasks/0005-despliegue-gamificacion.md`, estado y aprendizajes en la memoria de Obsidian.

## 12. Riesgos y puntos abiertos

- **Evento perdido = insignia no concedida** (reinicio entre el commit y el oyente, fallo del oyente). Mitigación futura: trabajo de reconciliación que recalcule desde el foro; en el backlog.
- **Acoplamiento por eventos sin garantía de entrega** (por no usar el registro de Spring Modulith); aceptado como en `MaterialService`.
- **Umbral de «A tiempo» (5)** es una constante de código, no un ajuste; ajustable en una versión posterior.
- **Docentes no ven el avance de un estudiante concreto**, solo qué insignias tiene; suficiente para el objetivo.
- **El bundle del perfil** es el único margen a vigilar (275 KB).

## 13. Enmiendas durante la ejecución

Cambios respecto al texto anterior, decididos durante la ejecución del plan (ADR `memory/decisions/0046-insignias-por-eventos-del-foro.md`):

- **R2 — cola acotada (§4, §5).** El otorgamiento no corre en la hebra de la petición dentro de `afterCommit`: la revisión de la Tarea 3 mostró que retenía una segunda conexión mientras la del foro seguía tomada (con el pool de 8, una ráfaga podía parar la instancia ~30 s). `afterCommit` solo encola en `BadgeDispatcher` (2 trabajadores, cola de 1000, `AbortPolicy`: con la cola llena o al apagar descarta y registra); un trabajador concede en una transacción nueva con la institución restablecida. Sin sincronización activa se concede de inmediato. Un evento descartado no se recupera (§12).
- **`AcceptanceService` omite `AnswerAccepted` si el autor de la respuesta puede moderar** (`ForumAccess.canModerate`), además de cuando no tiene cuenta; así quien modera nunca gana, igual que al publicar (§5).
- **Aviso (§7, G4).** `gamification.badge-earned` está registrado `IN_APP` y no obligatorio: llega a la campana por defecto y el estudiante puede optar por correo en sus preferencias (el frontend ofrece `ALL`).
- **Ruta (§6, §8).** La ruta real es `/courses/{courseId}/gamification/students` (`GamificationController`); `/gamification/me/badges` no cambia.
- **Respaldos (§11).** `BackupFlowTest` excluye `badge_award` y `activity_mark`: las insignias no se restauran con un respaldo (coherente con las tablas del foro).
- **Vista del docente (§6, §9).** `GET /courses/{id}/gamification/students` exige `forum:moderate` o `course:update` en el nodo del curso y **no** pasa por `ForumAccess.requireView`, a diferencia del informe de participación; máximo 5 000 estudiantes, ordenados por el texto del id, con truncado silencioso.
- **`Badges` no se creó (§4).** La interfaz pública quedó fuera (YAGNI): ningún otro módulo lee insignias.
- **Detalles de §5/§7 fijados al implementar:** un aviso que falla revierte también la marca de actividad; el nombre de la insignia queda fijado en el idioma del destinatario al conceder; `first_post_at` es la hora de la concesión.
