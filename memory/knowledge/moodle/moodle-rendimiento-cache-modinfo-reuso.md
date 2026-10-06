---
tipo: conocimiento
estado: vigente
fecha: 2026-10-06
tags: [moodle, moodle5, rendimiento, cache, modinfo, reutilizacion]
---

# Moodle 5.0 — Rendimiento de la página de curso, caché `core/coursemodinfo` y reutilización

Parte de [[moodle-00-mapa]]. Modelo base en [[moodle-curso-modelo-datos-y-formatos]]; backup/copy/import/reset en [[moodle-backup-restore-copia-cursos]]; estructura de caché general en [[moodle-arquitectura-core]].

## 1. El problema que resuelve modinfo

Para pintar una página de curso Moodle necesita, **por usuario**: secciones, actividades, su orden, visibilidad efectiva (capacidades + restricciones de acceso + grupos + completion), nombre/icono/descripción de cada actividad (en tablas `mod_*` distintas) y estados. Hacerlo por consultas serían 1 + N consultas (una por tipo de módulo). La solución es un **grafo precalculado del curso**, cacheado, y una capa que lo especializa por usuario en memoria.

```
get_fast_modinfo($courseorid, $userid = 0)         lib/modinfolib.php:2873
   └ course_modinfo::instance($course, $userid)    ← caché estática por request (instancecache) validada por cacherev
        └ new course_modinfo($course,$userid)
             └ cache::make('core','coursemodinfo')->get_versioned($course->id, $course->cacherev)
                   ├ HIT : objeto { modinfo[cmid], sectioncache[sectionid], campos del curso, cacherev }
                   └ MISS: build_course_cache() → lock → inner_build_course_cache() → set_versioned()
             └ cm_info[] y section_info[] construidos desde el blob; permisos/visibilidad por usuario en memoria
```

### 1.1 Qué se cachea (`course_modinfo::inner_build_course_cache`, `lib/modinfolib.php:831`)
- `modinfo` = `get_array_of_activities($course)`: recorre `course_sections` (`id,section,sequence,visible`), comprueba coherencia entre `sequence` y `course_modules.section` (auto-reparación), lee `course_modules` **sin consultar por cada instancia**, y por cada cm llama al callback opcional `{modname}_get_coursemodule_info($cm)` (devuelve `cached_cm_info`: `name`, `content`, `icon`, `iconurl`, `onclick`, `customdata`...). Si no hay callback y `showdescription`, lee `intro`; si no, lee el nombre con `$DB->get_field`. Para reducir tamaño, **elimina las propiedades vacías/por defecto** (`idnumber`, `groupmode`, `indent`, `completion`...). Es decir, el nombre de cada actividad entra en la caché y por eso renombrar una actividad invalida modinfo.
- `sectioncache` = `build_course_section_cache()` (id, nombre, resumen, secuencia, visible, availability, component/itemid).
- Campos de `course`: `id, shortname, fullname, format, enablecompletion, groupmode, groupmodeforce, cacherev` (+ `$cachedfields`).

