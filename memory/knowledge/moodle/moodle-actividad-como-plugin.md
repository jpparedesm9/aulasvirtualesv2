---
tipo: conocimiento
estado: vigente
fecha: 2026-10-06
tags: [moodle, moodle5, arquitectura, plugins, spring-boot, nextjs, actividades]
---

# Propuesta: "actividad como plugin" para la nueva plataforma (Spring Boot + PostgreSQL + Next.js)

Parte de [[moodle-00-mapa]]. Síntesis de lo aprendido en [[moodle-actividades-contrato-core]] (contrato `mod_xxx`), [[moodle-mod-forum]], [[moodle-mod-colaboracion-aprendizaje]], [[moodle-mod-recursos-contenido]] y [[moodle-mod-contenido-interactivo-externo]]. El orden de implementación está en [[moodle-priorizacion-actividades]]. Arquitectura general de Moodle: [[moodle-arquitectura-core]].

> [!info] Qué copiamos y qué no
> Moodle resuelve el polimorfismo por **convención de nombres de funciones PHP** (`mod_forum_core_calendar_provide_event_action`, `forum_supports`, `forum_add_instance`) y descubre plugins escaneando directorios (`core_component::get_plugin_list('mod')`). Funciona, pero es invisible para el compilador, imposible de tipar y sin versionado de contrato. Copiamos **la lista de responsabilidades** (supports, ciclo de vida, calendario, finalización, calificación, backup, privacidad, búsqueda) y la reemplazamos por una **interfaz explícita + manifiesto declarativo + esquemas JSON**.

## 1. Responsabilidades observadas en un `mod_xxx` (checklist de requisitos)

| Responsabilidad en Moodle | Función/archivo | En la nueva plataforma |
|---|---|---|
| Declarar capacidades | `xxx_supports(FEATURE_*)` | `ActivityManifest.features` |
| CRUD de instancia | `xxx_add/update/delete_instance` | `ActivityType.create/update/delete` |
| Formulario de configuración | `mod_form.php` | `configSchema` (JSON Schema) -> formulario auto-generado en Next.js |
| Vista del estudiante / docente | `view.php`, `renderer.php` | Micro-frontend/ componente React registrado por `type` |
| Autorización | `db/access.php` | `permissions[]` del manifiesto |
| Eventos | `classes/event/*` | `DomainEvent` tipados en `events[]` |
| Finalización | `custom_completion.php` | `CompletionRule[]` |
| Fechas / calendario | `dates.php`, `core_calendar_*` | `CalendarContributor` + `ActivityDates` |
| Calificación | `xxx_grade_item_update`, `xxx_update_grades` | `GradeContributor` (grade items) |
| Tareas programadas | `db/tasks.php` | `ScheduledJob` (Spring `@Scheduled`/Quartz) |
| Notificaciones | `db/messages.php` | `NotificationTemplate[]` |
| Backup/copia | `backup/moodle2` | `exportContent/importContent` JSON |
| GDPR | `classes/privacy/provider.php` | `PersonalDataExporter/Eraser` |
| Búsqueda | `classes/search/` | `Searchable` -> índice (PostgreSQL FTS / OpenSearch) |
| Ficheros | `xxx_pluginfile`, áreas de `files` | `FileArea` declaradas en manifiesto |

## 2. Diseño de dominio (PostgreSQL)

Tabla genérica + extensión tipada por `jsonb`, con **tablas propias solo cuando hay volumen o consultas relacionales** (foro, intentos, respuestas):

