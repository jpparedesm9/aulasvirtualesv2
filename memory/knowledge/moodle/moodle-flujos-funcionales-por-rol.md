---
tipo: conocimiento
estado: vigente
fecha: 2026-10-06
tags: [moodle, moodle5, funcional, historias-de-usuario, ux, mvp]
---

# Flujos funcionales e historias de usuario por rol

> [!info] Origen
> Recorrido real de Moodle 5.0.11 con tres cuentas (administrador, docente `editingteacher`, estudiante) y 45 capturas en `memory/attachments/moodle-ui/` (ver [[moodle-laboratorio-ejecucion-real]]). Las historias están redactadas para **nuestro MVP** y marcadas con prioridad. Efecto en BD de cada acción: [[moodle-huella-datos-por-flujo]]. Visión de actividades: [[moodle-priorizacion-actividades]].

## Actores y su poder real (permisos concedidos en el contexto del sistema)
| Rol (shortname) | Capabilities `ALLOW` | Contextos asignables | Uso |
|---|---|---|---|
| `manager` | 564 | sistema, categoría, curso | gestiona catálogo y cursos |
| `coursecreator` | 26 | sistema, categoría | crea cursos |
| `editingteacher` ("Teacher") | 462 | curso, **módulo** | diseña y califica |
| `teacher` ("Non-editing teacher") | 216 | curso, módulo | califica/modera, no edita |
| `student` | 80 | curso, módulo | aprende |
| `guest` | 29 (4 `PROHIBIT`) | — | lectura anónima |
| `user` (authenticated) | 137 | implícito | cualquier logueado |
| `frontpage` | 10 | implícito | página de inicio |
El administrador **no es un rol**: `is_siteadmin()` mira `$CFG->siteadmins`. De 756 capabilities, 303 tienen `riskbitmask` (XSS, config, dataloss, spam, privacy…). Detalle: [[moodle-contextos-roles-capabilities]]. El rol "Teacher" sólo puede asignar *Non-editing teacher* y *Student* y sobrescribir permisos de *Non-editing teacher, Student, Guest* (pantalla `06-admin-rol-editingteacher.jpg`).

## Navegación observada
- Barra primaria: Home · Dashboard · My courses · (Site administration si es admin) + campana de notificaciones, mensajes, menú de usuario y conmutador **Edit mode**.
- Curso (5.0): pestañas **Course · Settings · Participants · Grades · Activities · More**; **índice de curso** lateral (drawer) con secciones/actividades; la pestaña *Activities* (`course/overview.php`) es nueva en 5.0 y agrupa por tipo (Assignments, Forums, Resources…) con fechas y estado.
- Administración: pestañas General · Users · Courses · Grades · Plugins · Appearance · Server · Reports · Development, con buscador global de ajustes.

## Historias del administrador
| ID | Historia | Pantalla observada | Prioridad |
|---|---|---|---|
| A1 | Como admin quiero ver estado del sitio y notificaciones de actualización | `01-admin-dashboard`, `02-admin-panel-busqueda` | MVP |
| A2 | Gestionar usuarios (listar, filtrar, crear, suspender) | `04-admin-usuarios` | MVP |
| A3 | Definir roles y capacidades; permitir asignar/sobrescribir/cambiar rol | `05-admin-roles`, `06-admin-rol-editingteacher` | MVP (versión simplificada) |
| A4 | Gestionar categorías y cursos | `07-admin-gestion-cursos` | MVP |
| A5 | Ver y activar plugins | `03-admin-plugins` | v2 (nuestro SPI) |
| A6 | Configurar web services y tokens | `08-admin-webservices` | v2 |
| A7 | Ver tareas programadas y su estado | `09-admin-tareas-programadas` | v2 |
| A8 | Crear informes personalizados | `10-admin-reportbuilder` | v2 |
| A9 | Configurar proveedores de IA | `11-admin-ia-proveedores` | v3 |
| A10 | Exigir MFA con factores ponderados | `12-admin-mfa` | v2 |
| A11 | Gestionar cohortes e insignias del sitio | `13-admin-cohortes`, `14-admin-insignias` | v2 |

