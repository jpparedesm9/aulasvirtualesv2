---
tipo: conocimiento
estado: vigente
fecha: 2026-10-06
tags: [moodle, moodle5, conceptos, glosario, dominio]
---

# Moodle 5.0 - Mapa de conceptos funcionales y glosario

Parte de [[moodle-00-mapa]]. Es la nota "puente" entre el vocabulario de Moodle y el lenguaje de dominio propuesto para la nueva plataforma (Spring Boot + PostgreSQL + Next.js). Detalle por area en: [[moodle-modelo-datos-catalogo]], [[moodle-contextos-roles-capabilities]], [[moodle-matricula-enrol]], [[moodle-curso-modelo-datos-y-formatos]], [[moodle-libro-calificaciones]], [[moodle-actividad-como-plugin]], [[moodle-banco-preguntas]], [[moodle-cuestionario]], [[moodle-tareas]], [[moodle-autenticacion-sesiones]], [[moodle-eventos-hooks-tareas-cache]], [[moodle-operacion-despliegue]], [[moodle-seguridad-privacidad]], [[moodle-ux-temas-navegacion]].

## 1. Jerarquia funcional

```mermaid
flowchart TD
    SITE["Sitio (Site / SYSTEM context 10)<br/>config, temas, plugins, roles globales"]
    CAT["Categoria de curso (course_categories)<br/>arbol parent/path, CONTEXT_COURSECAT 40"]
    COURSE["Curso (course)<br/>CONTEXT_COURSE 50, format, startdate/enddate"]
    SEC["Seccion (course_sections)<br/>tema/semana/subseccion"]
    ACT["Actividad o recurso (course_modules)<br/>CONTEXT_MODULE 70"]
    BLK["Bloque (block_instances)<br/>CONTEXT_BLOCK 80"]
    USER["Usuario (user)<br/>CONTEXT_USER 30"]
    SITE --> CAT --> COURSE --> SEC --> ACT
    COURSE --> BLK
    SITE --> USER
    COURSE -. "enrol / user_enrolments" .- USER
    COURSE --> GRP["Grupos / Agrupaciones"]
    COURSE --> GB["Libro de calificaciones (grade_items / grade_grades)"]
    ACT --> GB
    ACT --> COMP["Finalizacion (course_modules_completion)"]
    COURSE --> CC["Finalizacion de curso (course_completions)"]
    ACT --> QB["Banco de preguntas (mod_qbank en 5.0)"]
```

Las **seis capas de contexto** (`lib/accesslib.php` L122-136: `CONTEXT_SYSTEM=10`, `USER=30`, `COURSECAT=40`, `COURSE=50`, `MODULE=70`, `BLOCK=80`) son la columna vertebral de permisos, ficheros (`files.contextid`), etiquetas, comentarios, ratings, politicas de retencion (`tool_dataprivacy`) y eventos/log (`logstore_standard_log.contextid`).

## 2. Conceptos clave (que son y como se implementan)

