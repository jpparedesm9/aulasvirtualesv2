---
tipo: conocimiento
estado: vigente
fecha: 2026-10-06
tags: [moodle, moodle5, profundo, historia, upgrading, roadmap, deprecacion]
actualizado: 2026-10-06
---

# Moodle 4.5 -> 5.0: historia, cambios arquitectónicos y dirección del proyecto

Parte del mapa [[moodle-00-mapa]]. Verificada contra la documentación oficial en [[moodle-profundo-notas-version-5x-roadmap]] (devdocs) el 2026-10-06. Relacionadas: [[moodle-profundo-pruebas-calidad]], [[moodle-bootstrap-routing-di]], [[moodle-eventos-hooks-tareas-cache]], [[moodle-ia-sms-comunicacion-pagos]], [[moodle-banco-preguntas]], [[moodle-curso-modelo-datos-y-formatos]], [[moodle-sintesis-nueva-plataforma]].

> [!info] Fuentes y grado de certeza
> - **[código]**: leído en `UPGRADING.md` (raíz, 2.873 líneas; secciones `5.0.10 ... 5.0, 4.5, ...`), en los 89 `UPGRADING.md` por componente y en el árbol 5.0.11. Fuente principal y fiable.
> - **[devdocs ruta]**: añadido el 2026-10-06 tras clonar `github.com/moodle/devdocs` (de donde se construye moodledev.io; commit `8c7b3847`). Las rutas son relativas a `devdocs_src/`. Sustituye a las marcas **[web]** y **[no verificado]** de la primera versión de esta nota (escrita cuando `moodledev.io`, `docs.moodle.org` y `support.openlms.net` estaban bloqueados por el proxy, error `EGRESS_BLOCKED`).
> - **[no verificado]**: lo que sigue sin comprobarse (ver [[moodle-profundo-notas-version-5x-roadmap]] sección 10). Los documentos de usuario `docs.moodle.org` y los foros de moodle.org siguen sin abrirse.
> - **Cuadro de correcciones** (resultado de la verificación): (1) el motor de rutas **no** es de 5.1: nace en **4.5** y 5.1 aporta `public/`; (2) PHPUnit es **11**, no 10.5; (3) hooks son de **4.3**, DI y reloj de **4.4**; (4) `gradepenalty` es de **5.0**; (5) SQLite y la jerarquía de curso (4.4) faltaban; (6) 5.0 ya es **fin de vida** (5-oct-2026).

## 1. Línea temporal y requisitos

| Hecho | Valor | Fuente |
|---|---|---|
| Versión estudiada | `5.0.11 (Build: 20261005)`, `$version = 2025041411.00`, rama `500`, `MATURITY_STABLE` | [código] `version.php` |
| Fecha de rama 5.0 | 14-abr-2025 (`2025041400` = "branching date") | [código] `version.php`; confirmada [devdocs data/versions.json] |
| Fin de soporte de 5.0 | Correcciones generales: 20-abr-2026; **seguridad: 5-oct-2026**. 5.0.11 (5-oct-2026) es el **último parche** (= `Build: 20261005`) | [devdocs general/releases.md; data/versions.json] |
| Se actualiza desde | `requires="4.2.3"` | [código] `admin/environment.xml` |
| PHP mínimo | 8.2.0 (`composer.json`: `"php": ">=8.2.0"`); CI usa 8.2 y 8.4 | [código] |
| BD soportadas | MariaDB 10.11, MySQL 8.4, PostgreSQL 14, MSSQL 14, Aurora MySQL 8.0 | [código] `admin/environment.xml` |
| Oracle | **Eliminado en 5.0** ("Oracle support has been removed in LMS"); también SQLite DML/DDL (MDL-84265) | [código] UPGRADING 5.0 core; [devdocs general/releases/5.0.md MDL-83172, MDL-84265] |
| Node | `>=22.11 <23` | [código] `package.json` |
| Bootstrap | **5** por primera vez en Boost (`theme_boost/bs4-compat` SCSS/JS como puente deprecado) | [código] UPGRADING `theme_boost`; **confirmado** [devdocs general/releases/5.0.md: MDL-75669 "Upgrade the Boost theme with Bootstrap 5.x", MDL-80519 capa de compatibilidad SCSS, MDL-84324 compatibilidad jQuery; guía `docs/guides/bs5migration/`] |

