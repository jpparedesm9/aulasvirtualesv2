---
tipo: conocimiento
estado: vigente
fecha: 2026-10-06
tags: [moodle, moodle5, profundo, permisos, spring-boot, postgresql, redis, diseno, pruebas]
---

# Diseño equivalente en Spring Boot + PostgreSQL: permisos, matrícula y 15 casos dorados

Traduce el algoritmo real de Moodle 5.0.11 ([[moodle-profundo-accessdata-cache-has-capability]]) y corrige sus puntos débiles ([[moodle-profundo-pitfalls-escala-permisos]]) en un diseño para la nueva plataforma (ver [[moodle-sintesis-nueva-plataforma]] y [[moodle-contextos-roles-capabilities]]). Todas las reglas semánticas de este documento se verificaron releyendo `has_capability_in_accessdata` (`lib/accesslib.php:788`), `get_with_capability_join` (`:3626`) y `get_enrolled_join` (`lib/enrollib.php:1570`).

## 1. Modelo de tablas (PostgreSQL 16, `ltree`)

```mermaid
erDiagram
    SCOPE_NODE ||--o{ ROLE_ASSIGNMENT : "donde"
    SCOPE_NODE ||--o{ ROLE_CAPABILITY : "override o definicion"
    ROLE ||--o{ ROLE_ASSIGNMENT : ""
    ROLE ||--o{ ROLE_CAPABILITY : ""
    CAPABILITY ||--o{ ROLE_CAPABILITY : ""
    APP_USER ||--o{ ROLE_ASSIGNMENT : ""
    APP_USER ||--o{ USER_ENROLMENT : ""
    ENROL_INSTANCE ||--o{ USER_ENROLMENT : ""
    SCOPE_NODE ||--o| ENROL_INSTANCE : "course_node"
    ROLE ||--o{ ROLE_ALLOW_SWITCH : ""
```

```sql
CREATE EXTENSION IF NOT EXISTS ltree;

CREATE TABLE scope_node (                       -- = mdl_context
  id          bigint PRIMARY KEY,
  level       smallint NOT NULL,                -- 10 SYSTEM, 40 CATEGORY, 50 COURSE, 70 MODULE (30 USER, 80 BLOCK si se necesitan)
  ref_id      bigint   NOT NULL,                -- id de curso/categoría/módulo (instanceid)
  path        ltree    NOT NULL,                -- '1.3.45.212' (etiquetas = ids de nodo)
  depth       smallint GENERATED ALWAYS AS (nlevel(path)) STORED,
  locked      boolean  NOT NULL DEFAULT false,  -- bloqueo de escritura propio (el efectivo se hereda)
  version     bigint   NOT NULL DEFAULT 0,
  UNIQUE (level, ref_id)
);
CREATE INDEX scope_node_path_gist ON scope_node USING gist (path);      -- <@ @> subárbol / ancestros
CREATE INDEX scope_node_path_btree ON scope_node (path);                -- ORDER BY, igualdad

CREATE TABLE capability (
  name varchar(255) PRIMARY KEY,                -- 'mod/forum:replypost'
  captype varchar(5) NOT NULL CHECK (captype IN ('read','write')),
  risk_bitmask int NOT NULL DEFAULT 0           -- 1 MANAGETRUST,2 CONFIG,4 XSS,8 PERSONAL,16 SPAM,32 DATALOSS
);

CREATE TABLE role (
  id bigint PRIMARY KEY, shortname varchar(100) UNIQUE NOT NULL,
  archetype varchar(30), sort_order int UNIQUE NOT NULL,
  implicit_kind varchar(20)                     -- NULL | 'AUTHENTICATED' | 'FRONTPAGE' | 'GUEST' | 'ANONYMOUS'
);

CREATE TABLE role_capability (                  -- = mdl_role_capabilities (permission 1 / -1 / -1000; INHERIT = sin fila)
  role_id bigint NOT NULL REFERENCES role, node_id bigint NOT NULL REFERENCES scope_node,
  capability varchar(255) NOT NULL REFERENCES capability,
  permission smallint NOT NULL CHECK (permission IN (1,-1,-1000)),
  PRIMARY KEY (role_id, node_id, capability)
);
CREATE INDEX role_capability_node_cap ON role_capability (node_id, capability);   -- para la consulta inversa

CREATE TABLE role_assignment (                  -- = mdl_role_assignments
  id bigserial PRIMARY KEY, role_id bigint NOT NULL REFERENCES role,
  node_id bigint NOT NULL REFERENCES scope_node, user_id bigint NOT NULL REFERENCES app_user,
  component varchar(100) NOT NULL DEFAULT '', item_id bigint NOT NULL DEFAULT 0,
  UNIQUE (role_id, node_id, user_id, component, item_id)
);
CREATE INDEX ra_user_node_role ON role_assignment (user_id, node_id, role_id);       -- carga accessdata
CREATE INDEX ra_node_role_user ON role_assignment (node_id, role_id, user_id);       -- consulta inversa

CREATE TABLE enrol_instance (id bigserial PRIMARY KEY, course_id bigint NOT NULL, method varchar(20) NOT NULL,
                             status smallint NOT NULL DEFAULT 0 /*0 habilitada*/, default_role_id bigint);
CREATE TABLE user_enrolment (
  id bigserial PRIMARY KEY, instance_id bigint NOT NULL REFERENCES enrol_instance, user_id bigint NOT NULL REFERENCES app_user,
  status smallint NOT NULL DEFAULT 0 /*0 activa, 1 suspendida*/,
  time_start timestamptz, time_end timestamptz,            -- NULL = sin límite (Moodle usa 0)
  UNIQUE (instance_id, user_id)
);
CREATE INDEX ue_user ON user_enrolment (user_id, instance_id);
CREATE INDEX ei_course ON enrol_instance (course_id, status);
```

