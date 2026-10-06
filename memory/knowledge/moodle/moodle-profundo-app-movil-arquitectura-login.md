---
tipo: conocimiento
estado: vigente
fecha: 2026-10-06
tags: [moodle, moodle5, profundo, app-movil]
---

# App móvil oficial - Arquitectura, login y transporte WS (leído del código de la app)

Parte del mapa [[moodle-00-mapa]]. **Sustituye con evidencia** las partes reconstruidas "a ciegas" en [[moodle-profundo-contrato-app-movil-api]] y complementa [[moodle-ejecucion-api-webservices]] (pruebas en vivo). Continúa en [[moodle-profundo-app-movil-funciones-ws]] (inventario de funciones) y [[moodle-profundo-app-movil-offline-sync-push]] (offline, sync, push). Relacionadas: [[moodle-autenticacion-sesiones]], [[moodle-webservices-api-externa]], [[moodle-seguridad-privacidad]], [[moodle-sintesis-nueva-plataforma]].

> [!info] Fuentes
> **[código app]** = `moodlehq/moodleapp` HEAD `9d52da9` (2026-10-06), `package.json` versión `5.3.0`, `moodle.config.json` `versioncode 53000`; leído en `scratchpad/moodleapp_src` (rutas relativas a `src/`). **[código servidor]** = Moodle 5.0.11. **[observado]** = medido en la instancia del laboratorio ([[moodle-ejecucion-api-webservices]]). **[no verificado]** = inferencia no contrastada. No se compiló ni ejecutó la app.

## 1. Arquitectura de la app

### 1.1 Pila tecnológica [código app, `package.json`]

| Capa | Tecnología |
|---|---|
| UI | **Ionic 8.8** sobre **Angular 20.3** (componentes standalone + módulos por feature), TypeScript 5.9, RxJS 7.8, `@ngx-translate` 18 |
| Contenedor nativo | **Apache Cordova** (no Capacitor): `cordova-android 15`, `cordova-ios 8.1`, plugins propios `@moodlehq/cordova-plugin-*` (advanced-http, file-transfer, inappbrowser, qrscanner, zip, chooser...), `cordova-plugin-customurlscheme` (esquema `moodlemobile://`), `@moodlehq/phonegap-plugin-push` (FCM/APNs), `cordova-plugin-local-notification` |
| BD local | **SQLite** nativo (`cordova-sqlite-storage` vía `@awesome-cordova-plugins/sqlite`, `core/services/db.ts:241`); en navegador/PWA un emulador **wa-sqlite sobre IndexedDB** (`core/features/emulator/classes/wa-sqlite-object.ts:100`) |
| Secretos | Tokens en **almacén seguro nativo** (`secureStorage` plugin; en navegador cae a `localStorage`, `core/features/emulator/classes/SecureStorage.ts:42`); migración desde tabla `sites_2` en `core/services/sites.ts:2441` |
| HTTP | Plugin nativo `advanced-http` (`core/initializers/initialize-native-http.ts`) en móvil, `HttpClient` de Angular en web |
| Pruebas | Jest 30 + Behat (`local_moodleappbehat`, plugin de servidor para pruebas) |

Tamaño aproximado: 817 ficheros `.ts` en `src/core` y 897 en `src/addons` (cuenta propia de `find`).

### 1.2 Estructura de directorios [código app]

| Directorio | Contenido |
|---|---|
| `src/core/services/` | Servicios singleton transversales: `ws.ts` (transporte), `sites.ts` (sitios/sesión), `filepool.ts` (ficheros), `sync.ts`, `cron.ts`, `network.ts`, `lang.ts`, `db.ts`, `app-db.ts`, `urlschemes.ts`, `local-notifications.ts`, `file.ts`... |
| `src/core/classes/` | `sites/` (clases `UnauthenticatedSite` -> `AuthenticatedSite` -> `Site`), `database/`, `base-sync.ts`, `delegate.ts`, `errors/` |
| `src/core/features/` | 29 "features" núcleo: `login`, `course`, `courses`, `mainmenu`, `grades`, `user`, `h5p`, `fileuploader`, `pushnotifications`, `siteplugins`, `comments`, `rating`, `tag`, `question`, `search`, `dataprivacy`, `policy`, `reminders`, `xapi`, `block`, `autologout`, `emulator`... |
| `src/addons/` | Funcionalidad "opcional": `mod/*` (25 módulos de actividad), `messages`, `notifications`, `calendar`, `badges`, `competency`, `blog`, `notes`, `privatefiles`, `coursecompletion`, `block/*`, `qtype/*` y `qbehaviour/*` (motor de preguntas), `messageoutput/airnotifier`, `report/*`, `storagemanager`, `remotethemes` |
| `src/core/initializers/` | Arranque ordenado: BD, servicios, restaurar sesión, esquema URL, red, pantalla... |

