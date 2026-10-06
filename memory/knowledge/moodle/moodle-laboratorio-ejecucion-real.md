---
tipo: conocimiento
estado: vigente
fecha: 2026-10-06
tags: [moodle, moodle5, laboratorio, ejecucion, verificacion]
---

# Laboratorio: Moodle 5.0.11 ejecutado de verdad

> [!info] Qué es esto
> Además de leer el código ([[moodle-00-mapa]]), se **instaló y ejecutó** Moodle 5.0.11 sobre PostgreSQL 16 para verificar las notas y observar los flujos reales. Resultados de datos en [[moodle-huella-datos-por-flujo]], flujos por rol en [[moodle-flujos-funcionales-por-rol]], ajustes en [[moodle-catalogo-ajustes-admin]].

## Entorno usado (reproducible)
| Pieza | Valor |
|---|---|
| Código | `git clone --depth 1 --branch MOODLE_500_STABLE https://github.com/moodle/moodle` |
| PHP | 8.3.6 CLI, servidor embebido `php -S 127.0.0.1:8080 -t .` (6 workers) |
| BD | PostgreSQL 16 (`apt-get install postgresql`), usuario/BD `moodle` |
| Dependencias | `composer install --no-dev` (nada que instalar: `vendor/` ya venía resuelto en el lock) |
| Instalación | `php admin/cli/install_database.php --lang=en --adminuser=… --agree-license` |
| Datos | `admin/tool/generator/cli/maketestcourse.php --size=XS` + usuarios y quiz creados por API/UI |
| UI | Playwright + Chromium, 45 capturas en `memory/attachments/moodle-ui/` |

## Trampas encontradas al instalar (útiles para nuestro propio despliegue)
1. **`max_input_vars ≥ 5000` es obligatorio**: el instalador aborta con `[System] this test must pass`. Pasar `-d max_input_vars=6000`. (Formularios de roles/permisos tienen miles de campos: `/admin/roles/define.php` genera ~8 000 nodos DOM.)
2. **El instalador intenta descargar el paquete de idioma** desde `download.moodle.org`; sin salida a Internet falla con `--lang=es`. Hay que instalar en `en` y añadir idiomas después. → En nuestra plataforma las traducciones deben ir **empaquetadas**.
3. **`maketestcourse` solo funciona con `debug=DEVELOPER`** (`Not available on this server because debugging is not set to DEVELOPER`). Es una salvaguarda: el generador de datos no puede correr en producción.
4. **Sin SMTP, cada alta/matrícula genera un evento `email_failed`** (`email_to_user: Invalid noreply-email noreply@localhost`): la notificación de bienvenida es síncrona respecto a la matrícula y registra el fallo en el log (6 filas tras 4 usuarios).
5. **No hay cola real**: tareas ad hoc en la tabla `task_adhoc` (5 pendientes tras la instalación) que sólo avanzan con `admin/cli/cron.php`.
6. **Código deprecado todavía invocado en 5.0**: `quiz_update_sumgrades()` → usar `grade_calculator::recompute_quiz_sumgrades`.
7. **User tours** (9 `tour_started` en el log) se interponen en la primera visita; para capturas se desactivan con `update mdl_tool_usertours_tours set enabled=0`.

## Verificación de las notas con datos reales
| Afirmación de las notas | Medido en la instalación |
|---|---|
| ~487 tablas | **487** tablas en `public` ✅ |
| Sin claves foráneas reales | **0** `FOREIGN KEY` en `information_schema` ✅; **1 591** índices |
| 756 capabilities | **756** filas en `mdl_capabilities` (453 sin riesgo, 303 con `riskbitmask>0`) ✅ |
| ~755 funciones web service | **754** en `mdl_external_functions` ✅ |
| 8 roles de archetype | `manager, coursecreator, editingteacher, teacher, student, guest, user, frontpage` ✅ |
| 23 actividades | 23 filas en `mdl_modules` ✅ (sin chat/survey) |
| Tareas programadas | **116** en `mdl_task_scheduled` |
| Config key/value | 579 filas `mdl_config` + **1 900** `mdl_config_plugins` |
| Tamaño BD vacía | **37 MB** tras instalar (la mayor parte: `role_capabilities` 592 kB, `config_plugins` 440 kB, `upgrade_log`…) |
| Niveles de contexto | tras instalar: SYSTEM 1, USER 2, COURSE 1, MODULE 1… (`contextlevel` 10/30/40/50/70/80) |

> [!tip] Ajuste a las notas
> `mod_quiz` crea su banco de preguntas **privado** en el contexto del módulo (`question_categories.contextid` = contexto del cm, categoría `top`), confirmando lo descrito en [[moodle-banco-preguntas]].

## Rendimiento observado (¡con salvedades!)
32 páginas medidas con Playwright (`networkidle`): **media 1,37 s, 25 peticiones HTTP, ~1 500 nodos DOM**.
| Página | ms | Peticiones | Nodos DOM |
|---|---|---|---|
| Dashboard | ~1 270 | 29–33 | ~1 500 |
| Curso (docente) | ~1 270 | 23 | ~1 050 |
| Plugins overview (admin) | ~1 800 | **106** | 6 145 |
| Definición de rol (admin) | ~1 500 | 21 | **8 017** |
| Permisos de curso | ~1 860 | 24 | **12 077** |
| MFA (admin) | ~3 400 | 72 | 1 600 |

> [!warning] Salvedades
> Servidor PHP embebido, `debug=DEVELOPER`, BD recién creada, un solo usuario, sin opcache tunning. **No son cifras de producción**; sólo sirven para comparar páginas entre sí: las pantallas de administración con formularios gigantes (roles, permisos, plugins) son 5–10× más pesadas que las de uso diario.

## Lecciones para la nueva plataforma
- Incluir desde el día 1 **idiomas empaquetados** y un seed/generador de datos de demo (el de Moodle bloqueado fuera de DEVELOPER es buena práctica).
- Evitar notificaciones síncronas dentro de la transacción de matrícula: encolar y reintentar (outbox).
- Las pantallas de permisos deben paginarse/cargarse por demanda (Moodle renderiza 12 000 nodos para ver permisos de un curso).
- Mantener un laboratorio reproducible (`docker compose` con Moodle) para comparar comportamiento cuando haya dudas funcionales.
- Medir presupuesto de peticiones por pantalla (Moodle: 16–33 en pantallas normales; 100+ en admin plugins).

## Rutas clave en el código
`admin/cli/install_database.php`, `admin/cli/cron.php`, `admin/cli/cfg.php`, `admin/cli/purge_caches.php`, `admin/tool/generator/cli/maketestcourse.php`, `lib/environmentlib.php` (`max_input_vars`), `admin/tool/usertours`.
