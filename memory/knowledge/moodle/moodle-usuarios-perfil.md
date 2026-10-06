---
tipo: conocimiento
estado: vigente
fecha: 2026-10-06
tags: [moodle, moodle5, identidad, usuarios, perfil, privacidad]
---

# Moodle 5.0: usuarios, perfil, campos personalizados, preferencias y privacidad

Parte del área **Identidad, acceso y matrícula**. Notas hermanas: [[moodle-autenticacion-sesiones]], [[moodle-contextos-roles-capabilities]], [[moodle-matricula-enrol]], [[moodle-grupos-cohortes-restricciones]], [[moodle-finalizacion-competencias-insignias]]. Mapa general: [[moodle-00-mapa]]; núcleo: [[moodle-arquitectura-core]].

> [!info] Alcance
> Código estudiado: Moodle 5.0.11 (rama `MOODLE_500_STABLE`, sin carpeta `public/`). Todas las rutas son relativas a la raíz del repo de Moodle.

## 1. La tabla `user` (definida en `lib/db/install.xml`)

Una sola tabla "ancha" con ~45 columnas. Todas las fechas son `int(10)` epoch (segundos UNIX). Los `NOT NULL` casi siempre tienen default (`''` o `0`) porque Moodle evita NULLs.

| Grupo | Columnas | Notas |
|---|---|---|
| Identidad | `id`, `username` (100), `idnumber` (255), `mnethostid`, `auth` (20, default `manual`) | Unicidad **compuesta** `(mnethostid, username)` (índice `username`, UNIQUE). `mnethostid` = id del host MNet (federación); en instalaciones normales vale `$CFG->mnet_localhost_id`. `idnumber` = identificador externo (código estudiante/RUT), sin unicidad forzada |
| Estado de cuenta | `confirmed`, `suspended`, `deleted`, `policyagreed` | `deleted=1` = borrado lógico (ver sección 5). `suspended=1` impide login pero conserva datos. `confirmed=0` = registro por email sin confirmar |
| Credenciales | `password` (255), `secret` (15) | `password` guarda hash `$6$rounds=10000$salt$hash` (SHA-512 crypt) o la cadena sentinela `not cached` (`AUTH_PASSWORD_NOT_CACHED`) para auths externos. `secret` = token de confirmación de alta |
| Nombre | `firstname`, `lastname`, `middlename`, `alternatename`, `firstnamephonetic`, `lastnamephonetic` | Los 4 últimos añadidos en 2.x; índices individuales para búsquedas |
| Contacto | `email` (100), `emailstop`, `phone1`, `phone2`, `address`, `city`, `country` (char 2), `institution`, `department` | `country` = ISO-3166 alpha-2 |
| Preferencias rápidas | `lang` (30, default `en`), `calendartype`, `theme`, `timezone` (default `99` = "usar zona del servidor"), `mailformat`, `maildigest`, `maildisplay`, `autosubscribe`, `trackforums` | Columnas "duras" para lo más usado; el resto va en `user_preferences` |
| Actividad | `firstaccess`, `lastaccess`, `lastlogin`, `currentlogin`, `lastip` | `update_user_login_times()` en `lib/moodlelib.php` rota `currentlogin`→`lastlogin` |
| Perfil | `description` + `descriptionformat`, `picture`, `imagealt`, `moodlenetprofile` | `descriptionformat` (FORMAT_HTML=1, MARKDOWN=4...) |
| Seguridad | `trustbitmask` | Bits de confianza para contenido (texto "de confianza" sin sanear) |
| Auditoría | `timecreated`, `timemodified` | |

Índices adicionales: `deleted`, `confirmed`, `firstname`, `lastname`, `city`, `country`, `lastaccess`, `email`, `auth`, `idnumber`, `firstnamephonetic`, `lastnamephonetic`, `middlename`, `alternatename`.

> [!warning] Email no es único
> No hay índice UNIQUE sobre `email`. La unicidad se controla por configuración (`$CFG->allowaccountssameemail`) y en código (`user_create_user()`, `lib/moodlelib.php::authenticate_user_login()` con `authloginviaemail` solo funciona si hay **exactamente 1** coincidencia, `LOWER(email)=LOWER(:email) AND deleted=0`).

