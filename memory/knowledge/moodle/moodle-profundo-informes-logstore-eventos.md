---
tipo: conocimiento
estado: vigente
fecha: 2026-10-06
tags: [moodle, moodle5, profundo, informes, logstore, eventos, reportes, auditoria]
---

# Moodle 5.0.11 — Informes (`report_*`), almacén de logs (`logstore_*`) y API de eventos (análisis profundo)

Profundiza [[moodle-busqueda-analitica-reportes]], [[moodle-calificacion-avanzada-reportes]] y [[moodle-eventos-hooks-tareas-cache]]. Se centra en **de dónde sale cada dato**, **cuánto cuesta** y **qué conservar como proyección de eventos** en la nueva plataforma ([[moodle-sintesis-nueva-plataforma]]). Rutas relativas a la raíz de Moodle 5.0.11.

> [!info] Cifras verificadas
> `report/` contiene **20 informes**; el código base tiene **628 clases de evento** fuera de tests (275 en `mod/*/classes/event`, 258 en `lib/classes/event`, el resto en otros componentes). `admin/tool/log` tiene **2 almacenes**: `logstore_standard` (instalado y habilitado por defecto, `admin/tool/log/db/install.php:30-40`) y `logstore_database` (BD externa). La tabla legada `log` aún existe (`lib/db/install.xml:530`) y algunos informes la consultan para datos antiguos.

## 1. La cadena evento -> log (cómo se escribe)

```text
codigo de negocio:  \mod_quiz\event\attempt_submitted::create([...])->trigger()
  base::trigger()                      lib/classes/event/base.php:775
     validate_before_trigger()         L715  (crud, edulevel, objecttable/objectid)
     \core\event\manager::dispatch()   lib/classes/event/manager.php:60
        buffer interno  -> process_buffers() (L101)   # observers 'internal=true' corren YA (misma transaccion)
        si hay transaccion DB abierta: observers 'internal=false' se difieren a $extbuffer
           database_transaction_commited()  (L83)     -> se ejecutan tras COMMIT
           database_transaction_rolledback() (L97)    -> $extbuffer = []  (los eventos de una transaccion revertida NO se loguean)
tool_log observer  (admin/tool/log/db/events.php:28-35):  eventname '*', internal=false, priority 1000
  \tool_log\log\observer::store($event)           -> get_log_manager()->process($event)
  manager::process (classes/log/manager.php:81)   -> foreach writer: $writer->write($event)   (try/catch: un fallo del log solo hace debugging)
  buffered_writer::write (classes/helper/buffered_writer.php)
        if is_event_ignored($event) return
        $entry = $event->get_data()
        $entry['other']   = json_encode(other)  (si jsonformat)  | serialize(other)
        $entry['origin']  = $PAGE->requestorigin   # web|cli|ws|restore|cron
        $entry['ip']      = $PAGE->requestip
        $entry['realuserid'] = is_loggedinas() ? $USER->realuser : null
        $buffer[] = $entry ; count++
        if count >= buffersize (config 'buffersize', defecto 50) -> flush()
  flush() -> insert_event_entries(buffer)  -> $DB->insert_records('logstore_standard_log', ...)   # insercion por lote (chunks)
  \core_shutdown_manager::register_function([$manager,'dispose'])  -> flush() de lo que quede al terminar la peticion   (manager.php:53,192)
```

Consecuencias de diseño:

- **Escritura síncrona en la misma petición**, agrupada por lotes de **50** eventos (`buffersize`). Si el proceso PHP muere antes del *shutdown*, se pierden hasta 49 eventos.
- Eventos de transacciones revertidas **no** llegan al log (observer externo).
- `is_event_ignored` (standard): solo descarta invitados/no autenticados si `logguests=0` y no es CLI (`store.php:51-60`). En `logstore_database`, además filtra por `includelevels` (edulevel) e `includeactions` (crud) (`database/classes/log/store.php:41-59,120-135`).
- `jsonformat` (por defecto 1 en el ajuste; en código el valor por omisión es `false` para compatibilidad): `other` se guarda como JSON o como `serialize()` PHP. La lectura (`reader::decode_other`, `classes/helper/reader.php:83-89`) detecta el formato por prefijo y restringe `unserialize` a `stdClass`.