Equivalencias directas: `context.path '/1/3/45'` → `ltree '1.3.45'`; `path LIKE '/1/3/%'` → `path <@ '1.3'` (con GiST, sin el problema de `varchar_pattern_ops`); `depth` columna generada; `cache_flags` → versiones en Redis. El rol implícito `user` se modela como **rol real `AUTHENTICATED`** (`implicit_kind`) que el evaluador añade a todo usuario no-guest — se evita la magia de `defaultuserroleid` repartida por las consultas (lección de [[moodle-contextos-roles-capabilities]]).

> [!info] Semántica de matrícula conservada
> Estado efectivo = `ue.status=0 AND ei.status=0 AND (time_start IS NULL OR time_start < now()) AND (time_end IS NULL OR time_end > now())` (como `get_enrolled_join`, enrollib.php:1570). Suspender **no** borra `role_assignment` (verificado en `update_user_enrol`, enrollib.php:2214): el acceso lo decide la matrícula activa, no el rol.

## 2. Consultas SQL exactas equivalentes

### 2.1 Roles efectivos por capability en un nodo (parte de "needed/prohibited")

Equivale a los pasos 1-3 de `get_with_capability_join` (accesslib.php:3626-3700): para cada rol, el permiso del nodo más cercano; `PROHIBIT` en cualquier ancestro prohíbe.

```sql
-- :node = id del nodo (módulo, curso...), :cap = capability
WITH target AS (SELECT path FROM scope_node WHERE id = :node),
chain AS (                                      -- el nodo y sus ancestros
  SELECT n.id, n.depth FROM scope_node n, target t WHERE n.path @> t.path
),
role_perm AS (
  SELECT rc.role_id,
         (array_agg(rc.permission ORDER BY c.depth DESC))[1] AS nearest,   -- "el más cercano gana"
         bool_or(rc.permission = -1000)                       AS prohibited -- PROHIBIT absoluto
  FROM role_capability rc JOIN chain c ON c.id = rc.node_id
  WHERE rc.capability = :cap
  GROUP BY rc.role_id
)
SELECT role_id,
       (nearest = 1 AND NOT prohibited) AS needed,
       prohibited
FROM role_perm;
```

### 2.2 "Usuarios matriculados (activos) con capability X en el nodo Y"

Equivalente de `get_enrolled_sql($ctx, $cap, $groups, onlyactive=true)`. Se ejecuta **en 1 consulta** (Moodle hace una fase PHP + SQL). El rol `AUTHENTICATED` si está en `needed` hace que baste con estar matriculado.

```sql
WITH target AS (SELECT path, id FROM scope_node WHERE id = :node),
chain AS (SELECT n.id, n.depth FROM scope_node n, target t WHERE n.path @> t.path),
role_perm AS (
  SELECT rc.role_id,
         (array_agg(rc.permission ORDER BY c.depth DESC))[1] AS nearest,
         bool_or(rc.permission = -1000) AS prohibited
  FROM role_capability rc JOIN chain c ON c.id = rc.node_id
  WHERE rc.capability = :cap GROUP BY rc.role_id
),
needed     AS (SELECT role_id FROM role_perm WHERE nearest = 1 AND NOT prohibited),
prohibited AS (SELECT role_id FROM role_perm WHERE prohibited),
course AS (   -- curso al que pertenece el nodo (el propio nodo si es curso)
  SELECT cn.ref_id AS course_id
  FROM scope_node cn, target t
  WHERE cn.level = 50 AND cn.path @> t.path
)
SELECT DISTINCT u.id
FROM app_user u
JOIN user_enrolment ue ON ue.user_id = u.id
JOIN enrol_instance ei ON ei.id = ue.instance_id AND ei.course_id = (SELECT course_id FROM course)
WHERE u.deleted = false AND u.id <> :guestUserId
  AND ue.status = 0 AND ei.status = 0
  AND (ue.time_start IS NULL OR ue.time_start < now())
  AND (ue.time_end   IS NULL OR ue.time_end   > now())
  -- tiene un rol "needed" en el nodo o ancestros (o el rol implícito AUTHENTICATED está en needed):
  AND ( EXISTS (SELECT 1 FROM role r WHERE r.implicit_kind = 'AUTHENTICATED' AND r.id IN (SELECT role_id FROM needed))
        OR EXISTS (SELECT 1 FROM role_assignment ra
                    WHERE ra.user_id = u.id AND ra.node_id IN (SELECT id FROM chain)
                      AND ra.role_id IN (SELECT role_id FROM needed)) )
  -- y no tiene ningún rol prohibido:
  AND NOT EXISTS (SELECT 1 FROM role_assignment rp
                   WHERE rp.user_id = u.id AND rp.node_id IN (SELECT id FROM chain)
                     AND rp.role_id IN (SELECT role_id FROM prohibited))
  AND NOT EXISTS (SELECT 1 FROM role r WHERE r.implicit_kind = 'AUTHENTICATED' AND r.id IN (SELECT role_id FROM prohibited))
  -- filtro opcional de grupos (groups_get_members_join): 
  AND (:groupId IS NULL OR EXISTS (SELECT 1 FROM group_member gm WHERE gm.user_id = u.id AND gm.group_id = :groupId));
```