### Usuarios especiales (creados en `lib/db/install.php`)
- `guest` (id 1): usuario anónimo con `auth=manual`, password basura; `isguestuser()` en `lib/accesslib.php`. No puede matricularse (`is_enrolled()` devuelve false para guest).
- `admin` (id 2): se registra en `$CFG->siteadmins` (lista CSV de ids en `config`). **El superadmin no es un rol**: `is_siteadmin()` consulta esa config; `has_capability()` devuelve true siempre salvo role-switch (ver [[moodle-contextos-roles-capabilities]]).
- Usuario "no logueado" = `userid 0`, rol `$CFG->notloggedinroleid`.

### Diagrama ERD (usuario y satélites)

```mermaid
erDiagram
    USER ||--o{ USER_INFO_DATA : "tiene"
    USER_INFO_FIELD ||--o{ USER_INFO_DATA : "define"
    USER_INFO_CATEGORY ||--o{ USER_INFO_FIELD : "agrupa"
    USER ||--o{ USER_PREFERENCES : "tiene"
    USER ||--o{ USER_PASSWORD_HISTORY : "historial"
    USER ||--o{ USER_PASSWORD_RESETS : "tokens"
    USER ||--o{ USER_LASTACCESS : "por curso"
    USER ||--o{ SESSIONS : "sesiones BD"
    USER ||--o{ EXTERNAL_TOKENS : "tokens WS"
    USER ||--o{ AUTH_OAUTH2_LINKED_LOGIN : "cuentas OAuth"
    USER ||--|| CONTEXT : "contextlevel=30"
    USER {
        bigint id PK
        varchar auth
        varchar username
        bigint mnethostid
        varchar password
        varchar idnumber
        varchar email
        smallint confirmed
        smallint suspended
        smallint deleted
        varchar lang
        varchar timezone
    }
    USER_INFO_FIELD {
        bigint id PK
        varchar shortname
        varchar datatype
        bigint categoryid FK
        smallint required
        smallint locked
        smallint visible
        smallint forceunique
        smallint signup
        text param1
    }
    USER_INFO_DATA {
        bigint id PK
        bigint userid FK
        bigint fieldid FK
        text data
        smallint dataformat
    }
    USER_PREFERENCES {
        bigint id PK
        bigint userid FK
        varchar name
        text value
    }
```

## 2. Campos de perfil personalizados (`user/profile/`)

Modelo EAV clásico:

| Tabla | Propósito | Claves |
|---|---|---|
| `user_info_category` | Agrupa campos en secciones del formulario | `name`, `sortorder` |
| `user_info_field` | Definición: `shortname` (id lógico, 255), `name`, `datatype`, `categoryid`, `required`, `locked`, `visible`, `forceunique`, `signup`, `defaultdata`, `param1..param5` | `datatype` = nombre del plugin de campo |
| `user_info_data` | Valor por usuario: `userid`, `fieldid`, `data` (text), `dataformat` | UNIQUE `(userid, fieldid)` |

- **Tipos** (`user/profile/field/`): `text`, `textarea`, `checkbox`, `datetime`, `menu`, `social`. Cada uno es una clase `profile_field_<tipo>` que extiende `profile_field_base` (`user/profile/lib.php`) y define en `param1..5` su configuración (p.ej. menú: `param1` = opciones separadas por `\n`; text: `param1` longitud, `param2` max, `param3` password, `param4` link).
- `visible` (constantes en `user/profile/lib.php`: `PROFILE_VISIBLE_NONE`=0, `PRIVATE`=1 solo el propio usuario, `ALL`=2, `TEACHERS`=3): controla quién ve el valor; `is_visible()` consulta capabilities como `moodle/user:viewalldetails`.
- `locked`: el usuario no puede editarlo (solo quien tiene `moodle/user:update`); útil cuando se sincroniza desde un sistema externo.
- `forceunique`: unicidad validada en `edit_validate_field()`, **no** con índice en BD.
- `signup=1`: aparece en el formulario de auto-registro (`login/signup.php`, `profile_signup_fields()`).
- API: `profile_load_data($user)`, `profile_save_data($usernew)`, `profile_user_record($userid)` → objeto con propiedades `profile_field_<shortname>`. Los campos también son **filtros** en restricción de acceso (condición `profile`, ver [[moodle-grupos-cohortes-restricciones]]) y en criterios de insignias (`award_criteria_profile`).
- Otras entidades con campos personalizados usan el framework `customfield/` (cursos, grupos, cohortes, agrupamientos: `group/customfield.php`, `group/grouping_customfield.php`), separado de `user_info_*`.

