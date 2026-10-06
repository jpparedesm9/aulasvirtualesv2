---
tipo: conocimiento
estado: vigente
fecha: 2026-10-06
tags: [moodle, moodle5, webservices, api, rest, integracion]
---

# Moodle 5.0 - Web services y API externa

Parte del mapa [[moodle-00-mapa]]. Relacionadas: [[moodle-arquitectura-core]], [[moodle-interoperabilidad-lti-oauth-estandares]], [[moodle-admin-tools-catalogo]].

> [!info] Alcance
> Código analizado: Moodle 5.0.11 (`MOODLE_500_STABLE`, `version.php` -> `$release = '5.0.11 (Build: 20261005)'`, sin carpeta `public/`). Todo lo citado se verificó leyendo el código; los conteos son por `grep` sobre los `db/services.php`.

## 1. Cuatro "puertas" de API en Moodle

| Puerta | Entrada | Auth | Formato | Uso real |
|---|---|---|---|---|
| Web services clásicos | `webservice/rest/server.php`, `webservice/soap/server.php` | token (`wstoken`) | JSON/XML (REST), SOAP | App móvil, integraciones de terceros |
| AJAX interno | `lib/ajax/service.php` y `lib/ajax/service-nologin.php` | sesión Moodle + `sesskey` | JSON batch | JS del propio sitio (`core/ajax`) |
| Router REST nuevo (5.0) | `r.php` -> prefijo `/api/rest/v2` | middleware Moodle | JSON + OpenAPI | Aún minúsculo (preferencias de usuario, plantillas) |
| `login/token.php` | POST usuario/clave/servicio | usuario+contraseña | JSON | Obtener token permanente |

Las tres primeras reutilizan **la misma capa de funciones externas** (`core_external\external_api`), que es el verdadero "contrato" de Moodle.

## 2. Funciones externas: el modelo

Cada componente (core, mod, tool, enrol, block...) declara en `<componente>/db/services.php` un array `$functions` y opcionalmente `$services`. Moodle sincroniza ese array con la tabla `external_functions` en cada instalación/actualización.

```php
// lib/db/services.php (ejemplo real)
'core_webservice_get_site_info' => array(
    'classname'   => 'core_webservice_external',
    'methodname'  => 'get_site_info',
    'classpath'   => 'webservice/externallib.php',
    'description' => 'Return some site info / user info / list web service functions',
    'type'        => 'read',
    'services'    => array(MOODLE_OFFICIAL_MOBILE_SERVICE),
),
// moderno (clase con namespace, sin classpath):
'core_message_get_unsent_message' => [
    'classname' => 'core_message\external\get_unsent_message',
    'description' => 'Get an unsent message string',
    'type' => 'read',
    'ajax' => true,
],
```

Claves de la definición: `classname`, `methodname` (por defecto `execute`), `classpath` (solo legado), `description`, `type` (`read`|`write`), `ajax` (permite llamar vía `lib/ajax/service.php`), `loginrequired` (false en 31 funciones), `capabilities` (informativo, para el configurador de servicios), `services` (lista de shortnames donde se auto-incluye), `readonlysession`.

### 2.1 Conteos (grep sobre `*/db/services.php`, sin tests)

| Concepto | Cantidad |
|---|---|
| Archivos `db/services.php` | 68 |
| Funciones declaradas (entradas con `'classname'`) | **755** |
| - en `lib/db/services.php` (prefijo `core_*`) | 401 |
| - en `mod/*/db/services.php` | 230 (quiz 33, assign 25, forum 19, workshop 19, glossary 18, lesson 17, lti 16, feedback 15) |
| - en el resto (tool, enrol, block, grade, message, qbank, ai, payment...) | ~124 (dataprivacy 25, lp 17, tool_mobile 8) |
| Con `'ajax' => true` | 172 |
| `type => read` / `type => write` (aprox., por grep) | 149 / 158 (el resto usa array de una línea o variantes) |
| Referencias a `MOODLE_OFFICIAL_MOBILE_SERVICE` | ~426 (casi todas en `services` de cada función) |

Distribución `core_*` por área (primeras): competency 83, message 45, course 34, reportbuilder 26, user 21, group 19, calendar 17, grades 12, enrol 8, cohort 8, tag 7, blog 7, xapi 6, notes 6.

> [!tip] Lectura útil
> La API de Moodle expone casi cualquier concepto del dominio: enrolments, cursos, calificaciones, mensajería, competencias, informes. Es un buen **inventario de casos de uso** para el backlog de la nueva API.

## 3. `external_api` y el sistema de tipos

Namespace `core_external` (código en `lib/external/classes/`, antes `lib/externallib.php`):

