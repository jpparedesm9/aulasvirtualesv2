---
tipo: conocimiento
estado: vigente
fecha: 2026-10-06
tags: [moodle, moodle5, identidad, autorizacion, roles, capabilities, contextos, accesslib]
---

# Moodle 5.0: contextos, roles, capabilities y resolución de permisos

El modelo de autorización de Moodle (`lib/accesslib.php`, ~5.300 líneas) es **RBAC jerárquico con herencia por contexto y sobrescrituras (override)**. Es probablemente la pieza más transferible (y más delicada) de Moodle. Ver también [[moodle-matricula-enrol]] (los roles se asignan al matricular), [[moodle-usuarios-perfil]], [[moodle-autenticacion-sesiones]], [[moodle-grupos-cohortes-restricciones]], [[moodle-00-mapa]], [[moodle-arquitectura-core]].

> [!tip] Idea central
> Una *capability* (`mod/forum:replypost`) **no se pregunta a un usuario sino a un usuario en un contexto**. El contexto es un nodo del árbol del sitio; el permiso efectivo se calcula caminando desde ese nodo hacia la raíz combinando los roles que el usuario tiene en cualquier nodo del camino.

## 1. Contextos (tabla `context`)

Columnas (`lib/db/install.xml`): `id`, `contextlevel`, `instanceid`, `path` (char 255), `depth` (int 2), `locked`. Índices: `instanceid`, `path`. Unicidad lógica `(contextlevel, instanceid)`.

| Constante (`lib/accesslib.php`) | Valor | Clase (`lib/classes/context/`) | `instanceid` apunta a | Padre | Roles asignables (archetypes compatibles) |
|---|---|---|---|---|---|
| `CONTEXT_SYSTEM` | 10 | `system.php` | 0 (único, id=1 `SYSCONTEXTID`) | — | manager, coursecreator |
| `CONTEXT_USER` | 30 | `user.php` | `user.id` | sistema | (roles de "tutor/mentor" personalizados) |
| `CONTEXT_COURSECAT` | 40 | `coursecat.php` | `course_categories.id` | categoría padre o sistema | manager, coursecreator |
| `CONTEXT_COURSE` | 50 | `course.php` | `course.id` (el curso `SITEID`=1 es la portada) | categoría | manager, editingteacher, teacher, student |
| `CONTEXT_MODULE` | 70 | `module.php` | `course_modules.id` | curso | editingteacher, teacher, student |
| `CONTEXT_BLOCK` | 80 | `block.php` | `block_instances.id` | contexto donde está el bloque | (ninguno por defecto) |

(La numeración deja huecos históricos: 20 y 60 ya no se usan; el módulo es 70 y el bloque 80.)

### El campo `path` (Materialized Path)
- `path = '/' || ids de contexto desde la raíz hasta él, separados por '/'`. Ejemplo: sistema=1, categoría=3, subcategoría=7, curso=45, actividad=212 → `/1/3/7/45/212`, `depth=5`.
- Construcción: al crear, `path = parent.path || '/' || id` (`lib/classes/context.php` L677); si cambia el padre, `UPDATE ... SET path = <nuevo> || substr(path, len(vieja)+1)` para todo el subárbol (`context::update_moved`, L484-505).
- Beneficio: "todos los hijos de X" = `path LIKE '/1/3/7/%'`; "todos los ancestros" se obtienen por parseo de la cadena (`has_capability_in_accessdata` los saca con `rtrim`), **sin recursión SQL**. Índice sobre `path`.
- `depth` permite ordenar ancestros de más cercano a más lejano.
- `locked` (`$CFG->contextlocking`): contexto de solo lectura; las capabilities con `captype='write'` se ignoran (excepto `moodle/site:managecontextlocks`) — usado para archivar cursos (`has_capability` L488-500).
- Cache: `context::$cache` en memoria (límite `CONTEXT_CACHE_MAX_SIZE=2500`), `context_helper::preload_course()`.
- Mantenimiento: `context_helper::build_all_paths()`, `cleanup_instances()` elimina contextos huérfanos.