## Historias del docente
| ID | Historia | Pantalla observada | Prioridad |
|---|---|---|---|
| D1 | Ver mis cursos y pendientes en un dashboard (línea de tiempo + calendario) | `20-docente-dashboard` | MVP |
| D2 | Activar **modo edición** y reordenar secciones/actividades con "+" y menús ⋮ | `50-docente-modo-edicion` | MVP |
| D3 | Añadir una actividad desde un formulario (nombre, descripción, fechas, calificación, grupos, restricciones, finalización) | `52-docente-form-quiz` | MVP |
| D4 | Ver participantes, filtrarlos y matricularlos (manual/self/cohorte/invitado) | `23-docente-participantes`, `24-docente-metodos-matricula` | MVP |
| D5 | Gestionar grupos y agrupamientos | `29-docente-grupos` | v2 |
| D6 | Configurar el curso (formato, fechas, visibilidad, idioma) | `26-docente-config-curso` | MVP |
| D7 | Componer un cuestionario con preguntas versionadas y aleatorias | `71-docente-quiz-editar`, `27-docente-banco-preguntas` | MVP/v2 |
| D8 | Ver informe de resultados del cuestionario | `70-docente-quiz-informe` | MVP |
| D9 | Calificar en el calificador (matriz estudiantes × ítems) y configurar agregación | `25-docente-calificador`, `72-docente-calificador-con-nota`, `73-docente-config-calificaciones` | MVP |
| D10 | Definir condiciones de finalización del curso | `28-docente-finalizacion` | v2 |
| D11 | Exportar copia de seguridad del curso | `31-docente-copia-seguridad` | v2 |
| D12 | Ver/ajustar permisos locales del curso | `30-docente-permisos-curso` | v3 (UI pesada: 12 077 nodos DOM) |
| D13 | Vista general de actividades con fechas | `22-docente-resumen-curso` | MVP |

## Historias del estudiante
| ID | Historia | Pantalla observada | Prioridad |
|---|---|---|---|
| E1 | Ver mis cursos, línea de tiempo y calendario | `40-estudiante-dashboard`, `44-estudiante-calendario` | MVP |
| E2 | Entrar al curso y navegar por secciones/índice | `41-estudiante-curso` | MVP |
| E3 | Hacer un cuestionario: iniciar → responder → resumen "Answer saved / Not yet answered" → **enviar todo y terminar** | `60-estudiante-quiz-inicio`, `62-estudiante-quiz-resumen` | MVP |
| E4 | Revisar mi intento: estado, duración, nota (5.00 de 10 = 50 %), feedback por pregunta, respuesta correcta | `63-estudiante-quiz-revision` | MVP |
| E5 | Participar en un foro (nuevo debate, responder) | `64-estudiante-foro-nuevo`, `65-estudiante-foro-resultado` | MVP |
| E6 | Ver una tarea y su estado de entrega | `66-estudiante-tarea` | MVP |
| E7 | Ver mis calificaciones del curso | `42-estudiante-calificaciones` | MVP |
| E8 | Mensajería privada y notificaciones | `43-estudiante-mensajes` | MVP/v2 |
| E9 | Perfil público/propio | `45-estudiante-perfil` | MVP |

## Flujo end-to-end validado
`Docente crea quiz (D3) → añade 2 preguntas (D7) → Estudiante intenta y envía (E3) → nota se calcula (5/10) → aparece en el calificador del docente (D9) y en "Grades" del estudiante (E7)`.
Todo ocurre sin intervención manual y con el libro de calificaciones actualizado en la misma petición (ver [[moodle-huella-datos-por-flujo]] §5).

## Criterios de aceptación derivados (para nuestro backlog)
1. Un estudiante sin matrícula no ve el curso; un invitado sólo si el curso lo permite (`guest` enrol).
2. Tras enviar un intento, estado `finished`, nota en el libro y revisión disponible según reglas del cuestionario.
3. No se pueden añadir/quitar preguntas de un cuestionario con intentos.
4. El modo edición es un **estado de UI por usuario**, no un permiso: sólo cambia qué controles se muestran (los permisos reales viven en el servidor).
5. Toda acción de edición de curso devuelve el **diff de estado** para refrescar el índice sin recargar.

## Lecciones para la nueva plataforma
- Copiar la **estructura de navegación del curso** (Course/Settings/Participants/Grades/Activities) y el índice lateral: es el modelo mental que los usuarios de LMS ya tienen.
- Un "overview de actividades" con fechas y estado (5.0) resuelve el 80 % de las preguntas del docente; ponerlo en el MVP.
- Separar claramente *modo edición* (UI) de *permisos* (servidor).
- Los *user tours* ayudan pero tapan la pantalla en la primera visita: hacerlos opcionales y descartables.
- Las pantallas de admin de roles/permisos son las más pesadas; ofrecer plantillas de rol y edición por diferencias.
- Priorizar el flujo E2E docente→estudiante→nota antes que la riqueza de actividades.

## Rutas clave en el código
`course/view.php`, `course/overview.php`, `course/format/classes/output/`, `user/index.php`, `enrol/instances.php`, `grade/report/grader/index.php`, `grade/report/user/index.php`, `mod/quiz/attempt.php`, `mod/quiz/summary.php`, `mod/quiz/review.php`, `mod/forum/post.php`, `my/index.php`, `calendar/view.php`.
