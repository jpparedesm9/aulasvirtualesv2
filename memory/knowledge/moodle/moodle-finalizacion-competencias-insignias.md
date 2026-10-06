---
tipo: conocimiento
estado: vigente
fecha: 2026-10-06
tags: [moodle, moodle5, finalizacion, completion, competencias, insignias, badges, openbadges, certificados]
---

# Moodle 5.0: finalización, competencias, insignias y certificados

Cuatro sistemas de **reconocimiento del progreso** encadenados por eventos: *finalización de actividad* → *finalización de curso* → *evidencia de competencia* → *insignia emitida*. Relacionados: [[moodle-grupos-cohortes-restricciones]] (la condición `completion` de availability consume el estado de finalización), [[moodle-matricula-enrol]] (`timeenrolled`, criterio de desmatrícula), [[moodle-libro-calificaciones]] (criterios por nota, `completionusegrade`), [[moodle-usuarios-perfil]], [[moodle-contextos-roles-capabilities]], [[moodle-curso-modelo-datos-y-formatos]], [[moodle-interoperabilidad-lti-oauth-estandares]] (Open Badges/backpacks), [[moodle-00-mapa]], [[moodle-arquitectura-core]].

```mermaid
flowchart LR
  A[Actividad: vista, nota, regla propia] -->|completion_info::update_state| B[course_modules_completion]
  B -->|evento course_module_completion_updated| C[Criterios de curso: course_completion_crit_compl]
  C -->|cron aggregate_completions| D[course_completions.timecompleted]
  D -->|evento course_completed| E[Competencias: api::observe_course_completed]
  B -->|evento| E
  B -->|badges observer| F[Insignias: badge_criteria review]
  D --> F
  E -->|competency_evidence_created| F
  F -->|badge::issue| G[badge_issued + PNG bakeado + JSON OB]
```

## 1. Finalización (`completion/`, `lib/completionlib.php`)

### 1.1 Finalización de **actividad**
Habilitación por curso: `course.enablecompletion` (+ `$CFG->enablecompletion` a nivel sitio). Por actividad, en `course_modules` (`lib/db/install.xml` ~L338):

| Columna | Valores / uso |
|---|---|
| `completion` | `COMPLETION_TRACKING_NONE=0`, `MANUAL=1` (el alumno marca la casilla), `AUTOMATIC=2` (por reglas) |
| `completionview` | 1 = requiere haber visto la actividad (tabla `course_modules_viewed`) |
| `completiongradeitemnumber` | nº de ítem de nota que debe existir (completar "al recibir nota") |
| `completionpassgrade` | 1 = además exige nota de aprobado |
| `completionexpected` | fecha esperada (solo informativa/calendario) |
| reglas propias | columnas en la tabla del módulo (p.ej. foro: `completionposts`, `completiondiscussions`, `completionreplies`; quiz: `completionminattempts`, `completionpass`; assign: `completionsubmit`) |