### 1.3 Patrones de diseño

- **Singleton por servicio** con `makeSingleton(Clase)` (`@singletons`): `CoreSites`, `CoreWS`, `CoreFilepool`... accesibles estáticamente.
- **Delegates + handlers** (`core/classes/delegate.ts`): cada feature registra *handlers* (módulo de curso, opción de curso, menú principal, enlaces de contenido, click de push, cron de sync, prefetch) y un delegate decide cuál aplica. Cada handler puede ser apagado por el admin con `isFeatureDisabled(featurePrefix + handler.name)` (`delegate.ts:310`, ver 3.3).
- **Una BD por sitio**: BD global `MoodleMobile` (tabla `sites_2`, cola de filepool, cron, config) + BD `Site-<siteId>` por cuenta (`core/classes/sites/site.ts:124`), con `siteId = md5(siteUrl + username)` (`core/services/sites.ts:1010`). Las tablas por addon (`addon_mod_quiz_attempts`...) se crean al registrar el esquema del sitio ([[moodle-profundo-app-movil-offline-sync-push]]).
- **Plugins en el servidor** ("site plugins"): `tool_mobile_get_plugins_supporting_mobile` + `tool_mobile_get_content` (`core/features/siteplugins/services/siteplugins.ts:222,304`). Ya descrito en [[moodle-profundo-contrato-app-movil-api]] sección 4.
- **`wsOverrides`**: la configuración de la app (`moodle.config.json`, apps de marca blanca) puede aplicar **parches JSON** a respuestas WS en el cliente (`core/classes/sites/unauthenticated-site.ts:528-545`). Sirve para corregir servidores sin tocarlos.

### 1.4 Transportes que usa la app contra el servidor [código app + servidor]

| Transporte | Ruta del servidor | Uso | Referencia app |
|---|---|---|---|
| **REST clásico** | `POST {site}/webservice/rest/server.php?moodlewsrestformat=json` con `wstoken`, `wsfunction` y parámetros `application/x-www-form-urlencoded` | **Toda** llamada autenticada | `core/services/ws.ts:107-135`, `ws.ts:739` |
| **AJAX sin login** | `POST {site}/lib/ajax/service-nologin.php?info=<fn>&lang=<lang>` cuerpo JSON `[{index:0,methodname,args}]`; con `GET &args=` como fallback si hay redirecciones | Pre-login: `tool_mobile_get_public_config`, `core_auth_*`, `auth_email_*` | `ws.ts:442-503`, `unauthenticated-site.ts:319-363` |
| **Token** | `POST {site}/login/token.php?lang=` (`username`,`password`,`service`) | Login por credenciales | `core/services/sites.ts:762-850` |
| **Subida** | `POST {site}/webservice/upload.php` (multipart; `token`, `filearea=draft`, `itemid=0`) | Ficheros a borrador | `ws.ts:1040-1100` |
| **Descarga** | `webservice/pluginfile.php/...?token=...&offline=1&lang=` o `tokenpluginfile.php/<userprivateaccesskey>/...` | Ficheros de curso | `core/static/url.ts:648-681` |
| **SSO navegador** | `{site}/admin/tool/mobile/launch.php` y retorno por esquema `moodlemobile://token=...` | Login SSO/IdP | `login-helper.ts:611-690`, `1000-1052` |
| **Autologin web** | `tool_mobile_get_autologin_key` + `.../autologin.php?userid&key&urltogo` | Abrir páginas web dentro de la sesión | `core/classes/sites/site.ts:690-730` |
| **Referer** | `{site}/admin/tool/mobile/referer.php?url=` (solo servidor >= 5.2) | Abrir enlaces conservando el referer | `core/static/url.ts:1100`, `site.ts:924` |

> [!note] `referer.php` no existe en 5.0.11
> `ls admin/tool/mobile/` en el servidor del vault no lo contiene; la app solo lo usa si `isVersionGreaterEqualThan('5.2')` (`site.ts:925`).

## 2. Capa de transporte WS: `CoreWS` + `CoreAuthenticatedSite`

### 2.1 Una petición típica, paso a paso [código app]

