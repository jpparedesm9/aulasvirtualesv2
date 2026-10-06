---
tipo: conocimiento
estado: vigente
fecha: 2026-10-06
tags: [moodle, moodle5, ejecucion, api]
---

# Moodle 5.0 en ejecución - Web services clásicos probados en vivo

Complementa [[moodle-webservices-api-externa]] (lectura de código) y [[moodle-profundo-contrato-app-movil-api]]. Aquí sólo hay **observaciones de una instancia real** (Moodle 5.0.11, nginx + php-fpm, PostgreSQL, `http://localhost:8080`, `debug=32767` DEVELOPER) y la marca *[código]* cuando algo se explica leyendo fuente. Relacionadas: [[moodle-ejecucion-rest-v2-openapi]], [[moodle-ejecucion-lti-descubrimiento]], [[moodle-laboratorio-ejecucion-real]], [[moodle-cuestionario]], [[moodle-mensajeria-calendario-social]].

> [!info] Scripts reproducibles
> Todo está en `memory/attachments/moodle-lab/api/`: `setup_ws.php` (prepara curso/usuarios/servicio/tokens), `ws.sh` (curl con tiempo/tamaño), `quiz_flow.py` (intento completo), `bench.py` (latencias), `bulk.py` (POST masivo), `ajax_session.sh`, `ajax_sesskey_check.sh`, `grant_rest_cap.php`, `enable_mobile.php`, `revert_ws.php`. Los tokens se guardan en `tokens.local.json` (ignorado por git).

## 1. Qué hubo que activar (y cómo revertirlo)

| Cambio hecho en la instancia | Cómo | Revertir |
|---|---|---|
| `enablewebservices=1` | `set_config` / `cfg.php` (antes: 0) | `revert_ws.php` |
| `webserviceprotocols=rest` | `set_config` (antes: sin valor) | idem |
| Servicio externo propio `LIVE_ws_lab` (shortname `live_ws_lab`, 37 funciones, sin `restrictedusers`) | `webservice::add_external_service` + `add_external_function_to_service` | `delete_service` |
| Tokens permanentes (admin, `ws_teacher`, `ws_student1`) con nombre `ws_lab` | `\core_external\util::generate_token` | borrado con el servicio |
| Rol `ws_rest_user` (capability `webservice/rest:use` a nivel sistema) asignado a `ws_teacher` y `ws_student1` | `grant_rest_cap.php` | `delete_role` |
| `enablemobilewebservice=1` (servicio `moodle_mobile_app` pasa a `enabled=1`) | `enable_mobile.php` | `enable_mobile.php 0` |
| Curso `LIVE_ws_api` (id 4), usuarios `ws_teacher`, `ws_student1/2`, `ws_api_*`, `ws_bulk_*`, quiz `LIVE_ws Quiz API` (id 2, 3 V/F), foro `LIVE_ws Foro API` | `setup_ws.php`, `bulk.py` | no se borran (datos propios) |

> [!warning] Efecto lateral descubierto al activar el servicio móvil
> Escribir el ajuste `enablemobilewebservice` (clase `admin_setting_enablemobileservice`) **concede `webservice/rest:use` al rol `user` (usuarios autenticados) a nivel sistema** *(observado en `mdl_role_capabilities`: `user|permission 1|contextid 1`; y comprobado: tras activarlo, `ws_student2`, sin rol propio, pudo usar REST con el token móvil)*. `revert_ws.php` lo retira con `unassign_capability`. Además, por defecto el ajuste vale `is_https() ? 1 : 0`, es decir **sobre HTTP el servicio móvil está desactivado** *[código `admin/tool/mobile/settings.php`]* y `login/token.php?service=moodle_mobile_app` respondía `servicenotavailable` hasta activarlo.

## 2. Contrato de transporte observado