### Equivalente SQL (PostgreSQL) — usuarios con un campo personalizado
```sql
SELECT u.id, u.username, d.data AS programa
FROM mdl_user u
JOIN mdl_user_info_data d  ON d.userid = u.id
JOIN mdl_user_info_field f ON f.id = d.fieldid AND f.shortname = 'programa'
WHERE u.deleted = 0 AND u.suspended = 0;
```

## 3. Preferencias de usuario (`user_preferences`)

Tabla clave-valor `(userid, name, value text)`. Es un cajón de sastre usado por todos los componentes:
- Prefijos habituales: `auth_forcepasswordchange` (obliga cambio de contraseña; la crea `authenticate_user_login()` si falla la política), `email_bounce_count`, `htmleditor`, `enrol_guest_ws_password_<instanceid>`, `login_failed_count_since_success`, `login_lockout`, `_lastloaded`, preferencias de notificaciones `message_provider_*`.
- API: `get_user_preferences($name, $default, $user)`, `set_user_preference()`, `unset_user_preference()`; se cargan en `$USER->preference` (cache de sesión) con `check_user_preferences_loaded()`.
- Los plugins pueden declarar preferencias en `lib.php` (callback `<plugin>_user_preferences()`), usadas por la API web (`core_user_set_user_preferences`).
- **Problema**: sin esquema, sin tipos, sin unicidad `(userid,name)` en BD (solo índice por `name`).

Otras tablas de usuario relevantes:
| Tabla | Para qué |
|---|---|
| `user_lastaccess` | último acceso por curso `(userid, courseid, timeaccess)` — alimenta "participantes en línea", inactividad de self-enrol |
| `user_password_history` | rotación de hashes (política `passwordreuselimit`), `user_add_password_history()` en `user/lib.php` |
| `user_password_resets` | tokens de recuperación (`token` char 32, `timerequested`) |
| `user_private_key` | claves por script (`get_user_key($script,$userid,...)`) para RSS/calendario/feeds sin sesión, con `iprestriction` y `validuntil` |
| `user_devices` | dispositivos móviles para notificaciones PUSH (`user/classes/devicekey.php`) |
| `sessions` | sesiones en BD (ver [[moodle-autenticacion-sesiones]]) |

## 4. API de usuarios (`user/lib.php`, `user/externallib.php`, `user/classes/`)

- `user_create_user($user, $updatepassword=true, $triggerevent=true)`: valida (username único en minúsculas, `PARAM_USERNAME`), hashea password con `hash_internal_user_password()`, inserta en `user`, crea `context_user`, dispara evento `\core\event\user_created`.
- `user_update_user()`, `user_delete_user()` → delega en `delete_user()` (`lib/moodlelib.php`).
- `user_get_user_details()`: construye el "perfil visible" filtrando campos según capabilities (`moodle/user:viewhiddendetails`, `moodle/site:viewuseridentity`, `$CFG->showuseridentity`, `hiddenuserfields`). Patrón relevante: **la visibilidad de cada campo es una política configurable por el administrador**.
- `user/classes/fields.php` (clase `core_user\fields`): catálogo central de campos (para consultas SQL con `get_sql()`), "identity fields" y campos de nombre (`fullnamedisplay`).
- `user/externallib.php` (`core_user_external`): `core_user_create_users`, `core_user_get_users`, `core_user_get_users_by_field`, `core_user_update_users`, `core_user_delete_users`, `core_user_get_course_user_profiles`, `core_user_add_user_private_files`, ... registrados en `lib/db/services.php`.
- `user/classes/reportbuilder/`: fuentes de datos del Report Builder para usuarios.
- Edición: `user/edit.php` (propio) y `user/editadvanced.php` (admin), con `user/edit_form.php`.
- `user/profile.php`: página de perfil; permiso `moodle/user:viewdetails` evaluado en el **contexto de usuario** (`context_user`, nivel 30) — aquí es donde profesores, padres/tutores ("mentors") obtienen acceso al perfil de otro usuario: se les asigna un rol **en el contexto del usuario**.