1. El feature llama `site.read('mod_x_get_y', params, preSets)` o `site.write(...)` (`authenticated-site.ts:341,372`). `read` activa por defecto caché (`getFromCache`, `saveToCache`, `reusePending`); `write` los desactiva (`emergencyCache=false`) (`authenticated-site.ts:355-392`).
2. `requestObservable` (`authenticated-site.ts:421`): rechaza si el sitio está "logged out" (salvo `core_user_remove_user_device`, `:108`), si el dispositivo está offline y el sitio tiene `NoDelegate_CoreOffline`, **y si la función no está en `functions[]`** (`:441`).
3. Añade `moodlewssettingfilter` y `moodlewssettingfileurl` (filtrado de texto y reescritura de URL `@@PLUGINFILE@@`, `:476-477`) y `moodlewssettinglang` (`:851`); convierte todos los valores a string (`CoreWS.convertValuesToString`, `ws.ts:168`).
4. `cacheId = md5(método + args ordenados)`; fusiona peticiones idénticas en vuelo (`getOngoingRequest`, `:520`).
5. `performRequest` (`:575`): intenta caché (válida si no expiró); si no, `getFromWS`. Emite el valor y, con *stale-while-revalidate*, vuelve a pedirlo en segundo plano (`updateInBackground`).
6. `callOrEnqueueWS` -> **cola de peticiones**: si `tool_mobile_call_external_functions` está disponible, agrupa hasta `wsrequestqueuelimit = 10` peticiones o espera `wsrequestqueuedelay = 100 ms` (`moodle.config.json:106-107`) y las envía en un solo POST (`processRequestQueue`, `:948-1060`). Con una sola petición pendiente hace una llamada normal (`REQUEST_QUEUE_FORCE_WS = false`, `:68`).
7. `CoreWS.call` hace el POST con **timeout de 30 s** (`ws.ts:57-58`) y valida el tipo esperado (`typeExpected`).

Parámetros relevantes de `preSets`: `cacheKey`, `component/componentId` (para invalidar por actividad), `updateFrequency` (USUALLY 7 min, OFTEN 20 min, SOMETIMES 1 h, RARELY 12 h; **x1.5 en datos móviles**, `authenticated-site.ts:100-106,1600-1611`; valores en `moodle.config.json:7-10`), `omitExpires`, `forceOffline`, `emergencyCache`, `splitRequest` (partir arrays largos, p. ej. `tocheck` en bloques de 10), `fetchOriginalToo` (pide también el texto sin filtrar), `cacheErrors`, `deleteCacheIfWSError`, `skipQueue`.

Estrategias de lectura de alto nivel (`CoreSitesReadingStrategy`, `core/services/sites.ts:2361-2395`): `PREFER_CACHE` (ignora expiración), `ONLY_CACHE` (offline forzado), `PREFER_NETWORK`, `ONLY_NETWORK` (sin caché ni caché de emergencia) y `STALE_WHILE_REVALIDATE`.

### 2.2 Tratamiento de errores y del "exception con HTTP 200" [código app + servidor]

**Servidor**: en REST JSON los errores se emiten con HTTP **200** y cuerpo `{"exception":"<clase>","errorcode":"...","message":"...","debuginfo":"..."}` (`webservice/rest/locallib.php:155-185`; `debuginfo` solo con depuración activa). `login/token.php` lanza `moodle_exception` y su manejador AJAX devuelve `{error, errorcode}` [observado, ver [[moodle-ejecucion-api-webservices]]].

**App** (`ws.ts:825-835` y `authenticated-site.ts:597-606`):

| Paso | Comportamiento |
|---|---|
| Respuesta con `data.exception !== undefined` | Lanza `CoreWSError(data)` aunque el HTTP sea 200 |
| Respuesta con `data.debuginfo` | Lanza `CoreError('Error. ' + message)` |
| Respuesta con `errorcode` (p. ej. de `login/token.php`) | Se trata como error en `getUserToken` (`sites.ts:809-850`) y en `performRequest` |
| Tipo distinto del esperado | `typeExpected` number/boolean/string se intenta convertir; si no, `invalidresponse` (`ws.ts:758-820`) |
| HTTP 429 | Cola de reintento global: espera `Retry-After` (5 s por defecto) y reintenta de 200 en 200 ms (`ws.ts:841-860`, `processRetryQueue`) |
| `status === -2` | Error de certificado (`invalidcertificate`) |
| `status > 0` | `CoreHttpError` (404 de AJAX -> `endpointnotfound`: "sitio < 3.5") |
| Red/timeout | `CoreError('serverconnection')`; los errores *no* de WS permiten almacenar la acción offline |

