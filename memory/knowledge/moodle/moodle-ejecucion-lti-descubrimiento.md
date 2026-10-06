---
tipo: conocimiento
estado: vigente
fecha: 2026-10-06
tags: [moodle, moodle5, ejecucion, api]
---

# Moodle 5.0 en ejecución - LTI 1.3: descubrimiento, registro y lanzamiento simulado

Experimento sobre la instancia real (`http://localhost:8080`, Moodle 5.0.11). Lectura de código en [[moodle-interoperabilidad-lti-oauth-estandares]]; otros experimentos en [[moodle-ejecucion-api-webservices]] y [[moodle-ejecucion-rest-v2-openapi]]. Contexto de actividades: [[moodle-mod-contenido-interactivo-externo]], [[moodle-libro-calificaciones]].

> [!info] Qué se hizo y qué no
> **Sin red externa** no hay LMS ni herramienta de terceros, pero el protocolo LTI 1.3 se puede ejercitar entero en local: Moodle actúa de **plataforma** (`mod_lti`) y un script Node (`lti_flow.js`) actúa de **herramienta** con una clave RSA generada localmente (`lti_keys.js`). Se completó: registro manual (PHP), registro dinámico (HTTP), lanzamiento `LtiResourceLinkRequest` (initiate login -> auth -> `id_token`), verificación de la firma contra `certs.php`, obtención de token de servicio (client_credentials + `private_key_jwt`), NRPS y AGS (scores/results hasta el libro de calificaciones). **No probado**: Deep Linking (`LtiDeepLinkingRequest`/`contentitem_return.php`), `enrol/lti` (Moodle como herramienta, requiere una plataforma que lance), lanzamiento LTI 1.1 y LTI 2 legado, descarga del JWKS remoto de la herramienta (Moodle bloquea `localhost` en su cliente cURL; por eso la herramienta se registró con clave RSA pegada, `keytype=RSA_KEY`, en lugar de `JWK_KEYSET`).
>
> Todo lo siguiente es **observado en la instancia** salvo marca *[código]*. Scripts: `memory/attachments/moodle-lab/api/` (`lti_keys.js`, `lti_register.php`, `lti_flow.js`, `lti_dynreg.php`, `dynreg_payload.json`, `oauth2_issuer.php`, `revert_ws.php`).

## 1. Endpoints de descubrimiento (respuestas reales)

| Endpoint | HTTP | ms | Bytes | Auth |
|---|---|---|---|---|
| `GET /mod/lti/certs.php` (JWKS de la plataforma) | 200 `application/json` | ~21 | 553 | ninguna |
| `GET /mod/lti/openid-configuration.php` | 200 | ~21 | 3 279 | ninguna |
| `GET /enrol/lti/jwks.php` (JWKS del rol herramienta) | 200 | - | - | ninguna |
| `POST /mod/lti/openid-registration.php` (registro dinámico) | 200/401 | 20-32 | 1,2 KB | `Authorization: Bearer <registration_token>` |
| `POST /mod/lti/token.php` (token de servicio) | 200/400 | ~26 | ~380 | `client_assertion` JWT RS256 |
| `GET /mod/lti/auth.php` (OIDC authorization endpoint) | 200 (form auto-submit) | ~52 | - | sesión Moodle del usuario |

### 1.1 `certs.php` (JWKS)

```json
{"keys":[{"kty":"RSA","alg":"RS256","kid":"61329407fa6b624134da","e":"AQAB",
          "n":"yKCd1az1BH1zvlEkOgPJqkHdrmVePMB7PO5MHGJFumXguRsM0-oHKK3n...","use":"sig"}]}
```

Una sola clave. El par se guarda en `mdl_config_plugins`: `mod_lti|kid` y `mod_lti|privatekey` (y `enrol_lti|lti_13_kid/lti_13_privatekey` para el rol herramienta) y se **genera de forma perezosa** la primera vez que hace falta *[código `mod_lti\local\ltiopenid\jwks_helper`]*. La clave privada vive en la tabla de configuración en claro, no en un keystore.

### 1.2 `openid-configuration.php` (recortado)

