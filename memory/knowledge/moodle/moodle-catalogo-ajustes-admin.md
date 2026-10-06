---
tipo: conocimiento
estado: vigente
fecha: 2026-10-06
tags: [moodle, moodle5, configuracion, administracion, defaults]
---

# Catálogo de ajustes de administración (Moodle 5.0.11)

> [!info] Cómo se obtuvo
> Recorriendo el árbol real `admin_get_root(true, true)` con un administrador (script CLI) en la instalación de [[moodle-laboratorio-ejecucion-real]], y leyendo defaults en `mdl_config`. Mecanismo de ajustes (API `admin_setting_*`): [[moodle-datos-dml-xmldb-upgrade]].

## Tamaño
**1 767 ajustes** accesibles desde el árbol de administración (más 579 filas `mdl_config` y 1 900 `mdl_config_plugins` en BD, porque muchos ajustes son internos o por plugin). Tipos más usados:
| Clase | Nº |
|---|---|
| `admin_setting_configselect` | 472 |
| `admin_setting_configcheckbox` | 425 |
| `admin_setting_configtext` | 289 |
| `admin_setting_heading` | 191 (sólo presentación) |
| `admin_setting_configcheckbox_with_lock` | 56 (ajuste + "bloquear") |
| `admin_setting_configduration` | 46 |
| `admin_setting_configtextarea` | 30 |

## Distribución por sección
| Sección | Ajustes | Comentario |
|---|---|---|
| **Plugins** | **1 123** | 64 % del total: actividades 324, auth 319, matrícula 171, tools 90, bloques 38, filtros 25, logging 24, búsqueda 21, editores 20… |
| Courses | 137 | backups 102 (!), defaults de curso 27 |
| Server | 107 | email 34, HTTP 13, tareas 11, sesiones 6, rendimiento 4, web services 6 |
| Appearance | 101 | tema 17+13, navegación 14, calendario 13, colores 11 |
| Grades | 58 | informes 26, generales 21, categoría 8, penalizaciones 1 |
| Security | 53 | políticas del sitio 41, HTTP security 6, IP blocker 3 |
| Users | 35 | cuentas 7, permisos 14, privacidad 14 |
| Mobile app | 28 | autenticación 10, apariencia 8, funciones 9 |
| Development | 25 | debug 8, experimental 8, profiling 9 |
| Advanced features | 24 | interruptores `enable*` globales |
| Messaging | 15 | |
| Location / Language | 12 / 11 | |
| AI | 9 | proveedores 3, ubicaciones 2+2+2 |
| Resto | <12 c/u | badges 6, H5P 2, licencias 2, competencias 1, MoodleNet 2, report builder 2 |

> [!tip] Lectura
> Dos tercios de la configuración pertenecen a **plugins**; el *core* sólo aporta ~640. Una plataforma nueva con SPI de plugins debe prever **configuración tipada por plugin** (JSON Schema) y una UI de ajustes generada.

## Interruptores funcionales (defaults observados tras instalar)
| Ajuste | Default | Qué controla |
|---|---|---|
| `enablecompletion` | 1 | finalización de actividad/curso |
| `enableavailability` | 1 | restricción de acceso |
| `enablebadges` | 1 | insignias |
| `enablecomments`/`usecomments` | 1 | comentarios |
| `enablenotes` | 1 | notas sobre usuarios |
| `enableblogs` | 1 | blogs |
| `enablecalendarexport` | 1 | exportar iCal |
| `messaging` | 1 | mensajería |
| `enablewebservices` | **0** | API externa apagada hasta que se active |
| `enablemobilewebservice` | **0** | app móvil apagada |
| `enableglobalsearch` | 0 | búsqueda global |
| `enableanalytics` | 0 | analítica |
| `enablestats` | 0 | estadísticas |
| `enableportfolios` / `enableplagiarism` / `enablerssfeeds` | 0 | opcionales |
| `enablecourserelativedates` | 0 | fechas relativas |
> `enable*` en total: 29 claves en `mdl_config`.

