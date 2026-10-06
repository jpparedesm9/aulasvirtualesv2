---
tipo: conocimiento
estado: vigente
fecha: 2026-10-06
tags: [moodle, moodle5, bootstrap, routing, di, ciclo-peticion]
---

# Moodle 5.0 — Bootstrap, ciclo de petición, router y DI

Complementa [[moodle-arquitectura-core]]. Datos del código `MOODLE_500_STABLE` v5.0.11. Siguiente: [[moodle-eventos-hooks-tareas-cache]].

## 1. Configuración y arranque (`config.php` → `lib/setup.php`)

Cada script web empieza con `require_once('../../config.php');`. `config.php` (generado a partir de `config-dist.php`) crea `$CFG = new stdClass()`, rellena lo mínimo y termina con `require_once(__DIR__ . '/lib/setup.php');`.

### `config-dist.php` — claves relevantes

| Clave | Significado |
|---|---|
| `$CFG->dbtype` | `'pgsql'`, `'mariadb'`, `'mysqli'`, `'auroramysql'`, `'sqlsrv'` |
| `$CFG->dbhost/dbname/dbuser/dbpass`, `$CFG->prefix = 'mdl_'`, `$CFG->dboptions` (`dbpersist`, `dbsocket`, `dbport`, `dbhandlesoptions`, `dbcollation`, `readonly` réplicas...) | conexión y prefijo `mdl_` de todas las tablas |
| `$CFG->wwwroot` | URL pública (obligatoria; `setup.php` aborta si es `http://example.com/moodle`) |
| `$CFG->dataroot` | ruta de datos privada (filedir, cache, localcache, sessions, temp, lang) |
| `$CFG->routerconfigured = false` | **nuevo en 5.0**: obligatorio; si `true` el servidor web reescribe rutas desconocidas a `r.php` |
| `$CFG->session_handler_class` | `\core\session\database|file|memcached|redis` |
| `$CFG->lock_factory` | `auto` o `\core\lock\{file,db_record,mysql,postgres}_lock_factory` |
| `$CFG->reverseproxy`, `$CFG->sslproxy`, `$CFG->xsendfile` | despliegue tras proxy/CDN |
| `$CFG->tempdir`, `$CFG->localcachedir`, `$CFG->backuptempdir` | rutas compartidas vs. locales por nodo |
| `$CFG->alternative_cache_factory_class`, `$CFG->alternative_component_cache` | optimización de arranque |
| `$CFG->phpunit_*`, `$CFG->behat_*` | sitios paralelos para tests con prefijo propio (`phpu_`, `bht_`) |

### Secuencia real de `lib/setup.php` (1 213 líneas)