| Clase | Rol |
|---|---|
| `external_api` | `external_function_info()`, `call_external_function()`, `validate_parameters()`, `clean_returnvalue()`, `validate_context()`, `set_timeout()` |
| `external_description` (abstracta) | base de los descriptores de tipo |
| `external_value` | escalar con `PARAM_*` (PARAM_INT, PARAM_TEXT, PARAM_RAW...), `VALUE_REQUIRED/OPTIONAL/DEFAULT`, `NULL_ALLOWED` |
| `external_single_structure` | objeto con claves tipadas |
| `external_multiple_structure` | lista homogénea |
| `external_function_parameters` | estructura de entrada de la función |
| `external_format_value`, `external_files`, `external_warnings` | helpers recurrentes (formato de texto, listado de archivos, warnings) |
| `external_settings` | filtros/URLs de ficheros por llamada |
| `restricted_context_exception` | token restringido a un contexto |

Convención de cada función (clase con `extends external_api`):

```php
public static function execute_parameters(): external_function_parameters { ... }
public static function execute(int $courseid, ...): array {
    $params = self::validate_parameters(self::execute_parameters(), [...]);
    $context = \core\context\course::instance($params['courseid']);
    self::validate_context($context);          // login + curso + capacidades de contexto
    require_capability('mod/forum:viewdiscussion', $context);
    ...
}
public static function execute_returns(): external_description { ... }
```

`call_external_function()` envuelve la ejecución: valida parámetros, captura excepciones, limpia el retorno con `clean_returnvalue()` (descarta campos no declarados), devuelve `['error'=>bool,'data'=>...,'exception'=>...]` cuando `$ajaxonly`.

> [!warning] Reglas que Moodle se impone (vale replicar)
> - Todo parámetro se valida/limpia por tipo antes de llegar a la lógica.
> - El retorno se filtra al esquema declarado: no se filtran campos accidentalmente.
> - `validate_context()` se llama siempre y aplica restricciones del token (`set_context_restriction`).

## 4. Servicios y tokens (tablas)

Tablas en `lib/db/install.xml`:

| Tabla | Campos clave |
|---|---|
| `external_services` | `name`, `enabled`, `requiredcapability`, `restrictedusers`, `component`, `shortname`, `downloadfiles`, `uploadfiles`, `timecreated/modified` |
| `external_functions` | `name`, `classname`, `methodname`, `classpath`, `component`, `capabilities`, `services` (lista de shortnames) |
| `external_services_functions` | `externalserviceid`, `functionname` (qué funciones pertenecen a qué servicio) |
| `external_services_users` | `externalserviceid`, `userid`, `iprestriction`, `validuntil` (usuarios autorizados si `restrictedusers=1`) |
| `external_tokens` | `token` (128), `privatetoken` (64), `tokentype`, `userid`, `externalserviceid`, `sid`, `contextid`, `creatorid`, `iprestriction`, `validuntil`, `lastaccess`, `name`, `timecreated` |

- **Tipos de token**: `EXTERNAL_TOKEN_PERMANENT = 0` (creado por admin/`login/token.php`) y `EXTERNAL_TOKEN_EMBEDDED = 1` (token de sesión, `sid`, usado en descargas embebidas) -> `lib/moodlelib.php`.
- **Métodos de autenticación** del servidor: `WEBSERVICE_AUTHMETHOD_USERNAME`, `_PERMANENT_TOKEN`, `_SESSION_TOKEN` (`webservice/lib.php`). `webservice_base_server::authenticate_user()` / `authenticate_by_token()` valida token, expiración, IP, usuario suspendido, mantenimiento, `requiredcapability` y usuarios autorizados.
- `privatetoken`: segundo secreto usado por la app para autologin (`tool_mobile`), solo se devuelve por HTTPS y nunca a administradores.
- `webservice::TOKEN_LASTACCESS_UPDATE_SECS = 60` (limita escrituras de `lastaccess`).
- Gestión: clase `webservice` en `webservice/lib.php` (`generate_user_ws_tokens`, `get_external_functions_by_enabled_services`, `add_external_function_to_service`...).

### 4.1 `login/token.php`

Flujo real: requiere `$CFG->enablewebservices`; parámetros `username`, `password`, `service` (shortname); `authenticate_user_login()`, comprueba mantenimiento, invitado, confirmación, caducidad de contraseña, `enrol_check_plugins`; busca `external_services` con `shortname` y `enabled=1`; `\core_external\util::generate_token_for_current_user($service)`; registra con `log_token_request`; responde `{"token": "...", "privatetoken": null|"..."}`.

### 4.2 Servicio `moodle_mobile_app`

`lib/db/services.php` define el único servicio integrado:

```php
'Moodle mobile web service' => array(
    'functions' => array(),           // se asignan por 'services' en cada función
    'enabled' => 0, 'restrictedusers' => 0,
    'shortname' => MOODLE_OFFICIAL_MOBILE_SERVICE, // 'moodle_mobile_app'
    'downloadfiles' => 1, 'uploadfiles' => 1),
```