- **Estado**: tabla `course_modules_completion(coursemoduleid, userid, completionstate, overrideby, timemodified)`; sin fila = incompleto. Estados (`lib/completionlib.php` L73-106): `COMPLETION_INCOMPLETE=0`, `COMPLETE=1`, `COMPLETE_PASS=2`, `COMPLETE_FAIL=3`, `COMPLETE_FAIL_HIDDEN=4`, `UNKNOWN=-1`, `GRADECHANGE=-2`.
- `overrideby` ≠ NULL ⇒ un docente fijó el estado manualmente (capability `moodle/course:overridecompletion`).
- **Reglas personalizadas**: cada módulo implementa `mod_<x>\completion\custom_completion extends \core_completion\activity_custom_completion` (`completion/classes/activity_custom_completion.php`; p.ej. `mod/forum/classes/completion/custom_completion.php`) que declara `get_defined_custom_rules()`, `get_state($rule)`, `get_sort_order()`. Es el contrato actual (reemplaza al antiguo `mod_x_get_completion_state`).
- **Cálculo** `completion_info::update_state($cm, $possibleresult, $userid, $override, $isbulkupdate)` (`lib/completionlib.php` L574): comprueba módulo habilitado → permisos de override → invalida cache `completion` → compara con estado actual → si es MANUAL/override toma `COMPLETE|INCOMPLETE`; si AUTOMATIC calcula `internal_get_state()` (vista + nota + reglas propias, agregadas con AND: `COMPLETION_AND`) → `internal_set_data()` (upsert + evento `\core\event\course_module_completion_updated` + hook `\core_completion\hook\after_cm_completion_updated`).
- Disparadores: `set_module_viewed()` (al abrir la actividad), `inform_grade_changed()` (el gradebook avisa al cambiar notas), eventos propios de cada módulo (entrega, post, intento).
- `completion/classes/cm_completion_details.php` produce los "detalles de finalización" visibles al estudiante. `completion/classes/manager.php`/`api.php`: valores por defecto por tipo de módulo (`course_completion_defaults`), edición masiva.
- Cache: definición `core/completion`, clave `userid_courseid`.

### 1.2 Finalización de **curso**
Criterios configurables por curso (`course/completion.php`, formulario `course/completion_form.php`), una fila por criterio en `course_completion_criteria`:

| `criteriatype` (constante) | Clase `completion/criteria/` | Campo usado en `course_completion_criteria` |
|---|---|---|
| 1 `COMPLETION_CRITERIA_TYPE_SELF` | `completion_criteria_self` | marcado manual por el propio alumno |
| 2 `DATE` | `completion_criteria_date` | `timeend` (después de una fecha) |
| 3 `UNENROL` | `completion_criteria_unenrol` | completar al desmatricularse (`unenroled` en `crit_compl`) |
| 4 `ACTIVITY` | `completion_criteria_activity` | `module`, `moduleinstance` (cmid) — una fila por actividad requerida |
| 5 `DURATION` | `completion_criteria_duration` | `enrolperiod` (días desde la matrícula) |
| 6 `GRADE` | `completion_criteria_grade` | `gradepass` (nota final mínima del curso) |
| 7 `ROLE` | `completion_criteria_role` | `role` (un rol, p.ej. docente, lo marca manualmente) |
| 8 `COURSE` | `completion_criteria_course` | `courseinstance` (haber completado otro curso — prerrequisito) |

Tablas:
| Tabla | Contenido |
|---|---|
| `course_completion_criteria` | definición de criterios (arriba) |
| `course_completion_aggr_methd` | `(course, criteriatype, method, value)`: método de agregación **por tipo** y global (`COMPLETION_AGGREGATION_ALL=1`/`ANY=2`; "criteriatype NULL" = agregación global entre tipos) |
| `course_completion_crit_compl` | cumplimiento por usuario y criterio: `(userid, course, criteriaid, gradefinal, unenroled, timecompleted)`; UNIQUE `(userid, course, criteriaid)` |
| `course_completions` | estado del curso por usuario: `timeenrolled`, `timestarted`, `timecompleted` (NULL = no completado), `reaggregate`; UNIQUE `(userid, course)` |

- **Agregación asíncrona**: cuando cambia algo relevante, `completion_criteria_completion::mark_complete()` pone `course_completions.reaggregate = time()`; la tarea `\core\task\completion_regular_task` (`lib/classes/task/completion_regular_task.php`) ejecuta el `cron()` de cada criterio (fecha, duración) y llama `aggregate_completions(0,true)` (`lib/completionlib.php` L1753) que busca `cco.reaggregate > 0 AND cco.timecompleted IS NULL` y recalcula según `course_completion_aggr_methd`. `completion_daily_task` completa trabajos diarios.
- Al cumplirse: `completion_completion::mark_complete()` fija `timecompleted`, dispara `\core\event\course_completed`, envía notificación `coursecompleted` (mensajería) — este evento alimenta competencias e insignias.
- Bloqueo: `completion_info::is_course_locked()` (cuando ya hay datos de finalización, cambiar criterios requiere desbloquear y reaggregar).
- Capabilities: `moodle/course:markcomplete`, `moodle/course:overridecompletion`, `report/completion:view`. Informes: `report/progress`, `report/completion`, bloque `completionstatus`.
- Web services: `core_completion_get_activities_completion_status`, `core_completion_get_course_completion_status`, `core_completion_update_activity_completion_status_manually`, `core_completion_mark_course_self_completed`.