1. Valida `$CFG`, fija `dirroot = dirname(__DIR__)`, `libdir`, `umask`, `dataroot` (realpath), `routerconfigured`, `prefix`, `admin`.
2. Define constantes de modo si no existen: `CLI_SCRIPT`, `AJAX_SCRIPT`, `WS_SERVER`, `NO_DEBUG_DISPLAY`, `NO_OUTPUT_BUFFERING`, `PHPUNIT_TEST`, `CACHE_DISABLE_ALL`, `MOODLE_INTERNAL`.
3. Declara los globales: `global $DB, $SESSION, $USER, $SITE, $PAGE, $COURSE, $OUTPUT, $FULLME, $ME, $FULLSCRIPT, $SCRIPT`.
4. `\core\component::register_autoloader()` (PSR-4 + classmap + plugin mapping) — línea ~592.
5. `if (defined('ABORT_AFTER_CONFIG')) return;` — usado por `r.php`, CLI mínimos y scripts "ligeros" (línea ~601).
6. `require_once` de las libs legacy (en este orden): `setuplib`, `filterlib`, `ajax/ajaxlib`, `weblib`, `outputlib`, `navigationlib`, `dmllib`, `datalib`, `accesslib`, `deprecatedlib`, `moodlelib`, `enrollib`, `pagelib`, `blocklib`, `grouplib`, `sessionlib`, `editorlib`, `messagelib`, `modinfolib`.
7. `$OUTPUT = new bootstrap_renderer();` (placeholder lazy; se sustituye por `core_renderer` del tema en `$PAGE->initialise_theme_and_output()` en la primera salida).
8. `setup_validate_php_configuration()`, `setup_DB()` (instancia `moodle_database::get_driver_instance($dbtype,'native')` y conecta).
9. Carga `bootstrap.php` de localcache (config inmutable) y `initialise_cfg()` que vuelca la tabla `config` (+cache MUC) en `$CFG->*` → de ahí salen `$CFG->version`, `$CFG->theme`, `$CFG->lang`, etc.
10. `initialise_fullme()` (calcula `$FULLME`/`$ME`/`$SCRIPT`), `context_system::instance()` (`SYSCONTEXTID` cacheado), `$SITE = get_site()` (curso con id 1 = portada), `$COURSE = clone($SITE)`, `define('SITEID', $SITE->id)`.
11. Decide `NO_MOODLE_COOKIES` (CLI, WS, antes de tabla sessions). Dispara callbacks `before_session_start`.
12. `\core\session\manager::start()` → crea `$SESSION` y `$USER` (usuario invitado o autenticado).
13. Idioma/tema por URL/sesión/navegador, `moodle_setlocale()`.
14. `$PAGE = new moodle_page()` (o `$CFG->moodlepageclass`) — "marca PAGE y OUTPUT como inicializados".
15. Comprobaciones de mantenimiento, `initialise_local_config_cache()`.
16. Última línea: `\core\di::get(\core\hook\manager::class)->dispatch(new \core\hook\after_config())`.

### Globales

| Global | Qué es | Ciclo de vida |
|---|---|---|
| `$CFG` | `stdClass` con config del `config.php` + tabla `config` + constantes de ruta | por petición; `get_config($plugin,$name)` lee `config_plugins` |
| `$DB` | instancia `moodle_database` (driver pgsql/mysqli...) | por petición |
| `$USER` | `stdClass` usuario actual (objeto de sesión, persistente en `$_SESSION['USER']`); incluye `id`, `username`, `sesskey`, `access` (RBAC cacheado), `enrol` | por sesión |
| `$SESSION` | datos de sesión arbitrarios (`wantsurl`, `cachestore_session`...) | por sesión |
| `$SITE` | registro del curso portada (id=1, `SITEID`) | por petición |
| `$COURSE` | curso activo; `require_login($course)` lo reasigna | por petición |
| `$PAGE` | `moodle_page` (`lib/pagelib.php`): URL, contexto, título, layout, bloques, `requires` (JS/CSS), cm activo, `activityheader` | por petición |
| `$OUTPUT` | `core_renderer` (tema) o `core_renderer_ajax`/`_cli`/`_maintenance` | lazy por petición |

## 2. Ciclo de una petición "clásica" (ejemplo `mod/forum/view.php`)

```php
require_once('../../config.php');                      // bootstrap completo
$cmid = optional_param('id', 0, PARAM_INT);           // lectura tipada de parámetros
$PAGE->set_url($url);                                  // obligatorio antes de salida
require_course_login($course, true, $cm);              // autenticación + matrícula + visibilidad
$capabilitymanager->can_view_discussions($USER);       // has_capability()/require_capability()
$PAGE->set_context($context); $PAGE->set_title(...);
echo $OUTPUT->header();                                // aquí se elige tema/layout y se vuelca <head>
echo $OUTPUT->render_from_template('mod_forum/...', $ctx);
echo $OUTPUT->footer();                                // vuelca JS (js_call_amd) y cierra
```

Pasos de seguridad estándar:

| Función | Fichero | Qué comprueba |
|---|---|---|
| `require_login($courseorid, $autologinguest, $cm)` | `lib/moodlelib.php:2262` | sesión válida, redirección a login, cambio de contraseña forzado, perfil completo, `sesskey` generado, políticas aceptadas (`policyagreed`), modo mantenimiento, curso oculto, **matrícula** (`is_enrolled`/auto-enrol), visibilidad del cm incl. restricciones de acceso (`availability`), actualiza `lastaccess`, fija `$COURSE` |
| `require_course_login()` | `lib/moodlelib.php:2766` | idem pero permite invitados en portada/cursos con guest |
| `require_capability($cap, $context)` / `has_capability()` | `lib/accesslib.php:872 / 432` | RBAC por contexto (ver [[moodle-contextos-roles-capabilities]]; sesiones/auth en [[moodle-autenticacion-sesiones]]; API externa en [[moodle-webservices-api-externa]]) |
| `require_sesskey()` / `confirm_sesskey()` | `lib/sessionlib.php:83/65` | CSRF en acciones POST |
| `required_param()/optional_param()` + `PARAM_*` | `lib/moodlelib.php` | limpieza de entrada (ahora enum `core\param`) |

Moodle 5.0: `mod_forum` ya muestra un diseño interno moderno aunque el script sea legacy: `mod/forum/classes/local/{entities,vaults,factories,managers,exporters,builders,data_mappers,renderers}` + `mod_forum\local\container` (service locator) — es decir, **entity + vault (repository) + manager + exporter (DTO) + data mapper**, la separación que cualquier backend Spring replicaría.

## 3. Routing nuevo (`r.php`, Slim 4) — novedad central de 5.0

Moodle históricamente enrutaba por **fichero** (`/course/view.php?id=2`). 5.0 añade un front-controller opcional:

`r.php` → `define('ABORT_AFTER_CONFIG', true); require config.php;` carga libs → `\core\di::get(\core\router::class)->serve()`.

### Componentes (`lib/classes/router/`)

| Pieza | Clase/fichero | Rol |
|---|---|---|
| Router | `core\router` (`lib/classes/router.php`) | Envuelve `Slim\App`; `create_app()`, `add_middleware()`, `configure_routes()`, cache de rutas en `$CFG->cachedir/routes.{sha1(basepath)}.cache` (Slim usa fichero, no MUC) |
| Bridge DI | `core\router\bridge` | `Slim\Factory\AppFactory` con el contenedor PHP-DI de `core\di` |
| Cargador de rutas | `route_loader` / `abstract_route_loader` | Descubre controladores por **convención de namespace** (`{componente}\route\api\*`, `\route\controller\*`, `\route\shim\*`), cachea en MUC `core/routes` |
| Atributo `#[route]` | `core\router\route` | Declara `path`, `method`, `pathtypes`, `queryparams`, `headerparams`, `requestbody`, `responses`, `deprecated`, `tags`, `cookies`, `abortafterconfig`, `requirelogin`, `scopes` |
| Login | `core\router\require_login` | `requirelogin` / `requirecourselogin` / `courseattributename` / `autologinguest` |
| Esquemas | `core\router\schema\*` (`objects/`, `parameters/`, `response/`, `specification.php`) | Modelo OpenAPI en PHP; `apidocs::openapi_docs` publica `/api/rest/v2/openapi.json`; `admin/swaggerui.php` |
| Parámetros | `core\router\parameters\{path_course,path_user,path_component,path_themename,header_language,query_returnurl}` | Resuelven y validan `{course}`, `{user}` en objetos reales |
| Respuestas | `core\router\response\{not_found,access_denied,invalid_parameter,exception}_response`; `schema\response\payload_response` | |
| Validación | `request_validator`, `response_validator` | valida contra el esquema (en debug) |

### Grupos de rutas (`route_loader_interface`)

| Constante | Valor | Middleware |
|---|---|---|
| `ROUTE_GROUP_API` | `/api/rest/v2` | error_handling, **cors**, `moodle_api_authentication_middleware`, `api_validation` |
| `ROUTE_GROUP_PAGE` | `/` | `moodle_authentication_middleware`, `validation` |
| `ROUTE_GROUP_SHIM` | `shim` | solo validación (compat: sirve rutas "bonitas" para URLs legacy) |

Middleware global (de fuera hacia dentro, `router::add_middleware`): `ErrorMiddleware` (HTML con formulario de feedback), `uri_normalisation`, Routing de Slim, `moodle_route_attribute_middleware` (inyecta el `#[route]` en el request), `moodle_bootstrap_middleware` (define `AJAX_SCRIPT` para `/api/rest/v2`, `NO_MOODLE_COOKIES` si `cookies:false`, y **carga el stack completo de Moodle salvo `abortafterconfig`**; reconstruye la URL de cliente detrás de proxy inverso), body parsing.

