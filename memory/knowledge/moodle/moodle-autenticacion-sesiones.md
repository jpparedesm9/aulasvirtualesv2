---
tipo: conocimiento
estado: vigente
fecha: 2026-10-06
tags: [moodle, moodle5, identidad, autenticacion, oauth2, mfa, sesiones, seguridad]
---

# Moodle 5.0: autenticación, MFA, sesiones, políticas y OAuth2

Notas relacionadas: [[moodle-usuarios-perfil]] (tabla `user`), [[moodle-contextos-roles-capabilities]] (autorización), [[moodle-matricula-enrol]] (el login dispara `enrol_check_plugins`), [[moodle-00-mapa]], [[moodle-arquitectura-core]].

> [!info] Qué cambió respecto a versiones antiguas
> En 5.0.11 **no existen** `auth/cas`, `auth/mnet`, `auth/saml2`, `auth/fc`, `auth/imap`, `auth/pam`, `auth/pop3`, `auth/nntp`. Lo que queda en `auth/`: `manual`, `email`, `none`, `nologin`, `db`, `ldap`, `shibboleth`, `oauth2`, `lti`, `webservice`. SAML2 y CAS se obtienen por plugins de terceros (no en core). MNet sigue como librería (`mnet/`), pero ya sin plugin de auth.

## 1. Plugins `auth/*`

Todos extienden `auth_plugin_base` (`lib/authlib.php`). Contrato (métodos clave):

| Método | Significado |
|---|---|
| `user_login($username,$password)` | **Único obligatorio**: ¿credenciales válidas? |
| `is_internal()` | true = la contraseña vive en `user.password` (manual, email) |
| `can_change_password()`, `change_password_url()`, `can_reset_password()` | flujos de cambio/olvido |
| `prevent_local_passwords()` | no guardar hash local (`password='not cached'`) |
| `is_synchronised_with_external()` | `get_userinfo()` + `update_user_record_by_id()` en cada login |
| `get_userinfo($username)` | atributos externos → campos de `user` |
| `can_signup()`, `user_signup()`, `can_confirm()`, `user_confirm()` | auto-registro |
| `loginpage_hook()`, `pre_loginpage_hook()`, `loginpage_idp_list($wantsurl)` | integración SSO en la página de login |
| `pre_user_login_hook(&$user)`, `user_authenticated_hook(...)`, `prelogout_hook()`, `logoutpage_hook()`, `postlogout_hook($user)` | hooks de ciclo de vida |
| `sync_roles($user)` | asignar roles según atributos externos |
| `ignore_timeout_hook()` | exceptuar timeout de sesión |
| `get_password_change_info(stdClass $user)` | (5.x) mensaje de cambio de contraseña |

| Plugin | Tipo | Detalles |
|---|---|---|
| `auth/manual` | interno | valida con `validate_internal_user_password()`; admite password `changeme` que fuerza cambio (`auth_forcepasswordchange`) |
| `auth/email` | interno + auto-registro | `user_signup()` crea `user` con `confirmed=0` y `secret`; correo con enlace a `login/confirm.php` (`user_confirm()`); activable con `registerauth=email` |
| `auth/none` | sin contraseña | cualquier password sirve; solo desarrollo |
| `auth/nologin` | bloqueo | cuentas que no pueden entrar (`user_login` siempre false); `authenticate_user_login` rechaza `nologin` |
| `auth/db` | externo | valida y/o sincroniza contra una BD externa (tabla/columnas configurables; `classes/task/sync_users.php`, `cli/sync_users.php`) |
| `auth/ldap` | externo | `ldap_bind`, sync de usuarios (`cli/sync_users.php`), expiración de password LDAP (`password_expire`), NTLM SSO (`ntlmsso_*.php`) |
| `auth/shibboleth` | SSO | cabeceras del SP Apache (`auth/shibboleth/index.php`), mapeo de atributos |
| `auth/oauth2` | SSO/OIDC | usa los *issuers* de `lib/classes/oauth2` (ver sección 4); tabla `auth_oauth2_linked_login` |
| `auth/lti` | SSO LTI | login automático al lanzar herramienta desde un LMS externo (`auth/lti/login.php`, tabla `auth_lti_linked_login`) |
| `auth/webservice` | marcador | cuentas que solo pueden usar web services, no login interactivo |