- Si `needed` está vacío → devolver vacío **sin ejecutar** (`cannotmatchanyrows` de Moodle, accesslib.php:3727). Hazlo en Java: ejecutar 2.1 primero (1 consulta barata) y construir la segunda solo si hay roles necesarios.
- Un usuario con dos matrículas aparece una vez (`DISTINCT`; mejor `EXISTS` sobre `user_enrolment` si no necesitas columnas de la matrícula).
- Moodle excluye siempre `deleted` y al usuario `guest` (accesslib.php:3751).
- **No incluye siteadmins** salvo que tengan el rol (igual que `get_users_by_capability`; equivale a `doanything=false`).

### 2.3 "Cursos donde el usuario puede hacer Z"

Equivalente de `get_user_capability_course` (accesslib.php:4379), que en Moodle construye en PHP un árbol de paths y un SQL con `LIKE`. En SQL puro por conjuntos:

```sql
WITH my_ra AS (                                   -- asignaciones del usuario + rol implícito AUTHENTICATED en la raíz
  SELECT ra.role_id, n.path AS ra_path
  FROM role_assignment ra JOIN scope_node n ON n.id = ra.node_id WHERE ra.user_id = :user
  UNION ALL
  SELECT r.id, (SELECT path FROM scope_node WHERE level = 10) FROM role r WHERE r.implicit_kind = 'AUTHENTICATED'
),
course_roles AS (                                 -- roles que el usuario ejerce en cada curso (RA en el curso o ancestros)
  SELECT cn.id AS course_node, cn.path AS cpath, cn.ref_id AS course_id, m.role_id
  FROM scope_node cn JOIN my_ra m ON m.ra_path @> cn.path
  WHERE cn.level = 50
),
nearest AS (                                      -- permiso más cercano por (curso, rol)
  SELECT DISTINCT ON (cr.course_node, cr.role_id)
         cr.course_node, cr.course_id, cr.role_id, rc.permission
  FROM course_roles cr
  JOIN role_capability rc ON rc.role_id = cr.role_id AND rc.capability = :cap
  JOIN scope_node rn      ON rn.id = rc.node_id AND rn.path @> cr.cpath      -- definición/override en el curso o ancestros
  ORDER BY cr.course_node, cr.role_id, rn.depth DESC
),
prohibited AS (                                   -- PROHIBIT en cualquier ancestro de algún rol que el usuario tiene
  SELECT DISTINCT cr.course_node
  FROM course_roles cr
  JOIN role_capability rc ON rc.role_id = cr.role_id AND rc.capability = :cap AND rc.permission = -1000
  JOIN scope_node rn      ON rn.id = rc.node_id AND rn.path @> cr.cpath
)
SELECT DISTINCT n.course_id
FROM nearest n
WHERE n.permission = 1
  AND NOT EXISTS (SELECT 1 FROM prohibited p WHERE p.course_node = n.course_node)
  AND NOT is_locked(n.course_node, :cap);       -- opcional: función SQL que sube por ancestros si cap es write
```

- Si el usuario es siteadmin (y `doanything`): `SELECT ref_id FROM scope_node WHERE level=50` (como Moodle, que omite la restricción).
- Para el **dashboard** no se usa esta consulta sino la tabla materializada `user_course_access` (ver 3.4) — esta es para pantallas de gestión ("cursos que puedo editar").
- Para "mis cursos" (matriculado activo + visible):

```sql
SELECT c.* FROM course c
WHERE c.id IN (SELECT ei.course_id FROM user_enrolment ue JOIN enrol_instance ei ON ei.id = ue.instance_id
               WHERE ue.user_id = :user AND ue.status = 0 AND ei.status = 0
                 AND (ue.time_start IS NULL OR ue.time_start <= now()) AND (ue.time_end IS NULL OR ue.time_end > now()))
  AND (c.visible OR :canViewHidden(c.id))                       -- se resuelve con 2.3 para 'course:viewhiddencourses'
ORDER BY c.visible DESC, c.sort_order
LIMIT :n OFFSET :o;                                              -- límite exacto, a diferencia de enrol_get_my_courses
```

### 2.4 Participantes (listado paginado con filtros)