### SQL de referencia
```sql
-- Estudiantes que completaron un curso, con fecha
SELECT u.id, u.username, to_timestamp(cc.timecompleted) AS completado
FROM mdl_course_completions cc JOIN mdl_user u ON u.id=cc.userid
WHERE cc.course = :courseid AND cc.timecompleted IS NOT NULL;

-- Progreso de actividades de un usuario en un curso
SELECT cm.id AS cmid, m.name AS modulo, coalesce(cmc.completionstate,0) AS estado
FROM mdl_course_modules cm JOIN mdl_modules m ON m.id=cm.module
LEFT JOIN mdl_course_modules_completion cmc ON cmc.coursemoduleid=cm.id AND cmc.userid=:userid
WHERE cm.course=:courseid AND cm.completion > 0 AND cm.deletioninprogress=0;

-- % de actividades completadas por usuario
SELECT cmc.userid,
       100.0 * count(*) FILTER (WHERE cmc.completionstate IN (1,2)) / count(*) AS pct
FROM mdl_course_modules cm
LEFT JOIN mdl_course_modules_completion cmc ON cmc.coursemoduleid=cm.id
WHERE cm.course=:courseid AND cm.completion>0 GROUP BY cmc.userid;
```

## 2. Competencias (`competency/`, UI en `admin/tool/lp/`)

API del núcleo: `core_competency\api` (`competency/classes/api.php`, ~5.000 líneas) sobre entidades `persistent` (`competency/classes/persistent.php`, ORM ligero con `define_properties()`). Habilitada con `core_competency/enabled` (`api::is_enabled()`/`require_enabled()`).

```mermaid
erDiagram
    COMPETENCY_FRAMEWORK ||--o{ COMPETENCY : "contiene (arbol)"
    COMPETENCY ||--o{ COMPETENCY : "parentid / path"
    COMPETENCY ||--o{ COMPETENCY_RELATEDCOMP : "relacionadas"
    COMPETENCY ||--o{ COMPETENCY_COURSECOMP : "vinculada a curso"
    COMPETENCY ||--o{ COMPETENCY_MODULECOMP : "vinculada a actividad"
    COMPETENCY ||--o{ COMPETENCY_TEMPLATECOMP : "en plantilla"
    COMPETENCY_TEMPLATE ||--o{ COMPETENCY_PLAN : "genera planes"
    COMPETENCY_TEMPLATE ||--o{ COMPETENCY_TEMPLATECOHORT : "cohortes"
    COMPETENCY_PLAN ||--o{ COMPETENCY_PLANCOMP : "competencias (planes sin plantilla)"
    USER ||--o{ COMPETENCY_PLAN : "plan de aprendizaje"
    USER ||--o{ COMPETENCY_USERCOMP : "estado global"
    COMPETENCY ||--o{ COMPETENCY_USERCOMP : "evaluada"
    COMPETENCY_USERCOMP ||--o{ COMPETENCY_EVIDENCE : "evidencias"
    USER ||--o{ COMPETENCY_USERCOMPCOURSE : "estado en curso"
    USER ||--o{ COMPETENCY_USERCOMPPLAN : "snapshot al completar plan"
    USER ||--o{ COMPETENCY_USEREVIDENCE : "evidencia de aprendizaje previo"
    COMPETENCY_USEREVIDENCE ||--o{ COMPETENCY_USEREVIDENCECOMP : "vincula"
    COMPETENCY_FRAMEWORK {
        bigint id PK
        varchar shortname
        varchar idnumber
        bigint contextid FK
        bigint scaleid
        text scaleconfiguration
        varchar taxonomies
        smallint visible
    }
    COMPETENCY {
        bigint id PK
        varchar shortname
        varchar idnumber
        bigint competencyframeworkid FK
        bigint parentid
        varchar path
        varchar ruletype
        int ruleoutcome
        text ruleconfig
        bigint scaleid
        text scaleconfiguration
    }
    COMPETENCY_USERCOMP {
        bigint id PK
        bigint userid FK
        bigint competencyid FK
        int status
        bigint reviewerid
        smallint proficiency
        bigint grade
    }
    COMPETENCY_EVIDENCE {
        bigint id PK
        bigint usercompetencyid FK
        bigint contextid
        int action
        bigint actionuserid
        varchar descidentifier
        varchar desccomponent
        text desca
        bigint grade
        text note
    }
    COMPETENCY_PLAN {
        bigint id PK
        varchar name
        bigint userid FK
        bigint templateid
        bigint origtemplateid
        int status
        bigint duedate
        bigint reviewerid
    }
```