> [!note] Cadena de versiones
> **Confirmado [devdocs general/releases.md; policies/deprecation/index.md]**: Moodle 4.5 es LTS (la última 4.x, 7-oct-2024). La serie 5.x tiene cuatro versiones (5.0, 5.1, 5.2 y **5.3 LTS**, 5-oct-2026) y la 6.0 llega "justo después de la LTS 5.3". Mayores cada 6 meses (abril y octubre), parches cada 2 meses; las secciones `5.0.1 ... 5.0.10` de `UPGRADING.md` son parches con adiciones de API menores (la integración y el paso a producción son semanales, pero la publicación es bimensual) [devdocs general/development/process.md]. Detalle de soporte en [[moodle-profundo-notas-version-5x-roadmap]] sección 2.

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
| Calificaciones | Subsistema `gradepenalty` como **tipo de plugin** (`lib/classes/plugininfo/gradepenalty.php`, `grade/penalty/duedate`, `grade/classes/penalty_manager.php`): penalización por entrega tardía, con módulos soportados/habilitados. No hay entradas en `UPGRADING.md` 5.0 sobre su introducción; **confirmado como novedad de 5.0** [devdocs general/releases/5.0.md: MDL-80984 "Implement generic penalties in gradebook"] (versión `2025041400`, copyright Catalyst IT 2024) |
| Tests/herramientas | Mailpit en Behat, **PHPUnit 11** (`composer.json` `^11`, `composer.lock` 11.5.55; la doc dice 11.4 en 5.0.0 [devdocs general/development/tools/phpunit/index.md, MDL-83468]. La versión "10.5" de la primera redacción venía de la URL del XSD en `phpunit.xml.dist`), behat/gherkin 4.11, PhpSpreadsheet 4.0 |

## 5. Dirección arquitectónica del proyecto

### 5.1 Router REST (Slim) y la carpeta `public/`

- **Código**: existe `lib/classes/router/` (≈26 clases: `route_loader`, `route_resolver`, `request_validator`, `response_validator`, `error_handler`, `middleware/`, `schema/`, `apidocs.php`, `require_login.php`), atributo `#[route]` en 7 ficheros (`user/classes/route/api/preferences.php`, `lib/classes/route/api/templates.php`, controladores shim de curso y de "page not found"), y la entrada `r.php`. Prefijo `/api/rest/v2`. Documentado en [[moodle-bootstrap-routing-di]].
- **Cronología confirmada [devdocs]** (corrige la primera versión, que atribuía el motor de rutas a 5.1):

  | Versión | Hito | Fuente |
  |---|---|---|
  | **4.5** (oct-2024) | "Initial implementation of the Routing system" (MDL-81031); API de excepciones (MDL-81903); doc "Routing ... Since 4.5, MDL-81301" | [devdocs general/releases/4.5.md; docs/apis/subsystems/routing/index.md] |
  | **5.0** (abr-2025) | "Add support for routing of regular pages" (MDL-82565); hook `before_course_viewed` reemplaza `externservercourse.php` | [devdocs general/releases/5.0.md] |
  | **5.1** (oct-2025) | **Directorio `public/`** (MDL-83424); `$CFG->root`; el servidor web debe apuntar a `public/` y enviar lo no encontrado a `r.php`; URL cortas (`/s/...`, `/p/...`) | [devdocs docs/guides/restructure/index.md; routing/shortlinks.md] |
  | **5.2** (abr-2026) | Check de entorno "el *routing* está configurado" (MDL-87648) | [devdocs general/releases/5.2.md] |
  | **5.3** (oct-2026) | OAuth 2 para servicios web ruteados, tokens personales y `#[scopeset]` obligatorio por ruta (MDL-89710) | [devdocs docs/devupdate.md; routing/scopes.md] |

- **No existe `public/`** en el árbol 5.0.11 [código: `ls public` falla]: la raíz sigue siendo `dirroot`. Motivo oficial de `public/`: "mala práctica" tener `config.php`, `.git`, `vendor` y `node_modules` accesibles por web; "se cuestiona regularmente en las revisiones de seguridad de usuarios, partners y clientes"; abre la puerta a instalar software que no sea público [devdocs general/projects/directoryrestructure/index.md].
- Lectura: Moodle quiere pasar de "un PHP por URL" a **rutas declaradas con atributos, validación de entrada/salida con OpenAPI, middleware y *scopes***, para sustituir a medio plazo `lib/ajax/service.php` y las funciones externas. Su hoja de ruta de transformación técnica lo confirma ("Implement New Webservice Framework", "REST endpoints for User APIs / Course APIs", "OAuth2 authorisation layer") [devdocs general/community/roadmap/_roadmaps/tt_roadmap.png]. La guía de estilo REST oficial es un **objetivo**, no el estado de 5.0.11 [devdocs docs/guides/rest/style.md].