Se activa con el ajuste `enablemobilewebservice` (`admin/tool/mobile/settings.php`, `admin_setting_enablemobileservice` en `lib/adminlib.php`). Cualquier servicio de terceros puede crearse en Administración > Servidor > Servicios web > Servicios externos.

## 5. Protocolos en 5.0

| Protocolo | ¿En 5.0? | Evidencia |
|---|---|---|
| REST (`webservice_rest`) | Si | `webservice/rest/` (`server.php`, `simpleserver.php`, `locallib.php`) |
| SOAP (`webservice_soap`) | Si | `webservice/soap/` |
| XML-RPC (`webservice_xmlrpc`) | **No** (eliminado como protocolo WS) | solo `rest` y `soap` en `webservice/`; queda `lib/phpxmlrpc/` para MNet |
| AMF | **No** | no existe |
| AJAX | Si (interno) | `lib/ajax/service.php` |
| Subida/descarga de ficheros | Si | `webservice/upload.php`, `webservice/pluginfile.php`, `webservice/draftfile.php`, `tokenpluginfile.php` |

REST "clásico": `POST /webservice/rest/server.php?wstoken=T&wsfunction=core_course_get_courses&moodlewsrestformat=json`. Los parámetros anidados se codifican al estilo PHP (`a[0][b]=1`). `moodlewsrestformat` solo admite `xml` (por defecto) o `json`. Los errores devuelven `{"exception":..,"errorcode":..,"message":..}` con HTTP 200.

> [!warning] Defectos conocidos del WS clásico
> Siempre HTTP 200 incluso en error, nombres planos `core_xxx_yyy` (RPC sobre HTTP, no REST), parámetros form-encoded anidados, token en query string, sin versionado explícito, esquema solo describible por `wsdoc.php`/SOAP WSDL.

## 6. AJAX (`lib/ajax/service.php`)

- Define `AJAX_SCRIPT`, `READ_ONLY_SESSION` (libera el bloqueo de sesión).
- Cuerpo: array JSON `[{"index":0,"methodname":"core_...","args":{...}}, ...]`; ejecuta en orden con `external_api::call_external_function($name,$args,true)`.
- **Semántica transaccional blanda**: si una llamada falla y hay cookie de sesión, **se detienen** las siguientes del lote (evita ejecutar "restaurar" tras fallar "respaldar").
- `service-nologin.php` permite solo funciones con `loginrequired=false`.
- Cache GET: con `cachekey` válido (menor o igual a time()) emite `Cache-Control: public, max-age=90 días, immutable` (útil para cadenas de idioma).
- En JS: módulo AMD `core/ajax` (`call([{methodname,args}])`), usado por Mustache/AMD de todo Moodle.

## 7. API REST nueva (Router, 5.0)

Introducida como base de la futura API: directorio `lib/classes/router/` sobre **Slim** (`slim/slim` en `lib/thirdpartylibs.xml`) con PSR-7/PSR-15.

| Pieza | Archivo / clase |
|---|---|
| Entrada | `r.php`; `route_resolver` adapta la URI si el router no está configurado en el servidor web |
| Cargador | `route_loader`, `abstract_route_loader` (`ROUTE_GROUP_API = '/api/rest/v2'`, `ROUTE_GROUP_SHIM`, `ROUTE_GROUP_PAGE`) |
| Atributo | `#[\core\router\route(path:, method:, title:, description:, pathtypes:, requestbody:, responses:)]` en clase y método |
| Descubrimiento | clases en el namespace `<componente>\route\api\*` (API), `route\shim\*` (URL antiguas), `route\controller\*` (páginas) |
| Middleware | `moodle_bootstrap`, `moodle_authentication`, `moodle_api_authentication`, `api_validation`, `validation`, `cors`, `error_handling`, `uri_normalisation`, `moodle_route_attribute` |
| Parámetros | `router\parameters\path_user`, `path_course`, `path_themename`, `header_language`, `query_returnurl`; `schema\parameters\path_parameter` |
| Respuestas | `payload_response`, `not_found_response`, `access_denied_response`, `invalid_parameter_response`... |
| OpenAPI | `schema\specification`, `openapi_base`; `apidocs::openapi_docs` sirve `GET /api/rest/v2/openapi.json` (`$group->get('/openapi.json', ...)`) generado por reflexión sobre los atributos |

Rutas reales hoy (muy pocas):

| Ruta | Clase |
|---|---|
| `/api/rest/v2/{user}/preferences[/{preference}]` (GET/POST/...) | `user/classes/route/api/preferences.php` |
| `/api/rest/v2/templates/{themename}/{component}/{identifier}` | `lib/classes/route/api/templates.php` |
| `/{course}/manage`, `/{course}/tags` (páginas) | `course/classes/route/controller/*` |
| `/admin.php`, `/tags.php` (shims) | `course/classes/route/shim/course_routes.php` |

