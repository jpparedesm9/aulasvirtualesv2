---
tipo: conocimiento
estado: vigente
fecha: 2026-10-06
tags: [moodle, moodle5, profundo, permisos, accesslib, cache, rendimiento]
---

# Moodle 5.0 (profundo): accessdata, caché de permisos, `has_capability` y SQL de usuarios matriculados

Complementa [[moodle-contextos-roles-capabilities]] (modelo y reglas), [[moodle-matricula-enrol]] (tablas `enrol`/`user_enrolments`) y [[moodle-eventos-hooks-tareas-cache]] (MUC). Aquí se baja al **mecanismo exacto**: qué se carga, dónde vive, cuándo se invalida y qué SQL genera cada API. Todo verificado leyendo `lib/accesslib.php`, `lib/enrollib.php`, `lib/classes/context.php` y `user/classes/table/participants_search.php` de Moodle 5.0.11. Continúa en [[moodle-profundo-pitfalls-escala-permisos]] y [[moodle-profundo-diseno-equivalente-spring-postgresql]].

> [!warning] Corrección importante sobre el "cache accessdata"
> **En Moodle 5.0 NO existe una definición MUC `core/accessdata`** (se buscó en `lib/db/caches.php`: no está). El `accessdata` es un array PHP guardado en **`$USER->access` dentro de la sesión** (sesión en BD/Redis/archivo, ver [[moodle-autenticacion-sesiones]]). Las únicas cachés MUC de permisos son `core/roledefs` y `core/capabilities`; la "invalidez" se hace con **flags en la tabla `cache_flags`** (BD), no con MUC. Las funciones `load_user_accessdata` y `load_course_context` del Moodle 2.x **ya no existen**: hoy se carga **todo** `role_assignments` del usuario de una sola vez.

## 1. Las tres capas de datos de permisos

| Capa | Dónde vive | Qué contiene | Alcance | Quién la invalida |
|---|---|---|---|---|
| `$USER->access` (accessdata) | Sesión PHP del usuario | `ra[path][roleid]`, `rsw[path]=roleid`, `time` | Por usuario/sesión | `mark_user_dirty`, `context->mark_dirty` (flags en BD) |
| `$ACCESSLIB_PRIVATE->cacheroledefs` | Memoria del proceso PHP (por request) | definiciones de rol (`role_capabilities`) ya cargadas | Por request | Fin de request |
| MUC `core/roledefs` | Store de aplicación (file/Redis/memcached) | `roleid → path → capability → permission` | Global, compartida por todos | `accesslib_clear_role_cache($roleid)` |
| MUC `core/capabilities` | Store de aplicación | tabla `capabilities` completa (`name → fila`) | Global, TTL 3600 s | `update_capabilities()` |
| `cache_flags` (tabla BD) | PostgreSQL | marcas `accesslib/dirtyusers` y `accesslib/dirtycontexts` con `expiry` y `timemodified` | Global | `gc_cache_flags()` (tarea `cache_cleanup_task`) |

Definiciones (`lib/db/caches.php`): `capabilities` L153 (`staticaccelerationsize=2`, `ttl=3600`), `roledefs` L318 (`simplekeys`, `simpledata`, `staticacceleration`, `staticaccelerationsize=30`).

## 2. Estructura y carga de `$USER->access`

```php
$USER->access = [
  'ra'   => [                       // role assignments, indexados por PATH del contexto
     '/1'        => [ 7 => 7 ],     // rol "user" implícito (defaultuserroleid) en sistema
     '/1/2'      => [ 8 => 8 ],     // rol "frontpage" implícito en el curso SITEID (contexto portada)
     '/1/3/45'   => [ 5 => 5 ],     // student en el curso 45
     '/1/3'      => [ 1 => 1 ],     // manager en la categoría 3
  ],
  'rsw'  => [ '/1/3/45' => 4 ],     // switch role: en ese path "soy" el rol 4
  'time' => 1731000000,             // cuándo se cargó (para comparar con los flags dirty)
];
```

Flujo de carga (`lib/accesslib.php`):

```text
has_capability()                              (L432)
  └─ if !isset($USER->access) → load_all_capabilities()                (L1033)
        ├─ unset($USER->access); $USER->access = get_user_accessdata($USER->id)   (L975)
        │     ├─ userid==0      → get_role_access($CFG->notloggedinroleid)  (ra['/1'][rol])
        │     ├─ isguestuser    → get_role_access(guest role)
        │     └─ resto          → get_user_roles_sitewide_accessdata($userid)  (L915)
        │            1) ra['/1'][defaultuserroleid]            (rol "user")
        │            2) ra[path de portada][defaultfrontpageroleid]
        │            3) SELECT ctx.path, ra.roleid FROM role_assignments ra
        │                 JOIN context ctx ON ctx.id = ra.contextid WHERE ra.userid = :userid
        ├─ unset($USER->mycourses)
        └─ $USER->enrol = ['enrolled'=>[], 'tempguest'=>[]]   // caché de matrícula activa
```

- **Una sola consulta** (`usercontextrole` index `(userid, contextid, roleid)` en `role_assignments`) + un JOIN a `context`. No hay carga perezosa por curso.
- **Tamaño por usuario**: una entrada por *path distinto* con rol (no por rol). Estimación por código: ~30-45 bytes por path + ~12 por rol serializados en PHP. Estudiante en 10 cursos ≈ 0,6 KB; profesor en 200 cursos ≈ 10 KB; manager con un solo RA en categoría ≈ 0,2 KB; un usuario con RA en 5.000 contextos ≈ 250 KB (se escribe en cada guardado de sesión). Esto es por qué **`role_assignments` a nivel de módulo se evitan** (los roles locales por actividad hacen crecer la sesión).
- La carga ocurre **en la primera `has_capability` de la request**, no en el login (`complete_user_login` no la llama). Las sesiones largas conservan `access['time']` antiguo y se refrescan solo por flags dirty.
- Para *otro* usuario (`has_capability($cap,$ctx,$otheruserid)`): `get_user_accessdata($otheruserid, true)` guarda en `$ACCESSLIB_PRIVATE->accessdatabyuser[$userid]` (memoria de la request, **sin caché** entre requests → 1 consulta por usuario consultado; ver N+1 en [[moodle-profundo-pitfalls-escala-permisos]]).
- En CLI/cron (`CLI_SCRIPT`) no se cargan flags: `get_user_accessdata` consulta `get_cache_flag('accesslib/dirtyusers', $userid, $access['time'])` por usuario (L986).