### 2.1 Contenido
| Concepto | Descripcion | Implementacion |
|---|---|---|
| **Sitio** | instalacion; "Pagina principal" es el curso con `id=1` (`SITEID`) | `course` fila id=1; `config` |
| **Categoria** | agrupa cursos; arbol; permisos y tema heredables | `course_categories(parent, path, depth, sortorder, theme)` |
| **Curso** | espacio de ensenanza con matricula, secciones y calificaciones | `course` (fullname, shortname, idnumber, format, startdate, enddate, visible, lang, calendartype, theme, enablecompletion, cacherev) |
| **Formato de curso** | como se presenta el contenido: `topics`, `weeks`, `social`, `singleactivity` | `course.format`, `course_format_options`, plugin `course/format/*` |
| **Seccion** | contenedor de actividades (tema o semana); puede **delegarse** a una subseccion | `course_sections` (`section` numero, `sequence`, `component/itemid`) |
| **Actividad** | objeto interactivo/evaluable: `assign`, `quiz`, `forum`, `workshop`, `lesson`, `scorm`, `h5pactivity`, `lti`, `feedback`, `choice`, `data`, `glossary`, `wiki`, `bigbluebuttonbn`, `subsection`, `qbank` | `course_modules` (instancia en curso) + tabla propia por plugin (`mod/*`) |
| **Recurso** | contenido estatico: `page`, `url`, `resource` (fichero), `folder`, `book`, `imscp`, `label` | mismos `mod/*` con proposito `MOD_PURPOSE_CONTENT` |
| **Proposito** de modulo | clasificacion para selector de actividades: `administration`, `assessment`, `collaboration`, `communication`, `content`, `interactivecontent`, `other` | `MOD_PURPOSE_*` (`lib/moodlelib.php` L488-506), `plugin_supports(FEATURE_MOD_PURPOSE)` |
| **Bloque** | widget en paginas (dashboard, curso): `myoverview`, `timeline`, `calendar_*`, etc. | `block_instances`, `block_positions` |
| **Recurso del banco** | ficheros, repositorios, banco de contenido (H5P) | `files`, `repository_*`, `contentbank_content` |
| **Etiqueta (tag)** | etiquetas polimorficas | `tag`, `tag_instance` |
| **Competencia** | resultado de aprendizaje con marco/escala, evidencias y planes | `competency*` (17 tablas) |
| **Insignia** | reconocimiento por criterios; Open Badges | `badge*` (14) |

### 2.2 Personas, roles y acceso
| Concepto | Descripcion | Implementacion |
|---|---|---|
| **Usuario** | cuenta; `auth` define el metodo; borrado logico | `user` (+ `user_info_*` campos de perfil; `user_preferences`) |
| **Rol** | conjunto de permisos con arquetipo (`manager`, `coursecreator`, `editingteacher`, `teacher`, `student`, `guest`, `user`, `frontpage`) | `role`, `role_capabilities`, `role_context_levels` |
| **Capacidad** | permiso atomico `componente/area:accion` (`mod/quiz:attempt`) con riesgo | `capabilities` (`db/access.php`), `has_capability()` |
| **Asignacion de rol** | rol de un usuario **en un contexto** | `role_assignments(roleid, contextid, userid, component, itemid)` |
| **Override** | cambiar un permiso del rol en un contexto concreto (`CAP_ALLOW/PREVENT/PROHIBIT`) | `role_capabilities(contextid != sistema)` |
| **Matricula (enrolment)** | vinculo usuario<->curso mediante una instancia de **metodo de matricula** (`manual`, `self`, `guest`, `cohort`, `meta`, `database`, `ldap`, `lti`, `paypal`, `fee`, `flatfile`, `imsenterprise`) | `enrol` (instancia por curso) + `user_enrolments(enrolid, userid, status, timestart, timeend)`; el **rol** va aparte en `role_assignments` (`component='enrol_x'`) |
| **Cohorte** | grupo de sitio/categoria (para matricular masivamente y asignar roles) | `cohort`, `cohort_members` |
| **Grupo** | subconjunto de participantes en un curso | `groups`, `groups_members` |
| **Agrupacion** | conjunto de grupos para restringir actividades | `groupings`, `groupings_groups` |
| **Modo de grupos** | `NOGROUPS=0`, `SEPARATEGROUPS=1`, `VISIBLEGROUPS=2` por curso/actividad | `course.groupmode`, `course_modules.groupmode` (`lib/grouplib.php` L29-39) |
| **Invitado** | acceso sin cuenta (`enrol_guest`, `auth/nologin`) | rol `guest` |
| **Contacto de curso** | profesores listados en tarjetas | `$CFG->coursecontact` (`admin/settings/appearance.php` L244) |