## 2. Modelo de datos de roles

```mermaid
erDiagram
    ROLE ||--o{ ROLE_ASSIGNMENTS : "se asigna"
    ROLE ||--o{ ROLE_CAPABILITIES : "define permisos"
    ROLE ||--o{ ROLE_CONTEXT_LEVELS : "asignable en niveles"
    ROLE ||--o{ ROLE_NAMES : "alias por contexto"
    ROLE ||--o{ ROLE_ALLOW_ASSIGN : "puede asignar"
    ROLE ||--o{ ROLE_ALLOW_OVERRIDE : "puede sobrescribir"
    ROLE ||--o{ ROLE_ALLOW_SWITCH : "puede cambiar a"
    ROLE ||--o{ ROLE_ALLOW_VIEW : "puede ver"
    CAPABILITIES ||--o{ ROLE_CAPABILITIES : "name"
    CONTEXT ||--o{ ROLE_ASSIGNMENTS : "donde"
    CONTEXT ||--o{ ROLE_CAPABILITIES : "override/definicion"
    USER ||--o{ ROLE_ASSIGNMENTS : "quien"
    ROLE {
        bigint id PK
        varchar name
        varchar shortname UK
        text description
        bigint sortorder UK
        varchar archetype
    }
    CONTEXT {
        bigint id PK
        int contextlevel
        bigint instanceid
        varchar path
        smallint depth
        smallint locked
    }
    ROLE_ASSIGNMENTS {
        bigint id PK
        bigint roleid FK
        bigint contextid FK
        bigint userid FK
        bigint modifierid
        varchar component
        bigint itemid
        bigint sortorder
        bigint timemodified
    }
    ROLE_CAPABILITIES {
        bigint id PK
        bigint contextid FK
        bigint roleid FK
        varchar capability FK
        int permission
        bigint modifierid
        bigint timemodified
    }
    CAPABILITIES {
        bigint id PK
        varchar name UK
        varchar captype
        int contextlevel
        varchar component
        int riskbitmask
    }
    ROLE_CONTEXT_LEVELS {
        bigint id PK
        bigint roleid FK
        int contextlevel
    }
```

| Tabla | Rol |
|---|---|
| `role` | Definición: `shortname` único, `archetype` (plantilla de permisos por defecto), `sortorder` único (precedencia visual) |
| `role_names` | Renombrar un rol por contexto (p.ej. "Profesor" → "Tutor" en un curso): `(roleid, contextid, name)` |
| `role_assignments` | "Usuario U tiene rol R en contexto C". Campos clave: `component` + `itemid` (**quién gestiona la asignación**: `''` = manual; `enrol_cohort` + `itemid=enrol.id` = sincronizada por un plugin; si `component` está relleno, la UI manual no puede quitarla), `modifierid`, `timemodified`. Índices `(userid, contextid, roleid)` y `(roleid, contextid)` |
| `role_capabilities` | **Permiso de un rol sobre una capability en un contexto**. En contexto sistema = *definición* del rol; en otros = *override*. UNIQUE `(roleid, contextid, capability)` |
| `capabilities` | Catálogo de permisos, poblado desde `db/access.php` de cada plugin con `update_capabilities($component)` (`lib/accesslib.php` L2304) |
| `role_context_levels` | En qué niveles se puede **asignar** un rol (p.ej. student solo en curso y módulo) |
| `role_allow_assign/override/switch/view` | Matrices rol×rol: delegación (ver sección 6) |

### Permisos (`role_capabilities.permission`)
| Constante | Valor | Semántica |
|---|---|---|
| `CAP_INHERIT` | 0 | No hay fila (equivale a borrar la fila): hereda del contexto padre |
| `CAP_ALLOW` | 1 | Permitir |
| `CAP_PREVENT` | -1 | Denegar *pero un contexto inferior puede volver a permitir* |
| `CAP_PROHIBIT` | -1000 | Denegar **sin posibilidad de override** en ningún contexto inferior ni por otro rol |