### Conceptos
- **Framework** (`competency_framework`): catálogo jerárquico (p.ej. un perfil de egreso o estándar ISTE). Vive en un **contexto** (`contextid`: sistema o categoría ⇒ permisos y visibilidad por categoría). `scaleid` referencia la tabla `scale` del libro de calificaciones ([[moodle-libro-calificaciones]]) y `scaleconfiguration` (JSON) marca cuáles valores son "competente" y el valor por defecto. `taxonomies` (CSV) nombra los niveles (domain, indicator, ...).
- **Competency** (`competency`): nodo del árbol con `parentid` y **`path`** (materialized path, igual patrón que `context.path`), `sortorder`, opcionalmente `scaleid`/`scaleconfiguration` propios, y una **regla** de logro derivada de sus hijos: `ruletype` = clase (`core_competency\competency_rule_all`: todas las hijas; `competency_rule_points`: suma de puntos con hijas obligatorias), `ruleoutcome` (`OUTCOME_NONE=0`, `EVIDENCE=1`, `COMPLETE=2`, `RECOMMEND=3`), `ruleconfig` JSON.
- **Vínculos**: `competency_coursecomp` (competencia↔curso, con `ruleoutcome`: qué ocurre al completar el curso), `competency_modulecomp` (competencia↔actividad, `ruleoutcome` y `overridegrade`), `competency_coursecompsetting` (¿calificación de competencias en curso habilitada? `pushratingstouserplans`), `competency_relatedcomp`.
- **Estado del usuario**: `competency_usercomp` (global; `UNIQUE(userid, competencyid)`; `status` `STATUS_IDLE=0`/`WAITING_FOR_REVIEW=1`/`IN_REVIEW=2`; `proficiency` bool y `grade` = índice en la escala), `competency_usercompcourse` (idem por curso), `competency_usercompplan` (copia congelada al completar un plan).
- **Evidencia** (`competency_evidence`): bitácora inmutable de por qué cambió el estado: `action` = `ACTION_LOG=0` (solo registro), `ACTION_COMPLETE=2` (marcada competente por regla), `ACTION_OVERRIDE=3` (calificación manual), `descidentifier`+`desccomponent`+`desca` (cadena de idioma parametrizada), `contextid` (dónde ocurrió), `grade`, `note`. Se crea con `api::add_evidence($userid,$competency,$context,$action,$descidentifier,$desccomponent,$desca,$recommend,$url,$grade,$actionuserid,$note)` (L4285) y dispara `\core\event\competency_evidence_created`.
- **Evidencia de aprendizaje previo** (`competency_userevidence` + `_userevidencecomp` + archivos): el alumno sube portafolio y lo vincula a competencias; un revisor lo evalúa.
- **Planes de aprendizaje**: `competency_template` (plantilla en contexto, `duedate`) con `competency_templatecomp` y `competency_templatecohort` (cohortes objetivo). `api::create_plan_from_template($template,$userid)` (L2535) y `create_plans_from_template_cohort()` (L2600) generan `competency_plan` (`status` `DRAFT=0`, `ACTIVE=1`, `COMPLETE=2`, `WAITING_FOR_REVIEW=3`, `IN_REVIEW=4`; `origtemplateid` guarda el origen aunque el plan se "desvincule"). Planes sin plantilla usan `competency_plancomp`. Tareas: `sync_plans_from_template_cohorts_task` (crea planes para nuevos miembros de cohortes), `complete_plans_task` (cierra planes vencidos).
- **Automatización desde curso**: `api::observe_course_module_completion_updated()` (L4651): cuando una actividad se completa, para cada competencia vinculada con `ruleoutcome` ≠ NONE agrega evidencia (`EVIDENCE`/`RECOMMEND`/`COMPLETE`); `observe_course_completed()` (L4720) hace lo mismo con `competency_coursecomp`. También `api::grade_competency_in_course()` (L4980), `grade_competency()`, `grade_competency_in_plan()` para calificación manual.
- **Revisión**: flujo `request_review` → `start_review` → `review` (estados WAITING/IN_REVIEW) con capabilities finas (`moodle/competency:planreview`, `usercompetencyreview`, ...).
- **Capabilities** (~30, `lib/db/access.php`): `competencymanage`, `competencyview`, `competencygrade`, `coursecompetencymanage|configure|gradable|view`, `planmanage(own|draft|owndraft)`, `planview(own|draft|owndraft)`, `planrequestreview(own)`, `planreview`, `plancomment(own)`, `usercompetencyview|review|comment|requestreview`, `templatemanage|view`, `userevidencemanage|view(own)`, `evidencedelete`. Observa cómo los permisos "propios" (`own`) se evalúan en el **contexto de usuario** del alumno.
- **UI y utilidades**: `admin/tool/lp/` (frameworks, plantillas, planes, `plans.php`, `template_cohorts.php`), `admin/tool/lpimportcsv` (importar frameworks CSV), `admin/tool/lpmigrate` (migrar framework). Bloques/ítems de menú "Competencias" en curso y perfil.