## 3. Definiciones de rol: `get_role_definitions` (L303)

```php
function get_role_definitions(array $roleids):
    uncached = roleids - keys(static $ACCESSLIB_PRIVATE->cacheroledefs)
    si uncached:
        MUC 'core/roledefs'->get_many(uncached)        // rol → [path → [cap → perm]]
        las que falten: get_role_definitions_uncached()  // L337
    return solo los roles pedidos
```

`get_role_definitions_uncached`: `SELECT ctx.path, rc.roleid, rc.capability, rc.permission FROM role_capabilities rc JOIN context ctx ... JOIN capabilities cap ... WHERE rc.roleid IN (...)` → **todas las filas (definición en sistema + todos los overrides en cualquier contexto) de esos roles**. Resultado `rdefs[roleid][path][capability] = perm`, ordenado por path con `ksort` (padres antes que hijos).

> [!info] Consecuencia de diseño
> La caché `roledefs` guarda **todos los overrides del rol en todo el sitio**. Con 1.529 filas en `role_capabilities` (instalación vacía) es trivial (~590 kB de tabla); en sitios con muchos overrides por curso/actividad la entrada de un rol (p.ej. `student`) crece y cada request debe deserializarla. Por eso `staticaccelerationsize=30` (mantener en memoria del proceso hasta 30 roles) y el comentario del código: *"can be hit hundreds of times per page"*.

## 4. Invalidación: qué dispara qué

| Cambio | Función | Marca/Invalidación | Efecto sobre sesiones abiertas |
|---|---|---|---|
| Asignar rol (incluye matricular con rol) | `role_assign` (L1579) → `mark_user_dirty($userid)` L1654, `core_course_category::role_assignment_changed`, evento `role_assigned`, hook `after_role_assigned` | flag `accesslib/dirtyusers[userid]` | Solo **ese usuario** recarga `$USER->access` en su siguiente request |
| Quitar rol | `role_unassign_all` (L1720) → `mark_user_dirty` por fila L1755/L1798 | ídem | Ídem |
| Matricular / cambiar estado de `user_enrolments` | `enrol_plugin::enrol_user` L2112 (→ `role_assign`), `update_user_enrol` L2214 (`mark_user_dirty` L2265), `unenrol_user` L2294 (`mark_user_dirty` L2370) y `unset($USER->enrol['enrolled'][$courseid])` | dirtyusers + invalida `core/suspended_userids` por curso (`cache_helper::invalidate_by_definition`, MODE_REQUEST) | Solo ese usuario |
| Cambiar estado de la **instancia** `enrol` (activar/desactivar método) | `update_status` → `$context->mark_dirty()` (enrollib L2731/L2784), `enrol/editinstance.php:95` | flag `accesslib/dirtycontexts[path del curso]` | **Todos** los usuarios con sesión en ese curso (sus `$USER->enrol` y access se recargan) |
| Habilitar/deshabilitar un plugin enrol globalmente | `lib/classes/plugininfo/enrol.php:80` | `context_system->mark_dirty()` | **Todas las sesiones** del sitio |
| Cambiar definición de rol u override de capability | `assign_capability` L1411 / `unassign_capability` / `update_capabilities` | **solo** `accesslib_clear_role_cache($roleid)`: borra el rol de `cacheroledefs` y de MUC `roledefs` (L265, L1389, L1472, L1517, L2288, L4830) | **Inmediato para todos** sin marcar nada: las sesiones no guardan definiciones, solo asignaciones |
| Mover contexto (cambia `path`) | `context::update_moved` → `mark_dirty()` (context.php L511) | dirtycontexts[nuevo path] | Todos los de ese subárbol |
| Bloquear/desbloquear contexto | `set_locked` → `mark_dirty()` L533 | ídem | Ídem |
| Switch role | `role_switch` (L4412): `$USER->access['rsw'][$ctx->path] = $roleid`; `0` borra | **ninguna** (solo la sesión) | Solo esa sesión |
| Login-as | `session\manager::loginas` (`lib/classes/session/manager.php` ~L1143): `$user->realuser`, `$user->loginascontext` | nueva sesión de usuario destino | Restringe `has_capability` al subárbol de `loginascontext` |

### `reload_if_dirty()` (context.php L1001) y `mark_dirty()` (L1053)

```php
// Se llama en cada has_capability(), is_enrolled() (usuario actual) y load_temp_course_role()
function reload_if_dirty():
    si CLI: dirtycontexts = [] (no se leen flags)
    sino:
        si !isset($USER->access['time']) return                // aún no cargado
        changedsince = $USER->access['time'] - 2               // margen por relojes de cluster
        si !isset(dirtycontexts): dirtycontexts = get_cache_flags('accesslib/dirtycontexts', changedsince)   // 1 SELECT
        si !isset(dirtyusers[$USER->id]): dirtyusers[uid] = get_cache_flag('accesslib/dirtyusers', uid, changedsince)  // 1 SELECT
    dirty = dirtyusers[uid] ó algún path ancestro(ctx, incluido) ∈ dirtycontexts
    si dirty: reload_all_capabilities()

function mark_dirty():                       // contexto
    set_cache_flag('accesslib/dirtycontexts', $this->_path, 1, time() + $CFG->sessiontimeout)
    + actualiza dirtycontexts en memoria de la request
```