Plugins habilitados: `$CFG->auth` = lista CSV ordenada (**el orden importa**; default instalación: `email`). Config por plugin en `config_plugins` (`plugin='auth_ldap'`).

## 2. Flujo de login web (`login/index.php` → `authenticate_user_login`)

```text
login/index.php
 1. require config.php; redirect_if_major_upgrade_required()
 2. por cada auth habilitado:  $authplugin->loginpage_hook()   // SSO puede inyectar $frm/$user
 3. si POST (username/password/logintoken[/g-recaptcha-response]):
      $user = authenticate_user_login($u,$p,false,$errorcode,$logintoken,$recaptcha)
 4. si $user:
      - user_not_fully_set_up()/password caducada → redirige a edición/cambio
      - complete_user_login($user)       // lib/moodlelib.php
      - \core\session\manager::apply_concurrent_login_limit($user->id, session_id())
      - set_moodle_cookie(username)  (recordar usuario, opcional)
      - redirect core_login_get_return_url()  ($SESSION->wantsurl)
 5. si falla: muestra errorcode (AUTH_LOGIN_NOUSER/SUSPENDED/FAILED/LOCKOUT/UNAUTHORISED/FAILED_RECAPTCHA)
```

`authenticate_user_login()` (`lib/moodlelib.php` ~L3830) paso a paso:

1. Busca usuario por `username` (`get_complete_user_data('username', $u, $CFG->mnet_localhost_id)`); si no existe y `authloginviaemail=1`, por email único (case-insensitive).
2. **Valida `logintoken`** (CSRF de login): `\core\session\manager::validate_login_token()`; si no → `AUTH_LOGIN_FAILED` + evento `user_login_failed`.
3. **Captcha** (`login_captcha_enabled()` + `validate_login_captcha()` en `lib/authlib.php`, reCAPTCHA).
4. Si el usuario existe: `pre_user_login_hook`; rechaza `suspended`, `auth=nologin` o auth deshabilitado → `AUTH_LOGIN_SUSPENDED`. Usa **solo** `$user->auth` como plugin. Si no existe: prueba **todos** los auths habilitados en orden (para auto-crear cuentas de LDAP/DB); si hay un usuario `deleted` con ese username → `AUTH_LOGIN_NOUSER`.
5. **Lockout**: `login_is_lockedout($user)` (`lib/authlib.php`).
6. `foreach ($auths as $auth) { if (!$authplugin->user_login(...)) continue; ... }`:
   - si `passwordpolicycheckonlogin`: `check_password_policy()`; si falla y el plugin permite cambio → `set_user_preference('auth_forcepasswordchange',1)`.
   - usuario existente: `update_internal_user_password()` (re-hash si el algoritmo es antiguo; **también revoca tokens de web service**) y, si el auth sincroniza, `update_user_record_by_id()`.
   - usuario nuevo: si `authpreventaccountcreation` → `AUTH_LOGIN_UNAUTHORISED`; si no `create_user_record($username,$password,$auth)` (lee `get_userinfo`, rellena `user`).
   - `$authplugin->sync_roles($user)`; `user_authenticated_hook()` para **todos** los auths.
   - `login_attempt_valid($user)` (desbloquea) y retorna.
7. Si ninguno valida: `login_attempt_failed($user)` + evento.

`complete_user_login($user)`:
- `\core\session\manager::login_user($user)` → **regenera session id** (anti session-fixation), `destroy` de la vieja, `add_session($user->id)`, **`enrol_check_plugins($user)`** (matrículas automáticas/sync por plugin), `set_user($user)` (carga `$USER`).
- `update_user_login_times()`, `set_login_session_preferences()`, evento `\core\event\user_loggedin`.

### Bloqueo por intentos fallidos (`lib/authlib.php`)
Estado guardado en **user preferences** (`user_preferences`): `login_failed_count`, `login_failed_last`, `login_failed_count_since_success`, `login_lockout` (timestamp), `login_lockout_ignored`.
- Config (`admin/settings/security.php`): `lockoutthreshold` (0=desactivado), `lockoutwindow` (def. 30 min), `lockoutduration` (def. 30 min; 0 = permanente).
- `login_attempt_failed()` usa un **lock distribuido** (`core_failed_login_count_lock`, clave `user:<id>`) para contar sin condiciones de carrera; ventana deslizante: si `time()-last > lockoutwindow` reinicia el contador.
- `login_lock_account()` envía correo con enlace a `login/unlock_account.php`. Solo aplica a `mnethostid = mnet_localhost_id` y no a guest.

