---
tipo: adr
estado: aceptada
fecha: 2026-11-11
tags: [decision, frente-b, paralelos, grupos, permisos, visibilidad, calificar, matricula, calendario]
---

# ADR-0108: Paralelos: quién gestiona, qué ve un docente restringido y dónde se cambia el modo

## Contexto
La entrega 2 del frente B ([[0106-paralelo-como-grupo-del-curso-periodo-y-permiso-de-calificar]]) se ejecutó por subagentes, con una revisión por tarea. La spec (`docs/superpowers/specs/2026-11-10-frente-b-administracion-escolar-diseno.md`, §4, §8–§11) y el plan dejaron huecos que la ejecución tuvo que cerrar, y la revisión encontró **tres maneras en que un docente restringido a sus paralelos podía quitarse la restricción él mismo** (cambiando el modo con `PATCH /courses/{id}`, reorganizando pertenencias con `group:manage`, y viendo miembros de otros paralelos por los endpoints de paralelos). Este ADR registra lo que quedó distinto de la spec y el porqué. Cada decisión salió como `Ruling:` del registro de ejecución (`.superpowers/sdd/2026-11-10-frente-b-entrega-2-paralelos/progress.md`, no versionado).

## Decisión

### Dónde vive cada cosa (se aparta de la spec)
- **La pantalla de paralelos es una subruta `/courses/{id}/groups`**, a la que se llega desde «Gestionar»; no es una pestaña del curso. `/tenant/courses/[id]` está a 319 de 321 KB.
- **El selector de modo vive en esa pantalla, no en los ajustes del curso**, y se cambia con `PUT /courses/{id}/groups/mode` (`{"mode"}`), **no** con `PATCH /courses/{id}`. Así el modo pasa por la misma guarda que el resto de la gestión, y `settings-panel` (importación estática de la página del curso, a 3 KB de su límite) no crece.
- **«Mover a varios a la vez» vive en la pantalla de paralelos.**

### Quién gestiona
- **Toda escritura sobre paralelos, pertenencias y modo exige `group:manage` Y no estar restringido** (403 si lo está). Un docente asignado no puede gestionar paralelos ni el modo; un docente sin asignar o un administrador sí. Sin esto, un docente asignado se saca la restricción a sí mismo.
- `GET /courses/{id}/groups/access` → `GroupAccess(canManage, restricted)` es lo que usa el frontend para decidir si muestra la gestión. `CourseAccess.canManageGroups` queda como «tiene el permiso» (catálogo no puede depender de matrícula).
- **Llevar un paralelo al matricular, editar una matrícula o importar por CSV exige la misma guarda de gestión** (403 antes de escribir). Una matrícula de varios usuarios con `groupId` es atómica (409 sin escribir nada si alguno está protegido); sin `groupId` conserva el comportamiento parcial.

### Qué ve un docente restringido
- En `GET /groups` recibe solo los paralelos que ve; `GET /groups/{g}/members` de un paralelo que no ve da **404**. En participantes, `ParticipantDto.groups` se recorta a los suyos, y la lista de insignias también se restringe.
- **Comprobaciones por persona** («¿puede ver a ESTA persona?», `CourseGroups.canSeePerson`) usan la **pertenencia sin mirar el estado de la matrícula**: un docente de paralelo debe poder corregir la nota de su estudiante suspendido. Los **listados** usan matrículas vigentes (`visibleStudentIds`), como el roster de siempre.
- Una persona que sale de su paralelo pero sigue matriculada deja de ser visible para ese docente.

### Reglas de pertenencia y de métodos
- `ENROL` gana sobre `MANUAL` para un estudiante. Con dos métodos de matrícula hacia paralelos distintos gana el de menor `sort_order`.
- «Docente» para la regla de un paralelo = alguna fila de matrícula con arquetipo docente, en cualquier estado; los contadores cuentan solo matrículas vigentes; `NOT_ENROLLED` = ninguna fila de matrícula.
- `groupId` junto con `clearGroup: true` en un método → gana `clearGroup`. `PATCH` sobre un método MEMBERSHIP sigue respondiendo 409 `ENROLMENT_PROTECTED` aunque lleve `groupId`.

### Calendario
- Un `audience` presente en el cuerpo **reemplaza la audiencia entera** (convención previa): `{"audience":{"groupId":G}}` sobre un evento con cohorte quita la cohorte; cohorte y paralelo juntos dan 422 (`EVENT_GROUP_INVALID`). El frontend manda siempre ambos campos.
- Un editor que no ve el paralelo de un evento recibe 404 al ver, editar o borrar; la lista de asistencia de un evento con paralelo se filtra a su audiencia.

### Permiso de calificar
- Se concede por arquetipo a las instituciones existentes (V46): `assignment:grade` a MANAGER, EDITING_TEACHER y TEACHER; `group:manage` a MANAGER y EDITING_TEACHER; `group:access_all` a MANAGER (V47). «Profesor sin edición» y todo rol personalizado de arquetipo TEACHER ganan calificar y pierden entregar; un rol personalizado con `course:update` y un arquetipo distinto de MANAGER, EDITING_TEACHER o TEACHER solo pierde calificar (entregar nunca pudo); «Profesor» y el administrador no cambian.

## Alternativas descartadas
- **Selector de modo en los ajustes del curso y `PATCH /courses/{id}`** (spec y plan): rompía el límite de peso de la página y dejaba a un docente restringido cambiar el modo (era la tercera fuga). Alternativa de reserva: volver a `PatchCourse.groupMode` exigiendo `group:access_all` (solo administradores).
- **Pestaña de paralelos en el curso:** mismo límite de peso.
- **Dejar que un docente asignado reorganice sus propios paralelos:** la spec da `group:manage` a «Profesor» pero también lo restringe por asignación; se resolvió a favor de la restricción.
- **Comprobar por persona con matrículas vigentes** (como los listados): un docente no alcanzaría las entregas de sus suspendidos.

## Consecuencias
- Un docente de paralelo que quiera reorganizar sus paralelos debe pedirlo a un docente sin asignar o al administrador.
- Dos reglas de visibilidad conviven a propósito (por persona: pertenencia; listados: matrícula vigente); quien añada una comprobación nueva debe elegir la correcta.
- La entrega queda con menores diferidos y con dos pruebas intermitentes ajenas (ver [[backlog]] y [[estado-actual]]); el aprendizaje del proceso está en [[aprendizajes]].
- Fuera de esta entrega: foro por paralelo, un paralelo por estudiante solo por servicio (la base no lo impone), modo por actividad y agrupamientos.
