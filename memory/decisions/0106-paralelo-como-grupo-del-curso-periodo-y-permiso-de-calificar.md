---
tipo: adr
estado: aceptada
fecha: 2026-11-10
tags: [decision, frente-b, administracion, paralelos, grupos, periodo-academico, carga-masiva, csv, respaldo, permisos, calificar, moodle]
---

# ADR-0106: Paralelo como grupo del curso, periodo académico opcional y permiso propio de calificar

## Contexto
El frente B de la hoja de ruta ([[0105-hoja-de-ruta-de-requisitos-tecnicos-y-calificador-primero]]) cierra la tarjeta de administración: carga masiva de usuarios por CSV, matrícula por paralelo, respaldos y año lectivo. ADR-0105 dejó abierta la primera decisión y recomendaba que el paralelo fuera una **cohorte tipada**.

El usuario cambió la premisa (2026-11-10): la plataforma no es solo para colegios, también la usan instituciones que dictan cursos; un curso puede tener varios paralelos con docentes distintos, o un docente que atienda varios. Pidió además apoyarse en el estudio de Moodle (`memory/knowledge/moodle/moodle-grupos-cohortes-restricciones.md`).

La revisión de un constructor independiente contra el código encontró que hoy **calificar va atado a editar**: no hay permiso de calificar, califica quien tiene `course:update`, y «Profesor sin edición» ve a los participantes pero no puede calificar.

## Decisión
Spec: `docs/superpowers/specs/2026-11-10-frente-b-administracion-escolar-diseno.md`, aprobada por el usuario el 2026-11-10.

- **El paralelo es un grupo dentro del curso**, no una cohorte. Se mantiene la separación de Moodle: cohorte = colectivo de la institución, grupo = sección de un curso. Tablas `course_group` y `course_group_member` (esta con `source_type`/`source_id`, el «dueño» de [[0023-matricula-metodos-roles-con-origen]]).
- **Modo de paralelos por curso** (`course.group_mode`: `NONE`, `VISIBLE`, `SEPARATE`), sin modo por actividad ni agrupamientos.
- **La visibilidad depende de la asignación del docente, no de su rol.** En `SEPARATE`, un docente asignado a paralelos ve solo esos; uno sin asignar ve todos; `group:access_all` ve todos. «Docente» = matrícula vigente con arquetipo `EDITING_TEACHER` o `TEACHER`.
- **Un estudiante, un paralelo por curso.** Los docentes pueden estar en varios.
- **Las cohortes alimentan paralelos:** `enrol_method.group_id` como paralelo de destino (cohorte y auto-matrícula). Con dos métodos en conflicto gana el de menor `sort_order`.
- **Permiso `assignment:grade`** (decidido por el usuario): ver entregas y calificar deja de exigir `course:update`. Por defecto para `admin`, `teacher` y `assistant`, con migración para las instituciones existentes. Quien puede calificar no entrega.
- **Periodo académico opcional** (`academic_period`: año lectivo, semestre o convocatoria) en cursos y cohortes. Se cierra a mano; un curso de un periodo cerrado es de **solo lectura** y una **foto fija** (tampoco escriben en él la sincronización de cohortes, la caducidad, las publicaciones programadas ni los recordatorios). El avance de lectura y vídeo se sigue registrando.
- **Carga masiva por CSV que crea cuentas** sin contraseña (enlace de bienvenida de [[0052-bienvenida-con-enlace-y-aviso-de-cambio]]), con vista previa, trabajo en segundo plano por tandas pequeñas, informe por fila y cola persistida de bienvenidas por el carril masivo. No arranca si las cuentas nuevas no caben en el plan ([[0062-derecho-derivado-tope-de-usuarios-y-puerta-de-ia]]).
- **El respaldo de la institución** ([[0024-respaldo-nativo-institucion]]) pasa a incluir `item_progress`, las entregas con su nota y sus archivos (estos, solo en respaldos «con archivos»).
- **El foro no separa por paralelo** en esta entrega (decidido por el usuario); es la segunda.
- **Cuatro entregas desplegables por separado:** respaldo ampliado, paralelos, periodo, carga masiva.

## Alternativas descartadas
- **Paralelo = cohorte tipada** (recomendación de ADR-0105). No cubre un curso con varios paralelos y docentes por paralelo: la cohorte no vive dentro del curso.
- **Restringir por rol con un permiso tipo `accessallgroups`**, como Moodle. Aquí ver y calificar están repartidos de otra forma; obligaría a tocar los roles de cada institución.
- **Un término configurable por institución** («paralelo», «grupo», «sección»). No hay ajustes de institución de ese tipo y cada texto necesitaría variantes con concordancia. Queda en [[backlog]].
- **Cierre automático del periodo por fecha.** Dejaría en solo lectura un curso con exámenes atrasados.
- **Columnas `curso1`, `curso2`… en el CSV**, como `tool_uploaduser`. Se prefiere una fila por asignación, agrupadas por correo.

## Consecuencias
- Los módulos de tareas, foro (informe de participación) y calendario consultan una sola regla, «estudiantes visibles para quien mira», expuesta por el módulo de matrícula.
- La regla de solo lectura no tiene un único punto de paso: cada módulo la aplica en su puerta de escritura. Es la parte con más superficie del frente.
- Los correos de bienvenida no se pueden confirmar (el carril está en memoria, [[0036-envio-asincrono-acotado-sin-cola-duradera]]): la interfaz dice «entregadas al servicio de correo» y hay reenvío manual.
- `/tenant/courses/[id]` está a 3 KB de su límite de peso: lo nuevo va en diferido o en subruta.
- `PRODUCT.md` ya promete paralelos, periodos e importación masiva; se corrige al cerrar el frente.

Ampliada por [[0108-paralelos-quien-gestiona-que-ve-un-docente-restringido-y-donde-se-cambia-el-modo]] (quién gestiona, qué ve un docente restringido y dónde se cambia el modo).
