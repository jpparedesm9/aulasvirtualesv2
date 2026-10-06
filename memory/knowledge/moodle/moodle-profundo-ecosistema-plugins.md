---
tipo: conocimiento
estado: vigente
fecha: 2026-10-06
tags: [moodle, moodle5, profundo, plugins, ecosistema, plugin-manager, huecos-funcionales]
---

# Moodle 5.0 - Ecosistema de plugins y huecos que cubre la comunidad

Parte del mapa [[moodle-00-mapa]]. Relacionadas: [[moodle-arquitectura-core]], [[moodle-actividad-como-plugin]], [[moodle-admin-tools-catalogo]], [[moodle-priorizacion-actividades]], [[moodle-profundo-historia-4x-a-5x]], [[moodle-profundo-contrato-app-movil-api]], [[moodle-sintesis-nueva-plataforma]].

> [!info] Cómo se distingue lo verificado
> - **[código]**: leído en Moodle 5.0.11 (`lib/classes/plugin_manager.php`, `lib/classes/update/*`, `admin/tool/installaddon/`, `lib/classes/plugininfo/*`, listados de directorios).
> - **[web]**: dato obtenido de un resultado de búsqueda web, con su URL. `moodle.org`, `docs.moodle.org` y `moodledev.io` estaban **bloqueados** por el proxy (EGRESS_BLOCKED), así que **no se pudo abrir el Directorio de plugins ni sus estadísticas**; los datos [web] vienen de resúmenes del buscador sobre páginas de terceros y son indicativos.
> - **[conocimiento general, no verificado]**: lo que el analista conoce del ecosistema y no pudo contrastar aquí. Úsalo como hipótesis para validar con los clientes, no como cifra.

## 1. Cómo gestiona Moodle sus plugins (todo [código])

### 1.1 Tipos de plugin y descubrimiento

- **49 ficheros** en `lib/classes/plugininfo/` (`base`, `general`, `orphaned` y ~46 tipos: `mod`, `block`, `auth`, `enrol`, `format`, `theme`, `tool`, `report`, `local`, `qtype`, `qbehaviour`, `qformat`, `qbank`, `repository`, `filter`, `editor`, `gradeexport/import/report`, `gradingform`, `gradepenalty`, `message`, `profilefield`, `portfolio`, `plagiarism`, `paygw`, `availability`, `customfield`, `dataformat`, `contenttype`, `media`, `fileconverter`, `antivirus`, `search`, `cachestore`, `cachelock`, `calendartype`, `communication`, `smsgateway`, `aiprovider`, `aiplacement`, `mlbackend`, `webservice`, `h5plib`, `mnetservice` (deprecado), `coursereport`...). Cada una extiende `\core\plugininfo\base`.
- **398 plugins con `version.php`** en el árbol (conteo propio por carpeta de primer nivel, incluye subplugins como `assignsubmission_*` o `quizaccess_*`): `mod` 83, `question` 56, `admin` 56, `blocks` 42, `lib` 29, `repository` 21, `report` 20, `grade` 17, `filter` 13, `enrol` 13, `auth` 10.
- `core_component` (`lib/classes/component.php`) descubre rutas de tipos desde disco y las cachea (`plugintypes`, `deprecatedplugintypes`, `deletedplugintypes`). **`local/`** es el tipo "cajón de sastre" para personalizaciones y plugins sin tipo propio. Los subplugins se declaran en `db/subplugins.json` del plugin padre (el formato `subplugins.php` se **eliminó en 5.0**, que además añade `subplugintypes` con rutas relativas al plugin).
- Estado en BD: tabla `config_plugins` (`plugin='mod_forum'`, `name='version'`) más `config`. `core_plugin_manager::PLUGIN_STATUS_*`: `nodb`, `uptodate`, `new`, `upgrade`, `delete`, `downgrade`, `missing`. Origen: `PLUGIN_SOURCE_STANDARD` (`std`) o `PLUGIN_SOURCE_EXTENSION` (`ext`), según `standard_plugins_list()` (lista de plugins del core por versión); `get_deleted_plugins()` conoce los plugins que el core eliminó (p. ej. Atto, chat).

### 1.2 `version.php`: el manifiesto