`CoreWSError.isWebServiceError` (`core/classes/errors/wserror.ts:50-60`) = error con `exception`/`errorcode` (salvo `invalidtoken`, sesión, mantenimiento, usuario suspendido/borrado...) o HTTP >= 400. **Esta distinción es la base del offline**: error de WS = se descarta o se informa; error de red = se guarda la acción para reintentar (ver [[moodle-profundo-app-movil-offline-sync-push]]).

Errores con tratamiento específico en `getFromWS` (`authenticated-site.ts:657-830`):

| `errorcode` / excepción | Acción de la app |
|---|---|
| `invalidtoken` o `accessexception` con "Invalid token - token expired" | Evento `SESSION_EXPIRED` -> pantalla *reconnect*; si el token cambió entre tanto reintenta con el nuevo; si hay un SSO en curso espera y reintenta (`:710`, `:857-868`) |
| `userdeleted` / `wsaccessuserdeleted` | `USER_DELETED` |
| `wsaccessusersuspended`, `wsaccessusernologin` | `USER_SUSPENDED`, `USER_NO_LOGIN` |
| `forcepasswordchangenotice` | `PASSWORD_CHANGE_FORCED` -> abre cambio de clave en web |
| `usernotfullysetup` | `USER_NOT_FULLY_SETUP` -> completar perfil |
| `sitepolicynotagreed` | `SITE_POLICY_NOT_AGREED` -> pantalla de políticas |
| `dmlwriteexception` + texto con emojis/Unicode 4 bytes | Reintenta una vez eliminando caracteres Unicode (`cleanUnicode`, `:750-760`; límite de `utf8` en MySQL) |
| `required_capability_exception`, `nopermission`, `notingroup` | Guarda el **error** en caché para que offline se vea lo mismo |
| `invalidparameter` en `core_webservice_get_site_info` | Reintenta sin `moodlewssettinglang` (sitios <= 3.4, `:871-877`) |
| Cualquier otro error con `emergencyCache` activo | **Sirve la caché caducada** (caché de emergencia) en vez de fallar |

`sitemaintenance` y `forcepasswordchangenotice` etc. se excluyen de "error de WS" para no descartar acciones offline.

## 3. Flujo de login completo

### 3.1 Vista general

```
Usuario escribe URL --> checkSite() --> [public config por AJAX]
        |                                   |
        |                       validaciones: enablewebservices, enablemobilewebservice,
        |                       maintenanceenabled, versión mínima de app, appid
        v
   typeoflogin --> 1: formulario usuario/clave --> login/token.php --> token
                   2: navegador externo --> launch.php --> moodlemobile://token=...
                   3: navegador embebido --> launch.php --> moodlemobile://token=...
   (+ identityproviders[] -> launch.php?oauthsso=<id>; + QR / deep link con token)
        v
   newSite(): core_webservice_get_site_info (sin caché) -> validar versión de Moodle
        -> crear BD del sitio -> tool_mobile_get_config -> guardar sitio (+tokens en secure storage)
        -> login() -> registrar dispositivo push -> navegar a la página de inicio
```

### 3.2 Paso a paso con referencias

**(a) Comprobar el sitio** - `CoreSites.checkSite(url)` (`sites.ts:548`): normaliza la URL, prueba **`https://` primero y luego `http://`**; si falla, prueba añadiendo/quitando `www.`. Cada intento (`checkSiteWithProtocol`, `:600`) hace `tool_mobile_get_public_config` por **AJAX sin login** (`unauthenticated-site.ts:319`), que además corrige la URL con `httpswwwroot` del servidor. Si hay redirecciones (`codingerror`) reintenta con GET (solo servidores >= 3.8).
Rechaza (errores críticos, no se reintenta con otro protocolo) cuando `enablewebservices = 0` (`webservicesnotenabled`), `enablemobilewebservice = 0` (`mobileservicesnotenabled`) o `maintenanceenabled` (muestra `maintenancemessage`) (`sites.ts:638-690`).
Resultado: `{siteUrl, code: typeoflogin, service: 'moodle_mobile_app', config}`. `service` es fijo: `moodle.config.json:wsservice`.

**(b) Versión mínima de la app y `appid`** - `checkApplication` (`sites.ts:1181`): (1) rechaza sitios de **Workplace** (`tool_mobile_iosappid === '1470929705'` o `androidappid === 'com.moodle.workplace'`); (2) compara `tool_mobile_minimumversion` con `versionname` convirtiendo `a.b.c` a número `a*10^4+b*10^2+c` (`convertVersionName`, `:1255-1270`). Si la app es más vieja muestra "actualización requerida" y, en sesión abierta, **cierra sesión**. Se vuelve a comprobar en cada arranque (`loadSite` -> `getPublicConfigAndCheckApplication`, `:1389`). La comparación es solo del cliente.