## 3. Contraseñas

| Aspecto | Implementación |
|---|---|
| Hash | `hash_internal_user_password()` (`lib/moodlelib.php`): `crypt()` **SHA-512** `$6$rounds=10000$<salt16>$...` (5000 rondas con `$fasthash`). Opcional **pepper** (`$CFG->passwordpeppers`) con re-hash transparente. `MAX_PASSWORD_CHARACTERS=128` |
| Verificación | `validate_internal_user_password()`; `update_internal_user_password()` re-hashea hashes con algoritmo obsoleto o md5 legado |
| Política | `check_password_policy($password, &$errmsg, $user)`: `minpasswordlength`(8), `minpassworddigits`, `minpasswordlower`, `minpasswordupper`, `minpasswordnonalphanum`, `maxconsecutiveidentchars`, y plugins `*_check_password_policy` (callbacks) — activada por `passwordpolicy` |
| Reutilización | `passwordreuselimit` + tabla `user_password_history` (`user_is_previously_used_password()` en `user/lib.php`) |
| Caducidad | `passwordchangelogout` (cerrar sesiones al cambiar), caducidad LDAP; `passwordpolicycheckonlogin` |
| Olvido | `login/forgot_password.php` → `user_password_resets` (token 32 chars, `timerequested`); `login/set_password_form.php` |
| Cambio forzado | preferencia `auth_forcepasswordchange` → `login/change_password.php` |

## 4. OAuth2 / OpenID Connect

**Dos capas**:

1. **Núcleo reusable** `lib/classes/oauth2/`: `issuer.php`, `endpoint.php`, `user_field_mapping.php`, `access_token.php`, `system_account.php`, `client.php`, `api.php`, y servicios preconfigurados en `service/`: `google`, `microsoft`, `facebook`, `linkedin`, `nextcloud`, `clever`, `imsobv2p1` (Open Badges), `moodlenet`, `custom` (cualquier OIDC/OAuth2).
2. **Plugin de login** `auth/oauth2/`: `\auth_oauth2\auth` + `\auth_oauth2\api` + `\auth_oauth2\linked_login`. Admin UI en `admin/tool/oauth2/` ("Servicios OAuth 2").

Tablas (`lib/db/install.xml`):
| Tabla | Campos destacados |
|---|---|
| `oauth2_issuer` | `name`, `baseurl`, `clientid`, `clientsecret`, `loginscopes`, `loginscopesoffline`, `loginparams`, `alloweddomains`, `enabled`, `showonloginpage`, `basicauth`, `sortorder`, **`requireconfirmation`**, `servicetype` (google/microsoft/...), `loginpagename`, `systememail` |
| `oauth2_endpoint` | `(issuerid, name, url)`: `authorization_endpoint`, `token_endpoint`, `userinfo_endpoint`, `discovery`... |
| `oauth2_user_field_mapping` | `(issuerid, externalfield, internalfield)` UNIQUE `(issuerid, internalfield)` — mapea claims → `username`, `email`, `firstname`, `lastname`... |
| `oauth2_access_token` | tokens de **cuentas de sistema** (para llamadas servidor-a-servidor, p.ej. Google Drive repo) |
| `oauth2_refresh_token` | refresh token por usuario/scope |
| `auth_oauth2_linked_login` | `(userid, issuerid, username, email, confirmtoken, confirmtokenexpires)`; índice `(issuerid, username)` |

Algoritmo `auth_oauth2\auth::complete_login()` (`auth/oauth2/classes/auth.php` ~L412):
1. Obtiene `userinfo` del IdP (`$client->get_userinfo()`), aplica el mapeo de campos, valida `alloweddomains` del issuer.
2. `api::match_username_to_user($username, $issuer)` busca **linked login**:
   - Existe y confirmado → usa su `userid` (si el usuario está suspendido y hay otro con mismo email activo, **reapunta** el link).
   - Existe sin confirmar → "confirmación pendiente".
