---
tipo: conocimiento
estado: vigente
fecha: 2026-10-06
tags: [moodle, moodle5, ejecucion, api]
---

# Moodle 5.0 en ejecución - REST v2 (router Slim) y OpenAPI

Contrapunto "moderno" de [[moodle-ejecucion-api-webservices]]. Lectura de código previa en [[moodle-webservices-api-externa]] (sección 7) y [[moodle-bootstrap-routing-di]]. Relacionada: [[moodle-ejecucion-lti-descubrimiento]].

> [!info] Alcance
> Probado en la instancia real `http://localhost:8080` (Moodle 5.0.11, `debug=DEVELOPER`). Script: `memory/attachments/moodle-lab/api/rest_v2_probe.sh`; especificación descargada: `memory/attachments/moodle-lab/api/openapi-v2.json` (24 304 B). Se marca *[código]* lo que se deduce leyendo fuente.

## 1. Descubrimiento

| URL | Resultado observado |
|---|---|
| `GET /r.php/api/rest/v2/openapi.json` | 200, `application/json`, 24 304 B, **~350-450 ms** (se genera por reflexión en cada petición; sin caché), **no requiere autenticación** |
| `GET /api/rest/v2/openapi.json` (sin `r.php`) | 200 igual: nginx de esta instancia reescribe a `r.php` |
| `GET /r.php/api/rest/v2` (raíz), `/docs`, `/r.php/api/docs` | 404 (`{"message":"404 Not Found"}` con `Accept: application/json`; HTML Slim si no) |

Cabecera del documento: `openapi: 3.1.0`, `info.title "Moodle LMS"`, `info.version "2025041411"` (la versión interna de Moodle, no de la API), `servers[0].url = http://localhost:8080/r.php/api/rest/v2`, licencia GPL v3. `security` global: `[{api_key: []}, {cookie: []}]` con `securitySchemes` `api_key` (header `api_key`) y `cookie` (`MoodleSession`).

> [!warning] Esquema declarado != implementado
> El OpenAPI anuncia `api_key`, y CORS permite las cabeceras `api_key` y `Authorization`, pero el middleware de autenticación **sólo implementa cookie** (comentario literal en `moodle_api_authentication_middleware`: "Currently only Cookie authentication is supported") *[código]*. Probado: enviar un token WS en `api_key:` o en `Authorization: Bearer` se ignora y el endpoint trata la petición como no autenticada.

## 2. Catálogo real de rutas (sólo 5 operaciones en 5.0.11)

Extraído del JSON y de los `#[route]` *[código]*:

| Método | Ruta (prefijo `/api/rest/v2`) | Clase | Auth |
|---|---|---|---|
| GET | `/user/{user}/preferences` | `user/classes/route/api/preferences.php::get_preferences` | `require_login` + sólo el propio usuario |
| POST | `/user/{user}/preferences` | `...::set_preferences` (varias preferencias) | idem |
| GET | `/user/{user}/preferences/{preference}` | `get_preferences` | idem |
| POST | `/user/{user}/preferences/{preference}` | `set_preference` | idem |
| GET | `/core/templates/{themename}/{component}/{identifier}` | `lib/classes/route/api/templates.php` | **pública** (`security: []`) |

Parámetros reutilizables en `components.parameters`: `path_user` (regex `^(current|\d+|idnumber:.+|username:.+)$`), `path_themename`, `path_component`, `header_language`. Respuestas comunes: `invalid_parameter_response` (400) y `not_found_response` (404), ambas con `{message, errorcode, stacktrace}`. Los métodos no tienen `operationId`; `components.schemas` sólo contiene 2 objetos (`array_of_strings`, `stacktrace`).

Además existen rutas **no API** del mismo router (controladores de página `/{course}/manage`, `/{course}/tags`, y *shims* `/admin.php`, `/tags.php`) que no aparecen en OpenAPI.

## 3. Autenticación y CSRF

