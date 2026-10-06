---
tipo: conocimiento
estado: vigente
fecha: 2026-10-06
tags: [moodle, moodle5, seguridad, privacidad, gdpr, i18n, accesibilidad]
---

# Moodle 5.0 - Seguridad, privacidad, accesibilidad e i18n

Parte de [[moodle-00-mapa]]. Relacionado: [[moodle-autenticacion-sesiones]], [[moodle-contextos-roles-capabilities]], [[moodle-file-api-repositorios-contentbank-h5p]], [[moodle-admin-tools-catalogo]], [[moodle-modelo-datos-catalogo]] (RBAC, tablas `tool_dataprivacy_*`), [[moodle-operacion-despliegue]] (cookies, proxy, sesiones), [[moodle-usuarios-perfil]], [[moodle-webservices-api-externa]].

> [!info] Alcance
> Version 5.0.11 (`MOODLE_500_STABLE`). Todo lo citado se verifico leyendo el codigo; rutas relativas a la raiz del repo (no hay `public/`).

## 1. Modelo de amenazas: capas de defensa

| Capa | Mecanismo Moodle | Donde |
|---|---|---|
| Entrada | `required_param()` / `optional_param()` **obligan a declarar tipo** `PARAM_*`; `clean_param($v, $type)` | `lib/moodlelib.php`, `lib/classes/param.php` |
| Salida HTML | `format_text()`, `format_string()`, `s()`, `p()`, `clean_text()`, `purify_html()`, plantillas Mustache con escape por defecto | `lib/weblib.php`, `lib/classes/formatting.php` |
| CSRF | `sesskey()` / `require_sesskey()` / `confirm_sesskey()`; `logintoken` para el formulario de login | `lib/sessionlib.php`, `lib/classes/session/manager.php` |
| SQLi | API `$DB` con placeholders `?` / `:nombre`; `get_in_or_equal()`; `$DB->sql_like()` con escape | `lib/dml/moodle_database.php` |
| AuthN | plugins `auth/*` (10), lockout, politica de password, MFA | `lib/moodlelib.php`, `auth/`, `admin/tool/mfa` |
| AuthZ | `require_login()`, `require_capability()`, `has_capability()`, `require_course_login()`, contextos | `lib/moodlelib.php` L2262, `lib/accesslib.php` L432 |
| Ficheros | `pluginfile.php` -> `file_pluginfile()` -> callback `<component>_pluginfile()` que valida permisos por contexto | `pluginfile.php`, `lib/filelib.php` |
| Datos en reposo | cifrado simetrico con sodium (`\core\encryption`), hashes de password | `lib/classes/encryption.php`, `lib/moodlelib.php` |
| Transporte/cabeceras | cookies `Secure`/`HttpOnly`, `X-Frame-Options`, `X-Content-Type-Options: nosniff` | `lib/sessionlib.php`, `lib/weblib.php` L1604, `lib/setup.php` L947 |
| Auditoria | sistema de eventos + `logstore_standard_log`, `config_log` | ver [[moodle-operacion-despliegue]] |
| Deteccion | `report/security` + `lib/classes/check/security/*` | `report/security/`, `lib/classes/check/` |

## 2. Sanitizado de entrada: `PARAM_*`

`\core\param` es desde 5.0 un **enum** PHP (`lib/classes/param.php`) con los antiguos `PARAM_*` como alias globales definidos en `lib/moodlelib.php` (L85+: `define('PARAM_ALPHA', \core\param::ALPHA->value)`). Tipos principales:

| Tipo | Uso / efecto |
|---|---|
| `PARAM_INT`, `PARAM_FLOAT`, `PARAM_BOOL`, `PARAM_LOCALISEDFLOAT` | numericos |
| `PARAM_ALPHA`, `PARAM_ALPHANUM`, `PARAM_ALPHAEXT`, `PARAM_ALPHANUMEXT` | identificadores |
| `PARAM_TEXT` | texto con etiquetas multilang permitidas, sin otras etiquetas |
| `PARAM_NOTAGS` | quita todas las etiquetas |
| `PARAM_CLEANHTML` | HTML depurado por HTMLPurifier (`clean_text`) |
| `PARAM_RAW`, `PARAM_RAW_TRIMMED` | sin limpieza (solo para valores que luego se escapan o validan) |
| `PARAM_FILE`, `PARAM_PATH`, `PARAM_SAFEDIR`, `PARAM_SAFEPATH` | rutas seguras (sin `..`) |
| `PARAM_URL`, `PARAM_LOCALURL`, `PARAM_HOST`, `PARAM_PATH` | URLs; `LOCALURL` evita open-redirect |
| `PARAM_EMAIL`, `PARAM_LANG`, `PARAM_AUTH`, `PARAM_CAPABILITY`, `PARAM_PERMISSION`, `PARAM_PEM`, `PARAM_BASE64`, `PARAM_SEQUENCE`, `PARAM_TAG`, `PARAM_THEME`, `PARAM_USERNAME`, `PARAM_TIMEZONE`, `PARAM_COMPONENT`, `PARAM_PLUGIN`, `PARAM_TAGLIST` | dominios especificos |

Los tipos obsoletos (alias de `ALPHANUMEXT`, `TEXT`) se marcan con atributo `#[deprecated]` en `lib/classes/param.php`. Regla de oro: **no existe una forma de leer `$_GET/$_POST` sin pasar por un tipo**; `$_REQUEST` directo se rechaza en revision de codigo y por `phpcs`.

### Servicios web
La capa externa (`lib/classes/external/`, `lib/externallib.php`) usa `external_value(PARAM_*, ...)`, `external_single_structure`, `external_multiple_structure` para **validar entrada y filtrar salida** (`validate_parameters()`, `clean_returnvalue()`). Ver [[moodle-webservices-api-externa]].

## 3. XSS: formato de salida y HTML confiable

- `format_text($text, $format, $options)` (`lib/weblib.php` L499; delega en `\core\formatting::format_text`): convierte segun `FORMAT_MOODLE/HTML/PLAIN/MARKDOWN`, aplica **filtros** (`filter/*`: mathjax, multilang, glossary, mediaplugin, urltolink, emoticon, h5p...) y **limpia con HTMLPurifier** (`clean_text()` -> `purify_html()`, `lib/htmlpurifier/`), salvo `noclean`. Los resultados de limpieza se cachean (MUC `htmlpurifier`).
- Contexto requerido (`$options['context']`): decide filtros y confianza.
- **Trusted text**: `enabletrusttext` (admin). Campos con `*trust` (`forum_posts.messagetrust`, `messages.fullmessagetrust`) marcan HTML que **no** se purifica porque lo escribio alguien con capacidad `moodle/site:trustcontent` (`RISK_XSS` en `lib/accesslib.php`). Funciones: `trusttext_strip()`, `trusttext_pre_edit()` (`lib/weblib.php` L902+).
- Las capacidades llevan `riskbitmask`: `RISK_MANAGETRUST (1)`, `RISK_CONFIG (2)`, `RISK_XSS (4)`, `RISK_PERSONAL (8)`, `RISK_SPAM (16)`, `RISK_DATALOSS (32)` (`lib/accesslib.php` L139-149); el informe de roles muestra los riesgos y `check/access/riskxss.php` los vigila.
- `s($s)`/`p()`/`format_string()` escapan para atributos y titulos; Mustache escapa `{{var}}` y exige `{{{var}}}` para HTML crudo (5.0.4 anade `clean_string()` para evitar doble escape).
- **No hay CSP generalizada**: Moodle no emite `Content-Security-Policy` por defecto (grep en `lib/` solo muestra `X-Frame-Options: sameorigin` salvo `allowframembedding`, y `X-Content-Type-Options: nosniff`). Los hooks `core\hook\output\after_http_headers` permiten a plugins anadir cabeceras. Para H5P se usa `h5pcrossorigin` y contenido en iframe sandbox.

> [!warning] Limite
> El contenido enriquecido es la mayor superficie de XSS en un LMS (mensajes de foro, descripciones). Moodle depende de purificado en **lectura/salida**, no de almacenar HTML saneado.

## 4. CSRF: sesskey

