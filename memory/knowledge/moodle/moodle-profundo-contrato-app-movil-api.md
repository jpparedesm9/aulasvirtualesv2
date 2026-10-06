---
tipo: conocimiento
estado: vigente
fecha: 2026-10-06
tags: [moodle, moodle5, profundo, movil, api, tokens, push, webservices]
---

# Moodle 5.0 - Contrato con la app móvil oficial y API externa

Parte del mapa [[moodle-00-mapa]]. Esta nota **profundiza** [[moodle-webservices-api-externa]] y la sección 6 de [[moodle-interoperabilidad-lti-oauth-estandares]] (no repite el catálogo general: aquí está el contrato exacto, los flujos de token y el subconjunto mínimo). Relacionadas: [[moodle-autenticacion-sesiones]], [[moodle-seguridad-privacidad]], [[moodle-profundo-historia-4x-a-5x]], [[moodle-sintesis-nueva-plataforma]].

> [!info] Fuentes
> **[código]** = leído en Moodle 5.0.11. **[no verificado]** = conocimiento general no contrastado: el código fuente de la app (`moodlemobile2`/`moodleapp`) no está en este árbol y `docs.moodle.org`/`moodledev.io` estaban bloqueados por el proxy de la sesión. El contrato se reconstruye **desde el servidor**, que es lo que la nueva plataforma debe implementar.

## 1. Visión: la app es un cliente de "un servicio y 425 funciones"

El servicio `moodle_mobile_app` (constante `MOODLE_OFFICIAL_MOBILE_SERVICE` en `lib/moodlelib.php:566`) se declara una sola vez en `lib/db/services.php` (línea ~3317: `'Moodle mobile web service'`, `enabled => 0`, `restrictedusers => 0`, `downloadfiles => 1`, `uploadfiles => 1`, **`'functions' => array()` vacío**). Cada función externa se incorpora al servicio declarando `'services' => [MOODLE_OFFICIAL_MOBILE_SERVICE]` en su propia entrada. Así cada plugin decide qué expone a la app y el servicio no tiene lista central.

Mi conteo [código, script de solo lectura sobre todos los `db/services.php`]: **425 funciones externas** del total de ~753 declaradas están marcadas para el servicio móvil (56 %). De ellas: ~220 son `*_get_*`, ~88 son mutaciones (`add/create/save/submit/update/delete/mark/start/process/send...`) y ~39 son `*_view_*` (registran el evento "visto" para analítica/completado).

### 1.1 Funciones del servicio móvil por prefijo (conteo propio)

| Prefijo | Nº | Prefijo | Nº | Prefijo | Nº |
|---|---:|---|---:|---|---:|
| `core_message` | 42 | `mod_assign` | 24 | `mod_workshop` | 19 |
| `mod_quiz` | 19 | `mod_glossary` | 18 | `mod_forum` | 18 |
| `mod_lesson` | 17 | `core_user` | 16 | `core_course` | 16 |
| `core_calendar` | 15 | `mod_feedback` | 14 | `mod_data` | 11 |
| `mod_wiki` | 10 | `mod_bigbluebuttonbn` | 10 | `mod_scorm` | 9 |
| `core_competency` | 9 | `tool_mobile` | 8 | `tool_lp` | 8 |
| `mod_h5pactivity` | 7 | `core_grades` | 7 | `core_blog` | 7 |
| `mod_choice` | 6 | `core_xapi` | 6 | `core_group` | 6 |
| `tool_dataprivacy` | 5 | `core_tag` | 5 | `core_reportbuilder` | 5 |
| `message_airnotifier` | 4 | `gradereport_user` | 4 | `core_search` | 4 |
| `core_notes` | 4 | `core_enrol` | 4 | `core_completion` | 4 |
| `core_files` | 3 | `core_comment` | 3 | `core_block` | 3 |
| `core_badges` | 3 | `mod_lti` | 3 | `core_ai`, `core_rating`, `core_filters`, `message_popup`, `tool_policy`, `tool_moodlenet`, `enrol_self`, `enrol_guest`, `aiplacement_*`, `gradereport_overview`... | 1-2 c/u |