| Campo | Significado (código) |
|---|---|
| `$plugin->component` | `tipo_nombre` (diagnóstico y verificación) |
| `$plugin->version` | `YYYYMMDDXX`; dispara upgrade si es mayor que la de BD; **no permite downgrade** (`PLUGIN_STATUS_DOWNGRADE`) |
| `$plugin->requires` | Versión mínima de core (`2025040800` para 5.0) |
| `$plugin->supported` | `[min, max]` de ramas de Moodle **explícitamente soportadas** (p. ej. `[500, 502]`); `VERSION_SUPPORTED/NOT_SUPPORTED/NO_SUPPORTS` |
| `$plugin->incompatible` | Primera rama de Moodle **no compatible**; prima sobre `requires` |
| `$plugin->maturity` | `MATURITY_ALPHA/BETA/RC/STABLE`; el administrador fija el mínimo aceptable en `updateminmaturity` (por defecto STABLE) |
| `$plugin->release` | Texto humano (`1.2.3`) |
| `$plugin->dependencies` | `['tool_lp' => 2025040800]`: versión mínima de otros plugins; `are_dependencies_satisfied()` y `missing_dependencies()` |

Ejemplos reales: `admin/tool/lpimportcsv/version.php` -> `dependencies = ['tool_lp' => 2025040800]`; `tool_moodlenet` -> `MATURITY_ALPHA`; todos los proveedores de IA -> `MATURITY_STABLE`.

`core_plugin_manager::resolve_requirements()` (línea ~830) devuelve estados `REQUIREMENT_STATUS_OK/OUTDATED/MISSING/NEWER`; `check_explicitly_supported()` valida que `supported` sea un array de 2 enteros (`err_supported_syntax`); `all_plugins_ok()` bloquea la actualización del core si algún plugin instalado no es compatible. `is_directory_removable()`, `can_uninstall_plugin()`, `uninstall_plugin()`, `cancel_plugin_installation()/upgrade()`, `archive_plugin_version()` (copia de la versión previa) y `list_restorable_archives()` dan el ciclo de vida completo.

### 1.3 Instalación

| Vía | Componente | Detalle |
|---|---|---|
| Subir ZIP | `admin/tool/installaddon` (`classes/installer.php`, `installfromzip_form.php`) | Extrae `version.php` del ZIP **sin ejecutarlo** (regex), detecta el componente, valida con `core\update\validator` (estructura de carpeta raíz, `version.php` con `component`/`version`/`requires`, idioma, destino escribible). Requiere que la raíz del tipo de plugin sea escribible (`is_plugintype_writable`) |
| Desde el Directorio | `handle_remote_request()` (el sitio recibe `installaddonrequest` desde `moodle.org/plugins` con datos del plugin) y `core\update\remote_info`, `code_manager`, `plugin_manager::install_plugins()` | El sitio puede enviar nombre/URL/versión mayor a la web del directorio (`should_send_site_info`) para ofrecer solo versiones compatibles. **Marketplace**: `tool_installaddon_marketplace` (enlace en admin) |
| Actualización "one-click" | `plugin_manager::available_updates()`, `load_available_updates_for_plugin()` | Descarga el ZIP (`get_remote_plugin_zip($url, $md5)` con **verificación MD5**), lo desempaqueta y lanza el upgrade |
| A mano | Copiar la carpeta bajo la raíz del tipo y visitar `admin/index.php` | Flujo clásico |
| Desactivar la instalación web | `$CFG->disableupdateautodeploy = true` (se comprueba en 6 puntos de `plugin_manager`) | Recomendado en producción |

### 1.4 Notificación de actualizaciones (`available_update_checker`)

`core\update\checker` (`lib/classes/update/checker.php`):

- Cron diario con *offset* fijo por sitio; pide a **`https://download.moodle.org/api/1.3/updates.php`** (`api::APIROOT = https://download.moodle.org/api`, `APIVER = 1.3`) con parámetros `format=json`, `version`, `branch`, `plugins=<componente>@<versión>,...` y un `ticket` (para ETags/caché). Se **envía la lista de plugins instalados** a moodle.org.
- Respuesta `updates` por plugin (`version`, `release`, `maturity`, `url`, `download`, `downloadmd5`, `requires`...). `compare_responses()` detecta novedades y `cron_notifications()` avisa a administradores por mensaje (configurables: `updateautocheck`, `updateminmaturity`, `updatenotifybuilds`; `$CFG->disableupdatenotifications` lo apaga).
- `core\update\api` (cliente de `download.moodle.org/api`) ofrece `get_plugin_info($component, $version)` con la información del Directorio.