```php
// lib/sessionlib.php
function sesskey() { /* random_string(10) guardado en $_SESSION['USER']->sesskey */ }
function confirm_sesskey($sesskey = null) { /* required_param('sesskey', PARAM_RAW) === sesskey() */ }
function require_sesskey() { if (!confirm_sesskey()) throw new \moodle_exception('invalidsesskey'); }
```

- Una clave de **10 caracteres por sesion**; todo formulario/enlace que cambia estado lleva `sesskey` y el script llama `require_sesskey()` (los `moodleform` lo hacen automaticamente: `_qf__` + `sesskey`). Los servicios web con token NO la usan (autenticados por token).
- Login: `\core\session\manager::get_login_token()` / `validate_login_token()` (`lib/classes/session/manager.php` L49 `$logintokenkey`), usado por `login/index.php` L156-206; desactivable con `$CFG->disablelogintoken` (no recomendado).
- Cookies: `HttpOnly` por defecto (`cookiehttponly=1`), `Secure` si `cookiesecure` y HTTPS o `sslproxy`, `SameSite=Lax` fijo (y `None` solo para la app movil oficial, `session/manager.php` L390-394); dominio via `$CFG->sessioncookiedomain`.
- `allowframembedding` = 0 -> `X-Frame-Options: sameorigin` (anti-clickjacking).

## 5. Inyeccion SQL

- Todas las consultas se escriben con placeholders: `$DB->get_records_sql("SELECT ... WHERE userid = :uid", ['uid' => $id])`, `{tabla}` para prefijo. `get_in_or_equal($items, SQL_PARAMS_NAMED)` genera `IN (:p1,:p2..)` (`lib/dml/moodle_database.php` L778). Los params nombrados/posicionales se convierten a los del driver; los motores usan prepared statements nativos (`pg_query_params`, `mysqli`).
- `$DB->sql_like($campo, $param, $casesensitive, $accentsensitive, $notlike, $escapechar)`; `sql_equal`, `sql_concat`, `sql_cast_char2int`: abstraccion de dialecto segura.
- `$DB->insert_record('tabla', $obj)` / `update_record` validan campos contra el esquema (`database_column_info`) y rechazan `id` invalido; los valores se parametrizan.
- Ejemplo de endurecimiento en 5.0.x: `auth_db` ya usa sentencias parametrizadas (`ext_addslashes()` deprecado, MDL-88138 en `UPGRADING.md`).
- No hay ORM: consultas SQL explicitas con `get_records_sql`; riesgo residual en nombres de columna/orden dinamicos (usar `$DB->get_manager()->field_exists` o listas blancas).

## 6. Autenticacion

| Pieza | Detalle |
|---|---|
| Plugins `auth/*` | `manual`, `email`, `ldap`, `oauth2`, `shibboleth`, `lti`, `webservice`, `nologin`, `none`, `db`. Cada uno define `user_login()`, `loginpage_hook`, sincronizacion de usuarios |
| OAuth2/OIDC | `lib/classes/oauth2/`, tablas `oauth2_*`, `auth/oauth2` (Google, Microsoft, Facebook, GitHub, LinkedIn, Nextcloud, custom) |
| Hash de password | `hash_internal_user_password()` (`lib/moodlelib.php` L4355): **SHA-512 crypt (`$6$`) con 10 000 rondas** y sal de 16 caracteres; `password_hash` bcrypt legado soportado y migrado (`password_is_legacy_hash`); soporte de **peppers** (`$CFG->passwordpeppers`, `get_password_peppers()`, `calculate_entropy`) y `passwordsaltmain` (legado MD5) |
| Politica | `passwordpolicy`, `minpasswordlength` (8), `minpassworddigits`, `minpasswordlower/upper/nonalphanum`, `maxconsecutiveidentchars`, `passwordreuselimit`, `passwordpolicycheckonlogin`, `passwordchangelogout` (`admin/settings/security.php` L96-110) + historial en `user_password_history` |
| **Lockout** (rate limiting de login) | `lockoutthreshold` (intentos), `lockoutwindow` (30 min), `lockoutduration` (30 min) -> `AUTH_LOGIN_LOCKOUT` (`lib/moodlelib.php` L3949); estado en `user_preferences` (`login_failed_count`, `login_lockout`, `login_lockout_ignored`; `login_is_lockedout()` y `login_attempt_failed()` en `lib/authlib.php` L903-967). Notificacion de fallos (`send_failed_login_notifications_task`) y `displayloginfailures` |
| Otros anti-abuso | `protectusernames`, `recaptcha` en login/signup (`$CFG->recaptchapublickey`, `webservice/recaptcha.php`), `tool_spamcleaner`, `RISK_SPAM` |
| **Rate limiting generico** | **No existe en el core** para peticiones HTTP; solo lockout de login y, nuevo en 4.5/5.0, `ai_ratelimit` (cache MUC `ai_ratelimit`; `ai_policy`) para llamadas de IA por usuario/sitio |
| Sesiones | `sessiontimeout` (8 h por defecto) con aviso `sessiontimeoutwarning` (20 min), `tracksessionip`, regeneracion de id al login, `report/usersessions`, `kill_all_sessions.php` |
| "Login as" | `realuserid` en log (`logstore_standard_log.realuserid`), `moodle/user:loginas` |

