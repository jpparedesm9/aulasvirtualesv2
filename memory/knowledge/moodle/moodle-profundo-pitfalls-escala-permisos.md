---
tipo: conocimiento
estado: vigente
fecha: 2026-10-06
tags: [moodle, moodle5, profundo, permisos, escala, rendimiento, n+1]
---

# Moodle 5.0 (profundo): pitfalls de escala en permisos, matrícula y listados de cursos

Catálogo de **cuellos de botella derivados del código** (no de mediciones: la máquina estaba ocupada con una prueba de carga y no se ejecutó nada). Cada ítem indica archivo:línea, por qué escala mal y qué evitar en la nueva plataforma. Base teórica en [[moodle-profundo-accessdata-cache-has-capability]]; modelo en [[moodle-contextos-roles-capabilities]]; caché de curso en [[moodle-rendimiento-cache-modinfo-reuso]]. Soluciones en [[moodle-profundo-diseno-equivalente-spring-postgresql]].

> [!tip] Regla general que se repite
> `has_capability()` es barata (µs, en memoria). Lo que escala mal es **(a)** llamarla dentro de un bucle sobre filas devueltas por SQL (el filtro de permisos ocurre *después* de paginar), **(b)** consultar permisos de **otros usuarios** (no hay caché entre requests) y **(c)** pasar listas de ids como `IN (...)`.

## 1. Tabla de pitfalls

