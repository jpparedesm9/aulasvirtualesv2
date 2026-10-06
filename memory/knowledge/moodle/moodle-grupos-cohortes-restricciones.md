---
tipo: conocimiento
estado: vigente
fecha: 2026-10-06
tags: [moodle, moodle5, grupos, cohortes, agrupamientos, availability, restriccion-acceso]
---

# Moodle 5.0: cohortes, grupos, agrupamientos y restricción de acceso (availability)

Tres mecanismos distintos para segmentar usuarios y condicionar contenido:

| Mecanismo | Alcance | Pregunta que responde |
|---|---|---|
| **Cohorte** (`cohort/`) | Sitio o categoría (contexto `SYSTEM`/`COURSECAT`) | "¿A qué colectivo institucional pertenece el usuario?" (programa, cohorte de ingreso, sede) |
| **Grupo / Agrupamiento** (`group/`, `lib/grouplib.php`) | Un curso | "¿A qué equipo/sección del curso pertenece?" y "¿qué ve cada equipo en una actividad?" |
| **Restricción de acceso** (`availability/`) | Actividad o sección | "¿Puede este usuario ver/usar esta actividad ahora?" (fecha, nota, finalización, grupo, perfil) |

Relacionadas: [[moodle-matricula-enrol]] (matrícula por cohorte y grupos de matrícula), [[moodle-contextos-roles-capabilities]] (`moodle/site:accessallgroups`, `moodle/cohort:*`), [[moodle-finalizacion-competencias-insignias]] (condición de finalización), [[moodle-usuarios-perfil]] (condición de perfil), [[moodle-curso-modelo-datos-y-formatos]] (secciones y módulos), [[moodle-00-mapa]], [[moodle-arquitectura-core]].

## 1. Cohortes (`cohort/lib.php`)

```mermaid
erDiagram
    CONTEXT ||--o{ COHORT : "alcance (sistema o categoria)"
    COHORT ||--o{ COHORT_MEMBERS : "miembros"
    USER ||--o{ COHORT_MEMBERS : "pertenece"
    COHORT ||--o{ ENROL : "enrol_cohort customint1"
    COHORT ||--o{ TOOL_COHORTROLES : "mentores"
    COHORT {
        bigint id PK
        bigint contextid FK
        varchar name
        varchar idnumber
        text description
        smallint visible
        varchar component "'' manual o plugin gestor"
        varchar theme
    }
    COHORT_MEMBERS {
        bigint id PK
        bigint cohortid FK
        bigint userid FK
        bigint timeadded
    }
```

- `cohort.contextid`: el contexto donde "vive" la cohorte (sistema = global; categoría = visible solo ahí). `visible=0` la oculta a quien no tiene `moodle/cohort:view`.
- `cohort.component`: `''` = creada manualmente; si lo rellena un plugin (p.ej. sincronización de un auth/enrol externo) la UI no deja editarla (patrón "dueño" visto también en `role_assignments`, `groups_members`).
- `idnumber`: clave externa para integraciones (sin UNIQUE en BD).
- API (`cohort/lib.php`): `cohort_add_cohort()`, `cohort_update_cohort()`, `cohort_delete_cohort()`, `cohort_add_member($cohortid,$userid)` (idempotente, dispara `\core\event\cohort_member_added`), `cohort_remove_member()`, `cohort_is_member()`, `cohort_get_available_cohorts($context,...)` (respeta `visible` + capabilities), `cohort_get_user_cohorts($userid)`. Constantes `COHORT_ALL`, `COHORT_WITH_MEMBERS_ONLY`...
- Capabilities (`lib/db/access.php`): `moodle/cohort:manage`, `moodle/cohort:assign`, `moodle/cohort:view`, `moodle/cohort:configurecustomfields`.
- **Usos de una cohorte**: (1) matrícula automática (`enrol_cohort`, sync en `enrol/cohort/locallib.php`); (2) condición de insignia (`award_criteria_cohort`); (3) plantillas de planes de aprendizaje (`competency_templatecohort`); (4) roles masivos (`admin/tool/cohortroles`: `tool_cohortroles(cohortid, roleid, userid)` → asigna rol sobre el *contexto de usuario* de cada miembro; p.ej. tutor); (5) factor MFA `factor_cohort`; (6) tema por cohorte (`cohort.theme`, `cohort_get_user_cohort_theme`); (7) campo de segmentación en reportes y en `core_reportbuilder`.
- Gestión: `cohort/index.php`, `cohort/edit.php`, `cohort/assign.php`, `cohort/upload.php` (CSV), `admin/tool/uploaduser` (carga CSV de usuarios).