**(c) Tipo de login** (`TypeOfLogin`, `unauthenticated-site.ts:725`): `1 = APP` (formulario), `2 = BROWSER`, `3 = EMBEDDED`. Con 2/3 la app obliga a SSO (`isSSOLoginNeeded`, `login-helper.ts:431`). `showloginform = 0` oculta el formulario. `identityproviders[]` (OAuth2/OIDC) se filtran con `NoDelegate_IdentityProvider_<id>`.

**(d) Camino usuario/clave** (`credentials.ts:272`): `CoreSites.getUserToken` -> `POST /login/token.php?lang=` con `{username,password,service}` (`sites.ts:762`). Casos:
- `token` presente: éxito (`privatetoken` solo viene por HTTPS y no-admin).
- `errorcode = requirecorrectaccess`: reintenta **una vez** con/sin `www` (`REQUIRE_CORRECT_ACCESS` en `login/token.php:25`).
- `missingparam`: comprueba si hay redirección del sitio.
- `invalidlogin`: muestra el diálogo y cuenta intentos (`loginAttempts++`; tras demasiados ofrece recuperar clave, `buildExceededAttemptsHTML`).
- `usernotconfirmed`: ofrece reenviar el correo (`core_auth_resend_confirmation_email`, AJAX).
- `forcepasswordchangenotice`: abre `login/change_password.php` en navegador.
- `connecttomoodleapp`/`connecttoworkplaceapp`: el sitio exige otra app.

**(e) Camino SSO** (`prepareForSSOLogin`, `login-helper.ts:611`): genera `passport = Math.random()*1000` y abre `launch.php?service=moodle_mobile_app&passport=<p>&urlscheme=moodlemobile[&oauthsso=<id>][&userid=&signature=]` en el navegador del sistema (o in-app si `EMBEDDED`, con `clearsessioncache`). Guarda `{siteUrl, passport, ...}` en `CoreConfig` (clave `CoreLoginLaunchData`) para sobrevivir a que el SO mate la app. El servidor redirige a `moodlemobile://token=<base64(md5(siteurl+passport):::token[:::privatetoken])>`; la app lo decodifica y **valida la firma** `md5(siteUrl + passport)` (probando http y https) antes de aceptar (`validateBrowserSSOLogin`, `:1000-1052`). Sin firma válida: error genérico.
> [!note] Parámetros `userid`/`signature` (5.3)
> Si la app (opción de marca blanca `addUserIdToSsoUrl` en `types/config.d.ts:53`, no un ajuste del servidor) lo activa y la cuenta ya existe, la app añade `userid` y `signature = md5(AAAA-MM-DD-<userprivateaccesskey>)` (`getReconnectIdentityParams`, `:696-735`) para reconectar a **la misma cuenta**. `launch.php` del servidor 5.0.11 **no** tiene referencias a `signature` (`grep` sin resultados): [código servidor] el servidor 5.0 ignora esos parámetros; su uso en servidores 5.3 es **[no verificado]**.

**(f) Deep links y QR** (`core/services/urlschemes.ts`): formatos aceptados `moodlemobile://token=<base64>` (SSO), `moodlemobile://[usuario@]sitio?token=&privatetoken=&redirect=` (token **solo si el sitio es https en puerto 443**, `:449-455`), y `moodlemobile://link=<url>` (obsoleto). Con token recibido por enlace (no SSO propio) la app pide **confirmación** salvo sitio ya conocido o lista blanca de sitios (`shouldShowConfirmBeforeCreatingSite`, `:197-238`); y respeta `tool_mobile_enabledeeplinkautologin` (5.3, `:113`). `redirect` debe ser del mismo sitio. QR: la pantalla de login abre el lector (`scanQR`, `login-helper.ts:1180`) y delega en el manejador de esquemas; ver el **hallazgo del QR** en [[moodle-profundo-app-movil-funciones-ws]] sección 4.