| # | Pitfall | Dónde (archivo:línea) | Patrón | Impacto | Mitigación |
|---|---|---|---|---|---|
| 1 | **Visibilidad por curso en PHP tras `LIMIT`** | `lib/enrollib.php:824-838` (`enrol_get_my_courses`), `:954-968` (`enrol_get_users_courses`) | `foreach course: if !visible → has_capability('moodle/course:viewhiddencourses')` | Páginas con menos filas que `limit`; por curso oculto = 1 `context_course::instance` (+ preload) | Resolver visibilidad en SQL: `c.visible=1 OR EXISTS(permiso)`; en la nueva plataforma, `course.visible` + `accessible_course` materializado |
| 2 | **Listado de categoría revisa cada curso** | `course/classes/category.php:1172-1204` (`get_course_records(..., $checkvisibility)`) | `enrol_get_my_courses()` **completo** + por cada curso `can_view_course_info()` (hasta 2 `has_capability` + `context_coursecat::instance`) | O(cursos de la categoría) por render; el resultado se cachea en la sesión (`coursecat`, TTL 600 s) | Paginar en SQL; cachear por (usuario, categoría) con versión |
| 3 | **Búsqueda de cursos recorre TODOS los resultados** | `lib/datalib.php:722-822` (`get_courses_search`) invoca con `$recordsperpage = 9999999` (`category.php:~1650`) | `foreach course: can_view_course_info + has_all_capabilities` solo para contar `$totalcount` | Búsqueda en sitio con 50k cursos = 50k iteraciones PHP por búsqueda (cacheado 10 min en `coursecat`) | Filtrar en SQL con join de permisos y `COUNT(*) OVER()` |
| 4 | **N+1 en la tabla de participantes** | `user/classes/table/participants.php:335-345` (`col_status`) | por **fila**: `new course_enrolment_manager(...)` + `get_user_enrolments($uid)` (1+ consultas) y `has_capability` x2 | 20-100 filas/página × 2-3 consultas | Una consulta `WHERE ue.userid IN (página)` |
| 5 | **Roles de la página**: bien hecho | `lib/accesslib.php:3029` (`get_users_roles`) | 1 consulta con `IN` (≤ pagesize) | OK; el debugging avisa si se llama sin `$userids` y con padres ("large sites run out of memory") | Copiar: nunca cargar roles de todo un curso sin límite |
| 6 | **Permisos de otro usuario sin caché** | `lib/accesslib.php:553-560` + `975-1030` | `has_capability($cap,$ctx,$otherUser)`: `context_user::instance($userid, IGNORE_MISSING)` (SELECT `context` por usuario si no precargado) + `get_user_accessdata` (SELECT RAs) por usuario, solo memoria de la request | Notificaciones/mensajería/enrol a N usuarios = 2N consultas | Cache distribuida `perm:ra:{user}`; precargar en bloque con `WHERE userid IN (...)` |
| 7 | **`IN (<lista de ids de usuarios>)` por capability** | `lib/accesslib.php:3920` (`get_users_by_capability(... $useviewallgroups)`: `u.id IN (ids)` con todos los que tienen `accessallgroups`), `:3984-3987` (`sort_by_roleassignment_authority`: `ra.userid IN (...)`) | Lista generada en PHP con `implode(',')` | Con 10k usuarios → SQL de >60 kB, plan inestable | JOIN/`EXISTS`, `= ANY(:array)` en PG |
| 8 | **`c.id IN (cursos donde tiene la cap)`** | `lib/enrollib.php:760-800`, llamada L790 (`enrol_get_my_courses($allaccessible=true)`) | `get_user_capability_course('moodle/course:view')` → `c3.id IN (...)` | Manager de una categoría con 10k cursos → IN de 10k | Subconsulta con el árbol de paths (ya lo hace `get_user_capability_course_helper::create_sql` con `LIKE`) |
| 9 | **`context.path LIKE '/1/3/%'` por subárbol** | `lib/classes/context.php:791-811` (`get_child_contexts`), `course/classes/category.php:903-945` (`role_assignment_changed`), `:1864` (`get_courses` recursivo), `lib/classes/context/coursecat.php:208` | `LIKE 'prefijo%'` | Con índice `path` (`varchar_pattern_ops`, install.xml L1198) usa rango; **sin** `text_pattern_ops` o con collation no-C el índice **no** se usa en PG | `ltree` + GiST o `text_pattern_ops`; mover contextos = `UPDATE ... path = nuevo || substr(path, n)` sobre todo el subárbol (`context.php:497-509`) |
| 10 | **Mover categoría reescribe N filas** | `lib/classes/context.php:481-515` (`update_moved`) | `UPDATE context SET path = ? || substr(path, len+1) WHERE path LIKE ?` + `mark_dirty()` + `reset_caches()` | Mover una categoría con 5k cursos × 30 módulos = 150k filas y **invalida la sesión de todos los usuarios del subárbol** | Con `ltree`: `UPDATE ... SET path = new_prefix || subpath(path, nlevel(old))`; versionar contexto en lugar de dirty flag global |
| 11 | **`cache_flags` en BD, 2 SELECT por request** | `lib/classes/context.php:1001-1050`, `lib/moodlelib.php:1308-1380` | `get_cache_flags('accesslib/dirtycontexts', changedsince)` y `get_cache_flag('accesslib/dirtyusers', uid, ...)` | 2 consultas/request/usuario (índices solo `flagtype` y `name` separados); alto QPS en pico (login masivo) | Redis `MGET` de versiones; o TTL corto + invalidación por pub/sub |
| 12 | **Sesión engorda con RAs** | `lib/accesslib.php:915-945` | `ra[path][roleid]` se carga **entero** al primer `has_capability` | Profesor en miles de cursos o roles locales por actividad → sesión de 100s KB que se escribe en cada request que la modifique | No asignar roles a nivel de módulo por defecto; caché por usuario fuera de la sesión con carga parcial |
| 13 | **Reload completo en cualquier dirty** | `lib/accesslib.php:1069-1100` (`reload_all_capabilities`) | `accesslib_clear_all_caches(true)` (incluye `context::$cache`) + recarga + re-verifica switch roles con `has_capability` por cada uno | Cada `enrol_user` a ese usuario o cambio de instancia enrol en su curso fuerza recarga en su siguiente request | Aceptable; pero cambios de instancia enrol (`context->mark_dirty` en `enrollib.php:2731/2784`) invalidan **todos** los usuarios del curso a la vez (thundering herd al activar un método) |
| 14 | **Activar/desactivar un plugin enrol = invalidar el sitio** | `lib/classes/plugininfo/enrol.php:80` | `context_system->mark_dirty()` | Todas las sesiones recargan RAs en el siguiente request | Operación rara; planificarla fuera de pico |
| 15 | **`is_enrolled(..., onlyactive=false)` sin caché** | `lib/enrollib.php:1442-1448` | `record_exists_sql` por llamada (con `user` join) | En bucles (p.ej. por cada mensaje/foro) = N consultas | Usar `onlyactive=true` (cachea en `$USER->enrol`) o precargar |
| 16 | **Dashboard: `load_courses_enrolled` trae TODOS los cursos y luego recorta** | `lib/navigationlib.php:3401-3425` | `enrol_get_my_courses('*')` (todas las columnas del curso) → `foreach course_classify_for_timeline()` → `array_slice($courses, 0, $CFG->navcourselimit)` | Alumno con 300 cursos: 300 filas × 40 columnas + 300 `completion_info` (+ `get_plugins_with_function`) en **cada** página con la barra de navegación (flatnav) | Paginar y clasificar en SQL (fechas) ; completion en tabla agregada |
| 17 | **Timeline del dashboard por bloques de 1000 + clasificación en PHP** | `course/lib.php:4057-4085` (`course_get_enrolled_courses_for_logged_in_user`: generator, `COURSE_DB_QUERY_LIMIT=1000` L76), `:4154-4195` (`course_filter_courses_by_timeline_classification`) | por curso: `get_user_preferences('block_myoverview_hidden_course_N')` + `course_classify_for_timeline` → `new completion_info($course)` + `is_course_complete($userid)` | Para encontrar 12 cursos "en progreso" puede recorrer cientos (el offset es **antes** del filtro, ver doc externallib L4025-4045) | Tabla `user_course_state(user_id, course_id, classification, hidden)` actualizada por eventos |
| 18 | **Course contacts: N cursos × (RAs en ctx+categorías)** | `course/classes/category.php:1007-1105` (`preload_course_contacts`) | 1 SELECT con `ra.contextid IN (todos los contextos de los cursos y sus padres)` + `ensure_users_enrolled` en chunks de 20 cursos (L1113-1160) | Listado de 50 cursos = 1 consulta grande + 3 chunks; cacheado en `core/coursecontacts` (TTL 3600, app) | Denormalizar `course_contact` por curso (evento) |
| 19 | **`get_users_by_capability` "todos los usuarios"** | `lib/accesslib.php:3756-3760` | si el rol `user` (`defaultuserroleid`) está en `needed` → no hay JOIN → **escaneo de `user`** | Capabilities dadas al rol implícito "usuario autenticado" generan listas de todo el sitio | No conceder caps de "usuarios del curso" al rol implícito; si es necesario, materializar |
| 20 | **`get_enrolled_sql` devuelve duplicados** | `lib/enrollib.php:1484-1560` | usuario con 2 métodos de matrícula ⇒ 2 filas del JOIN `user_enrolments` | `SELECT DISTINCT`/`COUNT(DISTINCT)` obligatorios → sort/hash sobre toda la lista | `EXISTS (SELECT 1 FROM enrolment ...)` en lugar de JOIN |
| 21 | **Subconsulta `NOT IN` para "suspendidos"** | `lib/enrollib.php:1618-1636` | `u.id NOT IN (SELECT DISTINCT ue.userid ... activa)` | `NOT IN` con NULL-safety y mal plan en PG con muchas filas | `NOT EXISTS` |
| 22 | **Cache de contextos en memoria limitado** | `lib/accesslib.php:164` (`CONTEXT_CACHE_MAX_SIZE = 2500`), `lib/classes/context.php:154-180` (`cache_add`) | al llegar al tope borra el tercio más antiguo (conserva los 100 primeros) | Procesos que tocan > 2.500 contextos (backup, reportes, cron) rehacen SELECT por contexto | `context_helper::preload_course($courseid)` (`context_helper.php:431`) trae **todo el subárbol** del curso en 1 `LIKE` |
| 23 | **`get_not_visible_children_ids`** | `course/classes/category.php:1217-1245` | por cada categoría hija: `can_view_category` → hasta 2 `has_capability` | Árbol grande (3000 categorías) = 6000 checks por usuario (cacheado en sesión `ic{id}`) | Visibilidad de categoría precomputada por rol |
| 24 | **`has_capability` revisa `context_user::instance` para otros** | `lib/accesslib.php:508-519` | `if (!context_user::instance($userid, IGNORE_MISSING)) return false` | 1 SELECT por usuario distinto no cacheado | Verificar existencia en el lote |