### Capabilities (`<plugin>/db/access.php`)
Ejemplo real (`lib/db/access.php`):
```php
'moodle/course:update' => array(
    'riskbitmask' => RISK_XSS,
    'captype' => 'write',                 // read | write
    'contextlevel' => CONTEXT_COURSE,     // nivel "natural" (para UI de override)
    'archetypes' => array('editingteacher' => CAP_ALLOW, 'manager' => CAP_ALLOW),
    'clonepermissionsfrom' => 'moodle/site:config'   // opcional: copiar de otra cap al actualizar
),
```
- Nombre: `<tipo>/<plugin>:<acción>`; ~**755** definiciones en el código (core `lib/db/access.php` ≈ 230 + una por plugin).
- `captype` `write` activa el bloqueo de contexto y se niega siempre a guest/anónimo (`has_capability` L475-480).
- `riskbitmask` (`lib/accesslib.php` L139-149): `RISK_MANAGETRUST=0x1`, `RISK_CONFIG=0x2`, `RISK_XSS=0x4`, `RISK_PERSONAL=0x8`, `RISK_SPAM=0x10`, `RISK_DATALOSS=0x20`. Se muestran como iconos de advertencia en la UI de roles y bloquean a guest.
- `archetypes`: valores por defecto por arquetipo; al instalar/actualizar, `assign_legacy_capabilities()` crea `role_capabilities` en el **contexto sistema** para cada rol cuyo `archetype` coincida. Cambios posteriores del administrador **no se sobrescriben** en upgrades (solo capabilities nuevas).
- `*:config` y similares: `archetypes => array()` (nadie por defecto; el admin es siteadmin implícito).

## 3. Roles por defecto (creados en `lib/db/install.php`)

| shortname/archetype | Descripción funcional | Notas |
|---|---|---|
| `manager` | Gestor del sitio/categoría: ve y modifica casi todo, **no** es siteadmin | asignable en sistema, categoría, curso |
| `coursecreator` | Crea cursos en categorías | sistema/categoría |
| `editingteacher` | "Profesor" con edición | asignado al matricular; puede asignar `teacher`/`student` |
| `teacher` | "Profesor sin permiso de edición" | puede calificar, no editar |
| `student` | Estudiante | |
| `guest` | Acceso anónimo/invitado: lectura mínima; `isguestuser()` | rol de `$CFG->guestroleid` y `notloggedinroleid` |
| `user` | **"Usuario autenticado"**: rol implícito de todo usuario logueado en el **contexto sistema** (`$CFG->defaultuserroleid`) — **no está en `role_assignments`** | permisos como `moodle/user:editownprofile`, `moodle/course:request` |
| `frontpage` | "Usuario autenticado en la portada" (`$CFG->defaultfrontpageroleid`), implícito en el contexto del curso `SITEID` | |

Otras configuraciones de rol: `creatornewroleid` (rol que recibe quien crea un curso), `restorernewroleid`, `$CFG->siteadmins` (CSV de ids: siteadmin **no es un rol**).

Matriz por defecto de delegación (`get_default_role_archetype_allows`, L2187):
| Rol | assign | override | switch | view |
|---|---|---|---|---|
| manager | manager, coursecreator, editingteacher, teacher, student | todos | editingteacher, teacher, student, guest | todos |
| editingteacher | teacher, student | teacher, student, guest | teacher, student, guest | coursecreator, editingteacher, teacher, student |
| teacher | — | — | student, guest | ídem editingteacher |
| student | — | — | — | coursecreator, editingteacher, teacher, student |

## 4. Algoritmo de resolución: `has_capability()`

Firma: `has_capability($capability, context $context, $user = null, $doanything = true)` (L432). Pasos:

1. **Validaciones previas** (cortocircuitos):
   - capability inexistente → `false` (+debugging); `userid=0` con `forcelogin` → `false`.
   - guest/anónimo con `captype='write'` o riesgo XSS/CONFIG/DATALOSS → `false`.
   - contexto bloqueado + `write` → `false` (salvo `managecontextlocks`; siteadmin sujeto a `contextlockappliestoadmin`).
   - usuario borrado/inexistente (se mira `context_user::instance`) → `false`.
   - `$USER->loginascontext` (login-as) restringe el alcance.
   - **siteadmin** (`is_siteadmin`, con `doanything=true`) → `true`, salvo que haya hecho *switch role* en esa rama.
2. `$context->reload_if_dirty()`: invalidación (sección 5).
3. Obtiene `accessdata` (`$USER->access` o `get_user_accessdata($userid)`), llama `has_capability_in_accessdata()` (L788):

```text
paths = [path del contexto, y cada prefijo ancestro]     // de abajo hacia arriba
roles = {}
si hay role-switch (accessdata['rsw'][path en paths]):    // el más cercano
        roles = {rol_switch, defaultuserroleid}
sino:   roles = ∪ accessdata['ra'][path] para path en paths   // todos los roles asignados en el camino
rdefs = get_role_definitions(roles)                       // role_capabilities de esos roles (cache 'roledefs')
allowed = false
para cada rol en roles:
    para cada path en paths (de más cercano a más lejano):
        si rdefs[rol][path][cap] existe:
            si perm == PROHIBIT → return false           // PROHIBIT en cualquier punto/rol gana siempre
            si aún no hay perm para ese rol: permrol = perm   // el MÁS CERCANO gana (para ese rol)
    allowed |= (permrol == ALLOW)
return allowed
```

Reglas resumidas:
1. **Dentro de un rol**: el permiso en el contexto más cercano gana (override en curso/módulo vence a la definición del sistema). `INHERIT` = ausencia de fila.
2. **Entre roles**: si **algún** rol da `ALLOW` (efectivo) → permitido ("unión de permisos"); `PREVENT` de un rol no anula el `ALLOW` de otro.
3. **`PROHIBIT`** en cualquier rol y cualquier contexto del camino → denegado, siempre.
4. Sin ningún `ALLOW` → denegado (default deny).

> [!example] Ejemplo
> Student tiene `mod/forum:replypost = ALLOW` (sistema). Un profesor hace override en el foro (contexto módulo) a `PREVENT` para student → el estudiante no puede responder en ese foro (nearest wins), pero sí en otros. Si en cambio pone `PROHIBIT`, ni siquiera un segundo rol del estudiante (p.ej. un rol personalizado "ayudante" con ALLOW) le restituye el permiso.

### Caché de `accessdata` (cabecera de `lib/accesslib.php`, `get_user_roles_sitewide_accessdata` L915)
Estructura en `$USER->access` (sesión):
```php
$accessdata = [
  'ra'   => ['/1' => [7=>7], '/1/3/45' => [5=>5]],   // path de contexto → roles asignados
  'rsw'  => [],                                       // role switches: path → roleid
  'time' => 1731000000,
];
```
- Carga **inicial** (`load_all_capabilities`, tras `complete_user_login`): una consulta `SELECT ctx.path, ra.roleid FROM role_assignments ra JOIN context ctx WHERE ra.userid=:u`, más los roles implícitos `defaultuserroleid` (en `/1`) y `defaultfrontpageroleid` (en el contexto de la portada). **No** se precargan permisos: las definiciones de rol (`role_capabilities`) se cargan perezosamente, por rol, en la cache de aplicación `roledefs` (`lib/db/caches.php` L318, MODE_APPLICATION, staticacceleration 30) mediante `get_role_definitions()`.
- Para usuarios no logueados: `get_role_access($CFG->notloggedinroleid)`; guest: `get_role_access($guestrole->id)`.
- **Invalidez ("dirty contexts")**: cuando se asigna/quita un rol o se hace override se llama `mark_context_dirty($path)` (flag de cache `accesslib/dirtycontexts`) y `mark_user_dirty($userid)` (`accesslib/dirtyusers`, L1837 con expiración `sessiontimeout`). En cada petición se cargan los dirty flags; cualquier comprobación en o bajo un contexto sucio provoca recarga transparente de `$USER->access` (`context::reload_if_dirty`, L1061). Cambios a nivel sistema invalidan a todos.
- Role switch (`role_switch($roleid, $context)` L4412): agrega `rsw[path]=roleid` ("ghost RA"): el usuario ve el curso **como** otro rol (típico: profesor → "ver como estudiante"). Requiere `moodle/role:switchroles` y que la matriz `role_allow_switch` lo permita (`get_switchable_roles`); no se puede cambiar a roles sin `moodle/course:view`. Siteadmin conmutado vuelve a evaluación normal.