- **Costo constante por request: 2 SELECT sobre `cache_flags`** (una trae *todos* los contextos sucios con `timemodified > access.time-2`, la otra el flag del usuario), memoizados en `$ACCESSLIB_PRIVATE` (`dirtycontexts`, `dirtyusers`). `cache_flags` solo tiene índices separados `flagtype` y `name` (install.xml L2500); `set_cache_flag` hace SELECT + UPDATE/INSERT.
- Los flags caducan a `time() + $CFG->sessiontimeout` (ninguna sesión puede ser más vieja que eso). `gc_cache_flags()` los purga en `cache_cleanup_task`.
- `reload_all_capabilities()` (L1069): copia `rsw`, `accesslib_clear_all_caches(true)` (reinicia también `context::$cache`), `unset($USER->access)`, resetea dirty en memoria (`dirtyusers = [uid=>false]`), `load_all_capabilities()` (1 consulta de RAs), y **re-aplica los switch roles** verificando `moodle/role:switchroles` en cada contexto (1 SELECT `context` + `has_capability` por switch). Costo: 1 consulta + deserialización; **no** recarga definiciones (esas siguen en MUC).

> [!tip] Idea para la nueva plataforma
> Moodle separa **asignaciones (por sesión, versionadas con flags)** de **definiciones (globales, invalidadas por rol)**. Es la misma partición que conviene en Redis: `perm:ra:{userId}` con versión, `perm:rdef:{roleId}`. Ver [[moodle-profundo-diseno-equivalente-spring-postgresql]].

## 5. `has_capability` paso a paso (con costos)

```mermaid
flowchart TD
    A([has_capability cap, ctx, user, doanything]) --> B{"during_initial_install"}
    B -->|sí| B1[true solo en instalador, si no false]
    B -->|no| C{"cap existe?<br/>get_capability_info -> MUC capabilities"}
    C -->|no| C1[debugging y false]
    C -->|sí| D{"userid==0 y forcelogin"}
    D -->|sí| D1[false]
    D -->|no| E{"cap write o riesgo XSS/CONFIG/DATALOSS<br/>y guest/no logueado"}
    E -->|sí| E1[false]
    E -->|no| F{"contextlocking y cap write<br/>y ctx.locked (propio o ancestro)"}
    F -->|sí, cap != managecontextlocks| F1{"siteadmin y no contextlockappliestoadmin"}
    F1 -->|no| F2[false]
    F1 -->|sí| G
    F -->|no| G{"userid != 0 y usuario existe<br/>USER->deleted o context_user::instance"}
    G -->|borrado/inexistente| G1[false]
    G -->|ok| H{"ctx.path vacío o depth 0"}
    H -->|sí| H1[siteadmin ? true : false]
    H -->|no| I{"USER->loginascontext y<br/>NOT is_parent_of ctx"}
    I -->|sí| I1[false]
    I -->|no| J{"doanything y is_siteadmin"}
    J -->|sí| J1{"otro usuario, o sin rsw,<br/>o sin switch en la rama del path"}
    J1 -->|sí| J2[true]
    J1 -->|no, admin con switch| K
    J -->|no| K["ctx.reload_if_dirty<br/>(2 SELECT cache_flags por request)"]
    K --> L{"USER->access cargado"}
    L -->|no| L1[load_all_capabilities: 1 SELECT RAs]
    L1 --> M
    L -->|sí| M["has_capability_in_accessdata"]
    M --> N["paths = ctx + ancestros (parseo de cadena)"]
    N --> O{"rsw en algún path?"}
    O -->|sí| O1["roles = switchrole + defaultuserroleid"]
    O -->|no| O2["roles = unión ra[path] de todos los paths"]
    O1 --> P
    O2 --> P["rdefs = get_role_definitions(roles) -> memoria / MUC / BD"]
    P --> Q["por cada rol, de path cercano a lejano:<br/>PROHIBIT -> return false inmediato<br/>primer perm visto = permiso del rol"]
    Q --> R{"algún rol con ALLOW"}
    R -->|sí| R1[true]
    R -->|no| R2[false]
```

Orden de cortocircuitos real (L432-L552): *instalación → legacy → capability existe → userid → guest/riesgo → lock → usuario existe → path válido → loginas → siteadmin → dirty → carga → algoritmo*. Observaciones verificadas:

1. **`doanything`**: el histórico `moodle/site:doanything` desapareció en 2.0 (`strpos($capability,'moodle/legacy:')` lanza excepción). Hoy `$doanything=false` solo sirve para **ignorar al siteadmin** (p.ej. listar "quién puede X" sin contar admins). Es un parámetro booleano estricto (L449).
2. **siteadmin** (`is_siteadmin`, L702): `in_array($userid, explode(',', $CFG->siteadmins))`, con caché estática de un solo usuario (el comentario dice "150+ llamadas en la página de curso"). Un admin con *role switch* en la rama del contexto **deja de ser admin en esa rama** (L526-L545).
3. **Guest/no logueado**: los roles se leen igual (guest role en `ra['/1']`), pero se bloquea cualquier cap `write` o con riesgo XSS/CONFIG/DATALOSS **antes** de mirar roles.
4. **`$context->locked`** llama `is_locked()` (context.php L706) que **sube por los padres recursivamente** (bloquear un curso bloquea sus módulos).
5. **Costo por llamada** una vez caliente: `get_capability_info` (array estático/MUC), `rtrim` por cada nivel del path (≤ 6 niveles), `get_role_definitions` (array en memoria), recorrido roles × paths (O(R·D), típicamente 2×4). Del orden de microsegundos; el problema nunca es una llamada sino **miles de llamadas en bucle** (ver pitfalls).

