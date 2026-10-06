---
tipo: conocimiento
estado: vigente
fecha: 2026-10-06
tags: [moodle, moodle5, admin, tools, cron, integraciones, catalogo]
---

# Moodle 5.0 - Catálogo de `admin/tool/*` y cuadro de integraciones

Parte de [[moodle-00-mapa]]. Relacionadas: [[moodle-webservices-api-externa]], [[moodle-interoperabilidad-lti-oauth-estandares]], [[moodle-ia-sms-comunicacion-pagos]], [[moodle-mensajeria-calendario-social]], [[moodle-busqueda-analitica-reportes]], [[moodle-arquitectura-core]].

> [!info] Cuenta real
> `admin/tool/` contiene **41 plugins** (directorios) en este checkout (v5.0.11), no 43. El nombre visible se tomó de `lang/en/tool_<x>.php` (`$string['pluginname']`).

## 1. Los 41 plugins `tool_*`

### 1.1 Usuarios, datos y operación

| Plugin | Nombre | Propósito |
|---|---|---|
| `uploaduser` | Subir usuarios | Carga CSV de usuarios con previsualización, plantillas de nombre de usuario, actualización masiva y matrículas |
| `uploadcourse` | Subir cursos | Carga CSV de cursos (crear/actualizar/restaurar desde plantilla) con matrículas |
| `cohortroles` | Roles de cohorte | Asigna roles a nivel de usuario a los miembros de una cohorte (tabla `tool_cohortroles`) |
| `spamcleaner` | Limpiador de spam | Busca y elimina contenido spam por palabras clave |
| `unsuproles` | Roles no soportados | Detecta asignaciones de rol no soportadas |
| `recyclebin` | Papelera | Recupera cursos/actividades eliminados (`tool_recyclebin_course`, `_category`) |
| `replace` | Buscar y reemplazar | Reemplazo masivo de cadenas en toda la BD (CLI recomendado) |
| `httpsreplace` | Conversión a HTTPS | Reescribe URLs http a https en contenido |
| `dbtransfer` | Transferencia de BD | Migra entre motores de BD (mysql, postgres...) |

### 1.2 Seguridad, privacidad y cumplimiento

| Plugin | Nombre | Propósito |
|---|---|---|
| `mfa` | Autenticación multifactor | Marco MFA con factores: `totp`, `webauthn`, `email`, `sms`, `iprange`, `cohort`, `role`, `capability`, `auth`, `token`, `admin`, `grace`, `nosetup`; tablas `tool_mfa`, `tool_mfa_secrets`, `tool_mfa_auth` |
| `policy` | Políticas | Políticas del sitio versionadas con aceptación obligatoria (`tool_policy`, `_versions`, `_acceptances`), incluye aceptación por menores/tutores |
| `dataprivacy` | Privacidad de datos | GDPR: solicitudes de exportación/borrado (`tool_dataprivacy_request`), propósitos y categorías, retención por contexto, 25 funciones WS |
| `capability` | Resumen de capacidades | Vista de qué roles tienen una capacidad |
| `licensemanager` | Gestor de licencias | Licencias de contenido (CC, etc.) |
| `brickfield` | Kit de accesibilidad | Análisis automático de accesibilidad del contenido (WCAG) con informes (10 tablas `tool_brickfield_*`) |
| `filetypes` | Tipos de archivo | Gestiona tipos MIME/extensiones permitidas y grupos |

### 1.3 Aprendizaje y contenido

| Plugin | Nombre | Propósito |
|---|---|---|
| `lp` | Planes de aprendizaje | UI y 17 WS para competencias (marcos, planes, plantillas, evidencias); datos en tablas `competency_*` del core |
| `lpimportcsv` | Importar marco | Importa marcos de competencias desde CSV |
| `lpmigrate` | Migración de competencias | Migra datos de competencias entre marcos |
| `availabilityconditions` | Condiciones de disponibilidad | Gestiona qué condiciones (`availability_*`) están activas |
| `usertours` | Tours de usuario | Tours guiados en pantalla (`tool_usertours_tours`, `_steps`), filtros por rol/cohorte/tema, 4 WS |
| `moodlenet` | MoodleNet | Compartir cursos/actividades hacia MoodleNet vía OAuth2 |
| `analytics` | Modelos analíticos | Administra modelos de predicción, evaluación y entrenamiento ([[moodle-busqueda-analitica-reportes]]) |