## Seguridad y acceso (defaults)
| Ajuste | Valor |
|---|---|
| `passwordpolicy` | 1: `minpasswordlength=8`, ≥1 minúscula, ≥1 mayúscula, ≥1 dígito, ≥1 no alfanumérico |
| `lockoutthreshold` | **0** (sin bloqueo por intentos fallidos hasta configurarlo); `lockoutwindow=1800`, `lockoutduration=1800` |
| `sessiontimeout` | 28 800 s (8 h); sesiones en **ficheros** (`dbsessions=0`) |
| `cookiesecure` | 1 |
| `allowframembedding` / `allowobjectembed` | 0 / 0 |
| `forcelogin` | 0 (sitio visible sin login); `forceloginforprofiles=1` |
| `guestloginbutton` | 1; `autologinguests=0`; `registerauth` vacío (sin auto-registro); `authpreventaccountcreation=0` |
| `defaultuserroleid` | 7 (rol `user`) |
| `showuseridentity` | `email` |
| `maxbytes` | 0 (límite de subida = el del servidor) |
| MFA (`tool_mfa`) | `enabled=0`; 13 factores, sólo `factor_email` viene activo (`enabled=1`); `lockout=10`; la autenticación exige pesos que suman ≥100 |
> **Los defaults son permisivos**: sin bloqueo de login, sin auto-registro, política de contraseñas ya razonable. Nuestro producto debería traer `lockout`, CSP y rate limiting activados por defecto (Moodle no trae CSP ni rate limiting HTTP genérico: ver [[moodle-seguridad-privacidad]]).

## Calificación y curso (defaults)
| Ajuste | Valor |
|---|---|
| `grade_aggregation` | **13** = *Natural* (suma ponderada por puntos) |
| `grade_displaytype` | 1 (real) |
| Backups | 102 ajustes (qué incluir por defecto, retención, automatización) |
| Papelera de reciclaje | `tool_recyclebin`: `coursebinenable=1`, `categorybinenable=1` (verificado) |

## Plataforma
| Ajuste | Valor | Nota |
|---|---|---|
| `timezone` / `lang` / `country` | Europe/London / en / — | los defaults regionales molestan: fijarlos en el onboarding |
| `smtphosts`, `noreplyaddress` | vacío / `noreply@localhost` | sin SMTP los correos fallan (evento `email_failed`) |
| `cron_enabled` | 1 | cola en `task_adhoc`, ejecutada por cron |
| `cachejs`, `langstringcache` | 1 | caches activas |
| `themedesignermode` | 0 | |
| `debug` | 0 por defecto (en el laboratorio se subió a 32767 = `DEVELOPER`) | `DEVELOPER` desbloquea el generador de datos |

## Lecciones para la nueva plataforma
- Diseñar **feature flags** de sitio (≈30 interruptores) con defaults conservadores; es el mecanismo con el que Moodle modula funcionalidad sin plugins.
- Evitar 1 767 ajustes globales: preferir configuración **por curso/por actividad** con herencia (sitio → categoría → curso → actividad) y valores por defecto *versionados*.
- Los ajustes "con candado" (`*_with_lock`) son un patrón útil: el admin fija un default y decide si el docente puede cambiarlo.
- Tipar y validar la configuración (JSON Schema) y auditar cambios (Moodle: `config_log`, 1 740 filas ya tras instalar).
- Activar seguridad por defecto (lockout, MFA opcional, cookies seguras, CSP).
- Generar la UI de ajustes a partir del esquema; los 191 "headings" de Moodle muestran lo que cuesta mantenerla a mano.

## Rutas clave en el código
`lib/adminlib.php` (`admin_setting_*`, `admin_get_root`), `admin/settings/*.php` (árbol: `top.php`, `users.php`, `courses.php`, `grades.php`, `plugins.php`, `security.php`, `appearance.php`, `server.php`), `lib/db/install.php` (defaults iniciales), `lib/classes/plugin_manager.php`, tabla `config_log`.
