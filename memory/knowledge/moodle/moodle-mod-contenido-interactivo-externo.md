---
tipo: conocimiento
estado: vigente
fecha: 2026-10-06
tags: [moodle, moodle5, scorm, h5p, xapi, bigbluebutton, lti, integraciones, actividades]
---

# Contenido interactivo y herramientas externas: SCORM, H5P, BigBlueButton, LTI

Parte de [[moodle-00-mapa]]. Estas cuatro actividades **delegan la experiencia en un sistema ajeno** (paquete empaquetado, librería JS, servidor de videoconferencia o herramienta externa) y Moodle solo aporta el contenedor: lanzamiento, identidad, tracking, nota y finalización. Contrato común en [[moodle-actividades-contrato-core]]; decisión de plugin en [[moodle-actividad-como-plugin]]; prioridad en [[moodle-priorizacion-actividades]]. Recursos estáticos: [[moodle-mod-recursos-contenido]].

> [!info] Patrón común
> `launch` (generar sesión/URL firmada) -> `track` (recibir datos del runtime externo) -> `grade` (traducir a nota 0..N) -> `completion` (reglas sobre el tracking). Es un ciclo repetible; el "adaptador" cambia (cmi, xAPI, webhook BBB, LTI AGS).

---

## 1. SCORM (`mod/scorm`)

**Propósito pedagógico:** ejecutar paquetes e-learning estándar (SCORM 1.2, 2004, AICC) creados con Articulate, iSpring, Captivate... Es la **pieza de interoperabilidad más demandada en capacitación corporativa**.

### Tablas (`db/install.xml`, 13)
| Tabla | Rol |
|---|---|
| `scorm` | Config: `scormtype` (`local`, `localsync`, `external`, `aiccurl`: `SCORM_TYPE_*`), `reference` (zip/URL), `version` (`SCORM_12=1`, `SCORM_13=2`, `SCORM_AICC=3`), `maxgrade`, `grademethod` (`GRADESCOES`, `GRADEHIGHEST`, `GRADEAVERAGE`, `GRADESUM`), `whatgrade` (`HIGHESTATTEMPT/AVERAGEATTEMPT/FIRSTATTEMPT/LASTATTEMPT`), `maxattempt`, `forcecompleted`, `forcenewattempt` (`SCORM_FORCEATTEMPT_*`), `lastattemptlock`, `masteryoverride`, `displayattemptstatus`, `displaycoursestructure`, `updatefreq`, `sha1hash`/`md5hash`, `launch`, `skipview`, `hidetoc`, `nav`, `popup`, `width/height`, `timeopen/timeclose`, `completionstatusrequired`, `completionscorerequired`, `completionstatusallscos`, `autocommit` |
| `scorm_scoes` | **Árbol del manifiesto** (`manifest`, `organization`, `parent`, `identifier`, `launch`, `scormtype` sco/asset, `title`, `sortorder`) |
| `scorm_scoes_data` | Metadatos estáticos del SCO del manifiesto (`name`,`value`) |
| `scorm_attempt` | `userid`, `scormid`, `attempt` (número de intento) |
| `scorm_element` | Diccionario de nombres de elemento CMI (`element`: `cmi.core.lesson_status`, `cmi.score.raw`, ...) |
| `scorm_scoes_value` | **Tracking real**: (`scoid`, `attemptid`, `elementid`, `value`, `timemodified`) |
| `scorm_seq_*` (6) | Secuenciación SCORM 2004 (objetivos, mapinfo, reglas de condición, rollup): `scorm_seq_objective`, `scorm_seq_mapinfo`, `scorm_seq_ruleconds`, `scorm_seq_rulecond`, `scorm_seq_rolluprule`, `scorm_seq_rolluprulecond` |
| `scorm_aicc_session` | Sesiones HACP AICC |