- Endpoint: `POST|GET /webservice/rest/server.php` con `wstoken`, `wsfunction`, `moodlewsrestformat=json`. GET funciona con los mismos parámetros (token en la URL, queda en logs de nginx).
- Sin `moodlewsrestformat` (o con valor desconocido como `yaml`) **responde XML** (`<RESPONSE><SINGLE><KEY name="...">`); los errores también en XML (`<EXCEPTION class=...><ERRORCODE>..<MESSAGE>`).
- **Siempre HTTP 200**, incluso con token inválido o excepción. Excepciones: `enablewebservices=0` o protocolo `rest` desactivado -> **HTTP 403 con cuerpo vacío** (observado en ambos casos).
- Parámetros anidados al estilo PHP: `users[0][username]=...`, `options[ids][0]=4`, `enrolments[1][userid]=...`.
- Una petición = una función. **No hay multi-llamada ni batch** en `server.php` (el batch sólo existe en AJAX, ver §7). Lo "masivo" se consigue pasando arrays (§8).
- Idioma: la respuesta usa el `lang` del usuario del token (`en` aquí).

### 2.1 Formato de error

```json
{"exception":"core\\exception\\invalid_parameter_exception","errorcode":"invalidparameter",
 "message":"Invalid parameter value detected",
 "debuginfo":"users => Invalid parameter value detected: Missing required key in single structure: firstname"}
```

Campos: `exception` (clase PHP), `errorcode` (clave de cadena), `message` (traducido), `debuginfo` (**sólo con debug >= DEVELOPER**; aquí aparece y llega a filtrar SQL: `SELECT * FROM {external_functions} WHERE name = ?`). En producción (`debug=0`) desaparece. `token.php` (otro endpoint) devuelve además `stacktrace`, `reproductionlink` y HTTP 200.

| Caso (observado) | `errorcode` | `exception` | Notas |
|---|---|---|---|
| Token inexistente / sin token | `invalidtoken` | `core\exception\moodle_exception` | "Invalid token - token not found" |
| Token caducado (`validuntil` pasado) | `accessexception` | `webservice_access_exception` | debuginfo "token expired - check validuntil". **El token se borra de `external_tokens` en ese primer rechazo** (verificado: la fila desapareció) |
| Restricción IP no coincide | `accessexception` | `webservice_access_exception` | "IP:127.0.0.1 is not supported - check this allowed user" |
| Usuario suspendido | `wsaccessusersuspended` | `moodle_exception` | |
| Usuario `auth=nologin` | `wsaccessusernologin` | `moodle_exception` | |
| Servicio deshabilitado / `restrictedusers=1` sin autorizar / `requiredcapability` no cumplida / función fuera del servicio | `accessexception` | `webservice_access_exception` | **mismo mensaje genérico** con 7 causas posibles listadas en `debuginfo` (no distingue) |
| Usuario sin `webservice/rest:use` | `accessexception` | `webservice_access_exception` | "missing capability: webservice/rest:use" |
| Función inexistente | `invalidrecord` | `dml_missing_record_exception` | filtra la consulta SQL en debuginfo |
| Parámetro obligatorio ausente | `invalidparameter` | `invalid_parameter_exception` | `Missing required key in single structure: firstname` |
| Tipo erróneo | `invalidparameter` | idem | `the value is "abc", the server was expecting "int" type` |
| Sin capability de negocio (p. ej. alumno crea usuarios) | `nopermissions` | `required_capability_exception` | "(Create users)" |
| Validación de negocio (usuario duplicado, email inválido, contraseña débil) | `invalidparameter` / mensaje HTML como `errorcode` | | la política de contraseñas devuelve **HTML en `errorcode`** (`<div>Passwords must be at least 8...`) |
| Rol no asignable | `wsusercannotassign` | `moodle_exception` | |
| Usuario inexistente en enrol | `invaliduser` | `dml_missing_record_exception` | |

## 3. Tokens y `login/token.php`

| Prueba | Respuesta observada |
|---|---|
| `POST /login/token.php` `service=live_ws_lab` usuario válido | `{"token":"da2ac4...","privatetoken":null}`, 64 B, ~64 ms. Repetir devuelve **el mismo token** (reutiliza el permanente) |
| Mismo con GET (usuario y clave en URL) | funciona igual (riesgo de logs) |
| Clave mala | `{"error":"Invalid login, please try again","errorcode":"invalidlogin","stacktrace":...}` HTTP 200 |
| Falta `service` | `{"error":"A required parameter (service) was missing","errorcode":"missingparam",...}` |
| `service=moodle_mobile_app` con el servicio desactivado | `servicenotavailable` |
| `service=moodle_mobile_app` ya activado | token OK; `privatetoken: null` (**sólo se emite sobre HTTPS** *[código]*), pero `core_webservice_get_site_info` sí trae `userprivateaccesskey` |
| Usuario sin `webservice/rest:use` pidiendo `live_ws_lab` | `cannotcreatetoken`: "No permission to create web service token" (comprobado antes de activar el servicio móvil) |
| Administrador por `token.php` | también emite token (se reutilizó el creado por script) |