(El resto, 1 función cada uno: `core_webservice_get_site_info`, `core_get_component_strings`, `core_my_view_page`, `core_question_update_flag`, `core_h5p_get_trusted_h5p_file`, `core_table_get_dynamic_table_content`, `editor_tiny_get_configuration`, `report_insights_*`, `gradereport_grader_*`, `gradereport_singleview_*`, `mod_label/url/page/resource/folder/book/imscp/choice` `get_*_by_courses` + `view_*`, `block_starredcourses_*`, `block_recentlyaccesseditems_*`.)

> [!note] Cada actividad soportada por la app expone el mismo trío
> `mod_X_get_X_by_courses` (listado con metadatos, filtrado por matrícula/visibilidad) + `mod_X_view_X` (marca visto + actualiza completado) + `mod_X_get_X_access_information` (capabilities del usuario sobre esa instancia: `canviewgrades`, `cansubmit`...). Es un patrón que merece replicarse.

## 2. Descubrimiento y versionado (`tool_mobile`)

Código en `admin/tool/mobile/` (`classes/api.php`, `classes/external.php`, `settings.php`, `lib.php`, `launch.php`, `autologin.php`, `mobile.webmanifest.php`, `subscription.php`).

### 2.1 `tool_mobile_get_public_config` (sin autenticar) [código: `api::get_public_config`]

Es **lo primero que pide la app** al escribir la URL del sitio. Devuelve (selección): `wwwroot`, `httpswwwroot`, `sitename`, `guestlogin`, `rememberusername`, `authloginviaemail`, `registerauth`, `forgottenpasswordurl`, `authinstructions`, `authnoneenabled`, `enablewebservices`, `enablemobilewebservice`, `maintenanceenabled`, `maintenancemessage`, `mobilecssurl`, `tool_mobile_disabledfeatures`, `country`, `agedigitalconsentverification`, `autolang`, `lang`, `langmenu`, `langlist`, `locale`, **`tool_mobile_minimumversion`**, `tool_mobile_iosappid`, `tool_mobile_androidappid`, `tool_mobile_setuplink`, `tool_mobile_qrcodetype`, `supportpage`, `supportavailability`, `supportname/supportemail`, `showloginform`, **`typeoflogin`**, `launchurl`, `logourl`, `compactlogourl`, `identityproviders` (lista de OAuth2/OIDC con `name`, `iconurl`, `url`), y la versión del sitio (`version`/`release`, ver 2.2).

### 2.2 `core_webservice_get_site_info` (autenticada) [código: `webservice/externallib.php`]

Primer llamado con token. Devuelve el "perfil" del usuario y las capacidades del servicio:

| Campo | Notas |
|---|---|
| `sitename`, `siteurl`, `siteid` | Identidad del sitio |
| `userid`, `username`, `firstname`, `lastname`, `fullname`, `lang`, `userpictureurl` | Usuario actual |
| **`functions[]` (`name`, `version`)** | **Las funciones que el token puede llamar**: la app habilita/oculta features comprobando esta lista (por eso funciones ausentes degradan la UI sin error) |
| `downloadfiles`, `uploadfiles` | Flags del servicio |
| `release`, `version` | Solo si el servicio es el móvil oficial: la app adapta comportamiento por **versión de servidor** |
| `advancedfeatures[]` | `{name,value}` de `enablecompetencies`, `enablebadges`, `enablenotes`, `enableblogs`, `enablecalendar`, `usecomments`, `mnet_dispatcher_mode`... |
| `usercanmanageownfiles`, `userquota`, `usermaxuploadfilesize` | Límites de subida |
| `userhomepage`, `userhomepageurl` | Página de inicio (con hook `extend_default_homepage`, 4.5: `HOMEPAGE_URL`) |
| `sitecalendartype`, `usercalendartype`, `userissiteadmin`, `theme`, `limitconcurrentlogins`, `usersessionscount`, `policyagreed` | Preferencias y políticas |
| `userprivateaccesskey` | Clave `get_user_key('core_files', ...)` para `tokenpluginfile.php` (descarga de ficheros autenticada por clave en la URL) |
| `mobilecssurl` | CSS corporativo para la app |

### 2.3 Versión mínima y compatibilidad