### 2.3 Progreso y evaluacion
| Concepto | Descripcion | Implementacion |
|---|---|---|
| **Finalizacion de actividad** | `NONE=0`, `MANUAL=1`, `AUTOMATIC=2` (vista, nota, pase, reglas propias del modulo); estados `INCOMPLETE=0`, `COMPLETE=1`, `COMPLETE_PASS=2`, `COMPLETE_FAIL=3`, `COMPLETE_FAIL_HIDDEN=4` | `course_modules.completion*`, `course_modules_completion` (`lib/completionlib.php` L56-94) |
| **Finalizacion de curso** | criterios agregados (`COMPLETION_AGGREGATION_ALL=1`/`ANY=2`) sobre actividades, fecha, nota, duracion, rol, autoconfirmacion | `course_completion_criteria`, `course_completion_crit_compl`, `course_completions` |
| **Restricciones de acceso** (disponibilidad) | arbol JSON de condiciones AND/OR/NOT: fecha, nota, grupo, agrupacion, perfil, finalizacion | `course_modules.availability`, `course_sections.availability`, `availability/condition/*` |
| **Libro de calificaciones (gradebook)** | tabla usuarios x items con agregacion por categorias | `grade_categories`, `grade_items`, `grade_grades`; informes `grade/report/{grader,user,overview,singleview,history,summary,outcomes}` |
| **Item de calificacion** | columna: de actividad (`itemtype='mod'`), categoria, curso o manual; `gradetype` `VALUE=1`, `SCALE=2`, `TEXT=3`, `NONE=0` | `grade_items` |
| **Agregacion** | media, media ponderada, suma natural (`GRADE_AGGREGATE_SUM=13`), maximo, minimo, moda, mediana, simple weighted... | `grade_categories.aggregation` (`lib/grade/constants.php`) |
| **Escala / letras / resultados** | escalas cualitativas, letras A-F, outcomes | `scale`, `grade_letters`, `grade_outcomes` |
| **Calificacion avanzada** | rubricas y guias de evaluacion | `grading_areas/definitions/instances`, `gradingform_rubric_*` |
| **Intento (attempt)** | ejecucion de un quiz/lesson/scorm; para quiz usa `question_usages` | `quiz_attempts`, `lesson_attempts`, `scorm_scoes_track` |
| **Banco de preguntas** | preguntas versionadas por categoria (contexto curso/modulo en 5.0) | `question_*` (15 tablas) |
| **Entrega (submission)** | trabajo del alumno en `assign` con intentos y flujo de correccion | `assign_submission`, `assign_grades` |
| **Calificacion de curso** | item `itemtype='course'` raiz | `grade_items` |
| **Competencias** | marco -> competencias -> plan de aprendizaje -> evidencias | `competency_*` |

### 2.4 Comunicacion y calendario
| Concepto | Implementacion |
|---|---|
| **Foro** (tipos: general, noticias, Q&A, un debate simple, cada persona un debate) | `forum`, `forum_discussions`, `forum_posts` |
| **Mensajeria** privada / de grupo; **notificaciones** | `message_conversations`, `messages`, `notifications`; salidas `message/output/{popup,email,airnotifier,sms}` |
| **Calendario** (sitio, categoria, curso, grupo, usuario; fechas de actividades) | `event`, suscripciones iCal `event_subscriptions` |
| **Anuncios** | foro `news` (`course.newsitems`) |
| **Videoconferencia** | `mod_bigbluebuttonbn` (BBB); LTI para Zoom/Teams |
| **Comunicacion externa** | subsistema `communication/` (salas Matrix), `sms/` (5.0) |

### 2.5 Administracion y plataforma
| Concepto | Implementacion |
|---|---|
| **Plugin** (tipos: `mod`, `block`, `auth`, `enrol`, `filter`, `qtype`, `qbank`, `format`, `theme`, `report`, `tool`, `local`, `repository`, `message output`, `editor`, `ai provider`, `sms gateway`, `availability`, `gradeexport/import/report`, `quizaccess`, `assignsubmission/feedback`, ...) | `version.php` (+`db/`, `lang/`, `classes/`); 412 plugins en el arbol 5.0 |
| **Tarea programada / ad-hoc** | `task_scheduled`, `task_adhoc` |
| **Evento** (de dominio, no de calendario) | `\core\event\*`, observers (`db/events.php`), `logstore_standard_log` |
| **Hook** (extension tipada, 4.3+) | `core\hook\*` |
| **Filtro** (transforma texto al mostrarlo: math, multilang, glosario, media) | `filter/*`, `filter_active` |
| **Servicio web / token** | `external_services`, `external_functions`, `external_tokens` |
| **Politica de privacidad / consentimiento** | `tool_policy*`, `tool_dataprivacy_*` |
| **Backup / restauracion / copia de curso** | `backup/`, `.mbz` (ZIP con XML) |
| **Informe personalizado** | `reportbuilder_*` |
| **Analitica / prediccion** | `analytics_*` |
| **IA** | `ai_*`, `ai/provider/*` |