## 2. Grupos y agrupamientos

### Modelo de datos (`lib/db/install.xml`)

```mermaid
erDiagram
    COURSE ||--o{ GROUPS : "tiene"
    COURSE ||--o{ GROUPINGS : "tiene"
    GROUPS ||--o{ GROUPS_MEMBERS : "miembros"
    USER ||--o{ GROUPS_MEMBERS : "pertenece"
    GROUPINGS ||--o{ GROUPINGS_GROUPS : "contiene"
    GROUPS ||--o{ GROUPINGS_GROUPS : "en agrupamientos"
    GROUPINGS ||--o{ COURSE_MODULES : "groupingid"
    COURSE {
        bigint id PK
        smallint groupmode "0 1 2"
        smallint groupmodeforce
        bigint defaultgroupingid
    }
    COURSE_MODULES {
        bigint id PK
        smallint groupmode
        bigint groupingid
    }
    GROUPS {
        bigint id PK
        bigint courseid FK
        varchar idnumber
        varchar name
        text description
        varchar enrolmentkey
        smallint visibility "0 ALL 1 MEMBERS 2 OWN 3 NONE"
        smallint participation
        smallint picture
    }
    GROUPS_MEMBERS {
        bigint id PK
        bigint groupid FK
        bigint userid FK
        bigint timeadded
        varchar component "dueño"
        bigint itemid
    }
    GROUPINGS {
        bigint id PK
        bigint courseid FK
        varchar name
        varchar idnumber
        text configdata
    }
    GROUPINGS_GROUPS {
        bigint id PK
        bigint groupingid FK
        bigint groupid FK
        bigint timeadded
    }
```

- `groups`: `courseid`, `idnumber` (único **por curso** en código: `groups_get_group_by_idnumber`, "idnumbertaken"), `enrolmentkey` (clave de grupo usada por `enrol_self` con `customint1`), `visibility`+`participation` (nuevos desde 4.2; ver abajo), `picture`.
- `groups_members`: UNIQUE `(userid, groupid)`; `component`+`itemid` indican quién gestiona la pertenencia (p.ej. `enrol_cohort` + `enrol.id`; `''` = manual). `groups_add_member()` (`group/lib.php` L41) **exige que el usuario esté matriculado** (`is_enrolled($coursecontext,$userid)`), no sea `deleted`, y es idempotente; dispara `\core\event\group_member_added`.
- `groupings` + `groupings_groups`: un **agrupamiento** es una colección de grupos del curso; un grupo puede estar en varios. `configdata` (JSON de configuración). Las actividades (`course_modules.groupingid`) y el curso (`course.defaultgroupingid`) apuntan a un agrupamiento.
- Campos personalizados para grupos/agrupamientos: `group/customfield.php`, `group/grouping_customfield.php` (framework `customfield/`).
- UI: `group/index.php`, `group/group.php`, `group/members.php`, `group/autogroup.php` (creación automática por nº de grupos/miembros, asignación aleatoria/alfabética), `group/import.php` (CSV), `group/overview.php`, `group/groupings.php`.

### Modos de grupo (`lib/grouplib.php`)

| Constante | Valor | Significado en una actividad |
|---|---|---|
| `NOGROUPS` | 0 | Sin grupos: todos ven todo |
| `SEPARATEGROUPS` | 1 | Cada miembro ve **solo su(s) grupo(s)**; quien tenga `moodle/site:accessallgroups` ve todos |
| `VISIBLEGROUPS` | 2 | Cada uno trabaja en su grupo pero **puede ver** los demás (lectura) |