3. Si no hay link: busca cuenta con el **mismo email**:
   - Existe: si `requireconfirmation` → envía correo "confirmar enlace" (`confirm-linkedlogin.php`); si no, enlaza directamente.
   - No existe: si `authpreventaccountcreation` → rechaza; si `requireconfirmation` → crea cuenta no confirmada + correo (`confirm-account.php`); si no → `create_new_confirmed_account()`.
   - Si el *username* ya existe con otro email → se rechaza (evita secuestro de cuenta).
4. Sincroniza imagen y `lang`; `complete_user_login()`.

> [!warning] Seguridad: enlace por email
> Moodle enlaza por email del IdP; por eso expone `requireconfirmation` y `alloweddomains`. En la nueva plataforma, enlazar solo con `email_verified=true` y `sub` estable.

## 5. Multi-factor Authentication (`admin/tool/mfa`)

- **Integración**: hook `\core\hook\after_config` (`admin/tool/mfa/db/hooks.php` → `\tool_mfa\hook_callbacks::after_config`): si `isloggedin() && !isguestuser()` y `$SESSION->tool_mfa_authenticated` está vacío → `\tool_mfa\manager::require_auth()` → `should_require_mfa()` decide `REDIRECT`/`NO_REDIRECT` → `admin/tool/mfa/auth.php` hasta superar el "peso" requerido. Excepciones: `NO_MOODLE_COOKIES`, `loginas`, `pluginfile.php` de ciertas áreas, páginas de política que deben ir antes (`$SESSION->mfa_pending`).
- **Modelo de pesos**: cada factor tiene `weight` configurable (`factor_<x>/weight`, por defecto 100 para casi todos). `manager::passed_enough_factors()` suma pesos de factores en estado `PASS` y exige **≥ 100**; cualquier factor en `FAIL` hace logout inmediato (`mfa_logout()`). Estados (`\tool_mfa\plugininfo\factor`): `unknown`, `pass`, `fail`, `neutral`, `locked`.
- **Factores** (`admin/tool/mfa/factor/`): `totp` (RFC 6238), `webauthn` (passkeys), `email` (código por email), `sms`, `token` (cookie "recordar dispositivo"), `iprange` (IP de confianza), `grace` (periodo de gracia), `auth` (qué plugin `auth` usó el login: "el SSO ya hizo MFA"), `cohort`, `role`, `capability`, `admin` (condiciones para *no requerir* o *forzar*), `nosetup` (usuario sin factores configurados).
- Tablas: `tool_mfa` (factores del usuario: `userid`, `factor`, `secret`, `label`, `revoked`, `lockcounter`, `lastverified`, `createdfromip`), `tool_mfa_secrets` (códigos efímeros: `secret`, `expiry`, `sessionid`, `revoked`), `tool_mfa_auth` (último MFA correcto por usuario).
- Bloqueo por intentos: `lockcounter` + `STATE_LOCKED`.

## 6. Sesiones (`lib/classes/session/`)

- `manager.php` (`\core\session\manager`): `start()`, `init_empty_session()`, `login_user()`, `set_user()`, `terminate_current()`, `kill_user_sessions($userid,$keepsid)`, `apply_concurrent_login_limit()` (`limitconcurrentlogins`), `gc()` (cron `session_cleanup_task`), `validate_login_token()`, `loginas`.
- **Almacenes** (`$CFG->session_handler_class`): `file`, `database` (tabla `sessions`: `sid` UNIQUE, `userid`, `state`, `sessdata`, `timecreated`, `timemodified`, `firstip`, `lastip`), `memcached`, `redis`. Con DB/Redis hay **bloqueo de sesión** (`session_lock_supported`) para evitar condiciones de carrera (cuello de botella con AJAX concurrente; se mitiga con `NO_MOODLE_COOKIES` y `READ_ONLY_SESSION` + `enable_read_only_sessions`).
- `$USER` y `$SESSION` son globals serializados por sesión; `$USER->access` contiene el **accessdata** (roles y permisos cacheados, ver [[moodle-contextos-roles-capabilities]]).
- Cookie `MoodleSession<sufijo>`; flag `cookiesecure` (def. 1); timeout `sessiontimeout` (8 h por defecto) con aviso `sessiontimeoutwarning`.
- **Login as** (`loginas_helper.php`): admin se hace pasar por usuario; `$USER->loginascontext` restringe el alcance de `has_capability()`.
- **Web services**: `login/token.php` (usuario+password+`service` shortname → token), tablas `external_tokens` (`token`, `privatetoken`, `tokentype` PERMANENT=0/EMBEDDED=1, `userid`, `externalserviceid`, `contextid`, `iprestriction`, `validuntil`, `lastaccess`), `external_services`, `external_functions`, `external_services_functions`, `external_services_users` (servicios restringidos). `tokenduration` (def. 12 semanas). `update_internal_user_password()` elimina tokens WS al cambiar contraseña.