### `get_users_by_capability()` (L3856) / `get_with_capability_join()` (L3600+)
Resuelve "¿quién puede X en C?" **en SQL** pero con una fase PHP previa:
1. Calcula en PHP, para cada rol, el permiso efectivo de la cap por path de contexto (mismo "más cercano gana, PROHIBIT absoluto"). Resultado: conjuntos `needed` (roles con ALLOW) y `prohibited`.
2. Si `defaultuserroleid` está en `needed` ⇒ **todos** los usuarios (salvo prohibidos/guest/deleted).
3. Genera `JOIN (SELECT DISTINCT userid FROM role_assignments WHERE contextid IN (<ids del path>) AND roleid IN (<needed>))`, con `LEFT JOIN ... rap IS NULL` para excluir roles prohibidos.
4. Opcional: restringe por grupos (`groups_members`), `moodle/site:accessallgroups`, orden por `ul.timeaccess` (solo en curso).
- Para usuarios **matriculados** con una capability: `get_enrolled_sql($context, $withcapability, $groupids, $onlyactive)` en `lib/enrollib.php` combina `get_enrolled_join()` + `get_with_capability_join()`.

## 5. Asignación, override y delegación

- **Asignar rol**: `role_assign($roleid, $userid, $contextid, $component='', $itemid=0)` (L1579): valida que `component` sea de la forma `tipo_plugin` si hay `itemid`, evita duplicados `(roleid,userid,contextid,component,itemid)`, inserta, `mark_user_dirty()`, y dispara `\core\event\role_assigned` (los plugins de `enrol` y `tool_cohortroles` escuchan). Quitar: `role_unassign()`, `role_unassign_all($params,$subcontexts,$includemanual)`.
- **Override**: `assign_capability($cap, $permission, $roleid, $contextid, $overwrite)` (L1411): `INHERIT` borra fila; resto hace upsert en `role_capabilities` y emite `capability_assigned`. UI: `admin/roles/override.php` (requiere `moodle/role:override` y `role_allow_override`), `admin/roles/permissions.php`, `admin/roles/check.php` ("comprobar permisos" de un usuario concreto).
- **Delegación en tres matrices** (UI `admin/roles/allow.php`): `get_assignable_roles($context)` (L3252: roles que el usuario actual puede asignar en ese contexto, = `role_allow_assign` ∩ `role_context_levels` ∩ cap `moodle/role:assign`), `get_overridable_roles()` (L3448), `get_switchable_roles()` (L3337).
- **Asignaciones gestionadas por plugins**: `component='enrol_self'`, `enrol_cohort`, `tool_cohortroles`, `auth_*`; son "bloqueadas" para la UI manual y se reconcilian por tarea programada.
- **Roles en contexto de usuario** (tutor/padre/mentor): se asigna un rol sobre `context_user` del hijo; da acceso a su perfil/calificaciones. Soportado además masivamente por `admin/tool/cohortroles` (tabla `tool_cohortroles(cohortid, roleid, userid)`: "los miembros de la cohorte X tendrán al usuario U como mentor").
- **Capabilities de matrícula** ≠ capability de rol: `is_enrolled($context, $user, $withcapability, $onlyactive)` combina ambos mundos (ver [[moodle-matricula-enrol]]).
- `require_login($course, ...)` (`lib/moodlelib.php` L2262) = autenticación + comprobación de matrícula/`moodle/course:view` + visibilidad + restricción de acceso + política; `require_capability()` lanza `required_capability_exception`.