```json
{"issuer":"http://localhost:8080",
 "token_endpoint":"http://localhost:8080/mod/lti/token.php",
 "token_endpoint_auth_methods_supported":["private_key_jwt"],
 "token_endpoint_auth_signing_alg_values_supported":["RS256"],
 "jwks_uri":"http://localhost:8080/mod/lti/certs.php",
 "authorization_endpoint":"http://localhost:8080/mod/lti/auth.php",
 "registration_endpoint":"http://localhost:8080/mod/lti/openid-registration.php",
 "scopes_supported":["https://purl.imsglobal.org/spec/lti-bo/scope/basicoutcome",
   ".../lti-ags/scope/lineitem.readonly",".../lti-ags/scope/result.readonly",".../lti-ags/scope/score",
   ".../lti-ags/scope/lineitem",".../lti-nrps/scope/contextmembership.readonly",".../lti-ts/scope/toolsetting","openid"],
 "response_types_supported":["id_token"],"subject_types_supported":["public","pairwise"],
 "id_token_signing_alg_values_supported":["RS256"],
 "claims_supported":["sub","iss","name","given_name","family_name","email"],
 "https://purl.imsglobal.org/spec/lti-platform-configuration":{
   "product_family_code":"moodle","version":"5.0.11 (Build: 20261005)",
   "messages_supported":[{"type":"LtiResourceLinkRequest"},{"type":"LtiDeepLinkingRequest","placements":["ContentArea"]}],
   "variables":["basic-lti-launch-request","Context.id","Context.title","Context.label","User.id","User.username",
                "Person.name.full","Person.email.primary","Membership.role","Result.sourcedId","BasicOutcome.url","Moodle.Person.userGroupIds", "..."]}}
```

Observaciones: `issuer` = `wwwroot` (si el sitio se sirve en otra URL, el `iss` de los tokens cambia: **hay que fijar `wwwroot` bien**); sólo `private_key_jwt` y RS256; sólo dos tipos de mensaje (`LtiResourceLinkRequest`, `LtiDeepLinkingRequest` en `ContentArea`); ~38 variables de sustitución.

## 2. Qué se persiste al registrar una herramienta

### 2.1 Registro manual (API PHP `lti_add_type`) - `lti_register.php`

Se creó `LIVE_ws LTI Tool Node` (URL `http://localhost:9091/launch`, LTI 1.3, clave RSA pegada, NRPS + AGS, Deep Linking activado). Filas resultantes:

`mdl_lti_types` (1 fila):

| id | name | baseurl | tooldomain | state | course | coursevisible | ltiversion | clientid | createdby |
|---|---|---|---|---|---|---|---|---|---|
| 1 | LIVE_ws LTI Tool Node | `http://localhost:9091/launch` | `localhost:9091` | **1** (CONFIGURED; 2=PENDING, 3=REJECTED) | 1 (sitio) | **1** (preconfigurada visible en el selector) | `1.3.0` | `mmofC81h2MXlexF` (15 car. aleatorios) | 2 |

`mdl_lti_types_config` (pares `name/value` por tipo):

| name | value (ejemplo) |
|---|---|
| `keytype` | `RSA_KEY` (otra opción `JWK_KEYSET`) |
| `publickey` | PEM de la clave pública de la herramienta |
| `initiatelogin` | `http://localhost:9091/login` |
| `redirectionuris` | `http://localhost:9091/launch` (lista separada por saltos de línea) |
| `coursevisible`, `launchcontainer` | `1`, `1` |
| `sendname`, `sendemailaddr`, `acceptgrades` | `1`, `1`, `2` (0 nunca, 1 siempre, 2 delegar en el profesor) |
| `contentitem`, `toolurl_ContentItemSelectionRequest` | `1`, `http://localhost:9091/deeplink` |
| `ltiservice_gradesynchronization` | `2` (0 off, 1 sólo lineitem, 2 completo con creación de lineitems) |
| `ltiservice_memberships`, `ltiservice_toolsettings` | `1`, `0` |
| `customparameters` | `foo=bar\nuser=$User.username` |
| `organizationid_default`, `forcessl`, `servicesalt` | `SITEID`, `0`, sal aleatoria (usada para firmar sourcedid de Basic Outcomes) |