**(g) Alta del sitio** - `CoreSites.newSite(url, token, privateToken)` (`sites.ts:852-950`):
1. Crea un sitio temporal autenticado y llama **`core_webservice_get_site_info`** sin caché ni cola (`authenticated-site.ts:317-330`).
2. `isValidMoodleVersion(info)` (`sites.ts:1046`): acepta si `info.version >= MOODLE_RELEASES['3.5']` (2018051700) o, si no hay `version`, por `release`; comprueba que no sea Workplace. Si no, `invalidmoodleversion`.
3. `siteId = md5(info.siteurl + info.username)`; si ya existía, actualiza token/info y lo marca como logueado; si es nuevo, crea sus tablas (`migrateSiteSchemas`).
4. Obtiene **`tool_mobile_get_config`** (`getSiteConfig` -> `site.ts:582`) y lo guarda: `forcelogout`, `disabledfeatures`, `custommenuitems`, `customlangstrings`, `filetypeexclusionlist`, `apppolicy`, `autologout*`, `scriptallowlist`...
5. Guarda tokens en secure storage, `login(siteId)` y dispara `LOGIN` -> registro de push ([[moodle-profundo-app-movil-offline-sync-push]]).

**(h) Cada arranque** - `loadSite` (`sites.ts:1353`): comprueba lista blanca de sitios; si el sitio está "logged out" lanza `SESSION_EXPIRED`; si no, `login()` y en segundo plano `getPublicConfigAndCheckApplication` + `updateSiteInfo` (refresca `get_site_info`, revalida versión). Además un cron refresca `get_site_info` **cada 3 h** (`core/services/handlers/site-info-cron.ts:44-46`).

### 3.3 Cómo decide qué mostrar según `get_site_info` y la configuración

Combinación (ver también [[moodle-profundo-app-movil-funciones-ws]] sección 2):

| Dato | Origen | Qué decide |
|---|---|---|
| `functions[]` | `get_site_info` | Qué funciones se pueden llamar (bloqueo duro) y qué opcionales existen |
| `advancedfeatures[]` | `get_site_info` | Módulos activos del sitio (badges, competencias, blogs, notas, comentarios, tags, completion, búsqueda global, informes personalizados, mensajería, ficheros privados) |
| `version` / `release` | `get_site_info` | Ramas de compatibilidad por versión (`isVersionGreaterEqualThan`) |
| `downloadfiles`, `uploadfiles`, `usercanmanageownfiles`, `userquota`, `usermaxuploadfilesize` | `get_site_info` | Permitir descargas/subidas y límites |
| `userhomepage`, `userhomepageurl` | `get_site_info` | Pestaña inicial (sitio, dashboard, mis cursos, URL) |
| `userprivateaccesskey` | `get_site_info` | URLs `tokenpluginfile.php` |
| `userissiteadmin`, `usercanchangeconfig`, `usercanviewconfig` (5.2) | `get_site_info` | Aviso/restricciones a administradores |
| `tool_mobile_disabledfeatures` | `get_public_config` (antes del login) y `get_config` (después) | Apagado por el admin (lista separada por comas; ver abajo) |
| `core_course_get_user_navigation_options` | Por curso | Pestañas del curso (participantes, notas, badges, competencias, blogs...) |

**Claves de `disabledfeatures`**: la app comprueba `^(,|)<clave>(,|$)` sobre la lista unida del sitio **y** de `CONFIG.disabledFeatures` de la app (`unauthenticated-site.ts:437-462`). Las claves son `NoDelegate_*` (funciones transversales: `CoreOffline`, `SiteBlocks`, `CoreComments`, `CoreRating`, `CoreTag`, `ForgottenPassword`, `GlobalSearch`, `H5POffline`, `DarkMode`, `CoreUserSupport`, `ResponsiveMainMenuItems`, `CoreCourseDownload`...) y `<Delegate>_<Handler>` (p. ej. `CoreCourseModuleDelegate_AddonModForum`). **El servidor 5.0.11 aún emite las claves heredadas** `$mmCourseDelegate_mmaModForum`, `$mmSideMenuDelegate_mmaMessages`, `$mmLoginEmailSignup`... (`admin/tool/mobile/classes/api.php:511,574,585-591`) y la app 5.3 las **traduce** con una tabla de regexps `DISABLED_FEATURES_COMPAT_REGEXPS` ("deprecated on Moodle 5.2", `unauthenticated-site.ts:40-70`). Es decir, el contrato real incluye esa convención de nombres, no documentada.

### 3.4 Gestión de tokens y sesión