- **Cookie de sesión (`MoodleSession`)**: tras el login por formulario, las llamadas con cookie funcionan. El middleware llama `require_login()` sólo si la ruta lo exige; **no existe token ni OAuth**.
- **Petición sin autenticar a una ruta "con login"**: en vez de 401 respondió **403** con `"You do not have permission to view or edit preferences for other users."` (el chequeo `check_user` corre con `$USER->id = 0` y no se llegó a pedir login). Es decir, la ausencia de sesión se confunde con "usuario ajeno".
- **Sin `sesskey`**: `POST /user/2016/preferences/calendar_startwday` con cookie, `Content-Type: application/json` y **sin `sesskey`** devolvió 200 y guardó el valor (también con `?sesskey=`, que se ignora). El router v2 **no valida CSRF** por sesskey; la mitigación depende de la cookie (SameSite) y de exigir JSON. `Access-Control-Allow-Origin: *` está presente en todas las respuestas (el navegador no enviará cookies cross-origin con comodín, pero la combinación merece revisión).
- `Cache-Control: no-store, no-cache, must-revalidate` en las respuestas de API.

## 4. Peticiones y respuestas reales (recortadas)

```text
GET /r.php/api/rest/v2/user/current/preferences/calendar_startwday      (cookie)
200  {"calendar_startwday": "3"}                                       ~28 ms

POST /r.php/api/rest/v2/user/2016/preferences/calendar_startwday
     Content-Type: application/json   {"value":"1"}
200  {"calendar_startwday": "1"}                                       ~33 ms

POST /r.php/api/rest/v2/user/2016/preferences
     {"preferences":{"calendar_startwday":"2","calendar_persistflt":"1"}}
200  {"calendar_persistflt":"1","calendar_startwday":"2"}

GET  /r.php/api/rest/v2/core/templates/boost/core/loginform?includecomments=true   (sin auth)
200  {"templates":{"core/loginform":"<div class=\"loginform\">..."},
      "strings":{"core/loginto":"Log in to {$a}","core/username":"Username"}}   ~30 ms, 13 830 B (28 961 B con comentarios)
```

Detalles observados:

- `{user}` acepta `current`, el id numérico (`2016`) y `username:ws_student1`; `idnumber:xxx` también (404 si no existe). **`id:2016` -> 404** aunque la descripción del propio OpenAPI documenta el formato `id:[id]` (la regex del esquema sólo admite dígitos): incoherencia entre documentación y validador.
- Las preferencias sólo se pueden escribir si están declaradas en `core\user::fill_preferences_cache()` (≈60 definiciones: `calendar_startwday`, `block_myoverview_user_view_preference`, `drawer-open-index`, `forum_discussionlistsortorder`, regex `^block_myoverview_hidden_course_(\d)+$`...). Cada una lleva `type`, `choices`, `permissioncallback`. `drawer-open-nav` **no** está definida -> 400. Es una "lista blanca" tipada, a diferencia de `core_user_set_user_preferences` clásico.
- Respuesta "set" devuelve sólo las preferencias escritas, como cadenas (`"1"`), aunque el esquema sea `bool`/`int`.
- **Lotes no atómicos**: `{"preferences":{"calendar_startwday":"3","nope":"1"}}` -> 400 por `nope`, pero `calendar_startwday=3` **ya quedó guardado** (verificado leyéndolo después).

## 5. Errores y validación