> [!warning] `scorm_scoes_track` ya no existe
> En versiones previas el tracking vivía en `scorm_scoes_track(userid, scormid, scoid, attempt, element, value)` (una cadena de texto repetida por fila). En 5.0 el esquema se **normalizó** en `scorm_attempt` + `scorm_element` + `scorm_scoes_value`; `mod/scorm/db/upgrade.php` (L38-135) migra desde `scorm_scoes_track` (`SELECT DISTINCT element FROM {scorm_scoes_track}` hacia `scorm_element`, luego attempts, luego valores). Cualquier referencia a `scorm_scoes_track` es de documentación antigua.

### Funcionamiento
- **Subida y parseo:** `scorm_parse_scorm()` (`datamodels/scormlib.php` L546) lee `imsmanifest.xml` y puebla `scorm_scoes`. `sha1hash` detecta cambios del paquete (`updatefreq` en modo `localsync/external`: tarea `mod_scorm\task\cron_task`).
- **Runtime en el navegador:** `player.php` + `player.js` + `datamodels/scorm_12.js` / `scorm_13.js` / `aicc.js` exponen la API JS `API` (SCORM 1.2) o `API_1484_11` (2004) en un frame; el SCO la busca subiendo por `window.parent`. Cada `LMSSetValue`/`SetValue` se acumula localmente y se envía por XHR a `datamodels/scorm_12.php`/`scorm_13.php` (`LMSCommit`) -> `scorm_insert_track()` (`locallib.php` L452).
- **Reglas del servidor al insertar:** `scorm_insert_track` aplica `forcecompleted` (si `cmi.core.lesson_status='incomplete'` y hay `score.raw`, pasa a `completed`), dispara eventos (`sco_launched`, `scoreraw_submitted`, `status_submitted`...) y, si cambia estado/nota, llama a `scorm_update_grades()` (`lib.php` L632) y recalcula completion.
- **Lectura:** `scorm_get_tracks($scoid,$userid,$attempt)` (L619) une `scorm_attempt` x `scorm_scoes_value` x `scorm_element`.
- **Elementos clave que Moodle interpreta:** `cmi.core.lesson_status` / `cmi.completion_status` / `cmi.success_status`, `cmi.core.score.raw` / `cmi.score.raw`, `cmi.core.session_time` / `cmi.session_time`, `cmi.core.total_time`, `cmi.suspend_data`, `cmi.core.lesson_location`.
- **Intentos:** `scorm_check_mode()` (`lib.php` L1276) decide `normal|browse|review` y si crear nuevo intento; `scorm_grade_user_attempt`/`scorm_grade_user` (L729/L783) aplican `grademethod` y `whatgrade`.
- **Completion** (`classes/completion/custom_completion.php`): `completionstatusrequired` (bitmask de estados completed/passed), `completionscorerequired`, `completionstatusallscos` (todos los SCO).
- **Capabilities (7):** `viewreport`, `skipview`, `savetrack`, `viewscores`, `deleteresponses`, `deleteownresponses`, `addinstance`. Calendario open/close. Subplugin `scormreport` (basic, graphs, interactions, objectives). Soporta grupos, nota, outcomes, backup.

**Complejidad:** alta. Hay que implementar/embeber una **API runtime JS**, parsear manifiestos, y mantener quirks de authoring tools; SCORM 2004 con secuenciación es un motor de reglas complejo; seguridad (servir contenido de terceros bajo dominio distinto o `sandbox`).
**Prioridad:** **v2 (SCORM 1.2 + 2004 sin secuenciación)**. Muy pedido en mercado B2B; alto costo. Alternativa: `xAPI/cmi5` + H5P primero.

---

## 2. H5P Activity (`mod/h5pactivity`)

**Propósito:** contenido interactivo (cuestionarios, vídeo interactivo, arrastrar y soltar, presentaciones) con la librería H5P; con seguimiento **xAPI** y nota opcional.

### Tablas (3)
- `h5pactivity` (`grade`, `enabletracking`, `grademethod`, `reviewmode`, `displayoptions`)
- `h5pactivity_attempts` (`h5pactivityid`, `userid`, `attempt`, `rawscore`, `maxscore`, `scaled`, `duration`, `completion`, `success`)
- `h5pactivity_attempts_results` (`attemptid`, `subcontent`, `interactiontype`, `description`, `correctpattern`, `response`, `additionals`, `rawscore`, `maxscore`, `duration`, `completion`, `success`) = **una fila por sub-interacción** (sub-contenido H5P)

