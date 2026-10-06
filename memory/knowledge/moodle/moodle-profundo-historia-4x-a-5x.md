---
tipo: conocimiento
estado: vigente
fecha: 2026-10-06
tags: [moodle, moodle5, profundo, historia, upgrading, roadmap, deprecacion]
---

# Moodle 4.5 -> 5.0: historia, cambios arquitectónicos y dirección del proyecto

Parte del mapa [[moodle-00-mapa]]. Relacionadas: [[moodle-profundo-pruebas-calidad]], [[moodle-bootstrap-routing-di]], [[moodle-eventos-hooks-tareas-cache]], [[moodle-ia-sms-comunicacion-pagos]], [[moodle-banco-preguntas]], [[moodle-curso-modelo-datos-y-formatos]], [[moodle-sintesis-nueva-plataforma]].

> [!info] Fuentes y grado de certeza
> - **[código]**: leído en `UPGRADING.md` (raíz, 2.873 líneas; secciones `5.0.10 ... 5.0, 4.5, ...`), en los 89 `UPGRADING.md` por componente y en el árbol 5.0.11. Es la fuente principal y fiable.
> - **[web]**: `moodledev.io`, `docs.moodle.org` y `support.openlms.net` estaban **bloqueados por el proxy de salida** (error `EGRESS_BLOCKED`). Solo se obtuvo el resumen de un buscador (citado abajo). Las URL oficiales relevantes (`https://moodledev.io/general/releases/5.0`, `https://docs.moodle.org/dev/Moodle_5.0_release_notes`, `https://docs.moodle.org/dev/Roadmap`) quedan como **pendientes de verificar**.
> - **[no verificado]**: inferencias del propio análisis.

## 1. Línea temporal y requisitos

| Hecho | Valor | Fuente |
|---|---|---|
| Versión estudiada | `5.0.11 (Build: 20261005)`, `$version = 2025041411.00`, rama `500`, `MATURITY_STABLE` | [código] `version.php` |
| Fecha de rama 5.0 | 14-abr-2025 (`2025041400` = "branching date") | [código] `version.php` |
| Se actualiza desde | `requires="4.2.3"` | [código] `admin/environment.xml` |
| PHP mínimo | 8.2.0 (`composer.json`: `"php": ">=8.2.0"`); CI usa 8.2 y 8.4 | [código] |
| BD soportadas | MariaDB 10.11, MySQL 8.4, PostgreSQL 14, MSSQL 14, Aurora MySQL 8.0 | [código] `admin/environment.xml` |
| Oracle | **Eliminado en 5.0** ("Oracle support has been removed in LMS") | [código] UPGRADING 5.0 core |
| Node | `>=22.11 <23` | [código] `package.json` |
| Bootstrap | **5** por primera vez en Boost (`theme_boost/bs4-compat` SCSS/JS como puente deprecado) | [código] UPGRADING `theme_boost`; [web] resumen de buscador: "Moodle 5.0 is the first version of Moodle to use Bootstrap 5" (fuentes devueltas: `support.openlms.net/hc/en-us/articles/25767173553180`, `eledia.de/en/neu-in-moodle-5/`) |

> [!note] Cadena de versiones
> Moodle 4.5 es LTS (la última 4.x) y 5.0 es la primera "5.x" de una nueva política de numeración **[web, no verificado en detalle]**. Las secciones `5.0.1 ... 5.0.10` de `UPGRADING.md` son parches con adiciones de API menores: Moodle publica versiones semanales/bimensuales con cambios de API incluso en ramas estables.

## 2. Qué se eliminó de core en 5.0 (todo [código])