### 1.2 Definición de caché (`lib/db/caches.php:263`)
```php
'coursemodinfo' => [ 'mode' => cache_store::MODE_APPLICATION, 'simplekeys' => true,
                     'canuselocalstore' => true, 'requirelockingbeforewrite' => true ]
```
- **Application cache** compartida por todos los usuarios; el backend se configura en Administración (stores en `cache/stores/`: `file` por defecto, `redis`, `apcu`, `session`, `static`; Memcached/Mongo como plugins externos).
- **Versionado en lugar de borrado**: `cache::get_versioned($key, $requiredversion)` / `set_versioned()` (`cache/classes/cache.php:438/840`). La "versión" es `course.cacherev`. Para invalidar, `rebuild_course_cache($courseid)` hace `increment_revision_number('course','cacherev','id = :id')` (UPDATE atómico: `cacherev` pasa a `time()` si es menor, o `cacherev+1` si ya es >= ahora; es decir, un contador monótono basado en timestamp), y no hace falta borrar nada: la próxima lectura ve versión distinta y reconstruye. Esto evita *cache stampede* con **lock por curso** (`acquire_lock($courseid)`; tras obtenerlo se vuelve a comprobar si otro proceso ya lo reconstruyó).
- **Reconstrucción parcial**: `rebuild_course_cache(int $courseid, bool $clearonly, bool $partialrebuild)`; `purge_course_module_cache($courseid,$cmid)`, `purge_course_modules_cache(...)`, `purge_course_section_cache_by_id/by_number`: marcan `cacherev=-1` en el blob y eliminan sólo las entradas afectadas, de modo que `get_array_of_activities($course, $usecache=true)` sólo recalcula esas actividades/secciones. Se usa al editar una actividad (cambia un nombre) para no reconstruir 500 actividades.
- Caché en memoria de la request: `course_modinfo::$instancecache` (máx. `MAX_MODINFO_CACHE_SIZE=10` cursos) y `$mincacherevs`.
- Complementarias: `coursecattree`/`coursecat`/`coursecatrecords` (árbol de categorías, evento `changesincoursecat`), `coursecontacts` (TTL 3600, profesores mostrados en listados), `course_user_dates` (REQUEST; fechas relativas), `coursesectionspreferences` (REQUEST), `courseeditorstate` (SESSION, evento `changesincoursestate`), `completion` (APPLICATION, TTL 3600, estado de completion), `string`, `config`, `questiondata`, `userselections`.

### 1.3 Capa por usuario: `cm_info` / `section_info`
- `cm_info` (lib/modinfolib.php:1387) es un objeto **perezoso con estados**: `STATE_BASIC` (datos de caché) → `STATE_DYNAMIC` (se llama `obtain_dynamic_data()`: `{mod}_cm_info_dynamic` y `update_user_visible()`) → `STATE_VIEW` (`obtain_view_data()`: `{mod}_cm_info_view`, permite al plugin cambiar contenido/icono/disponibilidad por usuario). Propiedades calculadas: `uservisible`, `available`, `availableinfo` (por restricciones JSON `availability`), `visibleoncoursepage`, `is_stealth()`.
- `update_user_visible()` (L2737): `deletioninprogress` → no visible; `!visible` sin `moodle/course:viewhiddenactivities`; `!available` sin `moodle/course:ignoreavailabilityrestrictions`; grupo (`is_user_access_restricted_by_capability`).
- `section_info` análogo (`get_available()`, `uservisible`, `get_sequence_cm_infos()`).
- `get_fast_modinfo($course, $userid)` con `$userid=-1` omite cálculo de visibilidad (consulta administrativa barata).

> [!tip] Patrón arquitectónico
> Datos **comunes y costosos** (estructura + nombres + customdata) cacheados y versionados por curso; datos **por usuario** (visibilidad, disponibilidad, completion) calculados en memoria sobre esa estructura, con peticiones a BD sólo para lo imprescindible (grupos del usuario, completion del usuario, `availability`).

## 2. Cómo se renderiza la página de curso

`course/view.php`:
1. `require_login($course)`; hook `\core_course\hook\before_course_viewed`; `get_fast_modinfo($course)`.
2. `course_get_format($course)` → `format::get_renderer($PAGE)`; configura `$PAGE` (pagetype `course-view-<formato>`, capacidades de edición).
3. `$format->get_output_classname('content')` → `core_courseformat\output\local\content` (`course/format/classes/output/local/content.php`): `export_for_template()` construye `sections` (clase `content\section` → `cmlist` → `cmitem` → `cm`), `numsections`/`addsection`, `sectionselector`/`sectionnavigation` (`COURSE_DISPLAY_MULTIPAGE`), `bulkedittools`, `initialstate`... y se renderiza con **Mustache** (`course/format/templates/local/content*.mustache`; `section`, `cm`, `cmitem`, `availability`, `addsection`...). El mismo código PHP pinta el HTML del servidor (sin JS) **y** produce el *estado inicial* (`output/local/state/{course,section,cm}.php`) para el editor reactivo.
4. `course_view()` registra evento `course_viewed`; completion, bloques (`block_manager`), navegación secundaria.
5. Con editor activado: `include_course_editor($format)` carga el JS reactivo (`core_courseformat/local/courseeditor/*`); las acciones usan el WS `core_courseformat_update_course` y reciben sólo el **diff** de estado (`stateupdates`), evitando recargar la página ([[moodle-curso-modelo-datos-y-formatos]] §6).
6. Course index (drawer): se pinta con `course/format/templates/local/courseindex/*` desde el mismo estado; cada fila hace `uservisible` sobre modinfo.