| Aspecto | Comportamiento [código app] |
|---|---|
| Almacén | `sites_2` guarda el sitio; `token` y `privateToken` se mueven a **secure storage** por `siteId` y se borran de SQLite (`sites.ts:2441-2458`) |
| Expiración | Sin refresco automático: al recibir `invalidtoken` -> pantalla *reconnect* (`login-helper.ts:710-765`) que pide clave (`getUserToken`) o relanza SSO (`reconnect.ts:256-348`). Las funciones en vuelo esperan al nuevo token (`authenticated-site.ts:857-868`) |
| `forcelogout` | Si `tool_mobile_forcelogout = 1` en la config, **cerrar sesión marca el sitio como "logged out"** y borra el token (`sites.ts:1854`) |
| Cierre automático | `tool_mobile_autologout` (nunca / al cerrar la app / personalizado) y `autologouttime`; escucha pausa/reanudación de la app (`core/features/autologout/services/autologout.ts:70-110`) |
| Varias cuentas | Una BD y una fila por cuenta; `deleteTokensFromOtherSites` borra tokens de otras cuentas cuando el sitio actual declara `scriptallowlist` (para limitar fugas a scripts de terceros, `sites.ts:2035`) |
| Dispositivo | Al borrar la cuenta se llama `core_user_remove_user_device`; si no hay red se guarda el *desregistro pendiente* con su token en secure storage |
| Reintentos | No hay reintento automático de login; sí reintento por 429 y de peticiones cuando cambia el token |

### 3.5 Autologin para páginas web

`Site.getAutoLoginUrl` (`site.ts:688-730`): solo si hay `privateToken`, la URL pertenece al sitio, no es `tokenpluginfile`/`referer` y pasó `tool_mobile_autologinmintimebetweenreq` (por defecto 6 min en cliente; mínimo del servidor 60 s). Llama `tool_mobile_get_autologin_key(privatetoken)` (como `write`, sin caché) y compone `autologinurl?userid=&key=&urltogo=<url>`. Si falla devuelve la URL original (el usuario verá el login web). En un cliente propio equivale a una **URL mágica de un solo uso**.

## 4. Verificación cruzada con [[moodle-profundo-contrato-app-movil-api]]

| Afirmación de la nota anterior | Resultado tras leer la app |
|---|---|
| "La app comprueba la lista `functions[]` para habilitar/ocultar features" | **Matiz**: además de ocultar, **bloquea** toda llamada a funciones no anunciadas (`authenticated-site.ts:441`) |
| "La comparación de versión mínima es en cliente" | Confirmado (`sites.ts:1237-1262`) |
| "QR login: la app llama a `tool_mobile_get_tokens_for_qr_login`" | **No confirmado**: la función no aparece en `src/`; ver sección 4 de [[moodle-profundo-app-movil-funciones-ws]] |
| "`launch.php` + passport + base64(siteid:::token)" | Confirmado y con detalle de firma `md5(siteUrl+passport)` (`login-helper.ts:1000`) |
| "El servidor usa `tool_mobile_get_public_config`" | Confirmado: **por AJAX sin login** (`service-nologin.php`), no por REST con token |
| "Tokens de larga vida" | Confirmado: la app no refresca; solo reconecta |
| "5.0 ya no usa addons para plugins core" | Compatible: la app 5.3 trae soporte nativo de 25 módulos en `src/addons/mod` |

## Lecciones para la nueva plataforma

1. **Bootstrap en dos pasos y sin autenticar**: `GET /api/public/config` (nombre, logo, `loginType`, IdPs, `minAppVersion`, estado de mantenimiento, `apiVersion`). Imitar las validaciones críticas de `checkSiteWithProtocol` (API deshabilitada, mantenimiento) con códigos HTTP reales (503, 426) en lugar de banderas dentro de un 200.
2. **No emitir errores con HTTP 200**: la app hace tres comprobaciones (`exception`, `debuginfo`, `errorcode`) y un tipo esperado por función porque Moodle devuelve 200 con cuerpo de error. En Spring: `application/problem+json` (RFC 9457) con `type`, `code` estable y HTTP 4xx/5xx. Mantener un campo `code` estable (equivalente a `errorcode`) porque la app decide por él (expirado, usuario suspendido, política sin aceptar, cambio de clave forzado).
3. **Distinguir error de negocio de error de red** en el cliente (base del offline): el cliente solo puede descartar o guardar una acción si la API asegura que 4xx = "no reintentar" y 5xx/timeouts = "reintentar".
4. **Token con refresco** (access corto + refresh rotativo): la app de Moodle no tiene refresco y por eso necesita la pantalla *reconnect* y tokens de 12 semanas. Mantener el evento `SESSION_EXPIRED` y la reconexión como respaldo.
5. **SSO con `state`/PKCE y esquema/universal link**: copiar la protección de *passport* (el cliente guarda un valor aleatorio, y el servidor lo "firma" en el retorno) pero con PKCE estándar (`code_verifier`) y sin `Math.random()`; guardar el estado en almacenamiento persistente por si el SO mata la app (como `CoreLoginLaunchData`).
6. **Lista de capacidades del usuario** (`GET /api/me/capabilities`) con tres capas: *features del sitio* (módulos activos), *capacidades finas* (endpoints disponibles, equivalentes a `wsAvailable`) y *opciones por curso* (navegación). Evitar condicionar por versión de servidor; reservarlo para casos excepcionales.
7. **Apagado remoto de features** (`disabledFeatures`): replicar con claves estables y **versionadas**, sin heredar la nomenclatura de delegates de la app (el servidor 5.0 arrastra `$mm...` y la app lo traduce con regexps).
8. **Agrupación de peticiones** (`tool_mobile_call_external_functions`, hasta 10 / 100 ms): diseñar `POST /api/batch` con respuestas por ítem `{status, body}` y semántica clara de reintento; mejora mucho en red móvil.
9. **Seguridad de ficheros**: Moodle pone token o `userprivateaccesskey` en la URL (`pluginfile.php?token=`, `tokenpluginfile.php/<key>/`), con cacheo en el cliente. Usar URLs prefirmadas de corta vida (S3/MinIO) o cabecera `Authorization`.
10. **Secretos**: guardar tokens en el almacén seguro del SO/navegador (Keychain/Keystore; en PWA, cookie `HttpOnly` + `SameSite` o BFF), no en la BD local, como hace la app desde 5.x.