> [!warning] Estado real de adopción
> Solo **7 ficheros** del repo usan `#[route]`: `lib/classes/route/api/templates.php` (plantillas Mustache para el cliente), `user/classes/route/api/preferences.php` (preferencias de usuario GET/POST), `lib/classes/route/shim/error_controller.php`, `lib/classes/route/controller/page_not_found_controller.php`, y en `course/classes/route/`: `shim/course_routes.php`, `controller/course_management.php`, `controller/tags_controller.php`. La API REST v2 es embrionaria; **la API de producción sigue siendo el sistema Web Services** (754 funciones, ver §6). Autenticación del API v2: por ahora solo **cookie de sesión** (`moodle_api_authentication_middleware`: "Currently only Cookie authentication is supported"), con `scopes` previstos para el futuro.

### Ejemplo real (`user/classes/route/api/preferences.php`)

```php
#[route(path: '/{user}/preferences', pathtypes: [new \core\router\parameters\path_user()])]
class preferences {
    #[route(path: '[/{preference}]', title: 'Fetch user preferences',
            pathtypes: [new path_parameter(name: 'preference', type: param::RAW)],
            responses: [new user_preferences_response()])]
    public function get_preferences(ResponseInterface $response, ServerRequestInterface $request,
                                    stdClass $user, ?string $preference): payload_response { ... }
    #[route(method: ['POST'], requestbody: new request_body(content: new payload_response_type(
            schema: new schema_object(content: ['preferences' => new array_of_strings(...)]))))]
    public function set_preferences(...) { ... }
}
```
Rutas → `/api/rest/v2/user/{user}/preferences` (con `r.php` si `routerconfigured=false`).

## 4. Inyección de dependencias (`lib/classes/di.php`)

- `core\di` es un helper estático sobre **PHP-DI** (`lib/php-di/`), cumple PSR-11. API: `di::get($id)`, `di::set($id,$val)`, `get_container()`, `reset_container()` (tests/tasks).
- Autowiring activo; en producción (`!$CFG->debugdeveloper`) el contenedor se **compila** y escribe proxies en `localcache/di`.
- Definiciones base: `core\hook\manager`, `moodle_database` (→ `$DB`), `core_string_manager`, `core\clock` y `Psr\Clock\ClockInterface` (`system_clock` o `frozen_clock` en Behat), `libphonenumber\PhoneNumberUtil`.
- **Extensible vía hook** `\core\hook\di_configuration` (los plugins añaden definiciones; el core registra el suyo con `\core\router\hook_callbacks::provide_di_configuration` en `lib/db/hooks.php`).
- Uso típico: `\core\di::get(\core\router::class)`, constructores con tipos inyectados en middlewares y controladores (`route_controller` trait).

> [!tip] Convive con el service-locator legacy
> El código antiguo usa `global $DB` o `\mod_forum\local\container::get_*()`. El código nuevo recibe dependencias por constructor y llama `di::get()` solo en el borde (puntos de entrada, tareas).

## 5. Superficie de acceso a archivos (otro "router" histórico)
`pluginfile.php/{contextid}/{component}/{filearea}/{itemid}/{filepath}{filename}` → llama a `{component}_pluginfile()` (p.ej. `forum_pluginfile` en `mod/forum/lib.php:2780`) para autorizar con capabilities antes de servir; `tokenpluginfile.php` (acceso con token WS), `draftfile.php` (borradores del usuario), `file.php` (legacy). Soporta `X-Sendfile/X-Accel-Redirect` (`$CFG->xsendfile`).