| Mecanismo | Dónde | Cómo funciona |
|---|---|---|
| Versión mínima de la app | Ajuste `tool_mobile/minimumversion` (texto, p. ej. `4.1.0`) [código `settings.php:147`] | La app compara su versión con `tool_mobile_minimumversion` del `get_public_config` y fuerza actualizar (**la comparación ocurre en el cliente**) |
| `tool_mobile/disabledfeatures` | Lista separada por comas de claves como `$mmCourseDelegate_mmaModForum`, `NoDelegate_SiteBlocks`... (`api::get_features_list()` construye las claves: 21 módulos soportados `assign, bigbluebuttonbn, book, choice, data, feedback, folder, forum, glossary, h5pactivity, imscp, label, lesson, lti, page, quiz, resource, scorm, url, wiki, workshop`) | Permite al admin **apagar funciones en la app** sin tocar el servidor |
| `tool_mobile_get_config` (autenticado) | `api::get_config($section)` | `forcelogout`, `disabledfeatures`, `custommenuitems`, `customlangstrings`, `filetypeexclusionlist`, `apppolicy`, `autologin*`, `autologouttime` |
| Estado de compat. al subir un WS | Funciones **deprecadas con alias** (p. ej. `mod_quiz_get_user_attempts` conservado ocultando `NOT_STARTED`) | El servidor mantiene viejas funciones mientras haya apps antiguas |
| `get_potential_config_issues()` | `api.php:680` | Chequeo en la página de admin: HTTPS, certificados, `enablemobilewebservice`, cuota de ficheros... |

> [!warning] Sin versionado de contrato formal
> No existe número de versión de API: el contrato es **"función existe en `get_site_info().functions` con tal nombre"**, más las firmas externas (parámetros/retornos tipados) y la versión del sitio. Las rupturas se gestionan deprecando y manteniendo alias durante varias versiones ([[moodle-profundo-historia-4x-a-5x]]).

## 3. Autenticación: tokens y los 4 caminos de login

### 3.1 Modelo de token [código: `lib/external/classes/util.php::generate_token_for_current_user`, tabla `external_tokens`]

- Un token **permanente** (`EXTERNAL_TOKEN_PERMANENT`, 32 hex = `md5(uniqid(rand))`) por (usuario, servicio) que se **reutiliza** si sigue válido; se borra si: su `sid` ya no tiene sesión, `validuntil` pasó, o la IP no encaja con `iprestriction`.
- Duración: `$CFG->tokenduration` (por defecto **12 semanas** `12 * WEEKSECS`; `admin/settings/security.php:135-137`). Si el token se crea con duración, `validuntil = timecreated + tokenduration`.
- Capacidades que permiten crear token: `moodle/webservice:createmobiletoken` (solo para el servicio móvil oficial) o `moodle/webservice:createtoken` (otros servicios y no administradores). **Los administradores solo obtienen token móvil si tienen `createmobiletoken`**; el autologin lo prohíbe expresamente a admins.
- `privatetoken`: segundo secreto (el de "claves privadas", base de `get_autologin_key`); **solo se devuelve si la petición es HTTPS y el usuario no es admin** (`login/token.php`, `launch.php`).
- Servicio con `restrictedusers`: exige fila en `external_services_users` (con `validuntil` e `iprestriction` propios) y `requiredcapability` opcional.

### 3.2 Camino A - usuario/clave: `login/token.php`

POST `username`, `password`, `service` (+ `appsitecheck=1` para un ping `{"appsitecheck":"ok"}`). Flujo [código]: `enablewebservices` -> `authenticate_user_login()` -> rechaza usuario restaurado sin clave, sitio en mantenimiento (salvo `moodle/site:maintenanceaccess`), invitado, no confirmado, contraseña caducada (`auth->password_expire`) -> `enrol_check_plugins` -> servicio activo (`external_services.enabled=1`) -> token. Respuesta JSON: `{"token": "...", "privatetoken": "..."|null}`. Cabecera `Access-Control-Allow-Origin: *`; `NO_MOODLE_COOKIES`. Errores: `invalidlogin`, etc., como JSON `{error, errorcode}` (formato de excepción WS).

### 3.3 Camino B - navegador / SSO (`typeoflogin = 2` o `3`): `admin/tool/mobile/launch.php`