> [!note] Acoplamiento a moodle.org
> El ecosistema depende de un servicio central (Directorio, `download.moodle.org`) que da identidad, revisión y compatibilidad. Para una plataforma nueva, ese rol es el de un **marketplace/registro de extensiones**.

### 1.5 Revisión de calidad en el Directorio

- `CONTRIBUTING.md` (repo): los plugins se registran en `https://moodle.org/plugins/`, se requiere repositorio público y **revisión previa a su publicación** [código].
- Criterios de revisión: existe la página "Plugin Review Criteria" (`https://docs.moodle.org/401/en/Plugin_Review_Criteria`) [web: solo aparece como resultado de búsqueda, no se abrió].
- Las "plugin directory stats" (descargas, nº de sitios) se publican por año/bimestre [web: resumen de `lambdasolutions.net` en la búsqueda]; el Directorio contiene "más de 1.700 plugins" [web: mismo resumen, cifra no verificada contra moodle.org y probablemente subestimada para 2026].

## 2. Qué NO está en el core 5.0 [código]

Verificado con `ls` de los directorios del core:

| Dominio | Qué incluye el core | Qué falta (cubierto por plugins) |
|---|---|---|
| Actividades (`mod/`, 23) | assign, bigbluebuttonbn, book, choice, data, feedback, folder, forum, glossary, h5pactivity, imscp, label, lesson, lti, page, qbank, quiz, resource, scorm, subsection, url, wiki, workshop | certificados, asistencia, cuestionario de encuesta avanzado, checklist, agendamiento de citas, elección de grupo, Zoom, juegos |
| Formatos de curso | `topics`, `weeks`, `social`, `singleactivity` | tiles, grid, onetopic, collapsed topics, flexible sections... |
| Temas | `boost`, `classic` | Boost Union, Snap, Remui, Edly... |
| Informes | `log`, `loglive`, `outline`, `participation`, `progress`, `stats`, `competency`, `insights`... + **Report builder** (`reportbuilder/`, informes personalizados con fuentes de datos) | Configurable Reports (SQL), dashboards de analítica avanzada |
| Pagos | `payment/gateway`: **solo `paypal`** (pasarela `paygw_paypal`) + `enrol_fee`, `enrol_paypal` | Stripe, Redsys, MercadoPago... |
| Condiciones de disponibilidad | `completion`, `date`, `grade`, `group`, `grouping`, `profile` | condiciones por cohorte, por intentos, por insignia |
| Gamificación | Insignias (`badges/`), finalización, competencias | Niveles/XP, tablas de clasificación |
| Matrícula | manual, self, guest, cohort, meta, database, ldap, flatfile, imsenterprise, lti, fee, paypal, category | integración con SIS específicos |
| Autenticación | email, manual, ldap, oauth2, shibboleth, lti, none, nologin, webservice | SAML2 (el plugin más usado), CAS (sacado en 5.0), OIDC |
| Editor | TinyMCE (`editor_tiny`), textarea | - |

## 3. Plugins de terceros más usados y qué huecos revelan

> [!warning] Calidad de los datos
> No pude abrir moodle.org. La columna "Evidencia" distingue: **[web]** (resultado de búsqueda con URL), **[CG]** (conocimiento general del analista, sin verificar en esta sesión). Los nombres de plugin y su finalidad son conocimiento común del ecosistema; las cifras solo se dan donde hay [web].

### 3.1 Datos de uso con fuente [web]

Fuente: **KB1045 "Popular Moodle Plugins and Extensions at VCC"** (Vancouver Community College): `https://vcc.teamdynamix.com/TDClient/50/Portal/KB/Article/933/KB1045-Popular-Moodle-Plugins-and-Extensions-at-VCC`, leída vía resumen del buscador (cifras a abril de 2026 y octubre de 2025). Es **un solo sitio institucional**, no el ecosistema global:

| Plugin | Uso en ese sitio |
|---|---|
| H5P Interactive Content (en core desde 3.9) | > 51.000 cursos |
| Kaltura Video Resource | > 50.000 cursos |
| Sharing Cart | > 20.600 cursos |
| Latest Announcements | > 19.000 cursos |
| **Questionnaire** | **15.323 cursos** |
| **Attendance** | **4.784 cursos** (abr-2026), > 4.200 (oct-2025) |
| Otros citados: Poodll Audio Recorder, Kaltura Media Assignment, Quickmail, Game, Completion Progress, Scheduler, Lightbox Gallery, Upcoming Events, Latest badges | sin cifra |