### 6.1 MFA (`admin/tool/mfa`)
- Subsistema de **autenticacion multifactor** con 13 factores en `admin/tool/mfa/factor/`: `totp` (TOTP/app), `webauthn` (passkeys / FIDO2), `email`, `sms` (usa `sms/` de 5.0), `token`, `iprange`, `cohort`, `role`, `capability`, `admin`, `auth`, `grace` (periodo de gracia), `nosetup`.
- Cada factor tiene **peso**; la autenticacion se cumple cuando la suma de pesos de factores superados >= 100 (`\tool_mfa\manager`, `lib` de factor). Tablas: `tool_mfa`, `tool_mfa_secrets`, `tool_mfa_auth`. Se inyecta con **hooks** (`tool_mfa\hook_callbacks`) en `after_require_login`/`before_standard_head`.

### 6.2 Politicas y consentimiento (`tool_policy`)
Politicas versionadas (`tool_policy`, `tool_policy_versions`, `tool_policy_acceptances`), aceptacion en registro y reaceptacion obligatoria, aceptaciones por tutor/menor; servicios `external/get_user_acceptances`, `set_acceptances_status`.

## 7. Autorizacion: acceso por contexto

- `require_login($courseorid, $autologinguest, $cm)` (`lib/moodlelib.php` L2262) fuerza sesion, comprueba matricula/visibilidad/disponibilidad del curso y del cm, redirige a login/aceptacion de politicas/cambio de contrasena; `require_course_login()` para accesos de invitado.
- `require_capability('mod/quiz:attempt', $context)` / `has_capability()` (`lib/accesslib.php` L432). Algoritmo: capacidades del rol en cada contexto de la ruta `context.path` de abajo a arriba; `CAP_INHERIT(0) / CAP_ALLOW(1) / CAP_PREVENT(-1) / CAP_PROHIBIT(-1000)`; PROHIBIT no se puede sobrescribir; `doanything` para admin. Se cachea en `$USER->access` (accessdata).
- Capacidades definidas en `db/access.php` por componente (`captype` read/write, `contextlevel`, `archetypes` por rol por defecto, `riskbitmask`, `clonepermissionsfrom`) -> tabla `capabilities`.
- **Disponibilidad** (`availability/condition/*`: `date`, `grade`, `group`, `grouping`, `profile`, `completion`): JSON en `course_modules.availability` y `course_sections.availability`; no es seguridad por si misma pero se evalua en `cm_info::uservisible`.
- Contexto bloqueado: `context.locked` (curso finalizado).
- Webservices: ademas de token, `external_services`, `external_functions`, funciones con `requirelogin`, `capabilities` y validacion de contexto (`self::validate_context($context)`).

## 8. Seguridad de ficheros