### 1.4 Mensajería, tareas y monitorización

| Plugin | Nombre | Propósito |
|---|---|---|
| `task` | Tareas programadas | Gestión de tareas cron (`task_scheduled`, `task_adhoc`, `task_log`), ejecución manual, reintentos con `faildelay`; 116 clases de tarea declaradas en `*/db/tasks.php` |
| `monitor` | Monitor de eventos | Reglas "si ocurre el evento X N veces en Y minutos, notifica" (`tool_monitor_rules`, `_subscriptions`, `_history`, `_events`) |
| `messageinbound` | Mensajes entrantes | Procesa correo entrante por IMAP (respuestas a foros) |
| `mobile` | Herramientas de la app | Configuración y servicio WS de la app móvil, autologin, QR ([[moodle-interoperabilidad-lti-oauth-estandares]]) |
| `oauth2` | Servicios OAuth 2 | Define *issuers* OAuth2/OIDC y mapeos de campos |
| `log` | Gestor de almacenes de log | Habilita/ordena stores `logstore_standard` y `logstore_database` ([[moodle-busqueda-analitica-reportes]]) |
| `profiling` | Perfilado | Ejecuciones de profiling (XHProf/Tideways) |

### 1.5 Plataforma, idioma, desarrollo

| Plugin | Nombre | Propósito |
|---|---|---|
| `admin_presets` | Presets de administración | Exportar/importar/aplicar conjuntos de ajustes del sitio (tablas `adminpresets*`) |
| `installaddon` | Instalador de plugins | Instalar plugins desde ZIP/Directorio |
| `langimport` | Paquetes de idioma | Descarga/actualiza paquetes de idioma |
| `customlang` | Personalización de idioma | Sobrescribe cadenas de idioma sin editar archivos |
| `multilangupgrade` | Mejora multilang | Convierte `<span lang>` a filtro multilang |
| `generator` | Generador de datos | Genera cursos/usuarios de prueba |
| `behat`, `phpunit` | Pruebas | Infraestructura de pruebas (aceptación y unidad) |
| `xmldb` | Editor XMLDB | Editor de esquemas `install.xml` |
| `componentlibrary` | Biblioteca de UI | Documentación de componentes Bootstrap/Boost |
| `templatelibrary` | Biblioteca de plantillas | Explorador de plantillas Mustache |

> [!tip] Las herramientas realmente críticas para una plataforma moderna
> `task` (jobs), `dataprivacy`+`policy` (cumplimiento), `mfa` (seguridad), `uploaduser`/`uploadcourse` (onboarding masivo), `recyclebin`, `usertours`, `brickfield` (accesibilidad). El resto son utilidades específicas de la arquitectura PHP/plugins de Moodle.

## 2. Scheduler y CLI de administración

- Cron único: `admin/cli/cron.php` -> ejecuta tareas **programadas** (`task_scheduled`: `minute hour day month dayofweek`, `faildelay`, `disabled`, `customised`) y **ad hoc** (`task_adhoc`: `customdata` JSON, `nextruntime`, `userid`, `attemptsavailable`, reintento con backoff).
- Concurrencia: bloqueos con `lock_db`, `hostname`+`pid` por tarea; `admin/cli/scheduled_task.php` y `adhoc_task.php` para ejecutar tareas individuales.
- 116 clases de tarea declaradas en `*/db/tasks.php` (50 en `lib/db/tasks.php`).
- Otros CLI útiles: `maintenance.php`, `purge_caches.php`, `upgrade.php`, `backup.php`/`restore_backup.php`, `delete_course.php`, `kill_all_sessions.php`, `reset_password.php`, `checks.php`.