## 2. `logstore_standard_log` — detalle de tabla

Fuente: `admin/tool/log/store/standard/db/install.xml`.

| Columna | Tipo Moodle | Contenido | Uso principal |
|---|---|---|---|
| `id` | int serial | PK | orden de desempate (`tweak_sort_by_id`, `reader.php:98`) |
| `eventname` | char(255) | FQCN con `\` inicial, p. ej. `\mod_quiz\event\attempt_submitted` | reconstruir el evento (`base::restore`) |
| `component` | char(100) | `mod_quiz`, `core`... | filtros |
| `action` | char(100) | verbo (`submitted`, `viewed`, `created`) | **derivado del nombre de clase** (`base.php:140-148`: texto tras el último `_`) |
| `target` | char(100) | objeto (`attempt`, `course_module`) | derivado de la clase (texto antes del último `_`) |
| `objecttable` | char(50) | tabla del objeto afectado | trazabilidad |
| `objectid` | int | id del objeto | trazabilidad |
| `crud` | char(1) | `c`/`r`/`u`/`d` | filtro "Create/Read/Update/Delete" |
| `edulevel` | int(1) | `0` OTHER, `1` TEACHING, `2` PARTICIPATING | separa acciones docentes de las de estudiantes |
| `contextid`, `contextlevel`, `contextinstanceid` | int | contexto afectado (se desnormaliza nivel e instancia) | informes por módulo (`contextinstanceid` = cmid) |
| `userid` | int | quién hizo la acción | |
| `courseid` | int | curso (calculado desde el contexto si no se pasa) | |
| `relateduserid` | int null | a quién afecta (p. ej. el alumno del intento) | |
| `anonymous` | int(1) | 1 si el evento era anónimo al dispararse | oculto sin `moodle/site:viewanonymousevents` |
| `other` | text | JSON/serialize con datos extra | detalle |
| `timecreated` | int | epoch (segundos) | rango temporal |
| `origin` | char(10) | `web`, `cli`, `ws`, `restore`, `cron` | auditoría de canal |
| `ip` | char(45) | IPv4/IPv6 | auditoría |
| `realuserid` | int null | usuario real en "iniciar sesión como" | auditoría de suplantación |

**Índices** (`install.xml`): `timecreated`; **`course-time (courseid, anonymous, timecreated)`**; **`user-module (userid, contextlevel, contextinstanceid, crud, edulevel, timecreated)`**; claves foráneas (sin índice propio adicional) sobre `contextid`, `userid`, `courseid`, `realuserid`, `relateduserid`.

> [!tip] Truco del "índice extendido"
> `report_log` activa un patrón de WHERE para aprovechar `user-module`: cuando hay `userid` **y** `modid` añade siempre `crud IN (...)` y `edulevel IN (0,1,2)` aunque el usuario no los filtre (`report/log/classes/table_log.php:418-444`), de modo que el planificador use todas las columnas del índice compuesto en orden.

**Retención** (`logstore_standard/classes/task/cleanup_task.php`): ajuste `loglifetime` (días, **0 por defecto = nunca borrar**). La tarea borra **por tramos de 1 día** (`MIN(timecreated)` -> `timecreated < min+86400`) y se detiene tras 300 s por ejecución para no saturar la BD. `logstore_database` **no tiene limpieza** (la tabla externa la gestiona el administrador).

**Crecimiento típico**: 1 fila por *cada vista de página rastreada*, no solo por acciones de escritura. Un sitio de 10 000 usuarios activos genera decenas de millones de filas/año; por eso Moodle ofrece `logstore_database` (otra BD), `loglifetime` y deshabilitar el almacén.

### 2.1 `logstore_database`

Escribe en una tabla de **BD externa** configurable (`dbdriver`, `dbhost`, `dbname`, `dbuser`, `dbpass`, `dbtable`, `dbpersist`, `dbsocket`, `dbport`, `dbschema`, `dbcollation`, `dbhandlesoptions`; `buffersize`, `jsonformat`, `logguests`, `includelevels`, `includeactions`). Comparte los traits `buffered_writer` y `reader`. Conecta de forma perezosa (`init()`), valida que `dbtable` exista y **traga los errores** (`debugging`) para que un fallo del log nunca rompa la petición (`store.php:80-134`). La tabla externa debe tener la **misma estructura** que `logstore_standard_log`.

### 2.2 Lectores (`core\log\reader`)

`get_log_manager()->get_readers($interface)` devuelve los almacenes legibles; los informes piden `\core\log\sql_reader` (consulta con `get_events_select($where,$params,$sort,$from,$num)`, `..._count`, `..._iterator`, `..._exists`) o `sql_internal_table_reader` (además expone `get_internal_log_table_name()` para SQL directo). Los informes se **acoplan al formato de la tabla** cuando usan SQL directo (outline, participation, stats, analítica).

## 3. API de eventos (`lib/classes/event/base.php`)

| Aspecto | Detalle |
|---|---|
| Clase | `abstract class base implements \IteratorAggregate` (L56); constructor privado; se instancia **solo** con `create(array $data)` (L173) |
| Campos fijos | `eventname, component, action, target, objecttable, objectid, crud, edulevel, contextid, contextlevel, contextinstanceid, userid, courseid, relateduserid, anonymous, other, timecreated` (L126-130) |
| Nombre de clase | debe ser `componente\event\<objeto>_<accion>`; **`target` y `action` se deducen** partiendo por el último `_` (L140-148) |
| `init()` (abstracto, L299) | fija `crud`, `edulevel`, `objecttable` (+ opcionalmente `context`) |
| `create()` | `userid` por defecto = `$USER->id`; contexto obligatorio (`context` o `contextid`); `courseid` se calcula del contexto; `relateduserid` = dueño si el contexto es de usuario; `anonymous` 0/1 |
| `other` | array libre, **debe ser compatible con JSON** (se comprueba en modo desarrollo, L735) |
| `validate_data()` (L306) | cada evento sobreescribe para exigir campos (p. ej. `relateduserid`, `other['submitterid']`) y lanzar `coding_exception` |
| `validate_before_trigger()` (L715) | exige `crud`, `edulevel`; `objecttable` si hay `objectid`; en dev valida tipos y que la tabla exista |
| `trigger()` (L775) | no permite disparar dos veces ni disparar un evento restaurado; llama `\core\event\manager::dispatch` |
| `restore($data,$logextra)` (L379) | reconstruye un evento desde una fila de log (sin `trigger`) |
| `add_record_snapshot($table,$record)` (L838) / `get_record_snapshot` (L879) | adjunta el registro **antes** de borrarlo para que los observadores aún lo vean |
| `get_name()`, `get_description()`, `get_url()`, `get_explanation()` (L318-682) | texto legible, enlace, documentación (usado por `report_eventlist` y `report_log`) |
| `get_objectid_mapping()`, `get_other_mapping()` (L557, L598) | mapeo para restaurar logs en backup/restore (`['db'=>'quiz_attempts','restore'=>'quiz_attempt']`) |
| `can_view($user)` (L367) | permiso de ver el evento |
| Niveles `edulevel` | `LEVEL_OTHER=0`, `LEVEL_TEACHING=1` (acción docente), `LEVEL_PARTICIPATING=2` (acción de estudiante) (L61-76) |
| Constantes especiales | `USER_NOTLOGGEDIN=0`, `USER_OTHER=-1`, `NOT_MAPPED=-31337`, `NOT_FOUND=-31338` |
| **Legacy** | Los métodos `get_legacy_logdata/set_legacy_logdata/get_legacy_eventname/get_legacy_eventdata` están **prohibidos**: `create()` emite debugging si existen (L270-278). El API *legacy events* (`events_trigger`) ya fue eliminado; la tabla `log` es solo lectura histórica |

Ejemplo real (`mod/quiz/classes/event/attempt_submitted.php`): `init()` fija `objecttable='quiz_attempts'`, `crud='u'`, `edulevel=LEVEL_PARTICIPATING`; `validate_data()` exige `relateduserid` y `other['submitterid']`; `get_url()` apunta a `/mod/quiz/review.php?attempt=<objectid>`; `get_other_mapping()` mapea `submitterid`->user y `quizid`->quiz.

Los **observadores** se declaran en `db/events.php` de cada componente: `eventname` (clase o `*`), `callback`, `includefile`, `priority` (mayor = antes), `internal` (`true`: corre en la transacción del emisor; `false`: tras el commit). El gestor construye un mapa por clase observada incluyendo ancestros (`get_observing_classes`, `manager.php:178`), por lo que se puede observar una clase base.

## 4. Catálogo de los 20 informes

Costo: **B**ajo (índices/PK, miles de filas), **M**edio (joins por curso, tablas de complección), **A**lto (agregaciones sobre `logstore_standard_log` o recomputo masivo).

| Informe | Fuente de datos (tablas/servicio) | Cómo calcula | Costo | Capacidad(es) | Recomendación nueva plataforma |
|---|---|---|---|---|---|
| `log` | `logstore_standard_log` vía `sql_reader` | filtros: curso, usuario, día, módulo, acción(crud), edulevel, origen, grupo; `get_events_select_count` + iterador paginado, orden `timecreated DESC` (`table_log.php:411-520`); texto de cada evento con `get_description()` | **A** (por rango amplio) | `report/log:view`, `viewtoday` | **MVP-lite**: visor de auditoría paginado con **keyset** por `(timecreated,id)` y filtros indexados |
| `loglive` | igual, solo eventos recientes | refresco AJAX cada **60 s** (`renderable.php:207-219`), pide `timecreated > último` | M | `report/loglive:view` | v3 (SSE/WebSocket sobre el stream de eventos) |
| `outline` | `logstore_standard_log` + `{log}` legada: `COUNT(*)`, `COUNT(DISTINCT userid)`, `MAX(timecreated)` por `contextinstanceid` donde `action LIKE 'view%'` | por módulo (L125-175 `index.php`); `user.php` por usuario | **A** | `report/outline:view`, `viewuserreport` | **Proyección**: `activity_view_daily(cmid,user,date,count)` |
| `participation` | `role_assignments` + `user` + `logstore` (`COUNT(DISTINCT timecreated)` por usuario) | por actividad, rol y acción (view/post), con grupo (`participation/index.php:189-278`) | **A** | `report/participation:view` | Proyección de participación por actividad; acción "enviar mensaje a no participantes" |
| `completion` | `course_completions`, `course_completion_crit_compl`, `course_modules_completion` vía `completion_info` | matriz usuarios x criterios; exportable CSV | M | `report/completion:view` | **MVP** (complección por curso) |
| `progress` | `completion_info::get_progress_all()` -> `course_modules_completion` en bloques de **1000** usuarios (`completionlib.php:1496-1535`) | matriz usuarios x actividades con estado (completa/pasa/falla/pendiente) | M | `report/progress:view` | **MVP** (tablero de progreso) |
| `courseoverview` | `stats_daily`, `stats_weekly`, `stats_monthly` (cron) | rankings: cursos más activos, participantes, etc. | B (leer) / **A** (cron) | `report/courseoverview:view` | v2 como dashboard admin desde proyecciones |
| `stats` | `stats_user_daily/weekly/monthly`, `stats_daily...` (lecturas/escrituras por curso/rol/usuario) | `stats_cron_daily()` (`lib/statslib.php:127`) lee el log (`stats_get_view_actions/post_actions`) y **recalcula** días con tabla temporal | **A** (cron) | `report/stats:view` | **Reemplazar** por proyecciones por evento |
| `security` | `core\check\manager::get_security_checks()` (25+ comprobaciones: `displayerrors`, `unsecuredataroot`, `publicpaths`, `configrw`, `riskadmin`, `riskxss`, `riskbackup`, `passwordpolicy`, `cookiesecure`, `openprofiles`, `webcron`...) | cada check devuelve `result` (ok/warning/error) | B | `report/security:view` | **Reemplazar** por Actuator + checks propios (`HealthIndicator`) y `trivy/OWASP dependency-check` |
| `performance` | `get_performance_checks()`: `designermode`, `cachejs`, `debugging`, `backups`, `stats`, `dbschema` | idem | B | `report/performance:view` | Reemplazar por métricas Micrometer/Prometheus |
| `status` | `get_status_checks()`: `environment`, `upgradecheck`, `antivirus` | idem | B | `report/status:view` | Actuator `/health` + `/info` |
| `configlog` | `config_log (userid, timemodified, plugin, name, value, oldvalue)` | informe del *report builder* (sistema) | B | `moodle/site:config` | **MVP**: auditoría de cambios de configuración (tabla append-only `settings_audit`) |
| `backups` | `backup_courses (courseid, laststarttime, lastendtime, laststatus, nextstarttime)` | estado de copias automáticas por curso (`index.php:130`) | B | `moodle/backup:backupcourse` | solo si hay backups por curso (v3) |
| `eventlist` | **reflexión** sobre clases `event` (`core_component::get_component_classes_in_namespace(null,'event')`, `list_generator.php:51`) + observadores (`get_observer_list`, L146) | catálogo de eventos con `crud`, `edulevel`, descripción | B (reflexión CPU) | `moodle/site:config` | **MVP-docs**: catálogo de eventos de dominio generado de un registro `EventType` (para analistas) |
| `insights` | `analytics_predictions`, `analytics_prediction_actions`, modelos `core_analytics` | lista predicciones por contexto, acciones (útil/no útil) (`insights.php:54-71`) | M | `moodle/analytics:listinsights` | v3 (ML de riesgo); ver [[moodle-busqueda-analitica-reportes]] |
| `questioninstances` | `question`, `question_versions`, `question_bank_entries`, `question_categories`, `context` | cuenta preguntas por contexto y tipo (`index.php:68-130`) | M | `report/questioninstances:view` | v3 (consulta admin) |
| `themeusage` | `config_plugins` (themes) + `course.theme` | quién usa cada tema (report builder) | B | `moodle/site:config` | no migrar |
| `usersessions` | `sessions` | sesiones activas del propio usuario, permite cerrar (`user.php`) | B | `report/usersessions:manageownsessions` | **MVP**: "Mis sesiones/dispositivos" (revocar refresh tokens) |
| `infectedfiles` | cuarentena de antivirus (`$CFG->dataroot/quarantine`) | lista y permite descargar/eliminar (`infectedfiles_table`) | B | admin | v2 si hay ClamAV |
| `competency` | tablas `competency_*` | progreso por competencia y usuario | M | `moodle/competency:...` | v3 con competencias |

### 4.1 Detalle de costos que importan

1. **Log, outline, participation y stats consultan `logstore_standard_log`**, con el índice `course-time` solo útil cuando se filtra por curso y rango temporal. Sin rango, `COUNT(*)` recorre millones de filas. Moodle lo mitiga con paginación y `loglifetime`.
2. **`stats_cron_daily`** reconstruye por día: `DELETE FROM stats_daily/stats_user_daily WHERE timeend > $timestart` (L155-156) y vuelve a agregar; si falla un día, arrastra el retraso (`statsmaxruntime`, `statsruntimedays`).
3. **`progress`/`completion`** dependen del *write path* de complección: `course_modules_completion` se escribe en cada actualización de actividad (ver [[moodle-finalizacion-competencias-insignias]]); la lectura es barata: índice único `userid-coursemoduleid` y no único `coursemoduleid` (`lib/db/install.xml:361-385`).
4. Las **comprobaciones `core\check`** (security/performance/status) son baratas pero imprescindibles: describen *riesgos de despliegue*, no datos académicos.

## 5. Quién más lee el log (acoplamiento oculto)

`lib/classes/analytics/indicator/{any_write_action,any_write_action_in_course,any_access_before_start,any_course_access,read_actions}.php` leen `logstore_standard_log` directamente para los modelos predictivos; `admin/tool/httpsreplace/classes/url_finder.php` también la menciona. **El log no es solo auditoría: alimenta analítica, informes y estadísticas.** En la nueva plataforma eso debe ser explícito (proyecciones), no un efecto lateral.

## 6. Qué mantener como proyecciones de eventos en la nueva plataforma

```text
Dominio (Spring) ──publica──▶ DomainEvent (inmutable)
   │  { eventId(UUID), type("quiz.attempt.submitted"), occurredAt, actorUserId, relatedUserId,
   │    courseId, contextType, contextId, objectType, objectId, crud, eduLevel, origin, ip, realUserId, anonymous, payload(jsonb) }
   ├─▶ outbox (misma transacción)  ──▶ broker (Kafka/Redis Streams/pg LISTEN) ──▶ proyectores
   ▼