- `course.groupmode` es el modo por defecto del curso; `course.groupmodeforce=1` lo **impone** a todas las actividades; si no, cada `course_modules.groupmode` manda. Resolución: `groups_get_activity_groupmode($cm,$course)` → `empty($course->groupmodeforce) ? $cm->groupmode : $course->groupmode` (o `cm_info::effectivegroupmode`).
- `groups_get_activity_allowed_groups($cm,$userid)` (L1188): si `VISIBLEGROUPS` **o** el usuario tiene `moodle/site:accessallgroups` → todos los grupos del agrupamiento de la actividad; si no → solo los suyos (`groups_get_all_groups($courseid,$userid,$groupingid,...)`).
- `groups_get_activity_group($cm,$update,...)` y `groups_print_activity_menu()`: grupo "activo" elegido en el selector, guardado en `$SESSION->activegroup[courseid][groupmode][groupingid]`.
- Constantes auxiliares: `USERSWITHOUTGROUP = -1` (filtrar usuarios sin grupo), `GROUPS_JOIN_ANY/ALL` en `groups_get_members_join()` (SQL reutilizable para filtrar por grupos).
- **Visibilidad de grupo** (`group/classes/visibility.php`, constantes `GROUPS_VISIBILITY_*`): `ALL=0` (todos ven grupo y miembros), `MEMBERS=1` (solo miembros ven el grupo y a sus compañeros), `OWN=2` (miembros ven el grupo y su propia pertenencia, no a los demás), `NONE=3` (nadie lo ve; los miembros ni saben que están en él — útil para usos técnicos/ocultos). `participation` indica si el grupo se usa en menús/filtros de participación.
- `moodle/site:accessallgroups` (capability): profesores con edición por defecto → ven todos los grupos aunque la actividad esté en `SEPARATEGROUPS`.
- Mensajería de grupo: la opción `enablemessaging` del formulario genera una conversación de grupo en `core_message` (`groups_create_group`).
- Cache: definición `groupdata` (`groups_cache_groupdata`, `groups_get_course_data`), invalidada en cada cambio.

### SQL de referencia
```sql
-- Grupos de un usuario en un curso (con agrupamiento)
SELECT g.id, g.name, gg.groupingid
FROM mdl_groups g
JOIN mdl_groups_members gm ON gm.groupid = g.id AND gm.userid = :userid
LEFT JOIN mdl_groupings_groups gg ON gg.groupid = g.id
WHERE g.courseid = :courseid AND g.visibility <> 3;

-- Actividades con modo de grupo efectivo
SELECT cm.id, cm.instance, m.name AS modulo,
       CASE WHEN c.groupmodeforce = 1 THEN c.groupmode ELSE cm.groupmode END AS modo_efectivo,
       cm.groupingid
FROM mdl_course_modules cm
JOIN mdl_modules m ON m.id = cm.module
JOIN mdl_course c  ON c.id = cm.course
WHERE cm.course = :courseid AND cm.deletioninprogress = 0;

-- Estudiantes sin grupo
SELECT u.id FROM mdl_user u
JOIN mdl_user_enrolments ue ON ue.userid=u.id JOIN mdl_enrol e ON e.id=ue.enrolid AND e.courseid=:courseid
WHERE NOT EXISTS (SELECT 1 FROM mdl_groups_members gm JOIN mdl_groups g ON g.id=gm.groupid
                  WHERE gm.userid=u.id AND g.courseid=:courseid);
```

## 3. Restricción de acceso (`availability/`)

Framework (core_availability) que evalúa un **árbol JSON** almacenado en dos columnas de `lib/db/install.xml`:
- `course_modules.availability` (text, NULL = sin restricciones) — línea 344.
- `course_sections.availability` — línea 388.
Habilitado por `$CFG->enableavailability`. Cada condición es un subplugin `availability_<nombre>` en `availability/condition/<nombre>/`.

### Estructura JSON
```json
{
  "op": "&",                       // & (AND), | (OR), !& (NOT AND), !| (NOT OR / ninguna)
  "c": [                           // hijos: condiciones o árboles anidados {op,c}
    {"type":"date","d":">=","t":1735689600},
    {"type":"grade","id":42,"min":50,"max":100},
    {"type":"completion","cm":317,"e":1},
    {"type":"group","id":12},
    {"type":"grouping","id":3},
    {"type":"profile","op":"isequalto","sf":"city","v":"Bogota"},
    {"type":"profile","op":"contains","cf":"programa","v":"Ingenieria"},
    {"op":"|","c":[ {"type":"group"}, {"type":"grouping","activity":true} ]}
  ],
  "showc": [true,true,true,true,true,true,true,false]   // AND / !|: por hijo, ¿mostrar o ocultar si falla?
  // "show": true                                          // | y !&: un solo booleano para todo el árbol
}
```
(`availability/classes/tree.php`, comentario de cabecera: raíz con `op`, `c` y `show`/`showc`).

