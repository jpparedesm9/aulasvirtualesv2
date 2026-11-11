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
- **Llevar un paralelo al matricular, editar una matrícula o importar por CSV exige la misma guarda de gestión** (403 antes de escribir). Una matrícula de varios usuarios con `groupId` es atómica (409 sin escribir nada si alguno está protegido); desde la revisión final, también sin `groupId` (todo o nada en una transacción).
- **Revisión final (C-1): un docente restringido no escribe matrículas.** Matricular, editar una matrícula, dar de baja, importar (también la vista previa) y `GET …/enrollable-users` exigen `enrol:manage` **y no estar restringido** (`EnrollmentService.requireEnrolWrite`, la restricción resuelta una vez por petición), con o sin campo de paralelo. Es la misma razón que la guarda de gestión: con `enrol:manage` una «Profesor» de un paralelo suspendía, daba de baja o cambiaba el rol a estudiantes de otros paralelos (cuyos ids le daba `enrollable-users`) y se levantaba la restricción matriculando como docente a una segunda cuenta que luego la sacaba de su paralelo. La autoinscripción y los caminos del sistema (cohortes, membresías, reconciliación) no pasan por esa guarda. La lista de participantes oculta esas acciones a quien está restringido y muestra el aviso de la pantalla de paralelos; un curso sin paralelos no hace ninguna petición más.
- **Fijar o quitar el paralelo de destino de un método** exige, además de `enrol:config`, la guarda de escribir paralelos (M-3; hoy solo el administrador tiene `enrol:config`).
- **Re-revisión final (N-1): una docente restringida no se auto-matricula por un método con paralelo de destino** (403 en `EnrollmentService.selfEnrol`). La autoinscripción no pasa por `requireEnrolWrite`, y un docente conserva sus paralelos manuales al recibir el del método: con el permiso `enrol:self` del rol «Usuario» entraba en otro paralelo y pasaba a ver y calificar a sus estudiantes. Por un método sin destino sí entra; quien no está restringido, como antes.

### Qué ve un docente restringido
- En `GET /groups` recibe solo los paralelos que ve; `GET /groups/{g}/members` de un paralelo que no ve da **404**. En participantes, `ParticipantDto.groups` se recorta a los suyos, y la lista de insignias también se restringe.
- **Comprobaciones por persona** («¿puede ver a ESTA persona?», `CourseGroups.canSeePerson`) usan la **pertenencia sin mirar el estado de la matrícula**: un docente de paralelo debe poder corregir la nota de su estudiante suspendido. Los **listados** usan matrículas vigentes (`visibleStudentIds`), como el roster de siempre.
- Una persona que sale de su paralelo pero sigue matriculada deja de ser visible para ese docente (404 en su entrega; `GradingByGroupFlowTest`).
- **La lista de asistencia de un evento de todo el curso** también se recorta para un docente restringido (revisión final, I-2): nombres y totales solo de las personas que ve en la lista de participantes (sus estudiantes y el personal del curso), con `CourseGroups.visiblePeople` en bloque. Sin restricción, la lista no cambia (quien respondió y dejó el curso sigue en los totales).

### Reglas de pertenencia y de métodos
- `ENROL` gana sobre `MANUAL` para un estudiante. Con dos métodos de matrícula hacia paralelos distintos gana el de menor `sort_order`.
- **Quien deja de ser docente conserva un paralelo** (revisión final, M-1): al cambiarle el rol, darle de baja la matrícula docente o borrar el método que se la daba, si estaba en varios se queda con el puesto por un método y, si no hay, con el más antiguo (`added_at`).
- «Docente» para la regla de un paralelo = alguna fila de matrícula con arquetipo docente, en cualquier estado; los contadores cuentan solo matrículas vigentes; `NOT_ENROLLED` = ninguna fila de matrícula.
- `groupId` junto con `clearGroup: true` en un método → gana `clearGroup`. `PATCH` sobre un método MEMBERSHIP sigue respondiendo 409 `ENROLMENT_PROTECTED` aunque lleve `groupId`.

### Calendario
- Un `audience` presente en el cuerpo **reemplaza la audiencia entera** (convención previa): `{"audience":{"groupId":G}}` sobre un evento con cohorte quita la cohorte; cohorte y paralelo juntos dan 422 (`EVENT_GROUP_INVALID`). El frontend manda siempre ambos campos.
- Un editor que no ve el paralelo de un evento recibe 404 al ver, editar o borrar; la lista de asistencia de un evento con paralelo se filtra a su audiencia.

### Restaurar un respaldo anterior
- **Revisión final (I-1):** la restauración vacía `role_capability` e inserta la del paquete; un paquete anterior a V46–V47 dejaba a la institución sin calificar ni gestionar paralelos, y no hay editor de roles. Tras restaurar un paquete de un esquema anterior al actual, cada rol recibe en el nodo raíz los permisos por defecto de su arquetipo que le falten (`Permissions.grantMissingArchetypeDefaults`, con el mapa de `DefaultRoles`; no toca lo que ya hay, tampoco una prohibición) y el informe lo dice en un aviso. Un paquete de la versión actual se restaura tal cual: lo que la institución quitó a propósito no vuelve.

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
- Límites abiertos tras la revisión final (también en `docs/deploy.md` §39): en «Separados», un estudiante sin paralelo no lo ve ningún docente asignado (lo ven el docente sin paralelo y el administrador, y el filtro «Sin paralelo» lo encuentra; quien llega por la membresía de la institución llega siempre sin paralelo); un «Profesor» restringido sigue editando o borrando eventos de todo el curso, puede dirigir uno a su paralelo y publica grabaciones; un evento dirigido a un paralelo sigue limitado a él aunque el curso vuelva a «No separar»; un restringido no abre la entrega de quien fue de su paralelo y ya no está matriculado; el foro (y su cola de moderación) es común a todos los paralelos; `GET …/enrol-methods` muestra el id del paralelo de destino. Una docente restringida que quiera matricular a alguien lo pide a un docente sin asignar o al administrador. La concesión al restaurar un respaldo anterior es amplia (todos los permisos por defecto del arquetipo que falten: un rol personalizado de arquetipo MANAGER los recibe todos y vuelve lo que la institución quitó por SQL, con aviso). Un rol personalizado con `enrol:config` y restringido puede borrar un método de cohorte o crear uno con rol docente (los roles por defecto no llegan; pendiente en [[backlog]]).