## 6. SQL de referencia (PostgreSQL, prefijo `mdl_`)

```sql
-- Roles que un usuario tiene en un curso (asignaciones directas y heredadas por categoría/sistema)
SELECT DISTINCT r.shortname, ctx.contextlevel, ra.component
FROM mdl_role_assignments ra
JOIN mdl_role r      ON r.id = ra.roleid
JOIN mdl_context ctx ON ctx.id = ra.contextid
JOIN mdl_context cc  ON cc.contextlevel = 50 AND cc.instanceid = :courseid
WHERE ra.userid = :userid
  AND (cc.path = ctx.path OR cc.path LIKE ctx.path || '/%');   -- ctx es el propio contexto o ancestro

-- has_capability equivalente (sin siteadmin ni role-switch; incluye rol 'user' implícito)
WITH target AS (SELECT path FROM mdl_context WHERE id = :ctxid),
chain AS (                                             -- contexto y ancestros, con profundidad
  SELECT c.id, c.depth FROM mdl_context c, target t
  WHERE t.path = c.path OR t.path LIKE c.path || '/%'
),
user_roles AS (
  SELECT ra.roleid FROM mdl_role_assignments ra JOIN chain ON chain.id = ra.contextid WHERE ra.userid = :userid
  UNION SELECT :defaultuserroleid                       -- $CFG->defaultuserroleid
),
nearest AS (                                            -- por rol, el permiso del contexto más cercano
  SELECT DISTINCT ON (rc.roleid) rc.roleid, rc.permission
  FROM mdl_role_capabilities rc JOIN chain ON chain.id = rc.contextid
  WHERE rc.capability = :cap AND rc.roleid IN (SELECT roleid FROM user_roles)
  ORDER BY rc.roleid, chain.depth DESC
),
prohibited AS (
  SELECT 1 FROM mdl_role_capabilities rc JOIN chain ON chain.id = rc.contextid
  WHERE rc.capability = :cap AND rc.permission = -1000
    AND rc.roleid IN (SELECT roleid FROM user_roles)
)
SELECT EXISTS (SELECT 1 FROM nearest WHERE permission = 1)
   AND NOT EXISTS (SELECT 1 FROM prohibited) AS allowed;

-- Subárbol de un contexto (todos los cursos y actividades bajo una categoría)
SELECT c.* FROM mdl_context c
WHERE c.path LIKE (SELECT path FROM mdl_context WHERE contextlevel=40 AND instanceid=:catid) || '/%';

-- Overrides existentes en un curso
SELECT r.shortname, rc.capability, rc.permission
FROM mdl_role_capabilities rc JOIN mdl_role r ON r.id=rc.roleid
JOIN mdl_context c ON c.id=rc.contextid AND c.contextlevel IN (50,70)
WHERE c.path LIKE (SELECT path FROM mdl_context WHERE contextlevel=50 AND instanceid=:courseid) || '%';
```

## Lecciones para la nueva plataforma