## 3. Cuadro: integraciones imprescindibles vs. opcionales

Criterio: valor para una plataforma de educación virtual moderna (mercado institucional + corporativo). "MVP" = primer release.

| Integración | Equivalente Moodle | Prioridad | Fase | Enfoque recomendado (Spring Boot / PostgreSQL / Next.js) |
|---|---|---|---|---|
| API REST versionada + OpenAPI | `webservice/*`, `lib/classes/router` | **Imprescindible** | MVP | springdoc, `/api/v1`, cliente TS generado |
| Login SSO (OIDC/SAML) | `auth/oauth2`, `auth/shibboleth`, `tool_oauth2` | **Imprescindible** | MVP | Spring Security + Keycloak/Entra ID/Google |
| LTI 1.3 Advantage (tool) | `enrol/lti` | **Imprescindible** | MVP+1 | Módulo `lti` con JWKS, AGS, NRPS, Deep Linking |
| Correo transaccional | `message/output/email`, SMTP/XOAUTH2 | **Imprescindible** | MVP | Spring Mail/SES + plantillas, bounce handling |
| Notificaciones push/in-app | `message_popup`, `airnotifier` | **Imprescindible** | MVP | SSE/WebSocket + FCM/Web Push (PWA) |
| Videoconferencia | `mod/bigbluebuttonbn` (+Zoom/Teams externos) | **Imprescindible** | MVP+1 | Adaptadores Zoom/Meet/Teams/BBB y `meeting` entity |
| Calendario iCal | `calendar/export`, `event_subscriptions` | **Imprescindible** | MVP | Feed `.ics` con token, importación suscripciones |
| Importación masiva CSV / API de sincronización | `tool_uploaduser`, `enrol_database/flatfile/ldap` | **Imprescindible** | MVP | CSV + SCIM/REST, jobs asíncronos |
| Almacenamiento de archivos S3 | `repository_s3`, `filesystem` | **Imprescindible** | MVP | MinIO/S3 (presigned URLs) |
| Pagos (Stripe/MercadoPago/PayPal) | `payment/` + `paygw_paypal` | Alta (si hay venta) | MVP+1 | Stripe Checkout + webhooks idempotentes |
| SCORM 1.2/2004 | `mod/scorm` | Alta (corporativo) | MVP+1 | Reproductor embebido + endpoint de tracking |
| H5P / contenido interactivo | `h5p/`, `mod/h5pactivity` | Alta | MVP+1 | h5p-standalone + eventos xAPI |
| xAPI (LRS mínimo) | `lib/xapi` | Media | Fase 2 | `xapi_statement jsonb` + endpoint LRS |
| Antiplagio | `plagiarism/` (plugins externos) | Media | Fase 2 | Adaptador Turnitin/Copyleaks |
| IA (resumen, explicación, generación) | `ai/` | Media-Alta | Fase 2 | Spring AI + política de uso y registro |
| Insignias Open Badges | `badges/` | Media | Fase 2 | OB 3.0 (VC) |
| Observabilidad / auditoría de eventos | `logstore_*` | **Imprescindible** | MVP | Eventos de dominio + tabla particionada |
| Búsqueda | `search/` simpledb/solr | Alta | MVP | PostgreSQL FTS -> OpenSearch |
| Analítica predictiva | `analytics/` | Media | Fase 3 | Reglas primero, ML (FastAPI) después |
| App móvil nativa | `tool_mobile` + Moodle App | Media | Fase 3 | PWA primero; React Native opcional |
| SMS / WhatsApp | `sms/` (AWS, Modica) | Baja-Media | Fase 2 | Twilio/SNS para MFA y avisos críticos |
| Chat externo (Matrix/Slack/Teams) | `communication/` | Baja | Fase 3 | Webhooks/Slack API o chat propio |
| LDAP/AD directo | `auth/ldap`, `enrol/ldap` | Baja (por cliente) | Bajo demanda | Adaptador Spring LDAP |
| Portafolios externos | `portfolio/` | **Evitar** | - | Descarga ZIP/PDF |
| MNet / XML-RPC / SOAP | `mnet/`, `webservice_soap` | **Evitar** | - | Obsoleto |
| MoodleNet | `moodlenet/`, `tool_moodlenet` | Evitar | - | Específico del ecosistema Moodle |
| LTI 1.3 (rol plataforma) | `mod/lti` | Media | Fase 2 | Registro de herramientas por curso/sitio |
| Repositorios (Drive, OneDrive, Dropbox, Nextcloud...) | `repository/*` | Baja | Fase 3 | Selector de archivos con 2 proveedores OAuth2 |