## 7. Políticas legales (`admin/tool/policy`)

- Tablas: `tool_policy` (documento: `sortorder`, `currentversionid`), `tool_policy_versions` (`name`, `type` SITE=0/PRIVACY=1/THIRD_PARTY=2/OTHER=99, `audience` ALL/LOGGEDIN/GUESTS, `archived`, `status` DRAFT/ACTIVE/ARCHIVED, `agreementstyle` CONSENTPAGE/OWNPAGE, `optional`, `revision`, `summary`, `content`), `tool_policy_acceptances` (`policyversionid`, `userid`, `status`, `lang`, `usermodified` — permite aceptar **en nombre de** menores o por un tutor, `note`).
- Aplicación: callbacks de hook `before_standard_top_of_body_html_generation` / `before_standard_footer_html_generation` (`admin/tool/policy/db/hooks.php`) + redirección a `admin/tool/policy/index.php` hasta aceptar políticas obligatorias; también aparece en `login/signup.php`.
- `user.policyagreed` es el flag legado (core); `tool_policy` es el sistema versionado actual.

## 8. Equivalencias SQL (PostgreSQL)

```sql
-- Cuentas bloqueadas por intentos fallidos
SELECT u.username, to_timestamp(p.value::bigint) AS bloqueada_desde
FROM mdl_user u JOIN mdl_user_preferences p ON p.userid=u.id AND p.name='login_lockout'
WHERE p.value::bigint > 0;

-- Sesiones activas en BD (si dbsessions)
SELECT userid, firstip, lastip, to_timestamp(timemodified) FROM mdl_sessions WHERE state=0;

-- Cuentas OAuth enlazadas
SELECT u.username, i.name AS proveedor, l.username AS externo, l.confirmtoken <> '' AS pendiente
FROM mdl_auth_oauth2_linked_login l
JOIN mdl_user u ON u.id=l.userid JOIN mdl_oauth2_issuer i ON i.id=l.issuerid;

-- Usuarios con MFA configurado y no revocado
SELECT userid, factor, label, to_timestamp(lastverified) FROM mdl_tool_mfa WHERE revoked=0;
```

## Lecciones para la nueva plataforma