## 2. `role_capabilities` y `capabilities`: tamaño y forma de acceso

- Instalación limpia: **1.529 filas** en `role_capabilities` (≈ 592 kB, ver [[moodle-laboratorio-ejecucion-real]]) = ~765 capabilities × ~2 roles con ALLOW/PROHIBIT por defecto. Es **pequeña**: lo que crece son los **overrides** (una fila por rol×capability×contexto).
- Índice único `(roleid, contextid, capability)` (install.xml L1344). Las consultas de `get_role_definitions_uncached` filtran `WHERE rc.roleid IN (...)` → recorre todas las filas de ese rol (idx prefijo `roleid`). La consulta de `get_with_capability_join` filtra `rc.contextid IN (<≤6 ids>) AND rc.capability IN (...)`: **el índice único empieza por `roleid`**, por lo que para esta consulta PG usa la FK `contextid` (índice automático de la clave foránea `KEY contextid` en install.xml L1339 — en Moodle, las FKs crean índice) → rápido.
- **Tamaño de la entrada MUC `roledefs`**: crece linealmente con los overrides del rol. Un sitio con overrides por actividad (p.ej. 20k) pone la entrada de `student` en ~1-2 MB serializados; se deserializa una vez por proceso (static acceleration) — es el principal coste de arranque en procesos PHP cortos. En JVM se carga una vez en memoria compartida.
- `capabilities` (≈ 750-800 filas, `get_all_capabilities` L2696) → MUC con TTL 3600 s; `get_capability_info` es O(1) tras la primera carga.