| Condición (`availability/condition/…`) | JSON | Semántica |
|---|---|---|
| `date` | `{"type":"date","d":">=" \| "<","t":<epoch>}` | desde / hasta una fecha (`DIRECTION_FROM='>='`, `DIRECTION_UNTIL='<'`); `t` en segundos UNIX |
| `grade` | `{"type":"grade","id":<grade_items.id>,"min":x,"max":y}` | nota del usuario en un ítem del libro de calificaciones dentro del rango (`min`/`max` opcionales; `callbacks.php` actualiza al borrar ítems) |
| `completion` | `{"type":"completion","cm":<cmid>,"e":0\|1\|2\|3}` o `cm:-1` (`OPTION_PREVIOUS`, "la actividad anterior") | estado de finalización de otra actividad: 0 no completada, 1 completada, 2 completada con aprobado, 3 completada con suspenso |
| `group` | `{"type":"group","id":<groupid>}` o sin `id` (= pertenecer a cualquier grupo) | pertenencia a un grupo |
| `grouping` | `{"type":"grouping","id":<groupingid>}` o `{"activity":true}` (= agrupamiento de la propia actividad) | pertenencia a algún grupo del agrupamiento |
| `profile` | `{"type":"profile","op":"isequalto\|contains\|doesnotcontain\|startswith\|endswith\|isempty\|isnotempty","sf":"<campo estándar>" \| "cf":"<shortname campo personalizado>","v":"..."}` | filtra por campo de perfil de [[moodle-usuarios-perfil]] |

> [!note] No existe una condición "otherpermission"
> En 5.0.11 core solo trae esas seis condiciones. La visibilidad por capability se resuelve fuera de availability: `moodle/course:ignoreavailabilityrestrictions` (manager, coursecreator, editingteacher, teacher) permite saltarse las restricciones; `moodle/course:viewhiddenactivities` para ver actividades ocultas.

### Evaluación
- Clases base: `core_availability\info` (abstracta; `info_module` para cmid, `info_section` para sección), `tree` (nodo con operador), `tree_node`, `condition` (hoja; implementa `is_available($not, info $info, $grabthelot, $userid)`, `get_description()`), `result`, `capability_checker`, `multiple_messages`.
- `tree::check_available($not, $info, $grabthelot, $userid)` (L245) aplica lógica con **negación propagada** (`get_logic_flags`): `&` exige todos los hijos (sigue evaluando para acumular mensajes), `|` corta en el primero que cumple. Devuelve `result` con la información de fallo; si `show=false`/`showc[i]=false` y falla, la actividad se **oculta por completo** (`uservisible=false`, sin información) en vez de mostrarse en gris con "Disponible desde…".
- Integración con modinfo: `get_fast_modinfo($course,$userid)` → `cm_info::uservisible` / `availableinfo`; por eso la restricción se aplica una vez por (usuario, curso) en memoria y por cachés de `course_modinfo`. `info_module::is_user_visible($cmorid,$userid)` (L166) es el punto de entrada: exige estar matriculado activo o `moodle/course:view`, luego mira `cm.visible`, `cm.availability` y `section.availability` (incluidas secciones padre en subsecciones).
- Optimización masiva: `filter_user_list()` y `get_user_list_sql()` calculan **quién tiene acceso** sin evaluar usuario por usuario (usado en listados de participantes/calificaciones); las condiciones que no lo soportan (`is_applied_to_user_lists()` = false) se omiten.
- Dependencias: al **borrar/duplicar/restaurar** actividades, grupos o ítems de nota se reescriben los ids dentro del JSON (`update_dependency_id`, `update_after_restore`; `info::update_dependency_id_across_course`). Fechas se desplazan al restaurar (`get_restore_date_offset`).
- Compatibilidad: `convert_legacy_fields()` convierte las antiguas columnas `availablefrom/availableuntil/showavailability` de versiones <2.7 al JSON.
- Frontend: cada condición aporta `frontend.php` + AMD JS para el editor visual del formulario de actividad (`availability/amd`, `availability/templates`).
- Herramienta admin: `admin/tool/availabilityconditions` (administración de los subplugins de condiciones).

### Consulta SQL de apoyo
```sql
-- Actividades con restricción de fecha tipo "desde" (JSON en text; PostgreSQL jsonb)
SELECT cm.id, cm.course, to_timestamp((c->>'t')::bigint) AS desde
FROM mdl_course_modules cm,
     jsonb_array_elements(cm.availability::jsonb->'c') c
WHERE cm.availability IS NOT NULL
  AND c->>'type' = 'date' AND c->>'d' = '>=';

-- Actividades que dependen (completion) de otra actividad
SELECT cm.id AS restringida, (c->>'cm')::int AS depende_de
FROM mdl_course_modules cm, jsonb_array_elements(cm.availability::jsonb->'c') c
WHERE cm.availability IS NOT NULL AND c->>'type'='completion';
```

## Lecciones para la nueva plataforma