## 3. Glosario Moodle -> termino propuesto

| Moodle | Termino en la nueva plataforma | Notas de mapeo |
|---|---|---|
| Site | **Tenant / Institution** (o Platform si es unico) | decidir multi-tenant por esquema/columna `tenant_id` desde el dia 1; Moodle es "un sitio = una instalacion" |
| Course category | **Program / Category** (`CourseCategory`) | arbol con `ltree`; permisos heredables |
| Course | **Course** (y **CourseOffering/Section** si se separa catalogo de ediciones) | Moodle no distingue "plantilla" de "edicion"; se hace con copia/restauracion. Proponer `Course` (catalogo) + `CourseRun` (edicion con fechas y matricula) |
| Course format | **Course layout** (`LayoutType`) | `topics`/`weeks` -> `sections` con calendario opcional |
| Section | **Module / Unit** (`CourseSection`) | evitar colision con "module" de Moodle (=actividad) |
| Activity (`course_modules`) / Resource | **Activity** (`Activity` + subtipos `ContentActivity`, `AssessmentActivity`) | un unico supertipo con `type`, `position`, `visible`, `availability` |
| Module (mod_quiz...) | **ActivityType** (plugin de actividad) | |
| Plugin | **Module / Extension** (Spring Modulith module o starter) | |
| Block | **Widget** | solo en dashboard/curso |
| User | **User** (+ `Profile`) | separar credenciales (`AuthIdentity`) del perfil |
| Auth plugin | **IdentityProvider** (OIDC/SAML/local) | |
| Role | **Role** | |
| Capability | **Permission** | `resource:action` |
| Context | **Scope / Context** (`ScopeType`: platform, category, course, activity, user) | arbol `ltree` |
| Role assignment | **RoleAssignment** (`user, role, scope`) | |
| Enrolment method (`enrol`) | **EnrollmentMethod** (manual, self, cohort, SSO sync, payment) | |
| `user_enrolments` | **Enrollment** (`user, course/run, status, startsAt, endsAt`) | + `role` por matricula como atajo |
| Participant | **Participant** (vista de matricula + rol) | |
| Cohort | **Cohort** | |
| Group / Grouping | **Group / GroupSet** | modos de grupo -> `GroupMode {NONE, SEPARATE, VISIBLE}` |
| Gradebook | **Gradebook** | |
| Grade item | **GradeItem** | |
| Grade category | **GradeCategory** (agregacion) | |
| Grade (`grade_grades`) | **Grade** (`rawGrade`, `finalGrade`, `overridden`) | |
| Scale / Outcomes | **GradeScale / LearningOutcome** | |
| Completion | **Completion** (`ActivityCompletion`, `CourseCompletion`) | reglas declarativas por actividad |
| Availability restrictions | **AccessRules / Prerequisites** (`jsonb`) | |
| Question bank | **QuestionBank** (`QuestionEntry` -> `QuestionVersion`) | |
| Quiz | **Quiz / Assessment** (`QuizAttempt`, `AttemptStep`) | |
| Assignment | **Assignment** (`Submission`, `Feedback`) | |
| Forum | **Discussion Forum** (`Thread`, `Post`) | |
| Feedback (mod) | **Survey** | |
| Choice | **Poll** | |
| Glossary / Wiki / Database | **Glossary / Wiki / Dataset** (opcionales) | baja prioridad |
| Lesson | **Lesson (adaptive path)** | |
| SCORM / H5P / LTI | **Packaged content (SCORM/xAPI) / Interactive content / External tool (LTI)** | |
| BigBlueButton | **LiveSession** (`MeetingProvider`) | |
| Badge | **Badge / Credential** (Open Badges 3.0) | |
| Competency framework | **CompetencyFramework** | |
| Calendar event | **CalendarEvent** | derivar de fechas de actividades |
| Message / Notification | **Message / Notification** (+ canales) | |
| Cron / Scheduled task / Adhoc task | **Job / ScheduledJob** | |
| Event (`\core\event`) | **DomainEvent** | Spring `ApplicationEvent`/outbox |
| Log store | **AuditLog / ActivityLog** | |
| Hook | **Extension point** | |
| Filter | **ContentFilter** | |
| File area (`component/filearea/itemid`) | **FileAsset** (`owner scope, purpose`) | |
| Draft area | **UploadSession (borrador)** | |
| Web service | **REST API** (OpenAPI) + tokens (PAT / OAuth2) | |
| Admin setting | **Setting** (`scope, key, value jsonb`) | |
| `config.php` | **application.yml / env vars** | |
| MUC | **Cache** (Caffeine + Redis) | |
| Privacy provider | **PrivacyProvider** | |
| Data request | **DataSubjectRequest** | |
| Theme | **Theme/Branding** (tokens de diseno) | |
| User tour | **Guided tour / Onboarding** | |
| Dashboard (`my`) | **Dashboard / Home** | |
| Course overview | **Course overview (resumen por actividad)** | |
| Report builder | **Custom report builder** (fase posterior) | |