El paquete `.h5p` (zip) se almacena como fichero (`files`, `mod_h5pactivity`/`package`) y se valida/instala con el subsistema core `h5p/` (tablas core `h5p`, `h5p_libraries`, `h5p_libraries_cachedassets`, `h5p_contents_libraries`...; no en el install.xml de la actividad).

### Flujo xAPI
1. El **player H5P** (iframe) emite statements xAPI al `window.parent`.
2. Un JS de Moodle (`h5p/` core + AMD de `h5pactivity`) los envía al **web service** `core_xapi_statement_post` (core `lib/xapi`).
3. `mod_h5pactivity\xapi\handler::statement_to_event()` (`classes/xapi/handler.php`) filtra: solo statements **con `result`** y verbo `http://adlnet.gov/expapi/verbs/answered` o `.../completed` (comentario del código: "for security reasons each plugin needs to filter its own specific verbs"); valida actividad y usuario y lo convierte en el evento `statement_received`.
4. El evento invoca `local\attempt::save_statement()` (`classes/local/attempt.php` L157): el statement raíz (sin subcontent) actualiza el intento (`set_score`, `set_duration`, `set_completion`, `set_success`) y los demás crean filas en `attempts_results`.
5. `local\grader` calcula nota según `grademethod` (`GRADEMANUAL=0`, `GRADEHIGHESTATTEMPT=1`, `GRADEAVERAGEATTEMPT=2`, `GRADELASTATTEMPT=3`, `GRADEFIRSTATTEMPT=4` en `manager.php`), y `reviewmode` (`REVIEWNONE/REVIEWCOMPLETION`) controla si el estudiante revisa.

**Capabilities (4):** `view`, `addinstance`, `submit`, `reviewattempts`. Eventos: `statement_received`, `report_viewed`, vista de curso. Completion: solo vista + nota/aprobado (`FEATURE_MODEDIT_DEFAULT_COMPLETION` true). Grupos sí.
**Complejidad:** media (H5P es una dependencia JS grande, versionado de librerías, y el modelo xAPI), pero la actividad es pequeña.
**Prioridad:** **MVP/v2 (alto valor por poco coste)**: incrustar H5P vía `h5p-standalone` o `@lumieducation/h5p-server` + endpoint de statements. Reutiliza el modelo `attempt` + `attempt_result`.

---

## 3. BigBlueButtonBN (`mod/bigbluebuttonbn`) - clases virtuales

**Propósito:** videoconferencia integrada (aula virtual), con salas, grabaciones, controles de participación y finalización por asistencia/participación. Moodle **no aloja** vídeo: usa un servidor BigBlueButton externo (`server_url` y `shared_secret` en `classes/local/config.php`).

### Tablas (3)
- `bigbluebuttonbn` (`type` 0 todo / 1 solo sala / 2 solo grabaciones [`instance::TYPE_ALL/ROOM_ONLY/RECORDING_ONLY`], `meetingid`, `moderatorpass`, `viewerpass`, `wait` (sala de espera para moderador), `record`, `recordallfromstart`, `recordhidebutton`, `welcome`, `voicebridge`, `openingtime`, `closingtime`, `presentation`, `participants` (json de reglas de rol), `userlimit`, `muteonstart`, `disablecam/mic/privatechat/publicchat/note`, `hideuserlist`, `clienttype`, `guestallowed`, `mustapproveuser`, `guestlinkuid`, `guestpassword`, `grade`, y `completionattendance`, `completionengagementchats/talks/raisehand/pollvotes/emojis`)
- `bigbluebuttonbn_logs` (`courseid`, `bigbluebuttonbnid`, `userid`, `meetingid`, `log` = tipo `Create/Join/Summary/Callback/Played/...`, `meta` json)
- `bigbluebuttonbn_recordings` (`recordingid`, `bigbluebuttonbnid`, `groupid`, `headless`, `imported`, `status` [`AWAITING=0, DISMISSED=1, PROCESSED=2, NOTIFIED=3, RESET=4, DELETED=5`], `importeddata` json)