### Variantes

| API | Semántica | Notas de rendimiento |
|---|---|---|
| `has_any_capability(array, ctx)` L601 | OR: `foreach has_capability` | "poner primero las caps que más usuarios tienen" |
| `has_all_capabilities(array, ctx)` L626 | AND | idem inverso |
| `require_capability` L872 | `has_capability` o lanza `required_capability_exception` | **no** llama a `require_login`; ver ADR en [[moodle-seguridad-privacidad]] |
| `require_all_capabilities` | AND con excepción | |
| `has_capability_in_accessdata($cap,$ctx,&$access)` L788 | núcleo puro: **sin** siteadmin, locks, guest ni dirty | usable con un `accessdata` arbitrario (tests, WS) |
| `is_viewing($ctx,$user,$withcap)` L1948 | `moodle/course:view` en el curso (admin/manager "inspector", **no matriculado**) + cap opcional | "viewing users appear out of nowhere" |
| `is_guest($ctx,$user)` L1906 | true si es el usuario guest, **o** no tiene `course:view` y **no** está matriculado activo (`is_enrolled(..., onlyactive=true)`) | |
| `is_enrolled($ctx,$user,$cap,$onlyactive)` enrollib L1385 | ver 7 | |
| `get_user_capability_course($cap, $userid)` L4379 | cursos donde el usuario tiene la cap | ver 8 |

### Role switching (`rsw`) en detalle

- `course/switchrole.php`: exige `moodle/role:switchroles` (editingteacher y manager por defecto) y que el rol destino esté en `get_switchable_roles` (L3337: join `role_allow_switch` ∩ roles que el usuario tiene en el contexto/padres; admin puede cualquiera).
- `role_switch($roleid, $ctx)`: `$USER->access['rsw'][$ctx->path] = $roleid`. En `has_capability_in_accessdata`, el **switch más cercano** al contexto sustituye **todas** las asignaciones: `roles = {rolSwitch, defaultuserroleid}` (no se suman los roles reales ni los de categoría).
- `is_role_switched($courseid)` solo mira el path del curso. `require_login` salta comprobaciones de visibilidad/matrícula si `is_role_switched` (moodlelib.php ~L2500) — el profesor "ve como estudiante" aunque el curso esté oculto.
- Sobrevive a `reload_all_capabilities` (lo re-aplica); se pierde al cerrar sesión.
- Hook `after_role_switched` se despacha al cambiar.

### Login-as

`$USER->loginascontext` limita las caps al subárbol (`is_parent_of($context, true)`); en `require_login` el real user debe estar matriculado/viewing/admin; en `enrol_get_my_courses` con `loginascontext` de curso, lista **solo** ese curso (enrollib ~L700 "anything else is asking for trouble").

## 6. `get_users_by_capability` y `get_with_capability_join` (SQL generado)

`get_with_capability_join($ctx, $cap|[caps], 'u.id')` (L3626) es **la** pieza que invierte la pregunta. Algoritmo:

```text
ctxids  = ids del path del contexto  → "1,3,45,212"
paths   = [/1/3/45/212, /1/3/45, /1/3, /1]
1. SELECT rc.roleid, rc.permission, rc.capability, ctx.path
     FROM role_capabilities rc JOIN capabilities cap ... JOIN context ctx
    WHERE rc.contextid IN (<ctxids>) AND rc.capability IN (<caps>)
      [AND (cap.captype='read' OR cap.name='moodle/site:managecontextlocks')   -- si ctx bloqueado]
2. Para cada cap, de path cercano a lejano, por rol:
      PROHIBIT -> access[cap][rol] = PROHIBIT (siempre pisa)
      otro     -> primer valor visto gana
3. needed[cap]    = roles con ALLOW sin prohibit
   prohibited[cap]= roles con PROHIBIT
   - si prohibited[cap][defaultuserroleid]  -> nadie tiene la cap (se descarta)
   - si en portada y prohibited[frontpagerole] -> nadie
4. needed vacío -> sql_join('', '1 = 2', cannotmatchanyrows=true)  → NO ejecutar consulta
5. Construcción del JOIN
```

SQL resultante (caso sin prohibits — el más común):

```sql
SELECT ... FROM mdl_user u
JOIN (SELECT DISTINCT userid
        FROM mdl_role_assignments
       WHERE contextid IN (1,3,45,212)          -- ctx y ancestros: ≤ 6 ids
         AND roleid IN (5,3,4)                  -- roles "needed"
     ) ra ON ra.userid = u.id
WHERE u.deleted = 0 AND u.id <> :guestid        -- siempre: sin borrados ni guest
```

Con prohibits para un rol distinto del default:

```sql
JOIN (SELECT DISTINCT userid FROM (
        SELECT ra.userid
          FROM mdl_role_assignments ra
     LEFT JOIN mdl_role_assignments rap
            ON rap.userid = ra.userid AND rap.contextid IN (1,3,45) AND rap.roleid IN (<prohibidos>)
         WHERE ra.contextid IN (1,3,45) AND ra.roleid IN (<needed>) AND rap.id IS NULL
      ) us) ra ON ra.userid = u.id
```

Si el rol `defaultuserroleid` (user) está en `needed` → **todos los usuarios** (sin JOIN; `UNION` con `SELECT id FROM user WHERE id NOT IN (SELECT userid ... prohibidos)` si hay prohibits). Ejemplo típico: capability otorgada a "usuario autenticado" ⇒ escanea la tabla `user` completa.