```sql
SELECT u.id, u.first_name, u.last_name, u.email, COALESCE(la.time_access,0) AS last_access,
       COUNT(*) OVER () AS full_count                                -- = fullcount de get_counted_recordset_sql
FROM app_user u
LEFT JOIN user_lastaccess la ON la.user_id = u.id AND la.course_id = :course
WHERE u.deleted = false AND u.id <> :guest
  AND EXISTS (SELECT 1 FROM user_enrolment ue JOIN enrol_instance ei ON ei.id = ue.instance_id
               WHERE ue.user_id = u.id AND ei.course_id = :course
                 -- si el que mira NO tiene course:enrolreview+viewsuspendedusers => forzar activos:
                 AND (:canSeeSuspended OR (ue.status = 0 AND ei.status = 0 AND (ue.time_start IS NULL OR ue.time_start < now())
                                           AND (ue.time_end IS NULL OR ue.time_end > now()))))
  -- grupos: si groupmode=SEPARATE y no tiene accessallgroups, forzar sus grupos
  AND (:allGroups OR EXISTS (SELECT 1 FROM group_member gm WHERE gm.user_id = u.id AND gm.group_id = ANY(:allowedGroupIds)))
  -- filtro de roles elegido (any): roles asignados en curso o ancestros
  AND (:roleIds IS NULL OR EXISTS (SELECT 1 FROM role_assignment ra JOIN scope_node n ON n.id = ra.node_id
                                    WHERE ra.user_id = u.id AND n.path @> :coursePath AND ra.role_id = ANY(:roleIds)))
ORDER BY u.last_name, u.first_name, u.id
LIMIT :size OFFSET :off;
-- roles + matrículas de la página: UNA consulta cada una con user_id = ANY(:pageIds)  (evita el N+1 de col_status)
```

## 3. Estrategia de caché (Redis + L1 en JVM)

### 3.1 Qué se cachea y con qué clave

| Clave Redis | Contenido | TTL | Equivale en Moodle | Se invalida con |
|---|---|---|---|---|
| `perm:ver:u:{userId}` | entero (versión de asignaciones del usuario) | sin TTL | flag `accesslib/dirtyusers` | `INCR` en rol asignado/quitado, matrícula creada/borrada/suspendida |
| `perm:ra:{userId}:{ver}` | mapa `nodeId → [roleIds]` (compacto, msgpack) | 12 h | `$USER->access['ra']` | cambia la versión → clave nueva (la vieja expira sola) |
| `perm:rdef:{roleId}:{rver}` y `perm:rver:{roleId}` | `capability → {nodeId → permiso}` del rol | sin TTL (versión) | MUC `roledefs` | `INCR perm:rver:{roleId}` en `assign_capability`/override/borrado |
| `perm:node:{nodeId}` | `path`, `depth`, `ancestorIds[]`, `lockedEffective`, `courseId` | hasta mover | `context::$cache` | mover/bloquear: `DEL` del subárbol + `INCR perm:epoch` |
| `perm:cap` | tabla `capability` completa (hash) | 1 h | MUC `capabilities` | despliegue/migración |
| `enr:{userId}:{courseId}` | `until` (epoch, `0`=sin límite) o `NONE` | min(until, 10 min) | `$USER->enrol['enrolled'][cid]` | `DEL` en cualquier cambio de matrícula de ese par o de la instancia (`INCR course:ver:{id}` incluido en la clave) |
| `perm:ver:course:{courseId}` | versión por curso | sin TTL | `dirtycontexts[/…/45]` | cambio de instancia enrol, mover curso, lock → todos los usuarios del curso ven clave nueva |

L1 (Caffeine por pod): `perm:rdef` (no cambia a menudo), `perm:node`, `perm:cap`; TTL 60 s + invalidación por pub/sub Redis (`perm.invalidate` con roleId/nodeId).

### 3.2 Invalidación por versión de contexto (cambio vs Moodle)

Moodle: cada `has_capability` hace 2 SELECT en `cache_flags`. Nueva plataforma: **una** lectura Redis por request:

```text
por request (memo en ThreadLocal / RequestScope):
   MGET perm:ver:u:{uid}  perm:epoch  [perm:ver:course:{cid} si la petición tiene curso]
   si accessdata en L1/Redis tiene ver == perm:ver:u → válido; si no → recargar (1 SELECT de role_assignment)
```

| Evento de dominio | Acción |
|---|---|
| `RoleAssigned/Unassigned(user, node)` | `INCR perm:ver:u:{user}` |
| `UserEnrolled/Updated/Unenrolled(user, course)` | `INCR perm:ver:u:{user}`; `DEL enr:{user}:{course}`; regenerar `user_course_access` (3.4) |
| `EnrolInstanceStatusChanged(course)` | `INCR perm:ver:course:{course}`; invalidar `enr:*:{course}` por versión |
| `CapabilityAssigned(role, node, cap)` | `INCR perm:rver:{role}` + publicar `perm.invalidate` (todos los usuarios con ese rol quedan correctos al instante, igual que `accesslib_clear_role_cache`) |
| `NodeMoved/Locked(node)` | `DEL perm:node:*` del subárbol, `INCR perm:epoch` (equivale al `mark_dirty` global de `update_moved`) |
| `RoleSwitched/LoginAs` | solo sesión HTTP; **no** toca Redis (como `$USER->access['rsw']`) |