| Eliminado | Destino / motivo | Impacto para quien migre datos |
|---|---|---|
| `mod_chat`, `mod_survey` (MDL-82457) | Salen del core; estilos se mueven a los plugins; quitados de `adminpresets`, `analytics`, `brickfield`, `tool_mobile` | Contenido legado hay que exportarlo o mantener plugin externo |
| Editor **Atto** y subplugins | Tiny (TinyMCE) es el único editor del core; Atto en el Directorio de plugins | Contenido HTML sigue siendo HTML estándar |
| `auth_cas` | Repo `moodlehq/moodle-auth_cas` | SSO CAS = plugin externo |
| MNet completo: `auth_mnet`, `enrol_mnet`, `mnetservice_enrol`, `block_mnet_hosts`; tipo `mnetservice` deprecado | "MNet has been deprecated for many years" | Federación entre sitios Moodle desaparece; ver [[moodle-interoperabilidad-lti-oauth-estandares]] |
| `portfolio_mahara` | Fuera del core | - |
| `mlbackend_php` | Reemplazado por `mlbackend_python` como procesador por defecto de analytics; **Analytics deshabilitado por defecto en instalaciones nuevas** | - |
| `tool_innodb` (conversión InnoDB) | MySQL moderno ya no lo necesita | - |
| Soporte `subplugins.php` | Solo `subplugins.json`, con nuevo objeto `subplugintypes` (rutas relativas al plugin) | Contrato de plugins cambia (ver [[moodle-profundo-ecosistema-plugins]]) |
| OpenSSL fallback en `\core\encryption` | Solo libsodium | - |
| MODE_HUB de backup | Código muerto del antiguo hub | - |
| `core_output_load_fontawesome_icon_map`, `core_grades_get_enrolled_users_for_search_widget`, `core_grades_get_groups_for_search_widget`, `report_insights_set_notuseful_prediction`, `report_insights_set_fixed_prediction` | Funciones externas retiradas: **la API externa también rompe compatibilidad** tras 2+ versiones deprecadas | Clientes móviles/terceros deben actualizar |
| Selector "Activity" de `block_site_main_menu` / `block_social_activities` | Se retira el chooser clásico | - |

## 3. Qué se deprecó (y por qué) en 5.0 [código]

| Área | Deprecación | Motivo/lectura |
|---|---|---|
| API externa de curso | `core_course_edit_module`, `core_course_edit_section`, `core_course_get_module`, `core_courseformat_create_module` -> `core_courseformat_update_course` / `core_courseformat_new_module` | Edición de curso unificada sobre el "reactive state" del editor |
| Formatos | Todos los módulos YUI de edición de curso "deprecated, must migrate before 6.0"; acciones GET de `course/view.php` y `course/mod.php` -> `course/format/update.php`; menús como arrays -> `action_menu_link` | Cierra el legado YUI y consolida el editor de curso en componentes reactive/Mustache |
| Moodle `externservercourse.php` | Reemplazado por hook `\core_course\hook\before_course_viewed` | Extensibilidad por hooks en lugar de ficheros mágicos |
| Calendar | `calendar_day_representation`, `calendar_time_representation`, `calendar_format_event_time`, `calendar_add_month/sub_month` -> clases `humandate`, `humantimeperiod`, `type_factory` | Modernización de salida |
| Question | `question_make_default_categories()`: **los contextos de curso/categoría/sistema ya no contienen categorías de preguntas** | Banco de preguntas pasa a vivir en el módulo `mod_qbank` (ver §5.5) |
| Quiz | `quiz_attempt::process_finish` dividido en `process_submit` + `process_grade_submission`; `mod_quiz_get_user_attempts` -> `mod_quiz_get_user_quiz_attempts` | Nuevos estados `NOT_STARTED` y `SUBMITTED`; "pre-creación" de intentos antes de `timeopen` (ajuste `precreateperiod`, tarea `precreate_attempts`). El WS antiguo oculta `NOT_STARTED` **para no romper la app móvil** |
| Renderer | `sr_text()` -> `visually_hidden_text()`; `imagecopybicubic` -> `imagecopyresampled` | Accesibilidad y PHP moderno |
| BD | `want_read_slave`, trait `moodle_read_slave_trait` -> `replica` | Terminología inclusiva (slave/master -> replica/primary) |
| Reportbuilder | `schedule::get_schedule_report_count` -> `report::get_report_row_count`; tabla `course_completion` -> `course_completions` | - |
| Enrol | Clases `enrol_self_enrol_form`/`enrol_guest_enrol_form` -> `enrol_*\form\enrol_form` | Namespaces y autoload |
| Auth DB | `ext_addslashes()` (queries externas ahora parametrizadas; ajuste `sybasequoting` eliminado) | Seguridad: SQL parametrizado (5.0.7) |
| Cambio de tipo de datos | `{user_preferences}.value` pasa de `CHAR` a `TEXT` -> usar `$DB->sql_compare_text()` en filtros | Preferencias más largas; consultas deben cambiar |

## 4. Qué se añadió (resumen funcional y técnico) [código]