`get_users_by_capability(ctx, cap, fields, sort, limitfrom, limitnum, groups, exceptions, ..., useviewallgroups)` (L3856) añade:
- Campos por defecto `u.*` (+ `ul.timeaccess AS lastaccess` en curso) y orden `ul.timeaccess` (curso) / `u.lastaccess`.
- `LEFT JOIN user_lastaccess ul ON ul.userid=u.id AND ul.courseid=:course` solo si el sort/fields lo mencionan.
- Grupos: `LEFT JOIN (SELECT DISTINCT userid FROM groups_members WHERE groupid IN (...)) gm` y `gm.userid IS NOT NULL`; con `useviewallgroups` hace **otra llamada recursiva** a `get_users_by_capability('moodle/site:accessallgroups')` y la inyecta como `OR u.id IN (<lista de ids>)` (IN gigante).
- `exceptions`: `u.id NOT IN (...)`.
- **Nota importante**: devuelve usuarios con el rol *asignado* en el path, **no exige matrícula**. Para "matriculados con capability" se usa `get_enrolled_sql`.
- `get_with_capability_sql` (L5180): `SELECT DISTINCT cu1_u.id FROM user cu1_u <join> WHERE deleted=0 AND <where>`: subconsulta reutilizable.
- Limitación consciente: **no considera role switch** ni `loginas`; evalúa solo `role_assignments`+definiciones.

## 7. Matrícula: `is_enrolled`, `get_enrolled_join`, `get_enrolled_sql`

### `is_enrolled($context, $user, $withcapability, $onlyactive)` (enrollib.php L1385)

```text
coursectx = $context->get_course_context()
si userid==0 o guest → false
si curso != SITEID:                                    // todos "están matriculados" en la portada
    si userid == $USER->id:
        coursectx->reload_if_dirty()
        si $USER->enrol['enrolled'][courseid] > time() → (cap opcional) return true     // caché en sesión
    si $onlyactive:
        until = enrol_get_enrolment_end(courseid, userid)     // L1278: 1 SELECT ue⋈enrol⋈user (activas) + sweep temporal
        si until === false → false
        si usuario actual: $USER->enrol['enrolled'][courseid] = (until==0 ? ENROL_MAX_TIMESTAMP : until)
    sino:                                                // cualquier matrícula, aun caducada/suspendida
        SELECT 'x' FROM user_enrolments ue JOIN enrol e ON e.id=ue.enrolid AND e.courseid=:c JOIN user u ... WHERE ue.userid=:u AND u.deleted=0
si $withcapability: has_capability(cap, $context, $userid)    // además de estar matriculado
return true
```

- `enrol_get_enrolment_end` recorre las matrículas activas (status=0, instancia habilitada) y construye una línea de tiempo `changes[timestamp] = ±1` para saber si **ahora** hay al menos una vigente y cuándo termina la siguiente; devuelve el fin o 0 (sin fin). Esto permite cachear en sesión "matriculado hasta T".
- Clave: **`onlyactive=false` no usa caché** (1 SELECT por llamada); `onlyactive=true` sí. Usar `true` en rutas calientes.
- **Suspendido ≠ sin rol**: `update_user_enrol` solo cambia `ue.status`/fechas; la fila de `role_assignments` permanece. Por eso `has_capability` sigue dando `true` a un suspendido, y el bloqueo real lo hace `is_enrolled(...,true)`/`require_login`.

### `get_enrolled_join` (L1570)

```sql
-- no portada, onlyactive=true
JOIN mdl_user_enrolments ej1_ue ON ej1_ue.userid = u.id
JOIN mdl_enrol ej1_e ON (ej1_e.id = ej1_ue.enrolid AND ej1_e.courseid = :ej1_courseid [AND ej1_e.id = :enrolid])
WHERE 1 = 1
  AND ej1_ue.status = 0 AND ej1_e.status = 0                 -- ENROL_USER_ACTIVE / ENROL_INSTANCE_ENABLED
  AND ej1_ue.timestart < :now1 AND (ej1_ue.timeend = 0 OR ej1_ue.timeend > :now2)   -- now = round(time(), -2)
```

- `onlysuspended`: `JOIN ... ue1/e1` (existe alguna matrícula) y `WHERE u.id NOT IN (SELECT DISTINCT ue.userid FROM user_enrolments ue JOIN enrol e ... WHERE <activa>)`: suspendido = **ninguna** matrícula activa (varias matrículas: basta una activa para no estar suspendido).
- En portada (`SITEID`) no hay join: **todos** los usuarios están "matriculados".
- `round(time(), -2)` redondea a 100 s para que el plan/consulta se repita (caché de resultados de la BD).
- **Duplicados**: un usuario con dos métodos de matrícula produce dos filas → siempre `SELECT DISTINCT`/`COUNT(DISTINCT)`.

### `get_enrolled_with_capabilities_join` (L1484) y `get_enrolled_sql` (L1536)

```text
joins = [ enrolled_join ]
si capability  → + get_with_capability_join(ctx, cap, 'u.id')        // el JOIN de roles de la sección 6
si groupids    → + groups_get_members_join(groupids, 'u.id', ctx)    // LEFT JOIN groups_members, soporta USERSWITHOUTGROUP
wheres += "u.deleted = 0"
get_enrolled_sql → SELECT DISTINCT eu1_u.id FROM user eu1_u <joins> WHERE <wheres>
```

SQL final compuesto (matriculados activos con capability `mod/quiz:attempt` en un módulo, grupo 12):

```sql
SELECT DISTINCT eu1_u.id
  FROM mdl_user eu1_u
  JOIN mdl_user_enrolments ej1_ue ON ej1_ue.userid = eu1_u.id
  JOIN mdl_enrol ej1_e ON (ej1_e.id = ej1_ue.enrolid AND ej1_e.courseid = 45)
  JOIN (SELECT DISTINCT userid FROM mdl_role_assignments
         WHERE contextid IN (1,3,45,213) AND roleid IN (5)) ra ON ra.userid = eu1_u.id
  JOIN (SELECT DISTINCT userid FROM mdl_groups_members WHERE groupid = 12) gm ON gm.userid = eu1_u.id
 WHERE 1 = 1
   AND ej1_ue.status = 0 AND ej1_e.status = 0 AND ej1_ue.timestart < 1731000000 AND (ej1_ue.timeend = 0 OR ej1_ue.timeend > 1731000000)
   AND eu1_u.deleted = 0 AND eu1_u.id <> 1 /* guest */ AND eu1_u.deleted = 0
```

