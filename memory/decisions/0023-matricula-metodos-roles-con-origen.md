---
tipo: adr
estado: aceptada
fecha: 2026-10-07
tags: [decision, matricula, enrol, roles, cohortes, moodle]
---

# ADR-0023: Matrícula con métodos tipados, roles con «dueño» y estado efectivo materializado

## Contexto
Cada institución necesita matricular estudiantes y docentes. Moodle ([[moodle-matricula-enrol]]) lo resuelve con *métodos* (`enrol`) y *matrículas* (`user_enrolments`) desacoplados de los roles, sincronizados con `role_assignments.component/itemid`. Sus puntos débiles: configuración en `customint1..8` sin tipo, fechas `0`/epoch, sincronización costosa en el login (`enrol_check_plugins`) y tareas cron que revierten cambios manuales.

## Decisión
- Conservar el concepto método/matrícula, pero con **columnas tipadas** (`enrol_method`: rol, duración, ventana, clave en hash, cupo, cohorte, acciones al vencer y al salir de la cohorte) y fechas `timestamptz NULL` = sin límite. Tipos de esta fase: `MANUAL` (uno por curso), `SELF` (clave/cupo/ventana) y `COHORT`. Cada curso nace con manual habilitado y autoservicio **deshabilitado** (como Moodle).
- **El acceso lo concede un rol de curso** (`teacher`, `assistant`, `student`: arquetipos `EDITING_TEACHER`, `TEACHER`, `STUDENT`) asignado **en el nodo del curso** con origen `enrol`/`<id de matrícula>`; el motor de permisos ([[0003-permisos-roles-contextos]]) no cambia. Quitar una matrícula retira solo su rol: con dos matrículas vigentes el usuario conserva el acceso hasta perder la última.
- **Estado efectivo derivado y materializado** (`enrollment.effective`): activa ∧ método habilitado ∧ dentro de ventana. Cada mutación lo recalcula y concede/retira el rol en la misma transacción; una tarea por institución (1 min, *advisory lock*) cubre los cambios de tiempo (inicio/fin de ventana) y ejecuta `UNENROL` al vencer. Nada se sincroniza en el login.
- **Cohortes** como fuente institucional: la alta/baja de un miembro sincroniza al instante; el repaso periódico solo crea/retira, **nunca reactiva** una suspensión manual (Moodle sí la revierte). Las matrículas por cohorte son protegidas (409 al desmatricular/cambiar rol a mano).
- Importación masiva por CSV/JSON con **vista previa** (`dryRun`) e informe por fila; autoservicio con límite de intentos de clave.
- Un rol por matrícula en v1 (varios roles = varias matrículas por distintos métodos).

## Consecuencias
- Un solo camino para autorizar (rol en el nodo): sin tablas de acceso paralelas ni cachés por curso.
- Las mutaciones invalidan la caché de permisos completa (60 s de TTL): suficiente hoy; invalidación selectiva queda en [[backlog]].
- Pendiente: grupos/agrupamientos, método `META` (cursos enlazados), invitados sin matrícula, pagos y LTI, avisos de caducidad por correo y reglas de sincronización con SIS ([[matricula-moodle-vs-plataforma]]).

Spec: `docs/superpowers/specs/2026-10-07-matricula-y-respaldos-diseno.md`. Relacionado: [[0003-permisos-roles-contextos]] · [[0013-multitenancy-rls]] · [[0024-respaldo-nativo-institucion]] · [[decisions/README|ADR]]