- Ningun fichero de usuario es accesible por URL directa: se guardan en `moodledata/filedir/aa/bb/<sha1>` **fuera del docroot**; metadata en `files` (`contextid, component, filearea, itemid, filepath, filename`, `contenthash`, `pathnamehash` UNIQUE). Descarga: `pluginfile.php/<contextid>/<component>/<filearea>/<itemid>/<path>` -> `file_pluginfile()` (`lib/filelib.php`) -> **callback `<component>_pluginfile()`** (p.ej. `mod_forum_pluginfile`) que llama a `require_login`/`has_capability` y retorna con `send_stored_file()`. `tokenpluginfile.php` para acceso por token (app movil), `draftfile.php` para borradores del usuario, `webservice/pluginfile.php`.
- Cabeceras: `Content-Disposition` forzado para tipos peligrosos (`forcedownload`), `X-Content-Type-Options: nosniff`, y `$CFG->xsendfile`.
- **Antivirus**: `lib/antivirus/` con plugin `clamav` (core) -> escaneo en subida, cuarentena en `infected_files` (`report/infectedfiles`), `\core\task\antivirus_cleanup_task`.
- Limites: `maxbytes` por curso/sitio/actividad, tipos permitidos (`lib/classes/filetypes.php`, `accepted_types`), `customfiletypes`. Papelera `file_trash_cleanup_task`.
- `check/environment/unsecuredataroot.php` y `publicpaths.php` verifican que `dataroot` no sea publico.

## 9. Cifrado y secretos

- `\core\encryption` (`lib/classes/encryption.php`): `encrypt()/decrypt()` con **sodium** (`METHOD_SODIUM`); la llave vive en `$CFG->secretdataroot` (o dataroot) generada con `admin/cli/generate_key.php`; usada para tokens/secretos guardados en BD (oauth2, secretos de web push, SMS, IA keys). Sin la llave el dato es irrecuperable.
- Tokens API: `external_tokens` (hash? se guarda en claro; validez `validuntil`, `iprestriction`).
- `$CFG->upgradekey`, `$CFG->nokeygeneration`.

## 10. Informe de seguridad y chequeos

`report/security` (informe "Security overview") agrega los `check` de `lib/classes/check/`:
- `security/`: `crawlers` (opentowebcrawlers), `emailchangeconfirmation`, `embed` (allowobjectembed), `openprofiles`, `passwordpolicy`, `webcron`.
- `access/`: `defaultuserrole`, `frontpagerole`, `guestrole`, `riskadmin`, `riskbackup`, `riskxss`.
- `environment/`: `configrw` (config.php no escribible), `displayerrors`, `preventexecpath`, `publicpaths`, `unsecuredataroot`, `upgradecheck`, `antivirus`.
- `http/cookiesecure`, `performance/*`.
CLI: `admin/cli/checks.php`. No existe un plugin llamado `tool_securityhub` en 5.0 (verificado: `admin/tool/` solo contiene `mfa`, `policy`, `dataprivacy`, `recyclebin`, `spamcleaner`, `monitor`, `httpsreplace`, ...). La politica de divulgacion esta en `security.txt` (raiz) apuntando a `moodle.org/security`.

## 11. Privacidad y GDPR (Privacy API)

### 11.1 Subsistema `core_privacy` (`privacy/classes/`)
Cada componente (plugin o subsistema) implementa en `classes/privacy/provider.php` una combinacion de interfaces:

| Interfaz | Metodos | Proposito |
|---|---|---|
| `\core_privacy\local\metadata\provider` | `get_metadata(collection $c): collection` | **declara** que tablas/ficheros/preferencias/subsistemas externos guarda con datos personales, y para que (`add_database_table`, `add_user_preference`, `add_external_location_link`, `add_subsystem_link`) |
| `\core_privacy\local\metadata\null_provider` | `get_reason()` | el componente no guarda datos personales |
| `\core_privacy\local\request\plugin\provider` (extiende `core_user_data_provider`) | `get_contexts_for_userid($userid): contextlist`, `export_user_data(approved_contextlist)`, `delete_data_for_all_users_in_context(\context)`, `delete_data_for_user(approved_contextlist)` | exportar/borrar por usuario |
| `\core_privacy\local\request\core_userlist_provider` / `userlist_provider` | `get_users_in_context(userlist)`, `delete_data_for_users(approved_userlist)` | operar sobre **todos los usuarios de un contexto** (eliminar actividad completa) |
| `shared_data_provider`, `user_preference_provider`, `context_aware_provider`, `subsystem\provider`, `subplugin_provider` | | datos compartidos entre plugins, preferencias, subplugins |