- `tool_mobile_get_autologin_key` con token válido sobre HTTP: `apprequired` ("only available when accessed via the Moodle mobile or desktop app"); con `User-Agent: MoodleMobile 4.5.0` -> `httpsrequired`. **No se pudo probar** el flujo completo (requiere HTTPS).
- `tool_mobile_get_public_config` (sin login en AJAX; por REST exige token) devuelve 881 B con `wwwroot`, `typeoflogin:1`, `launchurl`, `tool_mobile_iosappid`, `enablemobilewebservice`, etc. (ver tabla de latencias).
- `core_webservice_get_site_info` con el servicio móvil: **29 354 B**, incluye `functions` (425 entradas `{name,version}`), `advancedfeatures` (12 flags), `userprivateaccesskey`, `userquota`, `usermaxuploadfilesize`, `version 2025041411`, `release 5.0.11 (Build: 20261005)`. Con el servicio propio: 3 485 B (37 funciones).

## 4. Funciones por servicio (BD)

| Servicio | Funciones asociadas (`external_services_functions`) |
|---|---|
| `moodle_mobile_app` | **425** (coincide con el inventario del código) |
| `live_ws_lab` (propio) | 37 |
| Total `external_functions` registradas | **754** (401 `moodle`/core, `mod_quiz` 33, `mod_assign` 25, `tool_dataprivacy` 25, `mod_forum` 19, `mod_workshop` 19, `mod_glossary` 18, `tool_lp` 17, `mod_lesson` 17, `mod_lti` 16, `mod_feedback` 15, `mod_data` 13...) |

La suma 755 de [[moodle-webservices-api-externa]] vs 754 en BD difiere en 1 (grep vs registro efectivo).

## 5. Latencias, tamaños y paginación

Medición local (nginx+fpm, opcache, PostgreSQL en la misma máquina, otros agentes trabajando en paralelo), 15 repeticiones secuenciales con `bench.py` (p50/p95 ms) sobre el curso de laboratorio (35 matriculados):

| Función | Usuario | p50 ms | p95 ms | Bytes |
|---|---|---|---|---|
| `core_webservice_get_site_info` (servicio propio) | alumno | 44 | 51 | 3 485 |
| `core_course_get_courses` (`options[ids]`) | admin | 35 | 41 | 716 |
| `core_course_get_contents` | admin | 48 | 53 | 2 383 |
| `core_enrol_get_enrolled_users` (35 usuarios) | admin | 232 | 251 | 19 654 |
| `core_enrol_get_users_courses` | alumno | 50 | 55 | 697 |
| `mod_quiz_get_quizzes_by_courses` | alumno | 54 | 62 | 918 |
| `gradereport_user_get_grade_items` | admin | 77 | 118 | 1 250 |
| `core_calendar_get_calendar_monthly_view` | alumno | 84 | 96 | 16 210 (HTML incluido) |
| `mod_forum_get_forum_discussions` | alumno | 69 | 72 | 1 472 |
| `tool_mobile_get_public_config` | alumno | 40 | 46 | 881 |
| `core_message_send_instant_messages` (escritura) | alumno | 61 | 73 | 135 |
| `mod_forum_add_discussion` (escritura) | alumno | 60 | 66 | 33 |
| `login/token.php` | - | ~64 | - | 64 |
| `core_user_create_users` (1 usuario) | admin | 67 | - | 44 |

**Línea base**: una llamada trivial cuesta ~30-45 ms (bootstrap de Moodle por petición: `config.php`, sesión simulada, caches). Es el coste fijo de "PHP sin estado".

### 5.1 Paginación: existe, pero es inconsistente por función