> [!warning] Riesgo de alcance
> El éxito de Moodle viene de su **ecosistema** (más de 2000 plugins); replicar integraciones una a una es inviable. Mejor un **núcleo con puntos de extensión** claros (puertos y adaptadores, webhooks salientes, API completa) y priorizar estándares abiertos (LTI, OIDC, SCIM, xAPI, iCal) sobre conectores propietarios.

## Lecciones para la nueva plataforma

- **Planificador de trabajos robusto desde el día 1**: tabla `scheduled_job` (cron) + `async_task` (cola con `custom_data jsonb`, `attempts_available`, `next_run`, `fail_delay` exponencial, `started_at`, `hostname/pid`). En Spring: Quartz o ShedLock + `@Scheduled`, y cola con tabla outbox (`SELECT ... FOR UPDATE SKIP LOCKED` en PostgreSQL) o RabbitMQ; pantalla de administración con ejecución manual y logs (equivalente a `tool_task`).
- **Cumplimiento (GDPR/LGPD)**: replicar `tool_dataprivacy` (solicitudes de exportación y borrado, propósitos y retención por contexto) y `tool_policy` (versiones y aceptaciones auditables). Modelar "exportar datos del usuario" como interfaz `UserDataProvider` implementada por cada módulo (como `privacy/` en cada plugin de Moodle).
- **MFA**: TOTP + WebAuthn + email como mínimo, con reglas por rol/IP (modelo de "factores con peso"); en Spring usar Spring Security + `webauthn4j`. O delegar a Keycloak.
- **Carga masiva** (`uploaduser`/`uploadcourse`): flujo CSV -> validación/previsualización -> ejecución asíncrona -> informe de errores por fila; imprescindible para onboarding institucional.
- **Monitor de eventos** (`tool_monitor`): reglas configurables sobre el bus de eventos para alertar a docentes/administradores; replicar como "reglas de notificación" simples (evento + umbral + ventana).
- **Tours guiados** (`usertours`) y **presets de admin**: bajo coste y alto impacto en adopción; en Next.js usar `driver.js`/`react-joyride` con definición de pasos en BD por rol.
- **Accesibilidad** (`brickfield`): integrar chequeos axe-core en el editor de contenidos y un informe de accesibilidad por curso.
- **No replicar**: herramientas de infraestructura PHP (`xmldb`, `dbtransfer`, `phpunit`, `behat`, `installaddon`, `langimport`, `componentlibrary`); sustituirlas por Flyway/Liquibase, Testcontainers, JUnit/Playwright, i18n con ficheros/Weblate y Storybook.

## Rutas clave en el código

- `admin/tool/*/` (41 plugins; `version.php`, `db/install.xml`, `db/services.php`, `lang/en/tool_*.php`)
- `admin/tool/task/`, `lib/db/tasks.php`, `*/db/tasks.php`, `lib/classes/task/`, `lib/cronlib.php`, `admin/cli/cron.php`
- `admin/tool/dataprivacy/`, `admin/tool/policy/`, `admin/tool/mfa/factor/`, `admin/tool/monitor/classes/`
- `admin/tool/uploaduser/`, `admin/tool/uploadcourse/`, `admin/tool/usertours/`, `admin/tool/brickfield/`, `admin/tool/recyclebin/`
- `admin/tool/lp/`, `admin/tool/analytics/`, `admin/tool/mobile/`, `admin/tool/oauth2/`, `admin/tool/moodlenet/`
- `admin/cli/` (scripts de operación)