### Integración con BBB (API HTTP firmada)
- Cliente: `classes/local/proxy/{bigbluebutton_proxy,proxy_base,recording_proxy,curl}.php`.
- **Firma:** `proxy_base::get_checksum($action,$params)` = `hash(checksum_algorithm, $action . $params . secret)` y se añade `&checksum=` a cada URL (SHA-1/256/512 configurable). Ejemplo: `https://bbb/bigbluebutton/api/create?...&checksum=...`.
- Endpoints usados: `create` (`bigbluebutton_proxy::create_meeting`, L472), `join` (`get_join_url`, redirige al navegador del usuario, rol moderador/viewer por `mod/bigbluebuttonbn:join` + reglas `participants`), `getMeetingInfo`, `end`, `getRecordings`, `publishRecordings`, `deleteRecordings`, `updateRecordings`. Respuestas XML (`fetch_endpoint_xml`).
- **Webhooks entrantes:** `bbb_broker.php` -> `classes/broker.php`: acciones `recording_ready` (JWT firmado en `signed_parameters`, decodificado con `Firebase\JWT`) y `meeting_events` (POST con eventos JSON de BBB; `meeting::meeting_events()` guarda `logger::EVENT_SUMMARY` y dispara tarea de completion).
- **Grabaciones:** el estado vive en BBB; Moodle guarda solo `recordingid` y refleja con tareas (`db/tasks.php`): `check_pending_recordings` (cada 5 min), `check_dismissed_recordings` (cada minuto), `send_recording_ready_notification`, `reset_recordings`. Acciones sobre grabaciones con capabilities propias: `managerecordings`, `publishrecordings`, `unpublishrecordings`, `protectrecordings`, `unprotectrecordings`, `deleterecordings`, `importrecordings`, `viewallrecordingformats`, `seepresentation`.
- **Invitados:** `guest.php`, `guestlinkuid`, `mustapproveuser`, `send_guest_emails` (invitados sin cuenta).
- **Completion** (`classes/completion/custom_completion.php`): `completionattendance` (minutos), `completionengagement{chats,talks,raisehand,pollvotes,emojis}` calculados desde el resumen de `bigbluebuttonbn_logs` (`EVENT_SUMMARY`). Tarea `completion_update_state`. Extensible con `classes/local/extension/*` (addons).
- **Capabilities (14):** `addinstance`, `addinstancewithmeeting`, `addinstancewithrecording`, `join`, `view`, + 9 de grabaciones y presentación.
- **Nota/eventos (18):** `meeting_created/joined/left/ended`, `recording_deleted/edited/imported/link_deleted/protected/published/unprotected/unpublished/viewed`, `live_session_event`, `activity_management_viewed`, `course_module_viewed`

**Complejidad:** media-alta por asincronía (webhooks, grabaciones procesadas tarde, estados), roles dinámicos, y dependencia de un servidor BBB propio/SaaS (el `shared_secret` es sensible).
**Prioridad:** **MVP si el producto vende "aula virtual en vivo"**; si no, v2. Alternativa: enlace a Zoom/Meet/Jitsi (`url`) como **MVP-lite**, e integración API (Jitsi JWT / BBB / Zoom) en v2.

---

## 4. LTI (`mod/lti`) - cliente de herramientas externas

**Propósito:** lanzar herramientas de terceros (laboratorios, simuladores, plataformas de contenido) con identidad SSO y devolución de notas. Aquí Moodle actúa como **consumidor/plataforma LTI** (el "Tool Consumer"); el rol inverso (Moodle como herramienta) es `enrol_lti`/`tool_lti`.