## 5. Borrado y ciclo de vida de cuenta

`delete_user(stdClass $user)` en `lib/moodlelib.php` es **borrado lógico + purga de datos asociados**:
1. Rechaza `guest` y admins locales (`auth=manual` + `is_siteadmin`).
2. Ejecuta callbacks `pre_user_delete` y el hook `\core_user\hook\before_user_deleted`.
3. Elimina: notas de calificación (`grade_user_delete`), etiquetas, matrículas (`enrol_user_delete`), `role_assignments` (`role_unassign_all`), competencias (`\core_competency\api::hook_user_deleted`), `cohort_members`, `groups_members`, `user_enrolments`, `user_preferences`, `user_info_data`, `user_password_history`, `user_lastaccess`, `external_tokens`, `user_private_key`, `oauth2_refresh_token`, sesiones.
4. **No borra la fila de `user`**: marca `deleted=1`, renombra `username` → `<email-limpio>.<timestamp 10 dígitos>` (garantizando unicidad), `email` → `md5(username original)` (útil para reimportar), `idnumber=''`, `picture=0`, y dispara `\core\event\user_deleted`. Esto preserva integridad referencial de logs, calificaciones históricas (`grade_grades_history`), foros, etc.
5. Tareas cron relacionadas: `\core\task\delete_incomplete_users_task` (borra registros no confirmados: `deleteincompleteusers`), `\core\task\delete_unconfirmed_users_task`.

`suspended` es el mecanismo reversible (no destruye nada) y es lo que usan los plugins de sync (`auth_db`, `auth_ldap`, constantes `AUTH_REMOVEUSER_KEEP/SUSPEND/FULLDELETE` en `lib/authlib.php`).

## 6. Privacidad / GDPR (`privacy/`, `admin/tool/dataprivacy/`)

- **Privacy API**: cada componente implementa `classes/privacy/provider.php` (`core_privacy\local\metadata\provider` para declarar qué datos guarda; `core_privacy\local\request\plugin\provider` para `get_contexts_for_userid`, `export_user_data`, `delete_data_for_user`, `delete_data_for_all_users_in_context`). Coordinador: `privacy/classes/manager.php`. **Todo el modelo de privacidad se indexa por contexto** (el mismo `context` de roles).
- `admin/tool/dataprivacy` (UI y flujo): tablas `tool_dataprivacy_request` (solicitudes export/delete, estados, aprobador DPO), `_purpose`, `_category`, `_ctxinstance`, `_ctxlevel` (propósito y retención por nivel/instancia de contexto), `_ctxexpired` (contextos caducados), `_purposerole` (excepciones por rol), `_contextlist`, `_ctxlst_ctx`, `_rqst_ctxlst`.
- **Retención por contexto**: se define `purpose` (base legal + `retentionperiod` ISO-8601 + `protected`) por nivel de contexto y se sobrescribe por instancia (curso, actividad, usuario). Una tarea cron marca contextos expirados y los elimina vía los providers.
- `admin/tool/policy` (políticas legales): ver [[moodle-autenticacion-sesiones]] (tablas `tool_policy`, `tool_policy_versions`, `tool_policy_acceptances`).
- `auth/classes/digital_consent.php` + `login/digital_minor.php`, `login/verify_age_location.php`: consentimiento digital de menores (edad mínima por país).

## 7. Consultas SQL de referencia (PostgreSQL)