`mdl_lti` (una actividad): `typeid=1`, `course=4`, `instructorchoiceallowroster=1`, `instructorchoiceacceptgrades=1`, `grade=100`, `launchcontainer=1`, `servicesalt`, etc. Se crea además el ítem de calificación `mod/lti` y, al primer uso de AGS, una fila en `mdl_ltiservice_gradebookservices` (`gradeitemid=1276, courseid=4, typeid=1, ltilinkid=1, baseurl=http://localhost:9091/launch`).

Columnas completas (esquema real de PostgreSQL):

- `lti_types`: `id, name, baseurl, tooldomain, state, course, coursevisible, ltiversion, clientid, toolproxyid, enabledcapability, parameter, icon, secureicon, createdby, timecreated, timemodified, description`.
- `lti_types_config`: `id, typeid, name, value` (EAV).
- `lti_access_tokens`: `id, typeid, scope, token(32), validuntil, timecreated, lastaccess`.
- `lti`: `id, course, name, intro, introformat, timecreated, timemodified, typeid, toolurl, securetoolurl, instructorchoicesendname, ..., instructorchoiceacceptgrades, grade, launchcontainer, resourcekey, password, debuglaunch, showtitlelaunch, showdescriptionlaunch, servicesalt, icon, secureicon`.
- `ltiservice_gradebookservices`: `id, gradeitemid, courseid, toolproxyid, typeid, baseurl, ltilinkid, resourceid, tag, subreviewurl, subreviewparams`.
- Rol herramienta (`enrol/lti`): `enrol_lti_app_registration` (`platformid, clientid, authenticationrequesturl, jwksurl, accesstokenurl, status`), `enrol_lti_deployment` (`deploymentid, platformid`), `enrol_lti_tools`, etc. (0 filas en esta instancia: no se registró ninguna plataforma).

### 2.2 Registro dinámico (HTTP) - `lti_dynreg.php` + `openid-registration.php`

1. Moodle emite un **registration_token** (JWT RS256 firmado con la clave de plataforma, `sub`=nuevo `clientid`, `scope`=`reg-token-op:new-registration`, `exp`=1 h) *[código `startltiadvregistration.php`]*; el script lo reproduce.
2. La herramienta hace `POST /mod/lti/openid-registration.php` con `Authorization: Bearer <token>` y su JSON de registro (`dynreg_payload.json`).
3. Resultados observados:

| Petición | HTTP | Respuesta |
|---|---|---|
| sin cabecera Authorization | 401 | `missing_registration_token` (texto plano) |
| token válido + payload | **200** | JSON con `client_id` (`KW6lA2E1rQ1x2hI`), `deployment_id:"2"`, `scope` ampliado (`score`, `result.readonly`, `lineitem(.readonly)`, `contextmembership.readonly`), `claims` y `messages` |
| mismo token otra vez | 401 | `token_already_used` (el `clientid` ya existe en `lti_types`) |
| token basura (`abc.def.ghi`) | **404 con página HTML completa de error de Moodle** (excepción "Syntax error, malformed JSON" sin capturar; ~30 KB de HTML) | defecto: el endpoint API devuelve HTML |

Filas creadas: `lti_types` id 2 con **`state=2` (PENDING)**, `name=LIVE_ws Dynamic Tool`, `tooldomain=tool.example.org`, `keytype=JWK_KEYSET`, `publickeyset=https://tool.example.org/.well-known/jwks.json`, `initiatelogin`, `redirectionuris`, `customparameters=ctx=$Context.id`, `acceptgrades=2`, `ltiservice_gradesynchronization=1`, `ltiservice_memberships=1`, `contentitem=1`, `toolurl_ContentItemSelectionRequest`, `launchcontainer=3`. El administrador debe **aprobarla** (pasar a CONFIGURED) antes de poder usarla *[código]*. Validaciones del payload *[código `registration_helper::registration_to_config`]*: obligatorios `response_types` (debe incluir `id_token`), `initiate_login_uri`, `redirect_uris` (array), `client_name`, `jwks_uri`, `token_endpoint_auth_method=private_key_jwt`, bloque `.../lti-tool-configuration` con `domain` (debe coincidir con el dominio de `target_link_uri`).