### Tablas (9)
`lti` (instancia: `typeid`, `toolurl`, `instructorchoice*` [send name/email/allowroster/allowsetting/acceptgrades], `launchcontainer`, `resourcekey`, `password`, `grade`, `showtitlelaunch`...), `lti_types` (**herramienta preconfigurada**: `baseurl`, `tooldomain`, `state` [`LTI_TOOL_STATE_*`], `course`, `coursevisible`, `ltiversion`, `clientid`, `toolproxyid`...), `lti_types_config` (pares `name/value`: configuración de la herramienta; p. ej. `keytype` RSA_KEY/JWK_KEYSET y `publickey`, usados en `locallib.php` L1382), `lti_tool_proxies` (LTI 2.0), `lti_tool_settings`, `lti_submission` (puente de notas: `gradepercent`, `launchid`, `state`), `lti_access_tokens` (tokens OAuth2 para servicios 1.3: `scope`, `token`, `validuntil`), `lti_types_categories`, `lti_coursevisible`.

### Versiones soportadas (`locallib.php`)
`LTI_VERSION_1 = 'LTI-1p0'` (OAuth1 firmado, `OAuth.php`), `LTI_VERSION_2 = 'LTI-2p0'` (tool proxy, heredado), **`LTI_VERSION_1P3 = '1.3.0'`** (OIDC + JWT). Para 1.3: `lti_build_login_request()` (L3634) prepara el "OIDC third party initiated login"; la herramienta redirige a `auth.php`, que devuelve un `id_token` JWT firmado con RSA (`lti_sign_jwt()` L3345, claves en `certs.php` JWKS); `lti_get_launch_data()` (L481) construye los claims (`LTI_JWT_CLAIM_PREFIX = https://purl.imsglobal.org/spec/lti`), incluyendo rol (`lti_get_ims_role`) y contexto del curso. Deep Linking (`contentitem.php`, `lti_convert_content_items`), registro dinámico (`openid-registration.php`, `classes/local/ltiopenid/registration_helper.php`).

### Servicios (subplugin `ltiservice`, `mod/lti/service/`)
`gradebookservices` (**AGS** - notas/columnas), `memberships` (**NRPS** - roster), `basicoutcomes` (1.1), `profile`, `toolproxy`, `toolsettings`. Autenticación con `token.php` (client credentials + JWT assertion) y `lti_access_tokens` (vida `LTI_ACCESS_TOKEN_LIFE = 3600`; limpieza con `classes/task/clean_access_tokens.php`).

**Contenedores de lanzamiento:** `LTI_LAUNCH_CONTAINER_DEFAULT/EMBED/EMBED_NO_BLOCKS/WINDOW/REPLACE_MOODLE_WINDOW` (1-5).
**Visibilidad de tipos:** `LTI_COURSEVISIBLE_NO/PRECONFIGURED/ACTIVITYCHOOSER`; el administrador registra la herramienta y la expone en el selector del curso.
**Supports:** sin grupos; con nota y outcomes; `FEATURE_MOD_PURPOSE = OTHER`; **sin `FEATURE_COMPLETION_HAS_RULES`**, solo vista + nota. Capabilities (9 en `db/access.php`): `view`, `addinstance`, `manage`, `admin`, `addcoursetool`, `addpreconfiguredinstance`, `requesttooladd`, `addmanualinstance`.
**Complejidad:** alta en seguridad (OIDC, JWKS, rotación de claves, validación de `nonce/state`, clock skew) y servicios; el estándar es largo.
**Prioridad:** **v2** (LTI 1.3 launch + AGS notas) si el producto se integra con editoriales/laboratorios; **v3** para NRPS/Deep Linking. Usar librería existente (p. ej. `ltijava` / `imsglobal lti13` ports) en vez de reimplementar.

---

## Comparativo de integración externa

| | SCORM | H5P | BBB | LTI |
|---|---|---|---|---|
| Quién ejecuta el contenido | Navegador del alumno (ZIP en tu storage) | Navegador (ZIP .h5p + librería) | Servidor BBB | Servidor de la herramienta |
| Canal de tracking | API JS `cmi.*` -> POST a Moodle | `postMessage` xAPI -> WS `core_xapi_statement_post` | Webhooks BBB -> `bbb_broker.php` | LTI AGS (HTTP) o launch return |
| Tablas de tracking | `scorm_attempt/_element/_scoes_value` | `h5pactivity_attempts(_results)` | `bigbluebuttonbn_logs` | `lti_submission` |
| Nota | por intento y método | por intento y método | `grade` por asistencia/engagement | AGS 1:1 al gradebook |
| Finalización propia | status/score/all scos | solo vista + nota | asistencia + engagement | solo vista + nota |
| Seguridad clave | aislar contenido (origen/sandbox) | sanear contenido, CSP | secreto HMAC + JWT webhooks | OIDC, JWKS, tokens |