audit_event (PARTICIONADA por mes, append-only)      ◀── equivale a logstore_standard_log
```

| Proyección | Alimenta (informe Moodle) | Esquema sugerido PostgreSQL | Prioridad |
|---|---|---|---|
| `audit_event` | log, loglive, auditoría, "iniciar sesión como" | `PARTITION BY RANGE (occurred_at)`; índices `(course_id, occurred_at DESC)`, `(actor_user_id, occurred_at DESC)`, `(context_type, context_id, occurred_at DESC)`; `payload jsonb`; retención por partición (`DROP PARTITION`) | **MVP** |
| `activity_access_daily` | outline, participation, stats, courseoverview | `(course_id, cm_id, user_id, day, views, writes)` upsert por evento | **MVP** |
| `user_course_last_access` | "último acceso", participantes inactivos, `outline` | `(user_id, course_id, last_access_at)` upsert | **MVP** |
| `course_activity_daily` | stats/courseoverview/dashboards | `(course_id, role_id, day, reads, writes, active_users)` | v2 |
| `completion_state` | completion, progress | ya es tabla transaccional (`activity_completion`, `course_completion`) | **MVP** |
| `settings_audit` | configlog | `(who, when, scope, key, old, new)` | **MVP** |
| `risk_features` | insights (analítica) | tabla de *features* por usuario/curso/semana | v3 |
| `session_registry` | usersessions | tabla de sesiones/refresh tokens con `device`, `ip`, `last_seen` | **MVP** |

**No migrar**: `themeusage`, `backups`, `infectedfiles` (hasta tener antivirus), `eventlist` como pantalla (conservar como documentación generada), `courseoverview/stats` tal cual (reemplazar por proyecciones), tabla `log` legada.

## Lecciones para la nueva plataforma

- **Un solo contrato de evento** (`DomainEvent`) con los mismos campos que Moodle (`crud`, `edulevel`, `objecttable/objectid`, contexto desnormalizado, `relateduserid`, `anonymous`, `origin`, `ip`, `realuserid`) y `payload` JSON validado por esquema por tipo (`validate_data` -> Bean Validation / JSON Schema). Nombrar tipos como `componente.objeto.accion` y **deducir** `target/action` del nombre, como hace Moodle.
- **Escritura**: *outbox transaccional* + proyector asíncrono; el *buffer de 50 + flush al shutdown* de Moodle es la versión síncrona de lo mismo y **pierde eventos si el proceso muere**. Usar inserción por lotes (`COPY`/`INSERT ... VALUES` multi-fila) en el proyector y *backpressure*.
- **Emitir solo tras COMMIT** (equivale a observers `internal=false`): `@TransactionalEventListener(phase = AFTER_COMMIT)` para el log; usar `BEFORE_COMMIT` solo para efectos que deban ser atómicos (complección, notas).
- **Instantáneas antes de borrar** (`add_record_snapshot`): incluir en el evento los datos mínimos del objeto borrado (nombre, curso) para que auditoría y observadores no necesiten releerlo.
- **Particionar el log por tiempo** y planificar retención desde el día 1 (`loglifetime` en Moodle es 0 por defecto y es la causa nº 1 de BD gigantes). Borrar por partición, no por `DELETE`.
- **Índices equivalentes**: `(course_id, occurred_at)` y `(actor_user_id, context_type, context_id, occurred_at)` cubren `course-time` y `user-module`; usar paginación por **keyset** en vez de `COUNT(*)` + `OFFSET`.
- **No acoplar informes al formato de la tabla de log**: los informes leen **proyecciones**; el log queda para auditoría y reconstrucción. Es la deuda más grande que expone `outline/participation/stats/analytics`.
- **Auditoría de configuración y de suplantación** (`config_log`, `realuserid`) son baratas y de alto valor: incluirlas en el MVP.
- **Salud/seguridad**: sustituir `report_security/performance/status` por Actuator + checks versionados y exponerlos en una pantalla admin.
- **Eventos como catálogo**: generar el catálogo (`eventlist`) desde el registro de tipos de evento (descripción, crud, nivel, esquema de `payload`), útil para analistas y para integraciones (webhooks).

## Rutas clave en el código

- `lib/classes/event/base.php` (campos L126-130, `create` L173, `init` L299, `validate_data` L306, `trigger` L775, `restore` L379, snapshots L838-879, mapeos L557-598, edulevel L61-76), `lib/classes/event/manager.php` (`dispatch` L60, `process_buffers` L101, transacciones L83-99, `get_observing_classes` L178), `lib/classes/hook/manager.php`.
- `admin/tool/log/db/events.php`, `classes/log/{manager,observer,writer,store}.php`, `classes/helper/{buffered_writer,reader,store}.php`, `classes/setting_managestores.php`, `store/standard/db/install.xml`, `store/standard/classes/log/store.php`, `store/standard/classes/task/cleanup_task.php`, `store/standard/settings.php` (`loglifetime`, `buffersize`, `jsonformat`, `logguests`), `store/database/classes/log/store.php`, `store/database/settings.php`.
- `lib/classes/log/{manager,reader,sql_reader,sql_internal_table_reader}.php`, `lib/datalib.php:1505` (`get_log_manager`), `lib/dml/pgsql_native_moodle_database.php:1219-1272` (`insert_records` por *chunks*).
- `report/log/classes/table_log.php` (L411-520), `report/log/lib.php` (`report_log_supports_logstore`), `report/loglive/classes/renderable.php` (L205-226), `report/outline/index.php`, `report/outline/locallib.php`, `report/participation/index.php`, `report/completion/index.php`, `report/progress/index.php`, `lib/completionlib.php:1496-1535`, `report/stats/*`, `report/courseoverview/*`, `lib/statslib.php:127-777`, `report/{security,performance,status}/index.php` + `lib/classes/check/manager.php:51-141`, `report/configlog/classes/reportbuilder/*`, `report/backups/index.php`, `report/eventlist/classes/list_generator.php`, `report/insights/insights.php`, `report/questioninstances/index.php`, `report/themeusage`, `report/usersessions`, `report/infectedfiles`, `report/competency`.
- `lib/classes/analytics/indicator/*.php` (lectores directos del log), `mod/quiz/classes/event/attempt_submitted.php` (evento de referencia).