## 6. Web services y AJAX (las "APIs" reales)
- Definición declarativa en `db/services.php` (`$functions['core_auth_confirm_user'] = ['classname','methodname','description','type'=>'read|write','ajax'=>true,'loginrequired'=>false,'capabilities'=>...]`).
- Clase `external_api` (`lib/external/classes/external_api.php`, alias en `lib/externallib.php`) con `execute_parameters()`, `execute()`, `execute_returns()` y tipos `external_value`, `external_single_structure`, `external_multiple_structure`.
- Endpoints: `webservice/rest/server.php` (REST/JSON con token), `webservice/soap`, y **`lib/ajax/service.php`** (batch JSON POST `[{index, methodname, args}]` con sesión de usuario, `READ_ONLY_SESSION`, `AJAX_SCRIPT`), consumido por `core/ajax` desde JS (ver [[moodle-frontend-i18n-privacidad]]).
- Totales: 68 ficheros `db/services.php`, **754** funciones.

## Lecciones para la nueva plataforma

- **Un único pipeline de middleware** (Spring Security filter chain + `HandlerInterceptor`) que haga lo que `require_login()` hace en 400 líneas: sesión/token válido, usuario activo y no suspendido, política aceptada, mantenimiento, curso visible, **matrícula/rol en el curso**, visibilidad de la actividad (restricciones por fecha/grupo/finalización) y tracking de `lastaccess` (asíncrono). Evitar repartirlo por cada endpoint.
- **Resolver parámetros de ruta a entidades** como hacen `path_course`/`path_user`: en Spring, `HandlerMethodArgumentResolver` o `@PathVariable` con convertidores que cargan `Course`/`User` y devuelven 404 antes de entrar al controlador; autorización con `@PreAuthorize("@access.can(#course, 'course:view')")`.
- **API-first con OpenAPI desde el inicio**: el router 5.0 describe cada endpoint con esquema (paths, query, headers, body, responses) y genera `openapi.json`; replicarlo con springdoc/contract tests. La API de Moodle 5.0 aún está a medias porque dependió de 754 funciones WS; no repetir la dualidad "WS legacy + REST v2".
- **Auth del API desde el diseño**: Moodle v2 solo soporta cookie; la nueva plataforma debe usar OAuth2/OIDC + JWT de corta duración (cookies HttpOnly para Next.js vía BFF) y *scopes* por endpoint (Moodle los reserva en `#[route(scopes:)]` sin usarlos).
- **Evitar las globales**: `$USER`, `$COURSE`, `$PAGE` obligan a todo el código a depender de estado ambiental. Pasar un `RequestContext` (usuario, curso, locale, zona horaria) explícito o `@RequestScope`.
- **Mantener el patrón entity/vault/manager/exporter** visto en `mod/forum/classes/local/*` como capa de dominio (JPA `Repository` + `CapabilityManager` + DTO/mappers MapStruct); evitar `lib.php` con funciones procedurales por convención de nombre.
- **DI compilada y definiciones extensibles por evento** (`di_configuration`) ≈ Spring `@Configuration` + `BeanPostProcessor`; usar `Clock` inyectable desde el principio para tests deterministas.
- **Servir archivos con autorización por contexto**: el `pluginfile.php` (contextid+component+filearea+itemid) es un buen modelo de URL, pero implementarlo como endpoint `/files/{context}/{area}/{item}/{name}` con URL firmada de corta vida/redirect a object storage (S3/MinIO) en lugar de proxying PHP.

## Rutas clave en el código

- `config-dist.php`, `lib/setup.php`, `lib/setuplib.php` — arranque y config
- `lib/moodlelib.php` — `require_login` (l.2262), `require_course_login` (l.2766), `get_string`
- `lib/accesslib.php` — `has_capability`, `require_capability`
- `lib/pagelib.php` — `moodle_page` (`$PAGE`)
- `r.php`, `lib/classes/router.php`, `lib/classes/router/` (`route.php`, `route_loader.php`, `middleware/`, `parameters/`, `schema/`)
- `lib/classes/route/api/templates.php`, `user/classes/route/api/preferences.php`, `course/classes/route/`
- `lib/classes/di.php`, `lib/php-di/`, `lib/slim/`, `lib/nikic/fast-route/`
- `lib/ajax/service.php`, `lib/external/classes/external_api.php`, `webservice/`
- `pluginfile.php`, `lib/classes/files/`/`lib/filelib.php`, `lib/filestorage/`
- `mod/forum/view.php`, `mod/forum/classes/local/container.php` — ejemplo de script legacy con dominio moderno