```sql
CREATE TABLE activity (
  id              uuid PRIMARY KEY,
  course_id       uuid NOT NULL REFERENCES course(id),
  section_id      uuid NOT NULL REFERENCES course_node(id),   -- árbol: sección/subsección
  type            text NOT NULL,                              -- 'forum','choice','page','scorm',...
  type_version    int  NOT NULL,                              -- versión del esquema de config
  name            text NOT NULL,
  intro_html      text,
  config          jsonb NOT NULL DEFAULT '{}',                -- validado por configSchema del tipo
  content         jsonb,                                      -- contenido (páginas, ítems, plantilla)
  visible         boolean NOT NULL DEFAULT true,
  group_mode      smallint NOT NULL DEFAULT 0,                -- 0 none, 1 separate, 2 visible
  availability    jsonb,                                      -- restricciones (fecha, grupo, nota, completion)
  completion_mode smallint NOT NULL DEFAULT 0,                -- 0 off, 1 manual, 2 auto
  completion_rules jsonb,                                     -- [{"rule":"posts","min":2},...]
  completion_expected timestamptz,
  opens_at timestamptz, closes_at timestamptz,                -- ventana común
  position int NOT NULL, created_at timestamptz, updated_at timestamptz, revision int NOT NULL DEFAULT 1
);
CREATE INDEX activity_config_gin ON activity USING gin (config);

CREATE TABLE activity_completion (
  activity_id uuid, user_id uuid, state smallint, source text,    -- 'view','rule','manual','override'
  updated_at timestamptz, PRIMARY KEY (activity_id, user_id));

CREATE TABLE activity_attempt (               -- intentos genéricos (quiz/scorm/h5p/lesson/lti)
  id uuid PRIMARY KEY, activity_id uuid, user_id uuid, number int,
  raw_score numeric, max_score numeric, scaled numeric, duration_s int,
  state text, data jsonb, started_at timestamptz, finished_at timestamptz);

CREATE TABLE domain_event_outbox (id bigserial, type text, aggregate_id uuid, payload jsonb, occurred_at timestamptz, published_at timestamptz);
```

Ventajas respecto a Moodle: FK reales (en lugar de `course_modules.module/instance`), `jsonb` en lugar de columnas serializadas/EAV (`data_content`, `feedback_value`, `*_options`), `revision` explícita (Moodle la usa en page/resource/folder para invalidar caches).

> [!warning] Cuándo NO usar `jsonb`
> Entidades con alto volumen y consultas por campo (posts de foro, respuestas, intentos, lecturas) deben ser **tablas relacionales** propias del plugin (`forum_post`, `forum_read_marker`...). El `jsonb` es para configuración y contenido definido por el docente.

## 3. Interfaz `ActivityType` (Spring Boot)

```java
public interface ActivityType {
    String type();                                   // "forum", "choice", ...
    ActivityManifest manifest();                     // metadatos + capacidades + esquemas

    // ciclo de vida
    ActivityInstance create(CreateCommand cmd, Actor actor);
    ActivityInstance update(UpdateCommand cmd, Actor actor);
    void delete(ActivityId id);                      // elimina datos de usuario del tipo
    ExportBundle exportContent(ActivityId id);       // equivale a backup/moodle2 y "duplicar"
    ActivityId importContent(ImportBundle b, CourseId target);

    // extensiones opcionales (default methods devuelven vacío)
    default List<CompletionRule> completionRules()           { return List.of(); }
    default Optional<GradeContributor> gradeContributor()    { return Optional.empty(); }
    default List<CalendarContribution> calendar(ActivityInstance a) { return List.of(); }
    default Optional<ActionProvider> pendingAction()         { return Optional.empty(); }   // = provide_event_action
    default List<ActivityDate> dates(ActivityInstance a, UserId u) { return List.of(); }  // = classes/dates.php
    default List<ScheduledJobSpec> jobs()                    { return List.of(); }
    default PersonalDataHandler privacy()                    { return PersonalDataHandler.NONE; }
    default Optional<SearchIndexer> searchIndexer()          { return Optional.empty(); }
    default Optional<ExternalLauncher> launcher()            { return Optional.empty(); }    // SCORM/H5P/LTI/BBB
}
```

Interfaces de apoyo:

```java
public interface CompletionRule {
    String id();                                                     // "posts", "submit", "endReached"
    JsonNode paramsSchema();                                         // validar completion_rules
    CompletionState evaluate(ActivityInstance a, UserId u, JsonNode params);
    String describe(JsonNode params, Locale l);                      // = get_custom_rule_descriptions
    int sortOrder();                                                 // = get_sort_order
}

public interface GradeContributor {
    List<GradeItemSpec> items(ActivityInstance a);                   // itemnumber, escala, máx, aprobación
    void onAttemptChanged(AttemptChanged e);                         // empuja nota a Gradebook
}

public interface ActionProvider {                                    // línea de tiempo
    Optional<PendingAction> forUser(ActivityInstance a, UserId u, Instant now);
}
```

### Registro (sustituto de `component_callback`)