### Dónde está el coste
| Fuente | Mitigación en Moodle |
|---|---|
| N actividades × `get_coursemodule_info` | cacheado en `coursemodinfo` y parcialmente reconstruido |
| Restricciones de acceso (`availability` JSON) por usuario | evaluadas lazily en `cm_info::get_available()`; cada `availability_*` reutiliza info de grupos/completion ya cargada (`core_availability\info`) |
| Estado de completion por usuario | cache `completion` (APPLICATION, TTL 3600; `completion_info::get_data()` en `lib/completionlib.php` ~L607) y consultas masivas sólo en informes (`get_progress_all`) |
| Contenido de `label`/descripciones | `format_text` con filtros; cache de filtros por contexto (`filter_manager`) |
| Bloques | `block_manager::load_blocks()` hace 1 consulta de `block_instances` por página y contexto |
| Páginas grandes | `coursedisplay=COURSE_DISPLAY_MULTIPAGE` (una sección por página), colapso de secciones (`user_preferences`), `numsections` limitado por `maxsections` |

## 3. Reutilización de cursos (copy, import, reset, plantillas)

| Operación | Entrada | Mecanismo | Datos de usuario | Coste |
|---|---|---|---|---|
| **Copy** | `backup/copy.php` | backup `MODE_COPY` + restore `TARGET_NEW_COURSE` encolados como `asynchronous_copy_task` (adhoc); progreso visible en `backup/copyprogress.php`; opciones (nombre, categoría, fecha inicio, visibilidad, usuarios/roles, grupos) | opcional | alto |
| **Import** | `backup/import.php` | backup `MODE_IMPORT` en memoria + restore al curso destino (`TARGET_CURRENT_ADDING|DELETING`) | no | medio |
| **Restore** de `.mbz` | `backup/restorefile.php` | fusionar o reemplazar | opcional | alto |
| **Reset** | `course/reset.php` | `reset_course_userdata()` limpia datos de usuario y desplaza fechas (`timeshift`) | borra | bajo |
| **Duplicar actividad** | UI del curso | backup de 1 actividad + restore en el mismo curso (`duplicate_module`) | no | bajo |
| **Duplicar sección** | `format::duplicate_section()` | copia sección y duplica cada cm | no | bajo-medio |
| **Compartir** | MoodleNet | exporta `.mbz` | no | — |

Detalle de rebuild al terminar un restore: `restore_rebuild_course_cache` (`backup/moodle2/restore_stepslib.php:782`) llama `rebuild_course_cache($courseid)` (incrementa `cacherev`); también `restore_decode_interlinks` reescribe enlaces internos y se reconstruye el índice de búsqueda (`restore_course_search_index`).

**Plantillas**: no existe "plantilla" como entidad; se usa un curso modelo (oculto, en una categoría de plantillas) copiado con el asistente. `course.originalcourseid` registra el origen de la copia/restauración (útil para trazabilidad). Fechas relativas (`relativedatesmode`) + reset/copy con "shift dates" resuelven la reutilización por periodos.

## 4. Impacto del rebuild y de los eventos de invalidación

Cada operación que cambia estructura (mover/ocultar/añadir/eliminar actividades, renombrar sección, editar `availability`, cambiar formato, restaurar) llama `rebuild_course_cache()` o la variante parcial; `cache_helper::purge_by_event('changesincourse')` invalida cachés dependientes de evento (`coursecat`). El `cacherev` también viaja en el estado JS del editor (`course/format/classes/base.php::session_cache()` invalida la sesión `courseeditorstate` cuando cambia).

> [!warning] Riesgos conocidos
> - Un curso con miles de actividades produce un blob muy grande (se serializa PHP); lectura en cada request (aunque la caché estática y la caché de local store `canuselocalstore` ayudan).
> - Las escrituras concurrentes se serializan con el lock (`requirelockingbeforewrite`), por eso editar un curso muy usado es más lento.
> - Cualquier plugin que necesite datos "frescos" por usuario debe hacerlo en `cm_info_dynamic/view`, no en `get_coursemodule_info`.