Salida: `\core_privacy\local\request\writer` / `content_writer` (`moodle_content_writer`) exportan JSON/HTML/ficheros a un ZIP (`export_files/`), con `transform` para fechas/booleanos/usuarios legibles.
Tests obligatorios (`privacy/tests/provider_testcase`) y comprobacion automatica de que **todo plugin tiene provider** (`\core_privacy\manager`, `component_provider`).

### 11.2 `tool_dataprivacy` (cumplimiento operativo)
- Tablas (10): `tool_dataprivacy_request` (solicitudes), `tool_dataprivacy_purpose` (finalidad + `retentionperiod` ISO 8601 + base legal `lawfulbases` + `sensitivedatareasons` + `protected`), `tool_dataprivacy_category`, `tool_dataprivacy_ctxinstance`, `tool_dataprivacy_ctxlevel`, `tool_dataprivacy_ctxexpired`, `tool_dataprivacy_purposerole`, `tool_dataprivacy_contextlist`, `tool_dataprivacy_ctxlst_ctx`, `tool_dataprivacy_rqst_ctxlst`.
- **Solicitudes** (`classes/api.php`): tipos `DATAREQUEST_TYPE_EXPORT (1)`, `DELETE (2)`, `OTHERS (3)`; estados `PENDING (0) -> PREPROCESSING (1) -> AWAITING_APPROVAL (2) -> APPROVED (3) -> PROCESSING (4) -> COMPLETE (5)`, `CANCELLED (6)`, `REJECTED (7)`, `DOWNLOAD_READY (8)`, `EXPIRED (9)`, `DELETED (10)`. Flujo: el usuario (o padre/tutor) crea la peticion -> el **DPO** (`tool/dataprivacy:managedatarequests`) aprueba/rechaza -> tareas ad-hoc `initiate_data_request_task` (calcula contextlists via providers) y `process_data_request_task` (exporta ZIP / borra) -> descarga con caducidad (`delete_expired_requests`).
- **Retencion**: `purpose.retentionperiod` por nivel de contexto (sistema, usuario, categoria, curso, modulo, bloque) con herencia y overrides por rol; `expired_contexts_manager` marca contextos expirados (`ctxexpired`) -> `delete_expired_contexts` aplica `delete_data_for_all_users_in_context` / `delete_data_for_users`. Un usuario puede quedar "expirado" tras X tiempo desde `lastaccess` (solo si no tiene roles protegidos).
- Otras tareas: `delete_existing_deleted_users` (limpia usuarios con `deleted=1`), `expired_retention_period` (notifica al DPO).
- Eventos y mensajes: `db/messages.php` (notificaciones a DPO/solicitante), `classes/event/*`.
- `tool_policy` registra aceptaciones; ambos se integran en el registro/primer login.

## 12. Accesibilidad (WCAG)

- Objetivo declarado WCAG 2.1 AA; Boost usa Bootstrap 5.3 (roles ARIA, `visually-hidden`, `skip-link` en `lib/templates/skip_links.mustache`), foco gestionado en modales/drawers y `core/toast` con `visuallyHidden` para lectores de pantalla (5.0.7, MDL-87993).
- `blocks/accessreview` + `admin/tool/brickfield` (analisis automatico de accesibilidad de contenidos: `classes/accessibility.php`, `analysis.php`, tablas `tool_brickfield_*` (10)); editor TinyMCE con plugin `accessibilitychecker` (`lib/editor/tiny/plugins/accessibilitychecker`).
- Teclado: `theme/boost/amd/src/`, `core/local/aria/*`, tab-trap en drawers; contraste en presets SCSS; `moodle/theme:...`; Behat con `@accessibility` y axe-core en CI.
- Cada string de idioma tiene variantes (`*_help`, `*_desc`); iconos con `alt`/`aria-label` (`core\output\pix_icon`).

## 13. i18n, l10n, zonas horarias y calendario