> [!warning] Ojo con los overrides masivos
> Cada override en un módulo agrega un path al `rdefs` del rol y **cada `has_capability` itera `roles × paths del contexto`** (no sobre todos los overrides: usa `isset($rdefs[$role][$path][$cap])`, O(1) por path). El costo por llamada no crece con los overrides; el costo de **cargar** `roledefs` sí.

## 3. Listas de cursos del usuario y del dashboard: cómo se construyen

```mermaid
flowchart LR
    subgraph Navegación y bloques
      N1["flatnav / nav tree<br/>navigationlib.php:3401"] -->|enrol_get_my_courses '*'| E
      N2["block_myoverview / timeline<br/>course/externallib.php:4048"] -->|generator, bloques de 1000| E
      N3["Búsqueda de mis cursos<br/>search_courses limittoenrolled"] --> E
      N4["listado de categoría<br/>category.php:1172"] -->|enrol_get_my_courses completo| E
    end
    E["enrol_get_my_courses<br/>enrollib.php:598<br/>(sin caché, 1 SELECT)"] --> F[("enrol ⋈ user_enrolments<br/>status/timestart/timeend")]
    E --> G[preload contexto en el mismo SELECT]
    E --> H["hidden: has_capability viewhiddencourses<br/>(PHP, por curso)"]
    N1 --> C1["course_classify_for_timeline<br/>(completion_info por curso)"]
    N2 --> C1
    C1 --> I[(course_completions / config)]
```

Límites y ajustes configurables relacionados (nombre de `$CFG`, valor por defecto, fuente):

| Ajuste | Defecto | Dónde se define / usa | Qué limita |
|---|---|---|---|
| `navcourselimit` | 10 | `admin/settings/appearance.php:188`; `lib/navigationlib.php:1787,1961,2122,3404,3696`; `lib/myprofilelib.php:260` | Cuántos cursos muestra la navegación/flatnav **después** de cargarlos todos (pitfall 16) |
| `navsortmycoursessort` | `sortorder` | `appearance.php:183`; `enrol_get_courses_sortingsql` (enrollib.php:882) | Orden de "mis cursos" |
| `navsortmycourseshiddenlast` | true | `appearance.php:184` | Añade `visible DESC` al ORDER BY |
| `navshowallcourses` | 0 | `appearance.php:176`, `navigationlib.php:1513,1791` | Si carga **todas** las categorías (`LOAD_ALL_CATEGORIES`) en el árbol |
| `navshowcategories` / `navshowmycoursecategories` | 1 / 0 | `appearance.php:174-175` | Mostrar categorías en el árbol |
| `coursesperpage` | 20 | `appearance.php:252` | Listado de cursos por página en categorías |
| `courseswithsummarieslimit` | 10 | `appearance.php:253` | Cursos con resumen antes de colapsar |
| `frontpagecourselimit` | 200 | `admin/settings/frontpage.php:37`; `course/renderer.php:1282,1333` | Cursos mostrados en portada |
| `maxcategorydepth` | 2 | `frontpage.php:35`; `course/renderer.php:1375,1403` | Profundidad de subcategorías expandidas |
| `COURSE_DB_QUERY_LIMIT` | 1000 | constante, `course/lib.php:76` | Tamaño de bloque del generator del timeline |
| `COURSE_MAX_COURSES_PER_DROPDOWN` / `USERS_PER_DROPDOWN` | 1000 | `course/lib.php:51,53` | Selects con muchas opciones se degradan a autocomplete |
| `CONTEXT_CACHE_MAX_SIZE` | 2500 | `lib/accesslib.php:164` | Contextos en memoria por proceso |
| `sessiontimeout` | 8 h | afecta `expiry` de flags (`set_cache_flag`) | Vida de `dirtyusers`/`dirtycontexts` |
| `coursegraceperiodbefore/after` | 0 | `course/lib.php` (`course_classify_start/end_date`) | Margen para clasificar futuro/pasado |
| `contextlocking` / `contextlockappliestoadmin` | 0 / 0 | `admin/settings/development.php:18-24` | Activa bloqueo de escritura por contexto |

> [!info] `core/coursecat` (sesión, TTL 600 s)
> El único cache "por usuario" de listados: `lib/db/caches.php:194`, `MODE_SESSION`, invalidada por eventos `changesincoursecat`/`changesincourse`. Guarda ids de categorías no visibles (`ic{id}`), ids de cursos (`cat-…`) y resultados de búsqueda (`s-…`). **Se almacena en la sesión**, por lo que también engorda la sesión en sitios grandes. `coursecattree` (`caches.php:186`) es la copia global del árbol de categorías.