- **No reinventar el login**: delegar en un IdP/OIDC (Keycloak, Auth0, Azure AD, Cognito) con Spring Security `oauth2-resource-server` en la API y `Auth.js (NextAuth)` en Next.js. Replicar el concepto de *issuer configurable* (`oauth2_issuer` + mapeo de claims `oauth2_user_field_mapping` + `alloweddomains`) en una tabla `identity_provider` administrable por tenant.
- **Modelo de identidad vinculada**: tabla `external_identity(user_id, provider_id, subject, email, email_verified, linked_at)` con `UNIQUE(provider_id, subject)`; enlazar por `sub`, nunca solo por email (Moodle enlaza por email y necesita `requireconfirmation` para mitigarlo).
- **Estrategia de autenticación enchufable**: interfaz `AuthenticationProvider` (equivalente a `auth_plugin_base`) con capacidades declarativas (`canChangePassword`, `isInternal`, `syncsProfile`, `canSignup`) para soportar local + LDAP/DB institucional + SSO; ejecutar `sync_roles` como paso post-login (mapear claims/grupos del IdP a roles).
- **JWT de corta vida + refresh rotatorio** en lugar de sesión de servidor con bloqueo (Moodle serializa `$USER` y bloquea por sesión). Si se usa sesión, Redis con `SameSite`, `HttpOnly`, `Secure`; regenerar el id en login (como `login_user`), y limitar sesiones concurrentes (`limitconcurrentlogins`).
- **Anti-fuerza-bruta**: replicar lockout con ventana deslizante (`threshold/window/duration`) usando contadores en Redis o columnas `failed_attempts`/`locked_until` en `user_credential`, con **lock por usuario** para el conteo; añadir `logintoken` (CSRF) y CAPTCHA configurable. Mensajes de error genéricos para no enumerar usuarios.
- **MFA con modelo de pesos**: el esquema `tool_mfa` (factores con `weight`, suma ≥ 100, factores que *fallan duro*, factores "de contexto" como IP/cohorte/rol, y estado `locked`) es muy flexible; implementarlo como `MfaFactor` (TOTP RFC 6238, WebAuthn, email OTP) con tabla `user_mfa_factor(secret cifrado, revoked, lock_counter, last_verified)` y `mfa_challenge(expiry, session_id)`.
- **Contraseñas**: Argon2id/bcrypt con `DelegatingPasswordEncoder` (id del algoritmo en el hash → rehash transparente al login, como `update_internal_user_password`), política configurable + historial (`user_password_history`) + `forcePasswordChange` como columna booleana (no como preferencia). Revocar tokens/refresh al cambiar contraseña.
- **Políticas legales versionadas**: copiar `tool_policy` (documento→versión→aceptación con idioma, quién aceptó, nota, estilo de acuerdo, audiencia) y bloquear UI/API con un filtro hasta aceptar versiones obligatorias; imprescindible para menores (aceptación por representante).
- **Tokens de API**: separar *tokens personales/servicio* (`external_tokens` con `valid_until`, `ip_restriction`, `service`) de la sesión web; scopes por servicio (`external_services_functions`) → equivalente a scopes OAuth2 en el resource server.

## Rutas clave en el código

| Tema | Ruta |
|---|---|
| Página de login | `login/index.php`, `login/lib.php`, `login/signup.php`, `login/confirm.php`, `login/forgot_password.php`, `login/change_password.php`, `login/logout.php`, `login/unlock_account.php`, `login/token.php` |
| Núcleo de autenticación | `lib/moodlelib.php` (`authenticate_user_login`, `complete_user_login`, `create_user_record`, `check_password_policy`, `hash_internal_user_password`, `validate_internal_user_password`, `update_internal_user_password`, `require_login`) |
| Base de plugins y lockout | `lib/authlib.php` (`auth_plugin_base`, `login_is_lockedout`, `login_attempt_failed`, `login_lock_account`, `login_captcha_enabled`) |
| Plugins de auth | `auth/manual/auth.php`, `auth/email/auth.php`, `auth/ldap/auth.php`, `auth/db/auth.php`, `auth/shibboleth/auth.php`, `auth/oauth2/classes/auth.php`, `auth/lti/auth.php`, `auth/webservice/auth.php`, `auth/nologin/auth.php`, `auth/none/auth.php` |
| OAuth2 | `lib/classes/oauth2/{api,issuer,endpoint,client,user_field_mapping}.php`, `lib/classes/oauth2/service/*.php`, `admin/tool/oauth2/`, `auth/oauth2/classes/api.php` |
| MFA | `admin/tool/mfa/classes/manager.php`, `admin/tool/mfa/classes/hook_callbacks.php`, `admin/tool/mfa/db/hooks.php`, `admin/tool/mfa/factor/*/classes/factor.php`, `admin/tool/mfa/auth.php` |
| Sesiones | `lib/classes/session/{manager,handler,database,redis,memcached,file,loginas_helper}.php` |
| Políticas | `admin/tool/policy/classes/{api,policy_version}.php`, `admin/tool/policy/db/{install.xml,hooks.php}` |
| Esquema | `lib/db/install.xml` (`sessions`, `oauth2_*`, `external_*`, `user_password_*`), `auth/oauth2/db/install.xml`, `admin/tool/mfa/db/install.xml` |
| Config de seguridad | `admin/settings/security.php`, `admin/settings/server.php` (`sessiontimeout`), `admin/settings/plugins.php` (`limitconcurrentlogins`) |