| Caso | HTTP | Cuerpo (sin `stacktrace`) |
|---|---|---|
| Usuario inexistente / `me` / `abc` / `id:2016` | 404 | `{"message":"No user was found with an identifier of 'me'","errorcode":"itemnotfound"}` |
| Preferencias de otro usuario | 403 | `{"message":"error/You do not have permission to view or edit preferences for other users.","errorcode":"You do not have permission..."}` (el `errorcode` repite el mensaje: defecto) |
| Preferencia desconocida, valor fuera de `choices` (`calendar_startwday=9`), clave inexistente | 400 | `{"message":"Invalid parameter value detected","errorcode":"invalidparameter"}` (sin indicar qué campo; el detalle sólo está en el stacktrace) |
| Cuerpo form-encoded (`value=1`) | 400 | idem (Slim sólo parsea JSON/XML según `Content-Type`) |
| Cuerpo no JSON (`garbage`) con `Content-Type: json` | **200 `[]`** | se trata como cuerpo vacío y no escribe nada |
| Plantilla inexistente | 404 | `{"message":"No template was found with an identifier of 'core/nope_nope'","errorcode":"itemnotfound"}` |
| `includecomments=0` o `=abc` o `=1` | **500** HTML "Slim Application Error" | el `PARAM_BOOL` de la query sólo acepta `true`/`false`; un valor distinto provoca error no controlado (fuga al renderer HTML) |
| Parámetro de query no declarado (`?foo=1`) | 200 | se ignora aunque `request_validator` comprueba "undeclared params" *[código]*: no falla en esta ruta |
| Tema inexistente (`/templates/zzz/...`) | 200 | cae al tema por defecto |
| Ruta inexistente | 404 | HTML Slim (sin `Accept: application/json`) o `{"message":"404 Not Found"}` |
| Método no soportado (`PUT`, `OPTIONS`) | 405 | HTML, cabecera `Allow: GET, POST`; **no hay respuesta a preflight CORS** (OPTIONS devuelve 405 aunque haya middleware `cors`) |

Todos los errores JSON incluyen un `stacktrace` de ~7-10 KB en modo desarrollo (la respuesta de error mide 6,9-9,7 KB frente a 30-300 B de contenido útil). En producción debería desaparecer (no verificado con `debug=0`; no se cambió el nivel de depuración de la instancia).

### 5.1 Validación de request/response contra el esquema

- Entrada: `request_validator` valida path (404 si falla), query (parámetros declarados con tipo `PARAM_*`), cabeceras y cuerpo (`schema_object->validate_data`) *[código `lib/classes/router/request_validator.php`]*; un cuerpo requerido ausente lanza `Missing request body`.
- Salida: existe `response_validator` (valida la respuesta contra el esquema declarado, útil en desarrollo/PHPUnit) *[código; no se activa en el sitio]*.
- El documento OpenAPI se **genera a partir de los atributos** (`route`, `pathtypes`, `requestbody`, `responses`), garantizando que doc y código no divergen... salvo en las incoherencias de 4 (`id:`, `api_key`).

## 6. Latencias

Local, 1 petición cada una (curl `-w`), servidor en la misma máquina:

| Operación | ms | Bytes |
|---|---|---|
| `GET openapi.json` | 350-450 | 24 304 |
| `GET user/current/preferences` | 28 | 256 |
| `GET user/{id}/preferences/{pref}` | 29 | 31 |
| `POST user/{id}/preferences/{pref}` | 33 | 33 |
| `POST user/{id}/preferences` (múltiple) | 31-38 | ~60 |
| `GET core/templates/...` (13,8 KB) | 30-35 | 13 830 |
| 404 de ruta inexistente | 4-6 | 34 / 665 |
| 405 método no permitido | 7 | 667 |

La v2 es algo más ligera que `server.php` (28-35 ms frente a 35-45 ms) porque no valida token ni arma el servicio externo, pero sigue arrancando Moodle por petición (los 404 de ruta a 4-6 ms sugieren, como inferencia no verificada, que Slim aborta antes del bootstrap completo).

## 7. Comparativa con web services clásicos