| Función | Paginación observada |
|---|---|
| `core_enrol_get_enrolled_users` | `options[0][name]=limitfrom|limitnumber` (pares nombre/valor). Curso 2 (1 500 matriculados): sin límite **12,5 s y 827 KB**; con `limitnumber=20`: 0,26 s y 11,5 KB; `limitfrom=20,limitnumber=3` devolvió ids 24,25,26. Un `limitnumber=100000` no se recorta (8,4 s). Coste ~6-8 ms por usuario |
| `core_user_get_users` (criteria) | **sin paginación**: 1 111 usuarios en 8,7 s y 550 KB |
| `core_course_search_courses` | `page`, `perpage`, devuelve `total` |
| `mod_forum_get_forum_discussions` | `page`, `perpage` (probado perpage=1 -> 1 discusión) |
| `core_course_get_courses` | sin paginación (63 KB con todos los cursos del sitio) |
| `mod_quiz_get_attempt_data` | paginación **por página del quiz**, con `nextpage` (-1 = última) |

No hay convención común (ni cursor, ni `Link`, ni `total` genérico).

## 6. Flujo de intento de quiz por API (como una app)

Servicio propio, usuario alumno. Cada paso medido con `quiz_flow.py` (tiempos de dos intentos completos, quiz de 3 preguntas V/F, 1 por página):

| Paso | Función | ms | Resp. B |
|---|---|---|---|
| 1 | `mod_quiz_get_quizzes_by_courses` | 54-59 | 894 |
| 2 | `mod_quiz_get_attempt_access_information` | 52 | 64 |
| 3 | `mod_quiz_start_attempt` | 70-90 | 330 |
| 4 | `mod_quiz_get_attempt_data` (por página) | 57-64 | 6 326 |
| 5 | `mod_quiz_save_attempt` (autoguardado) | 49-53 | 29 |
| 6 | `mod_quiz_process_attempt` (`finishattempt=1`) | 74-117 | 34 |
| 7 | `mod_quiz_get_attempt_review` | 56 | 21 491 |

Hallazgos:

1. **La pregunta llega como HTML renderizado** (`questions[].html`, ~6 KB por pregunta, incluye un `<script>` con la config de RequireJS y el `sesskey`), más `status`, `sequencecheck`, `flagged`... No hay JSON estructurado del enunciado/opciones. La app debe **parsear el HTML** y reenviar los nombres de campo (`q2302:1_answer`, `q2302:1_:sequencecheck`).
2. **Contrato de envío**: `data[i][name]/data[i][value]` con los nombres de campo del formulario. Ejemplo:

```
mod_quiz_save_attempt attemptid=2302
 data[0][name]=q2302:1_answer        data[0][value]=1
 data[1][name]=q2302:1_:sequencecheck data[1][value]=1
-> {"status":true,"warnings":[]}
```

3. **Trampa**: si se omite `:sequencecheck` la llamada responde `{"status":true}` **pero la respuesta no se guarda** (comprobado en BD: un solo paso inicial en `question_attempt_steps`). El éxito aparente no es fiable.
4. Tras `process_attempt` la BD mostró pasos `todo -> complete -> gradedright` por cada `question_attempt`, `quiz_attempts.state=finished`, `sumgrades=3`, `quiz_grades.grade=10` y `grade_grades` actualizado (ver [[moodle-evaluacion-modelo-postgresql]]).
5. Reintentos: `process_attempt` sobre un intento cerrado -> `attemptalreadyclosed`; `start_attempt` con uno abierto -> `attemptstillinprogress`; leer intento ajeno -> `notyourattempt`; id inexistente -> `invalidrecord`.
6. `mod_quiz_get_attempt_review` falló con `noreview` hasta que las opciones de revisión del quiz lo permitieron (la creación programática con `add_moduleinfo` ignoró mis máscaras `reviewattempt` y aplicó el valor por defecto "después de cerrar"); la visibilidad de la calificación en `gradereport_user_get_grade_items` para el alumno también depende de ello (`gradeishidden:true` en el ítem del quiz mientras la revisión no está permitida).
7. `start_attempt` falló con `cannotstartgradesmismatch` mientras `quiz.sumgrades=0` (había añadido las preguntas pero no recalculado): ver [[moodle-motor-preguntas]].

## 7. AJAX interno (`lib/ajax/service.php`) con sesión