## 3. Lanzamiento `LtiResourceLinkRequest` simulado (`lti_flow.js`)

Alumno `ws_student1` inicia sesión por formulario; la "herramienta" (script) ejecuta los pasos de LTI 1.3 contra Moodle.

**Paso 1 - `GET /mod/lti/launch.php?id=<cmid>`** devuelve un formulario auto-enviable hacia el `initiatelogin` de la herramienta (52 ms):

```json
{"iss":"http://localhost:8080","target_link_uri":"http://localhost:9091/launch","login_hint":"2016",
 "lti_message_hint":"{\"cmid\":613,\"launchid\":\"ltilaunch1_1098903422\"}",
 "client_id":"mmofC81h2MXlexF","lti_deployment_id":"1"}
```

`login_hint` = id de usuario; `lti_message_hint` identifica la actividad y el lanzamiento (el `launchid` se guarda en la sesión). `lti_deployment_id` = id del tipo.

**Paso 2 - la herramienta redirige a `GET /mod/lti/auth.php`** con `scope=openid&response_type=id_token&client_id&redirect_uri=http://localhost:9091/launch&login_hint&lti_message_hint&state&response_mode=form_post&nonce&prompt=none`. Moodle responde un formulario con `id_token` y `state` (se comprobó que `state` vuelve idéntico) (52 ms). Requiere la **cookie de sesión** del usuario en el navegador; `redirect_uri` debe estar en `redirectionuris`.

**Paso 3 - `id_token`**: cabecera `{"typ":"JWT","alg":"RS256","kid":"61329407fa6b624134da"}`; **firma verificada con la clave de `certs.php`**; vigencia 60 s (`iat`/`exp`). Claims (recortados):

```json
{"nonce":"af9ada8d3daba611","iss":"http://localhost:8080","aud":"mmofC81h2MXlexF","sub":"2016",
 ".../lti/claim/deployment_id":"1","...claim/target_link_uri":"http://localhost:9091/launch",
 "...claim/message_type":"LtiResourceLinkRequest","...claim/version":"1.3.0",
 "...claim/roles":["http://purl.imsglobal.org/vocab/lis/v2/membership#Learner"],
 "...claim/context":{"id":"4","label":"LIVE_ws_api","title":"LIVE_ws_api curso de pruebas API","type":["CourseSection"]},
 "...claim/resource_link":{"title":"LIVE_ws LTI activity","description":"","id":"1"},
 "given_name":"WS","family_name":"Alumno1","name":"WS Alumno1","email":"ws_student1@example.com",
 "...claim/ext":{"user_username":"ws_student1","lms":"moodle-2"},
 "...claim/custom":{"foo":"bar","user":"ws_student1","context_memberships_url":".../mod/lti/services.php/CourseSection/4/bindings/1/memberships"},
 "...claim/launch_presentation":{"locale":"en","document_target":"iframe","return_url":".../mod/lti/return.php?course=4&launch_container=3&instanceid=1&sesskey=..."},
 "...claim/tool_platform":{"product_family_code":"moodle","version":"2025041411","guid":"69240f77...","name":"demo","description":"Aulas Demo"},
 "...lti-bo/claim/basicoutcome":{"lis_result_sourcedid":"{\"data\":{...},\"hash\":\"64a1...\"}","lis_outcome_service_url":".../mod/lti/service.php"},
 "...lti-ags/claim/endpoint":{"scope":[".../lineitem",".../lineitem.readonly",".../result.readonly",".../score"],
     "lineitems":".../mod/lti/services.php/4/lineitems?type_id=1","lineitem":".../mod/lti/services.php/4/lineitems/1276/lineitem?type_id=1"},
 "...lti-nrps/claim/namesroleservice":{"context_memberships_url":".../CourseSection/4/bindings/1/memberships","service_versions":["1.0","2.0"]}}
```