| Área | Novedad 5.0.x |
|---|---|
| Hooks | `after_role_switched`, `after_cm_completion_updated`, `after_course_content_updated`, `before_course_viewed`, `after_user_enrolled` con `roleid`, 4 hooks en restore/copia de curso, `after_ai_action_settings_form_hook`; en 4.5 ya: `after_config`, `after_http_headers`, `extend_user_menu`, `extend_default_homepage`, `before_file_created/after_file_created`, `before_activitychooserbutton_exported`. Hay **73 ficheros** en `*/classes/hook/` y 19 `db/hooks.php` |
| Tareas largas | `stored_progress` con estado "pending" (`store_pending()`), `\core\output\task_indicator` (barra de progreso de tarea en segundo plano); `grade_regrade_final_grades(async: true)` -> tarea ad-hoc `core_course\task\regrade_final_grades` |
| Ficheros | `asynchronous_mimetype_upgrade_task` (actualiza mimetypes en segundo plano durante upgrade); `file_clear_draft_area()` |
| Seguridad/red | `core\ip_utils::normalize_internet_address()` (formatos de IP/dominio estrictos desde MDL-74289) |
| Cursos | Mejor `cm_info::get_instance_record()` con caché; `core_courseformat\base::invalidate_all_session_caches` |
| Informes | `date` aggregation, `groupconcat` con separador, `get_deprecated_tables()` en entidades (para no romper informes de terceros) |
| IA | `\core_ai\aimodel\base` (modelos predefinidos por proveedor), proveedor `openai` con `gptimage1`, `azureai`, `ollama` y placements `courseassist` y `editor` (en 5.0.7 `aiprovider_openai\aimodel\openai_image_base`) |
| SMS | Subsistema `core_sms` (nuevo en 4.5) + `gateway::truncate_message()` (5.0) |
| Calificaciones | Subsistema `gradepenalty` como **tipo de plugin** (`lib/classes/plugininfo/gradepenalty.php`, `grade/penalty/duedate`, `grade/classes/penalty_manager.php`): penalización por entrega tardía, con módulos soportados/habilitados. No hay entradas en `UPGRADING.md` 5.0 sobre su introducción; se infiere por el código (versión `2025041400`, copyright Catalyst IT 2024) [no verificado: release exacto] |
| Tests/herramientas | Mailpit en Behat, PHPUnit 10.5, behat/gherkin 4.11, PhpSpreadsheet 4.0 |

## 5. Dirección arquitectónica del proyecto

### 5.1 Router REST (Slim) y la carpeta `public/`

- **Código**: existe `lib/classes/router/` (≈26 clases: `route_loader`, `route_resolver`, `request_validator`, `response_validator`, `error_handler`, `middleware/`, `schema/`, `apidocs.php`, `require_login.php`), atributo `#[route]` en 7 ficheros (`user/classes/route/api/preferences.php`, `lib/classes/route/api/templates.php`, controladores shim de curso y de "page not found"), y la entrada `r.php`. Prefijo `/api/rest/v2`. Documentado en [[moodle-bootstrap-routing-di]].
- **No existe `public/`** en este árbol: la raíz sigue siendo `dirroot`. Según el resumen de buscador, el "URL routing engine" figura entre las novedades de **5.1** (octubre 2025) [web: Open LMS "Moodle 5.0 and 5.1 highlights", citado por el buscador; no verificado]. Es decir: 5.0 trae los cimientos (validación OpenAPI y router) y los primeros endpoints; 5.1 los despliega.
- Lectura: Moodle quiere pasar de "un PHP por URL" a **rutas declaradas con atributos, validación de entrada/salida con OpenAPI y middleware**, para sustituir a medio plazo `lib/ajax/service.php` y las funciones externas.

### 5.2 Inyección de dependencias (PHP-DI) y reloj PSR-20

- **Código**: `lib/classes/di.php` (`\core\di::get(...)`, contenedor `Psr\Container\ContainerInterface`), `lib/classes/hook/di_configuration.php`. UPGRADING 4.5: "All time-related code has been updated to the PSR-20 Clock interface ... use `\core\clock` dependency injection". Librería PHP-DI en `lib/php-di/` (`new \DI\ContainerBuilder`, autowiring activado, sin inyección por atributos); el contenedor se configura por el hook `di_configuration`. El router usa **Slim** (`lib/classes/router/route_loader.php` importa `Slim\App`). El `HookManager` implementa interfaces PSR-14 (`Psr\EventDispatcher\*`).
- Orientación: servicios inyectables y testeables en vez de `global $DB, $USER`.

### 5.3 Hooks (PSR-14) como mecanismo de extensión preferido