> [!tip] Ventajas frente a Moodle
> - Una clave de versión evita la tabla `cache_flags` (2 SELECT por request).
> - Los cambios de rol tienen **efecto inmediato** sin esperar sesión (Moodle ya lo logra para definiciones, pero para asignaciones el usuario espera a su siguiente request).
> - Control del tamaño: `perm:ra` solo contiene IDs; no viaja en el JWT (el JWT lleva `uid`, `sid`, `permVer` para detección temprana).

### 3.3 Costes esperados

| Operación | Redis | BD |
|---|---|---|
| `has()` en caliente | 1 MGET/request (memo) | 0 |
| Primera `has()` tras cambio de RA | 1 GET + 1 SET | 1 SELECT `role_assignment WHERE user_id=?` (índice `ra_user_node_role`) |
| Carga de `rdef` (frío) | — | 1 SELECT por rol (`WHERE role_id IN (...)`) |
| Consulta inversa 2.2 | — | 2.1 (2 índices) + 2.2 (`ra_node_role_user`) |

### 3.4 Tabla materializada para dashboard (no existe en Moodle)

```sql
CREATE TABLE user_course_access (
  user_id bigint NOT NULL, course_id bigint NOT NULL,
  role_ids bigint[] NOT NULL, enrolled_until timestamptz,      -- NULL = sin límite
  active boolean NOT NULL, hidden_by_user boolean NOT NULL DEFAULT false,
  last_access timestamptz, classification smallint,            -- 0 futuro / 1 en progreso / 2 pasado (recalculada por job)
  PRIMARY KEY (user_id, course_id)
);
CREATE INDEX uca_user_active ON user_course_access (user_id, active, classification, last_access DESC);
```
Mantenida por los mismos eventos; reemplaza `enrol_get_my_courses` + `course_classify_for_timeline` + preferencias `block_myoverview_hidden_course_N` (pitfalls 16-17).

## 4. `PermissionEvaluator` (Spring Security)

```java
public interface PermissionService {
  boolean has(Principal u, long nodeId, String capability);                       // has_capability
  boolean hasAny(Principal u, long nodeId, String... caps);                       // has_any_capability
  boolean isEnrolled(Principal u, long courseId, boolean onlyActive);             // is_enrolled
  boolean isViewing(Principal u, long courseId);                                  // is_viewing: course:view sin matrícula
  AccessSpec accessibleCourses(Principal u, String capability);                   // 2.3 como especificación SQL reutilizable
}

@Component("perm")                         // @PreAuthorize("@perm.has(authentication, #courseNodeId, 'moodle/course:update')")
class MoodlePermissionEvaluator implements PermissionService, org.springframework.security.access.PermissionEvaluator {

  boolean has(Principal u, long nodeId, String cap) {
    CapabilityInfo ci = caps.get(cap);                                // L1: perm:cap
    if (ci == null) return false;                                     // capability desconocida => false (+ log)
    if (u.anonymous() && props.forceLogin()) return false;
    if ((u.guest() || u.anonymous()) && (ci.write() || (ci.risk() & (XSS | CONFIG | DATALOSS)) != 0)) return false;
    Node n = nodes.get(nodeId);                                       // path, ancestorIds bottom-up, lockedEffective
    if (props.contextLocking() && ci.write() && n.lockedEffective()
        && !"moodle/site:managecontextlocks".equals(cap)
        && (!u.siteAdmin() || props.lockAppliesToAdmin())) return false;
    if (u.loginAsNode() != null && !nodes.isAncestorOrSelf(u.loginAsNode(), n)) return false;   // loginascontext
    if (u.siteAdmin()) {                                              // doanything = true
      if (!u.isCurrentRequestUser() || !u.switchedWithin(n.ancestorIds())) return true;
      // admin con switch en esta rama: reglas normales
    }
    AccessData ad = access.load(u);                                   // versión-chequeada (3.2)
    return evaluate(cap, n.ancestorIds(), ad);                        // = has_capability_in_accessdata
  }

  private boolean evaluate(String cap, List<Long> chain /* nodo→raíz */, AccessData ad) {
    Set<Long> roles = new LinkedHashSet<>();
    Long sw = ad.switchedRoleFor(chain);                              // el switch más cercano
    if (sw != null) { roles.add(sw); roles.add(authenticatedRoleId); }
    else for (long nodeId : chain) roles.addAll(ad.rolesAt(nodeId));  // incluye AUTHENTICATED en la raíz (si no es guest)
    boolean allowed = false;
    for (long role : roles) {
      Map<Long, Short> perCap = rdefs.get(role).forCapability(cap);   // nodeId -> permiso (L1/Redis)
      Short nearest = null;
      for (long nodeId : chain) {                                     // de más cercano a más lejano
        Short p = perCap.get(nodeId);
        if (p == null) continue;
        if (p == PROHIBIT) return false;                              // PROHIBIT absoluto, cualquier rol/contexto
        if (nearest == null) nearest = p;                             // el más cercano gana (por rol)
      }
      allowed |= (nearest != null && nearest == ALLOW);
    }
    return allowed;                                                   // unión de roles; sin ALLOW => false
  }

  // Integración con @PreAuthorize("hasPermission(#courseId, 'course', 'moodle/course:update')")
  @Override public boolean hasPermission(Authentication a, Serializable targetId, String targetType, Object permission) {
    long nodeId = nodes.idFor(targetType, (Long) targetId);           // course/module/category -> scope_node.id
    return has(principal(a), nodeId, (String) permission);
  }
}
```