Fuente adicional: **Lambda Solutions - "the 20 must have moodle modules"** (`https://www.lambdasolutions.net/en/blog/the-20-must-have-moodle-modules`) y "top moodle plugins of 2015" (`https://www.lambdasolutions.net/en/blog/top-moodle-plugins-of-2015`) [web, solo títulos/URL en la búsqueda; contenido no abierto]. Indican que el interés de la comunidad por certificados, asistencia, informes y vídeo es estable desde hace una década.

### 3.2 Catálogo funcional y señal de requisito (hipótesis a validar)

Leyenda de la columna "¿Debería entrar en el alcance?": **Sí (núcleo)** = requisito casi universal que Moodle solo cubre con plugin; **Sí (fase 2)**; **Integración** = mejor conectar que construir; **Opcional**.

| Necesidad | Plugin(s) conocido(s) | Evidencia | Hueco del core | ¿Alcance de la nueva plataforma? |
|---|---|---|---|---|
| **Certificados de finalización/curso** | `mod_customcert` (Mdjnelson), `mod_iomadcertificate`, `mod_certificate` (legado) | [CG]; también aparece en la lista de Lambda [web, no abierta] | El core solo emite **insignias** (Open Badges), no PDF certificados con plantilla, QR de verificación, caducidad | **Sí (núcleo)**: generación de PDF desde plantillas, verificación pública por código/QR, emisión automática al completar |
| **Asistencia** | `mod_attendance` | [web] 4.784 cursos en VCC | No hay registro de sesiones/asistencia (presencial/virtual) con estados y estadísticas | **Sí (núcleo)**: sesiones, estados configurables (Presente/Tarde/Ausente/Excusado), reporte por estudiante, integración con calificación |
| **Encuestas con lógica** | `mod_questionnaire` | [web] 15.323 cursos en VCC | `mod_feedback` es limitado (sin ramificación avanzada ni respuesta parcial en el modelo del core) | **Sí (fase 2)**: motor de encuestas con ramificación; reutilizar el motor de preguntas |
| **Videoconferencia** | `mod_bigbluebuttonbn` (**ya en core**), `mod_zoom`, `mod_teams` / `mod_msteams`, Jitsi | BBB: [código]; Zoom/Teams: [CG] | BBB en core con 10 funciones móviles; Zoom/Teams requieren plugin y OAuth | **Integración**: puerto `MeetingProvider` (BBB, Zoom, Teams, Meet, Jitsi), con grabaciones y asistencia automática |
| **Gestión de vídeo** | Kaltura (plugins varios), Vimeo/YouTube filters, `mod_poodll*` | [web] Kaltura > 50.000 cursos en VCC | Repositorios YouTube/Wikimedia y filtros `mediaplugin`, sin plataforma de vídeo gestionada | **Integración** (S3 + transcodificación, proveedores externos) |
| **Checklist / progreso** | `mod_checklist`, `block_completion_progress` (aparece en [web] VCC) | [web]/[CG] | Finalización de actividad existe, pero no checklists de tareas personales ni barras de progreso por bloque | **Sí (fase 2)**: checklists y widget de progreso |
| **Elección de grupo** | `mod_choicegroup`, `mod_groupselect` | [CG] | `mod_choice` es solo opción simple; no inscribe en grupos con cupos | **Sí (fase 2)**: autoinscripción en grupos con cupos y plazos |
| **Agendamiento** | `mod_scheduler` | [web] listado en VCC | No hay reservas de citas/tutorías | **Opcional / fase 3** |
| **Gamificación** | `block_xp` (Level up!), `block_stash`, `mod_game`, `block_ludilearn`, `local_gamification` | [CG]; `mod_game` aparece en [web] VCC | Solo insignias y finalización; sin puntos, niveles, clasificación | **Opcional**: modelo de eventos que permita una capa de gamificación (puntos por evento) sin hardcodearla |
| **Tiempo de dedicación** | `block_dedication`, `report_engagement` | [CG] | `report_log`/`stats` no calculan "tiempo en curso" | **Sí (fase 2)**: sesiones de actividad y tiempo estimado (con cautela de privacidad) |
| **Fusión/copia masiva de cursos** | `local_course_merge` (Course Merge), `tool_coursearchiver`, `tool_uploadcourse` (core) | [CG] | Backup/restore y `enrol_meta`; no hay fusión de cursos ni reasignación | **Sí (fase 2)**: fusión de secciones/matrículas/notas, archivado programado de cursos viejos |
| **Informes SQL ad-hoc** | `block_configurable_reports`, `report_customsql` (ad-hoc database queries) | [CG] | Report builder cubre mucho, pero sin SQL libre | **Sí**: informes con constructor + un modo avanzado **seguro** (vistas SQL de solo lectura, row-level security) |
| **Formatos de curso visuales** | `format_tiles`, `format_grid`, `format_onetopic`, `format_collapsedtopics`, `format_flexsections` (subsecciones multinivel) | [CG]; `mod_subsection` en core 5.0 [código] | Solo `topics/weeks/social/singleactivity` | **Sí (núcleo)**: modelo de curso por secciones con layouts de presentación intercambiables (tarjetas, pestañas, acordeón) y subsecciones |
| **Temas de marca** | **Moodle Boost Union**, Snap, Fordson, Remui, Adaptable, Moove | [CG] | `classic` y `boost` con ajustes limitados | **Sí (núcleo)**: *theming* como configuración (logo, colores, fuentes, tokens CSS) por tenant, sin código |
| **Mensajería/Notificación externa** | WhatsApp, Slack, Teams (`message_*`) | [CG] | `message_airnotifier`, `message_email`, `message_popup`; SMS vía `core_sms` | **Integración**: canales como adaptadores |
| **Plagio/antiplagio** | Turnitin (`plagiarism_turnitin`), `plagiarism_urkund`, `plagiarism_compilatio` | [CG] (el core solo trae el esqueleto `plagiarism/`) | Sin motor | **Integración** por puerto |
| **Contenido interactivo** | `mod_h5pactivity` (core), `mod_hvp` (legado), `mod_genially`, `mod_ludic` | H5P [web] 51.000 cursos en VCC; core [código] | H5P integrado | **Sí**: soporte H5P (ver [[moodle-mod-contenido-interactivo-externo]]) |
| **Plantillas de curso / catálogo** | `local_catalog`, `enrol_*` por pago (Stripe, Redsys) | [CG] | Solo `paygw_paypal` | **Sí (si hay venta)**: pagos con Stripe/MercadoPago, catálogos y carritos |
| **Alertas de riesgo y analítica** | `local_intelliboard`, `report_analytics`, `tool_analytics` (core) | [CG]; core [código] | Analytics desactivado por defecto; modelos básicos | **Sí (fase 2)**: tablero de riesgo con reglas explicables |
| **Gestión de competencias avanzada** | `tool_lp` (core) | [código] | Competencias en core | Ver [[moodle-finalizacion-competencias-insignias]] |
| **SSO / identidad** | `auth_saml2` (Catalyst), `auth_oidc` (Microsoft), `auth_cas` (ahora externo) | [CG]; `auth_cas` externo [código] | OAuth2 genérico; SAML solo vía Shibboleth | **Sí (núcleo)**: OIDC + SAML2 desde el primer día |