- **Código**: `lib/classes/hook/manager.php`, `discovery_agent.php`, `described_hook.php`, `stoppable_trait.php`; callbacks en `db/hooks.php`; deprecación de callbacks legados con `deprecated_callback_replacement`. Desde 5.0.4 el Hook Manager usa `localcache` en lugar de MUC (rendimiento).
- Se sustituyen: funciones `*_extend_navigation`, `before_standard_html_head`, `after_config`, `externservercourse.php`...

### 5.4 Autoload y componentes

- 4.5: autoload de clases legadas (`\cache_*` -> `\core_cache\*`, ~30 renombrados), autoload de filtros (`\filter_<x>\filter`), de clases de test (`\<componente>\tests\`), y el autoloader se registra antes en el bootstrap (`\core\component::register_autoloader`).
- Eliminación de `subplugins.php` en favor de JSON.

### 5.5 Módulos nuevos y refactor de dominio

| Elemento | Qué es | Evidencia |
|---|---|---|
| `mod_subsection` | Una "subsección" es una **actividad que contiene un `course_section` delegado**: anida contenido dentro de un tema. `version 2025041400`; tiene `mobileapp/` y `db/mobile.php` para apps < 4.5 | [código] `mod/subsection/`; hooks de curso `newModule`/`addModule` |
| `mod_qbank` | Módulo (`FEATURE_PUBLISHES_QUESTIONS`, `FEATURE_USES_QUESTIONS`) que aloja los bancos de preguntas **compartidos y de curso** (y por tanto "contextos de módulo" para las categorías) | [código] `mod/qbank/`; UPGRADING `core_question` (categorías ya no en contexto curso/sistema) |
| `qbank_*` | Plugins del banco: `qbank_managecategories`, `qbank_bulkmove`..., con filtros (`filter_invalid_values`, `restore_filtercondition`) | [código] UPGRADING 5.0.7 |
| `core_ai` + `aiprovider_*` + `aiplacement_*` | Subsistema de IA (acciones, proveedores, ubicaciones) | [código] `ai/` |
| `core_sms` + `smsgateway_*` | Pasarelas SMS | [código] `sms/` |
| `core_communication` + `communication_matrix` / `communication_customlink` | Salas externas ligadas a cursos/grupos | [código] `communication/provider/` |
| `core_reportbuilder` | Informes personalizables (sustituye a informes ad-hoc) | [código] `reportbuilder/` |
| `tool_mfa` | MFA con factores (SMS desde 5.0) | [código] `admin/tool/mfa/` |
| `gradepenalty_*` | Penalizaciones de calificación | ver §4 |
| MoodleNet | Compartir actividades: `share_activity()` eliminado, usar `share_resource()` | [código] UPGRADING |

### 5.6 Frontend

- Bootstrap 4 -> 5 (Boost), **eliminación de YUI** de la edición de cursos (migrar a "Reactive" antes de 6.0), plantillas Mustache y módulos AMD, TinyMCE como editor único, `core/toast` con soporte accesible, `collapsable_section` y `dropdown` reutilizables.
- Iconos: se retira el WS `core_output_load_fontawesome_icon_map` (reemplazado por `..._icon_system_map`).

### 5.7 Qué dice la hoja de ruta pública

> [!warning] No verificado
> No se pudo cargar `https://docs.moodle.org/dev/Roadmap` ni `https://moodledev.io/general/releases`. De los resultados de búsqueda (resumen del buscador, fuentes `support.openlms.net`, `eledia.de`, `moodle.org/mod/forum/discuss.php?d=467335` "Important changes in the upcoming Moodle 5.0") solo se confirma: nueva página "Course overview", soporte multi-proveedor de IA con informes de uso, SMS para notificaciones, mejoras de TinyMCE/accesibilidad y Bootstrap 5. Para el calendario exacto de 5.1/5.2/6.0 y las fechas de fin de soporte, consultar la web oficial cuando haya acceso.

## 6. Patrones que revelan la dirección

1. **Compatibilidad por capas, migración lenta**: casi cada cambio sigue "inicial deprecación -> deprecación final -> eliminación" con plazos de 2-4 versiones y notas por incidencia. Ejemplo: `mod_quiz_get_user_attempts` se mantiene sin cambios de comportamiento para la app móvil mientras aparece una función nueva.
2. **De procedural a OO con espacios de nombres, atributos y DI**: la mayoría de las entradas "Deprecated" apuntan a clases `\core\...` nuevas.
3. **Del servidor-HTML a "reactive" + API**: el editor de cursos se basa en un *state* JS (Reactive) con actualizaciones vía `core_courseformat_update_course` y `course/format/update.php`.
4. **Reducir el ámbito del core**: se sacan chat, survey, CAS, MNet, Mahara, Atto, `mlbackend_php`. Lo que no es esencial pasa al Directorio de plugins. Ver [[moodle-profundo-ecosistema-plugins]].
5. **Tareas largas asíncronas** (regrade, mimetype upgrade, pre-creación de intentos) y progreso persistente (`stored_progress`).
6. **Terminología y accesibilidad**: slave/master -> replica/primary; `sr_text` -> `visually_hidden_text`; `headinglevel` en `confirm()`.

## Lecciones para la nueva plataforma

1. **Empieza con las decisiones que Moodle tardó 20 años en tomar**: DI, reloj inyectable, hooks/eventos tipados, rutas declarativas con OpenAPI y componentes de UI reactivos. Todo el esfuerzo 4.4-5.1 de Moodle es pagar esa deuda.
2. **Ciclo de vida de API en tres etapas con fecha** (`since`, `deprecatedIn`, `removeIn`) y changelog por componente; mantener **versiones antiguas del contrato del móvil** mientras haya clientes (ejemplo `mod_quiz_get_user_attempts`).
3. **Nuevos estados necesarios en el dominio**: el quiz de Moodle añadió `NOT_STARTED` y `SUBMITTED` (pre-creación de intentos y separación entre "entregar" y "calificar"). Diseñar la máquina de estados de intento desde el principio con 5 estados (`NOT_STARTED`, `IN_PROGRESS`, `OVERDUE`, `SUBMITTED` (pendiente de calificar), `FINISHED`) y calificación asíncrona.
4. **Banco de preguntas como recurso de primera clase**: Moodle lo movió de "categorías colgando del contexto" a un módulo (`mod_qbank`) con versionado (`question_bank_entries.nextversion`, 5.0.5: evita reutilizar números de versión borrados). Modelar `question_bank` (curso o compartido), `question_entry`, `question_version` con contador de versión monotónico.
5. **Penalizaciones por entrega tardía como plugin de calificación** (`gradepenalty_duedate`): separar la regla de penalización del cálculo base de la nota; guardar nota bruta y penalización.
6. **Subsecciones** son una actividad que posee una sección: el modelo de curso admite árbol de profundidad limitada. En la nueva plataforma modelar `section.parent_section_id` o `module.type=subsection` desde el inicio.
7. **No migrar lo que Moodle quitó**: chat, survey, MNet, Atto, CAS, Mahara. Si los requisitos del cliente los necesitan, decidirlo explícitamente (ver [[moodle-priorizacion-actividades]]).
8. **Oracle fuera, PostgreSQL 14+ y MariaDB/MySQL**: el mercado confirma elegir un único motor (PostgreSQL) y aprovechar características propias (JSONB, RLS, particionado).
9. **Fechas/horas con zona horaria y reloj PSR-20**: `java.time.Clock` desde el día 1.
10. **IA y SMS como puertos con adaptadores** (`AiProvider`, `SmsGateway`), con registro de uso/costes y ajustes por acción y por modelo (así modela Moodle `core_ai`).

## Rutas clave en el código

| Ruta | Contenido |
|---|---|
| `UPGRADING.md` (raíz) | Historia consolidada 4.5 -> 5.0.10 |
| `*/UPGRADING.md` (89) | Notas por componente (`lib`, `mod/quiz`, `course/format`, `ai`, `sms`, `question`, `reportbuilder`...) |
| `version.php`, `admin/environment.xml`, `composer.json` | Versión, requisitos, dependencias |
| `lib/classes/router/`, `r.php`, `lib/classes/route/`, `user/classes/route/api/` | Router 5.0 |
| `lib/classes/di.php`, `lib/classes/hook/` | DI y hooks |
| `mod/subsection/`, `mod/qbank/`, `question/bank/` | Subsecciones y bancos |
| `ai/`, `sms/`, `communication/` | Subsistemas nuevos |
| `grade/penalty/duedate/`, `grade/classes/penalty_*.php`, `lib/classes/plugininfo/gradepenalty.php` | Penalizaciones |
| `lib/classes/deprecation.php`, `lib/classes/attribute/` | Deprecación por atributos |