### SQL de referencia
```sql
-- Árbol de un framework (materialized path)
SELECT id, shortname, parentid, path FROM mdl_competency
WHERE competencyframeworkid = :fw ORDER BY path;

-- Competencias en un curso y estado de un usuario
SELECT c.shortname, ucc.proficiency, ucc.grade
FROM mdl_competency_coursecomp cc
JOIN mdl_competency c ON c.id = cc.competencyid
LEFT JOIN mdl_competency_usercompcourse ucc
  ON ucc.competencyid = c.id AND ucc.courseid = cc.courseid AND ucc.userid = :userid
WHERE cc.courseid = :courseid ORDER BY cc.sortorder;

-- Historial (evidencias) de una competencia de un usuario
SELECT to_timestamp(e.timecreated), e.action, e.descidentifier, e.grade, e.note
FROM mdl_competency_evidence e
JOIN mdl_competency_usercomp uc ON uc.id = e.usercompetencyid
WHERE uc.userid=:userid AND uc.competencyid=:cid ORDER BY e.id;
```

## 3. Insignias (`badges/`, `lib/badgeslib.php`)

Habilitación: `$CFG->enablebadges`; insignias de curso: `badges_allowcoursebadges`. Estándar: **Open Badges** v2.0 y 2.1 (`OPEN_BADGES_V1=1`, `V2=2`, `V2P1=2.1`; contexto JSON `https://w3id.org/openbadges/v2`).