Notas: `sub` es el id interno del usuario (no pseudónimo; el `subject_types_supported` anuncia `pairwise` pero no se usa); el `return_url` incluye un `sesskey` de la sesión del usuario; la actividad ya contiene el claim legacy de Basic Outcomes junto a AGS; los nombres de variables de las `customparameters` se resuelven en el servidor (`$User.username` -> `ws_student1`); el `lineitem` (id 1276 = `gradeitem` del recurso) se **crea en el lanzamiento**.

**Paso 4 - token de servicio** `POST /mod/lti/token.php` (`grant_type=client_credentials`, `client_assertion_type=urn:ietf:params:oauth:client-assertion-type:jwt-bearer`, `client_assertion` = JWT RS256 firmado con la **clave privada de la herramienta** con `iss=sub=client_id`, `aud=<token endpoint>`, `jti`, `exp`+60 s, y `scope` solicitado):

```json
200 {"access_token":"f44c43f293269892ae5d7672a2dfe3c7","token_type":"Bearer","expires_in":3600,"scope":"...lineitem ...score ...result.readonly ...contextmembership.readonly"}   (26 ms)
400 (firmado con otra clave) {"error":"Signature verification failed"}
```

Se persiste una fila en `lti_access_tokens` (`typeid=1`, `scope` JSON, `token` de 32 car., `validuntil=now+3600`). El token es **opaco** (no JWT) y de 1 h.

**Paso 5 - NRPS** `GET .../CourseSection/4/bindings/1/memberships` con `Bearer` (67 ms): `{"id":...,"context":{"id":"4","label":"LIVE_ws_api","title":...},"members":[{"status":"Active","roles":["Learner"],"user_id":"2016","name":"WS Alumno1","given_name":"WS","family_name":"Alumno1","email":"...","ext_user_username":"ws_student1"},...]}`.

**Paso 6/7/8 - AGS**:

| Operación | Resultado | ms |
|---|---|---|
| `GET /mod/lti/services.php/4/lineitems?type_id=1` | `[{"id":".../lineitems/1276/lineitem?type_id=1","label":"LIVE_ws LTI activity","scoreMaximum":100,"resourceLinkId":"1","ltiLinkId":"1"}]` | 39 |
| `POST .../lineitem/scores?type_id=1` (`application/vnd.ims.lis.v1.score+json`) cuerpo `{"userId":"2016","scoreGiven":80,"scoreMaximum":100,"activityProgress":"Completed","gradingProgress":"FullyGraded","timestamp":"..."}` | **200** vacío; `grade_grades.finalgrade=80.00000` del ítem 1276 | 66 |
| `GET .../lineitem/results?type_id=1&user_id=2016` | `[{"userId":"2016","resultScore":80,"resultMaximum":100,"scoreOf":".../lineitem?type_id=1","timestamp":"2026-10-06T17:31:51+01:00"}]` | - |

Error observado al construir mal la URL de scores (añadiendo `/scores` tras `?type_id=1`): HTTP 400 `{"status":400,"reason":"No handler found for /4/lineitems/1276/lineitem application/vnd.ims.lis.v1.score+json"}`.

Tabla de latencias del flujo (una pasada): login 72 ms, `launch.php` 52, `auth.php` 52, `token.php` 26, NRPS 67, AGS lineitems 39, AGS score 66.

## 4. Otros descubrimientos relevantes

| Tema | Observado |
|---|---|
| Servicios LTI activos | `ltiservice_gradebookservices` (AGS), `memberships` (NRPS), `toolsettings`, `basicoutcomes`, `profile`, `toolproxy` *[carpeta `mod/lti/service/`]* |
| Alcance del JWKS de plataforma | **una única clave para todo el sitio** y todas las herramientas |
| OAuth2 issuers (para `auth/oauth2` y repositorios) | `oauth2_issuer.php` creó el issuer estándar `google` sin red: 1 fila en `oauth2_issuer` (`servicetype=google`, `enabled=1`, `showonloginpage=1`, `loginscopes="openid profile email"`, `basicauth=0`, `requireconfirmation=1`), 6 filas en `oauth2_endpoint` (`discovery_endpoint`, `authorization_endpoint`, `device_authorization_endpoint`, `token_endpoint`, `userinfo_endpoint`, `revocation_endpoint`) y 9 en `oauth2_user_field_mapping` (`given_name->firstname`, `family_name->lastname`, `email->email`, `locale->lang`, `picture->picture`, ...). **El issuer apareció habilitado y visible en el login por defecto**; se borró (`--cleanup`, 0 filas). La conexión real al IdP no se pudo probar (sin Internet). |
| Mobile / site-info | `tool_mobile_get_public_config` y `core_webservice_get_site_info`: ver [[moodle-ejecucion-api-webservices]] |