- **Cohorte = colectivo institucional global**, **grupo = equipo dentro de un curso**: mantener ambas entidades (`cohort(scope_node_id, name, idnumber, source)`, `course_group(course_id, ...)`) y no mezclar. Añadir `source/managed_by` (equivalente a `component`) a `cohort_member` y `group_member` para saber quién gestiona cada fila y evitar que una sincronización pise ediciones manuales.
- **Matrícula por cohorte con sincronización idempotente** (observer sobre `CohortMemberAdded/Removed` + job de reconciliación nocturno) para integrar el SIS; permitir elegir en desmatriculación: `UNENROL`/`SUSPEND`/`SUSPEND_NO_ROLES`.
- **Modos de grupo por actividad con override de curso** (`groupmode` en `course` y `activity`, `groupmode_force`, `grouping_id`) y una función única `effectiveGroupMode(activity)`. Todas las consultas de tareas/foros/calificaciones filtran por "grupos permitidos del usuario" (misma función que `groups_get_activity_allowed_groups`); capability `site:accessallgroups` → permiso `group:access_all`.
- **Visibilidad de grupo** (`ALL/MEMBERS/OWN/NONE`) es útil para privacidad (menores): incluirla desde el diseño inicial en `course_group.visibility`.
- **Agrupamiento = conjunto nombrado de grupos** asociado a actividades: tabla puente `grouping_group`. Es lo que permite "esta tarea solo para los grupos del Taller B".
- **Restricción de acceso como árbol JSON versionado** en `jsonb` (`content_item.availability jsonb`), con esquema JSON y nodos `{op, c[], show/showc}` / hojas `{type,...}`. En Java: `sealed interface AvailabilityNode` (`And/Or/Not` + hojas `DateCondition`, `GradeCondition`, `CompletionCondition`, `GroupCondition`, `GroupingCondition`, `ProfileCondition`) con evaluador recursivo `check(user)` que devuelve `Result(available, explanation)`; el front en Next.js renderiza el mismo árbol para el editor visual y el mensaje "disponible desde…".
- **Separar "oculto del todo" vs "visible bloqueado con explicación"** (`show`/`showc`): gran valor UX. Y permitir *bypass* por permiso (`ignoreavailability`) para docentes.
- **Referencias por id dentro del JSON** exigen un mecanismo de remapeo al duplicar/importar cursos (como `update_dependency_id`/`update_after_restore`); planificarlo en backup/restore y en "copiar curso", o usar identificadores estables (UUID/idnumber) en lugar de ids de BD.
- **Calcular listas de usuarios con acceso en SQL** (equivalente a `get_user_list_sql`) para reportes y notificaciones masivas; evaluar por usuario solo para la vista del estudiante, con caché por (usuario, curso).
- **Cohorte → roles de tutor** (`tool_cohortroles`): patrón útil para acudientes/tutores académicos: asignar rol sobre el *scope de usuario* de cada miembro de una cohorte.

## Rutas clave en el código

| Tema | Ruta |
|---|---|
| Cohortes | `cohort/lib.php`, `cohort/{index,edit,assign,upload}.php`, `cohort/externallib.php` (API web), `cohort/classes/{customfield,external,output}`, `admin/tool/cohortroles/`, `lib/db/install.xml` (`cohort`, `cohort_members`) |
| Grupos (API) | `group/lib.php` (`groups_add_member` L41, `groups_create_group` L261, `groups_create_grouping` L357, `groups_assign_grouping` L958, `groups_sync_with_enrolment` L1194), `lib/grouplib.php` (constantes L29-79, `groups_get_all_groups` L263, `groups_get_activity_groupmode` L732, `groups_get_activity_allowed_groups` L1188, `groups_get_members_join` L1316) |
| Visibilidad de grupo | `group/classes/visibility.php`, `lib/grouplib.php` |
| Grupos UI | `group/index.php`, `group/group.php`, `group/members.php`, `group/autogroup.php`, `group/import.php`, `group/overview.php` |
| Esquema | `lib/db/install.xml` (`groups`, `groups_members`, `groupings`, `groupings_groups`, `course.groupmode/groupmodeforce/defaultgroupingid`, `course_modules.groupmode/groupingid/availability`, `course_sections.availability`) |
| Framework availability | `availability/classes/{info,info_module,info_section,tree,tree_node,condition,result}.php` |
| Condiciones | `availability/condition/{date,grade,completion,group,grouping,profile}/classes/{condition,frontend}.php` |
| Capabilities clave | `lib/db/access.php`: `moodle/site:accessallgroups`, `moodle/course:ignoreavailabilityrestrictions`, `moodle/course:viewhiddenactivities`, `moodle/cohort:*` |