## 4. Flujos funcionales de extremo a extremo (referencia)

1. **Alta de curso**: admin/gestor crea `course` (categoria, formato, fechas) -> se crea su contexto (`context_course::instance`) -> bloques por defecto (`defaultblocks_*`) -> instancias de matricula por defecto (manual/guest/self) -> `rebuild_course_cache()`.
2. **Matricula**: `enrol_plugin::enrol_user($instance, $userid, $roleid, $timestart, $timeend)` inserta `user_enrolments`, asigna rol en el contexto del curso, dispara `\core\event\user_enrolment_created`, observers (grupos auto, mensaje de bienvenida).
3. **Consumo**: alumno -> `require_login($course)` -> `get_fast_modinfo()` -> filtra por `availability` y permisos -> marca finalizacion -> `completion_info::update_state()` -> puede desbloquear otra actividad y la finalizacion de curso (`completion_regular_task`).
4. **Evaluacion**: actividad envia nota via `<mod>_grade_item_update()` / `grade_update('mod/quiz', ...)` -> `grade_grades.rawgrade` -> regrade agrega a `finalgrade` por categorias -> libro de calificaciones / `grade/export`.
5. **Cierre**: curso `enddate` -> `hide_ended_courses_task`, bloqueo de contexto (`context.locked`), retencion/borrado por `tool_dataprivacy`.

## 5. Complejidad por area (prioridad de replica sugerida)

| Prioridad | Area | Por que |
|---|---|---|
| MVP | usuarios + auth, categorias/cursos/secciones/actividades, matricula manual/self/cohorte, roles basicos, `page`/`url`/`resource`/`label`, tareas (assign), foro, cuestionarios simples, libro de notas basico, calendario, notificaciones, dashboard, backup minimo | ciclo completo ensenanza-evaluacion |
| Fase 2 | grupos/agrupaciones, finalizacion y restricciones, banco de preguntas versionado, rubricas, insignias, informes, SCORM/H5P/LTI, BBB, mensajeria | diferenciadores |
| Fase 3 | competencias, analitica/prediccion, report builder, IA, pagos, portafolio, workshop, lesson, wiki, glossary, database | largo plazo |
| Evitar | MNet, `mod_data`/`wiki` legado, 7 informes de calificacion distintos (`grade/report/*`) en el MVP, bloques genericos por pagina, `role_allow_*` complejo | alto coste/bajo uso |