| Aspecto | WS clásico (`server.php`) | REST v2 (`r.php/api/rest/v2`) |
|---|---|---|
| Superficie | 754 funciones | **5 operaciones** |
| Estilo | RPC plano `wsfunction=core_xxx` | recursos y verbos (`/user/{user}/preferences/{pref}`) |
| Auth | token (`wstoken`) por servicio, expiración, IP | **sólo cookie de sesión**, sin token ni OAuth (API key sólo declarada) |
| CSRF | no aplica (token) | **no se exige sesskey** |
| Códigos HTTP | siempre 200 | 400/403/404/405/500 reales |
| Cuerpo de error | `{exception,errorcode,message,debuginfo}` | `{message,errorcode,stacktrace}` (+ HTML en 405/404/500) |
| Contenido | form-urlencoded anidado (`a[0][b]`) | JSON |
| Documentación | `wsdoc.php`, WSDL SOAP | OpenAPI 3.1 autogenerado |
| Validación | `validate_parameters` por tipo | atributos `route` + `PARAM_*` + `schema_object` |
| Versionado | ninguno (`version` por función) | prefijo `/v2` |
| Lotes | arrays en la misma función | no hay |
| Paginación | por función, inconsistente | n/a (sin listados) |

## Lecciones para la nueva plataforma

- **El diseño objetivo de Moodle (rutas REST + OpenAPI generado + códigos HTTP + validación declarativa) es el correcto**, pero aún no está completo: replicar la dirección, no el estado actual. En Spring: `springdoc-openapi` genera el contrato y Bean Validation cubre las validaciones; probar doc==comportamiento con contract tests (la discrepancia `id:` vs regex y `api_key` es justo lo que un test de contrato habría detectado).
- **Autenticación coherente con lo anunciado**: token Bearer (JWT corto + refresh) para apps/terceros y cookie `HttpOnly; SameSite` + token CSRF (o doble envío) para el frontend Next.js. No dejar rutas que aceptan cookie sin protección CSRF.
- **401 vs 403**: sin credenciales debe ser 401 con `WWW-Authenticate`; Moodle da 403 "otro usuario".
- **Errores `application/problem+json`** con `type`, `title`, `status`, `detail`, `instance`, y lista de errores por campo; **nunca** HTML ni stacktrace; una sola forma de error para 400/404/405/500 (aquí hay cuatro formas).
- **Validación estricta y observable**: query booleana inválida no puede dar 500; `?foo=1` debe rechazarse o documentarse; cuerpo con JSON inválido debe ser 400 (no 200 `[]`).
- **Lotes atómicos** (`@Transactional`) o resultado por elemento explícito (207-style); Moodle aplicó la mitad.
- Servir el OpenAPI **cacheado** (350-450 ms por petición es un coste evitable) y generar el cliente TypeScript para Next.js desde él.
- Lista blanca tipada de preferencias de usuario (`type`, `choices`, `permission`) es una buena idea a copiar: tabla `user_preference_definitions` o enum + validador por clave.
- Soportar identificadores flexibles de usuario (`current`, `id`, `username:`) pero **documentar y probar** exactamente los que se soportan.

## Rutas clave en el código

- `r.php`, `lib/classes/router.php` (`serve`, línea ~324 `Slim\App::run`), `lib/classes/router/route_resolver.php`, `route_loader.php` (`ROUTE_GROUP_API = '/api/rest/v2'`).
- `lib/classes/router/route.php` (atributo `#[route]`), `lib/classes/router/schema/specification.php` (documento OpenAPI, esquemas `api_key`/`cookie`), `lib/classes/router/apidocs.php` (`openapi.json`).
- Middleware: `lib/classes/router/middleware/{moodle_bootstrap,moodle_api_authentication,api_validation,cors,error_handling,uri_normalisation,moodle_route_attribute}_middleware.php`.
- `lib/classes/router/request_validator.php`, `response_validator.php`, `parameters/path_user.php` (resolución `current|id|idnumber:|username:`), `schema/parameters/*`, `schema/response/*`.
- `user/classes/route/api/preferences.php` + `lib/classes/user.php::fill_preferences_cache()`, `lib/classes/route/api/templates.php`.
- `course/classes/route/controller/*`, `course/classes/route/shim/course_routes.php` (rutas de página y shims).