```java
@Component
class ActivityTypeRegistry {
    private final Map<String, ActivityType> byType;
    ActivityTypeRegistry(List<ActivityType> beans) { // Spring inyecta todas las implementaciones
        this.byType = beans.stream().collect(toMap(ActivityType::type, identity(), (a,b)->{throw new IllegalStateException("tipo duplicado");}));
    }
    ActivityType require(String type) { ... }
}
```
- **Etapa 1 (MVP): plugins "built-in"** (módulos Maven/Gradle del mismo monolito, un paquete por tipo: `com.empresa.activities.forum`). Spring los detecta con `@Component`; las migraciones Flyway se versionan por plugin (`db/migration/forum/V1__init.sql`) usando `spring.flyway.locations` o un `PluginFlywayRunner`.
- **Etapa 2: plugins externos** vía `ServiceLoader`/JAR cargados con `URLClassLoader` o, más robusto, **servicios independientes** que implementan un contrato HTTP/gRPC (`/manifest`, `/launch`, `/events`) y se registran con el catálogo. LTI 1.3 es justo ese caso: la actividad "externa" ya habla un protocolo estándar.
- Un **manifiesto** versionado por tipo (`activity-type.json`) lo describe y se publica en `GET /api/activity-types`.

## 4. Manifiesto y esquema JSON (contenido/config)

```json
{
  "type": "choice",
  "version": 1,
  "displayName": { "es": "Consulta", "en": "Choice" },
  "purpose": "COMMUNICATION",
  "archetype": "ACTIVITY",
  "features": {
    "groups": true, "groupings": true, "intro": true,
    "completion": { "tracksViews": true, "rules": ["submit"] },
    "grading": false, "ratings": false, "comments": false,
    "backup": true, "externalLaunch": false, "mobile": true
  },
  "permissions": [
    { "key": "choice.view",      "scope": "ACTIVITY", "default": ["STUDENT","TEACHER"] },
    { "key": "choice.respond",   "scope": "ACTIVITY", "default": ["STUDENT"] },
    { "key": "choice.readResults","scope": "ACTIVITY", "default": ["TEACHER"] }
  ],
  "events": ["choice.answered", "choice.answerDeleted", "choice.viewed"],
  "configSchema": {
    "$schema": "https://json-schema.org/draft/2020-12/schema",
    "type": "object",
    "required": ["options"],
    "properties": {
      "showResults":   { "enum": ["NEVER","AFTER_ANSWER","AFTER_CLOSE","ALWAYS"], "default": "AFTER_ANSWER" },
      "publishNames":  { "type": "boolean", "default": false },
      "allowUpdate":   { "type": "boolean", "default": false },
      "allowMultiple": { "type": "boolean", "default": false },
      "limitAnswers":  { "type": "boolean", "default": false },
      "options": {
        "type": "array", "minItems": 2,
        "items": { "type": "object", "required": ["id","text"],
                   "properties": { "id": {"type":"string"}, "text": {"type":"string"}, "maxAnswers": {"type":"integer","minimum":1} } }
      }
    }
  },
  "uiSchema": { "options": { "ui:widget": "orderableList" } }
}
```

El `configSchema` se usa para: (1) **validación en Spring** (networknt `json-schema-validator`), (2) **render automático del formulario** en Next.js (`react-jsonschema-form` o generador propio, `uiSchema` para widgets), (3) generar OpenAPI y tipos TypeScript. Esto sustituye `mod_form.php` + `install.xml` de columnas de config. Los equivalentes en Moodle son las ~20-40 columnas de configuración de `forum`/`lesson`/`scorm`.

Ejemplo de **contenido** (`activity.content`) para `page`/`book`:
```json
{ "format": "html", "pages": [ { "id": "p1", "title": "Intro", "html": "<p>…</p>", "hidden": false, "children": [] } ] }
```

## 5. Eventos de dominio y suscriptores

Eventos con envelope común (inspirado en `core\event\base`: `contextid`, `userid`, `relateduserid`, `objectid`, `crud`, `edulevel`):

```java
public record DomainEvent(UUID id, String type, UUID activityId, UUID courseId,
                          UUID actorId, UUID relatedUserId, Instant at, JsonNode payload) {}
```
Catálogo mínimo común: `activity.created|updated|deleted|viewed`, `attempt.started|submitted|graded`, `post.created|deleted`, `response.submitted`, `grade.changed`, `completion.changed`.