Reglas de implementación:
- `chain` se obtiene **del texto `ltree`** cacheado (`1.3.45.212` → `[212,45,3,1]`), no con SQL (igual que `rtrim` en Moodle).
- `rdefs.get(role)` es **un solo objeto en L1** (≈ decenas de miles de entradas como máximo); la búsqueda es `HashMap` por capability y luego por nodo.
- `require_login` → un filtro `CourseAccessFilter` que además de `has(...,'course:view')` exige `isEnrolled(activo)`, o `isViewing`, o acceso guest/self-enrol (copia el orden de `require_login`, moodlelib.php ~2500-2640) y trata `rsw` ("ver como estudiante") saltando visibilidad.
- Para listados: `AccessSpec` genera el CTE 2.3 y se compone con `JdbcTemplate`/jOOQ; nunca filtrar en memoria después del `LIMIT`.

## 5. 15 casos de prueba dorados

**Fixture común** (derivado de `lib/db/access.php` y `mod/*/db/access.php` de Moodle 5.0.11; `defaultuserroleid` = rol `user`):

| Nodo | id | path |
|---|---|---|
| Sistema | 1 | `1` |
| Categoría A | 3 | `1.3` |
| Categoría B | 7 | `1.7` |
| Curso 45 (cat A) | 45 | `1.3.45` |
| Curso 46 (cat A) | 46 | `1.3.46` |
| Curso 50 (cat B) | 50 | `1.7.50` |
| Foro en curso 45 | 212 | `1.3.45.212` |
| Quiz en curso 45 | 213 | `1.3.45.213` |
| Foro en curso 46 | 214 | `1.3.46.214` |

Definiciones en nodo 1 (verificadas): `student`: `mod/forum:replypost` ALLOW, `mod/forum:viewdiscussion` ALLOW, `mod/quiz:attempt` ALLOW. `editingteacher`: `moodle/course:update` ALLOW, `replypost` ALLOW, `viewdiscussion` ALLOW, `moodle/role:switchroles` ALLOW. `manager`: `moodle/course:update` ALLOW, `moodle/course:view` ALLOW, `replypost` ALLOW, `viewdiscussion` ALLOW. `user`: `moodle/user:editownprofile` ALLOW. `guest`: `moodle/user:editownprofile` PROHIBIT, `viewdiscussion` ALLOW. Tipos: `replypost` write (RISK_SPAM), `course:update` write (RISK_XSS), `editownprofile` write, `viewdiscussion` read, `quiz:attempt` write.

> [!success] Validación empírica (2026-10-06)
> Los 15 casos G01–G15 se ejecutaron en una instancia Moodle 5.0.11 real y coinciden con lo esperado (ninguna corrección). Detalle y 7 casos extra en [[moodle-validacion-permisos-restricciones-finalizacion]]. Nota: `get_user_capability_course` devuelve un array indexado 0..n de objetos (G09).

Usuarios: **u10** = student en 45; **u11** = editingteacher en 45; **u12** = manager en categoría 3; **u13** = sin asignaciones; **u1** = siteadmin; **ug** = usuario guest; **u0** = anónimo.