### Modelo de datos (`lib/db/install.xml` ~L3180)
| Tabla | Contenido |
|---|---|
| `badge` | definición: `name`, `description`, `issuername/url/contact`, `expiredate`/`expireperiod`, `type` (`BADGE_TYPE_SITE=1`/`COURSE=2`), `courseid`, `message`+`messagesubject`+`attachment`+`notification` (envío por correo: `BADGE_MESSAGE_NEVER/ALWAYS/DAILY/WEEKLY/MONTHLY`), `status` (`INACTIVE=0`, `ACTIVE=1`, `INACTIVE_LOCKED=2`, `ACTIVE_LOCKED=3`, `ARCHIVED=4`), `version`, `language`, `imagecaption` |
| `badge_criteria` | `(badgeid, criteriatype, method)`; `method`: `BADGE_CRITERIA_AGGREGATION_ALL=1`/`ANY=2`. UNIQUE `(badgeid, criteriatype)` |
| `badge_criteria_param` | parámetros del criterio: `(critid, name, value)` p.ej. `module_<cmid>`, `course_<id>`, `competency_<id>`, `field_<campo>` |
| `badge_criteria_met` | criterios cumplidos por usuario (`issuedid`, `critid`, `userid`, `datemet`) |
| `badge_issued` | **insignia emitida**: `(badgeid, userid)` UNIQUE, `uniquehash` (sha1 aleatorio = id público), `dateissued`, `dateexpire`, `visible` (privacidad), `issuernotified` |
| `badge_manual_award` | quién otorgó manualmente (`recipientid`, `issuerid`, `issuerrole`) |
| `badge_endorsement`, `badge_alignment`, `badge_related` | metadatos OB 2.x: aval, alineación a marcos externos, insignias relacionadas |
| `badge_backpack`, `badge_external_backpack`, `badge_backpack_oauth2`, `badge_external`, `badge_external_identifier` | conexión a *backpacks* externos (Badgr, etc.) por usuario, con OAuth2 (`oauth2_issuerid`) |

### Criterios (`badges/criteria/award_criteria_*.php`)
`BADGE_CRITERIA_TYPE_OVERALL=0` (agregador general), `ACTIVITY=1`, `MANUAL=2` (rol que otorga), `SOCIAL=3`, `COURSE=4` (completar curso), `COURSESET=5`, `PROFILE=6` (campos de perfil rellenos), `BADGE=7` (poseer otras insignias), `COHORT=8`, `COMPETENCY=9`. Cada clase implementa `review($userid)` y `mark_complete($userid)`.

### Emisión
- **Dirigida por eventos** (`badges/classes/observer.php`): `course_module_criteria_review` (sobre `course_module_completion_updated`), `course_criteria_review` (`course_completed`), `competency_criteria_review` (`competency_evidence_created`), `badge_criteria_review` (`badge_awarded`), `profile_criteria_review` (`user_updated`), `cohort_criteria_review` (`cohort_member_added`). Cada uno localiza insignias afectadas vía `badge_criteria_param`, llama `review()` → `mark_complete()` y luego revisa el criterio `OVERALL`.
- **Cron**: `\core\task\badges_cron_task` (revisión periódica de insignias activas — de sitio o de cursos visibles ya iniciados) y `badges_message_task` (envíos agrupados).
- `core_badges\badge::issue($userid,$nobake)` (`badges/classes/badge.php` L428): crea `badge_issued` con `uniquehash=sha1(rand().userid.badgeid.now)`, calcula expiración, respeta preferencia `badgeprivacysetting`, dispara `\core\event\badge_awarded`, **bloquea** la insignia (`ACTIVE`→`ACTIVE_LOCKED`: ya no se pueden editar criterios), enlaza `badge_criteria_met`, **hornea** la imagen (`badges_bake()`, `lib/badgeslib.php` L710: incrusta la aserción en el PNG con `png_metadata_handler`) y notifica.
- **Endpoints públicos** verificables (sin login): `badges/assertion.php?b=<hash>&obversion=` (Assertion), `badges/badge_json.php?id=` / `badgeclass.php` (BadgeClass), `badges/issuer_json.php` (Issuer), `badges/endorsement_json.php`. `core_badges_assertion` (`badges/classes/assertion.php`) construye el JSON: `@context`, `type`, `id`, `recipient` (identidad = email hasheado `sha256$` con sal `badges_badgesalt`, `hashed:true`), `badge`, `issuedOn` (ISO-8601 en OB2), `expires`, `verify {type:'hosted', url}`, `evidence`. Exportadores para API web: `badges/classes/external/*_exporter.php`.
- **Backpack**: `badges/classes/backpack_api.php` / `backpack_api2p1.php` (+ `*_mapping.php`) exportan a mochilas externas (API v2 y v2.1 con OAuth2).
- Capabilities (`moodle/badges:*`): `viewbadges`, `earnbadge`, `createbadge`, `deletebadge`, `configuredetails`, `configurecriteria`, `configuremessages`, `awardbadge`, `revokebadge`, `viewawarded`, `viewotherbadges`, `manageownbadges`, `manageglobalsettings`.