1. La app abre `launch.php?service=moodle_mobile_app&passport=<aleatorio>&urlscheme=moodlemobile[&oauthsso=<id>]` en navegador (externo o embebido).
2. `launch.php` guarda una cookie `tool_mobile_launch` (15 min) y obliga a `require_login`; si `oauthsso` va a `/auth/oauth2/login.php`.
3. Con el usuario autenticado en el IdP (SAML, OIDC, CAS vía plugin...), genera el token y redirige a **`moodlemobile://token=<base64(siteid:::token[:::privatetoken])>`** con `siteid = md5(wwwroot + passport)` (el *passport* evita que otra app reciba el token; ejemplo de protección tipo PKCE sin llamarlo así).
4. `urlscheme` se valida por regex (`^[a-zA-Z][a-zA-Z0-9-+.]*$`) y puede forzarse con `tool_mobile/forcedurlscheme` (apps de marca blanca).
5. En iOS o con `confirmed` muestra una página con enlace "abrir la app" (`#launchapp` auto-click).

> [!tip] Este es el camino recomendado para SSO empresarial y evita que la app vea contraseñas. Los tres valores de `typeoflogin`: `LOGIN_VIA_APP = 1`, `LOGIN_VIA_BROWSER = 2`, `LOGIN_VIA_EMBEDDED_BROWSER = 3`.

### 3.4 Camino C - clave de autologin (`tool_mobile_get_autologin_key` + `admin/tool/mobile/autologin.php`)

Para abrir páginas web del sitio dentro de la app **ya logueada** (p. ej. un recurso sin versión móvil): la app llama a `get_autologin_key(privatetoken)` y abre `autologin.php?userid=...&key=...&urltogo=...`. Condiciones [código `api::check_autologin_prerequisites`]: WS y servicio móvil activos, **HTTPS obligatorio**, **no admins**. La clave es `create_user_key('tool_mobile', userid, null, ip, validuntil)` con `LOGIN_KEY_TTL = 60 s`, vinculada a la IP del cliente, **de un solo uso** (se borra al validar) y se limita la frecuencia por `autologinmintimebetweenreq` (60 s-1 h). `autologin.php` hace `complete_user_login`, aplica el límite de logins concurrentes y redirige (`urltogo` validado como `PARAM_LOCALURL`).

### 3.5 Camino D - QR de login (`qrcodetype = 2`)

El QR se genera en la página de administración de `tool_mobile` (según `tool_mobile/qrcodetype`; si también se ofrece al usuario en su perfil no se verificó): `QR_CODE_DISABLED = 0`, `QR_CODE_URL = 1` (solo URL del sitio), `QR_CODE_LOGIN = 2` (URL + clave). La clave es `create_user_key('tool_mobile/qrlogin', ...)` con TTL `qrkeyttl` (por defecto 600 s) y restricción opcional de IP (`qrsameipcheck`). La app llama a **`tool_mobile_get_tokens_for_qr_login(qrloginkey, userid)`**: exige `qrcodetype=2`, **User-Agent con `MoodleMobile`** (`core_useragent::is_moodle_app()`), HTTPS, no admin; valida y borra la clave; crea el token del servicio móvil.

### 3.6 Suscripción/branding

`tool_mobile_validate_subscription_key`, `subscription.php`, `MOODLE_APPS_PORTAL_URL = https://apps.moodle.com`: el servicio de apps de Moodle HQ (notificaciones push gestionadas, límites del plan) [código]. Los detalles comerciales del portal **no se verificaron**.

## 4. "Addons" y contenido dinámico (`db/mobile.php`)

### 4.1 Declaración

Un plugin crea `db/mobile.php` con `$addons = [ 'nombre' => [ 'handlers' => [...], 'lang' => [[cadena, componente], ...], 'dependencies' => [...] ] ]`. Ejemplo real en 5.0 (único `db/mobile.php` del árbol, `mod/subsection/db/mobile.php`):

```php
$addons = [
  'mod_subsection' => [
    'handlers' => [
      'subsection' => [
        'delegate' => '',            // sin delegado; el JS se registra solo
        'init'     => 'mobile_init', // método estático en \mod_subsection\output\mobile
        'styles'   => ['url' => $CFG->wwwroot.'/mod/subsection/mobileapp/styles.css', 'version' => '1'],
      ],
    ],
  ],
];
```