Login por formulario con curl (cookie `MoodleSession`, token de login `logintoken`), `sesskey` extraído de `M.cfg` de `/my/`. Cuerpo: `[{"index":0,"methodname":"...","args":{...}}]`; respuesta: array de `{"error":false,"data":...}`; **~20-30 ms** por petición (más rápida que `server.php` por no autenticar token).

| Prueba | Resultado observado |
|---|---|
| Lote de 3 (`core_user_get_user_preferences`, `core_get_string`, `core_get_strings`) | 3 respuestas en 1 petición, 215 B, 27 ms |
| Lote con error en la 2.ª | **la 3.ª no se ejecuta** (sólo 2 respuestas) -> corte en el primer error (con cookie de sesión) *[código]* |
| Función no marcada `ajax=>true` (`core_webservice_get_site_info`, `enrol_manual_enrol_users`) | `servicenotavailable` |
| Función con `loginrequired` (por defecto) y `sesskey` malo | `invalidsesskey`; sin `sesskey`: `missingparam`; bueno: pasa a validar parámetros |
| `core_get_string` y `core_user_set_user_preferences` (declaradas `loginrequired=>false`) | **no exigen sesskey ni login**; la segunda respondió con *warning* `nopermission` en vez de excepción |
| `service-nologin.php` + `tool_mobile_get_public_config` | OK, 906 B |
| `service-nologin.php` + función con login | `servicerequireslogin`/`servicenotavailable` |
| Args de tipo incorrecto | `invalidparameter` con backtrace (en debug) |

Respuestas de error AJAX incluyen `exception.message`, `errorcode`, `backtrace`, `moreinfourl` (`https://docs.moodle.org/500/en/error/...`), `debuginfo`.

## 8. POST masivo y límites de `max_input_vars`

- `bulk.py create 30`: **30 usuarios en 1 petición = 0,41 s** (~14 ms/usuario) y **30 matrículas en 1 petición = 0,49 s**. Las matrículas son **transaccionales**: un lote con un `userid` inexistente falló entero y el usuario válido del mismo lote **no** quedó matriculado (verificado en BD).
- php-fpm tiene `max_input_vars = 6000` (pool `moodle.conf`; el php.ini trae 1000). Probando `core_user_get_users_by_field` con 7 000 valores `values[i]` y un id válido en la posición 10, 5 000, 5 990 y 6 500: **las tres primeras lo encuentran; la 6 500 desaparece sin ningún error** (el resto de variables se descarta en silencio). Para lotes grandes hay que trocear (aprox. variables = elementos × campos) o subir el límite.
- `core_user_create_users` duplicado en lote: la excepción aborta el lote completo (transacción).

## 9. Otras funciones probadas (resumen)

| Función | Resultado |
|---|---|
| `core_course_get_courses_by_field(shortname)` | 1 412 B, `warnings:[]` |
| `core_course_get_contents` | secciones y `modules[]` con `url`, `modicon`, `contextid`, `uservisible`, `customdata` (string JSON dentro de JSON) |
| `core_enrol_get_enrolled_users` como alumno | filtra campos (sin `username`) pero muestra email del profesor |
| `core_course_get_courses` como alumno | `nopermissions` (necesita `moodle/course:view` sin matrícula); alumnos usan `core_enrol_get_users_courses` |
| `enrol_manual_enrol_users` repetido | idempotente (`null` en ambos casos) |
| `core_message_send_instant_messages` | devuelve `msgid`, `conversationid`; destino inexistente -> **no es excepción**: `{"msgid":-1,"errormessage":"You cannot send a message to a user ID (999999)..."}` |
| `mod_forum_add_discussion` | OK `{"discussionid":3}`; opción `discussionpinned=1` de un alumno **se ignora en silencio** (`pinned:false`); en foro de anuncios -> `cannotcreatediscussion`; parámetro desconocido (`messageformat`) -> `Unexpected keys (messageformat) detected` |
| `core_calendar_get_calendar_events` | `{"events":[],"warnings":[]}`; la `monthly_view` devuelve **HTML renderizado** (16 KB) |
| `gradereport_user_get_grade_items` | ítems `mod`/`course` con `graderaw`, `gradeformatted`, `percentageformatted`, `rangeformatted` (con entidades HTML `0&ndash;10`) |
| `core_grades_get_grade_tree` | devuelve **un string JSON dentro de JSON** (`"{\"id\":\"2\",...}"`) |
| `core_grades_get_grades` | **no existe** como función en 5.0 (sí `core_grades_get_gradeitems`, `get_gradable_users`, `update_grades`, `create_gradecategories`...) |
| `core_user_update_preferences` | no existe; son `core_user_set_user_preferences` / `update_user_preferences` / `get_user_preferences` |