| # | Escenario (Moodle) | Preparación | Verificación | Resultado esperado | Traza del algoritmo (`has_capability_in_accessdata`) |
|---|---|---|---|---|---|
| G01 | Allow básico heredado | — | `has(u10, 212, replypost)` | **true** ✅ verificado en instancia | roles={student(en /1/3/45), user(/1)}; student: `/1` ALLOW |
| G02 | Sin rol en otro curso | — | `has(u10, 214, replypost)` | **false** ✅ verificado en instancia | `/1/3/45` no es ancestro de `/1/3/46/214`; roles={user}; `user` no tiene la cap |
| G03 | Override PREVENT en el módulo | `override(student, 212, replypost, PREVENT)` | `has(u10, 212, replypost)` | **false** ✅ verificado en instancia | student: primer permiso visto (`/1/3/45/212`) = -1 queda fijado; el ALLOW de `/1` se ignora (`is_null($roles[$roleid])`) |
| G04 | El override no se filtra a hermanos | idem G03 | `has(u10, 213, replypost)` | **true** ✅ verificado en instancia | cadena de 213 no incluye 212; student ALLOW en `/1` |
| G05 | Override ALLOW en curso se hereda al módulo, no a otro curso | `override(student, 45, moodle/course:update, ALLOW)` | `has(u10,45,…)`, `has(u10,212,…)`, `has(u10,46,…)` | **true, true, false** ✅ verificado en instancia | student ve ALLOW en `/1/3/45` para 45 y 212; para 46 no hay fila (el rol student ni siquiera se ejerce en 46) |
| G06 | PROHIBIT en categoría gana a ALLOW local; solo afecta a quien tiene ese rol | `override(student, 3, replypost, PROHIBIT)` + `override(student, 212, replypost, ALLOW)` | `has(u10,212,replypost)`; `has(u12,212,replypost)` | **false**; **true** ✅ verificado en instancia | u10: recorre `/…/212` ALLOW (fija student=1) y luego `/1/3` PROHIBIT → `return false`. u12 (manager+user) no tiene el rol student; manager ALLOW en `/1` |
| G07 | Unión de roles: PREVENT de un rol no anula ALLOW de otro | u11 además `student` en 45; `override(editingteacher, 212, replypost, PREVENT)` | `has(u11,212,replypost)` | **true** ✅ verificado en instancia | ET: -1 en 212 (fijado); student: ALLOW en `/1` → `allowed=true` |
| G08 | PROHIBIT de un rol anula ALLOW de otro | u11 ET+student en 45; `override(student, 45, replypost, PROHIBIT)` | `has(u11,212,replypost)` | **false** ✅ verificado en instancia | ET ALLOW (`allowed=true`), student: `/1/3/45` PROHIBIT → `return false` en cualquier orden de roles |
| G09 | Rol en categoría | — | `has(u12,46,course:update)`; `has(u12,50,course:update)`; `accessibleCourses(u12,course:update)` | **true; false;** `{45,46}` (+ otros de la cat. A, nunca 50) ✅ verificado en instancia | RA manager en `/1/3` es ancestro de `/1/3/46` y no de `/1/7/50`; roles en 50 = {user} |
| G10 | Switch role | u11 ET en 45. (a) sin switch: `has(u11,213,quiz:attempt)`. (b) `switch(u11, 45, student)`: `has(u11,213,quiz:attempt)`, `has(u11,45,course:update)`, `has(u11,46,course:update)` | (a) **false**; (b) **true, false, false** ✅ verificado en instancia | (b): `rsw[/1/3/45]=student` en la cadena de 213 y 45 ⇒ roles={student,user} (se descartan ET); en 46 no hay rsw ni RA ET ⇒ roles={user} |
| G11 | Siteadmin y `doanything` | u1 en `$CFG->siteadmins`, sin RAs | `has(u1,46,course:update)`; `has(u1,46,course:update, doanything=false)`; tras `switch(u1,45,student)`: `has(u1,45,course:update)`, `has(u1,46,course:update)`; `has(u10 consultando a u1 como otro usuario)` | **true; false;** luego **false, true**; y siempre **true** si el consultante no es el propio usuario ✅ verificado en instancia | `is_siteadmin` corta con true (accesslib.php:539-565); admin con `rsw` en la rama sigue reglas normales (student no tiene `course:update`); en 46 no hay switch ⇒ true; `$userid != $USER->id` ⇒ true |
| G12 | Guest | ug | `has(ug,212,replypost)`; `has(ug,1,editownprofile)`; `has(ug,212,viewdiscussion)` | **false; false; true** ✅ verificado en instancia | write ⇒ false antes de roles (accesslib.php:480-485); `viewdiscussion` es read sin riesgo: roles={guest} (get_role_access, **sin** rol `user`): ALLOW en `/1` |
| G13 | Rol implícito "usuario autenticado" y anónimo | u13 sin RAs; u0 | `has(u13,212,editownprofile)`; `has(u13,212,replypost)`; `has(u0,1,editownprofile)` | **true; false; false** ✅ verificado en instancia | `ra['/1'][defaultuserroleid]` está en la cadena de cualquier nodo ⇒ `user` ALLOW; `replypost` no está en `user`; u0 es anónimo y la cap es write ⇒ false |
| G14 | Bloqueo de contexto (`contextlocking=1`, nodo 45 `locked`) | `lock(45)` | `has(u10,212,replypost)`; `has(u10,212,viewdiscussion)`; `has(u12,212,replypost)`; `has(u1,212,replypost)` con y sin `lockAppliesToAdmin`; `has(u12,45,moodle/site:managecontextlocks)` (si el rol la tuviera) | **false; true; false; true / false; exento del bloqueo** ✅ verificado en instancia | `is_locked()` sube por padres (context.php:706) ⇒ 212 bloqueado; write ⇒ false salvo siteadmin sin `contextlockappliestoadmin`; read pasa; `managecontextlocks` exento (accesslib.php:487-500) |
| G15 | Matrícula suspendida conserva el rol pero no el acceso | `suspend(u10 en 45)` (ue.status=1; RA intacto) | `has(u10,212,replypost)`; `isEnrolled(u10,45,onlyActive=true)`; `isEnrolled(u10,45,false)`; `enrolledWithCapability(45, replypost, onlyActive=true)` contiene u10 | **true; false; true; no** ✅ verificado en instancia | `update_user_enrol` no toca `role_assignments`; `is_enrolled` con `onlyactive` usa `enrol_get_enrolment_end` ⇒ `false` si no hay matrícula activa; `get_enrolled_join` filtra por `ue.status=0`. **Consecuencia**: el acceso al curso lo decide `isEnrolled(...)` además de la capability |