- `tool_mobile\api::get_plugins_supporting_mobile()` recorre **todos los tipos de plugin** con fichero `db/mobile.php` (solo `auth` si el usuario no está logueado, para no filtrar addons a anónimos), y por cada addon devuelve `component`, `version`, `addon`, `dependencies`, `handlers` (JSON), `lang` (cadenas traducidas **a todos los idiomas instalados**), y `fileurl/filehash(sha1)/filesize` si existe el paquete `plugin/mobile/<addon>.zip`. Resultado cacheado en `tool_mobile/plugininfo` (claves `mobileplugins` / `authmobileplugins`).
- El contenido lo sirve `tool_mobile_get_content(component, method, args)`, que ejecuta `\<componente>\output\mobile::<method>($args)` y retorna `templates` (Mustache/Ionic), `javascript`, `otherdata`, `files`. En `mod_subsection` `mobile_init` devuelve el JS que registra el *handler* (`CoreCourseModuleDelegate`...).
- Para el usuario final, el admin ve cada addon en la lista de funciones de `tool_mobile` (`sitePlugin_<componente>_<addon>`).

> [!important] 5.0 ya no usa addons para los plugins del core
> UPGRADING 4.5/5.0: "Mobile support via plugin has been removed as it is now natively available in the Moodle App" (`mod_bigbluebuttonbn`) y de `mod_chat/survey` (retirados). `mod_subsection` mantiene `db/mobile.php` **solo para apps < 4.5** (la versión actual de la app trae soporte nativo). Las "remote addons" quedan para plugins de terceros que quieran UI propia dentro de la app, pero el mecanismo (JS inyectado, `CoreXxxProvider` del contexto `this`) está en modo mantenimiento [juicio propio, parcialmente verificado].

### 4.2 Otras puertas específicas de móvil

| Pieza | Evidencia |
|---|---|
| `tool_mobile_call_external_functions` | Ejecuta **varias funciones externas en una petición** (`requests[]` con `function`, `arguments`, `settingraw`, `settingfilter`...) para reducir latencia; devuelve `responses[]` con `error`/`data`/`exception` por llamada [código `external.php:496-518`] |
| `core_get_component_strings` | La app descarga cadenas de idioma de un componente (`lang`) |
| `tokenpluginfile.php` | Descarga de ficheros con `?token=` en la URL; la app reescribe `@@PLUGINFILE@@` a `webservice/pluginfile.php/...?token=` [código en raíz; semántica de la reescritura **no verificada en la app**] |
| `mobile.webmanifest.php` | Manifiesto PWA |
| Smart app banners | `tool_mobile/enablesmartappbanners`, `iosappid`, `androidappid`, `setuplink`; hook `before_standard_head_html_generation` en `admin/tool/mobile/db/hooks.php` inserta `<meta name="apple-itunes-app">` [código] |
| `filetypeexclusionlist`, `forcelogout`, `autologouttime` | Políticas empujadas a la app |

## 5. Notificaciones push (`message_airnotifier`)

[código: `message/output/airnotifier/`]

| Tema | Detalle |
|---|---|
| Registro de dispositivo | `core_user_add_user_device(appid, name, model, platform, version, pushid, uuid)`; `core_user_update_user_device_public_key`; `core_user_remove_user_device` (5.0.7: parámetro opcional `userid`); `message_airnotifier_enable_device`, `message_airnotifier_get_user_devices`, `message_airnotifier_is_system_configured`, `message_airnotifier_are_notification_preferences_configured`. Tabla `user_devices` (`pushid`, `platform`, `publickey`) + tabla propia de airnotifier (`message_airnotifier_devices` por dispositivo, flag `enable`) |
| Procesador de mensajería | `message_output_airnotifier::send_message()`: construye `$extra` (copia del mensaje + `userfromid`, `userfromfullname`, `usertoid`, `site = md5(wwwroot + username)`, `date`, `notification`, `sitefullname`, `siteshortname`, `wwwroot`, `smallmessage` sin HTML; **se borran `fullmessage*`**) y por cada dispositivo habilitado hace `POST {airnotifierurl}:{port}/api/v2/push/` con cabeceras `X-AN-APP-NAME` y `X-AN-APP-KEY` y cuerpo `{device: platform, token: pushid, extra}`; timeout 2 s |
| Servidor intermedio | **AirNotifier** (proyecto open source). Por defecto `https://messages.moodle.net` (`message_airnotifier_manager::AIRNOTIFIER_PUBLICURL`): infraestructura de Moodle HQ que habla con APNs (iOS) y FCM (Android). El sitio **no habla directamente con Apple/Google** |
| Cifrado de extremo a extremo | Si `encryptnotifications=1` y el dispositivo envía `publickey`, el payload sensible (`userfromfullname`, `userfromid`, `sitefullname`, `smallmessage`, `subject`, `contexturl`) se cifra con **libsodium sealed box** (`sodium_base642bin`); si el dispositivo no soporta cifrado se omite o se envía según `encryptprocessing` (`ENCRYPT_UNSUPPORTED_NOT_SEND = 0`, `ENCRYPT_UNSUPPORTED_SEND = 1`). El servidor push solo ve metadatos, y `alert` se pone a `null` si va cifrado |
| Límite de tamaño | Si el JSON supera 4000 bytes, `smallmessage` se sustituye por una cadena genérica ("ver notificación") |
| Limpieza | Si AirNotifier responde 404 `Unregistered token` se borra el dispositivo (`user_remove_user_device`) |
| Preferencias | `message_provider_*_enabled` y preferencias por usuario; `core_message_get_user_notification_preferences` + `core_message_message_processor_config_form` |
| Popup interno | `message_popup_get_popup_notifications`, `message_popup_get_unread_popup_notification_count` (campana in-app) |