## Lecciones para la nueva plataforma

- Modelar un puerto genérico `ExternalActivityAdapter { launch(user, activity): LaunchSpec; onTrackingEvent(event): AttemptUpdate }` con implementaciones `ScormAdapter`, `H5pAdapter`, `BbbAdapter`, `LtiAdapter`; así el núcleo (grade/completion) no conoce el protocolo.
- Adoptar el modelo **intento + resultados hijos** de H5P (`attempt` + `attempt_result`) como tabla común para todo contenido con seguimiento granular; guardar `raw/max/scaled/duration/completion/success` como columnas y el statement xAPI crudo en `jsonb`.
- Para tracking SCORM, usar el esquema normalizado de 5.0 (`attempt`, `element` dictionary, `value`) pero en PostgreSQL basta una fila por (attempt, sco) con `data jsonb` y un índice sobre los pocos elementos que importan (`lesson_status`, `score_raw`, `total_time`): evita millones de filas por intento.
- Lanzar SCORM/H5P en un **origen separado** (subdominio `content.` o iframe `sandbox`) y servir ZIP descomprimido desde S3/MinIO con URL firmadas; nunca bajo el origen de la aplicación.
- BBB/Zoom/Jitsi: firmar API con HMAC en el backend (Spring `RestClient`), recibir webhooks con verificación JWT/HMAC e idempotencia, y reconciliar grabaciones con un `@Scheduled` (como `check_pending_recordings`, 5 min). Nunca exponer `shared_secret` al front.
- LTI 1.3: delegar en una librería certificada; guardar `lti_tool` (config), `lti_deployment`, `lti_launch` (nonce/state con TTL) y claves JWKS rotables; empezar solo por Launch + AGS (notas).
- Completion: reglas específicas (`min_minutes`, `engagement_*`, `status_required`) como `CompletionRule` registradas por el tipo de actividad, ver [[moodle-actividades-contrato-core]].
- Evitar: lógica de calificación enterrada en el handler de tracking (`scorm_insert_track` decide estado, nota y eventos a la vez); separar en `TrackingService` -> `GradingService` -> `CompletionService` por eventos.

## Rutas clave en el código

- SCORM: `mod/scorm/db/install.xml`, `db/upgrade.php` (migración a `scorm_scoes_value`), `locallib.php` (`scorm_insert_track` L452, `scorm_get_tracks` L619, `scorm_grade_user` L783), `lib.php` (`scorm_update_grades` L632, `scorm_check_mode` L1276), `datamodels/{scorm_12,scorm_13,aicc}.{php,js}`, `datamodels/scormlib.php` (`scorm_parse_scorm`), `classes/completion/custom_completion.php`
- H5P: `mod/h5pactivity/db/install.xml`, `classes/xapi/handler.php`, `classes/local/{attempt,grader,manager}.php`, `classes/event/statement_received.php`; core `h5p/`, `lib/xapi/`
- BBB: `mod/bigbluebuttonbn/db/install.xml`, `db/tasks.php`, `classes/local/proxy/{bigbluebutton_proxy,proxy_base,recording_proxy}.php`, `bbb_broker.php`, `classes/{broker,meeting,recording,logger,instance}.php`, `classes/completion/custom_completion.php`, `classes/local/config.php`
- LTI: `mod/lti/db/install.xml`, `locallib.php` (`lti_get_launch_data` L481, `lti_sign_jwt` L3345, `lti_build_login_request` L3634), `auth.php`, `certs.php`, `token.php`, `service/{gradebookservices,memberships,basicoutcomes}/`, `classes/local/ltiopenid/`, `db/subplugins.json`