Esqueleto JUnit5 (resultados del cuadro anterior; se recomienda también ejecutarlos contra la consulta 2.2 para validar equivalencia SQL-vs-evaluator):

```java
@ParameterizedTest(name = "{0}")
@MethodSource("goldenCases")
void evaluatesLikeMoodle(String id, Fixture f, Action setup, Check... checks) {
  setup.apply(f);                                  // overrides, switch, lock, suspend
  for (Check c : checks) assertThat(permission.has(c.user(), c.node(), c.cap(), c.doAnything())).as(id + " " + c).isEqualTo(c.expected());
}
// Propiedad: para todo (user,node,cap), has(...) == (user ∈ usersWithCapability(node,cap) SQL 2.2 sin filtro de matrícula) ± siteadmin
```

> [!warning] Casos que NO deben "arreglarse" al migrar
> G08 (un PROHIBIT en un rol secundario anula a un profesor), G06 (PROHIBIT en categoría vence a un ALLOW de módulo), G15 (suspendido conserva `has` = true) y G10 (switch descarta los roles reales) son comportamientos **intencionales** de Moodle; los usuarios avanzados de Moodle los usan para restringir/auditar.

## Lecciones para la nueva plataforma

- **Una única función `has()`** con el orden exacto de cortocircuitos de Moodle (guest/riesgo → lock → loginas → siteadmin → algoritmo). Probar contra los 15 casos antes de integrar con controladores.
- **`ltree` + GiST** sustituye `path LIKE` y el reescrito masivo de paths al mover (`UPDATE ... SET path = nuevo || subpath(path, nlevel(viejo))`); la **versión por nodo/epoch** sustituye `cache_flags`.
- **Dos consultas pequeñas mejor que una gigante**: 2.1 resuelve "roles needed/prohibited" (se cachea por `(nodo, capability)` con la versión del rol) y 2.2/2.3 aplican el resultado como semi-join; refleja la separación PHP/SQL de `get_with_capability_join` pero sin `IN (lista)`.
- **Separar autorización de acceso al curso**: `has()` responde "¿tiene esta capability aquí?" y `isEnrolled(active)` responde "¿puede entrar?" (G15). El filtro de curso exige ambas.
- **Rol `AUTHENTICATED` explícito** (con `implicit_kind`) y excluido del JOIN cuando no es necesario; evita el caso "todos los usuarios" (pitfall 19) mediante un guardia que advierta al administrador al otorgar capabilities de tipo "participantes" a ese rol.
- **Materializar `user_course_access`** para dashboard y navegación; no clasificar por curso en tiempo de petición.
- **Contratos de eventos**: `RoleAssigned`, `UserEnrolmentChanged`, `CapabilityAssigned`, `NodeMoved/Locked`, `EnrolInstanceChanged` → única fuente de invalidación (ver [[moodle-eventos-hooks-tareas-cache]]).
- **Seguridad de la UI de roles**: replicar `role_allow_assign/override/switch/view` y `role_context_levels` (ver [[moodle-contextos-roles-capabilities]] §5); `get_switchable_roles` (accesslib.php:3337) exige `moodle/role:switchroles` más la matriz `role_allow_switch` salvo siteadmin.

## Rutas clave en el código

| Tema | Ruta:línea |
|---|---|
| Algoritmo núcleo | `lib/accesslib.php:788` (`has_capability_in_accessdata`), `:432` (`has_capability`) |
| Consulta inversa | `lib/accesslib.php:3626` (`get_with_capability_join`), `:3856` (`get_users_by_capability`), `:5180` (`get_with_capability_sql`) |
| Cursos con capability | `lib/accesslib.php:4269-4379`; `lib/classes/access/get_user_capability_course_helper.php:51,359,418` |
| Roles necesarios/prohibidos en un contexto | `lib/accesslib.php:4843` (`get_roles_with_cap_in_context`) |
| Switch/loginas | `lib/accesslib.php:4412`; `course/switchrole.php:36-63`; `lib/classes/session/manager.php:~1143`; `lib/moodlelib.php:2372` |
| Matrícula: SQL | `lib/enrollib.php:1385` (`is_enrolled`), `:1484`, `:1536`, `:1570`, `:1664`, `:1694` |
| Estados de matrícula | `lib/enrollib.php:2112` (`enrol_user`), `:2214` (`update_user_enrol`), `:2294` (`unenrol_user`), `:1278` (`enrol_get_enrolment_end`) |
| Participantes | `user/classes/table/participants_search.php:175-500, 582, 813` |
| `require_login` | `lib/moodlelib.php:2262-2660` |
| Definiciones de capabilities usadas en los casos | `lib/db/access.php:845,857,929,1363,393,712`; `mod/forum/db/access.php:41,80`; `mod/quiz/db/access.php:57` |
| Esquema | `lib/db/install.xml:1198` (`context`), `:1301` (`role_assignments`), `:1326` (`role_capabilities`), `:253` (`enrol`), `:300` (`user_enrolments`) |