`get_enrolled_users` L1664 envuelve en `JOIN ($esql) je ON je.id = u.id` + `ORDER BY` (`users_order_by_sql`); `count_enrolled_users` L1694 usa `COUNT(DISTINCT u.id)` sin subconsulta. Los prefijos `eu{N}_`/`ej{N}_` usan contador estático para poder anidar varias llamadas en la misma consulta.

## 8. "Cursos donde el usuario tiene capability X": `get_user_capability_contexts`

`get_user_capability_course($cap,$userid)` (L4379) → `get_user_capability_contexts` (L4269) → `\core\access\get_user_capability_course_helper::get_sql($userid, $cap)` (`lib/classes/access/get_user_capability_course_helper.php` L418). Algoritmo **totalmente en PHP sobre accessdata** + un SQL final con `LIKE` de paths:

```text
1. accessdata = get_user_accessdata(userid); roleids = todos los roles de ra[*]
2. rdefs = get_role_definitions(roleids)
3. get_capability_info_at_each_context (L51): por cada (rapath, rol) y cada (rdefpath → cap):
      - si rdefpath es ancestro de rapath  → efectivo en rapath
      - si rapath es ancestro de rdefpath  → efectivo en rdefpath (override más profundo)
      - otro caso → ignorar (override en rama donde el rol no está asignado)
      - prohibit: se registra en prohibitpaths y poda todo lo de abajo
4. calculate_permission_tree: evalúa allow/deny por path "de inflexión" y arma árbol
5. remove_negative_subtrees + remove_duplicate_nodes → árbol mínimo alternando allow/deny
6. create_sql (L359): (x.path = ? OR x.path LIKE ?) AND NOT ( hijos... )
```

SQL resultante típico (profesor con ET en 3 cursos y manager de la categoría /1/3, con un curso excluido por PREVENT):

```sql
SELECT c.id FROM mdl_course c JOIN mdl_context x ON c.id = x.instanceid AND x.contextlevel = 50
 WHERE (x.path = '/1/3'  OR x.path LIKE '/1/3/%')
   AND NOT ((x.path = '/1/3/46' OR x.path LIKE '/1/3/46/%'))
    OR (x.path = '/1/7/50' OR x.path LIKE '/1/7/50/%')
```

- **Siteadmin con `doanything=true`**: sin restricción (todos los cursos).
- Si el usuario tiene la cap en el sistema → "(x.path = '/1' OR LIKE '/1/%')" ⇒ **todos los cursos** (por eso el docblock: *"if users have the capability everywhere, it may return an array of all courses"*).
- Se recorre con `get_recordset_sql` y `$limit` aplicado en PHP (no `LIMIT` SQL).

## 9. SQL de "participantes" (`user/classes/table/participants_search.php`)

La tabla de participantes **no usa** `get_enrolled_sql` ni `get_with_capability_join`: compone su propio SQL (L175). Estructura:

```sql
SELECT COALESCE(ul.timeaccess, 0) AS lastaccess, <campos identidad+userpic>, <ctx preload>
  FROM (  SELECT DISTINCT udistinct.id               -- "targetusers": usuarios distintos del curso
            FROM mdl_user udistinct
            JOIN mdl_user_enrolments ue ON ue.userid = udistinct.id
            JOIN mdl_enrol e ON e.id = ue.enrolid AND e.courseid = :courseid1
           WHERE udistinct.deleted = 0 AND udistinct.id <> :siteguest [AND (<additionalwhere: initials, etc>)]
       ) targetusers
  JOIN mdl_user u ON u.id = targetusers.id
  [JOIN (<forcedsql>) fef ON fef.id = u.id]            -- restricciones obligatorias
  [LEFT JOIN (<esql>) ef ON ef.id = u.id]              -- filtros elegidos (método, estado, grupos)
  LEFT JOIN mdl_user_lastaccess ul ON ul.userid = u.id AND ul.courseid = :courseid2
  LEFT JOIN mdl_context ctx ON ctx.instanceid = u.id AND ctx.contextlevel = 30
 WHERE [ef.id IS NOT NULL] AND ( <roles> OR/AND <country> OR/AND <keywords> OR/AND ... )   -- join type ALL/ANY/NONE
 ORDER BY <sort>  LIMIT/OFFSET (via get_counted_recordset_sql → COUNT(*) OVER() AS fullcount)
```