| Tema | Mecanismo |
|---|---|
| Cadenas | `get_string('clave', 'componente', $a, $lazyload)` (`lib/moodlelib.php` L6974) -> `string_manager_standard` (`lib/classes/string_manager_standard.php`). Ficheros `lang/en/<componente>.php` (`$string['clave'] = 'texto {$a->nombre}'`) y `<plugin>/lang/en/<frankenstyle>.php`. Core `lang/en/` = 81 ficheros; `lang/en/moodle.php` ~2 490 lineas. Placeholders `{$a}` / `{$a->prop}`. **No usa ICU MessageFormat**: la pluralizacion se resuelve con cadenas distintas (`one`, `many`) o `get_string` + logica en PHP |
| Paquetes de idioma | se descargan (`tool_langimport`, `admin/tool/langimport`) a `moodledata/lang/<xx>`; cadenas locales sobre-escribibles (`tool_customlang`, tablas `tool_customlang*`); `langconfig.php` por idioma con `thousandssep`, `decsep`, `strftimedate*`, `locale`, `parentlanguage`, `iso6391`, `iso6392`, `listsep`. Fichero `lang/en/langconfig.php` |
| Multi-idioma en contenido | filtro `filter/multilang` (`<span lang="es" class="multilang">`) y sitio/cursos con `course.lang` forzado |
| Fechas | `userdate($ts, $format, $timezone)`, `make_timestamp()`, `usergetdate()`; `core_date` (`lib/classes/date.php`) usa `DateTimeZone` PHP; zona del usuario `user.timezone` (`'99'` = servidor `$CFG->timezone`), zona forzada `forcetimezone`; datos IANA actualizados (tabla de reglas en `lib/timezone.txt` previamente; ahora PHP) |
| Calendario | `calendar/type/gregorian` (unico en core; punto de extension `\core_calendar\type_base`, `course.calendartype`/`user.calendartype`); tablas `event`, `event_subscriptions` (iCal), `calendar_*` caches; `core_calendar` aplica `timesort` y recordatorios; vencimientos de actividad -> eventos (`refresh_mod_calendar_events_task`) |
| Direccion RTL | `theme_boost` + `\core\rtlcss` compila SCSS con RTLCSS (`lib/classes/rtlcss.php`) |
| Formato de numeros | `format_float()`, `unformat_float()` con `decsep` localizada, `PARAM_LOCALISEDFLOAT` |

## Lecciones para la nueva plataforma