### 3.3 Qué señales extraer

1. **Plugins que "todo sitio instala"** (certificados, asistencia, informes personalizados, temas, formatos visuales, videoconferencia, vídeo gestionado, encuestas avanzadas) son **requisitos no cubiertos por el core**. Para una plataforma nueva, incluirlos **dentro del producto** (o como módulos oficiales) es una ventaja competitiva directa.
2. **El core de Moodle crece "absorbiendo" plugins exitosos** (H5P en 3.9, BigBlueButton en 3.9, Report builder en 3.11, `mod_subsection` en 5.0 inspirado por `format_flexsections`/subsecciones, `core_ai` y `core_sms` en 4.5; ver [[moodle-profundo-historia-4x-a-5x]]). Indica qué se considera esencial. [CG para las versiones de absorción; `mod_subsection`, `core_ai`, `core_sms` verificados como presentes en el árbol].
3. **Mucho del valor está en integraciones** (vídeo, videoconferencia, plagio, pagos, SSO) más que en funcionalidad educativa interna.

## 4. Riesgos y costes del modelo de plugins de Moodle

| Riesgo | Evidencia [código] |
|---|---|
| **Cada actualización mayor rompe plugins**: hay que revisar `supported/incompatible` y esperar al autor | `plugin_manager::all_plugins_ok()` bloquea el upgrade; Moodle 5.0 elimina `subplugins.php`, Atto, YUI de edición... |
| **Código de terceros con acceso total** (PHP en el mismo proceso, mismo `$DB`) -> seguridad y rendimiento | `local/` y cualquier `db/hooks.php` ejecutan en el proceso |
| **Instalación web = ejecución remota de código** | Por eso `disableupdateautodeploy` y verificación MD5; el validador no ejecuta código del ZIP pero la instalación sí lo hace |
| **Telemetría**: se envía la lista de plugins a `download.moodle.org` | `checker::prepare_request_params` |
| **Dependencias cruzadas** | `$plugin->dependencies` solo con versión mínima |