Suscriptores (cada uno independiente, tolerante a re-entrega):
`CompletionService` (re-evalúa reglas del usuario), `GradeService` (aplica `GradeContributor`), `CalendarSyncListener`, `NotificationService`, `AuditLogProjector`, `AnalyticsProjector`, `SearchIndexer`.
Entrega: **transactional outbox** (`domain_event_outbox`) + `@Scheduled` publisher -> Spring `ApplicationEventPublisher` (monolito) o Kafka/RabbitMQ (futuro). Esto evita el patrón Moodle de observers síncronos que lanzan SQL pesado dentro de la petición.

## 6. Front-end (Next.js)

- `GET /api/activity-types` entrega manifiestos; el front mapea `type -> componente` mediante un **registry de componentes** cargados con `next/dynamic` (`ActivityView`, `ActivityEditor`, `ActivityReport`).
- Para actividades externas (SCORM/H5P/LTI), `ExternalLauncher.launch()` devuelve `{ mode: "iframe|window", url, sandbox, expiresAt }`; el front monta un `<iframe sandbox>` en un **origen separado**.
- Editor genérico: formulario de `configSchema`; editores propios solo para contenido rico (página, lección, plantillas).
- Contratos TypeScript generados desde OpenAPI (springdoc + openapi-typescript).

## 7. Mapa de decisión por actividad Moodle

| Actividad Moodle | Tipo de plugin | Persistencia | Notas |
|---|---|---|---|
| page, book, label, url, resource, folder | `content`/`resource` | `activity.content` + `file_asset` | Un solo tipo con subtipo |
| subsection | nodo de árbol | `course_node` | no es plugin |
| choice, feedback | `survey` | `activity_response` jsonb | un motor para ambas |
| forum | `forum` | tablas propias | volumen y relaciones |
| glossary, wiki, data | v3 | mixto | tablas + jsonb |
| h5pactivity, scorm | `interactive` | `activity_attempt` + `attempt_result` | iframes aislados |
| bigbluebuttonbn, lti | `external` | `activity.config` + `*_session` | webhooks / OIDC |
| quiz, assign, workshop | otros equipos | | usar mismos contratos |

## Lecciones para la nueva plataforma

- Definir primero la **interfaz y el manifiesto** (JSON Schema) y construir `choice` y `page` como plugins de referencia; si ejercitan completion, calendario, permisos y backup, el contrato está bien.
- Mantener las extensiones **opcionales con métodos `default`** para que añadir un tipo mínimo (label, url) cueste <100 líneas, tal como Moodle permite a `label` omitir casi todo.
- Versionar `type_version` y los esquemas desde el día 1; migrar `config`/`content` con `upgrade(fromVersion, JsonNode)` por tipo (equivalente a `db/upgrade.php`).
- Un único `GradeContributor` y `CompletionRule` por tipo evita lo que Moodle resolvió con convenciones dispersas (`xxx_grade_item_update`, `custom_completion`, columnas `completion*` repartidas por tablas).
- Todo lo que haga una actividad con efecto lateral (nota, completion, notificación, calendario) debe pasar por **eventos + outbox**, nunca llamadas directas entre plugins.
- Aislar ejecución de código/contenido de terceros (SCORM, H5P, LTI) en origen distinto, con CSP y `sandbox`; el backend firma lanzamientos y recibe tracking por endpoints autenticados.
- Exponer `exportContent/importContent` desde el primer plugin: sirve para duplicar actividad, importar curso y plantillas, y reduce el coste de un `backup/moodle2` (23 de 23 módulos de Moodle lo implementan).
- Evitar: tipos "mágicos" por enteros (`jumpto=-80`), `component/itemid` polimórficos sin FK, y duplicar columnas de fechas con nombres distintos por actividad (`timeopen`, `available`, `submissionstart`).

## Rutas clave en el código (Moodle, referencia)

- `lib/moodlelib.php` (`plugin_supports`, `component_callback`, `FEATURE_*`)
- `lib/classes/component.php` (`core_component::get_plugin_list`), `lib/classes/plugin_manager.php`
- `mod/choice/lib.php` y `mod/choice/db/access.php` (plugin pequeño de referencia), `mod/forum/lib.php` (plugin grande)
- `completion/classes/activity_custom_completion.php`, `lib/classes/activity_dates.php`, `lib/classes/event/base.php`
- `mod/data/db/subplugins.json`, `mod/workshop/db/subplugins.json`, `mod/lti/db/subplugins.json`, `mod/scorm/db/subplugins.json` (subplugins = plugins de plugin)
- `course/lib.php::duplicate_module` (copia por backup/restore), `mod/*/backup/moodle2/`