> [!tip] Aprendizaje de diseño
> Moodle está migrando de "RPC plano" a rutas REST declarativas con OpenAPI **generado desde el código**. En Spring Boot el equivalente natural es `springdoc-openapi` + controladores REST; la dirección (contrato generado, validación de request/response contra el esquema, middleware de auth) es correcta.

## 8. Resumen del ciclo de vida de una llamada WS

```mermaid
sequenceDiagram
  participant App
  participant T as login/token.php
  participant S as webservice/rest/server.php
  participant E as external_api
  App->>T: user, pass, service=moodle_mobile_app
  T-->>App: token (+privatetoken)
  App->>S: wstoken, wsfunction, params
  S->>S: authenticate_by_token (servicio activo, IP, validuntil, capability)
  S->>E: call_external_function
  E->>E: validate_parameters, execute (validate_context + capabilities), clean_returnvalue
  E-->>App: JSON
```

## Lecciones para la nueva plataforma

- **Un único contrato de aplicación para todos los canales**: Moodle reutiliza las mismas funciones para móvil, AJAX y terceros. Replicar: capa de servicios (Spring `@Service`) con DTOs tipados, expuesta por controladores REST; el frontend Next.js y los clientes externos consumen el mismo contrato.
- **Esquema de entrada y salida explícito** (equivalente a `execute_parameters/returns`): usar Bean Validation en DTOs de entrada y DTOs de salida cerrados (nunca devolver entidades JPA); así se imita el filtrado de `clean_returnvalue`.
- **Evitar RPC plano y HTTP 200 en errores**: usar REST semántico (`/api/v1/courses/{id}/enrolments`), códigos HTTP correctos y `application/problem+json` (RFC 9457). Generar OpenAPI con `springdoc` y cliente TypeScript tipado para Next.js.
- **Scopes de servicio y tokens revocables**: replicar `external_services`/`external_tokens` como `api_clients` y `access_tokens` (hash del token, `scopes`, `valid_until`, `ip_allowlist`, `last_used_at`, `created_by`); preferir OAuth2/OIDC (Spring Authorization Server) con JWT corto + refresh en lugar de tokens permanentes en query string.
- **Autorización por capacidad, no por rol hardcodeado**: Moodle comprueba `require_capability` en cada función; mapear a `@PreAuthorize("hasPermission(#courseId,'course','forum:view')")` con un modelo RBAC por contexto (ver [[moodle-arquitectura-core]]).
- **Lotes con parada ante error** (patrón de `service.php`) es útil para el frontend; ofrecer endpoint batch o, mejor, GraphQL/BFF solo si hay necesidad real.
- **Cache inmutable por versión** para recursos estáticos/idioma (`cachekey` + `immutable`): replicar con URLs versionadas en Next.js.
- **No heredar**: protocolos múltiples (SOAP/XML-RPC), nombres `core_*_*` y 755 funciones sin versionar; empezar con REST/JSON versionado (`/v1`) y priorizar por casos de uso (matrícula, calificaciones, mensajería, contenido).
- **Servicio móvil dedicado**: Moodle aísla `moodle_mobile_app` como servicio con `downloadfiles/uploadfiles`; reproducir como cliente OAuth `mobile` con scopes propios.

## Rutas clave en el código

- `lib/db/services.php` (401 funciones `core_*` + servicio `moodle_mobile_app`), `mod/*/db/services.php`, `admin/tool/*/db/services.php`
- `lib/external/classes/external_api.php`, `external_value.php`, `external_single_structure.php`, `external_multiple_structure.php`, `external_function_parameters.php`, `util.php`
- `lib/externallib.php` (generación de tokens, helpers legado)
- `webservice/lib.php` (clase `webservice`, `webservice_base_server`), `webservice/rest/server.php`, `webservice/soap/`, `webservice/upload.php`, `webservice/pluginfile.php`, `webservice/classes/` (token_form, token_table)
- `login/token.php`, `tokenpluginfile.php`
- `lib/ajax/service.php`, `lib/ajax/service-nologin.php`, `lib/ajax/ajaxlib.php`
- `lib/classes/router/` (`route.php`, `route_loader.php`, `apidocs.php`, `middleware/`, `schema/`), `lib/classes/route/api/templates.php`, `user/classes/route/api/preferences.php`, `r.php`
- `lib/db/install.xml` (tablas `external_*`), `lib/moodlelib.php` (`EXTERNAL_TOKEN_*`, `MOODLE_OFFICIAL_MOBILE_SERVICE = 'moodle_mobile_app'`)