## 10. Hallazgos que cambian el diseño

1. El WS clásico **filtra información** con debug alto (SQL, rutas, stacktrace) y devuelve **siempre 200**: cualquier cliente moderno debe reinterpretar el cuerpo para detectar el error.
2. `mod_quiz_*` expone el HTML renderizado de la pregunta: acopla cliente y servidor al DOM de Moodle y dificulta apps nativas.
3. Los errores por permisos/servicio comparten un único `accessexception`: difícil de diagnosticar; `invalidtoken` se devuelve igual para token inexistente y (tras borrado) para token caducado ya consumido.
4. Algunas funciones indican fallo con **200 + campo `errormessage`/`warnings`** en lugar de excepción (mensajería, preferencias), otras con excepción: el cliente necesita dos canales de error.
5. `max_input_vars` convierte los lotes grandes en pérdida silenciosa de datos.

## Lecciones para la nueva plataforma

- Usar **códigos HTTP reales** (401 token inválido, 403 sin permiso, 404, 409, 422 validación) y `application/problem+json`; mantener un `code` estable por error y **distinguir en el log** (no al cliente) las causas de denegación.
- **Nunca devolver `debuginfo`/SQL/stacktrace** fuera de entornos de desarrollo; en Spring, un `@ControllerAdvice` con un `traceId` correlacionable.
- Exponer estructuras tipadas para preguntas (enunciado, opciones, tipo) y dejar el HTML sólo como campo opcional; el cliente Next.js no debe depender de nombres de input (`q{uniqueid}:{slot}_answer`, `sequencecheck`). Mantener la idea de **`sequencecheck`** (control optimista de concurrencia por pregunta) pero con versión explícita y **error si falta** (no "éxito silencioso").
- Paginación **uniforme** (cursor o `page/size` + `total`) en todos los listados; límite máximo servidor (`size<=100`). El coste observado de ~7 ms por usuario matriculado en un listado y 12 s para 1 500 usuarios indica que hay que paginar y evitar N+1 (`enrolledcourses`, roles por usuario).
- Los lotes deben ser **transaccionales y con límite explícito** (p. ej. 500 elementos) y reportar el recorte; nada de truncado silencioso.
- Tokens: revocables, con `valid_until` y **no borrados al fallar** (mejor marcados como expirados); ligar a un cliente/scope y evitar "mismo token reutilizado" por login. Separar claramente "acceso a la API" del permiso de negocio (Moodle mezcla `webservice/rest:use` + capabilities de cada función + estado del servicio).
- Medir un presupuesto: la línea base de ~35 ms por petición de Moodle es mejorable en Spring (pool de conexiones, caché de permisos); objetivo p95 < 100 ms en lecturas simples.

## Rutas clave en el código

- `webservice/rest/server.php`, `webservice/rest/locallib.php` (formato XML/JSON y excepciones), `webservice/lib.php` (`webservice_base_server::authenticate_by_token` líneas ~1090-1135: suspendido, nologin, `webservice/<protocolo>:use`).
- `lib/external/classes/external_api.php` (`call_external_function`, `validate_parameters`, comprobación `loginrequired` + `require_sesskey` en líneas ~215-225), `lib/external/classes/util.php` (`generate_token`, `generate_token_for_current_user`).
- `lib/ajax/service.php`, `lib/ajax/service-nologin.php`, `lib/sessionlib.php` (`confirm_sesskey`).
- `login/token.php`, `admin/tool/mobile/settings.php` + `lib/adminlib.php` (`admin_setting_enablemobileservice`), `admin/tool/mobile/classes/api.php`.
- `mod/quiz/externallib.php` (o `mod/quiz/classes/external/*`), `question/engine/` (`question_attempt_step`), `lib/db/services.php` (declaración y `loginrequired`).
- `user/externallib.php`, `mod/forum/externallib.php`, `message/externallib.php`, `grade/report/user/externallib.php`.