### SQL de referencia
```sql
-- Insignias emitidas a un usuario (visibles)
SELECT b.name, to_timestamp(bi.dateissued) AS emitida, bi.uniquehash
FROM mdl_badge_issued bi JOIN mdl_badge b ON b.id=bi.badgeid
WHERE bi.userid=:userid AND bi.visible=1 AND (bi.dateexpire IS NULL OR bi.dateexpire>extract(epoch FROM now()));

-- Criterios de una insignia con sus parámetros
SELECT bc.criteriatype, bc.method, p.name, p.value
FROM mdl_badge_criteria bc LEFT JOIN mdl_badge_criteria_param p ON p.critid=bc.id
WHERE bc.badgeid=:badgeid;
```

## 4. Certificados

> [!warning] No hay módulo de certificados en el core
> `ls mod/` en 5.0.11 contiene: `assign, bigbluebuttonbn, book, choice, data, feedback, folder, forum, glossary, h5pactivity, imscp, label, lesson, lti, page, qbank, quiz, resource, scorm, subsection, url, wiki, workshop`. **No existe `mod_certificate` ni `tool_certificate`** (esos son plugins de terceros: `mod_customcert`, o `tool_certificate` de Moodle Workplace). En core, el reconocimiento verificable son las **insignias** (con PNG bakeado y aserción pública) más los informes de finalización (`report/completion`).

## Lecciones para la nueva plataforma