## Lecciones para la nueva plataforma

- **Implementar LTI 1.3 como un módulo aislado con las mismas piezas**: (1) registro de herramienta (`tool_registration`: nombre, `client_id`, `deployment_id`, `initiate_login_url`, `redirect_uris[]`, clave pública o `jwks_url`, scopes de servicios, estado `PENDING/CONFIGURED/REJECTED`, visibilidad curso/sitio); (2) claves de plataforma con `kid` y **rotación** (aquí hay una clave eterna en config); (3) `/.well-known/openid-configuration`, `/lti/jwks`, `/lti/auth`, `/lti/token`; (4) NRPS y AGS con tablas `lineitem`, `score`, `result`.
- **Seguir el modelo EAV sólo si hace falta**: `lti_types_config` es una tabla `name/value` flexible pero opaca; en PostgreSQL usar columnas tipadas para lo estable y un `jsonb` para extras, con migraciones.
- **Registro dinámico** (`openid-registration`) con token de un solo uso (`sub`=clientid, 1 h) y aprobación manual (`PENDING`) es un buen patrón; corregir lo que Moodle hace mal: responder siempre JSON (`problem+json`), nunca HTML ni 404 para token inválido.
- Un `id_token` de 60 s con `nonce`, `state` y `aud=client_id`; token de servicio de 1 h **opaco con scopes** guardado en tabla (`lti_access_tokens`) para poder revocar; o JWT de 1 h con `jti` y lista de revocación.
- Lanzamiento: el `lti_message_hint` ata el flujo OIDC al recurso y al usuario; en Spring guardar el `launch` (`launchid`, `nonce`, `cmid`, `userid`, `exp`) en BD/Redis y validarlo en `/lti/auth`.
- AGS: crear el `lineitem` al lanzar, aceptar `scoreGiven/scoreMaximum` y **escalar al máximo del ítem** del libro de calificaciones; probar con herramientas de certificación IMS (no disponibles aquí).
- El `sub` debería ser un **identificador opaco por herramienta** (pairwise) para minimizar PII; Moodle usa el id interno.
- Fijar `issuer` a la URL pública canónica y validar que coincida en tests.
- Para probar en CI sin red: reutilizar este patrón (herramienta Node/JUnit que firma JWT con clave local y verifica contra el JWKS de la plataforma).

## Rutas clave en el código

- `mod/lti/launch.php`, `auth.php`, `token.php`, `certs.php`, `openid-configuration.php`, `openid-registration.php`, `startltiadvregistration.php`, `contentitem.php`, `contentitem_return.php`, `services.php`, `service.php`.
- `mod/lti/locallib.php` (`lti_add_type`, `lti_prepare_type_for_save`, `lti_get_launch_data`, `lti_build_login_request`, `lti_sign_jwt`, constantes `LTI_TOOL_STATE_*`, `LTI_SETTING_*`, `LTI_RSA_KEY/JWK_KEYSET`).
- `mod/lti/classes/local/ltiopenid/registration_helper.php` (`registration_to_config`, `config_to_registration`, `validate_registration_token`), `jwks_helper.php`.
- `mod/lti/service/{gradebookservices,memberships,toolsettings,basicoutcomes,profile,toolproxy}/`.
- `mod/lti/db/install.xml` (tablas `lti`, `lti_types`, `lti_types_config`, `lti_access_tokens`...), `enrol/lti/classes/local/ltiadvantage/`, `enrol/lti/jwks.php`.
- `lib/classes/oauth2/` (`api.php`, `issuer.php`, `endpoint.php`, `user_field_mapping.php`), `admin/tool/oauth2/`.