**MoodleNet** (`admin/tool/moodlenet`, `lib/classes/moodlenet/`, `moodlenet/shareprogress.php`): *no es push*. Es la integración para **compartir/importar recursos** con la plataforma MoodleNet (`core_moodlenet_send_activity`, `core_moodlenet_get_share_info_activity`, `tool_moodlenet_verify_webfinger`, `tool_moodlenet_search_courses`; `$plugin->maturity = MATURITY_ALPHA` en `tool_moodlenet`). `share_activity()` se eliminó en 5.0 a favor de `share_resource()`.

## 6. Subconjunto mínimo propuesto para una app móvil nueva

Criterio: lo que una app de estudiante necesita para el **bucle principal "ver cursos -> ver contenido -> entregar/rendir -> ver notas -> comunicarse"**, usando la **nomenclatura REST** (no hace falta copiar nombres de funciones externas de Moodle).

### 6.1 Fase 0 - arranque, identidad y sesión (obligatorio)

| Capacidad | Equivalente Moodle | Notas |
|---|---|---|
| Descubrimiento del sitio | `tool_mobile_get_public_config` | `GET /api/public/config` (sin auth): nombre, logo, `loginType`, IdPs OIDC, `minAppVersion`, soporte, idiomas, mantenimiento |
| Info del usuario y capacidades | `core_webservice_get_site_info` | `GET /api/me` + **lista de features habilitadas** (reemplaza la lista `functions[]`); incluir `serverVersion`, límites de subida, política aceptada |
| Login por contraseña | `login/token.php` | `POST /api/auth/token` (access + refresh token; mejora sobre token permanente de 12 semanas) |
| Login SSO (PKCE) | `launch.php` + passport | `Authorization Code + PKCE` con esquema de app (`custom scheme`/`universal link`) |
| Login por QR | `get_tokens_for_qr_login` | clave de un solo uso y TTL corto |
| Configuración autenticada | `tool_mobile_get_config` | features deshabilitadas, menú, políticas, cierre de sesión forzado |
| Registro/baja de dispositivo push | `core_user_add_user_device` / `remove` | `POST /api/devices` |
| Preferencias de usuario | `core_user_get/set_user_preferences` | |
| Aceptación de políticas | `core_user_agree_site_policy`, `tool_policy_*` | |
| Cadenas i18n | `core_get_component_strings` | o paquetes de idioma estáticos |

### 6.2 Fase 1 - aprendizaje del estudiante (MVP)