## Lecciones para la nueva plataforma

- **Fijar el lenguaje ubicuo desde el dia 1** con este glosario (Course/CourseRun, Section, Activity, Enrollment, Scope, Gradebook...) para evitar las ambiguedades de Moodle ("module" = actividad, "course module" vs "section", "enrol" vs "role", "context", "block").
- **Separar Enrollment de Role**: en Moodle matricula (`user_enrolments`) y rol (`role_assignments`) son tablas separadas unidas por `component='enrol_x'/itemid`; para el MVP basta `enrollment(user, run, role, status, starts_at, ends_at)` + roles de plataforma/categoria aparte, manteniendo la puerta abierta a roles por scope.
- **Actividad como supertipo + plugin por tipo**: replicar el contrato de actividad de Moodle (`FEATURE_*`: soporta grupos, finalizacion, calificacion, backup, ...) como interfaz `ActivityType` con capacidades declarativas; ver [[moodle-actividades-contrato-core]].
- **Una sola fuente de verdad de la nota**: la actividad escribe `rawGrade`, el gradebook calcula `finalGrade`; mantener esa separacion y los flags (`overridden`, `excluded`, `hidden`, `locked`) pero en un servicio con eventos (`GradeChanged`).
- **Finalizacion y restricciones como reglas declarativas JSON** evaluadas por un motor puro (sin SQL), con cache por usuario/curso; Moodle prueba que el arbol AND/OR/NOT sobre fecha/nota/grupo/finalizacion cubre el 95 % de casos.
- **Decidir pronto multi-tenancy y catalogo vs edicion**: Moodle no los modela y se resuelve con restauraciones y sitios separados; si la plataforma sera SaaS multi-institucion, incluir `tenant_id` y `CourseRun`.
- **Mapear Moodle -> API REST**: cada concepto de la seccion 2 se convierte en un recurso (`/courses`, `/courses/{id}/sections`, `/activities`, `/enrollments`, `/gradebook/...`) y una pantalla en Next.js; los 4 grandes grupos de [[moodle-modelo-datos-catalogo]] son los bounded contexts de Spring Modulith (Identity & Access, Learning Content, Assessment & Grading, Engagement & Operations).
- **Documentar equivalencias** en el codigo (`@Glossary("course_modules")`) o en el vault para facilitar migraciones desde Moodle (importadores de `.mbz`, `core_course_get_courses`, `core_enrol_*`, ver [[moodle-webservices-api-externa]] y [[moodle-backup-restore-copia-cursos]]).

## Rutas clave en el codigo

- `lib/accesslib.php` (contextos, `CAP_*`, `RISK_*`), `lib/enrollib.php` (`ENROL_*`, `enrol_plugin`, `enrol_get_*`), `lib/grouplib.php` (`NOGROUPS/SEPARATEGROUPS/VISIBLEGROUPS`)
- `lib/completionlib.php` (`COMPLETION_*`, `completion_info`), `availability/` (`info`, `condition/*`)
- `lib/gradelib.php`, `lib/grade/constants.php` (`GRADE_TYPE_*`, `GRADE_AGGREGATE_*`), `grade/`
- `lib/moodlelib.php` (`FEATURE_*` desde L434, `FEATURE_MOD_PURPOSE` L486, `MOD_PURPOSE_*` L488-506, `plugin_supports`), `course/lib.php`, `lib/modinfolib.php` (`cm_info`, `section_info`, `course_modinfo`)
- `course/format/{topics,weeks,social,singleactivity}`, `mod/*/lib.php` (hooks `<mod>_add_instance`, `_update_instance`, `_delete_instance`, `_supports`)
- `lib/db/install.xml` (todas las tablas citadas), `*/db/access.php` (capacidades), `lib/db/install.php` (`create_role()` de los roles por defecto: `manager`, `coursecreator`, `editingteacher`, `teacher`, `student`, `guest`, `user`, `frontpage`)
- `version.php` (por plugin) para el catalogo de plugins; `admin/tool/dataprivacy`, `admin/tool/policy`