- **Dos niveles de finalización con agregación asíncrona**: replicar `activity_completion(cm_id, user_id, state, override_by, updated_at)` y `course_completion(user_id, course_id, enrolled_at, started_at, completed_at, reaggregate_at)` + `completion_criterion` (tipos: manual, fecha, desmatrícula, actividad, duración, nota, rol, prerrequisito de curso) y `completion_aggregation(course, type, ALL|ANY)`. En Spring: eventos de dominio (`ActivityCompleted`) → `CourseCompletionAggregator` en `@Scheduled`/cola, idempotente, usando el flag `reaggregate_at`.
- **Contrato de reglas propias por módulo** (`custom_completion`): interfaz `CompletionRule { String name(); CompletionState state(user, activity); }` que cada módulo (foro, tarea, quiz) implementa; la plataforma solo agrega con AND. Evita acoplar el core a cada módulo.
- **Estados de actividad ricos**: `INCOMPLETE/COMPLETE/PASS/FAIL` y `override_by` (docente fuerza el estado) — imprescindibles para educación formal. La vista de "progreso" debe poder explicar el *por qué*.
- **Todo por eventos desacoplados**: `ActivityCompleted → CourseCompleted → CompetencyEvidenceCreated → BadgeAwarded` con un bus (Spring `ApplicationEventPublisher` + outbox/Kafka si hay microservicios); cada consumidor revisa sus reglas (como `badges/classes/observer.php` y `api::observe_*`). Añadir cron de reconciliación por si se pierde un evento.
- **Competencias**: modelar `competency_framework` → `competency` (árbol con `ltree`/path, escala con `proficient` por valor), `competency_link(course|activity, outcome NONE|EVIDENCE|RECOMMEND|COMPLETE)`, `user_competency(status, proficiency, grade)`, y **`competency_evidence` como bitácora append-only** (acción, quién, dónde, nota, clave i18n+parámetros). Es la pieza que da trazabilidad y auditoría; no guardar solo el estado final.
- **Planes de aprendizaje desde plantillas + cohortes** (`template → plan` por usuario, estados DRAFT/ACTIVE/COMPLETE/IN_REVIEW; copia congelada `usercomp_plan` al cerrar): útil para itinerarios formativos y trayectorias de programa.
- **Insignias/credenciales**: adoptar Open Badges 2.1 (y evaluar 3.0/VC) desde el inicio: tablas `badge`, `badge_criterion`, `badge_issued(unique_hash)`; endpoints públicos `/badges/{hash}/assertion.json`, `/badges/{id}/class.json`, `/issuer.json`; identidad del receptor con **hash + sal**; imagen PNG/SVG "bakeada" (Java: biblioteca de metadatos PNG); bloquear edición de criterios tras la primera emisión (estados `*_LOCKED`); expiración y revocación; exportar a backpacks vía OAuth2.
- **Certificados**: Moodle no los trae; la nueva plataforma debería incluirlos como módulo propio (plantillas HTML/PDF con QR de verificación, `certificate_issued(unique_code)`, vínculo a finalización de curso y a insignias) — es una carencia conocida y requisito habitual en educación virtual.
- **Referencias por id en JSON de criterios** (`badge_criteria_param.name='module_<cmid>'`) hacen frágil el duplicar cursos: usar claves estables y remapeo explícito en importación.

## Rutas clave en el código

| Tema | Ruta |
|---|---|
| Finalización (núcleo) | `lib/completionlib.php` (`completion_info`, constantes L46-158, `update_state` L574, `aggregate_completions` L1753), `completion/completion_completion.php`, `completion/completion_criteria_completion.php`, `completion/completion_aggregation.php`, `completion/criteria/completion_criteria_*.php`, `completion/classes/{activity_custom_completion,cm_completion_details,manager,api}.php`, `course/completion.php` |
| Cron de finalización | `lib/classes/task/completion_regular_task.php`, `completion_daily_task.php` |
| Esquema finalización | `lib/db/install.xml` (`course_completions`, `course_completion_criteria`, `course_completion_crit_compl`, `course_completion_aggr_methd`, `course_modules_completion`, `course_modules_viewed`, `course_completion_defaults`) |
| Competencias | `competency/classes/api.php`, `competency/classes/{competency,competency_framework,plan,template,user_competency,evidence,course_competency,course_module_competency,competency_rule_all,competency_rule_points}.php`, `competency/lib.php`, `admin/tool/lp/` |
| Esquema competencias | `lib/db/install.xml` L3597-3931 (`competency*`) |
| Insignias | `lib/badgeslib.php`, `badges/classes/{badge,assertion,observer,helper,backpack_api,backpack_api2p1}.php`, `badges/criteria/award_criteria*.php`, `badges/{assertion,badge_json,issuer_json,badgeclass,endorsement_json,badge,mybadges,view}.php` |
| Cron de insignias | `lib/classes/task/badges_cron_task.php`, `badges_adhoc_task.php`, `badges_message_task.php` |
| Esquema insignias | `lib/db/install.xml` L3180-3420 (`badge*`) |
| Certificados | no existen en core (`mod/` sin certificate) |