| Aspecto | Comportamiento (verificado) |
|---|---|
| Quién es "participante" | Cualquier usuario con **una fila `user_enrolments`** en una instancia del curso (en cualquier estado). **No** se exige tener rol ni capability. |
| Estado (`get_status_sql` L582) | Si el viewer **no** tiene `moodle/course:enrolreview` **y** `moodle/course:viewsuspendedusers`, el filtro de estado es **forzado** a "activo" (va a `forcedsql`, siempre se aplica). Si los tiene: sin filtro por defecto; filtros `active`/`suspended` con join types ALL/ANY/NONE. Activo = `ue.status=0 AND e.status=0 AND ue.timestart < now AND (ue.timeend=0 OR ue.timeend>now)`; suspendido = su negación (OR de 4 condiciones). `now = round(time(), -2)`. |
| Método de matrícula | `get_enrol_method_sql` L503: join a `enrol` por `e.enrol`/instancia. |
| Grupos (`get_enrolled_sql` L369) | Si `course.groupmode == SEPARATEGROUPS` y el viewer **no** tiene `moodle/site:accessallgroups` → **fuerza** `groups_get_members_join(allowedgroupids)` donde `allowedgroupids = groups_get_all_groups(course, $USER->id)`; si el viewer no está en ningún grupo → `coding_exception`. Los filtros de grupo del usuario se intersectan con los permitidos. Soporta "sin grupo" (`USERSWITHOUTGROUP`) y join type any/all/none. |
| Roles (`get_roles_sql` L813) | Subconsultas `u.id [NOT] IN (SELECT userid FROM role_assignments WHERE roleid IN (...) AND contextid IN (<ctx del curso y ancestros>))`; "sin rol" = id `-1`; join ALL = un `IN` por rol. Considera roles heredados de categoría/sistema (por eso usa `get_parent_context_ids(true)`). |
| Orden/paginación | `get_counted_recordset_sql` con `COUNT(*) OVER()` (una consulta da página + total; reemplaza el `count` aparte deprecado en 4.5). |
| Roles de cada fila | Después, `get_users_roles($ctx, array_keys($rawdata), true)` (accesslib L3029): **1 consulta por página** (IN de ≤ pagesize ids). |
| Estado/acciones (col_status) | Por **cada fila** si `canreviewenrol`: `new course_enrolment_manager(...)->get_user_enrolments($uid)` → **N+1** (ver [[moodle-profundo-pitfalls-escala-permisos]]). |

## 10. `enrol_get_users_courses` / `enrol_get_my_courses` (SQL y caché)

### `enrol_get_my_courses` (L598) — usuario actual

```sql
SELECT c.id, c.category, c.sortorder, c.shortname, c.fullname, c.idnumber, c.startdate, c.visible, c.cacherev, ...,
       ctx.id AS ctxid, ctx.path AS ctxpath, ctx.depth AS ctxdepth, ctx.contextlevel AS ctxlevel, ctx.instanceid AS ctxinstance, ctx.locked AS ctxlocked
       [, ul.timeaccess AS lastaccessed]
  FROM mdl_course c
  JOIN (  SELECT DISTINCT e.courseid
            FROM mdl_enrol e
            JOIN mdl_user_enrolments ue ON ue.enrolid = e.id AND ue.userid = :userid1
           WHERE ue.status = 0 AND e.status = 0 AND ue.timestart <= :now1 AND (ue.timeend = 0 OR ue.timeend > :now2)
       ) en ON en.courseid = c.id
  [LEFT JOIN mdl_user_lastaccess ul ON ul.courseid = c.id AND ul.userid = :userid2]   -- solo si se ordena por ul.*
  LEFT JOIN mdl_context ctx ON ctx.instanceid = c.id AND ctx.contextlevel = 50
 WHERE c.id <> 1 [AND c.id IN (...) $courseids] [AND c.id NOT IN (...) $excludecourses]
 ORDER BY visible DESC, <navsortmycoursessort> ASC     -- enrol_get_courses_sortingsql L882
 LIMIT :limit OFFSET :offset
```

Detalles:
- Whitelist de columnas de ordenación vía `$DB->get_columns('course'|'user_lastaccess'|'user_enrolments')` (anti-inyección).
- **Contextos precargados** en la misma consulta (`context_helper::get_preload_record_columns_sql('ctx')`), y después `preload_from_record` evita 1 SELECT de contexto por curso.
- **Visibilidad post-consulta en PHP**: para cada curso con `visible=0` → `context_course::instance` + `has_capability('moodle/course:viewhiddencourses')`; el `LIMIT` ya se aplicó antes ⇒ una página puede devolver **menos** filas que `limit`.
- Con `$allaccessible=true` añade `UNION` de: cursos con enrolment `guest` sin password, cursos donde el usuario tiene rol guest en `ra` (recorre `accessdata['ra']`), y `get_user_capability_course('moodle/course:view')` pasados como **`c3.id IN (lista)`** (puede ser enorme para managers). Siteadmin: `SELECT DISTINCT c2.id FROM course c2`.
- **No tiene caché**: cada llamada ejecuta la consulta (se llama varias veces por página: navegación, bloques, `search_courses limittoenrolled`, `get_course_records(checkvisibility)`). La única "caché" es `$USER->mycourses` que `load_all_capabilities` borra (L1050) pero en 5.0 solo se `unset` (L1050) y ningún código del núcleo la rellena: es un resto histórico.
- `COURSE_DB_QUERY_LIMIT = 1000` (course/lib.php L76): `course_get_enrolled_courses_for_logged_in_user` (L4057) es un **generator** que pide bloques de ≤ 1000 con `LIMIT/OFFSET` repetidos.

### `enrol_get_users_courses($userid, $onlyactive, $fields, $sort)` (L949) → `enrol_get_all_users_courses` (L1061)

Misma subconsulta `SELECT DISTINCT e.courseid FROM enrol e JOIN user_enrolments ue ON (ue.enrolid=e.id AND ue.userid=:userid) [WHERE <activa>]` + `JOIN course` + preload de contexto, **sin `LIMIT`** (trae todos). Con `$onlyactive` comprueba `viewhiddencourses` por curso oculto en PHP (`has_capability(..., $userid)` = otro usuario ⇒ `get_user_accessdata($userid,true)`). Variante `enrol_get_all_users_courses` sin comprobaciones de capability.

### Índices que usan estas consultas (install.xml)