## 4. Anti-patrones concretos (resumen para code review)

1. `foreach ($rows as $r) { if (!has_capability(...)) continue; }` **después** de `LIMIT` → paginación rota y N checks.
2. `has_capability($cap, $ctx, $otroUsuarioId)` en bucle → 2 consultas por usuario.
3. `implode(',', array_keys($users))` en SQL → listas gigantes.
4. `enrol_get_my_courses('*')` en cabeceras/menús → trae todo y recorta en PHP.
5. `new completion_info($course)` por curso para clasificar → N+1 con consultas a completion.
6. Mover contextos en horas pico → invalidación masiva de sesiones.
7. `is_enrolled($ctx,$u)` con `onlyactive=false` en bucle → sin caché.
8. Roles locales por actividad masivos → sesiones y `rdefs` grandes.

## Lecciones para la nueva plataforma

- **Pushear el filtro de permisos a SQL** (join con `accessible_courses(user)` o predicados `EXISTS`), de modo que `LIMIT/OFFSET` y `COUNT(*) OVER()` sean exactos. Es el mayor cambio respecto a Moodle (pitfalls 1-4, 16-17, 23).
- **Materializar**: `user_course_access(user_id, course_id, role_ids, enrolled_until, visible)` mantenido por eventos de matrícula/rol (como ya hace Moodle con `$USER->enrol['enrolled'][cid] = until`, pero persistido y por usuario). Con ello `mis cursos`, `dashboard`, `badge de cursos` pasan a ser un `SELECT ... WHERE user_id=?` con índice.
- **Cache por clave versionada**, no flags en tabla relacional: coste cero en BD por request (pitfall 11).
- **Precarga por lotes** (`WHERE user_id = ANY(:ids)`) para permisos de varios usuarios (pitfall 6); nunca por usuario.
- **No usar listas `IN`**; en PostgreSQL, `= ANY(:array)` para ≤ 1-2k ids o `JOIN (VALUES ...)`/tabla temporal; para conjuntos grandes, semi-join.
- **Índices**: `context_path` con `ltree`+GiST (o `text_pattern_ops`), `role_assignment(user_id, context_id, role_id)`, `enrolment(user_id, course_id, status, time_start, time_end)`, `role_capability(context_id, capability)` (además del único `role_id,context_id,capability`).
- **Limitar el tamaño de lo que va a la sesión/JWT**: solo `permVersion` y `userId`; el árbol de RAs en Redis.
- **Controlar la cardinalidad de overrides**: métrica/alerta cuando un rol tenga > N overrides; el coste de carga de definiciones es lineal.
- **Dashboard**: servir paginado ordenado por `last_access`/`enddate` en BD; clasificar `inprogress/past/future` con una columna calculada o expresión SQL, no por curso en PHP.

## Rutas clave en el código

| Tema | Ruta:línea |
|---|---|
| Visibilidad post-consulta | `lib/enrollib.php:824-838`, `:954-968`; `course/classes/category.php:1172-1204` |
| Búsqueda de cursos (O(n)) | `lib/datalib.php:722-822`; `course/classes/category.php:1577-1700` |
| Participantes N+1 | `user/classes/table/participants.php:335-345`, `:406-430` |
| Roles por página | `lib/accesslib.php:3029-3085` |
| `get_users_by_capability` IN-lists | `lib/accesslib.php:3856-3935`, `3984-4030` |
| `get_child_contexts` y mover contexto | `lib/classes/context.php:791`, `:481-515` |
| Flags dirty | `lib/classes/context.php:1001-1085`; `lib/moodlelib.php:1308-1380` |
| `preload_course` | `lib/classes/context_helper.php:431` |
| `CONTEXT_CACHE_MAX_SIZE` | `lib/accesslib.php:164`; `lib/classes/context.php:154` |
| Dashboard/timeline | `course/lib.php:3947-4056`, `4057-4085`, `4154-4195`; `course/externallib.php:4048-4150` |
| Navegación | `lib/navigationlib.php:3401-3430` |
| Course contacts | `course/classes/category.php:903-1160` |
| Ajustes de límites | `admin/settings/appearance.php:174-253`, `admin/settings/frontpage.php:35-37`, `admin/settings/development.php:18-24` |
| Cachés | `lib/db/caches.php:153,186,194,203,218,311,318` |
| Esquema e índices | `lib/db/install.xml:253,300,953,1198,1301,1326,2500` |