## Lecciones para la nueva plataforma

1. **Define desde el inicio un "módulo/extension manifest"**: `id`, `version` (semver), `requiresPlatform` (rango), `supportedPlatform` (rango), `incompatible`, `maturity` (alpha/beta/rc/stable), `dependencies` (id + rango), `permissions` declaradas. Es el equivalente a `version.php` y permite el chequeo "all_plugins_ok" **antes** de actualizar la plataforma.
2. **Prefiere extensibilidad por puertos y eventos, no por código dentro del proceso**: en Spring Boot, módulos Gradle/Maven propios + `Spring Modulith` o contratos SPI (`ServiceLoader`) para extensiones internas oficiales, y **webhooks/eventos + API pública** para extensiones externas. Evita el modelo de "plugin PHP con acceso a `$DB`".
3. **Marketplace con revisión y firma** (equivalente a moodle.org/plugins): artefactos firmados, checksum (Moodle usa MD5; usar SHA-256 + firma), compatibilidad declarada y descarga desde el panel de administración, con interruptor `extensions.autoInstall=false` en producción.
4. **Lista de requisitos no cubiertos por el core de Moodle = backlog inicial** (§3.2): certificados con verificación pública, asistencia, encuestas con ramificación, informes (constructor + modo SQL seguro), theming sin código, formatos de curso/layouts, subsecciones, integraciones de videoconferencia/vídeo/plagio/pagos (puertos), SSO OIDC+SAML2, tiempo de dedicación, fusión/archivado de cursos, checklist y grupos con cupos.
5. **Diseña el modelo de datos para extensiones declarativas**: campos personalizados (como `customfield`) en curso/usuario/actividad, plantillas de informe y *feature flags* por tenant, que cubren el 60-70 % de los casos que en Moodle terminan en un plugin `local_*`.
6. **Telemetría de actualizaciones opt-in** y compatible con instalaciones sin acceso a Internet (modo "air-gapped").
7. **Estabilidad de API para integradores**: congelar contrato público con versionado explícito y ciclo de deprecación ([[moodle-profundo-pruebas-calidad]] §5), porque el 80 % del dolor de los plugins de Moodle es el cambio de API entre versiones mayores.
8. **Medir adopción**: mantener un registro de módulos activos por tenant (como `config_plugins`) para decidir qué extensiones oficiales promover al producto base.

## Rutas clave en el código

| Ruta | Contenido |
|---|---|
| `lib/classes/plugin_manager.php` | Gestor central: estados, requisitos, instalación, actualización, desinstalación, archivos restaurables |
| `lib/classes/plugininfo/*.php` (49) y `base.php` | Un tipo de plugin por clase; `supported`, `incompatible`, `dependencies`, `release` |
| `lib/classes/component.php` | Descubrimiento de tipos y rutas, `subplugins.json`, caché |
| `lib/classes/update/{api,checker,code_manager,info,remote_info,validator}.php` | Cliente de `download.moodle.org/api/1.3`, aviso de actualizaciones, validación de ZIP |
| `admin/tool/installaddon/` (`classes/installer.php`, `index.php`, `settings.php`) | Instalación por ZIP y desde el Directorio |
| `admin/settings/server.php` (~625-640) | `updateautocheck`, `updateminmaturity`, `updatenotifybuilds` |
| `admin/tool/*/version.php`, `mod/*/version.php` | Ejemplos de manifiesto con `dependencies`, `maturity` |
| `CONTRIBUTING.md` | Política de plugins y del Directorio |
| `course/format/`, `theme/`, `report/`, `payment/gateway/`, `availability/condition/`, `mod/` | Dónde se ve qué trae (y qué no) el core |