## Lecciones para la nueva plataforma

- **Replicar el patrón "estructura versionada + decorado por usuario"**: un `CourseOutline` (secciones, ítems, tipos, títulos, iconos, restricciones, ids de archivos) serializado en JSON/Smile y cacheado en Redis con clave `course:{id}:outline:v{content_revision}`; la visibilidad por usuario (`AvailabilityEvaluator`) se calcula en el backend sobre ese outline y se devuelve un DTO ya filtrado. Con **`content_revision` incrementado de forma atómica** (`UPDATE course SET content_revision = content_revision + 1 RETURNING`) se evita borrar claves.
- **Invalidación parcial**: guardar el outline con claves por sección (`course:{id}:section:{sid}:v{rev}`) o recalcular sólo el ítem cambiado y reemplazarlo; usar bloqueo distribuido (Redisson `RLock` o `SELECT … FOR UPDATE` en `course`) para evitar stampede, equivalente a `acquire_lock`.
- **Persistencia en PostgreSQL**: con el modelo propuesto (ítems con FK y `position`) una consulta con `JOIN` + `jsonb` resuelve el outline en 1-2 queries; no hace falta caché hasta cierto tamaño. Considerar una **vista materializada o tabla de proyección** (`course_outline_projection(course_id, revision, payload jsonb)`) mantenida por eventos (patrón read-model) si el outline es costoso.
- **Frontend (Next.js)**: SSR/RSC del outline con revalidación por etiqueta (`revalidateTag('course-'+id)`); el editor usa estado cliente con acciones optimistas y reconciliación por el diff del backend (ver estados `put/create/delete/remove` de `stateupdates`). Cargar secciones colapsadas con *lazy fetch* y paginación por sección cuando el curso es grande (equivale a `COURSE_DISPLAY_MULTIPAGE`).
- **Evitar** meter en la caché cosas dependientes del usuario o de otros datos que cambian a menudo (nombre de actividad sí, nota/estado no). Medir tamaño del outline (p95) y fijar un límite de ítems por curso/sección.
- **Reutilización**: implementar `CourseCloneService` transaccional y asíncrono (job con progreso `0..1` y notificación al terminar) que copia filas con remapeo de UUID; `reset` como servicio separado que archiva/borra entregas, intentos, posts y desplaza fechas con un `Duration`; y marcar `origin_course_id` para trazabilidad. Para "plantillas": flag `is_template` en `course` + permiso de uso por categoría.
- **Observabilidad**: exponer métricas Micrometer de hit/miss del outline, tiempo de reconstrucción y tamaño (equivalente a `performance_measuring_filter_manager`/`cache/usage.php`).

## Rutas clave en el código

- `lib/modinfolib.php` (`course_modinfo` L59, `instance()` ~L560, `build_course_cache` L803, `inner_build_course_cache` L831, `purge_course_*` L863-L960, `get_array_of_activities` L992, `cm_info` L1387, `update_user_visible` L2737, `get_fast_modinfo` L2873, `rebuild_course_cache` L3079, `section_info` L3258)
- `lib/db/caches.php` (`coursemodinfo` L263, `coursecat*` L186-L210, `coursecontacts`, `courseeditorstate`, `course_user_dates` L451)
- `cache/classes/cache.php` (`get_versioned`, `set_versioned`), `cache/stores/{file,redis,apcu,session,static}`
- `lib/datalib.php` (`increment_revision_number` L1177)
- `course/view.php`, `course/format/classes/output/local/content.php`, `content/{section,cm,cmitem}*.php`, `output/local/state/*`
- `course/format/templates/local/content*.mustache`, `courseindex/*`
- `course/format/classes/base.php` (`session_cache*`, `reset_course_cache`)
- `backup/copy.php`, `backup/import.php`, `backup/util/helper/copy_helper.class.php`, `course/reset.php`
- `backup/moodle2/restore_stepslib.php` (`restore_rebuild_course_cache` L782)