- **Validacion tipada en la frontera**: equivalente de `PARAM_*` -> DTOs con Jakarta Bean Validation (`@Pattern`, `@Size`, `@Email`) + tipos de dominio (`CourseId`, `Username`); prohibir `String` crudos en controladores; HTML enriquecido solo con tipo `SafeHtml` producido por sanitizador (OWASP Java HTML Sanitizer, **al guardar y al servir**) en vez de depender de purificado en lectura como HTMLPurifier.
- **CSRF**: con Next.js + API Spring, usar cookies `HttpOnly; Secure; SameSite=Lax/Strict` para refresh y CSRF token double-submit (`CookieCsrfTokenRepository` de Spring Security) o bearer JWT en cabecera (sin cookies de auth); Moodle muestra que `sesskey` por sesion es suficiente pero hay que exigirlo siempre en operaciones mutantes.
- **SQLi/ORM**: JPA/Hibernate + parametros nombrados; prohibir concatenar `ORDER BY` con input (lista blanca). Revisar `JdbcTemplate` con `NamedParameterJdbcTemplate`.
- **Autorizacion**: portar el modelo **capability + contexto jerarquico + override** (`role_capabilities` con PROHIBIT) a Spring Security con `@PreAuthorize("@perm.has('quiz:attempt', #ctxId)")` y un `PermissionEvaluator` que resuelve `ltree` y cachea por usuario; incluir `riskbitmask` para marcar permisos peligrosos y un informe de "permisos de riesgo".
- **Contrasenas y MFA**: usar Argon2id/bcrypt (Spring `DelegatingPasswordEncoder`) en lugar de SHA-512 crypt; pepper opcional; politica configurable; **lockout + rate limiting generico** (Bucket4j/Redis) que Moodle no tiene; MFA por factores ponderados (TOTP, WebAuthn, email/SMS) con periodo de gracia y reglas por rol/cohorte, copiando el diseno `tool_mfa`. Mantener SSO OIDC/SAML (equivalente a `auth/oauth2`, `shibboleth`, `lti`).
- **Ficheros**: almacenar en S3 con clave por hash de contenido (deduplicacion) y metadatos en tabla `file(context, component, area, item, name)`; servir **siempre** via endpoint autorizado o URLs prefirmadas de vida corta (como `pluginfile.php` + `tokenpluginfile.php`); antivirus (ClamAV en cola) y `Content-Disposition`/`nosniff`.
- **Privacidad desde el diseno**: copiar el patron de **Privacy API** -- cada modulo declara metadatos y expone `exportUserData(userId)` / `deleteUserData(userId)` / `usersInContext(ctx)` mediante una interfaz Java `PrivacyProvider` registrada con Spring (`List<PrivacyProvider>`); un modulo `data-privacy` con solicitudes (export/delete), maquina de estados, aprobacion de DPO, retencion por finalidad + contexto y borrado programado; borrado logico de usuario + anonimizacion de logs (equivalente `user.deleted`).
- **Cabeceras y CSP**: Moodle no define CSP; la nueva plataforma debe aplicar CSP estricta (Next.js middleware con nonce), `Strict-Transport-Security`, `Referrer-Policy`, `Permissions-Policy`, `X-Content-Type-Options`, y `frame-ancestors` (equivalente a `allowframembedding`); incluir un endpoint de *health checks de seguridad* (como `report/security`) en Actuator.
- **i18n**: ICU MessageFormat desde el inicio (`next-intl`/`react-intl` en front, `MessageSource` + ICU4J en backend) para plurales y generos que Moodle resuelve con cadenas duplicadas; fechas siempre `timestamptz` en UTC y `Intl.DateTimeFormat` con la zona del usuario; ficheros de idioma versionados y editables por admin (como `tool_customlang`); soporte RTL con `dir` y CSS logical properties.
- **Accesibilidad**: WCAG 2.2 AA como criterio de aceptacion (axe-core en Playwright/CI, lint `jsx-a11y`), skip links, gestion de foco en drawers/modales, `aria-live` para toasts; analisis de accesibilidad de contenido de docentes (analogo a Brickfield).

## Rutas clave en el codigo

- `lib/sessionlib.php` (`sesskey`, `confirm_sesskey`, `require_sesskey`, `is_moodle_cookie_secure`), `lib/classes/session/manager.php`
- `lib/classes/param.php`, `lib/moodlelib.php` (`clean_param`, `required_param`, `hash_internal_user_password`, `authenticate_user_login`, `require_login` L2262)
- `lib/weblib.php` (`format_text` L499, `clean_text` L981, `purify_html` L1061, `trusttext_*`, `X-Frame-Options` L1604), `lib/classes/formatting.php`, `lib/htmlpurifier/`
- `lib/accesslib.php` (`has_capability` L432, `CAP_*`, `CONTEXT_*`, `RISK_*`), `*/db/access.php`
- `lib/dml/moodle_database.php` (`get_in_or_equal`, `sql_like`)
- `pluginfile.php`, `draftfile.php`, `tokenpluginfile.php`, `lib/filelib.php`, `lib/antivirus/clamav`
- `lib/classes/encryption.php`, `admin/cli/generate_key.php`
- `admin/settings/security.php` (lockout, password policy, cookiesecure, allowframembedding)
- `admin/tool/mfa/` (+ `factor/*`), `admin/tool/policy/`, `admin/tool/dataprivacy/` (`classes/api.php`, `expired_contexts_manager.php`, `classes/task/*`), `privacy/classes/local/{metadata,request}/`, `*/classes/privacy/provider.php`
- `report/security/`, `lib/classes/check/{security,access,environment,http}/`, `security.txt`
- `lang/en/`, `lib/classes/string_manager_standard.php`, `admin/tool/langimport`, `admin/tool/customlang`, `lib/classes/date.php`, `calendar/type/gregorian`
- `blocks/accessreview/`, `admin/tool/brickfield/`, `lib/editor/tiny/plugins/accessibilitychecker`