| Dominio | Funciones Moodle de referencia | Capacidades mínimas de la API nueva |
|---|---|---|
| Cursos | `core_enrol_get_users_courses`, `core_course_get_enrolled_courses_by_timeline_classification`, `core_course_get_recent_courses`, `core_course_set_favourite_courses`, `core_course_get_contents`, `core_course_get_course_module`, `core_course_view_course`, `core_course_get_updates_since`, `core_course_check_updates`, `core_course_get_user_navigation_options` | Listado por clasificación (en curso/futuro/pasado/favoritos), contenido del curso **con delta/`updatedSince`** (clave para modo offline) y "visto" |
| Finalización | `core_completion_get_activities_completion_status`, `..._update_activity_completion_status_manually`, `..._get_course_completion_status` | |
| Calendario | `core_calendar_get_action_events_by_timesort` (timeline), `..._get_calendar_monthly_view`, `..._upcoming_view`, `..._create/delete_calendar_events` | Vista "próximas entregas" y mensual |
| Tareas (assign) | `mod_assign_get_assignments`, `..._get_submission_status`, `..._save_submission`, `..._submit_for_grading`, `..._start_submission`, `..._view_assign` | Entrega con archivos y texto, borrador/envío |
| Cuestionarios | `mod_quiz_get_quizzes_by_courses`, `..._get_quiz_access_information`, `..._start_attempt`, `..._get_attempt_data`, `..._save_attempt`, `..._process_attempt`, `..._get_attempt_review`, `..._get_user_quiz_attempts`, `..._get_user_best_grade` | Intento con autoguardado y envío; tipos de pregunta básicos |
| Foros | `mod_forum_get_forums_by_courses`, `..._get_forum_discussions`, `..._get_discussion_posts`, `..._add_discussion`, `..._add_discussion_post`, `..._set_subscription_state`, `..._mark_posts_read` | |
| Recursos | `mod_resource/page/url/folder/book/label` `get_*_by_courses` + `view_*` | Descarga de archivos autenticada |
| Ficheros | `core_files_get_files`, `core_files_get_unused_draft_itemid`, subida a `webservice/upload.php` | Subida multipart a borrador |
| Calificaciones | `gradereport_user_get_grade_items`, `core_grades_get_gradeitems`, `gradereport_overview_get_course_grades` | Notas por curso/ítem |
| Mensajería | `core_message_get_conversations`, `..._get_conversation_messages`, `..._send_messages_to_conversation`, `..._mark_all_conversation_messages_as_read`, `..._get_unread_conversations_count`, `message_popup_get_popup_notifications`, `core_message_mark_notification_read` | Conversaciones + notificaciones |
| Perfil y participantes | `core_user_get_course_user_profiles`, `core_enrol_get_enrolled_users` | |
| Búsqueda | `core_course_search_courses`, `core_search_get_results` | |
| Privacidad | `tool_dataprivacy_*` (solicitud de exportación/borrado) | requisito legal |

### 6.3 Fase 2 (diferible)

`mod_lesson`, `mod_workshop`, `mod_scorm`, `mod_h5pactivity`, `mod_wiki`, `mod_glossary`, `mod_data`, `mod_feedback`, `mod_choice`, `mod_lti`, `mod_bigbluebuttonbn` (join URL), competencias (`core_competency_*`, `tool_lp_*`), insignias, blogs, notas privadas, xAPI, `core_reportbuilder_*`, IA (`core_ai_*`), `core_my_view_page`, bloques del dashboard.

### 6.4 Fase 3 - docente (si la app lo cubre)

`mod_assign_list_participants/get_submissions/save_grade(s)/lock/unlock/revert/extensions`, `core_grades_grader_gradingpanel_*`, `gradereport_grader_get_users_in_report`, `mod_forum_set_pin_state/lock_state`, `core_message_create_contact_request` etc.

> [!tip] Cálculo
> El subconjunto de la **Fase 0 + Fase 1** ronda **~130 funciones** de las 425 de Moodle (≈30 %; estimación propia sumando las filas de las tablas, no un conteo exacto). Con un enfoque REST orientado a recursos (en lugar del patrón `get_X_by_courses` + `view_X` por actividad) se reduce a **~60-70 endpoints**.

## Lecciones para la nueva plataforma