### 5.2 Inyección de dependencias (PHP-DI) y reloj PSR-20

- **Cronología confirmada [devdocs]**: hooks (PSR-14) desde **4.3** (MDL-74954); DI (PSR-11) y reloj PSR-20 desde **4.4** (MDL-80072, MDL-80838); hooks con atributos en 4.4 (MDL-81011); `\core\di::make()` e inyección por atributos PHP en **5.3** (MDL-89528) [devdocs docs/apis/core/{hooks,di,clock}/index.md; general/releases/4.4.md, 5.3.md]. En 5.0 solo se amplían.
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
| `mod_subsection` | Una "subsección" es una **actividad que contiene un `course_section` delegado**: anida contenido dentro de un tema. `version 2025041400`; tiene `mobileapp/` y `db/mobile.php` para apps < 4.5. **Confirmado**: secciones delegadas en 4.4 (MDL-80186), `mod_subsection` en core en 4.5 (MDL-81765), habilitado por defecto en 5.0 (MDL-82034), rediseño en 5.2 (se eliminan sus páginas) | [código] `mod/subsection/`; [devdocs general/releases/4.4.md, 4.5.md, 5.0.md, 5.2.md] |
| `mod_qbank` | Módulo (`FEATURE_PUBLISHES_QUESTIONS`, `FEATURE_USES_QUESTIONS`) que aloja los bancos de preguntas **compartidos y de curso** (y por tanto "contextos de módulo" para las categorías). **Confirmado**: MDL-71378 "Make shared question banks more manageable and usable", antes publicado como la versión experimental **4.6** (20-dic-2024) | [código] `mod/qbank/`; UPGRADING `core_question`; [devdocs general/releases/4.6.md, 5.0.md] |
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

### 5.7 Qué dice la hoja de ruta pública (verificado con devdocs)

Resumen; el detalle (tableros LMS Core, Tech Transformation y Marketplace, calendario y ventanas de soporte) está en [[moodle-profundo-notas-version-5x-roadmap]]:

- **Calendario**: mayores en abril y octubre; 5.1 (6-oct-2025), 5.2 (20-abr-2026), **5.3 LTS (5-oct-2026)**, después 6.0 (abril de 2027 por calendario general **[no verificado]**) [devdocs general/releases.md].
- **Soporte**: no LTS = 12 meses de correcciones + 18 de seguridad; LTS = 12 + 36. 5.0 terminó el 5-oct-2026 [devdocs data/versions.json].
- **Dirección**: LMS Core: *Now* = mejora visual de la página de curso, índice redimensionable, reescritura React del resumen de curso; *Next* = arrastrar y soltar, ajustes de curso/actividad, **LTI al núcleo**; *Later* = modernizar Tareas, Quiz y Foro, reutilización de contenido, Open Badges 3.0 [devdocs general/community/roadmap/_roadmaps/lms_roadmap.png]. Tech Transformation: OAuth 2 en REST, nuevo marco de servicios web, APIs REST de usuarios y cursos, revamp de Moodle Forms, separar componentes pesados del core [tt_roadmap.png].
- Lo que se confirmó de la búsqueda inicial: página "Course overview" (5.0), IA multiproveedor con informes de uso (5.0), SMS para notificaciones (5.0), mejoras de TinyMCE/accesibilidad y Bootstrap 5 (5.0) [devdocs general/releases/5.0.md].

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
8. **Oracle y SQLite fuera, PostgreSQL 14+ (5.0) y MariaDB/MySQL**: el mercado confirma elegir un único motor (PostgreSQL) y aprovechar características propias (JSONB, RLS, particionado). Además Moodle **sube el mínimo de PostgreSQL en cada versión** (14 -> 15 -> 16 -> 17 en 5.3) [devdocs general/releases/5.x.md]: fijar una política N y N-1.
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
| `devdocs_src/general/releases/*.md`, `devdocs_src/data/versions.json`, `devdocs_src/general/community/roadmap/` (en `.../scratchpad/`) | Verificación oficial (ver [[moodle-profundo-notas-version-5x-roadmap]]) |