| Tabla | Índices | Línea |
|---|---|---|
| `enrol` | `courseid` (FK), `roleid` (FK), `enrol` | L253 |
| `user_enrolments` | `enrolid-userid` (UNIQUE), `userid` (FK), `modifierid` | L300 |
| `role_assignments` | `rolecontext(roleid,contextid)`, `usercontextrole(userid,contextid,roleid)`, `component-itemid-userid`, `sortorder` | L1301 |
| `role_capabilities` | `roleid-contextid-capability` (UNIQUE) | L1326 |
| `context` | `contextlevel-instanceid` (UNIQUE), `instanceid`, `path` con `varchar_pattern_ops` (= `text_pattern_ops` en PG para `LIKE 'x%'`) | L1198 |
| `user_lastaccess` | `userid-courseid` (UNIQUE), `userid`, `courseid` | L953 |
| `cache_flags` | `flagtype`, `name` | L2500 |

## 11. Resumen de costos por request (página de curso típica)

| Operación | Veces | Consultas BD |
|---|---|---|
| Carga de `$USER->access` | 0-1 (solo 1ª request tras login/dirty) | 1 |
| `reload_if_dirty` flags | 1 | 2 (`cache_flags`) |
| Definiciones de rol | 1ª vez/proceso (luego MUC/estática) | 0 (MUC caliente) |
| `has_capability` | 100-300 | 0 |
| `is_enrolled(..., true)` | muchas | 0 si `USER->enrol` caliente, 1 si no |
| `require_login` | 1 | `enrol_get_enrolment_end` 1 si no cacheado |

## Lecciones para la nueva plataforma

- **Partir permisos en dos**: *asignaciones por usuario* (pequeñas, con versión) y *definiciones por rol* (grandes, compartidas). Moodle invalida las definiciones por rol (instantáneo, global) y las asignaciones con flags por usuario/contexto; en Redis esto es `perm:ra:{user}:{ver}` y `perm:rdef:{role}`.
- **Replicar `accessdata.time` + flags**: cada sesión/JWT lleva `permVersion`; cada mutación de RA hace `INCR perm:ver:user:{id}` y cada cambio de contexto compartido (instancia de matrícula, mover curso, bloquear) hace `INCR perm:ver:ctx:{path}`. La comprobación por request es un `MGET` de ≤ 7 claves (path ancestros), no 2 SELECT.
- **Aplicar las puertas antes del algoritmo** (guest/riesgo, lock heredado, usuario borrado, loginas, siteadmin) tal cual el orden de `has_capability`: son baratas y evitan consultas.
- **Suspendido ≠ sin rol**: modelar estado de matrícula separado del rol, y que el `PermissionEvaluator` nunca decida "puede entrar al curso" solo con roles; requerir `enrollment_active` (o capability tipo `course:view`).
- **Un único compositor de SQL "usuarios del curso"** (equivalente a `get_enrolled_with_capabilities_join`): estado + capability + grupos como fragmentos combinables y siempre `DISTINCT`.
- **Evitar la IN-list de ids** (`accessallgroups`, `get_user_capability_course`) usando `JOIN`/`EXISTS` con subconsultas en PostgreSQL.
- **`doanything=false`** debería existir como flag explícito en la API de "quién puede X" (listar candidatos sin contar super-admins).
- **Permitir switch-role y login-as desde el día 1**, guardados en la sesión (no en BD) y re-aplicados tras recargar permisos como hace `reload_all_capabilities`.
- No guardar RAs a nivel de módulo por defecto: hacen crecer la sesión; preferir overrides de capability (en definiciones compartidas) a roles locales por actividad.

## Rutas clave en el código

| Tema | Ruta:línea |
|---|---|
| `has_capability` | `lib/accesslib.php:432` (siteadmin 539-565, dirty 567, acceso 569-582) |
| `has_capability_in_accessdata` | `lib/accesslib.php:788` |
| `has_any/all_capabilities`, `require_capability` | `lib/accesslib.php:601`, `626`, `872` |
| `is_siteadmin` | `lib/accesslib.php:702` |
| `get_role_definitions(_uncached)` | `lib/accesslib.php:303`, `337` |
| `accesslib_clear_role_cache` / `reset_role_cache` | `lib/accesslib.php:265`, `248` |
| `get_user_roles_sitewide_accessdata`, `get_user_accessdata`, `load_all_capabilities`, `reload_all_capabilities` | `lib/accesslib.php:915`, `975`, `1033`, `1069` |
| `role_assign`, `role_unassign_all`, `mark_user_dirty` | `lib/accesslib.php:1579`, `1720`, `1824` |
| `assign_capability` | `lib/accesslib.php:1411` |
| `is_guest`, `is_viewing` | `lib/accesslib.php:1906`, `1948` |
| `get_with_capability_join`, `get_users_by_capability`, `get_with_capability_sql` | `lib/accesslib.php:3626`, `3856`, `5180` |
| `get_user_capability_contexts/course` | `lib/accesslib.php:4269`, `4379` |
| `role_switch`, `is_role_switched`, `get_switchable_roles` | `lib/accesslib.php:4412`, `4451`, `3337` |
| Helper árbol de permisos | `lib/classes/access/get_user_capability_course_helper.php:51,359,418` |
| `reload_if_dirty`, `mark_dirty`, `is_locked` | `lib/classes/context.php:1001`, `1053`, `706` |
| `get_cache_flag(s)`, `set_cache_flag` | `lib/moodlelib.php:1308`, `1334`, `1357` |
| Caché `roledefs` / `capabilities` | `lib/db/caches.php:318`, `153` |
| `is_enrolled`, `get_enrolled_join`, `get_enrolled_sql`, `get_enrolled_with_capabilities_join` | `lib/enrollib.php:1385`, `1570`, `1536`, `1484` |
| `enrol_get_my_courses`, `enrol_get_users_courses`, `enrol_get_all_users_courses`, `enrol_get_enrolment_end` | `lib/enrollib.php:598`, `949`, `1061`, `1278` |
| Participantes | `user/classes/table/participants_search.php:93,175,369,582,813`; `user/classes/table/participants.php:406` |
| `require_login` (enrol/guest/switch) | `lib/moodlelib.php` ~2262-2640 |