```sql
-- Usuarios activos (no borrados, no suspendidos, confirmados)
SELECT id, username, firstname, lastname, email
FROM mdl_user
WHERE deleted = 0 AND suspended = 0 AND confirmed = 1 AND id <> 1;  -- 1 = guest

-- Último acceso humano legible
SELECT username, to_timestamp(NULLIF(lastaccess,0)) AS ultimo_acceso
FROM mdl_user WHERE deleted = 0 ORDER BY lastaccess DESC LIMIT 50;

-- Preferencia de usuario
SELECT u.username, p.value FROM mdl_user u
JOIN mdl_user_preferences p ON p.userid=u.id AND p.name='auth_forcepasswordchange';
```

## Lecciones para la nueva plataforma

- **Separar identidad de credenciales y de perfil**: en Spring Boot usar `app_user` (id, estado, timestamps), `user_credential` (hash, algoritmo), `user_identity` (proveedor + subject externo, equivalente a `auth` + `auth_oauth2_linked_login`) y `user_profile`. Moodle mezcla todo en `user` y paga con 45 columnas y NULL-evitación.
- **Replicar el borrado lógico en dos niveles**: `status` (`ACTIVE`/`SUSPENDED`/`DELETED`) y anonimización controlada (como `delete_user`) para conservar FK de calificaciones y auditoría; evitar `DELETE` físico. Añadir `deleted_at timestamptz`.
- **Unicidad real en BD**: índice `UNIQUE (lower(email))` parcial `WHERE status <> 'DELETED'` y `UNIQUE (tenant_id, username)`; no repetir la unicidad solo-en-código (`forceunique`, email) de Moodle.
- **Campos personalizados**: no replicar el EAV puro de `user_info_data` para todo; usar `jsonb` (`profile_custom jsonb` con GIN) + catálogo `custom_field_definition` (tipo, requerido, bloqueado, visibilidad, `show_in_signup`) y validar con JSON Schema. Mantener los flags `locked` (sync externo) y `visible` por audiencia.
- **Preferencias tipadas**: `user_preference(user_id, key, value jsonb)` con `UNIQUE(user_id,key)` y registro de claves permitidas (enum/YAML) — Moodle no tiene unicidad ni esquema en `user_preferences`.
- **Fechas en `timestamptz`**, no epoch `int(10)` (desborda 2038; `ENROL_MAX_TIMESTAMP=2147483647` es una bomba de tiempo). Zona horaria por usuario en IANA (`America/Bogota`), no el `99` mágico.
- **Visibilidad de datos de perfil como política**: replicar `showuseridentity`/`hiddenuserfields` como configuración + comprobación de permiso en el contexto del usuario (permitir a tutores/padres ver al estudiante mediante un rol asignado sobre ese usuario).
- **Privacidad desde el día 1**: cada módulo expone un `PrivacyProvider` (export/delete por usuario) y un registro de retención por tipo de dato, como `core_privacy` + `tool_dataprivacy`; modelar solicitudes de exportación/borrado con estados y aprobador.
- **Hash de contraseñas**: usar Argon2id/bcrypt vía `DelegatingPasswordEncoder` de Spring Security (permite migrar hashes `$6$` de Moodle si se importan usuarios) y almacenar el algoritmo en el propio hash.

## Rutas clave en el código

| Tema | Ruta |
|---|---|
| Esquema `user`, `user_info_*`, `user_preferences`, `sessions`, `user_password_*` | `lib/db/install.xml` |
| Usuarios guest/admin, roles por defecto | `lib/db/install.php` |
| Borrado, hash de passwords, login times | `lib/moodlelib.php` (`delete_user`, `hash_internal_user_password`, `update_internal_user_password`, `update_user_login_times`, `get_user_preferences`) |
| API de usuarios | `user/lib.php`, `user/externallib.php`, `user/classes/fields.php` |
| Campos personalizados | `user/profile/lib.php`, `user/profile/definelib.php`, `user/profile/field/{text,textarea,checkbox,datetime,menu,social}/` |
| Edición de perfil | `user/edit.php`, `user/editadvanced.php`, `user/edit_form.php`, `user/profile.php` |
| Privacy API | `privacy/classes/manager.php`, `*/classes/privacy/provider.php` |
| Data privacy (GDPR) | `admin/tool/dataprivacy/` |
| Consentimiento digital | `auth/classes/digital_consent.php`, `login/digital_minor.php` |