- **Replicar el modelo contexto+rol+capability, simplificado**: tabla `scope_node(id, type, ref_id, path ltree, parent_id)` (PostgreSQL `ltree` o `path text` con índice `text_pattern_ops` en vez de la cadena `/1/3/45`), niveles `PLATFORM > ORG/CATEGORY > COURSE > ACTIVITY` y `USER` (para tutores/acudientes). `role_assignment(user_id, role_id, scope_id, source, source_id)` donde `source/source_id` replica `component/itemid` (manual vs. matrícula vs. sync) — evita que la sincronización borre asignaciones manuales.
- **Mantener 4 estados de permiso** (`INHERIT/ALLOW/PREVENT/PROHIBIT`) y la regla *"más cercano gana por rol, PROHIBIT absoluto, unión de roles"*: es lo que permite que un profesor restrinja a estudiantes en una actividad sin tocar la definición global. Si se simplifica a ALLOW/DENY, documentar que se pierde el "prevent revocable".
- **Permisos como datos, no como `@PreAuthorize("hasRole")` rígido**: catálogo `capability(name, type read|write, level, risk_bitmask, archetype_defaults jsonb)` sembrado desde cada módulo (equivale a `db/access.php`). En Spring: `PermissionEvaluator` personalizado (`hasPermission(#courseId,'COURSE','course:update')`) + anotaciones `@PreAuthorize`; el algoritmo de `has_capability_in_accessdata` cabe en ~60 líneas Java.
- **Cache en dos capas** como Moodle: (a) por usuario, solo los **ids de roles por path** (barato de cargar, va en el JWT/sesión Redis o `Caffeine`), (b) global `roledefs` (rol → capability → path → permiso) en cache distribuida con invalidación por *dirty flags* por nodo/usuario (`mark_context_dirty/mark_user_dirty`) publicados vía Redis pub/sub o eventos. Evita meter permisos en el JWT (se quedan obsoletos).
- **`siteadmin` fuera del modelo de roles** (lista de super-admins con cortocircuito) pero con "switch role" para probar la vista de estudiante; implementar `switch role` y `login as` desde el principio (los profesores lo piden), con auditoría.
- **Consulta inversa eficiente** ("¿quién puede X aquí?"): copiar la estrategia de `get_with_capability_join` — resolver permisos por rol en la capa de aplicación y producir un `IN (roles needed) / NOT IN (roles prohibited)` sobre `role_assignment` filtrado por los nodos del path; no evaluar permisos fila a fila en SQL.
- **Matrices de delegación explícitas** (`role_allow_assign/override/switch/view`) como tablas administrables; mantenerlas desde el día 1 evita que un rol "profesor" se escale a "manager". Añadir `role_context_levels` (en qué niveles es asignable un rol).
- **Bloqueo de contexto (`locked`)** para cursos archivados/cerrados: bandera en el nodo que anula todas las capabilities de tipo `write` — barato y muy útil para cierres de periodo académico.
- **Evitar**: el rol implícito `user`/`frontpage` fuera de `role_assignments` (comportamiento mágico que obliga a tratamientos especiales en cada consulta); en la nueva plataforma materializarlo como rol "AUTHENTICATED" evaluado explícitamente. También evitar `riskbitmask` como entero opaco: usar `text[]`/enum de riesgos.

## Rutas clave en el código

| Tema | Ruta |
|---|---|
| Constantes y API de permisos | `lib/accesslib.php` (`has_capability` L432, `has_capability_in_accessdata` L788, `get_user_roles_sitewide_accessdata` L915, `get_user_accessdata` L975, `assign_capability` L1411, `role_assign` L1579, `get_users_by_capability` L3856, `get_with_capability_join` ~L3600, `role_switch` L4412, `update_capabilities` L2304, `get_default_role_archetype_allows` L2187, `get_assignable_roles` L3252) |
| Contextos | `lib/classes/context.php`, `lib/classes/context/{system,user,coursecat,course,module,block}.php`, `lib/classes/context_helper.php` |
| Definición de capabilities | `lib/db/access.php`, `mod/*/db/access.php`, `enrol/*/db/access.php`, `blocks/*/db/access.php` |
| Roles por defecto | `lib/db/install.php` (creación de roles y `set_role_contextlevels`) |
| Esquema | `lib/db/install.xml` (`context`, `role*`, `capabilities`) |
| Cache `roledefs` | `lib/db/caches.php` |
| UI de administración de roles | `admin/roles/{manage,define,assign,override,permissions,check,allow,usersroles}.php`, `admin/roles/classes/` |
| Roles por cohorte / mentores | `admin/tool/cohortroles/` |
| Capability overview | `admin/tool/capability/` |
| `require_login` | `lib/moodlelib.php` L2262 |