1. **Publica el contrato como OpenAPI y una lista de "features habilitadas"** (`GET /api/me/features`), análoga a `get_site_info().functions`: la app decide qué pantallas mostrar según permisos/plugins instalados, no según la versión del servidor. Añade `serverApiVersion` semántico para cuando sí haga falta.
2. **Endpoint público `config` sin autenticar** para bootstrap (nombre, logo, tipo de login, IdPs, versión mínima de app, mantenimiento, soporte). Replicar `tool_mobile_minimumversion` como `minAppVersion` + `recommendedAppVersion` y **también devolver HTTP 426 Upgrade Required** (Moodle solo lo valida en cliente).
3. **Mejora del modelo de token**: Moodle usa un token opaco de larga vida (12 semanas) reutilizado y un `privatetoken` aparte. En Spring Boot usar OAuth2/OIDC: *access token* corto (JWT, 15-60 min) + *refresh token* rotativo y revocable por dispositivo (`user_devices`), PKCE para SSO, y reservar un "private key" solo para URLs de ficheros firmadas.
4. **SSO por navegador con `passport`/`state`+PKCE**, nunca contraseña en la app: es el camino C de Moodle y el único válido para SAML/OIDC empresariales. Esquema de app configurable por marca blanca (`forcedurlscheme`) y *universal/app links*.
5. **Claves de un solo uso, vinculadas a IP, con TTL corto** (60 s autologin; 600 s QR) y **prohibidas para administradores**. Aplicar el mismo criterio a enlaces mágicos y QR.
6. **Operación por lotes** (`tool_mobile_call_external_functions`): ofrecer `POST /api/batch` o GraphQL/BFF para reducir viajes en redes móviles.
7. **Contrato de sincronización offline**: `get_updates_since` / `check_updates` de Moodle son la pieza clave; en el nuevo diseño: ETag/`If-Modified-Since`, `updatedSince=<timestamp>` en todos los listados y **idempotencia** (`Idempotency-Key`) en las mutaciones que la app encola offline (entregas, mensajes, respuestas de cuestionario).
8. **Patrón por actividad**: `X.list(byCourses)`, `X.markViewed`, `X.accessInformation` (capabilities) -> en REST: `GET /courses/{id}/activities`, `POST /activities/{id}/views`, `GET /activities/{id}/permissions`. La marca "visto" alimenta completado y analítica.
9. **Push**: separar `PushGateway` como puerto. Moodle delega en AirNotifier (de Moodle HQ por defecto) y soporta cifrado E2E opcional; la nueva plataforma debe permitir FCM/APNs directos o un gateway propio, **payloads sin contenido sensible por defecto** (solo `id` + "tienes una notificación" y la app descarga por API autenticada), limitar a ~4 KB, y limpiar tokens inválidos al recibir 404/410.
10. **Extensibilidad de UI en cliente móvil**: Moodle permitía "remote addons" (JS inyectado desde el servidor) y está retirándolos. No construir ese mecanismo: preferir **UI declarativa/Server-Driven UI limitada** (esquemas JSON de formularios y listas) o webview con autologin para casos raros.
11. **Política de deprecación visible al cliente**: cabeceras `Deprecation`/`Sunset` (RFC 8594) y mantener alias durante >= 2 versiones, como hace Moodle con `mod_quiz_get_user_attempts`.
12. **Seguridad de ficheros**: `tokenpluginfile.php` y `userprivateaccesskey` ponen un secreto en la URL; en la nueva plataforma usar URLs firmadas de corta duración (S3/MinIO presigned) o cabecera `Authorization`.

## Rutas clave en el código

| Ruta | Contenido |
|---|---|
| `lib/db/services.php` (~línea 3317 `$services`) | Declaración del servicio `moodle_mobile_app` y de las ~750 funciones |
| `lib/moodlelib.php:566` | `define('MOODLE_OFFICIAL_MOBILE_SERVICE', 'moodle_mobile_app')` |
| `webservice/externallib.php` (`get_site_info`) | Perfil del sitio/usuario para la app |
| `lib/external/classes/util.php` (`generate_token_for_current_user`) | Emisión/reutilización de tokens |
| `login/token.php` | Login por usuario y contraseña |
| `admin/tool/mobile/{launch.php,autologin.php,lib.php,settings.php,subscription.php,mobile.webmanifest.php}` | SSO, autologin, ajustes, PWA |
| `admin/tool/mobile/classes/{api.php,external.php,hook_callbacks.php}` | `get_public_config`, `get_config`, claves, `get_plugins_supporting_mobile`, `get_content`, `call_external_functions` |
| `admin/tool/mobile/db/{services.php,hooks.php,caches.php}` | Funciones y caches |
| `mod/subsection/db/mobile.php`, `mod/subsection/classes/output/mobile.php`, `mod/subsection/mobileapp/` | Único ejemplo de addon en 5.0 |
| `message/output/airnotifier/{message_output_airnotifier.php,classes/manager.php,externallib.php,settings.php}` | Push |
| `lib/classes/useragent.php` (`is_moodle_app`) | Detección de la app por User-Agent `MoodleMobile` |
| `admin/settings/security.php` (`tokenduration`) | Caducidad de tokens (12 semanas) |
| `admin/tool/moodlenet/`, `lib/classes/moodlenet/`, `moodlenet/` | Integración MoodleNet (compartir recursos) |