## Rutas clave en el código

| Ruta (relativa a `moodleapp/src/` salvo indicación) | Línea(s) | Contenido |
|---|---|---|
| `core/services/ws.ts` | 57-58, 107-135, 168, 442-503, 739-860, 1040-1100 | Timeouts, `call`, conversión a string, AJAX sin login, `performSinglePost` (excepción con 200, 429), subida |
| `core/classes/sites/authenticated-site.ts` | 100-108, 285-299, 317-330, 341-392, 421-480, 575-650, 657-830, 838-880, 948-1060, 1092, 1600-1611 | Lectura/escritura, caché, errores, cola de peticiones, `wsAvailable`, frecuencias de caché |
| `core/classes/errors/wserror.ts` | 50-73 | `isWebServiceError`, `isExpiredTokenError` |
| `core/classes/sites/unauthenticated-site.ts` | 40-70, 252-363, 437-490, 572-640, 707-740 | Compat de claves `disabledfeatures`, public config, `get_site_info` tipos, `TypeOfLogin`, `QRCodeType` |
| `core/classes/sites/site.ts` | 124, 582-625, 690-730, 924 | BD por sitio, `tool_mobile_get_config`, autologin, referer |
| `core/services/sites.ts` | 548-700, 762-850, 852-950, 1010, 1046, 1181-1270, 1353-1382, 1841-1872, 2069, 2361-2395, 2441-2458 | `checkSite`, token, `newSite`, versión, `checkApplication`, `loadSite`, logout, reading strategies, secure storage |
| `core/features/login/services/login-helper.ts` | 611-690, 696-735, 710-765, 969-995, 1000-1052, 1180 | SSO, reconnect, errores de login, QR |
| `core/features/login/pages/credentials/credentials.ts`, `.../reconnect/reconnect.ts` | 272-333; 256-348 | Pantallas de login y reconexión |
| `core/services/urlschemes.ts` | 75-240, 405-463 | Deep links, token en URL, confirmación de sitio |
| `core/features/autologout/services/autologout.ts` | 70-110 | Cierre de sesión automático |
| `core/services/handlers/site-info-cron.ts` | 44-46 | Refresco de `get_site_info` cada 3 h |
| `moodle.config.json` | 4-10, 91-107 | Versión, frecuencias de caché, cola de peticiones, `wsservice` |
| `core/constants.ts` | 76-97 | `MINIMUM_MOODLE_VERSION = 3.5` y mapa de releases |
| Servidor: `webservice/rest/locallib.php` | 155-185 | Errores REST: HTTP 200 + JSON `exception/errorcode/message` |
| Servidor: `login/token.php` | 24-26, 71, 97-112 | `AJAX_SCRIPT`, `REQUIRE_CORRECT_ACCESS`, `NO_MOODLE_COOKIES`, token y privatetoken |
| Servidor: `lib/ajax/service-nologin.php` | 30 | Entrada AJAX sin sesión (`NO_MOODLE_COOKIES`) |
| Servidor: `admin/tool/mobile/classes/api.php` | 488-591 | Lista de `disabledfeatures` (claves heredadas `$mm...`) |
